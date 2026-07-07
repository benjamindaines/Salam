package im.conversations.android.xmpp.model.story;

import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.xml.Element;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import im.conversations.android.annotation.XmlElement;
import im.conversations.android.xmpp.model.Extension;
import java.time.Instant;

/**
 * Atom 1.0 entry as published on the stories PubSub node — interop format
 * shared with monocles_chat and movim. Salam-specific extras (background
 * color, OMEMO encrypted blob) ride alongside as namespaced children
 * inside the entry; standards-compliant readers ignore them.
 */
@XmlElement(name = "entry", namespace = Namespace.ATOM)
public class AtomEntry extends Extension {

    public AtomEntry() {
        super(AtomEntry.class);
    }

    public String getAtomId() {
        final Element id = this.findChild("id", Namespace.ATOM);
        return id == null ? null : id.getContent();
    }

    public String getTitle() {
        final Element title = this.findChild("title", Namespace.ATOM);
        return title == null ? null : title.getContent();
    }

    /** Returns the timestamp encoded by {@code <published>} (or {@code <updated>}
     *  as fallback) in milliseconds since epoch. 0 if neither is parseable. */
    public long getTimestampMs() {
        for (final String name : new String[] {"published", "updated"}) {
            final Element el = this.findChild(name, Namespace.ATOM);
            if (el == null) continue;
            final String iso = el.getContent();
            if (iso == null) continue;
            try {
                return Instant.parse(iso.trim()).toEpochMilli();
            } catch (final Exception ignored) {
            }
        }
        return 0;
    }

    /** Author URI ({@code xmpp:user@domain}) from {@code <author><uri/></author>}. */
    public String getAuthorUri() {
        final Element author = this.findChild("author", Namespace.ATOM);
        if (author == null) return null;
        final Element uri = author.findChild("uri", Namespace.ATOM);
        return uri == null ? null : uri.getContent();
    }

    /** First {@code <link rel="enclosure">}. Returns href or null. */
    public String getEnclosureUrl() {
        for (final Element child : this.getChildren()) {
            if ("link".equals(child.getName())
                    && Namespace.ATOM.equals(child.getNamespace())
                    && "enclosure".equals(child.getAttribute("rel"))) {
                return child.getAttribute("href");
            }
        }
        return null;
    }

    public String getEnclosureType() {
        for (final Element child : this.getChildren()) {
            if ("link".equals(child.getName())
                    && Namespace.ATOM.equals(child.getNamespace())
                    && "enclosure".equals(child.getAttribute("rel"))) {
                return child.getAttribute("type");
            }
        }
        return null;
    }

    /** Salam-only extra: text-story background color. */
    public String getBackgroundColor() {
        final Element bg = this.findChild("background", Namespace.STORIES);
        return bg == null ? null : bg.getAttribute("color");
    }

    /** Salam-only extra: OMEMO ciphertext attached when the publisher
     *  encrypted the story for a chosen audience. */
    public boolean isEncrypted() {
        return this.findChild("encrypted", AxolotlService.PEP_PREFIX) != null;
    }

    public Element getEncryptedElement() {
        return this.findChild("encrypted", AxolotlService.PEP_PREFIX);
    }

    // ---------- Builders (sender side) ----------

    private static AtomEntry skeleton(
            final String itemId, final Jid publisher, final long timestampMs) {
        final AtomEntry entry = new AtomEntry();
        final Element id = entry.addChild("id", Namespace.ATOM);
        id.setContent("urn:uuid:" + itemId);
        // <title> always present (even empty) — monocles relies on it.
        entry.addChild("title", Namespace.ATOM).setContent("");
        final String iso = Instant.ofEpochMilli(timestampMs).toString();
        entry.addChild("published", Namespace.ATOM).setContent(iso);
        entry.addChild("updated", Namespace.ATOM).setContent(iso);
        if (publisher != null) {
            final Element author = entry.addChild("author", Namespace.ATOM);
            author.addChild("uri", Namespace.ATOM)
                    .setContent("xmpp:" + publisher.asBareJid());
        }
        return entry;
    }

    public static AtomEntry text(
            final String itemId,
            final Jid publisher,
            final long timestampMs,
            final String body,
            final String backgroundColor) {
        final AtomEntry entry = skeleton(itemId, publisher, timestampMs);
        // Atom <title> doubles as the story body for text-only stories
        // (matches what monocles' renderer reads).
        if (body != null) {
            final Element title = entry.findChild("title", Namespace.ATOM);
            if (title != null) title.setContent(body);
        }
        if (backgroundColor != null && !backgroundColor.isEmpty()) {
            entry.addChild("background", Namespace.STORIES)
                    .setAttribute("color", backgroundColor);
        }
        return entry;
    }

    public static AtomEntry media(
            final String itemId,
            final Jid publisher,
            final long timestampMs,
            final String mediaUrl,
            final String mediaMime) {
        final AtomEntry entry = skeleton(itemId, publisher, timestampMs);
        final Element link = entry.addChild("link", Namespace.ATOM);
        link.setAttribute("rel", "enclosure");
        link.setAttribute("href", mediaUrl);
        if (mediaMime != null) link.setAttribute("type", mediaMime);
        return entry;
    }

    public static AtomEntry encrypted(
            final String itemId,
            final Jid publisher,
            final long timestampMs,
            final Element omemoElement) {
        final AtomEntry entry = skeleton(itemId, publisher, timestampMs);
        // Salam-only: OMEMO ciphertext rides as a namespaced child the
        // standards-compliant readers (monocles, movim) silently ignore.
        entry.addChild(omemoElement);
        return entry;
    }
}
