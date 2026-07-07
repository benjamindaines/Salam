export function avatarDataUrl(b64) {
    const mime = b64 && b64.startsWith('iVBOR') ? 'image/png' : 'image/jpeg';
    return `data:${mime};base64,${b64}`;
}

export function wrapAvatarWithPresenceDot(avatar, isOnline, isGroup, presence) {
    const wrap = document.createElement('div');
    wrap.className = 'avatar-wrap';
    wrap.appendChild(avatar);
    const state = (presence || (isOnline ? 'ONLINE' : 'OFFLINE')).toString().toUpperCase();
    const cls = { CHAT: 'online', ONLINE: 'online', AWAY: 'away', XA: 'xa', DND: 'dnd' }[state];
    if (cls && !isGroup) {
        const dot = document.createElement('span');
        dot.className = 'presence-dot ' + cls;
        wrap.appendChild(dot);
    }
    return wrap;
}

export function base64ToBlobUrl(base64, mimeType) {
    const bytes = Uint8Array.from(atob(base64), c => c.charCodeAt(0));
    const blob = new Blob([bytes], { type: mimeType });
    return URL.createObjectURL(blob);
}

/**
 * Create a circular progress indicator element.
 * @param {boolean} indeterminate - If true, shows spinning animation without percentage
 * @param {string} [size] - 'small' for inline use, default for overlay
 * @returns {{ el: HTMLElement, setProgress: (pct: number) => void }}
 */
export function createCircularProgress(indeterminate = true, size = '') {
    const r = 15; // radius
    const c = 2 * Math.PI * r; // circumference ~94.25

    const el = document.createElement('div');
    el.className = 'circular-progress' + (indeterminate ? ' indeterminate' : '') + (size ? ' ' + size : '');
    el.innerHTML =
        `<svg viewBox="0 0 36 36">` +
        `<circle class="progress-bg" cx="18" cy="18" r="${r}"/>` +
        `<circle class="progress-fill" cx="18" cy="18" r="${r}" ` +
        `stroke-dasharray="${c}" stroke-dashoffset="${c}"/>` +
        `</svg>` +
        `<span class="progress-text"></span>`;

    const fill = el.querySelector('.progress-fill');
    const text = el.querySelector('.progress-text');

    function setProgress(pct) {
        const clamped = Math.max(0, Math.min(100, pct));
        el.classList.remove('indeterminate');
        fill.style.strokeDashoffset = c - (c * clamped / 100);
        // Only show percentage text on large progress circles
        if (!size) text.textContent = Math.round(clamped) + '%';
    }

    return { el, setProgress };
}

/**
 * Returns the display label for a media message.
 *
 * Single source of truth: Android computes this via UIHelper.getFileDescriptionString
 * and ships it on every media message as `msg.fileType`. We just consume it
 * here so web and Android labels can never drift.
 *
 * Accepts either a message object (preferred) or a raw mime string. When a
 * message is passed, its `fileType` (Android-supplied) wins. Falls back to
 * the raw mime string, then to 'file' — matching Android's own fallback chain.
 */
export function fileDescription(msgOrMime) {
    if (!msgOrMime) return 'file';
    if (typeof msgOrMime === 'string') return msgOrMime;
    // Prefer Android's authoritative fileType; when it's absent (optimistic
    // upload bubble pre-sync) derive the same label from the mime instead of
    // showing the raw "application/vnd.android.package-archive".
    return msgOrMime.fileType || _fileTypeFromMime(msgOrMime.mimeType);
}

// Mime sets mirror MediaAdapter.java + MimeUtils.WORD_DOCUMENT_MIMES so the
// web companion's per-file icon stays in lock-step with what Android shows
// in MediaBrowserActivity / message bubbles.
const _ARCHIVE_MIMES = new Set([
    'application/x-7z-compressed',
    'application/zip',
    'application/rar',
    'application/x-gtar',
    'application/x-tar',
    'application/gzip',
    'application/x-gzip',
    'application/x-bzip2',
    'application/x-xz',
]);

// Filename-extension → MIME, for the common cases browsers report as an empty
// File.type (notably .tar.gz / .tgz). Kept in lock-step with Android MimeUtils
// so an inferred type matches what the phone stores (no flicker on echo).
const _EXT_TO_MIME = {
    gz: 'application/gzip',
    tgz: 'application/x-gtar',
    gtar: 'application/x-gtar',
    taz: 'application/x-gtar',
    tar: 'application/x-tar',
    ustar: 'application/x-ustar',
    bz2: 'application/x-bzip2',
    xz: 'application/x-xz',
    zip: 'application/zip',
    '7z': 'application/x-7z-compressed',
    rar: 'application/rar',
};

