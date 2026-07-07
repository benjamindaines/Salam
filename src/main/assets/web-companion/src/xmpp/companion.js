/**
 * Companion protocol handler over direct WebSocket to phone.
 * All messages are JSON. Encrypted payloads use AES-256-GCM.
 * Uses request IDs to correlate responses.
 */

import { encrypt, decrypt, decryptBinary, decryptInflate, inflateBytes } from '../crypto/session.js';
import { base64ToBytes } from '../crypto/pairing.js';

let reqCounter = 0;

// Wall-clock max for an in-flight streamed media fetch. Wide because a 30MB
// file over a flaky link can legitimately take a minute. Cancellation
// (`AbortSignal` on requestMedia) is the normal teardown path; this is just
// the safety valve for a phone that disconnected without saying eof.
const MEDIA_STREAM_TIMEOUT_MS = 120_000;

function base64ToBlob(b64, mimeType) {
    return new Blob([base64ToBytes(b64)], { type: mimeType });
}

export class CompanionProtocol {
    constructor(connection, sessionKey) {
        this.conn = connection;
        this.sessionKey = sessionKey;
        this.onMessage = null;
        this.onSessionEnd = null;
        this._pendingRequests = new Map(); // reqId -> {resolve, reject, timeout}
        // Streamed responses (chunked media). Separate from _pendingRequests
        // because their resolution is deferred until the eof:true chunk —
        // intermediate chunks must accumulate into the entry, not resolve it.
        this._pendingStreams = new Map(); // reqId -> {chunks, mime, totalBytes, resolve, reject, timeout, messageId}

        this.conn.onMessage = (data) => this._handleMessage(data);
        this.conn.onBinary = (buf) => this._handleBinary(buf);
    }

    async fetchConversations(knownSigs) {
        // Send knownSigs ONLY when non-empty -> the phone returns a per-row delta.
        // Omitting it (full pull / forceFull / old phone) makes the phone return
        // the full list with no sigDelta marker -> web takes the full-replace path.
        return this._sendEncryptedRequest({
            action: 'sync',
            type: 'conversations',
            ...(knownSigs && Object.keys(knownSigs).length ? { knownSigs } : {}),
        });
    }

    /**
     * Bulk delta sync on reconnect — returns conversation list + messages
     * newer than each conversation's lastKnown.msgTs. Allows the web to
     * catch up without re-fetching the full history per chat.
     *
     * lastKnown shape: { [convUuid]: { msgTs: number } }
     * knownSigs (optional, non-empty): per-conv row signatures — the phone
     * then returns only changed rows + removed[] (sigDelta:true) instead of
     * the full conversation list, exactly like fetchConversations.
     */
    async syncDelta(lastKnown, knownSigs) {
        const req = {
            action: 'sync',
            type: 'delta',
            lastKnown: lastKnown || {}
        };
        if (knownSigs && Object.keys(knownSigs).length) req.knownSigs = knownSigs;
        return this._sendEncryptedRequest(req);
    }

    /**
     * Asks the phone to replay push events with seq > lastSeq that the
     * client missed while disconnected. Falls back with catchUpTooOld
     * if the gap is bigger than the server's ring buffer.
     */
    async catchUp(lastSeq) {
        return this._sendEncryptedRequest({
            action: 'catchUp',
            lastSeq: lastSeq || 0
        });
    }

    async fetchMessages(conversationUuid, before, limit = 30, knownOwnAvatarHash, tailSig) {
        const req = {
            action: 'sync',
            type: 'messages',
            conversation: conversationUuid,
            limit,
            before: before || -1
        };
        // Own-avatar 304: when we already hold this account's avatar, the
        // phone answers with ownAvatarHash only (no ~10KB base64 re-upload).
        if (knownOwnAvatarHash) req.knownOwnAvatarHash = knownOwnAvatarHash;
        // Tail etag: the sig the phone returned with our last full tail. On
        // match it replies {unchanged:true} + volatile scalars instead of
        // re-shipping the 50-message window. Callers must only send it when
        // their local copy of that tail is actually painted/available.
        if (tailSig) req.tailSig = tailSig;
        return this._sendEncryptedRequest(req);
    }

    async requestThumbnail(messageId, conversationUuid) {
        return this._sendEncryptedRequest({
            action: 'thumbnail', messageId, conversation: conversationUuid
        });
    }

    async loadMoreMessages(conversationUuid, before) {
        return this._sendEncryptedRequest({
            action: 'loadMoreMessages',
            conversation: conversationUuid,
            before: before || -1
        });
    }

    /**
     * Ask the phone for the slice of messages centred on a specific
     * message UUID — used by jump-to-message when the search hit is
     * outside the chat's currently-loaded window. The phone returns
     * `{ type: 'messageContext', conversation, targetUuid, messages }`
     * with PAGE_SIZE messages (half before, half after the target).
     */
    async loadMessagesAroundUuid(conversationUuid, messageUuid) {
        return this._sendEncryptedRequest({
            action: 'loadMessagesAroundUuid',
            conversation: conversationUuid,
            messageUuid
        });
    }

    async sendTextMessage(conversationUuid, body, urlPreview) {
        const payload = {
            action: 'send',
            conversation: conversationUuid,
            body
        };
        if (urlPreview) payload.urlPreview = urlPreview;
        return this._sendEncryptedRequest(payload);
    }

    async forwardMessage(messageUuid, targetConversationUuid) {
        return this._sendEncryptedRequest({
            action: 'forwardMessage',
            messageUuid,
            targetConversation: targetConversationUuid
        });
    }

