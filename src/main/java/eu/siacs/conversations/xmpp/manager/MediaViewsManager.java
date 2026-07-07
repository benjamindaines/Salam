package eu.siacs.conversations.xmpp.manager;

import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import im.conversations.android.xmpp.NodeConfiguration;
import im.conversations.android.xmpp.model.media.MediaView;
import im.conversations.android.xmpp.model.pubsub.Items;

/**
 * Owner-private ledger of consumed view-once chat media, keyed by the message's
 * stable id, synced across the user's devices via the {@code urn:salam:media-views:0}
 * PEP node — "One-time view per JID, not per device". A thin wrapper over the shared
 * {@link ConsumeLedger}; the only media-specific bit is that when a sibling
 * device reports a media as consumed, this device also wipes its local copy
 * (it may have auto-downloaded the bytes but never viewed them).
 */
public class MediaViewsManager extends AbstractManager {

    private static final String PREFS_NAME = "media_view_once";

    private final XmppConnectionService service;
    private final ConsumeLedger ledger;

    public MediaViewsManager(
            final XmppConnectionService service, final XmppConnection connection) {
        super(service.getApplicationContext(), connection);
        this.service = service;
        this.ledger =
                new ConsumeLedger(
                        service.getApplicationContext(),
                        PREFS_NAME,
                        "MediaViewsManager",
                        Namespace.MEDIA_VIEWS,
                        NodeConfiguration.MEDIA_VIEWS,
                        MediaView::new,
                        connection,
                        this::getAccount,
                        newlyConsumed -> {
                            // A sibling device viewed it: wipe our local copy so
                            // the bytes don't linger un-viewed, then refresh.
                            for (final String id : newlyConsumed) {
                                service.wipeReceivedViewOnceById(id);
                            }
                            service.updateConversationUi();
                        });
    }

    public boolean isConsumed(final String stableId) {
        return ledger.isConsumed(stableId);
    }

    /** Fresh cross-device "is this consumed?" gate (single-item node lookup) —
     *  see {@link ConsumeLedger#checkConsumedFresh}. */
    public void checkConsumedFresh(
            final String stableId, final ConsumeLedger.ConsumedCallback callback) {
        ledger.checkConsumedFresh(stableId, callback);
    }

    /** Burn this JID's single view of a view-once media message and publish it
     *  so the user's other devices also treat it as spent. */
    public void consume(final String stableId, final Jid sender) {
        ledger.consume(stableId, sender);
    }

    public void onConnected() {
        ledger.onConnected();
    }

    public void handleItems(final Items items) {
        ledger.handleItems(items);
    }
}
