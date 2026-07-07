package eu.siacs.conversations.ui;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.databinding.DataBindingUtil;

import com.google.android.material.color.MaterialColors;

import com.google.common.collect.ImmutableSet;

import de.gultsch.common.MiniUri;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.databinding.ActivityStoryTrustKeysBinding;
import eu.siacs.conversations.databinding.KeysCardBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.ui.util.MultiLineToast;
import eu.siacs.conversations.utils.CryptoHelper;
import eu.siacs.conversations.utils.IrregularUnicodeDetector;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.OnKeyStatusUpdated;

import org.whispersystems.libsignal.IdentityKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class StoryTrustActivity extends OmemoActivity implements OnKeyStatusUpdated {

    public static final String PREFS_STORY_TRUST_SKIP = "story_trust_skip_jids";
    public static final String KEY_SKIP_JIDS = "skip_jids";

    /** Clear the persisted "don't ask again" list for a specific account. Called
     *  from XmppConnectionService.deleteAccount so re-adding an account doesn't
     *  carry over skip decisions from the previous incarnation. */
    public static void clearAccountData(final Context ctx, final String jid) {
        final String key = KEY_SKIP_JIDS + "__" + jid;
        ctx.getSharedPreferences(PREFS_STORY_TRUST_SKIP, Context.MODE_PRIVATE)
                .edit()
                .remove(key)
                .apply();
    }

    private String skipKey() {
        if (mAccount == null) return KEY_SKIP_JIDS;
        return KEY_SKIP_JIDS + "__" + mAccount.getJid().asBareJid().toString();
    }

    private final Map<String, Boolean> ownKeysToTrust = new HashMap<>();
    private final Map<Jid, Map<String, Boolean>> foreignKeysToTrust = new HashMap<>();
    private final Set<Jid> unfetchableContacts = new HashSet<>();
    private final Set<Jid> skipSelections = new HashSet<>();

    private static final long FETCH_GRACE_MS = 15_000;

    private List<Jid> contactJids;
    private Set<String> persistedSkipJids;
    private String audienceMode;
    private Account mAccount;
    private ActivityStoryTrustKeysBinding binding;
    private boolean fetchStarted = false;
    private boolean graceExpired = false;
    private long graceDeadline = 0;
    private final android.os.Handler graceHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    // Per-JID key-fetch results stream in one at a time as each contact's
    // bundle resolves. Rather than firing a separate toast per JID (which
    // stacks up into a long queue when blind-trusting many recipients), we
    // collect them and flush a single multi-line toast once the results stop
    // arriving for TRUST_TOAST_DEBOUNCE_MS. A dedicated handler (not
    // graceHandler, which is wiped in several places) carries the flush.
    private static final long TRUST_TOAST_DEBOUNCE_MS = 750;
    private final List<Jid> pendingTrustedJids = new ArrayList<>();
    private final List<Jid> pendingErrorJids = new ArrayList<>();
    private final android.os.Handler trustToastHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable flushTrustToasts = this::flushTrustToasts;
    private final Runnable countdownTick = new Runnable() {
        @Override
        public void run() {
            if (graceExpired) return;
            updateFetchingText();
            graceHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void refreshUiReal() {
        populateView();
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.rowClickTogglesTrust = true;
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_story_trust_keys);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());

        binding.cancelButton.setOnClickListener(v -> {
            graceHandler.removeCallbacksAndMessages(null);
            setResult(RESULT_CANCELED);
            finish();
        });
        binding.saveButton.setOnClickListener(v -> onDonePressed());
        // Default keyboard focus on Cancel (Back), not an auto-focused key row.
        binding.cancelButton.post(() -> binding.cancelButton.requestFocus());

        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());
    }

    @Override
    public void onBackendConnected() {
        final Intent intent = getIntent();
        this.mAccount = extractAccount(intent);
        if (this.mAccount == null) return;

        persistedSkipJids = loadSkipJids();
        final var axolotlService = mAccount.getAxolotlService();
        audienceMode = intent.getStringExtra(StoryPublisherActivity.EXTRA_AUDIENCE_MODE);
        if (audienceMode == null) audienceMode = "all";
        final var audJidsList = intent.getStringArrayListExtra(StoryPublisherActivity.EXTRA_AUDIENCE_JIDS);
        final java.util.Set<String> audJids = audJidsList != null
                ? new java.util.HashSet<>(audJidsList) : null;
        final var allTargets = axolotlService.getStoryAudienceTargets(audienceMode, audJids);

        // Filter out persisted skip JIDs only for "My contacts" (all) mode
        // For "except" and "selected", all contacts must be shown — no skipping
        contactJids = new ArrayList<>();
        for (final Jid jid : allTargets) {
            if ("all".equals(audienceMode) && persistedSkipJids.contains(jid.toString())) {
                continue;
            }
            contactJids.add(jid);
        }

        if (!fetchStarted) {
            fetchStarted = true;
            graceExpired = false;
            axolotlService.createSessionsForStoryAudience(audienceMode, audJids);
            // Offline the fetch can't complete, so skip the pointless 15 s
            // countdown — mark missing-key contacts unfetchable straight away
            // (graceExpired) instead of counting down a fetch that will never
            // land until we reconnect.
            if (mAccount.isOnlineAndConnected()) {
                graceDeadline = android.os.SystemClock.elapsedRealtime() + FETCH_GRACE_MS;
                graceHandler.postDelayed(this::onGraceExpired, FETCH_GRACE_MS);
                graceHandler.postDelayed(countdownTick, 1000);
            } else {
                graceExpired = true;
            }
        }
        reloadFingerprints();
        final boolean pending = axolotlService.hasPendingKeyFetches(contactJids);
        if (!pending && foreignKeysToTrust.isEmpty() && ownKeysToTrust.isEmpty()
                && unfetchableContacts.isEmpty()) {
            graceHandler.removeCallbacksAndMessages(null);
            finishOk();
            return;
        }
        populateView();
    }

    private void reloadFingerprints() {
        if (mAccount == null) return;
        final AxolotlService service = mAccount.getAxolotlService();

        // Snapshot the user's current trust selections so async refreshes
        // (key fetches arriving mid-grace, the 15 s grace expiry tick) don't
        // wipe checkboxes the user has already ticked. Without this, a user
        // mid-review at the moment another contact's key fetch resolves would
        // see all their progress reset to false.
        final Map<String, Boolean> previousOwn = new HashMap<>(ownKeysToTrust);
        final Map<Jid, Map<String, Boolean>> previousForeign = new HashMap<>();
        synchronized (foreignKeysToTrust) {
            for (final Map.Entry<Jid, Map<String, Boolean>> e : foreignKeysToTrust.entrySet()) {
                previousForeign.put(e.getKey(), new HashMap<>(e.getValue()));
            }
        }

        ownKeysToTrust.clear();
        final Set<IdentityKey> ownKeysSet =
                service.getKeysWithTrust(FingerprintStatus.createActiveUndecided());
        for (final IdentityKey identityKey : ownKeysSet) {
            final String fingerprint =
                    CryptoHelper.bytesToHex(identityKey.getPublicKey().serialize());
            if (!ownKeysToTrust.containsKey(fingerprint)) {
                ownKeysToTrust.put(
                        fingerprint, Boolean.TRUE.equals(previousOwn.get(fingerprint)));
            }
        }

        synchronized (foreignKeysToTrust) {
            foreignKeysToTrust.clear();
            unfetchableContacts.clear();
            for (final Jid jid : contactJids) {
                final Set<IdentityKey> undecidedKeys =
                        service.getKeysWithTrust(FingerprintStatus.createActiveUndecided(), jid);
                final long trustedKeyCount = service.getNumTrustedKeys(jid);
                final boolean noTrustedKeys = trustedKeyCount == 0;
                if (noTrustedKeys && ownKeysSet.isEmpty()) {
                    undecidedKeys.addAll(
                            service.getKeysWithTrust(FingerprintStatus.createActive(false), jid));
                }

                final Map<String, Boolean> previousForJid = previousForeign.get(jid);
                final Map<String, Boolean> fingerprints = new HashMap<>();
                for (final IdentityKey identityKey : undecidedKeys) {
                    final String fp =
                            CryptoHelper.bytesToHex(identityKey.getPublicKey().serialize());
                    if (!fingerprints.containsKey(fp)) {
                        final boolean prev =
                                previousForJid != null
                                        && Boolean.TRUE.equals(previousForJid.get(fp));
                        fingerprints.put(fp, prev);
                    }
                }

                // After grace period, contacts with no keys = unfetchable (red)
                if (fingerprints.isEmpty() && noTrustedKeys && graceExpired) {
                    unfetchableContacts.add(jid);
                }

                // Only show contacts that need attention:
                // - has undecided keys to review
                // - has no trusted keys at all (error, pending, or empty)
                if (!fingerprints.isEmpty() || noTrustedKeys) {
                    foreignKeysToTrust.put(jid, fingerprints);
                }
            }
        }
    }

    private void populateView() {
        if (mAccount == null) return;
        setTitle(getString(R.string.story_trust_title));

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
                    (buttonView, isChecked) -> ownKeysToTrust.put(fingerprint, isChecked));
        }

        synchronized (foreignKeysToTrust) {
            for (final Map.Entry<Jid, Map<String, Boolean>> entry : foreignKeysToTrust.entrySet()) {
                hasForeignKeys = true;
                final KeysCardBinding keysCardBinding = DataBindingUtil.inflate(
                        getLayoutInflater(), R.layout.keys_card, binding.foreignKeys, false);
                final Jid jid = entry.getKey();
                final Contact contact = mAccount.getRoster().getContact(jid);

                keysCardBinding.foreignKeysTitle.setText(
                        IrregularUnicodeDetector.style(this, jid));
                // Keep the card + title out of the D-pad order — only the toggle.
                keysCardBinding.foreignKeysTitle.setFocusable(false);
                keysCardBinding.foreignKeysCard.setFocusable(false);

                // Red text for unfetchable contacts
                if (unfetchableContacts.contains(jid)) {
                    final int errorColor = MaterialColors.getColor(
                            keysCardBinding.foreignKeysTitle,
                            androidx.appcompat.R.attr.colorError,
                            Color.RED);
                    keysCardBinding.foreignKeysTitle.setTextColor(errorColor);
                }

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
                                updateNextButtonEnabled();
                            });
                }

                if (fingerprints.isEmpty()) {
                    keysCardBinding.noKeysToAccept.setVisibility(View.VISIBLE);
                    if (unfetchableContacts.contains(jid)) {
                        // Grace expired, confirmed unfetchable — red JID
                        keysCardBinding.noKeysToAccept.setText(R.string.story_trust_unfetchable);
                        // "Don't ask again" only for "My contacts" (all) mode
                        // For "except" and "selected", unfetchable contacts block sending
                        if ("all".equals(audienceMode) || audienceMode == null) {
                            final CheckBox skipBox = new CheckBox(this);
                            skipBox.setText(R.string.story_trust_skip_contact);
                            skipBox.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
                            skipBox.setPadding(
                                    getResources().getDimensionPixelSize(R.dimen.list_padding), 0,
                                    getResources().getDimensionPixelSize(R.dimen.list_padding), 0);
                            skipBox.setChecked(skipSelections.contains(jid));
                            skipBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
                                if (isChecked) {
                                    skipSelections.add(jid);
                                } else {
                                    skipSelections.remove(jid);
                                }
                            });
                            ((LinearLayout) keysCardBinding.foreignKeysCard.getChildAt(0))
                                    .addView(skipBox);
                        }
                    } else if (mAccount.getAxolotlService().getNumTrustedKeys(jid) > 0) {
                        keysCardBinding.noKeysToAccept.setText(
                                getString(R.string.no_keys_just_confirm, contact.getDisplayName()));
                    } else {
                        // Still within grace period — soft message
                        keysCardBinding.noKeysToAccept.setText(
                                R.string.story_trust_no_keys_yet);
                    }
                } else {
                    keysCardBinding.noKeysToAccept.setVisibility(View.GONE);
                }

                binding.foreignKeys.addView(keysCardBinding.foreignKeysCard);
            }
        }

        binding.ownKeysTitle.setText(mAccount.getJid().asBareJid().toString());
        binding.ownKeysCard.setVisibility(hasOwnKeys ? View.VISIBLE : View.GONE);
        binding.foreignKeys.setVisibility(hasForeignKeys ? View.VISIBLE : View.GONE);

        updateFetchingText();
        binding.saveButton.setText(R.string.next);
        binding.saveButton.setOnClickListener(v -> onDonePressed());
        // For "except" and "selected", any unfetchable contact blocks sending
        // (the user explicitly chose these contacts — can't skip them)
        // For "all" (My contacts), unfetchable contacts can be skipped via checkbox
        updateNextButtonEnabled();
    }

    /** Recompute the Next button's enabled state. Let the user proceed at ANY
     *  time (even before the 15 s countdown ends) so they aren't forced to wait
     *  out a slow contact — but gray it out until at least one audience member
     *  has a usable OMEMO key (else the story encrypts to nobody and fails).
     *  Restricted audiences (except/selected) still block on a confirmed-
     *  unfetchable contact, since the user explicitly chose those recipients.
     *  Called from populateView and whenever a key checkbox is toggled. */
    private void updateNextButtonEnabled() {
        final boolean hasUnfetchable = !unfetchableContacts.isEmpty();
        final boolean restrictedMode =
                "except".equals(audienceMode) || "selected".equals(audienceMode);
        final boolean blocked = restrictedMode && hasUnfetchable;
        binding.saveButton.setEnabled(!blocked && hasReachableAudienceKey());
    }

    /** True when at least one audience contact has a usable OMEMO key — either
     *  an already-trusted device or a fetched key the user has ticked to trust.
     *  A fetched-but-undecided key doesn't count (encryption drops it), so this
     *  is what decides whether the story can reach anyone at all. */
    private boolean hasReachableAudienceKey() {
        if (mAccount == null) {
            return false;
        }
        final AxolotlService service = mAccount.getAxolotlService();
        synchronized (foreignKeysToTrust) {
            for (final Jid jid : contactJids) {
                if (service.getNumTrustedKeys(jid) > 0) {
                    return true;
                }
                final Map<String, Boolean> fps = foreignKeysToTrust.get(jid);
                if (fps != null && fps.containsValue(true)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void updateFetchingText() {
        if (graceExpired || mAccount == null) {
            binding.fetchingKeys.setVisibility(View.GONE);
            return;
        }
        final boolean hasContactsWithNoKeys = foreignKeysToTrust.entrySet().stream()
                .anyMatch(e -> e.getValue().isEmpty()
                        && mAccount.getAxolotlService().getNumTrustedKeys(e.getKey()) == 0);
        if (!hasContactsWithNoKeys) {
            binding.fetchingKeys.setVisibility(View.GONE);
            return;
        }
        final long remainingMs = graceDeadline - android.os.SystemClock.elapsedRealtime();
        final long remaining = Math.max(0, (remainingMs + 999) / 1000);
        binding.fetchingKeys.setText(getString(R.string.fetching_keys) + " (" + remaining + "s)");
        binding.fetchingKeys.setVisibility(View.VISIBLE);
    }

    private void onGraceExpired() {
        graceExpired = true;
        reloadFingerprints();
        populateView();
    }

    @Override
    protected void onDestroy() {
        graceHandler.removeCallbacksAndMessages(null);
        // Flush any not-yet-shown blind-trust toast immediately rather than
        // dropping it — the activity often finishes right after the last key
        // fetch resolves, before the debounce timer fires.
        trustToastHandler.removeCallbacks(flushTrustToasts);
        flushTrustToasts();
        super.onDestroy();
    }


    private void onDonePressed() {
        commitTrusts();
        saveSkipSelections();
        finishOk();
    }

    private void commitTrusts() {
        for (final String fingerprint : ownKeysToTrust.keySet()) {
            mAccount.getAxolotlService().setFingerprintTrust(
                    fingerprint,
                    FingerprintStatus.createActive(ownKeysToTrust.get(fingerprint)));
        }
        synchronized (foreignKeysToTrust) {
            for (final var entry : foreignKeysToTrust.entrySet()) {
                for (final var fp : entry.getValue().entrySet()) {
                    mAccount.getAxolotlService().setFingerprintTrust(
                            fp.getKey(),
                            FingerprintStatus.createActive(fp.getValue()));
                }
            }
        }
    }

    private void finishOk() {
        setResult(RESULT_OK);
        finish();
    }

    private void saveSkipSelections() {
        if (skipSelections.isEmpty()) return;
        final Set<String> updated = new HashSet<>(persistedSkipJids);
        for (final Jid jid : skipSelections) {
            updated.add(jid.toString());
        }
        saveSkipJids(updated);
    }

    private Set<String> loadSkipJids() {
        final SharedPreferences prefs =
                getSharedPreferences(PREFS_STORY_TRUST_SKIP, Context.MODE_PRIVATE);
        final Set<String> stored = prefs.getStringSet(skipKey(), null);
        return stored != null ? new HashSet<>(stored) : new HashSet<>();
    }

    private void saveSkipJids(final Set<String> jids) {
        getSharedPreferences(PREFS_STORY_TRUST_SKIP, Context.MODE_PRIVATE)
                .edit()
                .putStringSet(skipKey(), jids)
                .apply();
    }

    public static void resetSkipJids(final Context context) {
        final SharedPreferences prefs =
                context.getSharedPreferences(PREFS_STORY_TRUST_SKIP, Context.MODE_PRIVATE);
        final SharedPreferences.Editor editor = prefs.edit();
        for (final String key : prefs.getAll().keySet()) {
            if (key.equals(KEY_SKIP_JIDS) || key.startsWith(KEY_SKIP_JIDS + "__")) {
                editor.remove(key);
            }
        }
        editor.apply();
    }

    @Override
    public void onKeyStatusUpdated(final AxolotlService.FetchStatus report) {
        if (report == AxolotlService.FetchStatus.SUCCESS_VERIFIED) {
            // ERROR / SUCCESS_TRUSTED toasts are per-contact and live in the
            // JID-aware onKeyStatusUpdated(report, jid) below, so each names its
            // own JID. Only the aggregate "all verified" message is shown here.
            runOnUiThread(() ->
                    Toast.makeText(this,
                            R.string.all_omemo_keys_have_been_verified, Toast.LENGTH_LONG)
                            .show());
        }
        if (mAccount == null) return;
        // Do NOT flip graceExpired here. hasPendingKeyFetches can legitimately
        // report "no pending" in transient windows (e.g. between one contact
        // finishing and another starting its session build, or when a contact
        // has no OMEMO devices at all), and if we flip the grace flag in those
        // windows every other still-fetching contact is immediately marked
        // unfetchable and painted red. The only author of graceExpired = true
        // should be the 15 s timer via onGraceExpired().
        //
        // Reload + render must run together on the UI thread: this method is
        // dispatched from the AxolotlService key-fetch thread, but the maps
        // (ownKeysToTrust / foreignKeysToTrust) are also read by populateView
        // on the UI thread. Touching them from two threads at once produces
        // ConcurrentModificationException.
        runOnUiThread(() -> {
            reloadFingerprints();
            // Early-finish path: if nothing at all is left to show, close the
            // activity — no need to wait the full 15 s when there is nothing
            // the user could possibly review.
            if (foreignKeysToTrust.isEmpty()
                    && ownKeysToTrust.isEmpty()
                    && unfetchableContacts.isEmpty()) {
                graceHandler.removeCallbacksAndMessages(null);
                finishOk();
                return;
            }
            // Render immediately — bypass the refreshUi throttle so contacts
            // whose keys just arrived disappear from the list in real time
            // instead of waiting up to 500 ms.
            populateView();
        });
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
        MultiLineToast.show(this, message, duration);
    }

    @Override
    protected void processFingerprintVerification(final MiniUri.Xmpp uri) {
        if (mAccount != null && uri.hasOmemoFingerprints()) {
            final Jid scannedJid = uri.asJid();
            if (contactJids.contains(scannedJid)) {
                xmppConnectionService.verifyFingerprints(
                        mAccount.getRoster().getContact(scannedJid),
                        uri.getOmemoFingerprints());
                reloadFingerprints();
                Toast.makeText(this, R.string.verified_fingerprints, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this,
                        R.string.barcode_does_not_contain_fingerprints_for_this_chat,
                        Toast.LENGTH_SHORT).show();
            }
        }
        populateView();
    }
}