/** Best-effort MIME from a filename extension — used only when the browser
 *  gives an empty File.type (e.g. for .tar.gz). Returns null if unknown. */
export function guessMimeFromFilename(filename) {
    if (!filename) return null;
    const m = filename.toLowerCase().match(/\.([a-z0-9]+)$/);
    return m ? (_EXT_TO_MIME[m[1]] || null) : null;
}
const _WORD_DOCUMENT_MIMES = [
    'application/vnd.oasis.opendocument.text',
    'application/msword',
    'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
];
const _DOCUMENT_MIMES = new Set([
    'application/pdf',
    'text/x-tex',
    'text/plain',
    ..._WORD_DOCUMENT_MIMES,
]);
const _SPREADSHEET_MIMES = new Set([
    'text/comma-separated-values',
    'application/vnd.ms-excel',
    'application/vnd.stardivision.calc',
    'application/vnd.oasis.opendocument.spreadsheet',
    'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
]);
const _SLIDESHOW_MIMES = new Set([
    'application/vnd.ms-powerpoint',
    'application/vnd.stardivision.impress',
    'application/vnd.oasis.opendocument.presentation',
    'application/vnd.openxmlformats-officedocument.presentationml.presentation',
    'application/vnd.openxmlformats-officedocument.presentationml.slideshow',
]);
const _CODE_MIMES = new Set(['text/html', 'text/xml']);
const _PCAP_MIMES = new Set(['application/x-pcapng', 'application/vnd.tcpdump.pcap']);
const _BACKUP_MIME = 'application/vnd.conversations.backup';
const _AMBIGUOUS_CONTAINER_FORMATS = new Set(['application/ogg', 'video/3gpp', 'video/3gpp2']);

// Mirror of Android's UIHelper.getFileDescriptionString — used only as the
// FALLBACK when a message has no Android-supplied `fileType` yet (an optimistic
// upload bubble before the real message syncs). Strings match res/values/
// strings.xml exactly so the label doesn't visibly change ("rename") on sync,
// and like Android it returns the raw mime for genuinely unknown types.
function _fileTypeFromMime(mime) {
    if (!mime) return 'file';
    if (_AMBIGUOUS_CONTAINER_FORMATS.has(mime)) return 'multimedia file';
    if (mime === 'audio/x-m4b') return 'Audiobook';
    if (mime.startsWith('audio/')) return 'audio';
    if (mime.startsWith('video/')) return 'video';
    if (mime === 'image/gif') return 'GIF';
    if (mime === 'image/svg+xml') return 'vector graphic';
    if (mime.startsWith('image/')) return 'image';
    if (mime.includes('pdf')) return 'PDF document';
    if (_WORD_DOCUMENT_MIMES.includes(mime)) return 'Word document';
    if (mime === 'application/vnd.android.package-archive') return 'Android App';
    if (_ARCHIVE_MIMES.has(mime)) return 'archive';
    if (mime === _BACKUP_MIME) return 'Conversations backup';
    if (mime.includes('vcard')) return 'Contact';
    if (mime === 'text/x-vcalendar' || mime === 'text/calendar') return 'Event';
    if (mime === 'application/epub+zip' || mime === 'application/vnd.amazon.mobi8-ebook') return 'e-book';
    if (mime === 'application/gpx+xml') return 'GPX track';
    if (mime === 'text/plain') return 'Plain text document';
    if (mime === 'application/vnd.apple.pkpass') return 'Mobile ticket';
    return mime;
}

