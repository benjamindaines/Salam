package eu.siacs.conversations.worker;

import static eu.siacs.conversations.utils.Compatibility.s;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import com.google.common.base.Stopwatch;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import com.google.common.io.CountingInputStream;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.Conversations;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.axolotl.SQLiteAxolotlStore;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.persistance.DatabaseBackend;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.utils.AccountUtils;
import eu.siacs.conversations.utils.BackupFileHeader;
import eu.siacs.conversations.xmpp.Jid;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.spec.InvalidKeySpecException;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;
import javax.crypto.BadPaddingException;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.io.CipherInputStream;
import org.bouncycastle.crypto.modes.AEADBlockCipher;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.json.JSONException;
import org.json.JSONObject;

public class ImportBackupWorker extends Worker {

    public static final String TAG_IMPORT_BACKUP = "tag-import-backup";

    private static final String DATA_KEY_PASSWORD = "password";
    private static final String DATA_KEY_URI = "uri";
    private static final String DATA_KEY_INCLUDE_OMEMO = "omemo";
    private static final String DATA_KEY_ATTACHMENTS_URI = "attachments_uri";

    private static final Collection<String> OMEMO_TABLE_LIST =
            Arrays.asList(
                    SQLiteAxolotlStore.PREKEY_TABLENAME,
                    SQLiteAxolotlStore.SIGNED_PREKEY_TABLENAME,
                    SQLiteAxolotlStore.SESSION_TABLENAME,
                    SQLiteAxolotlStore.IDENTITIES_TABLENAME);

    private static final List<String> TABLE_ALLOW_LIST =
            new ImmutableList.Builder<String>()
                    .add(Account.TABLENAME, Conversation.TABLENAME, Message.TABLENAME)
                    .addAll(OMEMO_TABLE_LIST)
                    .build();

    private static final Pattern COLUMN_PATTERN = Pattern.compile("^[a-zA-Z_]+$");

    private static final int NOTIFICATION_ID = 21;

    private final String password;
    private final Uri uri;
    private final boolean includeOmemo;
    private final Uri attachmentsUri;
    private int restoredAttachmentCount = 0;

