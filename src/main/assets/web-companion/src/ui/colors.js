/**
 * XEP-0392 consistent color generation.
 * Matches Android's XEP0392Helper.java exactly:
 *   SHA-1(name) → first 2 bytes → hue angle → HSLuv(h, 100, 50) → RGB
 */

/**
 * HSLuv to RGB conversion.
 * Minimal port of hsluv.org reference implementation (only the forward path we need).
 */
const m = [
    [3.240969941904521, -1.537383177570093, -0.498610760293],
    [-0.96924363628087, 1.87596750150772, 0.041555057407175],
    [0.055630079696993, -0.20397695888897, 1.056971514242878]
];

function _getBounds(l) {
    const sub1 = ((l + 16) ** 3) / 1560896;
    const sub2 = sub1 > 0.008856 ? sub1 : l / 903.3;
    const bounds = [];
    for (let c = 0; c < 3; c++) {
        const m1 = m[c][0], m2 = m[c][1], m3 = m[c][2];
        for (let t = 0; t < 2; t++) {
            const top1 = (284517 * m1 - 94839 * m3) * sub2;
            const top2 = (838422 * m3 + 769860 * m2 + 731718 * m1) * l * sub2 - 769860 * t * l;
            const bottom = (632260 * m3 - 126452 * m2) * sub2 + 126452 * t;
            bounds.push({ slope: top1 / bottom, intercept: top2 / bottom });
        }
    }
    return bounds;
}

function _maxChromaForLH(l, h) {
    const hrad = h / 360 * Math.PI * 2;
    const bounds = _getBounds(l);
    let min = Infinity;
    for (const bound of bounds) {
        const length = bound.intercept / (Math.sin(hrad) - bound.slope * Math.cos(hrad));
        if (length >= 0) min = Math.min(min, length);
    }
    return min;
}

function _fromLinear(c) {
    return c <= 0.0031308 ? 12.92 * c : 1.055 * (c ** (1 / 2.4)) - 0.055;
}

function _lToY(l) {
    return l <= 8 ? l / 903.3 : ((l + 16) / 116) ** 3;
}

function hsluvToRgb(h, s, l) {
    if (l > 99.9999) return [1, 1, 1];
    if (l < 0.00001) return [0, 0, 0];
    const max = _maxChromaForLH(l, h);
    const c = max / 100 * s;
    const hrad = h / 360 * Math.PI * 2;
    const a = Math.cos(hrad) * c;
    const b = Math.sin(hrad) * c;
    // LUV to XYZ to linear RGB
    const varU = a / (13 * l) + 0.19783000664283;
    const varV = b / (13 * l) + 0.46831999493879;
    const y = _lToY(l);
    const x = 9 * varU * y / (4 * varV);
    const z = (12 - 3 * varU - 20 * varV) * y / (4 * varV);
    return [
        _fromLinear(m[0][0] * x + m[0][1] * y + m[0][2] * z),
        _fromLinear(m[1][0] * x + m[1][1] * y + m[1][2] * z),
        _fromLinear(m[2][0] * x + m[2][1] * y + m[2][2] * z)
    ];
}

/**
 * SHA-1 hash (Web Crypto is async, so we use a sync JS implementation).
 * Minimal SHA-1 for short strings only.
 */
function sha1Bytes(str) {
    const data = new TextEncoder().encode(str);
    let h0 = 0x67452301, h1 = 0xEFCDAB89, h2 = 0x98BADCFE, h3 = 0x10325476, h4 = 0xC3D2E1F0;
    const ml = data.length * 8;
    // Pre-processing: pad to 512-bit blocks
    const padded = new Uint8Array(Math.ceil((data.length + 9) / 64) * 64);
    padded.set(data);
    padded[data.length] = 0x80;
    const view = new DataView(padded.buffer);
    view.setUint32(padded.length - 4, ml);

    for (let offset = 0; offset < padded.length; offset += 64) {
        const w = new Uint32Array(80);
        for (let i = 0; i < 16; i++) w[i] = view.getUint32(offset + i * 4);
        for (let i = 16; i < 80; i++) {
            const t = w[i-3] ^ w[i-8] ^ w[i-14] ^ w[i-16];
            w[i] = (t << 1) | (t >>> 31);
        }
        let a = h0, b = h1, c = h2, d = h3, e = h4;
        for (let i = 0; i < 80; i++) {
            let f, k;
            if (i < 20) { f = (b & c) | (~b & d); k = 0x5A827999; }
            else if (i < 40) { f = b ^ c ^ d; k = 0x6ED9EBA1; }
            else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8F1BBCDC; }
            else { f = b ^ c ^ d; k = 0xCA62C1D6; }
            const temp = (((a << 5) | (a >>> 27)) + f + e + k + w[i]) | 0;
            e = d; d = c; c = (b << 30) | (b >>> 2); b = a; a = temp;
        }
        h0 = (h0 + a) | 0; h1 = (h1 + b) | 0; h2 = (h2 + c) | 0; h3 = (h3 + d) | 0; h4 = (h4 + e) | 0;
    }
    return [(h0 >>> 24) & 0xff, (h0 >>> 16) & 0xff];
}

/**
 * Generate avatar background color matching Android's XEP0392Helper.rgbFromNick().
 * @param {string} name - JID or display name
 * @returns {string} CSS rgb color string
 */
const _avatarColorCache = new Map();

export function avatarColor(name) {
    if (!name) return '#00A884';
    // The color for a given name never changes, but this is called on every
    // conversation-list / message-list re-render (incl. typing indicators) and
    // does a full SHA-1 + HSLuv conversion each time — pure waste on the low-end
    // WebViews this targets. Memoize by name.
    const hit = _avatarColorCache.get(name);
    if (hit !== undefined) return hit;
    const bytes = sha1Bytes(name);
    const angle = (bytes[0] + bytes[1] * 256) / 65536 * 360;
    const [r, g, b] = hsluvToRgb(angle, 100, 50);
    const color = `rgb(${Math.round(r * 255)},${Math.round(g * 255)},${Math.round(b * 255)})`;
    // Guard against unbounded growth from transient/spoofed names.
    if (_avatarColorCache.size > 2000) _avatarColorCache.clear();
    _avatarColorCache.set(name, color);
    return color;
}
