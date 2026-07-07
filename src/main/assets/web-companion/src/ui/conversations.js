/**
 * Conversation list UI — matches Android Conversations app exactly.
 */

import { avatarColor } from './colors.js';
import { avatarDataUrl, wrapAvatarWithPresenceDot } from './utils.js';

// Matches Android UIHelper.getStyledBodyOneLine: skip quoted and code-fence
// lines, return the first remaining non-empty line as the preview.
function extractPreviewLine(body) {
    if (!body) return '';
    const lines = body.split('\n');
    for (const line of lines) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        if (trimmed === '```') continue;
        if (trimmed.startsWith('>')) continue;
        return trimmed;
    }
    return body.trim();
}

// Small media icons for the chat list preview (mirrors Android
// MediaAdapter.getImageDrawable). Paths pulled from Material icons.
const MEDIA_ICON_PATHS = {
    image: 'M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z',
    video: 'M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z',
    audio: 'M12 1C7.03 1 3 5.03 3 10v7c0 1.66 1.34 3 3 3h3v-8H5v-2c0-3.87 3.13-7 7-7s7 3.13 7 7v2h-4v8h3c1.66 0 3-1.34 3-3v-7c0-4.97-4.03-9-9-9z',
    mic: 'M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z',
    location: 'M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z',
    pdf: 'M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zM6 20V4h7v5h5v11H6z',
    file: 'M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm4 18H6V4h7v5h5v11z',
};

function mediaIconType(mime, body) {
    if (body && body.trim().startsWith('geo:')) return 'location';
    if (!mime) return 'file';
    if (mime.startsWith('image/')) return 'image';
    if (mime.startsWith('video/')) return 'video';
    if (mime.startsWith('audio/')) return 'audio';
    if (mime === 'application/pdf') return 'pdf';
    return 'file';
}

function createMediaIcon(type) {
    const span = document.createElement('span');
    span.className = 'conv-last-message-icon';
    span.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="' + MEDIA_ICON_PATHS[type] + '"/></svg>';
    return span;
}

export class ConversationList {
    constructor(containerEl, onSelect) {
        this.container = containerEl;
        this.onSelect = onSelect;
        this.onArchive = null;
        this.onDelete = null;
        // Pin/mute hooks (multi-select doesn't exist on the web yet —
        // both actions land here from the right-click context menu).
        // onPin: (conv) => void              — caller flips `pinned`.
        // onMute: (conv, durationMs) => void — caller applies mute.
        //   durationMs > 0 sets mutedTill; -1 means "forever";
        //   0 means unmute. The duration menu is rendered here, the
        //   caller just commits.
        this.onPin = null;
        this.onMute = null;
        this.onStoryClick = null; // callback(contactJid) when avatar with story is clicked
        this.onRowVisible = null; // callback(convUuid) — fires once per row that scrolls into view
        this.onMarkRead = null;   // callback(conv) — avatar swipe-right to mark read (matches Android)
        // uuids whose row is mid drag/animation. render() reuses their existing
        // DOM node regardless of fingerprint so an incoming update can't replace
        // (and kill) a row that's currently sliding.
        this._swipingRows = new Set();
        this.conversations = [];
        this.activeUuid = null; // currently open conversation UUID
        this.filterQuery = ''; // chat-list search query, '' = no filter
        this.activeCallUuid = null; // conversation UUID with active call
        this._itemNodes = new Map(); // uuid -> { el, fingerprint }
        this._visibilitySeen = new Set(); // uuids we've already reported visible
        // Lazily-created. IntersectionObserver isn't supported on very old
        // WebViews but every browser we ship to (modern Chrome on Android,
        // modern desktop) has it. Construction is cheap so we eagerly attempt.
        try {
            this._visibilityObserver = new IntersectionObserver((entries) => {
                if (!this.onRowVisible) return;
                for (const entry of entries) {
                    if (!entry.isIntersecting) continue;
                    const uuid = entry.target.dataset.uuid;
                    if (!uuid || this._visibilitySeen.has(uuid)) continue;
                    this._visibilitySeen.add(uuid);
                    try { this.onRowVisible(uuid); } catch (e) { console.error('onRowVisible', e); }
                    this._visibilityObserver.unobserve(entry.target);
                }
            }, { root: containerEl, rootMargin: '200px 0px', threshold: 0 });
        } catch {
            this._visibilityObserver = null;
        }
    }

    _convFingerprint(c) {
        const isActive = c.uuid === this.activeUuid ? 1 : 0;
        const isCall = c.uuid === this.activeCallUuid ? 1 : 0;
        // Include the account badge state (multi-account flag + this row's
        // RESOLVED label) so toggling accounts on/off rebuilds every row —
        // otherwise rows whose content is unchanged keep a stale account badge.
        // The label (user-part vs full JID) depends on OTHER accounts' enabled
        // state, so fold the resolved text in, not just the raw account JID.
        const badgeLabel = this._multiAccount && c.account
            ? (this.accountLabelFn ? this.accountLabelFn(c.account) : c.account)
            : '';
        const badge = `${this._multiAccount ? 1 : 0}:${badgeLabel}`;
        // Avatar signature: length alone misses a same-size image swap (a new
        // avatar with identical base64 length would keep the stale picture).
        // Sampling head+tail is cheap and busts the fingerprint on real changes.
        // Fold in avatarHash so a hash-only row (base64 absent) still busts the
        // fingerprint when the avatar changes (new photo -> new hash -> re-render).
        const av = c.avatar;
        const avSig = av ? `${av.length}:${av.slice(0, 16)}${av.slice(-16)}` : (c.avatarHash ? 'h:' + c.avatarHash : '0');
        // STRUCTURAL fields only — typing/presence live in
        // _convVolatileFingerprint and are patched in place (see
        // _patchVolatile) instead of tearing the row down.
        return `${c.name}:${avSig}:${c.unread}:vr${c._voiceRequestsUnseen?(c._voiceRequestCount||0):0}:${c.shouldNotify}:${c.hasStory}:${c.storyUnviewed}:${c.storyViewOnce}:${c.muted}:${c.mutedTill||0}:${c.alwaysNotify!==false?1:0}:${c.pinned}:${c.draft||''}:${c.sortTime||0}:${c.lastMessage?.timestamp}:${c.lastMessage?.status}:${c.lastMessage?.body?.substring(0,50)}:${c.lastMessage?.uuid}:${c.mode}:${c.jid||''}:${c.mucErrorMessage||''}:a${isActive}:k${isCall}:ma${badge}`;
    }

