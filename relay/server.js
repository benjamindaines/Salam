#!/usr/bin/env node
'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { WebSocketServer } = require('ws');

const PORT = parseInt(process.env.PORT || '8080', 10);
// Bind loopback-only by default: the relay is meant to sit behind a TLS
// terminator (nginx, Caddy, Traefik). Exposing the plaintext WS on a public
// interface leaks the phone's JID and the `paired` envelope's phoneKey, and
// invites random clients to dial in. Operators who really want a public bind
// can set HOST=0.0.0.0 explicitly.
const HOST = process.env.HOST || '127.0.0.1';
const ALLOWED_FILE = process.env.ALLOWED_FILE
    || path.join(__dirname, 'allowed_domains.txt');
// Hex-only, per-process HMAC key for hashing PII (JIDs, peer IPs) in logs.
// Rotated on every restart so old logs can't be correlated against new ones.
// Start with LOG_DEBUG=1 to log raw values from boot, or send SIGUSR1 to a
// running process to flip it on for a debugging window (SIGUSR2 turns it back
// off). Never leave debug logging on in production with real users.
let LOG_DEBUG = process.env.LOG_DEBUG === '1';
const LOG_HMAC_KEY = crypto.randomBytes(32);
const HELLO_TIMEOUT_MS = 10_000;

// Process boot timestamp. Captured once at module load (NOT recomputed
// on system clock adjustments — comparisons must be monotonic across a
// single relay process lifetime). Reported to every phone hello via
// `relayInfo` so the phone can detect a relay restart and replay any
// pending deletes it had queued; that's how we avoid persisting the
// pendingDeletes map to disk.
const BOOT_TS = Date.now();

// In-memory queue for confirmed-delete envelopes. Lives only inside
// this process; lost on restart by design (the phone detects the
// restart via BOOT_TS and resends). Per-sid because each session has
// its own delete cycle. Entries persist forever until the phone sends
// `deleteAcknowledged` for that sid — no TTL.
const pendingDeletes = new Map(); // sid → { fromPhone?: string, fromBrowser?: string }
// Cleanup deadline for half-bridged sessions (one side connected, other
// side hasn't joined yet). Reset every time the connected side shows
// activity (see attachRelayHandler), so an actively-waiting browser
// isn't reaped while the user is still scanning. The deadline only
// fires after dead silence — closed tab, dead network — so it serves
// as abandoned-session GC, not as a QR rotation trigger. (The browser
// rotates its QR visual every 60s without touching the WS.)
const PAIRING_TTL_MS = parseInt(process.env.PAIRING_TTL_MS || '120000', 10);
// Resource caps — all tunable via env so an operator with a busier deployment
// can raise them. Defaults are sized for a self-hosted single-user / small
// fleet relay; bumping them is mostly free RAM.
const MAX_PAYLOAD_BYTES = parseInt(process.env.MAX_PAYLOAD_BYTES || String(4 * 1024 * 1024), 10);
const MAX_HELLO_BYTES = parseInt(process.env.MAX_HELLO_BYTES || '4096', 10);
const MAX_SOCKETS_PER_IP = parseInt(process.env.MAX_SOCKETS_PER_IP || '32', 10);
const MAX_SESSIONS = parseInt(process.env.MAX_SESSIONS || '10000', 10);
const MAX_JID_LENGTH = 256;
// Slow-consumer backpressure ceiling. If a peer's WS send buffer grows past
// this, the consumer can't keep up and buffering more would grow the heap until
// the whole worker OOMs — taking down every other bridge on it. We terminate
// the slow peer instead; it reconnects and catches up via the phone's seq-ring.
// Sized well above a normal media burst so a healthy fast consumer is untouched.
const MAX_BUFFERED_BYTES = parseInt(process.env.MAX_BUFFERED_BYTES || String(16 * 1024 * 1024), 10);
// Delete-queue bounds. Entries are deliberately held across teardown for
// reconnect replay (see drainQueuedForRole), so we bound them with a TTL + size
// cap instead — otherwise a client cycling sids without ever acking grows the
// map without limit (memory-exhaustion DoS).
const MAX_PENDING_DELETES = parseInt(process.env.MAX_PENDING_DELETES || '5000', 10);
const PENDING_DELETE_TTL_MS = parseInt(process.env.PENDING_DELETE_TTL_MS || String(24 * 60 * 60 * 1000), 10);
// TOFU pin-store cap (in-memory map + on-disk JSON) against fresh-sid churn.
const MAX_PINNED = parseInt(process.env.MAX_PINNED || '20000', 10);

// Origin allowlist — comma-separated full Origin values (scheme + host + port,
// no trailing slash, exactly as the browser sends them). Native clients (the
// Android app) send no Origin header and are always accepted.
const ALLOWED_ORIGINS = (() => {
    const raw = process.env.ALLOWED_ORIGINS;
    if (!raw) return null;
    const set = new Set(raw.split(',').map(s => s.trim()).filter(Boolean));
    return set.size > 0 ? set : null;
})();
// When one side closes, hold the bridge entry alive for a short window so
// that a transient reconnect (NAT conntrack drop, brief Wi-Fi blip, or the
// phone-side OkHttp client cycling through its 1s→2s→5s→10s backoff) can
// rejoin silently without forcing the peer to tear down too. 30s is wide
// enough to absorb the common 5–10s reconnect bracket plus longer outages
// like a phone changing networks. With the peer_gone push the surviving
// peer is already showing the right banner from second zero, so we no
// longer need to force the surviving side off at grace expiry to make the
// UI reflect reality — they can hang on through a 5-minute wifi blackout
// without ever flashing "Reconnecting".
const RECONNECT_GRACE_MS = parseInt(process.env.RECONNECT_GRACE_MS || '300000', 10);

// Strip the IPv4-mapped IPv6 prefix so 127.0.0.1 and ::ffff:127.0.0.1
// compare equal — Node hands us the latter on dual-stack sockets.
function normalizeIp(ip) {
    if (typeof ip !== 'string' || !ip) return null;
    if (ip.startsWith('::ffff:')) return ip.slice(7);
    return ip;
}

// Trusted reverse proxies — only honor X-Forwarded-For from these source IPs.
// Defaults to loopback so a vanilla `node server.js` behind nginx on the same
// box just works. Additional addresses can be added via TRUSTED_PROXIES as a
// comma-separated list of IPv4/IPv6 literals.
const TRUSTED_PROXIES = (() => {
    const set = new Set(['127.0.0.1', '::1']);
    const extra = process.env.TRUSTED_PROXIES;
    if (extra) {
        for (const raw of extra.split(',')) {
            const ip = normalizeIp(raw.trim());
            if (ip) set.add(ip);
        }
    }
    return set;
})();

function isTrustedProxy(ip) {
    const norm = normalizeIp(ip);
    return norm != null && TRUSTED_PROXIES.has(norm);
}

