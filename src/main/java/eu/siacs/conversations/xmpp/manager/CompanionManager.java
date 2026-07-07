package eu.siacs.conversations.xmpp.manager;

import android.util.Base64;
import android.util.Log;

import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.CompanionSession;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.MTMDecision;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.MucOptions;
import eu.siacs.conversations.services.MemorizingTrustManager;
import eu.siacs.conversations.services.CompanionHttpServer;
import eu.siacs.conversations.services.CompanionTransport;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.XmppConnection;

import org.bouncycastle.crypto.agreement.X25519Agreement;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

public class CompanionManager extends AbstractManager
        implements CompanionHttpServer.OnMessageListener {

    private static final String TAG = "CompanionManager";
    private static final int WS_PORT = 8558;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final XmppConnectionService service;
    private eu.siacs.conversations.AppSettings appSettings;
    private long cachedAutoAcceptFileSize = -1;
    private long cachedAutoAcceptTs = 0;
    private eu.siacs.conversations.services.UrlPreviewService urlPreviewService;

    private eu.siacs.conversations.services.UrlPreviewService getUrlPreviewService() {
        if (urlPreviewService == null) {
            urlPreviewService = new eu.siacs.conversations.services.UrlPreviewService(service);
        }
        return urlPreviewService;
    }

    private eu.siacs.conversations.AppSettings getAppSettings() {
        if (appSettings == null) appSettings = new eu.siacs.conversations.AppSettings(service);
        return appSettings;
    }

    private long getAutoAcceptFileSize() {
        // Cache for 30s to avoid SharedPreferences reads on every relay
        final long now = System.currentTimeMillis();
        if (cachedAutoAcceptFileSize < 0 || now - cachedAutoAcceptTs > 30000) {
            final var opt = getAppSettings().getAutoAcceptFileSize();
            cachedAutoAcceptFileSize = opt.isPresent() ? opt.get() : 0;
            cachedAutoAcceptTs = now;
        }
        return cachedAutoAcceptFileSize;
    }

    // Pending pairing requests: sessionId -> phone's ephemeral private key.
    // Each entry holds an X25519 private key that must NOT linger past its scan
    // window, so entries carry a creation time and are swept on insert (a QR
    // shown but never scanned would otherwise leak a key forever, and repeated
    // regeneration would grow the map without bound).
    private static final long PENDING_PAIRING_TTL_MS = 10 * 60 * 1000L; // 10 min
    private static final int MAX_PENDING_PAIRINGS = 32;

    // How long a full roster story sweep counts as fresh — companion paths
    // (reconnect kick, stories fetch on empty cache) skip re-sweeping within
    // this window; live PEP +notify pushes cover the gap. Explicit
    // pull-to-refresh ignores it.
    private static final long STORY_SWEEP_FRESH_MS = 10 * 60 * 1000L; // 10 min

    private static final class PendingPairing {
        final X25519PrivateKeyParameters privateKey;
        final long createdAt;
        PendingPairing(final X25519PrivateKeyParameters privateKey, final long createdAt) {
            this.privateKey = privateKey;
            this.createdAt = createdAt;
        }
    }

    private final ConcurrentHashMap<String, PendingPairing> pendingPairings =
            new ConcurrentHashMap<>();
    // Track messages sent from companion: uuid -> originator sessionId.
    // Used so the originating companion is excluded from the relay broadcast
    // (it already optimistically rendered the message), while other paired
    // companions still receive it.
    private static final ConcurrentHashMap<String, String> companionSentMessages =
            new ConcurrentHashMap<>();
    // Track recently relayed message UUIDs to prevent duplicates from carbon
    // copies. Bounded insertion-order LRU set: evicts the oldest uuid past the
    // cap instead of scheduling a per-message 30s main-thread cleanup timer (a
    // MAM backfill used to post thousands of delayed Runnables). 512 covers any
    // near-simultaneous carbon/MAM duplicate window.
    private static final int RECENTLY_RELAYED_MAX = 512;
    private static final java.util.Set<String> recentlyRelayed =
            java.util.Collections.newSetFromMap(java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<String, Boolean>(64, 0.75f, false) {
                        @Override protected boolean removeEldestEntry(
                                final java.util.Map.Entry<String, Boolean> eldest) {
                            return size() > RECENTLY_RELAYED_MAX;
                        }
                    }));
    // Monotonic version stamped on every MUC member payload (mucUpdate +
    // contactInfo). Assigned from live MucOptions at build time, so a payload
    // built later carries a higher rev. The web keeps the highest rev per
    // conversation and drops anything older — this is what makes a member's
    // role/affiliation stable on the web (no participant↔visitor flicker from
    // a late-arriving stale payload overwriting a fresh one).
    private static final java.util.concurrent.atomic.AtomicLong MUC_REV =
            new java.util.concurrent.atomic.AtomicLong();
    // Dedicated worker for heavy delta sync / bulk DB scans — keeps the main
    // thread responsive during initial device pairing (was ANR'ing
    // CompanionActivity while buildDeltaJson iterated every conversation).
    private static final java.util.concurrent.ExecutorService deltaExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "companion-delta");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });

    // Writes incoming companion uploads to disk, transcodes browser voice notes
    // (opus→m4a) off the main thread, and hands them to the HTTP upload.
    // Single-threaded so concurrent uploads don't spin up parallel MediaCodec
    // transcodes; separate from the file-attach executor so a transcode never
    // stalls a regular chat attachment.
    private static final java.util.concurrent.ExecutorService uploadConvertExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "companion-upload-convert");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });

    // Serves media fetch requests (open file + per-chunk secretbox encrypt +
    // enqueue) OFF the OkHttp/relay reader thread. Running the whole read+
    // encrypt loop inline on that single reader thread blocked it for the
    // entire file, so the web's 8-way media fan-out (companion.js) was
    // serialized one request at a time behind every other request's full
    // loop — the "94 KB takes forever" symptom whose latency scaled with
    // OTHER in-flight media, not the file size. A small pool lets a few
    // streams prepare chunks concurrently; the actual socket writes still
    // serialize through CompanionHub's single sendExecutor, which preserves
    // per-reqId chunk order on the wire.
    private static final java.util.concurrent.ExecutorService mediaExecutor =
            java.util.concurrent.Executors.newFixedThreadPool(3, r -> {
                final Thread t = new Thread(r, "companion-media");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });

    // Ack-driven keep-forever toggles, keyed by sessionId. The DB row is
    // only flipped once the browser confirms it has persisted the new
    // value. Static so all per-account managers share the map (sessionId
    // is the global key — there's exactly one session per id across the
    // whole companion subsystem).
    private static final ConcurrentHashMap<String, PendingKeepForeverRequest> pendingKeepForever =
            new ConcurrentHashMap<>();

    private static final class PendingKeepForeverRequest {
        final String requestId;
        final boolean desired;
        final Runnable onAck;
        final Runnable onFailure;
        final android.os.Handler handler;
        final Runnable timeoutTask;
        PendingKeepForeverRequest(final String requestId, final boolean desired,
                                  final Runnable onAck, final Runnable onFailure,
                                  final android.os.Handler handler,
                                  final Runnable timeoutTask) {
            this.requestId = requestId;
            this.desired = desired;
            this.onAck = onAck;
            this.onFailure = onFailure;
            this.handler = handler;
            this.timeoutTask = timeoutTask;
        }
    }

    /**
     * Default session name when the browser didn't supply one — the phone's
     * own ip:port that the browser connected to (from the HTTP Host header).
     * Tells the user which Salam instance a session is bound to. Falls back
     * to the remote browser IP, then to a generic label.
     */
    private static String defaultSessionName(final CompanionTransport socket) {
        final String host = eu.siacs.conversations.services.CompanionHttpServer.getHostHeader(socket);
        if (host != null && !host.isEmpty()) return truncate(host, 20);
        final String ip = eu.siacs.conversations.services.CompanionHttpServer.getRemoteIp(socket);
        return truncate(ip != null ? ip : "Web Browser", 20);
    }

    private static String truncate(final String s, final int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * Common to both pairing flows: generate a phone X25519 keypair, derive
     * the shared session key from it and the browser's public key, build a
     * CompanionSession with the device name and session key populated
     * (plus relayUrl if non-null), and persist it. Returns the new session
     * paired with the phone's encoded public key — what the browser needs
     * to derive the same shared secret on its side.
     */
    private PairedSession buildAndPersistSession(
            final String sessionId, final String browserKeyBase64,
            final String deviceName, final String relayUrl) {
        final X25519PrivateKeyParameters phonePrivateKey =
                new X25519PrivateKeyParameters(SECURE_RANDOM);
        final X25519PublicKeyParameters phonePublicKey = phonePrivateKey.generatePublicKey();
        final byte[] browserPublicKeyBytes = Base64.decode(browserKeyBase64, Base64.NO_WRAP);
        final X25519PublicKeyParameters browserPublicKey =
                new X25519PublicKeyParameters(browserPublicKeyBytes, 0);
        final byte[] sessionKey = deriveSessionKey(phonePrivateKey, browserPublicKey);

        final CompanionSession session = new CompanionSession(
                sessionId, getAccount().getUuid(), deviceName);
        session.setBrowserPublicKey(browserPublicKeyBytes);
        session.setSessionKey(sessionKey);
        if (relayUrl != null) {
            session.setRelayUrl(relayUrl);
        }
        // Keep-alive (keep-forever) defaults OFF for every session, relay
        // included. A session that can't reach the phone for >1h self-expires
        // — the browser drops to its QR screen and the phone's cleanup loop
        // reaps the row — instead of lingering as a zombie that loops
        // "Reconnecting…" forever with no way home. Users who want a device
        // to survive long offline stretches (travel, sleep, metered Wi-Fi-only)
        // opt in via the CompanionActivity keep-alive toggle.
        getDatabase().createCompanionSession(session);

        return new PairedSession(
                session, Base64.encodeToString(phonePublicKey.getEncoded(), Base64.NO_WRAP));
    }

    private static final class PairedSession {
        final CompanionSession session;
        final String phonePublicKeyBase64;
        PairedSession(final CompanionSession session, final String phonePublicKeyBase64) {
            this.session = session;
            this.phonePublicKeyBase64 = phonePublicKeyBase64;
        }
    }

    private static String relayHostFromUrl(final String url) {
        try {
            final java.net.URI uri = new java.net.URI(url);
            final String host = uri.getHost();
            if (host == null || host.isEmpty()) return "Web Browser";
            final int port = uri.getPort();
            final String label = port > 0 && port != 443 && port != 80
                    ? host + ":" + port : host;
            return truncate(label, 20);
        } catch (final Exception e) {
            return "Web Browser";
        }
    }

    /**
     * Run a companion request handler under a partial wake lock. Foreground-
     * service status keeps the process alive while the screen is off but
     * Android Doze still throttles CPU; without this wrap, building large
     * message-history / delta JSON on deltaExecutor can take many seconds
     * locked vs. sub-second unlocked.
     */
    private void runWithWakeLock(final String tag, final Runnable task) {
        final android.os.PowerManager pm =
                (android.os.PowerManager) service.getSystemService(android.content.Context.POWER_SERVICE);
        final android.os.PowerManager.WakeLock wl = pm == null ? null
                : pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,
                        "conversations:companion:" + tag);
        if (wl != null) {
            wl.setReferenceCounted(false);
            try {
                wl.acquire(30_000L);
            } catch (final Exception ignored) {}
        }
        try {
            task.run();
        } finally {
            if (wl != null && wl.isHeld()) {
                try { wl.release(); } catch (final Exception ignored) {}
            }
        }
    }

    public CompanionManager(
            final XmppConnectionService service, final XmppConnection connection) {
        super(service, connection);
        this.service = service;
        MemorizingTrustManager.setCertPromptInteractor(
                new MemorizingTrustManager.CertPromptInteractor() {
                    @Override
                    public void onCertPrompt(
                            final int decisionId, final String message, final int titleId) {
                        relayCertApproval(decisionId, message, titleId);
                    }

                    @Override
                    public void onCertPromptDismissed(final int decisionId) {
                        relayCertApprovalDismissed(decisionId);
                    }
                });
    }

    // --- WebSocket Server Access ---

    private CompanionHttpServer getWebSocketServer() {
        return service.getCompanionWebSocketServer();
    }

    public void registerAsListener() {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws != null) {
            ws.setMessageListener(this);
        }
        ensureCaptchaListener();
    }

    // ===== Captcha relay =====
    // The XmppConnection fires OnCaptchaRequested when a server demands a
    // CAPTCHA mid-registration (XEP-0158). Android's EditAccountActivity
    // listens and shows a dialog; without a relay, a web-only user has no
    // way to solve it and the registration silently fails. We register a
    // single global listener (CompanionManager is per-account, so multiple
    // instances would otherwise duplicate every event) and ship the bitmap
    // + an opaque captchaId to the web. The web responds with the OCR
    // answer (or a cancel) and we resume registration on the matching
    // account.

    private static final AtomicReference<XmppConnectionService> CAPTCHA_REGISTERED_FOR =
            new AtomicReference<>();
    private static final java.util.Map<String, PendingCaptcha> PENDING_CAPTCHAS =
            new ConcurrentHashMap<>();

    // A captcha answer is only useful within the registration window, so pending
    // entries carry a creation time and are swept on insert — a captcha the web
    // never answers or cancels (tab closed) would otherwise pin an Account + Data
    // in this static map forever.
    private static final long PENDING_CAPTCHA_TTL_MS = 5 * 60 * 1000L; // 5 min

    private static final class PendingCaptcha {
        final eu.siacs.conversations.entities.Account account;
        final im.conversations.android.xmpp.model.data.Data data;
        final long createdAt;
        PendingCaptcha(final eu.siacs.conversations.entities.Account account,
                       final im.conversations.android.xmpp.model.data.Data data,
                       final long createdAt) {
            this.account = account;
            this.data = data;
            this.createdAt = createdAt;
        }
    }

    private void ensureCaptchaListener() {
        if (!CAPTCHA_REGISTERED_FOR.compareAndSet(null, service)
                && CAPTCHA_REGISTERED_FOR.get() != service) {
            // A different service instance owns the static listener — rebind
            // so we don't accidentally relay through a stopped service.
            CAPTCHA_REGISTERED_FOR.set(service);
        }
        final XmppConnectionService captureService = service;
        service.setOnCaptchaRequestedListener(
                (account, data, captcha) ->
                        relayCaptcha(captureService, account, data, captcha));
    }

    private static void relayCaptcha(
            final XmppConnectionService service,
            final eu.siacs.conversations.entities.Account account,
            final im.conversations.android.xmpp.model.data.Data data,
            final android.graphics.Bitmap captcha) {
        final CompanionHttpServer ws = service.getCompanionWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions() || captcha == null) return;
        final String captchaId = UUID.randomUUID().toString();
        final long now = System.currentTimeMillis();
        // Drop any captcha the web left unanswered past its window before adding.
        PENDING_CAPTCHAS.entrySet().removeIf(e -> now - e.getValue().createdAt > PENDING_CAPTCHA_TTL_MS);
        PENDING_CAPTCHAS.put(captchaId, new PendingCaptcha(account, data, now));
        try {
            final java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            captcha.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos);
            final String base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
            final JSONObject json = new JSONObject();
            json.put("type", "captchaRequest");
            json.put("captchaId", captchaId);
            json.put("account", account.getJid().asBareJid().toString());
            json.put("image", base64);
            ws.broadcastToAllSessions(
                    json,
                    eu.siacs.conversations.persistance.DatabaseBackend.getInstance(service));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to relay captcha", e);
        }
    }

    private void handleCaptchaResponse(final JSONObject json) {
        try {
            final String captchaId = json.getString("captchaId");
            final String answer = json.optString("answer", "");
            final PendingCaptcha pending = PENDING_CAPTCHAS.remove(captchaId);
            if (pending == null) return;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    pending.account.getXmppConnection().register(pending.data, answer));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to apply captcha response", e);
        }
    }

    private void handleCaptchaCancel(final JSONObject json) {
        try {
            final String captchaId = json.getString("captchaId");
            final PendingCaptcha pending = PENDING_CAPTCHAS.remove(captchaId);
            if (pending == null) return;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    pending.account.getXmppConnection().cancelRegistration());
        } catch (final Exception e) {
            Log.w(TAG, "Failed to cancel captcha", e);
        }
    }

    // --- WebSocket Message Handler ---

    @Override
    public void onCompanionMessage(
            final String sessionId, final JSONObject message, final CompanionTransport socket) {
        // Hold a partial wake lock for the duration of dispatch + any
        // synchronous handler. Async handlers (deltaExecutor, story Futures)
        // grab their own via runWithWakeLock. Without this, NanoWSD's worker
        // thread is subject to Doze CPU throttling when the screen is off and
        // concurrent requests can pile up to the 30s timeout on the browser.
        final android.os.PowerManager pm =
                (android.os.PowerManager) service.getSystemService(android.content.Context.POWER_SERVICE);
        final android.os.PowerManager.WakeLock dispatchLock = pm == null ? null
                : pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,
                        "conversations:companion:dispatch");
        if (dispatchLock != null) {
            dispatchLock.setReferenceCounted(false);
            try { dispatchLock.acquire(30_000L); } catch (final Exception ignored) {}
        }
        try {
            final String action = message.getString("action");
            if (action.startsWith("call")) {
                Log.w(TAG, "COMPANION_CALL: received action=" + action);
            }
            switch (action) {
                case "pair":
                    handlePairing(socket, message);
                    break;
                case "sync":
                    handleSync(socket, sessionId, message);
                    break;
                case "send":
                    handleSendMessage(socket, sessionId, message);
                    break;
                case "media":
                    handleMediaRequest(socket, sessionId, message);
                    break;
                case "mediaCancel":
                    handleMediaCancel(message);
                    break;
                case "fetchAvatar":
                    handleFetchAvatar(socket, sessionId, message);
                    break;
                case "fetchAvatars":
                    handleFetchAvatars(socket, sessionId, message);
                    break;
                case "sendFileStart":
                    handleSendFileStart(socket, sessionId, message);
                    break;
                case "sendFileChunk":
                    handleSendFileChunk(socket, sessionId, message);
                    break;
                case "sendFileEnd":
                    handleSendFileEnd(socket, sessionId, message);
                    break;
                case "typing":
                    handleTyping(message);
                    break;
                case "markRead":
                    handleMarkRead(message);
                    break;
                case "markPlayed":
                    handleMarkPlayed(message);
                    break;
                case "react":
                    handleReact(message);
                    break;
                case "retractMessage":
                    handleRetractMessage(message);
                    break;
                case "moderateMessage":
                    handleModerateMessage(message);
                    break;
                case "deleteForMe":
                    handleDeleteForMe(message);
                    break;
                case "deleteFile":
                    handleDeleteFile(message);
                    break;
                case "cancelUpload":
                    handleCancelUpload(message);
                    break;
                case "correctMessage":
                    handleCorrectMessage(socket, sessionId, message);
                    break;
                case "quoteMessage":
                    handleQuoteMessage(socket, sessionId, message);
                    break;
                case "contacts":
                    handleContacts(socket, sessionId, message);
                    break;
                case "invitableContacts":
                    handleInvitableContacts(socket, sessionId, message);
                    break;
                case "newChat":
                    handleNewChat(socket, sessionId, message);
                    break;
                case "contactInfo":
                    handleContactInfo(socket, sessionId, message);
                    break;
                case "queryFeatureSupport":
                    handleQueryFeatureSupport(socket, sessionId, message);
                    break;
                case "setSubject":
                    handleSetSubject(message);
                    break;
                case "search":
                    handleSearch(socket, sessionId, message);
                    break;
                case "setFingerprintTrust":
                    handleSetFingerprintTrust(socket, sessionId, message);
                    break;
                case "trustKeysQuery":
                    handleTrustKeysQuery(socket, sessionId, message);
                    break;
                case "trustKeysApprove":
                    handleTrustKeysApprove(socket, sessionId, message);
                    break;
                case "certDecision":
                    handleCertDecision(message);
                    break;
                case "updateContact":
                    handleUpdateContact(message);
                    break;
                case "setEphemeralTimer":
                    handleSetEphemeralTimer(message);
                    break;
                case "acceptNonAnonymous":
                    handleAcceptNonAnonymous(message);
                    break;
                case "downloadFile":
                    handleDownloadFile(socket, sessionId, message);
                    break;
                case "loadMoreMessages":
                    handleLoadMoreMessages(socket, sessionId, message);
                    break;
                case "loadMessagesAroundUuid":
                    handleLoadMessagesAroundUuid(socket, sessionId, message);
                    break;
                case "thumbnail":
                    handleThumbnailRequest(socket, sessionId, message);
                    break;
                case "resendMessage":
                    handleResendMessage(socket, sessionId, message);
                    break;
                case "forwardMessage":
                    handleForwardMessage(socket, sessionId, message);
                    break;
                case "joinMuc":
                    handleJoinMuc(message);
                    break;
                case "archiveConversation":
                    handleArchiveConversation(message);
                    break;
                case "deleteConversation":
                    handleDeleteConversation(message);
                    break;
                case "clearHistory":
                    handleClearHistory(message);
                    break;
                case "muteConversation":
                    handleMuteConversation(message);
                    break;
                case "unmuteConversation":
                    handleUnmuteConversation(message);
                    break;
                case "setAlwaysNotify":
                    handleSetAlwaysNotify(message);
                    break;
                case "setRoomConfig":
                    handleSetRoomConfig(message);
                    break;
                case "togglePinned":
                    handleTogglePinned(message);
                    break;
                case "blockContact":
                    handleBlockContact(message);
                    break;
                case "unblockContact":
                    handleUnblockContact(message);
                    break;
                case "addContact":
                    handleAddContact(message);
                    break;
                case "deleteContact":
                    handleDeleteContact(message);
                    break;
                case "destroyRoom":
                    handleDestroyRoom(message);
                    break;
                case "inviteToGroup":
                    handleInviteToGroup(message);
                    break;
                case "changeAffiliation":
                    handleChangeAffiliation(message);
                    break;
                case "changeRole":
                    handleChangeRole(message);
                    break;
                case "removeFromRoom":
                    handleRemoveFromRoom(message);
                    break;
                case "requestVoice":
                    handleRequestVoice(message);
                    break;
                case "approveVoiceRequest":
                    handleApproveVoiceRequest(message);
                    break;
                case "declineVoiceRequest":
                    handleDeclineVoiceRequest(message);
                    break;
                case "changeNick":
                    handleChangeNick(message);
                    break;
                case "sendPrivateMessage":
                    handleSendPrivateMessage(socket, sessionId, message);
                    break;
                case "deleteBookmark":
                    handleDeleteBookmark(message);
                    break;
                case "createPrivateGroup":
                    handleCreatePrivateGroup(socket, sessionId, message);
                    break;
                case "createPublicChannel":
                    handleCreatePublicChannel(socket, sessionId, message);
                    break;
                case "end":
                    handleSessionEnd(sessionId);
                    break;
                case "clientInfo":
                    handleClientInfo(sessionId, message);
                    break;
                case "companionActivity":
                    service.setCompanionSessionActive(sessionId, message.optBoolean("active"));
                    break;
                case "captchaResponse":
                    handleCaptchaResponse(message);
                    break;
                case "captchaCancel":
                    handleCaptchaCancel(message);
                    break;
                case "sessionDeleteConfirm":
                    handleSessionDeleteConfirm(sessionId);
                    break;
                case "catchUp":
                    handleCatchUp(socket, sessionId, message);
                    break;
                case "callInitiate":
                    handleCallInitiate(socket, sessionId, message);
                    break;
                case "callAccept":
                    handleCallAccept(sessionId, message);
                    break;
                case "callReject":
                    handleCallReject(sessionId, message);
                    break;
                case "callEnd":
                    handleCallEnd(message);
                    break;
                case "callSilence":
                    service.getNotificationService().stopSoundAndVibration();
                    break;
                case "callIceCandidate":
                    handleCallIceCandidate(message);
                    break;
                case "callSdpOffer":
                    handleCallSdpOffer(message);
                    break;
                case "callIceServers":
                    handleCallIceServers(socket, sessionId, message);
                    break;
                case "callContentAdd":
                    handleCallContentAdd(message);
                    break;
                case "callContentResponse":
                    handleCallContentResponse(message);
                    break;
                case "syncStories":
                    handleSyncStories(socket, sessionId, message);
                    break;
                case "markStoryViewed":
                    handleMarkStoryViewed(message);
                    break;
                case "markMediaViewed":
                    handleMarkMediaViewed(message);
                    break;
                case "deleteStory":
                    handleDeleteStory(message);
                    break;
                case "hideStory":
                    handleSetStoryHidden(message, true);
                    break;
                case "unhideStory":
                    handleSetStoryHidden(message, false);
                    break;
                case "replyToStory":
                    handleReplyToStory(socket, sessionId, message);
                    break;
                case "setPlaybackSpeed":
                    final float speed = (float) message.optDouble("speed", 1.0);
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            eu.siacs.conversations.ui.service.AudioPlayer.setSpeedFromCompanion(
                                    service, speed));
                    break;
                case "clearDevices":
                    handleClearDevices(message);
                    break;
                case "renameFingerprint":
                    handleRenameFingerprint(message);
                    break;
                case "urlPreviewFetch":
                    handleUrlPreviewFetch(socket, sessionId, message);
                    break;
                case "setKeepForeverAck":
                    handleKeepForeverAck(sessionId, message);
                    break;
                default:
                    Log.w(TAG, "Unknown companion action: " + action);
            }
        } catch (final Exception e) {
            Log.e(TAG, "Error handling companion message", e);
            // Send error response so browser's pending request doesn't hang until timeout
            try {
                final String reqId = message.optString("reqId", null);
                if (reqId != null && socket != null && socket.isOpen()) {
                    final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                    if (session != null) {
                        final JSONObject err = new JSONObject();
                        err.put("reqId", reqId);
                        err.put("error", "Server error: " + e.getMessage());
                        getWebSocketServer().sendEncrypted(socket, err, session.getSessionKey());
                    }
                }
            } catch (final Exception ignored) {}
        } finally {
            if (dispatchLock != null && dispatchLock.isHeld()) {
                try { dispatchLock.release(); } catch (final Exception ignored) {}
            }
        }
    }

    // Long-lived partial wake lock held while at least one companion session
    // is connected. Without it, Doze CPU-throttles NanoWSD's worker thread
    // *before* a request reaches our dispatcher — socket reads and message
    // decryption stall, and the browser's 30s timer fires before any handler
    // runs. The lock is acquired on first connect, released on last disconnect.
    private static android.os.PowerManager.WakeLock companionSessionLock;

    private static synchronized void acquireCompanionSessionLock(final android.content.Context ctx) {
        if (companionSessionLock != null && companionSessionLock.isHeld()) return;
        try {
            final android.os.PowerManager pm =
                    (android.os.PowerManager) ctx.getSystemService(android.content.Context.POWER_SERVICE);
            if (pm == null) return;
            companionSessionLock = pm.newWakeLock(
                    android.os.PowerManager.PARTIAL_WAKE_LOCK,
                    "conversations:companion:session");
            companionSessionLock.setReferenceCounted(false);
            companionSessionLock.acquire();
            Log.d(TAG, "acquired companion-session wake lock");
        } catch (final Exception e) {
            Log.w(TAG, "failed to acquire companion-session wake lock", e);
        }
    }

    private static synchronized void releaseCompanionSessionLock() {
        if (companionSessionLock != null && companionSessionLock.isHeld()) {
            try {
                companionSessionLock.release();
                Log.d(TAG, "released companion-session wake lock");
            } catch (final Exception ignored) {}
        }
    }

    // Hold the long-lived session wake lock ONLY while a browser is actually
    // active (a LAN open socket or a relay-bridged browser). Acquire/release are
    // idempotent, so this is safe to call on every connect / disconnect /
    // bridged-state change. Fixes the lock being pinned 24/7 for keep-forever
    // relay sessions whose browser tab is closed.
    private void reevaluateSessionLock() {
        final CompanionHttpServer ws = getWebSocketServer();
        final boolean active = ws != null && ws.getHub() != null
                && ws.getHub().hasActiveBrowser();
        if (active) acquireCompanionSessionLock(service);
        else releaseCompanionSessionLock();
    }

    @Override
    public void onCompanionActivityChanged() {
        reevaluateSessionLock();
    }

    @Override
    public void onCompanionConnected(final String sessionId, final CompanionTransport socket) {
        Log.d(TAG, "Companion connected: " + sessionId);
        // Acquire only if this actually means an active browser (LAN socket);
        // a relay session registering with no bridged browser must NOT pin it.
        reevaluateSessionLock();
        // If this session is mid-confirmed-delete, this is our chance to
        // deliver the request — particularly for LAN sessions where the
        // phone IS the relay and the only delivery happens during a
        // bridge. For relay sessions we already shipped the bufferedDelete
        // when the user tapped (and the relay holds it), so re-sending
        // here would be redundant — but it's cheap (the relay just
        // updates the queue slot to the same payload) and gracefully
        // covers any odd states.
        try {
            final CompanionSession s = getDatabase().getCompanionSession(sessionId);
            if (s != null && s.isPendingDelete()) sendDeleteRequestEnvelope(s);
        } catch (final Exception ignored) {}
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            for (final var account : service.getAccounts()) {
                // Re-emit current account status for EVERY account, including
                // disabled ones (enabled:false). Streaming accountStatus pushes
                // only cover state TRANSITIONS, so a client that paired or
                // reloaded after the last transition has no event to consume —
                // and a disabled account is never re-broadcast otherwise, so its
                // stale "online" entry on the web would survive every reload.
                // relayAccountStatus is a method on THIS manager instance and
                // reads only the passed account's state, so it works for a
                // disabled account whose own connection is null.
                try {
                    relayAccountStatus(account);
                } catch (final Exception ignored) {}
                if (!account.isEnabled()) continue;
                final var connection = account.getXmppConnection();
                if (connection == null) continue;
                try {
                    // Re-send presence so server learns updated caps (+notify for stories)
                    connection.getManager(
                            eu.siacs.conversations.xmpp.manager.PresenceManager.class)
                            .available();
                    if (account.isOnlineAndConnected()) {
                        // Skip the roster-wide PEP sweep when one ran recently:
                        // onCompanionConnected fires on EVERY web (re)connect —
                        // relay blips would re-issue 2 IQs per roster contact
                        // over the metered XMPP link each time. Live PEP
                        // +notify events keep stories current between sweeps;
                        // first pair and long-gap reconnects still sweep.
                        final var sm = connection.getManager(
                                eu.siacs.conversations.xmpp.manager.StoryManager.class);
                        if (System.currentTimeMillis() - sm.getLastFullSweepAt()
                                > STORY_SWEEP_FRESH_MS) {
                            sm.fetchAllContactStoriesBatched();
                        }
                    }
                } catch (final Exception ignored) {}
            }
        });
    }

    private static Runnable sessionChangeListener;

    public static void setSessionChangeListener(Runnable listener) {
        sessionChangeListener = listener;
    }

    private static void notifySessionChanged() {
        if (sessionChangeListener != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(sessionChangeListener);
        }
    }

    public void onCompanionDisconnected(final String sessionId) {
        Log.d(TAG, "Companion disconnected: " + sessionId);
        notifySessionChanged();
        // Clear this session's "tab visible" flag so presence reverts to idle
        // if no other web session is currently active.
        service.setCompanionSessionActive(sessionId, false);
        // Free any in-flight upload FDs/temp files for this dropped browser.
        cleanupUploadsForSession(sessionId);
        // Release the session wake lock unless another browser is still active
        // (a bridged relay session, or another LAN companion).
        reevaluateSessionLock();
    }

    // --- Pairing ---

    private void handlePairing(final CompanionTransport socket, final JSONObject message) {
        try {
            final String sessionId = message.getString("sessionId");
            final String browserKeyBase64 = message.getString("key");
            // Default to the connecting client's IP (truncated to 20 chars to
            // match the rename UI's max length) instead of generic "Web
            // Browser" — easier to tell sessions apart at a glance.
            final String fallbackName = defaultSessionName(socket);
            final String requested = message.optString("name", "");
            final String deviceName = (requested == null || requested.isEmpty())
                    ? fallbackName : truncate(requested, 20);

            final PendingPairing pendingPairing = pendingPairings.remove(sessionId);
            if (pendingPairing == null
                    || System.currentTimeMillis() - pendingPairing.createdAt > PENDING_PAIRING_TTL_MS) {
                Log.w(TAG, "No pending pairing for session " + sessionId);
                sendJson(socket, errorJson("No pending pairing for this session"));
                return;
            }
            final X25519PrivateKeyParameters phonePrivateKey = pendingPairing.privateKey;

            final byte[] browserPublicKeyBytes = Base64.decode(browserKeyBase64, Base64.NO_WRAP);
            final X25519PublicKeyParameters browserPublicKey =
                    new X25519PublicKeyParameters(browserPublicKeyBytes, 0);
            final byte[] sessionKey = deriveSessionKey(phonePrivateKey, browserPublicKey);

            final CompanionSession session =
                    new CompanionSession(sessionId, getAccount().getUuid(), deviceName);
            session.setBrowserPublicKey(browserPublicKeyBytes);
            session.setSessionKey(sessionKey);
            // Keep-alive (keep-forever) defaults OFF for all sessions, relay
            // included. A session unreachable for >1h self-expires — the
            // browser drops to its QR screen and the phone's cleanup loop
            // reaps the row — instead of lingering as a zombie that loops
            // "Reconnecting…" forever with no way home. Users who want a
            // device to survive long offline stretches (travel, sleep,
            // metered Wi-Fi-only) opt in via the CompanionActivity keep-alive
            // toggle.
            getDatabase().createCompanionSession(session);

            // A linked device now exists — keep the XMPP socket alive
            // in the foreground so PubSub events flow in real time.
            service.toggleForegroundService();

            // Register the WebSocket connection for this session
            getWebSocketServer().registerSession(socket, sessionId);
            // Capability: the browser advertises inflate support on the pair
            // frame. registerSession reloads + caches a FRESH session object, so
            // set the transient (non-persisted) flag on THAT cached object — the
            // pre-register local `session` would be discarded.
            final CompanionSession pairedCached = getWebSocketServer().getCachedSession(sessionId);
            if (pairedCached != null) {
                pairedCached.setInflateCapable(message.optBoolean("zCapable", false));
            }

            // Send pairing confirmation (unencrypted — session key just established)
            final JSONObject response = new JSONObject();
            response.put("action", "paired");
            response.put("sessionId", sessionId);
            // Ack-ring: this build discloses withheld self-send seqs (seqAdvance),
            // so the browser can safely enable live gap detection.
            response.put("seqAdvanceCapable", true);
            // Pair-time seq baseline: without it a fresh session has no
            // cursor, so its first reload always paid a full delta resync
            // and live gap detection ran blind until the first live frame.
            response.put("currentSeq", getWebSocketServer().getCurrentSeq());
            sendJson(socket, response);

            // Push the current URL-preview privacy settings so the freshly
            // paired session knows whether to show compose-time cards.
            final JSONObject settingsEnvelope = buildUrlPreviewSettingsEnvelope();
            if (settingsEnvelope != null) {
                getWebSocketServer().sendEncrypted(socket, settingsEnvelope, sessionKey);
            }

            Log.d(TAG, "Companion session paired: " + sessionId + " device: " + deviceName);

            // Proactively warm up ICE server discovery so results are cached for calls
            try {
                getAccount().getXmppConnection()
                        .getManager(eu.siacs.conversations.xmpp.manager.ExternalServiceDiscoveryManager.class)
                        .getIceServers();
            } catch (final Exception ignored) {}
        } catch (final Exception e) {
            Log.e(TAG, "Pairing failed", e);
            sendJson(socket, errorJson("Pairing failed: " + e.getMessage()));
        }
    }

    /**
     * Called when the phone scans the browser's QR code (reversed flow).
     * The browser is already connected via WebSocket and waiting.
     */
    /**
     * Builds the {@code paired} envelope including the HMAC tag binding
     * phoneKey to the QR's pairSecret. Browser verifies the tag before
     * accepting phoneKey, which catches a relay-side substitution.
     */
    private JSONObject buildPairedEnvelope(
            final String sessionId, final String phonePublicKeyBase64,
            final String pairSecretBase64) throws Exception {
        final JSONObject env = new JSONObject();
        env.put("action", "paired");
        env.put("sessionId", sessionId);
        env.put("phoneKey", phonePublicKeyBase64);
        // Ack-ring: this build discloses withheld self-send seqs (seqAdvance),
        // so the browser can safely enable live gap detection.
        env.put("seqAdvanceCapable", true);
        // Pair-time seq baseline (see handlePairing) — lets a fresh session's
        // first reload ride the ring replay instead of a full delta resync.
        env.put("currentSeq", getWebSocketServer().getCurrentSeq());
        if (pairSecretBase64 != null) {
            final byte[] pairSecret = Base64.decode(pairSecretBase64, Base64.NO_WRAP);
            final byte[] phoneKey = Base64.decode(phonePublicKeyBase64, Base64.NO_WRAP);
            final javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(pairSecret, "HmacSHA256"));
            env.put("mac", Base64.encodeToString(mac.doFinal(phoneKey), Base64.NO_WRAP));
        }
        return env;
    }

    public String completePairingFromQr(
            final String sessionId, final String browserKeyBase64,
            final String pairSecretBase64) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) {
            Log.w(TAG, "WebSocket server not running");
            return "WebSocket server not running";
        }
        final CompanionTransport browserSocket = ws.getWaitingConnection(sessionId);
        if (browserSocket == null) {
            Log.w(TAG, "No waiting browser for session " + sessionId);
            return "No browser connected with this session. Make sure the browser is connected first.";
        }
        if (!browserSocket.isOpen()) {
            Log.w(TAG, "Browser connection closed for session " + sessionId);
            return "Browser connection was closed. Try again.";
        }
        try {
            final PairedSession paired = buildAndPersistSession(
                    sessionId, browserKeyBase64, defaultSessionName(browserSocket), null);
            service.toggleForegroundService();

            final JSONObject response = buildPairedEnvelope(
                    sessionId, paired.phonePublicKeyBase64, pairSecretBase64);

            sendJson(browserSocket, response);
            ws.registerSession(browserSocket, sessionId);

            // Push the current URL-preview privacy settings so the freshly
            // paired session knows whether to show compose-time cards.
            final JSONObject settingsEnvelope = buildUrlPreviewSettingsEnvelope();
            if (settingsEnvelope != null) {
                ws.sendEncrypted(browserSocket, settingsEnvelope, paired.session.getSessionKey());
            }

            Log.d(TAG, "Companion paired from QR scan: " + sessionId);
            notifySessionChanged();
            return null;
        } catch (final Exception e) {
            Log.e(TAG, "Failed to complete pairing from QR", e);
            return "Pairing error: " + e.getMessage();
        }
    }

    /**
     * Companion is paired via a relay (browser hosted on a remote webserver):
     * the phone is the WS initiator instead of the WS acceptor. Mirrors
     * {@link #completePairingFromQr} but dials out to the relay URL embedded
     * in the QR rather than reusing a pre-existing inbound socket.
     */
    public String pairViaRelay(
            final String sessionId, final String browserKeyBase64,
            final String relayUrl, final String pairSecretBase64) {
        // Refuse to add a relay-paired device while Companion is Wi-Fi-only
        // AND we're actually on a metered network. The phone won't open a
        // relay socket on mobile data (shouldSuppressRelayForMetered), so the
        // session would persist but never connect — the browser would sit on
        // "Reconnecting…" forever and the phone-side row would just get reaped
        // an hour later. Reject the scan up front instead of adding a device
        // that can't come online. Returned BEFORE buildAndPersistSession, so
        // nothing is written. LAN pairing (completePairingFromQr) is
        // unaffected — it never touches the relay.
        if (service.shouldSuppressRelayForMetered()) {
            return "Internet Relay isn't available on a metered network "
                    + "while Wi-Fi-only mode is enabled. Connect to an "
                    + "unmetered network or turn off Wi-Fi-only mode.";
        }
        // Relay pairing only needs the in-process CompanionHttpServer
        // instance (relayClients map + sendExecutor) — the local HTTP
        // listener can stay unbound. ensureCompanionServer() lazily
        // creates the instance so the user can keep the server toggle
        // off and still pair via the cloud relay.
        final CompanionHttpServer ws = service.ensureCompanionServer();
        if (ws == null) {
            return "Could not initialise companion infrastructure";
        }
        try {
            // Default device name to the relay's hostname — LAN-mode pairing
            // uses ip:port for the same purpose, so the user sees something
            // identifiable in the linked-devices list.
            final PairedSession paired = buildAndPersistSession(
                    sessionId, browserKeyBase64, relayHostFromUrl(relayUrl), relayUrl);
            service.toggleForegroundService();

            // The paired envelope is the relay client's first post-bridge
            // message; the browser is already waiting for it on the relay.
            // Includes the HMAC tag so a relay-side phoneKey substitution
            // would be caught.
            final JSONObject pairedEnvelope = buildPairedEnvelope(
                    sessionId, paired.phonePublicKeyBase64, pairSecretBase64);

            final String jid = getAccount().getJid().asBareJid().toString();
            ws.startRelayClient(sessionId, jid, relayUrl, pairedEnvelope);

            Log.d(TAG, "Companion paired via relay: " + sessionId + " url=" + relayUrl);
            notifySessionChanged();
            return null; // success
        } catch (final Exception e) {
            Log.e(TAG, "Failed to pair via relay", e);
            return "Pairing error: " + e.getMessage();
        }
    }

    public PairingInfo generatePairingInfo() {
        final String sessionId = UUID.randomUUID().toString();
        final X25519PrivateKeyParameters privateKey = new X25519PrivateKeyParameters(SECURE_RANDOM);
        final X25519PublicKeyParameters publicKey = privateKey.generatePublicKey();
        final long now = System.currentTimeMillis();
        // Sweep pairings past their scan window (QR shown but never completed),
        // then bound the map by dropping the oldest if we're still at the cap.
        pendingPairings.entrySet().removeIf(e -> now - e.getValue().createdAt > PENDING_PAIRING_TTL_MS);
        while (pendingPairings.size() >= MAX_PENDING_PAIRINGS) {
            String oldestKey = null;
            long oldestAt = Long.MAX_VALUE;
            for (final var e : pendingPairings.entrySet()) {
                if (e.getValue().createdAt < oldestAt) {
                    oldestAt = e.getValue().createdAt;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey == null) break;
            pendingPairings.remove(oldestKey);
        }
        pendingPairings.put(sessionId, new PendingPairing(privateKey, now));
        final String publicKeyBase64 =
                Base64.encodeToString(publicKey.getEncoded(), Base64.NO_WRAP);
        final String localIp =
                eu.siacs.conversations.utils.NetworkManager.getBestLocalIpv4(service);
        return new PairingInfo(sessionId, publicKeyBase64, localIp, WS_PORT);
    }

    // --- Sync ---

    private void handleSync(
            final CompanionTransport socket, final String sessionId, final JSONObject message)
            throws JSONException {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) {
            return;
        }
        // Refresh URL-preview privacy settings on every sync — covers the
        // reconnect path where the web's localStorage cache might have
        // missed a toggle change while disconnected. Gated by a per-session
        // fingerprint so an idle session that does dozens of syncs/minute
        // (presence churn, conv updates) doesn't re-ship identical bytes
        // each time.
        final JSONObject settingsEnvelope = buildUrlPreviewSettingsEnvelope();
        if (settingsEnvelope != null) {
            final String fp = fingerprintSettings(settingsEnvelope);
            if (!fp.equals(lastSettingsBySession.get(sessionId))) {
                lastSettingsBySession.put(sessionId, fp);
                getWebSocketServer()
                        .sendEncrypted(socket, settingsEnvelope,
                                session.getSessionKey());
            }
        }
        final String type = message.getString("type");
        // Run on main thread for OMEMO — avoids AxolotlService threading issues
        final String reqId = message.optString("reqId", null);
        if ("messages".equals(type)) {
            final String convUuid = message.getString("conversation");
            final int limit = message.optInt("limit", 30);
            final long before = message.optLong("before", -1);
            // MUC join must be on main thread; heavy JSON building on background
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conv = service.findConversationByUuid(convUuid);
                if (conv != null && conv.getMode() == Conversation.MODE_MULTI) {
                    final var muc = conv.getMucOptions();
                    if (muc != null && !muc.participating()) {
                        service.joinMuc(conv);
                    }
                }
            });
            deltaExecutor.execute(() -> runWithWakeLock("messages", () -> {
                try {
                    final JSONObject response = buildMessageHistoryJson(
                            convUuid, limit, before,
                            message.optString("knownOwnAvatarHash", null),
                            message.optString("tailSig", null));
                    if (reqId != null) response.put("reqId", reqId);
                    getWebSocketServer().sendEncryptedMaybeCompressed(socket, response, session.getSessionKey(), session.isInflateCapable());
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to build message history", e);
                    sendErrorResponse(socket, session.getSessionKey(), reqId, e.getMessage());
                }
            }));
            return;
        }
        if ("delta".equals(type)) {
            // Bulk delta sync — iterates every conversation + hits the DB for
            // each. MUST run OFF the main thread or it blocks UI input and
            // ANRs CompanionActivity during first-pair syncing.
            final JSONObject lastKnown = message.optJSONObject("lastKnown");
            final JSONObject deltaKnownSigs = message.optJSONObject("knownSigs");
            deltaExecutor.execute(() -> runWithWakeLock("delta", () -> {
                try {
                    final JSONObject response = buildDeltaJson(lastKnown, deltaKnownSigs);
                    if (reqId != null) response.put("reqId", reqId);
                    getWebSocketServer().sendEncryptedMaybeCompressed(socket, response, session.getSessionKey(), session.isInflateCapable());
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to build delta", e);
                    sendErrorResponse(socket, session.getSessionKey(), reqId, e.getMessage());
                }
            }));
            return;
        }
        final JSONObject response;
        if ("conversations".equals(type)) {
            response = buildConversationListJson(message.optJSONObject("knownSigs"));
        } else {
            return;
        }
        if (reqId != null) {
            response.put("reqId", reqId);
        }
        getWebSocketServer().sendEncryptedMaybeCompressed(socket, response, session.getSessionKey(), session.isInflateCapable());
    }

    private void sendErrorResponse(final CompanionTransport socket, final byte[] sessionKey,
                                   final String reqId, final String errorMsg) {
        if (reqId == null || socket == null || !socket.isOpen()) return;
        try {
            final JSONObject err = new JSONObject();
            err.put("reqId", reqId);
            err.put("error", errorMsg != null ? errorMsg : "Unknown error");
            getWebSocketServer().sendEncrypted(socket, err, sessionKey);
        } catch (final Exception ignored) {}
    }

    // --- Send Message ---

    private void handleSendMessage(
            final CompanionTransport socket, final String sessionId, final JSONObject json)
            throws JSONException {
        final String conversationUuid = json.getString("conversation");
        final String body = json.getString("body");
        final String reqId = json.optString("reqId", null);
        // Optional URL preview attached by the web composer.
        // Same JSON shape as `UrlPreview.toJson()`; deserialized below.
        final JSONObject previewJson = json.optJSONObject("urlPreview");
        // Run on main thread — AxolotlService encryption requires it
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                runWithWakeLock("sendMessage", () -> {
                    final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                    final byte[] sessionKey = session == null ? null : session.getSessionKey();
                    try {
                        final Conversation conversation =
                                service.findConversationByUuid(conversationUuid);
                        if (conversation == null) {
                            Log.w(TAG, "Conversation not found: " + conversationUuid);
                            sendErrorResponse(socket, sessionKey, reqId, "Conversation not found");
                            return;
                        }
                        final int encryption = conversation.getNextEncryption();
                        if (encryption == Message.ENCRYPTION_AXOLOTL) {
                            ensureOmemoSessionsForCompanion(conversation);
                            // Trust-keys gate (mirrors Android's
                            // ConversationFragment.trustKeysIfNeeded). When
                            // it fires we send back trustKeysNeeded and stop;
                            // the web shows the dialog, calls
                            // trustKeysApprove, then re-sends.
                            if (shouldGateTrustKeys(socket, sessionId, reqId, conversation)) {
                                return;
                            }
                        }
                        final Message message = new Message(conversation, body, encryption);
                        if (previewJson != null) {
                            final var preview =
                                    eu.siacs.conversations.entities.UrlPreview.fromJson(
                                            previewJson.toString());
                            // MessageGenerator.shouldAttachPreview applies
                            // the master switch + encrypted-chat opt-in
                            // gates at wire-build time, so a web-supplied
                            // preview to an OMEMO chat with opt-in OFF is
                            // dropped server-side automatically. We still
                            // persist it locally so the sender's own list
                            // shows the card.
                            message.setUrlPreview(preview);
                        }
                        companionSentMessages.put(message.getUuid(), sessionId);
                        service.sendMessage(message);
                        if (encryption == Message.ENCRYPTION_AXOLOTL) {
                            scheduleOmemoRetryIfNeeded(conversation, message);
                        }
                        if (sessionKey != null && socket.isOpen()) {
                            final JSONObject ack = new JSONObject();
                            ack.put("ok", true);
                            ack.put("messageUuid", message.getUuid());
                            ack.put("encryption", message.getEncryption());
                            if (message.getEncryption() == Message.ENCRYPTION_AXOLOTL
                                    || message.getEncryption() == Message.ENCRYPTION_DECRYPTED) {
                                final String fp = message.getFingerprint();
                                boolean verified = false;
                                if (fp != null) {
                                    final var axSvc = message.getConversation().getAccount().getAxolotlService();
                                    if (axSvc != null) {
                                        final var fpStatus = axSvc.getFingerprintTrust(fp);
                                        if (fpStatus != null && fpStatus.isVerified()) verified = true;
                                    }
                                }
                                ack.put("encLabel", verified ? "omemo-verified" : "omemo");
                            }
                            if (reqId != null) ack.put("reqId", reqId);
                            getWebSocketServer().sendEncrypted(socket, ack, sessionKey);
                        }
                    } catch (final Exception e) {
                        Log.e(TAG, "Failed to send message from companion", e);
                        sendErrorResponse(socket, sessionKey, reqId, e.getMessage());
                    }
                }));
    }

    /**
     * Ensures OMEMO sessions exist for all crypto targets in the conversation.
     * If keys haven't been fetched or are undecided, fetches them and blind-trusts
     * (same as what TrustKeysActivity does when BTBV is enabled).
     */
    private void scheduleOmemoRetryIfNeeded(final Conversation conversation, final Message message) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (message.getStatus() != Message.STATUS_SEND_FAILED
                        && message.getStatus() != Message.STATUS_WAITING) {
                    return; // Already sent or sending — no retry needed
                }
                final var axolotlService = conversation.getAccount().getAxolotlService();
                if (axolotlService == null) return;
                axolotlService.blindTrustUndecidedIfEnabled(
                        axolotlService.getCryptoTargets(conversation));
                Log.d(TAG, "Companion: OMEMO retry — resending message");
                message.setStatus(Message.STATUS_WAITING);
                service.resendMessage(message, false);
            } catch (final Exception e) {
                Log.e(TAG, "Companion: OMEMO retry failed", e);
            }
        }, 3000);
    }

    // Old unconditional blind-trust helper has been replaced by
    // AxolotlService.blindTrustUndecidedIfEnabled(targets), which respects
    // the user's BTBV preference. Web messages going to chats with no
    // trusted keys now surface a trust-keys dialog (handleTrustKeysQuery /
    // handleTrustKeysApprove) instead of silently blind-trusting.

    private void ensureOmemoSessionsForCompanion(final Conversation conversation) {
        final var axolotlService = conversation.getAccount().getAxolotlService();
        if (axolotlService == null) return;
        final boolean newSessions = axolotlService.createSessionsIfNeeded(conversation);
        // BTBV-aware: only auto-promote undecided keys when the user has
        // BTBV enabled. With BTBV off, the trust-keys dialog flow surfaces
        // the same predicates Android's TrustKeysActivity gates on.
        final var cryptoTargets = axolotlService.getCryptoTargets(conversation);
        final boolean blinded = axolotlService.blindTrustUndecidedIfEnabled(cryptoTargets);
        if (newSessions && blinded) {
            try {
                final StringBuilder jids = new StringBuilder();
                for (final var jid : cryptoTargets) {
                    if (jids.length() > 0) {
                        jids.append(", ");
                    }
                    jids.append(jid.asBareJid().toString());
                }
                final JSONObject toast = new JSONObject();
                toast.put("type", "toast");
                // Mirror the Android blindly_trusted_omemo_keys string.
                toast.put(
                        "message",
                        "Blindly trusting " + jids + " new OMEMO encryption keys.");
                // Live-only: a one-shot toast; replaying it on reconnect pops a
                // stale notification.
                getWebSocketServer().broadcastLiveOnly(toast, getDatabase());
            } catch (final Exception ignored) {}
        }
    }

    // --- Trust-keys gate (mirrors Android ConversationFragment.trustKeysIfNeeded) ---

    /**
     * Run the same six-predicate gate Android's chat-send / forward path runs
     * before composing the wire message. Returns null when the gate clears
     * (the caller may proceed with sending), or a populated {@link TrustGateResult}
     * the caller should send back to the originating web session as
     * {@code {ok:false, trustKeysNeeded: <result>}}.
     *
     * Only meaningful for OMEMO-encrypted conversations — the caller checks
     * {@code conversation.getNextEncryption() == ENCRYPTION_AXOLOTL} first.
     */
    private TrustGateResult runTrustGate(final Conversation conversation) {
        final var axolotlService = conversation.getAccount().getAxolotlService();
        if (axolotlService == null) return null;
        final var targets = axolotlService.getCryptoTargets(conversation);
        // BTBV-aware auto-promote — same as Android's chat send gate.
        axolotlService.blindTrustUndecidedIfEnabled(targets);
        // Mirror TrustKeysActivity.reloadFingerprints (lines 386-406): for a
        // MUC, any target that BTBV (or prior trust) has left with no
        // undecided keys + at least one trusted key is auto-accepted. Without
        // this the gate's `hasUnaccepted` stays true forever after BTBV runs
        // and the dialog never auto-closes on the web companion.
        if (conversation.getMode() == Conversation.MODE_MULTI) {
            final com.google.common.collect.ImmutableSet.Builder<
                            eu.siacs.conversations.xmpp.Jid>
                    autoAcceptedBuilder = new com.google.common.collect.ImmutableSet.Builder<>();
            autoAcceptedBuilder.addAll(conversation.getAcceptedCryptoTargets());
            boolean changed = false;
            for (final eu.siacs.conversations.xmpp.Jid target : targets) {
                if (conversation.getAcceptedCryptoTargets().contains(target)) continue;
                final boolean undecidedEmpty = axolotlService
                        .getKeysWithTrust(
                                eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                        .createActiveUndecided(),
                                target)
                        .isEmpty();
                if (undecidedEmpty && axolotlService.getNumTrustedKeys(target) > 0) {
                    autoAcceptedBuilder.add(target);
                    changed = true;
                }
            }
            if (changed) {
                conversation.setAcceptedCryptoTargets(autoAcceptedBuilder.build());
                service.updateConversation(conversation);
            }
        }
        final boolean hasUnaccepted =
                !conversation.getAcceptedCryptoTargets().containsAll(targets);
        final boolean hasUndecidedOwn = !axolotlService
                .getKeysWithTrust(eu.siacs.conversations.crypto.axolotl.FingerprintStatus.createActiveUndecided())
                .isEmpty();
        final boolean hasUndecidedContacts = !axolotlService
                .getKeysWithTrust(
                        eu.siacs.conversations.crypto.axolotl.FingerprintStatus.createActiveUndecided(), targets)
                .isEmpty();
        final boolean hasPendingKeys =
                !axolotlService.findDevicesWithoutSession(conversation).isEmpty();
        final boolean hasNoTrustedKeys = axolotlService.anyTargetHasNoTrustedKeys(targets);
        final boolean downloadInProgress = axolotlService.hasPendingKeyFetches(targets);
        if (!(hasUndecidedOwn
                || hasUndecidedContacts
                || hasPendingKeys
                || hasNoTrustedKeys
                || hasUnaccepted
                || downloadInProgress)) {
            axolotlService.createSessionsIfNeeded(conversation);
            return null;
        }
        // Gate fires — kick a fresh device-list fetch for each target so the
        // dialog's polling sees something resolve in real time, then build
        // the result. Mirrors ForwardActivity's explicit fetchDeviceIds.
        for (final eu.siacs.conversations.xmpp.Jid target : targets) {
            axolotlService.fetchDeviceIds(target);
        }
        axolotlService.createSessionsIfNeeded(conversation);
        final boolean btbvEnabled =
                new eu.siacs.conversations.AppSettings(service).isBTBVEnabled();
        return TrustGateResult.from(
                axolotlService,
                conversation,
                targets,
                hasPendingKeys || downloadInProgress,
                btbvEnabled);
    }

    /** Render a {@link TrustGateResult} as the {@code trustKeysNeeded} JSON
     *  payload the web companion expects. */
    private static JSONObject trustGateToJson(
            final String conversationUuid, final TrustGateResult result) throws JSONException {
        final JSONObject body = new JSONObject();
        body.put("conversation", conversationUuid);
        body.put("hasPendingFetches", result.hasPendingFetches);
        body.put("btbvEnabled", result.btbvEnabled);
        body.put("encryption", Message.ENCRYPTION_AXOLOTL);
        final org.json.JSONArray ownArr = new org.json.JSONArray();
        for (final String fp : result.ownFingerprints) ownArr.put(fp);
        body.put("ownFingerprints", ownArr);
        final org.json.JSONArray targetsArr = new org.json.JSONArray();
        for (final TrustGateResult.Target t : result.targets) {
            final JSONObject jt = new JSONObject();
            jt.put("jid", t.jid);
            jt.put("name", t.name);
            jt.put("trustedCount", t.trustedCount);
            jt.put("noTrustedKeys", t.trustedCount == 0);
            final org.json.JSONArray u = new org.json.JSONArray();
            for (final String fp : t.undecided) u.put(fp);
            jt.put("undecided", u);
            targetsArr.put(jt);
        }
        body.put("targets", targetsArr);
        return body;
    }

    /** Reply to a {@code reqId}-bearing send/forward/file/query request with a
     *  gated response that the web protocol treats as
     *  {@code {ok:false, trustKeysNeeded: <result>}}. */
    private void replyTrustKeysNeeded(
            final CompanionTransport socket,
            final String sessionId,
            final String reqId,
            final String conversationUuid,
            final TrustGateResult result) {
        if (socket == null || !socket.isOpen()) return;
        try {
            final var session = getWebSocketServer().getCachedSession(sessionId);
            final byte[] sessionKey = session == null ? null : session.getSessionKey();
            if (sessionKey == null) return;
            final JSONObject reply = new JSONObject();
            if (reqId != null) reply.put("reqId", reqId);
            reply.put("ok", false);
            reply.put("trustKeysNeeded", trustGateToJson(conversationUuid, result));
            getWebSocketServer().sendEncrypted(socket, reply, sessionKey);
        } catch (final Exception e) {
            Log.w(TAG, "Failed to send trustKeysNeeded reply", e);
        }
    }

    /** Companion-side analogue of {@code ConversationFragment.trustKeysIfNeeded}.
     *  Returns true when a {@code trustKeysNeeded} reply was sent and the
     *  caller should NOT proceed with the original action. Returns false when
     *  the gate cleared (or the conversation isn't OMEMO-encrypted) and the
     *  caller should continue. */
    private boolean shouldGateTrustKeys(
            final CompanionTransport socket,
            final String sessionId,
            final String reqId,
            final Conversation conversation) {
        if (conversation.getNextEncryption() != Message.ENCRYPTION_AXOLOTL) return false;
        final TrustGateResult result = runTrustGate(conversation);
        if (result == null) return false;
        replyTrustKeysNeeded(socket, sessionId, reqId, conversation.getUuid(), result);
        return true;
    }

    /** Read-only refresh of the trust gate — used by the dialog while waiting
     *  for pending key fetches. Always replies with the gate result (or an
     *  empty one if the gate cleared while we were waiting). */
    private void handleTrustKeysQuery(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String reqId = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final var session = getWebSocketServer().getCachedSession(sessionId);
                final byte[] sessionKey = session == null ? null : session.getSessionKey();
                if (sessionKey == null || socket == null || !socket.isOpen()) return;
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null
                            || conversation.getNextEncryption() != Message.ENCRYPTION_AXOLOTL) {
                        final JSONObject reply = new JSONObject();
                        if (reqId != null) reply.put("reqId", reqId);
                        reply.put("ok", true);
                        getWebSocketServer().sendEncrypted(socket, reply, sessionKey);
                        return;
                    }
                    final TrustGateResult result = runTrustGate(conversation);
                    final JSONObject reply = new JSONObject();
                    if (reqId != null) reply.put("reqId", reqId);
                    reply.put("ok", true);
                    if (result != null) {
                        reply.put("trustKeysNeeded", trustGateToJson(convUuid, result));
                    }
                    getWebSocketServer().sendEncrypted(socket, reply, sessionKey);
                } catch (final Exception e) {
                    Log.w(TAG, "trustKeysQuery failed", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "trustKeysQuery dispatch failed", e);
        }
    }

    /** Apply the user's trust decisions from the web's trust-keys dialog.
     *  Mirrors {@code TrustKeysActivity.commitTrusts}: per-fingerprint trust
     *  via {@code setFingerprintTrust}, plus accepted-crypto-targets bookkeeping
     *  for MUCs. */
    private void handleTrustKeysApprove(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String reqId = json.optString("reqId", null);
            final JSONObject ownKeys = json.optJSONObject("ownKeys");
            final JSONObject foreignKeys = json.optJSONObject("foreignKeys");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final var session = getWebSocketServer().getCachedSession(sessionId);
                final byte[] sessionKey = session == null ? null : session.getSessionKey();
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null) {
                        if (sessionKey != null) sendErrorResponse(
                                socket, sessionKey, reqId, "Conversation not found");
                        return;
                    }
                    final var axolotlService = conversation.getAccount().getAxolotlService();
                    if (axolotlService == null) {
                        if (sessionKey != null) sendErrorResponse(
                                socket, sessionKey, reqId, "OMEMO unavailable");
                        return;
                    }

                    // Own keys
                    if (ownKeys != null) {
                        final var it = ownKeys.keys();
                        while (it.hasNext()) {
                            final String fp = it.next();
                            final boolean trusted = ownKeys.optBoolean(fp, false);
                            axolotlService.setFingerprintTrust(
                                    fp,
                                    eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                            .createActive(trusted));
                        }
                    }

                    // Foreign keys + accepted-target bookkeeping
                    final com.google.common.collect.ImmutableSet.Builder<
                                    eu.siacs.conversations.xmpp.Jid>
                            acceptedBuilder = new com.google.common.collect.ImmutableSet.Builder<>();
                    acceptedBuilder.addAll(conversation.getAcceptedCryptoTargets());
                    if (foreignKeys != null) {
                        final var jidIt = foreignKeys.keys();
                        while (jidIt.hasNext()) {
                            final String jidStr = jidIt.next();
                            final JSONObject fpMap = foreignKeys.optJSONObject(jidStr);
                            if (fpMap == null) continue;
                            try {
                                acceptedBuilder.add(
                                        eu.siacs.conversations.xmpp.Jid.of(jidStr));
                            } catch (final Exception e) {
                                Log.w(TAG, "Bad JID in trustKeysApprove: " + jidStr);
                                continue;
                            }
                            final var fpIt = fpMap.keys();
                            while (fpIt.hasNext()) {
                                final String fp = fpIt.next();
                                final boolean trusted = fpMap.optBoolean(fp, false);
                                axolotlService.setFingerprintTrust(
                                        fp,
                                        eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                                .createActive(trusted));
                            }
                        }
                    }

                    if (conversation.getMode() == Conversation.MODE_MULTI) {
                        conversation.setAcceptedCryptoTargets(acceptedBuilder.build());
                        service.updateConversation(conversation);
                    }

                    if (sessionKey != null && socket.isOpen()) {
                        final JSONObject reply = new JSONObject();
                        if (reqId != null) reply.put("reqId", reqId);
                        reply.put("ok", true);
                        getWebSocketServer().sendEncrypted(socket, reply, sessionKey);
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "trustKeysApprove failed", e);
                    if (sessionKey != null) sendErrorResponse(
                            socket, sessionKey, reqId, e.getMessage());
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "trustKeysApprove dispatch failed", e);
        }
    }

    private static final class TrustGateResult {
        final java.util.List<String> ownFingerprints;
        final java.util.List<Target> targets;
        final boolean hasPendingFetches;
        final boolean btbvEnabled;

        TrustGateResult(
                final java.util.List<String> ownFingerprints,
                final java.util.List<Target> targets,
                final boolean hasPendingFetches,
                final boolean btbvEnabled) {
            this.ownFingerprints = ownFingerprints;
            this.targets = targets;
            this.hasPendingFetches = hasPendingFetches;
            this.btbvEnabled = btbvEnabled;
        }

        static final class Target {
            final String jid;
            final String name;
            final java.util.List<String> undecided;
            final long trustedCount;

            Target(
                    final String jid,
                    final String name,
                    final java.util.List<String> undecided,
                    final long trustedCount) {
                this.jid = jid;
                this.name = name;
                this.undecided = undecided;
                this.trustedCount = trustedCount;
            }
        }

        static TrustGateResult from(
                final eu.siacs.conversations.crypto.axolotl.AxolotlService axolotlService,
                final Conversation conversation,
                final java.util.Collection<eu.siacs.conversations.xmpp.Jid> targets,
                final boolean hasPendingFetches,
                final boolean btbvEnabled) {
            final java.util.List<String> own = new java.util.ArrayList<>();
            for (final org.whispersystems.libsignal.IdentityKey key
                    : axolotlService.getKeysWithTrust(
                            eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                    .createActiveUndecided())) {
                own.add(eu.siacs.conversations.utils.CryptoHelper.bytesToHex(
                        key.getPublicKey().serialize()));
            }
            final java.util.List<Target> tList = new java.util.ArrayList<>();
            // Match Android TrustKeysActivity.populateView (line 360-378):
            // when the contact has zero trusted keys AND we have no own
            // undecided keys to surface, also pull in their UNTRUSTED keys
            // so the user has something to tick. Otherwise the dialog ends
            // up showing an empty card with no toggles.
            final boolean ownEmpty = own.isEmpty();
            for (final eu.siacs.conversations.xmpp.Jid target : targets) {
                final java.util.List<String> undecided = new java.util.ArrayList<>();
                for (final org.whispersystems.libsignal.IdentityKey key
                        : axolotlService.getKeysWithTrust(
                                eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                        .createActiveUndecided(),
                                target)) {
                    undecided.add(eu.siacs.conversations.utils.CryptoHelper.bytesToHex(
                            key.getPublicKey().serialize()));
                }
                final long trustedCount = axolotlService.getNumTrustedKeys(target);
                if (undecided.isEmpty() && trustedCount == 0 && ownEmpty) {
                    for (final org.whispersystems.libsignal.IdentityKey key
                            : axolotlService.getKeysWithTrust(
                                    eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                            .createActive(false),
                                    target)) {
                        undecided.add(eu.siacs.conversations.utils.CryptoHelper.bytesToHex(
                                key.getPublicKey().serialize()));
                    }
                }
                String name = target.toString();
                final var contact = conversation.getAccount().getRoster().getContact(target);
                if (contact != null) {
                    final String display = contact.getDisplayName();
                    if (display != null && !display.isEmpty()) name = display;
                }
                tList.add(new Target(target.toString(), name, undecided, trustedCount));
            }
            return new TrustGateResult(own, tList, hasPendingFetches, btbvEnabled);
        }
    }

    // --- Send File ---

    // --- Chunked file upload ---

    private static class ChunkedUpload {
        final String sessionId;
        final String conversationUuid;
        final String fileName;
        final String mimeType;
        final int totalChunks;
        final boolean viewOnce;
        // Chunks stream straight to disk as they arrive instead of piling up in
        // a ByteArrayOutputStream + toByteArray() copy — a 90 MiB upload used to
        // pin ~2-3x that in RAM at sendFileEnd, and the resulting GC churn was
        // enough to stall the relay keepalive and bounce the phone↔relay socket
        // mid-upload (the "Waiting for your phone" blur).
        final java.io.File tempFile;
        final java.io.OutputStream out;
        final long createdAt = System.currentTimeMillis();
        int receivedChunks = 0;
        ChunkedUpload(String sessionId, String conv, String name, String mime, int total, boolean viewOnce,
                      java.io.File tempFile) throws java.io.IOException {
            this.sessionId = sessionId;
            this.conversationUuid = conv; this.fileName = name;
            this.mimeType = mime; this.totalChunks = total; this.viewOnce = viewOnce;
            this.tempFile = tempFile;
            this.out = new java.io.BufferedOutputStream(new java.io.FileOutputStream(tempFile));
        }
        boolean isExpired() {
            return System.currentTimeMillis() - createdAt > 5 * 60 * 1000;
        }
        /** Flush + close the stream, keeping the file (it becomes the upload). */
        void closeStream() {
            try { out.close(); } catch (final java.io.IOException ignored) {}
        }
        /** Close the stream and delete the temp file. Safe to call repeatedly. */
        void cleanup() {
            closeStream();
            if (tempFile.exists() && !tempFile.delete()) tempFile.deleteOnExit();
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<String, ChunkedUpload> chunkedUploads =
            new java.util.concurrent.ConcurrentHashMap<>();

    private void cleanupExpiredUploads() {
        final var it = chunkedUploads.entrySet().iterator();
        while (it.hasNext()) {
            final ChunkedUpload upload = it.next().getValue();
            if (upload.isExpired()) {
                upload.cleanup();
                it.remove();
            }
        }
    }

    /** Close + delete any in-flight uploads for a session whose browser dropped,
     *  so an abandoned upload's FileOutputStream FD + temp file aren't held for
     *  up to the 5-minute expiry (a step toward EMFILE on repeated abandons). */
    private void cleanupUploadsForSession(final String sessionId) {
        if (sessionId == null) return;
        final var it = chunkedUploads.entrySet().iterator();
        while (it.hasNext()) {
            final ChunkedUpload upload = it.next().getValue();
            if (sessionId.equals(upload.sessionId)) {
                upload.cleanup();
                it.remove();
            }
        }
    }

    private void handleSendFileStart(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            cleanupExpiredUploads();
            // Client-chosen upload ids (namespaced per session so one session
            // can never address another's upload) let the web fire start +
            // chunks + end back-to-back on the ordered socket and await only
            // the end ack — 1 RTT for small files instead of 3. Legacy
            // clients omit the field and get a server-generated id.
            final String clientId = json.optString("uploadId", null);
            final String uploadId =
                    (clientId != null && !clientId.isEmpty() && !clientId.startsWith("cu-"))
                            ? sessionId + ":" + clientId
                            : "cu-" + System.currentTimeMillis() + "-" + (int) (Math.random() * 10000);
            final String mimeType = json.getString("mimeType");
            // Name the temp file with the right extension up front — it IS the
            // upload file handed to the attach pipeline at sendFileEnd, which
            // sniffs mime from the path.
            final String ext =
                    eu.siacs.conversations.utils.MimeUtils.guessExtensionFromMimeType(mimeType);
            final java.io.File tempFile = new java.io.File(
                    service.getCacheDir(),
                    "companion_in_" + System.currentTimeMillis() + "_"
                            + java.util.UUID.randomUUID() + (ext != null ? "." + ext : ""));
            final ChunkedUpload upload = new ChunkedUpload(
                    sessionId,
                    json.getString("conversation"),
                    json.getString("fileName"),
                    mimeType,
                    json.getInt("totalChunks"),
                    json.optBoolean("viewOnce", false),
                    tempFile);
            chunkedUploads.put(uploadId, upload);
            final String reqId = json.optString("reqId", null);
            final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
            if (session != null && socket.isOpen()) {
                final JSONObject ack = new JSONObject();
                ack.put("ok", true);
                ack.put("uploadId", uploadId);
                if (reqId != null) ack.put("reqId", reqId);
                getWebSocketServer().sendEncrypted(socket, ack, session.getSessionKey());
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle sendFileStart", e);
        }
    }

    /** Resolve the map key for an upload referenced by a request: client
     *  ids were stored namespaced by session at start; legacy "cu-" ids
     *  pass through. */
    private static String uploadKey(final String sessionId, final String uploadId) {
        return uploadId.startsWith("cu-") ? uploadId : sessionId + ":" + uploadId;
    }

    private void handleSendFileChunk(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String uploadId = uploadKey(sessionId, json.getString("uploadId"));
            final ChunkedUpload upload = chunkedUploads.get(uploadId);
            if (upload == null) return;
            final String data = json.getString("data");
            final byte[] decoded = Base64.decode(data, Base64.NO_WRAP);
            synchronized (upload) {
                upload.out.write(decoded);
                upload.receivedChunks++;
            }
            final String reqId = json.optString("reqId", null);
            final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
            if (session != null && socket.isOpen()) {
                final JSONObject ack = new JSONObject();
                ack.put("ok", true);
                if (reqId != null) ack.put("reqId", reqId);
                getWebSocketServer().sendEncrypted(socket, ack, session.getSessionKey());
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle sendFileChunk", e);
        }
    }

    private void handleSendFileEnd(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String uploadId = uploadKey(sessionId, json.getString("uploadId"));
            final ChunkedUpload upload = chunkedUploads.remove(uploadId);
            final String reqId = json.optString("reqId", null);
            if (upload == null) {
                // Fail fast (the trust-gate end-retry probes this) instead of
                // letting the browser ride out its request timeout.
                final CompanionSession s0 = getWebSocketServer().getCachedSession(sessionId);
                if (s0 != null && reqId != null && socket.isOpen()) {
                    sendErrorResponse(socket, s0.getSessionKey(), reqId, "Unknown upload");
                }
                return;
            }
            // Flush the streamed bytes to disk before we read the file back.
            upload.closeStream();
            final int received, total;
            synchronized (upload) {
                received = upload.receivedChunks;
                total = upload.totalChunks;
            }
            if (received != total) {
                Log.w(TAG, "Chunk count mismatch: received=" + received
                        + " expected=" + total);
                upload.cleanup();
                final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                if (session != null && socket.isOpen()) {
                    final JSONObject err = new JSONObject();
                    err.put("error", "Chunk count mismatch");
                    if (reqId != null) err.put("reqId", reqId);
                    getWebSocketServer().sendEncrypted(socket, err, session.getSessionKey());
                }
                return;
            }
            final Conversation conversation = service.findConversationByUuid(upload.conversationUuid);
            if (conversation == null) {
                upload.cleanup();
                return;
            }
            // Trust-keys gate (mirrors Android's chat-attach trust check).
            // Run on main thread because runTrustGate touches AxolotlService.
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (conversation.getNextEncryption() == Message.ENCRYPTION_AXOLOTL) {
                    ensureOmemoSessionsForCompanion(conversation);
                    if (shouldGateTrustKeys(socket, sessionId, reqId, conversation)) {
                        // KEEP the staged bytes: after approval the browser
                        // re-sends only sendFileEnd instead of re-uploading
                        // the whole file over the metered link (closeStream
                        // is idempotent, chunk counts persist). The 5-min
                        // expiry sweep still bounds the disk cost if the
                        // user cancels the dialog.
                        chunkedUploads.put(uploadId, upload);
                        return;
                    }
                }
                try {
                    dispatchCompanionUploadFile(socket, sessionId, conversation, upload.fileName,
                            upload.mimeType, upload.tempFile, reqId, upload.viewOnce);
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to dispatch companion upload", e);
                    upload.cleanup();
                }
            });
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle sendFileEnd", e);
        }
    }

    /**
     * Chunked-upload variant. The bytes have already been streamed to
     * {@code sourceFile} on disk (see {@link #handleSendFileChunk}), so we skip
     * the in-RAM byte[] + temp-file write entirely and hand the existing file
     * straight to the transcode/attach pipeline.
     */
    private void dispatchCompanionUploadFile(
            final CompanionTransport socket,
            final String sessionId,
            final Conversation conversation,
            final String fileName,
            final String mimeType,
            final java.io.File sourceFile,
            final String reqId,
            final boolean viewOnce) throws Exception {
        final Message message = createCompanionUploadMessage(
                socket, sessionId, conversation, reqId, viewOnce);
        uploadConvertExecutor.execute(
                () -> transcodeAndAttach(conversation, fileName, mimeType, sourceFile, message));
    }

    /**
     * Build the outgoing file {@link Message}, register it for status routing,
     * and ack its UUID back to the browser so the "sending" bubble can appear
     * immediately. Shared by the byte[] and streamed-file dispatch paths.
     */
    private Message createCompanionUploadMessage(
            final CompanionTransport socket,
            final String sessionId,
            final Conversation conversation,
            final String reqId,
            final boolean viewOnce) throws Exception {
        final Message message = new Message(conversation, "", conversation.getNextEncryption());
        if (!Message.configurePrivateFileMessage(message)) {
            message.setCounterpart(conversation.getNextCounterpart());
            message.setType(Message.TYPE_FILE);
        }
        message.setStatus(Message.STATUS_UNSEND);
        // View-once is honored only for OMEMO 1:1 / private non-anonymous chats
        // (mirrors XmppConnectionService.applyViewOnce).
        if (viewOnce
                && message.getEncryption() == Message.ENCRYPTION_AXOLOTL
                && conversation.isSingleOrPrivateAndNonAnonymous()) {
            message.setViewOnce(true);
        }
        companionSentMessages.put(message.getUuid(), sessionId);
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session != null && socket.isOpen()) {
            final JSONObject ack = new JSONObject();
            ack.put("ok", true);
            ack.put("messageUuid", message.getUuid());
            if (reqId != null) ack.put("reqId", reqId);
            getWebSocketServer().sendEncrypted(socket, ack, session.getSessionKey());
        }
        return message;
    }

    /**
     * Optionally transcode a browser voice note, then route {@code sourceFile}
     * through the standard chat-attach pipeline so the user's image / video
     * compression preferences are respected. {@code sourceFile} is the temp file
     * holding the upload bytes (written in one shot by the byte[] path, or
     * streamed chunk-by-chunk for chunked uploads); it — or its transcoded
     * replacement — is deleted once the attach future settles. Runs on
     * {@link #uploadConvertExecutor}.
     */
    private void transcodeAndAttach(
            final Conversation conversation,
            final String fileName,
            final String mimeType,
            final java.io.File sourceFile,
            final Message message) {
        try {
            java.io.File uploadFile = sourceFile;
            String uploadMime = mimeType;
            // Browsers report an empty type for some files (e.g. .tar.gz); recover
            // it from the original filename's extension so the stored message —
            // and both the Android UI and the web echo — show the real type and
            // the file is named with the right extension (not "<uuid>.null").
            if ((uploadMime == null || uploadMime.isEmpty()
                            || "application/octet-stream".equals(uploadMime))
                    && fileName != null) {
                final String ext =
                        eu.siacs.conversations.utils.MimeUtils.extractRelevantExtension(fileName);
                final String guessed = ext != null
                        ? eu.siacs.conversations.utils.MimeUtils.guessMimeTypeFromExtension(ext)
                        : null;
                if (guessed != null) uploadMime = guessed;
            }
            // Browser-recorded voice notes arrive as opus (webm/ogg) whenever the
            // browser can't write AAC itself (Firefox). Transcode to m4a/aac with
            // the device's hardware encoder so every recipient gets one, widely
            // playable format. Scoped to the recorder's "voice-…" files so an
            // attached audio file isn't silently re-encoded.
            final boolean isVoiceOpus =
                    mimeType != null
                            && mimeType.startsWith("audio/")
                            && !mimeType.contains("mp4")
                            && fileName != null
                            && fileName.toLowerCase(java.util.Locale.US).startsWith("voice-");
            if (isVoiceOpus) {
                final java.io.File m4a = new java.io.File(
                        service.getCacheDir(),
                        "companion_in_" + System.currentTimeMillis() + "_"
                                + java.util.UUID.randomUUID() + ".m4a");
                if (transcodeAudioToM4a(android.net.Uri.fromFile(sourceFile), m4a)) {
                    if (!sourceFile.delete()) sourceFile.deleteOnExit();
                    uploadFile = m4a;
                    uploadMime = "audio/mp4";
                } else {
                    // Transcode failed (e.g. very old Android with no opus
                    // extractor) — ship the original so the note is never lost.
                    Log.w(TAG, "voice note transcode failed; sending original " + mimeType);
                    if (m4a.exists() && !m4a.delete()) m4a.deleteOnExit();
                }
            } else {
                // Non-voice: make the upload file carry the ORIGINAL filename's
                // extension (incl. double extensions like tar.gz) so the stored
                // file keeps it — copyFileToPrivateStorage names the file from the
                // upload file's extension. Without this, an unknown-mime file
                // (e.g. .deb) or a .tar.gz lost / truncated its extension.
                final String origExt =
                        eu.siacs.conversations.utils.MimeUtils.extractExtension(fileName);
                if (origExt != null && !uploadFile.getName().toLowerCase(java.util.Locale.US)
                        .endsWith("." + origExt.toLowerCase(java.util.Locale.US))) {
                    final java.io.File renamed = new java.io.File(
                            uploadFile.getParentFile(), uploadFile.getName() + "." + origExt);
                    if (uploadFile.renameTo(renamed)) {
                        uploadFile = renamed;
                    }
                }
            }
            final java.io.File toDelete = uploadFile;
            final var future = service.attachCompanionUpload(
                    conversation, android.net.Uri.fromFile(uploadFile), uploadMime, message);
            com.google.common.util.concurrent.Futures.addCallback(
                    future,
                    new com.google.common.util.concurrent.FutureCallback<Void>() {
                        @Override
                        public void onSuccess(Void result) {
                            toDelete.delete();
                            Log.d(TAG, "File sent from companion: " + fileName);
                        }
                        @Override
                        public void onFailure(@androidx.annotation.NonNull Throwable t) {
                            toDelete.delete();
                            Log.e(TAG, "Failed to send file from companion", t);
                        }
                    },
                    com.google.common.util.concurrent.MoreExecutors.directExecutor());
        } catch (final Exception e) {
            Log.e(TAG, "Failed to transcode/attach companion upload", e);
            if (sourceFile.exists()) sourceFile.delete();
        }
    }

    /**
     * Blocking opus→m4a (AAC) transcode of a browser voice note using the
     * device's hardware encoder (via the bundled Transcoder). Voice-tuned: mono,
     * 64 kbps. Returns true only on a non-empty output. Runs on
     * {@link #uploadConvertExecutor}, so blocking here is fine.
     */
    private boolean transcodeAudioToM4a(final android.net.Uri input, final java.io.File output) {
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean success =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final com.otaliastudios.transcoder.strategy.DefaultAudioStrategy voiceStrategy =
                com.otaliastudios.transcoder.strategy.DefaultAudioStrategy.builder()
                        .bitRate(64 * 1000)
                        .channels(1)
                        .sampleRate(
                                com.otaliastudios.transcoder.strategy.DefaultAudioStrategy
                                        .SAMPLE_RATE_AS_INPUT)
                        .build();
        try {
            final java.util.concurrent.Future<Void> transcode =
                    com.otaliastudios.transcoder.Transcoder.into(output.getAbsolutePath())
                            .addDataSource(service, input)
                            .setVideoTrackStrategy(
                                    new com.otaliastudios.transcoder.strategy.RemoveTrackStrategy())
                            .setAudioTrackStrategy(voiceStrategy)
                            .setListener(
                                    new com.otaliastudios.transcoder.TranscoderListener() {
                                        @Override
                                        public void onTranscodeProgress(double progress) {}

                                        @Override
                                        public void onTranscodeCompleted(int successCode) {
                                            success.set(true);
                                            latch.countDown();
                                        }

                                        @Override
                                        public void onTranscodeCanceled() {
                                            latch.countDown();
                                        }

                                        @Override
                                        public void onTranscodeFailed(
                                                @androidx.annotation.NonNull Throwable exception) {
                                            Log.w(TAG, "audio transcode failed", exception);
                                            latch.countDown();
                                        }
                                    })
                            .transcode();
            if (!latch.await(60, java.util.concurrent.TimeUnit.SECONDS)) {
                transcode.cancel(true);
                return false;
            }
        } catch (final Exception e) {
            Log.w(TAG, "audio transcode threw", e);
            return false;
        }
        return success.get() && output.exists() && output.length() > 0;
    }

    // --- Typing ---

    private void handleTyping(final JSONObject json) {
        try {
            final String conversationUuid = json.getString("conversation");
            final boolean composing = json.optBoolean("composing", false);
            final Conversation conversation = service.findConversationByUuid(conversationUuid);
            if (conversation == null) return;
            final var account = conversation.getAccount();
            if (account.getXmppConnection() != null) {
                account.getXmppConnection()
                        .getManager(ChatStateManager.class)
                        .sendChatState(conversation,
                                composing
                                        ? im.conversations.android.xmpp.model.state.Composing.class
                                        : im.conversations.android.xmpp.model.state.Paused.class);
            }
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle typing", e);
        }
    }

    /**
     * Called when a contact's chat state changes (typing indicator).
     * Relays to connected companion browsers.
     */
    public void relayChatState(final Conversation conversation, final boolean composing, final String senderName) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "typing");
            json.put("conversation", conversation.getUuid());
            json.put("composing", composing);
            if (senderName != null) json.put("senderName", senderName);
            // Live-only: typing is ephemeral real-time state. Recording it in the
            // seq-ring meant every reconnect replayed a burst of old composing
            // on/off events — fast flicker, a stale "typing…" re-arming its 5s
            // timer for someone who typed minutes ago, and a convList re-render
            // storm (worse with more accounts). Never replay it. (Same rationale
            // as call signaling — see pushCallSignaling.)
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay chat state", e);
        }
    }

    // --- Mark Read ---

    private void handleMarkRead(final JSONObject json) {
        try {
            final String conversationUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation =
                        service.findConversationByUuid(conversationUuid);
                if (conversation != null) {
                    // markRead first (clears notifications, updates DB) and
                    // keep the messages that actually flipped from unread.
                    // Sending the marker for only the LATEST message misses
                    // older unread inbound whenever the newest message is our
                    // own (sent from the phone while the web was reading) —
                    // Android's sendReadMarker sends the full read list, so
                    // mirror it.
                    final java.util.List<Message> read =
                            service.markRead(conversation, null, true);
                    final var account = conversation.getAccount();
                    final var connection = account.getXmppConnection();
                    if (connection != null) {
                        if (!read.isEmpty()) {
                            connection.getManager(
                                    eu.siacs.conversations.xmpp.manager.DisplayedManager.class)
                                    .displayed(read);
                        } else {
                            // Everything was already locally read (e.g. another
                            // account on the same device auto-marked it) — keep
                            // the legacy latest-received marker so the peer
                            // still gets a displayed receipt.
                            final var lastReceived = conversation.getLatestMessage();
                            if (lastReceived != null
                                    && lastReceived.getStatus() == eu.siacs.conversations.entities.Message.STATUS_RECEIVED) {
                                connection.getManager(
                                        eu.siacs.conversations.xmpp.manager.DisplayedManager.class)
                                        .displayed(java.util.List.of(lastReceived));
                            }
                        }
                    }
                    Log.d(TAG, "Marked conversation as read from companion: " + conversationUuid);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to mark read", e);
        }
    }

    // --- Mark Played (voice note listen state) ---

    private void handleMarkPlayed(final JSONObject json) {
        try {
            final String uuid = json.getString("uuid");
            final String convUuid = json.optString("conversation", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Message msg = findMessageByUuid(uuid, convUuid);
                if (msg != null
                        && msg.getStatus() == Message.STATUS_RECEIVED
                        && !msg.isPlayed()) {
                    msg.setPlayed(true);
                    service.updateMessage(msg, false);
                    Log.d(TAG, "Marked message as played from companion: " + uuid);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to mark played", e);
        }
    }

    // --- Media ---

    /** Chunk size for streamed media transfer. 64 KB encodes to ~85 KB
     *  base64 + ~120 B envelope overhead — small enough that pings and
     *  other chat traffic interleave cleanly, big enough that the overhead
     *  ratio stays under 0.2%. */
    private static final int MEDIA_CHUNK_SIZE = 64 * 1024;

    /** Backpressure ceiling for streamed media. sendEncryptedBinary hands each
     *  frame to OkHttp via ws.send(), which buffers in memory and self-closes
     *  the relay socket (code 1001) once the unsent backlog passes its 16 MiB
     *  MAX_QUEUE_SIZE. Reading+encrypting 64 KB chunks far outruns the relay
     *  uplink, so a large file (e.g. a 90 MB apk) overflows that cap and bounces
     *  the phone↔relay socket ("Waiting for your phone"). We pause the producer
     *  while the socket's unsent backlog exceeds this — kept well under 16 MiB to
     *  leave headroom for the sendExecutor hop and concurrent media streams. */
    private static final long MEDIA_BACKPRESSURE_BYTES = 4L * 1024 * 1024;
    /** Hard cap on any single backpressure wait so a wedged socket can't pin a
     *  media thread forever (the socket's own failure path will fire first). */
    private static final long MEDIA_BACKPRESSURE_MAX_WAIT_MS = 30_000L;

    /** reqIds currently inside the chunk loop. We only honor mediaCancel for
     *  reqIds known to be active so a stale cancel can't leak entries
     *  forever — and so the cancel set's size is bounded by concurrent
     *  in-flight media fetches. */
    private final java.util.Set<String> activeMediaRequests =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> cancelledMediaRequests =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Browser asked us to stop streaming a media fetch (most commonly because
     * the user navigated away from the chat that owned the render). The chunk
     * loop checks this set on every iteration and breaks early.
     */
    private void handleMediaCancel(final JSONObject json) {
        final String reqId = json.optString("reqId", null);
        if (reqId != null && activeMediaRequests.contains(reqId)) {
            cancelledMediaRequests.add(reqId);
        }
    }

    private void handleMediaRequest(
            final CompanionTransport socket, final String sessionId, final JSONObject message) {
        // Dispatch off the reader thread (see mediaExecutor) so the whole
        // read+encrypt loop below never blocks inbound frame draining or the
        // other in-flight media requests.
        mediaExecutor.execute(() -> serveMediaRequest(socket, sessionId, message));
    }

    private void serveMediaRequest(
            final CompanionTransport socket, final String sessionId, final JSONObject message) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        final String reqId = message.optString("reqId", null);
        try {
            final String messageId = message.getString("messageId");
            final String convUuid = message.optString("conversation", null);
            final Message msg = findMessageByUuid(messageId, convUuid);
            if (msg == null) {
                sendBlobError(socket, session, "media", reqId, "Message not found");
                return;
            }
            // Don't stream while the phone's own download is still in flight.
            // getFile() is the FINAL path that HttpDownloadConnection writes —
            // and, for OMEMO, CipherOutputStream-decrypts — progressively, so
            // reading it mid-transfer hands the web a truncated blob that
            // decodes as a broken image (top strip then grey). The transferable
            // is non-null for the whole download+decrypt and cleared only by
            // finish() once the file is whole (a failed download clears it too
            // but flags the message deleted). Reply with a `mediaChunk` error so
            // the browser's _startMediaRetry (2 s poll) waits and re-requests
            // until the file settles, instead of caching the partial bytes.
            if (msg.getTransferable() != null || msg.isDeleted()) {
                sendBlobError(socket, session, "mediaChunk", reqId, "File still downloading");
                return;
            }
            final java.io.File file = service.getFileBackend().getFile(msg);
            final String mime = msg.getMimeType();
            // Stream the file in 64 KB chunks. Each chunk is its own
            // encrypted envelope so the WS writer interleaves with other
            // traffic instead of being monopolised by one giant payload.
            // The reqId-keyed stream on the browser side reassembles them
            // (see _pendingStreams in companion.js).
            final long total = file.length();
            if (reqId != null) activeMediaRequests.add(reqId);
            try (java.io.FileInputStream stream = new java.io.FileInputStream(file)) {
                byte[] cur = new byte[MEDIA_CHUNK_SIZE];
                int curLen = stream.read(cur);
                int seq = 0;
                while (curLen > 0) {
                    // Browser asked us to stop (chat-switch, message deleted).
                    // Drop the rest of the stream before encrypting the next
                    // chunk so we don't waste CPU and bandwidth on bytes the
                    // browser will throw away anyway.
                    if (reqId != null && cancelledMediaRequests.contains(reqId)) {
                        Log.d(TAG, "Media request cancelled mid-stream reqId=" + reqId);
                        break;
                    }
                    // One-chunk lookahead so we know whether to mark eof
                    // *before* sending the current chunk. The browser uses
                    // eof to resolve the streamed promise immediately.
                    final byte[] nxt = new byte[MEDIA_CHUNK_SIZE];
                    final int nxtLen = stream.read(nxt);
                    final boolean isLast = nxtLen <= 0;
                    final byte[] chunk = curLen == cur.length ? cur : java.util.Arrays.copyOf(cur, curLen);

                    final JSONObject header = new JSONObject();
                    header.put("type", "mediaChunk");
                    header.put("messageId", messageId);
                    header.put("seq", seq++);
                    if (reqId != null) header.put("reqId", reqId);
                    if (seq == 1) {
                        header.put("mimeType", mime);
                        header.put("totalBytes", total);
                    }
                    if (isLast) header.put("eof", true);
                    // Backpressure: pace ourselves to the socket's drain rate so
                    // the unsent backlog never approaches OkHttp's 16 MiB cap and
                    // trips a code-1001 self-close (see MEDIA_BACKPRESSURE_BYTES).
                    // We run on mediaExecutor, never the reader thread, so parking
                    // here only slows this stream, not inbound frame handling.
                    long waited = 0;
                    while (socket.bufferedAmount() > MEDIA_BACKPRESSURE_BYTES
                            && socket.isOpen()
                            && waited < MEDIA_BACKPRESSURE_MAX_WAIT_MS) {
                        if (reqId != null && cancelledMediaRequests.contains(reqId)) break;
                        try {
                            Thread.sleep(5);
                        } catch (final InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        waited += 5;
                    }
                    // Binary frame: header JSON + nonce + secretbox(chunk).
                    // Saves ~33% on the wire vs the previous JSON-base64 form
                    // and skips a base64 encode/decode pass on each end.
                    getWebSocketServer().sendEncryptedBinary(
                            socket, header, chunk, session.getSessionKey());

                    if (isLast) break;
                    cur = nxt;
                    curLen = nxtLen;
                }
            } finally {
                if (reqId != null) {
                    activeMediaRequests.remove(reqId);
                    cancelledMediaRequests.remove(reqId);
                }
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle media request", e);
            sendBlobError(socket, session, "media", reqId, e.getMessage());
        }
    }

    /**
     * Relay-mode counterpart of the HTTP /avatar/{hash} endpoint — ships
     * the cached avatar bytes back through the encrypted WS so the browser
     * doesn't need an HTTP route to the phone.
     */
    private void handleFetchAvatar(
            final CompanionTransport socket, final String sessionId, final JSONObject message) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        final String reqId = message.optString("reqId", null);
        try {
            final String hash = message.getString("hash");
            final byte[] bytes = getAvatarBytesByHash(hash);
            if (bytes == null) {
                sendBlobError(socket, session, "avatar", reqId, "not_cached");
                return;
            }
            final String mime = getAvatarMimeByHash(hash);
            final JSONObject response = new JSONObject();
            response.put("type", "avatar");
            response.put("hash", hash);
            response.put("mimeType", mime != null ? mime : "application/octet-stream");
            response.put("data", Base64.encodeToString(bytes, Base64.NO_WRAP));
            if (reqId != null) response.put("reqId", reqId);
            getWebSocketServer().sendEncrypted(socket, response, session.getSessionKey());
        } catch (final Exception e) {
            Log.w(TAG, "fetchAvatar failed", e);
            sendBlobError(socket, session, "avatar", reqId, e.getMessage());
        }
    }

    /**
     * Batched avatar fetch — collapses the per-member fan-out (one WS
     * round-trip per member, each with its own encrypt + send cycle) into
     * a single request/response. For a 15-member MUC this saves 14 WS
     * frames and 14 secretbox encryptions on the reader thread. Hashes
     * with no cached bytes are simply omitted from the response; the
     * browser detects their absence and falls back to per-hash fetch.
     */
    private void handleFetchAvatars(
            final CompanionTransport socket, final String sessionId, final JSONObject message) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        final String reqId = message.optString("reqId", null);
        try {
            final org.json.JSONArray hashes = message.getJSONArray("hashes");
            final JSONObject avatars = new JSONObject();
            for (int i = 0; i < hashes.length(); i++) {
                final String hash = hashes.optString(i, null);
                if (hash == null || hash.isEmpty()) continue;
                final byte[] bytes = getAvatarBytesByHash(hash);
                if (bytes == null) continue;
                final String mime = getAvatarMimeByHash(hash);
                final JSONObject entry = new JSONObject();
                entry.put("mimeType", mime != null ? mime : "application/octet-stream");
                entry.put("data", Base64.encodeToString(bytes, Base64.NO_WRAP));
                avatars.put(hash, entry);
            }
            final JSONObject response = new JSONObject();
            response.put("type", "avatars");
            response.put("avatars", avatars);
            if (reqId != null) response.put("reqId", reqId);
            getWebSocketServer().sendEncrypted(socket, response, session.getSessionKey());
        } catch (final Exception e) {
            Log.w(TAG, "fetchAvatars failed", e);
            sendBlobError(socket, session, "avatars", reqId, e.getMessage());
        }
    }

    private void sendBlobError(
            final CompanionTransport socket, final CompanionSession session,
            final String type, final String reqId, final String error) {
        try {
            final JSONObject resp = new JSONObject();
            resp.put("type", type);
            resp.put("error", error);
            if (reqId != null) resp.put("reqId", reqId);
            getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
        } catch (final Exception ignored) {}
    }

    // --- Session End ---

    private void handleSessionEnd(final String sessionId) {
        // Browser-initiated signout. Symmetric to handleSessionDeleteConfirm:
        // ack the relay first (while its WS is still healthy) so it can
        // free its in-memory queue entry — covers the relay-buffered
        // bufferedEnd case where the browser was online to send but the
        // phone was offline at the time. Then run the standard local
        // teardown via revokeSession (closes transports, clears push
        // gates, deletes DB row).
        sendDeleteAcknowledged(sessionId);
        final CompanionSession session = getDatabase().getCompanionSession(sessionId);
        if (session != null) {
            revokeSession(sessionId);
            notifySessionChanged();
        }
    }

    // ===== Confirmed-delete (two-phase commit) =====

    /**
     * User initiated a confirmed delete on the phone-side linked-devices
     * list. Mark the session as pending in DB, then ship a delete
     * request to the browser — wrapped in `bufferedDelete` for relay
     * sessions so the relay can hold it if the browser is offline, or
     * sent directly over the LAN WS for non-relay sessions. The session
     * row stays in the DB (with pendingDeleteAt > 0) and the UI shows
     * "Signing out — waiting for browser" until the browser confirms.
     */
    public void requestSessionDelete(final String sessionId) {
        final CompanionSession session = getDatabase().getCompanionSession(sessionId);
        if (session == null) return;
        session.setPendingDeleteAt(System.currentTimeMillis());
        getDatabase().updateCompanionSession(session);
        notifySessionChanged();
        sendDeleteRequestEnvelope(session);
    }

    /**
     * Ask the browser to persist a new keep-forever value for this
     * session. The DB row is intentionally NOT flipped yet — only when
     * the browser sends back {@code setKeepForeverAck} do we commit. If
     * no ack arrives within {@code timeoutMs}, or no transport exists,
     * {@code onFailure} fires and the caller (the toggle UI) reverts.
     *
     * <p>Browser is the source-of-persist on the web side (localStorage),
     * phone DB is the canonical state across reboots — those two are
     * kept in sync via the ack handshake.</p>
     *
     * <p>All callbacks fire on the main thread.</p>
     */
    public boolean requestKeepForeverChange(
            final String sessionId, final boolean desired, final long timeoutMs,
            final Runnable onAck, final Runnable onFailure) {
        final android.os.Handler main =
                new android.os.Handler(android.os.Looper.getMainLooper());
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.getHub().isSessionConnected(sessionId)) {
            if (onFailure != null) main.post(onFailure);
            return false;
        }
        final CompanionSession session = getDatabase().getCompanionSession(sessionId);
        if (session == null) {
            if (onFailure != null) main.post(onFailure);
            return false;
        }
        if (session.isKeepForever() == desired) {
            // Already in the requested state — synthesize a success so
            // the caller's UI settles without a roundtrip.
            if (onAck != null) main.post(onAck);
            return true;
        }
        // Supersede any earlier pending request for the same session
        // (rare; programmatic re-issue while one's still in flight).
        final PendingKeepForeverRequest previous = pendingKeepForever.remove(sessionId);
        if (previous != null) {
            previous.handler.removeCallbacks(previous.timeoutTask);
            if (previous.onFailure != null) main.post(previous.onFailure);
        }
        final String requestId = UUID.randomUUID().toString();
        final Runnable[] holder = new Runnable[1];
        holder[0] = () -> {
            // Timeout: drop pending iff still matches this requestId
            // (an ack may have raced in and removed it already).
            final PendingKeepForeverRequest current = pendingKeepForever.get(sessionId);
            if (current != null && current.requestId.equals(requestId)) {
                pendingKeepForever.remove(sessionId);
                if (current.onFailure != null) current.onFailure.run();
            }
        };
        final PendingKeepForeverRequest pending = new PendingKeepForeverRequest(
                requestId, desired, onAck, onFailure, main, holder[0]);
        pendingKeepForever.put(sessionId, pending);
        main.postDelayed(holder[0], timeoutMs);
        try {
            final JSONObject envelope = new JSONObject();
            envelope.put("action", "setKeepForever");
            envelope.put("requestId", requestId);
            envelope.put("keepForever", desired);
            ws.sendToSession(sessionId, envelope, session.getSessionKey());
            return true;
        } catch (final Exception e) {
            pendingKeepForever.remove(sessionId);
            main.removeCallbacks(holder[0]);
            if (onFailure != null) main.post(onFailure);
            return false;
        }
    }

    /** Has an outstanding keep-forever request? Activity uses this to
     *  keep the toggle disabled across loadSessions() rebuilds that may
     *  fire from unrelated session-change events while one's in flight. */
    public boolean isKeepForeverPending(final String sessionId) {
        return pendingKeepForever.containsKey(sessionId);
    }

    /** The value the user is waiting to confirm for an in-flight keep-forever
     *  request, so the toggle can keep showing the user's choice across
     *  loadSessions() rebuilds (e.g. an early clientInfo arriving mid-sync)
     *  instead of snapping back to the old DB value. */
    public boolean getKeepForeverPendingDesired(final String sessionId) {
        final PendingKeepForeverRequest pending = pendingKeepForever.get(sessionId);
        return pending != null && pending.desired;
    }

    /** Browser confirmed it persisted the new keep-forever value. Flip
     *  the DB row to the value we requested, drop the pending entry,
     *  fire onAck, and refresh the UI. */
    private void handleKeepForeverAck(final String sessionId, final JSONObject message) {
        final String requestId = message.optString("requestId", null);
        final boolean keepForever = message.optBoolean("keepForever", false);
        final PendingKeepForeverRequest pending = pendingKeepForever.get(sessionId);
        if (pending == null || requestId == null
                || !pending.requestId.equals(requestId)) {
            Log.w(TAG, "setKeepForeverAck for " + sessionId
                    + " has no matching pending request — ignoring");
            return;
        }
        pendingKeepForever.remove(sessionId);
        pending.handler.removeCallbacks(pending.timeoutTask);
        if (keepForever != pending.desired) {
            // Browser shouldn't echo a different value than we asked for.
            // Trust the request (what we sent + what the browser ack'd
            // having persisted is what we want in the DB).
            Log.w(TAG, "setKeepForeverAck echoed " + keepForever
                    + " but request was " + pending.desired);
        }
        final CompanionSession session = getDatabase().getCompanionSession(sessionId);
        if (session != null && session.isKeepForever() != pending.desired) {
            session.setKeepForever(pending.desired);
            getDatabase().updateCompanionSession(session);
        }
        notifySessionChanged();
        if (pending.onAck != null) pending.handler.post(pending.onAck);
    }

    /**
     * Escape hatch for stuck pending deletes (browser permanently gone,
     * relay state lost twice in a row, etc.). Tears the session down
     * locally without waiting for confirmation. The relay's queue entry
     * for this sid, if any, remains until the relay restarts; a future
     * browser appearance will still see the delete request (queued) and
     * sign out cleanly, then the relay-side ack from the next phone
     * encounter cleans up.
     */
    public void forceDeleteSession(final String sessionId) {
        // Same teardown as the immediate-delete path used pre-feature;
        // reuses revokeSession so we also clear push-gate caches and
        // re-evaluate the foreground service.
        revokeSession(sessionId);
        notifySessionChanged();
    }

    /**
     * Browser confirmed it has signed out. Finalize: drop the row, ack
     * the relay so it can free its queued state, refresh the UI.
     */
    private void handleSessionDeleteConfirm(final String sessionId) {
        // Send the ack BEFORE local teardown so the outer envelope goes
        // over the relay WS while it's still alive (revokeSession closes
        // it). Idempotent at the relay: a duplicate ack is a no-op once
        // the queue is already empty.
        sendDeleteAcknowledged(sessionId);
        // Idempotent on the phone too: if the session is already gone
        // (e.g. a duplicate confirm from a re-bridged browser after we
        // already cleaned up), the only side effect of revokeSession on
        // a missing row is a no-op DB delete.
        final CompanionSession session = getDatabase().getCompanionSession(sessionId);
        if (session != null) {
            revokeSession(sessionId);
            notifySessionChanged();
        }
    }

    /**
     * Resend pending-delete requests for every session hosted on the
     * given relay domain. Called by CompanionHub when it detects the
     * relay rebooted (lost its in-memory queue). STRICTLY scoped to the
     * domain — sessions on other relays are untouched.
     */
    public void replayPendingDeletesForRelay(final String relayDomain) {
        if (relayDomain == null || relayDomain.isEmpty()) return;
        for (final CompanionSession s : getDatabase().getCompanionSessions(getAccount().getUuid())) {
            if (s.getPendingDeleteAt() <= 0) continue;
            final String relayUrl = s.getRelayUrl();
            if (relayUrl == null) continue;
            try {
                final String host = java.net.URI.create(relayUrl).getHost();
                if (!relayDomain.equals(host)) continue;
            } catch (final Exception ignored) {
                continue;
            }
            Log.d(TAG, "Replaying pending delete for sid=" + s.getSessionId()
                    + " on " + relayDomain);
            sendDeleteRequestEnvelope(s);
        }
    }

    /**
     * Build the encrypted inner sessionDeleteRequest envelope and ship
     * it to the browser. For relay sessions, wraps in `bufferedDelete`
     * so the relay queues + forwards. For LAN sessions, sends inner
     * directly via the existing connected transport.
     */
    private void sendDeleteRequestEnvelope(final CompanionSession session) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) return;
        final byte[] sessionKey = session.getSessionKey();
        if (sessionKey == null) return;
        final String sid = session.getSessionId();
        try {
            final JSONObject inner = new JSONObject();
            inner.put("action", "sessionDeleteRequest");
            inner.put("sessionId", sid);
            if (session.getRelayUrl() != null) {
                // Relay-routed: build the inner-encrypted envelope as a
                // string, then wrap in a plaintext bufferedDelete that
                // the relay intercepts. The relay's queue lives in memory
                // and is replayed if the relay restarts (via relayInfo
                // bootTs check on the phone side).
                final JSONObject innerEnvelope = encryptToEnvelope(inner, sessionKey);
                final JSONObject outer = new JSONObject();
                outer.put("action", "bufferedDelete");
                outer.put("sid", sid);
                outer.put("payload", innerEnvelope.toString());
                // Send via the session's own relay client so it routes to the
                // correct relay (the one that hosts this sid). (Re)create the
                // client when there's none or only a STOPPED husk lingering in
                // the map (e.g. dropped by the Wi-Fi-only metered gate, or a
                // permanent-reject that called stop() without removing it) —
                // otherwise sendOrStash on a null/dead socket would silently
                // drop the user's sign-out. startRelayClient evicts a stopped
                // client and recreates it; connect() is metered-exempt while the
                // session is pending delete, so a deliberate sign-out still ships.
                eu.siacs.conversations.services.CompanionRelayClient relayClient =
                        ws.getHub().getRelayClient(sid);
                if (relayClient == null || relayClient.isStopped()) {
                    relayClient = ws.startRelayClient(
                            sid, getAccount().getJid().asBareJid().toString(),
                            session.getRelayUrl(), null);
                }
                // Robust delivery: sends now if the relay accepted our hello,
                // else stashes the bufferedDelete to flush the moment the
                // (freshly-started or reconnecting) socket authenticates. The
                // relay queues it for the browser, so a brief metered socket
                // suffices even when the device is offline.
                if (relayClient != null) {
                    relayClient.sendOrStashRelayControlFrame(outer.toString());
                }
            } else {
                // LAN: send the inner encrypted envelope directly to
                // whichever transport is currently bridged for this sid
                // (no relay outer wrap). If the browser is offline, the
                // request will go nowhere; next onCompanionConnected for
                // this sid will retry.
                ws.sendToSession(sid, inner, sessionKey);
            }
        } catch (final Exception e) {
            Log.w(TAG, "sendDeleteRequestEnvelope failed", e);
        }
    }

    /**
     * Send a plaintext deleteAcknowledged outer envelope to the relay,
     * telling it that this phone has received the browser's confirmation
     * and finalized the delete — so the relay can drop its in-memory
     * queue entry for this sid.
     */
    private void sendDeleteAcknowledged(final String sessionId) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) return;
        try {
            final eu.siacs.conversations.services.CompanionRelayClient relayClient =
                    ws.getHub().getRelayClient(sessionId);
            if (relayClient == null) return; // LAN session, nothing to ack
            final JSONObject outer = new JSONObject();
            outer.put("action", "deleteAcknowledged");
            outer.put("sid", sessionId);
            relayClient.sendText(outer.toString());
        } catch (final Exception e) {
            Log.w(TAG, "sendDeleteAcknowledged failed", e);
        }
    }

    /**
     * Encrypt a JSON object with the session key, returning a JSONObject
     * of the form `{action, encrypted: {nonce, box}}` — same shape the
     * normal LAN protocol uses, just built outside the WS send path so
     * we can stuff it into a relay-outer envelope.
     */
    private JSONObject encryptToEnvelope(final JSONObject inner, final byte[] sessionKey)
            throws Exception {
        final byte[] plaintext = inner.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final byte[] nonce = eu.siacs.conversations.crypto.NaClCrypto.randomNonce();
        final byte[] box = eu.siacs.conversations.crypto.NaClCrypto.secretbox(plaintext, nonce, sessionKey);
        final JSONObject encrypted = new JSONObject();
        encrypted.put("nonce", android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP));
        encrypted.put("box", android.util.Base64.encodeToString(box, android.util.Base64.NO_WRAP));
        final JSONObject envelope = new JSONObject();
        envelope.put("action", inner.optString("action"));
        envelope.put("encrypted", encrypted);
        return envelope;
    }

    /**
     * Browser told us its "OS - Browser" label. Stored on the session
     * row so the linked-devices UI can show it. Sent post-pair and
     * post-reconnect, so we capture it once and re-confirm whenever
     * the browser re-establishes.
     */
    private void handleClientInfo(final String sessionId, final JSONObject message) {
        final String platform = message.optString("platform", null);
        // Guard against null/empty platform clearing a previously-set
        // value. The user's intent is "once OS/browser is known, never
        // unset it" — the only way it should change is to a new
        // non-empty value when the browser is on a different
        // device/build next time.
        if (platform == null || platform.isEmpty()) return;
        if (platform.length() > 64) return; // sanity cap
        // Use the CACHED session, not a fresh DB load. CompanionHttpServer's
        // hot-path message dispatch already holds a cached reference and
        // calls setLastActivity + updateCompanionSession on every message,
        // which writes ALL fields back to DB. If we modify a freshly-loaded
        // session here, the cache still has the stale clientPlatform=null
        // — and the next inbound message will write that stale null back
        // to DB, wiping the platform we just stored. Modifying the
        // cached object keeps every other code path in sync.
        final CompanionHttpServer ws = getWebSocketServer();
        final CompanionSession session = ws != null
                ? ws.getCachedSession(sessionId)
                : getDatabase().getCompanionSession(sessionId);
        if (session == null) return;
        if (platform.equals(session.getClientPlatform())) return; // no change
        session.setClientPlatform(platform);
        getDatabase().updateCompanionSession(session);
        notifySessionChanged();
    }

    /**
     * Replays push events the client missed while it was disconnected.
     * If the client's lastSeq is older than the server's ring buffer,
     * responds with catchUpTooOld so the client falls back to syncDelta.
     */
    private void handleCatchUp(
            final CompanionTransport socket, final String sessionId, final JSONObject message) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        final long lastSeq = message.optLong("lastSeq", 0);
        final String reqId = message.optString("reqId", null);
        final boolean replayed = getWebSocketServer().catchUp(socket, sessionId, session.getSessionKey(), lastSeq);
        try {
            final JSONObject resp = new JSONObject();
            if (reqId != null) resp.put("reqId", reqId);
            if (replayed) {
                resp.put("catchUpOk", true);
                resp.put("currentSeq", getWebSocketServer().getCurrentSeq());
            } else {
                resp.put("catchUpTooOld", true);
            }
            getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
        } catch (final JSONException ignored) {}
    }

    // --- Call signaling relay ---

    private static volatile eu.siacs.conversations.xmpp.jingle.CompanionCallRelay activeCallRelay;

    // Pending JMI proposal state for outgoing web companion calls (static — shared across accounts)
    private static volatile String pendingCompanionSessionId;
    private static volatile String pendingCompanionSdp;
    private static volatile eu.siacs.conversations.xmpp.Jid pendingCompanionJid;
    private static volatile Account callAccount;
    private static volatile int pendingCompanionDiscoveryAttempt = 0;
    private static volatile java.util.concurrent.ScheduledFuture<?> pendingCompanionDiscoveryFuture;
    private static final java.util.List<JSONObject> pendingCompanionIceCandidates = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    public void clearActiveCallRelay() {
        this.activeCallRelay = null;
    }

    // Clear the active relay only if it's still the one that terminated. Every
    // terminate path (peer hang-up, answered-elsewhere, local error, web end)
    // funnels through here so a dead relay can't linger — previously a
    // remote-initiated terminate flipped state to TERMINATED and notified the
    // web but left this field pointing at the dead call, so late/duplicate
    // Jingle packets re-routed to it (re-pushing stale callTerminated/ICE) and
    // a new call could read a phantom "call in progress". The identity guard
    // means a call that started after this one terminated is never wiped.
    public void clearActiveCallRelayIfCurrent(
            final eu.siacs.conversations.xmpp.jingle.CompanionCallRelay relay) {
        if (activeCallRelay == relay) {
            activeCallRelay = null;
        }
        // Log an outgoing web call on ANY teardown path (remote hang-up / reject /
        // error). No-op for incoming relays, and fires at most once per relay
        // (tryMarkCallLogWritten) so the web-end path — which already logged with the
        // web-tracked duration — wins over this connect-timestamp fallback.
        writeCompanionOutgoingCallLog(relay, -1);
    }

    public eu.siacs.conversations.xmpp.jingle.CompanionCallRelay getActiveCallRelay() {
        return activeCallRelay;
    }

    /**
     * Called from JingleRtpConnection when an incoming call is received.
     * Creates a CompanionCallRelay to bridge the signaling to the web.
     */
    public void createCallRelay(final Account account, final eu.siacs.conversations.xmpp.Jid remoteJid,
                                 final String sessionId, final eu.siacs.conversations.xmpp.jingle.RtpContentMap contentMap) {
        // Clean up old relay silently (don't push terminate for old session)
        this.activeCallRelay = null;
        this.activeCallRelay = new eu.siacs.conversations.xmpp.jingle.CompanionCallRelay(
                service, account, remoteJid, sessionId);
        this.activeCallRelay.handleIncomingOffer(contentMap);
    }

    private void handleCallInitiate(final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            // Clean up previous call
            if (activeCallRelay != null) {
                activeCallRelay.handleWebEnd();
                activeCallRelay = null;
            }
            final String jid = json.getString("jid");
            final String sdp = json.optString("sdp", null);
            final String accountJid = json.optString("account", null);

            // Use JMI propose flow like Android does
            final eu.siacs.conversations.xmpp.Jid bareJid = eu.siacs.conversations.xmpp.Jid.of(jid);
            final java.util.Set<eu.siacs.conversations.xmpp.jingle.Media> media = new java.util.LinkedHashSet<>();
            media.add(eu.siacs.conversations.xmpp.jingle.Media.AUDIO);
            if (json.has("media")) {
                final org.json.JSONArray mediaArr = json.getJSONArray("media");
                for (int i = 0; i < mediaArr.length(); i++) {
                    if ("video".equals(mediaArr.getString(i))) {
                        media.add(eu.siacs.conversations.xmpp.jingle.Media.VIDEO);
                    }
                }
            }

            // Find the correct account for this contact
            if (accountJid != null) {
                for (final var account : service.getAccounts()) {
                    if (account.getJid().asBareJid().toString().equals(accountJid)
                            && account.isEnabled() && account.getXmppConnection() != null) {
                        this.callAccount = account;
                        break;
                    }
                }
            }
            if (this.callAccount == null) {
                // Fallback: find account that has this contact in roster
                for (final var account : service.getAccounts()) {
                    if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                    final var contact = account.getRoster().getContact(bareJid);
                    if (contact != null && contact.showInRoster()) {
                        this.callAccount = account;
                        break;
                    }
                }
            }

            // Generate session ID for the JMI proposal
            final String proposalSessionId = eu.siacs.conversations.utils.CryptoHelper.random(16);

            // Store pending companion proposal
            this.pendingCompanionSessionId = proposalSessionId;
            this.pendingCompanionSdp = sdp;
            this.pendingCompanionJid = bareJid;

            // Push session ID to web
            final JSONObject notify = new JSONObject();
            notify.put("type", "callSessionId");
            notify.put("sessionId", proposalSessionId);
            pushCallSignaling(notify);

            // Push initial status
            final JSONObject statusMsg = new JSONObject();
            statusMsg.put("type", "callStatus");
            statusMsg.put("sessionId", proposalSessionId);
            statusMsg.put("status", "finding-device");
            pushCallSignaling(statusMsg);

            // Send JMI propose with discovery retry (matching Android: 20 attempts × 12s = 4 min)
            this.pendingCompanionDiscoveryAttempt = 0;
            scheduleCompanionDiscovery(bareJid, proposalSessionId, media);

            Log.d(TAG, "Sent JMI propose for web call to " + bareJid + " session=" + proposalSessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to initiate call", e);
        }
    }

    private void cancelCompanionDiscovery() {
        if (pendingCompanionDiscoveryFuture != null) {
            pendingCompanionDiscoveryFuture.cancel(false);
            pendingCompanionDiscoveryFuture = null;
        }
    }

    private static final int MAX_COMPANION_DISCOVERY_ATTEMPTS = 20;
    private static final long COMPANION_DISCOVERY_TIMEOUT_MS = 12000;

    private void scheduleCompanionDiscovery(
            final eu.siacs.conversations.xmpp.Jid jid,
            final String sessionId,
            final java.util.Set<eu.siacs.conversations.xmpp.jingle.Media> media) {
        // Send initial propose from the correct account
        final Account proposalAccount = this.callAccount != null ? this.callAccount : getAccount();
        final var jmm = proposalAccount.getXmppConnection()
                .getManager(eu.siacs.conversations.xmpp.manager.JingleMessageManager.class);
        jmm.propose(jid, sessionId, media);

        // Schedule timeout — if no proceed/ringing within 6s, retry with new session
        if (pendingCompanionDiscoveryFuture != null) {
            pendingCompanionDiscoveryFuture.cancel(false);
        }
        pendingCompanionDiscoveryFuture = service.internalPingExecutor.schedule(() -> {
            // Check if still pending (not yet proceeded/rejected/cancelled)
            if (pendingCompanionSessionId == null || !pendingCompanionSessionId.equals(sessionId)) {
                return; // Already handled
            }
            pendingCompanionDiscoveryAttempt++;
            if (pendingCompanionDiscoveryAttempt >= MAX_COMPANION_DISCOVERY_ATTEMPTS) {
                Log.w(TAG, "Companion discovery failed after " + MAX_COMPANION_DISCOVERY_ATTEMPTS + " attempts");
                handleCompanionProposalFailed(sessionId, "connectivity-error");
                cancelCompanionDiscovery();
                pendingCompanionSessionId = null;
                pendingCompanionSdp = null;
                pendingCompanionJid = null;
                return;
            }
            // Retract old proposal and send new one with fresh session ID
            Log.d(TAG, "Companion discovery attempt " + pendingCompanionDiscoveryAttempt + " for " + jid);
            jmm.retract(jid, sessionId);
            final String newSessionId = eu.siacs.conversations.utils.CryptoHelper.random(16);
            pendingCompanionSessionId = newSessionId;
            // Push attempt status to web
            try {
                final JSONObject statusMsg = new JSONObject();
                statusMsg.put("type", "callStatus");
                statusMsg.put("sessionId", newSessionId);
                statusMsg.put("status", "finding-device");
                statusMsg.put("attempt", pendingCompanionDiscoveryAttempt);
                pushCallSignaling(statusMsg);
            } catch (final Exception ignored) {}
            // Notify web of new session ID
            try {
                final JSONObject notify = new JSONObject();
                notify.put("type", "callSessionId");
                notify.put("sessionId", newSessionId);
                pushCallSignaling(notify);
            } catch (final Exception ignored) {}
            // Recurse with new session
            scheduleCompanionDiscovery(jid, newSessionId, media);
        }, COMPANION_DISCOVERY_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /**
     * Called by JingleManager when proceed is received for a web companion proposal.
     * Creates the CompanionCallRelay and sends session-initiate with the stored SDP.
     */
    public void handleCompanionProceed(final eu.siacs.conversations.xmpp.Jid from, final String sessionId) {
        if (pendingCompanionSessionId == null || !pendingCompanionSessionId.equals(sessionId)) {
            Log.w(TAG, "No pending companion proposal for session " + sessionId);
            return;
        }
        // Cancel discovery retry — device found
        if (pendingCompanionDiscoveryFuture != null) {
            pendingCompanionDiscoveryFuture.cancel(false);
            pendingCompanionDiscoveryFuture = null;
        }
        try {
            // Push "ringing" status
            final JSONObject statusMsg = new JSONObject();
            statusMsg.put("type", "callStatus");
            statusMsg.put("sessionId", sessionId);
            statusMsg.put("status", "ringing");
            pushCallSignaling(statusMsg);

            // Create relay targeting the specific resource that responded
            final Account relayAccount = this.callAccount != null ? this.callAccount : getAccount();
            this.activeCallRelay = new eu.siacs.conversations.xmpp.jingle.CompanionCallRelay(
                    service, relayAccount, from, sessionId);
            // Web-originated OUTGOING call: no JingleRtpConnection exists to write the
            // call log, so CompanionManager logs it at teardown (see
            // writeCompanionOutgoingCallLog). Incoming relays leave this false.
            this.activeCallRelay.setOutgoing(true);

            // Send session-initiate with stored SDP
            if (pendingCompanionSdp != null && !pendingCompanionSdp.isEmpty()) {
                activeCallRelay.handleWebSdpOffer(pendingCompanionSdp);
            }

            // Flush queued ICE candidates now that relay exists
            if (!pendingCompanionIceCandidates.isEmpty()) {
                Log.d(TAG, "Flushing " + pendingCompanionIceCandidates.size() + " queued ICE candidates");
                for (final JSONObject ic : pendingCompanionIceCandidates) {
                    try {
                        activeCallRelay.handleWebIceCandidate(
                                ic.getString("candidate"),
                                ic.getString("sdpMid"),
                                ic.getInt("sdpMLineIndex"));
                    } catch (final Exception e) {
                        Log.w(TAG, "Failed to flush queued ICE candidate", e);
                    }
                }
                pendingCompanionIceCandidates.clear();
            }

            // Clear pending state
            pendingCompanionSdp = null;
            pendingCompanionJid = null;
            cancelCompanionDiscovery();
        pendingCompanionSessionId = null;

            Log.d(TAG, "Created companion call relay after JMI proceed from " + from);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle companion proceed", e);
        }
    }

    /**
     * Called by JingleManager when ringing is received for a web companion proposal.
     */
    public void handleCompanionRinging(final String sessionId) {
        if (pendingCompanionSessionId == null || !pendingCompanionSessionId.equals(sessionId)) {
            return;
        }
        // Cancel discovery retry — device is ringing
        if (pendingCompanionDiscoveryFuture != null) {
            pendingCompanionDiscoveryFuture.cancel(false);
            pendingCompanionDiscoveryFuture = null;
        }
        try {
            final JSONObject statusMsg = new JSONObject();
            statusMsg.put("type", "callStatus");
            statusMsg.put("sessionId", sessionId);
            statusMsg.put("status", "ringing");
            pushCallSignaling(statusMsg);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to notify web of ringing", e);
        }
    }

    /**
     * Check if a session ID matches a pending web companion proposal.
     */
    public boolean isCompanionProposal(final String sessionId) {
        return pendingCompanionSessionId != null && pendingCompanionSessionId.equals(sessionId);
    }

    /**
     * Called when a companion proposal times out or is rejected.
     */
    public void handleCompanionProposalFailed(final String sessionId, final String reason) {
        if (pendingCompanionSessionId == null || !pendingCompanionSessionId.equals(sessionId)) {
            return;
        }
        try {
            final JSONObject data = new JSONObject();
            data.put("type", "callTerminated");
            data.put("sessionId", sessionId);
            data.put("reason", reason);
            pushCallSignaling(data);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to notify web of proposal failure", e);
        }
        cancelCompanionDiscovery();
        // Parity with Android writeLogMissedOutgoing: a timed-out / rejected outgoing
        // web call (no relay ever created) still leaves a missed bubble. Captured
        // before the pending-state nulling below; deduped against the web-cancel path
        // (handleCallEnd) because whichever nulls pendingCompanionSessionId first makes
        // the other early-return.
        writeCompanionMissedOutgoing(callAccount, pendingCompanionJid, sessionId);
        pendingCompanionSessionId = null;
        pendingCompanionSdp = null;
        pendingCompanionJid = null;
        pendingCompanionIceCandidates.clear();
    }

    private void handleCallAccept(final String originSessionId, final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            final String sdp = json.optString("sdp", null);
            Log.w(TAG, "COMPANION_CALL: handleCallAccept sessionId=" + callSessionId + " hasSdp=" + (sdp != null));
            // Tell any OTHER paired browsers that someone picked up — stops
            // their incoming-call overlay/ringtone immediately instead of
            // ringing until their 30s timeout. Mirrors what an accept-from-
            // self carbon does for Android peer devices. Fires regardless
            // of whether the SDP arrived in this message or the initial
            // empty-accept; the second session shouldn't keep ringing in
            // either case.
            if (originSessionId != null) {
                try {
                    final JSONObject other = new JSONObject();
                    other.put("type", "callTerminated");
                    other.put("sessionId", callSessionId);
                    other.put("reason", "answered-elsewhere");
                    final var ws = getWebSocketServer();
                    if (ws != null) {
                        // Live-only: "answered/rejected-elsewhere" is ephemeral
                        // ring-state for the OTHER tabs; recording it replayed a
                        // stale terminate on reconnect. A tab that blips exactly
                        // at accept-time falls back to its own 30s ring timeout.
                        ws.broadcastLiveOnlyToOthers(
                                other, getDatabase(), originSessionId);
                    }
                } catch (final Exception ignored) {}
            }

            if (sdp != null && !sdp.isEmpty()) {
                // We have an SDP answer from the web — relay it as Jingle session-accept
                Log.w(TAG, "COMPANION_CALL: relay=" + (activeCallRelay != null ? activeCallRelay.getSessionId() : "null")
                        + " vs web=" + callSessionId);
                if (activeCallRelay != null && activeCallRelay.getSessionId().equals(callSessionId)) {
                    activeCallRelay.handleWebAccept(sdp);
                    Log.w(TAG, "COMPANION_CALL: relayed web SDP answer via CompanionCallRelay");
                } else {
                    // Search ALL accounts for the JingleRtpConnection (multi-account support)
                    eu.siacs.conversations.xmpp.jingle.JingleRtpConnection rtpConn = null;
                    for (final Account acct : service.getAccounts()) {
                        if (!acct.isEnabled() || acct.getXmppConnection() == null) continue;
                        final var jm = acct.getXmppConnection()
                                .getManager(eu.siacs.conversations.xmpp.manager.JingleManager.class);
                        rtpConn = jm.findRtpConnectionBySessionId(callSessionId);
                        if (rtpConn != null) break;
                    }
                    if (rtpConn != null) {
                        final String normalized = eu.siacs.conversations.xmpp.jingle.CompanionCallRelay
                                .normalizeSessionFingerprintStatic(sdp);
                        final var parsed = eu.siacs.conversations.xmpp.jingle.SessionDescription.parse(normalized);
                        final var contentMap = eu.siacs.conversations.xmpp.jingle.RtpContentMap.of(parsed, false);
                        rtpConn.sendSessionAcceptForCompanion(contentMap);
                        Log.w(TAG, "COMPANION_CALL: relayed SDP answer directly via JingleRtpConnection");
                    } else {
                        Log.w(TAG, "COMPANION_CALL: no matching relay or connection for SDP answer");
                    }
                }
            } else {
                // No SDP yet — this is the initial accept. Send proceed to trigger session-initiate.
                // Do NOT call acceptCall() as that would create a phone-side WebRTC session.
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                    // Search ALL accounts for the JingleRtpConnection (multi-account support)
                    eu.siacs.conversations.xmpp.jingle.JingleRtpConnection found = null;
                    for (final Account acct : service.getAccounts()) {
                        if (!acct.isEnabled() || acct.getXmppConnection() == null) continue;
                        final var jm = acct.getXmppConnection()
                                .getManager(eu.siacs.conversations.xmpp.manager.JingleManager.class);
                        found = jm.findRtpConnectionBySessionId(callSessionId);
                        if (found != null) break;
                    }
                    if (found != null) {
                        found.proceedForCompanion();
                        Log.w(TAG, "COMPANION_CALL: sent proceed for " + callSessionId);
                    } else {
                        Log.w(TAG, "COMPANION_CALL: no JingleRtpConnection found for " + callSessionId);
                    }
                });
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to accept call", e);
        }
    }

    private void handleCallReject(final String originSessionId, final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            // Mirror the accept-fan-out: stop the ringing on every other
            // paired browser when one of them rejects, so all sessions
            // converge on the same call state.
            if (originSessionId != null) {
                try {
                    final JSONObject other = new JSONObject();
                    other.put("type", "callTerminated");
                    other.put("sessionId", callSessionId);
                    other.put("reason", "rejected-elsewhere");
                    final var ws = getWebSocketServer();
                    if (ws != null) {
                        // Live-only: "answered/rejected-elsewhere" is ephemeral
                        // ring-state for the OTHER tabs; recording it replayed a
                        // stale terminate on reconnect. A tab that blips exactly
                        // at accept-time falls back to its own 30s ring timeout.
                        ws.broadcastLiveOnlyToOthers(
                                other, getDatabase(), originSessionId);
                    }
                } catch (final Exception ignored) {}
            }
            // If this is a pending JMI proposal, retract it
            if (pendingCompanionSessionId != null && pendingCompanionSessionId.equals(callSessionId)) {
                if (pendingCompanionJid != null) {
                    final Account rejectAccount = callAccount != null ? callAccount : getAccount();
                    final var jmm = rejectAccount.getXmppConnection()
                            .getManager(eu.siacs.conversations.xmpp.manager.JingleMessageManager.class);
                    jmm.retract(pendingCompanionJid, callSessionId);
                    Log.d(TAG, "Retracted JMI proposal for web reject: " + callSessionId);
                }
                cancelCompanionDiscovery();
                pendingCompanionSessionId = null;
                pendingCompanionSdp = null;
                pendingCompanionJid = null;
                callAccount = null;
                return;
            }
            if (activeCallRelay != null && activeCallRelay.getSessionId().equals(callSessionId)) {
                activeCallRelay.handleWebReject();
                activeCallRelay = null;
            }
            cleanupJingleConnection(callSessionId);
            Log.d(TAG, "Call rejected via web: " + callSessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to reject call", e);
        }
    }

    private void handleCallEnd(final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            final int duration = json.optInt("duration", 0);
            // If this is a pending JMI proposal, retract it
            if (pendingCompanionSessionId != null && pendingCompanionSessionId.equals(callSessionId)) {
                if (pendingCompanionJid != null) {
                    for (final Account acct : service.getAccounts()) {
                        if (!acct.isEnabled() || acct.getXmppConnection() == null) continue;
                        try {
                            acct.getXmppConnection()
                                    .getManager(eu.siacs.conversations.xmpp.manager.JingleMessageManager.class)
                                    .retract(pendingCompanionJid, callSessionId);
                        } catch (final Exception ignored) {}
                    }
                    Log.d(TAG, "Retracted JMI proposal for web end: " + callSessionId);
                }
                // Parity with Android writeLogMissedOutgoing: a web call abandoned
                // before the peer answered still leaves a missed/cancelled bubble.
                writeCompanionMissedOutgoing(callAccount, pendingCompanionJid, callSessionId);
                cancelCompanionDiscovery();
                pendingCompanionSessionId = null;
                pendingCompanionSdp = null;
                pendingCompanionJid = null;
                callAccount = null;
                return;
            }
            // Capture the relay locally: handleWebEnd() now clears the field via
            // clearActiveCallRelayIfCurrent, so reading activeCallRelay again for
            // the handleRemoteTerminate call would NPE. handleWebEnd notifies the
            // peer; handleRemoteTerminate delivers the single web-side echo.
            final var endingRelay = activeCallRelay;
            if (endingRelay != null && endingRelay.getSessionId().equals(callSessionId)) {
                // Web hung up: log with the web-tracked duration (write-once guard
                // makes the teardown fallback in clearActiveCallRelayIfCurrent a no-op).
                writeCompanionOutgoingCallLog(endingRelay, duration);
                endingRelay.handleWebEnd();
                endingRelay.handleRemoteTerminate("ended");
                activeCallRelay = null;
            }
            // Clean up JingleRtpConnection
            cleanupJingleConnection(callSessionId);
            // Also retract any JMI proposal for this session
            eu.siacs.conversations.xmpp.Jid retractJid = pendingCompanionJid;
            if (retractJid == null) {
                final String jidStr = json.optString("jid", null);
                if (jidStr != null && !jidStr.isEmpty()) {
                    try { retractJid = eu.siacs.conversations.xmpp.Jid.of(jidStr); } catch (final Exception ignored) {}
                }
            }
            if (retractJid != null) {
                for (final Account acct : service.getAccounts()) {
                    if (!acct.isEnabled() || acct.getXmppConnection() == null) continue;
                    try {
                        acct.getXmppConnection()
                                .getManager(eu.siacs.conversations.xmpp.manager.JingleMessageManager.class)
                                .retract(retractJid, callSessionId);
                    } catch (final Exception ignored) {}
                }
            }
            Log.d(TAG, "Call ended via web: " + callSessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to end call", e);
        }
    }

    /**
     * Write + push the call log for a WEB-ORIGINATED OUTGOING call. Such calls have
     * NO JingleRtpConnection, so the native writer never logs them — this is their
     * only log. Fires exactly once per relay (tryMarkCallLogWritten) no matter which
     * teardown path arrives first:
     *   - web hang-up (handleCallEnd) passes the web-tracked duration (>= 0);
     *   - remote hang-up / reject / error (clearActiveCallRelayIfCurrent) passes -1,
     *     so duration + answered-ness come from the relay's own connect timestamp
     *     (never ACTIVE -> missed/unanswered outgoing bubble).
     * Attributed to the relay's own final Account (immune to the callAccount volatile
     * null-race) and keyed to the relay session id (remoteMsgId) so a later JMI/MAM
     * row updates rather than duplicates. No-op for incoming relays (logged natively).
     */
    private void writeCompanionOutgoingCallLog(
            final eu.siacs.conversations.xmpp.jingle.CompanionCallRelay relay, final int explicitDurationSecs) {
        if (relay == null || !relay.isOutgoing()) return;
        if (!relay.tryMarkCallLogWritten()) return;
        final Account acct = relay.getAccount();
        final var remoteJid = relay.getRemoteJid();
        if (acct == null || remoteJid == null) return;
        // successful = the call was actually answered. wasConnected() (activeAtMs set
        // at state=ACTIVE) is authoritative even when the web-reported duration rounds
        // to 0s (a sub-second-answered call would otherwise mislabel as missed).
        final boolean connected = explicitDurationSecs > 0 || relay.wasConnected();
        final long duration = explicitDurationSecs >= 0
                ? explicitDurationSecs : relay.getConnectedDurationSeconds();
        final String sid = relay.getSessionId();
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                final Conversation conversation =
                        service.findOrCreateConversation(acct, remoteJid.asBareJid(), false, false);
                // Dedup: both call-log writers post to the main looper (serialized), so
                // a same-session STATUS_SEND row already present means a racing missed/
                // teardown path logged this call first — skip to avoid a duplicate bubble.
                if (conversation.findRtpSession(sid, Message.STATUS_SEND) != null) return;
                final Message m = new Message(
                        conversation, Message.STATUS_SEND, Message.TYPE_RTP_SESSION, sid);
                m.setCounterpart(remoteJid);
                m.setBody(new eu.siacs.conversations.entities.RtpSessionStatus(
                        connected, Math.max(0, duration)).toString());
                conversation.add(m);
                service.createMessageAsync(m);
                service.updateConversationUi();
                service.relayNewMessageToCompanion(m);
                Log.d(TAG, "Wrote outgoing web call log connected=" + connected
                        + " dur=" + duration + "s sid=" + sid);
            } catch (final Exception e) {
                Log.w(TAG, "Failed to write outgoing companion call log", e);
            }
        });
    }

    /**
     * Write + push a MISSED/cancelled OUTGOING call log for a web call abandoned
     * before the peer answered (web cancels a ringing proposal, or the JMI proposal
     * fails/times out). Parity with Android's JingleManager.writeLogMissedOutgoing.
     */
    private void writeCompanionMissedOutgoing(
            final Account account, final eu.siacs.conversations.xmpp.Jid jid, final String sessionId) {
        if (account == null || jid == null) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                final Conversation conversation =
                        service.findOrCreateConversation(account, jid.asBareJid(), false, false);
                // Dedup on the (serialized) main looper: if a row for this session was
                // already logged by a racing missed/teardown path, skip. Fixes the
                // cross-thread double-write between handleCallEnd and
                // handleCompanionProposalFailed (both pass their pending guard).
                if (conversation.findRtpSession(sessionId, Message.STATUS_SEND) != null) return;
                final Message m = new Message(
                        conversation, Message.STATUS_SEND, Message.TYPE_RTP_SESSION, sessionId);
                m.setCounterpart(jid);
                m.setBody(new eu.siacs.conversations.entities.RtpSessionStatus(false, 0).toString());
                conversation.add(m);
                service.createMessageAsync(m);
                service.updateConversationUi();
                service.relayNewMessageToCompanion(m);
            } catch (final Exception e) {
                Log.w(TAG, "Failed to write missed outgoing companion call log", e);
            }
        });
    }

    private void cleanupJingleConnection(final String sessionId) {
        // Search ALL accounts (multi-account support)
        for (final Account acct : service.getAccounts()) {
            if (!acct.isEnabled() || acct.getXmppConnection() == null) continue;
            try {
                final var jm = acct.getXmppConnection()
                        .getManager(eu.siacs.conversations.xmpp.manager.JingleManager.class);
                final var rtpConn = jm.findRtpConnectionBySessionId(sessionId);
                if (rtpConn != null) {
                    rtpConn.endCall();
                    Log.d(TAG, "Cleaned up JingleRtpConnection for " + sessionId);
                    return;
                }
            } catch (final Exception ignored) {}
        }
    }

    private void handleCallIceCandidate(final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            final String candidate = json.getString("candidate");
            final String sdpMid = json.getString("sdpMid");
            final int sdpMLineIndex = json.getInt("sdpMLineIndex");
            // Relay ICE candidates from web to remote
            // "pending" means the web hasn't received its session ID yet — treat as pending
            final boolean isPending = "pending".equals(callSessionId);
            if (activeCallRelay != null && (activeCallRelay.getSessionId().equals(callSessionId) || isPending)) {
                activeCallRelay.handleWebIceCandidate(candidate, sdpMid, sdpMLineIndex);
            } else if (pendingCompanionSessionId != null && (pendingCompanionSessionId.equals(callSessionId) || isPending)) {
                pendingCompanionIceCandidates.add(json);
            } else {
                Log.w(TAG, "COMPANION_CALL: DROPPING ICE candidate! relay=" + (activeCallRelay != null ? activeCallRelay.getSessionId() : "null") + " pending=" + pendingCompanionSessionId + " web=" + callSessionId);
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle call ICE candidate", e);
        }
    }

    private void handleCallSdpOffer(final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            final String sdp = json.getString("sdp");
            if (activeCallRelay != null && activeCallRelay.getSessionId().equals(callSessionId)) {
                activeCallRelay.handleWebSdpOffer(sdp);
            }
            Log.d(TAG, "Call SDP offer relayed: " + callSessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle call SDP offer", e);
        }
    }

    private void handleCallContentAdd(final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            final String sdp = json.getString("sdp");
            if (activeCallRelay != null && activeCallRelay.getSessionId().equals(callSessionId)) {
                activeCallRelay.handleWebContentAdd(sdp);
            }
            Log.d(TAG, "Call content-add relayed: " + callSessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle call content-add", e);
        }
    }

    private void handleCallContentResponse(final JSONObject json) {
        try {
            final String callSessionId = json.getString("sessionId");
            final boolean accept = json.getBoolean("accept");
            final String sdp = json.optString("sdp", null);
            if (activeCallRelay != null && activeCallRelay.getSessionId().equals(callSessionId)) {
                activeCallRelay.handleWebContentResponse(accept, sdp);
            }
            Log.d(TAG, "Call content-response relayed: " + callSessionId + " accept=" + accept);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle call content-response", e);
        }
    }

    private void handleCallIceServers(final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            Log.d(TAG, "handleCallIceServers: discovering TURN/STUN servers");
            final Account iceAccount = callAccount != null ? callAccount : getAccount();
            final var future = iceAccount.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.ExternalServiceDiscoveryManager.class)
                    .getIceServers();
            com.google.common.util.concurrent.Futures.addCallback(future,
                    new com.google.common.util.concurrent.FutureCallback<java.util.Collection<org.webrtc.PeerConnection.IceServer>>() {
                        @Override
                        public void onSuccess(java.util.Collection<org.webrtc.PeerConnection.IceServer> iceServers) {
                            try {
                                final JSONObject response = new JSONObject();
                                response.put("type", "callIceServers");
                                final org.json.JSONArray servers = new org.json.JSONArray();
                                for (final var server : iceServers) {
                                    final JSONObject s = new JSONObject();
                                    final org.json.JSONArray urls = new org.json.JSONArray();
                                    for (final String url : server.urls) urls.put(url);
                                    s.put("urls", urls);
                                    if (server.username != null && !server.username.isEmpty())
                                        s.put("username", server.username);
                                    if (server.password != null && !server.password.isEmpty())
                                        s.put("credential", server.password);
                                    servers.put(s);
                                }
                                response.put("iceServers", servers);
                                if (json.has("reqId")) response.put("reqId", json.getString("reqId"));
                                Log.d(TAG, "Returning " + servers.length() + " ICE servers");
                                pushCallSignaling(response);
                            } catch (final Exception e) {
                                Log.e(TAG, "Failed to serialize ICE servers", e);
                            }
                        }
                        @Override
                        public void onFailure(Throwable t) {
                            Log.w(TAG, "Failed to discover ICE servers, returning STUN only", t);
                            try {
                                final JSONObject response = new JSONObject();
                                response.put("type", "callIceServers");
                                response.put("iceServers", new org.json.JSONArray());
                                if (json.has("reqId")) response.put("reqId", json.getString("reqId"));
                                pushCallSignaling(response);
                            } catch (final Exception e) {
                                Log.e(TAG, "Failed to return empty ICE servers", e);
                            }
                        }
                    }, com.google.common.util.concurrent.MoreExecutors.directExecutor());
        } catch (final Exception e) {
            Log.e(TAG, "Failed to get ICE servers", e);
        }
    }

    /**
     * Push call signaling data to all connected web companions.
     */
    public void pushCallSignaling(final JSONObject data) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) return;
        // Live-only: call signaling is ephemeral real-time state. Recording it in
        // the seq-ring meant every reconnect within the ring's 30-min window
        // replayed stale call frames — a dead callAccepted re-applied to an
        // already-stable RTCPeerConnection ("Cannot set remote answer in state
        // stable") and phantom callIncoming/Terminated UIs. Missed-call state is
        // reconstructed from the durable RTP-session message, not this frame.
        ws.broadcastLiveOnly(data, getDatabase());
    }

    private boolean shouldHideFromCompanion(final Message message) {
        if (message == null || !(message.getConversation() instanceof Conversation conv)) {
            return false;
        }
        return Message.isHiddenByHistoryFloor(
                message,
                service.getEffectiveHistoryFloor(conv.getAccount()),
                service.isHideHistoryEnabled());
    }

    // --- Relay incoming XMPP messages to connected browsers ---

    public void relayIncomingMessage(final Message message) {
        if (message == null || getWebSocketServer() == null) {
            return;
        }
        if (shouldHideFromCompanion(message)) {
            return;
        }
        final String uuid = message.getUuid();
        // If this message originated from a companion, exclude that companion
        // from the broadcast (it already optimistically rendered the message),
        // but DO relay to any OTHER paired companions.
        final String excludeSessionId = companionSentMessages.remove(uuid);
        // Don't relay the same message twice (carbon copies / MAM)
        if (!recentlyRelayed.add(uuid)) {
            return;
        }
        try {
            // When NO companion is actually connected, this message is only being
            // recorded into the seq ring for a future reconnect to replay — skip
            // the heavy per-message media decodes (audio waveform / image bounds
            // decode) via lite mode. Stored FileParams dimensions are still
            // included, and the reconnecting browser fetches media on demand, so
            // the only cost is that a few decode-fallback dims are absent on
            // messages that arrived while the tab was closed (a common state for
            // keep-forever sessions). Saves CPU/battery on the XMPP reader thread.
            final boolean anyConnected = getWebSocketServer() != null
                    && getWebSocketServer().hasConnectedSessions();
            final JSONObject json = messageToJson(message, !anyConnected);
            json.put("type", "message");
            json.put("conversation", message.getConversation().getUuid());
            // Include whether this message would trigger a notification on Android
            json.put("notify", shouldNotifyCompanion(message));
            // Include conversation metadata so web doesn't need to re-fetch list.
            // (convMuted dropped — it had zero web readers.)
            if (message.getConversation() instanceof Conversation conv) {
                json.put("convUnread", conv.unreadCount());
                json.put("convName", conv.getName());
            }
            if (excludeSessionId != null) {
                getWebSocketServer().broadcastToOtherSessions(json, getDatabase(), excludeSessionId);
            } else {
                getWebSocketServer().broadcastToAllSessions(json, getDatabase());
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay incoming message: " + message.getUuid()
                    + " enc=" + message.getEncryption() + " type=" + message.getType(), e);
        }
    }

    private boolean shouldNotifyCompanion(final Message message) {
        if (message.getStatus() != Message.STATUS_RECEIVED) return false;
        final var conversation = (eu.siacs.conversations.entities.Conversation) message.getConversation();
        if (conversation.isMuted()) return false;
        if (message.getType() == Message.TYPE_RTP_SESSION) {
            // Call logs now flow through the realtime add-push (relayIncomingMessage)
            // like any message. Only a MISSED incoming call should notify (parity with
            // Android's pushMissedCallNow); an ANSWERED/ended call must NOT raise a
            // phantom "incoming call" on the web after the call is already over.
            return !eu.siacs.conversations.entities.RtpSessionStatus.of(message.getBody()).successful;
        }
        if (conversation.alwaysNotify()) return true;
        // MUC with mention-only: check if nick is mentioned or it's a private message
        final String nick = conversation.getMucOptions().getActualNick();
        if (nick != null && message.getBody() != null) {
            final var highlight = eu.siacs.conversations.services.NotificationService
                    .generateNickHighlightPattern(nick);
            if (highlight.matcher(message.getBody()).find()) return true;
        }
        return message.isPrivateMessage();
    }

    // ===== STORIES =====

    private void handleSyncStories(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        // Check if story cache has data
        boolean cacheEmpty = true;
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled()) continue;
            final var conn = account.getXmppConnection();
            if (conn == null) continue;
            final var sm = conn.getManager(eu.siacs.conversations.xmpp.manager.StoryManager.class);
            if (!sm.getContactStories().isEmpty()) { cacheEmpty = false; break; }
            final var own = sm.getStoriesFor(account.getJid().asBareJid());
            if (own != null && own.hasActiveStories()) { cacheEmpty = false; break; }
        }
        if (!cacheEmpty) {
            buildAndSendStories(socket, sessionId, json);
            return;
        }
        // Cache empty — fetch from XMPP and respond when done
        final java.util.List<com.google.common.util.concurrent.ListenableFuture<Void>> futures =
                new java.util.ArrayList<>();
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled() || !account.isOnlineAndConnected()) continue;
            final var conn = account.getXmppConnection();
            if (conn == null) continue;
            final var sm = conn.getManager(eu.siacs.conversations.xmpp.manager.StoryManager.class);
            // Negative-result cache: an empty cache right after a full sweep
            // means "genuinely no stories", not "never fetched". Without this
            // gate a zero-story user pays a full unpaced roster sweep (plus up
            // to 15s of stories-tab latency) on EVERY loadStories trigger —
            // reconnects, account flaps, retries. Results of a still-running
            // sweep trickle in as storyUpdate pushes, so answering from the
            // (empty) cache stays live either way.
            if (System.currentTimeMillis() - sm.getLastFullSweepAt() < STORY_SWEEP_FRESH_MS) {
                continue;
            }
            futures.add(sm.fetchAllContactStoriesAsync());
        }
        if (futures.isEmpty()) {
            buildAndSendStories(socket, sessionId, json);
            return;
        }
        // The build/send work outlives onCompanionMessage's dispatcher wake
        // lock — wrap the eventual callback so it survives Doze CPU throttling.
        final java.util.concurrent.atomic.AtomicBoolean sent = new java.util.concurrent.atomic.AtomicBoolean(false);
        service.internalPingExecutor.schedule(() -> {
            if (sent.compareAndSet(false, true)) {
                Log.d(TAG, "syncStories: timeout, sending cached stories");
                runWithWakeLock("storiesTimeout", () ->
                        buildAndSendStories(socket, sessionId, json));
            }
        }, 15, java.util.concurrent.TimeUnit.SECONDS);
        com.google.common.util.concurrent.Futures.addCallback(
                com.google.common.util.concurrent.Futures.whenAllComplete(futures)
                        .call(() -> null, com.google.common.util.concurrent.MoreExecutors.directExecutor()),
                new com.google.common.util.concurrent.FutureCallback<>() {
                    @Override public void onSuccess(final Object result) {
                        if (sent.compareAndSet(false, true)) {
                            runWithWakeLock("stories", () ->
                                    buildAndSendStories(socket, sessionId, json));
                        }
                    }
                    @Override public void onFailure(final Throwable t) {
                        Log.w(TAG, "Story fetch failed", t);
                        if (sent.compareAndSet(false, true)) {
                            runWithWakeLock("storiesFailure", () ->
                                    buildAndSendStories(socket, sessionId, json));
                        }
                    }
                },
                com.google.common.util.concurrent.MoreExecutors.directExecutor());
    }

    private void buildAndSendStories(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final JSONObject response = new JSONObject();
            response.put("type", "stories");
            if (json.has("reqId")) response.put("reqId", json.getString("reqId"));
            // Fingerprint etag: the full payload is 30-80KB and gets refetched
            // on every reconnect / storyUpdate ping; when the client's copy is
            // current, answer with one tiny frame instead. Fingerprint covers
            // itemId/timestamp/viewed/hidden per item (same signature the
            // storyUpdate broadcast gate uses); avatar changes ride the
            // avatarHash channel and don't need a stories re-ship.
            final String storiesFingerprint = computeStoryFingerprint();
            if (storiesFingerprint != null) {
                response.put("fingerprint", storiesFingerprint);
                if (storiesFingerprint.equals(json.optString("knownFingerprint", null))) {
                    response.put("unchanged", true);
                    final var autoAccept = getAppSettings().getAutoAcceptFileSize();
                    response.put("autoAcceptFileSize",
                            autoAccept.isPresent() ? autoAccept.get() : 0);
                    final var s = getWebSocketServer().getCachedSession(sessionId);
                    if (s != null && s.isActive()) {
                        getWebSocketServer().sendEncrypted(socket, response, s.getSessionKey());
                    }
                    return;
                }
            }
            final JSONArray storiesArr = new JSONArray();
            // Collect all own account JIDs to skip from contact stories
            final java.util.Set<eu.siacs.conversations.xmpp.Jid> ownJids = new java.util.HashSet<>();
            for (final var a : service.getAccounts()) {
                if (a.isEnabled()) ownJids.add(a.getJid().asBareJid());
            }

            for (final var account : service.getAccounts()) {
                if (!account.isEnabled()) continue;
                final var xmppConnection = account.getXmppConnection();
                if (xmppConnection == null) continue;
                final eu.siacs.conversations.xmpp.manager.StoryManager storyManager =
                        xmppConnection.getManager(eu.siacs.conversations.xmpp.manager.StoryManager.class);

                // Include own stories — one entry per account
                final eu.siacs.conversations.xmpp.Jid ownJid = account.getJid().asBareJid();
                final var ownStories = storyManager.getStoriesFor(ownJid);
                if (ownStories != null && ownStories.hasActiveStories()) {
                    if (!response.has("myStories")) {
                        response.put("myStories", new JSONArray());
                    }
                    final JSONObject myStory = new JSONObject();
                    myStory.put("isOwnStory", true);
                    myStory.put("contactJid", ownJid.toString());
                    myStory.put("contactName", account.getDisplayName());
                    try {
                        final var ownBmp = service.getAvatarService().get(account, AVATAR_SIZE, false);
                        if (ownBmp != null) {
                            // Hash pointer, not inline base64 — see handleContacts.
                            final String ownHash = hashAndCacheAvatar(ownBmp);
                            if (ownHash != null) {
                                myStory.put("avatarHash", ownHash);
                            } else {
                                myStory.put("avatar", bitmapToBase64(ownBmp));
                            }
                        }
                    } catch (final Exception ignored) {}
                    final JSONArray ownItemsArr = new JSONArray();
                    for (final eu.siacs.conversations.entities.StoryItem item : ownStories.getActiveStories()) {
                        ownItemsArr.put(storyItemToJson(item, true));
                    }
                    myStory.put("items", ownItemsArr);
                    myStory.put("storyCount", ownItemsArr.length());
                    response.getJSONArray("myStories").put(myStory);
                }

                for (final eu.siacs.conversations.entities.ContactStories cs : storyManager.getContactStories()) {
                    final eu.siacs.conversations.xmpp.Jid jid = cs.getContact();
                    // Skip all own account JIDs (already in myStories)
                    if (ownJids.contains(jid.asBareJid())) continue;
                    final JSONObject contactObj = new JSONObject();
                    contactObj.put("contactJid", jid.asBareJid().toString());
                    final var contact = account.getRoster().getContact(jid);
                    contactObj.put("contactName", contact != null
                            ? contact.getDisplayName() : jid.asBareJid().toString());
                    // Hash pointer, not inline base64 — see handleContacts.
                    String csHash = null;
                    if (contact != null) {
                        try {
                            csHash = hashAndCacheAvatar(
                                    service.getAvatarService().get(contact, AVATAR_SIZE, false));
                        } catch (final Exception ignored) {}
                    }
                    if (csHash != null) {
                        contactObj.put("avatarHash", csHash);
                    } else {
                        final String avatarData = getAvatarBase64(contact);
                        if (avatarData != null) contactObj.put("avatar", avatarData);
                    }
                    contactObj.put("hasUnviewed", cs.hasUnviewed());
                    contactObj.put("hasUnviewedViewOnce", cs.hasUnviewedViewOnce());
                    contactObj.put("hidden", storyManager.isContactHidden(jid.asBareJid()));
                    if (contact != null) {
                        contactObj.put("online", contact.getPresences().size() > 0);
                        final var shown = contact.getShownStatus();
                        contactObj.put("presence", shown != null ? shown.name() : "OFFLINE");
                    }
                    final JSONArray itemsArr = new JSONArray();
                    for (final eu.siacs.conversations.entities.StoryItem item : cs.getActiveStories()) {
                        itemsArr.put(storyItemToJson(item, false));
                    }
                    contactObj.put("items", itemsArr);
                    storiesArr.put(contactObj);
                }
            }
            response.put("stories", storiesArr);
            final JSONArray myStoriesArr = response.optJSONArray("myStories");
            Log.d(TAG, "syncStories: " + storiesArr.length() + " contact stories, myStories="
                    + (myStoriesArr != null ? myStoriesArr.length() : 0));
            // Include auto-download setting so web can respect it
            final var appSettings = getAppSettings();
            final var autoAcceptOpt = appSettings.getAutoAcceptFileSize();
            response.put("autoAcceptFileSize", autoAcceptOpt.isPresent() ? autoAcceptOpt.get() : 0);
            final var session = getWebSocketServer().getCachedSession(sessionId);
            if (session != null && session.isActive()) {
                getWebSocketServer().sendEncrypted(socket, response, session.getSessionKey());
            }
        } catch (final Exception e) {
            Log.w(TAG, "Failed to sync stories", e);
            // Send empty response so web doesn't timeout
            try {
                final JSONObject errResponse = new JSONObject();
                errResponse.put("type", "stories");
                if (json.has("reqId")) errResponse.put("reqId", json.getString("reqId"));
                errResponse.put("stories", new JSONArray());
                final var session = getWebSocketServer().getCachedSession(sessionId);
                if (session != null && session.isActive()) {
                    getWebSocketServer().sendEncrypted(socket, errResponse, session.getSessionKey());
                }
            } catch (final Exception ignored) {}
        }
    }

    private void handleMarkStoryViewed(final JSONObject json) {
        try {
            final String itemId = json.getString("itemId");
            // Use markViewed (not markViewedQuietly) so the phone broadcasts
            // a storyUpdate push to ALL paired companions — including the
            // browser that just initiated the view. Without that broadcast
            // the originating browser's optimistic UI is incomplete (it
            // only clears the sidebar story-ring when ALL items in the
            // contact's story are viewed, so single-item views never
            // refresh the ring or the chat-header avatar), and the
            // phone's own story-list refresh path that piggybacks on the
            // broadcast never fires either — leaving the viewed state
            // stuck across the whole flow. The "Quietly" variant existed
            // to avoid an echo loop, but the web-side storyUpdate handler
            // just re-fetches state (loadStories + loadConversations), it
            // doesn't echo a markStoryViewed back, so there's no loop.
            for (final var account : service.getAccounts()) {
                if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                final var sm = account.getXmppConnection().getManager(
                        eu.siacs.conversations.xmpp.manager.StoryManager.class);
                if (sm.hasStoryItem(itemId)) {
                    sm.markViewed(itemId);
                    return;
                }
            }
            getAccount().getXmppConnection().getManager(
                    eu.siacs.conversations.xmpp.manager.StoryManager.class).markViewed(itemId);
        } catch (final Exception e) {
            Log.w(TAG, "Failed to mark story viewed", e);
        }
    }

    /**
     * Web companion has finished showing a received view-once photo/video (it
     * fetched + displayed the bytes itself first). Spend it on the phone:
     * record the per-JID consumption, wipe the local file, tombstone the
     * bubble, then relay the spent state back to every paired companion.
     */
    private void handleMarkMediaViewed(final JSONObject json) {
        final String uuid = json.optString("messageUuid", json.optString("uuid", null));
        final String convUuid = json.optString("conversation", null);
        if (uuid == null) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                runWithWakeLock("markMediaViewed", () -> {
            try {
                final Message message = findMessageByUuid(uuid, convUuid);
                if (message == null) {
                    Log.w(TAG, "markMediaViewed: message not found " + uuid);
                    return;
                }
                if (!message.isViewOnce()
                        || message.getStatus() != Message.STATUS_RECEIVED
                        || message.isDeleted()) {
                    return;
                }
                service.consumeViewOnceMedia(message);
                relayMessageUpdate(message);
            } catch (final Exception e) {
                Log.w(TAG, "Failed to mark media viewed", e);
            }
        }));
    }

    private void handleDeleteStory(final JSONObject json) {
        try {
            final String itemId = json.getString("itemId");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    // Own stories must be retracted from the account that published them
                    for (final var account : service.getAccounts()) {
                        if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                        final var sm = account.getXmppConnection().getManager(
                                eu.siacs.conversations.xmpp.manager.StoryManager.class);
                        final var ownStories = sm.getStoriesFor(account.getJid().asBareJid());
                        if (ownStories != null) {
                            for (final var item : ownStories.getStories()) {
                                if (itemId.equals(item.getItemId())) {
                                    sm.retractStory(itemId);
                                    new android.os.Handler(android.os.Looper.getMainLooper())
                                            .postDelayed(() -> service.relayStoryUpdateToCompanion(), 2000);
                                    return;
                                }
                            }
                        }
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to delete story", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to delete story", e);
        }
    }

    private void handleSetStoryHidden(final JSONObject json, final boolean hidden) {
        try {
            final eu.siacs.conversations.xmpp.Jid jid =
                    eu.siacs.conversations.xmpp.Jid.of(json.getString("contactJid"));
            // Hidden state is global across StoryManager instances; any enabled
            // account's manager applies it and broadcasts a storyUpdate back to
            // all companions (same round-trip as handleMarkStoryViewed).
            for (final var account : service.getAccounts()) {
                if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                final var sm = account.getXmppConnection().getManager(
                        eu.siacs.conversations.xmpp.manager.StoryManager.class);
                if (hidden) {
                    sm.hideContact(jid);
                } else {
                    sm.unhideContact(jid);
                }
                return;
            }
        } catch (final Exception e) {
            Log.w(TAG, "Failed to set story hidden state", e);
        }
    }

    private void handleReplyToStory(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String contactJid = json.getString("contactJid");
            final String body = json.getString("body");
            final String reqIdOuter = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("replyToStory", () -> {
                try {
                    final eu.siacs.conversations.xmpp.Jid jid =
                            eu.siacs.conversations.xmpp.Jid.of(contactJid);
                    // Find the account that has this contact's stories
                    eu.siacs.conversations.entities.Account targetAccount = null;
                    for (final var account : service.getAccounts()) {
                        if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                        final var sm = account.getXmppConnection().getManager(
                                eu.siacs.conversations.xmpp.manager.StoryManager.class);
                        if (sm.getStoriesFor(jid.asBareJid()) != null) {
                            targetAccount = account;
                            break;
                        }
                    }
                    if (targetAccount == null) {
                        // Fallback: use first enabled account
                        for (final var account : service.getAccounts()) {
                            if (account.isEnabled()) { targetAccount = account; break; }
                        }
                    }
                    if (targetAccount == null) return;
                    final Conversation conversation = service.findOrCreateConversation(
                            targetAccount, jid.asBareJid(), false, true);
                    if (conversation != null) {
                        // Trust-keys gate (mirrors handleSendMessage); the web
                        // story-reply path shows the dialog and re-sends.
                        if (conversation.getNextEncryption() == Message.ENCRYPTION_AXOLOTL) {
                            ensureOmemoSessionsForCompanion(conversation);
                            if (shouldGateTrustKeys(socket, sessionId, reqIdOuter, conversation)) {
                                return;
                            }
                        }
                        final Message message = new Message(conversation, body,
                                conversation.getNextEncryption());
                        companionSentMessages.put(message.getUuid(), sessionId);
                        service.sendMessage(message);
                        // Send ack
                        final var session = getWebSocketServer().getCachedSession(sessionId);
                        if (session != null && socket.isOpen()) {
                            final JSONObject ack = new JSONObject();
                            ack.put("ok", true);
                            ack.put("messageUuid", message.getUuid());
                            final var wsServer = getWebSocketServer();
                            if (wsServer != null) {
                                wsServer.sendEncrypted(socket, ack, session.getSessionKey());
                            }
                        }
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to reply to story", e);
                    final var sess = getWebSocketServer().getCachedSession(sessionId);
                    if (sess != null) sendErrorResponse(socket, sess.getSessionKey(),
                            reqIdOuter, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to reply to story", e);
        }
    }

    private JSONObject storyItemToJson(final eu.siacs.conversations.entities.StoryItem item,
                                       final boolean isOwn) throws JSONException {
        final JSONObject obj = new JSONObject();
        obj.put("itemId", item.getItemId());
        obj.put("timestamp", item.getTimestamp());
        obj.put("type", item.getType());
        if (item.getBody() != null) obj.put("body", item.getBody());
        if (item.getUrl() != null) obj.put("url", item.getUrl());
        if (item.getBgColor() != null) obj.put("bgColor", item.getBgColor());
        obj.put("viewed", isOwn || item.isViewed());
        obj.put("encrypted", item.isEncrypted());
        if (item.isViewOnce()) obj.put("viewOnce", true);
        if (item.getAudienceMode() != null) obj.put("audienceMode", item.getAudienceMode());
        return obj;
    }

    // Fingerprint of the last story state we broadcast. Compared against the
    // current state on each relayStoryUpdate() call; broadcast is skipped if
    // unchanged. Many call sites are idempotent (pubsub re-delivery, queue
    // ticks, already-viewed re-applies); on an idle web client each used to
    // fire a 30-80KB fetchStories roundtrip for identical data.
    private static volatile String lastStoryFingerprint = null;
    // Per-session fingerprint for the settings envelope re-shipped on every
    // handleSync. Stored per-session because each session has its own
    // session key and gets its own copy; cleared on session end.
    private static final java.util.concurrent.ConcurrentHashMap<String, String>
            lastSettingsBySession = new java.util.concurrent.ConcurrentHashMap<>();
    // Global gate for broadcast-style envelopes. The push reaches every
    // session at once, and the envelope contents are session-independent,
    // so a single shared fingerprint is sufficient.
    private static volatile String lastBroadcastSettingsFingerprint = null;

    /** Drop cached fingerprints for a session that's ending. Lets the next
     *  paired client reset its view of settings without having to reuse a
     *  stale sessionId. */
    public static void forgetGatesForSession(final String sessionId) {
        if (sessionId == null) return;
        lastSettingsBySession.remove(sessionId);
    }

    /** Stable signature of the URL-preview settings envelope — the inner
     *  `values` object holds three booleans, so concatenating them gives a
     *  unique 3-char fingerprint with no need for hashing. */
    private static String fingerprintSettings(final JSONObject envelope) {
        try {
            final JSONObject v = envelope.optJSONObject("values");
            if (v == null) return envelope.toString();
            final StringBuilder sb = new StringBuilder();
            final java.util.Iterator<String> it = v.keys();
            final java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>();
            while (it.hasNext()) {
                final String k = it.next();
                sorted.put(k, String.valueOf(v.opt(k)));
            }
            for (final var e : sorted.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
            }
            return sb.toString();
        } catch (final Exception e) {
            return envelope.toString();
        }
    }

    /** History cleared on the phone — a durable mutation, so it is RECORDED
     *  in the seq-ring (mirrors relayMessageRemoved): an offline companion
     *  replays it on reconnect instead of keeping the cleared messages
     *  rendered and cached indefinitely. */
    public void relayHistoryCleared(final Conversation conversation) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "historyCleared");
            json.put("conversation", conversation.getUuid());
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException ignored) {}
    }

    /** Phone-side (or sibling-device) read: tell the web instantly so its
     *  badge and notifications clear, instead of ~5-8s later via the
     *  debounced conversations delta. Live-only — unread is re-snapshotted
     *  by every reconnect's conversation payload, so a replay adds nothing
     *  (and a replayed stale ping would wrongly clear a NEW unread). */
    public void relayConversationRead(final Conversation conversation) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "convRead");
            json.put("conversation", conversation.getUuid());
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException ignored) {}
    }

    public void relayStoryUpdate() {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        final String fingerprint = computeStoryFingerprint();
        if (fingerprint != null && fingerprint.equals(lastStoryFingerprint)) {
            return;
        }
        lastStoryFingerprint = fingerprint;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "storyUpdate");
            // Carry the fingerprint so a client whose copy already matches
            // (e.g. it fetched between the change and this ping) can skip
            // the 30-80KB refetch entirely.
            if (fingerprint != null) json.put("fingerprint", fingerprint);
            // Live-only: every reconnect handshake calls loadStories anyway
            // (now a 304 on match), so a ring-recorded ping replayed after a
            // gap adds nothing — it only burned seq-ring slots and counted
            // toward the REPLAY_MAX gap check.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay story update", e);
        }
    }

    /**
     * Cheap signature of the story state across all enabled accounts —
     * (itemId, timestamp, viewed, contactHidden) per item. Captures
     * add/remove, view-marker and hide/unhide changes; ignores avatar bytes
     * (those flow via the avatarHash channel) and contact metadata (covered
     * by conversationUpdate). Returns null on any failure so we fall through
     * and broadcast.
     */
    private String computeStoryFingerprint() {
        try {
            final StringBuilder sb = new StringBuilder();
            for (final var account : service.getAccounts()) {
                if (!account.isEnabled()
                        || account.getXmppConnection() == null) continue;
                final var sm = account.getXmppConnection().getManager(
                        eu.siacs.conversations.xmpp.manager.StoryManager.class);
                if (sm == null) continue;
                for (final var cs : sm.getContactStories()) {
                    final boolean hidden = sm.isContactHidden(cs.getContact());
                    for (final var item : cs.getActiveStories()) {
                        sb.append(item.getItemId()).append(':')
                          .append(item.getTimestamp()).append(':')
                          .append(item.isViewed()).append(':')
                          .append(hidden).append(';');
                    }
                }
                final var own = sm.getStoriesFor(
                        account.getJid().asBareJid());
                if (own != null) {
                    for (final var item : own.getActiveStories()) {
                        sb.append("own:").append(item.getItemId()).append(':')
                          .append(item.getTimestamp()).append(';');
                    }
                }
            }
            return sb.toString();
        } catch (final Exception e) {
            return null;
        }
    }

    // Source-pixel dimensions of avatars shipped to the web companion. The
    // largest visible avatar is the contact-details bubble at 140 CSS px,
    // which becomes ~280 device pixels on a 2x DPI screen — 256 covers
    // that without obvious upscale, and the chat-list / toolbar / story
    // rings use the same source rendered through CSS background-size:cover.
    // Quality 85 keeps JPEG chroma artefacts off without bloating the
    // WebSocket payload (~12-20 KB per avatar at this size).
    private static final int AVATAR_SIZE = 256;
    private static final int AVATAR_QUALITY = 85;

    /**
     * Single web-side avatar serializer. Every JSON {@code avatar} field
     * the web companion ships (chat-list rows, chat-header avatars,
     * presence updates, contact details, MUC member previews) must go
     * through this method (or its {@code Conversation} overload below)
     * so the Android UI and the web see the exact same bitmap. The
     * underlying source of truth is {@link AvatarService}; never roll
     * a separate avatar lookup here.
     */
    private String getAvatarBase64(final eu.siacs.conversations.entities.Contact contact) {
        if (contact == null) return null;
        try {
            final var bitmap = service.getAvatarService().get(contact, AVATAR_SIZE, false);
            if (bitmap == null) return null;
            return bitmapToBase64(bitmap);
        } catch (final Exception e) {
            return null;
        }
    }

    // Memoizes the base64 encoding of avatar bitmaps. AvatarService hands back
    // the SAME cached Bitmap instance for an unchanged avatar, so a delta sync
    // re-running buildConversationListJson over 40+ conversations was re-doing
    // the PNG/JPEG compress + base64 (and the hasTransparentPixels pixel scan)
    // for every avatar from scratch each time — the bulk of the companion-delta
    // CPU cost. Keyed by Bitmap identity (WeakHashMap → identity equality, no
    // override on Bitmap), so an entry evaporates once AvatarService drops the
    // bitmap; same bytes for the same bitmap, recomputed only when it changes.
    private static final java.util.Map<android.graphics.Bitmap, String> avatarB64Cache =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<android.graphics.Bitmap, String>());

    private String bitmapToBase64(final android.graphics.Bitmap bitmap) {
        if (bitmap == null) return null;
        final String memo = avatarB64Cache.get(bitmap);
        if (memo != null) return memo;
        final var baos = new java.io.ByteArrayOutputStream();
        if (hasTransparentPixels(bitmap)) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos);
        } else {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, AVATAR_QUALITY, baos);
        }
        final String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        avatarB64Cache.put(bitmap, b64);
        return b64;
    }

    /** Content-addressed avatar cache: SHA-1(bytes) → {mime, bytes}. Shared across sessions. */
    // Size-capped so thousands of ~8-15KB avatar blobs can't accumulate for the
    // whole process lifetime (they used to survive unpair/sign-out). Content-
    // addressed, so eviction just costs a re-encode on the next fetch.
    private static final android.util.LruCache<String, byte[]> avatarBytesByHash =
            new android.util.LruCache<String, byte[]>(6 * 1024 * 1024) {
                @Override protected int sizeOf(final String key, final byte[] value) {
                    return value != null ? value.length : 0;
                }
            };
    private static final android.util.LruCache<String, String> avatarMimeByHash =
            new android.util.LruCache<>(512);
    /** Skips the expensive JPEG/PNG encode for bitmap objects we've already hashed. */
    private static final java.util.WeakHashMap<android.graphics.Bitmap, String> bitmapHashCache =
            new java.util.WeakHashMap<>();

    /** Looks up cached avatar bytes for an HTTP /avatar/{hash} request. */
    public static byte[] getAvatarBytesByHash(final String hash) { return avatarBytesByHash.get(hash); }
    public static String getAvatarMimeByHash(final String hash) { return avatarMimeByHash.get(hash); }

    /** Encodes a bitmap to JPEG/PNG, hashes the bytes, stores in cache, returns the hash. */
    private String hashAndCacheAvatar(final android.graphics.Bitmap bitmap) {
        if (bitmap == null) return null;
        // Fast-path: if we've hashed this exact bitmap before, skip re-encode.
        // AvatarService returns cached bitmaps with stable identity across calls,
        // so for a 200-member MUC this drops per-call cost by ~95% on reopens.
        synchronized (bitmapHashCache) {
            final String cached = bitmapHashCache.get(bitmap);
            if (cached != null) return cached;
        }
        final var baos = new java.io.ByteArrayOutputStream();
        final String mime;
        if (hasTransparentPixels(bitmap)) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos);
            mime = "image/png";
        } else {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, AVATAR_QUALITY, baos);
            mime = "image/jpeg";
        }
        final byte[] bytes = baos.toByteArray();
        try {
            final var md = java.security.MessageDigest.getInstance("SHA-1");
            final byte[] digest = md.digest(bytes);
            final StringBuilder sb = new StringBuilder(40);
            for (final byte b : digest) sb.append(String.format("%02x", b));
            final String hash = sb.toString();
            // LruCache has no putIfAbsent; guard to avoid churning recency/nulls.
            if (bytes != null && avatarBytesByHash.get(hash) == null) avatarBytesByHash.put(hash, bytes);
            if (mime != null && avatarMimeByHash.get(hash) == null) avatarMimeByHash.put(hash, mime);
            synchronized (bitmapHashCache) {
                bitmapHashCache.put(bitmap, hash);
            }
            return hash;
        } catch (final java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static boolean hasTransparentPixels(final android.graphics.Bitmap bitmap) {
        if (!bitmap.hasAlpha()) return false;
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        // Sample corners and center for transparency
        final int[][] points = {{0, 0}, {w - 1, 0}, {0, h - 1}, {w - 1, h - 1}, {w / 2, h / 2}};
        for (final int[] p : points) {
            if (android.graphics.Color.alpha(bitmap.getPixel(p[0], p[1])) < 255) return true;
        }
        return false;
    }

    /**
     * Tells every connected web session to drop its cached messages and re-fetch.
     * The per-conversation message stream is filtered server-side, so the web's
     * local cache goes stale when the floor changes.
     */
    public void broadcastHistoryFloorChanged() {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "historyFloorChanged");
            // Live-only: derivable nudge; the reconnect resync (delta + per-conv
            // historyFloor) re-establishes the effective floor, so replaying a
            // stale nudge is pure overhead.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to broadcast history floor change", e);
        }
    }

    /**
     * Pushes the current URL-preview privacy settings to every connected web
     * session. Called on pair completion and whenever the user toggles the
     * relevant SharedPreference on Android, so the web's compose-time gates
     * stay in sync without polling.
     */
    public void broadcastUrlPreviewSettings() {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        final JSONObject envelope = buildUrlPreviewSettingsEnvelope();
        if (envelope == null) return;
        final String fp = fingerprintSettings(envelope);
        if (fp.equals(lastBroadcastSettingsFingerprint)) return;
        lastBroadcastSettingsFingerprint = fp;
        // Per-session caches are now stale too — clear so the next
        // handleSync sees the new value as a change and re-pushes.
        lastSettingsBySession.clear();
        ws.broadcastToAllSessions(envelope, getDatabase());
    }

    private JSONObject buildUrlPreviewSettingsEnvelope() {
        try {
            final var s = getAppSettings();
            final JSONObject values = new JSONObject();
            values.put("send_url_previews", s.isSendUrlPreviews());
            values.put(
                    "send_url_previews_in_encrypted_chats",
                    s.isSendUrlPreviewsInEncryptedChats());
            // Mirror the Android "hide deleted messages" pref so the
            // web companion can respect the same global preference
            // without exposing its own toggle.
            values.put(
                    eu.siacs.conversations.AppSettings.HIDE_DELETED_MESSAGES,
                    android.preference.PreferenceManager
                            .getDefaultSharedPreferences(service)
                            .getBoolean(
                                    eu.siacs.conversations.AppSettings
                                            .HIDE_DELETED_MESSAGES,
                                    false));
            // Mirror the "hide stories tab counter" pref so the web
            // companion's _updateStoriesTabBadge can suppress its own
            // sidebar badge in lockstep with Android.
            values.put(
                    "hide_stories_badge",
                    android.preference.PreferenceManager
                            .getDefaultSharedPreferences(service)
                            .getBoolean("hide_stories_badge", false));
            // Mirror the Feature Guard master switch so the web's view-once /
            // disappearing-messages arming queries (and the guard-off warning)
            // behave in lockstep with Android.
            values.put("feature_guard", getAppSettings().isFeatureGuardEnabled());
            // Effective picture policy so the web can PRE-scale images before
            // the metered upload — the phone downscales on arrival anyway, so
            // shipping a 6MB camera original that becomes a few hundred KB
            // wastes ~90% of the transfer. "original" disables pre-scaling.
            final String pictureCompression = s.getPictureCompression();
            values.put("picture_compression", pictureCompression);
            final boolean hd = "hd".equals(pictureCompression);
            values.put("picture_max_edge", hd
                    ? eu.siacs.conversations.Config.IMAGE_HD_SIZE
                    : eu.siacs.conversations.Config.IMAGE_STANDARD_SIZE);
            values.put("picture_quality", hd
                    ? eu.siacs.conversations.Config.IMAGE_HD_QUALITY
                    : eu.siacs.conversations.Config.IMAGE_STANDARD_QUALITY);
            final JSONObject envelope = new JSONObject();
            envelope.put("action", "settings");
            envelope.put("values", values);
            return envelope;
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to build URL-preview settings envelope", e);
            return null;
        }
    }

    /**
     * Web → Android: fetch URL metadata on the web's behalf (the browser
     * cannot CORS-cross arbitrary origins). Calls the same UrlPreviewService
     * the Android compose UI uses so safety guards, master switch, YouTube
     * oEmbed shortcut, favicon, and base64 thumbnailing all behave
     * identically. Reply is sent back to the requesting socket only.
     */
    private void handleUrlPreviewFetch(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        final String requestId = json.optString("requestId", null);
        final String url = json.optString("url", null);
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        final byte[] sessionKey = session == null ? null : session.getSessionKey();
        if (sessionKey == null || url == null || url.isEmpty()) {
            sendUrlPreviewResult(socket, sessionKey, requestId, url, null);
            return;
        }
        getUrlPreviewService()
                .fetch(
                        url,
                        preview ->
                                sendUrlPreviewResult(
                                        socket, sessionKey, requestId, url, preview));
    }

    private void sendUrlPreviewResult(
            final CompanionTransport socket,
            final byte[] sessionKey,
            final String requestId,
            final String url,
            final eu.siacs.conversations.entities.UrlPreview preview) {
        if (sessionKey == null || socket == null || !socket.isOpen()) return;
        try {
            final JSONObject reply = new JSONObject();
            reply.put("action", "urlPreviewResult");
            if (requestId != null) reply.put("requestId", requestId);
            if (url != null) reply.put("url", url);
            if (preview != null) {
                final String previewJson = preview.toJson();
                if (previewJson != null) {
                    reply.put("preview", new JSONObject(previewJson));
                }
            }
            getWebSocketServer().sendEncrypted(socket, reply, sessionKey);
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to build url preview result", e);
        }
    }

    /**
     * General conversation state update — covers all changes:
     * nick, subject, members, display name, avatar, mute, pin, encryption, archive, clear
     */
    public void relayConversationUpdate() {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "conversationUpdate");
            json.put("autoAcceptFileSize", getAutoAcceptFileSize());
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay conversation update", e);
        }
    }

    /**
     * Canonical builder for the MUC `members` JSONArray sent to the web.
     * Single source of truth — both relayMucUpdate (push) and handleContactInfo
     * (response to fetchContactInfo) call this so the array shape and the set
     * of entries (self first, then everyone else) are guaranteed identical.
     *
     * Avatars travel as SHA-1 hashes (40-char hex). The web's AvatarCache
     * (in-memory + IndexedDB) serves repeats from disk so re-opening the
     * details page paints instantly without re-fetching every bitmap. The
     * actual bytes are pulled lazily on hash miss through requestAvatar.
     */
    private JSONArray buildVoiceRequestsJson(
            final eu.siacs.conversations.entities.MucOptions muc) throws JSONException {
        final JSONArray arr = new JSONArray();
        if (muc == null) return arr;
        for (final var r : muc.getVoiceRequests()) {
            final JSONObject o = new JSONObject();
            o.put("nick", r.nick);
            arr.put(o);
        }
        return arr;
    }

    /** Push a simple toast message to all paired browsers (web reuses the generic "toast" type). */
    public void relayToast(final String message) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "toast");
            json.put("message", message);
            // Live-only: a one-shot toast; replaying it on reconnect pops a
            // stale notification.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay toast", e);
        }
    }

    private JSONArray buildMucMembersJson(
            final Conversation conversation,
            final eu.siacs.conversations.entities.MucOptions muc) throws JSONException {
        final JSONArray members = new JSONArray();
        if (muc == null) return members;
        final eu.siacs.conversations.xmpp.Jid accountJid =
                conversation.getAccount().getJid().asBareJid();
        final var self = muc.getSelf();
        if (self != null) {
            final JSONObject me = new JSONObject();
            me.put("name", self.getDisplayName() + " (You)");
            me.put("jid", accountJid.toString());
            me.put("affiliation",
                    self.getAffiliation() != null
                            ? self.getAffiliation()
                                    .toString()
                                    .toLowerCase(java.util.Locale.ROOT)
                            : "none");
            me.put("role",
                    self.getRole() != null
                            ? self.getRole()
                                    .toString()
                                    .toLowerCase(java.util.Locale.ROOT)
                            : "none");
            me.put("isSelf", true);
            final String selfAvatar = conversation.getAccount().getAvatar();
            if (selfAvatar != null) {
                try {
                    final var bitmap = service.getFileBackend().getAvatar(selfAvatar, AVATAR_SIZE);
                    final String hash = hashAndCacheAvatar(bitmap);
                    if (hash != null) me.put("avatarHash", hash);
                } catch (final Exception ignored) {}
            }
            members.put(me);
        }
        for (final var user : muc.getUsers()) {
            final JSONObject m = new JSONObject();
            m.put("name", user.getDisplayName());
            final var realJid = user.getRealJid();
            m.put("jid", realJid != null ? realJid.asBareJid().toString() : null);
            m.put("affiliation",
                    user.getAffiliation() != null
                            ? user.getAffiliation()
                                    .toString()
                                    .toLowerCase(java.util.Locale.ROOT)
                            : "none");
            m.put("role",
                    user.getRole() != null
                            ? user.getRole()
                                    .toString()
                                    .toLowerCase(java.util.Locale.ROOT)
                            : "none");
            m.put("isSelf", realJid != null && realJid.asBareJid().equals(accountJid));
            final String userAvatar = user.getAvatar();
            if (userAvatar != null) {
                try {
                    final var bitmap = service.getFileBackend().getAvatar(userAvatar, AVATAR_SIZE);
                    final String hash = hashAndCacheAvatar(bitmap);
                    if (hash != null) m.put("avatarHash", hash);
                } catch (final Exception ignored) {}
            }
            members.put(m);
        }
        return members;
    }

    public void relayMucUpdate(final Conversation conversation) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final var muc = conversation.getMucOptions();
            if (muc == null) return;
            final JSONObject json = new JSONObject();
            json.put("type", "mucUpdate");
            json.put("conversation", conversation.getUuid());
            json.put("nick", muc.getActualNick());
            json.put("subject", muc.getSubject());
            json.put("memberCount", muc.getUserCount() + 1);
            final String mucPushSubtitle = buildMucSubtitle(muc);
            if (mucPushSubtitle != null) json.put("subtitle", mucPushSubtitle);
            // Members via the shared helper — avatars are hashes resolved
            // through AvatarCache, identical shape to handleContactInfo.
            // (mucRev is stamped at the bottom, AFTER the fingerprint gate —
            // it increments per push and would bust the fingerprint.)
            json.put("members", buildMucMembersJson(conversation, muc));
            // Avatar hashes too. The browser may have got an empty map on
            // the initial message-history fetch (muc.join() races the
            // response build); this push lets it refresh _memberAvatars
            // and re-render the chat once members actually load.
            final JSONObject avatarHashMap = buildMemberAvatarHashes(muc);
            if (avatarHashMap.length() > 0) json.put("memberAvatarHashes", avatarHashMap);
            // Include permissions
            final var self = muc.getSelf();
            json.put("isOwner", self.ranks(im.conversations.android.xmpp.model.muc.Affiliation.OWNER));
            json.put("isAdmin", self.ranks(im.conversations.android.xmpp.model.muc.Affiliation.ADMIN));
            json.put("nonAnonymous", conversation.isPrivateAndNonAnonymous());
            json.put("isPrivateAndNonAnonymous", muc.isPrivateAndNonAnonymous());
            json.put("stableId", muc.stableId());
            json.put("canChangeSubject", muc.participantsCanChangeSubject()
                    || self.ranks(im.conversations.android.xmpp.model.muc.Affiliation.OWNER));
            // Room config fields so the web doesn't need to re-fetch
            json.put("participantsCanChangeSubject", muc.participantsCanChangeSubject());
            json.put("allowInvites", muc.allowInvites());
            // Ship the STRUCTURAL gates (no online() term) so the web kebab doesn't flicker as
            // online() blips during reconnects/presence churn. "Request voice" is derived on the
            // web from mucParticipating (also online-independent), so canRequestVoice isn't sent.
            json.put("canInvite", muc.canInvitePermission());
            json.put("moderated", muc.moderated());
            json.put("allowPm", muc.allowPmRaw());
            json.put("canModerateVoice", muc.canModerateVoiceStructural());
            json.put("voiceRequests", buildVoiceRequestsJson(muc));
            // Server-info dialog data (XEP-0313 MAM, XEP-0421 occupant ids,
            // XEP-0425 moderated retraction) — keep the web's live copy fresh.
            json.put("mamSupport", muc.mamSupport());
            json.put("occupantId", muc.occupantId());
            json.put("moderation", muc.moderation());
            // Banner state: web needs the live mucError on every push so
            // the "you're no longer in this group" banner can both appear
            // immediately on a kick AND clear on a successful rejoin
            // without requiring the user to re-open the chat.
            json.put("mucOnline", muc.online());
            json.put("mucParticipating", muc.participating());
            putMucErrorAndAction(json, conversation, muc);
            // Fingerprint gate (mirrors lastStoryFingerprint): presence churn
            // re-fires this push with an IDENTICAL snapshot — a big room's
            // members array is tens of KB, every copy is seq-recorded, and
            // recorded copies replay verbatim on reconnect. Skip when nothing
            // user-visible changed. ConcurrentHashMap.put returns the prior
            // value, so the compare-and-stamp is one call.
            final String mucFp = rollingHash(json.toString());
            if (mucFp.equals(lastMucFingerprintByConv.put(conversation.getUuid(), mucFp))) {
                return;
            }
            json.put("mucRev", MUC_REV.incrementAndGet());
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay MUC update", e);
        }
    }

    // Last-broadcast mucUpdate fingerprint per conversation (payload minus
    // the volatile mucRev). Bounded by the conversation count.
    private static final java.util.concurrent.ConcurrentHashMap<String, String>
            lastMucFingerprintByConv = new java.util.concurrent.ConcurrentHashMap<>();

    public void relayUploadProgress(final String messageUuid, final int progress) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "uploadProgress");
            json.put("messageUuid", messageUuid);
            json.put("progress", progress);
            // Live-only: transient progress; replaying a stale "50%" on reconnect
            // for an already-finished upload is wrong. Final state arrives via the
            // durable message frame.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException ignored) {}
    }

    /** Phone-side video transcode progress, so the web can show a "Compressing
     *  video… X%" phase before the server upload begins (keyed by message uuid,
     *  mirrors {@link #relayUploadProgress}). */
    public void relayTranscodeProgress(final String messageUuid, final int progress) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "transcodeProgress");
            json.put("messageUuid", messageUuid);
            json.put("progress", progress);
            // Live-only: transient progress; must not be replayed on reconnect.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final JSONException ignored) {}
    }

    public void relayMessageUpdate(final Message message) {
        final CompanionHttpServer ws = getWebSocketServer();
        // NOTE: gate on ws == null only, NOT !hasConnectedSessions(). A message
        // edit / retraction / reaction / read-marker / status change is durable
        // state that must reach a paired-but-currently-offline companion. The
        // server is shut down when no sessions exist (runSessionCleanup), so
        // ws != null means a session is paired — record the mutation into the
        // seq ring so the companion replays it on reconnect. Previously this
        // bailed before broadcastToAllSessions -> recordEvent, so a message
        // changed while the companion was offline stayed permanently wrong (a
        // timestamp-based delta can't re-pull an in-place edit). The send loop
        // inside broadcastToSessions still no-ops when nobody is connected.
        if (ws == null) return;
        if (shouldHideFromCompanion(message)) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "messageUpdate");
            json.put("uuid", message.getUuid());
            json.put("conversation", message.getConversation().getUuid());
            json.put("body", message.getBody());
            json.put("status", message.getStatus());
            json.put("played", message.isPlayed());
            json.put("edited", message.edited());
            if (message.isDeleted() && message.isFileOrImage()) {
                final java.io.File file = service.getFileBackend().getFile(message);
                final boolean fileGone = !file.exists();
                json.put("isDeleted", fileGone);
                // "File deleted" (file/image with local file removed) is
                // not a retraction — web must not hide it when the
                // "Hide deleted messages" setting is on.
                json.put("isFileDeleted", fileGone);
            } else {
                json.put("isDeleted", message.isDeleted());
                // Always emit the boolean (not just on true) so a web row
                // that was previously file-deleted can clear the flag
                // when the message transitions to a real retraction.
                json.put("isFileDeleted", false);
            }
            if (message.isViewOnce()) {
                json.put("viewOnce", true);
                json.put(
                        "viewOnceSpent",
                        message.isDeleted() || service.isViewOnceConsumed(message));
            }
            // Send file state so web can update download buttons in real-time
            if (message.isFileOrImage() || message.getRelativeFilePath() != null) {
                final java.io.File file = service.getFileBackend().getFile(message);
                final boolean fileAvailable = message.getRelativeFilePath() != null
                        && file.exists();
                json.put("fileAvailable", fileAvailable);
                json.put("needsDownload", !fileAvailable);
                json.put("fileType", getFileDescription(message));
                // Include file size from params or actual file
                final var fp = message.getFileParams();
                long size = fp != null && fp.size != null ? fp.size : 0;
                if (size <= 0 && fileAvailable) size = file.length();
                if (size > 0) {
                    json.put("fileSize", formatFileSize(size));
                    // Raw bytes for the web's relay-mode auto-pull gate.
                    json.put("fileSizeBytes", size);
                }
            }
            // Read-by markers for group chats (sent messages only)
            final var readByMarkers = message.getReadByMarkers();
            if (readByMarkers != null && !readByMarkers.isEmpty()) {
                final JSONArray readByArr = new JSONArray();
                final var conversation = message.getConversation();
                final var relayConv = message.getConversation();
                final var relayMuc = relayConv instanceof eu.siacs.conversations.entities.Conversation rc
                        && rc.getMode() == eu.siacs.conversations.entities.Conversation.MODE_MULTI
                        ? rc.getMucOptions() : null;
                for (final var marker : readByMarkers) {
                    String displayName = null;
                    if (relayMuc != null) {
                        final var user = relayMuc.getUser(marker);
                        if (user != null) displayName = user.getDisplayName();
                    }
                    if (displayName == null && marker.getFullJid() != null) {
                        final var resource = marker.getFullJid().getResource();
                        if (resource != null) displayName = resource.toString();
                    }
                    if (displayName == null && marker.getRealJid() != null) {
                        displayName = marker.getRealJid().getLocal();
                    }
                    if (displayName != null) readByArr.put(displayName);
                }
                if (readByArr.length() > 0) json.put("readBy", readByArr);
            }
            // Include file availability — so web knows when a download completes
            if (message.isFileOrImage() || message.getRelativeFilePath() != null) {
                final boolean fileNowAvailable = message.getRelativeFilePath() != null
                        && service.getFileBackend().getFile(message).exists();
                json.put("fileAvailable", fileNowAvailable);
                json.put("hasMedia", true);
                json.put("mimeType", message.getMimeType());
                if (fileNowAvailable) {
                    json.put("needsDownload", false);
                    if ("application/pdf".equals(message.getMimeType())) {
                        generatePdfThumbnail(
                                service.getFileBackend().getFile(message), json);
                    }
                }
            }
            // Include reactions with reactor names (always send, even if empty, to clear removed reactions)
            final var aggregated = message.getAggregatedReactions();
            if (aggregated != null) {
                final JSONArray reactionsArr = new JSONArray();
                final var rawReactions = message.getReactions();
                final var conversation = message.getConversation();
                for (final var entry : aggregated.reactions) {
                    final JSONObject r = new JSONObject();
                    r.put("emoji", entry.getKey());
                    r.put("count", entry.getValue());
                    r.put("ours", aggregated.ourReactions.contains(entry.getKey()));
                    if (rawReactions != null) {
                        final JSONArray names = new JSONArray();
                        for (final var reaction : rawReactions) {
                            if (reaction.normalizedReaction().equals(entry.getKey())) {
                                names.put(getReactorName(reaction, conversation));
                            }
                        }
                        r.put("reactors", names);
                    }
                    reactionsArr.put(r);
                }
                json.put("reactions", reactionsArr);
            }
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay message update", e);
        }
    }

    /**
     * Push an MTM cert-trust prompt to any connected web companion(s).
     * The web should show a dialog with {@code message} and reply via a
     * {@code certDecision} action containing the same {@code decisionId}
     * and one of {@link MTMDecision#DECISION_ABORT}/ONCE/ALWAYS.
     */
    public void relayCertApproval(final int decisionId, final String message, final int titleId) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "certApproval");
            json.put("decisionId", decisionId);
            json.put("message", message == null ? "" : message);
            json.put("titleId", titleId);
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay cert approval prompt", e);
        }
    }

    /**
     * Push a "the cert prompt is over" notice so a web companion can
     * close its mirrored dialog. Fired by MTM from
     * {@link MemorizingTrustManager#interactResult} once either side
     * resolves the decision — either the on-device dialog or the
     * companion itself replying with {@code certDecision}.
     */
    public void relayCertApprovalDismissed(final int decisionId) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "certApprovalDismiss");
            json.put("decisionId", decisionId);
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay cert approval dismissal", e);
        }
    }

    /**
     * Inbound web reply to a previously-pushed {@code certApproval}.
     * Forwards to MTM, which unblocks the upload thread waiting on
     * {@code decisionId}. Validates the choice so a bad payload can't
     * inject a state we'd misinterpret.
     */
    private void handleCertDecision(final JSONObject message) {
        final int decisionId = message.optInt("decisionId", -1);
        final int choice = message.optInt("choice", MTMDecision.DECISION_INVALID);
        if (decisionId < 0) return;
        if (choice != MTMDecision.DECISION_ABORT
                && choice != MTMDecision.DECISION_ONCE
                && choice != MTMDecision.DECISION_ALWAYS) {
            return;
        }
        MemorizingTrustManager.interactResult(decisionId, choice);
    }

    public void relayMessageStatus(final Message message) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null) return;
        if (shouldHideFromCompanion(message)) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "status");
            json.put("uuid", message.getUuid());
            json.put("conversation", message.getConversation().getUuid());
            json.put("status", message.getStatus());
            // Carry the error detail so "Show error message" works on a live failure too.
            if (message.getStatus() == Message.STATUS_SEND_FAILED) {
                final String em = message.getErrorMessage();
                if (em != null && !Message.ERROR_MESSAGE_CANCELLED.equals(em)) {
                    final String[] parts = em.split("\\u001f");
                    json.put("errorMessage", parts.length == 2 ? parts[1] : em);
                }
            }
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException e) {
            Log.w(TAG, "Failed to relay message status", e);
        }
    }

    public void relayMessageRemoved(final eu.siacs.conversations.entities.Message message) {
        final CompanionHttpServer ws = getWebSocketServer();
        // Gate on ws == null only (see relayMessageUpdate): a retraction is
        // durable state that must replay to a paired-but-offline companion, so
        // it has to reach broadcastToAllSessions -> recordEvent even with no
        // session currently connected.
        if (ws == null) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "messageRemoved");
            json.put("uuid", message.getUuid());
            json.put("conversation", message.getConversation().getUuid());
            ws.broadcastToAllSessions(json, getDatabase());
        } catch (final JSONException ignored) {}
    }

    public void relayOwnMessage(final Message message) {
        if (message == null || getWebSocketServer() == null) return;
        if (shouldHideFromCompanion(message)) return;
        final String uuid = message.getUuid();
        // If this message originated from a companion, exclude that companion
        // from the broadcast (it already optimistically rendered the message),
        // but DO relay to any OTHER paired companions.
        // remove(), not get(): this echo path is where a companion-sent message
        // is consumed, so drop the tracking entry here or the static map grows
        // unbounded (relayIncomingMessage's remove() only covers the carbon path).
        final String excludeSessionId = companionSentMessages.remove(uuid);
        if (!recentlyRelayed.add(uuid)) return;
        try {
            // No connected companion → recording to the seq ring only; skip the
            // heavy media decodes (see relayIncomingMessage for the rationale).
            final JSONObject json = messageToJson(message,
                    !getWebSocketServer().hasConnectedSessions());
            json.put("type", "message");
            json.put("conversation", message.getConversation().getUuid());
            json.put("notify", false);
            json.put("ownMessage", true);
            if (excludeSessionId != null) {
                getWebSocketServer().broadcastToOtherSessions(json, getDatabase(), excludeSessionId);
            } else {
                getWebSocketServer().broadcastToAllSessions(json, getDatabase());
            }
        } catch (final JSONException e) {
            Log.e(TAG, "Failed to relay own message", e);
        }
    }

    /**
     * Compute the chat-header subtitle text the web should render for a 1:1
     * contact. Single source of truth — the web does no local fall-through.
     *
     * Mirrors Android's UIHelper.lastUserInteraction with the web-only
     * override of always showing "online" (the web has no presence-dot
     * suppression toggle).
     *
     * Returns "" (never null) so the web always has an authoritative value
     * — None state is unambiguous (offline → no text).
     */
    private String buildSingleSubtitle(final eu.siacs.conversations.entities.Contact contact) {
        if (contact == null) return "";
        final var account = contact.getAccount();
        // Share the Android UI's offline-grace decision so the web shows
        // the same presence text we do: full when our account's online,
        // last-seen-only within the 5-min grace, empty after that.
        final var visibility = service.getPresenceVisibility(account);
        if (visibility == eu.siacs.conversations.services.XmppConnectionService
                .PresenceVisibility.BLANK) {
            return "";
        }
        final var interaction = contact.getLastUserInteraction();
        if (interaction instanceof im.conversations.android.xmpp.model.idle.LastUserInteraction.Idle idle) {
            return service.getString(
                    eu.siacs.conversations.R.string.last_seen,
                    eu.siacs.conversations.utils.UIHelper.formatLastSeen(
                            service, idle.getSince().toEpochMilli()));
        } else if (interaction instanceof im.conversations.android.xmpp.model.idle.LastUserInteraction.Online
                && visibility == eu.siacs.conversations.services.XmppConnectionService
                        .PresenceVisibility.FULL) {
            return service.getString(eu.siacs.conversations.R.string.presence_online);
        }
        return "";
    }

    /**
     * MUC subtitle for the web. Mirrors ConversationsActivity.setTitleAndSubtitle:
     * private/non-anonymous groups show no subtitle; public channels show
     * "N participants".
     *
     * Returns "" when the answer is authoritatively empty (private group),
     * a populated string when we have data, and null when the MUC roster
     * hasn't arrived yet (userCount = 0). Callers must omit the JSON field
     * on null so the web keeps its last-known good subtitle — otherwise a
     * race between fetchMessages and the first MUC roster push would blank
     * the count on a freshly-joined public channel.
     */
    private String buildMucSubtitle(final eu.siacs.conversations.entities.MucOptions muc) {
        if (muc == null) return null;
        if (muc.isPrivateAndNonAnonymous()) return "";
        final int userCount = muc.getUserCount();
        if (userCount < 1) return null;
        return service.getResources().getQuantityString(
                eu.siacs.conversations.R.plurals.x_participants, userCount, userCount);
    }

    public void relayPresenceUpdate(final eu.siacs.conversations.entities.Contact contact, final boolean online) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "presenceUpdate");
            json.put("jid", contact.getAddress().asBareJid().toString());
            json.put("online", online);
            final var shown = contact.getShownStatus();
            json.put("presence", shown != null ? shown.name() : "OFFLINE");
            // Include last activity timestamp for "Last seen" display
            final var lastInteraction = contact.getLastUserInteraction();
            if (lastInteraction instanceof im.conversations.android.xmpp.model.idle.LastUserInteraction.Idle idle) {
                json.put("lastActivity", idle.getSince().toEpochMilli());
            }
            // Authoritative web subtitle — render this verbatim.
            json.put("subtitle", buildSingleSubtitle(contact));
            // Include subscription state for banner updates
            json.put("inRoster", contact.showInRoster());
            if (contact.getOption(eu.siacs.conversations.entities.Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
                json.put("subscriptionPending", true);
            }
            // Live-only: recording presence replayed the whole online/offline
            // HISTORY on reconnect (contact-dot flicker + convList re-render
            // storm). Current online/presence is snapshotted by the reconnect
            // conversation-list sync; last-seen refreshes on the next change.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final Exception e) {
            Log.w(TAG, "Failed to relay presence update", e);
        }
    }

    public void relayAccountStatus(final eu.siacs.conversations.entities.Account account) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws == null || !ws.hasConnectedSessions()) return;
        try {
            final JSONObject json = new JSONObject();
            json.put("type", "accountStatus");
            json.put("account", account.getJid().asBareJid().toString());
            json.put("online", account.isOnlineAndConnected());
            json.put("enabled", account.isEnabled());
            json.put("status", service.getString(account.getStatus().getReadableId()));
            // Live-only: onCompanionConnected re-emits current accountStatus per
            // account on every (re)connect, so recording the transition history
            // here just replayed stale status flips. Current state is snapshotted.
            ws.broadcastLiveOnly(json, getDatabase());
        } catch (final Exception e) {
            Log.w(TAG, "Failed to relay account status", e);
        }
    }

    // --- Session Management ---

    public void revokeSession(final String sessionId) {
        // Notify browser and close the connection (in-memory lookup, must run before DB delete)
        if (getWebSocketServer() != null) {
            getWebSocketServer().terminateSession(sessionId);
        }
        getDatabase().deleteCompanionSession(sessionId);
        forgetGatesForSession(sessionId);
        // The pairing set may now be empty — re-evaluate so the
        // foreground service drops if no other reason keeps it on.
        service.toggleForegroundService();
        // If that was the last linked device, a relay-only companion
        // instance would otherwise linger as an idle husk (and later
        // trigger a misleading "Web companion signed out" Toast on
        // account disable). Tear it down now if nothing else needs it.
        service.maybeShutdownIdleCompanion();
    }

    // --- Message Actions ---

    private void handleReact(final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final JSONArray emojis = json.getJSONArray("reactions");
            final java.util.List<String> reactions = new java.util.ArrayList<>();
            for (int i = 0; i < emojis.length(); i++) {
                reactions.add(emojis.getString(i));
            }
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Message msg = findMessageByUuid(msgUuid);
                if (msg == null) return;
                final var account = msg.getConversation().getAccount();
                final var conn = account.getXmppConnection();
                if (conn != null) {
                    final boolean ok = conn.getManager(
                            eu.siacs.conversations.xmpp.manager.ReactionManager.class)
                            .sendReactions(msg, reactions);
                    if (!ok) {
                        // Send failed (no serverMsgId yet, not participating,
                        // missing occupant-id, ...) — no messageUpdate echo
                        // fires on this path, so the web's optimistic chip
                        // would stick forever. Re-broadcast the authoritative
                        // reactions so every session snaps back.
                        relayMessageUpdate(msg);
                    }
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle reaction", e);
        }
    }

    private void handleResendMessage(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String msgUuid = json.getString("uuid");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                Message msg = null;
                for (final eu.siacs.conversations.entities.Conversation c : service.getConversations()) {
                    msg = c.findMessageWithUuid(msgUuid);
                    if (msg != null) break;
                }
                if (msg != null && msg.getStatus() == eu.siacs.conversations.entities.Message.STATUS_SEND_FAILED) {
                    service.resendFailedMessages(msg, false);
                }
            });
            final JSONObject response = new JSONObject();
            response.put("type", "ack");
            if (json.has("reqId")) response.put("reqId", json.getString("reqId"));
            final var session = getWebSocketServer().getCachedSession(sessionId);
            if (session != null && session.isActive()) {
                getWebSocketServer().sendEncrypted(socket, response, session.getSessionKey());
            }
        } catch (final Exception e) {
            Log.w(TAG, "Failed to resend message", e);
        }
    }

    private void handleForwardMessage(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String targetConvUuid = json.getString("targetConversation");
            final String reqId = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("forward", () -> {
                try {
                    // Find original message
                    Message original = null;
                    for (final eu.siacs.conversations.entities.Conversation c : service.getConversations()) {
                        original = c.findMessageWithUuid(msgUuid);
                        if (original != null) break;
                    }
                    if (original == null) return;
                    final Conversation target = service.findConversationByUuid(targetConvUuid);
                    if (target == null) return;
                    // Trust-keys gate (mirrors Android's
                    // ForwardActivity.launchTrustKeysIfNeeded).
                    if (target.getNextEncryption() == Message.ENCRYPTION_AXOLOTL) {
                        ensureOmemoSessionsForCompanion(target);
                        if (shouldGateTrustKeys(socket, sessionId, reqId, target)) {
                            return;
                        }
                    }

                    // Holds the uuid of the new media message created by a file
                    // forward, so the ack can hand it to the web for upload-progress
                    // tracking (the phone re-uploads the file to the target).
                    final String[] forwardedFileUuid = new String[1];
                    if (original.isFileOrImage() || original.treatAsDownloadable()) {
                        // Forward file: re-attach the local file to the target conversation
                        final var file = service.getFileBackend().getFile(original);
                        if (file != null && file.exists()) {
                            final android.net.Uri fileUri = android.net.Uri.fromFile(file);
                            final String mime = original.getMimeType() != null
                                    ? original.getMimeType() : "application/octet-stream";
                            // Forward an already-processed file as-is: skip video
                            // recompression (it was compressed when first sent).
                            service.attachFileToConversation(target, fileUri, mime, false,
                                    m -> forwardedFileUuid[0] = m.getUuid(), Boolean.FALSE);
                        }
                    } else if (original.getBody() != null && !original.getBody().isEmpty()) {
                        // Forward text
                        final Message fwd = new Message(target, original.getBody(),
                                target.getNextEncryption());
                        // Carry over the URL preview if the source message
                        // had one. MessageGenerator.shouldAttachPreview
                        // applies the master switch + encrypted-chat opt-in
                        // gates at wire-build time so a forwarded preview
                        // to an OMEMO chat with opt-in OFF is dropped
                        // automatically — same as the compose path.
                        if (original.hasUrlPreview()) {
                            fwd.setUrlPreview(original.getUrlPreview());
                        }
                        // Intentionally do NOT register this uuid in
                        // companionSentMessages — that exclusion is for
                        // the compose path where the web already painted
                        // an optimistic bubble. Forwards have no
                        // optimistic local copy, so the originating
                        // session must receive the broadcast to render
                        // the message in its chat view (matches the
                        // file-forward branch above). Without this the
                        // forwarded text shows up everywhere except on
                        // the device that triggered the forward.
                        service.sendMessage(fwd);
                    }

                    // Send ack
                    final var session = getWebSocketServer().getCachedSession(sessionId);
                    if (session != null && socket.isOpen()) {
                        final JSONObject ack = new JSONObject();
                        ack.put("ok", true);
                        if (reqId != null) ack.put("reqId", reqId);
                        // For a file forward, tell the web which new message uuid
                        // the phone is uploading so it can show the upload-progress
                        // bar (uploadProgress pushes are keyed by this uuid).
                        if (forwardedFileUuid[0] != null) {
                            ack.put("uploading", true);
                            ack.put("messageUuid", forwardedFileUuid[0]);
                        }
                        final var wsServer = getWebSocketServer();
                        if (wsServer != null) {
                            wsServer.sendEncrypted(socket, ack, session.getSessionKey());
                        }
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to forward message", e);
                    final var sess = getWebSocketServer().getCachedSession(sessionId);
                    if (sess != null) sendErrorResponse(socket, sess.getSessionKey(),
                            reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to forward message", e);
        }
    }

    /**
     * Web companion asked us to moderate (XEP-0425) a message — the
     * "delete as moderator" path for messages we didn't send. Mirrors
     * `handleRetractMessage`, but routes through ModerationManager so
     * the server issues the moderate-IQ on our behalf. The web is
     * responsible for gating visibility (room flags + role); we trust
     * that here and let the server reject if our role isn't sufficient.
     */
    private void handleModerateMessage(final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String convUuid = json.optString("conversation", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                Message msg = null;
                if (convUuid != null) {
                    final Conversation conv = service.findConversationByUuid(convUuid);
                    if (conv != null) msg = conv.findMessageWithUuid(msgUuid);
                }
                if (msg == null) {
                    for (final Conversation c : service.getConversations()) {
                        msg = c.findMessageWithUuid(msgUuid);
                        if (msg != null) break;
                    }
                }
                if (msg == null) {
                    Log.w(TAG, "moderateMessage: message not found " + msgUuid);
                    return;
                }
                final var conversation = msg.getConversation();
                if (!(conversation instanceof Conversation c)
                        || c.getMode() != Conversation.MODE_MULTI) {
                    Log.w(TAG, "moderateMessage: not a MUC message");
                    return;
                }
                final var conn = c.getAccount().getXmppConnection();
                if (conn == null) {
                    Log.w(TAG, "moderateMessage: no connection");
                    return;
                }
                conn.getManager(
                                eu.siacs.conversations.xmpp.manager.ModerationManager.class)
                        .moderate(msg);
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to moderate message", e);
        }
    }

    private void handleRetractMessage(final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String convUuid = json.optString("conversation", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                // First try in-memory, then DB
                Message msg = null;
                if (convUuid != null) {
                    final Conversation conv = service.findConversationByUuid(convUuid);
                    if (conv != null) {
                        msg = conv.findMessageWithUuid(msgUuid);
                        if (msg == null) {
                            // Load from DB and add to conversation memory
                            final var dbMsgs = getDatabase().getMessages(conv, 200, -1);
                            for (final Message m : dbMsgs) {
                                if (msgUuid.equals(m.getUuid())) {
                                    msg = m;
                                    break;
                                }
                            }
                        }
                    }
                }
                if (msg == null) {
                    // Final fallback: search all conversations
                    for (final Conversation c : service.getConversations()) {
                        msg = c.findMessageWithUuid(msgUuid);
                        if (msg != null) break;
                    }
                }
                if (msg == null) {
                    Log.w(TAG, "retractMessage: message not found " + msgUuid);
                    return;
                }
                service.retractMessage(msg);
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to retract message", e);
        }
    }

    /**
     * Web companion requested to delete the local file copy of a
     * message (matches Android's "Delete <type>" action). The message
     * metadata stays; isDeleted flips to true, file is removed from
     * disk, and the row transitions to the "File deleted" state.
     */
    private void handleDeleteFile(final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String convUuid = json.optString("conversation", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                Message msg = null;
                Conversation conv = null;
                if (convUuid != null) {
                    conv = service.findConversationByUuid(convUuid);
                }
                if (conv != null) {
                    msg = conv.findMessageWithUuid(msgUuid);
                }
                if (msg == null) {
                    for (final Conversation c : service.getConversations()) {
                        msg = c.findMessageWithUuid(msgUuid);
                        if (msg != null) break;
                    }
                }
                if (msg == null) {
                    Log.w(TAG, "deleteFile: message not found " + msgUuid);
                    return;
                }
                if (service.getFileBackend().deleteFile(msg)) {
                    msg.setDeleted(true);
                    service.evictPreview(msg.getUuid());
                    service.updateMessage(msg, false);
                    service.updateConversationUi();
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to delete file", e);
        }
    }

    private void handleDeleteForMe(final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String convUuid = json.optString("conversation", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                // Find the message — prefer in-memory for UI update
                Message msg = null;
                Conversation conv = null;
                if (convUuid != null) {
                    conv = service.findConversationByUuid(convUuid);
                }
                if (conv != null) {
                    msg = conv.findMessageWithUuid(msgUuid);
                }
                if (msg == null) {
                    for (final Conversation c : service.getConversations()) {
                        msg = c.findMessageWithUuid(msgUuid);
                        if (msg != null) { conv = c; break; }
                    }
                }
                if (msg == null && conv != null) {
                    // DB fallback
                    final var dbMsgs = getDatabase().getMessages(conv, 200, -1);
                    for (final Message m : dbMsgs) {
                        if (msgUuid.equals(m.getUuid())) { msg = m; break; }
                    }
                }
                if (msg == null) {
                    Log.w(TAG, "deleteForMe: message not found " + msgUuid);
                    return;
                }
                if (msg.getStatus() == Message.STATUS_SEND_FAILED) {
                    // Never sent — remove completely instead of tombstoning, and
                    // relay the removal so every paired companion drops it too.
                    service.deleteMessageCompletely(msg);
                    return;
                }
                // Mark as deleted — same as Android's performDeleteForMe
                final var transferable = msg.getTransferable();
                if (transferable != null) {
                    transferable.cancel();
                }
                if (msg.isFileOrImage()) {
                    service.getFileBackend().deleteFile(msg);
                }
                msg.setBody(service.getString(eu.siacs.conversations.R.string.message_deleted_for_me));
                msg.setDeleted(true);
                msg.setType(Message.TYPE_TEXT);
                msg.setOob(false);
                msg.setRelativeFilePath(null);
                msg.resetFileParams();
                service.updateMessage(msg, true);
                service.updateConversationUi();
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to delete message", e);
        }
    }

    /**
     * Web companion requested to cancel an in-progress upload (the user
     * tapped the X on the upload progress row). Mirrors the chat-screen
     * "Cancel transmission" menu action: locate the message by UUID and
     * call cancel() on its Transferable, which is what HttpUploadConnection
     * (and other transfer mechanics) listen to for an abort signal.
     */
    private void handleCancelUpload(final JSONObject json) {
        try {
            if (!json.has("messageUuid")) return;
            final String msgUuid = json.getString("messageUuid");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                Message msg = null;
                for (final Conversation c : service.getConversations()) {
                    msg = c.findMessageWithUuid(msgUuid);
                    if (msg != null) break;
                }
                if (msg == null) {
                    Log.w(TAG, "cancelUpload: message not found " + msgUuid);
                    return;
                }
                final var transferable = msg.getTransferable();
                if (transferable != null) {
                    transferable.cancel();
                }
                // Mark the message as failed up-front so the web sees the
                // status flip immediately instead of waiting on the HTTP
                // cancellation's async fail() callback (which races and
                // sometimes never reaches markMessage at all). Calling
                // markMessage again from fail() is a no-op past this.
                if (msg.getStatus() != Message.STATUS_RECEIVED) {
                    service.markMessage(
                            msg,
                            Message.STATUS_SEND_FAILED,
                            Message.ERROR_MESSAGE_CANCELLED);
                }
                service.updateConversationUi();
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle cancelUpload", e);
        }
    }

    private void handleQuoteMessage(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String convUuid = json.optString("conversation", null);
            final String reqId = json.optString("reqId", null);
            final Message msg = findMessageByUuid(msgUuid, convUuid);
            final String quote = msg != null
                    ? eu.siacs.conversations.utils.MessageUtils.prepareQuote(msg) : "";
            final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
            if (session != null && socket.isOpen()) {
                final JSONObject result = new JSONObject();
                result.put("quote", quote);
                if (reqId != null) result.put("reqId", reqId);
                getWebSocketServer().sendEncrypted(socket, result, session.getSessionKey());
            }
        } catch (final Exception e) {
            Log.w(TAG, "Failed to get quote", e);
        }
    }

    private void handleCorrectMessage(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String msgUuid = json.getString("messageUuid");
            final String newBody = json.getString("body");
            final String reqId = json.optString("reqId", null);
            final String convUuid = json.optString("conversation", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("correctMessage", () -> {
                final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                final byte[] sessionKey = session == null ? null : session.getSessionKey();
                try {
                    Message msg = null;
                    Conversation conv = null;
                    if (convUuid != null) {
                        conv = service.findConversationByUuid(convUuid);
                        if (conv != null) msg = conv.findMessageWithUuid(msgUuid);
                    }
                    if (msg == null) {
                        for (final Conversation c : service.getConversations()) {
                            msg = c.findMessageWithUuid(msgUuid);
                            if (msg != null) { conv = c; break; }
                        }
                    }
                    if (msg == null) {
                        Log.w(TAG, "correctMessage: message not found " + msgUuid);
                        sendErrorResponse(socket, sessionKey, reqId, "Message not found");
                        return;
                    }
                    // Trust-keys gate (mirrors handleSendMessage). Must run
                    // BEFORE the edit mutates the message — a gated return has
                    // to leave the original untouched; the web shows the
                    // dialog and re-sends the correction.
                    if (conv.getNextEncryption() == Message.ENCRYPTION_AXOLOTL) {
                        ensureOmemoSessionsForCompanion(conv);
                        if (shouldGateTrustKeys(socket, sessionId, reqId, conv)) {
                            return;
                        }
                    }
                    msg.putEdited(msg.getUuid(), msg.getServerMsgId());
                    msg.setBody(newBody);
                    final String newUuid = java.util.UUID.randomUUID().toString();
                    msg.setUuid(newUuid);
                    companionSentMessages.put(newUuid, sessionId);
                    service.sendMessage(msg);
                    if (sessionKey != null && socket.isOpen()) {
                        final JSONObject ack = new JSONObject();
                        ack.put("ok", true);
                        ack.put("messageUuid", newUuid);
                        if (reqId != null) ack.put("reqId", reqId);
                        getWebSocketServer().sendEncrypted(socket, ack, sessionKey);
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to correct message", e);
                    sendErrorResponse(socket, sessionKey, reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle correct message", e);
        }
    }

    // --- Contacts & New Chat ---

    private void handleContacts(
            final CompanionTransport socket, final String sessionId, final JSONObject message)
            throws JSONException {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null) return;
        if (!session.isActive()) {
            // Don't leave the browser's pending request to time out at 30s —
            // surface the failure immediately so the picker can show an error.
            sendErrorResponse(socket, session.getSessionKey(),
                    message.optString("reqId", null), "Session inactive");
            return;
        }
        // Digest 304 — computed over the STABLE row fields BEFORE any bitmap
        // work. Every reconnect force-refetches the roster; on a digest match
        // the reply is one tiny frame with zero avatar renders instead of a
        // base64 avatar per contact. Presence is deliberately excluded (it
        // would bust the digest on every flap); pickers show presence as of
        // the last real roster change. Group rows reuse the conversation's
        // avatarToken when the room is known, else a blank token.
        final StringBuilder dig = new StringBuilder();
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled()) continue;
            final String accountJid = account.getJid().asBareJid().toString();
            for (final var contact : account.getRoster().getContacts()) {
                if (!contact.showInContactList()) continue;
                dig.append(contact.getAddress().asBareJid()).append('|')
                        .append(contact.getDisplayName()).append('|')
                        .append(contact.getAvatar()).append('|')
                        .append(accountJid).append('\n');
            }
        }
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled() || account.getXmppConnection() == null) continue;
            final String accountJid = account.getJid().asBareJid().toString();
            for (final var bookmark : account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.BookmarkManager.class)
                    .getBookmarks()) {
                final var mucJid = bookmark.getAddress().asBareJid();
                final Conversation known = service.find(account, mucJid);
                dig.append(mucJid).append('|')
                        .append(bookmark.getDisplayName()).append('|')
                        .append(known != null ? avatarToken(known) : "").append('|')
                        .append(accountJid).append('\n');
            }
        }
        final String digest = rollingHash(dig.toString());
        if (digest.equals(message.optString("knownDigest", null))) {
            final JSONObject unchanged = new JSONObject();
            unchanged.put("type", "contacts");
            unchanged.put("unchanged", true);
            unchanged.put("digest", digest);
            if (message.has("reqId")) unchanged.put("reqId", message.getString("reqId"));
            getWebSocketServer().sendEncrypted(socket, unchanged, session.getSessionKey());
            return;
        }
        final JSONArray contactsJson = new JSONArray();
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled()) continue;
            final String accountJid = account.getJid().asBareJid().toString();
            for (final var contact : account.getRoster().getContacts()) {
                if (contact.showInContactList()) {
                    final JSONObject c = new JSONObject();
                    c.put("jid", contact.getAddress().asBareJid().toString());
                    c.put("name", contact.getDisplayName());
                    c.put("account", accountJid);
                    // Avatar — hash pointer only (~40 chars); the web resolves
                    // via its content-addressed AvatarCache (IndexedDB) and
                    // fetchAvatar(s) / LAN /avatar, exactly like conv-list rows
                    // and MUC members. Inline base64 (~10KB each) survives only
                    // as the defensive fallback when hashing fails.
                    final String avatar = contact.getAvatar();
                    if (avatar != null) {
                        try {
                            final var bitmap = service.getFileBackend().getAvatar(avatar, AVATAR_SIZE);
                            if (bitmap != null) {
                                final String hash = hashAndCacheAvatar(bitmap);
                                if (hash != null) {
                                    c.put("avatarHash", hash);
                                } else {
                                    c.put("avatar", bitmapToBase64(bitmap));
                                }
                            }
                        } catch (final Exception ignored) {}
                    }
                    // Presence
                    final var presence = contact.getShownStatus();
                    c.put("online", presence != null
                            && presence != im.conversations.android.xmpp.model.stanza.Presence.Availability.OFFLINE);
                    c.put("presence", presence != null ? presence.name() : "OFFLINE");
                    contactsJson.put(c);
                }
            }
        }
        // Bookmarked group chats
        final JSONArray groupsJson = new JSONArray();
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled() || account.getXmppConnection() == null) continue;
            final String accountJid = account.getJid().asBareJid().toString();
            final var bookmarks = account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.BookmarkManager.class)
                    .getBookmarks();
            for (final var bookmark : bookmarks) {
                final JSONObject g = new JSONObject();
                final var mucJid = bookmark.getAddress().asBareJid();
                g.put("jid", mucJid.toString());
                g.put("name", bookmark.getDisplayName());
                g.put("account", accountJid);
                try {
                    // Use AvatarService with bookmark — works for active, archived, and unjoined groups
                    final var bitmap = service.getAvatarService().get(
                            (eu.siacs.conversations.entities.ListItem) bookmark, AVATAR_SIZE, false);
                    if (bitmap != null) {
                        final String hash = hashAndCacheAvatar(bitmap);
                        if (hash != null) {
                            g.put("avatarHash", hash);
                        } else {
                            g.put("avatar", bitmapToBase64(bitmap));
                        }
                    }
                } catch (final Exception ignored) {}
                groupsJson.put(g);
            }
        }

        final JSONObject result = new JSONObject();
        result.put("type", "contacts");
        result.put("contacts", contactsJson);
        result.put("groups", groupsJson);
        result.put("digest", digest);
        if (message.has("reqId")) result.put("reqId", message.getString("reqId"));
        getWebSocketServer().sendEncryptedMaybeCompressed(socket, result, session.getSessionKey(), session.isInflateCapable());
    }

    /**
     * Roster contacts that can be invited to a given group: the full roster
     * minus everyone already in the room and minus the account's own JID.
     * Computed here so the web invite picker renders an already-filtered list
     * in one roundtrip — no client-side member reconciliation, no flicker of
     * existing members appearing and then vanishing. Mirrors the exclusion the
     * Android ChooseContactActivity does for the same flow.
     */
    private void handleInvitableContacts(
            final CompanionTransport socket, final String sessionId, final JSONObject message)
            throws JSONException {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null) return;
        final String reqId = message.optString("reqId", null);
        if (!session.isActive()) {
            sendErrorResponse(socket, session.getSessionKey(), reqId, "Session inactive");
            return;
        }
        final String convUuid = message.optString("conversation", null);
        final Conversation conversation =
                convUuid != null ? service.findConversationByUuid(convUuid) : null;
        if (conversation == null) {
            sendErrorResponse(socket, session.getSessionKey(), reqId, "Unknown conversation");
            return;
        }
        // Build the exclusion set: existing room members (by real JID) + self.
        final java.util.Set<String> excluded = new java.util.HashSet<>();
        excluded.add(conversation.getAccount().getJid().asBareJid().toString());
        try {
            for (final var user : conversation.getMucOptions().getUsers()) {
                final var realJid = user.getRealJid();
                if (realJid != null) excluded.add(realJid.asBareJid().toString());
            }
        } catch (final Exception ignored) {}

        final JSONArray contactsJson = new JSONArray();
        for (final var account : service.getAccounts()) {
            if (!account.isEnabled()) continue;
            final String accountJid = account.getJid().asBareJid().toString();
            for (final var contact : account.getRoster().getContacts()) {
                if (!contact.showInContactList()) continue;
                final String contactJid = contact.getAddress().asBareJid().toString();
                if (excluded.contains(contactJid)) continue;
                final JSONObject c = new JSONObject();
                c.put("jid", contactJid);
                c.put("name", contact.getDisplayName());
                c.put("account", accountJid);
                final String avatar = contact.getAvatar();
                if (avatar != null) {
                    try {
                        final var bitmap = service.getFileBackend().getAvatar(avatar, AVATAR_SIZE);
                        if (bitmap != null) {
                            // Hash pointer, not inline base64 — see handleContacts.
                            final String hash = hashAndCacheAvatar(bitmap);
                            if (hash != null) {
                                c.put("avatarHash", hash);
                            } else {
                                c.put("avatar", bitmapToBase64(bitmap));
                            }
                        }
                    } catch (final Exception ignored) {}
                }
                final var presence = contact.getShownStatus();
                c.put("online", presence != null
                        && presence != im.conversations.android.xmpp.model.stanza.Presence.Availability.OFFLINE);
                c.put("presence", presence != null ? presence.name() : "OFFLINE");
                contactsJson.put(c);
            }
        }

        final JSONObject result = new JSONObject();
        result.put("type", "invitableContacts");
        result.put("conversation", convUuid);
        result.put("contacts", contactsJson);
        if (reqId != null) result.put("reqId", reqId);
        getWebSocketServer().sendEncryptedMaybeCompressed(socket, result, session.getSessionKey(), session.isInflateCapable());
    }

    private void handleNewChat(
            final CompanionTransport socket, final String sessionId, final JSONObject message)
            throws JSONException {
        final String jid = message.getString("jid");
        final String accountJid = message.getString("account");
        final boolean muc = message.optBoolean("muc", false);
        final boolean addToRoster = message.optBoolean("addToRoster", false);
        final String reqId = message.optString("reqId", null);
        // The main-thread post outlives onCompanionMessage's dispatcher wake
        // lock, so any work that happens here would otherwise run unprotected
        // in Doze. Hold a dedicated wake lock for this task.
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                runWithWakeLock("newChat", () -> {
                    final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                    final byte[] sessionKey = session == null ? null : session.getSessionKey();
                    try {
                        // Find the account
                        Account targetAccount = null;
                        for (final var account : service.getAccounts()) {
                            if (account.getJid().asBareJid().toString().equals(accountJid)) {
                                targetAccount = account;
                                break;
                            }
                        }
                        if (targetAccount == null) {
                            sendErrorResponse(socket, sessionKey, reqId, "Account not found");
                            return;
                        }

                        final var contactJid = eu.siacs.conversations.xmpp.Jid.of(jid);
                        final Conversation conversation =
                                service.findOrCreateConversation(targetAccount, contactJid, muc, muc, true);
                        if (conversation == null) {
                            sendErrorResponse(socket, sessionKey, reqId, "Could not create conversation");
                            return;
                        }
                        // Restore autoJoin bookmark for MUC (same as StartConversationActivity)
                        if (muc) {
                            final var existing = conversation.getBookmark();
                            if (existing != null && !existing.isAutoJoin()) {
                                final var bookmark = im.conversations.android.model.ImmutableBookmark
                                        .builder().from(existing).isAutoJoin(true).build();
                                service.createBookmark(bookmark.getAccount(), bookmark);
                            }
                        } else if (addToRoster) {
                            // Match StartConversationActivity's "Add contact" dialog:
                            // when the user explicitly added a JID (not just opened a
                            // chat with a known contact), push a roster item and
                            // preemptively grant + ask for presence. Skip if the
                            // contact is already on the roster — Android surfaces that
                            // as a "contact already exists" error; here we silently
                            // open the existing chat instead.
                            final var contact = conversation.getContact();
                            if (contact != null && !contact.showInRoster()) {
                                service.createContact(contact);
                            }
                        }

                        final JSONObject result = new JSONObject();
                        result.put("ok", true);
                        result.put("uuid", conversation.getUuid());
                        result.put("name", conversation.getName());
                        result.put("jid", conversation.getAddress().toString());
                        result.put("account", accountJid);
                        result.put("mode", conversation.getMode());
                        result.put("encryption", conversation.getNextEncryption());
                        result.put("unread", 0);
                        if (reqId != null) result.put("reqId", reqId);
                        if (sessionKey != null && socket.isOpen()) {
                            getWebSocketServer().sendEncrypted(socket, result, sessionKey);
                        } else {
                            sendErrorResponse(socket, sessionKey, reqId, "Session/socket closed");
                        }
                    } catch (final Exception e) {
                        Log.e(TAG, "Failed to create new chat", e);
                        sendErrorResponse(socket, sessionKey, reqId, e.getMessage());
                    }
                }));
    }

    // --- Contact Info ---

    /** Feature Guard arm-time query for the web companion: runs the same
     *  {@link XmppConnectionService#queryFeatureSupport} the Android UI uses and
     *  returns SUPPORTED / UNTRUSTED / NONE / FAILED plus the display names of any
     *  group members that don't support it. */
    private void handleQueryFeatureSupport(
            final CompanionTransport socket, final String sessionId, final JSONObject message)
            throws JSONException {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        final String convUuid = message.getString("conversation");
        final String feature = message.getString("feature");
        final String reqId = message.optString("reqId", null);
        final byte[] sessionKey = session.getSessionKey();
        service.queryFeatureSupport(
                convUuid,
                feature,
                result -> {
                    try {
                        if (socket == null || !socket.isOpen()) return;
                        final JSONObject resp = new JSONObject();
                        resp.put("type", "featureSupport");
                        resp.put("state", result.state.name());
                        final JSONArray unsupported = new JSONArray();
                        for (final String n : service.groupMemberNames(convUuid, result.unsupported)) {
                            unsupported.put(n);
                        }
                        resp.put("unsupported", unsupported);
                        final JSONArray supported = new JSONArray();
                        for (final String n : service.groupMemberNames(convUuid, result.supported)) {
                            supported.put(n);
                        }
                        resp.put("supported", supported);
                        if (reqId != null) resp.put("reqId", reqId);
                        getWebSocketServer().sendEncrypted(socket, resp, sessionKey);
                    } catch (final Exception e) {
                        Log.w(TAG, "Failed to send queryFeatureSupport response", e);
                    }
                });
    }

    private void handleContactInfo(
            final CompanionTransport socket, final String sessionId, final JSONObject message)
            throws JSONException {
        final String convUuid = message.getString("conversation");
        final Conversation conversation = service.findConversationByUuid(convUuid);
        if (conversation == null) return;
        // Pull fresh device-features (OMEMO device-names) for a 1:1 / own account
        // before responding, so the web shows up-to-date names on open — mirrors
        // Android's details-open refreshNow.
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            final var connection = conversation.getAccount().getXmppConnection();
            if (connection != null) {
                try {
                    connection
                            .getManager(
                                    eu.siacs.conversations.xmpp.manager
                                            .DeviceFeaturesManager.class)
                            .refreshNow(
                                    conversation.getAddress().asBareJid(),
                                    () -> {
                                        try {
                                            buildAndSendContactInfo(
                                                    socket, sessionId, message, conversation);
                                        } catch (final Exception e) {
                                            Log.w(TAG, "Failed to build contactInfo", e);
                                        }
                                    });
                    return;
                } catch (final Exception ignored) {
                }
            }
        }
        buildAndSendContactInfo(socket, sessionId, message, conversation);
    }

    private void buildAndSendContactInfo(
            final CompanionTransport socket,
            final String sessionId,
            final JSONObject message,
            final Conversation conversation)
            throws JSONException {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;

        final JSONObject info = new JSONObject();
        info.put("type", "contactInfo");
        info.put("uuid", conversation.getUuid());
        info.put("jid", conversation.getAddress().asBareJid().toString());
        info.put("mode", conversation.getMode());
        info.put("account", conversation.getAccount().getJid().asBareJid().toString());

        // Encryption
        final int enc = conversation.getNextEncryption();
        info.put("encryption", enc);
        info.put("encryptionName", enc == Message.ENCRYPTION_AXOLOTL ? "OMEMO"
                : enc == Message.ENCRYPTION_PGP ? "OpenPGP" : "None");

        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            final var contact = conversation.getContact();
            final var account = conversation.getAccount();
            final boolean isSelf = contact.isSelf();
            info.put("name", contact.getDisplayName());

            if (isSelf) {
                info.put("isSelf", true);
                info.put("accountDisplayName", account.getDisplayName());
                final var xmppConn = account.getXmppConnection();
                if (xmppConn != null) {
                    info.put("sessionEstablished", xmppConn.getLastSessionEstablished());
                }
            }

            // Status message + resource list from presences
            final var statusMessages = new java.util.LinkedHashSet<String>();
            final JSONArray resources = new JSONArray();
            for (final var presence : contact.getPresences()) {
                final String status = presence.getStatus();
                if (status != null && !status.isEmpty()) {
                    statusMessages.add(status);
                }
                final var fullJid = presence.getFrom();
                if (fullJid != null) {
                    final String resource = fullJid.getResource();
                    if (resource != null && !resource.isEmpty()) {
                        resources.put(resource);
                    }
                }
            }
            if (!statusMessages.isEmpty()) {
                info.put("statusMessage", String.join("\n", statusMessages));
            } else if (isSelf) {
                final String ownStatus = account.getPresenceStatusMessage();
                if (ownStatus != null && !ownStatus.isEmpty()) {
                    info.put("statusMessage", ownStatus);
                }
            }
            if (resources.length() > 0) {
                info.put("resources", resources);
            }

            // Presence subscription — send raw options so web can match Android's text
            info.put("sendPresence",
                    contact.getOption(eu.siacs.conversations.entities.Contact.Options.TO));
            info.put("receivePresence",
                    contact.getOption(eu.siacs.conversations.entities.Contact.Options.FROM));
            info.put("pendingSubscription",
                    contact.getOption(eu.siacs.conversations.entities.Contact.Options.PENDING_SUBSCRIPTION_REQUEST));
            info.put("preemptiveGrant",
                    contact.getOption(eu.siacs.conversations.entities.Contact.Options.PREEMPTIVE_GRANT));
            info.put("asking",
                    contact.getOption(eu.siacs.conversations.entities.Contact.Options.ASKING));
            info.put("disableCalls",
                    contact.getOption(eu.siacs.conversations.entities.Contact.Options.DISABLE_CALLS));
            info.put("disablePingVibrate",
                    contact.getOption(
                            eu.siacs.conversations.entities.Contact.Options
                                    .DISABLE_PING_VIBRATE));
            // Companion needs the global pref to decide whether to render
            // the per-contact PING-vibrate toggle at all.
            info.put("globalPingVibrate",
                    new eu.siacs.conversations.AppSettings(service).isPingVibrate());

            // OMEMO fingerprints
            final var axolotl = account.getAxolotlService();
            if (axolotl != null) {
                info.put("ownFingerprint", axolotl.getOwnFingerprint());

                if (isSelf) {
                    info.put("ownDeviceId", axolotl.getOwnDeviceId());
                    final var ownDeviceIds = axolotl.getOwnDeviceIds();
                    info.put("hasOtherDevices", ownDeviceIds != null && ownDeviceIds.size() > 1);
                    // This device's own name, so the web can show + rename it
                    // (the current device is the authority for its own name).
                    final String ownName = service
                            .getSharedPreferences(
                                    "omemo_device_names", android.content.Context.MODE_PRIVATE)
                            .getString(axolotl.getOwnFingerprint(), null);
                    if (ownName != null) info.put("ownDeviceName", ownName);
                }

                final var sessions = axolotl.findSessionsForContact(contact);
                final JSONArray prints = new JSONArray();
                final android.content.SharedPreferences deviceNamePrefs =
                        service.getSharedPreferences("omemo_device_names", android.content.Context.MODE_PRIVATE);
                eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager deviceFeatures = null;
                try {
                    deviceFeatures = conversation.getAccount().getXmppConnection()
                            .getManager(
                                    eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class);
                } catch (final Exception ignored) {
                }
                for (final var axSession : sessions) {
                    final var trust = axSession.getTrust();
                    if (trust.isCompromised()) continue;
                    final JSONObject fp = new JSONObject();
                    fp.put("fingerprint", axSession.getFingerprint());
                    fp.put("trusted", trust.isTrusted());
                    fp.put("active", trust.isActive());
                    fp.put("verified", trust.isVerified());
                    fp.put("trustState", trust.getTrust().name());
                    // Salam badge: this fingerprint published a device-features
                    // row to PEP, so it's a Salam client (web or Android).
                    if (deviceFeatures != null
                            && deviceFeatures.hasPepRecord(
                                    contact.getAddress().asBareJid(), axSession.getFingerprint())) {
                        fp.put("salam", true);
                    }
                    final String devName = deviceNamePrefs.getString(axSession.getFingerprint(), null);
                    if (devName != null) {
                        fp.put("deviceName", devName);
                    }
                    // Owner-named (and still fresh) → the web must not let the user
                    // rename it (mirrors OmemoActivity.ownerLockedName).
                    if (isOwnerLockedFingerprint(axSession.getFingerprint())) {
                        fp.put("ownerLocked", true);
                    }
                    prints.put(fp);
                }
                info.put("fingerprints", prints);
            }

            // Block status
            final var blockingMgr = conversation.getAccount().getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.BlockingManager.class);
            info.put("blockingSupported", blockingMgr.hasFeature());
            info.put("blocked", contact.isBlocked());
            // Roster status
            info.put("inRoster", contact.showInRoster());
            // Muted/pinned
            info.put("muted", conversation.isMuted());
            info.put("pinned", conversation.getBooleanAttribute(
                    Conversation.ATTRIBUTE_PINNED_ON_TOP, false));

            // Avatar — hash pointer, base64 only as fallback (see handleContacts).
            final String avatarPointer = contact.getAvatar();
            if (avatarPointer != null) {
                try {
                    final var bitmap = service.getFileBackend().getAvatar(avatarPointer, 192);
                    if (bitmap != null) {
                        final String hash = hashAndCacheAvatar(bitmap);
                        if (hash != null) info.put("avatarHash", hash);
                        else info.put("avatar", bitmapToBase64(bitmap));
                    }
                } catch (final Exception ignored) {}
            }
            if (!info.has("avatar") && !info.has("avatarHash") && isSelf) {
                try {
                    final var bitmap = service.getAvatarService().get(account, 192, false);
                    if (bitmap != null) {
                        final String hash = hashAndCacheAvatar(bitmap);
                        if (hash != null) info.put("avatarHash", hash);
                        else info.put("avatar", bitmapToBase64(bitmap));
                    }
                } catch (final Exception ignored) {}
            }
        } else {
            // Group chat info
            final var muc = conversation.getMucOptions();
            info.put("name", conversation.getName().toString());
            if (muc != null) {
                info.put("subject", muc.getSubject());
                info.put("canChangeSubject", muc.canChangeSubject());
                info.put("nick", muc.getActualNick());
                // Self permissions
                final var selfUser = muc.getSelf();
                info.put("isOwner", selfUser != null
                        && selfUser.getAffiliation() == im.conversations.android.xmpp.model.muc.Affiliation.OWNER);
                info.put("isAdmin", selfUser != null
                        && selfUser.getAffiliation() == im.conversations.android.xmpp.model.muc.Affiliation.ADMIN);
                info.put("canInvite", muc.canInvitePermission());
                // Muted/pinned
                info.put("muted", conversation.isMuted());
                info.put("pinned", conversation.getBooleanAttribute(
                        Conversation.ATTRIBUTE_PINNED_ON_TOP, false));
                // Notification setting
                info.put("alwaysNotify", conversation.alwaysNotify());
                // Members via the shared builder. Avatars are hashes; web
                // resolves through AvatarCache so re-opens repaint from
                // IndexedDB instead of re-fetching every bitmap.
                info.put("mucRev", MUC_REV.incrementAndGet());
                info.put("members", buildMucMembersJson(conversation, muc));
                info.put("memberCount", muc.getUserCount() + 1);
                final String contactInfoMucSubtitle = buildMucSubtitle(muc);
                if (contactInfoMucSubtitle != null) info.put("subtitle", contactInfoMucSubtitle);
                info.put("isPrivateAndNonAnonymous", muc.isPrivateAndNonAnonymous());
                info.put("nonAnonymous", muc.nonanonymous());
                info.put("stableId", muc.stableId());
                info.put("moderated", muc.moderated());
                info.put("mucParticipating", muc.participating());
                info.put("allowPm", muc.allowPmRaw());
                info.put("canModerateVoice", muc.canModerateVoiceStructural());
                info.put("voiceRequests", buildVoiceRequestsJson(muc));
                info.put("participantsCanChangeSubject", muc.participantsCanChangeSubject());
                info.put("allowInvites", muc.allowInvites());
                // Server-info dialog (XEP-0313 MAM, XEP-0421 occupant ids,
                // XEP-0425 moderated retraction) — fetched fresh on details-open,
                // post-join, so the values match Android's "Server info" section
                // even when the initial chat-open response raced MUC disco.
                info.put("mamSupport", muc.mamSupport());
                info.put("occupantId", muc.occupantId());
                info.put("moderation", muc.moderation());

                // Avatar — prefer the custom MUC avatar bitmap; fall back to
                // AvatarService.get(conversation), which is what the sidebar
                // conv list uses so the placeholder/tiled group icon matches
                // between sidebar and details. Hash pointer with base64 only
                // as fallback (see handleContacts); web letter fallback kicks
                // in only if all yield nothing.
                String mucAvatarHash = null;
                String mucAvatarBase64 = null;
                final String mucAvatar = muc.getAvatar();
                if (mucAvatar != null) {
                    try {
                        final var bitmap = service.getFileBackend().getAvatar(mucAvatar, 192);
                        if (bitmap != null) {
                            mucAvatarHash = hashAndCacheAvatar(bitmap);
                            if (mucAvatarHash == null) {
                                mucAvatarBase64 = bitmapToBase64(bitmap);
                            }
                        }
                    } catch (final Exception ignored) {}
                }
                if (mucAvatarHash == null && mucAvatarBase64 == null) {
                    try {
                        final var bitmap = service.getAvatarService()
                                .get(conversation, AVATAR_SIZE, false);
                        if (bitmap != null) {
                            mucAvatarHash = hashAndCacheAvatar(bitmap);
                            if (mucAvatarHash == null) {
                                mucAvatarBase64 = bitmapToBase64(bitmap);
                            }
                        }
                    } catch (final Exception ignored) {}
                }
                if (mucAvatarHash != null) {
                    info.put("avatarHash", mucAvatarHash);
                } else if (mucAvatarBase64 != null) {
                    info.put("avatar", mucAvatarBase64);
                }
            }
        }

        if (message.has("reqId")) info.put("reqId", message.getString("reqId"));
        getWebSocketServer().sendEncryptedMaybeCompressed(socket, info, session.getSessionKey(), session.isInflateCapable());
    }

    private void handleSetFingerprintTrust(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String fingerprint = json.getString("fingerprint");
            final boolean trusted = json.getBoolean("trusted");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null) return;
                    final var axolotlService = conversation.getAccount().getAxolotlService();
                    if (axolotlService == null) return;
                    final var currentStatus = axolotlService.getFingerprintTrust(fingerprint);
                    if (currentStatus == null) return;
                    final eu.siacs.conversations.crypto.axolotl.FingerprintStatus newStatus;
                    if (trusted) {
                        newStatus = eu.siacs.conversations.crypto.axolotl.FingerprintStatus
                                .createActiveTrusted();
                    } else {
                        newStatus = currentStatus.toUntrusted();
                    }
                    axolotlService.setFingerprintTrust(fingerprint, newStatus);
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to set fingerprint trust", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle setFingerprintTrust", e);
        }
    }

    private void handleClearDevices(final JSONObject message) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    final Account account;
                    final String accountJid = message.optString("account", null);
                    if (accountJid != null) {
                        account = service.findAccountByJid(
                                eu.siacs.conversations.xmpp.Jid.of(accountJid));
                    } else {
                        account = getAccount();
                    }
                    if (account == null) return;
                    final var axolotlService = account.getAxolotlService();
                    if (axolotlService == null) return;
                    axolotlService.wipeOtherPepDevices();
                    service.updateAccountUi();
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to clear devices", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle clearDevices", e);
        }
    }

    private void handleRenameFingerprint(final JSONObject message) {
        try {
            final String fingerprint = message.getString("fingerprint");
            final String name = message.optString("name", "");
            setDeviceFingerprint(fingerprint, name);
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle renameFingerprint", e);
        }
    }

    /** True when {@code fingerprint} carries a still-fresh owner-published name —
     *  in which case it can't be renamed locally (mirrors
     *  OmemoActivity.ownerLockedName / DeviceFeaturesManager validity). */
    private boolean isOwnerLockedFingerprint(final String fingerprint) {
        if (fingerprint == null) return false;
        final long ts =
                service.getSharedPreferences(
                                "omemo_device_names_owner", android.content.Context.MODE_PRIVATE)
                        .getLong(fingerprint, 0L);
        final long validity = 14L * 24 * 60 * 60 * 1000;
        return ts > 0 && (System.currentTimeMillis() - ts) <= validity;
    }

    public void setDeviceFingerprint(final String fingerprint, final String name) {
        // Owner-named devices are authoritative — don't let a rename override them.
        if (isOwnerLockedFingerprint(fingerprint)) {
            return;
        }
        final android.content.SharedPreferences prefs =
                service.getSharedPreferences("omemo_device_names", android.content.Context.MODE_PRIVATE);
        if (name == null || name.isEmpty()) {
            prefs.edit().remove(fingerprint).apply();
        } else {
            prefs.edit().putString(fingerprint, name).apply();
        }
        service.updateAccountUi();
        broadcastFingerprintUpdate(fingerprint);
        // Push the change to PEP per policy: our current device → full row;
        // our other device → clear-only (a non-empty name is ignored, mirroring
        // EditAccountActivity); a contact's fingerprint → no-op.
        pushOwnDeviceNameChange(fingerprint, name);
    }

    /** Propagate a name change for one of our own OMEMO devices via
     *  {@link DeviceFeaturesManager#publishOwnDeviceName}. Self-guards on the
     *  manager side, so it's safe to call for any fingerprint. */
    private void pushOwnDeviceNameChange(final String fingerprint, final String name) {
        if (fingerprint == null) return;
        try {
            for (final var account : service.getAccounts()) {
                final var connection = account.getXmppConnection();
                if (connection == null) continue;
                connection
                        .getManager(
                                eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class)
                        .publishOwnDeviceName(fingerprint, name);
            }
        } catch (final Exception ignored) {
        }
    }

    public void broadcastFingerprintUpdate(final String fingerprint) {
        try {
            final var server = getWebSocketServer();
            if (server == null || !server.hasConnectedSessions()) return;
            final JSONObject json = new JSONObject();
            json.put("type", "fingerprintChanged");
            json.put("fingerprint", fingerprint);
            // Live-only: a derivable "re-check fingerprints" nudge. Recording it
            // just replayed a stale nudge on every reconnect; the reconnect resync
            // already re-establishes current fingerprints.
            server.broadcastLiveOnly(json,
                    eu.siacs.conversations.persistance.DatabaseBackend.getInstance(service));
        } catch (final Exception ignored) {}
    }

    private void handleUpdateContact(final JSONObject message) {
        try {
            final String convUuid = message.getString("conversation");
            final String field = message.getString("field");
            final String value = message.getString("value");

            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null) return;

                    switch (field) {
                        case "displayName":
                            if (conversation.getMode() == Conversation.MODE_SINGLE) {
                                final var contact = conversation.getContact();
                                if (contact.isSelf()) {
                                    final var acct = conversation.getAccount();
                                    acct.setDisplayName(value);
                                    service.publishDisplayName(acct);
                                    service.databaseBackend.updateAccount(acct);
                                    service.updateAccountUi();
                                } else {
                                    contact.setServerName(value);
                                    final var conn = contact.getAccount().getXmppConnection();
                                    if (conn != null) {
                                        conn.getManager(
                                                eu.siacs.conversations.xmpp.manager.RosterManager.class)
                                                .addRosterItem(contact, null);
                                    }
                                }
                                service.updateRosterUi();
                                service.updateConversationUi();
                            } else if (conversation.getMode() == Conversation.MODE_MULTI) {
                                // MUC: change room name via room config
                                final var mucConn = conversation.getAccount().getXmppConnection();
                                if (mucConn != null) {
                                    final java.util.Map<String, Object> configMap = new java.util.HashMap<>();
                                    configMap.put("muc#roomconfig_roomname", value);
                                    configMap.put("muc#roomconfig_persistentroom", true);
                                    mucConn.getManager(
                                            eu.siacs.conversations.xmpp.manager.MultiUserChatManager.class)
                                            .pushConfiguration(conversation, configMap);
                                }
                            }
                            break;
                        case "encryption":
                            final int enc = Integer.parseInt(value);
                            Log.d(TAG, "Setting encryption to " + enc + " for " + convUuid);
                            conversation.setNextEncryption(enc);
                            service.updateConversation(conversation);
                            // Force full UI refresh including toolbar icons
                            service.updateConversationUi();
                            service.updateAccountUi();
                            break;
                        case "subscription":
                            if (conversation.getMode() == Conversation.MODE_SINGLE) {
                                final var subContact = conversation.getContact();
                                if ("allow".equals(value)) {
                                    final var conn = subContact.getAccount().getXmppConnection();
                                    if (conn != null) {
                                        conn.getManager(
                                                eu.siacs.conversations.xmpp.manager.PresenceManager.class)
                                                .subscribed(subContact.getAddress().asBareJid());
                                    }
                                }
                                service.updateRosterUi();
                                service.updateConversationUi();
                            }
                            break;
                        case "sendPresence": {
                            if (conversation.getMode() != Conversation.MODE_SINGLE) break;
                            final var c = conversation.getContact();
                            final var conn = c.getAccount().getXmppConnection();
                            if (conn == null) break;
                            if ("true".equals(value)) {
                                if (c.getOption(eu.siacs.conversations.entities.Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
                                    service.stopPresenceUpdatesTo(c);
                                } else {
                                    c.setOption(eu.siacs.conversations.entities.Contact.Options.PREEMPTIVE_GRANT);
                                }
                            } else {
                                c.resetOption(eu.siacs.conversations.entities.Contact.Options.PREEMPTIVE_GRANT);
                                conn.getManager(eu.siacs.conversations.xmpp.manager.PresenceManager.class)
                                        .unsubscribed(c.getAddress().asBareJid());
                            }
                            service.updateRosterUi();
                            service.updateConversationUi();
                            break;
                        }
                        case "receivePresence": {
                            if (conversation.getMode() != Conversation.MODE_SINGLE) break;
                            final var c2 = conversation.getContact();
                            final var conn2 = c2.getAccount().getXmppConnection();
                            if (conn2 == null) break;
                            if ("true".equals(value)) {
                                conn2.getManager(eu.siacs.conversations.xmpp.manager.PresenceManager.class)
                                        .subscribe(c2.getAddress().asBareJid());
                            } else {
                                conn2.getManager(eu.siacs.conversations.xmpp.manager.PresenceManager.class)
                                        .unsubscribe(c2.getAddress().asBareJid());
                            }
                            service.updateRosterUi();
                            service.updateConversationUi();
                            break;
                        }
                        case "disableCalls": {
                            if (conversation.getMode() != Conversation.MODE_SINGLE) break;
                            final var c3 = conversation.getContact();
                            if ("true".equals(value)) {
                                c3.setOption(eu.siacs.conversations.entities.Contact.Options.DISABLE_CALLS);
                            } else {
                                c3.resetOption(eu.siacs.conversations.entities.Contact.Options.DISABLE_CALLS);
                            }
                            final var conn3 = c3.getAccount().getXmppConnection();
                            if (conn3 != null) {
                                conn3.getManager(eu.siacs.conversations.xmpp.manager
                                        .RosterManager.class).writeToDatabaseAsync();
                            }
                            // updateRosterUi() pushes a fresh rosterChanged
                            // event to ALL connected web sessions, which is
                            // what the JS handler listens for.
                            service.updateRosterUi();
                            service.updateConversationUi();
                            break;
                        }
                        case "disablePingVibrate": {
                            if (conversation.getMode() != Conversation.MODE_SINGLE) break;
                            final var cp = conversation.getContact();
                            if ("true".equals(value)) {
                                cp.setOption(eu.siacs.conversations.entities.Contact.Options
                                        .DISABLE_PING_VIBRATE);
                            } else {
                                cp.resetOption(eu.siacs.conversations.entities.Contact.Options
                                        .DISABLE_PING_VIBRATE);
                            }
                            final var connp = cp.getAccount().getXmppConnection();
                            if (connp != null) {
                                connp.getManager(eu.siacs.conversations.xmpp.manager
                                        .RosterManager.class).writeToDatabaseAsync();
                            }
                            service.updateRosterUi();
                            service.updateConversationUi();
                            break;
                        }
                        case "statusMessage": {
                            if (conversation.getMode() != Conversation.MODE_SINGLE) break;
                            final var contact = conversation.getContact();
                            if (!contact.isSelf()) break;
                            final var acct = conversation.getAccount();
                            acct.setPresenceStatusMessage(value);
                            service.databaseBackend.updateAccount(acct);
                            final var conn = acct.getXmppConnection();
                            if (conn != null) {
                                conn.getManager(eu.siacs.conversations.xmpp.manager.PresenceManager.class).available();
                            }
                            service.updateAccountUi();
                            break;
                        }
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to update contact", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle updateContact", e);
        }
    }

    /** Web → phone: set/clear the disappearing-messages timer for a 1:1 chat.
     *  Mirrors the Android UI — updates the conversation, tells the peer, and
     *  relays the change back to all companions so every client's chip/toggle
     *  stays in sync. */
    private void handleSetEphemeralTimer(final JSONObject message) {
        try {
            final String convUuid = message.getString("conversation");
            final int timer = message.optInt("timer", 0);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null
                            || conversation.getMode() != Conversation.MODE_SINGLE) {
                        return;
                    }
                    if (conversation.setEphemeralTimer(timer)) {
                        service.updateConversation(conversation);
                        if (timer > 0) {
                            service.sendEphemeralImplicitNegotiation(conversation, timer);
                        } else {
                            service.sendEphemeralIWantOut(conversation);
                        }
                        service.updateConversationUi();
                        service.relayConversationUpdateToCompanion();
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to apply ephemeral timer", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle setEphemeralTimer", e);
        }
    }

    // --- Search ---

    private void handleSearch(
            final CompanionTransport socket, final String sessionId, final JSONObject message) {
        try {
            final String query = message.getString("query");
            final String reqId = message.optString("reqId", null);
            final String convUuid = message.optString("conversation", null);
            final var terms = eu.siacs.conversations.utils.FtsUtils.parse(query);
            service.search(terms, convUuid, (term, results) -> runWithWakeLock("search", () -> {
                final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                final byte[] sessionKey = session == null ? null : session.getSessionKey();
                try {
                    final JSONArray resultsJson = new JSONArray();
                    // Return the SAME set Android's own search shows (already
                    // capped to Config.MAX_SEARCH_RESULTS=300 most-recent by the
                    // SQL LIMIT). A previous 50-cap here truncated to the OLDEST
                    // 50 (the result list is built oldest→newest), so a global
                    // search dropped recent matches and whole conversations —
                    // e.g. a group whose mention is newer than the oldest 50.
                    for (final Message msg : results) {
                        final JSONObject r = new JSONObject();
                        r.put("uuid", msg.getUuid());
                        r.put("body", msg.getBody());
                        r.put("timestamp", msg.getTimeSent());
                        r.put("status", msg.getStatus());
                        r.put("conversationUuid", msg.getConversation().getUuid());
                        // Resolve the title from the Conversational (not just
                        // Conversation): search results for chats NOT loaded in
                        // memory come back as a StubConversation, which used to
                        // yield an empty name → the web showed the raw UUID. The
                        // roster contact (works for stubs) gives the same name
                        // Android shows; group falls back to the bare JID.
                        final var conv = msg.getConversation();
                        final String convName;
                        if (conv.getMode() == Conversation.MODE_SINGLE) {
                            final var contact = conv.getContact();
                            convName = contact != null
                                    ? contact.getDisplayName()
                                    : conv.getAddress().asBareJid().toString();
                        } else if (conv instanceof Conversation c) {
                            convName = c.getName().toString();
                        } else {
                            final var contact = conv.getContact();
                            convName = contact != null
                                    ? contact.getDisplayName()
                                    : conv.getAddress().asBareJid().toString();
                        }
                        r.put("conversationName", convName);
                        if (msg.getCounterpart() != null
                                && msg.getConversation() instanceof Conversation c
                                && c.getMode() == Conversation.MODE_MULTI) {
                            final String resource = msg.getCounterpart().getResource();
                            if (resource != null) r.put("senderName", resource);
                        }
                        resultsJson.put(r);
                    }
                    final JSONObject resp = new JSONObject();
                    resp.put("type", "searchResults");
                    resp.put("results", resultsJson);
                    if (reqId != null) resp.put("reqId", reqId);
                    if (sessionKey != null && socket.isOpen()) {
                        getWebSocketServer().sendEncrypted(socket, resp, sessionKey);
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to send search results", e);
                    sendErrorResponse(socket, sessionKey, reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle search", e);
        }
    }

    // --- Subject ---

    private void handleSetSubject(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String subject = json.getString("subject");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                final var conn = conversation.getAccount().getXmppConnection();
                if (conn != null) {
                    conn.getManager(
                            eu.siacs.conversations.xmpp.manager.MultiUserChatManager.class)
                            .setSubject(conversation, subject);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to set subject", e);
        }
    }

    private void handleDownloadFile(final CompanionTransport socket, final String sessionId,
                                    final JSONObject json) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        try {
            final String msgUuid = json.getString("messageId");
            final String convUuid = json.optString("conversation", null);
            final String reqId = json.optString("reqId", null);
            Log.d(TAG, "downloadFile request: msg=" + msgUuid + " conv=" + convUuid);
            final String step = json.optString("step", "check");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("downloadFile", () -> {
                final Message message = findMessageByUuid(msgUuid, convUuid);
                if (message == null) {
                    Log.w(TAG, "downloadFile: message not found " + msgUuid);
                    sendDownloadResponse(socket, session, reqId, "error", null, "Message not found");
                    return;
                }

                if ("download".equals(step)) {
                    // If file already exists, skip download
                    final java.io.File dlFile = service.getFileBackend().getFile(message);
                    if (dlFile.exists()) {
                        sendDownloadResponse(socket, session, reqId, "downloading", null, null);
                        return;
                    }
                    // Start or resume download
                    final var existing = message.getTransferable();
                    if (existing != null) {
                        // Existing transferable (from check step) — just start it
                        existing.start();
                    } else {
                        final var httpManager = service.getHttpConnectionManager();
                        if (httpManager != null) {
                            httpManager.createNewDownloadConnection(message, true);
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                    .postDelayed(() -> {
                                        final var t = message.getTransferable();
                                        if (t != null) t.start();
                                    }, 500);
                        }
                    }
                    sendDownloadResponse(socket, session, reqId, "downloading", null, null);
                } else {
                    // Check: report file size and type separately.
                    // If file already downloaded, just return existing info.
                    final java.io.File existingFile = service.getFileBackend().getFile(message);
                    if (existingFile.exists()) {
                        final long existingSize = existingFile.length();
                        final String desc = getFileDescription(message);
                        final String sizeStr = existingSize > 0 ? formatFileSize(existingSize) : null;
                        final String label = sizeStr != null ? sizeStr + " " + desc : desc;
                        sendDownloadResponse(socket, session, reqId, "offer",
                                label, null, sizeStr, desc, existingSize);
                        return;
                    }
                    final var fp = message.getFileParams();
                    final long size = fp != null && fp.size != null ? fp.size : -1;
                    if (size <= 0) {
                        // Trigger size check only — don't create download connection
                        // for already-downloaded files (init() resets file paths)
                        final var transferable = message.getTransferable();
                        if (transferable != null) {
                            // Existing transferable already checking
                        } else {
                            final var httpManager = service.getHttpConnectionManager();
                            if (httpManager != null) {
                                httpManager.createNewDownloadConnection(message, false);
                            }
                        }
                        // Poll for size check completion (up to 10s)
                        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                        final Runnable[] pollCheck = new Runnable[1];
                        final int[] pollCount = {0};
                        pollCheck[0] = () -> {
                            pollCount[0]++;
                            final var fp2 = message.getFileParams();
                            final long size2 = fp2 != null && fp2.size != null ? fp2.size : -1;
                            if (size2 > 0 || pollCount[0] >= 10) {
                                final String desc2 = getFileDescription(message);
                                final String sizeStr2 = size2 > 0 ? formatFileSize(size2) : null;
                                final String label2 = sizeStr2 != null ? sizeStr2 + " " + desc2 : desc2;
                                sendDownloadResponse(socket, session, reqId, "offer",
                                        label2, null, sizeStr2, desc2, size2);
                            } else {
                                h.postDelayed(pollCheck[0], 1000);
                            }
                        };
                        h.postDelayed(pollCheck[0], 1000);
                    } else {
                        final String desc = getFileDescription(message);
                        final String sizeStr = formatFileSize(size);
                        final String label = sizeStr + " " + desc;
                        sendDownloadResponse(socket, session, reqId, "offer",
                                label, null, sizeStr, desc, size);
                    }
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle downloadFile", e);
        }
    }

    /**
     * Web companion requested the slice of messages around a specific
     * message UUID — used by jump-to-message when the search hit is
     * outside the chat's currently-loaded window. Avoids the previous
     * approach of paging MAM in batches until the target appeared.
     *
     * Returns a `messageContext` envelope: `Config.PAGE_SIZE` messages
     * centered on the target's timestamp (half before, half after). The
     * Android in-memory `Conversation.messages` list is left untouched —
     * this is a read-only slice for the web's chat view.
     */
    private void handleLoadMessagesAroundUuid(final CompanionTransport socket,
                                              final String sessionId,
                                              final JSONObject json) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        try {
            final String convUuid = json.getString("conversation");
            final String targetUuid = json.getString("messageUuid");
            final String reqId = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    final JSONObject resp = new JSONObject();
                    resp.put("type", "messageContext");
                    resp.put("conversation", convUuid);
                    resp.put("targetUuid", targetUuid);
                    if (reqId != null) resp.put("reqId", reqId);
                    Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null) {
                        conversation = service.findConversationByUuidReliable(convUuid);
                    }
                    if (conversation == null) {
                        resp.put("messages", new JSONArray());
                        getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
                        return;
                    }
                    // Look the target's timestamp up directly via SQL on
                    // the UUID column. The previous code went through
                    // findMessageByUuid which only walks the last 200 DB
                    // rows + in-memory list — older search hits never
                    // resolved, so jump-to-message silently bailed for
                    // anything older than that window.
                    final long targetTs = getDatabase().getMessageTimestampByUuid(
                            convUuid, targetUuid);
                    if (targetTs <= 0) {
                        resp.put("messages", new JSONArray());
                        getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
                        return;
                    }
                    final var slice = getDatabase().getMessagesAround(
                            conversation,
                            eu.siacs.conversations.Config.PAGE_SIZE,
                            targetTs);
                    final JSONArray messagesJson = new JSONArray();
                    for (final Message msg : slice) {
                        if (shouldHideFromCompanion(msg)) continue;
                        messagesJson.put(messageToJson(msg));
                    }
                    resp.put("messages", messagesJson);
                    getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to build messageContext", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle loadMessagesAroundUuid", e);
        }
    }

    private void handleLoadMoreMessages(final CompanionTransport socket, final String sessionId,
                                        final JSONObject json) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        try {
            final String convUuid = json.getString("conversation");
            final long before = json.optLong("before", -1);
            final String reqId = json.optString("reqId", null);
            // Respond immediately with whatever DB has, then trigger MAM in background.
            sendMessageHistory(socket, session, reqId, convUuid, before);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null) return;
                // Reset lastClearHistory to unblock MAM queries — same as
                // Android's "Load more messages" button in MessageAdapter
                if (conversation.getLastClearHistory().getTimestamp() != 0) {
                    conversation.setLastClearHistory(0, null);
                    service.updateConversation(conversation);
                }
                conversation.setHasMessagesLeftOnServer(true);
                conversation.setFirstMamReference(null);
                long timestamp = conversation.getLastMessageTransmitted().getTimestamp();
                if (timestamp == 0) timestamp = System.currentTimeMillis();
                if (before > 0) timestamp = before;
                service.loadMoreMessages(conversation, timestamp,
                        new XmppConnectionService.OnMoreMessagesLoaded() {
                            @Override
                            public void onMoreMessagesLoaded(final int count,
                                                             final Conversation c) {
                                // Messages loaded into conversation — push to web
                                if (count > 0) {
                                    service.updateConversationUi();
                                }
                            }

                            @Override
                            public void informUser(final int resId) {
                                // MAM query started — results arrive via push
                            }
                        });
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle loadMoreMessages", e);
        }
    }

    private void handleThumbnailRequest(final CompanionTransport socket, final String sessionId,
                                        final JSONObject json) {
        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
        if (session == null || !session.isActive()) return;
        try {
            final String msgUuid = json.getString("messageId");
            final String convUuid = json.optString("conversation", null);
            final String reqId = json.optString("reqId", null);
            // Resolve + decode on mediaExecutor. getThumbnail is a file/CPU decode
            // that's internally synchronized (THUMBNAIL_LOCK) and already runs
            // off-main via the delta path — no reason to jam it onto the UI thread.
            // Only PdfRenderer needs the main looper, so that one branch hops.
            mediaExecutor.execute(() -> runWithWakeLock("thumbnail", () -> {
                try {
                    final Message msg = findMessageByUuid(msgUuid, convUuid);
                    final java.io.File file = msg != null ? service.getFileBackend().getFile(msg) : null;
                    if (msg == null || file == null || !file.exists()) {
                        final JSONObject empty = new JSONObject();
                        empty.put("type", "thumbnail");
                        if (reqId != null) empty.put("reqId", reqId);
                        getWebSocketServer().sendEncrypted(socket, empty, session.getSessionKey());
                        return;
                    }
                    final String mime = msg.getMimeType();
                    if ("application/pdf".equals(mime)) {
                        // PdfRenderer must run on the main looper on some devices.
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                                runWithWakeLock("thumbnailPdf", () -> {
                                    try {
                                        final JSONObject resp = new JSONObject();
                                        resp.put("type", "thumbnail");
                                        resp.put("messageId", msgUuid);
                                        if (reqId != null) resp.put("reqId", reqId);
                                        generatePdfThumbnail(file, resp);
                                        getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
                                    } catch (final Exception e) {
                                        Log.w(TAG, "Failed to generate PDF thumbnail", e);
                                        sendErrorResponse(socket, session.getSessionKey(), reqId, e.getMessage());
                                    }
                                }));
                        return;
                    }
                    final JSONObject resp = new JSONObject();
                    resp.put("type", "thumbnail");
                    resp.put("messageId", msgUuid);
                    if (reqId != null) resp.put("reqId", reqId);
                    if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                        try {
                            final android.graphics.Bitmap thumb =
                                    service.getFileBackend().getThumbnail(msg, 400, false);
                            if (thumb != null) {
                                final var baos = new java.io.ByteArrayOutputStream();
                                thumb.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos);
                                resp.put("thumbnail", android.util.Base64.encodeToString(
                                        baos.toByteArray(), android.util.Base64.NO_WRAP));
                            }
                        } catch (final Exception ignored) {}
                    }
                    getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to generate thumbnail", e);
                    sendErrorResponse(socket, session.getSessionKey(), reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle thumbnail request", e);
        }
    }

    // Cache rendered PDF first-page thumbnails (keyed by path+mtime+size) so a
    // reaction / read-marker / status change on a PDF message doesn't re-render
    // the whole page + JPEG + base64 every time. Value = [base64, width, height].
    private static final android.util.LruCache<String, String[]> pdfThumbCache =
            new android.util.LruCache<>(64);

    private void generatePdfThumbnail(final java.io.File pdfFile, final JSONObject json) {
        final String cacheKey =
                pdfFile.getAbsolutePath() + ':' + pdfFile.lastModified() + ':' + pdfFile.length();
        final String[] cached = pdfThumbCache.get(cacheKey);
        if (cached != null) {
            try {
                json.put("thumbnail", cached[0]);
                json.put("thumbWidth", Integer.parseInt(cached[1]));
                json.put("thumbHeight", Integer.parseInt(cached[2]));
            } catch (final Exception ignored) {}
            return;
        }
        try (final var pfd = android.os.ParcelFileDescriptor.open(pdfFile,
                     android.os.ParcelFileDescriptor.MODE_READ_ONLY);
             final var renderer = new android.graphics.pdf.PdfRenderer(pfd)) {
            if (renderer.getPageCount() > 0) {
                final var page = renderer.openPage(0);
                try {
                    final int w = page.getWidth();
                    final int h = page.getHeight();
                    final float scale = Math.min(400f / w, 400f / h);
                    final int sw = Math.round(w * scale);
                    final int sh = Math.round(h * scale);
                    final android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                            sw, sh, android.graphics.Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(android.graphics.Color.WHITE);
                    page.render(bmp, null, null,
                            android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    final var baos = new java.io.ByteArrayOutputStream();
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, baos);
                    final String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                    json.put("thumbnail", b64);
                    json.put("thumbWidth", sw);
                    json.put("thumbHeight", sh);
                    pdfThumbCache.put(cacheKey,
                            new String[]{ b64, Integer.toString(sw), Integer.toString(sh) });
                    bmp.recycle();
                } finally {
                    page.close();
                }
            }
        } catch (final Exception ignored) {}
    }

    private void sendEmptyMessages(final CompanionTransport socket, final CompanionSession session,
                                   final String reqId) {
        try {
            final JSONObject resp = new JSONObject();
            resp.put("messages", new JSONArray());
            if (reqId != null) resp.put("reqId", reqId);
            getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
        } catch (final Exception ignored) {}
    }

    private void sendMessageHistory(final CompanionTransport socket, final CompanionSession session,
                                    final String reqId, final String convUuid, final long before) {
        try {
            final JSONObject resp = buildMessageHistoryJson(convUuid, 50, before);
            if (reqId != null) resp.put("reqId", reqId);
            getWebSocketServer().sendEncryptedMaybeCompressed(socket, resp, session.getSessionKey(), session.isInflateCapable());
        } catch (final Exception e) {
            Log.w(TAG, "sendMessageHistory failed", e);
            sendEmptyMessages(socket, session, reqId);
        }
    }

    private void sendDownloadResponse(final CompanionTransport socket, final CompanionSession session,
                                      final String reqId, final String status, final String label,
                                      final String error) {
        sendDownloadResponse(socket, session, reqId, status, label, error, null, null);
    }

    private void sendDownloadResponse(final CompanionTransport socket, final CompanionSession session,
                                      final String reqId, final String status, final String label,
                                      final String error, final String fileSize, final String fileType) {
        sendDownloadResponse(socket, session, reqId, status, label, error, fileSize, fileType, -1);
    }

    private void sendDownloadResponse(final CompanionTransport socket, final CompanionSession session,
                                      final String reqId, final String status, final String label,
                                      final String error, final String fileSize, final String fileType,
                                      final long fileSizeBytes) {
        try {
            final JSONObject resp = new JSONObject();
            resp.put("type", "downloadStatus");
            resp.put("status", status);
            if (label != null) resp.put("label", label);
            if (error != null) resp.put("error", error);
            if (fileSize != null) resp.put("fileSize", fileSize);
            if (fileType != null) resp.put("fileType", fileType);
            if (fileSizeBytes > 0) resp.put("fileSizeBytes", fileSizeBytes);
            if (reqId != null) resp.put("reqId", reqId);
            getWebSocketServer().sendEncrypted(socket, resp, session.getSessionKey());
        } catch (final Exception ignored) {}
    }

    private String getFileDescription(final Message message) {
        return UIHelper.getFileDescriptionString(service, message);
    }

    /**
     * Walks the MUC's members, hashes each user's avatar bitmap, caches the
     * bytes in {@code avatarBytesByHash}, and returns a map of nick (and
     * display name, when different) → SHA-1 hash. The browser feeds the
     * map into AvatarCache and lazily fetches bytes via the fetchAvatar WS
     * action. Used by both the message-history response and the
     * mucUpdate push so a join that completes after the initial history
     * fetch still ends up with avatars showing in the chat.
     */
    private JSONObject buildMemberAvatarHashes(final eu.siacs.conversations.entities.MucOptions muc) {
        final JSONObject avatarHashMap = new JSONObject();
        if (muc == null) return avatarHashMap;
        final var avatarService = service.getAvatarService();
        final java.util.Set<String> processed = new java.util.HashSet<>();
        for (final var user : muc.getUsers()) {
            final String nick = user.resource() != null ? user.resource().toString() : null;
            final String displayName = user.getDisplayName();
            if (nick == null || processed.contains(nick)) continue;
            processed.add(nick);
            try {
                // Resolve via the occupant — exactly what the native chat does
                // (AvatarWorkerTask → AvatarService.get(message) → get(user)).
                // Calling get(contact) first returned a generated letter tile for
                // members with no contact-level avatar, masking their in-room
                // avatar — a member showed an initial in the web chat while the
                // phone and group-details (which read the occupant hash) showed
                // their photo.
                final android.graphics.Bitmap bitmap = avatarService.get(user, AVATAR_SIZE, false);
                if (bitmap != null) {
                    final String hash = hashAndCacheAvatar(bitmap);
                    if (hash != null) {
                        avatarHashMap.put(nick, hash);
                        if (displayName != null && !displayName.equals(nick)) {
                            avatarHashMap.put(displayName, hash);
                        }
                    }
                }
            } catch (final Exception ignored) {}
        }
        return avatarHashMap;
    }

    private static String formatFileSize(final long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private void handleBlockContact(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final boolean reportSpam = json.optBoolean("reportSpam", false);
            final String serverMsgId = json.isNull("serverMsgId")
                    ? null : json.optString("serverMsgId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_SINGLE) return;
                final var contact = conversation.getContact();
                final var conn = conversation.getAccount().getXmppConnection();
                if (conn != null) {
                    conn.getManager(eu.siacs.conversations.xmpp.manager.BlockingManager.class)
                            .block(contact, reportSpam, serverMsgId);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to block contact", e);
        }
    }

    private void handleUnblockContact(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_SINGLE) return;
                final var contact = conversation.getContact();
                final var conn = conversation.getAccount().getXmppConnection();
                if (conn != null) {
                    conn.getManager(eu.siacs.conversations.xmpp.manager.BlockingManager.class)
                            .unblock(contact);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to unblock contact", e);
        }
    }

    private void handleAddContact(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_SINGLE) return;
                final var contact = conversation.getContact();
                // Match Android's createContact() — sets preemptive grant + asking
                service.createContact(contact);
                service.updateRosterUi();
                service.updateConversationUi();
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to add contact", e);
        }
    }

    private void handleDeleteContact(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_SINGLE) return;
                final var contact = conversation.getContact();
                service.deleteContactOnServer(contact);
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to delete contact", e);
        }
    }

    private void handleDestroyRoom(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            Log.d(TAG, "handleDestroyRoom: " + convUuid);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null) {
                    Log.w(TAG, "destroyRoom: conversation not found: " + convUuid);
                    return;
                }
                if (conversation.getMode() != Conversation.MODE_MULTI) {
                    Log.w(TAG, "destroyRoom: not a MUC: " + convUuid);
                    return;
                }
                final var future = service.destroyRoom(conversation);
                com.google.common.util.concurrent.Futures.addCallback(future,
                        new com.google.common.util.concurrent.FutureCallback<Void>() {
                            @Override
                            public void onSuccess(Void result) {
                                Log.d(TAG, "Room destroyed successfully: " + convUuid);
                            }
                            @Override
                            public void onFailure(Throwable t) {
                                Log.e(TAG, "Failed to destroy room: " + convUuid, t);
                            }
                        }, androidx.core.content.ContextCompat.getMainExecutor(service));
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to destroy room", e);
        }
    }

    private void handleChangeAffiliation(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String userJid = json.getString("jid");
            final String newAffiliation = json.getString("affiliation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                try {
                    final var jid = eu.siacs.conversations.xmpp.Jid.of(userJid);
                    final var aff = im.conversations.android.xmpp.model.muc.Affiliation.valueOf(
                            newAffiliation.toUpperCase());
                    final var conn = conversation.getAccount().getXmppConnection();
                    if (conn != null) {
                        conversation.getMucOptions().changeAffiliation(jid, aff);
                        conn.getManager(MultiUserChatManager.class)
                                .setAffiliation(conversation, aff, jid);
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to change affiliation", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle changeAffiliation", e);
        }
    }

    private void handleChangeRole(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String nick = json.getString("nick");
            final String newRole = json.getString("role");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                try {
                    final var role =
                            im.conversations.android.xmpp.model.muc.Role.valueOf(
                                    newRole.toUpperCase());
                    final var conn = conversation.getAccount().getXmppConnection();
                    if (conn != null) {
                        conn.getManager(MultiUserChatManager.class)
                                .setRole(conversation.getAddress().asBareJid(), role, nick);
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to change role", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle changeRole", e);
        }
    }

    private void handleRequestVoice(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                final var conn = conversation.getAccount().getXmppConnection();
                if (conn != null) {
                    conn.getManager(MultiUserChatManager.class).requestVoice(conversation);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle requestVoice", e);
        }
    }

    private void handleApproveVoiceRequest(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String nick = json.getString("nick");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                final var muc = conversation.getMucOptions();
                final var request = muc == null ? null : muc.getVoiceRequest(nick);
                final var conn = conversation.getAccount().getXmppConnection();
                if (request != null && conn != null) {
                    conn.getManager(MultiUserChatManager.class)
                            .approveVoiceRequest(conversation, request);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle approveVoiceRequest", e);
        }
    }

    private void handleDeclineVoiceRequest(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String nick = json.getString("nick");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                final var muc = conversation.getMucOptions();
                // Local dismiss only (mirrors Android); relay so both views update.
                if (muc != null && muc.removeVoiceRequest(nick)) {
                    service.updateConversationUi();
                    service.relayMucUpdateToCompanion(conversation);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle declineVoiceRequest", e);
        }
    }

    private void handleRemoveFromRoom(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String userJid = json.getString("jid");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                try {
                    final var jid = eu.siacs.conversations.xmpp.Jid.of(userJid);
                    final var conn = conversation.getAccount().getXmppConnection();
                    if (conn != null) {
                        // Set affiliation to OUTCAST (ban)
                        conn.getManager(MultiUserChatManager.class)
                                .setAffiliation(conversation,
                                        im.conversations.android.xmpp.model.muc.Affiliation.OUTCAST, jid);
                    }
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to remove from room", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle removeFromRoom", e);
        }
    }

    private void handleSendPrivateMessage(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String body = json.getString("body");
            final String counterpartStr = json.getString("counterpart");
            final String reqId = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("sendPrivateMessage", () -> {
                final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                final byte[] sessionKey = session == null ? null : session.getSessionKey();
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) {
                        sendErrorResponse(socket, sessionKey, reqId, "Conversation not found");
                        return;
                    }
                    final var counterpart = eu.siacs.conversations.xmpp.Jid.of(counterpartStr);
                    // Trust-keys gate (mirrors handleSendMessage). Run BEFORE
                    // setNextCounterpart so a gated return doesn't leave the
                    // room parked in private-message mode.
                    if (conversation.getNextEncryption() == Message.ENCRYPTION_AXOLOTL) {
                        ensureOmemoSessionsForCompanion(conversation);
                        if (shouldGateTrustKeys(socket, sessionId, reqId, conversation)) {
                            return;
                        }
                    }
                    conversation.setNextCounterpart(counterpart);
                    final int encryption = conversation.getNextEncryption();
                    final Message message = new Message(conversation, body, encryption);
                    Message.configurePrivateMessage(message, counterpart);
                    companionSentMessages.put(message.getUuid(), sessionId);
                    service.sendMessage(message);
                    conversation.setNextCounterpart(null);
                    if (sessionKey != null && socket.isOpen()) {
                        final JSONObject ack = new JSONObject();
                        ack.put("ok", true);
                        ack.put("messageUuid", message.getUuid());
                        if (reqId != null) ack.put("reqId", reqId);
                        getWebSocketServer().sendEncrypted(socket, ack, sessionKey);
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to send private message", e);
                    sendErrorResponse(socket, sessionKey, reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle sendPrivateMessage", e);
        }
    }

    private void handleChangeNick(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String newNick = json.getString("nick");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                final var conn = conversation.getAccount().getXmppConnection();
                if (conn != null) {
                    conn.getManager(MultiUserChatManager.class)
                            .changeUsername(conversation, newNick);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to change nick", e);
        }
    }

    private void handleCreatePrivateGroup(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String accountJid = json.getString("account");
            final String name = json.optString("name", "");
            final JSONArray participantsJson = json.optJSONArray("participants");
            final String reqId = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("createPrivateGroup", () -> {
                final CompanionSession sess0 = getWebSocketServer().getCachedSession(sessionId);
                final byte[] keyOuter = sess0 == null ? null : sess0.getSessionKey();
                try {
                    Account account = null;
                    for (final var a : service.getAccounts()) {
                        if (a.getJid().asBareJid().toString().equals(accountJid)) { account = a; break; }
                    }
                    if (account == null) {
                        sendErrorResponse(socket, keyOuter, reqId, "Account not found");
                        return;
                    }
                    final java.util.List<eu.siacs.conversations.xmpp.Jid> participants = new java.util.ArrayList<>();
                    if (participantsJson != null) {
                        for (int i = 0; i < participantsJson.length(); i++) {
                            participants.add(eu.siacs.conversations.xmpp.Jid.of(participantsJson.getString(i)));
                        }
                    }
                    final var future = service.createAdhocConference(account, name, participants);
                    com.google.common.util.concurrent.Futures.addCallback(future,
                        new com.google.common.util.concurrent.FutureCallback<Conversation>() {
                            @Override public void onSuccess(final Conversation conversation) {
                                runWithWakeLock("createPrivateGroupCb", () -> {
                                    try {
                                        final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                                        if (session != null && socket.isOpen()) {
                                            final JSONObject result = new JSONObject();
                                            result.put("ok", true);
                                            result.put("uuid", conversation.getUuid());
                                            result.put("jid", conversation.getAddress().asBareJid().toString());
                                            result.put("name", conversation.getName().toString());
                                            result.put("mode", 1);
                                            if (reqId != null) result.put("reqId", reqId);
                                            getWebSocketServer().sendEncrypted(socket, result, session.getSessionKey());
                                        }
                                    } catch (final Exception ignored) {}
                                });
                            }
                            @Override public void onFailure(final Throwable t) {
                                Log.e(TAG, "Failed to create private group", t);
                                final var s2 = getWebSocketServer().getCachedSession(sessionId);
                                if (s2 != null) sendErrorResponse(socket, s2.getSessionKey(),
                                        reqId, t.getMessage());
                            }
                        }, androidx.core.content.ContextCompat.getMainExecutor(context));
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to create private group", e);
                    sendErrorResponse(socket, keyOuter, reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle createPrivateGroup", e);
        }
    }

    private void handleCreatePublicChannel(
            final CompanionTransport socket, final String sessionId, final JSONObject json) {
        try {
            final String accountJid = json.getString("account");
            final String name = json.getString("name");
            final String jid = json.getString("jid");
            final String reqId = json.optString("reqId", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    runWithWakeLock("createPublicChannel", () -> {
                final CompanionSession sess0 = getWebSocketServer().getCachedSession(sessionId);
                final byte[] keyOuter = sess0 == null ? null : sess0.getSessionKey();
                try {
                    Account account = null;
                    for (final var a : service.getAccounts()) {
                        if (a.getJid().asBareJid().toString().equals(accountJid)) { account = a; break; }
                    }
                    if (account == null) {
                        sendErrorResponse(socket, keyOuter, reqId, "Account not found");
                        return;
                    }
                    final var address = eu.siacs.conversations.xmpp.Jid.of(jid);
                    final var conn = account.getXmppConnection();
                    if (conn != null) {
                        final var future = conn.getManager(MultiUserChatManager.class)
                                .createPublicChannel(address, name);
                        com.google.common.util.concurrent.Futures.addCallback(future,
                            new com.google.common.util.concurrent.FutureCallback<Conversation>() {
                                @Override public void onSuccess(final Conversation conversation) {
                                    runWithWakeLock("createPublicChannelCb", () -> {
                                        try {
                                            final CompanionSession session = getWebSocketServer().getCachedSession(sessionId);
                                            if (session != null && socket.isOpen()) {
                                                final JSONObject result = new JSONObject();
                                                result.put("ok", true);
                                                result.put("uuid", conversation.getUuid());
                                                result.put("jid", conversation.getAddress().asBareJid().toString());
                                                result.put("name", name);
                                                result.put("mode", 1);
                                                if (reqId != null) result.put("reqId", reqId);
                                                getWebSocketServer().sendEncrypted(socket, result, session.getSessionKey());
                                            }
                                        } catch (final Exception ignored) {}
                                    });
                                }
                                @Override public void onFailure(final Throwable t) {
                                    Log.e(TAG, "Failed to create public channel", t);
                                    final var s2 = getWebSocketServer().getCachedSession(sessionId);
                                    if (s2 != null) sendErrorResponse(socket, s2.getSessionKey(),
                                            reqId, t.getMessage());
                                }
                            }, androidx.core.content.ContextCompat.getMainExecutor(context));
                    } else {
                        sendErrorResponse(socket, keyOuter, reqId, "Account not connected");
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to create public channel", e);
                    sendErrorResponse(socket, keyOuter, reqId, e.getMessage());
                }
            }));
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle createPublicChannel", e);
        }
    }

    private void handleDeleteBookmark(final JSONObject json) {
        try {
            final String jid = json.getString("jid");
            final String accountJid = json.getString("account");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                for (final var account : service.getAccounts()) {
                    if (!account.isEnabled()) continue;
                    if (!account.getJid().asBareJid().toString().equals(accountJid)) continue;
                    final var conn = account.getXmppConnection();
                    if (conn == null) continue;
                    final var bmManager = conn.getManager(
                            eu.siacs.conversations.xmpp.manager.BookmarkManager.class);
                    final var address = eu.siacs.conversations.xmpp.Jid.of(jid);
                    final var bookmark = bmManager.getBookmark(address.asBareJid());
                    if (bookmark != null) {
                        service.deleteBookmark(account, bookmark);
                    }
                    break;
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to delete bookmark", e);
        }
    }

    private void handleInviteToGroup(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String contactJid = json.getString("jid");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                try {
                    final var jid = eu.siacs.conversations.xmpp.Jid.of(contactJid);
                    service.invite(conversation, jid);
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to invite " + contactJid, e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle invite", e);
        }
    }

    private void handleClearHistory(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final boolean archive = json.optBoolean("archive", false);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    service.clearConversationHistory(conversation);
                    service.updateConversationUi();
                    if (archive) {
                        service.archiveConversation(conversation);
                    }
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to clear history", e);
        }
    }

    private void handleJoinMuc(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final String password = json.optString("password", null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null) return;
                if (password != null && !password.isEmpty()) {
                    // Persists the password and triggers a rejoin via
                    // MultiUserChatManager.setPassword(...).
                    service.providePasswordForMuc(conversation, password);
                } else {
                    service.joinMuc(conversation);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to join MUC", e);
        }
    }

    private void handleArchiveConversation(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    service.archiveConversation(conversation);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to archive conversation", e);
        }
    }

    private void handleDeleteConversation(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    service.clearConversationHistory(conversation);
                    service.archiveConversation(conversation);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to delete conversation", e);
        }
    }

    private void handleMuteConversation(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            // duration > 0: milliseconds from now to mute for.
            // duration == -1 (or missing/0): until further notice
            // (Long.MAX_VALUE, same sentinel the Android UI uses). The
            // handler used to ignore this and always pin Long.MAX_VALUE,
            // collapsing every "30 minutes / 1 hour / …" choice into a
            // forever-mute; honouring the requested duration matches
            // the per-chat Disable-notifications dialog.
            final long duration = json.optLong("duration", -1);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    final long till = (duration > 0)
                            ? System.currentTimeMillis() + duration
                            : Long.MAX_VALUE;
                    conversation.setMutedTill(till);
                    service.updateConversation(conversation);
                    service.updateConversationUi();
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to mute conversation", e);
        }
    }

    private void handleUnmuteConversation(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    conversation.setMutedTill(0);
                    service.updateConversation(conversation);
                    service.updateConversationUi();
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to unmute conversation", e);
        }
    }

    private void handleSetRoomConfig(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final org.json.JSONObject opts = json.getJSONObject("options");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    final Conversation conversation = service.findConversationByUuid(convUuid);
                    if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                    final var connection = conversation.getAccount().getXmppConnection();
                    if (connection == null) return;
                    final java.util.Map<String, Object> configMap = new java.util.HashMap<>();
                    final var keys = opts.keys();
                    while (keys.hasNext()) {
                        final String key = keys.next();
                        final Object val = opts.get(key);
                        if (val instanceof Boolean) {
                            configMap.put(key, val);
                        } else {
                            configMap.put(key, val.toString());
                        }
                    }
                    configMap.put("muc#roomconfig_persistentroom", true);
                    connection.getManager(
                            eu.siacs.conversations.xmpp.manager.MultiUserChatManager.class)
                            .pushConfiguration(conversation, configMap);
                } catch (final Exception e) {
                    Log.w(TAG, "Failed to push room config", e);
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to handle setRoomConfig", e);
        }
    }

    private void handleSetAlwaysNotify(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            final boolean always = json.getBoolean("always");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    conversation.setAttribute(Conversation.ATTRIBUTE_ALWAYS_NOTIFY, String.valueOf(always));
                    service.updateConversation(conversation);
                    service.updateConversationUi();
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to set always notify", e);
        }
    }

    private void handleTogglePinned(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation != null) {
                    final boolean current = conversation.getBooleanAttribute(
                            Conversation.ATTRIBUTE_PINNED_ON_TOP, false);
                    conversation.setAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, !current);
                    service.updateConversation(conversation);
                    // Drive the Android list reorder AND the debounced
                    // companion conversationUpdate push (other linked web
                    // sessions), matching the mute/unmute handlers above.
                    service.updateConversationUi();
                }
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to toggle pinned", e);
        }
    }

    private void handleAcceptNonAnonymous(final JSONObject json) {
        try {
            final String convUuid = json.getString("conversation");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final Conversation conversation = service.findConversationByUuid(convUuid);
                if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) return;
                conversation.setAttribute("accept_non_anonymous", true);
                service.updateConversation(conversation);
                service.joinMuc(conversation);
            });
        } catch (final Exception e) {
            Log.w(TAG, "Failed to accept non-anonymous", e);
        }
    }

    // --- OMEMO ---


    // --- Avatars ---

    // Caches the conversation avatar base64 by a STABLE key (content hash for a
    // real avatar, jid+name for a generated tile) so it survives AvatarService
    // bitmap-cache evictions — frequent on budget phones, and otherwise forcing a
    // full re-render + re-encode of every conv avatar (~350ms per conv-list build,
    // the intermittent spike). The bitmap-identity memo in bitmapToBase64 can't
    // help: a re-render produces a new bitmap identity. Bounded for memory.
    private static final android.util.LruCache<String, String> avatarBase64ByKey =
            new android.util.LruCache<>(96);

    private String getAvatarBase64(final Conversation conversation) {
        try {
            final String key = avatarCacheKey(conversation);
            if (key != null) {
                final String cached = avatarBase64ByKey.get(key);
                if (cached != null) return cached;
            }
            final var bitmap = service.getAvatarService().get(conversation, AVATAR_SIZE, false);
            if (bitmap == null) return null;
            final String b64 = bitmapToBase64(bitmap);
            if (key != null && b64 != null) avatarBase64ByKey.put(key, b64);
            return b64;
        } catch (final Exception e) {
            return null;
        }
    }

    /** Stable cache key for a conversation's avatar — independent of the
     *  AvatarService bitmap instance. Real avatar: its content hash (globally
     *  unique, shared across convs). Tile (no hash): jid + name, the only inputs
     *  to the tile and its colour seed, so the key changes iff the tile does. */
    private String avatarCacheKey(final Conversation c) {
        try {
            if (c.getMode() == Conversation.MODE_SINGLE) {
                final var contact = c.getContact();
                if (contact == null) return null;
                final String h = contact.getAvatar();
                return h != null ? "h#" + h
                        : "t#" + contact.getAddress().asBareJid() + "#" + contact.getDisplayName();
            }
            final String h = c.getMucOptions().getAvatar();
            return h != null ? "h#" + h
                    : "t#" + c.getAddress().asBareJid() + "#" + c.getName();
        } catch (final Exception e) {
            return null;
        }
    }

    // --- Private helpers ---

    private byte[] deriveSessionKey(
            final X25519PrivateKeyParameters privateKey,
            final X25519PublicKeyParameters publicKey) {
        // X25519 ECDH → shared secret
        final X25519Agreement agreement = new X25519Agreement();
        agreement.init(privateKey);
        final byte[] sharedSecret = new byte[agreement.getAgreementSize()];
        agreement.calculateAgreement(publicKey, sharedSecret, 0);
        // HSalsa20 key derivation — matches nacl.box.before()
        return eu.siacs.conversations.crypto.NaClCrypto.boxBefore(sharedSecret);
    }

    /**
     * Delta sync — returns the conversation list plus per-conversation message
     * deltas computed from `lastKnown.{convUuid}.msgTs`. The web uses this on
     * (re)connect so it only has to download messages it doesn't already have.
     *
     * Metadata (MUC avatars, presence, member count, etc) is intentionally NOT
     * bundled here — it's fetched lazily when a conversation is opened so the
     * initial delta payload stays small.
     */
    private JSONObject buildDeltaJson(final JSONObject lastKnown) throws JSONException {
        return buildDeltaJson(lastKnown, null);
    }

    private JSONObject buildDeltaJson(final JSONObject lastKnown, final JSONObject knownSigs)
            throws JSONException {
        final JSONObject result = new JSONObject();
        result.put("type", "delta");
        result.put("serverTimestamp", System.currentTimeMillis());
        // Conversation list rides the same sig-delta machinery as the
        // dedicated "conversations" sync: with knownSigs only changed rows
        // (plus removed[]) ship and the per-row avatar work runs only for
        // those — a caught-up reconnect's delta used to re-send every row.
        // No/empty knownSigs (fresh pair, old bundle) → full list, unchanged.
        final JSONObject convPayload = buildConversationListJson(knownSigs);
        result.put("conversations", convPayload.getJSONArray("conversations"));
        if (convPayload.optBoolean("sigDelta", false)) {
            result.put("sigDelta", true);
            result.put("removed", convPayload.getJSONArray("removed"));
        }
        // Per-conversation message delta
        final JSONObject messagesPerConv = new JSONObject();
        final int PER_CONV_LIMIT = 20;
        // A COLD first sync (no lastKnown) would otherwise build a 20-msg starter
        // for EVERY conversation — O(total convs) in build time, wire bytes and
        // web IndexedDB, the dominant first-paint cost on heavy accounts. Cap the
        // cold starter to the most-recent COLD_STARTER_CONVS convs: the sidebar
        // already has lastMessage, openConversation fetches authoritatively on
        // open, and _prefetchTopChats backfills the top chats. Warm/incremental
        // deltas (lastKnown present) keep the full per-conv pass — it's cheap
        // (usually 0 rows via getMessagesNewerThan) and stays fully incremental.
        final boolean coldSync = (lastKnown == null || lastKnown.length() == 0);
        final int COLD_STARTER_CONVS = 30;
        List<Conversation> convs = service.getConversations();
        if (coldSync) {
            // Most-recent first (Conversation.compareTo) so the starters go to the
            // conversations the user is most likely to open first.
            convs = new java.util.ArrayList<>(convs);
            java.util.Collections.sort(convs);
        }
        boolean coldStarterCapped = false;
        int coldStarters = 0;
        for (final Conversation c : convs) {
            if (!c.getAccount().isEnabled()) continue;
            final String uuid = c.getUuid();
            long since = 0;
            if (lastKnown != null) {
                // Documented shape is {msgTs: ts}, but web bundles up to v354
                // sent flat numbers (which optJSONObject silently nulled,
                // degrading every warm delta into a cold sync). Accept both —
                // bundle and APK can version-skew.
                final Object known = lastKnown.opt(uuid);
                if (known instanceof JSONObject) {
                    since = ((JSONObject) known).optLong("msgTs", 0);
                } else if (known instanceof Number) {
                    since = ((Number) known).longValue();
                }
            }
            // Cold sync: once the top-N recent starters are emitted, skip the rest;
            // they load on open (the web is told via coldStarterCapped so it does
            // NOT treat an absent conv as empty).
            if (coldSync && since == 0 && coldStarters >= COLD_STARTER_CONVS) {
                coldStarterCapped = true;
                continue;
            }
            // Known conv (since > 0): pull ONLY the messages newer than its last
            // known timestamp straight from SQLite (usually zero rows) instead of
            // materializing the latest 50 just to discard them in Java. Unknown
            // conv (since == 0): latest N as a starter. Both then drop hidden
            // messages; the timestamp guard stays for the since == 0 path.
            final List<Message> msgs = since > 0
                    ? getDatabase().getMessagesNewerThan(c, PER_CONV_LIMIT, since)
                    : getDatabase().getMessages(c, PER_CONV_LIMIT, -1);
            final JSONArray arr = new JSONArray();
            for (final Message m : msgs) {
                // Inclusive ">=" to match getMessagesNewerThan: a message sharing
                // the watermark's exact millisecond must not be dropped (the web
                // dedups the re-sent boundary message by uuid).
                if (m.getTimeSent() >= since && !shouldHideFromCompanion(m)) {
                    arr.put(messageToJson(m, true));
                }
            }
            if (arr.length() > 0) {
                messagesPerConv.put(uuid, arr);
                if (coldSync && since == 0) coldStarters++;
            }
        }
        result.put("messages", messagesPerConv);
        // Tell the web the per-conversation starter cap so it can tell a COMPLETE
        // small-chat cache (returned < cap) from a truncated big-chat starter.
        result.put("perConvLimit", PER_CONV_LIMIT);
        // Signal that the cold starter was capped, so the web does NOT treat a
        // conversation absent from `messages` as an empty/complete chat.
        if (coldStarterCapped) result.put("coldStarterCapped", true);
        return result;
    }

    private JSONObject buildConversationListJson() throws JSONException {
        return buildConversationListJson(null);
    }

    /**
     * Conversation list. With a non-empty knownSigs map (the web's per-conv
     * content signatures) this returns a DELTA: only changed/new rows (each
     * re-stamped with its fresh "sig") + a "removed" list of uuids no longer
     * enumerated + sigDelta:true. The avatar (the expensive render) is attached
     * ONLY for rows whose cheap scalar signature changed, preserving the
     * avatarHash CPU win. With null/empty knownSigs it returns the FULL list
     * (every row stamped with its sig) so the message-delta + cold-sync paths
     * seed the web's signature map for free. The recorded conversationUpdate
     * nudge is untouched; this is a fresh UNRECORDED reqId reply, always computed
     * against live state, so reconnect replay of the nudge is idempotent.
     */
    private JSONObject buildConversationListJson(final JSONObject knownSigs) throws JSONException {
        final boolean delta = knownSigs != null && knownSigs.length() > 0;
        final java.util.Set<String> present = delta ? new java.util.HashSet<>() : null;
        final JSONObject result = new JSONObject();
        final JSONArray conversations = new JSONArray();
        final List<Conversation> convos = service.getConversations();
        // Invariant across every conversation — read once here instead of
        // re-reading the global setting / SharedPreferences inside the loop.
        final boolean hideNotForThisDevice = service.isHideHistoryEnabled();
        final boolean hideDeleted = android.preference.PreferenceManager
                .getDefaultSharedPreferences(service)
                .getBoolean(eu.siacs.conversations.AppSettings.HIDE_DELETED_MESSAGES, false);
        for (final Conversation c : convos) {
            if (!c.getAccount().isEnabled()) continue;
            final JSONObject conv = new JSONObject();
            conv.put("uuid", c.getUuid());
            conv.put("jid", c.getAddress().asBareJid().toString());
            // Use contact display name for 1:1, MUC name for groups
            if (c.getMode() == Conversation.MODE_SINGLE) {
                final var contact = c.getContact();
                conv.put("name", contact != null
                        ? contact.getDisplayName() : c.getName().toString());
                if (contact != null) {
                    conv.put("online", contact.getPresences().size() > 0);
                    final var shown = contact.getShownStatus();
                    conv.put("presence", shown != null ? shown.name() : "OFFLINE");
                }
            } else {
                conv.put("name", c.getName().toString());
                // MUC join-state indicator (NON_ANONYMOUS confirmation pending,
                // password required, kicked, banned…). Localized on Android so
                // the web doesn't need its own translation table.
                final String mucStatus = eu.siacs.conversations.utils.UIHelper
                        .mucErrorSubtitle(service, c.getMucOptions().getError());
                if (mucStatus != null) {
                    conv.put("mucErrorMessage", mucStatus);
                }
                // Also carry the structured mucError + mucErrorAction so the
                // web banner can render immediately on chat open — even when
                // the freshness gate skips the fetchMessages roundtrip — and
                // stay in sync with the chat-item subtitle.
                putMucErrorAndAction(conv, c, c.getMucOptions());
                // Ship the kebab gates in the list so the web knows them before the chat is
                // opened — no per-open round-trip. STRUCTURAL (online-independent) so they don't
                // flicker as online() blips; "Request voice" is derived on the web from
                // mucParticipating (also online-independent).
                conv.put("canInvite", c.getMucOptions().canInvitePermission());
                conv.put("mucParticipating", c.getMucOptions().participating());
                conv.put("canModerateVoice", c.getMucOptions().canModerateVoiceStructural());
            }
            conv.put("mode", c.getMode());
            conv.put("encryption", c.getNextEncryption());
            final long convFloor = service.getEffectiveHistoryFloor(c.getAccount());
            // The history floor is only APPLIED to 1:1 / private-non-anonymous
            // chats (isHiddenByHistoryFloor gates on that), so only send a
            // non-zero floor for those. Public groups/channels show their full
            // history on the phone — sending them a floor made the web's
            // _filterByFloor hide pre-account messages the phone returns, so the
            // chat instant-painted a floored subset then jumped to the full tail.
            conv.put("historyFloor",
                    c.isSingleOrPrivateAndNonAnonymous() ? convFloor : 0);
            conv.put("hideEncryptedNotForThisDevice",
                    hideNotForThisDevice && c.isSingleOrPrivateAndNonAnonymous());
            final Message latestVisible =
                    c.getLatestVisibleMessage(convFloor, hideNotForThisDevice, hideDeleted);
            final int unread = c.unreadCount(convFloor, hideNotForThisDevice);
            conv.put("unread", unread);
            conv.put("muted", c.isMuted());
            // Lets the web tell "muted forever" (== Long.MAX_VALUE → bell-off
            // icon) apart from "muted temporarily" (bell-paused icon). Without
            // it both states collapse into a single icon on the chat list.
            conv.put("mutedTill",
                    c.getLongAttribute(Conversation.ATTRIBUTE_MUTED_TILL, 0));
            conv.put("alwaysNotify", c.alwaysNotify());
            // Whether this conversation would show a notification badge on Android
            conv.put("shouldNotify", !c.isMuted() && (c.alwaysNotify() || c.hasUnreadMentionOrPrivate()) && unread > 0);
            conv.put("pinned", c.getBooleanAttribute(
                    Conversation.ATTRIBUTE_PINNED_ON_TOP, false));
            // Disappearing (ephemeral) messages timer in seconds (0 = off). Used
            // by the web for the contact-details toggle + the chat-header chip.
            conv.put("ephemeralTimer", c.getEphemeralTimer());
            conv.put("sortTime", latestVisible.getTimeSent());
            conv.put("account", c.getAccount().getJid().asBareJid().toString());
            // (Avatar is attached below, AFTER the signature check, so the
            //  expensive render is skipped for rows whose sig hasn't changed.)
            // Story ring info
            try {
                final var storyManager = c.getAccount().getXmppConnection()
                        .getManager(eu.siacs.conversations.xmpp.manager.StoryManager.class);
                final eu.siacs.conversations.xmpp.Jid contactJid = c.getMode() == Conversation.MODE_SINGLE
                        ? c.getContact().getAddress().asBareJid()
                        : c.getAddress().asBareJid();
                if (storyManager.hasActiveStories(contactJid)
                        && !storyManager.isContactHidden(contactJid)) {
                    conv.put("hasStory", true);
                    final boolean isOwnAccount = contactJid.equals(c.getAccount().getJid().asBareJid());
                    conv.put("storyUnviewed", !isOwnAccount && storyManager.hasUnviewedStories(contactJid));
                    conv.put("storyViewOnce", !isOwnAccount && storyManager.hasUnviewedViewOnceStories(contactJid));
                }
            } catch (final Exception ignored) {}
            // Skip the empty-body TYPE_STATUS placeholder getLatestVisibleMessage
            // returns when nothing is visible — otherwise the web would render
            // "Me:" with no preview text.
            final boolean visibleIsRealMessage =
                    latestVisible.getType() != Message.TYPE_STATUS
                            || (latestVisible.getBody() != null
                                    && !latestVisible.getBody().isEmpty());
            final boolean latestIsRetracted =
                    hideDeleted && latestVisible.isDeleted() && !latestVisible.isFileOrImage();
            if (visibleIsRealMessage
                    && !shouldHideFromCompanion(latestVisible)
                    && !latestIsRetracted) {
                conv.put("lastMessage", messageToJson(latestVisible, true));
            } else if (convFloor <= 0) {
                // Fetch a small batch so we can skip retractions when
                // the in-memory walk hit an empty placeholder or the
                // top-of-DB message is itself retracted.
                final int fallbackLimit = hideDeleted ? 20 : 1;
                final List<Message> lastMessages = getDatabase().getMessages(c, fallbackLimit, -1);
                for (final Message m : lastMessages) {
                    if (shouldHideFromCompanion(m)) continue;
                    if (hideDeleted && m.isDeleted() && !m.isFileOrImage()) continue;
                    conv.put("lastMessage", messageToJson(m, true));
                    break;
                }
            }
            // Signature over the complete scalar row (avatar not yet attached) +
            // a cheap avatar token. In delta mode, skip rows whose sig matches the
            // web's knownSigs — the expensive avatar render happens ONLY for the
            // changed/new/full rows below. Every enabled conv is still counted
            // 'present' so a vanished uuid lands in removed[].
            if (delta) present.add(c.getUuid());
            final String sig = convSig(conv, avatarToken(c));
            if (delta && sig.equals(knownSigs.optString(c.getUuid(), null))) {
                continue; // unchanged
            }
            attachAvatar(conv, c);
            conv.put("sig", sig);
            conversations.put(conv);
        }
        result.put("type", "conversations");
        result.put("conversations", conversations);
        if (delta) {
            final JSONArray removed = new JSONArray();
            for (final java.util.Iterator<String> it = knownSigs.keys(); it.hasNext();) {
                final String u = it.next();
                if (!present.contains(u)) removed.put(u);
            }
            result.put("removed", removed);
            result.put("sigDelta", true);
        }
        return result;
    }

    // Cheap avatar identity token for the conversation signature — a POINTER, no
    // bitmap render. 1:1: the contact's PEP avatar hash; MUC: room-avatar hash +
    // occupant count. (A member swapping their photo inside a montage group does
    // NOT bust this — accepted; the montage refreshes via the mucUpdate channel
    // on chat open.)
    private String avatarToken(final Conversation c) {
        if (c.getMode() == Conversation.MODE_SINGLE) {
            final var ct = c.getContact();
            return ct != null ? String.valueOf(ct.getAvatar()) : "";
        }
        final var muc = c.getMucOptions();
        return muc != null ? String.valueOf(muc.getAvatar()) + ":" + muc.getUserCount() : "";
    }

    // Deterministic content signature over the (avatar-less) scalar row JSON +
    // the cheap avatar token. org.json on Android is insertion-order stable, so
    // the same conversation state yields the same string yields the same sig.
    private String convSig(final JSONObject scalarRow, final String avatarToken) {
        return rollingHash(scalarRow.toString() + "|av=" + avatarToken);
    }

    // Shared cheap content hash (conv rows, message-tail etag). Deterministic
    // for identical serialized state; org.json is insertion-order stable.
    private static String rollingHash(final String s) {
        long h = 1125899906842597L;
        for (int i = 0; i < s.length(); i++) h = 31 * h + s.charAt(i);
        return Long.toHexString(h);
    }

    // The (expensive) avatar attach, lifted out of the row loop so it runs only
    // for changed/new/full rows. Capable client -> content-hash of whatever
    // AvatarService renders (photo/montage/room-avatar/tile alike; matches
    // Android, no misclassification), populating the shared avatarBytesByHash
    // that /avatar + fetchAvatar(s) serve. All clients render avatarHash now.
    private void attachAvatar(final JSONObject conv, final Conversation c) throws JSONException {
        final var avatarBitmap = service.getAvatarService().get(c, AVATAR_SIZE, false);
        final String avatarHash = hashAndCacheAvatar(avatarBitmap);
        if (avatarHash != null) {
            conv.put("avatarHash", avatarHash);
        } else {
            final String avatarData = getAvatarBase64(c); // defensive fallback (avatar-less hash)
            if (avatarData != null) conv.put("avatar", avatarData);
        }
    }

    private JSONObject buildMessageHistoryJson(
            final String conversationUuid, final int limit, final long before)
            throws JSONException {
        return buildMessageHistoryJson(conversationUuid, limit, before, null, null);
    }

    private JSONObject buildMessageHistoryJson(
            final String conversationUuid, final int limit, final long before,
            final String knownOwnAvatarHash, final String knownTailSig)
            throws JSONException {
        Conversation conversation = service.findConversationByUuid(conversationUuid);
        if (conversation == null) {
            // Conversation not in memory yet (app just restarted) — try loading from DB
            conversation = service.findConversationByUuidReliable(conversationUuid);
        }
        if (conversation == null) {
            throw new JSONException("Conversation not found: " + conversationUuid);
        }
        // ALWAYS serve the authoritative DB tail. The in-memory window can lag
        // SQLite — a message persisted but never appended to THIS conversation's
        // in-memory list (an outgoing carbon from another device, MAM backfill,
        // trimming, or traffic while the conv wasn't UI-active) leaves
        // getMessages() short of, or missing messages inside, the real tail. The
        // earlier "trust in-memory when its newest UUID matches the DB newest"
        // guard still served a stale window whenever the newest happened to match
        // but intermediate messages were missing — which showed as the opened
        // thread frozen on the same "last message" while the sidebar preview (read
        // fresh from the DB) advanced. The DB is the source of truth; read markers
        // flow in afterwards via relayMessageUpdate pushes.
        final List<Message> allMessages =
                getDatabase().getMessages(conversation, limit, before);
        // Web companion handles clear history on its own side,
        // so we skip the lastClearHistory filter here.
        final List<Message> messages = allMessages;
        // Find the last editable message to set the editable flag correctly
        // (can't use isLastCorrectableMessage() since DB messages aren't in memory chain)
        String lastEditableUuid = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            final Message m = messages.get(i);
            if (m.getStatus() != Message.STATUS_RECEIVED
                    && !m.isDeleted()
                    && m.getType() != Message.TYPE_RTP_SESSION
                    && m.getType() != Message.TYPE_STATUS
                    // Private ("whispered") messages are not editable, matching Android.
                    && m.getType() == Message.TYPE_TEXT) {
                lastEditableUuid = m.getUuid();
                break;
            }
        }
        final JSONArray messagesJson = new JSONArray();
        for (final Message msg : messages) {
            if (shouldHideFromCompanion(msg)) continue;
            final JSONObject j = messageToJson(msg);
            // Override editable flag with our computed value
            j.put("editable", msg.getUuid().equals(lastEditableUuid));
            messagesJson.put(j);
        }
        final JSONObject result = new JSONObject();
        result.put("type", "messages");
        result.put("conversation", conversationUuid);
        // Tail etag: on a first-page request whose client-held tail matches,
        // omit the heavy messages payload (the dominant per-open wire cost —
        // 50 non-lite messages incl. quote thumbs and waveforms) and reply
        // unchanged:true. Every other (volatile) field below still ships, so
        // presence / subtitle / account state stay fresh. The sig covers the
        // serialized array, so ANY change — status, reaction, edit, deletion,
        // new message — busts it; it is computed from the live build, never
        // from tracked invalidations. Pagination pages (before >= 0) never
        // repeat, so no etag there.
        final String tailSig = rollingHash(messagesJson.toString());
        result.put("tailSig", tailSig);
        if (before < 0 && knownTailSig != null && knownTailSig.equals(tailSig)) {
            result.put("unchanged", true);
        } else {
            result.put("messages", messagesJson);
        }
        // Match Android's showLoadMoreMessages logic
        final var connection = conversation.getAccount().getXmppConnection();
        boolean showLoadMore = false;
        if (connection != null) {
            final var mam = connection.getManager(
                    eu.siacs.conversations.xmpp.manager.MessageArchiveManager.class);
            final boolean mamSupported;
            if (conversation.getMode() == Conversation.MODE_SINGLE) {
                mamSupported = mam.hasFeature()
                        && !conversation.getContact().isBlocked();
            } else {
                mamSupported = conversation.getMucOptions() != null
                        && conversation.getMucOptions().mamSupport();
            }
            if (mamSupported) {
                showLoadMore = conversation.getLastClearHistory().getTimestamp() != 0
                        || (conversation.countMessages() == 0
                                && conversation.messagesLoaded.get()
                                && conversation.hasMessagesLeftOnServer()
                                && !mam.queryInProgress(conversation));
            }
        }
        result.put("showLoadMore", showLoadMore);
        // Include own display name and avatar for sent message display
        result.put("ownName", conversation.getAccount().getDisplayName());
        try {
            final var bitmap = service.getAvatarService().get(
                    conversation.getAccount(), AVATAR_SIZE, false);
            if (bitmap != null) {
                // Payload-level 304 for the own avatar: ship the hash always,
                // the ~10KB base64 only when the client doesn't already hold
                // this exact avatar. Every open / reconcile / prefetch
                // response used to re-carry it unconditionally. Old bundles
                // never send knownOwnAvatarHash and keep getting the base64.
                final String ownHash = hashAndCacheAvatar(bitmap);
                if (ownHash != null) {
                    result.put("ownAvatarHash", ownHash);
                }
                if (ownHash == null || !ownHash.equals(knownOwnAvatarHash)) {
                    result.put("ownAvatar", bitmapToBase64(bitmap));
                }
            }
        } catch (final Exception ignored) {}
        // Account state
        final var account = conversation.getAccount();
        result.put("accountOnline", account.isOnlineAndConnected());
        if (!account.isEnabled()) {
            result.put("accountDisabled", true);
        }
        // Include presence info for toolbar
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            final var contact = conversation.getContact();
            final var presence = contact.getShownStatus();
            result.put("presence", presence != null ? presence.name() : "OFFLINE");
            // Include last activity timestamp for "Last seen" display
            final var lastInteraction = contact.getLastUserInteraction();
            if (lastInteraction instanceof im.conversations.android.xmpp.model.idle.LastUserInteraction.Idle idle) {
                result.put("lastActivity", idle.getSince().toEpochMilli());
            }
            // Authoritative web subtitle for 1:1 chats.
            result.put("subtitle", buildSingleSubtitle(contact));
            result.put("blocked", contact.isBlocked());
            // Entity time — send contact's local time if cached
            try {
                final var conn = account.getXmppConnection();
                if (conn != null) {
                    final var entityTimeMgr = conn.getManager(
                            eu.siacs.conversations.xmpp.manager.EntityTimeManager.class);
                    final var future = entityTimeMgr.getZonedDateTime(contact.getAddress().asBareJid());
                    try {
                        final var zonedDt = future.get(3, java.util.concurrent.TimeUnit.SECONDS);
                        if (zonedDt != null) {
                            result.put("entityTimeOffset", zonedDt.getOffset().getTotalSeconds());
                            result.put("entityTimeNight", eu.siacs.conversations.xmpp.manager.EntityTimeManager.isNightTime(zonedDt));
                            result.put("entityTimeDifferentZone", eu.siacs.conversations.xmpp.manager.EntityTimeManager.isDifferentTimeZone(zonedDt));
                        }
                    } catch (final java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException ignored) {}
                }
            } catch (final Exception ignored) {}
            // Subscription state
            if (contact.getOption(eu.siacs.conversations.entities.Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
                result.put("subscriptionPending", true);
            }
            if (contact.getOption(eu.siacs.conversations.entities.Contact.Options.PREEMPTIVE_GRANT)) {
                result.put("subscriptionPreemptive", true);
            }
            result.put("inRoster", contact.showInRoster());
            // Match Android's ConversationFragment banner gate: only flag as
            // stranger when Conversation.isWithStranger() — which also requires
            // sentMessagesCount()==0 and mode==SINGLE — so the web doesn't
            // show "Received message from stranger" on user-initiated chats.
            if (conversation.isWithStranger()) {
                result.put("isStranger", true);
            }
            // XEP-0377 capability — enables the "Report as spam" checkbox in
            // the web's Block dialog and the per-message "Report and Block"
            // entry, matching Android's BlockingManager.hasSpamReporting() gate.
            try {
                final var conn = account.getXmppConnection();
                if (conn != null
                        && conn.getManager(
                                eu.siacs.conversations.xmpp.manager.BlockingManager.class)
                                .hasSpamReporting()) {
                    result.put("hasSpamReporting", true);
                }
            } catch (final Exception ignored) {}
        } else {
            final var muc = conversation.getMucOptions();
            if (muc != null) {
                result.put("memberCount", muc.getUserCount() + 1);
                // Authoritative MUC subtitle (empty for private/non-anon —
                // matches Android, no more "N members" flicker on the web).
                // Omit when roster hasn't arrived yet so the web keeps its
                // last-known good value instead of blanking briefly.
                final String mucSubtitle = buildMucSubtitle(muc);
                if (mucSubtitle != null) result.put("subtitle", mucSubtitle);
                result.put("canInvite", muc.canInvitePermission());
                result.put("allowPm", muc.allowPm());
                result.put("isGroupChat", muc.isPrivateAndNonAnonymous());
                result.put("stableId", muc.stableId());
                // XEP-0425 admin moderation gate. The web mirrors
                // Android's MessageAdapter logic — needs all three to
                // show the "Moderate" menu item.
                result.put("moderation", muc.moderation());
                // Server-info dialog (matches Android ConferenceDetailsActivity's
                // "Server info" section): XEP-0313 MAM + XEP-0421 occupant ids.
                result.put("mamSupport", muc.mamSupport());
                result.put("occupantId", muc.occupantId());
                result.put(
                        "selfRanksModerator",
                        muc.getSelf().ranks(im.conversations.android.xmpp.model.muc.Role.MODERATOR));
                // OMEMO is only suitable for private+non-anonymous MUCs or 1:1
                result.put("omemoSupported", conversation.isSingleOrPrivateAndNonAnonymous());
                // Names of current room members. Emits the same
                // displayName used in readBy / senderName so the web
                // can compare like-for-like (a user with a roster
                // contact name shows up as "John Smith" in both
                // places, not "john" here and "John Smith" there).
                // Resource is added as a fallback alias for the rare
                // case where displayName isn't available.
                final JSONArray onlineNicks = new JSONArray();
                final java.util.Set<String> added = new java.util.HashSet<>();
                for (final var user : muc.getUsers()) {
                    if (user.getRole() == null
                            || user.getRole() == im.conversations.android.xmpp.model.muc.Role.NONE) {
                        continue;
                    }
                    final String displayName = user.getDisplayName();
                    if (displayName != null && added.add(displayName)) {
                        onlineNicks.put(displayName);
                    }
                    final String nick = user.resource();
                    if (nick != null && added.add(nick)) {
                        onlineNicks.put(nick);
                    }
                }
                result.put("onlineNicks", onlineNicks);
                // Member avatar hashes — content-hash references only; the
                // browser fetches bytes lazily once per unique hash. Saves
                // MBs on large MUCs.
                final JSONObject avatarHashMap = buildMemberAvatarHashes(muc);
                if (avatarHashMap.length() > 0) result.put("memberAvatarHashes", avatarHashMap);
                result.put("mucOnline", muc.online());
                result.put("mucParticipating", muc.participating());
                putMucErrorAndAction(result, conversation, muc);
            }
        }
        return result;
    }

    /**
     * Appends {@code mucError} + {@code mucErrorAction} to the given JSON
     * envelope when the room has an active error AND the user isn't currently
     * online in it (stale errors linger after rejoin — same gate ConversationFragment
     * uses on Android). Shared by the loadMessages response and the live
     * relayMucUpdate push so both encode the banner state identically.
     */
    private static void putMucErrorAndAction(
            final JSONObject out,
            final Conversation conversation,
            final MucOptions muc) throws JSONException {
        final var mucError = muc.getError();
        if (mucError == null || mucError == MucOptions.Error.NONE || muc.online()) {
            return;
        }
        out.put("mucError", mucError.name());
        // Mirror ConversationFragment's per-error action choice so the
        // web banner button matches Android exactly. SERVER_NOT_FOUND
        // and REMOTE_SERVER_TIMEOUT depend on whether the room ever
        // delivered messages — without history, there's nothing to
        // recover, so we suggest Leave instead of Try again.
        final boolean hasHistory = conversation.receivedMessagesCount() > 0;
        final String action;
        switch (mucError) {
            case BANNED:
            case MEMBERS_ONLY:
            case DESTROYED:
                action = "leave";
                break;
            case SERVER_NOT_FOUND:
            case REMOTE_SERVER_TIMEOUT:
                action = hasHistory ? "tryAgain" : "leave";
                break;
            case KICKED:
                action = "join";
                break;
            case PASSWORD_REQUIRED:
                action = "enterPassword";
                break;
            case NICK_IN_USE:
            case INVALID_NICK:
                action = "edit";
                break;
            case NO_RESPONSE:
                action = "none";
                break;
            default:
                action = "tryAgain";
                break;
        }
        out.put("mucErrorAction", action);
    }

    private JSONObject messageToJson(final Message message) throws JSONException {
        return messageToJson(message, false);
    }

    // lite=true (bulk delta only): skip the heavy per-message media decodes —
    // audio waveform extraction, image header-bounds decode, PDF + quote
    // thumbnail rendering. These matter only when a message is actually RENDERED
    // (the web fetches them lazily for the open conversation), but running them
    // across ~PER_CONV_LIMIT × N bulk-delta messages on a fresh pair cost ~20s on
    // the device. Cheap metadata (text, status, dims-from-FileParams, quoteUuid,
    // fileAvailable…) is unaffected.
    private JSONObject messageToJson(final Message message, final boolean lite) throws JSONException {
        final JSONObject json = new JSONObject();
        json.put("uuid", message.getUuid());
        json.put("timestamp", message.getTimeSent());
        // Ephemeral (disappearing) message: absolute expiry (epoch ms, 0 = never)
        // so the web can self-expire the bubble on its own timer, plus the
        // duration (seconds) so it can show the "24h/7d/90d" bubble tag.
        if (message.getExpireAt() > 0) {
            json.put("expireAt", message.getExpireAt());
        }
        if (message.getEphemeralTimer() > 0) {
            json.put("ephemeralTimer", message.getEphemeralTimer());
        }
        json.put("status", message.getStatus());
        // Error detail for failed sends, so the web can offer "Show error message" like Android.
        // getErrorMessage() is "conditiontext"; ship the human-readable text part.
        if (message.getStatus() == Message.STATUS_SEND_FAILED) {
            final String em = message.getErrorMessage();
            if (em != null && !Message.ERROR_MESSAGE_CANCELLED.equals(em)) {
                final String[] parts = em.split("\\u001f");
                json.put("errorMessage", parts.length == 2 ? parts[1] : em);
            }
        }
        json.put("msgType", message.getType());
        json.put("encryption", message.getEncryption());
        // Omit-when-default: the web reads these falsy-safe (!!msg.played etc.),
        // so shipping the false case on every message is pure per-frame + IDB
        // bloat. Emit only when true.
        if (message.isPlayed()) json.put("played", true);
        // Predecessor uuids from XEP-0308 corrections — the web removes any
        // matching bubble before adding this one, so an edit performed on
        // another device replaces the original instead of duplicating it.
        final java.util.List<String> predecessors = message.getEditedIds();
        if (!predecessors.isEmpty()) {
            final JSONArray replacesArr = new JSONArray();
            for (final String id : predecessors) replacesArr.put(id);
            json.put("replaces", replacesArr);
        }
        // Needed by the web's moderation gate (XEP-0425 requires a
        // stable stanza-id to target). Null for not-yet-acked messages.
        if (message.getServerMsgId() != null) {
            json.put("serverMsgId", message.getServerMsgId());
        }

        // isCall/isStatus are derived by the web from msgType (=== 6 / === 3),
        // so they're no longer shipped per message.
        final int type = message.getType();

        // Body
        if (type == Message.TYPE_RTP_SESSION) {
            final var rtpStatus =
                    eu.siacs.conversations.entities.RtpSessionStatus.of(message.getBody());
            final boolean received = message.getStatus() == Message.STATUS_RECEIVED;
            if (!rtpStatus.successful && received) {
                json.put("body", "Missed call");
            } else {
                json.put("body", received ? "Incoming call" : "Outgoing call");
            }
            if (rtpStatus.duration > 0) {
                json.put("callDurationMs", rtpStatus.duration);
            }
            json.put("callReceived", received);
            json.put("callSuccessful", rtpStatus.successful);
        } else {
            final String body = message.getBody();
            json.put("body", body != null ? body : "");
        }

        // URL preview same JSON shape as on disk so the
        // web companion can re-render the card without
        // re-fetching anything from the network.
        if (message.hasUrlPreview()) {
            try {
                final String previewJson = message.getUrlPreview().toJson();
                if (previewJson != null) {
                    json.put("urlPreview", new JSONObject(previewJson));
                }
            } catch (final JSONException ignored) {
                // Preserve message even if preview JSON is malformed.
            }
        }

        // Sender info (important for group chats)
        if (message.getCounterpart() != null) {
            json.put("counterpart", message.getCounterpart().toString());
            // Display name in MUC (group chats) — prefer roster name over nick
            if (message.getConversation().getMode() == Conversation.MODE_MULTI) {
                String senderDisplay = null;
                final var conv3 = message.getConversation();
                if (conv3 instanceof eu.siacs.conversations.entities.Conversation c3) {
                    final var muc3 = c3.getMucOptions();
                    if (muc3 != null) {
                        final var user = muc3.getUser(message.getCounterpart());
                        if (user != null) senderDisplay = user.getDisplayName();
                    }
                }
                if (senderDisplay == null) {
                    final var resource = message.getCounterpart().getResource();
                    if (resource != null) senderDisplay = resource.toString();
                }
                if (senderDisplay != null) json.put("senderName", senderDisplay);
            }
        }
        if (message.getTrueCounterpart() != null) {
            json.put("trueCounterpart", message.getTrueCounterpart().toString());
        }

        // Read-by markers (group chats, sent messages only — matching Android UI)
        final var readByMarkers = message.getReadByMarkers();
        if (readByMarkers != null && !readByMarkers.isEmpty()) {
            final JSONArray readByArr = new JSONArray();
            final var conversation = message.getConversation();
            final var conv2 = conversation instanceof eu.siacs.conversations.entities.Conversation c2 ? c2 : null;
            final var muc2 = conv2 != null && conv2.getMode() == eu.siacs.conversations.entities.Conversation.MODE_MULTI
                    ? conv2.getMucOptions() : null;
            for (final var marker : readByMarkers) {
                String displayName = null;
                // Prefer roster display name via MucOptions user lookup
                if (muc2 != null) {
                    final var user = muc2.getUser(marker);
                    if (user != null) displayName = user.getDisplayName();
                }
                // Fallback to MUC resource
                if (displayName == null && marker.getFullJid() != null) {
                    final var resource = marker.getFullJid().getResource();
                    if (resource != null) displayName = resource.toString();
                }
                if (displayName == null && marker.getRealJid() != null) {
                    displayName = marker.getRealJid().getLocal();
                }
                if (displayName != null) readByArr.put(displayName);
            }
            if (readByArr.length() > 0) json.put("readBy", readByArr);
        }

        // Media
        if (message.getRelativeFilePath() != null
                || message.isFileOrImage()
                || message.treatAsDownloadable()) {
            json.put("hasMedia", true);
            json.put("mimeType", message.getMimeType());
            json.put("fileType", getFileDescription(message));
            final var fileParams = message.getFileParams();
            // Resolve the on-disk File and its existence ONCE. This block used to
            // re-call getFileBackend().getFile() up to 5x and exists() 2x per media
            // message (a stat() each on slow flash), all on the sync-blocking
            // delta thread — pure waste on a weak phone during the prefetch burst.
            final java.io.File mediaFile = message.getRelativeFilePath() != null
                    ? service.getFileBackend().getFile(message) : null;
            final boolean fileAvailable = mediaFile != null && mediaFile.exists();
            long knownSize = fileParams != null && fileParams.size != null ? fileParams.size : 0;
            // Fall back to actual file size on disk
            if (knownSize <= 0 && fileAvailable) knownSize = mediaFile.length();
            if (knownSize > 0) {
                json.put("fileSize", formatFileSize(knownSize));
                // Raw bytes alongside the formatted string — the web's
                // relay-mode auto-pull gate needs a number to compare
                // against autoAcceptFileSize.
                json.put("fileSizeBytes", knownSize);
            }
            json.put("fileAvailable", fileAvailable);
            json.put("needsDownload", !fileAvailable);
            if (!fileAvailable) {
                try {
                    final String body = message.getBody();
                    if (body != null && (body.startsWith("http") || body.startsWith("aesgcm"))) {
                        final java.net.URI uri = new java.net.URI(body);
                        json.put("downloadHost", uri.getHost());
                    }
                } catch (final Exception ignored) {}
            }
            final String mime = message.getMimeType();
            if (fileAvailable && mime != null && mime.startsWith("audio/")) {
                try {
                    if (fileParams != null && fileParams.runtime > 0) {
                        json.put("duration", fileParams.runtime);
                    }
                    if (!lite) {
                        final float[] waveform = eu.siacs.conversations.ui.widget.WaveformView
                                .extractWaveformStatic(service, mediaFile.getAbsolutePath(), 50);
                        if (waveform != null) {
                            final JSONArray wfArr = new JSONArray();
                            for (final float v : waveform) wfArr.put(Math.round(v * 100) / 100.0);
                            json.put("waveform", wfArr);
                        }
                    }
                } catch (final Exception ignored) {}
            }
            // Image/video natural dimensions, so the web companion can reserve
            // the exact display box BEFORE the bytes arrive — without these it
            // renders a 200×200 placeholder and the row grows when the image
            // loads (the flicker on first chat open / fresh sign-in, where
            // nothing is cached/probed yet). Prefer the stored FileParams dims;
            // fall back to a cheap header-only bounds decode of the local image.
            if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                int w = fileParams != null ? fileParams.width : 0;
                int h = fileParams != null ? fileParams.height : 0;
                if (!lite && (w <= 0 || h <= 0) && fileAvailable && mime.startsWith("image/")) {
                    try {
                        final android.graphics.BitmapFactory.Options opts =
                                new android.graphics.BitmapFactory.Options();
                        opts.inJustDecodeBounds = true;
                        android.graphics.BitmapFactory.decodeFile(
                                mediaFile.getAbsolutePath(), opts);
                        if (opts.outWidth > 0 && opts.outHeight > 0) {
                            w = opts.outWidth;
                            h = opts.outHeight;
                        }
                    } catch (final Exception ignored) {}
                }
                if (w > 0 && h > 0) {
                    json.put("thumbWidth", w);
                    json.put("thumbHeight", h);
                }
            }
            // PDF thumbnail — render first page
            if (!lite && fileAvailable && "application/pdf".equals(mime)) {
                generatePdfThumbnail(mediaFile, json);
            }
        }

        // Encryption label
        switch (message.getEncryption()) {
            case Message.ENCRYPTION_AXOLOTL:
            case Message.ENCRYPTION_DECRYPTED:
                boolean verified = false;
                final String fp = message.getFingerprint();
                if (fp != null) {
                    final var axSvc = message.getConversation().getAccount().getAxolotlService();
                    if (axSvc != null) {
                        final var fpStatus = axSvc.getFingerprintTrust(fp);
                        if (fpStatus != null && fpStatus.isVerified()) {
                            verified = true;
                        }
                    }
                }
                json.put("encLabel", verified ? "omemo-verified" : "omemo");
                break;
            case Message.ENCRYPTION_PGP:
                json.put("encLabel", "pgp");
                break;
            case Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE:
                json.put("encLabel", "notForDevice");
                json.put("body", "Message was not encrypted for this device.");
                break;
            case Message.ENCRYPTION_AXOLOTL_FAILED:
                json.put("encLabel", "failed");
                json.put("body", "Failed to decrypt OMEMO message.");
                break;
        }

        // Quote thumbnail — if body has > lines with media URL, include thumbnail
        final String body = message.getBody();
        if (body != null && (body.startsWith(">") || body.startsWith("»"))) {
            try {
                final String[] bodyLines = body.split("\n");
                for (final String line : bodyLines) {
                    if (line.startsWith(">") || line.startsWith("»")) {
                        final String quoted = line.replaceFirst("^[>»]\\s?", "").trim();
                        if (quoted.startsWith("https://") || quoted.startsWith("aesgcm://")) {
                            // Find the original message and include thumbnail inline
                            final var conv = message.getConversation();
                            if (conv instanceof Conversation c) {
                                // Search in-memory first, then DB
                                Message found = c.findMessageByBody(quoted);
                                if (found == null) {
                                    found = getDatabase().findMessageByBody(c, quoted);
                                }
                                // Retry with URL part only (body may be url|size|w|h|runtime)
                                if (found == null) {
                                    for (final Message m : c.getMessages()) {
                                        final String mBody = m.getBody();
                                        if (mBody != null && (mBody.equals(quoted) || mBody.startsWith(quoted + "|"))) {
                                            found = m;
                                            break;
                                        }
                                    }
                                }
                                if (found != null) {
                                    final String mime = found.getMimeType();
                                    json.put("quoteUuid", found.getUuid());
                                    // Only tag actual file/image attachments. Plain URL text
                                    // messages — even ones treatAsDownloadable() considers a
                                    // download — should render as a clickable URL in the
                                    // quote, matching how the main bubble displays them.
                                    if (found.isFileOrImage()) {
                                        json.put("quoteMediaType",
                                                mime != null && mime.startsWith("image/") ? "image"
                                                : mime != null && mime.startsWith("video/") ? "video"
                                                : mime != null && mime.startsWith("audio/") ? "audio"
                                                : "file");
                                        json.put("quoteMime", mime);
                                        // Include thumbnail using FileBackend (handles OMEMO decryption).
                                        // A quoted reply with no inline quoteThumb makes the web rebuild
                                        // the thumb from the original, which flickers when the original
                                        // isn't loaded — so we still ship it when it's already decoded.
                                        // But pass cacheOnly=lite: in bulk/delta (lite) we take the thumb
                                        // ONLY if it's already in the bitmap cache (cheap lookup) and never
                                        // decode+OMEMO-fresh on the sync-blocking thread. On a cold pair
                                        // (empty cache) that decode storm was the bulk-sync cold-start
                                        // killer; a cold-miss now just omits the thumb (web falls back to
                                        // the original) instead of blocking. History/context (non-lite)
                                        // still decode on demand as before.
                                        try {
                                            final boolean visualQuote = mime != null
                                                    && (mime.startsWith("image/")
                                                            || mime.startsWith("video/"));
                                            final android.graphics.Bitmap thumb = visualQuote
                                                    ? service.getFileBackend().getThumbnail(found, 400, lite)
                                                    : null;
                                            if (thumb != null) {
                                                final var baos = new java.io.ByteArrayOutputStream();
                                                thumb.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos);
                                                json.put("quoteThumb", android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP));
                                            }
                                        } catch (final Exception ignored) {}
                                    }
                                }
                            }
                            // Fallback: detect media type from URL extension (only for known media types)
                            if (!json.has("quoteMediaType")) {
                                final String lower = quoted.toLowerCase();
                                if (lower.matches(".*\\.(ogg|oga|opus|mp3|m4a|aac)(#.*)?$")) {
                                    json.put("quoteMediaType", "audio");
                                } else if (lower.matches(".*\\.(jpg|jpeg|png|gif|webp)(#.*)?$")) {
                                    json.put("quoteMediaType", "image");
                                } else if (lower.matches(".*\\.(mp4|webm|mov)(#.*)?$")) {
                                    json.put("quoteMediaType", "video");
                                }
                                // Don't set quoteMediaType for regular website URLs
                            }
                            break;
                        }
                    } else {
                        break;
                    }
                }
            } catch (final Exception ignored) {}
        }

        // General TEXT-quote resolution. The block above only resolves quotes
        // whose first line is a media URL; plain text quotes got no quoteUuid,
        // so the web could only jump to them when the original happened to be
        // loaded (and never if it loaded later). Resolve the original from the
        // quoted text here too and hand the web a quoteUuid — it then shows the
        // pointer only when a jump is possible and loads the message on demand.
        if (!json.has("quoteUuid") && body != null
                && (body.startsWith(">") || body.startsWith("»"))) {
            try {
                final StringBuilder qb = new StringBuilder();
                for (final String line : body.split("\n", -1)) {
                    if (line.startsWith(">") || line.startsWith("»")) {
                        if (qb.length() > 0) qb.append('\n');
                        qb.append(line.replaceFirst("^[>»]\\s?", ""));
                    } else {
                        break; // leading quote block ends at the first reply line
                    }
                }
                final String quotedText = qb.toString().trim();
                if (!quotedText.isEmpty()
                        && message.getConversation() instanceof Conversation c) {
                    // findMessageByQuotedText is whitespace- AND reply-part-aware,
                    // so it resolves nested quotes (3+ deep chains drop the oldest
                    // level, so the reconstructed quote won't equal the parent's
                    // full body — match the direct reply text instead).
                    // Exclude this message itself — never relay its own uuid as
                    // the quoteUuid (a reply whose body equals the quoted text
                    // would otherwise make the web jump in place).
                    final String selfUuid = message.getUuid();
                    Message found = c.findMessageByQuotedText(quotedText, selfUuid);
                    if (found == null) {
                        found = getDatabase().findMessageByQuotedText(c, quotedText, selfUuid);
                    }
                    // A quoted group message is prefixed with the sender's
                    // "Nick:" line, which isn't part of the original body —
                    // retry without it (mirrors the web's _resolveQuoteUuid).
                    if (found == null) {
                        final int nl = quotedText.indexOf('\n');
                        if (nl > 0 && quotedText.substring(0, nl).trim().endsWith(":")) {
                            final String noNick = quotedText.substring(nl + 1).trim();
                            if (!noNick.isEmpty()) {
                                found = c.findMessageByQuotedText(noNick, selfUuid);
                                if (found == null) {
                                    found = getDatabase().findMessageByQuotedText(c, noNick, selfUuid);
                                }
                            }
                        }
                    }
                    if (found != null) {
                        json.put("quoteUuid", found.getUuid());
                    }
                }
            } catch (final Exception ignored) {}
        }

        // Private message indicator
        if (message.isPrivateMessage()) {
            json.put("isPrivate", true);
            if (message.getStatus() <= Message.STATUS_RECEIVED) {
                json.put("privateLabel", "whispered");
            } else {
                final var cp = message.getCounterpart();
                final var resource = cp != null ? cp.getResource() : null;
                json.put("privateLabel", "to " + (resource != null ? resource : ""));
            }
        }

        // Context menu & display flags. Private ("whispered") messages are not
        // editable, matching Android (which gates correction on TYPE_TEXT).
        // Omit-when-false (web reads these falsy-safe on the CREATE frame; the
        // relayMessageUpdate mutation frame still emits false to CLEAR a flag).
        if (message.getType() == Message.TYPE_TEXT && message.isLastCorrectableMessage()) {
            json.put("editable", true);
        }
        // For file messages, only report deleted if file is truly gone
        if (message.isDeleted() && message.isFileOrImage()) {
            final java.io.File file = service.getFileBackend().getFile(message);
            if (!file.exists()) {
                json.put("isDeleted", true);
                // "File deleted" is not a retraction — flag it so the web
                // doesn't hide it under "Hide deleted messages".
                json.put("isFileDeleted", true);
            }
        } else if (message.isDeleted()) {
            json.put("isDeleted", true);
        }
        // View-once media: the web shows a "tap to view (once)" placeholder
        // until spent, then a "Photo/Video · viewed" tombstone. Spent =
        // locally tombstoned OR recorded in the per-JID ledger (viewed on
        // another of this account's devices).
        if (message.isViewOnce()) {
            json.put("viewOnce", true);
            json.put(
                    "viewOnceSpent",
                    message.isDeleted() || service.isViewOnceConsumed(message));
        }
        json.put("edited", message.edited());

        // Reactions
        final var aggregated = message.getAggregatedReactions();
        if (aggregated != null && !aggregated.reactions.isEmpty()) {
            final JSONArray reactionsArr = new JSONArray();
            // Build per-emoji reactor names from raw reactions
            final var rawReactions = message.getReactions();
            final var conversation = message.getConversation();
            for (final var entry : aggregated.reactions) {
                final JSONObject r = new JSONObject();
                r.put("emoji", entry.getKey());
                r.put("count", entry.getValue());
                r.put("ours", aggregated.ourReactions.contains(entry.getKey()));
                // Collect reactor display names for this emoji
                if (rawReactions != null) {
                    final JSONArray names = new JSONArray();
                    for (final var reaction : rawReactions) {
                        if (reaction.normalizedReaction().equals(entry.getKey())) {
                            names.put(getReactorName(reaction, conversation));
                        }
                    }
                    r.put("reactors", names);
                }
                reactionsArr.put(r);
            }
            json.put("reactions", reactionsArr);
        }

        return json;
    }

    private String getReactorName(
            final eu.siacs.conversations.entities.Reaction reaction,
            final eu.siacs.conversations.entities.Conversational conversation) {
        if (!reaction.received) {
            return getAccount().getDisplayName();
        }
        if (conversation instanceof eu.siacs.conversations.entities.Conversation c
                && c.getMode() == eu.siacs.conversations.entities.Conversational.MODE_MULTI) {
            // MUC: use occupant nick from JID resource
            final var from = reaction.from;
            return from != null && from.getResource() != null
                    ? from.getResource().toString() : from != null ? from.toString() : "?";
        }
        // 1:1: use contact display name
        final var contact = getAccount().getRoster().getContact(reaction.from);
        return contact != null ? contact.getDisplayName() : reaction.from != null ? reaction.from.toString() : "?";
    }

    private Message findMessageByUuid(final String uuid) {
        return findMessageByUuid(uuid, null);
    }

    private Message findMessageByUuid(final String uuid, final String conversationUuid) {
        // If conversation UUID is known, search that conversation first
        if (conversationUuid != null) {
            final Conversation conv = service.findConversationByUuid(conversationUuid);
            if (conv != null) {
                final Message inMem = conv.findMessageWithUuid(uuid);
                if (inMem != null) return inMem;
                // Search DB for this conversation only
                final var dbMsgs = getDatabase().getMessages(conv, 200, -1);
                for (final Message m : dbMsgs) {
                    if (uuid.equals(m.getUuid())) return m;
                }
            }
        }
        // Fallback: search all conversations in memory
        for (final Conversation conversation : service.getConversations()) {
            final Message message = conversation.findMessageWithUuid(uuid);
            if (message != null) return message;
        }
        return null;
    }

    private void sendJson(final CompanionTransport socket, final JSONObject json) {
        final CompanionHttpServer ws = getWebSocketServer();
        if (ws != null) {
            ws.sendPlain(socket, json);
        }
    }

    private JSONObject errorJson(final String message) {
        try {
            final JSONObject json = new JSONObject();
            json.put("error", message);
            return json;
        } catch (final JSONException e) {
            return new JSONObject();
        }
    }

    public record PairingInfo(String sessionId, String publicKey, String ip, int port) {
        public String toUri() {
            return "companion://" + ip + ":" + port
                    + "?sid=" + sessionId + "&key=" + publicKey;
        }
    }
}
