package eu.siacs.conversations.services;

import static eu.siacs.conversations.utils.Compatibility.s;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.IBinder;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.PowerManager.WakeLock;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.provider.ContactsContract;
import android.security.KeyChain;
import android.util.Log;
import android.util.LruCache;
import android.util.Pair;
import androidx.annotation.IntegerRes;
import androidx.annotation.NonNull;
import androidx.core.app.RemoteInput;
import androidx.core.content.ContextCompat;
import com.google.common.base.Objects;
import com.google.common.base.Optional;
import com.google.common.base.Strings;
import com.google.common.collect.Collections2;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Maps;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.Conversations;
import eu.siacs.conversations.R;
import eu.siacs.conversations.android.JabberIdContact;
import eu.siacs.conversations.crypto.OmemoSetting;
import eu.siacs.conversations.crypto.PgpDecryptionService;
import eu.siacs.conversations.crypto.PgpEngine;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.crypto.axolotl.XmppAxolotlMessage;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Transferable;
import eu.siacs.conversations.entities.Blockable;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.MucOptions;
import eu.siacs.conversations.entities.PresenceTemplate;
import eu.siacs.conversations.entities.Presences;
import eu.siacs.conversations.generator.AbstractGenerator;
import eu.siacs.conversations.generator.IqGenerator;
import eu.siacs.conversations.generator.MessageGenerator;
import eu.siacs.conversations.http.HttpConnectionManager;
import eu.siacs.conversations.http.ServiceOutageStatus;
import eu.siacs.conversations.persistance.DatabaseBackend;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.persistance.UnifiedPushDatabase;
import eu.siacs.conversations.receiver.SystemEventReceiver;
import eu.siacs.conversations.ui.ChooseAccountForProfilePictureActivity;
import eu.siacs.conversations.ui.RtpSessionActivity;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.interfaces.OnAvatarPublication;
import eu.siacs.conversations.ui.interfaces.OnMediaLoaded;
import eu.siacs.conversations.ui.interfaces.OnSearchResultsAvailable;
import eu.siacs.conversations.utils.AccountUtils;
import eu.siacs.conversations.utils.AnonymousSessionManager;
import eu.siacs.conversations.utils.Compatibility;
import eu.siacs.conversations.utils.ConversationsFileObserver;
import eu.siacs.conversations.utils.CryptoHelper;
import eu.siacs.conversations.utils.MimeUtils;
import eu.siacs.conversations.utils.NetworkManager;
import eu.siacs.conversations.utils.PhoneHelper;
import eu.siacs.conversations.utils.QuickLoader;
import eu.siacs.conversations.utils.ReplacingSerialSingleThreadExecutor;
import eu.siacs.conversations.utils.Resolver;
import eu.siacs.conversations.utils.SerialSingleThreadExecutor;
import eu.siacs.conversations.utils.TorServiceUtils;
import eu.siacs.conversations.utils.WakeLockHelper;
import eu.siacs.conversations.xml.Element;
import eu.siacs.conversations.xml.LocalizedContent;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.OnContactStatusChanged;
import eu.siacs.conversations.xmpp.OnKeyStatusUpdated;
import eu.siacs.conversations.xmpp.OnUpdateBlocklist;
import eu.siacs.conversations.xmpp.XmppConnection;
import eu.siacs.conversations.xmpp.forms.Data;
import eu.siacs.conversations.xmpp.jingle.AbstractJingleConnection;
import eu.siacs.conversations.xmpp.jingle.JingleRtpConnection;
import eu.siacs.conversations.xmpp.jingle.Media;
import eu.siacs.conversations.xmpp.jingle.RtpEndUserState;
import eu.siacs.conversations.xmpp.mam.MamReference;
import eu.siacs.conversations.xmpp.manager.ActivityManager;
import eu.siacs.conversations.xmpp.manager.AvatarManager;
import eu.siacs.conversations.xmpp.manager.BlockingManager;
import eu.siacs.conversations.xmpp.manager.BookmarkManager;
import eu.siacs.conversations.xmpp.manager.ChatStateManager;
import eu.siacs.conversations.xmpp.manager.CompanionManager;
import eu.siacs.conversations.xmpp.manager.ClientStateIndicationManager;
import eu.siacs.conversations.xmpp.manager.DisplayedManager;
import eu.siacs.conversations.xmpp.manager.JingleManager;
import eu.siacs.conversations.xmpp.manager.MessageArchiveManager;
import eu.siacs.conversations.xmpp.manager.MultiUserChatManager;
import eu.siacs.conversations.xmpp.manager.NickManager;
import eu.siacs.conversations.xmpp.manager.PepManager;
import eu.siacs.conversations.xmpp.manager.PresenceManager;
import eu.siacs.conversations.xmpp.manager.PushNotificationManager;
import eu.siacs.conversations.xmpp.manager.RegistrationManager;
import eu.siacs.conversations.xmpp.manager.RosterManager;
import eu.siacs.conversations.xmpp.manager.VCardManager;
import im.conversations.android.model.Bookmark;
import im.conversations.android.model.ImmutableBookmark;
import im.conversations.android.xmpp.model.delay.Delay;
import im.conversations.android.xmpp.model.stanza.Iq;
import im.conversations.android.xmpp.model.up.Push;
import java.io.File;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import me.leolin.shortcutbadger.ShortcutBadger;
import okhttp3.HttpUrl;
import org.jxmpp.stringprep.libidn.LibIdnXmppStringprep;
import org.openintents.openpgp.IOpenPgpService2;
import org.openintents.openpgp.util.OpenPgpApi;
import org.openintents.openpgp.util.OpenPgpServiceConnection;

public class XmppConnectionService extends Service {

    public static final String ACTION_REPLY_TO_CONVERSATION = "reply_to_conversations";
    public static final String ACTION_MARK_AS_READ = "mark_as_read";
    public static final String ACTION_SNOOZE = "snooze";
    public static final String ACTION_CLEAR_MESSAGE_NOTIFICATION = "clear_message_notification";
    public static final String ACTION_CLEAR_MISSED_CALL_NOTIFICATION =
            "clear_missed_call_notification";
    public static final String ACTION_DISMISS_ERROR_NOTIFICATIONS = "dismiss_error";
    public static final String ACTION_TRY_AGAIN = "try_again";

    public static final String ACTION_TEMPORARILY_DISABLE = "temporarily_disable";
    public static final String ACTION_APPROVE_VOICE_REQUEST = "approve_voice_request";
    public static final String ACTION_DECLINE_VOICE_REQUEST = "decline_voice_request";
    public static final String ACTION_PING = "ping";
    public static final String ACTION_IDLE_PING = "idle_ping";
    public static final String ACTION_INTERNAL_PING = "internal_ping";
    public static final String ACTION_FCM_TOKEN_REFRESH = "fcm_token_refresh";
    public static final String ACTION_FCM_MESSAGE_RECEIVED = "fcm_message_received";
    public static final String ACTION_DISMISS_CALL = "dismiss_call";
    public static final String ACTION_END_CALL = "end_call";
    public static final String ACTION_CALL_INTEGRATION_SERVICE_STARTED =
            "call_integration_service_started";
    private static final String ACTION_POST_CONNECTIVITY_CHANGE =
            "eu.siacs.conversations.POST_CONNECTIVITY_CHANGE";
    public static final String ACTION_RENEW_UNIFIED_PUSH_ENDPOINTS =
            "eu.siacs.conversations.UNIFIED_PUSH_RENEW";
    public static final String ACTION_QUICK_LOG = "eu.siacs.conversations.QUICK_LOG";
    public static final String ACTION_EXPIRE_MESSAGES = "eu.siacs.conversations.EXPIRE_MESSAGES";

    private static final String SETTING_LAST_ACTIVITY_TS = "last_activity_timestamp";

    /**
     * Per-account "last moment we observed the account ONLINE" timestamp.
     * Drives {@link #getPresenceVisibility(Account)} so both the Android
     * chat-header subtitle and the web-companion's
     * {@code buildSingleSubtitle} share one rule for what to show when
     * we lose our own XMPP connection. Keyed by bare-JID string.
     */
    private final java.util.Map<String, Long> lastAccountOnlineAt = new java.util.HashMap<>();

    private static final long PRESENCE_OFFLINE_GRACE_MS = 5 * 60 * 1000L;

    public enum PresenceVisibility {
        /** Our account is online — render the cached presence verbatim. */
        FULL,
        /** Offline within the grace window — keep cached "last seen X" but
         *  suppress the literal "Online" (we no longer know if they are). */
        SUPPRESS_ONLINE,
        /** Offline past the grace — all cached presence is too stale,
         *  show nothing. */
        BLANK
    }

    /**
     * Decide how much of {@code account}'s cached presence should be
     * exposed in the UI right now, applying the 5-min offline-grace rule.
     * Side-effect: updates {@link #lastAccountOnlineAt} when the account
     * is currently online, so the next offline call has a fresh anchor.
     */
    public PresenceVisibility getPresenceVisibility(final Account account) {
        if (account == null) return PresenceVisibility.BLANK;
        final long now = System.currentTimeMillis();
        final boolean accountOnline =
                account.getStatus() == Account.State.ONLINE
                        && account.getXmppConnection() != null;
        final String key = account.getJid().asBareJid().toString();
        if (accountOnline) {
            lastAccountOnlineAt.put(key, now);
            return PresenceVisibility.FULL;
        }
        final Long lastOnline = lastAccountOnlineAt.get(key);
        if (lastOnline == null || (now - lastOnline) > PRESENCE_OFFLINE_GRACE_MS) {
            return PresenceVisibility.BLANK;
        }
        return PresenceVisibility.SUPPRESS_ONLINE;
    }

    public final CountDownLatch restoredFromDatabaseLatch = new CountDownLatch(1);
    private static final Executor FILE_OBSERVER_EXECUTOR = Executors.newSingleThreadExecutor();
    public static final Executor FILE_ATTACHMENT_EXECUTOR = Executors.newSingleThreadExecutor();

    public final ScheduledExecutorService internalPingExecutor =
            Executors.newSingleThreadScheduledExecutor();
    private static final SerialSingleThreadExecutor VIDEO_COMPRESSION_EXECUTOR =
            new SerialSingleThreadExecutor("VideoCompression");
    private final SerialSingleThreadExecutor mDatabaseWriterExecutor =
            new SerialSingleThreadExecutor("DatabaseWriter");
    private final SerialSingleThreadExecutor mDatabaseReaderExecutor =
            new SerialSingleThreadExecutor("DatabaseReader");
    private final SerialSingleThreadExecutor mNotificationExecutor =
            new SerialSingleThreadExecutor("NotificationExecutor");
    private final IBinder mBinder = new XmppConnectionBinder();
    private final List<Conversation> conversations = new CopyOnWriteArrayList<>();
    private final IqGenerator mIqGenerator = new IqGenerator(this);
    public final HashSet<Jid> mLowPingTimeoutMode = new HashSet<>();
    public DatabaseBackend databaseBackend;
    private final ReplacingSerialSingleThreadExecutor mContactMergerExecutor =
            new ReplacingSerialSingleThreadExecutor("ContactMerger");
    private long mLastActivity = 0;

    private final AppSettings appSettings = new AppSettings(this);
    private final FileBackend fileBackend = new FileBackend(this);
    private MemorizingTrustManager mMemorizingTrustManager;
    private final NotificationService mNotificationService = new NotificationService(this);
    private SharedPreferences.OnSharedPreferenceChangeListener preferenceChangeListener;
    private final UnifiedPushBroker unifiedPushBroker = new UnifiedPushBroker(this);
    private final ChannelDiscoveryService mChannelDiscoveryService =
            new ChannelDiscoveryService(this);
    private final ShortcutService mShortcutService = new ShortcutService(this);
    private CompanionHttpServer companionServer;
    private CompanionHub companionHub;
    private final AtomicBoolean mInitialAddressbookSyncCompleted = new AtomicBoolean(false);
    private final AtomicBoolean mOngoingVideoTranscoding = new AtomicBoolean(false);
    private final AtomicBoolean mForceDuringOnCreate = new AtomicBoolean(false);
    private final AtomicReference<OngoingCall> ongoingCall = new AtomicReference<>();
    private final MessageGenerator mMessageGenerator = new MessageGenerator(this);
    public OnContactStatusChanged onContactStatusChanged =
            (contact, online) -> {
                final var conversation = find(contact);
                if (conversation == null) {
                    return;
                }
                if (online) {
                    if (contact.getPresences().size() == 1) {
                        sendUnsentMessages(conversation);
                    }
                }
                // Refresh conversation list + chat toolbar so presence dots
                // reflect the new state (online/away/xa/dnd/offline) in real time.
                updateConversationUi();
                relayPresenceToCompanion(contact, online);
            };
    private List<Account> accounts;
    private final HttpConnectionManager mHttpConnectionManager = new HttpConnectionManager(this);
    private final AvatarService mAvatarService = new AvatarService(this);
    private final QuickConversationsService mQuickConversationsService =
            new QuickConversationsService(this);
    private final ConversationsFileObserver fileObserver =
            new ConversationsFileObserver(
                    Environment.getExternalStorageDirectory().getAbsolutePath()) {
                @Override
                public void onEvent(final int event, final File file) {
                    markFileDeleted(file);
                }
            };
    private boolean destroyed = false;

    private int unreadCount = -1;

    // Ui callback listeners
    private final Set<OnConversationUpdate> mOnConversationUpdates =
            Collections.newSetFromMap(new WeakHashMap<OnConversationUpdate, Boolean>());
    private final Set<OnShowErrorToast> mOnShowErrorToasts =
            Collections.newSetFromMap(new WeakHashMap<OnShowErrorToast, Boolean>());
    private final Set<OnAccountUpdate> mOnAccountUpdates =
            Collections.newSetFromMap(new WeakHashMap<OnAccountUpdate, Boolean>());
    private final Set<OnCaptchaRequested> mOnCaptchaRequested =
            Collections.newSetFromMap(new WeakHashMap<OnCaptchaRequested, Boolean>());
    private final Set<OnRosterUpdate> mOnRosterUpdates =
            Collections.newSetFromMap(new WeakHashMap<OnRosterUpdate, Boolean>());
    private final Set<OnUpdateBlocklist> mOnUpdateBlocklist =
            Collections.newSetFromMap(new WeakHashMap<OnUpdateBlocklist, Boolean>());
    private final Set<OnMucRosterUpdate> mOnMucRosterUpdate =
            Collections.newSetFromMap(new WeakHashMap<OnMucRosterUpdate, Boolean>());
    private final Set<OnKeyStatusUpdated> mOnKeyStatusUpdated =
            Collections.newSetFromMap(new WeakHashMap<OnKeyStatusUpdated, Boolean>());
    private final Set<OnJingleRtpConnectionUpdate> onJingleRtpConnectionUpdate =
            Collections.newSetFromMap(new WeakHashMap<OnJingleRtpConnectionUpdate, Boolean>());

    private final Object LISTENER_LOCK = new Object();

    public final Set<String> FILENAMES_TO_IGNORE_DELETION = new HashSet<>();

    private final AtomicLong mLastExpiryRun = new AtomicLong(0);

    private OpenPgpServiceConnection pgpServiceConnection;
    private PgpEngine mPgpEngine = null;
    private WakeLock wakeLock;
    private LruCache<String, Bitmap> mBitmapCache;
    private final BroadcastReceiver mInternalEventReceiver = new InternalEventReceiver();
    private final BroadcastReceiver mInternalRestrictedEventReceiver =
            new RestrictedEventReceiver(List.of(TorServiceUtils.ACTION_STATUS));
    private final BroadcastReceiver mInternalScreenEventReceiver = new InternalEventReceiver();

    public boolean isInLowPingTimeoutMode(Account account) {
        synchronized (mLowPingTimeoutMode) {
            return mLowPingTimeoutMode.contains(account.getJid().asBareJid());
        }
    }

    public void startOngoingVideoTranscodingForegroundNotification() {
        mOngoingVideoTranscoding.set(true);
        toggleForegroundService();
    }

    public void stopOngoingVideoTranscodingForegroundNotification() {
        mOngoingVideoTranscoding.set(false);
        toggleForegroundService();
    }

    public boolean areMessagesInitialized() {
        return this.restoredFromDatabaseLatch.getCount() == 0;
    }

    public PgpEngine getPgpEngine() {
        if (pgpServiceConnection != null && pgpServiceConnection.isBound()) {
            if (this.mPgpEngine == null) {
                this.mPgpEngine =
                        new PgpEngine(
                                new OpenPgpApi(
                                        getApplicationContext(), pgpServiceConnection.getService()),
                                this);
            }
            return mPgpEngine;
        } else {
            return null;
        }
    }

    public OpenPgpApi getOpenPgpApi() {
        if (pgpServiceConnection != null && pgpServiceConnection.isBound()) {
            return new OpenPgpApi(this, pgpServiceConnection.getService());
        } else {
            return null;
        }
    }

    public AppSettings getAppSettings() {
        return this.appSettings;
    }

    public FileBackend getFileBackend() {
        return this.fileBackend;
    }

    public AvatarService getAvatarService() {
        return this.mAvatarService;
    }

    public ListenableFuture<Void> attachLocationToConversation(
            final Conversation conversation, final Uri uri) {
        final var encryption = conversation.getNextEncryption();
        final Message message = new Message(conversation, uri.toString(), encryption);
        Message.configurePrivateMessage(message);
        return encryptIfNeededAndSend(message);
    }

    public ListenableFuture<Void> attachFileToConversation(
            final Conversation conversation, final Uri uri, final String type) {
        return attachFileToConversation(conversation, uri, type, false);
    }

    /** Mark a media message view-once only when it qualifies: OMEMO-encrypted,
     *  in a 1:1 or private (non-anonymous) chat. Otherwise the flag is dropped. */
    private void applyViewOnce(
            final Message message, final Conversation conversation, final boolean viewOnce) {
        if (viewOnce
                && message.getEncryption() == Message.ENCRYPTION_AXOLOTL
                && conversation.isSingleOrPrivateAndNonAnonymous()) {
            message.setViewOnce(true);
        }
    }

    public ListenableFuture<Void> attachFileToConversation(
            final Conversation conversation,
            final Uri uri,
            final String type,
            final boolean viewOnce) {
        return attachFileToConversation(conversation, uri, type, viewOnce, null);
    }

    /**
     * Same as {@link #attachFileToConversation(Conversation, Uri, String, boolean)}
     * but invokes {@code onCreated} synchronously with the freshly-built message
     * before the (async) copy/upload starts — lets callers grab its uuid up front
     * (e.g. the companion forward handler, to report upload progress to the web).
     */
    public ListenableFuture<Void> attachFileToConversation(
            final Conversation conversation,
            final Uri uri,
            final String type,
            final boolean viewOnce,
            final java.util.function.Consumer<Message> onCreated) {
        return attachFileToConversation(conversation, uri, type, viewOnce, onCreated, null);
    }

    /**
     * @param compressVideoOverride see {@link AttachFileToConversationRunnable};
     *     pass {@code FALSE} to forward an already-processed video without
     *     recompressing it.
     */
    public ListenableFuture<Void> attachFileToConversation(
            final Conversation conversation,
            final Uri uri,
            final String type,
            final boolean viewOnce,
            final java.util.function.Consumer<Message> onCreated,
            final Boolean compressVideoOverride) {
        final Message message;
        if (conversation.getNextEncryption() == Message.ENCRYPTION_PGP) {
            message = new Message(conversation, "", Message.ENCRYPTION_DECRYPTED);
        } else {
            message = new Message(conversation, "", conversation.getNextEncryption());
        }
        if (!Message.configurePrivateFileMessage(message)) {
            message.setCounterpart(conversation.getNextCounterpart());
            message.setType(Message.TYPE_FILE);
        }
        applyViewOnce(message, conversation, viewOnce);
        if (onCreated != null) {
            onCreated.accept(message);
        }
        final var future = submitAttachToConversation(uri, type, message, compressVideoOverride);
        return Futures.transformAsync(
                future, v -> encryptIfNeededAndSend(message), MoreExecutors.directExecutor());
    }

    private ListenableFuture<Void> submitAttachToConversation(
            final Uri uri, final String type, final Message message) {
        return submitAttachToConversation(uri, type, message, null);
    }

    private ListenableFuture<Void> submitAttachToConversation(
            final Uri uri,
            final String type,
            final Message message,
            final Boolean compressVideoOverride) {
        final AttachFileToConversationRunnable runnable =
                new AttachFileToConversationRunnable(this, uri, type, message, compressVideoOverride);
        if (runnable.isVideoProcessing()) {
            return Futures.submit(runnable, VIDEO_COMPRESSION_EXECUTOR);
        } else {
            return Futures.submit(runnable, FILE_ATTACHMENT_EXECUTOR);
        }
    }

    public ListenableFuture<Void> attachImageToConversation(
            final Conversation conversation, final Uri uri, final String type) {
        return attachImageToConversation(conversation, uri, type, false);
    }

    public ListenableFuture<Void> attachImageToConversation(
            final Conversation conversation,
            final Uri uri,
            final String type,
            final boolean viewOnce) {
        final String mimeType = MimeUtils.guessMimeTypeFromUriAndMime(this, uri, type);
        final String compressPictures = getCompressPicturesPreference();
        // HD only kicks in when the source is actually larger
        // than the HD threshold; smaller images fall through to Standard so we
        // don't keep an oversized JPEG quality setting on a tiny image.
        final boolean hdRequested = "hd".equals(compressPictures);
        final boolean hd = hdRequested
                && getFileBackend().getImageMaxEdge(uri) > Config.IMAGE_HD_SIZE;
        final int maxSize = hd ? Config.IMAGE_HD_SIZE : Config.IMAGE_STANDARD_SIZE;
        final int quality = hd ? Config.IMAGE_HD_QUALITY : Config.IMAGE_STANDARD_QUALITY;

        if ("original".equals(compressPictures)
                || (mimeType != null && mimeType.endsWith("/gif"))
                || getFileBackend().unusualBounds(uri)) {
            Log.d(
                    Config.LOGTAG,
                    conversation.getAccount().getJid().asBareJid()
                            + ": not compressing picture. sending as file");
            return attachFileToConversation(conversation, uri, mimeType, viewOnce);
        }
        final Message message;
        if (conversation.getNextEncryption() == Message.ENCRYPTION_PGP) {
            message = new Message(conversation, "", Message.ENCRYPTION_DECRYPTED);
        } else {
            message = new Message(conversation, "", conversation.getNextEncryption());
        }
        if (!Message.configurePrivateFileMessage(message)) {
            message.setCounterpart(conversation.getNextCounterpart());
            message.setType(Message.TYPE_IMAGE);
        }
        applyViewOnce(message, conversation, viewOnce);
        Log.d(Config.LOGTAG, "attachImage: type=" + message.getType()
                + " mode=" + (hd ? "HD" : "Standard"));
        final var imageCopyFuture =
                Futures.submit(
                        () -> getFileBackend().copyImageToPrivateStorage(message, uri, maxSize, quality),
                        FILE_ATTACHMENT_EXECUTOR);
        final var future =
                Futures.catchingAsync(
                        imageCopyFuture,
                        FileBackend.ImageCompressionException.class,
                        ex -> {
                            message.setType(Message.TYPE_FILE);
                            return submitAttachToConversation(uri, type, message);
                        },
                        MoreExecutors.directExecutor());
        return Futures.transformAsync(
                future, v -> encryptIfNeededAndSend(message), MoreExecutors.directExecutor());
    }

    /**
     * Same compression / send pipeline as attachImageToConversation /
     * attachFileToConversation, but accepts a pre-built Message so the web
     * companion can ack the message UUID back to the browser before
     * compression finishes. Routes images through copyImageToPrivateStorage
     * (which re-encodes and naturally drops EXIF) when the user opted in to
     * picture compression, and videos through AttachFileToConversationRunnable
     * (which transcodes when compressVideo is on, dropping container
     * metadata as a side effect). With "uncompressed" settings the file is
     * copied verbatim — same behaviour as a normal Android-side attach.
     */
    public ListenableFuture<Void> attachCompanionUpload(
            final Conversation conversation,
            final Uri uri,
            final String type,
            final Message message) {
        final String mimeType = MimeUtils.guessMimeTypeFromUriAndMime(this, uri, type);
        final String compressPictures = getCompressPicturesPreference();
        final boolean isImage = mimeType != null && mimeType.startsWith("image/");
        final boolean isGif = mimeType != null && mimeType.endsWith("/gif");
        // Same HD-falls-back-to-Standard rule as attachImageToConversation.
        final boolean hdRequested = "hd".equals(compressPictures);
        final boolean hd = hdRequested && isImage
                && getFileBackend().getImageMaxEdge(uri) > Config.IMAGE_HD_SIZE;
        final int maxSize = hd ? Config.IMAGE_HD_SIZE : Config.IMAGE_STANDARD_SIZE;
        final int quality = hd ? Config.IMAGE_HD_QUALITY : Config.IMAGE_STANDARD_QUALITY;
        final boolean compressImage = isImage && !isGif
                && !"original".equals(compressPictures)
                && !getFileBackend().unusualBounds(uri);
        if (compressImage) {
            message.setType(Message.TYPE_IMAGE);
            final var imageCopyFuture = Futures.submit(
                    () -> getFileBackend().copyImageToPrivateStorage(message, uri, maxSize, quality),
                    FILE_ATTACHMENT_EXECUTOR);
            final var future = Futures.catchingAsync(
                    imageCopyFuture,
                    FileBackend.ImageCompressionException.class,
                    ex -> {
                        message.setType(Message.TYPE_FILE);
                        return submitAttachToConversation(uri, mimeType, message);
                    },
                    MoreExecutors.directExecutor());
            return Futures.transformAsync(
                    future, v -> encryptIfNeededAndSend(message), MoreExecutors.directExecutor());
        }
        // Companion uploads land in the cache dir but are NOT pre-processed by an
        // editor, so force the compression setting to apply (the default cache-dir
        // shortcut would otherwise skip video transcoding for them).
        final var future = submitAttachToConversation(uri, mimeType, message, Boolean.TRUE);
        return Futures.transformAsync(
                future, v -> encryptIfNeededAndSend(message), MoreExecutors.directExecutor());
    }