    /** The high-churn transient bits — typing chatter and presence blips fire
     *  constantly in busy lists, and each used to rebuild the whole row
     *  (killing :hover, re-wiring swipe handlers, recreating the avatar). */
    _convVolatileFingerprint(c) {
        return `${c.online}:${c.presence || ''}:t${c.isTyping ? 1 : 0}:${c.typingLabel || ''}`;
    }

    /** In-place patch for a volatile-only change on a structurally-unchanged
     *  row. Typing swaps the preview for the accent-italic label, stashing
     *  the real preview nodes for an exact restore on stop-typing. */
    _patchVolatile(el, conv) {
        // Presence dot (1:1 rows only — groups never show one).
        const wrap = el.querySelector('.avatar-wrap');
        if (wrap) {
            const dotClsMap = { CHAT: 'online', ONLINE: 'online', AWAY: 'away', XA: 'xa', DND: 'dnd' };
            const state = (conv.presence || (conv.online ? 'ONLINE' : 'OFFLINE')).toString().toUpperCase();
            const cls = conv.mode === 0 ? dotClsMap[state] : null;
            let dot = wrap.querySelector('.presence-dot');
            if (cls) {
                if (!dot) {
                    dot = document.createElement('span');
                    wrap.appendChild(dot);
                }
                dot.className = 'presence-dot ' + cls;
            } else if (dot) {
                dot.remove();
            }
        }
        const lastMsg = el.querySelector('.conv-last-message');
        if (!lastMsg) return true;
        if (conv.isTyping) {
            if (!el._stashedPreview) {
                el._stashedPreview = [...lastMsg.childNodes];
                const t = document.createElement('span');
                t.className = 'conv-last-message-text conv-typing';
                lastMsg.replaceChildren(t);
            }
            const t = lastMsg.querySelector('.conv-typing');
            if (t) t.textContent = conv.typingLabel || 'typing…';
            return true;
        }
        if (el._stashedPreview) {
            lastMsg.replaceChildren(...el._stashedPreview);
            el._stashedPreview = null;
            return true;
        }
        // Row was REBUILT mid-typing (builder rendered the typing branch, so
        // there's no stashed preview to restore) — signal the caller to
        // rebuild it now that typing stopped.
        return !lastMsg.querySelector('.conv-typing');
    }

    update(conversations) {
        // Batch-prefetch hash avatars so a full list resolves in ONE fetchAvatars
        // roundtrip (esp. over the relay) instead of N per-row fetches. prefetch()
        // dedups already-cached/in-flight hashes, so calling it every update is cheap.
        if (this._avatarCache && Array.isArray(conversations)) {
            const hashes = conversations.map(c => c && c.avatarHash).filter(Boolean);
            if (hashes.length) this._avatarCache.prefetch(hashes);
        }
        // While a row is mid drag/animation, defer the re-render: a render
        // detaches/reattaches the animating node and cancels its CSS transition.
        // The latest data is stashed and flushed the moment the swipe settles
        // (see finish() in _wireSwipeMarkRead). Mirrors the Android
        // freeze-during-interaction behaviour.
        if (this._swipingRows && this._swipingRows.size > 0) {
            this._pendingConversations = conversations;
            return;
        }
        // Detect multi-account BEFORE the fingerprint so a pure account
        // enable/disable — which changes badge visibility/text without touching
        // any conversation row — busts the fingerprint and re-renders. The badge
        // matches Android's ConversationAdapter: gate on the ENABLED-account
        // count (multiAccountFn, injected by app.js) and let accountLabelFn (a
        // port of getAccountLabel) pick user-part vs full JID. Fall back to
        // deriving from the visible conversation set when the hooks aren't wired.
        const accounts = new Set(conversations.map(c => c.account).filter(Boolean));
        this._multiAccount = this.multiAccountFn
            ? this.multiAccountFn()
            : accounts.size > 1;
        const locals = [...accounts].map(j => j.split('@')[0]);
        this._accountLocalsUnique = new Set(locals).size === locals.length;

        // Skip re-render if data hasn't changed (prevents flicker). Includes
        // the volatile part — a pure typing/presence change must still reach
        // render() (which patches it in place).
        const fingerprint = conversations.map(c =>
                c.uuid + ':' + this._convFingerprint(c)
                + ':' + this._convVolatileFingerprint(c)).join('|');
        if (fingerprint === this._lastFingerprint) return;
        this._lastFingerprint = fingerprint;

        this.conversations = conversations;
        this.render();
    }