    async sendFileChunked(conversationUuid, fileName, mimeType, base64Data, onProgress, shouldAbort, viewOnce = false) {
        // 2MB of base64 per chunk. Wire size after encrypt+rewrap (~2.7MB)
        // stays well under the relay's 4MB maxPayload, and the phone appends
        // chunks size-agnostically in arrival order (handleSendFileChunk).
        const CHUNK_SIZE = 2 * 1024 * 1024; // 2MB per chunk
        const totalChunks = Math.ceil(base64Data.length / CHUNK_SIZE);
        // Client-chosen id (namespaced per session on the phone) lets start /
        // chunks / end ride the ordered socket back-to-back: a small file
        // (voice note, most photos) costs ONE awaited round-trip — the end
        // ack, which validates the chunk count — instead of three sequential
        // ones. Bigger files keep a small ack window in flight: acks still
        // provide backpressure and progress, without stop-and-wait's full
        // RTT of dead air per chunk. Window × wire-chunk stays ~8MB, far
        // under the relay's buffering cap. Aborting (the user's cancel X)
        // stops pushing further chunks and skips End, exactly as before.
        const uploadId = 'w-' + Date.now() + '-' + Math.random().toString(36).slice(2, 10);
        this._sendEncrypted({
            action: 'sendFileStart',
            conversation: conversationUuid,
            fileName, mimeType,
            totalSize: base64Data.length,
            totalChunks,
            viewOnce: !!viewOnce,
            uploadId
        });
        const WINDOW = 3;
        const inflight = [];
        let acked = 0;
        for (let i = 0; i < totalChunks; i++) {
            if (shouldAbort && shouldAbort()) {
                throw new Error('Upload cancelled');
            }
            const chunk = base64Data.slice(i * CHUNK_SIZE, (i + 1) * CHUNK_SIZE);
            const p = this._sendEncryptedRequest({
                action: 'sendFileChunk',
                uploadId, index: i, data: chunk
            }, 60000).then(() => {
                acked++;
                if (onProgress) onProgress(acked / totalChunks);
            });
            p.catch(() => {}); // handled by the awaits below; silence early-reject noise
            inflight.push(p);
            if (totalChunks > WINDOW && inflight.length >= WINDOW) {
                await inflight.shift();
            }
        }
        if (totalChunks > WINDOW) await Promise.all(inflight);
        if (shouldAbort && shouldAbort()) {
            throw new Error('Upload cancelled');
        }
        // End — phone validates all chunks received, assembles file. Tag the
        // reply with our uploadId so the trust-gate retry can re-send just
        // this frame (the phone keeps the staged bytes across the gate).
        const result = await this._sendEncryptedRequest(
                { action: 'sendFileEnd', uploadId }, 60000);
        if (result && typeof result === 'object') result._uploadId = uploadId;
        return result;
    }

    /** Re-send only sendFileEnd after a trust-keys approval — the phone kept
     *  the staged bytes, so the full re-upload is skipped. Short timeout: an
     *  old APK (which discarded the staged copy) or an expired upload never
     *  answers, and the caller falls back to the full re-upload. */
    async retryFileEnd(uploadId) {
        return this._sendEncryptedRequest({ action: 'sendFileEnd', uploadId }, 10000);
    }

    async resendMessage(messageUuid) {
        return this._sendEncryptedRequest({
            action: 'resendMessage',
            uuid: messageUuid
        });
    }

    /**
     * Tell the phone to abort the server-side HTTP upload for an
     * in-flight message. Mirrors the chat-screen "Cancel transmission"
     * action on Android. Used by the upload progress X to short-circuit
     * Phase 3 (phone → XMPP HTTP-Upload server) which can't be stopped
     * by clearing client-side state alone.
     */
    async cancelUpload(messageUuid) {
        return this._sendEncryptedRequest({
            action: 'cancelUpload',
            messageUuid
        });
    }

    sendTyping(conversationUuid, composing) {
        try {
            const { nonce, box } = encrypt(
                JSON.stringify({ action: 'typing', conversation: conversationUuid, composing }),
                this.sessionKey
            );
            this.conn.send({ action: 'typing', encrypted: { nonce, box } });
        } catch { /* ignore */ }
    }

    async fetchContacts(knownDigest) {
        const req = { action: 'contacts' };
        // Roster 304: on a digest match the phone replies {unchanged:true}
        // instead of the full roster with a base64 avatar per contact.
        if (knownDigest) req.knownDigest = knownDigest;
        return this._sendEncryptedRequest(req);
    }

    /**
     * Roster contacts invitable to a group — the phone returns the list
     * already filtered (minus existing members and self), so the invite
     * picker can render it directly without client-side reconciliation.
     */
    async fetchInvitableContacts(conversationUuid) {
        return this._sendEncryptedRequest({
            action: 'invitableContacts', conversation: conversationUuid });
    }

    async startNewChat(jid, account, isGroup = false, addToRoster = false) {
        return this._sendEncryptedRequest({
            action: 'newChat', jid, account, muc: isGroup,
            addToRoster: !isGroup && addToRoster
        });
    }

    async fetchContactInfo(conversationUuid) {
        return this._sendEncryptedRequest({ action: 'contactInfo', conversation: conversationUuid });
    }

