package eu.siacs.conversations.entities;

import eu.siacs.conversations.xmpp.Jid;

public class StoryItem {

    public static final String TYPE_TEXT = "text";
    public static final String TYPE_IMAGE = "image";
    public static final String TYPE_VIDEO = "video";

    private static final long EXPIRY_DURATION_MS = 24 * 60 * 60 * 1000L;

    private final String itemId;
    private final Jid author;
    private final long timestamp;
    private final String type;
    private final String body;
    private final String url;
    private final String bgColor;
    private final boolean encrypted;
    private String audienceMode; // "all", "except", "selected"
    // View-once stories may be opened only once per recipient JID (enforced
    // cooperatively across the viewer's devices via a private PEP ledger). The
    // flag rides inside the OMEMO-encrypted payload, so view-once stories are
    // always encrypted and only OMEMO clients ever learn the flag.
    private boolean viewOnce;
    private boolean viewed;
    private boolean pending;
    private long publishedTimestamp;
    // Absolute path to a local copy of this story's media. While pending, it
    // points at the cache file that's queued for upload; after a successful
    // upload it points at the persistent <JID>/_story copy on external
    // storage. The viewer prefers this over the remote url so own stories
    // render even while offline.
    private String localFile;

    public StoryItem(
            final String itemId,
            final Jid author,
            final long timestamp,
            final String type,
            final String body,
            final String url,
            final String bgColor) {
        this(itemId, author, timestamp, type, body, url, bgColor, false);
    }

    public StoryItem(
            final String itemId,
            final Jid author,
            final long timestamp,
            final String type,
            final String body,
            final String url,
            final String bgColor,
            final boolean encrypted) {
        this.itemId = itemId;
        this.author = author;
        this.timestamp = timestamp;
        this.type = type;
        this.body = body;
        this.url = url;
        this.bgColor = bgColor;
        this.encrypted = encrypted;
        this.viewed = false;
    }

    public String getItemId() {
        return itemId;
    }

    public Jid getAuthor() {
        return author;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public String getType() {
        return type;
    }

    public String getBody() {
        return body;
    }

    public String getUrl() {
        return url;
    }

    public String getBgColor() {
        return bgColor;
    }

    public boolean isViewed() {
        return viewed;
    }

    public void setViewed(final boolean viewed) {
        this.viewed = viewed;
    }

    public boolean isPending() {
        return pending;
    }

    public void setPending(final boolean pending) {
        this.pending = pending;
    }

    public void setPublishedTimestamp(final long ts) {
        this.publishedTimestamp = ts;
    }

    public long getEffectiveTimestamp() {
        return publishedTimestamp > 0 ? publishedTimestamp : timestamp;
    }

    public boolean isExpired() {
        if (pending) return false; // Pending stories never expire locally
        final long effectiveTime = publishedTimestamp > 0 ? publishedTimestamp : timestamp;
        return System.currentTimeMillis() - effectiveTime > EXPIRY_DURATION_MS;
    }

    public boolean isTextStory() {
        return TYPE_TEXT.equals(type);
    }

    public boolean isImageStory() {
        return TYPE_IMAGE.equals(type);
    }

    public boolean isVideoStory() {
        return TYPE_VIDEO.equals(type);
    }

    public boolean isEncrypted() {
        return encrypted;
    }

    public String getAudienceMode() {
        return audienceMode;
    }

    public void setAudienceMode(final String audienceMode) {
        this.audienceMode = audienceMode;
    }

    public boolean isViewOnce() {
        return viewOnce;
    }

    public void setViewOnce(final boolean viewOnce) {
        this.viewOnce = viewOnce;
    }

    public String getLocalFile() {
        return localFile;
    }

    public void setLocalFile(final String localFile) {
        this.localFile = localFile;
    }
}
