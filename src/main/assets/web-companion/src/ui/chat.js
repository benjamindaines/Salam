/**
 * Chat view — matches Android Conversations app styling.
 * Message bubbles, inline images, date separators, typing indicator.
 */

import { avatarColor } from './colors.js';
import { avatarDataUrl, base64ToBlobUrl, canViewOnceMedia, createCircularProgress, downloadIconSvg, fileDescription, formatFileSize, isBrowserPlayableVideo, viewOnceIconSvg } from './utils.js';

// Bound the rendered message list. During an active chat pinned to the bottom, a
// live stream of pushes would otherwise grow this.messages + the DOM without
// limit (the audit's unbounded-DOM finding). Once past MAX_RENDERED we trim back
// to the TRIM_KEEP newest; the trimmed older messages stay re-fetchable via the
// existing load-more. Kept generous so normal reading never trims.
const MAX_RENDERED = 300;
const TRIM_KEEP = 180;

/** Detect text direction: 'rtl' if first strong char is RTL, else 'ltr'. */
function _detectDir(text) {
    if (!text) return 'ltr';
    const RTL_RE = /[\u0590-\u05FF\u0600-\u06FF\u0700-\u074F\u0750-\u077F\u08A0-\u08FF\uFB50-\uFDFF\uFE70-\uFEFF]/;
    const LTR_RE = /[A-Za-z\u00C0-\u024F\u1E00-\u1EFF]/;
    for (let i = 0; i < text.length; i++) {
        const ch = text[i];
        if (RTL_RE.test(ch)) return 'rtl';
        if (LTR_RE.test(ch)) return 'ltr';
    }
    return 'ltr';
}

export class ChatView {
    constructor(containerEl, composeEl, onSend) {
        this.container = containerEl;
        this.composeEl = composeEl;
        this.onSend = onSend;
        this.onFileAttach = null;
        this.onMediaRequest = null;
        this.onMediaDecodeError = null;
        this.onDownloadCheck = null;
        this.onDownloadConfirm = null;
        this.onViewOnceOpen = null; // callback(msg) — open a received view-once media once
        // uuid -> live one-time voice player element, so it survives bubble
        // re-renders while the note plays (re-mounted by _buildMessageElements).
        this._activeOneTime = new Map();
        this.onImageClick = null;
        this.onQuoteClick = null; // callback(originalUuid) — tap a quote to jump+flash it
        this.onLoadOlder = null;
        this.onContextAction = null; // (action, msg) callback
        this.onRetryMessage = null; // callback(msg) — tap error icon to resend
        this.onCancelEdit = null; // callback() — cancel edit mode
        this.onCancelReply = null; // callback() — cancel reply mode
        this.editOriginalBody = null; // original body when in edit mode
        this.messages = [];
        this.conversation = null;
        this._selectedUuids = new Set();
        this._selectionMode = false;
        this.onSelectionChange = null; // callback(selectedMessages[])
        this._loadingOlder = false;
        this._hasMore = true;
        this._currentAudio = null;
        this._currentAudioReset = null;
        this._pinToBottom = true;
        // Count of incoming messages that arrived while the user was scrolled
        // up — surfaced as a badge on the scroll-to-bottom button (mirrors the
        // Android FAB count). Reset to 0 on fresh load and when back at bottom.
        this._unreadBelow = 0;
        this._voiceSpeed = {}; // convUuid -> speed index (0=1x, 1=1.25x, 2=1.5x, 3=1.75x, 4=2x)
        // Historical-view mode: chat is parked on a search-jump context
        // window. Live pushes are tracked in the in-memory list but not
        // rendered to the DOM until the user explicitly returns to the
        // latest view. _historicalQueuedCount drives the "Back to chat"
        // pill label.
        this._historicalView = false;
        this._historicalQueuedCount = 0;
        this.onHistoricalQueueChange = null;       // callback(count)
        this.onExitHistoricalRequested = null;     // callback() — pill click
        this._setupCompose();
        this._setupScroll();
        this._setupDragDrop();
        this._setupScrollAnchor();
    }

    setConversation(conversation) {
        this.conversation = conversation;
        this.messages = [];
        this._hasMore = true;
        this._loadingOlder = false;
        this._showLoadMore = false;
        this._memberAvatars = null;
        // The MUC roster is per-group and loads async (fetchContactInfo). Reset
        // it on switch so a previous group's roster (e.g. a 300-member channel)
        // can't leak into THIS group's @mention list until the new one loads.
        this._mucMembers = null;
        this._membersCache = null;
        this._membersCacheSig = null;
        // Our own nick in this group (for bolding @mentions of us). Loaded
        // async via fetchContactInfo; reset on switch so a previous group's
        // nick can't bold the wrong word here.
        this._mucSelfNick = null;
        this._tabCompleteState = null;
        this._pinToBottom = true;
        // New conversation starts pinned to bottom, so nothing is below the
        // fold — clear the scroll-to-bottom unread counter.
        this._unreadBelow = 0;
        // Leaving a chat drops the unread anchor — popular apps keep
        // the divider only while you're inside the chat that earned it.
        this._unreadAnchor = null;
        this._autoScrolling = true; // suppress scroll events during clear
        this.container.innerHTML = '';
        this._autoScrolling = false;
        // A new conversation gets the fresh-chat treatment — drop any
        // historical-view state from the previous chat so live pushes
        // here aren't silently swallowed by the gate, and the pill
        // hides until the user explicitly jumps to a search hit.
        if (this._historicalView || this._historicalQueuedCount) {
            this._historicalView = false;
            this._historicalQueuedCount = 0;
            this.onHistoricalQueueChange?.(0);
        }
    }

    setMessages(messages) {
        // Capture the user's pre-render anchor BEFORE we blow away the
        // DOM. _pinToBottom is the authoritative "user wants to follow
        // the tail" signal — set true by setConversation and explicit
        // scroll-to-bottom, set false by the divider path, and tracked
        // live by _setupScroll's scroll handler based on the user's
        // actual position. We can't use a distance-from-bottom
        // heuristic here because for a chat with only 1-2 unread
        // messages the divider lands close enough to the bottom that
        // "within 100px" wrongly reads as at-the-bottom, and the next
        // server-merge render yanks the user down off the divider.
        const prevScrollTop = this.container.scrollTop;
        const prevScrollHeight = this.container.scrollHeight;
        const wasPinned = this._pinToBottom;
        this.messages = messages;
        this._autoScrolling = true;
        if (this._mutationObserver) this._mutationObserver.disconnect();
        this.container.innerHTML = '';
        // Wipe any "new messages while you were away" divider that the
        // live appendMessage path inserted — setMessages is a full
        // re-render and the divider is one-shot per chat session.
        this._awayDivider = null;
        // Show "Load more messages" button only when server says to (matches Android)
        if (this._showLoadMore) {
            this._showLoadMoreButton();
        }
        // Compute read markers: each user only at their latest read message
        this._readMarkerMap = this._computeReadMarkers(this.messages);
        // First-time entry into a chat with unread: openConversation
        // hands us _initialUnread > 0. Promote that one-shot count into
        // a sticky _unreadAnchor keyed by the first-unread message's
        // UUID, so the divider survives every subsequent setMessages
        // re-render (cache → server merge, _rerender on out-of-order
        // append, etc.) until the user leaves the chat.
        const initialUnread = this._initialUnread || 0;
        this._initialUnread = 0;
        let isFirstUnreadRender = false;
        if (initialUnread > 0) {
            const anchorIdx = Math.max(0, this.messages.length - initialUnread);
            const anchorMsg = this.messages[anchorIdx];
            if (anchorMsg && anchorMsg.uuid) {
                this._unreadAnchor = {
                    uuid: anchorMsg.uuid,
                    count: initialUnread,
                };
                isFirstUnreadRender = true;
            }
        }
        const dividerIdx = this._resolveUnreadAnchorIdx(this.messages);
        let unreadDivider = null;
        let lastDate = '';
        // Build the whole list in a fragment and insert ONCE. Appending each of
        // up to 300 messages (+ separators/markers) straight to the live
        // container triggered a style/layout invalidation per node on cold open;
        // one insert is far cheaper on low-end WebViews. (Mirrors the load-older
        // fragment path below.)
        const frag = document.createDocumentFragment();
        for (let i = 0; i < this.messages.length; i++) {
            const msg = this.messages[i];
            const dateStr = formatDate(msg.timestamp);
            if (dateStr !== lastDate) {
                this._renderDateSeparator(dateStr, frag);
                lastDate = dateStr;
            }
            if (i === dividerIdx) {
                unreadDivider = this._createUnreadDivider();
                frag.appendChild(unreadDivider);
            }
            this._renderMessage(msg, frag);
        }
        this.container.appendChild(frag);
        // Re-observe and attach load listeners to rendered media
        if (this._mutationObserver) {
            this._mutationObserver.observe(this.container, { childList: true, subtree: true });
        }
        this._observeMediaLoads(this.container);
        this._autoScrolling = false;
        if (unreadDivider && isFirstUnreadRender) {
            // First time entering the chat — scroll the divider to the
            // top of the viewport. Subsequent re-renders re-insert the
            // divider in place but preserve the user's current scroll
            // anchor (handled by the wasPinned branch below).
            this._pinToBottom = false;
            this._autoScrolling = true;
            requestAnimationFrame(() => {
                unreadDivider.scrollIntoView({ block: 'start' });
                requestAnimationFrame(() => { this._autoScrolling = false; });
            });
        } else if (!wasPinned && prevScrollHeight > 0) {
            // No divider in the new render AND the user wasn't pinned
            // to the bottom — they're parked somewhere they want to
            // stay (most commonly: just landed on the unread divider
            // from the previous cache-painted setMessages, now the
            // server-fetched merge is re-rendering). Preserve their
            // anchor relative to the bottom so the re-render doesn't
            // yank them down.
            this._autoScrolling = true;
            requestAnimationFrame(() => {
                const distanceFromBottom = prevScrollHeight - prevScrollTop;
                const newScrollHeight = this.container.scrollHeight;
                this.container.scrollTop = Math.max(0, newScrollHeight - distanceFromBottom);
                requestAnimationFrame(() => { this._autoScrolling = false; });
            });
        } else {
            this._scrollToBottom(true);
        }
    }

    _showLoadMoreButton() {
        const btn = document.createElement('div');
        btn.className = 'load-more-btn';
        btn.textContent = 'Load more messages';
        btn.addEventListener('click', async () => {
            if (this._loadingOlder) return;
            this._loadingOlder = true;
            btn.textContent = 'Loading...';
            const oldest = this.messages[0];
            const before = oldest ? oldest.timestamp : Date.now();
            try {
                if (this.onLoadOlder && this.conversation) {
                    await this.onLoadOlder(this.conversation.uuid, before);
                }
            } catch (err) {
                console.error('Load more failed:', err);
                btn.textContent = 'Load more messages';
                this._loadingOlder = false;
            }
        });
        this.container.appendChild(btn);
    }

    appendMessage(message) {
        // Historical view: chat is parked on a search-jump context window
        // — keep the in-memory list in sync so a later return-to-latest
        // can include this message, but don't render anything yet. The
        // pill counter advances and the user gets a visual cue.
        if (this._historicalView) {
            const alreadyKnown =
                    this.messages.some(m => m.uuid === message.uuid);
            if (!alreadyKnown) {
                this.messages.push(message);
                this._historicalQueuedCount++;
                this.onHistoricalQueueChange?.(this._historicalQueuedCount);
            }
            return;
        }
        // Already shown? The server-merge on chat-open replays messages we
        // already painted from cache. Re-appending a duplicate — especially an
        // out-of-order one, which forces a full _rerender — tears down and
        // rebuilds the whole list ~1s after open: the visible "shake". Skip it;
        // field changes (status/edit/delete) arrive via the dedicated update
        // paths, not appendMessage.
        if (this.messages.some(m => m.uuid === message.uuid)) {
            return;
        }
        // If the message is older than the newest, insert in sorted position
        // and re-render (handles bulk push of history messages in any order)
        const lastMsg = this.messages[this.messages.length - 1];
        if (lastMsg && message.timestamp < lastMsg.timestamp) {
            this.messages.push(message);
            this.messages.sort((a, b) => (a.timestamp || 0) - (b.timestamp || 0));
            this._rerender();
            return;
        }
        const lastDate = lastMsg ? formatDate(lastMsg.timestamp) : '';
        const newDate = formatDate(message.timestamp);
        if (newDate !== lastDate) {
            this._renderDateSeparator(newDate);
        }
        // First message that lands while the browser window is unfocused
        // gets a "New messages" divider above it so when the user comes
        // back they can spot exactly where they left off. Subsequent
        // unfocused messages just append below the divider naturally.
        // The divider persists through refocus until the next full
        // re-render (setMessages clears it).
        const isAway = typeof document !== 'undefined' && !document.hasFocus();
        if (isAway && !this._awayDivider) {
            this._awayDivider = document.createElement('div');
            this._awayDivider.className = 'unread-divider';
            const span = document.createElement('span');
            span.textContent = 'New messages';
            this._awayDivider.appendChild(span);
            this.container.appendChild(this._awayDivider);
        }
        this.messages.push(message);
        this._renderMessage(message);
        // Re-sync read markers so the new sender drops off any older marker
        this.refreshReadMarkers();
        // If the user is scrolled up, an incoming message lands below the fold
        // — bump the scroll-to-bottom badge count. Outgoing messages force a
        // scroll to bottom, so they never count. _scrollToBottom(false) below
        // refreshes the button (and badge via _refreshScrollBottomBtn).
        const isIncoming = !(message.status !== undefined && message.status !== 0);
        if (isIncoming && !this._pinToBottom) {
            this._unreadBelow++;
        }
        this._scrollToBottom(false);
        this.app?._refreshScrollBottomBtn?.();
        this._trimIfNeeded();
    }

    /**
     * Bound the rendered list during an active (pinned-to-bottom) chat so a live
     * stream of pushes can't grow this.messages + the DOM without limit. Trims
     * the oldest back to TRIM_KEEP and re-renders the (now-bounded) list, so
     * model and DOM stay 1:1 — every per-uuid mutator, read-marker recompute and
     * quote-jump keeps working unchanged. The trimmed history stays re-fetchable
     * via the existing load-more (we re-flag _hasMore). Only runs when pinned and
     * with no "New messages" away-divider present (_rerender would drop it), and
     * only in the live tail path (not the out-of-order/bulk-history merge, which
     * grows the TOP and must not be trimmed).
     */
    _trimIfNeeded() {
        if (!this._pinToBottom || this._awayDivider) return;
        if (this.messages.length <= MAX_RENDERED) return;
        this.messages = this.messages.slice(this.messages.length - TRIM_KEEP);
        this._hasMore = true;
        this._rerender();
    }

    /**
     * Replace the chat view with a slice of messages centred on the
     * search-jump target. Live pushes that arrive afterwards are
     * intercepted by `appendMessage` until the user explicitly leaves
     * historical view via the "Back to chat" pill.
     */
    enterHistoricalView(messages, targetUuid) {
        this._historicalView = true;
        this._historicalQueuedCount = 0;
        this.setMessages(messages || []);
        this.onHistoricalQueueChange?.(0);
        if (targetUuid) {
            // Defer to next frame so setMessages' DOM landed.
            setTimeout(() => {
                const el = this.container.querySelector(
                        `[data-uuid="${targetUuid}"]`);
                if (!el) return;
                el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                const target = el.classList.contains('message-row')
                        ? el
                        : (el.closest('.message-row') || el);
                target.classList.remove('flash-highlight');
                void target.offsetWidth;
                target.classList.add('flash-highlight');
                target.addEventListener(
                        'animationend',
                        () => target.classList.remove('flash-highlight'),
                        { once: true });
                // Reflect the jumped-to date even if scrollIntoView didn't move
                // (target already centered → no scroll event).
                this._updateDateFloatPill();
            }, 50);
        }
    }

    /**
     * Reset the historical-view flag and counter. Caller is expected to
     * follow up with `setMessages(latest)` so the chat resumes showing
     * the most recent slice.
     */
    exitHistoricalView() {
        this._historicalView = false;
        this._historicalQueuedCount = 0;
        this.onHistoricalQueueChange?.(0);
    }

    _rerender() {
        this.container.innerHTML = '';
        this._readMarkerMap = this._computeReadMarkers(this.messages);
        const dividerIdx = this._resolveUnreadAnchorIdx(this.messages);
        let lastDate = '';
        const frag = document.createDocumentFragment();
        for (let i = 0; i < this.messages.length; i++) {
            const msg = this.messages[i];
            const dateStr = formatDate(msg.timestamp);
            if (dateStr !== lastDate) {
                this._renderDateSeparator(dateStr, frag);
                lastDate = dateStr;
            }
            if (i === dividerIdx) {
                frag.appendChild(this._createUnreadDivider());
            }
            this._renderMessage(msg, frag);
        }
        this.container.appendChild(frag);
        this._observeMediaLoads(this.container);
        this._scrollToBottom(false);
    }

    _resolveUnreadAnchorIdx(messages) {
        if (!this._unreadAnchor) return -1;
        const idx = messages.findIndex(m => m.uuid === this._unreadAnchor.uuid);
        if (idx < 0) {
            // Anchor message gone (retracted, history-trimmed) — the
            // line is meaningless without its bubble, so drop it.
            this._unreadAnchor = null;
            return -1;
        }
        return idx;
    }

    _createUnreadDivider() {
        const count = this._unreadAnchor?.count || 0;
        const div = document.createElement('div');
        div.className = 'unread-divider';
        const span = document.createElement('span');
        span.textContent = count === 1
                ? '1 unread message'
                : count + ' unread messages';
        div.appendChild(span);
        return div;
    }

    _buildReadMarker(names) {
        const memberCount = this.conversation?.onlineNicks?.size || 0;
        const allRead = memberCount > 1 && names.length >= memberCount - 1;
        let text;
        if (allRead) {
            text = 'Everyone has read up to this point';
        } else if (names.length <= 3) {
            text = names.join(', ') + (names.length === 1 ? ' has' : ' have') + ' read up to this point';
        } else {
            text = names.slice(0, 2).join(', ') + ' and ' + (names.length - 2) + ' more have read up to this point';
        }
        const el = document.createElement('div');
        el.className = 'read-marker';
        el.textContent = text;
        el.title = names.join('\n');
        return el;
    }

    appendStatusMessage(text, icon, onCancel) {
        const host = this.composeEl || document.getElementById('compose');
        // Reuse the existing row when one is already on screen so the
        // cancel button stays the same DOM node + event listener across
        // upload-progress ticks. Recreating the row every ~300 ms was
        // the reason the X needed multiple taps — the button the user
        // tapped was already detached from the DOM by the time the
        // click event fired.
        // The row now lives as a sibling BEFORE compose (not inside),
        // so look it up in the parent — otherwise every progress tick
        // re-creates a row and they stack indefinitely.
        const parent = host?.parentNode;
        // Anchor the row above whichever input bar is currently visible: the
        // progress fill if present, else the recording bar while recording, else
        // compose. Otherwise the row renders BELOW the recording bar (which sits
        // before compose in the DOM) once compose is hidden.
        const computeAnchor = () => {
            const progressBar = parent?.querySelector('#upload-progress-bar');
            if (progressBar && progressBar.style.display !== 'none') return progressBar;
            const recBar = parent?.querySelector('#recording-bar');
            if (recBar && getComputedStyle(recBar).display !== 'none') return recBar;
            return host;
        };
        const existing = parent?.querySelector('.chat-status-message')
                || host?.querySelector('.chat-status-message');
        if (existing) {
            const span = existing.querySelector('.chat-status-text');
            if (span) span.textContent = text;
            // Keep it anchored above the visible input bar as visibility toggles.
            const anchor = computeAnchor();
            if (parent && anchor && existing !== anchor && existing.nextSibling !== anchor) {
                parent.insertBefore(existing, anchor);
            }
            return;
        }
        const el = document.createElement('div');
        el.className = 'chat-status-message';
        if (icon) {
            const svg = document.createElement('span');
            svg.innerHTML = icon;
            el.appendChild(svg);
        }
        const span = document.createElement('span');
        span.className = 'chat-status-text';
        span.textContent = text;
        el.appendChild(span);
        // Optional cancel affordance, docked to the far right of the row.
        // Caller passes a callback (e.g. for in-flight uploads); status
        // messages that can't be cancelled (DND, local time…) simply
        // don't pass one and the X never renders.
        if (typeof onCancel === 'function') {
            const cancelBtn = document.createElement('button');
            cancelBtn.type = 'button';
            cancelBtn.className = 'chat-status-cancel';
            cancelBtn.title = 'Cancel';
            cancelBtn.setAttribute('aria-label', 'Cancel');
            cancelBtn.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z"/></svg>';
            cancelBtn.addEventListener('click', (e) => {
                e.stopPropagation();
                try { onCancel(); } catch {}
            });
            el.appendChild(cancelBtn);
        }
        // Mount the status row as a sibling BEFORE compose so it takes
        // real space in the chat-view's flex-column layout: the messages
        // list shrinks by exactly the row's height (it's flex:1) and the
        // bubble stack is pushed up. Previously we appended into compose
        // with position:absolute;bottom:100% and the row overlapped the
        // last few bubbles. When an upload-progress fill exists, the row
        // sits ABOVE it so the visual stack is: [status row] → [3px
        // progress fill] → [compose].
        if (parent) {
            parent.insertBefore(el, computeAnchor());
        } else {
            this.container.appendChild(el);
        }
    }

    clearStatusMessage() {
        const host = this.composeEl || document.getElementById('compose');
        // Sweep ALL .chat-status-message rows from compose's parent — a
        // prior bug let multiple rows accumulate when the lookup in
        // appendStatusMessage missed the existing sibling. Stale rows
        // need to all go, not just the immediately-previous one.
        host?.parentNode?.querySelectorAll('.chat-status-message')
                .forEach(el => el.remove());
        // Defensive: also clear from compose's own subtree (legacy path)
        // and from the chat list (older legacy path).
        host?.querySelectorAll('.chat-status-message')
                .forEach(el => el.remove());
        this.container.querySelectorAll('.chat-status-message')
                .forEach(el => el.remove());
    }

    prependMessages(olderMessages) {
        this._showLoadingOlder(false);
        // Remove load-more button if present
        const loadBtn = this.container.querySelector('.load-more-btn');
        if (loadBtn) loadBtn.remove();
        if (!olderMessages.length) {
            this._hasMore = false;
            this._loadingOlder = false;
            return;
        }

        // Build older messages in a fragment
        const fragment = document.createDocumentFragment();
        let lastDate = '';
        for (const msg of olderMessages) {
            const dateStr = formatDate(msg.timestamp);
            if (dateStr !== lastDate) {
                const sep = document.createElement('div');
                sep.className = 'date-separator';
                sep.textContent = dateStr;
                fragment.appendChild(sep);
                lastDate = dateStr;
            }
            this._renderMessageTo(fragment, msg);
        }

        // Measure before inserting
        const prevHeight = this.container.scrollHeight;

        // Remove the first date separator if it duplicates
        const firstChild = this.container.firstChild;
        if (firstChild && firstChild.classList?.contains('date-separator')) {
            const lastOldDate = formatDate(olderMessages[olderMessages.length - 1]?.timestamp);
            if (firstChild.textContent === lastOldDate) {
                firstChild.remove();
            }
        }

        // Prepend
        this.container.insertBefore(fragment, this.container.firstChild);
        this.messages = [...olderMessages, ...this.messages];

        // Keep scroll position stable
        const newHeight = this.container.scrollHeight;
        this.container.scrollTop += (newHeight - prevHeight);

        this._loadingOlder = false;
        if (olderMessages.length < 30) {
            this._hasMore = false;
        }
    }

    removeMessage(uuid) {
        const idx = this.messages.findIndex(m => m.uuid === uuid);
        if (idx >= 0) this.messages.splice(idx, 1);
        const el = this.container.querySelector(`[data-uuid="${uuid}"]`);
        if (el) el.remove();
    }

    setMessageError(uuid, errorMessage) {
        // The context menu reads the message object captured in its render
        // closure (= this.messages[i]), so a live failure's error detail must
        // be written here — not just into the store/DOM — or "Show error
        // message" stays hidden until the message is re-fetched.
        const msg = this.messages.find(m => m.uuid === uuid);
        if (msg) msg.errorMessage = errorMessage;
    }

    updateMessageStatus(uuid, newStatus) {
        const msg = this.messages.find(m => m.uuid === uuid);
        if (msg) msg.status = newStatus;
        const el = this.container.querySelector(`[data-uuid="${uuid}"]`);
        if (el) {
            const statusEl = el.querySelector('.message-status');
            if (statusEl) {
                statusEl.replaceWith(statusEl.cloneNode(true));
                const freshEl = el.querySelector('.message-status');
                this._applyStatusIcon(freshEl, newStatus, msg);
            }
        }
    }

