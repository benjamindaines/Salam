package eu.siacs.conversations.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.provider.ContactsContract.CommonDataKinds;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Intents;
import android.provider.Settings;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.CompoundButton;
import android.widget.CompoundButton.OnCheckedChangeListener;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.utils.EphemeralMessages;
import com.google.common.base.Joiner;
import com.google.common.base.Strings;
import com.google.common.collect.Collections2;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.crypto.axolotl.XmppAxolotlSession;
import eu.siacs.conversations.databinding.ActivityContactDetailsBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.crypto.OmemoSetting;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.AbstractQuickConversationsService;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.services.XmppConnectionService.OnAccountUpdate;
import eu.siacs.conversations.services.XmppConnectionService.OnRosterUpdate;
import eu.siacs.conversations.ui.adapter.MediaAdapter;
import eu.siacs.conversations.ui.adapter.UserAdapter;
import eu.siacs.conversations.ui.interfaces.OnMediaLoaded;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.ui.util.GridManager;
import eu.siacs.conversations.ui.util.JidDialog;
import eu.siacs.conversations.ui.util.MenuDoubleTabUtil;
import eu.siacs.conversations.utils.AccountUtils;
import eu.siacs.conversations.utils.Compatibility;
import eu.siacs.conversations.utils.Emoticons;
import eu.siacs.conversations.utils.IrregularUnicodeDetector;
import eu.siacs.conversations.utils.PhoneNumberUtilWrapper;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.OnKeyStatusUpdated;
import eu.siacs.conversations.xmpp.OnUpdateBlocklist;
import eu.siacs.conversations.xmpp.XmppConnection;
import eu.siacs.conversations.xmpp.manager.BlockingManager;
import eu.siacs.conversations.xmpp.manager.PresenceManager;
import eu.siacs.conversations.xmpp.manager.RosterManager;
import im.conversations.android.xmpp.model.stanza.Presence;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.openintents.openpgp.util.OpenPgpApi;
import org.openintents.openpgp.util.OpenPgpUtils;

