/**
 * IndexedDB storage for message caching.
 */

const DB_NAME = 'companion-cache';
const DB_VERSION = 8;

// Soft caps for the opportunistic prune (pruneToLimits). The phone stays the
// source of truth — opening a chat re-fetches its tail — so dropping the oldest
// cached rows only costs a re-fetch, never data. Kept well above a normal
// working set so pruning is rare.
const MAX_MESSAGES = 25000, MSG_PRUNE_TARGET = 20000;
const MAX_MEDIA = 400, MEDIA_PRUNE_TARGET = 300;

export class MessageCache {
    constructor() {
        this.db = null;
    }

    async open() {
        // A 'blocked' failure means another tab is holding an older-version
        // connection during a version bump — NOT corruption. Wiping there would
        // destroy a healthy cache and force a full slow cold re-sync (exactly
        // the failure the additive-migration design is built to avoid, and one
        // that fires on a routine web-companion version bump with two tabs open).
        // So we retry-without-wipe on 'blocked', and only wipe on a genuine
        // open error. The other tab's onversionchange (see _tryOpen) makes it
        // close promptly, so the block clears within a couple of retries.
        for (let attempt = 0; attempt < 6; attempt++) {
            try {
                await this._tryOpen();
                this._schedulePrune();
                return;
            } catch (e) {
                if (e && e.blocked) {
                    await new Promise(r => setTimeout(r, 300));
                    continue;
                }
                // Genuine open error → treat as corrupt: delete and retry once.
                console.warn('IndexedDB open failed, wiping and retrying:', e);
                await new Promise(resolve => {
                    const del = indexedDB.deleteDatabase(DB_NAME);
                    del.onsuccess = resolve;
                    del.onerror = resolve;
                    del.onblocked = resolve;
                });
                await this._tryOpen();
                this._schedulePrune();
                return;
            }
        }
        // Persistently blocked: run cache-less this session rather than nuke a
        // DB another tab is still using. Store ops no-op on a null this.db.
        console.warn('IndexedDB persistently blocked; running without cache this session');
    }

    /** Deferred, one-shot opportunistic prune so a bloated cache self-heals. */
    _schedulePrune() {
        if (this._pruneScheduled) return;
        this._pruneScheduled = true;
        try { setTimeout(() => this.pruneToLimits(), 15000); } catch {}
    }

    _tryOpen() {
        return new Promise((resolve, reject) => {
            const request = indexedDB.open(DB_NAME, DB_VERSION);
            request.onupgradeneeded = (event) => {
                const db = event.target.result;
                // Additive upgrade: create only the stores that don't exist
                // yet. Bumping the version to add a store (e.g. 'contacts' in
                // v6) must NOT wipe the message / conversation / avatar caches
                // the user has already synced — that's exactly the slow cold
                // start we're trying to avoid. A genuinely corrupt DB is still
                // recovered by the delete-and-retry fallback in open().
                if (!db.objectStoreNames.contains('messages')) {
                    const msgStore = db.createObjectStore('messages', { keyPath: 'uuid' });
                    msgStore.createIndex('conversation', 'conversation', { unique: false });
                    msgStore.createIndex('timestamp', 'timestamp', { unique: false });
                }
                if (!db.objectStoreNames.contains('conversations'))
                    db.createObjectStore('conversations', { keyPath: 'uuid' });
                if (!db.objectStoreNames.contains('contacts'))
                    db.createObjectStore('contacts', { keyPath: 'key' });
                if (!db.objectStoreNames.contains('stories'))
                    db.createObjectStore('stories', { keyPath: 'key' });
                if (!db.objectStoreNames.contains('storyMedia'))
                    db.createObjectStore('storyMedia', { keyPath: 'url' });
                if (!db.objectStoreNames.contains('media')) {
                    const mediaStore = db.createObjectStore('media', { keyPath: 'messageId' });
                    mediaStore.createIndex('savedAt', 'savedAt', { unique: false });
                } else {
                    // v8: add a savedAt index to the existing media store so the
                    // opened-media cache can be pruned oldest-first by size/age.
                    const mediaStore = event.target.transaction.objectStore('media');
                    if (!mediaStore.indexNames.contains('savedAt'))
                        mediaStore.createIndex('savedAt', 'savedAt', { unique: false });
                }
                if (!db.objectStoreNames.contains('avatars'))
                    db.createObjectStore('avatars', { keyPath: 'hash' });
                if (!db.objectStoreNames.contains('accountStatuses'))
                    db.createObjectStore('accountStatuses', { keyPath: 'account' });
            };
            request.onsuccess = (event) => {
                this.db = event.target.result;
                this.db.onclose = () => { this.db = null; };
                // If another tab bumps the version, close so we don't block its
                // upgrade (which would otherwise make IT wipe or hang). We drop
                // to cache-less until this tab reloads onto the new bundle.
                this.db.onversionchange = () => {
                    try { this.db.close(); } catch {}
                    this.db = null;
                };
                resolve();
            };
            request.onerror = () => reject(request.error);
            request.onblocked = () => {
                const err = new Error('IndexedDB blocked');
                err.blocked = true;   // distinguish transient block from corruption
                reject(err);
            };
        });
    }

