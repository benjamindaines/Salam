package eu.siacs.conversations.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.databinding.DataBindingUtil;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityStoryShareBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.ui.adapter.MediaAdapter;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.ui.util.GridManager;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.manager.StoryManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class StoryShareActivity extends XmppActivity {

    public static final String EXTRA_ACCOUNT = "account";

    public static final String PREF_OMEMO = "story_prefs";
    public static final String KEY_OMEMO_ENABLED = "story_omemo_enabled";
    public static final String PREF_AUDIENCE = "story_audience";
    public static final String KEY_AUDIENCE_MODE = "audience_mode";
    public static final String KEY_EXCEPT_JIDS = "except_jids";
    public static final String KEY_SELECTED_JIDS = "selected_jids";

    public static final String KEY_STORY_TYPE = "story_type";

    private static final String MODE_ALL = "all";
    private static final String MODE_EXCEPT = "except";
    private static final String MODE_SELECTED = "selected";

    private ActivityStoryShareBinding binding;
    private Account account;
    private String currentAudienceMode = MODE_ALL;
    private String selectedStoryMode = null;
    private String pendingPickerKey;

    private final ActivityResultLauncher<Intent> audiencePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null
                        && pendingPickerKey != null) {
                    final var jids = result.getData().getStringArrayListExtra(
                            StoryAudiencePickerActivity.EXTRA_SELECTED_JIDS);
                    if (jids != null) {
                        getAudiencePrefs().edit()
                                .putStringSet(keyFor(pendingPickerKey), new HashSet<>(jids))
                                .apply();
                    }
                }
                pendingPickerKey = null;
                updateAudienceUI();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = DataBindingUtil.setContentView(this, R.layout.activity_story_share);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        setSupportActionBar(binding.toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(R.string.story_publish);
        }
        binding.toolbar.setNavigationOnClickListener(v -> finish());

        // Story type cards
        binding.cardText.setOnClickListener(v -> selectStoryType(null));
        binding.cardCapture.setOnClickListener(v -> selectStoryType(StoryPublisherActivity.MODE_CAPTURE));
        binding.cardGallery.setOnClickListener(v -> selectStoryType(StoryPublisherActivity.MODE_GALLERY));

        // Audience cards
        binding.cardAudienceAll.setOnClickListener(v -> selectAudience(MODE_ALL));
        binding.cardAudienceExcept.setOnClickListener(v -> selectAudience(MODE_EXCEPT));
        binding.cardAudienceSelected.setOnClickListener(v -> selectAudience(MODE_SELECTED));

        // One-time view requires OMEMO — keep its switch gated on the encryption
        // state, and re-evaluate whenever the user flips the OMEMO toggle.
        binding.omemoSwitch.setOnCheckedChangeListener((b, checked) -> updateViewOnceEnabled());

        // Edit audience button
        binding.editAudience.setOnClickListener(v -> {
            if (MODE_EXCEPT.equals(currentAudienceMode)) {
                openPicker(getString(R.string.story_audience_exclude_title), KEY_EXCEPT_JIDS);
            } else if (MODE_SELECTED.equals(currentAudienceMode)) {
                openPicker(getString(R.string.story_audience_select_title), KEY_SELECTED_JIDS);
            }
        });

        // Next button
        binding.nextButton.setOnClickListener(v -> launch());

        // Open with the Text card focused so keyboard users can arrow-navigate
        // the form from there.
        binding.cardText.post(() -> binding.cardText.requestFocus());

        // Keep the audience-preview box (avatar strip) out of the D-pad order so
        // arrow navigation skips it and lands on the "Edit … selected" button.
        binding.audiencePreviewCard.setFocusable(false);
        binding.audienceAvatars.setFocusable(false);
        binding.audienceAvatars.setDescendantFocusability(
                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    /** Enter / Space / D-pad-center activate whatever control has focus —
     *  selecting a story-type / audience card or toggling the OMEMO / one-time
     *  switches. (Views handle Enter/center by default, but not Space; this
     *  unifies them and avoids the default firing twice.) */
    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        switch (event.getKeyCode()) {
            case android.view.KeyEvent.KEYCODE_SPACE:
            case android.view.KeyEvent.KEYCODE_ENTER:
            case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                final View focused = getCurrentFocus();
                if (focused != null && focused.isClickable()) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && event.getRepeatCount() == 0) {
                        focused.performClick();
                    }
                    return true; // consume down+up so the default click doesn't double-fire
                }
                break;
            default:
                break;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (account != null) updateAudienceUI();
    }

    @Override
    protected void onBackendConnected() {
        final String jid = getIntent().getStringExtra(EXTRA_ACCOUNT);
        if (jid != null) {
            for (final Account a : xmppConnectionService.getAccounts()) {
                if (a.getJid().asBareJid().toString().equals(jid)) {
                    account = a;
                    break;
                }
            }
        }
        if (account == null && !xmppConnectionService.getAccounts().isEmpty()) {
            account = xmppConnectionService.getAccounts().get(0);
        }
        // Restore saved per-account state now that we know which account we're on
        selectStoryType(getAudiencePrefs().getString(keyFor(KEY_STORY_TYPE), null));
        binding.omemoSwitch.setChecked(
                getSharedPreferences(PREF_OMEMO, MODE_PRIVATE)
                        .getBoolean(keyFor(KEY_OMEMO_ENABLED), false));
        currentAudienceMode = getAudiencePrefs().getString(keyFor(KEY_AUDIENCE_MODE), MODE_ALL);
        updateAudienceUI();
    }

    @Override
    protected void refreshUiReal() {}

    // --- Story type selection ---

    private void selectStoryType(final String mode) {
        selectedStoryMode = mode;
        binding.cardText.setChecked(mode == null);
        binding.cardCapture.setChecked(StoryPublisherActivity.MODE_CAPTURE.equals(mode));
        binding.cardGallery.setChecked(StoryPublisherActivity.MODE_GALLERY.equals(mode));
    }

    // --- Audience selection ---

    private void selectAudience(final String mode) {
        currentAudienceMode = mode;
        getAudiencePrefs().edit().putString(keyFor(KEY_AUDIENCE_MODE), mode).apply();
        updateAudienceUI();
    }

    private void updateAudienceUI() {
        // Card check states
        binding.cardAudienceAll.setChecked(MODE_ALL.equals(currentAudienceMode));
        binding.cardAudienceExcept.setChecked(MODE_EXCEPT.equals(currentAudienceMode));
        binding.cardAudienceSelected.setChecked(MODE_SELECTED.equals(currentAudienceMode));

        // Avatar preview + edit button
        final boolean restricted = !MODE_ALL.equals(currentAudienceMode);
        final Set<String> jids;
        if (MODE_EXCEPT.equals(currentAudienceMode)) {
            jids = getAudiencePrefs().getStringSet(keyFor(KEY_EXCEPT_JIDS), Collections.emptySet());
        } else if (MODE_SELECTED.equals(currentAudienceMode)) {
            jids = getAudiencePrefs().getStringSet(keyFor(KEY_SELECTED_JIDS), Collections.emptySet());
        } else {
            jids = Collections.emptySet();
        }

        if (restricted && !jids.isEmpty() && account != null) {
            showAvatarGrid(jids);
            binding.audiencePreviewCard.setVisibility(View.VISIBLE);
            if (MODE_EXCEPT.equals(currentAudienceMode)) {
                binding.editAudience.setText(getString(R.string.story_audience_edit_except, jids.size()));
            } else {
                binding.editAudience.setText(getString(R.string.story_audience_edit_selected, jids.size()));
            }
        } else if (restricted) {
            binding.audiencePreviewCard.setVisibility(View.VISIBLE);
            binding.audienceAvatars.setVisibility(View.GONE);
            if (MODE_EXCEPT.equals(currentAudienceMode)) {
                binding.editAudience.setText(R.string.story_audience_exclude_title);
            } else {
                binding.editAudience.setText(R.string.story_audience_select_title);
            }
        } else {
            binding.audiencePreviewCard.setVisibility(View.GONE);
        }

        // Encryption row
        if (restricted) {
            binding.omemoRow.setVisibility(View.GONE);
            binding.omemoForcedRow.setVisibility(View.VISIBLE);
        } else {
            binding.omemoRow.setVisibility(View.VISIBLE);
            binding.omemoForcedRow.setVisibility(View.GONE);
        }
        updateViewOnceEnabled();
    }

    /** One-time view only makes sense when the story is encrypted (only OMEMO
     *  clients can view it at all), so disable the toggle unless OMEMO is on —
     *  either forced by a restricted audience or via the OMEMO switch. */
    private void updateViewOnceEnabled() {
        final boolean omemoOn = !MODE_ALL.equals(currentAudienceMode)
                || binding.omemoSwitch.isChecked();
        binding.viewOnceSwitch.setEnabled(omemoOn);
        binding.viewOnceRow.setAlpha(omemoOn ? 1f : 0.4f);
        if (!omemoOn && binding.viewOnceSwitch.isChecked()) {
            binding.viewOnceSwitch.setChecked(false);
        }
    }

    private boolean avatarGridInitialized = false;

    private void showAvatarGrid(final Set<String> jids) {
        if (!avatarGridInitialized) {
            GridManager.setupLayoutManager(this, binding.audienceAvatars, R.dimen.media_size);
            avatarGridInitialized = true;
        }
        binding.audienceAvatars.setVisibility(View.VISIBLE);
        binding.audienceAvatars.setAdapter(new AudienceAvatarAdapter(new ArrayList<>(jids)));
    }

    // --- Launch ---

    private void launch() {
        if (account == null) return;

        getSharedPreferences(PREF_OMEMO, MODE_PRIVATE).edit()
                .putBoolean(keyFor(KEY_OMEMO_ENABLED), binding.omemoSwitch.isChecked()).apply();
        getAudiencePrefs().edit().putString(keyFor(KEY_STORY_TYPE), selectedStoryMode).apply();

        final Set<String> audJids;
        if (MODE_EXCEPT.equals(currentAudienceMode)) {
            final var exceptJids = getAudiencePrefs().getStringSet(keyFor(KEY_EXCEPT_JIDS), null);
            audJids = (exceptJids != null && !exceptJids.isEmpty()) ? exceptJids : null;
        } else if (MODE_SELECTED.equals(currentAudienceMode)) {
            final var selectedJids = getAudiencePrefs().getStringSet(keyFor(KEY_SELECTED_JIDS), null);
            if (selectedJids == null || selectedJids.isEmpty()) {
                new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.story_audience_none_selected)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                return;
            }
            audJids = selectedJids;
        } else {
            audJids = null;
        }

        // One-time view forces OMEMO (only encrypted clients can view it at all).
        final boolean viewOnce = binding.viewOnceSwitch.isChecked();
        // Except and Selected always use OMEMO; My contacts = user's choice
        final boolean encrypted = !MODE_ALL.equals(currentAudienceMode)
                || binding.omemoSwitch.isChecked()
                || viewOnce;

        if (encrypted) {
            // Prepare OMEMO for the audience exactly like a 1:1 send: refresh
            // device lists + build sessions (so a recipient's newly-added device
            // is discovered), then decide trust on the fresh keys before going
            // to the publisher. Async — it continues the flow itself.
            prepareEncryptionThenProceed(encrypted, currentAudienceMode, audJids, viewOnce);
            return;
        }
        guardThenLaunchPublisher(encrypted, currentAudienceMode, audJids, viewOnce);
    }

    /**
     * Feature Guard at "Next": for an encrypted story, fetch the selected
     * audience's device-features live (force-fetch), then warn — exactly like the
     * private-group send dialog — listing recipients whose devices support none of
     * the story's features (omemo-story, plus view-once-story when applicable).
     * Send anyway / Try again (re-fetch) / Cancel. The encryption itself still
     * only targets supporting devices.
     */
    private void guardThenLaunchPublisher(final boolean encrypted, final String audMode,
            final Set<String> audJids, final boolean viewOnce) {
        // Feature Guard only matters for VIEW-ONCE stories — that's the critical
        // case. A plain story (encrypted or not) sends as before, no query.
        if (!viewOnce) {
            launchPublisher(encrypted, audMode, audJids, viewOnce);
            return;
        }
        if (!encrypted
                || !new eu.siacs.conversations.AppSettings(this).isFeatureGuardEnabled()) {
            // Guard off (or unencrypted) → no support verification. Warn that a
            // view-once story isn't guaranteed on other apps, then proceed.
            Toast.makeText(this, R.string.view_once_warning, Toast.LENGTH_LONG).show();
            launchPublisher(encrypted, audMode, audJids, viewOnce);
            return;
        }
        final var connection = account.getXmppConnection();
        final var axolotl = account.getAxolotlService();
        if (connection == null || axolotl == null) {
            launchPublisher(encrypted, audMode, audJids, viewOnce);
            return;
        }
        final var manager =
                connection.getManager(
                        eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class);
        final var targets =
                axolotl.getStoryAudienceTargets(audMode != null ? audMode : "all", audJids);
        // Debounce: a single in-flight query — extra "Next" taps during the
        // fetch delay are ignored (the flag clears when the result arrives).
        if (mGuardQuerying) return;
        mGuardQuerying = true;
        // A view-once story needs both omemo-story and view-once-story support.
        final java.util.List<String> required = new ArrayList<>();
        required.add(eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.FEATURE_OMEMO_STORY);
        required.add(
                eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager
                        .FEATURE_VIEW_ONCE_STORY);
        final Runnable cancelCompatibilityToast =
                eu.siacs.conversations.ui.util.CompatibilityToast.showAfterDelay(this);
        manager.queryFeatures(
                targets,
                required,
                result -> {
                    cancelCompatibilityToast.run();
                    mGuardQuerying = false;
                    if (isFinishing() || isDestroyed()) return;
                    switch (result.state) {
                        case FAILED ->
                                Toast.makeText(
                                                this,
                                                R.string.feature_query_failed,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case NONE ->
                                // Nobody in the audience supports view-once → don't
                                // send (mirrors the group editor's "no support").
                                Toast.makeText(
                                                this,
                                                R.string.feature_group_none,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case UNTRUSTED ->
                                Toast.makeText(
                                                this,
                                                R.string.feature_untrusted_present,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case SUPPORTED -> {
                            final java.util.List<String> missing =
                                    audienceDisplayNames(result.unsupported);
                            if (missing.isEmpty()) {
                                launchPublisher(encrypted, audMode, audJids, viewOnce);
                            } else {
                                final java.util.List<String> ok =
                                        audienceDisplayNames(result.supported);
                                final androidx.appcompat.app.AlertDialog dialog =
                                        new MaterialAlertDialogBuilder(this)
                                        .setTitle(R.string.feature_compatibility_title)
                                        .setMessage(
                                                eu.siacs.conversations.utils.UIHelper
                                                        .compatibilityList(this, ok, missing))
                                        .setPositiveButton(
                                                R.string.send_anyway,
                                                (d, w) ->
                                                        launchPublisher(
                                                                encrypted, audMode, audJids,
                                                                viewOnce))
                                        .setNegativeButton(R.string.cancel, null)
                                        .create();
                                dialog.setOnShowListener(d -> {
                                    final var pos = dialog.getButton(
                                            android.content.DialogInterface.BUTTON_POSITIVE);
                                    if (pos != null) pos.requestFocus();
                                });
                                dialog.show();
                            }
                        }
                    }
                });
    }

    private java.util.List<String> audienceDisplayNames(final java.util.List<Jid> jids) {
        final java.util.List<String> names = new ArrayList<>();
        if (jids == null) return names;
        for (final Jid jid : jids) {
            final var contact = account.getRoster().getContact(jid.asBareJid());
            names.add(contact != null ? contact.getDisplayName() : jid.asBareJid().toString());
        }
        return names;
    }

    private void launchPublisher(final boolean encrypted, final String audMode,
            final Set<String> audJids, final boolean viewOnce) {
        final Intent intent = new Intent(this, StoryPublisherActivity.class);
        intent.putExtra(StoryPublisherActivity.EXTRA_ACCOUNT,
                account.getJid().asBareJid().toString());
        intent.putExtra(StoryPublisherActivity.EXTRA_ENCRYPTED, encrypted);
        intent.putExtra(StoryPublisherActivity.EXTRA_VIEW_ONCE, viewOnce);
        if (selectedStoryMode != null) {
            intent.putExtra(StoryPublisherActivity.EXTRA_MODE, selectedStoryMode);
        }
        intent.putExtra(StoryPublisherActivity.EXTRA_AUDIENCE_MODE, audMode);
        if (audJids != null && !audJids.isEmpty()) {
            intent.putStringArrayListExtra(StoryPublisherActivity.EXTRA_AUDIENCE_JIDS,
                    new ArrayList<>(audJids));
        }
        publisherLauncher.launch(intent);
    }

    /**
     * Refresh the audience's OMEMO device lists and build sessions (so a
     * recipient's newly-added device is discovered, like a 1:1 send), then —
     * once the fetch lands — decide trust on the fresh keys. Always continues
     * the flow itself (dialog or publisher); the caller just returns.
     */
    /** While busy, replace the Next label with a centered spinner and disable taps. */
    private void setNextBusy(final boolean busy) {
        binding.nextButton.setEnabled(!busy);
        binding.nextButton.setText(busy ? "" : getString(R.string.next));
        binding.nextProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void prepareEncryptionThenProceed(final boolean encrypted, final String audMode,
            final Set<String> audJids, final boolean viewOnce) {
        final var axolotlService = account.getAxolotlService();
        if (axolotlService == null) {
            setNextBusy(false);
            guardThenLaunchPublisher(encrypted, audMode, audJids, viewOnce);
            return;
        }
        if (mGuardQuerying) return; // debounce duplicate "Next" taps
        mGuardQuerying = true;
        // Swap the Next label for a spinner while OMEMO keys are prepared
        // (refresh device lists + build sessions). The callback below can lag on
        // the slowest contact's device-list IQ, so without this the button looks
        // frozen. Compatibility filtering is a one-time-view-only concern,
        // handled in guardThenLaunchPublisher.
        setNextBusy(true);
        axolotlService.createSessionsForStoryAudience(
                audMode != null ? audMode : "all", audJids,
                () -> runOnUiThread(() -> {
                    mGuardQuerying = false;
                    setNextBusy(false);
                    if (isFinishing() || isDestroyed()) return;
                    decideTrustThenProceed(encrypted, audMode, audJids, viewOnce);
                }));
    }

    private void decideTrustThenProceed(final boolean encrypted, final String audMode,
            final Set<String> audJids, final boolean viewOnce) {
        final var axolotlService = account.getAxolotlService();
        if (axolotlService == null) {
            guardThenLaunchPublisher(encrypted, audMode, audJids, viewOnce);
            return;
        }
        final String skipKey = StoryTrustActivity.KEY_SKIP_JIDS + "__"
                + account.getJid().asBareJid().toString();
        final java.util.Set<String> skipJids = getSharedPreferences(
                StoryTrustActivity.PREFS_STORY_TRUST_SKIP, MODE_PRIVATE)
                .getStringSet(skipKey, Collections.emptySet());
        final var targets = axolotlService.getStoryAudienceTargets(
                audMode != null ? audMode : "all", audJids);
        // BTBV-aware: when Blind Trust Before Verification is on, auto-promote
        // every still-undecided key for the story audience to TRUSTED before
        // deciding whether the trust dialog needs to open. Mirrors the chat
        // and forward gates.
        axolotlService.blindTrustUndecidedIfEnabled(targets);
        boolean needsDialog = false;
        if (!axolotlService.getKeysWithTrust(
                eu.siacs.conversations.crypto.axolotl.FingerprintStatus.createActiveUndecided()).isEmpty()) {
            needsDialog = true;
        }
        // Like the 1:1 gate (trustKeysIfNeeded): a key still being fetched — e.g.
        // a recipient's brand-new device whose bundle is in flight after the
        // refresh above — counts as needing a decision, so the dialog opens and
        // waits instead of publishing without it. Only while online, though: the
        // trust dialog can't fetch anything offline, so offline we just publish
        // from cached sessions (don't trap the user in a dialog that can't load).
        if (!needsDialog && account.isOnlineAndConnected()
                && axolotlService.hasPendingKeyFetches(targets)) {
            needsDialog = true;
        }
        if (!needsDialog) {
            for (final eu.siacs.conversations.xmpp.Jid jid : targets) {
                if ("all".equals(audMode) && skipJids.contains(jid.toString())) continue;
                if (!axolotlService.getKeysWithTrust(
                        eu.siacs.conversations.crypto.axolotl.FingerprintStatus.createActiveUndecided(), jid).isEmpty()
                        || axolotlService.getNumTrustedKeys(jid) == 0) {
                    needsDialog = true;
                    break;
                }
            }
        }
        if (needsDialog) {
            pendingEncrypted = encrypted;
            pendingAudMode = audMode;
            pendingAudJids = audJids;
            pendingViewOnce = viewOnce;
            final Intent intent = new Intent(this, StoryTrustActivity.class);
            intent.putExtra(EXTRA_ACCOUNT, account.getJid().asBareJid().toString());
            if (audMode != null) intent.putExtra("audience_mode", audMode);
            if (audJids != null) intent.putStringArrayListExtra("audience_jids",
                    new ArrayList<>(audJids));
            trustLauncher.launch(intent);
            return;
        }
        guardThenLaunchPublisher(encrypted, audMode, audJids, viewOnce);
    }

    private boolean mGuardQuerying = false;
    private boolean pendingEncrypted;
    private String pendingAudMode;
    private Set<String> pendingAudJids;
    private boolean pendingViewOnce;

    private final ActivityResultLauncher<Intent> trustLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) {
                    guardThenLaunchPublisher(
                            pendingEncrypted, pendingAudMode, pendingAudJids, pendingViewOnce);
                }
            });

    private final ActivityResultLauncher<Intent> publisherLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) {
                    finish();
                }
            });

    private void openPicker(final String title, final String prefsKey) {
        pendingPickerKey = prefsKey;
        final var savedJids = getAudiencePrefs().getStringSet(keyFor(prefsKey), Collections.emptySet());
        final Intent intent = new Intent(this, StoryAudiencePickerActivity.class);
        intent.putExtra(StoryAudiencePickerActivity.EXTRA_PICKER_TITLE, title);
        // Scope the picker to the story's account so it doesn't mix in contacts
        // from other logged-in accounts.
        if (account != null) {
            intent.putExtra(StoryAudiencePickerActivity.EXTRA_ACCOUNT,
                    account.getJid().asBareJid().toString());
        }
        intent.putStringArrayListExtra(StoryAudiencePickerActivity.EXTRA_PRESELECTED_JIDS,
                new ArrayList<>(savedJids));
        audiencePickerLauncher.launch(intent);
    }

    private SharedPreferences getAudiencePrefs() {
        return getSharedPreferences(PREF_AUDIENCE, MODE_PRIVATE);
    }

    /** Suffix a story preference key with the current account's bare JID so
     *  that audience selections, story type, and OMEMO choice are kept
     *  separate across accounts. */
    private String keyFor(final String base) {
        if (account == null) return base;
        return base + "__" + account.getJid().asBareJid().toString();
    }

    /** Remove all story preference entries that end with the given account's
     *  JID suffix. Called from XmppConnectionService.deleteAccount so that
     *  re-adding a deleted account starts with a clean slate. */
    public static void clearAccountData(final android.content.Context ctx, final String jid) {
        final String suffix = "__" + jid;
        clearSuffixed(ctx.getSharedPreferences(PREF_AUDIENCE, MODE_PRIVATE), suffix);
        clearSuffixed(ctx.getSharedPreferences(PREF_OMEMO, MODE_PRIVATE), suffix);
    }

    private static void clearSuffixed(final SharedPreferences prefs, final String suffix) {
        final SharedPreferences.Editor editor = prefs.edit();
        for (final String key : prefs.getAll().keySet()) {
            if (key.endsWith(suffix)) editor.remove(key);
        }
        editor.apply();
    }

    // --- Avatar adapter ---

    private class AudienceAvatarAdapter
            extends androidx.recyclerview.widget.RecyclerView.Adapter<AudienceAvatarAdapter.VH> {

        private final java.util.List<String> jidList;

        AudienceAvatarAdapter(final java.util.List<String> jids) {
            this.jidList = jids;
        }

        @androidx.annotation.NonNull
        @Override
        public VH onCreateViewHolder(@androidx.annotation.NonNull android.view.ViewGroup parent, int viewType) {
            final eu.siacs.conversations.databinding.ItemUserPreviewBinding binding =
                    DataBindingUtil.inflate(
                            getLayoutInflater(),
                            R.layout.item_user_preview,
                            parent,
                            false);
            return new VH(binding);
        }

        @Override
        public void onBindViewHolder(@androidx.annotation.NonNull VH holder, int position) {
            if (account == null) return;
            final String jid = jidList.get(position);
            final Contact contact = account.getRoster().getContact(Jid.of(jid));
            if (contact != null) {
                AvatarWorkerTask.loadAvatar(contact, holder.binding.avatar, R.dimen.media_size);
            }
            // Long-press an audience avatar to reveal that recipient's JID —
            // handy when several contacts share a display name.
            holder.binding.avatar.setOnLongClickListener(v -> {
                Toast.makeText(StoryShareActivity.this, jid, Toast.LENGTH_SHORT).show();
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return jidList.size();
        }

        class VH extends androidx.recyclerview.widget.RecyclerView.ViewHolder {
            final eu.siacs.conversations.databinding.ItemUserPreviewBinding binding;
            VH(eu.siacs.conversations.databinding.ItemUserPreviewBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
