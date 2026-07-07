package eu.siacs.conversations.services;

import android.util.Base64;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import eu.siacs.conversations.crypto.NaClCrypto;
import eu.siacs.conversations.entities.CompanionSession;
import eu.siacs.conversations.persistance.DatabaseBackend;

/**
 * State + fan-out for the companion subsystem. Owns the session registry,
 * the encrypted-broadcast machinery, the seq-numbered event log used for
 * single-shot resume, and the outbound relay-client pool.
 *
 * Separated from {@link CompanionHttpServer} so the hub state can outlive
 * the LAN listener — e.g. when the user toggles "Enable companion server"
 * off, relay-bound sessions can keep operating through the same hub while
 * NanoWSD is shut down.
 *
 * {@code CompanionHttpServer} keeps its existing public API and delegates
 * to this class, so callers in {@code CompanionManager} and
 * {@code XmppConnectionService} don't need to change.
 */
public class CompanionHub {

    private static final String TAG = "CompanionHub";
    private static final long SESSION_EXPIRY_MS = 60 * 60 * 1000; // 1 hour

    private static final int EVENT_LOG_MAX = 2000;
    // Largest gap worth replaying event-by-event. Each ring event is a
    // separate encrypted TEXT frame (replay is never deflated), so a busy
    // 25-minute gap could stream 1000+ frames; past this size the deflated,
    // sig-delta'd delta sync conveys the same net state an order of
    // magnitude smaller. catchUp() returns false and callers signal
    // catchUpTooOld exactly like a ring overflow.
    private static final int REPLAY_MAX = 250;
    private static final long EVENT_LOG_TTL_MS = 30 * 60 * 1000;

    private final XmppConnectionService service;

    private final ConcurrentHashMap<CompanionTransport, String> connectedSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, byte[]> sessionKeyCache = new ConcurrentHashMap<>();
    // Cached active sessions — skips a SQLite lookup per inbound message in
    // the hot dispatch path. Keyed by sid, populated on register/reconnect,
    // invalidated on terminate. Stale-on-revoke is impossible because
    // terminateSession removes the entry before the row is deleted.
    private final ConcurrentHashMap<String, CompanionSession> sessionCache = new ConcurrentHashMap<>();
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor();
    // Defers session-close after the graceful "end" frame WITHOUT sleeping on
    // sendExecutor (which would head-of-line-block every other session's sends).
    private final ScheduledExecutorService closeScheduler = Executors.newSingleThreadScheduledExecutor();
    private final ConcurrentHashMap<String, CompanionRelayClient> relayClients = new ConcurrentHashMap<>();
    // Transient IP-as-seen-by-relay, keyed by sid. Refreshed every bridge,
    // cleared on terminate. Not persisted — IP is a runtime property of
    // the active connection, not a long-lived attribute of the session.
    private final ConcurrentHashMap<String, String> relayPeerIps = new ConcurrentHashMap<>();
    // Sids whose relay reports the browser is currently bridged. Updated
    // from CompanionRelayClient on bridged/peer_back (add) and
    // peer_gone/waiting (remove). Lets the UI distinguish "phone↔relay
    // leg up" from "browser is actually reachable" — without it a closed
    // browser tab kept the linked-devices card stuck on "Active".
    private final java.util.Set<String> relayBrowserBridged =
            ConcurrentHashMap.newKeySet();
    // Best-effort "browser disconnected at" timestamp, stamped from the
    // relay's peer_gone envelope. Drives the "Last seen <time>" line on
    // the linked-devices card. In-memory only — lost on app/relay
    // restart, by design. Falsey value means "unknown".
    private final ConcurrentHashMap<String, Long> relayBrowserLeftAt = new ConcurrentHashMap<>();
    // Seeded from wall clock so every process restart starts a new seq epoch
    // strictly above any cursor a web client persisted from a previous run.
    // With a 0 seed, a restarted counter can overtake a stale client cursor
    // (startup MAM/carbons backfill records events fast) and catchUp would
    // replay from mid-epoch and report success — silent event loss on the
    // web. A real collision would need >1000 recorded events/second sustained
    // for the entire prior uptime. Values stay far below JS's 2^53 limit.
    private final AtomicLong seqCounter = new AtomicLong(System.currentTimeMillis());
    private final ConcurrentLinkedDeque<SeqEvent> eventLog = new ConcurrentLinkedDeque<>();
    // O(1) size for trimEventLog — ConcurrentLinkedDeque.size() is an O(n) walk
    // that ran on every recorded event (hot broadcast/reader path), even with
    // zero companions connected.
    private final AtomicInteger eventLogCount = new AtomicInteger(0);

    private ScheduledExecutorService sessionCleanupExecutor;
    private CompanionHttpServer.OnMessageListener messageListener;

    public CompanionHub(final XmppConnectionService service) {
        this.service = service;
        // Periodically clean up expired sessions (no activity for 60 min + no
        // active connection). Mirrors the previous in-server cleanup loop.
        sessionCleanupExecutor = Executors.newSingleThreadScheduledExecutor();
        sessionCleanupExecutor.scheduleWithFixedDelay(this::runSessionCleanup,
                5, 5, TimeUnit.MINUTES);
    }

