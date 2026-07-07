package eu.siacs.conversations.xmpp.manager;

import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.XmppAxolotlMessage;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.ContactStories;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.StoryItem;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.xml.Element;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import im.conversations.android.xmpp.NodeConfiguration;
import im.conversations.android.xmpp.model.pubsub.Items;
import im.conversations.android.xmpp.model.story.AtomEntry;
import im.conversations.android.xmpp.model.story.StoryView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class StoryManager extends AbstractManager {

    private static final String PREFS_NAME = "story_viewed";
    private static final String KEY_VIEWED_IDS = "viewed_ids";
    // Contacts whose stories the user has hidden — keyed by bare JID string,
    // global across accounts. Survives story expiry (a hidden contact stays
    // hidden when they post again), unlike viewed ids which are pruned.
    private static final String PREFS_HIDDEN = "story_hidden";
    private static final String KEY_HIDDEN_JIDS = "hidden_jids";
    private static final String PREFS_DECRYPTED_STORIES = "story_decrypted_cache";
    // itemId -> absolute path to the gallery file we wrote at press-send.
    // Survives app restarts so server-side fetches don't strand own stories
    // with only their remote URL after a relaunch.
    private static final String PREFS_LOCAL_FILES = "story_local_files";

    private static final Set<StoryManager> activeInstances =
            Collections.synchronizedSet(Collections.newSetFromMap(new java.util.WeakHashMap<>()));
    private static final ExecutorService PREFETCH_EXECUTOR = Executors.newFixedThreadPool(3);

    // View-once consumption ledger (see ConsumeLedger): the story itemIds this
    // JID has already opened. Source of truth is the owner-private STORY_VIEWS
    // PEP node (synced across the user's devices); a SharedPreferences mirror
    // keeps a consumed story from reappearing before the PEP fetch lands and
    // across offline, with an offline publish queue flushed on reconnect.
    private static final String PREFS_VIEW_ONCE = "story_view_once";

    private final XmppConnectionService service;
    private final ConcurrentHashMap<Jid, ContactStories> storyCache = new ConcurrentHashMap<>();
    private final Set<String> viewedItemIds = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> hiddenContactJids = Collections.synchronizedSet(new HashSet<>());
    // Per-JID "already opened this view-once story" ledger (the STORY_VIEWS PEP
    // node + local mirror + offline queue), shared with the chat-media twin.
    private final ConsumeLedger viewOnceLedger;
    private final SharedPreferences viewedPrefs;
    private final SharedPreferences hiddenPrefs;
    private final SharedPreferences decryptedStoryPrefs;
    private final SharedPreferences localFilePrefs;

    // --- State machine ---
    private enum PublishState { IDLE, COPYING_FILE, UPLOADING, PUBLISHING, FAILED }

    private final Object stateLock = new Object();
    private PublishState publishState = PublishState.IDLE;
    private String failedReason;
    private String pendingType;
    private String pendingBody;
    private String pendingBgColor;
    private String pendingUrl;
    private File pendingFile;
    private String pendingItemId;
    private boolean pendingEncrypted;
    private boolean pendingViewOnce;
    private String pendingAudienceMode;
    private Set<String> pendingAudienceJids;
    private ScheduledFuture<?> timeoutFuture;

    // --- Offline story queue ---
    private static final String PREFS_QUEUE = "story_queue";
    private static final String KEY_QUEUE = "pending_stories";
    private final SharedPreferences queuePrefs;
    private final java.util.List<PendingStory> storyQueue = new java.util.ArrayList<>();
    private boolean processingQueue = false;

    public static class PendingStory {
        public String id;
        public String accountJid;
        public String type;
        public String body;
        public String bgColor;
        public String filePath;
        public String mimeType;
        public boolean encrypted;
        public boolean viewOnce;
        public long createdAt;
        public String status; // QUEUED, UPLOADING, PUBLISHING, DONE, FAILED
        public String audienceMode; // "all", "except", "selected"
        public Set<String> audienceJids;

        public org.json.JSONObject toJson() throws org.json.JSONException {
            final var j = new org.json.JSONObject();
            j.put("id", id);
            j.put("accountJid", accountJid);
            j.put("type", type);
            if (body != null) j.put("body", body);
            if (bgColor != null) j.put("bgColor", bgColor);
            if (filePath != null) j.put("filePath", filePath);
            if (mimeType != null) j.put("mimeType", mimeType);
            j.put("encrypted", encrypted);
            j.put("viewOnce", viewOnce);
            j.put("createdAt", createdAt);
            j.put("status", status);
            if (audienceMode != null) j.put("audienceMode", audienceMode);
            if (audienceJids != null && !audienceJids.isEmpty()) {
                j.put("audienceJids", new org.json.JSONArray(audienceJids));
            }
            return j;
        }

        public static PendingStory fromJson(final org.json.JSONObject j) throws org.json.JSONException {
            final var ps = new PendingStory();
            ps.id = j.getString("id");
            ps.accountJid = j.getString("accountJid");
            ps.type = j.getString("type");
            ps.body = j.optString("body", null);
            ps.bgColor = j.optString("bgColor", null);
            ps.filePath = j.optString("filePath", null);
            ps.mimeType = j.optString("mimeType", null);
            ps.encrypted = j.optBoolean("encrypted", false);
            ps.viewOnce = j.optBoolean("viewOnce", false);
            ps.createdAt = j.getLong("createdAt");
            ps.status = j.optString("status", "QUEUED");
            ps.audienceMode = j.optString("audienceMode", null);
            final var jidsArr = j.optJSONArray("audienceJids");
            if (jidsArr != null) {
                ps.audienceJids = new HashSet<>();
                for (int i = 0; i < jidsArr.length(); i++) {
                    ps.audienceJids.add(jidsArr.getString(i));
                }
            }
            return ps;
        }
    }

    public StoryManager(final XmppConnectionService service, final XmppConnection connection) {
        super(service.getApplicationContext(), connection);
        this.service = service;
        this.viewedPrefs = service.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE);
        this.hiddenPrefs = service.getApplicationContext()
                .getSharedPreferences(PREFS_HIDDEN, android.content.Context.MODE_PRIVATE);
        this.decryptedStoryPrefs = service.getApplicationContext()
                .getSharedPreferences(PREFS_DECRYPTED_STORIES, android.content.Context.MODE_PRIVATE);
        this.localFilePrefs = service.getApplicationContext()
                .getSharedPreferences(PREFS_LOCAL_FILES, android.content.Context.MODE_PRIVATE);
        this.queuePrefs = service.getApplicationContext()
                .getSharedPreferences(PREFS_QUEUE, android.content.Context.MODE_PRIVATE);
        this.viewOnceLedger =
                new ConsumeLedger(
                        service.getApplicationContext(),
                        PREFS_VIEW_ONCE,
                        "StoryManager",
                        Namespace.STORY_VIEWS,
                        NodeConfiguration.STORY_VIEWS,
                        StoryView::new,
                        connection,
                        this::getAccount,
                        newlyConsumed -> {
                            service.updateConversationUi();
                            service.relayStoryUpdateToCompanion();
                        });
        loadViewedIds();
        loadHiddenJids();
        loadQueue();
        restoreQueuedStoriesToCache();
        activeInstances.add(this);
    }

    private void loadViewedIds() {
        final Set<String> saved = viewedPrefs.getStringSet(KEY_VIEWED_IDS, null);
        if (saved != null) {
            viewedItemIds.addAll(saved);
        }
    }

    private void persistViewedIds() {
        viewedPrefs.edit().putStringSet(KEY_VIEWED_IDS, new HashSet<>(viewedItemIds)).apply();
    }

    public boolean isViewOnceConsumed(final String itemId) {
        return viewOnceLedger.isConsumed(itemId);
    }

    /** Fresh cross-device "is this view-once story consumed?" gate (single-item
     *  node lookup) — see {@link ConsumeLedger#checkConsumedFresh}. */
    public void checkViewOnceConsumedFresh(
            final String itemId, final ConsumeLedger.ConsumedCallback callback) {
        viewOnceLedger.checkConsumedFresh(itemId, callback);
    }

    private void loadHiddenJids() {
        final Set<String> saved = hiddenPrefs.getStringSet(KEY_HIDDEN_JIDS, null);
        if (saved != null) {
            hiddenContactJids.addAll(saved);
        }
    }

    private void persistHiddenJids() {
        hiddenPrefs.edit()
                .putStringSet(KEY_HIDDEN_JIDS, new HashSet<>(hiddenContactJids))
                .apply();
    }

    // --- Queue persistence ---

    private void loadQueue() {
        storyQueue.clear();
        final String json = queuePrefs.getString(KEY_QUEUE, null);
        if (json == null) return;
        try {
            final var arr = new org.json.JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                storyQueue.add(PendingStory.fromJson(arr.getJSONObject(i)));
            }
        } catch (final Exception e) {
            android.util.Log.w("StoryManager", "Failed to load story queue", e);
        }
    }

    private void saveQueue() {
        try {
            final var arr = new org.json.JSONArray();
            for (final PendingStory ps : storyQueue) {
                if (!"DONE".equals(ps.status)) arr.put(ps.toJson());
            }
            queuePrefs.edit().putString(KEY_QUEUE, arr.toString()).apply();
        } catch (final Exception e) {
            android.util.Log.w("StoryManager", "Failed to save story queue", e);
        }
    }

    private void restoreQueuedStoriesToCache() {
        if (getAccount() == null || !getAccount().isEnabled()) return;
        final Jid ownJid = getAccount().getJid().asBareJid();
        final String ownJidStr = ownJid.toString();
        // Clean stale and completed entries
        storyQueue.removeIf(ps ->
                "DONE".equals(ps.status) || "FAILED".equals(ps.status));
        // Reset stuck entries from previous crashed run back to QUEUED
        for (final PendingStory ps : storyQueue) {
            if ("PUBLISHING".equals(ps.status) || "UPLOADING".equals(ps.status)) {
                ps.status = "QUEUED";
            }
        }
        // Remove entries older than 24 hours (can't publish expired stories)
        final long cutoff = System.currentTimeMillis() - (24 * 60 * 60 * 1000L);
        storyQueue.removeIf(ps -> ps.createdAt < cutoff);
        // Only restore items for THIS account
        for (final PendingStory ps : storyQueue) {
            if (!ownJidStr.equals(ps.accountJid)) continue;
            // For media stories, verify the file still exists
            if (ps.filePath != null && !new File(ps.filePath).exists()) {
                ps.status = "FAILED";
                continue;
            }
            final StoryItem item = new StoryItem(ps.id, ownJid, ps.createdAt,
                    ps.type, ps.body, null, ps.bgColor, ps.encrypted);
            item.setViewOnce(ps.viewOnce);
            item.setPending(true);
            item.setViewed(true);
            // Make the queued cache file the viewer's source so own stories
            // render while offline instead of falling through to a null url.
            if (ps.filePath != null) item.setLocalFile(ps.filePath);
            final ContactStories cs = getOrCreateContactStories(ownJid);
            boolean exists = false;
            for (final StoryItem existing : cs.getStories()) {
                if (existing.getItemId().equals(ps.id)) { exists = true; break; }
            }
            if (!exists) cs.addStory(item);
        }
        saveQueue();
    }

    public void enqueueStory(final PendingStory ps) {
        storyQueue.add(ps);
        saveQueue();
        // Add to local cache so it shows in timeline
        final Jid ownJid = getAccount().getJid().asBareJid();
        final StoryItem item = new StoryItem(ps.id, ownJid, ps.createdAt,
                ps.type, ps.body, null, ps.bgColor, ps.encrypted);
        item.setPending(true);
        item.setViewed(true);
        if (ps.filePath != null) {
            item.setLocalFile(ps.filePath);
            rememberLocalFile(ps.id, ps.filePath);
        }
        getOrCreateContactStories(ownJid).addStory(item);
        service.updateConversationUi();
        service.relayStoryUpdateToCompanion();
    }

    public void processQueue() {
        if (processingQueue) return;
        if (getAccount() == null || !getAccount().isEnabled()) return;
        if (!getAccount().isOnlineAndConnected()) return;
        final String accountJid = getAccount().getJid().asBareJid().toString();
        final java.util.List<PendingStory> pending = new java.util.ArrayList<>();
        for (final PendingStory ps : storyQueue) {
            if ("QUEUED".equals(ps.status) && accountJid.equals(ps.accountJid)) {
                pending.add(ps);
            }
        }
        if (pending.isEmpty()) return;
        processingQueue = true;
        processNextInQueue(pending, 0);
    }

    private void processNextInQueue(final java.util.List<PendingStory> pending, final int index) {
        if (index >= pending.size()) {
            processingQueue = false;
            return;
        }
        final PendingStory ps = pending.get(index);
        ps.status = "PUBLISHING";
        saveQueue();

        // Set up pending data for doPublish
        synchronized (stateLock) {
            pendingItemId = ps.id;
            pendingType = ps.type;
            pendingBody = ps.body;
            pendingBgColor = ps.bgColor;
            pendingEncrypted = ps.encrypted;
            pendingViewOnce = ps.viewOnce;
            pendingAudienceMode = ps.audienceMode;
            pendingAudienceJids = ps.audienceJids;
            if (ps.filePath != null) {
                pendingFile = new File(ps.filePath);
                if (!pendingFile.exists()) {
                    ps.status = "FAILED";
                    saveQueue();
                    processNextInQueue(pending, index + 1);
                    return;
                }
                // Need to upload first
                pendingUrl = null;
                publishState = PublishState.UPLOADING;
            } else {
                pendingUrl = null;
                pendingFile = null;
            }
        }

        if (ps.filePath != null && pendingUrl == null) {
            // Upload media then publish
            startUpload(ps, pending, index);
        } else {
            // Text story — publish directly
            publishQueuedStory(ps, pending, index);
        }
    }

    private void startUpload(final PendingStory ps, final java.util.List<PendingStory> pending, final int index) {
        ps.status = "UPLOADING";
        saveQueue();
        final android.net.Uri fileUri = android.net.Uri.fromFile(new File(ps.filePath));
        service.uploadStoryFile(getAccount(), fileUri, ps.type,
                new eu.siacs.conversations.services.XmppConnectionService.OnStoryUploadComplete() {
            @Override
            public void onUploadComplete(final String url) {
                synchronized (stateLock) {
                    pendingUrl = url;
                }
                publishQueuedStory(ps, pending, index);
            }

            @Override
            public void onUploadFailed(final String reason) {
                ps.status = "FAILED";
                saveQueue();
                synchronized (stateLock) {
                    publishState = PublishState.IDLE;
                }
                processNextInQueue(pending, index + 1);
            }
        });
    }

    private void publishQueuedStory(final PendingStory ps, final java.util.List<PendingStory> pending, final int index) {
        // Use existing doPublish mechanism but with a callback to continue queue
        final Runnable onComplete = () -> {
            ps.status = "DONE";
            // Update the local StoryItem's pending flag and timestamp
            final Jid ownJid = getAccount().getJid().asBareJid();
            final ContactStories cs = storyCache.get(ownJid);
            if (cs != null) {
                for (final StoryItem item : cs.getStories()) {
                    if (item.getItemId().equals(ps.id)) {
                        item.setPending(false);
                        item.setPublishedTimestamp(System.currentTimeMillis());
                        break;
                    }
                }
            }
            storyQueue.remove(ps);
            saveQueue();
            service.updateConversationUi();
            service.relayStoryUpdateToCompanion();
            processNextInQueue(pending, index + 1);
        };

        final Runnable onFail = () -> {
            ps.status = "FAILED";
            saveQueue();
            processNextInQueue(pending, index + 1);
        };

        // Publish using the existing mechanism
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                doPublish(onComplete, onFail);
            } catch (final Exception e) {
                android.util.Log.w("StoryManager", "Queue publish failed", e);
                onFail.run();
            }
        });
    }

    public int getQueuedCount() {
        final String accountJid = getAccount() != null ? getAccount().getJid().asBareJid().toString() : "";
        int count = 0;
        for (final PendingStory ps : storyQueue) {
            if (accountJid.equals(ps.accountJid) && !"DONE".equals(ps.status)) count++;
        }
        return count;
    }

    // --- Public query methods ---

    public boolean isSending() {
        synchronized (stateLock) {
            return publishState == PublishState.COPYING_FILE
                    || publishState == PublishState.UPLOADING
                    || publishState == PublishState.PUBLISHING;
        }
    }

    public boolean isFailed() {
        synchronized (stateLock) {
            return publishState == PublishState.FAILED;
        }
    }

    public String getFailedReason() {
        synchronized (stateLock) {
            return failedReason;
        }
    }

    // --- Publish entry points ---

    public ListenableFuture<Void> publishTextStory(final String body, final String bgColor) {
        return publishTextStory(body, bgColor, false);
    }

    public ListenableFuture<Void> publishTextStory(final String body, final String bgColor, final boolean encrypted) {
        return publishTextStory(body, bgColor, encrypted, null, null);
    }

    public ListenableFuture<Void> publishTextStory(final String body, final String bgColor,
            final boolean encrypted, final String audienceMode, final Set<String> audienceJids) {
        return publishTextStory(body, bgColor, encrypted, audienceMode, audienceJids, false);
    }

    public ListenableFuture<Void> publishTextStory(final String body, final String bgColor,
            final boolean encrypted, final String audienceMode, final Set<String> audienceJids,
            final boolean viewOnce) {
        synchronized (stateLock) {
            if (isSendingInternal()) {
                return rejectedFuture("Already sending a story");
            }
            if (!getAccount().isOnlineAndConnected()) {
                final PendingStory ps = new PendingStory();
                ps.id = java.util.UUID.randomUUID().toString();
                ps.accountJid = getAccount().getJid().asBareJid().toString();
                ps.type = StoryItem.TYPE_TEXT;
                ps.body = body;
                ps.bgColor = bgColor;
                ps.encrypted = encrypted;
                ps.viewOnce = viewOnce;
                ps.audienceMode = audienceMode;
                ps.audienceJids = audienceJids;
                ps.createdAt = System.currentTimeMillis();
                ps.status = "QUEUED";
                enqueueStory(ps);
                return com.google.common.util.concurrent.Futures.immediateFuture(null);
            }
            pendingType = StoryItem.TYPE_TEXT;
            pendingBody = body;
            pendingBgColor = bgColor;
            pendingUrl = null;
            pendingFile = null;
            pendingEncrypted = encrypted;
            pendingViewOnce = viewOnce;
            pendingAudienceMode = audienceMode;
            pendingAudienceJids = audienceJids;
            return doPublish();
        }
    }

    /**
     * Entry point for image/video stories. Copies the file from the content:// URI
     * to app-owned storage immediately, then uploads and publishes.
     * The activity can finish immediately after calling this.
     */
    public void publishMediaStory(final Uri fileUri, final String type) {
        publishMediaStory(fileUri, type, false);
    }

    public void publishMediaStory(final Uri fileUri, final String type, final boolean encrypted) {
        publishMediaStory(fileUri, type, encrypted, null, null);
    }

    public void publishMediaStory(final Uri fileUri, final String type, final boolean encrypted,
            final String audienceMode, final Set<String> audienceJids) {
        publishMediaStory(fileUri, type, encrypted, audienceMode, audienceJids, null, false);
    }

    public void publishMediaStory(final Uri fileUri, final String type, final boolean encrypted,
            final String audienceMode, final Set<String> audienceJids,
            final String qualityModeOverride) {
        publishMediaStory(fileUri, type, encrypted, audienceMode, audienceJids, qualityModeOverride, false);
    }

    public void publishMediaStory(final Uri fileUri, final String type, final boolean encrypted,
            final String audienceMode, final Set<String> audienceJids,
            final String qualityModeOverride, final boolean viewOnce) {
        synchronized (stateLock) {
            if (isSendingInternal()) {
                Log.w(Config.LOGTAG, "StoryManager: publishMediaStory called while already sending");
                return;
            }
            publishState = PublishState.COPYING_FILE;
            pendingType = type;
            pendingBody = null;
            pendingBgColor = null;
            pendingUrl = null;
            pendingFile = null;
            pendingEncrypted = encrypted;
            pendingViewOnce = viewOnce;
            pendingAudienceMode = audienceMode;
            pendingAudienceJids = audienceJids;
        }
        service.updateConversationUi();

        // Copy file on background thread while URI permission is still valid
        service.internalPingExecutor.execute(() -> {
            File copiedFile = null;
            try {
                copiedFile = copyToAppStorage(fileUri, type, qualityModeOverride);
                synchronized (stateLock) {
                    if (publishState != PublishState.COPYING_FILE) {
                        // State changed (e.g. clearFailed called), abort
                        if (copiedFile.exists()) copiedFile.delete();
                        return;
                    }
                    pendingFile = copiedFile;
                    if (!getAccount().isOnlineAndConnected()) {
                        // Queue for later
                        publishState = PublishState.IDLE;
                        final PendingStory ps = new PendingStory();
                        ps.id = java.util.UUID.randomUUID().toString();
                        ps.accountJid = getAccount().getJid().asBareJid().toString();
                        ps.type = type;
                        ps.filePath = copiedFile.getAbsolutePath();
                        ps.mimeType = type.equals(StoryItem.TYPE_VIDEO) ? "video/mp4" : "image/jpeg";
                        ps.encrypted = encrypted;
                        ps.viewOnce = viewOnce;
                        ps.audienceMode = audienceMode;
                        ps.audienceJids = audienceJids;
                        ps.createdAt = System.currentTimeMillis();
                        ps.status = "QUEUED";
                        enqueueStory(ps);
                        return;
                    }
                    publishState = PublishState.UPLOADING;
                }
                Log.d(Config.LOGTAG, "StoryManager: file copied, starting upload. size=" + copiedFile.length());
                service.updateConversationUi();
                startUpload();
            } catch (final Exception e) {
                Log.e(Config.LOGTAG, "StoryManager: failed to copy file", e);
                if (copiedFile != null && copiedFile.exists()) {
                    copiedFile.delete();
                }
                synchronized (stateLock) {
                    transitionToFailed("Failed to copy file: " + e.getMessage());
                }
            }
        });
    }

    // --- Internal publish/upload orchestration ---

    private void startUpload() {
        final File fileToUpload;
        final String type;
        synchronized (stateLock) {
            fileToUpload = pendingFile;
            type = pendingType;
            if (fileToUpload == null || publishState != PublishState.UPLOADING) return;
        }

        service.uploadStoryFile(getAccount(), Uri.fromFile(fileToUpload), type,
                new XmppConnectionService.OnStoryUploadComplete() {
                    @Override
                    public void onUploadComplete(final String downloadUrl) {
                        Log.d(Config.LOGTAG, "StoryManager: upload complete, url=" + downloadUrl);
                        synchronized (stateLock) {
                            if (publishState != PublishState.UPLOADING) return;
                            pendingUrl = downloadUrl;
                            doPublish();
                        }
                    }

                    @Override
                    public void onUploadFailed(final String message) {
                        Log.e(Config.LOGTAG, "StoryManager: upload failed: " + message);
                        synchronized (stateLock) {
                            // Do NOT delete pendingFile — needed for retry
                            transitionToFailed("Upload failed: " + (message != null ? message : "unknown error"));
                        }
                    }
                });
    }

    /**
     * Must be called under stateLock for media stories (called from upload callback),
     * or with stateLock held for text stories (called from publishTextStory).
     */
    private void doPublish(final Runnable onComplete, final Runnable onFail) {
        com.google.common.util.concurrent.Futures.addCallback(
                doPublish(),
                new com.google.common.util.concurrent.FutureCallback<>() {
                    @Override public void onSuccess(Void result) { if (onComplete != null) onComplete.run(); }
                    @Override public void onFailure(Throwable t) { if (onFail != null) onFail.run(); }
                },
                com.google.common.util.concurrent.MoreExecutors.directExecutor());
    }

    private ListenableFuture<Void> doPublish() {
        // Build story and local item.
        //
        // Wire format: outgoing stories are emitted as Atom 1.0 <entry>
        // payloads (the same dialect monocles_chat and movim already
        // publish), so users on those clients can render our stories.
        // Salam-only extras (text-story background color, OMEMO ciphertext)
        // ride as urn:xmpp:pubsub-social-feed:stories:0 / OMEMO-namespaced
        // children inside the entry — standards-compliant readers ignore
        // them. Receive side continues to parse the legacy <story> shape
        // for back-compat with pre-update Salam clients.
        final StoryItem localItem;
        final String itemId = pendingItemId != null ? pendingItemId : UUID.randomUUID().toString();
        final Jid own = getAccount().getJid().asBareJid();
        final long timestampMs = System.currentTimeMillis();

        final AtomEntry publishEntry;

        switch (pendingType) {
            case StoryItem.TYPE_IMAGE:
                localItem = new StoryItem(itemId, own, timestampMs, StoryItem.TYPE_IMAGE, null, pendingUrl, null, pendingEncrypted);
                break;
            case StoryItem.TYPE_VIDEO:
                localItem = new StoryItem(itemId, own, timestampMs, StoryItem.TYPE_VIDEO, null, pendingUrl, null, pendingEncrypted);
                break;
            default:
                localItem = new StoryItem(itemId, own, timestampMs, StoryItem.TYPE_TEXT, pendingBody, null, pendingBgColor, pendingEncrypted);
                break;
        }
        localItem.setAudienceMode(pendingAudienceMode);
        localItem.setViewOnce(pendingViewOnce);
        // Carry the gallery path so the viewer can render this story from
        // disk without re-downloading from the upload URL. Persist it too so
        // it survives app restart + the inevitable server-side fetch reseed.
        if (pendingFile != null) {
            final String path = pendingFile.getAbsolutePath();
            localItem.setLocalFile(path);
            rememberLocalFile(itemId, path);
        }

        if (pendingEncrypted) {
            try {
                final Element omemoElement = encryptStoryPayload();
                if (omemoElement == null) {
                    transitionToFailed("No cached OMEMO sessions available for encryption");
                    return rejectedFuture("No cached OMEMO sessions available");
                }
                publishEntry = AtomEntry.encrypted(itemId, own, timestampMs, omemoElement);
                // Persist plaintext so this device can view its own story after restart
                persistDecryptedStory(itemId, localItem);
            } catch (final Exception e) {
                Log.e(Config.LOGTAG, "StoryManager: failed to encrypt story", e);
                transitionToFailed("Encryption failed: " + e.getMessage());
                return rejectedFuture("Encryption failed");
            }
        } else {
            switch (pendingType) {
                case StoryItem.TYPE_IMAGE:
                    publishEntry = AtomEntry.media(itemId, own, timestampMs, pendingUrl, "image/jpeg");
                    break;
                case StoryItem.TYPE_VIDEO:
                    publishEntry = AtomEntry.media(itemId, own, timestampMs, pendingUrl, "video/mp4");
                    break;
                default:
                    publishEntry = AtomEntry.text(itemId, own, timestampMs, pendingBody, pendingBgColor);
                    break;
            }
        }
        localItem.setViewed(true);
        // Remove existing pending item with same ID before adding the published version
        final ContactStories ownStories = getOrCreateContactStories(own);
        ownStories.removeStory(itemId);
        ownStories.addStory(localItem);
        pendingItemId = itemId;
        publishState = PublishState.PUBLISHING;

        // Schedule cancellable timeout
        try {
            timeoutFuture = service.internalPingExecutor.schedule(() -> {
                synchronized (stateLock) {
                    if (publishState == PublishState.PUBLISHING) {
                        removePendingFromCache();
                        transitionToFailed("Publishing timed out after 30s. The server may not support PEP/PubSub, or the connection was interrupted.");
                    }
                }
            }, 30, TimeUnit.SECONDS);
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "StoryManager: failed to schedule timeout", e);
        }

        service.updateConversationUi();

        // Explicit-node overload required: the AtomEntry payload's namespace
        // is http://www.w3.org/2005/Atom, but stories live on the
        // urn:xmpp:pubsub-social-feed:stories:0 PubSub node.
        //
        // Publish WITHOUT a publish-options precondition (monocles-style): the
        // node config is pinned once at creation (or by the server's
        // force_node_config) and never re-asserted per publish, so a fresh
        // node whose server-default config differs from NodeConfiguration.STORY
        // (e.g. max_items) can no longer fail with precondition-not-met/conflict.
        final ListenableFuture<Void> future =
                getManager(PepManager.class)
                        .publishWithoutOptions(
                                publishEntry, itemId, Namespace.STORIES, NodeConfiguration.STORY);

        Futures.addCallback(future, new FutureCallback<>() {
            @Override
            public void onSuccess(Void result) {
                synchronized (stateLock) {
                    cancelTimeout();
                    publishState = PublishState.IDLE;
                    // pendingFile already lives in the gallery (copyToAppStorage
                    // wrote it directly); cleanupPendingFile just nulls our
                    // reference, leaving the file in place for the user.
                    cleanupPendingFile();
                    clearPendingData();
                }
                service.updateConversationUi();
            }

            @Override
            public void onFailure(Throwable t) {
                synchronized (stateLock) {
                    cancelTimeout();
                    removePendingFromCache();
                    final String reason = t != null
                            ? t.getClass().getSimpleName() + ": " + t.getMessage()
                            : "Unknown error";
                    transitionToFailed(reason);
                }
            }
        }, MoreExecutors.directExecutor());

        return future;
    }

    // --- Retry ---

    public void retry() {
        synchronized (stateLock) {
            if (publishState != PublishState.FAILED) return;
            if (pendingType == null) {
                clearFailedInternal();
                return;
            }
            if (!getAccount().isOnlineAndConnected()) {
                failedReason = "Account is not connected";
                service.updateConversationUi();
                return;
            }

            if (StoryItem.TYPE_TEXT.equals(pendingType)) {
                if (pendingBody == null) {
                    clearFailedInternal();
                    return;
                }
                // Re-publish text directly
                doPublish();
            } else {
                // Media story
                if (pendingUrl != null) {
                    // Already uploaded, just re-publish
                    doPublish();
                } else if (pendingFile != null && pendingFile.exists()) {
                    // Need to re-upload
                    publishState = PublishState.UPLOADING;
                    failedReason = null;
                    service.updateConversationUi();
                    startUpload();
                } else {
                    // No file and no URL — cannot retry
                    failedReason = "Original file no longer available";
                    service.updateConversationUi();
                }
            }
        }
    }

    public void retryIfFailed() {
        synchronized (stateLock) {
            if (publishState == PublishState.FAILED && pendingType != null) {
                retry();
            }
        }
    }

    // --- Clear/discard ---

    public void clearFailed() {
        synchronized (stateLock) {
            clearFailedInternal();
        }
    }

    private void clearFailedInternal() {
        publishState = PublishState.IDLE;
        failedReason = null;
        cleanupPendingFile();
        clearPendingData();
        service.updateConversationUi();
    }

    // --- Helpers ---

    private boolean isSendingInternal() {
        return publishState == PublishState.COPYING_FILE
                || publishState == PublishState.UPLOADING
                || publishState == PublishState.PUBLISHING;
    }

    private void transitionToFailed(final String reason) {
        publishState = PublishState.FAILED;
        failedReason = reason;
        Log.w(Config.LOGTAG, "StoryManager: failed — " + reason);
        service.updateConversationUi();
    }

    private void cancelTimeout() {
        if (timeoutFuture != null) {
            timeoutFuture.cancel(false);
            timeoutFuture = null;
        }
    }

    private void removePendingFromCache() {
        if (pendingItemId != null) {
            final Jid own = getAccount().getJid().asBareJid();
            final ContactStories cs = storyCache.get(own);
            if (cs != null) {
                cs.removeStory(pendingItemId);
            }
            pendingItemId = null;
        }
    }

    private void cleanupPendingFile() {
        // The "pending file" used to live in cache and was deleted after
        // upload. It now lives in the user's gallery (see copyToAppStorage),
        // so we just drop the reference — the file stays for the user.
        pendingFile = null;
    }

    private void rememberLocalFile(final String itemId, final String absolutePath) {
        if (itemId == null || absolutePath == null) return;
        localFilePrefs.edit().putString(itemId, absolutePath).apply();
    }

    private String recallLocalFile(final String itemId) {
        if (itemId == null) return null;
        return localFilePrefs.getString(itemId, null);
    }

    private void forgetLocalFile(final String itemId) {
        if (itemId == null) return;
        localFilePrefs.edit().remove(itemId).apply();
    }

    private void clearPendingData() {
        pendingType = null;
        pendingBody = null;
        pendingBgColor = null;
        pendingUrl = null;
        pendingItemId = null;
        pendingEncrypted = false;
    }

    private File copyToAppStorage(final Uri sourceUri, final String type) throws Exception {
        return copyToAppStorage(sourceUri, type, null);
    }

    private File copyToAppStorage(final Uri sourceUri, final String type, final String qualityModeOverride)
            throws Exception {
        // Write directly into the user's gallery (Pictures/Movies/<own-jid>/
        // <ts>_story.{ext}) so the file shows up in the gallery the moment
        // they press send, regardless of whether the upload succeeds, fails,
        // or queues offline. The same file is also the upload source — we
        // never duplicate it, and we never delete it from this path.
        final boolean isVideo = StoryItem.TYPE_VIDEO.equals(type);
        final String ext = isVideo ? "mp4" : "jpg";
        final String mime = isVideo ? "video/mp4" : "image/jpeg";
        final String timestamp =
                new java.text.SimpleDateFormat("yyMMdd_HHmmssSSS", java.util.Locale.US)
                        .format(new java.util.Date());
        final String filename = String.format("%s_story.%s", timestamp, ext);
        final String ownJid = getAccount().getJid().asBareJid().toString();
        // Stories aren't per-contact, so contactJid is null — base lands at
        // <media>/Salam/<accountJid>/<filename>. We then nest under a
        // "Stories" subdir so the gallery copy is grouped separately from
        // per-contact attachments.
        final File base = service.getFileBackend()
                .getStorageLocation(filename, mime, ownJid, null);
        final File dest = new File(new File(base.getParentFile(), "Stories"), filename);
        //noinspection ResultOfMethodCallIgnored
        if (dest.getParentFile() != null) dest.getParentFile().mkdirs();

        // For images, the editor passes back the user's HD/Standard/Original
        // pick via an intent extra. Apply the matching compression so the
        // gallery copy is what actually got sent.
        boolean wrote = false;
        if (StoryItem.TYPE_IMAGE.equals(type) && qualityModeOverride != null
                && !"original".equalsIgnoreCase(qualityModeOverride)) {
            final boolean hd = "hd".equalsIgnoreCase(qualityModeOverride);
            final int rawMax = service.getFileBackend().getImageMaxEdge(sourceUri);
            final boolean useHd = hd && rawMax > eu.siacs.conversations.Config.IMAGE_HD_SIZE;
            final int maxSize = useHd
                    ? eu.siacs.conversations.Config.IMAGE_HD_SIZE
                    : eu.siacs.conversations.Config.IMAGE_STANDARD_SIZE;
            final int quality = useHd
                    ? eu.siacs.conversations.Config.IMAGE_HD_QUALITY
                    : eu.siacs.conversations.Config.IMAGE_STANDARD_QUALITY;
            try {
                service.getFileBackend()
                        .copyImageToPrivateStorage(dest, sourceUri, maxSize, quality);
                wrote = true;
            } catch (final Exception e) {
                Log.w(Config.LOGTAG, "StoryManager: HD/Standard re-encode failed, copying raw", e);
                if (dest.exists()) dest.delete();
            }
        }
        // Stories ALWAYS ship without metadata, regardless of the user's
        // "Always remove metadata" / compression settings. A video that wasn't
        // already processed by the in-app editor (i.e. not a cache file) is
        // passthrough-remuxed here so its location/camera atoms are stripped —
        // no re-encode, no quality loss. Editor output is already scrubbed.
        if (!wrote && isVideo) {
            final boolean fromEditorCache =
                    "file".equals(sourceUri.getScheme())
                            && sourceUri.getPath() != null
                            && sourceUri.getPath()
                                    .contains(service.getCacheDir().getAbsolutePath());
            if (!fromEditorCache && remuxStripVideoMetadata(sourceUri, dest)) {
                wrote = true;
            }
        }
        if (!wrote) {
            try (final InputStream in = context.getContentResolver().openInputStream(sourceUri);
                 final FileOutputStream out = new FileOutputStream(dest)) {
                if (in == null) throw new IllegalStateException("Cannot open input stream for " + sourceUri);
                final byte[] buffer = new byte[8192];
                int len;
                while ((len = in.read(buffer)) != -1) {
                    out.write(buffer, 0, len);
                }
            }
        }
        // Images: strip EXIF (GPS/camera) unconditionally for stories. Idempotent
        // for the HD/Standard branch (re-encode already dropped it); the fix is
        // for the Original / raw-copy branch. Safe no-op for non-EXIF formats.
        if (!isVideo) {
            FileBackend.stripPrivateExif(dest);
        }
        // Make the gallery pick it up immediately.
        service.getFileBackend().updateMediaScanner(dest);
        return dest;
    }

    /**
     * Passthrough-remux {@code sourceUri} into {@code dest}: copies the audio /
     * video streams verbatim into a fresh MP4 container (no re-encode, so no
     * quality loss) which drops the source's location / camera metadata atoms.
     * Runs synchronously on the caller's (background) thread. Returns true on
     * success; on any failure the caller falls back to a raw byte copy.
     */
    private boolean remuxStripVideoMetadata(final Uri sourceUri, final File dest) {
        try {
            final java.util.concurrent.Future<Void> future =
                    com.otaliastudios.transcoder.Transcoder.into(dest.getAbsolutePath())
                            .addDataSource(context, sourceUri)
                            .setVideoTrackStrategy(
                                    new com.otaliastudios.transcoder.strategy
                                            .PassThroughTrackStrategy())
                            .setAudioTrackStrategy(
                                    new com.otaliastudios.transcoder.strategy
                                            .PassThroughTrackStrategy())
                            .setListener(new com.otaliastudios.transcoder.TranscoderListener() {
                                @Override public void onTranscodeProgress(double progress) {}
                                @Override public void onTranscodeCompleted(int successCode) {}
                                @Override public void onTranscodeCanceled() {}
                                @Override public void onTranscodeFailed(final Throwable e) {}
                            })
                            .transcode();
            future.get(5, java.util.concurrent.TimeUnit.MINUTES);
            return dest.exists() && dest.length() > 0;
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "StoryManager: metadata-strip remux failed; will raw-copy", e);
            if (dest.exists() && dest.length() == 0) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
            return false;
        }
    }

    private static ListenableFuture<Void> rejectedFuture(final String message) {
        final SettableFuture<Void> future = SettableFuture.create();
        future.setException(new IllegalStateException(message));
        return future;
    }

    public void retractStory(final String itemId) {
        getManager(PepManager.class).retract(itemId, Namespace.STORIES);
        deleteVideoCacheFile(itemId);
        removeDecryptedStory(itemId);
        // The gallery file itself stays — only drop our id→path mapping.
        forgetLocalFile(itemId);
        final Jid own = getAccount().getJid().asBareJid();
        final ContactStories ownStories = storyCache.get(own);
        if (ownStories != null) {
            ownStories.removeStory(itemId);
        }
        service.updateConversationUi();
    }

    /**
     * Remove a queued (not-yet-uploaded) story without touching the network.
     * Returns true on success; false if the item isn't queued or has already
     * begun uploading/publishing — caller should fall back to retract once
     * the publish completes.
     */
    public boolean cancelPendingStory(final String itemId) {
        if (itemId == null) return false;
        PendingStory target = null;
        for (final PendingStory ps : storyQueue) {
            if (itemId.equals(ps.id)) { target = ps; break; }
        }
        if (target == null) return false;
        if (!"QUEUED".equals(target.status)) return false;
        // Drop from queue. We deliberately leave target.filePath in place —
        // it now points at the user's gallery copy and must survive even
        // when the story itself is cancelled.
        storyQueue.remove(target);
        saveQueue();
        forgetLocalFile(itemId);
        // Drop the timeline StoryItem.
        final Jid own = getAccount().getJid().asBareJid();
        final ContactStories ownStories = storyCache.get(own);
        if (ownStories != null) {
            ownStories.removeStory(itemId);
        }
        service.updateConversationUi();
        service.relayStoryUpdateToCompanion();
        return true;
    }

    public void fetchStories(final Jid contact) {
        final ListenableFuture<Items> future =
                getManager(PubSubManager.class)
                        .fetchRawItems(contact, Namespace.STORIES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Items result) {
                        processItems(contact, result);
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        Log.d(Config.LOGTAG, "Failed to fetch stories from " + contact + ": " + t.getMessage());
                    }
                },
                MoreExecutors.directExecutor());
    }

    // Wall-clock stamp of the last FULL roster sweep (any variant). Lets the
    // companion paths skip a redundant re-sweep: every companion reconnect and
    // every stories fetch against an empty cache used to re-issue one PEP IQ
    // pair per roster contact over the metered XMPP link, even seconds apart.
    // Stamped at sweep START — an in-flight sweep counts as fresh because its
    // results trickle in as storyUpdate pushes anyway. Explicit user refresh
    // (StoriesFragment pull-to-refresh) deliberately ignores this.
    private volatile long lastFullSweepAt = 0;

    public long getLastFullSweepAt() {
        return lastFullSweepAt;
    }

    public void fetchAllContactStories() {
        lastFullSweepAt = System.currentTimeMillis();
        final Account account = getAccount();
        for (final Contact contact : account.getRoster().getContacts()) {
            if (contact.showInRoster()) {
                fetchStories(contact.getAddress().asBareJid());
            }
        }
        fetchStories(account.getJid().asBareJid());
    }

    public void fetchStoriesForConversations(final List<Conversation> conversations) {
        final Set<Jid> jids = new HashSet<>();
        jids.add(getAccount().getJid().asBareJid());
        for (final Conversation c : conversations) {
            if (c.getMode() == Conversational.MODE_SINGLE) {
                jids.add(c.getAddress().asBareJid());
            }
        }
        for (final Jid jid : jids) {
            fetchStories(jid);
        }
    }

    /**
     * Fetch stories from all contacts and return a future that completes when done.
     */
    public ListenableFuture<Void> fetchAllContactStoriesAsync() {
        lastFullSweepAt = System.currentTimeMillis();
        final List<Jid> contacts = new ArrayList<>();
        for (final Contact contact : getAccount().getRoster().getContacts()) {
            if (contact.showInRoster()) {
                contacts.add(contact.getAddress().asBareJid());
            }
        }
        contacts.add(getAccount().getJid().asBareJid());
        final List<ListenableFuture<Items>> futures = new ArrayList<>();
        for (final Jid jid : contacts) {
            futures.add(getManager(PubSubManager.class)
                    .fetchRawItems(jid, Namespace.STORIES));
        }
        // Process each result as it arrives
        for (int i = 0; i < contacts.size(); i++) {
            final Jid jid = contacts.get(i);
            Futures.addCallback(futures.get(i), new FutureCallback<>() {
                @Override public void onSuccess(final Items result) {
                    processItems(jid, result);
                }
                @Override public void onFailure(final Throwable t) {}
            }, MoreExecutors.directExecutor());
        }
        return Futures.whenAllComplete(futures).call(() -> null, MoreExecutors.directExecutor());
    }

    public void fetchAllContactStoriesBatched() {
        lastFullSweepAt = System.currentTimeMillis();
        service.internalPingExecutor.execute(() -> {
            final List<Jid> contacts = new ArrayList<>();
            for (final Contact contact : getAccount().getRoster().getContacts()) {
                if (contact.showInRoster()) {
                    contacts.add(contact.getAddress().asBareJid());
                }
            }
            contacts.add(getAccount().getJid().asBareJid());

            final int BATCH_SIZE = 5;
            for (int i = 0; i < contacts.size(); i += BATCH_SIZE) {
                final int start = i;
                final int end = Math.min(i + BATCH_SIZE, contacts.size());
                final long delayMs = (long) (i / BATCH_SIZE) * 1500L;
                if (delayMs == 0) {
                    for (int j = start; j < end; j++) {
                        fetchStories(contacts.get(j));
                    }
                } else {
                    service.internalPingExecutor.schedule(() -> {
                        for (int j = start; j < end; j++) {
                            fetchStories(contacts.get(j));
                        }
                    }, delayMs, TimeUnit.MILLISECONDS);
                }
            }
        });
    }

    public void handleItems(final Jid from, final Items items) {
        final ContactStories contactStories = getOrCreateContactStories(from.asBareJid());
        for (final var retraction : items.getRetractions()) {
            contactStories.removeStory(retraction.getId());
            removeDecryptedStory(retraction.getId());
        }
        // Parse the Atom <entry> shape — interop wire format shared with
        // monocles_chat and movim, and our own outgoing format.
        final var atomItems = items.getItemMap(AtomEntry.class);
        for (final var entry : atomItems.entrySet()) {
            final String itemId = entry.getKey();
            // Already used our single view of this view-once story → never
            // re-add it (keeps it gone after a refetch, on every device).
            if (viewOnceLedger.isConsumed(itemId)) {
                contactStories.removeStory(itemId);
                continue;
            }
            final StoryItem storyItem = buildStoryItemFromAtomEntry(
                    itemId, from.asBareJid(), entry.getValue());
            if (storyItem == null) continue;
            if (viewedItemIds.contains(itemId)) {
                storyItem.setViewed(true);
            }
            // Carry forward the local gallery path before swapping in the
            // server's view of the item — without this, every PubSub refresh
            // would erase our knowledge of where the file lives on disk and
            // the viewer would fall back to the (potentially offline) URL.
            String preservedLocalFile = null;
            for (final StoryItem existing : contactStories.getStories()) {
                if (itemId.equals(existing.getItemId())) {
                    preservedLocalFile = existing.getLocalFile();
                    break;
                }
            }
            if (preservedLocalFile == null) {
                preservedLocalFile = recallLocalFile(itemId);
            }
            if (preservedLocalFile != null) {
                storyItem.setLocalFile(preservedLocalFile);
            }
            contactStories.removeStory(itemId);
            if (!storyItem.isExpired()) {
                contactStories.addStory(storyItem);
            }
        }
        service.updateConversationUi();
        service.relayStoryUpdateToCompanion();

        // Prefetch media for newly added stories
        prefetchStoryMedia(contactStories);
    }

    public void handleDelete(final Jid from) {
        removeAllDecryptedStories(storyCache.get(from.asBareJid()));
        deleteAllVideoCacheFiles(storyCache.get(from.asBareJid()));
        storyCache.remove(from.asBareJid());
        service.updateConversationUi();
        service.relayStoryUpdateToCompanion();
    }

    public void handlePurge(final Jid from) {
        final ContactStories cs = storyCache.get(from.asBareJid());
        if (cs != null) {
            removeAllDecryptedStories(cs);
            deleteAllVideoCacheFiles(cs);
            storyCache.remove(from.asBareJid());
        }
        service.updateConversationUi();
        service.relayStoryUpdateToCompanion();
    }

    public boolean hasStoryItem(final String itemId) {
        for (final ContactStories cs : storyCache.values()) {
            for (final StoryItem item : cs.getStories()) {
                if (itemId.equals(item.getItemId())) return true;
            }
        }
        return false;
    }

    public boolean hasActiveStories(final Jid contact) {
        final ContactStories cs = storyCache.get(contact.asBareJid());
        return cs != null && cs.hasActiveStories();
    }

    public boolean hasUnviewedStories(final Jid contact) {
        final ContactStories cs = storyCache.get(contact.asBareJid());
        return cs != null && cs.hasUnviewed();
    }

    public boolean hasUnviewedViewOnceStories(final Jid contact) {
        final ContactStories cs = storyCache.get(contact.asBareJid());
        return cs != null && cs.hasUnviewedViewOnce();
    }

    /** Strip any view-once stories this JID has already consumed (per the
     *  STORY_VIEWS ledger) so they vanish from the tray on every device. */
    private void purgeConsumedFrom(final ContactStories cs) {
        if (viewOnceLedger.isEmpty()) return;
        final List<String> toRemove = new ArrayList<>();
        for (final StoryItem item : cs.getStories()) {
            if (viewOnceLedger.isConsumed(item.getItemId())) {
                toRemove.add(item.getItemId());
            }
        }
        for (final String id : toRemove) {
            cs.removeStory(id);
        }
    }

    public List<ContactStories> getContactStories() {
        final List<ContactStories> result = new ArrayList<>();
        for (final ContactStories cs : storyCache.values()) {
            cs.removeExpired();
            purgeConsumedFrom(cs);
            if (cs.hasActiveStories()) {
                result.add(cs);
            }
        }
        Collections.sort(result, (a, b) -> {
            if (a.hasUnviewed() != b.hasUnviewed()) {
                return a.hasUnviewed() ? -1 : 1;
            }
            return Long.compare(b.getLatestTimestamp(), a.getLatestTimestamp());
        });
        return result;
    }

    public ContactStories getStoriesFor(final Jid contact) {
        return storyCache.get(contact.asBareJid());
    }

    public void markViewed(final String itemId) {
        markViewedInternal(itemId);
        service.relayStoryUpdateToCompanion();
    }

    public void markViewedQuietly(final String itemId) {
        markViewedInternal(itemId);
    }

    private void markViewedInternal(final String itemId) {
        viewedItemIds.add(itemId);
        persistViewedIds();
        synchronized (activeInstances) {
            for (final StoryManager manager : activeInstances) {
                manager.viewedItemIds.add(itemId);
                StoryItem found = null;
                for (final ContactStories cs : manager.storyCache.values()) {
                    for (final StoryItem item : cs.getStories()) {
                        if (item.getItemId().equals(itemId)) {
                            item.setViewed(true);
                            found = item;
                            break;
                        }
                    }
                    if (found != null) break;
                }
                // A view-once story from a contact: burn the single view for
                // this JID (publish a consume-record so all the user's devices
                // drop it). Own stories are never consumed.
                if (found != null && found.isViewOnce()) {
                    final Jid own = manager.getAccount() != null
                            ? manager.getAccount().getJid().asBareJid() : null;
                    final boolean isOwn = own != null && found.getAuthor() != null
                            && own.equals(found.getAuthor().asBareJid());
                    if (!isOwn) {
                        manager.consumeViewOnce(found);
                    }
                }
            }
        }
        service.updateConversationUi();
    }

    /** Record that this JID has used its single view of a view-once story, and
     *  publish that to the owner-private STORY_VIEWS node so the user's other
     *  devices drop it from their trays too. */
    private void consumeViewOnce(final StoryItem item) {
        viewOnceLedger.consume(item.getItemId(), item.getAuthor());
    }

    /** On (re)connect: flush anything consumed while offline, then re-read the
     *  STORY_VIEWS ledger (cross-device truth + reinstall recovery). */
    public void onConnected() {
        viewOnceLedger.onConnected();
    }

    /** Apply a STORY_VIEWS items snapshot/event (PubSub dispatch). The ledger's
     *  on-change callback refreshes the tray + companion so a story consumed on
     *  another device disappears here too. */
    public void handleStoryViewsItems(final Items items) {
        viewOnceLedger.handleItems(items);
    }

    public boolean isContactHidden(final Jid contact) {
        if (contact == null) return false;
        return hiddenContactJids.contains(contact.asBareJid().toString());
    }

    public void hideContact(final Jid contact) {
        setHiddenInternal(contact, true);
        service.relayStoryUpdateToCompanion();
    }

    public void unhideContact(final Jid contact) {
        setHiddenInternal(contact, false);
        service.relayStoryUpdateToCompanion();
    }

    private void setHiddenInternal(final Jid contact, final boolean hidden) {
        if (contact == null) return;
        final String bare = contact.asBareJid().toString();
        if (hidden) {
            hiddenContactJids.add(bare);
        } else {
            hiddenContactJids.remove(bare);
        }
        persistHiddenJids();
        synchronized (activeInstances) {
            for (final StoryManager manager : activeInstances) {
                if (hidden) {
                    manager.hiddenContactJids.add(bare);
                } else {
                    manager.hiddenContactJids.remove(bare);
                }
            }
        }
        service.updateConversationUi();
    }

    public void cleanupExpired() {
        final Set<String> activeIds = new HashSet<>();
        for (final ContactStories cs : storyCache.values()) {
            for (final StoryItem item : cs.getStories()) {
                if (!item.isExpired()) {
                    activeIds.add(item.getItemId());
                } else if (item.isVideoStory()) {
                    deleteVideoCacheFile(item.getItemId());
                }
            }
            cs.removeExpired();
        }
        final Jid own = getAccount().getJid().asBareJid();
        final ContactStories ownStories = storyCache.get(own);
        if (ownStories != null) {
            for (final StoryItem item : ownStories.getStories()) {
                if (item.isExpired()) {
                    getManager(PepManager.class).retract(item.getItemId(), Namespace.STORIES);
                    removeDecryptedStory(item.getItemId());
                }
            }
            ownStories.removeExpired();
        }
        viewedItemIds.retainAll(activeIds);
        persistViewedIds();
        // Prune decrypted story cache to only keep active stories
        final var allKeys = decryptedStoryPrefs.getAll().keySet();
        final var editor = decryptedStoryPrefs.edit();
        for (final String key : allKeys) {
            if (!activeIds.contains(key)) {
                editor.remove(key);
            }
        }
        editor.apply();
    }

    private void processItems(final Jid contact, final Items items) {
        // Snapshot any existing local-file mappings before we wipe the cache —
        // a fresh fetch from the server doesn't know about gallery paths we
        // wrote at press-send time, but they're still valid.
        final java.util.Map<String, String> preservedLocalFiles = new java.util.HashMap<>();
        final ContactStories previous = storyCache.get(contact);
        if (previous != null) {
            for (final StoryItem existing : previous.getStories()) {
                if (existing.getLocalFile() != null) {
                    preservedLocalFiles.put(existing.getItemId(), existing.getLocalFile());
                }
            }
        }
        final ContactStories contactStories = new ContactStories(contact);
        storyCache.put(contact, contactStories);
        // Atom <entry> — single supported wire format (shared with
        // monocles_chat and movim).
        final var atomItems = items.getItemMap(AtomEntry.class);
        for (final var entry : atomItems.entrySet()) {
            final String itemId = entry.getKey();
            final StoryItem storyItem = buildStoryItemFromAtomEntry(itemId, contact, entry.getValue());
            if (storyItem == null) continue;
            if (viewedItemIds.contains(itemId)) {
                storyItem.setViewed(true);
            }
            String preserved = preservedLocalFiles.get(itemId);
            if (preserved == null) preserved = recallLocalFile(itemId);
            if (preserved != null) {
                storyItem.setLocalFile(preserved);
            }
            contactStories.removeStory(itemId);
            if (!storyItem.isExpired()) {
                contactStories.addStory(storyItem);
            }
        }
        service.updateConversationUi();
        service.relayStoryUpdateToCompanion();
    }

    /** Build the OMEMO ciphertext element for the currently pending* story
     *  payload. Returns null when no cached OMEMO sessions are available
     *  for the chosen audience. The caller wraps it in the outgoing
     *  envelope (currently {@link AtomEntry#encrypted}). */
    private Element encryptStoryPayload() {
        final AxolotlService axolotlService = connection.getAxolotlService();
        if (axolotlService == null) return null;

        final JSONObject json = new JSONObject();
        try {
            json.put("type", pendingType);
            if (StoryItem.TYPE_TEXT.equals(pendingType)) {
                json.put("body", pendingBody);
                if (pendingBgColor != null) {
                    json.put("bgColor", pendingBgColor);
                }
            } else {
                json.put("url", pendingUrl);
            }
            if (pendingAudienceMode != null) {
                json.put("audienceMode", pendingAudienceMode);
            }
            if (pendingViewOnce) {
                json.put("viewOnce", true);
            }
        } catch (final JSONException e) {
            Log.e(Config.LOGTAG, "StoryManager: failed to build JSON payload", e);
            return null;
        }

        try {
            final String audMode = pendingAudienceMode;
            final Set<String> audJids = pendingAudienceJids;
            // Feature Guard: ONLY a one-time-view story filters by per-device
            // capability (dropping a copy to a device that can't enforce
            // single-view is the whole point). A regular story has no guarded
            // features — it encrypts to ALL of the recipient's devices, so a
            // newly-added device is never silently excluded. (Non-story-aware
            // devices simply ignore the PEP node; no harm in encrypting to them.)
            final Set<String> guardedFeatures = new HashSet<>();
            if (pendingViewOnce) {
                guardedFeatures.add(
                        eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.FEATURE_OMEMO_STORY);
                guardedFeatures.add(
                        eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager
                                .FEATURE_VIEW_ONCE_STORY);
            }
            final XmppAxolotlMessage axolotlMessage = axolotlService.encryptForStoryAudience(
                    json.toString(), audMode != null ? audMode : "all", audJids, guardedFeatures);
            if (axolotlMessage == null) return null;
            return axolotlMessage.toElement();
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "StoryManager: OMEMO encrypt failed", e);
            return null;
        }
    }

    private StoryItem decryptStoryElement(
            final String itemId, final Jid contact, final long timestamp, final Element encryptedElement) {
        // Check if we already have a cached decryption for this story
        final StoryItem cached = loadDecryptedStory(itemId, contact, timestamp);
        if (cached != null) {
            return cached;
        }

        final AxolotlService axolotlService = connection.getAxolotlService();
        if (axolotlService == null) {
            return null;
        }

        if (encryptedElement == null) {
            return null;
        }

        try {
            final XmppAxolotlMessage axolotlMessage =
                    XmppAxolotlMessage.fromElement(encryptedElement, contact);
            final XmppAxolotlMessage.XmppAxolotlPlaintextMessage plaintext =
                    axolotlService.processReceivingPayloadMessage(axolotlMessage, false);
            if (plaintext == null) {
                return null;
            }

            final JSONObject json = new JSONObject(plaintext.getPlaintext());
            final String type = json.getString("type");
            final String body = json.optString("body", null);
            final String url = json.optString("url", null);
            final String bgColor = json.optString("bgColor", null);
            final String audMode = json.optString("audienceMode", null);
            final boolean viewOnce = json.optBoolean("viewOnce", false);
            final StoryItem item = new StoryItem(itemId, contact, timestamp, type, body, url, bgColor, true);
            item.setAudienceMode(audMode);
            item.setViewOnce(viewOnce);
            persistDecryptedStory(itemId, item);
            return item;
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "StoryManager: failed to decrypt story from " + contact, e);
            return null;
        }
    }

    /** Build a {@link StoryItem} from a freshly received Atom entry payload
     *  (interop wire format used by Salam/monocles_chat/movim). */
    private StoryItem buildStoryItemFromAtomEntry(
            final String itemId, final Jid contact, final AtomEntry entry) {
        final long timestamp = entry.getTimestampMs();
        if (timestamp == 0) return null;
        if (entry.isEncrypted()) {
            return decryptStoryElement(itemId, contact, timestamp, entry.getEncryptedElement());
        }
        final String enclosureUrl = entry.getEnclosureUrl();
        final String enclosureType = entry.getEnclosureType();
        final String type;
        final String body;
        final String url;
        if (enclosureUrl == null) {
            type = StoryItem.TYPE_TEXT;
            body = entry.getTitle();
            url = null;
        } else if (enclosureType != null && enclosureType.startsWith("video/")) {
            type = StoryItem.TYPE_VIDEO;
            body = null;
            url = enclosureUrl;
        } else {
            type = StoryItem.TYPE_IMAGE;
            body = null;
            url = enclosureUrl;
        }
        return new StoryItem(itemId, contact, timestamp, type, body, url, entry.getBackgroundColor());
    }

    private void persistDecryptedStory(final String itemId, final StoryItem item) {
        try {
            final JSONObject json = new JSONObject();
            json.put("type", item.getType());
            json.putOpt("body", item.getBody());
            json.putOpt("url", item.getUrl());
            json.putOpt("bgColor", item.getBgColor());
            json.putOpt("audienceMode", item.getAudienceMode());
            json.put("viewOnce", item.isViewOnce());
            json.put("timestamp", item.getTimestamp());
            decryptedStoryPrefs.edit().putString(itemId, json.toString()).apply();
        } catch (final JSONException e) {
            Log.w(Config.LOGTAG, "StoryManager: failed to persist decrypted story", e);
        }
    }

    private StoryItem loadDecryptedStory(final String itemId, final Jid contact, final long timestamp) {
        final String stored = decryptedStoryPrefs.getString(itemId, null);
        if (stored == null) return null;
        try {
            final JSONObject json = new JSONObject(stored);
            final StoryItem item = new StoryItem(itemId, contact, timestamp,
                    json.getString("type"),
                    json.optString("body", null),
                    json.optString("url", null),
                    json.optString("bgColor", null),
                    true);
            item.setAudienceMode(json.optString("audienceMode", null));
            item.setViewOnce(json.optBoolean("viewOnce", false));
            return item;
        } catch (final JSONException e) {
            Log.w(Config.LOGTAG, "StoryManager: failed to load decrypted story", e);
            return null;
        }
    }

    private void removeDecryptedStory(final String itemId) {
        decryptedStoryPrefs.edit().remove(itemId).apply();
    }

    private void removeAllDecryptedStories(final ContactStories cs) {
        if (cs == null) return;
        final var editor = decryptedStoryPrefs.edit();
        for (final StoryItem item : cs.getStories()) {
            editor.remove(item.getItemId());
        }
        editor.apply();
    }


    private ContactStories getOrCreateContactStories(final Jid contact) {
        return storyCache.computeIfAbsent(contact, k -> new ContactStories(contact));
    }

    private void prefetchStoryMedia(final ContactStories contactStories) {
        if (contactStories == null) return;
        final var appSettings = new eu.siacs.conversations.AppSettings(context);
        final var autoAcceptOpt = appSettings.getAutoAcceptFileSize();
        if (autoAcceptOpt.isEmpty()) return;
        if (!service.isDataSaverDisabled()) return;
        final long maxSize = autoAcceptOpt.get();

        for (final StoryItem item : contactStories.getActiveStories()) {
            if (item.isTextStory()) continue;
            final String url = item.getUrl();
            if (url == null || url.isEmpty()) continue;

            final String suffix;
            final String prefix;
            if (item.isVideoStory()) {
                prefix = "story_video_";
                suffix = ".mp4";
            } else {
                prefix = "story_img_";
                suffix = url.toLowerCase().contains(".gif") ? ".gif" : "";
            }
            final File cacheFile = new File(
                    context.getCacheDir(), prefix + item.getItemId().hashCode() + suffix);
            if (cacheFile.exists() && cacheFile.length() > 0) continue;

            PREFETCH_EXECUTOR.execute(() -> downloadToCache(url, cacheFile, maxSize));
        }
    }

    private void downloadToCache(final String url, final File cacheFile, final long maxSize) {
        try {
            final var client = eu.siacs.conversations.http.HttpConnectionManager.okHttpClient(context);
            final var headReq = new okhttp3.Request.Builder().url(url)
                    .addHeader("Accept-Encoding", "identity").head().build();
            try (final var headResp = client.newCall(headReq).execute()) {
                final String cl = headResp.header("Content-Length");
                if (cl != null && Long.parseLong(cl) > maxSize) return;
            }
            final var getReq = new okhttp3.Request.Builder().url(url).build();
            try (final var resp = client.newCall(getReq).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    try (final var in = resp.body().byteStream();
                         final var out = new FileOutputStream(cacheFile)) {
                        final byte[] buffer = new byte[8192];
                        int len;
                        while ((len = in.read(buffer)) != -1) {
                            out.write(buffer, 0, len);
                        }
                    }
                }
            }
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "Failed to prefetch story media", e);
            cacheFile.delete();
        }
    }

    private void deleteVideoCacheFile(final String itemId) {
        final File cacheFile = new File(
                context.getCacheDir(), "story_video_" + itemId.hashCode() + ".mp4");
        if (cacheFile.exists()) {
            cacheFile.delete();
        }
    }

    private void deleteAllVideoCacheFiles(final ContactStories cs) {
        if (cs == null) return;
        for (final StoryItem item : cs.getStories()) {
            if (item.isVideoStory()) {
                deleteVideoCacheFile(item.getItemId());
            }
        }
    }
}