    render() {
        if (this.conversations.length === 0) {
            this.container.innerHTML = '<div class="empty-state">No conversations</div>';
            this._itemNodes.clear();
            return;
        }
        // Reconcile: reuse existing DOM nodes by uuid so hovered rows don't
        // lose their :hover state when unrelated conversations update.
        const fragment = document.createDocumentFragment();
        // Sort: pinned first, then by most recent activity (matches Android)
        const sorted = [...this.conversations].sort((a, b) => {
            const pa = a.pinned ? 1 : 0;
            const pb = b.pinned ? 1 : 0;
            if (pa !== pb) return pb - pa;
            const ta = a.sortTime || a.lastMessage?.timestamp || 0;
            const tb = b.sortTime || b.lastMessage?.timestamp || 0;
            return tb - ta;
        });
        const nextNodes = new Map();
        for (const conv of sorted) {
            const fp = this._convFingerprint(conv);
            const vfp = this._convVolatileFingerprint(conv);
            const existing = this._itemNodes.get(conv.uuid);
            if (existing && (existing.fingerprint === fp || this._swipingRows.has(conv.uuid))) {
                existing.el._conv = conv;
                // Structurally unchanged: patch typing/presence in place
                // instead of rebuilding the row (keeps hover state, swipe
                // wiring, and the avatar node). _patchVolatile returns false
                // for the one case it can't patch (stop-typing on a row that
                // was rebuilt mid-typing) — fall through to a rebuild then.
                let reusable = true;
                if (existing.vfp !== vfp && !this._swipingRows.has(conv.uuid)) {
                    reusable = this._patchVolatile(existing.el, conv);
                    existing.vfp = vfp;
                }
                if (reusable) {
                    nextNodes.set(conv.uuid, existing);
                    fragment.appendChild(existing.el);
                    continue;
                }
            }
            const el = document.createElement('div');
            el.className = 'conversation-item' + (conv.uuid === this.activeUuid ? ' active' : '');
            el.dataset.uuid = conv.uuid;
            if (conv.jid) el.title = conv.jid;

            // Avatar (with story ring if applicable)
            const name = conv.name || conv.jid || '?';
            let avatar;
            if (conv.avatar) {
                avatar = document.createElement('img');
                avatar.className = 'avatar';
                avatar.src = avatarDataUrl(conv.avatar);
                avatar.alt = name;
            } else if (conv.avatarHash) {
                // Hash avatar (capable client): a background-div so the app-level
                // onAvatarReady listener (which paints [data-avatar-hash] backgrounds)
                // swaps the bytes in when they arrive. Warm cache paints now; cold
                // paints the letter tile now, tags the node, and kicks the fetch.
                avatar = document.createElement('div');
                avatar.className = 'avatar';
                const cached = this._avatarCache && this._avatarCache.getSync(conv.avatarHash);
                if (cached) {
                    avatar.style.background = `url(${cached}) center/cover`;
                } else {
                    avatar.textContent = name.charAt(0).toUpperCase();
                    avatar.style.background = avatarColor(conv.mode === 1 ? name : (conv.jid || name));
                    avatar.dataset.avatarHash = conv.avatarHash;
                    if (this._avatarCache) this._avatarCache.get(conv.avatarHash);
                }
            } else {
                avatar = document.createElement('div');
                avatar.className = 'avatar';
                avatar.textContent = name.charAt(0).toUpperCase();
                avatar.style.background = avatarColor(conv.mode === 1 ? name : (conv.jid || name));
            }
            if (conv.hasStory) {
                avatar.classList.add('story-ring-avatar');
                // View-once stories get a red ring (highest priority), matching Android.
                if (conv.storyViewOnce) {
                    avatar.classList.add('story-view-once');
                } else {
                    avatar.classList.add(conv.storyUnviewed ? 'story-unviewed' : 'story-viewed');
                }
            }

            const avatarWrap = wrapAvatarWithPresenceDot(avatar, conv.online, conv.mode !== 0, conv.presence);

            // Info
            const info = document.createElement('div');
            info.className = 'conv-info';

            const nameEl = document.createElement('div');
            nameEl.className = 'conv-name';
            nameEl.textContent = name;

            const lastMsg = document.createElement('div');
            lastMsg.className = 'conv-last-message';
            // Text goes in a dedicated child span so CSS text-overflow can
            // shrink & ellipsis within the flex row (the flex container
            // itself can't ellipsis its children's text content).
            const lastMsgText = document.createElement('span');
            lastMsgText.className = 'conv-last-message-text';
            if (conv.isTyping) {
                // Live "typing…" — takes precedence over the
                // draft / last-message preview, in accent italics. Transient:
                // cleared by the peer's stop event, a delivered message, or the
                // per-nick 5s timers in App._updateTyping. Group rows aggregate
                // ("A, B are typing…"); 1:1 rows just "typing…", matching Android.
                lastMsgText.classList.add('conv-typing');
                // Pre-computed in App._typingLabel (aggregates multiple group
                // typers: "A, B are typing…"); falls back to plain "typing…".
                lastMsgText.textContent = conv.typingLabel || 'typing…';
                lastMsg.appendChild(lastMsgText);
            } else if (conv.draft) {
                const draftLabel = document.createElement('span');
                draftLabel.style.color = '#FF4B35'; // same brand red as PING!!!
                draftLabel.style.fontStyle = 'italic'; // matches the Android draft label
                draftLabel.textContent = 'Draft: ';
                lastMsgText.appendChild(draftLabel);
                lastMsgText.appendChild(document.createTextNode(conv.draft));
                lastMsg.appendChild(lastMsgText);
            } else if (conv.mucErrorMessage) {
                // MUC isn't joined (NON_ANONYMOUS confirmation pending,
                // banned, kicked…). Render the localized status from Android
                // in italic so the row visibly differs from a normal preview.
                lastMsgText.classList.add('conv-muc-status');
                lastMsgText.textContent = conv.mucErrorMessage;
                lastMsg.appendChild(lastMsgText);
            } else if (conv.lastMessage) {
                const lm = conv.lastMessage;
                const isSent = lm.status !== undefined && lm.status !== 0;
                const isGeo = lm.body && lm.body.trim().startsWith('geo:');
                // A deleted row (true retraction or file-deleted) is not
                // a media preview — its body is the placeholder text we
                // want to surface verbatim. Suppress the media icon so
                // the subtitle reads "File deleted" / "This message was
                // deleted" matching the Android list.
                const showMedia = (lm.hasMedia || isGeo) && !lm.isDeleted && !lm.isFileDeleted;
                let prefix = '';
                if (isSent) prefix = 'Me: ';
                else if (lm.senderName && conv.mode === 1) prefix = lm.senderName + ': ';
                if (showMedia) {
                    if (prefix) lastMsg.appendChild(document.createTextNode(prefix));
                    lastMsg.appendChild(createMediaIcon(mediaIconType(lm.mimeType, lm.body)));
                } else {
                    if (prefix) lastMsgText.appendChild(document.createTextNode(prefix));
                    let previewText;
                    if (lm.viewOnce && !isSent && !lm.body) {
                        // Consumed view-once media → "Photo/Video · viewed",
                        // not the generic "File deleted" (reaches here because
                        // the consumed row is isFileDeleted/isDeleted). The
                        // empty-body check excludes retracted / deleted-for-me
                        // view-once (non-empty body) so those read "This message
                        // was deleted" — matches the bubble + Android.
                        previewText = (lm.mimeType && lm.mimeType.startsWith('audio/'))
                                ? 'Voice note · viewed'
                                : (lm.mimeType && lm.mimeType.startsWith('video/'))
                                        ? 'Video · viewed'
                                        : 'Photo · viewed';
                    } else if (lm.isFileDeleted) {
                        previewText = 'File deleted';
                    } else if (lm.isDeleted) {
                        previewText = 'This message was deleted';
                    } else {
                        previewText = extractPreviewLine(lm.body || '');
                    }
                    // Brand-red PING!!! preview in 1:1 chats — matches the
                    // Android ConversationAdapter / MessageAdapter colour
                    // and the .message-body.ping-message bubble.
                    if (lm.body === 'PING!!!' && conv.mode === 0) {
                        const ping = document.createElement('span');
                        ping.style.color = '#FF4B35';
                        ping.textContent = previewText;
                        lastMsgText.appendChild(ping);
                    } else {
                        lastMsgText.appendChild(document.createTextNode(previewText));
                    }
                    lastMsg.appendChild(lastMsgText);
                }
            }

            // Row 1: name (stretches) + time. When 2+ accounts, the account tag
            // (user-part when unambiguous, else full JID, XEP-0392 coloured)
            // sits right before the time — mirrors Android's title/timestamp row.
            const header = document.createElement('div');
            header.className = 'conv-header-row';
            header.appendChild(nameEl);

            const timeWrap = document.createElement('div');
            timeWrap.className = 'conv-time-wrap';
            const timeValue = conv.lastMessage?.timestamp || conv.sortTime;
            if (timeValue) {
                if (this._multiAccount && conv.account) {
                    const acc = document.createElement('span');
                    acc.className = 'conv-account-tag-text';
                    // Prefer app.js's getAccountLabel port (enabled-axis); fall
                    // back to the conversation-set uniqueness when unwired.
                    acc.textContent = this.accountLabelFn
                        ? this.accountLabelFn(conv.account)
                        : (this._accountLocalsUnique
                            ? conv.account.split('@')[0] : conv.account);
                    acc.style.color = avatarColor(conv.account);
                    timeWrap.appendChild(acc);
                    const sep = document.createElement('span');
                    sep.className = 'conv-account-sep';
                    sep.textContent = '·';
                    timeWrap.appendChild(sep);
                }
                const time = document.createElement('span');
                time.className = 'conv-time';
                time.textContent = formatTime(timeValue);
                timeWrap.appendChild(time);
            }
            header.appendChild(timeWrap);
            info.appendChild(header);

            // Row 2: last message (stretches) + the row-level indicators
            // (call / bell / pin / unread), side by side as on Android.
            const subRow = document.createElement('div');
            subRow.className = 'conv-sub-row';
            subRow.appendChild(lastMsg);
            info.appendChild(subRow);

            // Horizontal row that holds every meta indicator (active call,
            // notification bell, pin star, unread badge). Children are
            // appended in the same Android right-to-left visual order:
            // callIcon → bell → pin → unread.
            const metaIcons = document.createElement('div');
            metaIcons.className = 'conv-meta-icons';

            if (this.activeCallUuid && this.activeCallUuid === conv.uuid) {
                const callIcon = document.createElement('span');
                callIcon.className = 'conv-call-icon';
                callIcon.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="#00A884"><path d="M15 12h2c0-2.76-2.24-5-5-5v2c1.66 0 3 1.34 3 3zm4 0h2c0-4.97-4.03-9-9-9v2c3.87 0 7 3.13 7 7zm1 3.5c-1.25 0-2.45-.2-3.57-.57-.35-.11-.74-.03-1.02.24l-2.2 2.2c-2.83-1.44-5.15-3.75-6.59-6.58l2.2-2.21c.28-.27.36-.66.25-1.01C8.7 6.45 8.5 5.25 8.5 4c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1 0 9.39 7.61 17 17 17 .55 0 1-.45 1-1v-3.5c0-.55-.45-1-1-1z"/></svg>';
                metaIcons.appendChild(callIcon);
            }

            // Notification bell, matching Android's four-state icon set
            // (NotificationService / ConversationAdapter.java:260-276):
            //   muted forever (mutedTill == Long.MAX_VALUE) → bell-off
            //   muted until <t>                             → bell-paused
            //   not muted, alwaysNotify == false            → bell-outlined ("none")
            //   not muted, alwaysNotify == true             → no icon
            // Long.MAX_VALUE in Java ≈ 9.22e18; the timestamp the phone
            // sends comes through as a JS number, which loses precision
            // for big values — comparing to the sentinel below catches
            // every value it could round to.
            const MUTED_FOREVER_MIN = 9.0e18;
            const bellKind = (() => {
                if (conv.muted) {
                    if ((conv.mutedTill || 0) >= MUTED_FOREVER_MIN) return 'off';
                    return 'paused';
                }
                if (conv.alwaysNotify === false) return 'none';
                return null;
            })();
            if (bellKind) {
                const bell = document.createElement('span');
                bell.className = 'conv-bell conv-bell-' + bellKind;
                bell.innerHTML = bellSvg(bellKind);
                metaIcons.appendChild(bell);
            }

            if (conv.pinned) {
                const pin = document.createElement('span');
                pin.className = 'conv-pin';
                // Star to mirror Android's ic_star_24dp pinned indicator —
                // was a push-pin SVG; replaced for icon parity with the
                // native app.
                pin.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z"/></svg>';
                metaIcons.appendChild(pin);
            }

            // Pending voice requests show on the list like an unread count
            // (until the moderator opens the chat), folded into the same badge.
            const voiceCount = conv._voiceRequestsUnseen ? (conv._voiceRequestCount || 0) : 0;
            const badgeCount = (conv.unread || 0) + voiceCount;
            if (badgeCount > 0) {
                const badge = document.createElement('span');
                badge.className = (conv.shouldNotify || voiceCount > 0)
                        ? 'unread-badge' : 'unread-badge muted';
                badge.textContent = badgeCount > 99 ? '99+' : badgeCount;
                metaIcons.appendChild(badge);
            }

            if (metaIcons.children.length > 0) {
                subRow.appendChild(metaIcons);
            }

            // Avatar click: open story if available, otherwise let it bubble to conversation click
            if (conv.hasStory) {
                avatar.style.cursor = 'pointer';
                avatar.addEventListener('click', (e) => {
                    e.stopPropagation();
                    const current = el._conv;
                    if (this.onStoryClick && current) this.onStoryClick(current.jid);
                });
            }

            // Foreground layer that translates during the avatar swipe; a
            // check-mark sits behind it (revealed in the gutter over the avatar
            // as the row slides right) — the web mirror of the Android
            // swipe-right-on-avatar to mark a chat read.
            const swipeCheck = document.createElement('div');
            swipeCheck.className = 'conv-swipe-check';
            swipeCheck.innerHTML = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M18 7l-1.41-1.41-6.34 6.34 1.41 1.41L18 7zm4.24-1.41L11.66 16.17 7.48 12l-1.41 1.41L11.66 19l12-12-1.42-1.41zM.41 13.41L6 19l1.41-1.41L1.83 12 .41 13.41z"/></svg>';

            const fg = document.createElement('div');
            fg.className = 'conv-fg';
            fg.appendChild(avatarWrap);
            fg.appendChild(info);

            el.appendChild(swipeCheck);
            el.appendChild(fg);

            el._conv = conv;
            this._wireSwipeMarkRead(el, fg, swipeCheck, avatarWrap);

            el.addEventListener('click', () => {
                const current = el._conv;
                if (!current) return;
                this.activeUuid = current.uuid;
                this.onSelect(current);
            });

            el.addEventListener('contextmenu', (e) => {
                e.preventDefault();
                const current = el._conv;
                if (current) this._showConvContextMenu(e, current);
            });

            nextNodes.set(conv.uuid, { el, fingerprint: fp, vfp });
            fragment.appendChild(el);
            // Watch for the row scrolling into view so the app can speculatively
            // prefetch the chat's messages before the user taps it. Skip if
            // we've already fired for this uuid this session.
            if (this._visibilityObserver && !this._visibilitySeen.has(conv.uuid)) {
                try { this._visibilityObserver.observe(el); } catch {}
            }
        }
        this._itemNodes = nextNodes;
        this.container.replaceChildren(fragment);
        // Re-apply the search filter to the freshly-reconciled nodes —
        // otherwise opening a chat that's outside the filter (or any other
        // update that bumps a row's fingerprint) creates a new DOM node
        // without the inline display:none that hides it from the filtered
        // list.
        this._applyFilter();
    }

