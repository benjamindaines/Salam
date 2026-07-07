package eu.siacs.conversations.utils;

import android.os.Build;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Allowlist of MIME types the in-app media editors can actually handle.
 *
 * <p>The previous routing logic was "any {@code image/*} except gif → image
 * editor; any {@code video/*} → video editor". That works for the common
 * cases but blows up on formats neither editor decodes — most visibly
 * {@code image/svg+xml}, which BitmapFactory returns {@code null} for, and
 * exotic video formats the {@code transcoder} library can't open. Those
 * files would land in the editor and either crash, render blank, or fail
 * silently.
 *
 * <p>An allowlist of formats we've verified each editor handles is safer
 * than a blocklist — every newly-encountered MIME defaults to "skip the
 * editor, treat as a plain attachment" instead of "try the editor and
 * hope for the best".
 */
public final class EditorSupport {

    /**
     * MIME types the image editor (ScribbleActivity → ImageEditorFragment)
     * can decode via BitmapFactory and re-encode as JPEG.
     *
     * <p>Notably excluded:
     * <ul>
     *   <li>{@code image/gif} — animation would be lost (re-encoded as
     *       static JPEG); the chat preview lets the user send the GIF
     *       as-is instead.
     *   <li>{@code image/svg+xml} — vector; BitmapFactory returns null.
     *   <li>{@code image/tiff}, {@code image/x-icon} — limited / no
     *       BitmapFactory support across Android versions.
     *   <li>{@code image/avif} — only Android 12+; revisit when min
     *       SDK rises.
     * </ul>
     */
    private static final Set<String> IMAGE_MIMES;
    static {
        final Set<String> s = new HashSet<>();
        s.add("image/jpeg");
        s.add("image/jpg");          // non-canonical alias some apps emit
        s.add("image/png");
        s.add("image/webp");
        s.add("image/heif");
        s.add("image/heic");
        s.add("image/bmp");
        s.add("image/x-ms-bmp");     // what MimeUtils canonicalizes .bmp to
        IMAGE_MIMES = Collections.unmodifiableSet(s);
    }

    /**
     * HEIF / HEIC need BitmapFactory's API 26+ HEIF decoder. On 23-25 the
     * decode returns null and the editor opens a blank canvas. Min SDK
     * is currently 23 so we have to gate at runtime.
     */
    private static final Set<String> HEIF_MIMES;
    static {
        final Set<String> s = new HashSet<>();
        s.add("image/heif");
        s.add("image/heic");
        HEIF_MIMES = Collections.unmodifiableSet(s);
    }

    /**
     * MIME types the video editor (VideoEditorActivity) can open with
     * MediaMetadataRetriever and re-encode via the transcoder library.
     *
     * <p>Notably excluded: {@code video/x-matroska} (.mkv),
     * {@code video/x-msvideo} (.avi), {@code video/x-ms-wmv} — codec
     * variety across files makes them unsafe to assume the transcoder
     * can open.
     */
    private static final Set<String> VIDEO_MIMES;
    static {
        final Set<String> s = new HashSet<>();
        s.add("video/mp4");
        s.add("video/3gpp");
        s.add("video/3gpp2");        // sister of 3gpp, same MediaCodec support
        s.add("video/quicktime");
        s.add("video/webm");
        VIDEO_MIMES = Collections.unmodifiableSet(s);
    }

    public static boolean canEditImage(final String mime) {
        if (mime == null) return false;
        final String lower = mime.toLowerCase(Locale.US);
        if (HEIF_MIMES.contains(lower)
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return false;
        }
        return IMAGE_MIMES.contains(lower);
    }

    public static boolean canEditVideo(final String mime) {
        return mime != null && VIDEO_MIMES.contains(mime.toLowerCase(Locale.US));
    }

    private EditorSupport() {}
}
