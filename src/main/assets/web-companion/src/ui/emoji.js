/**
 * Emoji picker — loads curated catalog shared with Android picker.
 */

let CATEGORIES = [];
let EMOJI_TAGS = {};
let _catalogPromise = null;

function loadCatalog() {
    if (_catalogPromise) return _catalogPromise;
    _catalogPromise = fetch('emoji_catalog.json')
        .then(r => r.json())
        .then(data => {
            CATEGORIES = data.categories || [];
            EMOJI_TAGS = data.tags || {};
        })
        .catch(e => {
            console.error('Failed to load emoji catalog', e);
        });
    return _catalogPromise;
}

// Preferred skin tone — persisted in localStorage
let _preferredSkinTone = localStorage.getItem('emoji-skin-tone') || null;

export function setPreferredSkinTone(tone) {
    _preferredSkinTone = tone;
    if (tone) {
        localStorage.setItem('emoji-skin-tone', tone);
    } else {
        localStorage.removeItem('emoji-skin-tone');
    }
}

// Apply preferred skin tone to an emoji (if it supports it)
export function applySkinTone(emoji) {
    if (!_preferredSkinTone) return emoji;
    const base = stripSkinTone(emoji);
    if (!SKIN_TONE_BASE.has(base)) return emoji;
    const codePoints = [...base];
    if (codePoints.length === 0) return emoji;
    // Emit base + tone only — trailing FE0F from the base is dropped because
    // the skin tone modifier itself implies emoji presentation.
    return codePoints[0] + _preferredSkinTone;
}

// Skin tone modifiers (Fitzpatrick scale)
export const SKIN_TONES = [
    '\u{1F3FB}', // light
    '\u{1F3FC}', // medium-light
    '\u{1F3FD}', // medium
    '\u{1F3FE}', // medium-dark
    '\u{1F3FF}', // dark
];

// Emojis that support skin tone modifiers
const SKIN_TONE_BASE = new Set([
    '👋','🤚','🖐️','✋','🖖','🫱','🫲','🫳','🫴','🫷','🫸','👌','🤌','🤏','✌️','🫰','🤙',
    '👈','👉','👆','👇','☝️','🫵','👍','👎','✊','👊','🤛','🤜','👏','🫶',
    '👐','🤲','🤝','✍️','💪',
]);

// Strip existing skin tone modifier from an emoji to get the base
export function stripSkinTone(emoji) {
    return emoji.replace(/[\u{1F3FB}-\u{1F3FF}]/gu, '');
}

// Check if an emoji supports skin tones
export function hasSkinTones(emoji) {
    const base = stripSkinTone(emoji);
    return SKIN_TONE_BASE.has(base);
}

// Generate skin tone variants [base, light, medium-light, medium, medium-dark, dark]
export function getSkinToneVariants(emoji) {
    const base = stripSkinTone(emoji);
    const codePoints = [...base];
    if (codePoints.length === 0) return [emoji];
    const variants = [base]; // default yellow — keep any FE0F for text/emoji presentation
    for (const tone of SKIN_TONES) {
        // Toned variants: base codepoint + tone only; drop trailing FE0F.
        variants.push(codePoints[0] + tone);
    }
    return variants;
}

// Build search index on first use
let _searchIndex = null;
function getSearchIndex() {
    if (_searchIndex) return _searchIndex;
    _searchIndex = [];
    // Number digit aliases so "1" finds 1️⃣ etc.
    const DIGIT_ALIASES = {
        '0️⃣': '0', '1️⃣': '1', '2️⃣': '2', '3️⃣': '3', '4️⃣': '4',
        '5️⃣': '5', '6️⃣': '6', '7️⃣': '7', '8️⃣': '8', '9️⃣': '9', '🔟': '10',
        '#️⃣': '#', '*️⃣': '*'
    };
    // Index tagged emojis
    for (const [emoji, tags] of Object.entries(EMOJI_TAGS)) {
        const extra = DIGIT_ALIASES[emoji] || '';
        _searchIndex.push({ emoji, tags: tags.toLowerCase() + (extra ? ' ' + extra : '') });
    }
    // Index all emojis by category as fallback
    for (const cat of CATEGORIES) {
        for (const emoji of cat.emojis) {
            if (!EMOJI_TAGS[emoji]) {
                _searchIndex.push({ emoji, tags: cat.name.toLowerCase() });
            }
        }
    }
    return _searchIndex;
}

