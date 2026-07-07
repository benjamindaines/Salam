package eu.siacs.conversations.ui;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.Toast;
import androidx.appcompat.app.ActionBar;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.collect.ImmutableSet;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.OmemoSetting;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.databinding.ActivityTrustKeysBinding;
import eu.siacs.conversations.databinding.KeysCardBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.ui.util.MultiLineToast;
import eu.siacs.conversations.utils.CryptoHelper;
import eu.siacs.conversations.utils.IrregularUnicodeDetector;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.OnKeyStatusUpdated;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.whispersystems.libsignal.IdentityKey;

public class TrustKeysActivity extends OmemoActivity implements OnKeyStatusUpdated {
    private final Map<String, Boolean> ownKeysToTrust = new HashMap<>();
    private final Map<Jid, Map<String, Boolean>> foreignKeysToTrust = new HashMap<>();
    private final OnClickListener mCancelButtonListener =
            v -> {
                setResult(RESULT_CANCELED);
                finish();
            };
    private List<Jid> contactJids;
    private Account mAccount;
    private Conversation mConversation;
    private final OnClickListener mSaveButtonListener =
            v -> {
                commitTrusts();
                finishOk(false);
            };
    private final AtomicBoolean mUseCameraHintShown = new AtomicBoolean(false);
    private AxolotlService.FetchStatus lastFetchReport = AxolotlService.FetchStatus.SUCCESS;
    private Toast mUseCameraHintToast = null;

    // Per-JID key-fetch results stream in one at a time as each contact's
    // bundle resolves. Rather than firing a separate toast per JID (which
    // stacks up into a long queue when blind-trusting many recipients), we
    // collect them and flush a single multi-line toast once the results stop
    // arriving for TRUST_TOAST_DEBOUNCE_MS.
    private static final long TRUST_TOAST_DEBOUNCE_MS = 750;
    private final List<Jid> pendingTrustedJids = new ArrayList<>();
    private final List<Jid> pendingErrorJids = new ArrayList<>();
    private final android.os.Handler trustToastHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable flushTrustToasts = this::flushTrustToasts;
    private ActivityTrustKeysBinding binding;

    // Fetch grace: a key fetch for one contact (member's server/PEP node
    // unresponsive, no mutual presence, connection stalled) used to keep the
    // dialog locked on "Fetching keys…" forever, so the message could never be
    // sent. Give the fetches a bounded window with a visible countdown; once it
    // expires, stop hard-locking — trust whatever arrived and (for a group) send
    // to the reachable members instead of letting one unreachable one block all.
    private static final long FETCH_GRACE_MS = 15_000;
    private final android.os.Handler graceHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean graceStarted = false;
    private boolean graceExpired = false;
    private long graceDeadline = 0;
    private final Runnable countdownTick =
            new Runnable() {
                @Override
                public void run() {
                    if (graceExpired) {
                        return;
                    }
                    if (hasPendingKeyFetches()) {
                        updateFetchingButtonText();
                        graceHandler.postDelayed(this, 1000);
                    }
                }
            };

    @Override
    protected void refreshUiReal() {
        invalidateOptionsMenu();
        populateView();
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.rowClickTogglesTrust = true;
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_trust_keys);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        this.contactJids = new ArrayList<>();
        final var intent = getIntent();
        final String[] contacts = intent == null ? null : intent.getStringArrayExtra("contacts");
        for (final String jid : (contacts == null ? new String[0] : contacts)) {
            try {
                this.contactJids.add(Jid.of(jid));
            } catch (final IllegalArgumentException ignored) {
            }
        }

