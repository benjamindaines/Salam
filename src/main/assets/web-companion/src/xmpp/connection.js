/**
 * Direct WebSocket connection to phone's companion server.
 * Detects connection loss via:
 *  - WebSocket onclose (immediate, when TCP RST received)
 *  - navigator.onLine (instant, when OS detects network drop)
 *  - Ping/pong heartbeat (fallback for silent TCP drops, 5s timeout)
 *  - Tab visibility change (probe on return from background)
 */

export class PhoneConnection {
    constructor() {
        this.ws = null;
        this.onMessage = null;
        this.onBinary = null;
        this.onClose = null;
        // Fired when the relay sends {action:'evicted', reason} — another
        // browser tab (same sid) just took our slot. Distinct from onClose
        // so the app can short-circuit its reconnect ladder and show an
        // "Open in another tab" affordance instead of looping forever.
        this.onEvicted = null;
        // Fired on any inbound frame that originated from the PHONE (binary
        // media, relayed phone-side ping, pong, encrypted data) — i.e. proof
        // the phone is bridged + alive. The app uses it to clear a stuck
        // "Waiting for your phone" banner if the relay's peer_back/bridged
        // signal was ever dropped. NOT fired for relay-control frames that mean
        // the phone is absent (waiting / peer_gone / evicted).
        this.onPhoneActivity = null;
        this._connected = false;
        this._evicted = false;
        this._pingInterval = null;
        this._pongTimeout = null;
        this._awaitingPong = false;
        this._onOffline = () => this._handleNetworkLoss();
        this._onVisible = () => this._handleVisibilityChange();
    }

    connect(wsUrl) {
        return new Promise((resolve, reject) => {
            this.ws = new WebSocket(wsUrl);
            // Receive binary frames as ArrayBuffer (chunked-media payloads).
            // The default 'blob' would force an extra async unwrap before we
            // could even inspect the header.
            this.ws.binaryType = 'arraybuffer';
            this.ws.onopen = () => {
                this._connected = true;
                // Do NOT start the heartbeat here. The app runs a heavy
                // handshake + initial sync right after connect(); pinging during
                // it can have the phone's pong delayed past the deadline and tear
                // the socket down mid-sync (reconnect storm). The app calls
                // enableKeepAlive() once the sync genuinely completes. Liveness
                // until then is covered by the per-request 30s timeouts.
                this._addNetworkListeners();
                // Keep a data-frame heartbeat going from the moment we connect —
                // separate from the pong WATCHDOG (which stays off until
                // enableKeepAlive() so a slow first sync can't storm-reconnect).
                // The relay now reaps sockets with ~40s of no traffic, and a proxy
                // in front of it may drop WS pong control-frames, so without an
                // outbound data frame every 15s the relay would kill our socket
                // mid-sync / while idle pre-sync — the "stuck reconnecting" loop.
                this._startBareKeepAlive();
                resolve();
            };
            this.ws.onmessage = (event) => {
                if (event.data instanceof ArrayBuffer) {
                    // Binary frames are bridge traffic (chunked media etc.),
                    // not phone-liveness signals. Don't clear the pong
                    // watchdog on them — the watchdog must wait for an
                    // actual {"type":"pong"} that round-tripped through
                    // the phone, otherwise unrelated server pushes mask a
                    // silently-dead phone. They DO prove the bridge is up,
                    // though, so they count as phone activity for the banner.
                    if (this.onPhoneActivity) { try { this.onPhoneActivity(); } catch {} }
                    if (this.onBinary) this.onBinary(event.data);
                    return;
                }
                try {
                    const data = JSON.parse(event.data);
                    if (data.type === 'pong') {
                        this._clearPong();
                        // Do NOT treat a pong as phone activity. While the phone
                        // is absent (initial pairing wait, or the post-drop grace
                        // window), the RELAY answers our keepalive ping with a
                        // LOCAL pong to keep this browser socket alive (see the
                        // relay's `if (!peerReady && !isBinary) ws.send(PONG)`).
                        // That pong never round-tripped through the phone, so
                        // using it to clear the "Waiting for your phone" banner
                        // falsely reports the phone as back while it's still
                        // offline. Liveness/banner-clear must come from frames
                        // only the phone can produce — encrypted payloads, a
                        // relayed phone ping, or binary media (handled below).
                        return;
                    }
                    // Phone-side keepalive ping, relayed end-to-end. The
                    // browser doesn't need to answer it — it only exists so
                    // the phone keeps its relay socket warm — so swallow it
                    // here instead of leaking it into the protocol layer. It
                    // came FROM the phone, so it's proof the bridge is up.
                    if (data.type === 'ping') {
                        if (this.onPhoneActivity) { try { this.onPhoneActivity(); } catch {} }
                        return;
                    }
                    // Relay told us another browser tab (same sid) just
                    // took our slot. Mark the connection so the upcoming
                    // onclose is recognised as intentional and the app's
                    // reconnect ladder doesn't fire — otherwise we'd just
                    // re-evict the new tab and ping-pong forever. The
                    // higher layer surfaces an "Open in another tab"
                    // banner via onEvicted.
                    if (data.action === 'evicted') {
                        this._evicted = true;
                        if (this.onEvicted) this.onEvicted(data.reason || 'unknown');
                        return;
                    }
                    // Encrypted frames are end-to-end payloads from the phone —
                    // another unambiguous proof the bridge is live. (Relay
                    // control frames like waiting/bridged/peer_gone/peer_back
                    // carry no `encrypted` field, so absence signals never
                    // falsely clear the banner here.)
                    if (data.encrypted && this.onPhoneActivity) {
                        try { this.onPhoneActivity(); } catch {}
                    }
                    if (this.onMessage) this.onMessage(data);
                } catch (err) {
                    console.error('Failed to parse message:', err);
                }
            };
            this.ws.onclose = (ev) => {
                // Log code+reason+wasClean so the post-signout QR refresh
                // loop (and any other reconnect-storm) can be diagnosed
                // from devtools without server-side correlation. 1005
                // ("no status received") means the peer terminated the
                // socket without sending a close frame — usually relay
                // ws.terminate(), heartbeat reap, or an LB tearing an
                // idle-looking socket. wasClean=true means the close
                // handshake completed normally.
                this._teardown();
                // If we got an explicit eviction envelope, onEvicted has
                // already been fired and the app has transitioned to its
                // "open in another tab" state — skip onClose so the
                // reconnect ladder doesn't kick in and re-evict the
                // tab that just took our slot.
                if (this._evicted) return;
                if (this.onClose) this.onClose();
            };
            this.ws.onerror = (err) => {
                reject(err);
            };
        });
    }

