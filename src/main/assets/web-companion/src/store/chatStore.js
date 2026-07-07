/**
 * ChatStore — single source of truth for all conversation state.
 *
 * Owns:
 *   - messages per conversation uuid
 *   - per-conversation metadata (presence, members, MUC state, avatars)
 *   - active conversation uuid
 *   - stories (own + contacts')
 *   - call state
 *
 * All mutations emit events. UI components subscribe and re-render; they
 * do NOT own message arrays. This eliminates whole classes of race bugs
 * where wrong-conversation data bled into the active chat view.
 *
 * All operations are synchronous. Async work (network, persistence)
 * happens in separate layers that read from / write to the store.
 */

export class ChatStore {
    constructor() {
        // convUuid → { messages: Message[], meta: object }
        this._conversations = new Map();
        this._activeConvUuid = null;
        this._stories = null;            // contacts' stories, null until loaded
        this._ownStories = null;         // own stories, null until loaded
        this._callState = null;          // { sessionId, jid, status, ... }
        this._listeners = new Map();     // event name → Set<handler>
    }

    // ============================================================
    // Messages
    // ============================================================

    /** Returns the messages array for a conversation, or an empty array. */
    getMessages(convUuid) {
        return this._conversations.get(convUuid)?.messages || [];
    }

    /** True if a message with `uuid` is present in the conversation. */
    hasMessage(convUuid, uuid) {
        const conv = this._conversations.get(convUuid);
        return !!conv && conv.messages.some(m => m.uuid === uuid);
    }

    /** Replaces the entire messages list for a conversation. */
    setMessages(convUuid, messages) {
        this._ensureConv(convUuid);
        this._conversations.get(convUuid).messages = messages ? [...messages] : [];
        this._emit('messagesChanged', convUuid);
    }

    /** Appends a message; returns false if a duplicate uuid is already present. */
    addMessage(convUuid, msg) {
        if (!msg || !msg.uuid) return false;
        this._ensureConv(convUuid);
        const conv = this._conversations.get(convUuid);
        const existing = conv.messages.find(m => m.uuid === msg.uuid);
        if (existing) {
            // Already present: reconcile the authoritative view-once flags from
            // this fresher copy (the phone is the source of truth). A stale
            // cached `viewOnce=false` otherwise renders a one-time note as a
            // normal player until a full reload; emit messageUpdated so the
            // bubble rebuilds to the "tap to view/listen" button.
            const patch = {};
            if (msg.viewOnce !== undefined && !!msg.viewOnce !== !!existing.viewOnce)
                patch.viewOnce = !!msg.viewOnce;
            if (msg.viewOnceSpent !== undefined && !!msg.viewOnceSpent !== !!existing.viewOnceSpent)
                patch.viewOnceSpent = !!msg.viewOnceSpent;
            if (Object.keys(patch).length) {
                Object.assign(existing, patch);
                this._emit('messageUpdated', convUuid, msg.uuid, patch, existing);
            }
            return false;
        }
        conv.messages.push(msg);
        this._emit('messageAdded', convUuid, msg);
        this._emit('messagesChanged', convUuid);
        return true;
    }

    /** Prepends older messages (for history scrollback), deduplicated by uuid. */
    prependMessages(convUuid, olderMessages) {
        this._ensureConv(convUuid);
        const conv = this._conversations.get(convUuid);
        const existing = new Set(conv.messages.map(m => m.uuid));
        const newOlder = (olderMessages || []).filter(m => m && m.uuid && !existing.has(m.uuid));
        if (newOlder.length === 0) return [];
        conv.messages = [...newOlder, ...conv.messages];
        this._emit('messagesPrepended', convUuid, newOlder);
        this._emit('messagesChanged', convUuid);
        return newOlder;
    }

    /** Patches fields on an existing message. Returns the patched message or null. */
    updateMessage(convUuid, uuid, patch) {
        const conv = this._conversations.get(convUuid);
        if (!conv) return null;
        const msg = conv.messages.find(m => m.uuid === uuid);
        if (!msg) return null;
        Object.assign(msg, patch);
        this._emit('messageUpdated', convUuid, uuid, patch, msg);
        return msg;
    }

