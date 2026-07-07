/**
 * Symmetric encryption using tweetnacl secretbox (XSalsa20-Poly1305).
 * No crypto.subtle needed — works on plain HTTP.
 */

import { base64ToBytes, bytesToBase64 } from './pairing.js';

export function encrypt(plaintext, key) {
    const nacl = window.nacl;
    const nonce = nacl.randomBytes(24);
    const msgBytes = typeof plaintext === 'string'
        ? new TextEncoder().encode(plaintext)
        : plaintext;
    const box = nacl.secretbox(msgBytes, nonce, key);
    return {
        nonce: bytesToBase64(nonce),
        box: bytesToBase64(box)
    };
}

export function decrypt(nonceBase64, boxBase64, key) {
    const nacl = window.nacl;
    const nonce = base64ToBytes(nonceBase64);
    const box = base64ToBytes(boxBase64);
    const plaintext = nacl.secretbox.open(box, nonce, key);
    if (!plaintext) throw new Error('Decryption failed');
    return JSON.parse(new TextDecoder().decode(plaintext));
}

/**
 * Open a binary secretbox in place — caller hands us already-byte nonce
 * and ciphertext (no base64 hop). Returns plaintext bytes, or null on
 * failure. Used by the chunked-media binary-frame path so chunk bytes
 * never have to round-trip through base64 + JSON + TextDecoder.
 */
export function decryptBinary(nonceBytes, boxBytes, key) {
    const nacl = window.nacl;
    return nacl.secretbox.open(boxBytes, nonceBytes, key);
}

// Decompression-bomb cap. Legit compressed responses (delta / conv-list /
// history / roster) are far under this; it bounds a corrupt or malicious frame,
// enforced incrementally in the reader loop so the bomb never fully materializes.
const MAX_INFLATED_BYTES = 32 * 1024 * 1024;

/**
 * True when this browser can inflate compressed response frames. Gates the
 * capability advertised to the phone — if false, the phone never compresses.
 */
export function inflateSupported() {
    return typeof DecompressionStream !== 'undefined';
}

/**
 * Decrypt a COMPRESSED response frame: secretbox.open -> inflate -> JSON.parse.
 * Inflate uses DecompressionStream('deflate') (zlib / RFC1950), which pairs
 * byte-for-byte with the phone's Deflater(nowrap=false). Async, but only ever
 * called on the awaited reqId-response path (never the live-push path), so it
 * cannot reorder pushes. Throws on decrypt/inflate failure or if the inflated
 * size exceeds the bomb cap.
 */
export async function decryptInflate(nonceBase64, boxBase64, key, maxBytes = MAX_INFLATED_BYTES) {
    const nacl = window.nacl;
    const compressed = nacl.secretbox.open(base64ToBytes(boxBase64), base64ToBytes(nonceBase64), key);
    if (!compressed) throw new Error('Decryption failed');
    const ds = new DecompressionStream('deflate');
    const writer = ds.writable.getWriter();
    // Do NOT await the writer (awaiting write before reading can deadlock). Swallow
    // its rejection so a corrupt stream produces only the single reader error,
    // not a spurious unhandled-rejection.
    writer.write(compressed).catch(() => {});
    writer.close().catch(() => {});
    const reader = ds.readable.getReader();
    const chunks = [];
    let total = 0;
    for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        total += value.byteLength;
        if (total > maxBytes) {
            try { await reader.cancel(); } catch {}
            throw new Error('Inflated payload exceeds cap');
        }
        chunks.push(value);
    }
    const out = new Uint8Array(total);
    let off = 0;
    for (const c of chunks) { out.set(c, off); off += c.byteLength; }
    return JSON.parse(new TextDecoder().decode(out));
}

/**
 * Inflate + JSON.parse ALREADY-DECRYPTED deflate bytes (zlib / RFC1950). Sibling
 * of decryptInflate for the binary t:'j' frame path, where decryptBinary has
 * already run the secretbox so we only have the deflate payload bytes (no base64,
 * no secretbox). Async (DecompressionStream); only ever called on the z binary
 * frame, which is reqId-gated (always a response, never a push), so it cannot
 * reorder pushes. Throws on inflate failure or if the inflated size exceeds the
 * bomb cap.
 */
export async function inflateBytes(compressed, maxBytes = MAX_INFLATED_BYTES) {
    const ds = new DecompressionStream('deflate');
    const writer = ds.writable.getWriter();
    // Same non-await + swallow discipline as decryptInflate (avoid deadlock /
    // spurious unhandled-rejection on a corrupt stream).
    writer.write(compressed).catch(() => {});
    writer.close().catch(() => {});
    const reader = ds.readable.getReader();
    const chunks = [];
    let total = 0;
    for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        total += value.byteLength;
        if (total > maxBytes) {
            try { await reader.cancel(); } catch {}
            throw new Error('Inflated payload exceeds cap');
        }
        chunks.push(value);
    }
    const out = new Uint8Array(total);
    let off = 0;
    for (const c of chunks) { out.set(c, off); off += c.byteLength; }
    return JSON.parse(new TextDecoder().decode(out));
}