    public static long getSessionExpiryMs() {
        return SESSION_EXPIRY_MS;
    }

    private void runSessionCleanup() {
        try {
            final long now = System.currentTimeMillis();
            final DatabaseBackend db = DatabaseBackend.getInstance(service);
            boolean anySessionsLeft = false;
            for (final var account : service.getAccounts()) {
                if (!account.isEnabled()) continue;
                final var sessions = db.getCompanionSessions(account.getUuid());
                for (final var session : sessions) {
                    final boolean hasActiveConnection =
                            connectedSessions.containsValue(session.getSessionId());
                    if (!session.isKeepForever()
                            && !hasActiveConnection
                            && (now - session.getLastActivity()) > SESSION_EXPIRY_MS) {
                        Log.d(TAG, "Expiring inactive session: " + session.getSessionId());
                        db.deleteCompanionSession(session.getSessionId());
                        // Evict in-memory caches too — deleting only the DB row
                        // left the key + cached row resident (leak + a revoked
                        // session key that getCachedSession kept resolving).
                        evictSessionCaches(session.getSessionId());
                        // Tear down any relay client for this sid. Before
                        // keep-alive defaulted OFF, reaped sessions were always
                        // LAN — relay sessions were keep-forever and never
                        // reached this branch — so there was never a relay
                        // client to stop. Now that a relay session can expire,
                        // skipping this would strand a client reconnecting to
                        // the relay forever (burning metered data) for a
                        // session that no longer exists.
                        stopRelayClient(session.getSessionId());
                    } else {
                        anySessionsLeft = true;
                    }
                }
            }
            if (!anySessionsLeft && connectedSessions.isEmpty()) {
                Log.d(TAG, "All companion sessions expired — shutting down server");
                new android.os.Handler(android.os.Looper.getMainLooper()).post(
                        () -> service.setCompanionServerEnabled(false));
            }
        } catch (final Exception e) {
            Log.w(TAG, "Session cleanup failed", e);
        }
    }

    public void shutdown() {
        for (final CompanionRelayClient client : relayClients.values()) {
            try { client.stop(); } catch (final Exception ignored) {}
        }
        relayClients.clear();
        if (sessionCleanupExecutor != null) {
            sessionCleanupExecutor.shutdownNow();
            sessionCleanupExecutor = null;
        }
        sendExecutor.shutdownNow();
    }

    public void setMessageListener(final CompanionHttpServer.OnMessageListener listener) {
        this.messageListener = listener;
    }

    public CompanionHttpServer.OnMessageListener getMessageListener() {
        return this.messageListener;
    }

    // ===== Session registry =====

    public boolean hasConnectedSessions() {
        return !connectedSessions.isEmpty();
    }

    public boolean isSessionConnected(final String sessionId) {
        return sessionId != null && connectedSessions.containsValue(sessionId);
    }

    public String getSessionIdFor(final CompanionTransport conn) {
        return connectedSessions.get(conn);
    }

    public void cacheSessionKey(final String sessionId, final byte[] key) {
        if (sessionId != null && key != null) sessionKeyCache.put(sessionId, key);
    }

    public void putConnected(final CompanionTransport conn, final String sessionId) {
        connectedSessions.put(conn, sessionId);
    }

    public void removeConnected(final CompanionTransport conn) {
        connectedSessions.remove(conn);
    }

    public java.util.Set<java.util.Map.Entry<CompanionTransport, String>> connectedEntries() {
        return connectedSessions.entrySet();
    }

    /**
     * Called when any transport (LAN or relay) is observed to disconnect.
     * Removes it from the connected-sessions map and fires
     * {@link CompanionHttpServer.OnMessageListener#onCompanionDisconnected}
     * if no other transports for the same session remain.
     */
    public void notifyTransportClosed(final CompanionTransport transport, final String hintSessionId) {
        String sessionId = connectedSessions.remove(transport);
        if (sessionId == null) sessionId = hintSessionId;
        if (sessionId == null || messageListener == null) return;
        final boolean hasOther = connectedSessions.containsValue(sessionId);
        if (!hasOther) {
            messageListener.onCompanionDisconnected(sessionId);
        }
    }

    public void registerSession(final CompanionTransport conn, final String sessionId) {
        connectedSessions.put(conn, sessionId);
        // Cache session key + full row for fast broadcast and hot-path lookups
        final CompanionSession session = DatabaseBackend.getInstance(service).getCompanionSession(sessionId);
        if (session != null) {
            if (session.getSessionKey() != null) sessionKeyCache.put(sessionId, session.getSessionKey());
            if (session.isActive()) sessionCache.put(sessionId, session);
        }
        if (messageListener != null) {
            messageListener.onCompanionConnected(sessionId, conn);
        }
    }

