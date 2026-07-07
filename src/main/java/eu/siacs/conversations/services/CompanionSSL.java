package eu.siacs.conversations.services;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Date;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocketFactory;

public class CompanionSSL {

    private static final String TAG = "CompanionSSL";
    private static final String KEYSTORE_FILE = "companion_ssl.bks";
    private static final char[] KEYSTORE_PASS = "companion".toCharArray();

    private static SSLContext sslContext;
    private static Context appContext;

    public static void init(final Context context) {
        appContext = context.getApplicationContext();
    }

    public static synchronized SSLContext getSSLContext() {
        if (sslContext != null) return sslContext;
        try {
            KeyStore ks = loadKeyStore();
            if (ks == null) {
                ks = generateAndSave();
            }
            if (ks == null) return null;

            final KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, KEYSTORE_PASS);

            sslContext = SSLContext.getInstance("TLS");
            sslContext.init(kmf.getKeyManagers(), null, new SecureRandom());
            Log.d(TAG, "SSL context ready (persistent certificate)");
        } catch (final Exception e) {
            Log.e(TAG, "Failed to create SSL context", e);
        }
        return sslContext;
    }

    public static SSLServerSocketFactory getServerSocketFactory() {
        final SSLContext ctx = getSSLContext();
        return ctx != null ? ctx.getServerSocketFactory() : null;
    }

    /**
     * Returns a 32-byte key derived from the SSL private key.
     * Used to encrypt QR code data so only this server can decrypt it.
     */
    public static byte[] getQrEncryptionKey() {
        try {
            final KeyStore ks = loadKeyStore();
            if (ks == null) return null;
            final java.security.PrivateKey privateKey =
                    (java.security.PrivateKey) ks.getKey("companion", KEYSTORE_PASS);
            if (privateKey == null) return null;
            final java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return digest.digest(privateKey.getEncoded());
        } catch (final Exception e) {
            Log.e(TAG, "Failed to derive QR encryption key", e);
            return null;
        }
    }

    /**
     * Delete the stored certificate and force regeneration on next use.
     */
    public static synchronized void regenerate() {
        if (appContext == null) return;
        final File file = new File(appContext.getFilesDir(), KEYSTORE_FILE);
        if (file.exists()) {
            file.delete();
            Log.d(TAG, "Deleted stored certificate");
        }
        sslContext = null;
    }

    private static KeyStore loadKeyStore() {
        if (appContext == null) return null;
        final File file = new File(appContext.getFilesDir(), KEYSTORE_FILE);
        if (!file.exists()) return null;
        try (final FileInputStream fis = new FileInputStream(file)) {
            final KeyStore ks = KeyStore.getInstance("BKS");
            ks.load(fis, KEYSTORE_PASS);
            // Check if cert is still valid
            final X509Certificate cert = (X509Certificate) ks.getCertificate("companion");
            if (cert != null) {
                cert.checkValidity();
                Log.d(TAG, "Loaded stored certificate (expires " + cert.getNotAfter() + ")");
                return ks;
            }
        } catch (final java.security.cert.CertificateExpiredException e) {
            Log.w(TAG, "Stored certificate expired, regenerating");
            file.delete();
        } catch (final Exception e) {
            Log.w(TAG, "Failed to load stored certificate, regenerating", e);
            file.delete();
        }
        return null;
    }

    private static KeyStore generateAndSave() {
        try {
            final KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
            keyGen.initialize(2048, new SecureRandom());
            final KeyPair keyPair = keyGen.generateKeyPair();

            final long now = System.currentTimeMillis();
            final org.bouncycastle.asn1.x500.X500Name issuer =
                    new org.bouncycastle.asn1.x500.X500Name("CN=Salam Companion");

            final org.bouncycastle.cert.X509v3CertificateBuilder certBuilder =
                    new org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(
                            issuer, BigInteger.valueOf(now),
                            new Date(now), new Date(now + 10L * 365 * 86400000),
                            issuer, keyPair.getPublic());

            final org.bouncycastle.operator.ContentSigner signer =
                    new org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256WithRSA")
                            .build(keyPair.getPrivate());

            final X509Certificate cert =
                    new org.bouncycastle.cert.jcajce.JcaX509CertificateConverter()
                            .getCertificate(certBuilder.build(signer));

            final KeyStore ks = KeyStore.getInstance("BKS");
            ks.load(null, null);
            ks.setKeyEntry("companion", keyPair.getPrivate(), KEYSTORE_PASS,
                    new X509Certificate[]{cert});

            // Save to file
            if (appContext != null) {
                final File file = new File(appContext.getFilesDir(), KEYSTORE_FILE);
                try (final FileOutputStream fos = new FileOutputStream(file)) {
                    ks.store(fos, KEYSTORE_PASS);
                    Log.d(TAG, "Certificate generated and saved (valid 10 years)");
                }
            }

            return ks;
        } catch (final Exception e) {
            Log.e(TAG, "Failed to generate certificate", e);
            return null;
        }
    }
}
