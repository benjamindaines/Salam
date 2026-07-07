package eu.siacs.conversations.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import eu.siacs.conversations.Config;

public class WaveformView extends View {

    private static final float BAR_WIDTH_DP = 3f;
    private static final float BAR_GAP_DP = 1.5f;
    private static final float BAR_MIN_HEIGHT_FRACTION = 0.08f;
    private static final float BAR_CORNER_RADIUS_DP = 1.5f;
    private static final int DEFAULT_HEIGHT_DP = 32;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, float[]> CACHE = new LruCache<>(64);

    // ===== On-disk waveform cache =====
    // The in-memory LruCache above holds the last 64 waveforms — anything
    // beyond that, or anything that survived process death, used to
    // re-run MediaExtractor + MediaCodec on every chat open (the "voice
    // re-renders from time to time" the user reported). Each waveform
    // is a tiny float[80] (~320 bytes), so persisting them in
    // getCacheDir() is essentially free and the OS owns the reclaim
    // policy. Format: 4-byte version + 4-byte int N + N float32s.
    private static final String WAVEFORM_CACHE_DIR = "waveforms";
    private static final String WAVEFORM_CACHE_EXT = ".wf";
    /** ASCII 'WF01'. Bump if the on-disk layout or NUM_BARS changes —
     *  readWaveformCache will then silently miss and we re-extract. */
    private static final int WAVEFORM_CACHE_MAGIC = 0x57463031;

    public interface OnSeekListener {
        void onSeek(float progress);
    }

    // Playback state
    private float[] amplitudes;
    private float progress;
    private boolean seekEnabled;
    private OnSeekListener seekListener;

    // Recording state
    private boolean recordingMode;
    private float[] liveBuffer = new float[256];
    private int liveCount;

    // Paints
    private final Paint playedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unplayedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int playheadColor = 0;

    // Dimensions (px)
    private float barWidth;
    private float barGap;
    private float cornerRadius;
    private float topPad;
    private float bottomPad;
    private float playheadRadius;
    private int defaultHeightPx;
    private final RectF barRect = new RectF();

    // Placeholder waveform (pre-computed)
    private static final float[] PLACEHOLDER;
    static {
        PLACEHOLDER = new float[80];
        for (int i = 0; i < 80; i++) {
            PLACEHOLDER[i] = 0.12f + 0.08f * (float) Math.sin(i * 0.7);
        }
    }

    // File tracking for async loading
    private String currentFilePath;

    public WaveformView(Context context) {
        super(context);
        init();
    }