        binding.cancelButton.setOnClickListener(mCancelButtonListener);
        binding.saveButton.setOnClickListener(mSaveButtonListener);
        // Start locked: Done only becomes clickable once lockOrUnlockAsNeeded()
        // confirms the message can actually reach someone. Avoids a default-enabled
        // window where a tap commits an empty trust set and just reopens this gate.
        binding.saveButton.setEnabled(false);
        // Default keyboard focus on Cancel, not an auto-focused key row.
        binding.cancelButton.post(() -> binding.cancelButton.requestFocus());

        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());

        if (savedInstanceState != null) {
            mUseCameraHintShown.set(savedInstanceState.getBoolean("camera_hint_shown", false));
        }
    }

    @Override
    public void onSaveInstanceState(Bundle savedInstanceState) {
        savedInstanceState.putBoolean("camera_hint_shown", mUseCameraHintShown.get());
        super.onSaveInstanceState(savedInstanceState);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.trust_keys, menu);
        MenuItem scanQrCode = menu.findItem(R.id.action_scan_qr_code);
        scanQrCode.setVisible(
                (!ownKeysToTrust.isEmpty() || foreignActuallyHasKeys())
                        && isCameraFeatureAvailable());
        return super.onCreateOptionsMenu(menu);
    }

    private void showCameraToast() {
        mUseCameraHintToast =
                Toast.makeText(this, R.string.use_camera_icon_to_scan_barcode, Toast.LENGTH_LONG);
        ActionBar actionBar = getSupportActionBar();
        mUseCameraHintToast.setGravity(
                Gravity.TOP | Gravity.END, 0, actionBar == null ? 0 : actionBar.getHeight());
        mUseCameraHintToast.show();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        final int itemId = item.getItemId();
        if (itemId == R.id.action_scan_qr_code) {
            if (hasPendingKeyFetches()) {
                Toast.makeText(
                                this,
                                R.string.please_wait_for_keys_to_be_fetched,
                                Toast.LENGTH_SHORT)
                        .show();
            } else {
                requestPermissionAndScanQrCode();
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mUseCameraHintToast != null) {
            mUseCameraHintToast.cancel();
        }
        // Flush any not-yet-shown blind-trust toast immediately rather than
        // dropping it — the activity often finishes right after the last key
        // fetch resolves, before the debounce timer fires.
        trustToastHandler.removeCallbacks(flushTrustToasts);
        flushTrustToasts();
    }

    @Override
    protected void processFingerprintVerification(final MiniUri.Xmpp uri) {
        if (mConversation != null
                && mAccount != null
                && uri.hasOmemoFingerprints()
                && mAccount.getAxolotlService()
                        .getCryptoTargets(mConversation)
                        .contains(uri.asJid())) {
            boolean performedVerification =
                    xmppConnectionService.verifyFingerprints(
                            mAccount.getRoster().getContact(uri.asJid()),
                            uri.getOmemoFingerprints());
            boolean keys = reloadFingerprints();
            if (performedVerification
                    && !keys
                    && !hasNoOtherTrustedKeys()
                    && !hasPendingKeyFetches()) {
                Toast.makeText(this, R.string.all_omemo_keys_have_been_verified, Toast.LENGTH_SHORT)
                        .show();
                finishOk(false);
                return;
            } else if (performedVerification) {
                Toast.makeText(this, R.string.verified_fingerprints, Toast.LENGTH_SHORT).show();
            }
        } else {
            reloadFingerprints();
            Log.d(
                    Config.LOGTAG,
                    "xmpp uri was: "
                            + uri.asJid()
                            + " has Fingerprints: "
                            + uri.hasOmemoFingerprints());
            Toast.makeText(
                            this,
                            R.string.barcode_does_not_contain_fingerprints_for_this_chat,
                            Toast.LENGTH_SHORT)
                    .show();
        }
        populateView();
    }

    private void populateView() {
        setTitle(getString(R.string.trust_omemo_fingerprints));
        binding.ownKeysDetails.removeAllViews();
        binding.foreignKeys.removeAllViews();
        boolean hasOwnKeys = false;
        boolean hasForeignKeys = false;
        for (final String fingerprint : ownKeysToTrust.keySet()) {
            hasOwnKeys = true;
            addFingerprintRowWithListeners(
                    binding.ownKeysDetails,
                    mAccount,
                    fingerprint,
                    false,
                    FingerprintStatus.createActive(ownKeysToTrust.get(fingerprint)),
                    false,
                    false,
                    (buttonView, isChecked) -> {
                        ownKeysToTrust.put(fingerprint, isChecked);
                        // own fingerprints have no impact on locked status.
                    });
        }

        synchronized (this.foreignKeysToTrust) {
            for (Map.Entry<Jid, Map<String, Boolean>> entry : foreignKeysToTrust.entrySet()) {
                hasForeignKeys = true;
                KeysCardBinding keysCardBinding =
                        DataBindingUtil.inflate(
                                getLayoutInflater(),
                                R.layout.keys_card,
                                binding.foreignKeys,
                                false);
                final Jid jid = entry.getKey();
                keysCardBinding.foreignKeysTitle.setText(IrregularUnicodeDetector.style(this, jid));
                keysCardBinding.foreignKeysTitle.setOnClickListener(
                        v -> switchToContactDetails(mAccount.getRoster().getContact(jid)));
                // Only the trust toggle / Cancel / Done are keyboard-reachable —
                // keep the card title (clickable for touch) out of the D-pad order.
                keysCardBinding.foreignKeysTitle.setFocusable(false);
                keysCardBinding.foreignKeysCard.setFocusable(false);
                final Map<String, Boolean> fingerprints = entry.getValue();
                for (final String fingerprint : fingerprints.keySet()) {
                    addFingerprintRowWithListeners(
                            keysCardBinding.foreignKeysDetails,
                            mAccount,
                            fingerprint,
                            false,
                            FingerprintStatus.createActive(fingerprints.get(fingerprint)),
                            false,
                            false,
                            (buttonView, isChecked) -> {
                                fingerprints.put(fingerprint, isChecked);
                                lockOrUnlockAsNeeded();
                            });
                }
                if (fingerprints.isEmpty()) {
                    keysCardBinding.noKeysToAccept.setVisibility(View.VISIBLE);
                    if (hasNoOtherTrustedKeys(jid)) {
                        if (!mAccount.getRoster().getContact(jid).mutualPresenceSubscription()) {
                            keysCardBinding.noKeysToAccept.setText(
                                    R.string.error_no_keys_to_trust_presence);
                        } else {
                            keysCardBinding.noKeysToAccept.setText(
                                    R.string.error_no_keys_to_trust_server_error);
                        }
                    } else {
                        keysCardBinding.noKeysToAccept.setText(
                                getString(
                                        R.string.no_keys_just_confirm,
                                        mAccount.getRoster().getContact(jid).getDisplayName()));
                    }
                } else {
                    keysCardBinding.noKeysToAccept.setVisibility(View.GONE);
                }
                binding.foreignKeys.addView(keysCardBinding.foreignKeysCard);
            }
        }

        if ((hasOwnKeys || foreignActuallyHasKeys())
                && isCameraFeatureAvailable()
                && mUseCameraHintShown.compareAndSet(false, true)) {
            showCameraToast();
        }

        binding.ownKeysTitle.setText(mAccount.getJid().asBareJid().toString());
        binding.ownKeysCard.setVisibility(hasOwnKeys ? View.VISIBLE : View.GONE);
        binding.foreignKeys.setVisibility(hasForeignKeys ? View.VISIBLE : View.GONE);
        maybeStartGrace();
        final boolean fetching = hasPendingKeyFetches() && !graceExpired;
        {
            if (!fetching && !hasForeignKeys && hasNoOtherTrustedKeys()) {
                binding.keyErrorMessageCard.setVisibility(View.VISIBLE);
                boolean lastReportWasError = lastFetchReport == AxolotlService.FetchStatus.ERROR;
                boolean errorFetchingBundle =
                        mAccount.getAxolotlService().fetchMapHasErrors(contactJids);
                boolean errorFetchingDeviceList =
                        mAccount.getAxolotlService().hasErrorFetchingDeviceList(contactJids);
                boolean anyWithoutMutualPresenceSubscription =
                        anyWithoutMutualPresenceSubscription(contactJids);
                if (errorFetchingDeviceList) {
                    binding.keyErrorMessage.setVisibility(View.VISIBLE);
                    binding.keyErrorMessage.setText(R.string.error_trustkey_device_list);
                } else if (errorFetchingBundle || lastReportWasError) {
                    binding.keyErrorMessage.setVisibility(View.VISIBLE);
                    binding.keyErrorMessage.setText(R.string.error_trustkey_bundle);
                } else {
                    binding.keyErrorMessage.setVisibility(View.GONE);
                }
                this.binding.keyErrorHintMutual.setVisibility(
                        anyWithoutMutualPresenceSubscription ? View.VISIBLE : View.GONE);
                Contact contact = mAccount.getRoster().getContact(contactJids.get(0));
                binding.keyErrorGeneral.setText(
                        getString(
                                R.string.error_trustkey_general,
                                getString(R.string.app_name_display),
                                contact.getDisplayName()));
                binding.ownKeysDetails.removeAllViews();
                if (OmemoSetting.isAlways()) {
                    binding.disableButton.setVisibility(View.GONE);
                } else {
                    binding.disableButton.setVisibility(View.VISIBLE);
                    binding.disableButton.setOnClickListener(this::disableEncryptionDialog);
                }
                binding.ownKeysCard.setVisibility(View.GONE);
                binding.foreignKeys.removeAllViews();
                binding.foreignKeys.setVisibility(View.GONE);
            }
            // Enable the action button whenever the message can already reach
            // its required recipients — at ANY time, so the user can skip the
            // fetch countdown instead of waiting the full 15 s. While fetches
            // are still in flight the countdown rides along as a button suffix.
            lockOrUnlockAsNeeded();
            if (fetching) {
                updateFetchingButtonText();
            } else {
                setDone();
            }
        }
    }

    private void disableEncryptionDialog(final View view) {
        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        builder.setTitle(R.string.disable_encryption);
        builder.setMessage(R.string.disable_encryption_message);
        builder.setPositiveButton(
                R.string.disable_now,
                (dialog, which) -> {
                    mConversation.setNextEncryption(Message.ENCRYPTION_NONE);
                    xmppConnectionService.updateConversation(mConversation);
                    finishOk(true);
                });
        builder.setNegativeButton(R.string.cancel, null);
        builder.create().show();
    }

    private boolean anyWithoutMutualPresenceSubscription(List<Jid> contactJids) {
        for (Jid jid : contactJids) {
            if (!mAccount.getRoster().getContact(jid).mutualPresenceSubscription()) {
                return true;
            }
        }
        return false;
    }

    private boolean foreignActuallyHasKeys() {
        synchronized (this.foreignKeysToTrust) {
            for (Map.Entry<Jid, Map<String, Boolean>> entry : foreignKeysToTrust.entrySet()) {
                if (!entry.getValue().isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean reloadFingerprints() {
        final Set<Jid> acceptedTargets =
                mConversation == null
                        ? Collections.emptySet()
                        : mConversation.getAcceptedCryptoTargets();
        ownKeysToTrust.clear();
        if (this.mAccount == null) {
            return false;
        }
        AxolotlService service = this.mAccount.getAxolotlService();
        Set<IdentityKey> ownKeysSet =
                service.getKeysWithTrust(FingerprintStatus.createActiveUndecided());
        for (final IdentityKey identityKey : ownKeysSet) {
            final String fingerprint =
                    CryptoHelper.bytesToHex(identityKey.getPublicKey().serialize());
            if (!ownKeysToTrust.containsKey(fingerprint)) {
                ownKeysToTrust.put(fingerprint, false);
            }
        }
        final ImmutableSet.Builder<Jid> autoAcceptedBuilder = new ImmutableSet.Builder<>();
        synchronized (this.foreignKeysToTrust) {
            foreignKeysToTrust.clear();
            for (Jid jid : contactJids) {
                Set<IdentityKey> foreignKeysSet =
                        service.getKeysWithTrust(FingerprintStatus.createActiveUndecided(), jid);
                if (hasNoOtherTrustedKeys(jid) && ownKeysSet.isEmpty()) {
                    foreignKeysSet.addAll(
                            service.getKeysWithTrust(FingerprintStatus.createActive(false), jid));
                }
                Map<String, Boolean> foreignFingerprints = new HashMap<>();
                for (final IdentityKey identityKey : foreignKeysSet) {
                    final String fingerprint =
                            CryptoHelper.bytesToHex(identityKey.getPublicKey().serialize());
                    if (!foreignFingerprints.containsKey(fingerprint)) {
                        foreignFingerprints.put(fingerprint, false);
                    }
                }
                if (foreignFingerprints.isEmpty() && service.getNumTrustedKeys(jid) > 0) {
                    if (mConversation != null
                            && mConversation.getMode() == Conversation.MODE_MULTI
                            && !acceptedTargets.contains(jid)) {
                        autoAcceptedBuilder.add(jid);
                    }
                    continue;
                }
                if (!foreignFingerprints.isEmpty() || !acceptedTargets.contains(jid)) {
                    foreignKeysToTrust.put(jid, foreignFingerprints);
                }
            }
        }
        final ImmutableSet<Jid> autoAccepted = autoAcceptedBuilder.build();
        if (!autoAccepted.isEmpty() && mConversation != null) {
            mConversation.setAcceptedCryptoTargets(
                    ImmutableSet.<Jid>builder()
                            .addAll(acceptedTargets)
                            .addAll(autoAccepted)
                            .build());
            xmppConnectionService.updateConversation(mConversation);
        }
        return ownKeysSet.size() + foreignKeysToTrust.size() > 0;
    }

    public void onBackendConnected() {
        Intent intent = getIntent();
        this.mAccount = extractAccount(intent);
        if (this.mAccount != null && intent != null) {
            String uuid = intent.getStringExtra("conversation");
            this.mConversation = xmppConnectionService.findConversationByUuid(uuid);
            if (this.mPendingFingerprintVerificationUri != null) {
                processFingerprintVerification(this.mPendingFingerprintVerificationUri);
                this.mPendingFingerprintVerificationUri = null;
            } else {
                final boolean keysToTrust = reloadFingerprints();
                if (keysToTrust || hasPendingKeyFetches() || hasNoOtherTrustedKeys()) {
                    populateView();
                    invalidateOptionsMenu();
                } else {
                    finishOk(false);
                }
            }
        }
    }

    private boolean hasNoOtherTrustedKeys() {
        return mAccount == null
                || mAccount.getAxolotlService().anyTargetHasNoTrustedKeys(contactJids);
    }

    private boolean hasNoOtherTrustedKeys(Jid contact) {
        return mAccount == null || mAccount.getAxolotlService().getNumTrustedKeys(contact) == 0;
    }

    private boolean hasPendingKeyFetches() {
        return mAccount != null && mAccount.getAxolotlService().hasPendingKeyFetches(contactJids);
    }

    @Override
    public void onKeyStatusUpdated(final AxolotlService.FetchStatus report) {
        final boolean keysToTrust = reloadFingerprints();
        if (report != null) {
            lastFetchReport = report;
            runOnUiThread(
                    () -> {
                        if (mUseCameraHintToast != null && !keysToTrust) {
                            mUseCameraHintToast.cancel();
                        }
                        // ERROR / SUCCESS_TRUSTED toasts are per-contact and
                        // live in the JID-aware onKeyStatusUpdated(report, jid)
                        // below, so each names its own JID. Only the aggregate
                        // "all verified" message is shown here.
                        if (report == AxolotlService.FetchStatus.SUCCESS_VERIFIED) {
                            Toast.makeText(
                                            TrustKeysActivity.this,
                                            Config.X509_VERIFICATION
                                                    ? R.string.verified_omemo_key_with_certificate
                                                    : R.string.all_omemo_keys_have_been_verified,
                                            Toast.LENGTH_LONG)
                                    .show();
                        }
                    });
        }
        if (keysToTrust || hasPendingKeyFetches() || hasNoOtherTrustedKeys()) {
            refreshUi();
        } else {
            runOnUiThread(() -> finishOk(false));
        }
    }

    /** Fired as each contact's key fetch resolves. Each JID is collected into a
     *  pending bucket and a debounced flush coalesces them into a single
     *  multi-line toast, so blind-trusting many recipients no longer stacks up
     *  one toast per contact. */
    @Override
    public void onKeyStatusUpdated(final AxolotlService.FetchStatus report, final Jid jid) {
        if (report != null && jid != null) {
            if (report == AxolotlService.FetchStatus.ERROR) {
                queueTrustToast(pendingErrorJids, jid.asBareJid());
            } else if (report == AxolotlService.FetchStatus.SUCCESS_TRUSTED) {
                queueTrustToast(pendingTrustedJids, jid.asBareJid());
            }
        }
        // Shared aggregate handling: UI refresh + the "all verified" toast.
        onKeyStatusUpdated(report);
    }

    private void queueTrustToast(final List<Jid> bucket, final Jid jid) {
        runOnUiThread(
                () -> {
                    if (!bucket.contains(jid)) {
                        bucket.add(jid);
                    }
                    trustToastHandler.removeCallbacks(flushTrustToasts);
                    trustToastHandler.postDelayed(flushTrustToasts, TRUST_TOAST_DEBOUNCE_MS);
                });
    }

    private void flushTrustToasts() {
        if (!pendingTrustedJids.isEmpty()) {
            showAggregateTrustToast(
                    pendingTrustedJids,
                    R.string.blindly_trusted_omemo_keys,
                    R.string.blindly_trusted_omemo_keys_multi,
                    Toast.LENGTH_LONG);
            pendingTrustedJids.clear();
        }
        if (!pendingErrorJids.isEmpty()) {
            showAggregateTrustToast(
                    pendingErrorJids,
                    R.string.error_fetching_omemo_key,
                    R.string.error_fetching_omemo_key_multi,
                    Toast.LENGTH_LONG);
            pendingErrorJids.clear();
        }
    }

    private void showAggregateTrustToast(
            final List<Jid> jids, final int singleRes, final int multiRes, final int duration) {
        final List<Jid> sorted = new ArrayList<>(jids);
        Collections.sort(sorted, (a, b) -> a.toString().compareToIgnoreCase(b.toString()));
        final String message;
        if (sorted.size() == 1) {
            message = getString(singleRes, sorted.get(0).toString());
        } else {
            final StringBuilder sb = new StringBuilder();
            for (final Jid jid : sorted) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(jid.toString());
            }
            message = getString(multiRes, sb.toString());
        }
        // Use a custom-view toast so a long, multi-line JID list is shown in
        // full instead of being ellipsized to "…" by the default toast layout.
        MultiLineToast.show(TrustKeysActivity.this, message, duration);
    }

    private void finishOk(boolean disabled) {
        Intent data = new Intent();
        data.putExtra(
                "choice",
                getIntent().getIntExtra("choice", ConversationFragment.ATTACHMENT_CHOICE_INVALID));
        data.putExtra("disabled", disabled);
        setResult(RESULT_OK, data);
        finish();
    }

    private void commitTrusts() {
        for (final String fingerprint : ownKeysToTrust.keySet()) {
            mAccount.getAxolotlService()
                    .setFingerprintTrust(
                            fingerprint,
                            FingerprintStatus.createActive(ownKeysToTrust.get(fingerprint)));
        }
        final var acceptedTargetsBuilder = new ImmutableSet.Builder<Jid>();
        if (mConversation != null) {
            acceptedTargetsBuilder.addAll(mConversation.getAcceptedCryptoTargets());
        }
        synchronized (this.foreignKeysToTrust) {
            for (final var entry : foreignKeysToTrust.entrySet()) {
                final Jid jid = entry.getKey();
                Map<String, Boolean> value = entry.getValue();
                acceptedTargetsBuilder.add(jid);
                for (final String fingerprint : value.keySet()) {
                    mAccount.getAxolotlService()
                            .setFingerprintTrust(
                                    fingerprint,
                                    FingerprintStatus.createActive(value.get(fingerprint)));
                }
            }
        }
        if (mConversation != null && mConversation.getMode() == Conversation.MODE_MULTI) {
            mConversation.setAcceptedCryptoTargets(acceptedTargetsBuilder.build());
            xmppConnectionService.updateConversation(mConversation);
        }
    }

    private void unlock() {
        binding.saveButton.setEnabled(true);
    }

    private void lock() {
        binding.saveButton.setEnabled(false);
    }

    private void lockOrUnlockAsNeeded() {
        synchronized (this.foreignKeysToTrust) {
            final boolean muc =
                    mConversation != null
                            && mConversation.getMode() == Conversation.MODE_MULTI;
            // Nothing the message can reach: no targets at all, or (1:1) no keys
            // have been fetched AND none are already trusted. Keep Done disabled —
            // confirming an empty trust set just bounces straight back into this
            // gate. (MUC's "reachable subset" is handled below.)
            if (contactJids.isEmpty()
                    || (!muc && !foreignActuallyHasKeys() && hasNoOtherTrustedKeys())) {
                lock();
                return;
            }
            // Group chat: one unreachable/slow member must not block the whole
            // send — a MUC encrypts to the reachable subset. As long as the
            // message can reach at least one member, unlock, at ANY time (so the
            // user can skip the fetch countdown instead of waiting it out).
            if (mConversation != null
                    && mConversation.getMode() == Conversation.MODE_MULTI) {
                boolean anyReachable = false;
                for (Jid jid : contactJids) {
                    final Map<String, Boolean> fps = foreignKeysToTrust.get(jid);
                    if (!hasNoOtherTrustedKeys(jid)
                            || (fps != null && fps.containsValue(true))) {
                        anyReachable = true;
                        break;
                    }
                }
                if (anyReachable) {
                    unlock();
                    return;
                }
            }
            for (Jid jid : contactJids) {
                Map<String, Boolean> fingerprints = foreignKeysToTrust.get(jid);
                if (hasNoOtherTrustedKeys(jid)
                        && (fingerprints == null || !fingerprints.containsValue(true))) {
                    lock();
                    return;
                }
            }
        }
        unlock();
    }

    private void setDone() {
        binding.saveButton.setText(getString(R.string.done));
    }

    /** Button text while fetches are still in flight: shows the grace countdown.
     *  Reads the enabled state set by {@link #lockOrUnlockAsNeeded()} — when the
     *  message can already reach someone the button reads "Done (Ns)" and is
     *  clickable (skip the wait); otherwise "Fetching keys (Ns)" and disabled. */
    private void updateFetchingButtonText() {
        final long remainingMs = graceDeadline - android.os.SystemClock.elapsedRealtime();
        final long remaining = Math.max(0, (remainingMs + 999) / 1000);
        final String base = binding.saveButton.isEnabled()
                ? getString(R.string.done)
                : getString(R.string.fetching_keys);
        binding.saveButton.setText(base + " (" + remaining + "s)");
    }

    /** Start the 15 s fetch-grace countdown the first time we render with a
     *  pending key fetch. No-op once started or expired. */
    private void maybeStartGrace() {
        if (graceStarted || graceExpired || !hasPendingKeyFetches()) {
            return;
        }
        // Offline the fetch can't complete, so a 15 s countdown is pointless —
        // treat it as already expired. The button then reads "Done" immediately
        // (enabled only if cached keys can already reach someone) instead of
        // counting down a fetch that will never land until we reconnect.
        if (mAccount == null || !mAccount.isOnlineAndConnected()) {
            graceExpired = true;
            return;
        }
        graceStarted = true;
        graceDeadline = android.os.SystemClock.elapsedRealtime() + FETCH_GRACE_MS;
        graceHandler.postDelayed(this::onGraceExpired, FETCH_GRACE_MS);
        graceHandler.postDelayed(countdownTick, 1000);
    }

    private void onGraceExpired() {
        graceExpired = true;
        reloadFingerprints();
        populateView();
    }

    @Override
    protected void onDestroy() {
        graceHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