    /**
     * Avatar swipe-right to mark a chat read — the web counterpart of the
     * Android gesture. Drag the avatar to the right: a check-mark is revealed
     * in the gutter (white, turning blue past 30% of the row width, with a
     * short haptic on each threshold crossing). Release past the threshold and
     * the row flies the rest of the way out, the unread badge drops while it's
     * off-screen, then it slides back — released before the threshold it just
     * slides back. Pointer Events cover both mouse-drag and touch.
     */
    _wireSwipeMarkRead(el, fg, check, avatarWrap) {
        const THRESHOLD = 0.30;
        let startX = 0, startY = 0, dx = 0, rowW = 0;
        let pointerId = null, decided = false, dragging = false, above = false;
        let safetyTimer = null, animDone = false;

        const removeWin = () => {
            window.removeEventListener('pointermove', onMove);
            window.removeEventListener('pointerup', onUp);
            window.removeEventListener('pointercancel', onUp);
        };

        const resetVisual = () => {
            check.style.display = 'none';
            check.classList.remove('above');
            fg.style.transition = '';
            fg.style.transform = '';
        };

        // Idempotent: a re-render mid-animation can detach/reattach the row and
        // cancel its CSS transition, so transitionend may never fire. Without a
        // guaranteed finish the uuid would stay in _swipingRows forever and the
        // row would stop updating (no subtitle, no badge). The safety timer
        // below forces finish if transitionend is lost; animDone makes the
        // double-call harmless.
        const finish = () => {
            if (animDone) return;
            animDone = true;
            if (safetyTimer) { clearTimeout(safetyTimer); safetyTimer = null; }
            el._swipeAnimating = false;
            this._swipingRows.delete(el._conv && el._conv.uuid);
            el.classList.remove('swiping');
            resetVisual();
            // Row is at rest again. If updates were deferred during the swipe,
            // flush the latest data now; otherwise just re-render so the
            // (now-read) row rebuilds from data instead of keeping the
            // manually-hidden badge node.
            if (this._swipingRows.size === 0 && this._pendingConversations) {
                const pending = this._pendingConversations;
                this._pendingConversations = null;
                this.update(pending);
            } else {
                this.render();
            }
        };

        const armSafety = (ms) => {
            if (safetyTimer) clearTimeout(safetyTimer);
            safetyTimer = setTimeout(finish, ms);
        };

        // A pointerup after a real drag is followed by a click; swallow it in
        // the capture phase so the drag doesn't also open the chat / story.
        const swallowNextClick = () => {
            const swallow = (ev) => {
                ev.stopPropagation();
                ev.preventDefault();
                el.removeEventListener('click', swallow, true);
            };
            el.addEventListener('click', swallow, true);
            setTimeout(() => el.removeEventListener('click', swallow, true), 400);
        };

        const commit = () => {
            el._swipeAnimating = true;
            animDone = false;
            // out 200ms + 80ms hold + back 340ms; pad for safety.
            armSafety(900);
            const conv = el._conv;
            fg.style.transition = 'transform 200ms cubic-bezier(0,0,0.2,1)';
            requestAnimationFrame(() => { fg.style.transform = `translateX(${rowW}px)`; });
            const onOut = (ev) => {
                if (ev.propertyName !== 'transform') return;
                fg.removeEventListener('transitionend', onOut);
                if (navigator.vibrate) { try { navigator.vibrate(20); } catch {} }
                // Drop the badge while the row is fully off-screen so it slides
                // back in already-read (no flash on return).
                const badge = el.querySelector('.unread-badge');
                if (badge) badge.style.display = 'none';
                if (conv && this.onMarkRead) this.onMarkRead(conv);
                setTimeout(() => {
                    fg.style.transition = 'transform 340ms cubic-bezier(0,0,0.2,1)';
                    requestAnimationFrame(() => { fg.style.transform = 'translateX(0)'; });
                    const onBack = (e2) => {
                        if (e2.propertyName !== 'transform') return;
                        fg.removeEventListener('transitionend', onBack);
                        finish();
                    };
                    fg.addEventListener('transitionend', onBack);
                }, 80);
            };
            fg.addEventListener('transitionend', onOut);
        };

        const slideBack = () => {
            el._swipeAnimating = true;
            animDone = false;
            const dur = rowW > 0 ? Math.max(120, Math.round(340 * (dx / rowW))) : 200;
            armSafety(dur + 250);
            fg.style.transition = `transform ${dur}ms cubic-bezier(0,0,0.2,1)`;
            requestAnimationFrame(() => { fg.style.transform = 'translateX(0)'; });
            const onBack = (ev) => {
                if (ev.propertyName !== 'transform') return;
                fg.removeEventListener('transitionend', onBack);
                finish();
            };
            fg.addEventListener('transitionend', onBack);
        };

        const onMove = (e) => {
            if (e.pointerId !== pointerId) return;
            const ddx = e.clientX - startX;
            const ddy = e.clientY - startY;
            if (!decided) {
                if (Math.abs(ddx) < 6 && Math.abs(ddy) < 6) return;
                decided = true;
                // Only a clearly-rightward drag is ours; otherwise bail so a
                // vertical scroll or a plain click is unaffected.
                if (ddx > 0 && Math.abs(ddx) > Math.abs(ddy)) {
                    dragging = true;
                    el.classList.add('swiping');
                    if (el._conv) this._swipingRows.add(el._conv.uuid);
                    try { avatarWrap.setPointerCapture(pointerId); } catch {}
                } else {
                    removeWin();
                    pointerId = null;
                    return;
                }
            }
            if (!dragging) return;
            e.preventDefault();
            dx = Math.max(0, ddx);
            fg.style.transform = `translateX(${dx}px)`;
            check.style.display = 'flex';
            const nowAbove = dx >= rowW * THRESHOLD;
            if (nowAbove !== above) {
                above = nowAbove;
                check.classList.toggle('above', above);
                if (navigator.vibrate) { try { navigator.vibrate(15); } catch {} }
            }
        };

        const onUp = (e) => {
            if (pointerId !== null && e.pointerId !== pointerId) return;
            removeWin();
            const wasDragging = dragging;
            const wasAbove = above;
            pointerId = null;
            decided = false;
            dragging = false;
            if (!wasDragging) return;
            swallowNextClick();
            if (wasAbove) commit(); else slideBack();
        };

        const onDown = (e) => {
            if (e.button !== undefined && e.button !== 0) return; // primary only
            if (el._swipeAnimating) return;
            pointerId = e.pointerId;
            startX = e.clientX; startY = e.clientY;
            dx = 0; decided = false; dragging = false; above = false;
            rowW = el.clientWidth;
            window.addEventListener('pointermove', onMove);
            window.addEventListener('pointerup', onUp);
            window.addEventListener('pointercancel', onUp);
        };

        avatarWrap.addEventListener('pointerdown', onDown);
        // Stop the avatar image's native drag from hijacking the gesture.
        avatarWrap.querySelectorAll('img').forEach(img => { img.draggable = false; });
    }

