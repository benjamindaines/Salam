package eu.siacs.conversations.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;
import androidx.viewpager.widget.PagerAdapter;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityMediaViewerBinding;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.utils.TimeFrameUtils;

public class MediaViewerActivity extends XmppActivity {

    public static final String EXTRA_CONVERSATION_UUID = "conversation_uuid";
    public static final String EXTRA_MESSAGE_UUID = "message_uuid";
    public static final String EXTRA_FROM_CHAT = "from_chat";

    // The chat bubble thumbnail the viewer was opened from. Hidden while the
    // viewer is up ("popped out") and used as the swipe-dismiss landing target.
    // The View reference is only for geometry; the bubble's hidden state is keyed
    // by message UUID so it survives the constant list re-binds while the viewer
    // is open (read receipts, presence, new messages) instead of flickering back.
    private static java.lang.ref.WeakReference<ImageView> sharedElement;
    private static String poppedOutUuid;

    public static void setSharedElement(final ImageView image, final String messageUuid) {
        sharedElement = image == null ? null : new java.lang.ref.WeakReference<>(image);
        poppedOutUuid = image == null ? null : messageUuid;
    }

    /** The UUID of the message whose bubble thumbnail must stay hidden, or null. */
    public static String getPoppedOutUuid() {
        return poppedOutUuid;
    }

    /** Abort a pending pop-out (the viewer won't open) and reveal the bubble. */
    public static void cancelSharedElement() {
        restoreSharedElement();
    }

    private static ImageView getSharedElement() {
        return sharedElement == null ? null : sharedElement.get();
    }

    private static void restoreSharedElement() {
        poppedOutUuid = null;
        final ImageView image = getSharedElement();
        if (image != null) {
            image.setVisibility(View.VISIBLE);
        }
        sharedElement = null;
    }

