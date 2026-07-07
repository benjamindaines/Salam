package eu.siacs.conversations.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.preference.PreferenceManager;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

import java.security.SecureRandom;

/**
 * Long-lived Ed25519 identity keypair for the companion relay flow.
 * Generated once per app install, stored as a 32-byte seed in the default
 * SharedPreferences. The phone signs the relay's challenge nonce with this
 * key on every connect; the relay pins (jid, publicKey) on first connect
 * per sid and refuses mismatches afterward. That gives us TOFU-grade
 * impersonation resistance without requiring the relay to know the user's
 * XMPP account credentials.
 */
public final class CompanionIdentity {

    private static final String PREF_KEY = "companion_identity_seed_b64";

    private static volatile Ed25519PrivateKeyParameters cachedPriv;
    private static volatile Ed25519PublicKeyParameters cachedPub;

    private CompanionIdentity() {}

    public static Ed25519PrivateKeyParameters privateKey(final Context ctx) {
        // Double-checked locking: cachedPriv is volatile, so the fast path
        // skips the monitor entirely once the keypair has been initialised
        // (i.e. on every call but the first).
        Ed25519PrivateKeyParameters local = cachedPriv;
        if (local != null) return local;
        synchronized (CompanionIdentity.class) {
            if (cachedPriv != null) return cachedPriv;
            final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
            final String stored = prefs.getString(PREF_KEY, null);
            byte[] decoded = null;
            if (stored != null) {
                try { decoded = Base64.decode(stored, Base64.NO_WRAP); }
                catch (final Exception ignored) {}
            }
            final byte[] seed;
            if (decoded != null && decoded.length == 32) {
                seed = decoded;
            } else {
                // Missing OR corrupt/wrong-length stored seed: regenerate instead
                // of throwing, which used to permanently brick relay connectivity
                // on one bad SharedPreferences value (re-pair is a mild cost).
                seed = new byte[32];
                new SecureRandom().nextBytes(seed);
                prefs.edit().putString(PREF_KEY, Base64.encodeToString(seed, Base64.NO_WRAP)).apply();
            }
            final Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
            cachedPub = priv.generatePublicKey();
            cachedPriv = priv;
            return priv;
        }
    }

    public static String publicKeyBase64(final Context ctx) {
        // privateKey() populates both cachedPriv and cachedPub atomically
        // inside the synchronized init block, so once we've called it the
        // volatile read of cachedPub is safe.
        if (cachedPub == null) privateKey(ctx);
        return Base64.encodeToString(cachedPub.getEncoded(), Base64.NO_WRAP);
    }

    public static byte[] sign(final Ed25519PrivateKeyParameters priv, final byte[] message) {
        final Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, priv);
        signer.update(message, 0, message.length);
        return signer.generateSignature();
    }
}
