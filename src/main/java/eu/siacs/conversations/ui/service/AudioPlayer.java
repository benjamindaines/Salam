package eu.siacs.conversations.ui.service;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.widget.Toast;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import android.media.PlaybackParams;
import android.preference.PreferenceManager;

import com.google.android.material.button.MaterialButton;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.MediaPlayer;
import eu.siacs.conversations.services.VoiceNotePlaybackService;
import eu.siacs.conversations.ui.ConversationsActivity;
import eu.siacs.conversations.ui.adapter.MessageAdapter;
import eu.siacs.conversations.ui.util.PendingItem;
import eu.siacs.conversations.ui.widget.WaveformView;
import eu.siacs.conversations.utils.TimeFrameUtils;
import eu.siacs.conversations.utils.WeakReferenceSet;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Chat-row voice-note UI. The actual MediaPlayer lives in {@link
 * VoiceNotePlaybackService} so playback continues after the user
 * closes the chat or swipes the app from recents (and to drive the
 * media-style notification). This class is the thin client: clicking
 * play/pause/seek dispatches Intents to the service, and the bubble
 * UI is repainted from the service's {@link
 * VoiceNotePlaybackService.Listener} callbacks.
 *
 * <p>The {@link #startExternalPlayback startExternalPlayback} /
 * {@link #stopExternalPlayback} entrypoints still hold a MediaPlayer
 * locally — they exist for the media-gallery {@code AudioListAdapter}
 * which doesn't need a foreground notification. Starting an external
 * playback session stops the service so the two paths can't double
 * up. While external playback is active, the same {@code isPlaying}
 * /  {@code getCurrentlyPlayingMessage} accessors continue to report
 * the externally-playing message.</p>
 */
public class AudioPlayer
        implements View.OnClickListener,
                MediaPlayer.OnCompletionListener,
                Runnable,
                SensorEventListener,
                VoiceNotePlaybackService.Listener {

    private static final int REFRESH_INTERVAL = 250;
    private static final Object LOCK = new Object();
    private static final String PREF_PLAYBACK_SPEED = "audio_playback_speed";
    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
    private static final String[] SPEED_LABELS = {"1×", "1.25×", "1.5×", "1.75×", "2×"};

    // ====== Service-owned playback cache (written ONLY by onVoicePlaybackChanged) ======
    private static volatile Message servicePlayingMessage = null;
    private static volatile boolean servicePlaying = false;
    private static volatile long servicePositionMs = 0L;
    private static volatile long serviceDurationMs = 0L;

    // ====== External playback (media gallery; not foreground-noticeable) ======
    private static MediaPlayer externalPlayer = null;
    private static Message externalMessage = null;

    /**
     * True after we (the app) explicitly paused the player — used as
     * an "authoritative paused" flag so the play/pause icon doesn't
     * flip half-a-second late waiting for {@code isPlaying()} to settle.
     * Cleared back to false at every resume / start / release point.
     */
    private static volatile boolean externallyPaused = false;
    private static volatile long externallyPausedTime = 0;
    private static final long SPEED_LINGER_AFTER_PAUSE_MS = 3000L;
    private static Runnable externalPauseLingerRunnable = null;
    private static String speedTappedMessageUuid = null;
    private static long speedTappedTime = 0;
    // After playback ends, the speed pill lingers this long from the user's LAST
    // speed change (tap or 'p' shortcut) before flipping back to the avatar; each
    // change resets it. While playing or paused the pill is shown unconditionally.
    private static final long SPEED_SHOW_DURATION_MS = 2000;
    private static Runnable speedHideRunnable = null;
    private static PowerManager.WakeLock wakeLock;
    private static float currentSpeed = 1.0f;
    private final MessageAdapter messageAdapter;
    private final WeakReferenceSet<ViewGroup> audioPlayerLayouts = new WeakReferenceSet<>();
    private final SensorManager sensorManager;
    private final Sensor proximitySensor;
    private final PendingItem<WeakReference<MaterialButton>> pendingOnClickView =
            new PendingItem<>();

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler();

    private static boolean isSameMessage(final Message a, final Message b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.getUuid().equals(b.getUuid());
    }

    /** True if {@code message} is the one currently being played —
     *  either by the foreground service (chat bubble path) or by the
     *  media-gallery external player. */
    public static boolean isPlaying(final Message message) {
        synchronized (LOCK) {
            if (servicePlaying && isSameMessage(message, servicePlayingMessage)) return true;
            try {
                if (externalPlayer != null && externalPlayer.isPlaying()
                        && isSameMessage(message, externalMessage)) return true;
            } catch (final Exception ignored) {}
            return false;
        }
    }

    public static Message getCurrentlyPlayingMessage() {
        synchronized (LOCK) {
            if (servicePlayingMessage != null) return servicePlayingMessage;
            return externalMessage;
        }
    }

    /** True when {@code message} is the note the player currently has loaded —
     *  whether it's actively playing OR paused. Unlike {@link #isPlaying}, this
     *  stays true while paused, so ←/→ seeking works on a paused note too. */
    public static boolean isCurrent(final Message message) {
        synchronized (LOCK) {
            return isSameMessage(message, getCurrentlyPlayingMessage());
        }
    }

    /** Called by the media gallery when it wants to take over playback
     *  with its own MediaPlayer instance. Stops the foreground service
     *  so we don't end up with two streams playing at once. */
    public static void startExternalPlayback(MediaPlayer mp, Message message) {
        // Stop any service-owned playback first.
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null) {
            final Context ctx = svc.getApplicationContext();
            try {
                ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                        .setAction(VoiceNotePlaybackService.ACTION_STOP));
            } catch (final Exception ignored) {}
        }
        synchronized (LOCK) {
            if (externalPlayer != null) {
                try {
                    if (externalPlayer.isPlaying()) externalPlayer.stop();
                    externalPlayer.release();
                } catch (final Exception ignored) {}
            }
            externalPlayer = mp;
            externalMessage = message;
            externallyPaused = false;
        }
    }

    /**
     * Tracks the most recently-attached AudioPlayer so static callers
     * (e.g., the voice-recording widget) can route through instance
     * helpers — stopping the UI refresher, flipping the play/pause
     * icon — instead of just poking the underlying player and leaving
     * the layout state stale.
     */
    private static AudioPlayer currentInstance;

    /**
     * Pause the currently-playing voice note (if any) — same effect as
     * the user tapping the pause button on the bubble. Routes through
     * the foreground service for service-owned playback; pauses the
     * external MediaPlayer for the gallery path.
     */
    public static void pauseCurrentIfPlaying() {
        final AudioPlayer instance;
        synchronized (LOCK) {
            instance = currentInstance;
        }
        // Service path
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null && svc.isPlaying()) {
            final Context ctx = svc.getApplicationContext();
            try {
                ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                        .setAction(VoiceNotePlaybackService.ACTION_PAUSE));
            } catch (final Exception ignored) {}
            if (instance != null) {
                instance.handler.post(instance::syncAllLayouts);
            }
            return;
        }
        // External path
        synchronized (LOCK) {
            if (externalPlayer != null) {
                try {
                    if (externalPlayer.isPlaying()) externalPlayer.pause();
                } catch (final Exception ignored) {}
            }
        }
    }

    public static void stopExternalPlayback() {
        synchronized (LOCK) {
            if (externalPlayer != null) {
                try {
                    if (externalPlayer.isPlaying()) externalPlayer.stop();
                    externalPlayer.release();
                } catch (final Exception ignored) {}
                externalPlayer = null;
            }
            externalMessage = null;
            externallyPaused = false;
        }
    }

    public static float getCurrentSpeed() {
        return currentSpeed;
    }

    /** Seek the currently-playing voice note by {@code deltaMs} (negative to
     *  rewind), clamped to the clip. Returns true if a seek was dispatched. */
    public static boolean seekRelative(final Context context, final long deltaMs) {
        synchronized (LOCK) {
            // Service path (chat bubble playback). Works while PAUSED too (not just
            // while servicePlaying) — the service seeks the paused MediaPlayer and
            // dispatches the new position, so ←/→ scrubs a paused note as well.
            if (servicePlayingMessage != null && serviceDurationMs > 0) {
                long target = servicePositionMs + deltaMs;
                target = Math.max(0L, Math.min(serviceDurationMs, target));
                try {
                    final Context ctx = context.getApplicationContext();
                    ctx.startService(
                            new Intent(ctx, VoiceNotePlaybackService.class)
                                    .setAction(VoiceNotePlaybackService.ACTION_SEEK)
                                    .putExtra(VoiceNotePlaybackService.EXTRA_SEEK_MS, target));
                } catch (final Exception ignored) {
                }
                return true;
            }
            // External path
            if (externalPlayer != null) {
                try {
                    final int duration = externalPlayer.getDuration();
                    final int pos = externalPlayer.getCurrentPosition();
                    int target = (int) (pos + deltaMs);
                    target = Math.max(0, Math.min(duration, target));
                    externalPlayer.seekTo(target);
                    return true;
                } catch (final Exception ignored) {
                }
            }
            return false;
        }
    }

    public AudioPlayer(MessageAdapter adapter) {
        final Context context = adapter.getContext();
        this.messageAdapter = adapter;
        synchronized (LOCK) {
            currentInstance = this;
        }
        currentSpeed = PreferenceManager.getDefaultSharedPreferences(context)
                .getFloat(PREF_PLAYBACK_SPEED, 1.0f);
        this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        this.proximitySensor =
                this.sensorManager == null
                        ? null
                        : this.sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        initializeProximityWakeLock(context);
        // Register as listener so the bubble repaints whenever service
        // state changes (play/pause/track-change/position-tick). If a
        // playback session is already in progress (chat re-opened mid-
        // play) seed the cache from the live service so the bubble
        // shows correct state without waiting for the next tick.
        VoiceNotePlaybackService.addListener(this);
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null) {
            servicePlayingMessage = svc.getCurrentMessage();
            servicePlaying = svc.isPlaying();
            servicePositionMs = svc.safePosition();
            serviceDurationMs = svc.safeDuration();
        }
    }

    private static String formatTime(final int ms) {
        return TimeFrameUtils.formatElapsedTime(ms, false);
    }

    private void initializeProximityWakeLock(Context context) {
        synchronized (AudioPlayer.LOCK) {
            if (AudioPlayer.wakeLock == null) {
                final PowerManager powerManager =
                        (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                AudioPlayer.wakeLock =
                        powerManager == null
                                ? null
                                : powerManager.newWakeLock(
                                        PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                                        AudioPlayer.class.getSimpleName());
                if (AudioPlayer.wakeLock != null) {
                    AudioPlayer.wakeLock.setReferenceCounted(false);
                }
            }
        }
    }

    // ==================== Init (called by adapter on bind) ====================

    public void init(ViewGroup audioPlayer, Message message) {
        init(audioPlayer, message, false);
    }

    public void init(ViewGroup audioPlayer, Message message, boolean quote) {
        synchronized (AudioPlayer.LOCK) {
            audioPlayer.setTag(message);
            final var viewHolder = quote
                    ? ViewHolder.getQuote(audioPlayer)
                    : ViewHolder.get(audioPlayer);
            // view == fetch: the quoted player's avatar is smaller than the main one
            final int audioAvatarDimen =
                    quote ? R.dimen.quote_audio_avatar_size : R.dimen.audio_avatar_size;
            eu.siacs.conversations.ui.util.AvatarWorkerTask.loadAvatar(
                    message, viewHolder.audioAvatar, audioAvatarDimen);
            try {
                final var file = messageAdapter.getFileBackend().getFile(message);
                viewHolder.waveformView.setAudioFile(file);
            } catch (final Exception e) {
                Log.d(Config.LOGTAG, "could not load waveform", e);
            }
            // Setup colors and listeners
            MessageAdapter.setTextColor(viewHolder.runtime, viewHolder.bubbleColor);
            MessageAdapter.setTextColor(viewHolder.speedButton, viewHolder.bubbleColor);
            final android.content.res.ColorStateList bubbleColorStateList =
                    MessageAdapter.bubbleToOnSurfaceColorStateList(
                            viewHolder.waveformView, viewHolder.bubbleColor);
            final int playedColor = bubbleColorStateList.getDefaultColor();
            final int unplayedColor = androidx.core.graphics.ColorUtils.setAlphaComponent(playedColor, 0x66);
            viewHolder.waveformView.setColors(playedColor, unplayedColor);
            viewHolder.playPause.setIconTint(bubbleColorStateList);
            viewHolder.playPause.setStrokeColor(bubbleColorStateList);
            viewHolder.playPause.setOnClickListener(this);
            viewHolder.speedButton.setText(getSpeedLabel(currentSpeed));
            viewHolder.speedButton.setOnClickListener(v -> cycleSpeed(viewHolder));
            viewHolder.speedButton.getBackground().setTint(0x407E7E7E);
            viewHolder.waveformView.setOnSeekListener(seekProgress -> {
                synchronized (AudioPlayer.LOCK) {
                    // Service path
                    if (isSameMessage(message, servicePlayingMessage)
                            && serviceDurationMs > 0) {
                        final long target = Math.round(serviceDurationMs * seekProgress);
                        final Context ctx = viewHolder.waveformView.getContext()
                                .getApplicationContext();
                        try {
                            ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                                    .setAction(VoiceNotePlaybackService.ACTION_SEEK)
                                    .putExtra(VoiceNotePlaybackService.EXTRA_SEEK_MS, target));
                        } catch (final Exception ignored) {}
                        return;
                    }
                    // External path
                    if (externalPlayer != null
                            && isSameMessage(message, externalMessage)) {
                        try {
                            final int duration = externalPlayer.getDuration();
                            externalPlayer.seekTo(Math.round(duration * seekProgress));
                        } catch (final Exception ignored) {}
                    }
                }
            });
            // Always register so play/pause/refresh reaches every visible layout
            this.audioPlayerLayouts.addWeakReferenceTo(audioPlayer);
            // Set correct visual state for this layout
            syncLayout(audioPlayer, viewHolder, message);
            // If this message is playing, make sure refresher is running
            if (isSameMessage(message, getCurrentlyPlayingMessage()) && isAnythingPlaying()) {
                stopRefresher(true);
            }
        }
    }

    private static boolean isAnythingPlaying() {
        if (servicePlaying) return true;
        try {
            return externalPlayer != null && externalPlayer.isPlaying();
        } catch (final Exception e) {
            return false;
        }
    }

    // ==================== Single source of truth for layout state ====================

    /**
     * Sync one layout to the current playback state.
     */
    private void syncLayout(ViewGroup layout, ViewHolder vh, Message message) {
        final Message current = getCurrentlyPlayingMessage();
        final boolean isCurrent = isSameMessage(message, current);
        final boolean showSpeedBtn;
        if (isCurrent && current != null) {
            // Trust the cached state (servicePlaying / externalPlayer.isPlaying())
            // ANDed with externallyPaused so we don't briefly show "playing" while
            // a just-issued pause is still propagating.
            final boolean playing = isAnythingPlaying() && !externallyPaused;
            // Current note → always show the playback pill, whether it's playing,
            // paused, or just loaded. It must never flip to the avatar while it's
            // the live note; the 2s post-end linger is handled in the else below.
            showSpeedBtn = true;
            // Live-sync the playhead + time for the current note in BOTH play and
            // pause (not just the periodic refresher) — so opening the chat
            // mid-play lands the head correctly, AND ←/→ seeking is reflected
            // immediately while paused.
            if (servicePlayingMessage != null && serviceDurationMs > 0) {
                vh.waveformView.setProgress((float) servicePositionMs / serviceDurationMs);
                vh.runtime.setText(formatTime((int) servicePositionMs));
            }
            vh.playPause.setIconResource(
                    playing ? R.drawable.ic_pause_24dp : R.drawable.ic_play_rounded_24dp);
            vh.playPause.setContentDescription(vh.playPause.getContext().getString(
                    playing ? R.string.pause_audio : R.string.play_audio));
            vh.waveformView.setSeekEnabled(true);
        } else {
            showSpeedBtn = message != null
                    && speedTappedMessageUuid != null
                    && message.getUuid().equals(speedTappedMessageUuid);
            vh.playPause.setIconResource(R.drawable.ic_play_rounded_24dp);
            vh.playPause.setContentDescription(
                    vh.playPause.getContext().getString(R.string.play_audio));
            if (message != null) {
                vh.runtime.setText(formatTime(message.getFileParams().runtime));
            }
            vh.waveformView.setProgress(0f);
            vh.waveformView.setSeekEnabled(false);
        }
        if (showSpeedBtn) {
            vh.showSpeed();
            vh.speedButton.setText(getSpeedLabel(currentSpeed));
        } else {
            vh.showAvatar();
        }
        if (message != null) {
            final int colorRes;
            if (message.getStatus() == Message.STATUS_RECEIVED) {
                colorRes = message.isPlayed()
                        ? R.color.blue500
                        : R.color.md_theme_light_primary;
            } else {
                colorRes = R.color.blue500;
            }
            vh.waveformView.setPlayheadColor(
                    ContextCompat.getColor(vh.waveformView.getContext(), colorRes));
        } else {
            vh.waveformView.setPlayheadColor(0);
        }
    }

    /**
     * Sync ALL registered layouts to the current playback state.
     */
    private void syncAllLayouts() {
        for (WeakReference<ViewGroup> ref : audioPlayerLayouts) {
            final ViewGroup layout = ref.get();
            if (layout == null) continue;
            final ViewHolder vh =
                    (ViewHolder) layout.getTag(R.id.TAG_AUDIO_PLAYER_VIEW_HOLDER);
            if (vh == null || vh.playPause == null) continue;
            final Message message = (Message) layout.getTag();
            syncLayout(layout, vh, message);
        }
    }

    // ==================== Click handling ====================

    private volatile boolean playingFromQuote;

    @Override
    public void onClick(View v) {
        if (v.getId() == R.id.play_pause || v.getId() == R.id.quote_play_pause) {
            playingFromQuote = v.getId() == R.id.quote_play_pause;
            synchronized (LOCK) {
                startStop((MaterialButton) v);
            }
        }
    }

    private void startStop(final MaterialButton playPause) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(
                                messageAdapter.getActivity(),
                                Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
            pendingOnClickView.push(new WeakReference<>(playPause));
            ActivityCompat.requestPermissions(
                    messageAdapter.getActivity(),
                    new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    ConversationsActivity.REQUEST_PLAY_PAUSE);
            return;
        }
        initializeProximityWakeLock(playPause.getContext());
        final ViewGroup audioPlayer = (ViewGroup) playPause.getParent();
        final Message message = (Message) audioPlayer.getTag();
        this.audioPlayerLayouts.addWeakReferenceTo(audioPlayer);

        final boolean alreadyPlayingThis =
                isSameMessage(message, servicePlayingMessage) && servicePlaying;
        if (!alreadyPlayingThis
                && message != null
                && message.getStatus() == Message.STATUS_RECEIVED
                && !message.isPlayed()) {
            message.setPlayed(true);
            final var activity = messageAdapter.getActivity();
            if (activity instanceof eu.siacs.conversations.ui.XmppActivity xa
                    && xa.xmppConnectionService != null) {
                xa.xmppConnectionService.updateMessage(message, false);
            }
        }

        if (isSameMessage(message, servicePlayingMessage)) {
            // Same message — toggle play/pause via the service
            final Context ctx = playPause.getContext().getApplicationContext();
            if (servicePlaying) {
                externallyPaused = true;
                externallyPausedTime = android.os.SystemClock.elapsedRealtime();
                messageAdapter.flagScreenOff();
                stopRefresher(false);
                if (externalPauseLingerRunnable != null) {
                    handler.removeCallbacks(externalPauseLingerRunnable);
                }
                externalPauseLingerRunnable = () -> {
                    externalPauseLingerRunnable = null;
                    syncAllLayouts();
                };
                handler.postDelayed(externalPauseLingerRunnable, SPEED_LINGER_AFTER_PAUSE_MS);
                try {
                    ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                            .setAction(VoiceNotePlaybackService.ACTION_PAUSE));
                } catch (final Exception ignored) {}
            } else {
                externallyPaused = false;
                if (externalPauseLingerRunnable != null) {
                    handler.removeCallbacks(externalPauseLingerRunnable);
                    externalPauseLingerRunnable = null;
                }
                messageAdapter.flagScreenOn();
                stopRefresher(true);
                warnIfVolumeMuted(ctx);
                try {
                    ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                            .setAction(VoiceNotePlaybackService.ACTION_RESUME));
                } catch (final Exception ignored) {}
            }
        } else {
            // Different message — clear leftover linger and ask the
            // service to play it.
            speedTappedMessageUuid = null;
            if (speedHideRunnable != null) {
                handler.removeCallbacks(speedHideRunnable);
                speedHideRunnable = null;
            }
            warnIfVolumeMuted(playPause.getContext());
            play(message);
        }
        syncAllLayouts();
    }

    /** Warn (but don't block — normal notes can be replayed) when the user
     *  starts a voice note while the media volume is muted, so silence isn't
     *  mistaken for a playback failure. */
    private void warnIfVolumeMuted(final Context context) {
        if (context == null) return;
        final AudioManager am =
                (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            Toast.makeText(context, R.string.voice_volume_muted, Toast.LENGTH_SHORT).show();
        }
    }

    public void startStopPending() {
        final var reference = pendingOnClickView.pop();
        if (reference != null) {
            var imageButton = reference.get();
            if (imageButton != null) {
                startStop(imageButton);
            }
        }
    }

    // ==================== Playback ====================

    private boolean play(Message message) {
        if (message == null || messageAdapter == null) return false;
        externallyPaused = false;
        speedTappedMessageUuid = null;
        if (speedHideRunnable != null) {
            handler.removeCallbacks(speedHideRunnable);
            speedHideRunnable = null;
        }
        if (externalPauseLingerRunnable != null) {
            handler.removeCallbacks(externalPauseLingerRunnable);
            externalPauseLingerRunnable = null;
        }
        final var activity = messageAdapter.getActivity();
        if (activity == null) return false;
        final String convUuid = message.getConversation() == null
                ? null
                : message.getConversation().getUuid();
        if (convUuid == null) return false;
        final Context ctx = activity.getApplicationContext();
        final Intent intent = new Intent(ctx, VoiceNotePlaybackService.class)
                .setAction(VoiceNotePlaybackService.ACTION_PLAY)
                .putExtra(VoiceNotePlaybackService.EXTRA_MESSAGE_UUID, message.getUuid())
                .putExtra(VoiceNotePlaybackService.EXTRA_CONVERSATION_UUID, convUuid)
                .putExtra(VoiceNotePlaybackService.EXTRA_SENDER_NAME, resolveSenderName(message))
                .putExtra(VoiceNotePlaybackService.EXTRA_PLAYBACK_SPEED, currentSpeed)
                .putExtra(VoiceNotePlaybackService.EXTRA_SUPPRESS_AUTO_ADVANCE,
                        playingFromQuote);
        final Bitmap avatar = resolveAvatar(message);
        if (avatar != null) {
            intent.putExtra(VoiceNotePlaybackService.EXTRA_AVATAR_BITMAP, avatar);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not start VoiceNotePlaybackService", e);
            return false;
        }
        // Optimistic cache update — paints the pause icon and primes
        // the seekbar at 0 immediately, instead of waiting the few
        // hundred milliseconds for the service's first dispatch to
        // round-trip back. If the service then fails to start, its
        // error path dispatches null and the UI corrects itself.
        synchronized (LOCK) {
            servicePlayingMessage = message;
            servicePlaying = true;
            servicePositionMs = 0L;
            final int runtime = message.getFileParams() == null
                    ? 0 : message.getFileParams().runtime;
            serviceDurationMs = Math.max(runtime, serviceDurationMs);
        }
        messageAdapter.flagScreenOn();
        stopRefresher(true);
        syncAllLayouts();
        return true;
    }

    private @Nullable String resolveSenderName(final Message message) {
        try {
            // Same canonical resolver UI elsewhere uses — handles 1:1,
            // MUC occupant nicks, and outgoing self-name correctly.
            return eu.siacs.conversations.utils.UIHelper.getMessageDisplayName(message);
        } catch (final Exception e) {
            return null;
        }
    }

    private @Nullable Bitmap resolveAvatar(final Message message) {
        try {
            final var activity = messageAdapter.getActivity();
            if (!(activity instanceof eu.siacs.conversations.ui.XmppActivity xa)) return null;
            if (xa.xmppConnectionService == null) return null;
            final int size = activity.getResources()
                    .getDimensionPixelSize(R.dimen.avatar_on_conversation_overview);
            return xa.xmppConnectionService.getAvatarService().get(message, size, false);
        } catch (final Exception e) {
            return null;
        }
    }

    // ==================== Service Listener ====================

    @Override
    public void onVoicePlaybackChanged(final @Nullable Message message,
                                       final boolean playing,
                                       final long positionMs,
                                       final long durationMs) {
        final Message previous;
        synchronized (LOCK) {
            previous = servicePlayingMessage;
            final boolean trackChanged =
                    (servicePlayingMessage == null) != (message == null)
                            || (message != null && !isSameMessage(servicePlayingMessage, message));
            servicePlayingMessage = message;
            servicePlaying = playing;
            servicePositionMs = positionMs;
            serviceDurationMs = durationMs;
            if (trackChanged || !playing) {
                externallyPaused = false;
            }
            if (trackChanged) {
                if (message == null && speedTappedMessageUuid != null) {
                    // Playback ENDED (not switched to another track) and the user
                    // had changed the speed: let the pill linger 2s from their
                    // last change before snapping to the avatar, instead of
                    // clearing it instantly. The keyboard 'p' / pill tap can keep
                    // refreshing it during that window.
                    scheduleSpeedHide();
                } else {
                    // Switched to a different track (auto-advance) → drop the old
                    // pill now.
                    speedTappedMessageUuid = null;
                    if (speedHideRunnable != null) {
                        handler.removeCallbacks(speedHideRunnable);
                        speedHideRunnable = null;
                    }
                }
            }
            // Mirror the service's speed back into our static so cycling
            // via the notification immediately updates the bubble's
            // speed-label, not just the next time a bubble is rebound.
            final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
            if (svc != null) {
                final float svcSpeed = svc.getSpeed();
                if (Math.abs(svcSpeed - currentSpeed) > 0.01f) {
                    currentSpeed = svcSpeed;
                }
            }
        }
        // The service callback can fire on the main thread already (it's
        // posted from a main-loop Handler) but route through our handler
        // anyway so we don't block its dispatch loop if the UI work is
        // mid-render.
        handler.post(() -> {
            syncAllLayouts();
            // Start/stop proximity (earpiece + screen-off) tracking to match
            // whether a voice note is currently playing.
            updateProximityTracking();
            // Auto-advanced to a different voice note → let the keyboard
            // highlight follow the playing track.
            final boolean changed = (previous == null) != (message == null)
                    || (message != null && !isSameMessage(previous, message));
            if (changed && message != null && messageAdapter != null) {
                messageAdapter.dispatchPlayingTrackChanged(
                        previous == null ? null : previous.getUuid(), message.getUuid());
            }
        });
    }

    // ==================== Completion & stop ====================

    @Override
    public void onCompletion(android.media.MediaPlayer mediaPlayer) {
        // The service owns chat-bubble playback and handles its own
        // completion / auto-advance. This implementation only matters
        // for the external (gallery) MediaPlayer that's piped through
        // AudioPlayer.startExternalPlayback.
        synchronized (AudioPlayer.LOCK) {
            stopRefresher(false);
            if (externalPlayer == mediaPlayer) {
                externalMessage = null;
                externalPlayer = null;
                externallyPaused = false;
            }
            try { mediaPlayer.release(); } catch (final Exception ignored) {}
            messageAdapter.flagScreenOff();
            releaseProximityWakeLock();
            if (sensorManager != null) sensorManager.unregisterListener(this);
            syncAllLayouts();
        }
    }

    /**
     * Called from fragment lifecycle (onStop, conversation switch).
     * Intentionally does NOT stop the foreground service — the user
     * requirement is that voice-note playback survives leaving the
     * chat. Only the external (gallery) MediaPlayer is released here.
     * The service is torn down by its own ACTION_STOP / auto-advance
     * end-of-queue path.
     */
    public void stop() {
        synchronized (AudioPlayer.LOCK) {
            stopRefresher(false);
            if (externalPlayer != null) {
                try {
                    if (externalPlayer.isPlaying()) externalPlayer.stop();
                    externalPlayer.release();
                } catch (final Exception ignored) {}
                externalPlayer = null;
                externalMessage = null;
            }
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
            wakeLock = null;
            syncAllLayouts();
        }
    }

    // ==================== Refresh loop ====================

    private void stopRefresher(boolean runOnceMore) {
        this.handler.removeCallbacks(this);
        if (runOnceMore) {
            this.handler.post(this);
        }
    }

    @Override
    public void run() {
        synchronized (AudioPlayer.LOCK) {
            final Message currentMsg = getCurrentlyPlayingMessage();
            if (currentMsg == null) return;
            final int current;
            final int duration;
            final boolean stillPlaying;
            if (servicePlayingMessage != null) {
                current = (int) servicePositionMs;
                duration = (int) serviceDurationMs;
                stillPlaying = servicePlaying;
            } else if (externalPlayer != null) {
                try {
                    current = externalPlayer.getCurrentPosition();
                    duration = externalPlayer.getDuration();
                    stillPlaying = externalPlayer.isPlaying();
                } catch (final Exception e) {
                    return;
                }
            } else {
                return;
            }
            boolean renew = false;
            for (WeakReference<ViewGroup> ref : audioPlayerLayouts) {
                final ViewGroup layout = ref.get();
                if (layout == null || layout.getVisibility() != View.VISIBLE) continue;
                final Message message = (Message) layout.getTag();
                if (!isSameMessage(message, currentMsg)) continue;
                final ViewHolder vh =
                        (ViewHolder) layout.getTag(R.id.TAG_AUDIO_PLAYER_VIEW_HOLDER);
                if (vh == null || vh.waveformView == null) continue;
                vh.waveformView.setProgress(
                        duration > 0 ? (float) current / duration : 1.0f);
                vh.runtime.setText(formatTime(current));
                renew = true;
            }
            if (renew && stillPlaying) {
                handler.postDelayed(this, REFRESH_INTERVAL);
            }
        }
    }

    // ==================== Proximity sensor ====================

    /** Subscribe to the proximity sensor and hold the screen-off wake lock
     *  while a voice note is playing (service or gallery), so raising the phone
     *  to the ear turns the screen off and routes audio to the earpiece. */
    private void startProximityTracking() {
        if (sensorManager != null && proximitySensor != null) {
            sensorManager.registerListener(
                    this, proximitySensor, SensorManager.SENSOR_DELAY_NORMAL);
        }
        synchronized (AudioPlayer.LOCK) {
            if (wakeLock != null && !wakeLock.isHeld()) {
                try {
                    wakeLock.acquire();
                } catch (final Exception ignored) {
                }
            }
        }
    }

    private void stopProximityTracking() {
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        releaseProximityWakeLock();
    }

    /** Register/unregister proximity tracking to match the current playback
     *  state. Called from the service playback listener. */
    private void updateProximityTracking() {
        final boolean active;
        synchronized (AudioPlayer.LOCK) {
            active = (servicePlaying && servicePlayingMessage != null)
                    || externalPlayer != null;
        }
        if (active) {
            startProximityTracking();
        } else {
            stopProximityTracking();
        }
    }

    /** Whether audio is currently routed to headphones (wired or Bluetooth).
     *  When it is, raise-to-ear makes no sense — covering the proximity sensor
     *  must NOT switch the output to the earpiece, and uncovering must NOT pause
     *  playback. Re-checked on every sensor event so plugging/unplugging mid-
     *  playback is handled. */
    private boolean isHeadsetConnected() {
        final Context context = messageAdapter == null ? null : messageAdapter.getContext();
        if (context == null) return false;
        final AudioManager am =
                (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        for (final AudioDeviceInfo device : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_USB_DEVICE:
                case AudioDeviceInfo.TYPE_USB_ACCESSORY:
                    return true;
                default:
                    if (android.os.Build.VERSION.SDK_INT >= 31
                            && (device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET
                                    || device.getType() == AudioDeviceInfo.TYPE_BLE_SPEAKER)) {
                        return true;
                    }
            }
        }
        return false;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_PROXIMITY) return;
        // Headphones (wired/BT) connected: ignore proximity entirely — don't
        // reroute to the earpiece on cover, don't pause on uncover. Audio stays
        // on the headset and keeps playing regardless of the sensor.
        if (isHeadsetConnected()) return;
        final boolean near =
                event.values[0] < 5f && event.values[0] != proximitySensor.getMaximumRange();
        // Service-owned playback (chat bubbles): raise-to-ear rewinds 1s and
        // routes to the earpiece; away pauses. Handled inside the service.
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null && svc.getCurrentMessage() != null) {
            if (near) {
                svc.onProximityNear();
                messageAdapter.setVolumeControl(AudioManager.STREAM_VOICE_CALL);
            } else {
                svc.onProximityFar();
                messageAdapter.setVolumeControl(AudioManager.STREAM_MUSIC);
            }
            return;
        }
        // External (gallery) playback: just switch the volume-control stream.
        if (externalPlayer == null) return;
        try {
            if (!externalPlayer.isPlaying()) return;
        } catch (final Exception ignored) { return; }
        messageAdapter.setVolumeControl(
                near ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int i) {}

    // ==================== Wake lock ====================

    private void releaseProximityWakeLock() {
        synchronized (AudioPlayer.LOCK) {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        }
        if (messageAdapter != null) {
            messageAdapter.setVolumeControl(AudioManager.STREAM_MUSIC);
        }
    }

    /** Called from {@code ConversationFragment.onStop} — releases the
     *  proximity-sensor subscription so it doesn't run while the chat
     *  is in the background, but DELIBERATELY keeps the
     *  VoiceNotePlaybackService Listener registered. Removing it here
     *  was the bug that left the chat UI stale after the user
     *  background-and-foregrounded the app while a voice note was
     *  playing in the notification — the listener is a weak reference
     *  and only costs a no-op dispatch while invisible. */
    public void unregisterListener() {
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        // Don't hold the screen-off wake lock while the chat isn't visible.
        releaseProximityWakeLock();
    }

    // ==================== Speed ====================

    private void cycleSpeed(final ViewHolder viewHolder) {
        cycleSpeed(viewHolder.speedButton.getContext());
    }

    /** (Re)schedule hiding the speed pill so it disappears SPEED_SHOW_DURATION_MS
     *  after the user's LAST speed change (speedTappedTime), then flips back to
     *  the avatar. Each change resets speedTappedTime, so repeated taps keep the
     *  pill alive. Only used when the track isn't actively playing — playing /
     *  paused show the pill unconditionally (see syncLayout). */
    private void scheduleSpeedHide() {
        if (speedHideRunnable != null) {
            handler.removeCallbacks(speedHideRunnable);
        }
        final long elapsed = android.os.SystemClock.elapsedRealtime() - speedTappedTime;
        final long remaining = Math.max(0L, SPEED_SHOW_DURATION_MS - elapsed);
        speedHideRunnable = () -> {
            speedHideRunnable = null;
            speedTappedMessageUuid = null;
            syncAllLayouts();
        };
        handler.postDelayed(speedHideRunnable, remaining);
    }

    public void cycleSpeed(final Context context) {
        cycleSpeed(context, null);
    }

    /** Advance to the next playback speed (used by the speed button and the
     *  keyboard 'p' shortcut). {@code target} pins the speed pill to a specific
     *  voice note when nothing is currently playing — e.g. 'p' on a highlighted
     *  note that has already finished — so it stays shown (and re-lingers) for
     *  that bubble instead of doing nothing. */
    public void cycleSpeed(final Context context, final @Nullable Message target) {
        int currentIndex = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - currentSpeed) < 0.01f) {
                currentIndex = i;
                break;
            }
        }
        currentSpeed = SPEEDS[(currentIndex + 1) % SPEEDS.length];
        final Message current = getCurrentlyPlayingMessage();
        if (current != null) {
            speedTappedMessageUuid = current.getUuid();
        } else if (target != null) {
            speedTappedMessageUuid = target.getUuid();
        }
        if (speedTappedMessageUuid != null) {
            speedTappedTime = android.os.SystemClock.elapsedRealtime();
            if (current == null || !isAnythingPlaying()) {
                // Not actively playing → linger then hide (resets on each change).
                scheduleSpeedHide();
            } else if (speedHideRunnable != null) {
                // Playing → keep it shown; drop any pending hide.
                handler.removeCallbacks(speedHideRunnable);
                speedHideRunnable = null;
            }
        }
        if (externallyPaused) {
            externallyPausedTime = android.os.SystemClock.elapsedRealtime();
            if (externalPauseLingerRunnable != null) {
                handler.removeCallbacks(externalPauseLingerRunnable);
            }
            externalPauseLingerRunnable = () -> {
                externalPauseLingerRunnable = null;
                syncAllLayouts();
            };
            handler.postDelayed(externalPauseLingerRunnable, SPEED_LINGER_AFTER_PAUSE_MS);
        }
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putFloat(PREF_PLAYBACK_SPEED, currentSpeed)
                .apply();
        applyPlaybackSpeed();
        broadcastSpeedToCompanion(context, currentSpeed);
        // Update speed label on all registered layouts
        for (WeakReference<ViewGroup> ref : audioPlayerLayouts) {
            final ViewGroup layout = ref.get();
            if (layout == null) continue;
            final ViewHolder vh =
                    (ViewHolder) layout.getTag(R.id.TAG_AUDIO_PLAYER_VIEW_HOLDER);
            if (vh != null && vh.speedButton != null) {
                vh.speedButton.setText(getSpeedLabel(currentSpeed));
            }
        }
        // Re-evaluate avatar↔speed-pill visibility now (not just the label). The
        // tap path already shows the pill, but the keyboard 'p' on a stopped note
        // changes speedTappedMessageUuid while the avatar is up — without this the
        // pill only appears on the next unrelated sync ("shows sometimes").
        syncAllLayouts();
    }

    /** Push the current speed to whichever player is active —
     *  service-owned (via {@link VoiceNotePlaybackService#setSpeed})
     *  or the external gallery MediaPlayer. */
    private static void applyPlaybackSpeed() {
        synchronized (LOCK) {
            final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
            if (svc != null && svc.getCurrentMessage() != null) {
                try { svc.setSpeed(currentSpeed); }
                catch (final Exception e) { Log.w(Config.LOGTAG, "speed→service failed", e); }
            }
            if (externalPlayer != null) {
                try {
                    final boolean wasPlaying = externalPlayer.isPlaying();
                    final PlaybackParams params = externalPlayer.getPlaybackParams();
                    params.setSpeed(currentSpeed);
                    externalPlayer.setPlaybackParams(params);
                    if (!wasPlaying) {
                        externalPlayer.pause();
                    }
                } catch (final Exception e) {
                    Log.w(Config.LOGTAG, "could not set playback speed", e);
                }
            }
        }
    }

    private static void broadcastSpeedToCompanion(final Context context, final float speed) {
        try {
            if (context instanceof eu.siacs.conversations.ui.XmppActivity xa
                    && xa.xmppConnectionService != null) {
                final var server = xa.xmppConnectionService.getCompanionWebSocketServer();
                if (server != null && server.hasConnectedSessions()) {
                    final org.json.JSONObject json = new org.json.JSONObject();
                    json.put("type", "playbackSpeed");
                    json.put("speed", speed);
                    server.broadcastToAllSessions(json,
                            eu.siacs.conversations.persistance.DatabaseBackend.getInstance(context));
                }
            }
        } catch (final Exception ignored) {}
    }

    public static void setSpeedFromCompanion(final Context context, final float speed) {
        currentSpeed = speed;
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putFloat(PREF_PLAYBACK_SPEED, speed)
                .apply();
        applyPlaybackSpeed();
    }

    private static String getSpeedLabel(float speed) {
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) {
                return SPEED_LABELS[i];
            }
        }
        return "1×";
    }

    // ==================== ViewHolder ====================

    public static class ViewHolder {
        private TextView runtime;
        private WaveformView waveformView;
        private MaterialButton playPause;
        private TextView speedButton;
        private android.widget.ImageView audioAvatar;
        private MessageAdapter.BubbleColor bubbleColor = MessageAdapter.BubbleColor.SURFACE;

        public static ViewHolder get(final ViewGroup audioPlayer) {
            return get(audioPlayer,
                    R.id.runtime, R.id.progress, R.id.play_pause,
                    R.id.speed_button, R.id.audio_avatar);
        }

        public static ViewHolder getQuote(final ViewGroup audioPlayer) {
            return get(audioPlayer,
                    R.id.quote_runtime, R.id.quote_progress, R.id.quote_play_pause,
                    R.id.quote_speed_button, R.id.quote_audio_avatar);
        }

        private static ViewHolder get(final ViewGroup audioPlayer,
                int runtimeId, int progressId, int playPauseId,
                int speedButtonId, int audioAvatarId) {
            final var existingViewHolder =
                    (ViewHolder) audioPlayer.getTag(R.id.TAG_AUDIO_PLAYER_VIEW_HOLDER);
            if (existingViewHolder != null) {
                return existingViewHolder;
            }
            final ViewHolder viewHolder = new ViewHolder();
            viewHolder.runtime = audioPlayer.findViewById(runtimeId);
            viewHolder.waveformView = audioPlayer.findViewById(progressId);
            viewHolder.playPause = audioPlayer.findViewById(playPauseId);
            viewHolder.speedButton = audioPlayer.findViewById(speedButtonId);
            viewHolder.audioAvatar = audioPlayer.findViewById(audioAvatarId);
            audioPlayer.setTag(R.id.TAG_AUDIO_PLAYER_VIEW_HOLDER, viewHolder);
            return viewHolder;
        }

        public void showSpeed() {
            speedButton.setVisibility(View.VISIBLE);
            audioAvatar.setVisibility(View.GONE);
        }

        public void showAvatar() {
            speedButton.setVisibility(View.GONE);
            audioAvatar.setVisibility(View.VISIBLE);
        }

        public void setBubbleColor(final MessageAdapter.BubbleColor bubbleColor) {
            this.bubbleColor = bubbleColor;
        }
    }
}
