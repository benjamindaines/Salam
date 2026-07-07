/**
 * Conversations Web Companion — Main App
 * Auto-reconnect, notifications, inline images, typing indicators.
 */

import { generateKeyPair, deriveSessionKey, base64ToBytes, bytesToBase64 } from './crypto/pairing.js';
import { verifyPairMac, PAIR_SECRET_BYTES } from './crypto/pairmac.js';
import { encrypt, decrypt, inflateSupported } from './crypto/session.js';
import { PhoneConnection } from './xmpp/connection.js';
import { CompanionProtocol } from './xmpp/companion.js';
import { ConversationList } from './ui/conversations.js';
import { avatarColor } from './ui/colors.js';
import { ChatView } from './ui/chat.js';
import { initEmojiPicker, resetEmojiPicker, applySkinTone, setPreferredSkinTone, recordEmojiUsage, SKIN_TONES, stripSkinTone, getSkinToneVariants } from './ui/emoji.js';
import { AppState } from './store/state.js';
import { MessageCache } from './store/db.js';
import { ChatStore } from './store/chatStore.js';
import { AvatarCache } from './store/avatarCache.js';
import { CallManager } from './call.js';
import { avatarDataUrl, base64ToBlobUrl, canViewOnceMedia, createCircularProgress, downloadIconSvg, extractFilename, fileDescription, formatFileSize, guessMimeFromFilename, isBrowserPlayableVideo, viewOnceIconSvg, wrapAvatarWithPresenceDot } from './ui/utils.js';

const SESSION_KEY = 'companion-session';
// Salam monochrome logo (same artwork as the Android app's ic_salam_mono,
// from art/salam-mono.svg). The path is drawn inside a group translated by
// (-56.83, -58.34); the transform is reproduced here so the path data is kept
// verbatim. Filled with currentColor so it inherits the surrounding label
// colour. Shown next to a fingerprint that has a Salam device record in PEP.
const SALAM_ICON_SVG = '<svg viewBox="0 0 114.18992 114.29851" xmlns="http://www.w3.org/2000/svg"><g transform="translate(-56.834155,-58.342578)"><path fill="currentColor" d="M 113.54956 58.344128 L 113.54956 58.344645 L 113.54956 58.345162 C 105.28501 58.408402 96.898354 60.27685 88.955192 64.142224 C 87.197476 64.997577 85.50561 65.941066 83.86713 66.950838 C 84.126353 68.888274 84.617542 70.756728 85.364197 72.549463 C 90.761435 69.010642 97.259029 66.22697 103.2613 64.995402 C 106.56734 64.317058 109.87872 63.957998 113.15888 63.907096 L 113.15888 63.906579 C 127.37293 63.686002 141.00075 69.251163 151.06613 79.687012 C 162.51615 91.558342 167.61542 108.00146 164.83738 124.09412 C 161.03844 146.10071 144.07587 162.87231 121.93199 166.51634 C 118.82826 167.02708 111.71417 167.23029 108.69042 166.89461 C 102.75009 166.23516 96.921164 163.97906 91.301302 161.87373 C 89.663169 161.26004 88.093154 160.32342 86.513997 159.46612 C 84.772106 161.17362 83.647425 162.81954 82.905949 164.18573 C 83.918441 164.31173 84.904664 164.7299 86.433899 165.49934 C 86.594579 165.58014 86.745452 165.64978 86.890202 165.71018 C 93.788932 169.43646 101.53513 171.79666 110.01437 172.57488 C 112.24577 172.77967 119.40734 172.48028 122.19657 172.06535 C 130.37586 170.84875 138.65566 167.69324 145.37087 163.23488 C 157.18228 155.39301 165.66396 143.55761 169.21024 129.96766 C 170.57908 124.72191 171.02408 121.17804 171.02408 115.53392 C 171.02408 106.16604 169.17551 98.242297 165.06993 90.011963 C 154.9919 69.808203 134.67007 58.182529 113.54956 58.344128 z M 78.854 64.786112 C 78.685266 64.774302 78.402477 65.324828 77.837524 66.425806 C 71.349797 79.069269 72.523027 94.055855 80.837341 104.74956 C 83.548511 108.23666 85.287094 109.41496 88.10098 110.79416 C 92.12958 112.76883 92.931436 112.75146 97.561385 113.52164 C 98.837011 113.73382 98.756554 113.37235 97.387752 112.74236 C 93.086494 110.76269 86.463011 105.04125 83.874882 101.0702 C 80.023251 95.160389 77.70174 86.931757 78.38116 81.596973 C 78.599006 79.886491 78.59907 79.886313 80.095784 82.330778 C 82.013011 85.461924 86.031414 89.469447 89.708117 91.916239 C 91.241971 92.937003 96.592425 95.80247 101.59835 98.283809 C 111.82781 103.35442 114.65914 105.22496 117.81441 108.99737 C 121.09799 112.92325 123.47143 118.7397 123.47143 122.8606 C 123.47143 124.9611 123.76137 124.85904 124.68118 122.43531 C 125.66483 119.84325 125.6836 114.68199 124.7189 112.10415 C 122.21985 105.42769 117.53484 100.95074 108.49818 96.604842 C 95.817373 90.506406 92.742056 88.663296 88.363497 84.537362 C 82.974774 79.459505 79.837167 73.298889 79.187829 66.520373 C 79.07789 65.372134 79.022734 64.797924 78.854 64.786112 z M 113.70148 71.561926 C 113.23903 71.561926 110.55887 74.591493 109.37772 76.449483 C 107.56723 79.297547 106.87804 81.706094 106.84351 85.304757 C 106.81301 88.470518 107.47946 91.392023 108.84958 94.103703 C 109.52773 95.445681 109.97426 95.231526 109.54928 93.768323 C 109.05239 92.057773 109.08999 85.819194 109.60923 83.96427 C 110.52966 80.672772 111.97911 78.125361 111.97911 79.800183 C 111.97911 80.826978 113.76177 84.828511 115.1784 86.98114 C 115.96704 88.179461 118.09654 90.72897 119.91041 92.647461 C 121.72432 94.565964 123.87052 96.979719 124.67963 98.010958 C 126.51255 100.34699 128.28751 104.01145 128.73468 106.38409 C 128.75958 106.51729 128.77852 106.65128 128.80082 106.7851 C 128.38461 107.39996 127.9689 108.01753 127.55594 108.71263 C 126.3461 110.749 126.3096 111.2994 127.18542 114.26061 C 127.35451 114.83234 129.5042 112.52392 131.63372 109.48364 C 135.27875 104.27969 138.59904 102.54596 142.46252 103.82921 C 143.7662 104.26219 147.64888 107.58292 147.23587 107.91165 C 147.16447 107.96845 146.61988 108.30738 146.02561 108.66457 C 142.98545 110.49191 141.52704 113.52786 140.65643 119.84322 C 139.85519 125.65558 138.87145 128.61256 136.54195 132.21352 C 132.23209 138.87601 127.1039 141.91904 114.81046 145.10679 C 107.33093 147.0463 99.971438 153.37968 99.226399 159.23409 C 99.058884 160.5508 99.142114 160.70762 99.180924 160.7415 C 101.07293 157.55821 103.13177 155.02743 104.80694 153.77034 C 107.40149 151.82326 111.47009 149.8352 120.53569 147.76348 C 132.31921 145.07067 139.72165 139.00321 143.02269 129.33256 C 143.9087 126.73707 144.90423 121.11339 144.90423 118.70272 C 144.90423 116.87198 146.05304 114.08072 147.44309 112.53462 C 149.0304 110.76917 150.46695 109.9648 152.92958 109.46246 C 154.70857 109.09963 154.70908 109.09919 152.52237 107.45069 C 151.31965 106.54403 149.5793 104.87417 148.65439 103.73981 C 146.62786 101.25416 144.70978 100.07267 141.88271 99.567452 C 138.036 98.880007 134.71247 100.09421 131.5867 103.31503 C 130.31834 99.426453 127.56719 95.571823 122.38519 90.229004 C 118.94302 86.67998 118.0298 85.391883 116.16128 81.450211 C 114.77771 78.531468 113.99087 75.392209 113.99087 72.791308 C 113.99087 72.115066 113.86059 71.561926 113.70148 71.561926 z M 69.283008 79.889066 C 66.711913 83.130391 64.466172 86.675329 62.588326 90.508057 C 54.053256 107.92831 55.096289 128.82967 65.163879 145.18689 C 65.171879 145.21909 65.539508 145.72421 62.086548 156.37639 C 61.332918 158.70131 60.989562 159.84983 60.522302 161.35489 C 59.965112 163.07957 59.531457 164.44127 58.962707 166.30498 C 58.296847 168.48694 60.235731 171.0908 62.772811 170.23807 C 62.794429 170.2311 64.896987 169.55026 72.493664 167.0083 C 72.49059 166.99439 72.485356 166.9766 72.482295 166.96282 C 72.370236 166.45809 72.334556 166.07776 72.306596 165.64456 C 72.250672 164.77816 72.272052 163.77788 72.414083 162.59771 C 72.468557 162.14507 72.560506 161.64683 72.655412 161.14767 C 72.514225 161.20616 72.426743 161.24116 72.280757 161.30167 C 70.041477 162.22972 68.111336 163.00068 66.804606 163.49998 C 66.101036 163.76345 65.37254 164.03996 65.25793 164.05551 C 65.23823 164.05951 65.204819 164.06371 65.199019 164.06171 C 65.129719 163.97111 66.398487 159.91918 68.027787 155.03125 C 70.126647 148.73457 70.845862 146.37216 70.857072 144.67994 C 70.819472 142.43714 68.570337 141.8373 65.434147 133.14628 C 63.465277 127.69007 62.622709 123.16394 62.428129 116.99171 C 62.114068 107.02948 64.61461 97.502948 69.514518 89.234749 C 69.075193 86.157309 69.007463 83.021365 69.283008 79.889066 z M 87.458642 114.95721 C 87.405012 114.95121 87.368439 114.95448 87.351672 114.96858 C 87.216911 115.09239 88.454971 116.72013 90.102925 118.58541 C 94.725413 123.81749 99.71906 126.42004 106.99905 127.39366 C 112.2876 128.10057 112.31499 128.13636 110.31823 131.81923 C 107.82218 136.42291 104.66224 138.84819 95.113472 143.48932 C 86.561557 147.64588 82.281937 151.11127 79.272062 156.31438 C 76.328768 161.40252 76.786724 166.14569 77.052559 166.20318 C 77.266352 166.08579 78.26073 160.92306 83.675411 155.825 C 86.845867 152.83988 90.534169 150.65376 98.842444 146.83537 C 106.73251 143.20927 112.27178 138.71013 114.76395 133.90282 C 116.11603 131.29489 117.52656 126.54624 117.63354 124.25122 C 117.70094 122.79137 117.65589 122.75091 116.22433 122.96861 C 115.41108 123.09228 111.82976 123.595 108.48527 123.31122 C 102.75693 122.82597 102.12053 122.77142 97.723649 120.85607 C 95.156522 119.73782 91.977212 117.34184 90.422802 116.41965 C 89.062698 115.61271 87.834727 115.01263 87.458642 114.95773 L 87.458642 114.95721 z M 75.661946 150.00003 C 75.646446 150.02383 75.630938 150.04775 75.615438 150.07135 C 75.635438 150.05225 75.655482 150.03329 75.675382 150.01399 C 75.671382 150.00899 75.666346 150.00603 75.661946 150.00003 z"/></g></svg>';
// Backoff ladder. Early attempts retry fast for transient blips; later
// attempts stretch out so a phone that stays dead doesn't burn battery
// or relay traffic. The ladder caps at 15s rather than the old 5s
// forever. Real delay = ladder[attempt] * (1 ± JITTER) — see
// _scheduleReconnect. Jitter desyncs fleet retries after a relay
// restart so the relay isn't slammed by every paired browser at second
// 1, 2, 5… in lockstep.
const RECONNECT_DELAYS = [1000, 2000, 4000, 8000, 15000];
const RECONNECT_JITTER = 0.3; // ±30%
const DEFAULT_SESSION_EXPIRY_MS = 60 * 60 * 1000;
// Fallback retry cadence used ONLY while navigator.onLine reads false. That
// flag can get stuck false-negative (some Linux/Chromium/VPN setups) and never
// fire the `online` event — the one path that can strand the UI in
// "reconnecting" forever. This slow timer forces an attempt regardless.
const OFFLINE_SAFETY_RETRY_MS = 60 * 1000;

// Android color key: contacts use JID, groups use display name
function convColorKey(conv) {
    if (!conv) return '';
    return conv.mode === 1 ? (conv.name || conv.jid) : (conv.jid || conv.name || '');
}

class App {
    constructor() {
        this.state = new AppState();
        this.cache = new MessageCache();
        this.store = new ChatStore();
        this.avatarCache = new AvatarCache(
            this.cache,
            (hash) => this._fetchAvatarBlob(hash),
            (hashes) => this._fetchAvatarsBatch(hashes));
        // Restore last-known seq for offline event catch-up. _lastSeq is the
        // in-memory "highest seen" cursor (used for live-reconnect catch-up);
        // _persistedSeq mirrors what's durably written to localStorage and may
        // only advance AFTER the matching IndexedDB message write lands — see
        // the durable-write chain in _handleRealtimeMessage. They start equal
        // (the persisted value is all a fresh page load can trust).
        try { this._lastSeq = parseInt(localStorage.getItem('companion-lastSeq') || '0', 10) || 0; }
        catch { this._lastSeq = 0; }
        this._persistedSeq = this._lastSeq;
        // Ack-ring (live delivery reliability). The relay is ack-less, so a frame
        // it drops mid-session is otherwise invisible until the next reconnect.
        // _liveContigSeq is a contiguous cursor over the live stream (adopt-first:
        // seeded from the first frame after 'connected', so a restarted/stale seq
        // counter can't poison it). _ownSeqs holds seqs the phone assigned to THIS
        // session's own events and disclosed via a `seqAdvance` frame (they're
        // withheld from our broadcast because we optimistically rendered them) so
        // the cursor can step over them. Gated on _seqAdvanceCapable — an old
        // phone that doesn't disclose would freeze the cursor and storm.
        this._liveContigSeq = null;
        this._ownSeqs = new Set();
        this._seqAdvanceCapable = false;
        this._liveGapFillInFlight = false;
        this._liveGapFillTimer = null;
        this._liveGapTimes = [];
        this.connection = null;
        this.protocol = null;
        this.convList = null;
        this.chatView = null;
        // WEB_COMPANION_VERSION captured at boot — read from the ?v= query
        // on the app.js script tag (set by index.html). Used to detect a
        // server-side bundle bump via periodic version.json polling so a
        // long-lived tab can prompt the user to refresh to the new build.
        this._loadedVersion = (() => {
            const tag = document.querySelector('script[src*="src/app.js"]');
            const m = tag?.src.match(/[?&]v=([^&#]+)/);
            return m ? m[1] : null;
        })();
        this._updateAvailable = false;
        this._updateCheckTimer = null;
        this._reconnectAttempt = 0;
        this._reconnectTimer = null;
        this._intentionalDisconnect = false;
        // Connection state machine. Transitions:
        //   idle      → connecting (initial pair / cold-boot resume)
        //   connecting → syncing (handshake ack)
        //   syncing    → connected (catchUp + delta done)
        //   *          → reconnecting (drop, schedule pending)
        //   *          → idle (intentional disconnect / session destroyed)
        // The state is the single source of truth for "should I show the
        // reconnect banner?" and "is a fresh _handleDisconnect a new event
        // or a redundant echo?" — avoids the belt-and-suspenders cleanup
        // that used to be needed at the end of _tryReconnect.
        this._connState = 'idle';
        // Most recent failure classification — drives banner copy.
        // null: no classified failure yet (banner shows generic copy).
        // 'relay-unreachable': WS to relay failed to open.
        // 'lan-unreachable':   WS to phone (LAN host) failed to open.
        // 'phone-not-bridged': WS to relay opened, relay reported
        //                     `waiting`, handshake never bridged.
        this._failureMode = null;
        // Tab-leader-election bookkeeping. `_isLeader` is set true when
        // this tab holds the Web Lock keyed on the current sid; only the
        // leader opens a WS to the relay. `_releaseLock` is the resolver
        // of the never-settled promise we return from the Web-Lock
        // callback — calling it releases the lock for graceful sign-out.
        this._isLeader = false;
        this._releaseLock = null;
        this._recentlyArchived = new Set();
        this._openConvId = 0;
        this._typingTimer = null;
        this._unreadCount = 0;
        this._tabFocused = true;
        this._mediaRecorder = null;
        this._callManager = null;
        this._incomingCall = null;
        this._callTimer = null;
        window.addEventListener('beforeunload', (e) => {
            // Close-confirmation MUST run before any other work in the
            // handler. Chromium decides whether to show the prompt by
            // inspecting `event.returnValue` and `event.defaultPrevented`
            // at the moment the handler returns; if a throw inside the
            // housekeeping below ever short-circuits the function, the
            // prompt never fires. Skipped on the QR-scan screen (no
            // session yet, nothing to lose) and on intentional sign-out
            // (3-click banner sets _intentionalDisconnect).
            //
            // returnValue MUST be a non-empty string — several Chromium
            // versions (notably the standalone-PWA window-close path)
            // only actually render the dialog when the value is
            // non-empty. The string content is never shown (browsers
            // substitute their own generic "Leave site?" copy) so the
            // text is irrelevant; it just has to be there.
            const wantsPrompt = !this._intentionalDisconnect
                    && !!localStorage.getItem(SESSION_KEY);
            if (wantsPrompt) {
                const msg = 'Close Salam?';
                e.preventDefault();
                e.returnValue = msg;
            }
            if (this._callManager) {
                const sessionId = this._callManager.sessionId;
                const duration = this._callManager.callStartTime
                    ? Math.floor((Date.now() - this._callManager.callStartTime) / 1000) : 0;
                this._callManager.hangup();
                if (sessionId) this.protocol?.endCall(sessionId, duration);
            }
            // Persist drafts so a refresh / close-and-return doesn't lose
            // what the user was typing. _saveDraft snapshots the current
            // compose input into this._drafts, then we mirror the whole
            // map to localStorage. _loadDrafts() reads it back on next boot.
            try {
                this._saveDraft();
                localStorage.setItem('drafts',
                        JSON.stringify(this._drafts || {}));
            } catch {}
            if (wantsPrompt) return 'Close Salam?';
        });
        // pagehide fires on tab-swipe-close on mobile where beforeunload is
        // unreliable. Same persistence path, different trigger.
        window.addEventListener('pagehide', () => {
            try {
                this._saveDraft();
                localStorage.setItem('drafts',
                        JSON.stringify(this._drafts || {}));
            } catch {}
        });
        this._recordingChunks = [];
        this._recordingTimer = null;
        this._recordingSeconds = 0;
        this._hasMic = true;
        this._soundOut = new Audio('sounds/sound_out.wav');
        this._soundIn = new Audio('sounds/sound_in.wav');
        this._soundNotif = new Audio('sounds/sound_in.wav');
        this._ringtone = new Audio('sounds/ringtone.mp3');
        // loop is enabled at ring-start time (see _handleIncomingCall) and
        // cleared on every stop. Setting it permanently from construction
        // turned a tiny pause()/play() race in privacy-hardened browsers
        // (Tor / Mullvad's audio-API timing quantization) into an indefinite
        // ringing loop during the audio-unlock probe.
        this._soundOut.volume = 0.5;
        this._soundIn.volume = 0.5;
        this._soundNotif.volume = 0.4;
        this._ringtone.volume = 0.7;
        this._audioUnlocked = false;
        // URL-preview privacy gates pushed by Android via the `settings`
        // action. Defaults match Android's res/values/defaults.xml so the
        // very first compose attempt (before any push arrives) follows the
        // same policy. Persisted to localStorage to avoid a flicker on
        // reconnect.
        this.settings = { sendUrlPreviews: true, sendUrlPreviewsInEncryptedChats: false, hideDeletedMessages: false };
        try {
            const cached = localStorage.getItem('companion-settings');
            if (cached) Object.assign(this.settings, JSON.parse(cached));
        } catch {}
        if (typeof document !== 'undefined' && document.body) {
            document.body.classList.toggle('hide-deleted', !!this.settings.hideDeletedMessages);
        }
        this._urlPreviewPending = new Map();
    }

    async init() {
        // Approve/Decline taps on a voice-request notification arrive via the
        // service worker — wire the listener once at startup.
        this._setupVoiceRequestSwMessaging();
        // Start polling version.json immediately — independent of the
        // websocket / pair handshake. Sessions resumed from saved state
        // sometimes skip the post-handshake hook the previous start-point
        // relied on, leaving the poller dormant. The fetch is a plain
        // relative GET so it works regardless of connection state.
        this._startUpdateChecks();
        // Unlock audio playback on first user interaction (browsers block autoplay).
        // Only remove the listener once unlock has actually succeeded so a failed
        // first attempt can be retried on the next click.
        const unlockAudio = () => {
            // Don't include the ringtone here. Once any short, non-looping
            // element successfully plays under a user gesture, the browser's
            // autoplay gate is open for every audio element on the page —
            // the ringtone benefits without us probing it. Including a
            // looping element risks the tone leaking out on browsers that
            // don't honor pause() synchronously (notably Tor/Mullvad with
            // audio timing-quantization patches).
            const sounds = [this._soundIn, this._soundOut, this._soundNotif];
            let settled = 0;
            let anySucceeded = false;
            sounds.forEach(a => {
                if (!a) { settled++; return; }
                // Use `muted` (hard-honored by browsers before any audio frames
                // are emitted) instead of volume=0 (which Firefox sometimes
                // applies a beat late — letting the ringtone's first frames
                // leak on every first-click unlock).
                a.muted = true;
                a.play().then(() => {
                    a.pause();
                    a.currentTime = 0;
                    a.muted = false;
                    anySucceeded = true;
                }).catch(() => {
                    a.muted = false;
                }).finally(() => {
                    settled++;
                    if (settled === sounds.length && anySucceeded) {
                        this._audioUnlocked = true;
                        document.removeEventListener('click', unlockAudio, true);
                        document.removeEventListener('touchstart', unlockAudio, true);
                    }
                });
            });
        };
        document.addEventListener('click', unlockAudio, true);
        document.addEventListener('touchstart', unlockAudio, true);

        // Set --app-height from innerHeight (excludes Android nav bar).
        // On mobile: only update on orientation change (not keyboard).
        // On desktop: update on resize for window resizing.
        const isMobile = /Android|iPhone|iPad|iPod/i.test(navigator.userAgent);
        const setAppHeight = () => {
            document.documentElement.style.setProperty(
                '--app-height', window.innerHeight + 'px');
        };
        setAppHeight();
        if (isMobile) {
            window.addEventListener('orientationchange', () => setTimeout(setAppHeight, 100));
        } else {
            window.addEventListener('resize', setAppHeight);
        }

        this._initUI();
        this._initNotifications();
        this._initVisibility();
        // Browser came back online — short-circuit any pending backoff and
        // try to reconnect immediately. PhoneConnection already handles the
        // `offline` event by tearing the WS down, but there's no symmetric
        // wakeup, so the user otherwise waits up to 5s (the longest
        // RECONNECT_DELAYS entry) before we even try again.
        window.addEventListener('online', () => this._wakeReconnect());
        // Browser knows it's offline — there's no point retrying on a
        // schedule. Drop the timer, surface "Offline" in the banner, and
        // let the `online` listener wake us back up.
        window.addEventListener('offline', () => this._handleOffline());
        // Auto-fill IP if served from the phone
        const phoneIp = this._getPhoneIp();
        if (phoneIp) {
            const ipInput = document.getElementById('phone-ip');
            if (ipInput) ipInput.value = phoneIp;
        }
        // Only open the cache if we have a session to restore — a fresh
        // unpaired browser shouldn't recreate an empty companion-cache DB.
        const hasSession = localStorage.getItem(SESSION_KEY);
        if (hasSession) {
            // Restore the unlink countdown anchor from a prior disconnect
            // window. Without this, refreshing the page during the
            // session-expiry timer resets the clock to "Reconnecting..."
            // and the user has no idea how much time is left.
            try {
                const savedAt = parseInt(
                        localStorage.getItem('companion-reconnect-started-at')
                                || '0', 10);
                if (savedAt > 0
                        && Date.now() - savedAt < 24 * 60 * 60 * 1000) {
                    this._reconnectStartedAt = savedAt;
                } else if (savedAt > 0) {
                    localStorage.removeItem('companion-reconnect-started-at');
                }
            } catch {}
            await this.cache.open();
            // Warm the roster cache from disk so the new-chat / invite pickers
            // open instantly on the first tap after a reload — the reconnect
            // prefetch below refreshes it once the link is up. NOT awaited:
            // the roster blob (one record with a base64 avatar per contact)
            // can take hundreds of ms on big rosters, and nothing before the
            // first sidebar paint needs it — _getContacts awaits this same
            // promise if a picker opens early.
            this._contactsCachePromise = this._loadContactsFromCache();
            // Restore last-known account enable/online state so the cached
            // conversation paint below can already hide a disabled account's
            // chats (avoids re-showing an enabled-then-disabled account's chats
            // on reload until the phone's fresh, filtered list arrives).
            try {
                const persisted = await this.cache.getAccountStatuses();
                if (persisted && Object.keys(persisted).length) {
                    this._accountStatuses = persisted;
                }
            } catch {}
            // Paint the cached conversation list before the WS even attempts
            // to reconnect, so a page refresh isn't a blank splash. If the
            // cache is empty (first-time user, just-cleared data) fall back
            // to the splash.
            const paintedFromCache = await this._loadConversationsFromCache();
            if (paintedFromCache) {
                this._showView('main-view');
                this._showReconnectBanner(true);
                this._setInputDisabled(true);
                // Restore the last-open chat on the desktop two-pane layout —
                // lastConvUuid was written on every open but never read, so a
                // reload always landed on an empty pane. openConversation
                // paints from IDB instantly and defers its authoritative
                // fetch until 'connected' (_openConvNeedsReconcile). Skipped
                // on narrow layouts where auto-entering a chat hijacks the
                // back gesture (list-first, matching Android).
                try {
                    const lastUuid = localStorage.getItem('lastConvUuid');
                    if (lastUuid && window.innerWidth > 853) {
                        const conv = (this.state.conversations || [])
                                .find(c => c.uuid === lastUuid);
                        if (conv) this.openConversation(conv);
                    }
                } catch {}
            } else {
                this._showView('scan-view');
                const syncingEl = document.getElementById('step-syncing');
                if (syncingEl) {
                    const label = syncingEl.querySelector('p');
                    if (label) label.textContent = 'Reconnecting…';
                    syncingEl.style.display = 'flex';
                }
            }
            await this._tryReconnect();
        } else {
            // Auto-connect and show QR immediately
            this._showView('scan-view');
            this.connectToPhone();
        }
    }

    _initUI() {
        document.getElementById('connect-btn')
            ?.addEventListener('click', () => this.connectToPhone());
        document.getElementById('phone-ip')
            ?.addEventListener('keydown', e => { if (e.key === 'Enter') this.connectToPhone(); });
        document.getElementById('back-btn')
            ?.addEventListener('click', () => this.showConversationList());
        document.getElementById('disconnect-btn')
            ?.addEventListener('click', () => this.disconnect());
        document.getElementById('mark-all-read-btn')
            ?.addEventListener('click', () => {
                const hasUnread = (this.state.conversations || [])
                        .some(c => (c.unread || 0) > 0);
                if (!hasUnread) return;
                this._confirm(
                        'Mark all conversations as read?',
                        () => this._markAllRead());
            });

        this.convList = new ConversationList(
            document.getElementById('conversation-list'),
            conv => {
                // Tapping a chat row clears the active chat-list search so
                // returning to the overview lands on the full unfiltered
                // list. Message-result clicks (`_jumpToMessage`) intentionally
                // skip this — the user wants to keep the message search
                // active so they can hop between matches.
                this._clearOverviewSearch();
                this.openConversation(conv);
            }
        );
        // The main chat-list account badge (which account owns each row) must
        // match Android's ConversationAdapter: show it when 2+ accounts are
        // ENABLED, and render getAccountLabel's user-part-vs-full-JID choice.
        // Inject the app-level helpers so ConversationList stays the single
        // source of that decision instead of deriving its own axis from the
        // visible conversation set.
        this.convList.multiAccountFn = () => this._enabledAccountCount() > 1;
        this.convList.accountLabelFn = (jid) => this._accountLabel(jid);
        // Speculative prefetch: when a conv row scrolls into view and we have
        // no fullLoad data for it yet, fetch its tail in the background so the
        // first tap renders without a server roundtrip. Reuses the same in-
        // flight gate as the eager top-10 prefetch so we don't double-fetch.
        this.convList.onRowVisible = (uuid) => this._prefetchChatTail(uuid);
        // Avatar swipe-right to mark read (mirrors Android). _markRead sends the
        // markRead action, zeroes the local unread and re-renders the list — the
        // row is preserved mid-animation via ConversationList._swipingRows.
        this.convList.onMarkRead = (conv) => { if (conv) this._markRead(conv.uuid); };
        this.convList.onStoryClick = async (contactJid) => {
            if (!this._stories || this._stories.length === 0) {
                await this.loadStories();
            }
            if (!this._stories) return;
            const bareJid = contactJid.split('/')[0];
            // Check own stories first (multiple accounts)
            const ownMatch = (this._myStories || []).find(s => s.contactJid === bareJid);
            if (ownMatch) {
                const ownSource = [{
                    contactJid: ownMatch.contactJid,
                    contactName: ownMatch.contactName,
                    avatar: ownMatch.avatar,
                    hasUnviewed: false,
                    items: ownMatch.items
                }];
                this._openStoryViewer(0, ownSource);
                return;
            }
            // Then check contact stories. Tapping a contact's avatar from the
            // chat list only plays that one contact (no cross-contact cycling).
            // Use the raw per-contact list so we see all their items, then play
            // view-once first (see _avatarTapStorySource).
            const idx = (this._stories || []).findIndex(cs =>
                cs.contactJid === bareJid || cs.contactJid === contactJid);
            if (idx >= 0) {
                const entry = this._avatarTapStorySource(this._stories[idx]);
                if (entry) this._openStoryViewer(0, [entry], false);
            }
        };
        this.convList.onArchive = conv => {
            if (this.protocol) {
                this._archiveAndRemove(conv);
                if (this.state.currentConversation?.uuid === conv.uuid) {
                    this.showConversationList();
                }
            }
        };
        this.convList.onDelete = conv => {
            this._confirm(`Delete "${conv.name || conv.jid}" and clear all messages?`, () => {
                if (this.protocol) {

                    this.protocol.deleteConversation(conv.uuid);
                    // Clear cached messages for this conversation
                    this.store.removeConv(conv.uuid);
                    this.cache.clearConversation(conv.uuid);
                    if (this.state.currentConversation?.uuid === conv.uuid) {
                        this.showConversationList();
                    }
                    this.loadConversations();
                }
            }, 'var(--error-text)');
        };
        this.convList.onPin = conv => {
            if (!this.protocol) return;
            // Optimistic flip — the phone will broadcast the authoritative
            // state back via the next conversationUpdate, but updating
            // locally keeps the star/bell row indicator from briefly
            // showing the old state.
            //
            // Look up the LIVE entry in state.conversations before
            // mutating. The `conv` ref captured by the context menu can
            // be orphaned if an incoming-message push replaced the array
            // between menu-open and click — mutating an orphan changes
            // nothing visible, so convList.update() sees the same
            // fingerprint and skips re-render (the reported "pin is
            // stuck when there's an unread counter" bug).
            this.protocol.togglePinned(conv.uuid);
            const live = (this.state.conversations || [])
                    .find(c => c.uuid === conv.uuid) || conv;
            live.pinned = !live.pinned;
            this.convList.update(this.state.conversations);
        };
        this.convList.onMute = (conv, durationMs) => {
            if (!this.protocol) return;
            // Same orphan-reference guard as onPin above.
            const live = (this.state.conversations || [])
                    .find(c => c.uuid === conv.uuid) || conv;
            if (durationMs === 0) {
                this.protocol.unmuteConversation(conv.uuid);
                live.muted = false;
                live.mutedTill = 0;
            } else {
                this.protocol.muteConversation(conv.uuid, durationMs);
                live.muted = true;
                // durationMs === -1 means "forever". Use a sentinel
                // above the bell-off threshold so the optimistic update
                // immediately renders as bell-off. Number.MAX_SAFE_INTEGER
                // (~9e15) is BELOW the JS-rounded image of Long.MAX_VALUE
                // (~9.22e18), so we'd render bell-paused until the phone
                // push lands; 9.5e18 is comfortably above MUTED_FOREVER_MIN.
                live.mutedTill = durationMs === -1
                        ? 9.5e18
                        : Date.now() + durationMs;
            }
            this.convList.update(this.state.conversations);
        };

        this.chatView = new ChatView(
            document.getElementById('messages'),
            document.getElementById('compose'),
            (uuid, body, urlPreview) => this.sendMessage(uuid, body, urlPreview)
        );
        // Expose the app handle so ChatView can read settings + use the
        // URL-preview fetch pipeline.
        this.chatView.app = this;
        // View-once is chosen per item in the upload confirm dialog
        // (chat.js _showDropConfirm), so the flag rides through here.
        this.chatView.onFileAttach = (uuid, file, viewOnce) =>
                this._enqueueFileSend(uuid, file, !!viewOnce);
        this.chatView.onMarkPlayed = (uuid, convUuid) => this._markPlayed(uuid, convUuid);
        // Historical-view callbacks: ChatView fires onHistoricalQueueChange
        // whenever a live push lands while parked in a search-jump context
        // window so we can update the "Back to chat (N new)" pill, and
        // onExitHistoricalRequested whenever the pill is clicked.
        this.chatView.onHistoricalQueueChange = (count) =>
                this._renderJumpLatestPill(count);
        this.chatView.onExitHistoricalRequested = () => this._exitHistoricalView();
        this.chatView.onSpeedChanged = (speed) => {
            if (this.protocol) this.protocol._sendEncrypted({ action: 'setPlaybackSpeed', speed });
        };
        this.chatView.onMediaRequest = (id, type, autoOpen) => this.loadMediaInline(id, type, autoOpen);
        this.chatView.onMediaDecodeError = (id) => this._handleMediaDecodeError(id);
        this.chatView.onThumbnailRequest = async (uuid) => {
            try {
                const convUuid = this.state.currentConversation?.uuid;
                const resp = await this.protocol.requestThumbnail(uuid, convUuid);
                if (resp?.thumbnail) return 'data:image/jpeg;base64,' + resp.thumbnail;
            } catch {}
            return null;
        };
        // A quote thumbnail was fetched on demand (lite/bulk reply with no inline
        // quoteThumb) and cached onto the message — persist it so re-opening the
        // chat draws it instantly instead of re-fetching and flickering again.
        this.chatView.onQuoteThumbResolved = (msg) => {
            try { this.cache.storeMessages(this.state.currentConversation?.uuid, [msg]); } catch {}
        };
        this.chatView.onGifFetch = (id) => {
            const msg = this.chatView.messages.find(m => m.uuid === id);
            if (msg) this._fetchMediaInline(msg);
        };
        this.chatView.onAvatarContextMenu = (e, msg) => this._showAvatarContextMenu(e, msg);
        this.chatView.onCancelReply = () => {
            if (this._replyTo) {
                document.getElementById('reply-preview').style.display = 'none';
                this._replyTo = null;
                this._clearPrivateMessageMode();
                this._updateSendMicBtn();
            }
        };
        // Step 1: Check file size on remote host
        this.chatView.onDownloadCheck = async (msgId, placeholder) => {
            const conv = this.state.currentConversation;
            const cUuid = conv?.uuid;
            try {
                placeholder.innerHTML = '';
                const prog = createCircularProgress(true, 'small');
                placeholder.appendChild(prog.el);
                placeholder.appendChild(document.createTextNode('Checking...'));
                const resp = await this.protocol.checkFile(msgId, cUuid);
                const fileType = resp.fileType || 'file';
                const fileSize = resp.fileSize || null;
                // Store on message object so it persists on re-render
                const msg = this.chatView?.messages?.find(m => m.uuid === msgId);
                if (msg) {
                    if (fileSize) msg.fileSize = fileSize;
                    if (fileType) msg.fileType = fileType;
                    try { this.cache.storeMessages(this.state.currentConversation?.uuid, [msg]); } catch {}
                }
                // Show file size in the message info line (sender · size · time)
                if (fileSize) {
                    const row = placeholder.closest('.message-row');
                    const footer = row?.querySelector('.message-footer');
                    if (footer && !footer.dataset.sizeAdded) {
                        const timeSpans = footer.querySelectorAll('.message-time');
                        const timeEl = timeSpans[timeSpans.length - 1];
                        if (timeEl) {
                            const sizeSpan = document.createElement('span');
                            sizeSpan.className = 'message-time';
                            sizeSpan.textContent = fileSize + ' · ';
                            footer.insertBefore(sizeSpan, timeEl);
                            footer.dataset.sizeAdded = 'true';
                        }
                    }
                }
                // Auto-download if file size is within the auto-accept threshold
                const fileSizeBytes = resp.fileSizeBytes || 0;
                if (this._autoAcceptFileSize > 0 && fileSizeBytes > 0
                        && fileSizeBytes <= this._autoAcceptFileSize) {
                    placeholder.dataset.ready = 'true';
                    if (this.chatView.onDownloadConfirm) {
                        this.chatView.onDownloadConfirm(msgId, placeholder);
                    }
                    return;
                }
                // Change button to "Download [file type]"
                placeholder.innerHTML = downloadIconSvg(msg?.mimeType);
                placeholder.appendChild(document.createTextNode('Download ' + (fileType || fileDescription(msg))));
                placeholder.dataset.ready = 'true';
            } catch (err) {
                const errMsg = this.chatView?.messages?.find(m => m.uuid === msgId);
                const desc = fileDescription(errMsg);
                placeholder.innerHTML = downloadIconSvg(errMsg?.mimeType);
                placeholder.appendChild(document.createTextNode('Check ' + desc + ' size'));
                placeholder.dataset.ready = '';
                this._showToast('Could not check ' + desc + ' size');
            }
        };
        // Step 2: Confirm download
        this.chatView.onDownloadConfirm = async (msgId, placeholder) => {
            // Prevent re-click while download is in progress
            if (this._mediaRetries && this._mediaRetries[msgId]) return;
            const conv = this.state.currentConversation;
            const cUuid = conv?.uuid;
            try {
                placeholder.innerHTML = '';
                const prog = createCircularProgress(true, 'small');
                placeholder.appendChild(prog.el);
                placeholder.appendChild(document.createTextNode('Downloading...'));
                const msg = this.chatView?.messages?.find(m => m.uuid === msgId);
                if (msg) msg._progressSetter = prog.setProgress;
                await this.protocol.confirmDownload(msgId, cUuid);
                this._startMediaRetry(msgId, prog.setProgress);
            } catch (err) {
                const errMsg = this.chatView?.messages?.find(m => m.uuid === msgId);
                const desc = fileDescription(errMsg);
                placeholder.innerHTML = downloadIconSvg(errMsg?.mimeType);
                placeholder.appendChild(document.createTextNode('Download ' + desc));
                placeholder.dataset.ready = 'true';
                this._showToast('Could not download ' + desc);
            }
        };
        // Auto-download handler for GIFs
        this.chatView.onAutoDownload = async (msgId, setProgress) => {
            const conv = this.state.currentConversation;
            const cUuid = conv?.uuid;
            try {
                await this.protocol.checkFile(msgId, cUuid);
                await this.protocol.confirmDownload(msgId, cUuid);
                this._startMediaRetry(msgId, setProgress);
            } catch (err) {
                console.warn('Auto-download failed for', msgId, err);
            }
        };
        this.chatView.onLoadOlder = (uuid, before) => this.loadOlderMessages(uuid, before);
        this.chatView.onContextAction = (action, msg, extra) => this._handleContextAction(action, msg, extra);
        this.chatView.onRetryMessage = (msg) => this._handleContextAction('sendAgain', msg);
        this.chatView.onSelectionChange = (selected) => this._handleSelectionChange(selected);

        // Selection bar buttons
        document.getElementById('sel-close').addEventListener('click', () => {
            this.chatView.exitSelectionMode();
        });
        document.getElementById('sel-reply').addEventListener('click', async () => {
            const sel = this.chatView.getSelectedMessages();
            this.chatView.exitSelectionMode();
            if (sel.length === 1) {
                await this._handleContextAction('quote', sel[0]);
            }
        });
        document.getElementById('sel-forward').addEventListener('click', () => {
            const sel = this.chatView.getSelectedMessages();
            if (sel.length > 0 && this.state.currentConversation) {
                this._handleContextAction('forward', sel[0], sel);
            }
            // Don't exit selection mode here — picker handles it
        });
        document.getElementById('sel-delete').addEventListener('click', () => {
            const sel = this.chatView.getSelectedMessages();
            if (sel.length === 0) return;
            this._showMultiDeleteDialog(sel);
        });

        // Context menu button handlers
        document.querySelectorAll('.ctx-emoji[data-emoji]').forEach(btn => {
            btn.addEventListener('click', () => {
                const emoji = btn.dataset.emoji;
                const msg = this.chatView._ctxMsg;
                if (msg) this._handleContextAction('toggleReaction', msg, emoji);
                document.getElementById('ctx-menu').style.display = 'none';
                document.querySelectorAll('.message.highlighted').forEach(m => m.classList.remove('highlighted'));
            });
            // Right-click on skin-tone-capable quick reactions to show tone picker
            if (btn.dataset.skin) {
                btn.addEventListener('contextmenu', (e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    this._showQuickSkinTonePicker(btn);
                });
            }
        });
        document.getElementById('ctx-react-more')?.addEventListener('click', () => {
            const msg = this.chatView._ctxMsg;
            document.getElementById('ctx-menu').style.display = 'none';
            document.querySelectorAll('.message.highlighted').forEach(m => m.classList.remove('highlighted'));
            if (msg) this._handleContextAction('addReaction', msg);
        });
        document.querySelectorAll('.ctx-action').forEach(btn => {
            btn.addEventListener('click', () => {
                const action = btn.dataset.action;
                const msg = this.chatView._ctxMsg;
                const msgEl = this.chatView._ctxMsgEl;
                document.getElementById('ctx-menu').style.display = 'none';
                document.querySelectorAll('.message.highlighted').forEach(m => m.classList.remove('highlighted'));
                if (action === 'select' && msg && msgEl) {
                    const row = msgEl.closest('.message-row') || msgEl;
                    this.chatView._enterSelectionMode(msg, row);
                } else if (msg) {
                    this._handleContextAction(action, msg);
                }
            });
        });
        this.chatView.onImageClick = (src, title, type, msg) => this.openImageViewer(src, title, type, msg);
        this.chatView.onViewOnceOpen = (msg) => this.openViewOnce(msg);
        // Tap a quote → jump to & flash the original message. It's in the
        // already-open conversation, so flash it in place when it's loaded
        // (no chat re-open); only fall back to the server "load context"
        // slow path when the target is outside the loaded window.
        this.chatView.onQuoteClick = (uuid) => {
            const c = this.state.currentConversation;
            if (!c || !uuid) return;
            if (!this._flashLoadedMessage(uuid)) {
                this._loadJumpContext(c.uuid, uuid);
            }
        };
        this.chatView._avatarCache = this.avatarCache;
        // Conv-list rows resolve hash avatars through the same cache (getSync fast
        // path + lazy fetch); update() batch-prefetches their hashes.
        this.convList._avatarCache = this.avatarCache;
        // When a new avatar bytes load, refresh DOM nodes that reference that hash
        this.avatarCache.onAvatarReady((hash, url) => {
            const nodes = document.querySelectorAll(`[data-avatar-hash="${hash}"]`);
            for (const node of nodes) {
                node.style.background = `url(${url}) center/cover`;
                node.textContent = '';
            }
        });

        // Subscribe ChatView to the store: when a message is added/updated
        // to the active conversation, refresh the rendered view. This
        // removes every direct chatView.appendMessage call from push
        // event handlers and makes cross-chat contamination impossible.
        this.store.on('messageAdded', (convUuid, msg) => {
            if (this.store.isActive(convUuid) && this.chatView) {
                this.chatView.appendMessage(msg);
                // Push-arrived media: setMessages' _fetchMediaForMessages
                // pass only covers the initial chat-open render. For a
                // message inserted live via this path, kick the fetch
                // ourselves — otherwise a freshly-received image just
                // paints "Loading image…" forever because nothing ever
                // calls _fetchMediaInline for it.
                if (msg && msg.hasMedia && msg.mimeType
                        && !msg.mediaBlobUrl
                        && !(msg.imageData && msg.imageData !== '_blob_')
                        && !(msg.mediaData && msg.mediaData !== '_blob_')
                        && !msg.needsDownload) {
                    this._fetchMediaForMessages([msg]).catch(() => {});
                }
                // A new message means the chat is live, so any "Joining…" /
                // "Rejoining…" spinner banner can be dismissed. Real MUC
                // error banners (kick/ban/etc.) are left alone — only the
                // live mucUpdate push (which carries the fresh state) is
                // allowed to clear them, otherwise a stray system message
                // arriving after a kick would mask the banner.
                const bannerEl = document.getElementById('chat-banner');
                if (bannerEl && bannerEl.style.display !== 'none'
                        && bannerEl.querySelector('.spinner')) {
                    bannerEl.style.display = 'none';
                    bannerEl.dataset.kind = '';
                    bannerEl.innerHTML = '';
                }
            }
        });
        this.store.on('messageRemoved', (convUuid, uuid) => {
            if (this.store.isActive(convUuid) && this.chatView) {
                this.chatView.removeMessage(uuid);
            }
            try { this.cache.deleteMessage(uuid); } catch {}
        });

        this.store.on('messageUpdated', (convUuid, uuid, patch, msg) => {
            if (!this.store.isActive(convUuid) || !this.chatView) return;
            // Received view-once media must always re-render through the
            // view-once renderer (placeholder / spent tombstone) — never patch
            // a pushed thumbnail or fileAvailable into it in place, which would
            // reveal the media inline without a tap.
            const viewOnceReceived = msg && msg.viewOnce
                    && (msg.status === undefined || msg.status === 0);
            if (patch && 'status' in patch && Object.keys(patch).length === 1) {
                this.chatView.updateMessageStatus(uuid, patch.status);
            } else if (viewOnceReceived) {
                this.chatView.replaceMessage(uuid, msg);
            } else if (patch && ('isDeleted' in patch || 'isFileDeleted' in patch
                    || 'viewOnceSpent' in patch || 'viewOnce' in patch)) {
                // Any transition in or out of the deleted layouts
                // (regular ↔ "This message was deleted" ↔ "File deleted"),
                // a view-once message becoming spent, OR a message becoming
                // (or ceasing to be) view-once, requires a structural re-render
                // — the bubble shape differs (normal media/player vs the "tap to
                // view/listen" button) and the in-place patcher can't toggle
                // that. The viewOnce transition is what flips a one-time voice
                // note from a mistakenly-shown normal player to the button.
                this.chatView.replaceMessage(uuid, msg);
                // After a re-download lifts the file-deleted state, the
                // bubble is now a media bubble but has no blob yet — kick
                // off the same fetch path the initial load uses.
                if (!msg.isDeleted && !msg.isFileDeleted
                        && msg.hasMedia && !msg.mediaBlobUrl) {
                    this._fetchMediaForMessages([msg]).catch(() => {});
                }
            } else {
                this.chatView.updateMessageInPlace(uuid, msg);
            }
            if (patch && patch.readBy) this.chatView.refreshReadMarkers();
        });

        // New chat FAB
        // Emoji picker
        document.getElementById('emoji-toggle')?.addEventListener('click', () => {
            const picker = document.getElementById('emoji-picker');
            const wasOpen = picker.style.display !== 'none';
            const wasReaction = wasOpen && this._emojiReactionTarget != null;
            // If open in reaction mode, swap to compose-input mode instead of toggling closed
            if (wasReaction) {
                this._emojiReactionTarget = null;
                picker.style.position = '';
                picker.style.top = '';
                picker.style.left = '';
                picker.style.bottom = '';
                picker.style.transform = '';
                document.getElementById('emoji-backspace')?.style.removeProperty('display');
                document.getElementById('emoji-space')?.style.removeProperty('display');
                document.getElementById('emoji-search')?.focus();
                return;
            }
            if (wasOpen) {
                this._closeEmojiPicker();
            } else {
                this._ensureEmojiPicker();
                picker.style.display = 'flex';
                document.getElementById('emoji-backspace')?.style.removeProperty('display');
                document.getElementById('emoji-space')?.style.removeProperty('display');
                document.getElementById('emoji-search')?.focus();
            }
        });
        document.getElementById('emoji-close')?.addEventListener('click', () => this._closeEmojiPicker());
        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape' && document.getElementById('emoji-picker')?.style.display !== 'none') {
                this._closeEmojiPicker();
            }
        });
        document.addEventListener('keydown', (e) => {
            if (e.key !== 'Escape') return;
            if (this.chatView && this.chatView._selectionMode) {
                this.chatView.exitSelectionMode();
            }
        });
        document.addEventListener('click', (e) => {
            const picker = document.getElementById('emoji-picker');
            if (!picker || picker.style.display === 'none') return;
            const input = document.querySelector('.compose-input');
            if (picker.contains(e.target) || e.target.closest('#emoji-toggle')
                    || e.target.closest('#ctx-react-more')
                    || e.target.closest('.ctx-emoji')
                    || (input && input.contains(e.target))) return;
            this._closeEmojiPicker();
        });
        document.getElementById('emoji-backspace')?.addEventListener('click', () => {
            const searchEl = document.getElementById('emoji-search');
            if (searchEl && searchEl.value) {
                const arr = [...searchEl.value];
                arr.pop();
                searchEl.value = arr.join('');
                searchEl.dispatchEvent(new Event('input'));
                return;
            }
            const input = document.querySelector('.compose-input');
            if (!input) return;
            const start = input.selectionStart;
            const end = input.selectionEnd;
            if (start !== end) {
                input.value = input.value.substring(0, start) + input.value.substring(end);
                input.selectionStart = input.selectionEnd = start;
            } else if (start > 0) {
                // Delete one code-point (handles emoji surrogates)
                const before = input.value.substring(0, start);
                const arr = [...before];
                arr.pop();
                const newBefore = arr.join('');
                input.value = newBefore + input.value.substring(end);
                input.selectionStart = input.selectionEnd = newBefore.length;
            }
            input.focus();
        });
        document.getElementById('emoji-space')?.addEventListener('click', () => {
            const searchEl = document.getElementById('emoji-search');
            if (searchEl && document.activeElement === searchEl) {
                const s = searchEl.selectionStart, e = searchEl.selectionEnd;
                searchEl.value = searchEl.value.substring(0, s) + ' ' + searchEl.value.substring(e);
                searchEl.selectionStart = searchEl.selectionEnd = s + 1;
                searchEl.dispatchEvent(new Event('input'));
                return;
            }
            const input = document.querySelector('.compose-input');
            if (!input) return;
            const s = input.selectionStart, e = input.selectionEnd;
            input.value = input.value.substring(0, s) + ' ' + input.value.substring(e);
            input.selectionStart = input.selectionEnd = s + 1;
            input.focus();
        });
        // Defer the picker's 24 KB catalog fetch + ~655-button DOM build until
        // the user first opens it — most sessions never do. _ensureEmojiPicker()
        // wires it lazily and idempotently on first open (see the open paths).
        this._emojiSelectHandler = (emoji) => {
            // Reaction mode — send as reaction to the target message
            if (this._emojiReactionTarget) {
                const targetMsg = this._emojiReactionTarget;
                this._closeEmojiPicker();
                this._handleContextAction('toggleReaction', targetMsg, emoji);
                return;
            }
            const input = document.querySelector('.compose-input');
            if (input) {
                const start = input.selectionStart;
                input.value = input.value.substring(0, start) + emoji + input.value.substring(input.selectionEnd);
                input.selectionStart = input.selectionEnd = start + emoji.length;
                input.focus();
                input.dispatchEvent(new Event('input'));
            }
        };

        // Mic: assume available, request permission on first press
        this._hasMic = true;
        this._micPermissionChecked = false;
        const composeInput = document.querySelector('.compose-input');
        const sendMicBtn = document.getElementById('send-mic-btn');
        if (composeInput && sendMicBtn) {
            composeInput.addEventListener('input', () => this._updateSendMicBtn());
            let wasMicVisible = false;
            sendMicBtn.addEventListener('mousedown', () => {
                const micIcon = sendMicBtn.querySelector('.icon-mic');
                wasMicVisible = micIcon && micIcon.style.display !== 'none';
            });
            sendMicBtn.addEventListener('click', async () => {
                // Close icon visible = dismiss edit mode or private message mode
                const closeIcon = sendMicBtn.querySelector('.icon-close');
                if (closeIcon && closeIcon.style.display !== 'none') {
                    if (this._editingMsg) {
                        this._cancelEditMode();
                    } else {
                        this._clearPrivateMessageMode();
                    }
                    return;
                }
                // Edit icon visible = commit edit
                const editIcon = sendMicBtn.querySelector('.icon-edit');
                if (editIcon && editIcon.style.display !== 'none') {
                    await this._commitEdit();
                    return;
                }
                if (!wasMicVisible) return;
                if (!this._mediaRecorder) {
                    if (!this._micPermissionChecked) {
                        this._micPermissionChecked = true;
                        try {
                            const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
                            stream.getTracks().forEach(t => t.stop());
                            this._hasMic = true;
                            this._startRecording();
                        } catch {
                            this._hasMic = false;
                            this._updateSendMicBtn();
                        }
                    } else if (this._hasMic) {
                        this._startRecording();
                    }
                }
            });
        }

        // Recording controls
        document.getElementById('recording-cancel')?.addEventListener('click', () => this._cancelRecording());
        document.getElementById('recording-pause')?.addEventListener('click', () => this._toggleRecordingPause());
        document.getElementById('recording-view-once')?.addEventListener('click', () => this._toggleRecordingViewOnce());
        const recSendBtn = document.getElementById('recording-send');
        if (recSendBtn) {
            let lastClickTime = 0;
            let hintTimer = null;
            recSendBtn.addEventListener('click', () => {
                const now = Date.now();
                if (now - lastClickTime < 400) {
                    // Double click — send
                    clearTimeout(hintTimer);
                    const hint = recSendBtn.querySelector('.rec-send-hint');
                    if (hint) hint.remove();
                    this._stopAndSendRecording();
                    lastClickTime = 0;
                } else {
                    // First click — show hint
                    lastClickTime = now;
                    let hint = recSendBtn.querySelector('.rec-send-hint');
                    if (!hint) {
                        hint = document.createElement('span');
                        hint.className = 'rec-send-hint';
                        hint.textContent = 'Double-click to send';
                        recSendBtn.parentElement.appendChild(hint);
                    }
                    clearTimeout(hintTimer);
                    hintTimer = setTimeout(() => {
                        hint.remove();
                    }, 2000);
                }
            });
        }

        // Scroll-to-bottom button
        document.getElementById('scroll-bottom-btn')
            ?.addEventListener('click', () => {
                const msgs = document.getElementById('messages');
                msgs.scrollTo({ top: msgs.scrollHeight, behavior: 'smooth' });
            });
        // "Back to chat" pill — only visible while the chat is parked
        // on a search-jump context window. Click delegates to ChatView
        // which fires onExitHistoricalRequested → _exitHistoricalView.
        document.getElementById('jump-latest-btn')
            ?.addEventListener('click', () => {
                this.chatView?.onExitHistoricalRequested?.();
            });
        // Adjust scroll button when reply/recording bar appears
        const replyPreview = document.getElementById('reply-preview');
        const recordingBar = document.getElementById('recording-bar');
        const scrollBtn = document.getElementById('scroll-bottom-btn');
        const updateScrollBtnPos = () => {
            if (!scrollBtn) return;
            let extra = 0;
            if (replyPreview && replyPreview.style.display !== 'none') {
                extra = replyPreview.offsetHeight;
            } else if (recordingBar && recordingBar.style.display !== 'none') {
                extra = recordingBar.offsetHeight;
            }
            scrollBtn.style.bottom = (80 + extra) + 'px';
        };
        if (replyPreview) new MutationObserver(updateScrollBtnPos).observe(replyPreview, { attributes: true, attributeFilter: ['style'] });
        if (recordingBar) new MutationObserver(updateScrollBtnPos).observe(recordingBar, { attributes: true, attributeFilter: ['style'] });

        const msgs = document.getElementById('messages');
        msgs?.addEventListener('scroll', () => this._refreshScrollBottomBtn());

        // Paste image from clipboard
        document.querySelector('.compose-input')?.addEventListener('paste', (e) => {
            const items = e.clipboardData?.items;
            if (!items) return;
            for (const item of items) {
                if (item.type.startsWith('image/')) {
                    e.preventDefault();
                    const file = item.getAsFile();
                    if (file && this.state.currentConversation) {
                        this._confirmSendPastedImage(file);
                    }
                    return;
                }
            }
        });

        // Reply / Edit cancel
        document.getElementById('reply-cancel')?.addEventListener('click', () => {
            if (this._editingMsg) {
                this._cancelEditMode();
            } else {
                document.getElementById('reply-preview').style.display = 'none';
                this._replyTo = null;
                this._clearPrivateMessageMode();
                this._updateSendMicBtn();
            }
        });

        // Kebab menu
        document.getElementById('chat-kebab')?.addEventListener('click', (e) => {
            this._showChatKebabMenu(e);
        });

        // Voice requests toolbar badge (moderator) — opens the approve/decline dialog.
        document.getElementById('chat-voice-requests')?.addEventListener('click', () => {
            const conv = this.state.currentConversation;
            if (conv) this._showVoiceRequestsDialog(conv);
        });

        // Disappearing-messages chip — tap to change duration or turn off.
        document.getElementById('chat-ephemeral-btn')?.addEventListener('click', () => {
            const conv = this.state.currentConversation;
            if (conv && conv.mode === 0) this._showEphemeralDialog(conv, true, null);
        });
        // Expire disappearing messages whose timer elapsed while the chat is
        // open. The phone is the source of truth (and soft-deletes too); this
        // just keeps the open thread current without a reload.
        setInterval(() => this._expireEphemeralMessages(), 15000);

        // Call buttons
        document.getElementById('call-audio-btn')
            ?.addEventListener('click', () => this._initiateCall(false));
        document.getElementById('call-video-btn')
            ?.addEventListener('click', () => this._initiateCall(true));
        document.getElementById('call-accept-btn')
            ?.addEventListener('click', () => this._acceptIncomingCall());
        document.getElementById('call-reject-btn')
            ?.addEventListener('click', () => this._rejectIncomingCall());
        document.getElementById('call-video-accept-btn')
            ?.addEventListener('click', () => this._acceptVideoSwitch());
        document.getElementById('call-video-reject-btn')
            ?.addEventListener('click', () => this._rejectVideoSwitch());
        document.getElementById('call-silence-btn')
            ?.addEventListener('click', () => this._silenceIncomingCall());
        document.getElementById('call-hangup-btn')
            ?.addEventListener('click', () => this._endCurrentCall());
        document.getElementById('call-mute-btn')
            ?.addEventListener('click', () => this._toggleCallMute());
        document.getElementById('call-video-toggle-btn')
            ?.addEventListener('click', () => this._toggleCamera());
        document.getElementById('call-screen-toggle-btn')
            ?.addEventListener('click', () => this._toggleScreenShare());
        document.getElementById('call-msg-btn')
            ?.addEventListener('click', () => this._minimizeCall());
        document.getElementById('call-ongoing-btn')
            ?.addEventListener('click', () => this._restoreCallView());

        // Sidebar tabs (Chats / Stories)
        document.querySelectorAll('.sidebar-tab').forEach(tab => {
            tab.addEventListener('click', () => {
                document.querySelectorAll('.sidebar-tab').forEach(t => t.classList.remove('active'));
                tab.classList.add('active');
                const which = tab.dataset.tab;
                // Reset both search bars on tab switch — chat-list query and
                // stories filter shouldn't persist when the user moves to a
                // different surface.
                this._clearOverviewSearch();
                document.getElementById('search-container').style.display = which === 'chats' ? '' : 'none';
                document.getElementById('conversation-list').style.display = which === 'chats' ? '' : 'none';
                document.getElementById('new-chat-fab').style.display = which === 'chats' ? '' : 'none';
                document.getElementById('stories-view').style.display = which === 'stories' ? '' : 'none';
                if (which === 'stories') {
                    // Hidden section starts collapsed every time the tab opens.
                    this._storiesHiddenCollapsed = true;
                    this._renderStoriesList();
                    clearInterval(this._storiesTimeRefresh);
                    this._storiesTimeRefresh = setInterval(() => this._refreshStoryTimes(), 30000);
                } else {
                    clearInterval(this._storiesTimeRefresh);
                }
            });
        });

        // Stories search filter
        document.getElementById('stories-search-input')?.addEventListener('input', (e) => {
            const q = e.target.value.trim().toLowerCase();
            this._storiesFilter = q;
            this._renderStoriesList();
        });

        // PiP controls
        document.getElementById('pip-hangup')
            ?.addEventListener('click', (e) => { e.stopPropagation(); this._hidePip(); this._endCurrentCall(); });

        // Story viewer controls
        document.getElementById('story-viewer-close')
            ?.addEventListener('click', () => this._closeStoryViewer());
        this._storyMuted = localStorage.getItem('story-muted') === 'true';
        this._updateStoryMuteIcon();
        document.getElementById('story-viewer-mute')
            ?.addEventListener('click', () => {
                this._storyMuted = !this._storyMuted;
                localStorage.setItem('story-muted', this._storyMuted);
                this._updateStoryMuteIcon();
                const video = document.querySelector('#story-viewer-content video');
                if (video) video.muted = this._storyMuted;
            });
        document.addEventListener('keydown', (e) => {
            if (document.getElementById('story-viewer')?.style.display === 'flex') {
                if (e.key === 'Escape') this._closeStoryViewer();
                else if (e.key === 'ArrowRight') this._nextStoryItem();
                else if (e.key === 'ArrowLeft') this._prevStoryItem();
            }
        });

        // Press anywhere in the viewer pauses the progress bar; a quick release
        // (under TAP_MAX_MS, with little movement) is treated as a tap and steps
        // prev/next based on which half of the viewer was touched.
        const storyViewer = document.getElementById('story-viewer');
        const storyHeader = document.querySelector('.story-viewer-header');
        const TAP_MAX_MS = 200;
        const TAP_MAX_MOVE_PX = 10;
        let pressStart = null;
        const beganInHeader = (target) =>
            storyHeader && (storyHeader === target || storyHeader.contains(target));
        const onPress = (e) => {
            if (e.type === 'mousedown' && e.button !== 0) return;
            if (beganInHeader(e.target)) return;
            const t = e.touches && e.touches[0];
            pressStart = {
                time: Date.now(),
                x: t ? t.clientX : e.clientX,
                y: t ? t.clientY : e.clientY,
            };
            this._pauseStoryForHold();
        };
        const onRelease = (e) => {
            if (!pressStart) return;
            const start = pressStart;
            pressStart = null;
            this._resumeStoryFromHold();
            if (e.type === 'mouseleave' || e.type === 'touchcancel') return;
            const elapsed = Date.now() - start.time;
            if (elapsed > TAP_MAX_MS) return;
            let endX = start.x, endY = start.y;
            const ct = e.changedTouches && e.changedTouches[0];
            if (ct) { endX = ct.clientX; endY = ct.clientY; }
            else if (typeof e.clientX === 'number') { endX = e.clientX; endY = e.clientY; }
            if (Math.abs(endX - start.x) > TAP_MAX_MOVE_PX
                    || Math.abs(endY - start.y) > TAP_MAX_MOVE_PX) return;
            const rect = storyViewer.getBoundingClientRect();
            const relX = (start.x - rect.left) / rect.width;
            if (relX < 0.5) this._prevStoryItem();
            else this._nextStoryItem();
        };
        if (storyViewer) {
            storyViewer.addEventListener('mousedown', onPress);
            storyViewer.addEventListener('mouseup', onRelease);
            storyViewer.addEventListener('mouseleave', onRelease);
            storyViewer.addEventListener('touchstart', onPress, { passive: true });
            storyViewer.addEventListener('touchend', onRelease);
            storyViewer.addEventListener('touchcancel', onRelease);
        }

        // Search
        this._searchConvUuid = null;
        let searchTimer = null;
        const searchInput = document.getElementById('search-input');
        searchInput?.addEventListener('input', (e) => {
            clearTimeout(searchTimer);
            const q = e.target.value.trim();
            if (q.length < 1) {
                // Invalidate any in-flight protocol.search so its late
                // reply can't repaint the panel with stale results once
                // we've cleared everything below.
                this._searchVersion = (this._searchVersion || 0) + 1;
                document.getElementById('search-results')?.remove();
                // Restore all conv-list rows that had been hidden by an
                // earlier query; conv-list itself stays visible since we no
                // longer toggle it off when searching.
                this.convList?.setSearchLoading?.(false);
                const convListEl = document.getElementById('conversation-list');
                if (convListEl) convListEl.style.display = '';
                this._filterConvList('');
                return;
            }
            // Immediately hide every conv-list row and show the search
            // spinner — without this the previously-visible rows linger
            // until the (debounced + awaited) API call returns, which
            // reads as "did the search even register?". Filtered rows
            // come back after _showSearchResults completes.
            this.convList?.setSearchLoading?.(true);
            this._showSearchLoading();
            searchTimer = setTimeout(() => this._performSearch(q, this._searchConvUuid), 400);
        });
        // Tabbing away from an empty scoped search also exits scope.
        searchInput?.addEventListener('blur', () => {
            if (!searchInput.value.trim() && this._searchConvUuid) {
                this._clearSearchScope();
            }
        });

        // The X clears typed text first; pressed again while empty (and scoped)
        // it exits the "Search in <chat>" mode back to the general search.
        this._wireSearchClear('search-input', 'search-clear', () => this._clearSearchScope());
        this._wireSearchClear('stories-search-input', 'stories-search-clear');

        this._initTheme();
        document.getElementById('theme-toggle-btn')?.addEventListener('click', () => this._toggleTheme());

        this._setupSidebarResize();

        document.getElementById('new-chat-fab')
            ?.addEventListener('click', () => {
                const picker = document.getElementById('contact-picker');
                if (picker && picker.style.display !== 'none') {
                    this.hideContactPicker();
                } else {
                    this.showContactPicker();
                }
            });
        document.getElementById('close-picker')
            ?.addEventListener('click', () => this.hideContactPicker());
        document.getElementById('contact-search')
            ?.addEventListener('input', (e) => this._filterContacts(e.target.value));
        // Tap toolbar avatar — open the story if the contact has one,
        // otherwise fall through to contact details. Mirrors the chat-list
        // avatar tap: own stories (own account / chat-with-self edge case)
        // checked first via _myStories, then contact stories via _stories.
        // Both paths pass a single-element source so the viewer scopes to
        // this contact only and doesn't cycle into other users' stories.
        document.getElementById('chat-toolbar-avatar')
            ?.addEventListener('click', async () => {
                const conv = this.state.currentConversation;
                if (conv?.hasStory) {
                    if (!this._stories || this._stories.length === 0) await this.loadStories();
                    const bareJid = conv.jid?.split('/')[0];
                    const ownMatch = (this._myStories || []).find(
                        s => s.contactJid === bareJid);
                    if (ownMatch) {
                        const ownSource = [{
                            contactJid: ownMatch.contactJid,
                            contactName: ownMatch.contactName,
                            avatar: ownMatch.avatar,
                            hasUnviewed: false,
                            items: ownMatch.items
                        }];
                        this._openStoryViewer(0, ownSource);
                        return;
                    }
                    if (this._stories) {
                        const idx = this._stories.findIndex(cs =>
                            cs.contactJid === bareJid || cs.contactJid === conv.jid);
                        if (idx >= 0) {
                            const entry = this._avatarTapStorySource(this._stories[idx]);
                            if (entry) this._openStoryViewer(0, [entry], false);
                            return;
                        }
                    }
                }
                this.showContactDetails();
            });
        document.getElementById('chat-header-name')
            ?.addEventListener('click', () => this.showContactDetails());
        document.getElementById('close-details')
            ?.addEventListener('click', () => this.hideContactDetails());
        document.getElementById('details-kebab')
            ?.addEventListener('click', (e) => this._showDetailsKebabMenu(e));
        document.getElementById('details-qr-btn')
            ?.addEventListener('click', () => this._showContactQrCode());
        document.getElementById('details-lock-btn')
            ?.addEventListener('click', (e) => this._showEncryptionMenu(e));

        // Image viewer
        this._viewerRotation = 0;
        document.getElementById('viewer-close')
            ?.addEventListener('click', () => this.closeImageViewer());
        document.getElementById('viewer-rotate')
            ?.addEventListener('click', () => this._rotateViewer());
        document.getElementById('viewer-reply')
            ?.addEventListener('click', () => this._viewerReply());
        document.getElementById('viewer-forward')
            ?.addEventListener('click', () => this._viewerForward());
        const viewerBody = document.getElementById('viewer-body');
        let isDragging = false, dragStartX = 0, dragStartY = 0, panStartX = 0, panStartY = 0, didDrag = false;
        viewerBody?.addEventListener('mousedown', (e) => {
            if (!viewerBody.classList.contains('zoomed')) return;
            isDragging = true;
            didDrag = false;
            dragStartX = e.clientX;
            dragStartY = e.clientY;
            panStartX = this._panX || 0;
            panStartY = this._panY || 0;
            viewerBody.classList.add('dragging');
            e.preventDefault();
        });
        document.addEventListener('mousemove', (e) => {
            if (!isDragging) return;
            const dx = e.clientX - dragStartX;
            const dy = e.clientY - dragStartY;
            if (Math.abs(dx) > 3 || Math.abs(dy) > 3) didDrag = true;
            this._panX = panStartX + dx / (this._zoomScale || 2.5);
            this._panY = panStartY + dy / (this._zoomScale || 2.5);
            this._updateViewerTransform();
        });
        document.addEventListener('mouseup', () => {
            if (isDragging) {
                isDragging = false;
                viewerBody.classList.remove('dragging');
            }
        });
        viewerBody?.addEventListener('click', (e) => {
            if (didDrag) { didDrag = false; return; }
            if (e.target.id === 'viewer-body') this.closeImageViewer();
            else this._toggleZoom(e.clientX, e.clientY);
        });
        viewerBody?.addEventListener('touchstart', (e) => {
            if (!viewerBody.classList.contains('zoomed') || e.touches.length !== 1) return;
            isDragging = true;
            didDrag = false;
            dragStartX = e.touches[0].clientX;
            dragStartY = e.touches[0].clientY;
            panStartX = this._panX || 0;
            panStartY = this._panY || 0;
        }, { passive: true });
        viewerBody?.addEventListener('touchmove', (e) => {
            if (!isDragging || e.touches.length !== 1) return;
            const dx = e.touches[0].clientX - dragStartX;
            const dy = e.touches[0].clientY - dragStartY;
            if (Math.abs(dx) > 3 || Math.abs(dy) > 3) didDrag = true;
            this._panX = panStartX + dx / (this._zoomScale || 2.5);
            this._panY = panStartY + dy / (this._zoomScale || 2.5);
            this._updateViewerTransform();
        }, { passive: true });
        viewerBody?.addEventListener('touchend', () => { isDragging = false; });
        // Wheel zoom toward mouse position
        viewerBody?.addEventListener('wheel', (e) => {
            e.preventDefault();
            const img = document.getElementById('viewer-img');
            const oldScale = this._zoomScale || 1;
            const delta = e.deltaY > 0 ? -0.3 : 0.3;
            const newScale = Math.min(10, Math.max(1, oldScale + delta));
            if (newScale === oldScale) return;
            // Mouse position relative to image center
            const rect = img.getBoundingClientRect();
            const cx = rect.left + rect.width / 2;
            const cy = rect.top + rect.height / 2;
            const mx = e.clientX - cx;
            const my = e.clientY - cy;
            // Adjust pan so the point under the mouse stays fixed
            const px = this._panX || 0;
            const py = this._panY || 0;
            this._panX = px - mx * (1 / oldScale - 1 / newScale);
            this._panY = py - my * (1 / oldScale - 1 / newScale);
            this._zoomScale = newScale;
            if (newScale > 1) {
                viewerBody.classList.add('zoomed');
            } else {
                viewerBody.classList.remove('zoomed');
                this._panX = 0;
                this._panY = 0;
            }
            this._updateViewerTransform();
        }, { passive: false });
        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape') this.closeImageViewer();
        });

        // Tab switching
        document.querySelectorAll('.picker-tab').forEach(tab => {
            tab.addEventListener('click', () => {
                document.querySelectorAll('.picker-tab').forEach(t => t.classList.remove('active'));
                tab.classList.add('active');
                this._activePickerTab = tab.dataset.tab;
                // Keep search text, apply filter to new tab
                const q = document.getElementById('contact-search')?.value || '';
                this._filterContacts(q);
            });
        });
        this._activePickerTab = 'contacts';
        this._hideOffline = false;
        document.getElementById('picker-add-btn')?.addEventListener('click', (e) => {
            this._showPickerAddMenu(e);
        });
        document.getElementById('hide-offline-btn')?.addEventListener('click', () => {
            this._hideOffline = !this._hideOffline;
            const btn = document.getElementById('hide-offline-btn');
            if (btn) {
                btn.classList.toggle('active', this._hideOffline);
                btn.title = this._hideOffline ? 'Show all contacts' : 'Hide offline contacts';
                // Swap icon: person vs person-off
                btn.innerHTML = this._hideOffline
                    ? '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M8.65 5.82C9.36 4.72 10.6 4 12 4c2.21 0 4 1.79 4 4 0 1.4-.72 2.64-1.82 3.35L8.65 5.82zM20 17.17c-.02-1.1-.63-2.11-1.61-2.62-.54-.28-1.13-.54-1.77-.76L20 17.17zm1.19 4.02L2.81 2.81 1.39 4.22l8.89 8.89c-1.88.07-3.9.46-5.78 1.44C3.46 15.12 2.62 16.29 2 17.5V20h15.17l2.61 2.61 1.41-1.42z"/></svg>'
                    : '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>';
            }
            this._renderActiveTab();
        });

        // Typing detection on input
        const input = document.querySelector('.compose-input');
        if (input) {
            input.addEventListener('input', () => this._sendTyping());
        }
    }

    _initNotifications() {
        // Browser notifications are a bonus — in-app notifications work without permission
    }

    /**
     * Short "OS - Browser" label parsed from navigator.userAgent. Sent
     * to the phone via the clientInfo envelope so it can show it in the
     * linked-devices UI. Version numbers are intentionally omitted —
     * they churn on every browser auto-update and aren't useful for
     * "is this the right device" identification.
     */
    _clientPlatformLabel() {
        try {
            const ua = navigator.userAgent || '';
            let os = null;
            if (/Android/i.test(ua)) os = 'Android';
            else if (/iPhone|iPad|iPod/i.test(ua)) os = 'iOS';
            else if (/Mac OS X/i.test(ua)) os = 'macOS';
            else if (/Windows/i.test(ua)) os = 'Windows';
            else if (/CrOS/i.test(ua)) os = 'ChromeOS';
            else if (/Linux/i.test(ua)) os = 'Linux';
            let browser = null;
            // Order matters: Edge/Opera/Brave/Vivaldi UAs all also
            // include "Chrome", so check them first.
            if (/Edg\//i.test(ua)) browser = 'Edge';
            else if (/OPR\//i.test(ua) || /Opera/i.test(ua)) browser = 'Opera';
            else if (/Vivaldi/i.test(ua)) browser = 'Vivaldi';
            else if (/Brave/i.test(ua)) browser = 'Brave';
            else if (/Firefox/i.test(ua)) browser = 'Firefox';
            else if (/Chrome/i.test(ua)) browser = 'Chrome';
            else if (/Safari/i.test(ua)) browser = 'Safari';
            // Graceful fallback: emit whichever halves we identified.
            // If both are unknown, return null so the phone skips the
            // clientInfo send and the UI doesn't show "Unknown - Browser".
            if (os && browser) return os + ' - ' + browser;
            if (os) return os;
            if (browser) return browser;
            return null;
        } catch {
            return null;
        }
    }

    _initVisibility() {
        // "Focused" = the tab is visible AND the browser window itself
        // has OS focus. visibilitychange alone only fires for tab
        // hidden/visible (minimised, background tab, screen lock) — it
        // doesn't flip when the browser stays maximised but the user
        // alt-tabs to another app. window.blur catches that case so
        // notifications still fire for the open chat when the user is
        // working elsewhere.
        const refocus = () => {
            this._tabFocused = true;
            this._sendActivity(true);
            // Don't blanket-reset the badge — _resetUnreadCount() zeroes
            // the Chats-tab pill, which is wrong when other chats are
            // still unread. Recompute from authoritative state instead;
            // the open chat is cleared just below via _markRead and the
            // resulting conversationUpdate push will _syncTitleUnreadCount
            // again with the new count.
            this._syncTitleUnreadCount();
            // Catch up on messages that arrived for the open chat while
            // we were unfocused — _markRead is deliberately skipped in
            // that window so notifications fire, so they accumulate as
            // unread until the user returns.
            const currentConv = this.state.currentConversation;
            if (currentConv) {
                // _applyConversationsPayload replaces state.conversations
                // wholesale, so state.currentConversation can point at a
                // stale object whose `unread` was last touched at open
                // time. The fresh count lives on the new array element —
                // trust that, otherwise unread that landed while unfocused
                // never triggers markRead and the phone notification +
                // sidebar badge survive the refocus.
                const liveConv = (this.state.conversations || [])
                        .find(c => c.uuid === currentConv.uuid);
                const unread = liveConv?.unread ?? currentConv.unread ?? 0;
                if (unread > 0) {
                    this._markRead(currentConv.uuid);
                }
            }
            if (this.connection && !this.connection.connected) {
                // Refocus is the strongest "user is looking right now" signal —
                // treat it like `online`: cancel any pending backed-off timer,
                // reset the ladder, and attempt immediately. The old
                // _scheduleReconnect() deferred to a timer scheduled while the
                // tab was hidden (possibly at the 15s ladder slot), leaving the
                // user staring at the banner. _wakeReconnect carries its own
                // intentional-disconnect / no-session / reentrancy guards.
                this._wakeReconnect();
            } else if (this.connection?.connected) {
                // Connected on paper — but we may have been away (alt-tabbed /
                // screen-locked) while the bridge silently died. A half-open
                // socket fires no onClose, so without a probe the tab sits
                // "connected" and unblurred over a dead link. window.focus does
                // NOT reach connection.js's visibility probe (only
                // visibilitychange does), so fire the tight liveness probe here:
                // a real zombie tears down in ~5s -> _handleDisconnect -> blur +
                // reconnect; a live bridge just pongs and nothing happens.
                // probeIfActive (not probe): during the first sync the keepalive
                // isn't armed yet, so this no-ops — otherwise a focus event mid-sync
                // fires a 5s pong deadline a busy-but-alive weak phone can't meet,
                // tearing down the in-progress sync (the reconnect storm). Once the
                // sync completes and enableKeepAlive() runs, it probes normally.
                try { this.connection.probeIfActive(5000); } catch {}
            }
        };
        const recompute = () => {
            const focused = !document.hidden && document.hasFocus();
            if (focused) {
                refocus();
                // Cheap moment to check for a new web-companion bundle —
                // the user just turned attention back to the tab.
                this._checkForUpdate();
            } else {
                this._tabFocused = false;
                this._sendActivity(false);
            }
        };
        document.addEventListener('visibilitychange', recompute);
        window.addEventListener('focus', refocus);
        window.addEventListener('blur', () => {
            this._tabFocused = false;
            this._sendActivity(false);
        });
        // Best-effort flip-to-inactive when the tab is being torn down. The ws
        // close handler is the real fallback on the phone side.
        window.addEventListener('pagehide', () => { this._sendActivity(false); });
        // Initial value matters for the first message that arrives
        // before any focus event fires.
        this._tabFocused = !document.hidden && document.hasFocus();
    }

    // ===== CONNECTION & PAIRING =====

    _getPhoneIp() {
        // If served from the phone (port 8559), use the same host
        const host = window.location.hostname;
        if (host && /^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$/.test(host)) {
            return host;
        }
        return null;
    }

    // Decide whether this page is hosted on the phone itself (LAN mode) or on
    // a webserver acting as a companion relay (relay mode). Phone serves on
    // 8559–8562 (see XmppConnectionService.COMPANION_PORTS); any other port —
    // including 443/80 from a CDN/webserver — is treated as relay.
    _buildConnectionInfo() {
        const COMPANION_PORTS = new Set(['8559', '8560', '8561', '8562']);
        const wsProto = window.location.protocol === 'https:' ? 'wss' : 'ws';
        if (COMPANION_PORTS.has(window.location.port)) {
            return {
                relayMode: false,
                wsUrl: wsProto + '://' + window.location.hostname + ':' + window.location.port,
            };
        }
        return {
            relayMode: true,
            wsUrl: wsProto + '://' + window.location.host + '/relay',
        };
    }

    async connectToPhone() {
        const conn = this._buildConnectionInfo();
        const relayMode = conn.relayMode;
        // Pre-generate sid so the WS URL can carry it as ?sid= — that lets
        // nginx `hash $arg_sid consistent` route both halves of a pair to
        // the same relay worker without us having to parse the hello first.
        // Use a CSPRNG (128 bits): the sid is the browser-slot credential, and a
        // predictable one (Math.random + a known timestamp) let an attacker
        // guess it and hijack the slot — evict the real browser, harvest the
        // phone's IP on each reconnect, enumerate the relay. crypto.getRandomValues
        // works in non-secure contexts too (unlike crypto.subtle).
        const sidBytes = new Uint8Array(16);
        crypto.getRandomValues(sidBytes);
        const sessionId = 'ses-' + Array.from(sidBytes, b => b.toString(16).padStart(2, '0')).join('');
        const wsUrl = relayMode ? conn.wsUrl + '?sid=' + sessionId : conn.wsUrl;

        // Tag the connection this closure owns. Each setInterval / the
        // QR-mode onClose checks `this.connection === ownedConnection`
        // before doing work: if a concurrent connectToPhone has taken
        // over `this.connection`, we are superseded and must NOT keep
        // firing keepalives, rotating QRs, or re-scheduling on close.
        // (Without this guard, leaked intervals from a prior iteration
        // could overwrite the live QR or spam the new socket.) Declared
        // outside the try so the catch block can also see it — without
        // this hoist a ReferenceError in catch would silently kill the
        // reconnect loop on the very first failed retry.
        let ownedConnection = null;

        try {
            if (this.connection) {
                try { this.connection.disconnect(); } catch {}
            }
            this.connection = new PhoneConnection();
            ownedConnection = this.connection;
            await this.connection.connect(wsUrl);
            // Reset all QR-reconnect bookkeeping on a successful WS open
            // — backoff ladder, expiry anchor, and the rolling close-time
            // window used to detect a rapid-reconnect storm.
            this._qrReconnectStart = null;
            this._qrReconnectAttempt = 0;
            this._qrCloseTimes = [];
            this._setStatus('Connected! Registering session...');

            const keyPair = generateKeyPair();
            const publicKeyBase64 = bytesToBase64(keyPair.publicKey);
            // sessionId was generated above so it could go into the WS URL.

            // Per-QR symmetric secret used to bind the phone's `paired`
            // envelope to this specific QR. Only the legit phone scanning
            // the QR ever sees it; the relay sees the (encrypted-in-LAN-
            // mode, plaintext-in-relay-mode) ciphertext / JSON over the
            // wire. The phone HMACs phoneKey with this secret; the browser
            // verifies the HMAC before deriving the session key, which
            // makes a relay-side phoneKey-substitution MITM detectable.
            const nacl = window.nacl;
            let currentPairSecret = nacl.randomBytes(PAIR_SECRET_BYTES);
            // Closure-shared so connectToPhone's QR-build path, the rotation
            // tick, and the paired handler all see the same value without
            // worrying about argument-passing every callsite.
            const buildQrPayload = () => JSON.stringify({
                sid: sessionId,
                key: bytesToBase64(currentKeyPair.publicKey),
                url: wsUrl,
                pairSecret: bytesToBase64(currentPairSecret),
            });

            if (relayMode) {
                // Identify to the relay so it can route our peer to us.
                this.connection.send({ role: 'browser', sid: sessionId });
            }

            // LAN/direct mode ONLY: the phone runs a NanoHTTPD server with a 5s
            // socket read-timeout, so while the user is scanning the QR the
            // browser must poke it faster than that or the phone drops the
            // half-open pairing socket. Relay mode has no such timeout — the
            // relay holds a waiting browser for PAIRING_TTL_MS (120s), reset on
            // any received frame, and our 15s bare keepalive ping (connection.js)
            // already refreshes it indefinitely — so this 2s poll is pure noise
            // on the wire there (a `keepalive` frame every 2s for the whole
            // scan window) and we skip it entirely.
            let keepaliveInterval = null;
            if (!relayMode) {
                keepaliveInterval = setInterval(() => {
                    // Self-cancel if a newer connectToPhone has taken over —
                    // otherwise this interval would keep pumping `keepalive`
                    // frames into someone else's socket.
                    if (this.connection !== ownedConnection) {
                        clearInterval(keepaliveInterval);
                        return;
                    }
                    if (this.connection.connected) {
                        this.connection.send({ action: 'keepalive' });
                    }
                }, 2000);
            }

            // Single message handler for the entire pairing flow
            let waitingAckResolve, waitingAckReject, waitingAckTimeout;
            let currentKeyPair = keyPair;
            let qrRotateInterval = null;
            let qrEncKey = null;
            // Armed by the paired branch for its await window (_saveSession +
            // cache.open can take hundreds of ms): the phone starts pushing
            // right after 'paired' (binary accountStatus, text settings), but
            // onBinary is still null and this pairing handler can't decrypt —
            // both were silently dropped, leaving e.g. the multi-account badge
            // blind until the next reconnect. Buffered and drained in arrival
            // order once the protocol is installed.
            let earlyFrames = null;
            this.connection.onMessage = async (data) => {
                if (earlyFrames && data && data.encrypted) {
                    earlyFrames.push({ txt: data });
                    return;
                }
                // Explicit no-op branches for relay-side typed envelopes
                // the fresh-pair flow doesn't act on directly. Without
                // these the messages silently disappear into the catch-
                // all below, which makes the post-signout QR-loop bug
                // invisible in devtools. `waiting` means the relay
                // accepted our browser hello and is holding for a phone;
                // `bridged` means a phone just scanned and joined;
                // `end` here would be unexpected (a fresh sid the phone
                // doesn't know about) and is worth logging if we ever
                // see it.
                if (data.action === 'waiting') {
                    return;
                }
                if (data.action === 'bridged') {
                    return;
                }
                if (data.action === 'end') {
                    console.warn('[QR-pair] unexpected end during pairing');
                    return;
                }
                if (data.action === 'waitingAck' && waitingAckResolve) {
                    clearTimeout(waitingAckTimeout);
                    if (data.qrKey) qrEncKey = base64ToBytes(data.qrKey);
                    waitingAckResolve();
                    waitingAckResolve = null;
                } else if (data.action === 'paired' && data.sessionId === sessionId) {
                    // TOFU pin on phoneKey: if we already stored a session for
                    // this sid (e.g. a previous pair attempt that we never
                    // cleared) the relay must not be allowed to swap the
                    // phone identity behind our back. A swapped phoneKey
                    // can't transparently MITM — the derived session keys
                    // wouldn't agree — but failing loudly now is friendlier
                    // than handing back garbled traffic later.
                    try {
                        const existingRaw = localStorage.getItem(SESSION_KEY);
                        if (existingRaw) {
                            const existing = JSON.parse(existingRaw);
                            if (existing && existing.sessionId === sessionId
                                && existing.phoneKey && existing.phoneKey !== data.phoneKey) {
                                this._setStatus(
                                    'Pairing rejected: phone identity changed unexpectedly. '
                                    + 'Clear the saved session and try again.'
                                );
                                return;
                            }
                        }
                    } catch {}
                    const phoneKeyBytes = base64ToBytes(data.phoneKey);
                    // HMAC-binds the phoneKey to the QR's pairSecret. A relay
                    // Required for fresh pairs; a missing mac means the phone
                    // is too old or the relay stripped it.
                    if (!await verifyPairMac(currentPairSecret, phoneKeyBytes, data.mac)) {
                        this._setStatus(
                            'Pairing rejected: security check failed. '
                            + 'The QR may be stale, or something on the network is tampering with traffic. '
                            + 'Reload the page and try again.'
                        );
                        return;
                    }
                    if (qrRotateInterval) clearInterval(qrRotateInterval);
                    clearInterval(keepaliveInterval);
                    const sessionKey = deriveSessionKey(
                        currentKeyPair.privateKey, phoneKeyBytes
                    );
                    // Pair complete — drop the per-QR secret and the
                    // pre-pair keypair so they don't linger in the closure
                    // for the tab's lifetime. sessionKey above already
                    // captured what we needed.
                    currentPairSecret = null;
                    currentKeyPair = null;

                    // Arm the early-frame buffer for the await window below.
                    earlyFrames = [];
                    this.connection.onBinary = (buf) => earlyFrames.push({ bin: buf });

                    // Show syncing state
                    document.getElementById('step-qr').style.display = 'none';
                    document.getElementById('step-syncing').style.display = 'flex';

                    await this._saveSession(wsUrl, sessionId, sessionKey, data.phoneKey);
                    try { await this.cache.open(); } catch {}
                    this._setupProtocol(sessionKey, sessionId);
                    // Drain what raced the awaits, in arrival order, through
                    // the real handlers (mirrors the reconnect inlineBuffer).
                    if (earlyFrames.length) {
                        const drained = earlyFrames.splice(0);
                        for (const f of drained) {
                            try {
                                if (f.bin) this.connection.onBinary(f.bin);
                                else this.connection.onMessage(f.txt);
                            } catch {}
                        }
                    }
                    earlyFrames = null;
                    // Send the OS/browser label NOW (before the potentially-long
                    // conversation sync) so the phone's linked-devices list can
                    // show it alongside the IP straight away — not only after the
                    // sync finishes. It's re-sent post-sync too (a no-op if
                    // unchanged) to re-confirm.
                    try { this.protocol.sendClientInfo(this._clientPlatformLabel()); } catch {}
                    this.state.set('paired', true);
                    this.state.set('sessionId', sessionId);
                    // Ack-ring: does this phone disclose the seqs it withholds from
                    // us (our own sends)? Gates live gap detection.
                    this._seqAdvanceCapable = !!data.seqAdvanceCapable;
                    // Pair-time seq baseline: seeds live gap detection (no
                    // more blind window before the first live frame) and is
                    // snapped into the persisted cursor after the delta below,
                    // so a reload shortly after pairing rides the ring replay
                    // instead of paying a full delta resync. Conservative-
                    // correct: anything recorded after this snapshot has a
                    // higher seq and stays replayable.
                    if (typeof data.currentSeq === 'number') {
                        this._serverCurrentSeq = data.currentSeq;
                        if (this._liveContigSeq == null) {
                            this._liveContigSeq = data.currentSeq;
                        }
                    }

                    // Reset chat panel — fresh start, no stale chat from previous session
                    document.getElementById('chat-view').style.display = 'none';
                    document.getElementById('chat-empty').style.display = 'flex';
                    this.state.set('currentConversation', null);
                    if (this.chatView) this.chatView.setMessages([]);

                    // _doDeltaSync applies the conv list returned in its payload,
                    // so we don't need a separate loadConversations() here.
                    // If delta sync fails fall back to a plain fetchConversations.
                    const ok = await this._doDeltaSync();
                    // If the phone signed out mid-sync (sessionDeleteRequest
                    // arrived during the await), _destroySession has already
                    // nulled protocol + flipped the view back to scan-view
                    // and kicked a fresh connectToPhone. Bailing here stops
                    // this stale paired-handler from stomping main-view back
                    // on top of the new QR.
                    if (!this.protocol) return;
                    if (!ok) {
                        await this.loadConversations();
                        if (!this.protocol) return;
                        // Delta failed AND the sidebar is still empty over a live
                        // socket (slow / Doze-throttled phone): one bounded retry so
                        // we don't strand the user on a blank 'connected' with no
                        // self-heal. Gated on !ok, so a genuinely-empty account
                        // (delta succeeded, just empty) never retries.
                        if ((this.state.conversations || []).length === 0
                                && this.connection?.connected) {
                            const retryOk = await this._doDeltaSync();
                            if (!this.protocol) return;
                            if (!retryOk) await this.loadConversations();
                            if (!this.protocol) return;
                        }
                    }
                    // Persist the pair-time baseline — mirrors the reconnect
                    // delta path's cursor snap. Safe even if the delta above
                    // failed: pre-pair history is fetched per-open anyway, and
                    // everything recorded after the pair has a higher seq.
                    if (typeof this._serverCurrentSeq === 'number'
                            && this._serverCurrentSeq > (this._lastSeq || 0)) {
                        this._lastSeq = this._serverCurrentSeq;
                        this._persistedSeq = this._serverCurrentSeq;
                        try {
                            localStorage.setItem('companion-lastSeq',
                                    String(this._serverCurrentSeq));
                        } catch {}
                    }
                    this.loadStories();
                    // Mirror the reconnect path's 'Connection lost during sync'
                    // guard: if the socket died mid-sync, DON'T false-complete to a
                    // blank 'connected' over a dead link — the reconnect already
                    // scheduled by _handleDisconnect owns recovery; we stay on the
                    // splash until it re-syncs.
                    if (!this.connection?.connected) return;
                    document.getElementById('step-syncing').style.display = 'none';
                    this._showView('main-view');
                    // Arm the pong watchdog + visibility/focus probes for this fresh
                    // session. The reconnect path does this at 'sync-complete', but
                    // the fresh-pair path historically didn't — leaving the very
                    // first session with no silent-zombie detection (permanent on
                    // LAN, where there's no relay reap backstop).
                    this.connection?.enableKeepAlive?.();
                    this._transitionConnState('connected', 'pair-success');
                    // Cache-warm the top chats in the BACKGROUND now that the UI is
                    // usable — DON'T await it. Its full-serialize path (waveform +
                    // image-bounds decode) can otherwise hold the splash 15-30s on a
                    // weak phone; the sidebar is already rendered and openConversation
                    // self-fetches, so backgrounding costs only a fetch on the first
                    // tap of a not-yet-warmed chat.
                    if (this.protocol) this._prefetchTopChats(25);
                    // Warm the roster so the new-chat / invite pickers are
                    // instant from the first tap after pairing.
                    this._prefetchContacts(true);
                    // (No post-sync re-send of sendClientInfo: the platform
                    // label is a static string already delivered pre-sync over
                    // the same established session, so a second send is a pure
                    // duplicate frame + secretbox with nothing new to convey.)
                    this._lastSentActivity = undefined;
                    this._sendActivity(!document.hidden && document.hasFocus());
                    this._startUpdateChecks();
                    this._requestPermissions();
                } else if (data.action === 'peer_rejected') {
                    // Relay rejected the phone-side hello — most often the
                    // phone's accounts don't have a domain on the relay's
                    // allowlist, sometimes a signature/identity issue.
                    // Stop the QR rotation, drop back to the connect step
                    // with a real explanation rather than the user staring
                    // at a rotating QR forever.
                    if (qrRotateInterval) {
                        clearInterval(qrRotateInterval);
                        qrRotateInterval = null;
                    }
                    document.getElementById('step-qr').style.display = 'none';
                    document.getElementById('qr-canvas').classList.remove('visible');
                    try { this.connection?.disconnect(); } catch {}
                    const reason = data.reason || 'hello_rejected';
                    let body;
                    switch (reason) {
                        case 'domain_not_allowed':
                            body = 'The relay rejected your phone because none '
                                    + 'of your accounts are on its allowlist. '
                                    + 'Ask the relay operator to add your '
                                    + 'XMPP domain, or pair with a phone whose '
                                    + 'account is already on the list.';
                            break;
                        case 'identity_changed':
                            body = 'The relay had previously pinned a '
                                    + 'different phone identity for this '
                                    + 'session. Reload this page to start a '
                                    + 'fresh session.';
                            break;
                        case 'invalid_signature':
                        case 'missing_identity':
                            body = 'The phone failed the relay\'s identity '
                                    + 'challenge. Make sure the phone build '
                                    + 'is up to date.';
                            break;
                        default:
                            body = 'The relay rejected your phone. The '
                                    + 'operator\'s logs will have the exact '
                                    + 'reason. ('
                                    + reason + ')';
                    }
                    this._alert(body, 'Pairing rejected by relay');
                    this._setStatus('Pairing rejected — refresh to try again');
                    return;
                }
            };

            if (!relayMode) {
                // LAN: tell phone we're waiting and wait for ack (qrKey + buildTs).
                // Relay mode skips this — the phone isn't yet on the wire and the
                // relay is just a dumb pipe; the QR is shown immediately.
                await new Promise((resolve, reject) => {
                    waitingAckResolve = resolve;
                    waitingAckReject = reject;
                    waitingAckTimeout = setTimeout(() => reject(new Error(
                        'Phone did not acknowledge. Check that the phone is reachable.'
                    )), 10000);
                    this.connection.send({ action: 'waiting', sessionId });
                });
            }

            this._setStatus('Registered! Generating QR code...');

            // Show QR and rotate every 30 seconds
            const encryptQrPayload = (payload) => {
                if (qrEncKey) {
                    const { nonce, box } = encrypt(payload, qrEncKey);
                    return JSON.stringify({ enc: true, n: nonce, d: box });
                }
                return payload;
            };
            await this._showQrCode(encryptQrPayload(buildQrPayload()));
            document.getElementById('step-qr').style.display = 'flex';
            this._setStatus('Scan this QR code with your phone');

            // Reconnect if WebSocket drops while waiting for QR scan
            this.connection.onClose = () => {
                // Always release THIS iteration's intervals — they hold
                // refs to closure-locals (currentKeyPair etc.) and would
                // otherwise pump frames into whatever socket `this.connection`
                // happens to be at the next tick.
                if (qrRotateInterval) clearInterval(qrRotateInterval);
                clearInterval(keepaliveInterval);
                // If a concurrent connectToPhone has taken over (e.g. our
                // own disconnect from the entry guard), do NOT touch the
                // QR canvas or schedule a reconnect — the new call owns
                // the screen and the next attempt. We just needed to
                // free our own timers.
                if (this.connection !== ownedConnection) {
                    return;
                }
                document.getElementById('qr-canvas').classList.remove('visible');
                if (!this._qrReconnectStart) this._qrReconnectStart = Date.now();
                const elapsed = Date.now() - this._qrReconnectStart;
                const expiryMs = this._sessionExpiryMs || DEFAULT_SESSION_EXPIRY_MS;
                if (!this._isKeepForever() && elapsed >= expiryMs) {
                    this._setStatus('Server unreachable');
                    return;
                }
                // Jittered exponential backoff capped tighter than the
                // post-pair reconnect: the user is staring at the scan
                // screen waiting for the QR to come back, so a 15 s tick
                // looks indistinguishable from "stuck". Cap at index 2
                // (5 s) so once the relay is reachable again, the QR
                // redraws within a few seconds at worst.
                this._qrReconnectAttempt = (this._qrReconnectAttempt || 0) + 1;
                const base = RECONNECT_DELAYS[Math.min(
                        this._qrReconnectAttempt - 1, 2)];
                const jitter = 1 + (Math.random() * 2 - 1) * RECONNECT_JITTER;
                const delay = Math.max(500, Math.round(base * jitter));
                // Rolling-window storm detector: ≥3 closes in 30 s means
                // we're flapping. Surface a stickier label so the user
                // gets feedback beyond a refreshing QR. The backoff above
                // is already stretching the redraw cadence; this just
                // names the situation.
                this._qrCloseTimes = (this._qrCloseTimes || []).filter(
                        t => Date.now() - t < 30000);
                this._qrCloseTimes.push(Date.now());
                if (this._qrCloseTimes.length >= 3) {
                    this._setStatus('Connection unstable — retrying…');
                } else {
                    this._setStatus('Reconnecting...');
                }
                if (this._qrReconnectTimer) clearTimeout(this._qrReconnectTimer);
                this._qrReconnectTimer = setTimeout(() => {
                    this._qrReconnectTimer = null;
                    this.connectToPhone();
                }, delay);
            };

            // Security rotation: regenerate the keypair + pair secret and
            // redraw the canvas every minute so an old QR captured by
            // someone shoulder-surfing or in a screenshot becomes useless
            // within ~60s. Purely visual — the WebSocket stays open, the
            // sessionId is unchanged, the relay session entry survives.
            // (The relay used to also force-rotate via PAIRING_TTL_MS but
            // that closed the WS and produced a visible "Reconnecting…"
            // flash; the relay-side timer now only fires after silence
            // from the connected side, so it doesn't trip on active
            // browsers.)
            qrRotateInterval = setInterval(async () => {
                // Self-cancel if superseded: otherwise a stale rotation
                // tick from a previous iteration could overwrite the
                // newer iteration's QR with a key the active relay
                // session has never seen, breaking pairing silently.
                if (this.connection !== ownedConnection) {
                    clearInterval(qrRotateInterval);
                    return;
                }
                currentKeyPair = generateKeyPair();
                currentPairSecret = nacl.randomBytes(PAIR_SECRET_BYTES);
                await this._showQrCode(encryptQrPayload(buildQrPayload()));
            }, 60000);

        } catch (err) {
            // If a concurrent connectToPhone has taken over (likely by
            // closing our own socket out from under us), don't touch the
            // QR canvas or schedule a fresh attempt — the new call owns
            // both. Bail silently; the in-flight call will succeed or
            // reschedule itself.
            if (this.connection !== ownedConnection) {
                return;
            }
            document.getElementById('qr-canvas').classList.remove('visible');
            if (!this._qrReconnectStart) this._qrReconnectStart = Date.now();
            const elapsed = Date.now() - this._qrReconnectStart;
            const expiryMs = this._sessionExpiryMs || DEFAULT_SESSION_EXPIRY_MS;
            if (!this._isKeepForever() && elapsed >= expiryMs) {
                this._setStatus('Server unreachable');
                this._qrReconnectStart = null;
                return;
            }
            // Same tighter-capped backoff as onClose above. Tracked
            // timer so a second open-failure can't stack a parallel
            // attempt.
            this._qrReconnectAttempt = (this._qrReconnectAttempt || 0) + 1;
            const base = RECONNECT_DELAYS[Math.min(
                    this._qrReconnectAttempt - 1, 2)];
            const jitter = 1 + (Math.random() * 2 - 1) * RECONNECT_JITTER;
            const delay = Math.max(500, Math.round(base * jitter));
            this._setStatus('Reconnecting...');
            if (this._qrReconnectTimer) clearTimeout(this._qrReconnectTimer);
            this._qrReconnectTimer = setTimeout(() => {
                this._qrReconnectTimer = null;
                this.connectToPhone();
            }, delay);
        }
    }

    _setupProtocol(sessionKey, sessionId) {
        this._intentionalDisconnect = false;
        // _reconnectAttempt is intentionally NOT reset here. A handshake that
        // completes but then drops during the post-handshake sync must keep
        // the backoff ladder intact — resetting at handshake-ack collapsed it
        // to a 1s retry every time. It resets only on a genuine 'connected'.
        this.protocol = new CompanionProtocol(this.connection, sessionKey);
        if (sessionId) this.protocol.sessionId = sessionId;
        this.protocol.onMessage = data => this._handleRealtimeMessage(data);
        // Phone-initiated end: don't echo `end` back to the phone (it already
        // removed the session) — just tear down locally.
        this.protocol.onSessionEnd = () => this._handleSessionEnd(false);
        // Flag for the confirmed-delete handler — sessionDeleteConfirm
        // needs to be wrapped in bufferedDeleteConfirm for relay sessions
        // so the relay queues it if the phone is currently offline. For
        // LAN sessions it goes through the existing direct path.
        try { this.protocol._relayMode = !!this._buildConnectionInfo().relayMode; } catch {}
        this.connection.onClose = () => this._handleDisconnect();
        this.connection.onEvicted = (reason) => this._handleEviction(reason);
        this.connection.onPhoneActivity = () => this._onPhoneActivity();
    }

    /**
     * Fired on an inbound frame that ONLY the phone can produce — media, a
     * relayed phone ping, or an encrypted payload — all of which prove the phone
     * is bridged + alive. (Pong is deliberately excluded: the relay answers our
     * keepalive ping with a local pong while the phone is absent, so a pong does
     * NOT prove the phone is back — see connection.js.) If we're still showing
     * "Waiting for your phone", it means the phone re-bridged but the relay's
     * peer_back/bridged push never reached us (dropped by the proxy, or never
     * sent for a silently-recovered peer). The WS is healthy and genuine phone
     * traffic is flowing, yet the banner would otherwise stay stuck until a
     * manual refresh. Clear it and catch up the outage gap, exactly like the
     * late-bridge handler in _handleRealtimeMessage. On a real re-bridge the
     * phone re-emits presence/status (encrypted frames), so the banner still
     * clears promptly without relying on pong.
     */
    _onPhoneActivity() {
        // Only the steady-state stuck case: traffic mid-handshake is handled by
        // the reconnect flow's own bridged/waiting logic, don't pre-empt it.
        if (this._failureMode !== 'phone-not-bridged' || this._connState !== 'connected') return;
        this._failureMode = null;
        this._showReconnectBanner(false);
        this._setInputDisabled(false);
        this._renderReconnectBannerText();
        this._recoverFromLateBridge();
    }

    // ===== AUTO-RECONNECT =====

    /**
     * Single point of mutation for _connState. All transitions go
     * through here so they're visible in one place when something gets
     * stuck.
     *
     * Valid transitions:
     *   idle         → connecting
     *   connecting   → syncing | reconnecting | idle
     *   syncing      → connected | reconnecting | idle
     *   connected    → reconnecting | idle
     *   reconnecting → connecting | idle
     */
    _transitionConnState(newState, reason) {
        if (this._connState === newState) return;
        this._connState = newState;
        // Signaling is back while a grace-preserved P2P call is still up —
        // keep the call, cancel the pending teardown.
        if (newState === 'connected' && this._callSignalingGraceTimer) {
            clearTimeout(this._callSignalingGraceTimer);
            this._callSignalingGraceTimer = null;
        }
        // Deliver sends that failed-fast while the socket was down (their
        // clock bubbles are still painted, in order).
        if (newState === 'connected') {
            this._flushOutbox().catch(() => {});
        }
        // Ack-ring: re-baseline the live cursor each (re)connect cycle. Clearing
        // it on any non-connected state means the first frame after the next
        // 'connected' adopts a fresh baseline — the reconnect resync already
        // covered everything up to that point, so there's no live gap to carry.
        if (newState !== 'connected') {
            this._liveContigSeq = null;
            if (this._ownSeqs) this._ownSeqs.clear();
        }
        // Safety net for the "opened a chat over a dead socket → empty thread"
        // case. openConversation's fetchMessages throws 'Disconnected' when the
        // socket dropped (e.g. a flap right after pairing), its cache fallback is
        // empty on a fresh link, and nothing re-runs it — so the chat stays blank.
        // The reconnect sync path reconciles the open thread (the openConversation
        // call near 'sync-complete'), but the fresh-pair path doesn't, and a
        // post-sync open can still race a flap. Whenever we reach a genuinely
        // connected state with a flagged open conv, re-open it: openConversation
        // is stale-while-revalidate + dedup-merge by uuid + timestamp sort, so it
        // backfills the missing tail in correct order and is a no-op if the
        // reconnect path already healed it.
        if (newState === 'connected' && this._openConvNeedsReconcile
                && this.connection?.connected) {
            const pendingUuid = this._openConvNeedsReconcile;
            this._openConvNeedsReconcile = null;
            const conv = this.state.currentConversation;
            if (conv && conv.uuid === pendingUuid) {
                this.openConversation(conv, true);
            }
        }
    }

    _handleDisconnect() {
        if (this._intentionalDisconnect) return;
        // Already-reconnecting state means we've shown the banner and
        // queued the next attempt; a redundant onClose echo (or a drop
        // observed mid-handshake) shouldn't restart the visual cycle.
        if (this._connState === 'reconnecting') return;
        clearTimeout(this._syncWatchdog); // leaving any pre-connected state
        this._transitionConnState('reconnecting', 'ws-closed');
        // Reject anything still awaiting a reply over the dead socket
        // (sends, syncs, media chunks) so callers fail fast instead of
        // waiting on a per-request timeout the response will never reach.
        this.protocol?.cancelPendingRequests('Disconnected');
        if (!this._reconnectStartedAt) {
            this._reconnectStartedAt = Date.now();
            // Persist so a page refresh during the disconnect window
            // continues the countdown from the original drop time rather
            // than reset to a fresh "Reconnecting..." clock.
            try {
                localStorage.setItem('companion-reconnect-started-at',
                        String(this._reconnectStartedAt));
            } catch {}
        }
        // Hide QR if visible (disconnect during pairing or reconnect)
        document.getElementById('step-qr').style.display = 'none';
        this._showReconnectBannerGraced();
        this._setInputDisabled(true);
        // Active call handling on a dead companion socket. The WebRTC media
        // runs PEER-TO-PEER — a relay/WS blip doesn't touch it — so a call
        // whose transport is still 'connected' survives on a bounded grace:
        // signaling (hangup frames, renegotiation) is unavailable until the
        // socket returns, and if it doesn't within the grace the call ends
        // as before (the remote's own ICE-consent timeout is in the same
        // ballpark). A call NOT yet connected (ringing/negotiating) still
        // dies immediately — it can't complete without signaling.
        if (this._callManager) {
            if (this._callManager.pc?.connectionState === 'connected') {
                if (!this._callSignalingGraceTimer) {
                    this._callSignalingGraceTimer = setTimeout(() => {
                        this._callSignalingGraceTimer = null;
                        if (this._callManager && this._connState !== 'connected') {
                            this._callManager.hangup();
                            this._callManager = null;
                            if (this._callTimer) { clearInterval(this._callTimer); this._callTimer = null; }
                            this._handleCallTerminated({ reason: 'connectivity-lost-error' });
                        }
                    }, 25000);
                }
            } else {
                this._callManager.hangup();
                this._callManager = null;
                if (this._callTimer) { clearInterval(this._callTimer); this._callTimer = null; }
                this._handleCallTerminated({ reason: 'connectivity-lost-error' });
            }
        }
        if (this._incomingCall) {
            clearTimeout(this._ringingTimeout);
            try { this._soundIn?.pause(); this._soundIn.currentTime = 0; if (this._ringtone) { this._ringtone.pause(); this._ringtone.loop = false; this._ringtone.currentTime = 0; this._ringtone.volume = 0.7; } } catch {}
            document.getElementById('call-incoming').style.display = 'none';
            this._incomingCall = null;
        }
        this._scheduleReconnect();
    }

    _handleSessionEnd(notifyPhone = true) {
        this._intentionalDisconnect = true;
        // Release the per-sid Web Lock so a re-pair attempt in this same
        // tab (rare) or a fresh tab opened immediately after doesn't see
        // a phantom leader for a sid that no longer exists.
        if (this._releaseLock) {
            try { this._releaseLock(); } catch {}
            this._releaseLock = null;
        }
        this._isLeader = false;
        this._transitionConnState('idle', 'session-end');
        if (notifyPhone) {
            // Browser-initiated sign-out (e.g. the triple-tap gesture): tell the
            // phone so its linked-device entry is removed promptly instead of
            // lingering as "Active" until the relay's close/heartbeat fires. The
            // relay forwards bufferedEnd to a connected phone immediately (and
            // queues it otherwise). Defer the local teardown so the envelope
            // flushes out of the WS send buffer before _destroySession closes it.
            try { this.protocol?.endSession(); } catch {}
            setTimeout(() => this._destroySession('Session successfully ended.'), 200);
        } else {
            // Phone-initiated end — the phone already removed the session; just
            // tear down locally (echoing `end` back would be a no-op).
            this._destroySession('Session successfully ended.');
        }
    }

    /**
     * Fired when the relay's {action:'evicted'} envelope arrives — another
     * tab in the same browser (sharing the same `sid` in localStorage) just
     * took our session slot. Without this handler the WS close that follows
     * would route through {@link _handleDisconnect} and schedule a reconnect,
     * which would re-evict the other tab, which would reconnect, … forever.
     * Instead we mark the disconnect as intentional, classify the failure
     * as 'other-tab' so the banner copy is "Open in another tab — tap to
     * use here", and idle until the user explicitly takes over.
     */
    _handleEviction(reason) {
        this._intentionalDisconnect = true;
        this._failureMode = 'other-tab';
        if (this._reconnectTimer) {
            clearTimeout(this._reconnectTimer);
            this._reconnectTimer = null;
        }
        this.protocol?.cancelPendingRequests('Evicted');
        // Drop the lock locally if we still hold it — the relay-side
        // eviction path can fire while we technically still own the
        // Web Lock (e.g. an older bundle that lost the race before the
        // lock check existed). Releasing here lets the new leader's
        // claim succeed without a steal round-trip.
        if (this._releaseLock) {
            try { this._releaseLock(); } catch {}
            this._releaseLock = null;
        }
        this._isLeader = false;
        // Drop the WS so we're not holding a relay slot in zombie mode.
        if (this.connection) {
            try { this.connection.disconnect(); } catch {}
        }
        this._transitionConnState('reconnecting', 'evicted');
        document.getElementById('step-qr').style.display = 'none';
        this._showReconnectBanner(true);
        this._setInputDisabled(true);
    }

    /**
     * Called from the banner click path when {@link _failureMode} is
     * 'other-tab' — the user wants to take the session back from the
     * tab that currently holds it. Drop the intentional-disconnect flag
     * and run the normal reconnect path; the relay will evict the other
     * tab (sending IT an `evicted` envelope), so this is symmetric:
     * whichever tab the user last clicked is the active one.
     *
     * When the Web Locks API is available we also `steal` the leadership
     * lock from the other tab — the steal rejects its lock promise with
     * AbortError, which we route through {@link _handleEviction} on the
     * losing side so its WS drops without waiting for the relay's
     * eviction envelope.
     */
    async _takeOverFromOtherTab() {
        this._failureMode = null;
        this._intentionalDisconnect = false;
        this._reconnectAttempt = 0;
        if (this._reconnectTimer) {
            clearTimeout(this._reconnectTimer);
            this._reconnectTimer = null;
        }
        await this._stealLeadership();
        this._renderReconnectBannerText();
        this._tryReconnect();
    }

    _currentSid() {
        try {
            const raw = localStorage.getItem(SESSION_KEY);
            if (!raw) return null;
            return JSON.parse(raw).sessionId || null;
        } catch { return null; }
    }

    /**
     * Try to claim the per-sid Web Lock that gates "exactly one tab opens
     * a WS to the relay for this session". Returns `true` if this tab now
     * holds the lock (or Web Locks aren't supported — we optimistically
     * proceed and rely on the relay's eviction envelope to break any
     * loop). Returns `false` if another tab already holds it; the caller
     * should show the 'other-tab' banner instead of connecting.
     *
     * The lock is held by returning a never-settling promise from the
     * callback; we keep its resolver in `_releaseLock` so sign-out can
     * release it cleanly. If another tab `steal`s the lock from us, the
     * outer .request() promise rejects with AbortError — we route that
     * through {@link _handleEviction} so this tab transitions to the
     * 'other-tab' state without waiting for the relay's eviction envelope.
     */
    async _claimLeadership() {
        if (typeof navigator === 'undefined' || !navigator.locks) return true;
        if (this._isLeader) return true;
        const sid = this._currentSid();
        if (!sid) return true; // pre-pair flow doesn't need leadership
        const lockName = 'companion-leader:' + sid;
        return new Promise((resolve) => {
            navigator.locks.request(
                lockName,
                { mode: 'exclusive', ifAvailable: true },
                (lock) => {
                    if (lock === null) {
                        // Another tab in this profile already holds the
                        // lock for this sid. Don't open a WS.
                        resolve(false);
                        return;
                    }
                    this._isLeader = true;
                    resolve(true);
                    // Hold the lock by returning a promise we control —
                    // it only settles when _releaseLock() is called or
                    // another tab steals the lock (handled below).
                    return new Promise((release) => {
                        this._releaseLock = release;
                    });
                },
            ).catch((err) => {
                this._isLeader = false;
                this._releaseLock = null;
                if (err && err.name === 'AbortError') {
                    // Another tab called _stealLeadership() — same UX as
                    // a relay-sent eviction envelope.
                    this._handleEviction('lock_stolen');
                }
                // ALWAYS settle. Without this, a rejected locks.request (AbortError
                // from a concurrent steal, or any browser quirk) leaves the promise
                // pending forever — `await this._claimLeadership()` in _tryReconnect
                // then hangs mid-await with no scheduled retry, stranding the UI on
                // "Reconnecting…". Resolve false → caller treats it as "not leader".
                resolve(false);
            });
        });
    }

    /** Forcibly take the leadership lock — used by the "take over here"
     *  click path. Rejects the previous holder's lock promise with
     *  AbortError, which their `_claimLeadership.catch` translates into
     *  an eviction in their tab. Returns a promise that resolves once
     *  the lock is held locally, so callers can {@code await} it before
     *  proceeding to connect. */
    _stealLeadership() {
        if (typeof navigator === 'undefined' || !navigator.locks) return Promise.resolve();
        const sid = this._currentSid();
        if (!sid) return Promise.resolve();
        const lockName = 'companion-leader:' + sid;
        // Drop our own hold first if we somehow still have it — otherwise
        // the steal would AbortError against ourselves.
        if (this._releaseLock) {
            try { this._releaseLock(); } catch {}
            this._releaseLock = null;
        }
        this._isLeader = false;
        return new Promise((settle) => {
            navigator.locks.request(
                lockName,
                { mode: 'exclusive', steal: true },
                () => {
                    this._isLeader = true;
                    settle();
                    return new Promise((release) => {
                        this._releaseLock = release;
                    });
                },
            ).catch((err) => {
                this._isLeader = false;
                this._releaseLock = null;
                if (err && err.name === 'AbortError') {
                    this._handleEviction('lock_stolen');
                }
                settle();
            });
        });
    }


    _scheduleReconnect() {
        if (this._reconnectTimer) return;
        // Already mid-attempt (handshake or sync in flight) — don't queue
        // a parallel attempt that would race the in-flight one and leak
        // a WebSocket. The active attempt will reschedule itself on
        // failure via its catch block.
        if (this._connState === 'connecting' || this._connState === 'syncing') return;
        // Browser radio is down → no point burning attempts. The `online`
        // listener calls _wakeReconnect when connectivity returns. Banner
        // text stays as-is per the locked single-copy rule.
        if (typeof navigator !== 'undefined' && navigator.onLine === false) {
            // Normally the `online` event wakes us. But onLine can be stuck
            // false-negative and never fire it, so back the gate with a slow
            // safety retry that ignores onLine (the only forever-stuck path).
            this._armOfflineSafetyRetry();
            return;
        }
        const base = RECONNECT_DELAYS[Math.min(this._reconnectAttempt, RECONNECT_DELAYS.length - 1)];
        // Apply jitter so a relay restart doesn't trigger every paired
        // browser to reconnect at the exact same tick. Mirrors the phone-
        // side CompanionRelayClient's jittered backoff.
        const jitter = 1 + (Math.random() * 2 - 1) * RECONNECT_JITTER;
        const delay = Math.max(250, Math.round(base * jitter));
        this._reconnectTimer = setTimeout(() => {
            this._reconnectTimer = null;
            this._reconnectAttempt++;
            this._tryReconnect();
        }, delay);
    }

    _handleOffline() {
        if (this._intentionalDisconnect) return;
        if (!localStorage.getItem(SESSION_KEY)) return;
        // Cancel any pending reconnect — the radio is down. We'll be
        // woken up by the `online` event (or, if that never fires, by the
        // safety retry armed below).
        if (this._reconnectTimer) {
            clearTimeout(this._reconnectTimer);
            this._reconnectTimer = null;
        }
        this._armOfflineSafetyRetry();
        // Refresh banner so "You're offline" replaces the default copy
        // immediately, not on the next state transition.
        this._renderReconnectBannerText();
    }

    /**
     * Slow fallback retry armed whenever we skip a reconnect because
     * navigator.onLine reads false. Guards against onLine being stuck
     * false-negative (and `online` never firing) — the one way the UI could
     * stay in "reconnecting" forever. Idempotent; self-rearms via the failed
     * attempt's _scheduleReconnect. Cleared on a real connect / online / wake.
     */
    _armOfflineSafetyRetry() {
        if (this._offlineSafetyTimer) return;
        this._offlineSafetyTimer = setTimeout(() => {
            this._offlineSafetyTimer = null;
            if (this._intentionalDisconnect) return;
            if (!localStorage.getItem(SESSION_KEY)) return;
            if (this.connection?.connected) return;
            if (this._connState === 'connecting' || this._connState === 'syncing') return;
            // Force an attempt despite onLine===false. A genuinely-offline open
            // fails fast and onClose → _handleDisconnect → _scheduleReconnect,
            // which re-arms this timer; a recovered link connects normally.
            this._tryReconnect();
        }, OFFLINE_SAFETY_RETRY_MS);
    }

    _clearOfflineSafetyRetry() {
        if (this._offlineSafetyTimer) {
            clearTimeout(this._offlineSafetyTimer);
            this._offlineSafetyTimer = null;
        }
    }

    /**
     * Fired by `window.online`. If we're sitting in a reconnect backoff
     * waiting for a timer to fire, cancel it and try right now. No-op when
     * the WS is already up or no session is paired.
     */
    _wakeReconnect() {
        if (this._intentionalDisconnect) return;
        if (!localStorage.getItem(SESSION_KEY)) return;
        // `online` fired — the normal recovery path takes over, so the
        // onLine-stuck safety net is no longer needed.
        this._clearOfflineSafetyRetry();
        if (this.connection?.connected) {
            // `online` just fired, but our WS still claims connected.
            // It's usually a zombie at this point — TCP socket alive
            // locally, path broken by the network change. Don't kick a
            // parallel reconnect (that would leak a second WS), just
            // fire a tight probe so a stale socket surfaces in seconds.
            // If it fails, onClose routes through _handleDisconnect and
            // the normal reconnect cycle takes it from there.
            try { this.connection.probe(5000); } catch {}
            return;
        }
        // Already mid-attempt → let it finish, don't kick a parallel one.
        if (this._connState === 'connecting' || this._connState === 'syncing') return;
        if (this._reconnectTimer) {
            clearTimeout(this._reconnectTimer);
            this._reconnectTimer = null;
        }
        // Reset the backoff counter — staleness here would force the very
        // next attempt to use a long delay even though the network just
        // recovered. The attempt itself increments it again on failure.
        this._reconnectAttempt = 0;
        // Swap "You're offline" → "Reconnecting…" the moment the radio
        // comes back, before the WS handshake actually completes.
        this._renderReconnectBannerText();
        this._tryReconnect();
    }

    async _tryReconnect() {
        const raw = localStorage.getItem(SESSION_KEY);
        if (!raw) {
            this._transitionConnState('idle', 'no-session');
            this._showView('scan-view');
            return;
        }
        // Hard reentrancy guard. If we're already in connecting/syncing
        // (e.g. a stray window.focus or wake event tried to kick a fresh
        // attempt mid-handshake), bail out — the in-flight call will
        // either succeed or reschedule itself on failure.
        if (this._connState === 'connecting' || this._connState === 'syncing') return;
        // A stale reconnect timer can fire after the link already recovered
        // via another path. If we're genuinely connected — state says so AND
        // the socket is actually live — a reconnect here would tear down a
        // healthy link and seed a reconnect storm. Bail.
        if (this._connState === 'connected' && this.connection?.connected) return;
        // Tab-leadership gate: if another tab in this browser profile is
        // already the active session for this sid, don't open a second WS
        // — the relay would just evict one of us and we'd ping-pong. Show
        // the "Open in another tab" banner instead; the user can either
        // close the other tab (lock auto-releases) or click here to take
        // over (which steals the lock from the other tab).
        const isLeader = await this._claimLeadership();
        if (!isLeader) {
            this._failureMode = 'other-tab';
            this._intentionalDisconnect = true;
            this._transitionConnState('reconnecting', 'other-tab-active');
            document.getElementById('step-qr').style.display = 'none';
            this._showReconnectBanner(true);
            this._setInputDisabled(true);
            return;
        }
        this._transitionConnState('connecting', 'try-reconnect');

        try {
            const saved = JSON.parse(raw);
            const sessionKey = base64ToBytes(saved.keyBase64);

            // Clean up old connection so its handlers don't fire during reconnect
            if (this.connection) {
                this.connection.onClose = null;
                this.connection.onMessage = null;
                try { this.connection.disconnect(); } catch {}
                this.connection = null;
            }
            this.connection = new PhoneConnection();
            const conn = this._buildConnectionInfo();
            const relayMode = conn.relayMode;
            // Carry the saved sid in the URL so a sticky-by-sid LB lands us
            // on the same relay worker the phone-side client is on.
            const wsUrl = relayMode
                ? conn.wsUrl + '?sid=' + encodeURIComponent(saved.sessionId)
                : conn.wsUrl;
            // Wrap the WS-open separately from the handshake so we can
            // tell them apart in failure mode: a connect-failure means
            // the transport host is unreachable (relay or phone host),
            // whereas a handshake-failure after open means the host is
            // there but the protocol stalled.
            try {
                await this.connection.connect(wsUrl);
            } catch (openErr) {
                this._failureMode = relayMode ? 'relay-unreachable' : 'lan-unreachable';
                throw openErr;
            }
            if (relayMode) {
                // Re-identify to the relay so it can rebridge us with the
                // phone-side relay client (which is also reconnecting with sid).
                this.connection.send({ role: 'browser', sid: saved.sessionId });
            }

            // Re-authenticate
            // Inline-replay buffer: the phone starts firing encrypted catchUp
            // pushes immediately after the `reconnected` ack, but the protocol
            // handler that knows how to decrypt them isn't installed until
            // _setupProtocol runs a few ticks later. Stash anything encrypted
            // we see during the handshake window and re-dispatch it after the
            // protocol takes over — otherwise the events fall on the floor.
            const inlineBuffer = [];
            await new Promise((resolve, reject) => {
                let settled = false;
                let reconnectSent = false;
                // Relay reconnects take longer than LAN because the phone-side
                // CompanionRelayClient may still be in its own backoff window
                // when the browser comes back. 30s is the relay's grace window
                // for one-side drops plus a buffer for the phone-side backoff;
                // anything longer is dead air to the user.
                const timeoutMs = relayMode ? 30000 : 10000;
                const timeout = setTimeout(() => {
                    if (!settled) {
                        settled = true;
                        reject(new Error('Reconnect timeout'));
                    }
                }, timeoutMs);
                const sendReconnect = () => {
                    if (reconnectSent) return;
                    reconnectSent = true;
                    // Single-shot resume: pack our seq cursor into the
                    // reconnect envelope. New phones replay missed events
                    // inline and respond with `inlineReplay: true`; old
                    // phones ignore the field and we fall through to the
                    // separate _catchUpFromSeq roundtrip below.
                    this.connection.send({
                        action: 'reconnect',
                        sessionId: saved.sessionId,
                        lastSeq: this._lastSeq || 0,
                        // Advertise inflate support here (earliest web->phone frame)
                        // so THIS reconnect's own fat catch-up/delta is compressible;
                        // clientInfo would arrive too late.
                        zCapable: inflateSupported(),
                    });
                };
                this.connection.onMessage = data => {
                    if (data && data.encrypted) {
                        // Pre-bridge sign-out: the relay drains queued
                        // sessionDeleteRequest envelopes independent of
                        // bridge state (see relay/server.js drain block).
                        // If the phone was force-deleted it will never
                        // rejoin to bridge, so the delete would otherwise
                        // sit in inlineBuffer until a `reconnected` that
                        // never comes. Honor it now: send the confirm,
                        // then reject with a sentinel so the catch block
                        // tears the session down.
                        try {
                            const plain = decrypt(
                                data.encrypted.nonce,
                                data.encrypted.box,
                                sessionKey,
                            );
                            if (plain && plain.action === 'sessionDeleteRequest') {
                                const inner = {
                                    action: 'sessionDeleteConfirm',
                                    sessionId: plain.sessionId,
                                };
                                const enc = encrypt(JSON.stringify(inner), sessionKey);
                                const innerEnvelope = JSON.stringify({
                                    action: 'sessionDeleteConfirm',
                                    encrypted: enc,
                                });
                                if (relayMode) {
                                    this.connection.send({
                                        action: 'bufferedDeleteConfirm',
                                        sid: plain.sessionId,
                                        payload: innerEnvelope,
                                    });
                                } else {
                                    this.connection.send(JSON.parse(innerEnvelope));
                                }
                                // Defer the reject so the WS send buffer
                                // flushes before the catch block disconnects.
                                setTimeout(() => {
                                    if (!settled) {
                                        settled = true;
                                        clearTimeout(timeout);
                                        reject(new Error('__sessionDeleted__'));
                                    }
                                }, 200);
                                return;
                            }
                        } catch {
                            // Not a delete request (or wrong key) — fall
                            // through to the normal inline-replay buffer.
                        }
                        inlineBuffer.push(data);
                        return;
                    }
                    if (settled) return;
                    // Relay-mode handshake: the relay sends "waiting" when only
                    // we're connected, then "bridged" once the phone-side
                    // client rejoins. We must defer the reconnect envelope
                    // until then — otherwise the relay has no peer to forward
                    // it to and drops it on the floor.
                    if (relayMode && !reconnectSent && data.action === 'waiting') {
                        // Phone hasn't rejoined yet; surface a more honest label
                        // so the user knows the bridge is up and the missing
                        // side is the phone, not their own network.
                        this._failureMode = 'phone-not-bridged';
                        this._renderReconnectBannerText();
                        return;
                    }
                    if (relayMode && !reconnectSent && data.action === 'bridged') {
                        // Phone showed up — drop the "phone not bridged"
                        // failure tag, we're moving on to the protocol
                        // handshake. Banner re-renders to generic copy.
                        if (this._failureMode === 'phone-not-bridged') {
                            this._failureMode = null;
                            this._renderReconnectBannerText();
                        }
                        sendReconnect();
                        return;
                    }
                    if (data.action === 'reconnected') {
                        settled = true;
                        clearTimeout(timeout);
                        // Auto-reload on APK version bump was removed — kicking
                        // the user out of their chat for a "stale bundle"
                        // warning is more disruptive than the staleness it
                        // protects against. They can refresh manually if
                        // something genuinely breaks after an upgrade.
                        if (typeof data.currentSeq === 'number') this._serverCurrentSeq = data.currentSeq;
                        if (data.sessionExpiryMs) this._sessionExpiryMs = data.sessionExpiryMs;
                        // Phone echoes the current DB value on every
                        // reconnect — write both true AND false so the
                        // browser doesn't get stuck on a stale "true"
                        // after the user toggled keep-forever off.
                        this._updateSavedSession({ keepForever: !!data.keepForever });
                        // Phone signals it's already replaying missed events
                        // as encrypted pushes — skip our explicit catchUp
                        // roundtrip below. Falls back to the old path on
                        // older phones that don't set the flag.
                        this._inlineReplayActive = !!data.inlineReplay;
                        // New phones send an inlineReplayDone sentinel after a
                        // clean replay so we can confirm we received the WHOLE
                        // stream before trusting it (a silent mid-replay send
                        // loss otherwise leaves us believing we're synced).
                        // Reset the waiter for this fresh reconnect; only arm
                        // the wait when the phone advertised the capability —
                        // old phones omit it and keep the original behavior.
                        this._inlineReplaySentinel = !!data.inlineReplayWithSentinel;
                        // Ack-ring: does this phone disclose the seqs it withholds
                        // from us (our own sends)? Gates live gap detection.
                        this._seqAdvanceCapable = !!data.seqAdvanceCapable;
                        this._inlineReplayDoneSeq = null;
                        this._inlineReplayDoneResolve = null;
                        // Base for the contiguous-seq completeness check: the
                        // replay streams events base+1..upToSeq in order, so a
                        // gap-free arrival advances this 1:1 to upToSeq. An
                        // interior drop stalls it at the gap (see the verdict).
                        this._inlineReplayContigSeq = this._lastSeq || 0;
                        resolve();
                    } else if (data.error) {
                        settled = true;
                        clearTimeout(timeout);
                        reject(new Error(data.error === 'Invalid session' ? '__sessionExpired__' : data.error));
                    }
                    // Ignore other messages (keepalive, push) — don't clear timeout for non-terminal responses
                };
                if (!relayMode) {
                    // LAN: phone is the WS server we just connected to, so it
                    // can handle `reconnect` right away.
                    sendReconnect();
                }
            });

            this._transitionConnState('syncing', 'handshake-ack');
            // Sync-phase watchdog. The banner/blur is cleared just below (the
            // handshake succeeded), then a chain of awaited sync helpers runs.
            // If any of them HANGS without rejecting (a never-settling promise),
            // control never reaches the 'connected' transition NOR the catch —
            // the state machine sticks in 'syncing' forever: unblurred, frozen,
            // and with every reconnect entry point gated off (they all bail on
            // connecting||syncing). The per-request 30s timeouts normally reject
            // and route to the catch, so this only bites a true hang. On fire,
            // force a teardown so onClose -> _handleDisconnect runs the normal
            // blur + reconnect recovery (and drive it directly too, in case the
            // socket is a zombie whose onClose never fires).
            clearTimeout(this._syncWatchdog);
            this._syncWatchdog = setTimeout(() => {
                if (this._connState !== 'syncing') return;
                console.warn('Sync watchdog: post-handshake sync stalled, forcing reconnect');
                try { this.connection?.disconnect(); } catch {}
                this._handleDisconnect();
            }, 75000);
            this._setupProtocol(sessionKey, saved.sessionId);
            // Drain any encrypted frames that arrived during the handshake
            // window (typically inline catchUp pushes from the phone). The
            // protocol's onMessage is now installed and will decrypt and
            // dispatch them through the normal path.
            if (inlineBuffer.length && this.connection?.onMessage) {
                const drained = inlineBuffer.splice(0);
                for (const frame of drained) {
                    try { this.connection.onMessage(frame); } catch {}
                }
            }
            this.state.set('paired', true);
            this.state.set('sessionId', saved.sessionId);
            // Backoff/countdown reset moved to the 'connected' transition
            // below — clearing them here (at handshake-ack, before the sync
            // completes) collapsed the backoff ladder and dropped the
            // unlink-countdown anchor for attempts that died mid-sync.
            this._showReconnectBanner(false);
            this._setInputDisabled(false);
            this._loadDrafts();

            // Long-disconnect hard resync. After a multi-minute gap the phone's
            // push ring buffer can overflow, so delta/catchUp can't reliably
            // backfill every thread — the sidebar updates but a non-open chat's
            // message store stays stale (the bug the user keeps hitting). A full
            // page reload re-fetches everything from scratch, exactly like the
            // manual refresh that reliably fixes it. The handshake just
            // succeeded, so the link is healthy. Guards: skip if the user is
            // mid-compose (don't drop their text), and a sessionStorage flag
            // makes it fire at most once per load (no reload loop — a fresh load
            // has no _reconnectStartedAt, and the flag is cleared on the next
            // clean connect below).
            const LONG_DISCONNECT_MS = 5 * 60 * 1000;
            const downMs = this._reconnectStartedAt
                    ? (Date.now() - this._reconnectStartedAt)
                    : 0;
            const composeInput = document.querySelector('.compose-input');
            const composing = !!(composeInput && composeInput.value.trim());
            // Decision DEFERRED to after the catch-up verdict below: when the
            // sentinel proves the ring covered the whole gap, the replay has
            // already delivered every event and a reload would discard it and
            // re-pay the same range from scratch after boot (the phone streams
            // the replay unconditionally right after the ack).
            const reloadEligible = downMs > LONG_DISCONNECT_MS
                    && !composing
                    && !sessionStorage.getItem('companion-resync-reload');

            // Show syncing splash only when we're still on scan-view (initial
            // pair, or cache-miss reload where init showed the splash). The
            // earlier check looked at #main-view, but _showView only toggles
            // #app-container — so #main-view.style.display was always empty
            // and the splash kept flashing over an already-painted chat list
            // on every reconnect.
            const scanView = document.getElementById('scan-view');
            const syncingEl = document.getElementById('step-syncing');
            const showSplash = scanView.style.display === 'flex';
            if (showSplash && syncingEl) {
                document.getElementById('step-qr').style.display = 'none';
                syncingEl.style.display = 'flex';
            }

            // Close details panel if open (stale from before reconnect)
            document.getElementById('contact-details').style.display = 'none';
            document.getElementById('contact-picker').style.display = 'none';
            this._detailsCache = {};

            // Load stories from cache instantly, then refresh from server
            await this._loadStoriesFromCache();
            // Try lightweight catch-up first (replay pushed events missed while offline).
            // If the phone replied with inlineReplay:true, the events are
            // already streaming in as encrypted pushes — _handleRealtimeMessage
            // will advance _lastSeq as they arrive. Skipping the explicit
            // catchUp roundtrip saves one RTT on every reconnect. The
            // catchUpTooOld signal (when the server's ring overflowed) is
            // delivered as a typed push, so we still fall through to the
            // delta-sync branch below in that case.
            const caughtUp = this._inlineReplayActive
                    ? await this._resolveInlineReplay()
                    : await this._catchUpFromSeq();
            this._inlineReplayActive = false;
            this._inlineReplayTooOld = false;
            // Long-disconnect hard resync, now gated on the verdict: only an
            // unverified or overflowed gap takes the reload sledgehammer
            // (catchUpTooOld cost one frame — no replay bytes were wasted; the
            // post-reload boot runs the delta once). A sentinel-verified
            // caught-up reconnect proceeds on the cheap path regardless of gap
            // length. Legacy no-sentinel phones keep the old always-reload
            // behavior — their "caught up" verdict is untrustworthy.
            if (reloadEligible && (!caughtUp || !this._inlineReplaySentinel)) {
                try {
                    sessionStorage.setItem('companion-resync-reload', '1');
                    localStorage.removeItem('companion-reconnect-started-at');
                } catch {}
                // Suppress the beforeunload "Close Salam?" prompt — this is an
                // app-initiated resync reload, not the user leaving.
                this._intentionalDisconnect = true;
                location.reload();
                return;
            }
            // If the gap was too big, fall back to a full delta sync.
            // delta sync already includes the full conv list, so skip the
            // extra fetchConversations roundtrip in that branch. catchUp is
            // event-replay only so it still needs loadConversations.
            if (caughtUp) {
                await this.loadConversations();
            } else {
                const ok = await this._doDeltaSync();
                if (!ok) await this.loadConversations();
                // Delta sync reconciles state by timestamp, not by seq, so it
                // leaves _lastSeq stale. Snap it forward to the server's seq
                // at handshake time so the next reconnect's catchUp asks for
                // events after the resync, not before.
                if (typeof this._serverCurrentSeq === 'number' && this._serverCurrentSeq > (this._lastSeq || 0)) {
                    this._lastSeq = this._serverCurrentSeq;
                    // Delta sync durably stored everything up to this seq, so the
                    // persisted-cursor high-water mark advances with it.
                    this._persistedSeq = this._serverCurrentSeq;
                    try { localStorage.setItem('companion-lastSeq', String(this._serverCurrentSeq)); } catch {}
                }
            }
            // Always reconcile the OPEN conversation against the phone on
            // reconnect — don't trust event-replay/live-push alone to have
            // backfilled it. A message can land on the phone (e.g. via MAM
            // during the phone's own XMPP reconnect) inside the dual-reconnect
            // window and slip past the seq/replay boundary, leaving the open
            // thread silently missing it while an optimistic own-message bubble
            // still shows. Re-fetching the open thread from the source of truth
            // and merging closes that gap. The merge dedups by uuid, so the
            // optimistic own message is neither lost nor duplicated; only newly
            // seen messages (the missed sender's message) are appended.
            const currentConv = this.state.currentConversation;
            if (currentConv) {
                this.openConversation(currentConv, true);
            }
            this.loadStories();

            // Fresh login (initial pair, scan view still showing): pre-warm the
            // top chats' full 50-message tails DURING the splash, so opening any
            // of them afterwards feels like a reopen — instant, complete cache —
            // instead of a fetch. A reconnect (main view already up) already has
            // its cache, so this only runs on a genuine fresh pairing.
            // Whether this is the fresh-login path (scan view still up). Captured
            // BEFORE we hide the splash so the background prefetch below can gate on
            // it. The prefetch used to be AWAITED here, blocking the usable UI on an
            // optional cache-warm (15-30s on a weak phone); it now runs
            // fire-and-forget after 'connected'.
            const wasFreshLogin = !!(scanView && scanView.style.display !== 'none');

            // If the socket died during the post-handshake sync above, the
            // sync helpers (loadStories/loadConversations/...) swallow their
            // errors via cache fallbacks — so the attempt would otherwise
            // false-complete to 'connected' over a dead socket, stranding a
            // corrupt state machine and a stale reconnect timer (the storm).
            // Abort into the catch instead so the normal retry path runs.
            // Checked BEFORE hiding the splash so a false-completed sync never
            // flashes the (incomplete) main view — the splash stays until a
            // sync that genuinely finished over a live socket.
            if (!this.connection?.connected) {
                throw new Error('Connection lost during sync');
            }
            // Sync genuinely finished over a live socket — NOW hide the splash,
            // show the main view, and start the heartbeat. The keepalive is
            // deliberately NOT running during the sync above (onopen no longer
            // starts it): a heavy first sync can delay the phone's pong past the
            // deadline, and pinging during it tore the socket down mid-sync —
            // the reconnect storm. Liveness during the sync is covered by the
            // per-request 30s timeouts and this connected check.
            if (syncingEl) syncingEl.style.display = 'none';
            if (scanView.style.display !== 'none') {
                this._showView('main-view');
            }
            this.connection?.enableKeepAlive?.();
            clearTimeout(this._syncWatchdog); // sync finished cleanly
            this._transitionConnState('connected', 'sync-complete');
            // Background cache-warm (fresh login only — a reconnect already has warm
            // caches). Fire-and-forget so it never gates the usable UI.
            if (wasFreshLogin && this.protocol) this._prefetchTopChats(25);
            // Genuine full connect — only now is it safe to collapse the
            // backoff ladder and drop the unlink-countdown anchor.
            this._reconnectAttempt = 0;
            this._reconnectStartedAt = null;
            this._clearOfflineSafetyRetry();
            try { localStorage.removeItem('companion-reconnect-started-at'); } catch {}
            // Reached a clean 'connected' without needing the long-disconnect
            // reload — re-arm it for the next multi-minute gap.
            try { sessionStorage.removeItem('companion-resync-reload'); } catch {}
            this._failureMode = null;
            // Clear banner/blur unconditionally — entering the 'connected'
            // state is the authoritative signal that the link is healthy.
            // Any onClose echo from a stale socket during handshake was
            // already absorbed by the reconnecting-state guard above.
            this._showReconnectBanner(false);
            this._setInputDisabled(false);
            this._retryStuckMediaLoads();
            // Warm the roster now that the link is healthy so the new-chat /
            // invite pickers open instantly — and refresh the disk cache.
            this._prefetchContacts(true);
            try { this.protocol.sendClientInfo(this._clientPlatformLabel()); } catch {}
            this._lastSentActivity = undefined;
            this._sendActivity(!document.hidden && document.hasFocus());
            this._requestPermissions();
        } catch (err) {
            clearTimeout(this._syncWatchdog); // sync threw — leaving 'syncing'
            this._transitionConnState('reconnecting', 'attempt-failed');
            // Classify the failure if the open succeeded but the
            // handshake didn't. If we got here, connection.connect()
            // already succeeded — the transport host (relay or phone)
            // accepted the TCP/WS handshake. Anything that times out
            // after that is a peer problem, not a transport problem.
            // In particular: the relay can falsely say `bridged` when
            // the phone's TCP socket is silently dead (no FIN ever
            // arrived). Classifying that as 'relay-unreachable' would
            // be misleading — the relay is fine, the phone isn't.
            if (this._failureMode === null && err && err.message === 'Reconnect timeout') {
                this._failureMode = this._buildConnectionInfo().relayMode
                        ? 'phone-not-bridged'
                        : 'lan-unreachable';
            }
            this._renderReconnectBannerText();
            // Tear down the half-open WS that this attempt opened — on
            // handshake timeout or sync failure it would otherwise stay
            // alive with a stale message handler until the *next* attempt
            // cleaned it up, leaking buffered frames and a TCP socket.
            if (this.connection) {
                try { this.connection.onClose = null; } catch {}
                try { this.connection.onMessage = null; } catch {}
                try { this.connection.disconnect(); } catch {}
            }
            if (err.message === '__sessionExpired__') {
                this._destroySession('This session has been removed from the phone.');
                return;
            }
            if (err.message === '__sessionDeleted__') {
                this._destroySession('Session successfully ended.');
                return;
            }
            console.warn('Reconnect failed:', err.message);
            // Anchor the unlink-countdown timer on the FIRST failed reconnect
            // cycle, not just on a runtime drop via _handleDisconnect. Cold-
            // boot scenarios (browser was closed while the phone was healthy,
            // phone goes offline, browser opens later) otherwise leave
            // _reconnectStartedAt forever null — no countdown ever appears
            // and the keepForever=off expiry never triggers.
            if (!this._reconnectStartedAt) {
                this._reconnectStartedAt = Date.now();
                try {
                    localStorage.setItem('companion-reconnect-started-at',
                            String(this._reconnectStartedAt));
                } catch {}
                this._renderReconnectBannerText();
            }
            const elapsed = Date.now() - (this._reconnectStartedAt || Date.now());
            const expiryMs = this._sessionExpiryMs || DEFAULT_SESSION_EXPIRY_MS;
            if (this._isKeepForever() || elapsed < expiryMs) {
                this._scheduleReconnect();
            } else {
                this._reconnectStartedAt = null;
                try { localStorage.removeItem('companion-reconnect-started-at'); } catch {}
                this._destroySession('Could not reach phone — session expired.');
            }
        }
    }

    _markArchived(uuid) {
        this._recentlyArchived.add(uuid);
        setTimeout(() => this._recentlyArchived.delete(uuid), 5000);
    }

    _archiveAndRemove(conv) {
        this.protocol.archiveConversation(conv.uuid);
        this._markArchived(conv.uuid);
        if (this.state.conversations) {
            this.state.conversations = this.state.conversations.filter(c => c.uuid !== conv.uuid);
            this.convList.update(this.state.conversations);
        }
    }

    /**
     * Poll version.json on a slow timer and re-check on focus. When the
     * server-side version differs from the one this tab loaded against,
     * surface the reconnect-banner in update-available mode. Works for both
     * direct (APK-served) and relay (static-server) deployments since the
     * only signal is an HTTP GET.
     */
    _startUpdateChecks() {
        if (this._updateCheckTimer || !this._loadedVersion) return;
        // First check is immediate — catches a user whose tab loaded just
        // before the bump went live.
        this._checkForUpdate();
        this._updateCheckTimer = setInterval(
                () => this._checkForUpdate(), 60 * 1000);
    }

    async _checkForUpdate() {
        if (!this._loadedVersion || this._updateAvailable) return;
        try {
            const r = await fetch('version.json?_=' + Date.now(),
                    { cache: 'no-store' });
            if (!r.ok) return;
            const j = await r.json();
            const remote = j && j.version != null ? String(j.version) : '';
            if (remote && remote !== this._loadedVersion) {
                this._updateAvailable = true;
                if (this._updateCheckTimer) {
                    clearInterval(this._updateCheckTimer);
                    this._updateCheckTimer = null;
                }
                this._showUpdateBanner();
            }
        } catch { /* offline / 404 / parse — try again next tick */ }
    }

    _showUpdateBanner() {
        const banner = document.getElementById('reconnect-banner');
        if (!banner) return;
        // Reconnect/offline state takes precedence — if the banner is
        // already up for a connection failure, leave it alone. The flip to
        // update mode happens when _showReconnectBanner(false) eventually
        // hides it and sees _updateAvailable still set.
        if (banner.classList.contains('visible')
                && !banner.classList.contains('update-available')) {
            return;
        }
        banner.classList.add('visible', 'update-available');
        document.getElementById('reconnect-banner-chat')?.classList.add('visible');
        // Update-banner taps reload — don't blur the app underneath.
        const appContainer = document.getElementById('app-container');
        if (appContainer) appContainer.classList.remove('reconnecting-blur');
        // Wire the same delegated click handler used by the reconnect path.
        this._wireBannerClick(banner);
        // While update-mode is up, a stray click must NOT increment the
        // signout counter — clear any in-flight tally so a subsequent
        // disconnect→signout sequence doesn't start mid-count.
        this._resetSignoutClicks();
        this._renderReconnectBannerText();
    }

    /**
     * Single click handler for the reconnect banner — delegates based on
     * which mode it's currently in. Wired once per banner instance.
     */
    _wireBannerClick(banner) {
        if (banner._bannerClickWired) return;
        banner._bannerClickWired = true;
        banner.addEventListener('click', () => this._onBannerClick());
    }

    _onBannerClick() {
        // An update is already applying (banner flipped to the spinner) — ignore
        // further taps so they don't fall through to the sign-out gesture.
        if (this._applyingUpdate) return;
        const banner = document.getElementById('reconnect-banner');
        if (banner?.classList.contains('update-available')) {
            this._applyUpdate();
            return;
        }
        // Connection-failure mode — existing triple-click signout gesture.
        this._onSignoutClick();
    }

    /**
     * Apply a detected bundle update. A plain location.reload() in a
     * service-worker-controlled PWA frequently gets served the OLD bundle by
     * the SW (or HTTP cache), so the tab "refreshes" to the same version and
     * the update banner just reappears — which reads as "tap does nothing".
     * Activate any waiting SW and drop the caches first so the reload is
     * guaranteed to pull the new build. The intentional-disconnect flag also
     * suppresses the beforeunload "Close Salam?" prompt.
     */
    async _applyUpdate() {
        // Instant feedback: flip the banner out of update-mode into the
        // [spinner] "Reconnecting…" surface the moment it's tapped, so the
        // click visibly registers before the SW update + cache clear + reload
        // (which take a beat) run. Removing .update-available un-hides the
        // spinner and _renderReconnectBannerText falls through to "Reconnecting…".
        this._applyingUpdate = true;
        const banner = document.getElementById('reconnect-banner');
        if (banner) {
            banner.classList.remove('update-available');
            banner.classList.add('visible');
        }
        this._renderReconnectBannerText();
        this._intentionalDisconnect = true;
        // Stop processing pushes and close the socket BEFORE the reload. A
        // message arriving during the refresh would otherwise advance+persist
        // companion-lastSeq (line in _handleRealtimeMessage) while its async
        // IndexedDB write may not finish before the page unloads — the new page
        // would then resume PAST it and never see it (it's still on the phone).
        // Ignoring pushes now leaves the message un-acknowledged, so the relay
        // replays it to the fresh page on reconnect. (_applyingUpdate was set
        // at the top of this method, alongside the instant banner flip.)
        try { this.connection?.disconnect(); } catch {}
        try {
            if ('serviceWorker' in navigator) {
                const reg = await navigator.serviceWorker.getRegistration();
                if (reg) {
                    try { await reg.update(); } catch {}
                    if (reg.waiting) reg.waiting.postMessage({ type: 'skipWaiting' });
                }
            }
        } catch {}
        try {
            if (window.caches) {
                const keys = await caches.keys();
                await Promise.all(keys.map(k => caches.delete(k)));
            }
        } catch {}
        location.reload();
    }

    // Grace-delay the reconnect VISUALS only: a 1-3s blip (relay
    // restart/redeploy, explicit close) otherwise blurs the whole app and
    // snaps back a second later — jarring, and users on flaky relays see it
    // repeatedly. Callers still disable input immediately (sends must stay
    // blocked: the no-restore-on-failure send UX would silently lose text
    // written into a dead socket). A reconnect that completes inside the
    // grace calls _showReconnectBanner(false), which cancels the timer.
    // Eviction / session-end / offline banners stay immediate.
    _showReconnectBannerGraced(delayMs = 1500) {
        if (this._bannerGraceTimer) return;
        this._bannerGraceTimer = setTimeout(() => {
            this._bannerGraceTimer = null;
            if (this._connState !== 'connected') this._showReconnectBanner(true);
        }, delayMs);
    }

    _showReconnectBanner(show) {
        if (!show && this._bannerGraceTimer) {
            clearTimeout(this._bannerGraceTimer);
            this._bannerGraceTimer = null;
        }
        const banner = document.getElementById('reconnect-banner');
        if (show && banner) {
            // Showing reconnect/failure mode — drop the update class so
            // the click handler routes to signout, not reload.
            banner.classList.remove('update-available');
        }
        banner?.classList.toggle('visible', show);
        document.getElementById('reconnect-banner-chat')?.classList.toggle('visible', show);
        const appContainer = document.getElementById('app-container');
        if (appContainer) appContainer.classList.toggle('reconnecting-blur', show);
        // Hiding the banner ends the previous failure mode — clear the
        // classification so the next show doesn't inherit stale copy.
        if (!show) {
            this._failureMode = null;
            banner?.classList.remove('offline');
            this._resetSignoutClicks();
            // If an update was deferred because we were in a connection-
            // failure state, surface it now that the connection is back.
            if (this._updateAvailable) {
                this._showUpdateBanner();
                return;
            }
        }
        if (show && banner) {
            // Three-click signout gesture — gives the user a way out
            // of a stuck banner without digging into Android settings,
            // while staying hard enough to hit accidentally. The
            // click is delegated through _onBannerClick so the same
            // listener handles update-mode taps (reload) too.
            this._wireBannerClick(banner);
        }
        this._renderReconnectBannerText();
        // Drive a 1-Hz timer while the banner is visible so the unlink
        // countdown stays accurate. Stops when the banner hides or the
        // session has keepForever (no expiry to count down to).
        if (show && !this._isKeepForever()) {
            if (!this._unlinkCountdownTimer) {
                this._unlinkCountdownTimer = setInterval(
                        () => this._renderReconnectBannerText(), 1000);
            }
        } else if (this._unlinkCountdownTimer) {
            clearInterval(this._unlinkCountdownTimer);
            this._unlinkCountdownTimer = null;
        }
    }

    _onSignoutClick() {
        // 'other-tab' banner means "this session is open in another tab" —
        // a single tap means "take it over here", not "begin signout".
        // Three-click signout would be the wrong gesture for a benign
        // duplicate-tab case the user is likely to fix routinely.
        if (this._failureMode === 'other-tab') {
            this._takeOverFromOtherTab();
            return;
        }
        this._signoutClickCount = (this._signoutClickCount || 0) + 1;
        if (this._signoutClickCount >= 3) {
            this._resetSignoutClicks();
            this._handleSessionEnd();
            return;
        }
        if (this._signoutClickResetTimer) clearTimeout(this._signoutClickResetTimer);
        this._signoutClickResetTimer = setTimeout(() => {
            this._resetSignoutClicks();
            this._renderReconnectBannerText();
        }, 1500);
        this._renderReconnectBannerText();
    }

    _resetSignoutClicks() {
        this._signoutClickCount = 0;
        if (this._signoutClickResetTimer) {
            clearTimeout(this._signoutClickResetTimer);
            this._signoutClickResetTimer = null;
        }
    }

    /**
     * Compose the banner copy. Priority order:
     *   1. !navigator.onLine          → "You're offline"     (offline class — no spinner / no countdown)
     *   2. _failureMode classified    → mode-specific copy
     *   3. default fallback           → "Reconnecting — tap to retry"
     * The unlink countdown rides as a secondary line under (2) and (3).
     * (1) hides both the spinner and the countdown via the .offline class
     * on the banner — there's no retry in flight to spin for and no
     * countdown that's meaningful while the browser knows it's offline.
     */
    _renderReconnectBannerText() {
        const text = document.getElementById('reconnect-banner-text');
        const sub = document.getElementById('reconnect-banner-sub');
        const banner = document.getElementById('reconnect-banner');
        if (!text) return;
        const offline = typeof navigator !== 'undefined' && navigator.onLine === false;
        let primary;
        // Update-mode is owned by the .update-available class — render the
        // update copy unconditionally when set. The signout counter cannot
        // appear here because _onBannerClick routes update taps to reload
        // (never to _onSignoutClick), so _signoutClickCount stays at 0
        // while update mode is active.
        if (banner?.classList.contains('update-available')) {
            text.textContent = 'Update available — tap to refresh';
            if (sub) sub.textContent = '';
            return;
        }
        if (this._signoutClickCount === 1) {
            primary = 'Sign out in 2 more clicks';
        } else if (this._signoutClickCount === 2) {
            primary = 'Confirm sign out with 1 last click';
        } else if (offline) {
            primary = "You're offline";
        } else if (this._failureMode === 'other-tab') {
            primary = 'Open in another tab — tap to use here';
        } else if (this._failureMode === 'phone-not-bridged') {
            primary = 'Waiting for your phone';
        } else if (this._failureMode === 'relay-unreachable') {
            primary = 'Connection issue';
        } else if (this._failureMode === 'lan-unreachable') {
            primary = "Your phone isn't on this network";
        } else {
            primary = 'Reconnecting…';
        }
        text.textContent = primary;
        if (banner) banner.classList.toggle('offline', offline);
        if (!sub) return;
        if (offline) {
            sub.textContent = '';
            return;
        }
        if (!this._isKeepForever() && this._reconnectStartedAt) {
            const expiryMs = this._sessionExpiryMs || DEFAULT_SESSION_EXPIRY_MS;
            const remaining = expiryMs - (Date.now() - this._reconnectStartedAt);
            if (remaining > 0) {
                const totalSec = Math.ceil(remaining / 1000);
                const m = Math.floor(totalSec / 60);
                const s = totalSec % 60;
                sub.textContent = 'Unlinks in ' + (m > 0 ? m + 'm ' : '')
                        + s + 's';
            } else {
                sub.textContent = 'About to unlink';
            }
        } else if (this._failureMode === 'phone-not-bridged' && this._phoneGoneAt
                && Date.now() - this._phoneGoneAt > 20000) {
            // A patient wait beats refresh-spam: each hard refresh costs
            // relay pairing churn and a colder resync. Tell the user the
            // fastest real fix instead.
            sub.textContent =
                    'Your phone may be asleep — opening Salam on it reconnects instantly.';
        } else {
            sub.textContent = '';
        }
    }

    _updateAccountOfflineBanner() {
        const conv = this.state.currentConversation;
        if (!conv || !this._accountStatuses) {
            this._setAccountOffline(false);
            return;
        }
        const status = this._accountStatuses[conv.account];
        const offline = status && !status.online;
        this._setAccountOffline(offline, status?.status, conv.account);
    }

    _setAccountOffline(offline, statusText, accountJid) {
        let banner = document.getElementById('account-offline-banner');
        if (!banner) {
            banner = document.createElement('div');
            banner.id = 'account-offline-banner';
            banner.className = 'account-offline-banner';
            const icon = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z"/></svg>';
            banner.innerHTML = icon + '<span></span>';
            const messages = document.getElementById('messages');
            if (messages) messages.parentNode.insertBefore(banner, messages);
        }
        if (offline) {
            banner.querySelector('span').textContent = (accountJid || '') + ' — ' + (statusText || 'Offline');
            banner.classList.add('visible');
        } else {
            banner.classList.remove('visible');
        }
        // Account-online axis — never toggle the shared boolean directly (that
        // clobbered the WS / relay-bridge axes and was the accidental "switch
        // chats to recover" path); recompute from all three.
        this._composeAccountOffline = !!offline;
        this._recomputeComposeConnState();
    }

    async _requestPermissions() {
        // Even when the permission flow short-circuits (e.g. older browsers
        // without navigator.permissions), still surface the PWA-closed
        // hint so installed users get the explanation once.
        this._maybeShowPwaClosedHint();
        if (!navigator.permissions || !navigator.mediaDevices) return;
        const perms = [
            { name: 'notifications',
              reason: 'Salam needs notification permission to alert you of new messages when this tab is in the background.' },
            { name: 'microphone',
              reason: 'Salam needs microphone access for voice and video calls.' },
        ];
        for (const p of perms) {
            try {
                // localStorage flag: Firefox's Permissions.query returns
                // 'prompt' for the microphone even when the user has already
                // granted it (partial spec support). Re-asking on every load
                // is the worst of both worlds — remember once we've prompted
                // and trust browser settings for revocation/re-grant.
                const flagKey = 'perm-asked-' + p.name;
                if (localStorage.getItem(flagKey)) continue;
                const status = await navigator.permissions.query({ name: p.name });
                if (status.state === 'granted' || status.state === 'denied') {
                    localStorage.setItem(flagKey, '1');
                    continue;
                }
                await new Promise(resolve => {
                    this._confirm(p.reason, async () => {
                        try {
                            if (p.name === 'notifications') {
                                await Notification.requestPermission();
                            } else {
                                const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
                                stream.getTracks().forEach(t => t.stop());
                            }
                        } catch {}
                        localStorage.setItem(flagKey, '1');
                        resolve();
                    });
                    // Also resolve if user clicks cancel (overlay removed)
                    const check = setInterval(() => {
                        if (!document.querySelector('.clear-dialog-overlay')) {
                            clearInterval(check);
                            localStorage.setItem(flagKey, '1');
                            resolve();
                        }
                    }, 200);
                });
            } catch {}
        }
    }

    async _destroySession(reason) {
        document.querySelectorAll('.clear-dialog-overlay').forEach(o => o.remove());
        // Fail-fast any pending protocol calls. _cleanup will drop the
        // protocol reference next, but if we let those awaiters sit they
        // hang on their 30 s per-request timeout while the UI has already
        // moved on to the scan view — and any error toasts that fire then
        // are misleading.
        try { this.protocol?.cancelPendingRequests('Session ended'); } catch {}
        // _cleanup runs its synchronous UI/state resets immediately (before its
        // first await), so the scan view below paints right away; its async tail
        // is the full local-data wipe (IndexedDB messages/media/avatars/contacts/
        // stories + localStorage + sessionStorage + SW caches). We MUST let that
        // finish BEFORE re-pairing — otherwise connectToPhone's pairing flow
        // reopens the DB (cache.open) and silently blocks the wipe's
        // deleteDatabase, leaving the previous account's cached messages/images
        // on disk (the signed-out-but-data-remains bug). Capture the promise,
        // paint the UI, then await it before connectToPhone().
        const wiped = this._cleanup();
        this._showView('scan-view');
        document.getElementById('step-syncing').style.display = 'none';
        document.getElementById('step-qr').style.display = 'none';
        // Keep the Salam / Web Companion header visible — without it the
        // scan view looked like a blank screen with a dialog floating on
        // it. Title also frames the QR that's about to appear below.
        const scanHeader = document.querySelector('.scan-header');
        if (scanHeader) scanHeader.style.display = '';
        this._setStatus(reason || 'Session ended.');
        // Pop a one-button dialog so the user sees the actual reason rather
        // than being silently dropped on the scan view. Defer one frame so
        // the view switch above lands before the modal paints — without
        // this the dialog flashes on top of whatever was on screen for the
        // brief moment before _showView('scan-view') swapped containers.
        const title = 'You have been signed out';
        requestAnimationFrame(() => {
            this._alert(reason || 'Session ended.', title);
        });
        // Block re-pairing until every local trace is gone. The wipe is fast
        // (in-place store clears + deleteDatabase), so the QR appears a beat
        // later — a correct trade: never offer a fresh pairing over a DB that
        // still holds the signed-out account's data.
        try { await wiped; } catch { /* wipe is best-effort; never block sign-out on it */ }
        // Kick off a fresh pairing connection so the QR is already
        // building behind the dialog. By the time the user dismisses the
        // modal the scan target is on screen, ready to re-pair without
        // an extra tap. Errors land via the normal QR-build error path
        // (status text under the canvas).
        this.connectToPhone().catch(err => {
            console.warn('Failed to rebuild QR after destroy:', err);
        });
    }

    // ===== SESSION PERSISTENCE =====

    _saveSession(wsUrl, sessionId, sessionKey, phoneKey) {
        localStorage.setItem(SESSION_KEY, JSON.stringify({
            wsUrl, sessionId,
            keyBase64: bytesToBase64(sessionKey),
            // Pinned at first pair; used to detect a swap by a malicious or
            // misbehaving relay if a later `paired` envelope ever arrives
            // for the same sid.
            phoneKey: phoneKey || null,
            // When this web client first paired with the phone — the cutoff for
            // "historical" media (relay-mode tap-to-download applies only to
            // media older than this, i.e. that existed before pairing).
            pairedAt: Date.now(),
        }));
        // Claim leadership for the freshly persisted sid. Fresh-pair flows
        // (connectToPhone → here) skip the _tryReconnect path that normally
        // gates on the lock, so without this a second tab opened right
        // after pairing could read the sid and become a co-leader.
        this._claimLeadership();
    }

    /**
     * Merge a field patch into the persisted session blob (single
     * localStorage entry under SESSION_KEY). Used by features that
     * need to keep additional state alongside the core session keys
     * — e.g. the keep-forever flag — without forcing every caller to
     * re-write the whole blob. No-op if the session hasn't been
     * saved yet (nothing to merge into).
     */
    _updateSavedSession(patch) {
        try {
            const raw = localStorage.getItem(SESSION_KEY);
            if (!raw) return;
            const cur = JSON.parse(raw);
            localStorage.setItem(SESSION_KEY,
                    JSON.stringify({ ...cur, ...patch }));
        } catch (err) {
            console.warn('_updateSavedSession failed:', err);
        }
    }

    /** Epoch ms of the first pairing — the cutoff for "historical" media.
     *  Sessions paired before this field existed get anchored at first access
     *  (so everything from before the upgrade is treated as historical). */
    _pairedAt() {
        try {
            const raw = localStorage.getItem(SESSION_KEY);
            if (!raw) return 0;
            const s = JSON.parse(raw);
            if (typeof s.pairedAt === 'number' && s.pairedAt > 0) return s.pairedAt;
            const now = Date.now();
            this._updateSavedSession({ pairedAt: now });
            return now;
        } catch { return 0; }
    }

    /**
     * Single source of truth for the keep-forever flag on the web side:
     * the persisted blob. Memory caches drift; reading from
     * localStorage every time means every gate (countdown suppression,
     * serverShutdown branch, banner renderer) sees the same value the
     * page would after an F5. Falls back to false on any read/parse
     * failure — the safer default (countdown runs, session expires).
     */
    _isKeepForever() {
        try {
            const raw = localStorage.getItem(SESSION_KEY);
            if (!raw) return false;
            return !!JSON.parse(raw).keepForever;
        } catch {
            return false;
        }
    }

    // ===== CONVERSATIONS =====

    /**
     * Bulk delta sync — asks the phone for every message newer than what
     * we already have in IndexedDB, for every conversation. Populates the
     * in-memory store + persists to IndexedDB. Runs once per (re)connect.
     */
    /**
     * Asks the phone to replay missed push events based on lastSeq.
     * Returns true if successful (or nothing to catch up); false if the
     * gap was too large and a full delta sync is required instead.
     */
    /**
     * Reads the persisted conversation list from IDB and paints the conv-list
     * UI before the network resolves. Returns true if anything was painted.
     * Does NOT touch this.state — that gets owned by the fresh server response
     * via _applyConversationsPayload, so we don't end up running stale data
     * through code paths that mutate it (currentConversation sync etc).
     */
    async _loadConversationsFromCache() {
        try {
            let cached = await this.cache.getConversations();
            if (!cached || cached.length === 0) return false;
            // Hide chats of accounts we last knew to be disabled — the phone
            // won't return them either, so don't flash them on a cold paint.
            if (this._accountStatuses) {
                cached = cached.filter(c =>
                    !c.account || this._accountStatuses[c.account]?.enabled !== false);
                if (cached.length === 0) return false;
            }
            if (this._drafts) {
                for (const c of cached) {
                    if (this._drafts[c.uuid]) c.draft = this._drafts[c.uuid];
                }
            }
            // Reseed the sig map from the cached rows (they persist .sig)
            // so the first fetchConversations after a reload rides the
            // sig-delta path instead of re-downloading the full list —
            // _convSigs is memory-only and would otherwise start empty.
            // Seeded from the FILTERED list so it exactly mirrors what is
            // painted; rows the phone since removed come back via the
            // delta's `removed` list.
            this._convSigs = {};
            for (const c of cached) {
                if (c && c.uuid && c.sig != null) this._convSigs[c.uuid] = c.sig;
            }
            // Seed state.conversations so a tap before the server fetch
            // resolves still resolves the conv (including its persisted
            // memberAvatarHashes) and so the conv-list refresh merge has
            // a source to preserve fields the server payload doesn't carry.
            this.state.set('conversations', cached);
            this.convList.update(cached);
            return true;
        } catch {
            return false;
        }
    }

    /**
     * Seed the in-memory roster (contacts + bookmarked groups) from the disk
     * cache so the new-chat / invite pickers open instantly after a hard
     * reload — before the reconnect prefetch has had a chance to run.
     */
    async _loadContactsFromCache() {
        try {
            const cached = await this.cache.getContacts();
            if (cached && ((cached.contacts || []).length
                    || (cached.groups || []).length)) {
                // Now that this runs un-awaited at boot, a fresh network
                // roster (_applyContactsPayload from the reconnect prefetch)
                // can land first — never clobber it with the stale disk copy.
                if (this._contactsLoadedAt
                        && this._contactsLoadedAt > (cached.savedAt || 0)) {
                    return true;
                }
                this._contacts = cached.contacts || [];
                this._groups = cached.groups || [];
                this._contactsLoadedAt = cached.savedAt || 0;
                // Restore the roster digest so the first post-reload
                // fetchContacts can 304 instead of re-downloading the
                // full roster with per-contact avatars.
                this._contactsDigest = cached.digest || null;
                return true;
            }
        } catch {}
        return false;
    }

    /**
     * Adopt a fresh contacts payload into the in-memory cache and persist it.
     * Mirrors _applyConversationsPayload's empty-payload guard: a transient or
     * partial fetch (phone still hydrating its roster) must never wipe an
     * already-populated cache. Returns true when the cache actually changed so
     * callers can decide whether to re-render.
     */
    _applyContactsPayload(data) {
        // Digest 304: the roster we hold is current — just refresh the
        // freshness stamp so the 30s throttle applies.
        if (data?.unchanged) {
            this._contactsLoadedAt = Date.now();
            if (data.digest) this._contactsDigest = data.digest;
            return false;
        }
        const contacts = data?.contacts || [];
        const groups = data?.groups || [];
        if (contacts.length === 0 && groups.length === 0
                && ((this._contacts || []).length
                    || (this._groups || []).length)) {
            return false;
        }
        this._contacts = contacts;
        this._groups = groups;
        this._contactsLoadedAt = Date.now();
        this._contactsDigest = data?.digest || null;
        try { this.cache.storeContacts(contacts, groups, this._contactsDigest); } catch {}
        return true;
    }

    /**
     * Background roster refresh. Throttled (the phone re-encodes every avatar
     * to base64 on each call, so it isn't free) and de-duped against an
     * in-flight request. Re-renders an open picker in place when fresh data
     * lands. Pass force=true to bypass the freshness gate (explicit picker open).
     */
    async _prefetchContacts(force) {
        if (!this.protocol || !this.connection?.connected) return;
        if (!force && this._contactsLoadedAt
                && (Date.now() - this._contactsLoadedAt) < 30_000) return;
        if (this._contactsFetchInFlight) return;
        this._contactsFetchInFlight = true;
        try {
            const data = await this.protocol.fetchContacts(this._contactsDigest);
            const changed = this._applyContactsPayload(data);
            const picker = document.getElementById('contact-picker');
            if (changed && picker && picker.style.display !== 'none') {
                this._renderActiveTab();
            }
        } catch {} finally {
            this._contactsFetchInFlight = false;
        }
    }

    /**
     * Returns the roster for the search / forward pickers, served instantly
     * from cache when warm (with a throttled background refresh kicked off),
     * or fetched on demand when cold.
     */
    async _getContacts() {
        // A reload kicks the roster-cache read without awaiting (the sidebar
        // paint must not wait on it). If a picker opens inside that window,
        // wait for the same read instead of falling through to a network
        // fetch over a socket that may not even be up yet.
        if (this._contactsCachePromise) {
            try { await this._contactsCachePromise; } catch {}
            this._contactsCachePromise = null;
        }
        if ((this._contacts && this._contacts.length)
                || (this._groups && this._groups.length)) {
            this._prefetchContacts();
            return { contacts: this._contacts || [], groups: this._groups || [] };
        }
        try {
            const data = await this.protocol.fetchContacts();
            this._applyContactsPayload(data);
        } catch {}
        return { contacts: this._contacts || [], groups: this._groups || [] };
    }

    /**
     * Kicks off low-priority background fetches for the most-recent N
     * conversations so the first chat-tap doesn't pay a server roundtrip.
     * Skips conversations that already have a fullLoad in the in-memory store.
     */
    /**
     * Fresh-login pre-warm: pull the FULL 50-message tail of the top {@code count}
     * most-recent chats (bounded concurrency) and seed the cache marked complete,
     * so opening any of them afterwards feels like a reopen (instant) instead of a
     * fetch. Run during the syncing splash. A soft {@code deadlineMs} caps how long
     * it can hold the splash — chats not reached in time just fetch on first open.
     */
    async _prefetchTopChats(count, deadlineMs = 15000) {
        const convs = this.state.conversations || [];
        if (!convs.length || !this.protocol) return;
        const sorted = [...convs].sort((a, b) => {
            const ta = a.sortTime || a.lastMessage?.timestamp || 0;
            const tb = b.sortTime || b.lastMessage?.timestamp || 0;
            return tb - ta;
        }).slice(0, count);
        const deadline = Date.now() + deadlineMs;
        let idx = 0, done = 0;
        const worker = async () => {
            while (idx < sorted.length && Date.now() < deadline && this.connection?.connected) {
                const conv = sorted[idx++];
                // The cold delta already stamped small chats (< its starter
                // cap) as complete — their WHOLE history is in memory + IDB,
                // so re-fetching the tail is a redundant serialized roundtrip
                // that delays warming the big chats that actually need it.
                // Opening such a chat still runs its one authoritative fetch.
                const meta = this.store.getMeta(conv.uuid);
                if (meta?.complete) { done++; continue; }
                try {
                    // Tail etag: a warm re-pair whose IDB already holds this
                    // tail gets a tiny unchanged reply instead of the full
                    // 50-message re-download (the biggest recurring prefetch
                    // cost). Safe unpainted: prefetch only seeds the cache,
                    // and an etag hit means the cache already IS the tail.
                    const data = await this.protocol.fetchMessages(
                            conv.uuid, null, 50, this._knownOwnAvatarHash(conv.account),
                            meta?.tailSig);
                    const msgs = data?.messages || [];
                    if (msgs.length) {
                        for (const m of msgs) this.store.addMessage(conv.uuid, m);
                        try { await this.cache.storeMessages(conv.uuid, msgs); } catch {}
                    }
                    // complete=true when the phone reports no older messages → the
                    // open instant-paints this full tail like a reopen.
                    this.store.setMeta(conv.uuid, {
                        fullLoad: true, fetchedAt: Date.now(), complete: !data?.showLoadMore,
                        ...(data?.tailSig ? { tailSig: data.tailSig } : {}),
                    });
                    done++;
                } catch {}
            }
        };
        // The phone serves ALL history requests on a single below-normal-priority
        // thread (deltaExecutor), so >1 concurrency buys zero phone-side
        // parallelism — and now that the prefetch is backgrounded, a deep queue
        // would just starve the user's first tap behind serialized media-heavy
        // prefetches. Keep it to 1 so a user-initiated fetch waits on at most one
        // in-flight prefetch.
        const CONCURRENCY = 1;
        const workers = [];
        for (let i = 0; i < Math.min(CONCURRENCY, sorted.length); i++) workers.push(worker());
        await Promise.all(workers);
    }

    _kickOffRecentChatPrefetch() {
        const PREFETCH_COUNT = 10;
        const convs = this.state.conversations || [];
        if (convs.length === 0) return;
        const sorted = [...convs].sort((a, b) => {
            const ta = a.sortTime || a.lastMessage?.timestamp || 0;
            const tb = b.sortTime || b.lastMessage?.timestamp || 0;
            return tb - ta;
        });
        for (let i = 0; i < Math.min(PREFETCH_COUNT, sorted.length); i++) {
            this._prefetchChatTail(sorted[i].uuid);
        }
    }

    /**
     * Fetches the tail (30 latest messages) of a single conversation in the
     * background and seeds the in-memory + IndexedDB caches. No-op if the
     * conv already has a fresh fullLoad, if a fetch is in flight, or if the
     * connection isn't up. Used by the eager top-10 prefetch and by the
     * IntersectionObserver speculative prefetch.
     */
    _prefetchChatTail(uuid) {
        // No-op (kept because callers — onRowVisible / the top-N prefetch loop —
        // still invoke it). The old body speculatively tail-fetched, which was
        // just the "multiple fetches" cascade: opening a chat now does one
        // authoritative fetch and the delta-sync seeds the instant-paint cache.
        return;
    }

    /**
     * Resync after a post-grace relay re-bridge. We stayed connected to the relay
     * the whole time (so we never ran the reconnect handshake), which means events
     * that happened during the outage gap were never delivered. Replay them by seq
     * cursor; if the gap overflowed the relay's event ring, fall back to a full
     * delta sync. Mirrors the reconnect path's catch-up branch.
     */
    async _recoverFromLateBridge() {
        try {
            const caughtUp = await this._catchUpFromSeq();
            if (caughtUp) {
                await this.loadConversations();
            } else {
                const ok = await this._doDeltaSync();
                if (!ok) await this.loadConversations();
                if (typeof this._serverCurrentSeq === 'number'
                        && this._serverCurrentSeq > (this._lastSeq || 0)) {
                    this._lastSeq = this._serverCurrentSeq;
                    this._persistedSeq = this._serverCurrentSeq;
                    try {
                        localStorage.setItem(
                                'companion-lastSeq', String(this._serverCurrentSeq));
                    } catch {}
                }
            }
            // Reconcile the OPEN conversation against the phone — same as the
            // reconnect handshake (see _tryReconnect). The late-bridge recovery
            // must NOT trust delta/replay alone to have backfilled the open
            // thread: a message that arrived while we were unbridged updates the
            // sidebar subtitle (via loadConversations above) but never reaches
            // the open chat, leaving it visibly behind until a manual refresh.
            // openConversation does stale-while-revalidate, so painted messages
            // stay put and the missing tail is fetched + merged (dedup by uuid).
            const currentConv = this.state.currentConversation;
            if (currentConv) {
                // The `bridged` event recurs even while connected, so this runs
                // often; _reconcileOpenThreadIfBehind's guard keeps a
                // no-new-message bridge a no-op instead of re-rendering + flicker.
                // Late-bridge maxes several sidebar fields for the newest ts.
                const liveEntry = (this.state.conversations || [])
                        .find(c => c.uuid === currentConv.uuid);
                const sidebarNewestTs = Math.max(
                        currentConv.lastMessage?.timestamp || 0,
                        currentConv.sortTime || 0,
                        liveEntry?.lastMessage?.timestamp || 0,
                        liveEntry?.sortTime || 0);
                this._reconcileOpenThreadIfBehind(currentConv, sidebarNewestTs,
                        liveEntry?.lastMessage?.uuid || currentConv.lastMessage?.uuid);
            }
        } catch {}
    }

    /**
     * Reconcile the OPEN conversation against the phone when its rendered thread
     * is BEHIND the sidebar's newest known timestamp — a message arrived (during a
     * disconnect / on another device) that updated the sidebar subtitle but was
     * never pushed into the open thread. openConversation(force) does
     * stale-while-revalidate, so painted messages stay put and the missing tail is
     * fetched + merged (dedup by uuid). Callers compute `sidebarNewestTs`
     * differently (late-bridge maxes several fields; the conversations-payload
     * uses the entry's lastMessage), so it's passed in.
     *
     * LOOP GUARD: in a group the sidebar's newest ts can come from something the
     * thread never renders as a tail message (a status/system line, an
     * edited/filtered event, a ms-vs-s skew), so threadNewestTs can NEVER catch up
     * — `behind` stays true and we'd re-open + FLICKER the chat on every periodic
     * bridge / sidebar reload. Reconcile only when the sidebar ts has ADVANCED for
     * this conversation since the last reconcile: a real new message bumps it (one
     * reconcile, then behind→false), a stuck gap reconciles once and then stops.
     */
    _reconcileOpenThreadIfBehind(conv, sidebarNewestTs, sidebarNewestUuid) {
        if (!conv) return;
        // IDENTITY GATE: if the sidebar's newest message is ALREADY rendered in
        // the open thread, the thread isn't actually behind — there's nothing to
        // fetch — so never tear it down. This is the common case for a message
        // sent FROM THE WEB: its optimistic bubble carries the phone's real uuid
        // but a web-clock Date.now() timestamp (sendMessage), while the sidebar
        // row for that SAME message gets re-stamped with the PHONE's clock (the
        // conv-list payload / realtime echo). A phone-ahead clock skew then makes
        // threadNewestTs < sidebarNewestTs and the ts check below would (wrongly)
        // force a full re-open: openConversation(force) → setConversation wipes
        // the live list, so the just-sent bubble VANISHES and its read-ticks
        // REVERT until the fetch returns. Messages sent from the PHONE arrive
        // already stamped with the phone's clock, so they never skew — which is
        // exactly why only web-origin sends flicker. Gating on identity instead
        // of raw timestamps kills it regardless of skew direction.
        if (sidebarNewestUuid
                && (this.chatView?.messages || []).some(m => m.uuid === sidebarNewestUuid)) {
            return;
        }
        const threadNewestTs = (this.chatView?.messages || [])
                .reduce((mx, m) => Math.max(mx, m.timestamp || 0), 0);
        if (!(sidebarNewestTs > threadNewestTs) || this._openChatSyncing) return;
        const last = this._lastReconciledSidebar;
        if (last && last.uuid === conv.uuid && sidebarNewestTs <= last.ts) return;
        this._lastReconciledSidebar = { uuid: conv.uuid, ts: sidebarNewestTs };
        this.openConversation(conv, true);
    }

    // Ack-ring: step the live contiguous cursor over any of our OWN seqs
    // (disclosed via seqAdvance) sitting immediately after it — the phone never
    // delivers them to us, so without this the cursor would stall on a self-send
    // and every later frame would look like a gap. Consumed entries are dropped.
    _advanceLiveContigOverOwned() {
        if (!this._ownSeqs || this._ownSeqs.size === 0) return;
        while (this._ownSeqs.has((this._liveContigSeq || 0) + 1)) {
            this._liveContigSeq = (this._liveContigSeq || 0) + 1;
            this._ownSeqs.delete(this._liveContigSeq);
        }
    }

    // Ack-ring: debounce a live gap-fill so a burst of gap-detections (and benign
    // frame reorders, which self-close within the window) coalesce into one
    // targeted catchUp.
    _scheduleLiveGapFill() {
        if (!this._seqAdvanceCapable) return;
        if (this._liveGapFillTimer || this._liveGapFillInFlight) return;
        this._liveGapFillTimer = setTimeout(() => {
            this._liveGapFillTimer = null;
            this._liveGapFill();
        }, 400);
    }

    // Ack-ring: re-request the missing range from the phone's seq-ring via a
    // targeted catchUp. Replayed events arrive as normal pushes, dedupe in the
    // store, and advance _liveContigSeq through the hole. It NEVER disconnects on
    // a gap (a false positive there would be a self-inflicted reconnect storm);
    // a hard per-minute cap defends against a mis-firing detector.
    async _liveGapFill() {
        if (this._liveGapFillInFlight) return;
        if (this._connState !== 'connected' || !this.protocol) return;
        if (this._liveContigSeq == null) return;
        const now = Date.now();
        this._liveGapTimes = (this._liveGapTimes || []).filter((t) => now - t < 60000);
        if (this._liveGapTimes.length >= 6) return; // storm guard -> defer to next reconnect
        this._liveGapTimes.push(now);
        this._liveGapFillInFlight = true;
        try {
            const resp = await this.protocol.catchUp(this._liveContigSeq);
            if (resp?.catchUpTooOld) {
                // Ring evicted the missing events. Re-baseline the live cursor to
                // null so the NEXT live frame re-adopts a fresh contiguous base
                // (advanceSeq: `if (_liveContigSeq == null) = data.seq`, same as the
                // reconnect reset). WITHOUT this the cursor stayed stuck below
                // currentSeq for the whole session, so every later MUC frame read
                // as a gap and re-armed this catchUp -> openConversation(force)
                // (markRead + sync + contactInfo) loop indefinitely. Then do ONE
                // bounded reconcile of the open chat — never a disconnect.
                this._liveContigSeq = null;
                const conv = this.state.currentConversation;
                if (conv) this.openConversation(conv, true);
            }
            try { await this._durableWriteChain; } catch {}
            // Successful (non-tooOld) catchUp: the replay drained every DELIVERABLE
            // event, so snap the cursor to currentSeq AFTER the durable-write
            // barrier. Anything still below it is an excluded self-send (our own
            // message the phone withholds + discloses via a lossy seqAdvance) that a
            // targeted catchUp can NEVER fill — leaving it stuck would loop forever.
            // Mirrors _catchUpFromSeq's currentSeq adoption; Math.max guards a live
            // frame that advanced the cursor past currentSeq during the await.
            if (!resp?.catchUpTooOld && typeof resp?.currentSeq === 'number') {
                this._liveContigSeq = Math.max(this._liveContigSeq || 0, resp.currentSeq);
            }
        } catch {}
        this._liveGapFillInFlight = false;
    }

    async _catchUpFromSeq() {
        if (!this.protocol || !this._lastSeq) return false;
        try {
            const resp = await this.protocol.catchUp(this._lastSeq);
            if (resp?.catchUpTooOld) return false;
            if (typeof resp?.currentSeq === 'number') {
                this._lastSeq = resp.currentSeq;
                // The replay applied its message events through the async
                // _durableWriteChain (fire-and-forget in _handleRealtimeMessage).
                // Wait for that tail to flush BEFORE advancing the persisted
                // cursor — otherwise a reload landing in the flush window resumes
                // past a not-yet-stored message and loses it. Non-open chats
                // don't self-heal via the open-conversation reconcile, so this is
                // exactly the "non-open chat stays a message short" symptom.
                try { await this._durableWriteChain; } catch {}
                if (resp.currentSeq > (this._persistedSeq || 0)) {
                    this._persistedSeq = resp.currentSeq;
                    try { localStorage.setItem('companion-lastSeq', String(resp.currentSeq)); } catch {}
                }
            }
            return true;
        } catch {
            return false;
        }
    }

    /**
     * Decide whether the phone's inline replay left us genuinely caught up.
     * Returns true (skip delta sync) only when we can trust the replay was
     * complete; false routes the reconnect path into a full delta sync.
     */
    async _resolveInlineReplay() {
        // Ring overflowed (typed catchUpTooOld push) — must delta sync.
        if (this._inlineReplayTooOld) return false;
        // Old phone without the sentinel capability: trust the replay as before.
        if (!this._inlineReplaySentinel) return true;
        // New phone: wait for the inlineReplayDone sentinel and verify our
        // cursor actually reached the seq it covered.
        return this._awaitInlineReplayDone();
    }

    /**
     * Await the inlineReplayDone sentinel (or catchUpTooOld, which wakes the
     * same resolver). Resolves true only if our cursor reached the seq the
     * replay covered — a silent mid-replay frame loss leaves _lastSeq short of
     * upToSeq, and a true mid-stream death sends nothing, so we time out. Both
     * resolve false -> the caller delta-syncs instead of trusting the replay.
     */
    _awaitInlineReplayDone(timeoutMs = 8000) {
        // Use the CONTIGUOUS cursor, not raw _lastSeq: if an interior frame was
        // dropped mid-replay but a later one arrived, _lastSeq would re-advance
        // past the gap and falsely pass. The contiguous cursor stalls at the gap.
        const verdict = () => !this._inlineReplayTooOld
                && this._inlineReplayDoneSeq != null
                && (this._inlineReplayContigSeq || 0) >= this._inlineReplayDoneSeq;
        // Sentinel may already have arrived (replay drained before we got here).
        if (this._inlineReplayDoneSeq != null || this._inlineReplayTooOld) {
            return Promise.resolve(verdict());
        }
        return new Promise((resolve) => {
            const timer = setTimeout(() => {
                this._inlineReplayDoneResolve = null;
                resolve(false); // sentinel never arrived — replay was cut short
            }, timeoutMs);
            this._inlineReplayDoneResolve = () => {
                clearTimeout(timer);
                this._inlineReplayDoneResolve = null;
                resolve(verdict());
            };
        });
    }

    /**
     * Batched avatar fetch. In relay mode every per-hash WS roundtrip
     * carries its own encrypt + send overhead on the phone's reader thread;
     * collapsing them into a single request is the difference between a
     * group chat's avatars appearing instantly vs. trickling in over
     * several seconds.
     */
    async _fetchAvatarsBatch(hashes) {
        if (!hashes || hashes.length === 0) return {};
        if (!this.protocol) return {};
        try {
            const res = await this.protocol.requestAvatars(hashes);
            return res;
        } catch (e) {
            return {};
        }
    }

    /** Fetches an avatar blob by content hash from the phone. */
    async _fetchAvatarBlob(hash) {
        if (!hash) return null;
        // LAN fast path — direct HTTP from the phone's /avatar/ endpoint.
        // Skipped in relay mode because the page's origin is the webserver,
        // which has no /avatar/ route to the phone; the GET would just 404
        // every avatar miss before falling through to the WS path.
        if (!this._buildConnectionInfo().relayMode) {
            try {
                const sid = this.state.get ? this.state.get('sessionId') : this.state.sessionId;
                const params = new URLSearchParams({ sid: sid || '' });
                const resp = await fetch(`/avatar/${hash}?${params}`);
                if (resp.ok) {
                    return await resp.blob();
                }
            } catch (e) {}
        }
        try {
            if (this.protocol) {
                const blob = await this.protocol.requestAvatar(hash);
                return blob;
            }
        } catch (e) {}
        return null;
    }

    async _doDeltaSync() {
        try {
            const lastKnown = await this.cache.getLastKnownTimestamps();
            const wasFirstConnect = !lastKnown || Object.keys(lastKnown).length === 0;
            // Ride the sig-delta machinery: with our per-row sigs the phone
            // returns only changed conversation rows + removed[] instead of
            // the full list (and skips the per-row avatar work for unchanged
            // rows). Empty sigs (fresh pair) → full list as before.
            const data = await this.protocol.syncDelta(lastKnown, this._convSigs);
            if (!data) return false;
            const stampNow = Date.now();
            // The phone's per-conv starter cap. On a fresh first connect a conv
            // whose delta returned FEWER than the cap holds its whole history
            // (complete) — opening it can paint instantly; one that hit the cap is
            // a truncated big-chat starter and must wait for the full fetch.
            const cap = data.perConvLimit || 20;
            const stamped = new Set();
            // Collect the durable writes so we can await them before returning:
            // callers snap the persisted seq cursor forward the moment this
            // resolves, and that must not outrun the on-disk message writes.
            const writes = [];
            if (data.messages) {
                for (const [convUuid, msgs] of Object.entries(data.messages)) {
                    if (!Array.isArray(msgs) || msgs.length === 0) continue;
                    for (const msg of msgs) {
                        this.store.addMessage(convUuid, msg);
                    }
                    writes.push(this.cache.storeMessages(convUuid, msgs).catch(() => {}));
                    // The delta delivered this conv's newest messages into the
                    // cache (a ≤cap starter on first connect, or the incremental
                    // tail otherwise). Opening the chat always does its own
                    // authoritative fetch now, so this is just cache seeding —
                    // plus a `complete` hint so a whole small-chat history can be
                    // painted instantly (returned < cap) while a truncated big-chat
                    // starter waits for the fetch.
                    this.store.setMeta(convUuid, {
                        fullLoad: true,
                        fetchedAt: stampNow,
                        complete: wasFirstConnect && msgs.length < cap,
                    });
                    stamped.add(convUuid);
                }
            }
            // Phone includes the full conversation list in the delta payload —
            // apply it directly so callers don't need a separate fetchConversations().
            if (Array.isArray(data.conversations)) {
                // Convs the delta returned NO new messages for are ALSO current:
                // we asked "anything newer than lastKnown.msgTs?" and the phone said
                // no, so our cached tail IS the latest. Stamp them too so the prefetch
                // skips them — WITHOUT this, the common cold starts (page reload /
                // re-pair with cache intact, i.e. wasFirstConnect === false) re-fetch
                // all top-10 tails serially even though the cache is already current.
                // Skip only a genuinely-uncached conv (no lastKnown entry on a non-
                // first connect) so its tail is still fetched once.
                // With a sigDelta reply, unchanged rows are ABSENT from
                // data.conversations — walk our own lastKnown keys (the
                // request's scope) minus removed rows instead.
                const removedSet = new Set(data.removed || []);
                const currentUuids = data.sigDelta
                        ? Object.keys(lastKnown || {}).filter(u => !removedSet.has(u))
                        : data.conversations.filter(c => c && c.uuid).map(c => c.uuid);
                for (const uuid of currentUuids) {
                    if (stamped.has(uuid)) continue;
                    if (!wasFirstConnect && !(lastKnown && (uuid in lastKnown))) continue;
                    // On a CAPPED cold sync the phone skipped starters for the long
                    // tail, so "absent from delta messages" no longer means "empty
                    // conversation". Leave those unstamped so openConversation does
                    // its authoritative fetch (the top-N chats got starters and are
                    // already stamped above; prefetch covers them too).
                    if (wasFirstConnect && data.coldStarterCapped) continue;
                    // First connect + no delta messages = an empty conv → nothing
                    // older to load, so it's complete (paints instantly = nothing).
                    this.store.setMeta(uuid,
                            { fullLoad: true, fetchedAt: stampNow, complete: wasFirstConnect });
                }
                // Stamps are now in place — let _applyConversationsPayload run the
                // top-N prefetch (gated on this flag), so it skips the convs the
                // delta already covered instead of re-fetching their tails serially.
                this._deltaStampsReady = true;
                if (data.sigDelta) this._applyConversationsDelta(data);
                else this._applyConversationsPayload(data.conversations);
            }
            // Barrier: the caller advances/persists the seq cursor as soon as
            // this returns true, so every delta message must be durably stored
            // first or a reload in the flush window drops it.
            try { await Promise.all(writes); } catch {}
            return true;
        } catch (e) {
            console.warn('Delta sync failed:', e);
            return false;
        }
    }

    async loadConversations() {
        // A queued _convUpdateTimer / reconnect tick can fire after _destroySession
        // has nulled the protocol (sign-out, session teardown). Bail quietly rather
        // than throwing "this.protocol is null".
        if (!this.protocol) return;
        if (!this._convSigs) this._convSigs = {};
        // forceFull (structural: account enable/disable) omits knownSigs -> full
        // pull -> full-replace path (which prunes). Otherwise send our per-conv
        // sigs for a delta reply.
        const forceFull = this._forceFullConvRefresh;
        this._forceFullConvRefresh = false;
        try {
            const data = await this.protocol.fetchConversations(forceFull ? null : this._convSigs);
            if (data && data.sigDelta) this._applyConversationsDelta(data);
            else this._applyConversationsPayload(data.conversations || []);
        } catch (err) {
            // Silently handle timeouts — don't spam console on background refreshes
            if (!err?.message?.includes('timeout')) {
                console.warn('Failed to load conversations:', err);
            }
            try {
                const cached = await this.cache.getConversations();
                if (cached.length > 0) this.convList.update(cached);
            } catch {}
        }
    }

    /**
     * Single TRAILING-edge debounce for every push-driven conversation-list
     * refresh (message / conversationUpdate / accountStatus / storyUpdate). On a
     * phone (re)connect the device emits a burst of these as each account + MUC
     * hydrates; previously they fanned out across THREE independent timers plus
     * one immediate call, firing ~9 full `fetchConversations` rebuilds that
     * serialize on the phone's single sync thread — the cold-start "syncing"
     * storm. Funnelling them through one trailing debounce collapses the whole
     * burst into a single refresh once it settles (the delta already painted the
     * authoritative list, so a coalesced catch-up is all that's needed).
     */
    _scheduleConversationsRefresh() {
        this._convRefreshWanted = true;
        // While a refresh is already running, don't arm a timer — the in-flight
        // one re-arms on completion. Caps it at ONE fetchConversations in flight,
        // so the phone's single sync thread never gets a pile-up.
        if (this._convRefreshInFlight) return;
        // The phone emits a `conversationUpdate` (a payload-less "re-fetch the
        // whole list" signal) per conversation change. During MAM catch-up these
        // trickle in ~4-6s apart for ~45s, each forcing a full list rebuild on
        // the phone's single sync thread. A long 6s TRAILING window bridges that
        // spacing so the whole catch-up collapses to ~1-2 reconciles — the
        // real-time content is already shown by the optimistic message updates,
        // so the authoritative lag is invisible. A 12s max-wait guarantees a
        // genuinely continuous stream still reconciles instead of starving.
        // The phone now suppresses the conversationUpdate storm at the source
        // during MAM catch-up (XmppConnectionService.relayConversationUpdateTo
        // Companion), so the web only needs a normal short coalescing window for
        // steady-state bursts. A 5s max-wait still bounds a continuous stream.
        const now = Date.now();
        if (!this._convRefreshWindowStart) this._convRefreshWindowStart = now;
        const delay = (now - this._convRefreshWindowStart) >= 5000 ? 0 : 1500;
        if (this._convRefreshTimer) clearTimeout(this._convRefreshTimer);
        this._convRefreshTimer = setTimeout(() => this._runConvRefresh(), delay);
    }

    async _runConvRefresh() {
        this._convRefreshTimer = null;
        if (this._convRefreshInFlight || !this._convRefreshWanted) return;
        this._convRefreshWanted = false;
        this._convRefreshWindowStart = 0;
        this._convRefreshInFlight = true;
        try { await this.loadConversations(); } catch {}
        finally {
            this._convRefreshInFlight = false;
            // More pushes landed while we were fetching → one more, debounced.
            if (this._convRefreshWanted && !this._convRefreshTimer) {
                this._convRefreshWindowStart = Date.now();
                this._convRefreshTimer = setTimeout(() => this._runConvRefresh(), 1500);
            }
        }
    }

    // Apply a per-row conversation delta by MERGING the changed rows + dropping
    // the removed uuids into a copy of the current list, then reusing the full
    // _applyConversationsPayload path. The reuse is deliberate: it inherits the
    // grace passes, memberAvatarHashes carry-over, current-conversation sync,
    // cache prune, _convSigs reseed, AND the empty-list guard (which safely
    // no-ops a transient phone-glitch delta that would otherwise mass-remove
    // rows and purge the cache). So there is no bespoke removal/patch logic to
    // get wrong.
    _applyConversationsDelta(data) {
        const changed = data.conversations || [];
        const removed = data.removed || [];
        if (changed.length === 0 && removed.length === 0) return; // nothing changed — true no-op
        const rm = new Set(removed);
        const byUuid = new Map();
        for (const c of (this.state.conversations || [])) {
            if (!rm.has(c.uuid)) byUuid.set(c.uuid, c); // keep unchanged, drop removed
        }
        for (const row of changed) byUuid.set(row.uuid, row); // upsert changed (fresh phone row)
        this._applyConversationsPayload([...byUuid.values()]);
    }

    _applyConversationsPayload(rawConversations) {
        try {
            const conversations = rawConversations
                .filter(c => !this._recentlyArchived.has(c.uuid));
            // Guard: a transient empty/partial sync payload (phone still
            // hydrating its conversation list during its own reconnect)
            // must not wipe an already-painted list — that's the
            // refresh flicker where the sidebar blanks to the chat-empty
            // panel for a beat before the next full payload repaints.
            // A genuinely-empty account paints empty from cache anyway,
            // so ignoring this here regresses nothing.
            if (conversations.length === 0
                    && (this.state.conversations || []).length > 0) {
                return;
            }
            // Mark-read grace (ALL chats): a payload the phone built before it
            // processed our markRead can carry a stale unread>0 for a chat we
            // just marked read — which would resurrect its row badge AND the tab
            // counter for a beat. Suppress it until the phone genuinely confirms
            // unread=0 (then the grace marker retires) or the 5s window lapses.
            // Reads the RAW payload unread and only retires on a real 0 — forcing
            // it to 0 ourselves must NOT retire the marker, otherwise the next
            // stale payload slips through (the gray→back→gone flicker).
            if (this._pendingMarkRead && this._pendingMarkRead.size > 0) {
                for (const c of conversations) {
                    if (!this._pendingMarkRead.has(c.uuid)) continue;
                    const payloadUnread = c.unread || 0;
                    if (payloadUnread === 0) {
                        this._pendingMarkRead.delete(c.uuid);            // phone confirmed
                    } else if (Date.now() - this._pendingMarkRead.get(c.uuid) < 5000) {
                        c.unread = 0;                                    // stale; suppress, keep grace
                    } else {
                        this._pendingMarkRead.delete(c.uuid);           // window lapsed; accept
                    }
                }
            }
            // Sync current conversation with fresh data
            const currentConv = this.state.currentConversation;
            if (currentConv) {
                const c = conversations.find(c => c.uuid === currentConv.uuid);
                if (!c) {
                    if (currentConv._confirmedInList) {
                        this.store.removeConv(currentConv.uuid);
                        this.cache.clearConversation(currentConv.uuid);
                        const details = document.getElementById('contact-details');
                        if (details && details.style.display !== 'none') {
                            this.hideContactDetails();
                        }
                        this.showConversationList();
                    }
                } else if (c) {
                    currentConv._confirmedInList = true;
                    // Only zero the unread when the user is actually
                    // looking — otherwise messages that arrive while
                    // the window is blurred (chat open but user is in
                    // another app) silently lose their notification
                    // count on the next conversation refresh. The
                    // refocus handler clears the badge when the user
                    // returns to the tab. (The mark-read grace for chats
                    // we explicitly marked read — current one included —
                    // is handled by the cross-conv pass above.)
                    if (this._tabFocused) {
                        // A resync payload can carry unread>0 for the OPEN,
                        // focused chat: messages that arrived during a gap
                        // the ring didn't cover, so no live push ever ran the
                        // normal markRead path. Don't just hide the badge
                        // locally — tell the phone, or its notification and
                        // every other session's badge stay stuck until the
                        // chat is reopened.
                        if ((c.unread || 0) > 0 && !this._pendingMarkRead?.has(c.uuid)) {
                            this._markRead(c.uuid);
                        }
                        c.unread = 0;
                    }
                    // Keep current conversation in sync with list data
                    const pnc = this._pendingNameChange;
                    if (pnc && pnc.uuid === c.uuid && Date.now() < pnc.until) {
                        c.name = pnc.name; // preserve optimistic name
                    }
                    currentConv.name = c.name;
                    currentConv.avatar = c.avatar;
                    currentConv.muted = c.muted;
                    currentConv.pinned = c.pinned;
                    currentConv.encryption = c.encryption;
                    // Encryption changed → let the reconcile function repaint the placeholder.
                    this._refreshComposeBar();
                    if (c.canInvite !== undefined) currentConv.canInvite = c.canInvite;
                    currentConv.online = c.online || false;
                    currentConv.hasStory = c.hasStory || false;
                    currentConv.storyUnviewed = c.storyUnviewed || false;
                    currentConv.storyViewOnce = c.storyViewOnce || false;
                    // Disappearing-messages timer can change from either side
                    // (we changed it, or the peer did) — keep the header chip live.
                    if (currentConv.ephemeralTimer !== c.ephemeralTimer) {
                        currentConv.ephemeralTimer = c.ephemeralTimer || 0;
                        this._refreshEphemeralChip();
                    }
                    currentConv.historyFloor = c.historyFloor || 0;
                    currentConv.hideEncryptedNotForThisDevice =
                            !!c.hideEncryptedNotForThisDevice;
                    currentConv.lastMessage = c.lastMessage;
                    // The list payload can carry a message newer than anything in
                    // the OPEN thread — one that arrived while we were disconnected
                    // and so came back only via this resync, never as a live push.
                    // The thread won't pull it on its own, leaving the sidebar
                    // ahead of the chat window (the message visible in the chat-row
                    // subtitle but missing from the open chat for a long time).
                    // Reconcile the thread when it's behind — openConversation does
                    // stale-while-revalidate so the painted messages stay put and
                    // the missing tail is fetched + merged in.
                    // The payload's entry uses lastMessage for the newest ts.
                    this._reconcileOpenThreadIfBehind(
                            currentConv, c.lastMessage?.timestamp || 0,
                            c.lastMessage?.uuid);
                    // Update chat header
                    const headerName = document.getElementById('chat-header-name-text');
                    const headerAvatar = document.getElementById('chat-toolbar-avatar');
                    const name = c.name || c.jid;
                    if (headerName) headerName.textContent = name;
                    if (headerAvatar) {
                        // NB: #chat-toolbar-avatar is a SHARED element reused across
                        // conversations — data-avatar-hash MUST be reset on every
                        // render (set in the hash branch, cleared otherwise) or the
                        // global onAvatarReady swap could repaint a prior chat's photo.
                        if (c.avatar) {
                            headerAvatar.removeAttribute('data-avatar-hash');
                            headerAvatar.textContent = '';
                            headerAvatar.style.background = `url(${avatarDataUrl(c.avatar)}) center/cover`;
                        } else if (c.avatarHash) {
                            const u = this.avatarCache && this.avatarCache.getSync(c.avatarHash);
                            headerAvatar.dataset.avatarHash = c.avatarHash;
                            if (u) {
                                headerAvatar.textContent = '';
                                headerAvatar.style.background = `url(${u}) center/cover`;
                            } else {
                                headerAvatar.textContent = name.charAt(0).toUpperCase();
                                headerAvatar.style.background = avatarColor(convColorKey(c));
                                if (this.avatarCache) this.avatarCache.get(c.avatarHash);
                            }
                        } else {
                            headerAvatar.removeAttribute('data-avatar-hash');
                            headerAvatar.textContent = name.charAt(0).toUpperCase();
                            headerAvatar.style.background = avatarColor(convColorKey(c));
                        }
                        // Sync story ring on header avatar
                        headerAvatar.classList.remove('story-ring-avatar', 'story-unviewed', 'story-viewed', 'story-view-once');
                        if (c.hasStory) {
                            headerAvatar.classList.add('story-ring-avatar');
                            if (c.storyViewOnce) {
                                headerAvatar.classList.add('story-view-once');
                            } else {
                                headerAvatar.classList.add(c.storyUnviewed ? 'story-unviewed' : 'story-viewed');
                            }
                        }
                    }
                }
            }
            // Re-apply local drafts (server doesn't know about them)
            if (this._drafts) {
                for (const c of conversations) {
                    if (this._drafts[c.uuid]) c.draft = this._drafts[c.uuid];
                }
            }
            // Preserve memberAvatarHashes across conv-list refreshes — the
            // conv-list payload doesn't carry them (they're built from the
            // message senders + occupants on the fetchMessages / mucUpdate
            // responses), so a naive overwrite would wipe the sender→hash map
            // that lets a re-render paint group avatars without a roundtrip.
            const prev = this.state.conversations || [];
            const prevByUuid = new Map(prev.map(c => [c.uuid, c]));
            for (const c of conversations) {
                if (c.memberAvatarHashes) continue;
                const prevC = prevByUuid.get(c.uuid);
                if (prevC?.memberAvatarHashes) c.memberAvatarHashes = prevC.memberAvatarHashes;
            }
            // Order grace: a payload the phone built before processing a message
            // we already applied optimistically carries an older lastMessage/
            // sortTime for that chat — which would yank the row back down the
            // list (the order flicker). Keep our optimistic lastMessage/sortTime
            // until the phone's payload is at least as new, or the 5s window
            // lapses. Mirrors the mark-read grace.
            if (this._pendingOrderBump && this._pendingOrderBump.size > 0) {
                for (const c of conversations) {
                    const bump = this._pendingOrderBump.get(c.uuid);
                    if (!bump) continue;
                    const payloadTs = c.lastMessage?.timestamp || c.sortTime || 0;
                    if (payloadTs >= bump.ts) {
                        this._pendingOrderBump.delete(c.uuid);          // phone caught up
                    } else if (Date.now() - bump.at < 5000) {
                        const prevC = prevByUuid.get(c.uuid);
                        c.sortTime = bump.ts;                            // keep it at the top
                        if (prevC?.lastMessage) c.lastMessage = prevC.lastMessage;
                    } else {
                        this._pendingOrderBump.delete(c.uuid);          // window lapsed
                    }
                }
            }
            // Seed the per-room caches (invite + participation) from the authoritative list
            // so the kebab's "Invite contact" and the compose gate paint INSTANTLY on open —
            // no per-open query round-trip. Persisted + refreshed live via mucUpdate.
            const ciMap = this._canInviteMap();
            const partMap = this._mucPartMap();
            const modMap = this._canModerateVoiceMap();
            let ciDirty = false, partDirty = false, modDirty = false;
            for (const c of conversations) {
                if (c.mode !== 1) continue;
                if (typeof c.canInvite === 'boolean' && ciMap[c.uuid] !== c.canInvite) {
                    ciMap[c.uuid] = c.canInvite; ciDirty = true;
                }
                if (typeof c.mucParticipating === 'boolean' && partMap[c.uuid] !== c.mucParticipating) {
                    partMap[c.uuid] = c.mucParticipating; partDirty = true;
                }
                if (typeof c.canModerateVoice === 'boolean' && modMap[c.uuid] !== c.canModerateVoice) {
                    modMap[c.uuid] = c.canModerateVoice; modDirty = true;
                }
            }
            if (ciDirty) { try { localStorage.setItem('canInvite', JSON.stringify(ciMap)); } catch {} }
            if (partDirty) { try { localStorage.setItem('mucParticipating', JSON.stringify(partMap)); } catch {} }
            if (modDirty) { try { localStorage.setItem('canModerateVoice', JSON.stringify(modMap)); } catch {} }
            this.state.set('conversations', conversations);
            // Reseed the per-conv signature map from the authoritative list so the
            // next warm pull can diff. Runs on every full apply — cold, reconnect
            // (_doDeltaSync), AND the delta merge — so _convSigs never drifts.
            this._convSigs = {};
            for (const c of conversations) {
                if (c && c.uuid && c.sig != null) this._convSigs[c.uuid] = c.sig;
            }
            // Re-stamp live typing state onto the freshly-rebuilt objects so an
            // in-progress "typing…" preview isn't wiped by this reload.
            this._applyTypingToConversations();
            this.convList.update(this.state.conversations);
            // Authoritative full list → REPLACE the cache (prune stale rows like a
            // disabled account's chats) instead of put-only, which left them to
            // flash back on the next reload.
            this.cache.replaceConversations(this.state.conversations).catch(() => {});
            this._syncTitleUnreadCount();
            // Only warm the top-N chats once the initial delta has applied its
            // fullLoad/fetchedAt stamps. A push-driven loadConversations whose
            // response races ahead of the delta would otherwise kick the prefetch
            // while every conv is still unstamped — firing 10 serial tail fetches
            // that the delta's stamps were meant to suppress (the cold-start storm).
            if (this._deltaStampsReady) this._kickOffRecentChatPrefetch();
        } catch (e) {
            console.warn('Failed to apply conversations payload:', e);
        }
    }

    /** Paints a div-based avatar for roster / story / details rows. Inline
     *  base64 wins (legacy payloads + the phone's hashing-failed fallback);
     *  else avatarHash resolves through the content-addressed AvatarCache
     *  (memory → IndexedDB → fetchAvatar/LAN), showing the letter tile until
     *  the blob lands. The .isConnected guard keeps a late resolution off a
     *  node the caller has since rebuilt. Blob URLs are never revoked
     *  mid-session (CSS background, no onerror self-heal). */
    _paintAvatar(el, entity, letter, colorKey) {
        if (entity?.avatar) {
            el.textContent = '';
            el.style.background = `url(${avatarDataUrl(entity.avatar)}) center/cover no-repeat`;
            return;
        }
        const paintLetter = () => {
            el.textContent = (letter || '?').charAt(0).toUpperCase();
            el.style.background = avatarColor(colorKey || letter || '?');
        };
        const hash = entity?.avatarHash;
        if (hash && this.avatarCache) {
            const cached = this.avatarCache.getSync(hash);
            if (cached) {
                el.textContent = '';
                el.style.background = `url(${cached}) center/cover no-repeat`;
                return;
            }
            paintLetter();
            this.avatarCache.get(hash).then(url => {
                if (!url || !el.isConnected) return;
                el.textContent = '';
                el.style.background = `url(${url}) center/cover no-repeat`;
            }).catch(() => {});
            return;
        }
        paintLetter();
    }

    /** Own-avatar hash we already hold for this account (persisted in the
     *  per-account ownInfo blob) — sent with fetchMessages so the phone can
     *  skip re-uploading the identical ~10KB base64 in every response. */
    _knownOwnAvatarHash(acct) {
        if (!acct) return undefined;
        try {
            const own = JSON.parse(localStorage.getItem('ownInfo_' + acct) || '{}');
            return (own.avatarHash && own.avatar) ? own.avatarHash : undefined;
        } catch { return undefined; }
    }

    async openConversation(conv, force) {
        if (!this.chatView) return;
        // Guard: an in-progress voice recording would be lost when switching
        // chats. Ask the user to confirm before discarding it.
        const recState = this._mediaRecorder?.state;
        if ((recState === 'recording' || recState === 'paused')
                && this.state.currentConversation?.uuid !== conv?.uuid) {
            this._confirm(
                'You have a voice recording in progress. Switching chats will discard it. Continue?',
                () => {
                    this._cancelRecording();
                    this.openConversation(conv, force);
                });
            return;
        }
        // Clear previous conversation's status message (DND/entity time)
        this.chatView.clearStatusMessage();
        // Exit selection mode when switching conversations
        if (this.chatView._selectionMode) {
            this.chatView.exitSelectionMode();
        }
        // Reply / edit / private-message state is per-conversation — clear
        // it when navigating to a different chat so the reply preview bar
        // (and the corresponding _replyTo / _editingMsg / _privateMessageTo
        // closures the send path reads) don't carry over. The compose
        // input itself isn't touched here; openConversation restores the
        // new chat's own draft a few lines down.
        if (this.state.currentConversation?.uuid !== conv?.uuid) {
            this._replyTo = null;
            this._editingMsg = null;
            this._editDraft = null;
            this._clearPrivateMessageMode();
            const replyPreview = document.getElementById('reply-preview');
            if (replyPreview) replyPreview.style.display = 'none';
        }
        // Recompute the upload bar/status visibility for the chat we're
        // about to show — entries belonging to other conversations stay
        // tracked but are hidden until the user comes back.
        if (this._uploadsInFlight && this._uploadsInFlight.size > 0) {
            this._refreshUploadStatus(conv.uuid);
        }
        if (!force && this.state.currentConversation?.uuid === conv.uuid
            && document.getElementById('chat-view')?.style.display !== 'none') return;
        // Tear down media fetches from the conversation we're leaving so the
        // phone stops streaming chunks the user will never see. The new
        // conversation triggers fresh fetches via _fetchMediaInline when its
        // messages render.
        this._cancelInflightMedia();
        // Abort any in-flight operations from the previous conversation
        const openId = ++this._openConvId;
        // Kick the message-cache read NOW so the header/toolbar setup below
        // overlaps the IndexedDB latency instead of preceding it — the pane
        // otherwise shows bare wallpaper (no spinner either) for the whole
        // read on every chat switch. Awaited at the instant-paint site.
        const cachedMsgsPromise = this.cache.getMessages(conv.uuid);
        cachedMsgsPromise.catch(() => {}); // bail-out paths never await it
        this._resetUnreadCount();
        // Save draft from current conversation before switching
        this._saveDraft();
        // Save current conversation's messages before switching
        this._saveToMemCache();
        // Clear any pending media retries from previous conversation
        if (this._mediaRetries) {
            for (const id of Object.keys(this._mediaRetries)) {
                clearInterval(this._mediaRetries[id]);
            }
            this._mediaRetries = {};
        }
        // Close any open panels and clear stale banners
        document.getElementById('contact-details').style.display = 'none';
        document.getElementById('contact-picker').style.display = 'none';
        const bannerReset = document.getElementById('chat-banner');
        if (bannerReset) bannerReset.style.display = 'none';
        document.getElementById('chat-empty').style.display = 'none';
        document.getElementById('emoji-picker').style.display = 'none';
        this._closeEmojiPicker();
        // Stash the unread count so chatView.setMessages can drop an
        // "Unread messages" divider above the first unread and scroll
        // it to the top of the viewport — matches Android's behaviour
        // of opening a busy chat at the read frontier instead of the
        // bottom. Set BEFORE zeroing conv.unread so the value isn't lost.
        if (this.chatView) {
            this.chatView._initialUnread = conv.unread || 0;
        }
        conv.unread = 0;
        // Opening the chat clears its voice-request list badge + notifications
        // (the in-chat badge/dialog now shows them) — mirrors Android.
        if (conv._voiceRequestsUnseen) conv._voiceRequestsUnseen = false;
        this._clearVoiceRequestNotifications(conv.uuid);
        this.state.set('currentConversation', conv);
        // Invite + participation come from the conversation-list payload (seeded into the
        // per-room caches) and live mucUpdate pushes — no per-open round-trip. Paint instantly:
        // the kebab reads conv.canInvite (from the cache), the compose bar reads the seeded
        // participation cache.
        if (conv.mode === 1) {
            const cachedInvite = this._canInviteMap()[conv.uuid];
            if (typeof cachedInvite === 'boolean') conv.canInvite = cachedInvite;
        }
        this._refreshComposeBar();
        this.store.setActiveConv(conv.uuid);
        localStorage.setItem('lastConvUuid', conv.uuid);
        this._updateAccountOfflineBanner();
        // Highlight in sidebar by UUID (not name — names can collide across accounts)
        document.querySelectorAll('.conversation-item.active')
            .forEach(a => a.classList.remove('active'));
        const matchEl = document.querySelector(`.conversation-item[data-uuid="${conv.uuid}"]`);
        if (matchEl) matchEl.classList.add('active');
        // Blob URLs are intentionally kept — revoking breaks images when
        // switching back. Browser GC handles memory; blobs backed by IndexedDB.
        // Track active conversation for sidebar highlight
        if (this.convList) this.convList.activeUuid = conv.uuid;
        this.chatView.setConversation(conv);
        // Seed _memberAvatars from the conv row's persisted hashes (if the
        // server has shipped them at least once for this chat). Must run
        // AFTER setConversation — that method clears _memberAvatars as part
        // of its reset, which would otherwise wipe what we just seeded and
        // leave the group rendering initials until the fresh fetchMessages
        // roundtrip returned the hash map again.
        this.chatView._memberAvatars = conv.memberAvatarHashes || null;
        if (conv.memberAvatarHashes && this.avatarCache) {
            this.avatarCache.prefetch(Object.values(conv.memberAvatarHashes));
        }

        // Re-render conversation list to clear badge immediately
        if (this.state.conversations) {
            const c = this.state.conversations.find(c => c.uuid === conv.uuid);
            if (c) c.unread = 0;
            this.convList.update(this.state.conversations);
        }

        // Set toolbar
        const name = conv.name || conv.jid;
        document.getElementById('chat-header-name-text').textContent = name;
        // Reset the voice-requests badge for the newly opened chat; fetchContactInfo /
        // mucUpdate will re-show it if this is a moderated group with pending requests.
        if (this._voiceDialog && this._voiceDialog.uuid !== conv.uuid) this._voiceDialog.close();
        this._updateVoiceRequestsUI(conv);
        // Populate subtitle + dot from the last subtitle the phone sent us
        // for this chat. Phone is the single source of truth — we never
        // synthesise the text locally. Re-opens within the freshness-gate
        // window (no new fetchMessages) still paint correctly.
        const cachedMeta = this.store.getMeta(conv.uuid) || {};
        this._setHeaderSubtitle(conv, cachedMeta.subtitle || '');
        const initialDot = document.getElementById('chat-toolbar-presence-dot');
        if (initialDot) {
            const dotClsMap = { CHAT: 'online', ONLINE: 'online', AWAY: 'away', XA: 'xa', DND: 'dnd' };
            const cls = dotClsMap[(cachedMeta.presence || '').toUpperCase()];
            if (cls && conv.mode === 0) {
                initialDot.className = 'presence-dot ' + cls;
                initialDot.style.display = '';
            } else {
                initialDot.style.display = 'none';
            }
        }
        const avatarEl = document.getElementById('chat-toolbar-avatar');
        // Shared element: reset data-avatar-hash on every render (see the other
        // header render site) so a prior chat's hash can't repaint over this one.
        if (conv.avatar) {
            avatarEl.removeAttribute('data-avatar-hash');
            avatarEl.textContent = '';
            avatarEl.style.background = `url(${avatarDataUrl(conv.avatar)}) center/cover`;
        } else if (conv.avatarHash) {
            const u = this.avatarCache && this.avatarCache.getSync(conv.avatarHash);
            avatarEl.dataset.avatarHash = conv.avatarHash;
            if (u) {
                avatarEl.textContent = '';
                avatarEl.style.background = `url(${u}) center/cover`;
            } else {
                avatarEl.textContent = name.charAt(0).toUpperCase();
                avatarEl.style.background = avatarColor(convColorKey(conv));
                if (this.avatarCache) this.avatarCache.get(conv.avatarHash);
            }
        } else {
            avatarEl.removeAttribute('data-avatar-hash');
            avatarEl.textContent = name.charAt(0).toUpperCase();
            avatarEl.style.background = avatarColor(convColorKey(conv));
        }
        // Story ring on header avatar
        avatarEl.classList.remove('story-ring-avatar', 'story-unviewed', 'story-viewed', 'story-view-once');
        if (conv.hasStory) {
            avatarEl.classList.add('story-ring-avatar');
            if (conv.storyViewOnce) {
                avatarEl.classList.add('story-view-once');
            } else {
                avatarEl.classList.add(conv.storyUnviewed ? 'story-unviewed' : 'story-viewed');
            }
        }

        this._refreshEphemeralChip();
        this._showView('chat-view');
        const composeInput = document.querySelector('.compose-input');
        if (composeInput) {
            // Compose enabled/placeholder is owned by _refreshComposeBar (called below).
            // Restore draft for this conversation
            const draft = this._drafts?.[conv.uuid] || '';
            composeInput.value = draft;
            composeInput.style.height = 'auto';
            if (draft) composeInput.style.height = Math.min(composeInput.scrollHeight, 120) + 'px';
            // Clear "Draft:" label from sidebar — text is now in the input
            if (draft && this._drafts) {
                delete this._drafts[conv.uuid];
                if (this.state.conversations) {
                    const c = this.state.conversations.find(c => c.uuid === conv.uuid);
                    if (c) c.draft = null;
                    this.convList?.update(this.state.conversations);
                }
            }
            composeInput.focus();
        }
        this._updateSendMicBtn();

        // Handle active call visibility when switching chats. Gate on
        // _callConversationUuid (set at call start) rather than _callManager
        // (created after the ICE-server fetch, which can take seconds) —
        // otherwise switching chats during the "Discovering devices" phase
        // leaves the call-active panel painted on top of the new chat.
        if (this._callConversationUuid) {
            const isCallerChat = this._callConversationUuid === conv.uuid;
            if (isCallerChat) {
                // Switching back to caller's chat — restore full call view
                this._restoreCallView();
                return; // don't load messages, call view takes over
            } else {
                // Switching away from caller — hide call view, show messages
                document.getElementById('call-active').style.display = 'none';
                document.getElementById('messages').style.display = '';
                document.querySelector('.compose')?.style.setProperty('display', '');
                document.getElementById('call-msg-btn').style.display = 'none';
                // Show PiP for video calls — _callManager may not exist yet
                // during the pre-Discovering phase; the optional chain
                // makes that a clean no-op until the call is set up.
                if (this._callManager?.isVideo) this._showPip();
            }
        }

        // Show call buttons for 1:1 chats only — and hide them when the
        // user has flipped "Disable voice and video calls" for this contact
        // (state mirrored from Android via rosterChanged).
        const isDirectChat = conv.mode === 0;
        const callsBlocked = !!conv.disableCalls;
        document.getElementById('call-audio-btn').style.display =
                (isDirectChat && !callsBlocked) ? '' : 'none';
        document.getElementById('call-video-btn').style.display =
                (isDirectChat && !callsBlocked) ? '' : 'none';
        // Update ongoing call indicator if in a call
        if (this._callManager) {
            this._updateCallToolbarButtons();
        }

        // Mark conversation as read on the phone — only if it actually had unread
        // at open (captured above before it's zeroed). Opening an already-read
        // chat otherwise sends a redundant markRead frame (+ a possible phone-side
        // conversationUpdate echo) every time. Mirrors the refocus/markAllRead gating.
        if ((this.chatView?._initialUnread || 0) > 0) {
            this._markRead(conv.uuid);
        }

        // Show sync icon while loading. Track this open's id on the icon so
        // stale completions can't re-hide an icon that a newer open re-shown,
        // and arm a hard timeout so it can never spin forever if a callback
        // path forgets to hide it.
        const chatSyncIcon = document.getElementById('chat-sync-icon');
        chatSyncIcon.dataset.openId = String(openId);
        chatSyncIcon.style.display = 'inline-flex';
        // True while this chat's initial load/reconcile is still in flight. The
        // edit path checks it so an edit can't land on a not-yet-settled list
        // (e.g. right after a page reload, before the recent tail arrives).
        this._openChatSyncing = true;
        if (this._chatSyncIconTimer) clearTimeout(this._chatSyncIconTimer);
        this._chatSyncIconTimer = setTimeout(() => {
            // 35s — past _sendEncryptedRequest's 30s timeout. If we're here the
            // fetch already rejected and the catch block hid the icon; this is
            // a belt-and-braces guard for any path that forgot to.
            if (chatSyncIcon.dataset.openId === String(openId)) {
                chatSyncIcon.style.display = 'none';
                this._openChatSyncing = false;
            }
        }, 35000);
        const hideSyncIcon = () => {
            if (chatSyncIcon.dataset.openId !== String(openId)) return;
            chatSyncIcon.style.display = 'none';
            this._openChatSyncing = false;
            if (this._chatSyncIconTimer) {
                clearTimeout(this._chatSyncIconTimer);
                this._chatSyncIconTimer = null;
            }
        };

        // ── Single instant paint from the durable IndexedDB cache; ONE
        // authoritative fetch follows below. A chat is ≤50 messages, so the old
        // memCache fast-path + IDB-union + freshness-gate dance isn't needed — and
        // that multi-path merge is where messages went missing. Paint the cache so
        // the chat isn't blank, then always fetch the phone's tail and render it.
        const loadingEl = document.getElementById('msg-loading');
        let showedCached = false;

        // Apply cached own avatar/name for this account (keyed by account JID)
        const acctKey = conv.account || '';
        const cachedOwn = acctKey ? JSON.parse(localStorage.getItem('ownInfo_' + acctKey) || '{}') : {};
        if (cachedOwn.avatar) this.chatView.ownAvatar = cachedOwn.avatar;
        if (cachedOwn.name) this.chatView.ownName = cachedOwn.name;
        // Cached member-avatar hashes → instant group avatars before the fetch.
        // (cachedMeta is already declared earlier in this method.)
        if (cachedMeta.memberAvatars) {
            this.chatView._memberAvatars = cachedMeta.memberAvatars;
            if (this.avatarCache) this.avatarCache.prefetch(Object.values(cachedMeta.memberAvatars));
        }

        // Instant paint from IndexedDB (stale-while-revalidate); the fetch below
        // is the source of truth and overwrites this with the phone's tail.
        try {
            const cached = this._filterByFloor(await cachedMsgsPromise, conv);
            if (this._openConvId !== openId) { hideSyncIcon(); return; }
            // Paint an instant preview when the cache is a FULL window (>= the 50
            // we fetch) OR known-complete (the whole history — a small chat, or a
            // chat a real fetch already pulled) OR a partial starter big enough
            // to plausibly fill the viewport whose unread divider — if any —
            // lands inside the cached window. The view renders pinned to the
            // bottom, so the authoritative fetch below fills older rows ABOVE
            // the fold invisibly; the "20-then-filling" visual the old gate
            // avoided only manifests when the fill grows visible content. A
            // short starter, or one whose divider would sit outside it, still
            // waits for the full fetch.
            const partialOk = cached && cached.length >= 12
                    && (conv.unread || 0) <= cached.length;
            if (cached && cached.length > 0
                    && (cached.length >= 50 || cachedMeta.complete || partialOk)
                    && this.state.currentConversation?.uuid === conv.uuid) {
                // Carry authoritative one-time flags from any live pushes onto the
                // cached copies so a one-time note doesn't flash as a normal player.
                const storeMap = new Map(this.store.getMessages(conv.uuid).map(m => [m.uuid, m]));
                for (const m of cached) {
                    const s = storeMap.get(m.uuid);
                    if (s) {
                        if (s.viewOnce !== undefined) m.viewOnce = s.viewOnce;
                        if (s.viewOnceSpent !== undefined) m.viewOnceSpent = s.viewOnceSpent;
                    }
                }
                await this._prewarmMediaBlobs(cached);
                this.chatView.setMessages(cached);
                if (loadingEl) loadingEl.style.display = 'none';
                this._fetchMediaForMessages(cached, { historical: true });
                showedCached = true;
            }
        } catch {}

        if (!showedCached && loadingEl) loadingEl.style.display = 'flex';

        // Paint the MUC error banner from the conv-list state immediately — the
        // phone ships mucError + mucErrorAction alongside the chat-item subtitle.
        if (conv.mode === 1 && conv.mucError) {
            this._applyMucBanner(conv, conv.mucError, conv.mucErrorAction);
        }

        // Bridge not fully up yet (pairing / first sync / reconnect handshake):
        // DON'T fire the authoritative fetch. The phone is busy building the
        // initial sync and won't answer a concurrent fetchMessages within the
        // 30s timeout — that's the "Failed to load messages: Request timeout"
        // logged on every fresh QR pair. This open is reached during 'syncing'
        // via the delta-sync reconcile (_reconcileOpenThreadIfBehind), the
        // reconnect reconcile, or a tap during the splash — all before we reach
        // 'connected'. Defer: the instant cache paint above already shows what we
        // have; flag the conv so the reconcile in _transitionConnState('connected')
        // re-opens it (fetching for real) the instant the sync completes.
        if (this._connState !== 'connected') {
            this._openConvNeedsReconcile = conv.uuid;
            if (!showedCached && loadingEl) loadingEl.style.display = 'none';
            hideSyncIcon();
            return;
        }

        // ── ONE authoritative fetch: the phone's latest tail (≤50 messages) is
        // the source of truth. No freshness gate / deltaOnly — exactly one fetch
        // per open, which then fully replaces what was painted above.
        try {
            // Tail etag: only when the cached tail is PAINTED — an unchanged
            // reply carries no messages, so an unpainted pane must get the
            // full payload.
            const data = await this.protocol.fetchMessages(
                    conv.uuid, null, 50, this._knownOwnAvatarHash(conv.account),
                    showedCached ? this.store.getMeta(conv.uuid)?.tailSig : undefined);
            if (this._openConvId !== openId) { hideSyncIcon(); return; }
            if (loadingEl) loadingEl.style.display = 'none';
            hideSyncIcon();
            // Authoritative tail just landed — clear any pending reconcile so the
            // on-connect safety net (_transitionConnState) doesn't re-fetch.
            if (this._openConvNeedsReconcile === conv.uuid) {
                this._openConvNeedsReconcile = null;
            }
            if (this.state.currentConversation?.uuid !== conv.uuid) return;
            const freshMessages = data.messages || [];
            // Deferred re-render flag: member-avatar hashes arriving for a
            // cache-painted list fold into the single merge rebuild below.
            let needsHashRerender = false;
            // Set load-more flag from server (matches Android's showLoadMoreMessages)
            if (this.chatView) this.chatView._showLoadMore = !!data.showLoadMore;
            // Store own info and avatars (persist per account for page refresh)
            if (data.ownAvatar) {
                this._ownAvatar = data.ownAvatar;
            } else if (data.ownAvatarHash && cachedOwn.avatar
                    && cachedOwn.avatarHash === data.ownAvatarHash) {
                // Hash-only reply (payload-level 304): our persisted copy is
                // current — reuse it.
                this._ownAvatar = cachedOwn.avatar;
            }
            if (data.ownName) this._ownName = data.ownName;
            if (conv.account && (data.ownAvatar || data.ownName)) {
                localStorage.setItem('ownInfo_' + conv.account, JSON.stringify({
                    avatar: this._ownAvatar, name: this._ownName,
                    avatarHash: data.ownAvatarHash || cachedOwn.avatarHash
                }));
            }
            // Store MUC capabilities BEFORE rendering messages (needed for read markers)
            if (data.canInvite !== undefined) this._setCanInvite(conv, data.canInvite);
            if (data.allowPm !== undefined) conv.allowPm = data.allowPm;
            if (data.isGroupChat !== undefined) conv.isGroupChat = data.isGroupChat;
            if (data.stableId !== undefined) conv.stableId = data.stableId;
            if (data.moderation !== undefined) conv.moderation = data.moderation;
            // Server-info dialog (XEP-0313 / XEP-0421 availability).
            if (data.mamSupport !== undefined) conv.mamSupport = data.mamSupport;
            if (data.occupantId !== undefined) conv.occupantId = data.occupantId;
            if (data.selfRanksModerator !== undefined)
                conv.selfRanksModerator = data.selfRanksModerator;
            if (data.omemoSupported !== undefined) conv.omemoSupported = data.omemoSupported;
            if (data.onlineNicks) conv.onlineNicks = new Set(data.onlineNicks);
            if (data.hasSpamReporting !== undefined) conv.hasSpamReporting = data.hasSpamReporting;
            // Persist stranger / blocked state so per-message context menus
            // (e.g. "Report and Block") can gate visibility correctly. Both
            // collapse to false when the Android side omits the flag.
            conv.isStranger = !!data.isStranger;
            conv.blocked = !!data.blocked;
            if (this.chatView) {
                this.chatView.ownAvatar = this._ownAvatar;
                this.chatView.ownName = this._ownName;
                const hadAvatars = !!this.chatView._memberAvatars;
                // Server now sends memberAvatarHashes (nick → sha1); bytes
                // are fetched lazily via AvatarCache over HTTP.
                const hashes = data.memberAvatarHashes || data.memberAvatars;
                if (hashes) {
                    this.chatView._memberAvatars = hashes;
                    // Persist the sender→hash map onto the conv row so a
                    // reload before the next fetchMessages doesn't lose it.
                    conv.memberAvatarHashes = hashes;
                    // Also propagate to the conv-list entry by uuid — when
                    // loadConversations runs and rebuilds state.conversations
                    // with new server-side objects, our `conv` reference is
                    // no longer in the list (state.currentConversation still
                    // points to the old one). Without this, the next
                    // _applyConversationsPayload merge can't preserve the
                    // hashes and the very next storeConversations call wipes
                    // them from IDB.
                    const stateConv = (this.state.conversations || [])
                        .find(c => c.uuid === conv.uuid);
                    if (stateConv && stateConv !== conv) {
                        stateConv.memberAvatarHashes = hashes;
                    }
                    this.cache.storeConversations([conv]).catch(() => {});
                    // Prefetch all member avatars in the background
                    if (this.avatarCache) {
                        this.avatarCache.prefetch(Object.values(hashes));
                    }
                }
                // Member-avatar hashes just arrived for a cache-painted list —
                // a re-render is needed, but DEFER it into the single merge
                // rebuild below (this used to be an extra full teardown ~0.5s
                // after the cache paint: the visible "shake").
                if (!hadAvatars && hashes && showedCached && this.chatView.messages.length > 0) {
                    needsHashRerender = true;
                }
            }
            if (showedCached && this.chatView.messages.length > 0) {
                // Merge: keep all older cached messages, append any new ones from server
                const existingUuids = new Set(this.chatView.messages.map(m => m.uuid));
                const newMsgs = freshMessages.filter(m => !existingUuids.has(m.uuid));
                // Update statuses of existing messages (delivery receipts, edits)
                const freshMap = new Map(freshMessages.map(m => [m.uuid, m]));
                let viewOnceChanged = false;
                for (const m of this.chatView.messages) {
                    const fresh = freshMap.get(m.uuid);
                    if (fresh) {
                        // Monotonic status: a reconcile fetch's snapshot can be
                        // OLDER than a live read-receipt that already advanced this
                        // sent bubble (2 SEND → 7 RECEIVED → 8 DISPLAYED arrive
                        // out-of-band via type:'status' pushes). Only let the fetch
                        // ADVANCE the status, never demote it — except FAILED (3),
                        // which must always win. Otherwise blue read-ticks revert
                        // to a plain check on the next reconcile.
                        if (fresh.status !== undefined
                                && (fresh.status === 3
                                        || fresh.status >= (m.status ?? 0))) {
                            m.status = fresh.status;
                        }
                        if (fresh.body !== undefined) m.body = fresh.body;
                        if (fresh.reactions) m.reactions = fresh.reactions;
                        if (fresh.edited) m.edited = fresh.edited;
                        if (fresh.deleted) m.deleted = fresh.deleted;
                        // Don't wipe a populated readBy with a null echo (a fetch
                        // that simply didn't re-send it) — mirrors the realtime
                        // path, which only sets readBy when present.
                        if (fresh.readBy) m.readBy = fresh.readBy;
                        // Sync file availability from server
                        if (fresh.fileAvailable !== undefined) m.fileAvailable = fresh.fileAvailable;
                        if (fresh.needsDownload !== undefined) m.needsDownload = fresh.needsDownload;
                        if (fresh.fileSize && !m.fileSize) m.fileSize = fresh.fileSize;
                        if (fresh.fileType && !m.fileType) m.fileType = fresh.fileType;
                        if (fresh.thumbnail && !m.thumbnail) m.thumbnail = fresh.thumbnail;
                        if (fresh.thumbWidth && !m.thumbWidth) m.thumbWidth = fresh.thumbWidth;
                        if (fresh.thumbHeight && !m.thumbHeight) m.thumbHeight = fresh.thumbHeight;
                        // One-time flags are authoritative from the phone. A stale
                        // cached viewOnce=false otherwise keeps a one-time note
                        // rendered as a normal player (e.g. a sent voice note) until
                        // a full reload — sync them and surgically rebuild THIS
                        // bubble (the in-place patcher can't morph a normal voice
                        // player into the "tap to listen" button).
                        if ((fresh.viewOnce !== undefined && !!fresh.viewOnce !== !!m.viewOnce)
                                || (fresh.viewOnceSpent !== undefined
                                        && !!fresh.viewOnceSpent !== !!m.viewOnceSpent)) {
                            if (fresh.viewOnce !== undefined) m.viewOnce = !!fresh.viewOnce;
                            if (fresh.viewOnceSpent !== undefined) m.viewOnceSpent = !!fresh.viewOnceSpent;
                            viewOnceChanged = true;
                            if (this.chatView) this.chatView.replaceMessage(m.uuid, m);
                        }
                    }
                }
                // Windowed deletion reconcile: a message hard-deleted on the
                // phone while our gap exceeded the seq-ring never got its
                // messageRemoved event — the cached copy would ghost forever
                // (and re-persist below). Inside the authoritative window
                // [oldest fresh .. newest fresh], any cached uuid absent from
                // this fetch is gone on the phone: drop it (store event also
                // removes the DOM row + IDB copy). Never drop our own pending
                // optimistic sends, or messages outside the window (older
                // history / live pushes racing this fetch).
                if (!data.unchanged && freshMessages.length > 0) {
                    let floor = Infinity, ceil = 0;
                    for (const m of freshMessages) {
                        const t = m.timestamp || 0;
                        if (t && t < floor) floor = t;
                        if (t > ceil) ceil = t;
                    }
                    const victims = this.chatView.messages.filter(m => {
                        const t = m.timestamp || 0;
                        if (t < floor || t > ceil) return false;
                        if (freshMap.has(m.uuid)) return false;
                        if (typeof m.uuid === 'string'
                                && (m.uuid.startsWith('local-') || m.uuid.startsWith('failed-'))) {
                            return false;
                        }
                        if (m.status === 1 || m.status === 5) return false; // pending own send
                        return true;
                    });
                    for (const v of victims) {
                        try { this.store.removeMessage(conv.uuid, v.uuid); } catch {}
                    }
                }
                let appendedInPlace = false;
                if (newMsgs.length > 0) {
                    // Prewarm cache for any new image messages whose blobs
                    // were already pulled by an earlier session.
                    await this._prewarmMediaBlobs(newMsgs);
                    const lastRendered =
                            this.chatView.messages[this.chatView.messages.length - 1];
                    const allNewer = lastRendered && newMsgs.every(m =>
                            (m.timestamp || 0) > (lastRendered.timestamp || 0));
                    if (allNewer && !viewOnceChanged && !needsHashRerender) {
                        // Common live-chat case: the fetch found only a newer
                        // tail — append each bubble in place (targeted DOM
                        // append, dedup inside) instead of the full teardown
                        // that shook the chat and restarted media on every
                        // reconnect reconcile.
                        newMsgs.sort((a, b) => (a.timestamp || 0) - (b.timestamp || 0));
                        for (const m of newMsgs) this.chatView.appendMessage(m);
                        appendedInPlace = true;
                    } else {
                        // Merge into the array sorted by timestamp.
                        for (const m of newMsgs) this.chatView.messages.push(m);
                        this.chatView.messages.sort(
                                (a, b) => (a.timestamp || 0) - (b.timestamp || 0));
                    }
                    this._fetchMediaForMessages(newMsgs, { historical: true });
                }
                // Re-render after the merge so corrected STRUCTURAL fields
                // on existing messages — above all a one-time note's viewOnce flag
                // synced from the phone (see above) — are reflected. The in-place
                // patcher can't morph a normal voice player into the "tap to
                // listen" button, so without this the bubble stays stale (a
                // normal player) until the user switches chats and back. The
                // deferred member-avatar re-render folds in here too — at most
                // ONE rebuild per open now.
                if ((newMsgs.length > 0 && !appendedInPlace) || viewOnceChanged
                        || needsHashRerender) {
                    this.chatView.setMessages(this.chatView.messages);
                }
                this.chatView.refreshReadMarkers();
                this._saveToMemCache();
                // Store ALL messages (cached + new), not just server's response
                try { await this.cache.storeMessages(conv.uuid, this.chatView.messages); } catch {}
            } else {
                // Merge any messages received via push during fetch
                const storeMessages = this._filterByFloor(this.store.getMessages(conv.uuid), conv) || [];
                const freshUuids = new Set(freshMessages.map(m => m.uuid));
                const pushMessages = storeMessages.filter(m => !freshUuids.has(m.uuid));
                const allMessages = [...freshMessages, ...pushMessages]
                    .sort((a, b) => (a.timestamp || 0) - (b.timestamp || 0));
                // Prewarm cache so any image with bytes already in IDB
                // paints at full resolution from the first frame.
                await this._prewarmMediaBlobs(allMessages);
                this.chatView.setMessages(allMessages);
                try { await this.cache.storeMessages(conv.uuid, allMessages); } catch {}
                this._fetchMediaForMessages(freshMessages, { historical: true });
            }
            // Authoritative subtitle from the phone — render verbatim.
            // Phone omits the field when it has no usable value yet (e.g.
            // public channel whose MUC roster hasn't loaded). Skip the
            // write in that case so we don't blank a previously-good value.
            const metaPatch = {
                presence: data.presence,
                online: data.online,
                lastActivity: data.lastActivity,
                // The authoritative tail just landed and was merged + cached. If
                // the phone says there are no older messages, this cache is now the
                // COMPLETE history → next open paints it instantly regardless of
                // count (covers small chats and reopens within the session).
                fullLoad: true,
                fetchedAt: Date.now(),
                complete: !data.showLoadMore
            };
            if (data.subtitle !== undefined && data.subtitle !== null) {
                this._setHeaderSubtitle(conv, data.subtitle);
                metaPatch.subtitle = data.subtitle;
            }
            // Tail etag for the next fetch of this chat. Written on full
            // replies AND unchanged ones (same sig either way).
            if (data.tailSig) metaPatch.tailSig = data.tailSig;
            this.store.setMeta(conv.uuid, metaPatch);
            // Update toolbar avatar presence dot
            const toolbarDot = document.getElementById('chat-toolbar-presence-dot');
            if (toolbarDot) {
                const dotClsMap = { CHAT: 'online', ONLINE: 'online', AWAY: 'away', XA: 'xa', DND: 'dnd' };
                const dotCls = dotClsMap[(data.presence || '').toUpperCase()];
                if (dotCls && conv.mode === 0) {
                    toolbarDot.className = 'presence-dot ' + dotCls;
                    toolbarDot.style.display = '';
                } else {
                    toolbarDot.style.display = 'none';
                }
            }
            // DND / entity time warnings (matching Android behavior)
            if (conv.mode === 0 && this.chatView) {
                const msgs = this.chatView.messages;
                const lastMsg = msgs.length > 0 ? msgs[msgs.length - 1] : null;
                const noRecent = !lastMsg || (Date.now() - (lastMsg.timestamp || 0)) > 12 * 60 * 1000;
                const clockIcon = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z"/></svg>';
                const dndIcon = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm5 11H7v-2h10v2z"/></svg>';
                if (data.presence === 'DND' && noRecent) {
                    this.chatView.appendStatusMessage('Contact is in do not disturb mode', dndIcon);
                } else if (data.entityTimeNight && data.entityTimeDifferentZone && noRecent) {
                    const offset = data.entityTimeOffset || 0;
                    const contactTime = new Date(Date.now() + (offset * 1000));
                    const h = contactTime.getUTCHours().toString().padStart(2, '0');
                    const m = contactTime.getUTCMinutes().toString().padStart(2, '0');
                    const name = conv.name || conv.jid;
                    this.chatView.appendStatusMessage(`It's ${h}:${m} for ${name}`, clockIcon);
                }
            }

            // Fetch MUC members for @ mention autocomplete + accurate member count.
            // Toolbar subtitle mirrors Android (ConversationsActivity.setTitleAndSubtitle):
            // private/non-anon groups show no subtitle, public channels show
            // "N participants".
            if (conv.mode === 1 && this.chatView) {
                let lastCount = 0;
                const fetchMucInfo = (retries) => {
                    this.protocol.fetchContactInfo(conv.uuid).then(info => {
                        if (this.state.currentConversation?.uuid !== conv.uuid) return;
                        // Voice-request state (moderator badge/dialog) + refresh the gate caches.
                        if (info) {
                            conv._voiceRequests = info.voiceRequests || [];
                            if (typeof info.canModerateVoice === 'boolean') {
                                this._setCanModerateVoice(conv.uuid, info.canModerateVoice);
                            }
                            if (typeof info.canInvite === 'boolean') this._setCanInvite(conv, info.canInvite);
                            this._updateVoiceRequestsUI(conv);
                        }
                        if (Array.isArray(info?.members)) {
                            // Single version-guarded store — drops this payload if
                            // a newer one (higher mucRev) already landed, so a
                            // member's role can't regress to a stale value.
                            this._setMucMembers(conv.uuid, info.members, info.mucRev);
                        }
                        // Our own nick in this group, used to bold @mentions of
                        // us (matches Android). Re-render once if it just became
                        // known so already-painted messages pick up the bolding.
                        if (info?.nick && this.chatView
                                && this.chatView._mucSelfNick !== info.nick) {
                            this.chatView._mucSelfNick = info.nick;
                            // Bold @mentions of us IN PLACE on the rendered DOM
                            // — a full _rerender() here wiped/rebuilt every row
                            // and shook the chat on every open of a group you're
                            // mentioned in.
                            this.chatView._applyNickHighlightInPlace?.();
                        }
                        const count = info?.memberCount || 0;
                        if (info && info.subtitle !== undefined && info.subtitle !== null) {
                            this._setHeaderSubtitle(conv, info.subtitle);
                            this.store.setMeta(conv.uuid, { subtitle: info.subtitle });
                        }
                        // Keep retrying only while the count is still growing or too low —
                        // matters for the public-channel subtitle. (Participation now comes
                        // from the dedicated query, not this fetch.)
                        if (!info?.isPrivateAndNonAnonymous
                                && retries > 0 && (count <= 1 || count > lastCount)) {
                            lastCount = count;
                            setTimeout(() => fetchMucInfo(retries - 1), 2000);
                        }
                    }).catch(() => {});
                };
                fetchMucInfo(5);
            }

            // NOTE: deliberately do NOT seed participation from the chat-open response here.
            // That response can be served from the phone's freshness cache, so on a quick
            // re-open it can replay a STALE pre-change value (e.g. a pre-grant "not
            // participating") and wrongly re-block the composer for a moment. The
            // conversation-list payload (every connect/delta) + live mucUpdate keep the
            // participation cache current; both are authoritative and never stale-cached.

            // Banners: account state, contact state, MUC errors
            const bannerEl = document.getElementById('chat-banner');
            if (this._applyMucBanner(conv, data.mucError, data.mucErrorAction)) {
                // MUC banner shown — skip the other-state branches below.
            } else if (data.accountDisabled) {
                bannerEl.innerHTML = '<span>You have disabled this account</span>';
                bannerEl.style.display = 'flex';
            } else if (data.accountOnline === false && !data.mucError) {
                bannerEl.innerHTML = '<span>Account is not connected</span>';
                bannerEl.style.display = 'flex';
            } else if (data.blocked) {
                bannerEl.innerHTML = '';
                const text = document.createElement('span');
                text.textContent = 'This contact is blocked.';
                const btn = document.createElement('button');
                btn.className = 'chat-banner-btn';
                btn.textContent = 'Unblock';
                btn.onclick = () => {
                    this.protocol.unblockContact(conv.uuid);
                    bannerEl.style.display = 'none';
                };
                bannerEl.appendChild(text);
                bannerEl.appendChild(btn);
                bannerEl.style.display = 'flex';
            } else if (data.subscriptionPending && !data.inRoster) {
                // Not in roster but they added us — match Android's "Contact added you"
                bannerEl.innerHTML = '';
                const text = document.createElement('span');
                text.textContent = 'Contact added you to contact list';
                const btn = document.createElement('button');
                btn.className = 'chat-banner-btn';
                btn.textContent = 'Add back';
                btn.onclick = () => {
                    this.protocol.addContact(conv.uuid);
                    bannerEl.style.display = 'none';
                };
                bannerEl.appendChild(text);
                bannerEl.appendChild(btn);
                bannerEl.style.display = 'flex';
            } else if (data.subscriptionPending) {
                // In roster but pending subscription
                bannerEl.innerHTML = '';
                const text = document.createElement('span');
                text.textContent = 'Contact asks for presence subscription';
                const allowBtn = document.createElement('button');
                allowBtn.className = 'chat-banner-btn';
                allowBtn.textContent = 'Allow';
                allowBtn.onclick = () => {
                    this.protocol.updateContact(conv.uuid, 'subscription', 'allow');
                    bannerEl.style.display = 'none';
                };
                // Deny — sends <presence type="unsubscribed"> via the
                // sendPresence:false branch in CompanionManager.handleUpdateContact.
                const denyBtn = document.createElement('button');
                denyBtn.className = 'chat-banner-btn';
                denyBtn.textContent = 'Deny';
                denyBtn.onclick = () => {
                    this.protocol.updateContact(conv.uuid, 'sendPresence', 'false');
                    bannerEl.style.display = 'none';
                };
                bannerEl.appendChild(text);
                bannerEl.appendChild(allowBtn);
                bannerEl.appendChild(denyBtn);
                bannerEl.style.display = 'flex';
            } else if (data.isStranger && (data.messages?.length ?? 0) > 0) {
                // Android gates the stranger banner on countMessages()!=0 in
                // addition to isWithStranger(); empty conversations (e.g. the
                // user just opened a new chat to a JID they haven't messaged)
                // get no banner. The `data.blocked` branch above already
                // handles the !isBlocked gate.
                bannerEl.innerHTML = '';
                const text = document.createElement('span');
                text.textContent = 'Received message from stranger';
                const btn = document.createElement('button');
                btn.className = 'chat-banner-btn';
                btn.textContent = 'Block';
                btn.onclick = () => {
                    this._showBlockContactDialog(conv, {
                        isStranger: true,
                        hasSpamReporting: !!data.hasSpamReporting,
                        onBlocked: () => {
                            bannerEl.style.display = 'none';
                            this.showConversationList();
                        },
                    });
                };
                bannerEl.appendChild(text);
                bannerEl.appendChild(btn);
                bannerEl.style.display = 'flex';
            } else if (bannerEl) {
                bannerEl.style.display = 'none';
            }

        } catch (err) {
            if (loadingEl) loadingEl.style.display = 'none';
            hideSyncIcon();
            if (this._openConvId !== openId) return; // stale — user switched away
            console.error('Failed to load messages:', err);
            // Socket-down failure: the cache fallback below paints nothing on a
            // fresh link (cache wiped / never populated), leaving a blank chat.
            // Remember this conv so _transitionConnState re-runs the ordered
            // backfill the moment we're connected again — the phone is the source
            // of truth and openConversation merges its tail in by timestamp.
            if (!this.connection?.connected || /disconnect/i.test(err?.message || '')) {
                this._openConvNeedsReconcile = conv.uuid;
            }
            const cached = await this.cache.getMessages(conv.uuid);
            if (this._openConvId !== openId) return;
            if (this.state.currentConversation?.uuid !== conv.uuid) return;
            if (cached.length > 0) this.chatView.setMessages(cached);
        }
    }

    _saveDraft() {
        const conv = this.state.currentConversation;
        if (!conv) return;
        if (!this._drafts) this._drafts = {};
        const input = document.querySelector('.compose-input');
        const text = input?.value?.trim() || '';
        if (text) {
            this._drafts[conv.uuid] = input.value;
        } else {
            delete this._drafts[conv.uuid];
        }
        // Update conversation list to show/hide draft preview
        if (this.state.conversations) {
            const c = this.state.conversations.find(c => c.uuid === conv.uuid);
            if (c) c.draft = text || null;
            this.convList?.update(this.state.conversations);
        }
    }

    /**
     * Renders the chat-banner from MUC state. Called from both loadMessages
     * (initial chat-open) and the live mucUpdate push (so a kick/ban appears
     * immediately AND clears on rejoin without forcing the user to re-open
     * the chat). Returns true if it set an MUC banner — loadMessages uses
     * that as a gate to skip its other-state branches (account offline,
     * blocked, etc.) so they don't clobber the MUC banner.
     *
     * The banner element is tagged via dataset.kind so the clear path only
     * hides MUC-set banners; non-MUC banners (subscription, blocked, …) are
     * left alone for their own owners to manage.
     */
    _applyMucBanner(conv, mucError, mucErrorAction) {
        const bannerEl = document.getElementById('chat-banner');
        if (!bannerEl || !conv) return false;
        if (mucError === 'NON_ANONYMOUS') {
            bannerEl.innerHTML = '';
            const text = document.createElement('span');
            text.textContent = 'This channel will make your XMPP address public.';
            const btn = document.createElement('button');
            btn.className = 'chat-banner-btn';
            btn.textContent = 'Join';
            btn.onclick = () => {
                this.protocol.acceptNonAnonymous(conv.uuid);
                bannerEl.innerHTML = '<div class="spinner"></div><span>Joining…</span>';
                // Only re-open if the user is still parked on this chat.
                // If they switched to another conversation while waiting, do
                // not yank them back when the join completes.
                setTimeout(() => {
                    if (this.state.currentConversation?.uuid === conv.uuid) {
                        this.openConversation(conv, true);
                    }
                }, 3000);
            };
            bannerEl.appendChild(text);
            bannerEl.appendChild(btn);
            bannerEl.dataset.kind = 'muc-non-anonymous';
            bannerEl.style.display = 'flex';
            return true;
        }
        const messages = {
            'KICKED': 'You have been kicked from this group chat',
            'BANNED': 'You are banned from this group chat',
            'MEMBERS_ONLY': 'This group chat is members only',
            'SHUTDOWN': 'The group chat was shut down',
            'DESTROYED': 'This group chat has been destroyed',
            'UNKNOWN': 'You are no longer in this group chat',
            'TECHNICAL_PROBLEMS': 'You left this group chat due to technical reasons',
            'NICK_IN_USE': 'Nickname is already in use',
            'PASSWORD_REQUIRED': 'Group chat requires password',
            'RESOURCE_CONSTRAINT': 'Resource constraint',
            'NO_RESPONSE': 'Server not responding',
            'SERVER_NOT_FOUND': 'Server not found',
            'REMOTE_SERVER_TIMEOUT': 'Remote server timeout',
            'INVALID_NICK': 'Invalid nickname'
        };
        if (mucError && messages[mucError]) {
            bannerEl.innerHTML = '';
            const text = document.createElement('span');
            text.textContent = messages[mucError];
            bannerEl.appendChild(text);
            const action = mucErrorAction || 'tryAgain';
            if (action !== 'none') {
                const btn = document.createElement('button');
                btn.className = 'chat-banner-btn';
                btn.textContent = action === 'leave' ? 'Leave'
                        : action === 'join' ? 'Join'
                        : action === 'enterPassword' ? 'Enter password'
                        : action === 'edit' ? 'Edit'
                        : 'Try again';
                btn.onclick = () => {
                    if (action === 'leave') {
                        this._archiveAndRemove(conv);
                        this.showConversationList();
                    } else if (action === 'enterPassword') {
                        // Password-protected group: prompt, then retry join
                        // with the password attached. Cancel keeps the
                        // banner intact so the user can try again later.
                        this._prompt('Password for this group', '', (password) => {
                            if (!password) return;
                            this.protocol.joinMuc(conv.uuid, password);
                            bannerEl.innerHTML = '<div class="spinner"></div><span>Joining…</span>';
                            setTimeout(() => {
                                if (this.state.currentConversation?.uuid === conv.uuid) {
                                    this.openConversation(conv, true);
                                }
                            }, 3000);
                        });
                    } else if (action === 'edit') {
                        // Nickname recovery. NICK_IN_USE prefills the current
                        // nick (likely a small tweak); INVALID_NICK skips the
                        // prefill because re-submitting the rejected nick
                        // would just fail again.
                        const isInvalid = mucError === 'INVALID_NICK';
                        const label = isInvalid
                                ? 'Your nickname is invalid — choose a new one'
                                : 'Choose a nickname';
                        const submit = (currentNick, newNick) => {
                            if (!newNick || newNick === currentNick) return;
                            this.protocol.changeNick(conv.uuid, newNick);
                            bannerEl.innerHTML = '<div class="spinner"></div><span>Rejoining…</span>';
                            setTimeout(() => {
                                if (this.state.currentConversation?.uuid === conv.uuid) {
                                    this.openConversation(conv, true);
                                }
                            }, 3000);
                        };
                        this.protocol.fetchContactInfo(conv.uuid).then(info => {
                            const currentNick = info?.nick || conv.name || '';
                            const defaultValue = isInvalid ? '' : currentNick;
                            this._prompt(label, defaultValue, (newNick) => submit(currentNick, newNick));
                        }).catch(() => {
                            const defaultValue = isInvalid ? '' : (conv.name || '');
                            this._prompt(label, defaultValue, (newNick) => submit(conv.name || '', newNick));
                        });
                    } else {
                        this.protocol.joinMuc(conv.uuid);
                        bannerEl.innerHTML = '<div class="spinner"></div><span>Rejoining…</span>';
                        // Stay where the user is — if they wandered off to
                        // another chat while waiting, don't snap them back.
                        setTimeout(() => {
                            if (this.state.currentConversation?.uuid === conv.uuid) {
                                this.openConversation(conv, true);
                            }
                        }, 3000);
                    }
                };
                bannerEl.appendChild(btn);
            }
            bannerEl.dataset.kind = 'muc-error';
            bannerEl.style.display = 'flex';
            return true;
        }
        // No MUC error — clear ONLY if the visible banner is one we set.
        if (bannerEl.dataset.kind && bannerEl.dataset.kind.startsWith('muc-')) {
            bannerEl.style.display = 'none';
            bannerEl.dataset.kind = '';
            bannerEl.innerHTML = '';
        }
        return false;
    }

    _loadDrafts() {
        try {
            const saved = localStorage.getItem('drafts');
            if (saved) this._drafts = JSON.parse(saved);
        } catch {}
        if (!this._drafts) this._drafts = {};
    }

    _saveToMemCache() {
        const conv = this.state.currentConversation;
        if (!conv || !this.chatView) return;
        // Snapshot the array so the store doesn't alias chatView.messages —
        // setMessages() later reassigns chatView.messages to a new array.
        this.store.setMessages(conv.uuid, this.chatView.messages);
        this.store.setMeta(conv.uuid, {
            memberAvatars: this.chatView._memberAvatars,
            ownAvatar: this.chatView.ownAvatar,
            ownName: this.chatView.ownName,
            fullLoad: true,
            fetchedAt: Date.now()
        });
    }

    async _onHistoryFloorChanged() {
        try {
            await this.loadConversations();
            const convs = this.state.conversations || [];
            await Promise.all(convs.map(c => this.cache.clearConversation(c.uuid).catch(() => {})));
            if (this.store && this.store._conversations) {
                for (const [, conv] of this.store._conversations) {
                    if (!conv) continue;
                    if (Array.isArray(conv.messages)) conv.messages.length = 0;
                    if (conv.meta) conv.meta.fullLoad = false;
                }
            }
            if (this.chatView) this.chatView.setMessages([]);
            const current = this.state.currentConversation;
            if (current) this.openConversation(current, true);
        } catch (e) {
            console.warn('historyFloorChanged failed', e);
        }
    }

    /**
     * Mirrors CompanionManager.shouldHideFromCompanion — defensive client-side
     * filter so IndexedDB or in-memory caches populated before the toggle was on
     * can't leak pre-floor messages back into view.
     */
    _filterByFloor(messages, conv) {
        if (!Array.isArray(messages) || messages.length === 0) return messages || [];
        if (!conv) return messages;
        const floor = Number(conv.historyFloor) || 0;
        // "Hide pre-login history" is purely TEMPORAL (matches Android's
        // isHiddenByHistoryFloor): only drop messages dated before the floor. A
        // NOT_FOR_THIS_DEVICE message is NOT special-cased to always-hide — a
        // pre-login one is dropped by the floor anyway, but a future undecryptable
        // message stays visible ("Message was not encrypted for this device.").
        if (floor <= 0) return messages;
        return messages.filter(m => {
            if (!m) return false;
            // Status / system messages stay so date separators don't break.
            if (m.type === 'STATUS' || m.systemMessage) return true;
            return (Number(m.timestamp) || 0) >= floor;
        });
    }

    // Connection/account state only records a flag; the reconcile function owns the DOM, so
    // a reconnect can never re-enable a blocked visitor's input (participation still wins).
    // The compose bar is disabled while the link isn't fully usable, driven by
    // THREE independent signals that previously each wrote _composeReconnecting
    // directly and clobbered each other — a recovery on one axis could wrongly
    // re-enable the box while another was still down, or (the "stuck
    // Reconnecting…" bug) a missed re-enable on one axis left it disabled with
    // no way back except switching chats (which re-ran the account axis and
    // cleared the shared boolean). Now each axis owns its own flag and the
    // rendered state is their OR, recomputed on every change:
    //   1. WS link         → _wsReconnecting        (_setInputDisabled)
    //   2. relay bridge     → _failureMode === 'phone-not-bridged' (peer_gone/back)
    //   3. account online   → _composeAccountOffline  (_setAccountOffline)
    _setInputDisabled(disabled) {
        this._wsReconnecting = disabled;
        this._recomputeComposeConnState();
    }

    _recomputeComposeConnState() {
        this._composeReconnecting = !!this._wsReconnecting
                || this._failureMode === 'phone-not-bridged'
                || !!this._composeAccountOffline;
        this._refreshComposeBar();
    }

    /**
     * Pre-populate `_mediaBlobCache` with IndexedDB hits for image messages
     * about to be rendered. Lets `chat.js` use the full-resolution blob URL
     * from the first paint instead of drawing the thumbnail and then
     * swapping — eliminates the "flick" the user sees on chat reopen when
     * media was already cached locally. Cache misses are silently skipped;
     * the existing _upgradeToFullImage path handles them as before.
     */
    async _prewarmMediaBlobs(messages) {
        if (!Array.isArray(messages) || messages.length === 0) return;
        if (!this._mediaBlobCache) this._mediaBlobCache = {};
        const candidates = messages.filter(msg =>
            msg && msg.uuid
            && msg.hasMedia && msg.mimeType
            && (msg.mimeType.startsWith('image/')
                    || msg.mimeType.startsWith('video/'))
            // Never pre-fetch any view-once media (received or our own sent
            // copy) — it must stay a tap-to-view button, fetched only on open.
            && !msg.viewOnce
            && !msg.mediaBlobUrl
            && !this._mediaBlobCache[msg.uuid]);
        if (candidates.length === 0) return;
        await Promise.all(candidates.map(async msg => {
            try {
                const cached = await this.cache.getMedia(msg.uuid);
                if (cached && cached.blob && cached.blob.size > 0) {
                    const entry = {
                        blobUrl: URL.createObjectURL(cached.blob),
                        mimeType: cached.mimeType,
                    };
                    // Probe natural dimensions from the blob so the
                    // render path can pre-size the <img>/<video> even
                    // when the phone didn't send thumbWidth/thumbHeight.
                    // Without this every cached media item renders at
                    // the 200×200 fallback and then jumps to its real
                    // size on load — the user-reported "view gets
                    // pushed" symptom.
                    const dims = msg.mimeType.startsWith('video/')
                            ? await this._probeVideoDimensions(cached.blob)
                            : await this._probeImageDimensions(cached.blob);
                    if (dims) {
                        entry.width = dims.width;
                        entry.height = dims.height;
                    }
                    this._putMediaBlob(msg.uuid, entry);
                }
            } catch { /* miss — the post-render upgrade path handles it */ }
        }));
    }

    async _probeImageDimensions(blob) {
        try {
            const bm = await createImageBitmap(blob);
            const dims = { width: bm.width, height: bm.height };
            bm.close?.();
            return dims;
        } catch {
            return null;
        }
    }

    async _probeVideoDimensions(blob) {
        return new Promise(resolve => {
            const v = document.createElement('video');
            v.preload = 'metadata';
            v.muted = true;
            v.playsInline = true;
            const url = URL.createObjectURL(blob);
            let settled = false;
            const finish = (dims) => {
                if (settled) return;
                settled = true;
                URL.revokeObjectURL(url);
                resolve(dims);
            };
            v.onloadedmetadata = () => {
                const w = v.videoWidth, h = v.videoHeight;
                finish(w > 0 && h > 0 ? { width: w, height: h } : null);
            };
            v.onerror = () => finish(null);
            // Bail if the probe stalls — 1s is generous for a local blob.
            setTimeout(() => finish(null), 1000);
            v.src = url;
        });
    }

    async _parallelMediaWork(items, worker, isStillCurrent, concurrency = 8) {
        if (!items.length) return;
        let idx = 0;
        const runOne = async () => {
            while (idx < items.length) {
                if (!isStillCurrent()) return;
                const myIdx = idx++;
                try { await worker(items[myIdx]); } catch (_) {}
            }
        };
        const workers = [];
        const n = Math.min(concurrency, items.length);
        for (let i = 0; i < n; i++) workers.push(runOne());
        await Promise.all(workers);
    }

    async _fetchMediaForMessages(messages, opts = {}) {
        // View-once media (received OR the sender's own copy) is fetched only on
        // explicit open (openViewOnce), never proactively — strip it from every
        // pass so its bubble stays a "tap to view/listen" button.
        messages = (messages || []).filter(m => !(m && m.viewOnce));
        // Relay-mode auto-pull gates — on the metered bridge, don't auto-pull
        // bytes the user didn't ask for:
        //  (a) "historical" media that existed BEFORE this web client first
        //      paired (timestamp < pairedAt) — the existing rule;
        //  (b) anything LARGER than the phone's auto-accept size. The phone
        //      only holds such a file because the user explicitly downloaded
        //      or sent it there — auto-pulling a multi-MB original (or
        //      upgrading its thumbnail to full-res) that the web user may
        //      never tap is the single biggest metered-media waste.
        // Voice notes (audio/*) stay automatic in both rules. Deferred media
        // is resolved cache-only and, on a miss, shown as a tap-to-download
        // button / kept at thumbnail. ONLY in relay mode — on the same LAN
        // (direct mode) the phone is local, so pulling media is cheap.
        if (this._buildConnectionInfo().relayMode) {
            const pairedAt = this._pairedAt();
            const hasReal0 = (d) => d && d !== '_blob_';
            const isVoice = (m) => m.mimeType && m.mimeType.startsWith('audio/');
            const historical = (m) => opts.historical
                    && pairedAt > 0 && (m.timestamp || 0) < pairedAt;
            const overCap = (m) => this._autoAcceptFileSize > 0
                    && (m.fileSizeBytes || 0) > this._autoAcceptFileSize;
            const deferred = messages.filter(m =>
                m && m.hasMedia && m.mimeType && !isVoice(m)
                && !m.mediaBlobUrl && !hasReal0(m.imageData) && !hasReal0(m.mediaData)
                && !m.needsDownload
                && (historical(m) || overCap(m)));
            if (deferred.length) {
                const deferredSet = new Set(deferred.map(m => m.uuid));
                messages = messages.filter(m => !deferredSet.has(m.uuid));
                this._resolveDeferredMedia(deferred);
            }
        }
        const targetConvId = this.state.currentConversation?.uuid;
        const targetOpenId = this._openConvId;
        // GIFs with needsDownload are auto-triggered by chat.js _renderMessage.
        // First pass: fetch audio, files, GIFs (no thumbnail wait)
        const hasReal = (d) => d && d !== '_blob_';
        const isStillCurrent = () => this._openConvId === targetOpenId;

        // Collect the messages that actually need work in each pass and run
        // them with bounded parallelism. The previous serial `for-await`
        // meant 20 cached items = ~20 sequential IndexedDB reads = several
        // hundred ms of visible spinners on chat reopen. IndexedDB handles
        // concurrent reads internally and the WS fetchMedia path is
        // already broken into 64KB chunks, so a small pool is safe.
        const firstPass = messages.filter(msg => {
            if (!isStillCurrent()) return false;
            if (!msg.hasMedia || !msg.mimeType) return false;
            if (msg.mediaBlobUrl || hasReal(msg.imageData) || hasReal(msg.mediaData)) return false;
            if (msg.needsDownload) return false;
            if (msg.mimeType === 'image/gif') return true;
            if (msg.thumbnail && (msg.mimeType.startsWith('image/') || msg.mimeType.startsWith('video/'))) return false;
            return true;
        });
        await this._parallelMediaWork(firstPass, msg => this._fetchMediaInline(msg), isStillCurrent);
        if (!isStillCurrent()) return;
        this._saveToMemCache();
        // Second pass: fetch full resolution for all images with thumbnails (crossfade)
        const secondPass = messages.filter(msg => {
            if (!isStillCurrent()) return false;
            if (!msg.hasMedia || !msg.mimeType) return false;
            if (msg.mediaBlobUrl || hasReal(msg.imageData) || hasReal(msg.mediaData)) return false;
            if (msg.needsDownload) return false;
            if (!msg.thumbnail) return false;
            if (!msg.mimeType.startsWith('image/')) return false;
            return true;
        });
        await this._parallelMediaWork(secondPass, msg => this._upgradeToFullImage(msg, targetConvId), isStillCurrent);
        if (this._openConvId !== targetOpenId) return;
        this._saveToMemCache();
        // Upgrade quote thumbnails now that full media is loaded
        for (const msg of messages) {
            if (msg.mediaBlobUrl && msg.mimeType?.startsWith('image/')) {
                this._upgradeQuoteThumbs(msg.uuid, msg.mediaBlobUrl);
            }
        }
        // Upgrade quote emoji labels to thumbnails for messages that have quoteThumb
        this._upgradeQuoteLabels();
    }

    // Resolve historical non-voice media WITHOUT pulling from the phone: a
    // cache hit renders normally (via _fetchMediaInline, which re-hits the
    // cache); a miss flips the bubble to a tap-to-download button. The user
    // taps to pull the bytes on demand (chat.js _setupDownloadPlaceholder →
    // onMediaRequest). Recomputed on every open, so once downloaded (cached)
    // it just renders.
    async _resolveDeferredMedia(messages) {
        const convUuid = this.state.currentConversation?.uuid;
        const openId = this._openConvId;
        for (const msg of messages) {
            if (this._openConvId !== openId) return;
            let cached = null;
            try {
                cached = await this._getOrFetchMedia(msg.uuid, convUuid, { cacheOnly: true });
            } catch {}
            if (this._openConvId !== openId) return;
            if (cached) {
                // Already downloaded earlier — render it (cache hit, no pull).
                this._fetchMediaInline(msg);
            } else {
                msg.deferDownload = true;
                // Re-render any deferred media that shows a click-to-load BUTTON
                // (no inline thumbnail) so its label reflects the deferred state —
                // "Download X", not "Open X" — matching images. The file is on the
                // phone but NOT fetched to the web yet, so "Download" is the right
                // verb (the tap pulls the bytes via onMediaRequest). Thumbnail-
                // bearing media already shows a correct preview and is left alone.
                const needsButtonFlip = !msg.thumbnail;
                if (needsButtonFlip && this.chatView) {
                    this.chatView.replaceMessage(msg.uuid, msg);
                }
            }
        }
    }

    async _upgradeToFullImage(msg, convUuid) {
        try {
            const result = await this._getOrFetchMedia(msg.uuid, convUuid);
            if (!result) return;
            msg.mediaBlobUrl = result.blobUrl;
            msg.imageData = '_blob_';
            const container = document.getElementById('messages');
            if (!container) return;
            const thumbImg = container.querySelector(`img[data-uuid="${msg.uuid}"]`);
            if (!thumbImg) return;
            const newImg = new Image();
            newImg.onload = () => {
                thumbImg.src = result.blobUrl;
                thumbImg.removeAttribute('data-uuid');
                this._upgradeQuoteThumbs(msg.uuid, result.blobUrl);
            };
            newImg.onerror = () => this._handleMediaDecodeError(msg.uuid);
            newImg.src = result.blobUrl;
        } catch { /* keep thumbnail */ }
    }

    /** Upgrade any quote thumbnails that reference this message to the full-res blob. */
    _upgradeQuoteThumbs(uuid, blobUrl) {
        const container = document.getElementById('messages');
        if (!container) return;
        // Find all quote thumbs referencing this uuid via data attribute
        const thumbs = container.querySelectorAll(`.message-quote-thumb[data-quote-uuid="${uuid}"]`);
        for (const quoteImg of thumbs) {
            if (quoteImg.src === blobUrl) continue;
            // Preload the full image, then instant-swap. Preload prevents
            // the brief blank state between unloading the thumbnail bytes
            // and decoding the new src; the swap itself is intentionally
            // not faded.
            const preload = new Image();
            preload.onload = () => { quoteImg.src = blobUrl; };
            preload.src = blobUrl;
        }
        // Fallback: also check by message row for thumbs without data-quote-uuid
        for (const msg of (this.chatView?.messages || [])) {
            if (msg.quoteUuid !== uuid) continue;
            const row = container.querySelector(`[data-uuid="${msg.uuid}"]`);
            if (!row) continue;
            const quoteImg = row.querySelector('.message-quote-thumb:not([data-quote-uuid])');
            if (quoteImg && quoteImg.src !== blobUrl) {
                const preload = new Image();
                preload.onload = () => {
                    quoteImg.src = blobUrl;
                    quoteImg.dataset.quoteUuid = uuid;
                };
                preload.src = blobUrl;
            }
        }
    }

    /** Replace emoji labels (📷/🎥) with actual thumbnails for quotes that now have data. */
    _upgradeQuoteLabels() {
        const container = document.getElementById('messages');
        if (!container || !this.chatView) return;
        // Find all emoji labels in any quote (including nested)
        const labels = container.querySelectorAll('.message-quote .message-quote-body');
        for (const quoteBody of labels) {
            const text = quoteBody.textContent;
            if (text !== '📷 Photo' && text !== '🎥 Video' && text !== '📄 PDF' && text !== '📎 File') continue;
            const isVideo = text === '🎥 Video';
            // Walk up to find the message row for context
            const row = quoteBody.closest('[data-uuid]');
            if (!row) continue;
            const msgUuid = row.dataset.uuid;
            const msg = this.chatView.messages.find(m => m.uuid === msgUuid);
            if (!msg) continue;
            // Try to find original by quoteUuid or by scanning quote text for a URL
            let original = msg.quoteUuid ? this.chatView.messages.find(m => m.uuid === msg.quoteUuid) : null;
            if (!original) {
                // Nested quote — look for a URL in sibling/parent quote content
                const quoteEl = quoteBody.closest('.message-quote');
                const allText = quoteEl?.textContent || '';
                const urlMatch = allText.match(/(https?|aesgcm|oob):\/\/\S+/i);
                if (urlMatch) {
                    const url = urlMatch[0].split('|')[0];
                    original = this.chatView.messages.find(m =>
                        m.body && m.body.split('|')[0] === url);
                }
            }
            if (!original) continue;
            // Skip unplayable videos
            if (isVideo && !isBrowserPlayableVideo(original.mimeType, original.body)) continue;
            const src = original.mediaBlobUrl
                || (msg.quoteThumb ? 'data:' + (msg.quoteMime || 'image/jpeg') + ';base64,' + msg.quoteThumb : null)
                || (original.thumbnail ? 'data:image/jpeg;base64,' + original.thumbnail : null);
            if (!src) continue;
            const img = document.createElement('img');
            const isNested = !!quoteBody.closest('.message-quote.nested');
            img.className = 'message-quote-thumb' + (isNested ? ' quote-thumb-nested' : '');
            img.style.cursor = 'pointer';
            img.src = src;
            if (msg.quoteUuid) img.dataset.quoteUuid = msg.quoteUuid;
            const origRef = original;
            const chatView = this.chatView;
            img.addEventListener('click', (e) => {
                // Quote thumbnail jumps to the original (Android parity).
                e.stopPropagation();
                if (origRef?.uuid && chatView?.onQuoteClick) {
                    chatView.onQuoteClick(origRef.uuid);
                }
            });
            if (isVideo && src === original.mediaBlobUrl) {
                // Raw video blob — wrap with play overlay
                const wrap = document.createElement('div');
                wrap.className = 'message-quote-video-thumb' + (isNested ? ' quote-thumb-nested' : '');
                wrap.appendChild(img);
                const play = document.createElement('div');
                play.className = 'quote-play-icon';
                play.innerHTML = '<svg width="24" height="24" viewBox="0 0 24 24" fill="white"><path d="M8 5v14l11-7z"/></svg>';
                wrap.appendChild(play);
                quoteBody.replaceWith(wrap);
            } else {
                quoteBody.replaceWith(img);
            }
        }
    }

    async loadOlderMessages(conversationUuid, beforeTimestamp) {
        try {
            let data = await this.protocol.fetchMessages(conversationUuid, beforeTimestamp, 50,
                    this._knownOwnAvatarHash(this.state.currentConversation?.account));
            let messages = data.messages || [];
            // If no local messages, ask the phone to fetch from XMPP server (MAM)
            if (messages.length === 0) {
                try {
                    data = await this.protocol.loadMoreMessages(conversationUuid, beforeTimestamp);
                    messages = data.messages || [];
                } catch {}
            }
            // Guard: user may have switched away while the fetch was in flight
            if (this.state.currentConversation?.uuid !== conversationUuid) {
                try { await this.cache.storeMessages(conversationUuid, messages); } catch {}
                this.chatView._loadingOlder = false;
                return;
            }
            this.chatView.prependMessages(messages);
            // A successful older-history fetch can dismiss a transient
            // "Joining…" / "Rejoining…" spinner. Real MUC error banners
            // (kick/ban/etc.) stay until the live mucUpdate push clears
            // them — see the matching guard in the messageAdded subscriber.
            if (messages.length > 0) {
                const bannerEl = document.getElementById('chat-banner');
                if (bannerEl && bannerEl.querySelector('.spinner')) {
                    bannerEl.style.display = 'none';
                    bannerEl.dataset.kind = '';
                    bannerEl.innerHTML = '';
                }
            }
            this._saveToMemCache();
            try { await this.cache.storeMessages(conversationUuid, messages); } catch {}
            this._fetchMediaForMessages(messages, { historical: true });
        } catch (err) {
            console.error('Failed to load older messages:', err);
            this.chatView._loadingOlder = false;
        }
    }

    async _fetchMediaInline(msg) {
        // View-once media — received OR the sender's own copy — is fetched ONLY
        // on explicit open (openViewOnce → _getOrFetchMedia). Never fetch it
        // proactively here: applying the blob would replace the "tap to
        // view/listen" button with a normal inline player/thumbnail (the bug
        // where a one-time voice flips to a normal player once its media syncs).
        if (msg && msg.viewOnce) return;
        try {
            const convUuid = this.state.currentConversation?.uuid;
            const result = await this._getOrFetchMedia(msg.uuid, convUuid);
            if (result) {
                msg.mediaBlobUrl = result.blobUrl;
                if (msg.mimeType?.startsWith('image/')) {
                    msg.imageData = '_blob_';
                } else {
                    msg.mediaData = '_blob_';
                }
                if (msg.thumbnail && msg.mimeType?.startsWith('image/')) {
                    this._removeThumbSpinner(msg.uuid);
                    const container = document.getElementById('messages');
                    if (container) {
                        const thumbImg = container.querySelector(`img[data-uuid="${msg.uuid}"]`);
                        if (thumbImg) {
                            thumbImg.src = result.blobUrl;
                            thumbImg.removeAttribute('data-uuid');
                        }
                    }
                    this._upgradeQuoteThumbs(msg.uuid, result.blobUrl);
                } else {
                    this._replaceMediaPlaceholder(msg);
                }
            } else {
                this._setPlaceholderError(msg.uuid, msg.mimeType);
            }
        } catch {
            this._setPlaceholderError(msg.uuid, msg.mimeType);
        }
    }

    async _getOrFetchMedia(messageId, convUuid, opts) {
        const cacheOnly = !!(opts && opts.cacheOnly);
        if (!this._mediaBlobCache) this._mediaBlobCache = {};
        if (this._mediaBlobCache[messageId]) return this._mediaBlobCache[messageId];
        if (!this._mediaInflight) this._mediaInflight = new Map();
        const inflight = this._mediaInflight.get(messageId);
        if (inflight) return inflight;
        // AbortController only matters once we know we're about to actually
        // start a fetch — cache hits and in-flight dedup above return without
        // ever using it. Allocating it down here avoids the per-call object
        // churn and the parallel Map entry on every render.
        if (!this._mediaAbortControllers) this._mediaAbortControllers = new Map();
        const abortController = new AbortController();
        this._mediaAbortControllers.set(messageId, abortController);
        const p = (async () => {
            try {
                const cached = await this.cache.getMedia(messageId);
                if (cached && cached.blob && cached.blob.size > 0) {
                    const blobUrl = URL.createObjectURL(cached.blob);
                    const entry = { blobUrl, mimeType: cached.mimeType };
                    this._putMediaBlob(messageId, entry);
                    return entry;
                }
            } catch {}
            // Cache-only callers (historical/deferred media) must NOT pull bytes
            // across the bridge — they only want a hit if it's already cached
            // locally. A miss returns null so the bubble shows a download button.
            if (cacheOnly) return null;
            // Same LAN-only skip as _fetchAvatarBlob — relay's host has no
            // /media/ route, so this would just 404 every chat-image render.
            try {
                const sid = this.state.get('sessionId');
                const baseUrl = this._buildConnectionInfo().relayMode
                        ? null
                        : this.connection?.url?.replace('wss://', 'https://').replace('ws://', 'http://').replace(/\/$/, '');
                if (baseUrl && sid) {
                    const url = `${baseUrl}/media/${messageId}?sid=${encodeURIComponent(sid)}${convUuid ? '&conv=' + encodeURIComponent(convUuid) : ''}`;
                    const resp = await fetch(url);
                    if (resp.ok) {
                        const expected = parseInt(resp.headers.get('Content-Length') || '0', 10);
                        const blob = await resp.blob();
                        // Refuse to cache empty or truncated bodies — that
                        // poisons IndexedDB and survives page refresh.
                        if (blob.size === 0) return null;
                        if (expected > 0 && blob.size !== expected) return null;
                        const mimeType = resp.headers.get('Content-Type') || 'application/octet-stream';
                        const blobUrl = URL.createObjectURL(blob);
                        const entry = { blobUrl, mimeType };
                        this._putMediaBlob(messageId, entry);
                        try { await this.cache.storeMedia(messageId, blob, mimeType); } catch {}
                        return entry;
                    }
                }
            } catch {}
            try {
                const result = await this.protocol.requestMedia(
                        messageId, convUuid,
                        { signal: abortController.signal, onProgress: opts?.onProgress });
                if (result.blob && result.blob.size > 0) {
                    const blobUrl = URL.createObjectURL(result.blob);
                    const entry = { blobUrl, mimeType: result.mimeType };
                    this._putMediaBlob(messageId, entry);
                    try { await this.cache.storeMedia(messageId, result.blob, result.mimeType); } catch {}
                    return entry;
                }
            } catch (err) {
                // Surface a genuine fetch failure (stall/abort/decrypt) rather
                // than silently returning null — only fires on real errors.
                console.warn('media fetch failed', messageId, err?.message || err);
            }
            return null;
        })();
        this._mediaInflight.set(messageId, p);
        try {
            return await p;
        } finally {
            this._mediaInflight.delete(messageId);
            this._mediaAbortControllers.delete(messageId);
        }
    }

    /**
     * Tear down any in-flight WS media fetches — used when the user navigates
     * away from a chat so the phone stops streaming chunks for media the
     * browser no longer plans to render. Cached entries and the LRU survive.
     */
    _cancelInflightMedia() {
        if (!this._mediaAbortControllers) return;
        for (const ctrl of this._mediaAbortControllers.values()) {
            try { ctrl.abort(); } catch {}
        }
        this._mediaAbortControllers.clear();
    }

    /**
     * Re-trigger media fetches that got cancelled mid-flight by a WS
     * drop. The protocol's cancelPendingRequests rejected the in-flight
     * streams when we disconnected, but the placeholder UI was left
     * showing its spinner — the intersection observer that originally
     * kicked off the fetch only fires on chat re-render, so until the
     * user switched chats the placeholder sat there forever.
     *
     * Called from the reconnect-success path. Finds every
     * .message-media-placeholder still showing a spinner in the
     * currently-open chat and re-invokes onMediaRequest for it. Cached
     * blobs short-circuit immediately, so this is cheap for hits.
     */
    _retryStuckMediaLoads() {
        try {
            const container = document.getElementById('messages');
            if (!container) return;
            const placeholders = container.querySelectorAll(
                    '.message-media-placeholder[data-uuid]');
            for (const ph of placeholders) {
                // Only retry the ones that are visibly mid-fetch (a
                // circular-progress spinner is present). "Download X" /
                // "Open X" placeholders aren't loading, leave them alone.
                if (!ph.querySelector('.circular-progress')) continue;
                const uuid = ph.dataset.uuid;
                if (!uuid) continue;
                if (this._mediaInflight && this._mediaInflight.has(uuid)) continue;
                // Re-trigger through the same path the placeholder's
                // own click handler uses, so behaviour stays unified.
                try { this.loadMediaInline(uuid); } catch {}
            }
        } catch {}
    }

    // Insert into the in-memory decoded-blob cache with a bounded LRU so a
    // long-lived tab that scrolls lots of media doesn't grow without limit.
    // Evicted URLs are revoked (freeing the decoded bytes); the IndexedDB copy
    // plus the <img>.onerror self-heal make an eviction recoverable if it was
    // still on-screen. Re-inserting refreshes recency so hot media stays put.
    _putMediaBlob(messageId, entry) {
        if (!this._mediaBlobCache) this._mediaBlobCache = {};
        if (!this._mediaBlobOrder) this._mediaBlobOrder = [];
        const prev = this._mediaBlobCache[messageId];
        if (prev && prev.blobUrl && prev.blobUrl !== entry.blobUrl) {
            try { URL.revokeObjectURL(prev.blobUrl); } catch {}
        }
        const at = this._mediaBlobOrder.indexOf(messageId);
        if (at !== -1) this._mediaBlobOrder.splice(at, 1);
        this._mediaBlobCache[messageId] = entry;
        this._mediaBlobOrder.push(messageId);
        const CAP = 128;
        while (this._mediaBlobOrder.length > CAP) {
            const old = this._mediaBlobOrder.shift();
            if (old === messageId) continue;
            const victim = this._mediaBlobCache[old];
            if (victim && victim.blobUrl) { try { URL.revokeObjectURL(victim.blobUrl); } catch {} }
            delete this._mediaBlobCache[old];
        }
        return entry;
    }

    async _evictMediaCache(messageId) {
        try {
            const entry = this._mediaBlobCache && this._mediaBlobCache[messageId];
            // Revoke the object URL, not just the map entry — otherwise the
            // decoded bytes stay reachable via the orphaned blob: URL for the
            // whole session. Critical for ephemeral / view-once media, whose
            // whole point is to leave no local trace once consumed.
            if (entry && entry.blobUrl) { try { URL.revokeObjectURL(entry.blobUrl); } catch {} }
            if (this._mediaBlobCache) delete this._mediaBlobCache[messageId];
            if (this._mediaBlobOrder) {
                const at = this._mediaBlobOrder.indexOf(messageId);
                if (at !== -1) this._mediaBlobOrder.splice(at, 1);
            }
        } catch {}
        try { await this.cache.deleteMedia(messageId); } catch {}
    }

    /**
     * Self-heal path triggered by <img>.onerror — a cached blob is
     * unrenderable (almost always a leftover truncated entry from the
     * pre-fix concurrent-download bug). Evict both caches, fetch fresh,
     * and re-render. One-shot per message to prevent infinite loops on
     * genuinely broken files.
     */
    async _handleMediaDecodeError(messageId) {
        if (!this._mediaDecodeRetried) this._mediaDecodeRetried = new Set();
        if (this._mediaDecodeRetried.has(messageId)) return;
        this._mediaDecodeRetried.add(messageId);
        await this._evictMediaCache(messageId);
        const msg = this.chatView?.messages?.find(m => m.uuid === messageId);
        if (!msg) return;
        try {
            const result = await this._getOrFetchMedia(messageId,
                    this.state.currentConversation?.uuid);
            if (!result) return;
            msg.mediaBlobUrl = result.blobUrl;
            if (msg.mimeType?.startsWith('image/')) msg.imageData = '_blob_';
            else msg.mediaData = '_blob_';
            // Re-render via the same paths used for first-time loads
            this._replaceMediaPlaceholder(msg);
            const container = document.getElementById('messages');
            if (container) {
                const stale = container.querySelector(`img[data-uuid="${messageId}"]`);
                if (stale) {
                    stale.src = result.blobUrl;
                    stale.removeAttribute('data-uuid');
                }
            }
        } catch {}
    }

    _startMediaRetry(msgId, setProgress) {
        if (!this._mediaRetries) this._mediaRetries = {};
        if (this._mediaRetries[msgId]) clearInterval(this._mediaRetries[msgId]);

        // Snapshot the open-chat generation: if the user leaves this chat, stop
        // retrying and never toast a download failure for a thread they left
        // (the underlying fetch was already aborted by _cancelInflightMedia).
        const openId = this._openConvId;
        let attempts = 0;
        this._mediaRetries[msgId] = setInterval(async () => {
            if (this._openConvId !== openId) {
                clearInterval(this._mediaRetries[msgId]);
                delete this._mediaRetries[msgId];
                return;
            }
            attempts++;
            const msg = this.chatView?.messages?.find(m => m.uuid === msgId);
            if (!msg || msg.imageData || msg.mediaData) {
                clearInterval(this._mediaRetries[msgId]);
                delete this._mediaRetries[msgId];
                return;
            }
            if (attempts > 60) {
                clearInterval(this._mediaRetries[msgId]);
                delete this._mediaRetries[msgId];
                // Reset placeholder to retry state + toast like Android
                this._setPlaceholderError(msgId, msg);
                this._showToast('Could not download ' + fileDescription(msg));
                return;
            }
            // Show simulated progress (logarithmic curve approaching 90%)
            const progressFn = setProgress || msg._progressSetter;
            if (progressFn) {
                const simulated = Math.min(90, 15 * Math.log2(attempts + 1));
                progressFn(simulated);
            }
            try {
                const convUuid = this.state.currentConversation?.uuid;
                const result = await this._getOrFetchMedia(msgId, convUuid);
                if (result) {
                    if (progressFn) progressFn(100);
                    msg.needsDownload = false;
                    msg.mediaBlobUrl = result.blobUrl;
                    if (msg.mimeType?.startsWith('image/')) {
                        msg.imageData = '_blob_';
                    } else {
                        msg.mediaData = '_blob_';
                    }
                    this._replaceMediaPlaceholder(msg);
                    clearInterval(this._mediaRetries[msgId]);
                    delete this._mediaRetries[msgId];
                }
            } catch (err) {
            }
        }, 2000);
    }

    _setPlaceholderError(uuid, msgOrMime) {
        const ph = document.querySelector(`.message-media-placeholder[data-uuid="${uuid}"]`);
        if (!ph) return;
        // Accept a full message object (preferred — carries the Android label)
        // or a raw mime string for backwards compatibility.
        const msg = (typeof msgOrMime === 'object' && msgOrMime !== null)
            ? msgOrMime
            : this.chatView?.messages?.find(m => m.uuid === uuid);
        const mime = msg?.mimeType || (typeof msgOrMime === 'string' ? msgOrMime : null);
        ph.innerHTML = downloadIconSvg(mime);
        ph.appendChild(document.createTextNode('Download ' + fileDescription(msg || mime)));
        ph.dataset.ready = 'true';
    }

    async loadMediaInline(messageId, type, autoOpen = false) {
        const msg = this.chatView.messages.find(m => m.uuid === messageId);
        if (!msg) return;
        // Snapshot the open-chat generation. If the user navigates away
        // mid-fetch (e.g. scrolling up loads older media, then switches chat),
        // _cancelInflightMedia() aborts the request and it surfaces below as a
        // null result — an abort, not a real failure. Bail on a generation
        // change so a stray "Could not open …" toast (or a spurious lightbox)
        // can't fire over the chat they switched to. Mirrors the isStillCurrent
        // guard the auto path (_fetchMediaForMessages) already has.
        const openId = this._openConvId;
        try {
            const convUuid = this.state.currentConversation?.uuid;
            const result = await this._getOrFetchMedia(messageId, convUuid, {
                // Drive whatever progress indicator the placeholder installed
                // (set as msg._progressSetter by the chat.js media/file buttons)
                // with real byte progress from the phone→web stream.
                onProgress: (received, total) => {
                    const fn = msg._progressSetter;
                    if (fn && total > 0) fn(Math.round((received / total) * 100));
                },
            });
            // Switched chats (or re-opened this one) while the bytes were in
            // flight: the fetch was aborted by _cancelInflightMedia(), not
            // failed. Drop it silently — no toast, no lightbox for a chat the
            // user already left. The bytes that did land are cached, so
            // returning here re-renders fine when they come back.
            if (this._openConvId !== openId) return;
            if (!result) {
                this._removeThumbSpinner(messageId);
                this._showToast('Could not open ' + fileDescription(msg));
                return;
            }
            if (result) {
                const mime = msg.mimeType || result.mimeType || '';
                // Non-media files and unsupported video formats — open/download directly
                const isUnsupportedVideo = mime.startsWith('video/') && !isBrowserPlayableVideo(mime, msg.body);
                if (isUnsupportedVideo || (!mime.startsWith('image/') && !mime.startsWith('video/') && !mime.startsWith('audio/') && mime !== 'application/pdf')) {
                    // Persist blob and state so re-renders show "Open" not "Check size"
                    msg.mediaBlobUrl = result.blobUrl;
                    msg.mediaData = '_blob_';
                    msg.needsDownload = false;
                    msg.fileAvailable = true;
                    const fileName = extractFilename(msg.body);
                    // Replace placeholder with a fresh element to kill old event listeners
                    const oldPh = document.querySelector(`.message-media-placeholder[data-uuid="${messageId}"]`);
                    if (oldPh) {
                        const desc = fileDescription(msg);
                        const newPh = document.createElement('div');
                        newPh.className = 'message-media-placeholder';
                        newPh.dataset.uuid = messageId;
                        newPh.innerHTML = downloadIconSvg(mime);
                        newPh.appendChild(document.createTextNode('Open ' + desc));
                        const blobUrl = result.blobUrl;
                        const fn = fileName;
                        newPh.addEventListener('click', () => {
                            const a = document.createElement('a');
                            a.href = blobUrl;
                            a.download = fn;
                            a.click();
                        });
                        oldPh.replaceWith(newPh);
                    }
                    // User-initiated "Open" tap: trigger the download now so
                    // they don't need to tap a second time after the fetch.
                    if (autoOpen) {
                        const a = document.createElement('a');
                        a.href = result.blobUrl;
                        a.download = fileName;
                        a.click();
                    }
                    return;
                }
                msg.mediaBlobUrl = result.blobUrl;
                // Infer type from MIME when not provided (e.g., from updateMessageInPlace)
                if (!type) {
                    if (mime.startsWith('video/')) type = 'video';
                    else if (mime.startsWith('audio/')) type = 'audio';
                }
                if (type === 'video' || type === 'audio') {
                    msg.mediaData = '_blob_';
                } else {
                    msg.imageData = '_blob_';
                }
                this._removeThumbSpinner(messageId);
                if (msg.thumbnail) {
                    if (mime === 'application/pdf') {
                        const blobUrl = result.blobUrl;
                        const pdfWrap = document.createElement('div');
                        pdfWrap.className = 'message-pdf-wrap';
                        pdfWrap.dataset.uuid = messageId;
                        const img = document.createElement('img');
                        img.className = 'pdf-thumbnail';
                        img.src = 'data:image/jpeg;base64,' + msg.thumbnail;
                        if (msg.thumbWidth) img.width = msg.thumbWidth;
                        if (msg.thumbHeight) img.height = msg.thumbHeight;
                        pdfWrap.appendChild(img);
                        const pdfIcon = document.createElement('div');
                        pdfIcon.className = 'pdf-overlay-icon';
                        pdfIcon.textContent = 'PDF';
                        pdfWrap.appendChild(pdfIcon);
                        pdfWrap.addEventListener('click', () => window.open(blobUrl, '_blank'));
                        const ph = document.querySelector(
                            `.message-media-placeholder[data-uuid="${messageId}"], .message-pdf-wrap[data-uuid="${messageId}"]`);
                        if (ph) ph.replaceWith(pdfWrap);
                        return;
                    } else if (type === 'video' && isBrowserPlayableVideo(mime, msg.body)) {
                        this.openImageViewer(result.blobUrl, '', 'video', msg);
                    } else if (type === 'video' && !isBrowserPlayableVideo(mime, msg.body)) {
                        this._replaceMediaPlaceholder(msg);
                    } else if (mime.startsWith('image/')) {
                        this.openImageViewer(result.blobUrl, msg.senderName || '', undefined, msg);
                    }
                    return;
                }
                this._replaceMediaPlaceholder(msg);
            }
        } catch (err) {
            console.error('Failed to load media:', err);
            this._removeThumbSpinner(messageId);
        }
    }

    /**
     * Open a received view-once photo/video exactly once. Ensures the phone
     * has downloaded the file, fetches the bytes, shows them in the lightbox,
     * then spends it: tells the phone (markMediaViewed → ledger + wipe +
     * tombstone), marks the bubble spent locally, and evicts the cached blob.
     * No browser-side screenshot block is possible (browser limitation).
     */
    async openViewOnce(msg) {
        if (!msg || msg.viewOnceSpent) return;
        if (!this._viewOnceInflight) this._viewOnceInflight = new Set();
        if (this._viewOnceInflight.has(msg.uuid)) return;
        // A one-time voice note keeps playing after this returns; block re-taps
        // on the bubble background until playback finishes/consumes.
        if (this._oneTimeVoicePlaying && this._oneTimeVoicePlaying.has(msg.uuid)) return;
        this._viewOnceInflight.add(msg.uuid);
        // Snapshot the open-chat generation so navigating away mid-open neither
        // toasts nor spends the one-time view unseen (see loadMediaInline).
        const openId = this._openConvId;
        const convUuid = this.state.currentConversation?.uuid;
        const ph = document.querySelector(
            `.message-media-placeholder.view-once[data-uuid="${msg.uuid}"]`);
        const showLoading = () => {
            if (!ph) return;
            ph.innerHTML = '';
            const prog = createCircularProgress(true, 'small');
            ph.appendChild(prog.el);
            ph.appendChild(document.createTextNode('Loading...'));
        };
        const restore = () => {
            if (ph && this.chatView) this.chatView.replaceMessage(msg.uuid, msg);
        };
        try {
            showLoading();
            // The phone never auto-downloads a RECEIVED view-once, so trigger a
            // download first if the bytes aren't on the phone yet. Our OWN sent
            // copy is always already on the phone (never wiped) — skip the
            // check/confirm round-trips entirely.
            const isSent = msg.status !== undefined && msg.status !== 0;
            if (msg.needsDownload && !isSent) {
                try { await this.protocol.checkFile(msg.uuid, convUuid); } catch {}
                try { await this.protocol.confirmDownload(msg.uuid, convUuid); } catch {}
            }
            let result = null;
            for (let i = 0; i < 15; i++) {
                result = await this._getOrFetchMedia(msg.uuid, convUuid);
                if (result && result.blobUrl) break;
                if (this._openConvId !== openId) break; // navigated away — stop polling
                await new Promise(r => setTimeout(r, 700));
            }
            // Switched chats while opening: the fetch was aborted, not failed.
            // Bail WITHOUT toasting and — crucially — without consuming the
            // one-time view (no markMediaViewed), so it isn't spent unseen.
            if (this._openConvId !== openId) { restore(); return; }
            if (!result || !result.blobUrl) {
                this._showToast('Could not open ' + fileDescription(msg));
                restore();
                return;
            }
            const mime = msg.mimeType || result.mimeType || '';
            // The poster's own copy opens the same restricted way but is never
            // consumed (mirrors Android: consumeViewOnceMedia no-ops for a sent
            // message) — so the sender can re-open it any number of times.
            // (isSent computed above.)
            // One-time VOICE note: play once in-bubble (stop-only, 1×) rather
            // than the lightbox. Consume (phone wipe + ledger + local spent
            // tombstone) when playback ends, is stopped, or the tab is hidden
            // mid-play — mirroring Android's stop/end/leave consume. Not for the
            // sender's copy.
            if (mime.startsWith('audio/')) {
                this._playOneTimeVoice(msg, result.blobUrl, ph, convUuid, isSent);
                return;
            }
            const type = mime.startsWith('video/') ? 'video' : undefined;
            // Show it once. The lightbox keeps its own reference to the blob
            // URL, so evicting the cache below doesn't break the open view.
            this.openImageViewer(result.blobUrl, msg.senderName || '', type, msg);
            if (isSent) {
                // Sender (poster): never consume — just re-render the bubble back
                // to its "tap to view" button so it can be opened again.
                restore();
            } else {
                // Recipient: spend it (phone-side consume + wipe + tombstone
                // broadcast) and flip the bubble to the spent tombstone.
                try { this.protocol.markMediaViewed(msg.uuid, convUuid); } catch {}
                msg.viewOnceSpent = true;
                msg.needsDownload = false;
                this.store.updateMessageByUuid(msg.uuid, { viewOnceSpent: true });
                await this._evictMediaCache(msg.uuid);
            }
        } catch (err) {
            console.error('Failed to open view-once media:', err);
            restore();
        } finally {
            this._viewOnceInflight.delete(msg.uuid);
        }
    }

    /**
     * Play a received one-time voice note exactly once: a minimal stop-only
     * in-bubble player at 1× (no pause). Consumes on end / stop / tab-hide:
     * tells the phone (markMediaViewed → wipe + ledger), marks it spent, evicts
     * the blob, and flips the bubble to the "Voice note · viewed" tombstone.
     */
    _playOneTimeVoice(msg, blobUrl, ph, convUuid, noConsume) {
        if (!this._oneTimeVoicePlaying) this._oneTimeVoicePlaying = new Set();
        this._oneTimeVoicePlaying.add(msg.uuid);
        let finished = false;
        let player = null;
        const onHide = () => { if (document.hidden) finish(); };
        const finish = async () => {
            if (finished) return;
            finished = true;
            if (this._oneTimeVoicePlaying) this._oneTimeVoicePlaying.delete(msg.uuid);
            document.removeEventListener('visibilitychange', onHide);
            window.removeEventListener('pagehide', finish);
            try { if (player && player._oneTimeAudio) player._oneTimeAudio.pause(); } catch {}
            if (this.chatView) this.chatView.unmountOneTimePlayer(msg.uuid);
            // The poster's own copy is never consumed — just unmount the player;
            // the bubble re-renders back to "tap to listen" (re-playable).
            if (!noConsume) {
                try { this.protocol.markMediaViewed(msg.uuid, convUuid); } catch {}
                msg.viewOnceSpent = true;
                msg.needsDownload = false;
                try { this.store.updateMessageByUuid(msg.uuid, { viewOnceSpent: true }); } catch {}
                try { await this._evictMediaCache(msg.uuid); } catch {}
            }
            if (this.chatView) this.chatView.replaceMessage(msg.uuid, msg);
        };
        // Reuse the normal voice-player UI (waveform / avatar / speed / time)
        // with a STOP button instead of play/pause, and keep it mounted across
        // bubble re-renders (download/status updates) until it finishes.
        player = this.chatView._createVoicePlayer(msg, {
            oneTime: true,
            blobUrl,
            onStop: () => finish(),
        });
        if (this.chatView) this.chatView.mountOneTimePlayer(msg.uuid, player);
        document.addEventListener('visibilitychange', onHide);
        window.addEventListener('pagehide', finish);
    }

    _removeThumbSpinner(messageId) {
        const container = document.getElementById('messages');
        if (!container) return;
        container.querySelectorAll(`[data-uuid="${messageId}"] .thumb-loading, [data-uuid="${messageId}"] .thumb-progress, img[data-uuid="${messageId}"] ~ .thumb-loading, img[data-uuid="${messageId}"] ~ .thumb-progress`).forEach(s => s.remove());
        container.querySelectorAll('.thumb-wrap .thumb-loading, .thumb-wrap .thumb-progress').forEach(s => {
            if (s.parentElement?.querySelector(`[data-uuid="${messageId}"]`)) s.remove();
        });
    }

    _replaceMediaPlaceholder(msg) {
        const container = document.getElementById('messages');
        if (!container) return;
        this._updateQuotedMedia(container);
        const ph = container.querySelector(`.message-media-placeholder[data-uuid="${msg.uuid}"]`);
        if (!ph) return;
        const src = msg.mediaBlobUrl || (msg.imageData && msg.imageData !== '_blob_'
            ? 'data:' + msg.mimeType + ';base64,' + msg.imageData : null);
        if (msg.imageData && msg.mimeType?.startsWith('image/') && src) {
            const img = document.createElement('img');
            img.className = 'message-image';
            // Mirror chat.js's inline-image path: pre-size with the known
            // thumbnail dimensions so swapping out the placeholder for
            // the full image doesn't shift the surrounding messages.
            if (msg.thumbWidth && msg.thumbHeight) {
                img.width = msg.thumbWidth;
                img.height = msg.thumbHeight;
            }
            img.src = src;
            img.addEventListener('click', () => this.openImageViewer(img.src, '', undefined, msg));
            img.addEventListener('load', () => {
                img.classList.add('loaded');
                this.chatView._scrollToBottom(false);
            });
            img.onerror = () => this._handleMediaDecodeError(msg.uuid);
            ph.replaceWith(img);
            return;
        }
        const videoSrc = msg.mediaBlobUrl || (msg.mediaData && msg.mediaData !== '_blob_'
            ? base64ToBlobUrl(msg.mediaData, msg.mimeType) : null);
        if (msg.mediaData && msg.mimeType?.startsWith('video/') && videoSrc) {
            if (!isBrowserPlayableVideo(msg.mimeType, msg.body)) {
                // Unsupported video format — ensure mediaBlobUrl is set so
                // the generic file handler below can use it
                if (!msg.mediaBlobUrl) msg.mediaBlobUrl = videoSrc;
            } else {
                const wrap = document.createElement('div');
                wrap.className = 'message-video-wrap';
                const video = document.createElement('video');
                video.className = 'message-video';
                video.src = videoSrc;
                video.preload = 'metadata';
                video.muted = true;
                video.onerror = () => {
                    // Video can't play — replace with download button
                    const desc = fileDescription(msg);
                    const fallback = document.createElement('div');
                    fallback.className = 'message-media-placeholder';
                    fallback.dataset.uuid = msg.uuid;
                    fallback.innerHTML = downloadIconSvg(msg.mimeType);
                    fallback.appendChild(document.createTextNode('Download ' + desc));
                    fallback.onclick = () => {
                        const a = document.createElement('a');
                        a.href = videoSrc;
                        a.download = 'video';
                        a.click();
                    };
                    wrap.replaceWith(fallback);
                };
                const play = document.createElement('div');
                play.className = 'message-video-play';
                play.innerHTML = '<svg width="48" height="48" viewBox="0 0 24 24" fill="white"><path d="M8 5v14l11-7z"/></svg>';
                wrap.appendChild(video);
                wrap.appendChild(play);
                wrap.addEventListener('click', () => this.openImageViewer(videoSrc, '', 'video', msg));
                ph.replaceWith(wrap);
                return;
            }
        }
        // PDF — request page thumbnail, show with PDF icon overlay
        if (msg.mimeType === 'application/pdf' && msg.mediaBlobUrl && !msg.thumbnail) {
            const blobUrl = msg.mediaBlobUrl;
            const convUuid = this.state.currentConversation?.uuid;
            this.protocol.requestThumbnail(msg.uuid, convUuid).then(resp => {
                if (resp.thumbnail) {
                    msg.thumbnail = resp.thumbnail;
                    msg.thumbWidth = resp.thumbWidth;
                    msg.thumbHeight = resp.thumbHeight;
                    const pdfWrap = document.createElement('div');
                    pdfWrap.className = 'message-pdf-wrap';
                    pdfWrap.dataset.uuid = msg.uuid;
                    const img = document.createElement('img');
                    img.className = 'pdf-thumbnail';
                    img.src = 'data:image/jpeg;base64,' + resp.thumbnail;
                    if (resp.thumbWidth) img.width = resp.thumbWidth;
                    if (resp.thumbHeight) img.height = resp.thumbHeight;
                    pdfWrap.appendChild(img);
                    const pdfIcon = document.createElement('div');
                    pdfIcon.className = 'pdf-overlay-icon';
                    pdfIcon.textContent = 'PDF';
                    pdfWrap.appendChild(pdfIcon);
                    pdfWrap.addEventListener('click', () => window.open(blobUrl, '_blank'));
                    const currentPh = document.querySelector(
                        `.message-media-placeholder[data-uuid="${msg.uuid}"], .message-pdf-wrap[data-uuid="${msg.uuid}"]`);
                    if (currentPh) currentPh.replaceWith(pdfWrap);
                }
            }).catch(() => {});
            // Show PDF icon while thumbnail loads
            const pdfWrap = document.createElement('div');
            pdfWrap.className = 'message-pdf-wrap pdf-icon-only';
            pdfWrap.dataset.uuid = msg.uuid;
            const pdfIcon = document.createElement('div');
            pdfIcon.className = 'pdf-overlay-icon';
            pdfIcon.textContent = 'PDF';
            pdfWrap.appendChild(pdfIcon);
            pdfWrap.addEventListener('click', () => window.open(blobUrl, '_blank'));
            ph.replaceWith(pdfWrap);
            return;
        }
        if (msg.mediaData && msg.mimeType?.startsWith('audio/')) {
            const player = this.chatView._createVoicePlayer(msg);
            ph.replaceWith(player);
            return;
        }
        // Generic file (PDF, docs, etc.) — show clickable "Open [type]" button
        if (msg.mediaBlobUrl || (msg.mediaData && msg.mediaData !== '_blob_')) {
            let fileName = 'file';
            try {
                const body = (msg.body || '').split('|')[0].trim();
                if (body.startsWith('http') || body.startsWith('aesgcm')) {
                    const urlPath = new URL(body.replace('aesgcm://', 'https://')).pathname;
                    fileName = decodeURIComponent(urlPath.split('/').pop()) || fileName;
                }
            } catch {}
            const desc = fileDescription(msg);
            const blobUrl = msg.mediaBlobUrl || base64ToBlobUrl(msg.mediaData, msg.mimeType);
            if (!msg.mediaBlobUrl) msg.mediaBlobUrl = blobUrl;
            // Replace with fresh element to kill old event listeners
            const newPh = document.createElement('div');
            newPh.className = 'message-media-placeholder';
            newPh.dataset.uuid = msg.uuid;
            newPh.innerHTML = downloadIconSvg(msg.mimeType);
            newPh.appendChild(document.createTextNode('Open ' + desc));
            newPh.addEventListener('click', () => {
                const a = document.createElement('a');
                a.href = blobUrl;
                a.download = fileName;
                a.click();
            });
            ph.replaceWith(newPh);
            return;
        }
    }

    _updateQuotedMedia(container) {
        if (!container || !this.chatView) return;
        const placeholders = container.querySelectorAll('.quote-media-loading');
        for (const ph of placeholders) {
            const url = ph.dataset.quoteUrl;
            const quoteUuid = ph.dataset.quoteUuid;
            if (!url && !quoteUuid) continue;
            // Find by UUID first, then URL match
            let m = null;
            if (quoteUuid) {
                m = this.chatView.messages.find(msg =>
                    msg.uuid === quoteUuid && (msg.imageData || msg.mediaData));
            }
            if (!m && url) {
                const normalizedUrl = url.replace('aesgcm://', 'https://');
                m = this.chatView.messages.find(msg => {
                    if (!msg.body || (!msg.imageData && !msg.mediaData)) return false;
                    const b = msg.body.trim();
                    return b === url || b === normalizedUrl
                        || b.replace('aesgcm://', 'https://') === normalizedUrl;
                });
            }
            if (!m) continue;
            if (m.imageData && m.mimeType?.startsWith('image/')) {
                const img = document.createElement('img');
                img.className = 'message-quote-thumb';
                img.src = 'data:' + m.mimeType + ';base64,' + m.imageData;
                img.addEventListener('click', () => this.openImageViewer(img.src, '', undefined, m));
                ph.replaceWith(img);
            } else if (m.mediaData && m.mimeType?.startsWith('video/')) {
                const blobUrl = base64ToBlobUrl(m.mediaData, m.mimeType);
                if (isBrowserPlayableVideo(m.mimeType, m.body)) {
                    const thumb = document.createElement('div');
                    thumb.className = 'message-quote-video-thumb';
                    thumb.innerHTML = '<svg width="24" height="24" viewBox="0 0 24 24" fill="white"><path d="M8 5v14l11-7z"/></svg>';
                    thumb.addEventListener('click', () => this.openImageViewer(blobUrl, '', 'video', m));
                    ph.replaceWith(thumb);
                } else {
                    // Unsupported format — show download link
                    const link = document.createElement('div');
                    link.className = 'message-quote-video-thumb';
                    link.innerHTML = '<svg width="24" height="24" viewBox="0 0 24 24" fill="white"><path d="M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z"/></svg>';
                    link.addEventListener('click', () => {
                        const a = document.createElement('a');
                        a.href = blobUrl;
                        a.download = 'video';
                        a.click();
                    });
                    ph.replaceWith(link);
                }
            } else if (m.mediaData && m.mimeType?.startsWith('audio/')) {
                const player = this.chatView._createVoicePlayer(m);
                ph.replaceWith(player);
            }
        }
    }

    // ===== SEND MESSAGE =====

    async sendMessage(conversationUuid, body, urlPreview) {
        this._closeEmojiPicker();
        recordEmojiUsage(body);
        // If in edit mode, commit the edit instead of sending a new message.
        // Pass body explicitly — chat.js clears the input before calling
        // onSend, so _commitEdit can't fall back to reading input.value
        // when invoked from this path.
        if (this._editingMsg) {
            await this._commitEdit(body);
            return;
        }
        // If the chat is parked on a search-jump context window, flip
        // back to the latest slice first so the user actually sees the
        // bubble they're about to send. Without this `appendMessage`
        // would intercept the new bubble and bump the pill counter
        // instead — which would look like a silent failure.
        if (this.chatView?._historicalView) {
            await this._exitHistoricalView();
        }
        // Shared with the catch's retry loop (declared outside the try):
        // the optimistic bubble + the ack/remove helpers operating on it.
        let optimistic = null;
        try {
            let fullBody = body;
            // Snapshot reply state and tear down its UI immediately —
            // matches the instant input-clear on Enter. Without this the
            // reply preview banner sits stale until the quoteMessage
            // roundtrip resolves while the input next to it is already
            // empty. The local snapshot keeps the quote uuid alive for
            // the await below.
            const replyTarget = this._replyTo;
            if (replyTarget) {
                this._replyTo = null;
                document.getElementById('reply-preview').style.display = 'none';
                this._updateSendMicBtn();
                // Get the quote text from the server and prepend > to each line
                try {
                    const quoteData = await this.protocol.quoteMessage(replyTarget.uuid, conversationUuid);
                    if (quoteData.quote) {
                        const quoted = quoteData.quote.split('\n')
                            .map(line => '> ' + line).join('\n');
                        fullBody = quoted + '\n' + body;
                    }
                } catch (e) { console.warn('Failed to get quote:', e); }
            }
            const localId = 'local-' + Date.now();
            // Snapshot the private-message target so the optimistic local bubble
            // can carry the same bold "to <nick>" indicator Android shows.
            // Without it a just-sent whisper looks like a normal (to-everyone)
            // message until the phone echoes it back — terrifying for the sender.
            const privateTo = this._privateMessageTo;
            const privateLabel = privateTo
                    ? 'to ' + (privateTo.name
                            || (privateTo.counterpart || '').split('/').pop()
                            || '')
                    : null;
            const sendFn = () => privateTo
                ? this.protocol.sendPrivateMessage(
                        conversationUuid, fullBody, privateTo.counterpart)
                : this.protocol.sendTextMessage(conversationUuid, fullBody, urlPreview);
            // ── Optimistic echo: paint the bubble NOW (clock status) instead
            // of after the phone round-trip — the input clears instantly on
            // Enter but the bubble used to wait a full RTT (two for replies).
            // The ack re-keys it to the phone's uuid and flips clock → sent;
            // the phone withholds the echo to this session (seqAdvance), so
            // the re-keyed bubble never collides with a push.
            const convEnc = this.state.currentConversation?.encryption || 0;
            const localMsg = {
                uuid: localId,
                body: fullBody, timestamp: Date.now(), status: 1, // clock
                msgType: 0, editable: false,
                encryption: convEnc,
                isPrivate: !!privateTo,
                privateLabel: privateLabel || undefined,
                ephemeralTimer: this.state.currentConversation?.ephemeralTimer || 0
            };
            // Locally show the preview card on the sender's own bubble even
            // though Android's encryption gate may suppress the wire-level
            // attachment for OMEMO chats with the opt-in OFF — matches what
            // the sender sees on the Android side.
            if (urlPreview) localMsg.urlPreview = urlPreview;
            this.store.addMessage(conversationUuid, localMsg);
            // Clear the draft for this conversation. We can't call
            // _saveDraft() here — the input field still holds the text
            // (chat.js clears it AFTER we return), so re-reading would
            // persist the just-sent body as the draft, leaving the
            // conversation list showing the message as a "draft".
            if (this._drafts) delete this._drafts[conversationUuid];
            const convInList =
                    this.state.conversations?.find(c => c.uuid === conversationUuid);
            if (convInList) {
                convInList.draft = null;
                // Optimistically reflect the just-sent message in the sidebar:
                // new preview + jump to the top NOW, instead of waiting for the
                // phone's echo / next loadConversations. Mirrors the incoming
                // path, including the order-bump grace that stops a stale
                // payload from snapping the row back down.
                convInList.isTyping = false;
                convInList.typingLabel = '';
                this._clearTyping(convInList.uuid);
                convInList.lastMessage = {
                    uuid: localMsg.uuid,
                    body: fullBody,
                    timestamp: localMsg.timestamp,
                    status: localMsg.status,
                };
                convInList.sortTime = localMsg.timestamp;
                convInList.unread = 0; // sending implies we're caught up here
                if (!this._pendingOrderBump) this._pendingOrderBump = new Map();
                this._pendingOrderBump.set(
                        convInList.uuid, { ts: localMsg.timestamp, at: Date.now() });
            }
            this.convList?.update(this.state.conversations);
            this._syncTitleUnreadCount();
            optimistic = {
                sendFn,
                // Fold the phone's ack onto the optimistic bubble: re-key to
                // the authoritative uuid (same DOM re-key the edit path does)
                // and flip clock → sent.
                commitAck: (res) => {
                    for (const m of this.store.getMessages(conversationUuid)) {
                        if (m.editable) m.editable = false;
                    }
                    const oldUuid = localMsg.uuid;
                    localMsg.status = 2;
                    localMsg.editable = true;
                    if (res?.messageUuid) localMsg.uuid = res.messageUuid;
                    if (res?.encryption !== undefined) localMsg.encryption = res.encryption;
                    if (res?.encLabel) localMsg.encLabel = res.encLabel;
                    // Persist our own sent message to the on-device cache now
                    // that it carries the phone's authoritative uuid. Otherwise
                    // it lives only in the in-memory store + DOM — the phone
                    // withholds our own sends from its push broadcast, so the
                    // cache never learns of it — and a later re-open's
                    // stale-while-revalidate instant paint (which reads ONLY the
                    // persistent cache) shows the thread missing this message
                    // until the authoritative fetchMessages round-trip
                    // re-materialises it a few seconds later. keyPath is uuid and
                    // storeMessages uses put() (upsert), so the fetch copy of the
                    // same uuid overwrites this in place — no flicker, no dup.
                    this.cache.storeMessages(conversationUuid, [localMsg]).catch(() => {});
                    this.chatView?.replaceMessage(oldUuid, localMsg);
                    if (convInList && convInList.lastMessage?.uuid === oldUuid) {
                        convInList.lastMessage.uuid = localMsg.uuid;
                        convInList.lastMessage.status = 2;
                        this.convList?.update(this.state.conversations);
                    }
                },
                // Trust-gate cancel: leave nothing behind.
                remove: () => {
                    const msgs = this.store.getMessages(conversationUuid)
                            .filter(m => m.uuid !== localMsg.uuid);
                    this.store.setMessages(conversationUuid, msgs);
                    if (this.state.currentConversation?.uuid === conversationUuid
                            && this.chatView) {
                        this.chatView.setMessages(msgs);
                    }
                },
                // Terminal failure: flip the same bubble to tap-to-retry
                // (the resend wiring treats status-3 'local-' uuids as
                // never-reached-the-phone).
                fail: () => {
                    localMsg.status = 3;
                    this.chatView?.replaceMessage(localMsg.uuid, localMsg);
                },
            };
            let result = await sendFn();
            // Trust-keys gate: server returns { ok:false, trustKeysNeeded: {...} }
            // when the conversation needs at least one key approved before the
            // OMEMO encrypt step can succeed. Mirrors Android's TrustKeysActivity
            // flow: show dialog, on approve apply trust, then retry the send.
            if (result && result.trustKeysNeeded) {
                const approved = await this._showTrustKeysDialog(result.trustKeysNeeded);
                if (!approved) {
                    // User cancelled — remove the optimistic bubble; the
                    // caller (chat.js send()) is told the send didn't go
                    // through so it keeps the text in the input.
                    optimistic.remove();
                    return false;
                }
                result = await sendFn();
                if (result && result.trustKeysNeeded) {
                    // Should not happen — keys were just approved.
                    throw new Error('Trust gate still firing after approval');
                }
            }
            optimistic.commitAck(result);
            return true;
        } catch (err) {
            // Pre-wire fail-fast (the socket was known-dead BEFORE the frame
            // was written — zero duplicate risk): park the clock bubble in
            // the outbox and flush on 'connected', instead of burning the
            // whole retry ladder inside the same outage and stranding a dead
            // failed bubble the reconnect would have delivered.
            if (err?.neverSent && optimistic) {
                this._queueOutboxSend(conversationUuid, optimistic);
                return true;
            }
            // Auto-retry up to 3 times before flipping the bubble to failed.
            // Re-uses the optimistic bubble + snapshot sendFn (which keeps
            // the reply quote and the PM target the first attempt had).
            let sent = false;
            if (optimistic) {
                for (let attempt = 1; attempt <= 3 && !sent; attempt++) {
                    await new Promise(r => setTimeout(r, attempt * 1000));
                    try {
                        const retryResult = await optimistic.sendFn();
                        if (retryResult && retryResult.trustKeysNeeded) {
                            // Server still gating — fall through to the failed
                            // bubble so the user sees the "tap to retry" hint.
                            break;
                        }
                        optimistic.commitAck(retryResult);
                        sent = true;
                    } catch {}
                }
                if (!sent) optimistic.fail();
            } else {
                // Failed before the bubble was painted (e.g. quote fetch
                // threw synchronously) — legacy failed bubble.
                this.store.addMessage(conversationUuid, {
                    uuid: 'failed-' + Date.now(),
                    body, timestamp: Date.now(), status: 3,
                    msgType: 0
                });
            }
            // Either way, treat this as "the input field shouldn't be
            // cleared automatically" — the user can tap retry on the
            // failed bubble. If they do want a fresh attempt they have
            // their text still in the input.
            return sent;
        }
    }

    _refreshUploadStatus(targetConvUuid) {
        const inflight = this._uploadsInFlight;
        const bar = document.getElementById('upload-progress-bar');
        if (!inflight || inflight.size === 0) {
            if (bar) bar.style.display = 'none';
            this.chatView.clearStatusMessage();
            return;
        }
        // The upload bar + status row sit inside the (single) chat panel, so
        // they have to be hidden whenever the user has navigated to a chat
        // other than the one the upload is targeting — otherwise the progress
        // would visually "follow" the user across every conversation.
        const visibleUuid = targetConvUuid ?? this.state.currentConversation?.uuid;
        const entries = [...inflight.values()].filter(e =>
            !e.convUuid || e.convUuid === visibleUuid);
        if (entries.length === 0) {
            if (bar) bar.style.display = 'none';
            this.chatView.clearStatusMessage();
            return;
        }
        let totalProgress = entries.reduce((sum, e) => sum + (e.progress || 0), 0) / entries.length;
        let phase = entries[0]?.phase || 'reading';
        // While the phone is transcoding the video we're uploading, show that
        // instead of a stuck "Uploading to server 0%" (the server upload hasn't
        // started yet). Keyed by the active upload's message uuid.
        if (this._transcodingUuid && this._transcodingUuid === this._uploadMessageUuid) {
            phase = 'transcoding';
            totalProgress = this._transcodePct || 0;
        }
        // Voice notes only become m4a once the phone has re-encoded them, i.e.
        // by the server-upload phase; before that the displayed name keeps the
        // recorded container (oga/webm) it actually carries to the phone.
        const fileName = entries
            .map(e => (phase === 'server' && e.nameM4a) ? e.nameM4a : e.name)
            .join(', ');
        const pct = Math.round(totalProgress * 100);
        const label = phase === 'transcoding'
            ? fileName + ' — Compressing video ' + pct + '%'
            : phase === 'server'
            ? fileName + ' — Uploading to server ' + pct + '%'
            : phase === 'phone'
            ? fileName + ' — Sending to phone ' + pct + '%'
            : fileName + ' — Reading...';
        // Progress bar sits as a sibling immediately before compose so it
        // takes real space in the flex layout (matches the status row
        // placement above) and never overlaps the last message bubble.
        let barEl = bar;
        if (!barEl) {
            barEl = document.createElement('div');
            barEl.id = 'upload-progress-bar';
            barEl.style.cssText = 'height:3px;background:var(--surface-variant);';
            const fill = document.createElement('div');
            fill.id = 'upload-progress-fill';
            fill.style.cssText = 'height:100%;background:var(--primary);transition:width 0.2s;width:0%';
            barEl.appendChild(fill);
        }
        // Anchor the fill above whichever input bar is visible (recording bar
        // while recording, else compose) so it never drops below it.
        const compose = document.getElementById('compose');
        const recBar = document.getElementById('recording-bar');
        const inputAnchor = (recBar && getComputedStyle(recBar).display !== 'none')
            ? recBar : compose;
        if (inputAnchor && inputAnchor.parentNode && barEl.nextSibling !== inputAnchor) {
            inputAnchor.parentNode.insertBefore(barEl, inputAnchor);
        }
        barEl.style.display = 'block';
        const fill = document.getElementById('upload-progress-fill');
        if (fill) fill.style.width = Math.round(totalProgress * 100) + '%';
        const uploadIcon = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M9 16h6v-6h4l-7-7-7 7h4zm-4 2h14v2H5z"/></svg>';
        this.chatView.appendStatusMessage(label, uploadIcon, () => this._cancelAllUploads());
    }

    /**
     * Resume the upload-to-server progress bar after a retry. The phone
     * re-runs its HTTP upload from scratch and re-emits {@code
     * uploadProgress} pushes for the same message UUID, plus a terminal
     * status push (SEND or SEND_FAILED) when it's done — both already
     * routed in the existing handlers. All we need to do is restore
     * the JS-side tracking state that {@code sendFile()}'s finally
     * cleared, and run a poll loop that updates the bar entry from
     * {@code _serverUploadProgress}.
     */
    _beginServerUploadTracking(msg) {
        if (!msg || !msg.uuid) return;
        if (!this._uploadsInFlight) this._uploadsInFlight = new Map();
        const uploadId = 'resend-' + msg.uuid + '-' + Date.now();
        const label = msg.fileName || msg.mimeType || 'File';
        this._uploadsInFlight.set(uploadId, {
            name: label, progress: 0, phase: 'server',
            convUuid: msg.conversationUuid || msg.convUuid,
        });
        this._uploadMessageUuid = msg.uuid;
        this._serverUploadProgress = 0;
        this._transcodingUuid = null;
        this._transcodePct = 0;
        this._refreshUploadStatus();
        const interval = setInterval(() => {
            if (!this._uploadsInFlight || !this._uploadsInFlight.has(uploadId)) {
                clearInterval(interval);
                return;
            }
            if (this._serverUploadProgress >= 1.0) {
                clearInterval(interval);
                this._uploadsInFlight.delete(uploadId);
                this._refreshUploadStatus();
                return;
            }
            const e = this._uploadsInFlight.get(uploadId);
            if (e) { e.progress = this._serverUploadProgress; e.phase = 'server'; }
            this._refreshUploadStatus();
        }, 300);
        // Safety: same 5-minute ceiling sendFile() uses, so a phone that
        // never reports completion (crash, lost connection) doesn't leave
        // the bar wedged forever.
        setTimeout(() => {
            clearInterval(interval);
            if (this._uploadsInFlight?.has(uploadId)) {
                this._uploadsInFlight.delete(uploadId);
                this._refreshUploadStatus();
            }
        }, 300000);
    }

    /**
     * Read a File and base64-encode it for upload, OFF the main thread via a
     * Worker so a large attachment doesn't freeze the UI. Reports read progress
     * (the 0–10% phase) on the upload entry and resolves with the raw base64
     * (no data: prefix). Falls back to a main-thread FileReader if Workers
     * aren't available or the worker fails. Cancel is wired through the upload
     * entry (terminate the worker + reject), matching the old reader.abort path.
     */
    _encodeFileToBase64(file, uploadId) {
        const setProgress = (loaded, total) => {
            const entry = this._uploadsInFlight.get(uploadId);
            if (entry) {
                entry.progress = (total ? loaded / total : 0) * 0.1;
                entry.phase = 'reading';
            }
            this._refreshUploadStatus();
        };
        let worker = null;
        try {
            worker = new Worker(
                    'src/workers/file-encode-worker.js'
                    + (this._loadedVersion ? '?v=' + this._loadedVersion : ''));
        } catch {
            worker = null;
        }
        if (!worker) {
            return this._encodeFileMainThread(file, uploadId);
        }
        return new Promise((resolve, reject) => {
            let settled = false;
            const finish = (fn, arg) => {
                if (settled) return;
                settled = true;
                try { worker.terminate(); } catch {}
                fn(arg);
            };
            const entry = this._uploadsInFlight.get(uploadId);
            if (entry) {
                entry.worker = worker;
                // Let _cancelAllUploads settle this promise when it terminates
                // the worker — otherwise the await would hang on cancel.
                entry.cancelEncode = () => finish(reject, new Error('Upload cancelled'));
            }
            worker.onmessage = (e) => {
                const m = e.data || {};
                if (m.type === 'progress') {
                    setProgress(m.loaded, m.total);
                } else if (m.type === 'done') {
                    const en = this._uploadsInFlight.get(uploadId);
                    if (en) { en.progress = 0.1; en.phase = 'phone'; en.worker = null; en.cancelEncode = null; }
                    this._refreshUploadStatus();
                    finish(resolve, m.base64);
                } else if (m.type === 'error') {
                    // Worker-side failure → retry on the main thread.
                    finish(() => {}, undefined);
                    this._encodeFileMainThread(file, uploadId).then(resolve, reject);
                }
            };
            worker.onerror = () => {
                finish(() => {}, undefined);
                this._encodeFileMainThread(file, uploadId).then(resolve, reject);
            };
            worker.postMessage({ type: 'encode', file });
        });
    }

    /** Main-thread fallback for _encodeFileToBase64 (older browsers / worker
     *  failure). Same progress + cancel semantics via the FileReader handle. */
    _encodeFileMainThread(file, uploadId) {
        return new Promise((resolve, reject) => {
            const reader = new FileReader();
            const initialEntry = this._uploadsInFlight.get(uploadId);
            if (initialEntry) initialEntry.reader = reader;
            reader.onprogress = (e) => {
                if (e.lengthComputable) {
                    const entry = this._uploadsInFlight.get(uploadId);
                    if (entry) { entry.progress = (e.loaded / e.total) * 0.1; entry.phase = 'reading'; }
                    this._refreshUploadStatus();
                }
            };
            reader.onload = () => {
                const entry = this._uploadsInFlight.get(uploadId);
                if (entry) { entry.progress = 0.1; entry.phase = 'phone'; }
                this._refreshUploadStatus();
                resolve(reader.result.split(',')[1]);
            };
            reader.onerror = reject;
            reader.onabort = () => reject(new Error('Upload cancelled'));
            reader.readAsDataURL(file);
        });
    }

    _cancelAllUploads() {
        if (!this._uploadsInFlight) return;
        // Mark every in-flight upload as cancelled and abort whatever
        // sub-resource we have a handle on (the FileReader). The upload
        // task's own checkpoints look at `entry.cancelled` before
        // emitting the message into the chat, so a cancel taken mid-read
        // doesn't leave a phantom bubble behind.
        for (const entry of this._uploadsInFlight.values()) {
            entry.cancelled = true;
            if (entry.reader) {
                try { entry.reader.abort(); } catch {}
            }
            // Off-thread encode: stop the worker and reject its pending promise
            // so the awaiting sendFile unwinds (the worker can't otherwise be
            // aborted mid-read like a FileReader).
            if (entry.cancelEncode) {
                try { entry.cancelEncode(); } catch {}
                entry.cancelEncode = null;
            } else if (entry.worker) {
                try { entry.worker.terminate(); } catch {}
            }
        }
        this._uploadsInFlight.clear();
        // Phase 3 (phone → server HTTP upload) keeps running on the
        // phone after we drop the JS-side state. Tell the phone to
        // cancel the transmission for the message UUID we just got
        // back from sendFileEnd — same path as the chat-screen "Cancel
        // transmission" action on Android.
        if (this._uploadMessageUuid && this.protocol?.cancelUpload) {
            this.protocol.cancelUpload(this._uploadMessageUuid).catch(() => {});
        }
        this._uploadMessageUuid = null;
        this._serverUploadProgress = 0;
        this._transcodingUuid = null;
        this._transcodePct = 0;
        this._refreshUploadStatus();
    }

    _confirmSendPastedImage(file) {
        const url = URL.createObjectURL(file);
        const sizeKb = Math.round(file.size / 1024);
        const sizeLabel = sizeKb >= 1024 ? (sizeKb / 1024).toFixed(1) + ' MB' : sizeKb + ' KB';
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = '460px';
        const h = document.createElement('h3');
        h.textContent = 'Send pasted image?';
        h.style.margin = '0';
        const img = document.createElement('img');
        img.src = url;
        img.style.maxWidth = '100%';
        img.style.maxHeight = '50vh';
        img.style.borderRadius = '8px';
        img.style.display = 'block';
        img.style.margin = '0 0 12px';
        const info = document.createElement('p');
        info.textContent = sizeLabel;
        // Header row: title on the left, view-once "(1)" toggle (OMEMO-only)
        // pinned top-right.
        let viewOnce = false;
        const headerRow = document.createElement('div');
        headerRow.style.display = 'flex';
        headerRow.style.alignItems = 'center';
        headerRow.style.justifyContent = 'space-between';
        headerRow.style.marginBottom = '12px';
        headerRow.appendChild(h);
        if ((this.state.currentConversation?.encryption || 0) === 5
                && canViewOnceMedia(file.type)) {
            const vo = document.createElement('button');
            vo.type = 'button';
            vo.className = 'drop-confirm-vo';
            vo.title = 'One-time view';
            vo.innerHTML = viewOnceIconSvg(28);
            vo.addEventListener('click', async () => {
                // Disabling never queries.
                if (viewOnce) { viewOnce = false; vo.classList.remove('active'); return; }
                // Enabling → Feature Guard gate (same as the drop-confirm toggle).
                if (vo.dataset.gating === '1') return;
                vo.dataset.gating = '1';
                let ok = false;
                try { ok = await this._gateViewOnce(this.state.currentConversation?.uuid); }
                catch (err) {}
                finally { delete vo.dataset.gating; }
                if (ok) { viewOnce = true; vo.classList.add('active'); }
            });
            headerRow.appendChild(vo);
        }
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancel = document.createElement('button');
        cancel.className = 'clear-dialog-btn';
        cancel.textContent = 'Cancel';
        const send = document.createElement('button');
        send.className = 'clear-dialog-btn confirm';
        send.textContent = 'Send';
        const close = () => { overlay.remove(); URL.revokeObjectURL(url); document.removeEventListener('keydown', keyHandler); };
        const doSend = () => {
            close();
            if (this.state.currentConversation) {
                this._enqueueFileSend(this.state.currentConversation.uuid, file, viewOnce);
            }
        };
        const keyHandler = (e) => {
            if (e.key === 'Enter') { e.preventDefault(); doSend(); }
            else if (e.key === 'Escape') { e.preventDefault(); close(); }
        };
        document.addEventListener('keydown', keyHandler);
        cancel.addEventListener('click', close);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) close(); });
        send.addEventListener('click', doSend);
        buttons.appendChild(cancel);
        buttons.appendChild(send);
        dialog.appendChild(headerRow);
        dialog.appendChild(img);
        dialog.appendChild(info);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
    }

    /**
     * Chain a file send onto the single shared upload queue. chat.js loops
     * over selected files and calls onFileAttach per file; if we let those
     * run in parallel they'd all show as in-flight uploads at once and
     * trample each other's phone-side chunked-upload state. Sequencing
     * here means file 2's read+chunk+server-upload only begins once file
     * 1's full pipeline (including phone→server upload) has finished —
     * matches what the user sees with a single attach: one bubble at a
     * time, one progress indicator at a time. A per-file failure is
     * swallowed so the rest of the batch still goes.
     */
    _enqueueFileSend(conversationUuid, file, viewOnce = false) {
        if (!this._fileSendQueue) this._fileSendQueue = Promise.resolve();
        this._fileSendQueue = this._fileSendQueue.then(
            () => this.sendFile(conversationUuid, file, viewOnce)
                .catch(err => console.warn('sendFile failed:', err)));
        return this._fileSendQueue;
    }

    /** Pre-scale an image before the metered upload when the phone's picture
     *  policy would downscale it on arrival anyway — a 6MB camera JPEG
     *  becomes a few hundred KB phone-side, so ~90% of the relay transfer is
     *  discarded otherwise. Mirrors attachImageToConversation's exceptions:
     *  never for GIFs, never in Original mode (or when the policy is unknown
     *  — old APK), never for unusual aspect ratios (>21:9 — the phone sends
     *  those uncompressed as files), and a no-op when the image already fits
     *  maxEdge. Canvas re-encode also strips EXIF/GPS, matching the phone's
     *  strip-on-compress. Returns the original file on any failure. */
    async _preScaleImageForUpload(file) {
        try {
            const s = this.settings || {};
            if (!s.pictureCompression || s.pictureCompression === 'original') return file;
            if (!/^image\/(jpeg|png|webp)$/.test(file.type || '')) return file;
            const maxEdge = s.pictureMaxEdge > 0 ? s.pictureMaxEdge : 1600;
            const quality = (s.pictureQuality > 0 ? s.pictureQuality : 75) / 100;
            const bmp = await createImageBitmap(file, { imageOrientation: 'from-image' });
            try {
                const w = bmp.width, h = bmp.height;
                if (!w || !h) return file;
                const ratio = h / w;
                if (ratio > 21 / 9 || ratio < 9 / 21) return file; // unusualBounds
                if (w <= maxEdge && h <= maxEdge) return file;
                const scale = maxEdge / Math.max(w, h);
                const cw = Math.round(w * scale), ch = Math.round(h * scale);
                const canvas = document.createElement('canvas');
                canvas.width = cw; canvas.height = ch;
                canvas.getContext('2d').drawImage(bmp, 0, 0, cw, ch);
                const blob = await new Promise(res =>
                        canvas.toBlob(res, 'image/jpeg', quality));
                if (!blob || !blob.size || blob.size >= file.size) return file;
                return new File([blob],
                        (file.name || 'image').replace(/\.(png|webp)$/i, '.jpg'),
                        { type: 'image/jpeg' });
            } finally {
                try { bmp.close(); } catch {}
            }
        } catch {
            return file;
        }
    }

    async sendFile(conversationUuid, file, viewOnce = false) {
        // Flip back to the latest slice if parked on a search-jump
        // context window so the upload's eventual message bubble shows
        // up in context, not silently swallowed by appendMessage's
        // historical-view gate.
        if (this.chatView?._historicalView) {
            await this._exitHistoricalView();
        }
        // Pre-scale camera-size images before paying for the metered upload
        // (no-op for non-images / Original mode / old APKs — see above).
        file = await this._preScaleImageForUpload(file);
        if (!this._uploadsInFlight) this._uploadsInFlight = new Map();
        const uploadId = 'u-' + Date.now() + '-' + Math.random().toString(36).slice(2, 6);
        // Browsers report an empty File.type for some files (notably .tar.gz);
        // infer it from the extension so the bubble icon/label and the type sent
        // to the phone are correct instead of an empty "[?] Open file".
        const fileMime = file.type || guessMimeFromFilename(file.name) || 'application/octet-stream';
        const sizeKb = Math.round(file.size / 1024);
        const sizeLabel = sizeKb >= 1024 ? (sizeKb / 1024).toFixed(1) + ' MB' : sizeKb + ' KB';
        // Opus voice notes (webm/ogg) get re-encoded to m4a by the phone, so the
        // *server* phase shows the destination name; before that it's still the
        // recorded container being carried to the phone. Precompute both forms
        // so the size suffix is never caught by an extension swap.
        const convertsToM4a = !!(file.type && file.type.startsWith('audio/')
            && /^voice-/i.test(file.name) && !/\.m4a$/i.test(file.name));
        this._uploadsInFlight.set(uploadId, {
            name: file.name + ' (' + sizeLabel + ')',
            nameM4a: convertsToM4a
                ? file.name.replace(/\.[^.]+$/, '.m4a') + ' (' + sizeLabel + ')'
                : null,
            progress: 0, phase: 'reading',
            convUuid: conversationUuid,
        });
        this._serverUploadProgress = 0;
        this._uploadMessageUuid = null;
        this._transcodingUuid = null;
        this._transcodePct = 0;
        this._refreshUploadStatus();
        try {
            // Phase 1: Read + base64-encode the file. Done in a Worker so a
            // large file doesn't freeze the UI (see _encodeFileToBase64); falls
            // back to a main-thread FileReader when Workers are unavailable.
            const base64 = await this._encodeFileToBase64(file, uploadId);
            // Bail if the user cancelled while we were reading — keep the
            // upload task from poking the chat with a half-baked bubble.
            if (this._uploadsInFlight.get(uploadId)?.cancelled
                    || !this._uploadsInFlight.has(uploadId)) {
                return;
            }
            // Phase 2: Send to phone in chunks
            const entry = this._uploadsInFlight.get(uploadId);
            const aborted = () => !!(entry && entry.cancelled)
                    || !this._uploadsInFlight.has(uploadId);
            let fileResult = await this.protocol.sendFileChunked(
                conversationUuid, file.name, fileMime, base64,
                (chunkProgress) => {
                    if (entry) { entry.progress = 0.1 + chunkProgress * 0.9; entry.phase = 'phone'; }
                    this._refreshUploadStatus();
                },
                aborted,
                viewOnce
            );
            // Trust-keys gate: same flow as sendTextMessage. Server replies
            // {ok:false, trustKeysNeeded:{...}} from sendFileEnd when keys
            // aren't trusted; show the dialog, then retry.
            if (fileResult && fileResult.trustKeysNeeded) {
                const approved = await this._showTrustKeysDialog(fileResult.trustKeysNeeded);
                if (!approved) {
                    throw new Error('Trust keys not approved');
                }
                // The phone keeps the staged bytes across the gate — retry
                // just the end frame instead of re-crossing the metered link
                // with the whole file. Falls back to the full re-upload when
                // the staged copy is gone (old APK, 5-min expiry, restart).
                let retried = null;
                if (fileResult._uploadId) {
                    try {
                        retried = await this.protocol.retryFileEnd(fileResult._uploadId);
                    } catch {}
                    if (retried && retried.trustKeysNeeded) {
                        throw new Error('Trust gate still firing after approval');
                    }
                }
                fileResult = retried || await this.protocol.sendFileChunked(
                    conversationUuid, file.name, fileMime, base64,
                    (chunkProgress) => {
                        if (entry) { entry.progress = 0.1 + chunkProgress * 0.9; entry.phase = 'phone'; }
                        this._refreshUploadStatus();
                    },
                    aborted,
                    viewOnce
                );
            }
            // Phase 1 complete — reset for Phase 2
            if (entry) { entry.progress = 0; entry.phase = 'server'; }
            this._uploadMessageUuid = fileResult?.messageUuid || null;
            this._refreshUploadStatus();
            // We already hold the exact bytes we just uploaded — keep them keyed
            // by the phone's message UUID so opening this file later is instant
            // and never re-fetches it back from the phone over the relay (a 96 MB
            // apk round-trip that otherwise hangs / times out). _getOrFetchMedia
            // checks _mediaBlobCache first, and the IndexedDB copy survives reload.
            if (this._uploadMessageUuid) {
                try {
                    this._putMediaBlob(this._uploadMessageUuid, {
                        blobUrl: URL.createObjectURL(file),
                        mimeType: file.type || 'application/octet-stream',
                    });
                    this.cache.storeMedia(this._uploadMessageUuid, file,
                            file.type || 'application/octet-stream').catch(() => {});
                } catch {}
            }
            // Insert the "sending" bubble NOW (right after Phase 2 ends),
            // not after Phase 3. Matches Android: the file row appears
            // with a clock icon the moment the phone has the file, and
            // flips to a sent-check / red-error as the server upload
            // succeeds or is cancelled. The phone's existing status
            // pushes (relayMessageStatus → type:"status") drive those
            // transitions because the bubble now exists in the store
            // with the same UUID as the phone-side Message.
            if (this._uploadMessageUuid) {
                const sendingMsg = {
                    uuid: this._uploadMessageUuid,
                    body: '',
                    timestamp: Date.now(),
                    status: 1,    // STATUS_UNSEND → renders as clock
                    encryption: this.state.currentConversation?.encryption || 0,
                    hasMedia: true,
                    mimeType: fileMime,
                    // We already know the uploaded file's size — set it now so a
                    // generic "Open file" bubble shows the size immediately
                    // instead of blank until the phone's echo arrives.
                    fileSize: formatFileSize(file.size) || undefined,
                    viewOnce: !!viewOnce,
                };
                if (file.type.startsWith('image/')) {
                    let displayBase64 = base64;
                    try {
                        const normalized = await this._normalizeImageOrientation(file);
                        if (normalized && normalized !== file) {
                            displayBase64 = await new Promise((resolve, reject) => {
                                const r = new FileReader();
                                r.onload = () => resolve(r.result.split(',')[1]);
                                r.onerror = reject;
                                r.readAsDataURL(normalized);
                            });
                        }
                    } catch {}
                    sendingMsg.imageData = displayBase64;
                } else if (file.type.startsWith('video/')
                        || file.type.startsWith('audio/')) {
                    sendingMsg.mediaData = base64;
                }
                this.store.addMessage(conversationUuid, sendingMsg);
                this.chatView?._scrollToBottom(true);
                // Optimistically bump the sidebar row: media preview + jump to
                // the top now, instead of waiting for the phone's echo / next
                // loadConversations. Mirrors the text-send path, including the
                // order-bump grace against stale payloads.
                const convInList =
                        this.state.conversations?.find(c => c.uuid === conversationUuid);
                if (convInList) {
                    convInList.draft = null;
                    convInList.isTyping = false;
                    convInList.typingLabel = '';
                    this._clearTyping(convInList.uuid);
                    convInList.lastMessage = {
                        uuid: sendingMsg.uuid,
                        body: '',
                        timestamp: sendingMsg.timestamp,
                        status: sendingMsg.status,
                        hasMedia: true,
                        mimeType: fileMime,
                    };
                    convInList.sortTime = sendingMsg.timestamp;
                    convInList.unread = 0; // sending implies we're caught up here
                    if (!this._pendingOrderBump) this._pendingOrderBump = new Map();
                    this._pendingOrderBump.set(
                            convInList.uuid, { ts: sendingMsg.timestamp, at: Date.now() });
                    this.convList?.update(this.state.conversations);
                    this._syncTitleUnreadCount();
                }
            }
            // Phase 3: Wait for phone → server upload (drives the
            // progress bar percentage; bubble status is handled by the
            // phone-side status pushes).
            if (this._uploadMessageUuid) {
                await new Promise((resolve) => {
                    const checkDone = setInterval(() => {
                        if (this._serverUploadProgress >= 1.0 || !this._uploadsInFlight.has(uploadId)) {
                            clearInterval(checkDone);
                            resolve();
                        } else {
                            const e = this._uploadsInFlight.get(uploadId);
                            if (e) { e.progress = this._serverUploadProgress; e.phase = 'server'; }
                            this._refreshUploadStatus();
                        }
                    }, 300);
                    setTimeout(() => { clearInterval(checkDone); resolve(); }, 300000);
                });
            }
            if (entry) { entry.progress = 1.0; }
            this._refreshUploadStatus();
        } catch (err) {
            console.warn('File upload failed:', err);
        } finally {
            this._uploadsInFlight.delete(uploadId);
            this._refreshUploadStatus();
        }
    }


    _initTheme() {
        const saved = localStorage.getItem('theme');
        if (saved === 'dark') {
            document.documentElement.setAttribute('data-theme', 'dark');
        } else if (saved === 'light') {
            document.documentElement.setAttribute('data-theme', 'light');
        }
        // else: no attribute = follow system (prefers-color-scheme)
        this._updateThemeIcon();
    }

    _toggleTheme() {
        const current = document.documentElement.getAttribute('data-theme');
        const isDark = current === 'dark' ||
            (!current && window.matchMedia('(prefers-color-scheme: dark)').matches);
        const next = isDark ? 'light' : 'dark';
        document.documentElement.setAttribute('data-theme', next);
        localStorage.setItem('theme', next);
        this._updateThemeIcon();
    }

    _updateThemeIcon() {
        const current = document.documentElement.getAttribute('data-theme');
        const isDark = current === 'dark' ||
            (!current && window.matchMedia('(prefers-color-scheme: dark)').matches);
        const lightIcon = document.getElementById('theme-icon-light');
        const darkIcon = document.getElementById('theme-icon-dark');
        if (lightIcon) lightIcon.style.display = isDark ? 'block' : 'none';
        if (darkIcon) darkIcon.style.display = isDark ? 'none' : 'block';
    }

    /**
     * Let the user drag the conversation-list sidebar wider (desktop only).
     * The current 420px width is the minimum; drag the right edge to widen up
     * to ~60% of the window. The chosen width persists in localStorage. On
     * mobile the sidebar is full-width and the handle is hidden by CSS.
     */
    _setupSidebarResize() {
        const sidebar = document.getElementById('main-view');
        const container = document.getElementById('app-container');
        if (!sidebar || !container) return;
        const MIN = 420;
        const maxW = () => Math.max(MIN, Math.min(900, Math.round(window.innerWidth * 0.6)));
        const apply = (w) => {
            container.style.setProperty('--sidebar-width',
                Math.max(MIN, Math.min(maxW(), Math.round(w))) + 'px');
        };
        const saved = parseInt(localStorage.getItem('sidebarWidth') || '', 10);
        if (saved && saved > MIN) apply(saved);

        let handle = sidebar.querySelector('.sidebar-resize-handle');
        if (!handle) {
            handle = document.createElement('div');
            handle.className = 'sidebar-resize-handle';
            handle.setAttribute('aria-hidden', 'true');
            sidebar.appendChild(handle);
        }
        let dragging = false;
        let dragLeft = 0;      // sidebar's left edge, cached at drag start
        let pendingW = null;   // latest pointer width, applied once per frame
        let rafId = null;
        const flush = () => {
            rafId = null;
            if (pendingW != null) apply(pendingW);
        };
        const onMove = (e) => {
            if (!dragging) return;
            // Cache the left edge once and batch to one apply() per frame — reading
            // getBoundingClientRect() + writing the width var on every pointermove
            // thrashes layout, which made shrinking (it repaints the larger chat
            // panel) lag behind the cursor like an animation.
            pendingW = e.clientX - dragLeft;
            if (rafId == null) rafId = requestAnimationFrame(flush);
        };
        const onUp = (e) => {
            if (!dragging) return;
            dragging = false;
            if (rafId != null) { cancelAnimationFrame(rafId); rafId = null; }
            if (pendingW != null) { apply(pendingW); pendingW = null; }
            document.body.classList.remove('resizing-sidebar');
            try { handle.releasePointerCapture(e.pointerId); } catch {}
            window.removeEventListener('pointermove', onMove);
            window.removeEventListener('pointerup', onUp);
            try {
                localStorage.setItem('sidebarWidth',
                    String(Math.round(sidebar.getBoundingClientRect().width)));
            } catch {}
        };
        handle.addEventListener('pointerdown', (e) => {
            e.preventDefault();
            dragging = true;
            dragLeft = sidebar.getBoundingClientRect().left;
            try { handle.setPointerCapture(e.pointerId); } catch {}
            document.body.classList.add('resizing-sidebar');
            window.addEventListener('pointermove', onMove);
            window.addEventListener('pointerup', onUp);
        });
    }

    // Lazily wire the emoji picker on first open (catalog fetch + grid build).
    // Idempotent: returns the same in-flight/settled promise on repeat calls.
    _ensureEmojiPicker() {
        if (!this._emojiPickerReady) {
            this._emojiPickerReady = initEmojiPicker(this._emojiSelectHandler);
        }
        return this._emojiPickerReady;
    }

    _closeEmojiPicker() {
        const picker = document.getElementById('emoji-picker');
        this._emojiReactionTarget = null;
        const search = document.getElementById('emoji-search');
        if (search) search.value = '';
        resetEmojiPicker();
        picker.style.display = 'none';
        picker.style.position = '';
        picker.style.top = '';
        picker.style.left = '';
        picker.style.bottom = '';
        picker.style.transform = '';
    }

    // ===== SEARCH =====

    async _performSearch(query, conversationUuid) {
        if (!this.protocol) return;
        // Versioned so a late protocol.search() reply doesn't stomp the
        // panel after the user cleared the input (× button) or started a
        // newer search. Bumped here and in the empty-query branch of the
        // input handler; the reply is only honoured if it matches.
        const version = this._searchVersion = (this._searchVersion || 0) + 1;
        // Show a loading placeholder immediately so the panel doesn't
        // feel hung while the phone is running FTS + MAM. Replaced by
        // the real results panel in _showSearchResults.
        this._showSearchLoading();
        try {
            const data = await this.protocol.search(query, conversationUuid);
            if (this._searchVersion !== version) return;
            const results = data.results || [];
            this._showSearchResults(results, query, conversationUuid);
        } catch (err) {
            if (this._searchVersion !== version) return;
            console.error('Search failed:', err);
            this._showSearchError();
        }
    }

    _showSearchLoading() {
        const convList = document.getElementById('conversation-list');
        if (!convList) return;
        let container = document.getElementById('search-results');
        if (!container) {
            container = document.createElement('div');
            container.id = 'search-results';
            container.className = 'search-results';
            convList.parentElement.appendChild(container);
        }
        // Strip any leftover sections from a previous result render
        // BUT preserve the existing spinner element so its CSS spin
        // animation doesn't restart on every keystroke. The user kept
        // seeing the spinner "jump back" because each input event
        // recreated the node.
        Array.from(container.children).forEach((el) => {
            if (!el.classList.contains('search-loading')) el.remove();
        });
        this._ensureSearchSpinnerLast(container);
    }

    _ensureSearchSpinnerLast(container) {
        let spinner = container.querySelector('.search-loading');
        if (!spinner) {
            spinner = document.createElement('div');
            spinner.className = 'search-loading';
            spinner.innerHTML =
                    '<div class="spinner"></div><span>Searching…</span>';
            container.appendChild(spinner);
            return spinner;
        }
        // Only re-append (which detaches+reattaches the node and
        // restarts the CSS animation) if the spinner isn't already the
        // last child. Stable position → continuous spin.
        if (container.lastChild !== spinner) {
            container.appendChild(spinner);
        }
        return spinner;
    }

    _removeSearchSpinner(container) {
        container.querySelector('.search-loading')?.remove();
    }

    _showSearchError() {
        // Make sure the conv-list isn't stuck in the hide-everything
        // loading state if the API call errors out.
        this.convList?.setSearchLoading?.(false);
        const container = document.getElementById('search-results');
        if (container) {
            container.innerHTML = '<div class="empty-state">Search failed</div>';
        }
    }

    async _showSearchResults(results, query, conversationUuid) {
        const convList = document.getElementById('conversation-list');
        const scoped = !!conversationUuid;

        // Filter the existing conversation list in place — matching rows stay
        // visible, non-matching rows hide. No separate "Chats" section in
        // #search-results because the conv list itself IS the chats list.
        const q = query.toLowerCase();
        // Release the search-loading flag set in the input handler so
        // _filterConvList can actually reveal matching rows; otherwise
        // setSearchLoading(true) would keep them all hidden.
        this.convList?.setSearchLoading?.(false);
        // When scoped to a single chat ("Search messages" entry point) we
        // want messages only — hide the chat list entirely and skip both
        // the in-place filter and the contacts/groups roster sections.
        if (scoped) {
            if (convList) convList.style.display = 'none';
            const label = document.getElementById('chats-search-label');
            if (label) label.remove();
        } else {
            if (convList) convList.style.display = '';
            this._filterConvList(query);
        }

        let container = document.getElementById('search-results');
        if (!container) {
            container = document.createElement('div');
            container.id = 'search-results';
            container.className = 'search-results';
            convList.parentElement.appendChild(container);
        }
        // Clear *only* previous result sections, keep the spinner (it
        // was shown by _showSearchLoading before the API round-trip).
        // New sections get inserted before the spinner so it stays at
        // the bottom as content streams in.
        Array.from(container.children).forEach((el) => {
            if (!el.classList.contains('search-loading')) el.remove();
        });
        this._ensureSearchSpinnerLast(container);
        const insertBeforeSpinner = (el) => {
            const spinner = container.querySelector('.search-loading');
            if (spinner) container.insertBefore(el, spinner);
            else container.appendChild(el);
        };

        // Track JIDs already in the user's active chat list so the roster
        // augmentation below doesn't double-list a contact / bookmarked group
        // that's already shown in the (filtered) conv list above.
        const seenJids = new Set();
        for (const c of (this.state.conversations || [])) {
            if (c.jid) seenJids.add(c.jid.toLowerCase());
        }
        // Match display name + JID local part only — sharing one rule
        // across every web search path (chat list, contact picker, this
        // results popup) so typing "." doesn't pull in every contact
        // whose JID *domain* contains a dot (i.e. every contact).
        const localOf = (j) => {
            const s = (j || '');
            const at = s.indexOf('@');
            return (at >= 0 ? s.substring(0, at) : s).toLowerCase();
        };
        const matchingConvsCount = scoped ? 0 : (this.state.conversations || []).filter(c => {
            const name = (c.name || '').toLowerCase();
            return name.includes(q) || localOf(c.jid).includes(q);
        }).length;
        const renderRow = (item, onClick) => {
            const row = document.createElement('div');
            row.className = 'search-member-item';
            const avatar = document.createElement('div');
            avatar.className = 'search-member-avatar';
            const name = item.name || item.jid;
            this._paintAvatar(avatar, item, name,
                    item.isGroup ? name : (item.jid || name));
            // Same presence indicator as the chat-list / contact-picker
            // rows so an online roster contact reached through search has
            // the same green / yellow / red dot signal.
            const avatarWrap = wrapAvatarWithPresenceDot(
                    avatar, item.online, item.isGroup, item.presence);
            row.appendChild(avatarWrap);
            const nameEl = document.createElement('span');
            nameEl.className = 'search-member-name';
            nameEl.textContent = name;
            row.appendChild(nameEl);
            row.addEventListener('click', onClick);
            return row;
        };

        // After filtering matching active chats above, also append matches
        // from the roster (contacts) and bookmarked groups so the user can
        // search and open someone they haven't chatted with yet without
        // leaving the search bar.
        // Skipped entirely when the search is scoped to a single chat —
        // "Search messages" is supposed to return messages, not contacts.
        let rosterContactMatches = [];
        let rosterGroupMatches = [];
        if (!scoped) {
            try {
                const data = await this._getContacts();
                const matchesQuery = (item) => {
                    const n = (item.name || '').toLowerCase();
                    return n.includes(q) || localOf(item.jid).includes(q);
                };
                for (const contact of (data.contacts || [])) {
                    if (!contact.jid) continue;
                    if (seenJids.has(contact.jid.toLowerCase())) continue;
                    if (matchesQuery(contact)) rosterContactMatches.push(contact);
                }
                for (const group of (data.groups || [])) {
                    if (!group.jid) continue;
                    if (seenJids.has(group.jid.toLowerCase())) continue;
                    if (matchesQuery(group)) rosterGroupMatches.push(group);
                }
                rosterContactMatches.sort((a, b) =>
                    (a.name || a.jid).localeCompare(b.name || b.jid));
                rosterGroupMatches.sort((a, b) =>
                    (a.name || a.jid).localeCompare(b.name || b.jid));
            } catch (err) {
                console.error('Roster search fetch failed:', err);
            }
        }

        const appendRosterSection = (label, items, isGroup) => {
            if (items.length === 0) return;
            const section = document.createElement('div');
            section.className = 'search-section';
            const lbl = document.createElement('div');
            lbl.className = 'search-section-label';
            lbl.textContent = label;
            section.appendChild(lbl);
            // Roster sections are flushed immediately as they're ready
            // so the user sees the contact / group hits the instant the
            // fetchContacts response resolves, instead of waiting for
            // the whole results panel to materialise at once.
            for (const item of items) {
                section.appendChild(renderRow(
                    {
                        name: item.name || item.jid,
                        jid: item.jid,
                        avatar: item.avatar,
                        avatarHash: item.avatarHash,
                        online: item.online,
                        presence: item.presence,
                        isGroup,
                    },
                    async () => {
                        document.getElementById('search-input').value = '';
                        container.remove();
                        this._filterConvList('');
                        try {
                            const result = await this.protocol.startNewChat(
                                item.jid, item.account, isGroup);
                            if (result && result.ok) {
                                const conv = {
                                    uuid: result.uuid,
                                    name: result.name || item.name || item.jid,
                                    jid: result.jid || item.jid,
                                    account: result.account || item.account,
                                    mode: result.mode || (isGroup ? 1 : 0),
                                    encryption: result.encryption || 0,
                                    unread: 0,
                                    avatar: item.avatar,
                                    avatarHash: item.avatarHash,
                                };
                                this.openConversation(conv);
                                this.loadConversations();
                            }
                        } catch (err) {
                            console.error('Failed to open chat from search:', err);
                        }
                    }));
            }
            insertBeforeSpinner(section);
        };
        appendRosterSection('Contacts', rosterContactMatches, false);
        appendRosterSection('Groups', rosterGroupMatches, true);

        const totalRosterMatches = rosterContactMatches.length + rosterGroupMatches.length;
        if (results.length === 0 && matchingConvsCount === 0 && totalRosterMatches === 0) {
            this._removeSearchSpinner(container);
            container.innerHTML = '<div class="empty-state">No results found</div>';
            return;
        }

        if (results.length > 0) {
            const msgLabel = document.createElement('div');
            msgLabel.className = 'search-section-label';
            msgLabel.textContent = 'Messages';
            insertBeforeSpinner(msgLabel);
        }

        // Sort results newest-first so recent matches surface at the top —
        // matches what every messaging app's global search does and what
        // the user expects.
        results.sort((a, b) => (b.timestamp || 0) - (a.timestamp || 0));

        for (const r of results) {
            const el = document.createElement('div');
            el.className = 'search-result-item';

            const header = document.createElement('div');
            header.className = 'search-result-header';
            header.textContent = r.conversationName || r.conversationUuid;

            const body = document.createElement('div');
            body.className = 'search-result-body';
            // Highlight matching text
            const text = r.body || '';
            const lowerText = text.toLowerCase();
            const lowerQuery = query.toLowerCase();
            const idx = lowerText.indexOf(lowerQuery);
            if (idx >= 0) {
                const before = text.substring(Math.max(0, idx - 30), idx);
                const match = text.substring(idx, idx + query.length);
                const after = text.substring(idx + query.length, idx + query.length + 50);
                body.innerHTML = (idx > 30 ? '...' : '') +
                    this._escapeHtml(before) +
                    '<mark>' + this._escapeHtml(match) + '</mark>' +
                    this._escapeHtml(after);
            } else {
                body.textContent = text.substring(0, 80);
            }

            const time = document.createElement('div');
            time.className = 'search-result-time';
            time.textContent = new Date(r.timestamp).toLocaleDateString([], {
                month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit'
            });

            el.appendChild(header);
            el.appendChild(body);
            el.appendChild(time);

            el.addEventListener('click', () => {
                // Jump to the message — keep the search query and results
                // panel intact so the user can hop between match positions
                // without re-typing. Pass the timestamp so jump-to can
                // ask the phone to MAM-page older history into view when
                // the hit is outside the currently-loaded window.
                this._jumpToMessage(
                        r.conversationUuid, r.conversationName, r.uuid, r.timestamp);
            });

            insertBeforeSpinner(el);
        }
        // All sections rendered — drop the loading row.
        this._removeSearchSpinner(container);
    }

    /**
     * Scroll to and flash a message that's already rendered in the open chat.
     * Returns false when the message isn't in the DOM (caller can then load a
     * context window). Mirrors the flash used by _jumpToMessage, but does NOT
     * re-open the conversation — used for in-chat quote taps.
     */
    _flashLoadedMessage(msgUuid) {
        if (!this.chatView?.container) return false;
        const msgEl = this.chatView.container.querySelector(
                `[data-uuid="${msgUuid}"]`);
        if (!msgEl) return false;
        // If the message is already fully on screen, just flash it — don't
        // scroll (no jarring re-centre when the quoted message is right there).
        const cRect = this.chatView.container.getBoundingClientRect();
        const mRect = msgEl.getBoundingClientRect();
        if (mRect.top < cRect.top || mRect.bottom > cRect.bottom) {
            msgEl.scrollIntoView({ behavior: 'smooth', block: 'center' });
        }
        const target = msgEl.classList.contains('message-row')
                ? msgEl
                : (msgEl.closest('.message-row') || msgEl);
        target.classList.remove('flash-highlight');
        void target.offsetWidth;
        target.classList.add('flash-highlight');
        target.addEventListener(
                'animationend',
                () => target.classList.remove('flash-highlight'),
                { once: true });
        return true;
    }

    async _jumpToMessage(convUuid, convName, msgUuid, msgTimestamp) {
        // Find or create conversation object
        let conv = (this.state.conversations || []).find(c => c.uuid === convUuid);
        if (!conv) {
            conv = { uuid: convUuid, name: convName, mode: 0 };
        }
        await this.openConversation(conv);

        const tryFlash = () => {
            const msgEl = this.chatView.container.querySelector(
                    `[data-uuid="${msgUuid}"]`);
            if (!msgEl) return false;
            msgEl.scrollIntoView({ behavior: 'smooth', block: 'center' });
            const target = msgEl.classList.contains('message-row')
                    ? msgEl
                    : (msgEl.closest('.message-row') || msgEl);
            target.classList.remove('flash-highlight');
            void target.offsetWidth;
            target.classList.add('flash-highlight');
            target.addEventListener(
                    'animationend',
                    () => target.classList.remove('flash-highlight'),
                    { once: true });
            return true;
        };

        // Fast path: the hit might already be in the currently-loaded
        // window. Poll briefly so the openConversation's initial message
        // push gets a chance to land, then try.
        const fastPathDeadline = Date.now() + 500;
        const fastPath = () => {
            if (tryFlash()) return true;
            if (Date.now() < fastPathDeadline) {
                setTimeout(fastPath, 100);
                return false;
            }
            // Slow path: hit is outside the loaded window — single
            // round-trip to the phone for the slice of messages
            // centred on the target, then drop the chat into
            // historical-view mode showing that slice.
            this._loadJumpContext(convUuid, msgUuid);
            return false;
        };
        setTimeout(fastPath, 150);
    }

    async _loadJumpContext(convUuid, msgUuid) {
        if (!this.protocol?.loadMessagesAroundUuid) return;
        try {
            const data = await this.protocol.loadMessagesAroundUuid(convUuid, msgUuid);
            const messages = (data && data.messages) || [];
            if (!messages.length || !this.chatView) return;
            // Guard: user may have switched conversations while the
            // request was in flight.
            if (this.state.currentConversation?.uuid !== convUuid) return;
            this.chatView.enterHistoricalView(messages, msgUuid);
        } catch (err) {
            console.warn('loadMessagesAroundUuid failed', err);
        }
    }

    async _exitHistoricalView() {
        if (!this.chatView || !this.protocol) return;
        const convUuid = this.state.currentConversation?.uuid;
        if (!convUuid) return;
        // Flip the pill into a loading state up-front so the click has
        // immediate visual feedback — without this the button just sits
        // there reading "Back to chat" for however long the local-DB
        // fetch + DOM rebuild take, which read as "frozen".
        this._setJumpLatestPillLoading(true);
        try {
            const data = await this.protocol.fetchMessages(convUuid, -1, 50,
                    this._knownOwnAvatarHash(this.state.currentConversation?.account));
            const messages = (data && data.messages) || [];
            // Guard against conversation switch mid-fetch.
            if (this.state.currentConversation?.uuid !== convUuid) return;
            this.chatView.exitHistoricalView();
            this.chatView.setMessages(messages);
            this.chatView._scrollToBottom?.(true);
        } catch (err) {
            console.warn('exit historical view fetch failed', err);
            // Even on failure, drop the historical flag so the user
            // isn't stuck behind a stale pill.
            this.chatView.exitHistoricalView();
        } finally {
            // exitHistoricalView fired onHistoricalQueueChange(0) which
            // hid the pill via _renderJumpLatestPill, but we still want
            // the loading flag cleared so a future jump shows the right
            // label/state when the pill re-appears.
            this._setJumpLatestPillLoading(false);
        }
    }

    _setJumpLatestPillLoading(loading) {
        const btn = document.getElementById('jump-latest-btn');
        if (!btn) return;
        const label = btn.querySelector('.jump-latest-label');
        if (loading) {
            btn.disabled = true;
            btn.classList.add('loading');
            if (label) label.innerHTML = '<span class="spinner pill-spinner"></span>';
        } else {
            btn.disabled = false;
            btn.classList.remove('loading');
            // Don't reset the label text here — _renderJumpLatestPill
            // owns that on the next show.
        }
    }

    _renderJumpLatestPill(count) {
        const btn = document.getElementById('jump-latest-btn');
        if (!btn) return;
        const inHistorical = !!this.chatView?._historicalView;
        if (!inHistorical) {
            btn.style.display = 'none';
            return;
        }
        const label = btn.querySelector('.jump-latest-label');
        if (label) {
            label.textContent =
                    count > 0 ? `Back to chat (${count} new)` : 'Back to chat';
        }
        btn.style.display = 'flex';
    }

    _escapeHtml(text) {
        return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
    }

    // ===== VOICE RECORDING =====


    _updateSendMicBtn() {
        const input = document.querySelector('.compose-input');
        const btn = document.getElementById('send-mic-btn');
        if (!input || !btn) return;
        const hasText = input.value.trim().length > 0;
        const hasQuote = !!this._replyTo;
        const isWhisper = !!this._privateMessageTo;
        const iconSend = btn.querySelector('.icon-send');
        const iconMic = btn.querySelector('.icon-mic');
        let iconClose = btn.querySelector('.icon-close');
        // Create close icon if it doesn't exist
        if (!iconClose) {
            iconClose = document.createElement('span');
            iconClose.className = 'icon-close';
            iconClose.style.display = 'none';
            iconClose.style.lineHeight = '0';
            iconClose.innerHTML = '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M12,2C6.47,2 2,6.47 2,12s4.47,10 10,10 10,-4.47 10,-10S17.53,2 12,2zM17,15.59L15.59,17 12,13.41 8.41,17 7,15.59 10.59,12 7,8.41 8.41,7 12,10.59 15.59,7 17,8.41 13.41,12 17,15.59z"/></svg>';
            btn.appendChild(iconClose);
        }
        // Edit icon
        let iconEdit = btn.querySelector('.icon-edit');
        if (!iconEdit) {
            iconEdit = document.createElement('span');
            iconEdit.className = 'icon-edit';
            iconEdit.style.display = 'none';
            iconEdit.style.lineHeight = '0';
            iconEdit.innerHTML = '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/></svg>';
            btn.appendChild(iconEdit);
        }
        if (this._editingMsg) {
            iconSend.style.display = 'none';
            iconMic.style.display = 'none';
            const textChanged = hasText && input.value.trim() !== (this._editingMsg.body || '');
            iconEdit.style.display = textChanged ? 'block' : 'none';
            iconClose.style.display = textChanged ? 'none' : 'block';
        } else if (isWhisper && !hasText) {
            iconEdit.style.display = 'none';
            iconSend.style.display = 'none';
            iconMic.style.display = 'none';
            iconClose.style.display = 'block';
        } else {
            iconEdit.style.display = 'none';
            iconClose.style.display = 'none';
            const showSend = hasText || hasQuote;
            iconSend.style.display = showSend ? 'block' : 'none';
            iconMic.style.display = (!showSend && this._hasMic) ? 'block' : 'none';
            if (!showSend && !this._hasMic) iconSend.style.display = 'block';
        }
        // Hide attach in whisper mode (text only)
        const attachBtn = document.querySelector('.attach-btn');
        if (attachBtn) attachBtn.style.display = isWhisper ? 'none' : '';
    }

    /**
     * True when the open thread is behind the conversation-list subtitle — i.e.
     * the sidebar already knows of a message newer than anything painted in the
     * chat window (it arrived while we were disconnected / hasn't streamed into
     * the thread yet). This is the reliable "not fully loaded" signal: the
     * _openChatSyncing flag only covers the openConversation reconcile, but
     * messages also arrive via other paths, so it can read false while the
     * thread is still behind. Editing the apparent-last message here would
     * target a stale one and go out as a new message instead of a correction.
     */
    _threadBehindSidebar() {
        const sidebarTs = this.state.currentConversation?.lastMessage?.timestamp || 0;
        const threadTs = (this.chatView?.messages || [])
                .reduce((mx, m) => Math.max(mx, m.timestamp || 0), 0);
        return sidebarTs > threadTs;
    }

    _enterEditMode(msg) {
        // Block editing until the open chat has finished its initial load /
        // reconcile. Otherwise — e.g. right after a page reload, before the
        // recent tail has arrived — an edit can target a stale message (it
        // looked like the last one but wasn't), which the recipient then sees
        // as a brand-new message instead of a correction.
        if (this._openChatSyncing || this._threadBehindSidebar()) {
            this._showToast('Chat is still loading — try again in a moment');
            return;
        }
        this._editingMsg = msg;
        const input = document.querySelector('.compose-input');
        if (!input) return;
        this._editDraft = input.value;
        input.value = msg.body || '';
        input.style.height = 'auto';
        input.style.height = Math.min(input.scrollHeight, 120) + 'px';
        input.focus();
        document.getElementById('reply-preview-name').textContent = 'Edit message';
        document.getElementById('reply-preview-body').textContent =
            (msg.body || '').length > 80 ? msg.body.substring(0, 80) + '...' : (msg.body || '');
        document.getElementById('reply-preview').style.display = 'flex';
        this._updateSendMicBtn();
        if (this.chatView) {
            this.chatView.editOriginalBody = msg.body || '';
            this.chatView.onCancelEdit = () => this._cancelEditMode();
        }
    }

    _cancelEditMode() {
        if (!this._editingMsg) return;
        this._editingMsg = null;
        const input = document.querySelector('.compose-input');
        if (input) {
            input.value = this._editDraft || '';
            input.style.height = 'auto';
        }
        this._editDraft = null;
        document.getElementById('reply-preview').style.display = 'none';
        this._updateSendMicBtn();
        if (this.chatView) {
            this.chatView.editOriginalBody = null;
            this.chatView.onCancelEdit = null;
        }
    }

    async _commitEdit(bodyOverride) {
        const msg = this._editingMsg;
        if (!msg) return;
        const input = document.querySelector('.compose-input');
        // bodyOverride is set when commit comes from the chat.js send path
        // (input has already been cleared); fall back to reading the input
        // for the edit-icon button-click path that doesn't pre-clear.
        const newBody = (bodyOverride !== undefined
                ? bodyOverride : input?.value || '').trim();
        if (!newBody || newBody === msg.body) {
            this._cancelEditMode();
            return;
        }
        // Re-validate that this is STILL your last editable message. Messages can
        // arrive (a live push, or a sync reconcile) after edit mode was opened,
        // demoting the message being edited from "last" — and a correction to a
        // non-last message is rendered as a brand-new message by the recipient
        // (XEP-0308 only applies the replace to the most recent message). Abort
        // rather than send a correction that lands as a new message.
        {
            const msgs = this.chatView?.messages || [];
            let lastEditableUuid = null;
            for (let i = msgs.length - 1; i >= 0; i--) {
                const m = msgs[i];
                if (m.editable && !m.isPrivate && m.status !== 0) {
                    lastEditableUuid = m.uuid;
                    break;
                }
            }
            // _threadBehindSidebar catches the case the loaded list can't: a
            // newer message the sidebar knows about but that hasn't streamed
            // into the thread yet, so it's not in `msgs` and lastEditableUuid
            // still points at the message being edited.
            if (msg.uuid !== lastEditableUuid || this._threadBehindSidebar()) {
                this._showToast('You can only edit your most recent message');
                this._cancelEditMode();
                return;
            }
        }
        // Tear down edit-mode UI immediately — matches the instant input
        // clear in chat.js send(). Without this the "Edit message" banner
        // sits visible until the correctMessage roundtrip resolves while
        // the input next to it has already been cleared, which looks like
        // a stale banner. Failure surfaces later as a still-unedited
        // bubble in the chat; no need to keep the UI in commit-pending
        // state during the await.
        const oldUuid = msg.uuid;
        this._editingMsg = null;
        this._editDraft = null;
        if (input) { input.value = ''; input.style.height = 'auto'; }
        document.getElementById('reply-preview').style.display = 'none';
        if (this.chatView) {
            this.chatView.editOriginalBody = null;
            this.chatView.onCancelEdit = null;
        }
        this._updateSendMicBtn();
        try {
            let result = await this.protocol.correctMessage(msg.uuid, newBody, this.state.currentConversation?.uuid);
            // Trust-keys gate: same flow as the send path — approve then
            // retry, or drop the edit (bubble stays unedited, like a failure).
            if (result && result.trustKeysNeeded) {
                const approved = await this._showTrustKeysDialog(result.trustKeysNeeded);
                if (!approved) return;
                result = await this.protocol.correctMessage(msg.uuid, newBody, this.state.currentConversation?.uuid);
                if (result && result.trustKeysNeeded) {
                    throw new Error('Trust gate still firing after approval');
                }
            }
            msg.body = newBody;
            msg.edited = true;
            if (result?.messageUuid) msg.uuid = result.messageUuid;
            const msgEl = this.chatView.container.querySelector(`[data-uuid="${oldUuid}"]`);
            if (msgEl) {
                msgEl.dataset.uuid = msg.uuid;
                const bodyEl = msgEl.querySelector('.message-body');
                // Linkify like the initial/refresh render, otherwise the locally
                // echoed edit shows URLs as plain text until a reload. (Own sent
                // message → no MUC nick-highlight needed.)
                if (bodyEl) bodyEl.innerHTML = this.chatView._linkify(newBody);
                if (!msgEl.querySelector('.message-edited')) {
                    const footer = msgEl.querySelector('.message-footer');
                    if (footer) {
                        // Match Android (and the initial/refresh render paths):
                        // a pen icon after the timestamp, before the checkmarks —
                        // not the word "edited" prepended to the footer.
                        const edited = document.createElement('span');
                        edited.className = 'message-edited';
                        edited.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/></svg>';
                        edited.title = 'Edited';
                        const statusEl = footer.querySelector('.message-status');
                        footer.insertBefore(edited, statusEl);
                    }
                }
            }
        } catch (err) {
            console.warn('Edit failed:', err);
        }
    }

    async _startRecording() {
        if (!this.state.currentConversation) return;
        try {
            const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
            // Match the Android recorder: ship voice notes as m4a so a
            // single mime/extension shows up on the receiving side
            // regardless of which client recorded them. Try AAC-LC in
            // an mp4 container first (Chromium 110+, Safari), then bare
            // audio/mp4, then fall back to Opus for Firefox and older
            // browsers that can't write mp4 — preferring webm over ogg
            // because the phone re-encodes these opus notes to m4a and
            // Android's extractor decodes opus-in-webm from API 21 but
            // opus-in-ogg only from API 29. The blob's File extension
            // below mirrors the chosen container.
            const mimeType =
                MediaRecorder.isTypeSupported('audio/mp4;codecs=mp4a.40.2')
                    ? 'audio/mp4;codecs=mp4a.40.2'
                : MediaRecorder.isTypeSupported('audio/mp4')
                    ? 'audio/mp4'
                : MediaRecorder.isTypeSupported('audio/webm;codecs=opus')
                    ? 'audio/webm;codecs=opus'
                : MediaRecorder.isTypeSupported('audio/ogg;codecs=opus')
                    ? 'audio/ogg;codecs=opus'
                    : 'audio/webm';
            this._mediaRecorder = new MediaRecorder(stream, { mimeType });
            this._recordingChunks = [];
            this._recordingSeconds = 0;
            // Each recording starts with one-time OFF; re-armed (Feature-Guard
            // gated) via the "(1)" toggle.
            this._recordingViewOnce = false;
            const voBtn = document.getElementById('recording-view-once');
            if (voBtn) voBtn.classList.remove('active');

            this._mediaRecorder.ondataavailable = (e) => {
                if (e.data.size > 0) this._recordingChunks.push(e.data);
            };

            this._mediaRecorder.onstop = () => {
                stream.getTracks().forEach(t => t.stop());
                clearInterval(this._recordingTimer);
                this._recordingTimer = null;
                // Cleanup audio visualizer
                if (this._recordingRaf) cancelAnimationFrame(this._recordingRaf);
                this._recordingRaf = null;
                this._recordingAnalyser = null;
                if (this._recResizeObserver) {
                    this._recResizeObserver.disconnect();
                    this._recResizeObserver = null;
                }
                this._recBars = null;
                if (this._recordingAudioCtx) {
                    this._recordingAudioCtx.close().catch(() => {});
                    this._recordingAudioCtx = null;
                }

                if (this._recordingChunks.length > 0 && this._recordingSeconds > 0) {
                    const blob = new Blob(this._recordingChunks, { type: mimeType });
                    const ext = mimeType.includes('mp4') ? 'm4a'
                            : mimeType.includes('ogg') ? 'oga'
                            : 'webm';
                    const file = new File([blob], `voice-${Date.now()}.${ext}`, { type: mimeType });
                    this._enqueueFileSend(
                        this.state.currentConversation.uuid, file, !!this._recordingViewOnce);
                }
                this._recordingViewOnce = false;

                this._mediaRecorder = null;
                this._recordingChunks = [];
                this._showRecordingUI(false);
            };

            this._mediaRecorder.start(100);
            this._showRecordingUI(true);

            // Live waveform visualizer
            this._recordingAudioCtx = new (window.AudioContext || window.webkitAudioContext)();
            const source = this._recordingAudioCtx.createMediaStreamSource(stream);
            this._recordingAnalyser = this._recordingAudioCtx.createAnalyser();
            this._recordingAnalyser.fftSize = 256;
            source.connect(this._recordingAnalyser);
            const waveformEl = document.getElementById('recording-waveform');
            if (waveformEl) {
                this._recWaveformEl = waveformEl;
                this._rebuildRecordingBars();
                // The bar count is width-dependent, so re-fill the strip when the
                // window / sidebar is resized — otherwise a gap opens between the
                // bars and the controls on a wide screen.
                if (this._recResizeObserver) this._recResizeObserver.disconnect();
                this._recResizeObserver = new ResizeObserver(() => this._rebuildRecordingBars());
                this._recResizeObserver.observe(waveformEl);
                const dataArray = new Uint8Array(this._recordingAnalyser.frequencyBinCount);
                let lastPush = 0;
                const drawWave = () => {
                    if (!this._recordingAnalyser) return;
                    const now = performance.now();
                    this._recordingAnalyser.getByteFrequencyData(dataArray);
                    // Average amplitude across low-mid frequencies
                    let sum = 0;
                    const range = Math.min(64, dataArray.length);
                    for (let i = 0; i < range; i++) sum += dataArray[i];
                    const avg = sum / range;
                    const h = Math.max(3, Math.round(avg / 6));

                    if (now - lastPush > 50) {
                        lastPush = now;
                        const bars = this._recBars || [];
                        for (let i = 0; i < bars.length - 1; i++) {
                            bars[i].style.height = bars[i + 1].style.height;
                        }
                        if (bars.length) bars[bars.length - 1].style.height = h + 'px';
                    }
                    this._recordingRaf = requestAnimationFrame(drawWave);
                };
                drawWave();
            }

            this._recordingTimer = setInterval(() => {
                this._recordingSeconds++;
                const m = Math.floor(this._recordingSeconds / 60);
                const s = this._recordingSeconds % 60;
                const el = document.getElementById('recording-timer');
                if (el) el.textContent = m + ':' + (s < 10 ? '0' : '') + s;
            }, 1000);

        } catch (err) {
            this._hasMic = false;
            this._updateSendMicBtn();
        }
    }

    /**
     * Arm / disarm the one-time ("(1)") toggle for the voice note being
     * recorded. Mirrors the Android locked-recorder flow: static OMEMO gate,
     * and in a group the recording must be PAUSED first (a group Feature-Guard
     * query can pop a compatibility dialog that would distract capture; 1:1
     * never does, so it queries inline). The actual query / partial-support
     * dialog is the shared _gateViewOnce used by the drop-confirm path.
     */
    async _toggleRecordingViewOnce() {
        const btn = document.getElementById('recording-view-once');
        const conv = this.state.currentConversation;
        if (!conv || !this._mediaRecorder) return;
        // Already armed → disarm (always free).
        if (this._recordingViewOnce) {
            this._recordingViewOnce = false;
            if (btn) btn.classList.remove('active');
            this._showToast('One-time view disabled');
            return;
        }
        // Static gate: OMEMO required.
        if ((conv.encryption || 0) !== 5) {
            this._showToast('OMEMO encryption required');
            return;
        }
        // Group + actively recording → require pausing first.
        if (conv.mode !== 0 && this._mediaRecorder.state === 'recording') {
            this._showToast('Pause the recording to enable one-time view');
            return;
        }
        if (btn && btn.dataset.gating === '1') return;
        if (btn) btn.dataset.gating = '1';
        let ok = false;
        try { ok = await this._gateViewOnce(conv.uuid); }
        catch (err) {}
        finally { if (btn) delete btn.dataset.gating; }
        if (ok) {
            this._recordingViewOnce = true;
            if (btn) btn.classList.add('active');
            this._showToast('One-time view enabled');
        }
    }

    /** (Re)build the live recording waveform bars to fill the current strip
     *  width, preserving the most recent heights so a resize doesn't reset the
     *  wave. Stored on this._recBars so both the record and resume draw loops
     *  pick up the new bars. */
    _rebuildRecordingBars() {
        const el = this._recWaveformEl || document.getElementById('recording-waveform');
        if (!el) return;
        const barCount = Math.max(40, Math.floor(el.clientWidth / 4.5));
        const prevHeights = (this._recBars || []).map(b => b.style.height || '3px');
        el.innerHTML = '';
        const bars = [];
        const offset = barCount - prevHeights.length; // keep newest at the end
        for (let i = 0; i < barCount; i++) {
            const bar = document.createElement('span');
            const src = i - offset;
            bar.style.height = (src >= 0 && src < prevHeights.length) ? prevHeights[src] : '3px';
            el.appendChild(bar);
            bars.push(bar);
        }
        this._recBars = bars;
    }

    _toggleRecordingPause() {
        if (!this._mediaRecorder) return;
        const icon = document.getElementById('recording-pause-icon');
        const pauseBtn = document.getElementById('recording-pause');
        const dot = document.querySelector('.recording-dot');
        if (this._mediaRecorder.state === 'recording') {
            this._mediaRecorder.pause();
            clearInterval(this._recordingTimer);
            this._recordingTimer = null;
            if (this._recordingRaf) { cancelAnimationFrame(this._recordingRaf); this._recordingRaf = null; }
            if (dot) dot.style.animationPlayState = 'paused';
            // Switch to mic/resume icon (green like Android)
            if (icon) icon.innerHTML = '<path d="M12 14c1.66 0 3-1.34 3-3V5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm-1-9c0-.55.45-1 1-1s1 .45 1 1v6c0 .55-.45 1-1 1s-1-.45-1-1V5z"/><path d="M17 11c0 2.76-2.24 5-5 5s-5-2.24-5-5H5c0 3.53 2.61 6.43 6 6.92V21h2v-3.08c3.39-.49 6-3.39 6-6.92h-2z"/>';
            if (pauseBtn) pauseBtn.style.color = 'var(--primary)';
        } else if (this._mediaRecorder.state === 'paused') {
            this._mediaRecorder.resume();
            if (dot) dot.style.animationPlayState = 'running';
            // Restart timer
            this._recordingTimer = setInterval(() => {
                this._recordingSeconds++;
                const m = Math.floor(this._recordingSeconds / 60);
                const s = this._recordingSeconds % 60;
                const el = document.getElementById('recording-timer');
                if (el) el.textContent = m + ':' + (s < 10 ? '0' : '') + s;
            }, 1000);
            // Restart waveform
            if (this._recordingAnalyser) {
                const waveformEl = document.getElementById('recording-waveform');
                if (waveformEl) {
                    const dataArray = new Uint8Array(this._recordingAnalyser.frequencyBinCount);
                    let lastPush = 0;
                    const drawWave = () => {
                        if (!this._recordingAnalyser) return;
                        const now = performance.now();
                        this._recordingAnalyser.getByteFrequencyData(dataArray);
                        let sum = 0;
                        const range = Math.min(64, dataArray.length);
                        for (let i = 0; i < range; i++) sum += dataArray[i];
                        const avg = sum / range;
                        const h = Math.max(3, Math.round(avg / 6));
                        if (now - lastPush > 50) {
                            lastPush = now;
                            const bars = this._recBars || [];
                            for (let i = 0; i < bars.length - 1; i++) {
                                bars[i].style.height = bars[i + 1].style.height;
                            }
                            if (bars.length) bars[bars.length - 1].style.height = h + 'px';
                        }
                        this._recordingRaf = requestAnimationFrame(drawWave);
                    };
                    drawWave();
                }
            }
            // Switch back to pause icon (reset color)
            if (icon) icon.innerHTML = '<path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/>';
            if (pauseBtn) pauseBtn.style.color = '';
        }
    }

    _stopAndSendRecording() {
        if (this._mediaRecorder && (this._mediaRecorder.state === 'recording' || this._mediaRecorder.state === 'paused')) {
            this._mediaRecorder.stop();
        }
    }

    _cancelRecording() {
        if (this._mediaRecorder) {
            this._recordingChunks = []; // discard
            this._recordingSeconds = 0;
            if (this._mediaRecorder.state === 'recording' || this._mediaRecorder.state === 'paused') {
                this._mediaRecorder.stop();
            }
        }
        clearInterval(this._recordingTimer);
        this._recordingTimer = null;
        this._showRecordingUI(false);
    }

    _showRecordingUI(show) {
        const recordBar = document.getElementById('recording-bar');
        const compose = document.getElementById('compose');
        if (recordBar) recordBar.style.display = show ? 'flex' : 'none';
        if (compose) compose.style.display = show ? 'none' : 'flex';
        // Toggling which input bar is visible changes where the upload status /
        // progress fill must anchor — re-run so they stay above the visible bar.
        this._refreshUploadStatus();
        if (!show) {
            const el = document.getElementById('recording-timer');
            if (el) el.textContent = '0:00';
            // Reset pause button icon
            const icon = document.getElementById('recording-pause-icon');
            if (icon) icon.innerHTML = '<path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/>';
            const dot = document.querySelector('.recording-dot');
            if (dot) dot.style.animationPlayState = 'running';
            this._recordingViewOnce = false;
            const voBtn = document.getElementById('recording-view-once');
            if (voBtn) voBtn.classList.remove('active');
            this._updateSendMicBtn();
        }
    }

    // ===== CONTEXT MENU ACTIONS =====

    _showQuickSkinTonePicker(btn) {
        const base = stripSkinTone(btn.dataset.emoji);
        const variants = getSkinToneVariants(base);
        let popup = document.getElementById('emoji-skin-popup');
        if (!popup) {
            popup = document.createElement('div');
            popup.id = 'emoji-skin-popup';
            popup.className = 'emoji-skin-popup';
            document.body.appendChild(popup);
            document.addEventListener('click', () => { popup.style.display = 'none'; });
        }
        popup.innerHTML = '';
        for (let i = 0; i < variants.length; i++) {
            const variant = variants[i];
            const tone = i === 0 ? null : SKIN_TONES[i - 1];
            const b = document.createElement('button');
            b.className = 'emoji-pick';
            b.textContent = variant;
            b.addEventListener('click', (e) => {
                e.stopPropagation();
                popup.style.display = 'none';
                setPreferredSkinTone(tone);
                document.querySelectorAll('.ctx-emoji[data-skin]').forEach(qb => {
                    const qbase = stripSkinTone(qb.dataset.emoji);
                    const toned = applySkinTone(qbase);
                    qb.textContent = toned;
                    qb.dataset.emoji = toned;
                });
                resetEmojiPicker();
                const msg = this.chatView._ctxMsg;
                if (msg) this._handleContextAction('toggleReaction', msg, variant);
                document.getElementById('ctx-menu').style.display = 'none';
                document.querySelectorAll('.message.highlighted').forEach(m => m.classList.remove('highlighted'));
            });
            popup.appendChild(b);
        }
        const rect = btn.getBoundingClientRect();
        popup.style.left = rect.left + 'px';
        popup.style.top = (rect.top - 44) + 'px';
        popup.style.display = 'flex';
    }

    _handleSelectionChange(selected) {
        const bar = document.getElementById('selection-bar');
        const toolbar = document.querySelector('#chat-view .toolbar');
        if (selected.length === 0) {
            bar.classList.remove('visible');
            if (toolbar) toolbar.style.display = '';
            return;
        }
        bar.classList.add('visible');
        if (toolbar) toolbar.style.display = 'none';
        document.getElementById('sel-count').textContent = selected.length;
        // Reply: any single sent/received message (view-once is quoted as a
        // sanitized "(1) Photo"/"(1) Video", so it's allowed).
        const cur = this.state.currentConversation;
        const blocked = this._isComposeBlocked(cur);
        const canReply = selected.length === 1
            && selected[0].status !== 1 && selected[0].status !== 3
            && selected[0].status !== 5 && selected[0].status !== 6;
        document.getElementById('sel-reply').style.display = (canReply && !blocked) ? '' : 'none';
        // Forward: available while at least one selected item isn't view-once.
        const canForward = selected.some(m => m && !m.viewOnce);
        const selForward = document.getElementById('sel-forward');
        if (selForward) selForward.style.display = canForward ? '' : 'none';
        // Delete requires participating (retraction/local-delete); hide for visitors.
        const selDelete = document.getElementById('sel-delete');
        if (selDelete) selDelete.style.display = blocked ? 'none' : '';
    }

    async _handleContextAction(action, msg, extra) {
        switch (action) {
            case 'copy':
                if (msg.body) {
                    navigator.clipboard.writeText(msg.body).catch(() => {});
                }
                break;
            case 'copyUrl': {
                const urlMatch = msg.body?.match(/(https?|aesgcm):\/\/\S+/i);
                if (urlMatch) {
                    navigator.clipboard.writeText(urlMatch[0]).catch(() => {});
                }
                break;
            }
            case 'toggleReaction': {
                const emoji = extra;
                const existing = (msg.reactions || []).filter(r => r.ours).map(r => r.emoji);
                const isRemoving = existing.includes(emoji);
                if (!isRemoving) recordEmojiUsage(emoji);
                const newReactions = isRemoving
                    ? existing.filter(e => e !== emoji)
                    : [...existing, emoji];
                // Optimistic update
                if (!msg.reactions) msg.reactions = [];
                const existingReaction = msg.reactions.find(r => r.emoji === emoji);
                if (isRemoving) {
                    if (existingReaction) {
                        existingReaction.count--;
                        existingReaction.ours = false;
                        if (existingReaction.count <= 0) {
                            msg.reactions = msg.reactions.filter(r => r.emoji !== emoji);
                        }
                    }
                } else {
                    if (existingReaction) {
                        existingReaction.count++;
                        existingReaction.ours = true;
                    } else {
                        msg.reactions.push({ emoji, count: 1, ours: true });
                    }
                }
                // Route through store so subscriber re-renders the reactions chip
                this.store.updateMessageByUuid(msg.uuid, { reactions: msg.reactions });
                try { await this.protocol.react(msg.uuid, newReactions); } catch {}
                break;
            }
            case 'quote': {
                const senderName = msg.senderName || (msg.status === 0 ? '' : 'You');
                const bodyEl = document.getElementById('reply-preview-body');
                if (msg.viewOnce) {
                    // View-once media: plain "One-time view · Photo/Video" text, never
                    // its URL/content (matches the phone's prepareQuote).
                    bodyEl.textContent = (msg.mimeType && msg.mimeType.startsWith('video/'))
                        ? 'One-time view · Video' : 'One-time view · Photo';
                } else {
                    let preview = '';
                    if (msg.hasMedia && msg.mimeType) {
                        if (msg.mimeType.startsWith('image/')) preview = '📷 ';
                        else if (msg.mimeType.startsWith('video/')) preview = '🎥 ';
                        else if (msg.mimeType.startsWith('audio/')) preview = '🎤 ';
                        else if (msg.mimeType === 'application/pdf') preview = '📄 ';
                        else preview = '📎 ';
                    }
                    let bodyText = msg.body || '';
                    // A media message's body is its upload URL — show a friendly
                    // type label ("PDF document") instead of the raw
                    // aesgcm://…/file.pdf URL. A real caption (not a bare URL) is
                    // kept as-is.
                    if (msg.hasMedia && /^(https?|aesgcm|oob):\/\/\S+$/i.test(bodyText.trim())) {
                        bodyText = fileDescription(msg);
                    }
                    preview += bodyText.length > 80 ? bodyText.substring(0, 80) + '...' : bodyText;
                    if (!preview.trim()) preview = 'Media';
                    bodyEl.textContent = preview;
                }
                document.getElementById('reply-preview-name').textContent = senderName;
                document.getElementById('reply-preview').style.display = 'flex';
                this._replyTo = msg;
                this._updateSendMicBtn();
                document.querySelector('.compose-input')?.focus();
                break;
            }
            case 'edit': {
                this._enterEditMode(msg);
                break;
            }
            case 'addReaction': {
                this._ensureEmojiPicker();
                const picker = document.getElementById('emoji-picker');
                const chatView = document.getElementById('chat-view');
                const rect = chatView?.getBoundingClientRect();
                picker.style.position = 'fixed';
                if (rect) {
                    picker.style.top = (rect.top + rect.height / 2) + 'px';
                    picker.style.left = (rect.left + rect.width / 2) + 'px';
                } else {
                    picker.style.top = '50%';
                    picker.style.left = '50%';
                }
                picker.style.bottom = 'auto';
                picker.style.transform = 'translate(-50%, -50%)';
                picker.style.display = 'flex';
                // Hide backspace + space buttons in reaction mode
                const bsBtn = document.getElementById('emoji-backspace');
                const spBtn = document.getElementById('emoji-space');
                if (bsBtn) bsBtn.style.display = 'none';
                if (spBtn) spBtn.style.display = 'none';
                document.getElementById('emoji-search')?.focus();
                this._emojiReactionTarget = msg;
                break;
            }
            case 'showError':
                this._showMessageErrorDialog(msg.errorMessage || 'Unknown error');
                break;
            case 'sendAgain':
                // Resend via Android if it has a real UUID, otherwise re-send as new
                if (msg.uuid && !msg.uuid.startsWith('failed-') && !msg.uuid.startsWith('local-')) {
                    try {
                        await this.protocol.resendMessage(msg.uuid);
                        this.chatView.updateMessageStatus(msg.uuid, 5); // WAITING
                        // The phone replays the HTTP file upload from
                        // scratch and re-emits uploadProgress pushes for
                        // the same message UUID. Re-arm tracking so the
                        // progress bar reappears — without this the bar
                        // never comes back because _uploadMessageUuid was
                        // cleared when the original send finished.
                        if (msg.hasMedia) {
                            this._beginServerUploadTracking(msg);
                        }
                    } catch {
                        if (msg.body && this.state.currentConversation) {
                            await this.sendMessage(this.state.currentConversation.uuid, msg.body);
                        }
                    }
                } else if (msg.body && this.state.currentConversation) {
                    await this.sendMessage(this.state.currentConversation.uuid, msg.body);
                }
                break;
            case 'delete':
                this._showMultiDeleteDialog([msg]);
                break;
            case 'download': {
                // Re-download a file whose local copy was removed.
                // Companion confirmDownload routes to Android's
                // downloadFile/step=download handler.
                const conv = this.state.currentConversation;
                const convUuid = conv?.uuid || msg.conversation;
                try {
                    await this.protocol.confirmDownload(msg.uuid, convUuid);
                } catch {}
                break;
            }
            case 'forward': {
                // View-once media is never forwardable — drop any from the set.
                const messages = (extra || [msg]).filter(m => m && !m.viewOnce);
                if (!messages.length) break;
                this._showForwardPicker(messages);
                break;
            }
            case 'moderate': {
                const conv = this.state.currentConversation;
                const convUuid = conv?.uuid || msg.conversation;
                this._confirmModerate(() => {
                    try {
                        if (this.protocol.moderateMessage(msg.uuid, convUuid) === false) {
                            this._showToast('Not connected — try again');
                        }
                    } catch {}
                });
                break;
            }
            case 'reportBlock': {
                // Per-message Report+Block — opens the same modal as the
                // stranger banner but with the message's stanza-id pre-set
                // so the spam report is tied to it (matches Android's
                // BlockContactDialog when invoked with a serverMsgId).
                const conv = this.state.currentConversation;
                if (!conv || !msg.serverMsgId) break;
                this._showBlockContactDialog(conv, {
                    isStranger: !!conv.isStranger,
                    hasSpamReporting: !!conv.hasSpamReporting,
                    serverMsgId: msg.serverMsgId,
                });
                break;
            }
        }
    }

    // Minimal label for an account among ONLINE accounts: just the user-part
    // when every online account has a unique user-part, otherwise the full JID.
    // All-or-nothing, so the whole set reads consistently. Mirrors the Android
    // XmppConnectionService.getAccountLabel rule.
    // Drop a (now-disabled) account's conversations from the in-memory list and
    // the disk cache. Mirrors the phone, which hides disabled-account chats.
    _purgeDisabledAccountConversations(account) {
        const convs = this.state.conversations || [];
        const removed = convs.filter(c => c.account === account);
        if (removed.length === 0) return;
        const remaining = convs.filter(c => c.account !== account);
        this.state.set('conversations', remaining);
        if (this.convList) this.convList.update(remaining);
        for (const c of removed) {
            try { this.cache.clearConversation(c.uuid); } catch {}
            if (this._convSigs) delete this._convSigs[c.uuid]; // keep sig map in lockstep
        }
    }

    // Number of ENABLED accounts the phone has told us about. Mirrors Android's
    // XmppConnectionService.hasMultipleEnabledAccounts()/enabled count: the
    // "which account" badge is keyed on the enabled set, not on transient online
    // state. (`enabled` is only undefined for pre-fix cached frames; treat
    // unknown as enabled so we never hide a badge we used to show.)
    _enabledAccountCount() {
        return this._accountStatuses
            ? Object.values(this._accountStatuses).filter(s => s && s.enabled !== false).length : 0;
    }

    // Line-for-line port of Android XmppConnectionService.getAccountLabel():
    // decide user-part-vs-full-JID over the ENABLED accounts. Show the bare
    // user-part when it's unambiguous among enabled accounts, else the full JID.
    // Keyed on enabled (not online) so a reconnecting account doesn't flip the
    // label and a disabled account drops out — matching the phone.
    _accountLabel(accountJid) {
        if (!accountJid) return accountJid || '';
        const local = accountJid.split('@')[0];
        const st = this._accountStatuses && this._accountStatuses[accountJid];
        if (!local || (st && st.enabled === false)) return accountJid;
        const locals = this._accountStatuses
            ? Object.keys(this._accountStatuses)
                  .filter(j => this._accountStatuses[j] && this._accountStatuses[j].enabled !== false)
                  .map(j => j.split('@')[0])
            : [];
        if (locals.length < 2) return accountJid; // <2 enabled → full JID
        return new Set(locals).size === locals.length ? local : accountJid;
    }

    _showForwardPicker(messages, opts = {}) {
        const convs = this.state.conversations || [];

        // Build combined list: open chats first (pinned then recent), then roster
        const sorted = [...convs].sort((a, b) => {
            if (a.pinned && !b.pinned) return -1;
            if (!a.pinned && b.pinned) return 1;
            const aTs = a.lastMessage?.timestamp || 0;
            const bTs = b.lastMessage?.timestamp || 0;
            return bTs - aTs;
        });
        // The chat we're forwarding from — excluded so you can't forward a
        // message back into the same conversation.
        const srcConv = this.state.currentConversation || null;
        const isSourceItem = (it) =>
            !!srcConv && (
                (srcConv.uuid && it.uuid === srcConv.uuid)
                || (srcConv.jid && it.jid === srcConv.jid
                        && (!srcConv.account || !it.account || it.account === srcConv.account))
            );
        // Tag each row with its account only when 2+ accounts are ENABLED
        // (mirrors Android, which keys the account badge on the enabled set) — so
        // you know which account will do the forwarding. No ambiguity with one.
        const showAccountBadge = this._enabledAccountCount() > 1;

        const items = sorted.map(c => ({
            uuid: c.uuid, name: c.name || c.jid, jid: c.jid, avatar: c.avatar, mode: c.mode,
            account: c.account
        })).filter(it => !isSourceItem(it));
        const seenJids = new Set(convs.map(c => c.jid).filter(Boolean));

        // Render the dialog NOW with the conversations we already have in
        // state, then merge in the roster (contacts + bookmarked groups
        // not yet in a chat) asynchronously when fetchContacts resolves.
        // The previous version awaited the network roundtrip before
        // building any DOM, so the user saw nothing for ~1 second after
        // tapping Forward.
        this._getContacts().then(data => {
            const rosterItems = [];
            for (const contact of (data?.contacts || [])) {
                const jid = contact.jid;
                if (jid && isSourceItem({ uuid: null, jid, account: contact.account })) continue;
                if (jid && !seenJids.has(jid)) {
                    seenJids.add(jid);
                    rosterItems.push({
                        uuid: null, name: contact.name || jid, jid, avatar: contact.avatar,
                        account: contact.account, mode: 0
                    });
                }
            }
            for (const group of (data?.groups || [])) {
                const jid = group.jid;
                if (jid && isSourceItem({ uuid: null, jid, account: group.account })) continue;
                if (jid && !seenJids.has(jid)) {
                    seenJids.add(jid);
                    rosterItems.push({
                        uuid: null, name: group.name || jid, jid, avatar: group.avatar,
                        account: group.account, mode: 1, isGroup: true
                    });
                }
            }
            if (rosterItems.length === 0) return;
            rosterItems.sort((a, b) => a.name.localeCompare(b.name));
            items.push(...rosterItems);
            // Re-render with the search query the user has typed by now.
            // Bail if the picker was already dismissed.
            if (overlay.isConnected) renderList(search.value);
        }).catch(() => {});


        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        overlay.style.zIndex = '800';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = '520px';
        dialog.style.width = '90vw';
        dialog.style.maxHeight = '70vh';
        dialog.style.display = 'flex';
        dialog.style.flexDirection = 'column';

        const title = document.createElement('p');
        title.style.fontWeight = '600';
        title.style.marginBottom = '8px';
        title.textContent = 'Forward to...';
        dialog.appendChild(title);

        const search = document.createElement('input');
        search.type = 'text';
        search.placeholder = 'Search...';
        search.style.cssText = 'width:100%;box-sizing:border-box;padding:8px 12px;border:1px solid rgba(255,255,255,0.2);border-radius:20px;font-size:14px;background:rgba(255,255,255,0.1);color:#fff;outline:none;margin-bottom:8px;';
        dialog.appendChild(search);

        const list = document.createElement('div');
        list.style.cssText = 'overflow-y:auto;flex:1;';
        dialog.appendChild(list);

        const selectedKeys = new Set();

        const renderList = (query) => {
            list.innerHTML = '';
            const q = (query || '').toLowerCase();
            for (const c of items) {
                const name = c.name || c.jid;
                const key = c.uuid || c.jid;
                if (q && !name.toLowerCase().includes(q) && !(c.jid && c.jid.toLowerCase().includes(q))) continue;
                const row = document.createElement('div');
                row.style.cssText = 'display:flex;align-items:center;padding:10px 4px;cursor:pointer;border-radius:8px;gap:10px;';
                if (selectedKeys.has(key)) row.style.background = 'rgba(0,130,104,0.2)';
                const avatar = document.createElement('div');
                avatar.style.cssText = 'width:36px;height:36px;border-radius:50%;flex-shrink:0;display:flex;align-items:center;justify-content:center;font-size:14px;color:#fff;';
                this._paintAvatar(avatar, c, name,
                        c.mode === 1 ? name : (c.jid || name));
                row.appendChild(avatar);
                const labelCol = document.createElement('div');
                labelCol.style.cssText = 'flex:1;display:flex;flex-direction:column;min-width:0;';
                // First line: display name (left, stretches) with the owning
                // account floated to the right when 2+ accounts are online,
                // coloured per XEP-0392 (colour keyed on the full JID).
                const nameLine = document.createElement('div');
                nameLine.style.cssText = 'display:flex;align-items:baseline;gap:8px;min-width:0;';
                const nameText = document.createElement('span');
                nameText.style.cssText = 'flex:1 1 auto;min-width:0;font-size:15px;color:var(--on-surface);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;';
                // LTR mark keeps RTL (e.g. Arabic) names left-aligned.
                nameText.textContent = '‎' + name;
                nameLine.appendChild(nameText);
                if (showAccountBadge && c.account) {
                    const acc = document.createElement('span');
                    acc.textContent = this._accountLabel(c.account);
                    acc.style.cssText = 'flex:0 0 auto;font-size:12px;font-weight:600;white-space:nowrap;';
                    acc.style.color = avatarColor(c.account);
                    nameLine.appendChild(acc);
                }
                labelCol.appendChild(nameLine);
                // Second line: just the JID.
                if (c.jid && c.jid !== name) {
                    const jidLine = document.createElement('span');
                    jidLine.style.cssText = 'font-size:12px;color:var(--on-surface-variant);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;';
                    jidLine.textContent = c.jid;
                    labelCol.appendChild(jidLine);
                }
                row.appendChild(labelCol);
                if (selectedKeys.has(key)) {
                    const check = document.createElement('span');
                    check.textContent = '✓';
                    check.style.color = 'var(--primary)';
                    row.appendChild(check);
                }
                row.addEventListener('click', () => {
                    if (selectedKeys.has(key)) selectedKeys.delete(key);
                    else selectedKeys.add(key);
                    renderList(search.value);
                    sendBtn.style.display = selectedKeys.size > 0 ? '' : 'none';
                    sendBtn.textContent = 'Forward (' + selectedKeys.size + ')';
                });
                list.appendChild(row);
            }
        };

        search.addEventListener('input', () => renderList(search.value));
        renderList('');

        const btnRow = document.createElement('div');
        btnRow.className = 'clear-dialog-actions';
        btnRow.style.marginTop = '12px';
        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => {
            overlay.remove();
        });
        const sendBtn = document.createElement('button');
        sendBtn.className = 'clear-dialog-btn';
        sendBtn.style.cssText = 'background:var(--primary);color:#fff;display:none;';
        sendBtn.textContent = 'Forward';
        sendBtn.addEventListener('click', async () => {
            overlay.remove();
            this.chatView.exitSelectionMode();
            const forwarded = [];
            for (const key of selectedKeys) {
                // Find conversation UUID — key is either uuid or jid
                let convUuid = key;
                const item = items.find(i => (i.uuid || i.jid) === key);
                if (item && !item.uuid && item.jid) {
                    // Roster contact/group without conversation — create one first
                    try {
                        const account = item.account || this.state.conversations?.[0]?.account;
                        if (account) {
                            const result = await this.protocol.startNewChat(item.jid, account, !!item.isGroup);
                            convUuid = result?.uuid;
                        }
                    } catch {}
                }
                if (!convUuid) continue;
                // Don't forward into a group where we're only a visitor.
                const targetConv = (this.state.conversations || []).find(c => c.uuid === convUuid);
                if (this._isComposeBlocked(targetConv)) {
                    this._showToast('You are not participating');
                    continue;
                }
                forwarded.push({ convUuid, name: item ? item.name : convUuid });
                for (const msg of messages) {
                    // Always route through forwardMessage when the source
                    // message has a uuid — the phone's handler carries
                    // over URL previews (and any other metadata only it
                    // knows about). Falling back to sendTextMessage just
                    // because the body isn't pure media/URL loses the
                    // preview attachment for typical "Look at this
                    // https://..." messages.
                    const sendFn = () =>
                        msg.uuid
                            ? this.protocol.forwardMessage(msg.uuid, convUuid)
                            : (msg.body
                                    ? this.protocol.sendTextMessage(convUuid, msg.body)
                                    : Promise.resolve(null));
                    try {
                        let result = await sendFn();
                        if (result && result.trustKeysNeeded) {
                            const approved =
                                    await this._showTrustKeysDialog(result.trustKeysNeeded);
                            if (!approved) continue;
                            result = await sendFn();
                        }
                        // A forwarded file is re-uploaded by the phone; track its
                        // upload so the progress bar shows in the target chat (the
                        // phone pushes uploadProgress keyed by this new uuid).
                        if (result && result.uploading && result.messageUuid) {
                            this._beginServerUploadTracking({
                                uuid: result.messageUuid,
                                fileName: extractFilename(msg.body) || msg.mimeType,
                                mimeType: msg.mimeType,
                                conversationUuid: convUuid,
                            });
                        }
                    } catch {}
                }
            }
            // No explicit refresh here: the phone now broadcasts forwards
            // back to the originating session (see handleForwardMessage —
            // the text-forward branch no longer registers in
            // companionSentMessages), so the new bubble arrives via the
            // standard message handler. That path only scrolls when the
            // user is already pinned to the bottom, which preserves the
            // reading position. A forced openConversation here would
            // re-trigger setConversation → _pinToBottom = true and slam
            // the view to the tail every time.
            if (opts.onComplete) opts.onComplete(forwarded);
        });
        btnRow.appendChild(cancelBtn);
        btnRow.appendChild(sendBtn);
        dialog.appendChild(btnRow);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => {
            if (e.target === overlay) overlay.remove();
        });
        document.body.appendChild(overlay);
        search.focus();
    }

    _confirmModerate(onConfirm) {
        const overlay = document.createElement('div');
        overlay.className = 'dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'dialog-box';
        const title = document.createElement('h3');
        title.textContent = 'Moderate message';
        const body = document.createElement('div');
        body.style.cssText = 'padding:0 20px 16px;font-size:14px;'
                + 'color:var(--on-surface-variant);line-height:1.4';
        body.textContent =
                'Delete this message for everyone in the group? '
                + 'This action is visible to other moderators.';
        const btnRow = document.createElement('div');
        btnRow.style.cssText = 'display:flex;justify-content:flex-end;'
                + 'gap:8px;padding:8px 12px 12px';
        const btnStyle = 'background:none;border:none;font:inherit;'
                + 'font-weight:bold;padding:8px 16px;border-radius:8px;'
                + 'cursor:pointer';
        const cancelBtn = document.createElement('button');
        cancelBtn.style.cssText = btnStyle + ';color:var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());
        const confirmBtn = document.createElement('button');
        confirmBtn.style.cssText = btnStyle + ';color:var(--error-text)';
        confirmBtn.textContent = 'Moderate';
        confirmBtn.addEventListener('click', () => { overlay.remove(); onConfirm(); });
        btnRow.appendChild(cancelBtn);
        btnRow.appendChild(confirmBtn);
        dialog.appendChild(title);
        dialog.appendChild(body);
        dialog.appendChild(btnRow);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    _canRetractMsg(msg) {
        const conv = this.state.currentConversation;
        // Retraction (XEP-0424) needs the server to assign stable
        // stanza-IDs in this room. 1:1 chats always qualify; MUCs
        // qualify when the room advertises stable-id support — which
        // most modern servers do regardless of whether the room is
        // public or members-only.
        const retractableMuc = !conv?.isGroupChat || !!conv?.stableId;
        // A "File deleted" row (isFileDeleted) only had its local file
        // removed — the remote message is still on the server and can
        // still be retracted. Only true retractions block this option.
        const alreadyRetracted = msg.isDeleted && !msg.isFileDeleted;
        return retractableMuc
            && msg.status !== 0   // not received
            && msg.status !== 3   // not send failed
            && !alreadyRetracted
            && msg.msgType !== 6  // not RTP
            && msg.msgType !== 3; // not status
    }

    _canModerateMsg(msg) {
        const conv = this.state.currentConversation;
        const alreadyRetracted = msg.isDeleted && !msg.isFileDeleted;
        return conv?.mode === 1
            && !!conv?.stableId
            && !!conv?.moderation
            && !!conv?.selfRanksModerator
            && !!msg.serverMsgId
            && !alreadyRetracted
            && msg.msgType !== 6
            && msg.msgType !== 3;
    }

    _showMultiDeleteDialog(messages) {
        const anyCanModerate = messages.some(m => this._canModerateMsg(m));
        const allCanModerate = messages.every(m => this._canModerateMsg(m));
        const anyCanRetract = messages.some(m => this._canRetractMsg(m));
        const allCanRetract = messages.every(m => this._canRetractMsg(m));
        const count = messages.length;
        const convUuid = this.state.currentConversation?.uuid;

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        overlay.style.zIndex = '800';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        dialog.style.cssText = 'background:var(--received-bubble);border-radius:12px;padding:20px 0 8px;min-width:280px;';
        const title = document.createElement('div');
        title.style.cssText = 'font-size:18px;font-weight:500;padding:0 24px 16px;color:var(--on-received-bubble);';
        title.textContent = 'Delete';
        dialog.appendChild(title);

        const btnRow = document.createElement('div');
        btnRow.style.cssText = 'display:flex;flex-direction:column;';

        // A never-sent message reached no one — its "delete" must remove it
        // entirely (no "This message was deleted" tombstone). status 3 = failed;
        // a 'failed-'/'local-' uuid is a message that never even reached the phone.
        const isNeverSent = (m) =>
                !!m && (m.status === 3
                        || (typeof m.uuid === 'string'
                                && (m.uuid.startsWith('failed-') || m.uuid.startsWith('local-'))));

        // Tell the phone to drop it too — but only for messages it actually
        // has. A purely-local never-sent message has no phone-side copy.
        // Returns false when the command was dropped on a dead socket — a
        // lost delete never self-heals, so the caller must NOT mutate
        // optimistically.
        const bridgeDeleteForMe = (msg) => {
            if (typeof msg.uuid === 'string'
                    && (msg.uuid.startsWith('failed-') || msg.uuid.startsWith('local-'))) {
                return true;
            }
            return this.protocol.deleteForMe(msg.uuid, convUuid) !== false;
        };

        const markDeleted = () => {
            for (const msg of messages) {
                const m = this.chatView.messages.find(m => m.uuid === msg.uuid) || msg;
                if (isNeverSent(m)) {
                    // Remove completely — store, cache and DOM.
                    try { this.store.removeMessage(convUuid, msg.uuid); } catch {}
                    try { this.cache.deleteMessage(msg.uuid); } catch {}
                    try { this.chatView.removeMessage(msg.uuid); } catch {}
                    continue;
                }
                if (m) m.isDeleted = true;
                const el = this.chatView.container.querySelector(`[data-uuid="${msg.uuid}"]`);
                if (el) {
                    const newEls = this.chatView._buildMessageElements(m || msg);
                    el.replaceWith(...newEls);
                }
            }
            this.chatView.exitSelectionMode();
        };

        const executeRetract = () => {
            let allSent = true;
            for (const msg of messages) {
                if (this._canRetractMsg(msg)) {
                    if (this.protocol.retractMessage(msg.uuid, convUuid) === false) {
                        allSent = false;
                    }
                } else if (!bridgeDeleteForMe(msg)) {
                    allSent = false;
                }
            }
            if (!allSent) {
                // Dropped on a dead socket — the UI must not pretend it
                // happened (a lost retract/delete never self-heals).
                this._showToast('Not connected — try again');
                this.chatView.exitSelectionMode();
                return;
            }
            markDeleted();
        };

        const executeModerate = () => {
            let allSent = true;
            for (const msg of messages) {
                if (this._canModerateMsg(msg)) {
                    try {
                        if (this.protocol.moderateMessage(msg.uuid, convUuid) === false) {
                            allSent = false;
                        }
                    } catch { allSent = false; }
                }
            }
            if (!allSent) {
                this._showToast('Not connected — try again');
                this.chatView.exitSelectionMode();
                return;
            }
            markDeleted();
        };

        const executeDeleteForMe = () => {
            for (const msg of messages) {
                bridgeDeleteForMe(msg);
            }
            // markDeleted (not removeMessages) so the row honours the
            // "Hide deleted messages" preference — matches the single-
            // message right-click path and the other bulk branches.
            markDeleted();
        };

        const showClientWarning = (onConfirm) => {
            overlay.remove();
            const wOverlay = document.createElement('div');
            wOverlay.className = 'clear-dialog-overlay';
            wOverlay.style.zIndex = '801';
            const wDialog = document.createElement('div');
            wDialog.className = 'clear-dialog';
            const wMsg = document.createElement('p');
            wMsg.textContent = "Note: the recipient's client may not support message retraction. Messages may still appear on their device.";
            wDialog.appendChild(wMsg);
            const wBtns = document.createElement('div');
            wBtns.className = 'clear-dialog-actions';
            const wCancel = document.createElement('button');
            wCancel.className = 'clear-dialog-btn warning-text-action';
            wCancel.style.color = 'var(--text-muted)';
            wCancel.textContent = 'Cancel';
            wCancel.addEventListener('click', () => { wOverlay.remove(); this.chatView.exitSelectionMode(); });
            const wConfirm = document.createElement('button');
            wConfirm.className = 'clear-dialog-btn warning-text-action';
            wConfirm.style.color = 'var(--error-text)';
            wConfirm.textContent = 'Delete';
            wConfirm.addEventListener('click', () => { wOverlay.remove(); onConfirm(); this.chatView.exitSelectionMode(); });
            wBtns.appendChild(wCancel);
            wBtns.appendChild(wConfirm);
            wDialog.appendChild(wBtns);
            wOverlay.appendChild(wDialog);
            document.body.appendChild(wOverlay);
        };

        const showPartialWarning = () => {
            overlay.remove();
            const pOverlay = document.createElement('div');
            pOverlay.className = 'clear-dialog-overlay';
            pOverlay.style.zIndex = '801';
            const pDialog = document.createElement('div');
            pDialog.className = 'clear-dialog';
            const pMsg = document.createElement('p');
            pMsg.textContent = 'Only some of the selected messages can be deleted for everyone. The rest will only be deleted for you. Continue?';
            pDialog.appendChild(pMsg);
            const pBtns = document.createElement('div');
            pBtns.className = 'clear-dialog-actions';
            const pCancel = document.createElement('button');
            pCancel.className = 'clear-dialog-btn warning-text-action';
            pCancel.style.color = 'var(--text-muted)';
            pCancel.textContent = 'Cancel';
            pCancel.addEventListener('click', () => { pOverlay.remove(); this.chatView.exitSelectionMode(); });
            const pConfirm = document.createElement('button');
            pConfirm.className = 'clear-dialog-btn warning-text-action';
            pConfirm.style.color = 'var(--error-text)';
            pConfirm.textContent = 'Continue';
            pConfirm.addEventListener('click', () => { pOverlay.remove(); showClientWarning(executeRetract); });
            pBtns.appendChild(pCancel);
            pBtns.appendChild(pConfirm);
            pDialog.appendChild(pBtns);
            pOverlay.appendChild(pDialog);
            document.body.appendChild(pOverlay);
        };

        const showPartialModerateWarning = () => {
            overlay.remove();
            const pOverlay = document.createElement('div');
            pOverlay.className = 'clear-dialog-overlay';
            pOverlay.style.zIndex = '801';
            const pDialog = document.createElement('div');
            pDialog.className = 'clear-dialog';
            const pMsg = document.createElement('p');
            pMsg.textContent =
                    'Only some of the selected messages can be moderated. The rest will be skipped. Continue?';
            pDialog.appendChild(pMsg);
            const pBtns = document.createElement('div');
            pBtns.className = 'clear-dialog-actions';
            const pCancel = document.createElement('button');
            pCancel.className = 'clear-dialog-btn warning-text-action';
            pCancel.style.color = 'var(--text-muted)';
            pCancel.textContent = 'Cancel';
            pCancel.addEventListener(
                    'click',
                    () => { pOverlay.remove(); this.chatView.exitSelectionMode(); });
            const pConfirm = document.createElement('button');
            pConfirm.className = 'clear-dialog-btn warning-text-action';
            pConfirm.style.color = 'var(--error-text)';
            pConfirm.textContent = 'Continue';
            pConfirm.addEventListener('click', () => { pOverlay.remove(); executeModerate(); });
            pBtns.appendChild(pCancel);
            pBtns.appendChild(pConfirm);
            pDialog.appendChild(pBtns);
            pOverlay.appendChild(pDialog);
            document.body.appendChild(pOverlay);
        };

        if (anyCanModerate) {
            const moderateBtn = document.createElement('div');
            moderateBtn.className = 'delete-dialog-item';
            moderateBtn.style.color = 'var(--moderate-text)';
            moderateBtn.textContent = 'Delete as moderator';
            moderateBtn.addEventListener('click', () => {
                if (!allCanModerate) {
                    showPartialModerateWarning();
                } else {
                    overlay.remove();
                    this._confirmModerate(executeModerate);
                }
            });
            btnRow.appendChild(moderateBtn);
        }

        if (anyCanRetract) {
            const everyoneBtn = document.createElement('div');
            everyoneBtn.className = 'delete-dialog-item';
            everyoneBtn.style.color = 'var(--error-text)';
            everyoneBtn.textContent = 'Delete for everyone';
            everyoneBtn.addEventListener('click', () => {
                if (!allCanRetract) {
                    showPartialWarning();
                } else {
                    showClientWarning(executeRetract);
                }
            });
            btnRow.appendChild(everyoneBtn);
        }

        const meBtn = document.createElement('div');
        meBtn.className = 'delete-dialog-item';
        meBtn.style.color = 'var(--primary)';
        meBtn.textContent = 'Delete for me';
        meBtn.addEventListener('click', () => { overlay.remove(); executeDeleteForMe(); this.chatView.exitSelectionMode(); });
        btnRow.appendChild(meBtn);

        const cancelBtn = document.createElement('div');
        cancelBtn.className = 'delete-dialog-item';
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => { overlay.remove(); });
        btnRow.appendChild(cancelBtn);

        dialog.appendChild(btnRow);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    // ===== COMPANION ACTIVITY =====

    /**
     * Tell the phone whether this web tab is currently visible to the user.
     * Phone treats "any session active" as user-foreground for the idle/online
     * presence decision — mirrors Android's own switchToForeground/Background.
     */
    _sendActivity(active) {
        if (!this.protocol || !this.connection) return;
        if (this._lastSentActivity === active) return;
        try {
            const { nonce, box } = encrypt(
                JSON.stringify({ action: 'companionActivity', active: !!active }),
                this.protocol.sessionKey
            );
            this.connection.send({ action: 'companionActivity', encrypted: { nonce, box } });
            this._lastSentActivity = active;
        } catch { /* ignore */ }
    }

    // ===== MARK READ =====

    _markRead(conversationUuid) {
        if (!this.protocol) return;
        try {
            const { nonce, box } = encrypt(
                JSON.stringify({ action: 'markRead', conversation: conversationUuid }),
                this.protocol.sessionKey
            );
            this.connection.send({ action: 'markRead', encrypted: { nonce, box } });
        } catch { /* ignore */ }
        // Clear local unread count and update badge immediately
        if (this.state.conversations) {
            const c = this.state.conversations.find(c => c.uuid === conversationUuid);
            if (c) c.unread = 0;
            // Re-render the sidebar row too — _syncTitleUnreadCount only
            // touches the title/tab badge; without this the per-row
            // count stays showing the stale unread until the next list
            // refresh. openConversation already does this; refocus did
            // not, which is the asymmetry the user noticed.
            if (this.convList) this.convList.update(this.state.conversations);
            this._syncTitleUnreadCount();
        }
        // Grace window so a stale conversations payload — one that the
        // phone built and queued before it processed our markRead —
        // can't flip the title back to (1) while we wait. _applyCon-
        // versationsPayload checks this map and forces unread=0 for
        // entries inside the window. Cleared when the phone confirms
        // unread=0 or the window expires.
        if (!this._pendingMarkRead) this._pendingMarkRead = new Map();
        this._pendingMarkRead.set(conversationUuid, Date.now());
    }

    _markAllRead() {
        if (!this.protocol || !this.state.conversations) return;
        // Walk a snapshot — _markRead mutates conv.unread inside the loop
        // and we want to dispatch one markRead per conversation that
        // currently has unread messages. Already-read chats are skipped
        // so the phone doesn't spend a roundtrip per group on a no-op.
        const targets = this.state.conversations.filter(c => (c.unread || 0) > 0);
        for (const c of targets) {
            this._markRead(c.uuid);
        }
        // Re-render the conversation list so the unread badges drop
        // immediately (per-row _markRead only mutates the data; the
        // ConversationList draw is what shows the change).
        if (this.convList) {
            this.convList.update(this.state.conversations);
        }
    }

    // ===== MARK PLAYED (voice note listen state) =====

    _markPlayed(messageUuid, conversationUuid) {
        if (!this.protocol || !messageUuid) return;
        try {
            const { nonce, box } = encrypt(
                JSON.stringify({
                    action: 'markPlayed',
                    uuid: messageUuid,
                    conversation: conversationUuid,
                }),
                this.protocol.sessionKey
            );
            this.connection.send({ action: 'markPlayed', encrypted: { nonce, box } });
        } catch { /* ignore */ }
        // Optimistic local patch + cache write so the flag survives a reload
        // even if the round-trip from Android is slow.
        const result = this.store.updateMessageByUuid(messageUuid, { played: true });
        if (result) {
            (async () => {
                try { await this.cache.storeMessages(result.convUuid, [result.msg]); } catch {}
            })();
        }
    }

    // ===== TYPING INDICATORS =====

    _sendTyping() {
        if (!this.protocol || !this.state.currentConversation) return;
        const uuid = this.state.currentConversation.uuid;
        // Throttle the composing=true frame. The peer only needs to know we're
        // typing; re-encrypting and sending a WebSocket frame to the relay+phone
        // on every keystroke is wasted CPU/battery/relay load. Send once on the
        // transition to "typing" (or when switching into a different chat), then
        // at most once per REFRESH_MS to keep the peer's indicator from timing
        // out during sustained typing.
        const now = Date.now();
        const REFRESH_MS = 2000;
        if (this._typingActiveConv !== uuid || (now - (this._typingLastSent || 0)) >= REFRESH_MS) {
            try { this.protocol.sendTyping(uuid, true); } catch { /* ignore */ }
            this._typingActiveConv = uuid;
            this._typingLastSent = now;
        }
        // Reset timer — stop typing after 3s of inactivity. Send the "stopped"
        // to the chat we were actually typing in, even if focus moved since.
        clearTimeout(this._typingTimer);
        this._typingTimer = setTimeout(() => {
            this._typingActiveConv = null;
            try {
                this.protocol.sendTyping(uuid, false);
            } catch { /* ignore */ }
        }, 3000);
    }

    // ===== REAL-TIME MESSAGES =====

    /**
     * Asks Android to fetch URL preview metadata. The browser cannot
     * cross-origin fetch arbitrary URLs, so all preview fetches round-trip
     * through Android's UrlPreviewService (same code path the Android UI
     * uses, so safety guards + master switch + YouTube oEmbed shortcut
     * apply identically). Resolves to the preview JSON or null on failure
     * / timeout.
     */
    fetchUrlPreview(url) {
        if (!this.protocol || !url) return Promise.resolve(null);
        return new Promise(resolve => {
            const requestId = (typeof crypto !== 'undefined' && crypto.randomUUID)
                    ? crypto.randomUUID()
                    : 'req-' + Date.now() + '-' + Math.random().toString(36).slice(2);
            const timer = setTimeout(() => {
                this._urlPreviewPending.delete(requestId);
                resolve(null);
            }, 12000);
            this._urlPreviewPending.set(requestId, { resolve, timer });
            this.protocol._sendEncrypted({
                action: 'urlPreviewFetch',
                requestId,
                url,
            });
        });
    }

    _handleRealtimeMessage(data) {
        // Tearing down for a "tap to refresh" reload — ignore every push so we
        // don't advance/persist the seq cursor past a message we won't durably
        // store before unload (the relay replays it to the fresh page).
        if (this._applyingUpdate) return;
        // Single-shot resume's overflow signal: the phone's seq ring didn't
        // cover our lastSeq, so the inline replay was skipped. Mark the
        // resume path as too-old so the awaited _tryReconnect routes
        // through delta-sync instead. The flag is consumed and cleared
        // back to false inside _tryReconnect.
        if (data.type === 'catchUpTooOld') {
            this._inlineReplayTooOld = true;
            // Wake any inline-replay waiter so it resolves immediately (to a
            // delta-sync) instead of sitting out its full timeout.
            if (this._inlineReplayDoneResolve) this._inlineReplayDoneResolve();
            return;
        }
        // Inline-replay contiguity sentinel: the phone finished streaming the
        // replay and tells us the seq it covered up to. The waiter compares it
        // against our CONTIGUOUS cursor — if any frame was silently dropped
        // mid-replay that cursor is short of upToSeq and we delta-sync instead.
        if (data.type === 'inlineReplayDone') {
            this._inlineReplayDoneSeq = data.upToSeq;
            if (this._inlineReplayDoneResolve) this._inlineReplayDoneResolve();
            return;
        }
        // Relay-side peer-state push: the phone has disconnected from the
        // relay (our WS to the relay is still alive). Without this push,
        // we'd wait for our 15 s ping watchdog to notice the dead bridge.
        // Surface the banner immediately so the user isn't sending into
        // the void. State stays 'connected' — the link IS connected to
        // the relay, just the peer has left.
        if (data.type === 'peer_gone' && data.role === 'phone') {
            this._failureMode = 'phone-not-bridged';
            // Arm the "phone may be asleep" banner hint: one-shot re-render
            // ~20s in (the 1-Hz countdown timer doesn't run for keepForever
            // sessions, so the flip needs its own tick).
            this._phoneGoneAt = Date.now();
            clearTimeout(this._phoneAsleepHintTimer);
            this._phoneAsleepHintTimer = setTimeout(
                    () => this._renderReconnectBannerText(), 21000);
            // Reject everything already awaiting a phone reply (requests AND
            // media streams) — the phone is gone, so letting them ride out
            // their full 30s timeouts (worse with the send retry ladder) just
            // strands the UI. Same cancel the socket-close path does at
            // _handleDisconnect.
            try { this.protocol?.cancelPendingRequests('Phone disconnected'); } catch {}
            this._showReconnectBannerGraced();
            // Bridge axis — _failureMode is already 'phone-not-bridged' above;
            // recompute so the compose bar reflects it without touching the WS
            // axis (the WS to the relay is still up).
            this._recomputeComposeConnState();
            this._renderReconnectBannerText();
            return;
        }
        if (data.type === 'peer_back' && data.role === 'phone') {
            if (this._failureMode === 'phone-not-bridged') {
                this._failureMode = null;
                this._showReconnectBanner(false);
                this._recomputeComposeConnState();
            }
            return;
        }
        // Late re-bridge: if the phone rejoins AFTER the relay's grace window has
        // expired, the relay sends us (the surviving side, still 'connected') a
        // fresh `bridged` instead of `peer_back`. Without handling it here the
        // banner stays on "Waiting for your phone" forever even though the phone
        // has fully re-bridged (the phone↔relay link is live — it's only our UI
        // that's stuck). Treat it exactly like peer_back. The phone re-sends its
        // presence/state on its own bridge, so just clearing the banner is enough.
        // Fire on a late re-bridge whenever we're still 'connected', not only
        // when _failureMode was set to 'phone-not-bridged'. That flag is set by
        // the peer_gone push (above) — but if peer_gone was dropped by the proxy
        // or never sent for a silently-dead phone, the flag stays null and this
        // handler would no-op, silently dropping the gap's events. The banner is
        // only cleared if it was actually showing.
        if (data.action === 'bridged'
                && (this._failureMode === 'phone-not-bridged'
                        || this._connState === 'connected')) {
            if (this._failureMode === 'phone-not-bridged') {
                this._failureMode = null;
                this._showReconnectBanner(false);
                this._recomputeComposeConnState();
            }
            // Events that happened during the outage gap were never delivered
            // (we never ran the reconnect handshake) — catch up so missed
            // messages appear instead of silently going missing.
            this._recoverFromLateBridge();
            // The relay can say `bridged` while the phone is a silently-dead TCP
            // peer. We've optimistically cleared the banner, so kick a tight
            // liveness probe: if the phone doesn't pong in ~5s the socket tears
            // down and we reconnect, instead of sitting "connected" but broken.
            try { this.connection?.probe?.(); } catch {}
            return;
        }
        // Clear stale "not connected" banner — real-time data means account is online
        const banner = document.getElementById('chat-banner');
        if (banner && banner.textContent === 'Account is not connected') {
            banner.style.display = 'none';
        }
        if (data.type === 'toast' && data.message) {
            this._showToast(data.message);
            return;
        }
        if (data.type === 'historyCleared') {
            // Durable phone-side clear (seq-recorded, replays after a gap):
            // purge every copy we hold — memory store, IndexedDB, the open
            // pane — and reset the sidebar preview. The conversation row
            // itself survives.
            const clearedUuid = data.conversation;
            this.store.setMessages(clearedUuid, []);
            try { this.cache.clearConversationMessages(clearedUuid); } catch {}
            const clearedConv = (this.state.conversations || [])
                    .find(x => x.uuid === clearedUuid);
            if (clearedConv) {
                clearedConv.lastMessage = null;
                clearedConv.unread = 0;
                if (this.convList) this.convList.update(this.state.conversations);
                this._syncTitleUnreadCount();
            }
            if (this.state.currentConversation?.uuid === clearedUuid && this.chatView) {
                this.chatView.setMessages([]);
            }
            return;
        }
        if (data.type === 'convRead') {
            // Phone-side (or sibling-device) read — clear the badge and any
            // notification for that chat NOW instead of waiting ~5-8s for the
            // debounced conversations delta. Live-only frame; reconnects
            // re-snapshot unread via the conversation payload.
            const readConv = (this.state.conversations || [])
                    .find(x => x.uuid === data.conversation);
            if (readConv && (readConv.unread || 0) > 0) {
                readConv.unread = 0;
                if (this.convList) this.convList.update(this.state.conversations);
                this._syncTitleUnreadCount();
            }
            const liveNotif = this._liveNotifications?.get(data.conversation);
            if (liveNotif) {
                try { liveNotif.close(); } catch {}
                this._liveNotifications.delete(data.conversation);
            }
            const inApp = document.getElementById('in-app-notif');
            if (inApp && inApp.dataset.convUuid === data.conversation) inApp.remove();
            return;
        }
        if (data.type === 'rosterChanged' && data.contacts) {
            const conv = this.state.currentConversation;
            if (!conv) return;
            const ci = data.contacts.find(c => c.uuid === conv.uuid);
            if (!ci) return;
            // Update chat banner directly from pushed data
            const bannerEl = document.getElementById('chat-banner');
            if (bannerEl) {
                if (ci.pendingSubscription && ci.inRoster) {
                    bannerEl.innerHTML = '';
                    const text = document.createElement('span');
                    text.textContent = 'Contact asks for presence subscription';
                    const btn = document.createElement('button');
                    btn.className = 'chat-banner-btn';
                    btn.textContent = 'Allow';
                    btn.onclick = () => {
                        this.protocol.updateContact(conv.uuid, 'subscription', 'allow');
                        bannerEl.style.display = 'none';
                    };
                    bannerEl.appendChild(text);
                    bannerEl.appendChild(btn);
                    bannerEl.style.display = 'flex';
                } else if (bannerEl.textContent.includes('subscription')) {
                    bannerEl.style.display = 'none';
                }
            }
            // Mirror the new disableCalls flag onto the open conversation
            // object so the chat-toolbar audio/video buttons re-evaluate
            // without needing to re-fetch contactInfo.
            if (typeof ci.disableCalls === 'boolean'
                    && conv.disableCalls !== ci.disableCalls) {
                conv.disableCalls = ci.disableCalls;
                const isDirectChat = conv.mode === 0;
                const callsBlocked = !!conv.disableCalls;
                const audioBtn = document.getElementById('call-audio-btn');
                const videoBtn = document.getElementById('call-video-btn');
                if (audioBtn) audioBtn.style.display =
                        (isDirectChat && !callsBlocked) ? '' : 'none';
                if (videoBtn) videoBtn.style.display =
                        (isDirectChat && !callsBlocked) ? '' : 'none';
            }
            // Same realtime mirror for the per-contact PING-vibrate flag.
            if (typeof ci.disablePingVibrate === 'boolean'
                    && conv.disablePingVibrate !== ci.disablePingVibrate) {
                conv.disablePingVibrate = ci.disablePingVibrate;
            }
            // Live-mirror block/unblock (done on the phone, or pushed from
            // another device via the blocklist). Renders/clears the same
            // banner the fetchMessages handler builds — previously the open
            // chat kept stale blocked state until reopened.
            if (typeof ci.blocked === 'boolean' && conv.blocked !== ci.blocked) {
                conv.blocked = ci.blocked;
                if (bannerEl) {
                    if (ci.blocked) {
                        bannerEl.innerHTML = '';
                        const text = document.createElement('span');
                        text.textContent = 'This contact is blocked.';
                        const btn = document.createElement('button');
                        btn.className = 'chat-banner-btn';
                        btn.textContent = 'Unblock';
                        btn.onclick = () => {
                            this.protocol.unblockContact(conv.uuid);
                            bannerEl.style.display = 'none';
                        };
                        bannerEl.appendChild(text);
                        bannerEl.appendChild(btn);
                        bannerEl.style.display = 'flex';
                    } else if (bannerEl.textContent.includes('blocked')) {
                        bannerEl.style.display = 'none';
                    }
                }
            }
            // Update contact details presence rows if open
            const details = document.getElementById('contact-details');
            if (details && details.style.display !== 'none') {
                this.showContactDetails(conv);
            }
            // If the new-conversation picker is open, refresh its contact list
            // so additions/removals from any source reflect immediately.
            const picker = document.getElementById('contact-picker');
            if (picker && picker.style.display !== 'none' && this.protocol) {
                this.protocol.fetchContacts(this._contactsDigest).then(d => {
                    this._applyContactsPayload(d);
                    this._renderActiveTab();
                }).catch(() => {});
            }
            return;
        }
        if (data.action === 'setKeepForever') {
            // Phone-driven keep-forever toggle: persist FIRST, then ack.
            // The phone only flips its own DB row once the ack lands —
            // so until we write to localStorage and reply, the toggle
            // there is showing "pending". Storing it in the saved
            // session blob (not a memory-only field) means an F5 keeps
            // the same value, and every countdown gate reads it from
            // the same place.
            const desired = !!data.keepForever;
            this._updateSavedSession({ keepForever: desired });
            try {
                this.protocol?._sendEncrypted({
                    action: 'setKeepForeverAck',
                    requestId: data.requestId,
                    keepForever: desired,
                });
            } catch (err) {
                console.warn('Failed to send setKeepForeverAck:', err);
            }
            // If the reconnect banner is up, the countdown row may need
            // to appear or disappear immediately to reflect the new
            // value (no need to wait for the next 1-Hz tick).
            try { this._renderReconnectBannerText(); } catch {}
            return;
        }
        if (data.action === 'serverShutdown') {
            // purgeKeepForever=true means the server has also wiped the
            // session row (e.g. because the user removed the last account).
            // Treat it as a hard kill regardless of the keep-alive flag —
            // there's nothing on the server side to resume against.
            if (this._isKeepForever() && !data.purgeKeepForever) {
                // Keep-alive session — just wait for server to come back
                this._handleDisconnect();
            } else {
                this._intentionalDisconnect = true;
                this._destroySession('Web companion has been turned off.');
            }
            return;
        }
        if (data.action === 'settings' && data.values) {
            const next = {
                sendUrlPreviews: !!data.values.send_url_previews,
                sendUrlPreviewsInEncryptedChats:
                        !!data.values.send_url_previews_in_encrypted_chats,
                hideDeletedMessages: !!data.values.hide_deleted_messages,
                hideStoriesBadge: !!data.values.hide_stories_badge,
                // Feature Guard master switch (default ON when absent), mirrors
                // Android — gates the view-once / disappearing-messages arming.
                featureGuard: data.values.feature_guard !== false,
                // Picture policy for upload pre-scaling (see
                // _preScaleImageForUpload). Absent on old APKs → no pre-scale.
                pictureCompression: data.values.picture_compression || null,
                pictureMaxEdge: data.values.picture_max_edge || 0,
                pictureQuality: data.values.picture_quality || 0,
            };
            this.settings = next;
            try { localStorage.setItem('companion-settings', JSON.stringify(next)); } catch {}
            // Apply the "hide deleted messages" preference globally via
            // a class on <body> — main.css collapses any `.message-row`
            // tagged `.deleted` when this class is set. Realtime: as
            // soon as the Android pref toggles, the broadcast flips
            // this class without the user reloading.
            document.body.classList.toggle('hide-deleted', next.hideDeletedMessages);
            // Re-evaluate the sidebar's stories-tab badge — the same
            // broadcast carries the hide-toggle, so flipping the pref
            // on Android immediately reflects here without a refresh.
            try { this._updateStoriesTabBadge(); } catch {}
            // Notify UI so any open compose card re-evaluates immediately.
            window.dispatchEvent(new CustomEvent('companion-settings-changed',
                    { detail: next }));
            return;
        }
        if (data.action === 'urlPreviewResult') {
            const pending = this._urlPreviewPending.get(data.requestId);
            if (pending) {
                this._urlPreviewPending.delete(data.requestId);
                clearTimeout(pending.timer);
                pending.resolve(data.preview || null);
            }
            return;
        }
        // Track seq so catchUp on reconnect can ask for everything newer.
        // Advance the IN-MEMORY cursor immediately (a live reconnect catches up
        // from here), but do NOT persist to localStorage yet: the durable
        // cursor must never outrun the durable message write below, or a reload
        // landing between the two resumes PAST a message that was never stored
        // and it's lost forever. The persisted cursor is advanced only after
        // storeMessages resolves (message branch). Non-message frames advance
        // only the in-memory cursor; after a reload we re-request from the last
        // durably-stored message seq and replay them idempotently.
        // Advance the seq cursors. _lastSeq is the live-reconnect catchUp cursor;
        // the contiguous cursor (advances on a gap-free step only) backs the
        // inline-replay completeness check — an interior frame dropped by the
        // ack-less relay leaves it short of upToSeq and forces a delta-sync
        // fallback, where raw _lastSeq would re-advance past the gap and mask it.
        const advanceSeq = () => {
            if (typeof data.seq !== 'number') return;
            if (data.seq > (this._lastSeq || 0)) this._lastSeq = data.seq;
            if (data.seq === (this._inlineReplayContigSeq || 0) + 1) {
                this._inlineReplayContigSeq = data.seq;
            }
            // Ack-ring live gap detection. Only when the phone advertises
            // seqAdvance (else self-send seq exclusions poison the cursor) and we
            // are fully connected. Adopt the first live seq as the baseline; a
            // frame beyond baseline+1 means the ack-less relay silently dropped
            // an interior frame -> schedule a targeted catchUp. Then step the
            // cursor over any of our OWN seqs sitting right after it.
            if (this._seqAdvanceCapable && this._connState === 'connected') {
                if (this._liveContigSeq == null) {
                    this._liveContigSeq = data.seq;
                } else if (data.seq === this._liveContigSeq + 1) {
                    this._liveContigSeq = data.seq;
                } else if (data.seq > this._liveContigSeq + 1) {
                    this._scheduleLiveGapFill();
                }
                this._advanceLiveContigOverOwned();
            }
        };
        // seqAdvance: the phone disclosing a seq it assigned to THIS session's own
        // event (withheld from our broadcast because we optimistically rendered
        // it). Record it as "owned" so the live cursor can step over it, fold it
        // into the cursor, and stop — there is no content to process.
        if (data.type === 'seqAdvance') {
            if (typeof data.seq === 'number') this._ownSeqs.add(data.seq);
            advanceSeq();
            return;
        }
        // Non-message frames carry no durable payload, so ack their seq now. For
        // message frames, defer the advance until AFTER the in-memory store-add
        // below so a throw in between can't push the live catchUp cursor past a
        // message we never handled (the next catchUp then re-requests it, and the
        // store dedupes the replay).
        if (data.type !== 'message') advanceSeq();
        if (data.type === 'message') {
            if (!data.conversation || !data.uuid) { advanceSeq(); return; }
            // Mark this conv's in-memory snapshot as stale-from-push so the
            // openConversation freshness gate forces a server refresh even
            // if fetchedAt is recent — read markers / reactions on existing
            // bubbles need re-pulling.
            this.store.setMeta(data.conversation, { pushSince: Date.now() });
            // XEP-0308 correction from another device: drop the predecessor
            // bubble(s) before adding the new one so the chat doesn't show
            // both the pre- and post-edit versions side by side.
            if (Array.isArray(data.replaces) && data.replaces.length > 0) {
                for (const oldUuid of data.replaces) {
                    if (oldUuid && oldUuid !== data.uuid) {
                        this.store.removeMessage(data.conversation, oldUuid);
                    }
                }
            }
            // Write to store — dedupe happens there, subscriber renders if active
            const added = this.store.addMessage(data.conversation, data);
            // Cursor is safe to advance now: the message is in the store (or was
            // already, if this is a duplicate). A throw above this point leaves
            // the cursor put, so the next catchUp re-requests the message.
            advanceSeq();
            if (!added) return; // duplicate
            // Persist the durable cursor ONLY after the IndexedDB write lands,
            // and serialize writes through a single tail-promise so the cursor
            // advances in arrival (seq) order. This guarantees the persisted
            // 'companion-lastSeq' never points past a message that isn't durably
            // stored: a reload resumes from the last durably-written seq and
            // anything newer is replayed by catchUp. (Replaces the old
            // fire-and-forget write whose loss window dropped messages.)
            const seqToPersist = data.seq;
            this._durableWriteChain = (this._durableWriteChain || Promise.resolve())
                .then(() => this.cache.storeMessages(data.conversation, [data]))
                .then(() => {
                    if (typeof seqToPersist === 'number'
                            && seqToPersist > (this._persistedSeq || 0)) {
                        this._persistedSeq = seqToPersist;
                        try { localStorage.setItem('companion-lastSeq', String(seqToPersist)); } catch {}
                    }
                })
                .catch(() => {});
            const isCurrentChat = this.store.isActive(data.conversation);
            if (isCurrentChat) {
                if (data.hasMedia && data.mimeType && !data.imageData && !data.mediaData && !data.needsDownload) {
                    this._fetchMediaInline(data);
                }
                // Only auto-mark read when the user can actually see it —
                // the chat is open AND the window has OS focus. Without
                // the focus guard, alt-tabbing away while a chat is open
                // would silently clear new messages from the unread count
                // and short-circuit notifications. The refocus handler
                // catches up on the accumulated unreads when the user
                // comes back to the window.
                if (this._tabFocused) {
                    this._scheduleMarkRead(data.conversation);
                }
            }
            const isRecent = !data.timestamp || (Date.now() - data.timestamp) < 60000;
            if (data.status === 0 && isCurrentChat && isRecent && this._tabFocused && this._audioUnlocked) {
                try { this._soundIn.currentTime = 0; this._soundIn.play()?.catch(() => {}); } catch {}
            }
            this._notify(data);
            // Optimistic conv-list update: bump lastMessage / sortTime in
            // place so the sidebar preview reflects this message immediately,
            // even when the message is an outgoing carbon from another device
            // (where waiting for the next loadConversations round trip leaves
            // the preview stale).
            const convs = this.state.conversations;
            if (Array.isArray(convs)) {
                const c = convs.find(x => x.uuid === data.conversation);
                if (c) {
                    const newer = !c.lastMessage
                            || (data.timestamp || 0) >= (c.lastMessage.timestamp || 0);
                    if (newer) {
                        // A delivered message supersedes any "typing…" preview
                        // for this row — clear it (and its auto-clear timer)
                        // so the row shows the new message immediately.
                        c.isTyping = false;
                        c.typingLabel = '';
                        this._clearTyping(c.uuid);
                        c.lastMessage = {
                            uuid: data.uuid,
                            body: data.body,
                            timestamp: data.timestamp,
                            status: data.status,
                            // Carry the media fields so the sidebar preview shows
                            // the media icon (e.g. voice note) immediately instead
                            // of the raw aesgcm:// URL until the next full sync.
                            hasMedia: !!data.hasMedia,
                            mimeType: data.mimeType,
                            viewOnce: !!data.viewOnce,
                            senderName: data.senderName,
                        };
                        c.sortTime = data.timestamp || c.sortTime;
                        // Remember this optimistic reorder so a stale payload
                        // (built before the phone processed this message) can't
                        // drag the row back down the list and flicker the order
                        // (jumps to top, snaps back, jumps to top again).
                        if (data.timestamp) {
                            if (!this._pendingOrderBump) this._pendingOrderBump = new Map();
                            this._pendingOrderBump.set(c.uuid, { ts: data.timestamp, at: Date.now() });
                        }
                        // Within the pendingMarkRead grace window the phone may
                        // still report a stale unread that predates our
                        // mark-read; keep our local 0 in that case.
                        const pendingMarkRead = this._pendingMarkRead?.has(c.uuid)
                                && Date.now() - this._pendingMarkRead.get(c.uuid) < 5000;
                        if (typeof data.convUnread === 'number') {
                            if (!pendingMarkRead || data.convUnread === 0) {
                                c.unread = data.convUnread;
                                if (data.convUnread === 0) this._pendingMarkRead?.delete(c.uuid);
                            }
                        } else if (data.status === 0) {
                            // No authoritative count in this push: optimistically
                            // bump the badge NOW so it appears with the subtitle
                            // instead of lagging until the debounced
                            // loadConversations reconciles it. status===0 means a
                            // received message (not our own carbon). Skip when the
                            // message is being auto-marked-read in the open, focused
                            // chat, or while a local mark-read is still settling.
                            const markedReadHere = isCurrentChat && this._tabFocused;
                            if (!markedReadHere && !pendingMarkRead) {
                                c.unread = (c.unread || 0) + 1;
                            }
                        }
                        // Colour the badge correctly right away. The badge's
                        // gray-vs-green is driven by c.shouldNotify, which the
                        // optimistic bump leaves stale (gray) until the next
                        // loadConversations. data.notify is Android's per-message
                        // notify decision — the exact signal the title counter
                        // keys off — so a notifying received message should show a
                        // green (non-muted) badge immediately, not gray-then-green.
                        // Only promote (never demote) so a prior notifying unread
                        // isn't wrongly grayed; loadConversations reconciles.
                        if ((c.unread || 0) > 0 && data.status === 0 && data.notify !== false) {
                            c.shouldNotify = true;
                        }
                        // One coalesced flush per frame: renders the row badge
                        // AND the Chats-tab/title badge together, and absorbs
                        // a replay burst into a single sidebar sort/reconcile
                        // instead of one per message.
                        this._scheduleSidebarRefresh();
                    }
                }
            }
            // Optimistic update above keeps the sidebar in sync immediately;
            // coalesce the authoritative refresh so a burst of messages
            // doesn't fire one full roster fetch per arrival.
            this._scheduleConversationsRefresh();
        } else if (data.type === 'status') {
            // Route through store — subscriber updates the rendered message-status icon if active
            const result = this.store.updateMessageByUuid(data.uuid, { status: data.status });
            // Stash the error detail (separate patch so the fast status-icon path above still
            // fires) so a live failure offers "Show error message".
            if (data.errorMessage !== undefined) {
                this.store.updateMessageByUuid(data.uuid, { errorMessage: data.errorMessage });
                // Also push onto the ChatView's own message object — the store
                // patch alone only repaints the DOM; the context menu reads the
                // render-closure message, so without this the option stays hidden
                // on a freshly-failed message.
                if (this.chatView) this.chatView.setMessageError(data.uuid, data.errorMessage);
            }
            if (data.status === 2 && result) {
                // Only play delivery sound if the message is in the currently open chat
                if (this.store.isActive(result.convUuid) && this._audioUnlocked) {
                    try { this._soundOut.currentTime = 0; this._soundOut.play()?.catch(() => {}); } catch {}
                }
            }
            // Clear the upload-to-server progress bar only on a
            // *terminal* status — SEND (2) or SEND_FAILED (3). Excludes
            // WAITING (5) and OFFERED (6) because the phone emits those
            // *while* the upload is still pending (e.g. resendFailedMessages
            // flips STATUS_WAITING on a resend); a >=2 check would hide
            // the bar the moment the user taps retry or the upload pauses
            // for a cert prompt, then never bring it back.
            if ((data.status === 2 || data.status === 3)
                    && this._uploadMessageUuid && data.uuid === this._uploadMessageUuid) {
                this._serverUploadProgress = 1.0;
            }
        } else if (data.type === 'messageRemoved') {
            // A never-sent (failed) message removed on the phone must vanish
            // here too — it left no tombstone there, so it leaves none here.
            const existing = this.store.getMessageByUuid(data.uuid);
            if (existing && existing.msg && existing.msg.status === 3) {
                try { this.store.removeMessage(existing.convUuid, data.uuid); } catch {}
                try { this.cache.deleteMessage(data.uuid); } catch {}
                try { if (this.chatView) this.chatView.removeMessage(data.uuid); } catch {}
                return;
            }
            // Phone tombstones in some paths (1:1 retraction) but for
            // MUC retractions / moderation it deletes from DB and emits
            // this "removed" signal. Locally, treat it as an isDeleted
            // marker so the "Hide deleted messages" preference controls
            // visibility: off → row stays as "This message was
            // deleted"; on → body.hide-deleted CSS collapses the row.
            // Vanishing unconditionally bypasses the setting.
            const result = this.store.updateMessageByUuid(
                    data.uuid, { isDeleted: true });
            if (result) {
                (async () => {
                    try {
                        await this.cache.storeMessages(
                                result.convUuid, [result.msg]);
                    } catch {}
                })();
            } else {
                // Not in the in-memory store (chat never opened this
                // session) — drop the cached copy so a cold open
                // doesn't resurrect the pre-deletion body.
                try { this.cache.deleteMessage(data.uuid); } catch {}
            }
        } else if (data.type === 'messageUpdate') {
            // Route through store — subscriber re-renders if active.
            // First, locate the existing message so we can keep
            // unchanged-field noise out of the patch — specifically
            // isDeleted/isFileDeleted, which the messageUpdated
            // subscriber treats as a structural-change signal (it
            // tears down and rebuilds the row via replaceMessage,
            // which kills any in-progress voice playback). The phone
            // broadcasts both fields on every messageUpdate even when
            // they're still false, so without this filter the very
            // first listen of a received voice note destroys its own
            // audio mid-play during the markPlayed round-trip.
            let existing = null;
            for (const c of (this.state.conversations || [])) {
                const list = this.store.getMessages(c.uuid);
                if (!list) continue;
                const found = list.find(m => m && m.uuid === data.uuid);
                if (found) { existing = found; break; }
            }
            const patch = {};
            if (data.reactions) patch.reactions = data.reactions;
            if (data.body !== undefined) patch.body = data.body;
            if (data.status !== undefined) patch.status = data.status;
            if (data.edited) patch.edited = true;
            // Only include isDeleted/isFileDeleted when they actually
            // transition. Out-of-bounds case (no `existing` lookup
            // hit — message not in the store yet) still defaults to
            // including the value so the first push for a brand-new
            // message lands correctly.
            if (data.isDeleted !== undefined
                    && (!existing || !!data.isDeleted !== !!existing.isDeleted)) {
                patch.isDeleted = !!data.isDeleted;
            }
            if (data.isFileDeleted !== undefined
                    && (!existing || !!data.isFileDeleted !== !!existing.isFileDeleted)) {
                patch.isFileDeleted = !!data.isFileDeleted;
            }
            // Only on an actual transition — otherwise every messageUpdate for a
            // view-once note would trigger a structural rebuild (see subscriber)
            // and interrupt an in-progress one-time voice playback.
            if (data.viewOnce !== undefined
                    && (!existing || !!data.viewOnce !== !!existing.viewOnce)) {
                patch.viewOnce = !!data.viewOnce;
            }
            if (data.viewOnceSpent !== undefined
                    && (!existing || !!data.viewOnceSpent !== !!existing.viewOnceSpent)) {
                patch.viewOnceSpent = !!data.viewOnceSpent;
            }
            if (data.readBy) patch.readBy = data.readBy;
            if (data.played !== undefined) patch.played = data.played;
            if (data.fileAvailable !== undefined) {
                patch.fileAvailable = !!data.fileAvailable;
                patch.needsDownload = !data.fileAvailable;
            }
            if (data.hasMedia !== undefined) patch.hasMedia = !!data.hasMedia;
            if (data.mimeType !== undefined) patch.mimeType = data.mimeType;
            // Terminal status only — SEND (2) or SEND_FAILED (3). See
            // the matching comment in the 'status' branch above for why
            // WAITING (5) / OFFERED (6) must NOT clear the bar.
            if ((data.status === 2 || data.status === 3)
                    && this._uploadMessageUuid && data.uuid === this._uploadMessageUuid) {
                this._serverUploadProgress = 1.0;
            }
            if (data.thumbnail) { patch.thumbnail = data.thumbnail; patch.thumbWidth = data.thumbWidth; patch.thumbHeight = data.thumbHeight; }
            if (data.fileSize) patch.fileSize = data.fileSize;
            if (data.fileType) patch.fileType = data.fileType;
            // For edits, Android changes the message UUID — update it so future
            // server fetches (which use the new UUID) match the cached message
            if (data.newUuid) patch.uuid = data.newUuid;
            const result = this.store.updateMessageByUuid(data.uuid, patch);
            if (result) {
                const needsPersist = patch.body !== undefined || patch.edited || patch.isDeleted || data.newUuid || patch.played !== undefined;
                if (needsPersist) {
                    (async () => {
                        try {
                            // Delete old UUID entry first, then store with new UUID
                            if (data.newUuid) await this.cache.deleteMessage(data.uuid);
                            await this.cache.storeMessages(result.convUuid, [result.msg]);
                        } catch {}
                    })();
                }
            }
        } else if (data.type === 'typing') {
            // Aggregates multiple typers in a group (the relay sends one event
            // per occupant). Updates both the chat-list preview and, when this
            // conversation is open, the header subtitle.
            this._updateTyping(data.conversation, data.composing, data.senderName);
        } else if (data.type === 'callIncoming') {
            this._handleIncomingCall(data);
        } else if (data.type === 'callSdpOffer') {
            this._handleCallSdpOffer(data);
        } else if (data.type === 'callIceCandidate') {
            this._handleCallIceCandidate(data);
        } else if (data.type === 'callAccepted') {
            this._handleCallAccepted(data);
        } else if (data.type === 'callStatus') {
            this._handleCallStatus(data);
        } else if (data.type === 'callIceServers') {
            if (this._pendingIceServersResolve) {
                this._pendingIceServersResolve(data);
                this._pendingIceServersResolve = null;
            }
        } else if (data.type === 'callSessionId') {
            if (this._callManager) this._callManager.sessionId = data.sessionId;
        } else if (data.type === 'callSilence') {
            if (this._ringtone) this._ringtone.volume = 0;
            const silenceBtn = document.getElementById('call-silence-btn');
            if (silenceBtn) silenceBtn.style.display = 'none';
        } else if (data.type === 'callTerminated') {
            this._handleCallTerminated(data);
        } else if (data.type === 'callContentAdd') {
            this._handleCallContentAdd(data);
        } else if (data.type === 'callContentAccepted') {
            this._handleCallContentAccepted(data);
        } else if (data.type === 'callContentRejected') {
            this._handleCallContentRejected(data);
        } else if (data.type === 'mucUpdate') {
            // Always persist memberAvatarHashes when they arrive, regardless
            // of which chat is currently open. Otherwise a push for a group
            // the user isn't viewing is silently discarded, and when they
            // later open it the conv has no hash map and the renderer falls
            // back to initials until a fresh fetchMessages roundtrip
            // returns one. With this, we capture the map on any mucUpdate
            // and prewarm the avatar cache so the next open paints
            // instantly.
            if (data.conversation && data.memberAvatarHashes) {
                const targetConv = (this.state.conversations || [])
                    .find(c => c.uuid === data.conversation);
                if (targetConv) {
                    targetConv.memberAvatarHashes = data.memberAvatarHashes;
                    this.cache.storeConversations([targetConv]).catch(() => {});
                }
                if (this.avatarCache) {
                    this.avatarCache.prefetch(
                            Object.values(data.memberAvatarHashes));
                }
            }
            // Voice-request list badge + notification for ANY conversation
            // (not just the open one) — mirrors the Android moderator badge.
            if (Array.isArray(data.voiceRequests)) {
                this._applyVoiceRequests(data.conversation, data.voiceRequests);
            }
            // MUC state changed — update from pushed data directly
            const currentConv = this.state.currentConversation;
            if (currentConv && data.conversation === currentConv.uuid) {
                // Live banner: kick/ban appears immediately, rejoin clears it.
                this._applyMucBanner(currentConv, data.mucError, data.mucErrorAction);
                // Cache the MUC config so showContactDetails/group settings use fresh data
                if (!this._mucConfigCache) this._mucConfigCache = {};
                this._mucConfigCache[data.conversation] = data;
                // Keep the Server-info dialog's fields fresh on the live conv.
                if (data.mamSupport !== undefined) currentConv.mamSupport = data.mamSupport;
                if (data.occupantId !== undefined) currentConv.occupantId = data.occupantId;
                if (data.moderation !== undefined) currentConv.moderation = data.moderation;
                // Live refresh of "can I invite?" so the kebab updates when the room comes online.
                if (data.canInvite !== undefined) this._setCanInvite(currentConv, data.canInvite);
                // Voice requests — drive the toolbar badge + any open dialog in realtime.
                if (data.voiceRequests !== undefined) currentConv._voiceRequests = data.voiceRequests;
                if (data.canModerateVoice !== undefined) this._setCanModerateVoice(currentConv.uuid, data.canModerateVoice);
                this._updateVoiceRequestsUI(currentConv);
                // Participation gate — re-apply live (e.g. demoted to visitor / regained voice).
                if (data.mucParticipating !== undefined) {
                    this._applyComposeParticipation(currentConv, data.mucParticipating);
                }
                // Members → the single version-guarded store. It derives
                // onlineNicks (role !== "none", matching Android) and refreshes
                // read markers. The rev guard drops a stale/out-of-order push so
                // a member's role never flickers back to an old value.
                if (Array.isArray(data.members)) {
                    this._setMucMembers(data.conversation, data.members, data.mucRev);
                }
                // The initial message-history response may have raced the
                // MUC join and shipped an empty avatar-hash map. The push
                // carries the up-to-date hashes; propagate to the live
                // chatView and re-render existing bubbles so initials
                // painted earlier get painted over. (Persistence + cache
                // prefetch already happened in the outer block above so
                // both the current chat and background chats are covered.)
                if (data.memberAvatarHashes && this.chatView) {
                    const hadAvatars = !!this.chatView._memberAvatars
                            && Object.keys(this.chatView._memberAvatars).length > 0;
                    this.chatView._memberAvatars = data.memberAvatarHashes;
                    if (!hadAvatars && this.chatView.messages.length > 0) {
                        this.chatView.setMessages(this.chatView.messages);
                    }
                }
                // Authoritative subtitle from the phone.
                if (data.subtitle !== undefined && data.subtitle !== null) {
                    this._setHeaderSubtitle(currentConv, data.subtitle);
                    this.store.setMeta(currentConv.uuid, { subtitle: data.subtitle });
                }
                // Refresh contact details if open — uses cached config. Anchor
                // to whatever the panel is showing (could be a member's 1:1),
                // not blindly the group, so we don't clobber a member view.
                const detailsEl = document.getElementById('contact-details');
                if (detailsEl && detailsEl.style.display !== 'none') {
                    this.showContactDetails(this._detailsConv || currentConv);
                }
            }
        } else if (data.type === 'historyFloorChanged') {
            // Order matters: refresh conversation list first so every conv carries
            // the new historyFloor / hideEncryptedNotForThisDevice flags before
            // any cache clear or re-open uses them.
            this._onHistoryFloorChanged();
        } else if (data.type === 'conversationUpdate') {
            // Sync auto-download setting
            if (data.autoAcceptFileSize !== undefined) {
                this._autoAcceptFileSize = data.autoAcceptFileSize || 0;
            }
            // Debounce: avoid flooding with rapid updates
            if (this._convUpdateTimer) clearTimeout(this._convUpdateTimer);
            this._convUpdateTimer = setTimeout(() => {
                this._convUpdateTimer = null;
                this._scheduleConversationsRefresh();
                // Refresh details page if open
                const detailsEl = document.getElementById('contact-details');
                if (detailsEl && detailsEl.style.display !== 'none') {
                    this._refreshDetailsQuietly();
                }
            }, 1000);
        } else if (data.type === 'presenceUpdate') {
            const jid = data.jid;
            const online = data.online;
            const presence = (data.presence || (online ? 'ONLINE' : 'OFFLINE')).toString().toUpperCase();
            const clsMap = { CHAT: 'online', ONLINE: 'online', AWAY: 'away', XA: 'xa', DND: 'dnd' };
            const dotCls = clsMap[presence];
            // Update cached conversation list
            if (this.state.conversations) {
                const conv = this.state.conversations.find(c => c.jid === jid);
                if (conv) { conv.online = online; conv.presence = presence; }
            }
            // Update presence dot in conversation list
            const convList = document.getElementById('conversation-list');
            if (convList) {
                for (const item of convList.children) {
                    if (item.title === jid) {
                        const wrap = item.querySelector('.avatar-wrap');
                        if (wrap) {
                            const existingDot = wrap.querySelector('.presence-dot');
                            if (dotCls) {
                                if (existingDot) {
                                    existingDot.className = 'presence-dot ' + dotCls;
                                } else {
                                    const dot = document.createElement('span');
                                    dot.className = 'presence-dot ' + dotCls;
                                    wrap.appendChild(dot);
                                }
                            } else if (existingDot) {
                                existingDot.remove();
                            }
                        }
                        break;
                    }
                }
            }
            // Update chat header + toolbar dot if current conversation matches
            const currentConv = this.state.currentConversation;
            if (currentConv && currentConv.jid === jid) {
                currentConv.online = online;
                currentConv.presence = presence;
                // Store presence centrally so any UI can read it
                {
                    const metaPatch = { presence, online, lastActivity: data.lastActivity };
                    if (data.subtitle !== undefined && data.subtitle !== null) {
                        metaPatch.subtitle = data.subtitle;
                    }
                    this.store.setMeta(currentConv.uuid, metaPatch);
                }
                // Live-update from the phone's authoritative subtitle.
                if (currentConv.mode === 0 && data.subtitle !== undefined && data.subtitle !== null) {
                    this._setHeaderSubtitle(currentConv, data.subtitle);
                }
                // Live-update the toolbar avatar presence dot
                const toolbarDot = document.getElementById('chat-toolbar-presence-dot');
                if (toolbarDot && currentConv.mode === 0) {
                    if (dotCls) {
                        toolbarDot.className = 'presence-dot ' + dotCls;
                        toolbarDot.style.display = '';
                    } else {
                        toolbarDot.style.display = 'none';
                    }
                }
            }
            // Update subscription/stranger banner if current chat matches
            if (currentConv && currentConv.jid === jid && currentConv.mode === 0) {
                const bannerEl = document.getElementById('chat-banner');
                // Dismiss stranger/subscription banner when contact is now in roster
                if (bannerEl && data.inRoster && !data.subscriptionPending) {
                    const bannerText = bannerEl.textContent || '';
                    if (bannerText.includes('stranger') || bannerText.includes('added you')
                            || bannerText.includes('subscription')) {
                        bannerEl.style.display = 'none';
                    }
                } else if (bannerEl && data.subscriptionPending) {
                    bannerEl.innerHTML = '';
                    const text = document.createElement('span');
                    const btn = document.createElement('button');
                    btn.className = 'chat-banner-btn';
                    if (!data.inRoster) {
                        text.textContent = 'Contact added you to contact list';
                        btn.textContent = 'Add back';
                        btn.onclick = () => {
                            this.protocol.addContact(currentConv.uuid);
                            bannerEl.style.display = 'none';
                        };
                    } else {
                        text.textContent = 'Contact asks for presence subscription';
                        btn.textContent = 'Allow';
                        btn.onclick = () => {
                            this.protocol.updateContact(currentConv.uuid, 'subscription', 'allow');
                            bannerEl.style.display = 'none';
                        };
                    }
                    bannerEl.appendChild(text);
                    bannerEl.appendChild(btn);
                    bannerEl.style.display = 'flex';
                }
            }
            // Also store for non-active conversations (JID → convUuid lookup)
            if (this.state.conversations) {
                const match = this.state.conversations.find(c => c.jid === jid);
                if (match) {
                    const matchPatch = { presence, online, lastActivity: data.lastActivity };
                    if (data.subtitle !== undefined && data.subtitle !== null) {
                        matchPatch.subtitle = data.subtitle;
                    }
                    this.store.setMeta(match.uuid, matchPatch);
                }
            }
        } else if (data.type === 'accountStatus') {
            // Account connection state changed — clear stale banners
            if (data.online) {
                const banner = document.getElementById('chat-banner');
                if (banner && banner.textContent === 'Account is not connected') {
                    banner.style.display = 'none';
                }
            }
            // Track per-account online state so currentConversation banners
            // and disabled/connecting indicators stay accurate.
            if (!this._accountStatuses) this._accountStatuses = {};
            const _prevEnabled = this._accountStatuses[data.account]?.enabled;
            this._accountStatuses[data.account] = {
                online: data.online,
                status: data.status,
                enabled: data.enabled
            };
            // Persist so a reload starts from this known state.
            try { this.cache.storeAccountStatuses(this._accountStatuses); } catch {}
            this._updateAccountOfflineBanner();
            // A disabled account's chats are hidden on the phone — drop them here
            // immediately (in-memory list + disk cache) so the chat list and the
            // account badge update at once, and a page refresh doesn't flash them
            // back from cache before the phone's filtered list arrives. Gated on
            // enabled===false so a merely offline/reconnecting account is kept.
            if (data.enabled === false && data.account) {
                this._purgeDisabledAccountConversations(data.account);
            }
            // Account enabled/disabled — reload conversations to update badges
            // (server filters disabled accounts from the list). Structural: force
            // a FULL refetch on the enabled-state TRANSITION (the delta path can't
            // reliably re-add a re-enabled account's filtered-out rows); pure
            // online/offline flaps stay on the cheap delta pull.
            if (data.enabled !== _prevEnabled) this._forceFullConvRefresh = true;
            this._scheduleConversationsRefresh();
            // Reload stories so disconnect/disable removes that account's
            // stories from _stories / _myStories — without this the tab
            // keeps showing stale entries until the next manual refresh.
            this.loadStories();
        } else if (data.type === 'uploadProgress') {
            // Phone → server upload progress for a file we sent
            if (data.messageUuid && this._uploadMessageUuid === data.messageUuid) {
                this._serverUploadProgress = (data.progress || 0) / 100;
                // Server upload has begun → transcode (if any) is done.
                this._transcodingUuid = null;
                this._refreshUploadStatus();
            }
        } else if (data.type === 'transcodeProgress') {
            // Phone-side video compression, before the server upload starts.
            // Drives a "Compressing video… X%" phase (see _refreshUploadStatus).
            if (data.messageUuid && this._uploadMessageUuid === data.messageUuid) {
                this._transcodingUuid = data.messageUuid;
                this._transcodePct = (data.progress || 0) / 100;
                this._refreshUploadStatus();
            }
        } else if (data.type === 'certApproval') {
            // MTM is blocking on the phone waiting for a trust decision.
            // Show the same Allow once / Allow always / Cancel choices the
            // local MemorizingActivity offers; either side responding wins.
            this._showCertApprovalDialog(data.decisionId, data.message || '');
        } else if (data.type === 'captchaRequest') {
            // XEP-0158 CAPTCHA mid-registration. Phone forwarded the bitmap;
            // show it inline + a text input. Submit ships the OCR back via
            // captchaResponse; cancel aborts registration via captchaCancel.
            this._showCaptchaDialog(data.captchaId, data.image, data.account);
        } else if (data.type === 'certApprovalDismiss') {
            // Decision was resolved elsewhere (on-device dialog or another
            // companion). Close our mirrored prompt if it's the same one.
            this._dismissCertApprovalDialog(data.decisionId);
        } else if (data.type === 'fingerprintChanged') {
            // Silently refresh details panel if open
            if (document.getElementById('contact-details')?.style.display !== 'none'
                    && this.state.currentConversation && this.protocol) {
                const conv = this.state.currentConversation;
                this.protocol.fetchContactInfo(conv.uuid).then(info => {
                    this._detailsInfo = info;
                    if (this._detailsCache) this._detailsCache[conv.uuid] = info;
                    this._renderContactDetails(conv, info);
                }).catch(() => {});
            }
            // Notify any open trust-keys dialog so a parallel-device
            // approval refreshes the listing.
            window.dispatchEvent(new CustomEvent('companion-fingerprint-changed', {
                detail: { fingerprint: data.fingerprint, trustState: data.trustState }
            }));
        } else if (data.type === 'playbackSpeed') {
            if (data.speed && this.chatView) {
                const speeds = [1, 1.25, 1.5, 1.75, 2];
                const idx = speeds.indexOf(data.speed);
                if (idx >= 0) {
                    const convUuid = this.state.currentConversation?.uuid;
                    if (convUuid) this.chatView._voiceSpeed[convUuid] = idx;
                }
            }
        } else if (data.type === 'storyUpdate') {
            // Ping carries the phone's current fingerprint — if our copy
            // already matches (we fetched between the change and this ping,
            // or a replayed ping outlived its change), skip the refetch.
            if (data.fingerprint && data.fingerprint === this._storiesFingerprint) {
                return;
            }
            if (this._storyUpdateTimer) clearTimeout(this._storyUpdateTimer);
            this._storyUpdateTimer = setTimeout(() => {
                this._storyUpdateTimer = null;
                this.loadStories();
                this._scheduleConversationsRefresh();
            }, 1000);
        }
    }

    // ===== DESKTOP NOTIFICATIONS =====

    // Reconcile a conversation's pending voice requests from a mucUpdate: drive
    // the unread-style list badge, fire a notification for genuinely-new
    // requests (when not viewing the chat), and close notifications for ones
    // that got handled (here or elsewhere).
    _applyVoiceRequests(uuid, requests) {
        if (!uuid || !Array.isArray(requests)) return;
        const conv = (this.state.conversations || []).find(c => c.uuid === uuid);
        if (!conv) return;
        const current = this.state.currentConversation;
        const isActive = current && current.uuid === uuid && this._tabFocused;
        const newNicks = requests.map(r => r && r.nick).filter(Boolean);
        const firstTime = !(conv._voiceRequestNicks instanceof Set);
        const prev = firstTime ? new Set() : conv._voiceRequestNicks;
        const added = newNicks.filter(n => !prev.has(n));
        const removed = [...prev].filter(n => !newNicks.includes(n));
        conv._voiceRequestCount = newNicks.length;
        conv._voiceRequestNicks = new Set(newNicks);
        if (newNicks.length === 0 || isActive) {
            conv._voiceRequestsUnseen = false;
        } else if (added.length > 0) {
            conv._voiceRequestsUnseen = true;
        }
        // Notify only for genuinely-new requests — never on the first baseline
        // sync (avoids a burst on reconnect) and never while actively viewing.
        if (!firstTime && !isActive) {
            for (const nick of added) this._notifyVoiceRequest(conv, nick);
        }
        // A request that disappeared was approved/declined somewhere — drop its
        // notification.
        for (const nick of removed) this._clearVoiceRequestNotification(uuid, nick);
        this.convList?.update(this.state.conversations);
    }

    async _notifyVoiceRequest(conv, nick) {
        if (!conv || !nick) return;
        const title = conv.name || conv.jid || 'Voice request';
        const body = `${nick} is requesting to speak`;
        this._unreadCount = (this._unreadCount || 0) + 1;
        try { document.title = `(${this._unreadCount}) Salam`; } catch {}
        if (this._audioUnlocked) {
            try { if (this._soundNotif) { this._soundNotif.currentTime = 0; this._soundNotif.play()?.catch(() => {}); } } catch {}
        }
        const tag = 'vr:' + conv.uuid + ':' + nick;
        // Service-worker notification → supports Approve/Decline action buttons.
        try {
            if ('serviceWorker' in navigator && 'Notification' in window
                    && Notification.permission === 'granted') {
                const reg = await navigator.serviceWorker.ready;
                await reg.showNotification(title, {
                    body, tag, renotify: true,
                    // Notifications need bytes synchronously; a hash-only conv uses
                    // the in-memory cache (warm) or omits the icon (OS app icon).
                    icon: conv.avatar ? avatarDataUrl(conv.avatar) : (this.avatarCache?.getSync(conv.avatarHash) || undefined),
                    data: { type: 'voiceRequest', conversation: conv.uuid, nick },
                    actions: [
                        { action: 'vr-approve', title: 'Approve' },
                        { action: 'vr-decline', title: 'Decline' },
                    ],
                });
                return;
            }
        } catch {}
        if ('Notification' in window && Notification.permission === 'granted') {
            try {
                const n = new Notification(title, { body, tag });
                n.onclick = () => { window.focus(); this.openConversation(conv); n.close(); };
                return;
            } catch {}
        }
        this._showInAppNotification(title, body, conv);
    }

    async _clearVoiceRequestNotification(uuid, nick) {
        try {
            if (!('serviceWorker' in navigator)) return;
            const reg = await navigator.serviceWorker.ready;
            const notes = await reg.getNotifications({ tag: 'vr:' + uuid + ':' + nick });
            notes.forEach(n => n.close());
        } catch {}
    }

    async _clearVoiceRequestNotifications(uuid) {
        try {
            if (!('serviceWorker' in navigator)) return;
            const reg = await navigator.serviceWorker.ready;
            const notes = await reg.getNotifications();
            notes.filter(n => n.data?.type === 'voiceRequest' && n.data?.conversation === uuid)
                 .forEach(n => n.close());
        } catch {}
    }

    // Wire approve/decline (and open) actions coming back from the service
    // worker's notificationclick handler.
    _setupVoiceRequestSwMessaging() {
        if (!('serviceWorker' in navigator) || this._vrSwWired) return;
        this._vrSwWired = true;
        navigator.serviceWorker.addEventListener('message', (e) => {
            const d = e.data || {};
            if (d.type !== 'voiceRequestNotification') return;
            const conv = (this.state.conversations || []).find(c => c.uuid === d.conversation);
            if (d.action === 'vr-approve') {
                try { this.protocol.approveVoiceRequest(d.conversation, d.nick); } catch {}
                this._clearVoiceRequestNotification(d.conversation, d.nick);
            } else if (d.action === 'vr-decline') {
                try { this.protocol.declineVoiceRequest(d.conversation, d.nick); } catch {}
                this._clearVoiceRequestNotification(d.conversation, d.nick);
            } else {
                try { window.focus(); } catch {}
                if (conv) this.openConversation(conv);
            }
        });
    }

    _notify(data) {
        // Android decides whether this message should trigger a notification
        if (data.notify === false) return;
        // Don't notify for old messages (MAM catchup / history load)
        if (data.timestamp && (Date.now() - data.timestamp) > 60000) return;

        const currentConv = this.state.currentConversation;
        const isCurrentChat = currentConv && data.conversation === currentConv.uuid;

        // Don't notify for messages in the current chat while tab is focused
        if (isCurrentChat && this._tabFocused) return;

        const conv = (this.state.conversations || [])
            .find(c => c.uuid === data.conversation);
        const title = conv ? (conv.name || conv.jid) : 'New message';

        // Update title counter
        this._unreadCount++;
        document.title = `(${this._unreadCount}) Salam`;

        // Play notification sound
        if (this._audioUnlocked) {
            try { if (this._soundNotif) { this._soundNotif.currentTime = 0; this._soundNotif.play()?.catch(() => {}); } } catch {}
        }

        // Try native browser notification, fallback to in-app toast
        if ('Notification' in window && Notification.permission === 'granted') {
            const options = {
                body: data.body || 'New message',
                tag: data.conversation,
                renotify: true,
                silent: true,
            };
            if (conv?.avatar) {
                options.icon = avatarDataUrl(conv.avatar);
            } else if (conv?.avatarHash) {
                // Sync in-memory cache only (a Notification icon can't await a fetch);
                // cold miss -> no icon, OS falls back to the app icon.
                const u = this.avatarCache?.getSync(conv.avatarHash);
                if (u) options.icon = u;
            }
            const notification = new Notification(title, options);
            // Track per conversation so a phone-side read (convRead push)
            // can close it — the tag already makes one-per-chat.
            if (!this._liveNotifications) this._liveNotifications = new Map();
            this._liveNotifications.set(data.conversation, notification);
            notification.onclose = () => {
                if (this._liveNotifications?.get(data.conversation) === notification) {
                    this._liveNotifications.delete(data.conversation);
                }
            };
            notification.onclick = () => {
                window.focus();
                if (conv) this.openConversation(conv);
                notification.close();
            };
        } else {
            // In-app notification banner (works regardless of browser permission)
            this._showInAppNotification(title, data.body || 'New message', conv);
        }
    }

    _showInAppNotification(title, body, conv) {
        // Remove existing notification after a delay
        const existing = document.getElementById('in-app-notif');
        if (existing) existing.remove();

        const el = document.createElement('div');
        el.id = 'in-app-notif';
        el.className = 'in-app-notif';
        // Tag with the chat so a phone-side read (convRead) can dismiss it.
        if (conv?.uuid) el.dataset.convUuid = conv.uuid;

        const avatar = document.createElement('div');
        avatar.className = 'in-app-notif-avatar';
        let _toastAv = conv?.avatar ? avatarDataUrl(conv.avatar) : null;
        if (!_toastAv && conv?.avatarHash && this.avatarCache) {
            _toastAv = this.avatarCache.getSync(conv.avatarHash);
            if (!_toastAv) this.avatarCache.get(conv.avatarHash); // warm for next time
        }
        if (_toastAv) {
            avatar.style.background = `url(${_toastAv}) center/cover`;
        } else {
            avatar.textContent = title.charAt(0).toUpperCase();
            avatar.style.backgroundColor = 'var(--primary)';
        }

        const text = document.createElement('div');
        text.className = 'in-app-notif-text';
        // 1:1 PING!!! gets the brand-red treatment to match the bubble
        // and sidebar preview — same gate as conversations.js / chat.js.
        const isPing = body === 'PING!!!' && conv && conv.mode === 0;
        const bodyClass = isPing ? 'in-app-notif-body ping-message' : 'in-app-notif-body';
        text.innerHTML = `<div class="in-app-notif-title">${this._escapeHtml(title)}</div><div class="${bodyClass}">${this._escapeHtml(body)}</div>`;

        el.appendChild(avatar);
        el.appendChild(text);
        document.body.appendChild(el);

        el.addEventListener('click', () => {
            el.remove();
            if (conv) this.openConversation(conv);
        });

        // Auto-dismiss after 4 seconds
        setTimeout(() => { if (el.parentElement) el.classList.add('fade-out'); }, 3500);
        setTimeout(() => { if (el.parentElement) el.remove(); }, 4000);
    }

    _syncTitleUnreadCount() {
        // Title counts MESSAGES (sum of c.unread) across every chat the
        // user actually cares about — i.e. unmuted + would-notify. The
        // sidebar Chats-tab badge stays at conversation count because
        // a single badge digit reads better there than a multi-digit
        // message tally.
        const convs = (this.state.conversations || [])
                .filter(c => c.shouldNotify && c.unread > 0);
        const messagesTotal = convs.reduce((n, c) => n + (c.unread || 0), 0);
        this._unreadCount = messagesTotal;
        document.title = messagesTotal > 0 ? `(${messagesTotal}) Salam` : 'Salam';
        this._updateChatsBadge(convs.length);
    }

    _updateChatsBadge(total) {
        const chatsTab = document.querySelector('.sidebar-tab[data-tab="chats"]');
        if (!chatsTab) return;
        let badge = chatsTab.querySelector('.tab-badge');
        if (total > 0) {
            if (!badge) {
                badge = document.createElement('span');
                badge.className = 'tab-badge';
                chatsTab.appendChild(badge);
            }
            badge.textContent = total;
            badge.style.display = '';
        } else if (badge) {
            badge.style.display = 'none';
        }
    }

    _resetUnreadCount() {
        this._unreadCount = 0;
        document.title = 'Salam';
        this._updateChatsBadge(0);
    }

    /**
     * Toggle the scroll-bottom pill based on the messages container's
     * current scroll position. Called from the scroll listener AND from
     * chat.js (after media loads / on container resize) — layout growth
     * doesn't fire a scroll event on its own, so without those off-event
     * triggers the pill could stay hidden even after a late-decoding
     * image pushed the latest message out of view.
     */
    _refreshScrollBottomBtn() {
        const msgs = document.getElementById('messages');
        const btn = document.getElementById('scroll-bottom-btn');
        if (!msgs || !btn) return;
        const atBottom = msgs.scrollHeight - msgs.scrollTop - msgs.clientHeight < 100;
        btn.style.display = atBottom ? 'none' : 'flex';
        // Unread-below badge on the button (matches the Android FAB count).
        const badge = document.getElementById('scroll-unread-badge');
        if (badge) {
            if (atBottom && this.chatView) {
                // Back at the bottom — nothing below the fold anymore.
                this.chatView._unreadBelow = 0;
            }
            const count = this.chatView ? (this.chatView._unreadBelow || 0) : 0;
            if (!atBottom && count > 0) {
                badge.textContent = count > 99 ? '99+' : String(count);
                badge.style.display = 'flex';
            } else {
                badge.style.display = 'none';
            }
        }
    }

    /**
     * Record a typing event and refresh the chat-list preview + (if open) the
     * header subtitle. Typing is tracked per-conversation as a SET of nicks
     * (the relay sends one event per occupant), each with its own 5s expiry, so
     * a group with several people typing shows "A, B are typing…" and a nick
     * drops out on its own when that person stops. State lives in a uuid-keyed
     * map (not on the conversation object) so it survives a background
     * loadConversations() that rebuilds state.conversations. 1:1 typers use ''
     * as the key (there's only ever one).
     */
    _updateTyping(convUuid, composing, nick) {
        if (!this._typingByConv) this._typingByConv = {};
        const key = nick || '';
        let entry = this._typingByConv[convUuid];
        if (composing) {
            if (!entry) entry = this._typingByConv[convUuid] = { nicks: new Map() };
            clearTimeout(entry.nicks.get(key));
            entry.nicks.set(key, setTimeout(() => {
                this._removeTypingNick(convUuid, key);
            }, 5000));
        } else if (entry) {
            clearTimeout(entry.nicks.get(key));
            entry.nicks.delete(key);
            if (entry.nicks.size === 0) delete this._typingByConv[convUuid];
        }
        this._renderTyping(convUuid);
    }

    _removeTypingNick(convUuid, key) {
        const entry = this._typingByConv?.[convUuid];
        if (!entry) return;
        clearTimeout(entry.nicks.get(key));
        entry.nicks.delete(key);
        if (entry.nicks.size === 0) delete this._typingByConv[convUuid];
        this._renderTyping(convUuid);
    }

    /** Drop all typing for a conversation (e.g. a delivered message). */
    _clearTyping(convUuid) {
        const entry = this._typingByConv?.[convUuid];
        if (!entry) return;
        for (const t of entry.nicks.values()) clearTimeout(t);
        delete this._typingByConv[convUuid];
    }

    _renderTyping(convUuid) {
        this._applyTypingToConversations();
        this.convList?.update(this.state.conversations);
        const cur = this.state.currentConversation;
        if (cur && cur.uuid === convUuid) this._updateTypingSubtitle(cur);
    }

    /** Build "A is typing…" / "A, B are typing…" / "A, B +N are typing…" for a
     *  group; plain "typing…" for 1:1 (or unknown sender). Mirrors Android:
     *  first names once there are 3+ typers. */
    _typingLabel(conv, keys) {
        const real = (keys || []).filter(Boolean);
        if (conv.mode !== 1 || real.length === 0) return 'typing…';
        if (real.length === 1) return `${real[0]} is typing…`;
        const names = real.length >= 3 ? real.map(n => n.split(/\s+/)[0]) : real;
        const MAX = 3;
        if (names.length <= MAX) return `${names.join(', ')} are typing…`;
        return `${names.slice(0, MAX).join(', ')} +${names.length - MAX} are typing…`;
    }

    /** Stamp the live typing map onto the current conversation objects (their
     *  isTyping/typingLabel is what ConversationList renders). */
    _applyTypingToConversations() {
        const map = this._typingByConv || {};
        for (const c of (this.state.conversations || [])) {
            const entry = map[c.uuid];
            if (entry && entry.nicks.size > 0) {
                c.isTyping = true;
                c.typingLabel = this._typingLabel(c, [...entry.nicks.keys()]);
            } else {
                c.isTyping = false;
                c.typingLabel = '';
            }
        }
    }

    /** Outbox for sends that failed BEFORE reaching the wire (neverSent
     *  fail-fast — zero duplicate risk). Their clock bubbles stay painted;
     *  the flush on 'connected' delivers them in order and folds the acks
     *  onto the same bubbles. Anything ambiguous (timeout, mid-flight
     *  cancel) still takes the fail path — never risk a dupe. */
    _queueOutboxSend(convUuid, optimistic) {
        if (!this._outbox) this._outbox = [];
        this._outbox.push({ convUuid, optimistic });
    }

    async _flushOutbox() {
        if (!this._outbox?.length || this._outboxFlushing) return;
        this._outboxFlushing = true;
        try {
            while (this._outbox.length) {
                const entry = this._outbox[0];
                try {
                    const result = await entry.optimistic.sendFn();
                    if (result && result.trustKeysNeeded) {
                        // Don't pop a dialog from a background flush — flip
                        // to tap-to-retry; the manual resend shows it.
                        entry.optimistic.fail();
                    } else {
                        entry.optimistic.commitAck(result);
                    }
                    this._outbox.shift();
                } catch (err) {
                    if (err?.neverSent) return; // still down — keep queued
                    entry.optimistic.fail(); // was written / timed out: no dupe risk-taking
                    this._outbox.shift();
                }
            }
        } finally {
            this._outboxFlushing = false;
        }
    }

    /** Per-frame coalescers for the message-push hot path. A reconnect burst
     *  (a 50-message inline replay) otherwise runs one full sidebar
     *  sort/reconcile + title-badge recompute + markRead frame PER MESSAGE —
     *  visible multi-hundred-ms jank, and 50 redundant markRead frames on
     *  the metered link. One flush per animation frame; setTimeout fallback
     *  because rAF is suspended in hidden tabs (the tab-strip title badge
     *  must still update there). */
    _scheduleSidebarRefresh() {
        if (this._sidebarRefreshQueued) return;
        this._sidebarRefreshQueued = true;
        const run = () => {
            this._sidebarRefreshQueued = false;
            this.convList?.update(this.state.conversations);
            this._syncTitleUnreadCount();
        };
        if (typeof document !== 'undefined' && document.hidden) setTimeout(run, 100);
        else requestAnimationFrame(run);
    }

    _scheduleMarkRead(convUuid) {
        if (!this._markReadQueue) this._markReadQueue = new Set();
        this._markReadQueue.add(convUuid);
        if (this._markReadFlushQueued) return;
        this._markReadFlushQueued = true;
        const run = () => {
            this._markReadFlushQueued = false;
            const convs = [...this._markReadQueue];
            this._markReadQueue.clear();
            for (const uuid of convs) this._markRead(uuid);
        };
        if (typeof document !== 'undefined' && document.hidden) setTimeout(run, 100);
        else requestAnimationFrame(run);
    }

    /** Single write path for the open-chat header subtitle. While a typing
     *  label is showing for this conv, authoritative subtitle updates land in
     *  the saved-status snapshot — so the eventual stop-typing restore is
     *  fresh instead of resurrecting the pre-typing text — rather than
     *  stomping the live "typing…" label mid-typing. All subtitle writers
     *  must route through here (presenceUpdate, mucUpdate, fetchMessages,
     *  fetchMucInfo retry, open-time cached paint). */
    _setHeaderSubtitle(conv, text) {
        const statusEl = document.getElementById('chat-header-status');
        if (!statusEl) return;
        const entry = this._typingByConv?.[conv?.uuid];
        const typingShowing = entry && entry.nicks.size > 0
                && this._typingSavedStatus && this._typingSavedStatus.uuid === conv?.uuid;
        if (typingShowing) {
            this._typingSavedStatus.text = text;
        } else {
            statusEl.textContent = text;
        }
    }

    /** Open-chat header subtitle: show the aggregated typing label while anyone
     *  is typing, restoring the saved status (kept per-conversation) when they
     *  all stop. */
    _updateTypingSubtitle(conv) {
        const statusEl = document.getElementById('chat-header-status');
        if (!statusEl) return;
        const entry = this._typingByConv?.[conv.uuid];
        const typing = entry && entry.nicks.size > 0;
        if (typing) {
            if (!this._typingSavedStatus || this._typingSavedStatus.uuid !== conv.uuid) {
                this._typingSavedStatus = { uuid: conv.uuid, text: statusEl.textContent };
            }
            statusEl.textContent = this._typingLabel(conv, [...entry.nicks.keys()]);
        } else {
            if (this._typingSavedStatus && this._typingSavedStatus.uuid === conv.uuid) {
                statusEl.textContent = this._typingSavedStatus.text || '';
            }
            this._typingSavedStatus = null;
        }
    }

    // ===== STORIES =====

    async loadStories() {
        if (this._loadingStories) return;
        // Skip while disconnected/reconnecting — _tryReconnect will call us
        // again once the WebSocket is back up.
        if (!this.protocol || !this.connection) return;
        this._loadingStories = true;
        try {
            // Collect old story URLs before refresh for cleanup
            const oldUrls = new Set();
            if (this._stories) this._stories.forEach(s => s.items?.forEach(i => { if (i.url) oldUrls.add(i.url); }));
            if (this._myStory?.items) this._myStory.items.forEach(i => { if (i.url) oldUrls.add(i.url); });

            const data = await this.protocol.fetchStories(this._storiesFingerprint);
            // Fingerprint 304: our copy (memory or cache-restored) is current.
            // autoAcceptFileSize still rides the tiny reply to stay fresh.
            if (data.unchanged) {
                if (data.autoAcceptFileSize !== undefined) {
                    this._autoAcceptFileSize = data.autoAcceptFileSize || 0;
                }
                return;
            }
            this._storiesFingerprint = data.fingerprint || null;
            this._stories = data.stories || [];
            this._myStories = data.myStories || [];
            this._myStory = this._myStories[0] || null;

            // Clean up media for stories that no longer exist
            const newUrls = new Set();
            this._stories.forEach(s => s.items?.forEach(i => { if (i.url) newUrls.add(i.url); }));
            if (this._myStory?.items) this._myStory.items.forEach(i => { if (i.url) newUrls.add(i.url); });
            for (const url of oldUrls) {
                if (!newUrls.has(url)) {
                    if (this._storyBlobCache?.[url]) {
                        try { URL.revokeObjectURL(this._storyBlobCache[url]); } catch {}
                        delete this._storyBlobCache[url];
                    }
                    try { this.cache.deleteStoryMedia(url); } catch {}
                }
            }
            this._autoAcceptFileSize = data.autoAcceptFileSize || 0;
            this._updateStoriesTabBadge();
            const storiesView = document.getElementById('stories-view');
            if (storiesView && storiesView.style.display !== 'none') {
                this._renderStoriesList();
            }
            // If empty but conversations have story indicators, retry once after delay
            if (this._stories.length === 0 && !this._myStory && !this._storiesRetryDone) {
                const hasStoryConv = (this.state.conversations || []).some(c => c.hasStory);
                if (hasStoryConv) {
                    this._storiesRetryDone = true;
                    setTimeout(() => this.loadStories(), 3000);
                }
            } else if (this._stories.length > 0 || this._myStory) {
                this._storiesRetryDone = false;
            }
            // Cache stories in IndexedDB
            if (this._stories.length > 0 || this._myStory) {
                try {
                    await this.cache.storeStories(
                            this._stories, this._myStory, this._storiesFingerprint);
                } catch {}
            }
            this._prefetchStoryMedia();
        } catch (e) {
            console.warn('Failed to load stories:', e);
            if (!this._stories || this._stories.length === 0) {
                await this._loadStoriesFromCache();
            }
        } finally {
            this._loadingStories = false;
        }
    }

    async _loadStoriesFromCache() {
        try {
            const cached = await this.cache.getStories();
            if (cached) {
                this._stories = cached.stories || [];
                this._myStory = cached.myStory || null;
                // Restore the fingerprint so the first post-reload
                // fetchStories can 304 against the phone.
                this._storiesFingerprint = cached.fingerprint || null;
                this._updateStoriesTabBadge();
            }
        } catch {}
    }

    _resolveStoryMediaSrc(element, url) {
        if (!this._storyBlobCache) this._storyBlobCache = {};
        const cached = this._storyBlobCache[url];
        if (cached) {
            element.src = cached;
            return;
        }
        const isImage = element instanceof HTMLImageElement;
        const setSrc = (blobUrl) => {
            this._storyBlobCache[url] = blobUrl;
            element.src = blobUrl;
        };
        this.cache.getStoryMedia(url).then(async blob => {
            if (!blob) { element.src = url; return; }
            const out = isImage ? await this._normalizeImageOrientation(blob) : blob;
            setSrc(URL.createObjectURL(out));
        }).catch(() => { element.src = url; });
    }

    /**
     * Read the JPEG's EXIF orientation tag and, if non-trivial, redraw the
     * image to a canvas with the rotation/flip baked into the pixels. Returns
     * the normalized blob (or the original if no rewrite was needed). Some
     * browsers / image renderers don't honour `image-orientation: from-image`,
     * so we apply it ourselves for stories.
     */
    async _normalizeImageOrientation(blob) {
        const orientation = await this._readExifOrientation(blob);
        if (orientation <= 1) return blob;
        const rawDims = await this._readJpegRawDimensions(blob);
        if (!rawDims) return blob;
        const blobUrl = URL.createObjectURL(blob);
        try {
            const img = await new Promise((resolve, reject) => {
                const el = new Image();
                el.onload = () => resolve(el);
                el.onerror = reject;
                el.src = blobUrl;
            });
            const swap = orientation >= 5 && orientation <= 8;
            // Did the browser already EXIF-rotate the <img>? It did iff the
            // displayed dimensions differ from the JPEG's raw SOF dimensions
            // in the way EXIF says they should.
            const browserRotated =
                img.naturalWidth === (swap ? rawDims.h : rawDims.w) &&
                img.naturalHeight === (swap ? rawDims.w : rawDims.h) &&
                swap;
            const canvas = document.createElement('canvas');
            const ctx = canvas.getContext('2d');
            if (browserRotated) {
                // Image is already correctly oriented for display — just copy.
                canvas.width = img.naturalWidth;
                canvas.height = img.naturalHeight;
                ctx.drawImage(img, 0, 0);
            } else {
                // Browser served raw pixels; apply EXIF rotation ourselves.
                const w = rawDims.w;
                const h = rawDims.h;
                canvas.width = swap ? h : w;
                canvas.height = swap ? w : h;
                switch (orientation) {
                    case 2: ctx.transform(-1, 0, 0,  1, w, 0); break;
                    case 3: ctx.transform(-1, 0, 0, -1, w, h); break;
                    case 4: ctx.transform( 1, 0, 0, -1, 0, h); break;
                    case 5: ctx.transform( 0, 1, 1,  0, 0, 0); break;
                    case 6: ctx.transform( 0, 1, -1, 0, h, 0); break;
                    case 7: ctx.transform( 0, -1, -1, 0, h, w); break;
                    case 8: ctx.transform( 0, -1, 1, 0, 0, w); break;
                }
                ctx.drawImage(img, 0, 0);
            }
            return await new Promise(resolve =>
                canvas.toBlob(b => resolve(b || blob), 'image/jpeg', 0.92));
        } catch {
            return blob;
        } finally {
            URL.revokeObjectURL(blobUrl);
        }
    }

    /** Read the JPEG's raw SOF (Start of Frame) pixel dimensions, before EXIF
     *  orientation is applied. Used to detect whether the browser auto-rotated
     *  an <img> via the default image-orientation: from-image. */
    async _readJpegRawDimensions(blob) {
        try {
            const buf = await blob.slice(0, 65536).arrayBuffer();
            const view = new DataView(buf);
            if (view.byteLength < 4 || view.getUint16(0) !== 0xFFD8) return null;
            let offset = 2;
            while (offset + 8 < view.byteLength) {
                const marker = view.getUint16(offset);
                if ((marker & 0xFF00) !== 0xFF00) return null;
                // SOF0..SOF15 except DHT (FFC4), JPG (FFC8), DAC (FFCC) carry
                // image dimensions: 2-byte length, 1-byte precision, 2-byte
                // height, 2-byte width.
                if (marker >= 0xFFC0 && marker <= 0xFFCF
                        && marker !== 0xFFC4 && marker !== 0xFFC8 && marker !== 0xFFCC) {
                    return {
                        h: view.getUint16(offset + 5),
                        w: view.getUint16(offset + 7),
                    };
                }
                offset += 2 + view.getUint16(offset + 2);
            }
        } catch {}
        return null;
    }

    async _readExifOrientation(blob) {
        try {
            const buf = await blob.slice(0, 65536).arrayBuffer();
            const view = new DataView(buf);
            if (view.byteLength < 4 || view.getUint16(0) !== 0xFFD8) return 0;
            let offset = 2;
            while (offset + 4 < view.byteLength) {
                const marker = view.getUint16(offset);
                if ((marker & 0xFF00) !== 0xFF00) return 0;
                const size = view.getUint16(offset + 2);
                if (marker === 0xFFE1
                        && offset + 10 < view.byteLength
                        && view.getUint32(offset + 4) === 0x45786966) {
                    const tiff = offset + 10;
                    const little = view.getUint16(tiff) === 0x4949;
                    const ifdOff = view.getUint32(tiff + 4, little);
                    const numTags = view.getUint16(tiff + ifdOff, little);
                    for (let i = 0; i < numTags; i++) {
                        const t = tiff + ifdOff + 2 + i * 12;
                        if (view.getUint16(t, little) === 0x0112) {
                            return view.getUint16(t + 8, little);
                        }
                    }
                    return 1;
                }
                offset += 2 + size;
            }
        } catch {}
        return 0;
    }

    _prefetchStoryMedia() {
        if (!this._autoAcceptFileSize || this._autoAcceptFileSize <= 0) return;
        if (!this._storyBlobCache) this._storyBlobCache = {};
        if (!this._prefetchedUrls) this._prefetchedUrls = new Set();
        const allItems = [];
        for (const cs of (this._stories || [])) {
            for (const item of (cs.items || [])) {
                if (item.type !== 'text' && item.url) allItems.push(item);
            }
        }
        if (this._myStory) {
            for (const item of (this._myStory.items || [])) {
                if (item.type !== 'text' && item.url) allItems.push(item);
            }
        }
        const isImageItem = (item) => (item.type || '').toLowerCase() === 'image';
        for (const item of allItems) {
            if (this._prefetchedUrls.has(item.url)) continue;
            this._prefetchedUrls.add(item.url);
            const cacheNormalized = async (blob) => {
                const out = isImageItem(item) ? await this._normalizeImageOrientation(blob) : blob;
                this._storyBlobCache[item.url] = URL.createObjectURL(out);
            };
            this.cache.getStoryMedia(item.url).then(async cached => {
                if (cached) { await cacheNormalized(cached); return; }
                fetch(item.url).then(resp => {
                    if (!resp.ok) return null;
                    const cl = resp.headers.get('Content-Length');
                    if (cl && parseInt(cl) > this._autoAcceptFileSize) return null;
                    return resp.blob();
                }).then(async blob => {
                    if (blob) {
                        this.cache.storeStoryMedia(item.url, blob);
                        await cacheNormalized(blob);
                    }
                }).catch(() => {});
            }).catch(() => {});
        }
    }

    _updateStoriesTabBadge() {
        const storiesTab = document.querySelector('.sidebar-tab[data-tab="stories"]');
        if (!storiesTab) return;
        let badge = storiesTab.querySelector('.tab-badge');
        // User-controlled toggle relayed from the Android
        // "Hide stories tab counter" preference. When true, suppress
        // the badge regardless of how many stories are unviewed.
        if (this.settings?.hideStoriesBadge) {
            if (badge) badge.style.display = 'none';
            return;
        }
        // Recompute from individual items to avoid stale hasUnviewed flags
        const unviewedCount = (this._stories || []).filter(cs =>
            !cs.hidden && cs.items && cs.items.some(i => !i.viewed)).length;
        if (unviewedCount > 0) {
            if (!badge) {
                badge = document.createElement('span');
                badge.className = 'tab-badge';
                storiesTab.appendChild(badge);
            }
            badge.textContent = unviewedCount;
            badge.style.display = '';
        } else if (badge) {
            badge.style.display = 'none';
        }
    }

    _renderStoriesList() {
        const list = document.getElementById('stories-list');
        list.innerHTML = '';

        // "My Story" section — one entry per account. Label each by its owning
        // account only when 2+ accounts are ENABLED (matches the rest of the
        // app / Android's enabled-keyed account badge).
        const multiAccount = this._enabledAccountCount() > 1;
        for (const myStory of (this._myStories || [])) {
            if (!myStory.items?.length) continue;
            const myEl = document.createElement('div');
            myEl.className = 'story-list-item my-story-item';
            const name = myStory.contactName || 'My Story';

            const avatar = document.createElement('div');
            avatar.className = 'avatar';
            this._paintAvatar(avatar, myStory, name, name);

            const info = document.createElement('div');
            info.className = 'story-list-info';
            const nameEl = document.createElement('div');
            nameEl.className = 'story-list-name';
            nameEl.textContent = multiAccount
                ? (this._accountLabel(myStory.contactJid) || myStory.contactJid || 'My Story')
                : 'My Story';
            const subEl = document.createElement('div');
            subEl.className = 'story-list-time';
            subEl.textContent = myStory.storyCount + ' story update' + (myStory.storyCount !== 1 ? 's' : '');
            info.appendChild(nameEl);
            info.appendChild(subEl);

            myEl.appendChild(avatar);
            myEl.appendChild(info);
            const storyRef = myStory;
            myEl.addEventListener('click', () => {
                const ownSource = [{
                    contactJid: storyRef.contactJid,
                    contactName: storyRef.contactName,
                    avatar: storyRef.avatar,
                    hasUnviewed: false,
                    items: storyRef.items
                }];
                this._openStoryViewer(0, ownSource);
            });
            list.appendChild(myEl);
        }
        if (this._myStories?.some(s => s.items?.length > 0)) {
            const divider = document.createElement('div');
            divider.className = 'story-divider';
            list.appendChild(divider);
        }

        if (!this._stories || this._stories.length === 0) {
            if (!this._myStories?.some(s => s.items?.length > 0)) {
                list.innerHTML = '<div style="padding:32px 16px;text-align:center;color:var(--on-surface-variant);">No stories yet</div>';
            }
            return;
        }
        // Update Stories tab badge
        this._updateStoriesTabBadge();
        // Filter out all own account stories (already shown in "My Story" section)
        const ownJids = new Set((this.state.conversations || []).map(c => c.account).filter(Boolean));
        if (this._myStory?.contactJid) ownJids.add(this._myStory.contactJid);
        const others = this._stories.filter(cs => !ownJids.has(cs.contactJid));
        // Filter by search
        const q = this._storiesFilter || '';
        const filtered = q
            ? others.filter(cs => (cs.contactName || cs.contactJid).toLowerCase().includes(q))
            : others;
        if (filtered.length === 0) {
            list.innerHTML = '<div style="padding:32px 16px;text-align:center;color:var(--on-surface-variant);">No matches</div>';
            return;
        }
        // Partition into One-time view / Recent (has unviewed) / Viewed / Hidden.
        // A contact with BOTH view-once and normal stories is split into two
        // entries — its view-once items go to the One-time view section, its normal
        // items to Recent/Viewed — so the two kinds never mix in one row.
        const viewOnce = [], recent = [], viewed = [], hidden = [];
        for (const cs of filtered) {
            if (cs.hidden) { hidden.push(cs); continue; }
            const all = cs.items || [];
            const voItems = all.filter(i => i.viewOnce);
            const normalItems = all.filter(i => !i.viewOnce);
            if (voItems.length) {
                viewOnce.push({ ...cs, items: voItems, hasUnviewedViewOnce: true, hasUnviewed: true });
            }
            if (normalItems.length) {
                const normalCs = { ...cs, items: normalItems, hasUnviewedViewOnce: false,
                    hasUnviewed: normalItems.some(i => !i.viewed) };
                if (normalCs.hasUnviewed) recent.push(normalCs);
                else viewed.push(normalCs);
            }
        }
        const latestTs = (cs) => cs.items?.[cs.items.length - 1]?.timestamp || 0;
        const byTime = (a, b) => latestTs(b) - latestTs(a);
        viewOnce.sort(byTime);
        recent.sort(byTime);
        viewed.sort(byTime);
        // Hidden: unviewed (green ring) first, then by latest timestamp.
        hidden.sort((a, b) => {
            const aUn = a.items?.some(i => !i.viewed);
            const bUn = b.items?.some(i => !i.viewed);
            if (aUn !== bUn) return aUn ? -1 : 1;
            return byTime(a, b);
        });
        if (this._storiesHiddenCollapsed === undefined) this._storiesHiddenCollapsed = true;
        // Normal stories cycle through each other (recent → viewed → hidden);
        // view-once stories never cycle to another contact (see makeRow).
        const normalCycle = recent.concat(viewed, this._storiesHiddenCollapsed ? [] : hidden);
        this._filteredStories = viewOnce.concat(normalCycle);

        // source = the cycle list passed to the viewer; startIdx = position of
        // this row within it. View-once rows pass a single-element source so the
        // viewer closes after that contact's view-once stories instead of
        // advancing to the next contact.
        const makeRow = (cs, source, startIdx) => {
            const el = document.createElement('div');
            el.className = 'story-list-item';
            if (cs.contactJid) el.title = cs.contactJid;
            const name = cs.contactName || cs.contactJid;

            // Use same avatar element as chat list, wrapped in story ring
            const avatar = document.createElement('div');
            avatar.className = 'avatar story-ring-avatar';
            this._paintAvatar(avatar, cs, name, name);
            // View-once stories get the red ring (highest priority), like Android.
            if (cs.hasUnviewedViewOnce) {
                avatar.classList.add('story-view-once');
            } else {
                avatar.classList.add(cs.hasUnviewed ? 'story-unviewed' : 'story-viewed');
            }
            const avatarWrap = wrapAvatarWithPresenceDot(avatar, cs.online, false, cs.presence);

            const info = document.createElement('div');
            info.className = 'story-list-info';
            const nameEl = document.createElement('div');
            nameEl.className = 'story-list-name';
            nameEl.textContent = name;
            const timeEl = document.createElement('div');
            timeEl.className = 'story-list-time';
            const latest = cs.items[cs.items.length - 1];
            if (latest) {
                timeEl.dataset.timestamp = latest.timestamp;
                timeEl.textContent = this._timeAgo(latest.timestamp);
            }
            info.appendChild(nameEl);
            info.appendChild(timeEl);

            el.appendChild(avatarWrap);
            el.appendChild(info);
            el.addEventListener('click', () => this._openStoryViewer(startIdx, source, false));
            el.addEventListener('contextmenu', (e) => {
                e.preventDefault();
                this._showStoryContextMenu(e, cs);
            });
            list.appendChild(el);
        };

        const makeHeader = (label, collapsible) => {
            const header = document.createElement('div');
            header.className = 'story-section-header';
            const labelEl = document.createElement('span');
            labelEl.className = 'story-section-label';
            labelEl.textContent = label;
            header.appendChild(labelEl);
            if (collapsible) {
                header.classList.add('collapsible');
                const caret = document.createElement('span');
                caret.className = 'story-section-caret';
                caret.textContent = this._storiesHiddenCollapsed ? '▸' : '▾';
                header.appendChild(caret);
                header.addEventListener('click', () => {
                    this._storiesHiddenCollapsed = !this._storiesHiddenCollapsed;
                    this._renderStoriesList();
                });
            }
            list.appendChild(header);
        };

        if (viewOnce.length) {
            makeHeader('One-time view', false);
            // Each view-once row opens a single-contact source → no cross-contact
            // cycling; it just plays that user's view-once stories and closes.
            viewOnce.forEach(cs => makeRow(cs, [cs], 0));
        }
        if (recent.length) {
            makeHeader('Recent', false);
            recent.forEach(cs => makeRow(cs, normalCycle, normalCycle.indexOf(cs)));
        }
        if (viewed.length) {
            makeHeader('Viewed', false);
            viewed.forEach(cs => makeRow(cs, normalCycle, normalCycle.indexOf(cs)));
        }
        if (hidden.length) {
            makeHeader('Hidden (' + hidden.length + ')', true);
            if (!this._storiesHiddenCollapsed) {
                hidden.forEach(cs => makeRow(cs, normalCycle, normalCycle.indexOf(cs)));
            }
        }
    }

    _showStoryContextMenu(e, cs) {
        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }
        if (!cs || !cs.contactJid) return;

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';

        const item = document.createElement('div');
        item.className = 'conv-ctx-item';
        const name = cs.contactName || cs.contactJid;
        if (cs.hidden) {
            item.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5c-1.73-4.39-6-7.5-11-7.5zM12 17c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5zm0-8a3 3 0 100 6 3 3 0 000-6z"/></svg>';
            item.appendChild(document.createTextNode('Unhide stories'));
            item.addEventListener('click', () => {
                menu.remove();
                this._confirm(`Unhide stories from ${name}?`, () => {
                    this.protocol.unhideStory(cs.contactJid);
                    this._setStoryHiddenOptimistic(cs.contactJid, false);
                });
            });
        } else {
            item.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 7c2.76 0 5 2.24 5 5 0 .65-.13 1.26-.36 1.83l2.92 2.92c1.51-1.26 2.7-2.89 3.43-4.75-1.73-4.39-6-7.5-11-7.5-1.4 0-2.74.25-3.98.7l2.16 2.16C10.74 7.13 11.35 7 12 7zM2 4.27l2.28 2.28.46.46C3.08 8.3 1.78 10.02 1 12c1.73 4.39 6 7.5 11 7.5 1.55 0 3.03-.3 4.38-.84l.42.42L19.73 22 21 20.73 3.27 3 2 4.27zM12 17c-2.76 0-5-2.24-5-5 0-.77.18-1.5.49-2.14l1.57 1.57c-.03.18-.06.37-.06.57 0 1.66 1.34 3 3 3 .2 0 .38-.03.57-.07l1.57 1.57c-.65.32-1.37.5-2.14.5z"/></svg>';
            item.appendChild(document.createTextNode('Hide stories'));
            item.addEventListener('click', () => {
                menu.remove();
                this._confirm(`Hide stories from ${name}? They will move to the Hidden section.`, () => {
                    this.protocol.hideStory(cs.contactJid);
                    this._setStoryHiddenOptimistic(cs.contactJid, true);
                });
            });
        }
        menu.appendChild(item);

        document.body.appendChild(menu);
        this._positionContextMenu(menu, e);

        this._closeMenuOnOutsideClick(menu, () => menu.remove());
    }

    /**
     * Flip a contact's hidden flag locally and re-render the stories list
     * right away. Without this the row only moves once the phone's
     * storyUpdate broadcast arrives, gets through the 1s debounce, and a
     * full syncStories re-fetch completes — a visible 2-3s lag. The later
     * loadStories() reconciles to the authoritative state.
     */
    _setStoryHiddenOptimistic(contactJid, hidden) {
        let changed = false;
        for (const cs of (this._stories || [])) {
            if (cs.contactJid === contactJid && cs.hidden !== hidden) {
                cs.hidden = hidden;
                changed = true;
            }
        }
        if (changed) this._renderStoriesList();
    }

    // For a chat-list / chat-header avatar tap: a contact with a mix of
    // view-once and normal stories plays its VIEW-ONCE stories first (red ring),
    // and the single-contact source means the viewer closes when they're done.
    // Once those are consumed the ring turns green and the next tap plays the
    // normal stories. Returns a contact entry scoped to the right item subset,
    // or null if there's nothing to play.
    _avatarTapStorySource(cs) {
        if (!cs) return null;
        const all = cs.items || [];
        const voItems = all.filter(i => i.viewOnce && !i.viewed);
        const items = voItems.length ? voItems : all.filter(i => !i.viewOnce);
        if (!items.length) return null;
        return { ...cs, items };
    }

    // --- Disappearing (ephemeral) messages ---

    // Mark any open-chat message whose ephemeral timer has elapsed as deleted →
    // the existing deleted-message rendering shows the disappeared tombstone.
    _expireEphemeralMessages() {
        const conv = this.state.currentConversation;
        if (!conv) return;
        const msgs = this.store.getMessages(conv.uuid);
        if (!msgs || !msgs.length) return;
        const now = Date.now();
        for (const m of msgs) {
            if (m && m.expireAt > 0 && m.expireAt < now && !m.isDeleted) {
                this.store.updateMessageByUuid(m.uuid, { isDeleted: true, body: '' });
                // Wipe any cached media blob (memory + IndexedDB) so the
                // disappearing attachment leaves no local trace on the web.
                this._evictMediaCache(m.uuid);
            }
        }
    }

    _ephemeralShortLabel(seconds) {
        return seconds === 86400 ? '24h'
            : seconds === 604800 ? '7d'
            : seconds === 7776000 ? '90d' : '';
    }

    // Show/hide + label the chat-header disappearing-messages chip from the
    // current conversation's timer (1:1 only). Tapping it changes/turns off.
    _refreshEphemeralChip() {
        const btn = document.getElementById('chat-ephemeral-btn');
        const label = document.getElementById('chat-ephemeral-label');
        if (!btn) return;
        const conv = this.state.currentConversation;
        const timer = (conv && conv.mode === 0) ? (conv.ephemeralTimer || 0) : 0;
        if (timer > 0) {
            btn.style.display = '';
            if (label) label.textContent = this._ephemeralShortLabel(timer);
        } else {
            btn.style.display = 'none';
            if (label) label.textContent = '';
        }
    }

    // Feature Guard master switch (mirrors Android AppSettings.feature_guard).
    // Default ON when the phone hasn't pushed settings yet.
    _featureGuardOn() {
        return this.settings?.featureGuard !== false;
    }

    // Arm-time gate for the view-once toggle. Resolves true when it may turn ON.
    // Guard off → warn + allow; guard on → ask the phone and decide (mirrors the
    // Android photo/video editor toggle).
    async _gateViewOnce(convUuid) {
        if (!convUuid) return false;
        if (!this._featureGuardOn()) {
            this._showToast("One-time view isn't guaranteed on other apps, and can be screenshotted.");
            return true;
        }
        let res = null;
        try { res = await this.protocol.queryFeatureSupport(convUuid, 'view-once-media'); }
        catch (err) { res = null; }
        const state = (res && res.state) || 'FAILED';
        if (state === 'SUPPORTED') {
            const missing = (res && res.unsupported) || [];
            if (!missing.length) return true;
            return await this._featureGuardPartialDialog((res && res.supported) || [], missing);
        }
        if (state === 'UNTRUSTED') {
            this._showToast("A device supports this, but its key isn't approved/active yet");
            return false;
        }
        if (state === 'NONE') {
            const conv = (this.state.conversations || []).find(c => c.uuid === convUuid);
            const isGroup = conv && conv.mode !== 0;
            this._showToast(isGroup
                ? 'No members support this feature'
                : "Recipient doesn't support this feature");
            return false;
        }
        this._showToast('Failed to fetch feature support');
        return false;
    }

    // Recipient compatibility dialog → Cancel / Proceed. Supported recipients
    // (green) are listed first alphabetically, then unsupported (gray). Resolves
    // true to arm the feature, false to leave it off.
    _featureGuardPartialDialog(supported, unsupported) {
        return new Promise((resolve) => {
            const overlay = document.createElement('div');
            overlay.className = 'clear-dialog-overlay';
            const dialog = document.createElement('div');
            dialog.className = 'clear-dialog';
            const h = document.createElement('h3');
            h.textContent = 'Recipient compatibility';
            dialog.appendChild(h);
            const ul = document.createElement('ul');
            ul.className = 'feature-guard-missing';
            const sortIt = (a) => [...(a || [])].sort((x, y) => x.localeCompare(y));
            const addRows = (arr, color) => sortIt(arr).forEach(n => {
                const li = document.createElement('li');
                li.textContent = n;
                li.style.color = color;
                ul.appendChild(li);
            });
            addRows(supported, '#00A884');     // green on top
            addRows(unsupported, '#8696A0');    // gray below
            dialog.appendChild(ul);
            const actions = document.createElement('div');
            actions.className = 'clear-dialog-buttons';
            actions.style.flexWrap = 'wrap';
            let done = false;
            const finish = (val) => { if (done) return; done = true; overlay.remove(); resolve(val); };
            const mk = (label, color, fn) => {
                const b = document.createElement('button');
                b.className = 'clear-dialog-btn';
                b.textContent = label;
                b.style.color = color;
                b.addEventListener('click', fn);
                return b;
            };
            // Proceed = green, Cancel = gray (matches Android).
            const GREEN = '#00A884', GRAY = '#8696A0';
            actions.appendChild(mk('Cancel', GRAY, () => finish(false)));
            actions.appendChild(mk('Proceed', GREEN, () => finish(true)));
            dialog.appendChild(actions);
            overlay.appendChild(dialog);
            overlay.addEventListener('click', (e) => { if (e.target === overlay) finish(false); });
            document.body.appendChild(overlay);
        });
    }

    // Entry point for the disappearing-messages picker. Feature Guard: verify
    // support FIRST, then open the duration picker only if supported — mirroring
    // the Android chip flow (so the picker never opens for an unsupported peer).
    _showEphemeralDialog(conv, includeOff, onChosen) {
        if (!conv) return;
        // Guard off or not 1:1 → open the picker directly (nothing to verify).
        if (!this._featureGuardOn() || (conv.mode !== undefined && conv.mode !== 0)) {
            this._openEphemeralPicker(conv, includeOff, onChosen);
            return;
        }
        // Debounce: only the first tap fetches; ignore re-taps during the delay.
        if (this._ephemeralQuerying) return;
        this._ephemeralQuerying = true;
        this.protocol.queryFeatureSupport(conv.uuid, 'ephemeral').finally(() => {
            this._ephemeralQuerying = false;
        }).then(res => {
            const state = (res && res.state) || 'FAILED';
            if (state === 'SUPPORTED') {
                this._openEphemeralPicker(conv, includeOff, onChosen);
            } else if (state === 'UNTRUSTED') {
                this._showToast("A device supports this, but its key isn't approved/active yet");
            } else if (state === 'NONE') {
                // No supporting device any more → turn an active timer off.
                if (conv.ephemeralTimer > 0) {
                    conv.ephemeralTimer = 0;
                    this.protocol.setEphemeralTimer(conv.uuid, 0);
                    this._refreshEphemeralChip();
                    if (onChosen) onChosen(0);
                }
                this._showToast("Recipient doesn't support this feature");
            } else {
                this._showToast('Failed to fetch feature support');
            }
        }).catch(() => this._showToast('Failed to fetch feature support'));
    }

    // Duration picker (24h / 7d / 90d, plus Off when includeOff). Support is
    // already verified by _showEphemeralDialog, so selections apply directly.
    _openEphemeralPicker(conv, includeOff, onChosen) {
        if (!conv) return;
        const durations = [
            { s: 86400, label: '24 hours' },
            { s: 604800, label: '7 days' },
            { s: 7776000, label: '90 days' },
        ];
        const opts = includeOff ? durations.concat([{ s: 0, label: 'Off' }]) : durations;
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const h = document.createElement('h3');
        h.textContent = 'Disappear after…';
        dialog.appendChild(h);
        const close = () => overlay.remove();
        for (const opt of opts) {
            const row = document.createElement('button');
            row.className = 'ephemeral-option' + (opt.s === 0 ? ' off' : '');
            row.textContent = opt.label;
            row.addEventListener('click', () => {
                close();
                conv.ephemeralTimer = opt.s;
                this.protocol.setEphemeralTimer(conv.uuid, opt.s);
                this._refreshEphemeralChip();
                if (onChosen) onChosen(opt.s);
            });
            dialog.appendChild(row);
        }
        const actions = document.createElement('div');
        actions.className = 'clear-dialog-buttons';
        const cancel = document.createElement('button');
        cancel.className = 'clear-dialog-btn';
        cancel.textContent = 'Cancel';
        cancel.addEventListener('click', close);
        actions.appendChild(cancel);
        dialog.appendChild(actions);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) close(); });
        document.body.appendChild(overlay);
    }

    _openStoryViewer(contactIdx, source, isOwn) {
        // Reset the chat-list / stories-tab search before navigating into the
        // viewer so that closing it returns to a fresh, unfiltered list —
        // matches the Android-side clearSearch() hook on story navigation.
        this._clearOverviewSearch();
        this._activeStorySource = source || this._filteredStories || this._stories;
        // Decoupled from `!!source`: a custom source is also used to scope
        // the viewer to a single contact (chat-list / chat-window avatar
        // tap), and those aren't own-stories. Default keeps the legacy
        // behavior for callers that don't pass isOwn.
        this._isOwnStoryViewer = isOwn === undefined ? !!source : isOwn;
        this._storyContactIdx = contactIdx;
        const items = this._activeStorySource[contactIdx].items;
        const firstUnviewed = items.findIndex(i => !i.viewed);
        // If the user opened a contact whose stories were all already viewed,
        // page through every subsequent contact instead of skipping to ones
        // with unread stories.
        this._storyBrowseAllMode = firstUnviewed < 0;
        // Own stories: always start at the oldest (index 0) regardless of
        // viewed state — the user is reviewing what they posted, not
        // catching up on what's new.
        this._storyItemIdx = (this._isOwnStoryViewer || firstUnviewed < 0) ? 0 : firstUnviewed;
        document.getElementById('story-viewer').style.display = 'flex';
        this._showStoryItem();
    }

    _showStoryItem() {
        const cs = this._activeStorySource[this._storyContactIdx];
        const items = cs.items;
        const item = items[this._storyItemIdx];
        if (!item) { this._closeStoryViewer(); return; }

        // Best-effort save prevention for view-once stories: block the
        // right-click context menu (the "Save image as…" path) while open.
        // Browsers can't block screenshots, so this is a deterrent only.
        const storyViewerEl = document.getElementById('story-viewer');
        if (storyViewerEl) {
            storyViewerEl.oncontextmenu = item.viewOnce
                    ? (e) => { e.preventDefault(); return false; }
                    : null;
        }

        // Header
        const name = cs.contactName || cs.contactJid;
        const avatarEl = document.getElementById('story-viewer-avatar');
        this._paintAvatar(avatarEl, cs, name, name);
        document.getElementById('story-viewer-name').textContent = name;
        const ago = this._timeAgo(item.timestamp);
        // The red avatar ring already signals a view-once story, so no extra
        // "One-time view" text is needed beside the timestamp.
        document.getElementById('story-viewer-time').textContent = ago;
        const lockEl = document.getElementById('story-viewer-lock');
        if (lockEl) lockEl.style.display = item.encrypted ? 'none' : 'inline-flex';
        // Avatar ring: view-once stories get the red ring (highest priority),
        // otherwise "Selected contacts only" stories get the cyan ring.
        avatarEl.classList.remove('view-once', 'selected-only');
        if (item.viewOnce) {
            avatarEl.classList.add('view-once');
        } else if (item.audienceMode === 'selected') {
            avatarEl.classList.add('selected-only');
        }

        // Delete button (own stories only)
        const deleteBtn = document.getElementById('story-viewer-delete');
        if (deleteBtn) {
            if (this._isOwnStoryViewer) {
                deleteBtn.style.display = '';
                deleteBtn.onclick = () => {
                    if (this._storyTimer) clearTimeout(this._storyTimer);
                    this._confirmDeleteStory(item);
                };
            } else {
                deleteBtn.style.display = 'none';
            }
        }

        // Reply button (other people's stories only)
        const replyBtn = document.getElementById('story-viewer-reply');
        if (replyBtn) {
            if (!this._isOwnStoryViewer) {
                replyBtn.style.display = '';
                replyBtn.onclick = () => {
                    if (this._storyTimer) clearTimeout(this._storyTimer);
                    // Pause video if playing
                    const vid = document.querySelector('#story-viewer-content video');
                    if (vid && !vid.paused) vid.pause();
                    this._showStoryReplyDialog(cs, item);
                };
            } else {
                replyBtn.style.display = 'none';
            }
        }

        // Progress segments
        const progressEl = document.getElementById('story-progress');
        progressEl.innerHTML = '';
        items.forEach((it, i) => {
            const seg = document.createElement('div');
            seg.className = 'story-progress-seg';
            const fill = document.createElement('div');
            fill.className = 'fill';
            if (i < this._storyItemIdx) {
                seg.classList.add('viewed');
                fill.style.width = '100%';
            } else if (i === this._storyItemIdx) {
                seg.classList.add('active');
            }
            seg.appendChild(fill);
            progressEl.appendChild(seg);
        });

        // Content
        const content = document.getElementById('story-viewer-content');
        content.innerHTML = '';
        if (item.type === 'text') {
            const textEl = document.createElement('div');
            textEl.className = 'story-text';
            textEl.textContent = item.body || '';
            textEl.style.background = item.bgColor || 'var(--primary)';
            content.appendChild(textEl);
        } else if (item.type === 'image' && item.url) {
            const spinner = document.createElement('div');
            spinner.className = 'story-loading-spinner';
            spinner.innerHTML = '<div class="spinner"></div>';
            content.appendChild(spinner);
            const img = document.createElement('img');
            img.onload = () => {
                spinner.remove();
                animateProgress(7000);
                this._storyTimer = setTimeout(() => this._nextStoryItem(), 7000);
            };
            img.onerror = () => { img.style.display = 'none'; };
            this._resolveStoryMediaSrc(img, item.url);
            content.appendChild(img);
        } else if (item.type === 'video' && item.url) {
            const video = document.createElement('video');
            this._resolveStoryMediaSrc(video, item.url);
            video.autoplay = true;
            video.controls = false;
            video.playsInline = true;
            video.muted = !!this._storyMuted;
            video.onended = () => this._nextStoryItem();
            content.appendChild(video);
        }

        // Mark as viewed (for own stories, also notify server so other accounts update)
        if (!item.viewed || (this._isOwnStoryViewer && !item._sentViewed)) {
            if (!item.viewed) item.viewed = true;
            item._sentViewed = true;
            this.protocol.markStoryViewed(item.itemId);
            // Optimistic: update sidebar ring if all stories for this contact are now viewed
            const cs = this._activeStorySource[this._storyContactIdx];
            if (cs && !cs.items.some(i => !i.viewed)) {
                cs.hasUnviewed = false;
                this._updateStoriesTabBadge();
                // Update conversation sidebar ring
                const conv = (this.state.conversations || []).find(c => c.jid === cs.contactJid);
                if (conv) {
                    conv.storyUnviewed = false;
                    this.convList?.update(this.state.conversations);
                }
            }
        }

        // Auto-advance timer (skip for video — onended handles it)
        clearTimeout(this._storyTimer);
        const animateProgress = (duration) => {
            const activeSeg = progressEl.querySelector('.story-progress-seg.active .fill');
            if (!activeSeg) return;
            // Reset: no transition, width 0
            activeSeg.style.transition = 'none';
            activeSeg.style.width = '0%';
            // Force reflow so the browser registers width:0 before animating to 100%
            activeSeg.offsetWidth;
            // Now animate
            activeSeg.style.transition = `width ${duration}ms linear`;
            activeSeg.style.width = '100%';
        };
        if (item.type === 'text') {
            animateProgress(5000);
            this._storyTimer = setTimeout(() => this._nextStoryItem(), 5000);
        } else if (item.type === 'image') {
            // Progress handled by img.onload above — don't start here
        } else {
            const video = content.querySelector('video');
            if (video) {
                video.onloadedmetadata = () => {
                    animateProgress(video.duration * 1000);
                };
            }
        }
    }

    _pauseStoryForHold() {
        if (this._storyHoldPaused) return;
        if (document.getElementById('story-viewer')?.style.display !== 'flex') return;
        this._storyHoldPaused = true;
        // Pause the auto-advance timer
        clearTimeout(this._storyTimer);
        // Freeze progress bar at current position
        const activeFill = document.querySelector('.story-progress-seg.active .fill');
        if (activeFill) {
            const parentWidth = activeFill.parentElement?.offsetWidth || 1;
            const currentWidth = parseFloat(getComputedStyle(activeFill).width) || 0;
            this._storyHoldFrozenPct = currentWidth / parentWidth;
            activeFill.style.transition = 'none';
            activeFill.style.width = (this._storyHoldFrozenPct * 100) + '%';
        }
        // Pause video if any
        const video = document.querySelector('#story-viewer-content video');
        if (video && !video.paused) video.pause();
        // Schedule overlay fade after 1 second
        this._storyHoldFadeTimer = setTimeout(() => {
            const header = document.querySelector('.story-viewer-header');
            const progress = document.getElementById('story-progress');
            if (header) header.style.transition = 'opacity 150ms';
            if (header) header.style.opacity = '0';
            if (progress) progress.style.transition = 'opacity 150ms';
            if (progress) progress.style.opacity = '0';
        }, 1000);
    }

    _resumeStoryFromHold() {
        if (!this._storyHoldPaused) return;
        this._storyHoldPaused = false;
        clearTimeout(this._storyHoldFadeTimer);
        // Restore overlay
        const header = document.querySelector('.story-viewer-header');
        const progress = document.getElementById('story-progress');
        if (header) header.style.opacity = '1';
        if (progress) progress.style.opacity = '1';
        // Resume video
        const video = document.querySelector('#story-viewer-content video');
        if (video && video.paused) video.play().catch(() => {});
        // Resume progress animation from frozen position
        const item = this._activeStorySource?.[this._storyContactIdx]?.items?.[this._storyItemIdx];
        if (!item) return;
        const totalDuration = item.type === 'text' ? 5000 : (item.type === 'image' ? 7000 : 0);
        if (totalDuration > 0) {
            const remaining = Math.max(500, totalDuration * (1 - (this._storyHoldFrozenPct || 0)));
            const activeFill = document.querySelector('.story-progress-seg.active .fill');
            if (activeFill) {
                activeFill.offsetWidth; // force reflow
                activeFill.style.transition = `width ${remaining}ms linear`;
                activeFill.style.width = '100%';
            }
            this._storyTimer = setTimeout(() => this._nextStoryItem(), remaining);
        }
    }

    _nextStoryItem() {
        const items = this._activeStorySource[this._storyContactIdx].items;
        if (this._storyItemIdx < items.length - 1) {
            this._storyItemIdx++;
            this._showStoryItem();
        } else {
            const browseAll = this._storyBrowseAllMode;
            let nextIdx = -1;
            for (let i = this._storyContactIdx + 1; i < this._activeStorySource.length; i++) {
                const cs = this._activeStorySource[i];
                if (browseAll || cs.items?.some(item => !item.viewed)) {
                    nextIdx = i;
                    break;
                }
            }
            if (nextIdx >= 0) {
                this._storyContactIdx = nextIdx;
                const firstUnviewed = this._activeStorySource[nextIdx].items.findIndex(i => !i.viewed);
                this._storyItemIdx = (browseAll || firstUnviewed < 0) ? 0 : firstUnviewed;
                this._showStoryItem();
            } else {
                this._closeStoryViewer();
            }
        }
    }

    _prevStoryItem() {
        if (this._storyItemIdx > 0) {
            this._storyItemIdx--;
            this._showStoryItem();
        } else if (this._storyContactIdx > 0) {
            this._storyContactIdx--;
            const prevItems = this._activeStorySource[this._storyContactIdx].items;
            this._storyItemIdx = prevItems.length - 1;
            this._showStoryItem();
        }
    }

    _confirmDeleteStory(item) {
        // Pause story timer and freeze progress bar at current position
        clearTimeout(this._storyTimer);
        const activeFill = document.querySelector('.story-progress-seg.active .fill');
        let frozenPct = 0;
        const totalDuration = item.type === 'text' ? 5000 : 7000;
        if (activeFill) {
            const parentWidth = activeFill.parentElement?.offsetWidth || 1;
            const currentWidth = parseFloat(getComputedStyle(activeFill).width) || 0;
            frozenPct = currentWidth / parentWidth;
            activeFill.style.transition = 'none';
            activeFill.style.width = (frozenPct * 100) + '%';
        }

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        overlay.style.zIndex = '800';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const msg = document.createElement('p');
        msg.textContent = 'Delete this story update?';
        dialog.appendChild(msg);
        const btnRow = document.createElement('div');
        btnRow.className = 'clear-dialog-actions';
        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn';
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => {
            overlay.remove();
            // Resume progress from where it was frozen
            const remaining = Math.max(500, totalDuration * (1 - frozenPct));
            if (activeFill) {
                activeFill.offsetWidth; // force reflow
                activeFill.style.transition = `width ${remaining}ms linear`;
                activeFill.style.width = '100%';
            }
            this._storyTimer = setTimeout(() => this._nextStoryItem(), remaining);
        });
        const deleteBtn = document.createElement('button');
        deleteBtn.className = 'clear-dialog-btn';
        deleteBtn.style.color = 'var(--error-text)';
        deleteBtn.textContent = 'Delete';
        deleteBtn.addEventListener('click', () => {
            overlay.remove();
            if (this.protocol) {
                this.protocol.deleteStory(item.itemId);
            }
            // Clean up media: revoke blob URL, delete from IndexedDB, remove from memory cache
            if (item.url) {
                if (this._storyBlobCache && this._storyBlobCache[item.url]) {
                    try { URL.revokeObjectURL(this._storyBlobCache[item.url]); } catch {}
                    delete this._storyBlobCache[item.url];
                }
                try { this.cache.deleteStoryMedia(item.url); } catch {}
            }
            // Remove from story arrays
            const cs = this._activeStorySource[this._storyContactIdx];
            if (cs && cs.items) {
                cs.items = cs.items.filter(i => i.itemId !== item.itemId);
            }
            if (this._myStory && this._myStory.items) {
                this._myStory.items = this._myStory.items.filter(i => i.itemId !== item.itemId);
                this._myStory.storyCount = this._myStory.items.length;
            }
            // Also remove from _stories (contact stories)
            if (this._stories) {
                for (const s of this._stories) {
                    if (s.items) {
                        s.items = s.items.filter(i => i.itemId !== item.itemId);
                    }
                }
                // Remove contacts with no stories left
                this._stories = this._stories.filter(s => s.items && s.items.length > 0);
            }
            // Persist to IndexedDB
            try {
                this.cache.storeStories(
                        this._stories, this._myStory, this._storiesFingerprint);
            } catch {}
            if (!cs.items || cs.items.length === 0) {
                this._closeStoryViewer();
            } else {
                if (this._storyItemIdx >= cs.items.length) {
                    this._storyItemIdx = cs.items.length - 1;
                }
                this._showStoryItem();
            }
        });
        btnRow.appendChild(cancelBtn);
        btnRow.appendChild(deleteBtn);
        dialog.appendChild(btnRow);
        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
    }

    _showStoryReplyDialog(cs, item) {
        // Freeze progress bar
        clearTimeout(this._storyTimer);
        const activeFill = document.querySelector('.story-progress-seg.active .fill');
        let frozenPct = 0;
        const totalDuration = item.type === 'text' ? 5000 : 7000;
        if (activeFill) {
            const parentWidth = activeFill.parentElement?.offsetWidth || 1;
            const currentWidth = parseFloat(getComputedStyle(activeFill).width) || 0;
            frozenPct = currentWidth / parentWidth;
            activeFill.style.transition = 'none';
            activeFill.style.width = (frozenPct * 100) + '%';
        }

        // Build quote with absolute date + time (same format as Android)
        const emoji = item.type === 'image' ? '\uD83D\uDCF7'
            : item.type === 'video' ? '\uD83C\uDFAC' : '\uD83D\uDCDD';
        const d = new Date(item.timestamp);
        const dateStr = d.toLocaleDateString(undefined,
                { month: 'short', day: 'numeric' })
            + ', ' + d.toLocaleTimeString(undefined,
                { hour: 'numeric', minute: '2-digit' });
        const quote = emoji + ' Story @ ' + dateStr;

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        overlay.style.zIndex = '800';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = '380px';

        const title = document.createElement('p');
        title.style.fontWeight = '600';
        title.style.marginBottom = '12px';
        title.textContent = '> ' + quote;
        dialog.appendChild(title);

        const input = document.createElement('textarea');
        input.placeholder = 'Reply to story\u2026';
        input.rows = 3;
        input.style.cssText = 'width:100%;box-sizing:border-box;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;font-size:14px;resize:none;font-family:inherit;background:var(--surface-container);color:var(--on-surface);outline:none;';
        input.addEventListener('focus', () => input.style.borderColor = 'var(--primary)');
        input.addEventListener('blur', () => input.style.borderColor = 'var(--surface-variant)');
        dialog.appendChild(input);

        const btnRow = document.createElement('div');
        btnRow.className = 'clear-dialog-actions';
        btnRow.style.marginTop = '16px';

        const resumeStory = () => {
            const vid = document.querySelector('#story-viewer-content video');
            if (vid) {
                // Video: resume playback, use remaining video duration
                const remainingMs = Math.max(500, (vid.duration - vid.currentTime) * 1000);
                if (activeFill) {
                    activeFill.offsetWidth;
                    activeFill.style.transition = `width ${remainingMs}ms linear`;
                    activeFill.style.width = '100%';
                }
                if (vid.paused) vid.play();
                // onended already handles advancing, no timer needed
            } else {
                // Text/image: resume with remaining time
                const remaining = Math.max(500, totalDuration * (1 - frozenPct));
                if (activeFill) {
                    activeFill.offsetWidth;
                    activeFill.style.transition = `width ${remaining}ms linear`;
                    activeFill.style.width = '100%';
                }
                this._storyTimer = setTimeout(() => this._nextStoryItem(), remaining);
            }
        };

        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn';
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => {
            overlay.remove();
            resumeStory();
        });

        const sendBtn = document.createElement('button');
        sendBtn.className = 'clear-dialog-btn';
        sendBtn.style.cssText = 'background:var(--confirm-bg);color:var(--confirm-text);';
        sendBtn.textContent = 'Send';
        sendBtn.addEventListener('click', () => {
            const replyText = input.value.trim();
            if (!replyText) return;
            overlay.remove();
            resumeStory();
            const body = '> ' + quote + '\n' + replyText;
            if (this.protocol) {
                this.protocol.replyToStory(cs.contactJid, body).then(async (result) => {
                    // Trust-keys gate: approve then re-send, mirroring the
                    // main send path.
                    if (result && result.trustKeysNeeded) {
                        const approved = await this._showTrustKeysDialog(result.trustKeysNeeded);
                        if (!approved) return;
                        await this.protocol.replyToStory(cs.contactJid, body);
                    }
                }).catch(e =>
                    console.warn('Story reply failed:', e));
            }
        });

        // Enter to send
        input.addEventListener('keydown', e => {
            if (e.key === 'Enter' && !e.shiftKey) {
                e.preventDefault();
                sendBtn.click();
            }
        });

        btnRow.appendChild(cancelBtn);
        btnRow.appendChild(sendBtn);
        dialog.appendChild(btnRow);
        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
        input.focus();
    }

    _updateStoryMuteIcon() {
        const btn = document.getElementById('story-viewer-mute');
        if (!btn) return;
        if (this._storyMuted) {
            btn.innerHTML = '<svg width="22" height="22" viewBox="0 0 24 24" fill="#FF4444"><path d="M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z"/></svg>';
        } else {
            btn.innerHTML = '<svg width="22" height="22" viewBox="0 0 24 24" fill="white"><path d="M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z"/></svg>';
        }
    }

    _closeStoryViewer() {
        clearTimeout(this._storyTimer);
        clearTimeout(this._storyHoldFadeTimer);
        this._storyHoldPaused = false;
        const header = document.querySelector('.story-viewer-header');
        const progress = document.getElementById('story-progress');
        if (header) header.style.opacity = '1';
        if (progress) progress.style.opacity = '1';
        document.getElementById('story-viewer').style.display = 'none';
        document.getElementById('story-viewer-content').innerHTML = '';
        // Refresh all ring states
        this._renderStoriesList();
        this.loadConversations();
    }

    _refreshStoryTimes() {
        const timeEls = document.querySelectorAll('#stories-list .story-list-time');
        timeEls.forEach(el => {
            const ts = parseInt(el.dataset.timestamp);
            if (ts) el.textContent = this._timeAgo(ts);
        });
    }

    _timeAgo(timestamp) {
        // Hybrid: relative for very recent posts, absolute "Today/Yesterday,
        // HH:mm" once a few hours have passed. Wall-clock is in the viewer's
        // local timezone so cross-timezone viewing stays unambiguous.
        //   < 1 min      → "Just now"
        //   1–59 min     → "Xm ago"
        //   1–2 h        → "Xh ago"
        //   3 h+ today   → "Today, HH:mm"
        //   yesterday    → "Yesterday, HH:mm"
        const diff = Date.now() - timestamp;
        const mins = Math.floor(diff / 60000);
        if (mins < 1) return 'Just now';
        if (mins < 60) return mins + 'm ago';
        const hours = Math.floor(mins / 60);
        if (hours < 3) return hours + 'h ago';
        const date = new Date(timestamp);
        const now = new Date();
        const time = date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
        if (date.toDateString() === now.toDateString()) {
            return 'Today, ' + time;
        }
        const yesterday = new Date(now);
        yesterday.setDate(yesterday.getDate() - 1);
        if (date.toDateString() === yesterday.toDateString()) {
            return 'Yesterday, ' + time;
        }
        // Defensive fallback — shouldn't happen for non-expired stories.
        return date.toLocaleDateString([], { month: 'short', day: 'numeric' }) + ', ' + time;
    }

    // ===== Call-incoming dedup (persistent across reconnects) =====

    _loadSeenCalls() {
        try {
            const raw = localStorage.getItem('companion-seen-calls');
            return raw ? JSON.parse(raw) : {};
        } catch {
            return {};
        }
    }

    _saveSeenCalls(map) {
        try {
            localStorage.setItem('companion-seen-calls', JSON.stringify(map));
        } catch {}
    }

    _isStaleCall(sessionId) {
        if (!sessionId) return false;
        const map = this._loadSeenCalls();
        const seenAt = map[sessionId];
        // 5-minute TTL — well past Android's 30s BUSY_TIME_OUT.
        return typeof seenAt === 'number' && Date.now() - seenAt < 5 * 60 * 1000;
    }

    _rememberSeenCall(sessionId) {
        if (!sessionId) return;
        const map = this._loadSeenCalls();
        map[sessionId] = Date.now();
        // Cap entries; drop the oldest to prevent unbounded growth.
        const entries = Object.entries(map);
        if (entries.length > 32) {
            entries.sort((a, b) => a[1] - b[1]);
            const trimmed = {};
            for (let i = entries.length - 32; i < entries.length; i++) {
                trimmed[entries[i][0]] = entries[i][1];
            }
            this._saveSeenCalls(trimmed);
        } else {
            this._saveSeenCalls(map);
        }
    }

    // ===== NAVIGATION =====

    // ===== CONTACT DETAILS =====

    async showContactDetails(targetConv) {
        // targetConv lets us show a different contact's details (e.g. a group
        // member's) WITHOUT switching the current conversation, so Back returns
        // to the group rather than a 1:1 we silently navigated into.
        const conv = targetConv || this.state.currentConversation;
        if (!conv || !this.protocol) return;
        this._detailsConv = conv;

        if (!this._detailsCache) this._detailsCache = {};
        const detailsBody = document.querySelector('.details-body');
        const syncIcon = document.getElementById('details-sync-icon');

        // Show cached details immediately if available
        const cached = this._detailsCache[conv.uuid];
        if (cached) {
            this._detailsInfo = cached;
            detailsBody.style.visibility = 'visible';
            this._renderContactDetails(conv, cached);
        } else {
            this._detailsInfo = null;
            detailsBody.style.visibility = 'hidden';
        }

        document.getElementById('details-toolbar-name-text').textContent = conv.name || conv.jid || '...';
        document.getElementById('chat-view').style.display = 'none';
        document.getElementById('contact-details').style.display = 'flex';
        syncIcon.style.display = 'inline-flex';

        try {
            const info = await this.protocol.fetchContactInfo(conv.uuid);
            // Members go through the single version-guarded store (NOT the
            // whole-payload _mucConfigCache, which could hold an older list and
            // overwrite this fresh one — that was the role-flicker bug). Seed the
            // store, then read back the guarded-latest so render uses one truth.
            if (Array.isArray(info.members)) {
                this._setMucMembers(conv.uuid, info.members, info.mucRev);
                info.members = this._mucMembers?.[conv.uuid]?.members || info.members;
            }
            // Merge any fresher MUC config from push callbacks (non-member fields
            // only — 'members' is deliberately excluded; see above).
            const mucCache = this._mucConfigCache?.[conv.uuid];
            if (mucCache) {
                for (const key of ['participantsCanChangeSubject', 'allowInvites',
                        'moderated', 'allowPm', 'isOwner', 'isAdmin', 'nonAnonymous',
                        'isPrivateAndNonAnonymous', 'stableId', 'canChangeSubject',
                        'subject', 'nick', 'memberCount']) {
                    if (mucCache[key] !== undefined) info[key] = mucCache[key];
                }
            }
            this._detailsInfo = info;
            this._detailsCache[conv.uuid] = info;
            syncIcon.style.display = 'none';
            detailsBody.style.visibility = 'visible';
            this._renderContactDetails(conv, info);
        } catch (err) {
            console.error('Failed to load contact details:', err, err.stack);
            syncIcon.style.display = 'none';
            detailsBody.style.visibility = 'visible';
            const errList = document.getElementById('details-members');
            if (errList) errList.innerHTML = '<div class="details-loading">Failed to load</div>';
        }
    }

    _renderContactDetails(conv, info) {
        const detailsBody = document.querySelector('.details-body');
        const fullName = info.name || info.jid;
        const name = fullName;
        const membersSection = document.getElementById('details-members-section');

            // Toolbar — show buttons now that data is loaded
            document.getElementById('details-toolbar-name-text').textContent = fullName;
            this._updateDetailsLockIcon(info.encryption || 0, info);
            const editBtn = document.getElementById('details-edit-btn');
            editBtn.style.display = info.mode === 0 ? 'block' : 'none';
            const qrBtn = document.getElementById('details-qr-btn');
            if (qrBtn) qrBtn.style.display = info.mode === 0 ? '' : 'none';
            document.getElementById('details-kebab').style.display = '';
            editBtn.onclick = () => {
                const currentName = document.getElementById('details-toolbar-name-text').textContent;
                this._prompt('Display name:', currentName, (newName) => {
                    if (!newName || newName === currentName) return;
                    this.protocol.updateContact(conv.uuid, 'displayName', newName);
                    conv.name = newName;
                    document.getElementById('chat-header-name-text').textContent = newName;
                    document.getElementById('details-toolbar-name-text').textContent = newName;
                    this.convList.update(this.state.conversations);
                    this._pendingNameChange = { uuid: conv.uuid, name: newName, until: Date.now() + 5000 };
                });
            };

            // Avatar — tap to open full-screen via the existing image viewer.
            // Only when there's a real bitmap; letter placeholders aren't
            // worth zooming.
            const avatarEl = document.getElementById('details-avatar');
            if (info.avatar || info.avatarHash) {
                avatarEl.style.cursor = '';
                avatarEl.onclick = null;
                this._paintAvatar(avatarEl, info, name,
                        conv.mode === 1 ? name : (conv.jid || name));
                // Tap-to-zoom only once a real bitmap URL exists — the hash
                // path resolves async, so wire the click when it lands.
                const wireZoom = (url) => {
                    avatarEl.style.cursor = 'pointer';
                    avatarEl.onclick = () => this.openImageViewer(url, name, 'image');
                };
                if (info.avatar) {
                    wireZoom(avatarDataUrl(info.avatar));
                } else {
                    const cached = this.avatarCache?.getSync(info.avatarHash);
                    if (cached) wireZoom(cached);
                    else this.avatarCache?.get(info.avatarHash).then(url => {
                        if (url && avatarEl.isConnected) wireZoom(url);
                    }).catch(() => {});
                }
            } else {
                // Use the exact same letter + color key as the sidebar's
                // chat-item avatar (src/ui/conversations.js) so a group
                // without a bitmap looks identical in both places.
                const fallbackName = conv.name || conv.jid || '?';
                avatarEl.style.background = avatarColor(
                        conv.mode === 1 ? fallbackName : (conv.jid || fallbackName));
                avatarEl.textContent = fallbackName.charAt(0).toUpperCase();
                avatarEl.style.cursor = '';
                avatarEl.onclick = null;
            }

            // JID & Account. Mode picks which JID surface is visible:
            //   1:1   → big centered #details-jid-centered (under avatar)
            //   group → small left-aligned #details-jid in the account-line
            const jidInline = document.getElementById('details-jid');
            const jidCentered = document.getElementById('details-jid-centered');
            const isGroup = info.mode === 1;
            jidInline.textContent = info.jid;
            jidCentered.textContent = info.jid;
            jidInline.style.display = isGroup ? '' : 'none';
            jidCentered.style.display = isGroup ? 'none' : '';
            const detailsAccountEl = document.getElementById('details-account');
            detailsAccountEl.textContent = info.account;
            // Tint the account JID with its XEP-0392 color only when 2+ accounts
            // are enabled (matches Android's enabled-keyed account badge); a
            // single enabled account reverts to the default (white).
            detailsAccountEl.style.color =
                    (info.account && this._enabledAccountCount() > 1)
                            ? avatarColor(info.account) : '';

            // Show Resources — list the contact's currently-known XMPP
            // resource IDs in a Close-able dialog. Hidden if the contact
            // has no online presences (info.resources omitted by Android).
            const showResourcesBtn = document.getElementById('details-show-resources');
            if (showResourcesBtn) {
                if (Array.isArray(info.resources) && info.resources.length > 0) {
                    showResourcesBtn.style.display = '';
                    showResourcesBtn.onclick = () => this._showResourcesDialog(info.resources);
                } else {
                    showResourcesBtn.style.display = 'none';
                    showResourcesBtn.onclick = null;
                }
            }

            // Status message
            const statusMsgEl = document.getElementById('details-status-message');
            if (info.statusMessage) {
                statusMsgEl.textContent = info.statusMessage;
                statusMsgEl.style.display = 'block';
            } else {
                statusMsgEl.style.display = 'none';
            }

            // Presence (1:1 only, roster contacts) / Add contact button (non-roster)
            const presenceEl = document.getElementById('details-presence');
            // Clean up own-account sections from previous render
            detailsBody.querySelectorAll('.own-account-section').forEach(el => el.remove());
            if (this._sessionTimeTimer) { clearInterval(this._sessionTimeTimer); this._sessionTimeTimer = null; }

            const isSelf = info.isSelf || (info.mode === 0 && info.jid === info.account);
            const statusBtn = document.getElementById('details-status-btn');
            if (isSelf) {
                // Show status button, hide edit/kebab buttons
                editBtn.style.display = 'none';
                document.getElementById('details-kebab').style.display = 'none';
                statusBtn.style.display = '';
                statusBtn.onclick = () => {
                    this._prompt('Edit Status Message', info.statusMessage || '', (newStatus) => {
                        this.protocol.updateContact(conv.uuid, 'statusMessage', newStatus || '');
                        info.statusMessage = newStatus || null;
                        const statusMsgEl = document.getElementById('details-status-message');
                        if (newStatus) {
                            statusMsgEl.textContent = newStatus;
                            statusMsgEl.style.display = 'block';
                        } else {
                            statusMsgEl.style.display = 'none';
                        }
                    });
                };
                this._renderOwnAccountDetails(conv, info, detailsBody);
                return;
            }
            statusBtn.style.display = 'none';
            if (info.mode === 0 && info.inRoster) {
                presenceEl.innerHTML = '';
                // Match Android ContactDetailsActivity text logic
                const sendLabel = (info.receivePresence || info.pendingSubscription)
                    ? 'Send presence updates' : 'Preemptively grant subscription request';
                const sendChecked = info.receivePresence ? true
                    : (info.pendingSubscription ? false : !!info.preemptiveGrant);
                const recvLabel = info.sendPresence
                    ? 'Receive presence updates' : 'Ask for presence updates';
                const recvChecked = info.sendPresence ? true : !!info.asking;
                presenceEl.appendChild(this._presenceRow(sendLabel, sendChecked, (checked) => {
                    this.protocol.updateContact(conv.uuid, 'sendPresence', String(checked));
                }));
                presenceEl.appendChild(this._presenceRow(recvLabel, recvChecked, (checked) => {
                    this.protocol.updateContact(conv.uuid, 'receivePresence', String(checked));
                }));
                presenceEl.style.display = 'flex';
            } else if (info.mode === 0 && !info.inRoster) {
                presenceEl.innerHTML = '';
                const addBtn = document.createElement('button');
                addBtn.className = 'details-add-contact-btn';
                addBtn.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg> Add contact';
                addBtn.addEventListener('click', () => {
                    this.protocol.addContact(conv.uuid);
                    addBtn.disabled = true;
                    addBtn.style.opacity = '0.5';
                    setTimeout(() => this.showContactDetails(conv), 1000);
                });
                presenceEl.appendChild(addBtn);
                presenceEl.style.display = 'flex';
            } else {
                presenceEl.style.display = 'none';
            }

            // "Disable vibration on PING!!!" row — shares a card with
            // "Disable voice and video calls". Only rendered for 1:1
            // when the global pref is on.
            const pingRow = document.getElementById('details-disable-ping-vibrate-row');
            const pingToggle = document.getElementById('details-disable-ping-vibrate');
            if (pingRow && pingToggle) {
                if (info.mode === 0 && !!info.globalPingVibrate) {
                    pingToggle.onclick = null;
                    const setState = (on) => {
                        pingToggle.classList.toggle('on', !!on);
                        pingToggle.classList.toggle('off', !on);
                    };
                    // Switch reads "Vibration on PING!!!" (on = enabled) — the
                    // inverse of the stored disablePingVibrate flag. Default on.
                    setState(!info.disablePingVibrate);
                    pingToggle.onclick = () => {
                        const enabled = !pingToggle.classList.contains('on');
                        setState(enabled);
                        this.protocol.updateContact(
                                conv.uuid,
                                'disablePingVibrate',
                                String(!enabled));
                    };
                    pingRow.style.display = '';
                } else {
                    pingRow.style.display = 'none';
                    pingToggle.onclick = null;
                }
            }

            // "Disable voice and video calls" — visible on 1:1 only.
            // Sliding pill toggle styled like the OMEMO key trust toggle.
            const disableSection = document.getElementById('details-disable-calls-section');
            const disableToggle = document.getElementById('details-disable-calls');
            if (disableSection && disableToggle) {
                if (info.mode === 0) {
                    disableToggle.onclick = null;
                    const setState = (on) => {
                        disableToggle.classList.toggle('on', !!on);
                        disableToggle.classList.toggle('off', !on);
                    };
                    // Switch reads "Voice and video calls" (on = enabled) — the
                    // inverse of the stored disableCalls flag. Default on.
                    setState(!info.disableCalls);
                    disableToggle.onclick = () => {
                        const enabled = !disableToggle.classList.contains('on');
                        setState(enabled);
                        this.protocol.updateContact(
                                conv.uuid,
                                'disableCalls',
                                String(!enabled));
                    };
                    disableSection.style.display = '';
                } else {
                    disableSection.style.display = 'none';
                    disableToggle.onclick = null;
                }
            }

            // Disappearing (ephemeral) messages toggle — 1:1 only. On → pick a
            // duration (24h/7d/90d); off → disable. The state is the
            // per-conversation timer the phone relays on the conv object.
            const ephToggle = document.getElementById('details-disappearing');
            if (ephToggle) {
                const ephRow = ephToggle.closest('.details-disable-calls-row');
                if (info.mode === 0) {
                    if (ephRow) ephRow.style.display = '';
                    const setEph = (on) => {
                        ephToggle.classList.toggle('on', !!on);
                        ephToggle.classList.toggle('off', !on);
                    };
                    setEph((conv.ephemeralTimer || 0) > 0);
                    ephToggle.onclick = () => {
                        if (ephToggle.classList.contains('on')) {
                            setEph(false);
                            conv.ephemeralTimer = 0;
                            this.protocol.setEphemeralTimer(conv.uuid, 0);
                        } else {
                            this._showEphemeralDialog(conv, false, (seconds) => {
                                setEph(seconds > 0);
                            });
                        }
                    };
                } else if (ephRow) {
                    ephRow.style.display = 'none';
                    ephToggle.onclick = null;
                }
            }


            // OMEMO fingerprints
            const omemoSection = document.getElementById('details-omemo-section');
            const fpContainer = document.getElementById('details-fingerprints');
            fpContainer.innerHTML = '';
            if (info.fingerprints && info.fingerprints.length > 0) {
                omemoSection.style.display = 'block';
                for (const fp of info.fingerprints) {
                    const raw = fp.fingerprint.startsWith('05') ? fp.fingerprint.substring(2) : fp.fingerprint;
                    const chunks = raw.match(/.{1,8}/g) || [];
                    const row = document.createElement('div');
                    const isInactive = fp.active === false;
                    row.className = 'details-fp-row clickable' + (isInactive ? ' inactive' : '');

                    const textDiv = document.createElement('div');
                    textDiv.style.flex = '1';
                    const fpText = document.createElement('div');
                    fpText.className = 'details-fp-text';
                    for (const chunk of chunks) {
                        const span = document.createElement('span');
                        span.textContent = chunk;
                        fpText.appendChild(span);
                    }
                    textDiv.appendChild(fpText);

                    const labelRow = document.createElement('div');
                    labelRow.style.cssText = 'display:flex;gap:6px;align-items:baseline;';
                    if (fp.deviceName) {
                        const devName = document.createElement('span');
                        devName.className = 'details-fp-device-name';
                        devName.textContent = fp.deviceName;
                        let crc = 0;
                        for (let i = 0; i < fp.deviceName.length; i++) crc = ((crc << 5) - crc + fp.deviceName.charCodeAt(i)) | 0;
                        devName.style.color = `hsl(${Math.abs(crc) % 360}, 60%, 45%)`;
                        labelRow.appendChild(devName);
                        const dot = document.createElement('span');
                        dot.className = 'details-fp-label';
                        dot.textContent = '·';
                        labelRow.appendChild(dot);
                    }
                    const fpLabel = document.createElement('span');
                    fpLabel.className = 'details-fp-label';
                    fpLabel.textContent = 'OMEMO fingerprint';
                    labelRow.appendChild(fpLabel);
                    // Salam badge — this fingerprint has a device record in PEP,
                    // so it's a Salam client (web or Android). Inherits the label
                    // colour via currentColor.
                    if (fp.salam) {
                        const sep = document.createElement('span');
                        sep.className = 'details-fp-label';
                        sep.textContent = '·';
                        labelRow.appendChild(sep);
                        const salam = document.createElement('span');
                        salam.className = 'details-fp-salam';
                        salam.title = 'Salam client';
                        salam.innerHTML = SALAM_ICON_SVG;
                        labelRow.appendChild(salam);
                    }
                    textDiv.appendChild(labelRow);

                    textDiv.addEventListener('click', () => {
                        // Owner-named devices can't be renamed locally.
                        if (fp.ownerLocked) {
                            this._showToast("This device was named by its owner and can't be changed");
                            return;
                        }
                        this._prompt('Device name:', fp.deviceName || '', (newName) => {
                            this.protocol.renameFingerprint(fp.fingerprint, newName || '');
                            fp.deviceName = newName || null;
                            setTimeout(() => {
                                this.protocol.fetchContactInfo(conv.uuid).then(freshInfo => {
                                    this._detailsInfo = freshInfo;
                                    if (this._detailsCache) this._detailsCache[conv.uuid] = freshInfo;
                                    this._renderContactDetails(conv, freshInfo);
                                }).catch(() => {});
                            }, 500);
                        }, { showClear: !!fp.deviceName });
                    });

                    const toggle = document.createElement('button');
                    toggle.className = 'details-fp-toggle ' + (fp.trusted ? 'on' : 'off');
                    toggle.title = fp.trusted ? 'Trusted' : 'Untrusted';
                    if (isInactive) { toggle.disabled = true; toggle.style.opacity = '0.45'; }
                    toggle.addEventListener('click', async (e) => {
                        e.stopPropagation();
                        const newTrust = !fp.trusted;
                        fp.trusted = newTrust;
                        toggle.className = 'details-fp-toggle ' + (newTrust ? 'on' : 'off');
                        toggle.title = newTrust ? 'Trusted' : 'Untrusted';
                        try {
                            await this.protocol.setFingerprintTrust(
                                this.state.currentConversation?.uuid, fp.fingerprint, newTrust);
                        } catch (e) {
                            console.warn('Failed to toggle trust:', e);
                        }
                    });

                    row.appendChild(textDiv);
                    row.appendChild(toggle);
                    fpContainer.appendChild(row);
                }
            } else {
                omemoSection.style.display = 'none';
            }

            // Group members
            const subjectSection = document.getElementById('details-subject-section');
            if (info.mode === 1 && info.members && info.members.length > 0) {
                this._renderMembersList(conv, info);
                membersSection.style.display = 'block';
                // Invite button in the Members card header — gated by
                // info.canInvite (mirrors Android's MUC moderator/affiliation
                // check). Tap opens the multi-select picker.
                const inviteBtn = document.getElementById('details-invite-btn');
                if (inviteBtn) {
                    if (info.canInvite) {
                        inviteBtn.style.display = '';
                        inviteBtn.onclick = () => this._showInvitePicker(conv);
                    } else {
                        inviteBtn.style.display = 'none';
                        inviteBtn.onclick = null;
                    }
                }
                // Group name + subject — one pen drives both. Owner sees the
                // pen on the name; moderator/participant who can only change
                // the subject sees it on the subject. Mirrors Android's
                // ConferenceDetailsActivity.editMucNameButton.
                document.getElementById('details-groupname-section').style.display = '';
                subjectSection.style.display = '';
                this._wireGroupHeaderEditor({
                    canEditName: !!info.isOwner,
                    canEditSubject: !!info.canChangeSubject,
                    name: {
                        displayId: 'details-groupname',
                        inputId: 'details-groupname-input',
                        editBtnId: 'details-groupname-edit',
                        value: info.name || '',
                        placeholder: 'Group name',
                        onSave: (newName) => {
                            if (!newName) return false;
                            this.protocol.updateContact(conv.uuid, 'displayName', newName);
                            conv.name = newName;
                            document.getElementById('chat-header-name-text').textContent = newName;
                            document.getElementById('details-toolbar-name-text').textContent = newName;
                            this.convList.update(this.state.conversations);
                            this._pendingNameChange = { uuid: conv.uuid, name: newName, until: Date.now() + 5000 };
                            return true;
                        },
                    },
                    subject: {
                        displayId: 'details-subject',
                        inputId: 'details-subject-input',
                        editBtnId: 'details-subject-edit',
                        value: info.subject || '',
                        displayFallback: '(no subject)',
                        placeholder: 'Subject',
                        onSave: (newSubject) => {
                            this.protocol.setSubject(conv.uuid, newSubject);
                            return true;
                        },
                    },
                });
                // Nickname
                const nickSection = document.getElementById('details-nick-section');
                if (info.nick) {
                    nickSection.style.display = 'block';
                    document.getElementById('details-nick').textContent = info.nick;
                    document.getElementById('details-nick-edit').onclick = () => {
                        const currentNick = document.getElementById('details-nick').textContent;
                        this._prompt('Your nickname in this room:', currentNick, (newNick) => {
                            if (!newNick || newNick === currentNick) return;
                            this.protocol.changeNick(conv.uuid, newNick);
                            document.getElementById('details-nick').textContent = newNick;
                        });
                    };
                } else {
                    nickSection.style.display = 'none';
                }

                // Notification settings
                const notifySection = document.getElementById('details-notify-section');
                notifySection.style.display = 'block';
                const currentMode = info.muted ? 'muted' : (info.alwaysNotify ? 'all' : 'mentioned');
                document.querySelectorAll('input[name="notify-mode"]').forEach(r => {
                    r.checked = r.value === currentMode;
                    r.onchange = () => {
                        if (!r.checked) return;
                        const mode = r.value;
                        try {
                            if (mode === 'muted') {
                                this.protocol.muteConversation(conv.uuid);
                            } else if (mode === 'all') {
                                this.protocol.unmuteConversation(conv.uuid);
                                this.protocol.setAlwaysNotify(conv.uuid, true);
                            } else {
                                this.protocol.unmuteConversation(conv.uuid);
                                this.protocol.setAlwaysNotify(conv.uuid, false);
                            }
                        } catch (e) { console.warn('Notification setting failed:', e); }
                    };
                });
                // Also show notification settings for 1:1 chats
            } else {
                membersSection.style.display = 'none';
                subjectSection.style.display = 'none';
                document.getElementById('details-nick-section').style.display = 'none';
                document.getElementById('details-groupname-section').style.display = 'none';

                // No notification options for 1:1 chats
                document.getElementById('details-notify-section').style.display = 'none';
            }

        // All data loaded — reveal body
        detailsBody.style.visibility = 'visible';
    }

    _presenceRow(label, checked, onToggle) {
        const row = document.createElement('div');
        row.className = 'details-presence-row';
        let isChecked = checked;
        const check = document.createElement('div');
        const updateCheck = () => {
            check.className = 'check ' + (isChecked ? 'on' : 'off');
            check.innerHTML = isChecked
                ? '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"/></svg>'
                : '';
        };
        updateCheck();
        const text = document.createElement('span');
        text.textContent = label;
        row.appendChild(check);
        row.appendChild(text);
        if (onToggle) {
            row.style.cursor = 'pointer';
            row.addEventListener('click', () => {
                isChecked = !isChecked;
                updateCheck();
                onToggle(isChecked);
            });
        }
        return row;
    }

    hideContactDetails() {
        this._detailsConv = null;
        document.getElementById('contact-details').style.display = 'none';
        document.getElementById('chat-view').style.display = 'flex';
        // Reset toolbar buttons to hidden for next open
        document.getElementById('details-edit-btn').style.display = 'none';
        document.getElementById('details-status-btn').style.display = 'none';
        document.getElementById('details-qr-btn').style.display = 'none';
        document.getElementById('details-lock-btn').style.display = 'none';
        document.getElementById('details-kebab').style.display = 'none';
    }

    _renderOwnAccountDetails(conv, info, detailsBody) {
        // Hide sections not relevant for self
        document.getElementById('details-presence').style.display = 'none';
        document.getElementById('details-omemo-section').style.display = 'none';
        document.getElementById('details-members-section').style.display = 'none';
        const subjectSection = document.getElementById('details-subject-section');
        if (subjectSection) subjectSection.style.display = 'none';
        const groupNameSection = document.getElementById('details-groupname-section');
        if (groupNameSection) groupNameSection.style.display = 'none';

        // Remove any previous own-account content
        detailsBody.querySelectorAll('.own-account-section').forEach(el => el.remove());

        // XEP-0392 color hash (same algorithm as Android)
        const xep0392Color = (name) => {
            if (!name) return 'var(--primary)';
            let crc = 0;
            for (let i = 0; i < name.length; i++) {
                crc = ((crc << 5) - crc + name.charCodeAt(i)) | 0;
            }
            const hue = Math.abs(crc) % 360;
            return `hsl(${hue}, 60%, 45%)`;
        };

        // --- Single card: session + name + fingerprint ---
        const mainCard = document.createElement('div');
        mainCard.className = 'details-card own-account-section';
        mainCard.style.marginTop = '16px';

        // Session established (auto-updating)
        if (info.sessionEstablished) {
            const row = document.createElement('div');
            row.className = 'details-session-row';
            const label = document.createElement('span');
            label.textContent = 'Session established';
            const value = document.createElement('span');
            const updateTime = () => {
                const elapsed = Date.now() - info.sessionEstablished;
                if (elapsed < 60000) value.textContent = 'just now';
                else if (elapsed < 3600000) value.textContent = Math.floor(elapsed / 60000) + ' mins ago';
                else if (elapsed < 86400000) value.textContent = Math.floor(elapsed / 3600000) + ' hours ago';
                else value.textContent = Math.floor(elapsed / 86400000) + ' days ago';
            };
            updateTime();
            if (this._sessionTimeTimer) clearInterval(this._sessionTimeTimer);
            this._sessionTimeTimer = setInterval(updateTime, 30000);
            row.appendChild(label);
            row.appendChild(value);
            mainCard.appendChild(row);
        }

        // Display name (editable)
        const nameRow = document.createElement('div');
        nameRow.className = 'details-name-row';
        nameRow.style.marginTop = '12px';
        const nameValue = document.createElement('span');
        nameValue.className = 'name-value';
        nameValue.textContent = info.accountDisplayName || info.name || info.jid;
        const nameEditBtn = document.createElement('button');
        nameEditBtn.className = 'btn icon';
        nameEditBtn.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/></svg>';
        nameEditBtn.title = 'Edit display name';
        nameEditBtn.addEventListener('click', () => {
            this._prompt('Your name', nameValue.textContent, (newName) => {
                if (!newName || newName === nameValue.textContent) return;
                this.protocol.updateContact(conv.uuid, 'displayName', newName);
                nameValue.textContent = newName;
                conv.name = newName;
                document.getElementById('chat-header-name-text').textContent = newName;
                document.getElementById('details-toolbar-name-text').textContent = newName;
                this.convList.update(this.state.conversations);
            });
        });
        nameRow.appendChild(nameValue);
        nameRow.appendChild(nameEditBtn);
        const nameLabel = document.createElement('div');
        nameLabel.className = 'details-fp-label';
        nameLabel.textContent = 'Your name';
        mainCard.appendChild(nameRow);
        mainCard.appendChild(nameLabel);

        // Own OMEMO fingerprint
        if (info.ownFingerprint) {
            const raw = info.ownFingerprint.startsWith('05')
                ? info.ownFingerprint.substring(2) : info.ownFingerprint;
            const chunks = raw.match(/.{1,8}/g) || [];
            const fpRow = document.createElement('div');
            fpRow.style.cssText = 'display:flex;align-items:flex-start;gap:8px;margin-top:16px;';
            const fpGrid = document.createElement('div');
            fpGrid.className = 'details-own-fp';
            fpGrid.style.flex = '1';
            for (const chunk of chunks) {
                const span = document.createElement('span');
                span.textContent = chunk;
                fpGrid.appendChild(span);
            }
            const qrBtn = document.createElement('button');
            qrBtn.className = 'btn icon';
            qrBtn.title = 'Show QR code';
            qrBtn.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M3 11h8V3H3v8zm2-6h4v4H5V5zM3 21h8v-8H3v8zm2-6h4v4H5v-4zM13 3v8h8V3h-8zm6 6h-4V5h4v4zM13 13h2v2h-2zM15 15h2v2h-2zM13 17h2v2h-2zM17 17h2v2h-2zM19 15h2v2h-2zM17 13h2v2h-2zM19 19h2v2h-2zM15 19h2v2h-2z"/></svg>';
            qrBtn.addEventListener('click', () => this._showContactQrCode());
            fpRow.appendChild(fpGrid);
            fpRow.appendChild(qrBtn);
            mainCard.appendChild(fpRow);
            const fpLabel = document.createElement('div');
            fpLabel.className = 'details-fp-label';
            // This device is the authority for its own name → fully renamable,
            // matching the own-fingerprint box in Android's account details.
            const applyOwnLabel = () => {
                fpLabel.textContent = '';
                if (info.ownDeviceName) {
                    const nm = document.createElement('span');
                    nm.className = 'details-fp-device-name';
                    nm.textContent = info.ownDeviceName;
                    nm.style.color = xep0392Color(info.ownDeviceName);
                    fpLabel.appendChild(nm);
                    fpLabel.appendChild(document.createTextNode(' · '));
                }
                fpLabel.appendChild(document.createTextNode('OMEMO fingerprint'));
            };
            applyOwnLabel();
            mainCard.appendChild(fpLabel);
            const renameOwn = () => {
                this._prompt('Device name:', info.ownDeviceName || '', (newName) => {
                    this.protocol.renameFingerprint(info.ownFingerprint, newName || '');
                    info.ownDeviceName = newName || null;
                    applyOwnLabel();
                }, { showClear: !!info.ownDeviceName });
            };
            fpGrid.style.cursor = 'pointer';
            fpGrid.addEventListener('click', renameOwn);
            fpLabel.style.cursor = 'pointer';
            fpLabel.addEventListener('click', renameOwn);
        }

        detailsBody.appendChild(mainCard);

        // --- Other devices ---
        if (info.fingerprints && info.fingerprints.length > 0) {
            const devCard = document.createElement('div');
            devCard.className = 'details-card own-account-section';
            devCard.style.marginTop = '12px';
            const devHeading = document.createElement('h3');
            devHeading.textContent = 'Other devices';
            devCard.appendChild(devHeading);

            for (const fp of info.fingerprints) {
                const raw = fp.fingerprint.startsWith('05')
                    ? fp.fingerprint.substring(2) : fp.fingerprint;
                const chunks = raw.match(/.{1,8}/g) || [];
                const row = document.createElement('div');
                const isInactive = !fp.active;
                row.className = 'details-fp-row clickable' + (isInactive ? ' inactive' : '');

                const textDiv = document.createElement('div');
                textDiv.style.flex = '1';

                const fpText = document.createElement('div');
                fpText.className = 'details-fp-text';
                for (const chunk of chunks) {
                    const span = document.createElement('span');
                    span.textContent = chunk;
                    fpText.appendChild(span);
                }
                textDiv.appendChild(fpText);

                // Label row: device name (colored) + "OMEMO fingerprint"
                const labelRow = document.createElement('div');
                labelRow.style.cssText = 'display:flex;gap:6px;align-items:baseline;';
                if (fp.deviceName) {
                    const devName = document.createElement('span');
                    devName.className = 'details-fp-device-name';
                    devName.textContent = fp.deviceName;
                    devName.style.color = xep0392Color(fp.deviceName);
                    labelRow.appendChild(devName);
                    const dot = document.createElement('span');
                    dot.className = 'details-fp-label';
                    dot.textContent = '·';
                    labelRow.appendChild(dot);
                }
                const fpLabel = document.createElement('span');
                fpLabel.className = 'details-fp-label';
                fpLabel.textContent = 'OMEMO fingerprint';
                labelRow.appendChild(fpLabel);
                textDiv.appendChild(labelRow);

                // Our own OTHER devices: clear-only. Each device is the authority
                // for its own name, so the owner may remove a name (e.g. tidy a
                // dead device) but not set a new one — matches Android's
                // account-details "Other devices".
                const removeNameLabel = () => {
                    const existingLabel = labelRow.querySelector('.details-fp-device-name');
                    if (existingLabel) {
                        existingLabel.remove();
                        const existingDot = labelRow.querySelector('.details-fp-label:first-of-type');
                        if (existingDot && existingDot.textContent === '·') existingDot.remove();
                    }
                };
                textDiv.addEventListener('click', () => {
                    if (!fp.deviceName) {
                        this._showToast('This device has no name to clear');
                        return;
                    }
                    this._confirmEx(
                        'Clear device name',
                        'Remove the name shown for this device? If the device is still active it will re-announce its name.',
                        'Cancel', 'Clear',
                        () => {
                            this.protocol.renameFingerprint(fp.fingerprint, '');
                            fp.deviceName = null;
                            removeNameLabel();
                        },
                        '#e5484d');
                });

                // Trust toggle
                const trustState = fp.trustState || (fp.trusted ? 'TRUSTED' : 'UNTRUSTED');
                const isVerified = trustState === 'VERIFIED' || trustState === 'VERIFIED_X509';
                const isTrusted = fp.trusted || isVerified;

                if (isVerified) {
                    const badge = document.createElement('span');
                    badge.style.cssText = 'color:var(--primary);font-size:13px;font-weight:600;';
                    badge.textContent = '✓ Verified';
                    row.appendChild(textDiv);
                    row.appendChild(badge);
                } else {
                    const toggle = document.createElement('button');
                    toggle.className = 'details-fp-toggle ' + (isTrusted ? 'on' : 'off');
                    toggle.title = isTrusted ? 'Trusted' : 'Untrusted';
                    if (isInactive) {
                        toggle.disabled = true;
                        toggle.style.opacity = '0.45';
                    }
                    toggle.addEventListener('click', async (e) => {
                        e.stopPropagation();
                        const newTrust = !fp.trusted;
                        fp.trusted = newTrust;
                        toggle.className = 'details-fp-toggle ' + (newTrust ? 'on' : 'off');
                        toggle.title = newTrust ? 'Trusted' : 'Untrusted';
                        try {
                            await this.protocol.setFingerprintTrust(conv.uuid, fp.fingerprint, newTrust);
                        } catch (e) {
                            console.warn('Failed to toggle trust:', e);
                        }
                    });
                    row.appendChild(textDiv);
                    row.appendChild(toggle);
                }

                devCard.appendChild(row);
            }

            // Clear devices button — show only if there are active device fingerprints
            const hasActiveDevices = info.fingerprints && info.fingerprints.some(f => f.active !== false);
            if (hasActiveDevices) {
                const clearBtn = document.createElement('button');
                clearBtn.className = 'details-clear-btn';
                clearBtn.textContent = 'Clear devices';
                clearBtn.addEventListener('click', () => {
                    const overlay = document.createElement('div');
                    overlay.className = 'clear-dialog-overlay';
                    const dialog = document.createElement('div');
                    dialog.className = 'clear-dialog';
                    const msg = document.createElement('p');
                    msg.textContent = 'Clearing your other devices can improve the security of your account and reduce battery and data usage. You should only do this if all your other devices are already offline.';
                    dialog.appendChild(msg);
                    const btnRow = document.createElement('div');
                    btnRow.className = 'clear-dialog-actions';
                    const cancelBtn = document.createElement('button');
                    cancelBtn.className = 'clear-dialog-btn';
                    cancelBtn.style.color = 'var(--text-muted)';
                    cancelBtn.textContent = 'Cancel';
                    cancelBtn.addEventListener('click', () => overlay.remove());
                    const acceptBtn = document.createElement('button');
                    acceptBtn.className = 'clear-dialog-btn';
                    acceptBtn.style.color = 'var(--error-text)';
                    acceptBtn.textContent = 'Accept';
                    acceptBtn.addEventListener('click', () => {
                        overlay.remove();
                        this.protocol.clearDevices(info.account);
                        if (this._detailsCache) delete this._detailsCache[conv.uuid];
                        setTimeout(() => {
                            this.protocol.fetchContactInfo(conv.uuid).then(freshInfo => {
                                this._detailsInfo = freshInfo;
                                if (this._detailsCache) this._detailsCache[conv.uuid] = freshInfo;
                                this._renderContactDetails(conv, freshInfo);
                            }).catch(() => {});
                        }, 1500);
                    });
                    btnRow.appendChild(cancelBtn);
                    btnRow.appendChild(acceptBtn);
                    dialog.appendChild(btnRow);
                    overlay.appendChild(dialog);
                    document.body.appendChild(overlay);
                });
                devCard.appendChild(clearBtn);
            }

            detailsBody.appendChild(devCard);
        }
    }

    // Returns the tag label + kind for a MUC member, mirroring the
    // Android `dynamicTag` logic in UserAdapter: affiliation takes
    // precedence (Owner / Admin / Member / Banned), and role is shown
    // only when affiliation is NONE (Moderator / Participant /
    // Visitor). Returns null when no tag should render — i.e. when
    // both affiliation and role are NONE (would be unreachable for a
    // user currently present in the room).
    // True when the member is on the affiliation roster but not
    // currently in the room — i.e., role=none on a non-banned member.
    // Banned users (affiliation=outcast) get their own tag and aren't
    // also tagged as offline.
    _isMemberOffline(member) {
        if (!member || member.isSelf) return false;
        const role = (member.role || '').toString().toLowerCase();
        if (role !== 'none' && role !== '') return false;
        const aff = (member.affiliation || '').toString().toLowerCase();
        return aff === 'owner' || aff === 'admin' || aff === 'member';
    }

    _memberTag(member) {
        const aff = (member && member.affiliation || '').toString().toLowerCase();
        if (aff === 'owner') return { kind: 'owner', label: 'Owner' };
        if (aff === 'admin') return { kind: 'admin', label: 'Admin' };
        if (aff === 'member') return { kind: 'member', label: 'Member' };
        if (aff === 'outcast') return { kind: 'outcast', label: 'Banned' };
        const role = (member && member.role || '').toString().toLowerCase();
        if (role === 'moderator') return { kind: 'moderator', label: 'Moderator' };
        if (role === 'participant') return { kind: 'participant', label: 'Participant' };
        if (role === 'visitor') return { kind: 'visitor', label: 'Visitor' };
        return null;
    }

    _renderMembersList(conv, info) {
        const membersList = document.getElementById('details-members');
        if (!membersList) return;
        if (this.chatView) this.chatView._mucMembers = info.members;
        // Prime AvatarCache for every member with a hash so the first paint
        // of cold-cache members fans out one batch fetch instead of N
        // sequential ones.
        if (this.avatarCache) {
            const hashes = info.members
                    .map(m => m && m.avatarHash)
                    .filter(Boolean);
            if (hashes.length > 0) this.avatarCache.prefetch(hashes);
        }
        const rawCount = info.memberCount && info.memberCount > info.members.length
            ? info.memberCount : info.members.length;
        const selfInList = info.members.some(m => / \(You\)$/.test(m.name || '')) ? 1 : 0;
        const totalCount = Math.max(0, rawCount - selfInList);
        document.getElementById('details-members-title').textContent = `Members (${totalCount})`;
        membersList.innerHTML = '';
        const affiliationOrder = ['owner', 'admin', 'member', 'none', 'outcast'];
        const affiliationLabels = {
            owner: 'Owners', admin: 'Admins', member: 'Members',
            none: 'Participants', outcast: 'Banned'
        };
        const groups = {};
        for (const m of info.members) {
            const aff = (m.affiliation || 'none').toLowerCase();
            if (!groups[aff]) groups[aff] = [];
            groups[aff].push(m);
        }
        for (const aff of Object.keys(groups)) {
            groups[aff].sort((a, b) => {
                const na = (a.name || '').replace(/ \(You\)$/, '');
                const nb = (b.name || '').replace(/ \(You\)$/, '');
                return na.localeCompare(nb);
            });
        }
        for (const aff of affiliationOrder) {
            const members = groups[aff];
            if (!members || members.length === 0) continue;
            const header = document.createElement('div');
            header.className = 'details-member-group-header';
            header.textContent = `${affiliationLabels[aff] || aff} — ${members.length}`;
            membersList.appendChild(header);
            for (const m of members) {
                const el = document.createElement('div');
                el.className = 'details-member';
                const avatarEl = document.createElement('div');
                avatarEl.className = 'details-member-avatar';
                const mName = m.name || '?';
                // Paint helpers — bind the click + tap-to-full-screen path
                // once the URL is known. Same UX as the legacy base64 path.
                const paintFromUrl = (url) => {
                    avatarEl.style.background = `url(${url}) center/cover`;
                    avatarEl.textContent = '';
                    avatarEl.style.cursor = 'pointer';
                    avatarEl.onclick = (e) => {
                        e.stopPropagation();
                        this.openImageViewer(url, mName, 'image');
                    };
                };
                const paintLetter = () => {
                    avatarEl.textContent = mName.charAt(0).toUpperCase();
                    avatarEl.style.backgroundColor = avatarColor(mName);
                    avatarEl.onclick = (e) => e.stopPropagation();
                };
                if (m.avatarHash) {
                    // Hash-based — try cache hit first, else letter + async
                    // fetch. The app-level onAvatarReady listener paints
                    // every [data-avatar-hash=H] node when the bytes arrive,
                    // but it only sets background — not the click handler —
                    // so we attach our own onAvatarReady-like one-shot below.
                    const cached = this.avatarCache?.getSync(m.avatarHash);
                    if (cached) {
                        paintFromUrl(cached);
                    } else {
                        paintLetter();
                        avatarEl.dataset.avatarHash = m.avatarHash;
                        this.avatarCache?.get(m.avatarHash).then(url => {
                            if (url) paintFromUrl(url);
                        }).catch(() => {});
                    }
                } else if (m.avatar) {
                    // Legacy inline base64 — pre-hash payloads still work.
                    const avatarSrc = avatarDataUrl(m.avatar);
                    paintFromUrl(avatarSrc);
                } else {
                    paintLetter();
                }
                const infoWrap = document.createElement('div');
                infoWrap.className = 'details-member-info';
                const nameRow = document.createElement('div');
                nameRow.className = 'details-member-name-row';
                const nameSpan = document.createElement('span');
                nameSpan.className = 'details-member-name';
                nameSpan.textContent = mName;
                nameRow.appendChild(nameSpan);
                // Affiliation/role chip — mirrors Android's item_tag
                // pill on each row of the MUC user list. Affiliation
                // takes precedence; role is shown only when affiliation
                // is NONE (visitors / participants in public rooms).
                const tag = this._memberTag(m);
                if (tag) {
                    const tagEl = document.createElement('span');
                    tagEl.className = 'details-member-tag details-member-tag-' + tag.kind;
                    tagEl.textContent = tag.label;
                    nameRow.appendChild(tagEl);
                }
                // Offline indicator — role=NONE on a non-banned member
                // means they're on the affiliation list but not in the
                // room right now (members-only rooms keep their roster
                // across leaves). Add a second muted chip so the row
                // reads "Member · Offline".
                if (this._isMemberOffline(m)) {
                    const offlineEl = document.createElement('span');
                    offlineEl.className = 'details-member-tag details-member-tag-offline';
                    offlineEl.textContent = 'Offline';
                    nameRow.appendChild(offlineEl);
                }
                infoWrap.appendChild(nameRow);
                if (m.jid) {
                    const jidSpan = document.createElement('span');
                    jidSpan.className = 'details-member-jid';
                    jidSpan.textContent = m.jid;
                    infoWrap.appendChild(jidSpan);
                }
                el.appendChild(avatarEl);
                el.appendChild(infoWrap);
                if (!m.isSelf) {
                    el.addEventListener('click', () => {
                        // Insert mention and close details
                        document.getElementById('contact-details').style.display = 'none';
                        document.getElementById('chat-view').style.display = 'flex';
                        if (this.chatView) this.chatView._insertMention(mName);
                    });
                    el.addEventListener('contextmenu', (e) => {
                        e.preventDefault();
                        this._showMemberContextMenu(e, conv, info, m);
                    });
                    el.style.cursor = 'pointer';
                }
                membersList.appendChild(el);
            }
        }
    }

    async _refreshDetailsQuietly() {
        // Anchor to the conversation the details panel is actually showing
        // (may be a group member's 1:1, not the current conversation).
        const conv = this._detailsConv || this.state.currentConversation;
        if (!conv || !this.protocol) return;
        try {
            const info = await this.protocol.fetchContactInfo(conv.uuid);
            this._detailsInfo = info;
            // Update name
            document.getElementById('details-toolbar-name-text').textContent = info.name || info.jid;
            // Update nick
            const nickEl = document.getElementById('details-nick');
            if (nickEl && info.nick) nickEl.textContent = info.nick;
            // Re-wire the unified header editor so the closure's originals
            // stay in sync with fresh pushed data. The helper bails when an
            // input has focus (mid-edit) so it can't clobber user typing.
            if (info.mode === 1) {
                this._wireGroupHeaderEditor({
                    canEditName: !!info.isOwner,
                    canEditSubject: !!info.canChangeSubject,
                    name: {
                        displayId: 'details-groupname',
                        inputId: 'details-groupname-input',
                        editBtnId: 'details-groupname-edit',
                        value: info.name || '',
                        placeholder: 'Group name',
                        onSave: (newName) => {
                            if (!newName) return false;
                            this.protocol.updateContact(conv.uuid, 'displayName', newName);
                            conv.name = newName;
                            document.getElementById('chat-header-name-text').textContent = newName;
                            document.getElementById('details-toolbar-name-text').textContent = newName;
                            this.convList.update(this.state.conversations);
                            this._pendingNameChange = { uuid: conv.uuid, name: newName, until: Date.now() + 5000 };
                            return true;
                        },
                    },
                    subject: {
                        displayId: 'details-subject',
                        inputId: 'details-subject-input',
                        editBtnId: 'details-subject-edit',
                        value: info.subject || '',
                        displayFallback: '(no subject)',
                        placeholder: 'Subject',
                        onSave: (newSubject) => {
                            this.protocol.setSubject(conv.uuid, newSubject);
                            return true;
                        },
                    },
                });
            }
            // Update lock icon
            this._updateDetailsLockIcon(info.encryption || 0, info);
            // Update members list
            if (info.mode === 1 && info.members && info.members.length > 0) {
                this._renderMembersList(conv, info);
            }
        } catch { /* ignore refresh errors */ }
    }

    // ===== IMAGE VIEWER =====

    openImageViewer(src, title, type, msg) {
        const viewer = document.getElementById('image-viewer');
        const img = document.getElementById('viewer-img');
        const video = document.getElementById('viewer-video');
        const titleEl = document.getElementById('viewer-title');
        const download = document.getElementById('viewer-download');
        const body = document.getElementById('viewer-body');

        const isVideo = type === 'video' || src.startsWith('data:video/') || /\.(mp4|webm|mov)/i.test(src);

        if (isVideo) {
            img.style.display = 'none';
            video.style.display = 'block';
            video.src = src;
            video.onerror = () => {
                // Can't play — close viewer and trigger download
                video.onerror = null;
                viewer.style.display = 'none';
                video.src = '';
                const a = document.createElement('a');
                a.href = src;
                a.download = 'video';
                a.click();
            };
            video.play().catch(() => {});
        } else {
            video.style.display = 'none';
            img.style.display = 'block';
            img.src = src;
        }

        titleEl.textContent = title || '';
        download.href = src;
        body.classList.remove('zoomed');
        this._viewerRotation = 0;
        img.style.transform = '';
        img.style.maxWidth = '';
        img.style.maxHeight = '';
        // View-once media must not leave the viewer: no download, reply, or
        // forward — just close + rotate (mirrors the Android MediaViewer).
        // Best-effort save prevention: block the right-click "Save image as…"
        // menu while a view-once item is open (browsers can't block shots).
        const isViewOnce = !!(msg && msg.viewOnce);
        const blockMenu = (e) => { e.preventDefault(); return false; };
        viewer.oncontextmenu = isViewOnce ? blockMenu : null;
        img.oncontextmenu = isViewOnce ? blockMenu : null;
        video.oncontextmenu = isViewOnce ? blockMenu : null;
        viewer.style.display = 'flex';
        download.style.visibility = isViewOnce ? 'hidden' : 'visible';
        document.getElementById('viewer-close').style.visibility = 'visible';
        document.getElementById('viewer-rotate').style.visibility = isVideo ? 'hidden' : 'visible';

        // Reply and forward both need a source message — forward routes
        // through the existing _showForwardPicker which is message-based.
        this._viewerMsg = msg || null;
        const showActions = (msg && msg.uuid && !isViewOnce) ? 'visible' : 'hidden';
        const replyBtn = document.getElementById('viewer-reply');
        const forwardBtn = document.getElementById('viewer-forward');
        if (replyBtn) replyBtn.style.visibility = showActions;
        if (forwardBtn) forwardBtn.style.visibility = showActions;
    }

    _rotateViewer() {
        this._viewerRotation = (this._viewerRotation || 0) + 90;
        const img = document.getElementById('viewer-img');
        const isSideways = (this._viewerRotation % 180) !== 0;
        // When rotated 90/270, swap constraints so wide images fit screen height
        if (isSideways) {
            const body = document.getElementById('viewer-body');
            const maxW = body.clientHeight + 'px';
            const maxH = body.clientWidth + 'px';
            img.style.maxWidth = maxW;
            img.style.maxHeight = maxH;
        } else {
            img.style.maxWidth = '';
            img.style.maxHeight = '';
        }
        if (document.getElementById('viewer-body').classList.contains('zoomed')) {
            this._updateViewerTransform();
        } else {
            img.style.transform = `rotate(${this._viewerRotation}deg)`;
        }
    }

    closeImageViewer() {
        const video = document.getElementById('viewer-video');
        // Don't revoke blob URL — it's shared with the chat message element
        video.pause();
        video.removeAttribute('src');
        video.style.display = 'none';
        const img = document.getElementById('viewer-img');
        img.src = '';
        img.style.display = 'block';
        img.style.transform = '';
        this._viewerRotation = 0;
        document.getElementById('viewer-download').style.visibility = 'hidden';
        document.getElementById('viewer-close').style.visibility = 'hidden';
        document.getElementById('viewer-rotate').style.visibility = 'hidden';
        const replyBtn = document.getElementById('viewer-reply');
        const forwardBtn = document.getElementById('viewer-forward');
        if (replyBtn) replyBtn.style.visibility = 'hidden';
        if (forwardBtn) forwardBtn.style.visibility = 'hidden';
        document.getElementById('image-viewer').style.display = 'none';
        this._viewerMsg = null;
    }

    _viewerReply() {
        const msg = this._viewerMsg;
        if (!msg) return;
        // Mirror the ctx-menu 'quote' branch so the reply preview behaves
        // identically whether opened from the message context menu or the
        // image viewer.
        const senderName = msg.senderName || (msg.status === 0 ? '' : 'You');
        let preview = '';
        if (msg.hasMedia && msg.mimeType) {
            if (msg.mimeType.startsWith('image/')) preview = '📷 ';
            else if (msg.mimeType.startsWith('video/')) preview = '🎥 ';
            else if (msg.mimeType.startsWith('audio/')) preview = '🎤 ';
            else if (msg.mimeType === 'application/pdf') preview = '📄 ';
            else preview = '📎 ';
        }
        let bodyText = msg.body || '';
        // A media message's body is its upload URL — show a friendly type label
        // ("PDF document") instead of the raw aesgcm://…/file.pdf URL. A real
        // caption (not a bare URL) is kept as-is.
        if (msg.hasMedia && /^(https?|aesgcm|oob):\/\/\S+$/i.test(bodyText.trim())) {
            bodyText = fileDescription(msg);
        }
        preview += bodyText.length > 80 ? bodyText.substring(0, 80) + '...' : bodyText;
        if (!preview.trim()) preview = 'Media';
        document.getElementById('reply-preview-name').textContent = senderName;
        document.getElementById('reply-preview-body').textContent = preview;
        document.getElementById('reply-preview').style.display = 'flex';
        this._replyTo = msg;
        if (this._updateSendMicBtn) this._updateSendMicBtn();
        this.closeImageViewer();
        document.querySelector('.compose-input')?.focus();
    }

    _viewerForward() {
        const msg = this._viewerMsg;
        if (!msg || !msg.uuid) return;
        // Reuse the message-based _showForwardPicker that the ctx-menu's
        // forward action also uses — it routes through
        // protocol.forwardMessage so attachments stay attachments
        // (encryption / sender / metadata preserved) instead of being
        // collapsed into a URL-as-text message.
        //
        // Keep the viewer open underneath the picker. After the forward
        // completes: single target → close viewer + jump to that chat;
        // multiple targets → keep viewer open and confirm via toast.
        // Cancelling the picker leaves the viewer as-is.
        this._showForwardPicker([msg], {
            onComplete: (forwarded) => {
                if (!forwarded || forwarded.length === 0) return;
                if (forwarded.length === 1) {
                    this.closeImageViewer();
                    const target = forwarded[0];
                    const conv = (this.state.conversations || [])
                            .find(c => c.uuid === target.convUuid);
                    if (conv) this.openConversation(conv);
                } else {
                    this._showToast(`Forwarded to ${forwarded.length} chats`);
                }
            }
        });
    }

    _toggleZoom(clickX, clickY) {
        const body = document.getElementById('viewer-body');
        const img = document.getElementById('viewer-img');
        const isZoomed = body.classList.toggle('zoomed');
        if (isZoomed) {
            this._zoomScale = 2.5;
            // Zoom toward click position
            const rect = img.getBoundingClientRect();
            const cx = rect.left + rect.width / 2;
            const cy = rect.top + rect.height / 2;
            const mx = (clickX || cx) - cx;
            const my = (clickY || cy) - cy;
            this._panX = -mx * (1 - 1 / 2.5);
            this._panY = -my * (1 - 1 / 2.5);
            this._updateViewerTransform();
        } else {
            this._zoomScale = 1;
            this._panX = 0;
            this._panY = 0;
            img.style.transform = this._viewerRotation ? `rotate(${this._viewerRotation}deg)` : '';
        }
    }

    _updateViewerTransform() {
        const img = document.getElementById('viewer-img');
        const rot = this._viewerRotation || 0;
        const s = this._zoomScale || 1;
        const tx = this._panX || 0;
        const ty = this._panY || 0;
        img.style.transform = `scale(${s}) translate(${tx}px, ${ty}px) rotate(${rot}deg)`;
    }

    // ===== NEW CHAT =====

    async showContactPicker() {
        if (!this.protocol) return;
        // Hide other panels, show picker in right panel
        document.getElementById('chat-view').style.display = 'none';
        document.getElementById('chat-empty').style.display = 'none';
        document.getElementById('contact-details').style.display = 'none';
        document.getElementById('contact-picker').style.display = 'flex';
        document.getElementById('contact-search').value = '';
        this._activePickerTab = 'contacts';
        document.querySelectorAll('.picker-tab').forEach(t => t.classList.remove('active'));
        document.querySelector('.picker-tab[data-tab="contacts"]')?.classList.add('active');
        document.getElementById('contact-search')?.focus();
        // Render whatever roster we already have (memory or disk cache)
        // instantly so the list is there on the first frame; only fall back to
        // a loading placeholder when the cache is cold. Then refresh from the
        // phone in the background and merge in any changes.
        const haveCache = (this._contacts && this._contacts.length)
                || (this._groups && this._groups.length);
        if (haveCache) {
            this._renderActiveTab();
        } else {
            this._renderPickerStatus('Loading…');
        }
        try {
            const data = await this.protocol.fetchContacts();
            const changed = this._applyContactsPayload(data);
            // Re-render unless the empty-payload guard kept the cache we're
            // already showing. When the cache was cold, render regardless so a
            // genuinely-empty roster shows its empty state instead of "Loading…".
            if (changed || !haveCache) this._renderActiveTab();
        } catch (err) {
            console.error('Failed to load contacts:', err);
            // Keep the cached list up if we have one; only the cold-cache case
            // has nothing to show, so surface the retry there.
            if (!haveCache) {
                this._renderPickerStatus('Failed to load contacts. Tap to retry.', () => {
                    this.showContactPicker();
                });
            }
        }
    }

    _renderPickerStatus(message, onClick) {
        const list = document.getElementById('contact-list');
        list.innerHTML = '';
        const el = document.createElement('div');
        el.className = 'picker-empty-state';
        el.textContent = message;
        if (onClick) {
            el.style.cursor = 'pointer';
            el.addEventListener('click', onClick);
        }
        list.appendChild(el);
    }

    hideContactPicker() {
        document.getElementById('contact-picker').style.display = 'none';
        if (this.state.currentConversation) {
            document.getElementById('chat-view').style.display = 'flex';
        } else {
            document.getElementById('chat-empty').style.display = 'flex';
        }
    }

    _renderActiveTab() {
        // Re-apply the active search query so an incoming presence /
        // contact-list update (which also routes through here) doesn't
        // wipe the user's filter mid-typing. Without this, typing "." in
        // the picker filtered correctly for a frame, then snapped back to
        // the full list as soon as the next presence push arrived.
        const q = document.getElementById('contact-search')?.value || '';
        this._filterContacts(q);
    }

    _filterContacts(query) {
        let items = this._activePickerTab === 'groups' ? this._groups : this._contacts;
        if (!items) return;
        if (this._hideOffline && this._activePickerTab === 'contacts') {
            items = items.filter(c => c.online);
        }
        // Match display name + JID local part (before '@') + domain
        // (after '@'). bareJid form so groups don't include a resource.
        const q = (query || '').toLowerCase();
        const filtered = q
            ? items.filter(c => {
                const name = (c.name || '').toLowerCase();
                const jid = (c.jid || '').toLowerCase();
                const at = jid.indexOf('@');
                const local = at >= 0 ? jid.substring(0, at) : jid;
                const domain = at >= 0 ? jid.substring(at + 1) : '';
                return name.includes(q)
                        || local.includes(q)
                        || (domain && domain.includes(q));
            })
            : items;
        this._renderContacts(filtered);
    }

    _renderContacts(contacts) {
        const list = document.getElementById('contact-list');
        list.innerHTML = '';
        if (!contacts || contacts.length === 0) {
            const empty = this._activePickerTab === 'groups'
                ? 'No bookmarked group chats'
                : (this._hideOffline ? 'No online contacts' : 'No contacts');
            this._renderPickerStatus(empty);
            return;
        }
        const sorted = [...contacts].sort((a, b) =>
            (a.name || a.jid).localeCompare(b.name || b.jid));
        for (const c of sorted) {
            const el = document.createElement('div');
            el.className = 'contact-item';

            const avatar = document.createElement('div');
            avatar.className = 'avatar';
            this._paintAvatar(avatar, c, c.name || c.jid,
                    c.isGroup ? (c.name || c.jid) : (c.jid || c.name));
            const avatarWrap = wrapAvatarWithPresenceDot(avatar, c.online, c.isGroup, c.presence);

            const info = document.createElement('div');
            info.className = 'contact-item-info';
            const name = document.createElement('div');
            name.className = 'contact-item-name';
            name.style.display = 'flex';
            name.style.alignItems = 'baseline';
            name.style.gap = '8px';
            const nameText = document.createElement('span');
            nameText.style.cssText = 'flex:1 1 auto;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;';
            // LTR mark keeps RTL (e.g. Arabic) names left-aligned.
            nameText.textContent = '‎' + (c.name || c.jid);
            name.appendChild(nameText);
            // Owning account floated to the right of the name (user-part when
            // unambiguous, else full JID) coloured per XEP-0392, when 2+
            // accounts are enabled (matches Android).
            const acctLabel = this._accountLabel(c.account);
            if (c.account && acctLabel && this._enabledAccountCount() > 1) {
                const acc = document.createElement('span');
                acc.textContent = acctLabel;
                acc.style.cssText = 'flex:0 0 auto;font-size:12px;font-weight:600;white-space:nowrap;';
                acc.style.color = avatarColor(c.account);
                name.appendChild(acc);
            }
            const jid = document.createElement('div');
            jid.className = 'contact-item-jid';
            jid.textContent = c.jid || '';
            info.appendChild(name);
            info.appendChild(jid);

            el.appendChild(avatarWrap);
            el.appendChild(info);
            el.addEventListener('click', () => this._startNewChat(c));
            el.addEventListener('contextmenu', (e) => {
                e.preventDefault();
                this._showPickerContextMenu(e, c);
            });
            list.appendChild(el);
        }
    }

    _showPickerAddMenu(e) {
        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';

        // Order matches Android: Add contact, Create private group, Join public channel, Create public channel
        menu.appendChild(this._ctxItem(
            '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>',
            'Add contact',
            () => this._showJidDialog('Add contact', 'Jabber ID', 'user@example.com', 'Add', false)
        ));

        menu.appendChild(this._ctxItem(
            '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5z"/></svg>',
            'Create private group chat',
            () => this._showCreatePrivateGroupDialog()
        ));

        menu.appendChild(this._ctxItem(
            '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2z"/></svg>',
            'Join public channel',
            () => this._showJidDialog('Join public channel', 'Channel JID', 'room@conference.example.com', 'Join', true)
        ));

        menu.appendChild(this._ctxItem(
            '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"/></svg>',
            'Create public channel',
            () => this._showCreatePublicChannelDialog()
        ));

        const btn = document.getElementById('picker-add-btn');
        const rect = btn.getBoundingClientRect();
        menu.style.right = (window.innerWidth - rect.right) + 'px';
        menu.style.bottom = (window.innerHeight - rect.top + 4) + 'px';
        menu.style.left = 'auto';
        menu.style.top = 'auto';
        document.body.appendChild(menu);
        const close = (ev) => {
            if (!menu.contains(ev.target) && ev.target !== btn) {
                menu.remove(); document.removeEventListener('click', close);
            }
        };
        setTimeout(() => document.addEventListener('click', close), 10);
    }

    /** Trust-keys approval dialog — surfaced when the server returns
     *  `trustKeysNeeded` from a send/forward/file action. Mirrors Android's
     *  TrustKeysActivity: own undecided keys + per-target undecided keys
     *  with checkboxes, plus a fetching-status line for pending key fetches.
     *
     *  Resolves to `true` when the user clicks Save (and the approval
     *  round-trip succeeded), `false` on Cancel / overlay-click.
     */
    async _showTrustKeysDialog(needed) {
        return new Promise((resolve) => {
            document.querySelector('.clear-dialog-overlay')?.remove();
            const overlay = document.createElement('div');
            overlay.className = 'clear-dialog-overlay';
            const dialog = document.createElement('div');
            dialog.className = 'clear-dialog';
            // Wider than the default 400px so the 8-char fingerprint chunks
            // fit on two roomy rows next to the trust toggle without
            // crowding. Caps at 92vw on narrow screens.
            dialog.style.maxWidth = 'min(560px, 92vw)';
            dialog.style.width = '100%';
            dialog.style.maxHeight = '80vh';
            dialog.style.display = 'flex';
            dialog.style.flexDirection = 'column';

            const title = document.createElement('h3');
            title.textContent = 'Verify keys';
            dialog.appendChild(title);

            const subtitle = document.createElement('div');
            subtitle.style.fontSize = '13px';
            subtitle.style.color = 'var(--on-surface-variant)';
            subtitle.style.marginBottom = '12px';
            subtitle.textContent =
                'Approve at least one device key per recipient before sending. Otherwise the message can’t be decrypted.';
            dialog.appendChild(subtitle);

            // Selection state — keyed copies of the server payload, mutated
            // by the row checkboxes. Sent verbatim to trustKeysApprove.
            const ownKeys = {};
            for (const fp of (needed.ownFingerprints || [])) ownKeys[fp] = false;
            const foreignKeys = {};
            for (const t of (needed.targets || [])) {
                foreignKeys[t.jid] = {};
                for (const fp of (t.undecided || [])) foreignKeys[t.jid][fp] = false;
            }

            const scroll = document.createElement('div');
            scroll.style.overflowY = 'auto';
            scroll.style.flex = '1';
            scroll.style.minHeight = '0';
            dialog.appendChild(scroll);

            const fetching = document.createElement('div');
            fetching.className = 'trust-keys-fetching';
            fetching.style.display = 'none';
            scroll.appendChild(fetching);

            // Build a fingerprint + toggle row using the same DOM shape and
            // CSS classes as the contact-details panel, so the fingerprint
            // splits into 4-column 8-char chunks and the trust toggle is the
            // same sliding-pill switch.
            const buildFpRow = (fp, onChange, prechecked) => {
                const raw = fp.startsWith('05') ? fp.substring(2) : fp;
                const chunks = raw.match(/.{1,8}/g) || [];
                const row = document.createElement('div');
                row.className = 'details-fp-row';

                const textDiv = document.createElement('div');
                textDiv.style.flex = '1';
                const fpText = document.createElement('div');
                fpText.className = 'details-fp-text';
                for (const chunk of chunks) {
                    const span = document.createElement('span');
                    span.textContent = chunk;
                    fpText.appendChild(span);
                }
                textDiv.appendChild(fpText);

                const toggle = document.createElement('button');
                toggle.className = 'details-fp-toggle ' + (prechecked ? 'on' : 'off');
                toggle.title = prechecked ? 'Trusted' : 'Untrusted';
                toggle.addEventListener('click', (e) => {
                    e.stopPropagation();
                    const next = !toggle.classList.contains('on');
                    toggle.className = 'details-fp-toggle ' + (next ? 'on' : 'off');
                    toggle.title = next ? 'Trusted' : 'Untrusted';
                    onChange(next);
                });

                row.appendChild(textDiv);
                row.appendChild(toggle);
                return { row, toggle };
            };

            const updateSaveButton = () => {
                // Save is enabled only when every target with no trusted
                // keys has at least one checkbox ticked. Mirrors Android's
                // TrustKeysActivity.lockOrUnlockAsNeeded.
                let canSave = true;
                for (const t of (needed.targets || [])) {
                    if (t.trustedCount > 0) continue;
                    const fps = foreignKeys[t.jid] || {};
                    if (!Object.values(fps).some(v => v === true)) {
                        canSave = false;
                        break;
                    }
                }
                saveBtn.disabled = !canSave;
                saveBtn.style.opacity = canSave ? '1' : '0.4';
                saveBtn.style.cursor = canSave ? 'pointer' : 'not-allowed';
            };

            // Returns true when the dialog auto-resolved (caller should bail
            // out — DOM is already torn down by cleanup()).
            const renderSections = () => {
                // Clear all sections except the fetching banner (kept on top).
                while (scroll.lastChild && scroll.lastChild !== fetching) {
                    scroll.removeChild(scroll.lastChild);
                }
                // Own keys
                const hasOwn = (needed.ownFingerprints || []).length > 0;
                if (hasOwn) {
                    const section = document.createElement('div');
                    section.className = 'trust-keys-section';
                    const h = document.createElement('div');
                    h.className = 'trust-keys-section-label';
                    h.textContent = 'Your other devices';
                    section.appendChild(h);
                    for (const fp of needed.ownFingerprints) {
                        const { row } = buildFpRow(
                                fp,
                                (checked) => { ownKeys[fp] = checked; updateSaveButton(); },
                                ownKeys[fp]);
                        section.appendChild(row);
                    }
                    scroll.appendChild(section);
                }
                // Per-contact cards. Mirrors TrustKeysActivity.reloadFingerprints
                // pruning (lines 386-396): a target with no undecided keys and
                // at least one trusted key is BTBV's job done — skip the card
                // entirely instead of showing a "No undecided keys." stub.
                let renderedTargetCards = 0;
                for (const t of (needed.targets || [])) {
                    const undecidedLen = (t.undecided || []).length;
                    if (undecidedLen === 0 && !t.noTrustedKeys) {
                        continue;
                    }
                    const card = document.createElement('div');
                    card.className = 'trust-keys-card';
                    if (t.noTrustedKeys) card.classList.add('no-trusted');
                    const h = document.createElement('div');
                    h.className = 'trust-keys-card-title';
                    h.textContent = t.name || t.jid;
                    card.appendChild(h);
                    const sub = document.createElement('div');
                    sub.className = 'trust-keys-card-jid';
                    sub.textContent = t.jid;
                    card.appendChild(sub);
                    if (undecidedLen === 0) {
                        const empty = document.createElement('div');
                        empty.className = 'trust-keys-card-empty';
                        empty.textContent = needed.hasPendingFetches
                                ? 'Fetching keys…'
                                : 'No keys available — message can’t be sent.';
                        card.appendChild(empty);
                    } else {
                        for (const fp of t.undecided) {
                            const { row } = buildFpRow(
                                    fp,
                                    (checked) => {
                                        foreignKeys[t.jid][fp] = checked;
                                        updateSaveButton();
                                    },
                                    foreignKeys[t.jid][fp]);
                            card.appendChild(row);
                        }
                    }
                    scroll.appendChild(card);
                    renderedTargetCards++;
                }
                // Auto-close: if nothing's left for the user to act on AND
                // there's no pending fetch keeping the dialog alive, resolve
                // true straight away — same as Android's onBackendConnected
                // / onKeyStatusUpdated finishOk(false) path.
                if (!hasOwn && renderedTargetCards === 0 && !needed.hasPendingFetches) {
                    cleanup();
                    resolve(true);
                    return true;
                }
                return false;
            };

            const updateFetchingBanner = () => {
                if (needed.hasPendingFetches) {
                    fetching.style.display = 'block';
                    fetching.textContent = `Fetching keys… (${countdown}s)`;
                } else {
                    fetching.style.display = 'none';
                }
            };

            // Buttons
            const btnRow = document.createElement('div');
            btnRow.className = 'clear-dialog-buttons';
            const cancelBtn = document.createElement('button');
            cancelBtn.className = 'clear-dialog-btn';
            cancelBtn.textContent = 'Cancel';
            const saveBtn = document.createElement('button');
            saveBtn.className = 'clear-dialog-btn confirm';
            saveBtn.textContent = 'Save';
            btnRow.appendChild(cancelBtn);
            btnRow.appendChild(saveBtn);
            dialog.appendChild(btnRow);

            // Cleanup wiring
            let pollTimer = null;
            let countdownTimer = null;
            let countdown = 15;
            const cleanup = () => {
                if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
                if (countdownTimer) { clearInterval(countdownTimer); countdownTimer = null; }
                window.removeEventListener('companion-fingerprint-changed', onFpChanged);
                overlay.remove();
            };
            const onFpChanged = () => {
                // Parallel-device approval invalidates this dialog's cached
                // state — refresh from the server so already-trusted keys
                // disappear from the list.
                this.protocol.trustKeysQuery(needed.conversation).then(r => {
                    if (r && r.trustKeysNeeded) {
                        Object.assign(needed, r.trustKeysNeeded);
                        if (renderSections()) return;
                        updateFetchingBanner();
                        updateSaveButton();
                    } else if (r && r.ok) {
                        // Gate cleared — auto-resolve true and let the caller retry the send.
                        cleanup();
                        resolve(true);
                    }
                }).catch(() => {});
            };
            window.addEventListener('companion-fingerprint-changed', onFpChanged);

            // Click handlers
            cancelBtn.addEventListener('click', () => { cleanup(); resolve(false); });
            saveBtn.addEventListener('click', async () => {
                if (saveBtn.disabled) return;
                saveBtn.disabled = true;
                saveBtn.textContent = 'Saving…';
                try {
                    const r = await this.protocol.trustKeysApprove(
                            needed.conversation, ownKeys, foreignKeys);
                    if (r && r.ok) {
                        cleanup();
                        resolve(true);
                    } else {
                        saveBtn.disabled = false;
                        saveBtn.textContent = 'Save';
                    }
                } catch (e) {
                    console.warn('trustKeysApprove failed:', e);
                    saveBtn.disabled = false;
                    saveBtn.textContent = 'Save';
                }
            });
            overlay.addEventListener('click', (e) => {
                if (e.target === overlay) { cleanup(); resolve(false); }
            });

            // Countdown banner: only meaningful while there are pending key
            // fetches. The actual trustKeysQuery poll runs unconditionally
            // below so BTBV / parallel-device approvals trigger auto-close
            // even when the dialog opened in a clean state.
            if (needed.hasPendingFetches) {
                countdownTimer = setInterval(() => {
                    countdown = Math.max(0, countdown - 1);
                    updateFetchingBanner();
                    if (countdown <= 0 && countdownTimer) {
                        clearInterval(countdownTimer);
                        countdownTimer = null;
                    }
                }, 1000);
            }
            pollTimer = setInterval(async () => {
                try {
                    const r = await this.protocol.trustKeysQuery(needed.conversation);
                    if (r && r.trustKeysNeeded) {
                        Object.assign(needed, r.trustKeysNeeded);
                        // renderSections returns true if it auto-resolved —
                        // bail out so we don't keep updating banner/button on
                        // a torn-down dialog.
                        if (renderSections()) return;
                        updateFetchingBanner();
                        updateSaveButton();
                        if (!needed.hasPendingFetches && countdownTimer) {
                            clearInterval(countdownTimer);
                            countdownTimer = null;
                        }
                    } else if (r && r.ok) {
                        cleanup();
                        resolve(true);
                    }
                } catch {}
            }, 1500);

            // First render also runs the auto-close check — if the server
            // already covered everything (BTBV cleared all undecided + the
            // server-side reloadFingerprints-style auto-accept absorbed the
            // unaccepted blocker) the dialog never even appears on screen.
            if (renderSections()) return;
            updateFetchingBanner();
            updateSaveButton();
            overlay.appendChild(dialog);
            document.body.appendChild(overlay);
        });
    }

    /**
     * MTM cert-trust prompt mirrored from the phone. {@code message} is
     * the same human-readable chain summary the on-device MemorizingActivity
     * shows. Whichever side (this dialog or the phone activity) responds
     * first wins — the other side's later response on the same decisionId
     * is harmlessly dropped by MTM's stale-id guard.
     *
     * Choice values mirror entities/MTMDecision.java:
     *   1 = ABORT (Cancel), 2 = ONCE (Allow once), 3 = ALWAYS (Allow always).
     */
    _showCertApprovalDialog(decisionId, message) {
        if (typeof decisionId !== 'number' || decisionId < 0) return;
        // Don't stack: an earlier prompt (e.g. from a prior failed
        // attempt) gets cancelled when a fresh one arrives.
        const existing = document.querySelector('.cert-approval-overlay');
        if (existing) existing.remove();

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay cert-approval-overlay';
        // Stamp the overlay with the decision id so a later certApprovalDismiss
        // push can target this exact prompt — guards against closing a fresh
        // prompt that arrived after a stale dismiss event.
        overlay.dataset.decisionId = String(decisionId);
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = 'min(520px, 92vw)';

        const title = document.createElement('h3');
        title.textContent = 'Accept certificate?';
        dialog.appendChild(title);

        const subtitle = document.createElement('div');
        subtitle.style.fontSize = '13px';
        subtitle.style.color = 'var(--on-surface-variant)';
        subtitle.style.marginBottom = '8px';
        subtitle.textContent =
            'The phone could not verify this server. Review the certificate before allowing.';
        dialog.appendChild(subtitle);

        const body = document.createElement('pre');
        body.textContent = message;
        body.style.cssText =
            'white-space:pre-wrap;word-break:break-all;font-family:monospace;font-size:12px;'
            + 'background:var(--surface-variant);color:var(--on-surface);padding:10px;'
            + 'border-radius:8px;max-height:280px;overflow:auto;margin:0 0 12px 0;';
        dialog.appendChild(body);

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';

        let decided = false;
        const respond = (choice) => {
            if (decided) return;
            decided = true;
            try { this.protocol?.sendCertDecision(decisionId, choice); } catch {}
            overlay.remove();
        };

        const cancel = document.createElement('button');
        cancel.className = 'clear-dialog-btn';
        cancel.textContent = 'Cancel';
        cancel.onclick = () => respond(1);

        const once = document.createElement('button');
        once.className = 'clear-dialog-btn';
        once.textContent = 'Allow once';
        once.onclick = () => respond(2);

        const always = document.createElement('button');
        always.className = 'clear-dialog-btn confirm';
        always.style.background = 'var(--primary)';
        always.textContent = 'Allow always';
        always.onclick = () => respond(3);

        buttons.appendChild(cancel);
        buttons.appendChild(once);
        buttons.appendChild(always);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
    }

    /** Show the captcha image + an OCR input. OK → submitCaptcha(id, answer)
     *  resumes registration on the phone; Cancel → cancelCaptcha(id) aborts.
     *  Mirrors the EditAccountActivity captcha dialog so the web works for
     *  accounts whose registration challenge appears while the phone UI isn't
     *  open. */
    _showCaptchaDialog(captchaId, imageBase64, account) {
        if (!captchaId || !imageBase64) return;
        document.querySelector('.captcha-overlay')?.remove();

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay captcha-overlay';
        overlay.dataset.captchaId = captchaId;
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = 'min(420px, 92vw)';

        const title = document.createElement('h3');
        title.textContent = 'Captcha required';
        dialog.appendChild(title);

        if (account) {
            const subtitle = document.createElement('div');
            subtitle.style.fontSize = '13px';
            subtitle.style.color = 'var(--on-surface-variant)';
            subtitle.style.marginBottom = '8px';
            subtitle.textContent = account;
            dialog.appendChild(subtitle);
        }

        const img = document.createElement('img');
        img.src = 'data:image/png;base64,' + imageBase64;
        img.alt = 'Captcha';
        img.style.cssText = 'display:block;margin:0 auto 12px;max-width:100%;'
                + 'border-radius:8px;background:white;';
        dialog.appendChild(img);

        const input = document.createElement('input');
        input.type = 'text';
        input.autocomplete = 'off';
        input.spellcheck = false;
        input.placeholder = 'Enter the text from the image';
        input.style.cssText = 'display:block;width:100%;box-sizing:border-box;padding:8px 12px;'
                + 'margin-bottom:12px;border:1px solid var(--outline);border-radius:8px;'
                + 'background:transparent;color:var(--on-surface);font-family:inherit;outline:none;';
        dialog.appendChild(input);

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';

        let decided = false;
        const close = () => { if (!decided) { decided = true; overlay.remove(); } };

        const cancel = document.createElement('button');
        cancel.className = 'clear-dialog-btn';
        cancel.textContent = 'Cancel';
        cancel.onclick = () => {
            if (decided) return;
            decided = true;
            try { this.protocol?.cancelCaptcha(captchaId); } catch {}
            overlay.remove();
        };

        const ok = document.createElement('button');
        ok.className = 'clear-dialog-btn confirm';
        ok.style.background = 'var(--primary)';
        ok.textContent = 'Submit';
        const submit = () => {
            if (decided) return;
            const answer = input.value.trim();
            if (!answer) { input.focus(); return; }
            decided = true;
            try { this.protocol?.submitCaptcha(captchaId, answer); } catch {}
            overlay.remove();
        };
        ok.onclick = submit;
        input.onkeydown = (e) => {
            if (e.key === 'Enter') { e.preventDefault(); submit(); }
            else if (e.key === 'Escape') { cancel.click(); }
        };

        buttons.appendChild(cancel);
        buttons.appendChild(ok);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
        setTimeout(() => input.focus(), 0);
    }

    /** Close the cert-approval prompt when the trust manager tells us the
     *  decision was resolved elsewhere (phone dialog or another connected
     *  companion). Only removes the overlay if its decisionId matches —
     *  prevents a stale dismiss from killing a freshly-shown prompt for
     *  a different connection. */
    _dismissCertApprovalDialog(decisionId) {
        if (typeof decisionId !== 'number') return;
        const overlay = document.querySelector('.cert-approval-overlay');
        if (overlay && overlay.dataset.decisionId === String(decisionId)) {
            overlay.remove();
        }
    }

    _showJidDialog(title, inputLabel, placeholder, actionLabel, isMuc) {
        document.querySelector('.clear-dialog-overlay')?.remove();

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        const titleEl = document.createElement('h3');
        titleEl.textContent = title;
        dialog.appendChild(titleEl);

        // Account selector
        const accounts = [...new Set(
            (this.state.conversations || []).map(c => c.account).filter(Boolean)
        )];
        let selectedAccount = accounts[0] || '';

        const accLabel = document.createElement('label');
        accLabel.textContent = 'Account';
        accLabel.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        dialog.appendChild(accLabel);

        const select = document.createElement('select');
        select.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:12px;font-size:14px;background:var(--surface);color:var(--on-surface);';
        for (const acc of accounts) {
            const opt = document.createElement('option');
            opt.value = acc;
            opt.textContent = acc;
            select.appendChild(opt);
        }
        select.addEventListener('change', () => { selectedAccount = select.value; });
        dialog.appendChild(select);

        // Input field
        const fieldLabel = document.createElement('label');
        fieldLabel.textContent = inputLabel;
        fieldLabel.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        dialog.appendChild(fieldLabel);

        const input = document.createElement('input');
        input.type = 'text';
        input.placeholder = placeholder;
        input.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:16px;font-size:14px;background:var(--surface);color:var(--on-surface);box-sizing:border-box;';
        dialog.appendChild(input);

        // Buttons
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';

        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());

        const confirmBtn = document.createElement('button');
        confirmBtn.className = 'clear-dialog-btn confirm';
        confirmBtn.style.background = 'var(--primary)';
        confirmBtn.textContent = actionLabel;
        confirmBtn.addEventListener('click', async () => {
            const jid = input.value.trim();
            if (!jid) return;
            overlay.remove();
            try {
                const result = await this.protocol.startNewChat(jid, selectedAccount, isMuc, !isMuc);
                if (result.ok) {
                    this.hideContactPicker();
                    this.openConversation({
                        uuid: result.uuid, name: result.name || jid,
                        jid: result.jid || jid, account: selectedAccount,
                        mode: isMuc ? 1 : 0, encryption: result.encryption || 0, unread: 0
                    });
                    this.loadConversations();
                }
            } catch (err) {
                console.error('Failed:', err);
            }
        });

        input.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') confirmBtn.click();
        });

        buttons.appendChild(cancelBtn);
        buttons.appendChild(confirmBtn);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
        input.focus();
    }

    async _showCreatePrivateGroupDialog() {
        document.querySelector('.clear-dialog-overlay')?.remove();

        // Fetch contacts first
        let contacts = [];
        try {
            const data = await this.protocol.fetchContacts();
            contacts = (data.contacts || []).sort((a, b) => (a.name || a.jid).localeCompare(b.name || b.jid));
        } catch {}

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxHeight = '80vh';
        dialog.style.display = 'flex';
        dialog.style.flexDirection = 'column';

        dialog.appendChild(Object.assign(document.createElement('h3'), { textContent: 'Create private group chat' }));

        // Account selector
        const accounts = [...new Set((this.state.conversations || []).map(c => c.account).filter(Boolean))];
        let selectedAccount = accounts[0] || '';
        const select = this._createAccountSelect(accounts, v => { selectedAccount = v; });
        dialog.appendChild(select);

        // Group name
        const nameLabel = Object.assign(document.createElement('label'), { textContent: 'Group chat name (optional)' });
        nameLabel.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        dialog.appendChild(nameLabel);
        const nameInput = document.createElement('input');
        nameInput.type = 'text';
        nameInput.placeholder = 'My Group';
        nameInput.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:12px;font-size:14px;background:var(--surface);color:var(--on-surface);box-sizing:border-box;';
        dialog.appendChild(nameInput);

        // Participants — contact picker with checkboxes
        const partLabel = Object.assign(document.createElement('label'), { textContent: 'Choose participants' });
        partLabel.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        dialog.appendChild(partLabel);

        // Search
        const searchInput = document.createElement('input');
        searchInput.type = 'text';
        searchInput.placeholder = 'Search contacts...';
        searchInput.style.cssText = 'width:100%;padding:8px 10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:8px;font-size:13px;background:var(--surface);color:var(--on-surface);box-sizing:border-box;';
        dialog.appendChild(searchInput);

        const selected = new Set();
        const listWrap = document.createElement('div');
        listWrap.style.cssText = 'flex:1;overflow-y:auto;max-height:250px;margin-bottom:12px;';

        const renderList = (filter) => {
            listWrap.innerHTML = '';
            const filtered = filter
                ? contacts.filter(c => (c.name || c.jid).toLowerCase().includes(filter.toLowerCase()))
                : contacts;
            for (const c of filtered) {
                const row = document.createElement('div');
                const isSelected = selected.has(c.jid);
                row.style.cssText = 'display:flex;align-items:center;gap:10px;padding:8px 8px;cursor:pointer;border-radius:8px;'
                    + (isSelected ? 'background:var(--primary);color:#fff;' : '');
                row.title = c.jid;
                row.addEventListener('click', () => {
                    if (selected.has(c.jid)) selected.delete(c.jid);
                    else selected.add(c.jid);
                    countEl.textContent = selected.size > 0 ? `${selected.size} selected` : '';
                    renderList(searchInput.value);
                });
                const av = document.createElement('div');
                av.style.cssText = 'width:32px;height:32px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:#fff;font-weight:600;font-size:14px;flex-shrink:0;';
                const name = c.name || c.jid;
                this._paintAvatar(av, c, name, name);
                const nameEl = document.createElement('span');
                nameEl.textContent = name;
                nameEl.style.cssText = 'flex:1;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;';
                row.appendChild(av);
                row.appendChild(nameEl);
                listWrap.appendChild(row);
            }
        };
        searchInput.addEventListener('input', () => renderList(searchInput.value));
        renderList('');
        dialog.appendChild(listWrap);

        const countEl = document.createElement('div');
        countEl.style.cssText = 'font-size:12px;color:var(--primary);margin-bottom:8px;';
        dialog.appendChild(countEl);

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancelBtn = Object.assign(document.createElement('button'), { textContent: 'Cancel', className: 'clear-dialog-btn' });
        cancelBtn.addEventListener('click', () => overlay.remove());
        const createBtn = Object.assign(document.createElement('button'), { textContent: 'Create', className: 'clear-dialog-btn confirm' });
        createBtn.style.background = 'var(--primary)';
        createBtn.addEventListener('click', async () => {
            const participants = [...selected];
            if (participants.length === 0) {
                partLabel.style.color = 'var(--error)';
                partLabel.textContent = 'Choose participants (required)';
                return;
            }
            overlay.remove();
            try {
                const result = await this.protocol.createPrivateGroup(selectedAccount, nameInput.value.trim(), participants);
                if (result?.ok) {
                    this.hideContactPicker();
                    this.openConversation({ uuid: result.uuid, name: result.name, jid: result.jid, account: selectedAccount, mode: 1, unread: 0 });
                    this.loadConversations();
                }
            } catch (err) { console.error('Failed to create group:', err); }
        });
        buttons.appendChild(cancelBtn);
        buttons.appendChild(createBtn);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
        nameInput.focus();
    }

    _showCreatePublicChannelDialog() {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        dialog.appendChild(Object.assign(document.createElement('h3'), { textContent: 'Create public channel' }));

        // Account selector
        const accounts = [...new Set((this.state.conversations || []).map(c => c.account).filter(Boolean))];
        let selectedAccount = accounts[0] || '';
        const select = this._createAccountSelect(accounts, v => { selectedAccount = v; });
        dialog.appendChild(select);

        // Channel name
        const nameLabel = Object.assign(document.createElement('label'), { textContent: 'Channel name' });
        nameLabel.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        dialog.appendChild(nameLabel);
        const nameInput = document.createElement('input');
        nameInput.type = 'text';
        nameInput.placeholder = 'My Channel';
        nameInput.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:12px;font-size:14px;background:var(--surface);color:var(--on-surface);box-sizing:border-box;';
        dialog.appendChild(nameInput);

        // Auto-generated JID
        const jidLabel = Object.assign(document.createElement('label'), { textContent: 'XMPP Address' });
        jidLabel.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        dialog.appendChild(jidLabel);
        const jidInput = document.createElement('input');
        jidInput.type = 'text';
        jidInput.placeholder = 'channel@conference.example.com';
        jidInput.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:16px;font-size:14px;background:var(--surface);color:var(--on-surface);box-sizing:border-box;';
        dialog.appendChild(jidInput);

        // Auto-generate JID from name
        nameInput.addEventListener('input', () => {
            const name = nameInput.value.trim();
            if (!name) { jidInput.value = ''; return; }
            // Clean name: remove forbidden chars, replace spaces with hyphens
            const local = name.toLowerCase().replace(/["&'/:;<>@]/g, '').replace(/\s+/g, '-');
            // Get MUC service domain from account
            const domain = selectedAccount.split('@')[1] || 'example.com';
            jidInput.value = local + '@conference.' + domain;
        });

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancelBtn = Object.assign(document.createElement('button'), { textContent: 'Cancel', className: 'clear-dialog-btn' });
        cancelBtn.addEventListener('click', () => overlay.remove());
        const createBtn = Object.assign(document.createElement('button'), { textContent: 'Create', className: 'clear-dialog-btn confirm' });
        createBtn.style.background = 'var(--primary)';
        createBtn.addEventListener('click', async () => {
            const name = nameInput.value.trim();
            const jid = jidInput.value.trim();
            if (!name || !jid) return;
            overlay.remove();
            try {
                const result = await this.protocol.createPublicChannel(selectedAccount, name, jid);
                if (result?.ok) {
                    this.hideContactPicker();
                    this.openConversation({ uuid: result.uuid, name: result.name || name, jid: result.jid || jid, account: selectedAccount, mode: 1, unread: 0 });
                    this.loadConversations();
                }
            } catch (err) { console.error('Failed to create channel:', err); }
        });
        buttons.appendChild(cancelBtn);
        buttons.appendChild(createBtn);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
        nameInput.focus();
    }

    _createAccountSelect(accounts, onChange) {
        const wrap = document.createElement('div');
        wrap.style.marginBottom = '12px';
        const label = Object.assign(document.createElement('label'), { textContent: 'Account' });
        label.style.cssText = 'font-size:12px;color:var(--on-surface-variant);margin-bottom:4px;display:block;';
        wrap.appendChild(label);
        const select = document.createElement('select');
        select.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;font-size:14px;background:var(--surface);color:var(--on-surface);';
        for (const acc of accounts) {
            const opt = document.createElement('option');
            opt.value = acc;
            opt.textContent = acc;
            select.appendChild(opt);
        }
        select.addEventListener('change', () => onChange(select.value));
        wrap.appendChild(select);
        return wrap;
    }

    _showPickerContextMenu(e, contact) {
        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        const isGroup = this._activePickerTab === 'groups';

        if (!isGroup) {
            // Contact context menu
            // Show QR Code
            menu.appendChild(this._ctxItem(
                '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M3 11h8V3H3v8zm2-6h4v4H5V5zM3 21h8v-8H3v8zm2-6h4v4H5v-4zM13 3v8h8V3h-8zm6 6h-4V5h4v4z"/></svg>',
                'Show QR Code',
                () => {
                    this._detailsInfo = { jid: contact.jid, name: contact.name };
                    this._showContactQrCode();
                }
            ));
            // Block contact
            menu.appendChild(this._ctxItem(
                '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm5 11H7v-2h10v2z"/></svg>',
                'Block contact',
                () => {
                    const conv = (this.state.conversations || []).find(c => c.jid === contact.jid);
                    if (!conv) return;
                    this._showBlockContactDialog(conv, {
                        isStranger: false,
                        hasSpamReporting: !!conv.hasSpamReporting,
                    });
                },
                'delete'
            ));
            // Delete contact
            menu.appendChild(this._ctxItem(
                '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/></svg>',
                'Delete from roster',
                () => {
                    this._confirm(`Remove ${contact.name || contact.jid} from your contacts?`, () => {
                        const conv = (this.state.conversations || []).find(c => c.jid === contact.jid);
                        if (conv) this.protocol.deleteContact(conv.uuid);
                        // Optimistically drop from the picker's cache and re-render
                        // so the row disappears without needing a close/reopen.
                        if (this._contacts) {
                            this._contacts = this._contacts.filter(c =>
                                !(c.jid === contact.jid && c.account === contact.account));
                            try { this.cache.storeContacts(this._contacts, this._groups); } catch {}
                            this._renderActiveTab();
                        }
                    }, 'var(--error-text)');
                },
                'delete'
            ));
        } else {
            // Group context menu
            menu.appendChild(this._ctxItem(
                '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/></svg>',
                'Delete bookmark',
                () => {
                    this._confirm(`Remove bookmark for ${contact.name || contact.jid}?`, () => {
                        this.protocol.deleteBookmark(contact.jid, contact.account);
                        // Optimistically drop from the picker's groups cache and
                        // re-render in place — calling showContactPicker() would
                        // reset _activePickerTab back to 'contacts' and lose the
                        // user's position on the Group Chats tab.
                        if (this._groups) {
                            this._groups = this._groups.filter(g =>
                                !(g.jid === contact.jid && g.account === contact.account));
                            try { this.cache.storeContacts(this._contacts, this._groups); } catch {}
                            this._renderActiveTab();
                        }
                    }, 'var(--error-text)');
                },
                'delete'
            ));
        }

        document.body.appendChild(menu);
        this._positionContextMenu(menu, e);
        this._closeMenuOnOutsideClick(menu, () => menu.remove());
    }

    // Position a context menu at the cursor while keeping it fully on-screen:
    // opened low or near the right edge it would otherwise run off the viewport
    // (e.g. items unreachable below the fold in the side list). The menu must
    // already be in the DOM so we can measure it.
    // Wire "click outside the menu dismisses it" for a right-click context menu.
    // The dismissing click is SWALLOWED (capture-phase + stopPropagation), so it
    // only closes the menu and does not also trigger whatever sits under the
    // pointer (a conversation row, a bubble, a link…). Clicks inside the menu are
    // left untouched so the item handlers still fire. onClose runs the menu's own
    // teardown (remove / hide / unhighlight).
    _closeMenuOnOutsideClick(menu, onClose) {
        const handler = (ev) => {
            if (menu.contains(ev.target)) return;
            ev.preventDefault();
            ev.stopPropagation();
            document.removeEventListener('click', handler, true);
            onClose();
        };
        setTimeout(() => document.addEventListener('click', handler, true), 10);
    }

    _positionContextMenu(menu, e) {
        const rect = menu.getBoundingClientRect();
        const margin = 8;
        let left = e.clientX;
        let top = e.clientY;
        if (left + rect.width > window.innerWidth - margin) left = window.innerWidth - rect.width - margin;
        if (top + rect.height > window.innerHeight - margin) top = e.clientY - rect.height;
        if (left < margin) left = margin;
        if (top < margin) top = margin;
        menu.style.left = left + 'px';
        menu.style.top = top + 'px';
    }

    _ctxItem(icon, label, action, cls) {
        const el = document.createElement('div');
        el.className = 'conv-ctx-item' + (cls ? ' ' + cls : '');
        el.innerHTML = icon;
        el.appendChild(document.createTextNode(label));
        el.addEventListener('click', () => {
            document.querySelector('.conv-ctx-menu')?.remove();
            action();
        });
        return el;
    }

    async _startNewChat(contact) {
        this.hideContactPicker();
        const isGroup = this._activePickerTab === 'groups';
        try {
            const result = await this.protocol.startNewChat(contact.jid, contact.account, isGroup);
            if (result.ok) {
                // Open the new conversation
                const conv = {
                    uuid: result.uuid,
                    name: result.name || contact.name,
                    jid: result.jid || contact.jid,
                    account: result.account || contact.account,
                    mode: result.mode || 0,
                    encryption: result.encryption || 0,
                    unread: 0,
                    avatar: contact.avatar
                };
                this.openConversation(conv);
                // Refresh conversation list
                this.loadConversations();
            }
        } catch (err) {
            console.error('Failed to start new chat:', err);
        }
    }

    _showChatKebabMenu(e) {
        const conv = this.state.currentConversation;
        if (!conv || !this.protocol) return;

        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        // During active connected audio call view, show "Switch to video".
        // Screen sharing is an in-call source-switch once you're on video, not a
        // menu entry — so there's no "Share screen" here.
        const callActive = document.getElementById('call-active');
        if (this._callManager && this._callManager.state === 'active'
                && callActive && callActive.style.display !== 'none'
                && !this._callManager.isVideo) {
            const menu = document.createElement('div');
            menu.className = 'conv-ctx-menu';
            const item = document.createElement('div');
            item.className = 'conv-ctx-item';
            item.textContent = 'Switch to video';
            item.addEventListener('click', () => {
                menu.remove();
                this._switchToVideo();
            });
            menu.appendChild(item);
            const btn = document.getElementById('chat-kebab');
            const rect = btn.getBoundingClientRect();
            menu.style.position = 'fixed';
            menu.style.top = rect.bottom + 4 + 'px';
            menu.style.right = (window.innerWidth - rect.right) + 'px';
            document.body.appendChild(menu);
            setTimeout(() => {
                const close = (ev) => { if (!menu.contains(ev.target)) { menu.remove(); document.removeEventListener('click', close); } };
                document.addEventListener('click', close);
            }, 10);
            return;
        }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';

        const items = [];
        const isGroup = conv.mode === 1;

        if (!isGroup) {
            // === DIRECT CHAT MENU ===

            // Ping contact
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67V7z"/></svg>',
                label: 'Ping contact',
                action: () => {
                    this.sendMessage(conv.uuid, 'PING!!!');
                }
            });

            // Search messages
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M15.5 14h-.79l-.28-.27A6.471 6.471 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z"/></svg>',
                label: 'Search messages',
                action: () => this._setSearchScope(conv)
            });

            // More options submenu (Pin, Notifications, Clear history,
            // Close chat — Close moved here so the kebab matches the
            // Android layout where it's also inside More options.)
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z"/></svg>',
                label: 'More options',
                action: () => {
                    this._showChatMoreOptions(conv);
                }
            });
        } else {
            // === GROUP CHAT MENU ===

            // Invite contact — gate on the per-uuid cache (structural, online-independent,
            // seeded from every push) so it stays stable across list refreshes / reconnects.
            if (this._canInviteMap()[conv.uuid] === true) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>',
                    label: 'Invite contact',
                    action: () => this._showInvitePicker(conv)
                });
            }

            // Request voice — shown when we can't participate (visitor in a moderated room).
            // Gated on the stable participation cache (no online() term), the same condition
            // that disables the composer. Feedback arrives as a relayed toast from the phone.
            if (conv.mode === 1 && this._mucPartMap()[conv.uuid] === false) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z"/></svg>',
                    label: 'Request voice',
                    action: () => { try { this.protocol.requestVoice(conv.uuid); } catch {} }
                });
            }

            // Search messages
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M15.5 14h-.79l-.28-.27A6.471 6.471 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z"/></svg>',
                label: 'Search messages',
                action: () => this._setSearchScope(conv)
            });

            // More options (Pin, Notifications, Clear history,
            // Close chat — Close moved here so the kebab matches the
            // Android layout where it's also inside More options.)
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z"/></svg>',
                label: 'More options',
                action: () => this._showChatMoreOptions(conv)
            });
        }

        for (const item of items) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item' + (item.cls ? ' ' + item.cls : '');
            el.textContent = item.label;
            el.addEventListener('click', () => { menu.remove(); item.action(); });
            menu.appendChild(el);
        }

        // Position near the kebab button
        const btn = document.getElementById('chat-kebab');
        const rect = btn.getBoundingClientRect();
        menu.style.right = (window.innerWidth - rect.right) + 'px';
        menu.style.top = rect.bottom + 4 + 'px';
        menu.style.left = 'auto';
        document.body.appendChild(menu);

        const close = (ev) => {
            if (!menu.contains(ev.target) && ev.target !== btn) {
                menu.remove();
                document.removeEventListener('click', close);
            }
        };
        setTimeout(() => document.addEventListener('click', close), 10);
    }

    _showMemberContextMenu(e, conv, info, member) {
        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        const items = [];

        const selfAff = (info.isOwner ? 'OWNER' : info.isAdmin ? 'ADMIN' : 'MEMBER').toUpperCase();
        const targetAff = (member.affiliation || 'NONE').toUpperCase();
        const isOwner = selfAff === 'OWNER';
        const isAdmin = selfAff === 'ADMIN' || isOwner;
        const outranks = (selfAff === 'OWNER' && targetAff !== 'OWNER')
            || (selfAff === 'ADMIN' && targetAff !== 'OWNER' && targetAff !== 'ADMIN');
        const canManage = outranks || isOwner;

        // Start chat (if JID known and not self)
        if (member.jid) {
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2z"/></svg>',
                label: 'Start chat',
                action: () => {
                    this.protocol.startNewChat(member.jid, conv.account, false)
                        .then(result => {
                            if (result.ok) {
                                this.hideContactDetails();
                                this.openConversation({
                                    uuid: result.uuid, name: member.name,
                                    jid: member.jid, account: conv.account, mode: 0
                                });
                                this.loadConversations();
                            }
                        });
                }
            });
        }

        // Give / Revoke voice — a moderator can grant a visitor voice or revoke a
        // participant's voice in a moderated room. Gated on the (structural) moderator cache,
        // independent of affiliation-management rights; role change goes by nick.
        if (this._canModerateVoiceMap()[conv.uuid] === true && !member.isSelf) {
            const role = (member.role || '').toLowerCase();
            if (role === 'visitor') {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z"/></svg>',
                    label: 'Give voice',
                    action: () => {
                        this.protocol.changeRole(conv.uuid, member.name, 'participant');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            } else if (role === 'participant' && targetAff === 'NONE') {
                // Only revoke voice for NON-member participants (ad-hoc granted).
                // A member's voice comes from membership, so revoking it is
                // futile — they get participant again on the next join.
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M19 11h-1.7c0 .74-.16 1.43-.43 2.05l1.23 1.23c.56-.98.9-2.09.9-3.28zm-4.02.17c0-.06.02-.11.02-.17V5c0-1.66-1.34-3-3-3S9 3.34 9 5v.18l5.98 5.99zM4.27 3L3 4.27l6.01 6.01V11c0 1.66 1.33 3 2.99 3 .22 0 .44-.03.65-.08l1.66 1.66c-.71.33-1.5.52-2.31.52-2.76 0-5.3-2.1-5.3-5.1H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c.91-.13 1.77-.45 2.54-.9l4.19 4.19L21 19.73 4.27 3z"/></svg>',
                    label: 'Revoke voice',
                    action: () => {
                        this.protocol.changeRole(conv.uuid, member.name, 'visitor');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }
        }

        // Permission management
        if (canManage) {
            // Give membership (if not already member+)
            if (targetAff === 'NONE' && member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>',
                    label: 'Give membership',
                    action: () => {
                        this.protocol.changeAffiliation(conv.uuid, member.jid, 'member');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }

            // Remove membership (if member, and it's a channel not group)
            if (targetAff === 'MEMBER' && member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M14 8c0-2.21-1.79-4-4-4S6 5.79 6 8s1.79 4 4 4 4-1.79 4-4zm3 2v2h6v-2h-6zM2 18v2h12v-2c0-2.66-4-4-6-4s-6 1.34-6 4z"/></svg>',
                    label: 'Remove membership',
                    action: () => {
                        this.protocol.changeAffiliation(conv.uuid, member.jid, 'none');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }

            // Make admin (owner only, if not already admin+)
            if (isOwner && targetAff !== 'ADMIN' && targetAff !== 'OWNER' && member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4z"/></svg>',
                    label: 'Make admin',
                    action: () => {
                        this.protocol.changeAffiliation(conv.uuid, member.jid, 'admin');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }

            // Dismiss as admin (owner only, if admin)
            if (isOwner && targetAff === 'ADMIN' && member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4z"/></svg>',
                    label: 'Dismiss as admin',
                    action: () => {
                        this.protocol.changeAffiliation(conv.uuid, member.jid, 'member');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }

            // Make owner (owner only, if not already owner)
            if (isOwner && targetAff !== 'OWNER' && member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/></svg>',
                    label: 'Make owner',
                    action: () => {
                        this.protocol.changeAffiliation(conv.uuid, member.jid, 'owner');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }

            // Dismiss as owner (owner only, if owner)
            if (isOwner && targetAff === 'OWNER' && member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/></svg>',
                    label: 'Dismiss as owner',
                    action: () => {
                        this.protocol.changeAffiliation(conv.uuid, member.jid, 'member');
                        setTimeout(() => this._refreshDetailsQuietly(), 1000);
                    }
                });
            }

            // Remove from room
            if (member.jid) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M14 8c0-2.21-1.79-4-4-4S6 5.79 6 8s1.79 4 4 4 4-1.79 4-4zm3 2v2h6v-2h-6zM2 18v2h12v-2c0-2.66-4-4-6-4s-6 1.34-6 4z"/></svg>',
                    label: 'Remove from room',
                    cls: 'delete',
                    action: () => {
                        this._showRemoveFromRoomDialog(conv, member);
                    }
                });
            }
        }

        if (items.length === 0) return;

        for (const item of items) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item' + (item.cls ? ' ' + item.cls : '');
            el.textContent = item.label;
            el.addEventListener('click', () => { menu.remove(); item.action(); });
            menu.appendChild(el);
        }

        document.body.appendChild(menu);
        this._positionContextMenu(menu, e);

        this._closeMenuOnOutsideClick(menu, () => menu.remove());
    }

    // In-chat context menu for a group message's sender — mirrors Android's
    // MucDetailsContextMenuHelper for the in-chat case (showAllOptions=false):
    // Contact details, Start chat, Send private message, Remove from channel.
    // The membership/admin/owner submenu is intentionally NOT here (Android only
    // shows it from the group-details / member-list screen, not the chat).
    _showAvatarContextMenu(e, msg) {
        const conv = this.state.currentConversation;
        if (!conv || conv.mode !== 1) return;

        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const senderName = msg.senderName || '';
        const counterpart = msg.counterpart || '';
        const allowPm = conv.allowPm !== false;
        const isGroupChat = conv.isGroupChat === true;

        // Resolve the sender to a known room member so we get their real JID,
        // affiliation and role (Android keys the whole menu off the User).
        // Fall back to the per-conversation cache / config cache because
        // chatView._mucMembers is reset on every group switch and only refilled
        // by an async fetch — without the fallback, coming back to a group left
        // the menu with just "Send private message" until that fetch landed.
        const members = (this.chatView && this.chatView._mucMembers && this.chatView._mucMembers.length
            ? this.chatView._mucMembers
            : ((this._mucMembersByConv && this._mucMembersByConv[conv.uuid])
                || (this._mucConfigCache && this._mucConfigCache[conv.uuid] && this._mucConfigCache[conv.uuid].members)
                || []));
        const nick = counterpart.split('/').pop();
        const member = members.find(m => m && m.name === senderName)
            || members.find(m => m && m.name === nick) || null;
        const realJid = member && member.jid;      // bare real JID, or null
        const isSelf = !!(member && member.isSelf);

        // Self vs target affiliation gate for "Remove" (same as the member-list
        // menu): an owner can remove anyone, an admin anyone below admin.
        // Read self's affiliation from the member list (the relay ships it on
        // the isSelf entry) — conv.isOwner/isAdmin aren't set on the conv object,
        // so relying on them hid "Remove" even for owners/admins.
        const selfMember = members.find(m => m && m.isSelf);
        const selfAff = (selfMember && selfMember.affiliation
            ? selfMember.affiliation
            : (conv.isOwner ? 'owner' : conv.isAdmin ? 'admin' : 'member')).toUpperCase();
        const targetAff = (member && member.affiliation || 'none').toUpperCase();
        const canManage = selfAff === 'OWNER'
            || (selfAff === 'ADMIN' && targetAff !== 'OWNER' && targetAff !== 'ADMIN');

        const PERSON = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>';
        const CHAT = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2z"/></svg>';
        const REMOVE = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M14 8c0-2.21-1.79-4-4-4S6 5.79 6 8s1.79 4 4 4 4-1.79 4-4zm3 2v2h6v-2h-6zM2 18v2h12v-2c0-2.66-4-4-6-4s-6 1.34-6 4z"/></svg>';

        const items = [];

        // Start chat + Contact details: only when the real JID is known
        // (Android's user.getRealJid() != null branch). Order matches Android:
        // Start chat first, then Contact details. For yourself there's no Start
        // chat and the entry reads "Account details".
        if (realJid) {
            if (!isSelf) {
                items.push({
                    icon: CHAT,
                    label: 'Start chat',
                    action: () => {
                        this.protocol.startNewChat(realJid, conv.account, false).then(result => {
                            if (result && result.ok) {
                                this.openConversation({
                                    uuid: result.uuid, name: member.name,
                                    jid: realJid, account: conv.account, mode: 0
                                });
                                this.loadConversations();
                            }
                        });
                    },
                });
            }
            items.push({
                icon: PERSON,
                label: isSelf ? 'Account details' : 'Contact details',
                action: () => this._openMemberContactDetails(conv, { jid: realJid, name: member.name }),
            });
        }

        // Send private message: !isGroupChat && allowPm. We deliberately do NOT
        // gate on online presence — that name-match was stale and wrongly greyed
        // out PMs to people who ARE in the room (Android gates on role, and lets
        // you PM them); a PM to someone who left just fails on the phone.
        if (allowPm && !isGroupChat) {
            items.push({
                icon: CHAT,
                label: 'Send private message',
                action: () => this._enterPrivateMessageMode(senderName, counterpart),
            });
        }

        // Remove from channel/room: admin-outranks-target or owner, real JID known.
        if (canManage && realJid && !isSelf) {
            items.push({
                icon: REMOVE,
                label: isGroupChat ? 'Remove from room' : 'Remove from channel',
                cls: 'delete',
                action: () => this._showRemoveFromRoomDialog(conv, {
                    jid: realJid, name: member.name, affiliation: member.affiliation
                }),
            });
        }

        if (items.length === 0) return;

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        for (const item of items) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item' + (item.cls ? ' ' + item.cls : '');
            el.innerHTML = item.icon || '';
            el.appendChild(document.createTextNode(item.label));
            el.addEventListener('click', () => { menu.remove(); item.action(); });
            menu.appendChild(el);
        }

        document.body.appendChild(menu);
        this._positionContextMenu(menu, e);
        this._closeMenuOnOutsideClick(menu, () => menu.remove());
    }

    // Show a group member's contact details — the web equivalent of Android's
    // "Contact details" action. We resolve (or create) the 1:1 conversation just
    // to get a uuid for fetchContactInfo, then show its details WITHOUT switching
    // the current conversation, so Back returns to the group (not the 1:1).
    async _openMemberContactDetails(conv, member) {
        try {
            const result = await this.protocol.startNewChat(member.jid, conv.account, false);
            if (result && result.ok) {
                this.showContactDetails({
                    uuid: result.uuid, name: member.name,
                    jid: member.jid, account: conv.account, mode: 0
                });
            }
        } catch (_) {}
    }

    _enterPrivateMessageMode(senderName, counterpart) {
        this._privateMessageTo = { name: senderName, counterpart };
        this._refreshComposeBar();
        document.querySelector('.compose-input')?.focus();
    }

    _clearPrivateMessageMode() {
        this._privateMessageTo = null;
        this._refreshComposeBar();
    }

    _showContactQrCode() {
        const info = this._detailsInfo;
        if (!info) return;
        let uri = `xmpp:${info.jid}`;
        if (info.isSelf && info.ownFingerprint && info.ownDeviceId) {
            const fp = info.ownFingerprint.startsWith('05')
                ? info.ownFingerprint.substring(2) : info.ownFingerprint;
            uri += `?omemo-sid-${info.ownDeviceId}=${fp}`;
        }
        // Show QR in a modal overlay
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.textAlign = 'center';
        const title = document.createElement('h3');
        title.textContent = info.name || info.jid;
        dialog.appendChild(title);
        const subtitle = document.createElement('p');
        subtitle.textContent = info.jid;
        subtitle.style.fontSize = '12px';
        subtitle.style.color = 'var(--on-surface-variant)';
        dialog.appendChild(subtitle);
        const canvas = document.createElement('canvas');
        canvas.style.margin = '16px auto';
        canvas.style.display = 'block';
        dialog.appendChild(canvas);
        if (window.QRCode) {
            QRCode.toCanvas(canvas, uri, {
                width: 512,
                margin: 2,
                errorCorrectionLevel: 'L',
                color: { dark: '#000000', light: '#ffffff' }
            });
            canvas.style.width = '256px';
            canvas.style.height = '256px';
            canvas.style.imageRendering = 'pixelated';
            canvas.style.borderRadius = '16px';
        }
        const closeBtn = document.createElement('button');
        closeBtn.className = 'clear-dialog-btn';
        closeBtn.textContent = 'Close';
        closeBtn.addEventListener('click', () => overlay.remove());
        dialog.appendChild(closeBtn);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    _showEncryptionMenu(e) {
        const conv = this.state.currentConversation;
        const info = this._detailsInfo;
        if (!conv || !info || !this.protocol) return;

        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        const currentEnc = conv.encryption ?? info.encryption ?? 0;

        const lockIcon = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
        const unlockIcon = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 17c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm6-9h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6h1.9c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm0 12H6V10h12v10z"/></svg>';

        const options = [
            { label: 'Unencrypted', value: 0, icon: unlockIcon, switchable: true },
            { label: 'OMEMO', value: 5, icon: lockIcon, switchable: true },
            { label: 'OpenPGP', value: 1, icon: lockIcon, switchable: false },
        ];

        for (const opt of options) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item' + (opt.value === currentEnc ? ' active-enc' : '');
            el.innerHTML = opt.icon;
            el.appendChild(document.createTextNode(opt.label));
            if (opt.value === currentEnc) {
                const check = document.createElement('span');
                check.className = 'enc-check';
                check.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"/></svg>';
                el.appendChild(check);
            }
            el.addEventListener('click', () => {
                menu.remove();
                if (!opt.switchable) {
                    this._info('To enable OpenPGP, please use the mobile app.');
                    return;
                }
                if (opt.value !== currentEnc) {
                    this.protocol.updateContact(conv.uuid, 'encryption', String(opt.value));
                    info.encryption = opt.value;
                    conv.encryption = opt.value;
                    this._updateDetailsLockIcon(opt.value, info);
                }
            });
            menu.appendChild(el);
        }


        const btn = document.getElementById('details-lock-btn');
        const rect = btn.getBoundingClientRect();
        menu.style.right = (window.innerWidth - rect.right) + 'px';
        menu.style.top = rect.bottom + 4 + 'px';
        menu.style.left = 'auto';
        document.body.appendChild(menu);

        const close = (ev) => {
            if (!menu.contains(ev.target) && ev.target !== btn) {
                menu.remove();
                document.removeEventListener('click', close);
            }
        };
        setTimeout(() => document.addEventListener('click', close), 10);
    }

    _updateDetailsLockIcon(enc, info) {
        const btn = document.getElementById('details-lock-btn');
        if (!btn) return;
        // Hide lock icon for public channels where OMEMO isn't supported
        // and encryption is NONE
        const conv = this.state.currentConversation;
        const omemoSupported = info?.omemoSupported ?? conv?.omemoSupported ?? true;
        if (!omemoSupported && enc === 0) {
            btn.style.display = 'none';
            return;
        }
        btn.style.display = '';
        if (enc === 5 || enc === 3) {
            // OMEMO — closed lock, green
            btn.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" fill="#00A884"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
        } else if (enc === 1) {
            // OpenPGP — closed lock, amber
            btn.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" fill="#FFB300"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
        } else {
            // Unencrypted — open lock
            btn.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M12 17c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm6-9h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6h1.9c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm0 12H6V10h12v10z"/></svg>';
        }
        // Encryption changed → repaint the compose placeholder via the single owner
        // (reads the current conversation's encryption).
        this._refreshComposeBar();
    }

    _showGroupSettings(conv, info) {
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        overlay.style.zIndex = '800';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = '400px';

        const title = document.createElement('p');
        title.style.fontWeight = '600';
        title.style.marginBottom = '12px';
        // Match Android `MucConfiguration` titles exactly.
        title.textContent = info.isPrivateAndNonAnonymous
            ? 'Private group chat configuration'
            : 'Public channel configuration';
        dialog.appendChild(title);

        const options = document.createElement('div');
        options.style.cssText = 'display:flex;flex-direction:column;gap:10px;';

        // Track current settings to build config map on save
        const settings = {};

        const addCheckbox = (label, key, checked) => {
            settings[key] = checked;
            const row = document.createElement('label');
            row.className = 'details-radio';
            const cb = document.createElement('input');
            cb.type = 'checkbox';
            cb.checked = checked;
            cb.style.accentColor = 'var(--primary)';
            cb.addEventListener('change', () => { settings[key] = cb.checked; });
            row.appendChild(cb);
            row.append(' ' + label);
            options.appendChild(row);
        };

        // Label text and ordering mirror Android `MucConfiguration.get`
        // exactly so a user comparing both clients sees the same
        // checkboxes in the same order.
        if (info.isPrivateAndNonAnonymous) {
            addCheckbox('Allow anyone to edit the topic',
                'muc#roomconfig_changesubject', !!info.participantsCanChangeSubject);
            addCheckbox('Allow anyone to invite others',
                'muc#roomconfig_allowinvites', !!info.allowInvites);
        } else {
            addCheckbox('Make XMPP addresses visible to anyone',
                'muc#roomconfig_whois', !!info.nonAnonymous);
            addCheckbox('Allow anyone to edit the topic',
                'muc#roomconfig_changesubject', !!info.participantsCanChangeSubject);
            addCheckbox('Make channel moderated',
                'muc#roomconfig_moderatedroom', !!info.moderated);
            addCheckbox('Allow private messages',
                'muc#roomconfig_allowpm', !!info.allowPm);
        }

        dialog.appendChild(options);

        const btnRow = document.createElement('div');
        btnRow.className = 'clear-dialog-actions';
        btnRow.style.marginTop = '16px';
        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn warning-text-action';
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());
        const saveBtn = document.createElement('button');
        saveBtn.className = 'clear-dialog-btn warning-text-action';
        saveBtn.style.color = 'var(--primary)';
        saveBtn.textContent = 'Confirm';
        saveBtn.addEventListener('click', () => {
            overlay.remove();
            // Build config map with proper values
            const configMap = {};
            for (const [key, val] of Object.entries(settings)) {
                if (key === 'muc#roomconfig_whois' || key === 'muc#roomconfig_allowpm') {
                    configMap[key] = val ? 'anyone' : 'moderators';
                } else {
                    configMap[key] = val;
                }
            }
            try { this.protocol.setRoomConfig(conv.uuid, configMap); } catch {}
            // Clear cached config so the next mucUpdate push provides fresh state
            if (this._mucConfigCache) delete this._mucConfigCache[conv.uuid];
            if (this._detailsCache) delete this._detailsCache[conv.uuid];
        });
        btnRow.appendChild(cancelBtn);
        btnRow.appendChild(saveBtn);
        dialog.appendChild(btnRow);

        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    _showDetailsKebabMenu(e) {
        const conv = this.state.currentConversation;
        const info = this._detailsInfo;
        if (!conv || !info || !this.protocol) return;

        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        const items = [];
        const isGroup = info.mode === 1;

        if (!isGroup) {
            // === CONTACT DETAILS MENU (matches Android ContactDetailsActivity) ===

            // Add / Delete from roster (hide for self)
            const isSelfAccount = info.isSelf || (info.jid === info.account);
            if (info.inRoster && !isSelfAccount) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M15 16h4v2h-4v-2zm0-8h7v2h-7V8zm0 4h6v2h-6v-2zM3 18c0 1.1.9 2 2 2h6c1.1 0 2-.9 2-2V8H3v10zM14 5h-3.5l-1-1h-5l-1 1H0v2h14V5z"/></svg>',
                    label: 'Delete from roster',
                    action: () => {
                        this._confirmEx('Delete from roster',
                            `Would you like to remove ${info.jid} from your contact list? The chat with this contact will not be removed.`,
                            'Cancel', 'Delete', () => {
                                this.protocol.deleteContact(conv.uuid);
                                setTimeout(() => this.showContactDetails(conv), 1000);
                            }, 'var(--error-text)');
                    }
                });
            }

            // Block / Unblock (if server supports, hide for self)
            if (info.blockingSupported && !isSelfAccount) {
                if (info.blocked) {
                    items.push({
                        icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm5 11H7v-2h10v2z"/></svg>',
                        label: 'Unblock contact',
                        action: () => {
                            this.protocol.unblockContact(conv.uuid);
                            info.blocked = false;
                        }
                    });
                } else {
                    items.push({
                        icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm5 11H7v-2h10v2z"/></svg>',
                        label: 'Block contact',
                        action: () => {
                            this._confirmEx('Block contact',
                                `Would you like to block ${info.jid} from sending you messages?`,
                                'Cancel', 'Block', () => {
                                    this.protocol.blockContact(conv.uuid);
                                    info.blocked = true;
                                }, 'var(--error-text)');
                        }
                    });
                }
            }
        } else {
            // === GROUP DETAILS MENU (matches Android ConferenceDetailsActivity) ===

            // Server info (first item) — the XEP availability list Android shows
            // when you expand its "Server info" section.
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z"/></svg>',
                label: 'Server info',
                action: () => this._showServerInfo(conv)
            });

            // Group settings (owners only — matches Android ConferenceDetailsActivity)
            if (info.isOwner) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M19.14,12.94c0.04-0.3,0.06-0.61,0.06-0.94c0-0.32-0.02-0.64-0.07-0.94l2.03-1.58c0.18-0.14,0.23-0.41,0.12-0.61 l-1.92-3.32c-0.12-0.22-0.37-0.29-0.59-0.22l-2.39,0.96c-0.5-0.38-1.03-0.7-1.62-0.94L14.4,2.81c-0.04-0.24-0.24-0.41-0.48-0.41 h-3.84c-0.24,0-0.43,0.17-0.47,0.41L9.25,5.35C8.66,5.59,8.12,5.92,7.63,6.29L5.24,5.33c-0.22-0.08-0.47,0-0.59,0.22L2.74,8.87 C2.62,9.08,2.66,9.34,2.86,9.48l2.03,1.58C4.84,11.36,4.8,11.69,4.8,12s0.02,0.64,0.07,0.94l-2.03,1.58 c-0.18,0.14-0.23,0.41-0.12,0.61l1.92,3.32c0.12,0.22,0.37,0.29,0.59,0.22l2.39-0.96c0.5,0.38,1.03,0.7,1.62,0.94l0.36,2.54 c0.05,0.24,0.24,0.41,0.48,0.41h3.84c0.24,0,0.44-0.17,0.47-0.41l0.36-2.54c0.59-0.24,1.13-0.56,1.62-0.94l2.39,0.96 c0.22,0.08,0.47,0,0.59-0.22l1.92-3.32c0.12-0.22,0.07-0.47-0.12-0.61L19.14,12.94z M12,15.6c-1.98,0-3.6-1.62-3.6-3.6 s1.62-3.6,3.6-3.6s3.6,1.62,3.6,3.6S13.98,15.6,12,15.6z"/></svg>',
                    label: 'Group settings',
                    action: () => this._showGroupSettings(conv, info)
                });
            }

            // Destroy room (owners only)
            if (info.isOwner) {
                items.push({
                    icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM8 9h8v10H8V9zm7.5-5l-1-1h-5l-1 1H5v2h14V4z"/></svg>',
                    label: 'Destroy room',
                    cls: 'delete',
                    action: () => {
                        this._confirm('Destroy this room permanently? All participants will be removed.', () => {
                            this.protocol.destroyRoom(conv.uuid);
                            this.hideContactDetails();
                            // Show banner in chat
                            const bannerEl = document.getElementById('chat-banner');
                            bannerEl.innerHTML = '';
                            const text = document.createElement('span');
                            text.textContent = 'This group chat has been destroyed.';
                            const btn = document.createElement('button');
                            btn.className = 'chat-banner-btn';
                            btn.textContent = 'Leave';
                            btn.onclick = () => {
                                this._archiveAndRemove(conv);
                                bannerEl.style.display = 'none';
                                this.showConversationList();
                            };
                            bannerEl.appendChild(text);
                            bannerEl.appendChild(btn);
                            bannerEl.style.display = 'flex';
                        }, 'var(--error-text)');
                    }
                });
            }

        }

        for (const item of items) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item' + (item.cls ? ' ' + item.cls : '');
            el.textContent = item.label;
            el.addEventListener('click', () => { menu.remove(); item.action(); });
            menu.appendChild(el);
        }

        const btn = document.getElementById('details-kebab');
        const rect = btn.getBoundingClientRect();
        menu.style.right = (window.innerWidth - rect.right) + 'px';
        menu.style.top = rect.bottom + 4 + 'px';
        menu.style.left = 'auto';
        document.body.appendChild(menu);

        const close = (ev) => {
            if (!menu.contains(ev.target) && ev.target !== btn) {
                menu.remove();
                document.removeEventListener('click', close);
            }
        };
        setTimeout(() => document.addEventListener('click', close), 10);
    }

    /** Group "Server info" dialog — mirrors Android ConferenceDetailsActivity's
     *  Server info section: per-XEP availability for the room. */
    _showServerInfo(conv) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog server-info-dialog';

        const title = document.createElement('h3');
        title.className = 'server-info-title';
        title.textContent = 'Server info';
        dialog.appendChild(title);

        // Source priority: _detailsInfo (fetchContactInfo, fetched fresh when the
        // details page opened — post-join, like Android's ConferenceDetails) →
        // _mucConfigCache (live mucUpdate push) → conv. The initial chat-open
        // ("messages") response can be built before MUC disco completes, so the
        // conv fields alone would show everything as "unavailable".
        const info = this._detailsInfo || {};
        const m = (this._mucConfigCache && this._mucConfigCache[conv.uuid]) || {};
        const pick = (...vals) => vals.find(v => v !== undefined);
        const mam = pick(info.mamSupport, m.mamSupport, conv.mamSupport);
        const occ = pick(info.occupantId, m.occupantId, conv.occupantId);
        const mod = pick(info.moderation, m.moderation, conv.moderation);
        const isPrivateNonAnon = pick(
                info.isPrivateAndNonAnonymous, m.isPrivateAndNonAnonymous, conv.isGroupChat);

        const rows = [
            { label: 'XEP-0313: MAM', ok: !!mam },
            { label: 'XEP-0421: Occupant identifiers', ok: !!occ },
        ];
        // The Moderated Message Retraction row is hidden for private + non-
        // anonymous groups, matching Android (only shown for public channels).
        if (!isPrivateNonAnon) {
            rows.push({
                label: 'XEP-0425: Moderated Message Retraction',
                ok: !!mod,
            });
        }
        for (const r of rows) {
            const row = document.createElement('div');
            row.className = 'server-info-row';
            const label = document.createElement('span');
            label.className = 'server-info-label';
            label.textContent = r.label;
            const value = document.createElement('span');
            value.className = 'server-info-value ' + (r.ok ? 'available' : 'unavailable');
            value.textContent = r.ok ? 'available' : 'unavailable';
            row.appendChild(label);
            row.appendChild(value);
            dialog.appendChild(row);
        }

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const okBtn = Object.assign(document.createElement('button'),
                { textContent: 'OK', className: 'clear-dialog-btn' });
        okBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    _info(message) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const msg = document.createElement('p');
        msg.textContent = message;
        dialog.appendChild(msg);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const okBtn = Object.assign(document.createElement('button'), { textContent: 'OK', className: 'clear-dialog-btn confirm' });
        okBtn.style.background = 'var(--primary)';
        okBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    /**
     * Hide rows in the active conversation list that don't match the query.
     * An empty / null query restores every row to visible. Match is the same
     * case-insensitive name+jid include used by _showSearchResults so the
     * extras-panel below the filtered list stays consistent.
     */
    _filterConvList(query) {
        const q = (query || '').toLowerCase().trim();
        // Stored on ConversationList itself so the filter survives the
        // reconcile-style re-render that happens when a conv's row gets a
        // new fingerprint (active state, lastMessage update, …). Without
        // this the filtered-out chat would pop back into the list as soon
        // as it's opened from a message-search result.
        if (this.convList) this.convList.setFilterQuery(q);
        // While searching, drop the default `flex: 1` on the conv list so it
        // shrinks to the height of the visible (matching) rows. Otherwise the
        // empty flex-grow region opens a big gap above the extras panel
        // (#search-results) below. Restored to '' (= CSS default flex:1) when
        // the query is cleared.
        const convList = document.getElementById('conversation-list');
        if (convList) {
            convList.style.flex = q.length > 0 ? '0 0 auto' : '';
        }
        // "Chats" section label, mirroring the CONTACTS / GROUPS /
        // MESSAGES headers that the search-results panel renders below
        // the filtered chat list. Without it the matching-chats block
        // at the top reads as an unlabelled list while every other
        // section under it is headered — visually inconsistent. Lives
        // as a sibling of #conversation-list (same parent as
        // #search-results) so it's positioned right above the chats it
        // labels, and is removed whenever the query is cleared or no
        // chats match.
        const existingLabel = document.getElementById('chats-search-label');
        if (existingLabel) existingLabel.remove();
        if (q.length > 0 && convList) {
            const localOf = (j) => {
                const s = j || '';
                const at = s.indexOf('@');
                return (at >= 0 ? s.substring(0, at) : s).toLowerCase();
            };
            const hasMatch = (this.state.conversations || []).some((c) => {
                const name = (c.name || '').toLowerCase();
                return name.includes(q) || localOf(c.jid).includes(q);
            });
            if (hasMatch) {
                const label = document.createElement('div');
                label.id = 'chats-search-label';
                label.className = 'search-section-label';
                label.textContent = 'Chats';
                convList.parentNode.insertBefore(label, convList);
            }
        }
    }

    /**
     * Reset both search bars on the overview screen — the chat-list one
     * (`#search-input` + the popup `#search-results` panel) and the
     * stories-tab one (`#stories-search-input` + `_storiesFilter`). Used
     * before navigating into a story so coming back lands on the full
     * unfiltered lists.
     */
    /**
     * Wire a search bar's clear (×) button: toggle visibility based on
     * input content and clear the input on click. The .has-text class on
     * the parent .search-bar is what CSS keys off to show the button.
     * Re-fires an 'input' event after clearing so the consumer's existing
     * input listener handles the empty-query reset path.
     */
    _wireSearchClear(inputId, clearId, onEmptyClear) {
        const input = document.getElementById(inputId);
        const clear = document.getElementById(clearId);
        if (!input || !clear) return;
        const bar = input.closest('.search-bar');
        const sync = () => {
            if (!bar) return;
            bar.classList.toggle('has-text', input.value.length > 0);
        };
        input.addEventListener('input', sync);
        sync();
        // Keep the input focused when the X is pressed (don't let the button
        // steal focus) so the X-click handler is the sole, deterministic driver.
        clear.addEventListener('mousedown', (e) => e.preventDefault());
        clear.addEventListener('click', () => {
            if (input.value.length > 0) {
                // First press: just clear the typed text (stay in scope).
                input.value = '';
                sync();
                input.dispatchEvent(new Event('input'));
                input.focus();
            } else if (onEmptyClear) {
                // Empty already → second press exits the scoped mode.
                onEmptyClear();
            }
        });
    }

    /** Enter "Search in <chat>" mode: scope the next search to one conversation,
     *  show the scoped placeholder, and reveal the X so it can be exited. */
    _setSearchScope(conv) {
        // The search bar and conversation list live on the chats tab; on the
        // stories tab they're display:none, so search results would render
        // into a hidden surface and the sidebar appears broken. Switch back
        // to the chats tab first (its click handler resets views/search).
        const activeTab = document.querySelector('.sidebar-tab.active');
        if (activeTab && activeTab.dataset.tab !== 'chats') {
            document.querySelector('.sidebar-tab[data-tab="chats"]')?.click();
        }
        this._searchConvUuid = conv.uuid;
        const input = document.getElementById('search-input');
        if (!input) return;
        input.placeholder = `Search in ${conv.name || conv.jid}`;
        input.value = '';
        input.closest('.search-bar')?.classList.add('search-scoped');
        // Reset any prior (general) results and the has-text state.
        input.dispatchEvent(new Event('input'));
        input.focus();
    }

    /** Exit "Search in <chat>" mode back to the general search. */
    _clearSearchScope() {
        this._searchConvUuid = null;
        const input = document.getElementById('search-input');
        if (!input) return;
        input.placeholder = 'Search';
        input.closest('.search-bar')?.classList.remove('search-scoped');
        if (input.value) {
            input.value = '';
            input.dispatchEvent(new Event('input'));
        }
    }

    _clearOverviewSearch() {
        const chatSearch = document.getElementById('search-input');
        if (chatSearch && chatSearch.value) {
            chatSearch.value = '';
            chatSearch.closest('.search-bar')?.classList.remove('has-text');
            this._searchConvUuid = null;
        }
        const searchResults = document.getElementById('search-results');
        if (searchResults) searchResults.remove();
        // Only restore the conversation list's visibility when the chats tab
        // is currently active. On the stories tab the list is intentionally
        // display:none, so unconditionally showing it would bleed the chat
        // rows in under the stories view (the user was hitting this when
        // tapping a story while on the stories tab).
        const activeTab = document.querySelector('.sidebar-tab.active');
        if (!activeTab || activeTab.dataset.tab === 'chats') {
            const convList = document.getElementById('conversation-list');
            if (convList) convList.style.display = '';
        }
        // Un-hide any conv-list rows that had been filtered by an active
        // chat-list query.
        this._filterConvList('');
        const storySearch = document.getElementById('stories-search-input');
        if (storySearch && (storySearch.value || this._storiesFilter)) {
            storySearch.value = '';
            storySearch.closest('.search-bar')?.classList.remove('has-text');
            this._storiesFilter = '';
            try { this._renderStoriesList(); } catch (_) { /* ignore */ }
        }
    }

    _showResourcesDialog(resources) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const title = document.createElement('h3');
        title.textContent = 'Resources';
        title.style.margin = '0 0 12px';
        dialog.appendChild(title);
        const body = document.createElement('div');
        body.style.whiteSpace = 'pre-wrap';
        body.style.wordBreak = 'break-all';
        body.style.margin = '0 0 16px';
        body.style.maxHeight = '50vh';
        body.style.overflowY = 'auto';
        body.textContent = [...resources].sort().join('\n');
        dialog.appendChild(body);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const closeBtn = Object.assign(document.createElement('button'), {
            textContent: 'Close',
            className: 'clear-dialog-btn'
        });
        closeBtn.style.color = 'var(--primary)';
        closeBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(closeBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    /**
     * Single-button informational dialog. Used by _destroySession so the
     * user gets an explicit "what just happened" message instead of a
     * silent jump back to the QR screen when the session ends (revoked
     * from phone, expired, web-disabled, etc).
     */
    _alert(message, title) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        if (title) {
            const h = document.createElement('h3');
            h.textContent = title;
            h.style.cssText = 'margin:0 0 8px;font-size:16px;';
            dialog.appendChild(h);
        }
        const msg = document.createElement('p');
        msg.textContent = message;
        dialog.appendChild(msg);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const okBtn = Object.assign(document.createElement('button'),
                { textContent: 'OK', className: 'clear-dialog-btn' });
        okBtn.style.color = 'var(--primary)';
        okBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => {
            if (e.target === overlay) overlay.remove();
        });
        // Esc closes too, consistent with _confirm dialogs that close on
        // backdrop click — for an info-only modal the user shouldn't be
        // trapped.
        const onKey = (e) => {
            if (e.key === 'Escape' || e.key === 'Enter') {
                overlay.remove();
                document.removeEventListener('keydown', onKey);
            }
        };
        document.addEventListener('keydown', onKey);
        document.body.appendChild(overlay);
    }

    // Single source of truth for the compose participation gate. `participating` may be
    // true/false/undefined; only an explicit false (in a group) blocks. Applied from the
    // chat-open response, live mucUpdate, AND the retried contactInfo fetch so it converges
    // to the joined state instead of flapping on the async disco/role timing.
    // True when the open compose bar must be blocked: a group where we don't positively
    // know we're participating. Shared by the gate and the encryption-placeholder paths so
    // they can't disagree (the placeholder logic must not re-show "Plaintext" on a blocked
    // input).
    _isComposeBlocked(conv) {
        // Block only a group we've positively determined we can't participate in. Unknown
        // groups stay allowed (so one blocked group never blocks the others); the on-open
        // fetch determines + persists the real value per group.
        return !!(conv && conv.mode === 1 && this._mucPartMap()[conv.uuid] === false);
    }

    // Per-room participation cache, persisted to localStorage so a room we've already
    // resolved is correct immediately on the next open / page reload (no flash).
    _mucPartMap() {
        if (!this._mucParticipating) {
            try {
                this._mucParticipating = JSON.parse(localStorage.getItem('mucParticipating') || '{}');
            } catch {
                this._mucParticipating = {};
            }
        }
        return this._mucParticipating;
    }

    // Per-room "can I invite?" cache, persisted so the kebab can show the entry instantly on
    // re-open / page reload instead of waiting for the on-open query round-trip. The query and
    // live mucUpdate keep it fresh.
    _canInviteMap() {
        if (!this._canInvite) {
            try {
                this._canInvite = JSON.parse(localStorage.getItem('canInvite') || '{}');
            } catch {
                this._canInvite = {};
            }
        }
        return this._canInvite;
    }

    _setCanInvite(conv, value) {
        if (!conv || typeof value !== 'boolean') return;
        conv.canInvite = value;
        const map = this._canInviteMap();
        if (map[conv.uuid] !== value) {
            map[conv.uuid] = value;
            try { localStorage.setItem('canInvite', JSON.stringify(map)); } catch {}
        }
    }

    // Per-room "can I moderate voice?" cache, mirroring _canInviteMap. Gating the voice-requests
    // badge on this (by uuid) rather than a conv field keeps it stable across list refreshes.
    _canModerateVoiceMap() {
        if (!this._canModerateVoice) {
            try {
                this._canModerateVoice = JSON.parse(localStorage.getItem('canModerateVoice') || '{}');
            } catch {
                this._canModerateVoice = {};
            }
        }
        return this._canModerateVoice;
    }

    _setCanModerateVoice(uuid, value) {
        if (!uuid || typeof value !== 'boolean') return;
        const map = this._canModerateVoiceMap();
        if (map[uuid] !== value) {
            map[uuid] = value;
            try { localStorage.setItem('canModerateVoice', JSON.stringify(map)); } catch {}
        }
    }

    // Single, version-guarded source of truth for a MUC's member list (role +
    // affiliation). EVERY inbound member payload — the realtime `mucUpdate` push
    // and the on-demand `contactInfo` fetch — flows through here. Android stamps
    // a monotonic `mucRev` on each payload from its live MucOptions, so a higher
    // rev is always at-least-as-fresh; we DROP anything with an older/equal rev.
    // That is what keeps a member's role stable on the web — a stale or
    // out-of-order payload can no longer overwrite a fresh one (the old
    // participant↔visitor flicker). The fan-out keeps the existing reader refs
    // (_mucMembersByConv, chatView._mucMembers) pointing at this one list so no
    // reader needs rewiring.
    _setMucMembers(uuid, members, rev) {
        if (!uuid || !Array.isArray(members)) return;
        if (!this._mucMembers) this._mucMembers = {};
        const stored = this._mucMembers[uuid];
        if (rev != null && stored && stored.rev != null && rev <= stored.rev) return;
        this._mucMembers[uuid] = { rev: (rev != null ? rev : (stored ? stored.rev : null)), members };
        if (!this._mucMembersByConv) this._mucMembersByConv = {};
        this._mucMembersByConv[uuid] = members;
        const cur = this.state.currentConversation;
        const isActive = cur && cur.uuid === uuid;
        if (isActive && this.chatView) this.chatView._mucMembers = members;
        // Presence set (role !== "none", matching Android's filter) drives read
        // markers, @-mentions and the member count.
        const conv = (this.state.conversations || []).find(c => c.uuid === uuid)
                || (isActive ? cur : null);
        if (conv) {
            conv.onlineNicks = new Set(
                members.filter(m => m && m.name && m.role && m.role !== 'none')
                    .map(m => m.name));
        }
        if (isActive && this.chatView) this.chatView.refreshReadMarkers();
    }

    // Record the authoritative participation for a conversation (in-memory + localStorage so
    // it's the default the next time that group opens), then refresh the bar if it's current.
    _applyComposeParticipation(conv, participating) {
        if (!conv) return;
        if (conv.mode === 1 && participating !== undefined) {
            conv.mucParticipating = participating;
            const map = this._mucPartMap();
            map[conv.uuid] = participating;
            try { localStorage.setItem('mucParticipating', JSON.stringify(map)); } catch {}
        }
        const cur = this.state.currentConversation;
        if (cur && conv.uuid === cur.uuid) this._refreshComposeBar();
    }

    // SOLE owner of the compose bar's disabled/placeholder + emoji/attach/send-mic enabled
    // state. Every subsystem (connection, participation, private-message, encryption) sets a
    // small state field then calls this — nothing else writes .compose-input.disabled /
    // .placeholder or those buttons. This makes the previously-racing owners unable to conflict.
    _refreshComposeBar() {
        const input = document.querySelector('.compose-input');
        const conv = this.state.currentConversation;
        const reconnecting = !!this._composeReconnecting;
        const partBlocked = this._isComposeBlocked(conv);
        const whisper = !!this._privateMessageTo;
        const disabled = reconnecting || partBlocked;

        let placeholder;
        if (reconnecting) {
            placeholder = 'Reconnecting…';
        } else if (partBlocked) {
            placeholder = 'You are not participating';
        } else if (whisper) {
            placeholder = `Send private message to ${this._privateMessageTo.name}`;
        } else {
            placeholder = (conv && conv.encryption > 0) ? 'Ciphertext' : 'Plaintext';
        }

        if (input) {
            input.disabled = disabled;
            input.placeholder = placeholder;
        }
        this._setComposeButtonsEnabled(!disabled);
        // Icon (send/mic/edit/close) + whisper attach-hide is orthogonal to disabled/placeholder.
        this._updateSendMicBtn();
    }

    // Enable/disable the compose-bar buttons (emoji, attach, send/mic). A disabled
    // button does nothing and is visibly greyed — mirrors Android disabling these for
    // a visitor who cannot participate.
    _setComposeButtonsEnabled(enabled) {
        const ids = ['emoji-toggle', 'send-mic-btn'];
        const els = ids.map(id => document.getElementById(id));
        const attach = document.querySelector('.attach-btn');
        if (attach) els.push(attach);
        for (const el of els) {
            if (!el) continue;
            el.disabled = !enabled;
            el.style.opacity = enabled ? '' : '0.4';
            el.style.pointerEvents = enabled ? '' : 'none';
        }
    }

    // ---- XEP-0045 voice requests (mirrors Android) ----

    _updateVoiceRequestsUI(conv) {
        const btn = document.getElementById('chat-voice-requests');
        const badge = document.getElementById('chat-voice-badge');
        const cur = this.state.currentConversation;
        const isCurrent = !!(cur && conv && cur.uuid === conv.uuid);
        const reqs = (conv && conv._voiceRequests) || [];
        const canMod = !!(conv && this._canModerateVoiceMap()[conv.uuid] === true);
        const show = isCurrent && canMod && reqs.length > 0;
        if (btn) btn.style.display = show ? '' : 'none';
        if (badge) {
            if (show) { badge.textContent = String(reqs.length); badge.style.display = ''; }
            else badge.style.display = 'none';
        }
        // Realtime dialog sync: rebuild rows, or close when the list empties (e.g. the
        // request was approved here, on Android, or by the requester leaving).
        if (this._voiceDialog && isCurrent && this._voiceDialog.uuid === conv.uuid) {
            if (reqs.length === 0) this._voiceDialog.close();
            else this._voiceDialog.rebuild(reqs);
        }
    }

    _showVoiceRequestsDialog(conv) {
        if (!conv) return;
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        const title = document.createElement('h3');
        title.textContent = 'Voice requests';
        title.style.cssText = 'margin:0 0 12px;font-size:18px;';
        dialog.appendChild(title);

        const list = document.createElement('div');
        list.style.cssText = 'max-height:320px;overflow-y:auto;margin-bottom:8px;';
        dialog.appendChild(list);

        const empty = document.createElement('p');
        empty.textContent = 'No voice requests';
        empty.style.cssText = 'color:var(--text-muted);padding:8px 0;display:none;';
        dialog.appendChild(empty);

        let rows = [];

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancelBtn = Object.assign(document.createElement('button'), { textContent: 'Cancel', className: 'clear-dialog-btn' });
        cancelBtn.style.color = 'var(--text-muted)';
        // Push Cancel to the far left; Decline + Approve stay grouped on the far
        // right (the shared .clear-dialog-buttons class right-aligns everything).
        cancelBtn.style.marginRight = 'auto';
        const declineBtn = Object.assign(document.createElement('button'), { textContent: 'Decline', className: 'clear-dialog-btn' });
        declineBtn.style.color = 'var(--error-text)';
        const approveBtn = Object.assign(document.createElement('button'), { textContent: 'Approve', className: 'clear-dialog-btn' });
        approveBtn.style.color = 'var(--primary)';

        const close = () => {
            overlay.remove();
            if (this._voiceDialog && this._voiceDialog.overlay === overlay) this._voiceDialog = null;
        };

        const rebuild = (reqs) => {
            // Preserve which nicks were checked (multi-select case).
            const checked = new Set(rows.filter(r => r.checkbox && r.checkbox.checked).map(r => r.nick));
            rows = [];
            list.innerHTML = '';
            const single = reqs.length === 1;
            for (const r of reqs) {
                const nick = r.nick;
                if (single) {
                    // One request → a plain label, no checkbox (mirrors Android).
                    const label = document.createElement('div');
                    label.textContent = nick;
                    label.style.cssText = 'padding:10px 4px;font-size:15px;';
                    list.appendChild(label);
                    rows.push({ checkbox: null, nick });
                } else {
                    const row = document.createElement('label');
                    row.style.cssText = 'display:flex;align-items:center;gap:10px;padding:8px 4px;cursor:pointer;font-size:15px;';
                    const cb = document.createElement('input');
                    cb.type = 'checkbox';
                    if (checked.has(nick)) cb.checked = true;
                    const span = document.createElement('span');
                    span.textContent = nick;
                    row.appendChild(cb);
                    row.appendChild(span);
                    list.appendChild(row);
                    rows.push({ checkbox: cb, nick });
                }
            }
            const isEmpty = reqs.length === 0;
            empty.style.display = isEmpty ? '' : 'none';
            list.style.display = isEmpty ? 'none' : '';
            approveBtn.disabled = declineBtn.disabled = isEmpty;
            approveBtn.style.opacity = declineBtn.style.opacity = isEmpty ? '0.5' : '';
        };

        const decide = (approve) => {
            const single = rows.length === 1;
            const selected = rows.filter(r => single || (r.checkbox && r.checkbox.checked)).map(r => r.nick);
            if (selected.length === 0) {
                this._showToast('Please select someone first');
                return;
            }
            for (const nick of selected) {
                try {
                    if (approve) this.protocol.approveVoiceRequest(conv.uuid, nick);
                    else this.protocol.declineVoiceRequest(conv.uuid, nick);
                } catch {}
            }
            // Optimistically drop the handled requests so the badge updates on click, without
            // waiting for the phone's mucUpdate. The subsequent push (now consistent — the phone
            // removes on approve too) confirms it without a flash.
            const handled = new Set(selected);
            conv._voiceRequests = (conv._voiceRequests || []).filter(r => !handled.has(r.nick));
            this._updateVoiceRequestsUI(conv);
            close();
        };

        approveBtn.addEventListener('click', () => decide(true));
        declineBtn.addEventListener('click', () => decide(false));
        cancelBtn.addEventListener('click', close);
        buttons.appendChild(cancelBtn);
        buttons.appendChild(declineBtn);
        buttons.appendChild(approveBtn);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) close(); });
        document.body.appendChild(overlay);

        this._voiceDialog = { uuid: conv.uuid, overlay, close, rebuild };
        rebuild((conv._voiceRequests) || []);
    }

    _confirm(message, onConfirm, confirmColor) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const msg = document.createElement('p');
        msg.textContent = message;
        dialog.appendChild(msg);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancelBtn = Object.assign(document.createElement('button'), { textContent: 'Cancel', className: 'clear-dialog-btn' });
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(cancelBtn);
        const okBtn = Object.assign(document.createElement('button'), { textContent: 'Confirm', className: 'clear-dialog-btn' });
        okBtn.style.color = confirmColor || 'var(--primary)';
        okBtn.addEventListener('click', () => { overlay.remove(); onConfirm(); });
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    // Show a failed message's error detail (mirrors Android's "Show error message" dialog),
    // with a Copy button.
    _showMessageErrorDialog(text) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const title = document.createElement('h3');
        title.textContent = 'Error message';
        title.style.cssText = 'margin:0 0 12px;font-size:18px;';
        dialog.appendChild(title);
        const msg = document.createElement('p');
        msg.textContent = text;
        msg.style.cssText = 'white-space:pre-wrap;word-break:break-word;';
        dialog.appendChild(msg);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const copyBtn = Object.assign(document.createElement('button'), { textContent: 'Copy', className: 'clear-dialog-btn' });
        copyBtn.style.color = 'var(--text-muted)';
        copyBtn.addEventListener('click', () => {
            try { navigator.clipboard.writeText(text); } catch {}
            this._showToast('Copied');
        });
        buttons.appendChild(copyBtn);
        const okBtn = Object.assign(document.createElement('button'), { textContent: 'Confirm', className: 'clear-dialog-btn' });
        okBtn.style.color = 'var(--primary)';
        okBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    _showRemoveFromRoomDialog(conv, member) {
        const allMessages = this.store.getMessages(conv.uuid) || [];
        const userMessages = allMessages.filter(m =>
            m && m.serverMsgId && m.trueCounterpart === member.jid);
        const canModerate = !!conv?.stableId && !!conv?.moderation && userMessages.length > 0;

        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        const msg = document.createElement('p');
        msg.textContent = `Remove ${member.name || member.jid} from this room?`;
        dialog.appendChild(msg);

        let checkbox = null;
        if (canModerate) {
            const row = document.createElement('label');
            row.style.cssText = 'display:flex;align-items:center;gap:8px;margin-top:12px;margin-bottom:12px;cursor:pointer;';
            checkbox = document.createElement('input');
            checkbox.type = 'checkbox';
            const label = document.createElement('span');
            label.textContent = userMessages.length === 1
                ? 'Delete 1 message'
                : `Delete ${userMessages.length} messages`;
            row.appendChild(checkbox);
            row.appendChild(label);
            dialog.appendChild(row);
        }

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-actions';
        // Dialog has padding-bottom: 24px; absorb 12px of it so the
        // distance below the buttons matches the 12px above them.
        buttons.style.marginBottom = '-12px';
        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn warning-text-action';
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(cancelBtn);
        const okBtn = document.createElement('button');
        okBtn.className = 'clear-dialog-btn warning-text-action';
        okBtn.style.color = 'var(--error-text)';
        okBtn.textContent = 'Continue';
        okBtn.addEventListener('click', () => {
            overlay.remove();
            this.protocol.removeFromRoom(conv.uuid, member.jid);
            if (checkbox && checkbox.checked) {
                for (const m of userMessages) {
                    try { this.protocol.moderateMessage(m.uuid, conv.uuid); } catch {}
                }
            }
            setTimeout(() => this._refreshDetailsQuietly(), 1000);
        });
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    // Mirrors Android's BlockContactDialog: title varies on stranger /
    // per-message-report flavour, body asks confirmation with the JID, and
    // an optional "Report as spam" checkbox shows only when the server
    // advertises XEP-0377. When invoked from a specific received message,
    // the checkbox is auto-checked and locked (matching Android), so the
    // stanza-id is always reported alongside the block.
    _showBlockContactDialog(conv, opts) {
        const o = opts || {};
        const isStranger = !!o.isStranger;
        const hasSpamReporting = !!o.hasSpamReporting;
        const serverMsgId = o.serverMsgId || null;
        const onBlocked = o.onBlocked || null;
        const jid = conv.jid || conv.name || '';

        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        const titleEl = document.createElement('h3');
        if (serverMsgId) {
            titleEl.textContent = 'Report spam and block spammer';
        } else if (isStranger) {
            titleEl.textContent = 'Block stranger';
        } else {
            titleEl.textContent = 'Block contact';
        }
        titleEl.style.marginBottom = '12px';
        dialog.appendChild(titleEl);

        const msg = document.createElement('p');
        const prefix = document.createTextNode('Would you like to block ');
        const jidEl = document.createElement('b');
        jidEl.textContent = jid;
        const suffix = document.createTextNode(' from sending you messages?');
        msg.appendChild(prefix);
        msg.appendChild(jidEl);
        msg.appendChild(suffix);
        dialog.appendChild(msg);

        let reportCheckbox = null;
        if (hasSpamReporting) {
            const row = document.createElement('label');
            row.style.cssText = 'display:flex;align-items:center;gap:8px;margin-top:12px;margin-bottom:12px;cursor:pointer;';
            reportCheckbox = document.createElement('input');
            reportCheckbox.type = 'checkbox';
            if (serverMsgId) {
                reportCheckbox.checked = true;
                reportCheckbox.disabled = true;
                row.style.cursor = 'default';
            }
            const label = document.createElement('span');
            label.textContent = 'Report as spam';
            row.appendChild(reportCheckbox);
            row.appendChild(label);
            dialog.appendChild(row);
        }

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-actions';
        buttons.style.marginBottom = '-12px';
        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn warning-text-action';
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(cancelBtn);
        const okBtn = document.createElement('button');
        okBtn.className = 'clear-dialog-btn warning-text-action';
        okBtn.style.color = 'var(--error-text)';
        okBtn.textContent = 'Block';
        okBtn.addEventListener('click', () => {
            overlay.remove();
            const reportSpam = !!(reportCheckbox && reportCheckbox.checked);
            this.protocol.blockContact(conv.uuid, reportSpam, serverMsgId);
            if (onBlocked) onBlocked();
        });
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    _confirmEx(title, message, cancelLabel, confirmLabel, onConfirm, confirmColor) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const titleEl = document.createElement('h3');
        titleEl.textContent = title;
        titleEl.style.marginBottom = '12px';
        dialog.appendChild(titleEl);
        const msg = document.createElement('p');
        msg.textContent = message;
        msg.style.marginBottom = '16px';
        dialog.appendChild(msg);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancelBtn = Object.assign(document.createElement('button'), { textContent: cancelLabel, className: 'clear-dialog-btn' });
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.addEventListener('click', () => overlay.remove());
        buttons.appendChild(cancelBtn);
        const okBtn = Object.assign(document.createElement('button'), { textContent: confirmLabel, className: 'clear-dialog-btn' });
        okBtn.style.color = confirmColor || 'var(--primary)';
        okBtn.addEventListener('click', () => { overlay.remove(); onConfirm(); });
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
    }

    /**
     * Inline edit affordance for the group details page — pen → X → save.
     * Mirrors Android's ConferenceDetailsActivity.editMucNameButton state
     * machine: idle shows the pen, tap → field becomes input + X, type a
     * change → X becomes save (check), Save commits via {opts.onSave}.
     */
    /**
     * Unified inline editor for the group header (name + subject). One pen
     * icon, placed on the field that owns the controls based on permission:
     *
     *   - canEditName && canEditSubject  → pen on the name; tap reveals
     *     inputs for BOTH and the X/save icons stay on the name.
     *   - canEditSubject only            → pen on the subject; tap reveals
     *     only the subject input; X/save sit on the subject.
     *   - canEditName only (rare)        → pen on the name, name-only input.
     *   - neither                        → no pen.
     *
     * Save commits whichever fields have actually changed; cancel reverts
     * every field to the pre-edit value.
     *
     * Mirrors Android's ConferenceDetailsActivity.editMucNameButton, where
     * a single ImageButton toggles the whole muc_editor container's
     * visibility and switches its icon based on the typed-state diff.
     */
    _wireGroupHeaderEditor(opts) {
        const nameDisplay = document.getElementById(opts.name.displayId);
        const nameInput = document.getElementById(opts.name.inputId);
        const nameBtn = document.getElementById(opts.name.editBtnId);
        const subjDisplay = document.getElementById(opts.subject.displayId);
        const subjInput = document.getElementById(opts.subject.inputId);
        const subjBtn = document.getElementById(opts.subject.editBtnId);
        if (!nameDisplay || !subjDisplay) return;

        // If the user is mid-edit (input has focus), don't clobber their
        // typing on a background re-render. They'll get the fresh values
        // on the next idle re-wire.
        if (document.activeElement === nameInput) return;
        if (document.activeElement === subjInput) return;

        const canEditName = !!opts.canEditName;
        const canEditSubject = !!opts.canEditSubject;
        // Pen on name when name is editable (alone or together with subject);
        // otherwise on the subject. Whichever button is the "control" drives
        // edit mode for every editable field.
        const controlOnName = canEditName;
        const controlBtn = controlOnName ? nameBtn : subjBtn;
        const otherBtn = controlOnName ? subjBtn : nameBtn;

        let originalName = opts.name.value || '';
        let originalSubject = opts.subject.value || '';
        const subjectFallback = opts.subject.displayFallback || '';

        // Hide everything edit-related first; show pieces below by mode.
        nameInput.style.display = 'none';
        subjInput.style.display = 'none';
        nameInput.onkeydown = nameInput.oninput = nameInput.onblur = null;
        subjInput.onkeydown = subjInput.oninput = subjInput.onblur = null;
        nameBtn.style.display = 'none';
        subjBtn.style.display = 'none';
        nameBtn.onclick = null;
        subjBtn.onclick = null;
        if (otherBtn) otherBtn.style.display = 'none';
        // Balance spacer mirrors the button: shown when its row has a pen,
        // hidden otherwise. Keeps the text/input at the true row center.
        const nameBalance = nameBtn.parentElement?.querySelector('.details-inline-balance');
        const subjBalance = subjBtn.parentElement?.querySelector('.details-inline-balance');
        if (nameBalance) nameBalance.style.display = 'none';
        if (subjBalance) subjBalance.style.display = 'none';

        nameDisplay.style.display = '';
        nameDisplay.textContent = originalName;
        subjDisplay.style.display = '';
        subjDisplay.textContent = originalSubject || subjectFallback;

        if (!canEditName && !canEditSubject) return;

        // SVG paths taken verbatim from Android ic_edit_24dp / ic_cancel_24dp
        // / ic_save_24dp so the three states look identical to the phone.
        const PEN = '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z"/></svg>';
        const X = '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M12,2C6.47,2 2,6.47 2,12s4.47,10 10,10 10,-4.47 10,-10S17.53,2 12,2zM17,15.59L15.59,17 12,13.41 8.41,17 7,15.59 10.59,12 7,8.41 8.41,7 12,10.59 15.59,7 17,8.41 13.41,12 17,15.59z"/></svg>';
        const SAVE = '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M17,3L5,3c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2L21,7l-4,-4zM12,19c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3 3,1.34 3,3 -1.34,3 -3,3zM15,9L5,9L5,5h10v4z"/></svg>';

        controlBtn.style.display = '';
        // Show the balance spacer paired with the visible button.
        const controlBalance = controlBtn.parentElement?.querySelector('.details-inline-balance');
        if (controlBalance) controlBalance.style.display = '';

        let editing = false;

        const nameDiff = () => canEditName && nameInput.value !== originalName;
        const subjectDiff = () => canEditSubject && subjInput.value !== originalSubject;
        const anyDiff = () => nameDiff() || subjectDiff();

        const refreshIcon = () => {
            if (!editing) {
                controlBtn.innerHTML = PEN;
                controlBtn.setAttribute('aria-label', 'Edit');
                controlBtn.title = 'Edit';
                return;
            }
            const changed = anyDiff();
            controlBtn.innerHTML = changed ? SAVE : X;
            controlBtn.setAttribute('aria-label', changed ? 'Save' : 'Cancel');
            controlBtn.title = changed ? 'Save' : 'Cancel';
        };

        const setIdle = () => {
            editing = false;
            if (canEditName) {
                nameInput.style.display = 'none';
                nameDisplay.style.display = '';
                nameDisplay.textContent = originalName;
            }
            if (canEditSubject) {
                subjInput.style.display = 'none';
                subjDisplay.style.display = '';
                subjDisplay.textContent = originalSubject || subjectFallback;
            }
            refreshIcon();
        };

        const setEditing = () => {
            editing = true;
            if (canEditName) {
                nameInput.value = originalName;
                nameInput.placeholder = opts.name.placeholder || '';
                nameDisplay.style.display = 'none';
                nameInput.style.display = '';
            }
            if (canEditSubject) {
                subjInput.value = originalSubject;
                subjInput.placeholder = opts.subject.placeholder || '';
                subjDisplay.style.display = 'none';
                subjInput.style.display = '';
            }
            refreshIcon();
            const focusTarget = canEditName ? nameInput : subjInput;
            setTimeout(() => { focusTarget.focus(); focusTarget.select(); }, 0);
        };

        const trySave = () => {
            if (canEditName && nameDiff()) {
                const next = nameInput.value;
                const ok = opts.name.onSave(next);
                if (ok !== false) originalName = next;
            }
            if (canEditSubject && subjectDiff()) {
                const next = subjInput.value;
                const ok = opts.subject.onSave(next);
                if (ok !== false) originalSubject = next;
            }
            setIdle();
        };

        // Debounce ghost-clicks. Mobile touch can synthesise a duplicate
        // click ~50ms after the first; without this, tapping X to cancel
        // would fire twice — first setIdle (closes), second !editing branch
        // (reopens). 200ms is enough to swallow the ghost without feeling
        // unresponsive on rapid intentional re-taps.
        let lastClickAt = 0;
        controlBtn.onclick = (e) => {
            e.preventDefault();
            e.stopPropagation();
            const now = Date.now();
            if (now - lastClickAt < 200) return;
            lastClickAt = now;
            if (!editing) { setEditing(); return; }
            if (anyDiff()) trySave();
            else setIdle();
        };

        const onInput = () => refreshIcon();
        const onKeyDown = (e) => {
            if (e.key === 'Escape') { setIdle(); }
            else if (e.key === 'Enter') { e.preventDefault(); trySave(); }
        };
        // Deliberately NO onBlur handler — losing focus by tapping outside
        // the inputs must not close the editor. Only the X/save button
        // (or Esc/Enter) ends an edit session.
        if (canEditName) {
            nameInput.oninput = onInput;
            nameInput.onkeydown = onKeyDown;
        }
        if (canEditSubject) {
            subjInput.oninput = onInput;
            subjInput.onkeydown = onKeyDown;
        }

        setIdle();
    }

    _prompt(label, defaultValue, onSubmit, opts) {
        document.querySelector('.clear-dialog-overlay')?.remove();
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        const labelEl = document.createElement('label');
        labelEl.textContent = label;
        labelEl.style.cssText = 'font-size:14px;margin-bottom:8px;display:block;';
        dialog.appendChild(labelEl);
        const input = document.createElement('input');
        input.type = 'text';
        input.value = defaultValue || '';
        input.style.cssText = 'width:100%;padding:10px;border:1px solid var(--surface-variant);border-radius:8px;margin-bottom:16px;font-size:14px;background:var(--surface);color:var(--on-surface);box-sizing:border-box;';
        dialog.appendChild(input);
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        if (opts?.showClear && defaultValue) {
            const clearBtn = Object.assign(document.createElement('button'), { textContent: 'Clear', className: 'clear-dialog-btn' });
            clearBtn.style.color = 'var(--error-text)';
            clearBtn.addEventListener('click', () => { overlay.remove(); onSubmit(''); });
            buttons.appendChild(clearBtn);
        }
        const cancelBtn = Object.assign(document.createElement('button'), { textContent: 'Cancel', className: 'clear-dialog-btn' });
        cancelBtn.style.color = 'var(--text-muted)';
        cancelBtn.addEventListener('click', () => overlay.remove());
        const okBtn = Object.assign(document.createElement('button'), { textContent: 'Confirm', className: 'clear-dialog-btn' });
        okBtn.style.color = 'var(--primary)';
        okBtn.addEventListener('click', () => { overlay.remove(); onSubmit(input.value); });
        input.addEventListener('keydown', (e) => { if (e.key === 'Enter') okBtn.click(); });
        buttons.appendChild(cancelBtn);
        buttons.appendChild(okBtn);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) overlay.remove(); });
        document.body.appendChild(overlay);
        input.focus();
        input.select();
    }

    _showClearHistoryDialog(conv) {
        // Remove existing dialog
        document.querySelector('.clear-dialog-overlay')?.remove();

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';

        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';

        const title = document.createElement('h3');
        title.textContent = 'Clear history';
        dialog.appendChild(title);

        const msg = document.createElement('p');
        msg.textContent = 'This will delete all messages in this conversation.';
        dialog.appendChild(msg);

        const checkRow = document.createElement('label');
        checkRow.className = 'clear-dialog-check';
        const checkbox = document.createElement('input');
        checkbox.type = 'checkbox';
        checkRow.appendChild(checkbox);
        checkRow.appendChild(document.createTextNode(' Also close this conversation'));
        dialog.appendChild(checkRow);

        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';

        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());

        const confirmBtn = document.createElement('button');
        confirmBtn.className = 'clear-dialog-btn confirm';
        confirmBtn.textContent = 'Clear';
        confirmBtn.addEventListener('click', async () => {
            const archive = checkbox.checked;
            this.protocol.clearHistory(conv.uuid, archive);
            overlay.remove();
            // Clear ALL local caches so old messages don't flash on re-entry
            this.store.removeConv(conv.uuid);
            try { await this.cache?.storeMessages(conv.uuid, []); } catch {}
            // Also wipe from IndexedDB by conversation index
            try {
                const tx = this.cache?.db?.transaction('messages', 'readwrite');
                if (tx) {
                    const store = tx.objectStore('messages');
                    const idx = store.index('conversation');
                    const req = idx.openCursor(IDBKeyRange.only(conv.uuid));
                    req.onsuccess = (e) => {
                        const cursor = e.target.result;
                        if (cursor) { cursor.delete(); cursor.continue(); }
                    };
                }
            } catch {}
            if (archive) {
                this.showConversationList();
            } else {
                if (this.chatView) {
                    this.chatView.setMessages([]);
                }
            }
            this.loadConversations();
        });

        buttons.appendChild(cancelBtn);
        buttons.appendChild(confirmBtn);
        dialog.appendChild(buttons);

        overlay.appendChild(dialog);
        overlay.addEventListener('click', (e) => {
            if (e.target === overlay) overlay.remove();
        });
        document.body.appendChild(overlay);
    }

    _showChatMoreOptions(conv) {
        document.querySelector('.conv-ctx-menu')?.remove();
        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        const items = [];

        // Pin / Unpin — delegate to convList.onPin so the sidebar
        // re-sorts immediately (kebab path was previously updating
        // local state without triggering convList.update, leaving the
        // pin order stale until the next push)
        items.push({
            icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M14 4v5c0 1.12.37 2.16 1 3H9c.65-.86 1-1.9 1-3V4h4m3-2H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3V4h1c.55 0 1-.45 1-1s-.45-1-1-1z"/></svg>',
            label: conv.pinned ? 'Unpin from top' : 'Pin to top',
            action: () => {
                if (this.convList?.onPin) this.convList.onPin(conv);
            }
        });

        // Disable/Enable notifications — same delegation so the bell
        // indicator and any list-side affordances refresh immediately
        if (conv.muted) {
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 22c1.1 0 2-.9 2-2h-4c0 1.1.89 2 2 2zm6-6v-5c0-3.07-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.63 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z"/></svg>',
                label: 'Enable notifications',
                action: () => {
                    if (this.convList?.onMute) this.convList.onMute(conv, 0);
                }
            });
        } else {
            items.push({
                icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 22c1.1 0 2-.9 2-2h-4c0 1.1.9 2 2 2zm0-19.5c-.83 0-1.5.67-1.5 1.5v.68C7.63 5.36 6 7.93 6 11v5l-2 2v1h16v-1l-2-2v-5c0-3.07-1.63-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5zM9.29 4.04L7.86 2.61A9.985 9.985 0 0 0 2.1 8.44l1.98.22a8.01 8.01 0 0 1 5.21-4.62zm9.83 4.4l1.98-.22a9.985 9.985 0 0 0-5.76-5.83l-1.43 1.43a8.01 8.01 0 0 1 5.21 4.62z"/></svg>',
                label: 'Disable notifications',
                action: () => this._showMuteOptions(conv)
            });
        }

        // Clear history
        items.push({
            icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM8 9h8v10H8V9zm7.5-5l-1-1h-5l-1 1H5v2h14V4z"/></svg>',
            label: 'Clear history',
            action: () => this._showClearHistoryDialog(conv)
        });

        // Close chat — last entry to mirror the Android layout (where
        // it sits inside More options just before Custom background).
        items.push({
            icon: '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M20.54 5.23l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.16.55L3.46 5.23C3.17 5.57 3 6.02 3 6.5V19c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V6.5c0-.48-.17-.93-.46-1.27zM12 17.5L6.5 12H10v-2h4v2h3.5L12 17.5zM5.12 5l.81-1h12l.94 1H5.12z"/></svg>',
            label: 'Close chat',
            action: () => {
                this._archiveAndRemove(conv);
                this.showConversationList();
            }
        });

        for (const item of items) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item';
            el.textContent = item.label;
            el.addEventListener('click', () => { menu.remove(); item.action(); });
            menu.appendChild(el);
        }

        const btn = document.getElementById('chat-kebab');
        const rect = btn.getBoundingClientRect();
        menu.style.position = 'fixed';
        menu.style.top = rect.bottom + 'px';
        menu.style.right = (window.innerWidth - rect.right) + 'px';
        document.body.appendChild(menu);
        setTimeout(() => {
            const close = (ev) => { if (!menu.contains(ev.target)) { menu.remove(); document.removeEventListener('click', close); } };
            document.addEventListener('click', close);
        }, 10);
    }

    _showMuteOptions(conv) {
        document.querySelector('.conv-ctx-menu')?.remove();
        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';

        const options = [
            { label: '30 minutes', duration: 30 * 60 * 1000 },
            { label: '1 hour', duration: 60 * 60 * 1000 },
            { label: '8 hours', duration: 8 * 60 * 60 * 1000 },
            { label: '1 day', duration: 24 * 60 * 60 * 1000 },
            { label: '7 days', duration: 7 * 24 * 60 * 60 * 1000 },
            { label: 'Forever', duration: 10 * 365 * 24 * 60 * 60 * 1000 },
        ];

        for (const opt of options) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item';
            el.textContent = opt.label;
            el.addEventListener('click', () => {
                menu.remove();
                // Route through convList.onMute so the optimistic
                // mutedTill update + sidebar re-render happen together,
                // instead of waiting for loadConversations() to round-
                // trip through the phone.
                if (this.convList?.onMute) this.convList.onMute(conv, opt.duration);
                else {
                    this.protocol.muteConversation(conv.uuid, opt.duration);
                    conv.muted = true;
                }
            });
            menu.appendChild(el);
        }

        const btn = document.getElementById('chat-kebab');
        const rect = btn.getBoundingClientRect();
        menu.style.right = (window.innerWidth - rect.right) + 'px';
        menu.style.top = rect.bottom + 4 + 'px';
        menu.style.left = 'auto';
        document.body.appendChild(menu);

        this._closeMenuOnOutsideClick(menu, () => menu.remove());
    }

    /**
     * Multi-select invite picker for groups — same modal shape as the forward
     * picker, but pointed at protocol.inviteToGroup. Shown from the Members
     * card's invite button and from the kebab menu's "Invite contact" entry.
     * Skips contacts already in the room and the user's own JID.
     */
    async _showInvitePicker(conv) {
        if (!this.protocol) return;

        // The phone returns an already-filtered invitable list (roster minus
        // existing members minus self), so there's no client-side member
        // reconciliation here. We render only once that single response lands —
        // never a cached roster first — so existing members can't flash into
        // the list and then vanish a beat later.

        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        overlay.style.zIndex = '800';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = '420px';
        dialog.style.maxHeight = '70vh';
        dialog.style.display = 'flex';
        dialog.style.flexDirection = 'column';

        const title = document.createElement('p');
        title.style.fontWeight = '600';
        title.style.marginBottom = '8px';
        title.textContent = 'Invite to ' + (conv.name || conv.jid);
        dialog.appendChild(title);

        const search = document.createElement('input');
        search.type = 'text';
        search.placeholder = 'Search contacts...';
        search.style.cssText = 'width:100%;box-sizing:border-box;padding:8px 12px;border:1px solid rgba(255,255,255,0.2);border-radius:20px;font-size:14px;background:rgba(255,255,255,0.1);color:#fff;outline:none;margin-bottom:8px;';
        dialog.appendChild(search);

        const list = document.createElement('div');
        list.style.cssText = 'overflow-y:auto;flex:1;';
        dialog.appendChild(list);

        const selected = new Set();
        // Populated by the single invitableContacts response below. Until it
        // lands the list shows a loading placeholder (see renderLoading).
        let contacts = null;

        const renderLoading = () => {
            list.innerHTML = '';
            const loading = document.createElement('div');
            loading.style.cssText = 'padding:16px 4px;color:var(--on-surface-variant);text-align:center;';
            loading.textContent = 'Loading…';
            list.appendChild(loading);
        };

        const renderList = (query) => {
            list.innerHTML = '';
            const q = (query || '').toLowerCase();
            let any = false;
            for (const c of (contacts || [])) {
                const jid = c.jid;
                if (!jid) continue;
                const name = c.name || jid;
                if (q && !name.toLowerCase().includes(q) && !jid.toLowerCase().includes(q)) continue;
                any = true;
                const row = document.createElement('div');
                row.style.cssText = 'display:flex;align-items:center;padding:10px 4px;cursor:pointer;border-radius:8px;gap:10px;';
                if (selected.has(jid)) row.style.background = 'rgba(0,130,104,0.2)';
                const avatar = document.createElement('div');
                avatar.style.cssText = 'width:36px;height:36px;border-radius:50%;flex-shrink:0;display:flex;align-items:center;justify-content:center;font-size:14px;color:#fff;';
                this._paintAvatar(avatar, c, name, jid || name);
                row.appendChild(avatar);
                const labelCol = document.createElement('div');
                labelCol.style.cssText = 'flex:1;display:flex;flex-direction:column;min-width:0;';
                const nameLine = document.createElement('span');
                nameLine.style.cssText = 'font-size:15px;color:var(--on-surface);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;';
                nameLine.textContent = name;
                labelCol.appendChild(nameLine);
                if (jid && jid !== name) {
                    const jidLine = document.createElement('span');
                    jidLine.style.cssText = 'font-size:12px;color:var(--on-surface-variant);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;';
                    jidLine.textContent = jid;
                    labelCol.appendChild(jidLine);
                }
                row.appendChild(labelCol);
                if (selected.has(jid)) {
                    const check = document.createElement('span');
                    check.textContent = '✓';
                    check.style.color = 'var(--primary)';
                    row.appendChild(check);
                }
                row.addEventListener('click', () => {
                    if (selected.has(jid)) selected.delete(jid);
                    else selected.add(jid);
                    renderList(search.value);
                    sendBtn.style.display = selected.size > 0 ? '' : 'none';
                    sendBtn.textContent = 'Invite (' + selected.size + ')';
                });
                list.appendChild(row);
            }
            if (!any) {
                const empty = document.createElement('div');
                empty.style.cssText = 'padding:16px 4px;color:var(--on-surface-variant);text-align:center;';
                empty.textContent = 'No contacts to invite';
                list.appendChild(empty);
            }
        };
        renderLoading();
        search.addEventListener('input', () => {
            // Ignore typing until the list has actually loaded.
            if (contacts) renderList(search.value);
        });

        const btnRow = document.createElement('div');
        btnRow.className = 'clear-dialog-actions';
        btnRow.style.marginTop = '12px';
        const cancelBtn = document.createElement('button');
        cancelBtn.className = 'clear-dialog-btn';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => overlay.remove());
        const sendBtn = document.createElement('button');
        sendBtn.className = 'clear-dialog-btn';
        sendBtn.style.cssText = 'background:var(--primary);color:#fff;display:none;';
        sendBtn.textContent = 'Invite';
        sendBtn.addEventListener('click', () => {
            for (const jid of selected) {
                try { this.protocol.inviteToGroup(conv.uuid, jid); } catch {}
            }
            overlay.remove();
        });
        btnRow.appendChild(cancelBtn);
        btnRow.appendChild(sendBtn);
        dialog.appendChild(btnRow);

        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
        setTimeout(() => search.focus(), 0);

        // One roundtrip: the phone computes the invitable list (roster minus
        // current members minus self) using its live MUC state, so it's always
        // fresh and correct regardless of what we've cached locally.
        this.protocol.fetchInvitableContacts(conv.uuid).then(data => {
            if (!overlay.isConnected) return;
            contacts = (data?.contacts || []).slice()
                    .sort((a, b) => (a.name || a.jid).localeCompare(b.name || b.jid));
            renderList(search.value);
        }).catch(err => {
            console.error('Failed to load invite picker data:', err);
            if (!overlay.isConnected) return;
            contacts = [];
            renderList(search.value);
        });
    }

    showConversationList() {
        this.state.set('currentConversation', null);
        if (this.convList) this.convList.activeUuid = null;
        localStorage.removeItem('lastConvUuid');
        if (this.chatView) this.chatView.showTyping(false);
        this._cancelInflightMedia();
        if (window.innerWidth <= 853) {
            // Mobile: hide chat, show list
            document.getElementById('chat-view').style.display = 'none';
        } else {
            // Desktop: show empty state in chat panel — but only if no other
            // right-pane (contact picker, contact details) is occupying it.
            document.getElementById('chat-view').style.display = 'none';
            const picker = document.getElementById('contact-picker');
            const details = document.getElementById('contact-details');
            const otherPaneOpen = (picker && picker.style.display !== 'none')
                    || (details && details.style.display !== 'none');
            if (!otherPaneOpen) {
                document.getElementById('chat-empty').style.display = 'flex';
            }
        }
        // Deselect in sidebar
        document.querySelectorAll('.conversation-item.active')
            .forEach(el => el.classList.remove('active'));
        this.loadConversations();
    }

    disconnect() {
        this._intentionalDisconnect = true;
        try { this.protocol?.endSession(); } catch { /* local teardown still happens */ }
        // Defer the local teardown so the bufferedEnd / end envelope has
        // a chance to flush out the WS send buffer before _destroySession
        // closes the connection. Without this, the relay may never see
        // the bufferedEnd, and the phone-side session row never gets the
        // signal that the browser signed out.
        setTimeout(() => this._destroySession('Session successfully ended.'), 200);
    }

    async _cleanup() {
        // Dismiss media/video viewer and story viewer if open
        if (document.getElementById('image-viewer')?.style.display !== 'none') {
            try { this.closeImageViewer(); } catch {}
        }
        const storyViewer = document.getElementById('story-viewer');
        if (storyViewer) storyViewer.style.display = 'none';
        if (this._reconnectTimer) {
            clearTimeout(this._reconnectTimer);
            this._reconnectTimer = null;
        }
        if (this._qrReconnectTimer) {
            clearTimeout(this._qrReconnectTimer);
            this._qrReconnectTimer = null;
        }
        // Reset the session-expiry clock on teardown. Otherwise a fresh pair
        // after signing out during a long "waiting for your phone" inherits the
        // OLD session's countdown (persisted in localStorage): the new session
        // is then judged "expired" on its first reconnect blip and destroyed —
        // the "signed out → scan new QR → 'session expired', must delete the
        // device and rescan" bug. A brand-new pair must start with a clean clock.
        this._reconnectStartedAt = null;
        try { localStorage.removeItem('companion-reconnect-started-at'); } catch {}
        this._reconnectAttempt = 0;
        this._failureMode = null;
        this._clearOfflineSafetyRetry();
        if (this.connection) {
            // Null the handlers first: the QR-mode onClose (set by
            // connectToPhone after _showQrCode) re-schedules connectToPhone
            // on every close, so if _cleanup is what's triggering the
            // close — e.g. _destroySession is about to rebuild the QR
            // itself — letting that handler fire produces a duplicate
            // pairing socket per 3s tick.
            this.connection.onClose = null;
            this.connection.onMessage = null;
            this.connection.disconnect();
            this.connection = null;
        }
        this.protocol = null;

        // Reset UI/state SYNCHRONOUSLY before any await — _destroySession
        // calls _cleanup() without awaiting and then immediately fires
        // connectToPhone() for a fresh QR. If banner/view resets sat
        // after the cache-wipe awaits, the new QR rendered while the
        // stale "Reconnecting…" banner was still visible (and the
        // app-container was still blurred), until the user refreshed.
        this.state.set('paired', false);
        this._transitionConnState('idle', 'cleanup');
        this.state.set('currentConversation', null);
        this.state.set('conversations', []);
        document.getElementById('chat-view').style.display = 'none';
        document.getElementById('chat-empty').style.display = 'none';
        if (this.chatView) this.chatView.setMessages([]);
        this._drafts = {};
        if (this.convList) this.convList.update([]);
        this._showReconnectBanner(false);

        // Wipe all stored data — sync portions first, then async storage.
        this.store.clear();
        this._detailsCache = {};
        // Revoke in-memory media blob URLs so the decrypted image/video bytes
        // they reference are released now (not just on the next reload) and
        // can't be reopened from a lingering object URL.
        try {
            for (const k in (this._mediaBlobCache || {})) {
                try { URL.revokeObjectURL(this._mediaBlobCache[k]?.blobUrl); } catch {}
            }
        } catch {}
        this._mediaBlobCache = {};
        this._mediaBlobOrder = [];
        // Drop cached avatar blob URLs from memory too (disk copies go via wipeAll).
        try { this.avatarCache?.clear(); } catch {}
        // Drop the roster cache so a fresh pairing doesn't briefly show the
        // previous account's contacts (the disk copy is wiped by wipeAll below).
        this._contacts = [];
        this._groups = [];
        this._contactsLoadedAt = 0;
        if (this._prefetchedConvs) this._prefetchedConvs.clear();
        localStorage.clear();
        try { sessionStorage.clear(); } catch {}
        try { await this.cache.wipeAll(); } catch { /* ignore */ }
        // Clear service worker caches
        if ('caches' in window) {
            const keys = await caches.keys();
            await Promise.all(keys.map(k => caches.delete(k)));
        }
    }

    // ===== UTILITIES =====

    async _showQrCode(data) {
        const canvas = document.getElementById('qr-canvas');
        if (!window.QRCode) return;
        // Render off-screen and atomically swap pixels in. QRCode.toCanvas
        // wipes the destination canvas before redrawing, which on the 30s
        // rotation tick produced a visible blank flash. Doing it via an
        // off-DOM buffer keeps the visible canvas painted at all times.
        const buf = document.createElement('canvas');
        await QRCode.toCanvas(buf, data, {
            width: 512, margin: 2,
            errorCorrectionLevel: 'L',
            color: { dark: '#000000', light: '#ffffff' }
        });
        // Setting width/height clears the canvas, so only do it on first
        // render (when dimensions don't match yet). Subsequent rotations
        // keep the existing pixels until drawImage overwrites them.
        if (canvas.width !== buf.width || canvas.height !== buf.height) {
            canvas.width = buf.width;
            canvas.height = buf.height;
        }
        canvas.getContext('2d').drawImage(buf, 0, 0);
        canvas.style.width = '256px';
        canvas.style.height = '256px';
        canvas.style.imageRendering = 'pixelated';
        canvas.style.borderRadius = '16px';
        canvas.classList.add('visible');
    }

    // ===== CALLING =====

    _handleIncomingCall(data) {
        // Drop events older than the phone-side ringing timeout (BUSY_TIME_OUT
        // is 30s on Android — give 45s of slack). A late event is definitionally
        // dead; replaying it would just ring spuriously.
        if (data.timestamp && Date.now() - data.timestamp > 45000) {
            return;
        }
        // Persistent dedup so a reconnect-driven catch-up replay can't
        // re-ring a sessionId we've already seen. In-memory _incomingCall
        // resets on accept/reject/page reload; localStorage entry survives
        // across reconnects within a 5-min TTL.
        if (this._isStaleCall(data.sessionId)) {
            return;
        }
        // If we already have this call, just update SDP if it arrived
        if (this._incomingCall && this._incomingCall.sessionId === data.sessionId) {
            if (data.sdp && !this._incomingCall.sdp) {
                this._incomingCall.sdp = data.sdp;
            }
            return;
        }
        // Clean up any previous call
        if (this._callManager) {
            this._callManager.hangup();
            this._callManager = null;
        }
        if (this._callTimer) { clearInterval(this._callTimer); this._callTimer = null; }
        // Cleanup only — a new call is about to cover the chat with the ringing
        // overlay, so don't spend a metered round-trip refilling a thread the
        // user won't see (the call-end reveal paths pass the default true).
        this._restoreChatFromCall(false);
        this._incomingCall = data;
        const overlay = document.getElementById('call-incoming');
        const avatar = document.getElementById('call-incoming-avatar');
        const name = document.getElementById('call-incoming-name');
        const type = document.getElementById('call-incoming-type');
        const displayName = data.fromName || data.from;
        name.textContent = displayName;
        type.textContent = data.media?.includes('video') ? 'Video Call' : 'Voice Call';
        avatar.textContent = displayName.charAt(0).toUpperCase();
        avatar.style.backgroundColor = avatarColor(displayName);
        overlay.style.display = 'flex';
        // Show silence button for new call
        const silenceBtn = document.getElementById('call-silence-btn');
        if (silenceBtn) silenceBtn.style.display = '';
        // Mark this sessionId as seen so any replay can't ring again.
        this._rememberSeenCall(data.sessionId);
        // Play ringtone (loops until answered/rejected). Loop is enabled
        // here (not at construction) so the unlock probe never gets near
        // a looping element.
        if (this._audioUnlocked) {
            try {
                this._ringtone.loop = true;
                this._ringtone.currentTime = 0;
                this._ringtone.play()?.catch(() => {});
            } catch {}
        }
        // 30-second ringing timeout (matching Android's BUSY_TIME_OUT)
        clearTimeout(this._ringingTimeout);
        this._ringingTimeout = setTimeout(() => {
            if (this._incomingCall) {
                this._rejectIncomingCall();
            }
        }, 30000);
    }

    async _acceptIncomingCall() {
        const data = this._incomingCall;
        if (!data) return;
        const isVideo = data.media?.includes('video');
        // Request mic permission upfront before accepting — camera is optional
        // (allows answering video calls without a camera; caller's video still received)
        try {
            const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
            stream.getTracks().forEach(t => t.stop());
        } catch (e) {
            console.warn('Media permission denied:', e);
            this._showToast('Microphone permission is required for calls');
            return;
        }
        clearTimeout(this._ringingTimeout);
        document.getElementById('call-incoming').style.display = 'none';
        try { this._soundIn?.pause(); this._soundIn.currentTime = 0; if (this._ringtone) { this._ringtone.pause(); this._ringtone.loop = false; this._ringtone.currentTime = 0; this._ringtone.volume = 0.7; } } catch {}
        this._callConversationUuid = data.conversation || null;

        // Switch to the caller's conversation
        let callerConv = null;
        if (data.conversation) {
            callerConv = (this.state.conversations || []).find(c => c.uuid === data.conversation);
        }
        if (!callerConv && data.from) {
            const bareJid = data.from.split('/')[0];
            callerConv = (this.state.conversations || []).find(c => c.jid === bareJid);
            if (callerConv) this._callConversationUuid = callerConv.uuid;
        }
        // Show call UI FIRST, then open conversation in background
        this._showActiveCallUI(data.fromName || data.from);

        if (callerConv) {
            this._callUIActive = true;
            // Load conversation — retry once on failure
            const loadConv = () => this.openConversation(callerConv, true).catch(() => {
                setTimeout(() => this.openConversation(callerConv, true).catch(() => {}), 2000);
            }).finally(() => {
                if (this._callUIActive) {
                    document.getElementById('call-active').style.display = 'flex';
                    document.getElementById('messages').style.display = 'none';
                    document.getElementById('date-float-pill').style.display = 'none'; // don't let the floating date pill stick over the call view
                    document.querySelector('.compose')?.style.setProperty('display', 'none');
                }
            });
            loadConv();
        }

        // Step 1: Request ICE servers early (before proceed, so they're ready when SDP arrives)
        let iceServers = [];
        const icePromise = new Promise(resolve => {
            this._pendingIceServersResolve = resolve;
            setTimeout(() => resolve(null), 5000);
        });
        this.protocol.requestIceServers();

        // Step 2: Tell phone to send proceed (for JMI flow)
        this.protocol.acceptCall(data.sessionId, '');

        // Step 3: Wait for SDP offer to arrive
        if (!data.sdp) {
            for (let i = 0; i < 40; i++) {
                await new Promise(r => setTimeout(r, 250));
                if (data.sdp) break;
            }
        }
        if (!data.sdp) {
            console.error('No SDP received for incoming call after accept');
            this._incomingCall = null;
            this._handleCallTerminated({ reason: 'error' });
            return;
        }
        try {
            // Step 4: Get ICE/TURN servers (requested early, should be ready now)
            try {
                const iceData = await icePromise;
                if (iceData?.iceServers) iceServers = iceData.iceServers;
            } catch {}

            // Step 4: Create CallManager and set up WebRTC
            this._callManager = new CallManager();
            this._callManager.sessionId = data.sessionId;
            this._callManager.onIceCandidate = (candidate) => {
                this.protocol.sendCallIceCandidate(data.sessionId, candidate.candidate, candidate.sdpMid, candidate.sdpMLineIndex);
            };
            const isVideo = data.media?.includes('video');
            this._callManager.onRemoteStream = (stream) => {
                // Always attach remote stream for audio playback
                const remoteVideo = document.getElementById('remote-video');
                remoteVideo.srcObject = stream;
                if (this._callManager?.isVideo) {
                    remoteVideo.style.display = 'block';
                }
            };
            this._callManager.onStateChange = (state) => this._updateCallUI(state);
            // Screen share can be enabled mid-call by the answerer; wire the
            // native "Stop sharing" handler so it drops to a black tile, not camera.
            this._callManager.onScreenShareEnded = () => this._onScreenShareEnded();

            // Step 5: Process offer and create answer
            const sdpAnswer = await this._callManager.handleIncomingOffer(
                data.sdp, iceServers, isVideo);
            if (isVideo && !this._callManager._noLocalCamera) {
                document.getElementById('local-video').srcObject = this._callManager.localStream;
            }

            // Step 6: Send answer to phone
            this.protocol.acceptCall(data.sessionId, sdpAnswer);
        } catch (err) {
            console.error('Failed to accept call:', err);
            this._handleCallTerminated({ reason: 'error' });
        }
    }

    _silenceIncomingCall() {
        // Mute web ringtone
        if (this._ringtone) this._ringtone.volume = 0;
        // Notify phone to silence its ringer
        const data = this._incomingCall;
        if (data && this.protocol) {
            this.protocol._sendEncrypted({ action: 'callSilence', sessionId: data.sessionId });
        }
        // Hide the silence button
        const btn = document.getElementById('call-silence-btn');
        if (btn) btn.style.display = 'none';
    }

    _rejectIncomingCall() {
        clearTimeout(this._ringingTimeout);
        const data = this._incomingCall;
        if (!data) return;
        try { this._soundIn?.pause(); this._soundIn.currentTime = 0; if (this._ringtone) { this._ringtone.pause(); this._ringtone.loop = false; this._ringtone.currentTime = 0; this._ringtone.volume = 0.7; } } catch {}
        this.protocol.rejectCall(data.sessionId);
        document.getElementById('call-incoming').style.display = 'none';
        this._incomingCall = null;
        // Decline was the only teardown path that skipped the chat restore, so a
        // chat left hidden by a prior call-UI state stayed blank until a manual
        // chat switch. Guard on !_callUIActive so this can never stop the media
        // of a call that was already accepted (reject only fires while ringing).
        if (!this._callUIActive) this._restoreChatFromCall();
    }

    async _initiateCall(isVideo) {
        const conv = this.state.currentConversation;
        if (!conv || !this.protocol) return;
        // Per-contact "Disable voice/video calls" — defensive guard alongside
        // the chat-toolbar visibility check, in case state changed between
        // last render and the click.
        if (conv.disableCalls) return;
        // Block if already in a call
        if (this._callManager) {
            this._showToast('You can only have one call at a time');
            return;
        }
        // If we know this conversation's account is offline, confirm before
        // proceeding — the call likely won't go through until it reconnects.
        const status = this._accountStatuses?.[conv.account];
        if (status && !status.online) {
            this._confirmOfflineCall(() => this._initiateCallInternal(isVideo));
            return;
        }
        this._initiateCallInternal(isVideo);
    }

    /** True if this browser can capture a screen/window/tab. */
    _screenShareSupported() {
        return !!(navigator.mediaDevices && navigator.mediaDevices.getDisplayMedia);
    }

    /**
     * Open the OS screen/window/tab picker (MUST be called synchronously from a
     * user gesture). Returns the single video track on success, or null if the
     * user dismissed the picker / capture is unavailable. Drops any system-audio
     * track — the mic stays the call audio (single audio m-line, per design).
     */
    async _acquireScreenTrack() {
        if (!this._screenShareSupported()) {
            this._showToast('Screen sharing is not supported in this browser');
            return null;
        }
        try {
            // NOTE: getDisplayMedia can hang forever in Firefox on a minimized
            // window (never resolves/rejects). We deliberately do NOT hold the
            // source lock across this call (see _toggleScreenShare), so a hang is
            // a harmless no-op and the user can just tap Share again.
            const disp = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false });
            for (const a of disp.getAudioTracks()) { try { a.stop(); } catch {} }
            const track = disp.getVideoTracks()[0] || null;
            if (!track) return null;
            // A window that resolves but never paints a frame (some occluded/black
            // cases) would show a black share; reject it before we switch.
            const usable = await this._videoTrackProducesFrame(track);
            if (!usable) {
                try { track.stop(); } catch {}
                this._showToast('That window has nothing visible to capture — bring it to the front, then share again');
                return null;
            }
            return track;
        } catch (e) {
            // NotAllowedError/AbortError = user cancelled the picker: silent.
            if (e && e.name !== 'NotAllowedError' && e.name !== 'AbortError') {
                this._showToast('Screen sharing failed to start');
            }
            return null;
        }
    }

    /**
     * Resolve true once a live video track paints its first frame (has non-zero
     * dimensions), or false if it doesn't within the timeout — used to reject a
     * dead screen-capture (minimized/occluded window) before we switch to it.
     */
    _videoTrackProducesFrame(track, timeoutMs = 2500) {
        return new Promise((resolve) => {
            if (!track || track.readyState !== 'live') { resolve(false); return; }
            const v = document.createElement('video');
            v.muted = true;
            v.playsInline = true;
            let settled = false;
            let timer = 0;
            const finish = (ok) => {
                if (settled) return;
                settled = true;
                clearTimeout(timer);
                v.onloadeddata = null;
                try { v.pause(); } catch {}
                try { v.srcObject = null; } catch {}
                resolve(ok);
            };
            try {
                v.srcObject = new MediaStream([track]);
            } catch {
                resolve(false);
                return;
            }
            v.onloadeddata = () => {
                finish(track.readyState === 'live' && v.videoWidth > 0 && v.videoHeight > 0);
            };
            timer = setTimeout(() => {
                finish(false);
            }, timeoutMs);
            const p = v.play();
            if (p && p.catch) p.catch(() => {});
        });
    }

    async _initiateCallInternal(isVideo) {
        const conv = this.state.currentConversation;
        if (!conv || !this.protocol) return;
        // Request mic permission upfront — that's the only hard requirement.
        // Camera failures (no device, blocked, in use elsewhere) intentionally
        // do NOT downgrade the call to audio-only: CallManager.getMedia
        // substitutes a black canvas track so the call still negotiates as
        // video and the remote sees a valid (all-black) frame stream. The
        // local preview tile is hidden below when _noLocalCamera is set.
        try {
            const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
            stream.getTracks().forEach(t => t.stop());
        } catch (e) {
            console.warn('Media permission denied:', e);
            this._showToast('Microphone permission is required for calls');
            return;
        }
        this._callConversationUuid = conv.uuid;
        this._syncCallIcon();
        // Clean up any existing call first
        if (this._callManager) {
            this._callManager.hangup();
            this._callManager = null;
        }
        if (this._callTimer) { clearInterval(this._callTimer); this._callTimer = null; }
        // Show call view immediately, hide messages
        document.getElementById('messages').style.display = 'none';
        document.getElementById('date-float-pill').style.display = 'none'; // don't let the floating date pill stick over the call view
        document.querySelector('.compose')?.style.setProperty('display', 'none');
        document.getElementById('call-active').style.display = 'flex';
        document.getElementById('call-active-name').textContent = conv.name || conv.jid;
        document.getElementById('call-active-status').textContent = 'Discovering devices';
        document.getElementById('call-msg-btn').style.display = 'none';
        document.getElementById('chat-normal-buttons').style.display = 'none';
        document.getElementById('call-video-toggle-btn').style.display = isVideo ? '' : 'none';
        this._showScreenToggleBtn(isVideo);
        this._setVideoControlIcons();
        document.getElementById('remote-video').style.display = 'none';
        document.getElementById('remote-video').srcObject = null;
        document.getElementById('local-video').style.display = 'none';
        document.getElementById('local-video').srcObject = null;
        // Reset .call-info to its non-video styling. The video-active class
        // is added in _updateCallUI('active') for video calls and lives on
        // the static .call-info element across calls — without this reset,
        // the next call (audio or video) opens with the dark video pill
        // on a black background instead of the themed name+status layout.
        document.querySelector('.call-info')?.classList.remove('video-active');
        try {
            // Request TURN/STUN servers from phone and wait
            let iceServers = [];
            try {
                const icePromise = new Promise(resolve => {
                    this._pendingIceServersResolve = resolve;
                    setTimeout(() => resolve(null), 5000);
                });
                this.protocol.requestIceServers();
                const iceData = await icePromise;
                if (iceData?.iceServers) iceServers = iceData.iceServers;
            } catch { /* use empty */ }
            // Status text is driven by callStatus messages from the phone
            this._callManager = new CallManager();
            this._callManager.onIceCandidate = (c) => {
                this.protocol.sendCallIceCandidate(
                    this._callManager.sessionId, c.candidate, c.sdpMid, c.sdpMLineIndex);
            };
            this._callManager.onRemoteStream = (stream) => {
                // Always attach remote stream for audio playback
                const remoteVideo = document.getElementById('remote-video');
                remoteVideo.srcObject = stream;
                if (this._callManager?.isVideo) {
                    remoteVideo.style.display = 'block';
                }
            };
            this._callManager.onStateChange = (state) => this._updateCallUI(state);
            // Native "Stop sharing" bar ended the screen capture mid-call:
            // CallManager already dropped to a black tile ('off') — reflect that
            // in the UI (blank self-view, repaint source buttons), no auto-camera.
            this._callManager.onScreenShareEnded = () => this._onScreenShareEnded();
            const sdpOffer = await this._callManager.createOffer(isVideo, iceServers);
            if (isVideo && !this._callManager._noLocalCamera) {
                // Skip the local-preview tile when the camera couldn't be
                // acquired — we're sending a black canvas track to the
                // remote, but showing the user their own black self-view
                // would be confusing.
                document.getElementById('local-video').srcObject = this._callManager.localStream;
            }
            this._setVideoControlIcons();
            if (this._callManager._noLocalCamera) {
                this._showToast('No camera — sending blank video');
            }
            this._callManager.sessionId = 'pending';
            this.protocol.initiateCall(
                conv.jid, isVideo ? ['audio', 'video'] : ['audio'], conv.account, sdpOffer);
        } catch (err) {
            console.error('Failed to initiate call:', err);
            if (this._callManager) this._callManager.hangup();
            this._callManager = null;
        }
    }

    _handleCallSdpOffer(data) {
        // SDP offer may come separately from callIncoming
        if (this._incomingCall && !this._incomingCall.sdp) {
            this._incomingCall.sdp = data.sdp;
        }
    }

    async _handleCallAccepted(data) {
        if (this._callManager) {
            // Drop an answer belonging to a different/older call (mirrors the
            // stale-terminate guard below). The 'pending' window (caller, before
            // callSessionId resolves) is exempt so a legit early answer applies.
            if (data.sessionId && this._callManager.sessionId
                    && this._callManager.sessionId !== 'pending'
                    && data.sessionId !== this._callManager.sessionId) {
                console.warn('Ignoring stale callAccepted for', data.sessionId);
                return;
            }
            try {
                await this._callManager.handleAnswer(data.sdp);
            } catch (err) {
                console.error('Failed to handle call answer:', err);
            }
        } else {
            console.warn('No call manager for accepted call');
        }
    }

    _handleCallIceCandidate(data) {
        if (this._callManager) {
            this._callManager.addIceCandidate(data.candidate, data.sdpMid, data.sdpMLineIndex);
        }
    }

    _handleCallStatus(data) {
        const statusEl = document.getElementById('call-active-status');
        if (!statusEl) return;
        const statusMap = {
            'finding-device': 'Discovering devices',
            'ringing': 'Ringing',
            'incoming-call': 'Incoming call',
            'accepting-call': 'Accepting call',
            'connecting': 'Connecting',
            'connected': 'Connected',
            'reconnecting': 'Reconnecting',
            'ending-call': 'Ending call',
        };
        let text = statusMap[data.status] || data.status;
        // Show attempt number for discovery (matching Android: "Discovering devices (attempt 2)")
        if (data.status === 'finding-device' && data.attempt > 1) {
            text = 'Discovering devices (attempt ' + data.attempt + ')';
        }
        statusEl.textContent = text;
    }

    _handleCallTerminated(data) {
        clearTimeout(this._ringingTimeout);
        // Stop any playing sounds
        try { this._soundIn?.pause(); this._soundIn.currentTime = 0; if (this._ringtone) { this._ringtone.pause(); this._ringtone.loop = false; this._ringtone.currentTime = 0; this._ringtone.volume = 0.7; } } catch {}
        // Handle termination while still ringing (incoming overlay visible)
        if (this._incomingCall) {
            document.getElementById('call-incoming').style.display = 'none';
            this._incomingCall = null;
        }
        // Hide video switch popup if showing
        document.getElementById('call-video-request').style.display = 'none';
        this._pendingContentAdd = null;
        // If no active call manager but call UI is showing, still restore
        if (!this._callManager) {
            if (document.getElementById('call-active')?.style.display !== 'none') {
                this._restoreChatFromCall();
            }
            return;
        }
        // Ignore if this is for a different/old call session
        if (data.sessionId && this._callManager.sessionId
            && this._callManager.sessionId !== 'pending'
            && data.sessionId !== this._callManager.sessionId) {
            return;
        }
        // Ignore duplicate terminates
        if (this._callManager.state === 'ended') return;
        const reason = data.reason || 'ended';
        const reasonMap = {
            'ended': 'Call ended',
            'busy': 'Busy',
            'declined': 'Busy',
            'connectivity-error': 'Could not connect call',
            'no-internet': 'No internet connection',
            'connectivity-lost-error': 'Connection lost',
            'security-error': 'Verification problem',
            'application-error': 'App failure',
            'error': 'App failure',
            'retracted': 'Retracted call',
            'answered-elsewhere': 'Answered elsewhere',
        };
        // Stop the duration timer immediately so it doesn't overwrite the error text
        if (this._callTimer) { clearInterval(this._callTimer); this._callTimer = null; }
        const statusEl = document.getElementById('call-active-status');
        if (statusEl) {
            statusEl.textContent = reasonMap[reason] || 'Call ended';
        }
        // Ensure call UI is visible so user sees the reason — only when the
        // user is on the call's chat. Otherwise the call-active div would
        // pop into an unrelated chat tab the user has switched to.
        const callActive = document.getElementById('call-active');
        const conv = this.state.currentConversation;
        const onCallerChat = conv && this._callConversationUuid === conv.uuid;
        if (callActive && this._callManager && onCallerChat) {
            callActive.style.display = 'flex';
        }
        // Show the end reason briefly before closing
        setTimeout(() => {
            if (this._callManager) {
                this._callManager.hangup();
                this._callManager = null;
            }
            document.getElementById('call-incoming').style.display = 'none';
            this._restoreChatFromCall();
            this._incomingCall = null;
        }, reason === 'ended' ? 500 : 2000);
    }

    _endCurrentCall() {
        if (this._callManager) {
            const sessionId = this._callManager.sessionId;
            const duration = this._callManager.callStartTime
                ? Math.floor((Date.now() - this._callManager.callStartTime) / 1000) : 0;
            this.protocol.endCall(sessionId, duration);
            // Immediately clean up — don't wait for callTerminated
            this._callManager.hangup();
            this._callManager = null;
            if (this._callTimer) { clearInterval(this._callTimer); this._callTimer = null; }
            this._restoreChatFromCall();
        } else {
            this._restoreChatFromCall();
        }
    }

    _minimizeCall() {
        this._callUIActive = false;
        // Hide call view, show messages, keep call running
        document.getElementById('call-active').style.display = 'none';
        document.getElementById('messages').style.display = '';
        document.querySelector('.compose')?.style.setProperty('display', '');
        document.getElementById('call-msg-btn').style.display = 'none';
        // Update toolbar: show ongoing call icon for the caller's chat
        this._updateCallToolbarButtons();
        // Ensure messages are loaded for current conversation (fetch directly, don't go through openConversation which would restore call view)
        const conv = this.state.currentConversation;
        if (conv && (!this.chatView.messages || this.chatView.messages.length === 0)) {
            this.protocol.fetchMessages(conv.uuid, null, 50,
                    this._knownOwnAvatarHash(conv.account)).then(data => {
                if (this.state.currentConversation?.uuid === conv.uuid) {
                    this.chatView.setMessages(data.messages || []);
                }
            }).catch(() => {});
        }
        // Show floating PiP for video calls
        if (this._callManager?.isVideo) {
            this._showPip();
        }
    }

    _showPip() {
        const pip = document.getElementById('call-pip');
        const pipVideo = document.getElementById('pip-video');
        if (!pip || !this._callManager) return;
        // Already visible — leave the current position alone so a chat
        // switch that re-enters this branch (going from one non-caller
        // chat to another) doesn't wipe out the user's dragged position.
        const alreadyShown = pip.style.display === 'block';
        // Disable browser native PiP on the video element
        pipVideo.disablePictureInPicture = true;
        pipVideo.setAttribute('disablepictureinpicture', '');
        pipVideo.controls = false;
        // Use remote stream for PiP. Skip reassigning to the same
        // MediaStream — even an identity-equal set triggers a video
        // framebuffer reset in some browsers, causing a brief black
        // flash on every chat switch while the call is in PiP.
        const remoteVideo = document.getElementById('remote-video');
        if (remoteVideo.srcObject
                && pipVideo.srcObject !== remoteVideo.srcObject) {
            pipVideo.srcObject = remoteVideo.srcObject;
        }
        if (!alreadyShown) {
            // Restore last position for this call, or default bottom-right
            if (this._pipPos) {
                pip.style.left = this._pipPos.left;
                pip.style.top = this._pipPos.top;
                pip.style.right = 'auto';
                pip.style.bottom = 'auto';
            } else {
                pip.style.left = '';
                pip.style.top = '';
                pip.style.right = '24px';
                pip.style.bottom = '24px';
            }
        }
        pip.style.display = 'block';
        // Update duration in PiP
        if (this._pipTimer) clearInterval(this._pipTimer);
        this._pipTimer = setInterval(() => {
            const durEl = document.getElementById('pip-duration');
            if (durEl && this._callManager) {
                durEl.textContent = this._callManager.getCallDuration();
            }
        }, 500);
        // Double-click to return to caller's chat with full call view
        pip.ondblclick = (e) => {
            if (e.target.closest('.pip-close')) return;
            const convUuid = this._callConversationUuid;
            const conv = convUuid ? (this.state.conversations || []).find(c => c.uuid === convUuid) : null;
            if (conv) {
                this._hidePip();
                this.openConversation(conv, true).catch(() => {});
            }
        };
        // Make draggable
        pip.onmousedown = (e) => {
            if (e.target.closest('.pip-close')) return;
            const startLeft = pip.offsetLeft;
            const startTop = pip.offsetTop;
            const startX = e.clientX;
            const startY = e.clientY;
            const onMove = (ev) => {
                pip.style.right = 'auto';
                pip.style.bottom = 'auto';
                pip.style.left = (startLeft + ev.clientX - startX) + 'px';
                pip.style.top = (startTop + ev.clientY - startY) + 'px';
            };
            const onUp = () => {
                document.removeEventListener('mousemove', onMove);
                document.removeEventListener('mouseup', onUp);
                // Persist position on drag-end so a subsequent chat switch
                // (which re-enters _showPip) restores from _pipPos instead
                // of resetting to the default bottom-right. Used to only
                // save in _hidePip, but chat-to-chat transitions don't go
                // through hide.
                if (pip.style.left && pip.style.top) {
                    this._pipPos = { left: pip.style.left, top: pip.style.top };
                }
            };
            document.addEventListener('mousemove', onMove);
            document.addEventListener('mouseup', onUp);
        };
    }

    _hidePip() {
        const pip = document.getElementById('call-pip');
        if (pip) {
            // Save position for this call
            if (pip.style.left) {
                this._pipPos = { left: pip.style.left, top: pip.style.top };
            }
            pip.style.display = 'none';
        }
        const pipVideo = document.getElementById('pip-video');
        if (pipVideo) pipVideo.srcObject = null;
        if (this._pipTimer) { clearInterval(this._pipTimer); this._pipTimer = null; }
    }

    // Update toolbar call buttons based on whether we're in the caller's chat
    _updateCallToolbarButtons() {
        const ongoingBtn = document.getElementById('call-ongoing-btn');
        const normalBtns = document.getElementById('chat-normal-buttons');
        if (!this._callManager) {
            // No active call — normal buttons
            if (ongoingBtn) ongoingBtn.style.display = 'none';
            if (normalBtns) normalBtns.style.display = '';
            return;
        }
        const conv = this.state.currentConversation;
        const isCallerChat = conv && this._callConversationUuid === conv.uuid;
        if (isCallerChat) {
            // Caller's chat: show ongoing call icon, hide normal call buttons
            if (normalBtns) normalBtns.style.display = 'none';
            if (ongoingBtn) ongoingBtn.style.display = '';
        } else {
            // Different chat: show normal call buttons (will show toast if pressed)
            if (normalBtns) normalBtns.style.display = '';
            if (ongoingBtn) ongoingBtn.style.display = 'none';
        }
    }

    _restoreCallView() {
        if (!this._callManager) return;
        this._hidePip();
        // Show call view, hide messages
        document.getElementById('messages').style.display = 'none';
        document.getElementById('date-float-pill').style.display = 'none'; // don't let the floating date pill stick over the call view
        document.querySelector('.compose')?.style.setProperty('display', 'none');
        document.getElementById('call-active').style.display = 'flex';
        document.getElementById('call-msg-btn').style.display = '';
        document.getElementById('call-ongoing-btn').style.display = 'none';
        document.getElementById('chat-normal-buttons').style.display = 'none';
    }

    _restoreChatFromCall(ensureThreadLoaded = true) {
        this._callUIActive = false;
        this._pipPos = null;
        this._hidePip();
        document.getElementById('call-active').style.display = 'none';
        document.getElementById('call-ongoing-btn').style.display = 'none';
        // Stop media tracks before clearing srcObject
        const remoteVideo = document.getElementById('remote-video');
        const localVideo = document.getElementById('local-video');
        if (remoteVideo.srcObject) {
            remoteVideo.srcObject.getTracks().forEach(t => t.stop());
        }
        if (localVideo.srcObject) {
            // Null onended first so a display track's native "Stop sharing"
            // handler can't fire during teardown.
            localVideo.srcObject.getTracks().forEach(t => { try { t.onended = null; } catch {} t.stop(); });
        }
        remoteVideo.srcObject = null;
        localVideo.srcObject = null;
        // Reset the in-call source toggles for the next call.
        this._showScreenToggleBtn(false);
        this._setVideoControlIcons();
        document.getElementById('messages').style.display = '';
        document.querySelector('.compose')?.style.setProperty('display', '');
        // Restore normal toolbar buttons for current conversation
        document.getElementById('call-msg-btn').style.display = 'none';
        document.getElementById('chat-kebab').style.display = '';
        document.getElementById('chat-normal-buttons').style.display = '';
        const conv = this.state.currentConversation;
        if (conv) {
            const isDirectChat = conv.mode === 0;
            document.getElementById('call-audio-btn').style.display = isDirectChat ? '' : 'none';
            document.getElementById('call-video-btn').style.display = isDirectChat ? '' : 'none';
        }
        // Refill the thread if the call left it empty. openConversation's
        // caller-chat branch does `_restoreCallView(); return;` while a call is
        // active — setConversation() has already wiped chatView.messages and
        // the early return skips the reload, so returning to the caller's chat
        // mid-call (e.g. minimize → switch to another chat → switch back) leaves
        // the thread empty behind the call view. On call end we reveal #messages
        // (above) but the container is still empty → blank history until the
        // next chat switch. Mirror _minimizeCall's guard here so the tail is
        // repainted. Runs AFTER the reveal so setMessages' scroll-to-bottom
        // lands (a display:none container has scrollHeight 0). Skipped on the
        // incoming-call teardown path, which hides the chat behind the ringing
        // overlay instead of revealing it for reading.
        if (ensureThreadLoaded && conv
                && (!this.chatView.messages || this.chatView.messages.length === 0)) {
            this.protocol.fetchMessages(conv.uuid, null, 50,
                    this._knownOwnAvatarHash(conv.account)).then(data => {
                if (this.state.currentConversation?.uuid === conv.uuid) {
                    this.chatView.setMessages(data.messages || []);
                }
            }).catch(() => {});
        }
        this._callConversationUuid = null;
        this._syncCallIcon();
    }

    _confirmOfflineCall(onConfirm) {
        const overlay = document.createElement('div');
        overlay.className = 'clear-dialog-overlay';
        const dialog = document.createElement('div');
        dialog.className = 'clear-dialog';
        dialog.style.maxWidth = '400px';
        const h = document.createElement('h3');
        h.textContent = 'Account offline';
        const p = document.createElement('p');
        p.textContent = "Your account seems offline or not connected yet. Call anyway?";
        const buttons = document.createElement('div');
        buttons.className = 'clear-dialog-buttons';
        const cancel = document.createElement('button');
        cancel.className = 'clear-dialog-btn';
        cancel.style.color = 'var(--on-surface-variant, #9aa0a6)';
        cancel.textContent = 'Cancel';
        const confirm = document.createElement('button');
        confirm.className = 'clear-dialog-btn confirm';
        confirm.style.background = 'var(--primary)';
        confirm.textContent = 'Call';
        const keyHandler = (e) => {
            if (e.key === 'Escape') { e.preventDefault(); close(); }
        };
        const close = () => { overlay.remove(); document.removeEventListener('keydown', keyHandler); };
        document.addEventListener('keydown', keyHandler);
        cancel.addEventListener('click', close);
        overlay.addEventListener('click', (e) => { if (e.target === overlay) close(); });
        confirm.addEventListener('click', () => { close(); onConfirm(); });
        buttons.appendChild(cancel);
        buttons.appendChild(confirm);
        dialog.appendChild(h);
        dialog.appendChild(p);
        dialog.appendChild(buttons);
        overlay.appendChild(dialog);
        document.body.appendChild(overlay);
    }

    /**
     * One-time hint surfaced after a user installs the companion as a PWA
     * and grants notifications: explain that closing the window pauses
     * desktop notifications until the user reopens. Real Web Push (where
     * the OS keeps showing alerts past close) needs a push backend we
     * don't have yet — see Part B of plan gleaming-cooking-tarjan.md.
     * Until then, killing the surprise factor is the cheapest move.
     *
     * Gated on `display-mode: standalone` so in-browser-tab users (who
     * have a different mental model — they didn't "install" anything)
     * don't see it. Stored under a localStorage flag so a returning user
     * doesn't get the same toast every session.
     */
    _maybeShowPwaClosedHint() {
        try {
            if (localStorage.getItem('pwa-closed-hint-shown')) return;
            const standalone = window.matchMedia
                    && window.matchMedia('(display-mode: standalone)').matches;
            if (!standalone) return;
            if (typeof Notification === 'undefined'
                    || Notification.permission !== 'granted') return;
            this._showToast(
                "Notifications pause when this window is closed — your phone keeps getting them."
            );
            localStorage.setItem('pwa-closed-hint-shown', '1');
        } catch {}
    }

    _showToast(message) {
        let toast = document.getElementById('web-toast');
        if (toast) toast.remove();
        toast = document.createElement('div');
        toast.id = 'web-toast';
        toast.style.cssText = 'position:absolute;bottom:80px;left:50%;transform:translateX(-50%);background:rgba(0,0,0,0.85);color:#fff;padding:12px 24px;border-radius:24px;z-index:99999;font-size:14px;opacity:0;transition:opacity 0.3s;pointer-events:none;max-width:80%;text-align:center;';
        toast.textContent = message;
        const imageViewer = document.getElementById('image-viewer');
        const chatView = document.getElementById('chat-view');
        if (imageViewer && imageViewer.style.display !== 'none') {
            // Fullscreen viewer is open — centring relative to chat-view
            // (often narrower than the viewport) puts the toast off-center.
            // Pin to the viewport instead.
            toast.style.position = 'fixed';
            document.body.appendChild(toast);
        } else if (chatView && chatView.style.display !== 'none') {
            chatView.style.position = chatView.style.position || 'relative';
            chatView.appendChild(toast);
        } else {
            toast.style.position = 'fixed';
            document.body.appendChild(toast);
        }
        toast.offsetWidth;
        toast.style.opacity = '1';
        clearTimeout(this._toastTimer);
        this._toastTimer = setTimeout(() => { toast.style.opacity = '0'; }, 3000);
    }

    _toggleCallMute() {
        if (!this._callManager) return;
        const muted = this._callManager.toggleMute();
        const btn = document.getElementById('call-mute-btn');
        btn.classList.toggle('active', muted);
        // Swap icon: mic ↔ mic_off (matching Android)
        btn.innerHTML = muted
            ? '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M19 11h-1.7c0 .74-.16 1.43-.43 2.05l1.23 1.23c.56-.98.9-2.09.9-3.28zm-4.02.17c0-.06.02-.11.02-.17V5c0-1.66-1.34-3-3-3S9 3.34 9 5v.18l5.98 5.99zM4.27 3L3 4.27l6.01 6.01V11c0 1.66 1.33 3 2.99 3 .22 0 .44-.03.65-.08l1.66 1.66c-.71.33-1.5.52-2.31.52-2.76 0-5.3-2.1-5.3-5.1H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c.91-.13 1.77-.45 2.54-.9L19.73 21 21 19.73 4.27 3z"/></svg>'
            : '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M12 14c1.66 0 3-1.34 3-3V5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3z"/><path d="M17 11c0 2.76-2.24 5-5 5s-5-2.24-5-5H5c0 3.53 2.61 6.43 6 6.92V21h2v-3.08c3.39-.49 6-3.39 6-6.92h-2z"/></svg>';
    }

    /**
     * Camera source button. A video call's outgoing video is a mutually-exclusive
     * source: camera / screen / off (black). This toggles camera ON (switch the
     * source to the camera) or OFF (black tile) — it never touches the screen
     * picker. If there's no usable camera the source resolves to 'off' (black).
     */
    async _toggleCamera() {
        const cm = this._callManager;
        if (!cm || cm.state !== 'active' || !cm.isVideo) return;
        if (this._callSourceBusy) return;
        this._callSourceBusy = true;
        try {
            const target = cm.videoSource === 'camera' ? 'off' : 'camera';
            const resolved = await this._sourceOpWithTimeout(cm.setVideoSource(target));
            if (target === 'camera' && resolved === 'off') {
                this._showToast('No camera available');
            }
        } catch (err) {
            console.error('Failed to toggle camera:', err);
        } finally {
            // Release the lock FIRST so it can never stay stuck (a thrown resync
            // or a still-pending switch must not wedge future toggles), then
            // resync the UI to the real source so the buttons can't lie.
            this._callSourceBusy = false;
            try { this._afterSourceChange(); } catch (e) { console.error(e); }
        }
    }

    /**
     * Race a video-source switch against a timeout so a stalled getUserMedia /
     * replaceTrack (seen in some browsers right after a screen capture stops)
     * can't pin the source lock. On timeout the caller's finally still runs, so
     * the next toggle starts fresh instead of being dead until a page refresh.
     */
    _sourceOpWithTimeout(promise, ms = 8000) {
        let t;
        const timeout = new Promise((_, reject) => {
            t = setTimeout(() => reject(new Error('Video source switch timed out')), ms);
        });
        return Promise.race([promise, timeout]).finally(() => clearTimeout(t));
    }

    /**
     * Screen source button. Toggles screen ON (open the OS picker and make the
     * screen the source) or OFF (drop to a black tile — NEVER back to the
     * camera). Uses replaceTrack: NO renegotiation, the remote just sees new
     * frames on the same track. The picker must open inside this click gesture,
     * so the track is acquired here and handed to setVideoSource.
     */
    async _toggleScreenShare() {
        const cm = this._callManager;
        if (!cm || cm.state !== 'active' || !cm.isVideo) return;

        // STOP sharing -> black tile (never the camera). This is a quick local
        // swap, so it's fine to hold the source lock for it.
        if (cm.videoSource === 'screen') {
            if (this._callSourceBusy) return;
            this._callSourceBusy = true;
            try {
                await this._sourceOpWithTimeout(cm.setVideoSource('off'));
            } catch {
            } finally {
                this._callSourceBusy = false;
                try { this._afterSourceChange(); } catch (e) { console.error(e); }
            }
            return;
        }

        // START sharing. Open the picker WITHOUT holding the source lock: Firefox's
        // getDisplayMedia can hang forever on a minimized window (never resolves or
        // rejects). Holding the lock across it would freeze the whole call — instead
        // we let a hang be a no-op and the user just taps Share again to reopen the
        // picker (like Jitsi). Each tap gets a generation id; if a newer tap
        // supersedes this one (or a hung getDisplayMedia resolves late), its track
        // is discarded rather than switched in behind the user's back.
        const attempt = (this._screenAttempt = (this._screenAttempt || 0) + 1);
        let preTrack = await this._acquireScreenTrack();
        if (!preTrack) return;
        if (attempt !== this._screenAttempt
                || this._callManager !== cm || cm.state !== 'active'
                || cm.videoSource === 'screen' || this._callSourceBusy) {
            // Superseded by a newer tap, the call ended/changed, a share is already
            // active, or a switch is in flight — don't switch to this track.
            try { preTrack.stop(); } catch {}
            return;
        }
        this._callSourceBusy = true;
        try {
            await this._sourceOpWithTimeout(cm.setVideoSource('screen', preTrack));
            preTrack = null; // adopted by the call manager
        } catch (err) {
            if (preTrack) { try { preTrack.stop(); } catch {} }
            this._showToast('Failed to switch video source');
        } finally {
            this._callSourceBusy = false;
            try { this._afterSourceChange(); } catch (e) { console.error(e); }
        }
    }

    /** After any source change: sync the self-view tile and repaint the buttons. */
    _afterSourceChange() {
        const cm = this._callManager;
        const lv = document.getElementById('local-video');
        // Self-view shows a real source (camera or screen), hidden when off/black.
        const showSelf = cm && (cm.videoSource === 'camera' || cm.videoSource === 'screen');
        if (lv) {
            if (showSelf) {
                lv.srcObject = cm.localStream;
                lv.style.display = 'block';
                // Mirror the CAMERA self-view (natural selfie view) but NOT the
                // screen — a mirrored screen makes shared text read backwards.
                lv.style.transform = cm.videoSource === 'camera' ? 'scaleX(-1)' : 'none';
            } else {
                lv.style.display = 'none';
                lv.srcObject = null;
            }
        }
        this._setVideoControlIcons();
    }

    /** Show/hide the in-call "Share screen" toggle (only for video calls on supporting browsers). */
    _showScreenToggleBtn(show) {
        const btn = document.getElementById('call-screen-toggle-btn');
        if (btn) btn.style.display = (show && this._screenShareSupported()) ? '' : 'none';
    }

    /**
     * Paint the camera + screen source buttons to reflect the current video
     * source. Each shows its normal icon when it IS the active source, and a
     * crossed/off icon otherwise — so screen-on crosses out the camera and
     * camera-on crosses out the screen, per the mutually-exclusive model.
     * Icon-only (no .active highlight): in this app .active reads as "muted/off"
     * (see the audio mute button), which would invert the meaning here.
     */
    _setVideoControlIcons() {
        const src = this._callManager?.videoSource;
        const VIDEOCAM = '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z"/></svg>';
        const VIDEOCAM_OFF = '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M21 6.5l-4 4V7c0-.55-.45-1-1-1H9.82L21 17.18V6.5zM3.27 2L2 3.27 4.73 6H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.21 0 .39-.08.54-.18L19.73 21 21 19.73 3.27 2z"/></svg>';
        const SCREEN = '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M20 18c1.1 0 1.99-.9 1.99-2L22 6c0-1.1-.9-2-2-2H4c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2H0v2h24v-2h-4zm-7-3.53v-2.19c-2.78 0-4.61.85-6 2.72.56-2.67 2.11-5.33 6-5.87V7l4 3.73-4 3.74z"/></svg>';
        const SCREEN_OFF = '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M21.22 18.02l2 2H24v-2h-2.78zM21.99 16L22 6c0-1.1-.9-2-2-2H7.22l5.23 5.23c.31-.34.75-.56 1.25-.61V7l4 3.73-1.58 1.47 2.34 2.34c.51-.19.86-.66.86-1.24l-.01-.03H22zM2.39 1.73L1.11 3l1.54 1.54c-.4.36-.65.89-.65 1.47L2 16c0 1.1.9 2 2 2H0v2h17.73l2.35 2.35 1.27-1.27L2.39 1.73z"/></svg>';
        const camBtn = document.getElementById('call-video-toggle-btn');
        if (camBtn) {
            const on = src === 'camera';
            camBtn.classList.remove('active');
            camBtn.title = on ? 'Turn off camera' : 'Turn on camera';
            camBtn.innerHTML = on ? VIDEOCAM : VIDEOCAM_OFF;
        }
        const scrBtn = document.getElementById('call-screen-toggle-btn');
        if (scrBtn) {
            const on = src === 'screen';
            scrBtn.classList.remove('active');
            scrBtn.title = on ? 'Stop sharing screen' : 'Share screen';
            scrBtn.innerHTML = on ? SCREEN : SCREEN_OFF;
        }
    }

    /**
     * The browser's native "Stop sharing" bar (or the OS) ended the screen
     * capture mid-call. CallManager has already dropped to a black tile ('off') —
     * we do NOT auto-enable the camera (would surprise the user). Just sync the
     * blank self-view and repaint the buttons; the call stays up as a blank video.
     */
    _onScreenShareEnded() {
        this._afterSourceChange();
        this._showToast('Screen sharing stopped');
    }

    async _switchToVideo() {
        if (!this._callManager || this._callManager.state !== 'active') return;
        // Re-entrancy guard shared with the source toggles.
        if (this._callSourceBusy) return;
        this._callSourceBusy = true;
        try {
            // Queue ICE candidates during renegotiation - send content-add FIRST
            const queuedCandidates = [];
            const originalHandler = this._callManager.onIceCandidate;
            this._callManager.onIceCandidate = (candidate) => {
                queuedCandidates.push(candidate);
            };

            // Audio->video upgrade is always the camera; screen is a later in-call
            // source-switch once we're on video.
            const newSdp = await this._callManager.addVideoTrack();
            const localVideo = document.getElementById('local-video');
            if (this._callManager._noLocalCamera) {
                localVideo.style.display = 'none';
                localVideo.srcObject = null;
            } else {
                localVideo.srcObject = this._callManager.localStream;
                localVideo.style.display = 'block';
            }

            // Send content-add
            this.protocol.sendCallContentAdd(this._callManager.sessionId, newSdp);

            // Restore original handler but DON'T flush queued candidates.
            // In BUNDLE mode, the existing ICE transport handles both audio and video.
            this._callManager.onIceCandidate = originalHandler;
        } catch (err) {
            console.error('Failed to add video:', err);
        } finally {
            this._callSourceBusy = false;
        }
    }

    async _handleCallContentAdd(data) {
        if (!this._callManager || this._callManager.state !== 'active') return;
        this._pendingContentAdd = data;
        document.getElementById('call-video-request').style.display = 'flex';
    }

    async _acceptVideoSwitch() {
        document.getElementById('call-video-request').style.display = 'none';
        const data = this._pendingContentAdd;
        this._pendingContentAdd = null;
        if (!data || !this._callManager) return;
        try {
            const originalHandler = this._callManager.onIceCandidate;
            this._callManager.onIceCandidate = () => {};

            const answerSdp = await this._callManager.handleRemoteContentAdd(data.sdp);
            this.protocol.sendCallContentResponse(this._callManager.sessionId, true, answerSdp);

            this._callManager.onIceCandidate = originalHandler;
            this._callManager.isVideo = true;
            // _upgradeCallUIToVideo shows the self-view (respecting _noLocalCamera:
            // a black no-camera tile stays hidden) and paints the source buttons.
            this._upgradeCallUIToVideo();
        } catch (err) {
            console.error('Failed to accept video switch:', err);
            this.protocol.sendCallContentResponse(this._callManager.sessionId, false);
        }
    }

    _rejectVideoSwitch() {
        document.getElementById('call-video-request').style.display = 'none';
        this._pendingContentAdd = null;
        if (this._callManager) {
            this.protocol.sendCallContentResponse(this._callManager.sessionId, false);
        }
    }

    _handleCallContentAccepted(data) {
        // Remote accepted our content-add (video upgrade)
        if (!this._callManager) return;
        this._callManager.isVideo = true;
        this._callManager.applyContentAcceptSdp(data.sdp).then(() => {
            this._upgradeCallUIToVideo();
        }).catch(err => {
            console.error('Failed to apply content-accept SDP:', err);
            // Still upgrade UI - BUNDLE may handle video even if SDP apply failed
            this._upgradeCallUIToVideo();
        });
    }

    _handleCallContentRejected(data) {
        // Remote rejected our video upgrade
        if (!this._callManager) return;
        this._callManager.removeVideoTrack();
        document.getElementById('call-active-status').textContent = 'Video rejected';
        document.getElementById('local-video').style.display = 'none';
        document.getElementById('local-video').srcObject = null;
        setTimeout(() => {
            if (this._callManager?.state === 'active') {
                document.getElementById('call-active-status').textContent =
                    this._callManager.getCallDuration();
            }
        }, 2000);
    }

    _upgradeCallUIToVideo() {
        // Transition call UI from audio-only to video
        document.getElementById('call-video-toggle-btn').style.display = '';
        this._showScreenToggleBtn(true);
        this._setVideoControlIcons();
        // Show local video (unless it's a black no-camera tile)
        const localVideo = document.getElementById('local-video');
        if (this._callManager?.localStream && !this._callManager._noLocalCamera) {
            localVideo.srcObject = this._callManager.localStream;
            localVideo.style.display = 'block';
        }
        // Show remote video if stream exists
        const remoteVideo = document.getElementById('remote-video');
        if (this._callManager?.remoteStream) {
            remoteVideo.srcObject = this._callManager.remoteStream;
            remoteVideo.style.display = 'block';
        }
        // Reposition call info for video mode
        const callInfo = document.querySelector('.call-info');
        if (callInfo) {
            callInfo.style.top = '40px';
            callInfo.style.transform = 'none';
        }
        // Resume duration display
        if (this._callManager?.state === 'active') {
            document.getElementById('call-active-status').textContent =
                this._callManager.getCallDuration();
        }
    }

    _syncCallIcon() {
        if (!this.convList) return;
        // Show icon if there's an active/pending call for this conversation
        const uuid = this._callConversationUuid || null;
        if (this.convList.activeCallUuid !== uuid) {
            this.convList.activeCallUuid = uuid;
            if (this.state.conversations) this.convList.update(this.state.conversations);
        }
    }

    _showActiveCallUI(name) {
        const isVideo = this._callManager?.isVideo;
        this._syncCallIcon();
        document.getElementById('call-active-name').textContent = name;
        document.getElementById('call-active-status').textContent = '';
        // Reset video elements
        document.getElementById('remote-video').style.display = 'none';
        document.getElementById('remote-video').srcObject = null;
        document.getElementById('local-video').style.display = 'none';
        document.getElementById('local-video').srcObject = null;
        // Hide messages, show call view in chat panel
        document.getElementById('messages').style.display = 'none';
        document.getElementById('date-float-pill').style.display = 'none'; // don't let the floating date pill stick over the call view
        document.querySelector('.compose')?.style.setProperty('display', 'none');
        document.getElementById('call-active').style.display = 'flex';
        // Show message button in header, hide normal buttons
        document.getElementById('call-msg-btn').style.display = '';
        document.getElementById('chat-normal-buttons').style.display = 'none';
        document.getElementById('call-ongoing-btn').style.display = 'none';
        document.getElementById('chat-kebab').style.display = '';
        // Video toggle only for video calls
        document.getElementById('call-video-toggle-btn').style.display = isVideo ? '' : 'none';
        this._showScreenToggleBtn(isVideo);
        this._setVideoControlIcons();
        // Local video: show for video calls after stream is set
        if (isVideo && this._callManager?.localStream) {
            document.getElementById('local-video').style.display = 'block';
        }
        // Remote video starts hidden, shown when onRemoteStream fires
        // Call info positioning
        // Call info always at top center
        const callInfo = document.querySelector('.call-info');
        if (callInfo) {
            callInfo.style.position = 'absolute';
            callInfo.style.left = '0';
            callInfo.style.right = '0';
            callInfo.style.textAlign = 'center';
            callInfo.style.top = '40px';
            callInfo.style.transform = 'none';
            callInfo.classList.remove('video-active');
        }
    }

    _updateCallUI(state) {
        const statusEl = document.getElementById('call-active-status');
        if (state === 'active') {
            // Don't show '0:00' - keep showing 'Connecting' until timer ticks
            // Start duration timer
            if (this._callTimer) clearInterval(this._callTimer);
            this._callTimer = setInterval(() => {
                if (this._callManager?.state === 'active' && this._callManager?.callStartTime) {
                    document.getElementById('call-active-status').textContent =
                        this._callManager.getCallDuration();
                }
            }, 500);
            // Show message button and kebab (audio only) after connected
            document.getElementById('call-msg-btn').style.display = '';
            if (this._callManager && !this._callManager.isVideo) {
                document.getElementById('chat-kebab').style.display = '';
            }
            // Show videos now that connection is established
            if (this._callManager?.isVideo) {
                document.getElementById('remote-video').style.display = 'block';
                // Assert the video controls here (not only in _showActiveCallUI):
                // for an ANSWERED call, _showActiveCallUI runs before _callManager
                // exists, so its isVideo read is undefined and both toggles stay
                // hidden. By 'active' the manager is live, so the answerer of a
                // video call gets the camera AND screen source toggles.
                document.getElementById('call-video-toggle-btn').style.display = '';
                this._showScreenToggleBtn(true);
                // Sync the self-view (hidden when the source is off/no-camera)
                // and paint the source-button icons.
                this._afterSourceChange();
                const callInfo = document.querySelector('.call-info');
                if (callInfo) {
                    callInfo.style.top = '40px';
                    callInfo.style.transform = 'none';
                    callInfo.classList.add('video-active');
                }
            }
        } else if (state === 'reconnecting') {
            if (statusEl) statusEl.textContent = 'Reconnecting';
        } else if (state === 'connectivity-error') {
            // ICE never connected — terminate (matching Android's closeWebRTCSessionAfterFailedConnection)
            if (statusEl) statusEl.textContent = 'Connection failed';
            if (this._callManager) {
                const duration = this._callManager.callStartTime
                    ? Math.floor((Date.now() - this._callManager.callStartTime) / 1000) : 0;
                this.protocol.endCall(this._callManager.sessionId, duration);
            }
        } else if (state === 'ended') {
            // WebRTC connection closed — wait for server callTerminated push
        }
    }

    _showView(viewId) {
        const scanView = document.getElementById('scan-view');
        const appContainer = document.getElementById('app-container');
        const chatView = document.getElementById('chat-view');
        const chatEmpty = document.getElementById('chat-empty');

        if (viewId === 'scan-view') {
            scanView.style.display = 'flex';
            appContainer.style.display = 'none';
        } else if (viewId === 'main-view') {
            scanView.style.display = 'none';
            appContainer.style.display = 'flex';
            // On desktop, keep showing chat or empty state — but don't double
            // up alongside another right-pane (picker / details), which would
            // glitch the layout into a half-and-half view.
            const picker = document.getElementById('contact-picker');
            const details = document.getElementById('contact-details');
            const otherPaneOpen = (picker && picker.style.display !== 'none')
                    || (details && details.style.display !== 'none');
            if (window.innerWidth > 853
                    && chatView.style.display !== 'flex'
                    && !otherPaneOpen) {
                chatEmpty.style.display = 'flex';
            }
            // On mobile, hide chat view when going back to list
            if (window.innerWidth <= 853) {
                chatView.style.display = 'none';
            }
        } else if (viewId === 'chat-view') {
            scanView.style.display = 'none';
            appContainer.style.display = 'flex';
            chatView.style.display = 'flex';
            chatEmpty.style.display = 'none';
        }
    }

    _setStatus(text) {
        const el = document.getElementById('status');
        if (el) el.textContent = text;
    }
}

const app = new App();
// Console handle for ad-hoc debugging — `app._checkForUpdate()`,
// `app._loadedVersion`, `app._updateAvailable`, etc.
window.app = app;
document.addEventListener('DOMContentLoaded', () => app.init());