    /**
     * Returns the cached active CompanionSession for the given sid, falling
     * back to a single DB read on miss. Use this from per-message handlers
     * instead of {@code getDatabase().getCompanionSession(...)} to avoid an
     * SQLite query per inbound message.
     */
    public CompanionSession getCachedSession(final String sessionId) {
        CompanionSession s = sessionCache.get(sessionId);
        if (s != null) return s;
        s = DatabaseBackend.getInstance(service).getCompanionSession(sessionId);
        if (s != null && s.isActive()) sessionCache.put(sessionId, s);
        return s;
    }

    public void cacheSession(final String sessionId, final CompanionSession session) {
        if (sessionId != null && session != null) sessionCache.put(sessionId, session);
    }

    /**
     * Send a plain (unencrypted) JSON message via the send executor thread.
     */
    public void sendPlain(final CompanionTransport conn, final JSONObject json) {
        if (conn == null || !conn.isOpen()) return;
        final String payload = json.toString();
        sendExecutor.execute(() -> {
            if (conn.isOpen()) conn.sendText(payload);
        });
    }

    /**
     * Drop all in-memory state for a session (key, cached row, relay flags) so a
     * revoked/expired session leaves no resident key material and getCachedSession
     * can't keep resolving it. Called on both explicit terminate and expiry cleanup.
     */
    private void evictSessionCaches(final String sessionId) {
        if (sessionId == null) return;
        sessionKeyCache.remove(sessionId);
        sessionCache.remove(sessionId);
        relayPeerIps.remove(sessionId);
        relayBrowserBridged.remove(sessionId);
        relayBrowserLeftAt.remove(sessionId);
    }

