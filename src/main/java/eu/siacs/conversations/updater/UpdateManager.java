package eu.siacs.conversations.updater;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.base.Strings;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.BuildConfig;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.http.HttpConnectionManager;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.worker.DownloadUpdateWorker;

import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * In-app self-update: reads the published versionCode for {@link #PACKAGE_ID}
 * from the F-Droid repo's {@code index-v2.json} and, when newer than the
 * running build, offers to download and install the APK. Salam is distributed
 * outside Google Play so it receives no automatic store updates.
 */
public final class UpdateManager {

    public static final String INDEX_URL = "https://f-droid.cybertopia.xyz/repo/index-v2.json";

    /** Release application id as published in the repo (not the .debug variant). */
    private static final String PACKAGE_ID = "xyz.cybertopia.salam";

    public static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    public static final String UNIQUE_WORK_NAME = "download_update";

    private static final String UPDATE_CACHE_DIR = "updates";
    private static final String APK_FILE_NAME = "xyz.cybertopia.salam.apk";

    private UpdateManager() {}

    public interface Listener {
        void onUpdateAvailable(long remoteVersionCode);

        void onUpToDate();

        void onCheckFailed();
    }

    /** Location of the downloaded APK inside the (FileProvider-exposed) cache. */
    public static File getUpdateApk(final Context context) {
        final File dir = new File(context.getCacheDir(), UPDATE_CACHE_DIR);
        return new File(dir, APK_FILE_NAME);
    }

    /**
     * Gate for automatic launch checks: enabled, the interval has elapsed, and
     * we are allowed on the current network. When "use mobile data" is off and
     * the active connection is metered, we neither check nor prompt — even if a
     * newer version was found on a previous (Wi-Fi) check.
     */
    public static boolean shouldCheckNow(final Context context, final AppSettings appSettings) {
        if (!appSettings.isUpdateCheckEnabled() || !isNetworkAllowed(context, appSettings)) {
            return false;
        }
        final long last = appSettings.getLastUpdateCheck();
        final long interval = appSettings.getUpdateCheckInterval().toMillis();
        return System.currentTimeMillis() - last >= interval;
    }

    /**
     * Whether checking/prompting is allowed on the current connection. When
     * "use mobile data" is off and the active network is metered, we neither
     * check nor prompt — even for a previously found update.
     */
    public static boolean isNetworkAllowed(final Context context, final AppSettings appSettings) {
        return appSettings.isUpdateOverMobile() || !isActiveNetworkMetered(context);
    }

    private static boolean isActiveNetworkMetered(final Context context) {
        final ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        return cm != null && cm.isActiveNetworkMetered();
    }

    /**
     * Fetch the latest release from the repo index on a background thread and
     * report the result on the main thread. {@code userInitiated} only affects
     * how the caller surfaces failures (silent for automatic checks).
     */
    public static void checkForUpdates(
            final Context context, final boolean userInitiated, final Listener listener) {
        final Context appContext = context.getApplicationContext();
        Executors.newSingleThreadExecutor()
                .execute(
                        () -> {
                            final AppSettings appSettings = new AppSettings(appContext);
                            final RemoteRelease remote = fetchRemoteRelease(appSettings);
                            final Handler main = new Handler(Looper.getMainLooper());
                            if (remote == null) {
                                appSettings.setLastUpdateCheck(System.currentTimeMillis());
                                main.post(listener::onCheckFailed);
                            } else if (remote.versionCode > BuildConfig.VERSION_CODE) {
                                // Persist the found version + download URL so it is re-offered
                                // on every launch (without another network call) until the user
                                // actually installs it. We still stamp last_update_check so the
                                // periodic re-check respects the chosen frequency.
                                appSettings.setPendingUpdateVersion(remote.versionCode);
                                appSettings.setPendingUpdateUrl(remote.apkUrl);
                                appSettings.setLastUpdateCheck(System.currentTimeMillis());
                                final long remoteVersionCode = remote.versionCode;
                                main.post(() -> listener.onUpdateAvailable(remoteVersionCode));
                            } else {
                                // Up to date: clear any stale pending update.
                                appSettings.setPendingUpdateVersion(0);
                                appSettings.setPendingUpdateUrl(null);
                                appSettings.setLastUpdateCheck(System.currentTimeMillis());
                                main.post(listener::onUpToDate);
                            }
                        });
    }

    /** The highest published version of {@link #PACKAGE_ID} found in the index. */
    private static final class RemoteRelease {
        final long versionCode;
        final String apkUrl;

        RemoteRelease(final long versionCode, final String apkUrl) {
            this.versionCode = versionCode;
            this.apkUrl = apkUrl;
        }
    }

    /**
     * Parse the F-Droid {@code index-v2.json} and return the highest published
     * version of {@link #PACKAGE_ID} — its versionCode (the full APK code, e.g.
     * 4227600) and download URL — or null on any network/parse error or if the
     * package is absent. Structure: {@code packages -> <id> -> versions ->
     * <hash> -> {manifest.versionCode, file.name}}; the APK URL is
     * {@code repo.address + file.name}.
     */
    private static RemoteRelease fetchRemoteRelease(final AppSettings appSettings) {
        try (final InputStream is = HttpConnectionManager.open(INDEX_URL, appSettings.isUseTor());
                final Reader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
            final JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            final JsonObject packages = root.getAsJsonObject("packages");
            if (packages == null || !packages.has(PACKAGE_ID)) {
                return null;
            }
            final JsonObject versions = packages.getAsJsonObject(PACKAGE_ID).getAsJsonObject("versions");
            if (versions == null) {
                return null;
            }
            long maxCode = 0;
            String fileName = null;
            for (final Map.Entry<String, com.google.gson.JsonElement> entry : versions.entrySet()) {
                final JsonObject version = entry.getValue().getAsJsonObject();
                final JsonObject manifest = version.getAsJsonObject("manifest");
                if (manifest == null || !manifest.has("versionCode")) {
                    continue;
                }
                final long code = manifest.get("versionCode").getAsLong();
                if (code > maxCode) {
                    maxCode = code;
                    final JsonObject file = version.getAsJsonObject("file");
                    fileName = (file != null && file.has("name")) ? file.get("name").getAsString() : null;
                }
            }
            if (maxCode <= 0) {
                return null;
            }
            final JsonObject repo = root.getAsJsonObject("repo");
            final String address =
                    (repo != null && repo.has("address")) ? repo.get("address").getAsString() : null;
            return new RemoteRelease(maxCode, buildApkUrl(address, fileName));
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "update check failed", e);
            return null;
        }
    }

    /** Join the repo address and the index-relative file name into a full URL. */
    private static String buildApkUrl(final String repoAddress, final String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return null;
        }
        String base =
                (repoAddress != null && !repoAddress.isEmpty())
                        ? repoAddress
                        : INDEX_URL.substring(0, INDEX_URL.lastIndexOf('/'));
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + (fileName.startsWith("/") ? fileName : "/" + fileName);
    }

    public static void showUpdateDialog(final Activity activity, final long remoteVersionCode) {
        if (activity.isFinishing()) {
            return;
        }
        final androidx.appcompat.app.AlertDialog dialog =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.update_available_title)
                        .setMessage(
                                activity.getString(
                                        R.string.update_available_message,
                                        activity.getString(R.string.app_name)))
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.update, (d, w) -> startDownload(activity))
                        .create();
        // A stray tap outside the dialog shouldn't dismiss it — the user must
        // choose Cancel or Update. (Cancel / back just dismisses; the next
        // scheduled check re-offers it, so there's no snooze to track.)
        dialog.setCanceledOnTouchOutside(false);
        // Put the keyboard highlight on the Update button instead of the dialog's
        // message area lighting up under the default focus highlight.
        dialog.setOnShowListener(
                d -> {
                    final var positive =
                            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
                    if (positive != null) {
                        positive.requestFocus();
                    }
                });
        dialog.show();
    }

    /** Enqueue the APK download (after the user explicitly tapped Update). */
    public static void startDownload(final Context context) {
        android.widget.Toast.makeText(
                        context,
                        R.string.update_downloading_toast,
                        android.widget.Toast.LENGTH_LONG)
                .show();
        final AppSettings appSettings = new AppSettings(context);
        final String apkUrl = appSettings.getPendingUpdateUrl();
        // The user acted on this prompt: clear the persisted pending state and
        // reset the throttle so we stop re-prompting from stale data and
        // re-validate against the index on the next launch. The download URL is
        // handed to the worker directly so clearing it here is safe. If the user
        // doesn't end up installing, the fresh check will either re-offer (still
        // available) or go quiet (server changed/reverted).
        appSettings.setPendingUpdateVersion(0);
        appSettings.setPendingUpdateUrl(null);
        appSettings.setLastUpdateCheck(0);
        final Constraints constraints =
                new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        final OneTimeWorkRequest request =
                new OneTimeWorkRequest.Builder(DownloadUpdateWorker.class)
                        .setConstraints(constraints)
                        .setInputData(
                                new Data.Builder()
                                        .putString(
                                                DownloadUpdateWorker.KEY_APK_URL,
                                                Strings.nullToEmpty(apkUrl))
                                        .build())
                        .build();
        WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request);
    }

    /** ACTION_VIEW intent that launches the system package installer. */
    public static Intent buildInstallIntent(final Context context, final File apk) {
        final Uri uri = FileBackend.getUriForFile(context, apk);
        final Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, APK_MIME_TYPE);
        intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    /**
     * Launch the installer for a downloaded APK. On API ≥ O, route the user to
     * the "install unknown apps" grant screen first when permission is missing.
     */
    public static void installApk(final Context context, final File apk) {
        if (apk == null || !apk.exists()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().canRequestPackageInstalls()) {
            final Intent intent =
                    new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + context.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(intent);
            } catch (final ActivityNotFoundException e) {
                Toast.makeText(context, R.string.update_download_failed, Toast.LENGTH_LONG).show();
            }
            return;
        }
        try {
            context.startActivity(buildInstallIntent(context, apk));
        } catch (final ActivityNotFoundException e) {
            Toast.makeText(context, R.string.update_download_failed, Toast.LENGTH_LONG).show();
        }
    }
}
