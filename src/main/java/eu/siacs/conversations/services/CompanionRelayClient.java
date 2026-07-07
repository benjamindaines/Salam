package eu.siacs.conversations.services;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Outbound WebSocket to a companion relay (see /relay/server.js). Acts as the
 * phone-side mirror of the inbound NanoWSD socket inside
 * {@link CompanionHttpServer}: identifies itself with a phone hello, waits for
 * the relay's {@code bridged} signal, then funnels every subsequent text
 * frame through {@link CompanionHttpServer#handleMessage(CompanionTransport, String)}
 * — the same dispatcher that LAN-mode sockets use.
 */
public class CompanionRelayClient implements CompanionTransport {

    private static final String TAG = "CompanionRelay";

    /**
     * Notified when the relay terminally rejects a pairing attempt (whitelist,
     * invalid sid, etc.). The CompanionActivity registers a listener to show
     * the user a real error and clean up the orphan session row. Static so the
     * activity doesn't have to plumb a callback through the relay-client
     * registry — only one activity is in the foreground at a time anyway.
     */
    public interface OnPairingErrorListener {
        void onPairingError(String sessionId, String reason);
    }

    private static volatile OnPairingErrorListener pairingErrorListener;

    public static void setPairingErrorListener(final OnPairingErrorListener l) {
        pairingErrorListener = l;
    }

    private static final OkHttpClient HTTP_CLIENT =
            new OkHttpClient.Builder()
                    // No pingInterval. OkHttp's WS-level ping mechanism produced
                    // false-positive timeouts during heavy upload bursts:
                    // sentPingCount - receivedPongCount would drift past 0 when
                    // the writer thread was backed up with file chunks, OkHttp
                    // would self-fail the socket with code 1001, and the bridge
                    // would thrash for no real reason. App-level keepalive runs
                    // end-to-end through the relay (browser → phone every 15s,
                    // phone replies with pong) and that, plus the browser's own
                    // 15s pong watchdog in PhoneConnection, is the actual
                    // liveness signal we rely on. A genuinely dead WS is
                    // detected at the browser end and propagated to the phone
                    // via the relay's peer_closed mechanism — onClosed then
                    // triggers our reconnect loop within ~1s.
                    .readTimeout(0, TimeUnit.SECONDS)
                    // Never compress OUTBOUND WS frames. OkHttp negotiates
                    // permessage-deflate by default, so every frame we sent
                    // above ~1KB was being zlib-deflated on this (often weak)
                    // phone CPU — including 64KB media chunks that are already
                    // NaCl-encrypted, i.e. incompressible: pure wasted cycles
                    // (and deflate output ≥ input). A large image = dozens of
                    // useless deflate passes on the device. Setting the
                    // compress-threshold to MAX disables outbound compression
                    // entirely; the extension is still negotiated so inbound
                    // relay→phone frames still inflate (cheap). The delta JSON
                    // we upload is still compressed for the metered relay→
                    // browser leg by the relay itself, so the only cost here is
                    // a slightly larger phone→relay uplink for JSON — a good
                    // trade on a CPU-bound phone with working wifi.
                    .minWebSocketMessageToCompress(Long.MAX_VALUE)
                    .build();

    // Fast early climb (so a brief relay blip reconnects quickly) that then
    // stretches to a long cap — a genuinely dead/unreachable relay must NOT be
    // retried every ~5s forever, which is a modem/CPU wake storm on a battery-
    // powered phone. Real delay = ladder[attempt] * jitter (see reconnect).
    // Cap at 120s, not 300s: nothing wakes this client when the RELAY comes
    // back (wake() only fires on phone-side network changes), so after a
    // relay restart/deploy the cap is the worst-case dead air while the
    // browser polls a healthy relay. A dead-relay retry every ~2min is a few
    // KB and only runs while a paired session exists.
    private static final long[] BACKOFF_MS = {
            1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 60_000L, 120_000L};

    /** Jitter window around BACKOFF_MS — 0.7x–1.3x to avoid thundering herd. */
    private static final double JITTER_MIN_FACTOR = 0.7;
    private static final double JITTER_RANGE = 0.6;

    /** Error reasons the relay sends that mean "don't retry; surface to user".
     *  Everything not in this set is transient and goes through the normal
     *  backoff path (e.g. phone_already_present while the OS finishes
     *  tearing down a previous socket). */
    private static final Set<String> PERMANENT_REJECTS = Set.of(
            "hello_rejected",
            "domain_not_allowed",
            "invalid_hello_fields",
            "invalid_sid",
            "missing_identity",
            "invalid_signature",
            "identity_changed",
            "hello_too_large",
            "sid_routing_mismatch");

    private final CompanionHttpServer server;
    private final String sessionId;
    private final String jid;
    private final String relayUrl;
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor();

    private volatile WebSocket ws;
    private volatile boolean bridged;
    /** True between WS-open and challenge-response — phase guard so an
     *  unsolicited "bridged" or "waiting" can't slip past auth. */
    private volatile boolean challengeReceived;
    /** Tracks whether we've already invoked server.registerSession for
     *  this connection. Set true either by the bridged-action handler
     *  or the pre-bridge encrypted-envelope path; reset by
     *  handleDisconnect alongside bridged/challengeReceived. */
    private volatile boolean postHandshakeRegistered;
    private volatile boolean stopped;
    private int reconnectAttempt;
    /**
     * Optional payload sent immediately after the relay reports {@code bridged}.
     * Used by the fresh-pair flow to deliver the {@code paired} envelope —
     * encrypted with the freshly derived session key — to the waiting browser.
     */
    private volatile String pendingInitialPayload;

    /**
     * A relay-directed control frame ({@code bufferedDelete}) stashed while the
     * socket is still connecting, to be flushed the moment the phone↔relay
     * handshake reaches waiting/bridged. Lets a sign-out requested when the
     * client was just brought up fresh (e.g. exempted onto a metered Wi-Fi-only
     * network for a pending delete) still ship, instead of being dropped
     * because the socket wasn't authenticated yet. Sent to the relay, which
     * queues it for the browser — the browser needn't be online.
     */
    private volatile String pendingRelayControlFrame;

    /**
     * True between the handshake reaching waiting/bridged (relay accepted our
     * signed hello) and the next disconnect — i.e. "the relay will accept a
     * control frame from us right now". Distinct from {@link #isRelayWsAlive()}
     * (ws != null), which is also true DURING the pre-hello handshake, when a
     * send would be rejected. Used to decide send-now vs stash-and-flush for
     * the sign-out bufferedDelete.
     */
    private volatile boolean relayAuthenticated;

    /**
     * App-level keepalive cadence. The phone-side OkHttp client runs no
     * WS-protocol ping (see HTTP_CLIENT comment), and the relay does not
     * ping the phone post-bridge — so without this the phone↔relay socket
     * depends entirely on the browser's relayed ping, which slows to 60s
     * (and gets timer-throttled) while the browser tab is backgrounded,
     * letting a NAT/middlebox reap the idle socket ("Broken pipe"). A 25s
     * app-level ping keeps the segment warm independently: the relay
     * answers it locally pre-bridge and forwards it post-bridge (the
     * browser swallows it), so a frame crosses phone↔relay every 25s —
     * well inside common NAT idle windows.
     */
    private static final long KEEPALIVE_INTERVAL_S = 25;
    /**
     * Half-open detector: if no inbound traffic from the relay for this
     * many ms while we believe we're connected, force a reconnect. The
     * relay reflects our 25 s app-level ping locally — pre-bridge AND
     * post-bridge (the relay answers our own ping with a pong on the
     * phone↔relay segment; see server.js) — so a working socket sees
     * inbound every ~25 s regardless of the browser's tab state. (Before
     * that relay-side reflection the post-bridge floor was the browser's
     * ping, which slows to 60 s while its tab is hidden, forcing a loose
     * 70 s threshold.) 50 s = 2 cycles, safe against a single missed ping;
     * longer means the segment is dead even though OkHttp hasn't noticed
     * yet (NAT reap during Doze, carrier handoff, silent relay crash).
     */
    private static final long STALE_THRESHOLD_MS = 50_000L;
    /**
     * Used by {@link #wake()}: when an XMPP account comes back online (the
     * network likely just changed), a socket that still believes it's
     * bridged is suspect. If it hasn't seen inbound for longer than one
     * keepalive cycle, tear it down and reconnect now instead of waiting
     * out {@link #STALE_THRESHOLD_MS}. A live socket refreshes traffic every
     * ~25 s, so a healthy connection is never torn down here.
     */
    private static final long WAKE_STALE_THRESHOLD_MS = 30_000L;
    private volatile ScheduledFuture<?> keepAliveFuture;
    /** Last time the relay sent us anything on this socket (any text
     *  frame counts, including pong). Stamped on onOpen so the first
     *  watchdog tick has a grace period. */
    private volatile long lastTrafficAtMs;

    /** Pending deferred {@link #connect()} from {@link #scheduleReconnect};
     *  tracked so {@link #wake()} can cancel it instead of letting it fire a
     *  duplicate connection after wake() already kicked one. */
    private volatile ScheduledFuture<?> reconnectFuture;

    private final Context context;

    public CompanionRelayClient(
            final CompanionHttpServer server,
            final Context context,
            final String sessionId,
            final String jid,
            final String relayUrl) {
        this.server = server;
        this.context = context;
        this.sessionId = sessionId;
        this.jid = jid;
        this.relayUrl = relayUrl;
    }

    /** Set a JSON payload to send right after the relay bridges us. */
    public void setInitialPayload(final JSONObject payload) {
        this.pendingInitialPayload = payload != null ? payload.toString() : null;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getRelayUrl() {
        return relayUrl;
    }

    /**
     * True once {@link #stop()} or {@link #markStoppedQuietly()} has been
     * called. A stopped client never reconnects on its own — callers that
     * cache clients by session id must check this and re-instantiate
     * rather than re-using a stopped instance.
     */
    public boolean isStopped() {
        return stopped;
    }

    public synchronized void start() {
        if (stopped || ws != null) return;
        connect();
    }

    public synchronized void stop() {
        stopped = true;
        relayAuthenticated = false;
        // scheduler.shutdownNow() below cancels any in-flight reconnect task,
        // so we don't need to track the ScheduledFuture separately.
        final WebSocket socket = ws;
        ws = null;
        if (socket != null) {
            try { socket.close(1000, "client_stop"); } catch (final Exception ignored) {}
        }
        scheduler.shutdownNow();
    }

    /**
     * Mark this client as stopped without tearing down its WebSocket. Used
     * by {@code CompanionHttpServer.terminateSession} so it can send the
     * graceful {@code {"action":"end"}} envelope through the relay
     * (which currently IS this transport) BEFORE the socket is closed —
     * the regular {@link #stop()} closes immediately and the envelope
     * never makes it through. The eventual {@link #close()} call from
     * the send-then-close executor task will route through {@link #stop()}
     * and shut down the scheduler.
     */
    public synchronized void markStoppedQuietly() {
        stopped = true;
    }

    private synchronized void connect() {
        if (stopped) return;
        // Wi-Fi-only gate: never open a relay socket over a metered network. This is
        // the REQUIRED leak-guard — every socket open (start/wake/scheduleReconnect)
        // funnels through connect(), so even our own backoff in the window before
        // wakeCompanionRelayClients stops us cannot spend mobile data. Not a stop():
        // we stay alive so a later wake() on unmetered Wi-Fi reconnects us.
        // EXCEPTION: a session the user just asked to sign out (pending delete) is
        // exempt (shouldSuppressRelayForSession), so its bufferedDelete can still
        // be delivered to the relay over metered data — a deliberate sign-out
        // shouldn't stall until the phone is back on Wi-Fi.
        if (context instanceof XmppConnectionService svc && svc.shouldSuppressRelayForSession(sessionId)) {
            Log.d(TAG, "Relay connect suppressed on metered network sid=" + sessionId);
            return;
        }
        // Single-flight guard. A socket for this sid is already handshaking or
        // established whenever ws != null (handleDisconnect nulls it on every
        // terminal close/failure, so a non-null ws always means "attempt in
        // flight"). Opening a second socket races them through this instance's
        // SHARED challenge state (challengeReceived): the relay challenges both,
        // one logs "Unexpected second challenge" and never completes its hello,
        // the relay kills it at hello_timeout (10s) and evicts a now-zombie
        // socket — the bridge-churn / flap window seen in the logs. The relay's
        // hello_timeout and OkHttp's own timeouts guarantee a stuck socket
        // eventually terminates -> handleDisconnect -> ws=null -> reconnect, so
        // this can't wedge.
        if (ws != null) {
            Log.d(TAG, "connect() skipped — socket already in flight sid=" + sessionId);
            return;
        }
        // Use XMPP account state as the network-up proxy. If no enabled
        // account is OnlineAndConnected, the device either has no usable
        // network or is in a state where outbound long-lived sockets
        // won't work (captive portal, blackhole AP, etc.) — burning a
        // doomed TCP SYN every 60s wakes the radio for nothing. Skip
        // the attempt; the wake hook in CompanionHub.wakeRelayClients
        // will fire us immediately when an account comes back online.
        if (!anyAccountOnline()) {
            Log.d(TAG, "Deferring relay connect — no account online yet");
            scheduleReconnect("no_account_online");
            return;
        }
        // Append sid as a query param so a sticky-by-sid load balancer can
        // hash on it and land both halves of the pair on the same worker.
        // Single-process relays ignore it; the relay validates the hello's
        // sid matches the query. The browser already encodes the sid in
        // the relayUrl it shipped via QR, so check before appending —
        // doubling it produces `?sid=X&sid=X` which works but is ugly
        // and breaks load-balancer hashes that consider the full query.
        final String url = relayUrl.contains("sid=")
                ? relayUrl
                : relayUrl + (relayUrl.contains("?") ? "&" : "?") + "sid=" + sessionId;
        final Request request = new Request.Builder().url(url).build();
        Log.d(TAG, "Connecting to relay: " + url);
        ws = HTTP_CLIENT.newWebSocket(request, new RelayListener());
    }

    private boolean anyAccountOnline() {
        if (!(context instanceof XmppConnectionService svc)) return true;
        for (final var account : svc.getAccounts()) {
            if (account.isEnabled() && account.isOnlineAndConnected()) return true;
        }
        return false;
    }

    /**
     * Called by {@link CompanionHub#wakeRelayClients()} when an XMPP
     * account transitions to ONLINE. Cancels any pending backoff and
     * attempts to connect right now — otherwise we'd wait up to 5s
     * (the top of BACKOFF_MS) for the next scheduled tick.
     */
    public synchronized void wake() {
        if (stopped) return;
        if (ws != null) {
            // wake() means an XMPP account just transitioned to ONLINE / the
            // network changed / Doze lifted. A socket that still believes
            // it's up may actually be half-open (NAT reap / carrier handoff
            // with no FIN) — and this applies to UNBRIDGED (waiting) sockets
            // just as much as bridged ones: a Dozing phone's waiting socket
            // is reaped by the relay at 40s of silence, the phone keeps
            // ws != null, and every wake() used to no-op on it (connect()'s
            // single-flight guard bounced the fall-through too), leaving the
            // browser at "Waiting for your phone" indefinitely. If the socket
            // hasn't seen inbound traffic within one keepalive cycle, don't
            // trust it: tear it down and reconnect immediately via the
            // fall-through below. A healthy waiting socket stays a 0-byte
            // no-op here (the relay reflects our pre-bridge pings, so its
            // idle stays under one keepalive interval).
            final long idleMs = SystemClock.elapsedRealtime() - lastTrafficAtMs;
            if (idleMs <= WAKE_STALE_THRESHOLD_MS) return; // genuinely connected
            Log.w(TAG, "wake() on stale socket idle=" + idleMs + "ms bridged=" + bridged
                    + " — forcing reconnect sid=" + sessionId);
            final WebSocket dead = ws;
            try { if (dead != null) dead.close(1001, "wake_stale"); } catch (final Exception ignored) {}
            handleDisconnect("wake_stale");
            // handleDisconnect scheduled a delayed reconnect; the tail below
            // cancels it and connects right now (wake()'s whole purpose).
        }
        reconnectAttempt = 0;
        // Cancel any pending scheduled reconnect (e.g. a no_account_online
        // deferral) — otherwise it fires a second connect() right after the
        // immediate one below, churning a duplicate WebSocket.
        final ScheduledFuture<?> pending = reconnectFuture;
        reconnectFuture = null;
        if (pending != null) {
            pending.cancel(false);
        }
        try {
            scheduler.execute(this::connect);
        } catch (final java.util.concurrent.RejectedExecutionException ignored) { /* stopped */ }
    }

    private synchronized void scheduleReconnect(final String why) {
        if (stopped) return;
        // Cancel any already-pending reconnect before scheduling a new one.
        // Without this, two scheduleReconnect calls (e.g. a no_account_online
        // deferral racing a fresh disconnect, or repeated deferrals before the
        // account comes online) each leave a LIVE timer — only the field
        // reference is overwritten, not the prior future — so multiple timers
        // later fire concurrent connect() calls. wake() cancels just one
        // pending future; this keeps the invariant at the source: at most one
        // reconnect is ever scheduled.
        if (reconnectFuture != null) {
            reconnectFuture.cancel(false);
            reconnectFuture = null;
        }
        // Jitter ±30% so the entire fleet doesn't synchronously retry after
        // a relay restart — without it every paired phone hits second 1,
        // then 2, then 5… in lockstep.
        final long base = BACKOFF_MS[Math.min(reconnectAttempt, BACKOFF_MS.length - 1)];
        final long delay = (long) (base * (JITTER_MIN_FACTOR + Math.random() * JITTER_RANGE));
        reconnectAttempt++;
        Log.d(TAG, "Reconnect in " + delay + "ms (reason=" + why + ", attempt=" + reconnectAttempt + ")");
        try {
            reconnectFuture = scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
        } catch (final java.util.concurrent.RejectedExecutionException ignored) { /* stopped */ }
    }

    /**
     * Begin the app-level keepalive on {@code socket}. Each tick sends a
     * plaintext {@code {"type":"ping"}} so the phone↔relay TCP segment
     * never goes idle long enough to be reaped. No-op once the socket is
     * no longer the live one (a stale listener must not pump a dead WS).
     */
    private synchronized void startKeepAlive(final WebSocket socket) {
        stopKeepAlive();
        if (stopped) return;
        scheduleKeepAliveTick(socket, KEEPALIVE_INTERVAL_S * 1000L);
    }

    /**
     * Idle-based keepalive: the ping only fires after a full interval of
     * inbound SILENCE. While the browser side is active its own relayed 25s
     * ping (or real frames) keeps the phone↔relay segment warm, and our
     * unconditional self-ping just stacked a redundant ping+pong pair on the
     * metered leg every cycle. A tick that finds recent traffic sleeps out
     * the remainder instead — worst-case segment quiet stays exactly one
     * interval. Self-rescheduling single-shot (not fixedDelay) so the sleep
     * can stretch; stopKeepAlive/socket-swap invalidate the chain via the
     * socket != ws guard.
     */
    private synchronized void scheduleKeepAliveTick(final WebSocket socket, final long delayMs) {
        if (stopped || socket != ws) return;
        try {
            keepAliveFuture = scheduler.schedule(() -> {
                if (stopped || socket != ws) return;
                // Half-open guard: if the relay hasn't sent us anything
                // for STALE_THRESHOLD_MS we can't trust the socket — force
                // a reconnect through the normal disconnect path. Without
                // this, a dead segment can pin bridged=true forever and
                // wake() will short-circuit on the (ws != null && bridged)
                // check, leaving the user with a stale "Active" badge and
                // no actual connectivity.
                final long idleMs = SystemClock.elapsedRealtime() - lastTrafficAtMs;
                if (idleMs > STALE_THRESHOLD_MS) {
                    Log.w(TAG, "Relay socket idle " + idleMs + "ms — forcing reconnect sid=" + sessionId);
                    try { socket.close(1001, "stale"); } catch (final Exception ignored) {}
                    handleDisconnect("stale_no_traffic");
                    return;
                }
                final long intervalMs = KEEPALIVE_INTERVAL_S * 1000L;
                if (idleMs < intervalMs) {
                    // Segment demonstrably warm — check back when the current
                    // silence would reach a full interval.
                    scheduleKeepAliveTick(socket, intervalMs - idleMs);
                    return;
                }
                try { socket.send("{\"type\":\"ping\"}"); }
                catch (final Exception ignored) { /* dead socket — onFailure handles it */ }
                scheduleKeepAliveTick(socket, intervalMs);
            }, delayMs, TimeUnit.MILLISECONDS);
        } catch (final java.util.concurrent.RejectedExecutionException ignored) {
            /* scheduler already shut down by stop() */
        }
    }

    private synchronized void stopKeepAlive() {
        final ScheduledFuture<?> f = keepAliveFuture;
        keepAliveFuture = null;
        if (f != null) {
            f.cancel(false);
        }
    }

    // ===== CompanionTransport =====

    @Override
    public void sendText(final String payload) {
        final WebSocket socket = ws;
        if (socket == null) return;
        try { socket.send(payload); } catch (final Exception ignored) {}
    }

    /**
     * Deliver a relay-directed control frame (the sign-out {@code bufferedDelete})
     * robustly regardless of the socket's state: send it now if the relay has
     * accepted our hello, otherwise stash it to flush the moment the handshake
     * next reaches waiting/bridged. Covers all the "can't send yet" states —
     * connecting (pre-hello), reconnect backoff (ws == null), and a freshly
     * (re)started client — that a bare {@link #sendText(String)} would silently
     * drop on a null/pre-auth socket.
     */
    public synchronized void sendOrStashRelayControlFrame(final String frame) {
        if (frame == null) return;
        final WebSocket socket = ws;
        if (relayAuthenticated && socket != null) {
            boolean sent = false;
            try { sent = socket.send(frame); } catch (final Exception ignored) {}
            // send() returns false when the frame won't be enqueued (socket
            // closing) — keep it stashed so the next authenticated handshake
            // re-delivers, rather than losing the user's sign-out.
            pendingRelayControlFrame = sent ? null : frame;
        } else {
            pendingRelayControlFrame = frame;
        }
    }

    /** Mark the socket authenticated (relay accepted our hello) and flush any
     *  stashed control frame — atomically w.r.t. {@link
     *  #sendOrStashRelayControlFrame(String)} (both {@code synchronized(this)})
     *  so a frame stashed the instant auth lands can't be missed by the flush
     *  and then stranded on an idle authenticated socket. Clears the stash only
     *  on a confirmed enqueue, so a failed send survives to the next flush. */
    private synchronized void markAuthenticatedAndFlush(final WebSocket socket) {
        relayAuthenticated = true;
        final String frame = pendingRelayControlFrame;
        if (frame == null) return;
        boolean sent = false;
        try { sent = socket.send(frame); } catch (final Exception ignored) {}
        if (sent) pendingRelayControlFrame = null;
    }

    @Override
    public void sendBinary(final byte[] payload) {
        final WebSocket socket = ws;
        if (socket == null) return;
        try { socket.send(okio.ByteString.of(payload)); } catch (final Exception ignored) {}
    }

    @Override
    public long bufferedAmount() {
        final WebSocket socket = ws;
        return socket != null ? socket.queueSize() : 0L;
    }

    @Override
    public boolean isOpen() {
        return ws != null && bridged;
    }

    /**
     * True when the phone↔relay WS handshake is up, regardless of whether
     * the browser side is currently bridged. Use this when you want to
     * know "can I queue a relay-routed control envelope right now" —
     * bufferedDelete / bufferedEnd are valid even with the browser offline
     * because the relay holds them in memory until the browser shows up.
     * {@link #isOpen()} is too strict for that path because it also
     * insists on browser-bridged.
     */
    public boolean isRelayWsAlive() {
        return ws != null;
    }

    @Override
    public void close() {
        stop();
    }

    @Override
    public String getRemoteId() {
        // No real remote-IP here — the relay URL is the closest stand-in for
        // session-name defaulting.
        return relayUrl;
    }

    @Override
    public String getHostHeader() {
        return null;
    }

    // ===== WS listener =====

    private final class RelayListener extends WebSocketListener {
        /**
         * Returns true if this listener's socket is still the current one
         * for the outer client. After a reconnect, the previous listener
         * may still fire callbacks — OkHttp drains queued frames from the
         * dead WS's receive buffer before delivering onFailure/onClosed —
         * and those stale callbacks must not touch the now-different
         * state machine of the new connection.
         */
        private boolean isCurrent(final WebSocket socket) {
            return socket == ws;
        }

        @Override
        public void onOpen(final WebSocket socket, final Response response) {
            if (!isCurrent(socket)) { try { socket.cancel(); } catch (final Exception ignored) {} return; }
            // Wait for the relay's {action:"challenge", nonce} before sending
            // hello — we need the nonce to sign so the relay can verify
            // identity-key ownership.
            Log.d(TAG, "Relay WS open, awaiting challenge sid=" + sessionId);
            lastTrafficAtMs = SystemClock.elapsedRealtime();
            startKeepAlive(socket);
        }

        @Override
        public void onMessage(final WebSocket socket, final String text) {
            if (!isCurrent(socket)) return;
            lastTrafficAtMs = SystemClock.elapsedRealtime();
            // Relay → phone receipt for a bufferedDelete we shipped. Handled
            // BEFORE the bridged split because it arrives in EITHER state — in
            // the primary Wi-Fi-only + browser-offline case the relay acks while
            // we're still in 'waiting' (bridged == false), so below the split it
            // would be routed into handleHandshake and dropped as an unexpected
            // pre-bridge message. The relay emits this after queuing the request
            // (and forwarding it to a bridged browser); the sender already set
            // pendingDeleteAt, and the bootTs replay path covers a forgetful relay.
            if (text.length() < 128 && text.indexOf("bufferedDeleteAck") >= 0) {
                try {
                    final JSONObject env = new JSONObject(text);
                    if ("bufferedDeleteAck".equals(env.optString("action", null))) {
                        Log.d(TAG, "Relay acked bufferedDelete sid=" + env.optString("sid", null));
                        // The relay now durably holds the sign-out for the
                        // browser, so on a Wi-Fi-only phone that only opened this
                        // metered-exempt socket to deliver it (browser offline →
                        // no imminent confirm), drop it now instead of paying
                        // keepalives until the next network re-eval. Keep it up
                        // when the browser is bridged (it'll confirm) or we're not
                        // on a suppressed metered network.
                        if (!bridged && context instanceof XmppConnectionService svc
                                && svc.shouldSuppressRelayForMetered()) {
                            Log.d(TAG, "Dropping metered-exempt socket after delete ack sid=" + sessionId);
                            stop();
                        }
                        return;
                    }
                } catch (final Exception ignored) {}
            }
            if (!bridged) {
                handleHandshake(socket, text);
                return;
            }
            // Relay control envelopes that arrive post-bridge. Two
            // tracks updated here:
            //   1. Browser IP — stamped on bridged / peer_back. May be
            //      replaced with a new value, never cleared (a blank IP
            //      on a disconnected session is worse than a stale one).
            //   2. Browser-bridged flag — set on bridged / peer_back,
            //      cleared on peer_gone (browser side). Drives whether
            //      the linked-devices UI shows "Active" or falls through
            //      to the idle / disconnected branches.
            if (text.length() < 256
                    && (text.indexOf("peer_back") >= 0
                            || text.indexOf("\"bridged\"") >= 0
                            || text.indexOf("peer_gone") >= 0)) {
                try {
                    final JSONObject env = new JSONObject(text);
                    final String type = env.optString("type", null);
                    final String act = env.optString("action", null);
                    final String role = env.optString("role", null);
                    if ("peer_gone".equals(type) && "browser".equals(role)) {
                        if (server != null) {
                            try { server.getHub().setRelayBrowserBridged(sessionId, false); }
                            catch (final Exception ignored) {}
                            // Stamp the relay's "left at" timestamp so the
                            // linked-devices UI can show "Last seen X ago".
                            // Best-effort — relay omits the field on older
                            // builds, in which case leftAt stays unset.
                            final long leftAt = env.optLong("leftAt", 0L);
                            if (leftAt > 0) {
                                try { server.getHub().setRelayBrowserLeftAt(sessionId, leftAt); }
                                catch (final Exception ignored) {}
                            }
                        }
                    } else {
                        final boolean fromBrowser =
                                ("peer_back".equals(type) && "browser".equals(role))
                                        || "bridged".equals(act);
                        if (fromBrowser) {
                            final String peerIp = env.optString("peerIp", null);
                            if (peerIp != null && !peerIp.isEmpty() && server != null) {
                                try { server.getHub().setRelayPeerIp(sessionId, peerIp); }
                                catch (final Exception ignored) {}
                            }
                            if (server != null) {
                                try { server.getHub().setRelayBrowserBridged(sessionId, true); }
                                catch (final Exception ignored) {}
                            }
                        }
                    }
                } catch (final Exception ignored) {}
            }
            // Post-bridge: dispatch through the same handler the LAN flow uses
            try {
                server.handleMessage(CompanionRelayClient.this, text);
            } catch (final Exception e) {
                Log.e(TAG, "handleMessage threw", e);
            }
        }

        @Override
        public void onMessage(final WebSocket socket, final ByteString bytes) {
            if (!isCurrent(socket)) return;
            // Companion protocol is JSON over text frames. Binary is unexpected.
            Log.w(TAG, "Unexpected binary frame from relay, ignoring");
        }

        @Override
        public void onClosing(final WebSocket socket, final int code, final String reason) {
            if (!isCurrent(socket)) { try { socket.close(1000, null); } catch (final Exception ignored) {} return; }
            Log.d(TAG, "Relay WS closing: " + code + " " + reason);
            try { socket.close(1000, null); } catch (final Exception ignored) {}
        }

        @Override
        public void onClosed(final WebSocket socket, final int code, final String reason) {
            if (!isCurrent(socket)) return;
            handleDisconnect("closed:" + code + ":" + reason);
        }

        @Override
        public void onFailure(final WebSocket socket, final Throwable t, final Response response) {
            if (!isCurrent(socket)) return;
            Log.w(TAG, "Relay WS failure: " + t.getMessage());
            handleDisconnect("failure");
        }
    }

    private void sendSignedHello(final WebSocket socket, final String nonceBase64) {
        try {
            final byte[] nonce = android.util.Base64.decode(nonceBase64, android.util.Base64.NO_WRAP);
            final org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters priv =
                    CompanionIdentity.privateKey(context);
            final byte[] sig = CompanionIdentity.sign(priv, nonce);
            final JSONObject hello = new JSONObject();
            hello.put("role", "phone");
            hello.put("sid", sessionId);
            // Ship every currently-enabled account JID so the relay can
            // accept the pairing if any one of them is on its allowlist.
            // Previously we sent only the pairing-time account, which meant
            // a multi-account user whose default account wasn't in the
            // allowlist got rejected even though one of their other
            // accounts would have been accepted. The pairing-time `jid`
            // stays in the field for relays that haven't been updated yet
            // (backwards-compat); new relays prefer the array.
            final org.json.JSONArray jids = new org.json.JSONArray();
            final java.util.Set<String> seen = new java.util.HashSet<>();
            try {
                if (context instanceof XmppConnectionService svc) {
                    for (final var account : svc.getAccounts()) {
                        if (!account.isEnabled()) continue;
                        final String bareJid = account.getJid().asBareJid().toString();
                        if (bareJid != null && seen.add(bareJid)) {
                            jids.put(bareJid);
                        }
                    }
                }
            } catch (final Exception ignored) {}
            if (jid != null && seen.add(jid)) jids.put(jid);
            if (jids.length() > 0) hello.put("jids", jids);
            if (jid != null) hello.put("jid", jid);
            hello.put("identityKey", CompanionIdentity.publicKeyBase64(context));
            hello.put("sig", android.util.Base64.encodeToString(sig, android.util.Base64.NO_WRAP));
            socket.send(hello.toString());
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send signed hello", e);
            try { socket.close(1011, "hello_send_failed"); } catch (final Exception ignored) {}
        }
    }

    private void handleHandshake(final WebSocket socket, final String text) {
        try {
            final JSONObject env = new JSONObject(text);
            final String action = env.optString("action", null);
            if ("challenge".equals(action)) {
                // Relay's authentication challenge: sign the nonce with our
                // long-lived Ed25519 identity key and ship the public key +
                // signature in the hello. The relay TOFU-pins (sid → key)
                // on first connect and refuses mismatches afterward, so a
                // hostile actor who later guesses our sid can't impersonate.
                if (challengeReceived) {
                    Log.w(TAG, "Unexpected second challenge sid=" + sessionId);
                    return;
                }
                challengeReceived = true;
                final String nonceB64 = env.optString("nonce", null);
                if (nonceB64 == null) {
                    Log.w(TAG, "Challenge missing nonce sid=" + sessionId);
                    try { socket.close(1011, "challenge_malformed"); } catch (final Exception ignored) {}
                    return;
                }
                sendSignedHello(socket, nonceB64);
                return;
            }
            // Typed control envelopes (peer_gone, peer_back) carry no
            // `action` and aren't auth-relevant. They can race past the
            // challenge in rebridge scenarios — e.g. both sides
            // reconnecting inside the grace window, where the relay
            // briefly sees the new phone connection as the "never-left
            // peer" of an arriving browser and ships it a peer_back
            // before we've even processed our own challenge. Just
            // ignore them pre-challenge instead of tearing down the
            // connection — they're informational.
            final String type = env.optString("type", null);
            if (action == null && type != null) {
                Log.d(TAG, "Ignoring pre-challenge control envelope type="
                        + type + " sid=" + sessionId);
                return;
            }
            // Anything below this point requires that we've already
            // authenticated with a signed hello — otherwise we're talking to
            // a relay that doesn't enforce identity, or an attacker who's
            // skipped the challenge step.
            if (!challengeReceived) {
                Log.w(TAG, "Pre-challenge message from relay: " + action);
                try { socket.close(1011, "missing_challenge"); } catch (final Exception ignored) {}
                return;
            }
            if ("relayInfo".equals(action)) {
                // Relay told us its process boot timestamp. If this is a
                // different value from what we have stored for this
                // relay's domain, the relay restarted and its in-memory
                // pendingDeletes map is empty — we need to replay any
                // queued deletes for sessions hosted on this relay.
                final long bootTs = env.optLong("bootTs", 0L);
                if (bootTs > 0 && server != null) {
                    try {
                        final String host = java.net.URI.create(relayUrl).getHost();
                        server.getHub().onRelayBootTs(host, bootTs);
                    } catch (final Exception e) {
                        Log.w(TAG, "onRelayBootTs failed", e);
                    }
                }
                return;
            }
            if ("waiting".equals(action)) {
                // Relay accepted our hello; browser not on the wire yet — just wait.
                // Clear any stale browser-bridged stamp from a prior session
                // so the UI doesn't claim "Active" while the browser is gone.
                if (server != null) {
                    try { server.getHub().setRelayBrowserBridged(sessionId, false); }
                    catch (final Exception ignored) {}
                }
                // Authenticated now — flush a stashed bufferedDelete. The relay
                // queues it for the (currently-offline) browser, so a sign-out
                // requested while the browser was away still lands.
                markAuthenticatedAndFlush(socket);
                return;
            }
            if ("bridged".equals(action)) {
                bridged = true;
                reconnectAttempt = 0;
                Log.d(TAG, "Relay bridged sid=" + sessionId);
                // Relay stamps the bridged envelope with the browser's
                // relay-observed IP so we can display it in the linked-
                // devices UI without trusting browser-self-reported data.
                final String peerIp = env.optString("peerIp", null);
                if (peerIp != null && !peerIp.isEmpty() && server != null) {
                    try { server.getHub().setRelayPeerIp(sessionId, peerIp); }
                    catch (final Exception ignored) {}
                }
                if (server != null) {
                    try { server.getHub().setRelayBrowserBridged(sessionId, true); }
                    catch (final Exception ignored) {}
                }
                final String initial = pendingInitialPayload;
                pendingInitialPayload = null;
                if (initial != null) {
                    try { socket.send(initial); } catch (final Exception ignored) {}
                }
                // Flush a stashed bufferedDelete now that we're authenticated
                // (e.g. the browser was still on the relay and re-bridged when
                // we came up for the sign-out).
                markAuthenticatedAndFlush(socket);
                // Now register with the central state so broadcasts reach us.
                if (!postHandshakeRegistered) {
                    postHandshakeRegistered = true;
                    server.registerSession(CompanionRelayClient.this, sessionId);
                }
                return;
            }
            if ("error".equals(action)) {
                final String reason = env.optString("reason", "unknown");
                Log.w(TAG, "Relay rejected hello: " + reason + " sid=" + sessionId);
                if (PERMANENT_REJECTS.contains(reason)) {
                    final OnPairingErrorListener l = pairingErrorListener;
                    if (l != null) {
                        try { l.onPairingError(sessionId, reason); }
                        catch (final Exception ignored) {}
                    }
                    stop();
                }
                // phone_already_present is transient: the relay's old entry
                // for this sid hasn't cleared yet (e.g. a previous WS that
                // the OS hasn't finished tearing down). Pin the backoff at
                // a mid-ladder slot so the next attempt fires in ~5 s —
                // tight enough to take the slot the moment the relay's
                // heartbeat clears it (~15-30 s), but not so tight that
                // we spam the relay with sub-second retries while we wait.
                if ("phone_already_present".equals(reason)) {
                    reconnectAttempt = 4; // BACKOFF_MS[4] = 5_000ms
                }
                return;
            }
            // Encrypted protocol envelope arriving pre-bridge — typically
            // a bufferedDelete or bufferedEnd that the relay drained to
            // us after the browser already signed out and disconnected,
            // so no bridge ever forms but we still need to process the
            // payload (e.g. tear the session down + ack the relay). The
            // phone is authenticated at this point (we passed challenge
            // + signed hello), so it's safe to register with the central
            // session map and route through the normal dispatch path.
            // Only fire registerSession once — repeated drain hits don't
            // need to re-trigger onCompanionConnected side effects.
            if (env.has("encrypted")) {
                if (!postHandshakeRegistered) {
                    postHandshakeRegistered = true;
                    server.registerSession(CompanionRelayClient.this, sessionId);
                }
                try { server.handleMessage(CompanionRelayClient.this, text); }
                catch (final Exception e) { Log.e(TAG, "handleMessage threw", e); }
                return;
            }
            // Anything else from the relay pre-bridge is unexpected. Log & ignore.
            Log.w(TAG, "Unexpected pre-bridge message from relay: " + action);
        } catch (final Exception e) {
            Log.e(TAG, "handleHandshake failed: " + text, e);
        }
    }

    private void handleDisconnect(final String why) {
        final boolean wasBridged = bridged;
        bridged = false;
        relayAuthenticated = false;
        ws = null;
        stopKeepAlive();
        // Each fresh WS gets its own challenge nonce from the relay, so this
        // flag must reset per connection — otherwise the next attempt drops
        // the challenge as "second" and stalls until the relay times out the
        // hello, looping forever.
        challengeReceived = false;
        postHandshakeRegistered = false;
        if (wasBridged) {
            // Mimic the NanoWSD CompanionWebSocket.onClose path so listeners get
            // a chance to react (e.g. drop cached session keys, fire status UI).
            // The connectedSessions removal happens server-side too.
            server.notifyTransportClosed(CompanionRelayClient.this, sessionId);
        }
        if (!stopped) scheduleReconnect(why);
    }
}
