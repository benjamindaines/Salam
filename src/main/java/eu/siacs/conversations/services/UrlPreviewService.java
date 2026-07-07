package eu.siacs.conversations.services;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Html;
import android.util.Base64;
import androidx.annotation.Nullable;
import com.google.common.base.Strings;
import de.gultsch.common.Linkify;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.UrlPreview;
import eu.siacs.conversations.http.HttpConnectionManager;
import eu.siacs.conversations.utils.UrlPreviewSafety;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class UrlPreviewService {

    public interface Callback {
        void onResult(@Nullable UrlPreview preview);
    }

    /**
     * First http(s) URL in {@code text}, or null. Byte-identical to the send-side
     * first-URL rule (ConversationFragment.pickLatestSafeUrl) so the receiver
     * reconstructs the SAME URL the sender previewed when the body has several.
     */
    @Nullable
    public static String firstHttpUrl(@Nullable final String text) {
        if (Strings.isNullOrEmpty(text)) return null;
        final List<MiniUri> links = Linkify.getLinks(text);
        for (final MiniUri link : links) {
            final String url = link.getRaw();
            if (url == null) continue;
            final String lower = url.toLowerCase(Locale.ROOT);
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                return url;
            }
        }
        return null;
    }

    /**
     * Receive-side reconstruction for E2EE messages: the sender redacts the link
     * URL to {@link UrlPreview#ENCRYPTED_URL_SENTINEL} on the wire, so once the body
     * is DECRYPTED we swap the real URL (first http(s) URL of the body) back into the
     * card — no network fetch. If the body has no recoverable URL (e.g. an
     * undecryptable message), drop the card rather than leave a dead sentinel link.
     * No-op for a non-sentinel preview (plaintext chats / already-real URL).
     */
    public static void rebuildFromSentinel(@Nullable final Message message) {
        if (message == null) return;
        final UrlPreview p = message.getUrlPreview();
        if (p == null || !UrlPreview.ENCRYPTED_URL_SENTINEL.equals(p.getUrl())) return;
        final String realUrl = firstHttpUrl(message.getBody());
        if (realUrl == null) {
            message.setUrlPreview(null);
            return;
        }
        // Rebuild the immutable preview with the real URL, all other fields intact.
        // imageRemoteUrl stays the sentinel (also redacted on the wire); the image
        // renders from the embedded base64 thumbnail, so display is unaffected.
        message.setUrlPreview(new UrlPreview(
                realUrl,
                p.getSiteName(),
                p.getTitle(),
                p.getDescription(),
                p.getImageDataUri(),
                p.getImageWidth(),
                p.getImageHeight(),
                p.getFaviconDataUri(),
                p.getImageRemoteUrl(),
                p.getPageType()));
    }

    private static final int HTML_BYTE_CAP = 1024 * 1024;
    // Preview-bot UA that virtually every major site optimizes for. Triggers
    // server-side rendering of OG metadata on Google Maps (rich place name +
    // photo instead of generic "Google Maps" + static map tile), YouTube
    // (slim preview HTML at byte 2 KB instead of full 1.4 MB SPA), Twitter,
    // GitHub, Reddit, etc. Some sites (Wikipedia) 403 on bot UAs, so we fall
    // back to a regular browser UA on the second attempt.
    private static final String BOT_USER_AGENT = "facebookexternalhit/1.1";
    private static final String BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    + " (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36";
    private static final int IMAGE_BYTE_CAP = 512 * 1024;
    // 256x256@q80 looks fuzzy on 3x screens at typical bubble width.
    // 480x480@q85 lands at ~70 KB JPEG / ~95 KB base64 — fits the 96 KB
    // wire cap with a little headroom for unusually busy images.
    private static final int THUMBNAIL_MAX_DIM = 480;
    private static final int THUMBNAIL_QUALITY = 85;
    private static final int FAVICON_BYTE_CAP = 96 * 1024;
    private static final int FAVICON_MAX_DIM = 48;
    private static final int FAVICON_QUALITY = 85;

    private static final OkHttpClient HTTP_CLIENT =
            new OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(8, TimeUnit.SECONDS)
                    .addInterceptor(
                            chain -> {
                                final Request original = chain.request();
                                final Request.Builder b = original.newBuilder()
                                        .header(
                                                "Accept",
                                                "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                                        .header(
                                                "Accept-Language",
                                                "en-US,en;q=0.9")
                                        // Pre-accept Google/YouTube consent so we don't
                                        // get redirected to consent.youtube.com which
                                        // has no OG metadata. Harmless on other hosts.
                                        .header("Cookie", "CONSENT=YES+1");
                                if (original.header("User-Agent") == null) {
                                    b.header("User-Agent", BROWSER_USER_AGENT);
                                }
                                return chain.proceed(b.build());
                            })
                    .build();

    // Use a backreferenced quote (\1, \3) so attribute values can contain
    // the *opposite* quote — e.g. <meta property="og:title" content="It's …">.
    // Group 2 holds the property/name; group 4 holds the content.
    private static final Pattern META_TAG =
            Pattern.compile(
                    "<meta\\b[^>]*?\\b(?:property|name|itemprop)\\s*=\\s*([\"'])([^>]*?)\\1[^>]*?\\bcontent\\s*=\\s*([\"'])([^>]*?)\\3",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern META_TAG_REVERSED =
            Pattern.compile(
                    "<meta\\b[^>]*?\\bcontent\\s*=\\s*([\"'])([^>]*?)\\1[^>]*?\\b(?:property|name|itemprop)\\s*=\\s*([\"'])([^>]*?)\\3",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_TAG =
            Pattern.compile(
                    "<title[^>]*>([\\s\\S]*?)</title>", Pattern.CASE_INSENSITIVE);
    // Group 2: rel; group 4: href (also backreferenced for opposite-quote safety).
    private static final Pattern LINK_ICON_TAG =
            Pattern.compile(
                    "<link\\b[^>]*?\\brel\\s*=\\s*([\"'])([^>]*?)\\1[^>]*?\\bhref\\s*=\\s*([\"'])([^>]*?)\\3",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_ICON_TAG_REVERSED =
            Pattern.compile(
                    "<link\\b[^>]*?\\bhref\\s*=\\s*([\"'])([^>]*?)\\1[^>]*?\\brel\\s*=\\s*([\"'])([^>]*?)\\3",
                    Pattern.CASE_INSENSITIVE);

    private final Context context;
    private final AppSettings appSettings;

    public UrlPreviewService(final Context context) {
        this.context = context.getApplicationContext();
        this.appSettings = new AppSettings(this.context);
    }

    public boolean isEnabled() {
        return appSettings.isSendUrlPreviews();
    }

    /** True when the user has opted in to attaching previews on encrypted
     *  (OMEMO/PGP) outgoing messages — leaks URL/title/thumbnail to the
     *  server in clear-text. Off by default. */
    public boolean isAllowedForEncryptedChats() {
        return appSettings.isSendUrlPreviewsInEncryptedChats();
    }

    /** Fetches a URL preview off the calling thread; the callback fires on
     *  HttpConnectionManager.EXECUTOR. UI consumers must marshal back to UI. */
    public void fetch(final String url, final Callback callback) {
        if (!isEnabled()) {
            callback.onResult(null);
            return;
        }
        // Cheap, non-blocking syntactic check on the caller's thread; the full
        // DNS-based check happens inside the executor below — we MUST NOT do
        // network I/O on the UI thread.
        if (!UrlPreviewSafety.isSafeFetchUrl(url)) {
            callback.onResult(null);
            return;
        }
        HttpConnectionManager.EXECUTOR.execute(
                () -> {
                    if (!UrlPreviewSafety.isSafeFetchUrlBlocking(url)) {
                        callback.onResult(null);
                        return;
                    }
                    UrlPreview preview;
                    try {
                        preview = doFetch(url);
                    } catch (final Exception e) {
                        preview = null;
                    }
                    callback.onResult(preview);
                });
    }

    @Nullable
    private UrlPreview doFetch(final String url) throws IOException {
        // Try a preview-bot UA first — Google Maps/YouTube/Reddit/etc. gate
        // their rich OG metadata behind a known bot UA. Fall back to the
        // browser UA for sites that 403 on bots (Wikipedia, some news).
        final UrlPreview viaBot = doFetchWithUa(url, BOT_USER_AGENT);
        if (viaBot != null) return viaBot;
        return doFetchWithUa(url, BROWSER_USER_AGENT);
    }

    @Nullable
    private UrlPreview doFetchWithUa(final String url, final String userAgent) throws IOException {
        final Request request =
                new Request.Builder().url(url).header("User-Agent", userAgent).get().build();
        final Call call = HTTP_CLIENT.newCall(request);
        try (final Response response = call.execute()) {
            if (!response.isSuccessful()) return null;
            final ResponseBody body = response.body();
            if (body == null) return null;
            final String contentType = response.header("Content-Type", "");
            if (contentType != null
                    && !contentType.toLowerCase().contains("html")
                    && !contentType.toLowerCase().contains("xml")) {
                return null;
            }
            // Reject if the resolved final URL became unsafe (redirect to a
            // private network) — full DNS-based check, we're on the executor.
            if (!UrlPreviewSafety.isSafeFetchUrlBlocking(
                    response.request().url().toString())) {
                return null;
            }
            final byte[] htmlBytes = readBytesCapped(body.byteStream(), HTML_BYTE_CAP);
            final String head = decodeHead(htmlBytes);
            final ParsedMeta meta = parseHead(head);
            String title = meta.title;
            String description = meta.description;
            String siteName = meta.siteName;
            String imageUrl = meta.image;
            // Resolve relative image URL against the (possibly redirected) page URL.
            if (!Strings.isNullOrEmpty(imageUrl)) {
                imageUrl = absolutize(response.request().url().toString(), imageUrl);
            }

            String imageDataUri = null;
            int imgW = 0;
            int imgH = 0;
            if (!Strings.isNullOrEmpty(imageUrl)
                    && UrlPreviewSafety.isSafeFetchUrlBlocking(imageUrl)) {
                final Thumbnail thumb = fetchThumbnail(imageUrl);
                if (thumb != null) {
                    imageDataUri = "data:image/jpeg;base64," + thumb.base64;
                    imgW = thumb.width;
                    imgH = thumb.height;
                }
            }

            // Favicon: prefer <link rel="icon">; fall back to /favicon.ico at
            // the host root. Capped much smaller than the main thumbnail.
            String faviconDataUri = null;
            String iconUrl = pickFaviconUrl(head);
            if (!Strings.isNullOrEmpty(iconUrl)) {
                iconUrl = absolutize(response.request().url().toString(), iconUrl);
            } else {
                try {
                    final java.net.URI base =
                            java.net.URI.create(response.request().url().toString());
                    iconUrl =
                            new java.net.URI(
                                            base.getScheme(),
                                            base.getAuthority(),
                                            "/favicon.ico",
                                            null,
                                            null)
                                    .toString();
                } catch (final Exception ignored) {
                }
            }
            if (!Strings.isNullOrEmpty(iconUrl)
                    && UrlPreviewSafety.isSafeFetchUrlBlocking(iconUrl)) {
                final String fav = fetchFavicon(iconUrl);
                if (fav != null) faviconDataUri = fav;
            }

            if (Strings.isNullOrEmpty(title)
                    && Strings.isNullOrEmpty(description)
                    && Strings.isNullOrEmpty(imageDataUri)) {
                return null;
            }

            // Carry the URL the user actually typed (not the post-redirect
            // canonical) so the card shows the same host they sent — e.g.
            // maps.app.goo.gl, not www.google.com after the 302.
            return new UrlPreview(
                    url,
                    siteName,
                    title,
                    description,
                    imageDataUri,
                    imgW,
                    imgH,
                    faviconDataUri,
                    Strings.isNullOrEmpty(imageUrl) ? null : imageUrl,
                    Strings.isNullOrEmpty(meta.type) ? null : meta.type);
        }
    }

    private static String pickFaviconUrl(final String head) {
        String best = null;
        int bestScore = -1;
        for (final Pattern p : new Pattern[] {LINK_ICON_TAG, LINK_ICON_TAG_REVERSED}) {
            final Matcher m = p.matcher(head);
            while (m.find()) {
                final String rel;
                final String href;
                if (p == LINK_ICON_TAG) {
                    rel = nullSafeLower(m.group(2));
                    href = m.group(4);
                } else {
                    rel = nullSafeLower(m.group(4));
                    href = m.group(2);
                }
                if (Strings.isNullOrEmpty(href)) continue;
                final int score;
                if (rel.contains("apple-touch-icon")) score = 3;
                else if (rel.contains("shortcut icon")) score = 2;
                else if (rel.contains("icon")) score = 1;
                else continue;
                if (score > bestScore) {
                    bestScore = score;
                    best = href;
                }
            }
        }
        return best;
    }

    @Nullable
    private String fetchFavicon(final String iconUrl) {
        try {
            final Request request = new Request.Builder().url(iconUrl).get().build();
            try (final Response response = HTTP_CLIENT.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) return null;
                final byte[] raw =
                        readBytesCapped(response.body().byteStream(), FAVICON_BYTE_CAP);
                if (raw.length == 0) return null;
                final Bitmap bm = decodeAndScaleTo(raw, FAVICON_MAX_DIM);
                if (bm == null) return null;
                final ByteArrayOutputStream out = new ByteArrayOutputStream();
                // Always re-encode as PNG to preserve alpha; favicons often
                // have transparency that JPEG would flatten to black.
                bm.compress(Bitmap.CompressFormat.PNG, FAVICON_QUALITY, out);
                final String b64 =
                        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                bm.recycle();
                return "data:image/png;base64," + b64;
            }
        } catch (final Exception e) {
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeAndScaleTo(final byte[] raw, final int maxDim) {
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2;
        final BitmapFactory.Options decode = new BitmapFactory.Options();
        decode.inSampleSize = sample;
        final Bitmap raw2 = BitmapFactory.decodeByteArray(raw, 0, raw.length, decode);
        if (raw2 == null) return null;
        final int rw = raw2.getWidth();
        final int rh = raw2.getHeight();
        final float scale = Math.min((float) maxDim / rw, (float) maxDim / rh);
        if (scale >= 1f) return raw2;
        final int targetW = Math.max(1, Math.round(rw * scale));
        final int targetH = Math.max(1, Math.round(rh * scale));
        final Bitmap scaled = Bitmap.createScaledBitmap(raw2, targetW, targetH, true);
        if (scaled != raw2) raw2.recycle();
        return scaled;
    }

    @Nullable
    private Thumbnail fetchThumbnail(final String imageUrl) {
        try {
            final Request request = new Request.Builder().url(imageUrl).get().build();
            try (final Response response = HTTP_CLIENT.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) return null;
                final byte[] raw =
                        readBytesCapped(response.body().byteStream(), IMAGE_BYTE_CAP);
                if (raw.length == 0) return null;
                final Bitmap bm = decodeAndScale(raw);
                if (bm == null) return null;
                final ByteArrayOutputStream out = new ByteArrayOutputStream();
                bm.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, out);
                final String b64 =
                        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                final Thumbnail t = new Thumbnail();
                t.base64 = b64;
                t.width = bm.getWidth();
                t.height = bm.getHeight();
                bm.recycle();
                return t;
            }
        } catch (final Exception e) {
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeAndScale(final byte[] raw) {
        // First decode bounds only to compute inSampleSize.
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        while (Math.max(w, h) / sample > THUMBNAIL_MAX_DIM * 2) sample *= 2;
        final BitmapFactory.Options decode = new BitmapFactory.Options();
        decode.inSampleSize = sample;
        final Bitmap raw2 = BitmapFactory.decodeByteArray(raw, 0, raw.length, decode);
        if (raw2 == null) return null;
        final int rw = raw2.getWidth();
        final int rh = raw2.getHeight();
        final float scale =
                Math.min((float) THUMBNAIL_MAX_DIM / rw, (float) THUMBNAIL_MAX_DIM / rh);
        if (scale >= 1f) return raw2;
        final int targetW = Math.max(1, Math.round(rw * scale));
        final int targetH = Math.max(1, Math.round(rh * scale));
        final Bitmap scaled = Bitmap.createScaledBitmap(raw2, targetW, targetH, true);
        if (scaled != raw2) raw2.recycle();
        return scaled;
    }

    private static byte[] readBytesCapped(final InputStream in, final int cap)
            throws IOException {
        final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        final byte[] tmp = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(tmp)) != -1) {
            if (total + n > cap) n = cap - total;
            if (n <= 0) break;
            buf.write(tmp, 0, n);
            total += n;
            if (total >= cap) break;
        }
        return buf.toByteArray();
    }

    private static String decodeHead(final byte[] htmlBytes) {
        // YouTube buries its OG meta tags ~640 KB into the watch page, so we
        // scan the entire downloaded buffer (capped upstream at HTML_BYTE_CAP).
        // </head>, when present, gives us a free early-cut on lighter pages.
        final String full =
                new String(htmlBytes, 0, htmlBytes.length, java.nio.charset.StandardCharsets.UTF_8);
        final int headEnd = full.indexOf("</head>");
        return headEnd >= 0 ? full.substring(0, headEnd + 7) : full;
    }

    private static class ParsedMeta {
        String title;
        String description;
        String siteName;
        String image;
        String type;
    }

    private static ParsedMeta parseHead(final String head) {
        final ParsedMeta out = new ParsedMeta();
        // Two regex passes: meta tags can have property=... before or after
        // content=... — try both orders.
        applyMetaMatches(META_TAG, head, out);
        applyMetaMatches(META_TAG_REVERSED, head, out);
        if (Strings.isNullOrEmpty(out.title)) {
            final Matcher m = TITLE_TAG.matcher(head);
            if (m.find()) {
                out.title = decodeEntities(m.group(1).trim());
            }
        }
        return out;
    }

    private static void applyMetaMatches(
            final Pattern p, final String head, final ParsedMeta out) {
        final Matcher m = p.matcher(head);
        while (m.find()) {
            // Group layout (both patterns): 1=open-quote, 2=first-attr-value,
            // 3=open-quote, 4=second-attr-value. META_TAG has property/name in
            // group 2 and content in group 4; META_TAG_REVERSED has them swapped.
            final String key;
            final String value;
            if (p == META_TAG) {
                key = nullSafeLower(m.group(2));
                value = decodeEntities(m.group(4));
            } else {
                key = nullSafeLower(m.group(4));
                value = decodeEntities(m.group(2));
            }
            switch (key) {
                case "og:title":
                case "twitter:title":
                case "name":
                    if (Strings.isNullOrEmpty(out.title)) out.title = value;
                    break;
                case "og:description":
                case "twitter:description":
                case "description":
                    if (Strings.isNullOrEmpty(out.description)) out.description = value;
                    break;
                case "og:site_name":
                case "application-name":
                    if (Strings.isNullOrEmpty(out.siteName)) out.siteName = value;
                    break;
                case "og:image":
                case "og:image:url":
                case "og:image:secure_url":
                case "twitter:image":
                case "twitter:image:src":
                case "image":
                    if (Strings.isNullOrEmpty(out.image)) out.image = value;
                    break;
                case "og:type":
                    if (Strings.isNullOrEmpty(out.type)) out.type = value;
                    break;
                default:
                    break;
            }
        }
    }

    private static String nullSafeLower(final String s) {
        return s == null ? "" : s.toLowerCase();
    }

    private static String decodeEntities(final String raw) {
        if (raw == null) return null;
        return Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    private static String absolutize(final String pageUrl, final String maybeRelative) {
        if (Strings.isNullOrEmpty(maybeRelative)) return maybeRelative;
        try {
            final java.net.URI base = java.net.URI.create(pageUrl);
            return base.resolve(maybeRelative).toString();
        } catch (final Exception e) {
            return maybeRelative;
        }
    }

    private static class Thumbnail {
        String base64;
        int width;
        int height;
    }
}
