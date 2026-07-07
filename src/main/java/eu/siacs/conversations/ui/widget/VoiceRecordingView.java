package eu.siacs.conversations.ui.widget;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AnticipateOvershootInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.widget.TextView;

import com.google.common.base.Stopwatch;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.utils.ContinuousVoiceRecorder;
import eu.siacs.conversations.utils.TimeFrameUtils;

public class VoiceRecordingView extends FrameLayout {

    private static final int ANIMATION_DURATION = 200;
    private static final int LOCK_APPEAR_DELAY = 300;
    private static final long MIN_RECORDING_DURATION_MS = 1000;
    private static final int COLOR_RECORDING_RED = 0xFFEF5350;

    public interface VoiceRecordingListener {
        void onRecordingStarted();
        void onRecordingFinished(File outputFile);
        void onRecordingCancelled();
        void onRecordingLocked();
        /**
         * The user tapped the one-time "(1)" toggle in the locked recorder.
         * The host (ConversationFragment) owns the Feature-Guard decision and
         * calls {@link #setOneTimeArmed(boolean)} back to reflect the outcome.
         */
        void onOneTimeToggleRequested();
    }

    public enum State {
        IDLE,
        /**
         * User committed to recording (pressed and held) but we're waiting
         * for the Bluetooth SCO link to come up before opening the mic.
         * The press animation is showing; no audio is being captured yet.
         */
        WAITING_FOR_SCO,
        RECORDING, LOCKED, PAUSED, CANCELLED
    }

    private State currentState = State.IDLE;
    // Set when the user swipes to lock while still WAITING_FOR_SCO (Bluetooth
    // mic still negotiating). The lock can't be committed yet — there's no
    // engine — so we remember the intent and apply it the moment capture
    // begins (beginCaptureNow). Keeps swipe-to-lock responsive during setup.
    private boolean pendingLock = false;
    private VoiceRecordingListener listener;
    private String conversationJid;
    // JID the current in-progress recording belongs to (set when it starts), so
    // the host can suspend/restore it per-conversation across chat navigation.
    private String recordingOwnerJid;
    // True while a paused recording is hidden (the user navigated away); its
    // engine/file/state are kept alive for restoreForNavigation().
    private boolean suspended;

    private ContinuousVoiceRecorder engine;
    private Stopwatch stopwatch;
    private long pausedElapsedMs;
    // Live ADTS .aac the continuous engine writes; doubles as the paused-state
    // preview source (self-framing, so playable at any point). Remuxed to a
    // final .m4a on send.
    private File recordingFile;
    // Preview player for the paused state (lets the user hear what they've
    // recorded so far). Lives only while PAUSED. The lockedWaveform doubles as
    // the seekable playback waveform.
    private android.media.MediaPlayer previewPlayer;
    private boolean previewSeeking; // user is dragging the waveform
    // Exact duration of the recorded-so-far audio (from the encoder's written
    // frame count), used as the preview progress/seek denominator. The wall-clock
    // pausedElapsedMs runs slightly longer than the real audio, which left the
    // playhead short of the end.
    private long previewDurationMs;
    private final Runnable previewSeekEnd = () -> previewSeeking = false;
    // Cumulative recorded amplitudes across all segments — used both for the
    // pause-preview waveform and the sent voice note's cached waveform.
    private final java.util.ArrayList<Float> recordedAmplitudes = new java.util.ArrayList<>();
    private final Runnable previewTick = new Runnable() {
        @Override
        public void run() {
            if (previewPlayer == null) return;
            try {
                final int dur = (int) previewDurationMs;
                final int pos = previewPlayer.getCurrentPosition();
                if (!previewSeeking && dur > 0) {
                    lockedWaveform.setProgress(Math.min(1f, (float) pos / dur));
                    updatePreviewTimer(pos);
                }
                if (previewPlayer.isPlaying()) {
                    mHandler.postDelayed(this, 60);
                }
            } catch (final Exception ignored) {}
        }
    };

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    // UI elements (declared before runnables that reference them)
    private WaveformView recordingWaveform;
    private WaveformView lockedWaveform;

    private final Runnable mTickExecutor = () -> {
        tick();
        mHandler.postDelayed(this.mTickExecutor, 500);
    };

    /** Amplitude callback from the continuous engine (already on main thread). */
    private void onEngineAmplitude(final float normalized) {
        if (currentState == State.RECORDING) {
            recordingWaveform.addRecordingAmplitude(normalized);
        } else if (currentState == State.LOCKED) {
            lockedWaveform.addRecordingAmplitude(normalized);
        }
    }

    // Recording bar (single row, used during RECORDING state before lock)
    private LinearLayout recordingBar;
    private RecordingDotView dotView;
    private TextView timerText;
    private LinearLayout slideToCancelLayout;
    private TextView slideToCancelText;
    private ImageView slideToCancelArrow;

    // Locked layout (two rows, used during LOCKED/PAUSED state)
    private LinearLayout lockedLayout;
    private FrameLayout lockedRow1;
    private FrameLayout lockedRow2;
    private ImageView lockedDotOrPlay;
    private TextView lockedTimer;
    private ImageView trashButton;
    private ImageView oneTimeButton;
    private ImageView pauseResumeButton;
    // Armed state of the one-time ("(1)") toggle for the next sent voice note.
    private boolean oneTimeArmed = false;

    // Lock target (shown above the mic button)
    private LinearLayout lockContainer;
    private ImageView lockIcon;
    private ImageView lockArrowUp;

    // Dot pulsing animation
    private ObjectAnimator dotAnimator;
    private ObjectAnimator lockedDotAnimator;
    // Chevron slide animation
    private ObjectAnimator chevronAnimator;

    // Theme colors (cached)
    private int onSurface;
    private int onSurfaceVariant;
    private int surface;
    private int primaryColor;

    public VoiceRecordingView(Context context) {
        super(context);
        init(context);
    }

