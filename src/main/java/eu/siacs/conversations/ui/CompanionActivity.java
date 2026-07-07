package eu.siacs.conversations.ui;

import android.app.KeyguardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputFilter;
import android.util.Log;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.preference.PreferenceManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import androidx.databinding.DataBindingUtil;

import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityCompanionBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.CompanionSession;
import eu.siacs.conversations.services.CompanionHttpServer;
import eu.siacs.conversations.services.CompanionSSL;
import eu.siacs.conversations.xmpp.manager.CompanionManager;

import java.util.ArrayList;

import org.json.JSONObject;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

import eu.siacs.conversations.utils.NetworkManager;

public class CompanionActivity extends QrCodeScanningActivity {

    private static final long COUNTDOWN_GRACE_MS = 5_000L;

    private ActivityCompanionBinding binding;
    // Device-credential (PIN/pattern/password, or biometric where enrolled) gate
    // in front of the QR scanner: linking a new device is a sensitive action, so
    // we require the owner to re-authenticate before the camera opens. On a
    // successful unlock we resume the normal camera-permission + scan flow; on
    // cancel/failure we do nothing.
    private final ActivityResultLauncher<Intent> confirmDeviceCredential =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() == RESULT_OK) {
                            requestPermissionAndScanQrCode();
                        }
                    });
    // Debounce for the Scan button: a launched auth prompt / scanner doesn't
    // pause us synchronously, so on a keypad an Enter key-repeat could otherwise
    // stack two prompts. Set when a scan flow launches an activity, cleared in
    // onResume when we return to the foreground (or inline if we never launch).
    private boolean scanFlowInFlight;
    private final android.os.Handler countdownHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    // True only between onResume and onPause — gates the self-reposting ticker so
    // it can't keep firing (and leaking this Activity) after pause/destroy.
    private boolean resumed;
    private final List<SessionRow> sessionRows = new ArrayList<>();
    private final Runnable countdownTick = new Runnable() {
        @Override
        public void run() {
            updateSessionRowStatuses();
            if (resumed && !sessionRows.isEmpty()) countdownHandler.postDelayed(this, 1000);
        }
    };

    private static final class SessionRow {
        final CompanionSession session;
        final TextView statusView;
        final TextView platformView;
        final com.google.android.material.materialswitch.MaterialSwitch keepAliveToggle;
        boolean zeroShown;
        SessionRow(final CompanionSession s, final TextView statusV, final TextView platformV,
                   final com.google.android.material.materialswitch.MaterialSwitch t) {
            session = s; statusView = statusV; platformView = platformV; keepAliveToggle = t;
        }
    }

    @Override
    protected void refreshUiReal() {
        loadSessions();
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = DataBindingUtil.setContentView(this, R.layout.activity_companion);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar(), true);
        binding.scanQr.setOnClickListener(v -> attemptScanQrCode());
        // Keep the keyboard highlight off the whole scrollable page and land it
        // on the Scan QR button when the screen opens.
        Activities.disableFocusHighlight(binding.getRoot());
        binding.scanQr.post(binding.scanQr::requestFocus);
        binding.regenerateCert.setOnClickListener(v ->
                confirmAction("Regenerate Certificate",
                        "This will create a new SSL certificate. All linked browsers will need to re-accept it. Continue?",
                        () -> {
                            CompanionSSL.regenerate();
                            showInfo("Certificate regenerated. Restart the app for changes to take effect.");
                        }));
    }

    private final android.content.BroadcastReceiver networkReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, android.content.Intent intent) {
            showPhoneIp();
            // Joining/leaving Wi-Fi flips the metered state, which is exactly what
            // arms/disarms the relay suppression — keep the notice in sync live.
            updateMeteredWarning();
        }
    };

    @Override
    protected void onBackendConnected() {
        registerCompanionListener();
        showPhoneIp();
        loadSessions();
        setupServerToggle();
        setupWifiOnlyToggle();
        updateMeteredWarning();
        CompanionManager.setSessionChangeListener(this::loadSessions);
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        // Back in the foreground from the auth prompt / scanner (or its cancel) —
        // re-arm the Scan button for the next legitimate attempt.
        scanFlowInFlight = false;
        showPhoneIp();
        updateMeteredWarning();
        registerReceiver(networkReceiver,
                new android.content.IntentFilter(android.net.ConnectivityManager.CONNECTIVITY_ACTION));
        eu.siacs.conversations.services.CompanionRelayClient.setPairingErrorListener(this::onRelayPairingError);
        if (!sessionRows.isEmpty()) {
            updateSessionRowStatuses();
            countdownHandler.postDelayed(countdownTick, 1000);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        resumed = false;
        countdownHandler.removeCallbacks(countdownTick);
        eu.siacs.conversations.services.CompanionRelayClient.setPairingErrorListener(null);
        try { unregisterReceiver(networkReceiver); } catch (final Exception ignored) {}
    }

    /**
     * Relay rejected our pairing hello — most often because the account's JID
     * domain isn't on the relay's whitelist. Surface that to the user instead
     * of silently leaving a "Disconnected" orphan session row behind.
     */
    private void onRelayPairingError(final String sessionId, final String reason) {
        runOnUiThread(() -> {
            try {
                eu.siacs.conversations.persistance.DatabaseBackend
                        .getInstance(this).deleteCompanionSession(sessionId);
            } catch (final Exception ignored) {}
            loadSessions();
            final String message;
            switch (reason) {
                // The relay deliberately collapses every phone-side rejection
                // (whitelist miss, missing/bad signature, identity pin
                // mismatch) into one wire reason so an attacker can't probe
                // which check failed. The specific cause is in the operator's
                // server logs.
                case "hello_rejected":
                    message = "The relay rejected this pairing. Most likely the "
                            + "account's domain isn't on the relay's allowlist, or "
                            + "the relay has previously pinned a different "
                            + "identity for this session. Ask the operator to "
                            + "check the relay logs.";
                    break;
                case "domain_not_allowed":
                    message = "The relay at "
                            + binding.phoneIp.getText()
                            + " doesn't accept this account's domain. "
                            + "Either pick an account whose XMPP server is on the relay's allowlist, "
                            + "or ask the relay operator to add it.";
                    break;
                case "invalid_sid":
                case "invalid_hello_fields":
                    message = "The QR code is malformed or expired. Reload the web page and scan again.";
                    break;
                case "phone_already_present":
                    message = "Another phone is already paired with this browser session. Reload the web page and scan again.";
                    break;
                default:
                    message = "Relay rejected pairing: " + reason;
            }
            new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                    .setTitle("Pairing failed")
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        resumed = false;
        countdownHandler.removeCallbacks(countdownTick);
        CompanionManager.setSessionChangeListener(null);
    }

    private void setupServerToggle() {
        if (xmppConnectionService == null) return;
        final boolean enabled = xmppConnectionService.getCompanionServerEnabled();
        binding.serverToggle.setOnCheckedChangeListener(null);
        binding.serverToggle.setChecked(enabled);
        updateServerStatus(enabled);
        binding.serverToggle.setOnCheckedChangeListener((v, isChecked) -> {
            if (isChecked) {
                final boolean anyEnabled = xmppConnectionService.getAccounts().stream()
                        .anyMatch(Account::isEnabled);
                if (!anyEnabled) {
                    binding.serverToggle.setChecked(false);
                    Toast.makeText(this, "Enable at least one account first", Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            xmppConnectionService.setCompanionServerEnabled(isChecked);
            updateServerStatus(isChecked);
            showPhoneIp();
            loadSessions();
        });
    }

    // Global "only connect over Wi-Fi" toggle: writes the shared pref that
    // XmppConnectionService's preference listener reacts to (dropping relay
    // clients on metered / reconnecting on Wi-Fi). Default off.
    private void setupWifiOnlyToggle() {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        binding.wifiOnlyToggle.setOnCheckedChangeListener(null);
        binding.wifiOnlyToggle.setChecked(
                prefs.getBoolean(AppSettings.COMPANION_WIFI_ONLY, false));
        binding.wifiOnlyToggle.setOnCheckedChangeListener((v, isChecked) -> {
            prefs.edit().putBoolean(AppSettings.COMPANION_WIFI_ONLY, isChecked).apply();
            // Flipping the setting can start/stop suppressing the relay right now
            // (when already on a metered network); reflect that in the notice.
            updateMeteredWarning();
        });
    }

    /**
     * Show/hide the "you're on a metered network" notice under the Wi-Fi-only
     * toggle. Shown exactly when the relay is currently being suppressed for
     * this reason — the setting is on AND the active network is metered — so
     * the user knows why linked browsers aren't connecting rather than assuming
     * something is broken. Cheap to evaluate; re-run on resume, on connectivity
     * changes, and whenever the toggle flips.
     */
    private void updateMeteredWarning() {
        final boolean suppressed = xmppConnectionService != null
                && xmppConnectionService.shouldSuppressRelayForMetered();
        binding.meteredWarning.setVisibility(suppressed ? View.VISIBLE : View.GONE);
    }

    private void updateServerStatus(final boolean enabled) {
        final boolean actuallyRunning = enabled
                && xmppConnectionService != null
                && xmppConnectionService.getCompanionWebSocketServer() != null;
        if (enabled && !actuallyRunning) {
            binding.serverStatus.setText("Server failed to start (port conflict?)");
        } else {
            binding.serverStatus.setText(enabled ? "Server is running" : "Server is stopped");
        }
        // Step 1 ("open this address in your browser") only applies when
        // the local HTTP server is up — that's the address the user
        // types. Step 2 (Scan QR) works regardless: a QR generated on a
        // relay-hosted web companion pairs through the cloud relay even
        // with the local server off, so the entry point shouldn't be
        // gated on the local server.
        binding.step1Card.setVisibility(actuallyRunning ? View.VISIBLE : View.GONE);
        binding.step2Card.setVisibility(View.VISIBLE);
    }

    @Override
    void onQrCodeScanned(final String code) {
        try {
            JSONObject qrData = new JSONObject(code);

            if (qrData.optBoolean("enc", false)) {
                final byte[] qrKey = CompanionSSL.getQrEncryptionKey();
                if (qrKey == null) {
                    showError("Cannot decrypt QR code — SSL key unavailable");
                    return;
                }
                final byte[] nonce = android.util.Base64.decode(qrData.getString("n"), android.util.Base64.NO_WRAP);
                final byte[] box = android.util.Base64.decode(qrData.getString("d"), android.util.Base64.NO_WRAP);
                final byte[] plaintext = eu.siacs.conversations.crypto.NaClCrypto.secretboxOpen(box, nonce, qrKey);
                if (plaintext == null) {
                    showError("QR code decryption failed — key mismatch");
                    return;
                }
                qrData = new JSONObject(new String(plaintext, java.nio.charset.StandardCharsets.UTF_8));
            }

            final String sessionId = qrData.getString("sid");
            final String browserKeyBase64 = qrData.getString("key");
            final String url = qrData.optString("url", null);
            // pairSecret is the per-QR HMAC key. Used by the browser to
            // verify that the phoneKey it ends up deriving the session
            // against actually came from us — not from a relay-in-the-
            // middle. Optional only because older browser bundles won't
            // include it; their pair flow falls back to no-MAC and the
            // browser will reject the paired envelope (security regression
            // is preferred to silently accepting unauthenticated keys).
            final String pairSecretBase64 = qrData.optString("pairSecret", null);

            final String blocker = pairingBlocker();
            if (blocker != null) {
                showError(blocker);
                return;
            }
            final Account account = getSelectedAccount();
            if (account == null || account.getXmppConnection() == null) {
                showError("No account connected");
                return;
            }

            final CompanionManager manager =
                    account.getXmppConnection().getManager(CompanionManager.class);

            final String error;
            if (url != null && !isOwnLocalUrl(url)) {
                error = manager.pairViaRelay(sessionId, browserKeyBase64, url, pairSecretBase64);
            } else {
                error = manager.completePairingFromQr(sessionId, browserKeyBase64, pairSecretBase64);
            }

            if (error != null) {
                showError(error);
            } else {
                loadSessions();
            }

        } catch (final Exception e) {
            Log.e("CompanionActivity", "Failed to process QR code", e);
            showError("Invalid QR code");
        }
    }

    /**
     * True if the URL's host matches one of this device's own network
     * interfaces — meaning the browser is on the LAN talking directly to our
     * companion HTTP server, and pairing should follow the original flow.
     * Anything else (public domain, a friend's relay IP) is treated as relay.
     */
    private boolean isOwnLocalUrl(final String urlStr) {
        try {
            final java.net.URI uri = new java.net.URI(urlStr);
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return false;
            // URI.getHost() wraps IPv6 literals in [brackets]; getAllLocalAddresses()
            // returns bare addresses, so strip them or IPv6 LAN URLs misclassify as relay.
            if (host.length() > 1 && host.charAt(0) == '[' && host.charAt(host.length() - 1) == ']') {
                host = host.substring(1, host.length() - 1);
            }
            return NetworkManager.getAllLocalAddresses().contains(host);
        } catch (final Exception e) {
            return false;
        }
    }

    private void registerCompanionListener() {
        if (xmppConnectionService == null) return;
        final Account account = getSelectedAccount();
        if (account == null || account.getXmppConnection() == null) return;
        account.getXmppConnection()
                .getManager(CompanionManager.class)
                .registerAsListener();
    }

    private void showPhoneIp() {
        final String ip = NetworkManager.getBestLocalIpv4(this);
        int port = 8559;
        if (xmppConnectionService != null && xmppConnectionService.getCompanionWebSocketServer() != null) {
            port = xmppConnectionService.getCompanionWebSocketServer().getPort();
        }
        binding.phoneIp.setText("https://" + ip + ":" + port);
    }

    private void loadSessions() {
        if (xmppConnectionService == null) return;
        final Account account = getSelectedAccount();
        if (account == null) return;

        // Read the linked-device sessions straight from the DB (where they live)
        // instead of through the connection's CompanionManager — otherwise an
        // offline account (no XmppConnection, e.g. airplane mode) returned early
        // here and the "Linked devices" section was left blank, showing neither
        // the sessions nor the "No linked devices" empty state.
        final List<CompanionSession> sessions =
                xmppConnectionService.databaseBackend.getCompanionSessions(account.getUuid());

        final LinearLayout container = binding.sessionList;
        container.removeAllViews();
        sessionRows.clear();
        countdownHandler.removeCallbacks(countdownTick);

        if (sessions.isEmpty()) {
            binding.noSessions.setVisibility(View.VISIBLE);
            return;
        }
        binding.noSessions.setVisibility(View.GONE);

        final DateFormat df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);

        for (final CompanionSession session : sessions) {
            final View item = getLayoutInflater()
                    .inflate(R.layout.item_companion_session, container, false);

            final TextView nameView = item.findViewById(R.id.session_name);
            final TextView platformView = item.findViewById(R.id.session_platform);
            final TextView statusView = item.findViewById(R.id.session_status);
            final ImageButton deleteBtn = item.findViewById(R.id.session_delete);
            final com.google.android.material.materialswitch.MaterialSwitch keepForeverToggle =
                    item.findViewById(R.id.session_keep_forever);

            final String name = session.getDeviceName() != null
                    ? session.getDeviceName() : "Web Browser";
            nameView.setText(name);

            // "Linux - Firefox · 198.51.100.42" — IP is omitted for LAN
            // sessions (relayUrl null) since it's the local network IP
            // and not interesting. Platform alone shows for LAN; IP
            // alone shows if we haven't seen the clientInfo envelope yet.
            final String platform = session.getClientPlatform();
            final boolean isRelaySession = session.getRelayUrl() != null;
            String relayIp = null;
            if (isRelaySession) {
                final CompanionHttpServer srv = xmppConnectionService != null
                        ? xmppConnectionService.getCompanionWebSocketServer() : null;
                if (srv != null) relayIp = srv.getRelayPeerIp(session.getSessionId());
            }
            final StringBuilder line = new StringBuilder();
            if (platform != null && !platform.isEmpty()) line.append(platform);
            if (relayIp != null && !relayIp.isEmpty()) {
                if (line.length() > 0) line.append("  ·  ");
                line.append(relayIp);
            }
            if (line.length() > 0) {
                platformView.setText(line.toString());
                platformView.setVisibility(View.VISIBLE);
            } else {
                platformView.setVisibility(View.GONE);
            }

            // Two-phase keep-forever toggle: the phone sends the desired
            // value to the browser, the browser persists it to its own
            // localStorage and sends back setKeepForeverAck, and only
            // then the DB flips. If the ack doesn't land (no transport,
            // or 8 s timeout), the switch animates back and we toast.
            // Holder lets the listener refer to itself from within so
            // the revert path can re-attach without re-firing.
            keepForeverToggle.setOnCheckedChangeListener(null);
            // mgr is null when the account is offline (sessions are still listed
            // from the DB); fall back to the persisted keep-forever value below.
            final var conn = account.getXmppConnection();
            final CompanionManager mgr = conn != null
                    ? conn.getManager(CompanionManager.class) : null;
            // If a rebuild races an in-flight request (e.g. an early clientInfo
            // arriving while the browser is still syncing), show the value the
            // user is WAITING ON — not the old DB value — so their tap doesn't
            // visibly snap back. Keep it locked until the ack/timeout resolves.
            final boolean pending = mgr != null && mgr.isKeepForeverPending(session.getSessionId());
            keepForeverToggle.setChecked(
                    pending
                            ? mgr.getKeepForeverPendingDesired(session.getSessionId())
                            : session.isKeepForever());
            keepForeverToggle.setEnabled(!pending);

            final android.widget.CompoundButton.OnCheckedChangeListener[] holder =
                    new android.widget.CompoundButton.OnCheckedChangeListener[1];
            holder[0] = (btn, isChecked) -> {
                keepForeverToggle.setEnabled(false);
                final Account act = getSelectedAccount();
                if (act == null || act.getXmppConnection() == null) {
                    revertKeepForeverToggle(keepForeverToggle, holder[0],
                            session.isKeepForever());
                    Toast.makeText(this, "Account not connected",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                act.getXmppConnection().getManager(CompanionManager.class)
                        .requestKeepForeverChange(
                                // Generous timeout: the browser can be busy with
                                // the initial conversation sync when the user
                                // flips this, so give the ack room to arrive.
                                session.getSessionId(), isChecked, 20000L,
                                () -> {
                                    // Ack: DB already updated by the
                                    // manager. Sync the cached object
                                    // so subsequent listener wires read
                                    // the right baseline.
                                    session.setKeepForever(isChecked);
                                    keepForeverToggle.setEnabled(true);
                                },
                                () -> {
                                    revertKeepForeverToggle(keepForeverToggle,
                                            holder[0], session.isKeepForever());
                                    Toast.makeText(CompanionActivity.this,
                                            "Browser didn't acknowledge — "
                                                    + "kept previous state",
                                            Toast.LENGTH_LONG).show();
                                });
            };
            keepForeverToggle.setOnCheckedChangeListener(holder[0]);

            // Tap to rename
            item.setOnClickListener(v -> showRenameDialog(session, name));

            deleteBtn.setOnClickListener(v -> {
                if (session.isPendingDelete()) {
                    // Already in "Signing out — waiting for browser"
                    // state. Second tap = user wants to force the
                    // delete through without waiting for the browser.
                    confirmAction("Force removal?",
                            "Removes this session from your list now, "
                                    + "without waiting for the browser "
                                    + "to acknowledge.",
                            () -> {
                                forceDeleteSession(session);
                                loadSessions();
                            });
                } else {
                    confirmAction("End this session?",
                            "The browser will be signed out and "
                                    + "removed from this list.",
                            () -> {
                                requestSessionDelete(session);
                                loadSessions();
                            });
                }
            });

            container.addView(item);
            sessionRows.add(new SessionRow(session, statusView, platformView, keepForeverToggle));
        }

        updateSessionRowStatuses();
        if (resumed && !sessionRows.isEmpty()) countdownHandler.postDelayed(countdownTick, 1000);
    }

    private void updateSessionRowStatuses() {
        if (sessionRows.isEmpty()) return;
        final CompanionHttpServer server = xmppConnectionService != null
                ? xmppConnectionService.getCompanionWebSocketServer() : null;
        final long now = System.currentTimeMillis();
        final long expiry = CompanionHttpServer.getSessionExpiryMs();
        final DateFormat df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        java.util.List<CompanionSession> expired = null;
        for (final SessionRow row : sessionRows) {
            final String sid = row.session.getSessionId();
            boolean connected = server != null && server.isSessionConnected(sid);
            // Relay mode: the phone↔relay transport can be up while the
            // browser side has closed its tab. Without this AND the card
            // stays stuck on "Active" until the next phone-relay drop.
            // The relay tells us via bridged / peer_back / peer_gone;
            // CompanionHub stores the last-known state for us to read.
            if (connected && row.session.getRelayUrl() != null
                    && !server.isRelayBrowserBridged(sid)) {
                connected = false;
            }
            row.keepAliveToggle.setEnabled(connected);
            row.keepAliveToggle.setAlpha(connected ? 1.0f : 0.4f);
            // Refresh the "OS - Browser · IP" line. The platform string
            // is persisted but the IP is transient (refreshed on each
            // bridge), so this tick is where a freshly-arrived IP
            // becomes visible without waiting for a full loadSessions.
            if (row.platformView != null) {
                final String platform = row.session.getClientPlatform();
                String relayIp = null;
                if (row.session.getRelayUrl() != null && server != null) {
                    relayIp = server.getRelayPeerIp(sid);
                }
                final StringBuilder line = new StringBuilder();
                if (platform != null && !platform.isEmpty()) line.append(platform);
                if (relayIp != null && !relayIp.isEmpty()) {
                    if (line.length() > 0) line.append("  ·  ");
                    line.append(relayIp);
                }
                if (line.length() > 0) {
                    row.platformView.setText(line.toString());
                    row.platformView.setVisibility(View.VISIBLE);
                } else {
                    row.platformView.setVisibility(View.GONE);
                }
            }
            final long idle = now - row.session.getLastActivity();
            if (row.session.isPendingDelete()) {
                // Confirmed-delete in flight. Show a clear "waiting"
                // state regardless of whether the browser is currently
                // bridged — the browser may be bridged but not yet have
                // processed the delete request. Disable keep-alive too;
                // it's meaningless once the session is being torn down.
                row.statusView.setText(connected
                        ? "Signing out…"
                        : "Signing out — waiting for browser");
                row.statusView.setTextColor(getColor(android.R.color.holo_orange_dark));
                row.keepAliveToggle.setEnabled(false);
                row.keepAliveToggle.setAlpha(0.4f);
            } else if (connected) {
                row.statusView.setText("Active");
                row.statusView.setTextColor(getColor(android.R.color.holo_green_dark));
            } else if (row.session.isKeepForever()) {
                row.statusView.setText("Disconnected");
                row.statusView.setTextColor(getColor(android.R.color.darker_gray));
            } else if (idle <= COUNTDOWN_GRACE_MS) {
                // Brand-new pair: lastActivity is only bumped on a
                // post-auth message dispatch, so until the bridge
                // registers and the browser sends its first envelope
                // it still equals createdAt. "Idle — Last used" would
                // lie about a session that has never been used yet —
                // show the actual state instead.
                if (row.session.getLastActivity() <= row.session.getCreatedAt()) {
                    row.statusView.setText("Connecting…");
                } else {
                    row.statusView.setText("Idle — Last used: "
                            + df.format(new Date(row.session.getLastActivity())));
                }
                row.statusView.setTextColor(getColor(android.R.color.darker_gray));
            } else {
                final long remaining = expiry - idle;
                // Relay sessions: if the relay told us when the browser
                // left, surface it as "Last seen <relative time>" so the
                // user has a real anchor instead of a generic label. LAN
                // sessions never set this field so they keep the old copy.
                String leadIn = "Disconnected";
                if (row.session.getRelayUrl() != null && server != null) {
                    final long leftAt = server.getRelayBrowserLeftAt(sid);
                    if (leftAt > 0) {
                        leadIn = "Last seen " + shortRelative(leftAt, now);
                    }
                }
                if (remaining <= 0) {
                    if (row.zeroShown) {
                        if (expired == null) expired = new ArrayList<>();
                        expired.add(row.session);
                    } else {
                        row.zeroShown = true;
                        row.statusView.setText(leadIn + " — auto-unlink in 0:00");
                        row.statusView.setTextColor(getColor(android.R.color.holo_red_dark));
                    }
                } else {
                    final long totalSec = remaining / 1000;
                    final long minutes = totalSec / 60;
                    final long seconds = totalSec % 60;
                    row.statusView.setText(String.format(java.util.Locale.US,
                            "%s — auto-unlink in %d:%02d", leadIn, minutes, seconds));
                    row.statusView.setTextColor(getColor(android.R.color.holo_orange_dark));
                }
            }
        }
        if (expired != null) {
            boolean anyFired = false;
            for (final CompanionSession s : expired) {
                if (!canFireAutoUnlink(s)) {
                    // Relay session whose phone↔relay WS is currently down.
                    // Leave the row sitting at "0:00" — the next tick will
                    // try again, and once the WS reconnects the request
                    // ships then. Without this gate the request would be
                    // marked pending locally while never actually leaving
                    // the device, and the bootTs replay safety net only
                    // kicks in if the relay restarts (not if just the
                    // phone↔relay link blipped).
                    continue;
                }
                requestSessionDelete(s);
                anyFired = true;
            }
            if (anyFired) loadSessions();
        }
    }

    /**
     * Gate for the auto-unlink path: only fire requestSessionDelete when
     * we can plausibly get the bufferedDelete out the door. For relay
     * sessions the phone↔relay WS must be up so the relay actually
     * queues + acks the request — once it's in the queue, delivery and
     * the confirm round-trip can complete later, independently of phone
     * XMPP state. LAN sessions skip this leg and behave like the manual
     * delete button (mark pending and wait — the browser may never come
     * back, that's what force-delete is for).
     */
    private boolean canFireAutoUnlink(final CompanionSession session) {
        if (session.getRelayUrl() == null) return true;
        if (xmppConnectionService == null) return false;
        final CompanionHttpServer ws = xmppConnectionService.getCompanionWebSocketServer();
        if (ws == null) return false;
        final eu.siacs.conversations.services.CompanionRelayClient rc =
                ws.getHub().getRelayClient(session.getSessionId());
        return rc != null && rc.isRelayWsAlive();
    }

    private void showRenameDialog(final CompanionSession session, final String currentName) {
        final TextInputLayout inputLayout = new TextInputLayout(this,
                null, com.google.android.material.R.attr.textInputOutlinedStyle);
        inputLayout.setHint("Device name");
        inputLayout.setCounterEnabled(true);
        inputLayout.setCounterMaxLength(20);
        inputLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        final int pad = (int) (16 * getResources().getDisplayMetrics().density);
        inputLayout.setPadding(pad, pad / 2, pad, 0);

        final TextInputEditText input = new TextInputEditText(inputLayout.getContext());
        input.setText(currentName);
        input.setSelectAllOnFocus(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(20)});
        inputLayout.addView(input);

        final var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Rename device")
                .setView(inputLayout)
                .setPositiveButton("Rename", (d, w) -> {
                    final String newName = input.getText().toString().trim();
                    if (!newName.isEmpty()) {
                        renameSession(session, newName);
                        loadSessions();
                    }
                })
                .setNegativeButton("Cancel", null)
                .create();
        // Enter (and Down) move focus onto the Confirm button — not Cancel, where
        // the platform default would land — so the next Enter submits.
        input.setSingleLine(true);
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                            || keyCode == android.view.KeyEvent.KEYCODE_ENTER
                            || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                final var positive = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
                if (positive != null && positive.isFocusable()) {
                    positive.requestFocus();
                    return true;
                }
            }
            return false;
        });
        dialog.show();
        input.requestFocus();
    }

    private void renameSession(final CompanionSession session, final String newName) {
        if (xmppConnectionService == null) return;
        session.setDeviceName(newName);
        xmppConnectionService.databaseBackend.updateCompanionSession(session);
    }

    private Account getSelectedAccount() {
        for (final Account account : xmppConnectionService.getAccounts()) {
            if (account.isEnabled()) return account;
        }
        return null;
    }

    /**
     * Reason this device isn't ready to pair, or null if everything is in
     * order. Checked at scan-button click time AND surfaced as a persistent
     * notice card so the user knows BEFORE pointing the camera at a QR.
     */
    private String pairingBlocker() {
        if (xmppConnectionService == null) {
            return "Backend service not running yet.";
        }
        boolean anyEnabled = false;
        boolean anyOnline = false;
        for (final Account account : xmppConnectionService.getAccounts()) {
            if (!account.isEnabled()) continue;
            anyEnabled = true;
            if (account.isOnlineAndConnected()) { anyOnline = true; break; }
        }
        if (!anyEnabled) {
            return "No accounts are enabled. Add or enable an account in "
                    + "Settings, wait for it to connect, then try again.";
        }
        if (!anyOnline) {
            return "None of your accounts are connected. Make sure your phone "
                    + "is online and that your XMPP account has finished signing "
                    + "in, then try again.";
        }
        return null;
    }

    /**
     * Click target for the "Scan QR Code" button. Validates that we have
     * an online account that could actually own a new pairing — failing
     * fast with a real explanation here is much better UX than letting
     * the user scan and then wait silently for a phantom pairing.
     */
    private void attemptScanQrCode() {
        if (scanFlowInFlight) {
            return;
        }
        final String blocker = pairingBlocker();
        if (blocker != null) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Can't pair yet")
                    .setMessage(blocker)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        scanFlowInFlight = true;
        switch (deviceCredentialGate()) {
            case PROCEED:
                requestPermissionAndScanQrCode();
                break;
            case LAUNCHED:
                // The scan resumes from the confirmDeviceCredential callback once
                // the user authenticates; onResume re-arms the button on return.
                break;
            case BLOCKED:
                // Secure device but the prompt couldn't run — fail closed: no
                // activity launched, so re-arm inline and surface the error.
                scanFlowInFlight = false;
                showError("Couldn't verify it's you — please try again.");
                break;
        }
    }

    private enum ScanAuth {
        /** No secure lock to authenticate against — proceed straight to the scanner. */
        PROCEED,
        /** Credential prompt launched — scanning resumes from its result callback. */
        LAUNCHED,
        /** Auth was required but the prompt couldn't be shown — abort (fail closed). */
        BLOCKED
    }

    /**
     * Device-authentication gate in front of the QR scanner. When a secure lock
     * is configured, launch the system confirm-device-credential prompt; if that
     * launch fails on a secure device we fail closed ({@link ScanAuth#BLOCKED})
     * rather than silently opening the scanner. When no secure lock exists there
     * is nothing to authenticate against, so we {@link ScanAuth#PROCEED}.
     */
    private ScanAuth deviceCredentialGate() {
        final KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (keyguard == null || !keyguard.isDeviceSecure()) {
            return ScanAuth.PROCEED;
        }
        final Intent intent =
                keyguard.createConfirmDeviceCredentialIntent(
                        "Verify it's you", "Authenticate to link a new device");
        if (intent == null) {
            return ScanAuth.BLOCKED;
        }
        try {
            confirmDeviceCredential.launch(intent);
            return ScanAuth.LAUNCHED;
        } catch (final Exception e) {
            Log.e("CompanionActivity", "Unable to launch device credential prompt", e);
            return ScanAuth.BLOCKED;
        }
    }

    private void confirmAction(String title, String message, Runnable action) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(title.split(" ")[0], (d, w) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void deleteSession(final CompanionSession session) {
        if (xmppConnectionService == null) return;
        final Account account = getSelectedAccount();
        if (account == null || account.getXmppConnection() == null) return;
        account.getXmppConnection()
                .getManager(CompanionManager.class)
                .revokeSession(session.getSessionId());
    }

    /** Initiate confirmed delete: mark pending and ship the request to the browser. */
    /** Animate the keep-forever switch back to {@code state} without
     *  re-firing the listener, then re-arm it for the next user tap. */
    private static void revertKeepForeverToggle(
            final com.google.android.material.materialswitch.MaterialSwitch toggle,
            final android.widget.CompoundButton.OnCheckedChangeListener listener,
            final boolean state) {
        toggle.setOnCheckedChangeListener(null);
        toggle.setChecked(state);
        toggle.setOnCheckedChangeListener(listener);
        toggle.setEnabled(true);
    }

    private void requestSessionDelete(final CompanionSession session) {
        if (xmppConnectionService == null) return;
        final Account account = getSelectedAccount();
        if (account == null || account.getXmppConnection() == null) return;
        account.getXmppConnection()
                .getManager(CompanionManager.class)
                .requestSessionDelete(session.getSessionId());
    }

    /** Force the delete through without waiting for browser confirmation. */
    private void forceDeleteSession(final CompanionSession session) {
        if (xmppConnectionService == null) return;
        final Account account = getSelectedAccount();
        if (account == null || account.getXmppConnection() == null) return;
        account.getXmppConnection()
                .getManager(CompanionManager.class)
                .forceDeleteSession(session.getSessionId());
    }

    /**
     * Compact relative-time formatter for the "Last seen X ago" line.
     * Android's DateUtils helper expands to "1 minute ago" / "30 seconds
     * ago" which crowds the status row; this version emits the short
     * "Ns / Nm / Nh / Nd ago" form requested by the user.
     */
    private static String shortRelative(final long ts, final long now) {
        long delta = Math.max(0L, now - ts) / 1000L;
        if (delta < 60L) return delta + "s ago";
        delta /= 60L;
        if (delta < 60L) return delta + "m ago";
        delta /= 60L;
        if (delta < 24L) return delta + "h ago";
        delta /= 24L;
        return delta + "d ago";
    }

    private void showError(final String msg) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Error")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private void showInfo(final String msg) {
        new MaterialAlertDialogBuilder(this)
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

}