    setFilterQuery(query) {
        this.filterQuery = (query || '').toLowerCase().trim();
        this._applyFilter();
    }

    /**
     * Force every row to hide while a search is in flight. Used by the
     * top search bar so the visible conv-list clears the moment the
     * user starts typing — otherwise the previously-visible (matching)
     * rows stay on screen until the API responds, which reads as "did
     * anything happen?". Pair with `setFilterQuery(...)` to release.
     *
     * We also hide the entire conv-list container (display:none) during
     * loading. Without that, conv-list's `flex: 1` keeps it taking
     * 100% of the sidebar's remaining height even when every row is
     * hidden, which pushed the `#search-results` panel below the fold
     * — the spinner appeared centered/low first, then jumped up as
     * sections rendered and conv-list shrank. Hiding the container
     * collapses it to zero so the spinner anchors at the top from the
     * very first frame.
     */
    setSearchLoading(loading) {
        this._searchLoading = !!loading;
        if (this.container) {
            this.container.style.display = loading ? 'none' : '';
        }
        this._applyFilter();
    }

    _applyFilter() {
        const q = this.filterQuery;
        const loading = this._searchLoading;
        for (const item of this._itemNodes.values()) {
            const conv = item.el._conv;
            if (!conv) continue;
            if (loading) {
                // Clear everything visually so only the search spinner
                // is in view while results are being fetched.
                item.el.style.display = 'none';
                continue;
            }
            if (q.length === 0) {
                item.el.style.display = '';
            } else {
                // Match display name + JID local part only (text before '@').
                // The domain is shared by every contact / room on the same
                // server and would otherwise be noisy. Mirrors Android's
                // ListItem.matchInItem / matchesConversation behaviour.
                const name = (conv.name || '').toLowerCase();
                const jid = conv.jid || '';
                const at = jid.indexOf('@');
                const local = (at >= 0 ? jid.substring(0, at) : jid).toLowerCase();
                item.el.style.display =
                        (name.includes(q) || local.includes(q)) ? '' : 'none';
            }
        }
    }

