/**
 * WebRTC Call Manager for Web Companion.
 * Handles peer connection, media streams, and call state.
 */

function normalizeSdp(sdp) {
    let s = sdp.replace(/\r\n/g, '\n').replace(/\n/g, '\r\n');
    if (!s.endsWith('\r\n')) s += '\r\n';
    return s;
}

function createBlackVideoTrack() {
    const canvas = document.createElement('canvas');
    canvas.width = 640;
    canvas.height = 480;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#000';
    ctx.fillRect(0, 0, 640, 480);
    return canvas.captureStream(1).getVideoTracks()[0];
}

export class CallManager {
    constructor() {
        this.pc = null;
        this.localStream = null;
        this.remoteStream = null;
        this.sessionId = null;
        this.state = 'idle'; // idle, ringing, connecting, active, ended
        this.isVideo = false;
        this.isMuted = false;
        // Video calls carry ONE mutually-exclusive video source, tracked here:
        //   'camera' | 'screen' | 'off' (black tile) | null (audio call).
        // Screen sharing is a mid-call source-switch (getDisplayMedia), never an
        // initiation option. onScreenShareEnded fires when the browser's native
        // "Stop sharing" bar ends the display track — we drop to 'off' (black),
        // NOT the camera. isScreenShare stays as a convenience mirror of
        // videoSource==='screen'.
        this.videoSource = null;
        this.isScreenShare = false;
        this.onScreenShareEnded = null;
        this.callStartTime = null;
        this.onStateChange = null;
        this.onRemoteStream = null;
        this.onIceCandidate = null;
        this._pendingCandidates = [];
        this._localUfrag = null;
    }

    async initPeerConnection(iceServers) {
        // Keep turns: (TURN-over-TLS) — those are exactly the relays that work
        // on UDP- and plain-TCP-blocking corporate/mobile-carrier networks, and
        // dropping them made calls fail there even when a usable relay was
        // offered. Only drop stuns:, which browsers don't support. Cap at 5 (was
        // 3) so a turns: server listed after a few stun: ones isn't cut off.
        const filtered = (iceServers || []).map(s => {
            const urls = Array.isArray(s.urls) ? s.urls : [s.urls];
            const valid = urls.filter(u => u && !u.startsWith('stuns:'));
            return { ...s, urls: valid };
        }).filter(s => s.urls.length > 0).slice(0, 5);
        const config = {
            iceServers: filtered,
            sdpSemantics: 'unified-plan',
            iceCandidatePoolSize: 0
        };
        this.pc = new RTCPeerConnection(config);

        this.pc.onicecandidate = (event) => {
            if (event.candidate && this.onIceCandidate) {
                this.onIceCandidate({
                    candidate: event.candidate.candidate,
                    sdpMid: event.candidate.sdpMid,
                    sdpMLineIndex: event.candidate.sdpMLineIndex
                });
            }
        };

        this.pc.ontrack = (event) => {
            if (!this.remoteStream) {
                this.remoteStream = new MediaStream();
            }
            this.remoteStream.addTrack(event.track);
            if (this.onRemoteStream) {
                this.onRemoteStream(this.remoteStream);
            }
        };

        this._neverConnected = true;

        this.pc.onconnectionstatechange = () => {
            const state = this.pc.connectionState;
            if (state === 'connected') {
                this._neverConnected = false;
                clearTimeout(this._reconnectTimeout);
                this._setState('active');
                if (!this.callStartTime) this.callStartTime = Date.now();
            } else if (state === 'disconnected') {
                // Temporary loss — show reconnecting
                // Android: consent freshness fails after ~30s → FAILED
                if (this.state === 'active' || this.state === 'reconnecting') {
                    this._setState('reconnecting');
                    clearTimeout(this._reconnectTimeout);
                    this._reconnectTimeout = setTimeout(() => {
                        if (this.pc?.connectionState === 'disconnected'
                            || this.pc?.connectionState === 'failed') {
                            this._setState('connectivity-error');
                        }
                    }, 30000);
                }
            } else if (state === 'failed') {
                if (this._neverConnected) {
                    // Never connected — check internet (matching Android's NetworkManager hint)
                    this._setState(navigator.onLine ? 'connectivity-error' : 'no-internet');
                } else {
                    // Was connected, now failed — try ICE restart first
                    try { this.pc.restartIce(); } catch {}
                    // If still fails after restart, ended will be triggered
                    this._setState('reconnecting');
                    setTimeout(() => {
                        if (this.pc?.connectionState === 'failed') {
                            this._setState('ended');
                        }
                    }, 10000);
                }
            } else if (state === 'closed') {
                this._setState('ended');
            }
        };

        // Fallback for engines that don't expose connectionState. On browsers
        // that DO (all current ones), connectionState above is authoritative and
        // drives ICE-restart recovery — so bail here, otherwise this handler's
        // immediate 'ended' on 'failed' races and defeats that restartIce().
        this.pc.oniceconnectionstatechange = () => {
            if (typeof this.pc.connectionState === 'string') return;
            const state = this.pc.iceConnectionState;
            if (state === 'connected' || state === 'completed') {
                this._neverConnected = false;
                clearTimeout(this._reconnectTimeout);
                if (this.state !== 'active') {
                    this._setState('active');
                    if (!this.callStartTime) this.callStartTime = Date.now();
                }
            } else if (state === 'disconnected') {
                if (this.state === 'active' || this.state === 'reconnecting') {
                    this._setState('reconnecting');
                    clearTimeout(this._reconnectTimeout);
                    this._reconnectTimeout = setTimeout(() => {
                        if (this.pc?.iceConnectionState === 'disconnected'
                            || this.pc?.iceConnectionState === 'failed') {
                            this._setState('connectivity-error');
                        }
                    }, 30000);
                }
            } else if (state === 'failed') {
                if (this._neverConnected) {
                    this._setState(navigator.onLine ? 'connectivity-error' : 'no-internet');
                } else {
                    this._setState('ended');
                }
            }
        };
    }