// Each entry mirrors the corresponding ic_*_48dp vector drawable in
// res/drawable. Two icons (mobile_ticket, table) come from Material Symbols 3
// and use a 960×960 viewBox; the rest are the classic 24×24 Material set.
const _ICON_PATHS = {
    image: { vb: '0 0 24 24', d: 'M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z' },
    movie: { vb: '0 0 24 24', d: 'M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4h-4z' },
    headphones: { vb: '0 0 24 24', d: 'M12,3c-4.97,0 -9,4.03 -9,9v7c0,1.1 0.9,2 2,2h4v-8H5v-1c0,-3.87 3.13,-7 7,-7s7,3.13 7,7v1h-4v8h4c1.1,0 2,-0.9 2,-2v-7C21,7.03 16.97,3 12,3z' },
    description: { vb: '0 0 24 24', d: 'M14,2L6,2c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2L18,22c1.1,0 2,-0.9 2,-2L20,8l-6,-6zM16,18L8,18v-2h8v2zM16,14L8,14v-2h8v2zM13,9L13,3.5L18.5,9L13,9z' },
    help_center: { vb: '0 0 24 24', d: 'M19,3H5C3.9,3 3,3.9 3,5v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5C21,3.9 20.1,3 19,3zM12.01,18c-0.7,0 -1.26,-0.56 -1.26,-1.26c0,-0.71 0.56,-1.25 1.26,-1.25c0.71,0 1.25,0.54 1.25,1.25C13.25,17.43 12.72,18 12.01,18zM15.02,10.6c-0.76,1.11 -1.48,1.46 -1.87,2.17c-0.16,0.29 -0.22,0.48 -0.22,1.41h-1.82c0,-0.49 -0.08,-1.29 0.31,-1.98c0.49,-0.87 1.42,-1.39 1.96,-2.16c0.57,-0.81 0.25,-2.33 -1.37,-2.33c-1.06,0 -1.58,0.8 -1.8,1.48L8.56,8.49C9.01,7.15 10.22,6 11.99,6c1.48,0 2.49,0.67 3.01,1.52C15.44,8.24 15.7,9.59 15.02,10.6z' },
    play_lesson: { vb: '0 0 24 24', d: [
        'M18,11c0.34,0 0.67,0.03 1,0.08V4c0,-1.1 -0.9,-2 -2,-2H5C3.9,2 3,2.9 3,4v16c0,1.1 0.9,2 2,2h7.26C11.47,20.87 11,19.49 11,18C11,14.13 14.13,11 18,11zM7,11V4h5v7L9.5,9.5L7,11z',
        'M18,13c-2.76,0 -5,2.24 -5,5s2.24,5 5,5s5,-2.24 5,-5S20.76,13 18,13zM16.75,20.5v-5l4,2.5L16.75,20.5z',
    ] },
    event: { vb: '0 0 24 24', d: 'M17,12h-5v5h5v-5zM16,1v2L8,3L8,1L6,1v2L5,3c-1.11,0 -1.99,0.9 -1.99,2L3,19c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2L21,5c0,-1.1 -0.9,-2 -2,-2h-1L18,1h-2zM19,19L5,19L5,8h14v11z' },
    person: { vb: '0 0 24 24', d: 'M12,12c2.21,0 4,-1.79 4,-4s-1.79,-4 -4,-4 -4,1.79 -4,4 1.79,4 4,4zM12,14c-2.67,0 -8,1.34 -8,4v2h16v-2c0,-2.66 -5.33,-4 -8,-4z' },
    adb: { vb: '0 0 24 24', d: 'M5,16c0,3.87 3.13,7 7,7s7,-3.13 7,-7v-4L5,12v4zM16.12,4.37l2.1,-2.1 -0.82,-0.83 -2.3,2.31C14.16,3.28 13.12,3 12,3s-2.16,0.28 -3.09,0.75L6.6,1.44l-0.82,0.83 2.1,2.1C6.14,5.64 5,7.68 5,10v1h14v-1c0,-2.32 -1.14,-4.36 -2.88,-5.63zM9,9c-0.55,0 -1,-0.45 -1,-1s0.45,-1 1,-1 1,0.45 1,1 -0.45,1 -1,1zM15,9c-0.55,0 -1,-0.45 -1,-1s0.45,-1 1,-1 1,0.45 1,1 -0.45,1 -1,1z' },
    mobile_ticket: { vb: '0 0 960 960', d: 'M480,680Q497,680 508.5,668.5Q520,657 520,640Q520,623 508.5,611.5Q497,600 480,600Q463,600 451.5,611.5Q440,623 440,640Q440,657 451.5,668.5Q463,680 480,680ZM480,520Q497,520 508.5,508.5Q520,497 520,480Q520,463 508.5,451.5Q497,440 480,440Q463,440 451.5,451.5Q440,463 440,480Q440,497 451.5,508.5Q463,520 480,520ZM480,360Q497,360 508.5,348.5Q520,337 520,320Q520,303 508.5,291.5Q497,280 480,280Q463,280 451.5,291.5Q440,303 440,320Q440,337 451.5,348.5Q463,360 480,360ZM800,800L160,800Q127,800 103.5,776.5Q80,753 80,720L80,560Q113,560 136.5,536.5Q160,513 160,480Q160,447 136.5,423.5Q113,400 80,400L80,240Q80,207 103.5,183.5Q127,160 160,160L800,160Q833,160 856.5,183.5Q880,207 880,240L880,400Q847,400 823.5,423.5Q800,447 800,480Q800,513 823.5,536.5Q847,560 880,560L880,720Q880,753 856.5,776.5Q833,800 800,800Z' },
    archive: { vb: '0 0 24 24', d: 'M20.54,5.23l-1.39,-1.68C18.88,3.21 18.47,3 18,3H6c-0.47,0 -0.88,0.21 -1.16,0.55L3.46,5.23C3.17,5.57 3,6.02 3,6.5V19c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V6.5c0,-0.48 -0.17,-0.93 -0.46,-1.27zM12,17.5L6.5,12H10v-2h4v2h3.5L12,17.5zM5.12,5l0.81,-1h12l0.94,1H5.12z' },
    book: { vb: '0 0 24 24', d: 'M18,2H6c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM6,4h5v8l-2.5,-1.5L6,12V4z' },
    backup: { vb: '0 0 24 24', d: 'M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14c0,3.31 2.69,6 6,6h13c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96zM14,13v4h-4v-4H7l5,-5 5,5h-3z' },
    table: { vb: '0 0 960 960', d: 'M200,840Q167,840 143.5,816.5Q120,793 120,760L120,200Q120,167 143.5,143.5Q167,120 200,120L760,120Q793,120 816.5,143.5Q840,167 840,200L840,760Q840,793 816.5,816.5Q793,840 760,840L200,840ZM440,600L200,600L200,760Q200,760 200,760Q200,760 200,760L440,760L440,600ZM520,600L520,760L760,760Q760,760 760,760Q760,760 760,760L760,600L520,600ZM440,520L440,360L200,360L200,520L440,520ZM520,520L760,520L760,360L520,360L520,520ZM200,280L760,280L760,200Q760,200 760,200Q760,200 760,200L200,200Q200,200 200,200Q200,200 200,200L200,280Z' },
    slideshow: { vb: '0 0 24 24', d: 'M10,8v8l5,-4 -5,-4zM19,3L5,3c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2L21,5c0,-1.1 -0.9,-2 -2,-2zM19,19L5,19L5,5h14v14z' },
    tour: { vb: '0 0 24 24', d: 'M21,4L7,4L7,2L5,2v20h2v-8h14l-2,-5 2,-5zM15,9c0,1.1 -0.9,2 -2,2s-2,-0.9 -2,-2 0.9,-2 2,-2 2,0.9 2,2z' },
    code: { vb: '0 0 24 24', d: 'M9.4,16.6L4.8,12l4.6,-4.6L8,6l-6,6 6,6 1.4,-1.4zM14.6,16.6l4.6,-4.6 -4.6,-4.6L16,6l6,6 -6,6 -1.4,-1.4z' },
    email: { vb: '0 0 24 24', d: 'M20,4L4,4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2L22,6c0,-1.1 -0.9,-2 -2,-2zM20,8l-8,5 -8,-5L4,6l8,5 8,-5v2z' },
    lan: { vb: '0 0 24 24', d: 'M13,22h8v-7h-3v-4h-5V9h3V2H8v7h3v2H6v4H3v7h8v-7H8v-2h8v2h-3V22zM10,7V4h4v3H10zM9,17v3H5v-3H9zM19,17v3h-4v-3H19z' },
};

