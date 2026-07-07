package im.conversations.android.xmpp.model.story;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

/**
 * Payload for an item on the owner-private {@code urn:salam:story-views:0} node.
 * One item per consumed view-once story, with the PubSub item-id set to the
 * story's itemId (so consumption can be checked without decrypting anything).
 * The optional {@code author}/{@code ts} attributes are informational only.
 */
@XmlElement(name = "view", namespace = Namespace.STORY_VIEWS)
public class StoryView extends Extension {

    public StoryView() {
        super(StoryView.class);
    }

    public StoryView(final String author, final long ts) {
        this();
        if (author != null) {
            this.setAttribute("author", author);
        }
        this.setAttribute("ts", Long.toString(ts));
    }
}