    _clearPong() {
        this._awaitingPong = false;
        this._pongMisses = 0;
        if (this._pongTimeout) {
            clearTimeout(this._pongTimeout);
            this._pongTimeout = null;
        }
    }

    // Instant detection: browser knows network dropped
    _handleNetworkLoss() {
        if (!this._connected) return;
        this._teardown();
        try { this.ws.close(); } catch {}
        if (this.onClose) this.onClose();
    }

    // When tab becomes visible again, probe immediately and restore the
    // fast heartbeat cadence. When it goes hidden, stretch the interval —
    // there's no user looking at the chat, the phone has its own ping,
    // and browsers throttle setInterval in hidden tabs anyway so a tighter
    // cadence is wasted work.
    _handleVisibilityChange() {
        if (!this._connected) return;
        // Heartbeat hasn't been enabled yet (still in the initial sync) — don't
        // start pinging / probing on a tab focus change mid-sync.
        if (!this._keepAliveActive) return;
        if (document.visibilityState === 'visible') {
            this._startKeepAlive();
            // Tight-deadline probe instead of _sendPing's 15s heartbeat
            // deadline. After a sleep/wifi-switch the WS can be a zombie
            // (TCP appears OPEN locally, path is dead) — the regular
            // ping happily writes to the broken socket and we wait 15s
            // before reconnect kicks in. probe() forces a 5s deadline
            // so the dead socket surfaces in seconds.
            this.probe();
        } else {
            this._startKeepAlive();
        }
    }

    /**
     * Force a tight-deadline liveness probe. Cancels any in-flight pong
     * watchdog (a stretched-hidden one from before visibilityChange) so
     * a zombie WS is detected within ~5s instead of waiting out the
     * heartbeat cadence. Behaves like _sendPing on success/failure —
     * teardown + onClose if the pong doesn't arrive in time.
     */
    probe(deadlineMs = 5000) {
        if (!this.ws || !this._connected) return;
        this._clearPong();
        try {
            this.ws.send('{"type":"ping"}');
            this._awaitingPong = true;
            this._pongTimeout = setTimeout(() => {
                if (this._awaitingPong && this._connected) {
                    this._teardown();
                    try { this.ws.close(); } catch {}
                    if (this.onClose) this.onClose();
                }
            }, deadlineMs);
        } catch {
            this._teardown();
            if (this.onClose) this.onClose();
        }
    }

    /**
     * Probe ONLY once the post-sync keepalive is active. A per-request
     * timeout (the protocol layer's 30s "Request timeout") is a strong
     * "phone may be a silent zombie" signal — the phone never answered over
     * a socket we still believe is live — but acting on it is only safe past
     * the fragile first-sync window. During that window a slow-but-alive
     * phone can legitimately blow a request's deadline; tearing the socket
     * down then would storm-reconnect (the very thing the disarmed watchdog
     * exists to avoid). `_keepAliveActive` is undefined/false until
     * enableKeepAlive() runs, so this no-ops through the whole initial sync
     * and only bites afterwards, surfacing a dead bridge in ~5s.
     */
    probeIfActive(deadlineMs = 5000) {
        if (!this._keepAliveActive) return;
        this.probe(deadlineMs);
    }

