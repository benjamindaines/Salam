package im.conversations.android.xmpp.model.story;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

@XmlElement(name = "url", namespace = Namespace.STORIES)
public class StoryUrl extends Extension {

    public StoryUrl() {
        super(StoryUrl.class);
    }
}
