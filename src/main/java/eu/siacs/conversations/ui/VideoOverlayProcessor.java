package eu.siacs.conversations.ui;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import eu.siacs.conversations.Config;

public class VideoOverlayProcessor {

    private static final String TAG = Config.LOGTAG;

    public interface ProgressListener {
        void onProgress(int percent);
        void onComplete(File outputFile);
        void onError(Exception e);
    }

    private final android.content.Context context;
    private final Uri inputUri;
    private final File outputFile;
    private final Bitmap overlayBitmap;
    private final long trimStartUs;
    private final long trimEndUs;
    private final int targetWidth;
    private final int targetHeight;
    private final long videoBitRate;
    private final boolean mute;
    private final ProgressListener listener;

    private volatile boolean cancelled;

    public VideoOverlayProcessor(
            android.content.Context context,
            Uri inputUri,
            File outputFile,
            Bitmap overlayBitmap,
            long trimStartUs,
            long trimEndUs,
            int targetWidth,
            int targetHeight,
            long videoBitRate,
            boolean mute,
            ProgressListener listener) {
        this.context = context;
        this.inputUri = inputUri;
        this.outputFile = outputFile;
        this.overlayBitmap = overlayBitmap;
        this.trimStartUs = trimStartUs;
        this.trimEndUs = trimEndUs;
        this.targetWidth = targetWidth;
        this.targetHeight = targetHeight;
        this.videoBitRate = videoBitRate;
        this.mute = mute;
        this.listener = listener;
    }

    public void cancel() {
        cancelled = true;
    }

