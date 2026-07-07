package im.conversations.android.xmpp.model.features;

import com.google.common.primitives.Longs;
import eu.siacs.conversations.xml.Namespace;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * Feature Guard item payload on the public {@code urn:salam:device:0} node —
 * one per OMEMO device, item-id = the device id. Carries the device's
 * {@code device-fingerprint} (OMEMO identity key), a human-readable
 * {@code device-name}, the Salam {@code features} it supports, and a publish
 * {@code timestamp} (epoch ms) used for the 14-day freshness check. Mirror of
 * the {@code MediaView}/{@code StoryView} extension models.
 */
@XmlElement(name = "device", namespace = Namespace.DEVICE_FEATURES)
public class DeviceFeatures extends Extension {

    public DeviceFeatures() {
        super(DeviceFeatures.class);
    }

    public DeviceFeatures(
            final String fingerprint,
            final String deviceName,
            final long ts,
            final Collection<String> features) {
        this();
        if (fingerprint != null) {
            this.setAttribute("device-fingerprint", fingerprint);
        }
        if (deviceName != null && !deviceName.isEmpty()) {
            this.setAttribute("device-name", deviceName);
        }
        this.setAttribute("timestamp", Long.toString(ts));
        if (features != null) {
            for (final String feature : features) {
                if (feature != null && !feature.isEmpty()) {
                    this.addExtension(new Feature(feature));
                }
            }
        }
    }

    public String getFingerprint() {
        return this.getAttribute("device-fingerprint");
    }

    public String getDeviceName() {
        return this.getAttribute("device-name");
    }

    /** Publish time in epoch ms, or 0 if absent/unparseable. */
    public long getTimestamp() {
        final Long ts =
                Longs.tryParse(
                        com.google.common.base.Strings.nullToEmpty(getAttribute("timestamp")));
        return ts == null ? 0L : ts;
    }

    public Set<String> getFeatures() {
        final Set<String> result = new HashSet<>();
        for (final Feature feature : this.getExtensions(Feature.class)) {
            final String name = feature.getFeatureName();
            if (name != null && !name.isEmpty()) {
                result.add(name);
            }
        }
        return result;
    }

    public boolean hasFeature(final String feature) {
        if (feature == null) return false;
        for (final Feature f : this.getExtensions(Feature.class)) {
            if (feature.equals(f.getFeatureName())) {
                return true;
            }
        }
        return false;
    }
}