    /**
     * Feature Guard arm-time query: ask the phone whether the recipient(s) of
     * this conversation support `feature` ('view-once-media' | 'ephemeral').
     * Resolves to { state: 'SUPPORTED'|'UNTRUSTED'|'NONE'|'FAILED', unsupported: [name,…] }.
     */
    async queryFeatureSupport(conversationUuid, feature) {
        // 15s cap: the phone's connecting-wait is ~8s + a fetch, so a live phone
        // answers well within this; an old phone with no handler fails fast
        // (→ the caller treats it as FAILED and blocks) instead of hanging 30s.
        return this._sendEncryptedRequest({
            action: 'queryFeatureSupport', conversation: conversationUuid, feature
        }, 15000);
    }

    async setFingerprintTrust(conversationUuid, fingerprint, trusted) {
        return this._sendEncryptedRequest({
            action: 'setFingerprintTrust', conversation: conversationUuid,
            fingerprint, trusted
        });
    }

    /** Read-only refresh of the trust gate for a conversation — used by the
     *  trust-keys dialog while waiting for pending key fetches. Returns
     *  `{ ok: true, trustKeysNeeded: { ... } }` when the gate still fires,
     *  `{ ok: true }` when it has cleared. */
    async trustKeysQuery(conversationUuid) {
        return this._sendEncryptedRequest({
            action: 'trustKeysQuery',
            conversation: conversationUuid,
        });
    }

    /** Apply trust decisions from the trust-keys dialog. `ownKeys` and
     *  `foreignKeys` mirror the JSON shape used internally by Android's
     *  TrustKeysActivity:
     *      ownKeys      = { "<fingerprint>": true|false, ... }
     *      foreignKeys  = { "<jid>": { "<fingerprint>": true|false, ... }, ... }
     */
    async trustKeysApprove(conversationUuid, ownKeys, foreignKeys) {
        return this._sendEncryptedRequest({
            action: 'trustKeysApprove',
            conversation: conversationUuid,
            ownKeys: ownKeys || {},
            foreignKeys: foreignKeys || {},
        });
    }

    updateContact(conversationUuid, field, value) {
        this._sendEncrypted({
            action: 'updateContact', conversation: conversationUuid, field, value
        });
    }

    // Disappearing messages: set the 1:1 timer in seconds (0 = off). The phone
    // signals the peer so the indicator shows on both clients.
    setEphemeralTimer(conversationUuid, seconds) {
        this._sendEncrypted({
            action: 'setEphemeralTimer', conversation: conversationUuid, timer: seconds | 0
        });
    }

    clearDevices(accountJid) {
        this._sendEncrypted({ action: 'clearDevices', account: accountJid });
    }

    renameFingerprint(fingerprint, name) {
        this._sendEncrypted({ action: 'renameFingerprint', fingerprint, name });
    }

    async react(messageUuid, reactions) {
        return this._sendEncryptedRequest({ action: 'react', messageUuid, reactions });
    }

    // The three destructive commands RETURN the send verdict (_sendEncrypted
    // is false when the socket is known-dead): a retract/moderate/delete
    // dropped on the floor is lost forever — no resync heals it — so callers
    // must skip their optimistic mutation and tell the user to retry.
    retractMessage(messageUuid, conversationUuid) {
        return this._sendEncrypted({ action: 'retractMessage', messageUuid, conversation: conversationUuid });
    }

    moderateMessage(messageUuid, conversationUuid) {
        return this._sendEncrypted({ action: 'moderateMessage', messageUuid, conversation: conversationUuid });
    }

    deleteForMe(messageUuid, conversationUuid) {
        return this._sendEncrypted({ action: 'deleteForMe', messageUuid, conversation: conversationUuid });
    }


    sendCertDecision(decisionId, choice) {
        this._sendEncrypted({ action: 'certDecision', decisionId, choice });
    }

    submitCaptcha(captchaId, answer) {
        this._sendEncrypted({ action: 'captchaResponse', captchaId, answer });
    }

    cancelCaptcha(captchaId) {
        this._sendEncrypted({ action: 'captchaCancel', captchaId });
    }

    async quoteMessage(messageUuid, conversationUuid) {
        return this._sendEncryptedRequest({ action: 'quoteMessage', messageUuid, conversation: conversationUuid });
    }

    async correctMessage(messageUuid, body, conversationUuid) {
        return this._sendEncryptedRequest({ action: 'correctMessage', messageUuid, body, conversation: conversationUuid });
    }

    async search(query, conversationUuid) {
        const req = { action: 'search', query };
        if (conversationUuid) req.conversation = conversationUuid;
        return this._sendEncryptedRequest(req);
    }

    async setSubject(conversationUuid, subject) {
        return this._sendEncryptedRequest({ action: 'setSubject', conversation: conversationUuid, subject });
    }

    muteConversation(conversationUuid, duration) {
        this._sendEncrypted({ action: 'muteConversation', conversation: conversationUuid, duration });
    }

    unmuteConversation(conversationUuid) {
        this._sendEncrypted({ action: 'unmuteConversation', conversation: conversationUuid });
    }

    setAlwaysNotify(conversationUuid, always) {
        this._sendEncrypted({ action: 'setAlwaysNotify', conversation: conversationUuid, always });
    }

    setRoomConfig(conversationUuid, options) {
        this._sendEncrypted({ action: 'setRoomConfig', conversation: conversationUuid, options });
    }

    togglePinned(conversationUuid) {
        this._sendEncrypted({ action: 'togglePinned', conversation: conversationUuid });
    }

    changeAffiliation(conversationUuid, jid, affiliation) {
        this._sendEncrypted({ action: 'changeAffiliation', conversation: conversationUuid, jid, affiliation });
    }