function _pickIconKey(mime) {
    if (!mime) return 'help_center';
    if (mime === 'audio/x-m4b') return 'play_lesson';
    if (mime.startsWith('audio/')) return 'headphones';
    if (mime === 'text/calendar' || mime === 'text/x-vcalendar') return 'event';
    if (mime === 'text/x-vcard') return 'person';
    if (mime === 'application/vnd.android.package-archive') return 'adb';
    if (mime === 'application/vnd.apple.pkpass') return 'mobile_ticket';
    if (_ARCHIVE_MIMES.has(mime)) return 'archive';
    if (mime === 'application/epub+zip' || mime === 'application/vnd.amazon.mobi8-ebook') return 'book';
    if (mime === _BACKUP_MIME) return 'backup';
    if (_DOCUMENT_MIMES.has(mime)) return 'description';
    if (_SPREADSHEET_MIMES.has(mime)) return 'table';
    if (_SLIDESHOW_MIMES.has(mime)) return 'slideshow';
    if (mime === 'application/gpx+xml') return 'tour';
    if (mime.startsWith('image/')) return 'image';
    if (mime.startsWith('video/')) return 'movie';
    if (_CODE_MIMES.has(mime)) return 'code';
    if (mime === 'message/rfc822') return 'email';
    if (_PCAP_MIMES.has(mime)) return 'lan';
    return 'help_center';
}

