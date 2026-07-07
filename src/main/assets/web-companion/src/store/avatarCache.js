/**
 * AvatarCache — content-addressed avatar store.
 *
 * The phone sends `memberAvatarHashes: {nick → sha1}` instead of inlining
 * 20-200 base64-encoded member avatars on every chat open. This cache
 * lazily fetches each avatar once via HTTP /avatar/{hash}, persists it
 * to IndexedDB, and hands back blob URLs for rendering.
 *
 * Same hash from the same phone = identical bytes, so cache hits are
 * effectively permanent.
 */

export class AvatarCache {
    /**
     * @param {object} db — MessageCache instance with get/put on an 'avatars' store
     * @param {function(string):Promise<Blob|null>} fetcher — fetches raw bytes by hash
     * @param {function(string[]):Promise<Object<string,Blob>>=} batchFetcher
     *   Optional batch fetcher used by {@link prefetch}. Returns a map of
     *   hash → Blob for every hash the upstream had cached. Used to collapse
     *   the N-WS-roundtrip fan-out on group-chat open into a single request.
     */
    constructor(db, fetcher, batchFetcher) {
        this._db = db;
        this._fetcher = fetcher;
        this._batchFetcher = batchFetcher || null;
        this._blobUrls = new Map();    // hash → blob URL
        this._pending = new Map();     // hash → Promise<string|null> (de-dup in-flight fetches)
        this._listeners = new Set();   // notified when a new avatar becomes available
    }

    /** Returns the blob URL for a hash if available in memory, else null. */
    getSync(hash) {
        if (!hash) return null;
        return this._blobUrls.get(hash) || null;
    }

    /**
     * Drop every cached avatar from memory and revoke its object URL. Called on
     * sign-out so no decrypted avatar bytes survive the session teardown (the
     * on-disk copies are removed separately by MessageCache.wipeAll).
     */
    clear() {
        for (const url of this._blobUrls.values()) {
            try { URL.revokeObjectURL(url); } catch {}
        }
        this._blobUrls.clear();
        this._pending.clear();
    }

    /**
     * Resolves an avatar URL. First checks memory, then IndexedDB, then
     * fetches via the network. Returns null on failure.
     */
    async get(hash) {
        if (!hash) return null;
        const cached = this._blobUrls.get(hash);
        if (cached) return cached;
        if (this._pending.has(hash)) return this._pending.get(hash);
        const promise = this._load(hash).finally(() => this._pending.delete(hash));
        this._pending.set(hash, promise);
        return promise;
    }

    async _load(hash) {
        // IndexedDB
        try {
            const blob = await this._db.getAvatar(hash);
            if (blob) return this._publishBlob(hash, blob);
        } catch (e) {}
        // Network
        try {
            const blob = await this._fetcher(hash);
            if (!blob) { return null; }
            try { await this._db.storeAvatar(hash, blob); } catch {}
            return this._publishBlob(hash, blob);
        } catch (e) {
            return null;
        }
    }

    /** Subscribe to avatar-ready notifications. Called with (hash, url). */
    onAvatarReady(handler) {
        this._listeners.add(handler);
        return () => this._listeners.delete(handler);
    }

    _notify(hash, url) {
        for (const h of this._listeners) {
            try { h(hash, url); } catch (e) {}
        }
    }

    /**
     * Mint an object URL for a freshly-loaded avatar blob (once per hash),
     * remember it, notify listeners, and return the URL.
     *
     * We deliberately NEVER revoke an avatar URL during a live session. Avatars
     * render as CSS `background: url(blob:…)` on long-lived DOM nodes (conv-list
     * rows, message-sender avatars, header) with no <img>/onerror self-heal, so
     * revoking a URL a node still references throws "may not load data from
     * blob:" the next time the browser re-rasterizes that node (tab-return,
     * chat-switch) and blanks the avatar. Content-addressing keeps the map
     * bounded in practice — one few-KB thumbnail per distinct hash — and
     * clear() frees everything on sign-out. The leading reuse-check makes
     * minting idempotent per hash, so a _batchPrefetch/get race can't
     * double-mint and orphan a URL.
     */
    _publishBlob(hash, blob) {
        const existing = this._blobUrls.get(hash);
        if (existing) return existing;
        const url = URL.createObjectURL(blob);
        this._blobUrls.set(hash, url);
        this._notify(hash, url);
        return url;
    }

    /** Kick off fetches for a batch of hashes (no waiting). */
    prefetch(hashes) {
        if (!hashes) return;
        const candidates = [];
        for (const hash of hashes) {
            if (!hash || this._blobUrls.has(hash) || this._pending.has(hash)) continue;
            candidates.push(hash);
        }
        if (candidates.length === 0) return;
        if (!this._batchFetcher || candidates.length < 2) {
            // Single-shot fallback — also used for length<2 since the
            // batching overhead isn't worth one extra hop.
            for (const hash of candidates) this.get(hash);
            return;
        }
        this._batchPrefetch(candidates);
    }

    async _batchPrefetch(hashes) {
        // Promise that resolves once the batch lands. Used so concurrent
        // .get(hash) calls dedup onto this batch instead of firing their
        // own single-shot fetches.
        let resolveBatch;
        const batchReady = new Promise(r => { resolveBatch = r; });
        for (const hash of hashes) {
            this._pending.set(hash, batchReady.then(m => m[hash] || null));
        }
        // IndexedDB hits first — keep them out of the WS batch. Reads run
        // in parallel; the loop just awaits all to settle before issuing
        // the network call for the remaining misses. IndexedDB hits land
        // in batchResult too so any concurrent .get(hash) waiter resolves
        // to the URL instead of null.
        const misses = [];
        const batchResult = {};
        await Promise.all(hashes.map(async hash => {
            try {
                const blob = await this._db.getAvatar(hash);
                if (blob) {
                    batchResult[hash] = this._publishBlob(hash, blob);
                    return;
                }
            } catch {}
            misses.push(hash);
        }));
        if (misses.length > 0) {
            try {
                const blobs = await this._batchFetcher(misses);
                for (const hash of misses) {
                    const blob = blobs && blobs[hash];
                    if (!blob) continue;
                    try { await this._db.storeAvatar(hash, blob); } catch {}
                    batchResult[hash] = this._publishBlob(hash, blob);
                }
            } catch {}
        }
        // Resolve waiters then clear _pending entries (resolved entries
        // would otherwise shadow the now-populated _blobUrls).
        resolveBatch(batchResult);
        for (const hash of hashes) this._pending.delete(hash);
    }
}
