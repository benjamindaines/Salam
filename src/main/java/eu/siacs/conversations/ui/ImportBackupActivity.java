package eu.siacs.conversations.ui;

import android.Manifest;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.databinding.DataBindingUtil;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Transformations;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityImportBackupBinding;
import eu.siacs.conversations.databinding.DialogEnterPasswordBinding;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.ui.adapter.BackupFileAdapter;
import eu.siacs.conversations.utils.BackupFile;
import eu.siacs.conversations.utils.BackupFileHeader;
import eu.siacs.conversations.worker.ImportBackupWorker;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class ImportBackupActivity extends ActionBarActivity
        implements BackupFileAdapter.OnItemClickedListener {

    private ActivityImportBackupBinding binding;

    private BackupFileAdapter backupFileAdapter;

    private LiveData<Boolean> inProgressImport;
    private Uri currentRestoreDialog;
    private UUID currentWorkRequest;

    // The attachments checkbox waiting on a permission grant. On return it's
    // re-checked only if the needed access was actually obtained, so cancelling
    // or coming back without granting leaves it OFF.
    private android.widget.CompoundButton pendingAttachmentsToggle;
    // Backup whose attachments archive we need to reach via a SAF folder grant
    // (no-orphans path); set while OPEN_DOCUMENT_TREE is in flight.
    private BackupFile pendingArchiveBackupFile;
    // A content:// attachments archive resolved through the folder grant; used
    // by importBackup in preference to the auto-discovered (file://) one.
    private Uri resolvedAttachmentsUri;

    private final ActivityResultLauncher<Intent> requestAllFilesAccess =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        final android.widget.CompoundButton toggle =
                                this.pendingAttachmentsToggle;
                        this.pendingAttachmentsToggle = null;
                        if (toggle != null) {
                            // Returned from the attachments toggle's grant prompt:
                            // flip the box ON only if access is now granted.
                            if (hasAllFilesAccess()) {
                                toggle.setChecked(true);
                            }
                        } else if (hasAllFilesAccess()) {
                            // Empty-state "grant" route: the on-disk backups are
                            // now listable, so refresh.
                            loadBackupFiles();
                        }
                    });

    // One-time folder grant for the no-orphans path: the user grants the backup
    // folder, we resolve the attachments .ceb inside it as a readable content://
    // URI (and the grant persists for future restores).
    private final ActivityResultLauncher<Uri> pickBackupFolder =
            registerForActivityResult(
                    new ActivityResultContracts.OpenDocumentTree(),
                    this::onBackupFolderPicked);

    private final ActivityResultLauncher<String> openBackup =
            registerForActivityResult(
                    new ActivityResultContracts.GetContent(),
                    uri -> openBackupFileFromUri(uri, false));

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = DataBindingUtil.setContentView(this, R.layout.activity_import_backup);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        setSupportActionBar(binding.toolbar);

        final var workManager = WorkManager.getInstance(this);
        final var imports =
                workManager.getWorkInfosByTagLiveData(ImportBackupWorker.TAG_IMPORT_BACKUP);
        this.inProgressImport =
                Transformations.map(
                        imports, infos -> Iterables.any(infos, i -> !i.getState().isFinished()));

        this.inProgressImport.observe(
                this, inProgress -> setLoadingState(Boolean.TRUE.equals(inProgress)));

        if (savedInstanceState != null) {
            final var currentWorkRequest = savedInstanceState.getString("current-work-request");
            if (currentWorkRequest != null) {
                this.currentWorkRequest = UUID.fromString(currentWorkRequest);
            }
            final var currentRestoreDialog = savedInstanceState.getString("current-restore-dialog");
            if (currentRestoreDialog != null) {
                this.currentRestoreDialog = Uri.parse(currentRestoreDialog);
            }
        }
        monitorWorkRequest(this.currentWorkRequest);

        this.backupFileAdapter = new BackupFileAdapter();
        this.binding.list.setAdapter(this.backupFileAdapter);
        this.backupFileAdapter.setOnItemClickedListener(this);
        // Empty-state actions: pick a single .ceb directly (its content:// grant
        // covers it), or grant the backup FOLDER once — that persisted SAF tree
        // both lists the .ceb backups in it AND lets attachment restore resolve
        // the …attachments.ceb, all without all-files access.
        this.binding.emptyStatePick.setOnClickListener(v -> this.openBackup.launch("*/*"));
        this.binding.emptyStateGrant.setOnClickListener(v -> launchBackupFolderPickerForListing());
        if (this.currentRestoreDialog != null) {
            openBackupFileFromUri(this.currentRestoreDialog, false);
        }
    }

    private static boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        // Pre-R the legacy storage flag is honoured and direct File access works.
        return true;
    }

    private void launchAllFilesAccessSettings() {
        try {
            final Intent intent =
                    new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            requestAllFilesAccess.launch(intent);
        } catch (final Exception e) {
            try {
                requestAllFilesAccess.launch(
                        new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (final Exception ignored) {
                Toast.makeText(this, R.string.no_application_found, Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Whether the account being restored already has media folders on disk
     *  (orphans from a previous install). Reliable without all-files access —
     *  directory metadata is visible even when file content reads are blocked. */
    private boolean accountHasOrphanFolders(final BackupFile backupFile) {
        final var jid = backupFile.getHeader().getJid();
        if (jid == null) {
            return false;
        }
        return !eu.siacs.conversations.persistance.FileBackend.getAttachmentRootsForAccount(
                        getApplicationContext(), jid.asBareJid().toString())
                .isEmpty();
    }

    private static boolean isContentUri(final Uri uri) {
        return uri != null && "content".equalsIgnoreCase(uri.getScheme());
    }

    private void showAttachmentsAllFilesDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.all_files_access_title)
                .setMessage(R.string.restore_attachments_need_all_files)
                .setPositiveButton(R.string.grant, (d, w) -> launchAllFilesAccessSettings())
                .setNegativeButton(R.string.cancel, (d, w) -> this.pendingAttachmentsToggle = null)
                .setOnCancelListener(d -> this.pendingAttachmentsToggle = null)
                .show();
    }

    private void showBackupFolderGrantDialog(final BackupFile backupFile) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.restore_attachments_folder_title)
                .setMessage(R.string.restore_attachments_folder_message)
                .setPositiveButton(R.string.ok, (d, w) -> launchBackupFolderPicker(backupFile))
                .setNegativeButton(R.string.cancel, (d, w) -> clearPendingArchiveGrant())
                .setOnCancelListener(d -> clearPendingArchiveGrant())
                .show();
    }

    private void clearPendingArchiveGrant() {
        this.pendingAttachmentsToggle = null;
        this.pendingArchiveBackupFile = null;
    }

    private void launchBackupFolderPicker(final BackupFile backupFile) {
        // Pre-target the folder that holds the attachments .ceb so the user only
        // has to confirm "Use this folder".
        Uri initial = null;
        final Uri attach = backupFile.getAttachmentsUri();
        if (attach != null && "file".equalsIgnoreCase(attach.getScheme()) && attach.getPath() != null) {
            final String parent = new java.io.File(attach.getPath()).getParent();
            initial = externalStorageDocumentUriForPath(parent);
        }
        try {
            pickBackupFolder.launch(initial);
        } catch (final Exception e) {
            Toast.makeText(this, R.string.no_application_found, Toast.LENGTH_LONG).show();
            clearPendingArchiveGrant();
        }
    }

    /** Empty-state route: grant a backup folder so its persisted SAF tree feeds
     *  BackupFile.list (and attachment discovery). No pending restore → the
     *  callback just re-scans. */
    private void launchBackupFolderPickerForListing() {
        clearPendingArchiveGrant(); // ensure listing mode (no pending restore)
        try {
            pickBackupFolder.launch(
                    externalStorageDocumentUriForPath(
                            "/storage/emulated/0/Download/Salam/Backup"));
        } catch (final Exception e) {
            Toast.makeText(this, R.string.no_application_found, Toast.LENGTH_LONG).show();
        }
    }

    private void onBackupFolderPicked(final Uri treeUri) {
        final android.widget.CompoundButton toggle = this.pendingAttachmentsToggle;
        final BackupFile backupFile = this.pendingArchiveBackupFile;
        clearPendingArchiveGrant();
        if (treeUri == null) {
            return; // cancelled → leave things as they were
        }
        // Persist the read grant so it feeds BackupFile.list / attachment
        // discovery now and on future restores (and the worker can open it).
        try {
            getContentResolver()
                    .takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (final SecurityException e) {
            Log.d(Config.LOGTAG, "could not persist backup folder permission", e);
        }
        if (toggle != null && backupFile != null) {
            // Per-restore archive-resolution mode: resolve the …attachments.ceb
            // inside the granted folder and flip the toggle on if found.
            final Uri archive = findAttachmentsArchiveInTree(treeUri, backupFile);
            if (archive != null) {
                this.resolvedAttachmentsUri = archive;
                toggle.setChecked(true);
            } else {
                Toast.makeText(this, R.string.attachments_archive_not_in_folder, Toast.LENGTH_LONG)
                        .show();
            }
        } else {
            // Empty-state listing mode: the granted tree now feeds the scan.
            loadBackupFiles();
        }
    }

    /** Locate the matching {@code …attachments.ceb} inside a granted SAF tree and
     *  return its content:// URI (readable without all-files access). */
    private Uri findAttachmentsArchiveInTree(final Uri treeUri, final BackupFile backupFile) {
        try {
            final Uri attach = backupFile.getAttachmentsUri();
            if (attach == null || attach.getPath() == null) {
                return null;
            }
            final String expected = new java.io.File(attach.getPath()).getName();
            final var tree =
                    androidx.documentfile.provider.DocumentFile.fromTreeUri(this, treeUri);
            if (tree == null || !tree.isDirectory()) {
                return null;
            }
            final var match = tree.findFile(expected);
            return (match != null && match.isFile()) ? match.getUri() : null;
        } catch (final Exception e) {
            Log.d(Config.LOGTAG, "could not resolve attachments archive in folder", e);
            return null;
        }
    }

    private static Uri externalStorageDocumentUriForPath(final String absPath) {
        final String primary = "/storage/emulated/0/";
        if (absPath == null || !absPath.startsWith(primary)) {
            return null;
        }
        final String docId = "primary:" + absPath.substring(primary.length());
        return android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", docId);
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        getMenuInflater().inflate(R.menu.import_backup, menu);
        final MenuItem openBackup = menu.findItem(R.id.action_open_backup_file);
        final var inProgress =
                this.inProgressImport == null ? null : this.inProgressImport.getValue();
        openBackup.setVisible(!Boolean.TRUE.equals(inProgress));
        return true;
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle bundle) {
        if (this.currentWorkRequest != null) {
            bundle.putString("current-work-request", this.currentWorkRequest.toString());
        }
        if (this.currentRestoreDialog != null) {
            bundle.putString("current-restore-dialog", this.currentRestoreDialog.toString());
        }
        super.onSaveInstanceState(bundle);
    }

    @Override
    public void onStart() {
        super.onStart();

        final var intent = getIntent();
        final var action = intent == null ? null : intent.getAction();
        final var data = intent == null ? null : intent.getData();
        if (Intent.ACTION_VIEW.equals(action) && data != null) {
            openBackupFileFromUri(data, true);
            setIntent(new Intent(Intent.ACTION_MAIN));
            return;
        }

        // No runtime media permission is requested here: backup files (.ceb)
        // aren't media, so READ_MEDIA_* wouldn't grant access to them anyway —
        // it only produced confusing "audio" / "photos and videos" prompts.
        // The list populates from all-files access (when granted) or from a file
        // the user picks; the empty-state offers both when nothing is found.
        loadBackupFiles();
    }

    @Override
    public void onStop() {
        super.onStop();
    }

    private void loadBackupFiles() {
        final var future = BackupFile.listAsync(getApplicationContext());
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(List<BackupFile> files) {
                        runOnUiThread(() -> showBackupFiles(files));
                    }

                    @Override
                    public void onFailure(@NonNull Throwable t) {
                        runOnUiThread(() -> showBackupFiles(java.util.Collections.emptyList()));
                    }
                },
                ContextCompat.getMainExecutor(getApplication()));
    }

    private void showBackupFiles(final List<BackupFile> files) {
        backupFileAdapter.setFiles(files);
        final boolean empty = files.isEmpty();
        binding.list.setVisibility(empty ? View.GONE : View.VISIBLE);
        binding.emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        // The "choose backup folder" route helps whenever the list is empty —
        // it grants a SAF tree the scan can read (no all-files access needed),
        // regardless of whether all-files happens to be granted.
        binding.emptyStateGrant.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onClick(final BackupFile backupFile) {
        showEnterPasswordDialog(backupFile, false);
    }

    private void openBackupFileFromUri(final Uri uri, final boolean finishOnCancel) {
        final var backupFileFuture = BackupFile.readAsync(this, uri);
        Futures.addCallback(
                backupFileFuture,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final BackupFile backupFile) {
                        if (QuickConversationsService.isQuicksy()) {
                            if (!backupFile
                                    .getHeader()
                                    .getJid()
                                    .getDomain()
                                    .equals(Config.QUICKSY_DOMAIN)) {
                                Snackbar.make(
                                                binding.coordinator,
                                                R.string.non_quicksy_backup,
                                                Snackbar.LENGTH_LONG)
                                        .show();
                                return;
                            }
                        }
                        showEnterPasswordDialog(backupFile, finishOnCancel);
                    }

                    @Override
                    public void onFailure(@NonNull final Throwable throwable) {
                        Log.d(Config.LOGTAG, "could not open backup file " + uri, throwable);
                        showBackupThrowable(throwable);
                    }
                },
                ContextCompat.getMainExecutor(getApplication()));
    }

    private void showBackupThrowable(final Throwable throwable) {
        if (throwable instanceof BackupFileHeader.OutdatedBackupFileVersion) {
            Snackbar.make(
                            binding.coordinator,
                            R.string.outdated_backup_file_format,
                            Snackbar.LENGTH_LONG)
                    .show();
        } else if (throwable instanceof IOException
                || throwable instanceof IllegalArgumentException) {
            Snackbar.make(binding.coordinator, R.string.not_a_backup_file, Snackbar.LENGTH_LONG)
                    .show();
        } else if (throwable instanceof SecurityException e) {
            Log.d(Config.LOGTAG, "not able to parse backup file", e);
            Snackbar.make(
                            binding.coordinator,
                            R.string.sharing_application_not_grant_permission,
                            Snackbar.LENGTH_LONG)
                    .show();
        }
    }

    private void showEnterPasswordDialog(
            final BackupFile backupFile, final boolean finishOnCancel) {
        this.currentRestoreDialog = backupFile.getUri();
        this.resolvedAttachmentsUri = null;
        final DialogEnterPasswordBinding enterPasswordBinding =
                DataBindingUtil.inflate(
                        LayoutInflater.from(this), R.layout.dialog_enter_password, null, false);
        Log.d(Config.LOGTAG, "attempting to import " + backupFile.getUri());
        enterPasswordBinding.explain.setText(
                getString(
                        R.string.enter_password_to_restore,
                        backupFile.getHeader().getJid().toString()));
        if (backupFile.hasAttachments()) {
            enterPasswordBinding.attachmentsCard.setVisibility(View.VISIBLE);
            enterPasswordBinding.attachmentsSubtitle.setText(
                    getString(
                            R.string.restore_attachments_subtitle,
                            android.text.format.Formatter.formatShortFileSize(
                                    this, backupFile.getAttachmentsBytes())));
            // Gate attachments at toggle time. Turn the box back OFF and prompt;
            // it only flips ON once the needed access is obtained (handled in the
            // respective callbacks). Cancelling, or returning without granting,
            // leaves it OFF. Two cases when we don't already hold all-files:
            //   • orphan media folders for this account exist → we must
            //     read/overwrite another install's files → all-files mandatory.
            //   • no orphans (fresh writes work) but the archive is a raw file://
            //     we can't open → a one-time backup-folder SAF grant suffices.
            enterPasswordBinding.includeAttachments.setOnCheckedChangeListener(
                    (button, isChecked) -> {
                        if (!isChecked || hasAllFilesAccess()) {
                            return;
                        }
                        if (accountHasOrphanFolders(backupFile)) {
                            button.setChecked(false);
                            this.pendingAttachmentsToggle = button;
                            showAttachmentsAllFilesDialog();
                        } else if (!isContentUri(backupFile.getAttachmentsUri())) {
                            button.setChecked(false);
                            this.pendingAttachmentsToggle = button;
                            this.pendingArchiveBackupFile = backupFile;
                            showBackupFolderGrantDialog(backupFile);
                        }
                        // else: no orphans + archive already content:// → leave ON.
                    });
        }
        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        builder.setView(enterPasswordBinding.getRoot());
        builder.setTitle(R.string.enter_password);
        builder.setNegativeButton(
                R.string.cancel,
                (dialog, which) -> {
                    this.currentRestoreDialog = null;
                    if (finishOnCancel) {
                        finish();
                    }
                });
        builder.setPositiveButton(R.string.restore, null);
        builder.setCancelable(false);
        final AlertDialog dialog = builder.create();
        dialog.setOnShowListener((d) -> onDialogShow(backupFile, d, enterPasswordBinding));
        dialog.show();
    }

    private void onDialogShow(
            final BackupFile backupFile,
            final DialogInterface d,
            final DialogEnterPasswordBinding enterPasswordBinding) {
        if (d instanceof AlertDialog alertDialog) {
            alertDialog
                    .getButton(DialogInterface.BUTTON_POSITIVE)
                    .setOnClickListener(v -> onRestoreClick(backupFile, d, enterPasswordBinding));
        }
    }

    private void onRestoreClick(
            final BackupFile backupFile,
            final DialogInterface d,
            final DialogEnterPasswordBinding enterPasswordBinding) {
        final String password = enterPasswordBinding.accountPassword.getEditableText().toString();
        if (password.isEmpty()) {
            enterPasswordBinding.accountPasswordLayout.setError(
                    getString(R.string.please_enter_password));
            return;
        }
        final boolean includeAttachments =
                backupFile.hasAttachments()
                        && enterPasswordBinding.includeAttachments.isChecked();
        importBackup(
                backupFile,
                password,
                enterPasswordBinding.includeKeys.isChecked(),
                includeAttachments);
        d.dismiss();
    }

    private void importBackup(
            final BackupFile backupFile,
            final String password,
            final boolean includeOmemo,
            final boolean includeAttachments) {
        Uri attachmentsUri = null;
        if (includeAttachments) {
            // Prefer the SAF-granted archive URI (no-orphans folder-grant path);
            // otherwise the auto-discovered one (used with all-files access).
            attachmentsUri =
                    this.resolvedAttachmentsUri != null
                            ? this.resolvedAttachmentsUri
                            : backupFile.getAttachmentsUri();
            // Safety net: if orphan media folders exist for this account and we
            // no longer hold all-files access (revoked between toggle and tap),
            // we can't read/overwrite that media — drop attachments rather than
            // fail the whole restore. The toggle gate normally prevents this.
            if (accountHasOrphanFolders(backupFile) && !hasAllFilesAccess()) {
                attachmentsUri = null;
            }
        }
        enqueueImport(backupFile, password, includeOmemo, attachmentsUri);
    }

    private void enqueueImport(
            final BackupFile backupFile,
            final String password,
            final boolean includeOmemo,
            final Uri attachmentsUri) {
        final OneTimeWorkRequest importBackupWorkRequest =
                new OneTimeWorkRequest.Builder(ImportBackupWorker.class)
                        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        .setInputData(
                                ImportBackupWorker.data(
                                        password,
                                        backupFile.getUri(),
                                        includeOmemo,
                                        attachmentsUri))
                        .addTag(ImportBackupWorker.TAG_IMPORT_BACKUP)
                        .build();

        final var id = importBackupWorkRequest.getId();
        this.currentWorkRequest = id;
        monitorWorkRequest(id);

        final var workManager = WorkManager.getInstance(this);
        workManager.enqueue(importBackupWorkRequest);
    }

    private void monitorWorkRequest(final UUID uuid) {
        if (uuid == null) {
            return;
        }
        Log.d(Config.LOGTAG, "monitorWorkRequest(" + uuid + ")");
        final var workInfoLiveData = WorkManager.getInstance(this).getWorkInfoByIdLiveData(uuid);
        workInfoLiveData.observe(
                this,
                workInfo -> {
                    final var state = workInfo.getState();
                    if (state.isFinished()) {
                        this.currentWorkRequest = null;
                    }
                    if (state == WorkInfo.State.FAILED) {
                        final var data = workInfo.getOutputData();
                        final var reason =
                                ImportBackupWorker.Reason.valueOfOrGeneric(
                                        data.getString("reason"));
                        switch (reason) {
                            case DECRYPTION_FAILED -> onBackupDecryptionFailed();
                            case ACCOUNT_ALREADY_EXISTS -> onAccountAlreadySetup();
                            default -> onBackupRestoreFailed();
                        }
                    } else if (state == WorkInfo.State.SUCCEEDED) {
                        onBackupRestored();
                    }
                });
    }

    private void setLoadingState(final boolean loadingState) {
        Log.d(Config.LOGTAG, "setLoadingState(" + loadingState + ")");
        binding.coordinator.setVisibility(loadingState ? View.GONE : View.VISIBLE);
        binding.inProgress.setVisibility(loadingState ? View.VISIBLE : View.GONE);
        setTitle(loadingState ? R.string.restoring_backup : R.string.restore_backup);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        configureActionBar(getSupportActionBar(), !loadingState);
        invalidateOptionsMenu();
    }

    private void onAccountAlreadySetup() {
        Snackbar.make(binding.coordinator, R.string.account_already_setup, Snackbar.LENGTH_LONG)
                .show();
    }

    private void onBackupRestored() {
        final var intent = new Intent(this, ConversationActivity.class);
        intent.addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    private void onBackupDecryptionFailed() {
        Snackbar.make(binding.coordinator, R.string.unable_to_decrypt_backup, Snackbar.LENGTH_LONG)
                .show();
    }

    private void onBackupRestoreFailed() {
        Snackbar.make(binding.coordinator, R.string.unable_to_restore_backup, Snackbar.LENGTH_LONG)
                .show();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.action_open_backup_file) {
            this.openBackup.launch("*/*");
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
