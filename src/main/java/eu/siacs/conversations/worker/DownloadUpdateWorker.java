package eu.siacs.conversations.worker;

import static eu.siacs.conversations.utils.Compatibility.s;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.ForegroundInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.http.HttpConnectionManager;
import eu.siacs.conversations.updater.UpdateManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * One-off worker that downloads the latest APK (see {@link UpdateManager#APK_URL})
 * to the FileProvider-exposed cache, showing a foreground progress notification,
 * then posts a "tap to install" notification on completion.
 */
public class DownloadUpdateWorker extends Worker {

    public static final String KEY_APK_URL = "apk_url";

    private static final int NOTIFICATION_ID = 24;
    private static final int UPDATE_READY_NOTIFICATION_ID = 25;

    private static final int PENDING_INTENT_FLAGS =
            s()
                    ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                    : PendingIntent.FLAG_UPDATE_CURRENT;

    public DownloadUpdateWorker(
            @NonNull final Context context, @NonNull final WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        setForegroundAsync(getForegroundInfo());
        final Context context = getApplicationContext();
        final File apk = UpdateManager.getUpdateApk(context);
        try {
            download(context, apk);
        } catch (final Throwable t) {
            Log.e(Config.LOGTAG, "could not download update", t);
            if (apk.exists() && !apk.delete()) {
                Log.w(Config.LOGTAG, "could not delete partial update " + apk.getAbsolutePath());
            }
            if (!isStopped()) {
                toastOnMain(R.string.update_download_failed);
            }
            return Result.failure();
        } finally {
            context.getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID);
        }
        if (isStopped()) {
            return Result.success();
        }
        notifyReady(context, apk);
        return Result.success();
    }

    private void download(final Context context, final File apk) throws IOException {
        final File dir = apk.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IOException("could not create " + dir.getAbsolutePath());
        }
        if (apk.exists() && !apk.delete()) {
            Log.w(Config.LOGTAG, "could not delete stale update " + apk.getAbsolutePath());
        }
        // Prefer the URL handed in at enqueue time; fall back to the persisted
        // value for any work that was queued before this field existed.
        String apkUrl = getInputData().getString(KEY_APK_URL);
        if (apkUrl == null || apkUrl.isEmpty()) {
            apkUrl = new AppSettings(context).getPendingUpdateUrl();
        }
        if (apkUrl == null || apkUrl.isEmpty()) {
            throw new IOException("no pending update download url");
        }
        final OkHttpClient client = HttpConnectionManager.okHttpClient(context);
        final Request request = new Request.Builder().get().url(apkUrl).build();
        final NotificationManager notificationManager =
                context.getSystemService(NotificationManager.class);
        final NotificationCompat.Builder notification = getNotification();
        try (final Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("unexpected response " + response.code());
            }
            final ResponseBody body = response.body();
            if (body == null) {
                throw new IOException("no response body");
            }
            final long total = body.contentLength();
            try (final InputStream in = body.byteStream();
                    final OutputStream out = new FileOutputStream(apk)) {
                final byte[] buffer = new byte[8192];
                long transmitted = 0;
                int count;
                int lastPercent = -1;
                long lastUpdate = 0;
                while ((count = in.read(buffer)) != -1) {
                    if (isStopped()) {
                        throw new IOException("download was stopped");
                    }
                    out.write(buffer, 0, count);
                    transmitted += count;
                    final long now = SystemClock.elapsedRealtime();
                    if (total > 0) {
                        final int p = (int) Math.min(100L, transmitted * 100L / total);
                        if (p != lastPercent && (now - lastUpdate) > 500) {
                            lastPercent = p;
                            lastUpdate = now;
                            notification.setProgress(100, p, false);
                            notificationManager.notify(NOTIFICATION_ID, notification.build());
                        }
                    } else if ((now - lastUpdate) > 500) {
                        lastUpdate = now;
                        notification.setProgress(0, 0, true);
                        notificationManager.notify(NOTIFICATION_ID, notification.build());
                    }
                }
                out.flush();
            }
        }
        Log.d(Config.LOGTAG, "downloaded update to " + apk.getAbsolutePath());
    }

    @NonNull
    @Override
    public ForegroundInfo getForegroundInfo() {
        final NotificationCompat.Builder notification = getNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return new ForegroundInfo(
                    NOTIFICATION_ID,
                    notification.build(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            return new ForegroundInfo(NOTIFICATION_ID, notification.build());
        }
    }

    private NotificationCompat.Builder getNotification() {
        final Context context = getApplicationContext();
        final NotificationCompat.Builder notification =
                new NotificationCompat.Builder(context, "updates");
        notification
                .setContentTitle(context.getString(R.string.update_downloading))
                .setSmallIcon(R.drawable.ic_cloud_download_24dp)
                .setProgress(100, 0, false)
                .setOngoing(true)
                .setLocalOnly(true);
        final var cancelPendingIntent =
                WorkManager.getInstance(context).createCancelPendingIntent(getId());
        notification.addAction(
                new NotificationCompat.Action.Builder(
                                R.drawable.ic_cancel_24dp,
                                context.getString(R.string.cancel),
                                cancelPendingIntent)
                        .build());
        return notification;
    }

    private void notifyReady(final Context context, final File apk) {
        final Intent install = UpdateManager.buildInstallIntent(context, apk);
        final PendingIntent pendingIntent =
                PendingIntent.getActivity(
                        context, UPDATE_READY_NOTIFICATION_ID, install, PENDING_INTENT_FLAGS);
        final NotificationCompat.Builder builder =
                new NotificationCompat.Builder(context, "updates");
        builder.setContentTitle(context.getString(R.string.update_ready_title))
                .setContentText(
                        context.getString(
                                R.string.update_ready_text, context.getString(R.string.app_name)))
                .setSmallIcon(R.drawable.ic_system_update_24dp)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setLocalOnly(true);
        context.getSystemService(NotificationManager.class)
                .notify(UPDATE_READY_NOTIFICATION_ID, builder.build());
        toastOnMain(R.string.update_ready_title);
    }

    private void toastOnMain(final int stringRes) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .post(
                            () -> {
                                try {
                                    android.widget.Toast.makeText(
                                                    getApplicationContext(),
                                                    stringRes,
                                                    android.widget.Toast.LENGTH_LONG)
                                            .show();
                                } catch (final Exception ignored) {
                                }
                            });
        } catch (final Exception ignored) {
        }
    }
}
