package eu.siacs.conversations.crypto;

import org.bouncycastle.crypto.engines.XSalsa20Engine;
import org.bouncycastle.crypto.macs.Poly1305;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * NaCl-compatible crypto using BouncyCastle primitives.
 * Compatible with tweetnacl-js nacl.box.before() + nacl.secretbox().
 */
public class NaClCrypto {

    private static final int NONCE_SIZE = 24;
    private static final int MAC_SIZE = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Matches nacl.box.before(theirPublicKey, myPrivateKey).
     * Computes HSalsa20(zeros, X25519_shared_secret).
     * Uses BouncyCastle's XSalsa20Engine which does HSalsa20 internally.
     */
    public static byte[] boxBefore(byte[] sharedSecret) {
        // XSalsa20Engine internally computes HSalsa20(first_16_nonce_bytes, key)
        // to derive a subkey. We use a zero nonce and extract the subkey
        // by generating 32 bytes of keystream (XOR with zeros = keystream).
        // But the subkey is what nacl.box.before returns, which is
        // HSalsa20(zeros_16, sharedSecret).
        //
        // To get the same result, we use XSalsa20 with a 24-byte zero nonce.
        // The engine does HSalsa20(nonce[0:16], key) → subkey,
        // then Salsa20(nonce[16:24], subkey) → keystream.
        // We can't extract the subkey directly, but the keystream depends on it.
        //
        // Instead, replicate nacl.box.before by using HSalsa20 directly.
        // BouncyCastle's XSalsa20Engine does this in setKey, but doesn't expose it.
        // We'll compute it by running XSalsa20 and comparing, but that's wrong.
        //
        // The correct approach: implement HSalsa20 using the Salsa20 core.
        return hsalsa20(new byte[16], sharedSecret);
    }

    /**
     * Matches nacl.secretbox(msg, nonce, key).
     * Returns MAC (16 bytes) + ciphertext.
     */
    public static byte[] secretbox(byte[] msg, byte[] nonce, byte[] key) {
        // Use BouncyCastle XSalsa20 for encryption
        XSalsa20Engine engine = new XSalsa20Engine();
        engine.init(true, new ParametersWithIV(new KeyParameter(key), nonce));

        // Generate Poly1305 key from first 32 bytes of keystream
        byte[] polyKey = new byte[32];
        byte[] zeros32 = new byte[32];
        engine.processBytes(zeros32, 0, 32, polyKey, 0);

        // Encrypt message (stream continues from byte 32)
        byte[] ciphertext = new byte[msg.length];
        engine.processBytes(msg, 0, msg.length, ciphertext, 0);

        // Compute Poly1305 MAC
        byte[] mac = computePoly1305(ciphertext, polyKey);

        // Output: MAC + ciphertext
        byte[] result = new byte[MAC_SIZE + ciphertext.length];
        System.arraycopy(mac, 0, result, 0, MAC_SIZE);
        System.arraycopy(ciphertext, 0, result, MAC_SIZE, ciphertext.length);
        return result;
    }

    /**
     * Matches nacl.secretbox.open(box, nonce, key).
     * Input: MAC (16 bytes) + ciphertext.
     */
    public static byte[] secretboxOpen(byte[] box, byte[] nonce, byte[] key) {
        if (box.length < MAC_SIZE) return null;

        byte[] mac = Arrays.copyOf(box, MAC_SIZE);
        byte[] ciphertext = Arrays.copyOfRange(box, MAC_SIZE, box.length);

        // Use BouncyCastle XSalsa20
        XSalsa20Engine engine = new XSalsa20Engine();
        engine.init(false, new ParametersWithIV(new KeyParameter(key), nonce));

        // Generate Poly1305 key from first 32 bytes of keystream
        byte[] polyKey = new byte[32];
        byte[] zeros32 = new byte[32];
        engine.processBytes(zeros32, 0, 32, polyKey, 0);

        // Verify MAC
        byte[] computedMac = computePoly1305(ciphertext, polyKey);
        if (!constantTimeEquals(mac, computedMac)) return null;

        // Decrypt (stream continues from byte 32)
        byte[] plaintext = new byte[ciphertext.length];
        engine.processBytes(ciphertext, 0, ciphertext.length, plaintext, 0);
        return plaintext;
    }

    public static byte[] randomNonce() {
        byte[] nonce = new byte[NONCE_SIZE];
        RANDOM.nextBytes(nonce);
        return nonce;
    }

    // ===== HSalsa20 =====

    private static final int[] SIGMA = {
            0x61707865, 0x3320646e, 0x79622d32, 0x6b206574
    };

