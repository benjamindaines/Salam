package eu.siacs.conversations.ui.util;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.AsyncTask;
import android.widget.ImageView;
import androidx.annotation.DimenRes;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.AvatarService;
import eu.siacs.conversations.ui.XmppActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class AvatarWorkerTask extends AsyncTask<AvatarService.Avatar, Void, Bitmap> {
    // ===== On-disk avatar bitmap cache =====
    // AvatarService's in-memory LruCache lives only for the process'
    // lifetime, so a force-close → reopen empties it: the first bind
    // of every chat row hits the cache-miss path and visibly
    // blank-then-fills (the "all avatars flicker" the user reported).
    // We persist each rendered bitmap as a tiny PNG keyed on a stable
    // identity hash of the avatar, so the next process can read it
    // back synchronously and seed the AsyncDrawable with the cached
    // bitmap — no blank state ever shows. The async generate still
    // runs in the background so the on-screen bitmap stays fresh.
    private static final String AVATAR_CACHE_DIR = "avatar-renders";
    private static final Executor DISK_WRITER = Executors.newSingleThreadExecutor();

    private final WeakReference<ImageView> imageViewReference;
    private AvatarService.Avatar avatar = null;
    private @DimenRes final int size;

    public AvatarWorkerTask(ImageView imageView, @DimenRes int size) {
        imageViewReference = new WeakReference<>(imageView);
        this.size = size;
    }

    @Override
    protected Bitmap doInBackground(AvatarService.Avatar... params) {
        this.avatar = params[0];
        final XmppActivity activity = XmppActivity.find(imageViewReference);
        if (activity == null) {
            return null;
        }
        return activity.avatarService()
                .get(avatar, (int) activity.getResources().getDimension(size), isCancelled());
    }

    @Override
    protected void onPostExecute(Bitmap bitmap) {
        if (bitmap != null && !isCancelled()) {
            final ImageView imageView = imageViewReference.get();
            if (imageView != null) {
                imageView.setImageBitmap(bitmap);
                imageView.setBackgroundColor(0x00000000);
                // Record the identity of the avatar currently shown so
                // a subsequent loadAvatar() for the same avatar can
                // suppress its blank-then-fill (see loadAvatar below).
                imageView.setTag(R.id.TAG_AVATAR_LOADED_KEY, this.avatar);
                // Persist for the next cold start.
                final Context ctx = imageView.getContext().getApplicationContext();
                final int sizePx = (int) imageView.getResources().getDimension(this.size);
                final AvatarService.Avatar a = this.avatar;
                DISK_WRITER.execute(() -> writeDiskCache(ctx, a, sizePx, bitmap));
            }
        }
    }

    public static boolean cancelPotentialWork(AvatarService.Avatar avatar, ImageView imageView) {
        final AvatarWorkerTask workerTask = getBitmapWorkerTask(imageView);

        if (workerTask != null) {
            final AvatarService.Avatar old = workerTask.avatar;
            if (old == null || avatar != old) {
                workerTask.cancel(true);
            } else {
                return false;
            }
        }
        return true;
    }

    public static AvatarWorkerTask getBitmapWorkerTask(ImageView imageView) {
        if (imageView != null) {
            final Drawable drawable = imageView.getDrawable();
            if (drawable instanceof AsyncDrawable asyncDrawable) {
                return asyncDrawable.getAvatarWorkerTask();
            }
        }
        return null;
    }

    public static void loadAvatar(
            final AvatarService.Avatar avatar,
            final ImageView imageView,
            final @DimenRes int size) {
        if (cancelPotentialWork(avatar, imageView)) {
            final XmppActivity activity = XmppActivity.find(imageView);
            if (activity == null) {
                return;
            }
            final int sizePx = (int) activity.getResources().getDimension(size);
            final Bitmap bm =
                    activity.avatarService().get(avatar, sizePx, true);
            setContentDescription(avatar, imageView);
            if (bm != null) {
                cancelPotentialWork(avatar, imageView);
                imageView.setImageBitmap(bm);
                imageView.setBackgroundColor(0x00000000);
                // Tag with the loaded identity so the next loadAvatar
                // for the same avatar can keep this bitmap visible
                // while a cache-miss async load is in flight.
                imageView.setTag(R.id.TAG_AVATAR_LOADED_KEY, avatar);
            } else {
                // Cache miss: an async decode is about to run. Pick a
                // bitmap to leave on screen during the async window so
                // the user never sees a blank flash. Priority order:
                //   1. Same-avatar bitmap already painted on this very
                //      ImageView (cleared-but-unchanged in-memory entry).
                //   2. Bitmap persisted to disk by a previous process
                //      run (the cold-start "all avatars flicker" case).
                //   3. Blank — only when the row genuinely shows a
                //      different avatar (recycled view) and no disk
                //      cache exists, so the previous avatar doesn't
                //      ghost the new contact.
                final Object loadedTag =
                        imageView.getTag(R.id.TAG_AVATAR_LOADED_KEY);
                final Bitmap current =
                        (imageView.getDrawable() instanceof BitmapDrawable bd)
                                ? bd.getBitmap()
                                : null;
                final boolean sameAvatarStillVisible =
                        loadedTag == avatar && current != null;
                final Bitmap diskCached = sameAvatarStillVisible
                        ? null
                        : readDiskCache(activity, avatar, sizePx);
                final Bitmap initial = sameAvatarStillVisible
                        ? current
                        : diskCached;
                if (initial == null) {
                    imageView.setBackgroundColor(avatar.getAvatarBackgroundColor());
                    imageView.setImageDrawable(null);
                } else {
                    imageView.setBackgroundColor(0x00000000);
                }
                final AvatarWorkerTask task = new AvatarWorkerTask(imageView, size);
                final AsyncDrawable asyncDrawable =
                        new AsyncDrawable(activity.getResources(), initial, task);
                imageView.setImageDrawable(asyncDrawable);
                if (initial != null) {
                    // Tag now so the disk-hit bitmap survives a
                    // re-bind in case another loadAvatar() races in
                    // before this task completes.
                    imageView.setTag(R.id.TAG_AVATAR_LOADED_KEY, avatar);
                }
                try {
                    task.execute(avatar);
                } catch (final RejectedExecutionException ignored) {
                }
            }
        }
    }

    private static void setContentDescription(
            final AvatarService.Avatar avatar, final ImageView imageView) {
        final Context context = imageView.getContext();
        if (avatar instanceof Account) {
            imageView.setContentDescription(context.getString(R.string.your_avatar));
        } else if (avatar instanceof Message m && m.getType() == Message.TYPE_STATUS) {
            imageView.setContentDescription(null);
            return;
        } else {
            imageView.setContentDescription(
                    context.getString(R.string.avatar_for_x, avatar.getDisplayName()));
        }
    }

    static class AsyncDrawable extends BitmapDrawable {
        private final WeakReference<AvatarWorkerTask> avatarWorkerTaskReference;

        AsyncDrawable(Resources res, Bitmap bitmap, AvatarWorkerTask workerTask) {
            super(res, bitmap);
            avatarWorkerTaskReference = new WeakReference<>(workerTask);
        }

        AvatarWorkerTask getAvatarWorkerTask() {
            return avatarWorkerTaskReference.get();
        }
    }

    // ===== Disk cache helpers =====

    /** Stable filename per (avatar identity, size). The identity comes
     *  from {@link AvatarService.Avatar#getDiskCacheIdentity()} so a
     *  1:1 {@code Conversation} and the bare-JID {@code Contact} it
     *  wraps map to the same PNG — otherwise the chat-list (Conversation)
     *  and the contact-details (Contact) surfaces would each cache the
     *  letter-fallback under a different filename and a stale entry
     *  written from one surface could persist on the other forever.
     *  Display name + background color stay in the key so a roster
     *  rename or theme-driven palette change naturally rolls onto a
     *  fresh file instead of repainting a stale tile. */
    private static File diskCacheFile(
            final Context context,
            final AvatarService.Avatar avatar,
            final int sizePx) {
        final File dir = new File(context.getCacheDir(), AVATAR_CACHE_DIR);
        if (!dir.exists()) dir.mkdirs();
        final String key = avatar.getDiskCacheIdentity()
                + "|" + avatar.getDisplayName()
                + "|" + avatar.getAvatarBackgroundColor()
                + "|" + sizePx;
        return new File(dir, sha1Hex(key) + ".png");
    }

    private static String sha1Hex(final String s) {
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-1");
            final byte[] hash = md.digest(s.getBytes("UTF-8"));
            final StringBuilder sb = new StringBuilder(hash.length * 2);
            for (final byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (final Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static Bitmap readDiskCache(
            final Context context,
            final AvatarService.Avatar avatar,
            final int sizePx) {
        try {
            final File file = diskCacheFile(context, avatar, sizePx);
            if (!file.isFile()) return null;
            final BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (final Exception e) {
            return null;
        }
    }

    private static void writeDiskCache(
            final Context context,
            final AvatarService.Avatar avatar,
            final int sizePx,
            final Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return;
        final File file;
        try {
            file = diskCacheFile(context, avatar, sizePx);
        } catch (final Exception e) {
            return;
        }
        // Tmp + rename so a process kill mid-write can't leave a
        // half-flushed PNG that future reads would mistake for valid.
        final File tmp = new File(file.getAbsolutePath() + ".tmp");
        try (final FileOutputStream out = new FileOutputStream(tmp)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (final Exception e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(file)) {
            file.delete();
            if (!tmp.renameTo(file)) tmp.delete();
        }
    }
}