const MAX_RECENTS = 32;
const RECENT_CLOCK_SVG = "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z";
// Drop a trailing FE0F after a skin-tone modifier — earlier builds produced
// this malformed form (base + tone + FE0F) which some fonts render as two
// glyphs instead of one toned emoji.
function canonicalizeEmoji(emoji) {
    return emoji.replace(/([\u{1F3FB}-\u{1F3FF}])\uFE0F/gu, '$1');
}
let _recents = (() => {
    try {
        const raw = localStorage.getItem('emoji-recents');
        if (!raw) return [];
        const arr = JSON.parse(raw);
        if (!Array.isArray(arr)) return [];
        const cleaned = arr.slice(0, MAX_RECENTS).map(canonicalizeEmoji);
        if (cleaned.some((v, i) => v !== arr[i])) {
            try { localStorage.setItem('emoji-recents', JSON.stringify(cleaned)); } catch {}
        }
        return cleaned;
    } catch { return []; }
})();
let _onRecentsChanged = null;
function persistRecents() {
    try { localStorage.setItem('emoji-recents', JSON.stringify(_recents)); } catch {}
}
// Strip only FE0F (variation selector) for recent-list de-duplication.
// Skin-tone modifiers are kept so each toned variant is its own entry.
function normalizeForRecents(e) {
    return e.replace(/\uFE0F/g, '');
}

function addToRecents(emoji) {
    if (!emoji) return false;
    const canonical = canonicalizeEmoji(emoji);
    const key = normalizeForRecents(canonical);
    _recents = [canonical, ..._recents.filter(e => normalizeForRecents(e) !== key)].slice(0, MAX_RECENTS);
    persistRecents();
    if (_onRecentsChanged) _onRecentsChanged(_recents);
    return true;
}

// Picks made during a picker session. Flushed to _recents when the picker
// closes so the Recent section doesn't shift around while the user is still
// composing.
const _pendingPicks = [];
function commitPendingPicks() {
    if (_pendingPicks.length === 0) return;
    // Apply in order so the last pick ends up at the top of recents.
    for (const e of _pendingPicks) addToRecents(e);
    _pendingPicks.length = 0;
}

// Matches emoji presentation characters, optionally with skin tones, variation selectors, and ZWJ sequences
const EMOJI_REGEX = /(\p{Extended_Pictographic}(?:\uFE0F|[\u{1F3FB}-\u{1F3FF}])?(?:\u200D\p{Extended_Pictographic}(?:\uFE0F|[\u{1F3FB}-\u{1F3FF}])?)*)/gu;

export function recordEmojiUsage(text) {
    if (!text) return;
    const matches = text.match(EMOJI_REGEX);
    if (!matches) return;
    // Add in reverse so the first emoji ends up at the top of recents
    for (let i = matches.length - 1; i >= 0; i--) addToRecents(matches[i]);
}

