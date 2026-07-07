package eu.siacs.conversations.entities;

import android.content.ContentValues;
import android.database.Cursor;

public class CompanionSession {

    public static final String TABLENAME = "companion_sessions";
    public static final String SESSION_ID = "session_id";
    public static final String ACCOUNT_UUID = "account_uuid";
    public static final String BROWSER_JID = "browser_jid";
    public static final String SESSION_KEY = "session_key";
    public static final String BROWSER_PUBLIC_KEY = "browser_public_key";
    public static final String DEVICE_NAME = "device_name";
    public static final String CREATED_AT = "created_at";
    public static final String LAST_ACTIVITY = "last_activity";
    public static final String REVOKED = "revoked";
    public static final String TRUSTED = "trusted";
    public static final String KEEP_FOREVER = "keep_forever";
    public static final String RELAY_URL = "relay_url";
    public static final String CLIENT_PLATFORM = "client_platform";
    public static final String PENDING_DELETE_AT = "pending_delete_at";

    private String sessionId;
    private String accountUuid;
    private String browserJid;
    private byte[] sessionKey;
    private byte[] browserPublicKey;
    private String deviceName;
    private long createdAt;
    private long lastActivity;
    private boolean revoked;
    private boolean keepForever;
    private String relayUrl;
    private String clientPlatform;
    private long pendingDeleteAt;
    // Not persisted: wall-clock of the last time lastActivity was flushed to the
    // DB, used to throttle the per-message write on the dispatch thread.
    private transient long lastActivityPersistedAt;
    // Not persisted: the browser advertises (on pair/reconnect) whether it can
    // inflate compressed response frames (DecompressionStream available). volatile
    // because it is written on the WS dispatch thread and read on deltaExecutor /
    // reader threads when deciding whether to compress a response. Defaults false
    // (fail-safe -> uncompressed) and is re-advertised on every connection.
    private transient volatile boolean inflateCapable;

    public CompanionSession(
            final String sessionId,
            final String accountUuid,
            final String deviceName) {
        this.sessionId = sessionId;
        this.accountUuid = accountUuid;
        this.deviceName = deviceName;
        this.createdAt = System.currentTimeMillis();
        this.lastActivity = this.createdAt;
        this.revoked = false;
    }

    private CompanionSession() {}

    public static CompanionSession fromCursor(final Cursor cursor) {
        final CompanionSession session = new CompanionSession();
        session.sessionId = cursor.getString(cursor.getColumnIndexOrThrow(SESSION_ID));
        session.accountUuid = cursor.getString(cursor.getColumnIndexOrThrow(ACCOUNT_UUID));
        session.browserJid = cursor.getString(cursor.getColumnIndexOrThrow(BROWSER_JID));
        session.sessionKey = cursor.getBlob(cursor.getColumnIndexOrThrow(SESSION_KEY));
        session.browserPublicKey = cursor.getBlob(cursor.getColumnIndexOrThrow(BROWSER_PUBLIC_KEY));
        session.deviceName = cursor.getString(cursor.getColumnIndexOrThrow(DEVICE_NAME));
        session.createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(CREATED_AT));
        session.lastActivity = cursor.getLong(cursor.getColumnIndexOrThrow(LAST_ACTIVITY));
        session.revoked = cursor.getInt(cursor.getColumnIndexOrThrow(REVOKED)) > 0;
        try {
            session.keepForever = cursor.getInt(cursor.getColumnIndexOrThrow(KEEP_FOREVER)) > 0;
        } catch (final IllegalArgumentException ignored) {}
        try {
            session.relayUrl = cursor.getString(cursor.getColumnIndexOrThrow(RELAY_URL));
        } catch (final IllegalArgumentException ignored) {}
        try {
            session.clientPlatform = cursor.getString(cursor.getColumnIndexOrThrow(CLIENT_PLATFORM));
        } catch (final IllegalArgumentException ignored) {}
        try {
            session.pendingDeleteAt = cursor.getLong(cursor.getColumnIndexOrThrow(PENDING_DELETE_AT));
        } catch (final IllegalArgumentException ignored) {}
        return session;
    }

    public ContentValues getContentValues() {
        final ContentValues values = new ContentValues();
        values.put(SESSION_ID, sessionId);
        values.put(ACCOUNT_UUID, accountUuid);
        values.put(BROWSER_JID, browserJid);
        values.put(SESSION_KEY, sessionKey);
        values.put(BROWSER_PUBLIC_KEY, browserPublicKey);
        values.put(DEVICE_NAME, deviceName);
        values.put(CREATED_AT, createdAt);
        values.put(LAST_ACTIVITY, lastActivity);
        values.put(REVOKED, revoked ? 1 : 0);
        values.put(KEEP_FOREVER, keepForever ? 1 : 0);
        values.put(RELAY_URL, relayUrl);
        values.put(CLIENT_PLATFORM, clientPlatform);
        values.put(PENDING_DELETE_AT, pendingDeleteAt);
        return values;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getAccountUuid() {
        return accountUuid;
    }

    public String getBrowserJid() {
        return browserJid;
    }

    public void setBrowserJid(final String browserJid) {
        this.browserJid = browserJid;
    }

    public byte[] getSessionKey() {
        return sessionKey;
    }

    public void setSessionKey(final byte[] sessionKey) {
        this.sessionKey = sessionKey;
    }

    public void setBrowserPublicKey(final byte[] browserPublicKey) {
        this.browserPublicKey = browserPublicKey;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public void setDeviceName(final String deviceName) {
        this.deviceName = deviceName;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getLastActivity() {
        return lastActivity;
    }

    public void setLastActivity(final long lastActivity) {
        this.lastActivity = lastActivity;
    }

    public long getLastActivityPersistedAt() {
        return lastActivityPersistedAt;
    }

    public void setLastActivityPersistedAt(final long ts) {
        this.lastActivityPersistedAt = ts;
    }

    public boolean isInflateCapable() {
        return inflateCapable;
    }

    public void setInflateCapable(final boolean v) {
        this.inflateCapable = v;
    }

    public boolean isRevoked() {
        return revoked;
    }

    public void setRevoked(final boolean revoked) {
        this.revoked = revoked;
    }

    public boolean isKeepForever() {
        return keepForever;
    }

    public void setKeepForever(final boolean keepForever) {
        this.keepForever = keepForever;
    }

    public boolean isActive() {
        return !revoked && sessionKey != null;
    }

    public String getRelayUrl() {
        return relayUrl;
    }

    public void setRelayUrl(final String relayUrl) {
        this.relayUrl = relayUrl;
    }

    /**
     * Short "OS - Browser" label captured from the web companion's
     * userAgent on pair / reconnect. Nullable for sessions paired by
     * older builds that didn't send the field.
     */
    public String getClientPlatform() {
        return clientPlatform;
    }

    public void setClientPlatform(final String clientPlatform) {
        this.clientPlatform = clientPlatform;
    }

    /**
     * Unix-ms timestamp when the user initiated a confirmed-delete on
     * this session. Zero means no pending delete. Non-zero puts the
     * session into "Signing out — waiting for browser" state in the UI
     * until the browser confirms (or the user force-deletes).
     */
    public long getPendingDeleteAt() {
        return pendingDeleteAt;
    }

    public void setPendingDeleteAt(final long pendingDeleteAt) {
        this.pendingDeleteAt = pendingDeleteAt;
    }

    public boolean isPendingDelete() {
        return pendingDeleteAt > 0;
    }
}