    private ActivityMediaViewerBinding binding;
    private final List<MediaItem> mediaItems = new ArrayList<>();
    private final java.util.Map<Integer, androidx.media3.exoplayer.ExoPlayer> activePlayers = new java.util.HashMap<>();
    private final java.util.Map<Integer, ImageView> activePlayOverlays = new java.util.HashMap<>();
    private final java.util.Map<Integer, ImageView> activePreviews = new java.util.HashMap<>();
    // Zoomable image per page — used to suppress swipe-to-dismiss while zoomed.
    private final java.util.Map<Integer, com.alexvasilkov.gestures.views.GestureImageView>
            activeImageViews = new java.util.HashMap<>();
    // Pinch-to-zoom/pan handler per video page — same swipe-to-dismiss suppression.
    private final java.util.Map<Integer, eu.siacs.conversations.ui.util.VideoZoomHelper>
            activeVideoZoom = new java.util.HashMap<>();
    private boolean loaded = false;
    private boolean newestFirst = false;
    private Message viewOnceTarget = null;
    private boolean viewOnceConsumed = false;
    private boolean autoPlayPending = false;
    private boolean controlsVisible = true;
    private static final float[] SPEED_OPTIONS = {0.5f, 1.0f, 1.5f, 2.0f};
    private int currentSpeedIndex = 1;
    private boolean isMuted = false;
    private long lastMediaNavTime;
    private static final long MEDIA_NAV_LOCK_MS = 425L;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private final Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            updateVideoProgress();
            progressHandler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Edge-to-edge
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_media_viewer);
        binding.rootFrame.setBackgroundColor(0xFF000000);

        // Driven by touch + hardware-key shortcuts; no view should take focus
        // (otherwise the first key press leaves touch mode and a control like the
        // seekbar gets auto-highlighted, and arrow keys move that highlight).
        final View contentRoot = findViewById(android.R.id.content);
        if (contentRoot instanceof ViewGroup vg) {
            vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        // Pad video controls above the navigation bar
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
                binding.videoControls, (v, insets) -> {
                    final var bars = insets.getInsets(
                            androidx.core.view.WindowInsetsCompat.Type.systemBars());
                    v.setPadding(v.getPaddingLeft(), v.getPaddingTop(),
                            v.getPaddingRight(), bars.bottom + 8);
                    return insets;
                });
        // Pad toolbar below the status bar
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
                binding.toolbar, (v, insets) -> {
                    final var bars = insets.getInsets(
                            androidx.core.view.WindowInsetsCompat.Type.systemBars());
                    v.setPadding(v.getPaddingLeft(), bars.top,
                            v.getPaddingRight(), v.getPaddingBottom());
                    return insets;
                });

        setSupportActionBar(binding.toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("");
        }
        binding.toolbar.setNavigationOnClickListener(v -> collapseIntoBubble());
        setupVideoControls();
        binding.videoControls.setOnTouchListener((v, event) -> {
            binding.viewPager.requestDisallowInterceptTouchEvent(true);
            return false;
        });
        binding.videoSeekbar.setOnTouchListener((v, event) -> {
            binding.viewPager.requestDisallowInterceptTouchEvent(
                    event.getActionMasked() != android.view.MotionEvent.ACTION_UP
                    && event.getActionMasked() != android.view.MotionEvent.ACTION_CANCEL);
            return false;
        });
        // Swipe down to dismiss (only when opened from chat)
        if (getIntent().getBooleanExtra(EXTRA_FROM_CHAT, false)) {
            setupSwipeToDismiss();
        }
        // Expand the image out of the chat bubble it was opened from.
        setupEnterTransition();
        // Intercept system back (3-button / gesture) so it collapses into the
        // bubble. onBackPressed() is bypassed app-wide via enableOnBackInvokedCallback.
        getOnBackPressedDispatcher().addCallback(
                this,
                new androidx.activity.OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        if (getSharedElement() != null) {
                            collapseIntoBubble();
                        } else {
                            setEnabled(false);
                            getOnBackPressedDispatcher().onBackPressed();
                        }
                    }
                });
    }

    private float swipeStartY;
    private float swipeStartX;
    private boolean swiping;
    private boolean swipeEnabled;
    private boolean swipeHorizontalLocked;
    private boolean swipeMultitouchUsed;

    private void setupSwipeToDismiss() {
        swipeEnabled = true;
    }

    /** True when the current page's media (image OR video) is zoomed in —
     *  swipe-to-dismiss is suppressed then so the drag pans instead of closing. */
    private boolean isCurrentMediaZoomed() {
        return isCurrentImageZoomed() || isCurrentVideoZoomed();
    }

    private boolean isCurrentVideoZoomed() {
        if (binding == null || binding.viewPager == null) {
            return false;
        }
        final var zoom = activeVideoZoom.get(binding.viewPager.getCurrentItem());
        return zoom != null && zoom.isZoomed();
    }

    /** True when the current page's image is zoomed in — swipe-to-dismiss is
     *  suppressed then so the drag pans the image instead of closing the viewer. */
    private boolean isCurrentImageZoomed() {
        if (binding == null || binding.viewPager == null) {
            return false;
        }
        final var imageView = activeImageViews.get(binding.viewPager.getCurrentItem());
        if (imageView == null) {
            return false;
        }
        try {
            // Compare to the FIT (min) zoom, not an absolute 1.0 — a small/large
            // image fits the screen at a zoom that may not be 1.0, so an absolute
            // threshold wrongly read "zoomed" at rest and blocked dismiss.
            final var controller = imageView.getController();
            final var state = controller.getState();
            final float fitZoom = controller.getStateController().getMinZoom(state);
            return fitZoom > 0f && state.getZoom() > fitZoom * 1.05f;
        } catch (final Throwable t) {
            // On any API/state issue, fall back to "not zoomed" so dismiss works.
            return false;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (!swipeEnabled) {
            return super.dispatchTouchEvent(event);
        }
        if (event.getPointerCount() > 1) {
            if (swiping) {
                resetSwipePosition();
            }
            swiping = false;
            swipeMultitouchUsed = true;
            return super.dispatchTouchEvent(event);
        }
        final float density = getResources().getDisplayMetrics().density;
        final float touchSlop = 20f * density;
        final float dismissThreshold = 200f * density;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                swipeStartY = event.getRawY();
                swipeStartX = event.getRawX();
                swiping = false;
                swipeHorizontalLocked = false;
                swipeMultitouchUsed = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (swipeMultitouchUsed) break;
                final float dx = event.getRawX() - swipeStartX;
                final float dy = event.getRawY() - swipeStartY;
                if (!swiping && !swipeHorizontalLocked) {
                    if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                        swipeHorizontalLocked = true;
                    } else if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 2f
                            && !isCurrentMediaZoomed()) {
                        // Don't start the swipe-to-dismiss while the media is
                        // zoomed — a downward drag then pans the content instead.
                        swiping = true;
                        swipeStartY = event.getRawY();
                    }
                }
                if (swiping) {
                    final float translation = event.getRawY() - swipeStartY;
                    applySwipeProgress(translation, dismissThreshold);
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (swiping) {
                    swiping = false;
                    final float finalTranslation = binding.viewPager.getTranslationY();
                    if (Math.abs(finalTranslation) > dismissThreshold) {
                        if (getSharedElement() != null) {
                            // Collapse the image down into its chat bubble.
                            collapseIntoBubble();
                        } else {
                            // No source bubble: slide the image off the nearest edge.
                            binding.toolbar.animate().alpha(0f).setDuration(200).start();
                            binding.videoControls.animate().alpha(0f).setDuration(200).start();
                            fadeBackgroundTo(0, 200);
                            final float screenHeight =
                                    getResources().getDisplayMetrics().heightPixels;
                            final float exitY = finalTranslation < 0 ? -screenHeight : screenHeight;
                            binding.viewPager.animate().translationY(exitY)
                                    .setDuration(200)
                                    .withEndAction(this::finish).start();
                        }
                    } else {
                        resetSwipePosition();
                    }
                    return true;
                }
                break;
        }
        return super.dispatchTouchEvent(event);
    }

    // Collapse the image back into its chat bubble (used by the back arrow, the
    // system back button, and the swipe-dismiss gesture), then finish.
    private void collapseIntoBubble() {
        final ImageView source = getSharedElement();
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            finish();
            return;
        }
        binding.toolbar.animate().alpha(0f).setDuration(220).start();
        binding.videoControls.animate().alpha(0f).setDuration(220).start();
        fadeBackgroundTo(0, 220);
        animateIntoBubble(source);
    }

    @Override
    public void finish() {
        restoreSharedElement();
        super.finish();
        overridePendingTransition(0, 0);
    }

    private void resetSwipePosition() {
        binding.viewPager.animate().translationY(0).setDuration(150).start();
        binding.toolbar.animate().alpha(1f).setDuration(150).start();
        binding.videoControls.animate().alpha(1f).setDuration(150).start();
        fadeBackgroundTo(255, 150);
    }

    // While dragging: move only the image, fade the toolbar/controls and the
    // black background proportionally to how far the swipe has progressed.
    private void applySwipeProgress(float translation, float dismissThreshold) {
        final float progress = Math.min(1f, Math.abs(translation) / dismissThreshold);
        final float alpha = 1f - progress;
        binding.viewPager.setTranslationY(translation);
        binding.toolbar.setAlpha(alpha);
        binding.videoControls.setAlpha(alpha);
        // Fade the black background over a longer drag than the dismiss itself so
        // it clears gradually; the dismiss/snap-back animation finishes it.
        final float backgroundProgress = Math.min(
                1f, Math.abs(translation) / (dismissThreshold * BACKGROUND_FADE_DISTANCE));
        final android.graphics.drawable.Drawable bg = binding.rootFrame.getBackground();
        if (bg != null) {
            bg.setAlpha((int) (255 * (1f - backgroundProgress)));
        }
    }

    // Distance over which the background fades to fully transparent, as a multiple
    // of the dismiss threshold. Higher = more drag needed before it clears.
    private static final float BACKGROUND_FADE_DISTANCE = 2.5f;

    // Reverse of animateIntoBubble: start the image collapsed at the bubble and
    // expand it out to fullscreen so it feels like it pops out of the chat.
    private void setupEnterTransition() {
        final ImageView source = getSharedElement();
        if (source == null) {
            return;
        }
        // Hold the chrome and black background hidden until the image expands.
        final android.graphics.drawable.Drawable bg = binding.rootFrame.getBackground();
        if (bg != null) {
            bg.setAlpha(0);
        }
        binding.toolbar.setAlpha(0f);
        binding.videoControls.setAlpha(0f);
        // Run once the pager has been laid out, before the first frame is drawn,
        // so the very first frame already shows the image at bubble size.
        binding.viewPager.getViewTreeObserver().addOnPreDrawListener(
                new android.view.ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        binding.viewPager.getViewTreeObserver().removeOnPreDrawListener(this);
                        animateFromBubble(source);
                        return true;
                    }
                });
    }

    private void animateFromBubble(final ImageView source) {
        if (source.getWidth() <= 0 || binding.viewPager.getWidth() <= 0) {
            // Can't measure the bubble; just reveal everything.
            binding.toolbar.setAlpha(1f);
            binding.videoControls.setAlpha(1f);
            final android.graphics.drawable.Drawable bg = binding.rootFrame.getBackground();
            if (bg != null) {
                bg.setAlpha(255);
            }
            return;
        }
        final int[] sourceLoc = new int[2];
        source.getLocationOnScreen(sourceLoc);
        final float bubbleCenterX = sourceLoc[0] + source.getWidth() / 2f;
        final float bubbleCenterY = sourceLoc[1] + source.getHeight() / 2f;

        final int[] pagerLoc = new int[2];
        binding.viewPager.getLocationOnScreen(pagerLoc);
        final float pagerCenterX = pagerLoc[0] + binding.viewPager.getWidth() / 2f;
        final float pagerCenterY = pagerLoc[1] + binding.viewPager.getHeight() / 2f;

        final float scale = (float) source.getWidth() / binding.viewPager.getWidth();

        // Start collapsed at the bubble...
        binding.viewPager.setTranslationX(bubbleCenterX - pagerCenterX);
        binding.viewPager.setTranslationY(bubbleCenterY - pagerCenterY);
        binding.viewPager.setScaleX(scale);
        binding.viewPager.setScaleY(scale);

        // ...then expand to fullscreen while the chrome and background fade in.
        binding.viewPager.animate()
                .translationX(0f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220)
                .start();
        binding.toolbar.animate().alpha(1f).setDuration(220).start();
        binding.videoControls.animate().alpha(1f).setDuration(220).start();
        fadeBackgroundTo(255, 220);
    }

    // Shrink the full-screen image down into the on-screen position and size of
    // the chat bubble thumbnail it was opened from, then finish (which restores
    // the bubble image so the hand-off looks seamless).
    private void animateIntoBubble(final ImageView source) {
        final int[] sourceLoc = new int[2];
        source.getLocationOnScreen(sourceLoc);
        final float bubbleCenterX = sourceLoc[0] + source.getWidth() / 2f;
        final float bubbleCenterY = sourceLoc[1] + source.getHeight() / 2f;

        final int[] pagerLoc = new int[2];
        binding.viewPager.getLocationOnScreen(pagerLoc);
        // Strip the current swipe translation to get the pager's resting origin.
        final float pagerRestLeft = pagerLoc[0] - binding.viewPager.getTranslationX();
        final float pagerRestTop = pagerLoc[1] - binding.viewPager.getTranslationY();
        final float pagerCenterX = pagerRestLeft + binding.viewPager.getWidth() / 2f;
        final float pagerCenterY = pagerRestTop + binding.viewPager.getHeight() / 2f;

        final float scale = binding.viewPager.getWidth() > 0
                ? (float) source.getWidth() / binding.viewPager.getWidth()
                : 0.2f;

        binding.viewPager.animate()
                .translationX(bubbleCenterX - pagerCenterX)
                .translationY(bubbleCenterY - pagerCenterY)
                .scaleX(scale)
                .scaleY(scale)
                .alpha(0f)
                .setDuration(220)
                .withEndAction(this::finish)
                .start();
    }

    private void fadeBackgroundTo(int targetAlpha, long duration) {
        final android.graphics.drawable.Drawable bg = binding.rootFrame.getBackground();
        if (bg == null) {
            return;
        }
        final android.animation.ValueAnimator animator =
                android.animation.ValueAnimator.ofInt(bg.getAlpha(), targetAlpha);
        animator.setDuration(duration);
        animator.addUpdateListener(
                anim -> bg.setAlpha((int) anim.getAnimatedValue()));
        animator.start();
    }

    @Override
    public void onPause() {
        super.onPause();
        progressHandler.removeCallbacks(progressUpdater);
        progressHandler.removeCallbacks(autoHideControls);
        for (final var player : activePlayers.values()) {
            if (player.isPlaying()) {
                player.setPlayWhenReady(false);
            }
        }
    }

    @Override
    protected void onDestroy() {
        progressHandler.removeCallbacks(progressUpdater);
        progressHandler.removeCallbacks(autoHideControls);
        for (final var player : activePlayers.values()) {
            player.release();
        }
        activePlayers.clear();
        activePlayOverlays.clear();
        activePreviews.clear();
        consumeViewOnceIfNeeded();
        super.onDestroy();
    }

    /**
     * Closing a view-once viewer spends the media: record the consumption in
     * the per-JID ledger, wipe the local bytes, and tombstone the bubble.
     * Runs at most once; the activity disables config-change recreation, so
     * onDestroy is a reliable single close signal.
     */
    private void consumeViewOnceIfNeeded() {
        if (viewOnceConsumed || viewOnceTarget == null) return;
        if (xmppConnectionService == null) return;
        viewOnceConsumed = true;
        xmppConnectionService.consumeViewOnceMedia(viewOnceTarget);
    }

    @Override
    public boolean onCreateOptionsMenu(android.view.Menu menu) {
        getMenuInflater().inflate(R.menu.media_viewer, menu);
        for (int i = 0; i < menu.size(); i++) {
            final var icon = menu.getItem(i).getIcon();
            if (icon != null) icon.setTint(0xFFFFFFFF);
        }
        // The overflow (kebab) icon is the toolbar's own drawable, not a menu
        // item, so the loop above misses it — it otherwise keeps the theme's
        // dark tint in light mode. Force it white to match the action icons over
        // the viewer's dark backdrop.
        final var overflow = binding.toolbar.getOverflowIcon();
        if (overflow != null) {
            final var tinted = overflow.mutate();
            tinted.setTint(0xFFFFFFFF);
            binding.toolbar.setOverflowIcon(tinted);
        }
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(android.view.Menu menu) {
        final int pos = binding.viewPager.getCurrentItem();
        final boolean hasItem = pos >= 0 && pos < mediaItems.size();
        final MediaItem current = hasItem ? mediaItems.get(pos) : null;
        final String mime = current != null ? current.mime : null;
        final boolean isImage = mime != null && mime.startsWith("image/");
        final boolean isVideo = mime != null && mime.startsWith("video/");
        final boolean isGif = "image/gif".equals(mime);
        // View-once: the media is one-time and must not leave the viewer.
        // Strip every action that would copy, re-send, or navigate to it
        // (forward, reply, edit, share, info, jump-to-chat) — keep only rotate.
        if (viewOnceTarget != null) {
            for (int i = 0; i < menu.size(); i++) {
                final var item = menu.getItem(i);
                item.setVisible(item.getItemId() == R.id.action_rotate && isImage);
            }
            return super.onPrepareOptionsMenu(menu);
        }
        final boolean hasConversation = hasOriginatingConversation();
        final boolean hasMessageUuid = current != null
                && current.uuid != null && !current.uuid.isEmpty();
        final var editItem = menu.findItem(R.id.action_edit);
        if (editItem != null) {
            // Scribble/VideoEditor support only static images and video.
            editItem.setVisible(((isImage && !isGif) || isVideo) && hasConversation);
        }
        final var rotateItem = menu.findItem(R.id.action_rotate);
        if (rotateItem != null) {
            rotateItem.setVisible(isImage);
        }
        final var replyItem = menu.findItem(R.id.action_reply);
        if (replyItem != null) {
            replyItem.setVisible(hasConversation && hasMessageUuid);
        }
        final var forwardItem = menu.findItem(R.id.action_forward);
        if (forwardItem != null) {
            forwardItem.setVisible(hasItem);
        }
        final var jumpItem = menu.findItem(R.id.action_jump_to_chat);
        if (jumpItem != null) {
            jumpItem.setVisible(hasConversation && hasMessageUuid);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull android.view.MenuItem item) {
        final int id = item.getItemId();
        if (id == R.id.action_share) {
            shareCurrentMedia();
            return true;
        } else if (id == R.id.action_info) {
            showMediaInfo();
            return true;
        } else if (id == R.id.action_edit) {
            editCurrentMedia();
            return true;
        } else if (id == R.id.action_rotate) {
            rotateCurrentImage(90);
            return true;
        } else if (id == R.id.action_reply) {
            replyToCurrentMedia();
            return true;
        } else if (id == R.id.action_forward) {
            forwardCurrentMedia();
            return true;
        } else if (id == R.id.action_jump_to_chat) {
            final int pos = binding.viewPager.getCurrentItem();
            if (pos >= 0 && pos < mediaItems.size()) {
                final String uuid = mediaItems.get(pos).uuid;
                if (uuid != null && !uuid.isEmpty()) jumpToChat(uuid);
            }
            return true;
        } else if (id == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /**
     * Hardware-keyboard shortcuts. Common to photos and videos: r reply,
     * f forward, e edit, j jump-to-chat, i info; Left/Right navigate between
     * media (debounced like tab swipes). Video adds Space/Enter play-pause,
     * m mute, p playback speed. Arrow keys never highlight a control. View-once
     * media is restricted (no reply/forward/edit/jump/info/navigation), matching
     * onPrepareOptionsMenu.
     */
    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event);
        }
        final int keyCode = event.getKeyCode();
        final int pos = binding.viewPager.getCurrentItem();
        final boolean hasItem = pos >= 0 && pos < mediaItems.size();
        final boolean isVideo = hasItem && mediaItems.get(pos).mime != null
                && mediaItems.get(pos).mime.startsWith("video/");
        final boolean restricted = viewOnceTarget != null;
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                return true; // swallow — no highlight, no action
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                if (!restricted) navigateMedia(-1);
                return true;
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!restricted) navigateMedia(1);
                return true;
            case android.view.KeyEvent.KEYCODE_R:
                if (!restricted) replyToCurrentMedia();
                return true;
            case android.view.KeyEvent.KEYCODE_F:
                if (!restricted) forwardCurrentMedia();
                return true;
            case android.view.KeyEvent.KEYCODE_E:
                if (!restricted) editCurrentMedia();
                return true;
            case android.view.KeyEvent.KEYCODE_J:
                if (!restricted && hasItem) {
                    final String uuid = mediaItems.get(pos).uuid;
                    if (uuid != null && !uuid.isEmpty()) jumpToChat(uuid);
                }
                return true;
            case android.view.KeyEvent.KEYCODE_I:
                if (!restricted) showMediaInfo();
                return true;
            case android.view.KeyEvent.KEYCODE_O:
                // Rotate the current image 90° (no-op on video/GIF — guarded inside).
                if (!restricted) rotateCurrentImage(90);
                return true;
        }
        if (isVideo) {
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_SPACE:
                case android.view.KeyEvent.KEYCODE_ENTER:
                case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
                case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                    togglePlayPause();
                    return true;
                case android.view.KeyEvent.KEYCODE_M:
                    binding.btnMute.performClick();
                    return true;
                case android.view.KeyEvent.KEYCODE_P:
                    binding.videoSpeed.performClick();
                    return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** Step between media items (like a horizontal swipe), debounced so a held
     *  arrow key doesn't race through the gallery. */
    private void navigateMedia(final int delta) {
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - lastMediaNavTime < MEDIA_NAV_LOCK_MS) return;
        final int next = binding.viewPager.getCurrentItem() + delta;
        if (next < 0 || next >= mediaItems.size()) return;
        lastMediaNavTime = now;
        binding.viewPager.setCurrentItem(next, true);
    }

    private void replyToCurrentMedia() {
        final int pos = binding.viewPager.getCurrentItem();
        if (pos < 0 || pos >= mediaItems.size()) return;
        final MediaItem item = mediaItems.get(pos);
        if (item.uuid == null || item.uuid.isEmpty()) return;
        final Conversation conversation = resolveOriginatingConversation();
        if (conversation == null) return;
        final Intent navIntent = new Intent(this, ConversationsActivity.class);
        navIntent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
        navIntent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, conversation.getUuid());
        navIntent.putExtra(ConversationsActivity.EXTRA_REPLY_TO_MESSAGE, item.uuid);
        navIntent.setFlags(navIntent.getFlags() | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(navIntent);
        finish();
    }

    private void forwardCurrentMedia() {
        final int pos = binding.viewPager.getCurrentItem();
        if (pos < 0 || pos >= mediaItems.size()) return;
        final MediaItem item = mediaItems.get(pos);
        final java.util.ArrayList<Uri> fileUris = new java.util.ArrayList<>();
        final java.util.ArrayList<String> fileMimes = new java.util.ArrayList<>();
        fileUris.add(Uri.fromFile(item.file));
        fileMimes.add(item.mime != null ? item.mime : "application/octet-stream");
        final Intent fwdIntent = new Intent(this, ForwardActivity.class);
        fwdIntent.putParcelableArrayListExtra(ForwardActivity.EXTRA_FORWARD_FILES, fileUris);
        fwdIntent.putStringArrayListExtra(ForwardActivity.EXTRA_FORWARD_MIMES, fileMimes);
        fwdIntent.putStringArrayListExtra(ForwardActivity.EXTRA_FORWARD_BODIES,
                new java.util.ArrayList<>());
        final Conversation conversation = resolveOriginatingConversation();
        if (conversation != null) {
            fwdIntent.putExtra(ForwardActivity.EXTRA_ACCOUNT,
                    conversation.getAccount().getJid().asBareJid().toString());
        }
        startActivity(fwdIntent);
    }

    private void editCurrentMedia() {
        final int pos = binding.viewPager.getCurrentItem();
        if (pos < 0 || pos >= mediaItems.size()) return;
        final MediaItem item = mediaItems.get(pos);
        final boolean isVideo = item.mime.startsWith("video/");
        final boolean isImage = item.mime.startsWith("image/") && !"image/gif".equals(item.mime);
        if (!isVideo && !isImage) return;
        try {
            final Uri uri = FileBackend.getUriForFile(this, item.file);
            delegateUriPermissionsToService(uri);
            final Intent intent;
            final int requestCode;
            if (isVideo) {
                intent = new Intent(this, VideoEditorActivity.class);
                requestCode = VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE;
            } else {
                intent = new Intent(this,
                        eu.siacs.conversations.scribbles.ScribbleActivity.class);
                requestCode = eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE;
            }
            intent.setData(uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, requestCode);
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not launch editor", e);
        }
    }

    private Uri pendingEditedUri;
    private boolean pendingEditedAsImage;
    private boolean pendingEditedSendDirectly;

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
            @androidx.annotation.Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final boolean fromScribble =
                requestCode == eu.siacs.conversations.scribbles.ScribbleActivity.SCRIBBLE_REQUEST_CODE;
        final boolean fromVideoEditor =
                requestCode == VideoEditorActivity.VIDEO_EDITOR_REQUEST_CODE;
        if (!fromScribble && !fromVideoEditor) return;
        pendingEditedUri = data.getData();
        pendingEditedAsImage = fromScribble;
        pendingEditedSendDirectly = data.getBooleanExtra("send_directly", false);
        deliverPendingEditedMedia();
    }

    private void deliverPendingEditedMedia() {
        if (pendingEditedUri == null) return;
        if (xmppConnectionService == null) return;
        final Conversation conversation = resolveOriginatingConversation();
        if (conversation == null) {
            Log.w(Config.LOGTAG, "MediaViewer: no originating conversation for edited media");
            pendingEditedUri = null;
            return;
        }
        final Uri uri = pendingEditedUri;
        final boolean sendDirectly = pendingEditedSendDirectly;
        final boolean asImage = pendingEditedAsImage;
        pendingEditedUri = null;
        delegateUriPermissionsToService(uri);
        if (sendDirectly) {
            android.widget.Toast.makeText(this,
                    asImage ? R.string.preparing_image : R.string.preparing_file,
                    android.widget.Toast.LENGTH_SHORT).show();
            if (asImage) {
                xmppConnectionService.attachImageToConversation(conversation, uri, null);
            } else {
                xmppConnectionService.attachFileToConversation(conversation, uri, null);
            }
            openConversationAndFinish(conversation.getUuid(), null, null);
        } else {
            // Attach (no send): hand the URI to the chat as a pending
            // attachment so it shows up in the media preview, exactly like
            // ShareWithActivity does when a user shares into a conversation.
            // ConversationFragment.cleanUris() rejects any file:// URI as
            // "dangerous" — the editor returns Uri.fromFile(...), so we
            // re-expose the cached file through FileProvider as content://
            // before forwarding it.
            final Uri shareUri = toShareableUri(uri);
            final java.util.ArrayList<Uri> uris = new java.util.ArrayList<>();
            uris.add(shareUri);
            final String type = asImage ? "image/*" : "video/*";
            openConversationAndFinish(conversation.getUuid(), uris, type);
        }
    }

    private Uri toShareableUri(final Uri uri) {
        if (uri == null) return null;
        if (!"file".equals(uri.getScheme())) return uri;
        final String path = uri.getPath();
        if (path == null) return uri;
        try {
            return FileBackend.getUriForFile(this, new File(path));
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not wrap edited file in FileProvider", e);
            return uri;
        }
    }

    private void openConversationAndFinish(final String conversationUuid,
            @androidx.annotation.Nullable final java.util.ArrayList<Uri> attachUris,
            @androidx.annotation.Nullable final String attachType) {
        final Intent navIntent = new Intent(this, ConversationsActivity.class);
        navIntent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, conversationUuid);
        if (attachUris != null && !attachUris.isEmpty()) {
            navIntent.setAction(Intent.ACTION_SEND_MULTIPLE);
            navIntent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, attachUris);
            navIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (attachType != null) {
                navIntent.putExtra(ConversationsActivity.EXTRA_TYPE, attachType);
            }
            // Already edited — don't make the chat re-open Scribble/VideoEditor.
            navIntent.putExtra(ConversationsActivity.EXTRA_SKIP_EDITOR, true);
        } else {
            navIntent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
        }
        navIntent.setFlags(navIntent.getFlags() | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(navIntent);
        finish();
    }

    private boolean hasOriginatingConversation() {
        final Intent intent = getIntent();
        if (intent == null) return false;
        if (intent.getStringExtra(EXTRA_CONVERSATION_UUID) != null) return true;
        return intent.getStringExtra(EXTRA_ACCOUNT) != null
                && intent.getStringExtra(EXTRA_JID) != null;
    }

    private Conversation resolveOriginatingConversation() {
        if (xmppConnectionService == null) return null;
        final Intent intent = getIntent();
        if (intent == null) return null;
        final String conversationUuid = intent.getStringExtra(EXTRA_CONVERSATION_UUID);
        if (conversationUuid != null) {
            return xmppConnectionService.findConversationByUuid(conversationUuid);
        }
        final String account = intent.getStringExtra(EXTRA_ACCOUNT);
        final String jid = intent.getStringExtra(EXTRA_JID);
        if (account == null || jid == null) return null;
        final var acc = xmppConnectionService.findAccountByUuid(account);
        if (acc == null) return null;
        try {
            return xmppConnectionService.find(acc, eu.siacs.conversations.xmpp.Jid.of(jid));
        } catch (final Exception e) {
            return null;
        }
    }

    private void shareCurrentMedia() {
        final int pos = binding.viewPager.getCurrentItem();
        if (pos < 0 || pos >= mediaItems.size()) return;
        final MediaItem item = mediaItems.get(pos);
        try {
            final Uri uri = FileBackend.getUriForFile(this, item.file);
            final Intent shareIntent = new Intent(Intent.ACTION_SEND);
            shareIntent.setType(item.mime);
            shareIntent.putExtra(Intent.EXTRA_STREAM, uri);
            shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share)));
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not share media", e);
        }
    }

    private void rotateCurrentImage(final int degrees) {
        final int pos = binding.viewPager.getCurrentItem();
        if (pos < 0 || pos >= mediaItems.size()) return;
        final MediaItem item = mediaItems.get(pos);
        if (!item.mime.startsWith("image/")) return;

        final View page = findCurrentPage();
        if (page == null) return;
        final com.alexvasilkov.gestures.views.GestureImageView gestureView = findGestureImageView(page);
        if (gestureView == null) return;

        // Extract bitmap from whatever drawable type Glide set
        final android.graphics.drawable.Drawable drawable = gestureView.getDrawable();
        if (drawable == null) return;
        final Bitmap current;
        if (drawable instanceof android.graphics.drawable.BitmapDrawable bd) {
            current = bd.getBitmap();
        } else {
            current = Bitmap.createBitmap(
                    drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight(),
                    Bitmap.Config.ARGB_8888);
            final android.graphics.Canvas canvas = new android.graphics.Canvas(current);
            drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
            drawable.draw(canvas);
        }
        if (current == null || current.isRecycled()) return;

        final android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.postRotate(degrees);
        final Bitmap rotated = Bitmap.createBitmap(
                current, 0, 0, current.getWidth(), current.getHeight(), matrix, true);
        gestureView.setImageBitmap(rotated);
        gestureView.getController().resetState();
    }

    private void showMediaInfo() {
        final int pos = binding.viewPager.getCurrentItem();
        if (pos < 0 || pos >= mediaItems.size()) return;
        final MediaItem item = mediaItems.get(pos);

        final float density = getResources().getDisplayMetrics().density;
        final int pad = (int) (16 * density);
        final int rowPad = (int) (4 * density);

        final android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.setPadding(pad, pad, pad, 0);

        // Helper to add a property row
        final java.util.function.BiConsumer<String, String> addRow = (label, value) -> {
            if (value == null || value.isEmpty()) return;
            final android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setPadding(0, rowPad, 0, rowPad);

            final android.widget.TextView labelView = new android.widget.TextView(this);
            labelView.setText(label);
            labelView.setTypeface(null, android.graphics.Typeface.BOLD);
            labelView.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                    (int) (100 * density), android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

            final android.widget.TextView valueView = new android.widget.TextView(this);
            valueView.setText(value);
            valueView.setTextIsSelectable(true);
            valueView.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            row.addView(labelView);
            row.addView(valueView);
            layout.addView(row);
        };

        addRow.accept("Name", item.file.getName());
        addRow.accept("Path", item.file.getParent());
        addRow.accept("Size", android.text.format.Formatter.formatFileSize(this, item.file.length()));
        addRow.accept("Type", item.mime);

        final long modified = item.file.lastModified();
        if (modified > 0) {
            addRow.accept("Date", java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(modified)));
        }

        if (item.mime.startsWith("image/")) {
            try {
                final BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(item.file.getAbsolutePath(), opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    addRow.accept("Resolution", opts.outWidth + " × " + opts.outHeight);
                }
            } catch (final Exception ignored) {}
        }

        if (item.mime.startsWith("video/")) {
            try {
                final android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
                retriever.setDataSource(item.file.getAbsolutePath());
                final String duration = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                final String width = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                final String height = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                retriever.release();
                if (width != null && height != null) {
                    addRow.accept("Resolution", width + " × " + height);
                }
                if (duration != null) {
                    addRow.accept("Duration", TimeFrameUtils.formatElapsedTime(Long.parseLong(duration), false));
                }
            } catch (final Exception ignored) {}
        }

        final androidx.appcompat.app.AlertDialog dialog =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.media_info_title)
                        .setView(layout)
                        .setPositiveButton(android.R.string.ok, null)
                        .create();
        // Highlight OK so it's keyboard-ready (the selectable info rows would
        // otherwise grab initial focus in non-touch mode).
        dialog.setOnShowListener(d -> {
            final var ok = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            if (ok != null) {
                ok.requestFocus();
            }
        });
        dialog.show();
    }

    private void jumpToChat(final String messageUuid) {
        final Intent intent = getIntent();
        String conversationUuid = intent.getStringExtra(EXTRA_CONVERSATION_UUID);
        if (conversationUuid == null && xmppConnectionService != null) {
            final String account = intent.getStringExtra(EXTRA_ACCOUNT);
            final String jid = intent.getStringExtra(EXTRA_JID);
            if (account != null && jid != null) {
                final var acc = xmppConnectionService.findAccountByUuid(account);
                if (acc != null) {
                    final var conv = xmppConnectionService.find(acc, eu.siacs.conversations.xmpp.Jid.of(jid));
                    if (conv != null) conversationUuid = conv.getUuid();
                }
            }
        }
        if (conversationUuid == null) return;
        final Intent navIntent = new Intent(this, ConversationsActivity.class);
        navIntent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
        navIntent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, conversationUuid);
        navIntent.putExtra(ConversationsActivity.EXTRA_HIGHLIGHT_MESSAGE, messageUuid);
        navIntent.setFlags(navIntent.getFlags() | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(navIntent);
        finish();
    }

    private View findCurrentPage() {
        final int currentItem = binding.viewPager.getCurrentItem();
        for (int i = 0; i < binding.viewPager.getChildCount(); i++) {
            final View child = binding.viewPager.getChildAt(i);
            if (child.getLeft() <= binding.viewPager.getScrollX() + binding.viewPager.getWidth() / 2
                    && child.getRight() > binding.viewPager.getScrollX() + binding.viewPager.getWidth() / 2) {
                return child;
            }
        }
        return null;
    }

    private static com.alexvasilkov.gestures.views.GestureImageView findGestureImageView(View view) {
        if (view instanceof com.alexvasilkov.gestures.views.GestureImageView gv) return gv;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                final var result = findGestureImageView(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    @Override
    protected void refreshUiReal() {}

    @Override
    protected void onBackendConnected() {
        if (!loaded) {
            final Intent intent = getIntent();
            if (intent != null && intent.hasExtra(EXTRA_FILE_PATHS)) {
                loadFromFiles();
            } else {
                loadMedia();
            }
            loaded = true;
        }
        deliverPendingEditedMedia();
    }

    private void loadFromFiles() {
        final Intent intent = getIntent();
        final ArrayList<String> paths = intent.getStringArrayListExtra(EXTRA_FILE_PATHS);
        final ArrayList<String> mimes = intent.getStringArrayListExtra(EXTRA_FILE_MIMES);
        final ArrayList<String> uuids = intent.getStringArrayListExtra(EXTRA_FILE_UUIDS);
        final int startPos = intent.getIntExtra(EXTRA_START_POSITION, 0);
        if (paths == null || mimes == null) return;
        newestFirst = true;

        mediaItems.clear();
        for (int i = 0; i < paths.size(); i++) {
            final File file = new File(paths.get(i));
            if (file.exists()) {
                final String uuid = uuids != null && i < uuids.size() ? uuids.get(i) : null;
                mediaItems.add(new MediaItem(file, mimes.get(i), null, uuid));
            }
        }
        if (mediaItems.isEmpty()) return;


        binding.viewPager.setAdapter(new MediaPagerAdapter());
        binding.viewPager.setOffscreenPageLimit(1);
        binding.viewPager.setCurrentItem(startPos);
        updateTitle(startPos);
        showControlsForVideo(mediaItems.get(startPos).mime.startsWith("video/"));
        binding.viewPager.addOnPageChangeListener(
                new androidx.viewpager.widget.ViewPager.SimpleOnPageChangeListener() {
                    @Override
                    public void onPageSelected(int position) {
                        updateTitle(position);
                        pauseAllVideosExcept(position);
                        resetVideoZoomExcept(position);
                        // Don't auto-reveal the toolbar on page swipe — if
                        // the user has already tapped to hide it, swiping
                        // between items should respect that. The toolbar
                        // comes back only on an explicit tap.
                        // showControlsForVideo already gates on
                        // controlsVisible, so video controls stay hidden
                        // alongside it.
                        showControlsForVideo(mediaItems.get(position).mime.startsWith("video/"));
                        invalidateOptionsMenu();
                    }
                });
    }

    private void loadMedia() {
        final Intent intent = getIntent();
        if (intent == null) return;
        final String conversationUuid = intent.getStringExtra(EXTRA_CONVERSATION_UUID);
        final String messageUuid = intent.getStringExtra(EXTRA_MESSAGE_UUID);
        if (conversationUuid == null || messageUuid == null) return;
        if (xmppConnectionService == null) {
            Log.w(Config.LOGTAG, "MediaViewer: xmppConnectionService is NULL");
            return;
        }

        mediaItems.clear();
        int startPosition = 0;

        final Conversation conversation =
                xmppConnectionService.findConversationByUuid(conversationUuid);
        if (conversation == null) return;

        // View-once media: isolate to the single message (no gallery swiping
        // into other media), block screenshots, and schedule the consume-and-wipe
        // for when the viewer closes. Applies to a received copy AND to the
        // sender's own copy — for the latter the consume is a no-op
        // (consumeViewOnceMedia returns early for a non-RECEIVED message), so the
        // poster sees the same restricted viewer but can re-open it freely.
        final Message target = conversation.findMessageWithUuid(messageUuid);
        if (target != null
                && target.isViewOnce()
                && !target.isDeleted()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            this.viewOnceTarget = target;
            final String mime = target.getMimeType();
            final File file = xmppConnectionService.getFileBackend().getFile(target);
            if (mime != null && file.exists()) {
                mediaItems.add(new MediaItem(file, mime, target));
            }
            if (mediaItems.isEmpty()) {
                finish();
                return;
            }
            final boolean autoPlayVo =
                    getIntent().getBooleanExtra(EXTRA_AUTO_PLAY, false)
                            && mime != null && mime.startsWith("video/");
            binding.viewPager.setAdapter(new MediaPagerAdapter());
            binding.viewPager.setOffscreenPageLimit(1);
            binding.viewPager.setCurrentItem(0);
            updateTitle(0);
            showControlsForVideo(mime != null && mime.startsWith("video/"));
            if (autoPlayVo) autoPlayPending = true;
            return;
        }

        final List<Message> messages = xmppConnectionService.databaseBackend.getMediaMessages(conversation);

        for (final Message msg : messages) {
            final String mime = msg.getMimeType();
            if (mime == null) continue;
            if (!mime.startsWith("image/") && !mime.startsWith("video/")) continue;
            // Never surface view-once media in the gallery (received or our own
            // sent copy) — each opens only via its own "tap to view" button.
            if (msg.isViewOnce()) continue;
            final File file = xmppConnectionService.getFileBackend().getFile(msg);
            if (!file.exists()) continue;

            if (msg.getUuid().equals(messageUuid)) {
                startPosition = mediaItems.size();
            }
            mediaItems.add(new MediaItem(file, mime, msg));
        }

        if (mediaItems.isEmpty()) return;


        final boolean autoPlay = getIntent().getBooleanExtra(EXTRA_AUTO_PLAY, false);
        binding.viewPager.setAdapter(new MediaPagerAdapter());
        binding.viewPager.setOffscreenPageLimit(1);
        binding.viewPager.setCurrentItem(startPosition);
        updateTitle(startPosition);
        showControlsForVideo(mediaItems.get(startPosition).mime.startsWith("video/"));
        if (autoPlay && mediaItems.get(startPosition).mime.startsWith("video/")) {
            autoPlayPending = true;
        }

        binding.viewPager.addOnPageChangeListener(
                new androidx.viewpager.widget.ViewPager.SimpleOnPageChangeListener() {
                    @Override
                    public void onPageSelected(int position) {
                        updateTitle(position);
                        pauseAllVideosExcept(position);
                        resetVideoZoomExcept(position);
                        // Don't auto-reveal the toolbar on page swipe — if
                        // the user has already tapped to hide it, swiping
                        // between items should respect that. The toolbar
                        // comes back only on an explicit tap.
                        // showControlsForVideo already gates on
                        // controlsVisible, so video controls stay hidden
                        // alongside it.
                        showControlsForVideo(mediaItems.get(position).mime.startsWith("video/"));
                        invalidateOptionsMenu();
                    }
                });
    }

    private void pauseAllVideosExcept(int position) {
        for (final var entry : activePlayers.entrySet()) {
            final var player = entry.getValue();
            if (entry.getKey() != position) {
                player.pause();
                player.seekTo(0);
                final ImageView overlay = activePlayOverlays.get(entry.getKey());
                if (overlay != null) overlay.setVisibility(View.VISIBLE);
            }
        }
    }

    /** Drop the zoom/pan on every video page except the current one, so a video
     *  you swipe away from isn't still zoomed when you come back to it. */
    private void resetVideoZoomExcept(int position) {
        for (final var entry : activeVideoZoom.entrySet()) {
            if (entry.getKey() != position) {
                entry.getValue().reset();
            }
        }
    }

    private void showSeekIndicator(ViewGroup parent, boolean forward) {
        final android.widget.TextView indicator = new android.widget.TextView(this);
        indicator.setText(forward ? "10s >>" : "<< 10s");
        indicator.setTextColor(0xFFFFFFFF);
        indicator.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18);
        indicator.setBackgroundColor(0x80000000);
        indicator.setPadding(24, 12, 24, 12);
        final android.widget.FrameLayout.LayoutParams params =
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER);
        parent.addView(indicator, params);
        indicator.animate().alpha(0f).setStartDelay(500).setDuration(300)
                .withEndAction(() -> parent.removeView(indicator)).start();
    }

    private void updateTitle(int position) {
        if (getSupportActionBar() != null && !mediaItems.isEmpty()) {
            if (mediaItems.size() > 1) {
                final int displayNum = newestFirst ? (mediaItems.size() - position) : (position + 1);
                getSupportActionBar().setTitle(displayNum + " / " + mediaItems.size());
            } else {
                getSupportActionBar().setTitle("");
            }
        }
    }

    private final Runnable autoHideControls = () -> {
        final int pos = binding.viewPager.getCurrentItem();
        final var player = activePlayers.get(pos);
        if (player != null && player.isPlaying()) {
            hideControls();
        }
    };

    private boolean isBigPlayVisible() {
        final int pos = binding.viewPager.getCurrentItem();
        final ImageView overlay = activePlayOverlays.get(pos);
        return overlay != null && overlay.getVisibility() == View.VISIBLE;
    }

    private static final int FADE_DURATION = 250;
    private final Runnable delayedHideSystemUI = this::hideSystemUI;

    private void showControls() {
        controlsVisible = true;
        // Cancel any pending hide
        progressHandler.removeCallbacks(delayedHideSystemUI);
        binding.toolbar.animate().cancel();
        binding.videoControls.animate().cancel();

        showSystemUI();

        binding.toolbar.setAlpha(0f);
        binding.toolbar.setVisibility(View.VISIBLE);
        binding.toolbar.animate().alpha(1f).setDuration(FADE_DURATION).start();

        final int pos = binding.viewPager.getCurrentItem();
        if (pos >= 0 && pos < mediaItems.size() && mediaItems.get(pos).mime.startsWith("video/")) {
            if (!isBigPlayVisible()) {
                binding.videoControls.setAlpha(0f);
                binding.videoControls.setVisibility(View.VISIBLE);
                binding.videoControls.animate().alpha(1f).setDuration(FADE_DURATION).start();
                progressHandler.removeCallbacks(progressUpdater);
                progressHandler.post(progressUpdater);
            } else {
                binding.videoControls.setVisibility(View.GONE);
            }
        }
    }

    private void hideControls() {
        controlsVisible = false;
        // Cancel any pending show animations
        binding.toolbar.animate().cancel();
        binding.videoControls.animate().cancel();

        binding.toolbar.animate().alpha(0f).setDuration(FADE_DURATION)
                .withEndAction(() -> {
                    if (!controlsVisible) binding.toolbar.setVisibility(View.GONE);
                }).start();

        final int pos = binding.viewPager.getCurrentItem();
        if (pos >= 0 && pos < mediaItems.size() && mediaItems.get(pos).mime.startsWith("video/")) {
            binding.videoControls.animate().alpha(0f).setDuration(FADE_DURATION)
                    .withEndAction(() -> {
                        if (!controlsVisible) {
                            binding.videoControls.setVisibility(View.GONE);
                            progressHandler.removeCallbacks(progressUpdater);
                        }
                    }).start();
        }
        // Hide system UI after fade completes
        progressHandler.removeCallbacks(delayedHideSystemUI);
        progressHandler.postDelayed(delayedHideSystemUI, FADE_DURATION);
    }

    private void hideSystemUI() {
        final var controller = androidx.core.view.WindowCompat
                .getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setSystemBarsBehavior(
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars());
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void showSystemUI() {
        final var controller = androidx.core.view.WindowCompat
                .getInsetsController(getWindow(), getWindow().getDecorView());
        controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars());
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void scheduleAutoHideControls() {
        progressHandler.removeCallbacks(autoHideControls);
        final int pos = binding.viewPager.getCurrentItem();
        final var player = activePlayers.get(pos);
        if (player != null && player.isPlaying()) {
            progressHandler.postDelayed(autoHideControls, 5000);
        }
    }

    private void toggleControls() {
        if (controlsVisible) {
            hideControls();
        } else {
            showControls();
        }
    }

    private void showControlsForVideo(boolean isVideo) {
        final boolean show = isVideo && controlsVisible && !isBigPlayVisible();
        binding.videoControls.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            progressHandler.removeCallbacks(progressUpdater);
            progressHandler.post(progressUpdater);
            scheduleAutoHideControls();
        } else {
            progressHandler.removeCallbacks(progressUpdater);
        }
    }

    // --- Video control logic (matching Fossify's VideoFragment) ---

    private boolean isDraggingSeekbar = false;
    private boolean wasPlayingBeforeDrag = false;
    private boolean forceShowPause = false;

    private void togglePlayPause() {
        final var player = activePlayers.get(binding.viewPager.getCurrentItem());
        if (player == null) return;
        if (player.isPlaying()) {
            pauseCurrentVideo();
        } else {
            playCurrentVideo();
        }
    }

    private void playCurrentVideo() {
        final int pos = binding.viewPager.getCurrentItem();
        final var player = activePlayers.get(pos);
        if (player == null) return;

        // If video ended, restart from beginning
        if (player.getPlaybackState() == androidx.media3.common.Player.STATE_ENDED) {
            player.seekTo(0);
        }

        // Hide play overlay and preview (like Fossify's playVideo)
        final ImageView overlay = activePlayOverlays.get(pos);
        if (overlay != null) overlay.setVisibility(View.GONE);
        final ImageView preview = activePreviews.get(pos);
        if (preview != null) preview.setVisibility(View.GONE);

        forceShowPause = true;
        binding.btnPlayPause.setImageResource(R.drawable.ic_pause_outline_48dp);
        player.setPlayWhenReady(true);
        applySpeed(SPEED_OPTIONS[currentSpeedIndex]);

        // Sync controls state properly — cancel any pending hides,
        // show controls through the proper path
        controlsVisible = true;
        progressHandler.removeCallbacks(delayedHideSystemUI);
        progressHandler.removeCallbacks(autoHideControls);
        binding.toolbar.animate().cancel();
        binding.videoControls.animate().cancel();
        binding.toolbar.setAlpha(1f);
        binding.toolbar.setVisibility(View.VISIBLE);
        binding.videoControls.setAlpha(1f);
        binding.videoControls.setVisibility(View.VISIBLE);
        showSystemUI();

        // Start progress timer
        progressHandler.removeCallbacks(progressUpdater);
        progressHandler.post(progressUpdater);
        scheduleAutoHideControls();
    }

    private void initAndPlayVideo(int pos, File file,
            android.view.TextureView textureView, ImageView preview,
            ImageView playOverlay, ViewGroup wrapper) {
        // If already initialized, just play
        if (activePlayers.containsKey(pos)) {
            playCurrentVideo();
            return;
        }

        final androidx.media3.exoplayer.ExoPlayer exoPlayer =
                new androidx.media3.exoplayer.ExoPlayer.Builder(this)
                        .setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
                        .build();
        exoPlayer.setMediaItem(
                androidx.media3.common.MediaItem.fromUri(Uri.fromFile(file)));

        exoPlayer.addListener(new androidx.media3.common.Player.Listener() {
            @Override
            public void onVideoSizeChanged(androidx.media3.common.VideoSize videoSize) {
                final int vw = videoSize.width;
                final int vh = (int) (videoSize.height / videoSize.pixelWidthHeightRatio);
                if (vw > 0 && vh > 0) {
                    wrapper.post(() -> {
                        final int parentW = wrapper.getWidth();
                        final int parentH = wrapper.getHeight();
                        if (parentW <= 0 || parentH <= 0) return;
                        final float aspect = (float) vw / vh;
                        int fitW = parentW;
                        int fitH = (int) (parentW / aspect);
                        if (fitH > parentH) {
                            fitH = parentH;
                            fitW = (int) (parentH * aspect);
                        }
                        textureView.setLayoutParams(
                                new android.widget.FrameLayout.LayoutParams(
                                        fitW, fitH, android.view.Gravity.CENTER));
                    });
                }
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == androidx.media3.common.Player.STATE_ENDED) {
                    binding.btnPlayPause.setImageResource(R.drawable.ic_play_outline_48dp);
                    showControls();
                    progressHandler.removeCallbacks(autoHideControls);
                    updateVideoProgress();
                }
            }
        });

        textureView.setSurfaceTextureListener(
                new android.view.TextureView.SurfaceTextureListener() {
                    @Override
                    public void onSurfaceTextureAvailable(
                            android.graphics.SurfaceTexture st, int w, int h) {
                        exoPlayer.setVideoSurface(new android.view.Surface(st));
                    }
                    @Override public void onSurfaceTextureSizeChanged(
                            android.graphics.SurfaceTexture st, int w, int h) {}
                    @Override public boolean onSurfaceTextureDestroyed(
                            android.graphics.SurfaceTexture st) {
                        exoPlayer.clearVideoSurface();
                        return true;
                    }
                    @Override public void onSurfaceTextureUpdated(
                            android.graphics.SurfaceTexture st) {}
                });
        if (textureView.isAvailable()) {
            exoPlayer.setVideoSurface(
                    new android.view.Surface(textureView.getSurfaceTexture()));
        }

        activePlayers.put(pos, exoPlayer);
        exoPlayer.prepare();
        exoPlayer.setPlayWhenReady(true);

        // Hide preview and play overlay, show controls
        preview.setVisibility(View.GONE);
        playOverlay.setVisibility(View.GONE);
        playCurrentVideo();
    }

    private void pauseCurrentVideo() {
        final int pos = binding.viewPager.getCurrentItem();
        final var player = activePlayers.get(pos);
        if (player == null) return;

        player.setPlayWhenReady(false);
        binding.btnPlayPause.setImageResource(R.drawable.ic_play_outline_48dp);

        showSystemUI();
        progressHandler.removeCallbacks(autoHideControls);
        updateVideoProgress();
    }


    private void updateVideoProgress() {
        final var player = activePlayers.get(binding.viewPager.getCurrentItem());
        if (player == null) return;
        try {
            if (!isDraggingSeekbar) {
                final long current = player.getCurrentPosition();
                binding.videoSeekbar.setProgress((int) current);
                binding.videoPosition.setText(TimeFrameUtils.formatElapsedTime(current, false));
            }
            final long duration = player.getDuration();
            if (duration > 0) {
                binding.videoSeekbar.setMax((int) duration);
                binding.videoDuration.setText(TimeFrameUtils.formatElapsedTime(duration, false));
            }
            if (forceShowPause && player.isPlaying()) {
                forceShowPause = false;
            }
            if (!forceShowPause) {
                binding.btnPlayPause.setImageResource(
                        player.isPlaying() ? R.drawable.ic_pause_outline_48dp
                                : R.drawable.ic_play_outline_48dp);
            }
        } catch (final Exception ignored) {}
    }

    private void applySpeed(float speed) {
        final var player = activePlayers.get(binding.viewPager.getCurrentItem());
        if (player != null) {
            player.setPlaybackSpeed(speed);
        }
    }

    private void setupVideoControls() {
        final float density = getResources().getDisplayMetrics().density;
        final boolean darkTheme = Activities.isNightMode(this);

        final android.graphics.drawable.GradientDrawable speedBg = new android.graphics.drawable.GradientDrawable();
        speedBg.setColor(0x99000000);
        speedBg.setCornerRadius(24 * density);
        binding.videoSpeed.setBackground(speedBg);

        final android.graphics.drawable.GradientDrawable muteBg = new android.graphics.drawable.GradientDrawable();
        muteBg.setColor(0x99000000);
        muteBg.setCornerRadius(24 * density);
        binding.btnMute.setBackground(muteBg);

        // Play/Pause button (like Fossify's togglePlayPause)
        binding.btnPlayPause.setOnClickListener(v -> togglePlayPause());

        // Seekbar (like Fossify's onProgressChanged/onStartTrackingTouch/onStopTrackingTouch)
        binding.videoSeekbar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    final var player = activePlayers.get(binding.viewPager.getCurrentItem());
                    if (player != null) {
                        player.seekTo(progress);
                        binding.videoPosition.setText(
                                TimeFrameUtils.formatElapsedTime(progress, false));
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                isDraggingSeekbar = true;
                binding.viewPager.requestDisallowInterceptTouchEvent(true);
                progressHandler.removeCallbacks(autoHideControls);
                final var player = activePlayers.get(binding.viewPager.getCurrentItem());
                if (player != null) {
                    wasPlayingBeforeDrag = player.isPlaying();
                    // Use fast keyframe seeking for smooth scrubbing
                    player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC);
                    player.setPlayWhenReady(false);
                }
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                isDraggingSeekbar = false;
                binding.viewPager.requestDisallowInterceptTouchEvent(false);
                final var player = activePlayers.get(binding.viewPager.getCurrentItem());
                if (player != null) {
                    // Restore exact seeking
                    player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT);
                    // Do a final exact seek to the selected position
                    player.seekTo(seekBar.getProgress());
                    // Resume playback if was playing before drag
                    if (wasPlayingBeforeDrag) {
                        player.setPlayWhenReady(true);
                        forceShowPause = true;
                        binding.btnPlayPause.setImageResource(R.drawable.ic_pause_outline_48dp);
                    }
                }
                scheduleAutoHideControls();
            }
        });

        // Speed cycle: 0.5x → 1x → 1.5x → 2x
        binding.videoSpeed.setOnClickListener(v -> {
            currentSpeedIndex = (currentSpeedIndex + 1) % SPEED_OPTIONS.length;
            final float speed = SPEED_OPTIONS[currentSpeedIndex];
            final String label = speed == (int) speed
                    ? String.format(Locale.US, "%d×", (int) speed)
                    : String.format(Locale.US, "%.1f×", speed);
            binding.videoSpeed.setText(label);
            applySpeed(speed);
            scheduleAutoHideControls();
        });

        // Mute toggle
        binding.btnMute.setColorFilter(0xFFFFFFFF);
        binding.btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            binding.btnMute.setImageResource(
                    isMuted ? R.drawable.ic_volume_off_24dp : R.drawable.ic_volume_up_24dp);
            binding.btnMute.setColorFilter(0xFFFFFFFF);
            final var player = activePlayers.get(binding.viewPager.getCurrentItem());
            if (player != null) {
                player.setVolume(isMuted ? 0f : 1f);
            }
        });
    }

    public static final String EXTRA_FILE_PATHS = "file_paths";
    public static final String EXTRA_FILE_MIMES = "file_mimes";
    public static final String EXTRA_FILE_UUIDS = "file_uuids";
    public static final String EXTRA_START_POSITION = "start_position";
    private static final String EXTRA_ACCOUNT = "account";
    private static final String EXTRA_JID = "jid";

    private static final String EXTRA_AUTO_PLAY = "auto_play";

    public static void launch(Context context, Conversation conversation, Message message) {
        final Intent intent = new Intent(context, MediaViewerActivity.class);
        intent.putExtra(EXTRA_CONVERSATION_UUID, conversation.getUuid());
        intent.putExtra(EXTRA_MESSAGE_UUID, message.getUuid());
        intent.putExtra(EXTRA_FROM_CHAT, true);
        final String mime = message.getMimeType();
        if (mime != null && mime.startsWith("video/")) {
            intent.putExtra(EXTRA_AUTO_PLAY, true);
        }
        context.startActivity(intent);
        // Suppress the default slide-up; the viewer expands out of the bubble itself.
        if (context instanceof android.app.Activity) {
            ((android.app.Activity) context).overridePendingTransition(0, 0);
        }
    }

    public static void launchFromFiles(
            Context context, ArrayList<String> paths, ArrayList<String> mimes, int startPosition) {
        launchFromFiles(context, paths, mimes, null, startPosition, null, null);
    }

    public static void launchFromFiles(
            Context context, ArrayList<String> paths, ArrayList<String> mimes,
            ArrayList<String> uuids, int startPosition, String account, String jid) {
        final Intent intent = new Intent(context, MediaViewerActivity.class);
        intent.putStringArrayListExtra(EXTRA_FILE_PATHS, paths);
        intent.putStringArrayListExtra(EXTRA_FILE_MIMES, mimes);
        intent.putStringArrayListExtra(EXTRA_FILE_UUIDS, uuids);
        intent.putExtra(EXTRA_START_POSITION, startPosition);
        if (account != null) intent.putExtra(EXTRA_ACCOUNT, account);
        if (jid != null) intent.putExtra(EXTRA_JID, jid);
        context.startActivity(intent);
    }

    private Bitmap decodeSampledBitmap(File file, int reqWidth, int reqHeight) {
        final BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);

        options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight);
        options.inJustDecodeBounds = false;
        Bitmap bitmap;
        try {
            bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        } catch (final OutOfMemoryError e) {
            Log.w(Config.LOGTAG, "OOM loading image", e);
            options.inSampleSize *= 2;
            bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        }
        if (bitmap != null) {
            final int rotation = FileBackend.getRotation(file);
            bitmap = FileBackend.rotate(bitmap, rotation);
        }
        return bitmap;
    }

    private static int calculateInSampleSize(
            BitmapFactory.Options options, int reqWidth, int reqHeight) {
        final int height = options.outHeight;
        final int width = options.outWidth;
        int inSampleSize = 1;
        if (height > reqHeight || width > reqWidth) {
            final int halfHeight = height / 2;
            final int halfWidth = width / 2;
            while ((halfHeight / inSampleSize) >= reqHeight
                    && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2;
            }
        }
        return inSampleSize;
    }

    private class MediaPagerAdapter extends PagerAdapter {

        @Override
        public int getCount() {
            return mediaItems.size();
        }

        @Override
        public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
            return view == object;
        }

        @NonNull
        @Override
        public Object instantiateItem(@NonNull ViewGroup container, int position) {
            final MediaItem item = mediaItems.get(position);
            // Wrapper to center content
            final android.widget.FrameLayout wrapper =
                    new android.widget.FrameLayout(MediaViewerActivity.this);

            if (item.mime.startsWith("video/")) {
                final android.widget.FrameLayout.LayoutParams matchParams =
                        new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT);
                final int pos = position;

                // 1. Preview thumbnail (like Fossify's video_preview)
                final ImageView preview = new ImageView(MediaViewerActivity.this);
                preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                com.bumptech.glide.Glide.with(MediaViewerActivity.this)
                        .load(Uri.fromFile(item.file)).into(preview);
                wrapper.addView(preview, matchParams);

                // 2. TextureView (hidden behind preview until play)
                final android.view.TextureView textureView =
                        new android.view.TextureView(MediaViewerActivity.this);
                wrapper.addView(textureView, matchParams);

                // 3. Centered play button overlay
                final ImageView playOverlay = new ImageView(MediaViewerActivity.this);
                playOverlay.setImageResource(R.drawable.ic_play_outline_48dp);
                playOverlay.setBackgroundResource(R.drawable.bg_circle_dark);
                final int playSize = (int) (72 * getResources().getDisplayMetrics().density);
                final int playPad = (int) (16 * getResources().getDisplayMetrics().density);
                playOverlay.setPadding(playPad, playPad, playPad, playPad);
                wrapper.addView(playOverlay, new android.widget.FrameLayout.LayoutParams(
                        playSize, playSize, android.view.Gravity.CENTER));

                activePlayOverlays.put(pos, playOverlay);
                activePreviews.put(pos, preview);

                // Play overlay tap → init ExoPlayer and start
                playOverlay.setOnClickListener(v -> initAndPlayVideo(
                        pos, item.file, textureView, preview, playOverlay, wrapper));

                // Auto-play if opened from a video message tap
                if (autoPlayPending && pos == binding.viewPager.getCurrentItem()) {
                    autoPlayPending = false;
                    wrapper.post(() -> initAndPlayVideo(
                            pos, item.file, textureView, preview, playOverlay, wrapper));
                }

                // Pinch-to-zoom + drag-to-pan the video (single tap still toggles
                // controls). Touches come from the full-screen wrapper; the
                // transform is applied to the centred TextureView (they share an
                // on-screen centre, so the focal maths stay valid).
                final eu.siacs.conversations.ui.util.VideoZoomHelper zoom =
                        new eu.siacs.conversations.ui.util.VideoZoomHelper(
                                MediaViewerActivity.this, wrapper, textureView);
                zoom.setOnTapListener(MediaViewerActivity.this::toggleControls);
                activeVideoZoom.put(pos, zoom);
                wrapper.setOnTouchListener((v, event) -> {
                    zoom.onTouch(event);
                    // Return true when a video player exists so the detectors
                    // receive the full event sequence (both playing and paused
                    // states). ViewPager2 still intercepts horizontal swipes at
                    // the parent level unless the helper is zoomed (then it asks
                    // the parent not to intercept, so a pan doesn't page).
                    return activePlayers.containsKey(pos);
                });

                container.addView(wrapper);
                return wrapper;
            } else if (item.mime.equals("image/gif")) {
                // Animated GIF: use plain ImageView (GestureImageView doesn't support animation)
                final ImageView gifView = new ImageView(MediaViewerActivity.this);
                gifView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                gifView.setOnClickListener(v -> toggleControls());

                com.bumptech.glide.Glide.with(MediaViewerActivity.this)
                        .asGif()
                        .load(Uri.fromFile(item.file))
                        .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.RESOURCE)
                        .into(gifView);

                final android.widget.FrameLayout.LayoutParams imgParams =
                        new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.Gravity.CENTER);
                wrapper.addView(gifView, imgParams);
                container.addView(wrapper);
                return wrapper;
            } else {
                final com.alexvasilkov.gestures.views.GestureImageView imageView =
                        new com.alexvasilkov.gestures.views.GestureImageView(MediaViewerActivity.this) {
                            @Override
                            public boolean onTouchEvent(MotionEvent event) {
                                try {
                                    return super.onTouchEvent(event);
                                } catch (IllegalArgumentException e) {
                                    return false;
                                }
                            }
                        };

                // Coordinate with ViewPager for swipe vs gesture

                imageView.getController().getSettings()
                        .setRotationEnabled(false)
                        .setMaxZoom(8f)
                        .setDoubleTapZoom(3f)
                        .setPanEnabled(false);
                imageView.getController().addOnStateChangeListener(
                        new com.alexvasilkov.gestures.GestureController.OnStateChangeListener() {
                            @Override
                            public void onStateChanged(com.alexvasilkov.gestures.State state) {
                                imageView.getController().getSettings()
                                        .setPanEnabled(state.getZoom() > 1.01f);
                            }

                            @Override
                            public void onStateReset(
                                    com.alexvasilkov.gestures.State oldState,
                                    com.alexvasilkov.gestures.State newState) {
                                imageView.getController().getSettings()
                                        .setPanEnabled(newState.getZoom() > 1.01f);
                            }
                        });

                imageView.setOnClickListener(v -> toggleControls());

                // Load image via Glide
                com.bumptech.glide.Glide.with(MediaViewerActivity.this)
                        .load(Uri.fromFile(item.file))
                        .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.CENTER_INSIDE)
                        .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.RESOURCE)
                        .into(imageView);

                final android.widget.FrameLayout.LayoutParams imgParams =
                        new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.Gravity.CENTER);
                wrapper.addView(imageView, imgParams);
                activeImageViews.put(position, imageView);
                container.addView(wrapper);
                return wrapper;
            }
        }

        @Override
        public void destroyItem(@NonNull ViewGroup container, int position,
                @NonNull Object object) {
            final var player = activePlayers.remove(position);
            activePlayOverlays.remove(position);
            activePreviews.remove(position);
            activeImageViews.remove(position);
            activeVideoZoom.remove(position);
            if (player != null) {
                player.release();
            }
            container.removeView((View) object);
        }
    }

    private static class MediaItem {
        final File file;
        final String mime;
        final Message message;
        final String uuid;

        MediaItem(File file, String mime, Message message) {
            this(file, mime, message, message != null ? message.getUuid() : null);
        }

        MediaItem(File file, String mime, Message message, String uuid) {
            this.file = file;
            this.mime = mime;
            this.uuid = uuid;
            this.message = message;
        }
    }
}
