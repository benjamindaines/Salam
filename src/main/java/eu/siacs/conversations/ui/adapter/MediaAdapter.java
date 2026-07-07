package eu.siacs.conversations.ui.adapter;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.AsyncTask;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.DimenRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.widget.ImageViewCompat;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ItemMediaBinding;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.MediaViewerActivity;
import eu.siacs.conversations.ui.util.ViewUtil;
import eu.siacs.conversations.utils.MimeUtils;
import eu.siacs.conversations.worker.ExportBackupWorker;
import java.io.File;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;

public class MediaAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_MEDIA = 1;

    public static final List<String> DOCUMENT_MIMES =
            new ImmutableList.Builder<String>()
                    .add("application/pdf")
                    .add("text/x-tex")
                    .add("text/plain")
                    .addAll(MimeUtils.WORD_DOCUMENT_MIMES)
                    .build();
    public static final List<String> SPREAD_SHEET_MIMES =
            Arrays.asList(
                    "text/comma-separated-values",
                    "application/vnd.ms-excel",
                    "application/vnd.stardivision.calc",
                    "application/vnd.oasis.opendocument.spreadsheet",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    public static final List<String> SLIDE_SHOW_MIMES =
            Arrays.asList(
                    "application/vnd.ms-powerpoint",
                    "application/vnd.stardivision.impress",
                    "application/vnd.oasis.opendocument.presentation",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.openxmlformats-officedocument.presentationml.slideshow");

    public static final List<String> ARCHIVE_MIMES =
            Arrays.asList(
                    "application/x-7z-compressed",
                    "application/zip",
                    "application/rar",
                    "application/x-gtar",
                    "application/x-tar",
                    "application/gzip",
                    "application/x-gzip",
                    "application/x-bzip2",
                    "application/x-xz");
    public static final List<String> CODE_MIMES = Arrays.asList("text/html", "text/xml");

    public interface OnMediaClickListener {
        void onMediaClicked(int position, Attachment attachment);
    }

    public interface OnMediaLongClickListener {
        boolean onMediaLongClicked(int position, Attachment attachment, android.view.View view);
    }

    private final ArrayList<Attachment> attachments = new ArrayList<>();
    private final ArrayList<Attachment> allAttachments = new ArrayList<>();
    private final ArrayList<Object> items = new ArrayList<>(); // String (header) or Attachment

    private final XmppActivity activity;
    private OnMediaClickListener mediaClickListener;
    private OnMediaLongClickListener mediaLongClickListener;

    private int mediaSize = 0;
    private boolean showHeaders = true;

    public MediaAdapter(XmppActivity activity, @DimenRes int mediaSize) {
        this.activity = activity;
        this.mediaSize = Math.round(activity.getResources().getDimension(mediaSize));
    }

    public void setShowHeaders(boolean showHeaders) {
        this.showHeaders = showHeaders;
    }

    public void setOnMediaClickListener(OnMediaClickListener listener) {
        this.mediaClickListener = listener;
    }

    public void setOnMediaLongClickListener(OnMediaLongClickListener listener) {
        this.mediaLongClickListener = listener;
    }

    public static void setMediaSize(final RecyclerView recyclerView, final int mediaSize) {
        if (recyclerView.getAdapter() instanceof MediaAdapter mediaAdapter) {
            mediaAdapter.setMediaSize(mediaSize);
        }
    }

    public static @DrawableRes int getImageDrawable(final Attachment attachment) {
        if (attachment.getType() == Attachment.Type.LOCATION) {
            return R.drawable.ic_location_pin_48dp;
        } else if (attachment.getType() == Attachment.Type.RECORDING) {
            return R.drawable.ic_mic_48dp;
        } else {
            return getImageDrawable(attachment.getMime());
        }
    }

    private static @DrawableRes int getImageDrawable(final String mime) {
        if (Strings.isNullOrEmpty(mime)) {
            return R.drawable.ic_help_center_48dp;
        } else if (mime.equals("audio/x-m4b")) {
            return R.drawable.ic_play_lesson_48dp;
        } else if (mime.startsWith("audio/")) {
            return R.drawable.ic_headphones_48dp;
        } else if (mime.equals("text/calendar") || (mime.equals("text/x-vcalendar"))) {
            return R.drawable.ic_event_48dp;
        } else if (mime.equals("text/x-vcard")) {
            return R.drawable.ic_person_48dp;
        } else if (mime.equals("application/vnd.android.package-archive")) {
            return R.drawable.ic_adb_48dp;
        } else if (mime.equals("application/vnd.apple.pkpass")) {
            return R.drawable.ic_mobile_ticket_48dp;
        } else if (ARCHIVE_MIMES.contains(mime)) {
            return R.drawable.ic_archive_48dp;
        } else if (mime.equals("application/epub+zip")
                || mime.equals("application/vnd.amazon.mobi8-ebook")) {
            return R.drawable.ic_book_48dp;
        } else if (mime.equals(ExportBackupWorker.MIME_TYPE)) {
            return R.drawable.ic_backup_48dp;
        } else if (DOCUMENT_MIMES.contains(mime)) {
            return R.drawable.ic_description_48dp;
        } else if (SPREAD_SHEET_MIMES.contains(mime)) {
            return R.drawable.ic_table_48dp;
        } else if (SLIDE_SHOW_MIMES.contains(mime)) {
            return R.drawable.ic_slideshow_48dp;
        } else if (mime.equals("application/gpx+xml")) {
            return R.drawable.ic_tour_48dp;
        } else if (mime.startsWith("image/")) {
            return R.drawable.ic_image_48dp;
        } else if (mime.startsWith("video/")) {
            return R.drawable.ic_movie_48dp;
        } else if (CODE_MIMES.contains(mime)) {
            return R.drawable.ic_code_48dp;
        } else if (mime.equals("message/rfc822")) {
            return R.drawable.ic_email_48dp;
        } else if (Arrays.asList("application/x-pcapng", "application/vnd.tcpdump.pcap")
                .contains(mime)) {
            return R.drawable.ic_lan_24dp;
        } else {
            return R.drawable.ic_help_center_48dp;
        }
    }

    static void renderPreview(final Attachment attachment, final ImageView imageView) {
        ImageViewCompat.setImageTintList(
                imageView,
                ColorStateList.valueOf(
                        MaterialColors.getColor(
                                imageView, com.google.android.material.R.attr.colorOnSurface)));
        imageView.setImageResource(getImageDrawable(attachment));
        imageView.setBackgroundColor(
                MaterialColors.getColor(
                        imageView,
                        com.google.android.material.R.attr.colorSurfaceContainerHighest));
    }

    private static boolean cancelPotentialWork(Attachment attachment, ImageView imageView) {
        final BitmapWorkerTask bitmapWorkerTask = getBitmapWorkerTask(imageView);

        if (bitmapWorkerTask != null) {
            final Attachment oldAttachment = bitmapWorkerTask.attachment;
            if (oldAttachment == null || !oldAttachment.equals(attachment)) {
                bitmapWorkerTask.cancel(true);
            } else {
                return false;
            }
        }
        return true;
    }

    private static BitmapWorkerTask getBitmapWorkerTask(ImageView imageView) {
        if (imageView != null) {
            final Drawable drawable = imageView.getDrawable();
            if (drawable instanceof AsyncDrawable asyncDrawable) {
                return asyncDrawable.getBitmapWorkerTask();
            }
        }
        return null;
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position) instanceof String ? TYPE_HEADER : TYPE_MEDIA;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_HEADER) {
            final TextView tv = new TextView(parent.getContext());
            tv.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            final int pad = (int) (12 * parent.getContext().getResources().getDisplayMetrics().density);
            tv.setPadding(pad, pad, pad, (int) (4 * parent.getContext().getResources().getDisplayMetrics().density));
            tv.setTextAppearance(android.R.style.TextAppearance_Small);
            tv.setTextColor(MaterialColors.getColor((View) parent, androidx.appcompat.R.attr.colorPrimary));
            tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
            return new HeaderViewHolder(tv);
        }
        final LayoutInflater layoutInflater = LayoutInflater.from(parent.getContext());
        ItemMediaBinding binding =
                DataBindingUtil.inflate(layoutInflater, R.layout.item_media, parent, false);
        return new MediaViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof HeaderViewHolder hvh) {
            hvh.textView.setText((String) items.get(position));
            return;
        }
        final MediaViewHolder mvh = (MediaViewHolder) holder;
        final Attachment attachment = (Attachment) items.get(position);
        final int attachmentIndex = attachments.indexOf(attachment);
        if (attachment.renderThumbnail()) {
            loadPreview(attachment, mvh.binding.media);
        } else {
            cancelPotentialWork(attachment, mvh.binding.media);
            renderPreview(attachment, mvh.binding.media);
        }
        mvh.binding.getRoot().setOnClickListener(v -> {
            if (mediaClickListener != null) {
                mediaClickListener.onMediaClicked(attachmentIndex, attachment);
            } else {
                openMediaWithAllFiles(attachmentIndex, attachment);
            }
        });
        mvh.binding.getRoot().setOnLongClickListener(v -> {
            if (mediaLongClickListener != null) {
                return mediaLongClickListener.onMediaLongClicked(attachmentIndex, attachment, v);
            }
            return false;
        });
    }

    public void setAllAttachments(final List<Attachment> all) {
        this.allAttachments.clear();
        this.allAttachments.addAll(all);
    }

    private void openMediaWithAllFiles(int clickedIndex, Attachment clicked) {
        final String clickedMime = clicked.getMime();
        if (clickedMime == null
                || (!clickedMime.startsWith("image/") && !clickedMime.startsWith("video/"))) {
            ViewUtil.view(activity, clicked);
            return;
        }
        final List<Attachment> source = allAttachments.isEmpty() ? attachments : allAttachments;
        final ArrayList<String> paths = new ArrayList<>();
        final ArrayList<String> mimes = new ArrayList<>();
        int startPos = 0;
        for (int i = 0; i < source.size(); i++) {
            final Attachment a = source.get(i);
            final String mime = a.getMime();
            if (mime == null) continue;
            if (!mime.startsWith("image/") && !mime.startsWith("video/")) continue;
            final java.io.File file = resolveFile(a);
            if (file == null || !file.exists()) continue;
            if (a.getUuid() != null && a.getUuid().equals(clicked.getUuid())) {
                startPos = paths.size();
            }
            paths.add(file.getAbsolutePath());
            mimes.add(mime);
        }
        if (paths.isEmpty()) {
            ViewUtil.view(activity, clicked);
            return;
        }
        MediaViewerActivity.launchFromFiles(activity, paths, mimes, startPos);
    }

    private java.io.File resolveFile(Attachment attachment) {
        final String path = attachment.getUri() != null ? attachment.getUri().getPath() : null;
        if (path != null && !path.isEmpty()) {
            final java.io.File file = new java.io.File(path);
            if (file.exists()) return file;
        }
        return null;
    }

    public List<Attachment> getAttachments() {
        return attachments;
    }

    public void setAttachments(final List<Attachment> attachments) {
        if (isSameAttachments(attachments)) {
            return;
        }
        this.attachments.clear();
        this.attachments.addAll(attachments);
        rebuildItems();
        notifyDataSetChanged();
    }

    private boolean isSameAttachments(final List<Attachment> other) {
        if (this.attachments.size() != other.size()) {
            return false;
        }
        for (int i = 0; i < other.size(); i++) {
            if (!this.attachments.get(i).getUuid().equals(other.get(i).getUuid())) {
                return false;
            }
        }
        return true;
    }


    private void rebuildItems() {
        items.clear();
        long lastDay = -1;
        for (final Attachment a : attachments) {
            if (showHeaders) {
                final long ts = getTimestamp(a);
                if (lastDay < 0 || !isSameDay(lastDay, ts)) {
                    items.add(formatSectionDate(ts));
                    lastDay = ts;
                }
            }
            items.add(a);
        }
    }

    private void setMediaSize(int mediaSize) {
        this.mediaSize = mediaSize;
    }

    private void loadPreview(Attachment attachment, ImageView imageView) {
        final Bitmap bm =
                activity.xmppConnectionService
                        .getFileBackend()
                        .getPreviewForUri(attachment, mediaSize, true);
        if (bm != null) {
            cancelPotentialWork(attachment, imageView);
            imageView.setImageBitmap(bm);
            imageView.setBackgroundColor(Color.TRANSPARENT);
        } else if (cancelPotentialWork(attachment, imageView)) {
            final BitmapWorkerTask task = new BitmapWorkerTask(mediaSize, imageView);
            imageView.setTag(task);
            try {
                task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, attachment);
            } catch (final RejectedExecutionException ignored) {
            }
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    /** Call this after setting a GridLayoutManager to make headers span the full width. */
    public void configureSpanSizeLookup(final GridLayoutManager glm) {
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return getItemViewType(position) == TYPE_HEADER ? glm.getSpanCount() : 1;
            }
        });
    }

    private long getTimestamp(Attachment attachment) {
        if (attachment.getUri() != null && attachment.getUri().getPath() != null) {
            final File f = new File(attachment.getUri().getPath());
            if (f.exists()) return f.lastModified();
        }
        return 0;
    }

    private boolean isSameDay(long ts1, long ts2) {
        final Calendar c1 = Calendar.getInstance();
        final Calendar c2 = Calendar.getInstance();
        c1.setTimeInMillis(ts1);
        c2.setTimeInMillis(ts2);
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR)
                && c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR);
    }

    private String formatSectionDate(long timestamp) {
        if (timestamp == 0) return "";
        final Calendar now = Calendar.getInstance();
        final Calendar date = Calendar.getInstance();
        date.setTimeInMillis(timestamp);
        if (isSameDay(now.getTimeInMillis(), timestamp)) return "Today";
        now.add(Calendar.DAY_OF_YEAR, -1);
        if (isSameDay(now.getTimeInMillis(), timestamp)) return "Yesterday";
        return new SimpleDateFormat("MMMM d, yyyy", Locale.getDefault())
                .format(new Date(timestamp));
    }

    static class AsyncDrawable extends BitmapDrawable {
        private final WeakReference<BitmapWorkerTask> bitmapWorkerTaskReference;

        AsyncDrawable(Resources res, Bitmap bitmap, BitmapWorkerTask bitmapWorkerTask) {
            super(res, bitmap);
            bitmapWorkerTaskReference = new WeakReference<>(bitmapWorkerTask);
        }

        BitmapWorkerTask getBitmapWorkerTask() {
            return bitmapWorkerTaskReference.get();
        }
    }

    static class HeaderViewHolder extends RecyclerView.ViewHolder {
        final TextView textView;

        HeaderViewHolder(TextView tv) {
            super(tv);
            this.textView = tv;
        }
    }

    public static class MediaViewHolder extends RecyclerView.ViewHolder {

        private final ItemMediaBinding binding;

        MediaViewHolder(ItemMediaBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }

    private static class BitmapWorkerTask extends AsyncTask<Attachment, Void, Bitmap> {
        private final WeakReference<ImageView> imageViewReference;
        private Attachment attachment = null;
        private final int mediaSize;

        BitmapWorkerTask(int mediaSize, ImageView imageView) {
            this.mediaSize = mediaSize;
            imageViewReference = new WeakReference<>(imageView);
        }

        @Override
        protected Bitmap doInBackground(final Attachment... params) {
            this.attachment = params[0];
            final XmppActivity activity = XmppActivity.find(imageViewReference);
            if (activity == null) {
                return null;
            }
            return activity.xmppConnectionService
                    .getFileBackend()
                    .getPreviewForUri(this.attachment, mediaSize, false);
        }

        @Override
        protected void onPostExecute(Bitmap bitmap) {
            if (bitmap != null && !isCancelled()) {
                final ImageView imageView = imageViewReference.get();
                if (imageView != null) {
                    imageView.setImageBitmap(bitmap);
                    imageView.setBackgroundColor(0x00000000);
                }
            }
        }
    }
}