    /**
     * Same as updateMessage but searches across all conversations —
     * used for push events that don't carry a conversation uuid.
     */
    updateMessageByUuid(uuid, patch) {
        for (const [convUuid, conv] of this._conversations) {
            const msg = conv.messages.find(m => m.uuid === uuid);
            if (msg) {
                Object.assign(msg, patch);
                this._emit('messageUpdated', convUuid, uuid, patch, msg);
                return { convUuid, msg };
            }
        }
        return null;
    }

    /** Finds a message across all conversations without mutating it. */
    getMessageByUuid(uuid) {
        for (const [convUuid, conv] of this._conversations) {
            const msg = conv.messages.find(m => m.uuid === uuid);
            if (msg) return { convUuid, msg };
        }
        return null;
    }

    /** Removes a message by uuid; returns true if found and removed. */
    removeMessage(convUuid, uuid) {
        const conv = this._conversations.get(convUuid);
        if (!conv) return false;
        const idx = conv.messages.findIndex(m => m.uuid === uuid);
        if (idx < 0) return false;
        conv.messages.splice(idx, 1);
        this._emit('messageRemoved', convUuid, uuid);
        this._emit('messagesChanged', convUuid);
        return true;
    }

    /** Removes an entire conversation (messages + meta) from the store. */
    removeConv(convUuid) {
        if (!this._conversations.delete(convUuid)) return false;
        this._emit('convRemoved', convUuid);
        if (this._activeConvUuid === convUuid) {
            this._activeConvUuid = null;
            this._emit('activeChanged', null, convUuid);
        }
        return true;
    }

    /** Wipes all state (used on logout / session end). */
    clear() {
        this._conversations.clear();
        this._activeConvUuid = null;
        this._stories = null;
        this._ownStories = null;
        this._callState = null;
        this._emit('cleared');
    }

    /** True if the store has any cached messages for this conv (memCache-equivalent check). */
    hasConv(convUuid) {
        return this._conversations.has(convUuid);
    }

    // ============================================================
    // Metadata (presence, members, MUC state, avatars, own info)
    // ============================================================

    getMeta(convUuid) {
        return this._conversations.get(convUuid)?.meta || null;
    }

    setMeta(convUuid, patch) {
        if (!patch) return;
        this._ensureConv(convUuid);
        const conv = this._conversations.get(convUuid);
        conv.meta = { ...conv.meta, ...patch };
        this._emit('metaChanged', convUuid, patch);
    }

    // ============================================================
    // Active conversation
    // ============================================================

    getActiveConvUuid() { return this._activeConvUuid; }

    setActiveConv(uuid) {
        if (this._activeConvUuid === uuid) return;
        const prev = this._activeConvUuid;
        this._activeConvUuid = uuid;
        this._emit('activeChanged', uuid, prev);
    }

    /** True if the given uuid matches the currently-active conversation. */
    isActive(convUuid) {
        return this._activeConvUuid === convUuid;
    }

    // ============================================================
    // Stories
    // ============================================================

    getStories() { return this._stories; }
    getOwnStories() { return this._ownStories; }

    setStories(stories) {
        this._stories = stories;
        this._emit('storiesChanged');
    }

    setOwnStories(stories) {
        this._ownStories = stories;
        this._emit('storiesChanged');
    }

    // ============================================================
    // Call state
    // ============================================================

    getCallState() { return this._callState; }

    setCallState(state) {
        this._callState = state;
        this._emit('callChanged', state);
    }

    updateCallState(patch) {
        if (!this._callState) return;
        this._callState = { ...this._callState, ...patch };
        this._emit('callChanged', this._callState);
    }

    // ============================================================
    // Event emitter
    // ============================================================

    on(event, handler) {
        if (!this._listeners.has(event)) this._listeners.set(event, new Set());
        this._listeners.get(event).add(handler);
        return () => this._listeners.get(event)?.delete(handler);
    }

    _emit(event, ...args) {
        const handlers = this._listeners.get(event);
        if (!handlers) return;
        for (const h of handlers) {
            try { h(...args); } catch (e) { console.error('Store handler error:', event, e); }
        }
    }

    _ensureConv(uuid) {
        if (!this._conversations.has(uuid)) {
            this._conversations.set(uuid, { messages: [], meta: {} });
        }
    }
}
