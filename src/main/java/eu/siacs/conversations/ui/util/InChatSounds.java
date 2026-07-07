package eu.siacs.conversations.ui.util;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.SystemClock;
import android.util.Log;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;

public class InChatSounds {

    private static volatile InChatSounds instance;

    private static final long INCOMING_COOLDOWN_MS = 500;

    private final SoundPool soundPool;
    private final Context appContext;
    private volatile int soundIn;
    private volatile int soundOut;
    private volatile boolean loaded;
    private volatile long lastIncomingSoundTime;

    public static InChatSounds getInstance(final Context context) {
        if (instance == null) {
            synchronized (InChatSounds.class) {
                if (instance == null) {
                    instance = new InChatSounds(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    /**
     * Call early (e.g. from service onCreate) to pre-load sounds
     * so they are ready before the first send.
     */
    public static void preload(final Context context) {
        getInstance(context);
    }

    private InChatSounds(final Context context) {
        this.appContext = context;
        SoundPool pool = null;
        try {
            final AudioAttributes audioAttrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            pool = new SoundPool.Builder().setMaxStreams(3).setAudioAttributes(audioAttrs).build();
            final int inId = pool.load(context, R.raw.sound_in, 1);
            final int outId = pool.load(context, R.raw.sound_out, 1);
            pool.setOnLoadCompleteListener((sp, sampleId, status) -> {
                if (status == 0) {
                    soundIn = inId;
                    soundOut = outId;
                    loaded = true;
                }
            });
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "InChatSounds: cannot initialize", e);
        }
        this.soundPool = pool;
    }

    private boolean isSilent() {
        final AudioManager am = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        return am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL;
    }

    public void playSendSound() {
        if (soundPool == null || !loaded || isSilent()) return;
        try {
            soundPool.play(soundOut, 1.0f, 1.0f, 1, 0, 1.0f);
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "InChatSounds: cannot play send sound", e);
        }
    }

    public void playIncomingSound() {
        if (soundPool == null || !loaded || isSilent()) return;
        final long now = SystemClock.elapsedRealtime();
        if (now - lastIncomingSoundTime < INCOMING_COOLDOWN_MS) return;
        lastIncomingSoundTime = now;
        try {
            soundPool.play(soundIn, 1.0f, 1.0f, 1, 0, 1.0f);
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "InChatSounds: cannot play incoming sound", e);
        }
    }
}
