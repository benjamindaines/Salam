package eu.siacs.conversations.utils;

import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.os.Handler;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Single continuous voice recorder built on {@link AudioRecord} +
 * {@link MediaCodec} (AAC-LC) writing one self-framing ADTS {@code .aac} stream.
 *
 * <p>Unlike {@link android.media.MediaRecorder}, this supports a true
 * <em>pause</em> that does not finalize the stream: pausing simply stops feeding
 * microphone audio into the encoder (the encoder, file, and PTS clock stay
 * alive), and resuming continues appending to the very same stream. Because
 * there is only ever one continuous AAC stream, there are no segment joins —
 * hence no per-segment encoder-priming gaps and no {@code MediaRecorder.stop()}
 * tail-truncation between pauses. The whole note is primed exactly once at the
 * start, like any ordinary single-take recording.</p>
 *
 * <p>The on-disk format is raw ADTS so the file is playable at any point
 * (no {@code moov} atom is needed), which the paused-state preview relies on.
 * On finalize the ADTS stream is losslessly remuxed into an MP4 ({@code .m4a})
 * container via {@link #finalizeToMp4(File)} so the sent voice note matches the
 * app's existing {@code .m4a} pipeline.</p>
 */
public final class ContinuousVoiceRecorder {

    public interface AmplitudeListener {
        /** Called on the main thread with a 0..1 normalized level per ~85 ms. */
        void onAmplitude(float normalized);
    }

    private static final String TAG = "ContinuousVoiceRec";

    private static final int SAMPLE_RATE = 24_000;
    private static final int BIT_RATE = 32_000;
    private static final int CHANNEL_COUNT = 1;
    // ~85 ms read chunk (2048 frames * 2 bytes) -> roughly one amplitude sample
    // per 85 ms, matching the old waveform cadence.
    private static final int READ_SAMPLES = 2048;
    private static final int READ_BYTES = READ_SAMPLES * 2;

    private final Handler mainHandler;
    private volatile AmplitudeListener amplitudeListener;

    private AudioRecord audioRecord;
    private MediaCodec encoder;
    private OutputStream out;
    private File file;
    private Thread thread;

    private volatile boolean running;
    private volatile boolean pauseRequested;
    private volatile CountDownLatch pauseLatch;

    private long totalSamples;
    private int maxAmpSinceEmit;
    private volatile long framesWritten; // AAC frames flushed to the file

    public ContinuousVoiceRecorder(final Handler mainHandler,
                                   final AmplitudeListener amplitudeListener) {
        this.mainHandler = mainHandler;
        this.amplitudeListener = amplitudeListener;
    }

    public File getFile() {
        return file;
    }

    /** Re-point the amplitude callback (e.g. when a new view adopts a suspended
     *  engine across chat navigation). Pass null to detach. */
    public void setAmplitudeListener(final AmplitudeListener listener) {
        this.amplitudeListener = listener;
    }

    /**
     * Exact duration (ms) of the audio flushed to the file so far, derived from
     * the number of AAC frames written (1024 PCM samples each). This matches what
     * a player reports as the clip length far more reliably than wall-clock time
     * or ADTS {@code getDuration()}. Safe to read after {@link #pause()} returns.
     */
    public long getWrittenDurationMs() {
        return framesWritten * 1_024L * 1_000L / SAMPLE_RATE;
    }

    /**
     * Open the mic + encoder and begin capturing into {@code outputAac}.
     *
     * @param outputAac     destination ADTS {@code .aac} file (overwritten)
     * @param audioSource   one of {@link android.media.MediaRecorder.AudioSource}
     * @param preferred     preferred input device (e.g. wired headset mic), or null
     * @return true on success; false if the mic/encoder could not be opened
     */
    public boolean start(final File outputAac, final int audioSource,
                         final AudioDeviceInfo preferred) {
        this.file = outputAac;
        final int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final int recBufSize = Math.max(minBuf, READ_BYTES * 8);
        try {
            audioRecord = new AudioRecord(audioSource, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, recBufSize);
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize");
                releaseQuietly();
                return false;
            }
            if (preferred != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    audioRecord.setPreferredDevice(preferred);
                } catch (final Exception ignored) {
                }
            }

            final MediaFormat format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNEL_COUNT);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, READ_BYTES * 2);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            out = new FileOutputStream(file);
        } catch (final Exception e) {
            Log.e(TAG, "could not start continuous recorder", e);
            releaseQuietly();
            return false;
        }

        running = true;
        pauseRequested = false;
        totalSamples = 0;
        maxAmpSinceEmit = 0;
        thread = new Thread(this::recordLoop, "voice-note-recorder");
        thread.start();
        return true;
    }

    /**
     * Stop feeding the mic; the encoder, file and PTS clock stay alive so
     * {@link #resume()} can continue the same stream. Blocks (bounded) until the
     * recording thread has stopped the mic and flushed the file, so a paused-state
     * preview sees a complete file.
     */
    public void pause() {
        if (!running || pauseRequested) return;
        final CountDownLatch latch = new CountDownLatch(1);
        pauseLatch = latch;
        pauseRequested = true;
        try {
            latch.await(200, TimeUnit.MILLISECONDS);
        } catch (final InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** Resume appending mic audio to the same continuous stream. */
    public void resume() {
        if (!running) return;
        pauseRequested = false;
    }

    /**
     * Stop recording, drain the encoder (so no audio is lost), close the file
     * and return the completed ADTS {@code .aac}. Safe to call from a background
     * thread; blocks until the recording thread has finished.
     */
    public File stopAndFinalize() {
        running = false;
        final Thread t = thread;
        if (t != null) {
            try {
                t.join(2000);
            } catch (final InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        thread = null;
        return file;
    }

    // === recording thread ===

    private void recordLoop() {
        final byte[] pcm = new byte[READ_BYTES];
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean micActive = false;
        try {
            audioRecord.startRecording();
            micActive = true;
            while (running) {
                if (pauseRequested && micActive) {
                    audioRecord.stop();
                    micActive = false;
                    drainEncoder(info, false);
                    flushFile();
                    final CountDownLatch latch = pauseLatch;
                    if (latch != null) latch.countDown();
                } else if (!pauseRequested && !micActive) {
                    audioRecord.startRecording();
                    micActive = true;
                }

                if (!micActive) {
                    // Paused: do not read or write; keep the file static so the
                    // preview player can read it safely.
                    Thread.sleep(20);
                    continue;
                }

                final int read = audioRecord.read(pcm, 0, pcm.length);
                if (read > 0) {
                    emitAmplitude(pcm, read);
                    feedEncoder(pcm, read, false);
                    drainEncoder(info, false);
                }
            }
            // Final drain: signal end-of-stream so the encoder flushes every
            // remaining frame (no tail loss), then drain to EOS.
            if (micActive) {
                audioRecord.stop();
            }
            feedEncoder(null, 0, true);
            drainEncoder(info, true);
            flushFile();
        } catch (final Exception e) {
            Log.e(TAG, "recording loop failed", e);
        } finally {
            final CountDownLatch latch = pauseLatch;
            if (latch != null) latch.countDown();
            releaseQuietly();
        }
    }

    private void feedEncoder(final byte[] pcm, final int len, final boolean eos) {
        if (encoder == null) return;
        final int index = encoder.dequeueInputBuffer(10_000);
        if (index < 0) return;
        final ByteBuffer input = encoder.getInputBuffer(index);
        if (input == null) return;
        input.clear();
        if (pcm != null && len > 0) {
            input.put(pcm, 0, len);
        }
        final long ptsUs = totalSamples * 1_000_000L / SAMPLE_RATE;
        if (eos) {
            encoder.queueInputBuffer(index, 0, 0, ptsUs,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        } else {
            encoder.queueInputBuffer(index, 0, len, ptsUs, 0);
            totalSamples += len / 2; // 16-bit mono
        }
    }

    private void drainEncoder(final MediaCodec.BufferInfo info, final boolean endOfStream) {
        if (encoder == null) return;
        while (true) {
            final int index = encoder.dequeueOutputBuffer(info, endOfStream ? 10_000 : 0);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) return;
                // When finalizing, keep waiting until the EOS frame appears.
                continue;
            }
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue;
            }
            if (index < 0) {
                continue;
            }
            final ByteBuffer output = encoder.getOutputBuffer(index);
            final boolean config =
                    (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (output != null && info.size > 0 && !config) {
                try {
                    writeAdtsFrame(output, info.offset, info.size);
                    framesWritten++;
                } catch (final Exception e) {
                    Log.e(TAG, "failed writing aac frame", e);
                }
            }
            encoder.releaseOutputBuffer(index, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    private final byte[] adtsHeader = new byte[7];

    private void writeAdtsFrame(final ByteBuffer buffer, final int offset, final int size)
            throws Exception {
        if (out == null) return;
        final int frameLen = size + 7;
        // Profile (AAC-LC=2), sampling-frequency index for 24000 Hz = 6, mono = 1.
        final int profile = 2;
        final int freqIdx = 6;
        final int chanCfg = CHANNEL_COUNT;
        adtsHeader[0] = (byte) 0xFF;
        adtsHeader[1] = (byte) 0xF1; // MPEG-4, layer 0, no CRC
        adtsHeader[2] = (byte) (((profile - 1) << 6) + (freqIdx << 2) + (chanCfg >> 2));
        adtsHeader[3] = (byte) (((chanCfg & 3) << 6) + (frameLen >> 11));
        adtsHeader[4] = (byte) ((frameLen & 0x7FF) >> 3);
        adtsHeader[5] = (byte) (((frameLen & 7) << 5) + 0x1F);
        adtsHeader[6] = (byte) 0xFC;
        out.write(adtsHeader, 0, 7);
        final byte[] data = new byte[size];
        buffer.position(offset);
        buffer.get(data, 0, size);
        out.write(data, 0, size);
    }

    private void emitAmplitude(final byte[] pcm, final int len) {
        int max = 0;
        for (int i = 0; i + 1 < len; i += 2) {
            final int sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            final int abs = Math.abs(sample);
            if (abs > max) max = abs;
        }
        final float normalized = normalize(max);
        if (amplitudeListener != null && mainHandler != null) {
            // Re-read the field inside the posted runnable: the listener can be
            // detached (set null) or swapped between post and execution.
            mainHandler.post(() -> {
                final AmplitudeListener current = amplitudeListener;
                if (current != null) {
                    current.onAmplitude(normalized);
                }
            });
        }
    }

    private static float normalize(final int maxAmp) {
        float normalized = maxAmp / 10_000f;
        normalized = Math.min(1f, (float) Math.pow(normalized, 0.6));
        return normalized;
    }

    private void flushFile() {
        if (out instanceof FileOutputStream) {
            try {
                ((FileOutputStream) out).flush();
            } catch (final Exception ignored) {
            }
        }
    }

    private void releaseQuietly() {
        if (audioRecord != null) {
            try {
                audioRecord.release();
            } catch (final Exception ignored) {
            }
            audioRecord = null;
        }
        if (encoder != null) {
            try {
                encoder.stop();
            } catch (final Exception ignored) {
            }
            try {
                encoder.release();
            } catch (final Exception ignored) {
            }
            encoder = null;
        }
        if (out != null) {
            try {
                out.close();
            } catch (final Exception ignored) {
            }
            out = null;
        }
    }

    /**
     * Losslessly remux a completed ADTS {@code .aac} stream into an MP4
     * ({@code .m4a}) container. The AAC access units are copied verbatim; only
     * the container changes. Returns true on success.
     */
    public static boolean finalizeToMp4(final File aac, final File mp4) {
        if (aac == null || !aac.exists() || aac.length() == 0) {
            return false;
        }
        MediaExtractor extractor = null;
        MediaMuxer muxer = null;
        boolean started = false;
        boolean success = false;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(aac.getAbsolutePath());
            int audioTrack = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                final MediaFormat f = extractor.getTrackFormat(i);
                final String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    break;
                }
            }
            if (audioTrack < 0) {
                return false;
            }
            extractor.selectTrack(audioTrack);
            final MediaFormat format = extractor.getTrackFormat(audioTrack);

            muxer = new MediaMuxer(mp4.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            final int outTrack = muxer.addTrack(format);
            muxer.start();
            started = true;

            int bufferSize = 1 << 18;
            if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                final int maxInput = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
                if (maxInput > bufferSize) bufferSize = maxInput;
            }
            final ByteBuffer buffer = ByteBuffer.allocate(bufferSize);
            final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long frameIndex = 0;
            // AAC-LC: 1024 PCM samples per frame.
            final long frameDurUs = 1_024L * 1_000_000L / SAMPLE_RATE;
            while (true) {
                final int size = extractor.readSampleData(buffer, 0);
                if (size < 0) break;
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = frameIndex * frameDurUs;
                info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME;
                muxer.writeSampleData(outTrack, buffer, info);
                frameIndex++;
                extractor.advance();
            }
            success = frameIndex > 0;
        } catch (final Exception e) {
            Log.e(TAG, "failed remuxing aac -> m4a", e);
            success = false;
        } finally {
            if (extractor != null) {
                try {
                    extractor.release();
                } catch (final Exception ignored) {
                }
            }
            if (muxer != null) {
                if (started) {
                    try {
                        muxer.stop();
                    } catch (final Exception e) {
                        success = false;
                    }
                }
                try {
                    muxer.release();
                } catch (final Exception ignored) {
                }
            }
            if (!success && mp4.exists()) {
                //noinspection ResultOfMethodCallIgnored
                mp4.delete();
            }
        }
        return success;
    }
}
