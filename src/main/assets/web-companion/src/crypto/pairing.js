/**
 * X25519 key exchange using tweetnacl only (no crypto.subtle needed).
 * Works on plain HTTP (non-secure contexts).
 */

export function generateKeyPair() {
    const nacl = window.nacl;
    if (!nacl) throw new Error('tweetnacl not loaded');
    const keyPair = nacl.box.keyPair();
    return {
        privateKey: keyPair.secretKey,
        publicKey: keyPair.publicKey
    };
}

export function deriveSessionKey(privateKey, phonePublicKeyBytes) {
    const nacl = window.nacl;
    if (!nacl) throw new Error('tweetnacl not loaded');
    // nacl.box.before does X25519 + HSalsa20 → 32-byte shared key
    return nacl.box.before(phonePublicKeyBytes, privateKey);
}

export function base64ToBytes(base64) {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
        bytes[i] = binary.charCodeAt(i);
    }
    return bytes;
}

export function bytesToBase64(bytes) {
    let binary = '';
    for (const byte of bytes) {
        binary += String.fromCharCode(byte);
    }
    return btoa(binary);
}