    _sendPing() {
        if (!this.ws || !this._connected) return;
        if (this._awaitingPong) return; // already waiting
        // Pong deadline by attention level. Hidden tabs get a loose 45s
        // (browsers throttle timer callbacks 30s+, so a tight deadline
        // false-fires on the next focus and tears down a healthy socket).
        // A FOCUSED tab — the user is actively waiting and a stale chat is
        // most visible — gets a tighter 10s so a dead bridge surfaces in
        // ~20s (2 misses) instead of ~40s. Visible-but-unfocused keeps the
        // original 20s. The 2-miss requirement below is unchanged in every
        // case, so the first-sync / transient-stall storm protection holds.
        const hidden = typeof document !== 'undefined'
                && document.visibilityState === 'hidden';
        const focused = typeof document !== 'undefined'
                && typeof document.hasFocus === 'function' && document.hasFocus();
        const pongDeadline = hidden ? 45000 : (focused ? 10000 : 20000);
        try {
            this.ws.send('{"type":"ping"}');
            this._awaitingPong = true;
            this._pongTimeout = setTimeout(() => {
                if (!(this._awaitingPong && this._connected)) return;
                // Don't tear down on a SINGLE missed pong. During a heavy first
                // sync the phone is alive but its pong can be delayed past the
                // deadline (big serialized socket writes; the browser busy
                // draining/parsing the sync stalls TCP). Killing the socket here
                // caused a reconnect storm that never let the first sync finish.
                // Require two consecutive misses (~40s) before declaring it dead;
                // any real pong resets the counter. The tight visibility-return
                // probe() is unchanged, so a true zombie is still caught in ~5s.
                this._pongMisses = (this._pongMisses || 0) + 1;
                if (this._pongMisses < 2) {
                    this._awaitingPong = false;
                    this._sendPing();
                    return;
                }
                this._teardown();
                try { this.ws.close(); } catch {}
                if (this.onClose) this.onClose();
            }, pongDeadline);
        } catch {
            this._teardown();
            if (this.onClose) this.onClose();
        }
    }

    // Called by the app once the post-handshake initial sync has genuinely
    // completed over a live socket. Until then the heartbeat stays off so a
    // slow first sync can't trip the pong watchdog and storm-reconnect.
    enableKeepAlive() {
        this._stopBareKeepAlive();
        this._keepAliveActive = true;
        this._startKeepAlive();
    }

    // Lightweight liveness for the pre-sync window: send a data-frame ping every
    // 15s so the relay sees traffic and won't reap us, but do NOT arm the pong
    // watchdog (no teardown), so a slow/stalled first sync can't reconnect-storm.
    // Replaced by the full keepalive (ping + watchdog) once enableKeepAlive runs.
    _startBareKeepAlive() {
        this._stopBareKeepAlive();
        this._bareKeepAliveInterval = setInterval(() => {
            if (this.ws && this._connected) {
                try { this.ws.send('{"type":"ping"}'); } catch {}
            }
        }, 15000);
    }

    _stopBareKeepAlive() {
        if (this._bareKeepAliveInterval) {
            clearInterval(this._bareKeepAliveInterval);
            this._bareKeepAliveInterval = null;
        }
    }

    _startKeepAlive() {
        this._stopKeepAlive();
        const hidden = typeof document !== 'undefined'
                && document.visibilityState === 'hidden';
        // 25s when visible: this ping is forwarded end-to-end THROUGH the phone
        // over its metered link, so match the phone's own ~25s self-ping instead
        // of pinging twice as often for nothing (~40% fewer forwarded pings on the
        // metered leg). Still well inside the relay's 40s reap, and the 5s
        // visibility-return probe() gives fast detection the moment the user
        // interacts. 60s when hidden (battery-friendly).
        const intervalMs = hidden ? 60000 : 25000;
        this._pingInterval = setInterval(() => this._sendPing(), intervalMs);
    }

    _stopKeepAlive() {
        this._stopBareKeepAlive();
        if (this._pingInterval) {
            clearInterval(this._pingInterval);
            this._pingInterval = null;
        }
        this._clearPong();
    }

    _addNetworkListeners() {
        window.addEventListener('offline', this._onOffline);
        document.addEventListener('visibilitychange', this._onVisible);
    }

    _removeNetworkListeners() {
        window.removeEventListener('offline', this._onOffline);
        document.removeEventListener('visibilitychange', this._onVisible);
    }

    _teardown() {
        this._connected = false;
        // Heartbeat is off until the next connect's sync finishes and the app
        // calls enableKeepAlive() again.
        this._keepAliveActive = false;
        this._stopKeepAlive();
        this._removeNetworkListeners();
    }

    send(obj) {
        if (this.ws && this._connected) {
            this.ws.send(JSON.stringify(obj));
        }
    }


    disconnect() {
        this._teardown();
        if (this.ws) {
            this.ws.close();
        }
    }

    get connected() {
        return this._connected;
    }
}
