package eu.siacs.conversations.ui.fragment.settings;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.base.Strings;
import com.google.common.primitives.Longs;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.persistance.DatabaseBackend;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.worker.ExportBackupWorker;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class BackupSettingsFragment extends XmppPreferenceFragment {

    public static final String CREATE_ONE_OFF_BACKUP = "create_one_off_backup";
    private static final String RECURRING_BACKUP = "recurring_backup";

    private final ActivityResultLauncher<String> requestStorageForBackupLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    isGranted -> {
                        if (isGranted) {
                            startOneOffBackup();
                        } else {
                            Toast.makeText(
                                            requireActivity(),
                                            getString(
                                                    R.string.no_storage_permission,
                                                    getString(R.string.app_name_display)),
                                            Toast.LENGTH_LONG)
                                    .show();
                        }
                    });

    private final ActivityResultLauncher<Uri> pickBackupLocationLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.OpenDocumentTree(),
                    uri -> {
                        if (uri == null) {
                            Log.d(Config.LOGTAG, "no backup location selected");
                            return;
                        }
                        submitBackupLocationPreference(uri);
                    });

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.preferences_backup, rootKey);
        final var createOneOffBackup = findPreference(CREATE_ONE_OFF_BACKUP);
        final ListPreference recurringBackup = findPreference(RECURRING_BACKUP);
        final var backupLocation = findPreference(AppSettings.BACKUP_LOCATION);
        if (createOneOffBackup == null || recurringBackup == null || backupLocation == null) {
            throw new IllegalStateException(
                    "The preference resource file is missing some preferences");
        }
        final var appSettings = new AppSettings(requireContext());
        backupLocation.setSummary(
                getString(
                        R.string.pref_create_backup_summary,
                        appSettings.getBackupLocationAsPath()));
        backupLocation.setOnPreferenceClickListener(this::onBackupLocationPreferenceClicked);
        createOneOffBackup.setOnPreferenceClickListener(this::onBackupPreferenceClicked);
        setValues(
                recurringBackup,
                R.array.recurring_backup_values,
                value -> timeframeValueToName(requireContext(), value));
    }

    private boolean onBackupLocationPreferenceClicked(final Preference preference) {
        try {
            this.pickBackupLocationLauncher.launch(null);
        } catch (final ActivityNotFoundException e) {
            Toast.makeText(requireContext(), R.string.no_application_found, Toast.LENGTH_LONG)
                    .show();
        }
        return false;
    }

    private void submitBackupLocationPreference(final Uri uri) {
        final var contentResolver = requireContext().getContentResolver();
        contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        final var appSettings = new AppSettings(requireContext());
        appSettings.setBackupLocation(uri);
        final var preference = findPreference(AppSettings.BACKUP_LOCATION);
        if (preference == null) {
            return;
        }
        preference.setSummary(
                getString(R.string.pref_create_backup_summary, AppSettings.asPath(uri)));
    }

    @Override
    protected void onSharedPreferenceChanged(@NonNull String key) {
        super.onSharedPreferenceChanged(key);
        if (RECURRING_BACKUP.equals(key)) {
            final var sharedPreferences = getPreferenceManager().getSharedPreferences();
            if (sharedPreferences == null) {
                return;
            }
            final Long recurringBackupInterval =
                    Longs.tryParse(
                            Strings.nullToEmpty(
                                    sharedPreferences.getString(RECURRING_BACKUP, null)));
            if (recurringBackupInterval == null) {
                return;
            }
            Log.d(
                    Config.LOGTAG,
                    "recurring backup interval changed to: " + recurringBackupInterval);
            final var workManager = WorkManager.getInstance(requireContext());
            if (recurringBackupInterval <= 0) {
                workManager.cancelUniqueWork(RECURRING_BACKUP);
            } else {
                final Constraints constraints =
                        new Constraints.Builder()
                                .setRequiresBatteryNotLow(true)
                                .setRequiresStorageNotLow(true)
                                .build();

                final PeriodicWorkRequest periodicWorkRequest =
                        new PeriodicWorkRequest.Builder(
                                        ExportBackupWorker.class,
                                        recurringBackupInterval,
                                        TimeUnit.SECONDS)
                                .setConstraints(constraints)
                                .setInputData(
                                        new Data.Builder()
                                                .putBoolean("recurring_backup", true)
                                                .build())
                                .build();
                workManager.enqueueUniquePeriodicWork(
                        RECURRING_BACKUP, ExistingPeriodicWorkPolicy.UPDATE, periodicWorkRequest);
            }
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        requireActivity().setTitle(R.string.backup_and_restore);
    }

    private boolean onBackupPreferenceClicked(final Preference preference) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                            requireContext(), Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                requestStorageForBackupLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            } else {
                startOneOffBackup();
            }
        } else {
            startOneOffBackup();
        }
        return true;
    }

    private void startOneOffBackup() {
        // Resolve accounts + their attachment sizes on a background
        // thread so the dialog renders with the labels already
        // populated — walking the public-storage trees can take a
        // moment on devices with many photos / videos.
        final Context appContext = requireContext().getApplicationContext();
        Executors.newSingleThreadExecutor().execute(() -> {
            final List<Account> accounts = DatabaseBackend.getInstance(appContext).getAccounts();
            final List<AttachmentRow> rows = new ArrayList<>();
            long sumAll = 0L;
            for (final Account account : accounts) {
                final String jid = account.getJid().asBareJid().toString();
                final long bytes =
                        FileBackend.computeAttachmentBytesForAccount(appContext, jid);
                if (bytes > 0) {
                    rows.add(new AttachmentRow(account.getUuid(), jid, bytes));
                    sumAll += bytes;
                }
            }
            final long totalForUi = sumAll;
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded()) return;
                if (rows.isEmpty()) {
                    // Nothing on disk worth offering — fall through to
                    // the legacy backup flow with no surprise dialog.
                    enqueueBackup(new String[0]);
                    return;
                }
                showAttachmentPickerDialog(rows);
            });
        });
    }

    private static final class AttachmentRow {
        final String accountUuid;
        final String jid;
        final long bytes;
        boolean checked = false;

        AttachmentRow(final String accountUuid, final String jid, final long bytes) {
            this.accountUuid = accountUuid;
            this.jid = jid;
            this.bytes = bytes;
        }
    }

    private void showAttachmentPickerDialog(final List<AttachmentRow> rows) {
        final android.content.Context ctx = requireContext();
        final android.widget.LinearLayout container =
                new android.widget.LinearLayout(ctx);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        final int padPx = (int) (16 * ctx.getResources().getDisplayMetrics().density);
        container.setPadding(padPx, padPx / 2, padPx, padPx / 2);
        for (final AttachmentRow row : rows) {
            final android.widget.CheckBox cb = new android.widget.CheckBox(ctx);
            cb.setText(getString(
                    R.string.backup_account_row,
                    row.jid,
                    android.text.format.Formatter.formatShortFileSize(ctx, row.bytes)));
            cb.setChecked(false);
            cb.setOnCheckedChangeListener((b, isChecked) -> row.checked = isChecked);
            container.addView(cb);
        }
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.backup_include_attachments_title)
                .setMessage(R.string.backup_include_attachments_message)
                .setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.backup_button, (d, w) -> {
                    final List<String> selectedUuids = new ArrayList<>();
                    long selectedBytes = 0L;
                    for (final AttachmentRow row : rows) {
                        if (row.checked) {
                            selectedUuids.add(row.accountUuid);
                            selectedBytes += row.bytes;
                        }
                    }
                    confirmAndEnqueue(
                            selectedUuids.toArray(new String[0]), selectedBytes);
                })
                .show();
    }

    private void confirmAndEnqueue(final String[] selectedUuids, final long selectedBytes) {
        // Add ~10 MB slack for ZIP metadata + AES headers per archive.
        final long estimate =
                selectedBytes + 10L * 1024L * 1024L * Math.max(1, selectedUuids.length);
        final android.os.StatFs stat = new android.os.StatFs(
                android.os.Environment.getExternalStorageDirectory().getPath());
        final long available = stat.getAvailableBytes();
        // 10% safety margin: warn if the archive would land below 10%
        // free remaining.
        final long withMargin = (long) (available * 0.9d);
        if (selectedBytes > 0 && estimate > withMargin) {
            final android.content.Context ctx = requireContext();
            new MaterialAlertDialogBuilder(requireActivity())
                    .setTitle(R.string.backup_space_warning_title)
                    .setMessage(getString(
                            R.string.backup_space_warning_message,
                            android.text.format.Formatter.formatShortFileSize(ctx, estimate),
                            android.text.format.Formatter.formatShortFileSize(ctx, available)))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.confirm,
                            (d, w) -> enqueueBackup(selectedUuids))
                    .show();
            return;
        }
        enqueueBackup(selectedUuids);
    }

    private void enqueueBackup(final String[] attachmentAccountUuids) {
        final Data.Builder data = new Data.Builder();
        if (attachmentAccountUuids != null && attachmentAccountUuids.length > 0) {
            data.putStringArray(
                    ExportBackupWorker.INPUT_ATTACHMENT_ACCOUNTS, attachmentAccountUuids);
        }
        final OneTimeWorkRequest exportBackupWorkRequest =
                new OneTimeWorkRequest.Builder(ExportBackupWorker.class)
                        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        .setInputData(data.build())
                        .build();
        WorkManager.getInstance(requireContext())
                .enqueueUniqueWork(
                        CREATE_ONE_OFF_BACKUP, ExistingWorkPolicy.KEEP, exportBackupWorkRequest);
    }
}