    // Role change (give/revoke voice). Goes by NICK (per-occupant), unlike affiliation (jid).
    changeRole(conversationUuid, nick, role) {
        this._sendEncrypted({ action: 'changeRole', conversation: conversationUuid, nick, role });
    }

    removeFromRoom(conversationUuid, jid) {
        this._sendEncrypted({ action: 'removeFromRoom', conversation: conversationUuid, jid });
    }

    // XEP-0045 voice requests. Feedback (sent/rejection) comes back as a generic 'toast'.
    requestVoice(conversationUuid) {
        this._sendEncrypted({ action: 'requestVoice', conversation: conversationUuid });
    }

    approveVoiceRequest(conversationUuid, nick) {
        this._sendEncrypted({ action: 'approveVoiceRequest', conversation: conversationUuid, nick });
    }

    declineVoiceRequest(conversationUuid, nick) {
        this._sendEncrypted({ action: 'declineVoiceRequest', conversation: conversationUuid, nick });
    }

    async sendPrivateMessage(conversationUuid, body, counterpart) {
        return this._sendEncryptedRequest({
            action: 'sendPrivateMessage', conversation: conversationUuid, body, counterpart
        });
    }

    changeNick(conversationUuid, nick) {
        this._sendEncrypted({ action: 'changeNick', conversation: conversationUuid, nick });
    }

    async createPrivateGroup(account, name, participants) {
        return this._sendEncryptedRequest({
            action: 'createPrivateGroup', account, name, participants
        });
    }

    async createPublicChannel(account, name, jid) {
        return this._sendEncryptedRequest({
            action: 'createPublicChannel', account, name, jid
        });
    }

    deleteBookmark(jid, account) {
        this._sendEncrypted({ action: 'deleteBookmark', jid, account });
    }

    inviteToGroup(conversationUuid, jid) {
        this._sendEncrypted({ action: 'inviteToGroup', conversation: conversationUuid, jid });
    }

    blockContact(conversationUuid, reportSpam, serverMsgId) {
        const payload = { action: 'blockContact', conversation: conversationUuid };
        if (reportSpam) payload.reportSpam = true;
        if (serverMsgId) payload.serverMsgId = serverMsgId;
        this._sendEncrypted(payload);
    }

    unblockContact(conversationUuid) {
        this._sendEncrypted({ action: 'unblockContact', conversation: conversationUuid });
    }

    addContact(conversationUuid) {
        this._sendEncrypted({ action: 'addContact', conversation: conversationUuid });
    }

    deleteContact(conversationUuid) {
        this._sendEncrypted({ action: 'deleteContact', conversation: conversationUuid });
    }

    destroyRoom(conversationUuid) {
        this._sendEncrypted({ action: 'destroyRoom', conversation: conversationUuid });
    }

    clearHistory(conversationUuid, archive) {
        this._sendEncrypted({ action: 'clearHistory', conversation: conversationUuid, archive });
    }

    archiveConversation(conversationUuid) {
        this._sendEncrypted({ action: 'archiveConversation', conversation: conversationUuid });
    }

    deleteConversation(conversationUuid) {
        this._sendEncrypted({ action: 'deleteConversation', conversation: conversationUuid });
    }

    acceptNonAnonymous(conversationUuid) {
        this._sendEncrypted({ action: 'acceptNonAnonymous', conversation: conversationUuid });
    }

    joinMuc(conversationUuid, password) {
        const payload = { action: 'joinMuc', conversation: conversationUuid };
        if (password) payload.password = password;
        this._sendEncrypted(payload);
    }

    async checkFile(messageId, conversationUuid) {
        return this._sendEncryptedRequest({
            action: 'downloadFile', step: 'check', messageId, conversation: conversationUuid
        });
    }

    async confirmDownload(messageId, conversationUuid) {
        return this._sendEncryptedRequest({
            action: 'downloadFile', step: 'download', messageId, conversation: conversationUuid
        });
    }

    /**
     * Streams a media file from the phone in 64KB chunks (see
     * MEDIA_CHUNK_SIZE on CompanionManager). Each chunk arrives as a
     * binary WS frame; we accumulate them keyed by reqId in _pendingStreams
     * and resolve the promise when the eof chunk lands. Keeps the WS
     * responsive during multi-MB transfers.
     *
     * `options.signal` (AbortSignal): if aborted, sends a `mediaCancel`
     * envelope to the phone so the chunk loop stops sending and rejects
     * the promise locally. Used to tear down in-flight fetches when the
     * user navigates away from the chat.
     */
    async requestMedia(messageId, conversationUuid, options) {
        const signal = options?.signal;
        return new Promise((resolve, reject) => {
            const reqId = 'r' + (++reqCounter);
            if (signal?.aborted) {
                return reject(new Error('aborted'));
            }
            // Fail-fast on a known-dead socket instead of sitting on the full
            // 120 s media-stream timeout for a reply that can never arrive
            // (mirrors _sendEncryptedRequest's guard; the socket-dies-mid-
            // transfer case is covered by cancelPendingRequests()). Otherwise
            // tapping a thumbnail on a zombie bridge hangs the spinner for 2 min.
            if (!this.conn.connected) {
                return reject(new Error('Disconnected'));
            }
            const cleanup = () => {
                clearTimeout(timeout);
                this._pendingStreams.delete(reqId);
                if (signal) signal.removeEventListener('abort', onAbort);
            };
            const onAbort = () => {
                cleanup();
                // Best-effort: tell the phone to stop streaming. Failure here
                // just wastes bandwidth on chunks the browser will drop.
                try { this._sendEncrypted({ action: 'mediaCancel', reqId }); } catch {}
                reject(new Error('aborted'));
            };
            const timeout = setTimeout(() => {
                cleanup();
                reject(new Error('Media stream timeout'));
            }, MEDIA_STREAM_TIMEOUT_MS);
            this._pendingStreams.set(reqId, {
                messageId, chunks: [], mime: 'application/octet-stream',
                totalBytes: 0, received: 0,
                // Per-chunk download progress callback (received, total). The
                // phone stamps totalBytes on the first chunk header, so the
                // first call already has a denominator. Optional.
                onProgress: options?.onProgress || null,
                resolve: (v) => { cleanup(); resolve(v); },
                reject: (e) => { cleanup(); reject(e); },
                timeout,
            });
            if (signal) signal.addEventListener('abort', onAbort, { once: true });
            const payload = { action: 'media', messageId, conversation: conversationUuid, reqId };
            const { nonce, box } = encrypt(JSON.stringify(payload), this.sessionKey);
            this.conn.send({ action: payload.action, reqId, encrypted: { nonce, box } });
        });
    }

