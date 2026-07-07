package eu.siacs.conversations.services;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.media.session.MediaButtonReceiver;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.ui.ConversationsActivity;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Foreground service that owns the voice-note playback lifecycle so a
 * voice note keeps playing after the user closes the chat or even
 * swipes the app from recents. The chat-row UI ({@link
 * eu.siacs.conversations.ui.service.AudioPlayer}) attaches as a {@link
 * Listener} and renders state from this service's callbacks rather than
 * owning a {@link android.media.MediaPlayer} of its own.
 *
 * <p>Lifecycle in one paragraph: {@link ConversationsActivity}'s chat
 * row taps {@code play} → AudioPlayer launches this service with
 * {@link #ACTION_PLAY}; the service binds to {@link
 * XmppConnectionService} (lazily, the first time it needs message
 * lookup), instantiates a {@link MediaPlayer}, posts a media-style
 * notification, and holds a {@link MediaSessionCompat} so the system
 * controls show a seek bar. The notification is {@link
 * NotificationCompat.Builder#setOngoing setOngoing(true)} while
 * playing — un-swipeable — and false while paused so a paused notif
 * can be dismissed (its delete intent is {@link #ACTION_STOP}). When
 * the current track finishes, the service walks the conversation for
 * the immediately-next message and, if it's also an audio file,
 * plays it; otherwise it stops itself and {@code stopForeground}s,
 * removing the notification.</p>
 */
public class VoiceNotePlaybackService extends Service {

    private static final String TAG = "VoiceNotePlaybackService";

    public static final String CHANNEL_ID = "voice_note_playback";
    private static final int NOTIFICATION_ID = 0x4f4f5050;
    private static final long POSITION_TICK_MS = 500L;

    public static final String ACTION_PLAY = "eu.siacs.conversations.action.VOICE_PLAY";
    public static final String ACTION_PAUSE = "eu.siacs.conversations.action.VOICE_PAUSE";
    public static final String ACTION_RESUME = "eu.siacs.conversations.action.VOICE_RESUME";
    public static final String ACTION_SEEK = "eu.siacs.conversations.action.VOICE_SEEK";
    public static final String ACTION_NEXT = "eu.siacs.conversations.action.VOICE_NEXT";
    public static final String ACTION_STOP = "eu.siacs.conversations.action.VOICE_STOP";
    /** Cycle to the next speed in the {@link #SPEEDS} array. */
    public static final String ACTION_CYCLE_SPEED = "eu.siacs.conversations.action.VOICE_CYCLE_SPEED";

    /** Speed cycle table mirrored from the chat-bubble speed button so
     *  the notification tap-to-cycle and the bubble tap-to-cycle land
     *  on the same set of values. */
    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
    /** Notification-side labels match the per-speed icon glyphs in
     *  {@code drawable-xxhdpi/ic_speed_*_24dp.png} (x-prefix + unicode
     *  fractions) so the screen-reader / accessibility name reads the
     *  same thing the eye sees. The chat-bubble pill keeps its own
     *  Western-decimal labels — it has the horizontal space. */
    private static final String[] SPEED_LABELS = {"x1", "x1¼", "x1½", "x1¾", "x2"};

    public static final String EXTRA_MESSAGE_UUID = "msgUuid";
    public static final String EXTRA_CONVERSATION_UUID = "convUuid";
    public static final String EXTRA_START_POSITION_MS = "startPosMs";
    public static final String EXTRA_AVATAR_BITMAP = "avatarBitmap";
    public static final String EXTRA_SENDER_NAME = "senderName";
    public static final String EXTRA_SEEK_MS = "seekMs";
    public static final String EXTRA_PLAYBACK_SPEED = "playbackSpeed";
    /** Set true to suppress the auto-play-next-consecutive behaviour.
     *  Used for inline-quoted voice notes — the user wanted to hear
     *  the quote, not start walking the rest of the conversation. */
    public static final String EXTRA_SUPPRESS_AUTO_ADVANCE = "noAutoAdvance";

    /** Live service instance — singleton-ish for {@link
     *  eu.siacs.conversations.ui.service.AudioPlayer} to query state
     *  before/without sending an intent. Null when service isn't
     *  running. */
    private static volatile VoiceNotePlaybackService instance;

    public static @Nullable VoiceNotePlaybackService get() { return instance; }

    public interface Listener {
        /** Fired on every state change (play/pause/track-change/stop)
         *  and on every ~500 ms position tick while playing. {@code
         *  message} is null when nothing's loaded. */
        void onVoicePlaybackChanged(@Nullable Message message,
                                    boolean playing,
                                    long positionMs,
                                    long durationMs);
    }

    private static final List<WeakReference<Listener>> LISTENERS = new ArrayList<>();

    public static void addListener(final Listener listener) {
        synchronized (LISTENERS) {
            for (int i = LISTENERS.size() - 1; i >= 0; i--) {
                final Listener got = LISTENERS.get(i).get();
                if (got == null || got == listener) LISTENERS.remove(i);
            }
            LISTENERS.add(new WeakReference<>(listener));
        }
    }

    public static void removeListener(final Listener listener) {
        synchronized (LISTENERS) {
            for (int i = LISTENERS.size() - 1; i >= 0; i--) {
                final Listener got = LISTENERS.get(i).get();
                if (got == null || got == listener) LISTENERS.remove(i);
            }
        }
    }

    private static void dispatch(final @Nullable Message msg,
                                 final boolean playing,
                                 final long posMs,
                                 final long durMs) {
        final List<Listener> snapshot;
        synchronized (LISTENERS) {
            snapshot = new ArrayList<>(LISTENERS.size());
            for (int i = LISTENERS.size() - 1; i >= 0; i--) {
                final Listener l = LISTENERS.get(i).get();
                if (l == null) LISTENERS.remove(i);
                else snapshot.add(l);
            }
        }
        for (final Listener l : snapshot) {
            try { l.onVoicePlaybackChanged(msg, playing, posMs, durMs); }
            catch (final Exception ignored) {}
        }
    }

    private MediaPlayer player;
    private MediaSessionCompat session;
    private NotificationManager notificationManager;
    // Transient audio focus while a voice note plays — pauses any external
    // music/podcast for the duration, and pauses us if something else (a call,
    // another player) grabs focus mid-note.
    private android.media.AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus = false;
    private final AudioManager.OnAudioFocusChangeListener audioFocusListener =
            focusChange -> {
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                        || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    pause();
                }
            };
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable positionTick;

    private XmppConnectionService xmppService;
    private boolean xmppBound = false;
    /** Queued start intent when ACTION_PLAY arrives before the
     *  XmppConnectionService bind completes. Applied once bound. */
    private Intent pendingPlayIntent;

    private final ServiceConnection xmppConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(final ComponentName name, final IBinder binder) {
            xmppService = ((XmppConnectionService.XmppConnectionBinder) binder).getService();
            xmppBound = true;
            if (pendingPlayIntent != null) {
                final Intent queued = pendingPlayIntent;
                pendingPlayIntent = null;
                startPlayback(queued);
            }
        }
        @Override
        public void onServiceDisconnected(final ComponentName name) {
            xmppService = null;
            xmppBound = false;
        }
    };

    private Conversation currentConversation;
    private Message currentMessage;
    private String currentSender;
    private Bitmap currentAvatar;
    private float currentSpeed = 1.0f;
    private boolean suppressAutoAdvance = false;
    // True while routed to the earpiece because the phone is held to the ear.
    private boolean earpieceMode = false;
    // Set when we paused on ear-removal so the next resume rebuilds on speaker.
    private boolean resumeOnSpeaker = false;

    @Override
    public IBinder onBind(final Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        ensureChannel();
        initSession();
        try {
            bindService(new Intent(this, XmppConnectionService.class),
                    xmppConnection, BIND_AUTO_CREATE);
        } catch (final Exception e) {
            Log.w(TAG, "could not bind XmppConnectionService", e);
        }
    }

    @Override
    public int onStartCommand(final Intent intent, final int flags, final int startId) {
        if (intent == null) return START_NOT_STICKY;
        final String action = intent.getAction();
        // A hardware / Bluetooth / lock-screen media button is delivered by
        // androidx MediaButtonReceiver via startForegroundService(), so the OS
        // demands a startForeground() call within a few seconds. Our custom
        // ACTION_* starts use startService() (app foreground) and call
        // startForeground() once playback begins, but a bare ACTION_MEDIA_BUTTON
        // matches none of them — and when there's nothing loaded to resume
        // (e.g. the note already finished) neither resume() nor pause() promotes
        // us, so the system kills the process with
        // ForegroundServiceDidNotStartInTimeException. Promote immediately
        // (buildNotification is null-safe), route the button, then drop straight
        // back out if nothing actually loaded.
        if (Intent.ACTION_MEDIA_BUTTON.equals(action)) {
            startForegroundWithNotification();
            MediaButtonReceiver.handleIntent(session, intent);
            if (player == null || currentMessage == null) {
                stopAndCleanup();
            } else {
                refreshNotification();
            }
            return START_NOT_STICKY;
        }
        MediaButtonReceiver.handleIntent(session, intent);
        if (action == null) return START_NOT_STICKY;
        switch (action) {
            case ACTION_PLAY:
                // AudioPlayer.play() launches us with startForegroundService(),
                // so the OS demands a startForeground() call within a few
                // seconds — no matter what. Promote IMMEDIATELY, before the
                // XmppConnectionService bind or MediaPlayer.prepare(): if the
                // file can't be read (e.g. a restored attachment owned by a
                // previous install's uid) prepare() throws and the old code
                // bailed via stopAndCleanup() WITHOUT ever promoting, so the
                // system killed the process with
                // ForegroundServiceDidNotStartInTimeException. Promoting up
                // front means the failure path just stops cleanly instead.
                startForegroundWithNotification();
                if (xmppBound) startPlayback(intent);
                else pendingPlayIntent = intent;
                break;
            case ACTION_PAUSE:
                pause();
                break;
            case ACTION_RESUME:
                resume();
                break;
            case ACTION_SEEK:
                seekTo(intent.getLongExtra(EXTRA_SEEK_MS, 0L));
                break;
            case ACTION_NEXT:
                playNextOrStop();
                break;
            case ACTION_STOP:
                stopAndCleanup();
                break;
            case ACTION_CYCLE_SPEED:
                cycleSpeed();
                break;
        }
        return START_NOT_STICKY;
    }

    private void cycleSpeed() {
        int idx = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - currentSpeed) < 0.01f) { idx = i; break; }
        }
        setSpeed(SPEEDS[(idx + 1) % SPEEDS.length]);
        // Persist so the next playback (and the chat bubble) pick the
        // new speed up — matches the bubble's cycleSpeed behaviour.
        try {
            android.preference.PreferenceManager.getDefaultSharedPreferences(this)
                    .edit().putFloat("audio_playback_speed", currentSpeed).apply();
        } catch (final Exception ignored) {}
        refreshNotification();
        // Dispatch so the chat-bubble speed-label syncs immediately,
        // even when paused (no positionTick to piggy-back on).
        dispatch(currentMessage, isPlaying(), safePosition(), safeDuration());
    }

    /** Don't override onTaskRemoved — letting the default behaviour run
     *  keeps the service alive after the user swipes the app from
     *  recents, which is the explicit "keep playing" requirement. */

    @Override
    public void onDestroy() {
        instance = null;
        stopPositionTick();
        abandonPlaybackFocus();
        if (player != null) {
            try { player.release(); } catch (final Exception ignored) {}
            player = null;
        }
        if (session != null) {
            try { session.setActive(false); session.release(); } catch (final Exception ignored) {}
            session = null;
        }
        if (xmppBound) {
            try { unbindService(xmppConnection); } catch (final Exception ignored) {}
            xmppBound = false;
            xmppService = null;
        }
        dispatch(null, false, 0, 0);
        super.onDestroy();
    }

    // ===== Lifecycle helpers =====

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return;
        final NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.voice_note_playback_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.voice_note_playback_channel_description));
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        notificationManager.createNotificationChannel(channel);
    }

    /** Custom action id sent by the speed-cycle button. The system
     *  rebroadcasts this string to {@code onCustomAction}; we use the
     *  same constant as the Intent action so both code paths land in
     *  the same handler. */
    private static final String CUSTOM_ACTION_CYCLE_SPEED = ACTION_CYCLE_SPEED;
    /** Custom action id for the explicit close-and-dismiss button. */
    private static final String CUSTOM_ACTION_DISMISS = ACTION_STOP;

    private void initSession() {
        session = new MediaSessionCompat(this, "VoiceNotePlayback");
        session.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSeekTo(final long pos) { seekTo(pos); }
            @Override public void onSkipToNext() { playNextOrStop(); }
            @Override public void onStop() { stopAndCleanup(); }
            @Override
            public void onCustomAction(final String action, final android.os.Bundle extras) {
                if (CUSTOM_ACTION_CYCLE_SPEED.equals(action)) cycleSpeed();
                else if (CUSTOM_ACTION_DISMISS.equals(action)) stopAndCleanup();
            }
        });
        // Seed the speed from the same preference the chat bubble uses
        // so opening the notification first (before any in-chat tap)
        // honours the user's preferred rate.
        try {
            currentSpeed = android.preference.PreferenceManager
                    .getDefaultSharedPreferences(this)
                    .getFloat("audio_playback_speed", 1.0f);
        } catch (final Exception ignored) {}
        session.setActive(true);
    }

    // ===== Playback =====

    private void startPlayback(final Intent intent) {
        final String msgUuid = intent.getStringExtra(EXTRA_MESSAGE_UUID);
        final String convUuid = intent.getStringExtra(EXTRA_CONVERSATION_UUID);
        if (msgUuid == null || convUuid == null || xmppService == null) {
            Log.w(TAG, "startPlayback: missing uuids or service not bound");
            return;
        }
        final Conversation conv = xmppService.findConversationByUuid(convUuid);
        if (conv == null) {
            Log.w(TAG, "startPlayback: conversation " + convUuid + " not found");
            return;
        }
        Message msg = conv.findMessageWithUuid(msgUuid);
        if (msg == null && xmppService.databaseBackend != null) {
            // Media-browser / gallery items can reference messages outside the
            // chat's loaded in-memory window — fall back to the DB so they play.
            msg = xmppService.databaseBackend.getMessageWithUuidOrRemoteId(conv, msgUuid);
        }
        if (msg == null) {
            Log.w(TAG, "startPlayback: message " + msgUuid + " not found");
            return;
        }
        currentConversation = conv;
        currentMessage = msg;
        // Prefer the canonical message-display-name (correct for MUCs);
        // fall back to whatever the caller passed if that fails.
        final String resolvedSender = resolveSenderName(msg);
        currentSender = resolvedSender != null
                ? resolvedSender
                : intent.getStringExtra(EXTRA_SENDER_NAME);
        currentAvatar = intent.getParcelableExtra(EXTRA_AVATAR_BITMAP);
        if (currentAvatar == null) {
            currentAvatar = resolveAvatar(msg);
        }
        suppressAutoAdvance = intent.getBooleanExtra(EXTRA_SUPPRESS_AUTO_ADVANCE, false);
        final long startPos = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L);
        final float requestedSpeed = intent.getFloatExtra(EXTRA_PLAYBACK_SPEED, currentSpeed);
        currentSpeed = requestedSpeed;
        startMediaPlayerForCurrent(startPos);
    }

    private void startMediaPlayerForCurrent(final long startPos) {
        releasePlayerOnly();
        // Fresh playback always starts on the speaker.
        earpieceMode = false;
        resumeOnSpeaker = false;
        try {
            player = new MediaPlayer();
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDataSource(
                    xmppService.getFileBackend().getFile(currentMessage).getAbsolutePath());
            player.setOnCompletionListener(mp -> onTrackCompleted());
            player.setOnErrorListener((mp, what, extra) -> {
                Log.w(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
                stopAndCleanup();
                return true;
            });
            player.prepare();
            applySpeed();
            if (startPos > 0 && startPos < player.getDuration()) {
                player.seekTo((int) startPos);
            }
            requestPlaybackFocus();
            player.start();
            startForegroundWithNotification();
            updateSessionState(true);
            startPositionTick();
            dispatch(currentMessage, true,
                    player.getCurrentPosition(), player.getDuration());
        } catch (final Exception e) {
            Log.e(TAG, "failed to start playback", e);
            stopAndCleanup();
        }
    }

    private void applySpeed() {
        if (player == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            // MediaPlayer quirk: setPlaybackParams() with a non-zero speed RESUMES
            // a paused player. Preserve the play state so a speed change / sync
            // (bubble, notification, or the web companion echoing the pause state)
            // can't silently restart a PAUSED note — which would then run to the
            // end and auto-advance to the next note. (Mirrors the same guard on the
            // external player in AudioPlayer.applyPlaybackSpeed.)
            final boolean wasPlaying = player.isPlaying();
            final android.media.PlaybackParams params = new android.media.PlaybackParams();
            params.setSpeed(currentSpeed);
            player.setPlaybackParams(params);
            if (!wasPlaying && player.isPlaying()) {
                player.pause();
            }
        } catch (final Exception ignored) {}
    }

    private void pause() {
        if (player == null) return;
        try {
            if (player.isPlaying()) player.pause();
        } catch (final Exception ignored) { return; }
        // Let the paused music/podcast resume while the note is paused.
        abandonPlaybackFocus();
        updateSessionState(false);
        refreshNotification();
        stopPositionTick();
        dispatch(currentMessage, false,
                safePosition(), safeDuration());
    }

    private void resume() {
        if (player == null) return;
        requestPlaybackFocus();
        // We paused while routed to the earpiece (phone was at the ear); resume
        // on the speaker by rebuilding the player there.
        if (resumeOnSpeaker) {
            resumeOnSpeaker = false;
            recreatePlayerForOutput(false, safePosition(), true);
            return;
        }
        try {
            if (!player.isPlaying()) {
                player.start();
                applySpeed();
            }
        } catch (final Exception ignored) { return; }
        updateSessionState(true);
        refreshNotification();
        startPositionTick();
        dispatch(currentMessage, true,
                safePosition(), safeDuration());
    }

    private void seekTo(final long ms) {
        if (player == null) return;
        try {
            final int clamped = (int) Math.max(0, Math.min(ms, player.getDuration()));
            player.seekTo(clamped);
        } catch (final Exception ignored) { return; }
        updateSessionState(player.isPlaying());
        dispatch(currentMessage, isPlaying(),
                safePosition(), safeDuration());
    }

    /** Phone raised to the ear: rewind 1s, route to the earpiece, keep playing.
     *  Idempotent — repeated proximity-near events are ignored. */
    public void onProximityNear() {
        if (player == null || currentMessage == null || earpieceMode) {
            return;
        }
        if (!isPlaying()) {
            return; // only flip to the earpiece while actually playing
        }
        earpieceMode = true;
        resumeOnSpeaker = false;
        long pos = safePosition() - 1000L; // rewind ~1s
        if (pos < 0) {
            pos = 0;
        }
        recreatePlayerForOutput(true, pos, true);
    }

    /** Phone taken away from the ear: pause (the user stopped listening). Pauses
     *  the live earpiece player directly so audio stops immediately; the next
     *  resume rebuilds on the speaker. No-op unless we were in earpiece mode. */
    public void onProximityFar() {
        if (!earpieceMode) {
            return;
        }
        earpieceMode = false;
        resumeOnSpeaker = true;
        pause();
    }

    /** Rebuild the MediaPlayer routed to either the earpiece (voice-comm audio
     *  attributes) or the speaker (music stream), resuming at {@code positionMs}
     *  and either playing or paused. MediaPlayer can't change its output device
     *  after prepare, so we recreate it. */
    private void recreatePlayerForOutput(
            final boolean earpiece, final long positionMs, final boolean play) {
        if (currentMessage == null || xmppService == null) {
            return;
        }
        try {
            releasePlayerOnly();
            player = new MediaPlayer();
            if (earpiece) {
                player.setAudioAttributes(
                        new android.media.AudioAttributes.Builder()
                                .setUsage(
                                        android.media.AudioAttributes
                                                .USAGE_VOICE_COMMUNICATION)
                                .setContentType(
                                        android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                                .setLegacyStreamType(AudioManager.STREAM_VOICE_CALL)
                                .build());
            } else {
                player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            }
            player.setDataSource(
                    xmppService.getFileBackend().getFile(currentMessage).getAbsolutePath());
            player.setOnCompletionListener(mp -> onTrackCompleted());
            player.setOnErrorListener(
                    (mp, what, extra) -> {
                        Log.w(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
                        stopAndCleanup();
                        return true;
                    });
            player.prepare();
            applySpeed();
            if (positionMs > 0 && positionMs < player.getDuration()) {
                player.seekTo((int) positionMs);
            }
            if (play) {
                player.start();
                updateSessionState(true);
                startPositionTick();
            } else {
                updateSessionState(false);
                stopPositionTick();
            }
            refreshNotification();
            dispatch(currentMessage, play, safePosition(), safeDuration());
        } catch (final Exception e) {
            Log.e(TAG, "failed to switch audio output", e);
            stopAndCleanup();
        }
    }

    private void onTrackCompleted() {
        earpieceMode = false;
        playNextOrStop();
    }

    private void playNextOrStop() {
        if (currentConversation == null || currentMessage == null) {
            stopAndCleanup();
            return;
        }
        if (suppressAutoAdvance) {
            stopAndCleanup();
            return;
        }
        final Message next = findNextConsecutiveAudio(currentConversation, currentMessage);
        if (next == null) {
            stopAndCleanup();
            return;
        }
        // Mark the next as played (matches in-chat behaviour). XmppService
        // call updates DB + relays to the web companion.
        if (next.getStatus() == Message.STATUS_RECEIVED && !next.isPlayed()) {
            next.setPlayed(true);
            try { xmppService.updateMessage(next, false); } catch (final Exception ignored) {}
        }
        currentMessage = next;
        // Recompute sender + avatar from the new message so MUC threads
        // where consecutive voice notes come from different participants
        // render correctly in the notification.
        currentSender = resolveSenderName(next);
        currentAvatar = resolveAvatar(next);
        startMediaPlayerForCurrent(0L);
    }

    private @Nullable String resolveSenderName(final Message message) {
        try {
            if (message == null) return null;
            // Canonical display name for the message's author — handles
            // 1:1 (contact display name), MUC (occupant nick / stub
            // user), and outgoing messages.
            return eu.siacs.conversations.utils.UIHelper.getMessageDisplayName(message);
        } catch (final Exception e) {
            return null;
        }
    }

    private @Nullable Bitmap resolveAvatar(final Message message) {
        try {
            if (message == null || xmppService == null) return null;
            final int size = getResources()
                    .getDimensionPixelSize(R.dimen.avatar_on_status_message);
            return xmppService.getAvatarService().get(message, size, false);
        } catch (final Exception e) {
            return null;
        }
    }

    /** Mirror of AudioPlayer's in-chat auto-advance rule: the message
     *  immediately following the current one in the conversation, only
     *  if it is also a downloadable audio file. Any other message type
     *  in between ends the queue.
     *
     *  <p>Queries the database directly rather than reading {@code
     *  conv.getMessages()} — that in-memory list is windowed when the
     *  user taps the notification to jump to the playing voice note
     *  (EXTRA_HIGHLIGHT_MESSAGE → loadMessagesAroundUuid replaces the
     *  list with a slice centred on the highlight). If the playing
     *  note happens to be at the end of that window, the in-memory
     *  view doesn't include the next message at all and auto-advance
     *  silently dies. The DB is authoritative and immune to whatever
     *  the UI's done to the in-memory list.</p> */
    private @Nullable Message findNextConsecutiveAudio(
            final Conversation conv, final Message current) {
        if (xmppService == null) return null;
        final List<Message> after;
        try {
            after = xmppService.databaseBackend.getMessagesAfter(
                    conv, 1, current.getTimeSent());
        } catch (final Exception e) {
            return null;
        }
        if (after == null || after.isEmpty()) return null;
        final Message next = after.get(0);
        if (next == null) return null;
        if (next.getType() != Message.TYPE_FILE && next.getType() != Message.TYPE_IMAGE) return null;
        if (!next.isFileOrImage()) return null;
        final String mime = next.getMimeType();
        if (mime == null || !mime.startsWith("audio/")) return null;
        // Re-anchor onto the in-memory Message instance when the
        // conversation's list happens to contain it, so any UI
        // observers ("isPlaying(message)" comparisons) match by
        // reference / UUID without surprises.
        try {
            final Message inMemory = conv.findMessageWithUuid(next.getUuid());
            if (inMemory != null) return inMemory;
        } catch (final Exception ignored) {}
        return next;
    }

    private void stopAndCleanup() {
        earpieceMode = false;
        resumeOnSpeaker = false;
        abandonPlaybackFocus();
        releasePlayerOnly();
        currentMessage = null;
        currentConversation = null;
        currentAvatar = null;
        currentSender = null;
        updateSessionState(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        dispatch(null, false, 0, 0);
        stopSelf();
    }

    /** Grab transient audio focus so external music/podcasts pause while the
     *  voice note plays. AUDIOFOCUS_GAIN_TRANSIENT pauses (not ducks) others.
     *  Idempotent. */
    private void requestPlaybackFocus() {
        if (hasAudioFocus) {
            return;
        }
        final AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) {
            return;
        }
        final int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            final android.media.AudioAttributes attributes =
                    new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(
                                    android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build();
            audioFocusRequest =
                    new android.media.AudioFocusRequest.Builder(
                                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                            .setAudioAttributes(attributes)
                            .setOnAudioFocusChangeListener(audioFocusListener)
                            .build();
            result = am.requestAudioFocus(audioFocusRequest);
        } else {
            result =
                    am.requestAudioFocus(
                            audioFocusListener,
                            AudioManager.STREAM_MUSIC,
                            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    /** Release audio focus so the paused/finished music can resume. Idempotent. */
    private void abandonPlaybackFocus() {
        if (!hasAudioFocus) {
            return;
        }
        final AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                am.abandonAudioFocusRequest(audioFocusRequest);
            } else {
                am.abandonAudioFocus(audioFocusListener);
            }
        }
        hasAudioFocus = false;
    }

    private void releasePlayerOnly() {
        stopPositionTick();
        if (player != null) {
            try { if (player.isPlaying()) player.stop(); } catch (final Exception ignored) {}
            try { player.release(); } catch (final Exception ignored) {}
            player = null;
        }
    }

    // ===== Notification + MediaSession =====

    private void startForegroundWithNotification() {
        final android.app.Notification notification = buildNotification(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void refreshNotification() {
        final android.app.Notification notification = buildNotification(isPlaying());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Keep the service in foreground state so the OS doesn't
            // kill it when the user pauses for a long time. STOP_FOREGROUND_DETACH
            // is what the "swipeable when paused" pattern uses.
            if (!isPlaying()) {
                stopForeground(STOP_FOREGROUND_DETACH);
            }
        }
        notificationManager.notify(NOTIFICATION_ID, notification);
    }

    private android.app.Notification buildNotification(final boolean playing) {
        final String title = currentSender != null && !currentSender.isEmpty()
                ? currentSender
                : getString(R.string.voice_note_playback_default_title);
        // Android 13+ MediaStyle owns the entire notification template
        // (header is replaced by the output-device chip, body is the
        // seek bar) — setUsesChronometer + setWhen had no visible
        // effect there. The seek bar itself is the smooth visual
        // time indicator; for the exact numerical "0:43" the user can
        // tap the notification to jump into the chat bubble, which
        // we now wire to ACTION_VIEW_CONVERSATION.
        final NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic_24dp)
                .setLargeIcon(currentAvatar)
                .setContentTitle(title)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(playing)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setContentIntent(buildOpenChatIntent())
                .setDeleteIntent(buildPendingAction(ACTION_STOP, 4));
        // Action order matters: compact view shows action 0 only
        // (we anchor that to play/pause via setShowActionsInCompactView).
        // Expanded view shows up to 5; we pack play/pause, speed, and
        // optionally skip-next.
        if (playing) {
            b.addAction(new NotificationCompat.Action(
                    R.drawable.ic_pause_24dp,
                    getString(R.string.pause_audio),
                    buildPendingAction(ACTION_PAUSE, 1)));
        } else {
            b.addAction(new NotificationCompat.Action(
                    R.drawable.ic_play_arrow_24dp,
                    getString(R.string.play_audio),
                    buildPendingAction(ACTION_RESUME, 2)));
        }
        // Speed action: the icon ITSELF reads "1×" / "1.25×" / "1.5×"
        // /  "1.75×" / "2×" via per-speed pre-baked PNGs (see
        // speedIconRes) — pre-Tiramisu MediaStyle reads the action
        // icon, Tiramisu+ reads the PlaybackState custom action; both
        // resolve to the same five drawables.
        b.addAction(new NotificationCompat.Action(
                speedIconRes(currentSpeed),
                speedLabel(currentSpeed),
                buildPendingAction(ACTION_CYCLE_SPEED, 5)));
        b.setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                .setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(0));
        return b.build();
    }

    private static String speedLabel(final float speed) {
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) return SPEED_LABELS[i];
        }
        return "1×";
    }

    /** PlaybackStateCompat.CustomAction only takes an int icon resource
     *  (no Bitmap / runtime drawable), so dynamic-text actions need
     *  one drawable per value. These five pre-baked PNGs let the
     *  speed-cycle action display the current speed as its icon —
     *  what the user sees in the bottom row of the system media
     *  notification. */
    private static int speedIconRes(final float speed) {
        if (Math.abs(speed - 1.0f)  < 0.01f) return R.drawable.ic_speed_1x_24dp;
        if (Math.abs(speed - 1.25f) < 0.01f) return R.drawable.ic_speed_125x_24dp;
        if (Math.abs(speed - 1.5f)  < 0.01f) return R.drawable.ic_speed_15x_24dp;
        if (Math.abs(speed - 1.75f) < 0.01f) return R.drawable.ic_speed_175x_24dp;
        if (Math.abs(speed - 2.0f)  < 0.01f) return R.drawable.ic_speed_2x_24dp;
        return R.drawable.ic_speed_1x_24dp;
    }

    private PendingIntent buildPendingAction(final String action, final int requestCode) {
        final Intent intent = new Intent(this, VoiceNotePlaybackService.class)
                .setAction(action);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent buildOpenChatIntent() {
        // Mirrors NotificationService.createContentIntent exactly —
        // ACTION_VIEW_CONVERSATION + EXTRA_CONVERSATION, no extra
        // Intent.FLAG_ACTIVITY_* flags. ConversationsActivity is
        // launchMode="singleTask", and adding NEW_TASK | CLEAR_TOP
        // here broke the routing through onCreate's isViewOrShareIntent
        // → pendingViewIntent → processViewIntent path; the chat
        // refused to open and the user landed on the app's launcher
        // screen instead. The per-conversation request code keeps the
        // PendingIntent cache from cross-binding when consecutive
        // voice notes span different chats.
        final Intent intent = new Intent(this, ConversationsActivity.class);
        intent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
        if (currentConversation != null) {
            intent.putExtra(ConversationsActivity.EXTRA_CONVERSATION,
                    currentConversation.getUuid());
        }
        // Land the user on the playing voice note (not the live tail).
        // Same EXTRA_HIGHLIGHT_MESSAGE wiring SearchActivity /
        // MediaBrowserActivity / MediaViewerActivity use — consumed by
        // ConversationFragment.processExtras which calls
        // xmppService.loadMessagesAroundUuid + scrollToMessage and
        // also suppresses the "rejoin latest messages" tail snap so
        // the scroll position survives the activity transition.
        if (currentMessage != null) {
            intent.putExtra(ConversationsActivity.EXTRA_HIGHLIGHT_MESSAGE,
                    currentMessage.getUuid());
        }
        final int requestCode = currentConversation == null
                ? 0
                : currentConversation.getUuid().hashCode();
        return PendingIntent.getActivity(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void updateSessionState(final boolean playing) {
        if (session == null) return;
        final MediaMetadataCompat.Builder meta = new MediaMetadataCompat.Builder();
        meta.putString(MediaMetadataCompat.METADATA_KEY_TITLE,
                currentSender != null ? currentSender
                        : getString(R.string.voice_note_playback_default_title));
        if (currentAvatar != null) {
            meta.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, currentAvatar);
            meta.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, currentAvatar);
        }
        meta.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, safeDuration());
        session.setMetadata(meta.build());

        // No ACTION_SKIP_TO_NEXT: the user wanted the bottom-right slot
        // freed up; the time-as-icon idea isn't achievable (custom-action
        // icons must be compile-time int res, not per-second bitmaps),
        // so the live timer goes in the header chronometer instead and
        // auto-advance still runs on track completion regardless.
        final long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_SEEK_TO
                | PlaybackStateCompat.ACTION_STOP;
        final int state = playing
                ? PlaybackStateCompat.STATE_PLAYING
                : PlaybackStateCompat.STATE_PAUSED;
        final PlaybackStateCompat.Builder psb = new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, safePosition(), currentSpeed, SystemClock.elapsedRealtime());
        // The system's MediaStyle UI on Android 13+ renders extra
        // controls from PlaybackState custom actions, NOT from
        // NotificationCompat.Action — which is why the speed button
        // wasn't showing up before. The speed icon itself carries
        // the current speed text ("1×", "1.25×", …) so the user can
        // read the speed at a glance.
        psb.addCustomAction(
                new PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_ACTION_CYCLE_SPEED,
                        speedLabel(currentSpeed),
                        speedIconRes(currentSpeed)).build());
        // Explicit close-and-dismiss button. The deleteIntent already
        // covers the swipe-away-while-paused gesture; this gives the
        // user an always-tappable [X] that stops playback and removes
        // the notification in one motion, no swipe required.
        psb.addCustomAction(
                new PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_ACTION_DISMISS,
                        getString(R.string.voice_note_playback_close),
                        R.drawable.ic_close_24dp).build());
        session.setPlaybackState(psb.build());
    }

    // ===== Position tick =====

    private void startPositionTick() {
        stopPositionTick();
        positionTick = new Runnable() {
            @Override
            public void run() {
                if (!isPlaying()) return;
                final long pos = safePosition();
                final long dur = safeDuration();
                // No notification re-issue here — the system extrapolates
                // the seek bar / time label from the PlaybackState we
                // already set at play/pause/seek time. Re-issuing the
                // notification at this rate caused the visible
                // cross-fade flicker on each tick.
                dispatch(currentMessage, true, pos, dur);
                handler.postDelayed(this, POSITION_TICK_MS);
            }
        };
        handler.postDelayed(positionTick, POSITION_TICK_MS);
    }

    private void stopPositionTick() {
        if (positionTick != null) {
            handler.removeCallbacks(positionTick);
            positionTick = null;
        }
    }

    // ===== Public accessors for AudioPlayer / UI =====

    public boolean isPlaying() {
        try { return player != null && player.isPlaying(); }
        catch (final Exception e) { return false; }
    }

    public @Nullable Message getCurrentMessage() { return currentMessage; }

    public long safePosition() {
        try { return player == null ? 0L : player.getCurrentPosition(); }
        catch (final Exception e) { return 0L; }
    }

    public long safeDuration() {
        try { return player == null ? 0L : Math.max(1L, player.getDuration()); }
        catch (final Exception e) { return 0L; }
    }

    public float getSpeed() { return currentSpeed; }

    public void setSpeed(final float speed) {
        currentSpeed = speed;
        applySpeed();
        updateSessionState(isPlaying());
    }
}
