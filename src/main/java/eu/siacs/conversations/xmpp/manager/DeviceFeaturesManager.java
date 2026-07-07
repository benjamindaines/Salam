package eu.siacs.conversations.xmpp.manager;

import android.content.Context;
import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.Ints;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import im.conversations.android.xmpp.NodeConfiguration;
import im.conversations.android.xmpp.model.features.DeviceFeatures;
import im.conversations.android.xmpp.model.pubsub.Items;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Feature Guard. Publishes this device's supported Salam features (per OMEMO
 * device, bound to its identity-key fingerprint + a freshness timestamp) to the
 * public {@code urn:salam:device:0} PEP node, and answers "does this
 * contact have a device that supports feature X?" so senders can gate/arm
 * guarded features and OMEMO-encrypt them only for supporting devices.
 *
 * <p>Best-effort by design: defends against the accidental false sense of
 * security (non-Salam clients, outdated Salam, dead devices), not a malicious
 * peer who advertises support and then ignores it.
 */
public class DeviceFeaturesManager extends AbstractManager {

    public static final String FEATURE_EPHEMERAL = "ephemeral";
    public static final String FEATURE_OMEMO_STORY = "omemo-story";
    public static final String FEATURE_VIEW_ONCE_STORY = "view-once-story";
    public static final String FEATURE_VIEW_ONCE_MEDIA = "view-once-media";

    /** What this build advertises. */
    private static final Set<String> SUPPORTED_FEATURES =
            ImmutableSet.of(
                    FEATURE_EPHEMERAL,
                    FEATURE_OMEMO_STORY,
                    FEATURE_VIEW_ONCE_STORY,
                    FEATURE_VIEW_ONCE_MEDIA);

    /** A row older than this is treated as a dead/abandoned device. */
    private static final long VALIDITY_MS = 14L * 24 * 60 * 60 * 1000;
    /** Re-fetch a contact's node at most this often on demand. */
    private static final long CACHE_TTL_MS = 60L * 60 * 1000;

    // contact bareJid -> (item-id/deviceId -> row)
    private final Map<Jid, Map<String, Row>> cache = new ConcurrentHashMap<>();
    private final Map<Jid, Long> fetchedAt = new ConcurrentHashMap<>();
    private final Set<Jid> inFlight = ConcurrentHashMap.newKeySet();
    // Prefetches requested while offline (e.g. chat opened mid-reconnect) —
    // flushed the moment we come online, so the guard becomes authoritative
    // without waiting for the chat to be re-opened.
    private final Set<Jid> pendingPrefetch = ConcurrentHashMap.newKeySet();
    // Force the node's access to open exactly once per session — publish-options
    // don't reliably set access on an auto-created node, leaving it unreadable to
    // other (especially cross-domain) users.
    private volatile boolean accessEnsured = false;

    private static final class Row {
        final String fingerprint;
        final String name;
        final Set<String> features;
        final long ts;

        Row(final String fingerprint, final String name, final Set<String> features, final long ts) {
            this.fingerprint = fingerprint;
            this.name = name;
            this.features = features;
            this.ts = ts;
        }

        boolean fresh() {
            return ts > 0 && (System.currentTimeMillis() - ts) <= VALIDITY_MS;
        }
    }

    public DeviceFeaturesManager(final Context context, final XmppConnection connection) {
        super(context, connection);
    }

    private AxolotlService axolotl() {
        final Account account = getAccount();
        return account == null ? null : account.getAxolotlService();
    }

    private boolean online() {
        final Account account = getAccount();
        return account != null && account.isOnlineAndConnected();
    }

    // --- publish own row + self-cleanup, on connect ---

    public void onConnected() {
        if (!online()) return;
        publishOwnRow();
        selfCleanup();
        // Flush prefetches that were requested while we were offline (chat
        // opened mid-reconnect) so the guard becomes authoritative right away.
        for (final Jid jid : new java.util.HashSet<>(pendingPrefetch)) {
            pendingPrefetch.remove(jid);
            prefetch(jid);
        }
    }