    _applyStatusIcon(el, status, msg) {
        if (status === 3) {
            el.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z"/></svg>';
            el.className = 'message-status error retry-failed';
            el.title = 'Tap to retry';
            el.addEventListener('click', (e) => {
                e.stopPropagation();
                if (this.onRetryMessage && msg) this.onRetryMessage(msg);
            });
        } else if (status >= 8) {
            // STATUS_SEND_DISPLAYED. Blue/coloured "read" tint is 1:1 only —
            // group readership is too noisy for a single icon, so MUCs keep
            // the plain (delivered) styling even though the data is correct.
            el.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M18,7l-1.41,-1.41 -6.34,6.34 1.41,1.41L18,7zM22.24,5.59L11.66,16.17 7.48,12l-1.41,1.41L11.66,19l12,-12 -1.42,-1.41zM0.41,13.41L6,19l1.41,-1.41L1.83,12 0.41,13.41z"/></svg>';
            el.className = this.conversation?.mode === 0 ? 'message-status read' : 'message-status';
            el.title = this.conversation?.mode === 0 ? 'Read' : 'Delivered';
        } else if (status >= 7) {
            el.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M18,7l-1.41,-1.41 -6.34,6.34 1.41,1.41L18,7zM22.24,5.59L11.66,16.17 7.48,12l-1.41,1.41L11.66,19l12,-12 -1.42,-1.41zM0.41,13.41L6,19l1.41,-1.41L1.83,12 0.41,13.41z"/></svg>';
            el.className = 'message-status';
            el.title = 'Delivered';
        } else if (status >= 2) {
            el.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M9,16.2L4.8,12l-1.4,1.4L9,19 21,7l-1.4,-1.4L9,16.2z"/></svg>';
            el.className = 'message-status';
            el.title = 'Sent';
        } else {
            el.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67V7z"/></svg>';
            el.className = 'message-status';
            el.title = 'Pending';
        }
    }

    /**
     * Remove the existing DOM node for `uuid` and re-render the message
     * from scratch using its current state. Used when an in-place patch
     * isn't enough — e.g. a file/image message gets deleted and the
     * bubble has to switch from the media layout to the deleted-text
     * layout, which `updateMessageInPlace` can't do because the
     * .message-body element doesn't exist until the deleted branch
     * builds it.
     */
    replaceMessage(uuid, msg) {
        if (!msg) return;
        const old = this.container.querySelector(`[data-uuid="${uuid}"]`);
        if (!old) return;
        // Replace in the in-memory list too so subsequent renders pick
        // up the new state.
        const idx = this.messages.findIndex(m => m.uuid === uuid);
        if (idx >= 0) {
            this.messages[idx] = msg;
        }
        const els = this._buildMessageElements(msg);
        if (!els || !els.length) return;
        const first = els[0];
        old.replaceWith(first);
        let prev = first;
        for (let i = 1; i < els.length; i++) {
            prev.parentNode?.insertBefore(els[i], prev.nextSibling);
            prev = els[i];
        }
    }

    /** Show the live one-time voice player in its bubble (and keep it across
     *  re-renders until unmounted). */
    mountOneTimePlayer(uuid, player) {
        this._activeOneTime.set(uuid, player);
        const msg = this.messages.find(m => m.uuid === uuid);
        if (msg) {
            this.replaceMessage(uuid, msg);
        } else {
            const ph = this.container.querySelector(
                `.message-media-placeholder.view-once[data-uuid="${uuid}"]`);
            if (ph) ph.replaceWith(player);
        }
    }

    unmountOneTimePlayer(uuid) {
        this._activeOneTime.delete(uuid);
    }

    updateMessageInPlace(uuid, msg) {
        const el = this.container.querySelector(`[data-uuid="${uuid}"]`);
        if (!el) return;
        // After an edit Android assigns the message a new uuid; mirror that on
        // the DOM so subsequent status pushes (which use the new uuid) match.
        if (msg && msg.uuid && msg.uuid !== uuid) {
            el.setAttribute('data-uuid', msg.uuid);
        }
        // Keep the ChatView's OWN message object in sync with the store — the
        // context menu and edit/quote read the render-closure message, so a
        // DOM-only patch would leave them on stale body/status (e.g. a resent
        // failed message would still offer "Send again"/"Show error message"
        // and edit the old text). updateMessageStatus/setMessageError do this
        // for their fields; mirror it here for the patcher's fields.
        const own = this.messages.find(m => m.uuid === uuid);
        if (own && msg) {
            if (msg.uuid !== undefined) own.uuid = msg.uuid;
            if (msg.body !== undefined) own.body = msg.body;
            if (msg.status !== undefined) own.status = msg.status;
            if (msg.edited !== undefined) own.edited = msg.edited;
            if (msg.isDeleted !== undefined) own.isDeleted = msg.isDeleted;
            if (msg.errorMessage !== undefined) own.errorMessage = msg.errorMessage;
        }
        const bubble = el.querySelector('.bubble');
        if (!bubble) return;
        // Update reactions
        let reactionsEl = bubble.querySelector('.message-reactions');
        const isSent = msg.status !== undefined && msg.status !== 0;
        if (msg.reactions && msg.reactions.length > 0) {
            const newReactions = this._buildReactions(msg, isSent);
            bubble.style.position = 'relative';
            bubble.style.marginBottom = '18px';
            if (reactionsEl) {
                reactionsEl.replaceWith(newReactions);
            } else {
                bubble.appendChild(newReactions);
            }
        } else if (reactionsEl) {
            reactionsEl.remove();
            bubble.style.marginBottom = '';
        }
        // Scroll to bottom if pinned (reaction on last message)
        this._scrollToBottom(false);
        // Update body — strip quote prefix so we don't duplicate the inline quote block
        const bodyEl = el.querySelector('.message-body');
        if (bodyEl && msg.body !== undefined) {
            const lines = (msg.body || '').split('\n');
            let inQuote = true;
            const normalLines = [];
            for (const line of lines) {
                if (inQuote && (line.startsWith('>') || line.startsWith('»'))) continue;
                inQuote = false;
                normalLines.push(line);
            }
            // Match the initial render: linkify URLs (+ MUC nick-highlight)
            // instead of plain textContent, otherwise an edited message loses
            // its hyperlinks.
            bodyEl.innerHTML = this._highlightNick(
                    this._linkify(normalLines.join('\n').trim()), isSent);
            // Re-prepend the inline "to X" / "whispered" label that the
            // body rewrite above wiped (plain whisper, no quote block).
            if (msg.isPrivate && msg.privateLabel
                    && !el.querySelector('.message-quote')
                    && !bodyEl.querySelector('.message-private')) {
                const label = document.createElement('span');
                label.className = 'message-private inline';
                label.textContent = msg.privateLabel + ' ';
                bodyEl.insertBefore(label, bodyEl.firstChild);
            }
        }
        // Show edited indicator (pencil icon, same position as initial render)
        if (msg.edited && !el.querySelector('.message-edited')) {
            const footer = el.querySelector('.message-footer');
            if (footer) {
                const edited = document.createElement('span');
                edited.className = 'message-edited';
                edited.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/></svg>';
                edited.title = 'Edited';
                const statusEl = footer.querySelector('.message-status');
                footer.insertBefore(edited, statusEl);
            }
        }
        // Handle deleted/retracted message
        if (msg.isDeleted) {
            // View-once tombstones (spent "Photo · viewed", or retracted /
            // deleted-for-me) have no `.message-body` and carry their own
            // placeholder + context-menu wiring. The partial text/media swap
            // below would set no text, strip the placeholder, leave a stale
            // <img> (browser image menu on right-click) and never bind the
            // app menu. Rebuild the whole row so the deleted-branch render
            // produces a clean, no-img tombstone with reactions/reply.
            if (msg.viewOnce) {
                this.replaceMessage(uuid, msg);
                return;
            }
            el.classList.add('deleted');
            // Mirror onto the outer wrapper only for true retractions, so
            // the "hide deleted messages" CSS rule can collapse the row.
            // A file/image whose local file is gone (isFileDeleted) is a
            // separate state — body reads "File deleted" and the row
            // stays visible regardless of the hide setting.
            const outer = el.closest('.message-row');
            if (outer && !msg.isFileDeleted) outer.classList.add('deleted');
            if (bodyEl) {
                bodyEl.textContent = msg.isFileDeleted
                        ? 'File deleted'
                        : 'This message was deleted';
                bodyEl.classList.add('deleted-text');
            }
            const media = el.querySelectorAll('.message-image, .message-video-wrap, .voice-player, .message-media-placeholder, .message-quote');
            media.forEach(m => m.remove());
        } else if (el.classList.contains('deleted')) {
            // Message was previously shown as deleted but is now available —
            // re-render just this message row
            const row = el.closest('.message-row');
            if (row) {
                const storedMsg = this.messages.find(m => m.uuid === uuid);
                if (storedMsg) {
                    storedMsg.isDeleted = false;
                    const frag = document.createDocumentFragment();
                    this._renderMessageTo(frag, storedMsg);
                    const newRow = frag.firstChild;
                    if (newRow) row.replaceWith(newRow);
                }
            }
        }
        // Handle file state updates from Android
        const ph = el.querySelector('.message-media-placeholder');
        if (ph) {
            // File size just arrived — update "Check size" to "Download [type]"
            if (msg.fileSize && msg.fileType && ph.textContent.includes('Check')) {
                ph.innerHTML = downloadIconSvg(msg.mimeType);
                ph.appendChild(document.createTextNode('Download ' + fileDescription(msg)));
                ph.dataset.ready = 'true';
                // Add file size to footer — but NOT for voice notes. They
                // carry the duration inline already, and the initial render
                // suppresses the footer-size span via the same isVoiceNote
                // gate (see _buildMessageElements). This path was missing
                // that gate, so a just-arrived voice note that briefly went
                // through the "Check size" placeholder kept a "9.0 KB · "
                // span in the footer that the older voice notes never had.
                const isVoiceNote = msg.hasMedia && isAudioMime(msg.mimeType);
                const isVideo = msg.mimeType && msg.mimeType.startsWith('video/');
                const footer = el.querySelector('.message-footer');
                if (footer && !footer.dataset.sizeAdded && !isVoiceNote && !isVideo) {
                    const timeSpans = footer.querySelectorAll('.message-time');
                    const timeEl = timeSpans[timeSpans.length - 1];
                    if (timeEl) {
                        const sizeSpan = document.createElement('span');
                        sizeSpan.className = 'message-time';
                        sizeSpan.textContent = msg.fileSize + ' · ';
                        footer.insertBefore(sizeSpan, timeEl);
                        footer.dataset.sizeAdded = 'true';
                    }
                }
            }
            // Download completed on Android — fetch the media regardless of
            // whether the placeholder was a "Downloading..." spinner (user
            // clicked download) or still a "Download image" / "Check size"
            // button (Android auto-downloaded without user action).
            if (msg.fileAvailable && !msg.needsDownload) {
                if (this.onMediaRequest) {
                    this.onMediaRequest(msg.uuid)?.catch(() => {
                        ph.innerHTML = downloadIconSvg(msg.mimeType);
                        ph.appendChild(document.createTextNode('Download ' + fileDescription(msg)));
                        ph.dataset.ready = 'true';
                        ph.dataset.downloading = '';
                    });
                }
            }
        }
        // Voice note played state — targeted toggle, preserves in-progress playback
        const playheadEl = el.querySelector('.voice-playhead');
        if (playheadEl) {
            playheadEl.classList.toggle('played', !!msg.played);
        }
    }

    showTyping(show, senderName) {
        // Typing is shown in the header status only, no bottom animation
    }

    _renderDateSeparator(dateStr, parent = this.container) {
        const el = document.createElement('div');
        el.className = 'date-separator';
        el.textContent = dateStr;
        parent.appendChild(el);
    }

    _renderMessageTo(parent, msg) {
        const els = this._buildMessageElements(msg);
        for (const el of els) parent.appendChild(el);
    }

    _renderMessage(msg, parent = this.container) {
        this._renderMessageTo(parent, msg);
        // Read-by markers: only for private groups (isGroupChat)
        if ((this.conversation?.isGroupChat || this.conversation?.mode === 1) && this._readMarkerMap) {
            const markers = this._readMarkerMap.get(msg.uuid);
            if (markers && markers.length > 0) {
                this._renderReadMarker(parent, markers);
            }
        }
    }

    _computeReadMarkers(messages) {
        // Only for private non-anonymous groups (matching Android)
        if (!this.conversation?.isGroupChat && this.conversation?.mode !== 1) return new Map();
        // Mirrors Android's MucOptions.getUser(marker) filter — drop
        // readers who are no longer members of the room (banned, kicked,
        // or left). When onlineNicks is unknown, fall back to showing
        // all markers so a missing roster doesn't blank the UI.
        const currentMembers = this.conversation?.onlineNicks;
        // Android algorithm: iterate newest-to-oldest.
        // For each message, show readers not yet "consumed".
        // Then consume the message's sender (their own message proves they read past it).
        const consumed = new Set(); // names already accounted for
        const markerMap = new Map(); // uuid -> [names]
        for (let i = messages.length - 1; i >= 0; i--) {
            const msg = messages[i];
            // Consume the sender FIRST — if they sent a message, they've read everything before it
            if (msg.status === 0 || msg.status === undefined) { // received message
                if (msg.senderName) consumed.add(msg.senderName);
                if (msg.counterpart) {
                    const parts = msg.counterpart.split('/');
                    if (parts.length > 1) consumed.add(parts[parts.length - 1]);
                }
            }
            // Then collect readers for this message
            if (msg.readBy) {
                const shown = [];
                for (const name of msg.readBy) {
                    if (consumed.has(name)) continue;
                    if (currentMembers && currentMembers.size > 0
                            && !currentMembers.has(name)) continue;
                    consumed.add(name);
                    shown.push(name);
                }
                if (shown.length > 0) {
                    markerMap.set(msg.uuid, shown);
                }
            }
            // Stop once all known users are consumed
            const memberCount = this.conversation?.onlineNicks?.size || 0;
            if (memberCount > 0 && consumed.size >= memberCount) break;
        }
        return markerMap;
    }

    refreshReadMarkers() {
        // Remove all existing read markers
        this.container.querySelectorAll('.read-marker').forEach(el => el.remove());
        // Only for private non-anonymous groups
        if (!this.conversation?.isGroupChat) return;
        // Recompute and re-render
        this._readMarkerMap = this._computeReadMarkers(this.messages);
        for (const msg of this.messages) {
            const markers = this._readMarkerMap?.get(msg.uuid);
            if (markers && markers.length > 0) {
                const msgEl = this.container.querySelector(`[data-uuid="${msg.uuid}"]`);
                if (msgEl) {
                    msgEl.after(this._buildReadMarker(markers));
                }
            }
        }
    }

    _renderReadMarker(parent, readBy) {
        parent.appendChild(this._buildReadMarker(readBy));
    }

    /**
     * Resolve the original message a quote refers to, for tap-to-jump.
     * Prefers the relay-provided quoteUuid when that message is loaded; else
     * matches the quoted text against loaded message bodies with whitespace
     * normalisation (the quote reconstruction can differ from the original by
     * trailing spaces / newline style). Returns a uuid (possibly an unloaded
     * quoteUuid, which the caller resolves via a context load), or null.
     */
    _resolveQuoteUuid(msg, quotedText) {
        // The relay (Android) resolves the quoted message against its DB and
        // sends quoteUuid — authoritative whether or not it's loaded here, so
        // prefer it: onQuoteClick flashes it if loaded, else loads it on
        // demand. Text matching is only a fallback for payloads with no
        // quoteUuid (older app versions, or quotes the phone couldn't resolve).
        // NOTE: quoteUuid is for the OUTER (depth-1) quote only — nested quotes
        // must resolve by text (see _matchQuotedText), so don't use this for them.
        // Never resolve a quote to the message that CONTAINS it. A reply whose
        // own body equals the quoted text (common with short/duplicate text like
        // "y") would otherwise match itself and "jump" in place.
        if (msg.quoteUuid && msg.quoteUuid !== msg.uuid) {
            return msg.quoteUuid;
        }
        return this._matchQuotedText(quotedText, msg);
    }