    public Conversation find(Bookmark bookmark) {
        return find(bookmark.getAccount(), bookmark.getAddress());
    }

    public Conversation find(final Account account, final Jid jid) {
        return find(getConversations(), account, jid);
    }

    public void search(
            final List<String> term,
            final String uuid,
            final OnSearchResultsAvailable onSearchResultsAvailable) {
        MessageSearchTask.search(this, term, uuid, onSearchResultsAvailable);
    }

    @Override
    public int onStartCommand(final Intent intent, int flags, int startId) {
        final String action = Strings.nullToEmpty(intent == null ? null : intent.getAction());
        final boolean needsForegroundService =
                intent != null
                        && intent.getBooleanExtra(
                                SystemEventReceiver.EXTRA_NEEDS_FOREGROUND_SERVICE, false);
        if (needsForegroundService) {
            Log.d(
                    Config.LOGTAG,
                    "toggle forced foreground service after receiving event (action="
                            + action
                            + ")");
            toggleForegroundService(true);
        }
        final String uuid = intent == null ? null : intent.getStringExtra("uuid");
        switch (action) {
            case QuickConversationsService.SMS_RETRIEVED_ACTION:
                mQuickConversationsService.handleSmsReceived(intent);
                break;
            case ConnectivityManager.CONNECTIVITY_ACTION:
                if (new NetworkManager(this).getHint() == NetworkManager.Hint.ACTIVE) {
                    if (Config.POST_CONNECTIVITY_CHANGE_PING_INTERVAL > 0) {
                        schedulePostConnectivityChange();
                    }
                    Resolver.clearCache();
                    // Delay reconnect by 2s to let DNS settle after network change
                    if (Config.RESET_ATTEMPT_COUNT_ON_NETWORK_CHANGE) {
                        internalPingExecutor.schedule(
                                () -> resetAllAttemptCounts(true),
                                2, java.util.concurrent.TimeUnit.SECONDS);
                    }
                    // Defense in depth: kick the relay sweep on the same
                    // 2 s delay so any active session row whose client is
                    // stopped/missing gets re-spawned the moment we have a
                    // network, independent of whether/when XMPP reaches
                    // ONLINE (which is the only other trigger).
                    internalPingExecutor.schedule(
                            this::wakeCompanionRelayClients,
                            2, java.util.concurrent.TimeUnit.SECONDS);
                }
                break;
            case Intent.ACTION_SHUTDOWN:
                logoutAndSave(true);
                return START_NOT_STICKY;
            case ACTION_CLEAR_MESSAGE_NOTIFICATION:
                mNotificationExecutor.execute(
                        () -> {
                            try {
                                final Conversation c = findConversationByUuid(uuid);
                                if (c != null) {
                                    mNotificationService.clearMessages(c);
                                } else {
                                    mNotificationService.clearMessages();
                                }
                                restoredFromDatabaseLatch.await();

                            } catch (InterruptedException e) {
                                Log.d(
                                        Config.LOGTAG,
                                        "unable to process clear message notification");
                            }
                        });
                break;
            case ACTION_CLEAR_MISSED_CALL_NOTIFICATION:
                mNotificationExecutor.execute(
                        () -> {
                            try {
                                final Conversation c = findConversationByUuid(uuid);
                                if (c != null) {
                                    mNotificationService.clearMissedCalls(c);
                                } else {
                                    mNotificationService.clearMissedCalls();
                                }
                                restoredFromDatabaseLatch.await();

                            } catch (InterruptedException e) {
                                Log.d(
                                        Config.LOGTAG,
                                        "unable to process clear missed call notification");
                            }
                        });
                break;
            case ACTION_DISMISS_CALL:
                {
                    final String sessionId =
                            intent == null
                                    ? null
                                    : intent.getStringExtra(RtpSessionActivity.EXTRA_SESSION_ID);
                    rejectRtpSession(sessionId);
                    break;
                }
            case TorServiceUtils.ACTION_STATUS:
                final String status =
                        intent == null ? null : intent.getStringExtra(TorServiceUtils.EXTRA_STATUS);
                // TODO port and host are in 'extras' - but this may not be a reliable source?
                if ("ON".equals(status)) {
                    handleOrbotStartedEvent();
                    return START_STICKY;
                }
                break;
            case ACTION_END_CALL:
                {
                    final String sessionId =
                            intent == null
                                    ? null
                                    : intent.getStringExtra(RtpSessionActivity.EXTRA_SESSION_ID);
                    endRtpSession(sessionId);
                }
                break;
            case ACTION_DISMISS_ERROR_NOTIFICATIONS:
                dismissErrorNotifications();
                break;
            case ACTION_TRY_AGAIN:
                resetAllAttemptCounts(false);
                break;
            case ACTION_REPLY_TO_CONVERSATION:
                final Bundle remoteInput =
                        intent == null ? null : RemoteInput.getResultsFromIntent(intent);
                if (remoteInput == null) {
                    break;
                }
                final CharSequence body = remoteInput.getCharSequence("text_reply");
                final boolean dismissNotification =
                        intent.getBooleanExtra("dismiss_notification", false);
                final String lastMessageUuid = intent.getStringExtra("last_message_uuid");
                if (body == null || body.length() <= 0) {
                    break;
                }
                mNotificationExecutor.execute(
                        () -> {
                            try {
                                restoredFromDatabaseLatch.await();
                                final Conversation c = findConversationByUuid(uuid);
                                if (c != null) {
                                    directReply(
                                            c,
                                            body.toString(),
                                            lastMessageUuid,
                                            dismissNotification);
                                }
                            } catch (InterruptedException e) {
                                Log.d(Config.LOGTAG, "unable to process direct reply");
                            }
                        });
                break;
            case ACTION_EXPIRE_MESSAGES:
                expireOldMessages();
                break;
            case ACTION_MARK_AS_READ:
                mNotificationExecutor.execute(
                        () -> {
                            final Conversation c = findConversationByUuid(uuid);
                            if (c == null) {
                                Log.d(
                                        Config.LOGTAG,
                                        "received mark read intent for unknown conversation ("
                                                + uuid
                                                + ")");
                                return;
                            }
                            try {
                                restoredFromDatabaseLatch.await();
                                sendReadMarker(c, null);
                            } catch (InterruptedException e) {
                                Log.d(
                                        Config.LOGTAG,
                                        "unable to process notification read marker for"
                                                + " conversation "
                                                + c.getName());
                            }
                        });
                break;
            case ACTION_APPROVE_VOICE_REQUEST:
            case ACTION_DECLINE_VOICE_REQUEST:
                {
                    final String nick = intent == null ? null : intent.getStringExtra("nick");
                    final boolean approve = ACTION_APPROVE_VOICE_REQUEST.equals(action);
                    mNotificationExecutor.execute(
                            () -> {
                                try {
                                    restoredFromDatabaseLatch.await();
                                } catch (final InterruptedException e) {
                                    return;
                                }
                                final Conversation c = findConversationByUuid(uuid);
                                if (c == null
                                        || c.getMode() != Conversation.MODE_MULTI
                                        || nick == null) {
                                    return;
                                }
                                final var connection = c.getAccount().getXmppConnection();
                                final var manager =
                                        connection == null
                                                ? null
                                                : connection.getManager(
                                                        eu.siacs.conversations.xmpp.manager
                                                                .MultiUserChatManager.class);
                                if (manager == null) {
                                    return;
                                }
                                if (approve) {
                                    final var request =
                                            c.getMucOptions().getVoiceRequest(nick);
                                    if (request != null) {
                                        manager.approveVoiceRequest(c, request);
                                    } else {
                                        mNotificationService.cancelVoiceRequest(uuid, nick);
                                    }
                                } else {
                                    manager.declineVoiceRequest(c, nick);
                                }
                            });
                }
                break;
            case ACTION_SNOOZE:
                mNotificationExecutor.execute(
                        () -> {
                            final Conversation c = findConversationByUuid(uuid);
                            if (c == null) {
                                Log.d(
                                        Config.LOGTAG,
                                        "received snooze intent for unknown conversation ("
                                                + uuid
                                                + ")");
                                return;
                            }
                            c.setMutedTill(System.currentTimeMillis() + 30 * 60 * 1000);
                            mNotificationService.clearMessages(c);
                            updateConversation(c);
                        });
            case AudioManager.RINGER_MODE_CHANGED_ACTION:
            case NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED:
                if (appSettings.isDndSyncSystem() && appSettings.isAutomaticAvailability()) {
                    refreshAllPresences();
                }
                break;
            case Intent.ACTION_SCREEN_ON:
                deactivateGracePeriod();
            case Intent.ACTION_USER_PRESENT:
            case Intent.ACTION_SCREEN_OFF:
                if (appSettings.isAwayWhenScreenLocked() && appSettings.isAutomaticAvailability()) {
                    refreshAllPresences();
                }
                break;
            case ACTION_FCM_TOKEN_REFRESH:
                refreshAllFcmTokens();
                break;
            case ACTION_RENEW_UNIFIED_PUSH_ENDPOINTS:
                if (intent == null) {
                    break;
                }
                final String instance = intent.getStringExtra("instance");
                final String application = intent.getStringExtra("application");
                final Messenger messenger = intent.getParcelableExtra("messenger");
                final UnifiedPushBroker.PushTargetMessenger pushTargetMessenger;
                if (messenger != null && application != null && instance != null) {
                    pushTargetMessenger =
                            new UnifiedPushBroker.PushTargetMessenger(
                                    new UnifiedPushDatabase.PushTarget(application, instance),
                                    messenger);
                    Log.d(Config.LOGTAG, "found push target messenger");
                } else {
                    pushTargetMessenger = null;
                }
                final Optional<UnifiedPushBroker.Transport> transport =
                        renewUnifiedPushEndpoints(pushTargetMessenger);
                if (instance != null && transport.isPresent()) {
                    unifiedPushBroker.rebroadcastEndpoint(messenger, instance, transport.get());
                }
                break;
            case ACTION_IDLE_PING:
                scheduleNextIdlePing();
                // Piggyback the companion-relay probe on this Doze-exempt
                // alarm (setAndAllowWhileIdle): it's the ONLY thing that
                // reliably runs in deep Doze, where the relay client's own
                // timers are frozen and its reaped socket lingers half-open.
                // Bounds a waiting browser's dead air at one idle-ping
                // interval instead of the whole Doze maintenance cycle;
                // wake() no-ops on healthy sockets, and the metered gate
                // lives inside wakeCompanionRelayClients.
                internalPingExecutor.execute(this::wakeCompanionRelayClients);
                break;
            case PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED: {
                final PowerManager pm = getSystemService(PowerManager.class);
                if (pm != null && !pm.isDeviceIdleMode()) {
                    // Doze EXIT (user unlocked / maintenance window): revive
                    // any relay socket that died during the idle stint.
                    internalPingExecutor.execute(this::wakeCompanionRelayClients);
                }
                break;
            }
            case ACTION_QUICK_LOG:
                final String message = intent == null ? null : intent.getStringExtra("message");
                if (message != null && Config.QUICK_LOG) {
                    quickLog(message);
                }
                break;
            case Intent.ACTION_SEND:
                final Uri uri = intent == null ? null : intent.getData();
                if (uri != null) {
                    Log.d(Config.LOGTAG, "received uri permission for " + uri);
                }
                return START_STICKY;
            case ACTION_TEMPORARILY_DISABLE:
                toggleSoftDisabled(true);
                if (checkListeners()) {
                    stopSelf();
                }
                return START_NOT_STICKY;
        }
        final var extras = intent == null ? null : intent.getExtras();
        try {
            internalPingExecutor.execute(() -> manageAccountConnectionStates(action, extras));
        } catch (final RejectedExecutionException e) {
            Log.e(Config.LOGTAG, "can not schedule connection states manager");
        }
        if (SystemClock.elapsedRealtime() - mLastExpiryRun.get() >= Config.EXPIRY_INTERVAL) {
            expireOldMessages();
        }
        return START_STICKY;
    }

    private void rejectRtpSession(final String sessionId) {
        Log.d(Config.LOGTAG, "received intent to dismiss call with session id " + sessionId);
        for (final var account : this.accounts) {
            final var jingleManager = account.getXmppConnection().getManager(JingleManager.class);
            jingleManager.rejectRtpSession(sessionId);
        }
    }

    public JingleRtpConnection getOngoingRtpConnection() {
        for (final var account : this.accounts) {
            final var jingleManager = account.getXmppConnection().getManager(JingleManager.class);
            final var ongoing = jingleManager.getOngoingRtpConnection();
            if (ongoing != null) {
                return ongoing;
            }
        }
        return null;
    }

    private void endRtpSession(final String sessionId) {
        Log.d(Config.LOGTAG, "received intent to end call with session id " + sessionId);
        for (final var account : this.accounts) {
            final var jingleManager = account.getXmppConnection().getManager(JingleManager.class);
            jingleManager.endRtpSession(sessionId);
        }
    }

    private void quickLog(final String message) {
        if (Strings.isNullOrEmpty(message)) {
            return;
        }
        final Account account = AccountUtils.getFirstEnabled(this);
        if (account == null) {
            return;
        }
        final Conversation conversation =
                findOrCreateConversation(account, Config.BUG_REPORTS, false, true);
        final Message report = new Message(conversation, message, Message.ENCRYPTION_NONE);
        report.setStatus(Message.STATUS_RECEIVED);
        if (conversation.messagesLoadedNewer.get()) {
            conversation.add(report);
        }
        databaseBackend.createMessage(report);
        updateConversationUi();
    }

    public void manageAccountConnectionStatesInternal() {
        manageAccountConnectionStates(ACTION_INTERNAL_PING, null);
    }

    private synchronized void manageAccountConnectionStates(
            final String action, final Bundle extras) {
        final String pushedAccountHash = extras == null ? null : extras.getString("account");
        final boolean interactive = java.util.Objects.equals(ACTION_TRY_AGAIN, action);
        WakeLockHelper.acquire(wakeLock);
        boolean pingNow =
                ConnectivityManager.CONNECTIVITY_ACTION.equals(action)
                        || (Config.POST_CONNECTIVITY_CHANGE_PING_INTERVAL > 0
                                && ACTION_POST_CONNECTIVITY_CHANGE.equals(action));
        final HashSet<Account> pingCandidates = new HashSet<>();
        final String androidId = pushedAccountHash == null ? null : PhoneHelper.getAndroidId(this);
        for (final Account account : accounts) {
            final boolean pushWasMeantForThisAccount =
                    androidId != null
                            && CryptoHelper.getAccountFingerprint(account, androidId)
                                    .equals(pushedAccountHash);
            if (pushWasMeantForThisAccount) {
                final var manager =
                        account.getXmppConnection().getManager(PushNotificationManager.class);
                Log.d(
                        Config.LOGTAG,
                        account.getJid().asBareJid()
                                + ": received push notification #"
                                + manager.incrementAndGetPushNotificationCounter());
            }
            pingNow |=
                    processAccountState(
                            account,
                            interactive,
                            "ui".equals(action),
                            pushWasMeantForThisAccount,
                            pingCandidates);
        }
        if (pingNow) {
            for (final Account account : pingCandidates) {
                final var connection = account.getXmppConnection();
                final boolean lowTimeout = isInLowPingTimeoutMode(account);
                final var delta =
                        (SystemClock.elapsedRealtime() - connection.getLastPacketReceived())
                                / 1000L;
                connection.sendPing();
                Log.d(
                        Config.LOGTAG,
                        String.format(
                                "%s: send ping (action=%s,lowTimeout=%s,interval=%s)",
                                account.getJid().asBareJid(), action, lowTimeout, delta));
                scheduleWakeUpCall(
                        lowTimeout ? Config.LOW_PING_TIMEOUT : Config.PING_TIMEOUT,
                        account.getUuid().hashCode());
            }
        }
        WakeLockHelper.release(wakeLock);
    }

    private void handleOrbotStartedEvent() {
        for (final Account account : accounts) {
            if (account.getStatus() == Account.State.TOR_NOT_AVAILABLE) {
                reconnectAccount(account, false);
            }
        }
    }

    private boolean processAccountState(
            final Account account,
            final boolean interactive,
            final boolean isUiAction,
            final boolean isAccountPushed,
            final HashSet<Account> pingCandidates) {
        final var connection = account.getXmppConnection();
        if (!account.getStatus().isAttemptReconnect()) {
            return false;
        }
        final var requestCode = account.getUuid().hashCode();
        if (account.getStatus() == Account.State.ONLINE) {
            synchronized (mLowPingTimeoutMode) {
                long lastReceived = account.getXmppConnection().getLastPacketReceived();
                long lastSent = account.getXmppConnection().getLastPingSent();
                long pingInterval =
                        isUiAction
                                ? Config.PING_MIN_INTERVAL * 1000
                                : Config.PING_MAX_INTERVAL * 1000;
                long msToNextPing =
                        (Math.max(lastReceived, lastSent) + pingInterval)
                                - SystemClock.elapsedRealtime();
                int pingTimeout =
                        mLowPingTimeoutMode.contains(account.getJid().asBareJid())
                                ? Config.LOW_PING_TIMEOUT * 1000
                                : Config.PING_TIMEOUT * 1000;
                long pingTimeoutIn = (lastSent + pingTimeout) - SystemClock.elapsedRealtime();
                if (lastSent > lastReceived) {
                    if (pingTimeoutIn < 0) {
                        Log.d(Config.LOGTAG, account.getJid().asBareJid() + ": ping timeout");
                        this.reconnectAccount(account, interactive);
                    } else {
                        this.scheduleWakeUpCall(pingTimeoutIn, requestCode);
                    }
                } else {
                    pingCandidates.add(account);
                    if (isAccountPushed) {
                        if (mLowPingTimeoutMode.add(account.getJid().asBareJid())) {
                            Log.d(
                                    Config.LOGTAG,
                                    account.getJid().asBareJid()
                                            + ": entering low ping timeout mode");
                        }
                        return true;
                    } else if (msToNextPing <= 0) {
                        return true;
                    } else {
                        this.scheduleWakeUpCall(msToNextPing, requestCode);
                        if (mLowPingTimeoutMode.remove(account.getJid().asBareJid())) {
                            Log.d(
                                    Config.LOGTAG,
                                    account.getJid().asBareJid()
                                            + ": leaving low ping timeout mode");
                        }
                    }
                }
            }
        } else if (account.getStatus() == Account.State.OFFLINE) {
            reconnectAccount(account, interactive);
        } else if (account.getStatus() == Account.State.CONNECTING) {
            final var connectionDuration = connection.getConnectionDuration();
            final var discoDuration = connection.getDiscoDuration();
            final var connectionTimeout = Config.CONNECT_TIMEOUT * 1000L - connectionDuration;
            final var discoTimeout = Config.CONNECT_DISCO_TIMEOUT * 1000L - discoDuration;
            if (connectionTimeout < 0) {
                connection.triggerConnectionTimeout();
            } else if (discoTimeout < 0) {
                connection.sendDiscoTimeout();
                scheduleWakeUpCall(discoTimeout, requestCode);
            } else {
                scheduleWakeUpCall(Math.min(connectionTimeout, discoTimeout), requestCode);
            }
        } else {
            final boolean aggressive =
                    account.getStatus() == Account.State.SEE_OTHER_HOST
                            || connection.getManager(JingleManager.class).hasJingleRtpConnection();
            if (connection.getTimeToNextAttempt(aggressive) <= 0) {
                reconnectAccount(account, interactive);
            }
        }
        return false;
    }

    private void toggleSoftDisabled(final boolean softDisabled) {
        for (final Account account : this.accounts) {
            if (account.isEnabled()) {
                if (account.setOption(Account.OPTION_SOFT_DISABLED, softDisabled)) {
                    updateAccount(account);
                }
            }
        }
    }

