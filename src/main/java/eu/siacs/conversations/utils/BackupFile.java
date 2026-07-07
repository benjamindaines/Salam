package eu.siacs.conversations.utils;

import android.content.Context;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.util.Log;
import androidx.documentfile.provider.DocumentFile;
import com.google.common.collect.Collections2;
import com.google.common.collect.ComparisonChain;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Ordering;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.persistance.DatabaseBackend;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.worker.ExportBackupWorker;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class BackupFile implements Comparable<BackupFile> {

    private static final ExecutorService BACKUP_FILE_READER_EXECUTOR =
            Executors.newSingleThreadExecutor();

    private final Uri uri;
    private final BackupFileHeader header;
    private Uri attachmentsUri;
    private long attachmentsBytes;

    private BackupFile(Uri uri, BackupFileHeader header) {
        this.uri = uri;
        this.header = header;
    }

    public static ListenableFuture<BackupFile> readAsync(final Context context, final Uri uri) {
        return Futures.submit(
                () -> {
                    final BackupFile backupFile = read(context, uri);
                    backupFile.discoverAttachments(context);
                    return backupFile;
                },
                BACKUP_FILE_READER_EXECUTOR);
    }

    private static BackupFile read(final File file) throws IOException {
        final FileInputStream fileInputStream = new FileInputStream(file);
        final DataInputStream dataInputStream = new DataInputStream(fileInputStream);
        BackupFileHeader backupFileHeader = BackupFileHeader.read(dataInputStream);
        fileInputStream.close();
        return new BackupFile(Uri.fromFile(file), backupFileHeader);
    }

    public static BackupFile read(final Context context, final Uri uri) throws IOException {
        final InputStream inputStream = context.getContentResolver().openInputStream(uri);
        if (inputStream == null) {
            throw new FileNotFoundException();
        }
        final DataInputStream dataInputStream = new DataInputStream(inputStream);
        final BackupFileHeader backupFileHeader = BackupFileHeader.read(dataInputStream);
        inputStream.close();
        return new BackupFile(uri, backupFileHeader);
    }

    public BackupFileHeader getHeader() {
        return header;
    }

    public Uri getUri() {
        return uri;
    }

    public Uri getAttachmentsUri() {
        return attachmentsUri;
    }

    public long getAttachmentsBytes() {
        return attachmentsBytes;
    }

    public boolean hasAttachments() {
        return attachmentsUri != null;
    }

    /**
     * Look in the parent folder of this `.ceb` for a sibling
     * `<jid>.<date>.attachments.ceb` that matches by full filename prefix
     * (jid + timestamp). Works for both `file://` and SAF tree URIs.
     * Silently no-ops on failure — the sibling is optional sweetener.
     */
    private void discoverAttachments(final Context context) {
        try {
            final String selfName = displayName(context, this.uri);
            if (selfName == null || !selfName.endsWith(".ceb")
                    || selfName.endsWith(".attachments.ceb")) return;
            final String stem = selfName.substring(0, selfName.length() - ".ceb".length());
            final String expected = stem + ".attachments.ceb";

            // Path 1: file:// scheme — direct parent scan.
            if ("file".equalsIgnoreCase(this.uri.getScheme())) {
                final String path = this.uri.getPath();
                if (path != null) {
                    final File parent = new File(path).getParentFile();
                    if (parent != null) {
                        final File sibling = new File(parent, expected);
                        if (sibling.isFile()) {
                            this.attachmentsUri = Uri.fromFile(sibling);
                            this.attachmentsBytes = sibling.length();
                            Log.d(Config.LOGTAG,
                                    "sibling attachments archive: " + sibling.getAbsolutePath());
                            return;
                        }
                    }
                }
            }

            // Path 2: content:// — `SingleDocumentFile.getParentFile()`
            // always returns null, so we can't navigate to siblings from
            // the URI itself. Walk persisted SAF tree URIs instead — if
            // the user's backup location is one of them, the sibling
            // will be there under its expected filename.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                for (final UriPermission perm :
                        context.getContentResolver().getPersistedUriPermissions()) {
                    final Uri treeUri = perm.getUri();
                    if (!DocumentsContract.isTreeUri(treeUri)) continue;
                    final DocumentFile tree = DocumentFile.fromTreeUri(context, treeUri);
                    if (tree == null || !tree.isDirectory()) continue;
                    final DocumentFile sibling = tree.findFile(expected);
                    if (sibling != null && sibling.isFile()) {
                        this.attachmentsUri = sibling.getUri();
                        this.attachmentsBytes = sibling.length();
                        Log.d(Config.LOGTAG,
                                "sibling attachments archive (SAF tree): " + sibling.getUri());
                        return;
                    }
                }
            }

            // Path 3: scan the app's default backup directory as a last
            // resort — useful when the .ceb was opened via a content://
            // file picker but the matching sibling sits next to the
            // export output the worker created.
            final File defaultDir = FileBackend.getBackupDirectory(context);
            if (defaultDir.isDirectory()) {
                final File sibling = new File(defaultDir, expected);
                if (sibling.isFile()) {
                    this.attachmentsUri = Uri.fromFile(sibling);
                    this.attachmentsBytes = sibling.length();
                    Log.d(Config.LOGTAG,
                            "sibling attachments archive (default dir): "
                                    + sibling.getAbsolutePath());
                    return;
                }
            }

            Log.d(Config.LOGTAG, "no sibling attachments archive for " + selfName);
        } catch (final Exception e) {
            Log.d(Config.LOGTAG, "could not discover sibling attachments archive", e);
        }
    }

    private static String displayName(final Context context, final Uri uri) {
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            final String path = uri.getPath();
            if (path == null) return null;
            return new File(path).getName();
        }
        final DocumentFile doc = DocumentFile.fromSingleUri(context, uri);
        return doc == null ? null : doc.getName();
    }

    public static ListenableFuture<List<BackupFile>> listAsync(final Context context) {
        return Futures.submit(() -> list(context), BACKUP_FILE_READER_EXECUTOR);
    }

    private static List<BackupFile> list(final Context context) {
        final var database = DatabaseBackend.getInstance(context);
        final var accounts = database.getAccountAddresses();
        final var backupFiles = new ImmutableList.Builder<BackupFile>();
        final var apps =
                ImmutableSet.of("Conversations", "Quicksy", context.getString(R.string.app_name));

        final var uriPermissions = context.getContentResolver().getPersistedUriPermissions();

        for (final UriPermission uriPermission : uriPermissions) {
            final var uri = uriPermission.getUri();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                    && DocumentsContract.isTreeUri(uri)) {
                Log.d(Config.LOGTAG, "looking for backups in " + uri);
                final var tree = DocumentFile.fromTreeUri(context, uriPermission.getUri());
                final var files = tree == null ? new DocumentFile[0] : tree.listFiles();
                for (final DocumentFile documentFile : files) {
                    final var name = documentFile.getName();
                    if (documentFile.isFile()
                            && name != null
                            && !name.endsWith(".attachments.ceb")
                            && (ExportBackupWorker.MIME_TYPE.equals(documentFile.getType())
                                    || name.endsWith(".ceb"))) {
                        try {
                            final BackupFile backupFile =
                                    BackupFile.read(context, documentFile.getUri());
                            if (accounts.contains(backupFile.getHeader().getJid())) {
                                Log.d(
                                        Config.LOGTAG,
                                        "skipping backup for " + backupFile.getHeader().getJid());
                            } else {
                                backupFile.discoverAttachments(context);
                                backupFiles.add(backupFile);
                            }
                        } catch (final IOException
                                | IllegalArgumentException
                                | BackupFileHeader.OutdatedBackupFileVersion e) {
                            Log.d(Config.LOGTAG, "unable to read backup file ", e);
                        }
                    }
                }
            }
        }

        final List<File> directories = new ArrayList<>();
        for (final String app : apps) {
            directories.add(FileBackend.getLegacyBackupDirectory(app));
        }
        if (uriPermissions.isEmpty()) {
            Log.d(
                    Config.LOGTAG,
                    "including default directory since no uri permissions have been granted");
            directories.add(FileBackend.getBackupDirectory(context));
        }
        for (final File directory : directories) {
            if (!directory.exists() || !directory.isDirectory()) {
                Log.d(Config.LOGTAG, "directory not found: " + directory.getAbsolutePath());
                continue;
            }
            final File[] files = directory.listFiles();
            if (files == null) {
                continue;
            }
            Log.d(Config.LOGTAG, "looking for backups in " + directory);
            for (final File file : files) {
                if (file.isFile()
                        && file.getName().endsWith(".ceb")
                        && !file.getName().endsWith(".attachments.ceb")) {
                    try {
                        final BackupFile backupFile = BackupFile.read(file);
                        if (accounts.contains(backupFile.getHeader().getJid())) {
                            Log.d(
                                    Config.LOGTAG,
                                    "skipping backup for " + backupFile.getHeader().getJid());
                        } else {
                            backupFile.discoverAttachments(context);
                            backupFiles.add(backupFile);
                        }
                    } catch (final IOException
                            | IllegalArgumentException
                            | BackupFileHeader.OutdatedBackupFileVersion e) {
                        Log.d(Config.LOGTAG, "unable to read backup file ", e);
                    }
                }
            }
        }
        final var list = backupFiles.build();
        if (QuickConversationsService.isQuicksy()) {
            return Ordering.natural()
                    .immutableSortedCopy(
                            Collections2.filter(
                                    list,
                                    b ->
                                            b.header
                                                    .getJid()
                                                    .getDomain()
                                                    .equals(Config.QUICKSY_DOMAIN)));
        }
        return Ordering.natural().immutableSortedCopy(backupFiles.build());
    }

    @Override
    public int compareTo(final BackupFile o) {
        return ComparisonChain.start()
                .compare(
                        o.header.getInstant().truncatedTo(ChronoUnit.DAYS),
                        header.getInstant().truncatedTo(ChronoUnit.DAYS))
                .compare(header.getJid(), o.header.getJid())
                .compare(o.header.getTimestamp(), header.getTimestamp())
                .result();
    }
}
