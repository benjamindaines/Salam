package im.conversations.android.xmpp.model.story;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

@XmlElement(name = "background", namespace = Namespace.STORIES)
public class StoryBackground extends Extension {

    public StoryBackground() {
        super(StoryBackground.class);
    }
}