    /**
     * Mute duration submenu shown after the user picks "Disable
     * notifications" in the chat-list context menu. Mirrors the
     * Android array R.array.mute_options_durations + the "Forever"
     * sentinel. -1 → mute until further notice; otherwise the value
     * is a millisecond offset added to "now" by the caller.
     */
    _showMuteDurationMenu(e, conv) {
        document.querySelector('.conv-ctx-menu')?.remove();
        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';
        const options = [
            { label: '30 minutes', durationMs: 30 * 60 * 1000 },
            { label: '1 hour',     durationMs: 60 * 60 * 1000 },
            { label: '8 hours',    durationMs: 8 * 60 * 60 * 1000 },
            { label: '1 day',      durationMs: 24 * 60 * 60 * 1000 },
            { label: '7 days',     durationMs: 7 * 24 * 60 * 60 * 1000 },
            { label: 'Forever',    durationMs: -1 },
        ];
        for (const opt of options) {
            const el = document.createElement('div');
            el.className = 'conv-ctx-item';
            el.textContent = opt.label;
            el.addEventListener('click', () => {
                menu.remove();
                if (this.onMute) this.onMute(conv, opt.durationMs);
            });
            menu.appendChild(el);
        }
        document.body.appendChild(menu);
        this._positionMenu(menu, e);
        const close = (ev) => {
            if (!menu.contains(ev.target)) {
                menu.remove();
                document.removeEventListener('click', close);
            }
        };
        setTimeout(() => document.addEventListener('click', close), 10);
    }

