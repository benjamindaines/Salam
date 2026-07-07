package eu.siacs.conversations.xmpp.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import im.conversations.android.xmpp.NodeConfiguration;
import im.conversations.android.xmpp.model.Extension;
import im.conversations.android.xmpp.model.pubsub.Items;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Generic owner-private "consumed item" ledger backed by a per-JID PubSub
 * (PEP) node, with a SharedPreferences mirror and an offline publish queue.
 *
 * <p>The shape — record an item-id as consumed, mirror it locally so it
 * survives offline / before the PEP fetch lands, publish it so the user's
 * other devices agree, and reconcile from the node on reconnect / live
 * events — is identical for the view-once <b>stories</b> ledger
 * ({@code STORY_VIEWS}) and the view-once <b>chat-media</b> ledger
 * ({@code MEDIA_VIEWS}). This is the one implementation both share; only the
 * node (namespace + {@link NodeConfiguration}), the published payload, and the
 * on-change side effects differ, and those are injected.
 */
public class ConsumeLedger {

    /** Builds the payload published for a consumed id (e.g. StoryView / MediaView). */
    public interface PayloadFactory {
        Extension create(String senderBare, long timestamp);
    }

    public interface ConsumedCallback {
        void onResult(boolean consumed);
    }

    private static final String KEY_CONSUMED_IDS = "consumed_ids";
    private static final String KEY_PENDING_PUBLISH = "pending_publish_ids";

    private final String tag;
    private final String namespace;
    private final NodeConfiguration nodeConfiguration;
    private final PayloadFactory payloadFactory;
    private final XmppConnection connection;
    private final Supplier<Account> account;
    /** Run whenever the consumed set changes; receives the ids newly marked
     *  consumed by a remote snapshot/event (empty on a local consume or a
     *  pure retraction) so callers can act on them (e.g. wipe local bytes). */
    private final Consumer<Set<String>> onChanged;
    private final SharedPreferences prefs;

    private final Set<String> consumedIds = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> pendingPublish = Collections.synchronizedSet(new HashSet<>());

    public ConsumeLedger(
            final Context context,
            final String prefsName,
            final String tag,
            final String namespace,
            final NodeConfiguration nodeConfiguration,
            final PayloadFactory payloadFactory,
            final XmppConnection connection,
            final Supplier<Account> account,
            final Consumer<Set<String>> onChanged) {
        this.tag = tag;
        this.namespace = namespace;
        this.nodeConfiguration = nodeConfiguration;
        this.payloadFactory = payloadFactory;
        this.connection = connection;
        this.account = account;
        this.onChanged = onChanged;
        this.prefs =
                context.getApplicationContext()
                        .getSharedPreferences(prefsName, Context.MODE_PRIVATE);
        final Set<String> consumed = prefs.getStringSet(KEY_CONSUMED_IDS, null);
        if (consumed != null) consumedIds.addAll(consumed);
        final Set<String> pending = prefs.getStringSet(KEY_PENDING_PUBLISH, null);
        if (pending != null) pendingPublish.addAll(pending);
    }

    private void persist() {
        prefs.edit()
                .putStringSet(KEY_CONSUMED_IDS, new HashSet<>(consumedIds))
                .putStringSet(KEY_PENDING_PUBLISH, new HashSet<>(pendingPublish))
                .apply();
    }

    public boolean isConsumed(final String id) {
        return id != null && consumedIds.contains(id);
    }

    /** Authoritative "is this consumed?" used to gate an open: returns the local
     *  answer instantly if already known, otherwise (when online) does a single
     *  {@code <item id=…/>} lookup against the node so a sibling-device consume
     *  that hasn't reached us yet still blocks. Offline (or on a transport
     *  error) it falls back to the local set so a legitimate first view isn't
     *  blocked by a hiccup. The callback may fire on a background thread. */
    public void checkConsumedFresh(final String id, final ConsumedCallback callback) {
        if (id == null) {
            callback.onResult(false);
            return;
        }
        if (isConsumed(id)) {
            callback.onResult(true);
            return;
        }
        final Account a = account.get();
        if (a == null || !a.isOnlineAndConnected()) {
            callback.onResult(false);
            return;
        }
        Futures.addCallback(
                connection.getManager(PubSubManager.class)
                        .hasItem(a.getJid().asBareJid(), namespace, id),
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Boolean present) {
                        final boolean consumed = Boolean.TRUE.equals(present);
                        if (consumed && consumedIds.add(id)) {
                            persist();
                        }
                        callback.onResult(consumed);
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        // Transport error: best-effort fall back to local (not known).
                        callback.onResult(false);
                    }
                },
                MoreExecutors.directExecutor());
    }

    public boolean isEmpty() {
        return consumedIds.isEmpty();
    }

    /** Record this JID's single use of {@code id} and publish it so the user's
     *  other devices treat it as consumed too. Returns {@code true} only when
     *  it was newly added (so the caller can run one-shot side effects). */
    public boolean consume(final String id, final Jid sender) {
        if (id == null || !consumedIds.add(id)) {
            return false; // already consumed (or no id)
        }
        pendingPublish.add(id);
        persist();
        publishRecord(id, sender);
        return true;
    }

    private boolean online() {
        final Account a = account.get();
        return a != null && a.isOnlineAndConnected();
    }

    private void publishRecord(final String id, final Jid sender) {
        if (!online()) return; // stays pending; flushed on reconnect
        final Extension payload =
                payloadFactory.create(
                        sender != null ? sender.asBareJid().toString() : null,
                        System.currentTimeMillis());
        final ListenableFuture<Void> future =
                connection
                        .getManager(PepManager.class)
                        .publish(payload, id, namespace, nodeConfiguration);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Void result) {
                        pendingPublish.remove(id);
                        persist();
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        Log.d(
                                Config.LOGTAG,
                                tag + ": failed to publish consume record: " + t.getMessage());
                    }
                },
                MoreExecutors.directExecutor());
    }

    /** On (re)connect: flush anything consumed while offline, then re-read the
     *  node (cross-device truth + reinstall recovery). */
    public void onConnected() {
        if (!online()) return;
        for (final String id : new HashSet<>(pendingPublish)) {
            publishRecord(id, null);
        }
        final ListenableFuture<Items> future =
                connection
                        .getManager(PubSubManager.class)
                        .fetchRawItems(account.get().getJid().asBareJid(), namespace);
        Futures.addCallback(
                future,
                new FutureCallback<>() {
                    @Override
                    public void onSuccess(final Items result) {
                        handleItems(result);
                    }

                    @Override
                    public void onFailure(final Throwable t) {
                        Log.d(Config.LOGTAG, tag + ": failed to fetch node: " + t.getMessage());
                    }
                },
                MoreExecutors.directExecutor());
    }

    /** Apply a PubSub snapshot/event: every present item-id is consumed; a
     *  retraction removes one. Fires {@code onChanged} (with the ids newly
     *  added) whenever the set actually changes. */
    public void handleItems(final Items items) {
        boolean changed = false;
        final Set<String> newlyConsumed = new HashSet<>();
        for (final var retraction : items.getRetractions()) {
            if (consumedIds.remove(retraction.getId())) changed = true;
        }
        for (final var item : items.getItems()) {
            final String id = item.getId();
            if (id != null && consumedIds.add(id)) {
                changed = true;
                newlyConsumed.add(id);
            }
        }
        if (changed) {
            persist();
            if (onChanged != null) onChanged.accept(newlyConsumed);
        }
    }

}