    async requestAvatar(hash) {
        const resp = await this._sendEncryptedRequest({
            action: 'fetchAvatar', hash,
        }, 30000);
        if (!resp || !resp.data) {
            throw new Error(resp?.error || 'Avatar unavailable');
        }
        return base64ToBlob(resp.data, resp.mimeType || 'application/octet-stream');
    }

    /**
     * Batched avatar fetch. Returns a map `{ hash -> Blob }` for every
     * hash the phone has cached. Hashes that aren't cached on the phone
     * are simply absent from the map (no per-hash error). One WS
     * round-trip and one encrypt cycle on the phone replaces N of each.
     */
    async requestAvatars(hashes) {
        if (!Array.isArray(hashes) || hashes.length === 0) return {};
        const resp = await this._sendEncryptedRequest({
            action: 'fetchAvatars', hashes,
        }, 30000);
        if (!resp || !resp.avatars) {
            throw new Error(resp?.error || 'Avatars unavailable');
        }
        const out = {};
        for (const [hash, entry] of Object.entries(resp.avatars)) {
            if (entry && entry.data) {
                out[hash] = base64ToBlob(entry.data, entry.mimeType || 'application/octet-stream');
            }
        }
        return out;
    }

    // === Calling ===

    initiateCall(jid, media, account, sdp) {
        this._sendEncrypted({ action: 'callInitiate', jid, media, account, sdp });
    }

    acceptCall(sessionId, sdp) {
        this._sendEncrypted({ action: 'callAccept', sessionId, sdp });
    }

    rejectCall(sessionId) {
        this._sendEncrypted({ action: 'callReject', sessionId });
    }

    endCall(sessionId, duration) {
        this._sendEncrypted({ action: 'callEnd', sessionId, duration: duration || 0 });
    }

    sendCallIceCandidate(sessionId, candidate, sdpMid, sdpMLineIndex) {
        this._sendEncrypted({ action: 'callIceCandidate', sessionId, candidate, sdpMid, sdpMLineIndex });
    }

    requestIceServers() {
        this._sendEncrypted({ action: 'callIceServers' });
    }

    sendCallContentAdd(sessionId, sdp) {
        this._sendEncrypted({ action: 'callContentAdd', sessionId, sdp });
    }

    sendCallContentResponse(sessionId, accept, sdp) {
        this._sendEncrypted({ action: 'callContentResponse', sessionId, accept, sdp });
    }

    // Stories
    async fetchStories(knownFingerprint) {
        const req = { action: 'syncStories' };
        // Stories 304: on a fingerprint match the phone replies
        // {unchanged:true} instead of the full 30-80KB payload.
        if (knownFingerprint) req.knownFingerprint = knownFingerprint;
        return this._sendEncryptedRequest(req);
    }

    markStoryViewed(itemId) {
        this._sendEncrypted({ action: 'markStoryViewed', itemId });
    }

    // Tell the phone a received view-once photo/video has been shown here;
    // it records the per-JID consumption, wipes the file, and relays the
    // spent state back to every paired companion.
    markMediaViewed(messageUuid, conversationUuid) {
        this._sendEncrypted({
            action: 'markMediaViewed',
            messageUuid,
            conversation: conversationUuid,
        });
    }

    deleteStory(itemId) {
        this._sendEncrypted({ action: 'deleteStory', itemId });
    }

    hideStory(contactJid) {
        this._sendEncrypted({ action: 'hideStory', contactJid });
    }

    unhideStory(contactJid) {
        this._sendEncrypted({ action: 'unhideStory', contactJid });
    }

    async replyToStory(contactJid, body) {
        return this._sendEncryptedRequest({ action: 'replyToStory', contactJid, body });
    }

    /**
     * User-initiated signout from the browser. For relay sessions, the
     * "end" envelope is wrapped in a plaintext bufferedEnd outer so the
     * relay can hold it until the phone bridges — covers the case where
     * the phone is offline when the user signs out. For LAN sessions,
     * the inner envelope goes directly over the existing WS.
     *
     * Fire-and-forget: there's no response from the phone, the WS is
     * about to close anyway. The caller should defer its local teardown
     * briefly (see app.js disconnect()) so the send buffer flushes.
     */
    endSession() {
        try {
            const inner = { action: 'end' };
            const { nonce, box } = encrypt(JSON.stringify(inner), this.sessionKey);
            const innerEnvelope = { action: 'end', encrypted: { nonce, box } };
            if (this._relayMode && this.sessionId) {
                // Buffered: relay queues per-sid, drains to phone on bridge.
                this.conn.send({
                    action: 'bufferedEnd',
                    sid: this.sessionId,
                    payload: JSON.stringify(innerEnvelope),
                });
            } else {
                // LAN: direct send over the existing WS.
                this.conn.send(innerEnvelope);
            }
        } catch { /* ignore — local teardown still happens */ }
    }

