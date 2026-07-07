package eu.siacs.conversations.ui;

import static eu.siacs.conversations.ui.XmppActivity.EXTRA_ACCOUNT;
import static eu.siacs.conversations.ui.XmppActivity.REQUEST_INVITE_TO_CONVERSATION;
import static eu.siacs.conversations.ui.util.SoftKeyboardUtils.hideSoftKeyboard;
import static eu.siacs.conversations.utils.PermissionUtils.allGranted;
import static eu.siacs.conversations.utils.PermissionUtils.audioGranted;
import static eu.siacs.conversations.utils.PermissionUtils.cameraGranted;
import static eu.siacs.conversations.utils.PermissionUtils.getFirstDenied;
import static eu.siacs.conversations.utils.PermissionUtils.writeGranted;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentSender.SendIntentException;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.OrientationEventListener;
import android.view.ScaleGestureDetector;
import android.view.Surface;

import androidx.camera.core.AspectRatio;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextUtils;
import android.util.Log;
import android.view.ContextMenu;
import android.view.ContextMenu.ContextMenuInfo;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;
import android.widget.AbsListView.OnScrollListener;
import android.widget.AdapterView;
import android.widget.AdapterView.AdapterContextMenuInfo;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView.OnEditorActionListener;
import android.widget.Toast;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.view.MenuProvider;
import androidx.core.view.inputmethod.InputConnectionCompat;
import androidx.databinding.DataBindingUtil;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Lifecycle;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.base.Optional;
import com.google.common.base.Strings;
import com.google.common.collect.Collections2;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import de.gultsch.common.Linkify;
import de.gultsch.common.MiniUri;
import de.gultsch.common.Patterns;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.PgpEngine;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.databinding.DialogModerationBinding;
import eu.siacs.conversations.databinding.FragmentConversationBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Blockable;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.DownloadableFile;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.UrlPreview;
import eu.siacs.conversations.services.UrlPreviewService;
import eu.siacs.conversations.entities.MucOptions;
import eu.siacs.conversations.entities.ReadByMarker;
import eu.siacs.conversations.entities.Transferable;
import eu.siacs.conversations.entities.TransferablePlaceholder;
import eu.siacs.conversations.http.HttpDownloadConnection;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.services.CallIntegrationConnectionService;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.ui.adapter.MediaPreviewAdapter;
import eu.siacs.conversations.ui.adapter.MessageAdapter;
import eu.siacs.conversations.ui.util.ActivityResult;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.ConversationMenuConfigurator;
import eu.siacs.conversations.ui.util.DateSeparator;
import eu.siacs.conversations.ui.util.EditMessageActionModeCallback;
import eu.siacs.conversations.ui.util.InChatSounds;
import eu.siacs.conversations.ui.util.ListViewUtils;
import eu.siacs.conversations.ui.util.MenuDoubleTabUtil;
import eu.siacs.conversations.ui.util.MucDetailsContextMenuHelper;
import eu.siacs.conversations.ui.util.PendingItem;
import eu.siacs.conversations.ui.util.PresenceSelector;
import eu.siacs.conversations.ui.util.ScrollState;
import eu.siacs.conversations.ui.util.SendButtonAction;
import eu.siacs.conversations.ui.util.SendButtonTool;
import eu.siacs.conversations.ui.util.ShareUtil;
import eu.siacs.conversations.ui.util.ViewUtil;
import eu.siacs.conversations.ui.widget.EditMessage;
import eu.siacs.conversations.utils.AccountUtils;
import eu.siacs.conversations.utils.CharSequences;
import eu.siacs.conversations.utils.Compatibility;
import eu.siacs.conversations.utils.EditorSupport;
import eu.siacs.conversations.utils.GeoHelper;
import eu.siacs.conversations.utils.MessageUtils;
import eu.siacs.conversations.utils.NickValidityChecker;
import eu.siacs.conversations.utils.PermissionUtils;
import eu.siacs.conversations.utils.QuickLoader;
import eu.siacs.conversations.utils.StylingHelper;
import eu.siacs.conversations.utils.TimeFrameUtils;
import eu.siacs.conversations.ui.util.QuoteHelper;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import eu.siacs.conversations.xmpp.jingle.AbstractJingleConnection;
import eu.siacs.conversations.xmpp.jingle.JingleFileTransferConnection;
import eu.siacs.conversations.xmpp.jingle.Media;
import eu.siacs.conversations.xmpp.jingle.OngoingRtpSession;
import eu.siacs.conversations.xmpp.jingle.RtpCapability;
import eu.siacs.conversations.xmpp.manager.BlockingManager;
import eu.siacs.conversations.xmpp.manager.ChatStateManager;
import eu.siacs.conversations.xmpp.manager.EntityTimeManager;
import eu.siacs.conversations.xmpp.manager.HttpUploadManager;
import eu.siacs.conversations.xmpp.manager.JingleManager;
import eu.siacs.conversations.xmpp.manager.MessageArchiveManager;
import eu.siacs.conversations.xmpp.manager.ModerationManager;
import eu.siacs.conversations.xmpp.manager.MultiUserChatManager;
import eu.siacs.conversations.xmpp.manager.PresenceManager;
import im.conversations.android.xmpp.model.muc.Role;
import im.conversations.android.xmpp.model.stanza.Presence;
import im.conversations.android.xmpp.model.state.Composing;
import im.conversations.android.xmpp.model.state.Paused;
import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

public class ConversationFragment extends XmppFragment
        implements EditMessage.KeyboardListener,
                MessageAdapter.OnContactPictureLongClicked,
                MessageAdapter.OnContactPictureClicked {

    private static Instant ackModeration = Instant.MIN;

    // URL preview compose-time state. Per-fragment instance: when the user
    // navigates away and back the dismissed-set resets.
    private UrlPreviewService urlPreviewService;
    private final android.os.Handler urlPreviewDebounce =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable urlPreviewDebounceTask;
    private final Set<String> urlPreviewDismissed = new HashSet<>();
    private String urlPreviewCurrentUrl;
    private String urlPreviewInFlightUrl;
    private UrlPreview urlPreviewPending;

    public static final int REQUEST_SEND_MESSAGE = 0x0201;
    public static final int REQUEST_DECRYPT_PGP = 0x0202;
    public static final int REQUEST_ENCRYPT_MESSAGE = 0x0207;
    public static final int REQUEST_TRUST_KEYS_TEXT = 0x0208;
    public static final int REQUEST_TRUST_KEYS_ATTACHMENTS = 0x0209;
    // Trust gate for direct (non-staged) sends — ping, voice note, location
    // picker — that don't have text in the input or attachments in the preview
    // adapter to replay from, so the pending send is stashed and replayed.
    public static final int REQUEST_TRUST_KEYS_DIRECT_SEND = 0x020A;
    public static final int REQUEST_START_DOWNLOAD = 0x0210;
    public static final int REQUEST_ADD_EDITOR_CONTENT = 0x0211;
    public static final int REQUEST_COMMIT_ATTACHMENTS = 0x0212;
    public static final int REQUEST_START_AUDIO_CALL = 0x213;
    public static final int REQUEST_START_VIDEO_CALL = 0x214;
    public static final int REQUEST_FORWARD_MESSAGE = 0x0215;
    public static final int REQUEST_VOICE_TO_TEXT = 0x0216;
    public static final int ATTACHMENT_CHOICE_CHOOSE_IMAGE = 0x0301;
    public static final int ATTACHMENT_CHOICE_TAKE_PHOTO = 0x0302;
    public static final int ATTACHMENT_CHOICE_CHOOSE_FILE = 0x0303;
    public static final int ATTACHMENT_CHOICE_RECORD_VOICE = 0x0304;
    public static final int ATTACHMENT_CHOICE_LOCATION = 0x0305;
    public static final int ATTACHMENT_CHOICE_INVALID = 0x0306;
    public static final int ATTACHMENT_CHOICE_RECORD_VIDEO = 0x0307;

    public static final String RECENTLY_USED_QUICK_ACTION = "recently_used_quick_action";
    public static final String STATE_CONVERSATION_UUID =
            ConversationFragment.class.getName() + ".uuid";
    public static final String STATE_SCROLL_POSITION =
            ConversationFragment.class.getName() + ".scroll_position";
    public static final String STATE_PHOTO_URI =
            ConversationFragment.class.getName() + ".media_previews";
    public static final String STATE_MEDIA_PREVIEWS =
            ConversationFragment.class.getName() + ".take_photo_uri";
    private static final String STATE_LAST_MESSAGE_UUID = "state_last_message_uuid";
    /** Set on the intent that launches the photo / video editor from a
     *  fresh camera shot. The editor activities echo this extra back onto
     *  the result Intent when (and only when) the user actively cancels
     *  via X / back — OS-destroyed editors return a null Intent so the
     *  extra is naturally absent. The negative-result handler uses this
     *  to decide whether to re-open the camera for retake. */
    public static final String EXTRA_FROM_CAMERA_SESSION =
            ConversationFragment.class.getName() + ".from_camera_session";

    private final List<Message> messageList = new ArrayList<>();
    private final PendingItem<ActivityResult> postponedActivityResult = new PendingItem<>();
    private final PendingItem<String> pendingConversationsUuid = new PendingItem<>();
    private final PendingItem<ArrayList<Attachment>> pendingMediaPreviews = new PendingItem<>();
    private final PendingItem<Bundle> pendingExtras = new PendingItem<>();
    private final PendingItem<Uri> pendingTakePhotoUri = new PendingItem<>();
    private final PendingItem<ScrollState> pendingScrollState = new PendingItem<>();
    private final PendingItem<String> pendingLastMessageUuid = new PendingItem<>();
    private final PendingItem<Message> pendingMessage = new PendingItem<>();
    // Set when the user sends an attachment / voice note (added asynchronously, so
    // unlike a text message it isn't in the list yet): the next refresh() that
    // brings it in scrolls to the bottom, honouring the same "scroll to bottom"
    // preference the text-send path (messageSent) uses.
    private boolean scrollToBottomOnNextUpdate = false;
    private final MediaPreviewAdapter mediaPreviewAdapter = new MediaPreviewAdapter(this);
    public Uri mPendingEditorContent = null;
    protected MessageAdapter messageListAdapter;
    private eu.siacs.conversations.ui.widget.QuickReactionPopup quickReactionPopup;
    private String quickReactionMessageUuid;
    private boolean multiSelectWasMultiple;
    private final java.util.Set<String> selectedMessageUuids = new java.util.LinkedHashSet<>();
    private boolean multiSelectMode = false;
    private boolean contextMenuFromActionMode = false;
    private boolean contextMenuFromFileDeleted = false;
    private String lastMessageUuid = null;
    private Conversation conversation;
    private FragmentConversationBinding binding;
    private Toast messageLoaderToast;
    private boolean reInitRequiredOnStart = true;

    // Quick video recording fields
    private PreviewView quickVideoPreview;
    private android.widget.TextView quickVideoTimer;
    private android.widget.ImageButton quickVideoFlash;
    private View quickVideoOverlay;
    private boolean quickVideoTorchOn = false;
    private Camera quickVideoCamera;
    private Recording quickVideoRecording;
    private VideoCapture<Recorder> quickVideoCapture;
    private ProcessCameraProvider quickVideoCameraProvider;
    private File quickVideoFile;
    private long quickVideoStartTime;
    private float quickVideoDownY;
    private boolean quickVideoActive = false;
    private boolean quickVideoIsBackCamera = true;
    private boolean quickVideoFlipSwiped = false;
    private float quickVideoSwipeStartY;
    private OrientationEventListener quickVideoOrientationListener;
    private int quickVideoDisplayRotation = -1;
    private String pendingQuoteText = null;
    private static final long QUICK_VIDEO_LONG_PRESS_DELAY = 400L;
    private final Handler quickVideoHandler = new Handler(Looper.getMainLooper());
    private final Runnable quickVideoTimerRunnable = new Runnable() {
        @Override
        public void run() {
            if (quickVideoActive && quickVideoTimer != null) {
                long elapsed = System.currentTimeMillis() - quickVideoStartTime;
                long seconds = (elapsed / 1000) % 60;
                long minutes = (elapsed / 1000) / 60;
                quickVideoTimer.setText(String.format(Locale.US, "%02d:%02d", minutes, seconds));
                quickVideoHandler.postDelayed(this, 500);
            }
        }
    };

    private final OnClickListener clickToMuc =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    ConferenceDetailsActivity.open(getActivity(), conversation);
                }
            };
    private final OnClickListener leaveMuc =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    requireXmppActivity().xmppConnectionService.archiveConversation(conversation);
                }
            };
    private final OnClickListener joinMuc =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    requireXmppActivity().xmppConnectionService.joinMuc(conversation);
                }
            };

    private final OnClickListener acceptJoin =
            new OnClickListener() {
                @Override
                public void onClick(View v) {
                    conversation.setAttribute("accept_non_anonymous", true);
                    requireXmppActivity().xmppConnectionService.updateConversation(conversation);
                    requireXmppActivity().xmppConnectionService.joinMuc(conversation);
                }
            };

    private final OnClickListener enterPassword =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    MucOptions muc = conversation.getMucOptions();
                    String password = muc.getPassword();
                    if (password == null) {
                        password = "";
                    }
                    requireXmppActivity()
                            .quickPasswordEdit(
                                    password,
                                    value -> {
                                        requireXmppActivity()
                                                .xmppConnectionService
                                                .providePasswordForMuc(conversation, value);
                                        return null;
                                    });
                }
            };

    private final XmppConnectionService.OnMoreMessagesLoaded onMoreMessagesLoaded =
            new XmppConnectionService.OnMoreMessagesLoaded() {
                @Override
                public void onMoreMessagesLoaded(final int c, final Conversation conversation) {
                    if (ConversationFragment.this.conversation != conversation) {
                        conversation.messagesLoaded.set(true);
                        return;
                    }
                    runOnUiThreadQuiet(() -> dispatchMoreMessagesLoaded(c, conversation));
                }

                private void dispatchMoreMessagesLoaded(
                        final int c, final Conversation conversation) {
                    synchronized (messageList) {
                        onMoreMessagesLoadedImpl(c, conversation);
                    }
                }

                @Override
                public void informUser(final int resId) {
                    runOnUiThreadQuiet(() -> informUserImpl(resId));
                }
            };

    private final XmppConnectionService.OnMoreMessagesLoaded onNewerMessagesLoaded =
            new XmppConnectionService.OnMoreMessagesLoaded() {
                @Override
                public void onMoreMessagesLoaded(final int c, final Conversation conversation) {
                    if (ConversationFragment.this.conversation != conversation) {
                        return;
                    }
                    runOnUiThreadQuiet(
                            () -> {
                                synchronized (messageList) {
                                    onNewerMessagesLoadedImpl(c, conversation);
                                }
                            });
                }

                @Override
                public void informUser(final int resId) {
                    runOnUiThreadQuiet(() -> informUserImpl(resId));
                }
            };

    private void runOnUiThreadQuiet(final Runnable runnable) {
        try {
            runOnUiThread(runnable);
        } catch (final IllegalStateException e) {
            Log.d(Config.LOGTAG, "skip execution on UI thread. activity is gone", e);
        }
    }

    private void populateMessageList() {
        if (this.conversation == null) return;
        this.conversation.populateWithMessages(this.messageList);
        // "Hide deleted messages" preference: skip rows the user (or
        // peer) retracted so they don't take space in the chat.
        // Default is to keep them shown.
        final boolean hideDeleted = android.preference.PreferenceManager
                .getDefaultSharedPreferences(requireActivity())
                .getBoolean(eu.siacs.conversations.AppSettings.HIDE_DELETED_MESSAGES, false);
        if (hideDeleted) {
            // Only hide proper retractions ("This message was deleted").
            // A file that's been removed from disk (isFileOrImage() &&
            // isDeleted()) is shown as "File deleted" — the attachment
            // record still stands and shouldn't be hidden.
            this.messageList.removeIf(m -> m.isDeleted() && !m.isFileOrImage());
        }
        final var xmppActivity = (XmppActivity) getActivity();
        if (xmppActivity == null || xmppActivity.xmppConnectionService == null) return;
        final var service = xmppActivity.xmppConnectionService;
        if (!service.isHideHistoryEnabled()) return;
        final long floor = service.getEffectiveHistoryFloor(this.conversation.getAccount());
        this.messageList.removeIf(m -> Message.isHiddenByHistoryFloor(m, floor, true));
    }

    private boolean rejoinIfWindowed() {
        if (this.conversation == null
                || this.conversation.messagesLoadedNewer.get()) {
            return false;
        }
        final var activity = (XmppActivity) getActivity();
        if (activity == null || activity.xmppConnectionService == null) {
            return false;
        }
        activity.xmppConnectionService.rejoinLatestMessages(this.conversation);
        populateMessageList();
        try {
            updateStatusMessages();
        } catch (final IllegalStateException e) {
            Log.d(Config.LOGTAG, "could not update status messages on rejoin");
        }
        messageListAdapter.notifyDataSetChanged();
        if (binding != null) {
            setSelection(Math.max(0, messageList.size() - 1), true);
        }
        return true;
    }

    private void onMoreMessagesLoadedImpl(final int c, final Conversation conversation) {
        final int oldPosition = binding.messagesView.getFirstVisiblePosition();
        Message message = null;
        int childPos;
        for (childPos = 0; childPos + oldPosition < messageList.size(); ++childPos) {
            message = messageList.get(oldPosition + childPos);
            if (message.getType() != Message.TYPE_STATUS) {
                break;
            }
        }
        final String uuid = message != null ? message.getUuid() : null;
        final View v = binding.messagesView.getChildAt(childPos);
        final int pxOffset = (v == null) ? 0 : v.getTop();
        populateMessageList();
        try {
            updateStatusMessages();
        } catch (final IllegalStateException e) {
            Log.d(Config.LOGTAG, "could not update status messages");
        }
        messageListAdapter.notifyDataSetChanged();
        int pos = Math.max(getIndexOf(uuid, messageList), 0);
        binding.messagesView.setSelectionFromTop(pos, pxOffset);
        if (messageLoaderToast != null) {
            messageLoaderToast.cancel();
        }
        // Only reopen the load-more gate if the server actually returned more
        // messages — otherwise we'd loop forever on a conversation whose head
        // is fully exhausted (or whose new messages are all hidden by UI
        // filters such as "hide messages not for this device").
        if (c > 0) {
            conversation.messagesLoaded.set(true);
        }
    }

    private void onNewerMessagesLoadedImpl(final int c, final Conversation conversation) {
        // Anchor scroll on the currently-visible bottom item so freshly
        // appended newer messages don't snap the viewport upward.
        final int firstVisible = binding.messagesView.getFirstVisiblePosition();
        Message anchor = null;
        int anchorRowOffset = 0;
        if (firstVisible >= 0 && firstVisible < messageList.size()) {
            anchor = messageList.get(firstVisible);
            final View row = binding.messagesView.getChildAt(0);
            anchorRowOffset = row == null ? 0 : row.getTop();
        }
        final String anchorUuid = anchor == null ? null : anchor.getUuid();
        populateMessageList();
        try {
            updateStatusMessages();
        } catch (final IllegalStateException e) {
            Log.d(Config.LOGTAG, "could not update status messages");
        }
        messageListAdapter.notifyDataSetChanged();
        if (anchorUuid != null) {
            final int pos = getIndexOf(anchorUuid, messageList);
            if (pos >= 0) {
                binding.messagesView.setSelectionFromTop(pos, anchorRowOffset);
            }
        }
        // The service flipped messagesLoadedNewer to true on its own once the
        // last batch came back smaller than PAGE_SIZE; here we just release
        // the in-flight gate so a subsequent scroll can fetch more (when there
        // ARE more) without piling up overlapping queries.
        conversation.loadingNewerMessages.set(false);
    }

    private void informUserImpl(final int resId) {
        if (messageLoaderToast != null) {
            messageLoaderToast.cancel();
        }
        try {
            messageLoaderToast = Toast.makeText(requireContext(), resId, Toast.LENGTH_LONG);
            messageLoaderToast.show();
        } catch (final IllegalStateException ignored) {
            // no reason to show toast when activity is gone
        }
    }

    private final OnScrollListener mOnScrollListener =
            new OnScrollListener() {

                @Override
                public void onScrollStateChanged(AbsListView view, int scrollState) {
                    if (scrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                        if (quickReactionPopup != null) {
                            quickReactionPopup.dismiss();
                            quickReactionPopup = null;
                            quickReactionMessageUuid = null;
                        }
                    }
                    if (AbsListView.OnScrollListener.SCROLL_STATE_IDLE == scrollState) {
                        fireReadEvent();
                    }
                }

                @Override
                public void onScroll(
                        final AbsListView view,
                        int firstVisibleItem,
                        int visibleItemCount,
                        int totalItemCount) {
                    toggleScrollDownButton(view);
                    updateDateHeaderPill();
                    if (multiSelectMode) {
                        updateSelectionHighlights();
                    }
                    synchronized (ConversationFragment.this.messageList) {
                        if (firstVisibleItem < 5
                                && conversation != null
                                && conversation.messagesLoaded.compareAndSet(true, false)
                                && !messageList.isEmpty()) {
                            // Anchor on the oldest *stored* message (not the
                            // displayed list) so UI-side filters can't stall
                            // paging into a tight loop.
                            final long timestamp =
                                    conversation.getOldestStoredTimestamp();
                            if (timestamp > 0) {
                                requireXmppActivity()
                                        .xmppConnectionService
                                        .loadMoreMessages(
                                                conversation, timestamp, onMoreMessagesLoaded);
                            } else {
                                conversation.messagesLoaded.set(true);
                            }
                        }
                        // Symmetric scroll-down paging: only active while the
                        // in-memory list is a window from a search-jump.
                        if (conversation != null
                                && !conversation.messagesLoadedNewer.get()
                                && (firstVisibleItem + visibleItemCount) >= totalItemCount - 5
                                && conversation.loadingNewerMessages.compareAndSet(false, true)
                                && !messageList.isEmpty()) {
                            final long timestamp =
                                    conversation.getNewestStoredTimestamp();
                            if (timestamp > 0) {
                                requireXmppActivity()
                                        .xmppConnectionService
                                        .loadNewerMessages(
                                                conversation,
                                                timestamp,
                                                onNewerMessagesLoaded);
                            } else {
                                conversation.loadingNewerMessages.set(false);
                            }
                        }
                    }
                }
            };
    private final EditMessage.OnCommitContentListener mEditorContentListener =
            (inputContentInfo, flags, opts, contentMimeTypes) -> {
                // try to get permission to read the image, if applicable
                if ((flags & InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION) != 0) {
                    try {
                        inputContentInfo.requestPermission();
                    } catch (Exception e) {
                        Log.e(
                                Config.LOGTAG,
                                "InputContentInfoCompat#requestPermission() failed.",
                                e);
                        Toast.makeText(
                                        requireContext(),
                                        requireContext()
                                                .getString(
                                                        R.string.no_permission_to_access_x,
                                                        inputContentInfo.getDescription()),
                                        Toast.LENGTH_LONG)
                                .show();
                        return false;
                    }
                }
                if (hasPermissions(
                        REQUEST_ADD_EDITOR_CONTENT, Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                    attachEditorContentToConversation(inputContentInfo.getContentUri());
                } else {
                    mPendingEditorContent = inputContentInfo.getContentUri();
                }
                return true;
            };
    private Message selectedMessage;
    // Keyboard ←/→ seek step for a highlighted, playing voice note.
    private static final long VOICE_SEEK_STEP_MS = 3000L;
    private final OnClickListener mEnableAccountListener =
            new OnClickListener() {
                @Override
                public void onClick(View v) {
                    final Account account = conversation == null ? null : conversation.getAccount();
                    if (account != null) {
                        account.setOption(Account.OPTION_SOFT_DISABLED, false);
                        account.setOption(Account.OPTION_DISABLED, false);
                        requireXmppActivity().xmppConnectionService.updateAccount(account);
                    }
                }
            };
    private final OnClickListener mUnblockClickListener =
            new OnClickListener() {
                @Override
                public void onClick(final View v) {
                    v.post(() -> v.setVisibility(View.INVISIBLE));
                    if (conversation.isDomainBlocked()) {
                        BlockContactDialog.show(requireXmppActivity(), conversation);
                    } else {
                        unblockConversation(conversation);
                    }
                }
            };
    private final OnClickListener mBlockClickListener = this::showBlockSubmenu;
    private final OnClickListener mAddBackClickListener =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    final Contact contact = conversation == null ? null : conversation.getContact();
                    if (contact != null) {
                        requireXmppActivity().xmppConnectionService.createContact(contact);
                        requireXmppActivity().switchToContactDetails(contact);
                    }
                }
            };
    private final View.OnLongClickListener mLongPressBlockListener = this::showBlockSubmenu;
    private final OnClickListener mAllowPresenceSubscription =
            new OnClickListener() {
                @Override
                public void onClick(View v) {
                    final Contact contact = conversation == null ? null : conversation.getContact();
                    if (contact != null) {
                        final var connection = contact.getAccount().getXmppConnection();
                        connection
                                .getManager(PresenceManager.class)
                                .subscribed(contact.getAddress().asBareJid());
                        hideSnackbar();
                    }
                }
            };
    protected OnClickListener clickToDecryptListener =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    PendingIntent pendingIntent =
                            conversation.getAccount().getPgpDecryptionService().getPendingIntent();
                    if (pendingIntent != null) {
                        try {
                            getActivity()
                                    .startIntentSenderForResult(
                                            pendingIntent.getIntentSender(),
                                            REQUEST_DECRYPT_PGP,
                                            null,
                                            0,
                                            0,
                                            0,
                                            Compatibility.pgpStartIntentSenderOptions());
                        } catch (SendIntentException e) {
                            Toast.makeText(
                                            getActivity(),
                                            R.string.unable_to_connect_to_keychain,
                                            Toast.LENGTH_SHORT)
                                    .show();
                            conversation
                                    .getAccount()
                                    .getPgpDecryptionService()
                                    .continueDecryption(true);
                        }
                    }
                    updateSnackBar(conversation);
                }
            };
    private final AtomicBoolean mSendingPgpMessage = new AtomicBoolean(false);
    private final OnEditorActionListener mEditorActionListener =
            (v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    // Same stale-Enter guard as onEnterPressed: a physical Enter
                    // that opened a search result can surface here as the send
                    // action; if it predates the chat open, don't send the draft.
                    if (event != null
                            && event.getEventTime() > 0
                            && event.getEventTime() <= this.chatOpenedUptimeMs) {
                        return true;
                    }
                    InputMethodManager imm =
                            (InputMethodManager)
                                    requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null && imm.isFullscreenMode()) {
                        imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
                    }
                    sendMessage();
                    return true;
                } else {
                    return false;
                }
            };
    private final OnClickListener mScrollButtonListener =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    stopScrolling();
                    if (rejoinIfWindowed()) {
                        return;
                    }
                    setSelection(binding.messagesView.getCount() - 1, true);
                }
            };
    private final OnClickListener mSendButtonListener =
            new OnClickListener() {

                @Override
                public void onClick(View v) {
                    // If recording is locked, tapping send finishes the recording
                    if (binding.voiceRecordingView.isRecording()) {
                        sendVoiceNote();
                        return;
                    }
                    Object tag = v.getTag();
                    if (tag instanceof SendButtonAction action) {
                        switch (action) {
                            case TAKE_PHOTO:
                            case RECORD_VIDEO:
                            case SEND_LOCATION:
                            case RECORD_VOICE:
                            case CHOOSE_PICTURE:
                                // Voice recording is handled by touch listener now
                                if (action == SendButtonAction.RECORD_VOICE) {
                                    return;
                                }
                                attachFile(action.toChoice());
                                break;
                            case CANCEL:
                                if (conversation != null) {
                                    if (conversation.setCorrectingMessage(null)) {
                                        binding.textinput.setText("");
                                        binding.textinput.append(conversation.getDraftMessage());
                                        conversation.setDraftMessage(null);
                                    } else if (conversation.getMode() == Conversation.MODE_MULTI) {
                                        conversation.setNextCounterpart(null);
                                        binding.textinput.setText("");
                                    } else {
                                        binding.textinput.setText("");
                                    }
                                    updateChatMsgHint();
                                    updateSendButton();
                                    updateEditablity();
                                }
                                break;
                            default:
                                sendMessage();
                        }
                    } else {
                        sendMessage();
                    }
                }
            };
    // Kept so we can synchronously hide the disappearing-messages chip the
    // instant we switch conversations (see reInit), before the async menu
    // rebuild — otherwise the previous timer-chat's chip lingers for a frame.
    private Menu optionsMenu;

    // XEP-0045 voice requests: the currently-open moderator dialog (if any) and its
    // rows, kept so the dialog can be rebuilt in realtime when another moderator
    // approves a request (which clears it via a role-change presence broadcast).
    private androidx.appcompat.app.AlertDialog voiceRequestsDialog;
    private android.widget.LinearLayout voiceRequestsContainer;
    private android.widget.TextView voiceRequestsEmpty;
    private Conversation voiceRequestsConversation;
    private final java.util.List<android.util.Pair<android.widget.CheckBox, MucOptions.VoiceRequest>>
            voiceRequestRows = new java.util.ArrayList<>();

    private final MenuProvider menuProvider =
            new MenuProvider() {
                @Override
                public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                    ConversationFragment.this.optionsMenu = menu;
                    menuInflater.inflate(R.menu.fragment_conversation, menu);
                    final MenuItem menuMucDetails = menu.findItem(R.id.action_muc_details);
                    final MenuItem menuContactDetails = menu.findItem(R.id.action_contact_details); // may be null if removed
                    final MenuItem menuInviteContact = menu.findItem(R.id.action_invite);
                    final MenuItem menuMute = menu.findItem(R.id.action_mute);
                    final MenuItem menuUnmute = menu.findItem(R.id.action_unmute);
                    final MenuItem menuOngoingCall = menu.findItem(R.id.action_ongoing_call);
                    final MenuItem menuVideoCall = menu.findItem(R.id.action_video_call);
                    final MenuItem menuAudioCall = menu.findItem(R.id.action_audio_call);
                    final MenuItem menuTogglePinned = menu.findItem(R.id.action_toggle_pinned);
                    final MenuItem menuPing = menu.findItem(R.id.action_ping);
                    final MenuItem menuRequestVoice = menu.findItem(R.id.action_request_voice);
                    final MenuItem menuVoiceRequests = menu.findItem(R.id.action_voice_requests);
                    final var c = ConversationFragment.this.conversation;
                    if (c == null) {
                        return;
                    }
                    if (c.getMode() == Conversation.MODE_MULTI) {
                        if (menuContactDetails != null) menuContactDetails.setVisible(false);
                        menuPing.setVisible(false);
                        menuInviteContact.setVisible(c.getMucOptions().canInvite());
                        menuRequestVoice.setVisible(c.getMucOptions().canRequestVoice());
                        configureVoiceRequestBadge(menuVoiceRequests, c);
                        menuMucDetails.setTitle(
                                c.getMucOptions().isPrivateAndNonAnonymous()
                                        ? R.string.action_muc_details
                                        : R.string.channel_details);
                        menuVideoCall.setVisible(false);
                        menuAudioCall.setVisible(false);
                        menuOngoingCall.setVisible(false);
                    } else {
                        final var manager =
                                c.getAccount().getXmppConnection().getManager(JingleManager.class);
                        final XmppConnectionService service = getXmppConnectionService();
                        final Optional<OngoingRtpSession> ongoingRtpSession =
                                service == null
                                        ? Optional.absent()
                                        : manager.getOngoingRtpConnection(c.getContact());
                        if (ongoingRtpSession.isPresent()) {
                            menuOngoingCall.setVisible(true);
                            menuVideoCall.setVisible(false);
                            menuAudioCall.setVisible(false);
                        } else {
                            menuOngoingCall.setVisible(false);
                            // Hide the call icons when the user has disabled
                            // voice/video calls for this contact.
                            final boolean callsDisabled =
                                    c.getContact() != null
                                            && c.getContact().getOption(
                                                    eu.siacs.conversations.entities
                                                            .Contact.Options.DISABLE_CALLS);
                            final boolean cameraAvailable =
                                    requireXmppActivity().isCameraFeatureAvailable();
                            menuVideoCall.setVisible(cameraAvailable && !callsDisabled);
                            menuAudioCall.setVisible(!callsDisabled);
                        }
                        if (menuContactDetails != null) menuContactDetails.setVisible(false);
                        menuMucDetails.setVisible(false);
                        menuInviteContact.setVisible(false);
                        menuRequestVoice.setVisible(false);
                        menuVoiceRequests.setVisible(false);
                    }
                    if (c.isMuted()) {
                        menuMute.setVisible(false);
                    } else {
                        menuUnmute.setVisible(false);
                    }
                    ConversationMenuConfigurator.configureAttachmentMenu(c, menu);
                    ConversationMenuConfigurator.configureEncryptionMenu(c, menu);
                    if (c.getBooleanAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, false)) {
                        menuTogglePinned.setTitle(R.string.remove_from_favorites);
                    } else {
                        menuTogglePinned.setTitle(R.string.add_to_favorites);
                    }
                    final MenuItem menuDeleteBg = menu.findItem(R.id.action_delete_custom_bg);
                    if (menuDeleteBg != null) {
                        final var activity = getActivity();
                        menuDeleteBg.setVisible(
                                activity != null
                                        && eu.siacs.conversations.utils.ChatBackgroundHelper
                                                .getBgFile(activity, c.getUuid())
                                                .exists());
                    }
                    configureEphemeralChip(menu.findItem(R.id.action_ephemeral_timer), c);
                }

                @Override
                public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                    if (MenuDoubleTabUtil.shouldIgnoreTap()) {
                        return false;
                    } else if (conversation == null) {
                        return false;
                    }
                    final int menuItemId = menuItem.getItemId();
                    if (menuItemId == R.id.attach_choose_picture || menuItemId == R.id.attach_take_picture || menuItemId == R.id.attach_record_video || menuItemId == R.id.attach_choose_file || menuItemId == R.id.attach_location) {
                        handleAttachmentSelection(menuItem);
                    } else if (menuItemId == R.id.action_search) {
                        startSearch();
                    } else if (menuItemId == R.id.action_archive) {
                        requireXmppActivity()
                                .xmppConnectionService
                                .archiveConversation(conversation);
                    } else if (menuItemId == R.id.action_contact_details) {
                        requireXmppActivity().switchToContactDetails(conversation.getContact());
                    } else if (menuItemId == R.id.action_muc_details) {
                        ConferenceDetailsActivity.open(getActivity(), conversation);
                    } else if (menuItemId == R.id.action_invite) {
                        startActivityForResult(
                                ChooseContactActivity.create(requireActivity(), conversation),
                                REQUEST_INVITE_TO_CONVERSATION);
                    } else if (menuItemId == R.id.action_request_voice) {
                        requestVoice(conversation);
                    } else if (menuItemId == R.id.action_clear_history) {
                        clearHistoryDialog(conversation);
                    } else if (menuItemId == R.id.action_mute) {
                        muteConversationDialog(conversation);
                    } else if (menuItemId == R.id.action_unmute) {
                        unMuteConversation(conversation);
                    } else if (menuItemId == R.id.action_block || menuItemId == R.id.action_unblock) {
                        final Activity activity = getActivity();
                        if (activity instanceof XmppActivity) {
                            BlockContactDialog.show((XmppActivity) activity, conversation);
                        }
                    } else if (menuItemId == R.id.action_audio_call) {
                        checkPermissionAndTriggerAudioCall();
                    } else if (menuItemId == R.id.action_video_call) {
                        checkPermissionAndTriggerVideoCall();
                    } else if (menuItemId == R.id.action_ongoing_call) {
                        returnToOngoingCall();
                    } else if (menuItemId == R.id.action_ping) {
                        sendPingMessage();
                    } else if (menuItemId == R.id.action_toggle_pinned) {
                        togglePinned();
                    } else if (menuItemId == R.id.action_set_custom_bg) {
                        eu.siacs.conversations.utils.ChatBackgroundHelper.openBGPicker(
                                ConversationFragment.this);
                    } else if (menuItemId == R.id.action_delete_custom_bg) {
                        final var activity = getActivity();
                        if (activity != null && conversation != null) {
                            final java.io.File bgFile =
                                    eu.siacs.conversations.utils.ChatBackgroundHelper.getBgFile(
                                            activity, conversation.getUuid());
                            if (bgFile.exists()) {
                                if (bgFile.delete()) {
                                    android.widget.Toast.makeText(
                                                    activity,
                                                    R.string.delete_background_success,
                                                    android.widget.Toast.LENGTH_LONG)
                                            .show();
                                } else {
                                    android.widget.Toast.makeText(
                                                    activity,
                                                    R.string.delete_background_failed,
                                                    android.widget.Toast.LENGTH_LONG)
                                            .show();
                                }
                            } else {
                                android.widget.Toast.makeText(
                                                activity,
                                                R.string.no_background_set,
                                                android.widget.Toast.LENGTH_LONG)
                                        .show();
                            }
                            updateChatBG();
                            activity.invalidateOptionsMenu();
                        }
                    }
                    return false;
                }
            };

    /** Show/hide and label the disappearing-messages toolbar chip (1:1 only,
     *  visible only while active). Tapping it opens the duration/off dialog. */
    /** Synchronously drop the disappearing-messages chip from the live toolbar.
     *  Called when switching conversations so the previous timer-chat's chip
     *  can't survive a frame into the next chat; the subsequent
     *  invalidateOptionsMenu re-shows it only if the new chat actually has a
     *  timer. */
    private void hideEphemeralChip() {
        if (optionsMenu == null) {
            return;
        }
        final MenuItem item = optionsMenu.findItem(R.id.action_ephemeral_timer);
        if (item != null) {
            item.setVisible(false);
        }
    }

    private void configureEphemeralChip(final MenuItem item, final Conversation c) {
        if (item == null) {
            return;
        }
        final boolean active = c.getMode() == Conversation.MODE_SINGLE && c.getEphemeralTimer() > 0;
        item.setVisible(active);
        if (!active) {
            return;
        }
        final View actionView = item.getActionView();
        if (actionView == null) {
            return;
        }
        final android.widget.TextView text = actionView.findViewById(R.id.ephemeral_chip_text);
        if (text != null) {
            text.setText(
                    eu.siacs.conversations.utils.EphemeralMessages.shortLabel(
                            c.getEphemeralTimer()));
        }
        actionView.setOnClickListener(v -> showEphemeralDialog(c));
    }

    // ---- XEP-0045 voice requests ----

    /** Visitor action: ask the room's moderators for voice. */
    private void requestVoice(final Conversation c) {
        if (c == null) {
            return;
        }
        final var connection = c.getAccount().getXmppConnection();
        if (connection == null) {
            return;
        }
        // Feedback (confirmation or rejection) is shown by the manager once the outcome
        // is known, so that only one toast appears — never "sent" followed by an error.
        connection.getManager(MultiUserChatManager.class).requestVoice(c);
    }

    /** Moderator toolbar badge: visible only while there is at least one pending request. */
    private void configureVoiceRequestBadge(final MenuItem item, final Conversation c) {
        if (item == null) {
            return;
        }
        final var muc = c.getMucOptions();
        final int count = muc.canModerateVoice() ? muc.getVoiceRequestCount() : 0;
        item.setVisible(count > 0);
        if (count <= 0) {
            return;
        }
        final View actionView = item.getActionView();
        if (actionView == null) {
            return;
        }
        final eu.siacs.conversations.ui.widget.UnreadCountCustomView badge =
                actionView.findViewById(R.id.voice_request_badge);
        if (badge != null) {
            badge.setVisibility(View.VISIBLE);
            badge.setUnreadCount(count);
        }
        actionView.setOnClickListener(v -> showVoiceRequestsDialog(c));
    }

    /** Moderator dialog: approve/disapprove the pending voice requests. */
    private void showVoiceRequestsDialog(final Conversation c) {
        if (c == null) {
            return;
        }
        final View view =
                getLayoutInflater().inflate(R.layout.dialog_voice_requests, null, false);
        this.voiceRequestsContainer = view.findViewById(R.id.voice_requests_container);
        this.voiceRequestsEmpty = view.findViewById(R.id.voice_requests_empty);
        this.voiceRequestsConversation = c;
        final androidx.appcompat.app.AlertDialog dialog =
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.voice_requests_title)
                        .setView(view)
                        // Layout: Cancel pinned far-left (neutral), Decline +
                        // Approve grouped far-right (negative + positive).
                        .setPositiveButton(R.string.approve, null)
                        .setNegativeButton(R.string.disapprove, null)
                        .setNeutralButton(R.string.cancel, null)
                        .create();
        this.voiceRequestsDialog = dialog;
        dialog.setOnShowListener(
                d -> {
                    final var approve =
                            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
                    final var disapprove =
                            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE);
                    // Tint Decline red (theme-aware, same colorError the delete
                    // dialog's "Delete for everyone" uses) so it matches the web
                    // and reads as the destructive choice in light and dark.
                    disapprove.setTextColor(
                            com.google.android.material.color.MaterialColors.getColor(
                                    requireView(), androidx.appcompat.R.attr.colorError));
                    approve.setOnClickListener(
                            v -> {
                                if (handleVoiceRequestDecision(c, true) > 0) {
                                    dialog.dismiss();
                                }
                            });
                    disapprove.setOnClickListener(
                            v -> {
                                if (handleVoiceRequestDecision(c, false) > 0) {
                                    dialog.dismiss();
                                }
                            });
                    populateVoiceRequestRows();
                });
        dialog.setOnDismissListener(
                d -> {
                    if (this.voiceRequestsDialog == dialog) {
                        this.voiceRequestsDialog = null;
                        this.voiceRequestsContainer = null;
                        this.voiceRequestsEmpty = null;
                        this.voiceRequestsConversation = null;
                        this.voiceRequestRows.clear();
                    }
                });
        dialog.show();
    }

    /** Rebuild the request rows, preserving which nicks were checked. Safe to call repeatedly
     *  (e.g. on every conversation update) while the dialog is open. */
    private void populateVoiceRequestRows() {
        final android.widget.LinearLayout container = this.voiceRequestsContainer;
        if (container == null || this.voiceRequestsConversation == null) {
            return;
        }
        final java.util.Set<String> checked = new java.util.HashSet<>();
        for (final var pair : this.voiceRequestRows) {
            if (pair.first != null && pair.first.isChecked()) {
                checked.add(pair.second.nick);
            }
        }
        this.voiceRequestRows.clear();
        container.removeAllViews();
        final var requests = this.voiceRequestsConversation.getMucOptions().getVoiceRequests();
        // With a single request there's nothing to multi-select — show a plain label and let
        // Approve/Decline act on that one user directly. Checkboxes only appear for 2+.
        final boolean single = requests.size() == 1;
        for (final var request : requests) {
            if (single) {
                final android.widget.TextView label =
                        (android.widget.TextView)
                                getLayoutInflater()
                                        .inflate(
                                                R.layout.dialog_voice_request_label,
                                                container,
                                                false);
                label.setText(request.getDisplayName());
                container.addView(label);
                this.voiceRequestRows.add(new android.util.Pair<>(null, request));
            } else {
                final android.widget.CheckBox cb =
                        (android.widget.CheckBox)
                                getLayoutInflater()
                                        .inflate(
                                                R.layout.dialog_voice_request_row, container, false);
                cb.setText(request.getDisplayName());
                cb.setChecked(checked.contains(request.nick));
                container.addView(cb);
                this.voiceRequestRows.add(new android.util.Pair<>(cb, request));
            }
        }
        final boolean empty = requests.isEmpty();
        if (this.voiceRequestsEmpty != null) {
            this.voiceRequestsEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        }
        container.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (this.voiceRequestsDialog != null) {
            final var approve =
                    this.voiceRequestsDialog.getButton(
                            androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
            final var disapprove =
                    this.voiceRequestsDialog.getButton(
                            androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE);
            if (approve != null) {
                approve.setEnabled(!empty);
            }
            if (disapprove != null) {
                disapprove.setEnabled(!empty);
            }
        }
    }

    /** Acts on the selected voice requests and returns how many were selected. Returns 0 (and
     *  toasts) when the moderator pressed a button without selecting anyone, so the caller can
     *  keep the dialog open. */
    private int handleVoiceRequestDecision(final Conversation c, final boolean approve) {
        final var muc = c.getMucOptions();
        final var connection = c.getAccount().getXmppConnection();
        final var manager =
                connection == null ? null : connection.getManager(MultiUserChatManager.class);
        boolean changed = false;
        int selected = 0;
        // A single request renders without a checkbox (pair.first == null) and is implicitly
        // selected; otherwise act only on the checked rows.
        final boolean single = this.voiceRequestRows.size() == 1;
        for (final var pair : this.voiceRequestRows) {
            if (!single && (pair.first == null || !pair.first.isChecked())) {
                continue;
            }
            selected++;
            final var request = pair.second;
            if (approve) {
                // Submit the approval; the resulting role-change presence broadcast clears
                // the pending entry on every moderator (including us).
                if (manager != null) {
                    manager.approveVoiceRequest(c, request);
                }
            } else if (muc.removeVoiceRequest(request.nick)) {
                // Local dismiss only — no XMPP signal exists to sync denials.
                changed = true;
            }
        }
        if (selected == 0) {
            android.widget.Toast.makeText(
                            requireContext(),
                            R.string.voice_request_none_selected,
                            android.widget.Toast.LENGTH_SHORT)
                    .show();
            return 0;
        }
        if (changed) {
            final XmppConnectionService service = getXmppConnectionService();
            if (service != null) {
                service.updateConversationUi();
            }
        }
        return selected;
    }

    /** Pick a new disappearing-messages duration (24h / 7d / 90d) or turn it Off
     *  from the chat toolbar. Either party may do this; the change is signalled
     *  to the peer so both clients stay in sync. */
    private void showEphemeralDialog(final Conversation c) {
        final XmppConnectionService service = getXmppConnectionService();
        if (service == null) {
            return;
        }
        // Guard off / non-OMEMO-1:1 → nothing to verify, open directly.
        if (!featureGuardOn() || c.getMode() != Conversation.MODE_SINGLE) {
            openEphemeralDialog(c, service);
            return;
        }
        // Debounce: ignore extra taps while a query is in flight (the fetch delay
        // otherwise lets rapid taps fire several queries).
        if (mEphemeralQuerying) return;
        mEphemeralQuerying = true;
        // The chip is only shown while the timer is already active. Fetch support
        // FIRST (the recipient may have changed devices): open the duration picker
        // only if still supported; if no device supports it any more, turn it off.
        service.queryFeatureSupport(
                c.getUuid(),
                eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.FEATURE_EPHEMERAL,
                result -> {
                    mEphemeralQuerying = false;
                    if (!isAdded()) return;
                    switch (result.state) {
                        case SUPPORTED -> openEphemeralDialog(c, service);
                        case UNTRUSTED ->
                                // Device supports it but its key isn't approved —
                                // leave the current timer, just explain.
                                Toast.makeText(
                                                requireContext(),
                                                R.string.feature_untrusted_present,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case NONE -> {
                            if (c.getEphemeralTimer() > 0) {
                                applyEphemeral(c, service, 0);
                            }
                            Toast.makeText(
                                            requireContext(),
                                            R.string.feature_unsupported_ephemeral,
                                            Toast.LENGTH_SHORT)
                                    .show();
                        }
                        case FAILED ->
                                Toast.makeText(
                                                requireContext(),
                                                R.string.feature_query_failed,
                                                Toast.LENGTH_SHORT)
                                        .show();
                    }
                });
    }

    private void openEphemeralDialog(final Conversation c, final XmppConnectionService service) {
        final int[] durations = eu.siacs.conversations.utils.EphemeralMessages.DURATIONS;
        final CharSequence[] labels = new CharSequence[durations.length + 1];
        for (int i = 0; i < durations.length; i++) {
            labels[i] =
                    eu.siacs.conversations.utils.EphemeralMessages.label(
                            requireContext(), durations[i]);
        }
        labels[durations.length] = getString(R.string.ephemeral_messages_off);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ephemeral_messages_choose)
                .setItems(
                        labels,
                        (dialog, which) -> {
                            // Support was already verified before opening this
                            // picker — apply the chosen duration (or Off) directly.
                            final int seconds = which < durations.length ? durations[which] : 0;
                            applyEphemeral(c, service, seconds);
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Apply (or clear) the disappearing-messages timer and signal the peer. */
    private void applyEphemeral(
            final Conversation c, final XmppConnectionService service, final int seconds) {
        if (c.setEphemeralTimer(seconds)) {
            service.updateConversation(c);
            if (seconds > 0) {
                service.sendEphemeralImplicitNegotiation(c, seconds);
            } else {
                service.sendEphemeralIWantOut(c);
            }
            service.updateConversationUi();
            service.relayConversationUpdateToCompanion();
        }
        final var activity = getActivity();
        if (activity != null) {
            activity.invalidateOptionsMenu();
        }
    }

    // Set true when the photo/video editor returns with view-once enabled;
    // consumed by the next commitAttachments() and then reset.
    private boolean pendingViewOnce = false;
    // True while an ephemeral support query is in flight (debounces chip taps).
    private boolean mEphemeralQuerying = false;
    private int completionIndex = 0;
    private int lastCompletionLength = 0;
    private String incomplete;
    private int lastCompletionCursor;
    private boolean firstWord = false;
    private Message mPendingDownloadableMessage;

    private static ConversationFragment findConversationFragment(AppCompatActivity activity) {
        final var main = activity.getSupportFragmentManager().findFragmentById(R.id.main_fragment);
        if (main instanceof ConversationFragment conversationFragment) {
            return conversationFragment;
        }
        final var secondary =
                activity.getSupportFragmentManager().findFragmentById(R.id.secondary_fragment);
        if (secondary instanceof ConversationFragment conversationFragment) {
            return conversationFragment;
        }
        return null;
    }

    public static void startStopPending(AppCompatActivity activity) {
        ConversationFragment fragment = findConversationFragment(activity);
        if (fragment != null) {
            fragment.messageListAdapter.startStopPending();
        }
    }

    public static void downloadFile(AppCompatActivity activity, Message message) {
        ConversationFragment fragment = findConversationFragment(activity);
        if (fragment != null) {
            fragment.startDownloadable(message);
        }
    }

    /** Static view-once gate: OMEMO + a 1:1 / private non-anonymous chat (mirrors
     *  XmppConnectionService.applyViewOnce). This is the only thing decided at
     *  editor-launch time; whether the recipient actually <em>supports</em>
     *  view-once is fetched live when the toggle is tapped (Feature Guard). */
    private boolean isViewOnceAllowed() {
        return conversation != null
                && conversation.getNextEncryption() == Message.ENCRYPTION_AXOLOTL
                && conversation.isSingleOrPrivateAndNonAnonymous();
    }

    private boolean featureGuardOn() {
        final var activity = getActivity();
        return activity != null
                && new eu.siacs.conversations.AppSettings(activity).isFeatureGuardEnabled();
    }

    // Debounces the one-time voice-note Feature-Guard query (rapid taps).
    private boolean oneTimeVoiceQuerying = false;

    /** Feature-Guard flow for the locked recorder's "(1)" toggle. Mirrors the
     *  photo/video editor (ImageEditorFragment.onViewOnceTapped). Arming is
     *  immediate whenever it can be — guard off, or guard on and every recipient
     *  supports it. The recorder only has to be PAUSED first in the one case that
     *  actually interrupts capture: a group where the post-fetch result requires
     *  the compatibility dialog (at least one recipient can't display it). */
    private void handleOneTimeVoiceToggle() {
        final var v = binding.voiceRecordingView;
        // Already armed → disarm (always free).
        if (v.isOneTimeArmed()) {
            v.setOneTimeArmed(false);
            Toast.makeText(requireContext(), R.string.view_once_disabled, Toast.LENGTH_SHORT).show();
            return;
        }
        // Static gate: OMEMO + 1:1 / private non-anonymous.
        if (!isViewOnceAllowed()) {
            Toast.makeText(requireContext(), R.string.view_once_requires_omemo, Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        // Guard off → arm with the "not guaranteed" warning right away. No query,
        // and no pause requirement.
        if (!featureGuardOn()) {
            v.setOneTimeArmed(true);
            Toast.makeText(requireContext(), R.string.view_once_warning, Toast.LENGTH_LONG).show();
            return;
        }
        // Guard on → live query. The query runs fine mid-recording; only the
        // compatibility dialog (shown when a recipient can't display it) would
        // interrupt capture, so the pause requirement is gated to just that
        // branch below.
        if (oneTimeVoiceQuerying) return;
        final XmppConnectionService service = getXmppConnectionService();
        if (service == null || conversation == null) return;
        final boolean isGroup = conversation.getMode() == Conversation.MODE_MULTI;
        oneTimeVoiceQuerying = true;
        final String uuid = conversation.getUuid();
        final Runnable cancelCompatibilityToast =
                eu.siacs.conversations.ui.util.CompatibilityToast.showAfterDelay(requireContext());
        service.queryFeatureSupport(
                uuid,
                eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.FEATURE_VIEW_ONCE_MEDIA,
                result -> {
                    cancelCompatibilityToast.run();
                    oneTimeVoiceQuerying = false;
                    if (!isAdded()) return;
                    switch (result.state) {
                        case SUPPORTED -> {
                            final java.util.List<String> missing =
                                    service.groupMemberNames(uuid, result.unsupported);
                            if (missing.isEmpty()) {
                                armOneTimeVoice();
                            } else {
                                // At least one recipient can't display a one-time
                                // note → we must show the compatibility dialog,
                                // which would interrupt an active group recording.
                                // Require a pause first (no MediaRecorder.pause()
                                // before API 24 → fall through and show inline).
                                if (isGroup
                                        && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                                        && v.getCurrentState()
                                                != eu.siacs.conversations.ui.widget
                                                        .VoiceRecordingView.State.PAUSED) {
                                    Toast.makeText(
                                                    requireContext(),
                                                    R.string.one_time_voice_pause_to_enable,
                                                    Toast.LENGTH_LONG)
                                            .show();
                                    return;
                                }
                                final java.util.List<String> ok =
                                        service.groupMemberNames(uuid, result.supported);
                                final androidx.appcompat.app.AlertDialog compatDialog =
                                        new com.google.android.material.dialog
                                                        .MaterialAlertDialogBuilder(requireContext())
                                        .setTitle(R.string.feature_compatibility_title)
                                        .setMessage(
                                                eu.siacs.conversations.utils.UIHelper
                                                        .compatibilityList(
                                                                requireContext(), ok, missing))
                                        .setPositiveButton(
                                                R.string.proceed, (d, w) -> armOneTimeVoice())
                                        .setNegativeButton(R.string.cancel, null)
                                        .create();
                                focusPositiveOnShow(compatDialog);
                                compatDialog.show();
                            }
                        }
                        case UNTRUSTED ->
                                Toast.makeText(
                                                requireContext(),
                                                R.string.feature_untrusted_present,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case NONE ->
                                Toast.makeText(
                                                requireContext(),
                                                isGroup
                                                        ? R.string.feature_group_none
                                                        : R.string.feature_unsupported_view_once,
                                                Toast.LENGTH_SHORT)
                                        .show();
                        case FAILED ->
                                Toast.makeText(
                                                requireContext(),
                                                R.string.feature_query_failed,
                                                Toast.LENGTH_SHORT)
                                        .show();
                    }
                });
    }

    private void armOneTimeVoice() {
        binding.voiceRecordingView.setOneTimeArmed(true);
        Toast.makeText(requireContext(), R.string.view_once_enabled, Toast.LENGTH_SHORT).show();
    }

    private eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager featureGuard(
            final Conversation c) {
        if (c == null) return null;
        final var connection = c.getAccount().getXmppConnection();
        return connection == null
                ? null
                : connection.getManager(
                        eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class);
    }

    /** Block {@code feature} for a 1:1 recipient unless one of its devices is
     *  confirmed to support it. "Confirmed" = a cached/fetched supporting row.
     *  Not confirmed → blocked when we're CERTAIN: the node was fetched
     *  (known-empty) OR we're offline and can't verify. Online-but-still-fetching
     *  stays optimistic (prefetch resolves it; the send path backstops). */
    private boolean featureGuardBlocks1on1(final Conversation c, final String feature) {
        final var manager = featureGuard(c);
        if (manager == null) return false;
        final eu.siacs.conversations.xmpp.Jid contact = c.getAddress().asBareJid();
        if (manager.anySupports(contact, feature)) return false; // confirmed supporting
        final boolean certain =
                manager.isKnown(contact) || !c.getAccount().isOnlineAndConnected();
        return certain;
    }

    private void prefetchFeatureGuard(final Conversation c) {
        if (c == null || !featureGuardOn()) return;
        final var manager = featureGuard(c);
        if (manager == null) return;
        if (c.getMode() == Conversation.MODE_SINGLE) {
            manager.prefetch(c.getAddress().asBareJid());
        } else if (c.isPrivateAndNonAnonymous()) {
            for (final var user : c.getMucOptions().getUsers()) {
                final var real = user.getRealJid();
                if (real != null) {
                    manager.prefetch(real.asBareJid());
                }
            }
        }
    }

    public static void registerPendingMessage(AppCompatActivity activity, Message message) {
        ConversationFragment fragment = findConversationFragment(activity);
        if (fragment != null) {
            fragment.pendingMessage.push(message);
        }
    }

    public static void openPendingMessage(AppCompatActivity activity) {
        ConversationFragment fragment = findConversationFragment(activity);
        if (fragment != null) {
            Message message = fragment.pendingMessage.pop();
            if (message != null) {
                fragment.messageListAdapter.openDownloadable(message);
            }
        }
    }

    public static Conversation getConversation(FragmentActivity activity) {
        return getConversation(activity, R.id.secondary_fragment);
    }

    private static Conversation getConversation(FragmentActivity activity, @IdRes int res) {
        final Fragment fragment = activity.getSupportFragmentManager().findFragmentById(res);
        if (fragment instanceof ConversationFragment conversationFragment) {
            return conversationFragment.getConversation();
        } else {
            return null;
        }
    }

    public static ConversationFragment get(AppCompatActivity activity) {
        final var fragmentManager = activity.getSupportFragmentManager();
        final var main = fragmentManager.findFragmentById(R.id.main_fragment);
        if (main instanceof ConversationFragment conversationFragment) {
            return conversationFragment;
        }
        final var secondary = fragmentManager.findFragmentById(R.id.secondary_fragment);
        if (secondary instanceof ConversationFragment conversationFragment) {
            return conversationFragment;
        }
        return null;
    }

    public static Conversation getConversationReliable(AppCompatActivity activity) {
        final Conversation conversation = getConversation(activity, R.id.secondary_fragment);
        if (conversation != null) {
            return conversation;
        }
        return getConversation(activity, R.id.main_fragment);
    }

    private static boolean scrolledToBottom(AbsListView listView) {
        final int count = listView.getCount();
        if (count == 0) {
            return true;
        } else if (listView.getLastVisiblePosition() == count - 1) {
            final View lastChild = listView.getChildAt(listView.getChildCount() - 1);
            return lastChild != null && lastChild.getBottom() <= listView.getHeight();
        } else {
            return false;
        }
    }

    private void toggleScrollDownButton() {
        toggleScrollDownButton(binding.messagesView);
    }

    /**
     * Floating date header: show the day of the topmost visible message,
     * centered under the toolbar, once the user has scrolled up past today.
     * Hidden while viewing today's messages. The label tracks scrolling and is
     * also refreshed after jumps (scrollToMessage) so a quote/search jump lands
     * on the correct date.
     */
    private void updateDateHeaderPill() {
        if (binding == null) return;
        final android.content.Context ctx = getContext();
        if (ctx == null) {
            binding.dateHeaderPill.setVisibility(View.GONE);
            return;
        }
        final var list = binding.messagesView;
        final var pill = binding.dateHeaderPill;

        // Sticky section header. The pill's date is the "stuck" separator — the
        // last one that has scrolled up to/past the pill line; its section
        // fills the top of the view. Driving the date off the stuck separator
        // (rather than the topmost message) makes the date flip exactly when a
        // separator crosses the line, so the outgoing pill is pushed up and out
        // instead of snapping back onto the incoming "Today" separator. The
        // first separator still below the line provides the push.
        final float density = getResources().getDisplayMetrics().density;
        final int restTop = (int) (8 * density);
        final int measuredH = pill.getHeight();
        final int pillH = measuredH > 0 ? measuredH : (int) (28 * density);
        final int gap = (int) (4 * density);
        final int first = list.getFirstVisiblePosition();
        final int childCount = list.getChildCount();

        // The pill's date is the date of the item crossing the pill line (the
        // first visible row whose bottom is below the line). Reading it from the
        // visible line-item — not from a separator view — is robust to ListView
        // recycling the off-screen separator away (which made the pill vanish
        // mid-section), and it still flips exactly at a boundary (when the
        // incoming separator becomes the line-item), so the swap stays snap-free.
        Message lineMessage = null;
        int lineMessageTop = 0;
        int pushAmount = 0;
        for (int i = 0; i < childCount; i++) {
            final View child = list.getChildAt(i);
            if (child == null) continue;
            final int pos = first + i;
            final Message m;
            synchronized (this.messageList) {
                if (pos < 0 || pos >= messageList.size()) continue;
                m = messageList.get(pos);
            }
            if (lineMessage == null && child.getBottom() > restTop) {
                // Status rows other than the date separator (read markers like
                // "X has read up to this point", the local-time notice) carry no
                // real timestamp — using one makes the pill read "January 1,
                // 1970". Skip them so the pill follows the surrounding dated
                // content. Date separators are status rows too but DO carry
                // their section's date, so they're allowed.
                final boolean datedRow =
                        m.getType() != Message.TYPE_STATUS
                                || MessageAdapter.BODY_DATE_SEPARATOR.equals(m.getBody());
                if (datedRow) {
                    lineMessage = m;
                    lineMessageTop = child.getTop();
                }
            }
            if (MessageAdapter.BODY_DATE_SEPARATOR.equals(m.getBody())) {
                final int childTop = child.getTop();
                if (childTop > restTop
                        && pushAmount == 0
                        && childTop < restTop + pillH + gap) {
                    // First separator still below the line pushes the outgoing
                    // pill up and out.
                    pushAmount = restTop + pillH + gap - childTop;
                }
            }
        }

        final CharSequence label = lineMessage == null
                ? null
                : MessageAdapter.getDateLabel(ctx, lineMessage.getTimeSent());
        // If the line item is itself a date separator that's fully visible below
        // the pill line (not "stuck" under it), the inline separator IS the
        // header — showing the pill too would duplicate it (the doubled pill at
        // the very top of the chat). Suppress the pill in that case.
        final boolean lineIsVisibleSeparator =
                lineMessage != null
                        && MessageAdapter.BODY_DATE_SEPARATOR.equals(lineMessage.getBody())
                        && lineMessageTop > restTop;
        final boolean showPill =
                label != null
                        && !ctx.getString(R.string.today).contentEquals(label)
                        && !lineIsVisibleSeparator;

        // Hide only the separator(s) merged into a visible pill; otherwise (very
        // top, or at/within today) leave them as inline headers.
        for (int i = 0; i < childCount; i++) {
            final View child = list.getChildAt(i);
            if (child == null) continue;
            final int pos = first + i;
            final Message m;
            synchronized (this.messageList) {
                if (pos < 0 || pos >= messageList.size()) continue;
                m = messageList.get(pos);
            }
            if (!MessageAdapter.BODY_DATE_SEPARATOR.equals(m.getBody())) continue;
            final boolean merged = showPill && child.getTop() <= restTop;
            child.setVisibility(merged ? View.INVISIBLE : View.VISIBLE);
        }

        if (!showPill) {
            pill.setTranslationY(0f);
            pill.setVisibility(View.GONE);
            return;
        }
        pill.setText(label);
        pill.setTranslationY(-pushAmount);
        pill.setVisibility(View.VISIBLE);
    }

    private void toggleScrollDownButton(AbsListView listView) {
        if (conversation == null) {
            return;
        }
        if (scrolledToBottom(listView)) {
            lastMessageUuid = null;
            hideUnreadMessagesCount();
        } else {
            binding.scrollToBottomButton.setEnabled(true);
            binding.scrollToBottomButton.show();
            if (lastMessageUuid == null) {
                lastMessageUuid = conversation.getLatestMessage().getUuid();
            }
            // setUnreadCount, not just visibility: this method runs on every
            // scroll AND on each new message, so setting the number here keeps
            // the badge live as messages arrive while scrolled up. Previously
            // only setScrollPosition() set the count, so an arriving message
            // flipped the badge visible but left a stale (or unset) number.
            final int count =
                    conversation.getReceivedMessagesCountSinceUuid(lastMessageUuid);
            if (count > 0) {
                binding.unreadCountCustomView.setUnreadCount(count);
                binding.unreadCountCustomView.setVisibility(View.VISIBLE);
            } else {
                binding.unreadCountCustomView.setVisibility(View.GONE);
            }
        }
    }

    private int getIndexOf(String uuid, List<Message> messages) {
        if (uuid == null) {
            return messages.size() - 1;
        }
        for (int i = 0; i < messages.size(); ++i) {
            if (uuid.equals(messages.get(i).getUuid())) {
                return i;
            }
        }
        return -1;
    }

    private ScrollState getScrollPosition() {
        final ListView listView = this.binding == null ? null : this.binding.messagesView;
        if (listView == null
                || listView.getCount() == 0
                || listView.getLastVisiblePosition() == listView.getCount() - 1) {
            return null;
        } else {
            final int pos = listView.getFirstVisiblePosition();
            final View view = listView.getChildAt(0);
            if (view == null) {
                return null;
            } else {
                return new ScrollState(pos, view.getTop());
            }
        }
    }

    private void setScrollPosition(ScrollState scrollPosition, String lastMessageUuid) {
        if (scrollPosition != null) {

            this.lastMessageUuid = lastMessageUuid;
            if (lastMessageUuid != null) {
                binding.unreadCountCustomView.setUnreadCount(
                        conversation.getReceivedMessagesCountSinceUuid(lastMessageUuid));
            }
            // TODO maybe this needs a 'post'
            this.binding.messagesView.setSelectionFromTop(
                    scrollPosition.position, scrollPosition.offset);
            toggleScrollDownButton();
        }
    }

    private void attachLocationToConversation(final Conversation conversation, final Uri uri) {
        if (conversation == null) {
            return;
        }
        // Added asynchronously like other attachments — scroll to bottom on the
        // refresh that brings it in (honours the "scroll to bottom" preference).
        if (wantsScrollToBottomOnSend()) {
            scrollToBottomOnNextUpdate = true;
        }
        final var future =
                requireXmppActivity()
                        .xmppConnectionService
                        .attachLocationToConversation(conversation, uri);
        // TODO add callback to potentially show PGP errors
    }

    private void attachFileToConversation(
            final Conversation conversation, final Uri uri, final String type) {
        if (conversation == null) {
            return;
        }
        // The attachment/voice-note message is created asynchronously, so it isn't
        // in the list to scroll to yet. Capture the scroll intent now (same as a
        // text send) and let the next refresh() that brings the message in do it.
        if (wantsScrollToBottomOnSend()) {
            scrollToBottomOnNextUpdate = true;
        }
        final Toast prepareFileToast =
                Toast.makeText(getActivity(), getText(R.string.preparing_file), Toast.LENGTH_LONG);
        prepareFileToast.show();
        requireXmppActivity().delegateUriPermissionsToService(uri);
        final var future =
                requireXmppActivity()
                        .xmppConnectionService
                        .attachFileToConversation(conversation, uri, type, pendingViewOnce);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Void result) {
                        prepareFileToast.cancel();
                    }

                    @Override
                    public void onFailure(@NonNull final Throwable t) {
                        Log.d(Config.LOGTAG, "could not attach file", t);
                        prepareFileToast.cancel();
                        displayToastForException(t);
                    }
                },
                ContextCompat.getMainExecutor(requireContext()));
    }

    public void attachEditorContentToConversation(Uri uri) {
        mediaPreviewAdapter.addMediaPreviews(
                Attachment.of(getActivity(), uri, Attachment.Type.FILE));
        toggleInputMethod();
    }

    private void attachImageToConversation(
            final Conversation conversation, final Uri uri, final String type) {
        if (conversation == null) {
            return;
        }
        final Toast prepareFileToast =
                Toast.makeText(getActivity(), getText(R.string.preparing_image), Toast.LENGTH_LONG);
        prepareFileToast.show();
        requireXmppActivity().delegateUriPermissionsToService(uri);
        final var future =
                requireXmppActivity()
                        .xmppConnectionService
                        .attachImageToConversation(conversation, uri, type, pendingViewOnce);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Void result) {
                        Log.d(Config.LOGTAG, "attachImageToConversation.onSuccess");
                        prepareFileToast.cancel();
                    }

                    @Override
                    public void onFailure(final @NonNull Throwable t) {
                        Log.d(Config.LOGTAG, "could not attach image", t);
                        prepareFileToast.cancel();
                        displayToastForException(t);
                    }
                },
                ContextCompat.getMainExecutor(requireContext()));
    }

    private void displayToastForException(final Throwable t) {
        if (t instanceof FileBackend.FileCopyException e) {
            Toast.makeText(requireContext(), e.getResId(), Toast.LENGTH_LONG).show();
        } else {
            final String message = t.getMessage();
            if (Strings.isNullOrEmpty(message)) {
                return;
            }
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
        }
    }

    private void sendMessage() {
        if (binding.emojiPicker.getVisibility() == View.VISIBLE) {
            closeEmojiPicker();
        }
        if (mediaPreviewAdapter.hasAttachments()) {
            commitAttachments();
            return;
        }
        final Editable text = this.binding.textinput.getText();
        final String inputText = text == null ? "" : text.toString();
        final Conversation conversation = this.conversation;
        // Whitespace / newline-only input counts as empty — nothing to send.
        if (inputText.trim().isEmpty() || conversation == null) {
            return;
        }
        // XEP-0308 Last Message Correction may only target our most recent
        // message. If we (or another device on this account) sent anything after
        // the edit began — e.g. a photo shared from the gallery — the message
        // being edited is no longer last, so applying the correction would
        // rewrite the wrong message. Refuse it and show an in-chat notice
        // instead of silently corrupting history. (A never-delivered
        // SEND_FAILED message is a resend, not a correction, so it's exempt.)
        final Message correctingGuard = conversation.getCorrectingMessage();
        if (correctingGuard != null
                && correctingGuard.getStatus() != Message.STATUS_SEND_FAILED
                && !correctingGuard.isLastOwnMessage()) {
            Toast.makeText(
                            requireContext(),
                            R.string.correction_not_last_message,
                            Toast.LENGTH_SHORT)
                    .show();
            discardCorrectionAndClear();
            return;
        }
        // If we're sending while parked at a search-jump window, rejoin the
        // live tail first so the outgoing message lands in the visible thread.
        rejoinIfWindowed();
        binding.emojiPicker.recordEmojiUsage(inputText);
        final String body;
        if (pendingQuoteText != null) {
            final String formattedQuote = formatQuotePrefix(pendingQuoteText);
            body = formattedQuote + "\n" + inputText;
        } else {
            body = inputText;
        }
        if (trustKeysIfNeeded(conversation, REQUEST_TRUST_KEYS_TEXT)) {
            return;
        }
        // Clear quote only after trust check passes — if trust dialog
        // interrupts, the quote is preserved for the retry
        if (pendingQuoteText != null) {
            clearQuotePreview();
        }
        final Message correcting = conversation.getCorrectingMessage();
        if (correcting != null && correcting.getStatus() == Message.STATUS_SEND_FAILED) {
            // Editing a message that never reached the server: there's nothing
            // to correct, so resend the existing bubble in place with the new
            // text instead of issuing an XEP-0308 edit. This avoids the "edited"
            // tag (a never-delivered message has no prior version) and the
            // duplicate / leftover failed bubble on the web companion.
            correcting.setBody(body);
            attachPreviewToOutgoing(correcting, body);
            requireXmppActivity().xmppConnectionService.resendFailedMessages(correcting, false);
            // resendFailedMessages only relays a status change; push the new
            // body too so the companion updates its existing bubble in place.
            requireXmppActivity().xmppConnectionService.updateMessage(correcting, true);
            messageSent();
            clearComposePreview();
            return;
        }
        final Message message;
        if (correcting == null) {
            message = new Message(conversation, body, conversation.getNextEncryption());
            Message.configurePrivateMessage(message);
        } else {
            message = correcting;
            message.setBody(body);
            message.putEdited(message.getUuid(), message.getServerMsgId());
            message.setUuid(UUID.randomUUID().toString());
        }
        // Attach the compose-time URL preview to the outgoing message if one is
        // still showing for a URL that's still in the body.
        attachPreviewToOutgoing(message, body);
        if (conversation.getNextEncryption() == Message.ENCRYPTION_PGP) {
            sendPgpMessage(message);
        } else {
            sendMessage(message);
        }
        clearComposePreview();
    }

    private void attachPreviewToOutgoing(final Message message, final String body) {
        // Encrypted: only attach if the user has opted in. The master gate is
        // enforced separately by the service (no compose card → no pending).
        if (message.getEncryption() != Message.ENCRYPTION_NONE
                && (urlPreviewService == null || !urlPreviewService.isAllowedForEncryptedChats())) {
            return;
        }
        final boolean stillInBody =
                urlPreviewPending != null
                        && urlPreviewCurrentUrl != null
                        && body != null
                        && body.contains(urlPreviewCurrentUrl);
        if (stillInBody) {
            message.setUrlPreview(urlPreviewPending);
        } else {
            // Edit removed the URL or its preview is no longer applicable —
            // clear so a stale card doesn't persist on the receiver after
            // correction.
            message.setUrlPreview(null);
        }
    }

    private void scheduleUrlPreviewDebounce() {
        if (binding == null) return;
        if (urlPreviewDebounceTask != null) {
            urlPreviewDebounce.removeCallbacks(urlPreviewDebounceTask);
        }
        urlPreviewDebounceTask = this::evaluateUrlPreview;
        urlPreviewDebounce.postDelayed(urlPreviewDebounceTask, 500L);
    }

    private void evaluateUrlPreview() {
        if (binding == null || conversation == null) return;
        // The debounce can fire after the fragment is detached (chat
        // switch / activity teardown). requireContext() would throw
        // IllegalStateException — bail out cleanly instead.
        if (!isAdded()) return;
        if (urlPreviewService == null) {
            urlPreviewService = new UrlPreviewService(requireContext());
        }
        if (!urlPreviewService.isEnabled()) {
            clearComposePreview();
            return;
        }
        // While the user is composing a reply (quote-preview banner up),
        // never fetch / show a URL preview — quoted messages don't get
        // previews on either side.
        if (pendingQuoteText != null && !pendingQuoteText.isEmpty()) {
            clearComposePreview();
            return;
        }
        // Encrypted chats only get the compose card if the user has opted in
        // to attaching previews as clear-text on encrypted messages.
        if (conversation.getNextEncryption() != Message.ENCRYPTION_NONE
                && !urlPreviewService.isAllowedForEncryptedChats()) {
            clearComposePreview();
            return;
        }
        final var editable = binding.textinput.getText();
        final String text = editable == null ? "" : editable.toString();
        // Drop any dismissed URL that is no longer in the body — if the user
        // edits the URL away and types it back, we want a fresh preview again
        // instead of permanently suppressing it for this composing session.
        if (!urlPreviewDismissed.isEmpty()) {
            urlPreviewDismissed.removeIf(u -> u != null && !text.contains(u));
        }
        final String latestUrl = pickLatestSafeUrl(text);
        if (latestUrl == null) {
            clearComposePreview();
            return;
        }
        if (urlPreviewDismissed.contains(latestUrl)) {
            clearComposePreview();
            return;
        }
        if (latestUrl.equals(urlPreviewCurrentUrl) && urlPreviewPending != null) return;
        if (latestUrl.equals(urlPreviewInFlightUrl)) return;
        urlPreviewInFlightUrl = latestUrl;
        // Mark the current URL right away so the dismiss × works while the
        // fetch is in flight; clear any prior preview content.
        urlPreviewCurrentUrl = latestUrl;
        urlPreviewPending = null;
        renderComposePreviewLoading(latestUrl);
        urlPreviewService.fetch(
                latestUrl,
                preview -> {
                    if (binding == null) return;
                    binding.getRoot()
                            .post(
                                    () -> {
                                        if (binding == null) return;
                                        if (!latestUrl.equals(urlPreviewInFlightUrl)) return;
                                        urlPreviewInFlightUrl = null;
                                        // Verify the URL is still in the body and not dismissed.
                                        final var current =
                                                binding.textinput.getText();
                                        final String body =
                                                current == null ? "" : current.toString();
                                        if (!body.contains(latestUrl)
                                                || urlPreviewDismissed.contains(latestUrl)) {
                                            clearComposePreview();
                                            return;
                                        }
                                        if (preview == null) {
                                            // Fetch returned nothing parseable
                                            // — keep the card visible with the
                                            // URL host so the user isn't
                                            // surprised by it disappearing
                                            // mid-edit.
                                            urlPreviewPending = null;
                                            renderComposePreviewMinimal(latestUrl);
                                            return;
                                        }
                                        urlPreviewPending = preview;
                                        renderComposePreview(preview);
                                    });
                });
    }

    private void renderComposePreviewLoading(final String url) {
        if (binding == null) return;
        binding.urlPreviewCompose.setVisibility(View.VISIBLE);
        binding.urlPreviewComposeImage.setVisibility(View.GONE);
        binding.urlPreviewComposeImage.setImageBitmap(null);
        binding.urlPreviewComposeTitle.setText(R.string.url_preview_loading);
        // Site row shows the URL host so the user can verify which link is
        // being previewed even before the fetch completes.
        binding.urlPreviewComposeSite.setText(hostOfUrl(url));
        binding.urlPreviewComposeSite.setVisibility(View.VISIBLE);
        binding.urlPreviewComposeDescription.setVisibility(View.GONE);
    }

    private void renderComposePreviewMinimal(final String url) {
        if (binding == null) return;
        binding.urlPreviewCompose.setVisibility(View.VISIBLE);
        binding.urlPreviewComposeImage.setVisibility(View.GONE);
        binding.urlPreviewComposeImage.setImageBitmap(null);
        binding.urlPreviewComposeTitle.setText(hostOfUrl(url));
        binding.urlPreviewComposeSite.setText(R.string.url_preview_unavailable);
        binding.urlPreviewComposeSite.setVisibility(View.VISIBLE);
        binding.urlPreviewComposeDescription.setVisibility(View.GONE);
    }

    private static String hostOfUrl(final String url) {
        if (com.google.common.base.Strings.isNullOrEmpty(url)) return "";
        try {
            final String host = android.net.Uri.parse(url).getHost();
            if (!com.google.common.base.Strings.isNullOrEmpty(host)) return host;
        } catch (final Exception ignored) {
        }
        return url;
    }

    private String pickLatestSafeUrl(final String text) {
        // Pick the FIRST http(s) URL in the body — once that URL has a
        // preview attached, additional URLs typed later stay plain text.
        // The preview only changes if the user edits the leading URL out,
        // promoting the next URL to the "first" position.
        if (text == null || text.isEmpty()) return null;
        final List<MiniUri> links = Linkify.getLinks(text);
        for (final MiniUri link : links) {
            final String url = link.getRaw();
            if (url == null) continue;
            final String lower = url.toLowerCase(Locale.ROOT);
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                return url;
            }
        }
        return null;
    }

    private void renderComposePreview(final UrlPreview preview) {
        if (binding == null) return;
        binding.urlPreviewCompose.setVisibility(View.VISIBLE);
        if (preview.hasImage()) {
            try {
                final int comma = preview.getImageDataUri().indexOf(',');
                if (comma > 0) {
                    final byte[] bytes =
                            android.util.Base64.decode(
                                    preview.getImageDataUri().substring(comma + 1),
                                    android.util.Base64.DEFAULT);
                    final var bm =
                            android.graphics.BitmapFactory.decodeByteArray(
                                    bytes, 0, bytes.length);
                    if (bm != null) {
                        binding.urlPreviewComposeImage.setImageBitmap(bm);
                        binding.urlPreviewComposeImage.setVisibility(View.VISIBLE);
                    } else {
                        binding.urlPreviewComposeImage.setVisibility(View.GONE);
                    }
                } else {
                    binding.urlPreviewComposeImage.setVisibility(View.GONE);
                }
            } catch (final Exception e) {
                binding.urlPreviewComposeImage.setVisibility(View.GONE);
            }
        } else {
            binding.urlPreviewComposeImage.setVisibility(View.GONE);
        }
        // Site row: URL host (e.g., en.wikipedia.org), falling back to OG
        // site name. Always shown so the user knows where the link points.
        String host = null;
        try {
            host = android.net.Uri.parse(preview.getUrl()).getHost();
        } catch (final Exception ignored) {
        }
        final String siteText =
                !com.google.common.base.Strings.isNullOrEmpty(host)
                        ? host
                        : (com.google.common.base.Strings.isNullOrEmpty(preview.getSiteName())
                                ? preview.getUrl()
                                : preview.getSiteName());
        binding.urlPreviewComposeSite.setText(siteText);
        binding.urlPreviewComposeSite.setVisibility(View.VISIBLE);

        // Title: fall back to host so the row is never empty.
        if (com.google.common.base.Strings.isNullOrEmpty(preview.getTitle())) {
            binding.urlPreviewComposeTitle.setText(siteText);
        } else {
            binding.urlPreviewComposeTitle.setText(preview.getTitle());
        }
        // Description hidden in this compact compose layout — the bubble card
        // shows it. (Kept in the binding tree for future variants.)
        binding.urlPreviewComposeDescription.setVisibility(View.GONE);
    }

    private void clearComposePreview() {
        urlPreviewCurrentUrl = null;
        urlPreviewPending = null;
        urlPreviewInFlightUrl = null;
        if (binding != null) {
            binding.urlPreviewCompose.setVisibility(View.GONE);
            binding.urlPreviewComposeImage.setImageBitmap(null);
        }
    }

    private void resetUrlPreviewState() {
        if (urlPreviewDebounceTask != null) {
            urlPreviewDebounce.removeCallbacks(urlPreviewDebounceTask);
            urlPreviewDebounceTask = null;
        }
        urlPreviewDismissed.clear();
        clearComposePreview();
    }

    private boolean trustKeysIfNeeded(final Conversation conversation, final int requestCode) {
        return conversation.getNextEncryption() == Message.ENCRYPTION_AXOLOTL
                && trustKeysIfNeeded(requestCode);
    }

    // A direct send (ping / voice note / location picker) waiting for the OMEMO
    // trust dialog to resolve, then replayed in onActivityResult.
    private Runnable pendingTrustedSend;
    // True while a recorded voice note is waiting on the OMEMO trust dialog. We do
    // NOT finalize it — navigating to the dialog suspends it to a paused draft
    // (onStop → suspendForNavigation), restored playable on return. On approval
    // it's finalized + sent; a cancel leaves the paused draft to replay / retry.
    private boolean pendingVoiceNoteTrustSend;
    // Set when keys were accepted while the note was still parked (recorder not
    // restored yet) — finalize + send once maybeRestoreSuspendedVoiceNote brings
    // it back.
    private boolean sendVoiceNoteAfterRestore;

    /**
     * Run a direct send through the same OMEMO trust gate text/attachments use:
     * if keys still need fetching/deciding, show the trust dialog (and its
     * "Fetching keys…" toast) first and replay {@code send} once it resolves;
     * otherwise send immediately. Returns true when the send was DEFERRED (trust
     * dialog shown), false when it ran immediately. Without this, these paths
     * went straight to the
     * service and silently skipped the trust prompt in an OMEMO chat (group or
     * 1:1). No-op gate for non-OMEMO chats — {@code send} just runs.
     */
    private boolean sendThroughTrustGate(final Runnable send) {
        if (conversation != null
                && trustKeysIfNeeded(conversation, REQUEST_TRUST_KEYS_DIRECT_SEND)) {
            pendingTrustedSend = send;
            return true;
        }
        send.run();
        return false;
    }

    /** Send the recorded voice note. If the contact's OMEMO keys still need
     *  deciding, do NOT finalize/dismiss the recorder — show the trust dialog and
     *  keep the note: navigating to the dialog suspends it to a PAUSED, playable
     *  draft (onStop → suspendForNavigation), restored on return. On approval it's
     *  finalized + sent (see REQUEST_TRUST_KEYS_DIRECT_SEND); a cancel leaves the
     *  paused draft so it can be replayed / retried. */
    private void sendVoiceNote() {
        if (binding == null) {
            return;
        }
        if (conversation != null
                && trustKeysIfNeeded(conversation, REQUEST_TRUST_KEYS_DIRECT_SEND)) {
            // Trust dialog shown → keep the note as a paused draft; don't finalize.
            pendingVoiceNoteTrustSend = true;
            return;
        }
        binding.voiceRecordingView.stopRecording(true); // keys ok → finalize + send
    }

    protected boolean trustKeysIfNeeded(final int requestCode) {
        final var axolotlService = conversation.getAccount().getAxolotlService();
        final var targets = axolotlService.getCryptoTargets(conversation);
        // BTBV-aware: if Blind Trust Before Verification is enabled, treat
        // every still-undecided key (own + each target) as if it were just
        // seen for the first time with BTBV on, i.e. promote it to TRUSTED.
        // Lets the user flip BTBV back on and skip the manual dialog for
        // already-known fingerprints they haven't decided on yet.
        axolotlService.blindTrustUndecidedIfEnabled(targets);
        boolean hasUnaccepted = !conversation.getAcceptedCryptoTargets().containsAll(targets);
        // TODO basically all of those are hitting the database. This should be async
        boolean hasUndecidedOwn =
                !axolotlService
                        .getKeysWithTrust(FingerprintStatus.createActiveUndecided())
                        .isEmpty();
        boolean hasUndecidedContacts =
                !axolotlService
                        .getKeysWithTrust(FingerprintStatus.createActiveUndecided(), targets)
                        .isEmpty();
        boolean hasPendingKeys = !axolotlService.findDevicesWithoutSession(conversation).isEmpty();
        boolean hasNoTrustedKeys = axolotlService.anyTargetHasNoTrustedKeys(targets);
        boolean downloadInProgress = axolotlService.hasPendingKeyFetches(targets);
        if (hasUndecidedOwn
                || hasUndecidedContacts
                || hasPendingKeys
                || hasNoTrustedKeys
                || hasUnaccepted
                || downloadInProgress) {
            axolotlService.createSessionsIfNeeded(conversation);
            final Intent intent = new Intent(requireActivity(), TrustKeysActivity.class);
            intent.putExtra(
                    "contacts",
                    Collections2.transform(targets, Jid::toString).toArray(new String[0]));
            intent.putExtra(
                    EXTRA_ACCOUNT, conversation.getAccount().getJid().asBareJid().toString());
            intent.putExtra("conversation", conversation.getUuid());
            startActivityForResult(intent, requestCode);
            return true;
        } else {
            return false;
        }
    }

    public void updateChatMsgHint() {
        final boolean multi = conversation.getMode() == Conversation.MODE_MULTI;
        // Keep the "Back ends edit mode" handler in sync with correction state,
        // covering all enter/exit paths (incl. the Cancel button).
        correctionBackCallback.setEnabled(conversation.getCorrectingMessage() != null);
        if (conversation.getCorrectingMessage() != null) {
            this.binding.textInputHint.setVisibility(View.GONE);
            this.binding.textinput.setHint(R.string.send_corrected_message);
        } else if (multi && conversation.getNextCounterpart() != null) {
            this.binding.textinput.setHint(R.string.send_unencrypted_message);
            this.binding.textInputHint.setVisibility(View.VISIBLE);
            this.binding.textInputHint.setText(
                    getString(
                            R.string.send_private_message_to,
                            conversation.getNextCounterpart().getResource()));
        } else if (multi && !conversation.getMucOptions().participating()) {
            this.binding.textInputHint.setVisibility(View.GONE);
            this.binding.textinput.setHint(R.string.you_are_not_participating);
        } else {
            this.binding.textInputHint.setVisibility(View.GONE);
            this.binding.textinput.setHint(UIHelper.getMessageHint(requireContext(), conversation));
            requireActivity().invalidateOptionsMenu();
        }
    }

    /**
     * True when the open chat is a group the user cannot participate in (a visitor in a moderated
     * room). Such a user may only read, copy and forward — every send/compose/edit affordance is
     * gated off.
     */
    private boolean cannotParticipate() {
        final Conversation c = this.conversation;
        return c != null
                && c.getMode() == Conversation.MODE_MULTI
                && !c.getMucOptions().participating();
    }

    /**
     * When the user cannot participate, hide the message actions that require participating
     * (reply, react, edit, delete, moderate). Read-only/export actions — Copy, Forward, Share,
     * Open with, etc. — stay available.
     */
    private void restrictContextMenuIfNotParticipating(final Menu menu) {
        if (!cannotParticipate()) {
            return;
        }
        final int[] participationOnly = {
            R.id.quote_message,
            R.id.action_add_reaction,
            R.id.correct_message,
            R.id.delete_for_me,
            R.id.delete_message,
            R.id.moderation,
        };
        for (final int id : participationOnly) {
            final MenuItem item = menu.findItem(id);
            if (item != null) {
                item.setVisible(false);
            }
        }
    }

    public void setupIme() {
        this.binding.textinput.refreshIme();
    }

    private void handleActivityResult(ActivityResult activityResult) {
        if (activityResult.resultCode == AppCompatActivity.RESULT_OK) {
            handlePositiveActivityResult(activityResult.requestCode, activityResult.data);
        } else {
            handleNegativeActivityResult(activityResult.requestCode, activityResult.data);
        }
    }

    private void handlePositiveActivityResult(final int requestCode, final Intent data) {
        switch (requestCode) {
            case REQUEST_FORWARD_MESSAGE:
                // The message was forwarded — drop the keyboard highlight.
                clearNavHighlight();
                break;
            case REQUEST_TRUST_KEYS_TEXT:
                sendMessage();
                break;
            case REQUEST_TRUST_KEYS_ATTACHMENTS:
                commitAttachments();
                break;
            case REQUEST_TRUST_KEYS_DIRECT_SEND:
                if (pendingVoiceNoteTrustSend) {
                    pendingVoiceNoteTrustSend = false;
                    // Keys accepted → finalize + send the note we kept across the
                    // dialog. If the recorder is already restored from its paused
                    // draft, send now; otherwise maybeRestoreSuspendedVoiceNote
                    // sends it once the note is brought back.
                    if (binding != null
                            && binding.voiceRecordingView.hasInProgressRecording()) {
                        binding.voiceRecordingView.stopRecording(true);
                    } else {
                        sendVoiceNoteAfterRestore = true;
                    }
                }
                final Runnable pending = pendingTrustedSend;
                pendingTrustedSend = null;
                if (pending != null) {
                    pending.run();
                }
                break;
            case REQUEST_START_AUDIO_CALL:
                triggerRtpSession(RtpSessionActivity.ACTION_MAKE_VOICE_CALL);
                break;
            case REQUEST_START_VIDEO_CALL:
                triggerRtpSession(RtpSessionActivity.ACTION_MAKE_VIDEO_CALL);
                break;
            case ATTACHMENT_CHOICE_CHOOSE_IMAGE:
                final List<Attachment> mediaUris =
                        Attachment.extractAttachments(
                                requireContext(), data, Attachment.Type.IMAGE);
                if (mediaUris.size() == 1) {
                    final Attachment singleMedia = mediaUris.get(0);
                    final String singleMime = singleMedia.getMime();
                    final Uri singleUri = singleMedia.getUri();
                    if (EditorSupport.canEditVideo(singleMime)) {
                        final Intent videoEdit = new Intent(requireContext(),
                                VideoEditorActivity.class);
                        videoEdit.setData(singleUri);
                        startActivityForResult(videoEdit,
                                VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE);
                    } else if (EditorSupport.canEditImage(singleMime)) {
                        final Intent imageEdit = new Intent(requireContext(),
                                eu.siacs.conversations.scribbles.ScribbleActivity.class);
                        imageEdit.setData(singleUri);
                        startActivityForResult(imageEdit,
                                eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE);
                    } else {
                        // Unsupported by either editor (gif, svg, tiff,
                        // mkv, …) — attach as-is.
                        mediaPreviewAdapter.addMediaPreviews(mediaUris);
                        toggleInputMethod();
                    }
                } else {
                    mediaPreviewAdapter.addMediaPreviews(mediaUris);
                    toggleInputMethod();
                }
                break;
            case eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE:
                if (data != null && data.getData() != null) {
                    pendingViewOnce = data.getBooleanExtra(
                            eu.siacs.conversations.scribbles.ImageEditorFragment.EXTRA_VIEW_ONCE,
                            false);
                    final boolean imgSendDirectly =
                            data.getBooleanExtra("send_directly", false);
                    final int imgIdx = data.getIntExtra(
                            MediaPreviewAdapter.EXTRA_EDIT_INDEX, -1);
                    final var imgAttachment = Attachment.of(
                            requireContext(), data.getData(), Attachment.Type.IMAGE);
                    if (imgIdx >= 0 && !imgAttachment.isEmpty()) {
                        mediaPreviewAdapter.replacePreview(imgIdx, imgAttachment.get(0));
                    } else {
                        mediaPreviewAdapter.addMediaPreviews(imgAttachment);
                    }
                    toggleInputMethod();
                    // Send-directly previously called attachImageToConversation
                    // straight through, bypassing trustKeysIfNeeded → OMEMO
                    // messages for new recipients got stuck in STATUS_WAITING
                    // and the trust dialog never opened. Route through
                    // commitAttachments() instead so the trust gate fires
                    // (BTBV pops + closes quickly; otherwise the user sees
                    // the keys dialog, identical to the composer flow).
                    if (imgSendDirectly) {
                        commitAttachments();
                        // Returning from the editor refocuses the window; the
                        // toggleInputMethod() post above can lose SHOW_IMPLICIT,
                        // so re-show robustly when auto-open is on.
                        restoreKeyboardIfAutoOpen();
                    }
                }
                break;
            case VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE:
                if (data != null && data.getData() != null) {
                    pendingViewOnce = data.getBooleanExtra(
                            VideoEditorActivity.EXTRA_VIEW_ONCE, false);
                    final boolean vidSendDirectly =
                            data.getBooleanExtra("send_directly", false);
                    final int vidIdx = data.getIntExtra(
                            MediaPreviewAdapter.EXTRA_EDIT_INDEX, -1);
                    final var vidAttachment = Attachment.of(
                            requireContext(), data.getData(), Attachment.Type.FILE);
                    if (vidIdx >= 0 && !vidAttachment.isEmpty()) {
                        mediaPreviewAdapter.replacePreview(vidIdx, vidAttachment.get(0));
                    } else {
                        mediaPreviewAdapter.addMediaPreviews(vidAttachment);
                    }
                    toggleInputMethod();
                    // Mirror the photo branch — drop the direct
                    // attachFileToConversation bypass in favour of the
                    // commitAttachments trust gate.
                    if (vidSendDirectly) {
                        commitAttachments();
                        restoreKeyboardIfAutoOpen();
                    }
                }
                break;
            case ATTACHMENT_CHOICE_TAKE_PHOTO:
                if (data != null) {
                    final String videoUriStr =
                            data.getStringExtra(CameraActivity.EXTRA_VIDEO_URI);
                    if (videoUriStr != null) {
                        final Uri videoUri = Uri.parse(videoUriStr);
                        final Intent videoEdit = new Intent(requireContext(),
                                VideoEditorActivity.class);
                        videoEdit.setData(videoUri);
                        videoEdit.putExtra(CameraActivity.EXTRA_FRONT_CAMERA,
                                data.getBooleanExtra(CameraActivity.EXTRA_FRONT_CAMERA, false));
                        // Tagged so the editor's user-cancel can request a
                        // camera relaunch; OS-pop on share intents won't
                        // carry this tag (null result) and won't retake.
                        videoEdit.putExtra(EXTRA_FROM_CAMERA_SESSION, true);
                        startActivityForResult(videoEdit,
                                VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE);
                    } else {
                        final Uri resultUri = data.getData();
                        if (resultUri != null) {
                            final Intent imageEdit = new Intent(requireContext(),
                                    eu.siacs.conversations.scribbles.ScribbleActivity.class);
                            imageEdit.setData(resultUri);
                            imageEdit.putExtra(EXTRA_FROM_CAMERA_SESSION, true);
                            startActivityForResult(imageEdit,
                                    eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE);
                        }
                    }
                }
                break;
            case ATTACHMENT_CHOICE_CHOOSE_FILE:
            case ATTACHMENT_CHOICE_RECORD_VIDEO:
            case ATTACHMENT_CHOICE_RECORD_VOICE:
                final Attachment.Type type =
                        requestCode == ATTACHMENT_CHOICE_RECORD_VOICE
                                ? Attachment.Type.RECORDING
                                : Attachment.Type.FILE;
                final List<Attachment> fileUris =
                        Attachment.extractAttachments(requireContext(), data, type);
                if (fileUris.size() == 1 && requestCode != ATTACHMENT_CHOICE_RECORD_VOICE) {
                    final Attachment singleFile = fileUris.get(0);
                    final String fileMime = singleFile.getMime();
                    if (EditorSupport.canEditVideo(fileMime)) {
                        final Intent vidEdit = new Intent(requireContext(),
                                VideoEditorActivity.class);
                        vidEdit.setData(singleFile.getUri());
                        startActivityForResult(vidEdit,
                                VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE);
                        break;
                    } else if (EditorSupport.canEditImage(fileMime)) {
                        final Intent imgEdit = new Intent(requireContext(),
                                eu.siacs.conversations.scribbles.ScribbleActivity.class);
                        imgEdit.setData(singleFile.getUri());
                        startActivityForResult(imgEdit,
                                eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE);
                        break;
                    }
                }
                mediaPreviewAdapter.addMediaPreviews(fileUris);
                toggleInputMethod();
                break;
            case ATTACHMENT_CHOICE_LOCATION:
                final double latitude = data.getDoubleExtra("latitude", 0);
                final double longitude = data.getDoubleExtra("longitude", 0);
                final int accuracy = data.getIntExtra("accuracy", 0);
                final Uri geo;
                if (accuracy > 0) {
                    geo = Uri.parse(String.format("geo:%s,%s;u=%s", latitude, longitude, accuracy));
                } else {
                    geo = Uri.parse(String.format("geo:%s,%s", latitude, longitude));
                }
                final Conversation locationConversation = conversation;
                sendThroughTrustGate(
                        () -> attachLocationToConversation(locationConversation, geo));
                break;
            case REQUEST_INVITE_TO_CONVERSATION:
                XmppActivity.ConferenceInvite invite = XmppActivity.ConferenceInvite.parse(data);
                if (invite != null) {
                    if (invite.execute(requireXmppActivity())) {
                        requireXmppActivity().mToast =
                                Toast.makeText(
                                        requireContext(),
                                        R.string.creating_conference,
                                        Toast.LENGTH_LONG);
                        requireXmppActivity().mToast.show();
                    }
                }
                break;
        }
    }

    private void commitAttachments() {
        // Feature Guard for view-once was already resolved at activation time in
        // the editor (1:1 arm check + the group "who won't see it / Activate
        // anyway" dialog), and the OMEMO device-filter enforces on the wire — so
        // sending just proceeds here.
        commitAttachmentsActual();
    }

    private void commitAttachmentsActual() {
        final List<Attachment> attachments = mediaPreviewAdapter.getAttachments();
        if (anyNeedsExternalStoragePermission(attachments)
                && !hasPermissions(
                        REQUEST_COMMIT_ATTACHMENTS, Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return;
        }
        if (trustKeysIfNeeded(conversation, REQUEST_TRUST_KEYS_ATTACHMENTS)) {
            return;
        }
        final PresenceSelector.OnPresenceSelected callback =
                () -> {
                    // Attachments (image/file/location) are added asynchronously,
                    // so capture the scroll intent now and let the next refresh()
                    // that brings them in scroll to the bottom — same as text/voice.
                    if (wantsScrollToBottomOnSend()) {
                        scrollToBottomOnNextUpdate = true;
                    }
                    for (Iterator<Attachment> i = attachments.iterator(); i.hasNext(); i.remove()) {
                        final Attachment attachment = i.next();
                        if (attachment.getType() == Attachment.Type.LOCATION) {
                            attachLocationToConversation(conversation, attachment.getUri());
                        } else if (attachment.getType() == Attachment.Type.IMAGE) {
                            Log.d(
                                    Config.LOGTAG,
                                    "ConversationsActivity.commitAttachments() - attaching image to"
                                            + " conversations. CHOOSE_IMAGE");
                            attachImageToConversation(
                                    conversation, attachment.getUri(), attachment.getMime());
                        } else {
                            Log.d(
                                    Config.LOGTAG,
                                    "ConversationsActivity.commitAttachments() - attaching file to"
                                        + " conversations. CHOOSE_FILE/RECORD_VOICE/RECORD_VIDEO");
                            attachFileToConversation(
                                    conversation, attachment.getUri(), attachment.getMime());
                        }
                    }
                    mediaPreviewAdapter.notifyDataSetChanged();
                    toggleInputMethod();
                    // The view-once flag applies to this batch only. The group
                    // confirm/block already ran before we got here.
                    pendingViewOnce = false;
                };
        if (conversation == null
                || conversation.getMode() == Conversation.MODE_MULTI
                || Attachment.canBeSendInBand(attachments)
                || (conversation.getAccount().httpUploadAvailable()
                        && FileBackend.allFilesUnderSize(
                                getActivity(), attachments, getMaxHttpUploadSize(conversation)))) {
            callback.onPresenceSelected();
        } else {
            requireXmppActivity().selectPresence(conversation, callback);
        }
    }

    private static boolean anyNeedsExternalStoragePermission(
            final Collection<Attachment> attachments) {
        for (final Attachment attachment : attachments) {
            if (attachment.getType() != Attachment.Type.LOCATION) {
                return true;
            }
        }
        return false;
    }

    public void toggleInputMethod() {
        boolean hasAttachments = mediaPreviewAdapter.hasAttachments();
        binding.textinput.setVisibility(hasAttachments ? View.GONE : View.VISIBLE);
        binding.emojiButton.setVisibility(hasAttachments ? View.GONE : View.VISIBLE);
        binding.inputSpacer.setVisibility(hasAttachments ? View.VISIBLE : View.GONE);
        binding.mediaPreview.setVisibility(hasAttachments ? View.VISIBLE : View.GONE);
        updateSendButton();
        if (!hasAttachments) {
            // Attachments cleared — either the user sent them or
            // dismissed the preview. Put the cursor back in the input
            // bar so the experience matches chat-open (composer ready
            // for the next message). Posted so the focus request lands
            // after the visibility transition is committed; the IME is
            // shown as SHOW_IMPLICIT so it follows the same
            // not-too-aggressive policy chat-open uses.
            binding.textinput.post(() -> {
                if (binding == null) return;
                binding.textinput.requestFocus();
                try {
                    final var imm = (InputMethodManager) requireActivity()
                            .getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(binding.textinput,
                                InputMethodManager.SHOW_IMPLICIT);
                    }
                } catch (final Exception ignored) {}
            });
            // The post() above can lose SHOW_IMPLICIT when the composer returns
            // right after a share-launch / activity-result (window not yet
            // IME-ready). When "Direct chat" is on, retry robustly on the next
            // draw so sharing media into a chat ends with the keyboard up.
            restoreKeyboardIfAutoOpen();
        }
    }

    private void handleNegativeActivityResult(int requestCode, final Intent data) {
        switch (requestCode) {
            case REQUEST_FORWARD_MESSAGE:
                // Cancelled the forward — re-sync the D-pad selection to the
                // still-highlighted bubble so Up/Down continue from there
                // (the ListView's selection position is lost across the trip).
                restoreNavSelection();
                break;
            case REQUEST_TRUST_KEYS_DIRECT_SEND:
                // Trust dialog cancelled before the keys were decided. A recorded
                // voice note is NOT lost: it was suspended to a paused draft and is
                // restored (playable) on return — so just drop the auto-send intent
                // and any deferred ping/location send.
                pendingTrustedSend = null;
                pendingVoiceNoteTrustSend = false;
                sendVoiceNoteAfterRestore = false;
                break;
            case ATTACHMENT_CHOICE_TAKE_PHOTO:
                if (pendingTakePhotoUri.clear()) {
                    Log.d(
                            Config.LOGTAG,
                            "cleared pending photo uri after negative activity result");
                }
                break;
            case eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE:
            case VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE:
                // Re-open the camera ONLY when the cancel was an explicit
                // user action on an editor launched directly from a camera
                // shot. The editor activity copies EXTRA_FROM_CAMERA_SESSION
                // from its launch intent onto its result intent only on
                // user-initiated cancel; OS-pop / stack-clear paths return
                // a null Intent and won't carry the flag, so this branch
                // ignores them. Editors launched from share/gallery/preview
                // never get the flag in the first place.
                final boolean fromCamera = data != null
                        && data.getBooleanExtra(EXTRA_FROM_CAMERA_SESSION, false);
                if (fromCamera) {
                    final boolean hasQueuedMedia =
                            mediaPreviewAdapter != null
                                    && mediaPreviewAdapter.getItemCount() > 0;
                    if (!hasQueuedMedia) {
                        attachFile(ATTACHMENT_CHOICE_TAKE_PHOTO);
                    }
                }
                break;
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_VOICE_TO_TEXT) {
            if (resultCode == android.app.Activity.RESULT_OK && data != null && binding != null) {
                final java.util.ArrayList<String> results =
                        data.getStringArrayListExtra(
                                android.speech.RecognizerIntent.EXTRA_RESULTS);
                if (results != null && !results.isEmpty()) {
                    final String text = results.get(0);
                    if (text != null && !text.isEmpty()) {
                        insertAtCursor(binding.textinput, text);
                    }
                }
            }
            return;
        }
        if (requestCode
                == eu.siacs.conversations.utils.ChatBackgroundHelper.REQUEST_IMPORT_BACKGROUND) {
            // Custom-background flow: picker → editor → save. Instead of
            // writing the picked image straight to disk, hand it to the
            // photo editor so the user can crop/draw on it before it
            // becomes the chat background.
            final var activity = getActivity();
            if (activity != null && conversation != null
                    && resultCode == android.app.Activity.RESULT_OK
                    && data != null && data.getData() != null) {
                final android.content.Intent editIntent = new android.content.Intent(
                        activity, eu.siacs.conversations.scribbles.ScribbleActivity.class);
                editIntent.setData(data.getData());
                editIntent.putExtra(
                        eu.siacs.conversations.scribbles.ScribbleActivity.BACKGROUND_MODE, true);
                startActivityForResult(
                        editIntent,
                        eu.siacs.conversations.utils.ChatBackgroundHelper.REQUEST_EDIT_BACKGROUND);
            }
            return;
        }
        if (requestCode
                == eu.siacs.conversations.utils.ChatBackgroundHelper.REQUEST_EDIT_BACKGROUND) {
            final var activity = getActivity();
            if (activity != null && conversation != null
                    && resultCode == android.app.Activity.RESULT_OK
                    && data != null && data.getData() != null) {
                eu.siacs.conversations.utils.ChatBackgroundHelper.saveAsBackground(
                        activity, data.getData(), conversation.getUuid());
                updateChatBG();
                activity.invalidateOptionsMenu();
            }
            return;
        }
        ActivityResult activityResult = ActivityResult.of(requestCode, resultCode, data);
        if (requireXmppActivity().xmppConnectionService != null) {
            handleActivityResult(activityResult);
        } else {
            this.postponedActivityResult.push(activityResult);
        }
    }

    private void updateChatBG() {
        if (binding == null) return;
        final var activity = getActivity();
        final android.widget.ImageView bgImage = binding.backgroundImage;
        if (bgImage == null) return;
        if (activity == null || conversation == null) {
            bgImage.setVisibility(View.GONE);
            return;
        }
        final android.net.Uri uri =
                eu.siacs.conversations.utils.ChatBackgroundHelper.getBgUri(
                        activity, conversation.getUuid());
        if (uri != null) {
            // ImageView.setImageURI short-circuits when the URI is unchanged,
            // so reloading after the user picks a new image leaves the old
            // bitmap on screen. Clearing first forces a fresh decode.
            bgImage.setImageURI(null);
            bgImage.setImageURI(uri);
            bgImage.setVisibility(View.VISIBLE);
        } else {
            bgImage.setImageDrawable(null);
            bgImage.setVisibility(View.GONE);
        }
    }

    public void unblockConversation(final Blockable conversation) {
        requireXmppActivity().xmppConnectionService.sendUnblockRequest(conversation);
    }

    private final androidx.activity.OnBackPressedCallback emojiBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    closeEmojiPicker();
                    restoreKeyboardIfAutoOpen();
                }
            };

    private final androidx.activity.OnBackPressedCallback selectionBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    exitMultiSelectMode();
                    setEnabled(false);
                }
            };

    // Back closes an active reply (quote-preview banner) before it does
    // anything else. Enabled only while a reply is being composed.
    private final androidx.activity.OnBackPressedCallback replyBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    clearQuotePreview();
                }
            };

    // Back while editing a message ends edit mode and clears the input (then a
    // second Back leaves the chat). Enabled only while correcting a message.
    private final androidx.activity.OnBackPressedCallback correctionBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    exitCorrectionMode();
                }
            };

    // While navigating message bubbles with the keyboard, Back first drops back
    // to the bottom of the chat with the cursor in the compose field; a second
    // Back then leaves the chat as usual. Enabled only while the list holds
    // the keyboard selection.
    private final androidx.activity.OnBackPressedCallback navSelectionBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    final String navUuid = messageListAdapter == null
                            ? null
                            : messageListAdapter.getNavSelectedUuid();
                    if (navUuid != null && binding != null) {
                        // Step 1: just clear the highlight — stay in the list at the
                        // current scroll position (don't drop to the composer or
                        // scroll yet).
                        messageListAdapter.setNavSelectedUuid(null);
                        messageListAdapter.notifyDataSetChanged();
                        // Already at the bottom → nothing to scroll to, so let the
                        // next Back leave; otherwise keep this callback enabled for
                        // the scroll-down step.
                        final boolean atBottom =
                                binding.messagesView.getLastVisiblePosition()
                                        >= binding.messagesView.getCount() - 1;
                        navSelectionBackCallback.setEnabled(!atBottom);
                        return;
                    }
                    // Step 2: highlight already cleared and the list is scrolled up
                    // → snap down to the latest messages and focus the composer. A
                    // further Back then leaves to the chat list.
                    exitBubbleNavigation();
                    if (binding != null) {
                        stopScrolling();
                        setSelection(binding.messagesView.getCount() - 1, true);
                    }
                    // Back here is the keyboard-nav exit to the composer (intent to
                    // type), so re-open the soft keyboard for "Direct chat" users.
                    restoreKeyboardIfAutoOpen();
                }
            };

    // Back dismisses the open @-mention suggestion popup before anything else.
    private final androidx.activity.OnBackPressedCallback mentionBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    dismissMentionPopup();
                }
            };

    // Back closes the attachment drawer (Gallery/File/Location) when it is open.
    private final androidx.activity.OnBackPressedCallback attachmentDrawerBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    closeAttachmentDrawer();
                    restoreKeyboardIfAutoOpen();
                }
            };

    // The conversation that currently has a suspended (in-progress / paused)
    // voice note waiting in it, or null. There is only one recorder, so at most
    // one chat can hold an unsent voice note at a time. Static so it survives the
    // fragment being recreated when the chat is left (mirrors the engine holder
    // in VoiceRecordingView).
    private static Conversation voiceNoteDraftConversation;

    // While a voice note is recording, Back keeps the note (suspends it for this
    // chat, shown as "Draft: Voice note") and leaves the chat, instead of
    // discarding it.
    private final androidx.activity.OnBackPressedCallback recordingBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    if (binding != null && binding.voiceRecordingView.isRecording()) {
                        suspendVoiceNoteForNavigation(conversation);
                    }
                    setEnabled(false);
                    requireActivity().getOnBackPressedDispatcher().onBackPressed();
                }
            };

    @Override
    public void onViewCreated(@NonNull final View view, final Bundle savedInstanceState) {
        // With a hardware keyboard the window is in non-touch mode; suppress the
        // default focus-highlight glow across the chat (e.g. the message list
        // lighting up). Keeps our explicit selection backgrounds (bubble nav,
        // recorder) intact. Same helper used on other screens.
        Activities.disableFocusHighlight(view);
        requireActivity()
                .addMenuProvider(menuProvider, getViewLifecycleOwner(), Lifecycle.State.RESUMED);
        // Registered first → lowest priority of the three, so an open emoji
        // picker / multi-select consumes Back before the reply does.
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), replyBackCallback);
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), correctionBackCallback);
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), navSelectionBackCallback);
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), selectionBackCallback);
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), emojiBackCallback);
        // Registered last → highest priority: the mention popup is dismissed by
        // Back before any reply/selection/chat-close handling runs.
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), mentionBackCallback);
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), attachmentDrawerBackCallback);
        // Registered last → highest priority: while recording, Back cancels the
        // recording before anything else (including leaving the chat).
        requireActivity()
                .getOnBackPressedDispatcher()
                .addCallback(getViewLifecycleOwner(), recordingBackCallback);
        if (savedInstanceState == null) {
            return;
        }
        this.processSavedInstanceState(savedInstanceState);
    }

    @Override
    public View onCreateView(
            @NonNull final LayoutInflater inflater,
            final ViewGroup container,
            final Bundle savedInstanceState) {
        this.binding =
                DataBindingUtil.inflate(inflater, R.layout.fragment_conversation, container, false);
        binding.getRoot().setOnClickListener(null);
        // Set tiled pattern wallpaper
        applyChatWallpaper(binding.getRoot());

        binding.textinput.addTextChangedListener(
                new StylingHelper.MessageEditorStyler(binding.textinput));
        binding.textinput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (count > 0 && binding.emojiPicker.getVisibility() != View.VISIBLE) {
                    final View drawer = binding.getRoot().findViewById(R.id.attachment_drawer);
                    if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
                        dismissOverlays();
                    }
                }
                // Empty <-> non-empty swaps the leading button between the
                // voice-to-text mic (empty field) and the emoji button (has text).
                // Idempotent, so just re-evaluate whenever voice-to-text is on.
                if (isVoiceToTextMode()) {
                    refreshComposeLeadingButton();
                }
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        binding.textinput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                handleMentionInput(s);
            }
        });

        binding.textinput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                scheduleUrlPreviewDebounce();
            }
        });

        binding.urlPreviewComposeDismiss.setOnClickListener(v -> {
            if (urlPreviewCurrentUrl != null) {
                urlPreviewDismissed.add(urlPreviewCurrentUrl);
            }
            clearComposePreview();
        });

        binding.textinput.setOnEditorActionListener(mEditorActionListener);
        binding.textinput.setRichContentListener(new String[] {"image/*"}, mEditorContentListener);

        binding.textSendButton.setSoundEffectsEnabled(false);
        binding.textSendButton.setOnClickListener(this.mSendButtonListener);
        setupVoiceRecordingTouchListener();
        binding.attachButton.setOnClickListener(v -> openAttachmentChoices());
        setupCameraButtonTouch();
        setupAttachmentDrawer();
        binding.overlayDismiss.setOnClickListener(v -> {
            dismissOverlays();
            restoreKeyboardIfAutoOpen();
        });
        // Wires the compose leading button: emoji picker by default, or a
        // voice-to-text launcher when that setting is on (see the toggle under
        // Settings → Interface → Input).
        refreshComposeLeadingButton();
        binding.emojiPicker.setOnEmojiPickedListener(
                emoji -> insertAtCursor(binding.textinput, emoji));
        binding.emojiPicker.setOnBackspaceListener(
                () -> backspaceAtCursor(binding.textinput));
        binding.emojiPicker.setOnSpaceListener(
                () -> insertAtCursor(binding.textinput, " "));
        // Up out of the emoji search field returns to the chat input (and Up
        // from there is blocked while the picker is open).
        binding.emojiPicker.setTopExitTarget(binding.textinput);
        // Containment net: while the picker is open, if focus ever lands outside
        // it (and isn't the chat input) — e.g. it escaped into the message list
        // or a layout container, or a tap left focus nowhere — pull it back to
        // the chat input. Keyboard navigation then resumes from a known place.
        binding.getRoot()
                .getViewTreeObserver()
                .addOnGlobalFocusChangeListener(
                        (oldFocus, newFocus) -> {
                            if (binding == null
                                    || binding.emojiPicker.getVisibility() != View.VISIBLE) {
                                return;
                            }
                            // Touch interactions (tapping an emoji / the grid)
                            // must not move focus at all — only genuine keyboard
                            // navigation escapes get redirected.
                            if (binding.getRoot().isInTouchMode()) {
                                return;
                            }
                            if (newFocus == null || newFocus == binding.textinput) {
                                return;
                            }
                            if (isDescendantOf(binding.emojiPicker, newFocus)) {
                                return;
                            }
                            binding.textinput.post(
                                    () -> {
                                        if (binding != null
                                                && binding.emojiPicker.getVisibility()
                                                        == View.VISIBLE) {
                                            binding.textinput.requestFocus();
                                        }
                                    });
                        });
        binding.textinput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && binding.emojiPicker.getVisibility() != View.VISIBLE) {
                dismissOverlays();
            }
        });

        binding.scrollToBottomButton.setOnClickListener(this.mScrollButtonListener);
        binding.messagesView.setOnScrollListener(mOnScrollListener);
        binding.messagesView.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        binding.mediaPreview.setAdapter(mediaPreviewAdapter);
        messageListAdapter = new MessageAdapter((XmppActivity) getActivity(), this.messageList);
        messageListAdapter.setOnContactPictureClicked(this);
        messageListAdapter.setOnContactPictureLongClicked(this);
        messageListAdapter.setSelectedUuids(selectedMessageUuids);
        messageListAdapter.setOnQuickReactionClicked(this::exitMultiSelectMode);
        messageListAdapter.setOnQuoteClicked(this::jumpToQuotedMessage);
        // When voice-note playback auto-advances, keep the keyboard highlight on
        // the playing track — but only if the highlight was on the note that
        // just finished (i.e. the user is listening through them via the list).
        messageListAdapter.setOnPlayingTrackChanged((fromUuid, toUuid) -> {
            if (binding == null || messageListAdapter == null || toUuid == null) {
                return;
            }
            final String nav = messageListAdapter.getNavSelectedUuid();
            if (nav == null || !nav.equals(fromUuid)) {
                return;
            }
            final int pos = positionOfMessage(toUuid);
            if (pos >= 0) {
                selectBubbleAt(pos);
            }
        });
        messageListAdapter.setOnErrorIconClickedListener(msg -> resendMessage(msg, false));
        binding.messagesView.setAdapter(messageListAdapter);

        // Hardware-keyboard navigation of the message list:
        //  - Up from the compose field (caret at the very start) jumps to the
        //    last bubble; Up/Down then move the selection through bubbles.
        //  - Down past the last bubble drops back to the compose field.
        //  - Enter/Space on a bubble taps it (open media / download / etc.).
        //  - 'r' replies; the letter shortcuts (r/f/c/e/d/a/s) act on it.
        binding.messagesView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
                return false;
            }
            // A touch interaction (e.g. opening the overflow menu) drops the
            // list out of D-pad selection, so getSelectedItemPosition() would
            // resume from the top. Anchor on the still-highlighted bubble
            // instead — without setSelection(), which would force a scroll.
            final int cur = currentNavPosition();
            // Arrow scrolling through bubbles (and the ←/→ voice-seek) is gated by
            // the keyboard-shortcuts switch; when off, fall through to the list's
            // default scroll. Enter/Space/Center (open the focused bubble) and the
            // letter actions stay handled by their own cases below.
            final boolean shortcuts =
                    new eu.siacs.conversations.AppSettings(requireContext())
                            .isKeyboardShortcuts();
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                case android.view.KeyEvent.KEYCODE_ENTER:
                case android.view.KeyEvent.KEYCODE_SPACE: {
                    // While selecting, Space/Enter toggle the focused bubble's
                    // selection (same as 's'). Otherwise behave like a tap —
                    // opens media, triggers a download, plays audio, etc.
                    if (multiSelectMode) {
                        return handleBubbleShortcut(android.view.KeyEvent.KEYCODE_S);
                    }
                    clickFocusedBubble();
                    return true;
                }
                case android.view.KeyEvent.KEYCODE_DPAD_UP: {
                    if (!shortcuts) {
                        // Consume (do nothing) instead of falling through to the
                        // ListView's default arrow scroll, which would jump the
                        // messages around. Keyboard shortcuts off ⇒ arrows are inert
                        // in the chat, like the search view.
                        return true;
                    }
                    // Move the selection ourselves, landing on every real bubble
                    // (deleted / undecryptable / call logs included) and skipping
                    // only the date/status separator headers; consume so the
                    // framework plays no nav sound. If the cursor is off-screen
                    // (the user scrolled away), start from the last visible bubble
                    // instead of jumping back to it.
                    final int firstVis = binding.messagesView.getFirstVisiblePosition();
                    final int lastVis = binding.messagesView.getLastVisiblePosition();
                    final int prev;
                    if (cur < firstVis || cur > lastVis) {
                        prev = isNavigablePosition(lastVis)
                                ? lastVis : nextNavigablePosition(lastVis, -1);
                    } else {
                        prev = nextNavigablePosition(cur, -1);
                    }
                    if (prev >= 0) {
                        selectBubbleAt(prev);
                        eu.siacs.conversations.ui.util.NavigationSound.play(
                                getContext(), View.FOCUS_UP);
                    }
                    return true;
                }
                case android.view.KeyEvent.KEYCODE_DPAD_DOWN: {
                    if (!shortcuts) {
                        // Consume (do nothing) instead of falling through to the
                        // ListView's default arrow scroll, which would jump the
                        // messages around. Keyboard shortcuts off ⇒ arrows are inert
                        // in the chat, like the search view.
                        return true;
                    }
                    // If the cursor is off-screen (the user scrolled up), start
                    // from the FIRST visible bubble and move down — don't snap
                    // back to wherever the old cursor was.
                    final int firstVis = binding.messagesView.getFirstVisiblePosition();
                    final int lastVis = binding.messagesView.getLastVisiblePosition();
                    final int next;
                    if (cur < firstVis || cur > lastVis) {
                        // Anchor on the first FULLY visible bubble (not one
                        // half-hidden under the title), then move down.
                        final int start = firstFullyVisiblePosition();
                        next = isNavigablePosition(start)
                                ? start : nextNavigablePosition(start, 1);
                    } else {
                        next = nextNavigablePosition(cur, 1);
                    }
                    if (next >= 0) {
                        // Bubble-to-bubble keeps focus on the list (custom
                        // highlight), so the central XmppActivity tick won't fire —
                        // play it here.
                        selectBubbleAt(next);
                        eu.siacs.conversations.ui.util.NavigationSound.play(
                                getContext(), View.FOCUS_DOWN);
                    } else {
                        // Dropping to the compose field changes the focused view,
                        // so XmppActivity's focus-change detection plays the tick —
                        // don't play it again here.
                        binding.textinput.requestFocus(); // past the last bubble
                        // "Direct chat": arriving at the composer this way (e.g.
                        // after viewing media with the keyboard closed) should
                        // re-open the soft keyboard, like entering the chat does.
                        restoreKeyboardIfAutoOpen();
                    }
                    return true;
                }
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT: {
                    if (!shortcuts) {
                        // Consume (do nothing) instead of falling through to the
                        // ListView's default arrow scroll, which would jump the
                        // messages around. Keyboard shortcuts off ⇒ arrows are inert
                        // in the chat, like the search view.
                        return true;
                    }
                    // While the highlighted voice note is the current one
                    // (playing OR paused), ←/→ move the playback seek head
                    // (rewind / fast-forward).
                    final Object item = isNavigablePosition(cur)
                            ? binding.messagesView.getItemAtPosition(cur)
                            : null;
                    if (item instanceof Message m
                            && eu.siacs.conversations.ui.service.AudioPlayer.isCurrent(m)) {
                        eu.siacs.conversations.ui.service.AudioPlayer.seekRelative(
                                requireContext(),
                                keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                        ? -VOICE_SEEK_STEP_MS
                                        : VOICE_SEEK_STEP_MS);
                        return true;
                    }
                    return false;
                }
                case android.view.KeyEvent.KEYCODE_T:
                    // Live call already running → jump back to it (like the
                    // ongoing-call indicator); otherwise start a voice call.
                    // Self-gates on Tor / permissions / capability.
                    if (!new eu.siacs.conversations.AppSettings(requireContext())
                            .isKeyboardShortcuts()) {
                        return false;
                    }
                    if (hasOngoingCall()) {
                        returnToOngoingCall();
                    } else {
                        checkPermissionAndTriggerAudioCall();
                    }
                    return true;
                case android.view.KeyEvent.KEYCODE_Y:
                    // Live call → return to it; otherwise start a video call.
                    if (!new eu.siacs.conversations.AppSettings(requireContext())
                            .isKeyboardShortcuts()) {
                        return false;
                    }
                    if (hasOngoingCall()) {
                        returnToOngoingCall();
                    } else {
                        checkPermissionAndTriggerVideoCall();
                    }
                    return true;
                case android.view.KeyEvent.KEYCODE_L:
                    // 'l' opens message search scoped to this chat (same as the
                    // toolbar search action). Chat-level, like t/y.
                    if (!new eu.siacs.conversations.AppSettings(requireContext())
                            .isKeyboardShortcuts()) {
                        return false;
                    }
                    if (conversation != null) {
                        startSearch();
                    }
                    return true;
                case android.view.KeyEvent.KEYCODE_R:
                case android.view.KeyEvent.KEYCODE_F:
                case android.view.KeyEvent.KEYCODE_C:
                case android.view.KeyEvent.KEYCODE_E:
                case android.view.KeyEvent.KEYCODE_D:
                case android.view.KeyEvent.KEYCODE_A:
                case android.view.KeyEvent.KEYCODE_S:
                case android.view.KeyEvent.KEYCODE_P:
                    return handleBubbleShortcut(keyCode);
                default:
                    return false;
            }
        });
        binding.textinput.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
                return false;
            }
            // Emoji drawer open → Down drops into it (its search field; typing
            // there searches, a further Down enters the grid).
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                    && binding.emojiPicker.getVisibility() == View.VISIBLE) {
                return binding.emojiPicker.focusSearchField();
            }
            // Emoji drawer open → Up must not escape upward to the chat bubbles;
            // only the search field and this input are reachable while it's open.
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
                    && binding.emojiPicker.getVisibility() == View.VISIBLE) {
                return true;
            }
            if (keyCode != android.view.KeyEvent.KEYCODE_DPAD_UP) {
                return false;
            }
            // While editing a message, stay penned in the input — you can't
            // scroll out to the bubbles; send or cancel (Back) to leave.
            if (conversation != null && conversation.getCorrectingMessage() != null) {
                return false;
            }
            // Leaving the field up into the bubbles is keyboard-shortcut nav;
            // when shortcuts are off, stay in the input (Up does nothing here).
            if (!new eu.siacs.conversations.AppSettings(requireContext())
                    .isKeyboardShortcuts()) {
                return false;
            }
            // Only leave the field for the bubbles when the caret is at the very
            // start, so multi-line editing still works until you reach the top.
            if (binding.textinput.getSelectionStart() == 0
                    && binding.textinput.getSelectionEnd() == 0) {
                final int target = lastNavigablePosition();
                if (target >= 0) {
                    binding.messagesView.requestFocus();
                    selectBubbleAt(target);
                    navSelectionBackCallback.setEnabled(true);
                    return true;
                }
            }
            return false;
        });
        // Leaving the list (reply, drop to input, tap away) ends bubble
        // navigation, so Back no longer hijacks to "scroll to bottom".
        // Debounced: notifyDataSetChanged() makes the list briefly lose+regain
        // focus (a transient bounce through the input), which must NOT clear the
        // cursor. Only clear once focus has actually settled elsewhere.
        binding.messagesView.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                binding.messagesView.post(() -> {
                    if (binding != null && !binding.messagesView.hasFocus()) {
                        navSelectionBackCallback.setEnabled(false);
                        clearNavHighlight();
                    }
                });
            }
        });

        setupMultiSelect();

        this.binding.textinput.setCustomInsertionActionModeCallback(
                new EditMessageActionModeCallback(this.binding.textinput));

        quickVideoOverlay = binding.getRoot().findViewById(R.id.quick_video_overlay);
        quickVideoPreview = binding.getRoot().findViewById(R.id.quick_video_preview);
        quickVideoTimer = binding.getRoot().findViewById(R.id.quick_video_timer);
        quickVideoFlash = binding.getRoot().findViewById(R.id.quick_video_flash);
        quickVideoFlash.setOnClickListener(v -> toggleQuickVideoTorch());
        // Same gesture handling as main CameraActivity preview:
        // vertical swipe to flip, pinch to zoom, consume all touches
        final ScaleGestureDetector quickZoomDetector = new ScaleGestureDetector(requireContext(),
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        if (quickVideoCamera == null) return true;
                        try {
                            float currentZoom = quickVideoCamera.getCameraInfo()
                                    .getZoomState().getValue().getLinearZoom();
                            float delta = detector.getScaleFactor() - 1f;
                            float newZoom = Math.max(0f, Math.min(1f, currentZoom + delta));
                            quickVideoCamera.getCameraControl().setLinearZoom(newZoom);
                        } catch (Exception ignored) {}
                        return true;
                    }
                });
        quickVideoOverlay.setOnTouchListener(new View.OnTouchListener() {
            private float startY;
            private boolean swiped;
            private boolean wasScaling;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (!quickVideoActive) return true; // consume but ignore before recording
                quickZoomDetector.onTouchEvent(event);
                if (quickZoomDetector.isInProgress()) {
                    wasScaling = true;
                    return true;
                }
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startY = event.getRawY();
                        swiped = false;
                        wasScaling = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!swiped && !wasScaling) {
                            float dy = Math.abs(event.getRawY() - startY);
                            if (dy > 150f) {
                                swiped = true;
                                flipQuickVideoCamera();
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        return true; // do NOT stop recording — only button release does that
                }
                return true;
            }
        });

        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        Log.d(Config.LOGTAG, "ConversationFragment.onDestroyView()");
        messageListAdapter.setOnContactPictureClicked(null);
        messageListAdapter.setOnContactPictureLongClicked(null);
        if (quickVideoActive) {
            cancelQuickVideo();
        }
        quickVideoHandler.removeCallbacksAndMessages(null);
    }

    private void quoteText(String text) {
        if (binding.textinput.isEnabled()) {
            showQuotePreview(null, text, null);
            binding.textinput.requestFocus();
            InputMethodManager inputMethodManager =
                    (InputMethodManager)
                            requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethodManager != null) {
                inputMethodManager.showSoftInput(
                        binding.textinput, InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    /** The message the keyboard highlight currently sits on, or null when it
     *  isn't on a quotable bubble. Resolves via the adapter's nav UUID
     *  (currentNavPosition), NOT getSelectedItemPosition() — a finger tap (e.g.
     *  tapping a voice note to play it) drops the ListView into touch mode where
     *  getSelectedItemPosition() returns INVALID even though the bubble is still
     *  visibly highlighted. Using the UUID keeps letter shortcuts (and the
     *  voice-note 'p' guard) pointed at the right bubble afterwards. */
    private Message selectedKeyNavMessage() {
        if (binding == null) {
            return null;
        }
        final int pos = currentNavPosition();
        if (!isQuotablePosition(pos)) {
            return null;
        }
        return (Message) binding.messagesView.getItemAtPosition(pos);
    }

    /**
     * Run a message context action ({@code itemId}) on {@code m} IF it's
     * actually available for that message — using the exact same rules as the
     * long-press menu (populateContextMenu sets each item's visibility). Returns
     * true when available and invoked; false (and does nothing) otherwise, e.g.
     * "edit" on a message that can't be edited.
     */
    private boolean invokeBubbleAction(final Message m, final int itemId) {
        if (!isBubbleActionAvailable(m, itemId)) {
            return false;
        }
        // selectedMessage was set by isBubbleActionAvailable; rebuild the menu to
        // get the live MenuItem to dispatch.
        final android.widget.PopupMenu probe =
                new android.widget.PopupMenu(requireContext(), binding.messagesView);
        populateContextMenu(probe.getMenu());
        final MenuItem item = probe.getMenu().findItem(itemId);
        if (item != null) {
            onContextItemSelected(item);
        }
        return true;
    }

    /** Whether the long-press menu would show {@code itemId} for {@code m}. */
    private boolean isBubbleActionAvailable(final Message m, final int itemId) {
        if (m == null || binding == null) {
            return false;
        }
        this.selectedMessage = m;
        final android.widget.PopupMenu probe =
                new android.widget.PopupMenu(requireContext(), binding.messagesView);
        populateContextMenu(probe.getMenu());
        final MenuItem item = probe.getMenu().findItem(itemId);
        return item != null && item.isVisible() && item.isEnabled();
    }

    /** Open the full reaction picker (same as the quick-reaction toolbar's "+"
     *  button → AddReactionActivity) for {@code message}. */
    private void openReactionPicker(final Message message) {
        final android.content.Intent intent =
                new android.content.Intent(requireContext(),
                        eu.siacs.conversations.ui.AddReactionActivity.class);
        intent.putExtra("conversation", message.getConversation().getUuid());
        intent.putExtra("message", message.getUuid());
        startActivity(intent);
    }

    /** Letter shortcut on a selected bubble. When messages are multi-selected,
     *  r/f/c/e/d act on the selection via the selection bar (same availability
     *  the toolbar shows); otherwise they act on the single focused bubble.
     *  's' toggles selection of the focused bubble. Always consumes so the
     *  letter isn't typed. */
    private boolean handleBubbleShortcut(final int keyCode) {
        if (!new eu.siacs.conversations.AppSettings(requireContext()).isKeyboardShortcuts()) {
            return false;
        }
        final Message m = selectedKeyNavMessage();
        // 'p' pings — a chat-level action that works even when the highlighted
        // bubble isn't actionable (deleted / undecryptable / call log), so it's
        // handled before the null guard below. Not when a voice note is
        // highlighted: there 'p' belongs to the voice-note controls (speed).
        if (keyCode == android.view.KeyEvent.KEYCODE_P) {
            if (m != null && isPlayableVoiceNote(m)) {
                return true;
            }
            // Ping is a 1:1 action (hidden in groups, like the menu).
            if (conversation != null && conversation.getMode() != Conversation.MODE_MULTI) {
                sendPingMessage();
            }
            binding.textinput.requestFocus(); // back to compose
            return true;
        }
        // 's' toggles selection of the focused bubble (no floating reaction
        // toolbar — that's touch-only), and keeps arrow navigation working. Only
        // a selectable bubble can be toggled; on a non-selectable one it's a
        // no-op (still consumed so the letter isn't typed).
        if (keyCode == android.view.KeyEvent.KEYCODE_S) {
            final int pos = binding.messagesView.getSelectedItemPosition();
            if (isSelectableMessage(pos)) {
                if (!multiSelectMode) {
                    multiSelectMode = true;
                    selectionBackCallback.setEnabled(true);
                }
                toggleMessageSelection(pos, false);
            }
            return true;
        }
        // While in multi-select, the letters drive the selection bar (operating
        // on the whole selection) — independent of whether the currently focused
        // bubble is actionable, so this runs before the null guard below.
        if (multiSelectMode) {
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_R -> clickSelectionBarIfVisible(R.id.selection_reply);
                case android.view.KeyEvent.KEYCODE_F -> clickSelectionBarIfVisible(R.id.selection_forward);
                case android.view.KeyEvent.KEYCODE_C -> clickSelectionBarIfVisible(R.id.selection_copy);
                case android.view.KeyEvent.KEYCODE_E -> clickSelectionBarIfVisible(R.id.selection_edit);
                case android.view.KeyEvent.KEYCODE_D -> clickSelectionBarIfVisible(R.id.selection_delete);
                case android.view.KeyEvent.KEYCODE_A -> {
                    if (m != null && isBubbleActionAvailable(m, R.id.action_add_reaction)) {
                        openReactionPicker(m);
                    }
                }
                default -> {
                    return false;
                }
            }
            return true;
        }
        // Remaining single-bubble actions need an actionable bubble.
        // selectedKeyNavMessage() is null on a non-actionable row (deleted /
        // undecryptable / call log) — swallow the key so r/f/c/e/d/a do nothing
        // there and the letter isn't typed into the compose field.
        if (m == null) {
            return true;
        }
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_R -> {
                if (invokeBubbleAction(m, R.id.quote_message)) {
                    binding.textinput.requestFocus(); // type the reply
                }
            }
            case android.view.KeyEvent.KEYCODE_F -> invokeBubbleAction(m, R.id.forward_message);
            case android.view.KeyEvent.KEYCODE_C -> {
                // Not a selection → 'c' opens the camera (copy is only
                // for an active selection, see the multi-select branch).
                attachFile(ATTACHMENT_CHOICE_TAKE_PHOTO);
                binding.textinput.requestFocus(); // back to compose
            }
            case android.view.KeyEvent.KEYCODE_E -> {
                if (invokeBubbleAction(m, R.id.correct_message)) {
                    binding.textinput.requestFocus(); // edit the message
                }
            }
            case android.view.KeyEvent.KEYCODE_D -> invokeBubbleAction(m, R.id.delete_message);
            case android.view.KeyEvent.KEYCODE_A -> {
                // Use the new big in-line emoji picker for reactions (not the
                // small dialog), but only when the message can be reacted to.
                if (isBubbleActionAvailable(m, R.id.action_add_reaction)) {
                    openReactionPicker(m);
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Voice-note keyboard shortcuts, gated by context:
     *  - while recording (locked): P pauses; while paused: P plays / pauses the
     *    preview, and R / V resume recording;
     *  - while recording or paused: D cancel, O toggle one-time, S/Space/Enter send;
     *  - while a voice note is playing in the list (and not typing): P cycles speed;
     *  - on a focused bubble (not typing): V starts the (locked) recorder.
     * Returns true when consumed. Hosted by the activity's dispatchKeyEvent so
     * it works regardless of which view holds focus.
     */
    public boolean handleVoiceShortcut(final android.view.KeyEvent event) {
        if (binding == null || event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
            return false;
        }
        if (!new eu.siacs.conversations.AppSettings(requireContext()).isKeyboardShortcuts()) {
            return false;
        }
        final int keyCode = event.getKeyCode();
        final var vr = binding.voiceRecordingView;
        if (vr.isRecording()) {
            final boolean paused = vr.getCurrentState()
                    == eu.siacs.conversations.ui.widget.VoiceRecordingView.State.PAUSED;
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_P -> {
                    if (paused) {
                        // Paused: P plays / pauses the recorded-so-far preview.
                        vr.togglePreviewPlayback();
                    }
                    // While recording, P does nothing (swallowed) — Space / v
                    // pause. P stays reserved for the paused preview so a stray
                    // 'p' can't accidentally pause an active recording.
                }
                case android.view.KeyEvent.KEYCODE_SPACE -> {
                    // Space toggles pause/resume while recording / paused — a
                    // safe, reachable pause key that deliberately does NOT send.
                    // (V sends now; see the send case below.)
                    vr.togglePauseResume();
                }
                case android.view.KeyEvent.KEYCODE_R -> {
                    // R resumes recording from the paused / preview state
                    // (no-op while already recording).
                    if (paused) {
                        vr.togglePauseResume();
                    }
                }
                case android.view.KeyEvent.KEYCODE_D -> vr.cancelRecording();
                case android.view.KeyEvent.KEYCODE_O -> handleOneTimeVoiceToggle();
                case android.view.KeyEvent.KEYCODE_V,
                        android.view.KeyEvent.KEYCODE_S,
                        android.view.KeyEvent.KEYCODE_ENTER,
                        android.view.KeyEvent.KEYCODE_NUMPAD_ENTER,
                        android.view.KeyEvent.KEYCODE_DPAD_CENTER -> {
                    // Send. The same 'v' that started the recording now sends it
                    // (press v to record, press v again to send). Space is NOT
                    // here — it pauses/resumes so it can't fire a send by accident.
                    // Same minimum-length guard as the touch release: a sub-1s
                    // recording is treated as accidental — cancel and show the
                    // hint instead of sending.
                    if (vr.isTooShort()) {
                        vr.cancelRecording();
                        Toast.makeText(requireContext(),
                                R.string.voice_record_hint,
                                Toast.LENGTH_SHORT).show();
                    } else {
                        sendVoiceNote();
                    }
                }
                default -> {
                    // Swallow every other key while recording so nothing leaks
                    // into the (hidden) compose field or the bubble list.
                }
            }
            return true;
        }
        // Below here, never hijack keys while typing in the compose field.
        if (binding.textinput.hasFocus()) {
            return false;
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_P) {
            // 'p' cycles the playback speed ONLY when the HIGHLIGHTED bubble is a
            // voice note (playing, paused, or finished) — play/pause is
            // Space/Enter. If the highlight is on anything else, fall through so
            // 'p' does its normal job (ping), even while a voice note happens to
            // be playing in the background.
            final Message highlighted = selectedKeyNavMessage();
            if (highlighted != null && isPlayableVoiceNote(highlighted)) {
                messageListAdapter.cyclePlaybackSpeedForMessage(highlighted);
                return true;
            }
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_V && binding.messagesView.hasFocus()) {
            if (blockRecordingForOtherVoiceNote()) {
                return true;
            }
            if (vr.startRecording()) {
                vr.lockRecording();
                // Match the touch slide-to-lock path: show the send icon.
                binding.textSendButton.setImageResource(R.drawable.ic_send_24dp);
            }
            // Focus is moved to the recorder view by onRecordingStarted (so no
            // keystrokes reach the hidden compose field and the window root
            // doesn't light up).
            return true;
        }
        // 0 / b launch voice-to-text, the same action as the compose-bar mic
        // icon (launchVoiceToText). Available regardless of the voice-to-text
        // setting (unlike the icon) — the shortcut is always live. Gated only on
        // a focused message list so it never steals a literal "0"/"b" the user
        // is typing (the compose-focus guard above already covers the input).
        if ((keyCode == android.view.KeyEvent.KEYCODE_0
                        || keyCode == android.view.KeyEvent.KEYCODE_B)
                && binding.messagesView.hasFocus()) {
            // Move focus to the compose field BEFORE launching: this clears the
            // message-list bubble highlight and means the transcription lands in
            // a focused input, so Enter sends it straight away once dictation
            // returns (the result is inserted at the cursor in onActivityResult).
            binding.textinput.requestFocus();
            launchVoiceToText();
            return true;
        }
        return false;
    }

    /** Click a selection-bar action button if it's visible (= offered for the
     *  current selection). Returns true when clicked. */
    private boolean clickSelectionBarIfVisible(final int viewId) {
        final View v = requireActivity().findViewById(viewId);
        if (v != null && v.getVisibility() == View.VISIBLE && v.isEnabled()) {
            v.performClick();
            return true;
        }
        return false;
    }

    /** A bubble the keyboard cursor may land on — i.e. a selectable message
     *  (skips date/status/call separators, deleted, and undecryptable rows,
     *  the same set long-press selection allows). */
    private boolean isQuotablePosition(final int pos) {
        if (binding == null || pos < 0 || pos >= binding.messagesView.getCount()) {
            return false;
        }
        if (!(binding.messagesView.getItemAtPosition(pos) instanceof Message)) {
            return false;
        }
        return isSelectableMessage(pos);
    }

    /** Next quotable bubble position from {@code from} in {@code dir} (+1/-1), or -1. */
    private int nextQuotablePosition(final int from, final int dir) {
        if (binding == null) {
            return -1;
        }
        final int count = binding.messagesView.getCount();
        for (int p = from + dir; p >= 0 && p < count; p += dir) {
            if (isQuotablePosition(p)) {
                return p;
            }
        }
        return -1;
    }

    /** A row the arrow keys may LAND on: any real message bubble — including ones
     *  no message action applies to (deleted, undecryptable, call logs). Unlike
     *  {@link #isQuotablePosition} this does NOT skip those; only the date/status
     *  separator headers are skipped. Per-message letter shortcuts stay gated by
     *  isQuotablePosition (via selectedKeyNavMessage), so they no-op when a
     *  non-actionable bubble is highlighted. */
    private boolean isNavigablePosition(final int pos) {
        if (binding == null || pos < 0 || pos >= binding.messagesView.getCount()) {
            return false;
        }
        return binding.messagesView.getItemAtPosition(pos) instanceof Message m
                && m.getType() != Message.TYPE_STATUS;
    }

    /** Next navigable bubble position from {@code from} in {@code dir} (+1/-1), or -1. */
    private int nextNavigablePosition(final int from, final int dir) {
        if (binding == null) {
            return -1;
        }
        final int count = binding.messagesView.getCount();
        for (int p = from + dir; p >= 0 && p < count; p += dir) {
            if (isNavigablePosition(p)) {
                return p;
            }
        }
        return -1;
    }

    /** Last navigable bubble in the list (the entry point when leaving the
     *  compose field upwards), or -1. Lands on any real bubble — calls /
     *  deleted / undecryptable included; only separator headers are skipped. */
    private int lastNavigablePosition() {
        if (binding == null) {
            return -1;
        }
        for (int p = binding.messagesView.getCount() - 1; p >= 0; p--) {
            if (isNavigablePosition(p)) {
                return p;
            }
        }
        return -1;
    }

    /** The position arrow nav / Enter should act on: the highlighted bubble's
     *  position when one is set (survives touch-mode resets that wipe the
     *  ListView's own selection), else the ListView's selected position. */
    private int currentNavPosition() {
        final String navUuid =
                messageListAdapter != null ? messageListAdapter.getNavSelectedUuid() : null;
        final int navPos = positionOfMessage(navUuid);
        if (navPos >= 0) {
            return navPos;
        }
        return binding.messagesView.getSelectedItemPosition();
    }

    /** Index of {@code uuid} in the live message list, or -1. */
    private int positionOfMessage(final String uuid) {
        if (uuid == null) {
            return -1;
        }
        synchronized (this.messageList) {
            for (int i = 0; i < messageList.size(); i++) {
                if (uuid.equals(messageList.get(i).getUuid())) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Re-point the ListView's D-pad selection at the currently highlighted
     *  bubble (the adapter's nav uuid). The selection position is lost while
     *  another activity is in front, so on return Up/Down would otherwise start
     *  from the bottom instead of the highlight. No-op when nothing is
     *  highlighted. */
    private void restoreNavSelection() {
        if (binding == null || messageListAdapter == null) {
            return;
        }
        final String navUuid = messageListAdapter.getNavSelectedUuid();
        if (navUuid == null) {
            return;
        }
        // A highlight is present → Back must clear it first (drop to input),
        // then a second Back leaves the chat. Enable immediately — independent
        // of the list being repopulated yet (e.g. after returning from the
        // background / lock screen, where the post below may not find the row).
        navSelectionBackCallback.setEnabled(true);
        binding.messagesView.post(() -> {
            // The recorder (e.g. a restored voice note) owns focus — don't steal
            // it back to the list or highlight a bubble.
            if (binding == null || binding.voiceRecordingView.isRecording()) {
                return;
            }
            int found = -1;
            synchronized (this.messageList) {
                for (int i = 0; i < messageList.size(); i++) {
                    if (navUuid.equals(messageList.get(i).getUuid())) {
                        found = i;
                        break;
                    }
                }
            }
            if (found >= 0) {
                binding.messagesView.requestFocus();
                selectBubbleAt(found);
                navSelectionBackCallback.setEnabled(true);
            }
        });
    }

    /** Move the list selection to {@code pos} and highlight only that bubble. */
    /**
     * Hold the list visually still across the focus gain that a tap-to-highlight
     * triggers. With stackFromBottom, gaining focus re-aligns the freshly
     * selected row (yanking an already-visible bubble to the top), which
     * setSelection/setSelectionFromTop can't prevent. Correct the scroll in
     * onPreDraw — after layout, before draw — so the corrected position is what
     * actually paints (no visible flicker). scrollListBy moves the list without
     * disturbing the selection, so keyboard nav still has its anchor.
     */
    private void holdSelectionStill(final int pos, final int desiredTop) {
        if (binding == null) {
            return;
        }
        final ListView lv = binding.messagesView;
        final android.view.ViewTreeObserver.OnPreDrawListener[] holder =
                new android.view.ViewTreeObserver.OnPreDrawListener[1];
        final int[] frames = {0};
        holder[0] = () -> {
            boolean remove = binding == null;
            if (binding != null) {
                final View row = lv.getChildAt(pos - lv.getFirstVisiblePosition());
                if (row != null) {
                    final int delta = row.getTop() - desiredTop;
                    if (delta != 0) {
                        lv.scrollListBy(delta);
                    } else {
                        remove = true;
                    }
                }
                // Safety cap: never keep the listener alive indefinitely.
                if (++frames[0] >= 5) {
                    remove = true;
                }
            }
            if (remove) {
                lv.getViewTreeObserver().removeOnPreDrawListener(holder[0]);
            }
            return true;
        };
        lv.getViewTreeObserver().addOnPreDrawListener(holder[0]);
    }

    private void selectBubbleAt(final int pos) {
        if (binding == null) {
            return;
        }
        // Don't jump-scroll a bubble that's already fully in view. Plain
        // setSelection() re-aligns the ListView's selection; on the FIRST
        // highlight that pairs with requestFocusFromTouch() pulling the list out
        // of touch mode, and together they shift a bubble that never needed to
        // move (later taps, once the list is focused, don't shift). If the
        // target row is laid out and already sits below the toolbar/date-pill
        // clearance, pin it exactly where it is (same condition under which
        // ensureSelectionBelowToolbar leaves it alone); otherwise fall back to
        // setSelection() and let ensureSelectionBelowToolbar scroll a hidden or
        // under-toolbar bubble into view.
        final int clearance = Math.max(0, toolbarClearancePx()) + datePillClearancePx();
        final int firstVisible = binding.messagesView.getFirstVisiblePosition();
        final View targetRow = binding.messagesView.getChildAt(pos - firstVisible);
        if (targetRow != null && targetRow.getTop() >= clearance) {
            binding.messagesView.setSelectionFromTop(pos, targetRow.getTop());
        } else {
            binding.messagesView.setSelection(pos);
        }
        final Object item = binding.messagesView.getItemAtPosition(pos);
        final boolean isMessage = item instanceof Message;
        messageListAdapter.setNavSelectedUuid(isMessage ? ((Message) item).getUuid() : null);
        // While a bubble is highlighted, the first Back un-highlights it (via
        // navSelectionBackCallback → exitBubbleNavigation); the next Back leaves.
        navSelectionBackCallback.setEnabled(isMessage);
        messageListAdapter.notifyDataSetChanged();
        // The list extends under the (overlaying) toolbar, so a top bubble can
        // land hidden beneath it. Re-check after layout — and again shortly
        // after, because media (photo/video) bubbles load asynchronously and
        // grow/shift their position once the image arrives, which would
        // otherwise re-bury the bubble under the toolbar.
        binding.messagesView.post(this::ensureSelectionBelowToolbar);
        binding.messagesView.postDelayed(this::ensureSelectionBelowToolbar, 120);
        binding.messagesView.postDelayed(this::ensureSelectionBelowToolbar, 320);
        // Media bubbles can finish loading (and grow) well after 320ms,
        // pushing the highlighted bubble back under the toolbar with no further
        // re-check — extend the window so a slow image still lands in view.
        binding.messagesView.postDelayed(this::ensureSelectionBelowToolbar, 600);
        binding.messagesView.postDelayed(this::ensureSelectionBelowToolbar, 1000);
    }

    private void ensureSelectionBelowToolbar() {
        // Posted with delays up to 1s — the chat can be closed (Back) in that
        // window, detaching the fragment while binding is briefly still set.
        if (binding == null || !isAdded()) {
            return;
        }
        final int pos = binding.messagesView.getSelectedItemPosition();
        if (pos == android.widget.AdapterView.INVALID_POSITION) {
            return;
        }
        // The usable top: just below the toolbar when it overlaps the list,
        // otherwise the list's own top (0). Don't bail when there's no overlap —
        // a tall bubble selected near the bottom (stackFromBottom anchors it at
        // the bottom) gets its top pushed off the top of the viewport and still
        // needs scrolling into view. Reserve the floating date pill's band too,
        // so a jumped-to / highlighted bubble lands BELOW the pill instead of
        // under it.
        final int clearance = Math.max(0, toolbarClearancePx()) + datePillClearancePx();
        final int first = binding.messagesView.getFirstVisiblePosition();
        final View row = binding.messagesView.getChildAt(pos - first);
        // Not laid out (scrolled off), or its top is above the usable top → pin
        // its top there so the whole bubble is brought into view.
        if (row == null || row.getTop() < clearance) {
            binding.messagesView.setSelectionFromTop(pos, clearance);
        }
    }

    /** First message whose TOP sits below the toolbar + date-pill band — i.e.
     *  the first FULLY visible bubble. D-pad Down from a scrolled position uses
     *  this so it doesn't land on an item half-hidden under the title/pill. */
    private int firstFullyVisiblePosition() {
        if (binding == null) {
            return -1;
        }
        final var list = binding.messagesView;
        final int clearance = Math.max(0, toolbarClearancePx()) + datePillClearancePx();
        final int first = list.getFirstVisiblePosition();
        for (int i = 0; i < list.getChildCount(); i++) {
            final View child = list.getChildAt(i);
            if (child != null && child.getTop() >= clearance) {
                return first + i;
            }
        }
        return first;
    }

    /** Vertical band the floating date pill occupies (its height + the 8dp rest
     *  gap + a little spacing), so we can keep a jumped-to bubble below it. */
    private int datePillClearancePx() {
        if (binding == null) {
            return 0;
        }
        // Use the view's own resources, not the fragment's getResources()
        // (which calls requireContext() and crashes if we're detached).
        final float density =
                binding.dateHeaderPill.getResources().getDisplayMetrics().density;
        final int measured = binding.dateHeaderPill.getHeight();
        final int pillH = measured > 0 ? measured : (int) (28 * density);
        return pillH + (int) (16 * density);
    }

    /** Inset the message list below the toolbar (clipToPadding keeps the chat
     *  wallpaper showing under it). Idempotent; safe to call repeatedly. */
    private void applyToolbarTopPadding() {
        if (binding == null) {
            return;
        }
        final int clearance = toolbarClearancePx();
        final var lv = binding.messagesView;
        if (clearance > 0 && lv.getPaddingTop() != clearance) {
            lv.setPadding(lv.getPaddingLeft(), clearance,
                    lv.getPaddingRight(), lv.getPaddingBottom());
        }
    }

    /** Height (in the message list's coordinate space) obscured by the toolbar
     *  overlaying the top of the list, or 0 when nothing overlaps. */
    private int toolbarClearancePx() {
        final Activity activity = getActivity();
        final View toolbar = activity == null ? null : activity.findViewById(R.id.toolbar);
        if (toolbar == null || binding == null) {
            return 0;
        }
        final int[] toolbarLoc = new int[2];
        toolbar.getLocationOnScreen(toolbarLoc);
        final int[] listLoc = new int[2];
        binding.messagesView.getLocationOnScreen(listLoc);
        return Math.max(0, (toolbarLoc[1] + toolbar.getHeight()) - listLoc[1]);
    }

    /** Tap the focused bubble's primary action view (open media / download /
     *  "check size" / play audio / open url-preview), mirroring a finger tap. */
    private boolean clickFocusedBubble() {
        if (binding == null) {
            return false;
        }
        final int pos = currentNavPosition();
        final Message focused = (pos >= 0 && pos < messageList.size())
                ? messageList.get(pos) : null;
        final View row = binding.messagesView.getChildAt(
                pos - binding.messagesView.getFirstVisiblePosition());

        // Voice note highlighted: Enter toggles ITS player (play / pause). Gated on
        // the focused MESSAGE being a playable voice note, so a non-audio bubble can
        // never start playback (previously a stray play_pause / mis-resolved row
        // could play "some other voice note").
        if (row != null && isPlayableVoiceNote(focused)) {
            final View playPause = row.findViewById(R.id.play_pause);
            if (playPause != null
                    && playPause.getVisibility() == View.VISIBLE
                    && playPause.hasOnClickListeners()) {
                playPause.performClick();
                return true;
            }
            return false;
        }

        // Anything else: Enter performs only the bubble's own non-audio action and
        // must not start audio. A voice note playing elsewhere keeps playing — only
        // selecting another voice note (handled above) replaces it.

        // Reply bubble: Enter/Space jumps to the quoted message and moves the
        // keyboard highlight onto it, exactly like tapping the quote does.
        if (focused != null && messageListAdapter != null) {
            final Message original = messageListAdapter.resolveQuotedOriginal(focused);
            if (original != null) {
                jumpToNavSelectedMessage(original);
                return true;
            }
        }
        if (row == null) {
            return false;
        }
        // A plain text bubble whose whole body is a single URL: Enter/Space opens
        // it, exactly like tapping the link (reuses the URL span's open logic).
        if (focused != null
                && focused.getType() == Message.TYPE_TEXT
                && !focused.isGeoUri()
                && !focused.treatAsDownloadable()) {
            final View bodyView = row.findViewById(R.id.message_body);
            if (bodyView instanceof android.widget.TextView tv && openSingleUrlSpan(tv)) {
                return true;
            }
        }
        // play_pause intentionally excluded here: audio is handled above, and a
        // non-voice-note bubble must not trigger playback.
        final int[] actionViewIds = {
            R.id.download_button,
            R.id.message_image,
            R.id.url_preview_card_image,
            R.id.message_box
        };
        for (final int id : actionViewIds) {
            final View view = row.findViewById(id);
            if (view != null
                    && view.getVisibility() == View.VISIBLE
                    && view.hasOnClickListeners()) {
                view.performClick();
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the message is a downloaded, playable voice note — audio mime with a
     * known duration (runtime &gt; 0), i.e. the bubble actually shows the audio
     * player / play-pause. Used to gate Enter-to-play so only a highlighted voice
     * note starts audio.
     */
    private boolean isPlayableVoiceNote(final Message message) {
        if (message == null) {
            return false;
        }
        final String mime = message.getMimeType();
        final boolean audio = mime != null
                && (mime.startsWith("audio/") || mime.equals("application/ogg"));
        return audio
                && !message.treatAsDownloadable()
                && message.getFileParams().runtime > 0;
    }

    /** If the text view holds exactly one URL (one URL span), open it via the
     *  span's own click handler (same intent/handling as tapping the link),
     *  regardless of any surrounding text. Returns true when it opened
     *  something. Messages with zero or multiple links are left alone. */
    private boolean openSingleUrlSpan(final android.widget.TextView tv) {
        final CharSequence cs = tv.getText();
        if (!(cs instanceof android.text.Spanned spanned)) {
            return false;
        }
        final android.text.style.URLSpan[] spans =
                spanned.getSpans(0, spanned.length(), android.text.style.URLSpan.class);
        if (spans.length != 1) {
            return false;
        }
        spans[0].onClick(tv);
        return true;
    }

    /** Highlight a dialog's positive button once it's shown (after layout, so it
     *  sticks) — keyboard-ready instead of the half-drawn no-selection state. */
    private static void focusPositiveOnShow(final androidx.appcompat.app.AlertDialog dialog) {
        dialog.setOnShowListener(d -> {
            final var pos = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            if (pos != null) {
                pos.requestFocus();
            }
        });
    }

    /** Clear the keyboard-navigation bubble highlight (e.g. on return to input). */
    private void clearNavHighlight() {
        if (messageListAdapter == null) {
            return;
        }
        messageListAdapter.setNavSelectedUuid(null);
        messageListAdapter.notifyDataSetChanged();
    }

    /** Back while a bubble is keyboard-selected: jump to the bottom and put the
     *  cursor back in the compose field (a second Back then leaves the chat). */
    private void exitBubbleNavigation() {
        navSelectionBackCallback.setEnabled(false);
        if (binding == null || messageListAdapter == null) {
            return;
        }
        // First Back just clears the highlight and stays in the chat; a second
        // Back (no callback left enabled) then leaves it.
        messageListAdapter.setNavSelectedUuid(null);
        messageListAdapter.notifyDataSetChanged();
        // Drop the keyboard focus back into the compose field so the user can
        // type straight away (matches the method's intent).
        binding.textinput.requestFocus();
    }

    private void quoteMessage(Message message) {
        final String senderName = UIHelper.getMessageDisplayName(message);
        final String quoteBody = MessageUtils.prepareQuote(message);
        showQuotePreview(senderName, quoteBody, message);
        binding.textinput.requestFocus();
        InputMethodManager inputMethodManager =
                (InputMethodManager)
                        requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (inputMethodManager != null) {
            inputMethodManager.showSoftInput(
                    binding.textinput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void showQuotePreview(final String senderName, final String quoteBody,
            final Message message) {
        pendingQuoteText = quoteBody;
        replyBackCallback.setEnabled(true);
        binding.quotePreview.setVisibility(View.VISIBLE);
        binding.quotePreviewText.setText(quoteBody);
        if (senderName != null && !senderName.isEmpty()) {
            binding.quotePreviewSender.setVisibility(View.VISIBLE);
            binding.quotePreviewSender.setText(senderName);
        } else {
            binding.quotePreviewSender.setVisibility(View.GONE);
        }
        if (message != null && message.isViewOnce()) {
            // View-once: just the "One-time view · Photo"/"Video" text, no media icon.
            binding.quotePreviewMediaIcon.setVisibility(View.GONE);
        } else if (message != null && message.isFileOrImage()) {
            final String mime = message.getMimeType();
            binding.quotePreviewMediaIcon.setVisibility(View.VISIBLE);
            if (mime != null && mime.startsWith("image/")) {
                binding.quotePreviewMediaIcon.setImageResource(R.drawable.ic_image_24dp);
                if (quoteBody.isEmpty()) {
                    binding.quotePreviewText.setText(
                            UIHelper.getFileDescriptionString(requireContext(), message));
                }
            } else if (mime != null && mime.startsWith("video/")) {
                binding.quotePreviewMediaIcon.setImageResource(R.drawable.ic_videocam_24dp);
                if (quoteBody.isEmpty()) {
                    binding.quotePreviewText.setText(
                            UIHelper.getFileDescriptionString(requireContext(), message));
                }
            } else if (mime != null && mime.startsWith("audio/")) {
                binding.quotePreviewMediaIcon.setImageResource(R.drawable.ic_mic_24dp);
                if (quoteBody.isEmpty()) {
                    binding.quotePreviewText.setText(
                            UIHelper.getFileDescriptionString(requireContext(), message));
                }
            } else {
                binding.quotePreviewMediaIcon.setImageResource(R.drawable.ic_attach_file_24dp);
                if (quoteBody.isEmpty()) {
                    binding.quotePreviewText.setText(
                            UIHelper.getFileDescriptionString(requireContext(), message));
                }
            }
        } else {
            binding.quotePreviewMediaIcon.setVisibility(View.GONE);
        }
        binding.quotePreviewCancel.setOnClickListener(v -> clearQuotePreview());
    }

    private void clearQuotePreview() {
        pendingQuoteText = null;
        replyBackCallback.setEnabled(false);
        binding.quotePreview.setVisibility(View.GONE);
    }

    /**
     * Type-to-compose: when a printing key is pressed while the compose field
     * isn't focused (e.g. focus is on a message bubble or the list), focus it
     * and seed the typed character — so you can just start typing from anywhere
     * in the chat. Returns true when consumed. Hosted by the activity's
     * dispatchKeyEvent.
     */
    // Whether descendant is the ancestor itself or anywhere beneath it.
    private static boolean isDescendantOf(final View ancestor, final View descendant) {
        if (ancestor == null || descendant == null) {
            return false;
        }
        if (ancestor == descendant) {
            return true;
        }
        android.view.ViewParent p = descendant.getParent();
        while (p != null) {
            if (p == ancestor) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    /**
     * Hardware-keyboard 'k' opens the conversation overflow (kebab) menu while the
     * user is navigating the chat with the keyboard — the message list has focus or
     * a bubble is highlighted — and is not typing a message. Returns true when
     * consumed (so 'k' isn't seeded into the compose field by type-to-compose).
     */
    public boolean handleKebabShortcut(final android.view.KeyEvent event) {
        if (binding == null || event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
            return false;
        }
        if (!new eu.siacs.conversations.AppSettings(requireContext()).isKeyboardShortcuts()) {
            return false;
        }
        if (event.getKeyCode() != android.view.KeyEvent.KEYCODE_K
                || event.isCtrlPressed()
                || event.isAltPressed()
                || event.isMetaPressed()) {
            return false;
        }
        // Never steal 'k' while typing a message / searching the emoji picker.
        if (binding.textinput != null && binding.textinput.hasFocus()) {
            return false;
        }
        if (binding.emojiPicker.getVisibility() == View.VISIBLE
                && binding.emojiPicker.hasFocus()) {
            return false;
        }
        // Only while the chat is the surface being navigated: the message list has
        // focus, or a bubble is keyboard-highlighted.
        final boolean navActive =
                messageListAdapter != null && messageListAdapter.getNavSelectedUuid() != null;
        if (!binding.messagesView.hasFocus() && !navActive) {
            return false;
        }
        final var activity = getActivity();
        if (activity == null) {
            return false;
        }
        activity.openOptionsMenu();
        return true;
    }

    public boolean focusComposeWithTypedKey(final android.view.KeyEvent event) {
        if (binding == null || binding.textinput == null) {
            return false;
        }
        if (!new eu.siacs.conversations.AppSettings(requireContext()).isKeyboardShortcuts()) {
            return false;
        }
        if (binding.textinput.getVisibility() != View.VISIBLE
                || !binding.textinput.isEnabled()) {
            return false;
        }
        // Already in the field → let it type normally.
        if (binding.textinput.hasFocus()) {
            return false;
        }
        // Emoji picker open and focus is inside it (grid / buttons, not the
        // search field) → typing belongs to the emoji search filter, not the
        // chat compose field.
        if (binding.emojiPicker.getVisibility() == View.VISIBLE
                && binding.emojiPicker.hasFocus()) {
            return binding.emojiPicker.typeToSearch(event);
        }
        // While a bubble is keyboard-selected, letters are message shortcuts
        // (r/f/c/e/d/a/s), not compose input.
        if (binding.messagesView.hasFocus()) {
            return false;
        }
        if (event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed()) {
            return false;
        }
        final int keyCode = event.getKeyCode();
        if (keyCode == android.view.KeyEvent.KEYCODE_SPACE || !event.isPrintingKey()) {
            return false;
        }
        final int unicodeChar = event.getUnicodeChar();
        if (unicodeChar == 0
                || (unicodeChar & android.view.KeyCharacterMap.COMBINING_ACCENT) != 0) {
            return false;
        }
        binding.textinput.requestFocus();
        binding.textinput.append(String.valueOf((char) unicodeChar));
        return true;
    }

    /**
     * A touch scroll (swipe) drops the message list out of D-pad focus, so a
     * following arrow / shortcut key would otherwise miss the list's key
     * listener entirely (and fall through to compose-typing, which ignores
     * arrows). When a bubble is still highlighted, re-focus the list so the key
     * reaches it. Returns false (doesn't consume) — the same event then
     * dispatches to the now-focused list. Hosted by the activity's
     * dispatchKeyEvent, ahead of focusComposeWithTypedKey.
     */
    public boolean refocusMessageListIfNavActive(final android.view.KeyEvent event) {
        if (binding == null || event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
            return false;
        }
        if (binding.textinput.hasFocus() || binding.messagesView.hasFocus()) {
            return false;
        }
        if (messageListAdapter == null || messageListAdapter.getNavSelectedUuid() == null) {
            return false;
        }
        if (!isBubbleNavKey(event.getKeyCode())) {
            return false;
        }
        binding.messagesView.requestFocus();
        return false; // not consumed — the event now reaches the focused list
    }

    private static boolean isBubbleNavKey(final int keyCode) {
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
            case android.view.KeyEvent.KEYCODE_ENTER:
            case android.view.KeyEvent.KEYCODE_SPACE:
            case android.view.KeyEvent.KEYCODE_R:
            case android.view.KeyEvent.KEYCODE_F:
            case android.view.KeyEvent.KEYCODE_C:
            case android.view.KeyEvent.KEYCODE_E:
            case android.view.KeyEvent.KEYCODE_D:
            case android.view.KeyEvent.KEYCODE_A:
            case android.view.KeyEvent.KEYCODE_S:
            case android.view.KeyEvent.KEYCODE_P:
                return true;
            default:
                return false;
        }
    }

    private static String formatQuotePrefix(String text) {
        text = QuoteHelper.replaceAltQuoteCharsInText(text);
        return text
                .replaceAll("(^|\n)(" + QuoteHelper.QUOTE_CHAR + ")", "$1$2$2")
                .replaceAll("(^|\n)(?!" + QuoteHelper.QUOTE_CHAR + ")(.*)", "$1> $2");
    }

    @Override
    public void onCreateContextMenu(@NonNull ContextMenu menu, View v, ContextMenuInfo menuInfo) {
        if (multiSelectMode) {
            if (contextMenuFromActionMode) {
                contextMenuFromActionMode = false;
                v.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0));
                synchronized (this.messageList) {
                    super.onCreateContextMenu(menu, v, menuInfo);
                    populateContextMenu(menu);
                    restrictContextMenuIfNotParticipating(menu);
                    // Hide "Add reaction" — it's already an icon in the action bar
                    final MenuItem reactionItem = menu.findItem(R.id.action_add_reaction);
                    if (reactionItem != null) {
                        reactionItem.setVisible(false);
                    }
                    showContextMenuDialog(menu);
                    menu.clear();
                }
            }
            return;
        }
        v.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0));
        synchronized (this.messageList) {
            super.onCreateContextMenu(menu, v, menuInfo);
            if (contextMenuFromFileDeleted) {
                // Long-press on a "File deleted" row — selectedMessage
                // was already set by the caller; ignore any menuInfo
                // the framework might supply for an unrelated position.
                contextMenuFromFileDeleted = false;
                if (this.selectedMessage != null) {
                    populateContextMenu(menu);
                    restrictContextMenuIfNotParticipating(menu);
                    showContextMenuDialog(menu);
                    menu.clear();
                }
            } else if (menuInfo instanceof AdapterView.AdapterContextMenuInfo acmi) {
                this.selectedMessage = this.messageList.get(acmi.position);
                populateContextMenu(menu);
                restrictContextMenuIfNotParticipating(menu);
                showContextMenuDialog(menu);
                menu.clear();
            }
        }
    }

    private void showContextMenuDialog(final ContextMenu menu) {
        final java.util.List<CharSequence> titles = new java.util.ArrayList<>();
        final java.util.List<Integer> itemIds = new java.util.ArrayList<>();
        for (int i = 0; i < menu.size(); i++) {
            final MenuItem item = menu.getItem(i);
            if (item.isVisible()) {
                titles.add(item.getTitle());
                itemIds.add(item.getItemId());
            }
        }
        if (titles.isEmpty()) return;
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.message_options)
                .setItems(titles.toArray(new CharSequence[0]), (dialog, which) -> {
                    final int id = itemIds.get(which);
                    final MenuItem fakeItem = new android.view.MenuItem() {
                        public int getItemId() { return id; }
                        public int getGroupId() { return 0; }
                        public int getOrder() { return 0; }
                        public MenuItem setTitle(CharSequence t) { return this; }
                        public MenuItem setTitle(int t) { return this; }
                        public CharSequence getTitle() { return titles.get(which); }
                        public MenuItem setTitleCondensed(CharSequence t) { return this; }
                        public CharSequence getTitleCondensed() { return null; }
                        public MenuItem setIcon(android.graphics.drawable.Drawable i) { return this; }
                        public MenuItem setIcon(int i) { return this; }
                        public android.graphics.drawable.Drawable getIcon() { return null; }
                        public MenuItem setIntent(android.content.Intent i) { return this; }
                        public android.content.Intent getIntent() { return null; }
                        public MenuItem setShortcut(char n, char a) { return this; }
                        public MenuItem setNumericShortcut(char n) { return this; }
                        public char getNumericShortcut() { return 0; }
                        public MenuItem setAlphabeticShortcut(char a) { return this; }
                        public char getAlphabeticShortcut() { return 0; }
                        public MenuItem setCheckable(boolean c) { return this; }
                        public boolean isCheckable() { return false; }
                        public MenuItem setChecked(boolean c) { return this; }
                        public boolean isChecked() { return false; }
                        public MenuItem setVisible(boolean v) { return this; }
                        public boolean isVisible() { return true; }
                        public MenuItem setEnabled(boolean e) { return this; }
                        public boolean isEnabled() { return true; }
                        public boolean hasSubMenu() { return false; }
                        public android.view.SubMenu getSubMenu() { return null; }
                        public MenuItem setOnMenuItemClickListener(OnMenuItemClickListener l) { return this; }
                        public android.view.ContextMenu.ContextMenuInfo getMenuInfo() { return null; }
                        public void setShowAsAction(int a) {}
                        public MenuItem setShowAsActionFlags(int a) { return this; }
                        public MenuItem setActionView(android.view.View v) { return this; }
                        public MenuItem setActionView(int r) { return this; }
                        public android.view.View getActionView() { return null; }
                        public MenuItem setActionProvider(android.view.ActionProvider p) { return this; }
                        public android.view.ActionProvider getActionProvider() { return null; }
                        public boolean expandActionView() { return false; }
                        public boolean collapseActionView() { return false; }
                        public boolean isActionViewExpanded() { return false; }
                        public MenuItem setOnActionExpandListener(OnActionExpandListener l) { return this; }
                    };
                    onContextItemSelected(fakeItem);
                    exitMultiSelectMode();
                })
                .show();
    }

    private static boolean isAckedModerationDisclaimer() {
        return ackModeration.isAfter(Instant.now());
    }

    private void populateContextMenu(final Menu menu) {
        final Message m = this.selectedMessage;
        final Transferable t = m.getTransferable();
        if (m.getType() != Message.TYPE_STATUS && m.getType() != Message.TYPE_RTP_SESSION) {

            if (m.getEncryption() == Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE
                    || m.getEncryption() == Message.ENCRYPTION_AXOLOTL_FAILED) {
                return;
            }

            if (m.getStatus() == Message.STATUS_RECEIVED
                    && t != null
                    && (t.getStatus() == Transferable.STATUS_CANCELLED
                            || t.getStatus() == Transferable.STATUS_FAILED)) {
                return;
            }

            // "File deleted" rows get a streamlined two-item menu —
            // Download (file type) (if the file still lives on the remote
            // host) and Delete. The full menu has many entries that don't
            // make sense once the local file is gone. A *viewed* view-once
            // (empty body) is excluded — it's a reactable/replyable tombstone,
            // not a plain file-deleted row.
            if (m.isFileOrImage() && m.isDeleted()
                    && !(m.isViewOnce() && android.text.TextUtils.isEmpty(m.getBody()))) {
                requireActivity().getMenuInflater().inflate(R.menu.message_context, menu);
                if (menu instanceof ContextMenu) ((ContextMenu) menu).setHeaderTitle(R.string.message_options);
                for (int i = 0; i < menu.size(); i++) {
                    menu.getItem(i).setVisible(false);
                }
                if (m.hasFileOnRemoteHost()) {
                    final MenuItem dl = menu.findItem(R.id.download_file);
                    if (dl != null) {
                        dl.setVisible(true);
                        dl.setTitle(
                                requireContext()
                                        .getString(
                                                R.string.download_x_file,
                                                UIHelper.getFileDescriptionString(
                                                        requireContext(), m)));
                    }
                }
                final MenuItem del = menu.findItem(R.id.delete_message);
                if (del != null) del.setVisible(true);
                return;
            }

            final boolean deleted = m.isDeleted();
            final boolean encrypted =
                    m.getEncryption() == Message.ENCRYPTION_DECRYPTION_FAILED
                            || m.getEncryption() == Message.ENCRYPTION_PGP;
            final boolean receiving =
                    m.getStatus() == Message.STATUS_RECEIVED
                            && (t instanceof JingleFileTransferConnection
                                    || t instanceof HttpDownloadConnection);
            requireActivity().getMenuInflater().inflate(R.menu.message_context, menu);
            if (menu instanceof ContextMenu) ((ContextMenu) menu).setHeaderTitle(R.string.message_options);
            final MenuItem addReaction = menu.findItem(R.id.action_add_reaction);
            final MenuItem reportAndBlock = menu.findItem(R.id.action_report_and_block);
            final MenuItem openWith = menu.findItem(R.id.open_with);
            final MenuItem copyMessage = menu.findItem(R.id.copy_message);
            final MenuItem copyLink = menu.findItem(R.id.copy_link);
            final MenuItem quoteMessage = menu.findItem(R.id.quote_message);
            final MenuItem retryDecryption = menu.findItem(R.id.retry_decryption);
            final MenuItem correctMessage = menu.findItem(R.id.correct_message);
            final MenuItem shareWith = menu.findItem(R.id.share_with);
            final MenuItem sendAgain = menu.findItem(R.id.send_again);
            final MenuItem retryAsP2P = menu.findItem(R.id.send_again_as_p2p);
            final MenuItem copyUrl = menu.findItem(R.id.copy_url);
            final MenuItem downloadFile = menu.findItem(R.id.download_file);
            final MenuItem cancelTransmission = menu.findItem(R.id.cancel_transmission);
            final MenuItem deleteMessage = menu.findItem(R.id.delete_message);
            final MenuItem moderateMessage = menu.findItem(R.id.moderation);
            final MenuItem showErrorMessage = menu.findItem(R.id.show_error_message);
            final boolean unInitiatedButKnownSize = MessageUtils.unInitiatedButKnownSize(m);
            final boolean showError =
                    m.getStatus() == Message.STATUS_SEND_FAILED
                            && m.getErrorMessage() != null
                            && !Message.ERROR_MESSAGE_CANCELLED.equals(m.getErrorMessage());
            final Conversational conversational = m.getConversation();
            final var connection = conversational.getAccount().getXmppConnection();
            if (m.getStatus() == Message.STATUS_RECEIVED
                    && conversational instanceof Conversation c) {
                if (c.isWithStranger()
                        && m.getServerMsgId() != null
                        && !c.isBlocked()
                        && connection != null
                        && connection.getManager(BlockingManager.class).hasSpamReporting()) {
                    reportAndBlock.setVisible(true);
                }
            }
            if (conversational instanceof Conversation c) {
                final var singleOrOccupantId =
                        c.getMode() == Conversational.MODE_SINGLE
                                || (c.getMucOptions().occupantId()
                                        && c.getMucOptions().participating());
                final var reactionBaseConditions =
                        m.getStatus() != Message.STATUS_SEND_FAILED
                                // A *viewed* view-once (empty body) is marked
                                // "deleted" (bytes wiped) but you can still react
                                // to the tombstone. A retracted / deleted-for-me
                                // view-once has a non-empty body and behaves like
                                // any retraction — not reactable.
                                && (!m.isDeleted()
                                        || (m.isViewOnce()
                                                && android.text.TextUtils.isEmpty(m.getBody())))
                                && singleOrOccupantId;
                if (m.getStatus() != Message.STATUS_SEND_FAILED
                        && c.getMode() == Conversational.MODE_MULTI) {
                    final var mucOptions = c.getMucOptions();
                    final var restrictions = mucOptions.getReactionsRestrictions();
                    final var reactionsRemaining =
                            restrictions.reactionsPerUserRemaining(m.getReactions());
                    addReaction.setVisible(reactionBaseConditions && reactionsRemaining);
                } else {
                    addReaction.setVisible(reactionBaseConditions);
                }
                // Moderation lives in the Delete dialog now — kebab
                // entry stays hidden so users find one delete entry
                // point regardless of selection mode.
                moderateMessage.setVisible(false);
                // Private ("whispered") messages are intentionally not
                // correctable (TYPE_PRIVATE is excluded — only TYPE_TEXT).
                correctMessage.setVisible(
                        !showError
                                && m.getType() == Message.TYPE_TEXT
                                && m.isLastCorrectableMessage()
                                && singleOrOccupantId);
            } else {
                moderateMessage.setVisible(false);
                addReaction.setVisible(false);
                correctMessage.setVisible(false);
            }
            // View-once media is never forwardable / shareable, but it IS
            // quotable — the quote is sanitized to "(1) Photo"/"(1) Video"
            // (see MessageUtils.prepareQuote) so the media never leaks.
            final boolean viewOnce = m.isViewOnce();
            if (!showError
                    && isMessageSentOrReceived(m)
                    && !MessageUtils.prepareQuote(m).isEmpty()) {
                quoteMessage.setVisible(true);
            }
            final MenuItem forwardMessage = menu.findItem(R.id.forward_message);
            if (forwardMessage != null && !showError && !viewOnce) {
                forwardMessage.setVisible(true);
            }
            if (!m.isFileOrImage()
                    && !encrypted
                    && !m.isGeoUri()
                    && !m.treatAsDownloadable()
                    && !unInitiatedButKnownSize
                    && t == null) {
                copyMessage.setVisible(true);
                final var firstUri = Iterables.getFirst(Linkify.getLinks(m.getBody()), null);
                if (firstUri != null) {
                    final var scheme = firstUri.getScheme();
                    final @StringRes int resForScheme =
                            switch (scheme) {
                                case "xmpp" -> R.string.copy_jabber_id;
                                case "http", "https", "gemini" -> R.string.copy_link;
                                case "geo" -> R.string.copy_geo_uri;
                                case "tel" -> R.string.copy_telephone_number;
                                case "mailto" -> R.string.copy_email_address;
                                default -> R.string.copy_URI;
                            };
                    copyLink.setTitle(resForScheme);
                    copyLink.setVisible(true);
                } else {
                    copyLink.setVisible(false);
                }
            }
            if (m.getEncryption() == Message.ENCRYPTION_DECRYPTION_FAILED && !deleted) {
                retryDecryption.setVisible(true);
            }
            if (!viewOnce
                    && ((m.isFileOrImage() && !deleted && !receiving)
                            || (m.getType() == Message.TYPE_TEXT && !m.treatAsDownloadable())
                                    && !unInitiatedButKnownSize
                                    && t == null)) {
                shareWith.setVisible(true);
            }
            if (m.getStatus() == Message.STATUS_SEND_FAILED) {
                sendAgain.setVisible(true);
                final var httpUploadAvailable =
                        connection != null
                                && Objects.nonNull(
                                        connection
                                                .getManager(HttpUploadManager.class)
                                                .getService());
                final var fileNotUploaded = m.isFileOrImage() && !m.hasFileOnRemoteHost();
                final var isPeerOnline =
                        conversational.getMode() == Conversation.MODE_SINGLE
                                && (conversational instanceof Conversation c)
                                && !c.getContact().getPresences().isEmpty();
                retryAsP2P.setVisible(fileNotUploaded && isPeerOnline && httpUploadAvailable);
            }
            if (m.getEncryption() == Message.ENCRYPTION_NONE
                    && (m.hasFileOnRemoteHost()
                            || m.treatAsDownloadable()
                            || unInitiatedButKnownSize
                            || t instanceof HttpDownloadConnection)) {
                copyUrl.setVisible(true);
            }
            if (m.isFileOrImage() && deleted && m.hasFileOnRemoteHost()) {
                downloadFile.setVisible(true);
                downloadFile.setTitle(
                        requireContext()
                                .getString(
                                        R.string.download_x_file,
                                        UIHelper.getFileDescriptionString(requireContext(), m)));
            }
            final boolean waitingOfferedSending =
                    m.getStatus() == Message.STATUS_WAITING
                            || m.getStatus() == Message.STATUS_UNSEND
                            || m.getStatus() == Message.STATUS_OFFERED;
            final boolean cancelable =
                    (t != null && !deleted) || waitingOfferedSending && m.needsUploading();
            if (cancelable) {
                cancelTransmission.setVisible(true);
            }
            if (showError) {
                showErrorMessage.setVisible(true);
            }
            final String mime = m.isFileOrImage() ? m.getMimeType() : null;
            if ((m.isGeoUri() && GeoHelper.openInOsmAnd(getActivity(), m))
                    || (mime != null && mime.startsWith("audio/"))) {
                openWith.setVisible(true);
            }
            deleteMessage.setVisible(true);
        }
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        final int itemId = item.getItemId();
        if (itemId == R.id.share_with) {
            ShareUtil.share(requireXmppActivity(), selectedMessage);
            return true;
        } else if (itemId == R.id.correct_message) {
            correctMessage(selectedMessage);
            return true;
        } else if (itemId == R.id.copy_message) {
            ShareUtil.copyToClipboard(requireXmppActivity(), selectedMessage);
            return true;
        } else if (itemId == R.id.copy_link) {
            ShareUtil.copyLinkToClipboard(requireXmppActivity(), selectedMessage);
            return true;
        } else if (itemId == R.id.quote_message) {
            quoteMessage(selectedMessage);
            return true;
        } else if (itemId == R.id.forward_message) {
            final java.util.ArrayList<String> bodies = new java.util.ArrayList<>();
            final java.util.ArrayList<android.net.Uri> fileUris = new java.util.ArrayList<>();
            final java.util.ArrayList<String> fileMimes = new java.util.ArrayList<>();
            if (selectedMessage.isFileOrImage() || selectedMessage.treatAsDownloadable()) {
                final var file = requireXmppActivity().xmppConnectionService
                        .getFileBackend().getFile(selectedMessage);
                if (file != null && file.exists()) {
                    fileUris.add(android.net.Uri.fromFile(file));
                    fileMimes.add(selectedMessage.getMimeType() != null
                            ? selectedMessage.getMimeType() : "application/octet-stream");
                }
            } else if (selectedMessage.getBody() != null && !selectedMessage.getBody().isEmpty()) {
                bodies.add(selectedMessage.getBody());
            }
            if (!bodies.isEmpty() || !fileUris.isEmpty()) {
                final Intent fwdIntent = new Intent(requireContext(), ForwardActivity.class);
                fwdIntent.putStringArrayListExtra(ForwardActivity.EXTRA_FORWARD_BODIES, bodies);
                fwdIntent.putParcelableArrayListExtra(ForwardActivity.EXTRA_FORWARD_FILES, fileUris);
                fwdIntent.putStringArrayListExtra(ForwardActivity.EXTRA_FORWARD_MIMES, fileMimes);
                fwdIntent.putExtra(ForwardActivity.EXTRA_ACCOUNT,
                        conversation.getAccount().getJid().asBareJid().toString());
                // The chat we're forwarding FROM — excluded from the picker so
                // you can't forward a message back into the same conversation.
                fwdIntent.putExtra(ForwardActivity.EXTRA_SOURCE_JID,
                        conversation.getAddress().asBareJid().toString());
                // Carry over the URL preview if the source message had one —
                // the destination activity decides whether to attach it
                // based on encryption + the user's privacy settings.
                if (selectedMessage.hasUrlPreview()) {
                    fwdIntent.putExtra(
                            ForwardActivity.EXTRA_FORWARD_URL_PREVIEW,
                            selectedMessage.getUrlPreview().toJson());
                }
                // For-result so we can tell sent (clear the highlight) from
                // cancelled (restore the selection to keep scrolling).
                startActivityForResult(fwdIntent, REQUEST_FORWARD_MESSAGE);
            }
            return true;
        } else if (itemId == R.id.send_again) {
            resendMessage(selectedMessage, false);
            return true;
        } else if (itemId == R.id.send_again_as_p2p) {
            resendMessage(selectedMessage, true);
            return true;
        } else if (itemId == R.id.copy_url) {
            ShareUtil.copyUrlToClipboard(requireXmppActivity(), selectedMessage);
            return true;
        } else if (itemId == R.id.download_file) {
            startDownloadable(selectedMessage);
            return true;
        } else if (itemId == R.id.cancel_transmission) {
            cancelTransmission(selectedMessage);
            return true;
        } else if (itemId == R.id.retry_decryption) {
            retryDecryption(selectedMessage);
            return true;
        } else if (itemId == R.id.delete_for_me) {
            deleteMessageForMe(selectedMessage);
            return true;
        } else if (itemId == R.id.delete_message) {
            showDeleteDialog(selectedMessage);
            return true;
        } else if (itemId == R.id.moderation) {
            moderate(selectedMessage);
            return true;
        } else if (itemId == R.id.show_error_message) {
            showErrorMessage(selectedMessage);
            return true;
        } else if (itemId == R.id.open_with) {
            openWith(selectedMessage);
            return true;
        } else if (itemId == R.id.action_report_and_block) {
            reportMessage(selectedMessage);
            return true;
        } else if (itemId == R.id.action_add_reaction) {
            addReaction(selectedMessage);
            return true;
        }
        return super.onContextItemSelected(item);
    }

    private void startSearch() {
        // Search-this-conversation: the chat hosting the menu is also
        // the origin to return to on back-from-search.
        SearchActivity.setNextOriginConversationUuid(conversation.getUuid());
        final Intent intent = new Intent(getActivity(), SearchActivity.class);
        intent.putExtra(SearchActivity.EXTRA_CONVERSATION_UUID, conversation.getUuid());
        startActivity(intent);
    }

    /** True when there's a live RTP session with this chat's contact — i.e. the
     *  "ongoing call" indicator is showing and tapping it would return to it. */
    private boolean hasOngoingCall() {
        if (conversation == null || conversation.getContact() == null) {
            return false;
        }
        final var account = conversation.getAccount();
        final var connection = account == null ? null : account.getXmppConnection();
        if (connection == null) {
            return false;
        }
        return connection
                .getManager(JingleManager.class)
                .getOngoingRtpConnection(conversation.getContact())
                .isPresent();
    }

    private void returnToOngoingCall() {
        final var account = conversation.getAccount();
        final var manager = account.getXmppConnection().getManager(JingleManager.class);
        final Optional<OngoingRtpSession> ongoingRtpSession =
                manager.getOngoingRtpConnection(conversation.getContact());
        if (ongoingRtpSession.isPresent()) {
            final OngoingRtpSession id = ongoingRtpSession.get();
            final Intent intent = new Intent(getActivity(), RtpSessionActivity.class);
            intent.setAction(Intent.ACTION_VIEW);
            intent.putExtra(
                    RtpSessionActivity.EXTRA_ACCOUNT, account.getJid().asBareJid().toString());
            intent.putExtra(RtpSessionActivity.EXTRA_WITH, id.getWith().toString());
            if (id instanceof AbstractJingleConnection) {
                intent.putExtra(RtpSessionActivity.EXTRA_SESSION_ID, id.getSessionId());
                startActivity(intent);
            } else if (id instanceof JingleManager.RtpSessionProposal proposal) {
                if (Media.audioOnly(proposal.media)) {
                    intent.putExtra(
                            RtpSessionActivity.EXTRA_LAST_ACTION,
                            RtpSessionActivity.ACTION_MAKE_VOICE_CALL);
                } else {
                    intent.putExtra(
                            RtpSessionActivity.EXTRA_LAST_ACTION,
                            RtpSessionActivity.ACTION_MAKE_VIDEO_CALL);
                }
                intent.putExtra(RtpSessionActivity.EXTRA_PROPOSED_SESSION_ID, proposal.sessionId);
                startActivity(intent);
            }
        }
    }

    private void togglePinned() {
        final boolean pinned =
                conversation.getBooleanAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, false);
        conversation.setAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, !pinned);
        requireXmppActivity().xmppConnectionService.updateConversation(conversation);
        requireActivity().invalidateOptionsMenu();
    }

    private boolean callsDisabledForCurrentContact() {
        // Defensive guard alongside the menu-visibility check in
        // onPrepareOptionsMenu — a stale menu state must never let a tap
        // through.
        return conversation != null
                && conversation.getMode() == Conversation.MODE_SINGLE
                && conversation.getContact() != null
                && conversation.getContact().getOption(
                        eu.siacs.conversations.entities.Contact.Options.DISABLE_CALLS);
    }

    private void checkPermissionAndTriggerAudioCall() {
        if (callsDisabledForCurrentContact()) return;
        if (requireXmppActivity().mUseTor || conversation.getAccount().isOnion()) {
            Toast.makeText(requireContext(), R.string.disable_tor_to_make_call, Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        final List<String> permissions;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions =
                    Arrays.asList(
                            Manifest.permission.RECORD_AUDIO,
                            Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            permissions = Collections.singletonList(Manifest.permission.RECORD_AUDIO);
        }
        if (hasPermissions(REQUEST_START_AUDIO_CALL, permissions)) {
            triggerRtpSession(RtpSessionActivity.ACTION_MAKE_VOICE_CALL);
        }
    }

    private void checkPermissionAndTriggerVideoCall() {
        if (callsDisabledForCurrentContact()) return;
        if (requireXmppActivity().mUseTor || conversation.getAccount().isOnion()) {
            Toast.makeText(requireContext(), R.string.disable_tor_to_make_call, Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        final List<String> permissions;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions =
                    Arrays.asList(
                            Manifest.permission.RECORD_AUDIO,
                            Manifest.permission.CAMERA,
                            Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            permissions =
                    Arrays.asList(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA);
        }
        if (hasPermissions(REQUEST_START_VIDEO_CALL, permissions)) {
            triggerRtpSession(RtpSessionActivity.ACTION_MAKE_VIDEO_CALL);
        }
    }

    private void triggerRtpSession(final String action) {
        if (JingleManager.isBusy(requireXmppActivity().xmppConnectionService.getAccounts())) {
            Toast.makeText(getActivity(), R.string.only_one_call_at_a_time, Toast.LENGTH_LONG)
                    .show();
            return;
        }
        final Account account = conversation.getAccount();
        if (!account.isOnlineAndConnected()) {
            final androidx.appcompat.app.AlertDialog dialog =
                    new MaterialAlertDialogBuilder(requireActivity())
                            .setTitle(R.string.account_offline_call_title)
                            .setMessage(R.string.account_offline_call_message)
                            .setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.call_anyway,
                                    (d, w) -> proceedTriggerRtpSession(action))
                            .create();
            dialog.setOnShowListener(d -> {
                final int gray = com.google.android.material.color.MaterialColors.getColor(
                        dialog.getWindow().getDecorView(),
                        com.google.android.material.R.attr.colorOnSurfaceVariant);
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)
                        .setTextColor(gray);
            });
            dialog.show();
            return;
        }
        proceedTriggerRtpSession(action);
    }

    private void proceedTriggerRtpSession(final String action) {
        final Account account = conversation.getAccount();
        if (account.setOption(Account.OPTION_SOFT_DISABLED, false)) {
            requireXmppActivity().xmppConnectionService.updateAccount(account);
        }
        final Contact contact = conversation.getContact();
        if (Config.USE_JINGLE_MESSAGE_INIT && RtpCapability.jmiSupport(contact)) {
            triggerRtpSession(contact.getAccount(), contact.getAddress().asBareJid(), action);
        } else {
            final RtpCapability.Capability capability;
            if (action.equals(RtpSessionActivity.ACTION_MAKE_VIDEO_CALL)) {
                capability = RtpCapability.Capability.VIDEO;
            } else {
                capability = RtpCapability.Capability.AUDIO;
            }
            PresenceSelector.selectFullJidForDirectRtpConnection(
                    requireActivity(),
                    contact,
                    capability,
                    fullJid -> {
                        triggerRtpSession(contact.getAccount(), fullJid, action);
                    });
        }
    }

    private void triggerRtpSession(final Account account, final Jid with, final String action) {
        CallIntegrationConnectionService.placeCall(
                requireXmppActivity().xmppConnectionService,
                account,
                with,
                RtpSessionActivity.actionToMedia(action));
    }

    private void handleAttachmentSelection(MenuItem item) {
        final int itemId = item.getItemId();
        if (itemId == R.id.attach_choose_picture) {
            attachFile(ATTACHMENT_CHOICE_CHOOSE_IMAGE);
        } else if (itemId == R.id.attach_take_picture) {
            attachFile(ATTACHMENT_CHOICE_TAKE_PHOTO);
        } else if (itemId == R.id.attach_record_video) {
            attachFile(ATTACHMENT_CHOICE_RECORD_VIDEO);
        } else if (itemId == R.id.attach_choose_file) {
            attachFile(ATTACHMENT_CHOICE_CHOOSE_FILE);
        } else if (itemId == R.id.attach_location) {
            attachFile(ATTACHMENT_CHOICE_LOCATION);
        }
    }

    /** Hide the soft keyboard and park focus off the compose field while a
     *  LOCKED hands-free recording is in progress. Only invoked for "Direct
     *  chat" users from onRecordingLocked; {@link #endRecorderKeyboardState()}
     *  reverses it when the recording ends. Parks focus on the recorder view (a
     *  non-EditText) rather than clearing it, so the framework doesn't drop focus
     *  to the window root and light up the whole screen. */
    private void enterRecorderKeyboardState() {
        if (binding == null) {
            return;
        }
        hideSoftKeyboard(binding.textinput);
        binding.textinput.clearFocus();
        binding.voiceRecordingView.setFocusable(true);
        binding.voiceRecordingView.setFocusableInTouchMode(true);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            binding.voiceRecordingView.setDefaultFocusHighlightEnabled(false);
        }
        binding.voiceRecordingView.requestFocus();
    }

    /** Undo the focus parking done while recording: the recorder view goes back
     *  to non-focusable and the compose field regains focus (so the window root
     *  isn't left holding focus / highlighted), mirroring what 'p' does. */
    private void endRecorderKeyboardState() {
        if (binding == null) {
            return;
        }
        binding.voiceRecordingView.setFocusable(false);
        binding.voiceRecordingView.setFocusableInTouchMode(false);
        binding.textinput.requestFocus();
        recordingBackCallback.setEnabled(false);
        // Leaving the recorder (sent or cancelled) returns to the compose bar, so
        // re-open the soft keyboard for "Direct chat" users — recording had hidden
        // it. No-op when the setting is off or the input isn't visible.
        restoreKeyboardIfAutoOpen();
    }

    /** Restore the normal compose bar after a recording ends or is suspended. */
    private void restoreInputBarAfterRecording() {
        if (binding == null) {
            return;
        }
        final var activity = getActivity();
        if (activity != null) {
            activity.setRequestedOrientation(
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        binding.inputLayout.setVisibility(View.VISIBLE);
        binding.textSendButton.setTranslationZ(0f);
        resetMessagesViewPadding();
        endRecorderKeyboardState();
        updateSendButton();
    }

    /** Re-apply the locked-recorder compose UI (input hidden, send FAB raised,
     *  orientation pinned) when returning to a chat with a suspended note. */
    private void applyLockedRecordingUi() {
        if (binding == null) {
            return;
        }
        hideSoftKeyboard(binding.textinput);
        binding.textinput.clearFocus();
        binding.voiceRecordingView.setFocusable(true);
        binding.voiceRecordingView.setFocusableInTouchMode(true);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            binding.voiceRecordingView.setDefaultFocusHighlightEnabled(false);
        }
        binding.voiceRecordingView.requestFocus();
        recordingBackCallback.setEnabled(true);
        final var activity = getActivity();
        if (activity != null) {
            final int o = getResources().getConfiguration().orientation;
            activity.setRequestedOrientation(
                    o == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
        binding.inputLayout.setVisibility(View.INVISIBLE);
        final float density = getResources().getDisplayMetrics().density;
        final int lockedHeightPx = (int) (121 * density);
        binding.textsend.getLayoutParams().height = lockedHeightPx;
        binding.textsend.setVisibility(View.INVISIBLE);
        binding.textSendButton.setImageResource(R.drawable.ic_send_24dp);
        binding.textSendButton.setTranslationZ(30f);
        binding.textsend.requestLayout();
    }

    /** Suspend the in-progress recording for {@code owner} (keep it alive),
     *  restore the input bar, and mark the chat with a "Draft: Voice note". */
    private void suspendVoiceNoteForNavigation(final Conversation owner) {
        if (binding == null || !binding.voiceRecordingView.hasInProgressRecording()) {
            return;
        }
        binding.voiceRecordingView.suspendForNavigation();
        restoreInputBarAfterRecording();
        if (owner != null) {
            owner.setVoiceNoteDraft(true);
            voiceNoteDraftConversation = owner;
            refreshConversationListUi();
        }
    }

    /** Clear a chat's voice-note draft marker (note sent or discarded). */
    private void clearVoiceNoteDraft(final Conversation c) {
        if (c != null && c.hasVoiceNoteDraft()) {
            c.setVoiceNoteDraft(false);
            refreshConversationListUi();
        }
        if (voiceNoteDraftConversation == c) {
            voiceNoteDraftConversation = null;
        }
    }

    /** Drop the suspended note entirely (engine finalized, file deleted). */
    private void discardSuspendedVoiceNote() {
        if (binding != null) {
            binding.voiceRecordingView.discardInProgress();
        }
        final Conversation c = voiceNoteDraftConversation;
        voiceNoteDraftConversation = null;
        if (c != null) {
            c.setVoiceNoteDraft(false);
            refreshConversationListUi();
        }
    }

    /** If a voice note is in progress in another chat, prompt to discard it and
     *  return true (the caller must NOT start a new recording). False otherwise. */
    private boolean blockRecordingForOtherVoiceNote() {
        if (voiceNoteDraftConversation != null
                && voiceNoteDraftConversation != conversation) {
            promptDiscardOtherVoiceNote(voiceNoteDraftConversation);
            return true;
        }
        return false;
    }

    /** Confirm discarding a note in progress in another chat before recording. */
    private void promptDiscardOtherVoiceNote(final Conversation other) {
        // Drop the keyboard bubble-nav highlight so a selected bubble doesn't show
        // behind the dialog (the V shortcut runs with the list focused). The
        // list's own focus glow is suppressed via the root in onViewCreated.
        clearNavHighlight();
        navSelectionBackCallback.setEnabled(false);
        final var builder =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(
                        requireContext());
        builder.setTitle(R.string.voice_note_in_progress_title);
        final String name = other == null ? "" : other.getName().toString();
        final String full = getString(R.string.voice_note_in_progress_message, name);
        final android.text.SpannableStringBuilder message =
                new android.text.SpannableStringBuilder(full);
        final int at = name.isEmpty() ? -1 : full.indexOf(name);
        if (at >= 0) {
            message.setSpan(
                    new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    at,
                    at + name.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        builder.setMessage(message);
        builder.setPositiveButton(
                R.string.discard,
                (d, w) -> {
                    discardSuspendedVoiceNote();
                    // Start a fresh (locked) recording in this chat right away.
                    // Delayed slightly so the discarded engine finishes releasing
                    // the mic before the new one opens it.
                    if (binding != null) {
                        binding.voiceRecordingView.postDelayed(
                                this::startLockedVoiceRecording, 200);
                    }
                });
        builder.setNegativeButton(R.string.cancel, null);
        final androidx.appcompat.app.AlertDialog dialog = builder.create();
        // Run after the dialog is shown + laid out so getButton / requestFocus are
        // reliable (the app's standard dialog-setup pattern).
        dialog.setOnShowListener(
                d -> {
                    // With a hardware keyboard the window is in non-touch mode, so a
                    // focusable view inside the dialog draws the default focus-
                    // highlight band. Suppress it across the dialog first…
                    final var window = dialog.getWindow();
                    if (window != null) {
                        Activities.disableFocusHighlight(window.getDecorView());
                    }
                    // …then keep it ON the Discard button (the default action) and
                    // focus it, so only it is highlighted.
                    final android.widget.Button discard =
                            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                    if (discard != null) {
                        if (android.os.Build.VERSION.SDK_INT
                                >= android.os.Build.VERSION_CODES.O) {
                            discard.setDefaultFocusHighlightEnabled(true);
                        }
                        discard.setFocusableInTouchMode(true);
                        discard.requestFocus();
                    }
                });
        dialog.show();
    }

    /** Start a locked voice recording in the current chat (used after the
     *  discard-other-note dialog; mirrors the V keyboard-shortcut path). */
    private void startLockedVoiceRecording() {
        if (binding == null) {
            return;
        }
        final var vr = binding.voiceRecordingView;
        vr.prewarmBluetoothSco();
        if (vr.startRecording()) {
            vr.lockRecording();
            binding.textSendButton.setImageResource(R.drawable.ic_send_24dp);
        }
    }

    private void refreshConversationListUi() {
        final var activity = getActivity();
        if (activity instanceof XmppActivity xa && xa.xmppConnectionService != null) {
            xa.xmppConnectionService.updateConversationUi();
        }
    }

    /** If the now-open chat has a suspended voice note, bring the recorder back.
     *  No-op otherwise. Idempotent (restoreForNavigation clears the suspended
     *  flag), so it's safe to call from both reInit and onResume. */
    private void maybeRestoreSuspendedVoiceNote() {
        if (binding == null || conversation == null || conversation.getAddress() == null) {
            return;
        }
        final String jid = conversation.getAddress().asBareJid().toString();
        if (binding.voiceRecordingView.hasSuspendedRecordingFor(jid)) {
            // Clear any keyboard-nav bubble highlight and park focus on the
            // recorder (its focus highlight is disabled) so NOTHING shows a
            // selection highlight — neither a message row nor the recorder.
            clearNavHighlight();
            navSelectionBackCallback.setEnabled(false);
            applyLockedRecordingUi();
            binding.voiceRecordingView.restoreForNavigation();
            if (sendVoiceNoteAfterRestore) {
                // Keys were accepted while this note was parked → finalize + send
                // it now that the recorder is back. No UI to settle afterwards.
                sendVoiceNoteAfterRestore = false;
                binding.voiceRecordingView.stopRecording(true);
                return;
            }
            // The list may grab focus as the chat opens (showing a row selector);
            // re-assert recorder focus after it settles so nothing is highlighted.
            binding.voiceRecordingView.post(() -> {
                if (binding != null) {
                    binding.messagesView.clearFocus();
                    binding.voiceRecordingView.requestFocus();
                }
            });
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupVoiceRecordingTouchListener() {
        binding.voiceRecordingView.setVoiceRecordingListener(
                new eu.siacs.conversations.ui.widget.VoiceRecordingView.VoiceRecordingListener() {
                    @Override
                    public void onRecordingStarted() {
                        // Keep the keyboard up on a normal press/hold. Collapsing
                        // it on every mic tap was jarring — an accidental tap lost
                        // the keyboard. It's hidden only once the recorder is
                        // LOCKED hands-free AND "Direct chat" is on (see
                        // onRecordingLocked -> enterRecorderKeyboardState), where
                        // the user genuinely no longer needs the compose field.
                        // Back now cancels the recording instead of leaving chat.
                        recordingBackCallback.setEnabled(true);
                        // Pin the activity's orientation to whatever side
                        // the device is on right now so a rotation
                        // mid-recording can't tear the MediaRecorder
                        // down (Android destroys the activity on config
                        // change, taking the recorder with it; the file
                        // ends up truncated or empty). Released when
                        // the recording ends — see onRecordingFinished
                        // / onRecordingCancelled — and also released by
                        // VoiceRecordingView.onDetachedFromWindow which
                        // cancels through onRecordingCancelled. Using
                        // LANDSCAPE/PORTRAIT (not _SENSOR_*) keeps the
                        // current side fixed regardless of the user's
                        // system rotation lock state.
                        final var activity = getActivity();
                        if (activity != null) {
                            final int o = getResources().getConfiguration().orientation;
                            activity.setRequestedOrientation(
                                    o == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                                            ? android.content.pm.ActivityInfo
                                                    .SCREEN_ORIENTATION_LANDSCAPE
                                            : android.content.pm.ActivityInfo
                                                    .SCREEN_ORIENTATION_PORTRAIT);
                        }
                        // Match recording bar height to input bar
                        final View textsend = binding.getRoot().findViewById(R.id.textsend);
                        if (textsend != null) {
                            binding.voiceRecordingView.setBarHeight(textsend.getHeight());
                        }
                        binding.inputLayout.setVisibility(View.INVISIBLE);
                    }

                    @Override
                    public void onRecordingFinished(final java.io.File outputFile) {
                        final var activity = getActivity();
                        if (activity != null) {
                            activity.setRequestedOrientation(
                                    android.content.pm.ActivityInfo
                                            .SCREEN_ORIENTATION_UNSPECIFIED);
                        }
                        binding.inputLayout.setVisibility(View.VISIBLE);
                        binding.textSendButton.setTranslationZ(0f);
                        resetMessagesViewPadding();
                        endRecorderKeyboardState();
                        if (conversation != null) {
                            // Must match the container the recorder writes
                            // (m4a / MPEG-4 / HE-AAC, see VoiceRecordingView).
                            // On Android 11+ FileBackend.getOriginalPath returns
                            // null, so AttachFileToConversationRunnable always
                            // falls through to copyFileToPrivateStorage, which
                            // derives the private-storage extension from THIS
                            // MIME — not from the source file. Sending "audio/ogg"
                            // here was forcing every voice note to `<uuid>.oga`
                            // even though the on-disk file was `.m4a`, which is
                            // what the receiver ultimately saw.
                            // One-time ("(1)") voice note: send as view-once.
                            // applyViewOnce() re-checks OMEMO + 1:1/private, so
                            // this no-ops safely if conditions changed.
                            final boolean oneTime =
                                    binding.voiceRecordingView.isOneTimeArmed();
                            final Conversation voiceConversation = conversation;
                            final Uri voiceUri = Uri.fromFile(outputFile);
                            // Route through the OMEMO trust gate like text/attachments
                            // (was sent straight to the service, skipping the fetch
                            // toast / trust dialog). viewOnce is captured so the
                            // deferred replay sends with the right flag.
                            // Trust is already decided by the time we get here:
                            // sendVoiceNote() routes through the OMEMO trust dialog
                            // BEFORE finalizing (keeping the note as a paused draft
                            // while keys are pending), so finalize == keys ok →
                            // send directly.
                            pendingViewOnce = oneTime;
                            attachFileToConversation(
                                    voiceConversation, voiceUri, "audio/mp4");
                            pendingViewOnce = false;
                            clearVoiceNoteDraft(conversation);
                        }
                    }

                    @Override
                    public void onOneTimeToggleRequested() {
                        handleOneTimeVoiceToggle();
                    }

                    @Override
                    public void onRecordingCancelled() {
                        restoreInputBarAfterRecording();
                        clearVoiceNoteDraft(conversation);
                    }

                    @Override
                    public void onRecordingLocked() {
                        // Hands-free (locked) recording: NOW collapse the keyboard
                        // to free up space — but only for "Direct chat" users
                        // (whose keyboard auto-opens on chat), matching the rule
                        // "collapse only when locked AND Direct chat".
                        final Context lockCtx = getContext();
                        if (lockCtx != null
                                && new eu.siacs.conversations.AppSettings(lockCtx)
                                        .isOpenKeyboardOnChat()) {
                            enterRecorderKeyboardState();
                        }
                        // Make textsend match locked recorder height so messages push up correctly
                        // The voice recording view overlays at the same position
                        final float density = getResources().getDisplayMetrics().density;
                        // locked layout: padding(8+8) + row1(~36) + margin(8) + row2(56) ≈ 116dp
                        final int lockedHeightPx = (int) (121 * density);
                        binding.textsend.getLayoutParams().height = lockedHeightPx;
                        binding.textsend.setVisibility(View.INVISIBLE);
                        binding.textsend.requestLayout();
                    }
                });

        final float[] touchDownY = {0f};
        final float[] touchDownX = {0f};
        final boolean[] lockedTapReady = {false};
        final boolean[] lockHapticFired = {false};
        final boolean[] cancelHapticFired = {false};
        final float lockThreshold = 300f;
        final float cancelThreshold = 300f;

        binding.textSendButton.setOnTouchListener(
                (v, event) -> {
                    final Object tag = binding.textSendButton.getTag();
                    // If recording is locked (incl. locked while the Bluetooth
                    // mic is still setting up — pending lock), consume all touch
                    // events to prevent swiping the FAB, and handle tap manually
                    // on a fresh tap. isLockEngaged() covers LOCKED/PAUSED and the
                    // pending-lock case, so lifting the finger doesn't cancel.
                    if (binding.voiceRecordingView.isLockEngaged()) {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            lockedTapReady[0] = true;
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                                && lockedTapReady[0]) {
                            lockedTapReady[0] = false;
                            v.performClick();
                        }
                        return true;
                    }
                    lockedTapReady[0] = false;
                    final boolean isMicMode =
                            tag instanceof SendButtonAction
                                    && tag == SendButtonAction.RECORD_VOICE;
                    if (!isMicMode) {
                        return false; // let normal click handle send
                    }
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            // Emoji drawer open: the first tap only dismisses it
                            // (the input bar shifts back down). The user taps
                            // again to actually start recording.
                            if (binding.emojiPicker.getVisibility() == View.VISIBLE) {
                                closeEmojiPicker();
                                return true;
                            }
                            // Attachment drawer open: dismiss it AND start the
                            // recording in the same tap.
                            final View attachmentDrawerOpen =
                                    binding.getRoot().findViewById(R.id.attachment_drawer);
                            if (attachmentDrawerOpen != null
                                    && attachmentDrawerOpen.getVisibility() == View.VISIBLE) {
                                closeAttachmentDrawer();
                            }
                            // A voice note is in progress in another chat — ask
                            // before discarding it to start a new one here. The
                            // user re-presses to record after confirming.
                            if (blockRecordingForOtherVoiceNote()) {
                                return true;
                            }
                            touchDownY[0] = event.getRawY();
                            touchDownX[0] = event.getRawX();
                            lockHapticFired[0] = false;
                            cancelHapticFired[0] = false;
                            if (!hasPermissions(
                                    ATTACHMENT_CHOICE_RECORD_VOICE,
                                    Manifest.permission.RECORD_AUDIO)) {
                                return false;
                            }
                            // Pre-warm the Bluetooth SCO link the instant
                            // the finger lands. The OS takes 0.5–1.5 s to
                            // negotiate; doing it now overlaps that wait
                            // with the user's press-dwell so the actual
                            // recording starts cleanly with BT-mic input.
                            binding.voiceRecordingView.prewarmBluetoothSco();
                            if (binding.voiceRecordingView.startRecording()) {
                                // Haptic feedback
                                v.performHapticFeedback(
                                        android.view.HapticFeedbackConstants.LONG_PRESS);
                                // Prevent parent from stealing touch events
                                v.getParent().requestDisallowInterceptTouchEvent(true);
                                // Animate mic FAB: grow with overshoot bounce
                                eu.siacs.conversations.ui.widget.VoiceRecordingView
                                        .animateFabGrow(binding.textSendButton);
                            }
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            // Process swipe-to-lock / slide-to-cancel during the
                            // Bluetooth SCO setup wait too (WAITING_FOR_SCO), not
                            // only once capture is live — otherwise the gesture is
                            // dead until the mic comes up (the reported hang). The
                            // recorder's updateLockSlide/lockRecording handle the
                            // WAITING_FOR_SCO state (pending lock).
                            if (!binding.voiceRecordingView.isRecording()
                                    && binding.voiceRecordingView.getCurrentState()
                                        != eu.siacs.conversations.ui.widget
                                                .VoiceRecordingView.State.WAITING_FOR_SCO) {
                                return true;
                            }
                            final float deltaY = touchDownY[0] - event.getRawY();
                            final float deltaX = touchDownX[0] - event.getRawX();
                            if (deltaY > 0) {
                                binding.voiceRecordingView.updateLockSlide(
                                        Math.min(deltaY / lockThreshold, 1f));
                            }
                            if (deltaX > 0) {
                                binding.voiceRecordingView.updateSlidePosition(
                                        Math.min(deltaX / cancelThreshold, 1f));
                            }
                            if (deltaY > lockThreshold) {
                                if (!lockHapticFired[0]) {
                                    lockHapticFired[0] = true;
                                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                                }
                                binding.voiceRecordingView.lockRecording();
                                // Switch FAB to send icon, bring above recording overlay
                                eu.siacs.conversations.ui.widget.VoiceRecordingView
                                        .animateFabShrink(binding.textSendButton);
                                binding.textSendButton.setImageResource(
                                        R.drawable.ic_send_24dp);
                                binding.textSendButton.setTranslationZ(30f);
                            } else if (deltaX > cancelThreshold) {
                                if (!cancelHapticFired[0]) {
                                    cancelHapticFired[0] = true;
                                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                                }
                                eu.siacs.conversations.ui.widget.VoiceRecordingView
                                        .animateFabShrink(binding.textSendButton);
                                binding.voiceRecordingView.cancelRecording();
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            // Animate mic FAB back to normal
                            eu.siacs.conversations.ui.widget.VoiceRecordingView
                                    .animateFabShrink(binding.textSendButton);
                            // User released before SCO came up — clean
                            // up the wait + release SCO. No recording
                            // ever started, so show the "hold to record"
                            // hint to match a too-short tap.
                            if (binding.voiceRecordingView.getCurrentState()
                                    == eu.siacs.conversations.ui.widget.VoiceRecordingView.State.WAITING_FOR_SCO) {
                                binding.voiceRecordingView.cancelRecording();
                                Toast.makeText(requireContext(),
                                        R.string.voice_record_hint,
                                        Toast.LENGTH_SHORT).show();
                                return true;
                            }
                            if (!binding.voiceRecordingView.isRecording()) {
                                return true;
                            }
                            // Quick tap = accidental, cancel and show hint
                            if (binding.voiceRecordingView.isTooShort()) {
                                binding.voiceRecordingView.cancelRecording();
                                Toast.makeText(requireContext(),
                                        R.string.voice_record_hint,
                                        Toast.LENGTH_SHORT).show();
                                return true;
                            }
                            // Normal hold-and-release: send the recording
                            sendVoiceNote();
                            return true;
                    }
                    return false;
                });
    }

    /** Instantly close the emoji / attachment panels if either is open (no
     *  slide-down animation), e.g. when leaving the chat to open contact/group
     *  details. Mirrors the state they're in after a Back press + return.
     *  No-op if nothing is open. */
    public void closeOverlays() {
        if (binding == null) {
            return;
        }
        final View drawer = binding.getRoot().findViewById(R.id.attachment_drawer);
        final boolean drawerOpen = drawer != null && drawer.getVisibility() == View.VISIBLE;
        final boolean emojiOpen = binding.emojiPicker.getVisibility() == View.VISIBLE;
        if (!drawerOpen && !emojiOpen) {
            return;
        }
        if (drawerOpen) {
            drawer.setVisibility(View.GONE);
            drawer.setTranslationY(0);
        }
        if (emojiOpen) {
            emojiPickerOpen = false;
            binding.emojiPicker.reset();
            binding.emojiPicker.setVisibility(View.GONE);
            binding.emojiPicker.setTranslationY(0);
            setLeadingButtonIcon(R.drawable.ic_add_reaction_24dp);
            binding.textinput.setShowSoftInputOnFocus(true);
            restoreChatFocusAfterEmojiPicker();
            positionInputBar(false);
        }
        binding.overlayDismiss.setVisibility(View.GONE);
        emojiBackCallback.setEnabled(false);
        attachmentDrawerBackCallback.setEnabled(false);
    }

    private void dismissOverlays() {
        final View drawer = binding.getRoot().findViewById(R.id.attachment_drawer);
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
            drawer.animate().translationY(drawer.getHeight()).setDuration(150)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        drawer.setVisibility(View.GONE);
                        drawer.setTranslationY(0);
                    }).start();
        }
        if (binding.emojiPicker.getVisibility() == View.VISIBLE) {
            closeEmojiPicker();
        }
        binding.overlayDismiss.setVisibility(View.GONE);
        attachmentDrawerBackCallback.setEnabled(false);
        // Park focus in the chat input so a following arrow key doesn't grab the
        // window root (whole-screen highlight) now that the overlay is gone.
        if (binding.textinput.getVisibility() == View.VISIBLE) {
            binding.textinput.requestFocus();
        }
    }

    /**
     * After an overlay (emoji picker / attachment drawer) is dismissed or we
     * return from the media editor, re-open the soft keyboard and focus the
     * composer — but ONLY when the user opted into "Direct chat" (auto-open
     * keyboard on chat). A pre-draw listener defers the show until the window is
     * laid out and IME-ready, so SHOW_IMPLICIT isn't dropped on the post-dismiss
     * / post-activity-result refocus (mirrors the chat-open auto-keyboard).
     */
    private void restoreKeyboardIfAutoOpen() {
        if (binding == null) {
            return;
        }
        final Context context = getContext();
        if (context == null) {
            return;
        }
        if (!new eu.siacs.conversations.AppSettings(context).isOpenKeyboardOnChat()) {
            return;
        }
        if (binding.textinput.getVisibility() != View.VISIBLE) {
            return;
        }
        showKeyboardOnComposer();
    }

    /**
     * Focus the composer and raise the soft keyboard as soon as the window
     * actually holds focus. When a chat is opened from within the app (a list
     * row tap) the window already has focus, so the IME shows immediately. When
     * it is opened from OUTSIDE the app (a notification / share / search tap) the
     * activity is still coming to the foreground and the window has no focus yet
     * at this point — a showSoftInput issued now is silently dropped by the
     * system — so the show is deferred to the first window-focus gain via a
     * one-shot OnWindowFocusChangeListener. This is what makes "Direct chat" open
     * the keyboard on a notification tap (the window-level STATE_VISIBLE hint did
     * not reliably do it on its own). The pre-draw wait ensures textinput is
     * attached and laid out before its window-focus state is read.
     */
    private void showKeyboardOnComposer() {
        if (binding == null) {
            return;
        }
        androidx.core.view.OneShotPreDrawListener.add(
                binding.textinput,
                () -> {
                    if (binding == null) {
                        return;
                    }
                    final Context context = getContext();
                    if (context == null
                            || binding.textinput.getVisibility() != View.VISIBLE) {
                        return;
                    }
                    if (binding.textinput.hasWindowFocus()) {
                        focusComposerAndShowIme(context);
                        return;
                    }
                    binding.textinput
                            .getViewTreeObserver()
                            .addOnWindowFocusChangeListener(
                                    new android.view.ViewTreeObserver
                                            .OnWindowFocusChangeListener() {
                                        @Override
                                        public void onWindowFocusChanged(
                                                final boolean hasFocus) {
                                            // Wait for the gain; ignore the loss
                                            // events. Detach once the IME is up so
                                            // this fires exactly once.
                                            if (!hasFocus || binding == null) {
                                                return;
                                            }
                                            final android.view.ViewTreeObserver observer =
                                                    binding.textinput.getViewTreeObserver();
                                            if (observer.isAlive()) {
                                                observer.removeOnWindowFocusChangeListener(
                                                        this);
                                            }
                                            final Context ctx = getContext();
                                            if (ctx != null) {
                                                focusComposerAndShowIme(ctx);
                                            }
                                        }
                                    });
                });
    }

    /** Give the composer focus, put the caret at the end, and raise the IME. */
    private void focusComposerAndShowIme(final Context context) {
        if (binding == null || binding.textinput.getVisibility() != View.VISIBLE) {
            return;
        }
        binding.textinput.requestFocus();
        final var text = binding.textinput.getText();
        binding.textinput.setSelection(text == null ? 0 : text.length());
        final InputMethodManager imm =
                (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(binding.textinput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    /** Whether the compose leading button is in voice-to-text mode (the user's
     *  "Voice-to-text button" setting under Interface → Input). */
    private boolean isVoiceToTextMode() {
        final Context context = getContext();
        return context != null
                && new eu.siacs.conversations.AppSettings(context).isVoiceToTextButton();
    }

    /**
     * Whether the leading button is currently showing the voice-to-text mic: the
     * setting is on AND the compose field is empty. Once there's text the button
     * reverts to the emoji button so emoji can be added to what's written.
     */
    private boolean isVoiceButtonActive() {
        if (!isVoiceToTextMode()) {
            return false;
        }
        // While the emoji picker is open the button is the keyboard toggle (it
        // closes the picker), so never show the mic — even with an empty field.
        if (emojiPickerOpen) {
            return false;
        }
        return binding == null
                || binding.textinput == null
                || binding.textinput.getText() == null
                || binding.textinput.getText().length() == 0;
    }

    /**
     * Single source of truth for the compose bar's leading button. By default it
     * is the emoji button (opens the emoji picker); when the voice-to-text setting
     * is on AND the field is empty it becomes a mic button that launches the system
     * speech recognizer. Called at setup, from onResume, and whenever the compose
     * text changes (empty <-> non-empty) so the button swaps live.
     */
    private void refreshComposeLeadingButton() {
        if (binding == null) {
            return;
        }
        setLeadingButtonIcon(
                emojiPickerOpen
                        ? R.drawable.ic_compose_keyboard_24dp
                        : R.drawable.ic_add_reaction_24dp);
    }

    /**
     * Sets the leading button to the voice-to-text mic when active (voice setting
     * on AND the compose field is empty), otherwise to the given emoji/keyboard
     * icon — updating the icon, description AND click action together so the two
     * modes can't get out of sync (e.g. a leftover keyboard icon while empty).
     */
    private void setLeadingButtonIcon(final int emojiModeRes) {
        if (binding == null) {
            return;
        }
        if (isVoiceButtonActive()) {
            binding.emojiButton.setImageResource(R.drawable.ic_voice_to_text_24dp);
            binding.emojiButton.setContentDescription(getString(R.string.voice_to_text));
            binding.emojiButton.setOnClickListener(v -> launchVoiceToText());
        } else {
            binding.emojiButton.setImageResource(emojiModeRes);
            binding.emojiButton.setContentDescription(getString(R.string.add_reaction));
            binding.emojiButton.setOnClickListener(v -> toggleEmojiPicker());
        }
        // Long-press = the complementary action to whatever icon is showing, and
        // it's available regardless of the voice-to-text setting (launchVoiceToText
        // doesn't gate on it): mic showing -> open the emoji picker; emoji/keyboard
        // showing -> launch voice-to-text.
        binding.emojiButton.setOnLongClickListener(
                v -> {
                    if (isVoiceButtonActive()) {
                        toggleEmojiPicker();
                    } else {
                        launchVoiceToText();
                    }
                    return true;
                });
    }

    /**
     * Launch the device's speech-to-text app (whatever handles
     * ACTION_RECOGNIZE_SPEECH — Google, or FUTO Voice Input if set as the system
     * recognizer). The transcription comes back in onActivityResult and is
     * inserted at the cursor.
     */
    private void launchVoiceToText() {
        // If a bubble is keyboard-highlighted, clear it and drop the cursor back
        // into the compose field first (exitBubbleNavigation does both) — the
        // recognized text is destined for the input, not the highlighted bubble.
        if (messageListAdapter != null && messageListAdapter.getNavSelectedUuid() != null) {
            exitBubbleNavigation();
        }
        final android.content.Intent intent =
                new android.content.Intent(
                        android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(
                android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(
                android.speech.RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_to_text));
        try {
            startActivityForResult(intent, REQUEST_VOICE_TO_TEXT);
        } catch (final android.content.ActivityNotFoundException e) {
            Toast.makeText(getActivity(), R.string.no_speech_recognition, Toast.LENGTH_SHORT)
                    .show();
        }
    }

    // True while the emoji picker is open. Tracked synchronously (the picker's own
    // visibility flips on a 350ms/150ms animation) so the leading button can stay
    // the keyboard toggle while the picker is up — never the voice-to-text mic,
    // even when the field is empty.
    private boolean emojiPickerOpen = false;

    private void toggleEmojiPicker() {
        if (binding.emojiPicker.getVisibility() == View.VISIBLE) {
            closeEmojiPicker();
            binding.overlayDismiss.setVisibility(View.GONE);
            binding.textinput.requestFocus();
            final InputMethodManager imm =
                    (InputMethodManager)
                            requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(binding.textinput, InputMethodManager.SHOW_IMPLICIT);
            }
        } else {
            emojiPickerOpen = true;
            // Close attachment drawer if open
            final View drawer = binding.getRoot().findViewById(R.id.attachment_drawer);
            if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
                drawer.setVisibility(View.GONE);
                attachmentDrawerBackCallback.setEnabled(false);
            }
            hideSoftKeyboard(binding.textinput);
            binding.textinput.setCursorVisible(true);
            binding.textinput.setShowSoftInputOnFocus(false);
            binding.textinput.postDelayed(
                    () -> {
                        positionInputBar(true);
                        binding.emojiPicker.refreshFromPrefs();
                        binding.emojiPicker.setVisibility(View.VISIBLE);
                        binding.emojiPicker.setTranslationY(binding.emojiPicker.getHeight() > 0
                                ? binding.emojiPicker.getHeight() : 300);
                        binding.emojiPicker.animate().translationY(0).setDuration(200)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                        setLeadingButtonIcon(R.drawable.ic_compose_keyboard_24dp);
                        emojiBackCallback.setEnabled(true);
                        // Scrim catches taps outside the panel (chat) to dismiss
                        // it, and we block the message list from stealing arrow
                        // focus so navigation stays inside the picker.
                        binding.overlayDismiss.setVisibility(View.VISIBLE);
                        blockChatFocusForEmojiPicker();
                    },
                    350);
        }
    }

    private void closeEmojiPicker() {
        emojiPickerOpen = false;
        binding.emojiPicker.reset();
        binding.emojiPicker.animate().translationY(binding.emojiPicker.getHeight()).setDuration(150)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(() -> {
                    binding.emojiPicker.setVisibility(View.GONE);
                    binding.emojiPicker.setTranslationY(0);
                }).start();
        setLeadingButtonIcon(R.drawable.ic_add_reaction_24dp);
        binding.overlayDismiss.setVisibility(View.GONE);
        emojiBackCallback.setEnabled(false);
        restoreChatFocusAfterEmojiPicker();
        binding.textinput.setShowSoftInputOnFocus(true);
        // Hand focus back to the message input so anything typed on the still-open
        // soft keyboard goes there instead of the now-hidden emoji search field.
        binding.textinput.requestFocus();
        positionInputBar(false);
    }

    private int savedMessagesDescendantFocusability = Integer.MIN_VALUE;

    // While the emoji picker is open, keep arrow-key focus inside the panel by
    // stopping the message list (and its bubbles) from being a focus target.
    private void blockChatFocusForEmojiPicker() {
        if (binding == null) {
            return;
        }
        if (savedMessagesDescendantFocusability == Integer.MIN_VALUE) {
            savedMessagesDescendantFocusability =
                    binding.messagesView.getDescendantFocusability();
        }
        binding.messagesView.setDescendantFocusability(
                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        binding.messagesView.setFocusable(false);
    }

    private void restoreChatFocusAfterEmojiPicker() {
        if (binding == null) {
            return;
        }
        if (savedMessagesDescendantFocusability != Integer.MIN_VALUE) {
            binding.messagesView.setDescendantFocusability(
                    savedMessagesDescendantFocusability);
            savedMessagesDescendantFocusability = Integer.MIN_VALUE;
        }
        binding.messagesView.setFocusable(true);
    }

    private void positionInputBar(final boolean aboveEmojiPicker) {
        final RelativeLayout.LayoutParams lp =
                (RelativeLayout.LayoutParams) binding.textsend.getLayoutParams();
        final RelativeLayout.LayoutParams sendLp =
                (RelativeLayout.LayoutParams) binding.textSendButton.getLayoutParams();
        if (aboveEmojiPicker) {
            lp.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            lp.addRule(RelativeLayout.ABOVE, R.id.emoji_picker);
            sendLp.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            sendLp.addRule(RelativeLayout.ALIGN_BOTTOM, R.id.textsend);
        } else {
            lp.removeRule(RelativeLayout.ABOVE);
            lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            sendLp.removeRule(RelativeLayout.ALIGN_BOTTOM);
            sendLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        }
        binding.textsend.setLayoutParams(lp);
        binding.textSendButton.setLayoutParams(sendLp);
    }

    private void openAttachmentChoices() {
        final View drawer = binding.getRoot().findViewById(R.id.attachment_drawer);
        if (drawer.getVisibility() == View.VISIBLE) {
            dismissOverlays();
            return;
        }
        if (binding.emojiPicker.getVisibility() == View.VISIBLE) {
            closeEmojiPicker();
        }
        hideSoftKeyboard(binding.textinput);
        binding.textinput.clearFocus();
        drawer.setVisibility(View.VISIBLE);
        drawer.setTranslationY(drawer.getHeight() > 0 ? drawer.getHeight() : 200);
        drawer.animate().translationY(0).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        binding.overlayDismiss.setVisibility(View.VISIBLE);
        attachmentDrawerBackCallback.setEnabled(true);
        // Land the keyboard highlight on the first option, never on the card
        // itself (which would light up the whole drawer).
        final View firstOption = drawer.findViewById(R.id.attach_gallery);
        if (firstOption != null) {
            drawer.post(firstOption::requestFocus);
        }
    }

    private void applyChatWallpaper(final View root) {
        try {
            final var context = requireContext();
            final var vectorDrawable =
                    androidx.core.content.ContextCompat.getDrawable(
                            context, R.drawable.ic_chat_pattern_tile);
            if (vectorDrawable == null) return;
            final float density = getResources().getDisplayMetrics().density;
            final int scale = (int) (density * 120);
            final int w = scale;
            final int h = scale;
            final android.graphics.Bitmap bitmap =
                    android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            final android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
            vectorDrawable.setBounds(0, 0, w, h);
            vectorDrawable.draw(canvas);
            final android.graphics.drawable.BitmapDrawable tiled =
                    new android.graphics.drawable.BitmapDrawable(getResources(), bitmap);
            tiled.setTileModeXY(
                    android.graphics.Shader.TileMode.REPEAT,
                    android.graphics.Shader.TileMode.REPEAT);
            // Layer: solid background + tiled pattern
            final android.graphics.drawable.Drawable bg =
                    androidx.core.content.ContextCompat.getDrawable(
                            context, R.drawable.background_chat_wallpaper);
            final android.graphics.drawable.LayerDrawable layered =
                    new android.graphics.drawable.LayerDrawable(
                            new android.graphics.drawable.Drawable[]{bg, tiled});
            root.setBackground(layered);
        } catch (final Exception e) {
            // Fall back to solid color wallpaper
        }
    }

    private void setupAttachmentDrawer() {
        final View root = binding.getRoot();
        final View drawer = root.findViewById(R.id.attachment_drawer);
        // The drawer card itself must not be a D-pad stop, otherwise the whole
        // card lights up under the keyboard highlight. Arrows should land on the
        // individual options instead.
        drawer.setFocusable(false);
        drawer.setFocusableInTouchMode(false);
        if (drawer instanceof android.view.ViewGroup drawerGroup) {
            drawerGroup.setDescendantFocusability(
                    android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
        Activities.disableFocusHighlight(drawer);
        final View attachDocument = root.findViewById(R.id.attach_document);
        final View attachGallery = root.findViewById(R.id.attach_gallery);
        final View attachLocation = root.findViewById(R.id.attach_location);
        attachDocument.setFocusable(true);
        attachGallery.setFocusable(true);
        attachLocation.setFocusable(true);
        attachDocument.setOnClickListener(v -> {
            closeAttachmentDrawer();
            attachFile(ATTACHMENT_CHOICE_CHOOSE_FILE);
        });
        attachGallery.setOnClickListener(v -> {
            closeAttachmentDrawer();
            attachFile(ATTACHMENT_CHOICE_CHOOSE_IMAGE);
        });
        attachLocation.setOnClickListener(v -> {
            closeAttachmentDrawer();
            attachFile(ATTACHMENT_CHOICE_LOCATION);
        });
        // Trap arrow navigation inside the three options: Up/Down never escape
        // the drawer, Left/Right walk between the options and stop at the ends.
        final View[] options = {attachGallery, attachDocument, attachLocation};
        final View.OnKeyListener optionKeys = (v, keyCode, event) -> {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
                return false;
            }
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_DPAD_UP:
                case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                    return true; // never leave the drawer vertically
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT: {
                    for (int i = 1; i < options.length; i++) {
                        if (options[i] == v) {
                            options[i - 1].requestFocus();
                            break;
                        }
                    }
                    return true;
                }
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT: {
                    for (int i = 0; i < options.length - 1; i++) {
                        if (options[i] == v) {
                            options[i + 1].requestFocus();
                            break;
                        }
                    }
                    return true;
                }
                default:
                    return false;
            }
        };
        attachGallery.setOnKeyListener(optionKeys);
        attachDocument.setOnKeyListener(optionKeys);
        attachLocation.setOnKeyListener(optionKeys);
    }

    private void closeAttachmentDrawer() {
        final View drawer = binding.getRoot().findViewById(R.id.attachment_drawer);
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
            drawer.animate()
                    .translationY(drawer.getHeight() > 0 ? drawer.getHeight() : 200)
                    .setDuration(150)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        drawer.setVisibility(View.GONE);
                        drawer.setTranslationY(0);
                    })
                    .start();
        }
        binding.overlayDismiss.setVisibility(View.GONE);
        attachmentDrawerBackCallback.setEnabled(false);
        // The focused option is about to disappear; hand focus back to the chat
        // input so it doesn't escape to the window root (whole-screen highlight).
        if (binding.textinput.getVisibility() == View.VISIBLE) {
            binding.textinput.requestFocus();
        }
    }

    public void attachFile(final int attachmentChoice) {
        attachFile(attachmentChoice, true);
    }

    public void attachFile(final int attachmentChoice, final boolean updateRecentlyUsed) {
        if (attachmentChoice == ATTACHMENT_CHOICE_RECORD_VOICE) {
            if (!hasPermissions(
                    attachmentChoice,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.RECORD_AUDIO)) {
                return;
            }
        } else if (attachmentChoice == ATTACHMENT_CHOICE_TAKE_PHOTO
                || attachmentChoice == ATTACHMENT_CHOICE_RECORD_VIDEO) {
            if (!hasPermissions(
                    attachmentChoice,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO)) {
                return;
            }
        } else if (attachmentChoice != ATTACHMENT_CHOICE_LOCATION) {
            if (!hasPermissions(attachmentChoice, Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                return;
            }
        }
        if (updateRecentlyUsed) {
            storeRecentlyUsedQuickAction(attachmentChoice);
        }
        final int encryption = conversation.getNextEncryption();
        final int mode = conversation.getMode();
        if (encryption == Message.ENCRYPTION_PGP) {
            if (requireXmppActivity().hasPgp()) {
                if (mode == Conversation.MODE_SINGLE
                        && conversation.getContact().getPgpKeyId() != 0) {
                    final var future =
                            requireXmppActivity()
                                    .xmppConnectionService
                                    .getPgpEngine()
                                    .hasKey(conversation.getContact());
                    Futures.addCallback(
                            future,
                            new FutureCallback<>() {
                                @Override
                                public void onSuccess(Boolean result) {
                                    invokeAttachFileIntent(attachmentChoice);
                                }

                                @Override
                                public void onFailure(@NonNull Throwable t) {
                                    if (t instanceof PgpEngine.UserInputRequiredException e) {
                                        startPendingIntent(e.getPendingIntent(), attachmentChoice);
                                    } else {
                                        final String msg = t.getMessage();
                                        if (Strings.isNullOrEmpty(msg)) {
                                            requireXmppActivity().replaceToast(msg);
                                        }
                                    }
                                }
                            },
                            MoreExecutors.directExecutor());
                } else if (mode == Conversation.MODE_MULTI
                        && conversation.getMucOptions().pgpKeysInUse()) {
                    if (conversation.getMucOptions().missingPgpKeys()) {
                        Toast warning =
                                Toast.makeText(
                                        getActivity(),
                                        R.string.missing_public_keys,
                                        Toast.LENGTH_LONG);
                        warning.setGravity(Gravity.CENTER_VERTICAL, 0, 0);
                        warning.show();
                    }
                    invokeAttachFileIntent(attachmentChoice);
                } else {
                    showNoPGPKeyDialog(
                            false,
                            (dialog, which) -> {
                                conversation.setNextEncryption(Message.ENCRYPTION_NONE);
                                requireXmppActivity()
                                        .xmppConnectionService
                                        .updateConversation(conversation);
                                invokeAttachFileIntent(attachmentChoice);
                            });
                }
            } else {
                requireXmppActivity().showInstallPgpDialog();
            }
        } else {
            invokeAttachFileIntent(attachmentChoice);
        }
    }

    private void storeRecentlyUsedQuickAction(final int attachmentChoice) {
        try {
            requireXmppActivity()
                    .getPreferences()
                    .edit()
                    .putString(
                            RECENTLY_USED_QUICK_ACTION,
                            SendButtonAction.of(attachmentChoice).toString())
                    .apply();
        } catch (IllegalArgumentException e) {
            // just do not save
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        final PermissionUtils.PermissionResult permissionResult =
                PermissionUtils.removeBluetoothConnect(permissions, grantResults);
        if (grantResults.length > 0) {
            if (allGranted(permissionResult.grantResults)) {
                switch (requestCode) {
                    case REQUEST_START_DOWNLOAD:
                        if (this.mPendingDownloadableMessage != null) {
                            startDownloadable(this.mPendingDownloadableMessage);
                        }
                        break;
                    case REQUEST_ADD_EDITOR_CONTENT:
                        if (this.mPendingEditorContent != null) {
                            attachEditorContentToConversation(this.mPendingEditorContent);
                        }
                        break;
                    case REQUEST_COMMIT_ATTACHMENTS:
                        commitAttachments();
                        break;
                    case REQUEST_START_AUDIO_CALL:
                        triggerRtpSession(RtpSessionActivity.ACTION_MAKE_VOICE_CALL);
                        break;
                    case REQUEST_START_VIDEO_CALL:
                        triggerRtpSession(RtpSessionActivity.ACTION_MAKE_VIDEO_CALL);
                        break;
                    case ATTACHMENT_CHOICE_RECORD_VOICE:
                        break;
                    default:
                        attachFile(requestCode);
                        break;
                }
            } else {
                @StringRes int res;
                String firstDenied =
                        getFirstDenied(permissionResult.grantResults, permissionResult.permissions);
                if (Manifest.permission.RECORD_AUDIO.equals(firstDenied)) {
                    res = R.string.no_microphone_permission;
                } else if (Manifest.permission.CAMERA.equals(firstDenied)) {
                    res = R.string.no_camera_permission;
                } else {
                    res = R.string.no_storage_permission;
                }
                Toast.makeText(
                                getActivity(),
                                getString(res, getString(R.string.app_name_display)),
                                Toast.LENGTH_SHORT)
                        .show();
            }
        }
        if (writeGranted(grantResults, permissions)) {
            final var service = getXmppConnectionService();
            if (service != null) {
                service.getBitmapCache().evictAll();
                service.restartFileObserver();
            }
            refresh();
        }
        if (cameraGranted(grantResults, permissions) || audioGranted(grantResults, permissions)) {
            XmppConnectionService.toggleForegroundService(requireXmppActivity());
        }
    }

    public void startDownloadable(final Message message) {
        if (!hasPermissions(REQUEST_START_DOWNLOAD, Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            this.mPendingDownloadableMessage = message;
            return;
        }
        Transferable transferable = message.getTransferable();
        if (transferable != null) {
            if (transferable instanceof TransferablePlaceholder && message.hasFileOnRemoteHost()) {
                createNewConnection(message);
                return;
            }
            if (!transferable.start()) {
                Log.d(Config.LOGTAG, "type: " + transferable.getClass().getName());
                Toast.makeText(getActivity(), R.string.not_connected_try_again, Toast.LENGTH_SHORT)
                        .show();
            }
        } else if (message.treatAsDownloadable()
                || message.hasFileOnRemoteHost()
                || MessageUtils.unInitiatedButKnownSize(message)) {
            createNewConnection(message);
        } else {
            Log.d(
                    Config.LOGTAG,
                    message.getConversation().getAccount() + ": unable to start downloadable");
        }
    }

    private void createNewConnection(final Message message) {
        requireXmppActivity()
                .xmppConnectionService
                .getHttpConnectionManager()
                .createNewDownloadConnection(message, true);
    }

    @SuppressLint("InflateParams")
    protected void clearHistoryDialog(final Conversation conversation) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setTitle(R.string.clear_conversation_history);
        final View dialogView =
                requireActivity().getLayoutInflater().inflate(R.layout.dialog_clear_history, null);
        final CheckBox endConversationCheckBox =
                dialogView.findViewById(R.id.end_conversation_checkbox);
        builder.setView(dialogView);
        builder.setNegativeButton(getString(R.string.cancel), null);
        builder.setPositiveButton(
                getString(R.string.confirm),
                (dialog, which) -> {
                    requireXmppActivity()
                            .xmppConnectionService
                            .clearConversationHistory(conversation);
                    if (endConversationCheckBox.isChecked()) {
                        requireXmppActivity()
                                .xmppConnectionService
                                .archiveConversation(conversation);
                        requireConversationsActivity().onConversationArchived(conversation);
                    } else {
                        requireConversationsActivity().onConversationsListItemUpdated();
                        refresh();
                    }
                });
        builder.create().show();
    }

    protected void muteConversationDialog(final Conversation conversation) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setTitle(R.string.disable_notifications);
        final int[] durations = getResources().getIntArray(R.array.mute_options_durations);
        final CharSequence[] labels = new CharSequence[durations.length];
        for (int i = 0; i < durations.length; ++i) {
            if (durations[i] == -1) {
                labels[i] = getString(R.string.until_further_notice);
            } else {
                labels[i] = TimeFrameUtils.resolve(requireContext(), 1000L * durations[i]);
            }
        }
        builder.setItems(
                labels,
                (dialog, which) -> {
                    final long till;
                    if (durations[which] == -1) {
                        till = Long.MAX_VALUE;
                    } else {
                        till = System.currentTimeMillis() + (durations[which] * 1000L);
                    }
                    conversation.setMutedTill(till);
                    requireXmppActivity().xmppConnectionService.updateConversation(conversation);
                    requireXmppActivity().xmppConnectionService.updateConversationUi();
                    requireConversationsActivity().onConversationsListItemUpdated();
                    refresh();
                    requireActivity().invalidateOptionsMenu();
                });
        builder.create().show();
    }

    private boolean hasPermissions(int requestCode, List<String> permissions) {
        final List<String> missingPermissions = new ArrayList<>();
        for (String permission : permissions) {
            if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                            || Config.ONLY_INTERNAL_STORAGE)
                    && permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                continue;
            }
            if (requireActivity().checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                missingPermissions.add(permission);
            }
        }
        if (missingPermissions.isEmpty()) {
            return true;
        } else {
            requestPermissions(missingPermissions.toArray(new String[0]), requestCode);
            return false;
        }
    }

    private boolean hasPermissions(int requestCode, String... permissions) {
        return hasPermissions(requestCode, ImmutableList.copyOf(permissions));
    }

    public void unMuteConversation(final Conversation conversation) {
        conversation.setMutedTill(0);
        requireXmppActivity().xmppConnectionService.updateConversation(conversation);
        requireXmppActivity().xmppConnectionService.updateConversationUi();
        requireConversationsActivity().onConversationsListItemUpdated();
        refresh();
        requireActivity().invalidateOptionsMenu();
    }

    protected void invokeAttachFileIntent(final int attachmentChoice) {
        Intent intent = new Intent();
        boolean chooser = false;
        switch (attachmentChoice) {
            case ATTACHMENT_CHOICE_CHOOSE_IMAGE:
                intent.setAction(Intent.ACTION_GET_CONTENT);
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"image/*", "video/*"});
                chooser = true;
                break;
            case ATTACHMENT_CHOICE_RECORD_VIDEO:
                intent.setAction(MediaStore.ACTION_VIDEO_CAPTURE);
                break;
            case ATTACHMENT_CHOICE_TAKE_PHOTO:
                intent = new Intent(getActivity(), CameraActivity.class);
                break;
            case ATTACHMENT_CHOICE_CHOOSE_FILE:
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setAction(Intent.ACTION_OPEN_DOCUMENT);
                break;
            case ATTACHMENT_CHOICE_RECORD_VOICE:
                intent = new Intent(getActivity(), RecordingActivity.class);
                break;
            case ATTACHMENT_CHOICE_LOCATION:
                intent = GeoHelper.getFetchIntent(requireContext());
                break;
        }
        final Context context = getActivity();
        if (context == null) {
            return;
        }
        try {
            if (chooser) {
                startActivityForResult(
                        Intent.createChooser(intent, getString(R.string.perform_action_with)),
                        attachmentChoice);
            } else {
                startActivityForResult(intent, attachmentChoice);
            }
        } catch (final ActivityNotFoundException e) {
            Toast.makeText(context, R.string.no_application_found, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        // Reflect the voice-to-text setting (it may have been toggled in Settings
        // while this chat was paused).
        refreshComposeLeadingButton();
        // Returning to a chat that has a suspended voice note (e.g. via Back then
        // reopening) — restore the recorder. Posted so it runs after the compose
        // bar settles.
        binding.messagesView.post(this::maybeRestoreSuspendedVoiceNote);
        binding.messagesView.post(this::fireReadEvent);
        // Pad the list below the (overlaying) toolbar so messages never rest
        // under it — including the topmost bubble when the chat is short enough
        // to sit at the bottom (where there's no room to scroll it clear). The
        // chat wallpaper still shows under the toolbar (it's the view
        // background). Posted so the toolbar is laid out first.
        binding.messagesView.post(this::applyToolbarTopPadding);
        // Returning from another activity (reaction picker, etc.) loses the
        // ListView's D-pad selection while the highlight persists — re-sync it
        // so Up/Down continue from the highlighted bubble, not the bottom. No-op
        // when nothing is highlighted (e.g. after a forward cleared it).
        restoreNavSelection();
        updateChatBG();
        // Style the floating date pill like a date separator: sent-bubble fill,
        // received-bubble outline. Re-applied each resume so it picks up theme /
        // "colorful bubbles" changes made in settings.
        if (binding != null && messageListAdapter != null) {
            MessageAdapter.applyDatePillBackground(
                    binding.dateHeaderPill, messageListAdapter.isColorfulChatBubbles());
        }
        // Coming back to the foreground (e.g. after switching apps) doesn't re-open
        // the soft keyboard, so "Direct chat" users lose it. Restore it here — but
        // not when an overlay or another mode owns the input area: the emoji picker
        // is open, the voice recorder is running, or a bubble is keyboard-selected
        // (the user was navigating, not composing).
        if (binding != null
                && !emojiPickerOpen
                && !binding.voiceRecordingView.isRecording()
                && (messageListAdapter == null
                        || messageListAdapter.getNavSelectedUuid() == null)) {
            restoreKeyboardIfAutoOpen();
        }
    }

    private void fireReadEvent() {
        final var c = this.conversation;
        if (c == null) {
            return;
        }
        final String uuid = getLastVisibleMessageUuid();
        if (uuid != null && getActivity() instanceof ConversationsActivity ca) {
            ca.onConversationRead(c, uuid);
        }
    }

    private String getLastVisibleMessageUuid() {
        if (binding == null) {
            return null;
        }
        synchronized (this.messageList) {
            int pos = binding.messagesView.getLastVisiblePosition();
            if (pos >= 0) {
                Message message = null;
                for (int i = pos; i >= 0; --i) {
                    try {
                        message = (Message) binding.messagesView.getItemAtPosition(i);
                    } catch (IndexOutOfBoundsException e) {
                        // should not happen if we synchronize properly. however if that fails we
                        // just gonna try item -1
                        continue;
                    }
                    if (message.getType() != Message.TYPE_STATUS) {
                        break;
                    }
                }
                if (message != null) {
                    return message.getUuid();
                }
            }
        }
        return null;
    }

    private void openWith(final Message message) {
        if (message.isGeoUri()) {
            GeoHelper.view(getActivity(), message);
        } else {
            final DownloadableFile file =
                    requireXmppActivity().xmppConnectionService.getFileBackend().getFile(message);
            ViewUtil.view(requireContext(), file);
        }
    }

    private boolean canAddReaction(final Message message) {
        // A *viewed* view-once (empty body) is "deleted" (bytes wiped) but its
        // tombstone can still be reacted to. A retracted / deleted-for-me
        // view-once (non-empty body) is a true retraction — not reactable.
        final boolean viewedViewOnce =
                message.isViewOnce() && android.text.TextUtils.isEmpty(message.getBody());
        if (message.getStatus() == Message.STATUS_SEND_FAILED
                || (message.isDeleted() && !viewedViewOnce)) {
            return false;
        }
        final var conversational = message.getConversation();
        if (conversational instanceof Conversation c) {
            if (c.getMode() == Conversational.MODE_SINGLE) {
                return true;
            }
            final var mucOptions = c.getMucOptions();
            final boolean occupantSupported = mucOptions.occupantId() && mucOptions.participating();
            if (!occupantSupported) return false;
            final var restrictions = mucOptions.getReactionsRestrictions();
            return restrictions.reactionsPerUserRemaining(message.getReactions());
        }
        return false;
    }

    private void addReaction(final Message message) {
        requireXmppActivity()
                .addReaction(
                        message,
                        reactions -> {
                            requireXmppActivity().sendReactions(message, reactions);
                        });
    }

    private void reportMessage(final Message message) {
        BlockContactDialog.show(
                requireXmppActivity(), conversation.getContact(), message.getServerMsgId());
    }

    private void showErrorMessage(final Message message) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setTitle(R.string.error_message);
        final String errorMessage = message.getErrorMessage();
        final String[] errorMessageParts =
                errorMessage == null ? new String[0] : errorMessage.split("\\u001f");
        final String displayError;
        if (errorMessageParts.length == 2) {
            displayError = errorMessageParts[1];
        } else {
            displayError = errorMessage;
        }
        builder.setMessage(displayError);
        builder.setNegativeButton(
                R.string.copy_to_clipboard,
                (dialog, which) -> {
                    if (requireXmppActivity()
                                    .copyTextToClipboard(displayError, R.string.error_message)
                            && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(
                                        requireContext(),
                                        R.string.error_message_copied_to_clipboard,
                                        Toast.LENGTH_SHORT)
                                .show();
                    }
                });
        builder.setPositiveButton(R.string.confirm, null);
        builder.create().show();
    }

    private void showDeleteDialog(final Message message) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setTitle(R.string.delete);
        final boolean canModerate = canModerateMessage(message);
        final boolean canRetract = canRetractMessage(message);
        final List<String> items = new ArrayList<>();
        if (canModerate) items.add(getString(R.string.moderate_delete));
        if (canRetract) items.add(getString(R.string.delete_for_everyone));
        items.add(getString(R.string.delete_for_me));
        items.add(getString(R.string.cancel));
        // Position indexes built from the same conditional adds above.
        int idx = 0;
        final int idxModerate = canModerate ? idx++ : -1;
        final int idxRetract = canRetract ? idx++ : -1;
        final int idxDeleteForMe = idx;
        final android.widget.ArrayAdapter<String> adapter =
                createDeleteDialogAdapter(items, canModerate || canRetract);
        builder.setAdapter(adapter,
                (dialog, which) -> {
                    if (which == idxModerate) {
                        moderate(message);
                        if (multiSelectMode) exitMultiSelectMode();
                    } else if (which == idxRetract) {
                        showClientSupportWarning(() -> {
                            requireXmppActivity()
                                    .xmppConnectionService
                                    .retractMessage(message);
                            requireConversationsActivity().onConversationsListItemUpdated();
                            refresh();
                            if (multiSelectMode) exitMultiSelectMode();
                        });
                    } else if (which == idxDeleteForMe) {
                        performDeleteForMe(message);
                        if (multiSelectMode) exitMultiSelectMode();
                    } else if (multiSelectMode) {
                        exitMultiSelectMode();
                    }
                });
        final androidx.appcompat.app.AlertDialog dialog = builder.create();
        // Open with a clean selection on the first (delete) option instead of
        // the half-drawn, no-selection state — so the keyboard can immediately
        // arrow between options.
        dialog.setOnShowListener(d -> {
            final android.widget.ListView lv = dialog.getListView();
            if (lv != null) {
                lv.requestFocus();
                lv.setSelection(0);
            }
        });
        dialog.show();
    }

    private List<Message> getSelectedMessages() {
        final List<Message> selected = new ArrayList<>();
        for (final Message m : messageList) {
            if (selectedMessageUuids.contains(m.getUuid())) {
                selected.add(m);
            }
        }
        return selected;
    }

    private View swipingItemView;

    private void setupMultiSelect() {
        final int systemTouchSlop = android.view.ViewConfiguration.get(requireContext()).getScaledTouchSlop();
        final int screenWidth = getResources().getDisplayMetrics().widthPixels;
        final float swipeThreshold = screenWidth * 0.20f;
        final long longPressTimeout = android.view.ViewConfiguration.getLongPressTimeout();
        final float[] downXY = new float[2];
        final int[] downPos = {ListView.INVALID_POSITION};
        final Runnable[] longPressRunnable = {null};
        final boolean[] longPressJustFired = {false};
        final boolean[] scrolledSinceDown = {false};
        final boolean[] swipeActive = {false};
        final boolean[] swipeQuoteFired = {false};
        final boolean[] verticalScrollLock = {false};
        final boolean[] audioSeekLock = {false};
        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

        final String TAG = "SwipeQuote";
        binding.messagesView.setTouchInterceptor(event -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // Let quick reaction button handle its own touches
                    if (multiSelectMode && isTapOnQuickReaction(event)) {
                        return false;
                    }
                    downXY[0] = event.getX();
                    downXY[1] = event.getY();
                    downPos[0] = binding.messagesView.pointToPosition(
                            (int) event.getX(), (int) event.getY());
                    Log.d(TAG, "DOWN pos=" + downPos[0]
                            + " valid=" + (downPos[0] != ListView.INVALID_POSITION)
                            + " selectable=" + (downPos[0] != ListView.INVALID_POSITION && isSelectableMessage(downPos[0]))
                            + " listSize=" + messageList.size()
                            + " multiSelect=" + multiSelectMode);
                    longPressJustFired[0] = false;
                    scrolledSinceDown[0] = false;
                    swipeActive[0] = false;
                    swipeQuoteFired[0] = false;
                    verticalScrollLock[0] = false;
                    audioSeekLock[0] = false;
                    binding.messagesView.setHorizontalSwipe(false);
                    if (swipingItemView != null) {
                        swipingItemView.setTranslationX(0);
                        swipingItemView = null;
                    }
                    // Hit-test once for both waveform and avatar checks
                    final View touchedItem = getItemViewAtTouch(event);
                    final int rawX = (int) event.getRawX();
                    final int rawY = (int) event.getRawY();
                    audioSeekLock[0] = isSeekableWaveformIn(touchedItem, rawX, rawY);
                    final boolean touchOnAvatar = isAvatarIn(touchedItem, rawX, rawY);
                    final boolean touchOnReaction = isReactionChipIn(touchedItem, rawX, rawY);
                    if (longPressRunnable[0] != null) handler.removeCallbacks(longPressRunnable[0]);
                    final int pos = downPos[0];
                    longPressRunnable[0] = () -> {
                        if (touchOnAvatar || touchOnReaction) return;
                        if (pos == ListView.INVALID_POSITION) return;
                        // "File deleted" rows aren't selectable but should
                        // still get a streamlined context menu (Download +
                        // Delete) on long-press, bypassing multi-select.
                        if (pos < messageList.size()) {
                            final Message m = messageList.get(pos);
                            // A *viewed* view-once (empty body) is NOT a plain
                            // "File deleted" row — it long-presses into the
                            // normal selection mode (reaction toolbar + reply /
                            // delete), so exclude it from this streamlined path.
                            final boolean viewedViewOnce =
                                    m.isViewOnce()
                                            && android.text.TextUtils.isEmpty(m.getBody());
                            if (m.isFileOrImage() && m.isDeleted() && !viewedViewOnce) {
                                longPressJustFired[0] = true;
                                selectedMessage = m;
                                contextMenuFromFileDeleted = true;
                                registerForContextMenu(binding.messagesView);
                                binding.messagesView.showContextMenu();
                                unregisterForContextMenu(binding.messagesView);
                                binding.messagesView.performHapticFeedback(
                                        android.view.HapticFeedbackConstants.LONG_PRESS);
                                return;
                            }
                        }
                        if (isSelectableMessage(pos)) {
                            longPressJustFired[0] = true;
                            if (!multiSelectMode) {
                                multiSelectMode = true;
                                selectionBackCallback.setEnabled(true);
                            }
                            toggleMessageSelection(pos);
                            binding.messagesView.performHapticFeedback(
                                    android.view.HapticFeedbackConstants.LONG_PRESS);
                        }
                    };
                    handler.postDelayed(longPressRunnable[0], longPressTimeout);
                    return false;
                case MotionEvent.ACTION_MOVE:
                    final float dx = event.getX() - downXY[0];
                    final float absDx = Math.abs(dx);
                    final float absDy = Math.abs(event.getY() - downXY[1]);

                    if (absDx > systemTouchSlop || absDy > systemTouchSlop) {
                        scrolledSinceDown[0] = true;
                        if (longPressRunnable[0] != null) handler.removeCallbacks(longPressRunnable[0]);
                    }

                    // Once vertical scrolling is detected, lock out swipe for this gesture
                    if (!verticalScrollLock[0] && !swipeActive[0]
                            && absDy > systemTouchSlop && absDy >= absDx) {
                        verticalScrollLock[0] = true;
                    }

                    // Activate swipe mode when horizontal movement dominates
                    if (!swipeActive[0] && !swipeQuoteFired[0] && !verticalScrollLock[0]
                            && !audioSeekLock[0] && !multiSelectMode
                            && absDx > systemTouchSlop * 2 && absDx > absDy * 2.0f
                            && downPos[0] != ListView.INVALID_POSITION
                            && isQuotableMessage(downPos[0])) {
                        swipeActive[0] = true;
                        binding.messagesView.setHorizontalSwipe(true);
                        Log.d(TAG, "SWIPE ACTIVATED absDx=" + absDx + " absDy=" + absDy
                                + " slop*2=" + (systemTouchSlop * 2)
                                + " threshold=" + swipeThreshold);
                    }

                    if (swipeActive[0] && !swipeQuoteFired[0]) {
                        final int firstVis = binding.messagesView.getFirstVisiblePosition();
                        final int childIdx = downPos[0] - firstVis;
                        final View itemView = binding.messagesView.getChildAt(childIdx);
                        Log.d(TAG, "SWIPING dx=" + dx + " absDx=" + absDx
                                + " threshold=" + swipeThreshold
                                + " childIdx=" + childIdx
                                + " itemView=" + (itemView != null ? "found" : "NULL")
                                + " firstVis=" + firstVis + " downPos=" + downPos[0]);
                        if (itemView != null) {
                            swipingItemView = itemView;
                            itemView.setTranslationX(dx);
                        }
                        if (absDx >= swipeThreshold) {
                            swipeQuoteFired[0] = true;
                            final Message m = messageList.get(downPos[0]);
                            Log.d(TAG, "QUOTE FIRED msg=" + m.getBody().substring(0, Math.min(30, m.getBody().length())));
                            binding.messagesView.performHapticFeedback(
                                    android.view.HapticFeedbackConstants.LONG_PRESS);
                            if (swipingItemView != null) {
                                final View sv = swipingItemView;
                                sv.animate()
                                        .translationX(0)
                                        .setDuration(200)
                                        .withEndAction(() -> quoteMessage(m))
                                        .start();
                                swipingItemView = null;
                            }
                        }
                        return true;
                    }

                    // Log when swipe doesn't activate to see why
                    if (!swipeActive[0] && !multiSelectMode && absDx > systemTouchSlop) {
                        Log.d(TAG, "MOVE no-swipe absDx=" + absDx + " absDy=" + absDy
                                + " ratio=" + (absDy > 0 ? absDx/absDy : "inf")
                                + " needRatio=1.5 needAbsDx>" + systemTouchSlop
                                + " pos=" + downPos[0]
                                + " selectable=" + (downPos[0] != ListView.INVALID_POSITION && isSelectableMessage(downPos[0])));
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    Log.d(TAG, (event.getActionMasked() == MotionEvent.ACTION_UP ? "UP" : "CANCEL")
                            + " swipeActive=" + swipeActive[0]
                            + " swipeQuoteFired=" + swipeQuoteFired[0]);
                    if (longPressRunnable[0] != null) handler.removeCallbacks(longPressRunnable[0]);
                    if (swipingItemView != null) {
                        swipingItemView.animate().translationX(0).setDuration(200).start();
                        swipingItemView = null;
                    }
                    final boolean wasSwipe = swipeActive[0] || swipeQuoteFired[0];
                    swipeActive[0] = false;
                    swipeQuoteFired[0] = false;
                    binding.messagesView.setHorizontalSwipe(false);
                    if (wasSwipe) {
                        return true;
                    }
                    if (longPressJustFired[0]) {
                        longPressJustFired[0] = false;
                        return true;
                    }
                    if (event.getActionMasked() == MotionEvent.ACTION_UP
                            && multiSelectMode && !scrolledSinceDown[0]) {
                        // Check if tap is on the quick reaction button
                        if (isTapOnQuickReaction(event)) {
                            return false; // Let the button handle it
                        }
                        final int upPos = binding.messagesView.pointToPosition(
                                (int) event.getX(), (int) event.getY());
                        if (upPos != ListView.INVALID_POSITION && isSelectableMessage(upPos)) {
                            toggleMessageSelection(upPos);
                            return true;
                        }
                    }
                    // Single tap on a bubble (not multi-select, not a swipe/scroll)
                    // toggles the keyboard-nav HIGHLIGHT — so the user can carry
                    // on with the arrow keys from there, or tap again to clear it.
                    // Posted so it doesn't disrupt the tap's own click (media open
                    // / links), and doesn't consume the event. Gated by the
                    // "Tap to select message" master switch.
                    if (event.getActionMasked() == MotionEvent.ACTION_UP
                            && !multiSelectMode && !scrolledSinceDown[0]
                            && new eu.siacs.conversations.AppSettings(requireContext())
                                    .isTapToSelectBubble()) {
                        final int upPos = binding.messagesView.pointToPosition(
                                (int) event.getX(), (int) event.getY());
                        // Skip taps on the avatar, a reaction chip, or interactive
                        // media/controls (image/video viewer, voice-note player,
                        // download button) — those have their own actions and
                        // shouldn't toggle the highlight.
                        final View upRow = binding.messagesView.getChildAt(
                                upPos - binding.messagesView.getFirstVisiblePosition());
                        final int upRawX = (int) event.getRawX();
                        final int upRawY = (int) event.getRawY();
                        final boolean onChrome =
                                isAvatarIn(upRow, upRawX, upRawY)
                                        || isReactionChipIn(upRow, upRawX, upRawY)
                                        || isTapOnMediaOrPlayer(upRow, upRawX, upRawY)
                                        || isTapOnLink(upRow, upRawX, upRawY);
                        if (upPos != ListView.INVALID_POSITION
                                && isNavigablePosition(upPos)
                                && !onChrome) {
                            final Object tappedItem =
                                    binding.messagesView.getItemAtPosition(upPos);
                            final String tappedUuid = tappedItem instanceof Message
                                    ? ((Message) tappedItem).getUuid() : null;
                            // Decide the toggle direction synchronously here, not
                            // inside the posted runnable. If the interceptor delivers
                            // ACTION_UP twice (multi-touch / a re-dispatched gesture),
                            // re-reading the nav selection inside each post would let
                            // the first post clear the highlight and the second
                            // immediately re-select it — the rapid unhighlight/
                            // re-highlight flicker. Capturing it up-front makes both
                            // posts agree (both clear, or both select).
                            final boolean wasSelected = tappedUuid != null
                                    && tappedUuid.equals(
                                            messageListAdapter.getNavSelectedUuid());
                            binding.messagesView.post(() -> {
                                if (binding == null) return;
                                if (wasSelected) {
                                    // Tapping the already-highlighted bubble clears it.
                                    exitBubbleNavigation();
                                } else {
                                    // Capture the tapped bubble's current on-screen
                                    // top so we can hold the list still across the
                                    // focus gain. With stackFromBottom, gaining
                                    // focus re-aligns the freshly selected bubble to
                                    // the top (then ensureSelectionBelowToolbar
                                    // nudges it to clearance) — the first-highlight
                                    // jump. setSelection can't prevent it (ignored
                                    // in touch mode; the focus-gain layout overrides
                                    // any pin), so we correct the scroll in onPreDraw
                                    // below instead — invisibly, before the frame
                                    // draws.
                                    final int fVis = binding.messagesView
                                            .getFirstVisiblePosition();
                                    final View tappedRow = binding.messagesView
                                            .getChildAt(upPos - fVis);
                                    final int clearancePx = Math.max(0, toolbarClearancePx())
                                            + datePillClearancePx();
                                    // Clamp to the clearance: a fully-visible
                                    // bubble (top >= clearance) holds exactly where
                                    // it is, while one tucked under the toolbar
                                    // (top < clearance) does a MINIMAL reveal to
                                    // just below it — instead of the focus gain
                                    // over-scrolling it (the "jumped a lot" case).
                                    // This target matches ensureSelectionBelowToolbar
                                    // so they don't fight.
                                    final int desiredTop = tappedRow != null
                                            ? Math.max(tappedRow.getTop(), clearancePx)
                                            : Integer.MIN_VALUE;
                                    binding.messagesView.requestFocusFromTouch();
                                    selectBubbleAt(upPos);
                                    if (desiredTop != Integer.MIN_VALUE) {
                                        holdSelectionStill(upPos, desiredTop);
                                    }
                                }
                            });
                        } else if (!onChrome
                                && messageListAdapter != null
                                && messageListAdapter.getNavSelectedUuid() != null) {
                            // Tapping the chat background (empty area, or any
                            // non-quotable, non-interactive spot) clears the
                            // keyboard-nav highlight — "tap away to deselect".
                            binding.messagesView.post(() -> {
                                if (binding != null) exitBubbleNavigation();
                            });
                        }
                    }
                    return false;
            }
            return false;
        });
    }

    private boolean isSelectableMessage(final int position) {
        if (position < 0 || position >= messageList.size()) return false;
        final Message m = messageList.get(position);
        // A *viewed* view-once (empty body) is marked "deleted" (bytes wiped)
        // but stays selectable so long-press enters selection mode with the
        // reaction toolbar + reply/delete — same as the web companion. A
        // retracted / deleted-for-me view-once (non-empty body) is a true
        // retraction and stays non-selectable.
        final boolean viewedViewOnce =
                m.isViewOnce() && android.text.TextUtils.isEmpty(m.getBody());
        return m.getType() != Message.TYPE_STATUS
                && m.getType() != Message.TYPE_RTP_SESSION
                && (!m.isDeleted() || viewedViewOnce)
                && m.getEncryption() != Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE
                && m.getEncryption() != Message.ENCRYPTION_AXOLOTL_FAILED
                && m.getEncryption() != Message.ENCRYPTION_DECRYPTION_FAILED;
    }

    private boolean isQuotableMessage(final int position) {
        if (cannotParticipate()) return false; // no swipe-to-reply when not participating
        if (!isSelectableMessage(position)) return false;
        final Message m = messageList.get(position);
        return isMessageSentOrReceived(m);
    }

    private static boolean isMessageSentOrReceived(final Message m) {
        final int s = m.getStatus();
        return s == Message.STATUS_RECEIVED
                || s == Message.STATUS_SEND
                || s == Message.STATUS_SEND_RECEIVED
                || s == Message.STATUS_SEND_DISPLAYED;
    }

    private View getItemViewAtTouch(MotionEvent event) {
        final int pos = binding.messagesView.pointToPosition(
                (int) event.getX(), (int) event.getY());
        if (pos == ListView.INVALID_POSITION) return null;
        return binding.messagesView.getChildAt(
                pos - binding.messagesView.getFirstVisiblePosition());
    }

    private boolean isRawTouchInView(View v, int rawX, int rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        final int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + v.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + v.getHeight();
    }

    private boolean isAvatarIn(View itemView, int rawX, int rawY) {
        if (itemView == null) return false;
        final View avatar = itemView.findViewById(R.id.message_photo);
        return isRawTouchInView(avatar, rawX, rawY);
    }

    private boolean isReactionChipIn(View itemView, int rawX, int rawY) {
        if (itemView == null) return false;
        final View reactions = itemView.findViewById(R.id.reactions);
        return isRawTouchInView(reactions, rawX, rawY);
    }

    /** Interactive content that consumes a tap (image & video thumbnail, the
     *  voice-note player, the download button, the reply QUOTE block — which
     *  jumps to the original — and the URL-preview card, which opens the link
     *  or, for a reply that quotes a link preview, jumps to the original) —
     *  tapping these opens/plays/jumps, so they must NOT also toggle the
     *  keyboard-nav highlight. The reply text below the quote is the separate
     *  message_body, so tapping that still highlights. (Plain URLs and text
     *  quotes inside message_body are ClickableSpans, handled by isTapOnLink.) */
    private boolean isTapOnMediaOrPlayer(View itemView, int rawX, int rawY) {
        if (itemView == null) return false;
        return isRawTouchInView(itemView.findViewById(R.id.message_image), rawX, rawY)
                || isRawTouchInView(itemView.findViewById(R.id.audio_player), rawX, rawY)
                || isRawTouchInView(itemView.findViewById(R.id.download_button), rawX, rawY)
                || isRawTouchInView(itemView.findViewById(R.id.quote_media_container), rawX, rawY)
                || isRawTouchInView(itemView.findViewById(R.id.quote_audio_player), rawX, rawY)
                || isRawTouchInView(itemView.findViewById(R.id.url_preview_card), rawX, rawY);
    }

    /** Whether the tap landed on a clickable link span inside the message body.
     *  Those open the URL via ClickableMovementMethod, so the tap must not also
     *  toggle the keyboard-nav highlight. Uses the same coordinate→offset→span
     *  hit-test the movement method itself uses, so it matches exactly when a
     *  link would fire. */
    private boolean isTapOnLink(View itemView, int rawX, int rawY) {
        if (itemView == null) return false;
        final View body = itemView.findViewById(R.id.message_body);
        if (!(body instanceof android.widget.TextView)) return false;
        final android.widget.TextView tv = (android.widget.TextView) body;
        if (tv.getVisibility() != View.VISIBLE) return false;
        final CharSequence text = tv.getText();
        if (!(text instanceof android.text.Spanned)) return false;
        final android.text.Layout layout = tv.getLayout();
        if (layout == null) return false;
        final int[] loc = new int[2];
        tv.getLocationOnScreen(loc);
        int x = rawX - loc[0];
        int y = rawY - loc[1];
        if (x < 0 || y < 0 || x > tv.getWidth() || y > tv.getHeight()) return false;
        x -= tv.getTotalPaddingLeft();
        y -= tv.getTotalPaddingTop();
        x += tv.getScrollX();
        y += tv.getScrollY();
        final int line = layout.getLineForVertical(y);
        final int off = layout.getOffsetForHorizontal(line, x);
        final android.text.style.ClickableSpan[] links =
                ((android.text.Spanned) text)
                        .getSpans(off, off, android.text.style.ClickableSpan.class);
        return links.length > 0;
    }

    private boolean isSeekableWaveformIn(View itemView, int rawX, int rawY) {
        if (itemView == null) return false;
        return isSeekableWaveformAt(itemView, R.id.progress, rawX, rawY)
                || isSeekableWaveformAt(itemView, R.id.quote_progress, rawX, rawY);
    }

    private boolean isSeekableWaveformAt(View root, int viewId, int rawX, int rawY) {
        final View v = root.findViewById(viewId);
        if (!(v instanceof eu.siacs.conversations.ui.widget.WaveformView wv)) return false;
        return wv.isSeekEnabled() && isRawTouchInView(wv, rawX, rawY);
    }

    private boolean isTapOnQuickReaction(MotionEvent event) {
        final int x = (int) event.getRawX();
        final int y = (int) event.getRawY();
        for (int i = 0; i < binding.messagesView.getChildCount(); i++) {
            final View child = binding.messagesView.getChildAt(i);
            final View btn = child.findViewById(R.id.quick_reaction);
            if (btn != null && btn.getVisibility() == View.VISIBLE) {
                final int[] loc = new int[2];
                btn.getLocationOnScreen(loc);
                if (x >= loc[0] && x <= loc[0] + btn.getWidth()
                        && y >= loc[1] && y <= loc[1] + btn.getHeight()) {
                    return true;
                }
            }
        }
        return false;
    }

    private void toggleMessageSelection(final int position) {
        toggleMessageSelection(position, true);
    }

    private void toggleMessageSelection(final int position, final boolean showQuickReaction) {
        if (position < 0 || position >= messageList.size()) return;
        final String uuid = messageList.get(position).getUuid();
        if (selectedMessageUuids.contains(uuid)) {
            selectedMessageUuids.remove(uuid);
        } else {
            selectedMessageUuids.add(uuid);
        }
        if (selectedMessageUuids.size() > 1) {
            multiSelectWasMultiple = true;
        }
        updateSelectionHighlights();
        // Show quick reaction popup for single selection (touch only — keyboard
        // selection skips it so it doesn't steal focus from the message list).
        if (showQuickReaction && selectedMessageUuids.size() == 1 && !multiSelectWasMultiple) {
            if (quickReactionPopup != null) quickReactionPopup.dismiss();
            final Message msg = messageList.get(position);
            if (canAddReaction(msg)) {
                final View child = binding.messagesView.getChildAt(
                        position - binding.messagesView.getFirstVisiblePosition());
                if (child != null) {
                    showQuickReactionPopup(child, msg);
                }
            }
        }
        if (selectedMessageUuids.isEmpty()) {
            exitMultiSelectMode();
        } else {
            showSelectionBar();
        }
    }

    private void exitMultiSelectMode() {
        multiSelectMode = false;
        multiSelectWasMultiple = false;
        selectedMessageUuids.clear();
        selectionBackCallback.setEnabled(false);
        if (isAdded()) {
            updateSelectionHighlights();
        }
        // Always hide the bar — it lives on the activity, so it must come down
        // even while the fragment is detaching (back out of the chat); otherwise
        // it lingers over the overview. hideSelectionBar() is null-safe.
        hideSelectionBar();
    }

    private boolean selectionBarSetup = false;
    private android.os.Handler typingClearHandler;
    // Re-emit "composing" while the user keeps typing (XEP-0085 sends it once),
    // so the recipient's "typing…" indicator doesn't time out mid-typing.
    private volatile boolean composingActive = false;
    private volatile long lastComposingSentMs = 0L;
    private static final long COMPOSING_REFRESH_MS = 3000L;

    private void showSelectionBar() {
        final var activity = requireActivity();
        final View bar = activity.findViewById(R.id.selection_bar);
        final View toolbar = activity.findViewById(R.id.toolbar);
        final View avatar = activity.findViewById(R.id.toolbar_avatar);
        if (bar == null) return;

        if (!selectionBarSetup) {
            selectionBarSetup = true;
            activity.findViewById(R.id.selection_close).setOnClickListener(v -> exitMultiSelectMode());
            activity.findViewById(R.id.selection_reply).setOnClickListener(v -> {
                final List<Message> sel = getSelectedMessages();
                if (!sel.isEmpty()) { quoteMessage(sel.get(0)); exitMultiSelectMode(); }
            });
            activity.findViewById(R.id.selection_forward).setOnClickListener(v -> {
                final List<Message> sel = getSelectedMessages();
                if (!sel.isEmpty()) {
                    final java.util.ArrayList<String> bodies = new java.util.ArrayList<>();
                    final java.util.ArrayList<android.net.Uri> fileUris = new java.util.ArrayList<>();
                    final java.util.ArrayList<String> fileMimes = new java.util.ArrayList<>();
                    for (final Message msg : sel) {
                        // View-once media is never forwardable.
                        if (msg.isViewOnce()) continue;
                        if (msg.isFileOrImage() || msg.treatAsDownloadable()) {
                            final var file = requireXmppActivity().xmppConnectionService.getFileBackend().getFile(msg);
                            if (file != null && file.exists()) {
                                fileUris.add(android.net.Uri.fromFile(file));
                                fileMimes.add(msg.getMimeType() != null ? msg.getMimeType() : "application/octet-stream");
                            }
                        } else if (msg.getBody() != null && !msg.getBody().isEmpty()) {
                            bodies.add(msg.getBody());
                        }
                    }
                    if (!bodies.isEmpty() || !fileUris.isEmpty()) {
                        final Intent fwdIntent = new Intent(requireContext(), ForwardActivity.class);
                        fwdIntent.putStringArrayListExtra(ForwardActivity.EXTRA_FORWARD_BODIES, bodies);
                        fwdIntent.putParcelableArrayListExtra(ForwardActivity.EXTRA_FORWARD_FILES, fileUris);
                        fwdIntent.putStringArrayListExtra(ForwardActivity.EXTRA_FORWARD_MIMES, fileMimes);
                        fwdIntent.putExtra(ForwardActivity.EXTRA_ACCOUNT,
                                conversation.getAccount().getJid().asBareJid().toString());
                        // Only carry a URL preview through multi-select
                        // forward when exactly one text message is selected
                        // — mapping multiple previews onto multiple bodies
                        // isn't worth the complexity for this rare case.
                        if (sel.size() == 1
                                && bodies.size() == 1
                                && sel.get(0).hasUrlPreview()) {
                            fwdIntent.putExtra(
                                    ForwardActivity.EXTRA_FORWARD_URL_PREVIEW,
                                    sel.get(0).getUrlPreview().toJson());
                        }
                        startActivity(fwdIntent);
                    }
                    exitMultiSelectMode();
                }
            });
            activity.findViewById(R.id.selection_copy).setOnClickListener(v -> {
                final List<Message> sel = getSelectedMessages();
                if (!sel.isEmpty()) {
                    ShareUtil.copyToClipboard(requireXmppActivity(), sel.get(0));
                    exitMultiSelectMode();
                }
            });
            activity.findViewById(R.id.selection_edit).setOnClickListener(v -> {
                final List<Message> sel = getSelectedMessages();
                if (!sel.isEmpty()) { correctMessage(sel.get(0)); exitMultiSelectMode(); }
            });
            activity.findViewById(R.id.selection_delete).setOnClickListener(v -> {
                final List<Message> sel = getSelectedMessages();
                if (!sel.isEmpty()) showDeleteDialog(sel);
            });
            activity.findViewById(R.id.selection_more).setOnClickListener(v -> {
                final List<Message> sel = getSelectedMessages();
                if (!sel.isEmpty()) {
                    selectedMessage = sel.get(0);
                    contextMenuFromActionMode = true;
                    registerForContextMenu(binding.messagesView);
                    binding.messagesView.showContextMenu();
                    unregisterForContextMenu(binding.messagesView);
                }
            });
        }

        // Update visibility based on selection
        final List<Message> sel = getSelectedMessages();
        final boolean single = sel.size() == 1;
        final boolean multi = sel.size() > 1;
        ((android.widget.TextView) activity.findViewById(R.id.selection_count)).setText(String.valueOf(selectedMessageUuids.size()));

        // Determine if all selected messages are mine (sent)
        boolean allMine = true;
        boolean anyMine = false;
        for (final Message m : sel) {
            if (m.getStatus() == Message.STATUS_RECEIVED) {
                allMine = false;
            } else {
                anyMine = true;
            }
        }

        boolean showReply = false;
        boolean showEdit = false;
        boolean showDelete = false;
        boolean showMore = false;
        boolean showCopy = false;
        // View-once media is never replyable/forwardable. Forward stays available
        // for a multi-selection as long as at least one item isn't view-once.
        boolean showForward = false;
        for (final Message m : sel) {
            if (!m.isViewOnce()) {
                showForward = true;
                break;
            }
        }

        if (single && !sel.isEmpty()) {
            final Message m = sel.get(0);
            final boolean isMine = m.getStatus() != Message.STATUS_RECEIVED;
            // A *viewed* view-once tombstone (empty body) gets a trimmed bar to
            // match the web companion: reply + delete (+ the reaction toolbar),
            // no forward / copy / edit / kebab.
            final boolean viewedViewOnce =
                    m.isViewOnce() && android.text.TextUtils.isEmpty(m.getBody());
            // Reply: any sent/received message (view-once is quoted as "(1) Photo").
            showReply = isMessageSentOrReceived(m);
            // Edit: only my editable text messages (private "whispered"
            // messages are TYPE_PRIVATE and intentionally not editable).
            showEdit = isMine && m.getType() == Message.TYPE_TEXT && m.isLastCorrectableMessage();
            // Delete: my messages, or any message I can moderate as
            // admin (XEP-0425) — opens the same delete dialog with the
            // "Delete as moderator" entry already pre-gated. A viewed view-once
            // is deletable for me, so the delete icon shows in the header too.
            showDelete = isMine || canModerateMessage(m) || viewedViewOnce;
            // Kebab: always for single — except a viewed view-once, which
            // exposes its full set (reply / delete) as direct icons already.
            showMore = !viewedViewOnce;
            // Copy: any text-bearing message that isn't a file, encrypted failure, geo, or pending download
            final boolean encryptedForCopy =
                    m.getEncryption() == Message.ENCRYPTION_DECRYPTION_FAILED
                            || m.getEncryption() == Message.ENCRYPTION_PGP;
            showCopy = !m.isFileOrImage()
                    && !encryptedForCopy
                    && !m.isGeoUri()
                    && !m.treatAsDownloadable()
                    && !MessageUtils.unInitiatedButKnownSize(m)
                    && m.getTransferable() == null
                    && m.getBody() != null
                    && !m.getBody().isEmpty();
        } else if (multi) {
            // Delete: always available for multi
            showDelete = true;
            // Kebab: hidden for multi
            showMore = false;
        }

        // Visitor in a moderated room: hide the participation-only direct actions
        // (reply/edit/delete). The kebab stays — it opens the bubble menu, which keeps
        // read-only actions like Share, Copy and Forward.
        if (cannotParticipate()) {
            showReply = false;
            showEdit = false;
            showDelete = false;
        }
        activity.findViewById(R.id.selection_reply).setVisibility(showReply ? View.VISIBLE : View.GONE);
        activity.findViewById(R.id.selection_forward).setVisibility(showForward ? View.VISIBLE : View.GONE);
        activity.findViewById(R.id.selection_copy).setVisibility(showCopy ? View.VISIBLE : View.GONE);
        activity.findViewById(R.id.selection_edit).setVisibility(showEdit ? View.VISIBLE : View.GONE);
        activity.findViewById(R.id.selection_delete).setVisibility(showDelete ? View.VISIBLE : View.GONE);
        activity.findViewById(R.id.selection_more).setVisibility(showMore ? View.VISIBLE : View.GONE);

        bar.setVisibility(View.VISIBLE);
        toolbar.setVisibility(View.GONE);
        avatar.setVisibility(View.GONE);
    }

    private void hideSelectionBar() {
        final Activity activity = getActivity();
        if (activity == null) return;
        final var selBar = activity.findViewById(R.id.selection_bar);
        final var toolbar = activity.findViewById(R.id.toolbar);
        final var avatar = activity.findViewById(R.id.toolbar_avatar);
        if (selBar != null) selBar.setVisibility(View.GONE);
        if (toolbar != null) toolbar.setVisibility(View.VISIBLE);
        // showSelectionBar sets the inner avatar view to GONE; setTitleAndSubtitle
        // only manages the avatar *frame*'s visibility, so without restoring the
        // inner view here the avatar stays invisible after exiting multi-select.
        if (avatar != null) avatar.setVisibility(View.VISIBLE);
        // Restore toolbar title, avatar, and colors
        if (activity instanceof ConversationsActivity ca) {
            ca.invalidateActionBarTitle();
        }
    }

    private void showDeleteDialog(final List<Message> messages) {
        if (messages.size() == 1) {
            showDeleteDialog(messages.get(0));
        } else {
            showMultiDeleteDialog();
        }
    }

    private void updateSelectionHighlights() {
        final boolean singleSelected = selectedMessageUuids.size() == 1;
        final String selectedUuid = singleSelected
                ? selectedMessageUuids.iterator().next() : null;
        // Mirror the adapter's row highlight so this direct repaint doesn't wipe
        // the keyboard cursor: cursor (blue) wins, then selected (green), else
        // none. navUuid is null for touch selection, so that path is unchanged.
        final String navUuid = messageListAdapter.getNavSelectedUuid();
        View selectedView = null;
        Message selectedMsg = null;
        for (int i = 0; i < binding.messagesView.getChildCount(); i++) {
            final int position = binding.messagesView.getFirstVisiblePosition() + i;
            final android.view.View child = binding.messagesView.getChildAt(i);
            if (child == null) continue;
            final View qr = child.findViewById(R.id.quick_reaction);
            if (qr != null) qr.setVisibility(View.GONE);
            if (position >= 0 && position < messageList.size()) {
                final String uuid = messageList.get(position).getUuid();
                if (navUuid != null && navUuid.equals(uuid)) {
                    child.setBackgroundColor(0x30008268);
                } else if (selectedMessageUuids.contains(uuid)) {
                    child.setBackgroundColor(0x30008268);
                    if (singleSelected && uuid.equals(selectedUuid)) {
                        selectedView = child;
                        selectedMsg = messageList.get(position);
                    }
                } else {
                    child.setBackground(null);
                }
            } else {
                child.setBackground(null);
            }
        }
        // Dismiss popup if selection changed to multi or deselected
        if (!singleSelected || multiSelectWasMultiple) {
            if (quickReactionPopup != null) {
                quickReactionPopup.dismiss();
                quickReactionPopup = null;
                quickReactionMessageUuid = null;
            }
        }
    }

    private void showQuickReactionPopup(final View anchor, final Message message) {
        quickReactionMessageUuid = message.getUuid();
        quickReactionPopup = new eu.siacs.conversations.ui.widget.QuickReactionPopup(requireContext());
        quickReactionPopup.setOnEmojiSelectedListener(emoji -> {
            // Toggle reaction: collect existing own reactions, toggle the selected one
            final var existing = message.getReactions();
            final var ownJid = conversation.getAccount().getJid().asBareJid();
            final java.util.List<String> reactions = new java.util.ArrayList<>();
            boolean found = false;
            if (existing != null) {
                for (final var r : existing) {
                    final boolean isOwn = !r.received;
                    if (isOwn && r.normalizedReaction().equals(emoji)) {
                        found = true;
                    } else if (isOwn) {
                        reactions.add(r.normalizedReaction());
                    }
                }
            }
            if (!found) {
                reactions.add(emoji);
                binding.emojiPicker.recordEmojiUsage(emoji);
            }
            requireXmppActivity().sendReactions(message, reactions);
            exitMultiSelectMode();
        });
        quickReactionPopup.setOnMoreClickedListener(() -> {
            final var intent = new android.content.Intent(requireContext(),
                    eu.siacs.conversations.ui.AddReactionActivity.class);
            intent.putExtra("conversation", message.getConversation().getUuid());
            intent.putExtra("message", message.getUuid());
            startActivity(intent);
            exitMultiSelectMode();
        });
        quickReactionPopup.setOnDismissListener(() -> quickReactionPopup = null);
        final var popupRef = quickReactionPopup;
        anchor.post(() -> {
            if (popupRef == quickReactionPopup && quickReactionPopup != null) {
                quickReactionPopup.showNearView(anchor);
            }
        });
    }

    private android.widget.ArrayAdapter<String> createDeleteDialogAdapter(
            final List<String> items, final boolean hasRetractOption) {
        final String moderateDelete = getString(R.string.moderate_delete);
        final String retractForEveryone = getString(R.string.delete_for_everyone);
        final String deleteForMe = getString(R.string.delete_for_me);
        final String cancel = getString(R.string.cancel);
        final int redColor = com.google.android.material.color.MaterialColors.getColor(
                requireView(), androidx.appcompat.R.attr.colorError);
        final int moderateColor = androidx.core.content.ContextCompat.getColor(
                requireContext(), R.color.moderate_delete_text);
        final int primaryColor = com.google.android.material.color.MaterialColors.getColor(
                requireView(), androidx.appcompat.R.attr.colorPrimary);
        final int mutedColor = 0xFF8696A0;
        return new android.widget.ArrayAdapter<>(
                requireActivity(),
                android.R.layout.simple_list_item_1,
                items) {
            @Override
            public android.view.View getView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                final android.view.View view = super.getView(position, convertView, parent);
                if (view instanceof android.widget.TextView tv) {
                    tv.setGravity(android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL);
                    final String text = getItem(position);
                    if (moderateDelete.equals(text)) {
                        tv.setTextColor(moderateColor);
                    } else if (retractForEveryone.equals(text)) {
                        tv.setTextColor(redColor);
                    } else if (deleteForMe.equals(text)) {
                        tv.setTextColor(primaryColor);
                    } else if (cancel.equals(text)) {
                        tv.setTextColor(mutedColor);
                    }
                }
                return view;
            }
        };
    }

    private boolean canRetractMessage(final Message message) {
        final boolean retractableMuc =
                !(message.getConversation() instanceof Conversation c
                                && c.getMode() == Conversation.MODE_MULTI)
                        || ((Conversation) message.getConversation())
                                .getMucOptions()
                                .stableId();
        final boolean alreadyRetracted = message.isDeleted() && !message.isFileOrImage();
        return retractableMuc
                && message.getStatus() != Message.STATUS_RECEIVED
                && message.getStatus() != Message.STATUS_SEND_FAILED
                && !alreadyRetracted
                && message.getType() != Message.TYPE_RTP_SESSION
                && message.getType() != Message.TYPE_STATUS;
    }

    private boolean canModerateMessage(final Message message) {
        if (!(message.getConversation() instanceof Conversation c)
                || c.getMode() != Conversation.MODE_MULTI) {
            return false;
        }
        final var muc = c.getMucOptions();
        final boolean alreadyRetracted = message.isDeleted() && !message.isFileOrImage();
        return muc.stableId()
                && muc.moderation()
                && muc.getSelf().ranks(Role.MODERATOR)
                && message.getServerMsgId() != null
                && !alreadyRetracted
                && message.getType() != Message.TYPE_RTP_SESSION
                && message.getType() != Message.TYPE_STATUS;
    }

    private void showMultiDeleteDialog() {
        final List<Message> selected = getSelectedMessages();
        if (selected.isEmpty()) {
            exitMultiSelectMode();
            return;
        }
        final boolean anyCanModerate = selected.stream().anyMatch(this::canModerateMessage);
        final boolean allCanModerate = selected.stream().allMatch(this::canModerateMessage);
        final boolean anyCanRetract = selected.stream().anyMatch(this::canRetractMessage);
        final boolean allCanRetract = selected.stream().allMatch(this::canRetractMessage);

        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setTitle(getResources().getQuantityString(
                R.plurals.delete_n_messages, selected.size(), selected.size()));

        final List<String> items = new ArrayList<>();
        if (anyCanModerate) items.add(getString(R.string.moderate_delete));
        if (anyCanRetract) items.add(getString(R.string.delete_for_everyone));
        items.add(getString(R.string.delete_for_me));
        items.add(getString(R.string.cancel));

        int idx = 0;
        final int idxModerate = anyCanModerate ? idx++ : -1;
        final int idxRetract = anyCanRetract ? idx++ : -1;
        final int idxDeleteForMe = idx;
        final android.widget.ArrayAdapter<String> adapter =
                createDeleteDialogAdapter(items, anyCanModerate || anyCanRetract);

        builder.setAdapter(adapter, (dialog, which) -> {
            if (which == idxModerate) {
                if (allCanModerate) {
                    moderateSelected(selected);
                } else {
                    showPartialModerateWarning(selected);
                }
            } else if (which == idxRetract) {
                if (allCanRetract) {
                    showMultiClientSupportWarning(selected);
                } else {
                    showPartialRetractWarning(selected);
                }
            } else if (which == idxDeleteForMe) {
                for (final Message m : selected) performDeleteForMe(m);
                exitMultiSelectMode();
            }
            // Cancel: leave selection intact
        });
        builder.create().show();
    }

    private void moderateSelected(final List<Message> selected) {
        for (final Message m : selected) {
            if (canModerateMessage(m)) moderate(m);
        }
        exitMultiSelectMode();
    }

    private void showPartialModerateWarning(final List<Message> selected) {
        final androidx.appcompat.app.AlertDialog dialog =
                new MaterialAlertDialogBuilder(requireActivity())
                        .setMessage(R.string.multi_delete_partial_retract_warning)
                        .setPositiveButton(
                                R.string.continue_btn,
                                (d, w) -> moderateSelected(selected))
                        .setNegativeButton(R.string.cancel, null)
                        .create();
        dialog.setOnShowListener(d -> {
            final int redColor = com.google.android.material.color.MaterialColors.getColor(
                    requireView(), androidx.appcompat.R.attr.colorError);
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                    .setTextColor(redColor);
        });
        dialog.show();
    }

    private void showPartialRetractWarning(final List<Message> selected) {
        final androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireActivity())
                .setMessage(R.string.multi_delete_partial_retract_warning)
                .setPositiveButton(R.string.continue_btn, (d, w) -> showMultiClientSupportWarning(selected))
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> {
            final int redColor = com.google.android.material.color.MaterialColors.getColor(
                    requireView(), androidx.appcompat.R.attr.colorError);
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setTextColor(redColor);
        });
        dialog.show();
    }

    private void showMultiClientSupportWarning(final List<Message> selected) {
        showClientSupportWarning(() -> {
            for (final Message m : selected) {
                if (canRetractMessage(m)) {
                    requireXmppActivity()
                            .xmppConnectionService
                            .retractMessage(m);
                } else {
                    performDeleteForMe(m);
                }
            }
            requireConversationsActivity().onConversationsListItemUpdated();
            refresh();
            exitMultiSelectMode();
        });
    }

    private void showClientSupportWarning(final Runnable onConfirm) {
        final androidx.appcompat.app.AlertDialog dialog =
                new MaterialAlertDialogBuilder(requireActivity())
                        .setMessage(R.string.multi_delete_client_support_warning)
                        .setPositiveButton(R.string.delete, (d, w) -> onConfirm.run())
                        .setNegativeButton(R.string.cancel, null)
                        .create();
        dialog.setOnShowListener(d -> {
            final int redColor = com.google.android.material.color.MaterialColors.getColor(
                    requireView(), androidx.appcompat.R.attr.colorError);
            final android.widget.Button positive =
                    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
            positive.setTextColor(redColor);
            // Land focus on Delete (not the focusable message text) so it's
            // clearly highlighted and arrows jump between Cancel/Delete.
            positive.requestFocus();
        });
        dialog.show();
    }

    private void deleteMessageForMe(final Message message) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setNegativeButton(R.string.cancel, null);
        builder.setTitle(R.string.delete_for_me);
        builder.setMessage(R.string.delete_message_for_me_dialog_msg);
        builder.setPositiveButton(
                R.string.confirm,
                (dialog, which) -> {
                    performDeleteForMe(message);
                });
        builder.create().show();
    }

    private void performDeleteForMe(final Message message) {
        if (message.getConversation() instanceof Conversation c) {
            if (message.getStatus() == Message.STATUS_SEND_FAILED) {
                // A failed message was never actually sent — remove it entirely
                // rather than leaving a "deleted" tombstone for something that
                // never reached anyone.
                requireXmppActivity().xmppConnectionService.deleteMessageCompletely(message);
                requireConversationsActivity().onConversationsListItemUpdated();
                refresh();
                return;
            }
            final Transferable transferable = message.getTransferable();
            if (transferable != null) {
                transferable.cancel();
            }
            if (message.isFileOrImage()) {
                requireXmppActivity()
                        .xmppConnectionService
                        .getFileBackend()
                        .deleteFile(message);
                requireXmppActivity()
                        .xmppConnectionService
                        .evictPreview(message.getUuid());
            }
            message.setBody(getString(R.string.message_deleted_for_me));
            message.setType(Message.TYPE_TEXT);
            message.setDeleted(true);
            message.setOob(false);
            message.setRelativeFilePath(null);
            message.resetFileParams();
            requireXmppActivity()
                    .xmppConnectionService
                    .updateMessage(message, true);
            requireConversationsActivity().onConversationsListItemUpdated();
            refresh();
        }
    }

    private void moderate(final Message message) {
        final var manager =
                message.getConversation()
                        .getAccount()
                        .getXmppConnection()
                        .getManager(ModerationManager.class);
        final FutureCallback<Void> callback =
                new FutureCallback<Void>() {
                    @Override
                    public void onSuccess(Void result) {}

                    @Override
                    public void onFailure(@NonNull Throwable t) {
                        Log.d(Config.LOGTAG, "could not moderate message", t);
                        Toast.makeText(
                                        requireActivity(),
                                        R.string.could_not_moderate_message,
                                        Toast.LENGTH_LONG)
                                .show();
                    }
                };
        if (isAckedModerationDisclaimer()) {
            final var future = manager.moderate(message);
            Futures.addCallback(future, callback, ContextCompat.getMainExecutor(requireActivity()));
        } else {
            final DialogModerationBinding viewBinding =
                    DataBindingUtil.inflate(
                            requireActivity().getLayoutInflater(),
                            R.layout.dialog_moderation,
                            null,
                            false);
            final MaterialAlertDialogBuilder builder =
                    new MaterialAlertDialogBuilder(requireActivity());
            builder.setNegativeButton(R.string.cancel, null);
            builder.setView(viewBinding.getRoot());
            builder.setTitle(R.string.delete_message);
            builder.setPositiveButton(
                    R.string.confirm,
                    (dialog, which) -> {
                        if (viewBinding.doNotShowAgain.isChecked()) {
                            ackModeration = Instant.now().plus(Duration.ofMinutes(5));
                        }
                        final var future = manager.moderate(message);
                        Futures.addCallback(
                                future, callback, ContextCompat.getMainExecutor(requireActivity()));
                    });
            builder.create().show();
        }
    }

    private void resendMessage(final Message message, final boolean forceP2P) {
        if (message.isFileOrImage()) {
            if (!(message.getConversation() instanceof Conversation conversation)) {
                return;
            }
            final DownloadableFile file =
                    requireXmppActivity().xmppConnectionService.getFileBackend().getFile(message);
            if ((file.exists() && file.canRead()) || message.hasFileOnRemoteHost()) {
                final XmppConnection xmppConnection = conversation.getAccount().getXmppConnection();
                if (!message.hasFileOnRemoteHost()
                        && xmppConnection != null
                        && conversation.getMode() == Conversational.MODE_SINGLE
                        && (!xmppConnection
                                        .getManager(HttpUploadManager.class)
                                        .isAvailableForSize(message.getFileParams().getSize())
                                || forceP2P)) {
                    requireXmppActivity()
                            .selectPresence(
                                    conversation,
                                    () -> {
                                        message.setCounterpart(conversation.getNextCounterpart());
                                        requireXmppActivity()
                                                .xmppConnectionService
                                                .resendFailedMessages(message, forceP2P);
                                        new Handler()
                                                .post(
                                                        () -> {
                                                            int size = messageList.size();
                                                            this.binding.messagesView.setSelection(
                                                                    size - 1);
                                                        });
                                    });
                    return;
                }
            } else if (!Compatibility.hasStoragePermission(getActivity())) {
                Toast.makeText(requireContext(), R.string.no_storage_permission, Toast.LENGTH_SHORT)
                        .show();
                return;
            } else {
                Toast.makeText(requireContext(), R.string.file_deleted, Toast.LENGTH_SHORT).show();
                message.setDeleted(true);
                requireXmppActivity().xmppConnectionService.updateMessage(message, false);
                requireConversationsActivity().onConversationsListItemUpdated();
                refresh();
                return;
            }
        }
        requireXmppActivity().xmppConnectionService.resendFailedMessages(message, false);
        new Handler()
                .post(
                        () -> {
                            int size = messageList.size();
                            this.binding.messagesView.setSelection(size - 1);
                        });
    }

    private void cancelTransmission(Message message) {
        Transferable transferable = message.getTransferable();
        if (transferable != null) {
            transferable.cancel();
        } else if (message.getStatus() != Message.STATUS_RECEIVED) {
            requireXmppActivity()
                    .xmppConnectionService
                    .markMessage(
                            message, Message.STATUS_SEND_FAILED, Message.ERROR_MESSAGE_CANCELLED);
        }
    }

    private void retryDecryption(Message message) {
        message.setEncryption(Message.ENCRYPTION_PGP);
        requireConversationsActivity().onConversationsListItemUpdated();
        refresh();
        conversation.getAccount().getPgpDecryptionService().decrypt(message, false);
    }

    public void privateMessageWith(final Jid counterpart) {
        ChatStateManager.send(conversation, Config.DEFAULT_CHAT_STATE);
        this.binding.textinput.setText("");
        this.conversation.setNextCounterpart(counterpart);
        updateChatMsgHint();
        updateSendButton();
        updateEditablity();
    }

    private void correctMessage(final Message message) {
        this.conversation.setCorrectingMessage(message);
        final Editable editable = binding.textinput.getText();
        this.conversation.setDraftMessage(CharSequences.nullToEmpty(editable));
        this.binding.textinput.setText("");
        this.binding.textinput.append(message.getBody());
        correctionBackCallback.setEnabled(true);
        updateChatMsgHint();
    }

    /** End edit mode and clear the edited text (restoring any prior draft) —
     *  mirrors the Cancel action; invoked by Back while correcting. */
    private void exitCorrectionMode() {
        correctionBackCallback.setEnabled(false);
        if (conversation != null && conversation.setCorrectingMessage(null)) {
            binding.textinput.setText("");
            binding.textinput.append(conversation.getDraftMessage());
            conversation.setDraftMessage(null);
            updateChatMsgHint();
        }
    }

    /** Leave correction mode and clear the composer — used when a correction is
     *  refused because the edited message is no longer our last message (the
     *  guard in {@link #sendMessage()} shows a Toast and calls this). */
    private void discardCorrectionAndClear() {
        correctionBackCallback.setEnabled(false);
        if (conversation != null) {
            conversation.setCorrectingMessage(null);
            conversation.setDraftMessage(null);
        }
        if (binding != null) {
            binding.textinput.setText("");
        }
        updateChatMsgHint();
        updateSendButton();
    }

    private androidx.appcompat.widget.ListPopupWindow mentionPopup;
    // Backing state for keyboard navigation of the @-mention popup.
    private java.util.List<eu.siacs.conversations.entities.MucOptions.User> mentionUsers;
    private int mentionAtPos;
    private int mentionSelectedIndex = -1;
    private android.widget.ArrayAdapter<eu.siacs.conversations.entities.MucOptions.User>
            mentionAdapter;

    private void handleMentionInput(final android.text.Editable s) {
        if (conversation == null || conversation.getMode() != Conversation.MODE_MULTI) {
            dismissMentionPopup();
            return;
        }
        final int cursor = binding.textinput.getSelectionStart();
        if (cursor <= 0) { dismissMentionPopup(); return; }

        // Find @ before cursor
        int atPos = -1;
        for (int i = cursor - 1; i >= 0; i--) {
            final char c = s.charAt(i);
            if (c == ' ' || c == '\n') break;
            if (c == '@') { atPos = i; break; }
        }
        if (atPos < 0) { dismissMentionPopup(); return; }

        final String query = s.subSequence(atPos + 1, cursor).toString().toLowerCase();
        final var muc = conversation.getMucOptions();
        if (muc == null) { dismissMentionPopup(); return; }

        final java.util.List<eu.siacs.conversations.entities.MucOptions.User> matches = new java.util.ArrayList<>();
        for (final var user : muc.getUsers()) {
            final String nick = user.getDisplayName();
            if (nick != null && nick.toLowerCase().contains(query) && !user.realJidMatchesAccount()) {
                matches.add(user);
            }
        }
        if (matches.isEmpty()) { dismissMentionPopup(); return; }

        final int mentionAtPos = atPos;
        showMentionPopup(matches, mentionAtPos);
    }

    private void showMentionPopup(final java.util.List<eu.siacs.conversations.entities.MucOptions.User> users, final int atPos) {
        if (mentionPopup != null && mentionPopup.isShowing()) {
            mentionPopup.dismiss();
        }
        mentionPopup = new androidx.appcompat.widget.ListPopupWindow(requireContext());
        mentionPopup.setAnchorView(binding.textinput);
        mentionPopup.setModal(false);
        mentionPopup.setDropDownGravity(android.view.Gravity.BOTTOM);

        final var xmppActivity = requireXmppActivity();
        final var avatarService = xmppActivity.xmppConnectionService.getAvatarService();
        final int avatarSize = (int) (requireContext().getResources().getDisplayMetrics().density * 32);
        final var adapter = new android.widget.ArrayAdapter<eu.siacs.conversations.entities.MucOptions.User>(
                requireContext(), 0, users) {
            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull android.view.ViewGroup parent) {
                if (convertView == null) {
                    final var ll = new android.widget.LinearLayout(getContext());
                    ll.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                    ll.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    final int pad = (int) (8 * getContext().getResources().getDisplayMetrics().density);
                    ll.setPadding(pad, pad / 2, pad, pad / 2);
                    final var iv = new com.google.android.material.imageview.ShapeableImageView(getContext());
                    iv.setId(android.R.id.icon);
                    final int sz = (int) (32 * getContext().getResources().getDisplayMetrics().density);
                    iv.setLayoutParams(new android.widget.LinearLayout.LayoutParams(sz, sz));
                    iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    iv.setShapeAppearanceModel(iv.getShapeAppearanceModel().toBuilder()
                            .setAllCornerSizes(sz / 2f).build());
                    ll.addView(iv);
                    final var tv = new android.widget.TextView(getContext());
                    tv.setId(android.R.id.text1);
                    final var tlp = new android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
                    tlp.setMarginStart(pad);
                    tv.setLayoutParams(tlp);
                    tv.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
                    ll.addView(tv);
                    convertView = ll;
                }
                final var user = getItem(position);
                if (user != null) {
                    final var tv = (android.widget.TextView) convertView.findViewById(android.R.id.text1);
                    tv.setText(user.getDisplayName());
                    final var iv = (android.widget.ImageView) convertView.findViewById(android.R.id.icon);
                    final var contact = user.getContact();
                    if (contact != null) {
                        iv.setImageBitmap(avatarService.get(contact, avatarSize));
                    } else {
                        iv.setImageBitmap(avatarService.get(user, avatarSize, false));
                    }
                }
                // Draw the keyboard selection ourselves — the popup's own
                // selector isn't shown in touch mode (chat opened by tap).
                convertView.setBackgroundColor(
                        position == mentionSelectedIndex ? 0x30008268 : 0x00000000);
                return convertView;
            }
        };
        mentionAdapter = adapter;
        mentionPopup.setAdapter(adapter);
        mentionPopup.setOnItemClickListener((parent, view, position, id) -> {
            final var user = users.get(position);
            insertMention(user.getDisplayName(), atPos);
            dismissMentionPopup();
        });
        mentionPopup.setHeight(android.widget.ListPopupWindow.WRAP_CONTENT);
        mentionPopup.setWidth(android.widget.ListPopupWindow.WRAP_CONTENT);
        // Keep the data for keyboard navigation and pre-select the first match,
        // so the user can arrow through the list and Enter to pick.
        mentionUsers = users;
        mentionAtPos = atPos;
        // No selection until the user arrows into the list — nothing highlighted
        // on open.
        mentionSelectedIndex = -1;
        mentionPopup.show();
        mentionBackCallback.setEnabled(true);
    }

    private void insertMention(final String nick, final int atPos) {
        final var editable = binding.textinput.getText();
        if (editable == null) return;
        final int cursor = binding.textinput.getSelectionStart();
        editable.replace(atPos, cursor, nick + " ");
        binding.textinput.setSelection(atPos + nick.length() + 1);
    }

    private void dismissMentionPopup() {
        if (mentionPopup != null && mentionPopup.isShowing()) {
            mentionPopup.dismiss();
        }
        mentionUsers = null;
        mentionSelectedIndex = -1;
        mentionAdapter = null;
        mentionBackCallback.setEnabled(false);
    }

    /** Repaint the suggestion rows so the current selection is visible, and keep
     *  it scrolled into view. */
    private void highlightMentionSelection() {
        if (mentionAdapter != null) {
            mentionAdapter.notifyDataSetChanged();
        }
        if (mentionPopup != null && mentionPopup.isShowing()) {
            mentionPopup.setSelection(mentionSelectedIndex);
        }
    }

    /** True when the @-mention suggestion popup is open with results. */
    private boolean isMentionPopupActive() {
        return mentionPopup != null && mentionPopup.isShowing()
                && mentionUsers != null && !mentionUsers.isEmpty();
    }

    /**
     * Captured before the IME (so it works whether the chat was opened by touch —
     * IME up — or by keyboard): while the @-mention popup is open, arrows move
     * through the suggestions, Enter/Space/center picks the highlighted one, and
     * Escape dismisses. Returns true when consumed.
     */
    @Override
    public boolean onKeyPreIme(final android.view.KeyEvent event) {
        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN
                || !isMentionPopupActive()) {
            return false;
        }
        switch (event.getKeyCode()) {
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                // First arrow selects the first item; thereafter step down.
                mentionSelectedIndex = mentionSelectedIndex < 0
                        ? 0 : Math.min(mentionSelectedIndex + 1, mentionUsers.size() - 1);
                highlightMentionSelection();
                return true;
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
                mentionSelectedIndex = mentionSelectedIndex < 0
                        ? 0 : Math.max(mentionSelectedIndex - 1, 0);
                highlightMentionSelection();
                return true;
            case android.view.KeyEvent.KEYCODE_ENTER:
            case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
            case android.view.KeyEvent.KEYCODE_SPACE:
                // Only pick when the user has actually arrowed onto an option;
                // otherwise let Enter send / Space type as usual.
                if (mentionSelectedIndex >= 0 && mentionSelectedIndex < mentionUsers.size()) {
                    insertMention(
                            mentionUsers.get(mentionSelectedIndex).getDisplayName(), mentionAtPos);
                    dismissMentionPopup();
                    return true;
                }
                return false;
            case android.view.KeyEvent.KEYCODE_ESCAPE:
                dismissMentionPopup();
                return true;
            default:
                return false;
        }
    }

    private void highlightInConference(final String nick) {
        final var editable = this.binding.textinput.getText();
        if (editable == null) {
            return;
        }
        final var oldString = CharSequences.nullToEmpty(editable).trim();
        final int pos = this.binding.textinput.getSelectionStart();
        if (oldString.isEmpty() || pos == 0) {
            editable.insert(0, nick + " ");
        } else {
            final char before = editable.charAt(pos - 1);
            final char after = editable.length() > pos ? editable.charAt(pos) : '\0';
            if (before == '\n') {
                editable.insert(pos, nick + " ");
            } else {
                if (pos > 2 && editable.subSequence(pos - 2, pos).toString().equals(", ")) {
                    if (NickValidityChecker.check(
                            conversation,
                            Arrays.asList(
                                    editable.subSequence(0, pos - 2).toString().split(", ")))) {
                        editable.insert(pos - 2, ", " + nick);
                        return;
                    }
                }
                editable.insert(
                        pos,
                        (Character.isWhitespace(before) ? "" : " ")
                                + nick
                                + (Character.isWhitespace(after) ? "" : " "));
                if (Character.isWhitespace(after)) {
                    this.binding.textinput.setSelection(
                            this.binding.textinput.getSelectionStart() + 1);
                }
            }
        }
    }

    @Override
    public void startActivityForResult(Intent intent, int requestCode) {
        requireConversationsActivity().clearPendingViewIntent();
        // Tell the photo/video editor the static view-once gate (OMEMO + 1:1/
        // private), the chat UUID (so the toggle can fetch support live), and
        // whether it's a group (for the right "no support" wording). Done here
        // so every editor launch site is covered in one place.
        if (requestCode
                        == eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE
                || requestCode == VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE) {
            intent.putExtra(
                    eu.siacs.conversations.scribbles.ImageEditorFragment.EXTRA_VIEW_ONCE_ALLOWED,
                    isViewOnceAllowed());
            intent.putExtra(
                    eu.siacs.conversations.scribbles.ImageEditorFragment.EXTRA_FEATURE_GUARD,
                    featureGuardOn());
            if (conversation != null) {
                intent.putExtra(
                        eu.siacs.conversations.scribbles.ScribbleActivity.EXTRA_CONVERSATION_UUID,
                        conversation.getUuid());
                intent.putExtra(
                        eu.siacs.conversations.scribbles.ImageEditorFragment
                                .EXTRA_VIEW_ONCE_IS_GROUP,
                        conversation.getMode() == Conversation.MODE_MULTI);
            }
        }
        super.startActivityForResult(intent, requestCode);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (conversation != null) {
            outState.putString(STATE_CONVERSATION_UUID, conversation.getUuid());
            outState.putString(STATE_LAST_MESSAGE_UUID, lastMessageUuid);
            final Uri uri = pendingTakePhotoUri.peek();
            if (uri != null) {
                outState.putString(STATE_PHOTO_URI, uri.toString());
            }
            final ScrollState scrollState = getScrollPosition();
            if (scrollState != null) {
                outState.putParcelable(STATE_SCROLL_POSITION, scrollState);
            }
            final ArrayList<Attachment> attachments = mediaPreviewAdapter.getAttachments();
            if (!attachments.isEmpty()) {
                outState.putParcelableArrayList(STATE_MEDIA_PREVIEWS, attachments);
            }
        }
    }

    private void processSavedInstanceState(@NonNull final Bundle savedInstanceState) {
        final var uuid = savedInstanceState.getString(STATE_CONVERSATION_UUID);
        final ArrayList<Attachment> attachments =
                savedInstanceState.getParcelableArrayList(STATE_MEDIA_PREVIEWS);
        pendingLastMessageUuid.push(savedInstanceState.getString(STATE_LAST_MESSAGE_UUID, null));
        if (uuid == null) {
            return;
        }
        QuickLoader.set(uuid);
        this.pendingConversationsUuid.push(uuid);
        if (attachments != null && !attachments.isEmpty()) {
            this.pendingMediaPreviews.push(attachments);
        }
        String takePhotoUri = savedInstanceState.getString(STATE_PHOTO_URI);
        if (takePhotoUri != null) {
            pendingTakePhotoUri.push(Uri.parse(takePhotoUri));
        }
        pendingScrollState.push(savedInstanceState.getParcelable(STATE_SCROLL_POSITION));
    }

    @Override
    public void onStart() {
        super.onStart();
        if (this.reInitRequiredOnStart && this.conversation != null) {
            final Bundle extras = pendingExtras.pop();
            reInit(this.conversation, extras != null);
            if (extras != null) {
                processExtras(extras);
            }
        } else if (conversation == null && requireXmppActivity().xmppConnectionService != null) {
            final String uuid = pendingConversationsUuid.pop();
            Log.d(
                    Config.LOGTAG,
                    "ConversationFragment.onStart() - activity was bound but no conversation"
                            + " loaded. uuid="
                            + uuid);
            if (uuid != null) {
                findAndReInitByUuidOrArchive(uuid);
            }
        }
    }

    @Override
    public void onStop() {
        super.onStop();
        // Park an in-progress voice note before the view is torn down, so it
        // survives leaving the chat / backgrounding however it happened (restored
        // on return). Runs before onDestroyView, so the engine reaches the static
        // holder rather than being cancelled on detach.
        if (binding != null
                && this.conversation != null
                && binding.voiceRecordingView.hasInProgressRecording()) {
            suspendVoiceNoteForNavigation(this.conversation);
        }
        if (multiSelectMode) {
            exitMultiSelectMode();
        }
        final Activity activity = getActivity();
        messageListAdapter.unregisterListenerInAudioPlayer();
        if (activity == null || !activity.isChangingConfigurations()) {
            hideSoftKeyboard(activity);
            messageListAdapter.stopAudioPlayer();
            // Leaving the chat destroys any in-progress one-time voice note
            // (stop → wipe + ledger). A config change (rotation) is excluded so
            // it doesn't count as "navigated out".
            messageListAdapter.stopOneTimeAudio();
        }
        if (this.conversation != null) {
            final String msg = this.binding.textinput.getText().toString();
            storeNextMessage(msg);
            updateChatState(this.conversation, msg);
            requireXmppActivity()
                    .xmppConnectionService
                    .getNotificationService()
                    .setOpenConversation(null);
        }
        this.reInitRequiredOnStart = true;
    }

    private void updateChatState(final Conversation conversation, final String msg) {
        final var state = msg.isEmpty() ? Config.DEFAULT_CHAT_STATE : Paused.class;
        ChatStateManager.send(conversation, state);
    }

    private void saveMessageDraftStopAudioPlayer() {
        final Conversation previousConversation = this.conversation;
        if (this.binding == null || previousConversation == null) {
            return;
        }
        Log.d(Config.LOGTAG, "ConversationFragment.saveMessageDraftStopAudioPlayer()");
        // A voice note in progress survives the chat switch: suspend it (kept
        // alive, marked "Draft: Voice note") so the user can return to finish it.
        if (this.binding.voiceRecordingView.hasInProgressRecording()) {
            suspendVoiceNoteForNavigation(previousConversation);
        }
        final String msg = this.binding.textinput.getText().toString();
        storeNextMessage(msg);
        updateChatState(this.conversation, msg);
        messageListAdapter.stopAudioPlayer();
        messageListAdapter.stopOneTimeAudio();
        mediaPreviewAdapter.clearPreviews();
        toggleInputMethod();
    }

    // Set when the user opens a (different) chat; consumed in reInit's compose
    // setup to auto-open the keyboard (opt-in setting). Survives the deferred
    // reInit that runs in onStart for a freshly-created single-pane fragment
    // (where the first reInit already set this.conversation, making the later
    // switchingConversation check read false).
    private boolean openKeyboardOnNextChatSetup;

    // uptimeMillis of the most recent chat (re)open. An Enter / IME-send whose
    // event time predates this is the keypress that opened the chat (e.g. Enter on
    // a search result) leaking into the now-focused composer — it must not send
    // the restored draft. Consumed in onEnterPressed / mEditorActionListener.
    private long chatOpenedUptimeMs;

    public void reInit(final Conversation conversation, final Bundle extras) {
        QuickLoader.set(conversation.getUuid());
        this.chatOpenedUptimeMs = android.os.SystemClock.uptimeMillis();
        final boolean changedConversation = this.conversation != conversation;
        if (changedConversation) {
            this.openKeyboardOnNextChatSetup = true;
            this.saveMessageDraftStopAudioPlayer();
            resetUrlPreviewState();
            // Drop any message-selection toolbar from the outgoing chat —
            // tapping a notification to switch chats while a highlighted
            // message bar was up would otherwise carry that bar (with the
            // stale UUIDs) into the new chat.
            if (multiSelectMode) {
                exitMultiSelectMode();
            }
        }
        this.clearPending();
        // If the conversation is in a windowed state from a previous
        // search-jump and the new entry is not another search-jump, reload
        // the live tail so the user sees current messages again.
        final boolean enteringWithHighlight = extras != null
                && extras.getString(ConversationsActivity.EXTRA_HIGHLIGHT_MESSAGE) != null;
        if (!enteringWithHighlight && !conversation.messagesLoadedNewer.get()) {
            final var activity = (XmppActivity) getActivity();
            if (activity != null && activity.xmppConnectionService != null) {
                activity.xmppConnectionService.rejoinLatestMessages(conversation);
            }
        }
        if (this.reInit(conversation, extras != null)) {
            if (extras != null) {
                processExtras(extras);
            }
            this.reInitRequiredOnStart = false;
        } else {
            this.reInitRequiredOnStart = true;
            pendingExtras.push(extras);
        }
        resetUnreadMessagesCount();
    }

    private void reInit(Conversation conversation) {
        reInit(conversation, false);
    }

    private boolean reInit(final Conversation conversation, final boolean hasExtras) {
        if (conversation == null) {
            return false;
        }
        final boolean switchingConversation =
                this.conversation == null || this.conversation != conversation;
        this.conversation = conversation;
        // Switching chats: drop any disappearing-messages chip the previous
        // chat may have left in the shared toolbar before this chat's content
        // loads, so its duration can't flash for a frame in a chat that may not
        // even have a timer. The invalidateOptionsMenu below re-shows it iff the
        // new chat has one.
        if (switchingConversation) {
            hideEphemeralChip();
        }
        // Warm the Feature Guard capability cache for this chat's participants so
        // arm-time view-once/ephemeral checks don't have to block on a fetch.
        prefetchFeatureGuard(conversation);
        // once we set the conversation all is good and it will automatically do the right thing in
        // onStart()
        if (this.binding == null) {
            return false;
        }

        if (!requireXmppActivity()
                .xmppConnectionService
                .isConversationStillOpen(this.conversation)) {
            requireConversationsActivity().onConversationArchived(this.conversation);
            return false;
        }

        stopScrolling();
        Log.d(Config.LOGTAG, "reInit(hasExtras=" + hasExtras + ")");

        if (this.conversation.isRead() && hasExtras) {
            Log.d(Config.LOGTAG, "trimming conversation");
            this.conversation.trim();
        }

        setupIme();

        if (conversation.getAddress() != null) {
            final String bareJid = conversation.getAddress().asBareJid().toString();
            binding.voiceRecordingView.setConversationJid(bareJid);
            // Returning to a chat that has a suspended voice note: bring the
            // recorder back so the user can continue / send / delete it. Posted
            // so it runs AFTER the rest of reInit's compose-bar setup (which
            // would otherwise clobber the recording-mode UI).
            binding.voiceRecordingView.post(this::maybeRestoreSuspendedVoiceNote);
        }

        final boolean scrolledToBottomAndNoPending =
                this.scrolledToBottom() && pendingScrollState.peek() == null;

        this.binding.textSendButton.setContentDescription(
                requireContext().getString(R.string.send_message_to_x, conversation.getName()));
        this.binding.textinput.setKeyboardListener(null);
        final boolean participating =
                conversation.getMode() == Conversational.MODE_SINGLE
                        || conversation.getMucOptions().participating();
        if (participating) {
            this.binding.textinput.setText(this.conversation.getNextMessage());
            this.binding.textinput.setSelection(this.binding.textinput.length());
        } else {
            this.binding.textinput.setText(MessageUtils.EMPTY_STRING);
        }
        this.binding.textinput.setKeyboardListener(this);
        // Optional (opt-in, default off): auto-open the keyboard and focus the
        // compose field when entering a chat. Only on an actual chat switch, when
        // the compose field is usable, and not while a suspended voice note is
        // being restored into the recorder (which owns focus then).
        final boolean justOpenedChat = this.openKeyboardOnNextChatSetup;
        this.openKeyboardOnNextChatSetup = false;
        if (justOpenedChat
                && participating
                && new eu.siacs.conversations.AppSettings(requireContext())
                        .isOpenKeyboardOnChat()) {
            final String bareJid = conversation.getAddress() != null
                    ? conversation.getAddress().asBareJid().toString()
                    : null;
            final boolean restoringVoiceNote = bareJid != null
                    && binding.voiceRecordingView.hasSuspendedRecordingFor(bareJid);
            if (!restoringVoiceNote) {
                // Opening from a list row the window is already focused, so the
                // keyboard comes up at once; opening from a notification / share /
                // search tap the window is still gaining focus, so
                // showKeyboardOnComposer defers the show to that focus gain (a
                // SHOW_IMPLICIT issued before focus is dropped by the system).
                showKeyboardOnComposer();
            }
        }
        messageListAdapter.updatePreferences();
        refresh(false);
        requireXmppActivity().invalidateOptionsMenu();
        this.conversation.messagesLoaded.set(true);
        Log.d(Config.LOGTAG, "scrolledToBottomAndNoPending=" + scrolledToBottomAndNoPending);

        if (hasExtras || scrolledToBottomAndNoPending) {
            resetUnreadMessagesCount();
            synchronized (this.messageList) {
                Log.d(Config.LOGTAG, "jump to first unread message");
                final Message first = conversation.getFirstUnreadMessage();
                final int bottom = Math.max(0, this.messageList.size() - 1);
                final int pos;
                final boolean jumpToBottom;
                if (first == null) {
                    pos = bottom;
                    jumpToBottom = true;
                } else {
                    int i = getIndexOf(first.getUuid(), this.messageList);
                    pos = i < 0 ? bottom : i;
                    jumpToBottom = false;
                }
                setSelection(pos, jumpToBottom);
            }
        }

        this.binding.messagesView.post(this::fireReadEvent);
        // TODO if we only do this when this fragment is running on main it won't *bing* in tablet
        // layout which might be unnecessary since we can *see* it
        requireXmppActivity()
                .xmppConnectionService
                .getNotificationService()
                .setOpenConversation(this.conversation);
        return true;
    }

    private void resetUnreadMessagesCount() {
        lastMessageUuid = null;
        hideUnreadMessagesCount();
    }

    private void hideUnreadMessagesCount() {
        if (this.binding == null) {
            return;
        }
        this.binding.scrollToBottomButton.setEnabled(false);
        this.binding.scrollToBottomButton.hide();
        this.binding.unreadCountCustomView.setVisibility(View.GONE);
    }

    private void setSelection(int pos, boolean jumpToBottom) {
        ListViewUtils.setSelection(this.binding.messagesView, pos, jumpToBottom);
        this.binding.messagesView.post(
                () -> ListViewUtils.setSelection(this.binding.messagesView, pos, jumpToBottom));
        this.binding.messagesView.post(this::fireReadEvent);
    }

    private boolean scrolledToBottom() {
        return this.binding != null && scrolledToBottom(this.binding.messagesView);
    }

    private String pendingScrollToMessage;

    /**
     * Tap-on-quote handler: jump to and flash the message a quote refers to.
     * The resolved Message can be a fresh DB instance, so we drive everything
     * off its UUID.
     *
     * If the target is already loaded (the common case — replying to a recent
     * message), just scroll+flash it. Otherwise load older history KEEPING the
     * live tail (loadMessagesUntilUuid) rather than windowing around the target.
     * Windowing (loadMessagesAroundUuid) would replace the in-memory list with a
     * page centred on the target and flip messagesLoadedNewer to false — which
     * (a) traps the user in that batch unable to scroll back down, and (b) makes
     * the conversation's "latest message" the windowed one, so the Android chat
     * list AND the web companion reorder it to a mid-history message with the
     * wrong subtitle. Keeping the tail avoids all of that.
     */
    /** Keyboard variant of {@link #jumpToQuotedMessage}: jump to and flash the
     *  quoted message, then move the keyboard-nav highlight onto it so Up/Down
     *  continue from there. (Re-finds the position after any lazy load.) */
    private void jumpToNavSelectedMessage(final Message original) {
        if (original == null) {
            return;
        }
        jumpToQuotedMessage(original);
        final String uuid = original.getUuid();
        binding.messagesView.post(() -> {
            synchronized (this.messageList) {
                for (int i = 0; i < messageList.size(); i++) {
                    if (uuid.equals(messageList.get(i).getUuid())) {
                        selectBubbleAt(i);
                        return;
                    }
                }
            }
        });
    }

    private void jumpToQuotedMessage(final Message original) {
        if (original == null || conversation == null) {
            return;
        }
        final String uuid = original.getUuid();
        synchronized (this.messageList) {
            for (final Message m : this.messageList) {
                if (uuid.equals(m.getUuid())) {
                    // force=true: a repeat tap on the same quote restarts the
                    // highlight rather than no-opping until it finishes.
                    scrollToMessage(uuid, true);
                    return;
                }
            }
        }
        final var xmppService = requireXmppActivity().xmppConnectionService;
        if (xmppService != null) {
            xmppService.loadMessagesUntilUuid(conversation, uuid);
            populateMessageList();
            updateStatusMessages();
            messageListAdapter.notifyDataSetChanged();
        }
        scrollToMessage(uuid, true);
    }

    private void scrollToMessage(final String messageUuid) {
        scrollToMessage(messageUuid, false);
    }

    /** True when the row at {@code position} is currently fully within the
     *  message list's visible bounds — used to flash a quote target in place
     *  instead of scrolling to it when it's already on screen. */
    private boolean isMessageRowFullyVisible(final int position) {
        if (binding == null) return false;
        final var list = binding.messagesView;
        final int first = list.getFirstVisiblePosition();
        if (position < first || position > list.getLastVisiblePosition()) {
            return false;
        }
        final View child = list.getChildAt(position - first);
        if (child == null) return false;
        return child.getTop() >= list.getPaddingTop()
                && child.getBottom() <= list.getHeight() - list.getPaddingBottom();
    }

    /**
     * @param force when true, re-run the flash even if this message is already
     *     the one currently flashing — so tapping the same quote again restarts
     *     the highlight instead of being swallowed mid-animation. The dedup
     *     guard below is only for the search-jump flow, where processExtras and
     *     processPendingScroll can both fire for the same UUID and we don't want
     *     to stack two animators.
     */
    private void scrollToMessage(final String messageUuid, final boolean force) {
        if (conversation == null || messageUuid == null) return;
        // If messages aren't loaded yet, defer
        if (messageList.isEmpty()) {
            pendingScrollToMessage = messageUuid;
            return;
        }
        if (!force && messageUuid.equals(activeFlashUuid)) {
            return;
        }
        for (int i = 0; i < messageList.size(); i++) {
            if (messageUuid.equals(messageList.get(i).getUuid())) {
                final int position = i;
                activeFlashUuid = messageUuid;
                binding.messagesView.post(() -> {
                    // If the row is already fully on screen, just flash it —
                    // don't scroll (avoids a jarring jump when the quoted
                    // message is right there).
                    if (!isMessageRowFullyVisible(position)) {
                        binding.messagesView.setSelection(position);
                    }
                    flashMessageRow(position);
                    updateDateHeaderPill();
                });
                return;
            }
        }
        // Message not in current loaded list — store for later
        pendingScrollToMessage = messageUuid;
    }

    private String activeFlashUuid;
    private long activeFlashStartMs;
    private android.view.Choreographer.FrameCallback activeFlashFrame;
    private android.graphics.drawable.ColorDrawable activeFlashDrawable;

    private static final long FLASH_DURATION_MS = 3000L;
    private static final int FLASH_COLOR_RGB = 0x008268;
    private static final int FLASH_PEAK_ALPHA = 0x56;

    /**
     * Highlight the destination row with a translucent green tint, then
     * fade it out over 3 s. The drawable lives in the ListView's own
     * overlay (not on any row), so adapter rebinds and row recycling
     * can't strand or clobber it. Each Choreographer frame re-locates
     * the target row by uuid and re-sets the drawable's bounds, so
     * keyboard open/close and scroll keep the tint pinned to the right
     * row without flicker. SystemClock-based elapsed time means the
     * device's "Animator duration scale" can't compress the fade.
     */
    private void flashMessageRow(final int position) {
        if (binding == null) return;
        if (position < 0 || position >= messageList.size()) return;
        cancelActiveFlash();
        activeFlashUuid = messageList.get(position).getUuid();
        activeFlashStartMs = android.os.SystemClock.uptimeMillis();
        activeFlashDrawable = new android.graphics.drawable.ColorDrawable(
                (FLASH_PEAK_ALPHA << 24) | FLASH_COLOR_RGB);
        activeFlashDrawable.setBounds(0, 0, 0, 0);
        binding.messagesView.getOverlay().add(activeFlashDrawable);
        activeFlashFrame = this::onFlashFrame;
        android.view.Choreographer.getInstance().postFrameCallback(activeFlashFrame);
    }

    private void onFlashFrame(final long frameTimeNanos) {
        if (activeFlashUuid == null || binding == null || activeFlashDrawable == null) {
            return;
        }
        final long elapsed = android.os.SystemClock.uptimeMillis() - activeFlashStartMs;
        if (elapsed >= FLASH_DURATION_MS) {
            cancelActiveFlash();
            return;
        }
        final String uuid = activeFlashUuid;
        android.view.View row = null;
        final int firstVisible = binding.messagesView.getFirstVisiblePosition();
        final int count = binding.messagesView.getChildCount();
        for (int i = 0; i < count; i++) {
            final int pos = firstVisible + i;
            if (pos < 0 || pos >= messageList.size()) continue;
            if (uuid.equals(messageList.get(pos).getUuid())) {
                row = binding.messagesView.getChildAt(i);
                break;
            }
        }
        if (row == null) {
            activeFlashDrawable.setBounds(0, 0, 0, 0);
        } else {
            activeFlashDrawable.setBounds(
                    row.getLeft(), row.getTop(), row.getRight(), row.getBottom());
            final float t = elapsed / (float) FLASH_DURATION_MS;
            final int alpha = (int) (FLASH_PEAK_ALPHA * (1f - t));
            activeFlashDrawable.setColor((alpha << 24) | FLASH_COLOR_RGB);
        }
        binding.messagesView.invalidate();
        android.view.Choreographer.getInstance().postFrameCallback(activeFlashFrame);
    }

    private void cancelActiveFlash() {
        if (activeFlashFrame != null) {
            android.view.Choreographer.getInstance().removeFrameCallback(activeFlashFrame);
            activeFlashFrame = null;
        }
        if (activeFlashDrawable != null && binding != null) {
            binding.messagesView.getOverlay().remove(activeFlashDrawable);
        }
        activeFlashDrawable = null;
        activeFlashUuid = null;
    }

    private void processPendingScroll() {
        if (pendingScrollToMessage != null && !messageList.isEmpty()) {
            final String uuid = pendingScrollToMessage;
            pendingScrollToMessage = null;
            scrollToMessage(uuid);
        }
    }

    private void processExtras(final Bundle extras) {
        final String highlightMessage =
                extras.getString(ConversationsActivity.EXTRA_HIGHLIGHT_MESSAGE);
        if (highlightMessage != null) {
            final var xmppService = requireXmppActivity().xmppConnectionService;
            if (xmppService != null && conversation != null) {
                xmppService.loadMessagesAroundUuid(conversation, highlightMessage);
                populateMessageList();
                updateStatusMessages();
                messageListAdapter.notifyDataSetChanged();
            }
            scrollToMessage(highlightMessage);
            return;
        }
        final String replyToMessage =
                extras.getString(ConversationsActivity.EXTRA_REPLY_TO_MESSAGE);
        if (replyToMessage != null && conversation != null) {
            final var xmppService = requireXmppActivity().xmppConnectionService;
            if (xmppService != null) {
                xmppService.loadMessagesAroundUuid(conversation, replyToMessage);
                populateMessageList();
                updateStatusMessages();
                messageListAdapter.notifyDataSetChanged();
            }
            final Message msg = conversation.findMessageWithUuid(replyToMessage);
            if (msg != null) {
                quoteMessage(msg);
            }
            return;
        }
        final String downloadUuid = extras.getString(ConversationsActivity.EXTRA_DOWNLOAD_UUID);
        final String text = extras.getString(Intent.EXTRA_TEXT);
        final String nick = extras.getString(ConversationsActivity.EXTRA_NICK);
        final String postInitAction =
                extras.getString(ConversationsActivity.EXTRA_POST_INIT_ACTION);
        final boolean asQuote = extras.getBoolean(ConversationsActivity.EXTRA_AS_QUOTE);
        final boolean pm = extras.getBoolean(ConversationsActivity.EXTRA_IS_PRIVATE_MESSAGE, false);
        final boolean doNotAppend =
                extras.getBoolean(ConversationsActivity.EXTRA_DO_NOT_APPEND, false);
        final String type = extras.getString(ConversationsActivity.EXTRA_TYPE);
        final List<Uri> uris = extractUris(extras);
        if (uris != null && !uris.isEmpty()) {
            if (uris.size() == 1 && "geo".equals(uris.get(0).getScheme())) {
                mediaPreviewAdapter.addMediaPreviews(
                        Attachment.of(getActivity(), uris.get(0), Attachment.Type.LOCATION));
                toggleInputMethod();
                return;
            }
            final List<Uri> cleanedUris = cleanUris(new ArrayList<>(uris));
            final boolean skipEditor =
                    extras.getBoolean(ConversationsActivity.EXTRA_SKIP_EDITOR, false);
            if (!skipEditor && cleanedUris.size() == 1) {
                final Uri singleUri = cleanedUris.get(0);
                final String singleMime = resolveMimeForShare(singleUri, type);
                if (EditorSupport.canEditVideo(singleMime)) {
                    final Intent videoEdit =
                            new Intent(requireContext(), VideoEditorActivity.class);
                    videoEdit.setData(singleUri);
                    startActivityForResult(
                            videoEdit, VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE);
                    return;
                }
                if (EditorSupport.canEditImage(singleMime)) {
                    final Intent imageEdit =
                            new Intent(
                                    requireContext(),
                                    eu.siacs.conversations.scribbles.ScribbleActivity.class);
                    imageEdit.setData(singleUri);
                    startActivityForResult(
                            imageEdit,
                            eu.siacs.conversations.scribbles.ScribbleActivity
                                    .SCRIBBLE_REQUEST_CODE);
                    return;
                }
            }
            mediaPreviewAdapter.addMediaPreviews(
                    Attachment.of(getActivity(), cleanedUris, type));
            toggleInputMethod();
            return;
        }
        if (nick != null) {
            if (pm) {
                Jid jid = conversation.getAddress();
                try {
                    Jid next = Jid.of(jid.getLocal(), jid.getDomain(), nick);
                    privateMessageWith(next);
                } catch (final IllegalArgumentException ignored) {
                    // do nothing
                }
            } else {
                final MucOptions mucOptions = conversation.getMucOptions();
                if (mucOptions.participating() || conversation.getNextCounterpart() != null) {
                    highlightInConference(nick);
                }
            }
        } else {
            if (text != null && Patterns.URI_GEO.matcher(text).matches()) {
                mediaPreviewAdapter.addMediaPreviews(
                        Attachment.of(getActivity(), Uri.parse(text), Attachment.Type.LOCATION));
                toggleInputMethod();
                return;
            } else if (text != null && asQuote) {
                quoteText(text);
            } else {
                appendText(text, doNotAppend);
            }
        }
        if (ConversationsActivity.POST_ACTION_RECORD_VOICE.equals(postInitAction)) {
            attachFile(ATTACHMENT_CHOICE_RECORD_VOICE, false);
            return;
        }
        final Message message =
                downloadUuid == null ? null : conversation.findMessageWithFileAndUuid(downloadUuid);
        if (message != null) {
            startDownloadable(message);
        }
    }

    private String resolveMimeForShare(final Uri uri, final String fallback) {
        try {
            final String mime = requireContext().getContentResolver().getType(uri);
            if (mime != null && !mime.equals("application/octet-stream")) {
                return mime;
            }
        } catch (final Exception ignored) {
        }
        if (fallback != null && !fallback.contains("*")) {
            return fallback;
        }
        return null;
    }

    private List<Uri> extractUris(final Bundle extras) {
        final List<Uri> uris = extras.getParcelableArrayList(Intent.EXTRA_STREAM);
        if (uris != null) {
            return uris;
        }
        final Uri uri = extras.getParcelable(Intent.EXTRA_STREAM);
        if (uri != null) {
            return Collections.singletonList(uri);
        } else {
            return null;
        }
    }

    private List<Uri> cleanUris(final List<Uri> uris) {
        final Iterator<Uri> iterator = uris.iterator();
        while (iterator.hasNext()) {
            final Uri uri = iterator.next();
            if (FileBackend.dangerousFile(uri)) {
                iterator.remove();
                Toast.makeText(
                                requireActivity(),
                                R.string.security_violation_not_attaching_file,
                                Toast.LENGTH_SHORT)
                        .show();
            }
        }
        return uris;
    }

    private boolean showBlockSubmenu(View view) {
        final Jid jid = conversation.getAddress();
        final boolean showReject =
                !conversation.isWithStranger()
                        && conversation
                                .getContact()
                                .getOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST);
        PopupMenu popupMenu = new PopupMenu(getActivity(), view);
        popupMenu.inflate(R.menu.block);
        popupMenu.getMenu().findItem(R.id.block_contact).setVisible(jid.getLocal() != null);
        popupMenu.getMenu().findItem(R.id.reject).setVisible(showReject);
        popupMenu.setOnMenuItemClickListener(
                menuItem -> {
                    final int blockMenuId = menuItem.getItemId();
                    if (blockMenuId == R.id.reject) {
                        requireXmppActivity()
                                .xmppConnectionService
                                .stopPresenceUpdatesTo(conversation.getContact());
                        updateSnackBar(conversation);
                        return true;
                    }
                    Blockable blockable;
                    if (blockMenuId == R.id.block_domain) {
                        blockable =
                                conversation
                                        .getAccount()
                                        .getRoster()
                                        .getContact(jid.getDomain());
                    } else {
                        blockable = conversation;
                    }
                    BlockContactDialog.show(requireXmppActivity(), blockable);
                    return true;
                });
        popupMenu.show();
        return true;
    }

    private void updateSnackBar(final Conversation conversation) {
        final Account account = conversation.getAccount();
        final XmppConnection connection = account.getXmppConnection();
        final int mode = conversation.getMode();
        final Contact contact = mode == Conversation.MODE_SINGLE ? conversation.getContact() : null;
        if (conversation.getStatus() == Conversation.STATUS_ARCHIVED) {
            return;
        }
        if (account.getStatus() == Account.State.DISABLED) {
            showSnackbar(
                    R.string.this_account_is_disabled,
                    R.string.enable,
                    this.mEnableAccountListener);
        } else if (account.getStatus() == Account.State.LOGGED_OUT) {
            showSnackbar(
                    R.string.this_account_is_logged_out,
                    R.string.log_in,
                    this.mEnableAccountListener);
        } else if (conversation.isBlocked()) {
            showSnackbar(R.string.contact_blocked, R.string.unblock, this.mUnblockClickListener);
        } else if (contact != null
                && !contact.showInRoster()
                && contact.getOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
            showSnackbar(
                    R.string.contact_added_you,
                    R.string.add_back,
                    this.mAddBackClickListener,
                    this.mLongPressBlockListener);
        } else if (contact != null
                && contact.getOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
            showSnackbar(
                    R.string.contact_asks_for_presence_subscription,
                    R.string.allow,
                    this.mAllowPresenceSubscription,
                    this.mLongPressBlockListener);
        } else if (mode == Conversation.MODE_MULTI
                && !conversation.getMucOptions().online()
                && account.getStatus() == Account.State.ONLINE) {
            switch (conversation.getMucOptions().getError()) {
                case NICK_IN_USE:
                    showSnackbar(R.string.nick_in_use, R.string.edit, clickToMuc);
                    break;
                case NO_RESPONSE:
                    showSnackbar(R.string.joining_conference, 0, null);
                    break;
                case SERVER_NOT_FOUND:
                    if (conversation.receivedMessagesCount() > 0) {
                        showSnackbar(R.string.remote_server_not_found, R.string.try_again, joinMuc);
                    } else {
                        showSnackbar(R.string.remote_server_not_found, R.string.leave, leaveMuc);
                    }
                    break;
                case REMOTE_SERVER_TIMEOUT:
                    if (conversation.receivedMessagesCount() > 0) {
                        showSnackbar(R.string.remote_server_timeout, R.string.try_again, joinMuc);
                    } else {
                        showSnackbar(R.string.remote_server_timeout, R.string.leave, leaveMuc);
                    }
                    break;
                case PASSWORD_REQUIRED:
                    showSnackbar(
                            R.string.conference_requires_password,
                            R.string.enter_password,
                            enterPassword);
                    break;
                case BANNED:
                    showSnackbar(R.string.conference_banned, R.string.leave, leaveMuc);
                    break;
                case MEMBERS_ONLY:
                    showSnackbar(R.string.conference_members_only, R.string.leave, leaveMuc);
                    break;
                case RESOURCE_CONSTRAINT:
                    showSnackbar(
                            R.string.conference_resource_constraint, R.string.try_again, joinMuc);
                    break;
                case KICKED:
                    showSnackbar(R.string.conference_kicked, R.string.join, joinMuc);
                    break;
                case TECHNICAL_PROBLEMS:
                    showSnackbar(
                            R.string.conference_technical_problems, R.string.try_again, joinMuc);
                    break;
                case UNKNOWN:
                    showSnackbar(R.string.conference_unknown_error, R.string.try_again, joinMuc);
                    break;
                case INVALID_NICK:
                    showSnackbar(R.string.invalid_muc_nick, R.string.edit, clickToMuc);
                case SHUTDOWN:
                    showSnackbar(R.string.conference_shutdown, R.string.try_again, joinMuc);
                    break;
                case DESTROYED:
                    showSnackbar(R.string.conference_destroyed, R.string.leave, leaveMuc);
                    break;
                case NON_ANONYMOUS:
                    showSnackbar(
                            R.string.group_chat_will_make_your_jabber_id_public,
                            R.string.join,
                            acceptJoin);
                    break;
                default:
                    hideSnackbar();
                    break;
            }
        } else if (account.hasPendingPgpIntent(conversation)) {
            showSnackbar(R.string.openpgp_messages_found, R.string.decrypt, clickToDecryptListener);
        } else if (connection != null
                && connection.getManager(BlockingManager.class).hasFeature()
                && conversation.countMessages() != 0
                && !conversation.isBlocked()
                && conversation.isWithStranger()) {
            showSnackbar(
                    R.string.received_message_from_stranger, R.string.block, mBlockClickListener);
        } else {
            hideSnackbar();
        }
    }

    @Override
    public void refresh() {
        if (this.binding == null) {
            Log.d(
                    Config.LOGTAG,
                    "ConversationFragment.refresh() skipped updated because view binding was null");
            return;
        }
        if (this.conversation != null && requireXmppActivity().xmppConnectionService != null) {
            if (!requireXmppActivity()
                    .xmppConnectionService
                    .isConversationStillOpen(this.conversation)) {
                requireConversationsActivity().onConversationArchived(this.conversation);
                return;
            }
        }
        this.refresh(true);
        if (this.voiceRequestsDialog != null && this.voiceRequestsDialog.isShowing()) {
            populateVoiceRequestRows();
        }
    }

    private void refresh(boolean notifyConversationRead) {
        synchronized (this.messageList) {
            if (this.conversation != null) {
                // If the user is navigating bubbles with the keyboard, capture
                // the selected message + its on-screen offset so a background
                // fetch (e.g. MUC history) doesn't snap the list to the bottom
                // and drop focus to the input. Restored after the rebind below.
                final boolean navigating =
                        binding != null
                                && binding.messagesView.hasFocus()
                                && messageListAdapter.getNavSelectedUuid() != null;
                final String navUuid =
                        navigating ? messageListAdapter.getNavSelectedUuid() : null;
                int navOffset = 0;
                if (navUuid != null) {
                    final int selPos = binding.messagesView.getSelectedItemPosition();
                    final int first = binding.messagesView.getFirstVisiblePosition();
                    final View selRow = binding.messagesView.getChildAt(selPos - first);
                    navOffset = selRow != null ? selRow.getTop() : toolbarClearancePx();
                }
                populateMessageList();
                updateSnackBar(conversation);
                updateStatusMessages();
                if (conversation.getReceivedMessagesCountSinceUuid(lastMessageUuid) != 0) {
                    binding.unreadCountCustomView.setVisibility(View.VISIBLE);
                    binding.unreadCountCustomView.setUnreadCount(
                            conversation.getReceivedMessagesCountSinceUuid(lastMessageUuid));
                }
                this.messageListAdapter.notifyDataSetChanged();
                // Reposition reaction popup to follow the bubble after layout shift
                if (quickReactionPopup != null && quickReactionPopup.isShowing()
                        && quickReactionMessageUuid != null) {
                    binding.messagesView.post(() -> {
                        if (quickReactionPopup == null || !quickReactionPopup.isShowing()) return;
                        for (int i = 0; i < binding.messagesView.getChildCount(); i++) {
                            final int pos = binding.messagesView.getFirstVisiblePosition() + i;
                            if (pos >= 0 && pos < messageList.size()
                                    && quickReactionMessageUuid.equals(messageList.get(pos).getUuid())) {
                                quickReactionPopup.updatePosition(binding.messagesView.getChildAt(i));
                                return;
                            }
                        }
                        // Message scrolled off screen — dismiss
                        quickReactionPopup.dismiss();
                    });
                }
                if (navUuid != null) {
                    // Keyboard navigation in progress: re-pin the same message
                    // at the same offset and keep focus on the list, instead of
                    // letting processPendingScroll() jump to the bottom.
                    final int newPos = getIndexOf(navUuid, messageList);
                    if (newPos >= 0) {
                        messageListAdapter.setNavSelectedUuid(navUuid);
                        binding.messagesView.requestFocus();
                        binding.messagesView.setSelectionFromTop(newPos, navOffset);
                        messageListAdapter.notifyDataSetChanged();
                    } else {
                        processPendingScroll();
                    }
                } else if (scrollToBottomOnNextUpdate && !messageList.isEmpty()) {
                    // An attachment / voice note the user just sent has now landed
                    // in the list — scroll to it (the text path scrolls in
                    // messageSent; this is the async-send equivalent).
                    scrollToBottomOnNextUpdate = false;
                    final int size = messageList.size();
                    binding.messagesView.post(() -> {
                        if (binding != null) {
                            binding.messagesView.setSelection(size - 1);
                        }
                    });
                } else {
                    processPendingScroll();
                }
                updateChatMsgHint();
                if (notifyConversationRead) {
                    binding.messagesView.post(this::fireReadEvent);
                }
                updateSendButton();
                updateEditablity();
            }
        }
    }

    protected void messageSent() {
        mSendingPgpMessage.set(false);
        correctionBackCallback.setEnabled(false);
        this.binding.textinput.setText("");
        if (conversation.setCorrectingMessage(null)) {
            this.binding.textinput.append(conversation.getDraftMessage());
            conversation.setDraftMessage(null);
        }
        // Sending a message is the user's signal that they're "done"
        // with the search round-trip — back from the chat should now
        // go straight to the overview, not back through SearchActivity
        // for another lap of the previous query.
        final XmppActivity activity = requireXmppActivity();
        if (activity instanceof ConversationsActivity convActivity) {
            convActivity.clearSearchSession();
        }
        storeNextMessage();
        updateChatMsgHint();
        // The text message is already in the list here, so scroll right away.
        // Use the robust setSelection (applies immediately AND again after the
        // next layout pass) so the physical-keyboard send path — which fires an
        // extra layout with no soft keyboard visible — still lands at the bottom.
        if (wantsScrollToBottomOnSend()) {
            // The service added the message to the conversation synchronously, but
            // the fragment's list/adapter only refreshes on the async UI update —
            // so without this the scroll would target the OLD last row and only
            // the deferred scroll (below) would reach the real one, which showed
            // as a delay for a tall quoted bubble. Pull the new message into the
            // adapter now so the scroll lands on it immediately.
            populateMessageList();
            try {
                updateStatusMessages();
            } catch (final IllegalStateException ignored) {
                // best-effort; the deferred scroll still corrects it
            }
            messageListAdapter.notifyDataSetChanged();
            pinListToBottomBriefly();
            // Belt-and-suspenders: a tall bubble can finish laying out a frame
            // later, so re-assert the bottom on the next list update too.
            scrollToBottomOnNextUpdate = true;
        }
    }

    /**
     * Keep the chat pinned to the bottom across the next layout passes (~300ms).
     * Tapping the send button scrolls and stays put, but the Enter / editor-action
     * send path triggers an extra IME-driven relayout afterwards that knocks the
     * ListView off the bottom — which previously only the debounced UI refresh
     * corrected, showing as a delay (worst on a tall quoted bubble). Re-pinning on
     * each layout corrects it on the same pass, so Enter is as instant as the tap.
     */
    private void pinListToBottomBriefly() {
        if (binding == null) {
            return;
        }
        final android.widget.ListView lv = binding.messagesView;
        final Runnable pin =
                () -> {
                    final int count = lv.getCount();
                    if (count > 0) {
                        ListViewUtils.setSelection(lv, count - 1, true);
                    }
                };
        final android.view.ViewTreeObserver.OnGlobalLayoutListener[] listener =
                new android.view.ViewTreeObserver.OnGlobalLayoutListener[1];
        listener[0] =
                () -> {
                    if (binding != null) {
                        pin.run();
                    }
                };
        lv.getViewTreeObserver().addOnGlobalLayoutListener(listener[0]);
        lv.postDelayed(
                () -> {
                    try {
                        lv.getViewTreeObserver().removeOnGlobalLayoutListener(listener[0]);
                    } catch (final Exception ignored) {
                    }
                },
                300);
        pin.run();
    }

    /**
     * Whether sending a message should scroll the chat to the bottom: either the
     * "scroll to bottom" preference is on, or the user is already at the bottom
     * (so a sent message follows naturally). Evaluated at send time.
     */
    private boolean wantsScrollToBottomOnSend() {
        if (binding == null) {
            return false;
        }
        final boolean prefScrollToBottom =
                PreferenceManager.getDefaultSharedPreferences(requireContext())
                        .getBoolean(
                                "scroll_to_bottom",
                                requireContext().getResources().getBoolean(R.bool.scroll_to_bottom));
        return prefScrollToBottom || scrolledToBottom();
    }

    private boolean storeNextMessage() {
        return storeNextMessage(CharSequences.nullToEmpty(this.binding.textinput.getText()));
    }

    private boolean storeNextMessage(final String msg) {
        final boolean participating =
                conversation.getMode() == Conversational.MODE_SINGLE
                        || conversation.getMucOptions().participating();
        if (this.conversation.getStatus() != Conversation.STATUS_ARCHIVED
                && participating
                && this.conversation.setNextMessage(msg)) {
            requireXmppActivity().xmppConnectionService.updateConversation(this.conversation);
            return true;
        }
        return false;
    }

    public void doneSendingPgpMessage() {
        mSendingPgpMessage.set(false);
    }

    public Long getMaxHttpUploadSize(final Conversation conversation) {

        final var connection = conversation.getAccount().getXmppConnection();
        final var httpUploadService = connection.getManager(HttpUploadManager.class).getService();
        if (httpUploadService == null) {
            return -1L;
        }
        return httpUploadService.getMaxFileSize();
    }

    private void resetMessagesViewPadding() {
        binding.textsend.getLayoutParams().height =
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
        binding.textsend.setVisibility(View.VISIBLE);
        binding.textsend.requestLayout();
    }

    private boolean lastCanWrite = true;

    private void updateEditablity() {
        boolean canWrite =
                this.conversation.getMode() == Conversation.MODE_SINGLE
                        || this.conversation.getMucOptions().participating()
                        || this.conversation.getNextCounterpart() != null;
        this.binding.textinput.setFocusable(canWrite);
        this.binding.textinput.setFocusableInTouchMode(canWrite);
        this.binding.textSendButton.setEnabled(canWrite);
        this.binding.textinput.setCursorVisible(canWrite);
        this.binding.textinput.setEnabled(canWrite);
        // Disable (not just guard) the compose affordances so a visitor's taps produce
        // no ripple/sound and do nothing at all — matching the disabled input/send button.
        this.binding.emojiButton.setEnabled(canWrite);
        this.binding.attachButton.setEnabled(canWrite);
        this.binding.cameraButton.setEnabled(canWrite);
        // Disabling the composer (e.g. a group that's mid-(re)connect and not yet
        // joined) clears its focus; when it re-enables on rejoin, focus would
        // otherwise be stranded (the next arrow lands on the toolbar/list). Put
        // the cursor back — only on that transition, with a hardware keyboard,
        // when nothing else in the chat (a bubble / dialog) holds focus.
        if (canWrite && !lastCanWrite && binding != null
                && !binding.getRoot().isInTouchMode()
                && binding.getRoot().hasWindowFocus()
                && !binding.messagesView.hasFocus()
                && (messageListAdapter == null
                        || messageListAdapter.getNavSelectedUuid() == null)
                && binding.getRoot().findFocus() == null) {
            binding.textinput.requestFocus();
        }
        lastCanWrite = canWrite;
    }

    public void updateSendButton() {
        // Don't change the button while recording (locked mode shows send icon)
        if (binding.voiceRecordingView.isRecording()) {
            return;
        }
        boolean hasAttachments =
                mediaPreviewAdapter != null && mediaPreviewAdapter.hasAttachments();
        final Conversation c = this.conversation;
        final String text = CharSequences.nullToEmpty(this.binding.textinput.getText());
        // Whitespace / newline-only counts as empty (so the mic shows, not send).
        final boolean blank = text.trim().isEmpty();
        final boolean isPrivateMessage = c != null
                && c.getMode() == Conversation.MODE_MULTI
                && c.getNextCounterpart() != null;
        final SendButtonAction action;
        final boolean isCorrection = c != null && c.getCorrectingMessage() != null;
        if (isCorrection) {
            if (blank || text.equals(c.getCorrectingMessage().getBody())) {
                action = SendButtonAction.CANCEL;
            } else {
                action = SendButtonAction.EDIT;
            }
        } else if (isPrivateMessage && blank && !hasAttachments) {
            action = SendButtonAction.CANCEL;
        } else if (hasAttachments || !blank) {
            action = SendButtonAction.TEXT;
        } else {
            action = SendButtonAction.RECORD_VOICE;
        }
        // In private message mode, hide camera/attach/mic — only text is supported
        if (isPrivateMessage) {
            binding.attachButton.setVisibility(View.GONE);
            binding.cameraButton.setVisibility(View.GONE);
        } else {
            binding.attachButton.setVisibility(View.VISIBLE);
            binding.cameraButton.setVisibility(View.VISIBLE);
        }
        this.binding.textSendButton.setTag(action);
        this.binding.textSendButton.setImageResource(
                SendButtonTool.getSendButtonImageResource(action));
    }

    protected void updateStatusMessages() {
        DateSeparator.addAll(this.messageList);
        if (showLoadMoreMessages(conversation)) {
            this.messageList.add(0, Message.createLoadMoreMessage(conversation));
        }
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            final var account = conversation.getAccount();
            final var connection = account.getXmppConnection();
            final var state =
                    connection
                            .getManager(ChatStateManager.class)
                            .getIncoming(conversation.getAddress());
            final var zonedDateTimeFuture =
                    connection
                            .getManager(EntityTimeManager.class)
                            .getZonedDateTime(conversation.getAddress());
            final var zonedDateTime = getOrNull(zonedDateTimeFuture);
            if (Objects.equals(state, Composing.class)) {
                // Show typing in toolbar subtitle for 1:1 chats (like web does)
                final var activity = getActivity();
                if (activity instanceof eu.siacs.conversations.ui.ConversationsActivity ca) {
                    final var actionBar = ca.getSupportActionBar();
                    if (actionBar != null) {
                        final String typingIndicator = ca.getString(R.string.typing_indicator);
                        actionBar.setSubtitle(typingIndicator);
                        // Auto-clear after 5s in case no "stopped" state arrives
                        if (typingClearHandler != null) typingClearHandler.removeCallbacksAndMessages(null);
                        if (typingClearHandler == null) typingClearHandler = new android.os.Handler(android.os.Looper.getMainLooper());
                        typingClearHandler.postDelayed(() -> {
                            if (actionBar.getSubtitle() != null
                                    && actionBar.getSubtitle().toString().equals(typingIndicator)) {
                                final var c = conversation.getContact();
                                actionBar.setSubtitle(
                                        ca.presenceSubtitle(conversation.getAccount(), c));
                            }
                        }, 5000);
                    }
                }
            } else {
                // Restore toolbar subtitle when typing stops
                final var activity2 = getActivity();
                if (activity2 instanceof eu.siacs.conversations.ui.ConversationsActivity ca2) {
                    final var actionBar2 = ca2.getSupportActionBar();
                    if (actionBar2 != null) {
                        final var contact2 = conversation.getContact();
                        actionBar2.setSubtitle(
                                ca2.presenceSubtitle(conversation.getAccount(), contact2));
                    }
                }
                final var contact = conversation.getContact();
                final var availability = contact.getShownStatus();
                if (availability == Presence.Availability.DND
                        && EntityTimeManager.noRecentMessages(conversation)) {
                    final var dndMessage =
                            Message.createStatusMessage(conversation, MessageAdapter.BODY_DND);
                    this.messageList.add(dndMessage);
                } else if (zonedDateTime != null
                        && EntityTimeManager.isDifferentTimeZone(zonedDateTime)
                        && EntityTimeManager.isNightTime(zonedDateTime)
                        && EntityTimeManager.noRecentMessages(conversation)) {
                    final var localTimeMessage =
                            Message.createStatusMessage(
                                    conversation, MessageAdapter.BODY_LOCAL_TIME);
                    localTimeMessage.setTime(zonedDateTime.getOffset().getTotalSeconds());
                    this.messageList.add(localTimeMessage);
                }
                // In direct chats, blue ticks indicate read status instead of a
                // status message, so skip inserting "has read up to this point".
                return;
            }
        } else {
            final MucOptions mucOptions = conversation.getMucOptions();
            final List<MucOptions.User> allUsers = mucOptions.getUsers();
            final Set<ReadByMarker> addedMarkers = new HashSet<>();
            final var usersChatState = mucOptions.getUsersWithChatState(5);
            if (mucOptions.isPrivateAndNonAnonymous()) {
                for (int i = this.messageList.size() - 1; i >= 0; --i) {
                    final Set<ReadByMarker> markersForMessage =
                            messageList.get(i).getReadByMarkers();
                    final List<MucOptions.User> shownMarkers = new ArrayList<>();
                    for (ReadByMarker marker : markersForMessage) {
                        if (!ReadByMarker.contains(marker, addedMarkers)) {
                            addedMarkers.add(
                                    marker); // may be put outside this condition. set should do
                            // dedup anyway
                            MucOptions.User user = mucOptions.getUser(marker);
                            if (user != null && !usersChatState.users().contains(user)) {
                                shownMarkers.add(user);
                            }
                        }
                    }
                    final ReadByMarker markerForSender = ReadByMarker.from(messageList.get(i));
                    final Message statusMessage;
                    final int size = shownMarkers.size();
                    if (size > 1) {
                        final String body;
                        if (size <= 4) {
                            body =
                                    getString(
                                            R.string.contacts_have_read_up_to_this_point,
                                            UIHelper.concatNames(shownMarkers));
                        } else if (ReadByMarker.allUsersRepresented(
                                allUsers, markersForMessage, markerForSender)) {
                            body = getString(R.string.everyone_has_read_up_to_this_point);
                        } else {
                            body =
                                    getString(
                                            R.string.contacts_and_n_more_have_read_up_to_this_point,
                                            UIHelper.concatNames(shownMarkers, 3),
                                            size - 3);
                        }
                        statusMessage = Message.createStatusMessage(conversation, body);
                        statusMessage.setCounterparts(shownMarkers);
                    } else if (size == 1) {
                        statusMessage =
                                Message.createStatusMessage(
                                        conversation,
                                        getString(
                                                R.string.contact_has_read_up_to_this_point,
                                                shownMarkers.get(0).getDisplayName()));
                        statusMessage.setCounterpart(shownMarkers.get(0).getFullJid());
                        statusMessage.setTrueCounterpart(shownMarkers.get(0).getRealJid());
                    } else {
                        statusMessage = null;
                    }
                    if (statusMessage != null) {
                        this.messageList.add(i + 1, statusMessage);
                    }
                    addedMarkers.add(markerForSender);
                    if (ReadByMarker.allUsersRepresented(allUsers, addedMarkers)) {
                        break;
                    }
                }
            }
            // Group typing goes in the chat-window subtitle (like the 1:1 path
            // and the chat-list preview), not an in-list status message. Plain
            // subtitle text, so it's the normal gray — no accent colour. Set
            // here, AFTER invalidateActionBarTitle() has applied the normal
            // subtitle, so this wins while composing; it reverts on the next
            // refresh (typing stopped) or via the 5s auto-clear.
            final boolean groupComposing =
                    !usersChatState.users().isEmpty()
                            && Objects.equals(usersChatState.chatState(), Composing.class);
            if (groupComposing && getActivity()
                    instanceof eu.siacs.conversations.ui.ConversationsActivity ca) {
                final var actionBar = ca.getSupportActionBar();
                if (actionBar != null) {
                    final String typingSubtitle =
                            usersChatState.users().size() == 1
                                    ? getString(
                                            R.string.contact_is_typing,
                                            Iterables.getOnlyElement(usersChatState.users())
                                                    .getDisplayName())
                                    : getString(
                                            R.string.contacts_are_typing,
                                            UIHelper.concatNames(usersChatState.users()));
                    actionBar.setSubtitle(typingSubtitle);
                    if (typingClearHandler != null) {
                        typingClearHandler.removeCallbacksAndMessages(null);
                    }
                    if (typingClearHandler == null) {
                        typingClearHandler =
                                new android.os.Handler(android.os.Looper.getMainLooper());
                    }
                    typingClearHandler.postDelayed(
                            () -> {
                                if (actionBar.getSubtitle() != null
                                        && actionBar.getSubtitle().toString()
                                                .equals(typingSubtitle)) {
                                    ca.invalidateActionBarTitle();
                                }
                            },
                            5000);
                }
            }
        }
    }

    private static ZonedDateTime getOrNull(final ListenableFuture<ZonedDateTime> future) {
        if (future.isDone()) {
            try {
                return future.get();
            } catch (final ExecutionException | InterruptedException ignored) {
                return null;
            }
        }
        return null;
    }

    private void stopScrolling() {
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        binding.messagesView.dispatchTouchEvent(cancel);
    }

    private boolean showLoadMoreMessages(final Conversation c) {
        if (requireXmppActivity().xmppConnectionService == null) {
            return false;
        }
        final var connection = c.getAccount().getXmppConnection();
        final boolean mam = hasMamSupport(c) && !c.getContact().isBlocked();
        final MessageArchiveManager service = connection.getManager(MessageArchiveManager.class);
        return mam
                && (c.getLastClearHistory().getTimestamp() != 0
                        || (c.countMessages() == 0
                                && c.messagesLoaded.get()
                                && c.hasMessagesLeftOnServer()
                                && !service.queryInProgress(c)));
    }

    private boolean hasMamSupport(final Conversation c) {
        if (c.getMode() == Conversation.MODE_SINGLE) {
            final var connection = c.getAccount().getXmppConnection();
            return connection.getManager(MessageArchiveManager.class).hasFeature();
        } else {
            return c.getMucOptions().mamSupport();
        }
    }

    protected void showSnackbar(
            final int message, final int action, final OnClickListener clickListener) {
        showSnackbar(message, action, clickListener, null);
    }

    protected void showSnackbar(
            final int message,
            final int action,
            final OnClickListener clickListener,
            final View.OnLongClickListener longClickListener) {
        this.binding.snackbar.setVisibility(View.VISIBLE);
        this.binding.snackbar.setOnClickListener(null);
        this.binding.snackbarMessage.setText(message);
        this.binding.snackbarMessage.setOnClickListener(null);
        this.binding.snackbarAction.setVisibility(clickListener == null ? View.GONE : View.VISIBLE);
        if (action != 0) {
            this.binding.snackbarAction.setText(action);
        }
        this.binding.snackbarAction.setOnClickListener(clickListener);
        this.binding.snackbarAction.setOnLongClickListener(longClickListener);
    }

    protected void hideSnackbar() {
        this.binding.snackbar.setVisibility(View.GONE);
    }

    private void sendPingMessage() {
        if (conversation == null) return;
        final Message message = new Message(conversation, Message.PING_BODY, conversation.getNextEncryption());
        sendThroughTrustGate(() -> sendMessage(message));
    }

    protected void sendMessage(final Message message) {
        requireXmppActivity().xmppConnectionService.sendMessage(message);
        messageSent();
    }

    protected void sendPgpMessage(final Message message) {
        final XmppConnectionService xmppService = requireXmppActivity().xmppConnectionService;
        final Contact contact = message.getConversation().getContact();
        if (!requireXmppActivity().hasPgp()) {
            requireXmppActivity().showInstallPgpDialog();
            return;
        }
        if (conversation.getAccount().getPgpSignature() == null) {
            requireXmppActivity()
                    .announcePgp(
                            conversation.getAccount(),
                            conversation,
                            null,
                            requireXmppActivity().onOpenPGPKeyPublished);
            return;
        }
        if (!mSendingPgpMessage.compareAndSet(false, true)) {
            Log.d(Config.LOGTAG, "sending pgp message already in progress");
        }
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            if (contact.getPgpKeyId() != 0) {
                final var future = xmppService.getPgpEngine().hasKey(contact);
                Futures.addCallback(
                        future,
                        new FutureCallback<>() {
                            @Override
                            public void onSuccess(final Boolean result) {
                                encryptTextMessage(message);
                            }

                            @Override
                            public void onFailure(@NonNull Throwable t) {
                                if (t instanceof PgpEngine.UserInputRequiredException e) {
                                    startPendingIntent(
                                            e.getPendingIntent(), REQUEST_ENCRYPT_MESSAGE);
                                } else {
                                    final var message = t.getMessage();
                                    if (Strings.isNullOrEmpty(message)) {
                                        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG)
                                                .show();
                                    }
                                    mSendingPgpMessage.set(false);
                                }
                            }
                        },
                        ContextCompat.getMainExecutor(requireContext()));
            } else {
                showNoPGPKeyDialog(
                        false,
                        (dialog, which) -> {
                            conversation.setNextEncryption(Message.ENCRYPTION_NONE);
                            xmppService.updateConversation(conversation);
                            message.setEncryption(Message.ENCRYPTION_NONE);
                            xmppService.sendMessage(message);
                            messageSent();
                        });
            }
        } else {
            if (conversation.getMucOptions().pgpKeysInUse()) {
                if (conversation.getMucOptions().missingPgpKeys()) {
                    Toast warning =
                            Toast.makeText(
                                    getActivity(), R.string.missing_public_keys, Toast.LENGTH_LONG);
                    warning.setGravity(Gravity.CENTER_VERTICAL, 0, 0);
                    warning.show();
                }
                encryptTextMessage(message);
            } else {
                showNoPGPKeyDialog(
                        true,
                        (dialog, which) -> {
                            conversation.setNextEncryption(Message.ENCRYPTION_NONE);
                            message.setEncryption(Message.ENCRYPTION_NONE);
                            xmppService.updateConversation(conversation);
                            xmppService.sendMessage(message);
                            messageSent();
                        });
            }
        }
    }

    public void encryptTextMessage(final Message message) {
        final var future =
                requireXmppActivity().xmppConnectionService.encryptIfNeededAndSend(message);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(Void result) {
                        messageSent();
                    }

                    @Override
                    public void onFailure(@NonNull Throwable t) {
                        if (t instanceof PgpEngine.UserInputRequiredException e) {
                            startPendingIntent(e.getPendingIntent(), REQUEST_SEND_MESSAGE);
                        } else {
                            final String errorMessage = t.getMessage();
                            if (Strings.isNullOrEmpty(errorMessage)) {
                                Toast.makeText(
                                                requireContext(),
                                                R.string.unable_to_connect_to_keychain,
                                                Toast.LENGTH_LONG)
                                        .show();
                            } else {
                                Toast.makeText(requireContext(), errorMessage, Toast.LENGTH_LONG)
                                        .show();
                            }
                            doneSendingPgpMessage();
                        }
                    }
                },
                ContextCompat.getMainExecutor(requireContext()));
    }

    public void showNoPGPKeyDialog(
            final boolean plural, final DialogInterface.OnClickListener listener) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        if (plural) {
            builder.setTitle(getString(R.string.no_pgp_keys));
            builder.setMessage(getText(R.string.contacts_have_no_pgp_keys));
        } else {
            builder.setTitle(getString(R.string.no_pgp_key));
            builder.setMessage(getText(R.string.contact_has_no_pgp_key));
        }
        builder.setNegativeButton(getString(R.string.cancel), null);
        builder.setPositiveButton(getString(R.string.send_unencrypted), listener);
        builder.create().show();
    }

    public void appendText(String text, final boolean doNotAppend) {
        if (text == null) {
            return;
        }
        final Editable editable = this.binding.textinput.getText();
        String previous = editable == null ? "" : editable.toString();
        if (doNotAppend && !TextUtils.isEmpty(previous)) {
            Toast.makeText(getActivity(), R.string.already_drafting_message, Toast.LENGTH_LONG)
                    .show();
            return;
        }
        if (UIHelper.isLastLineQuote(previous)) {
            text = '\n' + text;
        } else if (previous.length() != 0
                && !Character.isWhitespace(previous.charAt(previous.length() - 1))) {
            text = " " + text;
        }
        this.binding.textinput.append(text);
    }

    @Override
    public boolean onEnterPressed(final boolean isCtrlPressed, final long eventTime) {
        // Ignore an Enter pressed before this chat was (re)opened: it's the
        // keypress that opened the chat (e.g. Enter on a contact-search result)
        // leaking into the freshly focused composer, which would otherwise send
        // the restored draft. A genuine send is always pressed after the open.
        if (eventTime > 0 && eventTime <= chatOpenedUptimeMs) {
            return true; // consume, do not send
        }
        if (isCtrlPressed || enterIsSend()) {
            sendMessage();
            return true;
        }
        return false;
    }

    private boolean enterIsSend() {
        final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(getActivity());
        return p.getBoolean("enter_is_send", getResources().getBoolean(R.bool.enter_is_send));
    }

    public boolean onArrowUpCtrlPressed() {
        final Message lastEditableMessage =
                conversation == null ? null : conversation.getLastEditableMessage();
        if (lastEditableMessage != null) {
            correctMessage(lastEditableMessage);
            return true;
        } else {
            Toast.makeText(getActivity(), R.string.could_not_correct_message, Toast.LENGTH_LONG)
                    .show();
            return false;
        }
    }

    @Override
    public void onTypingStarted() {
        final var service = getXmppConnectionService();
        if (service == null) {
            return;
        }
        ChatStateManager.send(conversation, Composing.class);
        composingActive = true;
        lastComposingSentMs = android.os.SystemClock.elapsedRealtime();
        runOnUiThread(this::updateSendButton);
    }

    @Override
    public void onTypingStopped() {
        final var service = getXmppConnectionService();
        if (service == null) {
            return;
        }
        composingActive = false;
        ChatStateManager.send(conversation, Paused.class);
    }

    @Override
    public void onTextDeleted() {
        final var service = getXmppConnectionService();
        if (service == null) {
            return;
        }
        composingActive = false;
        ChatStateManager.send(conversation, Config.DEFAULT_CHAT_STATE);
        if (storeNextMessage()) {
            runOnUiThread(
                    () -> {
                        try {
                            requireConversationsActivity().onConversationsListItemUpdated();
                        } catch (final IllegalStateException ignored) {

                        }
                    });
        }
        runOnUiThread(this::updateSendButton);
    }

    @Override
    public void onTextChanged() {
        runOnUiThread(this::updateSendButton);
        // While the user keeps typing, re-emit "composing" every few seconds
        // (this runs on EditMessage's executor, off the UI thread, like
        // onTypingStarted). Sending the same stanza again would be de-duped, so
        // resend() bypasses that. The recipient now acts on composing repeats
        // (ChatStateManager.process), so the indicator stays alive.
        final Conversation c = this.conversation;
        if (!composingActive || c == null || getXmppConnectionService() == null) {
            return;
        }
        final long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastComposingSentMs >= COMPOSING_REFRESH_MS) {
            lastComposingSentMs = now;
            ChatStateManager.resend(c);
        }
    }

    @Override
    public boolean onTabPressed(boolean repeated) {
        if (conversation == null || conversation.getMode() == Conversation.MODE_SINGLE) {
            return false;
        }
        if (repeated) {
            completionIndex++;
        } else {
            lastCompletionLength = 0;
            completionIndex = 0;
            final String content = this.binding.textinput.getText().toString();
            lastCompletionCursor = this.binding.textinput.getSelectionEnd();
            int start =
                    lastCompletionCursor > 0
                            ? content.lastIndexOf(" ", lastCompletionCursor - 1) + 1
                            : 0;
            firstWord = start == 0;
            incomplete = content.substring(start, lastCompletionCursor);
        }
        List<String> completions = new ArrayList<>();
        for (MucOptions.User user : conversation.getMucOptions().getUsers()) {
            String name = user.resource();
            if (name != null && name.startsWith(incomplete)) {
                completions.add(name + (firstWord ? ": " : " "));
            }
        }
        Collections.sort(completions);
        if (completions.size() > completionIndex) {
            String completion = completions.get(completionIndex).substring(incomplete.length());
            this.binding
                    .textinput
                    .getEditableText()
                    .delete(lastCompletionCursor, lastCompletionCursor + lastCompletionLength);
            this.binding.textinput.getEditableText().insert(lastCompletionCursor, completion);
            lastCompletionLength = completion.length();
        } else {
            completionIndex = -1;
            this.binding
                    .textinput
                    .getEditableText()
                    .delete(lastCompletionCursor, lastCompletionCursor + lastCompletionLength);
            lastCompletionLength = 0;
        }
        return true;
    }

    private void startPendingIntent(PendingIntent pendingIntent, int requestCode) {
        try {
            getActivity()
                    .startIntentSenderForResult(
                            pendingIntent.getIntentSender(),
                            requestCode,
                            null,
                            0,
                            0,
                            0,
                            Compatibility.pgpStartIntentSenderOptions());
        } catch (final SendIntentException ignored) {
        }
    }

    @Override
    public void onBackendConnected() {
        Log.d(Config.LOGTAG, "ConversationFragment.onBackendConnected()");
        String uuid = pendingConversationsUuid.pop();
        if (uuid != null) {
            if (!findAndReInitByUuidOrArchive(uuid)) {
                return;
            }
        } else {
            if (!requireXmppActivity()
                    .xmppConnectionService
                    .isConversationStillOpen(conversation)) {
                clearPending();
                requireConversationsActivity().onConversationArchived(conversation);
                return;
            }
        }
        ActivityResult activityResult = postponedActivityResult.pop();
        if (activityResult != null) {
            handleActivityResult(activityResult);
        }
        clearPending();
    }

    private boolean findAndReInitByUuidOrArchive(@NonNull final String uuid) {
        Conversation conversation =
                requireXmppActivity().xmppConnectionService.findConversationByUuid(uuid);
        if (conversation == null) {
            clearPending();
            requireConversationsActivity().onConversationArchived(null);
            return false;
        }
        reInit(conversation);
        ScrollState scrollState = pendingScrollState.pop();
        String lastMessageUuid = pendingLastMessageUuid.pop();
        List<Attachment> attachments = pendingMediaPreviews.pop();
        if (scrollState != null) {
            setScrollPosition(scrollState, lastMessageUuid);
        }
        if (attachments != null && attachments.size() > 0) {
            Log.d(Config.LOGTAG, "had attachments on restore");
            mediaPreviewAdapter.addMediaPreviews(attachments);
            toggleInputMethod();
        }
        return true;
    }

    private void clearPending() {
        if (postponedActivityResult.clear()) {
            Log.e(Config.LOGTAG, "cleared pending intent with unhandled result left");
            if (pendingTakePhotoUri.clear()) {
                Log.e(Config.LOGTAG, "cleared pending photo uri");
            }
        }
        if (pendingScrollState.clear()) {
            Log.e(Config.LOGTAG, "cleared scroll state");
        }
        if (pendingConversationsUuid.clear()) {
            Log.e(Config.LOGTAG, "cleared pending conversations uuid");
        }
        if (pendingMediaPreviews.clear()) {
            Log.e(Config.LOGTAG, "cleared pending media previews");
        }
    }

    public Conversation getConversation() {
        return conversation;
    }

    @Override
    public void onContactPictureLongClicked(View v, final Message message) {
        final String fingerprint;
        if (message.getEncryption() == Message.ENCRYPTION_PGP
                || message.getEncryption() == Message.ENCRYPTION_DECRYPTED) {
            fingerprint = "pgp";
        } else {
            fingerprint = message.getFingerprint();
        }
        final PopupMenu popupMenu = new PopupMenu(getActivity(), v);
        final Contact contact = message.getContact();
        if (message.getStatus() <= Message.STATUS_RECEIVED
                && (contact == null || !contact.isSelf())) {
            if (message.getConversation().getMode() == Conversation.MODE_MULTI) {
                final var user = conversation.getMucOptions().getUserOrStub(message);
                popupMenu.inflate(R.menu.muc_details_context);
                final Menu menu = popupMenu.getMenu();
                MucDetailsContextMenuHelper.configureMucDetailsContextMenu(
                        requireActivity(), menu, user);
                popupMenu.setOnMenuItemClickListener(
                        menuItem ->
                                MucDetailsContextMenuHelper.onContextItemSelected(
                                        menuItem, user, requireXmppActivity(), fingerprint));
            } else {
                popupMenu.inflate(R.menu.one_on_one_context);
                popupMenu.setOnMenuItemClickListener(
                        item -> {
                            final int id = item.getItemId();
                            if (id == R.id.action_contact_details) {
                                requireXmppActivity()
                                        .switchToContactDetails(
                                                message.getContact(), fingerprint);
                            } else if (id == R.id.action_show_qr_code) {
                                final var uri =
                                        new MiniUri.Xmpp(message.getContact().getAddress());
                                requireXmppActivity().showQrCode(uri);
                            }
                            return true;
                        });
            }
        } else {
            popupMenu.inflate(R.menu.account_context);
            final Menu menu = popupMenu.getMenu();
            menu.findItem(R.id.action_manage_accounts)
                    .setVisible(QuickConversationsService.isConversations());
            popupMenu.setOnMenuItemClickListener(
                    item -> {
                        final int id = item.getItemId();
                        if (id == R.id.action_show_qr_code) {
                            requireXmppActivity()
                                    .showQrCode(conversation.getAccount().getShareableUri());
                        } else if (id == R.id.action_account_details) {
                            requireXmppActivity()
                                    .switchToAccount(
                                            message.getConversation().getAccount(),
                                            fingerprint);
                        } else if (id == R.id.action_manage_accounts) {
                            AccountUtils.launchManageAccounts(requireActivity());
                        }
                        return true;
                    });
        }
        popupMenu.show();
    }

    @Override
    public void onContactPictureClicked(Message message) {
        String fingerprint;
        if (message.getEncryption() == Message.ENCRYPTION_PGP
                || message.getEncryption() == Message.ENCRYPTION_DECRYPTED) {
            fingerprint = "pgp";
        } else {
            fingerprint = message.getFingerprint();
        }
        final boolean received = message.getStatus() <= Message.STATUS_RECEIVED;
        if (received) {
            if (message.getConversation() instanceof Conversation c
                    && message.getConversation().getMode() == Conversation.MODE_MULTI) {
                final var mucOptions = c.getMucOptions();
                if (mucOptions.participating()) {
                    final var user = mucOptions.getUserOrStub(message);
                    if (user.resource() != null) {
                        if (user instanceof MucOptions.Stub) {
                            Toast.makeText(
                                            requireActivity(),
                                            requireActivity()
                                                    .getString(
                                                            R.string.user_has_left_conference,
                                                            user.getDisplayName()),
                                            Toast.LENGTH_SHORT)
                                    .show();
                        }
                        highlightInConference(user.resource());
                    } else {
                        final var counterpart = message.getCounterpart();
                        if (counterpart != null && counterpart.isFullJid()) {
                            highlightInConference(counterpart.getResource());
                        }
                    }
                } else {
                    Toast.makeText(
                                    requireActivity(),
                                    R.string.you_are_not_participating,
                                    Toast.LENGTH_SHORT)
                            .show();
                }
                return;
            } else {
                if (!message.getContact().isSelf()) {
                    requireXmppActivity().switchToContactDetails(message.getContact(), fingerprint);
                    return;
                }
            }
        }
        requireXmppActivity().switchToAccount(message.getConversation().getAccount(), fingerprint);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupCameraButtonTouch() {
        final Runnable longPressRunnable = new Runnable() {
            @Override
            public void run() {
                startQuickVideo();
            }
        };

        binding.cameraButton.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dismissOverlays();
                    quickVideoDownY = event.getRawY();
                    quickVideoHandler.postDelayed(longPressRunnable, QUICK_VIDEO_LONG_PRESS_DELAY);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (quickVideoActive && quickVideoCamera != null) {
                        // First finger: zoom
                        float dy = event.getRawY() - quickVideoDownY;
                        float zoomDelta = -dy / 500f;
                        try {
                            float currentZoom = quickVideoCamera.getCameraInfo()
                                    .getZoomState().getValue().getLinearZoom();
                            float newZoom = Math.max(0f, Math.min(1f, currentZoom + zoomDelta));
                            quickVideoCamera.getCameraControl().setLinearZoom(newZoom);
                        } catch (Exception e) {
                            Log.w(Config.LOGTAG, "Quick video zoom error", e);
                        }
                        quickVideoDownY = event.getRawY();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    quickVideoHandler.removeCallbacks(longPressRunnable);
                    if (quickVideoActive) {
                        stopQuickVideo();
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        attachFile(ATTACHMENT_CHOICE_TAKE_PHOTO);
                    }
                    return true;
            }
            return true;
        });
    }

    @SuppressLint("MissingPermission")
    private void startQuickVideo() {
        final Activity activity = getActivity();
        if (activity == null || !isAdded()) return;

        // Dismiss the soft keyboard if it's open so the video preview isn't
        // covered and the user can pan/zoom freely while recording.
        hideSoftKeyboard(binding.textinput);

        // Check permissions
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            // Fall back to CameraActivity which handles permissions
            attachFile(ATTACHMENT_CHOICE_TAKE_PHOTO);
            return;
        }

        quickVideoActive = true;
        quickVideoTorchOn = false;
        if (quickVideoFlash != null) {
            quickVideoFlash.setImageResource(R.drawable.ic_flash_off_24dp);
        }

        // Pin the activity's orientation to whatever side the device
        // is on right now for the duration of the recording. CameraX's
        // VideoCapture survives a config-change because we use
        // asPersistentRecording(), but the surrounding ConversationFragment
        // would be recreated and the overlay (which lives in the decor
        // view) would get re-attached mid-recording — causing visible
        // flicker and rebinding the preview surface. Locking sidesteps
        // the config-change entirely. Restored to UNSPECIFIED on stop
        // and cancel. Same shape as the voice-note recording lock.
        final int videoLockOrientation =
                getResources().getConfiguration().orientation
                        == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        activity.setRequestedOrientation(videoLockOrientation);

        // Reparent the overlay into the decor view so it covers the entire screen
        if (quickVideoOverlay.getParent() instanceof ViewGroup oldParent) {
            oldParent.removeView(quickVideoOverlay);
        }
        final FrameLayout decorContent =
                (FrameLayout) activity.getWindow().getDecorView()
                        .findViewById(android.R.id.content);
        decorContent.addView(quickVideoOverlay,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        quickVideoOverlay.setFitsSystemWindows(false);
        quickVideoOverlay.setVisibility(View.VISIBLE);

        // Enter immersive full-screen
        final View decorView = activity.getWindow().getDecorView();
        decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);

        final com.google.common.util.concurrent.ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(activity);
        future.addListener(() -> {
            try {
                quickVideoCameraProvider = future.get();
                quickVideoCameraProvider.unbindAll();

                Preview preview = new Preview.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                        .build();
                preview.setSurfaceProvider(quickVideoPreview.getSurfaceProvider());
                quickVideoPreview.setScaleType(PreviewView.ScaleType.FIT_CENTER);

                if (quickVideoCapture == null) {
                    Recorder recorder = new Recorder.Builder()
                            .setQualitySelector(QualitySelector.from(Quality.HD,
                                    androidx.camera.video.FallbackStrategy
                                            .lowerQualityOrHigherThan(Quality.SD)))
                            .build();
                    quickVideoCapture = VideoCapture.withOutput(recorder);
                }
                quickVideoIsBackCamera = true;

                CameraSelector selector = CameraSelector.DEFAULT_BACK_CAMERA;

                quickVideoCamera = quickVideoCameraProvider.bindToLifecycle(
                        ConversationFragment.this, selector, preview, quickVideoCapture);

                // Start recording
                final File cameraDir = new File(activity.getCacheDir(), "Camera");
                if (!cameraDir.exists()) {
                    cameraDir.mkdirs();
                }
                quickVideoFile = new File(cameraDir,
                        "VID_quick_" + System.currentTimeMillis() + ".mp4");
                FileOutputOptions outputOptions =
                        new FileOutputOptions.Builder(quickVideoFile).build();

                quickVideoRecording = quickVideoCapture.getOutput()
                        .prepareRecording(activity, outputOptions)
                        .withAudioEnabled()
                        .asPersistentRecording()
                        .start(ContextCompat.getMainExecutor(activity), event -> {
                            if (event instanceof VideoRecordEvent.Finalize) {
                                VideoRecordEvent.Finalize finalize =
                                        (VideoRecordEvent.Finalize) event;
                                if (!finalize.hasError() && quickVideoFile != null
                                        && quickVideoFile.exists()
                                        && quickVideoFile.length() > 0) {
                                    Uri videoUri = Uri.fromFile(quickVideoFile);
                                    final Intent vidEdit = new Intent(requireContext(),
                                            VideoEditorActivity.class);
                                    vidEdit.setData(videoUri);
                                    startActivityForResult(vidEdit,
                                            VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE);
                                } else if (finalize.hasError()) {
                                    Log.e(Config.LOGTAG, "Quick video error: "
                                            + finalize.getError());
                                    Toast.makeText(activity,
                                            "Video recording failed",
                                            Toast.LENGTH_SHORT).show();
                                }
                                hideQuickVideoOverlay();
                            }
                        });

                // Start timer
                quickVideoStartTime = System.currentTimeMillis();
                quickVideoTimer.setText("00:00");
                quickVideoHandler.post(quickVideoTimerRunnable);
                startQuickVideoOrientationListener();

            } catch (Exception e) {
                Log.e(Config.LOGTAG, "Quick video start failed", e);
                cancelQuickVideo();
            }
        }, ContextCompat.getMainExecutor(activity));
    }

    private void flipQuickVideoCamera() {
        if (quickVideoCameraProvider == null) return;
        if (quickVideoCamera != null) {
            quickVideoCamera.getCameraControl().enableTorch(false);
            quickVideoTorchOn = false;
            if (quickVideoFlash != null) {
                quickVideoFlash.setImageResource(R.drawable.ic_flash_off_24dp);
            }
        }
        quickVideoIsBackCamera = !quickVideoIsBackCamera;
        CameraSelector selector = quickVideoIsBackCamera
                ? CameraSelector.DEFAULT_BACK_CAMERA
                : CameraSelector.DEFAULT_FRONT_CAMERA;
        try {
            quickVideoCameraProvider.unbindAll();
            Preview preview = new Preview.Builder()
                    .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                    .build();
            preview.setSurfaceProvider(quickVideoPreview.getSurfaceProvider());
            quickVideoPreview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
            quickVideoCamera = quickVideoCameraProvider.bindToLifecycle(
                    ConversationFragment.this, selector, preview, quickVideoCapture);
        } catch (Exception e) {
            Log.w(Config.LOGTAG, "Quick video flip failed", e);
        }
    }

    private void toggleQuickVideoTorch() {
        if (quickVideoCamera == null) return;
        quickVideoTorchOn = !quickVideoTorchOn;
        quickVideoCamera.getCameraControl().enableTorch(quickVideoTorchOn);
        if (quickVideoFlash != null) {
            quickVideoFlash.setImageResource(quickVideoTorchOn
                    ? R.drawable.ic_flash_on_24dp
                    : R.drawable.ic_flash_off_24dp);
        }
    }

    private void stopQuickVideo() {
        if (!quickVideoActive) return;
        quickVideoActive = false;
        quickVideoHandler.removeCallbacks(quickVideoTimerRunnable);
        stopQuickVideoOrientationListener();
        releaseQuickVideoOrientationLock();
        if (quickVideoRecording != null) {
            quickVideoRecording.stop();
            quickVideoRecording = null;
        }
    }

    private void cancelQuickVideo() {
        quickVideoActive = false;
        quickVideoHandler.removeCallbacks(quickVideoTimerRunnable);
        stopQuickVideoOrientationListener();
        releaseQuickVideoOrientationLock();
        if (quickVideoRecording != null) {
            quickVideoRecording.stop();
            quickVideoRecording = null;
        }
        // Delete the file since we're cancelling
        if (quickVideoFile != null && quickVideoFile.exists()) {
            quickVideoFile.delete();
        }
        quickVideoFile = null;
        hideQuickVideoOverlay();
    }

    /** Hand rotation back to the activity's manifest-declared default
     *  (SCREEN_ORIENTATION_UNSPECIFIED → respects the device's
     *  auto-rotate / rotation-lock system setting). Called from both
     *  the stop and cancel paths so any exit from the recording state
     *  unwinds the lock that {@link #startQuickVideo} installed. */
    private void releaseQuickVideoOrientationLock() {
        final var activity = getActivity();
        if (activity != null) {
            activity.setRequestedOrientation(
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
    }

    private void startQuickVideoOrientationListener() {
        quickVideoOrientationListener = new OrientationEventListener(requireContext()) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;
                int snapped;
                if (orientation >= 315 || orientation < 45) snapped = 0;
                else if (orientation >= 45 && orientation < 135) snapped = 270;
                else if (orientation >= 135 && orientation < 225) snapped = 180;
                else snapped = 90;

                // Raw orientation for CameraX
                int rawSnapped;
                if (orientation >= 315 || orientation < 45) rawSnapped = 0;
                else if (orientation >= 45 && orientation < 135) rawSnapped = 90;
                else if (orientation >= 135 && orientation < 225) rawSnapped = 180;
                else rawSnapped = 270;

                // Update CameraX video capture rotation
                if (quickVideoCapture != null) {
                    final int surfaceRotation = switch (rawSnapped) {
                        case 90 -> Surface.ROTATION_270;
                        case 180 -> Surface.ROTATION_180;
                        case 270 -> Surface.ROTATION_90;
                        default -> Surface.ROTATION_0;
                    };
                    quickVideoCapture.setTargetRotation(surfaceRotation);
                }

                quickVideoDisplayRotation = snapped;
            }
        };
        quickVideoOrientationListener.enable();
    }

    private void stopQuickVideoOrientationListener() {
        if (quickVideoOrientationListener != null) {
            quickVideoOrientationListener.disable();
            quickVideoOrientationListener = null;
        }
        quickVideoDisplayRotation = -1;
    }

    private void rotateQuickVideoUI(int degrees) {
        float rotation = degrees;
        long duration = 300;
        if (quickVideoFlash != null) {
            quickVideoFlash.animate().rotation(rotation).setDuration(duration).start();
        }
        if (quickVideoTimer != null) {
            quickVideoTimer.animate().rotation(rotation).setDuration(duration).start();
        }
    }

    private void hideQuickVideoOverlay() {
        if (quickVideoCameraProvider != null) {
            quickVideoCameraProvider.unbindAll();
            quickVideoCameraProvider = null;
        }
        quickVideoCamera = null;
        quickVideoCapture = null;
        // Reparent overlay back into the fragment and exit immersive mode
        final Activity activity = getActivity();
        if (quickVideoOverlay != null) {
            quickVideoOverlay.setVisibility(View.GONE);
            if (quickVideoOverlay.getParent() instanceof ViewGroup parent) {
                parent.removeView(quickVideoOverlay);
            }
            if (binding != null) {
                final RelativeLayout fragmentRoot = (RelativeLayout) binding.getRoot();
                fragmentRoot.addView(quickVideoOverlay,
                        new RelativeLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
        if (activity != null) {
            final View decorView = activity.getWindow().getDecorView();
            decorView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }

        if (quickVideoTimer != null) {
            quickVideoTimer.setText("00:00");
        }
    }

    private ConversationsActivity requireConversationsActivity() {
        if (getActivity() instanceof ConversationsActivity ca) {
            return ca;
        }
        throw new IllegalStateException("Fragment not attached to ConversationsActivity");
    }

    /**
     * Insert {@code text} at the EditText's current cursor / replace its
     * current selection. Previously the emoji + space handlers used
     * {@code getText().append(...)} which always wrote to the end of the
     * buffer regardless of where the user was typing.
     */
    private static void insertAtCursor(
            final android.widget.EditText input, final CharSequence text) {
        if (input == null || text == null) return;
        final Editable editable = input.getText();
        int start = Math.max(0, input.getSelectionStart());
        int end = Math.max(0, input.getSelectionEnd());
        if (start > end) { final int tmp = start; start = end; end = tmp; }
        editable.replace(start, end, text);
        // replace() can leave the cursor at the start of the replaced range;
        // move it to the end of the inserted text so typing continues
        // forward from the insertion point.
        input.setSelection(start + text.length());
    }

    /**
     * Cursor-aware backspace for the emoji-picker delete button: deletes the
     * current selection if any, otherwise the grapheme to the left of the
     * cursor (so a flag-sequence emoji like 🇸🇦 vanishes in one tap).
     */
    private static void backspaceAtCursor(final android.widget.EditText input) {
        if (input == null) return;
        final Editable editable = input.getText();
        final int start = input.getSelectionStart();
        final int end = input.getSelectionEnd();
        if (start < 0 || end < 0) return;
        if (start != end) {
            editable.delete(Math.min(start, end), Math.max(start, end));
            return;
        }
        if (start == 0) return;
        final int from = eu.siacs.conversations.ui.widget.CuratedEmojiPickerView
                .previousEmojiBoundary(editable, start);
        editable.delete(from, start);
    }
}
