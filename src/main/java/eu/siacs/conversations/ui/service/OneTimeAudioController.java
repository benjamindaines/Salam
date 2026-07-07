package eu.siacs.conversations.ui.service;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.ui.adapter.MessageAdapter;
import eu.siacs.conversations.ui.widget.WaveformView;

import java.lang.ref.WeakReference;

/**
 * In-bubble player for one-time ("view-once") voice notes. Deliberately
 * isolated from {@link AudioPlayer} / {@link
 * eu.siacs.conversations.services.VoiceNotePlaybackService}: those keep playback
 * alive (and a media notification) after the user leaves the chat, which would
 * defeat the "destroy on leave" guarantee. This controller owns its own
 * MediaPlayer, plays exactly once, has only a STOP control (no pause), always
 * starts at 1× (normal notes derive speed from a saved preference), and
 * consumes the note (wipe + ledger via {@code consumeViewOnceMedia}) the moment
 * playback stops, finishes, or the chat is left.
 */
public class OneTimeAudioController implements MediaPlayer.OnCompletionListener, Runnable {

    private static final int REFRESH_INTERVAL = 200;
    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
    private static final String[] SPEED_LABELS = {"1×", "1.25×", "1.5×", "1.75×", "2×"};

    private final MessageAdapter adapter;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private MediaPlayer player;
    private String messageUuid;
    private Message message;
    private boolean consumed;
    private int speedIdx = 0;
    private WeakReference<ViewGroup> boundLayout;

    public OneTimeAudioController(final MessageAdapter adapter) {
        this.adapter = adapter;
    }

    /** True while this exact message is the one being played one-time. */
    public boolean isActive(final Message m) {
        return m != null && messageUuid != null && messageUuid.equals(m.getUuid());
    }

    /**
     * "Tap to listen": volume-gate, then start one-time playback. Returns false
     * (and does NOT consume) when the device media volume is muted.
     */
    public void start(final Message m, final Context context) {
        final AudioManager am =
                (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            Toast.makeText(context, R.string.one_time_voice_raise_volume, Toast.LENGTH_LONG).show();
            return;
        }
        // Re-verify across devices before playing: a sibling device may have
        // consumed it during a ledger-sync gap. If so, flip to the tombstone.
        adapter.checkOneTimeFresh(
                m,
                consumed -> {
                    if (consumed) {
                        adapter.notifyDataSetChanged();
                    } else {
                        startPlayback(m);
                    }
                });
    }