    public ImportBackupWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
        final var inputData = workerParams.getInputData();
        this.password = inputData.getString(DATA_KEY_PASSWORD);
        this.uri = Uri.parse(inputData.getString(DATA_KEY_URI));
        this.includeOmemo = inputData.getBoolean(DATA_KEY_INCLUDE_OMEMO, true);
        final String attachments = inputData.getString(DATA_KEY_ATTACHMENTS_URI);
        this.attachmentsUri =
                Strings.isNullOrEmpty(attachments) ? null : Uri.parse(attachments);
    }

    @NonNull
    @Override
    public Result doWork() {
        final com.google.common.util.concurrent.ListenableFuture<Void> fgFuture =
                setForegroundAsync(getForegroundInfo());
        fgFuture.addListener(
                () -> {
                    try {
                        fgFuture.get();
                        Log.d(Config.LOGTAG, "ImportBackupWorker: foreground promoted");
                    } catch (final Throwable t) {
                        Log.w(Config.LOGTAG,
                                "ImportBackupWorker: foreground promotion failed", t);
                    }
                },
                java.util.concurrent.Executors.newSingleThreadExecutor());
        final Result result;
        try {
            result = importBackup(this.uri, this.password);
        } catch (final FileNotFoundException e) {
            return failure(Reason.FILE_NOT_FOUND);
        } catch (final Exception e) {
            Log.d(Config.LOGTAG, "error restoring backup " + uri, e);
            final Throwable throwable = e.getCause();
            if (throwable instanceof BadPaddingException || e instanceof ZipException) {
                return failure(Reason.DECRYPTION_FAILED);
            } else {
                return failure(Reason.GENERIC);
            }
        } finally {
            getApplicationContext()
                    .getSystemService(NotificationManager.class)
                    .cancel(NOTIFICATION_ID);
        }

        return result;
    }

    @NonNull
    @Override
    public ForegroundInfo getForegroundInfo() {
        final var notification = createImportBackupNotification(1, 0);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            return new ForegroundInfo(
                    NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            return new ForegroundInfo(NOTIFICATION_ID, notification);
        }
    }

    private Result importBackup(final Uri uri, final String password)
            throws IOException, InvalidKeySpecException {
        final var context = getApplicationContext();
        final var database = DatabaseBackend.getInstance(context);
        Log.d(Config.LOGTAG, "importing backup from " + uri);
        final Stopwatch stopwatch = Stopwatch.createStarted();
        final SQLiteDatabase db = database.getWritableDatabase();
        final InputStream inputStream;
        final String path = uri.getPath();
        final long fileSize;
        if ("file".equals(uri.getScheme()) && path != null) {
            final File file = new File(path);
            inputStream = new FileInputStream(file);
            fileSize = file.length();
        } else {
            final Cursor returnCursor =
                    context.getContentResolver().query(uri, null, null, null, null);
            if (returnCursor == null) {
                fileSize = 0;
            } else {
                returnCursor.moveToFirst();
                fileSize =
                        returnCursor.getLong(
                                returnCursor.getColumnIndexOrThrow(OpenableColumns.SIZE));
                returnCursor.close();
            }
            inputStream = context.getContentResolver().openInputStream(uri);
        }
        if (inputStream == null) {
            return failure(Reason.FILE_NOT_FOUND);
        }
        final CountingInputStream countingInputStream = new CountingInputStream(inputStream);
        final DataInputStream dataInputStream = new DataInputStream(countingInputStream);
        final BackupFileHeader backupFileHeader = BackupFileHeader.read(dataInputStream);
        Log.d(Config.LOGTAG, backupFileHeader.toString());

        final var accounts = database.getAccountAddresses();

        if (QuickConversationsService.isQuicksy() && !accounts.isEmpty()) {
            return failure(Reason.ACCOUNT_ALREADY_EXISTS);
        }

        if (accounts.contains(backupFileHeader.getJid())) {
            return failure(Reason.ACCOUNT_ALREADY_EXISTS);
        }

        final byte[] key = ExportBackupWorker.getKey(password, backupFileHeader.getSalt());

        final AEADBlockCipher cipher = GCMBlockCipher.newInstance(AESEngine.newInstance());
        cipher.init(
                false, new AEADParameters(new KeyParameter(key), 128, backupFileHeader.getIv()));
        final CipherInputStream cipherInputStream =
                new CipherInputStream(countingInputStream, cipher);

        final GZIPInputStream gzipInputStream = new GZIPInputStream(cipherInputStream);
        final BufferedReader reader =
                new BufferedReader(new InputStreamReader(gzipInputStream, StandardCharsets.UTF_8));
        final JsonReader jsonReader = new JsonReader(reader);
        if (jsonReader.peek() == JsonToken.BEGIN_ARRAY) {
            jsonReader.beginArray();
        } else {
            throw new IllegalStateException("Backup file did not begin with array");
        }
        // First paint right before the loop so a sub-second import
        // still produces a visible notification before the throttle
        // would otherwise gate the first tick.
        getApplicationContext()
                .getSystemService(NotificationManager.class)
                .notify(NOTIFICATION_ID, createImportBackupNotification(100, 0, 0));
        db.beginTransaction();
        long lastUpdate = 0;
        int lastPercent = -1;
        int rowsImported = 0;
        while (jsonReader.hasNext()) {
            if (jsonReader.peek() == JsonToken.BEGIN_OBJECT) {
                importRow(db, jsonReader, backupFileHeader.getJid(), password);
                rowsImported++;
            } else if (jsonReader.peek() == JsonToken.END_ARRAY) {
                jsonReader.endArray();
                continue;
            }
            // Throttle notification updates to ~once every 2 s: posting
            // on every row floods the system NotificationManager which
            // then drops / coalesces our updates and the notification
            // can stop rendering entirely.
            if (fileSize > 0) {
                final int p =
                        (int) Math.min(99L, countingInputStream.getCount() * 100L / fileSize);
                final long now = android.os.SystemClock.elapsedRealtime();
                if (p != lastPercent && (now - lastUpdate) > 2_000) {
                    lastPercent = p;
                    lastUpdate = now;
                    updateImportBackupNotification(100, p, rowsImported);
                }
            }
        }
        db.setTransactionSuccessful();
        db.endTransaction();
        final Jid jid = backupFileHeader.getJid();
        final Cursor countCursor =
                db.rawQuery(
                        "select count(messages.uuid) from messages join conversations on"
                                + " conversations.uuid=messages.conversationUuid join accounts on"
                                + " conversations.accountUuid=accounts.uuid where"
                                + " accounts.username=? and accounts.server=?",
                        new String[] {jid.getLocal(), jid.getDomain().toString()});
        countCursor.moveToFirst();
        final int count = countCursor.getInt(0);
        Log.d(Config.LOGTAG, String.format("restored %d messages in %s", count, stopwatch.stop()));
        countCursor.close();
        Conversations.getInstance(getApplicationContext()).resetAccounts();
        stopBackgroundService();
        if (attachmentsUri != null) {
            try {
                extractAttachments(attachmentsUri, password, jid);
            } catch (final Throwable t) {
                // Messages are already imported — don't let attachment
                // problems fail the whole restore. Log + toast and move on.
                Log.e(Config.LOGTAG, "failed to restore attachments archive", t);
                toastOnMain(R.string.restore_attachments_failed_toast);
            }
        }
        notifySuccess();
        return Result.success();
    }

    private void extractAttachments(final Uri attachmentsUri, final String password, final Jid jid)
            throws IOException, InvalidKeySpecException {
        final Context context = getApplicationContext();
        final NotificationManager notificationManager =
                context.getSystemService(NotificationManager.class);
        final InputStream inputStream;
        final long fileSize;
        if ("file".equals(attachmentsUri.getScheme()) && attachmentsUri.getPath() != null) {
            final File file = new File(attachmentsUri.getPath());
            inputStream = new FileInputStream(file);
            fileSize = file.length();
        } else {
            long size = 0;
            try (final Cursor cursor =
                    context.getContentResolver().query(attachmentsUri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    final int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (sizeColumn >= 0) size = cursor.getLong(sizeColumn);
                }
            }
            fileSize = size;
            inputStream = context.getContentResolver().openInputStream(attachmentsUri);
        }
        if (inputStream == null) {
            throw new FileNotFoundException(attachmentsUri.toString());
        }
        final CountingInputStream countingInputStream = new CountingInputStream(inputStream);
        final DataInputStream dataInputStream = new DataInputStream(countingInputStream);
        final BackupFileHeader header = BackupFileHeader.read(dataInputStream);
        if (!jid.equals(header.getJid())) {
            Log.w(
                    Config.LOGTAG,
                    "attachments archive JID "
                            + header.getJid()
                            + " does not match .ceb JID "
                            + jid
                            + " — skipping");
            inputStream.close();
            return;
        }
        final byte[] key = ExportBackupWorker.getKey(password, header.getSalt());
        final AEADBlockCipher cipher = GCMBlockCipher.newInstance(AESEngine.newInstance());
        cipher.init(false, new AEADParameters(new KeyParameter(key), 128, header.getIv()));
        final CipherInputStream cipherInputStream =
                new CipherInputStream(countingInputStream, cipher);
        // Export skipped the GZIP wrap for attachments (already-compressed
        // media), so the read path mirrors that: cipher → zip.
        // NOT try-with-resources: ZipInputStream stops reading at the end of the
        // zip directory and never consumes the trailing AES-GCM authentication
        // tag, so closing the underlying CipherInputStream runs doFinal() on
        // incomplete input and throws "mac check in GCM failed" — even after
        // every entry extracted fine. Each entry's CRC32 is already verified by
        // ZipInputStream during reading, so we close in a finally and treat that
        // close-time cipher-finalise error as non-fatal (otherwise a fully
        // successful restore reports a spurious "attachments could not be
        // restored"). A genuine decryption/corruption error surfaces while
        // reading entries inside the loop, and still propagates.
        final java.util.zip.ZipInputStream zip =
                new java.util.zip.ZipInputStream(cipherInputStream);
        try {
            // 64 KB to match the export side — fewer read/write cycles
            // per file at 20k+ scale.
            final byte[] buffer = new byte[65536];
            long lastUpdate = 0;
            int lastPercent = -1;
            int totalFiles = 0;
            int filesProcessed = 0;
            // Immediate first paint: the export now writes the manifest as
            // the first zip entry so we don't yet know `totalFiles`, but
            // pushing an indeterminate "Restoring attachments…" makes the
            // notification appear right away instead of waiting for the
            // first 2 s throttle window.
            notificationManager.notify(
                    NOTIFICATION_ID,
                    createRestoreAttachmentsNotification(100, 0, 0, 0));
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (isStopped()) break;
                if (entry.isDirectory()) {
                    zip.closeEntry();
                    continue;
                }
                if ("__manifest".equals(entry.getName())) {
                    // Sentinel record (first entry on new exports): parse
                    // file count for an accurate denominator in the
                    // progress notification. Don't write it to disk.
                    final java.io.ByteArrayOutputStream sink =
                            new java.io.ByteArrayOutputStream();
                    int read;
                    while ((read = zip.read(buffer)) != -1) {
                        sink.write(buffer, 0, read);
                        if (sink.size() > 4096) break; // sanity cap
                    }
                    zip.closeEntry();
                    totalFiles = parseManifestFiles(sink.toString(StandardCharsets.UTF_8.name()));
                    // Repaint with the real denominator the moment we
                    // know it, so the bar shows "0 / N" before any
                    // entry is processed.
                    notificationManager.notify(
                            NOTIFICATION_ID,
                            createRestoreAttachmentsNotification(100, 0, 0, totalFiles));
                    continue;
                }
                final File dest = resolveDestination(entry.getName());
                if (dest == null) {
                    Log.d(Config.LOGTAG, "ignoring zip entry " + entry.getName());
                    zip.closeEntry();
                    filesProcessed++;
                    continue;
                }
                // Only skip a file that already exists AND that this install
                // can actually read. A media file left on shared external
                // storage by a PREVIOUS install survives the uninstall but is
                // owned by that install's uid; under scoped storage the new
                // uid can't raw-path-read it (READ_MEDIA_* only grants
                // content:// access), so it would render as a grey image /
                // flat waveform and crash playback. In that case fall through
                // and rewrite it from the backup so the restored copy is owned
                // by — and readable to — the current install.
                if (dest.exists() && canCurrentAppRead(dest)) {
                    Log.d(Config.LOGTAG, "skipping existing " + dest.getAbsolutePath());
                    zip.closeEntry();
                    filesProcessed++;
                    // Tick the notification even for skipped files —
                    // otherwise long archives where every file already
                    // exists locally show no movement at all.
                    final long now = android.os.SystemClock.elapsedRealtime();
                    if ((now - lastUpdate) > 2_000) {
                        lastUpdate = now;
                        notificationManager.notify(
                                NOTIFICATION_ID,
                                createRestoreAttachmentsNotification(
                                        100,
                                        fileSize > 0
                                                ? (int) Math.min(
                                                        99L,
                                                        countingInputStream.getCount()
                                                                * 100L
                                                                / fileSize)
                                                : 0,
                                        filesProcessed,
                                        totalFiles));
                    }
                    continue;
                }
                if (dest.exists()) {
                    // Orphaned, unreadable file from an older install — drop it
                    // so the FileOutputStream below recreates it under our uid.
                    if (!dest.delete()) {
                        Log.w(
                                Config.LOGTAG,
                                "could not delete unreadable orphan " + dest.getAbsolutePath());
                    }
                }
                final File parent = dest.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    Log.w(
                            Config.LOGTAG,
                            "could not create parent for " + dest.getAbsolutePath());
                    zip.closeEntry();
                    filesProcessed++;
                    continue;
                }
                try (final java.io.FileOutputStream out = new java.io.FileOutputStream(dest)) {
                    int read;
                    while ((read = zip.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                    if (entry.getTime() > 0) {
                        dest.setLastModified(entry.getTime());
                    }
                    restoredAttachmentCount++;
                } catch (final IOException e) {
                    // Re-owning a foreign orphan can fail if the platform won't
                    // let us replace another app's file. Don't abort the whole
                    // archive over one file — log, drain the entry, move on.
                    Log.w(Config.LOGTAG, "could not write attachment " + dest.getAbsolutePath(), e);
                }
                filesProcessed++;
                zip.closeEntry();
                if (fileSize > 0) {
                    final int p = (int) Math.min(99L, countingInputStream.getCount() * 100L / fileSize);
                    final long now = android.os.SystemClock.elapsedRealtime();
                    if (p != lastPercent && (now - lastUpdate) > 2_000) {
                        lastPercent = p;
                        lastUpdate = now;
                        notificationManager.notify(
                                NOTIFICATION_ID,
                                createRestoreAttachmentsNotification(
                                        100, p, filesProcessed, totalFiles));
                    }
                }
            }
            // Final paint so the bar lands on the actual final state
            // even if the previous throttled tick was a moment ago.
            notificationManager.notify(
                    NOTIFICATION_ID,
                    createRestoreAttachmentsNotification(100, 100, filesProcessed, totalFiles));
        } finally {
            try {
                zip.close();
            } catch (final IOException e) {
                // Close-time GCM tag mac failure (see note above) — the files
                // already extracted and were CRC-verified, so this is benign.
                Log.d(Config.LOGTAG, "ignoring cipher finalise error closing attachments archive", e);
            }
        }
        Log.d(
                Config.LOGTAG,
                "restored " + restoredAttachmentCount + " attachments from " + attachmentsUri);
    }

    private static int parseManifestFiles(final String manifest) {
        if (Strings.isNullOrEmpty(manifest)) return 0;
        for (final String line : manifest.split("\n")) {
            final int eq = line.indexOf('=');
            if (eq <= 0) continue;
            if (!"files".equals(line.substring(0, eq).trim())) continue;
            try {
                return Integer.parseInt(line.substring(eq + 1).trim());
            } catch (final NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * Whether the CURRENT app process can actually read {@code file}. A real
     * open+read, not {@link File#canRead()} — under scoped storage the metadata
     * check can report readable while the FUSE layer still blocks the byte
     * stream for a file owned by another (e.g. previous-install) uid, which is
     * exactly the case we need to detect so we re-own it.
     */
    private static boolean canCurrentAppRead(final File file) {
        try (final FileInputStream in = new FileInputStream(file)) {
            in.read(); // -1 (empty file) still counts as readable
            return true;
        } catch (final Exception e) {
            return false;
        }
    }

    private File resolveDestination(final String entryName) {
        if (Strings.isNullOrEmpty(entryName)) return null;
        // Reject zip-slip attempts: normalise the path and require every
        // segment to be a non-empty, non-`..` literal so a malicious
        // archive can't escape the resolved media-type root.
        final String[] parts = entryName.split("/");
        if (parts.length < 4) return null;
        for (final String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) return null;
        }
        final String mediaType = parts[0];
        if (!eu.siacs.conversations.persistance.FileBackend.STORAGE_TYPES.contains(mediaType)) {
            return null;
        }
        File f = android.os.Environment.getExternalStoragePublicDirectory(mediaType);
        for (int i = 1; i < parts.length; i++) {
            f = new File(f, parts[i]);
        }
        // Belt + braces: after resolution, the canonical path must still
        // sit under the media-type root.
        try {
            final File root =
                    android.os.Environment.getExternalStoragePublicDirectory(mediaType)
                            .getCanonicalFile();
            if (!f.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator)) {
                return null;
            }
        } catch (final IOException e) {
            return null;
        }
        return f;
    }

    private Notification createRestoreAttachmentsNotification(
            final int max, final int progress, final int filesDone, final int totalFiles) {
        final var context = getApplicationContext();
        final var builder = new NotificationCompat.Builder(context, "backup");
        final String text =
                totalFiles > 0
                        ? context.getString(
                                R.string.notification_progress_files, filesDone, totalFiles)
                        : context.getString(
                                R.string.restoring_attachments_subtitle, filesDone);
        builder.setContentTitle(context.getString(R.string.restoring_attachments_title))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_unarchive_24dp)
                .setOngoing(true)
                .setLocalOnly(true)
                .setProgress(max, progress, false);
        return builder.build();
    }

    private void toastOnMain(final int stringRes) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    android.widget.Toast.makeText(
                                    getApplicationContext(), stringRes,
                                    android.widget.Toast.LENGTH_LONG)
                            .show();
                } catch (final Exception ignored) {
                }
            });
        } catch (final Exception ignored) {
        }
    }

    private void importRow(
            final SQLiteDatabase db,
            final JsonReader jsonReader,
            final Jid account,
            final String passphrase)
            throws IOException {
        jsonReader.beginObject();
        final String firstParameter = jsonReader.nextName();
        if (!firstParameter.equals("table")) {
            throw new IllegalStateException("Expected key 'table'");
        }
        final String table = jsonReader.nextString();
        if (!TABLE_ALLOW_LIST.contains(table)) {
            throw new IOException(String.format("%s is not recognized for import", table));
        }
        final ContentValues contentValues = new ContentValues();
        final String secondParameter = jsonReader.nextName();
        if (!secondParameter.equals("values")) {
            throw new IllegalStateException("Expected key 'values'");
        }
        jsonReader.beginObject();
        while (jsonReader.peek() != JsonToken.END_OBJECT) {
            final String name = jsonReader.nextName();
            if (COLUMN_PATTERN.matcher(name).matches()) {
                if (jsonReader.peek() == JsonToken.NULL) {
                    jsonReader.nextNull();
                    contentValues.putNull(name);
                } else if (jsonReader.peek() == JsonToken.NUMBER) {
                    contentValues.put(name, jsonReader.nextLong());
                } else {
                    contentValues.put(name, jsonReader.nextString());
                }
            } else {
                throw new IOException(String.format("Unexpected column name %s", name));
            }
        }
        jsonReader.endObject();
        jsonReader.endObject();
        if (Account.TABLENAME.equals(table)) {
            final Jid jid =
                    Jid.of(
                            contentValues.getAsString(Account.USERNAME),
                            contentValues.getAsString(Account.SERVER),
                            null);
            final String password = contentValues.getAsString(Account.PASSWORD);
            if (QuickConversationsService.isQuicksy()) {
                if (!jid.getDomain().equals(Config.QUICKSY_DOMAIN)) {
                    throw new IOException("Trying to restore non Quicksy account on Quicksy");
                }
            }
            if (jid.equals(account) && passphrase.equals(password)) {
                Log.d(Config.LOGTAG, "jid and password from backup header had matching row");
            } else {
                throw new IOException("jid or password in table did not match backup");
            }
            final var keys = Account.parseKeys(contentValues.getAsString(Account.KEYS));
            final var deviceId = keys.optString(SQLiteAxolotlStore.JSONKEY_REGISTRATION_ID);
            final var importReadyKeys = new JSONObject();
            if (!Strings.isNullOrEmpty(deviceId) && this.includeOmemo) {
                try {
                    importReadyKeys.put(SQLiteAxolotlStore.JSONKEY_REGISTRATION_ID, deviceId);
                } catch (final JSONException e) {
                    Log.e(Config.LOGTAG, "error writing omemo registration id", e);
                }
            }
            contentValues.put(Account.KEYS, importReadyKeys.toString());
        }
        if (this.includeOmemo) {
            db.insert(table, null, contentValues);
        } else {
            if (OMEMO_TABLE_LIST.contains(table)) {
                if (SQLiteAxolotlStore.IDENTITIES_TABLENAME.equals(table)
                        && contentValues.getAsInteger(SQLiteAxolotlStore.OWN) == 0) {
                    db.insert(table, null, contentValues);
                } else {
                    Log.d(Config.LOGTAG, "skipping over omemo key material in table " + table);
                }
            } else {
                db.insert(table, null, contentValues);
            }
        }
    }

    private void stopBackgroundService() {
        final var intent = new Intent(getApplicationContext(), XmppConnectionService.class);
        getApplicationContext().stopService(intent);
    }

    private void updateImportBackupNotification(
            final int max, final int progress, final int rowsImported) {
        getApplicationContext()
                .getSystemService(NotificationManager.class)
                .notify(
                        NOTIFICATION_ID,
                        createImportBackupNotification(max, progress, rowsImported));
    }

    private Notification createImportBackupNotification(
            final int max, final int progress, final int rowsImported) {
        final var context = getApplicationContext();
        final var builder = new NotificationCompat.Builder(getApplicationContext(), "backup");
        builder.setContentTitle(context.getString(R.string.restoring_backup))
                .setSmallIcon(R.drawable.ic_unarchive_24dp)
                .setOngoing(true)
                .setLocalOnly(true)
                .setProgress(max, progress, max == 1 && progress == 0);
        if (rowsImported > 0) {
            builder.setContentText(
                    context.getString(R.string.restoring_backup_rows, rowsImported));
        }
        return builder.build();
    }

    private Notification createImportBackupNotification(final int max, final int progress) {
        return createImportBackupNotification(max, progress, 0);
    }

    private void notifySuccess() {
        final var context = getApplicationContext();
        final var builder = new NotificationCompat.Builder(context, "backup");
        final String subtitle =
                restoredAttachmentCount > 0
                        ? context.getString(
                                R.string.notification_restored_backup_with_attachments,
                                restoredAttachmentCount)
                        : context.getString(R.string.notification_restored_backup_subtitle);
        builder.setContentTitle(context.getString(R.string.notification_restored_backup_title))
                .setContentText(subtitle)
                // Sticky completion: not swipeable, dismisses on tap
                // (autoCancel still works because contentIntent is set
                // further below for Conversations builds).
                .setOngoing(true)
                .setAutoCancel(true)
                .setLocalOnly(true)
                .setSmallIcon(R.drawable.ic_unarchive_24dp);
        if (QuickConversationsService.isConversations()
                && AccountUtils.MANAGE_ACCOUNT_ACTIVITY != null) {
            builder.setContentText(subtitle);
            builder.setContentIntent(
                    PendingIntent.getActivity(
                            context,
                            145,
                            new Intent(context, AccountUtils.MANAGE_ACCOUNT_ACTIVITY),
                            s()
                                    ? PendingIntent.FLAG_IMMUTABLE
                                            | PendingIntent.FLAG_UPDATE_CURRENT
                                    : PendingIntent.FLAG_UPDATE_CURRENT));
        }
        getApplicationContext()
                .getSystemService(NotificationManager.class)
                .notify(NOTIFICATION_ID + 2, builder.build());
    }

    public static Data data(final String password, final Uri uri, final boolean includeOmemo) {
        return data(password, uri, includeOmemo, null);
    }

    public static Data data(
            final String password,
            final Uri uri,
            final boolean includeOmemo,
            final Uri attachmentsUri) {
        final Data.Builder builder =
                new Data.Builder()
                        .putString(DATA_KEY_PASSWORD, password)
                        .putString(DATA_KEY_URI, uri.toString())
                        .putBoolean(DATA_KEY_INCLUDE_OMEMO, includeOmemo);
        if (attachmentsUri != null) {
            builder.putString(DATA_KEY_ATTACHMENTS_URI, attachmentsUri.toString());
        }
        return builder.build();
    }

    private static Result failure(final Reason reason) {
        return Result.failure(new Data.Builder().putString("reason", reason.toString()).build());
    }

    public enum Reason {
        ACCOUNT_ALREADY_EXISTS,
        DECRYPTION_FAILED,
        FILE_NOT_FOUND,
        GENERIC;

        public static Reason valueOfOrGeneric(final String value) {
            if (Strings.isNullOrEmpty(value)) {
                return GENERIC;
            }
            try {
                return valueOf(value);
            } catch (final IllegalArgumentException e) {
                return GENERIC;
            }
        }
    }
}
