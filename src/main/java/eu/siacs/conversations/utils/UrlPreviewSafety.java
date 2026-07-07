package eu.siacs.conversations.utils;

import android.net.Uri;
import com.google.common.base.Ascii;
import com.google.common.base.Strings;
import com.google.common.net.InetAddresses;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;

public final class UrlPreviewSafety {

    private UrlPreviewSafety() {}

    /** Synchronous, non-blocking quick check (scheme + host syntax only). Safe
     *  to call on the UI thread. Use {@link #isSafeFetchUrlBlocking(String)}
     *  from a worker thread for the full DNS-based check. */
    public static boolean isSafeFetchUrl(final String url) {
        if (Strings.isNullOrEmpty(url)) return false;
        final Uri parsed;
        try {
            parsed = Uri.parse(url);
        } catch (final Exception e) {
            return false;
        }
        return isSafeFetchUri(parsed);
    }

    public static boolean isSafeFetchUri(final Uri uri) {
        if (uri == null) return false;
        final String scheme = uri.getScheme();
        if (scheme == null) return false;
        final String s = Ascii.toLowerCase(scheme);
        if (!"http".equals(s) && !"https".equals(s)) return false;
        final String host = uri.getHost();
        if (Strings.isNullOrEmpty(host)) return false;
        final String hostLower = host.toLowerCase(Locale.ROOT);
        if (hostLower.equals("localhost")
                || hostLower.endsWith(".localhost")
                || hostLower.endsWith(".local")) {
            return false;
        }
        // Reject literal private/loopback IPs syntactically (no DNS needed).
        if (InetAddresses.isInetAddress(host)
                && !isPublicAddress(InetAddresses.forString(host))) {
            return false;
        }
        return true;
    }

    /** Blocking DNS-based check. MUST be called from a worker thread; will
     *  throw NetworkOnMainThreadException on the UI thread. */
    public static boolean isSafeFetchUrlBlocking(final String url) {
        if (!isSafeFetchUrl(url)) return false;
        final Uri uri = Uri.parse(url);
        final String host = uri.getHost();
        if (Strings.isNullOrEmpty(host)) return false;
        if (InetAddresses.isInetAddress(host)) {
            // Already validated as a literal address by the syntactic check.
            return true;
        }
        try {
            final InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null || addresses.length == 0) return false;
            for (final InetAddress addr : addresses) {
                if (!isPublicAddress(addr)) return false;
            }
        } catch (final UnknownHostException e) {
            return false;
        }
        return true;
    }

    public static boolean isPublicAddress(final InetAddress addr) {
        if (addr == null) return false;
        if (addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()
                || addr.isAnyLocalAddress()) {
            return false;
        }
        if (addr instanceof Inet4Address ip4) {
            final byte[] b = ip4.getAddress();
            final int b0 = b[0] & 0xff;
            final int b1 = b[1] & 0xff;
            // 100.64.0.0/10 — RFC 6598 carrier-grade NAT (treat as private).
            if (b0 == 100 && (b1 & 0xC0) == 64) return false;
            // 169.254.0.0/16 covered by isLinkLocalAddress; 192.168/16, 10/8,
            // 172.16-31/12 covered by isSiteLocalAddress.
            return true;
        }
        if (addr instanceof Inet6Address ip6) {
            final byte[] b = ip6.getAddress();
            // fc00::/7 — Unique Local Addresses (RFC 4193). Java doesn't
            // classify ULAs as "site local" so check explicitly.
            if ((b[0] & 0xfe) == 0xfc) return false;
            // Discard prefix 100::/64 (RFC 6666)
            if (b[0] == 0x01 && b[1] == 0x00) {
                boolean zeroes = true;
                for (int i = 2; i < 8; i++) {
                    if (b[i] != 0) { zeroes = false; break; }
                }
                if (zeroes) return false;
            }
            return true;
        }
        return true;
    }

    /** Best-effort literal-IP check for inputs we never want to fetch. */
    public static boolean isLiteralPrivateIp(final String host) {
        if (Strings.isNullOrEmpty(host) || !InetAddresses.isInetAddress(host)) return false;
        return !isPublicAddress(InetAddresses.forString(host));
    }
}