    /** Best-effort: find a loaded message whose body matches the quoted text,
     *  tolerating whitespace and a leading "Nick:" line (group quotes). Used as
     *  the fallback for quotes without a relay quoteUuid, and as the ONLY
     *  resolver for nested quotes (whose original has no quoteUuid). */
    _matchQuotedText(quotedText, msg) {
        const norm = (s) => (s || '').replace(/\s+/g, ' ').trim();
        // Strip a leading run of quote ('>'/'»') lines → the "reply part" of a
        // body. Lets a quote resolve to its DIRECT parent even when deeper
        // nested levels differ: a 3+ deep quote chain drops the oldest level
        // when composed, so the outer quote text equals the parent's reply text,
        // not its full (quote-prefixed) body.
        const replyPart = (s) => {
            const ls = (s || '').split('\n');
            let i = 0;
            while (i < ls.length && (ls[i].startsWith('>') || ls[i].startsWith('»'))) i++;
            return ls.slice(i).join('\n');
        };
        const raw = quotedText || '';
        const candidates = [];
        if (raw) candidates.push(raw);
        const nl = raw.indexOf('\n');
        if (nl > 0 && /:\s*$/.test(raw.slice(0, nl))) {
            const rest = raw.slice(nl + 1);
            if (rest.trim()) candidates.push(rest);
        }
        const targets = candidates.map(norm).filter(Boolean);
        // Only an EARLIER message can be the original (you can't quote a future
        // one), and never the quoting message itself — search from just before
        // it, newest-first, so a reply to a recent message wins over an older
        // duplicate and a "y" replying to a "y" can't resolve to itself.
        const selfUuid = msg && msg.uuid;
        let hi = this.messages.length - 1;
        if (selfUuid) {
            const si = this.messages.findIndex(m => m.uuid === selfUuid);
            if (si >= 0) hi = si - 1;
        }
        // Exact (normalised) match against the candidate's full body OR its
        // reply part, then prefix either way.
        for (const target of targets) {
            for (let i = hi; i >= 0; i--) {
                const m = this.messages[i];
                if (m.uuid === selfUuid) continue;
                if (norm(m.body) === target || norm(replyPart(m.body)) === target) {
                    return m.uuid;
                }
            }
        }
        for (const target of targets) {
            if (target.length <= 8) continue;
            for (let i = hi; i >= 0; i--) {
                const m = this.messages[i];
                if (m.uuid === selfUuid) continue;
                for (const b of [norm(m.body), norm(replyPart(m.body))]) {
                    if (b && (b.startsWith(target) || target.startsWith(b))) {
                        return m.uuid;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Build a `.message-quote` element from a group of parsed quote lines
     * ({depth,text}) — handles nested (depth>=2) quotes, media-by-content via
     * _renderQuoteContent, and the tap-to-jump handler. Shared by the
     * single-leading-quote path and the interleaved multi-quote path so both
     * render identically.
     */
    _buildTextQuoteBlock(quoteLines, msg) {
        const quoteBlock = document.createElement('div');
        quoteBlock.className = 'message-quote';
        quoteBlock.dir = 'auto';
        const innerLines = quoteLines.filter(l => l.depth >= 2).map(l => l.text);
        const outerLines = quoteLines.filter(l => l.depth === 1).map(l => l.text);
        if (innerLines.length > 0) {
            const innerContent = innerLines.join('\n').trim();
            const innerBlock = document.createElement('div');
            innerBlock.className = 'message-quote nested';
            this._renderQuoteContent(innerBlock, innerContent, msg, { nested: true });
            quoteBlock.appendChild(innerBlock);
        }
        if (outerLines.length > 0) {
            const outerContent = outerLines.join('\n').trim();
            if (innerLines.length === 0) {
                this._renderQuoteContent(quoteBlock, outerContent, msg);
            } else {
                const outerText = document.createElement('div');
                outerText.className = 'message-quote-body';
                outerText.dir = 'auto';
                outerText.innerHTML = this._linkify(outerContent);
                quoteBlock.appendChild(outerText);
            }
        }
        if (this.onQuoteClick) {
            const quotedTextForJump =
                    (outerLines.length ? outerLines : quoteLines.map(l => l.text))
                            .join('\n').trim();
            // Resolve now so the pointer cursor only appears when a tap will
            // actually jump. Quotes whose original can't be found (e.g. a
            // truncated/altered quote, or the message isn't in history) stay
            // non-interactive instead of teasing a dead click.
            const jumpUuid = this._resolveQuoteUuid(msg, quotedTextForJump);
            if (jumpUuid) {
                quoteBlock.style.cursor = 'pointer';
                quoteBlock.addEventListener('click', (e) => {
                    if (e.target.closest(
                            'a, button, .quote-media-btn, .message-media-placeholder,'
                            + ' .voice-player, .message-quote-thumb,'
                            + ' .message-quote-video-thumb, .quote-play-icon')) {
                        return;
                    }
                    // Re-resolve in case the list changed since render; fall
                    // back to the uuid resolved at render time.
                    const uuid = this._resolveQuoteUuid(msg, quotedTextForJump) || jumpUuid;
                    if (uuid) this.onQuoteClick(uuid);
                });
            }
        }
        return quoteBlock;
    }

    _buildMessageElements(msg) {
        // Status messages (system messages)
        if (msg.isStatus || msg.msgType === 3) {
            const el = document.createElement('div');
            el.className = 'date-separator';
            el.textContent = msg.body || '';
            return [el];
        }

        // Call messages
        if (msg.isCall || msg.msgType === 6) {
            const el = document.createElement('div');
            const missed = !msg.callSuccessful;
            el.className = 'call-message' + (missed ? ' missed' : '');
            // Pick icon based on direction and success (matching Android drawables)
            let icon;
            if (msg.callReceived) {
                icon = '<svg width="16" height="16" viewBox="0 0 24 24"><path fill="currentColor" d="' + (missed
                    ? 'M19.59,7L12,14.59 6.41,9H11V7H3v8h2v-4.59l7,7 9,-9z'
                    : 'M20,5.41L18.59,4 7,15.59V9H5v10h10v-2H8.41z') + '"/></svg>';
            } else {
                icon = '<svg width="16" height="16" viewBox="0 0 24 24"><path fill="currentColor" d="' + (missed
                    ? 'M3,8.41l9,9l7,-7V15h2V7h-8v2h4.59L12,14.59L4.41,7L3,8.41z'
                    : 'M9,5v2h6.59L4,18.59 5.41,20 17,8.41V15h2V5z') + '"/></svg>';
            }
            // Label matching Android format: [icon] Direction (duration) · Mon D, H:MM AM
            // Format duration like Android: "6 minutes", "2 hours", "45 seconds"
            const formatDur = (ms) => {
                if (!ms || ms <= 0) return null;
                const frames = [
                    [1000, 'second', 'seconds'],
                    [60000, 'minute', 'minutes'],
                    [3600000, 'hour', 'hours'],
                    [86400000, 'day', 'days'],
                ];
                for (let i = frames.length - 1; i >= 0; i--) {
                    const [dur, singular, plural] = frames[i];
                    const threshold = i > 0 ? frames[i - 1][0] / 2 : 0;
                    if (ms >= dur - threshold) {
                        const count = Math.floor(ms / dur) + (ms % dur > dur / 2 ? 1 : 0);
                        return count + ' ' + (count === 1 ? singular : plural);
                    }
                }
                return '0 seconds';
            };
            const dur = formatDur(msg.callDurationMs || msg.callDuration);
            let label;
            if (msg.callReceived) {
                if (missed) {
                    label = 'Missed call';
                } else if (dur) {
                    label = 'Incoming call (' + dur + ')';
                } else {
                    label = 'Incoming call';
                }
            } else {
                if (dur) {
                    label = 'Outgoing call (' + dur + ')';
                } else {
                    label = 'Outgoing call';
                }
            }
            const dateTime = formatCallDateTime(msg.timestamp);
            el.innerHTML = icon + ' ' + label + ' · ' + dateTime;
            return [el];
        }

        const el = document.createElement('div');
        const isSent = msg.status !== undefined && msg.status !== 0;
        const isFailed = msg.status === 3;

        // Message grouping
        const idx = this.messages.indexOf(msg);
        const prev = idx > 0 ? this.messages[idx - 1] : null;
        const next = idx < this.messages.length - 1 ? this.messages[idx + 1] : null;
        const sameSenderPrev = prev && !(prev.isStatus || prev.msgType === 3) && !(prev.isCall || prev.msgType === 6)
            && prev.status === msg.status && Math.abs(msg.timestamp - prev.timestamp) < 120000
            && ((isSent && prev.status !== 0) || (!isSent && prev.status === 0 && prev.senderName === msg.senderName));
        const sameSenderNext = next && !(next.isStatus || next.msgType === 3) && !(next.isCall || next.msgType === 6)
            && next.status === msg.status && Math.abs(next.timestamp - msg.timestamp) < 120000
            && ((isSent && next.status !== 0) || (!isSent && next.status === 0 && next.senderName === msg.senderName));

        let classes = 'message ' + (isSent ? 'sent' : 'received');
        if (isFailed) classes += ' failed';
        if (sameSenderPrev) classes += ' grouped';
        if (sameSenderPrev && !sameSenderNext) classes += ' group-last';
        if (!sameSenderPrev && sameSenderNext) classes += ' group-first';

        // Large emoji detection (exclude digits/numbers — Unicode \p{Emoji} matches 0-9)
        const trimmedBody = msg.body ? msg.body.trim() : '';
        const isEmojiOnly = trimmedBody && !msg.hasMedia && /^[\p{Emoji}\s]{1,8}$/u.test(trimmedBody)
            && trimmedBody.length <= 8 && !/^[\d\s]+$/.test(trimmedBody);
        if (isEmojiOnly) classes += ' emoji-msg';
        el.className = classes;

        const bubble = document.createElement('div');
        bubble.className = 'bubble';

        // Deleted or encryption-failed messages — render with italic muted text
        const isEncFailed = msg.encryption === 6 || msg.encryption === 7;
        if (msg.isDeleted || isEncFailed) {
            const delBody = document.createElement('div');
            delBody.className = 'message-body deleted-text';
            delBody.dir = 'auto';
            if (isEncFailed) {
                delBody.textContent = msg.body || (msg.encryption === 6
                    ? 'Message was not encrypted for this device.'
                    : 'Failed to decrypt OMEMO message.');
            } else if (msg.viewOnce && !isSent && !msg.body) {
                // Consumed view-once media: a "Photo/Video/Voice · viewed"
                // tombstone. Discriminated by an EMPTY body — the consume/wipe
                // clears the body, while a retraction or delete-for-me sets a
                // non-empty body ("message_retracted" / "deleted for me"), which
                // falls through to the generic tombstone (matches Android).
                delBody.textContent =
                        isAudioMime(msg.mimeType)
                                ? 'Voice note · viewed'
                                : (msg.mimeType && msg.mimeType.startsWith('video/'))
                                        ? 'Video · viewed'
                                        : 'Photo · viewed';
            } else {
                delBody.textContent = msg.isFileDeleted
                        ? 'File deleted'
                        : 'This message was deleted';
            }
            bubble.appendChild(delBody);

            const footer = document.createElement('div');
            footer.className = 'message-footer';
            if (!isSent && msg.senderName && this.conversation?.mode === 1) {
                const senderSpan = document.createElement('span');
                senderSpan.className = 'message-time';
                senderSpan.style.color = avatarColor(msg.senderName);
                senderSpan.textContent = msg.senderName;
                footer.appendChild(senderSpan);
                const dot = document.createElement('span');
                dot.className = 'message-time';
                dot.textContent = ' · ';
                footer.appendChild(dot);
            }
            const time = document.createElement('span');
            time.className = 'message-time';
            time.textContent = formatTime(msg.timestamp);
            footer.appendChild(time);
            // Encryption indicator
            const enc = msg.encryption;
            if (enc === 5 || enc === 3) {
                const lock = document.createElement('span');
                lock.className = 'message-lock omemo';
                lock.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
                footer.appendChild(lock);
            }
            // Checkmarks for sent — same as normal messages
            if (isSent) {
                const status = document.createElement('span');
                status.className = 'message-status';
                if (msg.status === 3) {
                    status.className = 'message-status error';
                    status.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z"/></svg>';
                } else if (msg.status >= 8) {
                    // 1:1 only — see _applyStatusIcon for the rationale.
                    status.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M18,7l-1.41,-1.41 -6.34,6.34 1.41,1.41L18,7zM22.24,5.59L11.66,16.17 7.48,12l-1.41,1.41L11.66,19l12,-12 -1.42,-1.41zM0.41,13.41L6,19l1.41,-1.41L1.83,12 0.41,13.41z"/></svg>';
                    status.className = this.conversation?.mode === 0 ? 'message-status read' : 'message-status';
                } else if (msg.status >= 7) {
                    status.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M18,7l-1.41,-1.41 -6.34,6.34 1.41,1.41L18,7zM22.24,5.59L11.66,16.17 7.48,12l-1.41,1.41L11.66,19l12,-12 -1.42,-1.41zM0.41,13.41L6,19l1.41,-1.41L1.83,12 0.41,13.41z"/></svg>';
                } else if (msg.status >= 2) {
                    status.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M9,16.2L4.8,12l-1.4,1.4L9,19 21,7l-1.4,-1.4L9,16.2z"/></svg>';
                } else {
                    status.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67V7z"/></svg>';
                }
                footer.appendChild(status);
            }
            bubble.appendChild(footer);

            // A *viewed* view-once tombstone (empty body) stays reactable, but
            // this deleted branch returns before the normal reaction block
            // (~line 2069) ever runs — so render its reactions here, mirroring
            // that block. Without this the reaction round-trips to the phone
            // and shows on Android but never appears on the web bubble.
            if (msg.viewOnce && !msg.body
                    && msg.reactions && msg.reactions.length > 0
                    && msg.encryption !== 6 && msg.encryption !== 7) {
                bubble.style.position = 'relative';
                bubble.style.marginBottom = '18px';
                bubble.appendChild(this._buildReactions(msg, isSent));
            }

            const innerRow = document.createElement('div');
            innerRow.className = 'message-row';
            // Received group tombstone keeps the avatar column so it lines up
            // with normal bubbles (and shows the sender tile like Android) —
            // without this the deleted bubble dropped to the gutter, avatar-less.
            if (!isSent && this.conversation?.mode === 1) {
                innerRow.appendChild(this._buildMessageAvatar(msg, sameSenderPrev));
            }
            innerRow.appendChild(bubble);
            el.appendChild(innerRow);
            // Wrap deleted / encryption-failed messages in the same
            // full-width `.message-row` selRow the regular render path
            // uses, so the multi-select tint and the jump-to-message
            // flash cover the full row width instead of just the
            // 75%-wide bubble. Carries data-uuid on the outer wrapper
            // for querySelector parity with the standard path.
            const selRow = document.createElement('div');
            selRow.className = 'message-row';
            // Tag the outer wrapper with `deleted` when the message is
            // retracted (not just encryption-failed) so the global
            // "hide deleted messages" CSS rule can collapse the row.
            // A missing local file (isFileDeleted) is not a retraction —
            // its body still reads "This message was deleted" for parity
            // but it must remain visible regardless of the setting.
            if (msg.isDeleted && !msg.isFileDeleted) selRow.classList.add('deleted');
            selRow.dataset.uuid = msg.uuid;
            selRow.appendChild(el);
            // File-deleted rows need a context menu for re-download and
            // delete; a *viewed* view-once tombstone (empty body) needs it for
            // reactions / reply (and to suppress the browser's native menu via
            // preventDefault). A retracted / deleted-for-me view-once has a
            // non-empty body and is a true retraction — stays unclickable.
            if (msg.isFileDeleted || (msg.viewOnce && !msg.body)) {
                el.dataset.uuid = msg.uuid;
                el.addEventListener('contextmenu', (ev) => {
                    ev.preventDefault();
                    if (this._selectionMode) {
                        this._toggleSelection(msg, selRow);
                    } else {
                        this._showContextMenu(ev, msg, el, isSent);
                    }
                });
                let lpTimer;
                selRow.addEventListener('touchstart', (ev) => {
                    lpTimer = setTimeout(() => {
                        ev.preventDefault();
                        if (this._selectionMode) {
                            this._toggleSelection(msg, selRow);
                        } else {
                            this._showContextMenu(ev, msg, el, isSent);
                        }
                    }, 500);
                }, { passive: false });
                selRow.addEventListener('touchend', () => clearTimeout(lpTimer));
                selRow.addEventListener('touchmove', () => clearTimeout(lpTimer));
            }
            return [selRow];
        }

        // Sender name for group chats — now shown in footer (matching Android)

        // Private ("whispered to X") indicator is rendered once, just before
        // the body, by the .message-private block further down — matching
        // Android's inline bold prefix. (A second copy used to render here as a
        // title above the bubble, which doubled the label.)

        // Promote pre-warmed IDB hits onto the msg before any media
        // branch decides what to render. Works for both images and
        // videos — the cache entry was populated by
        // _prewarmMediaBlobs, which now probes dimensions for both
        // mime types so the renderer can pre-size and avoid the
        // placeholder→media swap shifting the layout.
        if (msg.hasMedia && msg.mimeType
                && (msg.mimeType.startsWith('image/')
                        || msg.mimeType.startsWith('video/'))) {
            const cached = this.app?._mediaBlobCache?.[msg.uuid];
            if (cached?.blobUrl) {
                if (!msg.mediaBlobUrl) {
                    msg.mediaBlobUrl = cached.blobUrl;
                    if (msg.mimeType.startsWith('image/')) {
                        msg.imageData = '_blob_';
                    } else {
                        msg.mediaData = '_blob_';
                    }
                }
                if (cached.width && !msg.thumbWidth) msg.thumbWidth = cached.width;
                if (cached.height && !msg.thumbHeight) msg.thumbHeight = cached.height;
            }
        }

        // Inline image
        const isGif = msg.mimeType === 'image/gif';
        // Received view-once media never renders a thumbnail/inline media:
        // a privacy placeholder ("Tap to One-time view") that opens in the
        // lightbox a single time, or a spent tombstone once consumed. The
        // sender's OWN copy is hidden behind the same button — but opening it
        // never consumes (see openViewOnce), so the poster can re-open it freely.
        if (msg.viewOnce) {
            // A one-time voice note that's currently playing keeps its live
            // player element across re-renders (download/status updates would
            // otherwise rebuild the bubble back to "tap to listen").
            const activePlayer = this._activeOneTime.get(msg.uuid);
            if (activePlayer) {
                bubble.appendChild(activePlayer);
            } else {
                this._renderViewOnce(bubble, msg);
            }
        } else if (msg.hasMedia && msg.mimeType && msg.mimeType.startsWith('image/')) {
            const hasRealImageData = msg.mediaBlobUrl || (msg.imageData && msg.imageData !== '_blob_');
            if (hasRealImageData) {
                const img = document.createElement('img');
                img.className = 'message-image loaded';
                // Reserve the exact final display box up-front. The width/height
                // HTML attributes alone only settle once a freshly-decoded blob
                // loads, so on a cold chat open every image row grows on load and
                // the pinned view lurches (the "flicker on open"). An explicit
                // pixel box (object-fit:contain) holds the space before decode.
                if (!this._reserveMediaBox(img, msg) && msg.thumbWidth && msg.thumbHeight) {
                    img.width = msg.thumbWidth;
                    img.height = msg.thumbHeight;
                }
                img.src = msg.mediaBlobUrl || ('data:' + msg.mimeType + ';base64,' + msg.imageData);
                img.onerror = () => {
                    if (this.onMediaDecodeError) this.onMediaDecodeError(msg.uuid);
                };
                img.addEventListener('click', () => {
                    if (this.onImageClick) this.onImageClick(img.src, msg.senderName || '', undefined, msg);
                    else window.open(img.src, '_blank');
                });
                bubble.appendChild(img);
            } else if (msg.thumbnail) {
                const img = document.createElement('img');
                img.className = 'message-image loaded';
                if (!this._reserveMediaBox(img, msg) && msg.thumbWidth && msg.thumbHeight) {
                    img.width = msg.thumbWidth;
                    img.height = msg.thumbHeight;
                }
                img.src = 'data:image/jpeg;base64,' + msg.thumbnail;
                img.dataset.uuid = msg.uuid;
                const thumbWrap = document.createElement('div');
                thumbWrap.className = 'thumb-wrap';
                thumbWrap.appendChild(img);
                // GIFs: auto-download so animation plays; other images: click to load
                if (isGif && msg.needsDownload) {
                    const prog = this._addThumbProgress(thumbWrap);
                    msg._progressSetter = prog.setProgress;
                    if (this.onAutoDownload) this.onAutoDownload(msg.uuid, prog.setProgress);
                } else if (isGif && !msg.imageData) {
                    this._addThumbProgress(thumbWrap);
                    if (this.onGifFetch) this.onGifFetch(msg.uuid);
                } else {
                    thumbWrap.addEventListener('click', () => {
                        if (msg.mediaBlobUrl || (msg.imageData && msg.imageData !== '_blob_')) {
                            const src = msg.mediaBlobUrl || ('data:' + msg.mimeType + ';base64,' + msg.imageData);
                            if (this.onImageClick) this.onImageClick(src, msg.senderName || '', undefined, msg);
                        } else {
                            if (thumbWrap.querySelector('.thumb-loading, .thumb-progress')) return;
                            this._addThumbProgress(thumbWrap);
                            if (this.onMediaRequest) this.onMediaRequest(msg.uuid);
                        }
                    });
                }
                bubble.appendChild(thumbWrap);
            } else {
                const placeholder = document.createElement('div');
                placeholder.className = 'message-media-placeholder';
                placeholder.dataset.uuid = msg.uuid;
                if (msg.needsDownload && isGif) {
                    // GIF: auto-download with progress. Reserve the
                    // eventual image's box so the placeholder→<img>
                    // swap is a layout no-op.
                    this._applyPlaceholderSize(placeholder, msg);
                    const prog = createCircularProgress(true, 'small');
                    placeholder.appendChild(prog.el);
                    placeholder.appendChild(document.createTextNode('Downloading GIF...'));
                    msg._progressSetter = prog.setProgress;
                    if (this.onAutoDownload) this.onAutoDownload(msg.uuid, prog.setProgress);
                } else if (msg.needsDownload && !msg.fileAvailable) {
                    // Press-to-download button — render at its natural pill
                    // size, no pre-reserved image box.
                    this._setupDownloadPlaceholder(placeholder, msg, 'image');
                } else if (msg.deferDownload) {
                    // Historical (pre-login / scroll-up) image NOT auto-pulled
                    // from the phone — a thumbnail-less image would otherwise
                    // spin forever. Show a download button; the tap pulls the
                    // bytes on demand (onMediaRequest).
                    this._applyPlaceholderSize(placeholder, msg);
                    placeholder.innerHTML = downloadIconSvg(msg.mimeType);
                    placeholder.appendChild(
                            document.createTextNode('Download ' + fileDescription(msg)));
                    placeholder.addEventListener('click', () => {
                        if (placeholder.dataset.loading) return;
                        placeholder.dataset.loading = 'true';
                        msg.deferDownload = false;
                        placeholder.innerHTML = '';
                        const prog = createCircularProgress(true, 'small');
                        placeholder.appendChild(prog.el);
                        placeholder.appendChild(document.createTextNode('Loading...'));
                        if (this.onMediaRequest) this.onMediaRequest(msg.uuid);
                    });
                } else {
                    this._applyPlaceholderSize(placeholder, msg);
                    const prog = createCircularProgress(true, 'small');
                    placeholder.appendChild(prog.el);
                    placeholder.appendChild(document.createTextNode('Loading ' + fileDescription(msg) + '...'));
                    placeholder.addEventListener('click', () => {
                        if (this.onMediaRequest) this.onMediaRequest(msg.uuid);
                    });
                }
                bubble.appendChild(placeholder);
            }
        } else if (msg.hasMedia && msg.mimeType && msg.mimeType.startsWith('video/')) {
            const hasBlob = msg.mediaBlobUrl || (msg.mediaData && msg.mediaData !== '_blob_');
            if (hasBlob && isBrowserPlayableVideo(msg.mimeType, msg.body)) {
                const blobUrl = msg.mediaBlobUrl || base64ToBlobUrl(msg.mediaData, msg.mimeType);
                // Cache the minted URL on the message so a re-render reuses it
                // rather than leaking a fresh object URL (and pinning another
                // copy of the decoded video Blob) on every rebuild of the list.
                msg.mediaBlobUrl = blobUrl;
                const videoWrap = document.createElement('div');
                videoWrap.className = 'message-video-wrap';
                const video = document.createElement('video');
                video.className = 'message-video';
                // Same aspect-ratio reservation trick we use for images:
                // setting width/height attrs lets the browser compute
                // the box from aspect-ratio (with `height: auto` in CSS)
                // before metadata loads, so the placeholder→video swap
                // doesn't shift surrounding messages.
                if (!this._reserveMediaBox(video, msg) && msg.thumbWidth && msg.thumbHeight) {
                    video.width = msg.thumbWidth;
                    video.height = msg.thumbHeight;
                }
                video.src = blobUrl;
                video.preload = 'metadata';
                video.playsInline = true;
                video.muted = true;
                video.onerror = () => {
                    // Can't play — replace with download button
                    const desc = fileDescription(msg);
                    const fallback = document.createElement('div');
                    fallback.className = 'message-media-placeholder';
                    fallback.dataset.uuid = msg.uuid;
                    fallback.innerHTML = downloadIconSvg(msg.mimeType);
                    fallback.appendChild(document.createTextNode('Download ' + desc));
                    fallback.onclick = () => { const a = document.createElement('a'); a.href = blobUrl; a.download = 'video'; a.click(); };
                    videoWrap.replaceWith(fallback);
                };
                const playOverlay = document.createElement('div');
                playOverlay.className = 'message-video-play';
                playOverlay.innerHTML = '<svg width="48" height="48" viewBox="0 0 24 24" fill="white"><path d="M8 5v14l11-7z"/></svg>';
                videoWrap.appendChild(video);
                videoWrap.appendChild(playOverlay);
                videoWrap.addEventListener('click', () => {
                    if (this.onImageClick) this.onImageClick(blobUrl, '', 'video', msg);
                });
                bubble.appendChild(videoWrap);
            } else if (!hasBlob && msg.fileAvailable && isBrowserPlayableVideo(msg.mimeType, msg.body)) {
                // Playable video, file on phone but no blob yet — fetch on click
                const desc = fileDescription(msg);
                const placeholder = document.createElement('div');
                placeholder.className = 'message-media-placeholder';
                placeholder.dataset.uuid = msg.uuid;
                // Same pre-sizing as the image placeholder so the
                // eventual inline video doesn't shift surrounding
                // messages when it replaces this button.
                this._applyPlaceholderSize(placeholder, msg);
                placeholder.innerHTML = downloadIconSvg(msg.mimeType);
                placeholder.appendChild(document.createTextNode((msg.deferDownload ? 'Download ' : 'Open ') + desc));
                placeholder.addEventListener('click', () => {
                    if (placeholder.dataset.loading) return;
                    placeholder.dataset.loading = 'true';
                    placeholder.innerHTML = '';
                    const prog = createCircularProgress(true, 'small');
                    placeholder.appendChild(prog.el);
                    placeholder.appendChild(document.createTextNode('Loading...'));
                    msg._progressSetter = prog.setProgress;
                    if (this.onMediaRequest) this.onMediaRequest(msg.uuid, 'video');
                });
                bubble.appendChild(placeholder);
            } else if ((hasBlob || msg.fileAvailable) && !isBrowserPlayableVideo(msg.mimeType, msg.body)) {
                // Unsupported video format — show Open button (file already on phone)
                const desc = fileDescription(msg);
                const placeholder = document.createElement('div');
                placeholder.className = 'message-media-placeholder';
                placeholder.dataset.uuid = msg.uuid;
                placeholder.innerHTML = downloadIconSvg(msg.mimeType);
                placeholder.appendChild(document.createTextNode((msg.deferDownload ? 'Download ' : 'Open ') + desc));
                placeholder.addEventListener('click', () => this._loadFileWithProgress(placeholder, msg, desc));
                bubble.appendChild(placeholder);
            } else if (msg.thumbnail) {
                const videoWrap = document.createElement('div');
                videoWrap.className = 'message-video-wrap';
                const img = document.createElement('img');
                img.className = 'message-video';
                if (!this._reserveMediaBox(img, msg) && msg.thumbWidth && msg.thumbHeight) {
                    img.width = msg.thumbWidth;
                    img.height = msg.thumbHeight;
                }
                img.src = 'data:image/jpeg;base64,' + msg.thumbnail;
                const playOverlay = document.createElement('div');
                playOverlay.className = 'message-video-play';
                playOverlay.innerHTML = '<svg width="48" height="48" viewBox="0 0 24 24" fill="white"><path d="M8 5v14l11-7z"/></svg>';
                videoWrap.appendChild(img);
                videoWrap.appendChild(playOverlay);
                videoWrap.dataset.uuid = msg.uuid;
                videoWrap.addEventListener('click', async () => {
                    if (videoWrap.querySelector('.thumb-loading, .thumb-progress')) return;
                    const prog = this._addThumbProgress(videoWrap);
                    try {
                        if (!isBrowserPlayableVideo(msg.mimeType, msg.body)) {
                            if (this.onMediaRequest) await this.onMediaRequest(msg.uuid);
                        } else {
                            if (this.onMediaRequest) await this.onMediaRequest(msg.uuid, 'video');
                        }
                    } catch {
                        // Remove spinner on failure so user can retry
                        videoWrap.querySelectorAll('.thumb-loading, .thumb-progress').forEach(s => s.remove());
                    }
                });
                bubble.appendChild(videoWrap);
            } else {
                const placeholder = document.createElement('div');
                placeholder.className = 'message-media-placeholder';
                placeholder.dataset.uuid = msg.uuid;
                if (msg.needsDownload && !msg.fileAvailable) {
                    this._setupDownloadPlaceholder(placeholder, msg, 'video');
                } else {
                    const prog = createCircularProgress(true, 'small');
                    placeholder.appendChild(prog.el);
                    placeholder.appendChild(document.createTextNode('Loading ' + fileDescription(msg) + '...'));
                    placeholder.addEventListener('click', () => {
                        if (this.onMediaRequest) this.onMediaRequest(msg.uuid, 'video');
                    });
                }
                bubble.appendChild(placeholder);
            }
        } else if (msg.hasMedia && isAudioMime(msg.mimeType)) {
            if (msg.mediaBlobUrl || (msg.mediaData && msg.mediaData !== '_blob_')) {
                bubble.appendChild(this._createVoicePlayer(msg));
            } else {
                const placeholder = document.createElement('div');
                placeholder.className = 'message-media-placeholder';
                placeholder.dataset.uuid = msg.uuid;
                if (msg.needsDownload && !msg.fileAvailable) {
                    this._setupDownloadPlaceholder(placeholder, msg, 'audio');
                } else {
                    const prog = createCircularProgress(true, 'small');
                    placeholder.appendChild(prog.el);
                    placeholder.appendChild(document.createTextNode('Loading ' + fileDescription(msg) + '...'));
                    placeholder.addEventListener('click', () => {
                        placeholder.innerHTML = '';
                        const prog2 = createCircularProgress(true, 'small');
                        placeholder.appendChild(prog2.el);
                        placeholder.appendChild(document.createTextNode('Loading...'));
                        if (this.onMediaRequest) this.onMediaRequest(msg.uuid, 'audio');
                    });
                }
                bubble.appendChild(placeholder);
            }
        } else if (msg.hasMedia && msg.mimeType === 'application/pdf' && msg.thumbnail) {
            // PDF with thumbnail — show page preview with PDF icon overlay
            const pdfWrap = document.createElement('div');
            pdfWrap.className = 'message-pdf-wrap';
            pdfWrap.dataset.uuid = msg.uuid;
            const img = document.createElement('img');
            img.className = 'pdf-thumbnail';
            img.src = 'data:image/jpeg;base64,' + msg.thumbnail;
            if (msg.thumbWidth && msg.thumbHeight) {
                img.width = msg.thumbWidth;
                img.height = msg.thumbHeight;
            }
            pdfWrap.appendChild(img);
            const pdfIcon = document.createElement('div');
            pdfIcon.className = 'pdf-overlay-icon';
            pdfIcon.textContent = 'PDF';
            pdfWrap.appendChild(pdfIcon);
            pdfWrap.addEventListener('click', async () => {
                if (pdfWrap.dataset.loading) return;
                if (msg.mediaBlobUrl) {
                    window.open(msg.mediaBlobUrl, '_blank');
                    return;
                }
                pdfWrap.dataset.loading = 'true';
                try {
                    if (this.onMediaRequest) await this.onMediaRequest(msg.uuid);
                    if (msg.mediaBlobUrl) window.open(msg.mediaBlobUrl, '_blank');
                } catch {}
                pdfWrap.dataset.loading = '';
            });
            bubble.appendChild(pdfWrap);
        } else if (msg.hasMedia) {
            const placeholder = document.createElement('div');
            placeholder.className = 'message-media-placeholder';
            placeholder.dataset.uuid = msg.uuid;
            if (msg.needsDownload && !msg.fileAvailable) {
                this._setupDownloadPlaceholder(placeholder, msg, fileDescription(msg));
            } else {
                const desc = fileDescription(msg);
                placeholder.innerHTML = downloadIconSvg(msg.mimeType);
                placeholder.appendChild(document.createTextNode((msg.deferDownload ? 'Download ' : 'Open ') + desc));
                placeholder.addEventListener('click', () => this._loadFileWithProgress(placeholder, msg, desc));
            }
            bubble.appendChild(placeholder);
        }

        // Private ("to X" / "whispered") label is rendered AFTER the body below,
        // so we can prepend it inline to the body text — matching Android, where
        // a plain whisper reads "to X <text>" on one line. It only sits on its
        // own line when there's a reply/quote (or media) between it and the text.

        // Message body
        const trimmed = msg.body ? msg.body.trim() : '';
        const bodyIsUrl = msg.hasMedia && trimmed
            && (/^(https?|aesgcm|oob):\/\/\S+$/i.test(trimmed) || /^\|?\d+(\|\d+)*$/.test(trimmed));
        if (msg.body && !(msg.hasMedia && bodyIsUrl)) {
            const bodyText = msg.body;
            // Parse quoted lines: separate by depth level
            const lines = bodyText.split('\n');
            // Group contiguous quote (`>`/`»`) lines vs normal lines so quotes
            // appearing anywhere — and several separate quote blocks — each
            // render as their own quote, matching Android's handleTextQuotes.
            // The latched single-leading-quote parser below only ever caught a
            // quote at the very top, so a lead-in line or a second block fell
            // through as literal "> …" text.
            const _segs = [];
            for (const _l of lines) {
                const _t = (_l.startsWith('>') || _l.startsWith('»')) ? 'q' : 't';
                const _last = _segs[_segs.length - 1];
                if (_last && _last.type === _t) _last.lines.push(_l);
                else _segs.push({ type: _t, lines: [_l] });
            }
            const _qCount = _segs.filter(s => s.type === 'q').length;
            const _interleaved =
                    _qCount > 1 || (_qCount === 1 && _segs[0].type !== 'q');
            if (_interleaved) {
                for (const _seg of _segs) {
                    if (_seg.type === 'q') {
                        const _ql = _seg.lines.map(line => {
                            let depth = 0; let stripped = line;
                            while (/^[>»]\s?/.test(stripped)) {
                                depth++;
                                stripped = stripped.replace(/^[>»]\s?/, '');
                            }
                            return { depth, text: stripped };
                        });
                        bubble.appendChild(this._buildTextQuoteBlock(_ql, msg));
                    } else {
                        const _text = _seg.lines.join('\n').trim();
                        if (!_text) continue;
                        const _b = document.createElement('div');
                        _b.dir = 'auto';
                        if (/^geo:[-\d.,;=]+$/i.test(_text)) {
                            _b.className = 'message-transfer-btn';
                            _b.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z"/></svg> Show location';
                            const _geo = _text;
                            _b.addEventListener('click', () => {
                                window.open('https://www.openstreetmap.org/?' + _geo.replace('geo:', 'mlat=').replace(',', '&mlon='), '_blank');
                            });
                        } else {
                            _b.className = 'message-body';
                            _b.innerHTML = this._highlightNick(this._linkify(_text), isSent);
                        }
                        bubble.appendChild(_b);
                    }
                }
            } else {
            const quoteLines = []; // {depth, text} for each quoted line
            const normalLines = [];
            let inQuote = true;
            for (const line of lines) {
                if (inQuote && (line.startsWith('>') || line.startsWith('»'))) {
                    let depth = 0;
                    let stripped = line;
                    while (/^[>»]\s?/.test(stripped)) {
                        depth++;
                        stripped = stripped.replace(/^[>»]\s?/, '');
                    }
                    quoteLines.push({ depth, text: stripped });
                } else {
                    inQuote = false;
                    normalLines.push(line);
                }
            }

            // Render quote block if present (single leading quote — the
            // interleaved/multi-quote case is handled above).
            if (quoteLines.length > 0) {
                bubble.appendChild(this._buildTextQuoteBlock(quoteLines, msg));
            }

            // Render normal body
            const remaining = normalLines.join('\n').trim();
            // Hide URL body when media (image/video/audio) is already rendered above
            const isMediaUrl = msg.hasMedia && remaining
                && (/^(https?|aesgcm|oob):\/\/\S+$/i.test(remaining) || /^\|?\d+(\|\d+)*$/.test(remaining));
            const isAudioBody = msg.hasMedia && msg.mimeType && msg.mimeType.startsWith('audio/');
            if (remaining && !isMediaUrl && !isAudioBody) {
                const body = document.createElement('div');
                body.dir = 'auto';
                if (remaining === 'PING!!!' && this.conversation?.mode === 0) {
                    // Red/bold PING styling only in 1:1 chats. In groups
                    // the word loses its attention-grabbing role and we
                    // render it as ordinary text.
                    body.className = 'message-body ping-message';
                    body.textContent = remaining;
                } else if (/^geo:[-\d.,;=]+$/i.test(remaining)) {
                    // Geo URI — render as location button
                    body.className = 'message-transfer-btn';
                    body.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z"/></svg> Show location';
                    body.addEventListener('click', () => {
                        window.open('https://www.openstreetmap.org/?' + remaining.replace('geo:', 'mlat=').replace(',', '&mlon='), '_blank');
                    });
                    bubble.appendChild(body);
                } else if (isEmojiOnly && quoteLines.length === 0) {
                    body.className = 'message-body ' + (remaining.length <= 2 ? 'emoji-only' : 'emoji-few');
                    body.textContent = remaining;
                } else {
                    body.className = 'message-body';
                    body.innerHTML = this._highlightNick(this._linkify(remaining), isSent);
                }
                if (!body.parentElement) {
                    // when the body is *only* the URL the card already
                    // represents, drop the duplicate URL text.
                    // Detect this BEFORE building the card so the card
                    // knows whether it needs an inline preferred width
                    // (URL-only case — no body to drive bubble width) or
                    // can stretch via CSS width: 100% (body-visible case).
                    const bodyTextTrim = (remaining || '').trim();
                    const previewUrl = (msg.urlPreview && msg.urlPreview.u || '').trim();
                    const bodyIsJustUrl =
                        previewUrl &&
                        bodyTextTrim.toLowerCase() === previewUrl.toLowerCase();
                    // URL preview card sits above the body text inside the
                    // bubble — same vertical order as the Android renderer
                    // (item_message_content.xml). Suppressed entirely for
                    // quoted messages (replies) — matches Android.
                    if (msg.urlPreview && quoteLines.length === 0) {
                        const previewCard = this._buildUrlPreviewCard(
                                msg.urlPreview, bodyIsJustUrl);
                        if (previewCard) bubble.appendChild(previewCard);
                    }
                    if (!bodyIsJustUrl) {
                        bubble.appendChild(body);
                    }
                }
            }
            // Non-image/video/audio file with URL — render as file transfer button
            if (msg.hasMedia && remaining && !isMediaUrl
                && msg.mimeType && !msg.mimeType.startsWith('image/')
                && !msg.mimeType.startsWith('video/') && !msg.mimeType.startsWith('audio/')) {
                const btn = document.createElement('div');
                btn.className = 'message-transfer-btn';
                const ext = msg.mimeType.split('/').pop().toUpperCase();
                btn.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z"/></svg> ' + ext + ' file';
                btn.addEventListener('click', () => {
                    if (this.onMediaRequest) this.onMediaRequest(msg.uuid);
                });
                bubble.appendChild(btn);
            }
            } // end single-leading-quote (non-interleaved) body path
        }

        // Private ("to X" / "whispered") indicator — matches Android. A plain
        // whisper prepends the bold label INLINE to the start of the body text
        // ("to Ben send me ..."). When the message includes a reply/quote (or has
        // no text body, e.g. media), the label sits on its own line above instead.
        if (msg.isPrivate && msg.privateLabel) {
            const label = document.createElement('span');
            label.className = 'message-private';
            const firstQuote = bubble.querySelector('.message-quote');
            const firstBody = bubble.querySelector('.message-body');
            if (firstBody && !firstQuote) {
                label.classList.add('inline');
                label.textContent = msg.privateLabel + ' ';
                firstBody.insertBefore(label, firstBody.firstChild);
            } else {
                label.textContent = msg.privateLabel;
                bubble.insertBefore(label, firstQuote || firstBody || bubble.firstChild);
            }
        }

        // Footer: SenderName · Time → Lock → Edit → Checkmarks (matches Android)
        const footer = document.createElement('div');
        footer.className = 'message-footer';

        // Voice notes carry the sender's avatar in the player itself and
        // their duration as the inline timecode, so adding "Sender · 47.2
        // KB · " to the footer is pure noise — mirrors the Android tighten
        // path in MessageAdapter.displayStatus that pulls the row up tight.
        const isVoiceNote = msg.hasMedia && isAudioMime(msg.mimeType);

        // 1. Sender name in footer for group chats (colored, like Android)
        if (!isSent && msg.senderName && this.conversation?.mode === 1
                && !isVoiceNote) {
            const senderSpan = document.createElement('span');
            senderSpan.className = 'message-time';
            senderSpan.style.color = avatarColor(msg.senderName);
            senderSpan.textContent = msg.senderName;
            footer.appendChild(senderSpan);
            const dot = document.createElement('span');
            dot.className = 'message-time';
            dot.textContent = ' · ';
            footer.appendChild(dot);
        }

        // 2. File size (when available) — suppressed on plain image and video
        // bubbles since the media is the message and "287.3 KB · …" reads as
        // noise (mirrors the Android MessageAdapter.timeInfoBuilder gate).
        const isImageBubble =
            msg.hasMedia && msg.mimeType && msg.mimeType.startsWith('image/');
        const isVideoBubble =
            msg.hasMedia && msg.mimeType && msg.mimeType.startsWith('video/');
        // View-once media: the "(1)" badge is the bubble's info, so the file
        // size reads as noise (matches the Android gate).
        if (msg.fileSize && !isImageBubble && !isVideoBubble && !isVoiceNote && !msg.viewOnce) {
            const sizeSpan = document.createElement('span');
            sizeSpan.className = 'message-time';
            sizeSpan.textContent = msg.fileSize + ' · ';
            footer.appendChild(sizeSpan);
        }

        // Disappearing-message duration tag (24h/7d/90d) before the timestamp.
        if (msg.ephemeralTimer > 0) {
            const eph = document.createElement('span');
            eph.className = 'message-time message-ephemeral-tag';
            const s = msg.ephemeralTimer;
            const label = s === 86400 ? '24h' : s === 604800 ? '7d' : s === 7776000 ? '90d' : '';
            eph.textContent = label + ' · ';
            footer.appendChild(eph);
        }

        // 3. Timestamp
        const time = document.createElement('span');
        time.className = 'message-time';
        time.textContent = formatTime(msg.timestamp);
        footer.appendChild(time);

        // 2. Encryption indicator (after timestamp)
        const enc = msg.encryption;
        if (enc === 5 || enc === 3) {
            const lock = document.createElement('span');
            const isVerified = msg.encLabel === 'omemo-verified';
            lock.className = 'message-lock ' + (isVerified ? 'verified' : 'omemo');
            lock.title = isVerified ? 'Verified OMEMO' : 'OMEMO encrypted';
            if (isVerified) {
                lock.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm-2 16l-4-4 1.41-1.41L10 14.17l6.59-6.59L18 9l-8 8z"/></svg>';
            } else {
                lock.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
            }
            footer.appendChild(lock);
        } else if (enc === 1) {
            const lock = document.createElement('span');
            lock.className = 'message-lock pgp';
            lock.title = 'Encrypted (PGP)';
            lock.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
            footer.appendChild(lock);
        } else if (enc === 6) {
            const lock = document.createElement('span');
            lock.className = 'message-lock omemo';
            lock.title = 'Not encrypted for this device';
            lock.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"/></svg>';
            footer.appendChild(lock);
        } else if (enc === 7) {
            const lock = document.createElement('span');
            lock.className = 'message-lock warning';
            lock.title = 'Decryption failed';
            lock.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z"/></svg>';
            footer.appendChild(lock);
        }

        // 3. Edit indicator (after lock, before checkmarks)
        if (msg.edited) {
            const edited = document.createElement('span');
            edited.className = 'message-edited';
            edited.innerHTML = '<svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/></svg>';
            edited.title = 'Edited';
            footer.appendChild(edited);
        }

        // 4. Checkmark status (rightmost)
        if (isSent) {
            const status = document.createElement('span');
            status.className = 'message-status';
            this._applyStatusIcon(status, msg.status, msg);
            footer.appendChild(status);
        }

        bubble.appendChild(footer);

        // Build row: [avatar] [bubble] for received in groups
        const row = document.createElement('div');
        row.className = 'message-row';
        const isGroup = this.conversation?.mode === 1;
        if (!isSent && isGroup) {
            row.appendChild(this._buildMessageAvatar(msg, sameSenderPrev));
        }
        row.appendChild(bubble);


        // Reactions — on bubble bottom, extending sideways. A *viewed* view-once
        // (empty body) is "deleted" (bytes wiped) but its tombstone can still
        // carry reactions; a retracted view-once (non-empty body) cannot.
        if (msg.reactions && msg.reactions.length > 0
            && (!msg.isDeleted || (msg.viewOnce && !msg.body)) && msg.encryption !== 6 && msg.encryption !== 7) {
            bubble.style.position = 'relative';
            bubble.style.marginBottom = '18px';
            bubble.appendChild(this._buildReactions(msg, isSent));
        }

        el.appendChild(row);

        // Context menu (right-click / long-press) + selection mode
        el.dataset.uuid = msg.uuid;
        el.addEventListener('contextmenu', (e) => {
            // If text is highlighted within this bubble, defer to the browser's
            // native context menu (Copy, Search, etc.) instead of ours.
            const sel = window.getSelection();
            if (sel && !sel.isCollapsed && sel.toString().trim()
                    && (el.contains(sel.anchorNode) || el.contains(sel.focusNode))) {
                return;
            }
            e.preventDefault();
            if (this._selectionMode) {
                const wrapper = el.closest('.message-row') || el;
                this._toggleSelection(msg, wrapper);
            } else {
                this._showContextMenu(e, msg, el, isSent);
            }
        });

        // Full-width wrapper for selection highlight and click target
        const selRow = document.createElement('div');
        selRow.className = 'message-row';
        selRow.dataset.uuid = msg.uuid;
        selRow.appendChild(el);

        // Capture phase: block all clicks on media/links in selection mode
        selRow.addEventListener('click', (e) => {
            if (this._selectionMode) {
                e.preventDefault();
                e.stopImmediatePropagation();
                this._toggleSelection(msg, selRow);
            }
        }, true);
        let longPressTimer;
        selRow.addEventListener('touchstart', (e) => {
            longPressTimer = setTimeout(() => {
                e.preventDefault();
                if (this._selectionMode) {
                    this._toggleSelection(msg, selRow);
                } else {
                    this._enterSelectionMode(msg, selRow);
                }
            }, 500);
        }, { passive: false });
        selRow.addEventListener('touchend', () => clearTimeout(longPressTimer));
        selRow.addEventListener('touchmove', () => clearTimeout(longPressTimer));

        return [selRow];
    }

    _buildReactions(msg, isSent) {
        const reactionsEl = document.createElement('div');
        reactionsEl.className = 'message-reactions';
        for (const r of msg.reactions) {
            const chip = document.createElement('span');
            chip.className = 'reaction-chip' + (r.ours ? ' ours' : '');
            // Build via textContent, not innerHTML — r.emoji is a remote
            // string (a hostile peer can react with arbitrary text); innerHTML
            // here would be a stored-XSS sink if the phone ever forwards a
            // non-emoji reaction body.
            const emojiSpan = document.createElement('span');
            emojiSpan.className = 'r-emoji';
            emojiSpan.textContent = r.emoji;
            chip.appendChild(emojiSpan);
            if (r.count !== 1) {
                const countSpan = document.createElement('span');
                countSpan.className = 'r-count';
                countSpan.textContent = r.count;
                chip.appendChild(countSpan);
            }
            // Show reactor names on hover
            if (r.reactors && r.reactors.length > 0) {
                chip.title = r.reactors.join(', ');
            }
            chip.addEventListener('click', () => {
                if (this.onContextAction) this.onContextAction('toggleReaction', msg, r.emoji);
            });
            reactionsEl.appendChild(chip);
        }
        return reactionsEl;
    }

    _enterSelectionMode(msg, el) {
        this._selectionMode = true;
        this._selectedUuids.clear();
        this._selectedUuids.add(msg.uuid);
        el.classList.add('selected');
        this._notifySelectionChange();
    }

    _toggleSelection(msg, el) {
        if (this._selectedUuids.has(msg.uuid)) {
            this._selectedUuids.delete(msg.uuid);
            el.classList.remove('selected');
        } else {
            this._selectedUuids.add(msg.uuid);
            el.classList.add('selected');
        }
        if (this._selectedUuids.size === 0) {
            this.exitSelectionMode();
        } else {
            this._notifySelectionChange();
        }
    }

    exitSelectionMode() {
        this._selectionMode = false;
        this._selectedUuids.clear();
        this.container.querySelectorAll('.message-row.selected').forEach(el => el.classList.remove('selected'));
        if (this.onSelectionChange) this.onSelectionChange([]);
    }

    getSelectedMessages() {
        return this.messages.filter(m => this._selectedUuids.has(m.uuid));
    }

    _notifySelectionChange() {
        if (this.onSelectionChange) {
            this.onSelectionChange(this.getSelectedMessages());
        }
    }

    _insertMention(name) {
        const input = this.composeEl?.querySelector('.compose-input');
        if (!input) return;
        const mention = name + ' ';
        const pos = input.selectionStart || input.value.length;
        input.value = input.value.substring(0, pos) + mention + input.value.substring(pos);
        input.selectionStart = input.selectionEnd = pos + mention.length;
        input.focus();
        input.dispatchEvent(new Event('input'));
    }

    // Visitor in a moderated room: hide the participation-only message actions
    // (reply, react, edit, delete, moderate). Read-only actions — copy, forward,
    // download, etc. — stay. Mirrors Android's bubble-menu gating.
    _restrictMenuIfNotParticipating() {
        if (!(this.conversation?.mode === 1 && this.conversation?.mucParticipating === false)) {
            return;
        }
        ['ctx-reactions', 'ctx-quote', 'ctx-edit', 'ctx-delete', 'ctx-moderate'].forEach(id => {
            const el = document.getElementById(id);
            if (el) el.style.display = 'none';
        });
    }

    // Dismiss the message context menu on a click outside it, SWALLOWING that
    // click (capture-phase + stopPropagation) so it only closes the menu and
    // doesn't also trigger whatever is under the pointer (a bubble, link, the
    // compose box…). Clicks inside the menu pass through to the item handlers.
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

    _showContextMenu(e, msg, msgEl, isSent) {
        // No menu for status, RTP, or encryption-failed messages
        if (msg.msgType === 3 || msg.msgType === 6) return;
        if (msg.encryption === 6 || msg.encryption === 7) return;

        // Toggle: if menu already open, close it
        const existingMenu = document.getElementById('ctx-menu');
        if (existingMenu && existingMenu.style.display !== 'none') {
            existingMenu.style.display = 'none';
            document.querySelectorAll('.message.highlighted').forEach(el => el.classList.remove('highlighted'));
            return;
        }

        // Highlight message
        document.querySelectorAll('.message.highlighted').forEach(m => m.classList.remove('highlighted'));
        msgEl.classList.add('highlighted');

        const menu = document.getElementById('ctx-menu');
        const isFailed = msg.status === 3;
        const isReceived = msg.status === 0;
        const hasBody = msg.body && msg.body.trim().length > 0;

        // File-deleted rows get a streamlined two-option menu —
        // Download (file type) and Delete. Mirrors Android's behaviour.
        // A viewed view-once is NOT downloadable (its bytes are gone for good),
        // so it skips this branch and uses the normal menu (no Download).
        if (msg.isFileDeleted && !msg.viewOnce) {
            document.getElementById('ctx-reactions').style.display = 'none';
            ['ctx-copy', 'ctx-copy-url', 'ctx-quote',
             'ctx-forward', 'ctx-select', 'ctx-edit', 'ctx-send-again',
             'ctx-show-error', 'ctx-report-block']
                .forEach(id => {
                    const el = document.getElementById(id);
                    if (el) el.style.display = 'none';
                });
            const dl = document.getElementById('ctx-download');
            if (dl) {
                dl.style.display = 'flex';
                const typeLabel = msg.fileType || 'file';
                dl.lastChild.textContent = 'Download ' + typeLabel;
            }
            document.getElementById('ctx-delete').style.display = 'flex';
            const retractableMuc =
                this.conversation?.mode !== 1 || !!this.conversation?.stableId;
            this._canRetract = retractableMuc && !isReceived && !isFailed && msg.msgType !== 6;
            // Moderation now lives inside the Delete dialog (alongside
            // Retract and Delete-for-me), so the standalone kebab entry
            // stays hidden in every state.
            const modBtn = document.getElementById('ctx-moderate');
            if (modBtn) modBtn.style.display = 'none';
            this._restrictMenuIfNotParticipating();
            menu.style.display = 'block';
            menu.style.left = '0px';
            menu.style.top = '0px';
            requestAnimationFrame(() => {
                const mw = menu.offsetWidth;
                const mh = menu.offsetHeight;
                const x = Math.min(e.clientX || e.pageX, window.innerWidth - mw - 8);
                const y = Math.min(Math.max(8, e.clientY || e.pageY), window.innerHeight - mh - 8);
                menu.style.left = Math.max(8, x) + 'px';
                menu.style.top = Math.max(8, y) + 'px';
            });
            this._ctxMsg = msg;
            this._ctxMsgEl = msgEl;
            // Same click-outside-to-close handler the regular path uses,
            // so right-clicking a "File deleted" row dismisses the menu
            // when you click elsewhere just like any other message.
            this._closeMenuOnOutsideClick(menu, () => {
                menu.style.display = 'none';
                msgEl.classList.remove('highlighted');
            });
            return;
        }

        // The Download item is exclusive to file-deleted rows.
        const dlBtn = document.getElementById('ctx-download');
        if (dlBtn) dlBtn.style.display = 'none';
        const bodyTrimmed = hasBody ? msg.body.trim() : '';
        const bodyIsUrl = hasBody && (/^(https?|aesgcm|oob):\/\/\S+$/i.test(bodyTrimmed) || /^\|?\d+(\|\d+)*$/.test(bodyTrimmed));
        const bodyHasUrl = hasBody && /(https?|aesgcm):\/\/\S+/i.test(msg.body);

        // Reactions: show if not failed and not deleted — but a *viewed*
        // view-once tombstone (empty body) is still reactable. A retracted /
        // deleted-for-me view-once (non-empty body) is not.
        document.getElementById('ctx-reactions').style.display =
            (!isFailed && (!msg.isDeleted || (msg.viewOnce && !msg.body)) && msg.encryption !== 6 && msg.encryption !== 7) ? 'flex' : 'none';

        // Copy text: has text body, not just a URL for media
        document.getElementById('ctx-copy').style.display =
            (hasBody && !bodyIsUrl && msg.encryption !== 4) ? 'flex' : 'none';

        // Copy URL: body contains a URL, but not on file/image rows
        // (their body is the file URL itself — exposing it as
        // "Copy URL" is noise).
        document.getElementById('ctx-copy-url').style.display =
            (bodyHasUrl && !msg.hasMedia) ? 'flex' : 'none';

        // Quote: a sent/received message with a body, OR view-once media (which
        // is quoted as a sanitized "(1) Photo"/"(1) Video", never its URL).
        const isUnsent = msg.status === 1 || msg.status === 5 || msg.status === 6;
        document.getElementById('ctx-quote').style.display =
            ((hasBody || (msg.viewOnce && !msg.body)) && !isFailed && !isUnsent) ? 'flex' : 'none';

        // Forward: always unless failed — never for view-once media.
        document.getElementById('ctx-forward').style.display =
            (!isFailed && !msg.viewOnce) ? 'flex' : 'none';

        // Select: enter multi-select mode
        document.getElementById('ctx-select').style.display = 'flex';

        // Edit: only the LAST editable own message (mirrors Android's
        // isLastCorrectableMessage, and the ArrowUp-to-edit logic below).
        // We re-derive "last editable" here instead of trusting the raw
        // per-message flag because prior messages keep a stale editable:true
        // on the ChatView's own objects — the "un-flag previous" step only
        // touches the store, not this.messages — so after several sends every
        // own bubble would otherwise offer Edit. Private ("whispered")
        // messages are not editable, matching Android.
        let lastEditableUuid = null;
        for (let i = this.messages.length - 1; i >= 0; i--) {
            const m = this.messages[i];
            if (m.editable && !m.isPrivate && m.status !== 0) { lastEditableUuid = m.uuid; break; }
        }
        // Hide Edit while the thread is still loading/reconciling — the "last
        // editable" here could be stale (the real last message still on its way),
        // and editing it would go out as a new message instead of a correction.
        document.getElementById('ctx-edit').style.display =
            (!this.app?._openChatSyncing && !this.app?._threadBehindSidebar?.()
                && msg.uuid === lastEditableUuid) ? 'flex' : 'none';

        // Show error message: failed message that carries an error detail (mirrors Android).
        document.getElementById('ctx-show-error').style.display =
            (isFailed && msg.errorMessage) ? 'flex' : 'none';

        // Send again: only failed messages
        document.getElementById('ctx-send-again').style.display =
            isFailed ? 'flex' : 'none';

        // Delete: always shown, opens dialog with options
        document.getElementById('ctx-delete').style.display = 'flex';

        // Store whether "delete for everyone" is available.
        // Retraction works in 1:1 and in any MUC where the server
        // advertises stable stanza-IDs — mirrors the Android gate in
        // ConversationFragment.showDeleteDialog.
        const retractableMuc =
            this.conversation?.mode !== 1 || !!this.conversation?.stableId;
        // File-deleted rows had only their local file removed — the
        // remote message can still be retracted. True retractions block.
        const alreadyRetracted = msg.isDeleted && !msg.isFileDeleted;
        this._canRetract =
            retractableMuc
            && !isReceived
            && !isFailed
            && !alreadyRetracted
            && msg.msgType !== 6;
        // Moderation now folded into the Delete dialog; kebab entry
        // stays hidden so the UX is uniform with multi-select.
        const modBtn = document.getElementById('ctx-moderate');
        if (modBtn) modBtn.style.display = 'none';

        // "Report and Block" — only on received messages from a stranger
        // when the server advertises XEP-0377 and the message has a
        // stanza-id we can report. Mirrors Android's populateContextMenu
        // gate (isReceived && isWithStranger && serverMsgId && !blocked &&
        // hasSpamReporting).
        const reportBlockBtn = document.getElementById('ctx-report-block');
        if (reportBlockBtn) {
            const showReportBlock = isReceived
                && !!this.conversation?.isStranger
                && !!this.conversation?.hasSpamReporting
                && !this.conversation?.blocked
                && !!msg.serverMsgId;
            reportBlockBtn.style.display = showReportBlock ? 'flex' : 'none';
        }

        this._restrictMenuIfNotParticipating();

        menu.style.display = 'block';
        menu.style.left = '0px';
        menu.style.top = '0px';

        // Position — measure actual menu size then clamp to viewport. Use
        // offsetWidth/offsetHeight (layout size) rather than getBoundingClientRect
        // (which returns the scaled box during the ctxFadeIn 0.95→1 animation and
        // so under-measured the height, letting the menu run off the bottom).
        requestAnimationFrame(() => {
            const mw = menu.offsetWidth;
            const mh = menu.offsetHeight;
            const x = Math.min(e.clientX || e.pageX, window.innerWidth - mw - 8);
            const y = Math.min(Math.max(8, e.clientY || e.pageY), window.innerHeight - mh - 8);
            menu.style.left = Math.max(8, x) + 'px';
            menu.style.top = Math.max(8, y) + 'px';
        });

        this._ctxMsg = msg;
        this._ctxMsgEl = msgEl;

        this._closeMenuOnOutsideClick(menu, () => {
            menu.style.display = 'none';
            msgEl.classList.remove('highlighted');
        });
    }

    _addThumbProgress(parent) {
        const prog = createCircularProgress(true);
        const wrap = document.createElement('div');
        wrap.className = 'thumb-progress';
        wrap.appendChild(prog.el);
        parent.appendChild(wrap);
        return prog;
    }

    /** Color-seed for a message's letter-tile avatar. Aligns the in-chat tile
     *  with the sidebar/header, which key on the bare JID (matching Android's
     *  Contact/account tile), so a 1:1 letter tile no longer differs from the
     *  conversation-list row for the same person:
     *   - sent/own → account bare JID
     *   - 1:1 recv → contact bare JID (= sidebar/header key)
     *  MUC members keep the NICK seed: it's what the @mention popup and the
     *  members sheet also use, so all three surfaces stay consistent within a
     *  thread (a per-message realJid seed would diverge for MAM history rows
     *  that carry no trueCounterpart, and from those nick-keyed surfaces).
     *  Aligning every MUC surface to realJid is a separate, deeper change.
     *  (The sender-NAME label keeps its display-name seed, per MessageAdapter —
     *  only the tile background is touched here.) */
    _msgAvatarColorKey(msg) {
        const isSent = msg.status !== undefined && msg.status !== 0;
        if (isSent) {
            return this.conversation?.account || this.ownName || 'Me';
        }
        if (this.conversation?.mode === 1) {
            // MUC: nick seed (unchanged from prior behavior; consistent with
            // the mention popup + members sheet).
            return msg.senderName
                    || (msg.counterpart && msg.counterpart.includes('/')
                            ? msg.counterpart.split('/').pop() : msg.counterpart)
                    || '?';
        }
        return this.conversation?.jid || this.conversation?.name || '?';
    }

    _createVoicePlayer(msg, opts) {
        const isQuote = opts?.quote || false;
        const container = document.createElement('div');
        container.className = 'voice-player';

        const audio = new Audio(opts?.blobUrl || msg.mediaBlobUrl || ('data:' + msg.mimeType + ';base64,' + msg.mediaData));
        // Force the browser to fetch metadata up front so audio.duration
        // is a real number by the time the user taps play. Without this
        // some browsers report duration=NaN at click-time, which makes
        // progress = currentTime/NaN = NaN → the bar/playhead update is
        // skipped and the playhead looks stuck at 0 on first play.
        audio.preload = 'metadata';
        const playIcon = '<svg width="32" height="32" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>';
        const pauseIcon = '<svg width="32" height="32" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/></svg>';
        // One-time voice notes (view-once audio) use the same player but with a
        // STOP control instead of play/pause — see the oneTime branch below.
        const stopIcon = '<svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor"><rect x="6" y="6" width="12" height="12" rx="1.5"/></svg>';

        // Play/pause button (separate, always visible)
        const playBtn = document.createElement('button');
        playBtn.className = 'voice-play-btn';
        playBtn.innerHTML = playIcon;

        // Avatar / speed circle
        const avatarWrap = document.createElement('div');
        avatarWrap.className = 'voice-avatar-wrap';

        const avatarEl = document.createElement('div');
        avatarEl.className = 'voice-avatar';
        const isSent = msg.status !== undefined && msg.status !== 0;
        const isGroup = this.conversation?.mode === 1;
        // In 1:1 chats use conversation name (matches sidebar), in groups use sender nickname
        const senderName = isGroup
            ? (msg.senderName || msg.counterpart || '')
            : (isSent ? (this.conversation?.account?.split('@')[0] || this.ownName || 'Me') : (this.conversation?.name || this.conversation?.jid || ''));
        // Resolve the avatar shown inside the voice player. Mirrors the
        // message-row avatar logic above: in 1:1 the counterpart is the
        // only sender so conversation.avatar IS the right image, in
        // groups we look up the per-member avatar by senderName/nick.
        // The previous gate (`!msg.senderName && conversation.avatar`)
        // was wrong on both legs — senderName is typically set even in
        // 1:1, so conversation.avatar was never used, and groups never
        // consulted _memberAvatars at all. Either branch can return a
        // sha1 hash (member avatars live in AvatarCache) — handle that
        // so the image paints once the async fetch lands, not only on
        // the next chat reopen.
        let avatarData = null;
        if (isSent) {
            avatarData = this.ownAvatar;
        } else if (!isGroup) {
            avatarData = this.conversation?.avatar || null;
        } else {
            const nick = msg.senderName
                    || (msg.counterpart && msg.counterpart.includes('/')
                            ? msg.counterpart.split('/').pop() : null);
            if (nick && this._memberAvatars) {
                avatarData = this._memberAvatars[nick] || null;
            }
        }
        const isAvatarHash = avatarData && avatarData.length === 40
                && /^[a-f0-9]+$/.test(avatarData);
        if (isAvatarHash) {
            const url = this._avatarCache?.getSync(avatarData);
            if (url) {
                avatarEl.style.background = `url(${url}) center/cover`;
                avatarEl.textContent = '';
            } else if (senderName) {
                avatarEl.textContent = senderName.charAt(0).toUpperCase();
                avatarEl.style.background = avatarColor(this._msgAvatarColorKey(msg));
                avatarEl.dataset.avatarHash = avatarData;
                this._avatarCache?.get(avatarData);
            }
        } else if (avatarData) {
            avatarEl.style.background = `url(${avatarDataUrl(avatarData)}) center/cover`;
            avatarEl.textContent = '';
        } else if (senderName) {
            avatarEl.textContent = senderName.charAt(0).toUpperCase();
            avatarEl.style.background = avatarColor(this._msgAvatarColorKey(msg));
        }

        const speedOverlay = document.createElement('div');
        speedOverlay.className = 'voice-speed-overlay';
        speedOverlay.textContent = '1\u00D7';
        speedOverlay.style.display = 'none';

        avatarWrap.appendChild(avatarEl);
        avatarWrap.appendChild(speedOverlay);

        // Waveform + time
        const middle = document.createElement('div');
        middle.className = 'voice-middle';

        const waveWrap = document.createElement('div');
        waveWrap.className = 'voice-wave-wrap';
        const waveform = document.createElement('div');
        waveform.className = 'voice-waveform';
        const NUM_BARS = 40;
        const bars = [];
        for (let i = 0; i < NUM_BARS; i++) {
            const bar = document.createElement('span');
            bar.style.height = '3px';
            waveform.appendChild(bar);
            bars.push(bar);
        }
        // Use pre-computed waveform from Android (50 samples) — resample using peak (matches Android WaveformView)
        if (msg.waveform && msg.waveform.length > 0) {
            const src = msg.waveform;
            const maxH = 30;
            const minH = maxH * 0.08;
            for (let i = 0; i < NUM_BARS; i++) {
                const rangeStart = (i / NUM_BARS) * src.length;
                const rangeEnd = ((i + 1) / NUM_BARS) * src.length;
                let peak = 0;
                for (let j = Math.floor(rangeStart); j < Math.ceil(rangeEnd) && j < src.length; j++) {
                    if (src[j] > peak) peak = src[j];
                }
                // Bar heights stayed at integer px (Math.round) but were
                // additionally forced to even numbers via
                // `(h % 2 === 1 ? h + 1 : Math.max(2, h))`. That
                // collapsed neighbouring peaks (e.g. 0.45 → 14, 0.47 →
                // 14, 0.49 → 14, then 0.50 → 16) into the same height,
                // and a run of similar peaks looked like a flat
                // colored bar rather than a varying waveform. Drop the
                // even-snap; the 3 px-wide bars look fine at odd
                // pixel heights.
                const h = Math.round(minH + peak * (maxH - minH));
                bars[i].style.height = Math.max(2, h) + 'px';
            }
        } else {
            this._generateWaveform(msg, bars, NUM_BARS);
        }
        waveWrap.appendChild(waveform);

        // Playhead (received voice notes only; CSS hides it for sent)
        const playhead = document.createElement('div');
        playhead.className = 'voice-playhead';
        if (msg.played) playhead.classList.add('played');
        waveWrap.appendChild(playhead);

        const timeLabel = document.createElement('span');
        timeLabel.className = 'voice-time';
        // Seed from msg.duration (phone ships it in ms with the voice
        // bubble). Without this the label paints "0:00" on every chat
        // switch and then jumps to the real duration the moment the
        // audio element fires loadedmetadata — visible flicker.
        timeLabel.textContent = fmtDuration(
                msg.duration ? msg.duration / 1000 : 0);

        middle.appendChild(waveWrap);
        middle.appendChild(timeLabel);

        let playing = false;
        let speedTappedAt = 0;
        let speedHideTimer = null;
        const speeds = [1, 1.25, 1.5, 1.75, 2];
        const convUuid = this.conversation?.uuid;
        const getSpeedIdx = () => this._voiceSpeed[convUuid] ?? 0;
        const isReceivedMsg = msg.status === 0;

        const updatePlayhead = (progress) => {
            // Position the playhead in the bar-grid coordinate system,
            // not the wrap width: each bar is a fixed 3 px + 2 px gap,
            // so the played-bar boundary at fraction P sits at
            // P × (NUM_BARS*3 + (NUM_BARS-1)*2). Computing the playhead
            // off wrap.clientWidth (the previous approach) put it at
            // a different x than the boundary whenever the wrap was
            // narrower than the grid, so colored bars visibly ran past
            // the playhead. Same coordinate system → they always
            // track each other.
            const totalBarWidth = NUM_BARS * 3 + (NUM_BARS - 1) * 2;
            playhead.style.left = (progress * totalBarWidth) + 'px';
        };

        const updateBars = (progress) => {
            const activeCount = Math.floor(progress * NUM_BARS);
            for (let i = 0; i < NUM_BARS; i++) {
                bars[i].classList.toggle('played', i < activeCount);
            }
            updatePlayhead(progress);
        };

        const resetUI = () => {
            playing = false;
            speedTappedAt = 0;
            if (speedHideTimer) { clearTimeout(speedHideTimer); speedHideTimer = null; }
            playBtn.innerHTML = playIcon;
            speedOverlay.style.display = 'none';
            avatarEl.style.display = 'flex';
            audio.currentTime = 0;
            updateBars(0);
            timeLabel.textContent = fmtDuration(audio.duration || 0);
        };

        // One-time voice note: same UI, but the button is STOP (no pause), it
        // auto-plays once at 1×, and stopping or finishing consumes the note via
        // opts.onStop. Seek/speed still work within the single play session, but
        // the speed never persists to the global preference.
        if (opts?.oneTime) {
            let oneTimeSpeedIdx = 0;
            let started = false;
            container._oneTimeAudio = audio;
            const startOneTime = () => {
                if (this._currentAudio && this._currentAudio !== audio) {
                    this._currentAudio.pause();
                    if (this._currentAudioReset) this._currentAudioReset();
                }
                this._currentAudio = audio;
                this._currentAudioReset = () => {};
                audio.playbackRate = speeds[oneTimeSpeedIdx];
                speedOverlay.textContent = '1×';
                avatarEl.style.display = 'none';
                speedOverlay.style.display = 'flex';
                playing = true;
                started = true;
                playBtn.innerHTML = stopIcon;
                audio.play().catch(() => {
                    // Autoplay blocked (the user gesture was lost during the
                    // media fetch). Fall back to a PLAY affordance; the next tap
                    // starts it within a fresh gesture.
                    started = false;
                    playing = false;
                    playBtn.innerHTML = playIcon;
                    avatarEl.style.display = 'flex';
                    speedOverlay.style.display = 'none';
                });
                if (isReceivedMsg && !msg.played) {
                    msg.played = true;
                    playhead.classList.add('played');
                    if (this.onMarkPlayed) this.onMarkPlayed(msg.uuid, convUuid);
                }
            };
            playBtn.innerHTML = stopIcon;
            playBtn.addEventListener('click', () => {
                if (!started) { startOneTime(); return; }
                try { audio.pause(); } catch (e) {}
                if (opts.onStop) opts.onStop();
            });
            speedOverlay.addEventListener('click', () => {
                oneTimeSpeedIdx = (oneTimeSpeedIdx + 1) % speeds.length;
                const s = speeds[oneTimeSpeedIdx];
                audio.playbackRate = s;
                speedOverlay.textContent =
                    (s % 1 === 0 ? s : parseFloat(s.toFixed(2))) + '×';
            });
            audio.addEventListener('timeupdate', () => {
                if (audio.duration) {
                    updateBars(audio.currentTime / audio.duration);
                    timeLabel.textContent = fmtDuration(audio.currentTime);
                }
            });
            audio.addEventListener('loadedmetadata', () => {
                timeLabel.textContent = fmtDuration(audio.duration);
            });
            audio.addEventListener('ended', () => { if (opts.onStop) opts.onStop(); });
            audio.addEventListener('error', () => { if (opts.onStop) opts.onStop(); });
            waveWrap.addEventListener('click', (e) => {
                if (!audio.duration) return;
                const rect = waveWrap.getBoundingClientRect();
                const totalBarWidth = NUM_BARS * 3 + (NUM_BARS - 1) * 2;
                const x = e.clientX - rect.left;
                const progress = Math.max(0, Math.min(1, x / totalBarWidth));
                audio.currentTime = progress * audio.duration;
            });
            container.appendChild(avatarWrap);
            container.appendChild(playBtn);
            container.appendChild(middle);
            startOneTime();
            return container;
        }

        // Play/pause button click
        playBtn.addEventListener('click', () => {
            if (playing) {
                audio.pause();
                playing = false;
                playBtn.innerHTML = playIcon;
                // After 3 s of pause the speed-overlay reverts to the
                // avatar (matches Android). Tapping play again or
                // tapping the speed chip cancels this.
                if (speedHideTimer) clearTimeout(speedHideTimer);
                speedHideTimer = setTimeout(() => {
                    speedHideTimer = null;
                    if (!playing) {
                        speedOverlay.style.display = 'none';
                        avatarEl.style.display = 'flex';
                        speedTappedAt = 0;
                    }
                }, 3000);
            } else {
                // Stop any currently playing audio
                if (this._currentAudio && this._currentAudio !== audio) {
                    this._currentAudio.pause();
                    if (this._currentAudioReset) this._currentAudioReset();
                }
                this._currentAudio = audio;
                this._currentAudioReset = resetUI;
                // Cancel any pending "hide speed after pause" timer \u2014
                // we're playing again, the speed chip stays.
                if (speedHideTimer) { clearTimeout(speedHideTimer); speedHideTimer = null; }
                // If the audio sat at the end from a previous listen,
                // calling play() now fires 'ended' immediately (nothing
                // left to play). The 'ended' handler then resets the
                // play button to play icon and snaps the playhead back
                // to 0 \u2014 exactly the first-press flicker. Rewinding to
                // 0 here makes every press behave like a fresh start.
                if (audio.duration && audio.currentTime >= audio.duration - 0.05) {
                    audio.currentTime = 0;
                    updateBars(0);
                }
                const savedSpeed = speeds[getSpeedIdx()];
                audio.playbackRate = savedSpeed;
                speedOverlay.textContent = (savedSpeed % 1 === 0 ? savedSpeed : parseFloat(savedSpeed.toFixed(2))) + '\u00D7';
                audio.play().catch(() => {});
                playing = true;
                playBtn.innerHTML = pauseIcon;
                avatarEl.style.display = 'none';
                speedOverlay.style.display = 'flex';
                // First-play: flip played flag, turn playhead blue, notify Android
                if (isReceivedMsg && !msg.played) {
                    msg.played = true;
                    playhead.classList.add('played');
                    if (this.onMarkPlayed) {
                        this.onMarkPlayed(msg.uuid, convUuid);
                    }
                }
            }
        });

        speedOverlay.addEventListener('click', () => {
            speedTappedAt = Date.now();
            if (speedHideTimer) { clearTimeout(speedHideTimer); speedHideTimer = null; }
            // If not playing, schedule auto-hide from this tap
            if (!playing) {
                speedHideTimer = setTimeout(() => {
                    speedHideTimer = null;
                    speedOverlay.style.display = 'none';
                    avatarEl.style.display = 'flex';
                    speedTappedAt = 0;
                }, 3000);
            }
            const newIdx = (getSpeedIdx() + 1) % speeds.length;
            if (convUuid) this._voiceSpeed[convUuid] = newIdx;
            const s = speeds[newIdx];
            audio.playbackRate = s;
            speedOverlay.textContent = (s % 1 === 0 ? s : parseFloat(s.toFixed(2))) + '\u00D7';
            if (this.onSpeedChanged) this.onSpeedChanged(s);
        });

        audio.addEventListener('timeupdate', () => {
            if (audio.duration) {
                updateBars(audio.currentTime / audio.duration);
                timeLabel.textContent = fmtDuration(audio.currentTime);
            }
        });

        audio.addEventListener('loadedmetadata', () => {
            timeLabel.textContent = fmtDuration(audio.duration);
        });

        audio.addEventListener('ended', () => {
            playing = false;
            playBtn.innerHTML = playIcon;
            const keepSpeed = speedTappedAt > 0 && (Date.now() - speedTappedAt) < 3000;
            if (!keepSpeed) {
                speedOverlay.style.display = 'none';
                avatarEl.style.display = 'flex';
                speedTappedAt = 0;
            } else {
                if (speedHideTimer) clearTimeout(speedHideTimer);
                speedHideTimer = setTimeout(() => {
                    speedHideTimer = null;
                    if (!playing) {
                        speedOverlay.style.display = 'none';
                        avatarEl.style.display = 'flex';
                        speedTappedAt = 0;
                    }
                }, 3000 - (Date.now() - speedTappedAt));
            }
            updateBars(0);
            timeLabel.textContent = fmtDuration(audio.duration);
            // Auto-play next consecutive voice note (matching Android behavior)
            // Skip auto-advance for voice notes played from within a quote.
            if (!isQuote) {
                const msgIdx = this.messages.indexOf(msg);
                if (msgIdx >= 0 && msgIdx < this.messages.length - 1) {
                    const next = this.messages[msgIdx + 1];
                    if (next?.hasMedia && isAudioMime(next?.mimeType) && next?.mediaData) {
                        const nextEl = this.container.querySelector(`[data-uuid="${next.uuid}"] .voice-play-btn`);
                        if (nextEl) nextEl.click();
                    }
                }
            }
        });

        waveWrap.addEventListener('click', (e) => {
            if (!audio.duration) return;
            const rect = waveWrap.getBoundingClientRect();
            // Map clicks in the same bar-grid coordinate system the
            // playhead uses (above) so seek + paint stay consistent.
            // Clicks past the grid's right edge (only possible when the
            // bubble is wider than the bars + gaps) clamp to progress=1.
            const totalBarWidth = NUM_BARS * 3 + (NUM_BARS - 1) * 2;
            const x = e.clientX - rect.left;
            const progress = Math.max(0, Math.min(1, x / totalBarWidth));
            audio.currentTime = progress * audio.duration;
        });

        container.appendChild(avatarWrap);
        container.appendChild(playBtn);
        container.appendChild(middle);
        return container;
    }

    /**
     * Build the [avatar] cell for a received group-chat message row. Paints the
     * sender's avatar (image, or a colored first-letter tile) on the first
     * message of a same-sender group, and a hidden placeholder that reserves the
     * column for the rest so every bubble in the group stays left-aligned.
     * Shared by the normal render path and the deleted/tombstone branch — the
     * latter used to omit the column entirely, so a "This message was deleted"
     * bubble lost its avatar and jumped to the gutter (mismatch vs Android).
     */
    _buildMessageAvatar(msg, sameSenderPrev) {
        const avatarWrap = document.createElement('div');
        avatarWrap.className = 'msg-avatar';
        // Show avatar on first message in group (or standalone)
        if (!sameSenderPrev) {
            const senderName = msg.senderName || msg.counterpart || '?';
            // Try senderName first, then extract nick from counterpart JID
            let memberHashOrData = this._memberAvatars && this._memberAvatars[senderName];
            if (!memberHashOrData && msg.counterpart && msg.counterpart.includes('/')) {
                const nick = msg.counterpart.split('/').pop();
                memberHashOrData = this._memberAvatars && this._memberAvatars[nick];
            }
            // memberHashOrData is a sha1 hash (Phase 4+) — resolve via AvatarCache.
            // Backward-compat: if it looks like base64 (long), treat as inline data.
            const isHash = memberHashOrData && memberHashOrData.length === 40
                && /^[a-f0-9]+$/.test(memberHashOrData);
            if (isHash) {
                const url = this._avatarCache?.getSync(memberHashOrData);
                if (url) {
                    avatarWrap.style.background = `url(${url}) center/cover`;
                    avatarWrap.textContent = '';
                } else {
                    avatarWrap.textContent = senderName.charAt(0).toUpperCase();
                    avatarWrap.style.background = avatarColor(this._msgAvatarColorKey(msg));
                    avatarWrap.dataset.avatarHash = memberHashOrData;
                    // Kick off the async fetch; the app-level listener
                    // will paint the URL into every node with this hash.
                    this._avatarCache?.get(memberHashOrData);
                }
            } else if (memberHashOrData) {
                avatarWrap.style.background = `url(${avatarDataUrl(memberHashOrData)}) center/cover`;
                avatarWrap.textContent = '';
            } else {
                avatarWrap.textContent = senderName.charAt(0).toUpperCase();
                avatarWrap.style.background = avatarColor(this._msgAvatarColorKey(msg));
            }
            avatarWrap.style.cursor = 'pointer';
            avatarWrap.addEventListener('click', (e) => {
                e.stopPropagation();
                if (this._selectionMode) return;
                this._insertMention(senderName);
            });
            avatarWrap.addEventListener('contextmenu', (e) => {
                e.preventDefault();
                e.stopPropagation();
                if (this.onAvatarContextMenu) {
                    this.onAvatarContextMenu(e, msg);
                }
            });
        } else {
            avatarWrap.style.visibility = 'hidden';
        }
        return avatarWrap;
    }

    _setupDragDrop() {
        const chatView = document.getElementById('chat-view');
        const overlay = document.getElementById('drop-overlay');
        if (!chatView || !overlay) return;

        let dragCounter = 0;

        // True only for a real OS-file drag from the file manager. Chromium
        // synthesizes a File on dataTransfer when dragging an in-page
        // <img>/<video>/<a>, but those drags also carry a text/html or
        // text/uri-list payload and the synthetic File has an empty name —
        // a real OS-file drag has neither. Replaces the old internalDrag
        // flag, which relied on dragend firing reliably (it doesn't, e.g.
        // when the OS interrupts a drag) and silently swallowed drops
        // whenever it stuck true.
        const isExternalFileDrop = (e) => {
            const dt = e.dataTransfer;
            if (!dt || !dt.files || dt.files.length === 0) return false;
            const types = Array.from(dt.types || []);
            if (!types.includes('Files')) return false;
            // In-page <img>/element drags carry text/html (the element's markup)
            // and a synthetic File with an EMPTY name — exclude via text/html and
            // the empty-name check below. Do NOT exclude text/uri-list here: a
            // real OS file drag on Linux/GTK attaches the file:// URI as
            // text/uri-list, which is exposed only on `drop` (the drag phase
            // shows just 'Files', so the overlay still appears). Excluding it
            // silently swallowed those drops — overlay shown, nothing happened.
            // The empty-name check already rejects synthetic in-page Files, so
            // the uri-list exclusion was both redundant and harmful.
            if (types.includes('text/html')) return false;
            return Array.from(dt.files).every(f => f && f.name && f.name.length > 0);
        };

        // Drag-phase check (dragenter/over/leave). Browsers do NOT expose
        // dataTransfer.files during a drag — only on drop — so the overlay
        // can't use isExternalFileDrop above (it always reads 0 files mid-drag
        // and the drop-zone indicator never appeared). dataTransfer.types DOES
        // carry 'Files' for a real OS-file drag; an in-page <img>/<a> drag also
        // synthesizes 'Files' but additionally carries text/html or
        // text/uri-list, so we exclude those.
        const isExternalFileDrag = (e) => {
            const types = Array.from((e.dataTransfer && e.dataTransfer.types) || []);
            if (!types.includes('Files')) return false;
            return !types.includes('text/html') && !types.includes('text/uri-list');
        };

        // While the conversation list is showing (chat-view hidden), drops
        // would otherwise target chatView.conversation — whichever chat was
        // last open — because the listeners are window-level.
        const chatViewVisible = () => chatView.style.display !== 'none';

        // Window-level listeners are the canonical "drop anywhere on the
        // page" pattern. The earlier chatView-only path missed events when
        // the user dropped on a child element with its own pointer-events
        // styling or onto an overlay layered above chat-view, and the
        // browser fell back to its default (navigating to the file).
        // The bridge is down / reconnecting when the page is blurred. A drop then
        // can't reach the phone (it fails silently), so suppress the drop zone and
        // block the drop entirely while blurred.
        const isReconnecting = () => !!document.querySelector('.reconnecting-blur');
        const onEnter = (e) => {
            e.preventDefault();
            if (!chatViewVisible() || isReconnecting() || !isExternalFileDrag(e)) return;
            dragCounter++;
            overlay.style.display = 'flex';
        };
        const onLeave = (e) => {
            e.preventDefault();
            if (!chatViewVisible() || !isExternalFileDrag(e)) return;
            dragCounter--;
            if (dragCounter <= 0) {
                dragCounter = 0;
                overlay.style.display = 'none';
            }
        };
        const onOver = (e) => { e.preventDefault(); };
        const onDrop = (e) => {
            e.preventDefault();
            dragCounter = 0;
            overlay.style.display = 'none';
            // Blocked while reconnecting — sending now would fail silently into a
            // dead bridge. Tell the user to wait instead of swallowing the file.
            if (isReconnecting()) {
                this.app?._showToast?.('Reconnecting — try again in a moment');
                return;
            }
            if (!chatViewVisible() || !isExternalFileDrop(e)) {
                // This path used to return in total silence, so an
                // intermittently-rejected drop was undebuggable ("nothing in the
                // console"). Log WHY whenever the chat is open but the drop was
                // ignored — types/names pinpoint OS-drag quirks per platform.
                if (chatViewVisible() && e.dataTransfer) {
                    console.warn('[drop] ignored', {
                        types: Array.from(e.dataTransfer.types || []),
                        files: e.dataTransfer.files?.length || 0,
                        names: Array.from(e.dataTransfer.files || []).map(f => f.name),
                        conversation: this.conversation?.uuid || null,
                    });
                }
                return;
            }
            if (this.conversation && this.onFileAttach) {
                const dt = e.dataTransfer;
                // Capture folder entries SYNCHRONOUSLY — webkitGetAsEntry is only
                // valid during the drop event, though the entry objects stay
                // usable for the async recursive read below. A dropped folder
                // otherwise lands in dt.files as a bogus zero-byte entry (the
                // "uploaded the folder empty" bug); the entries API lets us walk
                // it and upload its files recursively instead.
                let entries = null;
                if (dt.items && dt.items.length && dt.items[0].webkitGetAsEntry) {
                    entries = [];
                    for (let i = 0; i < dt.items.length; i++) {
                        const en = dt.items[i].webkitGetAsEntry();
                        if (en) entries.push(en);
                    }
                }
                if (entries && entries.some(en => en && en.isDirectory)) {
                    this._readDroppedEntries(entries).then(files => {
                        if (files.length) this._showDropConfirm(files);
                        else this.app?._showToast?.('That folder has no files');
                    }).catch(() => this._showDropConfirm(Array.from(dt.files)));
                } else {
                    this._showDropConfirm(Array.from(dt.files));
                }
            } else {
                console.warn('[drop] no target conversation / handler', {
                    conversation: this.conversation?.uuid || null,
                    hasHandler: !!this.onFileAttach,
                });
            }
        };

        window.addEventListener('dragenter', onEnter);
        window.addEventListener('dragleave', onLeave);
        window.addEventListener('dragover',  onOver);
        window.addEventListener('drop',      onDrop);
    }

    /**
     * Recursively collect every file from dropped FileSystemEntry objects
     * (folders included). Returns a flat File[] — folder structure isn't
     * preserved (the upload path keys on file.name), but no file is missed and
     * an empty folder yields []. Entry objects must have been captured
     * synchronously in the drop handler (webkitGetAsEntry).
     */
    async _readDroppedEntries(entries) {
        const out = [];
        const fileOf = (entry) =>
            new Promise((resolve) => entry.file(resolve, () => resolve(null)));
        const readDir = (reader) =>
            new Promise((resolve) => reader.readEntries(resolve, () => resolve([])));
        const walk = async (entry) => {
            if (!entry) return;
            if (entry.isFile) {
                const f = await fileOf(entry);
                if (f) out.push(f);
            } else if (entry.isDirectory) {
                const reader = entry.createReader();
                // readEntries returns at most ~100 per call — loop until drained.
                let batch;
                do {
                    batch = await readDir(reader);
                    for (const child of batch) await walk(child);
                } while (batch.length > 0);
            }
        };
        for (const entry of entries) await walk(entry);
        return out;
    }

    _showDropConfirm(files) {
        const dialog = document.getElementById('drop-confirm-dialog');
        const title = document.getElementById('drop-confirm-title');
        const list = document.getElementById('drop-confirm-list');
        const sendBtn = document.getElementById('drop-confirm-send');
        const cancelBtn = document.getElementById('drop-confirm-cancel');
        if (!dialog || !title || !list || !sendBtn || !cancelBtn) return;

        // Tear down any prior dialog instance first — without this, a
        // second drop while the dialog is still open stacks new listeners
        // on top of the old, and clicking Send fires both closures and
        // sends both batches.
        if (this._dropConfirmClose) this._dropConfirmClose();

        // Lock in the target chat at dialog-open time so switching chats
        // between drop and Send doesn't redirect the upload.
        const targetUuid = this.conversation?.uuid;
        if (!targetUuid) return;

        title.textContent = files.length === 1 ? 'Send file?' : `Send ${files.length} files?`;
        list.innerHTML = '';
        // Per-item view-once: OMEMO-only, and only for photos/videos. Each
        // media row gets its own "(1)" toggle so a batch can mix view-once and
        // normal items.
        const voAllowed = (this.conversation?.encryption === 5);
        const anyViewOnce = voAllowed && files.some(f => canViewOnceMedia(f.type));
        const viewOnceState = files.map(() => false);
        files.forEach((file, i) => {
            const li = document.createElement('li');
            const icon = document.createElement('span');
            icon.className = 'drop-confirm-icon';
            icon.innerHTML = downloadIconSvg(file.type);
            const name = document.createElement('span');
            name.className = 'drop-confirm-name';
            name.textContent = file.name || 'file';
            const size = document.createElement('span');
            size.className = 'drop-confirm-size';
            size.textContent = formatFileSize(file.size) || '';
            li.appendChild(icon);
            li.appendChild(name);
            li.appendChild(size);
            if (voAllowed && canViewOnceMedia(file.type)) {
                const vo = document.createElement('button');
                vo.type = 'button';
                vo.className = 'drop-confirm-vo';
                vo.title = 'One-time view';
                vo.innerHTML = viewOnceIconSvg();
                vo.addEventListener('click', async (e) => {
                    e.stopPropagation();
                    // Disabling never queries.
                    if (viewOnceState[i]) {
                        viewOnceState[i] = false;
                        vo.classList.remove('active');
                        return;
                    }
                    // Enabling → Feature Guard arm-time gate (stays off until OK).
                    if (vo.dataset.gating === '1') return;
                    vo.dataset.gating = '1';
                    let ok = false;
                    try { ok = await this.app?._gateViewOnce?.(this.conversation?.uuid); }
                    catch (err) {}
                    finally { delete vo.dataset.gating; }
                    if (ok) {
                        viewOnceState[i] = true;
                        vo.classList.add('active');
                    }
                });
                li.appendChild(vo);
            } else if (anyViewOnce) {
                // Reserve the toggle's slot so the size column stays aligned
                // with the rows that do have a "(1)" toggle.
                const spacer = document.createElement('span');
                spacer.className = 'drop-confirm-vo-spacer';
                li.appendChild(spacer);
            }
            list.appendChild(li);
        });

        const close = () => {
            dialog.style.display = 'none';
            sendBtn.removeEventListener('click', onSend);
            cancelBtn.removeEventListener('click', onCancel);
            this._dropConfirmClose = null;
        };
        const onSend = () => {
            close();
            if (!this.onFileAttach) return;
            files.forEach((file, i) => {
                this.onFileAttach(targetUuid, file, viewOnceState[i]);
            });
            // Cursor back in the composer after a drag-drop send,
            // matching the file-picker / openConversation behaviour.
            this._focusComposer();
        };
        const onCancel = () => {
            close();
            // Cancel path too — the dialog stole focus, give it back.
            this._focusComposer();
        };
        // Only Send / Cancel dismiss the dialog — a tap outside (backdrop) must
        // NOT close it, so an accidental tap doesn't lose the dropped file.
        sendBtn.addEventListener('click', onSend);
        cancelBtn.addEventListener('click', onCancel);
        dialog.style.display = 'flex';
        this._dropConfirmClose = close;
    }

    /**
     * Configure a download placeholder for a media message.
     * If fileSize is already known, shows "Download [type]" directly.
     * Otherwise shows "Check [type] size on [host]".
     */
    /**
     * Render a received view-once photo/video bubble: a "tap to view (once)"
     * privacy placeholder until consumed, then a spent "Photo/Video · viewed"
     * tombstone. Opening is delegated to onViewOnceOpen (app.js), which fetches
     * the media, shows it once in the lightbox, then marks it spent everywhere.
     */
    _renderViewOnce(bubble, msg) {
        const isVideo = msg.mimeType && msg.mimeType.startsWith('video/');
        const isAudio = isAudioMime(msg.mimeType);
        const ph = document.createElement('div');
        ph.className = 'message-media-placeholder view-once';
        ph.dataset.uuid = msg.uuid;
        const icon = viewOnceIconSvg(20);
        if (msg.viewOnceSpent) {
            ph.classList.add('spent');
            ph.innerHTML = icon;
            ph.appendChild(document.createTextNode(
                isAudio ? 'Voice note · viewed'
                    : isVideo ? 'Video · viewed' : 'Photo · viewed'));
        } else {
            ph.innerHTML = icon;
            // The "(1)" icon already conveys view-once, so the label names the
            // media (matches Android: "Photo/Video/Voice · tap to …").
            ph.appendChild(document.createTextNode(
                isAudio ? 'Voice note · tap to listen'
                    : isVideo ? 'Video · tap to view' : 'Photo · tap to view'));
            ph.addEventListener('click', () => {
                if (this.onViewOnceOpen) this.onViewOnceOpen(msg);
            });
        }
        bubble.appendChild(ph);
    }

    _setupDownloadPlaceholder(placeholder, msg, mediaType) {
        placeholder.innerHTML = downloadIconSvg(msg.mimeType);
        // Parse size from body (format: url|size|width|height|runtime) like Android does
        if (!msg.fileSize && msg.body) {
            const parts = msg.body.split('|');
            if (parts.length >= 2) {
                const sized = formatFileSize(parseInt(parts[1], 10));
                if (sized) msg.fileSize = sized;
            }
        }
        const knownType = msg.fileType || mediaType;
        if (msg.fileSize) {
            // Size already known — show "Download [type]" directly
            placeholder.appendChild(document.createTextNode('Download ' + knownType));
            placeholder.dataset.ready = 'true';
        } else {
            const label = msg.downloadHost
                ? `Check ${mediaType} size on ${msg.downloadHost}` : `Check ${mediaType} size`;
            placeholder.appendChild(document.createTextNode(label));
        }
        placeholder.addEventListener('click', () => {
            if (placeholder.dataset.ready) {
                if (this.onDownloadConfirm) this.onDownloadConfirm(msg.uuid, placeholder);
            } else {
                if (this.onDownloadCheck) this.onDownloadCheck(msg.uuid, placeholder);
            }
        });
    }

    /**
     * Tapped an "Open/Download" button for a file already on the phone (apk,
     * zip, unsupported video, …). The bytes still have to stream phone→web,
     * which for a large file takes a while — without feedback the user can't
     * tell anything is happening. Swap the label for a determinate ring +
     * "Loading … NN%" and route msg._progressSetter to it; loadMediaInline
     * drives the percentage from the real byte stream, then replaces this
     * placeholder with the final "Open" button (autoOpen downloads on finish).
     */
    _loadFileWithProgress(placeholder, msg, desc) {
        if (placeholder.dataset.loading) return;
        placeholder.dataset.loading = 'true';
        placeholder.innerHTML = '';
        const prog = createCircularProgress(true, 'small');
        placeholder.appendChild(prog.el);
        const label = document.createTextNode('Loading ' + desc + '…');
        placeholder.appendChild(label);
        msg._progressSetter = (pct) => {
            prog.setProgress(pct);
            label.textContent = 'Loading ' + desc + '… ' + Math.round(pct) + '%';
        };
        (async () => {
            try {
                if (this.onMediaRequest) await this.onMediaRequest(msg.uuid, undefined, true);
            } finally {
                placeholder.dataset.loading = '';
                msg._progressSetter = null;
            }
        })();
    }

    /**
     * Floating date header: show the day of the topmost visible message,
     * centered under the toolbar, once scrolled up past today (hidden while
     * today's messages are at the top). Mirrors the Android pill. Driven by
     * the scroll handler, setMessages, and jumps.
     */
    // Coalesce rapid scroll events to one pill update per frame.
    _scheduleDateFloatPill() {
        if (this._datePillRaf) return;
        this._datePillRaf = requestAnimationFrame(() => {
            this._datePillRaf = null;
            this._updateDateFloatPill();
        });
    }

    _updateDateFloatPill() {
        const pill = document.getElementById('date-float-pill');
        if (!pill || !this.container) return;
        const c = this.container;
        const restTop = c.getBoundingClientRect().top + 8; // viewport y of pill at rest
        const pillH = pill.offsetHeight || 26;
        const GAP = 8;
        const seps = [...c.querySelectorAll('.date-separator')];
        // Read every separator's top ONCE up front. This runs on every scroll
        // frame; the old code called getBoundingClientRect twice per separator
        // (once to find the stuck one, again to hide it) — batch the reads, then
        // do all the style writes below, so a long chat's separators cost N
        // reflow reads per frame instead of 2N.
        const tops = seps.map(s => s.getBoundingClientRect().top);

        // The pill's date is the "stuck" separator — the last one that has
        // scrolled up to/past the pill line (its section is the one filling the
        // top of the view). Driving the date off this (not the topmost message)
        // is what makes the swap happen exactly as a separator crosses the
        // line, so the outgoing pill is pushed out instead of snapping back
        // onto the incoming separator. The first separator still below the line
        // provides the push.
        let stuckIdx = -1;
        let pushAmount = 0;
        for (let i = 0; i < seps.length; i++) {
            const top = tops[i];
            if (top <= restTop + 1) {
                stuckIdx = i; // last (closest to the line) wins
            } else if (pushAmount === 0 && top < restTop + pillH + GAP) {
                pushAmount = restTop + pillH + GAP - top;
            }
        }

        const label = stuckIdx >= 0 ? seps[stuckIdx].textContent : null;
        const showPill = !!label && label !== 'Today';

        // Hide only the separator(s) merged into a visible pill; otherwise
        // (very top, or at/within today) leave them as the inline headers.
        for (let i = 0; i < seps.length; i++) {
            const merged = showPill && tops[i] <= restTop + 1;
            seps[i].style.visibility = merged ? 'hidden' : '';
        }

        if (!showPill) {
            pill.style.display = 'none';
            return;
        }
        pill.textContent = label;
        pill.style.top = (c.offsetTop + 8 - pushAmount) + 'px';
        pill.style.display = 'block';
    }

    _setupScroll() {
        this.container.addEventListener('scroll', () => {
            // NOTE: _pinToBottom is owned by _setupScrollAnchor's scroll
            // listener (threshold 150) — it runs after this one and always
            // overwrote the value computed here, so this handler no longer
            // recomputes it. That removes a duplicate forced reflow
            // (scrollHeight/scrollTop/clientHeight read) on every scroll frame
            // and kills the dead 100px threshold that silently did nothing.
            this._scheduleDateFloatPill();
            if (this._loadingOlder || !this._hasMore) return;
            // Don't auto-load when "Load more" button is present (matches Android serialization)
            if (this.container.querySelector('.load-more-btn')) return;
            if (this.container.scrollTop < 200 && this.messages.length > 0) {
                this._loadingOlder = true;
                this._showLoadingOlder(true);
                const oldest = this.messages[0];
                if (oldest && oldest.timestamp && this.onLoadOlder && this.conversation) {
                    this.onLoadOlder(this.conversation.uuid, oldest.timestamp);
                }
            }
        });
    }

    _showLoadingOlder(show) {
        const id = 'loading-older-indicator';
        let el = this.container.querySelector('#' + id);
        if (show && !el) {
            el = document.createElement('div');
            el.id = id;
            el.className = 'loading-older';
            el.innerHTML = '<div class="spinner"></div>';
            this.container.insertBefore(el, this.container.firstChild);
        } else if (!show && el) {
            el.remove();
        }
    }

    _setupCompose() {
        const input = this.composeEl.querySelector('.compose-input');
        const sendBtn = this.composeEl.querySelector('.send-fab');
        const attachBtn = this.composeEl.querySelector('.attach-btn');
        const fileInput = document.getElementById('file-input');

        // URL preview compose state — mirrors Android (debounced URL detect,
        // first-URL-only, dismissible card, per-session dismissed set).
        this._urlPreviewDismissed = new Set();
        this._urlPreviewCurrentUrl = null;
        this._urlPreviewPending = null;
        this._urlPreviewInFlightUrl = null;
        this._urlPreviewDebounce = null;
        this._urlPreviewDom = {
            container: document.getElementById('url-preview-compose'),
            image: document.getElementById('url-preview-compose-image'),
            title: document.getElementById('url-preview-compose-title'),
            host: document.getElementById('url-preview-compose-host'),
            dismiss: document.getElementById('url-preview-compose-dismiss'),
        };
        if (this._urlPreviewDom.dismiss) {
            this._urlPreviewDom.dismiss.addEventListener('click', () => {
                if (this._urlPreviewCurrentUrl) {
                    this._urlPreviewDismissed.add(this._urlPreviewCurrentUrl);
                }
                this._clearComposePreview();
            });
        }
        // React to settings changes pushed from Android in real time.
        window.addEventListener('companion-settings-changed', () => {
            this._scheduleUrlPreviewDebounce();
        });

        const send = () => {
            // Don't send while a modal dialog is *visible* (e.g. the "Send
            // pasted image?" confirm). Pressing Enter there should only accept
            // the dialog — which has its own Enter handler — not also fire the
            // composer's send and ship the typed text. Note: a static, hidden
            // drop-confirm overlay always lives in the DOM, so we must check
            // visibility, not mere existence.
            const modalOpen = Array.from(document.querySelectorAll('.clear-dialog-overlay'))
                .some(o => window.getComputedStyle(o).display !== 'none');
            if (modalOpen) return;
            const text = input.value.trim();
            if (!text || !this.conversation) return;
            // Attach the pending preview only if its URL is still in the
            // body — handles the case where the user typed a URL, fetched
            // a preview, then deleted the URL but kept typing.
            const previewToAttach =
                    (this._urlPreviewPending
                            && this._urlPreviewCurrentUrl
                            && text.includes(this._urlPreviewCurrentUrl))
                            ? this._urlPreviewPending : null;
            // Clear immediately. The empty-input check above is what stops
            // Enter spam — no in-flight guard, no await, no restore on
            // failure. A second send while the first is still on the wire
            // must work like a chat app, not a form submission. Failures
            // surface as failed-state bubbles in the chat itself.
            input.value = '';
            input.style.height = 'auto';
            input.dispatchEvent(new Event('input'));
            this._clearComposePreview();
            this.onSend(this.conversation.uuid, text, previewToAttach)
                ?.catch(err => console.warn('Send failed:', err));
            this._scrollToBottom(true);
        };

        if (sendBtn) sendBtn.addEventListener('click', send);
        this._tabCompleteState = null;
        if (input) {
            input.addEventListener('keydown', (e) => {
                // Mention popup navigation
                if (this._mentionPopup && this._mentionPopup.style.display !== 'none') {
                    if (e.key === 'ArrowDown') {
                        e.preventDefault();
                        this._mentionNavigate(1);
                        return;
                    } else if (e.key === 'ArrowUp') {
                        e.preventDefault();
                        this._mentionNavigate(-1);
                        return;
                    } else if (e.key === 'Enter' || e.key === 'Tab') {
                        e.preventDefault();
                        this._mentionSelect();
                        return;
                    } else if (e.key === 'Escape') {
                        this._closeMentionPopup();
                        return;
                    }
                }
                if (e.key === 'ArrowDown' && this.editOriginalBody !== null && this.onCancelEdit) {
                    // In edit mode, ArrowDown at the last line cancels if text unchanged
                    const cursorAtEnd = input.selectionStart === input.value.length;
                    const lastLineEnd = input.value.lastIndexOf('\n');
                    const onLastLine = input.selectionStart > lastLineEnd;
                    if ((cursorAtEnd || onLastLine) && input.value === this.editOriginalBody) {
                        e.preventDefault();
                        this.onCancelEdit();
                        return;
                    }
                } else if (e.key === 'Escape') {
                    if (this.onCancelEdit && this.editOriginalBody !== null) {
                        e.preventDefault();
                        this.onCancelEdit();
                        return;
                    }
                    if (this.onCancelReply) {
                        e.preventDefault();
                        this.onCancelReply();
                        return;
                    }
                } else if (e.key === 'ArrowUp' && input.value === '' && input.selectionStart === 0) {
                    // Don't edit-last while the thread is still loading/reconciling
                    // — the "last" message in our list might be stale (the real
                    // last one still on its way), and editing it would go out as a
                    // new message instead of a correction. Swallow the key silently
                    // until the chat has settled.
                    if (this.app?._openChatSyncing || this.app?._threadBehindSidebar?.()) {
                        e.preventDefault();
                        return;
                    }
                    // Find last editable sent message (private "whispered"
                    // messages are not editable, matching Android).
                    for (let i = this.messages.length - 1; i >= 0; i--) {
                        const m = this.messages[i];
                        if (m.editable && !m.isPrivate && m.status !== 0) {
                            e.preventDefault();
                            if (this.onContextAction) this.onContextAction('edit', m);
                            return;
                        }
                    }
                } else if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault();
                    send();
                    this._tabCompleteState = null;
                    this._closeMentionPopup();
                } else if (e.key === 'Tab' && this.conversation?.mode === 1) {
                    e.preventDefault();
                    this._tabComplete(input);
                } else if (e.key !== 'Tab') {
                    this._tabCompleteState = null;
                }
            });
            // Auto-grow textarea — ResizeObserver handles scroll adjustment
            input.addEventListener('input', () => {
                input.style.height = 'auto';
                input.style.height = Math.min(input.scrollHeight, 120) + 'px';
                if (this.conversation?.mode === 1) this._handleMentionInput(input);
                this._scheduleUrlPreviewDebounce();
            });
            // Close mention popup on blur
            input.addEventListener('blur', () => {
                setTimeout(() => this._closeMentionPopup(), 150);
            });
        }

        if (attachBtn && fileInput) {
            attachBtn.addEventListener('click', () => fileInput.click());
            fileInput.addEventListener('change', () => {
                // Route through the same confirm dialog as drag-drop so
                // file-picker uploads also get the per-item view-once toggles.
                if (this.conversation && fileInput.files.length) {
                    this._showDropConfirm([...fileInput.files]);
                }
                fileInput.value = '';
                // Put the cursor back in the composer so the user can
                // start typing the next message right away — matches
                // the focus state right after openConversation().
                this._focusComposer();
            });
        }
    }

    /** Refocus the compose input. Centralised so post-attachment,
     *  post-drop, etc. all use the same path. Posted via rAF so any
     *  pending DOM updates from the upstream event finish before
     *  focus moves. */
    _focusComposer() {
        const input = this.composeEl?.querySelector('.compose-input');
        if (!input) return;
        requestAnimationFrame(() => {
            try { input.focus({ preventScroll: true }); }
            catch { try { input.focus(); } catch {} }
        });
    }

    _scrollToBottom(force) {
        if (force) {
            this._pinToBottom = true;
            // Synchronous scroll — no race condition possible
            this._autoScrolling = true;
            this.container.scrollTop = this.container.scrollHeight;
            // Follow-up after layout settles (catches async content)
            if (this._scrollRAF) cancelAnimationFrame(this._scrollRAF);
            this._scrollRAF = requestAnimationFrame(() => {
                this.container.scrollTop = this.container.scrollHeight;
                requestAnimationFrame(() => { this._autoScrolling = false; });
                this._scrollRAF = null;
            });
        } else {
            if (!this._pinToBottom) return;
            // Pin synchronously to the new bottom. The previous version
            // wrapped this in a RAF, but a burst of image load events
            // (15+ images decoding in the same frame) would each cancel
            // the previous RAF and reschedule, leaving scrollTop stuck
            // at the position from whichever single RAF eventually ran.
            // Setting scrollTop on every load event keeps the view
            // genuinely glued to the bottom as content grows.
            this._autoScrolling = true;
            this.container.scrollTop = this.container.scrollHeight;
            if (this._scrollRAF) cancelAnimationFrame(this._scrollRAF);
            this._scrollRAF = requestAnimationFrame(() => {
                this._scrollRAF = null;
                this._autoScrolling = false;
            });
        }
    }

    _setupScrollAnchor() {
        if (this._resizeObserver) this._resizeObserver.disconnect();
        if (this._mutationObserver) this._mutationObserver.disconnect();
        this._autoScrolling = false;

        // Handle container resize (compose area grows/shrinks)
        this._resizeObserver = new ResizeObserver(() => {
            this._scrollToBottom(false);
            // Refresh the scroll-bottom pill — a resize doesn't fire a
            // scroll event, so without this the pill stays in whatever
            // state it was in before the layout change.
            this.app?._refreshScrollBottomBtn?.();
        });
        this._resizeObserver.observe(this.container);

        // Watch for new DOM nodes (messages added) and attach load listeners to media
        this._mutationObserver = new MutationObserver((mutations) => {
            for (const m of mutations) {
                for (const node of m.addedNodes) {
                    if (node.nodeType !== 1) continue;
                    this._observeMediaLoads(node);
                }
            }
        });
        this._mutationObserver.observe(this.container, { childList: true, subtree: true });

        // Also observe any images already in the container
        this._observeMediaLoads(this.container);

        // Track user scroll
        this.container.addEventListener('scroll', () => {
            if (this._autoScrolling) return;
            const gap = this.container.scrollHeight - this.container.scrollTop - this.container.clientHeight;
            this._pinToBottom = gap < 150;
        }, { passive: true });
    }

    _afterMediaLoad(el) {
        // Keep the pin-to-bottom auto-scroll behavior and also refresh
        // the scroll-bottom pill so it shows up if a late-decoding
        // image pushed the latest message out of view (the messages
        // container's scroll event doesn't fire for layout growth).
        this._scrollToBottom(false);
        this.app?._refreshScrollBottomBtn?.();
    }

    /**
     * Reserve the eventual image/video block on a placeholder div so the
     * later swap to inline media doesn't shift surrounding messages.
     * Mirrors .message-image's CSS constraints (max 300×400) using the
     * known thumbnail aspect ratio. No min floor — a min that exceeds
     * the eventual rendered size adds ugly padding around small images
     * and still causes a shift on swap.
     *
     * If dims are unknown, fall back to a small 200×200 box. Best we
     * can do without aspect info; the swap to the natural size will
     * shift but only by ~200px at most, which is rare given the
     * pre-warm probe populates dims for cached blobs.
     */
    // The exact on-screen box a media element will occupy, derived from the
    // known thumbnail dims and .message-image's max 300×400 constraints.
    // Returns null when dims are unknown. Used to reserve the box BEFORE the
    // image/video decodes so a cold-open blob swap can't grow the row.
    _mediaBoxSize(msg) {
        const MAX_W = 300, MAX_H = 400;
        if (msg.thumbWidth && msg.thumbHeight) {
            const aspect = msg.thumbWidth / msg.thumbHeight;
            let w = Math.min(msg.thumbWidth, MAX_W);
            let h = w / aspect;
            if (h > MAX_H) { h = MAX_H; w = h * aspect; }
            return { w: Math.round(w), h: Math.round(h) };
        }
        return null;
    }

    // Pin a real <img>/<video> to its final display box. Unlike the width/height
    // HTML attributes (which only settle once a freshly-decoded blob loads — the
    // cause of every image row growing on a cold chat open), an explicit pixel
    // box reserves the space immediately; object-fit:contain fits the media in.
    _reserveMediaBox(el, msg) {
        const box = this._mediaBoxSize(msg);
        if (!box) return false;
        el.style.width = box.w + 'px';
        el.style.height = box.h + 'px';
        return true;
    }

    _applyPlaceholderSize(el, msg) {
        const box = this._mediaBoxSize(msg) || { w: 200, h: 200 };
        el.style.width = box.w + 'px';
        el.style.height = box.h + 'px';
        el.style.boxSizing = 'border-box';
        el.style.justifyContent = 'center';
    }

    _observeMediaLoads(root) {
        const media = root.querySelectorAll ? root.querySelectorAll('img, video') : [];
        for (const el of media) {
            if (el._scrollObserved) continue;
            el._scrollObserved = true;
            el.addEventListener('load', () => this._afterMediaLoad(el), { once: true });
            el.addEventListener('loadedmetadata', () => this._afterMediaLoad(el), { once: true });
        }
        // If root itself is an img/video
        if (root.tagName === 'IMG' || root.tagName === 'VIDEO') {
            if (!root._scrollObserved) {
                root._scrollObserved = true;
                root.addEventListener('load', () => this._afterMediaLoad(root), { once: true });
                root.addEventListener('loadedmetadata', () => this._afterMediaLoad(root), { once: true });
            }
        }
    }

    _renderQuoteContent(container, content, msg, opts = {}) {
        // For nested quotes, don't use msg.quoteMediaType — it refers to the direct quote, not the nested original
        let mediaType = opts.nested ? undefined : msg.quoteMediaType;

        // Detect media URLs in quote content if not already tagged
        if (!mediaType && content) {
            const urlPart = content.trim().split('|')[0]; // strip |size|w|h metadata
            if (/^(https?|aesgcm|oob):\/\/\S+$/i.test(urlPart)) {
                const lower = urlPart.toLowerCase();
                if (/\.(jpg|jpeg|png|gif|webp)(#.*)?$/i.test(lower)) mediaType = 'image';
                else if (/\.(mp4|webm|mov|mkv|avi|flv|wmv|3gp)(#.*)?$/i.test(lower)) mediaType = 'video';
                else if (/\.(ogg|oga|opus|mp3|m4a|aac)(#.*)?$/i.test(lower)) mediaType = 'audio';
                // An aesgcm:// / oob:// URL is always an HTTP-upload attachment,
                // never a link-preview link. Anything not matched as image/video/
                // audio above is therefore a plain file (PDF/doc/zip/…) — tag it
                // 'file' so it renders as a file tile (icon or, once known, a
                // thumbnail) instead of falling through to the raw URL as text.
                else if (/^(aesgcm|oob):/i.test(urlPart)) mediaType = 'file';
            }
        }
        // Detect geo: URI
        if (!mediaType && content && /^geo:[-\d.,;=]+$/i.test(content.trim())) {
            mediaType = 'location';
        }

        if (mediaType) {
            // Nested quotes: just show emoji label, no thumbnails
            if (opts.nested) {
                const isPdf = content && /\.pdf(#.*)?$/i.test(content.trim().split('|')[0]);
                const label = mediaType === 'image' ? '📷 Photo'
                    : mediaType === 'video' ? '🎥 Video'
                    : mediaType === 'audio' ? '🎤 Voice note'
                    : mediaType === 'location' ? '📍 Location'
                    : isPdf ? '📄 PDF'
                    : '📎 File';
                const el = document.createElement('div');
                el.className = 'message-quote-body';
                el.textContent = label;
                container.appendChild(el);
                return;
            }
            // Locate the original quoted message so we can trust its real
            // mime type over the URL-extension guess and, when applicable,
            // offer the same Download / Open button the main bubble shows.
            let originalForQuote = null;
            if (mediaType !== 'location') {
                originalForQuote = msg.quoteUuid
                    ? this.messages.find(m => m.uuid === msg.quoteUuid) : null;
                if (!originalForQuote && content) {
                    const url = content.trim().split('|')[0];
                    originalForQuote = this.messages.find(m =>
                        (m.body && (m.body === url || m.body.startsWith(url) || url.startsWith(m.body.split('|')[0])))
                        || m.oobUrl === url);
                }
                // Override the URL-guessed mediaType with the original's real
                // mimeType whenever we have the original in memory. This is the
                // only trustworthy source — server-sent quoteMediaType and URL
                // extension guessing can both get it wrong for "Open file"
                // attachments whose extension happens to look like an image.
                if (originalForQuote) {
                    const m = originalForQuote.mimeType;
                    if (m && m.startsWith('image/')) mediaType = 'image';
                    else if (m && m.startsWith('video/')) mediaType = 'video';
                    else if (isAudioMime(m)) mediaType = 'audio';
                    else mediaType = 'file';
                }
                // A file quote (PDF/doc/…) renders like an image quote — a
                // thumbnail when one exists, otherwise a 📄/📎 file-type label —
                // and a tap JUMPS to the original (handled in the 'file' branch
                // below). We deliberately do NOT mirror the main bubble's
                // Open/Download button here: it swallowed the tap (so the quote
                // never jumped) and showed the file URL as a button label. You
                // open the file from the real message once you have jumped.
            }
            if (mediaType === 'audio') {
                // Reuse the same voice player for quoted voice notes
                let original = msg.quoteUuid ? this.messages.find(m => m.uuid === msg.quoteUuid) : null;
                // Fallback: find by matching body URL
                if (!original && content) {
                    const url = content.trim();
                    original = this.messages.find(m => m.body === url || m.oobUrl === url);
                }
                if (original && (original.mediaBlobUrl || original.mediaData)) {
                    const player = this._createVoicePlayer(original, { quote: true });
                    container.appendChild(player);
                } else {
                    // Show label initially, replace with player when media loads
                    const el = document.createElement('div');
                    el.className = 'message-quote-body';
                    el.textContent = '🎤 Voice note';
                    container.appendChild(el);
                    // Try to load the audio
                    if (original && this.onMediaRequest) {
                        this.onMediaRequest(original.uuid, 'audio');
                        const checkInterval = setInterval(() => {
                            if (original.mediaBlobUrl || original.mediaData) {
                                clearInterval(checkInterval);
                                el.remove();
                                const player = this._createVoicePlayer(original, { quote: true });
                                container.appendChild(player);
                            }
                        }, 500);
                        setTimeout(() => clearInterval(checkInterval), 10000);
                    }
                }
            } else if (mediaType === 'location') {
                // Location button
                const btn = document.createElement('div');
                btn.className = 'quote-media-btn';
                btn.innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z"/></svg> Show location';
                btn.style.cursor = 'pointer';
                btn.addEventListener('click', (e) => {
                    e.stopPropagation();
                    const coords = content.trim().replace('geo:', '').split(',');
                    if (coords.length >= 2) {
                        window.open('https://www.openstreetmap.org/?mlat=' + coords[0] + '&mlon=' + coords[1].split(';')[0] + '#map=15/' + coords[0] + '/' + coords[1].split(';')[0], '_blank');
                    }
                });
                container.appendChild(btn);
            } else if (mediaType === 'image' || mediaType === 'video') {
                // Image/video — find best available thumbnail source
                let original = msg.quoteUuid ? this.messages.find(m => m.uuid === msg.quoteUuid) : null;
                if (!original && content) {
                    const url = content.trim().split('|')[0];
                    original = this.messages.find(m =>
                        (m.body && (m.body === url || m.body.startsWith(url) || url.startsWith(m.body.split('|')[0])))
                        || m.oobUrl === url
                    );
                }
                // Unplayable video (MKV, AVI, etc.) — show label instead of broken thumbnail
                if (mediaType === 'video') {
                    const mime = original?.mimeType || msg.quoteMime;
                    const url = original?.body || content;
                    if (!isBrowserPlayableVideo(mime, url)) {
                        const el = document.createElement('div');
                        el.className = 'message-quote-body';
                        el.textContent = '🎥 Video';
                        container.appendChild(el);
                        return;
                    }
                }
                // Priority: show base64 instantly, then crossfade-upgrade to full blob
                const realImg = original?.imageData && original.imageData !== '_blob_';
                // quoteThumb / original.thumbnail are already JPEG bytes so
                // they are always safe to use as an <img> source.
                const quickSrc = msg.quoteThumb
                    ? 'data:image/jpeg;base64,' + msg.quoteThumb
                    : (original?.thumbnail ? 'data:image/jpeg;base64,' + original.thumbnail : null);
                // Only use mediaBlobUrl as <img> src when the original is
                // *definitely* an image. An unknown or non-image mime must
                // never be rendered as an <img>, otherwise we get a broken
                // icon for e.g. .tar archives the user opened.
                const origIsImage = original?.mimeType?.startsWith('image/');
                const fullSrc = (mediaType === 'image' && origIsImage ? original?.mediaBlobUrl : null)
                    || (realImg && origIsImage
                        ? 'data:' + (original.mimeType || 'image/jpeg') + ';base64,' + original.imageData
                        : null);
                const thumbSrc = quickSrc || fullSrc;
                if (!thumbSrc) {
                    // Show label initially; request thumbnail from server with retry-once
                    const el = document.createElement('div');
                    el.className = 'message-quote-body';
                    el.textContent = mediaType === 'image' ? '📷 Photo' : '🎥 Video';
                    container.appendChild(el);
                    // Request by the quoted message's uuid even when its bubble
                    // isn't loaded in this window — older / lite-serialized replies
                    // carry quoteUuid but no inline quoteThumb, and would otherwise
                    // stay a bare label forever (and re-flicker on every re-render).
                    const reqUuid = original?.uuid || msg.quoteUuid;
                    if (reqUuid && this.onThumbnailRequest) {
                        const replaceLabelWithThumb = (src) => {
                            // Cache the resolved thumb back onto the message so
                            // subsequent re-renders / chat re-opens draw it instantly
                            // instead of re-fetching (and persist it via the store).
                            const b64 = typeof src === 'string' && src.startsWith('data:')
                                ? src.slice(src.indexOf(',') + 1) : null;
                            if (b64 && !msg.quoteThumb) {
                                msg.quoteThumb = b64;
                                this.onQuoteThumbResolved?.(msg);
                            }
                            const img = document.createElement('img');
                            img.className = 'message-quote-thumb' + (opts.nested ? ' quote-thumb-nested' : '');
                            img.style.cursor = 'pointer';
                            img.src = src;
                            img.dataset.quoteUuid = reqUuid;
                            img.addEventListener('click', (e) => {
                                // Quote thumbnail jumps to the original (Android
                                // parity), not open-in-viewer.
                                e.stopPropagation();
                                if (this.onQuoteClick) this.onQuoteClick(reqUuid);
                            });
                            el.replaceWith(img);
                        };
                        this.onThumbnailRequest(reqUuid).then(src => {
                            if (src) { replaceLabelWithThumb(src); return; }
                            // Retry once after 5 seconds
                            setTimeout(() => {
                                this.onThumbnailRequest(reqUuid)
                                    .then(src2 => { if (src2) replaceLabelWithThumb(src2); })
                                    .catch(() => {});
                            }, 5000);
                        }).catch(() => {
                            setTimeout(() => {
                                this.onThumbnailRequest(reqUuid)
                                    .then(src2 => { if (src2) replaceLabelWithThumb(src2); })
                                    .catch(() => {});
                            }, 5000);
                        });
                    }
                    return;
                }
                const img = document.createElement('img');
                img.className = 'message-quote-thumb' + (opts.nested ? ' quote-thumb-nested' : '');
                // Prefer the full image when it's already in memory — the
                // base64 quoteThumb is only a fast fallback for when the
                // original hasn't been loaded yet. Using fullSrc as the
                // initial src avoids re-decoding the thumb on every chat
                // reopen.
                img.src = fullSrc || quickSrc;
                if (msg.quoteUuid) img.dataset.quoteUuid = msg.quoteUuid;
                // Click: jump to & flash the original message (Android parity),
                // rather than opening the media inline.
                const openQuoteMedia = (e) => {
                    if (e) e.stopPropagation();
                    const orig = original || (msg.quoteUuid ? this.messages.find(m => m.uuid === msg.quoteUuid) : null);
                    const uuid = orig?.uuid || msg.quoteUuid;
                    if (uuid && this.onQuoteClick) this.onQuoteClick(uuid);
                };
                if (mediaType === 'video' && thumbSrc === original?.mediaBlobUrl) {
                    // Raw video blob (no baked-in play icon) — add play overlay
                    const wrap = document.createElement('div');
                    wrap.className = 'message-quote-video-thumb' + (opts.nested ? ' quote-thumb-nested' : '');
                    wrap.appendChild(img);
                    const play = document.createElement('div');
                    play.className = 'quote-play-icon';
                    play.innerHTML = '<svg width="24" height="24" viewBox="0 0 24 24" fill="white"><path d="M8 5v14l11-7z"/></svg>';
                    wrap.appendChild(play);
                    wrap.addEventListener('click', openQuoteMedia);
                    container.appendChild(wrap);
                } else {
                    img.style.cursor = 'pointer';
                    img.addEventListener('click', openQuoteMedia);
                    container.appendChild(img);
                }
            } else if (mediaType === 'file') {
                let original = msg.quoteUuid ? this.messages.find(m => m.uuid === msg.quoteUuid) : null;
                if (!original && content) {
                    const url = content.trim().split('|')[0];
                    original = this.messages.find(m =>
                        (m.body && (m.body === url || m.body.startsWith(url) || url.startsWith(m.body.split('|')[0])))
                        || m.oobUrl === url
                    );
                }
                const fileSrc = msg.quoteThumb
                    ? 'data:' + (msg.quoteMime || 'image/jpeg') + ';base64,' + msg.quoteThumb
                    : (original?.thumbnail ? 'data:image/jpeg;base64,' + original.thumbnail : null);
                if (fileSrc) {
                    // File with thumbnail preview (e.g. PDF from Android)
                    const img = document.createElement('img');
                    img.className = 'message-quote-thumb' + (opts.nested ? ' quote-thumb-nested' : '');
                    img.style.cursor = 'pointer';
                    img.src = fileSrc;
                    if (msg.quoteUuid) img.dataset.quoteUuid = msg.quoteUuid;
                    img.addEventListener('click', (e) => {
                        // Jump to & flash the original (Android parity), like an
                        // image/video quote — not download. You open the file
                        // from the real message once you are there.
                        e.stopPropagation();
                        const orig = original || (msg.quoteUuid ? this.messages.find(m => m.uuid === msg.quoteUuid) : null);
                        const uuid = orig?.uuid || msg.quoteUuid;
                        if (uuid && this.onQuoteClick) this.onQuoteClick(uuid);
                    });
                    container.appendChild(img);
                } else {
                    // Emoji label fallback with thumbnail request + retry
                    const el = document.createElement('div');
                    el.className = 'message-quote-body';
                    const isPdf = content && /\.pdf(#.*)?$/i.test(content.trim().split('|')[0]);
                    el.textContent = isPdf ? '📄 PDF' : '📎 File';
                    container.appendChild(el);
                    if (original && this.onThumbnailRequest) {
                        const replaceWithThumb = (src) => {
                            const img = document.createElement('img');
                            img.className = 'message-quote-thumb' + (opts.nested ? ' quote-thumb-nested' : '');
                            img.style.cursor = 'pointer';
                            img.src = src;
                            if (msg.quoteUuid) img.dataset.quoteUuid = msg.quoteUuid;
                            img.addEventListener('click', (e) => {
                                // Jump to & flash the original (Android parity),
                                // like an image/video quote — not download.
                                e.stopPropagation();
                                const orig = original || (msg.quoteUuid ? this.messages.find(m => m.uuid === msg.quoteUuid) : null);
                                const uuid = orig?.uuid || msg.quoteUuid;
                                if (uuid && this.onQuoteClick) this.onQuoteClick(uuid);
                            });
                            el.replaceWith(img);
                        };
                        this.onThumbnailRequest(original.uuid).then(src => {
                            if (src) { replaceWithThumb(src); return; }
                            setTimeout(() => {
                                this.onThumbnailRequest(original.uuid)
                                    .then(src2 => { if (src2) replaceWithThumb(src2); })
                                    .catch(() => {});
                            }, 5000);
                        }).catch(() => {
                            setTimeout(() => {
                                this.onThumbnailRequest(original.uuid)
                                    .then(src2 => { if (src2) replaceWithThumb(src2); })
                                    .catch(() => {});
                            }, 5000);
                        });
                    }
                }
            } else {
                // Fallback label
                const label = mediaType === 'image' ? '📷 Photo'
                    : mediaType === 'video' ? '🎥 Video' : '📎 File';
                const el = document.createElement('div');
                el.className = 'message-quote-body';
                el.textContent = label;
                container.appendChild(el);
            }
        } else if (this._renderQuoteUrlPreview(container, content, msg, opts)) {
            // Quoted a link-preview message → compact title (no thumbnail), or a
            // "🔗 Link" label when nested. Handled inside the helper.
        } else {
            const text = document.createElement('div');
            text.className = 'message-quote-body';
            text.dir = 'auto';
            text.innerHTML = this._linkify(content);
            container.appendChild(text);
        }
    }

    /** When the quoted line is a URL whose original message carries a link
     *  preview, render a compact card — just the title + host (NO image) — so the
     *  reply mirrors the preview without the big thumbnail. Nested quotes (depth
     *  ≥ 2) collapse to a "🔗 Link" emoji label, like photo/video. Returns true
     *  when it rendered something. The whole quote block stays tap-to-jump (we
     *  use plain divs, not <a>, so the click handler navigates to the original). */
    _renderQuoteUrlPreview(container, content, msg, opts) {
        if (!content) return false;
        const url = content.trim().split('\n')[0].trim();
        if (!/^https?:\/\/\S+$/i.test(url)) return false;
        // Nested quote of a link → collapse to a "🔗 Link" label (like the
        // photo/video emoji), regardless of whether we can resolve the original's
        // preview (msg.quoteUuid points at the DIRECT quote, not the nested
        // original, so a preview lookup would usually miss). Matches Android.
        if (opts.nested) {
            const el = document.createElement('div');
            el.className = 'message-quote-body';
            el.textContent = '🔗 Link';
            container.appendChild(el);
            return true;
        }
        // Direct quote → need the original's link preview to render the title card.
        let original = msg.quoteUuid
            ? this.messages.find(m => m.uuid === msg.quoteUuid) : null;
        if (!original) {
            original = this.messages.find(m =>
                m.body && (m.body === url || m.body.split('|')[0].trim() === url));
        }
        const preview = original && original.urlPreview;
        if (!preview || !(preview.t || preview.u)) return false;
        const title = preview.t || '';
        let host = '';
        try { host = new URL(preview.u || url).hostname.replace(/^www\./, ''); } catch {}
        // Crisp like the default preview card (not the dimmed quote text): title
        // + host row, with the favicon pushed to the right when available.
        const card = document.createElement('div');
        card.className = 'quote-url-preview';
        if (title) {
            const t = document.createElement('div');
            t.className = 'quote-url-preview-title';
            t.textContent = title;
            card.appendChild(t);
        }
        const hostRow = document.createElement('div');
        hostRow.className = 'quote-url-preview-host';
        const linkIcon = document.createElement('span');
        linkIcon.className = 'quote-url-preview-link-icon';
        linkIcon.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" '
            + 'fill="currentColor"><path d="M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 '
            + '0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h'
            + '-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 '
            + '5-5s-2.24-5-5-5z"></path></svg>';
        hostRow.appendChild(linkIcon);
        const hostText = document.createElement('span');
        hostText.className = 'quote-url-preview-hosttext';
        hostText.textContent = host || url;
        hostRow.appendChild(hostText);
        if (preview.fc) {
            const fav = document.createElement('img');
            fav.className = 'quote-url-preview-favicon';
            fav.src = preview.fc;
            fav.alt = '';
            hostRow.appendChild(fav);
        }
        card.appendChild(hostRow);
        // Cap the card width (shrink-wrap, ≤ cap) like the default url-preview
        // card so a long title wraps to 2 lines instead of stretching the bubble.
        // A longer reply body below still drives the bubble width independently.
        const padding = 20; // CSS left+right padding
        const cap = 300;
        const hostStr = (host || url) + '';
        const titleW = title
            ? this._measureDomWrappedWidth('quote-url-preview-title', title, cap - padding, 2)
            : 0;
        const hostW = this._measureDomWrappedWidth(
            'quote-url-preview-hosttext', hostStr, cap - padding - 40 /* icon + favicon + gaps */, 1);
        const widest = Math.max(titleW, hostW);
        card.style.width = Math.min(Math.round(widest + padding), cap) + 'px';
        container.appendChild(card);
        return true;
    }

    _linkify(text) {
        // Escape quotes too, not just <>& — the linkified URL is dropped
        // verbatim into an href="" attribute below, and \S+ happily matches
        // a double-quote, so a body like  https://x"onmouseover=alert(1)
        // would break out of the attribute without this. (No CSP backs us up.)
        const escaped = String(text)
                .replace(/&/g, '&amp;')
                .replace(/</g, '&lt;')
                .replace(/>/g, '&gt;')
                .replace(/"/g, '&quot;')
                .replace(/'/g, '&#39;');
        return escaped.replace(
                /(https?:\/\/\S+)/gi,
                '<a href="$1" target="_blank" rel="noopener noreferrer">$1</a>');
    }

    /**
     * Bold occurrences of our own MUC nick in a received group message — mirrors
     * Android's MessageAdapter nick-highlight (NotificationService
     * .generateNickHighlightPattern): the nick as a standalone word, preceded by
     * start/whitespace and followed by whitespace/end/punctuation, case-sensitive.
     * Operates on already-linkified HTML, skipping tag segments so it never
     * corrupts the <a> markup.
     */
    /**
     * Apply self-nick @mention bolding to the messages already in the DOM,
     * IN PLACE — no teardown. Used when the MUC self-nick arrives after the
     * chat has rendered (the fetch lands ~600ms+ after open). The previous
     * approach called the full _rerender(), which wiped and rebuilt every
     * message row and visibly shook the chat on every open of a group where
     * you're mentioned. This only rewrites the body HTML of received messages
     * that actually contain the nick, so nothing moves.
     */
    _applyNickHighlightInPlace() {
        if (this.conversation?.mode !== 1) return;
        const nick = this._mucSelfNick
                || this.app?._mucConfigCache?.[this.conversation?.uuid]?.nick;
        if (!nick) return;
        for (const m of (this.messages || [])) {
            const isSent = m.status !== undefined && m.status !== 0;
            if (isSent) continue;
            const row = this.container.querySelector(`[data-uuid="${m.uuid}"]`);
            if (!row) continue;
            const bodyEl = row.querySelector('.message-body');
            // Already highlighted (e.g. rendered with the nick from cache) — skip
            // so we never double-wrap an existing <strong class="mention-self">.
            if (!bodyEl || bodyEl.querySelector('.mention-self')) continue;
            const before = bodyEl.innerHTML;
            const after = this._highlightNick(before, false);
            if (after !== before) bodyEl.innerHTML = after;
        }
    }

    _highlightNick(html, isSent) {
        if (isSent || this.conversation?.mode !== 1) return html;
        const nick = this._mucSelfNick
                || this.app?._mucConfigCache?.[this.conversation?.uuid]?.nick;
        if (!nick) return html;
        const esc = nick.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        const re = new RegExp('(^|\\s)(' + esc + ')(?=\\s|$|[!-\\/:-@\\[-`{-~])', 'g');
        return html.split(/(<[^>]+>)/).map((seg, i) =>
            i % 2 === 1
                ? seg
                : seg.replace(re, '$1<strong class="mention-self">$2</strong>')
        ).join('');
    }

    /**
     * Builds a URL preview card matching the Android
     * `item_message_content.xml` layout: hero image (when present) on top,
     * bold title, optional muted description, host row with link icon and
     * favicon. Wire shape mirrors `entities/UrlPreview.toJson()` on Android.
     */
    _buildUrlPreviewCard(preview, bodyWillBeHidden) {
        if (!preview || !preview.u) return null;
        const card = document.createElement('div');
        card.className = 'url-preview';
        card.addEventListener('click', () => {
            try { window.open(preview.u, '_blank', 'noopener,noreferrer'); } catch {}
        });

        if (preview.ic) {
            const img = document.createElement('img');
            img.className = 'url-preview-image';
            img.src = preview.ic;
            img.alt = '';
            // Adaptive image height by aspect ratio (mirrors Android
            // bindUrlPreview): square place photos → 240px, mildly wide
            // photos → 200px, wide OG cards (1.91:1) → 160px.
            const w = preview.iw | 0;
            const h = preview.ih | 0;
            let targetH;
            if (w > 0 && h > 0 && h >= w)            targetH = 240;
            else if (w > 0 && h > 0 && h / w >= 0.6) targetH = 200;
            else                                      targetH = 160;
            img.style.height = targetH + 'px';
            // Card width strategy:
            // - Body visible (the common case): no inline width — CSS
            //   `.url-preview { width: 100% }` lets the card fill the
            //   bubble's content area. The body's wrap drives the
            //   bubble width, so the card naturally aligns with the
            //   body's right edge. Image inside uses object-fit:
            //   contain, letterboxing if the bubble is wider than the
            //   image's natural rendered size.
            // - Body hidden (URL-only message): the card must drive
            //   the bubble width itself, since there's nothing else.
            //   Set the inline width to the image's rendered width
            //   (capped 320px) — same shrink-wrap behaviour as before.
            if (bodyWillBeHidden && w > 0 && h > 0) {
                const renderedW = Math.round(targetH * (w / h));
                card.style.width = Math.min(renderedW, 320) + 'px';
            }
            card.appendChild(img);
        } else if (bodyWillBeHidden) {
            // No image AND no body — size the card to whichever of the
            // wrapped title / host text is widest on a line, capped at
            // 320px. Only run this measurement when the body is hidden;
            // otherwise we'd override the CSS `width: 100%` and end up
            // narrower than the bubble.
            const titleText = (preview.t || this._urlPreviewHost(preview.u, preview.s)) + '';
            const hostText = this._urlPreviewHost(preview.u, preview.s) + '';
            const padding = 12 /* left */ + 12 /* right */;
            const cap = 320;
            const titleW = this._measureDomWrappedWidth(
                    'url-preview-title', titleText, cap - padding, 2);
            const hostW = this._measureDomWrappedWidth(
                    'url-preview-host', hostText, cap - padding - 20 /* icon + gap */, 1)
                    + 14 /* link icon */ + 6 /* gap */;
            const widest = Math.max(titleW, hostW);
            card.style.width = Math.min(Math.round(widest + padding), cap) + 'px';
        }

        if (preview.t) {
            const title = document.createElement('div');
            title.className = 'url-preview-title';
            title.textContent = preview.t;
            card.appendChild(title);
        }

        // Description is carried on the wire (so monocles_chat renders it
        // on its end) but intentionally not displayed in our card. Mirrors
        // the Android decision in MessageAdapter.bindUrlPreview.

        // Host row: link icon + host (derived from URL, falls back to siteName)
        const hostRow = document.createElement('div');
        hostRow.className = 'url-preview-host-row';
        const linkIcon = document.createElement('span');
        linkIcon.className = 'url-preview-link-icon';
        linkIcon.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><path d="M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z"/></svg>';
        hostRow.appendChild(linkIcon);
        const host = document.createElement('span');
        host.className = 'url-preview-host';
        host.textContent = this._urlPreviewHost(preview.u, preview.s);
        hostRow.appendChild(host);
        if (preview.fc) {
            const fav = document.createElement('img');
            fav.className = 'url-preview-favicon';
            fav.src = preview.fc;
            fav.alt = '';
            hostRow.appendChild(fav);
        }
        card.appendChild(hostRow);
        return card;
    }

    _urlPreviewHost(url, fallback) {
        try {
            const u = new URL(url);
            return u.host || fallback || url;
        } catch {
            return fallback || url;
        }
    }

    /**
     * Measure the rendered width of `text` after the browser has wrapped
     * it to fit `maxWidth`, up to `maxLines`, using the *exact* CSS that
     * the real card applies. Renders an off-screen probe (visibility:
     * hidden, position: absolute) styled with the supplied class so the
     * font-family / size / weight match what the user will actually see —
     * canvas-based measurement was inaccurate because the canvas uses a
     * different default font than the body. Returns the widest line in
     * the rendered layout, in CSS pixels.
     */
    _measureDomWrappedWidth(className, text, maxWidth, maxLines) {
        if (!text) return 0;
        if (!this._domProbe) {
            const probe = document.createElement('div');
            document.body.appendChild(probe);
            this._domProbe = probe;
        }
        const probe = this._domProbe;
        // Inherit the class's font properties (family, size, weight) but
        // force a fixed-width block container and wrap the text in an
        // inline span. Reading getClientRects() on the span returns one
        // rect per wrapped line, so we can pick the widest line — which
        // is what we want for sizing the card to the title's actual
        // visible extent (mirrors Android's StaticLayout.getLineWidth).
        // An earlier attempt used display:inline-block + max-width on the
        // probe itself, but that triggers the shrink-to-fit algorithm:
        // whenever the text wraps, the box becomes exactly max-width
        // wide, so we'd always read 296px and the card came out too
        // wide — favicon ended up past the title's right margin.
        probe.className = className;
        probe.style.cssText = ''
            + 'position:absolute;left:-9999px;top:-9999px;'
            + 'visibility:hidden;pointer-events:none;'
            + 'display:block;'
            + 'width:' + maxWidth + 'px;max-width:' + maxWidth + 'px;'
            + 'margin:0;padding:0;'
            + 'white-space:normal;'
            + 'overflow:visible;'
            + '-webkit-line-clamp:none;-webkit-box-orient:initial;'
            + 'opacity:1;';
        probe.textContent = '';
        const span = document.createElement('span');
        span.textContent = text;
        probe.appendChild(span);
        const rects = span.getClientRects();
        let widest = 0;
        const limit = Math.min(rects.length, Math.max(1, maxLines | 0));
        for (let i = 0; i < limit; i++) {
            if (rects[i].width > widest) widest = rects[i].width;
        }
        probe.removeChild(span);
        return Math.min(Math.ceil(widest), maxWidth);
    }

    /**
     * Compose-time URL preview pipeline — mirrors the Android compose flow:
     * pick the FIRST http(s) URL in the body, gate by privacy settings +
     * conversation encryption, ask Android to fetch (CORS prevents direct
     * browser fetch), and render the card with × dismiss.
     */
    _scheduleUrlPreviewDebounce() {
        if (this._urlPreviewDebounce) clearTimeout(this._urlPreviewDebounce);
        this._urlPreviewDebounce = setTimeout(() => this._evaluateUrlPreview(), 500);
    }

    _evaluateUrlPreview() {
        const input = this.composeEl?.querySelector('.compose-input');
        if (!input || !this.conversation) return;
        const settings = this.app?.settings;
        if (!settings || !settings.sendUrlPreviews) {
            this._clearComposePreview();
            return;
        }
        // Encrypted chat (encryption != 0 = NONE) needs the explicit opt-in.
        const encryption = this.conversation.encryption || 0;
        if (encryption !== 0 && !settings.sendUrlPreviewsInEncryptedChats) {
            this._clearComposePreview();
            return;
        }
        // Reply in progress — never fetch a preview for the reply body.
        // Matches the Android behaviour and keeps the rendered bubble
        // consistent (quoted messages drop the preview card entirely).
        if (this.app?._replyTo) {
            this._clearComposePreview();
            return;
        }
        const text = input.value || '';
        // Drop dismissed URLs that are no longer in the body so re-typing
        // them after deletion produces a fresh preview.
        if (this._urlPreviewDismissed.size > 0) {
            for (const u of [...this._urlPreviewDismissed]) {
                if (!text.includes(u)) this._urlPreviewDismissed.delete(u);
            }
        }
        const url = this._pickFirstSafeUrl(text);
        if (!url) {
            this._clearComposePreview();
            return;
        }
        if (this._urlPreviewDismissed.has(url)) {
            this._clearComposePreview();
            return;
        }
        if (url === this._urlPreviewCurrentUrl && this._urlPreviewPending) return;
        if (url === this._urlPreviewInFlightUrl) return;
        this._urlPreviewInFlightUrl = url;
        this._urlPreviewCurrentUrl = url;
        this._urlPreviewPending = null;
        this._renderComposePreviewLoading(url);
        this.app.fetchUrlPreview(url).then(preview => {
            if (url !== this._urlPreviewInFlightUrl) return;
            this._urlPreviewInFlightUrl = null;
            // Verify the URL is still in the body and not dismissed.
            const currentText = input.value || '';
            if (!currentText.includes(url)
                    || this._urlPreviewDismissed.has(url)) {
                this._clearComposePreview();
                return;
            }
            if (!preview) {
                this._renderComposePreviewMinimal(url);
                return;
            }
            this._urlPreviewPending = preview;
            this._renderComposePreviewLoaded(preview);
        });
    }

    _pickFirstSafeUrl(text) {
        if (!text) return null;
        const match = text.match(/https?:\/\/\S+/i);
        return match ? match[0] : null;
    }

    _renderComposePreviewLoading(url) {
        const dom = this._urlPreviewDom;
        if (!dom?.container) return;
        dom.container.style.display = 'flex';
        if (dom.image) { dom.image.style.display = 'none'; dom.image.src = ''; }
        if (dom.title) dom.title.textContent = 'Loading link preview…';
        if (dom.host) dom.host.textContent = this._urlPreviewHost(url, url);
    }

    _renderComposePreviewLoaded(preview) {
        const dom = this._urlPreviewDom;
        if (!dom?.container) return;
        dom.container.style.display = 'flex';
        if (dom.image) {
            if (preview.ic) {
                dom.image.src = preview.ic;
                dom.image.style.display = '';
            } else {
                dom.image.style.display = 'none';
                dom.image.src = '';
            }
        }
        if (dom.title) {
            dom.title.textContent = preview.t
                    || this._urlPreviewHost(preview.u, preview.u);
        }
        if (dom.host) {
            dom.host.textContent = this._urlPreviewHost(preview.u, preview.s);
        }
    }

    _renderComposePreviewMinimal(url) {
        const dom = this._urlPreviewDom;
        if (!dom?.container) return;
        dom.container.style.display = 'flex';
        if (dom.image) { dom.image.style.display = 'none'; dom.image.src = ''; }
        if (dom.title) dom.title.textContent = this._urlPreviewHost(url, url);
        if (dom.host) dom.host.textContent = 'No preview available';
    }

    _clearComposePreview() {
        this._urlPreviewCurrentUrl = null;
        this._urlPreviewPending = null;
        this._urlPreviewInFlightUrl = null;
        const dom = this._urlPreviewDom;
        if (dom?.container) dom.container.style.display = 'none';
        if (dom?.image) { dom.image.style.display = 'none'; dom.image.src = ''; }
    }

    _tabComplete(input) {
        // Collect unique member names from messages
        const names = new Set();
        for (const m of this.messages) {
            if (m.senderName) names.add(m.senderName);
        }
        // Also from mucMembers if available
        if (this._mucMembers) {
            for (const m of this._mucMembers) {
                if (m.name && !m.name.endsWith('(You)')) names.add(m.name);
            }
        }
        const allNicks = [...names].sort((a, b) => a.localeCompare(b));
        if (allNicks.length === 0) return;

        const text = input.value;
        const cursorPos = input.selectionStart;

        if (this._tabCompleteState) {
            // Cycle to next match
            const state = this._tabCompleteState;
            state.index = (state.index + 1) % state.matches.length;
            const nick = state.matches[state.index];
            const suffix = ' ';
            const replacement = nick + suffix;
            input.value = text.substring(0, state.replaceStart) + replacement + text.substring(state.replaceEnd);
            const newCursor = state.replaceStart + replacement.length;
            input.selectionStart = input.selectionEnd = newCursor;
            state.replaceEnd = newCursor;
            return;
        }

        // Find the word before cursor
        let wordStart = cursorPos;
        while (wordStart > 0 && text[wordStart - 1] !== ' ' && text[wordStart - 1] !== '\n') {
            wordStart--;
        }
        const partial = text.substring(wordStart, cursorPos).toLowerCase();
        if (!partial) return;

        const matches = allNicks.filter(n => n.toLowerCase().startsWith(partial));
        if (matches.length === 0) return;

        const atStart = wordStart === 0 || text[wordStart - 1] === '\n';
        const nick = matches[0];
        const suffix = ' ';
        const replacement = nick + suffix;

        input.value = text.substring(0, wordStart) + replacement + text.substring(cursorPos);
        const newCursor = wordStart + replacement.length;
        input.selectionStart = input.selectionEnd = newCursor;

        this._tabCompleteState = {
            matches,
            index: 0,
            replaceStart: wordStart,
            replaceEnd: newCursor,
            atStart
        };

        input.dispatchEvent(new Event('input'));
    }

    _getMembers() {
        // Hit per keystroke while typing an @mention. Caching avoids re-scanning
        // and re-sorting the whole group's sender history on every keypress.
        // The member set can only change when a new message arrives (new sender)
        // or the MUC roster changes, so key the cache on those two counts —
        // self-invalidating without having to hook every message-mutation site.
        // MUST also key on the conversation: ChatView is reused across chats, so
        // without the uuid a different group with the same message+member counts
        // would get THIS group's cached members (mentions leaking across groups).
        // Also key on the number of resolved avatars — they stream in async after
        // the first call, and without this the cache would keep serving the
        // null-avatar snapshot (mentions show names but no avatars).
        const sig = (this.conversation && this.conversation.uuid || '')
                + '|' + this.messages.length
                + '|' + (this._mucMembers ? this._mucMembers.length : -1)
                + '|' + (this._memberAvatars ? Object.keys(this._memberAvatars).length : 0);
        if (this._membersCacheSig === sig && this._membersCache) {
            return this._membersCache;
        }
        const members = [];
        const seen = new Set();
        if (this._mucMembers) {
            for (const m of this._mucMembers) {
                if (m.name && !seen.has(m.name) && !m.name.endsWith('(You)')) {
                    seen.add(m.name);
                    // The relay sends the roster avatar under `avatarHash` (not
                    // `avatar`). Reading the wrong key gave every roster member a
                    // null avatar — and since the roster is added first and loads
                    // async, it even SHADOWED a hash already known from this
                    // member's messages. Prefer avatarHash, fall back to the
                    // message-derived hash so a member keeps its avatar.
                    const av = m.avatarHash || m.avatar
                            || (this._memberAvatars && this._memberAvatars[m.name])
                            || null;
                    members.push({ name: m.name, avatar: av });
                }
            }
        }
        for (const m of this.messages) {
            if (m.senderName && !seen.has(m.senderName)) {
                seen.add(m.senderName);
                const av = this._memberAvatars && this._memberAvatars[m.senderName];
                members.push({ name: m.senderName, avatar: av || null });
            }
        }
        members.sort((a, b) => a.name.localeCompare(b.name));
        this._membersCacheSig = sig;
        this._membersCache = members;
        return members;
    }

    _handleMentionInput(input) {
        const text = input.value;
        const cursor = input.selectionStart;
        // Find @ before cursor
        let atPos = -1;
        for (let i = cursor - 1; i >= 0; i--) {
            if (text[i] === ' ' || text[i] === '\n') break;
            if (text[i] === '@') { atPos = i; break; }
        }
        if (atPos < 0) { this._closeMentionPopup(); return; }
        const query = text.substring(atPos + 1, cursor).toLowerCase();
        const members = this._getMembers().filter(m =>
            m.name.toLowerCase().includes(query));
        if (members.length === 0) { this._closeMentionPopup(); return; }
        this._showMentionPopup(members, atPos, input);
    }

    _showMentionPopup(members, atPos, input) {
        if (!this._mentionPopup) {
            this._mentionPopup = document.createElement('div');
            this._mentionPopup.className = 'mention-popup';
            this.composeEl.appendChild(this._mentionPopup);
        }
        this._mentionPopup.innerHTML = '';
        this._mentionPopup.style.display = 'block';
        this._mentionAtPos = atPos;
        this._mentionSelectedIdx = 0;
        this._mentionItems = members;

        const maxShow = Math.min(members.length, 5);
        for (let i = 0; i < maxShow; i++) {
            const m = members[i];
            const el = document.createElement('div');
            el.className = 'mention-item' + (i === 0 ? ' active' : '');

            const av = document.createElement('div');
            av.className = 'mention-avatar';
            // m.avatar may be a sha1 hash (Phase 4+) or inline base64 (legacy)
            const isHash = m.avatar && m.avatar.length === 40 && /^[a-f0-9]+$/.test(m.avatar);
            if (isHash) {
                const url = this._avatarCache?.getSync(m.avatar);
                if (url) {
                    av.style.background = `url(${url}) center/cover no-repeat`;
                    av.textContent = '';
                } else {
                    av.textContent = m.name.charAt(0).toUpperCase();
                    av.style.background = avatarColor(m.name);
                    av.dataset.avatarHash = m.avatar;
                    this._avatarCache?.get(m.avatar);
                }
            } else if (m.avatar) {
                av.style.background = `url(${avatarDataUrl(m.avatar)}) center/cover no-repeat`;
                av.textContent = '';
            } else {
                av.textContent = m.name.charAt(0).toUpperCase();
                av.style.background = avatarColor(m.name);
            }

            const nameEl = document.createElement('span');
            nameEl.className = 'mention-name';
            nameEl.textContent = m.name;

            el.appendChild(av);
            el.appendChild(nameEl);
            el.addEventListener('mousedown', (e) => {
                e.preventDefault();
                this._mentionSelectedIdx = i;
                this._mentionSelect();
            });
            this._mentionPopup.appendChild(el);
        }
    }

    _mentionNavigate(dir) {
        if (!this._mentionItems) return;
        const items = this._mentionPopup.querySelectorAll('.mention-item');
        items[this._mentionSelectedIdx]?.classList.remove('active');
        this._mentionSelectedIdx = Math.max(0,
            Math.min(items.length - 1, this._mentionSelectedIdx + dir));
        items[this._mentionSelectedIdx]?.classList.add('active');
        items[this._mentionSelectedIdx]?.scrollIntoView({ block: 'nearest' });
    }

    _mentionSelect() {
        if (!this._mentionItems || this._mentionSelectedIdx < 0) return;
        const m = this._mentionItems[this._mentionSelectedIdx];
        if (!m) return;
        const input = this.composeEl.querySelector('.compose-input');
        const text = input.value;
        const cursor = input.selectionStart;
        const replacement = m.name + ' ';
        input.value = text.substring(0, this._mentionAtPos) + replacement + text.substring(cursor);
        const newCursor = this._mentionAtPos + replacement.length;
        input.selectionStart = input.selectionEnd = newCursor;
        input.focus();
        this._closeMentionPopup();
        input.dispatchEvent(new Event('input'));
    }

    _closeMentionPopup() {
        if (this._mentionPopup) {
            this._mentionPopup.style.display = 'none';
        }
        this._mentionItems = null;
    }

    async _generateWaveform(msg, bars, numBars) {
        try {
            const binary = atob(msg.mediaData);
            const bytes = new Uint8Array(binary.length);
            for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
            const ctx = new (window.AudioContext || window.webkitAudioContext)();
            const buffer = await ctx.decodeAudioData(bytes.buffer);
            const rawData = buffer.getChannelData(0);
            // Mirror the phone's WaveformView.extractWaveformStatic:
            // per-block PEAK (not average), normalised by the loudest
            // peak in the clip, then mapped onto the 2..30 px range.
            // The original average-based path collapsed quiet samples
            // into the running mean and produced near-uniform bar
            // heights, so just-arrived voice notes (where msg.waveform
            // isn't yet provided by the phone — the file hasn't
            // landed locally by the time the message push fires) read
            // as a flat block on the web while the same audio shows
            // proper silence-vs-speech variation on Android.
            const blockSize = Math.max(1, Math.floor(rawData.length / numBars));
            const peaks = new Array(numBars);
            let maxPeak = 0;
            for (let i = 0; i < numBars; i++) {
                let peak = 0;
                const start = i * blockSize;
                const end = Math.min(start + blockSize, rawData.length);
                for (let j = start; j < end; j++) {
                    const v = Math.abs(rawData[j]);
                    if (v > peak) peak = v;
                }
                peaks[i] = peak;
                if (peak > maxPeak) maxPeak = peak;
            }
            if (maxPeak === 0) maxPeak = 1;
            const maxH = 30;
            const minH = maxH * 0.08;
            for (let i = 0; i < numBars; i++) {
                const normalized = peaks[i] / maxPeak;
                const h = Math.round(minH + normalized * (maxH - minH));
                bars[i].style.height = Math.max(2, h) + 'px';
            }
            ctx.close();
        } catch {
            // Fallback: hash-based waveform
            let hash = 0;
            for (let i = 0; i < (msg.uuid || '').length; i++) {
                hash = ((hash << 5) - hash + msg.uuid.charCodeAt(i)) | 0;
            }
            for (let i = 0; i < numBars; i++) {
                const h = 4 + Math.abs(((hash >> (i % 16)) * (i + 1) * 7) % 20);
                bars[i].style.height = h + 'px';
            }
        }
    }
}

// Playable audio by MIME — "audio/*" plus "application/ogg" (Ogg containers some
// clients label generically for .ogg/.oga/Opus voice notes). Mirrors Android's
// MessageAdapter.isAudioFile so a voice note plays inline instead of as a file.
function isAudioMime(mime) {
    return !!mime && (mime.startsWith('audio/') || mime === 'application/ogg');
}

function formatTime(timestamp) {
    if (!timestamp) return '';
    // Mirror Android UIHelper.readableTimeDifferenceFull: relative form for
    // very recent messages, clock time once the message ages out of the
    // ~15 minute window.
    const diffSec = Math.floor((Date.now() - timestamp) / 1000);
    if (diffSec < 60) return 'just now';
    if (diffSec < 120) return '1m ago';
    if (diffSec < 60 * 15) return Math.round(diffSec / 60) + 'm ago';
    return new Date(timestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

function formatCallDateTime(timestamp) {
    if (!timestamp) return '';
    return new Date(timestamp).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
}

function formatDate(timestamp) {
    if (!timestamp) return '';
    const date = new Date(timestamp);
    const now = new Date();
    if (date.toDateString() === now.toDateString()) return 'Today';
    const yesterday = new Date(now);
    yesterday.setDate(yesterday.getDate() - 1);
    if (date.toDateString() === yesterday.toDateString()) return 'Yesterday';
    return date.toLocaleDateString([], { month: 'long', day: 'numeric', year: 'numeric' });
}

function fmtDuration(seconds) {
    if (!seconds || !isFinite(seconds)) return '0:00';
    const m = Math.floor(seconds / 60);
    const s = Math.floor(seconds % 60);
    return m + ':' + (s < 10 ? '0' : '') + s;
}