    public VoiceRecordingView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public VoiceRecordingView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value,
                getContext().getResources().getDisplayMetrics());
    }

    private void init(Context context) {
        setVisibility(GONE);

        // === Recording bar (single row, used before lock) ===
        recordingBar = new LinearLayout(context);
        recordingBar.setOrientation(LinearLayout.HORIZONTAL);
        recordingBar.setGravity(Gravity.CENTER_VERTICAL);
        recordingBar.setPadding(dp(16), dp(14), dp(16), dp(14));
        recordingBar.setClipChildren(false);
        recordingBar.setClipToPadding(false);

        dotView = new RecordingDotView(context);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(12), dp(12));
        dotParams.rightMargin = dp(10);
        recordingBar.addView(dotView, dotParams);

        timerText = new TextView(context);
        timerText.setText("0:00");
        timerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        timerText.setTypeface(android.graphics.Typeface.MONOSPACE);
        LinearLayout.LayoutParams timerParams = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        timerParams.rightMargin = dp(16);
        recordingBar.addView(timerText, timerParams);

        recordingWaveform = new WaveformView(context);
        recordingWaveform.setRecordingMode(true);
        LinearLayout.LayoutParams waveformParams = new LinearLayout.LayoutParams(
                0, dp(28), 1f);
        waveformParams.gravity = Gravity.CENTER_VERTICAL;
        waveformParams.topMargin = dp(3);
        waveformParams.leftMargin = dp(8);
        waveformParams.rightMargin = dp(8);
        recordingBar.addView(recordingWaveform, waveformParams);

        slideToCancelLayout = new LinearLayout(context);
        slideToCancelLayout.setOrientation(LinearLayout.HORIZONTAL);
        slideToCancelLayout.setGravity(Gravity.CENTER_VERTICAL);

        slideToCancelArrow = new ImageView(context);
        slideToCancelArrow.setImageResource(R.drawable.ic_navigate_next_24dp);
        slideToCancelArrow.setRotation(180);
        LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(dp(20), dp(20));
        arrowParams.rightMargin = dp(4);
        slideToCancelLayout.addView(slideToCancelArrow, arrowParams);

        slideToCancelText = new TextView(context);
        slideToCancelText.setText(R.string.slide_to_cancel);
        slideToCancelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        slideToCancelLayout.addView(slideToCancelText,
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        slideToCancelLayout.setClipChildren(false);
        slideToCancelLayout.setClipToPadding(false);
        LinearLayout.LayoutParams slideParams = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        slideParams.gravity = Gravity.CENTER_VERTICAL;
        slideParams.rightMargin = dp(52);
        recordingBar.addView(slideToCancelLayout, slideParams);

        FrameLayout.LayoutParams barParams = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        barParams.gravity = Gravity.BOTTOM;
        addView(recordingBar, barParams);

        // === Locked layout (two rows, replaces recording bar when locked) ===
        lockedLayout = new LinearLayout(context);
        lockedLayout.setOrientation(LinearLayout.VERTICAL);
        lockedLayout.setPadding(dp(16), dp(8), dp(16), dp(8));
        lockedLayout.setVisibility(GONE);

        // Row 1: dot above trash (start), waveform in middle, timer above pause (center)
        lockedRow1 = new FrameLayout(context);

        lockedDotOrPlay = new ImageView(context);
        FrameLayout.LayoutParams dotPlayParams = new FrameLayout.LayoutParams(dp(16), dp(16));
        dotPlayParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        dotPlayParams.leftMargin = dp(14);
        dotPlayParams.topMargin = dp(2);
        lockedRow1.addView(lockedDotOrPlay, dotPlayParams);

        lockedWaveform = new WaveformView(context);
        lockedWaveform.setRecordingMode(true);
        FrameLayout.LayoutParams lwfParams = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(28));
        lwfParams.gravity = Gravity.CENTER_VERTICAL;
        lwfParams.leftMargin = dp(48);
        lwfParams.rightMargin = dp(56);
        lwfParams.topMargin = dp(4);
        lockedRow1.addView(lockedWaveform, lwfParams);

        lockedTimer = new TextView(context);
        lockedTimer.setText("0:00");
        lockedTimer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        lockedTimer.setTypeface(android.graphics.Typeface.MONOSPACE);
        FrameLayout.LayoutParams ltParams = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ltParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        ltParams.rightMargin = dp(2);
        lockedRow1.addView(lockedTimer, ltParams);

        lockedLayout.addView(lockedRow1, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(32)));

        // Row 2: trash on left, pause/resume centered, send FAB on right (external)
        lockedRow2 = new FrameLayout(context);
        LinearLayout.LayoutParams row2Params = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(64));
        row2Params.topMargin = dp(8);

        trashButton = new ImageView(context);
        trashButton.setImageResource(R.drawable.ic_delete_24dp);
        trashButton.setPadding(dp(8), dp(8), dp(8), dp(8));
        trashButton.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            cancelRecording();
        });
        FrameLayout.LayoutParams trashParams = new FrameLayout.LayoutParams(dp(44), dp(44));
        trashParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        lockedRow2.addView(trashButton, trashParams);

        // One-time "(1)" toggle, immediately to the right of the trash icon.
        // Tapping defers to the host for the Feature-Guard decision.
        oneTimeButton = new ImageView(context);
        oneTimeButton.setImageResource(R.drawable.ic_view_once_24dp);
        oneTimeButton.setPadding(dp(8), dp(8), dp(8), dp(8));
        oneTimeButton.setContentDescription(getContext().getString(R.string.view_once_media));
        oneTimeButton.setOnClickListener(v -> {
            if (listener != null) listener.onOneTimeToggleRequested();
        });
        FrameLayout.LayoutParams oneTimeParams = new FrameLayout.LayoutParams(dp(44), dp(44));
        oneTimeParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        oneTimeParams.leftMargin = dp(52);
        lockedRow2.addView(oneTimeButton, oneTimeParams);

        pauseResumeButton = new ImageView(context);
        pauseResumeButton.setImageResource(R.drawable.ic_pause_24dp);
        pauseResumeButton.setPadding(dp(10), dp(10), dp(10), dp(10));
        pauseResumeButton.setOnClickListener(v -> togglePauseResume());
        FrameLayout.LayoutParams pauseParams = new FrameLayout.LayoutParams(dp(48), dp(48));
        pauseParams.gravity = Gravity.CENTER;
        lockedRow2.addView(pauseResumeButton, pauseParams);

        lockedLayout.addView(lockedRow2, row2Params);

        FrameLayout.LayoutParams lockedParams = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lockedParams.gravity = Gravity.BOTTOM;
        addView(lockedLayout, lockedParams);

        // === Lock target container ===
        lockContainer = new LinearLayout(context);
        lockContainer.setOrientation(LinearLayout.VERTICAL);
        lockContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        lockContainer.setPadding(dp(8), dp(12), dp(8), dp(12));
        lockContainer.setVisibility(GONE);
        final GradientDrawable lockBg = new GradientDrawable();
        lockBg.setCornerRadius(dp(14));
        lockContainer.setBackground(lockBg);

        lockIcon = new ImageView(context);
        lockIcon.setImageResource(R.drawable.ic_lock_24dp);
        lockContainer.addView(lockIcon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        View spacer = new View(context);
        lockContainer.addView(spacer, new LinearLayout.LayoutParams(dp(1), dp(52)));

        lockArrowUp = new ImageView(context);
        lockArrowUp.setImageResource(R.drawable.ic_keyboard_double_arrow_down_24dp);
        lockArrowUp.setRotation(180);
        LinearLayout.LayoutParams arrowUpParams = new LinearLayout.LayoutParams(dp(16), dp(16));
        arrowUpParams.topMargin = dp(2);
        lockContainer.addView(lockArrowUp, arrowUpParams);

        FrameLayout.LayoutParams lockParams = new FrameLayout.LayoutParams(
                dp(42), LayoutParams.WRAP_CONTENT);
        lockParams.gravity = Gravity.BOTTOM | Gravity.END;
        lockParams.bottomMargin = dp(74);
        lockParams.rightMargin = dp(10);
        addView(lockContainer, lockParams);

        applyThemeColors();
    }

    private void applyThemeColors() {
        final TypedValue tv = new TypedValue();
        final boolean resolved = getContext().getTheme()
                .resolveAttribute(com.google.android.material.R.attr.colorOnSurface, tv, true);
        onSurface = resolved ? tv.data : Color.BLACK;

        getContext().getTheme()
                .resolveAttribute(com.google.android.material.R.attr.colorOnSurfaceVariant, tv, true);
        onSurfaceVariant = tv.data;

        getContext().getTheme()
                .resolveAttribute(com.google.android.material.R.attr.colorSurface, tv, true);
        surface = tv.data;

        getContext().getTheme()
                .resolveAttribute(com.google.android.material.R.attr.colorOutline, tv, true);
        final int outline = tv.data;

        getContext().getTheme()
                .resolveAttribute(androidx.appcompat.R.attr.colorPrimary, tv, true);
        primaryColor = tv.data;

        // Recording bar colors
        timerText.setTextColor(onSurface);
        recordingWaveform.setColors(primaryColor,
                androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 0x66));
        slideToCancelText.setTextColor(onSurfaceVariant);
        slideToCancelArrow.setColorFilter(onSurfaceVariant);
        recordingBar.setBackgroundColor(surface);

        // Locked layout colors
        lockedTimer.setTextColor(onSurface);
        lockedWaveform.setColors(primaryColor,
                androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 0x66));
        trashButton.setColorFilter(COLOR_RECORDING_RED);
        pauseResumeButton.setColorFilter(onSurface);
        updateOneTimeButton();
        lockedLayout.setBackgroundColor(surface);

        // Lock container
        lockIcon.setColorFilter(onSurfaceVariant);
        lockArrowUp.setColorFilter(onSurfaceVariant);
        if (lockContainer.getBackground() instanceof GradientDrawable gd) {
            gd.setColor(surface);
            gd.setStroke(dp(1), outline);
        }
    }

    public void setVoiceRecordingListener(VoiceRecordingListener listener) {
        this.listener = listener;
    }

    public boolean isOneTimeArmed() {
        return oneTimeArmed;
    }

    /** Reflect the Feature-Guard outcome on the "(1)" toggle (dim → solid). */
    public void setOneTimeArmed(final boolean armed) {
        this.oneTimeArmed = armed;
        updateOneTimeButton();
    }

    private void updateOneTimeButton() {
        if (oneTimeButton == null) return;
        // Solid primary when armed, dimmed onSurfaceVariant when off — mirrors
        // the editor's view-once label.
        if (oneTimeArmed) {
            oneTimeButton.setColorFilter(primaryColor);
            oneTimeButton.setAlpha(1f);
        } else {
            oneTimeButton.setColorFilter(onSurfaceVariant);
            oneTimeButton.setAlpha(0.5f);
        }
    }

    // === Public API ===

    private boolean bluetoothScoStarted = false;
    /**
     * True only when the SCO link is actually live (AudioManager broadcast
     * EXTRA_SCO_AUDIO_STATE == SCO_AUDIO_STATE_CONNECTED). Distinguished
     * from {@link #bluetoothScoStarted} which only means "we requested
     * it" — the difference is the entire bug this class used to ship.
     */
    private boolean scoConnected = false;
    private static final long SCO_WAIT_TIMEOUT_MS = 2000L;
    private final Runnable scoTimeoutRunnable = () -> {
        if (currentState == State.WAITING_FOR_SCO) {
            Log.w(Config.LOGTAG,
                    "Bluetooth SCO didn't connect within "
                            + SCO_WAIT_TIMEOUT_MS + " ms — falling back to phone mic");
            beginCaptureNow();
        }
    };
    private final android.content.BroadcastReceiver scoStateReceiver =
            new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(final Context context, final android.content.Intent intent) {
                    final int state = intent.getIntExtra(
                            AudioManager.EXTRA_SCO_AUDIO_STATE,
                            AudioManager.SCO_AUDIO_STATE_DISCONNECTED);
                    scoConnected = state == AudioManager.SCO_AUDIO_STATE_CONNECTED;
                    if (scoConnected && currentState == State.WAITING_FOR_SCO) {
                        mHandler.removeCallbacks(scoTimeoutRunnable);
                        beginCaptureNow();
                    }
                }
            };
    private boolean scoReceiverRegistered = false;
    // AudioManager.OnCommunicationDeviceChangedListener (API 31+). Held as Object
    // so the API-31 type isn't referenced in a field on older devices; cast inside
    // the @RequiresApi paths. The modern SCO-readiness signal (replaces the legacy
    // ACTION_SCO_AUDIO_STATE_UPDATED broadcast).
    private Object commDeviceListener = null;

    @androidx.annotation.RequiresApi(api = Build.VERSION_CODES.S)
    private void registerCommDeviceListener() {
        if (commDeviceListener != null) return;
        final AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        final AudioManager.OnCommunicationDeviceChangedListener l =
                device -> onModernCommDeviceMaybeReady();
        try {
            am.addOnCommunicationDeviceChangedListener(getContext().getMainExecutor(), l);
            commDeviceListener = l;
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "Failed to register comm device listener", e);
        }
    }

    private void unregisterCommDeviceListener() {
        if (commDeviceListener == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            final AudioManager am =
                    (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                try {
                    am.removeOnCommunicationDeviceChangedListener(
                            (AudioManager.OnCommunicationDeviceChangedListener) commDeviceListener);
                } catch (final Exception ignored) {
                }
            }
        }
        commDeviceListener = null;
    }

    /**
     * Idempotent SCO pre-warm. Called from the press-down handler so the
     * SCO link starts negotiating before recording is committed; by the
     * time {@link #startRecording()} runs, the link is partway up.
     * No-op when no Bluetooth headset (HFP/HSP-capable input device) is
     * connected — we don't pay the SCO negotiation cost or show any
     * "BT unavailable" toast for users without a headset.
     */
    public void prewarmBluetoothSco() {
        // Pause any in-chat voice-note playback FIRST, before the audio
        // routing calls below. Those go through binder to AudioService
        // and can take 10-30 ms; doing them first delays the pause-icon
        // flip noticeably. The pause itself is in-process and snappy.
        eu.siacs.conversations.ui.service.AudioPlayer.pauseCurrentIfPlaying();
        final AudioManager am =
                (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (!isBluetoothHeadsetConnected(am)) return;
        startBluetoothSco();
    }

    /**
     * True only when a Bluetooth headset (input device with mic) is
     * currently connected to the system audio policy. Filters by
     * {@link AudioDeviceInfo#TYPE_BLUETOOTH_SCO} which is specifically
     * the HFP/HSP profile (mono mic + speaker) — A2DP-only speakers,
     * car kits without HFP, BLE-only fitness trackers, etc. all return
     * false here. This is the exact set of devices that can actually
     * source mic audio for voice recording.
     */
    private static boolean isBluetoothHeadsetConnected(final AudioManager am) {
        if (am == null) return false;
        try {
            final AudioDeviceInfo[] devices = am.getDevices(AudioManager.GET_DEVICES_INPUTS);
            if (devices == null) return false;
            for (final AudioDeviceInfo device : devices) {
                if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true;
            }
        } catch (final Exception ignored) {
        }
        return false;
    }

    /** Public counterpart for the fragment's "press cancelled before commit" path. */
    public void releaseBluetoothSco() {
        stopBluetoothSco();
    }

    // AudioManager.setMode(MODE_IN_COMMUNICATION) is a binder call to AudioService
    // that blocks ~500ms while it reconfigures audio routing — on the main thread
    // it dropped ~77 frames and froze the swipe-to-lock gesture. Run all SCO
    // start/stop AudioManager calls here instead. Single-threaded so start/stop
    // stay strictly ordered; static because only one recording exists at a time.
    private static final java.util.concurrent.ExecutorService SCO_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** API 31+ gets the modern setCommunicationDevice() path; older devices fall
     *  back to the deprecated startBluetoothSco() + setMode() dance. */
    private boolean useModernSco() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    private void startBluetoothSco() {
        final var prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(getContext());
        if (!prefs.getBoolean(eu.siacs.conversations.AppSettings.BLUETOOTH_VOICE_RECORDING,
                getContext().getResources().getBoolean(eu.siacs.conversations.R.bool.bluetooth_voice_recording))) {
            return;
        }
        final AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        // Already negotiating (prewarm fired on press-down) — don't re-dispatch.
        if (bluetoothScoStarted) return;
        // Optimistic: committed to the SCO attempt so startRecording's synchronous
        // bluetoothScoStarted check takes the WAITING_FOR_SCO path. The 2s
        // scoTimeoutRunnable falls back to the phone mic if routing never lands.
        bluetoothScoStarted = true;
        if (useModernSco()) {
            SCO_EXECUTOR.execute(() -> startCommunicationDevice(am));
        } else {
            SCO_EXECUTOR.execute(() -> {
                try {
                    am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                    am.startBluetoothSco();
                    am.setBluetoothScoOn(true);
                } catch (final Exception e) {
                    Log.w(Config.LOGTAG, "Failed to start Bluetooth SCO (legacy)", e);
                }
            });
        }
    }

    /**
     * Modern (API 31+) replacement for the deprecated startBluetoothSco()+setMode
     * dance: route communication audio to the BT SCO device. Avoids the ~500ms
     * setMode block and is generally faster/more reliable. Readiness is reported by
     * the comm-device listener; we also poke a check here in case the switch was
     * synchronous or the device was already selected (no callback). On SCO_EXECUTOR.
     */
    @androidx.annotation.RequiresApi(api = Build.VERSION_CODES.S)
    private void startCommunicationDevice(final AudioManager am) {
        try {
            AudioDeviceInfo btSco = null;
            for (final AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) { btSco = d; break; }
            }
            if (btSco == null) return;
            final boolean ok = am.setCommunicationDevice(btSco);
            if (ok) {
                mHandler.post(this::onModernCommDeviceMaybeReady);
            }
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "Failed to set communication device", e);
        }
    }

    /** Main-thread check: if the active communication device is now the BT SCO
     *  headset, mark connected and (if waiting) start capture. Driven by the
     *  comm-device listener and the post-setCommunicationDevice poke. */
    @androidx.annotation.RequiresApi(api = Build.VERSION_CODES.S)
    private void onModernCommDeviceMaybeReady() {
        final AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        final AudioDeviceInfo cur = am.getCommunicationDevice();
        final boolean isBt = cur != null && cur.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
        scoConnected = isBt;
        if (isBt && currentState == State.WAITING_FOR_SCO) {
            mHandler.removeCallbacks(scoTimeoutRunnable);
            beginCaptureNow();
        }
    }

    private void stopBluetoothSco() {
        if (!bluetoothScoStarted) return;
        final AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        // Reset flags on the caller's thread so a follow-up startRecording sees a
        // clean state immediately; do the blocking AudioManager teardown off-main.
        bluetoothScoStarted = false;
        scoConnected = false;
        if (am == null) return;
        final boolean modern = useModernSco();
        SCO_EXECUTOR.execute(() -> {
            try {
                if (modern) {
                    am.clearCommunicationDevice();
                } else {
                    am.setBluetoothScoOn(false);
                    am.stopBluetoothSco();
                    am.setMode(AudioManager.MODE_NORMAL);
                }
            } catch (final Exception e) {
                Log.w(Config.LOGTAG, "Failed to stop Bluetooth SCO", e);
            }
        });
    }

    public boolean startRecording() {
        if (currentState != State.IDLE) return false;

        // If a voice note is playing in this chat, pause it. Recording
        // and playback on the same speaker is confusing and the BT mic
        // can pick up its own playback as a feedback loop.
        eu.siacs.conversations.ui.service.AudioPlayer.pauseCurrentIfPlaying();

        // Request audio focus so external players (music, podcasts,
        // browsers, etc.) pause for the duration of the recording. We
        // do this before any SCO negotiation so external audio is
        // quiet even during the short BT setup window — feedback into
        // the mic from a still-playing track is a real problem.
        requestRecordingAudioFocus();

        // Decide whether we need to wait for SCO before capturing. We
        // ONLY take the wait path when the user (a) has enabled the BT
        // mic pref and (b) actually has a Bluetooth headset connected
        // right now. Without a headset we don't attempt SCO at all and
        // never surface the "BT unavailable" toast — there's nothing to
        // be unavailable.
        final var prefs = androidx.preference.PreferenceManager
                .getDefaultSharedPreferences(getContext());
        final boolean btPrefOn = prefs.getBoolean(
                eu.siacs.conversations.AppSettings.BLUETOOTH_VOICE_RECORDING,
                getContext().getResources().getBoolean(
                        eu.siacs.conversations.R.bool.bluetooth_voice_recording));
        final AudioManager am =
                (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        final boolean btUsable = btPrefOn && isBluetoothHeadsetConnected(am);

        if (!btUsable || scoConnected) {
            // No BT headset (or pre-warm has already finished) — capture now.
            return beginCaptureNow();
        }

        // Ensure SCO is being negotiated (prewarmBluetoothSco may have
        // started it on press-DOWN; this call is idempotent).
        startBluetoothSco();
        if (!bluetoothScoStarted) {
            // SCO request failed for some reason — capture with phone mic.
            return beginCaptureNow();
        }
        currentState = State.WAITING_FOR_SCO;
        pendingLock = false;
        mHandler.removeCallbacks(scoTimeoutRunnable);
        mHandler.postDelayed(scoTimeoutRunnable, SCO_WAIT_TIMEOUT_MS);
        // Show the recording UI NOW instead of waiting out the up-to-2s SCO
        // setup. The old code deferred it, which made the press feel hung —
        // the user couldn't see the bar or swipe to lock/cancel until the mic
        // came up. Mic capture + the timer still start in beginCaptureNow once
        // SCO connects (or times out), so the recorded duration stays accurate.
        setOneTimeArmed(false);
        setKeepScreenOn(true);
        showRecordingUI();
        if (listener != null) listener.onRecordingStarted();
        return true;
    }

    private boolean beginCaptureNow() {
        // Only run from IDLE (fresh start) or WAITING_FOR_SCO (SCO came up).
        if (currentState != State.IDLE && currentState != State.WAITING_FOR_SCO) {
            return false;
        }
        // When we got here via the SCO wait, the recording UI + onRecordingStarted
        // were already shown in startRecording() — don't replay them.
        final boolean uiAlreadyShown = currentState == State.WAITING_FOR_SCO;
        // We waited for SCO and it didn't arrive — surface that to the
        // user once so they know the BT headset mic was unreachable but
        // the recording is still going (from the phone mic).
        if (currentState == State.WAITING_FOR_SCO && !scoConnected) {
            Toast.makeText(getContext(),
                    eu.siacs.conversations.R.string.voice_recording_bt_unavailable,
                    Toast.LENGTH_SHORT).show();
        }
        mHandler.removeCallbacks(scoTimeoutRunnable);

        // Fresh recording — drop any leftover state from a previous note.
        recordedAmplitudes.clear();
        deleteRecordingFile();
        pausedElapsedMs = 0;
        if (!startEngine()) {
            return false;
        }
        stopwatch = Stopwatch.createStarted();
        recordingOwnerJid = conversationJid;

        if (!uiAlreadyShown) {
            // Fresh start with no SCO wait — show the UI now.
            // Every new recording starts with one-time OFF; the user re-arms it
            // (Feature-Guard gated) after locking.
            setOneTimeArmed(false);
            setKeepScreenOn(true);
            showRecordingUI();
            if (listener != null) listener.onRecordingStarted();
        }

        if (pendingLock) {
            // User swiped to lock while SCO was negotiating — commit it now that
            // the mic is live. lockRecording() already flipped to the locked UI;
            // here we just enter the LOCKED state and start its timer ticker.
            pendingLock = false;
            currentState = State.LOCKED;
            mHandler.postDelayed(mTickExecutor, 500);
        } else {
            currentState = State.RECORDING;
        }
        return true;
    }

    /**
     * Find a plugged-in wired (3.5mm / USB-C) headset's mic so the continuous
     * engine can prefer it over the built-in mic. Returns null when none is
     * present or below API 28. Bluetooth is handled separately via SCO.
     */
    private AudioDeviceInfo findWiredHeadsetMic() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null;
        }
        final AudioManager am = (AudioManager)
                getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return null;
        }
        for (final AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            final int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                // setPreferredDevice only expresses a preference; whether the mic
                // actually switches depends on the device's audio HAL honouring it.
                return d;
            }
        }
        return null;
    }

    /**
     * Create + start the single continuous AudioRecord/AAC engine writing a
     * fresh ADTS .aac stream. Pause/resume keep this same engine + stream alive
     * (no segments), so there are no join gaps or stop-tail loss. Returns false
     * on failure.
     */
    private boolean startEngine() {
        final int audioSource = scoConnected
                ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                : MediaRecorder.AudioSource.MIC;
        final AudioDeviceInfo preferred = scoConnected ? null : findWiredHeadsetMic();
        recordingFile = new File(getContext().getCacheDir(),
                "voice_note_" + System.currentTimeMillis() + ".aac");
        engine = new ContinuousVoiceRecorder(mHandler, this::onEngineAmplitude);
        if (!engine.start(recordingFile, audioSource, preferred)) {
            engine = null;
            deleteRecordingFile();
            releaseRecordingAudioFocus();
            return false;
        }
        Log.d(Config.LOGTAG, "recording voice note -> " + recordingFile.getAbsolutePath());
        return true;
    }

    private void deleteRecordingFile() {
        if (recordingFile != null) {
            if (!recordingFile.delete()) {
                recordingFile.deleteOnExit();
            }
            recordingFile = null;
        }
    }

    public void stopRecording(boolean send) {
        if (currentState == State.IDLE) return;

        mHandler.removeCallbacks(mTickExecutor);
        stopDotAnimation();
        clearLockedDot();
        stopChevronAnimation();

        final boolean wasCancelled = !send || currentState == State.CANCELLED;
        // Capture the cumulative amplitudes BEFORE preview teardown resets the
        // live waveform buffer. In PAUSED the active portion was already appended
        // on pause; otherwise append the still-recording portion now.
        if (currentState != State.PAUSED) {
            appendSegmentAmplitudes();
        }
        final float[] amplitudes = recordedAmplitudesArray();

        stopPreviewPlayback();
        exitPreviewMode();

        // Detach the engine + its live file; finalize off the main thread.
        final ContinuousVoiceRecorder finishing = engine;
        engine = null;
        final File aacFile = recordingFile;
        recordingFile = null;

        if (stopwatch != null && stopwatch.isRunning()) {
            try { stopwatch.stop(); } catch (final Exception ignored) {}
        }
        stopwatch = null;
        stopBluetoothSco();
        releaseRecordingAudioFocus();

        currentState = State.IDLE;
        pendingLock = false;
        recordingOwnerJid = null;
        suspended = false;
        setKeepScreenOn(false);
        hideRecordingUI(!wasCancelled);

        if (finishing == null) {
            if (aacFile != null) aacFile.delete();
            if (listener != null) listener.onRecordingCancelled();
            return;
        }

        if (wasCancelled) {
            new Thread(() -> {
                finishing.stopAndFinalize();
                if (aacFile != null) aacFile.delete();
            }).start();
            if (listener != null) listener.onRecordingCancelled();
            return;
        }

        // Send: drain the encoder (no tail loss) and remux the single continuous
        // ADTS stream into an .m4a off the main thread so releasing send stays
        // snappy, then hand the finished file to the host.
        new Thread(() -> {
            finishing.stopAndFinalize();
            final File finalFile = generateOutputFilename();
            final File parent = finalFile.getParentFile();
            if (parent != null) parent.mkdirs();
            final boolean ok = aacFile != null
                    && ContinuousVoiceRecorder.finalizeToMp4(aacFile, finalFile);
            if (aacFile != null) aacFile.delete();
            mHandler.post(() -> {
                if (ok && listener != null) {
                    WaveformView.primeCache(getContext(), finalFile.getAbsolutePath(), amplitudes);
                    listener.onRecordingFinished(finalFile);
                } else {
                    if (!ok) {
                        finalFile.delete();
                        Log.e(Config.LOGTAG, "voice note finalize/remux failed");
                    }
                    if (listener != null) listener.onRecordingCancelled();
                }
            });
        }).start();
    }

    public void cancelRecording() {
        if (currentState == State.WAITING_FOR_SCO) {
            // Cancelled before SCO connected. No engine was ever created — just
            // unwind the wait, the SCO request, and the audio focus grabbed at
            // startRecording(). The recording UI is now shown during the wait
            // (so the user can swipe to lock/cancel), so tear it down too and
            // notify the host to restore the compose bar — mirroring a normal
            // cancel. Slide-LEFT "thrown away" animation (send=false).
            mHandler.removeCallbacks(scoTimeoutRunnable);
            mHandler.removeCallbacks(mTickExecutor);
            stopDotAnimation();
            stopChevronAnimation();
            stopBluetoothSco();
            releaseRecordingAudioFocus();
            currentState = State.IDLE;
            pendingLock = false;
            setKeepScreenOn(false);
            hideRecordingUI(false);
            if (listener != null) listener.onRecordingCancelled();
            return;
        }
        currentState = State.CANCELLED;
        stopRecording(false);
    }

    // === Persist across chat navigation ===

    /** True when a recording (live, locked or paused) is in progress. */
    public boolean hasInProgressRecording() {
        return currentState == State.RECORDING
                || currentState == State.LOCKED
                || currentState == State.PAUSED;
    }

    // Static holder for a suspended recording. It must outlive this view: leaving
    // the chat destroys the fragment's VoiceRecordingView, so the engine + state
    // are parked here and adopted by whichever view next opens the owning chat.
    // Only one note can be in progress at a time, so a single slot suffices.
    private static SuspendedRecording sSuspended;

    private static final class SuspendedRecording {
        ContinuousVoiceRecorder engine;
        File file;
        long pausedElapsedMs;
        long previewDurationMs;
        String ownerJid;
        float[] amplitudes;
    }

    /** True only when a SUSPENDED recording belongs to jid — i.e. it should be
     *  restored on returning to that chat. */
    public boolean hasSuspendedRecordingFor(final String jid) {
        return sSuspended != null
                && sSuspended.ownerJid != null
                && sSuspended.ownerJid.equals(jid);
    }

    public String getRecordingOwnerJid() {
        return sSuspended != null ? sSuspended.ownerJid : recordingOwnerJid;
    }

    /**
     * Navigating away from the owning chat: pause the recording and move its
     * engine + state into the static holder so it survives this view being
     * destroyed. This view returns to IDLE. No listener fires.
     */
    public void suspendForNavigation() {
        if (!hasInProgressRecording()) {
            return;
        }
        if (currentState == State.RECORDING || currentState == State.LOCKED) {
            pauseRecording(); // -> PAUSED
        }
        // Release the preview player (re-created on restore); keep engine + file.
        stopPreviewPlayback();
        stopDotAnimation();
        stopChevronAnimation();
        clearLockedDot();
        mHandler.removeCallbacks(mTickExecutor);
        setKeepScreenOn(false);

        final SuspendedRecording s = new SuspendedRecording();
        s.engine = engine;
        s.file = recordingFile;
        s.pausedElapsedMs = pausedElapsedMs;
        s.previewDurationMs = engine != null ? engine.getWrittenDurationMs() : pausedElapsedMs;
        s.ownerJid = recordingOwnerJid;
        s.amplitudes = recordedAmplitudesArray();
        if (s.engine != null) {
            s.engine.setAmplitudeListener(null); // break ref to this (dying) view
        }
        // Defensive: never silently clobber a different parked note (would leak
        // its engine). The conflict dialog should prevent two notes existing, but
        // finalize the old one if somehow present.
        if (sSuspended != null && sSuspended.engine != s.engine) {
            final SuspendedRecording old = sSuspended;
            new Thread(() -> {
                if (old.engine != null) old.engine.stopAndFinalize();
                if (old.file != null) old.file.delete();
            }).start();
        }
        sSuspended = s;

        // Detach all recording state from this view so its teardown
        // (onDetachedFromWindow / GC) can't touch the parked engine.
        engine = null;
        recordingFile = null;
        recordedAmplitudes.clear();
        recordingOwnerJid = null;
        suspended = false;
        currentState = State.IDLE;
        setVisibility(GONE);
        recordingBar.setVisibility(GONE);
        lockedLayout.setVisibility(GONE);
        lockContainer.setVisibility(GONE);
    }

    /**
     * Returning to the owning chat: adopt the suspended engine + state from the
     * static holder into THIS view and rebuild the PAUSED preview. No-op if there
     * is no suspended recording.
     */
    public void restoreForNavigation() {
        final SuspendedRecording s = sSuspended;
        if (s == null) {
            return;
        }
        sSuspended = null;
        engine = s.engine;
        recordingFile = s.file;
        pausedElapsedMs = s.pausedElapsedMs;
        previewDurationMs = s.previewDurationMs;
        recordingOwnerJid = s.ownerJid;
        recordedAmplitudes.clear();
        if (s.amplitudes != null) {
            for (final float v : s.amplitudes) {
                recordedAmplitudes.add(v);
            }
        }
        if (engine != null) {
            engine.setAmplitudeListener(this::onEngineAmplitude); // drive THIS view
        }
        suspended = false;
        currentState = State.PAUSED;
        setVisibility(VISIBLE);
        recordingBar.setVisibility(GONE);
        lockedLayout.setVisibility(VISIBLE);
        lockedLayout.setAlpha(1f);
        setKeepScreenOn(true);
        enterPreviewMode();
    }

    /**
     * Silently discard an in-progress / suspended recording: finalize the engine,
     * delete the file, reset to IDLE — WITHOUT firing the listener. Used when the
     * user chooses to drop a note in one chat to start one in another.
     */
    public void discardInProgress() {
        // A suspended note lives in the static holder, not this view.
        final SuspendedRecording s = sSuspended;
        if (s != null) {
            sSuspended = null;
            new Thread(() -> {
                if (s.engine != null) s.engine.stopAndFinalize();
                if (s.file != null) s.file.delete();
            }).start();
            return;
        }
        if (currentState == State.IDLE) {
            return;
        }
        final VoiceRecordingListener saved = listener;
        listener = null;
        suspended = false;
        setVisibility(GONE);
        currentState = State.CANCELLED;
        stopRecording(false);
        listener = saved;
        recordingOwnerJid = null;
    }

    public void lockRecording() {
        if (currentState == State.RECORDING) {
            currentState = State.LOCKED;
            // Switch from recording bar to locked layout
            recordingBar.setVisibility(GONE);
            mHandler.removeCallbacks(mTickExecutor);
            stopDotAnimation();
            stopChevronAnimation();

            // Transfer waveform state to locked waveform. The engine's amplitude
            // callback now targets lockedWaveform (state is LOCKED). Carry the
            // press-and-hold amplitudes across so the locked recorder CONTINUES the
            // existing pattern instead of restarting from empty; clear the source
            // so appendSegmentAmplitudes() doesn't count them twice.
            lockedWaveform.setRecordingMode(true);
            lockedWaveform.seedRecordingAmplitudes(
                    recordingWaveform.snapshotLiveAmplitudes());
            recordingWaveform.clearRecordingAmplitudes();
            showLockedUI();

            // Restart the timer ticker on the locked layout.
            mHandler.postDelayed(mTickExecutor, 500);

            lockContainer.animate()
                    .alpha(0f).setDuration(ANIMATION_DURATION)
                    .withEndAction(() -> lockContainer.setVisibility(GONE))
                    .start();
            if (listener != null) listener.onRecordingLocked();
        } else if (currentState == State.WAITING_FOR_SCO && !pendingLock) {
            // SCO still negotiating — there's no engine to lock yet. Record the
            // intent and flip to the locked UI immediately so the swipe feels
            // instant; beginCaptureNow() commits the LOCKED state once the mic
            // comes up. Mirror the RECORDING path's teardown of the live-bar
            // animations so the locked layout isn't fighting them.
            pendingLock = true;
            recordingBar.setVisibility(GONE);
            mHandler.removeCallbacks(mTickExecutor);
            stopDotAnimation();
            stopChevronAnimation();
            lockedWaveform.setRecordingMode(true);
            showLockedUI();
            lockContainer.animate()
                    .alpha(0f).setDuration(ANIMATION_DURATION)
                    .withEndAction(() -> lockContainer.setVisibility(GONE))
                    .start();
            if (listener != null) listener.onRecordingLocked();
        }
    }

    public void togglePauseResume() {
        if (currentState == State.LOCKED) {
            pauseRecording();
        } else if (currentState == State.PAUSED) {
            resumeRecording();
        }
    }

    private void pauseRecording() {
        if (engine == null) return;

        // Stop feeding the mic but keep the encoder + file alive. The file is
        // flushed so the preview player can read everything recorded so far;
        // resume continues the same continuous stream (no segment join).
        engine.pause();
        if (stopwatch != null && stopwatch.isRunning()) {
            pausedElapsedMs += stopwatch.elapsed(TimeUnit.MILLISECONDS);
            stopwatch.stop();
        }
        stopwatch = null;

        currentState = State.PAUSED;
        mHandler.removeCallbacks(mTickExecutor);
        stopLockedDotAnimation();

        // Capture this portion's amplitudes (the live buffer is reset when the
        // recording mode is re-enabled on resume).
        appendSegmentAmplitudes();
        // Swap the recording UI for the preview UI (dot → play/pause button,
        // waveform → seekable playback waveform) and prepare playback.
        enterPreviewMode();
    }

    private void resumeRecording() {
        if (currentState != State.PAUSED || engine == null) return;

        // Tear down preview playback and its UI, back to the recording layout.
        stopPreviewPlayback();
        exitPreviewMode();

        // Re-seed the live waveform with everything recorded so far so the resumed
        // recording CONTINUES the pattern instead of restarting empty. We move the
        // cumulative amplitudes INTO the live buffer and clear recordedAmplitudes,
        // so the next pause's appendSegmentAmplitudes() re-captures the full buffer
        // without double-counting what we just seeded.
        lockedWaveform.seedRecordingAmplitudes(recordedAmplitudesArray());
        recordedAmplitudes.clear();

        // Resume the same continuous stream — no new segment.
        engine.resume();
        stopwatch = Stopwatch.createStarted();
        currentState = State.LOCKED;

        // Restore dot to full brightness and start pulsing
        lockedDotOrPlay.setAlpha(1f);
        startLockedDotAnimation();
        pauseResumeButton.setImageResource(R.drawable.ic_pause_24dp);
        pauseResumeButton.setColorFilter(onSurface);

        mHandler.postDelayed(mTickExecutor, 500);
    }

    // === Pause-state preview (play back the recorded-so-far) ===

    /** Swap the recording dot for a play/pause button and turn the live
     *  waveform into a seekable playback waveform of the recorded-so-far, then
     *  build a player over the continuous recording file. */
    private void enterPreviewMode() {
        // Dot → play/pause button (enlarged, tappable). Sits left of the
        // waveform's 48dp inset, so the waveform doesn't need to move.
        clearLockedDot();
        lockedDotOrPlay.setAlpha(1f);
        final FrameLayout.LayoutParams dotLp =
                (FrameLayout.LayoutParams) lockedDotOrPlay.getLayoutParams();
        dotLp.width = dp(32);
        dotLp.height = dp(32);
        // Centre the 32dp play button at x=22dp to line up with the 16dp record
        // dot (leftMargin 14) and the 44dp trash button (leftMargin 0) below it.
        dotLp.leftMargin = dp(6);
        dotLp.topMargin = 0;
        lockedDotOrPlay.setLayoutParams(dotLp);
        lockedDotOrPlay.setImageResource(R.drawable.ic_play_arrow_24dp);
        // Match the one-time ("(1)") view icon's colour.
        lockedDotOrPlay.setColorFilter(onSurfaceVariant);
        lockedDotOrPlay.setOnClickListener(v -> togglePreviewPlayback());

        // Waveform → seekable playback waveform (same visual as the chat bubble).
        lockedWaveform.setRecordingMode(false);
        lockedWaveform.setAmplitudes(recordedAmplitudesArray());
        lockedWaveform.setProgress(0f);
        lockedWaveform.setSeekEnabled(true);
        lockedWaveform.setOnSeekListener(this::onPreviewSeek);

        // The pause/resume button becomes the "record again" button.
        pauseResumeButton.setImageResource(R.drawable.ic_mic_24dp);
        pauseResumeButton.setColorFilter(primaryColor);

        // Exact audio length from the encoder; fall back to wall-clock if unknown.
        previewDurationMs = engine != null ? engine.getWrittenDurationMs() : 0;
        if (previewDurationMs <= 0) previewDurationMs = pausedElapsedMs;

        showTotalDurationInTimer();

        // The continuous engine's live ADTS file IS the recorded-so-far audio and
        // is playable as-is (engine.pause() flushed it). No merge needed.
        setupPreviewPlayer();
    }

    private void setupPreviewPlayer() {
        if (recordingFile == null || !recordingFile.exists()) return;
        // Release any leftover player first.
        if (previewPlayer != null) {
            try { previewPlayer.release(); } catch (final Exception ignored) {}
            previewPlayer = null;
        }
        try {
            previewPlayer = new android.media.MediaPlayer();
            previewPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
            previewPlayer.setDataSource(recordingFile.getAbsolutePath());
            previewPlayer.setOnCompletionListener(mp -> {
                mHandler.removeCallbacks(previewTick);
                lockedDotOrPlay.setImageResource(R.drawable.ic_play_arrow_24dp);
                try { previewPlayer.seekTo(0); } catch (final Exception ignored) {}
                lockedWaveform.setProgress(0f);
                showTotalDurationInTimer();
            });
            previewPlayer.prepare();
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not set up voice-note preview player", e);
            stopPreviewPlayback();
        }
    }

    public void togglePreviewPlayback() {
        if (previewPlayer == null) return;
        try {
            if (previewPlayer.isPlaying()) {
                previewPlayer.pause();
                mHandler.removeCallbacks(previewTick);
                lockedDotOrPlay.setImageResource(R.drawable.ic_play_arrow_24dp);
                updatePreviewTimer(previewPlayer.getCurrentPosition());
            } else {
                previewPlayer.start();
                lockedDotOrPlay.setImageResource(R.drawable.ic_pause_24dp);
                mHandler.post(previewTick);
            }
        } catch (final Exception ignored) {}
    }

    private void onPreviewSeek(final float progress) {
        previewSeeking = true;
        mHandler.removeCallbacks(previewSeekEnd);
        mHandler.postDelayed(previewSeekEnd, 200);
        if (previewPlayer != null) {
            try {
                // Use the encoder's exact audio length: ADTS getDuration() is
                // unreliable (no container duration header).
                final int ms = (int) (progress * previewDurationMs);
                previewPlayer.seekTo(ms);
                updatePreviewTimer(ms);
            } catch (final Exception ignored) {}
        }
    }

    private void updatePreviewTimer(final int positionMs) {
        lockedTimer.setText(TimeFrameUtils.formatElapsedTime(positionMs, false));
    }

    private void showTotalDurationInTimer() {
        // Show the real audio length (matches where the playhead ends), falling
        // back to wall-clock before the preview duration is known.
        final long total = previewDurationMs > 0 ? previewDurationMs : pausedElapsedMs;
        lockedTimer.setText(TimeFrameUtils.formatElapsedTime(total, false));
    }

    /** Restore the recording dot + live waveform (idempotent; safe anytime). */
    private void exitPreviewMode() {
        mHandler.removeCallbacks(previewTick);
        mHandler.removeCallbacks(previewSeekEnd);
        previewSeeking = false;
        lockedWaveform.setSeekEnabled(false);
        lockedWaveform.setOnSeekListener(null);
        lockedWaveform.setProgress(0f);
        lockedWaveform.setRecordingMode(true); // resets the live buffer for the next segment
        lockedDotOrPlay.setOnClickListener(null);
        lockedDotOrPlay.setImageDrawable(null);
        lockedDotOrPlay.setColorFilter(null);
        final FrameLayout.LayoutParams dotLp =
                (FrameLayout.LayoutParams) lockedDotOrPlay.getLayoutParams();
        dotLp.width = dp(16);
        dotLp.height = dp(16);
        dotLp.leftMargin = dp(14);
        dotLp.topMargin = dp(2);
        lockedDotOrPlay.setLayoutParams(dotLp);
    }

    private void stopPreviewPlayback() {
        mHandler.removeCallbacks(previewTick);
        if (previewPlayer != null) {
            try { previewPlayer.release(); } catch (final Exception ignored) {}
            previewPlayer = null;
        }
    }

    // Cumulative recorded amplitudes across segments (the live buffer is reset
    // on each resume), captured at each pause/finalize. Drives the preview
    // waveform and the sent note's cached waveform.
    private void appendSegmentAmplitudes() {
        if (recordedAmplitudes.isEmpty() && recordingWaveform != null) {
            appendAmps(recordingWaveform.snapshotLiveAmplitudes());
        }
        if (lockedWaveform != null) {
            appendAmps(lockedWaveform.snapshotLiveAmplitudes());
        }
    }

    private void appendAmps(final float[] a) {
        if (a == null) return;
        for (final float v : a) {
            recordedAmplitudes.add(v);
        }
    }

    private float[] recordedAmplitudesArray() {
        final float[] out = new float[recordedAmplitudes.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = recordedAmplitudes.get(i);
        }
        return out;
    }

    public boolean isRecording() {
        return currentState == State.RECORDING || currentState == State.LOCKED
                || currentState == State.PAUSED;
    }

    /** True while the press is hands-free — locked/paused, OR locked during the
     *  SCO setup wait (pending lock). The touch handler uses this so lifting the
     *  finger after locking (even mid-SCO-setup) does NOT end the recording. */
    public boolean isLockEngaged() {
        return currentState == State.LOCKED
                || currentState == State.PAUSED
                || (currentState == State.WAITING_FOR_SCO && pendingLock);
    }

    public State getCurrentState() {
        return currentState;
    }

    public void setBarHeight(int heightPx) {
        if (recordingBar != null) {
            final FrameLayout.LayoutParams params =
                    (FrameLayout.LayoutParams) recordingBar.getLayoutParams();
            params.height = heightPx;
            recordingBar.setLayoutParams(params);
        }
    }

    public boolean isTooShort() {
        final long total = pausedElapsedMs
                + (stopwatch != null && stopwatch.isRunning()
                        ? stopwatch.elapsed(TimeUnit.MILLISECONDS) : 0);
        return total < MIN_RECORDING_DURATION_MS;
    }

    public void updateSlidePosition(float slideRatio) {
        if (!isSlideInteractive()) return;
        float alpha = 1f - slideRatio;
        slideToCancelLayout.setAlpha(Math.max(alpha, 0f));
        slideToCancelLayout.setTranslationX(-slideRatio * dp(50));
    }

    /** The slide-to-cancel / slide-to-lock gestures are live while actively
     *  recording AND while still WAITING_FOR_SCO before a lock is pending — the
     *  recording bar is on screen for both, so the swipe should track the finger.
     *  Once locked (pending or committed) the live bar is gone, so they stop. */
    private boolean isSlideInteractive() {
        return currentState == State.RECORDING
                || (currentState == State.WAITING_FOR_SCO && !pendingLock);
    }

    public void updateLockSlide(float slideRatio) {
        if (!isSlideInteractive()) return;
        float clamped = Math.min(Math.max(slideRatio, 0f), 1f);
        float scale = 1.0f + (0.15f * clamped);
        lockContainer.setScaleX(scale);
        lockContainer.setScaleY(scale);
        lockContainer.setAlpha(0.7f + (0.3f * clamped));
    }

    public static void animateFabGrow(View fab) {
        fab.animate()
                .scaleX(1.15f).scaleY(1.15f)
                .setDuration(ANIMATION_DURATION)
                .setInterpolator(new OvershootInterpolator(1.5f))
                .start();
    }

    public static void animateFabShrink(View fab) {
        fab.animate()
                .scaleX(1.0f).scaleY(1.0f)
                .setDuration(ANIMATION_DURATION)
                .setInterpolator(new AnticipateOvershootInterpolator(2.0f))
                .start();
    }

    // === UI show/hide ===

    private void showRecordingUI() {
        timerText.setText("0:00");
        slideToCancelLayout.setAlpha(1f);
        slideToCancelLayout.setTranslationX(0);
        slideToCancelLayout.setVisibility(VISIBLE);
        lockedLayout.setVisibility(GONE);

        setVisibility(VISIBLE);
        recordingBar.setVisibility(VISIBLE);
        recordingBar.setTranslationX(recordingBar.getWidth());
        recordingBar.setAlpha(0f);
        recordingBar.animate()
                .translationX(0).alpha(1f)
                .setDuration(ANIMATION_DURATION + 50)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        lockContainer.setAlpha(0f);
        lockContainer.setScaleX(1f);
        lockContainer.setScaleY(1f);
        lockContainer.setVisibility(VISIBLE);
        lockContainer.animate()
                .alpha(0.8f)
                .setStartDelay(LOCK_APPEAR_DELAY)
                .setDuration(ANIMATION_DURATION)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        recordingWaveform.clearRecordingAmplitudes();
        recordingWaveform.setRecordingMode(true);

        startDotAnimation();
        startChevronAnimation();
        mHandler.postDelayed(mTickExecutor, 500);
    }

    private void showLockedUI() {
        lockedLayout.setAlpha(0f);
        lockedLayout.setVisibility(VISIBLE);
        lockedLayout.animate().alpha(1f).setDuration(ANIMATION_DURATION).start();

        // Show recording dot (custom drawn) and pause button
        lockedDotOrPlay.setImageDrawable(null);
        lockedDotOrPlay.setColorFilter(null);
        lockedDotOrPlay.setOnClickListener(null);
        startLockedDotAnimation();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            pauseResumeButton.setVisibility(VISIBLE);
            pauseResumeButton.setImageResource(R.drawable.ic_pause_24dp);
            pauseResumeButton.setColorFilter(onSurface);
        } else {
            pauseResumeButton.setVisibility(GONE);
        }

        // Sync timer
        final long elapsed = pausedElapsedMs
                + (stopwatch != null && stopwatch.isRunning()
                        ? stopwatch.elapsed(TimeUnit.MILLISECONDS) : 0);
        lockedTimer.setText(TimeFrameUtils.formatElapsedTime(elapsed, false));
    }

    private void hideRecordingUI(final boolean send) {
        final View visibleBar = recordingBar.getVisibility() == VISIBLE ? recordingBar : lockedLayout;
        if (send) {
            // Sent: clear the recorder UI instantly, no animation — the note is
            // already on its way, so an exit animation only adds visual latency.
            visibleBar.animate().cancel();
            setVisibility(GONE);
            recordingBar.setVisibility(GONE);
            lockedLayout.setVisibility(GONE);
            visibleBar.setTranslationX(0);
            visibleBar.setTranslationY(0);
            visibleBar.setAlpha(1f);
            lockContainer.setVisibility(GONE);
            return;
        }
        // Cancelled/discarded: slide the bar LEFT + fade — the "thrown away"
        // gesture.
        visibleBar.animate()
                .alpha(0f)
                .translationX(-visibleBar.getWidth())
                .setDuration(ANIMATION_DURATION)
                .setInterpolator(new LinearInterpolator())
                .withEndAction(() -> {
                    setVisibility(GONE);
                    recordingBar.setVisibility(GONE);
                    lockedLayout.setVisibility(GONE);
                    visibleBar.setTranslationX(0);
                    visibleBar.setTranslationY(0);
                    visibleBar.setAlpha(1f);
                })
                .start();
        lockContainer.setVisibility(GONE);
    }

    // === Animations ===

    private void startDotAnimation() {
        dotAnimator = ObjectAnimator.ofFloat(dotView, "alpha", 0.15f, 1f);
        dotAnimator.setDuration(700);
        dotAnimator.setRepeatCount(ValueAnimator.INFINITE);
        dotAnimator.setRepeatMode(ValueAnimator.REVERSE);
        dotAnimator.start();
    }

    private void stopDotAnimation() {
        if (dotAnimator != null) {
            dotAnimator.cancel();
            dotAnimator = null;
        }
        dotView.setAlpha(1f);
    }

    private void startLockedDotAnimation() {
        // Use a red circle background on the dot/play button
        final GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(COLOR_RECORDING_RED);
        bg.setSize(dp(16), dp(16));
        lockedDotOrPlay.setBackground(bg);
        lockedDotOrPlay.setImageDrawable(null);

        lockedDotAnimator = ObjectAnimator.ofFloat(lockedDotOrPlay, "alpha", 0.15f, 1f);
        lockedDotAnimator.setDuration(700);
        lockedDotAnimator.setRepeatCount(ValueAnimator.INFINITE);
        lockedDotAnimator.setRepeatMode(ValueAnimator.REVERSE);
        lockedDotAnimator.start();
    }

    private void stopLockedDotAnimation() {
        if (lockedDotAnimator != null) {
            lockedDotAnimator.cancel();
            lockedDotAnimator = null;
        }
        lockedDotOrPlay.setAlpha(1f);
    }

    private void clearLockedDot() {
        stopLockedDotAnimation();
        lockedDotOrPlay.setBackground(null);
    }

    private void startChevronAnimation() {
        chevronAnimator = ObjectAnimator.ofFloat(slideToCancelArrow, "translationX", 0, dp(-8));
        chevronAnimator.setDuration(800);
        chevronAnimator.setRepeatCount(ValueAnimator.INFINITE);
        chevronAnimator.setRepeatMode(ValueAnimator.REVERSE);
        chevronAnimator.setInterpolator(new LinearInterpolator());
        chevronAnimator.start();
    }

    private void stopChevronAnimation() {
        if (chevronAnimator != null) {
            chevronAnimator.cancel();
            chevronAnimator = null;
        }
    }

    private void tick() {
        if (currentState == State.LOCKED && stopwatch != null && stopwatch.isRunning()) {
            final long elapsed = pausedElapsedMs + stopwatch.elapsed(TimeUnit.MILLISECONDS);
            lockedTimer.setText(TimeFrameUtils.formatElapsedTime(elapsed, false));
        }
        if (currentState == State.RECORDING && stopwatch != null && stopwatch.isRunning()) {
            timerText.setText(TimeFrameUtils.formatElapsedTime(
                    stopwatch.elapsed(TimeUnit.MILLISECONDS), false));
        }
    }

    // === File handling ===

    public void setConversationJid(final String jid) {
        this.conversationJid = jid;
    }

    private File generateOutputFilename() {
        final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US);
        final String filename = String.format("RECORDING_%s.m4a", dateFormat.format(new Date()));
        final File parentDirectory;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            parentDirectory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_RECORDINGS);
        } else {
            parentDirectory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        }
        File appDirectory = new File(parentDirectory, getContext().getString(R.string.app_name));
        if (conversationJid != null && !conversationJid.isEmpty()) {
            final String sanitized = conversationJid.replaceAll("[^a-zA-Z0-9@._-]", "_");
            appDirectory = new File(new File(appDirectory, sanitized), "Sent");
        }
        return new File(appDirectory, filename);
    }

    private android.media.AudioFocusRequest mAudioFocusRequest;
    private final AudioManager.OnAudioFocusChangeListener mFocusListener =
            focusChange -> { /* nothing to do — recording isn't itself playing */ };

    private void requestRecordingAudioFocus() {
        final AudioManager am =
                (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                final android.media.AudioAttributes attrs =
                        new android.media.AudioAttributes.Builder()
                                .setUsage(
                                        android.media.AudioAttributes
                                                .USAGE_VOICE_COMMUNICATION)
                                .setContentType(
                                        android.media.AudioAttributes
                                                .CONTENT_TYPE_SPEECH)
                                .build();
                mAudioFocusRequest =
                        new android.media.AudioFocusRequest.Builder(
                                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                                .setAudioAttributes(attrs)
                                .setOnAudioFocusChangeListener(mFocusListener)
                                .build();
                am.requestAudioFocus(mAudioFocusRequest);
            } else {
                am.requestAudioFocus(
                        mFocusListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (final Exception e) {
            Log.w(eu.siacs.conversations.Config.LOGTAG, "audio focus request failed", e);
        }
    }

    private void releaseRecordingAudioFocus() {
        final AudioManager am =
                (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (mAudioFocusRequest != null) {
                    am.abandonAudioFocusRequest(mAudioFocusRequest);
                    mAudioFocusRequest = null;
                }
            } else {
                am.abandonAudioFocus(mFocusListener);
            }
        } catch (final Exception ignored) {
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        // A suspended recording is intentionally kept alive across navigation
        // (the view may detach when leaving the chat) — don't cancel it here.
        if (!suspended && (isRecording() || currentState == State.WAITING_FOR_SCO)) {
            cancelRecording();
        }
        if (scoReceiverRegistered) {
            try {
                getContext().unregisterReceiver(scoStateReceiver);
            } catch (final Exception ignored) {
            }
            scoReceiverRegistered = false;
        }
        unregisterCommDeviceListener();
        stopBluetoothSco();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // Modern devices listen for the communication-device change instead of the
        // deprecated SCO broadcast — register that and skip the receiver.
        if (useModernSco()) {
            registerCommDeviceListener();
            return;
        }
        if (!scoReceiverRegistered) {
            try {
                final android.content.IntentFilter filter = new android.content.IntentFilter(
                        AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    getContext().registerReceiver(
                            scoStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    getContext().registerReceiver(scoStateReceiver, filter);
                }
                scoReceiverRegistered = true;
            } catch (final Exception e) {
                Log.w(Config.LOGTAG, "Failed to register SCO state receiver", e);
            }
        }
    }

    /** Simple custom view that draws a filled red circle. */
    private static class RecordingDotView extends View {
        private final Paint paint;

        public RecordingDotView(Context context) {
            super(context);
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(COLOR_RECORDING_RED);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            canvas.drawCircle(cx, cy, Math.min(cx, cy), paint);
        }
    }
}
