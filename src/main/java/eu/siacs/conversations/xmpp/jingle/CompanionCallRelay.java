package eu.siacs.conversations.xmpp.jingle;

import android.util.Log;

import com.google.common.collect.ImmutableMultimap;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.jingle.stanzas.IceUdpTransportInfo;
import im.conversations.android.xmpp.model.jingle.Reason;
import eu.siacs.conversations.xmpp.manager.CompanionManager;

import im.conversations.android.xmpp.model.jingle.Jingle;
import im.conversations.android.xmpp.model.stanza.Iq;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Set;

/**
 * Bridges Jingle RTP call signaling to a web companion browser.
 * The phone does NOT handle WebRTC media — it only relays signaling.
 * Media flows directly between the web browser and the remote XMPP peer.
 */
public class CompanionCallRelay {

    private static final String TAG = "CompanionCallRelay";

    public enum State {
        IDLE, RINGING, ACCEPTED, ACTIVE, TERMINATED
    }

    private final XmppConnectionService service;
    private final Account account;
    private final Jid remoteJid;
    private final String sessionId;
    // volatile for safe publication: these are written on the web-worker thread
    // and read on the XMPP reader thread (answer / trickle-ICE / video-upgrade),
    // so a non-volatile reference could be observed stale or partially-constructed
    // (empty ufrag/pwd in an emitted transport-info). Teardown is handled below
    // (notifyWebTerminated + clearFromManager); full compound-op locking of the
    // RINGING/ACCEPTED/ACTIVE transitions remains a separate change.
    private volatile State state = State.IDLE;
    private volatile RtpContentMap initiatorContentMap;
    private volatile RtpContentMap responderContentMap;
    private volatile String originalSessionUfrag;  // Preserved from initial session, never updated
    private volatile String originalSessionPwd;
    private final java.util.List<String[]> pendingWebCandidates = new java.util.ArrayList<>();
    private volatile boolean contentAddPending = false;
    // Teardown coordination. The web-side "callTerminated" echo must be emitted
    // exactly once even though several paths can terminate a call (web end, peer
    // hang-up, answered-elsewhere, local error) and two of them can fire almost
    // together (both sides hang up). Guarded by terminateLock. This does NOT
    // touch the relay socket / reconnect backoff — call teardown is decoupled
    // from the companion connection lifecycle on purpose.
    private final Object terminateLock = new Object();
    private boolean webTerminationNotified = false;
    // Call-log coordination for WEB-ORIGINATED OUTGOING calls. Such calls have no
    // JingleRtpConnection, so the native writer never logs them — CompanionManager
    // writes the log at teardown. Incoming calls are logged by
    // JingleRtpConnection.writeMessage instead, so outgoing defaults false.
    private volatile boolean outgoing = false;
    // Monotonic timestamp (elapsedRealtime ms) when the call became ACTIVE, used to
    // compute duration when the REMOTE hangs up (the web cannot report it then).
    // 0 = never connected -> logged as a missed/unanswered outgoing call.
    private volatile long activeAtMs = 0L;
    // Write-once guard so the call log is written exactly once no matter which
    // teardown path (web end / remote terminate / error) fires first.
    private final java.util.concurrent.atomic.AtomicBoolean callLogWritten =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public void setContentAddPending(boolean pending) {
        this.contentAddPending = pending;
    }

    private void saveOriginalCredentials(final RtpContentMap contentMap) {
        if (originalSessionUfrag != null) return; // Already saved
        for (final var entry : contentMap.contents.values()) {
            if (entry.transport != null) {
                final String ufrag = entry.transport.getAttribute("ufrag");
                final String pwd = entry.transport.getAttribute("pwd");
                if (ufrag != null && pwd != null) {
                    this.originalSessionUfrag = ufrag;
                    this.originalSessionPwd = pwd;
                    Log.d(TAG, "Saved original session credentials: ufrag=" + ufrag);
                    return;
                }
            }
        }
    }

    public CompanionCallRelay(XmppConnectionService service, Account account,
                              Jid remoteJid, String sessionId) {
        this.service = service;
        this.account = account;
        this.remoteJid = remoteJid;
        this.sessionId = sessionId;
        // Don't push status here — callers push the correct status for the call direction:
        // Outgoing: CompanionManager pushes "finding-device" before creating relay
        // Incoming: handleIncomingOffer pushes "incoming-call"
    }

    private void pushStatus(final String status) {
        try {
            final JSONObject data = new JSONObject();
            data.put("type", "callStatus");
            data.put("sessionId", sessionId);
            data.put("status", status);
            pushToCompanion(data);
        } catch (final Exception e) {
            Log.w(TAG, "Failed to push call status", e);
        }
    }

    public String getSessionId() {
        return sessionId;
    }

    public Account getAccount() {
        return account;
    }

    public boolean isOutgoing() {
        return outgoing;
    }

    public void setOutgoing(final boolean outgoing) {
        this.outgoing = outgoing;
    }

    /** Seconds the call was connected; 0 if it never reached ACTIVE (unanswered). */
    public long getConnectedDurationSeconds() {
        final long at = activeAtMs;
        if (at <= 0) return 0;
        return Math.max(0, (android.os.SystemClock.elapsedRealtime() - at) / 1000L);
    }

    /** True if the call ever became ACTIVE (answered) — distinguishes a connected
     * call from a missed/unanswered one even when the duration rounds to 0s. */
    public boolean wasConnected() {
        return activeAtMs > 0;
    }

    /** Returns true on the FIRST call only, so the call log is written exactly once. */
    public boolean tryMarkCallLogWritten() {
        return callLogWritten.compareAndSet(false, true);
    }