    public void process() {
        MediaExtractor videoExtractor = null;
        MediaExtractor audioExtractor = null;
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        CodecOutputSurface outputSurface = null;
        CodecInputSurface inputSurface = null;

        try {
            // Setup video extractor
            videoExtractor = new MediaExtractor();
            videoExtractor.setDataSource(context, inputUri, null);
            int videoTrackIndex = selectTrack(videoExtractor, "video/");
            if (videoTrackIndex < 0) {
                throw new IOException("No video track found");
            }
            videoExtractor.selectTrack(videoTrackIndex);
            MediaFormat inputFormat = videoExtractor.getTrackFormat(videoTrackIndex);

            // Determine output dimensions
            int outWidth = targetWidth > 0 ? targetWidth :
                    inputFormat.getInteger(MediaFormat.KEY_WIDTH);
            int outHeight = targetHeight > 0 ? targetHeight :
                    inputFormat.getInteger(MediaFormat.KEY_HEIGHT);
            outWidth = (outWidth + 1) & ~1;
            outHeight = (outHeight + 1) & ~1;

            int frameRate = 30;
            if (inputFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                frameRate = inputFormat.getInteger(MediaFormat.KEY_FRAME_RATE);
            }

            // Discover audio track before we start anything muxer-related
            int audioTrackIndex = -1;
            MediaFormat audioFormat = null;
            if (!mute) {
                audioExtractor = new MediaExtractor();
                audioExtractor.setDataSource(context, inputUri, null);
                audioTrackIndex = selectTrack(audioExtractor, "audio/");
                if (audioTrackIndex >= 0) {
                    audioExtractor.selectTrack(audioTrackIndex);
                    audioFormat = audioExtractor.getTrackFormat(audioTrackIndex);
                }
            }

            // Setup encoder
            MediaFormat outputFormat = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, outWidth, outHeight);
            outputFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            outputFormat.setInteger(MediaFormat.KEY_BIT_RATE, (int) videoBitRate);
            outputFormat.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate);
            outputFormat.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 3f);

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(outputFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = new CodecInputSurface(encoder.createInputSurface());
            inputSurface.makeCurrent();
            encoder.start();

            // Setup decoder
            outputSurface = new CodecOutputSurface(outWidth, outHeight, overlayBitmap);
            decoder = MediaCodec.createDecoderByType(
                    inputFormat.getString(MediaFormat.KEY_MIME));
            decoder.configure(inputFormat, outputSurface.getSurface(), null, 0);
            decoder.start();

            // Setup muxer
            muxer = new MediaMuxer(outputFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            // Seek to trim start
            videoExtractor.seekTo(trimStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            // Process video — muxer not started yet, we wait for encoder output format
            int muxerVideoTrack = -1;
            int muxerAudioTrack = -1;
            boolean muxerStarted = false;

            // If we have audio, add the audio track to muxer upfront
            // We'll add video track when encoder reports its output format
            // Then start the muxer once both tracks are added

            MediaCodec.BufferInfo decoderInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo encoderInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean decoderDone = false;
            boolean encoderDone = false;
            final long totalDurationUs = trimEndUs - trimStartUs;

            while (!encoderDone && !cancelled) {
                // Feed decoder
                if (!inputDone) {
                    int inputBufIndex = decoder.dequeueInputBuffer(10000);
                    if (inputBufIndex >= 0) {
                        ByteBuffer inputBuf = decoder.getInputBuffer(inputBufIndex);
                        int sampleSize = videoExtractor.readSampleData(inputBuf, 0);
                        long sampleTime = videoExtractor.getSampleTime();

                        if (sampleSize < 0 || sampleTime > trimEndUs) {
                            decoder.queueInputBuffer(inputBufIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            decoder.queueInputBuffer(inputBufIndex, 0, sampleSize,
                                    sampleTime, 0);
                            videoExtractor.advance();
                        }
                    }
                }

                // Drain decoder
                if (!decoderDone) {
                    int decoderStatus = decoder.dequeueOutputBuffer(decoderInfo, 10000);
                    if (decoderStatus >= 0) {
                        boolean endOfStream =
                                (decoderInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        boolean render = decoderInfo.size > 0
                                && decoderInfo.presentationTimeUs >= trimStartUs;

                        decoder.releaseOutputBuffer(decoderStatus, render);

                        if (render) {
                            outputSurface.awaitNewImage();
                            outputSurface.drawImage();
                            long adjustedPts = decoderInfo.presentationTimeUs - trimStartUs;
                            inputSurface.setPresentationTime(adjustedPts * 1000);
                            inputSurface.swapBuffers();

                            if (totalDurationUs > 0 && listener != null) {
                                int progress = (int) ((adjustedPts * 100) / totalDurationUs);
                                listener.onProgress(Math.min(progress, 100));
                            }
                        }

                        if (endOfStream) {
                            encoder.signalEndOfInputStream();
                            decoderDone = true;
                        }
                    }
                    // INFO_TRY_AGAIN_LATER and INFO_OUTPUT_FORMAT_CHANGED handled implicitly
                }

                // Drain encoder
                int encoderStatus = encoder.dequeueOutputBuffer(encoderInfo, decoderDone ? 50000 : 10000);
                if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat newFormat = encoder.getOutputFormat();
                    muxerVideoTrack = muxer.addTrack(newFormat);
                    // Add audio track now too (before muxer.start)
                    if (audioFormat != null) {
                        muxerAudioTrack = muxer.addTrack(audioFormat);
                    }
                    muxer.start();
                    muxerStarted = true;
                } else if (encoderStatus >= 0) {
                    ByteBuffer encodedData = encoder.getOutputBuffer(encoderStatus);
                    if (encodedData == null) {
                        throw new RuntimeException("Encoder output buffer null");
                    }
                    if (encoderInfo.size > 0
                            && (encoderInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                            && muxerStarted) {
                        muxer.writeSampleData(muxerVideoTrack, encodedData, encoderInfo);
                    }
                    encoder.releaseOutputBuffer(encoderStatus, false);
                    if ((encoderInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encoderDone = true;
                    }
                }
            }

            // Copy audio track if not muted
            if (!mute && !cancelled && muxerStarted && audioExtractor != null && muxerAudioTrack >= 0) {
                audioExtractor.seekTo(trimStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                ByteBuffer audioBuf = ByteBuffer.allocate(1024 * 1024);
                MediaCodec.BufferInfo audioInfo = new MediaCodec.BufferInfo();

                while (!cancelled) {
                    int sampleSize = audioExtractor.readSampleData(audioBuf, 0);
                    long sampleTime = audioExtractor.getSampleTime();
                    if (sampleSize < 0 || sampleTime > trimEndUs) {
                        break;
                    }
                    if (sampleTime >= trimStartUs) {
                        audioInfo.offset = 0;
                        audioInfo.size = sampleSize;
                        audioInfo.presentationTimeUs = sampleTime - trimStartUs;
                        audioInfo.flags = audioExtractor.getSampleFlags();
                        muxer.writeSampleData(muxerAudioTrack, audioBuf, audioInfo);
                    }
                    audioExtractor.advance();
                }
            }

            if (cancelled) {
                outputFile.delete();
                return;
            }

            // Release muxer before notifying (so the file is complete)
            try { muxer.stop(); muxer.release(); } catch (Exception ignored) {}
            muxer = null;

            if (listener != null) {
                listener.onComplete(outputFile);
            }

        } catch (Exception e) {
            Log.e(TAG, "Video processing failed", e);
            outputFile.delete();
            if (listener != null) {
                listener.onError(e);
            }
        } finally {
            try { if (decoder != null) { decoder.stop(); decoder.release(); } } catch (Exception ignored) {}
            try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Exception ignored) {}
            try { if (muxer != null) { muxer.stop(); muxer.release(); } } catch (Exception ignored) {}
            try { if (videoExtractor != null) { videoExtractor.release(); } } catch (Exception ignored) {}
            try { if (audioExtractor != null) { audioExtractor.release(); } } catch (Exception ignored) {}
            if (outputSurface != null) outputSurface.release();
            if (inputSurface != null) inputSurface.release();
        }
    }

    private static int selectTrack(MediaExtractor extractor, String mimePrefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    private static class CodecInputSurface {
        private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        private final Surface surface;

        CodecInputSurface(Surface surface) {
            this.surface = surface;
            eglSetup();
        }

        private void eglSetup() {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1);

            int[] attribList = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0);

            int[] contextAttribs = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                    contextAttribs, 0);

            int[] surfaceAttribs = { EGL14.EGL_NONE };
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface,
                    surfaceAttribs, 0);
        }

        void makeCurrent() {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);
        }

        void swapBuffers() {
            EGL14.eglSwapBuffers(eglDisplay, eglSurface);
        }

        void setPresentationTime(long nsecs) {
            android.opengl.EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, nsecs);
        }

        void release() {
            EGL14.eglDestroySurface(eglDisplay, eglSurface);
            EGL14.eglDestroyContext(eglDisplay, eglContext);
            EGL14.eglTerminate(eglDisplay);
            surface.release();
        }
    }

    private static class CodecOutputSurface implements SurfaceTexture.OnFrameAvailableListener {
        private SurfaceTexture surfaceTexture;
        private Surface surface;
        private final int width, height;
        private int textureId;
        private int overlayTextureId;
        private int program;
        private int overlayProgram;
        private final Bitmap overlayBitmap;
        private final float[] stMatrix = new float[16];
        private final Object frameSyncObject = new Object();
        private boolean frameAvailable;

        private FloatBuffer vertexBuffer;
        private FloatBuffer texCoordBuffer;
        private FloatBuffer overlayTexCoordBuffer;

        private static final String VERTEX_SHADER =
                "attribute vec4 aPosition;\n" +
                "attribute vec4 aTextureCoord;\n" +
                "uniform mat4 uSTMatrix;\n" +
                "varying vec2 vTextureCoord;\n" +
                "void main() {\n" +
                "  gl_Position = aPosition;\n" +
                "  vTextureCoord = (uSTMatrix * aTextureCoord).xy;\n" +
                "}\n";

        private static final String FRAGMENT_SHADER_EXT =
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float;\n" +
                "varying vec2 vTextureCoord;\n" +
                "uniform samplerExternalOES sTexture;\n" +
                "void main() {\n" +
                "  gl_FragColor = texture2D(sTexture, vTextureCoord);\n" +
                "}\n";

        private static final String OVERLAY_VERTEX_SHADER =
                "attribute vec4 aPosition;\n" +
                "attribute vec2 aTextureCoord;\n" +
                "varying vec2 vTextureCoord;\n" +
                "void main() {\n" +
                "  gl_Position = aPosition;\n" +
                "  vTextureCoord = aTextureCoord;\n" +
                "}\n";

        private static final String OVERLAY_FRAGMENT_SHADER =
                "precision mediump float;\n" +
                "varying vec2 vTextureCoord;\n" +
                "uniform sampler2D sTexture;\n" +
                "void main() {\n" +
                "  gl_FragColor = texture2D(sTexture, vTextureCoord);\n" +
                "}\n";

        CodecOutputSurface(int width, int height, Bitmap overlayBitmap) {
            this.width = width;
            this.height = height;
            this.overlayBitmap = overlayBitmap;
            setup();
        }

        private void setup() {
            float[] vertices = {
                    -1f, -1f, 0f,
                     1f, -1f, 0f,
                    -1f,  1f, 0f,
                     1f,  1f, 0f
            };
            vertexBuffer = createFloatBuffer(vertices);

            float[] texCoords = { 0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f };
            texCoordBuffer = createFloatBuffer(texCoords);

            float[] overlayTexCoords = { 0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f };
            overlayTexCoordBuffer = createFloatBuffer(overlayTexCoords);

            int[] textures = new int[2];
            GLES20.glGenTextures(2, textures, 0);
            textureId = textures[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            overlayTextureId = textures[1];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextureId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            if (overlayBitmap != null && !overlayBitmap.isRecycled()) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, overlayBitmap, 0);
            }

            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_EXT);
            overlayProgram = createProgram(OVERLAY_VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER);

            surfaceTexture = new SurfaceTexture(textureId);
            surfaceTexture.setOnFrameAvailableListener(this);
            surface = new Surface(surfaceTexture);

            android.opengl.Matrix.setIdentityM(stMatrix, 0);
        }

        Surface getSurface() {
            return surface;
        }

        void awaitNewImage() {
            synchronized (frameSyncObject) {
                while (!frameAvailable) {
                    try {
                        frameSyncObject.wait(5000);
                        if (!frameAvailable) {
                            throw new RuntimeException("Frame wait timed out");
                        }
                    } catch (InterruptedException ie) {
                        throw new RuntimeException(ie);
                    }
                }
                frameAvailable = false;
            }
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(stMatrix);
        }

        void drawImage() {
            GLES20.glViewport(0, 0, width, height);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            // Draw video frame
            GLES20.glUseProgram(program);
            int posLoc = GLES20.glGetAttribLocation(program, "aPosition");
            int texLoc = GLES20.glGetAttribLocation(program, "aTextureCoord");
            int stMatLoc = GLES20.glGetUniformLocation(program, "uSTMatrix");

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);

            GLES20.glUniformMatrix4fv(stMatLoc, 1, false, stMatrix, 0);

            GLES20.glEnableVertexAttribArray(posLoc);
            GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer);
            GLES20.glEnableVertexAttribArray(texLoc);
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer);

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            // Draw overlay with alpha blending
            if (overlayBitmap != null && !overlayBitmap.isRecycled()) {
                GLES20.glEnable(GLES20.GL_BLEND);
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);

                GLES20.glUseProgram(overlayProgram);
                int oPos = GLES20.glGetAttribLocation(overlayProgram, "aPosition");
                int oTex = GLES20.glGetAttribLocation(overlayProgram, "aTextureCoord");

                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextureId);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(overlayProgram, "sTexture"), 1);

                GLES20.glEnableVertexAttribArray(oPos);
                GLES20.glVertexAttribPointer(oPos, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer);
                GLES20.glEnableVertexAttribArray(oTex);
                GLES20.glVertexAttribPointer(oTex, 2, GLES20.GL_FLOAT, false, 0,
                        overlayTexCoordBuffer);

                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glDisable(GLES20.GL_BLEND);
            }

            GLES20.glFinish();
        }

        @Override
        public void onFrameAvailable(SurfaceTexture st) {
            synchronized (frameSyncObject) {
                frameAvailable = true;
                frameSyncObject.notifyAll();
            }
        }

        void release() {
            if (surface != null) surface.release();
            if (surfaceTexture != null) surfaceTexture.release();
        }

        private static FloatBuffer createFloatBuffer(float[] data) {
            ByteBuffer bb = ByteBuffer.allocateDirect(data.length * 4);
            bb.order(ByteOrder.nativeOrder());
            FloatBuffer fb = bb.asFloatBuffer();
            fb.put(data);
            fb.position(0);
            return fb;
        }

        private static int createProgram(String vertexSource, String fragmentSource) {
            int vs = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource);
            int fs = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
            int program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vs);
            GLES20.glAttachShader(program, fs);
            GLES20.glLinkProgram(program);
            int[] status = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
            if (status[0] != GLES20.GL_TRUE) {
                String log = GLES20.glGetProgramInfoLog(program);
                GLES20.glDeleteProgram(program);
                throw new RuntimeException("Program link failed: " + log);
            }
            return program;
        }

        private static int loadShader(int type, String source) {
            int shader = GLES20.glCreateShader(type);
            GLES20.glShaderSource(shader, source);
            GLES20.glCompileShader(shader);
            int[] compiled = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
            if (compiled[0] == 0) {
                String log = GLES20.glGetShaderInfoLog(shader);
                GLES20.glDeleteShader(shader);
                throw new RuntimeException("Shader compile failed: " + log);
            }
            return shader;
        }
    }
}
