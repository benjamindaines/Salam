package im.conversations.android.xmpp.model.story;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

@XmlElement(namespace = Namespace.STORIES)
public class Story extends Extension {

    public Story() {
        super(Story.class);
    }

    public Story(final String type, final long timestamp) {
        this();
        this.setAttribute("type", type);
        this.setAttribute("timestamp", String.valueOf(timestamp));
    }

    public String getStoryType() {
        return this.getAttribute("type");
    }

    public long getTimestamp() {
        final String ts = this.getAttribute("timestamp");
        if (ts == null) return 0;
        try {
            return Long.parseLong(ts);
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    public String getBody() {
        final StoryBody body = this.getExtension(StoryBody.class);
        return body == null ? null : body.getContent();
    }

    public String getBackgroundColor() {
        final StoryBackground bg = this.getExtension(StoryBackground.class);
        return bg == null ? null : bg.getAttribute("color");
    }

    public String getUrl() {
        // Prefer standard Atom enclosure (XEP-0501 compliant)
        final eu.siacs.conversations.xml.Element link = this.findChild("link", "http://www.w3.org/2005/Atom");
        if (link != null && "enclosure".equals(link.getAttribute("rel"))) {
            final String href = link.getAttribute("href");
            if (href != null) return href;
        }
        // Fall back to custom <url> (OMEMO encrypted stories / legacy)
        final StoryUrl url = this.getExtension(StoryUrl.class);
        return url == null ? null : url.getContent();
    }

    public String getEnclosureType() {
        final eu.siacs.conversations.xml.Element link = this.findChild("link", "http://www.w3.org/2005/Atom");
        if (link != null && "enclosure".equals(link.getAttribute("rel"))) {
            return link.getAttribute("type");
        }
        return null;
    }

    public boolean isEncrypted() {
        return "true".equals(getAttribute("encrypted"));
    }

    public eu.siacs.conversations.xml.Element getEncryptedElement() {
        return this.findChild("encrypted", eu.siacs.conversations.crypto.axolotl.AxolotlService.PEP_PREFIX);
    }

    public static Story encrypted(final eu.siacs.conversations.xml.Element omemoElement) {
        final Story story = new Story();
        story.setAttribute("type", "encrypted");
        story.setAttribute("timestamp", String.valueOf(System.currentTimeMillis()));
        story.setAttribute("encrypted", "true");
        story.addChild(omemoElement);
        return story;
    }

    public static Story text(final String body, final String bgColor) {
        final Story story = new Story("text", System.currentTimeMillis());
        final StoryBody storyBody = new StoryBody();
        storyBody.setContent(body);
        story.addExtension(storyBody);
        if (bgColor != null) {
            final StoryBackground bg = new StoryBackground();
            bg.setAttribute("color", bgColor);
            story.addExtension(bg);
        }
        return story;
    }

    public static Story image(final String url) {
        final Story story = new Story("image", System.currentTimeMillis());
        final eu.siacs.conversations.xml.Element link =
                new eu.siacs.conversations.xml.Element("link", "http://www.w3.org/2005/Atom");
        link.setAttribute("rel", "enclosure");
        link.setAttribute("href", url);
        link.setAttribute("type", "image/jpeg");
        story.addChild(link);
        return story;
    }

    public static Story video(final String url) {
        final Story story = new Story("video", System.currentTimeMillis());
        final eu.siacs.conversations.xml.Element link =
                new eu.siacs.conversations.xml.Element("link", "http://www.w3.org/2005/Atom");
        link.setAttribute("rel", "enclosure");
        link.setAttribute("href", url);
        link.setAttribute("type", "video/mp4");
        story.addChild(link);
        return story;
    }
}