    async storeMessages(conversationUuid, messages) {
        const tx = this.db.transaction('messages', 'readwrite');
        const store = tx.objectStore('messages');
        for (const msg of messages) {
            // Clone to avoid mutating the live object; strip non-serializable
            // properties (functions, blob URLs) that IndexedDB can't store
            const clone = {};
            for (const [k, v] of Object.entries(msg)) {
                if (typeof v === 'function') continue;
                if (k === 'mediaBlobUrl') continue;
                if (k === 'imageData' && v === '_blob_') continue;
                if (k === 'mediaData' && v === '_blob_') continue;
                clone[k] = v;
            }
            clone.conversation = conversationUuid;
            store.put(clone);
        }
        return new Promise((resolve, reject) => {
            tx.oncomplete = resolve;
            tx.onerror = () => { this._onWriteError(tx.error); reject(tx.error); };
            tx.onabort = () => { this._onWriteError(tx.error); reject(tx.error); };
        });
    }

    /**
     * On a QuotaExceededError, kick off a prune so subsequent writes have room.
     * Without this the store silently stops caching once full — cold starts get
     * progressively staler forever and callers just see swallowed rejections.
     */
    _onWriteError(err) {
        if (err && err.name === 'QuotaExceededError') {
            Promise.resolve().then(() => this.pruneToLimits());
        }
    }

    /**
     * Opportunistic, oldest-first prune to keep the two unbounded stores in
     * check. Runs at most once concurrently. Messages drop by timestamp, opened
     * media by savedAt — both re-fetchable from the phone on demand.
     */
    async pruneToLimits() {
        if (!this.db || this._pruning) return;
        this._pruning = true;
        try {
            await this._pruneOldest('messages', 'timestamp', MAX_MESSAGES, MSG_PRUNE_TARGET);
            await this._pruneOldest('media', 'savedAt', MAX_MEDIA, MEDIA_PRUNE_TARGET);
        } catch {}
        this._pruning = false;
    }

    /**
     * Delete oldest records from a store (ordered by `indexName`) until at most
     * `target` remain, but only once the count exceeds `max`. Count and delete
     * run in SEPARATE transactions so the await between them can't hit the
     * classic "TransactionInactiveError" from an auto-committed IDB tx.
     */
    async _pruneOldest(storeName, indexName, max, target) {
        if (!this.db) return;
        const total = await new Promise((resolve) => {
            try {
                const req = this.db.transaction(storeName, 'readonly').objectStore(storeName).count();
                req.onsuccess = () => resolve(req.result || 0);
                req.onerror = () => resolve(0);
            } catch { resolve(0); }
        });
        if (total <= max) return;
        let toDelete = total - target;
        await new Promise((resolve) => {
            try {
                const tx = this.db.transaction(storeName, 'readwrite');
                tx.oncomplete = resolve;
                tx.onabort = () => resolve();
                const req = tx.objectStore(storeName).index(indexName).openCursor(); // ascending = oldest first
                req.onsuccess = (e) => {
                    const cursor = e.target.result;
                    if (!cursor || toDelete <= 0) return; // let tx.oncomplete resolve
                    cursor.delete();
                    toDelete--;
                    cursor.continue();
                };
                req.onerror = () => resolve();
            } catch { resolve(); }
        });
    }