    public void fetchServiceOutageStatus(final Account account) {
        final var sosUrl = account.getKey(Account.KEY_SOS_URL);
        if (Strings.isNullOrEmpty(sosUrl)) {
            return;
        }
        final var url = HttpUrl.parse(sosUrl);
        if (url == null) {
            return;
        }
        Log.d(Config.LOGTAG, account.getJid().asBareJid() + ": fetching service outage " + url);
        Futures.addCallback(
                ServiceOutageStatus.fetch(getApplicationContext(), url),
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final ServiceOutageStatus sos) {
                        Log.d(Config.LOGTAG, "fetched " + sos);
                        account.setServiceOutageStatus(sos);
                        updateAccountUi();
                    }

                    @Override
                    public void onFailure(@NonNull Throwable throwable) {
                        Log.d(Config.LOGTAG, "error fetching sos", throwable);
                    }
                },
                MoreExecutors.directExecutor());
    }

    public boolean processUnifiedPushMessage(
            final Account account, final Jid transport, final Push push) {
        return unifiedPushBroker.processPushMessage(account, transport, push);
    }

    public void reinitializeMuclumbusService() {
        mChannelDiscoveryService.initializeMuclumbusService();
    }

    public void discoverChannels(
            String query,
            ChannelDiscoveryService.Method method,
            ChannelDiscoveryService.OnChannelSearchResultsFound onChannelSearchResultsFound) {
        mChannelDiscoveryService.discover(
                Strings.nullToEmpty(query).trim(), method, onChannelSearchResultsFound);
    }

    public void clearChannelDiscoveryCache() {
        mChannelDiscoveryService.cleanCache();
    }

    public boolean isDataSaverDisabled() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return true;
        }
        final ConnectivityManager connectivityManager = getSystemService(ConnectivityManager.class);
        return !Compatibility.isActiveNetworkMetered(connectivityManager)
                || Compatibility.getRestrictBackgroundStatus(connectivityManager)
                        == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED;
    }

    private ListenableFuture<Void> directReply(
            final Conversation conversation,
            final String body,
            final String lastMessageUuid,
            final boolean dismissAfterReply) {
        final Message inReplyTo =
                lastMessageUuid == null ? null : conversation.findMessageWithUuid(lastMessageUuid);
        final Message message = new Message(conversation, body, conversation.getNextEncryption());
        if (inReplyTo != null && inReplyTo.isPrivateMessage()) {
            Message.configurePrivateMessage(message, inReplyTo.getCounterpart());
        }
        message.markUnread();
        final var future = encryptIfNeededAndSend(message);
        return Futures.transform(
                future,
                v -> {
                    if (dismissAfterReply) {
                        markRead(conversation, true);
                    } else {
                        mNotificationService.pushFromDirectReply(message);
                    }
                    return null;
                },
                MoreExecutors.directExecutor());
    }

    private String getCompressPicturesPreference() {
        return getPreferences()
                .getString(
                        "picture_compression",
                        getResources().getString(R.string.picture_compression));
    }

    private void resetAllAttemptCounts(final boolean reallyAll) {
        for (final var account : accounts) {
            if (account.hasErrorStatus() || reallyAll) {
                Log.d(Config.LOGTAG, account.getJid().asBareJid() + ": resetting attempt count");
                final var connection = account.getXmppConnection();
                connection.resetAttemptCount();
            }
            if (account.setShowErrorNotification(true)) {
                mDatabaseWriterExecutor.execute(() -> databaseBackend.updateAccount(account));
            }
        }
        mNotificationService.updateErrorNotification();
    }

    private void dismissErrorNotifications() {
        for (final Account account : this.accounts) {
            if (account.hasErrorStatus()) {
                Log.d(
                        Config.LOGTAG,
                        account.getJid().asBareJid() + ": dismissing error notification");
                if (account.setShowErrorNotification(false)) {
                    mDatabaseWriterExecutor.execute(() -> databaseBackend.updateAccount(account));
                }
            }
        }
    }

    private void expireOldMessages() {
        expireOldMessages(false);
    }

    public void expireOldMessages(final boolean resetHasMessagesLeftOnServer) {
        mLastExpiryRun.set(SystemClock.elapsedRealtime());
        mDatabaseWriterExecutor.execute(
                () -> {
                    // timestamp may be 0 when automatic message deletion is off;
                    // the sweep still soft-deletes ephemeral (disappearing)
                    // messages whose per-message timer has elapsed, so it must
                    // run unconditionally.
                    final long timestamp = getAutomaticMessageDeletionDate();
                    // Wipe the on-disk bytes of any disappeared ephemeral media
                    // BEFORE the sweep nulls the path — leaves no local trace,
                    // and removes it from the gallery if it had been indexed.
                    for (final String path : databaseBackend.getEphemeralExpiringFilePaths()) {
                        try {
                            final java.io.File file = fileBackend.getFileForPath(path);
                            if (file != null && file.exists() && file.delete()) {
                                fileBackend.updateMediaScanner(file);
                            }
                        } catch (final Exception ignored) {
                        }
                    }
                    databaseBackend.expireOldMessages(timestamp);
                    synchronized (XmppConnectionService.this.conversations) {
                        for (Conversation conversation :
                                XmppConnectionService.this.conversations) {
                            conversation.expireOldMessages(timestamp);
                            if (resetHasMessagesLeftOnServer) {
                                conversation.messagesLoaded.set(true);
                                conversation.setHasMessagesLeftOnServer(true);
                            }
                        }
                    }
                    updateConversationUi();
                    scheduleNextExpiry();
                });
    }

    /** Set an exact alarm for the next ephemeral message expiry so disappearing
     *  messages vanish on time even if the app is idle (mirrors monocles_chat). */
    public void scheduleNextExpiry() {
        mDatabaseWriterExecutor.execute(
                () -> {
                    final long next = databaseBackend.getNextExpiration();
                    if (next <= 0) {
                        return;
                    }
                    final AlarmManager alarmManager =
                            (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                    if (alarmManager == null) {
                        return;
                    }
                    final Intent intent =
                            new Intent(this, eu.siacs.conversations.receiver.SystemEventReceiver.class);
                    intent.setAction(ACTION_EXPIRE_MESSAGES);
                    final PendingIntent pendingIntent =
                            PendingIntent.getBroadcast(
                                    this,
                                    1,
                                    intent,
                                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    try {
                        alarmManager.setAndAllowWhileIdle(
                                AlarmManager.RTC_WAKEUP, next, pendingIntent);
                    } catch (final Exception e) {
                        Log.w(Config.LOGTAG, "unable to schedule ephemeral expiry", e);
                    }
                });
    }

    @SuppressLint("TrulyRandom")
    @Override
    public void onCreate() {
        LibIdnXmppStringprep.setup();
        if (Compatibility.twentySix()) {
            mNotificationService.initializeChannels();
        }
        mChannelDiscoveryService.initializeMuclumbusService();
        mForceDuringOnCreate.set(Compatibility.twentySix());
        toggleForegroundService();
        this.destroyed = false;
        OmemoSetting.load(this);
        eu.siacs.conversations.ui.util.InChatSounds.preload(this);
        updateMemorizingTrustManager();
        final int maxMemory = (int) (Runtime.getRuntime().maxMemory() / 1024);
        final int cacheSize = maxMemory / 8;
        this.mBitmapCache =
                new LruCache<>(cacheSize) {
                    @Override
                    protected int sizeOf(final String key, final Bitmap bitmap) {
                        return bitmap.getByteCount() / 1024;
                    }
                };
        if (mLastActivity == 0) {
            mLastActivity =
                    getPreferences().getLong(SETTING_LAST_ACTIVITY_TS, System.currentTimeMillis());
        }

        Log.d(Config.LOGTAG, "initializing database...");
        this.databaseBackend = DatabaseBackend.getInstance(getApplicationContext());
        Log.d(Config.LOGTAG, "restoring accounts...");
        this.accounts = databaseBackend.getAccounts();
        for (final var account : this.accounts) {
            account.setXmppConnection(new XmppConnection(account, this));
        }
        // hanging anon session cleaned
        this.accounts = databaseBackend.getAccounts();
        for (final var account : this.accounts) {
            account.setXmppConnection(new XmppConnection(account, this));
        }
        
        final boolean hasEnabledAccounts = hasEnabledAccounts();
        toggleSetProfilePictureActivity(hasEnabledAccounts);
        reconfigurePushDistributor();

        if (CallIntegration.hasSystemFeature(this)) {
            CallIntegrationConnectionService.togglePhoneAccountsAsync(this, this.accounts);
        }

        restoreFromDatabase();

        if (QuickConversationsService.isContactListIntegration(this)
                && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
                        == PackageManager.PERMISSION_GRANTED) {
            startContactObserver();
        }
        FILE_OBSERVER_EXECUTOR.execute(fileBackend::deleteHistoricAvatarPath);
        if (Compatibility.hasStoragePermission(this)) {
            Log.d(Config.LOGTAG, "starting file observer");
            FILE_OBSERVER_EXECUTOR.execute(this.fileObserver::startWatching);
            FILE_OBSERVER_EXECUTOR.execute(this::checkForDeletedFiles);
        }
        this.pgpServiceConnection =
                new OpenPgpServiceConnection(
                        this,
                        "org.sufficientlysecure.keychain",
                        new OpenPgpServiceConnection.OnBound() {
                            @Override
                            public void onBound(final IOpenPgpService2 service) {
                                for (Account account : accounts) {
                                    final PgpDecryptionService pgp =
                                            account.getPgpDecryptionService();
                                    if (pgp != null) {
                                        pgp.continueDecryption(true);
                                    }
                                }
                            }

                            @Override
                            public void onError(final Exception exception) {
                                Log.e(Config.LOGTAG, "could not bind to OpenKeyChain", exception);
                            }
                        });
        this.pgpServiceConnection.bindToService();

        final PowerManager powerManager = getSystemService(PowerManager.class);
        if (powerManager != null) {
            this.wakeLock =
                    powerManager.newWakeLock(
                            PowerManager.PARTIAL_WAKE_LOCK, "Conversations:Service");
        }

        toggleForegroundService();
        updateUnreadCountBadge();
        startCompanionWebSocketServer();
        toggleScreenEventReceiver();
        // Force-rebuild the dynamic share-sheet shortcuts on service
        // start so stale entries from a previous version get cleared
        // without waiting for the next roster sync or outgoing message.
        getShortcutService().refresh(true);
        final IntentFilter systemBroadcastFilter = new IntentFilter();
        scheduleNextIdlePing();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            systemBroadcastFilter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        }
        systemBroadcastFilter.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        systemBroadcastFilter.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        systemBroadcastFilter.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        // Doze-exit poke for the companion relay: in deep Doze the relay
        // client's timers freeze while the relay reaps its silent socket at
        // ~40s, so the phone exits Doze holding a half-open ws it believes is
        // fine and the browser sits at "Waiting for your phone" until the
        // next connectivity/XMPP event. Fires on BOTH edges; handler acts on
        // EXIT only. wake() is a 0-byte no-op on healthy sockets.
        systemBroadcastFilter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        ContextCompat.registerReceiver(
                this,
                this.mInternalEventReceiver,
                systemBroadcastFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED);
        final IntentFilter exportedBroadcastFilter = new IntentFilter();
        exportedBroadcastFilter.addAction(TorServiceUtils.ACTION_STATUS);
        ContextCompat.registerReceiver(
                this,
                this.mInternalRestrictedEventReceiver,
                exportedBroadcastFilter,
                ContextCompat.RECEIVER_EXPORTED);
        mForceDuringOnCreate.set(false);
        toggleForegroundService();
        internalPingExecutor.scheduleWithFixedDelay(
                this::manageAccountConnectionStatesInternal, 10, 10, TimeUnit.SECONDS);
        final SharedPreferences sharedPreferences =
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
        // SharedPreferences holds change listeners weakly. Keep a strong reference
        // on the service so the lambda doesn't get garbage-collected.
        preferenceChangeListener = (sp, key) -> {
            Log.d(Config.LOGTAG, "preference '" + key + "' has changed");
            if (AppSettings.KEEP_FOREGROUND_SERVICE.equals(key)) {
                toggleForegroundService();
            } else if (AppSettings.LIMIT_HISTORY_TO_ACCOUNT_AGE.equals(key)) {
                updateConversationUi();
                broadcastHistoryFloorChangedToCompanion();
            } else if (AppSettings.SEND_URL_PREVIEWS.equals(key)
                    || AppSettings.SEND_URL_PREVIEWS_IN_ENCRYPTED_CHATS.equals(key)
                    || AppSettings.HIDE_DELETED_MESSAGES.equals(key)) {
                broadcastUrlPreviewSettingsToCompanion();
                if (AppSettings.HIDE_DELETED_MESSAGES.equals(key)) {
                    // The chat UI on Android picks the new value up via
                    // populateMessageList on the next refresh; force one
                    // now so the visible chat updates without waiting
                    // for the user to navigate away and back.
                    updateConversationUi();
                }
            } else if (AppSettings.COMPANION_WIFI_ONLY.equals(key)) {
                // No CONNECTIVITY_ACTION fires on a mere toggle, so re-evaluate the
                // metered gate now (off the prefs-callback thread): drops relays if
                // turned ON while metered, or reconnects if turned OFF / on Wi-Fi.
                internalPingExecutor.execute(this::wakeCompanionRelayClients);
            }
        };
        sharedPreferences.registerOnSharedPreferenceChangeListener(preferenceChangeListener);
    }

    private void checkForDeletedFiles() {
        if (destroyed) {
            Log.d(
                    Config.LOGTAG,
                    "Do not check for deleted files because service has been destroyed");
            return;
        }
        final long start = SystemClock.elapsedRealtime();
        final List<DatabaseBackend.FilePathInfo> relativeFilePaths =
                databaseBackend.getFilePathInfo();
        final List<DatabaseBackend.FilePathInfo> changed = new ArrayList<>();
        for (final DatabaseBackend.FilePathInfo filePath : relativeFilePaths) {
            if (destroyed) {
                Log.d(
                        Config.LOGTAG,
                        "Stop checking for deleted files because service has been destroyed");
                return;
            }
            final File file = fileBackend.getFileForPath(filePath.path);
            if (filePath.setDeleted(!file.exists())) {
                changed.add(filePath);
            }
        }
        final long duration = SystemClock.elapsedRealtime() - start;
        Log.d(
                Config.LOGTAG,
                "found "
                        + changed.size()
                        + " changed files on start up. total="
                        + relativeFilePaths.size()
                        + ". ("
                        + duration
                        + "ms)");
        if (changed.size() > 0) {
            databaseBackend.markFilesAsChanged(changed);
            markChangedFiles(changed);
        }
    }

    public void startContactObserver() {
        getContentResolver()
                .registerContentObserver(
                        ContactsContract.Contacts.CONTENT_URI,
                        true,
                        new ContentObserver(null) {
                            @Override
                            public void onChange(boolean selfChange) {
                                super.onChange(selfChange);
                                if (restoredFromDatabaseLatch.getCount() == 0) {
                                    loadPhoneContacts();
                                }
                            }
                        });
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_COMPLETE) {
            Log.d(Config.LOGTAG, "clear cache due to low memory");
            getBitmapCache().evictAll();
        }
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(this.mInternalEventReceiver);
            unregisterReceiver(this.mInternalRestrictedEventReceiver);
            unregisterReceiver(this.mInternalScreenEventReceiver);
        } catch (final RuntimeException e) {
            // ignored
        }
        destroyed = false;
        stopCompanionWebSocketServer();
        fileObserver.stopWatching();
        internalPingExecutor.shutdown();
        super.onDestroy();
    }

    private static final int[] COMPANION_PORTS = {8559, 8560, 8561, 8562};

    /**
     * Returns the CompanionHttpServer instance, creating it if necessary.
     * The local HTTP listener is started only when the user has enabled
     * the server in settings. Relay-mode pairing only needs the instance
     * itself (which owns the relayClients map + send executor) — the
     * LAN listener can stay unbound. Lets the user keep the server toggle
     * off and still pair through the cloud relay.
     */
    public synchronized CompanionHttpServer ensureCompanionServer() {
        if (companionServer == null) {
            CompanionSSL.init(this);
            if (companionHub == null) companionHub = new CompanionHub(this);
            for (final int port : COMPANION_PORTS) {
                try {
                    companionServer = new CompanionHttpServer(this, this, companionHub, port);
                    break;
                } catch (final Exception e) {
                    Log.w(Config.LOGTAG,
                            "Failed to instantiate CompanionHttpServer on port "
                                    + port, e);
                }
            }
            if (companionServer == null) return null;
        }
        if (getCompanionServerEnabled() && !companionServer.isAlive()) {
            try {
                companionServer.start();
                Log.d(Config.LOGTAG,
                        "Companion listener started on existing instance");
            } catch (final java.io.IOException e) {
                Log.w(Config.LOGTAG,
                        "Failed to start listener on existing instance", e);
            }
        }
        return companionServer;
    }

    private void startCompanionWebSocketServer() {
        if (companionServer != null && companionServer.isAlive()) return;
        // Even with the LAN toggle off, the phone needs to resume relay
        // clients for any previously-paired relay sessions on every boot —
        // otherwise the user comes back from a reboot to a dead session
        // until they manually open CompanionActivity. Detect that case
        // here and route through the relay-only path.
        final boolean listenerWanted = getCompanionServerEnabled();
        final boolean relayWanted = hasRelayBoundSessions();
        if (!listenerWanted && !relayWanted) return;
        if (companionServer != null) {
            // Instance exists (relay-only) — bring up the listener if the
            // toggle wants it; otherwise just (re)wire relay clients.
            if (listenerWanted) {
                try {
                    companionServer.start();
                    Log.d(Config.LOGTAG,
                            "Companion listener bound on existing instance");
                } catch (final Exception e) {
                    Log.w(Config.LOGTAG,
                            "Failed to start listener on existing instance — recreating", e);
                    try { companionServer.stop(); } catch (final Exception ignored) {}
                    companionServer = null;
                }
            }
            if (companionServer != null) {
                wireCompanionPostStart(companionServer);
                return;
            }
        }
        CompanionSSL.init(this);
        if (companionHub == null) companionHub = new CompanionHub(this);
        if (listenerWanted) {
            for (final int port : COMPANION_PORTS) {
                try {
                    final var server = new CompanionHttpServer(this, this, companionHub, port);
                    server.start();
                    companionServer = server;
                    Log.d(Config.LOGTAG, "Companion server started on port " + port);
                    wireCompanionPostStart(server);
                    return;
                } catch (final java.io.IOException e) {
                    Log.w(Config.LOGTAG, "Port " + port + " unavailable: " + e.getMessage());
                } catch (final Exception e) {
                    Log.e(Config.LOGTAG, "Failed to start companion server", e);
                    return;
                }
            }
            Log.e(Config.LOGTAG, "All companion port pairs in use");
        } else if (relayWanted) {
            // Toggle off, but the DB still has relay-paired sessions —
            // create the instance without binding the listener so their
            // relay clients can resume.
            final var ws = ensureCompanionServer();
            if (ws != null) {
                Log.d(Config.LOGTAG,
                        "Companion (relay-only) bootstrapped for "
                                + "existing relay sessions");
                wireCompanionPostStart(ws);
            }
        }
    }

    /**
     * True if any companion session row in the DB carries a non-null
     * relay_url — i.e., was paired via the cloud relay. Used to decide
     * whether to bootstrap the relay-client infrastructure on boot even
     * when the LAN listener toggle is off.
     */
    private boolean hasRelayBoundSessions() {
        if (databaseBackend == null) return false;
        try {
            for (final var account : getAccounts()) {
                for (final var session
                        : databaseBackend.getCompanionSessions(account.getUuid())) {
                    final String url = session.getRelayUrl();
                    if (url != null && !url.isEmpty()) return true;
                }
            }
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "hasRelayBoundSessions check failed", e);
        }
        return false;
    }

    /**
     * Registers CompanionManager listeners + resumes relay sessions after
     * the local listener comes up. Shared between the fresh-create path
     * and the start-on-existing-instance path so we don't drift.
     */
    private void wireCompanionPostStart(final CompanionHttpServer server) {
        for (final var account : getAccounts()) {
            if (!account.isEnabled()) continue;
            final var connection = account.getXmppConnection();
            if (connection != null) {
                try {
                    connection.getManager(
                            eu.siacs.conversations.xmpp.manager.CompanionManager.class)
                            .registerAsListener();
                } catch (final Exception ignored) {}
                if (account.isOnlineAndConnected()) {
                    try {
                        connection.getManager(
                                eu.siacs.conversations.xmpp.manager.PresenceManager.class).available();
                    } catch (final Exception ignored) {}
                }
            }
            // Resume any relay-mode companion sessions that were paired earlier:
            // the LAN flow rebuilds itself when the browser reconnects, but
            // the phone is the WS initiator in relay mode so nothing reconnects
            // unless we kick off a CompanionRelayClient here.
            try {
                final String jid = account.getJid().asBareJid().toString();
                for (final var session : databaseBackend.getCompanionSessions(account.getUuid())) {
                    final String relayUrl = session.getRelayUrl();
                    if (relayUrl == null || relayUrl.isEmpty()) continue;
                    if (!session.isActive()) continue;
                    server.startRelayClient(
                            session.getSessionId(), jid, relayUrl, null);
                }
            } catch (final Exception e) {
                Log.w(Config.LOGTAG, "Failed to resume relay sessions", e);
            }
        }
    }

    public boolean getCompanionServerEnabled() {
        return getPreferences().getBoolean("companion_server_autostart", false);
    }

    public void setCompanionServerEnabled(final boolean enabled) {
        getPreferences().edit().putBoolean("companion_server_autostart", enabled).apply();
        if (enabled) {
            startCompanionWebSocketServer();
        } else {
            stopCompanionWebSocketServer();
        }
    }

    private void stopCompanionWebSocketServer() {
        stopCompanionWebSocketServer(false);
    }

    /**
     * @param purgeKeepForever when true, delete every companion session row
     *     including ones the user marked "keep-forever". Set when the user
     *     has just removed the last account altogether — there's nothing
     *     left to attach those sessions to.
     */
    private void stopCompanionWebSocketServer(final boolean purgeKeepForever) {
        if (companionServer != null) {
            // Notify connected browsers before shutting down — but ONLY
            // the LAN-bound ones. Relay-bound transports don't depend on
            // the local listener; from their perspective nothing changed
            // when the toggle flips. Telling them "serverShutdown" would
            // bounce them to the QR screen for no reason.
            try {
                final org.json.JSONObject msg = new org.json.JSONObject();
                msg.put("action", "serverShutdown");
                if (purgeKeepForever) msg.put("purgeKeepForever", true);
                if (purgeKeepForever) {
                    // Account-removed scenario: broadcast to everyone,
                    // including relay sessions — there's no account left
                    // to back them anymore so they're definitionally dead.
                    companionServer.broadcastToAllSessions(msg, databaseBackend);
                } else {
                    companionServer.broadcastToLanSessions(msg, databaseBackend);
                }
                Thread.sleep(200);
            } catch (final Exception ignored) {}
            // Clean up sessions in the database. When we still have at least
            // one account around (e.g. only the *enabled* account got deleted
            // but a disabled one remains, or the user toggled the server off
            // from settings), keep:
            //  - keep-forever rows (user explicitly pinned them)
            //  - relay-paired rows: these don't depend on the local HTTP
            //    server being up — the relay is their path home. The local
            //    server toggle is purely about LAN reachability and
            //    shouldn't sweep relay sessions.
            // When purgeKeepForever is set (last account removed entirely),
            // drop every row — there are no accounts left to bind to.
            final java.util.Set<String> relayBound = companionServer != null
                    ? companionServer.getRelaySessionIds()
                    : java.util.Collections.emptySet();
            try {
                if (purgeKeepForever) {
                    databaseBackend.deleteAllCompanionSessions();
                } else {
                    for (final var account : getAccounts()) {
                        for (final var session
                                : databaseBackend.getCompanionSessions(account.getUuid())) {
                            if (session.isKeepForever()) continue;
                            if (relayBound.contains(session.getSessionId())) continue;
                            databaseBackend.deleteCompanionSession(session.getSessionId());
                        }
                    }
                }
            } catch (final Exception e) {
                Log.w(Config.LOGTAG, "Failed to unlink companion sessions on shutdown", e);
            }
            if (purgeKeepForever || relayBound.isEmpty()) {
                // Full shutdown: no relay clients to preserve (either
                // because there are none, or because the purgeKeepForever
                // path means we're tearing down every session anyway).
                companionServer.stopAll();
                companionServer = null;
                // Hub owns the session-cleanup executor + relay client
                // pool. Now that nothing else is using it, shut it down.
                if (companionHub != null) {
                    companionHub.shutdown();
                    companionHub = null;
                }
            } else {
                // Keep the relay-client lifecycle alive. Only the LAN
                // listener goes away — the user's relay-bound browsers
                // stay connected through the cloud and don't even notice
                // the toggle. Re-enabling the server later will bind the
                // listener back on the same instance.
                companionServer.stopListenerOnly();
            }
        }
    }

    public CompanionHttpServer getCompanionWebSocketServer() {
        return companionServer;
    }

    /**
     * Called from {@code AccountStateProcessor} when any account transitions
     * to ONLINE and from the CONNECTIVITY_ACTION handler when the network
     * comes back. Does two things:
     *
     *  1. Sweeps the DB for every active {@link CompanionSession} that has
     *     a relayUrl and ensures a non-stopped {@link CompanionRelayClient}
     *     exists for it. This catches sessions that were never spun up by
     *     {@link #wireCompanionPostStart} (race with account-loading on
     *     boot, server-already-running shortcut path) and sessions whose
     *     client was {@code stop()}ed by a PERMANENT_REJECTS error — they
     *     get a fresh instance instead of staying bricked until the
     *     process restarts.
     *  2. Wakes every existing client, cancelling its backoff timer so it
     *     attempts to connect immediately instead of waiting up to 5s for
     *     the next scheduled tick.
     */
    /**
     * True when companion RELAY connections should be suppressed to save the
     * user's metered data: the global Wi-Fi-only setting is on AND the active
     * network is metered (mobile data or metered Wi-Fi). Evaluated fresh at each
     * decision point (both reads are cheap). Public so CompanionHub /
     * CompanionRelayClient can gate their connects on the same predicate.
     */
    public boolean shouldSuppressRelayForMetered() {
        if (!appSettings.isCompanionWifiOnly()) return false;
        final ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        return cm != null && Compatibility.isActiveNetworkMetered(cm);
    }

    /**
     * Per-session variant of {@link #shouldSuppressRelayForMetered()}. A session
     * the user has just asked to sign out (pending delete) is EXEMPT from the
     * Wi-Fi-only metered gate, so its tiny {@code bufferedDelete} can still be
     * delivered to the relay over a metered network — a deliberate sign-out
     * shouldn't silently stall until the phone is back on Wi-Fi. The relay
     * queues the delete and hands it to the device whenever it next connects,
     * so this only needs a brief metered socket, not a persistent one.
     */
    public boolean shouldSuppressRelayForSession(final String sessionId) {
        if (!shouldSuppressRelayForMetered()) return false;
        try {
            final var s = databaseBackend.getCompanionSession(sessionId);
            if (s != null && s.isPendingDelete()) return false;
        } catch (final Exception ignored) {}
        return true;
    }

    public void wakeCompanionRelayClients() {
        final CompanionHub hub = this.companionHub;
        if (hub == null) return;
        // Wi-Fi-only gate: on a metered network, DROP every relay client (a plain
        // transport close so the web sees peer_gone and waits — never a sign-out)
        // and do NOT sweep/start. Reconnect happens when we return to unmetered:
        // this method re-runs on the CONNECTIVITY_ACTION 2s tick and on a pref flip.
        if (shouldSuppressRelayForMetered()) {
            for (final String sid : hub.getRelaySessionIds()) {
                hub.stopRelayClient(sid);
                // Release the session wake lock + clear the bridged UI state. stop()
                // nulls ws BEFORE close(), so the socket's onClosed never runs
                // handleDisconnect, so the bridged flag would otherwise stay set and
                // pin companionSessionLock for the whole metered stint — defeating the
                // power saving. (Leaves relayPeerIps intact — peer IP is replaced,
                // never cleared.)
                hub.setRelayBrowserBridged(sid, false);
            }
            return;
        }
        final CompanionHttpServer server = this.companionServer;
        if (server != null) {
            try {
                for (final var account : getAccounts()) {
                    if (!account.isEnabled()) continue;
                    final String jid = account.getJid().asBareJid().toString();
                    for (final var session : databaseBackend.getCompanionSessions(account.getUuid())) {
                        final String relayUrl = session.getRelayUrl();
                        if (relayUrl == null || relayUrl.isEmpty()) continue;
                        if (!session.isActive()) continue;
                        server.startRelayClient(
                                session.getSessionId(), jid, relayUrl, null);
                    }
                }
            } catch (final Exception e) {
                Log.w(Config.LOGTAG, "Relay session sweep failed", e);
            }
        }
        hub.wakeRelayClients();
    }

    public void restartFileObserver() {
        Log.d(Config.LOGTAG, "restarting file observer");
        FILE_OBSERVER_EXECUTOR.execute(this.fileObserver::restartWatching);
        FILE_OBSERVER_EXECUTOR.execute(this::checkForDeletedFiles);
    }

    public void toggleScreenEventReceiver() {
        if (appSettings.isAwayWhenScreenLocked() && appSettings.isAutomaticAvailability()) {
            final IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            registerReceiver(this.mInternalScreenEventReceiver, filter);
        } else {
            try {
                unregisterReceiver(this.mInternalScreenEventReceiver);
            } catch (IllegalArgumentException e) {
                // ignored
            }
        }
    }

    public void toggleForegroundService() {
        toggleForegroundService(false);
    }

    public void setOngoingCall(
            AbstractJingleConnection.Id id, Set<Media> media, final boolean reconnecting) {
        ongoingCall.set(new OngoingCall(id, media, reconnecting));
        toggleForegroundService(false);
    }

    public void removeOngoingCall() {
        ongoingCall.set(null);
        toggleForegroundService(false);
    }

    /**
     * Has the user paired at least one web companion (linked device)
     * that's still active? Drives an additional foreground-service
     * trigger so PubSub events (stories, presence) reach paired devices
     * in real time without relying on Doze-deferred sockets.
     */
    private boolean hasActiveLinkedDevice() {
        for (final Account account : getAccounts()) {
            if (!account.isEnabled()) continue;
            try {
                for (final var session :
                        databaseBackend.getCompanionSessions(account.getUuid())) {
                    if (session.isActive()) return true;
                }
            } catch (final Exception ignored) {
            }
        }
        return false;
    }

    private void toggleForegroundService(final boolean force) {
        final boolean status;
        final OngoingCall ongoing = ongoingCall.get();
        final boolean ongoingVideoTranscoding = mOngoingVideoTranscoding.get();
        final int id;
        if (force
                || mForceDuringOnCreate.get()
                || ongoingVideoTranscoding
                || ongoing != null
                || (appSettings.isKeepForegroundService() && hasEnabledAccounts())
                || (hasEnabledAccounts() && hasActiveLinkedDevice())) {
            final Notification notification;
            if (ongoing != null) {
                notification = this.mNotificationService.getOngoingCallNotification(ongoing);
                id = NotificationService.ONGOING_CALL_NOTIFICATION_ID;
                startForegroundOrCatch(id, notification, true);
            } else if (ongoingVideoTranscoding) {
                notification = this.mNotificationService.getIndeterminateVideoTranscoding();
                id = NotificationService.ONGOING_VIDEO_TRANSCODING_NOTIFICATION_ID;
                startForegroundOrCatch(id, notification, false);
            } else {
                notification = this.mNotificationService.createForegroundNotification();
                id = NotificationService.FOREGROUND_NOTIFICATION_ID;
                startForegroundOrCatch(id, notification, false);
            }
            mNotificationService.notify(id, notification);
            status = true;
        } else {
            id = 0;
            stopForeground(true);
            status = false;
        }

        for (final int toBeRemoved :
                Collections2.filter(
                        Arrays.asList(
                                NotificationService.FOREGROUND_NOTIFICATION_ID,
                                NotificationService.ONGOING_CALL_NOTIFICATION_ID,
                                NotificationService.ONGOING_VIDEO_TRANSCODING_NOTIFICATION_ID),
                        i -> i != id)) {
            mNotificationService.cancel(toBeRemoved);
        }
        Log.d(
                Config.LOGTAG,
                "ForegroundService: " + (status ? "on" : "off") + ", notification: " + id);
    }

    private void startForegroundOrCatch(
            final int id, final Notification notification, final boolean requireMicrophone) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                final int foregroundServiceType;
                if (requireMicrophone
                        && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                                == PackageManager.PERMISSION_GRANTED) {
                    foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                    Log.d(Config.LOGTAG, "defaulting to microphone foreground service type");
                } else if (getSystemService(PowerManager.class)
                        .isIgnoringBatteryOptimizations(getPackageName())) {
                    foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED;
                } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED) {
                    foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED) {
                    foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
                } else {
                    foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                    Log.w(Config.LOGTAG, "falling back to special use foreground service type");
                }
                startForeground(id, notification, foregroundServiceType);
            } else {
                startForeground(id, notification);
            }
        } catch (final IllegalStateException | SecurityException e) {
            Log.e(Config.LOGTAG, "Could not start foreground service", e);
        }
    }

    public boolean foregroundNotificationNeedsUpdatingWhenErrorStateChanges() {
        return !mOngoingVideoTranscoding.get()
                && ongoingCall.get() == null
                && appSettings.isKeepForegroundService()
                && hasEnabledAccounts();
    }

    @Override
    public void onTaskRemoved(final Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        if ((appSettings.isKeepForegroundService() && hasEnabledAccounts())
                || mOngoingVideoTranscoding.get()
                || ongoingCall.get() != null) {
            Log.d(Config.LOGTAG, "ignoring onTaskRemoved because foreground service is activated");
        } else {
            this.logoutAndSave(false);
        }
    }

    private void logoutAndSave(final boolean stop) {
        int activeAccounts = 0;
        for (final var account : accounts) {
            if (account.isConnectionEnabled()) {
                account.getXmppConnection().getManager(RosterManager.class).writeToDatabase();
                activeAccounts++;
                XmppConnection.RECONNNECTION_EXECUTOR.execute(() -> logout(account));
            }
        }
        if (stop || activeAccounts == 0) {
            Log.d(Config.LOGTAG, "good bye");
            stopSelf();
        }
    }

    private void schedulePostConnectivityChange() {
        final AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        final long triggerAtMillis =
                SystemClock.elapsedRealtime()
                        + (Config.POST_CONNECTIVITY_CHANGE_PING_INTERVAL * 1000);
        final Intent intent = new Intent(this, SystemEventReceiver.class);
        intent.setAction(ACTION_POST_CONNECTIVITY_CHANGE);
        try {
            final PendingIntent pendingIntent =
                    PendingIntent.getBroadcast(
                            this,
                            1,
                            intent,
                            s()
                                    ? PendingIntent.FLAG_IMMUTABLE
                                            | PendingIntent.FLAG_UPDATE_CURRENT
                                    : PendingIntent.FLAG_UPDATE_CURRENT);
            alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtMillis, pendingIntent);
        } catch (RuntimeException e) {
            Log.e(Config.LOGTAG, "unable to schedule alarm for post connectivity change", e);
        }
    }

    public void scheduleWakeUpCall(final int seconds, final int requestCode) {
        scheduleWakeUpCall((seconds < 0 ? 1 : seconds + 1) * 1000L, requestCode);
    }

    public void scheduleWakeUpCall(final long milliSeconds, final int requestCode) {
        final var timeToWake = SystemClock.elapsedRealtime() + milliSeconds;
        final var alarmManager = getSystemService(AlarmManager.class);
        final Intent intent = new Intent(this, SystemEventReceiver.class);
        intent.setAction(ACTION_PING);
        try {
            final PendingIntent pendingIntent =
                    PendingIntent.getBroadcast(
                            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE);
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, timeToWake, pendingIntent);
        } catch (final RuntimeException e) {
            Log.e(Config.LOGTAG, "unable to schedule alarm for ping", e);
        }
    }

    private void scheduleNextIdlePing() {
        final long timeToWake = SystemClock.elapsedRealtime() + (Config.IDLE_PING_INTERVAL * 1000);
        final AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        final Intent intent = new Intent(this, SystemEventReceiver.class);
        intent.setAction(ACTION_IDLE_PING);
        try {
            final PendingIntent pendingIntent =
                    PendingIntent.getBroadcast(
                            this,
                            0,
                            intent,
                            s()
                                    ? PendingIntent.FLAG_IMMUTABLE
                                            | PendingIntent.FLAG_UPDATE_CURRENT
                                    : PendingIntent.FLAG_UPDATE_CURRENT);
            alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP, timeToWake, pendingIntent);
        } catch (RuntimeException e) {
            Log.d(Config.LOGTAG, "unable to schedule alarm for idle ping", e);
        }
    }

    private void sendFileMessage(
            final Message message, final boolean delay, final boolean forceP2P) {
        final var account = message.getConversation().getAccount();
        Log.d(
                Config.LOGTAG,
                account.getJid().asBareJid() + ": send file message. forceP2P=" + forceP2P);
        if ((account.httpUploadAvailable(fileBackend.getFile(message, false).getSize())
                        || message.getConversation().getMode() == Conversation.MODE_MULTI)
                && !forceP2P) {
            mHttpConnectionManager.createNewUploadConnection(message, delay);
        } else {
            account.getXmppConnection()
                    .getManager(JingleManager.class)
                    .startJingleFileTransfer(message);
        }
    }

    public ListenableFuture<Void> encryptIfNeededAndSend(final Message message) {
        return Futures.transform(
                PgpEngine.encryptIfNeeded(getPgpEngine(), message),
                v -> {
                    sendMessage(message);
                    return null;
                },
                MoreExecutors.directExecutor());
    }

    public void sendMessage(final Message message) {
        sendMessage(message, false, false, false);
        try {
            final Account account = message.getConversation().getAccount();
            final var connection = account.getXmppConnection();
            if (connection != null) {
                connection.getManager(CompanionManager.class).relayOwnMessage(message);
            }
        } catch (final Exception ignored) {}
        // Refresh share-sheet shortcuts so a freshly-chatted contact
        // moves into the top-4 immediately. Async + de-duplicated.
        getShortcutService().refresh();
    }

    private void sendMessage(
            final Message message,
            final boolean resend,
            final boolean delay,
            final boolean forceP2P) {
        final Account account = message.getConversation().getAccount();
        if (account.setShowErrorNotification(true)) {
            databaseBackend.updateAccount(account);
            mNotificationService.updateErrorNotification();
        }
        final Conversation conversation = (Conversation) message.getConversation();
        account.getXmppConnection().getManager(ActivityManager.class).reset();

        // Ephemeral (disappearing) message: stamp the absolute expiry once, off
        // the message's own send time (deterministic + MAM-safe). Matches monocles.
        if (message.getEphemeralTimer() > 0 && message.getExpireAt() == 0) {
            message.setExpireAt(message.getTimeSent() + message.getEphemeralTimer() * 1000L);
            scheduleNextExpiry();
        }

        if (QuickConversationsService.isQuicksy()
                && conversation.getMode() == Conversation.MODE_SINGLE) {
            final Contact contact = conversation.getContact();
            if (!contact.showInRoster() && contact.getOption(Contact.Options.SYNCED_VIA_OTHER)) {
                Log.d(
                        Config.LOGTAG,
                        account.getJid().asBareJid()
                                + ": adding "
                                + contact.getAddress()
                                + " on sending message");
                createContact(contact);
            }
        }

        im.conversations.android.xmpp.model.stanza.Message packet = null;
        final boolean addToConversation = !message.edited();
        boolean saveInDb = addToConversation;
        message.setStatus(Message.STATUS_WAITING);

        if (message.getEncryption() != Message.ENCRYPTION_NONE
                && conversation.getMode() == Conversation.MODE_MULTI
                && conversation.isPrivateAndNonAnonymous()) {
            if (conversation.setAttribute(
                    Conversation.ATTRIBUTE_FORMERLY_PRIVATE_NON_ANONYMOUS, true)) {
                databaseBackend.updateConversation(conversation);
            }
        }

        final boolean inProgressJoin =
                account.getXmppConnection()
                        .getManager(MultiUserChatManager.class)
                        .isJoinInProgress(conversation);

        if (account.isOnlineAndConnected() && !inProgressJoin) {
            switch (message.getEncryption()) {
                case Message.ENCRYPTION_NONE:
                    if (message.needsUploading()) {
                        if (account.httpUploadAvailable(
                                        fileBackend.getFile(message, false).getSize())
                                || conversation.getMode() == Conversation.MODE_MULTI
                                || message.fixCounterpart()) {
                            this.sendFileMessage(message, delay, forceP2P);
                        } else {
                            break;
                        }
                    } else {
                        packet = mMessageGenerator.generateChat(message);
                    }
                    break;
                case Message.ENCRYPTION_PGP:
                case Message.ENCRYPTION_DECRYPTED:
                    if (message.needsUploading()) {
                        if (account.httpUploadAvailable(
                                        fileBackend.getFile(message, false).getSize())
                                || conversation.getMode() == Conversation.MODE_MULTI
                                || message.fixCounterpart()) {
                            this.sendFileMessage(message, delay, forceP2P);
                        } else {
                            break;
                        }
                    } else {
                        packet = mMessageGenerator.generatePgpChat(message);
                    }
                    break;
                case Message.ENCRYPTION_AXOLOTL:
                    message.setFingerprint(account.getAxolotlService().getOwnFingerprint());
                    if (message.needsUploading()) {
                        if (account.httpUploadAvailable(
                                        fileBackend.getFile(message, false).getSize())
                                || conversation.getMode() == Conversation.MODE_MULTI
                                || message.fixCounterpart()) {
                            this.sendFileMessage(message, delay, forceP2P);
                        } else {
                            break;
                        }
                    } else {
                        XmppAxolotlMessage axolotlMessage =
                                account.getAxolotlService().fetchAxolotlMessageFromCache(message);
                        if (axolotlMessage == null) {
                            account.getAxolotlService().preparePayloadMessage(message, delay);
                        } else {
                            packet = mMessageGenerator.generateAxolotlChat(message, axolotlMessage);
                        }
                    }
                    break;
            }
            if (packet != null) {
                if (account.getXmppConnection().getFeatures().sm()
                        || (conversation.getMode() == Conversation.MODE_MULTI
                                && message.getCounterpart().isBareJid())) {
                    message.setStatus(Message.STATUS_UNSEND);
                } else {
                    message.setStatus(Message.STATUS_SEND);
                }
            }
        } else {
            switch (message.getEncryption()) {
                case Message.ENCRYPTION_DECRYPTED:
                    if (!message.needsUploading()) {
                        String pgpBody = message.getEncryptedBody();
                        String decryptedBody = message.getBody();
                        message.setBody(pgpBody); // TODO might throw NPE
                        message.setEncryption(Message.ENCRYPTION_PGP);
                        if (message.edited()) {
                            message.setBody(decryptedBody);
                            message.setEncryption(Message.ENCRYPTION_DECRYPTED);
                            if (!databaseBackend.updateMessage(message, message.getEditedId())) {
                                Log.e(Config.LOGTAG, "error updated message in DB after edit");
                            }
                            updateConversationUi();
                            return;
                        } else {
                            databaseBackend.createMessage(message);
                            saveInDb = false;
                            message.setBody(decryptedBody);
                            message.setEncryption(Message.ENCRYPTION_DECRYPTED);
                        }
                    }
                    break;
                case Message.ENCRYPTION_AXOLOTL:
                    message.setFingerprint(account.getAxolotlService().getOwnFingerprint());
                    break;
            }
        }

        boolean mucMessage =
                conversation.getMode() == Conversation.MODE_MULTI && !message.isPrivateMessage();
        if (mucMessage) {
            message.setCounterpart(conversation.getMucOptions().getSelf().getFullJid());
        }

        if (resend) {
            if (packet != null && addToConversation) {
                if (account.getXmppConnection().getFeatures().sm() || mucMessage) {
                    markMessage(message, Message.STATUS_UNSEND);
                } else {
                    markMessage(message, Message.STATUS_SEND);
                }
            }
        } else {
            if (addToConversation && conversation.messagesLoadedNewer.get()) {
                conversation.add(message);
            }
            if (saveInDb) {
                databaseBackend.createMessage(message);
            } else if (message.edited()) {
                if (!databaseBackend.updateMessage(message, message.getEditedId())) {
                    Log.e(Config.LOGTAG, "error updated message in DB after edit");
                }
            }
            updateConversationUi();
        }
        if (packet != null) {
            if (delay) {
                packet.addExtension(new Delay(Instant.ofEpochMilli(message.getTimeSent())));
            }
            final var chatStateManager =
                    account.getXmppConnection().getManager(ChatStateManager.class);
            if (chatStateManager.setOutgoingChatState(conversation, Config.DEFAULT_CHAT_STATE)) {
                if (this.appSettings.isSendChatStates()) {
                    packet.addExtension(
                            chatStateManager.getOutgoingChatStateExtension(conversation));
                }
            }
            sendMessagePacket(account, packet);
        }
    }

    public void sendUnsentMessages(final Conversation conversation) {
        conversation.findWaitingMessages(message -> resendMessage(message, true));
    }

    public void resendMessage(final Message message, final boolean delay) {
        sendMessage(message, true, delay, false);
    }

    public void markReadUpToStanzaId(final Conversation conversation, final String stanzaId) {
        final Message message = conversation.findMessageWithServerMsgId(stanzaId);
        if (message == null) { // do we want to check if isRead?
            return;
        }
        markReadUpTo(conversation, message);
    }

    public void markReadUpTo(final Conversation conversation, final Message message) {
        final boolean isDismissNotification = isDismissNotification(message);
        final var uuid = message.getUuid();
        Log.d(
                Config.LOGTAG,
                conversation.getAccount().getJid().asBareJid()
                        + ": mark "
                        + conversation.getAddress().asBareJid()
                        + " as read up to "
                        + uuid);
        markRead(conversation, uuid, isDismissNotification);
    }

    private static boolean isDismissNotification(final Message message) {
        Message next = message.next();
        while (next != null) {
            if (message.getStatus() == Message.STATUS_RECEIVED) {
                return false;
            }
            next = next.next();
        }
        return true;
    }

    public void createBookmark(final Account account, final Bookmark bookmark) {
        account.getXmppConnection().getManager(BookmarkManager.class).create(bookmark);
    }

    public void deleteBookmark(final Account account, final Bookmark bookmark) {
        account.getXmppConnection().getManager(BookmarkManager.class).delete(bookmark);
    }

    private void restoreFromDatabase() {
        synchronized (this.conversations) {
            final Map<String, Account> accountLookupTable =
                    ImmutableMap.copyOf(Maps.uniqueIndex(this.accounts, Account::getUuid));
            Log.d(Config.LOGTAG, "restoring conversations...");
            final long startTimeConversationsRestore = SystemClock.elapsedRealtime();
            this.conversations.addAll(
                    databaseBackend.getConversations(Conversation.STATUS_AVAILABLE));
            for (Iterator<Conversation> iterator = conversations.listIterator();
                    iterator.hasNext(); ) {
                Conversation conversation = iterator.next();
                Account account = accountLookupTable.get(conversation.getAccountUuid());
                if (account != null) {
                    conversation.setAccount(account);
                } else {
                    Log.e(
                            Config.LOGTAG,
                            "unable to restore Conversations with " + conversation.getAddress());
                    iterator.remove();
                }
            }
            long diffConversationsRestore =
                    SystemClock.elapsedRealtime() - startTimeConversationsRestore;
            Log.d(
                    Config.LOGTAG,
                    "finished restoring conversations in " + diffConversationsRestore + "ms");
            Runnable runnable =
                    () -> {
                        if (DatabaseBackend.requiresMessageIndexRebuild()) {
                            DatabaseBackend.getInstance(this).rebuildMessagesIndex();
                        }
                        final long deletionDate = getAutomaticMessageDeletionDate();
                        mLastExpiryRun.set(SystemClock.elapsedRealtime());
                        if (deletionDate > 0) {
                            Log.d(
                                    Config.LOGTAG,
                                    "deleting messages that are older than "
                                            + AbstractGenerator.getTimestamp(deletionDate));
                            databaseBackend.expireOldMessages(deletionDate);
                        }
                        Log.d(Config.LOGTAG, "restoring roster...");
                        for (final Account account : accounts) {
                            account.getXmppConnection().getManager(RosterManager.class).restore();
                        }
                        getBitmapCache().evictAll();
                        loadPhoneContacts();
                        Log.d(Config.LOGTAG, "restoring messages...");
                        final long startMessageRestore = SystemClock.elapsedRealtime();
                        final Conversation quickLoad = QuickLoader.get(this.conversations);
                        if (quickLoad != null) {
                            restoreMessages(quickLoad);
                            updateConversationUi();
                            final long diffMessageRestore =
                                    SystemClock.elapsedRealtime() - startMessageRestore;
                            Log.d(
                                    Config.LOGTAG,
                                    "quickly restored "
                                            + quickLoad.getName()
                                            + " after "
                                            + diffMessageRestore
                                            + "ms");
                        }
                        for (Conversation conversation : this.conversations) {
                            if (quickLoad != conversation) {
                                restoreMessages(conversation);
                            }
                        }
                        mNotificationService.finishBacklog();
                        restoredFromDatabaseLatch.countDown();
                        final long diffMessageRestore =
                                SystemClock.elapsedRealtime() - startMessageRestore;
                        Log.d(
                                Config.LOGTAG,
                                "finished restoring messages in " + diffMessageRestore + "ms");
                        updateConversationUi();
                    };
            mDatabaseReaderExecutor.execute(
                    runnable); // will contain one write command (expiry) but that's fine
        }
    }

    private void restoreMessages(Conversation conversation) {
        conversation.addAll(0, databaseBackend.getMessages(conversation, Config.PAGE_SIZE));
        conversation.findUnsentTextMessages(
                message -> markMessage(message, Message.STATUS_WAITING));
        conversation.findUnreadMessagesAndCalls(mNotificationService::pushFromBacklog);
    }

    public boolean loadMessagesAroundUuid(
            final Conversation conversation, final String messageUuid) {
        final long timestamp = databaseBackend.getMessageTimestampByUuid(
                conversation.getUuid(), messageUuid);
        if (timestamp < 0) return false;
        final List<Message> messages = databaseBackend.getMessagesAround(
                conversation, Config.PAGE_SIZE, timestamp);
        if (messages.isEmpty()) return false;
        conversation.clearMessages();
        conversation.addAll(0, messages);
        // Mark the in-memory list as not extending to "now" so scroll-down
        // paging is enabled and new messages don't get glued onto the window.
        conversation.messagesLoadedNewer.set(false);
        // Re-open the scroll-up gate too — the user will likely want to page
        // backwards from the search hit to see surrounding context.
        conversation.messagesLoaded.set(true);
        return true;
    }

    /**
     * Load older history into the conversation — keeping the live tail intact —
     * until {@code messageUuid} is present in memory (or we exhaust history /
     * hit the page cap). Unlike {@link #loadMessagesAroundUuid} this never
     * windows the list: it only prepends older pages, so messagesLoadedNewer
     * stays true. That keeps the conversation's latest message correct, so the
     * Android chat list and the web companion don't reorder to a mid-history
     * message, and scroll-down keeps working. Returns true if the target is now
     * loaded. Best-effort: a quote to a very old message past the cap simply
     * isn't reached (the caller's scroll then no-ops).
     */
    public boolean loadMessagesUntilUuid(
            final Conversation conversation, final String messageUuid) {
        if (messageUuid == null) return false;
        if (conversation.findMessageWithUuid(messageUuid) != null) return true;
        final long targetTime = databaseBackend.getMessageTimestampByUuid(
                conversation.getUuid(), messageUuid);
        if (targetTime < 0) return false;
        // Bound the walk-back: a recent reply needs a page or two; this stops a
        // quote to an ancient message from dragging the whole history into RAM.
        final int maxPages = 12;
        for (int page = 0; page < maxPages; page++) {
            final long oldest = conversation.getOldestStoredTimestamp();
            // Already paged older than the target but still didn't find it
            // (filtered/status-only) — give up rather than loop forever.
            if (oldest > 0 && oldest <= targetTime) break;
            final List<Message> older =
                    databaseBackend.getMessages(conversation, Config.PAGE_SIZE, oldest);
            if (older.isEmpty()) break;
            conversation.addAll(0, older);
            conversation.sort();
            if (conversation.findMessageWithUuid(messageUuid) != null) return true;
            if (older.size() < Config.PAGE_SIZE) break; // reached the head of history
        }
        return conversation.findMessageWithUuid(messageUuid) != null;
    }

    public void rejoinLatestMessages(final Conversation conversation) {
        final List<Message> latest =
                databaseBackend.getMessages(conversation, Config.PAGE_SIZE);
        conversation.clearMessages();
        conversation.addAll(0, latest);
        conversation.messagesLoadedNewer.set(true);
        conversation.messagesLoaded.set(true);
    }

    public void loadPhoneContacts() {
        mContactMergerExecutor.execute(
                () -> {
                    final Map<Jid, JabberIdContact> contacts = JabberIdContact.load(this);
                    Log.d(Config.LOGTAG, "start merging phone contacts with roster");
                    // TODO if we do this merge this only on enabled accounts we need to trigger
                    // this upon enable
                    for (final Account account : accounts) {
                        final var remaining =
                                new ArrayList<>(
                                        account.getRoster()
                                                .getWithSystemAccounts(JabberIdContact.class));
                        for (final JabberIdContact jidContact : contacts.values()) {
                            final Contact contact =
                                    account.getRoster().getContact(jidContact.getJid());
                            boolean needsCacheClean = contact.setPhoneContact(jidContact);
                            if (needsCacheClean) {
                                getAvatarService().clear(contact);
                            }
                            remaining.remove(contact);
                        }
                        for (final Contact contact : remaining) {
                            boolean needsCacheClean =
                                    contact.unsetPhoneContact(JabberIdContact.class);
                            if (needsCacheClean) {
                                getAvatarService().clear(contact);
                            }
                        }
                    }
                    Log.d(Config.LOGTAG, "finished merging phone contacts");
                    mShortcutService.refresh(
                            mInitialAddressbookSyncCompleted.compareAndSet(false, true));
                    updateRosterUi();
                    mQuickConversationsService.considerSync();
                });
    }

    public List<Conversation> getConversations() {
        return this.conversations;
    }

    private void markFileDeleted(final File file) {
        synchronized (FILENAMES_TO_IGNORE_DELETION) {
            if (FILENAMES_TO_IGNORE_DELETION.remove(file.getAbsolutePath())) {
                Log.d(Config.LOGTAG, "ignored deletion of " + file.getAbsolutePath());
                return;
            }
        }
        final boolean isInternalFile = fileBackend.isInternalFile(file);
        final List<String> uuids = databaseBackend.markFileAsDeleted(file, isInternalFile);
        Log.d(
                Config.LOGTAG,
                "deleted file "
                        + file.getAbsolutePath()
                        + " internal="
                        + isInternalFile
                        + ", database hits="
                        + uuids.size());
        markUuidsAsDeletedFiles(uuids);
    }

    private void markUuidsAsDeletedFiles(List<String> uuids) {
        boolean deleted = false;
        for (Conversation conversation : getConversations()) {
            deleted |= conversation.markAsDeleted(uuids);
        }
        for (final String uuid : uuids) {
            evictPreview(uuid);
        }
        if (deleted) {
            updateConversationUi();
        }
    }

    private void markChangedFiles(List<DatabaseBackend.FilePathInfo> infos) {
        boolean changed = false;
        for (Conversation conversation : getConversations()) {
            changed |= conversation.markAsChanged(infos);
        }
        if (changed) {
            updateConversationUi();
        }
    }

    public void populateWithOrderedConversations(final List<Conversation> list) {
        populateWithOrderedConversations(list, true, true);
    }

    public void populateWithOrderedConversations(
            final List<Conversation> list, final boolean includeNoFileUpload, final boolean sort) {
        final List<String> orderedUuids;
        if (sort) {
            orderedUuids = null;
        } else {
            orderedUuids = new ArrayList<>();
            for (Conversation conversation : list) {
                orderedUuids.add(conversation.getUuid());
            }
        }
        list.clear();
        if (includeNoFileUpload) {
            list.addAll(getConversations());
        } else {
            for (Conversation conversation : getConversations()) {
                if (conversation.getMode() == Conversation.MODE_SINGLE
                        || (conversation.getAccount().httpUploadAvailable()
                                && conversation.getMucOptions().participating())) {
                    list.add(conversation);
                }
            }
        }
        try {
            if (orderedUuids != null) {
                Collections.sort(
                        list,
                        (a, b) -> {
                            final int indexA = orderedUuids.indexOf(a.getUuid());
                            final int indexB = orderedUuids.indexOf(b.getUuid());
                            if (indexA == -1 || indexB == -1 || indexA == indexB) {
                                return a.compareTo(b);
                            }
                            return indexA - indexB;
                        });
            } else {
                Collections.sort(list);
            }
        } catch (IllegalArgumentException e) {
            // ignore
        }
    }

    public void loadMoreMessages(
            final Conversation conversation,
            final long timestamp,
            final OnMoreMessagesLoaded callback) {
        final var connection = conversation.getAccount().getXmppConnection();
        if (connection
                .getManager(MessageArchiveManager.class)
                .queryInProgress(conversation, callback)) {
            return;
        } else if (timestamp == 0) {
            return;
        }
        // Public group chats are exempt — their history is non-private and we
        // want users to scroll into older content.
        final long historyFloor = getEffectiveHistoryFloor(conversation.getAccount());
        if (historyFloor > 0
                && timestamp <= historyFloor
                && conversation.isSingleOrPrivateAndNonAnonymous()) {
            callback.onMoreMessagesLoaded(0, conversation);
            return;
        }
        Log.d(
                Config.LOGTAG,
                "load more messages for "
                        + conversation.getName()
                        + " prior to "
                        + MessageGenerator.getTimestamp(timestamp));
        final Runnable runnable =
                () -> {
                    final Account account = conversation.getAccount();
                    List<Message> messages =
                            databaseBackend.getMessages(conversation, 50, timestamp);
                    if (messages.size() > 0) {
                        conversation.addAll(0, messages);
                        callback.onMoreMessagesLoaded(messages.size(), conversation);
                    } else if (conversation.hasMessagesLeftOnServer()
                            && account.isOnlineAndConnected()
                            && conversation.getLastClearHistory().getTimestamp() == 0) {
                        final boolean mamAvailable;
                        if (conversation.getMode() == Conversation.MODE_SINGLE) {
                            mamAvailable =
                                    account.getXmppConnection()
                                                    .getManager(MessageArchiveManager.class)
                                                    .hasFeature()
                                            && !conversation.getContact().isBlocked();
                        } else {
                            mamAvailable = conversation.getMucOptions().mamSupport();
                        }
                        if (mamAvailable) {
                            MessageArchiveManager.Query query =
                                    connection
                                            .getManager(MessageArchiveManager.class)
                                            .query(
                                                    conversation,
                                                    new MamReference(0),
                                                    timestamp,
                                                    false);
                            if (query != null) {
                                query.setCallback(callback);
                                callback.informUser(R.string.fetching_history_from_server);
                            } else {
                                callback.informUser(R.string.not_fetching_history_retention_period);
                            }
                        }
                    }
                };
        mDatabaseReaderExecutor.execute(runnable);
    }

    public void loadNewerMessages(
            final Conversation conversation,
            final long timestamp,
            final OnMoreMessagesLoaded callback) {
        if (timestamp <= 0) {
            callback.onMoreMessagesLoaded(0, conversation);
            return;
        }
        mDatabaseReaderExecutor.execute(
                () -> {
                    final List<Message> messages =
                            databaseBackend.getMessagesAfter(
                                    conversation, Config.PAGE_SIZE, timestamp);
                    if (!messages.isEmpty()) {
                        conversation.appendAll(messages);
                    }
                    if (messages.size() < Config.PAGE_SIZE) {
                        // No further newer messages on disk — list now extends
                        // to "now"; allow normal append behavior to resume.
                        conversation.messagesLoadedNewer.set(true);
                    }
                    callback.onMoreMessagesLoaded(messages.size(), conversation);
                });
    }

    public List<Account> getAccounts() {
        return this.accounts;
    }

    public Conversation find(final Contact contact) {
        for (final Conversation conversation : this.conversations) {
            if (conversation.getContact() == contact) {
                return conversation;
            }
        }
        return null;
    }

    public Conversation find(
            final Iterable<Conversation> haystack, final Account account, final Jid jid) {
        if (jid == null) {
            return null;
        }
        for (final Conversation conversation : haystack) {
            if ((account == null || conversation.getAccount() == account)
                    && (conversation.getAddress().asBareJid().equals(jid.asBareJid()))) {
                return conversation;
            }
        }
        return null;
    }

    public boolean isConversationStillOpen(final Conversation conversation) {
        synchronized (this.conversations) {
            for (Conversation current : this.conversations) {
                if (current == conversation) {
                    return true;
                }
            }
        }
        return false;
    }

    public Conversation findOrCreateConversation(
            Account account, Jid jid, boolean muc, final boolean async) {
        return this.findOrCreateConversation(account, jid, muc, false, async);
    }

    public Conversation findOrCreateConversation(
            final Account account,
            final Jid jid,
            final boolean muc,
            final boolean joinAfterCreate,
            final boolean async) {
        return this.findOrCreateConversation(account, jid, muc, joinAfterCreate, null, async);
    }

    public Conversation findOrCreateConversation(
            final Account account,
            final Jid jid,
            final boolean muc,
            final boolean joinAfterCreate,
            final MessageArchiveManager.Query query,
            final boolean async) {
        synchronized (this.conversations) {
            final var cached = find(account, jid);
            if (cached != null) {
                return cached;
            }
            final var existing = databaseBackend.findConversation(account, jid);
            final Conversation conversation;
            final boolean loadMessagesFromDb;
            if (existing != null) {
                conversation = existing;
                loadMessagesFromDb = restoreFromArchive(conversation, jid, muc);
            } else {
                String conversationName;
                final Contact contact = account.getRoster().getContact(jid);
                if (contact != null) {
                    conversationName = contact.getDisplayName();
                } else {
                    conversationName = jid.getLocal();
                }
                if (muc) {
                    conversation =
                            new Conversation(
                                    conversationName, account, jid, Conversation.MODE_MULTI);
                } else {
                    conversation =
                            new Conversation(
                                    conversationName,
                                    account,
                                    jid.asBareJid(),
                                    Conversation.MODE_SINGLE);
                }
                this.databaseBackend.createConversation(conversation);
                loadMessagesFromDb = false;
            }
            if (async) {
                mDatabaseReaderExecutor.execute(
                        () ->
                                postProcessConversation(
                                        conversation, loadMessagesFromDb, joinAfterCreate, query));
            } else {
                postProcessConversation(conversation, loadMessagesFromDb, joinAfterCreate, query);
            }
            this.conversations.add(conversation);
            updateConversationUi();
            return conversation;
        }
    }

    public Conversation findConversationByUuidReliable(final String uuid) {
        final var cached = findConversationByUuid(uuid);
        if (cached != null) {
            return cached;
        }
        final var existing = databaseBackend.findConversation(uuid);
        if (existing == null) {
            return null;
        }
        Log.d(Config.LOGTAG, "restoring conversation with " + existing.getAddress() + " from DB");
        final Map<String, Account> accounts =
                ImmutableMap.copyOf(Maps.uniqueIndex(this.accounts, Account::getUuid));
        final var account = accounts.get(existing.getAccountUuid());
        if (account == null) {
            Log.d(Config.LOGTAG, "could not find account " + existing.getAccountUuid());
            return null;
        }
        existing.setAccount(account);
        final var loadMessagesFromDb = restoreFromArchive(existing);
        mDatabaseReaderExecutor.execute(
                () ->
                        postProcessConversation(
                                existing,
                                loadMessagesFromDb,
                                existing.getMode() == Conversational.MODE_MULTI,
                                null));
        this.conversations.add(existing);
        if (existing.getMode() == Conversational.MODE_MULTI) {
            account.getXmppConnection()
                    .getManager(BookmarkManager.class)
                    .ensureBookmarkIsAutoJoin(existing);
        }
        updateConversationUi();
        return existing;
    }

    /**
     * Arm-time Feature Guard query for the editors and chat UI. Resolves the
     * conversation's participants (1:1 → the contact; private group → each
     * member's real JID) and force-fetches their device-features, reporting
     * SUPPORTED / NONE / FAILED on the main thread. FAILED when the connection
     * never came up or the conversation/connection is gone.
     */
    public void queryFeatureSupport(
            final String convUuid,
            final String feature,
            final eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryCallback callback) {
        final Conversation c = findConversationByUuid(convUuid);
        if (c == null) {
            callback.onResult(
                    new eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryResult(
                            eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryState
                                    .FAILED,
                            java.util.List.of()));
            return;
        }
        final var connection = c.getAccount().getXmppConnection();
        if (connection == null) {
            callback.onResult(
                    new eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryResult(
                            eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryState
                                    .FAILED,
                            java.util.List.of()));
            return;
        }
        final java.util.List<Jid> participants = new java.util.ArrayList<>();
        if (c.getMode() == Conversation.MODE_SINGLE) {
            participants.add(c.getAddress().asBareJid());
        } else if (c.isPrivateAndNonAnonymous()) {
            for (final var user : c.getMucOptions().getUsers()) {
                final var real = user.getRealJid();
                if (real != null) participants.add(real.asBareJid());
            }
        }
        connection
                .getManager(
                        eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.class)
                .queryFeature(participants, feature, callback);
    }

    /** Display names of the given (bare, real) member JIDs within a private group,
     *  for the editor's "who won't see this" view-once dialog. */
    public java.util.List<String> groupMemberNames(
            final String convUuid, final java.util.List<Jid> bareJids) {
        final java.util.List<String> names = new java.util.ArrayList<>();
        final Conversation c = findConversationByUuid(convUuid);
        if (c == null || bareJids == null || c.getMode() != Conversation.MODE_MULTI) {
            return names;
        }
        final java.util.Set<Jid> set = new java.util.HashSet<>(bareJids);
        for (final var user : c.getMucOptions().getUsers()) {
            final var real = user.getRealJid();
            if (real != null && set.contains(real.asBareJid())) {
                names.add(user.getDisplayName());
            }
        }
        return names;
    }

    private boolean restoreFromArchive(
            final Conversation conversation, final Jid jid, final boolean muc) {
        if (muc) {
            conversation.setMode(Conversation.MODE_MULTI);
            conversation.setContactJid(jid);
        } else {
            conversation.setMode(Conversation.MODE_SINGLE);
            conversation.setContactJid(jid.asBareJid());
        }
        return restoreFromArchive(conversation);
    }

    private boolean restoreFromArchive(final Conversation conversation) {
        conversation.setStatus(Conversation.STATUS_AVAILABLE);
        databaseBackend.updateConversation(conversation);
        return conversation.messagesLoaded.compareAndSet(true, false);
    }

    private void postProcessConversation(
            final Conversation c,
            final boolean loadMessagesFromDb,
            final boolean joinAfterCreate,
            final MessageArchiveManager.Query query) {
        final var singleMode = c.getMode() == Conversational.MODE_SINGLE;
        final var account = c.getAccount();
        if (loadMessagesFromDb) {
            c.addAll(0, databaseBackend.getMessages(c, Config.PAGE_SIZE));
            updateConversationUi();
            c.messagesLoaded.set(true);
        }
        final var connection = account.getXmppConnection();
        final var archiveManager = connection.getManager(MessageArchiveManager.class);
        if (account.getXmppConnection() != null
                && !c.getContact().isBlocked()
                && archiveManager.hasFeature()
                && singleMode) {
            if (query == null) {
                archiveManager.query(c);
            } else {
                if (query.getConversation() == null) {
                    archiveManager.query(c, query.getStart(), query.isCatchup());
                }
            }
        }
        if (joinAfterCreate) {
            joinMuc(c);
        }
    }

    public void archiveConversation(Conversation conversation) {
        archiveConversation(conversation, true);
    }

    public void archiveConversation(
            Conversation conversation, final boolean maySynchronizeWithBookmarks) {
        final var account = conversation.getAccount();
        final var connection = account.getXmppConnection();
        getNotificationService().clear(conversation);
        conversation.setStatus(Conversation.STATUS_ARCHIVED);
        conversation.setNextMessage(null);
        synchronized (this.conversations) {
            connection.getManager(MessageArchiveManager.class).kill(conversation);
            if (conversation.getMode() == Conversation.MODE_MULTI) {
                // TODO always clean up bookmarks no matter if we are currently connected
                // TODO always delete reference to conversation in bookmark
                if (conversation.getAccount().getStatus() == Account.State.ONLINE) {
                    final Bookmark existing = conversation.getBookmark();
                    if (maySynchronizeWithBookmarks && existing != null) {
                        if (conversation.getMucOptions().getError() == MucOptions.Error.DESTROYED) {
                            deleteBookmark(account, existing);
                        } else if (existing.isAutoJoin()) {
                            final var bookmark =
                                    ImmutableBookmark.builder()
                                            .from(existing)
                                            .isAutoJoin(false)
                                            .build();
                            createBookmark(bookmark.getAccount(), bookmark);
                        }
                    }
                }
                connection.getManager(MultiUserChatManager.class).leave(conversation);
            } else {
                if (conversation
                        .getContact()
                        .getOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST)) {
                    stopPresenceUpdatesTo(conversation.getContact());
                }
            }
            updateConversation(conversation);
            this.conversations.remove(conversation);
            updateConversationUi();
        }
    }

    public void stopPresenceUpdatesTo(final Contact contact) {
        Log.d(Config.LOGTAG, "Canceling presence request from " + contact.getAddress().toString());
        contact.resetOption(Contact.Options.PENDING_SUBSCRIPTION_REQUEST);
        contact.getAccount()
                .getXmppConnection()
                .getManager(PresenceManager.class)
                .unsubscribed(contact.getAddress().asBareJid());
    }

    public void createAccount(final Account account) {
        account.setXmppConnection(new XmppConnection(account, this));
        if (account.getKey(Account.KEY_HISTORY_FLOOR) == null) {
            account.setKey(
                    Account.KEY_HISTORY_FLOOR,
                    String.valueOf(System.currentTimeMillis()));
        }
        databaseBackend.createAccount(account);
        if (CallIntegration.hasSystemFeature(this)) {
            CallIntegrationConnectionService.togglePhoneAccountAsync(this, account);
        }
        this.accounts.add(account);
        this.reconnectAccountInBackground(account);
        updateAccountUi();
        Conversations.getInstance(this).resetAccounts();
        toggleForegroundService();
        // Symmetric to the deleteAccount-when-empty stop: if accounts went
        // 0 → 1 and the companion server feature is enabled but currently
        // off, bring it back so the user can pair again. Idempotent if it's
        // already running.
        startCompanionWebSocketServer();
    }

    private void toggleSetProfilePictureActivity(final boolean enabled) {
        try {
            final ComponentName name =
                    new ComponentName(this, ChooseAccountForProfilePictureActivity.class);
            final int targetState =
                    enabled
                            ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            getPackageManager()
                    .setComponentEnabledSetting(name, targetState, PackageManager.DONT_KILL_APP);
        } catch (IllegalStateException e) {
            Log.d(Config.LOGTAG, "unable to toggle profile picture activity");
        }
    }

    public boolean reconfigurePushDistributor() {
        return this.unifiedPushBroker.reconfigurePushDistributor();
    }

    private Optional<UnifiedPushBroker.Transport> renewUnifiedPushEndpoints(
            final UnifiedPushBroker.PushTargetMessenger pushTargetMessenger) {
        return this.unifiedPushBroker.renewUnifiedPushEndpoints(pushTargetMessenger);
    }

    public Optional<UnifiedPushBroker.Transport> renewUnifiedPushEndpoints() {
        return this.unifiedPushBroker.renewUnifiedPushEndpoints(null);
    }

    public UnifiedPushBroker getUnifiedPushBroker() {
        return this.unifiedPushBroker;
    }

    public void createAccountFromKey(final String alias, final OnAccountCreated callback) {
        new Thread(
                        () -> {
                            try {
                                final X509Certificate[] chain =
                                        KeyChain.getCertificateChain(this, alias);
                                final X509Certificate cert =
                                        chain != null && chain.length > 0 ? chain[0] : null;
                                if (cert == null) {
                                    callback.informUser(R.string.unable_to_parse_certificate);
                                    return;
                                }
                                Pair<Jid, String> info = CryptoHelper.extractJidAndName(cert);
                                if (info == null) {
                                    callback.informUser(R.string.certificate_does_not_contain_jid);
                                    return;
                                }
                                if (findAccountByJid(info.first) == null) {
                                    final Account account = new Account(info.first, "");
                                    account.setPrivateKeyAlias(alias);
                                    account.setOption(Account.OPTION_DISABLED, true);
                                    account.setOption(Account.OPTION_FIXED_USERNAME, true);
                                    account.setDisplayName(info.second);
                                    createAccount(account);
                                    callback.onAccountCreated(account);
                                    if (Config.X509_VERIFICATION) {
                                        try {
                                            getMemorizingTrustManager()
                                                    .getNonInteractive(account.getServer())
                                                    .checkClientTrusted(chain, "RSA");
                                        } catch (CertificateException e) {
                                            callback.informUser(
                                                    R.string.certificate_chain_is_not_trusted);
                                        }
                                    }
                                } else {
                                    callback.informUser(R.string.account_already_exists);
                                }
                            } catch (Exception e) {
                                callback.informUser(R.string.unable_to_parse_certificate);
                            }
                        })
                .start();
    }

    public void updateKeyInAccount(final Account account, final String alias) {
        Log.d(Config.LOGTAG, account.getJid().asBareJid() + ": update key in account " + alias);
        try {
            X509Certificate[] chain =
                    KeyChain.getCertificateChain(XmppConnectionService.this, alias);
            Log.d(Config.LOGTAG, account.getJid().asBareJid() + " loaded certificate chain");
            Pair<Jid, String> info = CryptoHelper.extractJidAndName(chain[0]);
            if (info == null) {
                showErrorToastInUi(R.string.certificate_does_not_contain_jid);
                return;
            }
            if (account.getJid().asBareJid().equals(info.first)) {
                account.setPrivateKeyAlias(alias);
                account.setDisplayName(info.second);
                databaseBackend.updateAccount(account);
                if (Config.X509_VERIFICATION) {
                    try {
                        getMemorizingTrustManager()
                                .getNonInteractive()
                                .checkClientTrusted(chain, "RSA");
                    } catch (CertificateException e) {
                        showErrorToastInUi(R.string.certificate_chain_is_not_trusted);
                    }
                    account.getAxolotlService().regenerateKeys(true);
                }
            } else {
                showErrorToastInUi(R.string.jid_does_not_match_certificate);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public boolean updateAccount(final Account account) {
        if (databaseBackend.updateAccount(account)) {
            account.setShowErrorNotification(true);
            // TODO what was the purpose of that? will likely be triggered by reconnect anyway?
            // this.statusListener.onStatusChanged(account);
            databaseBackend.updateAccount(account);
            reconnectAccountInBackground(account);
            updateAccountUi();
            getNotificationService().updateErrorNotification();
            toggleForegroundService();
            Conversations.getInstance(this).resetAccounts();
            mChannelDiscoveryService.cleanCache();
            if (CallIntegration.hasSystemFeature(this)) {
                CallIntegrationConnectionService.togglePhoneAccountAsync(this, account);
            }
            // If the user just disabled the only remaining enabled account
            // we have to take down the companion server too, including the
            // keep-forever sessions: there's no live account to attach
            // them to, so leaving them in the DB would let an old browser
            // tab silently re-pair to nothing on the next launch.
            maybeShutdownCompanionForNoEnabledAccounts();
            // Tell the web to refresh its conversation list — its
            // loadConversations path will detect that the disabled
            // account's conversations are gone and (if the web is
            // currently inside one of them) close the chat / details
            // panel via the existing _confirmedInList kick-out path.
            withAnyCompanionManager(CompanionManager::relayConversationUpdate);
            // Republish so contacts of a just-disabled account drop out
            // (empty list if every account is now disabled).
            getShortcutService().refresh(true);
            return true;
        } else {
            return false;
        }
    }

    /** Shared companion-shutdown trigger used by both deleteAccount and
     *  updateAccount (the disable path). When no account is enabled
     *  anymore we do exactly what flipping the Linked-devices toggle off
     *  does — write the autostart pref off and stop the server — but
     *  with the harder cleanup the no-accounts state warrants: every
     *  session row goes (keep-forever included, since there's nothing to
     *  attach them to), and the serverShutdown broadcast tells paired
     *  browsers to wipe their pairing state instead of waiting for the
     *  server to come back. A Toast surfaces the action on Android. */
    private void maybeShutdownCompanionForNoEnabledAccounts() {
        if (companionServer == null) return;
        for (final Account a : this.accounts) {
            if (a.isEnabled()) return;
        }
        // Pref off so the Linked-devices toggle reflects "off".
        getPreferences().edit().putBoolean("companion_server_autostart", false).apply();
        // Stop the server, broadcast hard-kill, wipe every session row.
        stopCompanionWebSocketServer(/* purgeKeepForever= */ true);
        final boolean noAccountsAtAll = this.accounts.isEmpty();
        final XmppConnectionService self = this;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                android.widget.Toast.makeText(
                                self,
                                noAccountsAtAll
                                        ? "Web companion signed out — no accounts left"
                                        : "Web companion signed out — no enabled accounts",
                                android.widget.Toast.LENGTH_LONG)
                        .show());
    }

    /**
     * Companion teardown for the "last linked device removed" case.
     * Pairing via the cloud relay spins up a relay-only
     * {@link CompanionHttpServer} instance (no LAN listener) purely to
     * host the relay client. When the user unlinks the last session,
     * {@code CompanionManager.revokeSession} drops the row and that
     * session's transport but leaves the instance — and the
     * {@link CompanionHub} executor / relay-client pool — allocated.
     * That husk then makes {@link #maybeShutdownCompanionForNoEnabledAccounts()}
     * believe the companion was live and post a misleading "Web companion
     * signed out" Toast on the next account disable. Tear the husk down
     * here, quietly, the moment it goes idle — no Toast, since the user
     * already saw the session leave the Linked-devices list.
     */
    public void maybeShutdownIdleCompanion() {
        if (companionServer == null) return;
        // A bound LAN listener means the user explicitly wants the
        // server up; an empty session list is normal there (it's just
        // waiting for a browser to connect).
        if (companionServer.isAlive()) return;
        // Any session row left — keep-forever, another account's, or one
        // mid-pairing — means the relay infrastructure still has a job.
        if (databaseBackend.countCompanionSessions() > 0) return;
        // Defer slightly: the revokeSession path that got us here queues
        // a graceful "end" envelope on the hub's send executor (it sleeps
        // ~500ms before closing the WS). Tearing the hub down right now
        // would shutdownNow() that executor and drop the envelope. Let it
        // drain first, then re-check on the main thread — a re-pair in
        // the meantime must abort the teardown.
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (companionServer == null) return;
            if (companionServer.isAlive()) return;
            if (databaseBackend.countCompanionSessions() > 0) return;
            Log.d(Config.LOGTAG,
                    "Companion idle (last session unlinked) — tearing down relay-only instance");
            // No relay sessions remain, so this nulls companionServer and
            // shuts the hub down. purgeKeepForever stays false: there's
            // nothing to purge and this isn't an account-removal.
            stopCompanionWebSocketServer();
        }, 1500L);
    }

    public ListenableFuture<Void> updateAccountPasswordOnServer(
            final Account account, final String newPassword) {
        final var connection = account.getXmppConnection();
        return connection.getManager(RegistrationManager.class).setPassword(newPassword);
    }

    public void deleteAccount(final Account account) {
        final boolean connected = account.getStatus() == Account.State.ONLINE;
        synchronized (this.conversations) {
            if (connected) {
                account.getAxolotlService().deleteOmemoIdentity();
            }
            for (final Conversation conversation : conversations) {
                if (conversation.getAccount() == account) {
                    if (conversation.getMode() == Conversation.MODE_MULTI) {
                        if (connected) {
                            account.getXmppConnection()
                                    .getManager(MultiUserChatManager.class)
                                    .unavailable(conversation);
                        }
                    }
                    conversations.remove(conversation);
                    mNotificationService.clear(conversation);
                }
            }
            XmppConnection.RECONNNECTION_EXECUTOR.execute(
                    () -> {
                        if (connected) {
                            logout(account);
                        } else {
                            account.getXmppConnection().disconnectHard();
                        }
                    });
            mDatabaseWriterExecutor.execute(
                    () -> {
                        if (databaseBackend.deleteAccount(account)) {
                            Log.d(Config.LOGTAG, "deleted account from database");
                        }
                    });
            // Purge per-account story preferences (audience, story type, OMEMO
            // choice, "don't ask again" trust skips) so re-adding this account
            // later starts with a clean slate instead of inheriting the prior
            // incarnation's selections.
            final String accountJid = account.getJid().asBareJid().toString();
            eu.siacs.conversations.ui.StoryShareActivity.clearAccountData(this, accountJid);
            eu.siacs.conversations.ui.StoryTrustActivity.clearAccountData(this, accountJid);
            this.accounts.remove(account);
            if (CallIntegration.hasSystemFeature(this)) {
                CallIntegrationConnectionService.unregisterPhoneAccount(this, account);
            }
            updateAccountUi();
            mNotificationService.updateErrorNotification();
            Conversations.getInstance(this).resetAccounts();
            toggleForegroundService();
            // Web companion sustains itself off enabled accounts. If the
            // account just removed leaves no enabled account behind, tear
            // down the companion server, drop every session row (including
            // keep-forever — orphaned anyway), and surface a Toast.
            maybeShutdownCompanionForNoEnabledAccounts();
            // Republish so contacts of the just-deleted account drop out.
            getShortcutService().refresh(true);
        }
    }

    public void setOnConversationListChangedListener(OnConversationUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnConversationUpdates.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as ConversationListChangedListener");
            }
            this.mNotificationService.setIsInForeground(!this.mOnConversationUpdates.isEmpty());
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnConversationListChangedListener(OnConversationUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnConversationUpdates.remove(listener);
            this.mNotificationService.setIsInForeground(!this.mOnConversationUpdates.isEmpty());
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnShowErrorToastListener(OnShowErrorToast listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnShowErrorToasts.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnShowErrorToastListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnShowErrorToastListener(OnShowErrorToast onShowErrorToast) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnShowErrorToasts.remove(onShowErrorToast);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnAccountListChangedListener(OnAccountUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnAccountUpdates.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnAccountListChangedtListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnAccountListChangedListener(OnAccountUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnAccountUpdates.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnCaptchaRequestedListener(OnCaptchaRequested listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnCaptchaRequested.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnCaptchaRequestListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnCaptchaRequestedListener(OnCaptchaRequested listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnCaptchaRequested.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnRosterUpdateListener(final OnRosterUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnRosterUpdates.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnRosterUpdateListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnRosterUpdateListener(final OnRosterUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnRosterUpdates.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnUpdateBlocklistListener(final OnUpdateBlocklist listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnUpdateBlocklist.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnUpdateBlocklistListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnUpdateBlocklistListener(final OnUpdateBlocklist listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnUpdateBlocklist.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnKeyStatusUpdatedListener(final OnKeyStatusUpdated listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnKeyStatusUpdated.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnKeyStatusUpdateListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnNewKeysAvailableListener(final OnKeyStatusUpdated listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnKeyStatusUpdated.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnRtpConnectionUpdateListener(final OnJingleRtpConnectionUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.onJingleRtpConnectionUpdate.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnJingleRtpConnectionUpdate");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeRtpConnectionUpdateListener(final OnJingleRtpConnectionUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.onJingleRtpConnectionUpdate.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public void setOnMucRosterUpdateListener(OnMucRosterUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            remainingListeners = checkListeners();
            if (!this.mOnMucRosterUpdate.add(listener)) {
                Log.w(
                        Config.LOGTAG,
                        listener.getClass().getName()
                                + " is already registered as OnMucRosterListener");
            }
        }
        if (remainingListeners) {
            switchToForeground();
        }
    }

    public void removeOnMucRosterUpdateListener(final OnMucRosterUpdate listener) {
        final boolean remainingListeners;
        synchronized (LISTENER_LOCK) {
            this.mOnMucRosterUpdate.remove(listener);
            remainingListeners = checkListeners();
        }
        if (remainingListeners) {
            switchToBackground();
        }
    }

    public boolean checkListeners() {
        return (this.mOnAccountUpdates.isEmpty()
                && this.mOnConversationUpdates.isEmpty()
                && this.mOnRosterUpdates.isEmpty()
                && this.mOnCaptchaRequested.isEmpty()
                && this.mOnMucRosterUpdate.isEmpty()
                && this.mOnUpdateBlocklist.isEmpty()
                && this.mOnShowErrorToasts.isEmpty()
                && this.onJingleRtpConnectionUpdate.isEmpty()
                && this.mOnKeyStatusUpdated.isEmpty());
    }

    private void switchToForeground() {
        toggleSoftDisabled(false);
        final boolean broadcastLastActivity = appSettings.isBroadcastLastActivity();
        for (final var account : getAccounts()) {
            final XmppConnection connection = account.getXmppConnection();
            connection.getManager(MultiUserChatManager.class).resetChatStates();
            connection.getManager(ChatStateManager.class).resetChatStates();
            if (account.getStatus() != Account.State.ONLINE) {
                continue;
            }
            connection.getManager(ActivityManager.class).reset();
            final var csiManager = connection.getManager(ClientStateIndicationManager.class);
            if (csiManager.hasFeature()) {
                csiManager.indicateActive();
            }
            if (broadcastLastActivity) {
                // send new presence but don't include idle because we are not
                connection.getManager(PresenceManager.class).available(false);
            }
        }
        Log.d(Config.LOGTAG, "app switched into foreground");
    }

    private void switchToBackground() {
        // If web companion is connected, keep XMPP active so PubSub notifications
        // (stories, presence, etc.) are delivered in real-time
        final boolean companionActive = companionServer != null && companionServer.hasConnectedSessions();
        // If any web tab is visible, the user IS active even though the phone
        // backgrounded — skip the idle stamp so contacts still see us as
        // online (no XEP-0319 <idle/>). Mirrors how phone-foreground works.
        final boolean webActive = hasActiveCompanionSession();
        final boolean broadcastLastActivity = appSettings.isBroadcastLastActivity();
        if (broadcastLastActivity && !webActive) {
            mLastActivity = System.currentTimeMillis();
            final SharedPreferences.Editor editor = getPreferences().edit();
            editor.putLong(SETTING_LAST_ACTIVITY_TS, mLastActivity);
            editor.apply();
        }
        for (final var account : getAccounts()) {
            if (account.getStatus() != Account.State.ONLINE) {
                continue;
            }
            final var connection = account.getXmppConnection();
            if (broadcastLastActivity && !webActive) {
                connection.getManager(PresenceManager.class).available(true);
            }
            if (!companionActive) {
                final var csiManager = connection.getManager(ClientStateIndicationManager.class);
                if (csiManager.hasFeature()) {
                    csiManager.indicateInactive();
                }
            }
        }
        this.mNotificationService.setIsInForeground(false);
        Log.d(Config.LOGTAG, "app switched into background"
                + (companionActive ? " (companion active, CSI stays active)" : "")
                + (webActive ? " (web tab visible, presence stays online)" : ""));
    }

    // ===== Companion activity (web tab visibility) =====
    //
    // The web companion reports document.visibilityState transitions via the
    // "companionActivity" message. We use that as a second foreground signal:
    // when at least one tab is visible, the user is "active" even if the phone
    // is in background — so we keep broadcasting presence without the
    // XEP-0319 <idle/> extension.

    private final Set<String> activeCompanionSessions = ConcurrentHashMap.newKeySet();

    public boolean hasActiveCompanionSession() {
        return !activeCompanionSessions.isEmpty();
    }

    /**
     * Called from {@link eu.siacs.conversations.xmpp.manager.CompanionManager}
     * when a web session reports a visibility change, or when it disconnects.
     * Fires a presence refresh only when the aggregate "any web tab visible"
     * flag flips, never on every individual report.
     */
    public synchronized void setCompanionSessionActive(final String sessionId, final boolean active) {
        if (sessionId == null) return;
        final boolean wasAggregateActive = !activeCompanionSessions.isEmpty();
        if (active) {
            activeCompanionSessions.add(sessionId);
        } else {
            activeCompanionSessions.remove(sessionId);
        }
        final boolean isAggregateActive = !activeCompanionSessions.isEmpty();
        if (wasAggregateActive == isAggregateActive) return;
        onCompanionActivityFlipped(isAggregateActive);
    }

    private void onCompanionActivityFlipped(final boolean nowActive) {
        // Phone owns the state when it's in the foreground — UI lifecycle
        // already drives switchToForeground/Background. Only intervene when
        // we'd otherwise be advertising idle.
        if (!checkListeners()) return;
        if (!appSettings.isBroadcastLastActivity()) return;
        if (nowActive) {
            // First active tab: drop the <idle/> extension by re-sending
            // presence with withIdle=false.
            for (final var account : getAccounts()) {
                if (account.getStatus() != Account.State.ONLINE) continue;
                account.getXmppConnection().getManager(PresenceManager.class).available(false);
            }
            Log.d(Config.LOGTAG, "web companion became active — clearing <idle/>");
        } else {
            // Last active tab gone: stamp lastActivity and re-add <idle/>.
            mLastActivity = System.currentTimeMillis();
            final SharedPreferences.Editor editor = getPreferences().edit();
            editor.putLong(SETTING_LAST_ACTIVITY_TS, mLastActivity);
            editor.apply();
            for (final var account : getAccounts()) {
                if (account.getStatus() != Account.State.ONLINE) continue;
                account.getXmppConnection().getManager(PresenceManager.class).available(true);
            }
            Log.d(Config.LOGTAG, "web companion went inactive — re-stamping <idle/>");
        }
    }

    public void connectMultiModeConversations(Account account) {
        List<Conversation> conversations = getConversations();
        for (Conversation conversation : conversations) {
            if (conversation.getMode() == Conversation.MODE_MULTI
                    && conversation.getAccount() == account) {
                joinMuc(conversation);
            }
        }
    }

    public void joinMuc(final Conversation conversation) {
        final var account = conversation.getAccount();
        account.getXmppConnection().getManager(MultiUserChatManager.class).join(conversation);
    }

    public void providePasswordForMuc(final Conversation conversation, final String password) {
        final var account = conversation.getAccount();
        account.getXmppConnection()
                .getManager(MultiUserChatManager.class)
                .setPassword(conversation, password);
    }

    public void deleteAvatar(final Account account) {
        final var connection = account.getXmppConnection();

        final var vCardPhotoDeletionFuture =
                connection.getManager(VCardManager.class).deletePhoto();
        final var pepDeletionFuture = connection.getManager(AvatarManager.class).delete();

        final var deletionFuture = Futures.allAsList(vCardPhotoDeletionFuture, pepDeletionFuture);

        Futures.addCallback(
                deletionFuture,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(List<Void> result) {
                        Log.d(
                                Config.LOGTAG,
                                account.getJid().asBareJid() + ": deleted avatar from server");
                        account.setAvatar(null);
                        databaseBackend.updateAccount(account);
                        getAvatarService().clear(account);
                        updateAccountUi();
                    }

                    @Override
                    public void onFailure(Throwable t) {
                        Log.d(
                                Config.LOGTAG,
                                account.getJid().asBareJid() + ": could not delete avatar",
                                t);
                    }
                },
                MoreExecutors.directExecutor());
    }

    public void deletePepNode(final Account account, final String node) {
        final var future = account.getXmppConnection().getManager(PepManager.class).delete(node);
        Futures.addCallback(
                future,
                new FutureCallback<Void>() {
                    @Override
                    public void onSuccess(Void result) {
                        Log.d(
                                Config.LOGTAG,
                                account.getJid().asBareJid()
                                        + ": successfully deleted pep node "
                                        + node);
                    }

                    @Override
                    public void onFailure(@NonNull Throwable t) {
                        Log.d(
                                Config.LOGTAG,
                                account.getJid().asBareJid() + ": failed to delete node " + node,
                                t);
                    }
                },
                MoreExecutors.directExecutor());
    }

    private boolean hasEnabledAccounts() {
        if (this.accounts == null) {
            return false;
        }
        for (final Account account : this.accounts) {
            if (account.isConnectionEnabled()) {
                return true;
            }
        }
        return false;
    }

    public void getAttachments(
            final Conversation conversation, int limit, final OnMediaLoaded onMediaLoaded) {
        getAttachments(
                conversation.getAccount(),
                conversation.getAddress().asBareJid(),
                limit,
                onMediaLoaded);
    }

    public void getAttachments(
            final Account account,
            final Jid jid,
            final int limit,
            final OnMediaLoaded onMediaLoaded) {
        getAttachments(account.getUuid(), jid.asBareJid(), limit, onMediaLoaded);
    }

    public void getAttachments(
            final String account,
            final Jid jid,
            final int limit,
            final OnMediaLoaded onMediaLoaded) {
        new Thread(
                        () ->
                                onMediaLoaded.onMediaLoaded(
                                        fileBackend.convertToAttachments(
                                                databaseBackend.getRelativeFilePaths(
                                                        account, jid, limit))))
                .start();
    }

    public void persistSelfNick(final MucOptions.User self, final boolean modified) {
        final Conversation conversation = self.getConversation();
        final Account account = conversation.getAccount();
        final Jid full = self.getFullJid();
        if (!full.equals(conversation.getAddress())) {
            Log.d(Config.LOGTAG, account.getJid().asBareJid() + ": persisting full jid " + full);
            conversation.setContactJid(full);
            databaseBackend.updateConversation(conversation);
        }

        final Bookmark existing = conversation.getBookmark();
        if (existing == null || !modified) {
            return;
        }
        final var nick = full.getResource();
        final String defaultNick = MucOptions.defaultNick(account);
        if (nick.equals(defaultNick) || nick.equals(existing.getNick())) {
            return;
        }

        // TODO should we just call Bookmark.nickOfAddress and use that; meaning we would remove a
        // bookmark if it is there

        Log.d(
                Config.LOGTAG,
                account.getJid().asBareJid()
                        + ": persist nick '"
                        + full.getResource()
                        + "' into bookmark for "
                        + conversation.getAddress().asBareJid());
        final var bookmark = ImmutableBookmark.builder().from(existing).nick(nick).build();
        createBookmark(bookmark.getAccount(), bookmark);
    }

    public void checkMucRequiresRename() {
        synchronized (this.conversations) {
            for (final Conversation conversation : this.conversations) {
                if (conversation.getMode() == Conversational.MODE_MULTI) {
                    final var account = conversation.getAccount();
                    account.getXmppConnection()
                            .getManager(MultiUserChatManager.class)
                            .checkMucRequiresRename(conversation);
                }
            }
        }
    }

    public ListenableFuture<Conversation> createAdhocConference(
            final Account account, final String name, final Collection<Jid> addresses) {
        final var manager = account.getXmppConnection().getManager(MultiUserChatManager.class);
        return manager.createPrivateGroupChat(name, addresses);
    }

    public void pushNodeConfiguration(
            Account account,
            final String node,
            final Bundle options,
            final OnConfigurationPushed callback) {
        pushNodeConfiguration(account, account.getJid().asBareJid(), node, options, callback);
    }

    public void pushNodeConfiguration(
            Account account,
            final Jid jid,
            final String node,
            final Bundle options,
            final OnConfigurationPushed callback) {
        Log.d(Config.LOGTAG, "pushing node configuration");
        sendIqPacket(
                account,
                mIqGenerator.requestPubsubConfiguration(jid, node),
                responseToRequest -> {
                    if (responseToRequest.getType() == Iq.Type.RESULT) {
                        Element pubsub =
                                responseToRequest.findChild(
                                        "pubsub", "http://jabber.org/protocol/pubsub#owner");
                        Element configuration =
                                pubsub == null ? null : pubsub.findChild("configure");
                        Element x =
                                configuration == null
                                        ? null
                                        : configuration.findChild("x", Namespace.DATA);
                        if (x != null) {
                            final Data data = Data.parse(x);
                            data.submit(options);
                            sendIqPacket(
                                    account,
                                    mIqGenerator.publishPubsubConfiguration(jid, node, data),
                                    responseToPublish -> {
                                        if (responseToPublish.getType() == Iq.Type.RESULT
                                                && callback != null) {
                                            Log.d(
                                                    Config.LOGTAG,
                                                    account.getJid().asBareJid()
                                                            + ": successfully changed node"
                                                            + " configuration for node "
                                                            + node);
                                            callback.onPushSucceeded();
                                        } else if (responseToPublish.getType() == Iq.Type.ERROR
                                                && callback != null) {
                                            callback.onPushFailed();
                                        }
                                    });
                        } else if (callback != null) {
                            callback.onPushFailed();
                        }
                    } else if (responseToRequest.getType() == Iq.Type.ERROR && callback != null) {
                        callback.onPushFailed();
                    }
                });
    }

    public void pushSubjectToConference(final Conversation conference, final String subject) {
        final var account = conference.getAccount();
        account.getXmppConnection()
                .getManager(MultiUserChatManager.class)
                .setSubject(conference, subject);
    }

    public ListenableFuture<Void> destroyRoom(final Conversation conversation) {
        final var account = conversation.getAccount();
        final var future = account.getXmppConnection()
                .getManager(MultiUserChatManager.class)
                .destroy(conversation.getAddress().asBareJid());
        // Also drop the bookmark on success. Without this, the bookmark
        // (server-persisted via PubSub) survives a reinstall and the room
        // reappears on next bookmark fetch. archiveConversation already
        // deletes the bookmark when MucOptions.Error == DESTROYED, but the
        // user usually taps "Leave" before the server's destroy notification
        // sets that error — so we delete here, atomic with the destroy.
        return Futures.transform(
                future,
                result -> {
                    final Bookmark bookmark = conversation.getBookmark();
                    if (bookmark != null) {
                        deleteBookmark(account, bookmark);
                    }
                    return null;
                },
                MoreExecutors.directExecutor());
    }

    private void logout(final Account account) {
        Log.d(Config.LOGTAG, account.getJid().asBareJid() + ": logging out");
        final var connection = account.getXmppConnection();
        final var conversations = getConversations();
        for (final var conversation : conversations) {
            if (conversation.getAccount() == account) {
                if (conversation.getMode() == Conversation.MODE_MULTI) {
                    connection.getManager(MultiUserChatManager.class).unavailable(conversation);
                }
            }
        }
        connection.getManager(PresenceManager.class).unavailable();
        connection.disconnectSoft();
        connection.getManager(PresenceManager.class).clear();
        connection.resetEverything();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    public void retractMessage(final Message message) {
        final Conversation conversation = (Conversation) message.getConversation();
        final Account account = conversation.getAccount();
        final im.conversations.android.xmpp.model.stanza.Message packet =
                mMessageGenerator.generateRetraction(message);
        sendMessagePacket(account, packet);
        final Transferable transferable = message.getTransferable();
        if (transferable != null) {
            transferable.cancel();
        }
        if (message.isFileOrImage()) {
            getFileBackend().deleteFile(message);
            evictPreview(message.getUuid());
        }
        message.setBody(getString(R.string.message_retracted));
        message.setType(Message.TYPE_TEXT);
        message.setDeleted(true);
        message.setOob(false);
        message.setRelativeFilePath(null);
        message.resetFileParams();
        message.setReactions(java.util.Collections.emptyList());
        updateMessage(message, true);
        updateConversationUi();
    }

    /** Stable id for the view-once ledger — the sender's id, identical on all of
     *  the viewer's devices (origin/remote id), falling back to the local uuid. */
    public static String stableViewOnceId(final Message message) {
        final String remote = message.getRemoteMsgId();
        if (remote != null && !remote.isEmpty()) {
            return remote;
        }
        final String server = message.getServerMsgId();
        if (server != null && !server.isEmpty()) {
            return server;
        }
        return message.getUuid();
    }

    /** Returns true if this view-once media has already been opened by this JID
     *  (per the cross-device ledger), so the bubble should read as spent. */
    public boolean isViewOnceConsumed(final Message message) {
        if (!message.isViewOnce()) return false;
        final var connection = message.getConversation().getAccount().getXmppConnection();
        if (connection == null) return false;
        return connection
                .getManager(eu.siacs.conversations.xmpp.manager.MediaViewsManager.class)
                .isConsumed(stableViewOnceId(message));
    }

    public interface ViewOnceConsumedCallback {
        void onResult(boolean consumed);
    }

    /** Authoritative gate to run BEFORE opening a received view-once media: when
     *  online, freshly verifies (single-item ledger lookup) that a sibling device
     *  didn't already consume it during a sync gap. If it had, the local bytes
     *  are wiped (tombstone) before the callback. Offline → falls back to the
     *  cached {@link #isViewOnceConsumed}. The callback may fire off the main
     *  thread; UI callers must marshal. */
    public void checkViewOnceConsumedFresh(
            final Message message, final ViewOnceConsumedCallback callback) {
        if (message == null || !message.isViewOnce()) {
            callback.onResult(false);
            return;
        }
        // Our OWN sent copy is never consumed (the consume ledger belongs to the
        // recipient's account, and consumeViewOnceMedia no-ops for a non-RECEIVED
        // message). Opening it must never be gated on a "viewed elsewhere?" PEP
        // lookup — skip the fetch entirely and open it directly.
        if (message.getStatus() != Message.STATUS_RECEIVED) {
            callback.onResult(false);
            return;
        }
        final var account = message.getConversation().getAccount();
        final var connection = account.getXmppConnection();
        if (connection == null || !account.isOnlineAndConnected()) {
            callback.onResult(isViewOnceConsumed(message));
            return;
        }
        final String stableId = stableViewOnceId(message);
        connection
                .getManager(eu.siacs.conversations.xmpp.manager.MediaViewsManager.class)
                .checkConsumedFresh(
                        stableId,
                        consumed -> {
                            if (consumed) {
                                // Discovered it was spent elsewhere — clean the
                                // local copy so the bubble becomes a tombstone.
                                wipeReceivedViewOnceById(stableId);
                            }
                            callback.onResult(consumed);
                        });
    }

    /** Burn the single view of a received view-once media: record it in the
     *  per-JID ledger (so all the viewer's devices show it spent), then wipe the
     *  local bytes and turn the bubble into a spent tombstone by reusing the
     *  ephemeral expiry sweep. Own (sent) media is never consumed. */
    public void consumeViewOnceMedia(final Message message) {
        if (message == null
                || !message.isViewOnce()
                || message.getStatus() != Message.STATUS_RECEIVED) {
            return;
        }
        final var connection = message.getConversation().getAccount().getXmppConnection();
        if (connection != null) {
            connection
                    .getManager(eu.siacs.conversations.xmpp.manager.MediaViewsManager.class)
                    .consume(stableViewOnceId(message), message.getCounterpart());
        }
        wipeViewOnceLocal(message);
    }

    /** Wipe a received view-once media's local bytes and turn the bubble into a
     *  spent tombstone, WITHOUT re-publishing to the ledger. Used both after a
     *  local view (in {@link #consumeViewOnceMedia}) and when a sibling device
     *  reports the media consumed (see {@link #wipeReceivedViewOnceById}). */
    private void wipeViewOnceLocal(final Message message) {
        // Dedicated wipe (NOT the generic ephemeral sweep, which is too lossy
        // here): delete the bytes but KEEP the local file-path string so the
        // tombstone still resolves Photo vs Video from its extension, and KEEP
        // the OMEMO encryption so the bubble doesn't get flagged as cleartext.
        // Clearing the body drops the aesgcm:// URL (and its decryption key),
        // which is what actually makes the media unrecoverable.
        try {
            final eu.siacs.conversations.entities.DownloadableFile file =
                    fileBackend.getFile(message);
            if (file != null && file.exists() && file.delete()) {
                fileBackend.updateMediaScanner(file);
            }
        } catch (final Exception ignored) {
        }
        message.setBody("");
        message.setExpireAt(0);
        message.setDeleted(true);
        message.resetFileParams();
        databaseBackend.updateMessage(message, true);
        updateConversationUi();
        relayMessageUpdateToCompanion(message);
    }

    /** A sibling device recorded {@code stableId} as viewed in the MEDIA_VIEWS
     *  ledger — wipe this device's local copy too (it may have auto-downloaded
     *  the bytes but never opened them). Searches loaded conversations by the
     *  stable id's three possible forms (origin/remote id, server id, uuid). */
    public void wipeReceivedViewOnceById(final String stableId) {
        if (stableId == null) {
            return;
        }
        // 1) Loaded conversations: wipe the in-memory Message too so an open
        //    chat flips to the spent tombstone instantly (and relays to web).
        for (final Conversation conversation : getConversations()) {
            Message match = conversation.findMessageWithUuidOrRemoteId(stableId);
            if (match == null) {
                match = conversation.findMessageWithServerMsgId(stableId);
            }
            if (match != null
                    && match.isViewOnce()
                    && match.getStatus() == Message.STATUS_RECEIVED
                    && !match.isDeleted()
                    && stableId.equals(stableViewOnceId(match))) {
                wipeViewOnceLocal(match);
            }
        }
        // 2) Not-yet-loaded conversations: tombstone the rows directly in the
        //    DB and delete their bytes. The in-memory pass above already set
        //    its matches to deleted=1, so this only touches the rest.
        for (final String path : databaseBackend.wipeReceivedViewOnceByStableId(stableId)) {
            try {
                final java.io.File file = fileBackend.getFileForPath(path);
                if (file != null && file.exists() && file.delete()) {
                    fileBackend.updateMediaScanner(file);
                }
            } catch (final Exception ignored) {
            }
        }
    }

    public void updateMessage(Message message) {
        updateMessage(message, true);
    }

    public void updateMessage(Message message, boolean includeBody) {
        databaseBackend.updateMessage(message, includeBody);
        updateConversationUi();
        relayMessageUpdateToCompanion(message);
    }

    public void relayMessageUpdateToCompanion(final Message message) {
        if (companionServer == null) return;
        final var account = message.getConversation().getAccount();
        final var connection = account.getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayMessageUpdate(message);
        } catch (final Exception ignored) {}
    }

    /**
     * Push a NEWLY-created message to the companion via the realtime ADD push, so it
     * renders in place. Used for messages written outside the normal receive/send
     * paths — notably RTP_SESSION call logs (JingleRtpConnection / JingleManager),
     * which previously reached the web only via the debounced conversationUpdate,
     * forcing the open chat to teardown+refetch to discover them (the call-log
     * "flicker"). Dispatches by status: received -> relayIncomingMessage, else
     * relayOwnMessage. NOT relayMessageUpdate — that is a mutation frame that
     * no-ops on a uuid the web has never seen (so it can never ADD a bubble).
     */
    public void relayNewMessageToCompanion(final Message message) {
        if (companionServer == null || message == null) return;
        final var account = message.getConversation().getAccount();
        final var connection = account.getXmppConnection();
        if (connection == null) return;
        try {
            final CompanionManager cm = connection.getManager(CompanionManager.class);
            if (message.getStatus() == Message.STATUS_RECEIVED) cm.relayIncomingMessage(message);
            else cm.relayOwnMessage(message);
        } catch (final Exception ignored) {}
    }

    public void createMessageAsync(final Message message) {
        mDatabaseWriterExecutor.execute(() -> databaseBackend.createMessage(message));
    }

    public void updateMessage(Message message, String uuid) {
        if (!databaseBackend.updateMessage(message, uuid)) {
            Log.e(Config.LOGTAG, "error updated message in DB after edit");
        }
        updateConversationUi();
        if (companionServer != null) {
            final long floor = getEffectiveHistoryFloor(message.getConversation().getAccount());
            if (Message.isHiddenByHistoryFloor(message, floor, isHideHistoryEnabled())) return;
            try {
                final org.json.JSONObject json = new org.json.JSONObject();
                json.put("type", "messageUpdate");
                json.put("uuid", uuid);
                json.put("newUuid", message.getUuid());
                json.put("conversation", message.getConversation().getUuid());
                json.put("body", message.getBody());
                json.put("edited", true);
                companionServer.broadcastToAllSessions(json, databaseBackend);
            } catch (final Exception ignored) {}
        }
    }

    public void createContact(final Contact contact) {
        createContact(contact, null);
    }

    public void createContact(final Contact contact, final String preAuth) {
        contact.setOption(Contact.Options.PREEMPTIVE_GRANT);
        contact.setOption(Contact.Options.ASKING);
        final var connection = contact.getAccount().getXmppConnection();
        connection.getManager(RosterManager.class).addRosterItem(contact, preAuth);
    }

    public void deleteContactOnServer(final Contact contact) {
        final var connection = contact.getAccount().getXmppConnection();
        connection.getManager(RosterManager.class).deleteRosterItem(contact);
    }

    public void publishMucAvatar(
            final Conversation conversation, final Uri image, final OnAvatarPublication callback) {
        final var connection = conversation.getAccount().getXmppConnection();
        final var future =
                connection
                        .getManager(AvatarManager.class)
                        .publishVCard(conversation.getAddress().asBareJid(), image);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(Void result) {
                        callback.onAvatarPublicationSucceeded();
                    }

                    @Override
                    public void onFailure(@NonNull Throwable t) {
                        Log.d(Config.LOGTAG, "could not publish MUC avatar", t);
                        callback.onAvatarPublicationFailed(
                                R.string.error_publish_avatar_server_reject);
                    }
                },
                MoreExecutors.directExecutor());
    }

    public void publishAvatar(
            final Account account,
            final Uri image,
            final boolean open,
            final OnAvatarPublication callback) {

        final var connection = account.getXmppConnection();
        final var publicationFuture =
                connection.getManager(AvatarManager.class).uploadAndPublish(image, open);

        Futures.addCallback(
                publicationFuture,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Void result) {
                        Log.d(Config.LOGTAG, "published avatar");
                        callback.onAvatarPublicationSucceeded();
                    }

                    @Override
                    public void onFailure(@NonNull final Throwable t) {
                        Log.d(Config.LOGTAG, "avatar upload failed", t);
                        // TODO actually figure out what went wrong
                        callback.onAvatarPublicationFailed(
                                R.string.error_publish_avatar_server_reject);
                    }
                },
                MoreExecutors.directExecutor());
    }

    public ListenableFuture<Void> checkForAvatar(final Account account) {
        final var connection = account.getXmppConnection();
        return connection
                .getManager(AvatarManager.class)
                .fetchAndStore(account.getJid().asBareJid());
    }

    public void notifyAccountAvatarHasChanged(final Account account) {
        final XmppConnection connection = account.getXmppConnection();
        // this was bookmark conversion for a bit which doesn't make sense
        if (connection.getManager(AvatarManager.class).hasPepToVCardConversion()) {
            Log.d(
                    Config.LOGTAG,
                    account.getJid().asBareJid()
                            + ": avatar changed. resending presence to online group chats");
            for (Conversation conversation : conversations) {
                if (conversation.getAccount() == account
                        && conversation.getMode() == Conversational.MODE_MULTI) {
                    connection.getManager(MultiUserChatManager.class).resendPresence(conversation);
                }
            }
        }
    }

    public void updateConversation(final Conversation conversation) {
        mDatabaseWriterExecutor.execute(() -> databaseBackend.updateConversation(conversation));
    }

    public void reconnectAccount(final Account account, final boolean interactive) {
        synchronized (account) {
            final var connection = account.getXmppConnection();
            if (account.isConnectionEnabled()) {
                final var thread = new Thread(connection);
                connection.setInteractive(interactive);
                connection.prepareNewConnection();
                connection.interrupt();
                thread.start();
                scheduleWakeUpCall(Config.CONNECT_DISCO_TIMEOUT, account.getUuid().hashCode());
            } else {
                if (account.getTrueStatus().isError()) {
                    connection.disconnectHard();
                    connection.getManager(PresenceManager.class).clear();
                    connection.resetEverything();
                } else {
                    logout(account);
                }
                final AxolotlService axolotlService = account.getAxolotlService();
                if (axolotlService != null) {
                    axolotlService.resetBrokenness();
                }
            }
        }
    }

    public void reconnectAccountInBackground(final Account account) {
        XmppConnection.RECONNNECTION_EXECUTOR.execute(() -> reconnectAccount(account, true));
    }

    public void invite(final Conversation conversation, final Jid contact) {
        final var account = conversation.getAccount();
        account.getXmppConnection()
                .getManager(MultiUserChatManager.class)
                .invite(conversation, contact);
    }

    public void directInvite(Conversation conversation, Jid jid) {
        final var account = conversation.getAccount();
        account.getXmppConnection()
                .getManager(MultiUserChatManager.class)
                .directInvite(conversation, jid);
    }

    public void resetSendingToWaiting(Account account) {
        for (Conversation conversation : getConversations()) {
            if (conversation.getAccount() == account) {
                conversation.findUnsentTextMessages(
                        message -> markMessage(message, Message.STATUS_WAITING));
            }
        }
    }

    public Message markMessage(
            final Account account, final Jid recipient, final String uuid, final int status) {
        return markMessage(account, recipient, uuid, status, null);
    }

    public Message markMessage(
            final Account account,
            final Jid recipient,
            final String uuid,
            final int status,
            String errorMessage) {
        if (uuid == null) {
            return null;
        }
        for (Conversation conversation : getConversations()) {
            if (conversation.getAddress().asBareJid().equals(recipient)
                    && conversation.getAccount() == account) {
                final Message message = conversation.findSentMessageWithUuidOrRemoteId(uuid);
                if (message != null) {
                    markMessage(message, status, errorMessage);
                }
                return message;
            }
        }
        return null;
    }

    public boolean markMessage(
            final Conversation conversation,
            final String uuid,
            final int status,
            final String serverMessageId) {
        return markMessage(conversation, uuid, status, serverMessageId, null);
    }

    public boolean markMessage(
            final Conversation conversation,
            final String uuid,
            final int status,
            final String serverMessageId,
            final LocalizedContent body) {
        if (uuid == null) {
            return false;
        } else {
            final Message message = conversation.findSentMessageWithUuid(uuid);
            if (message != null) {
                if (message.getServerMsgId() == null) {
                    message.setServerMsgId(serverMessageId);
                }
                if (message.getEncryption() == Message.ENCRYPTION_NONE
                        && message.isTypeText()
                        && isBodyModified(message, body)) {
                    message.setBody(body.content);
                    if (body.count > 1) {
                        message.setBodyLanguage(body.language);
                    }
                    markMessage(message, status, null, true);
                } else {
                    markMessage(message, status);
                }
                return true;
            } else {
                return false;
            }
        }
    }

    private static boolean isBodyModified(final Message message, final LocalizedContent body) {
        if (body == null || body.content == null) {
            return false;
        }
        return !body.content.equals(message.getBody());
    }

    public void markMessage(Message message, int status) {
        markMessage(message, status, null);
    }

    public void markMessage(final Message message, final int status, final String errorMessage) {
        markMessage(message, status, errorMessage, false);
    }

    public void markMessage(
            final Message message,
            final int status,
            final String errorMessage,
            final boolean includeBody) {
        final int oldStatus = message.getStatus();
        if (status == Message.STATUS_SEND_FAILED
                && (oldStatus == Message.STATUS_SEND_RECEIVED
                        || oldStatus == Message.STATUS_SEND_DISPLAYED)) {
            return;
        }
        if (status == Message.STATUS_SEND_RECEIVED && oldStatus == Message.STATUS_SEND_DISPLAYED) {
            return;
        }
        message.setErrorMessage(errorMessage);
        message.setStatus(status);
        databaseBackend.updateMessage(message, includeBody);
        updateConversationUi();
        if (oldStatus != status && status == Message.STATUS_SEND) {
            // Only play send sound if the conversation is currently open on this device
            final var openConv = mNotificationService.getOpenConversation();
            if (openConv != null && openConv.getUuid().equals(message.getConversation().getUuid())) {
                eu.siacs.conversations.ui.util.InChatSounds.getInstance(this).playSendSound();
            }
        }
        if (oldStatus != status && status == Message.STATUS_SEND_FAILED) {
            mNotificationService.pushFailedDelivery(message);
        }
        if (oldStatus != status) {
            relayMessageStatusToCompanion(message);
        }
    }

    private void relayMessageStatusToCompanion(final Message message) {
        if (companionServer == null) return;
        final Account account = message.getConversation().getAccount();
        final var connection = account.getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayMessageStatus(message);
        } catch (final Exception ignored) {}
    }

    private SharedPreferences getPreferences() {
        return PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
    }

    public long getEffectiveHistoryFloor(final Account account) {
        if (account == null) return 0L;
        if (!isHideHistoryEnabled()) return 0L;
        return account.getHistoryFloor();
    }

    public boolean isHideHistoryEnabled() {
        return getPreferences().getBoolean(AppSettings.LIMIT_HISTORY_TO_ACCOUNT_AGE, true);
    }

    public long getAutomaticMessageDeletionDate() {
        final long timeout =
                getLongPreference(
                        AppSettings.AUTOMATIC_MESSAGE_DELETION,
                        R.integer.automatic_message_deletion);
        return timeout == 0 ? timeout : (System.currentTimeMillis() - (timeout * 1000));
    }

    public long getLongPreference(String name, @IntegerRes int res) {
        long defaultValue = getResources().getInteger(res);
        try {
            return Long.parseLong(getPreferences().getString(name, String.valueOf(defaultValue)));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public boolean allowMessageCorrection() {
        return appSettings.isAllowMessageCorrection();
    }

    public boolean useTorToConnect() {
        return appSettings.isUseTor();
    }

    public int unreadCount() {
        int count = 0;
        for (Conversation conversation : getConversations()) {
            count += conversation.unreadCount();
        }
        return count;
    }

    private <T> List<T> threadSafeList(Set<T> set) {
        synchronized (LISTENER_LOCK) {
            return set.isEmpty() ? Collections.emptyList() : new ArrayList<>(set);
        }
    }

    public void showErrorToastInUi(int resId) {
        for (OnShowErrorToast listener : threadSafeList(this.mOnShowErrorToasts)) {
            listener.onShowErrorToast(resId);
        }
    }

    public void showErrorToastInUi(final String message) {
        for (OnShowErrorToast listener : threadSafeList(this.mOnShowErrorToasts)) {
            listener.onShowErrorToast(message);
        }
    }

    public void updateConversationUi() {
        for (OnConversationUpdate listener : threadSafeList(this.mOnConversationUpdates)) {
            listener.onConversationUpdate();
        }
        relayConversationUpdateToCompanion();
    }

    private final android.os.Handler companionConvUpdateHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile long companionConvUpdateBurstStart = 0;
    // Per-MUC-conversation trailing debounce for presence-churn roster pushes.
    // relayMucUpdate ships a FULL member snapshot recorded on the seq-ring; a busy
    // room's join/leave storm would otherwise flood the ring (overflowing the
    // catchUp window) and re-render the roster per occupant. Keyed by conversation
    // uuid; the flush runs on internalPingExecutor (OFF the main thread — the build
    // decodes hundreds of member avatars) and rebuilds from the live Conversation.
    private final java.util.Map<String, java.util.concurrent.ScheduledFuture<?>> companionMucUpdateFutures =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Long> companionMucUpdateBurstStart =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Runnable companionConvUpdateFlush = () -> {
        companionConvUpdateBurstStart = 0;
        if (companionServer == null) return;
        withAnyCompanionManager(CompanionManager::relayConversationUpdate);
    };

    public void relayConversationUpdateToCompanion() {
        if (companionServer == null) return;
        // Coalesce bursts AT THE SOURCE. On connect this is called dozens of times
        // in a few seconds — NOT from MAM catch-up (disproven: catchup was always
        // false) but from the presence flood + story/avatar/entity-time processing
        // (callers: StoryManager.processItems, PresenceManager/MultiUserChatManager
        // .handlePresence, AvatarManager.setAvatarMucUser, EntityTimeManager). The
        // push carries no payload, so each one makes the web rebuild its ENTIRE
        // conversation list on the companion's single sync thread (seconds each) —
        // the cold-start "syncing" storm. Trailing-debounce to ONE broadcast 1.5s
        // after the burst settles, with a 5s max-wait so a continuous stream still
        // reconciles. Replaces the old 500ms leading throttle, which let >500ms-
        // spaced bursts through.
        final long now = android.os.SystemClock.elapsedRealtime();
        if (companionConvUpdateBurstStart == 0) companionConvUpdateBurstStart = now;
        final long delay = (now - companionConvUpdateBurstStart) >= 6000 ? 0 : 2500;
        companionConvUpdateHandler.removeCallbacks(companionConvUpdateFlush);
        companionConvUpdateHandler.postDelayed(companionConvUpdateFlush, delay);
    }

    public void broadcastHistoryFloorChangedToCompanion() {
        withAnyCompanionManager(CompanionManager::broadcastHistoryFloorChanged);
    }

    public void broadcastUrlPreviewSettingsToCompanion() {
        withAnyCompanionManager(CompanionManager::broadcastUrlPreviewSettings);
    }

    private void withAnyCompanionManager(final Consumer<CompanionManager> action) {
        if (companionServer == null) return;
        for (final Account account : getAccounts()) {
            if (!account.isEnabled()) continue;
            final var connection = account.getXmppConnection();
            if (connection == null) continue;
            try {
                action.accept(connection.getManager(CompanionManager.class));
            } catch (final Exception ignored) {}
            break;
        }
    }

    private void relayPresenceToCompanion(final eu.siacs.conversations.entities.Contact contact, final boolean online) {
        if (companionServer == null) return;
        final var connection = contact.getAccount().getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayPresenceUpdate(contact, online);
        } catch (final Exception ignored) {}
    }

    public void relayMucUpdateToCompanion(final Conversation conversation) {
        if (companionServer == null || conversation == null) return;
        if (conversation.getMode() != Conversation.MODE_MULTI) return;
        final var connection = conversation.getAccount().getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayMucUpdate(conversation);
        } catch (final Exception ignored) {}
    }

    /**
     * Trailing-debounced variant for the HIGH-FREQUENCY MUC presence path
     * (MultiUserChatManager occupant join/leave). Collapses a join/leave storm in
     * a busy room into ONE roster push per conversation after the burst settles
     * (1.5s trailing, 5s max-wait), rebuilding the snapshot from the live
     * Conversation at flush. Runs off the main thread (internalPingExecutor).
     * Kick/ban and affiliation/voice callsites keep using the immediate
     * relayMucUpdateToCompanion so banners/badges don't lag.
     */
    public void relayMucUpdateToCompanionDebounced(final Conversation conversation) {
        if (companionServer == null || conversation == null) return;
        if (conversation.getMode() != Conversation.MODE_MULTI) return;
        final String uuid = conversation.getUuid();
        if (uuid == null) return;
        final long now = android.os.SystemClock.elapsedRealtime();
        companionMucUpdateBurstStart.putIfAbsent(uuid, now);
        final long start = companionMucUpdateBurstStart.getOrDefault(uuid, now);
        final long delayMs = (now - start) >= 5000 ? 0 : 1500;
        final var prev = companionMucUpdateFutures.remove(uuid);
        if (prev != null) prev.cancel(false);
        try {
            companionMucUpdateFutures.put(uuid, internalPingExecutor.schedule(() -> {
                companionMucUpdateBurstStart.remove(uuid);
                companionMucUpdateFutures.remove(uuid);
                relayMucUpdateToCompanion(conversation); // rebuilds from live state
            }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS));
        } catch (final Exception ignored) {}
    }

    /**
     * Fully removes a single message — DB row, in-memory copy and any local file
     * — and tells paired companions to drop it too. Unlike performDeleteForMe's
     * tombstone, this leaves no "This message was deleted" trace; used for
     * never-sent (failed) messages that reached no recipient.
     */
    public void deleteMessageCompletely(final Message message) {
        if (!(message.getConversation() instanceof Conversation c)) return;
        final var transferable = message.getTransferable();
        if (transferable != null) {
            transferable.cancel();
        }
        if (message.isFileOrImage()) {
            getFileBackend().deleteFile(message);
            evictPreview(message.getUuid());
        }
        relayMessageRemovedToCompanion(message);
        c.remove(message);
        databaseBackend.deleteMessage(message.getUuid());
        updateConversationUi();
    }

    private void relayMessageRemovedToCompanion(final Message message) {
        if (companionServer == null) return;
        final var conversation = message.getConversation();
        if (conversation == null) return;
        final var connection = conversation.getAccount().getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayMessageRemoved(message);
        } catch (final Exception ignored) {}
    }

    /**
     * Minimal label for an account among the currently-enabled accounts: just
     * the user-part when every enabled account has a unique user-part, otherwise
     * the full bare JID. All-or-nothing — a single collision makes every account
     * read as a full JID, so the set stays visually consistent. Disabled accounts
     * and the single-account case always get the full JID.
     */
    /** True when more than one account is enabled — i.e. account JIDs need
     *  disambiguating / colouring. With a single account everything stays the
     *  default (white) colour. */
    public boolean hasMultipleEnabledAccounts() {
        int n = 0;
        for (final Account a : getAccounts()) {
            if (a.isEnabled() && ++n > 1) return true;
        }
        return false;
    }

    public String getAccountLabel(final Account account) {
        final var bare = account.getJid().asBareJid();
        final String full = bare.toString();
        final String local = bare.getLocal();
        if (local == null || local.isEmpty() || !account.isEnabled()) return full;
        final List<String> locals = new ArrayList<>();
        for (final Account a : getAccounts()) {
            if (a.isEnabled()) locals.add(a.getJid().asBareJid().getLocal());
        }
        if (locals.size() < 2) return full;
        return new HashSet<>(locals).size() == locals.size() ? local : full;
    }

    public void notifyJingleRtpConnectionUpdate(
            final Account account,
            final Jid with,
            final String sessionId,
            final RtpEndUserState state) {
        for (OnJingleRtpConnectionUpdate listener :
                threadSafeList(this.onJingleRtpConnectionUpdate)) {
            listener.onJingleRtpConnectionUpdate(account, with, sessionId, state);
        }
    }

    public void notifyJingleRtpConnectionUpdate(
            CallIntegration.AudioDevice selectedAudioDevice,
            Set<CallIntegration.AudioDevice> availableAudioDevices) {
        for (OnJingleRtpConnectionUpdate listener :
                threadSafeList(this.onJingleRtpConnectionUpdate)) {
            listener.onAudioDeviceChanged(selectedAudioDevice, availableAudioDevices);
        }
    }

    public void relayStoryUpdateToCompanion() {
        if (companionServer == null) return;
        for (final Account account : getAccounts()) {
            if (!account.isEnabled()) continue;
            final var connection = account.getXmppConnection();
            if (connection == null) continue;
            try {
                connection.getManager(CompanionManager.class).relayStoryUpdate();
            } catch (final Exception ignored) {}
        }
    }

    public void updateAccountUi() {
        for (final OnAccountUpdate listener : threadSafeList(this.mOnAccountUpdates)) {
            listener.onAccountUpdate();
        }
        relayAccountStatusToCompanion();
    }

    private void relayAccountStatusToCompanion() {
        if (companionServer == null) return;
        // Relay status for EVERY account, including disabled ones (so the frame
        // carries enabled:false / online:false). Telling the web about a
        // just-disabled account is what lets it drop the account's stale
        // "online" entry and recompute the account label — skipping disabled
        // accounts here froze the web on the account's last enabled+online
        // frame. A disabled account has no XmppConnection of its own, so route
        // every account through any single live CompanionManager;
        // relayAccountStatus reads only the passed account's entity state, not
        // the manager's own connection.
        withAnyCompanionManager(mgr -> {
            for (final Account account : getAccounts()) {
                mgr.relayAccountStatus(account);
            }
        });
    }

    public void updateRosterUi() {
        for (OnRosterUpdate listener : threadSafeList(this.mOnRosterUpdates)) {
            listener.onRosterUpdate();
        }
        relayConversationUpdateToCompanion();
        // Push full contact subscription state to web companion
        if (companionServer != null && companionServer.hasConnectedSessions()) {
            try {
                final org.json.JSONObject push = new org.json.JSONObject();
                push.put("type", "rosterChanged");
                final org.json.JSONArray contacts = new org.json.JSONArray();
                for (final Conversation conv : getConversations()) {
                    if (conv.getMode() != Conversation.MODE_SINGLE) continue;
                    final var c = conv.getContact();
                    final org.json.JSONObject ci = new org.json.JSONObject();
                    ci.put("uuid", conv.getUuid());
                    ci.put("inRoster", c.showInRoster());
                    ci.put("sendPresence", c.getOption(eu.siacs.conversations.entities.Contact.Options.TO));
                    ci.put("receivePresence", c.getOption(eu.siacs.conversations.entities.Contact.Options.FROM));
                    ci.put("pendingSubscription", c.getOption(eu.siacs.conversations.entities.Contact.Options.PENDING_SUBSCRIPTION_REQUEST));
                    ci.put("preemptiveGrant", c.getOption(eu.siacs.conversations.entities.Contact.Options.PREEMPTIVE_GRANT));
                    ci.put("asking", c.getOption(eu.siacs.conversations.entities.Contact.Options.ASKING));
                    ci.put("disableCalls", c.getOption(eu.siacs.conversations.entities.Contact.Options.DISABLE_CALLS));
                    ci.put("disablePingVibrate", c.getOption(
                            eu.siacs.conversations.entities.Contact.Options.DISABLE_PING_VIBRATE));
                    // Blocked state rides the same push (updateBlocklistUi
                    // funnels here) so an open web chat updates its banner /
                    // call buttons / compose live instead of only on reopen.
                    ci.put("blocked", c.isBlocked());
                    contacts.put(ci);
                }
                push.put("contacts", contacts);
                companionServer.broadcastToAllSessions(push, databaseBackend);
            } catch (final Exception ignored) {}
        }
    }

    public boolean displayCaptchaRequest(
            final Account account,
            final im.conversations.android.xmpp.model.data.Data data,
            final Bitmap captcha) {
        if (mOnCaptchaRequested.isEmpty()) {
            return false;
        }
        final var metrics = getApplicationContext().getResources().getDisplayMetrics();
        Bitmap scaled =
                Bitmap.createScaledBitmap(
                        captcha,
                        (int) (captcha.getWidth() * metrics.scaledDensity),
                        (int) (captcha.getHeight() * metrics.scaledDensity),
                        false);
        for (final OnCaptchaRequested listener : threadSafeList(this.mOnCaptchaRequested)) {
            listener.onCaptchaRequested(account, data, scaled);
        }
        return true;
    }

    public void updateBlocklistUi(final OnUpdateBlocklist.Status status) {
        for (OnUpdateBlocklist listener : threadSafeList(this.mOnUpdateBlocklist)) {
            listener.OnUpdateBlocklist(status);
        }
        // Block/unblock (local or pushed from another device) was never
        // relayed to the companion — the web kept stale blocked state until
        // the chat was reopened. rosterChanged carries `blocked` per contact.
        updateRosterUi();
    }

    public void updateMucRosterUi() {
        for (OnMucRosterUpdate listener : threadSafeList(this.mOnMucRosterUpdate)) {
            listener.onMucRosterUpdate();
        }
        relayConversationUpdateToCompanion();
    }

    public void keyStatusUpdated(AxolotlService.FetchStatus report) {
        keyStatusUpdated(report, null);
    }

    public void keyStatusUpdated(AxolotlService.FetchStatus report, final Jid jid) {
        for (OnKeyStatusUpdated listener : threadSafeList(this.mOnKeyStatusUpdated)) {
            listener.onKeyStatusUpdated(report, jid);
        }
        // After OMEMO sessions finish building successfully, retry any
        // OMEMO messages that were left in STATUS_WAITING because their
        // sessions didn't exist at the time of the original send (e.g.
        // forwarded / shared messages, where the regular fragment trust
        // flow was bypassed).
        if (report == AxolotlService.FetchStatus.SUCCESS
                || report == AxolotlService.FetchStatus.SUCCESS_VERIFIED
                || report == AxolotlService.FetchStatus.SUCCESS_TRUSTED) {
            for (final Conversation conversation : getConversations()) {
                sendUnsentMessages(conversation);
            }
        }
    }

    public Account findAccountByJid(final Jid jid) {
        for (final Account account : this.accounts) {
            if (account.getJid().asBareJid().equals(jid.asBareJid())) {
                return account;
            }
        }
        return null;
    }

    public Account findAccountByUuid(final String uuid) {
        for (Account account : this.accounts) {
            if (account.getUuid().equals(uuid)) {
                return account;
            }
        }
        return null;
    }

    public Conversation findConversationByUuid(String uuid) {
        for (Conversation conversation : getConversations()) {
            if (conversation.getUuid().equals(uuid)) {
                return conversation;
            }
        }
        return null;
    }

    public Conversation findUniqueConversationByJid(final MiniUri.Xmpp xmppUri) {
        List<Conversation> findings = new ArrayList<>();
        for (Conversation c : getConversations()) {
            if (c.getAccount().isEnabled()
                    && c.getAddress().asBareJid().equals(xmppUri.asJid())
                    && ((c.getMode() == Conversational.MODE_MULTI)
                            == xmppUri.isAction(MiniUri.Xmpp.ACTION_JOIN))) {
                findings.add(c);
            }
        }
        return findings.size() == 1 ? findings.get(0) : null;
    }

    public boolean markRead(final Conversation conversation, boolean dismiss) {
        return markRead(conversation, null, dismiss).size() > 0;
    }

    public void markRead(final Conversation conversation) {
        markRead(conversation, null, true);
    }

    public List<Message> markRead(
            final Conversation conversation, String upToUuid, boolean dismiss) {
        if (dismiss) {
            mNotificationService.clear(conversation);
        }
        final List<Message> readMessages = conversation.markRead(upToUuid);
        if (readMessages.size() > 0) {
            Runnable runnable =
                    () -> {
                        for (Message message : readMessages) {
                            databaseBackend.updateMessage(message, false);
                        }
                    };
            mDatabaseWriterExecutor.execute(runnable);
            updateConversationUi();
            updateUnreadCountBadge();
            // Tell the companion NOW — its badge/notification otherwise waits
            // ~5-8s for the debounced conversations delta to convey unread=0.
            relayConversationReadToCompanion(conversation);
            return readMessages;
        } else {
            return readMessages;
        }
    }

    private void relayConversationReadToCompanion(final Conversation conversation) {
        if (companionServer == null) return;
        final var connection = conversation.getAccount().getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayConversationRead(conversation);
        } catch (final Exception ignored) {}
    }

    public synchronized void updateUnreadCountBadge() {
        int count = unreadCount();
        if (unreadCount != count) {
            Log.d(Config.LOGTAG, "update unread count to " + count);
            if (count > 0) {
                ShortcutBadger.applyCount(getApplicationContext(), count);
            } else {
                ShortcutBadger.removeCount(getApplicationContext());
            }
            unreadCount = count;
        }
    }

    public void sendReadMarker(final Conversation conversation, final String upToUuid) {
        final List<Message> readMessages = this.markRead(conversation, upToUuid, true);
        if (readMessages.isEmpty()) {
            return;
        }
        final var account = conversation.getAccount();
        final var connection = account.getXmppConnection();
        updateConversationUi();
        connection.getManager(DisplayedManager.class).displayed(readMessages);
    }

    public MemorizingTrustManager getMemorizingTrustManager() {
        return this.mMemorizingTrustManager;
    }

    public void setMemorizingTrustManager(MemorizingTrustManager trustManager) {
        this.mMemorizingTrustManager = trustManager;
    }

    public void updateMemorizingTrustManager() {
        final MemorizingTrustManager trustManager;
        // Quicksy hides security / Server connection preference category
        if (QuickConversationsService.isQuicksy() || appSettings.isTrustSystemCAStore()) {
            trustManager = new MemorizingTrustManager(getApplicationContext());
        } else {
            trustManager = new MemorizingTrustManager(getApplicationContext(), null);
        }
        setMemorizingTrustManager(trustManager);
    }

    public LruCache<String, Bitmap> getBitmapCache() {
        return this.mBitmapCache;
    }

    public Collection<String> getKnownHosts() {
        final Set<String> hosts = new HashSet<>();
        for (final Account account : getAccounts()) {
            hosts.add(account.getServer());
            for (final Contact contact : account.getRoster().getContacts()) {
                if (contact.showInRoster()) {
                    final String server = contact.getServer();
                    if (server != null) {
                        hosts.add(server);
                    }
                }
            }
        }
        if (Config.QUICKSY_DOMAIN != null) {
            hosts.remove(
                    Config.QUICKSY_DOMAIN
                            .toString()); // we only want to show this when we type a e164
            // number
        }
        if (Config.MAGIC_CREATE_DOMAIN != null) {
            hosts.add(Config.MAGIC_CREATE_DOMAIN);
        }
        return hosts;
    }

    public Collection<String> getKnownConferenceHosts() {
        final var builder = new ImmutableSet.Builder<Jid>();
        for (final Account account : accounts) {
            final var connection = account.getXmppConnection();
            builder.addAll(connection.getManager(MultiUserChatManager.class).getServices());
            for (final var bookmark : connection.getManager(BookmarkManager.class).getBookmarks()) {
                final Jid jid = bookmark.getAddress();
                final Jid domain = jid == null ? null : jid.getDomain();
                if (domain == null) {
                    continue;
                }
                builder.add(domain);
            }
        }
        return Collections2.transform(builder.build(), Jid::toString);
    }

    public void sendMessagePacket(
            final Account account,
            final im.conversations.android.xmpp.model.stanza.Message packet) {
        final XmppConnection connection = account.getXmppConnection();
        if (connection != null) {
            connection.sendMessagePacket(packet);
        }
    }

    /** Tell the peer that disappearing messages are now active with the given
     *  duration (a body-less signaling stanza, archived via the store hint so a
     *  catch-up sees it). The indicator then appears on both clients. Matches
     *  monocles_chat's wire format (urn:xmpp:ephemeral:0). */
    public void sendEphemeralImplicitNegotiation(final Conversation conversation, final int timer) {
        final im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        packet.setTo(conversation.getAddress().asBareJid());
        packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
        packet.addChild("ephemeral", Namespace.EPHEMERAL)
                .setAttribute("timer", String.valueOf(timer));
        packet.addChild("store", Namespace.HINTS);
        sendMessagePacket(conversation.getAccount(), packet);
    }

    /** Tell the peer that disappearing messages have been turned off. */
    public void sendEphemeralIWantOut(final Conversation conversation) {
        final im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        packet.setTo(conversation.getAddress().asBareJid());
        packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
        packet.addChild("i-want-out", Namespace.EPHEMERAL);
        packet.addChild("store", Namespace.HINTS);
        sendMessagePacket(conversation.getAccount(), packet);
    }

    public void sendIqPacket(final Account account, final Iq packet, final Consumer<Iq> callback) {
        final XmppConnection connection = account.getXmppConnection();
        if (connection != null) {
            connection.sendIqPacket(packet, callback, false);
        } else if (callback != null) {
            callback.accept(Iq.TIMEOUT);
        }
    }

    private void deactivateGracePeriod() {
        for (final var account : getAccounts()) {
            account.getXmppConnection().getManager(ActivityManager.class).reset();
        }
    }

    public void refreshAllPresences() {
        final boolean includeIdleTimestamp =
                checkListeners() && appSettings.isBroadcastLastActivity();
        for (final var account : getAccounts()) {
            if (account.isConnectionEnabled()) {
                account.getXmppConnection()
                        .getManager(PresenceManager.class)
                        .available(includeIdleTimestamp);
            }
        }
    }

    private void refreshAllFcmTokens() {
        final var pushManagementService = new PushManagementService(this.getApplicationContext());
        for (final var account : getAccounts()) {
            if (account.isConnectionEnabled() && pushManagementService.available(account)) {
                pushManagementService.registerPushTokenOnServer(account);
            }
        }
    }

    public MessageGenerator getMessageGenerator() {
        return this.mMessageGenerator;
    }

    public IqGenerator getIqGenerator() {
        return this.mIqGenerator;
    }

    public QuickConversationsService getQuickConversationsService() {
        return this.mQuickConversationsService;
    }

    public List<Contact> findContacts(Jid jid, String accountJid) {
        ArrayList<Contact> contacts = new ArrayList<>();
        for (Account account : getAccounts()) {
            if ((account.isEnabled() || accountJid != null)
                    && (accountJid == null
                            || accountJid.equals(account.getJid().asBareJid().toString()))) {
                Contact contact = account.getRoster().getContactFromContactList(jid);
                if (contact != null) {
                    contacts.add(contact);
                }
            }
        }
        return contacts;
    }

    public Conversation findFirstMuc(Jid jid) {
        for (Conversation conversation : getConversations()) {
            if (conversation.getAccount().isEnabled()
                    && conversation.getAddress().asBareJid().equals(jid.asBareJid())
                    && conversation.getMode() == Conversation.MODE_MULTI) {
                return conversation;
            }
        }
        return null;
    }

    public NotificationService getNotificationService() {
        return this.mNotificationService;
    }

    public HttpConnectionManager getHttpConnectionManager() {
        return this.mHttpConnectionManager;
    }

    public void resendFailedMessages(final Message message, final boolean forceP2P) {
        message.setTime(System.currentTimeMillis());
        markMessage(message, Message.STATUS_WAITING);
        this.sendMessage(message, true, false, forceP2P);
        if (message.getConversation() instanceof Conversation c) {
            c.sort();
        }
        updateConversationUi();
    }

    public void clearConversationHistory(final Conversation conversation) {
        final long clearDate;
        final String reference;
        if (conversation.countMessages() > 0) {
            Message latestMessage = conversation.getLatestMessage();
            clearDate = latestMessage.getTimeSent() + 1000;
            reference = latestMessage.getServerMsgId();
        } else {
            clearDate = System.currentTimeMillis();
            reference = null;
        }
        conversation.clearMessages();
        conversation.setHasMessagesLeftOnServer(false); // avoid messages getting loaded through mam
        conversation.setLastClearHistory(clearDate, reference);
        Runnable runnable =
                () -> {
                    databaseBackend.deleteMessagesInConversation(conversation);
                    databaseBackend.updateConversation(conversation);
                };
        mDatabaseWriterExecutor.execute(runnable);
        // The companion keeps rendering (and re-caching) the cleared history
        // forever otherwise — nothing else on this path emits a frame.
        relayHistoryClearedToCompanion(conversation);
    }

    private void relayHistoryClearedToCompanion(final Conversation conversation) {
        if (companionServer == null) return;
        final var connection = conversation.getAccount().getXmppConnection();
        if (connection == null) return;
        try {
            connection.getManager(CompanionManager.class).relayHistoryCleared(conversation);
        } catch (final Exception ignored) {}
    }

    public boolean sendBlockRequest(
            final Blockable blockable, final boolean reportSpam, final String serverMsgId) {
        final var account = blockable.getAccount();
        final var connection = account.getXmppConnection();
        return connection
                .getManager(BlockingManager.class)
                .block(blockable, reportSpam, serverMsgId);
    }

    public boolean removeBlockedConversations(final Account account, final Jid blockedJid) {
        boolean removed = false;
        synchronized (this.conversations) {
            boolean domainJid = blockedJid.getLocal() == null;
            for (Conversation conversation : this.conversations) {
                boolean jidMatches =
                        (domainJid
                                        && blockedJid
                                                .getDomain()
                                                .equals(conversation.getAddress().getDomain()))
                                || blockedJid.equals(conversation.getAddress().asBareJid());
                if (conversation.getAccount() == account
                        && conversation.getMode() == Conversation.MODE_SINGLE
                        && jidMatches) {
                    this.conversations.remove(conversation);
                    markRead(conversation);
                    conversation.setStatus(Conversation.STATUS_ARCHIVED);
                    Log.d(
                            Config.LOGTAG,
                            account.getJid().asBareJid()
                                    + ": archiving conversation "
                                    + conversation.getAddress().asBareJid()
                                    + " because jid was blocked");
                    updateConversation(conversation);
                    removed = true;
                }
            }
        }
        return removed;
    }

    public void sendUnblockRequest(final Blockable blockable) {
        final var account = blockable.getAccount();
        final var connection = account.getXmppConnection();
        connection.getManager(BlockingManager.class).unblock(blockable);
    }

    public void publishDisplayName(final Account account) {
        final var connection = account.getXmppConnection();
        final String displayName = account.getDisplayName();
        mAvatarService.clear(account);
        final var future = connection.getManager(NickManager.class).publish(displayName);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(Void result) {
                        Log.d(
                                Config.LOGTAG,
                                account.getJid().asBareJid() + ": published User Nick");
                    }

                    @Override
                    public void onFailure(@NonNull Throwable t) {
                        Log.d(Config.LOGTAG, "could not publish User Nick", t);
                    }
                },
                MoreExecutors.directExecutor());
    }

    public void changeStatus(
            final Account account, final PresenceTemplate template, final String signature) {
        if (!template.getStatusMessage().isEmpty()) {
            databaseBackend.insertPresenceTemplate(template);
        }
        account.setPgpSignature(signature);
        account.setPresenceStatus(template.getStatus());
        account.setPresenceStatusMessage(template.getStatusMessage());
        databaseBackend.updateAccount(account);
        account.getXmppConnection().getManager(PresenceManager.class).available();
    }

    public List<PresenceTemplate> getPresenceTemplates(Account account) {
        List<PresenceTemplate> templates = databaseBackend.getPresenceTemplates();
        for (PresenceTemplate template :
                Presences.asTemplates(account.getSelfContact().getPresences())) {
            if (!templates.contains(template)) {
                templates.add(0, template);
            }
        }
        return templates;
    }

    public boolean verifyFingerprints(
            final Contact contact, final Collection<String> fingerprints) {
        final var performedVerification = new AtomicBoolean(false);
        final AxolotlService axolotlService = contact.getAccount().getAxolotlService();
        for (final var fp : fingerprints) {
            final String fingerprint = "05" + fp.replaceAll("\\s", "");
            FingerprintStatus fingerprintStatus = axolotlService.getFingerprintTrust(fingerprint);
            if (fingerprintStatus != null) {
                if (!fingerprintStatus.isVerified()) {
                    performedVerification.set(true);
                    axolotlService.setFingerprintTrust(fingerprint, fingerprintStatus.toVerified());
                }
            } else {
                axolotlService.preVerifyFingerprint(contact, fingerprint);
            }
        }
        return performedVerification.get();
    }

    public boolean verifyFingerprints(
            final Account account, final Collection<String> fingerprints) {
        final AxolotlService axolotlService = account.getAxolotlService();
        final var verifiedSomething = new AtomicBoolean(false);
        for (final var fp : fingerprints) {
            final String fingerprint = "05" + fp.replaceAll("\\s", "");
            Log.d(Config.LOGTAG, "trying to verify own fp=" + fingerprint);
            FingerprintStatus fingerprintStatus = axolotlService.getFingerprintTrust(fingerprint);
            if (fingerprintStatus != null) {
                if (!fingerprintStatus.isVerified()) {
                    axolotlService.setFingerprintTrust(fingerprint, fingerprintStatus.toVerified());
                    verifiedSomething.set(true);
                }
            } else {
                axolotlService.preVerifyFingerprint(account, fingerprint);
                verifiedSomething.set(true);
            }
        }
        return verifiedSomething.get();
    }

    public ShortcutService getShortcutService() {
        return mShortcutService;
    }

    public void evictPreview(String uuid) {
        if (mBitmapCache.remove(uuid) != null) {
            Log.d(Config.LOGTAG, "deleted cached preview");
        }
    }

    public long getLastActivity() {
        return this.mLastActivity;
    }

    public interface OnAccountCreated {
        void onAccountCreated(Account account);

        void informUser(int r);
    }

    public interface OnMoreMessagesLoaded {
        void onMoreMessagesLoaded(int count, Conversation conversation);

        void informUser(int r);
    }

    public interface OnConversationUpdate {
        void onConversationUpdate();
    }

    public interface OnJingleRtpConnectionUpdate {
        void onJingleRtpConnectionUpdate(
                final Account account,
                final Jid with,
                final String sessionId,
                final RtpEndUserState state);

        void onAudioDeviceChanged(
                CallIntegration.AudioDevice selectedAudioDevice,
                Set<CallIntegration.AudioDevice> availableAudioDevices);
    }

    public interface OnAccountUpdate {
        void onAccountUpdate();
    }

    public interface OnCaptchaRequested {
        void onCaptchaRequested(
                Account account,
                im.conversations.android.xmpp.model.data.Data data,
                Bitmap captcha);
    }

    public interface OnRosterUpdate {
        void onRosterUpdate();
    }

    public interface OnMucRosterUpdate {
        void onMucRosterUpdate();
    }

    public interface OnConfigurationPushed {
        void onPushSucceeded();

        void onPushFailed();
    }

    public interface OnShowErrorToast {
        void onShowErrorToast(int resId);

        // Variant carrying a dynamic, server-supplied message (e.g. a MUC rejecting
        // a voice request). Default no-op so existing implementors are unaffected.
        default void onShowErrorToast(String message) {}
    }

    public interface OnStoryUploadComplete {
        void onUploadComplete(String downloadUrl);
        void onUploadFailed(String message);
    }

    public void uploadStoryFile(final Account account, final android.net.Uri fileUri, final String type, final OnStoryUploadComplete callback) {
        Log.d(Config.LOGTAG, "uploadStoryFile: starting, type=" + type + " uri=" + fileUri);
        try {
            final var connection = account.getXmppConnection();
            if (connection == null) {
                Log.w(Config.LOGTAG, "uploadStoryFile: no connection");
                callback.onUploadFailed("No connection");
                return;
            }
            Log.d(Config.LOGTAG, "uploadStoryFile: account state=" + account.getStatus());
            final java.io.File tempFile = new java.io.File(getCacheDir(), "story_upload_" + System.currentTimeMillis());
            try (final var inputStream = getContentResolver().openInputStream(fileUri);
                 final var outputStream = new java.io.FileOutputStream(tempFile)) {
                if (inputStream == null) {
                    Log.w(Config.LOGTAG, "uploadStoryFile: cannot open input stream for " + fileUri);
                    callback.onUploadFailed("Cannot read file");
                    return;
                }
                final byte[] buffer = new byte[8192];
                int len;
                while ((len = inputStream.read(buffer)) != -1) {
                    outputStream.write(buffer, 0, len);
                }
            }
            Log.d(Config.LOGTAG, "uploadStoryFile: temp file created, size=" + tempFile.length());
            final var uploadManager = connection.getManager(eu.siacs.conversations.xmpp.manager.HttpUploadManager.class);
            final var uploadService = uploadManager.getService();
            Log.d(Config.LOGTAG, "uploadStoryFile: upload service=" + (uploadService != null ? "available" : "null"));
            if (uploadService != null) {
                final Long maxSize = uploadService.getMaxFileSize();
                Log.d(Config.LOGTAG, "uploadStoryFile: server max size=" + maxSize + " file size=" + tempFile.length());
                if (maxSize != null && tempFile.length() > maxSize) {
                    tempFile.delete();
                    Log.w(Config.LOGTAG, "uploadStoryFile: file too large");
                    callback.onUploadFailed(getString(R.string.file_too_large_for_server));
                    return;
                }
            }
            final String mime = "video".equals(type) ? "video/mp4" : "image/jpeg";
            Log.d(Config.LOGTAG, "uploadStoryFile: requesting upload slot, mime=" + mime);
            final com.google.common.util.concurrent.ListenableFuture<okhttp3.HttpUrl> future;
            try {
                future = uploadManager.upload(tempFile, mime, new im.conversations.android.xmpp.model.upload.purpose.Ephemeral());
            } catch (final Exception e) {
                Log.e(Config.LOGTAG, "uploadStoryFile: upload() threw exception", e);
                tempFile.delete();
                callback.onUploadFailed(e.getMessage());
                return;
            }
            com.google.common.util.concurrent.Futures.addCallback(future,
                    new com.google.common.util.concurrent.FutureCallback<>() {
                        @Override
                        public void onSuccess(okhttp3.HttpUrl result) {
                            Log.d(Config.LOGTAG, "uploadStoryFile: upload success, url=" + result);
                            tempFile.delete();
                            callback.onUploadComplete(result.toString());
                        }

                        @Override
                        public void onFailure(Throwable t) {
                            Log.e(Config.LOGTAG, "uploadStoryFile: upload failed", t);
                            tempFile.delete();
                            callback.onUploadFailed(t.getMessage());
                        }
                    }, com.google.common.util.concurrent.MoreExecutors.directExecutor());
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "uploadStoryFile: exception", e);
            callback.onUploadFailed(e.getMessage());
        }
    }

    public class XmppConnectionBinder extends Binder {
        public XmppConnectionService getService() {
            return XmppConnectionService.this;
        }
    }

    private class InternalEventReceiver extends BroadcastReceiver {

        @Override
        public void onReceive(final Context context, final Intent intent) {
            onStartCommand(intent, 0, 0);
        }
    }

    private class RestrictedEventReceiver extends BroadcastReceiver {

        private final Collection<String> allowedActions;

        private RestrictedEventReceiver(final Collection<String> allowedActions) {
            this.allowedActions = allowedActions;
        }

        @Override
        public void onReceive(final Context context, final Intent intent) {
            final String action = intent == null ? null : intent.getAction();
            if (allowedActions.contains(action)) {
                onStartCommand(intent, 0, 0);
            } else {
                Log.e(Config.LOGTAG, "restricting broadcast of event " + action);
            }
        }
    }

    public static class OngoingCall {
        public final AbstractJingleConnection.Id id;
        public final Set<Media> media;
        public final boolean reconnecting;

        public OngoingCall(
                AbstractJingleConnection.Id id, Set<Media> media, final boolean reconnecting) {
            this.id = id;
            this.media = media;
            this.reconnecting = reconnecting;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            OngoingCall that = (OngoingCall) o;
            return reconnecting == that.reconnecting
                    && Objects.equal(id, that.id)
                    && Objects.equal(media, that.media);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(id, media, reconnecting);
        }
    }

    public static void toggleForegroundService(final XmppConnectionService service) {
        if (service == null) {
            return;
        }
        service.toggleForegroundService();
    }

    public static void toggleForegroundService(final XmppActivity activity) {
        if (activity == null) {
            return;
        }
        toggleForegroundService(activity.xmppConnectionService);
    }
}