/**
 * Returns an <svg> string for the file-type icon, mirroring the per-mime
 * choice MediaAdapter.getImageDrawable makes on Android. Keeping the two in
 * lock-step matters because the same file should render with the same icon
 * across the Android UI and the web companion (drop-confirm dialog,
 * attachment placeholders, etc.).
 *
 * Output size is always 18×18; the per-icon viewBox handles the coordinate
 * space (Material Symbols 3 entries use 960×960, classic ones use 24×24).
 */
export function downloadIconSvg(mimeType) {
    const icon = _ICON_PATHS[_pickIconKey(mimeType)] || _ICON_PATHS.help_center;
    const d = icon.d;
    const paths = Array.isArray(d)
            ? d.map(p => `<path d="${p}"/>`).join('')
            : `<path d="${d}"/>`;
    return `<svg width="18" height="18" viewBox="${icon.vb}" fill="currentColor">${paths}</svg>`;
}

// MIME types view-once supports — mirrors the Android EditorSupport
// allowlist (the photo/video editor hosts the toggle there, so unsupported
// formats — GIF, SVG, mkv, avi … — can't be view-once on either platform).
const _VIEW_ONCE_MIMES = new Set([
    'image/jpeg', 'image/jpg', 'image/png', 'image/webp',
    'image/heif', 'image/heic', 'image/bmp', 'image/x-ms-bmp',
    'video/mp4', 'video/3gpp', 'video/3gpp2', 'video/quicktime', 'video/webm',
]);
export function canViewOnceMedia(mimeType) {
    return !!mimeType && _VIEW_ONCE_MIMES.has(mimeType.toLowerCase());
}

// Filled ring-with-"1" view-once glyph — exact paths from the Android
// ic_view_once_24dp drawable so both platforms read identically.
export function viewOnceIconSvg(size = 24) {
    return `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="currentColor">`
        + '<path fill-rule="evenodd" clip-rule="evenodd" d="M12,2C6.48,2 2,6.48 2,12C2,17.52 '
        + '6.48,22 12,22C17.52,22 22,17.52 22,12C22,6.48 17.52,2 12,2ZM12,4C16.42,4 20,7.58 '
        + '20,12C20,16.42 16.42,20 12,20C7.58,20 4,16.42 4,12C4,7.58 7.58,4 12,4Z"></path>'
        + '<path d="M13.1,7.2L13.1,16.8L11.3,16.8L11.3,9.2L9.6,9.7L9.6,8.2L12.9,7.2Z"></path></svg>';
}

const _probeVideo = document.createElement('video');
export function isBrowserPlayableVideo(mimeType, url) {
    const video = _probeVideo;
    // If MIME type is known and specific (not generic), trust it
    if (mimeType && mimeType !== 'application/octet-stream') {
        try {
            const result = video.canPlayType(mimeType);
            return result === 'probably' || result === 'maybe';
        } catch {}
        return false;
    }
    // MIME unknown or generic — fall back to extension check
    if (url) {
        try {
            const path = url.split('|')[0].split('#')[0].split('?')[0];
            const ext = path.split('.').pop().toLowerCase();
            const extMime = { mp4: 'video/mp4', webm: 'video/webm', ogg: 'video/ogg',
                              ogv: 'video/ogg', m4v: 'video/mp4' }[ext];
            if (extMime) {
                const result = video.canPlayType(extMime);
                return result === 'probably' || result === 'maybe';
            }
        } catch {}
    }
    return false;
}

export function formatFileSize(bytes) {
    if (!bytes || bytes <= 0) return null;
    if (bytes < 1024) return bytes + ' B';
    if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
    if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
    return (bytes / (1024 * 1024 * 1024)).toFixed(1) + ' GB';
}

export function extractFilename(body) {
    try {
        const url = (body || '').split('|')[0].trim();
        if (url.startsWith('http') || url.startsWith('aesgcm')) {
            const urlPath = new URL(url.replace('aesgcm://', 'https://')).pathname;
            return decodeURIComponent(urlPath.split('/').pop()) || 'file';
        }
    } catch {}
    return 'file';
}
