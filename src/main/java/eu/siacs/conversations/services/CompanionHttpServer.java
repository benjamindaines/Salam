package eu.siacs.conversations.services;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import eu.siacs.conversations.crypto.NaClCrypto;
import eu.siacs.conversations.entities.CompanionSession;
import eu.siacs.conversations.persistance.DatabaseBackend;
import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoWSD;

/**
 * LAN-side HTTP/WebSocket listener + handshake dispatch for the companion
 * subsystem. Session registry, encrypted fan-out, the seq event log, and
 * the outbound-relay-client pool all live in {@link CompanionHub} —
 * this class delegates state-related calls to the hub so the hub can
 * outlive the LAN listener when the user toggles "Enable companion
 * server" off.
 */
public class CompanionHttpServer extends NanoWSD {

    private static final String TAG = "CompanionHTTP";
    private static final String ASSET_DIR = "web-companion";

    private final AssetManager assetManager;
    private final XmppConnectionService service;
    private final CompanionHub hub;
    private final ConcurrentHashMap<String, CompanionTransport> waitingSessions = new ConcurrentHashMap<>();

    public interface OnMessageListener {
        void onCompanionMessage(String sessionId, JSONObject message, CompanionTransport socket);
        void onCompanionConnected(String sessionId, CompanionTransport socket);
        void onCompanionDisconnected(String sessionId);
        // Fired when a browser's active/bridged state changes (relay peer_gone /
        // peer_back) so the manager can re-evaluate the session wake lock.
        default void onCompanionActivityChanged() {}
    }

    private static final Map<String, String> MIME_TYPES = new HashMap<>();
    static {
        MIME_TYPES.put("html", "text/html; charset=utf-8");
        MIME_TYPES.put("css", "text/css; charset=utf-8");
        MIME_TYPES.put("js", "application/javascript; charset=utf-8");
        MIME_TYPES.put("json", "application/json; charset=utf-8");
        MIME_TYPES.put("webmanifest", "application/manifest+json");
        MIME_TYPES.put("png", "image/png");
        MIME_TYPES.put("svg", "image/svg+xml");
        MIME_TYPES.put("ico", "image/x-icon");
    }

    private final int serverPort;

    public int getPort() { return serverPort; }

    public CompanionHttpServer(final Context context, final XmppConnectionService service,
                               final CompanionHub hub, final int port) throws java.io.IOException {
        super(port);
        this.serverPort = port;
        this.assetManager = context.getAssets();
        this.service = service;
        this.hub = hub;
        try {
            final var factory = CompanionSSL.getServerSocketFactory();
            if (factory != null) {
                // makeSecure() only installs the TLS socket factory on
                // the NanoHTTPD instance — it does NOT bind the port.
                // The LAN listener only binds when start() is called,
                // which the relay-only pairing path never does. Don't
                // log "enabled on port X" here or it reads as if the
                // server is already listening.
                makeSecure(factory, null);
                Log.d(TAG, "Companion HTTPS/WSS TLS factory installed "
                        + "(LAN listener binds port " + port + " only on start)");
            }
        } catch (final Exception e) {
            Log.w(TAG, "Failed to enable HTTPS", e);
        }
    }

    public CompanionHub getHub() {
        return hub;
    }

    public void stopAll() {
        stop();
        // Hub is shut down separately by XmppConnectionService when the
        // companion subsystem is fully torn down, so we don't kill it
        // here — stopAll() is also used by the toggle-off path where
        // the hub should keep relay clients alive.
    }

    /**
     * Stop the local LAN listener (NanoWSD) without touching relay clients.
     * Used when the user toggles "Enable companion server" off but still
     * has relay-bound sessions in flight — those don't depend on the LAN
     * port being open and should keep working through the cloud relay.
     */
    public void stopListenerOnly() {
        stop();
    }

    public void broadcastToLanSessions(final JSONObject data, final DatabaseBackend db) {
        hub.broadcastToLanSessions(data, db);
    }

    public Set<String> getRelaySessionIds() {
        return hub.getRelaySessionIds();
    }

    public CompanionRelayClient startRelayClient(
            final String sessionId,
            final String jid,
            final String relayUrl,
            final JSONObject initialPayload) {
        return hub.startRelayClient(this, sessionId, jid, relayUrl, initialPayload);
    }

    public void stopRelayClient(final String sessionId) {
        hub.stopRelayClient(sessionId);
    }

