package eu.siacs.conversations.ui.adapter;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.AsyncTask;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.RecyclerView;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ItemMediaPreviewBinding;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.ui.ConversationFragment;
import eu.siacs.conversations.ui.ShowLocationActivity;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.util.Attachment;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

public class MediaPreviewAdapter
        extends RecyclerView.Adapter<MediaPreviewAdapter.MediaPreviewViewHolder> {

    public static final String EXTRA_EDIT_INDEX = "edit_index";

    private final ArrayList<Attachment> mediaPreviews = new ArrayList<>();

    private final ConversationFragment conversationFragment;

    public MediaPreviewAdapter(final ConversationFragment fragment) {
        this.conversationFragment = fragment;
    }

    @NonNull
    @Override
    public MediaPreviewViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        final LayoutInflater layoutInflater = LayoutInflater.from(parent.getContext());
        ItemMediaPreviewBinding binding =
                DataBindingUtil.inflate(layoutInflater, R.layout.item_media_preview, parent, false);
        return new MediaPreviewViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull MediaPreviewViewHolder holder, int position) {
        final Context context = conversationFragment.getActivity();
        final Attachment attachment = mediaPreviews.get(position);
        if (attachment.renderThumbnail()) {
            ImageViewCompat.setImageTintList(holder.binding.mediaPreview, null);
            loadPreview(attachment, holder.binding.mediaPreview);
        } else {
            cancelPotentialWork(attachment, holder.binding.mediaPreview);
            MediaAdapter.renderPreview(attachment, holder.binding.mediaPreview);
        }
        holder.binding.deleteButton.setOnClickListener(
                v -> {
                    final int pos = holder.getBindingAdapterPosition();
                    if (pos < 0 || pos >= mediaPreviews.size()) return;
                    mediaPreviews.remove(pos);
                    notifyItemRemoved(pos);
                    conversationFragment.toggleInputMethod();
                });
        // Show edit button for images and videos — also make the preview tap open editor
        final String mime = attachment.getMime();
        if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
            final Runnable openEditor = () -> {
                final int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= mediaPreviews.size()) return;
                final Attachment current = mediaPreviews.get(pos);
                final android.net.Uri uri =
                        eu.siacs.conversations.persistance.FileBackend
                                .getUriForUri(context, current.getUri());
                if (current.getMime() != null && current.getMime().startsWith("video/")) {
                    final Intent editIntent = new Intent(context,
                            eu.siacs.conversations.ui.VideoEditorActivity.class);
                    editIntent.setData(uri);
                    editIntent.putExtra(EXTRA_EDIT_INDEX, pos);
                    editIntent.putExtra("edit_only", true);
                    conversationFragment.startActivityForResult(editIntent,
                            eu.siacs.conversations.ui.VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE);
                } else {
                    final Intent editIntent = new Intent(context,
                            eu.siacs.conversations.scribbles.ScribbleActivity.class);
                    editIntent.setData(uri);
                    editIntent.putExtra(EXTRA_EDIT_INDEX, pos);
                    editIntent.putExtra("edit_only", true);
                    conversationFragment.startActivityForResult(editIntent,
                            eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE);
                }
            };
            final android.view.View.OnLongClickListener previewLongClick = v -> {
                final int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= mediaPreviews.size()) return true;
                view(context, mediaPreviews.get(pos));
                return true;
            };
            holder.binding.editButton.setVisibility(android.view.View.VISIBLE);
            holder.binding.editButton.setOnClickListener(v -> openEditor.run());
            holder.binding.editButton.setOnLongClickListener(previewLongClick);
            holder.binding.mediaPreview.setOnClickListener(v -> openEditor.run());
            holder.binding.mediaPreview.setOnLongClickListener(previewLongClick);
            holder.binding.videoIndicator.setVisibility(
                    mime.startsWith("video/") ? android.view.View.VISIBLE : android.view.View.GONE);
        } else {
            holder.binding.editButton.setVisibility(android.view.View.GONE);
            holder.binding.editButton.setOnLongClickListener(null);
            holder.binding.videoIndicator.setVisibility(android.view.View.GONE);
            holder.binding.mediaPreview.setOnClickListener(v -> {
                final int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= mediaPreviews.size()) return;
                view(context, mediaPreviews.get(pos));
            });
            holder.binding.mediaPreview.setOnLongClickListener(null);
        }
    }

    private static void view(final Context context, final Attachment attachment) {
        final String mime = attachment.getMime();
        if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
            final String path = attachment.getUri().getPath();
            if (path != null && !path.isEmpty()) {
                final java.util.ArrayList<String> paths = new java.util.ArrayList<>();
                final java.util.ArrayList<String> mimes = new java.util.ArrayList<>();
                paths.add(new java.io.File(path).getAbsolutePath());
                mimes.add(mime);
                eu.siacs.conversations.ui.MediaViewerActivity.launchFromFiles(
                        context, paths, mimes, 0);
                return;
            }
        }
        final Intent view = new Intent(Intent.ACTION_VIEW);
        if (attachment.getType() == Attachment.Type.LOCATION) {
            view.setClass(context, ShowLocationActivity.class);
            view.setData(attachment.getUri());
        } else {
            final Uri uri = FileBackend.getUriForUri(context, attachment.getUri());
            view.setDataAndType(uri, attachment.getMime());
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            context.startActivity(view);
        } catch (final ActivityNotFoundException e) {
            Toast.makeText(context, R.string.no_application_found_to_open_file, Toast.LENGTH_SHORT)
                    .show();
        } catch (final SecurityException e) {
            Toast.makeText(
                            context,
                            R.string.sharing_application_not_grant_permission,
                            Toast.LENGTH_SHORT)
                    .show();
        }
    }

    public void addMediaPreviews(List<Attachment> attachments) {
        this.mediaPreviews.addAll(attachments);
        notifyDataSetChanged();
    }

    private void loadPreview(Attachment attachment, ImageView imageView) {
        if (cancelPotentialWork(attachment, imageView)) {
            XmppActivity activity = (XmppActivity) conversationFragment.getActivity();
            final Bitmap bm =
                    activity.xmppConnectionService
                            .getFileBackend()
                            .getPreviewForUri(
                                    attachment,
                                    Math.round(
                                            activity.getResources()
                                                    .getDimension(R.dimen.media_preview_size)),
                                    true,
                                    true);
            if (bm != null) {
                cancelPotentialWork(attachment, imageView);
                imageView.setImageBitmap(bm);
                imageView.setBackgroundColor(0x00000000);
            } else {
                imageView.setBackgroundColor(
                        ContextCompat.getColor(imageView.getContext(), R.color.gray_800));
                imageView.setImageDrawable(null);
                final BitmapWorkerTask task = new BitmapWorkerTask(imageView);
                final AsyncDrawable asyncDrawable =
                        new AsyncDrawable(
                                conversationFragment.getActivity().getResources(), null, task);
                imageView.setImageDrawable(asyncDrawable);
                try {
                    task.execute(attachment);
                } catch (final RejectedExecutionException ignored) {
                }
            }
        }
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
    public int getItemCount() {
        return mediaPreviews.size();
    }

    public boolean hasAttachments() {
        return !mediaPreviews.isEmpty();
    }

    public ArrayList<Attachment> getAttachments() {
        return mediaPreviews;
    }

    public void clearPreviews() {
        this.mediaPreviews.clear();
    }

    public void replacePreview(int index, Attachment attachment) {
        if (index >= 0 && index < mediaPreviews.size()) {
            mediaPreviews.set(index, attachment);
            notifyItemChanged(index);
        }
    }

    public static final class MediaPreviewViewHolder extends RecyclerView.ViewHolder {

        private final ItemMediaPreviewBinding binding;

        MediaPreviewViewHolder(ItemMediaPreviewBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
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

    private static class BitmapWorkerTask extends AsyncTask<Attachment, Void, Bitmap> {
        private final WeakReference<ImageView> imageViewReference;
        private Attachment attachment = null;

        BitmapWorkerTask(ImageView imageView) {
            imageViewReference = new WeakReference<>(imageView);
        }

        @Override
        protected Bitmap doInBackground(Attachment... params) {
            this.attachment = params[0];
            final XmppActivity activity = XmppActivity.find(imageViewReference);
            if (activity == null) {
                return null;
            }
            return activity.xmppConnectionService
                    .getFileBackend()
                    .getPreviewForUri(
                            this.attachment,
                            Math.round(
                                    activity.getResources()
                                            .getDimension(R.dimen.media_preview_size)),
                            false,
                            true);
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
