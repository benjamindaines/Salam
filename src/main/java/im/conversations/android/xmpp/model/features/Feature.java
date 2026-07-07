package im.conversations.android.xmpp.model.features;

import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;

/**
 * A single Salam feature flag inside a {@link DeviceFeatures} item, e.g.
 * {@code <feature>view-once-media</feature>}. The feature name is the element's
 * text content.
 */
@XmlElement(name = "feature", namespace = Namespace.DEVICE_FEATURES)
public class Feature extends Extension {

    public Feature() {
        super(Feature.class);
    }

    public Feature(final String name) {
        this();
        this.setContent(name);
    }

    public String getFeatureName() {
        final String content = this.getContent();
        return content == null ? null : content.trim();
    }
}