    // Position a context menu at the cursor while keeping it fully on-screen:
    // opened low or near the right edge it would otherwise run off the viewport
    // (options below the fold become unreachable). Menu must already be in the DOM.
    _positionMenu(menu, e) {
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

    _showConvContextMenu(e, conv) {
        // Toggle: if menu already open, close it
        const existing = document.querySelector('.conv-ctx-menu');
        if (existing) { existing.remove(); return; }

        const menu = document.createElement('div');
        menu.className = 'conv-ctx-menu';

        // Pin / Unpin — star icon matches the row indicator and Android.
        const pinBtn = document.createElement('div');
        pinBtn.className = 'conv-ctx-item';
        pinBtn.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z"/></svg>';
        pinBtn.appendChild(document.createTextNode(
                conv.pinned ? 'Unpin from top' : 'Pin to top'));
        pinBtn.addEventListener('click', () => {
            menu.remove();
            if (this.onPin) this.onPin(conv);
        });

        // Mute / Unmute — when not muted, opens the duration submenu.
        // When already muted, one-tap unmute (durationMs = 0).
        const muteBtn = document.createElement('div');
        muteBtn.className = 'conv-ctx-item';
        muteBtn.innerHTML = bellSvg(conv.muted ? 'off' : 'none')
                .replace(/width="14" height="14"/, 'width="18" height="18"');
        muteBtn.appendChild(document.createTextNode(
                conv.muted ? 'Enable notifications' : 'Disable notifications'));
        muteBtn.addEventListener('click', () => {
            menu.remove();
            if (conv.muted) {
                if (this.onMute) this.onMute(conv, 0);
            } else {
                this._showMuteDurationMenu(e, conv);
            }
        });

        const archiveBtn = document.createElement('div');
        archiveBtn.className = 'conv-ctx-item';
        archiveBtn.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M20.54 5.23l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.16.55L3.46 5.23C3.17 5.57 3 6.02 3 6.5V19c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V6.5c0-.48-.17-.93-.46-1.27zM12 17.5L6.5 12H10v-2h4v2h3.5L12 17.5zM5.12 5l.81-1h12l.94 1H5.12z"/></svg>';
        archiveBtn.appendChild(document.createTextNode('Close'));
        archiveBtn.addEventListener('click', () => {
            menu.remove();
            if (this.onArchive) this.onArchive(conv);
        });

        const deleteBtn = document.createElement('div');
        deleteBtn.className = 'conv-ctx-item delete';
        deleteBtn.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/></svg>';
        deleteBtn.appendChild(document.createTextNode('Delete'));
        deleteBtn.addEventListener('click', () => {
            menu.remove();
            if (this.onDelete) this.onDelete(conv);
        });

        menu.appendChild(pinBtn);
        menu.appendChild(muteBtn);
        menu.appendChild(deleteBtn);
        menu.appendChild(archiveBtn);

        // Position
        document.body.appendChild(menu);
        this._positionMenu(menu, e);

        // Close on click outside
        const close = (ev) => {
            if (!menu.contains(ev.target)) {
                menu.remove();
                document.removeEventListener('click', close);
            }
        };
        setTimeout(() => document.addEventListener('click', close), 10);
    }
}

/**
 * Notification bell variants matching the Android drawables exactly
 * (ic_notifications_off / ic_notifications_paused / ic_notifications_none
 * in src/main/res/drawable). Same path data, rescaled to 14×14 to match
 * the existing conv-pin star's footprint in the meta column.
 */
function bellSvg(kind) {
    if (kind === 'off') {
        return '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M20,18.69L7.84,6.14 5.27,3.49 4,4.76l2.8,2.8v0.01c-0.52,0.99 -0.8,2.16 -0.8,3.42v5l-2,2v1h13.73l2,2L21,19.72l-1,-1.03zM12,22c1.11,0 2,-0.89 2,-2h-4c0,1.11 0.89,2 2,2zM18,14.68L18,11c0,-3.08 -1.64,-5.64 -4.5,-6.32L13.5,4c0,-0.83 -0.67,-1.5 -1.5,-1.5s-1.5,0.67 -1.5,1.5v0.68c-0.15,0.03 -0.29,0.08 -0.42,0.12 -0.1,0.03 -0.2,0.07 -0.3,0.11h-0.01c-0.01,0 -0.01,0 -0.02,0.01 -0.23,0.09 -0.46,0.2 -0.68,0.31 0,0 -0.01,0 -0.01,0.01L18,14.68z"/></svg>';
    }
    if (kind === 'paused') {
        return '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M12,22c1.1,0 2,-0.9 2,-2h-4c0,1.1 0.89,2 2,2zM18,16v-5c0,-3.07 -1.64,-5.64 -4.5,-6.32L13.5,4c0,-0.83 -0.67,-1.5 -1.5,-1.5s-1.5,0.67 -1.5,1.5v0.68C7.63,5.36 6,7.93 6,11v5l-2,2v1h16v-1l-2,-2zM14.5,9.8l-2.8,3.4h2.8L14.5,15h-5v-1.8l2.8,-3.4L9.5,9.8L9.5,8h5v1.8z"/></svg>';
    }
    if (kind === 'none') {
        return '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M12,22c1.1,0 2,-0.9 2,-2h-4c0,1.1 0.9,2 2,2zM18,16v-5c0,-3.07 -1.63,-5.64 -4.5,-6.32L13.5,4c0,-0.83 -0.67,-1.5 -1.5,-1.5s-1.5,0.67 -1.5,1.5v0.68C7.64,5.36 6,7.92 6,11v5l-2,2v1h16v-1l-2,-2zM16,17L8,17v-6c0,-2.48 1.51,-4.5 4,-4.5s4,2.02 4,4.5v6z"/></svg>';
    }
    return '';
}

function formatTime(timestamp) {
    if (!timestamp) return '';
    const date = new Date(timestamp);
    const now = new Date();
    const diff = now - date;

    if (date.toDateString() === now.toDateString()) {
        return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    }

    const yesterday = new Date(now);
    yesterday.setDate(yesterday.getDate() - 1);
    if (date.toDateString() === yesterday.toDateString()) {
        return 'Yesterday';
    }

    if (diff < 7 * 24 * 60 * 60 * 1000) {
        return date.toLocaleDateString([], { weekday: 'short' });
    }

    return date.toLocaleDateString([], { month: 'short', day: 'numeric' });
}
