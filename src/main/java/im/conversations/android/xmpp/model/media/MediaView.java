package im.conversations.android.xmpp.model.media;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

/**
 * Payload for an item on the owner-private {@code urn:salam:media-views:0} node.
 * One item per consumed view-once chat media message, with the PubSub item-id
 * set to the message's stable id (the sender's origin/stanza id), so all of the
 * viewer's devices agree on what's been seen. The optional {@code sender}/
 * {@code ts} attributes are informational only.
 */
@XmlElement(name = "view", namespace = Namespace.MEDIA_VIEWS)
public class MediaView extends Extension {

    public MediaView() {
        super(MediaView.class);
    }

    public MediaView(final String sender, final long ts) {
        this();
        if (sender != null) {
            this.setAttribute("sender", sender);
        }
        this.setAttribute("ts", Long.toString(ts));
    }
}