export async function initEmojiPicker(onSelect) {
    const tabsEl = document.getElementById('emoji-tabs');
    const gridEl = document.getElementById('emoji-grid');
    const searchEl = document.getElementById('emoji-search');
    if (!tabsEl || !gridEl) return;

    await loadCatalog();

    // Synthetic "Recent" category prepended to the real ones
    const recentCategory = { name: 'Recent', iconSvg: RECENT_CLOCK_SVG, isRecent: true };
    const displayCategories = [recentCategory, ...CATEGORIES];

    let activeCategory = 1;
    let isSearching = false;
    const categoryHeaders = []; // DOM elements for each category header

    function emitPicked(emoji) {
        // Queue the pick; it only enters Recent when the picker is dismissed
        // (send / close / click-away / Escape). Keeps Recent stable while the
        // user is still composing.
        _pendingPicks.push(emoji);
        onSelect(emoji);
    }

    _onRecentsChanged = () => {};

    function renderTabs() {
        tabsEl.innerHTML = '';
        displayCategories.forEach((cat, i) => {
            const btn = document.createElement('button');
            btn.className = 'emoji-tab' + (i === activeCategory ? ' active' : '');
            btn.innerHTML = `<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="${cat.iconSvg}"/></svg>`;
            btn.title = cat.name;
            btn.addEventListener('click', () => {
                if (isSearching) return;
                activeCategory = i;
                updateTabHighlight();
                if (categoryHeaders[i]) {
                    categoryHeaders[i].scrollIntoView({ behavior: 'smooth', block: 'start' });
                }
            });
            tabsEl.appendChild(btn);
        });
    }

    function updateTabHighlight() {
        const tabs = tabsEl.querySelectorAll('.emoji-tab');
        tabs.forEach((t, i) => t.classList.toggle('active', i === activeCategory));
    }

    // Skin tone popup element
    let skinPopup = document.getElementById('emoji-skin-popup');
    if (!skinPopup) {
        skinPopup = document.createElement('div');
        skinPopup.id = 'emoji-skin-popup';
        skinPopup.className = 'emoji-skin-popup';
        skinPopup.style.display = 'none';
        document.body.appendChild(skinPopup);
        document.addEventListener('click', () => { skinPopup.style.display = 'none'; });
    }

    function showSkinTonePopup(emoji, anchorEl) {
        const variants = getSkinToneVariants(emoji);
        skinPopup.innerHTML = '';
        for (let i = 0; i < variants.length; i++) {
            const v = variants[i];
            const tone = i === 0 ? null : SKIN_TONES[i - 1];
            const btn = document.createElement('button');
            btn.className = 'emoji-pick';
            btn.textContent = v;
            btn.addEventListener('click', (e) => {
                e.stopPropagation();
                skinPopup.style.display = 'none';
                setPreferredSkinTone(tone);
                // Re-render grid to reflect new tone
                buildFullGrid();
                updateQuickReactions();
                emitPicked(v);
            });
            skinPopup.appendChild(btn);
        }
        const rect = anchorEl.getBoundingClientRect();
        skinPopup.style.left = rect.left + 'px';
        skinPopup.style.top = (rect.top - 40) + 'px';
        skinPopup.style.display = 'flex';
    }

    function createEmojiButton(emoji, isRecent = false) {
        // Recents preserve their stored tone; catalog entries adopt the current tone.
        const displayed = isRecent ? emoji : applySkinTone(emoji);
        const btn = document.createElement('button');
        btn.className = 'emoji-pick';
        btn.textContent = displayed;
        btn.addEventListener('click', () => emitPicked(displayed));
        if (hasSkinTones(emoji)) {
            btn.addEventListener('contextmenu', (e) => {
                e.preventDefault();
                showSkinTonePopup(emoji, btn);
            });
        }
        return btn;
    }

    function buildFullGrid() {
        gridEl.innerHTML = '';
        categoryHeaders.length = 0;
        isSearching = false;
        displayCategories.forEach((cat, i) => {
            const header = document.createElement('div');
            header.className = 'emoji-category-header';
            header.textContent = cat.name;
            gridEl.appendChild(header);
            categoryHeaders[i] = header;
            const emojis = i === 0 ? _recents : cat.emojis;
            const isRecentSection = i === 0;
            for (const emoji of emojis) {
                gridEl.appendChild(createEmojiButton(emoji, isRecentSection));
            }
        });
    }

    // Scroll tracking — update active tab as user scrolls
    gridEl.addEventListener('scroll', () => {
        if (isSearching) return;
        const scrollTop = gridEl.scrollTop;
        let current = 0;
        for (let i = categoryHeaders.length - 1; i >= 0; i--) {
            if (categoryHeaders[i] && categoryHeaders[i].offsetTop <= scrollTop + 10) {
                current = i;
                break;
            }
        }
        if (current !== activeCategory) {
            activeCategory = current;
            updateTabHighlight();
        }
    });

    function renderSearchResults(emojis) {
        gridEl.innerHTML = '';
        categoryHeaders.length = 0;
        for (const emoji of emojis) {
            gridEl.appendChild(createEmojiButton(emoji));
        }
    }

    // Search — match against keyword tags
    searchEl?.addEventListener('input', () => {
        const q = searchEl.value.trim().toLowerCase();
        if (!q) {
            isSearching = false;
            buildFullGrid();
            if (categoryHeaders[activeCategory]) {
                categoryHeaders[activeCategory].scrollIntoView({ block: 'start' });
            }
            return;
        }
        isSearching = true;
        const words = q.split(/\s+/);
        const index = getSearchIndex();
        const results = [];
        const seen = new Set();
        for (const entry of index) {
            const matches = words.every(w => entry.tags.includes(w));
            if (matches && !seen.has(entry.emoji)) {
                seen.add(entry.emoji);
                results.push(entry.emoji);
            }
        }
        // Partial match fallback if exact multi-word didn't find enough
        if (results.length < 5) {
            for (const entry of index) {
                const partial = words.some(w => entry.tags.includes(w));
                if (partial && !seen.has(entry.emoji)) {
                    seen.add(entry.emoji);
                    results.push(entry.emoji);
                }
            }
        }
        renderSearchResults(results);
    });

    // Update quick reaction buttons in context menu with preferred skin tone
    function updateQuickReactions() {
        const btns = document.querySelectorAll('.ctx-emoji[data-skin]');
        for (const btn of btns) {
            const base = stripSkinTone(btn.dataset.emoji);
            const toned = applySkinTone(base);
            btn.textContent = toned;
            btn.dataset.emoji = toned;
        }
    }

    renderTabs();
    buildFullGrid();
    // Start on Recent if has recents, else Smileys
    const startIdx = _recents.length > 0 ? 0 : 1;
    if (categoryHeaders[startIdx]) {
        setTimeout(() => categoryHeaders[startIdx].scrollIntoView({ block: 'start' }), 0);
    }
    activeCategory = startIdx;
    updateTabHighlight();
    updateQuickReactions();

    _resetEmojiPicker = () => {
        // Flush any picks made during this session into the Recent list.
        commitPendingPicks();
        buildFullGrid();
        const idx = _recents.length > 0 ? 0 : 1;
        activeCategory = idx;
        updateTabHighlight();
        if (categoryHeaders[idx]) {
            setTimeout(() => categoryHeaders[idx].scrollIntoView({ block: 'start' }), 0);
        }
    };
}

let _resetEmojiPicker = null;
export function resetEmojiPicker() {
    if (_resetEmojiPicker) _resetEmojiPicker();
}
