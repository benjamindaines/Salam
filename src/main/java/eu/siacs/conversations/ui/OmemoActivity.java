package eu.siacs.conversations.ui;

import android.content.SharedPreferences;
import android.os.Build;
import android.text.InputFilter;
import android.view.ContextMenu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.crypto.axolotl.XmppAxolotlSession;
import eu.siacs.conversations.databinding.ItemDeviceFingerprintBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.utils.CryptoHelper;
import eu.siacs.conversations.utils.XEP0392Helper;

public abstract class OmemoActivity extends QrCodeScanningActivity {

    private Account mSelectedAccount;
    protected String mSelectedFingerprint;

    /** Trust-dialog subclasses set this so a key card's only D-pad-focusable
     *  element is its trust toggle (Cancel / Done are the other focus stops). */
    protected boolean rowClickTogglesTrust = false;

    protected MiniUri.Xmpp mPendingFingerprintVerificationUri = null;

    @Override
    public void onCreateContextMenu(
            ContextMenu menu, View v, ContextMenu.ContextMenuInfo menuInfo) {
        super.onCreateContextMenu(menu, v, menuInfo);
        Object account = v.getTag(R.id.TAG_ACCOUNT);
        Object fingerprint = v.getTag(R.id.TAG_FINGERPRINT);
        Object fingerprintStatus = v.getTag(R.id.TAG_FINGERPRINT_STATUS);
        if (account instanceof Account
                && fingerprint instanceof String
                && fingerprintStatus instanceof FingerprintStatus) {
            getMenuInflater().inflate(R.menu.omemo_key_context, menu);
            MenuItem distrust = menu.findItem(R.id.distrust_key);
            MenuItem verifyScan = menu.findItem(R.id.verify_scan);
            if (this instanceof TrustKeysActivity) {
                distrust.setVisible(false);
                verifyScan.setVisible(false);
            } else {
                FingerprintStatus status = (FingerprintStatus) fingerprintStatus;
                if (!status.isActive() || status.isVerified()) {
                    verifyScan.setVisible(false);
                }
                distrust.setVisible(
                        status.isVerified() || (!status.isActive() && status.isTrusted()));
            }
            // TODO can we rework this into using Intents?
            this.mSelectedAccount = (Account) account;
            this.mSelectedFingerprint = (String) fingerprint;
        }
    }

    @Override
    public boolean onContextItemSelected(final MenuItem item) {
        final var itemId = item.getItemId();
        if (itemId == R.id.distrust_key) {
            showPurgeKeyDialog(mSelectedAccount, mSelectedFingerprint);
            return true;
        } else if (itemId == R.id.copy_omemo_key) {
            copyOmemoFingerprint(mSelectedFingerprint);
            return true;
        } else if (itemId == R.id.verify_scan) {
            requestPermissionAndScanQrCode();
            return true;
        } else {
            return super.onContextItemSelected(item);
        }
    }

    protected void onQrCodeScanned(final String code) {
        final MiniUri miniUri;
        try {
            miniUri = MiniUri.tryParse(code.trim());
        } catch (final IllegalArgumentException e) {
            Toast.makeText(this, R.string.invalid_barcode, Toast.LENGTH_LONG).show();
            return;
        }
        if (miniUri instanceof MiniUri.Xmpp xmpp && xmpp.isAddress()) {
            if (xmppConnectionServiceBound) {
                processFingerprintVerification(xmpp);
            } else {
                this.mPendingFingerprintVerificationUri = xmpp;
            }
        } else if (miniUri instanceof MiniUri.Transformable transformable
                && transformable.transform() instanceof MiniUri.Xmpp xmpp
                && xmpp.isAddress()) {
            if (xmppConnectionServiceBound) {
                processFingerprintVerification(xmpp);
            } else {
                this.mPendingFingerprintVerificationUri = xmpp;
            }
        } else {
            Toast.makeText(this, R.string.invalid_barcode, Toast.LENGTH_LONG).show();
        }
    }