    async deleteMessage(uuid) {
        this._delete('messages', uuid);
    }

    async getMessages(conversationUuid) {
        const tx = this.db.transaction('messages', 'readonly');
        const store = tx.objectStore('messages');
        const index = store.index('conversation');
        const request = index.getAll(conversationUuid);
        return new Promise((resolve, reject) => {
            request.onsuccess = () => {
                const results = request.result || [];
                for (const msg of results) {
                    if (msg.imageData === '_blob_') delete msg.imageData;
                    if (msg.mediaData === '_blob_') delete msg.mediaData;
                    delete msg.mediaBlobUrl;
                }
                results.sort((a, b) => a.timestamp - b.timestamp);
                resolve(results);
            };
            request.onerror = () => reject(request.error);
        });
    }

    /**
     * Returns the highest message timestamp stored locally per conversation,
     * as { [convUuid]: { msgTs: number } } — the shape the phone's
     * buildDeltaJson parses (optJSONObject(uuid).optLong("msgTs")). Flat
     * numbers are silently ignored there, degrading every warm delta into
     * an uncapped cold sync. Used by delta sync to tell the phone what we
     * already have.
     */
    async getLastKnownTimestamps() {
        if (!this.db) return {};
        const result = {};
        try {
            const tx = this.db.transaction('messages', 'readonly');
            const store = tx.objectStore('messages');
            const request = store.openCursor();
            await new Promise((resolve, reject) => {
                request.onsuccess = (e) => {
                    const cursor = e.target.result;
                    if (!cursor) return resolve();
                    const m = cursor.value;
                    const c = m.conversation;
                    const ts = m.timestamp || 0;
                    if (c && (!result[c] || ts > result[c].msgTs)) result[c] = { msgTs: ts };
                    cursor.continue();
                };
                request.onerror = () => reject(request.error);
            });
        } catch {}
        return result;
    }

    async storeConversations(conversations) {
        const tx = this.db.transaction('conversations', 'readwrite');
        const store = tx.objectStore('conversations');
        for (const conv of conversations) {
            store.put(conv);
        }
        return new Promise((resolve, reject) => {
            tx.oncomplete = resolve;
            tx.onerror = () => reject(tx.error);
        });
    }

    /**
     * Authoritative replace: clear the conversation cache and write the given
     * full list. Used for the full conversation payload so chats the phone no
     * longer returns (e.g. a disabled account's, deleted chats) are pruned —
     * a plain put-only store left them to flash back on the next cold paint.
     */
    async replaceConversations(conversations) {
        if (!this.db) return;
        const tx = this.db.transaction('conversations', 'readwrite');
        const store = tx.objectStore('conversations');
        store.clear();
        for (const conv of (conversations || [])) {
            store.put(conv);
        }
        return new Promise((resolve) => {
            tx.oncomplete = resolve;
            tx.onerror = () => resolve();
        });
    }

    async getConversations() {
        const tx = this.db.transaction('conversations', 'readonly');
        const store = tx.objectStore('conversations');
        const request = store.getAll();
        return new Promise((resolve, reject) => {
            request.onsuccess = () => resolve(request.result || []);
            request.onerror = () => reject(request.error);
        });
    }

    /**
     * Persist the per-account enable/online state (authoritative replace) so a
     * reload already knows which accounts are disabled — letting the cached
     * chat-list paint hide their chats before the phone's fresh list arrives.
     */
    async storeAccountStatuses(statuses) {
        if (!this.db) return;
        const tx = this.db.transaction('accountStatuses', 'readwrite');
        const store = tx.objectStore('accountStatuses');
        store.clear();
        for (const [account, s] of Object.entries(statuses || {})) {
            store.put({
                account,
                online: !!s.online,
                status: s.status,
                enabled: s.enabled !== false,
            });
        }
        return new Promise((resolve) => {
            tx.oncomplete = resolve;
            tx.onerror = () => resolve();
        });
    }

