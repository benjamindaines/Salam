package eu.siacs.conversations.services;

import android.net.Uri;
import android.util.Log;
import androidx.annotation.NonNull;
import com.google.common.util.concurrent.SettableFuture;
import com.otaliastudios.transcoder.Transcoder;
import com.otaliastudios.transcoder.TranscoderListener;
import com.otaliastudios.transcoder.strategy.PassThroughTrackStrategy;
import com.otaliastudios.transcoder.strategy.TrackStrategy;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.DownloadableFile;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.utils.MimeUtils;
import eu.siacs.conversations.utils.TranscoderStrategies;
import android.os.SystemClock;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class AttachFileToConversationRunnable implements Runnable, TranscoderListener {

    private final XmppConnectionService mXmppConnectionService;
    private final AppSettings appSettings;
    private final Message message;
    private final Uri uri;
    private final String type;
    private final SettableFuture<Void> callbackHandler = SettableFuture.create();
    private final boolean isVideoMessage;
    // True when the video isn't being compressed but must still be passthrough-
    // remuxed to strip metadata (the "Always remove metadata" setting in Original
    // quality). Mutually exclusive with isVideoMessage.
    private final boolean stripMetadataRemux;
    private final long originalFileSize;
    private int currentProgress = -1;
    // Some videos hang the transcoder indefinitely (codec/muxer edge cases,
    // MediaCodec quirks). Without a watchdog the single-threaded file-attach
    // executor is pinned forever, blocking every subsequent attachment.
    private volatile long lastProgressElapsedMs = SystemClock.elapsedRealtime();
    // Per-attempt outcome — listener thread sets, executor thread reads.
    private SettableFuture<Boolean> attemptResult = SettableFuture.create();
    // True while the current transcode attempt is a passthrough remux (the
    // fallback). The oversize "re-encode didn't shrink it" check only applies to
    // the real re-encode, never to the passthrough copy (which is ~original size
    // by design and exists purely to scrub container metadata).
    private boolean passthroughAttempt = false;

    AttachFileToConversationRunnable(
            final XmppConnectionService xmppConnectionService,
            final Uri uri,
            final String type,
            final Message message) {
        this(xmppConnectionService, uri, type, message, null);
    }

    /**
     * @param compressVideoOverride explicit control over video transcoding:
     *     {@code null} = default heuristic (compress when it's a video, the
     *     setting is on, and the source isn't an in-app-edited / cache file);
     *     {@code TRUE} = compress per the setting, ignoring the cache-file
     *     shortcut (companion attachments land in the cache dir but are NOT
     *     pre-processed, so they must still respect the compression setting);
     *     {@code FALSE} = never re-encode (forwards re-send an already-processed
     *     video — recompressing wastes time and degrades quality). Note: a
     *     metadata-stripping passthrough remux may still run for FALSE when the
     *     "Always remove metadata" setting is on (no re-encode, no quality loss).
     */
    AttachFileToConversationRunnable(
            final XmppConnectionService xmppConnectionService,
            final Uri uri,
            final String type,
            final Message message,
            final Boolean compressVideoOverride) {
        this.uri = uri;
        this.type = type;
        this.mXmppConnectionService = xmppConnectionService;
        this.appSettings = new AppSettings(xmppConnectionService.getApplicationContext());
        this.message = message;
        final String mimeType =
                MimeUtils.guessMimeTypeFromUriAndMime(mXmppConnectionService, uri, type);
        this.originalFileSize = FileBackend.getFileSize(mXmppConnectionService, uri);
        final boolean isVideoMime = mimeType != null && mimeType.startsWith("video/");
        final boolean alreadyEdited =
                "file".equals(uri.getScheme())
                        && uri.getPath() != null
                        && uri.getPath().contains(
                                xmppConnectionService.getCacheDir().getAbsolutePath());
        if (compressVideoOverride == null) {
            this.isVideoMessage =
                    isVideoMime && appSettings.isCompressVideo() && !alreadyEdited;
        } else if (compressVideoOverride) {
            this.isVideoMessage = isVideoMime && appSettings.isCompressVideo();
        } else {
            this.isVideoMessage = false;
        }
        // In-app-edited video (cache file) is the only genuinely metadata-clean
        // source: the editor's transcode/remux already scrubbed the container.
        // Forwards are NOT assumed clean — a forwarded video may have been
        // received from someone else and never stripped by us, and "Always
        // remove metadata" means always. So when that setting is on and we're
        // NOT already compressing (compression strips metadata as a side effect),
        // do a passthrough remux: an Original-quality / forwarded video still
        // loses its location/camera atoms with no re-encode or quality loss.
        final boolean alreadyMetadataClean = compressVideoOverride == null && alreadyEdited;
        this.stripMetadataRemux =
                isVideoMime
                        && !this.isVideoMessage
                        && !alreadyMetadataClean
                        && appSettings.isAlwaysRemoveMetadata();
    }

    boolean isVideoMessage() {
        return this.isVideoMessage;
    }

    /** Whether this attach runs the (CPU-heavy) transcoder at all — either to
     *  compress, or to passthrough-remux for metadata stripping. Used to pick
     *  the video executor. */
    boolean isVideoProcessing() {
        return this.isVideoMessage || this.stripMetadataRemux;
    }

    private void processAsFile() {
        final boolean isImage = type != null && type.startsWith("image/");
        final String path = mXmppConnectionService.getFileBackend().getOriginalPath(uri);
        if (path != null && !FileBackend.isPathBlacklisted(path) && !isImage) {
            message.setRelativeFilePath(path);
            mXmppConnectionService.getFileBackend().updateFileParams(message);
        } else {
            mXmppConnectionService.getFileBackend().copyFileToPrivateStorage(message, uri, type);
            // Original mode is normally "send as is" — keep all EXIF, including
            // GPS. We still strip when the photo is being compressed (non-Original
            // setting, gif, unusual aspect ratio, image-compression failure) OR
            // when "Always remove metadata" is on (strip even in Original quality).
            if (isImage
                    && (!"original".equals(appSettings.getPictureCompression())
                            || appSettings.isAlwaysRemoveMetadata())) {
                FileBackend.stripPrivateExif(
                        mXmppConnectionService.getFileBackend().getFile(message));
            }
            mXmppConnectionService.getFileBackend().updateFileParams(message);
        }
    }

    private void processAsVideo() throws FileNotFoundException {
        Log.d(Config.LOGTAG, "processing file as video");
        mXmppConnectionService.startOngoingVideoTranscodingForegroundNotification();
        mXmppConnectionService
                .getFileBackend()
                .setupRelativeFilePath(message, String.format("%s.%s", message.getUuid(), "mp4"));
        final DownloadableFile file = mXmppConnectionService.getFileBackend().getFile(message);
        if (Objects.requireNonNull(file.getParentFile()).mkdirs()) {
            Log.d(Config.LOGTAG, "created parent directory for video file");
        }

        final String compression = appSettings.getVideoCompression();
        final TrackStrategy videoStrategy;
        final TrackStrategy audioStrategy;
        switch (compression) {
            case "1080":
                videoStrategy = TranscoderStrategies.VIDEO_1080P;
                audioStrategy = TranscoderStrategies.AUDIO_HQ;
                break;
            case "720":
                videoStrategy = TranscoderStrategies.VIDEO_720P;
                audioStrategy = TranscoderStrategies.AUDIO_HQ;
                break;
            default:
                videoStrategy = TranscoderStrategies.VIDEO_480P;
                audioStrategy = TranscoderStrategies.AUDIO_MQ;
                break;
        }

        boolean ok;
        if (isVideoMessage) {
            passthroughAttempt = false;
            ok = runTranscode(file, videoStrategy, audioStrategy);
            if (!ok) {
                // Reached either because the primary transcode failed, or because
                // the re-encode came out larger than the source
                // (onTranscodeCompleted signals that as a failed attempt).
                // Passthrough remux: copies streams without re-encoding but
                // rebuilds the MP4 container, stripping location/camera atoms the
                // same way the editor does. Never send the original — it would
                // leak the metadata the editor's transcode would scrub.
                Log.d(Config.LOGTAG, "primary transcode unusable — retrying as passthrough remux");
                file.delete();
                passthroughAttempt = true;
                ok = runTranscode(file,
                        new PassThroughTrackStrategy(),
                        new PassThroughTrackStrategy());
            }
        } else {
            // stripMetadataRemux: Original quality, but "Always remove metadata"
            // is on. A passthrough remux copies the streams verbatim (no quality
            // loss) into a fresh container, dropping the location/camera atoms.
            Log.d(Config.LOGTAG, "passthrough remux to strip metadata (Original quality preserved)");
            passthroughAttempt = true;
            ok = runTranscode(file,
                    new PassThroughTrackStrategy(),
                    new PassThroughTrackStrategy());
        }
        mXmppConnectionService.stopOngoingVideoTranscodingForegroundNotification();
        if (!ok) {
            file.delete();
            if (isVideoMessage) {
                this.callbackHandler.setException(
                        new RuntimeException(
                                "video transcode failed (both encode and passthrough remux)"));
            } else {
                // Strip-only remux failed (e.g. an exotic codec passthrough can't
                // remux). Don't fail the send over metadata — ship it as-is.
                Log.w(Config.LOGTAG, "metadata-strip remux failed; sending original");
                processAsFile();
                this.callbackHandler.set(null);
            }
        }
    }

    private boolean runTranscode(final DownloadableFile file,
                                  final TrackStrategy videoStrategy,
                                  final TrackStrategy audioStrategy) {
        attemptResult = SettableFuture.create();
        currentProgress = -1;
        lastProgressElapsedMs = SystemClock.elapsedRealtime();
        final Future<Void> transcoderFuture;
        try {
            transcoderFuture = Transcoder.into(file.getAbsolutePath())
                    .addDataSource(mXmppConnectionService, uri)
                    .setListener(this)
                    .setVideoTrackStrategy(videoStrategy)
                    .setAudioTrackStrategy(audioStrategy)
                    .transcode();
        } catch (final RuntimeException e) {
            Log.w(Config.LOGTAG, "transcode() threw synchronously", e);
            return false;
        }
        final long STALL_MS = 90_000L;
        while (true) {
            final long sinceProgress =
                    SystemClock.elapsedRealtime() - lastProgressElapsedMs;
            final long remainingBudget = STALL_MS - sinceProgress;
            if (remainingBudget <= 0) {
                Log.w(Config.LOGTAG, "video transcode stalled for " + sinceProgress
                        + "ms — cancelling");
                transcoderFuture.cancel(true);
                attemptResult.set(false);
                break;
            }
            try {
                transcoderFuture.get(remainingBudget, TimeUnit.MILLISECONDS);
                break;
            } catch (final TimeoutException ignored) {
                // loop and re-check stall budget
            } catch (final InterruptedException e) {
                throw new AssertionError(e);
            } catch (final ExecutionException e) {
                Log.d(Config.LOGTAG, "transcode threw ExecutionException", e);
                attemptResult.set(false);
                break;
            }
        }
        try {
            return attemptResult.get(2, TimeUnit.SECONDS);
        } catch (final Exception e) {
            return false;
        }
    }

    @Override
    public void onTranscodeProgress(double progress) {
        lastProgressElapsedMs = SystemClock.elapsedRealtime();
        final int p = (int) Math.round(progress * 100);
        if (p > currentProgress) {
            currentProgress = p;
            mXmppConnectionService
                    .getNotificationService()
                    .updateFileAddingNotification(p, message);
            // Mirror the upload-progress relay: let a paired web companion show
            // a "Compressing video… X%" phase instead of a stuck "Uploading 0%"
            // while the phone transcodes.
            try {
                final var connection =
                        message.getConversation().getAccount().getXmppConnection();
                if (connection != null) {
                    connection.getManager(
                            eu.siacs.conversations.xmpp.manager.CompanionManager.class)
                            .relayTranscodeProgress(message.getUuid(), p);
                }
            } catch (final Exception ignored) {}
        }
    }

    @Override
    public void onTranscodeCompleted(int successCode) {
        final DownloadableFile file = mXmppConnectionService.getFileBackend().getFile(message);
        long convertedFileSize = file.getSize();
        Log.d(
                Config.LOGTAG,
                "originalFileSize=" + originalFileSize + " convertedFileSize=" + convertedFileSize);
        if (!passthroughAttempt
                && originalFileSize != 0 && convertedFileSize >= originalFileSize) {
            // Re-encoded copy is bigger than the source — re-encoding didn't help.
            // Don't ship the literal original: it still carries location/camera
            // metadata. Instead fail THIS attempt so processAsVideo() falls back
            // to a passthrough remux, which rebuilds the MP4 container (stripping
            // that metadata) with no quality loss and ~original size.
            if (file.delete()) {
                Log.d(
                        Config.LOGTAG,
                        "re-encode not smaller than source — retrying as passthrough remux to strip metadata");
                attemptResult.set(false);
                return;
            } else {
                Log.d(Config.LOGTAG, "unable to delete converted file");
            }
        }
        mXmppConnectionService.getFileBackend().updateFileParams(message);
        attemptResult.set(true);
        this.callbackHandler.set(null);
    }

    @Override
    public void onTranscodeCanceled() {
        attemptResult.set(false);
    }

    @Override
    public void onTranscodeFailed(@NonNull final Throwable exception) {
        Log.d(Config.LOGTAG, "video transcoding failed", exception);
        attemptResult.set(false);
    }

    @Override
    public void run() {
        if (this.isVideoProcessing()) {
            try {
                processAsVideo();
                awaitCallbackOrFallback();
            } catch (final FileNotFoundException e) {
                processAsFile();
            }
        } else {
            processAsFile();
        }
    }

    private void awaitCallbackOrFallback() {
        Log.d(Config.LOGTAG, "awaiting callback");
        try {
            callbackHandler.get();
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "awaiting callback or fallback failed", e);
        }
    }
}