    protected abstract void processFingerprintVerification(MiniUri.Xmpp uri);

    protected void copyOmemoFingerprint(String fingerprint) {
        if (copyTextToClipboard(
                        CryptoHelper.prettifyFingerprint(fingerprint.substring(2)),
                        R.string.omemo_fingerprint)
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.toast_message_omemo_fingerprint, Toast.LENGTH_SHORT)
                    .show();
        }
    }

    protected ItemDeviceFingerprintBinding addFingerprintRow(
            LinearLayout keys, final XmppAxolotlSession session, boolean highlight) {
        final Account account = session.getAccount();
        final String fingerprint = session.getFingerprint();
        return addFingerprintRowWithListeners(
                keys,
                session.getAccount(),
                fingerprint,
                highlight,
                session.getTrust(),
                true,
                true,
                (buttonView, isChecked) ->
                        account.getAxolotlService()
                                .setFingerprintTrust(
                                        fingerprint, FingerprintStatus.createActive(isChecked)));
    }

    protected ItemDeviceFingerprintBinding addFingerprintRowWithListeners(
            LinearLayout keys,
            final Account account,
            final String fingerprint,
            boolean highlight,
            FingerprintStatus status,
            boolean showTag,
            boolean undecidedNeedEnablement,
            CompoundButton.OnCheckedChangeListener onCheckedChangeListener) {
        ItemDeviceFingerprintBinding binding =
                DataBindingUtil.inflate(
                        getLayoutInflater(), R.layout.item_device_fingerprint, keys, true);
        binding.tglTrust.setVisibility(View.VISIBLE);
        registerForContextMenu(binding.getRoot());
        binding.getRoot().setTag(R.id.TAG_ACCOUNT, account);
        binding.getRoot().setTag(R.id.TAG_FINGERPRINT, fingerprint);
        binding.getRoot().setTag(R.id.TAG_FINGERPRINT_STATUS, status);
        boolean x509 =
                Config.X509_VERIFICATION
                        && status.getTrust() == FingerprintStatus.Trust.VERIFIED_X509;
        final View.OnClickListener toast;
        binding.tglTrust.setChecked(status.isTrusted());
        binding.tglTrust.jumpDrawablesToCurrentState();

        if (status.isActive()) {
            binding.key.setTextColor(
                    MaterialColors.getColor(
                            binding.key, com.google.android.material.R.attr.colorOnSurface));
            binding.keyType.setTextColor(
                    MaterialColors.getColor(
                            binding.keyType, com.google.android.material.R.attr.colorOnSurface));
            if (status.isVerified()) {
                binding.verifiedFingerprint.setVisibility(View.VISIBLE);
                binding.verifiedFingerprint.setAlpha(1.0f);
                binding.tglTrust.setVisibility(View.GONE);
                binding.verifiedFingerprint.setOnClickListener(
                        v ->
                                replaceToast(
                                        getString(R.string.this_device_has_been_verified), false));
                toast = null;
            } else {
                binding.verifiedFingerprint.setVisibility(View.GONE);
                binding.tglTrust.setVisibility(View.VISIBLE);
                binding.tglTrust.setOnCheckedChangeListener(onCheckedChangeListener);
                if (status.getTrust() == FingerprintStatus.Trust.UNDECIDED
                        && undecidedNeedEnablement) {
                    binding.buttonEnableDevice.setVisibility(View.VISIBLE);
                    binding.buttonEnableDevice.setOnClickListener(
                            v -> {
                                account.getAxolotlService()
                                        .setFingerprintTrust(
                                                fingerprint, FingerprintStatus.createActive(false));
                                binding.buttonEnableDevice.setVisibility(View.GONE);
                                binding.tglTrust.setVisibility(View.VISIBLE);
                            });
                    binding.tglTrust.setVisibility(View.GONE);
                } else {
                    binding.tglTrust.setOnClickListener(null);
                    binding.tglTrust.setEnabled(true);
                }
                toast = v -> hideToast();
            }
        } else {
            binding.key.setTextColor(
                    MaterialColors.getColor(
                            binding.key, com.google.android.material.R.attr.colorOnSurfaceVariant));
            binding.keyType.setTextColor(
                    MaterialColors.getColor(
                            binding.keyType,
                            com.google.android.material.R.attr.colorOnSurfaceVariant));
            toast = v -> replaceToast(getString(R.string.this_device_is_no_longer_in_use), false);
            if (status.isVerified()) {
                binding.tglTrust.setVisibility(View.GONE);
                binding.verifiedFingerprint.setVisibility(View.VISIBLE);
                binding.verifiedFingerprint.setAlpha(0.4368f);
                binding.verifiedFingerprint.setOnClickListener(toast);
            } else {
                binding.tglTrust.setVisibility(View.VISIBLE);
                binding.verifiedFingerprint.setVisibility(View.GONE);
                binding.tglTrust.setEnabled(false);
            }
        }

        binding.getRoot().setOnClickListener(toast);
        binding.key.setOnClickListener(toast);
        binding.keyType.setOnClickListener(toast);
        if (rowClickTogglesTrust) {
            // Trust dialogs: only the trust toggle is keyboard-reachable inside a
            // key card (not the row / fingerprint text), so D-pad nav moves
            // Cancel → toggle(s) → Done. Enter on the focused toggle flips it.
            binding.getRoot().setFocusable(false);
            binding.key.setFocusable(false);
            binding.keyType.setFocusable(false);
            binding.verifiedFingerprint.setFocusable(false);
            binding.tglTrust.setFocusable(true);
            // Enter / Space / center on the focused toggle flips it (the switch
            // doesn't reliably toggle on Enter on its own).
            binding.tglTrust.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                        && (keyCode == android.view.KeyEvent.KEYCODE_ENTER
                                || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
                                || keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == android.view.KeyEvent.KEYCODE_SPACE)
                        && v.isEnabled() && v.getVisibility() == View.VISIBLE) {
                    ((android.widget.CompoundButton) v).toggle();
                    return true;
                }
                return false;
            });
        }
        if (showTag) {
            binding.keyType.setText(
                    getString(x509 ? R.string.omemo_fingerprint_x509 : R.string.omemo_fingerprint));
        } else {
            binding.keyType.setVisibility(View.GONE);
        }
        if (highlight) {
            binding.keyType.setTextColor(
                    MaterialColors.getColor(
                            binding.keyType,
                            com.google.android.material.R.attr.colorPrimaryVariant));
            binding.keyType.setText(
                    getString(
                            x509
                                    ? R.string.omemo_fingerprint_x509_selected_message
                                    : R.string.omemo_fingerprint_selected_message));
        } else {
            binding.keyType.setText(
                    getString(x509 ? R.string.omemo_fingerprint_x509 : R.string.omemo_fingerprint));
        }

        binding.key.setText(CryptoHelper.prettifyFingerprint(fingerprint.substring(2)));

        // Device name (user-assigned label, colored with XEP-0392)
        final String deviceName = getDeviceName(fingerprint);
        applyDeviceName(binding, deviceName);
        // Salam badge — shown when this fingerprint has a record in the owner's
        // DEVICE_FEATURES PEP node (i.e. it's a Salam client, web or Android).
        applySalamBadge(binding, hasSalamRecord(account, fingerprint));
        return binding;
    }

    /** Whether {@code fingerprint} (belonging to whichever JID this screen is
     *  about) has a Salam device-features record in PEP. Overridden by the
     *  detail screens that know the relevant JID; default no badge. */
    protected boolean hasSalamRecord(final Account account, final String fingerprint) {
        return false;
    }

    /** Toggle the Salam logo (and its leading separator) on a fingerprint row.
     *  Tints the (white) logo to match the fingerprint label's current text
     *  colour so it tracks the active / inactive / highlighted state. */
    protected void applySalamBadge(
            final ItemDeviceFingerprintBinding binding, final boolean show) {
        binding.salamSeparator.setVisibility(show ? View.VISIBLE : View.GONE);
        binding.salamIcon.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            binding.salamIcon.setColorFilter(binding.keyType.getCurrentTextColor());
        }
    }

    private static final String DEVICE_NAMES_PREF = "omemo_device_names";

    protected String getDeviceName(final String fingerprint) {
        final SharedPreferences prefs =
                getSharedPreferences(DEVICE_NAMES_PREF, MODE_PRIVATE);
        return prefs.getString(fingerprint, null);
    }

    /** Owner-published device names are locked for this long after publish; while
     *  fresh, the local user can't rename that fingerprint. Mirrors the manager's
     *  14-day validity. */
    private static final long OWNER_NAME_VALIDITY_MS = 14L * 24 * 60 * 60 * 1000;
    private static final String DEVICE_NAMES_OWNER_PREF = "omemo_device_names_owner";

    /** The owner-published name locking {@code fingerprint}, or null if it isn't
     *  owner-named or that name has expired (so it can be renamed locally again). */
    protected String ownerLockedName(final String fingerprint) {
        if (fingerprint == null) return null;
        final long ts =
                getSharedPreferences(DEVICE_NAMES_OWNER_PREF, MODE_PRIVATE)
                        .getLong(fingerprint, 0L);
        if (ts <= 0 || (System.currentTimeMillis() - ts) > OWNER_NAME_VALIDITY_MS) {
            return null;
        }
        return getDeviceName(fingerprint);
    }

    protected void setDeviceName(final String fingerprint, final String name) {
        final SharedPreferences prefs =
                getSharedPreferences(DEVICE_NAMES_PREF, MODE_PRIVATE);
        if (name == null || name.trim().isEmpty()) {
            prefs.edit().remove(fingerprint).apply();
        } else {
            prefs.edit().putString(fingerprint, name.trim()).apply();
        }
        if (xmppConnectionService != null) {
            for (final var account : xmppConnectionService.getAccounts()) {
                if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                try {
                    account.getXmppConnection()
                            .getManager(eu.siacs.conversations.xmpp.manager.CompanionManager.class)
                            .broadcastFingerprintUpdate(fingerprint);
                } catch (final Exception ignored) {}
                break;
            }
            // If this fingerprint is one of our own devices, republish its
            // DEVICE_FEATURES row so contacts and our other devices fetch the new
            // name. Self-guards: a no-op on accounts that don't own the key.
            for (final var account : xmppConnectionService.getAccounts()) {
                if (!account.isEnabled() || account.getXmppConnection() == null) continue;
                try {
                    account.getXmppConnection()
                            .getManager(
                                    eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class)
                            .publishOwnDeviceName(fingerprint, name);
                } catch (final Exception ignored) {}
            }
        }
    }

    protected void applyDeviceName(
            final ItemDeviceFingerprintBinding binding, final String name) {
        if (name != null && !name.isEmpty()) {
            binding.deviceName.setText(name);
            binding.deviceName.setTextColor(XEP0392Helper.rgbFromNick(name));
            binding.deviceName.setVisibility(View.VISIBLE);
            binding.deviceNameSeparator.setVisibility(View.VISIBLE);
        } else {
            binding.deviceName.setVisibility(View.GONE);
            binding.deviceNameSeparator.setVisibility(View.GONE);
        }
    }

    protected void showDeviceNameDialog(
            final String fingerprint,
            final ItemDeviceFingerprintBinding binding) {
        showDeviceNameDialog(
                fingerprint, () -> applyDeviceName(binding, getDeviceName(fingerprint)));
    }

    /** Rename dialog usable for any fingerprint view; {@code onChanged} runs after
     *  the name is set or cleared (to refresh whatever UI shows it). */
    protected void showDeviceNameDialog(final String fingerprint, final Runnable onChanged) {
        // Owner-named (and still fresh) → the device's owner set this name; it
        // can't be renamed locally.
        if (ownerLockedName(fingerprint) != null) {
            Toast.makeText(this, R.string.device_named_by_owner, Toast.LENGTH_LONG).show();
            return;
        }
        final TextInputLayout inputLayout = new TextInputLayout(this,
                null, com.google.android.material.R.attr.textInputOutlinedStyle);
        inputLayout.setHint(R.string.device_name_hint);
        inputLayout.setCounterEnabled(true);
        inputLayout.setCounterMaxLength(16);
        inputLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        final int pad = (int) (16 * getResources().getDisplayMetrics().density);
        inputLayout.setPadding(pad, pad / 2, pad, 0);

        final TextInputEditText input = new TextInputEditText(inputLayout.getContext());
        final String current = getDeviceName(fingerprint);
        if (current != null) input.setText(current);
        input.setSelectAllOnFocus(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(16)});
        inputLayout.addView(input);

        final var builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.device_name_title)
                .setView(inputLayout)
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    final String name = input.getText().toString().trim();
                    setDeviceName(fingerprint, name.isEmpty() ? null : name);
                    if (onChanged != null) onChanged.run();
                })
                .setNegativeButton(R.string.cancel, null);
        if (current != null) {
            builder.setNeutralButton(R.string.clear, (dialog, which) -> {
                setDeviceName(fingerprint, null);
                if (onChanged != null) onChanged.run();
            });
        }
        final var dialog = builder.create();
        // Keyboard: keep the name on one line and let Down drop from the input to
        // the dialog buttons (Up from a button returns to the input). Enter does
        // the same as Down — move focus onto the Confirm button (not Cancel, which
        // is where the platform default would land) so the next Enter submits.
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
        dialog.setOnShowListener(d -> {
            // Style buttons: Clear=red, Cancel=gray, OK=green
            final var neutralBtn = dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL);
            if (neutralBtn != null) {
                neutralBtn.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                        neutralBtn, androidx.appcompat.R.attr.colorError));
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                    .setTextColor(getResources().getColor(R.color.story_ring_viewed, getTheme()));
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                    .setTextColor(getResources().getColor(R.color.md_theme_light_primary, getTheme()));
            // Land focus in the text field, not on a button. Done in onShow (and
            // re-asserted on the next frame) so it reliably wins over the
            // dialog's own initial-focus assignment.
            input.requestFocus();
            input.post(input::requestFocus);
        });
        dialog.show();
    }

    /** Clear-only variant for our own OTHER devices: the owner may remove the
     *  published name (it re-appears if that device is still active and
     *  re-announces itself) but not set a new one — each device is the authority
     *  for its own name. */
    protected void showClearDeviceNameDialog(
            final String fingerprint, final ItemDeviceFingerprintBinding binding) {
        final String current = getDeviceName(fingerprint);
        if (current == null || current.isEmpty()) {
            Toast.makeText(this, R.string.no_device_name_to_clear, Toast.LENGTH_SHORT).show();
            return;
        }
        final var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_device_name_title)
                .setMessage(R.string.clear_device_name_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear, (d, w) -> {
                    setDeviceName(fingerprint, null);
                    applyDeviceName(binding, getDeviceName(fingerprint));
                })
                .show();
        final var positive = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                    positive, androidx.appcompat.R.attr.colorError));
        }
        final var negative = dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
        if (negative != null) {
            negative.setTextColor(getResources().getColor(R.color.story_ring_viewed, getTheme()));
        }
    }

    public void showPurgeKeyDialog(final Account account, final String fingerprint) {
        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        builder.setTitle(R.string.distrust_omemo_key);
        builder.setMessage(R.string.distrust_omemo_key_text);
        builder.setNegativeButton(getString(R.string.cancel), null);
        builder.setPositiveButton(
                R.string.confirm,
                (dialog, which) -> {
                    account.getAxolotlService().distrustFingerprint(fingerprint);
                    refreshUi();
                });
        builder.create().show();
    }
}
