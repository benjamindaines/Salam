package eu.siacs.conversations.utils;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.provider.Settings;
import android.util.Log;
import eu.siacs.conversations.Config;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Locale;

public class NetworkManager {

    private final Context context;

    public NetworkManager(final Context context) {
        this.context = context;
    }

    public Hint getHint() {
        final var connectivityManager = context.getSystemService(ConnectivityManager.class);
        if (connectivityManager == null) {
            return Hint.ACTIVE;
        }

        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                final Network activeNetwork = connectivityManager.getActiveNetwork();
                if (activeNetwork == null) {
                    return getNoInternetOrAirplaneMode();
                }
                final NetworkCapabilities capabilities =
                        connectivityManager.getNetworkCapabilities(activeNetwork);
                if (capabilities == null) {
                    return getNoInternetOrAirplaneMode();
                }
                if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    return Hint.NO_INTERNET;
                }
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    if (isAirplaneMode()) {
                        return Hint.AIRPLANE_MODE;
                    }
                }
                return Hint.ACTIVE;
            } else {
                final NetworkInfo networkInfo = connectivityManager.getActiveNetworkInfo();
                if (networkInfo != null
                        && (networkInfo.isConnected()
                                || networkInfo.getType() == ConnectivityManager.TYPE_ETHERNET)) {
                    return Hint.ACTIVE;
                } else {
                    return getNoInternetOrAirplaneMode();
                }
            }
        } catch (final RuntimeException e) {
            Log.d(Config.LOGTAG, "unable to check for internet connection", e);
            return Hint.ACTIVE;
        }
    }

    private boolean isAirplaneMode() {
        return Settings.Global.getInt(
                        context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0)
                != 0;
    }

    private Hint getNoInternetOrAirplaneMode() {
        if (isAirplaneMode()) {
            return Hint.AIRPLANE_MODE;
        } else {
            return Hint.NO_INTERNET;
        }
    }

    public enum Hint {
        ACTIVE,
        NO_INTERNET,
        AIRPLANE_MODE
    }

    /**
     * Returns the best LAN-reachable IPv4 address for pairing the web companion,
     * or "0.0.0.0" if nothing usable is found. Prefers Wi-Fi client, then
     * hotspot / tethering, then Ethernet, then other private IPs, with VPN and
     * cellular as last resorts.
     */
    @SuppressWarnings("deprecation")
    public static String getBestLocalIpv4(final Context context) {
        int bestScore = -1;
        String bestAddr = null;

        try {
            final WifiManager wifi =
                    (WifiManager)
                            context.getApplicationContext()
                                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                final int ipInt = wifi.getConnectionInfo().getIpAddress();
                if (ipInt != 0) {
                    bestAddr =
                            String.format(
                                    Locale.US,
                                    "%d.%d.%d.%d",
                                    ipInt & 0xff,
                                    (ipInt >> 8) & 0xff,
                                    (ipInt >> 16) & 0xff,
                                    (ipInt >> 24) & 0xff);
                    bestScore = 100;
                }
            }
        } catch (final Exception ignored) {
        }

        try {
            for (final NetworkInterface iface :
                    Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (iface.isLoopback() || !iface.isUp()) continue;
                final String name =
                        iface.getName() == null
                                ? ""
                                : iface.getName().toLowerCase(Locale.US);
                for (final InetAddress inet :
                        Collections.list(iface.getInetAddresses())) {
                    if (!(inet instanceof Inet4Address)) continue;
                    if (inet.isLoopbackAddress() || inet.isLinkLocalAddress()) continue;
                    final String addr = inet.getHostAddress();
                    final int score = scoreInterface(name, addr);
                    if (score > bestScore) {
                        bestScore = score;
                        bestAddr = addr;
                    }
                }
            }
        } catch (final Exception ignored) {
        }

        return bestAddr != null ? bestAddr : "0.0.0.0";
    }

    /**
     * All non-loopback, non-link-local IPv4/IPv6 host addresses currently bound
     * to any interface, as plain strings. Used to decide whether a URL points
     * to this device itself (LAN companion mode) vs. a remote host (relay).
     */
    public static java.util.Set<String> getAllLocalAddresses() {
        final java.util.HashSet<String> out = new java.util.HashSet<>();
        try {
            for (final NetworkInterface iface :
                    Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (iface.isLoopback() || !iface.isUp()) continue;
                for (final InetAddress inet :
                        Collections.list(iface.getInetAddresses())) {
                    if (inet.isLoopbackAddress() || inet.isLinkLocalAddress()) continue;
                    final String addr = inet.getHostAddress();
                    if (addr == null) continue;
                    final int pct = addr.indexOf('%');
                    out.add(pct >= 0 ? addr.substring(0, pct) : addr);
                }
            }
        } catch (final Exception ignored) {
        }
        return out;
    }

    private static int scoreInterface(final String name, final String addr) {
        if (name.startsWith("ap")
                || name.startsWith("swlan")
                || name.equals("wlan1")
                || name.startsWith("rndis")) {
            return 90;
        }
        if (name.startsWith("eth")) {
            return 80;
        }
        if (name.startsWith("tun")
                || name.startsWith("tap")
                || name.startsWith("ppp")
                || name.startsWith("ipsec")
                || name.startsWith("wg")) {
            return 10;
        }
        if (name.startsWith("rmnet") || name.startsWith("ccmni")) {
            return 5;
        }
        return isPrivateIpv4(addr) ? 50 : 1;
    }

    private static boolean isPrivateIpv4(final String addr) {
        if (addr == null) return false;
        if (addr.startsWith("10.")) return true;
        if (addr.startsWith("192.168.")) return true;
        if (addr.startsWith("172.")) {
            final int dot = addr.indexOf('.', 4);
            if (dot > 4) {
                try {
                    final int octet = Integer.parseInt(addr.substring(4, dot));
                    if (octet >= 16 && octet <= 31) return true;
                } catch (final NumberFormatException ignored) {
                }
            }
        }
        return false;
    }
}
