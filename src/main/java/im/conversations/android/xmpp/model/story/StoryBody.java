package im.conversations.android.xmpp.model.story;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

@XmlElement(name = "body", namespace = Namespace.STORIES)
public class StoryBody extends Extension {

    public StoryBody() {
        super(StoryBody.class);
    }
}