    async getAccountStatuses() {
        if (!this.db) return {};
        const tx = this.db.transaction('accountStatuses', 'readonly');
        const store = tx.objectStore('accountStatuses');
        const request = store.getAll();
        return new Promise((resolve) => {
            request.onsuccess = () => {
                const map = {};
                for (const r of (request.result || [])) {
                    map[r.account] = { online: r.online, status: r.status, enabled: r.enabled };
                }
                resolve(map);
            };
            request.onerror = () => resolve({});
        });
    }

    /**
     * The new-chat / invite roster (contacts + bookmarked groups), stored as a
     * single record so a refresh replaces the whole set (removed contacts
     * disappear) and reads are one get. Lets the pickers open instantly from
     * disk after a hard reload, before the reconnect prefetch lands.
     */
    async storeContacts(contacts, groups, digest) {
        if (!this.db) return;
        try {
            const tx = this.db.transaction('contacts', 'readwrite');
            tx.objectStore('contacts').put({
                key: 'data',
                contacts: contacts || [],
                groups: groups || [],
                // Roster digest from the phone — sent back with fetchContacts
                // so an unchanged roster costs one tiny frame (304).
                digest: digest || null,
                savedAt: Date.now(),
            });
            return new Promise((resolve, reject) => {
                tx.oncomplete = resolve;
                tx.onerror = () => reject(tx.error);
            });
        } catch { /* ignore */ }
    }

    async getContacts() {
        return this._get('contacts', 'data');
    }

    async storeStories(stories, myStory, fingerprint) {
        if (!this.db) return;
        try {
            const tx = this.db.transaction('stories', 'readwrite');
            const store = tx.objectStore('stories');
            store.put({
                key: 'data', stories: stories || [], myStory: myStory || null,
                // Phone-side fingerprint — sent back with syncStories so an
                // unchanged story set costs one tiny frame (304).
                fingerprint: fingerprint || null,
                savedAt: Date.now(),
            });
            return new Promise((resolve, reject) => {
                tx.oncomplete = resolve;
                tx.onerror = () => reject(tx.error);
            });
        } catch {}
    }

    async getStories() {
        if (!this.db) return null;
        try {
            const tx = this.db.transaction('stories', 'readonly');
            const request = tx.objectStore('stories').get('data');
            return new Promise((resolve) => {
                request.onsuccess = () => {
                    const result = request.result;
                    if (!result) { resolve(null); return; }
                    // Stories expire after 24h
                    if (Date.now() - result.savedAt > 24 * 60 * 60 * 1000) {
                        this.clearStories();
                        resolve(null);
                        return;
                    }
                    resolve(result);
                };
                request.onerror = () => resolve(null);
            });
        } catch { return null; }
    }

    // ---- single-record store helpers (shared boilerplate) ----

    /** Fire-and-forget put of one record into a store (no completion wait). */
    _put(storeName, record) {
        if (!this.db) return;
        try {
            const tx = this.db.transaction(storeName, 'readwrite');
            tx.objectStore(storeName).put(record);
            // Fire-and-forget, but still surface quota exhaustion so the media/
            // avatar caches trigger a prune instead of silently going read-only.
            tx.onerror = () => this._onWriteError(tx.error);
        } catch {}
    }

    /** Get one record by key; resolves the raw record, or null on miss/error. */
    _get(storeName, key) {
        if (!this.db) return Promise.resolve(null);
        try {
            const tx = this.db.transaction(storeName, 'readonly');
            const req = tx.objectStore(storeName).get(key);
            return new Promise((resolve) => {
                req.onsuccess = () => resolve(req.result ?? null);
                req.onerror = () => resolve(null);
            });
        } catch { return Promise.resolve(null); }
    }

    /** Fire-and-forget delete of one key from a store. */
    _delete(storeName, key) {
        if (!this.db) return;
        try {
            const tx = this.db.transaction(storeName, 'readwrite');
            tx.objectStore(storeName).delete(key);
        } catch {}
    }

    async storeMedia(messageId, blob, mimeType) {
        this._put('media', { messageId, blob, mimeType, savedAt: Date.now() });
    }

    /** Persist an avatar blob keyed by its content hash. */
    async storeAvatar(hash, blob) {
        if (!hash || !blob) return;
        this._put('avatars', { hash, blob });
    }

