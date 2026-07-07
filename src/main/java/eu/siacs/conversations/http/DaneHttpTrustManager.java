package eu.siacs.conversations.http;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;

import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.X509TrustManager;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.utils.IP;

import org.minidns.dane.DaneVerifier;

/**
 * Trust manager wrapper that performs an opportunistic DANE/TLSA check
 * before delegating to the standard {@code MemorizingTrustManager} chain.
 *
 * <p>Semantics:
 * <ul>
 *   <li><b>DANE verifies:</b> return immediately. PKIX / system CA / user
 *       accept-dialog flow is skipped — DANE is a strictly stronger trust
 *       signal than PKIX, so a successful TLSA match is enough.</li>
 *   <li><b>DANE rejects (TLSA records exist but cert chain doesn't
 *       match):</b> post a "DANE failed" toast so the user sees what
 *       happened, then fall through to PKIX. The user explicitly enabled
 *       this opportunistic setting; we don't want to break uploads when
 *       PKIX still trusts the cert, but they should know DANE disagreed.</li>
 *   <li><b>No TLSA records / DNSSEC unavailable / network error:</b> fall
 *       through silently. The vast majority of HTTPS endpoints don't
 *       publish TLSA; toasting on every request would be noise.</li>
 * </ul>
 */
public final class DaneHttpTrustManager implements X509TrustManager {

    private static final DaneVerifier DANE = new DaneVerifier();

    @NonNull private final XmppConnectionService service;
    @NonNull private final X509TrustManager delegate;
    @NonNull private final String host;
    private final int port;

    public DaneHttpTrustManager(
            @NonNull final XmppConnectionService service,
            @NonNull final X509TrustManager delegate,
            @NonNull final String host,
            final int port) {
        this.service = service;
        this.delegate = delegate;
        this.host = host;
        this.port = port > 0 ? port : 443;
    }

    @Override
    public void checkClientTrusted(final X509Certificate[] chain, final String authType)
            throws CertificateException {
        delegate.checkClientTrusted(chain, authType);
    }

    @Override
    public void checkServerTrusted(final X509Certificate[] chain, final String authType)
            throws CertificateException {
        if (!IP.matches(host)) {
            try {
                if (DANE.verifyCertificateChain(chain, host, port)) {
                    Log.d(
                            Config.LOGTAG,
                            "HTTP DANE verified for " + host + ":" + port + " — skipping PKIX");
                    return;
                }
                Log.d(
                        Config.LOGTAG,
                        "HTTP DANE no authenticated TLSA for " + host + " — falling back to PKIX");
            } catch (final CertificateException e) {
                Log.d(Config.LOGTAG, "HTTP DANE mismatch for " + host + ": " + e);
                postDaneFailedToast();
            } catch (final Throwable t) {
                Log.d(Config.LOGTAG, "HTTP DANE error for " + host + ": " + t);
            }
        }
        delegate.checkServerTrusted(chain, authType);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return delegate.getAcceptedIssuers();
    }

    private void postDaneFailedToast() {
        new Handler(Looper.getMainLooper())
                .post(
                        () ->
                                Toast.makeText(
                                                service,
                                                service.getString(R.string.dane_failed_for, host),
                                                Toast.LENGTH_LONG)
                                        .show());
    }
}