public class ContactDetailsActivity extends OmemoActivity
        implements OnAccountUpdate,
                OnRosterUpdate,
                OnUpdateBlocklist,
                OnKeyStatusUpdated,
                OnMediaLoaded {
    public static final String ACTION_VIEW_CONTACT = "view_contact";
    private final int REQUEST_SYNC_CONTACTS = 0x28cf;
    ActivityContactDetailsBinding binding;

    // Fingerprint whose row last held keyboard focus. Toggling trust rebuilds
    // the key rows, so we re-focus this one afterwards to keep the highlight.
    private String keyboardFocusedFingerprint;
    private MediaAdapter mMediaAdapter;

    private Contact contact;
    // True while a programmatic reset of the disappearing-messages switch is in
    // flight, so its listener doesn't re-enter during a Feature Guard fetch.
    private boolean mSuppressEphemeralToggle = false;
    // True while an ephemeral support query is in flight (debounces switch taps).
    private boolean mEphemeralQuerying = false;
    private final DialogInterface.OnClickListener removeFromRoster =
            new DialogInterface.OnClickListener() {

                @Override
                public void onClick(DialogInterface dialog, int which) {
                    xmppConnectionService.deleteContactOnServer(contact);
                }
            };
    private final OnCheckedChangeListener mOnSendCheckedChange =
            new OnCheckedChangeListener() {

                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (isChecked) {
                        if (contact.getOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
                            xmppConnectionService.stopPresenceUpdatesTo(contact);
                        } else {
                            contact.setOption(Contact.Options.PREEMPTIVE_GRANT);
                        }
                    } else {
                        contact.resetOption(Contact.Options.PREEMPTIVE_GRANT);
                        final var connection = contact.getAccount().getXmppConnection();
                        connection
                                .getManager(PresenceManager.class)
                                .unsubscribed(contact.getAddress().asBareJid());
                    }
                }
            };
    private final OnCheckedChangeListener mOnReceiveCheckedChange =
            new OnCheckedChangeListener() {

                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    final var connection = contact.getAccount().getXmppConnection();
                    if (isChecked) {
                        connection
                                .getManager(PresenceManager.class)
                                .subscribe(contact.getAddress().asBareJid());
                    } else {
                        connection
                                .getManager(PresenceManager.class)
                                .unsubscribe(contact.getAddress().asBareJid());
                    }
                }
            };
    private Jid accountJid;
    private Jid contactJid;
    private boolean showDynamicTags = false;

    private boolean showLastSeen = false;
    private boolean showInactiveOmemo = false;
    private String messageFingerprint;

    private void checkContactPermissionAndShowAddDialog() {
        if (hasContactsPermission()) {
            showAddToPhoneBookDialog();
        } else if (QuickConversationsService.isContactListIntegration(this)) {
            requestPermissions(
                    new String[] {Manifest.permission.READ_CONTACTS}, REQUEST_SYNC_CONTACTS);
        }
    }

    private boolean hasContactsPermission() {
        if (QuickConversationsService.isContactListIntegration(this)) {
            return checkSelfPermission(Manifest.permission.READ_CONTACTS)
                    == PackageManager.PERMISSION_GRANTED;
        } else {
            return true;
        }
    }

    private void showAddToPhoneBookDialog() {
        final Jid jid = contact.getAddress();
        final boolean quicksyContact =
                AbstractQuickConversationsService.isQuicksy()
                        && Config.QUICKSY_DOMAIN.equals(jid.getDomain())
                        && jid.getLocal() != null;
        final String value;
        if (quicksyContact) {
            value = PhoneNumberUtilWrapper.toFormattedPhoneNumber(this, jid);
        } else {
            value = jid.toString();
        }
        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        builder.setTitle(getString(R.string.save_to_contact));
        builder.setMessage(getString(R.string.add_phone_book_text, value));
        builder.setNegativeButton(getString(R.string.cancel), null);
        builder.setPositiveButton(
                getString(R.string.add),
                (dialog, which) -> {
                    final Intent intent = new Intent(Intent.ACTION_INSERT_OR_EDIT);
                    intent.setType(Contacts.CONTENT_ITEM_TYPE);
                    if (quicksyContact) {
                        intent.putExtra(Intents.Insert.PHONE, value);
                    } else {
                        intent.putExtra(Intents.Insert.IM_HANDLE, value);
                        intent.putExtra(
                                Intents.Insert.IM_PROTOCOL, CommonDataKinds.Im.PROTOCOL_JABBER);
                        // TODO for modern use we want PROTOCOL_CUSTOM and an extra field with a
                        // value of 'XMPP'
                        // however we don’t have such a field and thus have to use the legacy
                        // PROTOCOL_JABBER
                    }
                    intent.putExtra("finishActivityOnSaveCompleted", true);
                    try {
                        startActivityForResult(intent, 0);
                    } catch (ActivityNotFoundException e) {
                        Toast.makeText(
                                        ContactDetailsActivity.this,
                                        R.string.no_application_found_to_view_contact,
                                        Toast.LENGTH_SHORT)
                                .show();
                    }
                });
        builder.create().show();
    }

    @Override
    public void onRosterUpdate() {
        refreshUi();
    }

    @Override
    public void onAccountUpdate() {
        refreshUi();
    }

    @Override
    public void OnUpdateBlocklist(final Status status) {
        refreshUi();
    }

    @Override
    protected void refreshUiReal() {
        invalidateOptionsMenu();
        populateView();
    }

    @Override
    protected MiniUri getShareableUri(final boolean http) {
        final var uri = new MiniUri.Xmpp(contact.getAddress());
        return http ? uri.asInvitationUri() : uri;
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        showInactiveOmemo =
                savedInstanceState != null
                        && savedInstanceState.getBoolean("show_inactive_omemo", false);
        if (getIntent().getAction().equals(ACTION_VIEW_CONTACT)) {
            try {
                this.accountJid = Jid.of(getIntent().getExtras().getString(EXTRA_ACCOUNT));
            } catch (final IllegalArgumentException ignored) {
            }
            try {
                this.contactJid = Jid.of(getIntent().getExtras().getString("contact"));
            } catch (final IllegalArgumentException ignored) {
            }
        }
        this.messageFingerprint = getIntent().getStringExtra("fingerprint");
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_contact_details);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        applyChatWallpaper(binding.scrollView);

        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());
        binding.showInactiveDevices.setOnClickListener(
                v -> {
                    showInactiveOmemo = !showInactiveOmemo;
                    populateView();
                });
        binding.addContactButton.setOnClickListener(v -> showAddToRosterDialog(contact));

        mMediaAdapter = new MediaAdapter(this, R.dimen.media_size);
        mMediaAdapter.setShowHeaders(false);
        this.binding.media.setAdapter(mMediaAdapter);
        GridManager.setupLayoutManager(this, this.binding.media, R.dimen.media_size);
        // D-pad navigation skips the media preview row (taps still open media).
        this.binding.media.setFocusable(false);
        this.binding.media.setDescendantFocusability(
                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    @Override
    public void onSaveInstanceState(final Bundle savedInstanceState) {
        savedInstanceState.putBoolean("show_inactive_omemo", showInactiveOmemo);
        super.onSaveInstanceState(savedInstanceState);
    }

    @Override
    public void onStart() {
        super.onStart();
        final SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(this);
        this.showDynamicTags = preferences.getBoolean(AppSettings.SHOW_DYNAMIC_TAGS, false);
        this.showLastSeen = preferences.getBoolean("last_activity", false);
        binding.mediaWrapper.setVisibility(
                Compatibility.hasStoragePermission(this) ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        // TODO check for Camera / Scan permission
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (grantResults.length == 0) {
            return;
        }
        if (requestCode == REQUEST_SYNC_CONTACTS && xmppConnectionServiceBound) {
            if (grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showAddToPhoneBookDialog();
                xmppConnectionService.loadPhoneContacts();
                xmppConnectionService.startContactObserver();
            } else {
                showRedirectToAppSettings();
            }
        }
    }

    private void showRedirectToAppSettings() {
        final var dialogBuilder = new MaterialAlertDialogBuilder(this);
        dialogBuilder.setTitle(R.string.save_to_contact);
        dialogBuilder.setMessage(
                getString(R.string.no_contacts_permission, getString(R.string.app_name_display)));
        dialogBuilder.setPositiveButton(
                R.string.continue_btn,
                (d, w) -> {
                    Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                    Uri uri = Uri.fromParts("package", getPackageName(), null);
                    intent.setData(uri);
                    startActivity(intent);
                });
        dialogBuilder.setNegativeButton(R.string.cancel, null);
        dialogBuilder.create().show();
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem menuItem) {
        if (MenuDoubleTabUtil.shouldIgnoreTap()) {
            return false;
        }
        final int itemId = menuItem.getItemId();
        if (itemId == android.R.id.home) {
            finish();
        } else if (itemId == R.id.action_share_uri) {
            shareLink(false);
        } else if (itemId == R.id.action_delete_contact) {
            final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
            final var deleteDialog = builder.setTitle(getString(R.string.action_delete_contact))
                    .setMessage(
                            JidDialog.style(
                                    this,
                                    R.string.remove_contact_text,
                                    contact.getAddress().toString()))
                    .setNegativeButton(getString(R.string.cancel), null)
                    .setPositiveButton(getString(R.string.delete), removeFromRoster)
                    .create();
            deleteDialog.show();
            deleteDialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                    .setTextColor(getResources().getColor(R.color.story_ring_viewed, getTheme()));
            deleteDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                    .setTextColor(com.google.android.material.color.MaterialColors.getColor(
                            deleteDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE),
                            androidx.appcompat.R.attr.colorError));
        } else if (itemId == R.id.action_edit_contact) {
            final Uri systemAccount = contact.getSystemAccount();
            if (systemAccount == null) {
                quickEdit(
                        contact.getServerName(),
                        R.string.contact_name,
                        value -> {
                            contact.setServerName(value);
                            final var connection = contact.getAccount().getXmppConnection();
                            connection
                                    .getManager(RosterManager.class)
                                    .addRosterItem(contact, null);
                            populateView();
                            return null;
                        },
                        true);
            } else {
                Intent intent = new Intent(Intent.ACTION_EDIT);
                intent.setDataAndType(systemAccount, Contacts.CONTENT_ITEM_TYPE);
                intent.putExtra("finishActivityOnSaveCompleted", true);
                try {
                    startActivity(intent);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(
                                    ContactDetailsActivity.this,
                                    R.string.no_application_found_to_view_contact,
                                    Toast.LENGTH_SHORT)
                            .show();
                }
            }
        } else if (itemId == R.id.action_block || itemId == R.id.action_unblock) {
            BlockContactDialog.show(this, contact);
        } else if (itemId == R.id.action_custom_notifications) {
            configureCustomNotifications(contact);
        } else if (itemId == R.id.action_security) {
            showEncryptionDialog();
        }
        return super.onOptionsItemSelected(menuItem);
    }

    private void showEncryptionDialog() {
        if (contact == null || xmppConnectionService == null) return;
        final var conversation = xmppConnectionService.find(
                contact.getAccount(), contact.getAddress());
        if (conversation == null) return;
        final int current = conversation.getNextEncryption();
        final String[] labels = {
                getString(R.string.encryption_choice_unencrypted),
                getString(R.string.encryption_choice_omemo),
                getString(R.string.encryption_choice_pgp)
        };
        final int[] values = {
                Message.ENCRYPTION_NONE,
                Message.ENCRYPTION_AXOLOTL,
                Message.ENCRYPTION_PGP
        };
        int checkedIndex = -1;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) { checkedIndex = i; break; }
        }
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.encryption)
                .setSingleChoiceItems(labels, checkedIndex, (dialog, which) -> {
                    final int chosen = values[which];
                    if (chosen == Message.ENCRYPTION_PGP) {
                        if (hasPgp()) {
                            if (conversation.getAccount().getPgpSignature() != null) {
                                conversation.setNextEncryption(chosen);
                            } else {
                                announcePgp(conversation.getAccount(), conversation, null, onOpenPGPKeyPublished);
                                dialog.dismiss();
                                return;
                            }
                        } else {
                            showInstallPgpDialog();
                            dialog.dismiss();
                            return;
                        }
                    } else {
                        conversation.setNextEncryption(chosen);
                    }
                    xmppConnectionService.updateConversation(conversation);
                    invalidateOptionsMenu();
                    refreshUi();
                    dialog.dismiss();
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || contact == null
                || xmppConnectionService == null) {
            return;
        }
        final var conversation = xmppConnectionService.find(
                contact.getAccount(), contact.getAddress());
        if (conversation == null) return;
        switch (requestCode) {
            case REQUEST_CHOOSE_PGP_ID:
                final long id = data.getLongExtra(OpenPgpApi.EXTRA_SIGN_KEY_ID, 0);
                if (id != 0) {
                    conversation.getAccount().setPgpSignId(id);
                    announcePgp(conversation.getAccount(), conversation, null,
                            onOpenPGPKeyPublished);
                } else {
                    choosePgpSignId(conversation.getAccount());
                }
                break;
            case REQUEST_ANNOUNCE_PGP:
                announcePgp(conversation.getAccount(), conversation, data,
                        onOpenPGPKeyPublished);
                break;
        }
    }

    private void configureCustomNotifications(final Contact contact) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        final var shortcut = xmppConnectionService.getShortcutService().getShortcutInfo(contact);
        configureCustomNotification(shortcut);
    }

    @Override
    public boolean onKeyDown(final int keyCode, final android.view.KeyEvent event) {
        // 'k' opens the overflow (kebab) menu, unless a text field is focused.
        if (keyCode == android.view.KeyEvent.KEYCODE_K
                && !(getCurrentFocus() instanceof android.widget.EditText)) {
            openOptionsMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        getMenuInflater().inflate(R.menu.contact_details, menu);
        AccountUtils.showHideMenuItems(menu);
        final MenuItem block = menu.findItem(R.id.action_block);
        final MenuItem unblock = menu.findItem(R.id.action_unblock);
        final MenuItem edit = menu.findItem(R.id.action_edit_contact);
        final MenuItem delete = menu.findItem(R.id.action_delete_contact);
        final MenuItem customNotifications = menu.findItem(R.id.action_custom_notifications);
        customNotifications.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
        if (contact == null) {
            return true;
        }
        final XmppConnection connection = contact.getAccount().getXmppConnection();
        if (connection != null && connection.getManager(BlockingManager.class).hasFeature()) {
            if (this.contact.isBlocked()) {
                block.setVisible(false);
            } else {
                unblock.setVisible(false);
            }
        } else {
            unblock.setVisible(false);
            block.setVisible(false);
        }
        if (!contact.showInRoster() || !contact.getAccount().isOnlineAndConnected()) {
            edit.setVisible(false);
            delete.setVisible(false);
        }
        // Update encryption lock icon and checked state
        final MenuItem security = menu.findItem(R.id.action_security);
        if (security != null && xmppConnectionService != null && contact != null) {
            final var conversation = xmppConnectionService.find(
                    contact.getAccount(), contact.getAddress());
            if (conversation == null || OmemoSetting.isAlways()) {
                security.setVisible(false);
            } else {
                security.setVisible(true);
                final int next = conversation.getNextEncryption();
                if (next == Message.ENCRYPTION_NONE) {
                    security.setIcon(R.drawable.ic_lock_open_outline_24dp);
                    security.setTitle(R.string.not_encrypted);
                } else if (next == Message.ENCRYPTION_PGP) {
                    security.setIcon(R.drawable.ic_lock_24dp);
                    security.setTitle(R.string.encrypted_with_openpgp);
                } else {
                    security.setIcon(R.drawable.ic_lock_24dp);
                    security.setTitle(R.string.encrypted_with_omemo);
                }
            }
        }
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    protected boolean hasSalamRecord(final Account account, final String fingerprint) {
        if (account == null || contactJid == null || account.getXmppConnection() == null) {
            return false;
        }
        try {
            return account.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class)
                    .hasPepRecord(contactJid, fingerprint);
        } catch (final Exception e) {
            return false;
        }
    }

    private void populateView() {
        if (contact == null) {
            return;
        }
        invalidateOptionsMenu();
        setTitle(contact.getDisplayName());
        if (contact.showInRoster()) {
            binding.detailsSendPresence.setVisibility(View.VISIBLE);
            binding.detailsReceivePresence.setVisibility(View.VISIBLE);
            binding.addContactButton.setVisibility(View.GONE);
            binding.detailsSendPresence.setOnCheckedChangeListener(null);
            binding.detailsReceivePresence.setOnCheckedChangeListener(null);

            Collection<String> statusMessages =
                    ImmutableSet.copyOf(
                            Collections2.filter(
                                    Lists.transform(contact.getPresences(), Presence::getStatus),
                                    s -> !Strings.isNullOrEmpty(s)));
            if (statusMessages.isEmpty()) {
                binding.statusMessage.setVisibility(View.GONE);
            } else if (statusMessages.size() == 1) {
                final String message = Iterables.getOnlyElement(statusMessages);
                binding.statusMessage.setVisibility(View.VISIBLE);
                final Spannable span = new SpannableString(message);
                if (Emoticons.isOnlyEmoji(message)) {
                    span.setSpan(
                            new RelativeSizeSpan(2.0f),
                            0,
                            message.length(),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                binding.statusMessage.setText(span);
            } else {
                binding.statusMessage.setText(Joiner.on('\n').join(statusMessages));
            }

            if (contact.getOption(Contact.Options.FROM)) {
                binding.detailsSendPresence.setText(R.string.send_presence_updates);
                binding.detailsSendPresence.setChecked(true);
            } else if (contact.getOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
                binding.detailsSendPresence.setChecked(false);
                binding.detailsSendPresence.setText(R.string.send_presence_updates);
            } else {
                binding.detailsSendPresence.setText(R.string.preemptively_grant);
                binding.detailsSendPresence.setChecked(
                        contact.getOption(Contact.Options.PREEMPTIVE_GRANT));
            }
            if (contact.getOption(Contact.Options.TO)) {
                binding.detailsReceivePresence.setText(R.string.receive_presence_updates);
                binding.detailsReceivePresence.setChecked(true);
            } else {
                binding.detailsReceivePresence.setText(R.string.ask_for_presence_updates);
                binding.detailsReceivePresence.setChecked(
                        contact.getOption(Contact.Options.ASKING));
            }
            if (contact.getAccount().isOnlineAndConnected()) {
                binding.detailsReceivePresence.setEnabled(true);
                binding.detailsSendPresence.setEnabled(true);
            } else {
                binding.detailsReceivePresence.setEnabled(false);
                binding.detailsSendPresence.setEnabled(false);
            }
            binding.detailsSendPresence.setOnCheckedChangeListener(this.mOnSendCheckedChange);
            binding.detailsReceivePresence.setOnCheckedChangeListener(this.mOnReceiveCheckedChange);
        } else {
            binding.addContactButton.setVisibility(View.VISIBLE);
            binding.detailsSendPresence.setVisibility(View.GONE);
            binding.detailsReceivePresence.setVisibility(View.GONE);
            binding.statusMessage.setVisibility(View.GONE);
        }
        binding.detailsContactXmppAddress.setText(
                IrregularUnicodeDetector.style(this, contact.getAddress()));
        // The JID labels carry no keyboard action — keep them out of D-pad
        // navigation so arrows can't highlight them (taps still work).
        binding.detailsContactXmppAddress.setFocusable(false);
        final String account = contact.getAccount().getJid().asBareJid().toString();
        binding.detailsAccount.setOnClickListener(this::onDetailsAccountClicked);
        binding.detailsAccount.setText(account);
        binding.detailsAccount.setFocusable(false);
        // Tint the account JID with its consistent (XEP-0392) color only when
        // more than one account is enabled; single account stays white.
        if (xmppConnectionService != null
                && xmppConnectionService.hasMultipleEnabledAccounts()) {
            binding.detailsAccount.setTextColor(
                    eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(account));
        } else {
            binding.detailsAccount.setTextColor(
                    com.google.android.material.color.MaterialColors.getColor(
                            binding.detailsAccount,
                            com.google.android.material.R.attr.colorOnSurface, 0xFFFFFFFF));
        }
        AvatarWorkerTask.loadAvatar(contact, binding.detailsAvatar, R.dimen.publish_avatar_size);
        binding.detailsAvatar.setOnClickListener(this::onAvatarClicked);
        binding.addAddressBook.setVisibility(View.GONE);

        // Per-contact "Disable voice and video calls" toggle. Stored as a
        // bit on the existing subscription bitmask (Contact.Options.DISABLE_CALLS)
        // so persistence flows through the standard updateContact path.
        // Switch now reads "Voice and video calls" (on = enabled), so it is the
        // inverse of the stored DISABLE_CALLS option. Default on (calls enabled).
        binding.detailsDisableCalls.setOnCheckedChangeListener(null);
        binding.detailsDisableCalls.setChecked(
                !contact.getOption(Contact.Options.DISABLE_CALLS));
        binding.detailsDisableCalls.setOnCheckedChangeListener(
                (buttonView, isChecked) -> {
                    if (isChecked) {
                        contact.resetOption(Contact.Options.DISABLE_CALLS);
                    } else {
                        contact.setOption(Contact.Options.DISABLE_CALLS);
                    }
                    final var connection = contact.getAccount().getXmppConnection();
                    if (connection != null) {
                        connection.getManager(eu.siacs.conversations.xmpp.manager
                                .RosterManager.class).writeToDatabaseAsync();
                    }
                    xmppConnectionService.updateRosterUi();
                });

        // Disappearing (ephemeral) messages — 1:1 only. Toggling on opens a
        // duration picker; toggling off disables it and tells the peer.
        binding.detailsDisappearingMessages.setOnCheckedChangeListener(null);
        final var ephConversation =
                xmppConnectionService.find(contact.getAccount(), contact.getAddress());
        binding.detailsDisappearingMessages.setChecked(
                ephConversation != null && ephConversation.getEphemeralTimer() > 0);
        binding.detailsDisappearingMessages.setOnCheckedChangeListener(
                (buttonView, isChecked) -> {
                    // Programmatic resets during the support fetch must not
                    // re-enter this handler.
                    if (mSuppressEphemeralToggle) {
                        return;
                    }
                    final var c =
                            xmppConnectionService.find(
                                    contact.getAccount(), contact.getAddress());
                    if (c == null) {
                        return;
                    }
                    if (isChecked) {
                        if (c.getEphemeralTimer() <= 0) {
                            // Feature Guard: WAIT for the recipient's
                            // device-features, then either open the picker or
                            // revert the switch + explain.
                            ephemeralGuardThen(
                                    c,
                                    buttonView,
                                    () -> showEphemeralDurationDialog(c));
                        }
                    } else if (c.setEphemeralTimer(0)) {
                        xmppConnectionService.updateConversation(c);
                        xmppConnectionService.sendEphemeralIWantOut(c);
                        xmppConnectionService.updateConversationUi();
                        xmppConnectionService.relayConversationUpdateToCompanion();
                    }
                });

        // Per-contact "Disable vibration on PING!!!". Lives in the same
        // card as Disable-calls; hidden when the global pref is off so
        // the user isn't tempted to flip a no-op.
        final boolean globalPingVibrate =
                new eu.siacs.conversations.AppSettings(this).isPingVibrate();
        binding.detailsDisablePingVibrate.setVisibility(
                globalPingVibrate ? View.VISIBLE : View.GONE);
        binding.detailsDisablePingVibrate.setOnCheckedChangeListener(null);
        // Switch now reads "Vibration on PING!!!" (on = enabled), the inverse of
        // the stored DISABLE_PING_VIBRATE option. Default on.
        binding.detailsDisablePingVibrate.setChecked(
                !contact.getOption(Contact.Options.DISABLE_PING_VIBRATE));
        binding.detailsDisablePingVibrate.setOnCheckedChangeListener(
                (buttonView, isChecked) -> {
                    if (isChecked) {
                        contact.resetOption(Contact.Options.DISABLE_PING_VIBRATE);
                    } else {
                        contact.setOption(Contact.Options.DISABLE_PING_VIBRATE);
                    }
                    final var connection = contact.getAccount().getXmppConnection();
                    if (connection != null) {
                        connection.getManager(eu.siacs.conversations.xmpp.manager
                                .RosterManager.class).writeToDatabaseAsync();
                    }
                    xmppConnectionService.updateRosterUi();
                });

        final List<Presence> presences = contact.getPresences();
        if (presences.isEmpty()) {
            binding.showResources.setVisibility(View.GONE);
        } else {
            binding.showResources.setVisibility(View.VISIBLE);
            binding.showResources.setOnClickListener(v -> showResourcesDialog(presences));
        }

        binding.detailsContactKeys.removeAllViews();
        boolean hasKeys = false;
        final LayoutInflater inflater = getLayoutInflater();
        final AxolotlService axolotlService = contact.getAccount().getAxolotlService();
        if (axolotlService != null) {
            final Collection<XmppAxolotlSession> sessions =
                    axolotlService.findSessionsForContact(contact);
            boolean anyActive = false;
            for (XmppAxolotlSession session : sessions) {
                anyActive = session.getTrust().isActive();
                if (anyActive) {
                    break;
                }
            }
            boolean skippedInactive = false;
            boolean showsInactive = false;
            boolean showUnverifiedWarning = false;
            for (final XmppAxolotlSession session : sessions) {
                final FingerprintStatus trust = session.getTrust();
                hasKeys |= !trust.isCompromised();
                if (!trust.isActive() && anyActive) {
                    if (showInactiveOmemo) {
                        showsInactive = true;
                    } else {
                        skippedInactive = true;
                        continue;
                    }
                }
                if (!trust.isCompromised()) {
                    boolean highlight = session.getFingerprint().equals(messageFingerprint);
                    final var fpBinding = addFingerprintRow(
                            binding.detailsContactKeys, session, highlight);
                    final String fp = session.getFingerprint();
                    final View.OnClickListener renameClick = v ->
                            showDeviceNameDialog(fp, fpBinding);
                    fpBinding.getRoot().setOnClickListener(renameClick);
                    fpBinding.key.setOnClickListener(renameClick);
                    fpBinding.keyType.setOnClickListener(renameClick);
                    // Keyboard navigation: the whole row is the only D-pad stop
                    // (not the fingerprint text or the toggle on their own).
                    // Enter renames the device ("Name this device"); Space flips
                    // the trust toggle.
                    final View row = fpBinding.getRoot();
                    row.setFocusable(true);
                    row.setFocusableInTouchMode(false);
                    if (row instanceof android.view.ViewGroup rowGroup) {
                        rowGroup.setDescendantFocusability(
                                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    }
                    row.setOnFocusChangeListener((v, hasFocus) -> {
                        if (hasFocus) {
                            keyboardFocusedFingerprint = fp;
                        }
                    });
                    row.setOnKeyListener((v, keyCode, event) -> {
                        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
                            return false;
                        }
                        switch (keyCode) {
                            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                            case android.view.KeyEvent.KEYCODE_ENTER:
                            case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
                                renameClick.onClick(v);
                                return true;
                            case android.view.KeyEvent.KEYCODE_SPACE:
                                if (fpBinding.tglTrust.getVisibility() == View.VISIBLE
                                        && fpBinding.tglTrust.isEnabled()) {
                                    fpBinding.tglTrust.toggle();
                                }
                                return true;
                            default:
                                return false;
                        }
                    });
                }
                if (trust.isUnverified()) {
                    showUnverifiedWarning = true;
                }
            }
            // After a rebuild (e.g. trust toggled with the keyboard), put the
            // highlight back on the row the user was on.
            if (keyboardFocusedFingerprint != null
                    && !binding.detailsContactKeys.isInTouchMode()) {
                final String target = keyboardFocusedFingerprint;
                binding.detailsContactKeys.post(() -> {
                    for (int i = 0; i < binding.detailsContactKeys.getChildCount(); i++) {
                        final View child = binding.detailsContactKeys.getChildAt(i);
                        if (target.equals(child.getTag(R.id.TAG_FINGERPRINT))) {
                            child.requestFocus();
                            break;
                        }
                    }
                });
            }
            binding.unverifiedWarning.setVisibility(
                    showUnverifiedWarning ? View.VISIBLE : View.GONE);
            if (showsInactive || skippedInactive) {
                binding.showInactiveDevices.setText(
                        showsInactive
                                ? R.string.hide_inactive_devices
                                : R.string.show_inactive_devices);
                binding.showInactiveDevices.setVisibility(View.VISIBLE);
            } else {
                binding.showInactiveDevices.setVisibility(View.GONE);
            }
        } else {
            binding.showInactiveDevices.setVisibility(View.GONE);
        }
        final boolean isCameraFeatureAvailable = isCameraFeatureAvailable();
        binding.scanButton.setVisibility(
                hasKeys && isCameraFeatureAvailable ? View.VISIBLE : View.GONE);
        if (hasKeys) {
            binding.scanButton.setOnClickListener((v) -> requestPermissionAndScanQrCode());
        }
        if (contact.getPgpKeyId() != 0) {
            hasKeys = true;
            View view =
                    inflater.inflate(
                            R.layout.item_device_fingerprint, binding.detailsContactKeys, false);
            TextView key = view.findViewById(R.id.key);
            TextView keyType = view.findViewById(R.id.key_type);
            keyType.setText(R.string.openpgp_key_id);
            if ("pgp".equals(messageFingerprint)) {
                keyType.setTextColor(
                        MaterialColors.getColor(
                                keyType, com.google.android.material.R.attr.colorPrimaryVariant));
            }
            key.setText(OpenPgpUtils.convertKeyIdToHex(contact.getPgpKeyId()));
            final OnClickListener openKey = v -> launchOpenKeyChain(contact.getPgpKeyId());
            view.setOnClickListener(openKey);
            key.setOnClickListener(openKey);
            keyType.setOnClickListener(openKey);
            binding.detailsContactKeys.addView(view);
        }
        binding.keysWrapper.setVisibility(hasKeys ? View.VISIBLE : View.GONE);

        final var tagList = contact.getTags();
        if (Contact.isNoteworthy(tagList) || this.showDynamicTags) {
            UserAdapter.setHats(binding.tags, tagList);
        } else {
            this.binding.tags.setVisibility(View.GONE);
        }
    }

    /** Feature Guard: fetch the recipient's device-features live (force-fetch,
     *  waiting briefly if connecting), then either run {@code onAllowed} (open
     *  the picker) or revert {@code sw} + toast. No-op pass-through when guard
     *  off / non-1:1. */
    private void ephemeralGuardThen(
            final Conversation c,
            final android.widget.CompoundButton sw,
            final Runnable onAllowed) {
        if (c == null
                || c.getMode() != Conversation.MODE_SINGLE
                || !new eu.siacs.conversations.AppSettings(this).isFeatureGuardEnabled()) {
            onAllowed.run();
            return;
        }
        if (xmppConnectionService == null) {
            onAllowed.run();
            return;
        }
        // Snap the toggle back to OFF without the slide animation, so it doesn't
        // flip on-then-off while we fetch. It only animates ON once confirmed.
        if (sw != null) {
            mSuppressEphemeralToggle = true;
            sw.setChecked(false);
            sw.jumpDrawablesToCurrentState();
            mSuppressEphemeralToggle = false;
        }
        // Debounce: only the first tap fetches; ignore re-taps during the delay.
        if (mEphemeralQuerying) return;
        mEphemeralQuerying = true;
        xmppConnectionService.queryFeatureSupport(
                c.getUuid(),
                eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.FEATURE_EPHEMERAL,
                result -> {
                    mEphemeralQuerying = false;
                    if (isFinishing() || isDestroyed()) return;
                    switch (result.state) {
                        case SUPPORTED -> onAllowed.run();
                        case UNTRUSTED ->
                                Toast.makeText(
                                                this,
                                                R.string.feature_untrusted_present,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case NONE ->
                                Toast.makeText(
                                                this,
                                                R.string.feature_unsupported_ephemeral,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case FAILED ->
                                Toast.makeText(
                                                this,
                                                R.string.feature_query_failed,
                                                Toast.LENGTH_SHORT)
                                        .show();
                    }
                });
    }

    /** Pick a disappearing-messages duration (24h / 7d / 90d) and turn it on,
     *  telling the peer so the indicator appears on both clients. */
    private void showEphemeralDurationDialog(final Conversation conversation) {
        final int[] durations = EphemeralMessages.DURATIONS;
        final CharSequence[] labels = new CharSequence[durations.length];
        for (int i = 0; i < durations.length; i++) {
            labels[i] = EphemeralMessages.label(this, durations[i]);
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ephemeral_messages_choose)
                .setItems(
                        labels,
                        (dialog, which) -> {
                            final int seconds = durations[which];
                            if (conversation.setEphemeralTimer(seconds)) {
                                xmppConnectionService.updateConversation(conversation);
                                xmppConnectionService.sendEphemeralImplicitNegotiation(
                                        conversation, seconds);
                                xmppConnectionService.updateConversationUi();
                                xmppConnectionService.relayConversationUpdateToCompanion();
                                // The "not guaranteed on other apps" warning is
                                // redundant once Feature Guard has verified a
                                // supporting (Salam) recipient — only show it when
                                // the guard is off.
                                if (!new eu.siacs.conversations.AppSettings(this)
                                        .isFeatureGuardEnabled()) {
                                    Toast.makeText(
                                                    this,
                                                    R.string.ephemeral_messages_warning,
                                                    Toast.LENGTH_LONG)
                                            .show();
                                }
                            }
                            populateView();
                        })
                .setNegativeButton(
                        R.string.cancel,
                        (dialog, which) ->
                                binding.detailsDisappearingMessages.setChecked(
                                        conversation.getEphemeralTimer() > 0))
                .setOnCancelListener(
                        dialog ->
                                binding.detailsDisappearingMessages.setChecked(
                                        conversation.getEphemeralTimer() > 0))
                .show();
    }

    private void onDetailsAccountClicked(final View view) {
        final var contact = this.contact;
        if (contact == null) {
            return;
        }
        switchToAccount(contact.getAccount());
    }

    private void onAvatarClicked(final View view) {
        final var contact = this.contact;
        if (contact == null) {
            return;
        }
        final var avatar = contact.getAvatar();
        if (avatar == null) {
            return;
        }
        final var intent = new Intent(this, ViewProfilePictureActivity.class);
        intent.setData(Uri.fromParts("avatar", avatar, null));
        intent.putExtra(ViewProfilePictureActivity.EXTRA_DISPLAY_NAME, contact.getDisplayName());
        startActivity(intent);
    }

    private void showResourcesDialog(final List<Presence> presences) {
        final String message = presences.stream()
                .map(p -> p.getFrom().getResource())
                .filter(r -> r != null && !r.isEmpty())
                .sorted()
                .collect(Collectors.joining("\n"));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.resources)
                .setMessage(message)
                .setPositiveButton(R.string.close, null)
                .show();
    }

    private void onAddToAddressBookClick(final View view) {
        if (QuickConversationsService.isContactListIntegration(this)) {
            final Uri systemAccount = contact.getSystemAccount();
            if (systemAccount == null) {
                checkContactPermissionAndShowAddDialog();
            } else {
                final Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setData(systemAccount);
                try {
                    startActivity(intent);
                } catch (final ActivityNotFoundException e) {
                    Toast.makeText(
                                    this,
                                    R.string.no_application_found_to_view_contact,
                                    Toast.LENGTH_SHORT)
                            .show();
                }
            }
        } else {
            Toast.makeText(
                            this,
                            R.string.contact_list_integration_not_available,
                            Toast.LENGTH_SHORT)
                    .show();
        }
    }

    public void onBackendConnected() {
        if (accountJid != null && contactJid != null) {
            Account account = xmppConnectionService.findAccountByJid(accountJid);
            if (account == null) {
                return;
            }
            this.contact = account.getRoster().getContact(contactJid);
            // Pull this contact's published device-names from PEP so the "Other
            // devices" list shows them; refresh once the fetch lands.
            final var connection = account.getXmppConnection();
            if (connection != null) {
                try {
                    connection
                            .getManager(
                                    eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class)
                            .refreshNow(contactJid, this::refreshUi);
                } catch (final Exception ignored) {
                }
            }
            if (mPendingFingerprintVerificationUri != null) {
                processFingerprintVerification(mPendingFingerprintVerificationUri);
                mPendingFingerprintVerificationUri = null;
            }

            if (Compatibility.hasStoragePermission(this)) {
                final int limit = GridManager.getCurrentColumnCount(this.binding.media);
                xmppConnectionService.getAttachments(
                        account, contact.getAddress().asBareJid(), limit, this);
                this.binding.showMedia.setOnClickListener(
                        (v) -> MediaBrowserActivity.launch(this, contact));
            }
            populateView();
            invalidateOptionsMenu();
        }
    }

    @Override
    public void onKeyStatusUpdated(AxolotlService.FetchStatus report) {
        refreshUi();
    }

    @Override
    protected void processFingerprintVerification(final MiniUri.Xmpp uri) {
        if (contact != null
                && contact.getAddress().asBareJid().equals(uri.asJid())
                && uri.hasOmemoFingerprints()) {
            if (xmppConnectionService.verifyFingerprints(contact, uri.getOmemoFingerprints())) {
                Toast.makeText(this, R.string.verified_fingerprints, Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, R.string.invalid_barcode, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onMediaLoaded(List<Attachment> attachments) {
        runOnUiThread(
                () -> {
                    int limit = GridManager.getCurrentColumnCount(binding.media);
                    mMediaAdapter.setAllAttachments(attachments);
                    mMediaAdapter.setAttachments(
                            attachments.subList(0, Math.min(limit, attachments.size())));
                    binding.mediaWrapper.setVisibility(
                            attachments.size() > 0 ? View.VISIBLE : View.GONE);
                });
    }
}
