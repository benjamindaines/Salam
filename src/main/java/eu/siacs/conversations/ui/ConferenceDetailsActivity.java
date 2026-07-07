package eu.siacs.conversations.ui;

import static eu.siacs.conversations.utils.StringUtils.changed;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableMap;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import de.gultsch.common.Linkify;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityMucDetailsBinding;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.crypto.OmemoSetting;
import eu.siacs.conversations.entities.Message;
import org.openintents.openpgp.util.OpenPgpApi;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.MucOptions;
import eu.siacs.conversations.entities.MucOptions.User;
import eu.siacs.conversations.services.XmppConnectionService.OnConversationUpdate;
import eu.siacs.conversations.services.XmppConnectionService.OnMucRosterUpdate;
import eu.siacs.conversations.ui.adapter.MediaAdapter;
import eu.siacs.conversations.ui.adapter.UserAdapter;
import eu.siacs.conversations.ui.adapter.UserPreviewAdapter;
import eu.siacs.conversations.ui.interfaces.OnMediaLoaded;
import eu.siacs.conversations.ui.text.FixedURLSpan;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.ui.util.GridManager;
import eu.siacs.conversations.ui.util.MenuDoubleTabUtil;
import eu.siacs.conversations.ui.util.MucConfiguration;
import eu.siacs.conversations.ui.util.MucDetailsContextMenuHelper;
import eu.siacs.conversations.ui.util.SoftKeyboardUtils;
import eu.siacs.conversations.utils.AccountUtils;
import eu.siacs.conversations.utils.Compatibility;
import eu.siacs.conversations.utils.StylingHelper;
import eu.siacs.conversations.xmpp.manager.BookmarkManager;
import eu.siacs.conversations.xmpp.manager.MultiUserChatManager;
import im.conversations.android.model.Bookmark;
import im.conversations.android.xmpp.model.muc.Affiliation;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class ConferenceDetailsActivity extends XmppActivity
        implements OnConversationUpdate, OnMucRosterUpdate, TextWatcher, OnMediaLoaded {
    public static final String ACTION_VIEW_MUC = "view_muc";

    private Conversation mConversation;
    private ActivityMucDetailsBinding binding;
    private MediaAdapter mMediaAdapter;
    private UserPreviewAdapter mUserPreviewAdapter;
    private String uuid = null;

    private final FutureCallback<Void> renameCallback =
            new FutureCallback<Void>() {
                @Override
                public void onSuccess(Void result) {
                    Toast.makeText(
                                    getApplicationContext(),
                                    R.string.your_nick_has_been_changed,
                                    Toast.LENGTH_SHORT)
                            .show();
                    updateView();
                }

                @Override
                public void onFailure(Throwable t) {
                    if (t instanceof IllegalStateException) {
                        Toast.makeText(
                                        getApplicationContext(),
                                        R.string.nick_in_use,
                                        Toast.LENGTH_SHORT)
                                .show();
                        ;
                    } else if (t instanceof IllegalArgumentException) {
                        Toast.makeText(
                                        getApplicationContext(),
                                        R.string.invalid_muc_nick,
                                        Toast.LENGTH_SHORT)
                                .show();
                    } else {
                        Log.d(Config.LOGTAG, "error renaming", t);
                    }
                }
            };

    public static void open(final Activity activity, final Conversation conversation) {
        Intent intent = new Intent(activity, ConferenceDetailsActivity.class);
        intent.setAction(ConferenceDetailsActivity.ACTION_VIEW_MUC);
        intent.putExtra("uuid", conversation.getUuid());
        activity.startActivity(intent);
    }

    private final OnClickListener mNotifyStatusClickListener =
            new OnClickListener() {
                @Override
                public void onClick(View v) {
                    final MaterialAlertDialogBuilder builder =
                            new MaterialAlertDialogBuilder(ConferenceDetailsActivity.this);
                    builder.setTitle(R.string.pref_notification_settings);
                    String[] choices = {
                        getString(R.string.notify_on_all_messages),
                        getString(R.string.notify_only_when_highlighted),
                        getString(R.string.notify_never)
                    };
                    final AtomicInteger choice;
                    if (mConversation.getLongAttribute(Conversation.ATTRIBUTE_MUTED_TILL, 0)
                            == Long.MAX_VALUE) {
                        choice = new AtomicInteger(2);
                    } else {
                        choice = new AtomicInteger(mConversation.alwaysNotify() ? 0 : 1);
                    }
                    builder.setSingleChoiceItems(
                            choices, choice.get(), (dialog, which) -> choice.set(which));
                    builder.setNegativeButton(R.string.cancel, null);
                    builder.setPositiveButton(
                            R.string.ok,
                            (dialog, which) -> {
                                if (choice.get() == 2) {
                                    mConversation.setMutedTill(Long.MAX_VALUE);
                                } else {
                                    mConversation.setMutedTill(0);
                                    mConversation.setAttribute(
                                            Conversation.ATTRIBUTE_ALWAYS_NOTIFY,
                                            String.valueOf(choice.get() == 0));
                                }
                                xmppConnectionService.updateConversation(mConversation);
                                xmppConnectionService.updateConversationUi();
                                updateView();
                            });
                    builder.create().show();
                }
            };

    private final FutureCallback<Void> onConfigurationPushed =
            new FutureCallback<Void>() {

                @Override
                public void onSuccess(Void result) {
                    displayToast(getString(R.string.modified_conference_options));
                }

                @Override
                public void onFailure(Throwable t) {
                    displayToast(getString(R.string.could_not_modify_conference_options));
                }
            };

    private final OnClickListener mChangeConferenceSettings =
            new OnClickListener() {
                @Override
                public void onClick(View v) {
                    final MucOptions mucOptions = mConversation.getMucOptions();
                    final MaterialAlertDialogBuilder builder =
                            new MaterialAlertDialogBuilder(ConferenceDetailsActivity.this);
                    MucConfiguration configuration =
                            MucConfiguration.get(ConferenceDetailsActivity.this, mucOptions);
                    builder.setTitle(configuration.title);
                    final boolean[] values = configuration.values;
                    builder.setMultiChoiceItems(
                            configuration.names,
                            values,
                            (dialog, which, isChecked) -> values[which] = isChecked);
                    builder.setNegativeButton(R.string.cancel, null);
                    builder.setPositiveButton(
                            R.string.confirm,
                            (dialog, which) -> {
                                final var options = configuration.toBundle(values);
                                final var future =
                                        mConversation
                                                .getAccount()
                                                .getXmppConnection()
                                                .getManager(MultiUserChatManager.class)
                                                .pushConfiguration(mConversation, options);
                                Futures.addCallback(
                                        future,
                                        onConfigurationPushed,
                                        ContextCompat.getMainExecutor(getApplication()));
                            });
                    builder.create().show();
                }
            };

    @Override
    public void onConversationUpdate() {
        refreshUi();
    }

    @Override
    public void onMucRosterUpdate() {
        refreshUi();
    }

    @Override
    protected void refreshUiReal() {
        updateView();
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final var showMore =
                savedInstanceState != null && savedInstanceState.getBoolean("show_more");
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_muc_details);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        applyChatWallpaper(binding.scrollView);
        this.binding.changeConferenceButton.setOnClickListener(this.mChangeConferenceSettings);
        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());
        this.binding.editNickButton.setOnClickListener(
                v ->
                        quickEdit(
                                mConversation.getMucOptions().getActualNick(),
                                R.string.nickname,
                                value -> {
                                    if (mConversation.getMucOptions().createJoinJid(value)
                                            == null) {
                                        return getString(R.string.invalid_muc_nick);
                                    }
                                    final var future =
                                            mConversation
                                                    .getAccount()
                                                    .getXmppConnection()
                                                    .getManager(MultiUserChatManager.class)
                                                    .changeUsername(mConversation, value);
                                    Futures.addCallback(
                                            future,
                                            renameCallback,
                                            ContextCompat.getMainExecutor(this));
                                    return null;
                                }));
        this.binding.jidWarning.setOnClickListener(
                v -> this.binding.mucInfoMore.setVisibility(View.VISIBLE));
        this.binding.mucInfoMore.setVisibility(showMore ? View.VISIBLE : View.GONE);
        this.binding.notificationStatusButton.setOnClickListener(this.mNotifyStatusClickListener);
        this.binding.yourPhoto.setOnClickListener(
                v -> {
                    final MucOptions mucOptions = mConversation.getMucOptions();
                    if (!mucOptions.hasVCards()) {
                        Toast.makeText(
                                        this,
                                        R.string.host_does_not_support_group_chat_avatars,
                                        Toast.LENGTH_SHORT)
                                .show();
                        return;
                    }
                    if (!mucOptions.getSelf().ranks(Affiliation.OWNER)) {
                        // Non-owners can't change the avatar — instead of a
                        // dead-end toast, just open the existing image
                        // full-screen so it behaves like every other clickable
                        // avatar in the app.
                        final String avatar = mucOptions.getAvatar();
                        if (avatar != null) {
                            final Intent viewIntent =
                                    new Intent(this, ViewProfilePictureActivity.class);
                            viewIntent.setData(android.net.Uri.fromParts("avatar", avatar, null));
                            final var name = mConversation.getName();
                            viewIntent.putExtra(
                                    ViewProfilePictureActivity.EXTRA_DISPLAY_NAME,
                                    name == null ? null : name.toString());
                            startActivity(viewIntent);
                        }
                        return;
                    }
                    final Intent intent =
                            new Intent(this, PublishGroupChatProfilePictureActivity.class);
                    intent.putExtra("uuid", mConversation.getUuid());
                    startActivity(intent);
                });
        this.binding.editMucNameButton.setContentDescription(
                getString(R.string.edit_name_and_topic));
        this.binding.editMucNameButton.setOnClickListener(this::onMucEditButtonClicked);
        this.binding.mucEditTitle.addTextChangedListener(this);
        this.binding.mucEditSubject.addTextChangedListener(this);
        this.binding.mucEditSubject.addTextChangedListener(
                new StylingHelper.MessageEditorStyler(this.binding.mucEditSubject));
        this.mMediaAdapter = new MediaAdapter(this, R.dimen.media_size);
        this.mMediaAdapter.setShowHeaders(false);
        this.mUserPreviewAdapter = new UserPreviewAdapter();
        this.binding.media.setAdapter(mMediaAdapter);
        this.binding.users.setAdapter(mUserPreviewAdapter);
        GridManager.setupLayoutManager(this, this.binding.media, R.dimen.media_size);
        GridManager.setupLayoutManager(this, this.binding.users, R.dimen.media_size);
        // D-pad navigation skips the member-avatar preview row entirely (taps
        // still open a member). Done in code too — RecyclerView re-enables its
        // own focusability, so the XML flags alone don't stick.
        this.binding.users.setFocusable(false);
        this.binding.users.setDescendantFocusability(
                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        this.binding.media.setFocusable(false);
        this.binding.media.setDescendantFocusability(
                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        this.binding.invite.setOnClickListener(v -> inviteToConversation(mConversation));
        this.binding.showUsers.setOnClickListener(
                v -> {
                    Intent intent = new Intent(this, MucUsersActivity.class);
                    intent.putExtra("uuid", mConversation.getUuid());
                    startActivity(intent);
                });
    }

    @Override
    public void onStart() {
        super.onStart();
        binding.mediaWrapper.setVisibility(
                Compatibility.hasStoragePermission(this) ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle savedInstanceState) {
        savedInstanceState.putBoolean(
                "show_more", binding.mucInfoMore.getVisibility() == View.VISIBLE);
        super.onSaveInstanceState(savedInstanceState);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem menuItem) {
        if (MenuDoubleTabUtil.shouldIgnoreTap()) {
            return false;
        }
        final int itemId = menuItem.getItemId();
        if (itemId == android.R.id.home) {
            finish();
        } else if (itemId == R.id.action_share_uri) {
            shareLink(false);
        } else if (itemId == R.id.action_save_as_bookmark) {
            saveAsBookmark();
        } else if (itemId == R.id.action_destroy_room) {
            destroyRoom();
        } else if (itemId == R.id.action_server_info_show_more) {
            final var show = !menuItem.isChecked();
            this.binding.mucInfoMore.setVisibility(show ? View.VISIBLE : View.GONE);
            invalidateOptionsMenu();
            updateView();
        } else if (itemId == R.id.action_custom_notifications) {
            if (mConversation != null) {
                configureCustomNotifications(mConversation);
            }
        } else if (itemId == R.id.action_security) {
            showEncryptionDialog();
        }
        return super.onOptionsItemSelected(menuItem);
    }

    private void showEncryptionDialog() {
        if (mConversation == null) return;
        final int current = mConversation.getNextEncryption();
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
                            if (mConversation.getAccount().getPgpSignature() != null) {
                                mConversation.setNextEncryption(chosen);
                            } else {
                                announcePgp(mConversation.getAccount(), mConversation, null, onOpenPGPKeyPublished);
                                dialog.dismiss();
                                return;
                            }
                        } else {
                            showInstallPgpDialog();
                            dialog.dismiss();
                            return;
                        }
                    } else {
                        mConversation.setNextEncryption(chosen);
                    }
                    xmppConnectionService.updateConversation(mConversation);
                    invalidateOptionsMenu();
                    refreshUi();
                    dialog.dismiss();
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || mConversation == null) {
            return;
        }
        switch (requestCode) {
            case REQUEST_CHOOSE_PGP_ID:
                final long id = data.getLongExtra(OpenPgpApi.EXTRA_SIGN_KEY_ID, 0);
                if (id != 0) {
                    mConversation.getAccount().setPgpSignId(id);
                    announcePgp(mConversation.getAccount(), mConversation, null,
                            onOpenPGPKeyPublished);
                } else {
                    choosePgpSignId(mConversation.getAccount());
                }
                break;
            case REQUEST_ANNOUNCE_PGP:
                announcePgp(mConversation.getAccount(), mConversation, data,
                        onOpenPGPKeyPublished);
                break;
        }
    }

    private void configureCustomNotifications(final Conversation conversation) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || conversation.getMode() != Conversational.MODE_MULTI) {
            return;
        }
        final var shortcut =
                xmppConnectionService
                        .getShortcutService()
                        .getShortcutInfo(conversation.getMucOptions());
        configureCustomNotification(shortcut);
    }

    @Override
    public boolean onContextItemSelected(@NonNull final MenuItem item) {
        final User user = mUserPreviewAdapter.getSelectedUser();
        if (user == null) {
            Toast.makeText(this, R.string.unable_to_perform_this_action, Toast.LENGTH_SHORT).show();
            return true;
        }
        if (!MucDetailsContextMenuHelper.onContextItemSelected(
                item, mUserPreviewAdapter.getSelectedUser(), this)) {
            return super.onContextItemSelected(item);
        }
        return true;
    }

    public void onMucEditButtonClicked(View v) {
        if (this.binding.mucEditor.getVisibility() == View.GONE) {
            final MucOptions mucOptions = mConversation.getMucOptions();
            this.binding.mucEditor.setVisibility(View.VISIBLE);
            this.binding.mucDisplay.setVisibility(View.GONE);
            this.binding.editMucNameButton.setImageResource(R.drawable.ic_cancel_24dp);
            this.binding.editMucNameButton.setContentDescription(getString(R.string.cancel));
            final String roomConfigName = mucOptions.getRoomConfigName();
            this.binding.mucEditTitle.setText("");
            final boolean owner = mucOptions.getSelf().ranks(Affiliation.OWNER);
            if (owner || Bookmark.printableValue(roomConfigName)) {
                this.binding.mucEditTitle.setVisibility(View.VISIBLE);
                if (roomConfigName != null) {
                    this.binding.mucEditTitle.append(roomConfigName);
                }
            } else {
                this.binding.mucEditTitle.setVisibility(View.GONE);
            }
            this.binding.mucEditTitle.setEnabled(owner);
            final String subject = mucOptions.getSubject();
            this.binding.mucEditSubject.setText("");
            if (subject != null) {
                this.binding.mucEditSubject.append(subject);
            }
            this.binding.mucEditSubject.setEnabled(mucOptions.canChangeSubject());
            if (!owner) {
                this.binding.mucEditSubject.requestFocus();
            }
        } else {
            String subject =
                    this.binding.mucEditSubject.isEnabled()
                            ? this.binding.mucEditSubject.getEditableText().toString().trim()
                            : null;
            String name =
                    this.binding.mucEditTitle.isEnabled()
                            ? this.binding.mucEditTitle.getEditableText().toString().trim()
                            : null;
            onMucInfoUpdated(subject, name);
            SoftKeyboardUtils.hideSoftKeyboard(this);
            hideEditor();
        }
    }

    private void hideEditor() {
        this.binding.mucEditor.setVisibility(View.GONE);
        this.binding.mucDisplay.setVisibility(View.VISIBLE);
        this.binding.editMucNameButton.setImageResource(R.drawable.ic_edit_24dp);
        this.binding.editMucNameButton.setContentDescription(
                getString(R.string.edit_name_and_topic));
    }

    private void onMucInfoUpdated(final String subject, final String name) {
        final var account = mConversation.getAccount();
        final MucOptions mucOptions = mConversation.getMucOptions();
        if (mucOptions.canChangeSubject() && changed(mucOptions.getSubject(), subject)) {
            xmppConnectionService.pushSubjectToConference(mConversation, subject);
        }
        if (mucOptions.getSelf().ranks(Affiliation.OWNER)
                && changed(mucOptions.getRoomConfigName(), name)) {
            final var options =
                    new ImmutableMap.Builder<String, Object>()
                            .put("muc#roomconfig_persistentroom", true)
                            .put("muc#roomconfig_roomname", Strings.nullToEmpty(name))
                            .build();
            final var future =
                    account.getXmppConnection()
                            .getManager(MultiUserChatManager.class)
                            .pushConfiguration(mConversation, options);
            Futures.addCallback(
                    future, onConfigurationPushed, ContextCompat.getMainExecutor(getApplication()));
        }
    }

    @Override
    protected MiniUri getShareableUri(final boolean http) {
        if (mConversation == null) {
            return null;
        }
        final var uri =
                new MiniUri.Xmpp(
                        mConversation.getAddress().asBareJid(),
                        ImmutableMap.of(
                                MiniUri.Xmpp.ACTION_JOIN,
                                Collections.singleton(MiniUri.EMPTY_STRING)));
        return http ? uri.asInvitationUri() : uri;
    }

    @Override
    public boolean onPrepareOptionsMenu(final Menu menu) {
        final MenuItem menuItemSaveBookmark = menu.findItem(R.id.action_save_as_bookmark);
        final var serverInfo = menu.findItem(R.id.action_server_info_show_more);
        final MenuItem menuItemDestroyRoom = menu.findItem(R.id.action_destroy_room);
        serverInfo.setChecked(binding.mucInfoMore.getVisibility() == View.VISIBLE);
        if (mConversation == null) {
            return true;
        }
        menuItemSaveBookmark.setVisible(mConversation.getBookmark() == null);
        menuItemDestroyRoom.setVisible(
                mConversation.getMucOptions().getSelf().ranks(Affiliation.OWNER));
        updateSecurityMenuItem(menu);
        return true;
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
        final boolean groupChat = mConversation != null && mConversation.isPrivateAndNonAnonymous();
        getMenuInflater().inflate(R.menu.muc_details, menu);
        final MenuItem share = menu.findItem(R.id.action_share);
        share.setVisible(!groupChat);
        final MenuItem destroy = menu.findItem(R.id.action_destroy_room);
        destroy.setTitle(groupChat ? R.string.destroy_room : R.string.destroy_channel);
        AccountUtils.showHideMenuItems(menu);
        final MenuItem customNotifications = menu.findItem(R.id.action_custom_notifications);
        customNotifications.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
        updateSecurityMenuItem(menu);
        return super.onCreateOptionsMenu(menu);
    }

    private void updateSecurityMenuItem(final Menu menu) {
        final MenuItem security = menu.findItem(R.id.action_security);
        if (security == null || mConversation == null) return;

        final boolean participating = mConversation.getMucOptions().participating();
        if (!participating || OmemoSetting.isAlways()) {
            security.setVisible(false);
            return;
        }

        final int next = mConversation.getNextEncryption();
        if (next == Message.ENCRYPTION_NONE
                && !mConversation.isPrivateAndNonAnonymous()
                && !mConversation.getBooleanAttribute(
                        Conversation.ATTRIBUTE_FORMERLY_PRIVATE_NON_ANONYMOUS, false)) {
            security.setVisible(false);
            return;
        }

        security.setVisible(true);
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

    @Override
    public void onMediaLoaded(final List<Attachment> attachments) {
        runOnUiThread(
                () -> {
                    final int limit = GridManager.getCurrentColumnCount(binding.media);
                    mMediaAdapter.setAllAttachments(attachments);
                    mMediaAdapter.setAttachments(
                            attachments.subList(0, Math.min(limit, attachments.size())));
                    binding.mediaWrapper.setVisibility(
                            attachments.isEmpty() ? View.GONE : View.VISIBLE);
                });
    }

    protected void saveAsBookmark() {
        final var account = mConversation.getAccount();
        account.getXmppConnection()
                .getManager(BookmarkManager.class)
                .save(mConversation, mConversation.getMucOptions().getName());
    }

    protected void destroyRoom() {
        final var destroyCallBack =
                new FutureCallback<Void>() {

                    @Override
                    public void onSuccess(Void result) {
                        finish();
                    }

                    @Override
                    public void onFailure(Throwable t) {
                        final boolean groupChat =
                                mConversation != null && mConversation.isPrivateAndNonAnonymous();
                        // TODO show toast directly
                        displayToast(
                                getString(
                                        groupChat
                                                ? R.string.could_not_destroy_room
                                                : R.string.could_not_destroy_channel));
                    }
                };
        final boolean groupChat = mConversation != null && mConversation.isPrivateAndNonAnonymous();
        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        builder.setTitle(groupChat ? R.string.destroy_room : R.string.destroy_channel);
        builder.setMessage(
                groupChat ? R.string.destroy_room_dialog : R.string.destroy_channel_dialog);
        builder.setPositiveButton(
                R.string.ok,
                (dialog, which) -> {
                    // TODO call manager directly
                    final var future = xmppConnectionService.destroyRoom(mConversation);
                    Futures.addCallback(
                            future,
                            destroyCallBack,
                            ContextCompat.getMainExecutor(getApplication()));
                });
        builder.setNegativeButton(R.string.cancel, null);
        final AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    @Override
    protected void onBackendConnected() {
        if (mPendingConferenceInvite != null) {
            mPendingConferenceInvite.execute(this);
            mPendingConferenceInvite = null;
        }
        if (getIntent().getAction().equals(ACTION_VIEW_MUC)) {
            this.uuid = getIntent().getExtras().getString("uuid");
        }
        if (uuid != null) {
            this.mConversation = xmppConnectionService.findConversationByUuid(uuid);
            if (this.mConversation != null) {
                if (Compatibility.hasStoragePermission(this)) {
                    final int limit = GridManager.getCurrentColumnCount(this.binding.media);
                    xmppConnectionService.getAttachments(this.mConversation, limit, this);
                    this.binding.showMedia.setOnClickListener(
                            (v) -> MediaBrowserActivity.launch(this, mConversation));
                }
                updateView();
                invalidateOptionsMenu();
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (this.binding.mucEditor.getVisibility() == View.VISIBLE) {
            hideEditor();
        } else {
            super.onBackPressed();
        }
    }

    private void updateView() {
        invalidateOptionsMenu();
        if (mConversation == null) {
            return;
        }
        final MucOptions mucOptions = mConversation.getMucOptions();
        final User self = mucOptions.getSelf();
        final String account = mConversation.getAccount().getJid().asBareJid().toString();
        setTitle(
                mucOptions.isPrivateAndNonAnonymous()
                        ? R.string.action_muc_details
                        : R.string.channel_details);
        this.binding.editMucNameButton.setVisibility(
                (self.ranks(Affiliation.OWNER) || mucOptions.canChangeSubject())
                        ? View.VISIBLE
                        : View.GONE);
        final String usingAccount = getString(R.string.using_account, account);
        // Tint just the account JID with its consistent (XEP-0392) color when
        // more than one account is enabled; single account stays the default.
        if (xmppConnectionService != null
                && xmppConnectionService.hasMultipleEnabledAccounts()) {
            final android.text.SpannableString sp = new android.text.SpannableString(usingAccount);
            final int idx = usingAccount.lastIndexOf(account);
            if (idx >= 0) {
                sp.setSpan(
                        new android.text.style.ForegroundColorSpan(
                                eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(account)),
                        idx, idx + account.length(),
                        android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            this.binding.detailsAccount.setText(sp);
        } else {
            this.binding.detailsAccount.setText(usingAccount);
        }
        // JID labels have no keyboard action — keep them out of D-pad navigation.
        this.binding.detailsAccount.setFocusable(false);
        this.binding.jid.setFocusable(false);
        if (mConversation.isPrivateAndNonAnonymous()) {
            this.binding.jid.setText(
                    getString(R.string.hosted_on, mConversation.getAddress().getDomain()));
        } else {
            this.binding.jid.setText(mConversation.getAddress().asBareJid().toString());
        }
        AvatarWorkerTask.loadAvatar(
                mConversation, binding.yourPhoto, R.dimen.avatar_on_details_screen_size);
        String roomName = mucOptions.getName();
        String subject = mucOptions.getSubject();
        final boolean hasTitle;
        if (Bookmark.printableValue(roomName)) {
            this.binding.mucTitle.setText(roomName);
            this.binding.mucTitle.setVisibility(View.VISIBLE);
            hasTitle = true;
        } else if (!Bookmark.printableValue(subject)) {
            this.binding.mucTitle.setText(mConversation.getName());
            hasTitle = true;
            this.binding.mucTitle.setVisibility(View.VISIBLE);
        } else {
            hasTitle = false;
            this.binding.mucTitle.setVisibility(View.GONE);
        }
        if (Bookmark.printableValue(subject)) {
            final var spannable = new SpannableString(subject);
            StylingHelper.format(spannable, this.binding.mucSubject.getCurrentTextColor());
            Linkify.addLinks(spannable);
            FixedURLSpan.fix(spannable);
            this.binding.mucSubject.setText(spannable);
            this.binding.mucSubject.setTextAppearance(
                    subject.length() > (hasTitle ? 128 : 196)
                            ? com.google.android.material.R.style
                                    .TextAppearance_Material3_BodyMedium
                            : com.google.android.material.R.style
                                    .TextAppearance_Material3_BodyLarge);
            this.binding.mucSubject.setVisibility(View.VISIBLE);
            this.binding.mucSubject.setMovementMethod(LinkMovementMethod.getInstance());
            // LinkMovementMethod makes the TextView D-pad focusable so links can
            // be navigated — but we don't want arrow navigation to stop on the
            // (read-only) description. Disable focus; touch link-taps still work.
            this.binding.mucSubject.setFocusable(false);
        } else {
            this.binding.mucSubject.setVisibility(View.GONE);
        }
        this.binding.mucYourNick.setText(mucOptions.getActualNick());
        UserAdapter.setHats(this.binding.tags, self.getDynamicTags());
        if (mucOptions.online()) {
            this.binding.jidWarning.setVisibility(
                    mucOptions.isCompliant() ? View.INVISIBLE : View.VISIBLE);
            this.binding.usersWrapper.setVisibility(View.VISIBLE);
            if (mucOptions.getSelf().ranks(Affiliation.OWNER)) {
                this.binding.mucSettings.setVisibility(View.VISIBLE);
                this.binding.mucConferenceType.setText(MucConfiguration.describe(this, mucOptions));
            } else if (!mucOptions.isPrivateAndNonAnonymous() && mucOptions.nonanonymous()) {
                this.binding.mucSettings.setVisibility(View.VISIBLE);
                this.binding.mucConferenceType.setText(
                        R.string.group_chat_will_make_your_jabber_id_public);
            } else {
                this.binding.mucSettings.setVisibility(View.GONE);
            }
            if (mucOptions.mamSupport()) {
                this.binding.mucInfoMam.setText(R.string.server_info_available);
            } else {
                this.binding.mucInfoMam.setText(R.string.server_info_unavailable);
            }
            if (mucOptions.occupantId()) {
                this.binding.mucInfoOccupantId.setText(R.string.server_info_available);
            } else {
                this.binding.mucInfoOccupantId.setText(R.string.server_info_unavailable);
            }
            if (mucOptions.isPrivateAndNonAnonymous()) {
                this.binding.mucInfoModeratedRow.setVisibility(View.GONE);
            } else {
                this.binding.mucInfoModeratedRow.setVisibility(View.VISIBLE);
                if (mucOptions.moderation()) {
                    this.binding.mucInfoModeratedMessageRetraction.setText(
                            R.string.server_info_available);
                } else {
                    this.binding.mucInfoModeratedMessageRetraction.setText(
                            R.string.server_info_unavailable);
                }
            }
            if (self.ranks(Affiliation.OWNER)) {
                this.binding.changeConferenceButton.setVisibility(View.VISIBLE);
            } else {
                this.binding.changeConferenceButton.setVisibility(View.INVISIBLE);
            }
        } else {
            this.binding.jidWarning.setVisibility(View.INVISIBLE);
            this.binding.usersWrapper.setVisibility(View.GONE);
            this.binding.mucSettings.setVisibility(View.GONE);
        }

        final long mutedTill = mConversation.getLongAttribute(Conversation.ATTRIBUTE_MUTED_TILL, 0);
        if (mutedTill == Long.MAX_VALUE) {
            this.binding.notificationStatusText.setText(R.string.notify_never);
            this.binding.notificationStatusButton.setImageResource(
                    R.drawable.ic_notifications_off_24dp);
        } else if (System.currentTimeMillis() < mutedTill) {
            this.binding.notificationStatusText.setText(R.string.notify_paused);
            this.binding.notificationStatusButton.setImageResource(
                    R.drawable.ic_notifications_paused_24dp);
        } else if (mConversation.alwaysNotify()) {
            this.binding.notificationStatusText.setText(R.string.notify_on_all_messages);
            this.binding.notificationStatusButton.setImageResource(
                    R.drawable.ic_notifications_24dp);
        } else {
            this.binding.notificationStatusText.setText(R.string.notify_only_when_highlighted);
            this.binding.notificationStatusButton.setImageResource(
                    R.drawable.ic_notifications_none_24dp);
        }
        this.binding.users.post(
                () -> {
                    final var list =
                            mucOptions.getUsersPreview(
                                    GridManager.getCurrentColumnCount(binding.users));
                    this.mUserPreviewAdapter.submitList(list);
                });
        final var userCount = mucOptions.getUserCount();
        this.binding.invite.setVisibility(mucOptions.canInvite() ? View.VISIBLE : View.GONE);
        this.binding.showUsers.setVisibility(userCount == 0 ? View.GONE : View.VISIBLE);
        this.binding.showUsers.setText(
                getResources().getQuantityString(R.plurals.view_users, userCount, userCount));
        this.binding.usersWrapper.setVisibility(
                userCount > 0 || mucOptions.canInvite() ? View.VISIBLE : View.GONE);
        if (userCount == 0) {
            this.binding.noUsersHints.setText(
                    mucOptions.isPrivateAndNonAnonymous()
                            ? R.string.no_users_hint_group_chat
                            : R.string.no_users_hint_channel);
            this.binding.noUsersHints.setVisibility(View.VISIBLE);
        } else {
            this.binding.noUsersHints.setVisibility(View.GONE);
        }
    }

    private void displayToast(final String msg) {
        runOnUiThread(
                () -> {
                    if (isFinishing()) {
                        return;
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                });
    }

    @Override
    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

    @Override
    public void onTextChanged(CharSequence s, int start, int before, int count) {}

    @Override
    public void afterTextChanged(final Editable s) {
        if (mConversation == null) {
            return;
        }
        final MucOptions mucOptions = mConversation.getMucOptions();
        if (this.binding.mucEditor.getVisibility() == View.VISIBLE) {
            boolean subjectChanged =
                    changed(
                            binding.mucEditSubject.getEditableText().toString(),
                            mucOptions.getSubject());
            boolean nameChanged =
                    changed(
                            binding.mucEditTitle.getEditableText().toString(),
                            mucOptions.getRoomConfigName());
            if (subjectChanged || nameChanged) {
                this.binding.editMucNameButton.setImageResource(R.drawable.ic_save_24dp);
                this.binding.editMucNameButton.setContentDescription(getString(R.string.save));
            } else {
                this.binding.editMucNameButton.setImageResource(R.drawable.ic_cancel_24dp);
                this.binding.editMucNameButton.setContentDescription(getString(R.string.cancel));
            }
        }
    }
}