    /** Inform the phone of this browser's "OS - Browser" label so it can
     *  show it in the linked-devices UI. Fire-and-forget — if it doesn't
     *  arrive the row just shows the device name without the platform. */
    sendClientInfo(platform) {
        if (!platform) return;
        try { this._sendEncrypted({ action: 'clientInfo', platform }); } catch {}
    }

    // Fire-and-forget encrypted send. Returns true only if it was actually put
    // on a live socket, so callers of user-initiated control actions (block,
    // retract, markMediaViewed…) can tell it was dropped and surface feedback /
    // retry rather than silently no-op'ing when the socket is momentarily down.
    _sendEncrypted(payload) {
        if (!this.conn.connected) return false;
        try {
            const { nonce, box } = encrypt(JSON.stringify(payload), this.sessionKey);
            this.conn.send({ action: payload.action, encrypted: { nonce, box } });
            return true;
        } catch { return false; }
    }

    async _sendEncryptedRequest(payload, timeoutMs) {
        // Fail-fast when the underlying socket is already known-dead, so
        // callers don't sit on the 30 s per-request timeout for a reply
        // that can never arrive. cancelPendingRequests() handles the
        // mid-flight case where the socket dies *after* we already sent.
        if (!this.conn.connected) {
            const err = new Error('Disconnected');
            // Fail-fast marker: this request was NEVER written to the wire,
            // so re-sending it carries zero duplicate risk (unlike the same
            // 'Disconnected' rejection from cancelPendingRequests, whose
            // frame may have reached the phone). The outbox keys off this.
            err.neverSent = true;
            throw err;
        }
        const reqId = 'r' + (++reqCounter);
        payload.reqId = reqId;
        const { nonce, box } = encrypt(JSON.stringify(payload), this.sessionKey);
        return new Promise((resolve, reject) => {
            const timeout = setTimeout(() => {
                this._pendingRequests.delete(reqId);
                // The phone never answered over a socket we still believe is
                // live — likely a silent zombie bridge (relay WS up, phone
                // unresponsive). Fire a tight liveness probe so the dead bridge
                // tears down → onClose → _handleDisconnect → blur + reconnect,
                // and the reconnect handshake replays the messages that were
                // missed during the stall, instead of the UI sitting
                // "connected" but stale (the "I sent from my phone and it never
                // showed on web" case). probeIfActive no-ops during the fragile
                // first-sync window so a slow-but-alive phone can't storm.
                try { this.conn.probeIfActive(); } catch {}
                reject(new Error('Request timeout'));
            }, timeoutMs || 30000);
            this._pendingRequests.set(reqId, { resolve, reject, timeout });
            this.conn.send({
                action: payload.action,
                reqId,
                encrypted: { nonce, box }
            });
        });
    }

    /**
     * Reject every in-flight request and stream. Called by the app
     * layer when the WebSocket closes so awaiters fail immediately
     * instead of hanging until their 30 s / 60 s per-request timeout.
     */
    cancelPendingRequests(reason) {
        const err = new Error(reason || 'Disconnected');
        for (const req of this._pendingRequests.values()) {
            clearTimeout(req.timeout);
            try { req.reject(err); } catch {}
        }
        this._pendingRequests.clear();
        for (const stream of this._pendingStreams.values()) {
            clearTimeout(stream.timeout);
            try { stream.reject(err); } catch {}
        }
        this._pendingStreams.clear();
    }