    /**
     * Called when receiving a Jingle session-initiate (incoming call).
     * Converts the offer to SDP and pushes it to the web companion.
     */
    public void handleIncomingOffer(final RtpContentMap contentMap) {
        this.initiatorContentMap = contentMap;
        this.state = State.RINGING;
        saveOriginalCredentials(contentMap);
        pushStatus("incoming-call");
        try {
            final SessionDescription sdp = SessionDescription.of(contentMap, true);
            final Set<Media> media = contentMap.getMedia();
            final JSONObject callData = new JSONObject();
            callData.put("type", "callSdpOffer");
            callData.put("sessionId", sessionId);
            callData.put("sdp", sdp.toString());
            // Include ICE servers directly to avoid separate round-trip
            appendIceServers(callData);
            pushToCompanion(callData);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to convert offer to SDP", e);
            terminate("failed-application");
        }
    }

    /**
     * Called when the web companion accepts the call with an SDP answer.
     * Converts the SDP answer to a Jingle session-accept and sends it.
     */
    public void handleWebAccept(final String sdpAnswer) {
        pushStatus("accepting-call");
        try {
            Log.d(TAG, "Web SDP answer raw:\n" + sdpAnswer);
            final String normalized = normalizeSessionFingerprint(sdpAnswer);
            Log.d(TAG, "Web SDP answer normalized:\n" + normalized);
            final SessionDescription parsed = SessionDescription.parse(normalized);
            RtpContentMap webContentMap = RtpContentMap.of(parsed, false);
            // Check fingerprint in parsed content
            for (final var e : webContentMap.contents.entrySet()) {
                final var t = e.getValue().transport;
                Log.d(TAG, "Parsed content '" + e.getKey() + "' fp="
                        + (t != null && t.getFingerprint() != null)
                        + " ufrag=" + (t != null ? t.getAttribute("ufrag") : "null"));
            }

            // Remap content names to match the initiator's content map
            if (initiatorContentMap != null && !initiatorContentMap.contents.isEmpty()) {
                webContentMap = remapContentNames(webContentMap, initiatorContentMap);
            }

            this.responderContentMap = webContentMap;
            saveOriginalCredentials(webContentMap);

            // Flush any ICE candidates that were queued before we had responder credentials
            flushPendingWebCandidates();

            // Try to use JingleRtpConnection's OMEMO signing
            final var jingleManager = account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.JingleManager.class);
            final var rtpConnection = jingleManager.findRtpConnectionBySessionId(sessionId);
            if (rtpConnection != null) {
                rtpConnection.sendSessionAcceptForCompanion(responderContentMap);
                this.state = State.ACCEPTED;
                pushStatus("connecting");
                Log.d(TAG, "Delegated session-accept to JingleRtpConnection for " + sessionId);
            } else {
                final Iq sessionAccept = responderContentMap.toJinglePacket(
                        Jingle.Action.SESSION_ACCEPT, sessionId);
                sessionAccept.setTo(remoteJid);
                account.getXmppConnection().sendIqPacket(sessionAccept);
                this.state = State.ACCEPTED;
                pushStatus("connecting");
                Log.d(TAG, "Sent unsigned Jingle session-accept for " + sessionId);
            }
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send session-accept", e);
            terminate("failed-application");
        }
    }

    /**
     * Remaps content names in the responder's content map to match the initiator's.
     * Browser uses mid=0,1,2 but Jingle uses "audio","video" etc.
     */
    private static RtpContentMap remapContentNames(
            final RtpContentMap webMap, final RtpContentMap initiatorMap) {
        if (webMap.contents.size() != initiatorMap.contents.size()) {
            Log.w(TAG, "Content count mismatch: web=" + webMap.contents.size()
                    + " initiator=" + initiatorMap.contents.size());
        }
        final var webEntries = new java.util.ArrayList<>(webMap.contents.entrySet());
        final var initEntries = new java.util.ArrayList<>(initiatorMap.contents.entrySet());
        final var remapped = new java.util.LinkedHashMap<String,
                DescriptionTransport<
                        eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription,
                        IceUdpTransportInfo>>();
        for (int i = 0; i < Math.min(webEntries.size(), initEntries.size()); i++) {
            final String initName = initEntries.get(i).getKey();
            final var webValue = webEntries.get(i).getValue();
            remapped.put(initName, webValue);
            Log.d(TAG, "Remapped content '" + webEntries.get(i).getKey() + "' -> '" + initName + "'");
        }
        return new RtpContentMap(webMap.group != null ? initiatorMap.group : null, remapped);
    }

    /**
     * Called when the web companion rejects the call.
     */
    public void handleWebReject() {
        sendSessionTerminate(new Reason.Decline());
        this.state = State.TERMINATED;
        clearFromManager();
    }

    /**
     * Called when the web companion ends the call.
     */
    public void handleWebEnd() {
        Log.d(TAG, "handleWebEnd: sending session-terminate to " + remoteJid + " session=" + sessionId);
        sendSessionTerminate(new Reason.Success());
        // Also send JMI finish so remote's other devices are notified
        try {
            account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.JingleMessageManager.class)
                    .finish(remoteJid, sessionId, new Reason.Success());
        } catch (final Exception e) {
            Log.w(TAG, "Failed to send JMI finish", e);
        }
        this.state = State.TERMINATED;
        clearFromManager();
    }

    /**
     * Called when the web sends an SDP offer for an outgoing call.
     * Converts to Jingle session-initiate and sends.
     */
    public void handleWebSdpOffer(final String sdpOffer) {
        try {
            // Browser puts fingerprint at session level but setup at media level.
            // Jingle parser needs both in the same scope. Copy fingerprint to media level.
            final String normalizedSdp = normalizeSessionFingerprint(sdpOffer);
            Log.d(TAG, "Parsing normalized SDP offer (" + normalizedSdp.length() + " chars)");
            final SessionDescription parsed = SessionDescription.parse(normalizedSdp);
            Log.d(TAG, "SDP parsed: " + parsed.media.size() + " media lines");
            final RtpContentMap contentMap = RtpContentMap.of(parsed, true);
            Log.d(TAG, "RtpContentMap created: " + contentMap.contents.size() + " contents");
            this.initiatorContentMap = contentMap;
            saveOriginalCredentials(contentMap);
            final Iq iq = contentMap.toJinglePacket(Jingle.Action.SESSION_INITIATE, sessionId);
            iq.setTo(remoteJid);
            // Check if fingerprint is present in content map
            for (final var entry : contentMap.contents.entrySet()) {
                final var transport = entry.getValue().transport;
                if (transport != null) {
                    final var fp = transport.getFingerprint();
                    Log.d(TAG, "Content '" + entry.getKey() + "' fingerprint: " + (fp != null ? fp.getAttribute("hash") + "=" + fp.getAttribute("fingerprint") : "MISSING"));
                    Log.d(TAG, "Content '" + entry.getKey() + "' ufrag: " + transport.getAttribute("ufrag") + " pwd: " + transport.getAttribute("pwd"));
                }
            }
            final var future = account.getXmppConnection().sendIqPacket(iq);
            com.google.common.util.concurrent.Futures.addCallback(future,
                    new com.google.common.util.concurrent.FutureCallback<Iq>() {
                        @Override public void onSuccess(Iq result) {
                            Log.d(TAG, "session-initiate IQ result: " + result.getType());
                            // Remote acknowledged - now show "Ringing"
                            state = State.RINGING;
                            pushStatus("ringing");
                        }
                        @Override public void onFailure(Throwable t) {
                            Log.e(TAG, "session-initiate IQ failed: " + t.getMessage());
                            terminate("failed-application");
                        }
                    }, androidx.core.content.ContextCompat.getMainExecutor(service));
            // Stay on "finding-device" until remote acknowledges
            Log.d(TAG, "Sent Jingle session-initiate for outgoing web call to " + remoteJid);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send session-initiate", e);
            e.printStackTrace();
            terminate("failed-application");
        }
    }

    /**
     * Called when the remote peer accepts our outgoing call (Jingle session-accept).
     * Converts the answer to SDP and pushes to web.
     */
    public void handleRemoteSessionAccept(final RtpContentMap contentMap) {
        this.responderContentMap = contentMap;
        this.state = State.ACTIVE;
        // Stamp the connect time so a remote hang-up can still log a correct duration.
        this.activeAtMs = android.os.SystemClock.elapsedRealtime();
        // Save original session credentials (never update these)
        saveOriginalCredentials(contentMap);
        pushStatus("connecting");
        try {
            final SessionDescription sdp = SessionDescription.of(contentMap, false);
            // Normalize: ensure fingerprint is at media level for browser compatibility
            final String sdpStr = normalizeSessionFingerprint(sdp.toString());
            Log.d(TAG, "Relaying session-accept SDP to web (" + sdpStr.length() + " chars)");
            final JSONObject data = new JSONObject();
            data.put("type", "callAccepted");
            data.put("sessionId", sessionId);
            data.put("sdp", sdpStr);
            pushToCompanion(data);
            Log.d(TAG, "session-accept pushed to web");
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay session-accept to web", e);
        }
    }

    /**
     * Called when the web sends an ICE candidate.
     * Relays it as a Jingle transport-info stanza.
     */
    public void handleWebIceCandidate(final String candidate, final String sdpMid,
                                       final int sdpMLineIndex) {
        try {
            if (candidate == null || candidate.isEmpty()) return;
            // For incoming calls, candidates arrive before SDP answer sets responderContentMap.
            // Queue them and flush after handleWebAccept sets the credentials.
            if (responderContentMap == null && initiatorContentMap != null && state == State.RINGING) {
                pendingWebCandidates.add(new String[]{candidate, sdpMid, String.valueOf(sdpMLineIndex)});
                Log.d(TAG, "Queued web ICE candidate (waiting for SDP answer), total=" + pendingWebCandidates.size());
                return;
            }
            sendWebIceCandidate(candidate, sdpMid, sdpMLineIndex);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay ICE candidate from web", e);
        }
    }

    private void sendWebIceCandidate(final String candidate, final String sdpMid,
                                       final int sdpMLineIndex) {
        // Don't send ICE candidates to remote once content-add has been initiated
        // Transport-info with changed credentials triggers false ICE restart on the remote,
        // corrupting its have-local-offer state. BUNDLE handles media over existing transport.
        if (contentAddPending) {
            Log.d(TAG, "Blocking web ICE candidate (contentAddPending) mid=" + sdpMid);
            return;
        }
        // Also check: if the candidate has a ufrag that doesn't match our session,
        // suppress it to prevent ICE restart detection on the remote
        if (candidate != null && candidate.contains("ufrag")) {
            final RtpContentMap credMap = responderContentMap != null ? responderContentMap : initiatorContentMap;
            if (credMap != null && !credMap.contents.isEmpty()) {
                final var firstTransport = credMap.contents.values().iterator().next().transport;
                if (firstTransport != null) {
                    final String sessionUfrag = firstTransport.getAttribute("ufrag");
                    if (sessionUfrag != null && !candidate.contains("ufrag " + sessionUfrag)) {
                        Log.d(TAG, "Suppressing ICE candidate with changed ufrag");
                        return;
                    }
                }
            }
        }
        final IceUdpTransportInfo transport = new IceUdpTransportInfo();
        final eu.siacs.conversations.xml.Element candidateEl = new eu.siacs.conversations.xml.Element("candidate");
        parseSdpCandidate(candidate, candidateEl);
        transport.addChild(candidateEl);
        // Use current credentials from content map
        final RtpContentMap credentialSource = responderContentMap != null ? responderContentMap : initiatorContentMap;
        if (credentialSource != null) {
            final var entry = credentialSource.contents.get(sdpMid);
            if (entry != null && entry.transport != null) {
                transport.setAttribute("ufrag", entry.transport.getAttribute("ufrag"));
                transport.setAttribute("pwd", entry.transport.getAttribute("pwd"));
            }
        }
        final Iq iq = new Iq(Iq.Type.SET);
        iq.setTo(remoteJid);
        final Jingle jingle = iq.addExtension(
                new Jingle(Jingle.Action.TRANSPORT_INFO, sessionId));
        final eu.siacs.conversations.xml.Element content =
                new eu.siacs.conversations.xml.Element("content");
        content.setAttribute("creator", "initiator");
        content.setAttribute("name", sdpMid != null ? sdpMid : "0");
        content.addChild(transport);
        jingle.addChild(content);
        account.getXmppConnection().sendIqPacket(iq);
    }

    private void flushPendingWebCandidates() {
        if (pendingWebCandidates.isEmpty()) return;
        Log.d(TAG, "Flushing " + pendingWebCandidates.size() + " pending web ICE candidates");
        for (final String[] c : pendingWebCandidates) {
            try {
                sendWebIceCandidate(c[0], c[1], Integer.parseInt(c[2]));
            } catch (final Exception e) {
                Log.w(TAG, "Failed to flush pending ICE candidate", e);
            }
        }
        pendingWebCandidates.clear();
    }

    /**
     * Called when the remote peer sends ICE candidates via Jingle transport-info.
     * Converts them to SDP format and pushes to web companion.
     */
    public void handleRemoteIceCandidates(final RtpContentMap contentMap) {
        try {
            int count = 0;
            // Build index of content names from initiator map for correct sdpMLineIndex
            final java.util.List<String> contentNames = initiatorContentMap != null
                ? new java.util.ArrayList<>(initiatorContentMap.contents.keySet())
                : new java.util.ArrayList<>(contentMap.contents.keySet());
            for (final var entry : contentMap.contents.entrySet()) {
                final String mid = entry.getKey();
                final int mLineIndex = contentNames.indexOf(mid);
                final var transport = entry.getValue().transport;
                if (transport == null) continue;
                for (final var candidate : transport.getCandidates()) {
                    final String sdpCandidate = candidateToSdp(candidate);
                    Log.d(TAG, "Relaying ICE candidate to web: mid=" + mid + " idx=" + mLineIndex + " " + sdpCandidate);
                    final JSONObject data = new JSONObject();
                    data.put("type", "callIceCandidate");
                    data.put("sessionId", sessionId);
                    data.put("sdpMid", mid);
                    data.put("sdpMLineIndex", mLineIndex >= 0 ? mLineIndex : 0);
                    data.put("candidate", sdpCandidate);
                    pushToCompanion(data);
                    count++;
                }
            }
            Log.d(TAG, "Relayed " + count + " ICE candidates to web");
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay remote ICE candidates", e);
        }
    }

    /**
     * Called when the remote peer terminates the call.
     */
    public void handleRemoteTerminate(final String reason) {
        this.state = State.TERMINATED;
        notifyWebTerminated(reason);
        clearFromManager();
    }

    public void terminate(final String reason) {
        this.state = State.TERMINATED;
        sendSessionTerminate(new Reason.Success());
        notifyWebTerminated(reason);
        clearFromManager();
    }

    /**
     * Deliver the single "callTerminated" echo to the web. Guarded by
     * terminateLock so duplicate or concurrent terminates (both sides hang up,
     * a peer session-terminate arriving after the web already ended) notify the
     * web UI exactly once instead of re-pushing a stale teardown.
     */
    private void notifyWebTerminated(final String reason) {
        synchronized (terminateLock) {
            if (webTerminationNotified) return;
            webTerminationNotified = true;
        }
        // Map Jingle reasons to user-friendly status
        String status = "ended";
        if (reason != null) {
            final String r = reason.toLowerCase();
            if (r.contains("busy")) status = "busy";
            else if (r.contains("decline")) status = "declined";
            else if (r.contains("connectivity")) status = "connectivity-error";
            else if (r.contains("security")) status = "security-error";
            else if (r.contains("failed") || r.contains("application")) status = "application-error";
            else if (r.contains("success")) status = "ended";
        }
        try {
            final JSONObject data = new JSONObject();
            data.put("type", "callTerminated");
            data.put("sessionId", sessionId);
            data.put("reason", status);
            pushToCompanion(data);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to notify web of call termination", e);
        }
    }

    /**
     * Drop this relay from CompanionManager's activeCallRelay slot once it has
     * terminated, so a dead call can't intercept late/duplicate Jingle packets
     * or read as a phantom active call. Identity-guarded on the manager side, so
     * a newer call that started meanwhile is never cleared.
     */
    private void clearFromManager() {
        try {
            account.getXmppConnection().getManager(CompanionManager.class)
                    .clearActiveCallRelayIfCurrent(this);
        } catch (final Exception ignored) {}
    }

    private void sendSessionTerminate(final Reason reason) {
        try {
            final Iq iq = new Iq(Iq.Type.SET);
            iq.setTo(remoteJid);
            final Jingle jingle = iq.addExtension(
                    new Jingle(Jingle.Action.SESSION_TERMINATE, sessionId));
            jingle.setReason(reason, null);
            account.getXmppConnection().sendIqPacket(iq);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send session-terminate", e);
        }
    }

    private void pushToCompanion(final JSONObject data) {
        final CompanionManager cm = account.getXmppConnection()
                .getManager(CompanionManager.class);
        cm.pushCallSignaling(data);
    }

    /**
     * Appends cached ICE servers to the JSON data (non-blocking).
     * The proactive warm-up in CompanionManager ensures results are usually cached.
     */
    private void appendIceServers(final JSONObject data) {
        try {
            final var future = account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.ExternalServiceDiscoveryManager.class)
                    .getIceServers();
            if (!future.isDone()) return;
            final var iceServers = future.get();
            if (iceServers != null && !iceServers.isEmpty()) {
                final JSONArray servers = new JSONArray();
                for (final var server : iceServers) {
                    final JSONObject s = new JSONObject();
                    final JSONArray urls = new JSONArray();
                    for (final String url : server.urls) urls.put(url);
                    s.put("urls", urls);
                    if (server.username != null && !server.username.isEmpty())
                        s.put("username", server.username);
                    if (server.password != null && !server.password.isEmpty())
                        s.put("credential", server.password);
                    servers.put(s);
                }
                data.put("iceServers", servers);
                Log.d(TAG, "Included " + servers.length() + " ICE servers in offer");
            }
        } catch (final Exception e) {
            Log.d(TAG, "Could not include ICE servers: " + e.getMessage());
        }
    }

    /**
     * Converts a Jingle ICE candidate to an SDP candidate string.
     */
    private static String candidateToSdp(final IceUdpTransportInfo.Candidate c) {
        // Format: candidate:foundation component protocol priority ip port typ type
        final StringBuilder sb = new StringBuilder();
        sb.append("candidate:");
        sb.append(c.getAttribute("foundation")).append(' ');
        sb.append(c.getAttribute("component")).append(' ');
        sb.append(c.getAttribute("protocol")).append(' ');
        sb.append(c.getAttribute("priority")).append(' ');
        sb.append(c.getAttribute("ip")).append(' ');
        sb.append(c.getAttribute("port")).append(' ');
        sb.append("typ ").append(c.getAttribute("type"));
        final String relAddr = c.getAttribute("rel-addr");
        final String relPort = c.getAttribute("rel-port");
        if (relAddr != null && relPort != null) {
            sb.append(" raddr ").append(relAddr);
            sb.append(" rport ").append(relPort);
        }
        final String generation = c.getAttribute("generation");
        if (generation != null) {
            sb.append(" generation ").append(generation);
        }
        return sb.toString();
    }

    /**
     * Parses an SDP candidate string into Jingle candidate attributes.
     * Format: candidate:foundation component protocol priority ip port typ type [raddr addr] [rport port] [generation gen]
     */
    private static void parseSdpCandidate(final String sdpCandidate, final eu.siacs.conversations.xml.Element c) {
        final String candidate = sdpCandidate.startsWith("candidate:") ? sdpCandidate : "candidate:" + sdpCandidate;
        final String[] parts = candidate.split("\\s+");
        if (parts.length < 8) return;
        c.setAttribute("foundation", parts[0].replace("candidate:", ""));
        c.setAttribute("component", parts[1]);
        c.setAttribute("protocol", parts[2]);
        c.setAttribute("priority", parts[3]);
        c.setAttribute("ip", parts[4]);
        c.setAttribute("port", parts[5]);
        // parts[6] should be "typ"
        c.setAttribute("type", parts[7]);
        // Parse optional attributes
        for (int i = 8; i < parts.length - 1; i += 2) {
            switch (parts[i]) {
                case "raddr" -> c.setAttribute("rel-addr", parts[i + 1]);
                case "rport" -> c.setAttribute("rel-port", parts[i + 1]);
                case "generation" -> c.setAttribute("generation", parts[i + 1]);
                case "ufrag" -> { /* skip - transport element has the authoritative ufrag */ }
                case "network-id", "network-cost" -> { /* ignore browser-specific */ }
            }
        }
    }

    /**
     * Browsers put a=fingerprint at session level and a=setup at media level.
     * The Jingle SDP parser needs both in the same scope (media level).
     * This copies the session-level fingerprint into each media section.
     */
    public static String normalizeSessionFingerprintStatic(final String sdp) {
        return normalizeSessionFingerprint(sdp);
    }

    private static String normalizeSessionFingerprint(final String sdp) {
        String sessionFingerprint = null;
        for (final String line : sdp.split("\r\n")) {
            if (line.startsWith("a=fingerprint:")) {
                sessionFingerprint = line;
                break;
            }
            if (line.startsWith("m=")) break; // reached media section
        }
        if (sessionFingerprint == null) return sdp;

        final StringBuilder result = new StringBuilder();
        boolean inMedia = false;
        boolean mediaHasFingerprint = false;
        for (final String line : sdp.split("\r\n")) {
            if (line.startsWith("m=")) {
                inMedia = true;
                mediaHasFingerprint = false;
            }
            if (inMedia && line.startsWith("a=fingerprint:")) {
                mediaHasFingerprint = true;
            }
            // Insert session fingerprint before a=setup in media section
            if (inMedia && !mediaHasFingerprint && line.startsWith("a=setup:")) {
                result.append(sessionFingerprint).append("\r\n");
                mediaHasFingerprint = true;
            }
            result.append(line).append("\r\n");
        }
        return result.toString();
    }

    /**
     * Called when the web companion wants to add video (content-add).
     * Parses the new SDP offer and sends a Jingle content-add to the remote peer.
     */
    public void handleWebContentAdd(final String newSdp) {
        try {
            final String normalized = normalizeSessionFingerprint(newSdp);
            final SessionDescription parsed = SessionDescription.parse(normalized);
            final RtpContentMap fullContentMap = RtpContentMap.of(parsed, true);

            // Find new content not in the existing initiator map (the video content)
            final var newContents = new java.util.LinkedHashMap<String,
                    DescriptionTransport<
                            eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription,
                            IceUdpTransportInfo>>();
            for (final var entry : fullContentMap.contents.entrySet()) {
                final String name = entry.getKey();
                if (initiatorContentMap == null || !initiatorContentMap.contents.containsKey(name)) {
                    // Keep the browser's mid as the content name (e.g. "1")
                    // so transport-info candidates with sdpMid="1" match
                    newContents.put(name, entry.getValue());
                }
            }

            if (newContents.isEmpty()) {
                Log.w(TAG, "No new content found in content-add SDP");
                return;
            }

            // Build updated BUNDLE group listing ALL content names (existing + new)
            // Android's native content-add always includes the full group
            final java.util.List<String> allNames = new java.util.ArrayList<>();
            if (initiatorContentMap != null) {
                allNames.addAll(initiatorContentMap.contents.keySet());
            }
            allNames.addAll(newContents.keySet());
            final var group = eu.siacs.conversations.xmpp.jingle.stanzas.Group.ofSdpString(
                    "BUNDLE " + String.join(" ", allNames));

            final RtpContentMap contentAdd = new RtpContentMap(group, newContents);

            // Use JingleRtpConnection to send the content-add if available
            final var jingleManager = account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.JingleManager.class);
            final var rtpConnection = jingleManager.findRtpConnectionBySessionId(sessionId);
            if (rtpConnection != null) {
                rtpConnection.sendContentAddForCompanion(contentAdd);
                Log.d(TAG, "Delegated content-add to JingleRtpConnection for " + sessionId);
            } else {
                final Iq iq = contentAdd.toJinglePacket(Jingle.Action.CONTENT_ADD, sessionId);
                iq.setTo(remoteJid);
                account.getXmppConnection().sendIqPacket(iq);
                Log.d(TAG, "Sent content-add directly for " + sessionId);
            }

            // Update initiator content map to include the new content with updated group
            final var merged = new java.util.LinkedHashMap<>(
                    initiatorContentMap != null ? initiatorContentMap.contents : java.util.Collections.emptyMap());
            merged.putAll(newContents);
            this.initiatorContentMap = new RtpContentMap(group, merged);

        } catch (final Exception e) {
            Log.e(TAG, "Failed to send content-add", e);
        }
    }

    /**
     * Called when the remote peer accepts our content-add (video upgrade).
     * Converts to SDP and pushes to web companion.
     */
    public void handleRemoteContentAccept(final RtpContentMap contentMap) {
        try {
            // Merge the accepted content into the responder map
            final var merged = new java.util.LinkedHashMap<String,
                    DescriptionTransport<
                            eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription,
                            IceUdpTransportInfo>>();
            if (responderContentMap != null) {
                merged.putAll(responderContentMap.contents);
            }
            merged.putAll(contentMap.contents);
            this.responderContentMap = new RtpContentMap(
                    responderContentMap != null ? responderContentMap.group : null, merged);

            // Build a full SDP answer from the merged responder map
            final SessionDescription sdp = SessionDescription.of(responderContentMap, false);
            final String sdpStr = normalizeSessionFingerprint(sdp.toString());

            final JSONObject data = new JSONObject();
            data.put("type", "callContentAccepted");
            data.put("sessionId", sessionId);
            data.put("sdp", sdpStr);
            pushToCompanion(data);
            Log.d(TAG, "Relayed content-accept to web for " + sessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay content-accept to web", e);
        }
    }

    /**
     * Called when the remote peer rejects our content-add.
     * Notifies the web companion.
     */
    public void handleRemoteContentReject() {
        try {
            final JSONObject data = new JSONObject();
            data.put("type", "callContentRejected");
            data.put("sessionId", sessionId);
            pushToCompanion(data);
            Log.d(TAG, "Relayed content-reject to web for " + sessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay content-reject to web", e);
        }
    }

    /**
     * Called when the remote peer wants to add video (incoming content-add).
     * Converts to SDP and pushes to web companion.
     */
    public void handleRemoteContentAdd(final RtpContentMap contentMap) {
        // contentAddPending already set by routeToCompanionCallRelay before this is called
        try {
            // Merge new content into initiator map
            final var merged = new java.util.LinkedHashMap<String,
                    DescriptionTransport<
                            eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription,
                            IceUdpTransportInfo>>();
            if (initiatorContentMap != null) {
                merged.putAll(initiatorContentMap.contents);
            }
            // For BUNDLE: copy audio transport credentials to video content
            // so browser doesn't see different credentials and trigger ICE restart
            String audioUfrag = null, audioPwd = null;
            if (initiatorContentMap != null) {
                for (final var ce : initiatorContentMap.contents.values()) {
                    if (ce.transport != null) {
                        audioUfrag = ce.transport.getAttribute("ufrag");
                        audioPwd = ce.transport.getAttribute("pwd");
                        break;
                    }
                }
            }
            for (final var e : contentMap.contents.entrySet()) {
                if (audioUfrag != null && e.getValue().transport != null) {
                    final IceUdpTransportInfo bundledTransport = new IceUdpTransportInfo();
                    bundledTransport.setAttribute("ufrag", audioUfrag);
                    bundledTransport.setAttribute("pwd", audioPwd);
                    for (final var child : e.getValue().transport.getChildren()) {
                        bundledTransport.addChild(child);
                    }
                    merged.put(e.getKey(), new DescriptionTransport<>(
                            e.getValue().senders, e.getValue().description, bundledTransport));
                } else {
                    merged.put(e.getKey(), e.getValue());
                }
            }
            var updatedGroup = contentMap.group;
            if (updatedGroup == null) {
                updatedGroup = eu.siacs.conversations.xmpp.jingle.stanzas.Group.ofSdpString(
                        "BUNDLE " + String.join(" ", merged.keySet()));
            }
            this.initiatorContentMap = new RtpContentMap(updatedGroup, merged);

            // Push to web immediately - it will auto-accept without user prompt
            // The ICE restart guard in receiveTransportInfo protects the PC state
            final SessionDescription sdp = SessionDescription.of(initiatorContentMap, true);
            final String sdpStr = normalizeSessionFingerprint(sdp.toString());
            final JSONObject data = new JSONObject();
            data.put("type", "callContentAdd");
            data.put("sessionId", sessionId);
            data.put("sdp", sdpStr);
            pushToCompanion(data);
            Log.d(TAG, "Relayed remote content-add to web for " + sessionId
                    + ", initiatorContentMap now has keys=" + initiatorContentMap.contents.keySet());
        } catch (final Exception e) {
            Log.e(TAG, "Failed to relay remote content-add to web", e);
        }
    }

    /**
     * Called when the web companion responds to an incoming content-add.
     */
    public void handleWebContentResponse(final boolean accept, final String sdpAnswer) {
        this.contentAddPending = false;
        try {
            final var jingleManager = account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.JingleManager.class);
            final var rtpConnection = jingleManager.findRtpConnectionBySessionId(sessionId);
            if (rtpConnection != null) {
                if (accept && sdpAnswer != null) {
                    final String normalized = normalizeSessionFingerprint(sdpAnswer);
                    final SessionDescription parsed = SessionDescription.parse(normalized);
                    final RtpContentMap webContentMap = RtpContentMap.of(parsed, false);
                    rtpConnection.acceptContentAddForCompanion(webContentMap);
                } else {
                    rtpConnection.rejectContentAddForCompanion();
                }
            } else {
                // No JingleRtpConnection (outgoing web call via JMI) — send directly
                if (accept && sdpAnswer != null) {
                    sendContentAcceptDirectly(sdpAnswer);
                } else {
                    sendContentRejectDirectly();
                }
            }
            // Update responder map for ICE credential lookup
            // Override new content transport credentials with established session creds
            // to keep BUNDLE transport consistent for ICE candidate relay
            if (accept && sdpAnswer != null) {
                final String normalized = normalizeSessionFingerprint(sdpAnswer);
                final SessionDescription parsed = SessionDescription.parse(normalized);
                final RtpContentMap webContentMap = RtpContentMap.of(parsed, false);
                final var merged = new java.util.LinkedHashMap<>(
                        responderContentMap != null ? responderContentMap.contents : java.util.Collections.emptyMap());
                for (final var e : webContentMap.contents.entrySet()) {
                    if (originalSessionUfrag != null && e.getValue().transport != null) {
                        final IceUdpTransportInfo fixedTransport = new IceUdpTransportInfo();
                        fixedTransport.setAttribute("ufrag", originalSessionUfrag);
                        fixedTransport.setAttribute("pwd", originalSessionPwd);
                        for (final var child : e.getValue().transport.getChildren()) {
                            fixedTransport.addChild(child);
                        }
                        merged.put(e.getKey(), new DescriptionTransport<>(
                                e.getValue().senders, e.getValue().description, fixedTransport));
                    } else {
                        merged.put(e.getKey(), e.getValue());
                    }
                }
                this.responderContentMap = new RtpContentMap(
                        responderContentMap != null ? responderContentMap.group : null, merged);
            }
            Log.d(TAG, "Web content-add response: accept=" + accept + " for " + sessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to handle web content response", e);
        }
    }

    private void sendContentAcceptDirectly(final String sdpAnswer) {
        Log.w(TAG, "sendContentAcceptDirectly called, sdp length=" + (sdpAnswer != null ? sdpAnswer.length() : 0));
        Log.w(TAG, "initiatorContentMap keys=" + (initiatorContentMap != null ? initiatorContentMap.contents.keySet() : "null"));
        Log.w(TAG, "responderContentMap keys=" + (responderContentMap != null ? responderContentMap.contents.keySet() : "null"));
        try {
            final String normalized = normalizeSessionFingerprint(sdpAnswer);
            final SessionDescription parsed = SessionDescription.parse(normalized);
            final RtpContentMap webContentMap = RtpContentMap.of(parsed, false);
            Log.w(TAG, "webContentMap keys=" + webContentMap.contents.keySet());
            // Find the new video content (not in existing responder map)
            final var acceptContents = new java.util.LinkedHashMap<String,
                    DescriptionTransport<
                            eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription,
                            IceUdpTransportInfo>>();
            // Match by media type against the pending content-add
            if (initiatorContentMap != null) {
                for (final var initEntry : initiatorContentMap.contents.entrySet()) {
                    final var media = initEntry.getValue().description != null
                            ? initEntry.getValue().description.getMedia() : null;
                    if (media == null) continue;
                    // Check if this is a new content (video)
                    boolean isNew = responderContentMap == null
                            || responderContentMap.contents.values().stream()
                                .noneMatch(dt -> dt.description != null && media.equals(dt.description.getMedia()));
                    if (!isNew) continue;
                    // Find matching web content by media type
                    for (final var webEntry : webContentMap.contents.entrySet()) {
                        final var webMedia = webEntry.getValue().description != null
                                ? webEntry.getValue().description.getMedia() : null;
                        if (media.equals(webMedia)) {
                            // Use ESTABLISHED session credentials for BUNDLE consistency.
                            // Browser renegotiation may generate new ufrag/pwd, but the remote
                            // already has our original credentials from session-accept/initiate.
                            final var origTransport = webEntry.getValue().transport;
                            final IceUdpTransportInfo strippedTransport = new IceUdpTransportInfo();
                            String bundleUfrag = origTransport.getAttribute("ufrag");
                            String bundlePwd = origTransport.getAttribute("pwd");
                            if (originalSessionUfrag != null && originalSessionPwd != null) {
                                bundleUfrag = originalSessionUfrag;
                                bundlePwd = originalSessionPwd;
                                Log.d(TAG, "Using established session credentials for direct content-accept: ufrag=" + originalSessionUfrag);
                            }
                            strippedTransport.setAttribute("ufrag", bundleUfrag);
                            strippedTransport.setAttribute("pwd", bundlePwd);
                            // Always use ACTPASS so the remote's addContent() replaces it
                            // with the correct peerDtlsSetup, ensuring BUNDLE consistency
                            final var fp = origTransport.getFingerprint();
                            if (fp != null) {
                                fp.setAttribute("setup", "actpass");
                                strippedTransport.addChild(fp);
                            }
                            // Remap video header extension IDs to avoid BUNDLE conflicts with audio
                            final var fixedDescription = remapHeaderExtensions(
                                    webEntry.getValue().description, initiatorContentMap);
                            acceptContents.put(initEntry.getKey(), new DescriptionTransport<>(
                                    webEntry.getValue().senders,
                                    fixedDescription,
                                    strippedTransport));
                            break;
                        }
                    }
                }
            }
            if (acceptContents.isEmpty()) {
                Log.w(TAG, "No matching content for direct content-accept");
                return;
            }
            // Include the BUNDLE group from the remote's content-add
            final var group = initiatorContentMap != null ? initiatorContentMap.group : null;
            Log.w(TAG, "content-accept group=" + (group != null ? group.toString() : "null"));
            final RtpContentMap contentAcceptMap = new RtpContentMap(group, acceptContents);
            final Iq iq = contentAcceptMap.toJinglePacket(
                    im.conversations.android.xmpp.model.jingle.Jingle.Action.CONTENT_ACCEPT, sessionId);
            iq.setTo(remoteJid);
            // Log the XML for debugging
            final String xml = iq.toString();
            Log.w(TAG, "content-accept XML (" + xml.length() + "): " + xml.substring(0, Math.min(1000, xml.length())));
            for (final var ac : acceptContents.entrySet()) {
                Log.w(TAG, "  content name=" + ac.getKey()
                        + " ufrag=" + ac.getValue().transport.getAttribute("ufrag")
                        + " senders=" + ac.getValue().senders
                        + " media=" + (ac.getValue().description != null ? ac.getValue().description.getMedia() : "null")
                        + " fp_setup=" + (ac.getValue().transport.getFingerprint() != null ? ac.getValue().transport.getFingerprint().getSetup() : "null"));
            }
            account.getXmppConnection().sendIqPacket(iq);
            Log.d(TAG, "Sent direct content-accept for " + sessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send direct content-accept", e);
        }
    }

    private void sendContentRejectDirectly() {
        try {
            final Iq iq = new Iq(Iq.Type.SET);
            iq.setTo(remoteJid);
            final var jingle = iq.addExtension(new im.conversations.android.xmpp.model.jingle.Jingle(
                    im.conversations.android.xmpp.model.jingle.Jingle.Action.CONTENT_REJECT, sessionId));
            account.getXmppConnection().sendIqPacket(iq);
            Log.d(TAG, "Sent direct content-reject for " + sessionId);
        } catch (final Exception e) {
            Log.e(TAG, "Failed to send direct content-reject", e);
        }
    }

    /**
     * Remap RTP header extension IDs in a video description to avoid conflicts
     * with existing audio descriptions in the BUNDLE group.
     * In BUNDLE, the same ID must map to the same URI across all media.
     */
    private static eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription remapHeaderExtensions(
            final eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription videoDesc,
            final RtpContentMap existingContentMap) {
        if (videoDesc == null || existingContentMap == null) return videoDesc;
        try { return doRemapHeaderExtensions(videoDesc, existingContentMap); }
        catch (final Exception e) { Log.e(TAG, "Header extension remap failed (" + e.getClass().getSimpleName() + ": " + e.getMessage() + "), using original"); return videoDesc; }
    }

    private static eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription doRemapHeaderExtensions(
            final eu.siacs.conversations.xmpp.jingle.stanzas.RtpDescription videoDesc,
            final RtpContentMap existingContentMap) {
        // Collect header extension numericID→URI mapping from AUDIO contents only
        // IDs may have direction suffix like "2/recvonly" - strip to get numeric part
        final var audioNumIdToUri = new java.util.HashMap<String, String>();
        final var audioNumIdToFullId = new java.util.HashMap<String, String>();
        int maxId = 0;
        for (final var entry : existingContentMap.contents.values()) {
            if (entry.description == null) continue;
            if (entry.description.getMedia() != Media.AUDIO) continue;
            for (final var child : entry.description.getChildren()) {
                if ("rtp-hdrext".equals(child.getName())) {
                    final String fullId = child.getAttribute("id");
                    final String uri = child.getAttribute("uri");
                    if (fullId != null && uri != null) {
                        final String numId = fullId.contains("/") ? fullId.substring(0, fullId.indexOf('/')) : fullId;
                        audioNumIdToUri.put(numId, uri);
                        audioNumIdToFullId.put(numId, fullId);
                        try { maxId = Math.max(maxId, Integer.parseInt(numId)); } catch (NumberFormatException ignored) {}
                    }
                }
            }
        }
        if (audioNumIdToUri.isEmpty()) return videoDesc;
        // Build URI→numericID mapping from audio (for reuse of same URIs)
        final var uriToNumId = new java.util.HashMap<String, String>();
        for (final var e : audioNumIdToUri.entrySet()) {
            uriToNumId.put(e.getValue(), e.getKey());
        }
        // Rebuild children list with remapped header extension IDs
        // (Elements may be immutable, so replace the children list entirely)
        final var newChildren = new java.util.ArrayList<eu.siacs.conversations.xml.Element>();
        int nextId = maxId + 1;
        for (final var child : videoDesc.getChildren()) {
            if ("rtp-hdrext".equals(child.getName())) {
                final String fullId = child.getAttribute("id");
                final String uri = child.getAttribute("uri");
                if (fullId == null || uri == null) {
                    newChildren.add(child);
                    continue;
                }
                final String numId = fullId.contains("/") ? fullId.substring(0, fullId.indexOf('/')) : fullId;
                final String dirSuffix = fullId.contains("/") ? fullId.substring(fullId.indexOf('/')) : "";
                String newFullId = fullId;
                if (uriToNumId.containsKey(uri)) {
                    newFullId = uriToNumId.get(uri) + dirSuffix;
                } else if (audioNumIdToUri.containsKey(numId)) {
                    final String newId = String.valueOf(nextId++);
                    Log.d(TAG, "Remapped video hdrext id=" + fullId + " → " + newId + dirSuffix + " for " + uri);
                    newFullId = newId + dirSuffix;
                }
                // Create new element with remapped ID
                final var newExt = new eu.siacs.conversations.xml.Element("rtp-hdrext", child.getNamespace());
                newExt.setAttribute("id", newFullId);
                newExt.setAttribute("uri", uri);
                newChildren.add(newExt);
            } else {
                newChildren.add(child);
            }
        }
        videoDesc.setChildren(newChildren);
        return videoDesc;
    }

    public Jid getRemoteJid() {
        return remoteJid;
    }
}