    /** Retrieve a cached avatar blob by hash, or null. */
    async getAvatar(hash) {
        if (!hash) return null;
        const rec = await this._get('avatars', hash);
        return rec?.blob || null;
    }

    async getMedia(messageId) {
        return this._get('media', messageId);
    }

    async deleteMedia(messageId) {
        this._delete('media', messageId);
    }

    async storeStoryMedia(url, blob) {
        this._put('storyMedia', { url, blob, savedAt: Date.now() });
    }

    async getStoryMedia(url) {
        const rec = await this._get('storyMedia', url);
        if (!rec) return null;
        // Expire after 24h
        if (Date.now() - rec.savedAt > 24 * 60 * 60 * 1000) return null;
        return rec.blob;
    }

    async clear() {
        if (!this.db) return;
        try {
            const storeNames = [...this.db.objectStoreNames];
            const tx = this.db.transaction(storeNames, 'readwrite');
            for (const name of storeNames) {
                tx.objectStore(name).clear();
            }
        } catch {}
    }

    async deleteStoryMedia(url) {
        if (!url) return;
        this._delete('storyMedia', url);
    }

    async clearStories() {
        if (!this.db) return;
        try {
            const tx = this.db.transaction(['stories', 'storyMedia'], 'readwrite');
            tx.objectStore('stories').clear();
            tx.objectStore('storyMedia').clear();
        } catch {}
    }

    /** Deletes only the MESSAGES of a conversation (phone-side "clear
     *  history") — the conversation row survives, unlike clearConversation
     *  (used when the chat itself is deleted). */
    async clearConversationMessages(conversationUuid) {
        if (!this.db) return;
        return new Promise((resolve) => {
            try {
                const tx = this.db.transaction('messages', 'readwrite');
                tx.oncomplete = () => resolve();
                tx.onabort = () => resolve();
                tx.onerror = () => resolve();
                const msgStore = tx.objectStore('messages');
                const index = msgStore.index('conversation');
                const request = index.getAllKeys(conversationUuid);
                request.onsuccess = () => {
                    for (const key of (request.result || [])) msgStore.delete(key);
                };
            } catch {
                resolve();
            }
        });
    }

    async clearConversation(conversationUuid) {
        if (!this.db) return;
        return new Promise((resolve) => {
            try {
                const tx = this.db.transaction(['messages', 'conversations'], 'readwrite');
                tx.oncomplete = () => resolve();
                tx.onabort = () => resolve();
                tx.onerror = () => resolve();
                const msgStore = tx.objectStore('messages');
                const index = msgStore.index('conversation');
                const request = index.getAllKeys(conversationUuid);
                request.onsuccess = () => {
                    for (const key of (request.result || [])) {
                        msgStore.delete(key);
                    }
                };
                tx.objectStore('conversations').delete(conversationUuid);
            } catch {
                resolve();
            }
        });
    }

    async wipeAll() {
        // Clear every object store on the LIVE connection FIRST. deleteDatabase
        // alone is not enough: if any other connection still holds the DB open
        // (a racing re-pair's cache.open(), a second tab), the delete is
        // silently 'blocked' and skipped — which is exactly how a signed-out
        // browser kept the previous account's cached messages/media. An in-place
        // clear() is never blocked, so the user's data is gone regardless of
        // whether the delete below actually runs.
        if (this.db) {
            try {
                const names = Array.from(this.db.objectStoreNames);
                if (names.length) {
                    const tx = this.db.transaction(names, 'readwrite');
                    for (const n of names) {
                        try { tx.objectStore(n).clear(); } catch {}
                    }
                    await new Promise((resolve) => {
                        tx.oncomplete = resolve;
                        tx.onerror = resolve;
                        tx.onabort = resolve;
                    });
                }
            } catch { /* fall through to delete */ }
            try { this.db.close(); } catch {}
            this.db = null;
        }
        // Then drop the database file outright (best-effort — the data is
        // already gone above, so a blocked delete is no longer a data leak).
        return new Promise((resolve) => {
            const request = indexedDB.deleteDatabase(DB_NAME);
            request.onsuccess = () => resolve();
            request.onerror = () => resolve();
            request.onblocked = () => resolve();
        });
    }
}
