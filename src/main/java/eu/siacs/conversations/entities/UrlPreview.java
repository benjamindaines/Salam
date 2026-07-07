package eu.siacs.conversations.entities;

import androidx.annotation.Nullable;
import com.google.common.base.Strings;
import org.json.JSONException;
import org.json.JSONObject;

public final class UrlPreview {

    // Placeholder written into the cleartext preview card (rdf:about / og:url /
    // og:image) for E2EE (OMEMO/PGP) sends so the real link URL — which may embed a
    // secret (PrivateBin-style #key) — never appears on the wire. Must stay a valid
    // https:// URL (the receiver parser drops a card whose rdf:about is non-http) and
    // uses the reserved .invalid TLD so it can never resolve. The receiver rebuilds
    // the real URL from the decrypted body (no network fetch) — see
    // UrlPreviewService.rebuildFromSentinel.
    public static final String ENCRYPTED_URL_SENTINEL =
            "https://redacted.invalid/salam-url-preview";

    private final String url;
    @Nullable private final String siteName;
    @Nullable private final String title;
    @Nullable private final String description;
    @Nullable private final String imageDataUri;
    private final int imageWidth;
    private final int imageHeight;
    @Nullable private final String faviconDataUri;
    @Nullable private final String imageRemoteUrl;
    @Nullable private final String pageType;

    public UrlPreview(
            final String url,
            @Nullable final String siteName,
            @Nullable final String title,
            @Nullable final String description,
            @Nullable final String imageDataUri,
            final int imageWidth,
            final int imageHeight) {
        this(url, siteName, title, description, imageDataUri, imageWidth, imageHeight, null, null, null);
    }

    public UrlPreview(
            final String url,
            @Nullable final String siteName,
            @Nullable final String title,
            @Nullable final String description,
            @Nullable final String imageDataUri,
            final int imageWidth,
            final int imageHeight,
            @Nullable final String faviconDataUri) {
        this(url, siteName, title, description, imageDataUri, imageWidth, imageHeight, faviconDataUri, null, null);
    }

    public UrlPreview(
            final String url,
            @Nullable final String siteName,
            @Nullable final String title,
            @Nullable final String description,
            @Nullable final String imageDataUri,
            final int imageWidth,
            final int imageHeight,
            @Nullable final String faviconDataUri,
            @Nullable final String imageRemoteUrl,
            @Nullable final String pageType) {
        this.url = url;
        this.siteName = siteName;
        this.title = title;
        this.description = description;
        this.imageDataUri = imageDataUri;
        this.imageWidth = imageWidth;
        this.imageHeight = imageHeight;
        this.faviconDataUri = faviconDataUri;
        this.imageRemoteUrl = imageRemoteUrl;
        this.pageType = pageType;
    }

    public String getUrl() {
        return url;
    }

    @Nullable
    public String getSiteName() {
        return siteName;
    }

    @Nullable
    public String getTitle() {
        return title;
    }

    @Nullable
    public String getDescription() {
        return description;
    }

    @Nullable
    public String getImageDataUri() {
        return imageDataUri;
    }

    public int getImageWidth() {
        return imageWidth;
    }

    public int getImageHeight() {
        return imageHeight;
    }

    public boolean hasImage() {
        return !Strings.isNullOrEmpty(imageDataUri);
    }

    @Nullable
    public String getFaviconDataUri() {
        return faviconDataUri;
    }

    public boolean hasFavicon() {
        return !Strings.isNullOrEmpty(faviconDataUri);
    }

    @Nullable
    public String getImageRemoteUrl() {
        return imageRemoteUrl;
    }

    @Nullable
    public String getPageType() {
        return pageType;
    }

    public String toJson() {
        final JSONObject o = new JSONObject();
        try {
            o.put("u", url);
            if (!Strings.isNullOrEmpty(siteName)) o.put("s", siteName);
            if (!Strings.isNullOrEmpty(title)) o.put("t", title);
            if (!Strings.isNullOrEmpty(description)) o.put("d", description);
            if (!Strings.isNullOrEmpty(imageDataUri)) {
                o.put("ic", imageDataUri);
                o.put("iw", imageWidth);
                o.put("ih", imageHeight);
            }
            if (!Strings.isNullOrEmpty(faviconDataUri)) {
                o.put("fc", faviconDataUri);
            }
            if (!Strings.isNullOrEmpty(imageRemoteUrl)) {
                o.put("ir", imageRemoteUrl);
            }
            if (!Strings.isNullOrEmpty(pageType)) {
                o.put("tp", pageType);
            }
        } catch (final JSONException e) {
            // org.json.put only throws on NaN/Inf doubles — none of our fields qualify
            return null;
        }
        return o.toString();
    }

    @Nullable
    public static UrlPreview fromJson(@Nullable final String json) {
        if (Strings.isNullOrEmpty(json)) return null;
        try {
            final JSONObject o = new JSONObject(json);
            final String url = o.optString("u", null);
            if (Strings.isNullOrEmpty(url)) return null;
            return new UrlPreview(
                    url,
                    o.optString("s", null),
                    o.optString("t", null),
                    o.optString("d", null),
                    o.optString("ic", null),
                    o.optInt("iw", 0),
                    o.optInt("ih", 0),
                    o.optString("fc", null),
                    o.optString("ir", null),
                    o.optString("tp", null));
        } catch (final JSONException e) {
            return null;
        }
    }
}
