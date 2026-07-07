/*
 * Off-main-thread File -> base64 encoder for attachment uploads.
 *
 * The previous main-thread path (FileReader.readAsDataURL) base64-encodes the
 * whole file synchronously and froze the UI for ~1-2s on large files. Here it
 * runs in a Worker so the UI thread stays responsive: the file is read in
 * 3 MB-aligned chunks (a multiple of 3 bytes, so each chunk's base64 has no
 * mid-stream '=' padding and the pieces concatenate cleanly), with progress
 * and the final string posted back.
 *
 * Classic (non-module) worker — uses only FileReaderSync / btoa, both available
 * in the Worker global scope.
 */
self.onmessage = (e) => {
    const data = e.data || {};
    if (data.type !== 'encode' || !data.file) return;
    const file = data.file;
    try {
        const size = file.size || 0;
        if (size === 0) {
            self.postMessage({ type: 'done', base64: '' });
            return;
        }
        const reader = new FileReaderSync();
        // Multiple of 3 → every chunk except the last is padding-free, so the
        // per-chunk base64 strings can be concatenated as-is.
        const CHUNK = 3 * 1024 * 1024;
        let offset = 0;
        let base64 = '';
        while (offset < size) {
            const end = Math.min(offset + CHUNK, size);
            const buf = reader.readAsArrayBuffer(file.slice(offset, end));
            base64 += bytesToBase64(new Uint8Array(buf));
            offset = end;
            self.postMessage({ type: 'progress', loaded: offset, total: size });
        }
        self.postMessage({ type: 'done', base64 });
    } catch (err) {
        self.postMessage({ type: 'error', message: String((err && err.message) || err) });
    }
};

// Uint8Array -> base64, in 32 KB sub-blocks so String.fromCharCode.apply
// never blows the argument-count stack limit on large chunks.
function bytesToBase64(bytes) {
    let binary = '';
    const SUB = 0x8000;
    for (let i = 0; i < bytes.length; i += SUB) {
        binary += String.fromCharCode.apply(null, bytes.subarray(i, i + SUB));
    }
    return btoa(binary);
}