    public void setMessageListener(final OnMessageListener listener) {
        hub.setMessageListener(listener);
    }

    public boolean hasConnectedSessions() {
        return hub.hasConnectedSessions();
    }

    public boolean isSessionConnected(final String sessionId) {
        return hub.isSessionConnected(sessionId);
    }

    /**
     * Relay-mode only: true when the relay has told us the browser side
     * is currently bridged. For LAN sessions this is irrelevant — there
     * is no relay between the two peers — so callers must gate on
     * relayUrl != null before using this signal.
     */
    public boolean isRelayBrowserBridged(final String sessionId) {
        return hub.isRelayBrowserBridged(sessionId);
    }

    /**
     * Unix-ms when the relay last told us the browser side disconnected,
     * or 0 if unknown (older relay build, never seen, or relay restarted
     * since the disconnect). Best-effort; in-memory only.
     */
    public long getRelayBrowserLeftAt(final String sessionId) {
        return hub.getRelayBrowserLeftAt(sessionId);
    }

    /** Last-known relay-observed IP for the browser side of the given sid. */
    public String getRelayPeerIp(final String sessionId) {
        return hub.getRelayPeerIp(sessionId);
    }

    /** Remote IP captured at handshake time, or null if unavailable. */
    public static String getRemoteIp(final CompanionTransport socket) {
        return socket != null ? socket.getRemoteId() : null;
    }

    /** Host header (ip:port the browser used to reach us), or null. */
    public static String getHostHeader(final CompanionTransport socket) {
        return socket != null ? socket.getHostHeader() : null;
    }

    public static long getSessionExpiryMs() {
        return CompanionHub.getSessionExpiryMs();
    }

    // Disable NanoHTTPD's 5-second socket timeout so WebSocket connections stay alive
    @Override
    protected ClientHandler createClientHandler(final Socket clientSocket, final InputStream inputStream) {
        try {
            clientSocket.setSoTimeout(0);
        } catch (final Exception e) {
            Log.w(TAG, "Failed to set socket timeout", e);
        }
        return super.createClientHandler(clientSocket, inputStream);
    }

    // ===== HTTP serving =====

    @Override
    protected NanoWSD.WebSocket openWebSocket(NanoHTTPD.IHTTPSession handshake) {
        return new CompanionWebSocket(handshake);
    }