    /**
     * Decrypt and route a binary WS frame — the chunked-media path. Frame
     * layout matches CompanionHttpServer.sendEncryptedBinary:
     *   [2 bytes BE: header length N] [N bytes header JSON]
     *   [24 bytes nonce] [rest: secretbox(payload, nonce, sessionKey)]
     */
    async _handleBinary(buf) {
        try {
            const view = new Uint8Array(buf);
            if (view.length < 2 + 24) return;
            const headerLen = (view[0] << 8) | view[1];
            if (headerLen <= 0 || 2 + headerLen + 24 > view.length) return;
            const headerJson = new TextDecoder().decode(view.subarray(2, 2 + headerLen));
            const header = JSON.parse(headerJson);
            const nonce = view.subarray(2 + headerLen, 2 + headerLen + 24);
            const box = view.subarray(2 + headerLen + 24);

            // Binary JSON frame: the base64-tax-free equivalent of the
            // {"encrypted":{...}} text envelope. header {"t":"j"[,"z":1]} + nonce +
            // box, box = secretbox(header.z ? deflate(json) : json). reqId/seq live
            // INSIDE the decrypted payload, exactly like the text path. DISJOINT
            // from media frames (those carry header.type==='mediaChunk' and never
            // header.t), so this branch runs first and returns before the media path.
            if (header.t === 'j') {
                const jplain = decryptBinary(nonce, box, this.sessionKey);
                if (!jplain) { console.warn('Binary j-frame decrypt failed'); return; }
                if (header.z) {
                    // Compressed => ALWAYS a reqId-correlated response (z is
                    // reqId-gated phone-side), never a live push. Mirror the text
                    // z-branch: resolve/reject the pending request, else DROP — never
                    // fall through to onMessage (a fat response is not a push). The
                    // async inflate is safe here precisely because z is responses-only.
                    let decrypted;
                    try {
                        decrypted = await inflateBytes(jplain);
                    } catch (err) {
                        console.error('Failed to inflate binary j-frame:', err);
                        return;
                    }
                    if (decrypted.reqId && this._pendingRequests.has(decrypted.reqId)) {
                        const req = this._pendingRequests.get(decrypted.reqId);
                        this._pendingRequests.delete(decrypted.reqId);
                        clearTimeout(req.timeout);
                        if (decrypted.error) req.reject(new Error(decrypted.error));
                        else req.resolve(decrypted);
                    } else {
                        console.warn('Compressed binary response with no pending reqId, dropped');
                    }
                    return;
                }
                // Uncompressed => may be a response OR a live push. Decode
                // SYNCHRONOUSLY (JSON.parse, NO await) so push ordering is preserved,
                // then route through the SAME dispatcher as the text sync path.
                let decrypted;
                try {
                    decrypted = JSON.parse(new TextDecoder().decode(jplain));
                } catch (err) {
                    console.error('Failed to parse binary j-frame:', err);
                    return;
                }
                this._dispatchDecrypted(decrypted);
                return;
            }

            const plain = decryptBinary(nonce, box, this.sessionKey);
            if (!plain) {
                // Surface the failure to the awaiting stream so the
                // 120s timeout doesn't hold the entry on retry attempts.
                if (header.reqId && this._pendingStreams.has(header.reqId)) {
                    const stream = this._pendingStreams.get(header.reqId);
                    stream.reject(new Error('Media chunk decrypt failed'));
                }
                console.warn('Binary frame decrypt failed', header);
                return;
            }
            if (header.type === 'mediaChunk' && header.reqId && this._pendingStreams.has(header.reqId)) {
                const stream = this._pendingStreams.get(header.reqId);
                if (header.mimeType) stream.mime = header.mimeType;
                if (header.totalBytes) stream.totalBytes = header.totalBytes;
                // Wrap each decrypted chunk in a Blob immediately so the browser
                // can move the bytes off the JS heap and free the ArrayBuffer.
                // Assembling the final Blob from these Blob refs then avoids the
                // second full-file copy the old array-of-buffers path caused
                // (~2x peak memory on large downloads — enough to OOM a tab).
                stream.received += (plain.byteLength ?? plain.length ?? 0);
                stream.chunks.push(new Blob([plain]));
                if (stream.onProgress && stream.totalBytes > 0) {
                    try { stream.onProgress(stream.received, stream.totalBytes); } catch {}
                }
                if (header.eof) {
                    clearTimeout(stream.timeout);
                    this._pendingStreams.delete(header.reqId);
                    // Integrity gate: the relay is ack-less, so a media chunk lost
                    // to a reconnect blip or a relay buffer drop silently shortens
                    // the reassembled blob. A header-valid but truncated JPEG fires
                    // `load` (not `error`), so it would render as top-strip-then-grey
                    // with no way to notice. Reject a short reassembly so the caller
                    // surfaces a retry instead of caching a broken image. When the
                    // phone omitted totalBytes we can't verify — fall through and
                    // resolve as before.
                    if (stream.totalBytes > 0 && stream.received !== stream.totalBytes) {
                        stream.reject(new Error(
                            'Incomplete media: got ' + stream.received + ' of '
                                + stream.totalBytes + ' bytes'));
                    } else {
                        const blob = new Blob(stream.chunks, { type: stream.mime });
                        stream.resolve({ blob, mimeType: stream.mime, messageId: stream.messageId });
                    }
                } else {
                    // Re-arm as a STALL timeout. A large file (e.g. a 96 MB apk)
                    // legitimately streams for longer than MEDIA_STREAM_TIMEOUT_MS
                    // in total — especially paced by the phone-side backpressure —
                    // so the fixed total timeout killed the still-flowing transfer
                    // mid-stream and surfaced "Could not open". Only a genuine
                    // stall (no chunk for the whole window) aborts now.
                    clearTimeout(stream.timeout);
                    stream.timeout = setTimeout(() => {
                        stream.reject(new Error('Media stream stalled'));
                    }, MEDIA_STREAM_TIMEOUT_MS);
                }
            }
        } catch (err) {
            console.error('Failed to handle binary frame:', err);
        }
    }