    /**
     * HSalsa20: derives a 32-byte subkey from a 16-byte nonce and 32-byte key.
     * Used by nacl.box.before to derive the shared key.
     */
    private static byte[] hsalsa20(byte[] nonce, byte[] key) {
        int[] x = new int[16];
        x[0] = SIGMA[0];
        x[1] = le32(key, 0);
        x[2] = le32(key, 4);
        x[3] = le32(key, 8);
        x[4] = le32(key, 12);
        x[5] = SIGMA[1];
        x[6] = le32(nonce, 0);
        x[7] = le32(nonce, 4);
        x[8] = le32(nonce, 8);
        x[9] = le32(nonce, 12);
        x[10] = SIGMA[2];
        x[11] = le32(key, 16);
        x[12] = le32(key, 20);
        x[13] = le32(key, 24);
        x[14] = le32(key, 28);
        x[15] = SIGMA[3];

        for (int i = 20; i > 0; i -= 2) {
            x[ 4] ^= rotl32(x[ 0] + x[12], 7);
            x[ 8] ^= rotl32(x[ 4] + x[ 0], 9);
            x[12] ^= rotl32(x[ 8] + x[ 4], 13);
            x[ 0] ^= rotl32(x[12] + x[ 8], 18);
            x[ 9] ^= rotl32(x[ 5] + x[ 1], 7);
            x[13] ^= rotl32(x[ 9] + x[ 5], 9);
            x[ 1] ^= rotl32(x[13] + x[ 9], 13);
            x[ 5] ^= rotl32(x[ 1] + x[13], 18);
            x[14] ^= rotl32(x[10] + x[ 6], 7);
            x[ 2] ^= rotl32(x[14] + x[10], 9);
            x[ 6] ^= rotl32(x[ 2] + x[14], 13);
            x[10] ^= rotl32(x[ 6] + x[ 2], 18);
            x[ 3] ^= rotl32(x[15] + x[11], 7);
            x[ 7] ^= rotl32(x[ 3] + x[15], 9);
            x[11] ^= rotl32(x[ 7] + x[ 3], 13);
            x[15] ^= rotl32(x[11] + x[ 7], 18);
            x[ 1] ^= rotl32(x[ 0] + x[ 3], 7);
            x[ 2] ^= rotl32(x[ 1] + x[ 0], 9);
            x[ 3] ^= rotl32(x[ 2] + x[ 1], 13);
            x[ 0] ^= rotl32(x[ 3] + x[ 2], 18);
            x[ 6] ^= rotl32(x[ 5] + x[ 4], 7);
            x[ 7] ^= rotl32(x[ 6] + x[ 5], 9);
            x[ 4] ^= rotl32(x[ 7] + x[ 6], 13);
            x[ 5] ^= rotl32(x[ 4] + x[ 7], 18);
            x[11] ^= rotl32(x[10] + x[ 9], 7);
            x[ 8] ^= rotl32(x[11] + x[10], 9);
            x[ 9] ^= rotl32(x[ 8] + x[11], 13);
            x[10] ^= rotl32(x[ 9] + x[ 8], 18);
            x[12] ^= rotl32(x[15] + x[14], 7);
            x[13] ^= rotl32(x[12] + x[15], 9);
            x[14] ^= rotl32(x[13] + x[12], 13);
            x[15] ^= rotl32(x[14] + x[13], 18);
        }

        byte[] out = new byte[32];
        st32(out, 0, x[0]);
        st32(out, 4, x[5]);
        st32(out, 8, x[10]);
        st32(out, 12, x[15]);
        st32(out, 16, x[6]);
        st32(out, 20, x[7]);
        st32(out, 24, x[8]);
        st32(out, 28, x[9]);
        return out;
    }

    // ===== Poly1305 using BouncyCastle =====

    private static byte[] computePoly1305(byte[] data, byte[] key) {
        Poly1305 poly = new Poly1305();
        poly.init(new KeyParameter(key));
        poly.update(data, 0, data.length);
        byte[] mac = new byte[16];
        poly.doFinal(mac, 0);
        return mac;
    }

    // ===== Utilities =====

    private static int rotl32(int v, int c) {
        return (v << c) | (v >>> (32 - c));
    }

    private static int le32(byte[] b, int i) {
        return (b[i] & 0xff) | ((b[i+1] & 0xff) << 8)
                | ((b[i+2] & 0xff) << 16) | ((b[i+3] & 0xff) << 24);
    }

    private static void st32(byte[] b, int i, int v) {
        b[i]   = (byte) v;
        b[i+1] = (byte) (v >>> 8);
        b[i+2] = (byte) (v >>> 16);
        b[i+3] = (byte) (v >>> 24);
    }

    private static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        int d = 0;
        for (int i = 0; i < a.length; i++) d |= a[i] ^ b[i];
        return d == 0;
    }
}