    public WaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public WaveformView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        barWidth = dp(BAR_WIDTH_DP);
        barGap = dp(BAR_GAP_DP);
        cornerRadius = dp(BAR_CORNER_RADIUS_DP);
        topPad = dp(2);
        bottomPad = dp(8);
        playheadRadius = dp(6f);
        defaultHeightPx = (int) dp(DEFAULT_HEIGHT_DP);
        playedPaint.setColor(0xFF6200EE);
        unplayedPaint.setColor(0x666200EE);
    }

    private float dp(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    // === Public API ===

    public void setColors(int playedColor, int unplayedColor) {
        playedPaint.setColor(playedColor);
        unplayedPaint.setColor(unplayedColor);
        invalidate();
    }

    public void setPlayheadColor(int color) {
        if (this.playheadColor != color) {
            this.playheadColor = color;
            invalidate();
        }
    }

    public void setProgress(float progress) {
        this.progress = Math.max(0f, Math.min(1f, progress));
        invalidate();
    }

    public void setSeekEnabled(boolean enabled) {
        this.seekEnabled = enabled;
    }

    public boolean isSeekEnabled() {
        return this.seekEnabled;
    }

    public void setOnSeekListener(OnSeekListener listener) {
        this.seekListener = listener;
    }

    public void setAmplitudes(float[] amplitudes) {
        this.amplitudes = amplitudes;
        this.recordingMode = false;
        invalidate();
    }

    public float[] snapshotLiveAmplitudes() {
        final int count = liveCount;
        if (count == 0) return null;
        final float[] copy = new float[count];
        System.arraycopy(liveBuffer, 0, copy, 0, count);
        return copy;
    }

    /**
     * Normalize and downsample raw amplitudes to the extractor's bar count
     * and store them in the cache under the given path. Used to avoid
     * re-extracting amplitudes from a file we just recorded.
     *
     * <p>When {@code context} is non-null, the result is also persisted
     * to the on-disk waveform cache so the freshly-recorded note
     * doesn't need a one-time decode pass the next time the user opens
     * the chat (it would otherwise miss the in-memory tier after
     * process death and run through the slow extractor path).</p>
     */
    public static void primeCache(final Context context, final String path, final float[] rawAmplitudes) {
        if (path == null || rawAmplitudes == null || rawAmplitudes.length == 0) return;
        float maxPeak = 0f;
        for (final float v : rawAmplitudes) if (v > maxPeak) maxPeak = v;
        if (maxPeak == 0f) maxPeak = 1f;
        final int numBars = 80;
        final float[] result = new float[numBars];
        final float step = (float) rawAmplitudes.length / numBars;
        for (int i = 0; i < numBars; i++) {
            final int start = (int) (i * step);
            final int end = Math.min((int) ((i + 1) * step), rawAmplitudes.length);
            float peak = 0f;
            for (int j = start; j < end; j++) {
                if (rawAmplitudes[j] > peak) peak = rawAmplitudes[j];
            }
            result[i] = peak / maxPeak;
        }
        CACHE.put(path, result);
        if (context != null) {
            // Disk write off the main thread — same EXECUTOR the
            // extraction path uses so we never contend with it.
            final Context appCtx = context.getApplicationContext();
            final float[] snapshot = result;
            EXECUTOR.execute(() ->
                    writeWaveformCache(waveformCacheFile(appCtx, path), snapshot));
        }
    }

    /** Back-compat shim: callers that don't have a Context handy still
     *  prime the memory tier. They miss the disk persistence; the next
     *  cold scroll-in repopulates it via the extractor path. */
    public static void primeCache(final String path, final float[] rawAmplitudes) {
        primeCache(null, path, rawAmplitudes);
    }

    public void setAudioFile(final File file) {
        if (file == null || !file.exists()) {
            amplitudes = null;
            currentFilePath = null;
            invalidate();
            return;
        }

        final String path = file.getAbsolutePath();
        this.currentFilePath = path;

        // Tier 1: in-memory cache (hot path — same chat session).
        final float[] cached = CACHE.get(path);
        if (cached != null) {
            this.amplitudes = cached;
            invalidate();
            return;
        }

        amplitudes = null;
        invalidate();

        // Snapshot Context so the background thread doesn't have to
        // touch the View (which is only safe on the main thread).
        final Context ctx = getContext().getApplicationContext();

        EXECUTOR.execute(() -> {
            // Tier 2: on-disk cache — populated by previous extractions
            // in any prior process. Cheap (328 bytes, single open+read).
            final File cacheFile = waveformCacheFile(ctx, path);
            float[] result = readWaveformCache(cacheFile);
            if (result == null) {
                // Tier 3: extract from scratch — the slow path the cache
                // tiers exist to avoid. Persist on success so the next
                // chat-open hits Tier 2 instead.
                result = extractWaveform(path, 80);
                if (result != null) {
                    writeWaveformCache(cacheFile, result);
                }
            }
            if (result != null) {
                CACHE.put(path, result);
            }
            final float[] toApply = result;
            MAIN.post(() -> {
                if (path.equals(currentFilePath)) {
                    this.amplitudes = toApply;
                    invalidate();
                }
            });
        });
    }

    /**
     * Warm the waveform cache for an audio file off the main thread, so the
     * bubble shows its waveform instantly on chat-open instead of extracting it
     * live while the user watches it draw. Call when a voice note finishes
     * downloading. No-op if the path is missing or already cached (memory or
     * disk). Uses the same path key + 80-bar extraction as {@link #setAudioFile},
     * so the warmed entry is a direct hit there. The live extraction in
     * setAudioFile remains the fallback for anything not prefetched.
     */
    public static void prefetch(final Context context, final String path) {
        if (context == null || path == null) return;
        if (CACHE.get(path) != null) return;
        final Context appCtx = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                final File cacheFile = waveformCacheFile(appCtx, path);
                if (readWaveformCache(cacheFile) != null) return;
                final File audio = new File(path);
                if (!audio.isFile() || audio.length() == 0) return;
                final float[] result = extractWaveform(path, 80);
                if (result != null) {
                    writeWaveformCache(cacheFile, result);
                    CACHE.put(path, result);
                }
            } catch (final Exception e) {
                // Best-effort prewarm; the live extraction path is the fallback.
            }
        });
    }

    // ===== Disk-cache helpers =====

    /** Stable per-file cache path: SHA-1 of the absolute file path,
     *  hex-encoded, under getCacheDir()/waveforms/. Avoids dragging
     *  the Message UUID into setAudioFile's signature — FileBackend
     *  routes attachments to stable per-UUID paths anyway, so the path
     *  hash collides exactly when the file is the same. */
    private static File waveformCacheFile(final Context context, final String audioPath) {
        final File dir = new File(context.getCacheDir(), WAVEFORM_CACHE_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sha1Hex(audioPath) + WAVEFORM_CACHE_EXT);
    }

    private static String sha1Hex(final String s) {
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-1");
            final byte[] hash = md.digest(s.getBytes("UTF-8"));
            final StringBuilder sb = new StringBuilder(hash.length * 2);
            for (final byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (final Exception e) {
            // Fallback — abs(hashCode) is collision-prone but better
            // than failing entirely; SHA-1 should always be present.
            return Integer.toHexString(s.hashCode());
        }
    }

    private static float[] readWaveformCache(final File file) {
        if (file == null || !file.isFile()) return null;
        try (final DataInputStream in =
                new DataInputStream(new FileInputStream(file))) {
            if (in.readInt() != WAVEFORM_CACHE_MAGIC) return null;
            final int n = in.readInt();
            if (n <= 0 || n > 1024) return null; // sanity bound
            final float[] out = new float[n];
            for (int i = 0; i < n; i++) out[i] = in.readFloat();
            return out;
        } catch (final Exception e) {
            // Truncated / malformed / IO error — pretend it isn't there
            // and let the extraction path repopulate. Don't delete the
            // file; the next write will overwrite atomically.
            return null;
        }
    }

    private static void writeWaveformCache(final File file, final float[] amps) {
        if (file == null || amps == null) return;
        // Tmp + rename so a process kill mid-write can't leave a
        // partially-flushed cache file that future reads would
        // mistake for valid data.
        final File tmp = new File(file.getAbsolutePath() + ".tmp");
        try (final DataOutputStream out =
                new DataOutputStream(new FileOutputStream(tmp))) {
            out.writeInt(WAVEFORM_CACHE_MAGIC);
            out.writeInt(amps.length);
            for (final float a : amps) out.writeFloat(a);
        } catch (final Exception e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(file)) {
            // rename can fail on some filesystems when the dest exists
            // — fall back to delete-then-rename.
            file.delete();
            if (!tmp.renameTo(file)) tmp.delete();
        }
    }

    // === Recording mode ===

    public void setRecordingMode(boolean recording) {
        this.recordingMode = recording;
        if (recording) {
            liveCount = 0;
        }
        invalidate();
    }

    private static final int LIVE_BUFFER_MAX = 8192;

    public void addRecordingAmplitude(float amplitude) {
        if (liveCount == liveBuffer.length && liveBuffer.length < LIVE_BUFFER_MAX) {
            liveBuffer = java.util.Arrays.copyOf(liveBuffer,
                    Math.min(liveBuffer.length * 2, LIVE_BUFFER_MAX));
        }
        if (liveCount >= liveBuffer.length) return;
        liveBuffer[liveCount++] = Math.max(0f, Math.min(1f, amplitude));
        invalidate();
    }

    public void clearRecordingAmplitudes() {
        liveCount = 0;
        invalidate();
    }

    /** Pre-fill the live recording buffer with previously-captured amplitudes so a
     *  transferred (press→lock) or resumed (pause→record) recording CONTINUES the
     *  existing waveform instead of restarting from empty. Caller must already be
     *  in recording mode (setRecordingMode(true) resets the buffer). */
    public void seedRecordingAmplitudes(final float[] amps) {
        if (amps == null) {
            return;
        }
        for (final float a : amps) {
            addRecordingAmplitude(a);
        }
    }

    // === Measurement ===

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        final int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        final int desiredHeight = defaultHeightPx;

        final int height;
        if (heightMode == MeasureSpec.EXACTLY) {
            height = heightSize;
        } else if (heightMode == MeasureSpec.AT_MOST) {
            height = Math.min(desiredHeight, heightSize);
        } else {
            height = desiredHeight;
        }

        setMeasuredDimension(resolveSize(MeasureSpec.getSize(widthMeasureSpec), widthMeasureSpec),
                height);
    }

    // === Drawing ===

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        // Inset the drawable area by playheadRadius on both sides so the playhead
        // circle stays fully inside view bounds at progress 0 and progress 1.
        final float playheadInset = recordingMode ? 0f : playheadRadius;
        final int width =
                (int) (getWidth() - getPaddingLeft() - getPaddingRight() - 2 * playheadInset);
        final int height = getHeight() - getPaddingTop() - getPaddingBottom();
        if (width <= 0 || height <= 0) return;

        final int barCount = Math.max(1, (int) (width / (barWidth + barGap)));
        final float totalBarSpace = barCount * barWidth + (barCount - 1) * barGap;
        final float startX =
                getPaddingLeft() + playheadInset + (width - totalBarSpace) / 2f;
        final float topPad = this.topPad;
        final float bottomPad = this.bottomPad;
        final float drawHeight = height - topPad - bottomPad;
        final float centerY = getPaddingTop() + topPad + drawHeight / 2f;
        final float maxBarHeight = drawHeight;
        final float minBarHeight = maxBarHeight * BAR_MIN_HEIGHT_FRACTION;

        if (recordingMode) {
            drawRecordingBars(canvas, barCount, startX, centerY, maxBarHeight, minBarHeight);
        } else {
            drawPlaybackBars(canvas, barCount, startX, centerY, maxBarHeight, minBarHeight);
            if (playheadColor != 0) {
                drawPlayhead(canvas, startX, centerY, barCount);
            }
        }
    }

    private void drawPlayhead(Canvas canvas, float startX, float centerY, int barCount) {
        final float totalBarSpace = barCount * barWidth + (barCount - 1) * barGap;
        final float x = startX + totalBarSpace * progress;
        playheadPaint.setColor(playheadColor);
        canvas.drawCircle(x, centerY, playheadRadius, playheadPaint);
    }

    private void drawPlaybackBars(Canvas canvas, int barCount, float startX, float centerY,
            float maxBarHeight, float minBarHeight) {
        final float[] data = amplitudes;

        for (int i = 0; i < barCount; i++) {
            final float amplitude;
            if (data != null && data.length > 0) {
                // Use peak within the bar's range so the shape looks the same at any width
                final float rangeStart = (float) i / barCount * data.length;
                final float rangeEnd = (float) (i + 1) / barCount * data.length;
                final int lo = (int) rangeStart;
                final int hi = Math.min((int) Math.ceil(rangeEnd), data.length);
                float peak = 0;
                for (int j = lo; j < hi; j++) {
                    if (data[j] > peak) peak = data[j];
                }
                amplitude = peak;
            } else {
                final int pi = Math.min(i % PLACEHOLDER.length, PLACEHOLDER.length - 1);
                amplitude = PLACEHOLDER[pi];
            }

            final float barHeight = minBarHeight + amplitude * (maxBarHeight - minBarHeight);
            final float x = startX + i * (barWidth + barGap);
            barRect.set(x, centerY - barHeight / 2f, x + barWidth, centerY + barHeight / 2f);

            final boolean isPlayed = progress > 0f && (float) i / barCount < progress;
            canvas.drawRoundRect(barRect, cornerRadius, cornerRadius,
                    isPlayed ? playedPaint : unplayedPaint);
        }
    }

    private void drawRecordingBars(Canvas canvas, int barCount, float startX, float centerY,
            float maxBarHeight, float minBarHeight) {
        final int liveSize = liveCount;
        // Always show the most recent barCount entries, right-aligned
        final int startIdx = Math.max(0, liveSize - barCount);
        final int barsWithData = Math.min(liveSize, barCount);
        final int emptyBars = barCount - barsWithData;

        for (int i = 0; i < barCount; i++) {
            final float amplitude = (i < emptyBars) ? 0f
                    : liveBuffer[startIdx + (i - emptyBars)];

            final float barHeight = minBarHeight + amplitude * (maxBarHeight - minBarHeight);
            final float x = startX + i * (barWidth + barGap);
            barRect.set(x, centerY - barHeight / 2f, x + barWidth, centerY + barHeight / 2f);
            canvas.drawRoundRect(barRect, cornerRadius, cornerRadius, playedPaint);
        }
    }

    // === Touch handling ===

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!seekEnabled || seekListener == null) {
            return super.onTouchEvent(event);
        }

        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                // fall through
            case MotionEvent.ACTION_MOVE:
                final float x = event.getX() - getPaddingLeft();
                final float w = getWidth() - getPaddingLeft() - getPaddingRight();
                final float seekProgress = Math.max(0f, Math.min(1f, x / w));
                progress = seekProgress;
                seekListener.onSeek(seekProgress);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return super.onTouchEvent(event);
    }

    // === Waveform extraction ===

    public static float[] extractWaveformStatic(final String filePath, final int numBars) {
        return extractWaveformStatic(null, filePath, numBars);
    }

    /**
     * Cached off-UI waveform extraction. The web companion serves the SAME voice
     * note repeatedly (background prefetch, chat open, re-open, every reconnect
     * refetch), and the old uncached path re-ran the full MediaCodec decode each
     * time — 100-500ms per note on weak SoCs, all serialized on the delta thread.
     * Cache is keyed by path + numBars so it can never hand back an array of the
     * wrong bar count. With a Context the result also persists to the same
     * on-disk cache the UI uses, so it survives a process restart.
     */
    public static float[] extractWaveformStatic(final Context context, final String filePath, final int numBars) {
        if (filePath == null) return null;
        final String key = filePath + '#' + numBars;
        final float[] mem = CACHE.get(key);
        if (mem != null) return mem;
        File cacheFile = null;
        if (context != null) {
            try {
                cacheFile = waveformCacheFile(context, key);
                final float[] disk = readWaveformCache(cacheFile);
                if (disk != null) { CACHE.put(key, disk); return disk; }
            } catch (final Exception ignored) {}
        }
        final float[] result = extractWaveform(filePath, numBars);
        if (result != null) {
            CACHE.put(key, result);
            if (cacheFile != null) {
                try { writeWaveformCache(cacheFile, result); } catch (final Exception ignored) {}
            }
        }
        return result;
    }

    private static float[] extractWaveform(String filePath, int numBars) {
        MediaExtractor extractor = null;
        MediaCodec codec = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(filePath);

            int audioTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                final MediaFormat f = extractor.getTrackFormat(i);
                final String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    format = f;
                    break;
                }
            }
            if (audioTrack == -1) return null;

            extractor.selectTrack(audioTrack);
            final String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            float[] peaks = new float[256];
            int peakCount = 0;
            final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;

            while (!outputDone) {
                if (!inputDone) {
                    final int inputIndex = codec.dequeueInputBuffer(10_000);
                    if (inputIndex >= 0) {
                        final ByteBuffer inputBuffer = codec.getInputBuffer(inputIndex);
                        final int sampleSize = extractor.readSampleData(inputBuffer, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, sampleSize,
                                    extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }

                final int outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000);
                if (outputIndex >= 0) {
                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }

                    final ByteBuffer outputBuffer = codec.getOutputBuffer(outputIndex);
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        outputBuffer.order(ByteOrder.LITTLE_ENDIAN);
                        float peak = 0;
                        final int sampleCount = bufferInfo.size / 2;
                        for (int i = 0; i < sampleCount; i++) {
                            final float sample = Math.abs(outputBuffer.getShort() / 32768f);
                            if (sample > peak) peak = sample;
                        }
                        if (peakCount == peaks.length) {
                            peaks = java.util.Arrays.copyOf(peaks, peaks.length * 2);
                        }
                        peaks[peakCount++] = peak;
                    }
                    codec.releaseOutputBuffer(outputIndex, false);
                }
            }

            if (peakCount == 0) return null;

            // Normalize and downsample to numBars
            float maxPeak = 0;
            for (int i = 0; i < peakCount; i++) {
                if (peaks[i] > maxPeak) maxPeak = peaks[i];
            }
            if (maxPeak == 0) maxPeak = 1;

            final float[] result = new float[numBars];
            final float step = (float) peakCount / numBars;
            for (int i = 0; i < numBars; i++) {
                final int start = (int) (i * step);
                final int end = Math.min((int) ((i + 1) * step), peakCount);
                float barPeak = 0;
                for (int j = start; j < end; j++) {
                    if (peaks[j] > barPeak) barPeak = peaks[j];
                }
                result[i] = barPeak / maxPeak;
            }
            return result;

        } catch (final Exception e) {
            Log.d(Config.LOGTAG, "waveform extraction failed for " + filePath, e);
            return null;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (final Exception ignored) {}
                try { codec.release(); } catch (final Exception ignored) {}
            }
            if (extractor != null) {
                try { extractor.release(); } catch (final Exception ignored) {}
            }
        }
    }
}