    @Override
    protected Response serveHttp(final IHTTPSession session) {
        String uri = session.getUri();
        if (Method.OPTIONS.equals(session.getMethod())) {
            return corsResponse(newFixedLengthResponse(Response.Status.OK, "text/plain", ""));
        }
        // Media endpoint: /media/<messageId>?sid=<sessionId>&conv=<convUuid>
        if (uri.startsWith("/media/")) {
            return serveMedia(session, uri);
        }
        // Avatar endpoint: /avatar/<sha1>?sid=<sessionId>
        if (uri.startsWith("/avatar/")) {
            return serveAvatar(session, uri);
        }
        if ("/".equals(uri) || uri.isEmpty()) {
            uri = "/index.html";
        }
        // Reject path traversal before resolving into the asset namespace — a
        // ".." segment must never walk outside ASSET_DIR.
        if (uri.contains("..")) {
            return corsResponse(newFixedLengthResponse(
                    Response.Status.FORBIDDEN, "text/plain", "Forbidden"));
        }
        final String assetPath = ASSET_DIR + uri;
        try {
            final InputStream is = assetManager.open(assetPath);
            final Response resp = corsResponse(newChunkedResponse(Response.Status.OK, getMimeType(uri), is));
            // Versioned assets (?v=N) are immutable: the ?v= scheme already busts
            // the cache on a bump, so let the browser + service worker skip
            // re-downloading a byte-identical copy on every repeat load / PWA
            // relaunch. Non-versioned entry points (index.html, sw.js) keep
            // no-cache from corsResponse so they revalidate and pick up new ?v=.
            if (session.getParms().containsKey("v")) {
                resp.addHeader("Cache-Control", "public, max-age=31536000, immutable");
            }
            return resp;
        } catch (final IOException e) {
            if (!uri.contains(".")) {
                try {
                    final InputStream is = assetManager.open(ASSET_DIR + "/index.html");
                    return corsResponse(
                            newChunkedResponse(Response.Status.OK, "text/html; charset=utf-8", is));
                } catch (final IOException ignored) {}
            }
            return corsResponse(
                    newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found: " + uri));
        }
    }

    private Response serveMedia(final IHTTPSession session, final String uri) {
        final String messageId = uri.substring("/media/".length());
        if (messageId.isEmpty()) {
            return corsResponse(newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "Missing messageId"));
        }
        final Map<String, String> params = session.getParms();
        final String sid = params.get("sid");
        if (sid == null || sid.isEmpty()) {
            return corsResponse(newFixedLengthResponse(Response.Status.UNAUTHORIZED, "text/plain", "Missing session"));
        }
        final CompanionSession companionSession = DatabaseBackend.getInstance(service).getCompanionSession(sid);
        if (companionSession == null || !companionSession.isActive()) {
            return corsResponse(newFixedLengthResponse(Response.Status.UNAUTHORIZED, "text/plain", "Invalid session"));
        }
        final String convUuid = params.get("conv");
        // Runs inline on the NanoHTTPD worker thread — NOT hopped to the main
        // looper. Conversation reads are safe here: getConversations() is a
        // CopyOnWriteArrayList and findMessageWithUuid() holds synchronized(messages)
        // (and Conversation.remove/untieMessages now do too). This removes the 10s
        // cross-thread block (which stalled whenever the main thread was busy AND
        // leaked the FileInputStream on timeout).
        try {
            eu.siacs.conversations.entities.Message msg = null;
            // Search in-memory first
            if (convUuid != null) {
                final var conv = service.findConversationByUuid(convUuid);
                if (conv != null) {
                    msg = conv.findMessageWithUuid(messageId);
                    // Fall back to DB for this conversation
                    if (msg == null) {
                        final var db = DatabaseBackend.getInstance(service);
                        for (final var m : db.getMessages(conv, 500, -1)) {
                            if (messageId.equals(m.getUuid())) { msg = m; break; }
                        }
                    }
                }
            }
            if (msg == null) {
                for (final var conv : service.getConversations()) {
                    msg = conv.findMessageWithUuid(messageId);
                    if (msg != null) break;
                }
            }
            if (msg == null) {
                return corsResponse(newFixedLengthResponse(
                        Response.Status.NOT_FOUND, "text/plain", "Message not found"));
            }
            // Don't serve a file whose download is still in flight: getFile() is
            // the final path HttpDownloadConnection writes (and, for OMEMO,
            // CipherOutputStream-decrypts) progressively, so a mid-transfer read
            // returns a truncated body whose Content-Length equals the PARTIAL
            // length — the browser's blob.size===Content-Length check can't catch
            // it and caches a broken image. The transferable is cleared only by
            // finish() once the file is whole; a 503 makes _getOrFetchMedia fall
            // through to the retrying WS path instead of accepting partial bytes.
            if (msg.getTransferable() != null || msg.isDeleted()) {
                return corsResponse(newFixedLengthResponse(
                        Response.Status.SERVICE_UNAVAILABLE, "text/plain", "File still downloading"));
            }
            final java.io.File file = service.getFileBackend().getFile(msg);
            if (!file.exists() || !file.canRead()) {
                return corsResponse(newFixedLengthResponse(
                        Response.Status.NOT_FOUND, "text/plain", "File not available"));
            }
            final String mime = msg.getMimeType() != null ? msg.getMimeType() : "application/octet-stream";
            try {
                // Use fixed-length, not chunked + manual Content-Length — both
                // headers together is protocol-malformed (RFC 7230 §3.3.3) and
                // caused partial blobs under concurrent /media requests.
                final long length = file.length();
                final InputStream is = new java.io.FileInputStream(file);
                return corsResponse(newFixedLengthResponse(Response.Status.OK, mime, is, length));
            } catch (final java.io.FileNotFoundException e) {
                return corsResponse(newFixedLengthResponse(
                        Response.Status.NOT_FOUND, "text/plain", "File not found"));
            }
        } catch (final Exception e) {
            Log.e(TAG, "Error serving media", e);
            return corsResponse(newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR, "text/plain", "Server error"));
        }
    }

    private Response serveAvatar(final IHTTPSession session, final String uri) {
        final String hash = uri.substring("/avatar/".length());
        if (hash.isEmpty()) {
            return corsResponse(newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "Missing hash"));
        }
        final Map<String, String> params = session.getParms();
        final String sid = params.get("sid");
        if (sid == null || sid.isEmpty()) {
            return corsResponse(newFixedLengthResponse(Response.Status.UNAUTHORIZED, "text/plain", "Missing session"));
        }
        final CompanionSession companionSession = DatabaseBackend.getInstance(service).getCompanionSession(sid);
        if (companionSession == null || !companionSession.isActive()) {
            return corsResponse(newFixedLengthResponse(Response.Status.UNAUTHORIZED, "text/plain", "Invalid session"));
        }
        final byte[] bytes = eu.siacs.conversations.xmpp.manager.CompanionManager.getAvatarBytesByHash(hash);
        if (bytes == null) {
            return corsResponse(newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Avatar not cached"));
        }
        final String mime = eu.siacs.conversations.xmpp.manager.CompanionManager.getAvatarMimeByHash(hash);
        final Response resp = newFixedLengthResponse(Response.Status.OK,
                mime != null ? mime : "application/octet-stream",
                new java.io.ByteArrayInputStream(bytes), bytes.length);
        resp.addHeader("Cache-Control", "public, max-age=31536000, immutable");
        return corsResponse(resp);
    }

    // ===== WebSocket handling =====

    private class CompanionWebSocket extends NanoWSD.WebSocket implements CompanionTransport {
        private final String remoteIp;
        private final String hostHeader;

        CompanionWebSocket(NanoHTTPD.IHTTPSession handshake) {
            super(handshake);
            this.remoteIp = handshake.getRemoteIpAddress();
            // The Host header captures the ip:port the browser used to reach
            // this server — what the user typed in their address bar. Useful
            // as a default session name so you can tell which phone instance
            // a session belongs to.
            final var headers = handshake.getHeaders();
            this.hostHeader = headers != null ? headers.get("host") : null;
        }

        @Override
        public void sendText(final String payload) {
            try { send(payload); } catch (final Exception ignored) {}
        }

        @Override
        public void sendBinary(final byte[] payload) {
            try { send(payload); } catch (final Exception ignored) {}
        }

        @Override
        public long bufferedAmount() {
            // NanoWSD writes synchronously to the socket OutputStream, so a slow
            // client backpressures the sender directly — there's no in-memory
            // queue to overflow. Always 0: the media throttle is a no-op on LAN.
            return 0L;
        }

        @Override
        public String getRemoteId() {
            return remoteIp;
        }

        @Override
        public String getHostHeader() {
            return hostHeader;
        }

        @Override
        public void close() {
            try { close(NanoWSD.WebSocketFrame.CloseCode.NormalClosure, "", false); }
            catch (final Exception ignored) {}
        }

        @Override
        protected void onOpen() {
            Log.d(TAG, "WebSocket opened");
        }

        @Override
        protected void onClose(NanoWSD.WebSocketFrame.CloseCode code, String reason, boolean initiatedByRemote) {
            hub.notifyTransportClosed(this, null);
        }

        @Override
        protected void onMessage(NanoWSD.WebSocketFrame frame) {
            final String rawMessage = frame.getTextPayload();
            handleMessage(this, rawMessage);
        }

        @Override
        protected void onPong(NanoWSD.WebSocketFrame pong) {}

        @Override
        protected void onException(IOException exception) {
            Log.w(TAG, "WebSocket error", exception);
        }
    }

    void handleMessage(final CompanionTransport conn, final String rawMessage) {
        try {
            final JSONObject envelope = new JSONObject(rawMessage);
            final String action = envelope.optString("action", null);
            if (action == null) {
                // Respond to client ping heartbeat
                if ("ping".equals(envelope.optString("type"))) {
                    conn.sendText("{\"type\":\"pong\"}");
                }
                return;
            }

            if ("pair".equals(action)) {
                final OnMessageListener l = hub.getMessageListener();
                if (l != null) {
                    l.onCompanionMessage(null, envelope, conn);
                }
                return;
            }

            if ("keepalive".equals(action)) {
                return;
            }

            if ("waiting".equals(action)) {
                final String sid = envelope.getString("sessionId");
                waitingSessions.put(sid, conn);
                Log.d(TAG, "Browser waiting: " + sid);
                try {
                    final JSONObject ack = new JSONObject();
                    ack.put("action", "waitingAck");
                    final byte[] qrKey = CompanionSSL.getQrEncryptionKey();
                    if (qrKey != null) {
                        ack.put("qrKey", android.util.Base64.encodeToString(qrKey, android.util.Base64.NO_WRAP));
                    }
                    conn.sendText(ack.toString());
                } catch (final Exception ignored) {}
                return;
            }

            if ("reconnect".equals(action)) {
                final String sid = envelope.getString("sessionId");
                // Single-shot resume: clients carrying a seq cursor pack it
                // into the reconnect envelope so we can replay missed events
                // inline immediately after the ack, instead of forcing the
                // browser to do a separate catchUp roundtrip. Legacy clients
                // simply omit the field and fall through to their explicit
                // catchUp call.
                final long lastSeq = envelope.optLong("lastSeq", -1L);
                final CompanionSession session =
                        DatabaseBackend.getInstance(service).getCompanionSession(sid);
                // Reject sessions that should already have been expired by
                // the 5-minute cleanup loop but still happen to live in the
                // DB (cleanup hasn't ticked yet, or the activity was closed
                // before the UI countdown could fire deleteSession). Without
                // this an idle session whose row hasn't been deleted yet
                // could be resurrected by a browser refresh and have its
                // lastActivity bumped to "now", effectively re-extending it.
                final boolean stale =
                        session != null
                                && !session.isKeepForever()
                                && (System.currentTimeMillis() - session.getLastActivity())
                                        > CompanionHub.getSessionExpiryMs();
                if (stale) {
                    Log.d(TAG, "Refusing reconnect for stale session: " + sid);
                    DatabaseBackend.getInstance(service).deleteCompanionSession(sid);
                    hub.sendError(conn, "Invalid session");
                    return;
                }
                if (session != null && session.isActive()) {
                    // Clean up dead connections for this session
                    for (final var entry : hub.connectedEntries()) {
                        if (sid.equals(entry.getValue()) && entry.getKey() != conn) {
                            if (!entry.getKey().isOpen()) {
                                hub.removeConnected(entry.getKey());
                            }
                        }
                    }
                    hub.putConnected(conn, sid);
                    if (session.getSessionKey() != null) {
                        hub.cacheSessionKey(sid, session.getSessionKey());
                    }
                    hub.cacheSession(sid, session);
                    // Capability: the web advertises inflate support on its
                    // reconnect frame (rides the earliest web->phone frame so this
                    // reconnect's own fat catch-up/delta is eligible; clientInfo
                    // would arrive too late). Set on the just-cached object.
                    session.setInflateCapable(envelope.optBoolean("zCapable", false));
                    Log.d(TAG, "Browser reconnected: " + sid);
                    final byte[] sessionKey = session.getSessionKey();
                    try {
                        final JSONObject ack = new JSONObject();
                        ack.put("action", "reconnected");
                        ack.put("currentSeq", hub.getCurrentSeq());
                        ack.put("sessionExpiryMs", CompanionHub.getSessionExpiryMs());
                        ack.put("keepForever", session.isKeepForever());
                        // Signals "I will replay events inline; you don't
                        // need to send a separate catchUp". Lets new clients
                        // skip the second roundtrip; old clients ignore.
                        if (lastSeq >= 0 && sessionKey != null) {
                            ack.put("inlineReplay", true);
                            // Capability flag: this build sends an
                            // inlineReplayDone sentinel after a clean replay so
                            // the browser can confirm it received the WHOLE
                            // stream (a silent mid-replay send failure otherwise
                            // still returns caughtUp=true, leaving the browser
                            // believing it's synced). Gated so an OLD browser —
                            // the web companion is hosted separately and may lag
                            // this build — simply ignores the unknown push, and
                            // a NEW browser only waits for the sentinel when the
                            // phone actually advertises it here.
                            ack.put("inlineReplayWithSentinel", true);
                        }
                        // Ack-ring: this build discloses withheld self-send seqs
                        // (seqAdvance frames), so the browser can safely run live
                        // gap detection. Always advertised on reconnect.
                        ack.put("seqAdvanceCapable", true);
                        conn.sendText(ack.toString());
                    } catch (final Exception ignored) {}
                    // Inline replay of missed events. catchUp() already
                    // handles the ring-overflow case by returning false;
                    // we signal that to the client so it falls back to a
                    // full delta sync. Replay frames are encrypted with
                    // the session key, same shape as live pushes.
                    if (lastSeq >= 0 && sessionKey != null) {
                        final boolean caughtUp =
                                hub.catchUp(conn, sid, sessionKey, lastSeq);
                        if (!caughtUp) {
                            try {
                                final JSONObject tooOld = new JSONObject();
                                tooOld.put("type", "catchUpTooOld");
                                hub.sendEncrypted(conn, tooOld, sessionKey);
                            } catch (final Exception ignored) {}
                        } else {
                            // Contiguity sentinel: the replay loop finished, so
                            // tell the browser the seq it should now hold. If a
                            // mid-replay send silently dropped a frame, the
                            // browser's _lastSeq stays below upToSeq and it
                            // falls back to a delta sync instead of trusting an
                            // incomplete replay. Sent last, so a dying socket
                            // that swallowed replay frames also swallows this —
                            // the browser then times out and delta-syncs.
                            try {
                                final JSONObject done = new JSONObject();
                                done.put("type", "inlineReplayDone");
                                done.put("upToSeq", hub.getCurrentSeq());
                                hub.sendEncrypted(conn, done, sessionKey);
                            } catch (final Exception ignored) {}
                        }
                    }
                    // Ensure CompanionManager is registered as listener (may be null after app restart)
                    if (hub.getMessageListener() == null) {
                        for (final var account : service.getAccounts()) {
                            if (account.isEnabled() && account.getXmppConnection() != null) {
                                account.getXmppConnection()
                                        .getManager(eu.siacs.conversations.xmpp.manager.CompanionManager.class)
                                        .registerAsListener();
                                break;
                            }
                        }
                    }
                    // Notify listener so CompanionManager can re-send presence, fetch stories, etc.
                    final OnMessageListener listener = hub.getMessageListener();
                    if (listener != null) {
                        listener.onCompanionConnected(sid, conn);
                    }
                } else {
                    hub.sendError(conn, "Invalid session");
                }
                return;
            }

            final String sessionId = hub.getSessionIdFor(conn);
            if (sessionId == null) {
                hub.sendError(conn, "Not authenticated");
                return;
            }

            final CompanionSession session = hub.getCachedSession(sessionId);
            if (session == null || !session.isActive()) {
                hub.sendError(conn, "Invalid session");
                return;
            }

            final long nowActivity = System.currentTimeMillis();
            session.setLastActivity(nowActivity);
            // Persist at most ~once/minute. The in-memory value stays exact for
            // the expiry check; the DB copy only needs coarse granularity for the
            // 1h expiry, and a synchronous SQLite write per inbound message
            // throttled first-pair / reconnect sync bursts on the dispatch thread.
            if (nowActivity - session.getLastActivityPersistedAt() >= 60_000L) {
                session.setLastActivityPersistedAt(nowActivity);
                DatabaseBackend.getInstance(service).updateCompanionSessionLastActivity(session);
            }

            if (envelope.has("encrypted")) {
                final JSONObject encrypted = envelope.getJSONObject("encrypted");
                final byte[] plaintext = decrypt(
                        encrypted.getString("nonce"),
                        encrypted.getString("box"),
                        session.getSessionKey());
                final JSONObject payload =
                        new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
                dispatchToListener(sessionId, payload, conn);
            } else {
                dispatchToListener(sessionId, envelope, conn);
            }
        } catch (final Exception e) {
            Log.e(TAG, "Error processing message", e);
            hub.sendError(conn, "Processing error");
        }
    }

    private void dispatchToListener(final String sessionId, final JSONObject payload, final CompanionTransport conn) {
        if (hub.getMessageListener() == null) {
            for (final var account : service.getAccounts()) {
                if (account.isEnabled() && account.getXmppConnection() != null) {
                    account.getXmppConnection()
                            .getManager(eu.siacs.conversations.xmpp.manager.CompanionManager.class)
                            .registerAsListener();
                    break;
                }
            }
        }
        final OnMessageListener l = hub.getMessageListener();
        if (l != null) {
            l.onCompanionMessage(sessionId, payload, conn);
        }
    }

    // ===== Public API for CompanionManager =====

    public CompanionTransport getWaitingConnection(final String sessionId) {
        return waitingSessions.remove(sessionId);
    }

    // ===== Hub delegations (kept so call sites in CompanionManager etc. don't change) =====

    public void notifyTransportClosed(final CompanionTransport transport, final String hintSessionId) {
        hub.notifyTransportClosed(transport, hintSessionId);
    }

    public void registerSession(final CompanionTransport conn, final String sessionId) {
        hub.registerSession(conn, sessionId);
    }

    public CompanionSession getCachedSession(final String sessionId) {
        return hub.getCachedSession(sessionId);
    }

    public void sendPlain(final CompanionTransport conn, final JSONObject json) {
        hub.sendPlain(conn, json);
    }

    public void terminateSession(final String sessionId) {
        hub.terminateSession(sessionId);
    }

    public void sendEncryptedBinary(
            final CompanionTransport conn, final JSONObject header,
            final byte[] plaintext, final byte[] sessionKey) {
        hub.sendEncryptedBinary(conn, header, plaintext, sessionKey);
    }

    public void sendEncrypted(final CompanionTransport conn, final JSONObject data, final byte[] sessionKey) {
        hub.sendEncrypted(conn, data, sessionKey);
    }

    // Response send: deflate-before-encrypt when inflateCapable + big + reqId, then
    // ship as a binary t:'j' frame (all companion clients decode binary now). This
    // wrapper is the live path for all CompanionManager response sites
    // (getWebSocketServer() returns this server).
    public void sendEncryptedMaybeCompressed(final CompanionTransport conn, final JSONObject data,
                                             final byte[] sessionKey, final boolean inflateCapable) {
        hub.sendEncryptedMaybeCompressed(conn, data, sessionKey, inflateCapable);
    }

    public void sendToSession(final String sessionId, final JSONObject data, final byte[] sessionKey) {
        hub.sendToSession(sessionId, data, sessionKey);
    }

    public void broadcastToAllSessions(final JSONObject data, final DatabaseBackend db) {
        hub.broadcastToAllSessions(data, db);
    }

    public void broadcastToOtherSessions(final JSONObject data, final DatabaseBackend db,
                                         final String excludeSessionId) {
        hub.broadcastToOtherSessions(data, db, excludeSessionId);
    }

    // Live-only (seq-less, unrecorded) fan-out for ephemeral call signaling that
    // must not be replayed on reconnect catch-up. See CompanionHub#broadcastLiveOnly.
    public void broadcastLiveOnly(final JSONObject data, final DatabaseBackend db) {
        hub.broadcastLiveOnly(data, db, null);
    }

    public void broadcastLiveOnlyToOthers(final JSONObject data, final DatabaseBackend db,
                                          final String excludeSessionId) {
        hub.broadcastLiveOnly(data, db, excludeSessionId);
    }

    public long getCurrentSeq() { return hub.getCurrentSeq(); }

    public boolean catchUp(final CompanionTransport socket, final String sessionId,
                           final byte[] sessionKey, final long lastSeq) {
        return hub.catchUp(socket, sessionId, sessionKey, lastSeq);
    }

    // ===== Listener-local helpers =====

    private byte[] decrypt(final String nonceBase64, final String boxBase64, final byte[] sessionKey)
            throws Exception {
        final byte[] nonce = Base64.decode(nonceBase64, Base64.NO_WRAP);
        final byte[] box = Base64.decode(boxBase64, Base64.NO_WRAP);
        final byte[] plaintext = NaClCrypto.secretboxOpen(box, nonce, sessionKey);
        if (plaintext == null) throw new SecurityException("Decryption failed");
        return plaintext;
    }

    private Response corsResponse(final Response response) {
        response.addHeader("Access-Control-Allow-Origin", "*");
        response.addHeader("Access-Control-Allow-Methods", "GET, OPTIONS");
        response.addHeader("Access-Control-Allow-Headers", "*");
        response.addHeader("Cache-Control", "no-cache");
        return response;
    }

    // NanoHTTPD negotiates gzip via this hook (gated on the client's
    // Accept-Encoding), but its default only covers text/* and */json — so the
    // 908 KB application/javascript bundle (app.js) plus SVG/XML/manifest went
    // out UNCOMPRESSED. Gzip cuts the JS ~4-5x; since the phone itself serves
    // this over LAN/relay, that saves upload bandwidth + battery on every load
    // and turns multi-second first paints into sub-second ones.
    @Override
    protected boolean useGzipWhenAccepted(final NanoHTTPD.Response r) {
        final String mime = r.getMimeType();
        if (mime == null) return false;
        final String m = mime.toLowerCase(java.util.Locale.US);
        return m.contains("text/")
                || m.contains("json")
                || m.contains("javascript")
                || m.contains("xml")
                || m.contains("image/svg");
    }

    private String getMimeType(final String uri) {
        final int dot = uri.lastIndexOf('.');
        if (dot >= 0) {
            final String ext = uri.substring(dot + 1).toLowerCase();
            final String mime = MIME_TYPES.get(ext);
            if (mime != null) return mime;
        }
        return "application/octet-stream";
    }
}