    async _handleMessage(data) {
        // Handle session end
        if (data.action === 'end') {
            if (this.onSessionEnd) this.onSessionEnd();
            return;
        }

        // Plain (unencrypted) typed control envelopes from the relay:
        // peer_gone fires when the other side of the bridge disconnects,
        // peer_back fires when it returns inside the grace window. The
        // relay can't encrypt these because it doesn't have the session
        // key — forward to the app layer so it can drive the banner.
        if (data.type === 'peer_gone' || data.type === 'peer_back') {
            if (this.onMessage) this.onMessage(data);
            return;
        }

        // Handle error with reqId
        if (data.error && data.reqId && this._pendingRequests.has(data.reqId)) {
            const req = this._pendingRequests.get(data.reqId);
            this._pendingRequests.delete(data.reqId);
            clearTimeout(req.timeout);
            req.reject(new Error(data.error));
            return;
        }

        // Encrypted message — could be a response or a push
        if (data.encrypted) {
            // Compressed reqId-correlated RESPONSE (delta/history/conv-list/roster).
            // The phone only ever sets z:1 on a response that carries a reqId, never
            // on a live push — so this async detour only resolves a pending request
            // and never touches the ordering-critical push path / onMessage. It is
            // the FIRST branch (before the sync decrypt) because decrypt() would
            // JSON.parse the raw deflate bytes and throw.
            if (data.encrypted.z) {
                let decrypted;
                try {
                    decrypted = await decryptInflate(
                        data.encrypted.nonce, data.encrypted.box, this.sessionKey);
                } catch (err) {
                    console.error('Failed to inflate compressed response:', err);
                    return; // never fall through to onMessage — a fat response is not a push
                }
                if (decrypted.reqId && this._pendingRequests.has(decrypted.reqId)) {
                    const req = this._pendingRequests.get(decrypted.reqId);
                    this._pendingRequests.delete(decrypted.reqId);
                    clearTimeout(req.timeout);
                    if (decrypted.error) req.reject(new Error(decrypted.error));
                    else req.resolve(decrypted);
                } else {
                    console.warn('Compressed response with no pending reqId, dropped');
                }
                return;
            }
            try {
                const decrypted = decrypt(
                    data.encrypted.nonce,
                    data.encrypted.box,
                    this.sessionKey
                );
                // Route through the shared post-decrypt dispatcher (also used by
                // the binary t:'j' frame path) — SYNCHRONOUS, no await before
                // onMessage, so live push ordering is preserved.
                this._dispatchDecrypted(decrypted);
            } catch (err) {
                console.error('Failed to decrypt message:', err);
            }
        }
    }

    /**
     * Route an already-decrypted payload (from the text sync path OR the binary
     * uncompressed t:'j' path): mediaChunk-error sentinel -> reqId response
     * resolve/reject -> sessionDeleteRequest -> else live push (onMessage). Kept as
     * ONE method so the text and binary paths cannot drift (see memory
     * feedback_no_method_shadow). MUST stay fully synchronous — no `await` before
     * onMessage — or binary live pushes would reorder relative to other frames.
     */
    _dispatchDecrypted(decrypted) {
        // Streamed media error envelope still arrives as text JSON
        // (the binary chunk path doesn't carry an error sentinel).
        if (decrypted.type === 'mediaChunk' && decrypted.error
                && decrypted.reqId && this._pendingStreams.has(decrypted.reqId)) {
            const stream = this._pendingStreams.get(decrypted.reqId);
            clearTimeout(stream.timeout);
            this._pendingStreams.delete(decrypted.reqId);
            stream.reject(new Error(decrypted.error));
            return;
        }

        // Check if this is a response to a pending request
        if (decrypted.reqId && this._pendingRequests.has(decrypted.reqId)) {
            const req = this._pendingRequests.get(decrypted.reqId);
            this._pendingRequests.delete(decrypted.reqId);
            clearTimeout(req.timeout);
            if (decrypted.error) {
                // Server reported an error inside the encrypted payload —
                // reject so callers can show a real error UI instead of
                // resolving with an empty/undefined response.
                req.reject(new Error(decrypted.error));
            } else {
                req.resolve(decrypted);
            }
            return;
        }

        // Confirmed-delete from the phone — the user tapped
        // "Sign out" on the phone-side linked-devices list.
        // Send confirmation BEFORE destroying local state (we
        // still need the session key + WS to encrypt the
        // confirm). For relay sessions, wrap the confirm in a
        // bufferedDeleteConfirm so the relay queues it if the
        // phone is currently offline. Then fire onSessionEnd
        // which destroys session + shows the "signed out" UI.
        if (decrypted.action === 'sessionDeleteRequest') {
            try {
                const inner = { action: 'sessionDeleteConfirm', sessionId: decrypted.sessionId };
                const { nonce, box } = encrypt(JSON.stringify(inner), this.sessionKey);
                const innerEnvelope = JSON.stringify({
                    action: 'sessionDeleteConfirm',
                    encrypted: { nonce, box },
                });
                if (this._relayMode) {
                    // Relay-routed: wrap in plaintext outer so
                    // the relay can queue/forward.
                    this.conn.send({
                        action: 'bufferedDeleteConfirm',
                        sid: decrypted.sessionId,
                        payload: innerEnvelope,
                    });
                } else {
                    // LAN: send the inner envelope directly.
                    // We already have it serialized; reparse to
                    // pass through the normal conn.send path.
                    this.conn.send(JSON.parse(innerEnvelope));
                }
            } catch (err) {
                console.warn('Failed to send sessionDeleteConfirm:', err);
            }
            // Brief defer so the send-buffer has a chance to
            // flush before we tear down the WS in destroySession.
            setTimeout(() => {
                if (this.onSessionEnd) this.onSessionEnd();
            }, 200);
            return;
        }

        // Otherwise it's a push message (real-time chat). Guard the
        // handler SEPARATELY from decryption: a throw inside
        // _handleRealtimeMessage means the frame decrypted fine but
        // failed to render/store. The old code let that bubble into the
        // outer catch below and logged "Failed to decrypt message",
        // hiding real handler bugs AND silently dropping the message.
        // Catch it here with an accurate label so it's diagnosable and
        // can never be mistaken for a crypto failure.
        if (this.onMessage) {
            try {
                this.onMessage(decrypted);
            } catch (err) {
                console.error('Realtime handler threw (decrypted OK, type='
                        + (decrypted && decrypted.type) + '):', err);
            }
        }
    }
}