    private void runOnMain(final Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    /**
     * Run {@code onReady} (on the main thread) once we know {@code contact}'s
     * device-features — immediately if already known, otherwise after a fetch
     * completes. Lets the UI <em>wait</em> for the answer instead of optimistically
     * proceeding. Offline → can't fetch, queues and proceeds (best-effort).
     */
    public void ensureFetched(final Jid contact, final Runnable onReady) {
        if (contact == null) {
            runOnMain(onReady);
            return;
        }
        final Jid bare = contact.asBareJid();
        if (isKnown(bare)) {
            runOnMain(onReady);
            return;
        }
        if (!online()) {
            pendingPrefetch.add(bare);
            runOnMain(onReady);
            return;
        }
        final ListenableFuture<Items> future =
                getManager(PubSubManager.class).fetchRawItems(bare, Namespace.DEVICE_FEATURES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Items result) {
                        if (result != null) {
                            handleItems(bare, result);
                        } else {
                            fetchedAt.put(bare, System.currentTimeMillis());
                        }
                        runOnMain(onReady);
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        fetchedAt.put(bare, System.currentTimeMillis());
                        runOnMain(onReady);
                    }
                },
                MoreExecutors.directExecutor());
    }

    /** The name to publish for this device — ONLY the label the user explicitly
     *  set for their own OMEMO key (OmemoActivity's per-fingerprint names), or
     *  null. Publishing a name therefore means "the owner named this device", so
     *  receivers adopt and lock it; no name → receivers may label it themselves. */
    private String ownDeviceName(final String ownFingerprint) {
        try {
            final String custom =
                    context.getSharedPreferences("omemo_device_names", Context.MODE_PRIVATE)
                            .getString(ownFingerprint, null);
            if (custom != null && !custom.trim().isEmpty()) {
                return custom.trim();
            }
        } catch (final Exception ignored) {
        }
        return null;
    }

    private void publishOwnRow() {
        final AxolotlService axolotl = axolotl();
        if (axolotl == null) return;
        final int deviceId = axolotl.getOwnDeviceId();
        final String fingerprint = axolotl.getOwnFingerprint();
        if (deviceId == 0 || fingerprint == null) return;
        final DeviceFeatures payload =
                new DeviceFeatures(
                        fingerprint,
                        ownDeviceName(fingerprint),
                        System.currentTimeMillis(),
                        SUPPORTED_FEATURES);
        final ListenableFuture<Void> future =
                getManager(PepManager.class)
                        .publish(
                                payload,
                                String.valueOf(deviceId),
                                Namespace.DEVICE_FEATURES,
                                NodeConfiguration.DEVICE_FEATURES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Void result) {
                        ensureOpenAccess();
                    }

                    @Override
                    public void onFailure(final Throwable t) {}
                },
                MoreExecutors.directExecutor());
    }

    /** Owner-reconfigure our device-features node to access_model=open, once per
     *  session, so other users (including cross-domain) can read it. Runs after a
     *  successful publish (the node exists by then). Idempotent on the server. */
    private void ensureOpenAccess() {
        if (accessEnsured) return;
        accessEnsured = true;
        final ListenableFuture<Void> future =
                getManager(PepManager.class)
                        .reconfigure(Namespace.DEVICE_FEATURES, NodeConfiguration.DEVICE_FEATURES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Void result) {}

                    @Override
                    public void onFailure(final Throwable t) {
                        // Allow a retry on the next connect.
                        accessEnsured = false;
                    }
                },
                MoreExecutors.directExecutor());
    }

    /** Retract own items that are stale (>14d) or belong to a device id no
     *  longer in our OMEMO devicelist — the cleanup the user asked for. */
    private void selfCleanup() {
        final AxolotlService axolotl = axolotl();
        if (axolotl == null) return;
        // getOwnDeviceIds() deliberately EXCLUDES this device's own id (see
        // AxolotlService.registerDevices), so add it back — otherwise we'd judge
        // the row we just published as a dead device and retract it immediately.
        final Set<Integer> reported = axolotl.getOwnDeviceIds();
        final Set<Integer> ownDeviceIds =
                reported == null ? new java.util.HashSet<>() : new java.util.HashSet<>(reported);
        ownDeviceIds.add(axolotl.getOwnDeviceId());
        final ListenableFuture<Map<String, DeviceFeatures>> future =
                getManager(PepManager.class).fetchItems(DeviceFeatures.class);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Map<String, DeviceFeatures> result) {
                        if (result == null) return;
                        final long now = System.currentTimeMillis();
                        for (final Map.Entry<String, DeviceFeatures> e : result.entrySet()) {
                            final String itemId = e.getKey();
                            final Integer deviceId = Ints.tryParse(itemId);
                            final boolean stale = (now - e.getValue().getTimestamp()) > VALIDITY_MS;
                            final boolean dead =
                                    deviceId == null || !ownDeviceIds.contains(deviceId);
                            if (stale || dead) {
                                getManager(PepManager.class)
                                        .retract(itemId, Namespace.DEVICE_FEATURES);
                            }
                        }
                    }

                    @Override
                    public void onFailure(final Throwable t) {}
                },
                MoreExecutors.directExecutor());
    }

    // --- contact cache (PEP fetch + live updates) ---

    /** Live PubSub event / fetch result for a contact's (or our own) node. */
    public void handleItems(final Jid from, final Items items) {
        if (from == null || items == null) return;
        final Jid contact = from.asBareJid();
        final boolean isOwn =
                getAccount() != null && contact.equals(getAccount().getJid().asBareJid());
        final Map<String, Row> map = cache.computeIfAbsent(contact, k -> new ConcurrentHashMap<>());
        // Our own current device names itself locally and must stay renamable, so
        // its published name is never adopted/locked. Every other device — a
        // contact's, or one of our OWN other devices — gets its owner-published
        // name adopted as the local label, so Account details "Other devices"
        // shows names just like Contact details does.
        Integer ownCurrentDeviceId = null;
        if (isOwn) {
            final var account = getAccount();
            if (account != null && account.getAxolotlService() != null) {
                ownCurrentDeviceId = account.getAxolotlService().getOwnDeviceId();
            }
        }
        for (final Map.Entry<String, DeviceFeatures> e :
                items.getItemMap(DeviceFeatures.class).entrySet()) {
            final DeviceFeatures df = e.getValue();
            map.put(
                    e.getKey(),
                    new Row(
                            df.getFingerprint(),
                            df.getDeviceName(),
                            df.getFeatures(),
                            df.getTimestamp()));
            // Persist that this fingerprint is a Salam client so the details
            // screens can badge it immediately on open — independent of the
            // in-memory cache, which is empty after a restart and racy when a
            // chat-open prefetch is still in flight (the contact-details badge
            // bug). Survives restarts, exactly like the adopted device name.
            rememberSalamFingerprint(df.getFingerprint());
            final Integer rowDeviceId = Ints.tryParse(e.getKey());
            final boolean isOwnCurrentDevice =
                    ownCurrentDeviceId != null && ownCurrentDeviceId.equals(rowDeviceId);
            if (isOwnCurrentDevice) {
                // Our current device names itself locally; never adopt/lock it.
            } else if (isOwn) {
                // One of our OWN other devices: show its published name so
                // Account details lists it, but never lock it — the account
                // owner can rename any of their devices, which republishes the
                // row (see OmemoActivity.setDeviceName → publishOwnDeviceName).
                adoptLocalNameNoLock(df.getFingerprint(), df.getDeviceName());
            } else {
                // A contact's device: the peer published an (owner-set) name →
                // adopt it as the local label and record when, so it can't be
                // locally renamed while still fresh (see OmemoActivity).
                autoNameDevice(df.getFingerprint(), df.getDeviceName(), df.getTimestamp());
            }
        }
        for (final var retraction : items.getRetractions()) {
            map.remove(retraction.getId());
        }
        fetchedAt.put(contact, System.currentTimeMillis());
    }

    private static final String SALAM_FINGERPRINTS_PREF = "salam_device_fingerprints";

    /** Remember (persistently) that this OMEMO fingerprint belongs to a Salam
     *  client — i.e. it published a device-features row. Read by the details
     *  screens to badge the fingerprint. Persisted, like the adopted device
     *  name, so the badge survives restarts and isn't subject to the in-memory
     *  cache being cold/racy on the first open. Sticky by design: a fingerprint
     *  maps to one device's identity key and never becomes "not Salam". */
    private void rememberSalamFingerprint(final String fingerprint) {
        if (fingerprint == null || fingerprint.isEmpty()) return;
        try {
            final var prefs =
                    context.getSharedPreferences(SALAM_FINGERPRINTS_PREF, Context.MODE_PRIVATE);
            if (prefs.getBoolean(fingerprint, false)) return;
            prefs.edit().putBoolean(fingerprint, true).apply();
        } catch (final Exception ignored) {
        }
    }

    /** Store a peer's owner-published device-name as the local label for its
     *  OMEMO fingerprint (the {@code omemo_device_names} store OmemoActivity
     *  reads), and stamp {@code omemo_device_names_owner} with the publish time so
     *  the label is locked (un-renamable) while it's still fresh. */
    private void autoNameDevice(final String fingerprint, final String name, final long ts) {
        if (fingerprint == null || name == null || name.trim().isEmpty()) return;
        final String trimmed = name.trim();
        context.getSharedPreferences("omemo_device_names", Context.MODE_PRIVATE)
                .edit()
                .putString(fingerprint, trimmed)
                .apply();
        context.getSharedPreferences("omemo_device_names_owner", Context.MODE_PRIVATE)
                .edit()
                .putLong(fingerprint, ts)
                .apply();
    }

    /** Adopt a device-name as the local label WITHOUT the owner lock — used for
     *  our own other devices, which the account owner must remain free to rename.
     *  Also clears any stale owner-lock on that fingerprint. */
    private void adoptLocalNameNoLock(final String fingerprint, final String name) {
        if (fingerprint == null) return;
        final var names = context.getSharedPreferences("omemo_device_names", Context.MODE_PRIVATE);
        if (name == null || name.trim().isEmpty()) {
            names.edit().remove(fingerprint).apply();
        } else {
            names.edit().putString(fingerprint, name.trim()).apply();
        }
        context.getSharedPreferences("omemo_device_names_owner", Context.MODE_PRIVATE)
                .edit()
                .remove(fingerprint)
                .apply();
    }

    /** Push a device-name change for one of our own devices to PEP so contacts
     *  and our other devices fetch it. No-op when offline or when
     *  {@code fingerprint} isn't one of our own devices (safe to call for any
     *  rename, including a contact's).
     *
     *  <p>Policy: the <b>current</b> device may set its own name freely (it is the
     *  authority for it). For our <b>other</b> devices the owner may only
     *  <b>clear</b> the name remotely, never set a new one — renaming another
     *  device would just be overwritten when it next reconnects and re-announces
     *  itself, so a non-clear here is ignored. */
    public void publishOwnDeviceName(final String fingerprint, final String name) {
        final AxolotlService axolotl = axolotl();
        if (axolotl == null || fingerprint == null || !online()) return;
        // Current device: republish our own row (reads the just-saved local name).
        if (fingerprint.equals(axolotl.getOwnFingerprint())) {
            publishOwnRow();
            return;
        }
        final String trimmed = name == null ? null : name.trim();
        // Other own device → clears only. A non-empty name is not remotely applied.
        if (trimmed != null && !trimmed.isEmpty()) return;
        final var account = getAccount();
        if (account == null) return;
        final Map<String, Row> own = cache.get(account.getJid().asBareJid());
        if (own == null) return;
        for (final Map.Entry<String, Row> e : own.entrySet()) {
            final Row row = e.getValue();
            if (fingerprint.equals(row.fingerprint)) {
                final Integer deviceId = Ints.tryParse(e.getKey());
                if (deviceId == null) return;
                // Publish a name-less row (keep fingerprint + features) so the
                // device stays listed/functional but unnamed for everyone.
                final DeviceFeatures payload =
                        new DeviceFeatures(
                                row.fingerprint,
                                null,
                                System.currentTimeMillis(),
                                row.features);
                getManager(PepManager.class)
                        .publish(
                                payload,
                                String.valueOf(deviceId),
                                Namespace.DEVICE_FEATURES,
                                NodeConfiguration.DEVICE_FEATURES);
                return;
            }
        }
    }

    /** Re-publish this device's row (e.g. after the user renames it) so peers
     *  pick up the new device-name. No-op when offline. */
    public void republishOwnRow() {
        if (online()) {
            publishOwnRow();
        }
    }

    /** Ensure we have (reasonably fresh) data for a contact — call on chat open
     *  so arm-time checks are warm. Cheap no-op when already fetched recently. */
    public void prefetch(final Jid contact) {
        if (contact == null) return;
        final Jid bare = contact.asBareJid();
        if (!online()) {
            // Queue it; onConnected() flushes the moment we're online.
            pendingPrefetch.add(bare);
            return;
        }
        final Long at = fetchedAt.get(bare);
        if (at != null && (System.currentTimeMillis() - at) < CACHE_TTL_MS) return;
        if (!inFlight.add(bare)) return;
        final ListenableFuture<Items> future =
                getManager(PubSubManager.class).fetchRawItems(bare, Namespace.DEVICE_FEATURES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Items result) {
                        inFlight.remove(bare);
                        // Even an empty/absent node is "known" — that's how we
                        // tell a non-Salam contact (no support) from one we
                        // simply haven't fetched yet.
                        if (result != null) {
                            handleItems(bare, result);
                        } else {
                            fetchedAt.put(bare, System.currentTimeMillis());
                        }
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        inFlight.remove(bare);
                        // No node / error → treat as known-empty (non-Salam).
                        fetchedAt.put(bare, System.currentTimeMillis());
                    }
                },
                MoreExecutors.directExecutor());
    }

    /** Force-fetch {@code contact}'s device-features node — ignoring the cache
     *  TTL and the "already known" short-circuit — and run {@code onReady} on the
     *  main thread once it lands (so the details screens can pull fresh
     *  device-names every time they're opened). Works for our own JID too (adopts
     *  own device-names). Dedupes against an in-flight fetch. Offline → queues and
     *  refreshes from cache. */
    public void refreshNow(final Jid contact, final Runnable onReady) {
        if (contact == null) {
            runOnMain(onReady);
            return;
        }
        final Jid bare = contact.asBareJid();
        if (!online()) {
            pendingPrefetch.add(bare);
            runOnMain(onReady);
            return;
        }
        if (!inFlight.add(bare)) {
            // A fetch is already in flight; it will populate names. Just refresh.
            runOnMain(onReady);
            return;
        }
        final ListenableFuture<Items> future =
                getManager(PubSubManager.class).fetchRawItems(bare, Namespace.DEVICE_FEATURES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Items result) {
                        inFlight.remove(bare);
                        if (result != null) {
                            handleItems(bare, result);
                        } else {
                            fetchedAt.put(bare, System.currentTimeMillis());
                        }
                        runOnMain(onReady);
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        inFlight.remove(bare);
                        fetchedAt.put(bare, System.currentTimeMillis());
                        runOnMain(onReady);
                    }
                },
                MoreExecutors.directExecutor());
    }

    /** {@link #ensureFetched} for several contacts; {@code onReady} runs once
     *  all are known. */
    public void ensureAllFetched(
            final java.util.Collection<Jid> contacts, final Runnable onReady) {
        final java.util.List<Jid> pending = new java.util.ArrayList<>();
        if (contacts != null) {
            for (final Jid c : contacts) {
                if (c != null && !isKnown(c.asBareJid())) {
                    pending.add(c.asBareJid());
                }
            }
        }
        if (pending.isEmpty()) {
            runOnMain(onReady);
            return;
        }
        final java.util.concurrent.atomic.AtomicInteger remaining =
                new java.util.concurrent.atomic.AtomicInteger(pending.size());
        for (final Jid c : pending) {
            ensureFetched(
                    c,
                    () -> {
                        if (remaining.decrementAndGet() == 0) {
                            onReady.run();
                        }
                    });
        }
    }

    // --- lookups ---

    /** True once we have fetched this contact's node at least once (even if it
     *  was empty). Lets callers distinguish "known: no support" (block / skip)
     *  from "unknown: not fetched yet" (don't silently drop). */
    public boolean isKnown(final Jid contact) {
        return contact != null && fetchedAt.containsKey(contact.asBareJid());
    }

    /** True if we've fetched a device-features row for exactly this OMEMO
     *  identity-key fingerprint from {@code contact}'s PEP node — i.e. that
     *  device is a Salam client (it published to {@code urn:salam:device:0}).
     *  Freshness isn't required: the row being present at all is the signal the
     *  details screens use to badge the fingerprint as Salam. */
    public boolean hasPepRecord(final Jid contact, final String fingerprint) {
        if (fingerprint == null) return false;
        // In-memory cache (fresh this session)…
        if (contact != null) {
            final Map<String, Row> map = cache.get(contact.asBareJid());
            if (map != null) {
                for (final Row row : map.values()) {
                    if (fingerprint.equals(row.fingerprint)) return true;
                }
            }
        }
        // …or a persisted marker from any earlier fetch, so the badge shows
        // immediately on open even before this session's fetch lands — the same
        // source of truth the adopted device name uses.
        try {
            return context.getSharedPreferences(SALAM_FINGERPRINTS_PREF, Context.MODE_PRIVATE)
                    .getBoolean(fingerprint, false);
        } catch (final Exception e) {
            return false;
        }
    }

    /** The published, human-readable name of {@code contact}'s device with this
     *  OMEMO identity-key fingerprint, or null if unknown. */
    public String deviceName(final Jid contact, final String fingerprint) {
        if (contact == null || fingerprint == null) return null;
        final Map<String, Row> map = cache.get(contact.asBareJid());
        if (map == null) return null;
        for (final Row row : map.values()) {
            if (fingerprint.equals(row.fingerprint) && row.fresh()) {
                return row.name;
            }
        }
        return null;
    }

    /** Does {@code contact} have a fresh row for exactly this OMEMO identity-key
     *  fingerprint that lists {@code feature}? Used by the send-time filter,
     *  which already restricts to trusted+active sessions. */
    public boolean isFingerprintSupported(
            final Jid contact, final String fingerprint, final String feature) {
        if (contact == null || fingerprint == null || feature == null) return false;
        final Map<String, Row> map = cache.get(contact.asBareJid());
        if (map == null) return false;
        for (final Row row : map.values()) {
            if (fingerprint.equals(row.fingerprint)
                    && row.fresh()
                    && row.features.contains(feature)) {
                return true;
            }
        }
        return false;
    }

    /** True when we have a fresh device-features row for exactly this OMEMO
     *  identity-key fingerprint — i.e. we've actually assessed this device's
     *  capabilities. Lets the send-time feature guard tell "fetched and lacks
     *  the feature" (safe to drop) apart from "never fetched" (a newly added
     *  device we must NOT silently drop). */
    public boolean hasAssessedFingerprint(final Jid contact, final String fingerprint) {
        if (contact == null || fingerprint == null) return false;
        final Map<String, Row> map = cache.get(contact.asBareJid());
        if (map == null) return false;
        for (final Row row : map.values()) {
            if (fingerprint.equals(row.fingerprint) && row.fresh()) {
                return true;
            }
        }
        return false;
    }

    /** Does {@code contact} have at least one device whose fresh row lists
     *  {@code feature}, <em>regardless of OMEMO trust</em>? Lets the UI tell
     *  "capable device present but not approved/active" apart from "no support". */
    public boolean anyAdvertises(final Jid contact, final String feature) {
        if (contact == null || feature == null) return false;
        final Map<String, Row> map = cache.get(contact.asBareJid());
        if (map == null) return false;
        for (final Row row : map.values()) {
            if (row.fresh() && row.features.contains(feature)) {
                return true;
            }
        }
        return false;
    }

    /** Does {@code contact} have at least one trusted+active OMEMO device whose
     *  fresh row lists {@code feature}? Used at arm time. */
    public boolean anySupports(final Jid contact, final String feature) {
        if (contact == null || feature == null) return false;
        final Map<String, Row> map = cache.get(contact.asBareJid());
        if (map == null) return false;
        final AxolotlService axolotl = axolotl();
        if (axolotl == null) return false;
        for (final Row row : map.values()) {
            if (row.fingerprint == null || !row.fresh() || !row.features.contains(feature)) {
                continue;
            }
            final FingerprintStatus status = axolotl.getFingerprintTrust(row.fingerprint);
            if (status != null && status.isTrustedAndActive()) {
                return true;
            }
        }
        return false;
    }

    // --- arm-time query (fetch-on-enable) ---

    /** Outcome of an arm-time {@link #queryFeature} call. */
    public enum QueryState {
        /** At least one participant device supports it AND is trusted+active. */
        SUPPORTED,
        /** No trusted+active device supports it, but a device that advertises it
         *  exists — its OMEMO key just isn't approved/active in our store yet. */
        UNTRUSTED,
        /** No device advertises it (fetched when online, or per the cache when
         *  offline). */
        NONE,
        /** Couldn't determine — no connection/conversation at all. */
        FAILED
    }

    public static final class QueryResult {
        public final QueryState state;
        /** Participants with a trusted+active supporting device. */
        public final java.util.List<Jid> supported;
        /** Participants known not to support it (fetched, no supporting device). */
        public final java.util.List<Jid> unsupported;

        public QueryResult(
                final QueryState state,
                final java.util.List<Jid> supported,
                final java.util.List<Jid> unsupported) {
            this.state = state;
            this.supported = supported;
            this.unsupported = unsupported;
        }

        /** Shortcut for results with no per-participant detail (FAILED / empty). */
        public QueryResult(final QueryState state, final java.util.List<Jid> unsupported) {
            this(state, java.util.List.of(), unsupported);
        }
    }

    public interface QueryCallback {
        void onResult(QueryResult result);
    }

    /**
     * Arm-time decision for enabling a guarded feature toward {@code participants}.
     * Waits briefly for the connection if offline/connecting, then <em>force-fetches</em>
     * each participant's node (ignoring cache age, so a reinstall is caught) and reports
     * SUPPORTED / NONE / FAILED on the main thread. Force-fetch per enable is intentional:
     * the user just chose to turn the feature on, so a fresh answer is worth one IQ.
     */
    public void queryFeature(
            final java.util.Collection<Jid> participants,
            final String feature,
            final QueryCallback callback) {
        queryFeatures(participants, java.util.List.of(feature), callback);
    }

    /**
     * Like {@link #queryFeature} but a participant counts as supporting only if
     * it advertises a device supporting <em>all</em> {@code requiredFeatures}.
     * Used by stories (omemo-story, plus view-once-story when applicable).
     */
    public void queryFeatures(
            final java.util.Collection<Jid> participants,
            final java.util.Collection<String> requiredFeatures,
            final QueryCallback callback) {
        final java.util.List<Jid> bares = new java.util.ArrayList<>();
        if (participants != null) {
            for (final Jid p : participants) {
                if (p == null) continue;
                final Jid bare = p.asBareJid();
                if (!bares.contains(bare)) bares.add(bare);
            }
        }
        if (bares.isEmpty()) {
            runOnMain(() -> callback.onResult(new QueryResult(QueryState.NONE, java.util.List.of())));
            return;
        }
        if (!online()) {
            // Offline: don't fetch — decide from whatever's already cached.
            runOnMain(() -> callback.onResult(evaluate(bares, requiredFeatures)));
            return;
        }
        forceFetchAllThenEvaluate(bares, requiredFeatures, callback);
    }

    // Arm-time compatibility query timeout, scaled by participant count. Slowness
    // is rare, so this is generous — it only trips on a genuinely hung fetch, after
    // which we proceed with whatever device-features are already cached.
    private static final long QUERY_TIMEOUT_BASE_MS = 6000L;
    private static final long QUERY_TIMEOUT_PER_PARTICIPANT_MS = 1500L;
    private static final long QUERY_TIMEOUT_MAX_MS = 20000L;

    private void forceFetchAllThenEvaluate(
            final java.util.List<Jid> bares,
            final java.util.Collection<String> features,
            final QueryCallback callback) {
        final java.util.concurrent.atomic.AtomicInteger remaining =
                new java.util.concurrent.atomic.AtomicInteger(bares.size());
        final java.util.concurrent.atomic.AtomicBoolean fired =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final android.os.Handler handler =
                new android.os.Handler(android.os.Looper.getMainLooper());
        // Fire the callback exactly once — from whichever happens first: all fetches
        // complete, or the timeout elapses. A hung IQ must not block the toggle/publish
        // forever (which would also leave the caller's debounce flag stuck). On timeout,
        // evaluate() decides from whatever device-features are cached so far.
        final Runnable fire =
                new Runnable() {
                    @Override
                    public void run() {
                        if (fired.compareAndSet(false, true)) {
                            handler.removeCallbacks(this);
                            callback.onResult(evaluate(bares, features));
                        }
                    }
                };
        final long timeoutMs =
                Math.min(
                        QUERY_TIMEOUT_MAX_MS,
                        QUERY_TIMEOUT_BASE_MS
                                + QUERY_TIMEOUT_PER_PARTICIPANT_MS * (long) bares.size());
        handler.postDelayed(fire, timeoutMs);
        for (final Jid bare : bares) {
            forceFetch(
                    bare,
                    () -> {
                        if (remaining.decrementAndGet() == 0) {
                            handler.post(fire);
                        }
                    });
        }
    }

    /** Fetch one contact's node ignoring cache age; {@code done} runs when answered. */
    private void forceFetch(final Jid bare, final Runnable done) {
        if (!online()) {
            done.run();
            return;
        }
        final ListenableFuture<Items> future =
                getManager(PubSubManager.class).fetchRawItems(bare, Namespace.DEVICE_FEATURES);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Items result) {
                        if (result != null) {
                            handleItems(bare, result);
                        } else {
                            fetchedAt.put(bare, System.currentTimeMillis());
                        }
                        done.run();
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        // No node / error → known-empty (non-Salam / no support).
                        fetchedAt.put(bare, System.currentTimeMillis());
                        done.run();
                    }
                },
                MoreExecutors.directExecutor());
    }

    private QueryResult evaluate(
            final java.util.List<Jid> bares, final java.util.Collection<String> features) {
        boolean anyAdvertised = false;
        final java.util.List<Jid> supported = new java.util.ArrayList<>();
        final java.util.List<Jid> unsupported = new java.util.ArrayList<>();
        for (final Jid bare : bares) {
            boolean trusted = true;
            boolean advertised = true;
            for (final String feature : features) {
                if (!anySupports(bare, feature)) trusted = false;
                if (!anyAdvertises(bare, feature)) advertised = false;
            }
            if (trusted) {
                supported.add(bare);
            } else {
                unsupported.add(bare);
                if (advertised) anyAdvertised = true;
            }
        }
        final QueryState state =
                !supported.isEmpty()
                        ? QueryState.SUPPORTED
                        : (anyAdvertised ? QueryState.UNTRUSTED : QueryState.NONE);
        return new QueryResult(state, supported, unsupported);
    }
}