    /**
     * Acquire ONE local video track for the given source. Camera falls back to a
     * black canvas track (the call still negotiates as video) and sets _noLocalCamera
     * so the caller can hide the confusing black self-view. Screen (getDisplayMedia)
     * has NO fallback — it THROWS (NotSupportedError, or NotAllowedError/AbortError
     * when the user cancels the OS picker) so the caller aborts rather than silently
     * opening a camera the user didn't ask for. audio:false — the mic (getUserMedia)
     * stays the call audio; a system-audio track would add a 2nd audio m-line and
     * break the single-audio BUNDLE merge in applyContentAcceptSdp/handleRemoteContentAdd.
     */
    async _acquireVideoTrack(useScreen) {
        if (useScreen) {
            if (!navigator.mediaDevices || !navigator.mediaDevices.getDisplayMedia) {
                throw new DOMException('Screen sharing not supported', 'NotSupportedError');
            }
            const disp = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false });
            for (const a of disp.getAudioTracks()) { try { a.stop(); } catch {} }
            this._noLocalCamera = false;
            return disp.getVideoTracks()[0];
        }
        try {
            const cam = await navigator.mediaDevices.getUserMedia({ video: true });
            this._noLocalCamera = false;
            return cam.getVideoTracks()[0];
        } catch {
            this._noLocalCamera = true;
            return createBlackVideoTrack();
        }
    }

    async getMedia(video) {
        this.localStream = await navigator.mediaDevices.getUserMedia({ audio: true });
        if (video) {
            // Calls always start on the camera (or a black tile if none). Screen
            // is only ever selected later, in-call, via setVideoSource.
            this.localStream.addTrack(await this._acquireVideoTrack(false));
            this.isScreenShare = false;
            this.videoSource = this._noLocalCamera ? 'off' : 'camera';
        } else {
            this._noLocalCamera = false;
            this.isScreenShare = false;
            this.videoSource = null;
        }
        this.isVideo = video;
        return this.localStream;
    }

    async handleIncomingOffer(sdp, iceServers, video) {
        await this.initPeerConnection(iceServers);
        await this.getMedia(video);
        for (const track of this.localStream.getTracks()) {
            this.pc.addTrack(track, this.localStream);
        }
        // Normalize SDP line endings for browser compatibility
        let normalizedSdp = normalizeSdp(sdp);

        await this.pc.setRemoteDescription(new RTCSessionDescription({ type: 'offer', sdp: normalizedSdp }));
        // Apply any pending ICE candidates
        await this._flushPendingCandidates();
        const answer = await this.pc.createAnswer();
        await this.pc.setLocalDescription(answer);
        // Save local ufrag for ICE restart detection during renegotiation
        const ufragMatch = this.pc.localDescription.sdp.match(/a=ice-ufrag:(\S+)/);
        if (ufragMatch) this._localUfrag = ufragMatch[1];
        this._setState('connecting');
        // Return answer immediately - ICE candidates will trickle via onIceCandidate
        const finalSdp = this.pc.localDescription.sdp;
        return finalSdp;
    }

    async createOffer(video, iceServers) {
        await this.initPeerConnection(iceServers);
        // Reset per offer/answer cycle: only the first answer to THIS offer is
        // valid. Guards handleAnswer against a duplicate/stale/replayed answer.
        this._answerApplied = false;
        await this.getMedia(video);
        for (const track of this.localStream.getTracks()) {
            this.pc.addTrack(track, this.localStream);
        }
        const offer = await this.pc.createOffer();
        await this.pc.setLocalDescription(offer);
        const ufragMatch = offer.sdp.match(/a=ice-ufrag:(\S+)/);
        if (ufragMatch) this._localUfrag = ufragMatch[1];
        this._setState('connecting');
        return offer.sdp;
    }

    async handleAnswer(sdp) {
        if (!this.pc) return;
        // setRemoteDescription(answer) is only legal with an outstanding local
        // offer. Guard SYNCHRONOUSLY (before any await) with a flag so a
        // duplicate/stale/replayed answer — including two in the same tick or one
        // arriving during a later video-upgrade renegotiation (which puts the pc
        // back in 'have-local-offer') — can't hit an already-answered/stable pc
        // and throw "Cannot set remote answer in state stable".
        if (this._answerApplied || this.pc.signalingState !== 'have-local-offer') {
            console.warn('Ignoring call answer; state=', this.pc.signalingState, 'applied=', !!this._answerApplied);
            return;
        }
        this._answerApplied = true;
        let normalizedSdp = normalizeSdp(sdp);

        await this.pc.setRemoteDescription(new RTCSessionDescription({ type: 'answer', sdp: normalizedSdp }));
        // Apply any pending ICE candidates
        await this._flushPendingCandidates();
    }

    async addIceCandidate(candidate, sdpMid, sdpMLineIndex) {
        const iceCandidate = { candidate, sdpMid, sdpMLineIndex };
        if (this.pc && this.pc.remoteDescription) {
            // Swallow: a malformed/stale remote candidate must not become an
            // unhandled rejection at the caller (app.js applies these fire-and-
            // forget).
            try { await this.pc.addIceCandidate(new RTCIceCandidate(iceCandidate)); } catch {}
        } else {
            this._pendingCandidates.push(iceCandidate);
        }
    }

    /**
     * Flush buffered remote ICE candidates after setRemoteDescription. Errors
     * are per-candidate: one bad/stale candidate must not abort the loop (which
     * would drop every later candidate and hurt connectivity) or throw.
     */
    async _flushPendingCandidates() {
        for (const c of this._pendingCandidates) {
            try { await this.pc.addIceCandidate(new RTCIceCandidate(c)); } catch {}
        }
        this._pendingCandidates = [];
    }

    toggleMute() {
        if (!this.localStream) return;
        this.isMuted = !this.isMuted;
        for (const track of this.localStream.getAudioTracks()) {
            track.enabled = !this.isMuted;
        }
        return this.isMuted;
    }

    /**
     * Add a video track to an existing audio-only call (the audio->video
     * upgrade). Always camera (or a black tile if none) — screen is only ever
     * selected afterwards, in-call, via setVideoSource.
     */
    async addVideoTrack() {
        if (!this.pc || !this.localStream) throw new Error('No active call');
        const videoTrack = await this._acquireVideoTrack(false);
        this.localStream.addTrack(videoTrack);
        this.pc.addTrack(videoTrack, this.localStream);
        this.isScreenShare = false;
        this.videoSource = this._noLocalCamera ? 'off' : 'camera';
        const offer = await this.pc.createOffer();
        await this.pc.setLocalDescription(offer);
        this.isVideo = true;
        return this.pc.localDescription.sdp;
    }

    /**
     * Set the OUTGOING video source of a call that is already sending video to
     * one of 'camera' | 'screen' | 'off', with NO renegotiation — replaceTrack
     * swaps the source on the existing RTP sender, so the remote's decoder never
     * notices the m-line is unchanged. Sources are mutually exclusive; turning a
     * source off means a BLACK tile (never a surprise camera). Acquire the new
     * track FIRST (so a cancelled screen picker leaves the current source
     * untouched), then swap, then stop the old one. A 'screen' track must be
     * pre-acquired inside the click gesture and passed as preTrack.
     * Returns the resolved mode ('camera'|'screen'|'off') — 'camera' downgrades
     * to 'off' when there's no usable camera — or null if there's no video sender.
     */
    async setVideoSource(mode, preTrack = null) {
        if (!this.pc || !this.localStream) throw new Error('No active call');
        const sender = this.pc.getSenders().find(s => s.track && s.track.kind === 'video');
        if (!sender) return null;
        const oldTrack = sender.track;
        const wasSource = this.videoSource;
        // Disarm the OUTGOING source's native-end handler BEFORE any await, and
        // mark the source in-flight (isScreenShare=false), so a "Stop sharing"
        // that fires mid-switch can't also mutate the sender — its handler no-ops
        // on both the nulled onended and the isScreenShare guard.
        if (oldTrack) { try { oldTrack.onended = null; } catch {} }
        this.isScreenShare = false;
        let newTrack, resolved = mode;
        try {
            if (mode === 'screen') {
                newTrack = preTrack || await this._acquireVideoTrack(true);
                this._noLocalCamera = false;
            } else if (mode === 'camera') {
                newTrack = await this._acquireVideoTrack(false); // sets _noLocalCamera
                if (this._noLocalCamera) resolved = 'off'; // no camera -> black tile
            } else { // 'off'
                newTrack = createBlackVideoTrack();
                this._noLocalCamera = true;
            }
            // Refuse a dead track: replaceTrack on an ended/no-frame capture can
            // hang the sender in some browsers (a minimized-window screen grab).
            if (!newTrack || newTrack.readyState !== 'live') {
                throw new DOMException('Video source track is not live', 'InvalidStateError');
            }
            // Bound the swap: a minimized-window capture can make replaceTrack
            // hang forever; time it out and roll back cleanly instead.
            await this._replaceTrackWithTimeout(sender, newTrack, 4000);
        } catch (e) {
            // Acquisition (a cancelled screen picker) or the swap failed. The old
            // source is still live on the sender, so restore its state + re-arm
            // its native-end handler and don't leak the new track.
            if (newTrack && newTrack !== oldTrack) { try { newTrack.stop(); } catch {} }
            this.videoSource = wasSource;
            this.isScreenShare = (wasSource === 'screen');
            if (this.isScreenShare && oldTrack && oldTrack.readyState === 'live') {
                this._wireScreenEnded(oldTrack);
            }
            throw e;
        }
        // Keep localStream (the self-preview source) in sync with what we send.
        if (oldTrack) {
            this.localStream.removeTrack(oldTrack);
            try { oldTrack.stop(); } catch {}
        }
        this.localStream.addTrack(newTrack);
        this.isScreenShare = (resolved === 'screen');
        this.videoSource = resolved;
        if (this.isScreenShare) this._wireScreenEnded(newTrack);
        return resolved;
    }

    /** replaceTrack, but reject after `ms` so a hung swap can't wedge the call. */
    _replaceTrackWithTimeout(sender, track, ms) {
        let timer;
        const timeout = new Promise((_, reject) => {
            timer = setTimeout(
                () => reject(new DOMException('replaceTrack timed out', 'TimeoutError')), ms);
        });
        return Promise.race([sender.replaceTrack(track), timeout]).finally(() => clearTimeout(timer));
    }

    /**
     * When the browser's native "Stop sharing" bar (or the OS) ends a display
     * track, we DON'T reopen the camera — that would surprise the user with their
     * face on-screen. Instead drop to a black tile ('off') and notify the UI so it
     * repaints the source buttons. The isScreenShare guard (plus setVideoSource
     * nulling this handler before switching away) means it only runs for a screen
     * still live as the current source. setVideoSource is fire-and-forget here; if
     * it throws we still fire the callback so the UI resyncs.
     */
    _wireScreenEnded(track) {
        if (!track) return;
        track.onended = async () => {
            if (this.isScreenShare !== true) return;
            try { await this.setVideoSource('off'); } catch {}
            if (this.onScreenShareEnded) this.onScreenShareEnded();
        };
    }

    /**
     * Apply a remote SDP answer after content-add was accepted.
     * Merges the new video m-line from content-accept with the existing remote description
     * to avoid ICE restart detection on unchanged audio credentials.
     */
    async applyContentAcceptSdp(sdp) {
        if (!this.pc) return;
        let newSdp = normalizeSdp(sdp);


        // Extract new video m-line(s) from the content-accept SDP
        const newSections = newSdp.split(/(?=m=)/);
        const videoSections = newSections.filter(s => s.startsWith('m=video'));

        // Use the current remote description as base (preserves audio exactly as browser expects)
        // After addVideoTrack+createOffer, remoteDescription is the old answer.
        // We need audio from that + video from content-accept.
        const currentRemote = this.pc.remoteDescription?.sdp || '';

        if (videoSections.length === 0 || !currentRemote) {
            await this.pc.setRemoteDescription(new RTCSessionDescription({ type: 'answer', sdp: newSdp }));
            return;
        }

        // The browser is in have-local-offer state (after addVideoTrack+createOffer).
        // The answer's audio must only contain extensions present in the local offer.
        // Build answer: audio from current remote (filtered to match offer) + video from content-accept.

        const localOffer = this.pc.localDescription?.sdp || '';
        // Collect audio extmap URIs from the local offer
        const offerAudioSection = localOffer.split(/(?=m=)/)[1] || ''; // first m= section (audio)
        const offerExtmaps = new Set();
        for (const m of offerAudioSection.matchAll(/a=extmap:\S+ (\S+)/g)) {
            offerExtmaps.add(m[1]);
        }

        let mergedSdp = normalizeSdp(currentRemote);


        // Strip audio extmaps from the answer that aren't in the local offer
        if (offerExtmaps.size > 0) {
            const sections = mergedSdp.split(/(?=m=)/);
            const header = sections[0];
            const rebuilt = [header];
            for (let i = 1; i < sections.length; i++) {
                if (sections[i].startsWith('m=audio')) {
                    // Filter extmap lines to only those in the offer
                    const lines = sections[i].split('\r\n');
                    const filtered = lines.filter(line => {
                        if (!line.startsWith('a=extmap:')) return true;
                        const uri = line.match(/a=extmap:\S+ (\S+)/);
                        return uri && offerExtmaps.has(uri[1]);
                    });
                    rebuilt.push(filtered.join('\r\n'));
                } else {
                    rebuilt.push(sections[i]);
                }
            }
            mergedSdp = rebuilt.join('');
        }

        // Update BUNDLE group to include new video mid(s)
        const newMids = [];
        for (const vs of videoSections) {
            const midMatch = vs.match(/a=mid:(\S+)/);
            if (midMatch) newMids.push(midMatch[1]);
        }
        if (newMids.length > 0) {
            mergedSdp = mergedSdp.replace(
                /a=group:BUNDLE ([^\r\n]+)/,
                (match, existing) => `a=group:BUNDLE ${existing} ${newMids.join(' ')}`
            );
        }

        // Increment session version
        mergedSdp = mergedSdp.replace(
            /^(o=\S+ \d+ )(\d+)( .+)$/m,
            (match, pre, ver, post) => `${pre}${parseInt(ver) + 1}${post}`
        );

        // Copy ICE credentials from audio to video for BUNDLE consistency
        const audioUfrag = mergedSdp.match(/a=ice-ufrag:(\S+)/);
        const audioPwd = mergedSdp.match(/a=ice-pwd:(\S+)/);

        // Append video section(s) with matching audio credentials
        for (let vs of videoSections) {
            vs = normalizeSdp(vs);

            if (audioUfrag) vs = vs.replace(/a=ice-ufrag:\S+/, `a=ice-ufrag:${audioUfrag[1]}`);
            if (audioPwd) vs = vs.replace(/a=ice-pwd:\S+/, `a=ice-pwd:${audioPwd[1]}`);
            mergedSdp += vs;
        }

        // Fix actpass → active in entire SDP (actpass is invalid in answers)
        mergedSdp = mergedSdp.replace(/a=setup:actpass/g, 'a=setup:active');

        await this.pc.setRemoteDescription(new RTCSessionDescription({ type: 'answer', sdp: mergedSdp }));
    }

    /**
     * Handle incoming content-add from remote (they want to add video).
     * Accepts the new SDP offer and returns an answer.
     */
    async handleRemoteContentAdd(sdp) {
        if (!this.pc) throw new Error('No active call');
        // Get video for our side too (camera, or a black tile if none). Use the
        // shared acquirer so _noLocalCamera is set — and record the source so the
        // in-call camera/screen buttons paint correctly (this is the remote-
        // initiated audio->video upgrade; source is always camera, never screen).
        const videoTrack = await this._acquireVideoTrack(false);
        this.localStream.addTrack(videoTrack);
        this.pc.addTrack(videoTrack, this.localStream);
        this.isScreenShare = false;
        this.videoSource = this._noLocalCamera ? 'off' : 'camera';

        // Build offer by appending new video section to the browser's CURRENT remote description.
        // Using a freshly generated SDP would lose existing ICE candidates and trigger ICE restart.
        let normalizedSdp = normalizeSdp(sdp);


        const currentRemote = this.pc.remoteDescription?.sdp || '';
        if (currentRemote) {
            // Extract new video m-line(s) from the content-add SDP
            const newSections = normalizedSdp.split(/(?=m=)/);
            const videoSections = newSections.filter(s => s.startsWith('m=video'));

            if (videoSections.length > 0) {
                let mergedSdp = normalizeSdp(currentRemote);
        

                // Update BUNDLE group to include new video mid(s)
                const newMids = [];
                for (const vs of videoSections) {
                    const midMatch = vs.match(/a=mid:(\S+)/);
                    if (midMatch) newMids.push(midMatch[1]);
                }
                if (newMids.length > 0) {
                    mergedSdp = mergedSdp.replace(
                        /a=group:BUNDLE ([^\r\n]+)/,
                        (match, existing) => `a=group:BUNDLE ${existing} ${newMids.join(' ')}`
                    );
                }

                // Increment session version in o= line for valid renegotiation
                mergedSdp = mergedSdp.replace(
                    /^(o=\S+ \d+ )(\d+)( .+)$/m,
                    (match, pre, ver, post) => `${pre}${parseInt(ver) + 1}${post}`
                );

                // Append video section(s)
                for (const vs of videoSections) {
                    mergedSdp += normalizeSdp(vs);
                }

                normalizedSdp = mergedSdp;
            }
        }

        const prevLocalUfrag = this._localUfrag;
        await this.pc.setRemoteDescription(new RTCSessionDescription({ type: 'offer', sdp: normalizedSdp }));
        const answer = await this.pc.createAnswer();

        // Check if browser changed credentials (would cause ICE restart)
        const answerUfrag = answer.sdp.match(/a=ice-ufrag:(\S+)/);
        if (answerUfrag && prevLocalUfrag && answerUfrag[1] !== prevLocalUfrag) {
            console.warn('BROWSER ICE RESTART DETECTED! Credentials changed from', prevLocalUfrag, 'to', answerUfrag[1]);
        }

        await this.pc.setLocalDescription(answer);
        this._localUfrag = answerUfrag?.[1] || this._localUfrag;
        this.isVideo = true;
        return this.pc.localDescription.sdp;
    }

    /**
     * Remove video track (revert after content-reject).
     */
    removeVideoTrack() {
        if (!this.pc || !this.localStream) return;
        for (const track of this.localStream.getVideoTracks()) {
            try { track.onended = null; } catch {}
            track.stop();
            this.localStream.removeTrack(track);
        }
        // Remove video sender from PeerConnection
        for (const sender of this.pc.getSenders()) {
            if (sender.track && sender.track.kind === 'video') {
                this.pc.removeTrack(sender);
            }
        }
        this.isVideo = false;
        this.isScreenShare = false;
        this.videoSource = null;
    }

    hangup() {
        clearTimeout(this._reconnectTimeout);
        this._cleanup();
        this._setState('ended');
    }

    getCallDuration() {
        if (!this.callStartTime) return '0:00';
        const elapsed = Math.floor((Date.now() - this.callStartTime) / 1000);
        const mins = Math.floor(elapsed / 60);
        const secs = elapsed % 60;
        return mins + ':' + (secs < 10 ? '0' : '') + secs;
    }

    _setState(state) {
        this.state = state;
        // Free the mic/camera the instant a call becomes unrecoverable — do NOT
        // wait on the phone's (ack-less, losable) callTerminated push. A lost
        // push otherwise leaves a HOT MIC (and camera) capturing indefinitely
        // while the UI is frozen on "Connection failed". Mirrors Android's
        // closeWebRTCSessionAfterFailedConnection. 'reconnecting' is recoverable
        // so media is kept; the store dedupes if the call comes back.
        if (state === 'ended' || state === 'connectivity-error' || state === 'no-internet') {
            this._releaseLocalMedia();
        }
        if (this.onStateChange) this.onStateChange(state);
    }

    /** Stop and drop the local capture tracks (releases the mic/camera/screen). */
    _releaseLocalMedia() {
        if (this.localStream) {
            for (const track of this.localStream.getTracks()) {
                try { track.onended = null; } catch {}
                try { track.stop(); } catch {}
            }
            this.localStream = null;
        }
        this.isScreenShare = false;
        this.videoSource = null;
    }

    _cleanup() {
        if (this.localStream) {
            for (const track of this.localStream.getTracks()) {
                try { track.onended = null; } catch {}
                track.stop();
            }
            this.localStream = null;
        }
        if (this.pc) {
            this.pc.close();
            this.pc = null;
        }
        this.remoteStream = null;
        this._pendingCandidates = [];
        this.isScreenShare = false;
        this.videoSource = null;
    }
}
