package eu.siacs.conversations.xmpp.manager;

import android.content.Context;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import im.conversations.android.xmpp.NodeConfiguration;
import im.conversations.android.xmpp.model.Extension;
import im.conversations.android.xmpp.model.data.Data;
import im.conversations.android.xmpp.model.stanza.Iq;
import java.util.Map;

public class PepManager extends AbstractManager {

    public PepManager(Context context, XmppConnection connection) {
        super(context, connection);
    }

    public <T extends Extension> ListenableFuture<Map<String, T>> fetchItems(final Class<T> clazz) {
        return pubSubManager().fetchItems(pepService(), clazz);
    }

    public <T extends Extension> ListenableFuture<T> fetchMostRecentItem(final Class<T> clazz) {
        return pubSubManager().fetchMostRecentItem(pepService(), clazz);
    }

    public <T extends Extension> ListenableFuture<T> fetchMostRecentItem(
            final String node, final Class<T> clazz) {
        return pubSubManager().fetchMostRecentItem(pepService(), node, clazz);
    }

    public ListenableFuture<Void> publish(
            Extension item, final String itemId, final NodeConfiguration nodeConfiguration) {
        return pubSubManager().publish(pepService(), item, itemId, nodeConfiguration);
    }

    /** Publish on an explicit node — used when the item payload's namespace
     *  doesn't match the PubSub node name. Stories, for example, carry an
     *  Atom &lt;entry&gt; payload under the urn:xmpp:pubsub-social-feed:stories:0
     *  node; the namespace-derived overload would target the wrong node. */
    public ListenableFuture<Void> publish(
            Extension item,
            final String itemId,
            final String node,
            final NodeConfiguration nodeConfiguration) {
        return pubSubManager().publish(pepService(), item, itemId, node, nodeConfiguration);
    }

    /**
     * Publish without a publish-options precondition, creating + configuring the
     * node on demand (monocles-style). The publish itself never carries a
     * precondition, so a config mismatch on a fresh node can't trigger
     * precondition-not-met/conflict. Used for stories — see
     * {@link PubSubManager#publishWithoutOptions}.
     */
    public ListenableFuture<Void> publishWithoutOptions(
            final Extension item,
            final String itemId,
            final String node,
            final NodeConfiguration nodeConfiguration) {
        return pubSubManager()
                .publishWithoutOptions(pepService(), item, itemId, node, nodeConfiguration);
    }

    public ListenableFuture<Void> publishSingleton(
            Extension item, final String node, final NodeConfiguration nodeConfiguration) {
        return pubSubManager().publishSingleton(pepService(), item, node, nodeConfiguration);
    }

    public ListenableFuture<Void> publishSingleton(
            final Extension item, final NodeConfiguration nodeConfiguration) {
        return pubSubManager().publishSingleton(pepService(), item, nodeConfiguration);
    }

    public ListenableFuture<Iq> retract(final String itemId, final String node) {
        return pubSubManager().retract(pepService(), itemId, node);
    }

    /** Force this account's PEP {@code node} to match {@code nodeConfiguration}
     *  (e.g. access_model=open) via an owner reconfigure — publish-options alone
     *  don't reliably set access on auto-created nodes. */
    public ListenableFuture<Void> reconfigure(
            final String node, final NodeConfiguration nodeConfiguration) {
        return pubSubManager().reconfigureNode(pepService(), node, nodeConfiguration);
    }

    public ListenableFuture<Void> delete(final String node) {
        final var future = pubSubManager().delete(pepService(), node);
        return Futures.transform(future, iq -> null, MoreExecutors.directExecutor());
    }

    public ListenableFuture<Data> getNodeConfiguration(final String node) {
        return pubSubManager().getNodeConfiguration(pepService(), node);
    }

    public boolean isAvailable() {
        final var infoQuery = getManager(DiscoManager.class).get(pepService());
        if (infoQuery == null) {
            return false;
        }
        return infoQuery.hasIdentityWithCategoryAndType("pubsub", "pep")
                && infoQuery.hasFeature(Namespace.PUB_SUB_PERSISTENT_ITEMS);
    }

    public boolean hasPublishOptions() {
        return getManager(DiscoManager.class).hasAccountFeature(Namespace.PUB_SUB_PUBLISH_OPTIONS);
    }

    public boolean hasConfigNodeMax() {
        return getManager(DiscoManager.class).hasAccountFeature(Namespace.PUB_SUB_CONFIG_NODE_MAX);
    }

    private PubSubManager pubSubManager() {
        return getManager(PubSubManager.class);
    }

    private Jid pepService() {
        return this.getAccount().getJid().asBareJid();
    }
}
