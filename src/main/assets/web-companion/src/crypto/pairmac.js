// HMAC-SHA256 over the per-QR pairSecret to bind the phone's `paired`
// envelope to that specific QR. The relay only sees the JSON envelope,
// not the secret (the secret lives in the QR and is scanned directly into
// the phone), so a relay that tries to swap phoneKey can't forge the tag.
//
// Requires a secure context (crypto.subtle is unavailable on plain HTTP).
// That's fine — the same is true of the WS path; relay deployments are
// always behind TLS.

import { base64ToBytes } from './pairing.js';

export const PAIR_SECRET_BYTES = 32;

/**
 * @param {Uint8Array} pairSecret      32-byte secret from the QR
 * @param {Uint8Array} phoneKeyBytes   raw 32-byte phone X25519 pubkey
 * @param {string}     macBase64       tag from the `paired` envelope
 * @returns {Promise<boolean>}         true iff the tag verifies
 */
export async function verifyPairMac(pairSecret, phoneKeyBytes, macBase64) {
    if (!macBase64 || !pairSecret || !phoneKeyBytes) return false;
    try {
        const key = await crypto.subtle.importKey(
            'raw', pairSecret,
            { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
        const expected = new Uint8Array(
            await crypto.subtle.sign('HMAC', key, phoneKeyBytes));
        const got = base64ToBytes(macBase64);
        if (got.length !== expected.length) return false;
        let diff = 0;
        for (let i = 0; i < expected.length; i++) diff |= expected[i] ^ got[i];
        return diff === 0;
    } catch (e) {
        console.error('mac verify failed', e);
        return false;
    }
}
