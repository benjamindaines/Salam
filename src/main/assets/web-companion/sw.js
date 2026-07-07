// Hybrid service worker: cache-first for immutable versioned (?v=N) assets,
// network-first for the unversioned entry points (index.html, sw.js, manifest)
// so a new build is picked up promptly.
//
// Scope is explicit: ONLY the static app bundle (HTML/CSS/JS, fonts, icons,
// emoji catalog) is cacheable. Anything that could carry user content —
// /media/, /avatar/, the WS, anything we don't recognise — is fetched
// network-only so it never lands on disk via the Cache API. `_cleanup()`
// still wipes whatever's here, but this way an unattended tab that gets
// closed without an explicit logout doesn't leak decrypted media bytes
// into the browser profile.
// Cache name carries the WEB_COMPANION_VERSION declared in index.html.
// Bumping it (whenever any web-companion asset changes) auto-invalidates
// the SW cache — old entries are purged in `activate` below alongside the
// ?v= query strings in index.html. Self-contained: independent of the
// Android versionCode so relay-mode deployments behave consistently.
const CACHE_NAME = 'companion-v364';

// Same-origin paths that make up the static bundle. Matched against the
// pathname only — anything outside this set is network-only.
const STATIC_PATH_RE =
    /^\/(?:|index\.html|sw\.js|manifest\.json|emoji_catalog\.json|version\.json|favicon\.ico|lib\/|src\/|styles\/|images\/|sounds\/)/;

self.addEventListener('install', () => {
    self.skipWaiting();
});

// Let the page force a waiting SW to take over on "tap to refresh".
self.addEventListener('message', (e) => {
    if (e.data && e.data.type === 'skipWaiting') self.skipWaiting();
});

// Voice-request notifications (shown via registration.showNotification so they
// can carry Approve/Decline action buttons). The websocket lives in the page,
// so relay the chosen action back to a client window which performs it.
self.addEventListener('notificationclick', (event) => {
    const data = (event.notification && event.notification.data) || {};
    if (data.type !== 'voiceRequest') return;
    event.notification.close();
    const action = event.action || 'open'; // '' (body tap) -> open the chat
    event.waitUntil((async () => {
        const all = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
        const msg = {
            type: 'voiceRequestNotification',
            action,
            conversation: data.conversation,
            nick: data.nick,
        };
        if (all.length > 0) {
            const client = all[0];
            try { await client.focus(); } catch (e) {}
            client.postMessage(msg);
        } else if (self.clients.openWindow) {
            // No live page to act on approve/decline — open the app so the
            // moderator can handle it in-chat.
            await self.clients.openWindow('./');
        }
    })());
});

self.addEventListener('activate', event => {
    event.waitUntil(
        caches.keys().then(keys =>
            Promise.all(keys.filter(k => k !== CACHE_NAME).map(k => caches.delete(k)))
        ).then(() => self.clients.claim())
    );
});

function isCacheable(request) {
    if (request.method !== 'GET') return false;
    let url;
    try { url = new URL(request.url); } catch { return false; }
    if (url.origin !== self.location.origin) return false;
    return STATIC_PATH_RE.test(url.pathname);
}

// Store a successful full response into the versioned cache (best-effort).
function mirror(req, response) {
    if (response.ok && response.type === 'basic') {
        const clone = response.clone();
        caches.open(CACHE_NAME).then(cache => cache.put(req, clone)).catch(() => {});
    }
    return response;
}
const offline = req =>
    caches.match(req).then(cached =>
        cached || new Response('', { status: 504, statusText: 'Offline' }));

self.addEventListener('fetch', event => {
    const req = event.request;
    if (!isCacheable(req)) {
        // User-data and non-bundle requests: network-only, never stored.
        // Includes /media/, /avatar/, WS upgrades (which never reach this
        // handler), and any future endpoint we haven't allowlisted yet.
        return;  // default browser handling, no cache.put
    }
    let url;
    try { url = new URL(req.url); } catch { url = null; }
    // Versioned assets (?v=N) are IMMUTABLE: the ?v= busts on every bump, and
    // activate() purges the old CACHE_NAME wholesale. Serve them cache-first so
    // warm loads and installed-PWA relaunches skip the network entirely — the
    // 908 KB app.js is the big win (previously re-fetched + re-parsed every
    // load under the old network-first strategy). Fetch + cache on a miss.
    if (url && url.searchParams.has('v')) {
        event.respondWith(
            caches.match(req).then(cached =>
                cached || fetch(req).then(r => mirror(req, r)).catch(() => offline(req)))
        );
        return;
    }
    // Non-versioned entry points (index.html, sw.js, manifest, unversioned
    // submodules): network-first so a new build / ?v= is picked up promptly;
    // the cached copy is the offline fallback.
    event.respondWith(
        fetch(req).then(r => mirror(req, r)).catch(() => offline(req))
    );
});