    private void startPlayback(final Message m) {
        // Only one one-time note may play at a time; consume any other in flight.
        if (message != null && !isActive(m)) {
            stopAndConsume();
        }
        release();
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(
                    new AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .build());
            player.setDataSource(adapter.getFileBackend().getFile(m).getAbsolutePath());
            player.setOnCompletionListener(this);
            player.prepare();
            speedIdx = 0; // always 1× to start
            player.start();
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not start one-time voice playback", e);
            release();
            return;
        }
        this.message = m;
        this.messageUuid = m.getUuid();
        this.consumed = false;
        handler.removeCallbacks(this);
        handler.post(this);
        adapter.notifyDataSetChanged(); // flip the bubble to the player
    }

    /** Bind the bubble's audio-player views to the active one-time note. */
    public void bind(final ViewGroup audioPlayer, final Message m,
            final MessageAdapter.BubbleColor bubbleColor) {
        boundLayout = new WeakReference<>(audioPlayer);
        final WaveformView waveform = audioPlayer.findViewById(R.id.progress);
        final MaterialButton playPause = audioPlayer.findViewById(R.id.play_pause);
        final TextView runtime = audioPlayer.findViewById(R.id.runtime);
        final TextView speed = audioPlayer.findViewById(R.id.speed_button);
        final View avatar = audioPlayer.findViewById(R.id.audio_avatar);

        if (waveform != null) {
            try {
                waveform.setAudioFile(adapter.getFileBackend().getFile(m));
            } catch (final Exception ignored) {
            }
            final var colorStateList =
                    MessageAdapter.bubbleToOnSurfaceColorStateList(waveform, bubbleColor);
            final int played = colorStateList.getDefaultColor();
            waveform.setColors(
                    played,
                    androidx.core.graphics.ColorUtils.setAlphaComponent(played, 0x66));
            waveform.setPlayheadColor(played);
            waveform.setSeekEnabled(false); // no scrubbing a one-time note
        }
        if (playPause != null) {
            playPause.setIconResource(R.drawable.ic_stop_24dp);
            final var colorStateList =
                    MessageAdapter.bubbleToOnSurfaceColorStateList(playPause, bubbleColor);
            playPause.setIconTint(colorStateList);
            playPause.setStrokeColor(colorStateList);
            playPause.setOnClickListener(v -> stopAndConsume());
        }
        if (speed != null) {
            MessageAdapter.setTextColor(speed, bubbleColor);
            speed.setVisibility(View.VISIBLE);
            speed.setText(SPEED_LABELS[speedIdx]);
            speed.getBackground().setTint(0x407E7E7E);
            speed.setOnClickListener(v -> cycleSpeed(audioPlayer));
        }
        if (avatar != null) avatar.setVisibility(View.GONE);
        if (runtime != null) MessageAdapter.setTextColor(runtime, bubbleColor);
        refresh();
    }

    @Override
    public void run() {
        if (player == null) return;
        try {
            if (player.isPlaying()) {
                refresh();
                handler.postDelayed(this, REFRESH_INTERVAL);
            }
        } catch (final Exception ignored) {
        }
    }

    private void refresh() {
        final ViewGroup layout = boundLayout == null ? null : boundLayout.get();
        if (layout == null || player == null) return;
        try {
            final int dur = player.getDuration();
            final int pos = player.getCurrentPosition();
            final WaveformView waveform = layout.findViewById(R.id.progress);
            final TextView runtime = layout.findViewById(R.id.runtime);
            if (waveform != null && dur > 0) waveform.setProgress((float) pos / dur);
            if (runtime != null) runtime.setText(formatTime(pos));
        } catch (final Exception ignored) {
        }
    }

    private void cycleSpeed(final ViewGroup layout) {
        speedIdx = (speedIdx + 1) % SPEEDS.length;
        // One-time notes never persist the choice (kept isolated from the
        // global audio_playback_speed preference).
        try {
            if (player != null) {
                final boolean wasPlaying = player.isPlaying();
                final PlaybackParams params = player.getPlaybackParams();
                params.setSpeed(SPEEDS[speedIdx]);
                player.setPlaybackParams(params);
                if (!wasPlaying && player.isPlaying()) player.pause();
            }
        } catch (final Exception ignored) {
        }
        final TextView speed = layout.findViewById(R.id.speed_button);
        if (speed != null) speed.setText(SPEED_LABELS[speedIdx]);
    }

    @Override
    public void onCompletion(final MediaPlayer mp) {
        stopAndConsume();
    }

    /** Stop playback and consume the note (wipe + ledger). Idempotent. */
    public void stopAndConsume() {
        if (consumed) {
            release();
            return;
        }
        consumed = true;
        release();
        final Message m = this.message;
        this.message = null;
        this.messageUuid = null;
        this.boundLayout = null;
        if (m != null) {
            adapter.consumeOneTimeVoice(m);
        }
    }

    private void release() {
        handler.removeCallbacks(this);
        if (player != null) {
            try {
                if (player.isPlaying()) player.stop();
            } catch (final Exception ignored) {
            }
            try {
                player.release();
            } catch (final Exception ignored) {
            }
            player = null;
        }
    }

    private static String formatTime(final int ms) {
        final int totalSeconds = Math.max(0, ms / 1000);
        final int minutes = totalSeconds / 60;
        final int seconds = totalSeconds % 60;
        return minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
    }
}