// Short keyed hash for log output. 40 bits is wide enough to disambiguate
// concurrent sessions in a log file but narrow enough that the line stays
// readable; brute force is bounded by the per-process key rotation.
function hashId(value) {
    if (LOG_DEBUG) return String(value);
    if (value == null) return '-';
    return '~' + crypto.createHmac('sha256', LOG_HMAC_KEY)
        .update(String(value))
        .digest('hex')
        .slice(0, 10);
}

let allowedDomains = new Set();
let allowedJids = new Set();
// Empty/missing whitelist file == open relay. A self-hosted relay used by
// just the operator usually doesn't need a whitelist at all; making them
// seed the file before first pair was the wrong default. The startup log
// makes it obvious if this mode is unintentional in production.
let openRelay = false;

function loadWhitelist() {
    try {
        const raw = fs.readFileSync(ALLOWED_FILE, 'utf8');
        const domains = new Set();
        const jids = new Set();
        for (const rawLine of raw.split(/\r?\n/)) {
            const line = rawLine.replace(/#.*$/, '').trim().toLowerCase();
            if (!line) continue;
            if (line.includes('@')) jids.add(line);
            else domains.add(line);
        }
        allowedDomains = domains;
        allowedJids = jids;
        openRelay = domains.size === 0 && jids.size === 0;
        if (openRelay) {
            console.warn(`[whitelist] ${ALLOWED_FILE} has no entries — relay is OPEN to all JIDs`);
        } else {
            console.log(`[whitelist] loaded ${domains.size} domain(s), ${jids.size} jid(s)`);
        }
    } catch (e) {
        console.error(`[whitelist] failed to load ${ALLOWED_FILE}: ${e.message}`);
        allowedDomains = new Set();
        allowedJids = new Set();
        openRelay = true;
        console.warn(`[whitelist] no whitelist file — relay is OPEN to all JIDs`);
    }
}

function isAllowed(jid) {
    if (openRelay) return true;
    if (typeof jid !== 'string') return false;
    const bare = jid.toLowerCase().split('/')[0];
    if (allowedJids.has(bare)) return true;
    const at = bare.indexOf('@');
    if (at < 0) return false;
    const domain = bare.slice(at + 1);
    return allowedDomains.has(domain);
}

// Accepts a single jid (legacy clients) or an array of jids (multi-account
// clients). Returns the first matching jid so the operator log + pinning
// have a stable identity to record. Returns null when none of the candidates
// pass the allowlist.
function firstAllowed(candidates) {
    if (openRelay) {
        if (Array.isArray(candidates) && candidates.length > 0) return candidates[0];
        return typeof candidates === 'string' ? candidates : null;
    }
    if (Array.isArray(candidates)) {
        for (const j of candidates) {
            if (typeof j === 'string' && isAllowed(j)) return j;
        }
        return null;
    }
    return isAllowed(candidates) ? candidates : null;
}

loadWhitelist();
fs.watchFile(ALLOWED_FILE, { interval: 5_000 }, () => loadWhitelist());
process.on('SIGHUP', () => loadWhitelist());
// Toggle raw-PII logging at runtime so an operator can debug a specific
// incident without restarting the relay (which would lose the in-memory
// sessions Map). USR1 enables, USR2 disables.
process.on('SIGUSR1', () => { LOG_DEBUG = true;  console.warn('[log] LOG_DEBUG ON — raw PII in logs'); });
process.on('SIGUSR2', () => { LOG_DEBUG = false; console.log('[log] LOG_DEBUG OFF — PII hashed in logs'); });

// ===== Identity pinning =====
//
// Each sid pins (jid, ed25519PubKey) on the first authenticated phone hello.
// Pinning is always *recorded* (operator gets a "key changed" log line for
// any after-the-fact audit), but enforcement — actually rejecting a
// mismatched identity — only kicks in when TOFU_ENFORCE=1 is set. The
// default behavior is "rotate the pin on key change with a warning log",
// which avoids tripping up the common dev case (APK reinstall = fresh
// SharedPreferences = new identity key) and the legit case (user deleted
// the session on the phone and re-paired). Survives relay restarts via a
// JSON file alongside the whitelist.
const TOFU_ENFORCE = process.env.TOFU_ENFORCE === '1';
const PINNED_FILE = process.env.PINNED_FILE
    || path.join(__dirname, 'pinned_identities.json');
let pinned = new Map();
let pinnedFlushTimer = null;
// Debounce window for batching multiple new pinnings into a single fs write.
// 250ms catches a typical fresh-pair burst without delaying the durable
// commit long enough that an unlucky crash would lose the new entry.
const PINNED_FLUSH_DEBOUNCE_MS = 250;

function loadPinned() {
    try {
        const raw = JSON.parse(fs.readFileSync(PINNED_FILE, 'utf8'));
        pinned = new Map(Object.entries(raw));
        // Backfill jidLower for entries persisted before that field existed.
        for (const v of pinned.values()) {
            if (v.jidLower == null) v.jidLower = (v.jid || '').toLowerCase();
        }
        console.log(`[pinning] loaded ${pinned.size} pinned identit${pinned.size === 1 ? 'y' : 'ies'}`);
    } catch (e) {
        // First run / file missing — start empty.
        pinned = new Map();
    }
}

function persistPinned() {
    // Coalesce bursts of pinning writes — a fresh-pair only flushes once
    // even if several updates happen within the debounce window.
    if (pinnedFlushTimer) return;
    pinnedFlushTimer = setTimeout(() => {
        pinnedFlushTimer = null;
        // Bound the store: evict oldest pins beyond the cap. With TOFU_ENFORCE
        // off, an evicted device just re-pins (with a warning) on its next
        // connect, so this costs a re-TOFU, never a lockout — and it caps memory
        // + disk against fresh-sid churn.
        if (pinned.size > MAX_PINNED) {
            const entries = [...pinned.entries()]
                .sort((a, b) => (a[1].pinnedAt || 0) - (b[1].pinnedAt || 0));
            const remove = pinned.size - MAX_PINNED;
            for (let i = 0; i < remove; i++) pinned.delete(entries[i][0]);
        }
        try {
            // Write to a temp file then atomically rename, so a crash mid-write
            // can't truncate/corrupt the pin store (which would drop every pin
            // or, under TOFU_ENFORCE, hard-reject legit devices on restart).
            const tmp = PINNED_FILE + '.tmp';
            fs.writeFileSync(tmp, JSON.stringify(Object.fromEntries(pinned), null, 2));
            fs.renameSync(tmp, PINNED_FILE);
        } catch (e) {
            console.error(`[pinning] write failed: ${e.message}`);
        }
    }, PINNED_FLUSH_DEBOUNCE_MS).unref();
}

loadPinned();

// Insert into the delete queue with a timestamp and a hard size cap. Entries
// survive session teardown on purpose (a reconnecting peer replays them), so
// the cap + the periodic TTL sweep below are what keep the map bounded.
function setPendingDelete(sid, slot) {
    slot.ts = Date.now();
    pendingDeletes.set(sid, slot);
    if (pendingDeletes.size > MAX_PENDING_DELETES) {
        let oldestSid = null, oldestTs = Infinity;
        for (const [k, v] of pendingDeletes) {
            if ((v.ts || 0) < oldestTs) { oldestTs = v.ts || 0; oldestSid = k; }
        }
        if (oldestSid !== null && oldestSid !== sid) pendingDeletes.delete(oldestSid);
    }
}
setInterval(() => {
    const cutoff = Date.now() - PENDING_DELETE_TTL_MS;
    for (const [sid, slot] of pendingDeletes) {
        if ((slot.ts || 0) < cutoff) pendingDeletes.delete(sid);
    }
}, Math.min(PENDING_DELETE_TTL_MS, 3600000)).unref();

/**
 * Verify a base64-encoded Ed25519 signature over `nonce` using the
 * 32-byte raw Ed25519 public key (also base64). Returns true on a valid
 * signature, false on anything else — bad encoding, wrong length,
 * verification failure.
 */
function verifyEd25519(pubKeyBase64, nonceBytes, sigBase64) {
    try {
        // JWK form (Node ≥ 16) — base64url of the 32-byte raw public key.
        // Cleaner than the SPKI DER prefix trick and one less place to
        // miscount byte boundaries.
        const x = Buffer.from(pubKeyBase64, 'base64').toString('base64url');
        const pubKey = crypto.createPublicKey({
            key: { kty: 'OKP', crv: 'Ed25519', x },
            format: 'jwk',
        });
        return crypto.verify(null, nonceBytes, pubKey, Buffer.from(sigBase64, 'base64'));
    } catch {
        return false;
    }
}

const sessions = new Map();

// Per-IP socket accounting for the MAX_SOCKETS_PER_IP cap. Keyed by the
// best-effort peer IP (XFF-aware when the immediate peer is trusted).
const socketsByIp = new Map();
function incSocketIp(ip) {
    if (!ip) return;
    socketsByIp.set(ip, (socketsByIp.get(ip) || 0) + 1);
}
function decSocketIp(ip) {
    if (!ip) return;
    const n = (socketsByIp.get(ip) || 0) - 1;
    if (n <= 0) socketsByIp.delete(ip);
    else socketsByIp.set(ip, n);
}

// Best-effort peer IP derivation shared between verifyClient (pre-upgrade)
// and the connection handler (post-upgrade) so per-IP accounting uses the
// same key the connection log shows.
function derivePeerIp(req) {
    const socketIp = normalizeIp(req.socket.remoteAddress);
    if (isTrustedProxy(socketIp)) {
        const xff = req.headers['x-forwarded-for'];
        if (xff) {
            const first = xff.split(',')[0].trim();
            const norm = normalizeIp(first);
            if (norm) return norm;
        }
    }
    return socketIp;
}

// All phone-side rejections collapse to a single generic reason on the wire
// so an unauthenticated attacker can't enumerate the whitelist (or learn
// whether they hit a pinning, signature, or JID problem). The specific
// reason is still in the server log for the operator.
function rejectPhoneHello(ws, internalReason, extra) {
    console.warn(`[reject] phone reason=${internalReason}${extra ? ' ' + extra : ''}`);
    // If a browser is already connected for this sid waiting for the
    // phone to bridge, tell it the phone got rejected so it can surface
    // a real error to the user instead of sitting on "Scan this QR
    // code…" forever. The phone WS gets the generic `hello_rejected`
    // (uniform to defeat probing), the browser gets a slightly more
    // specific `peer_rejected` push naming the bucket — the user holds
    // both ends so PII isn't leaking past them.
    const sid = ws._urlSid;
    if (sid) {
        const entry = sessions.get(sid);
        if (entry && entry.browser && entry.browser.readyState === 1) {
            sendJson(entry.browser, {
                action: 'peer_rejected',
                reason: internalReason,
            });
        }
    }
    return closeWith(ws, 'hello_rejected');
}

function sendJson(ws, obj) {
    try { ws.send(JSON.stringify(obj)); } catch {}
}

function closeWith(ws, reason) {
    // Send the JSON reason so the client (CompanionRelayClient on Android,
    // PhoneConnection in the browser) can react with a real error message,
    // then drop the socket via terminate() once the frame has flushed. We
    // skip the WS close handshake on purpose: rejected helloes are by
    // definition unauthenticated input, and under abuse the close-handshake
    // round-trip is wasted CPU/bandwidth.
    console.log(`[term] reason=${reason} sid=${ws._sid || ws._urlSid || '?'} `
            + `role=${ws._role || '?'} ip=${hashId(ws._peerIp)}`);
    const payload = JSON.stringify({ action: 'error', reason });
    let done = false;
    const finish = () => {
        if (done) return;
        done = true;
        try { ws.terminate(); } catch {}
    };
    try {
        ws.send(payload, finish);
    } catch {
        finish();
        return;
    }
    // Belt-and-braces: if the send callback never fires (socket already
    // half-dead) we still kill the connection promptly.
    setTimeout(finish, 1000).unref();
}

function dropSession(sid, why) {
    const entry = sessions.get(sid);
    if (!entry) return;
    sessions.delete(sid);
    if (entry.ttlTimer) clearTimeout(entry.ttlTimer);
    if (entry.graceTimer) clearTimeout(entry.graceTimer);
    if (entry.browser && entry.browser.readyState <= 1) {
        try { entry.browser.close(1000, why || 'session_ended'); } catch {}
    }
    if (entry.phone && entry.phone.readyState <= 1) {
        try { entry.phone.close(1000, why || 'session_ended'); } catch {}
    }
}

// Application-level keepalive used by the browser's PhoneConnection.
// Terminated locally so the bridge survives the pre-pair window when the
// other peer isn't connected yet, and so pings/pongs don't churn the wire
// once the phone is on the line.
const PING = '{"type":"ping"}';
const PONG = '{"type":"pong"}';

// On-demand liveness probe for the phone socket. The periodic heartbeat
// (HEARTBEAT_MS) is tuned for idle battery, so a half-open phone socket can go
// undetected for up to that long — and anything forwarded to it in the meantime
// (a queued sign-out / delete envelope) is silently lost, leaving the browser's
// "Active"/"Waiting" state stale for ~HEARTBEAT_MS. When we DO have a must-arrive
// envelope for the phone, call this: it pings the socket now and, if no pong
// comes back within PROBE_TIMEOUT_MS, terminates it so its close handler fires
// peer_gone and the phone reconnects + drains the queue within a few seconds
// instead of ~HEARTBEAT_MS. Costs nothing when idle — only runs on real deliveries.
const PROBE_TIMEOUT_MS = parseInt(process.env.PROBE_TIMEOUT_MS || '3000', 10);
// When forwarding a browser→phone payload, treat the phone as suspect if it
// hasn't sent ANY frame in this long. A healthy bridged phone is always fresher
// than this: it app-pings every ~25s (CompanionRelayClient KEEPALIVE_INTERVAL_S)
// and answers forwarded browser pings, both of which bump _lastSeen. A web→phone
// send is a must-arrive reqId request, so probing a stale phone surfaces a
// half-open zombie (readyState still 1) in ~PROBE_TIMEOUT_MS — terminate → close
// → peer_gone → the browser blurs + its request fails fast — instead of the
// browser sitting out its full 30s request timeout while the frame is lost.
const FORWARD_PROBE_STALE_MS = parseInt(process.env.FORWARD_PROBE_STALE_MS || '30000', 10);
function probePhone(entry) {
    const ws = entry && entry.phone;
    if (!ws || ws.readyState !== 1 || ws._probePending) return;
    ws._probePending = true;
    // Liveness is measured by _lastSeen (any received frame), NOT a pong — the
    // proxy in front of some relays drops pong control frames, so a pong-only
    // check would false-terminate a perfectly-alive socket. The phone replies to
    // the delivered envelope with `deleteAcknowledged` (a data frame the proxy
    // forwards), so a real delivery bumps _lastSeen; a dead socket sends nothing.
    const seenBefore = ws._lastSeen || 0;
    try {
        ws.ping();
    } catch {
        ws._probePending = false;
        return;
    }
    setTimeout(() => {
        ws._probePending = false;
        if ((ws._lastSeen || 0) > seenBefore || ws.readyState !== 1) return;
        console.log(`[probe] no traffic after delivery — terminating stale phone socket sid=${ws._sid || '?'}`);
        try { ws.terminate(); } catch {}
    }, PROBE_TIMEOUT_MS).unref();
}

function attachRelayHandler(ws, entry, role) {
    // Seed liveness so a socket that just bridged but hasn't yet sent a frame
    // isn't treated as a stale zombie on the very first forward (would fire a
    // harmless-but-pointless probe). Real frames overwrite this below.
    if (!ws._lastSeen) ws._lastSeen = Date.now();
    ws.on('message', (data, isBinary) => {
        // Any received frame is proof the socket is alive — stamp _lastSeen here,
        // not only on `pong`. During a heavy first sync the phone streams a lot of
        // data and its WS-level pong can get queued behind it (head-of-line
        // blocking on the one TCP stream); and behind a proxy the pong may be
        // dropped entirely. A pong-only liveness check wrongly reaps a busy,
        // perfectly-alive phone — the reconnect storm behind every "Waiting"
        // flash and the sign-out lag. Data frames keep the socket alive.
        ws._lastSeen = Date.now();
        const peerRole = role === 'browser' ? 'phone' : 'browser';
        const peer = entry[peerRole];
        const peerReady = peer && peer.readyState === 1;

        // Any activity from the connected side resets the half-bridged
        // session TTL. Keeps an actively-waiting browser from being
        // reaped at the PAIRING_TTL deadline while the user is still
        // setting up the phone to scan.
        if (!peerReady && entry.ttlTimer) {
            clearTimeout(entry.ttlTimer);
            entry.ttlTimer = setTimeout(() => {
                const e = sessions.get(entry.sid);
                if (!e || (e.browser && e.phone)) return;
                dropSession(entry.sid, 'pairing_timeout');
            }, PAIRING_TTL_MS);
        }

        // Pre-bridge keepalive: with no peer to forward to, the relay itself
        // answers the browser's app-level ping so its 15s pong watchdog
        // doesn't tear the socket down while we wait for the phone to scan.
        // Once the bridge is up we want ping/pong to flow end-to-end —
        // otherwise the phone-side OkHttp socket sees no traffic during
        // idle periods (e.g. right after a file upload) and hits its
        // read-timeout. The phone's own handleMessage already replies with
        // pong, so forwarding is the correct path post-bridge.
        if (!peerReady && !isBinary) {
            const s = data.toString();
            if (s === PING) { try { ws.send(PONG); } catch {} return; }
            if (s === PONG) return;
        }

        // Post-bridge phone keepalive: the phone's own app-ping has no echo
        // end-to-end — the browser swallows relayed pings (connection.js) — so
        // the phone↔relay segment would only see inbound when the BROWSER
        // pings, which slows to 60s while the browser tab is hidden. That
        // forced the phone's stale-watchdog to a loose ~70s. Reflect a pong
        // straight back to the phone for its OWN ping so its segment stays warm
        // at its 25s cadence regardless of the browser's tab state, letting the
        // phone tighten its watchdog to ~50s. Browser liveness is unaffected:
        // it still rides the browser's own ping → phone-pong round-trip (the
        // generic forward below) plus the relay's 40s no-traffic reap. The
        // phone's ping is consumed here (not forwarded) — the browser ignores
        // it anyway, so this also saves a forwarded frame.
        if (peerReady && !isBinary && role === 'phone') {
            const s = data.toString();
            if (s === PING) { try { ws.send(PONG); } catch {} return; }
        }

        // Confirmed-delete intercept. Three envelope actions, all
        // plaintext outer, all small. Snag them BEFORE the generic
        // forward so the relay can queue/clear state per sid.
        //   bufferedDelete         (phone → relay): queue request,
        //                          forward inner payload to browser if
        //                          bridged.
        //   bufferedDeleteConfirm  (browser → relay): queue confirm,
        //                          clear request (browser obviously
        //                          processed), forward inner payload
        //                          to phone if bridged.
        //   deleteAcknowledged     (phone → relay): clear all queued
        //                          state for this sid — the delete
        //                          cycle is done.
        // Auth: outer.sid must match ws._sid so a peer can't queue or
        // ack deletes for someone else's session.
        if (!isBinary && data.length > 20 && data.length < 16384
                // Byte-scan the Buffer directly (Buffer.indexOf) instead of
                // materializing a full String for EVERY small text frame on the
                // hot path — only stringify + parse when a marker is present.
                && (data.indexOf('"bufferedDelete"') >= 0
                    || data.indexOf('"bufferedDeleteConfirm"') >= 0
                    || data.indexOf('"bufferedEnd"') >= 0
                    || data.indexOf('"deleteAcknowledged"') >= 0)) {
            {
                try {
                    const env = JSON.parse(data.toString());
                    const act = env.action;
                    const envSid = env.sid;
                    if (envSid && envSid === ws._sid) {
                        if (act === 'bufferedDelete' && role === 'phone' && typeof env.payload === 'string') {
                            const slot = pendingDeletes.get(envSid) || {};
                            slot.fromPhone = env.payload;
                            setPendingDelete(envSid, slot);
                            console.log(`[delete-queue] enqueue fromPhone sid=${envSid}`);
                            if (entry.browser && entry.browser.readyState <= 1) {
                                try { entry.browser.send(env.payload); } catch {}
                            }
                            // Positive ack back to the phone so the auto-
                            // unlink path on Android has a concrete signal
                            // that the queue actually grabbed the request
                            // — without this the phone can only infer from
                            // absence-of-failure (TCP could swallow bytes
                            // silently if the WS dropped mid-write).
                            sendJson(ws, { action: 'bufferedDeleteAck', sid: envSid });
                            return;
                        }
                        if (act === 'bufferedDeleteConfirm' && role === 'browser' && typeof env.payload === 'string') {
                            const slot = pendingDeletes.get(envSid) || {};
                            slot.fromBrowser = env.payload;
                            delete slot.fromPhone; // browser confirmed → request is done
                            setPendingDelete(envSid, slot);
                            console.log(`[delete-queue] enqueue fromBrowser sid=${envSid}`);
                            if (entry.phone && entry.phone.readyState <= 1) {
                                try { entry.phone.send(env.payload); } catch {}
                                probePhone(entry);
                            }
                            return;
                        }
                        if (act === 'bufferedEnd' && role === 'browser' && typeof env.payload === 'string') {
                            // Browser-initiated signout. Same lifetime
                            // rules as fromPhone delete: held forever
                            // until the phone acks (`deleteAcknowledged`)
                            // or the relay restarts. No bootTs replay
                            // on this direction — the browser has no
                            // persistent UI state to drive it.
                            const slot = pendingDeletes.get(envSid) || {};
                            slot.fromBrowserEnd = env.payload;
                            setPendingDelete(envSid, slot);
                            console.log(`[delete-queue] enqueue fromBrowserEnd sid=${envSid}`);
                            if (entry.phone && entry.phone.readyState <= 1) {
                                try { entry.phone.send(env.payload); } catch {}
                                probePhone(entry);
                            }
                            return;
                        }
                        if (act === 'deleteAcknowledged' && role === 'phone') {
                            console.log(`[delete-queue] ack sid=${envSid}`);
                            pendingDeletes.delete(envSid);
                            return;
                        }
                    }
                } catch {}
            }
        }

        if (peerReady) {
            // Backpressure: if the destination's send buffer is already past the
            // ceiling, it's a slow consumer and buffering this frame too would
            // grow the heap until the worker OOMs — killing every bridge on it.
            // Terminate the slow peer instead; it reconnects and catches up via
            // the phone's seq-ring. (Ordinary slow-network media sync is the
            // benign trigger; a tab that stops reading is the abusive one.)
            if (peer.bufferedAmount > MAX_BUFFERED_BYTES) {
                console.warn(`[backpressure] sid=${entry.sid} peer=${peerRole}`
                        + ` buffered=${peer.bufferedAmount} > ${MAX_BUFFERED_BYTES} — terminating slow consumer`);
                try { peer.terminate(); } catch {}
                return;
            }
            // Don't waste relay CPU deflating binary frames: those are the
            // NaCl-encrypted media chunks, already incompressible (deflate
            // output ≥ input). Text frames (delta/conv-list JSON) still get
            // compressed for the browser leg, where it genuinely shrinks them.
            try { peer.send(data, { binary: isBinary, compress: !isBinary }); } catch {}
            // web→phone must-arrive forward into a possibly half-open zombie
            // phone: if the phone has gone quiet past the keepalive window, probe
            // it so a dead socket is terminated within PROBE_TIMEOUT_MS (→ close
            // → peer_gone → browser blurs + its reqId request fails fast) rather
            // than the browser waiting out its full 30s request timeout on a
            // frame that was silently dropped. probePhone's _probePending guard
            // coalesces concurrent probes, and the staleness gate keeps a healthy,
            // chatty phone from being pinged per frame. Same mechanism the
            // must-arrive delete path already uses (bufferedDeleteConfirm/End).
            if (role === 'browser'
                    && (Date.now() - (peer._lastSeen || 0)) > FORWARD_PROBE_STALE_MS) {
                probePhone(entry);
            }
        }
    });
    ws.on('close', (code, reason) => {
        const why = reason && reason.length ? reason.toString() : '';
        console.log(`[relay-close] sid=${entry.sid} role=${role} code=${code}`
                + ` reason="${why}" evicted=${ws._evicted ? 1 : 0}`);
        // Drop our own slot only if we're still the one occupying it.
        // If we were evicted by a new authenticated hello, entry[role]
        // already points to the new socket and we shouldn't disturb it.
        if (entry[role] === ws) entry[role] = null;
        // Handle eviction FIRST. If a new authenticated hello evicted us,
        // entry[role] already points at the new socket and a fresh bridge has
        // formed — our close must do nothing. Previously the !peerAlive teardown
        // below ran first and deleted the whole session when the phone hadn't
        // joined yet (the normal QR-scan window with a duplicate/half-open
        // browser socket), orphaning the new browser and silently failing pairing.
        if (ws._evicted) return;
        const peerRole = role === 'browser' ? 'phone' : 'browser';
        const peer = entry[peerRole];
        const peerAlive = peer && peer.readyState <= 1;

        if (!peerAlive) {
            // No peer left either — fully tear down the session.
            sessions.delete(entry.sid);
            if (entry.ttlTimer) clearTimeout(entry.ttlTimer);
            if (entry.graceTimer) { clearTimeout(entry.graceTimer); entry.graceTimer = null; }
            return;
        }

        // Peer is alive (eviction already handled above).

        // Standard departure: notify peer and hold the entry open for
        // RECONNECT_GRACE_MS so this same side can rejoin without the
        // peer seeing a flicker. `leftAt` is best-effort UX so the
        // surviving side can show "Last seen <time>"; lost on relay
        // restart or full entry teardown by design — informational,
        // not load-bearing.
        try { peer.send(JSON.stringify({ type: 'peer_gone', role, leftAt: Date.now() })); } catch {}
        if (entry.graceTimer) clearTimeout(entry.graceTimer);
        entry.graceTimer = setTimeout(() => {
            entry.graceTimer = null;
            if (entry[role]) return; // we came back, peer stays
            console.log(`[grace] expired sid=${entry.sid} missing=${role}`);
            // Don't kick the surviving peer or delete the session
            // entry. peer_gone has already told the surviving side
            // what's happening, and the entry needs to live so that
            // the missing side can rejoin into the same slot and
            // bridge back. The surviving peer's own close handler
            // will clean up if they eventually disconnect too.
        }, RECONNECT_GRACE_MS);
    });
    ws.on('error', () => {
        // Let the close handler above do the cleanup — ws emits close after error too.
    });
}

function handleHello(ws, raw) {
    // Belt over the WS-level maxPayload: keep hello frames specifically tiny.
    // A signed phone hello is ~650 bytes; 4 KiB is plenty of headroom for
    // protocol versioning and never large enough to be useful for abuse.
    if (raw.length > MAX_HELLO_BYTES) {
        return closeWith(ws, 'hello_too_large');
    }
    let msg;
    try { msg = JSON.parse(raw.toString()); }
    catch { return closeWith(ws, 'invalid_hello_json'); }

    const sid = typeof msg.sid === 'string' ? msg.sid : null;
    const role = msg.role;
    if (!sid || (role !== 'browser' && role !== 'phone')) {
        return closeWith(ws, 'invalid_hello_fields');
    }
    if (sid.length < 4 || sid.length > 128 || !/^[A-Za-z0-9_-]+$/.test(sid)) {
        return closeWith(ws, 'invalid_sid');
    }

    if (role === 'phone') {
        // Accept either `jids` (preferred — array of all enabled account
        // JIDs) or `jid` (legacy — single string). Multi-account devices
        // ship the array so a user whose default account isn't on the
        // allowlist can still pair as long as ONE of their other accounts
        // is. The pinned identity is the first allowed JID for
        // bookkeeping purposes.
        let candidateJids = null;
        if (Array.isArray(msg.jids)) {
            if (msg.jids.length === 0 || msg.jids.length > 16) {
                return rejectPhoneHello(ws, 'jid_invalid');
            }
            for (const j of msg.jids) {
                if (typeof j !== 'string' || j.length > MAX_JID_LENGTH) {
                    return rejectPhoneHello(ws, 'jid_invalid');
                }
            }
            candidateJids = msg.jids;
        } else if (typeof msg.jid === 'string') {
            if (msg.jid.length > MAX_JID_LENGTH) {
                return rejectPhoneHello(ws, 'jid_invalid');
            }
            candidateJids = [msg.jid];
        } else {
            return rejectPhoneHello(ws, 'jid_invalid');
        }
        const acceptedJid = firstAllowed(candidateJids);
        if (acceptedJid == null) {
            return rejectPhoneHello(ws, 'domain_not_allowed',
                    `jids=${candidateJids.map(hashId).join(',')}`);
        }
        msg.jid = acceptedJid; // for downstream logging
        // Identity auth: phone signs the challenge nonce with its long-lived
        // Ed25519 key; we TOFU-pin (sid → key) on first connect.
        if (typeof msg.identityKey !== 'string' || typeof msg.sig !== 'string') {
            return rejectPhoneHello(ws, 'missing_identity');
        }
        if (!verifyEd25519(msg.identityKey, ws._challengeNonce, msg.sig)) {
            return rejectPhoneHello(ws, 'invalid_signature');
        }
        // Pinning compares identityKey strictly. The pinned jid is only a
        // log breadcrumb — with multi-account hellos the active jid might
        // legitimately differ on each reconnect (accounts added/removed),
        // so we no longer reject on jid mismatch alone, only on identity-
        // key rotation.
        const helloJidLower = acceptedJid.toLowerCase();
        const prev = pinned.get(sid);
        if (prev) {
            const keyChanged = prev.identityKey !== msg.identityKey;
            if (keyChanged) {
                const detail = `sid=${sid} jid=${hashId(acceptedJid)} `
                        + `pinnedJid=${hashId(prev.jid)} keyChanged=true`;
                if (TOFU_ENFORCE) {
                    return rejectPhoneHello(ws, 'identity_changed', detail);
                }
                console.warn(`[pin] auto-rotated ${detail}`);
                pinned.set(sid, {
                    jid: acceptedJid,
                    jidLower: helloJidLower,
                    identityKey: msg.identityKey,
                    pinnedAt: Date.now(),
                });
                persistPinned();
            } else if (prev.jidLower !== helloJidLower) {
                // Identity is the same device, but the active jid moved
                // — likely the user reordered accounts. Refresh the
                // bookkeeping fields without alarm.
                pinned.set(sid, {
                    jid: acceptedJid,
                    jidLower: helloJidLower,
                    identityKey: msg.identityKey,
                    pinnedAt: prev.pinnedAt,
                });
                persistPinned();
            }
        } else {
            pinned.set(sid, {
                jid: acceptedJid,
                jidLower: helloJidLower,
                identityKey: msg.identityKey,
                pinnedAt: Date.now(),
            });
            persistPinned();
            console.log(`[pin] new sid=${sid} jid=${hashId(acceptedJid)}`);
        }
    }

    // If the URL carried a sid (multi-worker deployments use it for upstream
    // hashing), it must match the hello — otherwise the LB routed wrong and
    // we'd be silently bridging mismatched pairs.
    if (ws._urlSid && ws._urlSid !== sid) {
        console.warn(`[conn] sid mismatch urlSid=${ws._urlSid} helloSid=${sid} ip=${hashId(ws._peerIp)}`);
        return closeWith(ws, 'sid_routing_mismatch');
    }

    let entry = sessions.get(sid);
    if (!entry) {
        if (sessions.size >= MAX_SESSIONS) {
            console.warn(`[reject] sessions full (${sessions.size}/${MAX_SESSIONS})`);
            return closeWith(ws, 'relay_full');
        }
        entry = { sid, browser: null, phone: null, ttlTimer: null };
        entry.ttlTimer = setTimeout(() => {
            const e = sessions.get(sid);
            if (!e || (e.browser && e.phone)) return;
            dropSession(sid, 'pairing_timeout');
        }, PAIRING_TTL_MS);
        sessions.set(sid, entry);
    }

    if (entry[role]) {
        // Last-write-wins on any hello that got past the auth gate
        // above. For phones the gate is identity-key signature; for
        // browsers it's possession of the sid (which is also the
        // session-key auth at the application layer). A zombie old
        // socket (still auto-ponging at the WS layer but with no
        // live app on the other end) can't be distinguished from a
        // healthy one by readyState alone — so we always evict and
        // let the new authenticated connection take the slot. Mark
        // the evicted socket so its close handler doesn't fire a
        // spurious peer_gone to the surviving side, which would
        // flash a "Waiting for your phone" banner immediately
        // before the new bridge resolves it.
        const existing = entry[role];
        console.log(`[evict] sid=${sid} role=${role} old-readyState=${existing.readyState}`);
        existing._evicted = true;
        // Tell the evicted side WHY before we tear them down. Without this,
        // a duplicate browser tab (same sid in localStorage, opened twice)
        // sees a bare WS close, can't tell it apart from a Wi-Fi blip, and
        // reconnects — which evicts the new tab, which reconnects, …a
        // permanent "Reconnecting…" loop. With the envelope, the evicted
        // browser surfaces "Open in another tab" and stays idle until the
        // user explicitly takes over. The Android phone parses unknown
        // actions as no-op, so the signal is informational on that side
        // (phones reconnect today and should keep doing so — phone-side
        // eviction means the same identity-pinned device replacing a
        // zombie socket, which is the correct behaviour).
        try {
            existing.send(JSON.stringify({
                action: 'evicted',
                reason: 'another_' + role,
            }));
        } catch {}
        try { existing.terminate(); } catch {}
        entry[role] = null;
    }
    // Re-joining inside a grace window: cancel the cleanup timer and don't
    // re-announce 'bridged' to the peer that never left.
    const wasInGrace = entry.graceTimer != null;
    if (entry.graceTimer) {
        clearTimeout(entry.graceTimer);
        entry.graceTimer = null;
    }
    entry[role] = ws;
    ws._role = role;
    ws._sid = sid;
    attachRelayHandler(ws, entry, role);

    if (entry.browser && entry.phone) {
        if (entry.ttlTimer) {
            clearTimeout(entry.ttlTimer);
            entry.ttlTimer = null;
        }
        // Stamp the bridged envelope with the *peer's* relay-observed IP
        // so each side can show its counterpart in the linked-devices UI
        // (phone → browser IP, browser → phone IP). The IP is the post-
        // trusted-proxy value (peerIp), not just the raw socket address,
        // so XFF from trusted edges is respected.
        const browserIp = entry.browser && entry.browser._peerIp;
        const phoneIp   = entry.phone   && entry.phone._peerIp;
        // Tell the phone our process boot timestamp BEFORE the bridged
        // envelope so the phone's handshake handler processes it while
        // bridged=false (after bridged, post-bridge envelopes route
        // through a different path). Phone uses this to detect relay
        // restart and replay queued deletes for this relay's domain.
        const phoneTarget = role === 'phone' ? ws : entry.phone;
        if (phoneTarget && phoneTarget.readyState <= 1
                && (role === 'phone' || !wasInGrace)) {
            sendJson(phoneTarget, { action: 'relayInfo', bootTs: BOOT_TS });
        }
        if (wasInGrace) {
            console.log(`[rebridge] sid=${sid} rejoiner=${role}`);
            // Rejoiner gets bridged with the never-left peer's IP.
            const peerIp = role === 'browser' ? phoneIp : browserIp;
            sendJson(ws, { action: 'bridged', peerIp });
            // Notify the side that never left so it can clear the
            // "Waiting for your phone" / "Waiting for browser" banner
            // that was set when peer_gone fired earlier.
            const peerRole = role === 'browser' ? 'phone' : 'browser';
            const peer = entry[peerRole];
            if (peer && peer.readyState <= 1) {
                const rejoinerIp = role === 'browser' ? browserIp : phoneIp;
                sendJson(peer, { type: 'peer_back', role, peerIp: rejoinerIp });
            }
        } else {
            console.log(`[bridge] sid=${sid} browser=${hashId(browserIp)} phone=${hashId(phoneIp)} jid=${hashId(msg.jid)}`);
            sendJson(entry.browser, { action: 'bridged', peerIp: phoneIp });
            sendJson(entry.phone,   { action: 'bridged', peerIp: browserIp });
        }
    } else {
        sendJson(ws, { action: 'waiting' });
    }
    // Drain queued delete envelopes for the side that just arrived,
    // regardless of whether a bridge formed. fromPhone targets the
    // browser; fromBrowser and fromBrowserEnd target the phone. The
    // common case this catches: browser sent bufferedEnd then went
    // away while phone was offline; phone reconnects alone (browser
    // is gone, no bridge) — we still need to deliver the queued end
    // payload so the phone can ack and tear down. Entries are NOT
    // cleared on successful forward — they only clear on explicit
    // `deleteAcknowledged` from the phone or on relay restart.
    const queued = pendingDeletes.get(sid);
    if (queued) {
        if (role === 'browser' && queued.fromPhone
                && entry.browser && entry.browser.readyState <= 1) {
            console.log(`[delete-queue] drain→browser sid=${sid}`);
            try { entry.browser.send(queued.fromPhone); } catch {}
        }
        if (role === 'phone' && queued.fromBrowser
                && entry.phone && entry.phone.readyState <= 1) {
            console.log(`[delete-queue] drain→phone (confirm) sid=${sid}`);
            try { entry.phone.send(queued.fromBrowser); } catch {}
        }
        if (role === 'phone' && queued.fromBrowserEnd
                && entry.phone && entry.phone.readyState <= 1) {
            console.log(`[delete-queue] drain→phone (end) sid=${sid}`);
            try { entry.phone.send(queued.fromBrowserEnd); } catch {}
        }
    }
}

const server = http.createServer((req, res) => {
    if (req.url === '/' || req.url === '/health') {
        res.writeHead(200, { 'content-type': 'text/plain' });
        res.end('ok\n');
        return;
    }
    res.writeHead(404);
    res.end();
});

const wss = new WebSocketServer({
    server,
    path: '/relay',
    // Cap individual frames so a misbehaving (or malicious) client can't
    // pump a 100 MB compressed payload through the relay; the default ws
    // maxPayload is 100 MiB. Real protocol envelopes are well under 1 MiB.
    maxPayload: MAX_PAYLOAD_BYTES,
    // Pre-upgrade gate: reject obvious abuse (bad Origin, IP over the
    // per-IP cap) before we spend cycles on the WS handshake or
    // permessage-deflate negotiation.
    verifyClient: (info, cb) => {
        const origin = info.req.headers.origin;
        // Native clients (Android app) send no Origin and are always OK.
        if (ALLOWED_ORIGINS && origin && !ALLOWED_ORIGINS.has(origin)) {
            return cb(false, 403, 'Origin not allowed');
        }
        const ip = derivePeerIp(info.req);
        if (ip && (socketsByIp.get(ip) || 0) >= MAX_SOCKETS_PER_IP) {
            console.warn(`[reject] per-ip cap ip=${hashId(ip)} count=${socketsByIp.get(ip)}`);
            return cb(false, 429, 'Too many connections');
        }
        cb(true);
    },
    // Negotiate permessage-deflate with both peers. Compresses JSON envelopes
    // (sync data, message catch-up, contact lists) by ~50%; falls back to raw
    // for clients that don't advertise the extension. Small frames stay raw
    // so we don't waste CPU on a 50-byte ping. Compression context is per
    // message (clientNoContextTakeover) so memory stays bounded with N peers.
    perMessageDeflate: {
        zlibDeflateOptions: { chunkSize: 1024, memLevel: 7, level: 3 },
        zlibInflateOptions: { chunkSize: 10 * 1024 },
        clientNoContextTakeover: true,
        serverNoContextTakeover: true,
        threshold: 1024,
    },
});

// Active liveness probe. Without this, a peer whose network silently
// disappears (phone WiFi off, NAT timeout, ISP route flap) leaves us
// with a TCP socket that *appears* alive but never delivers another
// byte — only the kernel's 2-hour default keepalive would eventually
// notice. Send a WebSocket control-frame ping every HEARTBEAT_MS to
// elicit pongs, but reap based on NO TRAFFIC for REAP_AFTER_MS — any
// received frame (data OR pong) counts as liveness, tracked in _lastSeen.
//
// Reaping on a single missed control-frame *pong* was wrong: some
// deployments sit behind a proxy that drops or delays WS ping/pong
// control frames, so a perfectly-alive, actively-syncing phone got reaped
// every ~30s — a constant reconnect storm (peer_gone flashes, "Waiting"
// banners, ~18s sign-out lag). The phone's app-level keepalive (~25s) is a
// data frame the proxy forwards reliably, so a no-traffic window comfortably
// larger than that keepalive keeps it alive regardless of pong delivery,
// while a genuinely dead socket (no data at all) is still reaped.
const HEARTBEAT_MS = parseInt(process.env.HEARTBEAT_MS || '15000', 10);
const REAP_AFTER_MS = parseInt(process.env.REAP_AFTER_MS || '40000', 10);
// Browsers get a larger no-traffic window: a hidden tab's app-level
// keepalive stretches to 60s (plus browser timer throttling can push it
// further), and on proxies that drop WS control pongs (observed in the
// wild — see the data-frame liveness note above) that keepalive is the
// tab's ONLY liveness signal. A 40s window reaps every hidden tab
// roughly once a minute, all night, each cycle costing a reconnect
// handshake + catch-up on the metered phone leg. Phones keep the tight
// window — their 25s data-frame self-ping makes 40s safe there.
const REAP_AFTER_BROWSER_MS =
    parseInt(process.env.REAP_AFTER_BROWSER_MS || '150000', 10);
// Only ping a socket that has actually gone quiet. A peer with its own app-level
// keepalive (the phone self-pings ~25s, and EVERY received data frame stamps
// _lastSeen — see the message handler) never needs our ping, so pinging it every
// 15s just burns ~2 control frames/socket over the metered phone leg for nothing
// (~60 KB/hr always-on). A genuinely silent socket ages past this gate and still
// gets pinged (eliciting a pong) well before REAP_AFTER_MS, so reaping is
// unchanged. Gate must sit between the phone's 25s self-ping and REAP (40s).
const HEARTBEAT_STALE_GATE_MS = parseInt(process.env.HEARTBEAT_STALE_GATE_MS || '30000', 10);
const heartbeatInterval = setInterval(() => {
    const now = Date.now();
    wss.clients.forEach((ws) => {
        const lastSeen = ws._lastSeen || 0;
        // Pre-hello sockets have no _role yet — they stay on the tight
        // window (the pairing TTL bounds them separately anyway).
        const reapAfter =
            ws._role === 'browser' ? REAP_AFTER_BROWSER_MS : REAP_AFTER_MS;
        if (lastSeen && now - lastSeen > reapAfter) {
            console.log(`[heartbeat] terminate role=${ws._role || '?'} sid=${ws._sid || '?'} (no traffic ${now - lastSeen}ms)`);
            try { ws.terminate(); } catch {}
            return;
        }
        // Traffic within the gate — the peer's own keepalive is keeping it alive,
        // so skip our ping (the biggest reducible idle-floor cost on the phone leg).
        if (lastSeen && now - lastSeen < HEARTBEAT_STALE_GATE_MS) return;
        try { ws.ping(); } catch {}
    });
}, HEARTBEAT_MS);

wss.on('close', () => clearInterval(heartbeatInterval));

wss.on('connection', (ws, req) => {
    ws._lastSeen = Date.now();
    ws.on('pong', () => { ws._lastSeen = Date.now(); });
    const socketIp = normalizeIp(req.socket.remoteAddress);
    // Only honor X-Forwarded-For when the immediate peer is a trusted proxy;
    // otherwise any client could forge their own logged IP by setting the
    // header themselves.
    let peerIp = socketIp;
    if (isTrustedProxy(socketIp)) {
        const xff = req.headers['x-forwarded-for'];
        if (xff) {
            const first = xff.split(',')[0].trim();
            const norm = normalizeIp(first);
            if (norm) peerIp = norm;
        }
    }
    const openedAt = Date.now();
    // Pull sid from the URL query (e.g. /relay?sid=abc123) so nginx can do
    // `hash $arg_sid consistent` upstream and route both halves of a pair
    // to the same worker for horizontal scaling. Single-process deployments
    // don't need it — falls back to the sid in the hello message — but if
    // present and the hello disagrees, that's a routing bug worth logging.
    let urlSid = null;
    try {
        const u = new URL(req.url, 'http://x');
        urlSid = u.searchParams.get('sid');
    } catch {}
    ws._peerIp = peerIp;
    ws._openedAt = openedAt;
    ws._urlSid = urlSid;
    incSocketIp(peerIp);
    // Identity-auth challenge: phone hellos must sign this nonce with the
    // pinned Ed25519 identity key. Browser hellos ignore it (their auth
    // comes from possessing the QR's session key, not an account JID).
    ws._challengeNonce = crypto.randomBytes(32);
    sendJson(ws, {
        action: 'challenge',
        nonce: ws._challengeNonce.toString('base64'),
    });
    console.log(`[conn] open  ip=${hashId(peerIp)}${urlSid ? ' sid=' + urlSid : ''}`);

    let helloed = false;

    const helloTimer = setTimeout(() => {
        if (!helloed) closeWith(ws, 'hello_timeout');
    }, HELLO_TIMEOUT_MS);

    ws.once('message', (raw) => {
        helloed = true;
        clearTimeout(helloTimer);
        handleHello(ws, raw);
    });

    ws.on('close', (code, reason) => {
        clearTimeout(helloTimer);
        decSocketIp(peerIp);
        const ageMs = Date.now() - openedAt;
        const role = ws._role || '?';
        const sid = ws._sid || '?';
        const why = reason ? reason.toString() : '';
        console.log(`[conn] close ip=${hashId(peerIp)} role=${role} sid=${sid} age=${ageMs}ms code=${code} reason="${why}"`);
    });
    ws.on('error', (err) => console.error(`[ws] ${hashId(peerIp)} error: ${err.message}`));
});

server.listen(PORT, HOST, () => {
    console.log(`[relay] listening on ${HOST}:${PORT}/relay`);
    if (HOST !== '127.0.0.1' && HOST !== '::1') {
        console.warn(`[relay] HOST=${HOST} is non-loopback — make sure a TLS terminator sits in front`);
    }
    console.log(`[relay] trusting X-Forwarded-For from ${[...TRUSTED_PROXIES].join(',')}`);
    if (ALLOWED_ORIGINS) {
        console.log(`[relay] Origin allowlist: ${[...ALLOWED_ORIGINS].join(',')}`);
    } else {
        console.warn('[relay] ALLOWED_ORIGINS unset — any browser origin (and native clients) may connect');
    }
    console.log(`[relay] caps: maxPayload=${MAX_PAYLOAD_BYTES} sockets/ip=${MAX_SOCKETS_PER_IP} sessions=${MAX_SESSIONS} helloBytes=${MAX_HELLO_BYTES}`);
});

function shutdown() {
    console.log('[relay] shutting down');
    for (const sid of sessions.keys()) dropSession(sid, 'server_shutdown');
    wss.close();
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 2000).unref();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

// Last-resort handlers: a thrown error inside a ws callback or a forgotten
// `await` shouldn't be allowed to silently leave the relay in a half-broken
// state. Log loudly and exit so the supervisor (systemd, pm2, docker
// restart=always) brings up a clean process.
process.on('uncaughtException', (err) => {
    console.error('[fatal] uncaughtException:', err && err.stack ? err.stack : err);
    try { wss.close(); } catch {}
    try { server.close(); } catch {}
    setTimeout(() => process.exit(1), 250).unref();
});
process.on('unhandledRejection', (reason) => {
    console.error('[fatal] unhandledRejection:', reason && reason.stack ? reason.stack : reason);
    try { wss.close(); } catch {}
    try { server.close(); } catch {}
    setTimeout(() => process.exit(1), 250).unref();
});