    public void terminateSession(final String sessionId) {
        evictSessionCaches(sessionId);
        // If there's an outbound relay client for this session, take it
        // out of relayClients and mark it stopped (so future reconnect
        // attempts no-op) — but DO NOT call stop() yet. Its WebSocket is
        // also the transport entry in connectedSessions and is the only
        // path through which we can ship the graceful "end" envelope to
        // the browser. The send-then-close task below will close the WS
        // (which routes through stop() and shuts down its scheduler).
        final CompanionRelayClient relayClient = relayClients.remove(sessionId);
        if (relayClient != null) relayClient.markStoppedQuietly();
        final List<CompanionTransport> toClose = new ArrayList<>();
        for (final var entry : connectedSessions.entrySet()) {
            if (sessionId.equals(entry.getValue())) {
                toClose.add(entry.getKey());
            }
        }
        for (final CompanionTransport ws : toClose) {
            connectedSessions.remove(ws);
            final String payload;
            try {
                final JSONObject endMsg = new JSONObject();
                endMsg.put("action", "end");
                payload = endMsg.toString();
            } catch (final Exception ignored) {
                ws.close();
                continue;
            }
            // Send on the send executor, then schedule the close 500ms later on
            // the close scheduler — NOT a Thread.sleep on sendExecutor, which
            // would stall every other session's broadcasts/replays for 500ms
            // (seconds on a bulk revoke). Scheduling from inside the send task
            // keeps the "send, wait, close" ordering without blocking the thread.
            sendExecutor.execute(() -> {
                try { ws.sendText(payload); } catch (final Exception ignored) {}
                closeScheduler.schedule(() -> {
                    try { ws.close(); } catch (final Exception ignored) {}
                }, 500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            });
        }
    }

    // ===== Encrypted send / fan-out =====

    /**
     * Encrypt a binary payload with secretbox and ship it as a single WS
     * binary frame. Frame layout:
     *
     *   [2 bytes BE: header JSON length N]
     *   [N bytes: header JSON (reqId, seq, eof, ...)]
     *   [24 bytes: nonce]
     *   [rest: secretbox(plaintext, nonce, sessionKey)]
     */
    public void sendEncryptedBinary(
            final CompanionTransport conn, final JSONObject header,
            final byte[] plaintext, final byte[] sessionKey) {
        try {
            final byte[] headerBytes = header.toString().getBytes(StandardCharsets.UTF_8);
            if (headerBytes.length > 0xFFFF) throw new IllegalArgumentException("header too large");
            final byte[] nonce = NaClCrypto.randomNonce();
            final byte[] box = NaClCrypto.secretbox(plaintext, nonce, sessionKey);
            final byte[] frame = new byte[2 + headerBytes.length + nonce.length + box.length];
            frame[0] = (byte) ((headerBytes.length >> 8) & 0xFF);
            frame[1] = (byte) (headerBytes.length & 0xFF);
            System.arraycopy(headerBytes, 0, frame, 2, headerBytes.length);
            System.arraycopy(nonce, 0, frame, 2 + headerBytes.length, nonce.length);
            System.arraycopy(box, 0, frame, 2 + headerBytes.length + nonce.length, box.length);
            sendExecutor.execute(() -> {
                if (conn.isOpen()) conn.sendBinary(frame);
            });
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send binary frame", e);
        }
    }

    /**
     * Ship a JSON payload as a BINARY frame (header {"t":"j"[,"z":1]} + nonce +
     * box) instead of the base64 {"encrypted":{...}} text envelope, dropping the
     * base64 +33% tax on the metered phone->relay uplink. reqId/seq stay INSIDE the
     * encrypted payload exactly like the text path — the only plaintext metadata is
     * the "t":"j" marker plus the optional z bit. Reuses sendEncryptedBinary's
     * layout verbatim; the web routes header.t=="j" frames through the same
     * post-decrypt logic as the text envelope. This is now the sole companion send
     * path (all clients decode binary) — see sendPush / sendEncryptedMaybeCompressed.
     * NOTE: pass z=true ONLY for reqId-correlated responses (payload already
     * deflated); pushes MUST stay z=false so the web decodes them synchronously and
     * live push ordering is preserved.
     */
    public void sendEncryptedJsonBinary(final CompanionTransport conn, final byte[] payload,
                                        final boolean z, final byte[] sessionKey) {
        final JSONObject header = new JSONObject();
        try {
            header.put("t", "j");
            if (z) header.put("z", 1);
        } catch (final JSONException ignored) {}
        sendEncryptedBinary(conn, header, payload, sessionKey); // box = secretbox(payload)
    }

    public void sendEncrypted(final CompanionTransport conn, final JSONObject data, final byte[] sessionKey) {
        sendEncrypted(conn, data.toString().getBytes(StandardCharsets.UTF_8), sessionKey);
    }

    // Broadcast fan-out serializes the (identical) JSON payload ONCE and calls
    // this per session — only the secretbox differs per key, so re-running
    // data.toString().getBytes() N times per event was pure waste on the hot path.
    public void sendEncrypted(final CompanionTransport conn, final byte[] plaintext, final byte[] sessionKey) {
        try {
            final byte[] nonce = NaClCrypto.randomNonce();
            final byte[] box = NaClCrypto.secretbox(plaintext, nonce, sessionKey);
            final JSONObject envelope = new JSONObject();
            final JSONObject encrypted = new JSONObject();
            encrypted.put("nonce", Base64.encodeToString(nonce, Base64.NO_WRAP));
            encrypted.put("box", Base64.encodeToString(box, Base64.NO_WRAP));
            envelope.put("encrypted", encrypted);
            final String payload = envelope.toString();
            // Send on dedicated thread to avoid SSL concurrent read/write deadlock
            sendExecutor.execute(() -> {
                if (conn.isOpen()) conn.sendText(payload);
            });
        } catch (final Exception e) {
            Log.e(TAG, "Failed to encrypt", e);
        }
    }

    // ---- Optional response compression (deflate BEFORE secretbox) ----
    // Only for large reqId-correlated RESPONSE frames (delta/history/conv-list/
    // roster/...), and only when the browser advertised it can inflate. Live
    // pushes / seq-ring replay / acks keep using the plain sendEncrypted above and
    // stay byte-identical. Wire contract: zlib (RFC1950), so the web's
    // DecompressionStream('deflate') inflates it — the Deflater MUST stay
    // nowrap=false in lockstep with that JS format string.
    private static final int COMPRESS_THRESHOLD_BYTES = 1024;

    private static byte[] deflate(final byte[] input) {
        final Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, /*nowrap=*/false);
        try {
            d.setInput(input);
            d.finish();
            final ByteArrayOutputStream out =
                    new ByteArrayOutputStream(Math.max(64, input.length / 3));
            final byte[] buf = new byte[8192];
            while (!d.finished()) {
                final int n = d.deflate(buf);
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (final Throwable t) {
            return null;
        } finally {
            d.end(); // release native zlib — MUST stay in finally (per-frame alloc)
        }
    }

    /**
     * Send a reqId-correlated RESPONSE, deflating the JSON plaintext before
     * secretbox when the session advertised inflate support AND the payload is
     * big enough to win. Otherwise falls back to the exact plain sendEncrypted
     * (byte-identical). Compression is gated on a reqId being present, so a z:1
     * frame is ALWAYS a request/response — never a push — which is what lets the
     * web route it purely through its pending-request map with no fall-through.
     */
    public void sendEncryptedMaybeCompressed(final CompanionTransport conn, final JSONObject data,
                                             final byte[] sessionKey, final boolean inflateCapable) {
        final byte[] raw = data.toString().getBytes(StandardCharsets.UTF_8);
        // Deflate BEFORE secretbox for large reqId-correlated responses when the
        // browser can inflate. z (deflate) and framing are ORTHOGONAL: all companion
        // clients now decode binary t:'j' frames, so we always ship binary — z just
        // says whether the boxed payload is deflated (still reqId-gated so a z frame
        // is always a response, never a push).
        byte[] payload = raw;
        boolean z = false;
        if (inflateCapable && raw.length >= COMPRESS_THRESHOLD_BYTES && data.has("reqId")) {
            final byte[] def = deflate(raw);
            if (def != null && def.length < raw.length) {
                payload = def;
                z = true;
            }
        }
        sendEncryptedJsonBinary(conn, payload, z, sessionKey);
    }

    public void sendToSession(final String sessionId, final JSONObject data, final byte[] sessionKey) {
        // seqAdvance / setKeepForever / delete-confirm route framing-agnostically on
        // the web (by reqId/requestId/action inside the decrypted payload). Always
        // binary; push => z=false. Serialize-once: plaintext computed lazily, reused.
        byte[] plaintext = null;
        for (final var entry : connectedSessions.entrySet()) {
            if (sessionId.equals(entry.getValue()) && entry.getKey().isOpen()) {
                if (plaintext == null) plaintext = data.toString().getBytes(StandardCharsets.UTF_8);
                sendEncryptedJsonBinary(entry.getKey(), plaintext, false, sessionKey);
            }
        }
    }

    /**
     * Ack-ring: disclose to {@code sid} a seq the phone assigned to that
     * session's OWN event (withheld from its broadcast). Lets its live cursor
     * step over the seq it will never be sent. No-op if the session is offline —
     * a reconnect resync then covers it.
     */
    private void notifySeqAdvance(final String sid, final long seq, final DatabaseBackend db) {
        if (sid == null || seq <= 0) return;
        byte[] key = sessionKeyCache.get(sid);
        if (key == null) {
            final CompanionSession s = db.getCompanionSession(sid);
            if (s == null || !s.isActive() || s.getSessionKey() == null) return;
            key = s.getSessionKey();
            sessionKeyCache.put(sid, key);
        }
        try {
            final JSONObject frame = new JSONObject();
            frame.put("type", "seqAdvance");
            frame.put("seq", seq);
            sendToSession(sid, frame, key);
        } catch (final JSONException ignored) {}
    }

    public void broadcastToAllSessions(final JSONObject data, final DatabaseBackend db) {
        broadcastToSessions(data, db, null);
    }

    /**
     * Broadcast to all paired browsers except the given originator. Used when
     * a companion-originated message comes back through the relay paths — the
     * originator already optimistically rendered it and shouldn't see an echo,
     * but other paired companions still need the live update.
     */
    public void broadcastToOtherSessions(final JSONObject data, final DatabaseBackend db,
                                         final String excludeSessionId) {
        broadcastToSessions(data, db, excludeSessionId);
    }

    /**
     * Broadcast a payload only to LAN-bound transports. Relay-bound
     * transports (CompanionRelayClient instances registered into the
     * connectedSessions map) are skipped — used by the server-toggle-off
     * path so a relay session doesn't see a "serverShutdown" envelope
     * that's actually only about the local listener disappearing.
     */
    public void broadcastToLanSessions(final JSONObject data, final DatabaseBackend db) {
        recordEvent(data, null);
        final byte[] plaintext = data.toString().getBytes(StandardCharsets.UTF_8);
        for (final var entry : connectedSessions.entrySet()) {
            final CompanionTransport ws = entry.getKey();
            if (ws instanceof CompanionRelayClient) continue;
            if (!ws.isOpen()) continue;
            final String sid = entry.getValue();
            final byte[] key = sessionKeyCache.get(sid);
            if (key != null) {
                sendPush(ws, sid, plaintext, key);
            } else {
                final CompanionSession session = db.getCompanionSession(sid);
                if (session != null && session.isActive() && session.getSessionKey() != null) {
                    sessionKeyCache.put(sid, session.getSessionKey());
                    sendPush(ws, sid, plaintext, session.getSessionKey());
                }
            }
        }
    }

    /**
     * Metered-data gate for the broadcast fan-out. A frame is worth transmitting
     * only if a browser can actually receive it:
     *  - LAN / direct NanoWSD socket: an open socket IS the browser, and the link
     *    is local (not metered) — always transmit.
     *  - relay transport (CompanionRelayClient): transmit ONLY when a browser is
     *    currently bridged at the relay. With no bridged browser the relay drops
     *    the frame anyway (no peerReady), so encrypting + uploading it over the
     *    metered phone link is pure waste. Recorded events still catch up via the
     *    seq-ring when a browser attaches, so this is delivery-equivalent.
     */
    private boolean shouldTransmitTo(final CompanionTransport ws, final String sid) {
        if (ws instanceof CompanionRelayClient) {
            return relayBrowserBridged.contains(sid);
        }
        return true;
    }

    /**
     * Per-session push send: emit the binary t:'j' frame (all companion clients
     * decode it). {@code plaintext} is the shared, already-seq-stamped JSON bytes
     * (serialize-once); only the per-key secretbox differs. Pushes are NEVER
     * deflated (z=false): an uncompressed binary frame decodes SYNCHRONOUSLY on the
     * web, preserving live push ordering — a z frame would force an async inflate.
     */
    private void sendPush(final CompanionTransport ws, final String sid,
                          final byte[] plaintext, final byte[] key) {
        sendEncryptedJsonBinary(ws, plaintext, false, key);
    }

    private void broadcastToSessions(final JSONObject data, final DatabaseBackend db,
                                     final String excludeSessionId) {
        // Tag event with a monotonic seq and record in the offline log so
        // reconnecting clients can catch up without missing anything.
        recordEvent(data, excludeSessionId);
        // Ack-ring: tell the EXCLUDED originator the seq we just assigned to its
        // own event. It optimistically rendered the event and is NOT sent it, so
        // without this disclosure its live contiguous-seq cursor would freeze on
        // its first send and every later frame would look like a gap.
        if (excludeSessionId != null) {
            notifySeqAdvance(excludeSessionId, data.optLong("seq", 0), db);
        }
        final byte[] plaintext = data.toString().getBytes(StandardCharsets.UTF_8);
        for (final var entry : connectedSessions.entrySet()) {
            final String sid = entry.getValue();
            if (excludeSessionId != null && excludeSessionId.equals(sid)) continue;
            final CompanionTransport ws = entry.getKey();
            if (!ws.isOpen()) continue;
            // Metered-data gate: skip TRANSMIT to a relay transport with no
            // bridged browser (recordEvent above already ran, so catch-up covers
            // a later attach). See shouldTransmitTo.
            if (!shouldTransmitTo(ws, sid)) continue;
            // Use cached session key to avoid DB query per broadcast
            final byte[] key = sessionKeyCache.get(sid);
            if (key != null) {
                sendPush(ws, sid, plaintext, key);
            } else {
                final CompanionSession session = db.getCompanionSession(sid);
                if (session != null && session.isActive() && session.getSessionKey() != null) {
                    sessionKeyCache.put(sid, session.getSessionKey());
                    sendPush(ws, sid, plaintext, session.getSessionKey());
                }
            }
        }
    }

    /**
     * Live-only fan-out: send to every connected session (optionally excluding
     * one) WITHOUT allocating a seq or recording the event in the offline log.
     * Used for ephemeral call signaling (offer/answer/ICE/status/terminate) that
     * must NEVER be replayed on reconnect catch-up — a stale callAccepted
     * re-applied to an already-stable RTCPeerConnection throws, and a replayed
     * callIncoming/Terminated drives a phantom call UI. Frames carry no "seq", so
     * the web's contiguous-seq cursor ignores them exactly like today's
     * seqAdvance/handshake frames; _lastSeq / ack-ring contiguity and durable
     * message replay are untouched.
     *
     * NOTE: the per-session send block below deliberately mirrors
     * broadcastToSessions (lines ~463-480). Keep the two in sync — the only
     * difference here is the absence of recordEvent / notifySeqAdvance / seq.
     */
    public void broadcastLiveOnly(final JSONObject data, final DatabaseBackend db,
                                  final String excludeSessionId) {
        final byte[] plaintext = data.toString().getBytes(StandardCharsets.UTF_8);
        for (final var entry : connectedSessions.entrySet()) {
            final String sid = entry.getValue();
            if (excludeSessionId != null && excludeSessionId.equals(sid)) continue;
            final CompanionTransport ws = entry.getKey();
            if (!ws.isOpen()) continue;
            // Metered-data gate (see broadcastToSessions/shouldTransmitTo): skip
            // transmit to a relay transport with no bridged browser — ephemeral,
            // no receiver, and the relay would drop it anyway.
            if (!shouldTransmitTo(ws, sid)) continue;
            final byte[] key = sessionKeyCache.get(sid);
            if (key != null) {
                sendPush(ws, sid, plaintext, key);
            } else {
                final CompanionSession session = db.getCompanionSession(sid);
                if (session != null && session.isActive() && session.getSessionKey() != null) {
                    sessionKeyCache.put(sid, session.getSessionKey());
                    sendPush(ws, sid, plaintext, session.getSessionKey());
                }
            }
        }
    }

    // ===== Offline event log (single-shot resume / catchUp) =====

    private static final class SeqEvent {
        final long seq;
        final JSONObject envelope;
        final long timestamp;
        // sessionId of the originating companion, if this event must NOT
        // be replayed to that session on reconnect (matches the live-broadcast
        // exclusion). Null means deliver to everyone.
        final String excludeSessionId;
        SeqEvent(final long seq, final JSONObject envelope, final String excludeSessionId) {
            this.seq = seq;
            this.envelope = envelope;
            this.timestamp = System.currentTimeMillis();
            this.excludeSessionId = excludeSessionId;
        }
    }

    /** Assigns a monotonic seq, stamps the outgoing envelope, and records the event for catch-up. */
    public long recordEvent(final JSONObject data, final String excludeSessionId) {
        final long seq = seqCounter.incrementAndGet();
        try { data.put("seq", seq); } catch (final JSONException ignored) {}
        eventLog.add(new SeqEvent(seq, data, excludeSessionId));
        eventLogCount.incrementAndGet();
        trimEventLog();
        return seq;
    }

    private void trimEventLog() {
        final long expiry = System.currentTimeMillis() - EVENT_LOG_TTL_MS;
        while (eventLogCount.get() > EVENT_LOG_MAX) {
            if (eventLog.pollFirst() != null) eventLogCount.decrementAndGet(); else break;
        }
        while (!eventLog.isEmpty()) {
            final SeqEvent head = eventLog.peekFirst();
            if (head == null || head.timestamp >= expiry) break;
            if (eventLog.pollFirst() != null) eventLogCount.decrementAndGet(); else break;
        }
    }

    /** Current sequence number — sent to the client on reconnect so it knows the baseline. */
    public long getCurrentSeq() { return seqCounter.get(); }

    /**
     * Replays events with seq > lastSeq to the given socket. Returns false if
     * lastSeq is older than the oldest buffered event (client must do a full
     * delta sync instead).
     */
    public boolean catchUp(final CompanionTransport socket, final String sessionId,
                           final byte[] sessionKey, final long lastSeq) {
        trimEventLog();
        // Client's cursor is ahead of our counter => the cursor belongs to a
        // different epoch (the wall-clock seed makes restarts land ABOVE old
        // cursors, so hitting this now means the device clock went backwards
        // across a restart). Either way the cursor is meaningless against the
        // current counter: the replay loop below would skip everything and
        // still return true, telling the client "you're caught up" while
        // silently dropping every event recorded since the restart. Force a
        // full delta sync instead.
        if (lastSeq > seqCounter.get()) return false;
        if (eventLog.isEmpty()) {
            // Empty ring is "caught up" ONLY if the client's cursor already
            // equals our counter. If it's behind, the events between lastSeq and
            // currentSeq were TTL-trimmed away after a long quiet gap — returning
            // true here would claim "caught up" while silently dropping those
            // messages / retractions / read-markers. Force a delta sync instead.
            return lastSeq >= seqCounter.get();
        }
        final SeqEvent oldest = eventLog.peekFirst();
        if (oldest != null && oldest.seq > lastSeq + 1) return false; // gap too old
        // In-ring but oversized — the delta path is cheaper (see REPLAY_MAX).
        // The small semantic trade (per-message status/reaction updates on
        // cached tails defer to chat-open reconciliation) is the same one
        // the ring-overflow path already makes.
        if (seqCounter.get() - lastSeq > REPLAY_MAX) return false;
        for (final SeqEvent evt : eventLog) {
            if (evt.seq <= lastSeq) continue;
            // Skip events the originator session shouldn't see echoed back —
            // but DISCLOSE the skipped seq, same as the live path's
            // notifySeqAdvance. A bare skip leaves a hole in the replay: the
            // client's contiguous cursor stalls at the hole, the completeness
            // check fails, and a replay that actually delivered everything
            // deliverable gets discarded for a full delta sync. Sent via the
            // text-path sendEncrypted so it queues strictly in order with the
            // neighbouring replay frames (replay stays text).
            if (evt.excludeSessionId != null && evt.excludeSessionId.equals(sessionId)) {
                try {
                    final JSONObject advance = new JSONObject();
                    advance.put("type", "seqAdvance");
                    advance.put("seq", evt.seq);
                    sendEncrypted(socket, advance, sessionKey);
                } catch (final JSONException ignored) {}
                continue;
            }
            sendEncrypted(socket, evt.envelope, sessionKey);
        }
        return true;
    }

    // ===== Relay client pool =====

    /**
     * Spin up an outbound relay client for an existing companion session that
     * was created via QR-relay-mode. Idempotent — a second call for the same
     * session id is a no-op.
     */
    public synchronized CompanionRelayClient startRelayClient(
            final CompanionHttpServer server,
            final String sessionId,
            final String jid,
            final String relayUrl,
            final JSONObject initialPayload) {
        CompanionRelayClient existing = relayClients.get(sessionId);
        // A stopped client never reconnects on its own (PERMANENT_REJECTS,
        // markStoppedQuietly during terminate, etc.). If we just returned
        // it, the session would sit dead in the linked-devices list until
        // the whole process is restarted. Evict and recreate instead.
        if (existing != null && existing.isStopped()) {
            Log.d(TAG, "Replacing stopped relay client for sid=" + sessionId);
            relayClients.remove(sessionId);
            existing = null;
        }
        if (existing != null) return existing;
        final CompanionRelayClient client = new CompanionRelayClient(server, service, sessionId, jid, relayUrl);
        if (initialPayload != null) client.setInitialPayload(initialPayload);
        relayClients.put(sessionId, client);
        client.start();
        return client;
    }

    public void stopRelayClient(final String sessionId) {
        final CompanionRelayClient client = relayClients.remove(sessionId);
        if (client != null) client.stop();
    }

    public Set<String> getRelaySessionIds() {
        return new HashSet<>(relayClients.keySet());
    }

    /** Returns the live relay client for a sid, or null if none (LAN session or not yet bridged). */
    public CompanionRelayClient getRelayClient(final String sessionId) {
        return sessionId == null ? null : relayClients.get(sessionId);
    }

    /** Last-known relay-observed IP for the browser side of the given sid. */
    public String getRelayPeerIp(final String sessionId) {
        return sessionId != null ? relayPeerIps.get(sessionId) : null;
    }

    public void setRelayPeerIp(final String sessionId, final String ip) {
        if (sessionId == null) return;
        if (ip == null || ip.isEmpty()) relayPeerIps.remove(sessionId);
        else relayPeerIps.put(sessionId, ip);
    }

    /**
     * True when the relay has told us the browser side of this sid is
     * currently bridged (post-`bridged` or post-`peer_back`, before any
     * `peer_gone`/`waiting`). Set/cleared from CompanionRelayClient.
     * The phone↔relay transport can be up while the browser is gone —
     * this flag is what lets the UI tell those apart.
     */
    public boolean isRelayBrowserBridged(final String sessionId) {
        return sessionId != null && relayBrowserBridged.contains(sessionId);
    }

    public void setRelayBrowserBridged(final String sessionId, final boolean bridged) {
        if (sessionId == null) return;
        if (bridged) relayBrowserBridged.add(sessionId);
        else relayBrowserBridged.remove(sessionId);
        // The session wake lock should be held only while a browser is actually
        // active, not merely while a keep-forever relay session is registered —
        // let the manager re-evaluate it on every bridged-state change.
        if (messageListener != null) messageListener.onCompanionActivityChanged();
    }

    /**
     * True if a browser is ACTUALLY active — a LAN companion with an open socket,
     * or a relay session whose browser is currently bridged. A registered-but-
     * idle relay session (keep-forever, no bridged browser) does NOT count, so
     * the session wake lock isn't pinned 24/7 after a relay tab closes.
     */
    public boolean hasActiveBrowser() {
        if (!relayBrowserBridged.isEmpty()) return true;
        for (final CompanionTransport ws : connectedSessions.keySet()) {
            if (!(ws instanceof CompanionRelayClient) && ws.isOpen()) return true;
        }
        return false;
    }

    /** Unix-ms when the relay last told us the browser side left, or 0 if unknown. */
    public long getRelayBrowserLeftAt(final String sessionId) {
        if (sessionId == null) return 0L;
        final Long v = relayBrowserLeftAt.get(sessionId);
        return v != null ? v : 0L;
    }

    public void setRelayBrowserLeftAt(final String sessionId, final long ts) {
        if (sessionId == null) return;
        if (ts > 0) relayBrowserLeftAt.put(sessionId, ts);
        else relayBrowserLeftAt.remove(sessionId);
    }

    /**
     * Tracks each relay's process boot timestamp so we can detect when
     * a relay restarted (and lost its in-memory pendingDeletes queue).
     * When a relay reports a bootTs newer than what we have stored,
     * resend any still-pending session-delete requests for sessions
     * hosted on that relay — confined to that domain so other relays
     * are untouched.
     */
    public void onRelayBootTs(final String relayDomain, final long bootTs) {
        if (relayDomain == null || relayDomain.isEmpty() || bootTs <= 0) return;
        final android.content.SharedPreferences prefs =
                service.getApplicationContext()
                        .getSharedPreferences("companion-relay-boot",
                                android.content.Context.MODE_PRIVATE);
        final long prev = prefs.getLong(relayDomain, 0L);
        if (bootTs <= prev) return; // same relay process, or backward clock
        prefs.edit().putLong(relayDomain, bootTs).apply();
        if (prev > 0) {
            // Relay was previously known and has rebooted — its memory
            // is gone, replay any pending deletes targeted at it. First
            // boot (prev == 0) is just initial pairing; nothing to replay.
            Log.d(TAG, "Relay restart detected, replaying pending deletes for "
                    + relayDomain + " (prev=" + prev + ", new=" + bootTs + ")");
            // Find the CompanionManager for any enabled account and
            // delegate — the manager owns the DB query + envelope build.
            for (final var account : service.getAccounts()) {
                if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                try {
                    account.getXmppConnection()
                            .getManager(eu.siacs.conversations.xmpp.manager.CompanionManager.class)
                            .replayPendingDeletesForRelay(relayDomain);
                } catch (final Exception e) {
                    Log.w(TAG, "replayPendingDeletesForRelay failed", e);
                }
            }
        }
    }

    /**
     * Kick every relay client to try connecting now. Called when an XMPP
     * account comes online — the relay clients defer their connect()
     * attempts while no account is online, so without this they'd sit
     * in backoff for up to 60s after the account is healthy again.
     */
    public void wakeRelayClients() {
        for (final CompanionRelayClient client : relayClients.values()) {
            try { client.wake(); } catch (final Exception ignored) {}
        }
    }

    // ===== Helpers =====

    /** Reused by the listener's handleMessage to send a plain error envelope. */
    public void sendError(final CompanionTransport conn, final String message) {
        try {
            final JSONObject error = new JSONObject();
            error.put("error", message);
            final String payload = error.toString();
            sendExecutor.execute(() -> conn.sendText(payload));
        } catch (final Exception ignored) {}
    }
}
