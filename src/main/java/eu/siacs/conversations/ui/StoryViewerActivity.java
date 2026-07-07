package eu.siacs.conversations.ui;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.color.MaterialColors;
import android.widget.VideoView;

import com.bumptech.glide.Glide;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.imageview.ShapeableImageView;

import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.ContactStories;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.StoryItem;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.manager.StoryManager;

import java.util.List;

public class StoryViewerActivity extends XmppActivity {

    public static final String EXTRA_CONTACT_JID = "contact_jid";
    public static final String EXTRA_ALL_JIDS = "all_jids";
    // "viewonce" → play only view-once stories; "normal" → only normal stories;
    // null → play everything (e.g. tapping an avatar from a chat).
    public static final String EXTRA_VIEW_ONCE_FILTER = "view_once_filter";

    private static final long TEXT_STORY_DURATION = 5000L;


    private LinearLayout progressContainer;
    private View storyBackground;
    private ImageView storyImage;
    private FrameLayout storyVideoContainer;
    private VideoView storyVideo;
    private View storyVideoCover;
    private TextView storyText;
    private ShapeableImageView viewerAvatar;
    private FrameLayout viewerAvatarFrame;
    private TextView viewerName;
    private TextView viewerTimestamp;
    private ImageView viewerLock;
    private ImageButton viewerOverflow;
    private boolean storyMuted;

    private Jid contactJid;
    private Account storyAccount;
    private List<StoryItem> stories;
    private int currentIndex = 0;
    private boolean isPaused = false;
    private boolean isOwnStory = false;
    private java.util.ArrayList<String> allContactJids;
    private int contactListIndex = -1;
    // "viewonce" / "normal" / null — restricts which of a contact's stories play.
    private String viewOnceFilter;
    // True when the viewer was opened on a contact whose stories were all
    // already viewed — in that case we let the user page through every
    // subsequent contact, not just the ones with unread stories.
    private Boolean browseAllMode = null;
    private static final int REQUEST_TRUST_KEYS_STORY_REPLY = 0x0301;
    private String pendingReplyBody;
    private boolean launchingTrustActivity = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long storyDuration = TEXT_STORY_DURATION;
    /** Bumped on every showImageStory; in-flight Glide callbacks discard
     *  themselves if the value changed before they completed. */
    private int imageLoadGen;

    @Override
    protected void refreshUiReal() {
    }

    @Override
    protected void onBackendConnected() {
        final String jidStr = getIntent().getStringExtra(EXTRA_CONTACT_JID);
        if (jidStr == null) {
            finish();
            return;
        }
        contactJid = Jid.of(jidStr);
        if (viewOnceFilter == null) {
            viewOnceFilter = getIntent().getStringExtra(EXTRA_VIEW_ONCE_FILTER);
        }
        if (allContactJids == null) {
            allContactJids = getIntent().getStringArrayListExtra(EXTRA_ALL_JIDS);
        }
        if (allContactJids != null) {
            contactListIndex = allContactJids.indexOf(jidStr);
        }
        if (stories == null) {
            loadStories();
        }
    }

    // Debounce keyboard story navigation the same way the tab switcher does
    // (ConversationsActivity TAB_SWITCH_LOCK_MS): mashing or holding an arrow /
    // space key shouldn't blast through several stories at once.
    private static final long KEY_NAV_LOCK_MS = 425L;
    private long lastKeyNavTime = 0;

    /**
     * Capture the hardware keyboard while a story is on screen so the keys
     * can't drive whatever activity is behind the viewer (the user could
     * otherwise arrow around the chat list — and even open things — while a
     * story plays). Arrow keys navigate stories; everything non-system is
     * swallowed. Typing into the story-reply field is left untouched.
     */
    @Override
    public boolean dispatchKeyEvent(final KeyEvent event) {
        // While the reply field has focus, keys are for typing.
        if (getCurrentFocus() instanceof EditText) {
            return super.dispatchKeyEvent(event);
        }
        switch (event.getKeyCode()) {
            // Let the system handle these normally.
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_APP_SWITCH:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                return super.dispatchKeyEvent(event);
            default:
                break;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            final int code = event.getKeyCode();
            if (event.getRepeatCount() == 0) {
                switch (code) {
                    case KeyEvent.KEYCODE_M:
                        // Mute/unmute — same control for own and others' stories.
                        clickIfUsable(findViewById(R.id.viewer_mute));
                        break;
                    case KeyEvent.KEYCODE_D:
                        // Own story: act on the delete button.
                        if (isOwnStory) clickIfUsable(viewerOverflow);
                        break;
                    case KeyEvent.KEYCODE_R:
                        // Others' story: act on the reply button.
                        if (!isOwnStory) clickIfUsable(viewerOverflow);
                        break;
                    default:
                        break;
                }
            }
            final boolean navNext = code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_SPACE;
            final boolean navPrev = code == KeyEvent.KEYCODE_DPAD_LEFT
                    || code == KeyEvent.KEYCODE_DPAD_UP;
            if (navNext || navPrev) {
                // Debounce: ignore repeats/holds within the lock window so one
                // key press = one story.
                final long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastKeyNavTime >= KEY_NAV_LOCK_MS) {
                    lastKeyNavTime = now;
                    if (navNext) {
                        showNext();
                    } else {
                        showPrevious();
                    }
                }
            }
        }
        // Consume every other key (down and up) so nothing reaches a window
        // behind the viewer.
        return true;
    }

    private void clickIfUsable(final View v) {
        if (v != null && v.getVisibility() == View.VISIBLE && v.isEnabled()) {
            v.performClick();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setContentView(R.layout.activity_story_viewer);

        progressContainer = findViewById(R.id.progress_container);
        storyBackground = findViewById(R.id.story_background);
        storyImage = findViewById(R.id.story_image);
        storyVideoContainer = findViewById(R.id.story_video_container);
        storyVideo = findViewById(R.id.story_video);
        storyVideoCover = findViewById(R.id.story_video_cover);
        storyText = findViewById(R.id.story_text);
        viewerAvatar = findViewById(R.id.viewer_avatar);
        viewerAvatarFrame = findViewById(R.id.viewer_avatar_frame);
        viewerName = findViewById(R.id.viewer_name);
        viewerTimestamp = findViewById(R.id.viewer_timestamp);
        viewerLock = findViewById(R.id.viewer_lock);
        viewerOverflow = findViewById(R.id.viewer_overflow);
        storyMuted = android.preference.PreferenceManager.getDefaultSharedPreferences(this)
                .getBoolean("story_muted", false);
        final ImageButton muteBtn = findViewById(R.id.viewer_mute);
        muteBtn.setVisibility(View.VISIBLE);
        updateMuteIcon(muteBtn);
        // Apply initial mute state
        if (storyMuted) {
            final android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_MUTE, 0);
        }
        muteBtn.setOnClickListener(v -> {
            storyMuted = !storyMuted;
            android.preference.PreferenceManager.getDefaultSharedPreferences(this)
                    .edit().putBoolean("story_muted", storyMuted).apply();
            final android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (storyMuted) {
                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_MUTE, 0);
            } else {
                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_UNMUTE, 0);
            }
            updateMuteIcon(muteBtn);
        });
        findViewById(R.id.viewer_close).setOnClickListener(v -> finish());

        // Set up tap zones
        final View tapLeft = findViewById(R.id.tap_left);
        final View tapRight = findViewById(R.id.tap_right);
        final FrameLayout container = findViewById(R.id.story_container);

        container.post(() -> {
            final int width = container.getWidth();
            tapLeft.setLayoutParams(new FrameLayout.LayoutParams(
                    width / 3, ViewGroup.LayoutParams.MATCH_PARENT));
            final var rightParams = new FrameLayout.LayoutParams(
                    width * 2 / 3, ViewGroup.LayoutParams.MATCH_PARENT);
            rightParams.gravity = android.view.Gravity.END;
            tapRight.setLayoutParams(rightParams);
        });

        tapLeft.setHapticFeedbackEnabled(false);
        tapRight.setHapticFeedbackEnabled(false);

        final android.view.View topOverlay = findViewById(R.id.top_overlay);
        final android.view.View storyContainer = findViewById(R.id.story_container);
        final android.view.View replyHint = findViewById(R.id.reply_hint);
        final android.view.View replyHintArrow = findViewById(R.id.reply_hint_arrow);
        final int touchSlop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        final int swipeThreshold = (int) (60 * getResources().getDisplayMetrics().density);
        final int dismissThreshold = (int) (200 * getResources().getDisplayMetrics().density);
        // How far below its resting spot the reply hint starts (it rises into
        // place as the up-swipe progresses).
        final float replyHintRise = 80 * getResources().getDisplayMetrics().density;
        final long tapMaxDuration = 250;

        final View.OnTouchListener storyTouchListener = new View.OnTouchListener() {
            private float downX, downY;
            private long downTime;
            private boolean consumed;
            private boolean swipingDown; // drag down to dismiss
            private boolean swipingUp;   // drag up to reply
            private boolean replyHintReady; // hint has crossed the trigger threshold
            private final Runnable fadeOverlay = () -> {
                if (topOverlay != null) {
                    topOverlay.animate().alpha(0f).setDuration(150).start();
                }
            };

            @Override
            public boolean onTouch(View v, android.view.MotionEvent event) {
                switch (event.getAction()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        // Use raw (screen) coords: local coords would shift under
                        // the finger as soon as we translate the parent, causing
                        // jitter during the swipe.
                        downX = event.getRawX();
                        downY = event.getRawY();
                        downTime = System.currentTimeMillis();
                        consumed = false;
                        swipingDown = false;
                        swipingUp = false;
                        replyHintReady = false;
                        // Reset any lingering reply hint from a previous gesture.
                        if (replyHint != null) {
                            replyHint.animate().cancel();
                            replyHint.setAlpha(0f);
                            replyHint.setScaleX(1f);
                            replyHint.setScaleY(1f);
                            replyHint.setVisibility(View.GONE);
                        }
                        // Immediately pause; schedule overlay fade after 1s
                        isPaused = true;
                        pauseProgressAnimator();
                        if (storyVideo != null && storyVideo.isPlaying()) {
                            storyVideo.pause();
                        }
                        handler.postDelayed(fadeOverlay, 1000);
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        final float dx = event.getRawX() - downX;
                        final float dy = event.getRawY() - downY;
                        // Lock into a vertical gesture once it's clearly vertical:
                        // down → dismiss, up → reply.
                        if (!swipingDown && !swipingUp
                                && Math.abs(dy) > touchSlop
                                && Math.abs(dy) > Math.abs(dx) * 2f) {
                            if (dy > 0) {
                                swipingDown = true;
                            } else {
                                swipingUp = true;
                            }
                        }
                        if (swipingDown && storyContainer != null) {
                            final float ty = Math.max(0, dy);
                            storyContainer.setTranslationY(ty);
                            applySwipeBackgroundFade(storyContainer, ty, dismissThreshold);
                        } else if (swipingUp && replyHint != null && !isOwnStory) {
                            // Don't move the story — instead raise a "↑ Reply"
                            // hint from the bottom edge, growing as the drag nears
                            // the trigger threshold. Releasing past it opens reply.
                            final float progress =
                                    Math.min(1f, (-dy) / (float) dismissThreshold);
                            if (replyHint.getVisibility() != View.VISIBLE) {
                                replyHint.setVisibility(View.VISIBLE);
                            }
                            replyHint.setAlpha(progress);
                            replyHint.setTranslationY((1f - progress) * replyHintRise);
                            final boolean ready = progress >= 1f;
                            // Tick once each time the drag crosses into "ready".
                            if (ready && !replyHintReady) {
                                performReadyHaptic(replyHint);
                            }
                            replyHintReady = ready;
                            final float scale = ready ? 1.18f : 1f;
                            replyHint.setScaleX(scale);
                            replyHint.setScaleY(scale);
                            if (replyHintArrow != null) {
                                replyHintArrow.setAlpha(ready ? 1f : 0.6f);
                            }
                        }
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL: {
                        final float dx = event.getRawX() - downX;
                        final float dy = event.getRawY() - downY;
                        final long duration = System.currentTimeMillis() - downTime;
                        // Cancel pending fade and restore overlay
                        handler.removeCallbacks(fadeOverlay);
                        if (topOverlay != null) {
                            topOverlay.animate().alpha(1f).setDuration(150).start();
                        }
                        // Resume paused timer
                        isPaused = false;
                        resumeProgressAnimator();
                        if (storyVideo != null && storyVideoContainer.getVisibility() == View.VISIBLE
                                && !storyVideo.isPlaying()) {
                            storyVideo.start();
                        }
                        if (swipingDown && storyContainer != null) {
                            if (event.getAction() == android.view.MotionEvent.ACTION_UP
                                    && Math.abs(dy) > dismissThreshold) {
                                final float screenHeight =
                                        getResources().getDisplayMetrics().heightPixels;
                                fadeBackgroundTo(storyContainer, 0, 200);
                                storyContainer.animate()
                                        .translationY(screenHeight)
                                        .setDuration(200)
                                        .withEndAction(StoryViewerActivity.this::finish)
                                        .start();
                            } else {
                                fadeBackgroundTo(storyContainer, 255, 150);
                                storyContainer.animate().translationY(0).setDuration(150).start();
                            }
                            return true;
                        }
                        if (swipingUp) {
                            // Fade the reply hint away; a deliberate up-swipe past
                            // the threshold opens the reply composer (others' only).
                            if (replyHint != null) {
                                replyHint.animate().alpha(0f).setDuration(150)
                                        .withEndAction(() -> replyHint.setVisibility(View.GONE))
                                        .start();
                            }
                            if (event.getAction() == android.view.MotionEvent.ACTION_UP
                                    && Math.abs(dy) > dismissThreshold
                                    && !isOwnStory) {
                                replyToStory();
                            }
                            return true;
                        }
                        if (event.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                            return true;
                        }
                        // Swipe horizontal → next/previous contact
                        if (Math.abs(dx) > swipeThreshold && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            if (dx > 0) {
                                showPreviousContact();
                            } else {
                                showNextContact();
                            }
                            return true;
                        }
                        // Short tap within touch slop → prev/next story within current contact
                        if (duration < tapMaxDuration
                                && Math.abs(dx) < touchSlop && Math.abs(dy) < touchSlop) {
                            if (v == tapLeft) {
                                showPrevious();
                            } else {
                                showNext();
                            }
                        }
                        return true;
                    }
                }
                return false;
            }
        };
        tapLeft.setOnTouchListener(storyTouchListener);
        tapRight.setOnTouchListener(storyTouchListener);
    }

    /** Tick when the reply hint reaches the trigger threshold. Uses a direct
     *  Vibrator (like the swipe-to-mark-read haptic) so it fires regardless of
     *  the system "touch feedback / tap" setting — it's a deliberate gesture
     *  confirmation, not incidental tap feedback. */
    private void performReadyHaptic(final View view) {
        final android.os.Vibrator vibrator =
                (android.os.Vibrator) getSystemService(android.content.Context.VIBRATOR_SERVICE);
        if (vibrator != null && vibrator.hasVibrator()) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                vibrator.vibrate(android.os.VibrationEffect.createOneShot(
                        30L, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(30L);
            }
            return;
        }
        // No vibrator — fall back to haptic feedback, ignoring the per-view flag.
        if (view != null) {
            final int constant =
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
                            ? android.view.HapticFeedbackConstants.CONFIRM
                            : android.view.HapticFeedbackConstants.KEYBOARD_TAP;
            view.performHapticFeedback(
                    constant, android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        }
    }

    // Distance over which the background fades to fully transparent, as a multiple
    // of the dismiss threshold — so it clears gradually over a longer drag than the
    // dismiss itself (mirrors MediaViewerActivity's swipe-to-dismiss fade).
    private static final float STORY_BACKGROUND_FADE_DISTANCE = 2.5f;

    // While dragging up: fade the story's black backdrop (and any colored
    // text-story background) proportionally so the chat behind shows through the
    // now-translucent window, exactly like swiping an image away in a chat.
    private void applySwipeBackgroundFade(
            final View container, final float distance, final float dismissThreshold) {
        final float progress = Math.min(
                1f, distance / (dismissThreshold * STORY_BACKGROUND_FADE_DISTANCE));
        final android.graphics.drawable.Drawable bg = container.getBackground();
        if (bg != null) {
            bg.setAlpha((int) (255 * (1f - progress)));
        }
        if (storyBackground != null) {
            storyBackground.setAlpha(1f - progress);
        }
    }

    // Animate the backdrop alpha to a target (0 on dismiss, 255 on snap-back),
    // keeping the colored text-story background in lock-step.
    private void fadeBackgroundTo(
            final View container, final int targetAlpha, final long duration) {
        final android.graphics.drawable.Drawable bg = container.getBackground();
        if (bg == null) {
            return;
        }
        final android.animation.ValueAnimator animator =
                android.animation.ValueAnimator.ofInt(bg.getAlpha(), targetAlpha);
        animator.setDuration(duration);
        animator.addUpdateListener(anim -> {
            final int a = (int) anim.getAnimatedValue();
            bg.setAlpha(a);
            if (storyBackground != null) {
                storyBackground.setAlpha(a / 255f);
            }
        });
        animator.start();
    }

    private String formatStoryTimestamp(final long timestamp) {
        // Hybrid: relative for very recent posts, absolute "Today/Yesterday,
        // HH:mm" once a few hours have passed. Wall-clock is in the viewer's
        // local timezone so cross-timezone viewing stays unambiguous.
        //   < 1 min      → "Just now"
        //   1–59 min     → "Xm ago"
        //   1–2 h        → "Xh ago"
        //   3 h+ today   → "Today, HH:mm"
        //   yesterday    → "Yesterday, HH:mm"
        final long diff = System.currentTimeMillis() - timestamp;
        final long mins = diff / 60_000L;
        if (mins < 1) return "Just now";
        if (mins < 60) return mins + "m ago";
        final long hours = mins / 60;
        if (hours < 3) return hours + "h ago";
        final java.util.Date date = new java.util.Date(timestamp);
        final String time = android.text.format.DateFormat.getTimeFormat(this).format(date);
        if (UIHelper.today(timestamp)) return "Today, " + time;
        if (UIHelper.yesterday(timestamp)) return "Yesterday, " + time;
        // Defensive fallback — shouldn't happen for non-expired stories.
        return android.text.format.DateUtils.formatDateTime(this, timestamp,
                android.text.format.DateUtils.FORMAT_SHOW_DATE
                        | android.text.format.DateUtils.FORMAT_SHOW_TIME);
    }

    private boolean isOwnAccount(final Jid jid) {
        for (final Account account : xmppConnectionService.getAccounts()) {
            if (!account.isEnabled()) continue;
            if (jid.equals(account.getJid().asBareJid())) {
                return true;
            }
        }
        return false;
    }

    private Account findAccountForJid(final Jid jid) {
        for (final Account account : xmppConnectionService.getAccounts()) {
            if (jid.equals(account.getJid().asBareJid())) {
                return account;
            }
        }
        return null;
    }

    /** Restrict the played stories to the requested kind. For view-once we also
     *  drop any already-consumed item (the cache the viewer reloads from isn't
     *  purged like the tray's list is). */
    private List<StoryItem> applyViewOnceFilter(final List<StoryItem> input, final Account account) {
        if (viewOnceFilter == null) return input;
        final boolean wantViewOnce = "viewonce".equals(viewOnceFilter);
        StoryManager sm = null;
        try {
            if (account != null && account.getXmppConnection() != null) {
                sm = account.getXmppConnection().getManager(StoryManager.class);
            }
        } catch (final Exception ignored) {
        }
        final List<StoryItem> out = new java.util.ArrayList<>();
        for (final StoryItem item : input) {
            if (wantViewOnce) {
                if (!item.isViewOnce()) continue;
                if (sm != null && sm.isViewOnceConsumed(item.getItemId())) continue;
            } else if (item.isViewOnce()) {
                continue;
            }
            out.add(item);
        }
        return out;
    }

    private void loadStories() {
        ContactStories merged = null;
        Account bestAccount = null;

        for (final Account account : xmppConnectionService.getAccounts()) {
            if (!account.isEnabled()) continue;
            try {
                final var connection = account.getXmppConnection();
                if (connection == null) continue;
                final var storyManager = connection.getManager(StoryManager.class);
                final ContactStories cs = storyManager.getStoriesFor(contactJid);
                if (cs != null && cs.hasActiveStories()) {
                    if (merged == null) {
                        merged = new ContactStories(contactJid);
                        bestAccount = account;
                    }
                    merged.mergeFrom(cs);
                    if (contactJid.equals(account.getJid().asBareJid())) {
                        bestAccount = account;
                    }
                }
            } catch (final Exception ignored) {
            }
        }

        if (merged == null || !merged.hasActiveStories()) {
            finish();
            return;
        }

        stories = applyViewOnceFilter(merged.getActiveStories(), bestAccount);
        if (stories.isEmpty()) {
            finish();
            return;
        }
        isOwnStory = isOwnAccount(contactJid);

        // Load sender info
        if (isOwnStory) {
            final Account ownAccount = findAccountForJid(contactJid);
            storyAccount = ownAccount != null ? ownAccount : bestAccount;
            viewerName.setText(R.string.my_story);
            AvatarWorkerTask.loadAvatar(
                    storyAccount, viewerAvatar, R.dimen.avatar_on_status_message);
            if (storyAccount != null && storyAccount.isOnlineAndConnected()) {
                viewerOverflow.setImageResource(R.drawable.ic_delete_24dp);
                viewerOverflow.setVisibility(View.VISIBLE);
            } else {
                viewerOverflow.setVisibility(View.GONE);
            }
        } else {
            storyAccount = bestAccount;
            final Contact contact = bestAccount.getRoster().getContact(contactJid);
            viewerName.setText(contact.getDisplayName());
            AvatarWorkerTask.loadAvatar(contact, viewerAvatar, R.dimen.avatar_on_status_message);
            viewerOverflow.setImageResource(R.drawable.ic_reply_24dp);
            viewerOverflow.setVisibility(View.VISIBLE);

            // Tap avatar or name to open direct chat
            final View.OnClickListener openChat = v -> openConversation();
            viewerAvatar.setOnClickListener(openChat);
            viewerName.setOnClickListener(openChat);
        }

        freshFilterThenStart();
    }

    /** Before showing, re-verify each received view-once story against the
     *  STORY_VIEWS ledger (cheap single-item lookups) so one already opened on
     *  another device during a sync gap is dropped instead of re-shown. Offline
     *  (or own stories) → skip straight to viewing. */
    private void freshFilterThenStart() {
        final StoryManager sm =
                (storyAccount != null
                                && storyAccount.isOnlineAndConnected()
                                && storyAccount.getXmppConnection() != null)
                        ? storyAccount.getXmppConnection().getManager(StoryManager.class)
                        : null;
        final java.util.List<StoryItem> toCheck = new java.util.ArrayList<>();
        if (sm != null && !isOwnStory && stories != null) {
            for (final StoryItem it : stories) {
                if (it.isViewOnce()) toCheck.add(it);
            }
        }
        if (toCheck.isEmpty()) {
            startViewing();
            return;
        }
        final java.util.concurrent.atomic.AtomicInteger remaining =
                new java.util.concurrent.atomic.AtomicInteger(toCheck.size());
        for (final StoryItem it : toCheck) {
            sm.checkViewOnceConsumedFresh(
                    it.getItemId(),
                    consumed -> {
                        if (remaining.decrementAndGet() == 0) {
                            runOnUiThread(
                                    () -> {
                                        if (stories != null) {
                                            stories.removeIf(
                                                    s ->
                                                            s.isViewOnce()
                                                                    && sm.isViewOnceConsumed(
                                                                            s.getItemId()));
                                        }
                                        if (stories == null || stories.isEmpty()) {
                                            finish();
                                            return;
                                        }
                                        startViewing();
                                    });
                        }
                    });
        }
    }

    private void startViewing() {
        if (browseAllMode == null) {
            browseAllMode = findFirstUnviewed() == 0
                    && !stories.isEmpty()
                    && stories.get(0).isViewed();
        }
        buildProgressBar();
        // Own stories: always start at the oldest (index 0) regardless of
        // viewed state — the user is reviewing what they posted, not
        // catching up on what's new.
        showStory(browseAllMode || isOwnStory ? 0 : findFirstUnviewed());
    }

    private int findFirstUnviewed() {
        if (stories == null) return 0;
        for (int i = 0; i < stories.size(); i++) {
            if (!stories.get(i).isViewed()) {
                return i;
            }
        }
        return 0;
    }

    private void buildProgressBar() {
        progressContainer.removeAllViews();
        if (stories == null) return;
        final float density = getResources().getDisplayMetrics().density;
        final int heightPx = Math.round(3 * density);
        final int marginPx = Math.round(2 * density);
        for (int i = 0; i < stories.size(); i++) {
            final ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            // Match monocles_chat: full 3dp height (no setScaleY thinning)
            // and max=1000 for smoother per-tick animation.
            pb.setMax(1000);
            pb.setProgress(0);
            pb.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, heightPx, 1f);
            params.setMargins(marginPx, 0, marginPx, 0);
            pb.setLayoutParams(params);
            progressContainer.addView(pb);
        }
    }

    private void showStory(final int index) {
        if (stories == null || index < 0 || index >= stories.size()) {
            finish();
            return;
        }
        currentIndex = index;
        // Cancel the outgoing animator BEFORE we reset bar progresses
        // below. For image/video stories, startProgressAnimation runs
        // inside an async Glide / MediaPlayer callback — without this
        // early cancel, the previous animator's choreographer ticks
        // would keep writing its interpolated value back onto its bar
        // and undo our setProgress(0) reset in the loop below. (Text
        // stories don't race because they call start synchronously.)
        cancelProgressAnimator();
        handler.removeCallbacksAndMessages(null);
        stopVideo();

        final StoryItem item = stories.get(index);

        // Block screenshots / screen recording while a view-once story is on
        // screen (best-effort, like all view-once). Toggled per item so a normal
        // story in the same session isn't needlessly secured.
        if (item.isViewOnce()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }

        // Mark previous segments as complete (max=1000, matches monocles_chat).
        for (int i = 0; i < stories.size(); i++) {
            final ProgressBar pb = (ProgressBar) progressContainer.getChildAt(i);
            if (pb != null) {
                pb.setProgress(i < index ? 1000 : 0);
            }
        }

        if (item.isPending()) {
            viewerTimestamp.setText("Waiting for network");
        } else {
            viewerTimestamp.setText(formatStoryTimestamp(item.getEffectiveTimestamp()));
        }

        // Highlight the avatar with a green ring for "Selected contacts only"
        // stories. Use the same frame-background + avatar-shrink pattern as
        // the rest of the app so the ring sits on the wrapping FrameLayout
        // with a clean 3dp gap between the visible stroke and the avatar.
        // 40→32 mirrors the 56→48 ratio used in the chat list.
        // View-once stories get the red ring (highest priority); otherwise
        // "Selected contacts only" stories keep the cyan ring.
        final boolean viewOnce = item.isViewOnce();
        final boolean selectedOnly = "selected".equals(item.getAudienceMode());
        final boolean hasRing = viewOnce || selectedOnly;
        viewerAvatarFrame.setBackgroundResource(
                viewOnce ? R.drawable.avatar_ring_view_once
                        : selectedOnly ? R.drawable.avatar_ring_selected : 0);
        final float density = getResources().getDisplayMetrics().density;
        final int target = (int) ((hasRing ? 32 : 40) * density);
        final ViewGroup.LayoutParams lp = viewerAvatar.getLayoutParams();
        if (lp.width != target || lp.height != target) {
            lp.width = target;
            lp.height = target;
            if (lp instanceof FrameLayout.LayoutParams flp) {
                flp.gravity = android.view.Gravity.CENTER;
            }
            viewerAvatar.setLayoutParams(lp);
        }

        // Mark as viewed
        try {
            final var connection = storyAccount.getXmppConnection();
            if (connection != null) {
                connection.getManager(StoryManager.class).markViewed(item.getItemId());
            }
        } catch (final Exception ignored) {
        }

        if (isOwnStory) {
            // Pending stories can be cancelled offline — they never left the
            // device. Sent stories require a network round-trip to retract,
            // so they stay hidden until the account is online again.
            final boolean canDelete = item.isPending()
                    || (storyAccount != null && storyAccount.isOnlineAndConnected());
            if (canDelete) {
                // Force the trash icon — the layout default is the 3-dot
                // overflow glyph, and the loadStories pass only sets the icon
                // for online accounts. Pending+offline would inherit the
                // default and look wrong.
                viewerOverflow.setImageResource(R.drawable.ic_delete_24dp);
                viewerOverflow.setVisibility(View.VISIBLE);
                viewerOverflow.setOnClickListener(v -> {
                    isPaused = true;
                    pauseProgressAnimator();
                    final var deleteDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.story_delete)
                            .setPositiveButton(R.string.delete, (d, w) -> deleteCurrentStory(item))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setOnDismissListener(d -> {
                                isPaused = false;
                                resumeProgressAnimator();
                            })
                            .create();
                    // Focus Delete once the dialog is shown (doing it before the
                    // window lays out races the dialog's own focus pass and
                    // leaves the button bar half-highlighted). Arrows then move
                    // between Cancel and Delete.
                    deleteDialog.setOnShowListener(d -> {
                        final var deleteBtn =
                                deleteDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
                        final var cancelBtn =
                                deleteDialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
                        if (deleteBtn != null) {
                            deleteBtn.setTextColor(MaterialColors.getColor(
                                    deleteBtn, androidx.appcompat.R.attr.colorError));
                            deleteBtn.requestFocus();
                        }
                        if (cancelBtn != null) {
                            cancelBtn.setTextColor(
                                    getResources().getColor(R.color.story_ring_viewed, getTheme()));
                        }
                    });
                    deleteDialog.show();
                });
            } else {
                viewerOverflow.setVisibility(View.GONE);
            }
        } else {
            viewerOverflow.setOnClickListener(v -> replyToStory());
        }

        // Show lock icon for encrypted stories
        viewerLock.setVisibility(item.isEncrypted() ? View.GONE : View.VISIBLE);

        // Display based on type
        final ImageButton muteBtn = findViewById(R.id.viewer_mute);
        muteBtn.setVisibility(View.VISIBLE);
        updateMuteIcon(muteBtn);
        // Default the video cover off; showVideoStory turns it on while the
        // segment loads so the previous video's frozen frame can't show.
        if (storyVideoCover != null) {
            storyVideoCover.setVisibility(View.GONE);
        }
        if (item.isTextStory()) {
            showTextStory(item);
        } else if (item.isImageStory()) {
            showImageStory(item);
        } else if (item.isVideoStory()) {
            showVideoStory(item);
        }
    }

    private void showTextStory(final StoryItem item) {
        storyImage.setVisibility(View.GONE);
        storyVideoContainer.setVisibility(View.GONE);
        storyText.setVisibility(View.VISIBLE);
        storyText.setText(item.getBody());

        try {
            final int color = Color.parseColor(item.getBgColor() != null ? item.getBgColor() : "#FF5722");
            storyBackground.setBackgroundColor(color);
        } catch (final Exception e) {
            storyBackground.setBackgroundColor(Color.parseColor("#FF5722"));
        }

        storyDuration = TEXT_STORY_DURATION;
        startProgressAnimation();
    }

    private void showImageStory(final StoryItem item) {
        // Defensive: Glide rejects loads against a destroyed activity
        // with IllegalArgumentException, and we can be re-entered from
        // delayed callbacks (animator end, network error) after the
        // user navigated away. Skip silently — the activity is gone.
        if (isFinishing() || isDestroyed()) return;
        storyText.setVisibility(View.GONE);
        storyVideoContainer.setVisibility(View.GONE);
        // Clear the prior story's drawable before kicking off the load. Glide
        // can take a frame or two to swap in the new bitmap (especially after
        // a non-image segment like a text story), and without this clear the
        // old image flashes for that frame between segments.
        Glide.with(this).clear(storyImage);
        storyImage.setImageDrawable(null);
        storyImage.setVisibility(View.VISIBLE);
        storyBackground.setBackgroundColor(Color.BLACK);

        // Show loading spinner while image loads
        final ProgressBar loading = findViewById(R.id.story_loading);
        loading.setVisibility(View.VISIBLE);

        // CustomTarget isn't bound to the ImageView, so Glide.clear(view)
        // can't cancel a pending callback. Gate manually with a generation
        // counter — bump now, and discard any older callback that fires.
        final int gen = ++imageLoadGen;

        final View container = findViewById(R.id.story_container);
        container.post(() -> {
            final int containerWidth = container.getWidth();
            final int containerHeight = container.getHeight();

            // Prefer the local file (set for own stories — pending cache or
            // post-upload persistent copy). Falls back to prefetched cache,
            // then to the remote URL. Lets own stories render while offline
            // instead of showing a black screen with no source.
            final String storyExt = item.getUrl() != null && item.getUrl().toLowerCase().contains(".gif")
                    ? ".gif" : ".img";
            final java.io.File cachedImg = new java.io.File(
                    getCacheDir(), "story_img_" + item.getItemId().hashCode() + storyExt);
            final java.io.File legacyCached = new java.io.File(
                    getCacheDir(), "story_img_" + item.getItemId().hashCode());
            final java.io.File localFile = item.getLocalFile() != null
                    ? new java.io.File(item.getLocalFile()) : null;
            final Object loadSource;
            if (localFile != null && localFile.exists() && localFile.length() > 0) {
                loadSource = localFile;
            } else if (cachedImg.exists() && cachedImg.length() > 0) {
                loadSource = cachedImg;
            } else if (legacyCached.exists() && legacyCached.length() > 0) {
                loadSource = legacyCached;
            } else {
                loadSource = item.getUrl();
            }

            final com.bumptech.glide.request.target.CustomTarget<android.graphics.drawable.Drawable> imageTarget =
                new com.bumptech.glide.request.target.CustomTarget<android.graphics.drawable.Drawable>(containerWidth, containerHeight) {
                    @Override
                    public void onResourceReady(@androidx.annotation.NonNull android.graphics.drawable.Drawable drawable,
                            @androidx.annotation.Nullable com.bumptech.glide.request.transition.Transition<? super android.graphics.drawable.Drawable> transition) {
                        if (gen != imageLoadGen) return; // stale — user moved on
                        final int imgW = drawable.getIntrinsicWidth();
                        final int imgH = drawable.getIntrinsicHeight();

                        final float scale = (float) containerWidth / imgW;
                        final int scaledHeight = Math.min((int) (imgH * scale), containerHeight);
                        final int finalWidth = scaledHeight == containerHeight
                                ? (int) (imgW * ((float) containerHeight / imgH))
                                : containerWidth;

                        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(finalWidth, scaledHeight);
                        lp.gravity = android.view.Gravity.CENTER;
                        storyImage.setLayoutParams(lp);
                        storyImage.setScaleType(ImageView.ScaleType.FIT_XY);
                        storyImage.setImageDrawable(drawable);
                        if (drawable instanceof android.graphics.drawable.Animatable) {
                            ((android.graphics.drawable.Animatable) drawable).start();
                        }
                        loading.setVisibility(View.GONE);

                        // Wait for ImageView to render the frame before starting timer
                        storyImage.post(() -> {
                            storyDuration = TEXT_STORY_DURATION;
                            startProgressAnimation();
                        });
                    }

                    @Override
                    public void onLoadCleared(@androidx.annotation.Nullable android.graphics.drawable.Drawable placeholder) {
                    }

                    @Override
                    public void onLoadFailed(@androidx.annotation.Nullable android.graphics.drawable.Drawable errorDrawable) {
                        // Keep spinner visible — user taps right to skip
                    }
                };

            Glide.with(StoryViewerActivity.this).load(loadSource).into(imageTarget);
        });
    }

    private void showVideoStory(final StoryItem item) {
        storyText.setVisibility(View.GONE);
        storyImage.setVisibility(View.GONE);
        storyVideoContainer.setVisibility(View.VISIBLE);
        storyBackground.setBackgroundColor(Color.BLACK);
        // Cover the video surface (which still holds the previous segment's last
        // frame) with black until the new video renders its first frame.
        if (storyVideoCover != null) {
            storyVideoCover.setVisibility(View.VISIBLE);
        }

        // Prefer the local file (own pending or post-upload persistent copy)
        // — own video stories should play even while offline.
        final java.io.File localFile = item.getLocalFile() != null
                ? new java.io.File(item.getLocalFile()) : null;
        if (localFile != null && localFile.exists() && localFile.length() > 0) {
            playVideoFromFile(localFile);
            return;
        }
        // Otherwise download remote URL to cache, then play locally.
        final String url = item.getUrl();
        final java.io.File cacheFile = new java.io.File(
                getCacheDir(), "story_video_" + item.getItemId().hashCode() + ".mp4");

        if (cacheFile.exists() && cacheFile.length() > 0) {
            playVideoFromFile(cacheFile);
        } else {
            isPaused = true; // pause progress while downloading
            new Thread(() -> {
                try {
                    final var client = eu.siacs.conversations.http.HttpConnectionManager
                            .okHttpClient(StoryViewerActivity.this);
                    final var request = new okhttp3.Request.Builder().url(url).build();
                    final var response = client.newCall(request).execute();
                    if (response.isSuccessful() && response.body() != null) {
                        try (final var in = response.body().byteStream();
                             final var out = new java.io.FileOutputStream(cacheFile)) {
                            final byte[] buffer = new byte[8192];
                            int len;
                            while ((len = in.read(buffer)) != -1) {
                                out.write(buffer, 0, len);
                            }
                        }
                        runOnUiThread(() -> {
                            isPaused = false;
                            playVideoFromFile(cacheFile);
                        });
                    } else {
                        Log.w("StoryViewer", "Video download failed: " + response.code());
                        runOnUiThread(() -> {
                            isPaused = false;
                            showNext();
                        });
                    }
                } catch (final Exception e) {
                    Log.w("StoryViewer", "Video download error", e);
                    cacheFile.delete();
                    runOnUiThread(() -> {
                        isPaused = false;
                        showNext();
                    });
                }
            }).start();
        }
    }

    private void playVideoFromFile(final java.io.File file) {
        storyVideo.setVideoPath(file.getAbsolutePath());
        storyVideo.setOnPreparedListener(mp -> {
            final int videoWidth = mp.getVideoWidth();
            final int videoHeight = mp.getVideoHeight();
            if (videoWidth > 0 && videoHeight > 0) {
                final int containerWidth = storyVideoContainer.getWidth();
                final int containerHeight = storyVideoContainer.getHeight();
                if (containerWidth > 0 && containerHeight > 0) {
                    final float videoAspect = (float) videoWidth / videoHeight;
                    final float containerAspect = (float) containerWidth / containerHeight;
                    final int newWidth;
                    final int newHeight;
                    if (videoAspect > containerAspect) {
                        newWidth = containerWidth;
                        newHeight = (int) (containerWidth / videoAspect);
                    } else {
                        newHeight = containerHeight;
                        newWidth = (int) (containerHeight * videoAspect);
                    }
                    final var params = new FrameLayout.LayoutParams(newWidth, newHeight);
                    params.gravity = android.view.Gravity.CENTER;
                    storyVideo.setLayoutParams(params);
                }
            }
            storyVideo.start();
            storyDuration = mp.getDuration();
            startProgressAnimation();
            // Fallback reveal: some devices/codecs don't emit
            // MEDIA_INFO_VIDEO_RENDERING_START — make sure the black cover never
            // sticks once playback has started.
            storyVideo.postDelayed(this::hideVideoCover, 400);
        });
        // Primary reveal: drop the cover exactly when the first frame is drawn,
        // so the new video appears without the previous segment's frozen frame.
        storyVideo.setOnInfoListener((mp, what, extra) -> {
            if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                hideVideoCover();
            }
            return false;
        });
        storyVideo.setOnCompletionListener(mp -> showNext());
        storyVideo.setOnErrorListener((mp, what, extra) -> {
            Log.w("StoryViewer", "Video playback error: what=" + what + " extra=" + extra);
            hideVideoCover();
            showNext();
            return true;
        });
    }

    private void hideVideoCover() {
        if (storyVideoCover != null) {
            storyVideoCover.setVisibility(View.GONE);
        }
    }

    /**
     * Drives the segmented progress bar via ObjectAnimator (matches the
     * monocles_chat StoryFragment implementation). System animator gives
     * a per-frame interpolated tween — visibly smoother than the 50 ms
     * polling Handler the runnable used. pause/resume preserve elapsed
     * time natively, no need for storyStartTime / totalPausedTime / pausedAt
     * bookkeeping on the progress side.
     */
    private android.animation.ObjectAnimator currentProgressAnimator;

    private void startProgressAnimation() {
        cancelProgressAnimator();
        if (progressContainer == null
                || currentIndex < 0
                || currentIndex >= progressContainer.getChildCount()) {
            return;
        }
        final ProgressBar pb = (ProgressBar) progressContainer.getChildAt(currentIndex);
        if (pb == null) return;
        pb.setProgress(0);
        final android.animation.ObjectAnimator animator =
                android.animation.ObjectAnimator.ofInt(pb, "progress", 0, 1000);
        animator.setDuration(storyDuration);
        animator.setInterpolator(new android.view.animation.LinearInterpolator());
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(final android.animation.Animator a) {
                if (a != currentProgressAnimator) return;
                currentProgressAnimator = null;
                // Animations can outlive the activity if a story segment
                // is mid-flight when the user navigates away or the
                // network finally errors out. Calling showNext() →
                // Glide.with(this) on a destroyed activity is a hard
                // crash, so bail here.
                if (isFinishing() || isDestroyed()) return;
                showNext();
            }
        });
        currentProgressAnimator = animator;
        animator.start();
        if (isPaused) animator.pause();
    }

    private void cancelProgressAnimator() {
        if (currentProgressAnimator != null) {
            currentProgressAnimator.removeAllListeners();
            currentProgressAnimator.cancel();
            currentProgressAnimator = null;
        }
    }

    private void pauseProgressAnimator() {
        if (currentProgressAnimator != null && currentProgressAnimator.isRunning()) {
            currentProgressAnimator.pause();
        }
    }

    private void resumeProgressAnimator() {
        if (currentProgressAnimator != null && currentProgressAnimator.isPaused()) {
            currentProgressAnimator.resume();
        }
    }

    private void showPrevious() {
        if (currentIndex > 0) {
            showStory(currentIndex - 1);
        } else {
            showPreviousContact();
        }
    }

    private void showPreviousContact() {
        if (allContactJids != null && contactListIndex > 0) {
            contactListIndex--;
            contactJid = Jid.of(allContactJids.get(contactListIndex));
            stories = null;
            currentIndex = 0;
            loadStories();
        }
    }

    private int findNextContactIndex() {
        if (allContactJids == null || contactListIndex < 0) return -1;
        final boolean browseAll = browseAllMode != null && browseAllMode;
        for (int i = contactListIndex + 1; i < allContactJids.size(); i++) {
            if (browseAll) return i;
            final var sm = storyAccount.getXmppConnection()
                    .getManager(eu.siacs.conversations.xmpp.manager.StoryManager.class);
            final var cs = sm.getStoriesFor(Jid.of(allContactJids.get(i)));
            if (cs != null && cs.hasUnviewed()) return i;
        }
        return -1;
    }

    private void showNextContact() {
        final int nextIdx = findNextContactIndex();
        if (nextIdx >= 0) {
            contactListIndex = nextIdx;
            contactJid = Jid.of(allContactJids.get(nextIdx));
            stories = null;
            currentIndex = 0;
            loadStories();
        } else {
            finish();
        }
    }

    private void showNext() {
        if (stories != null && currentIndex < stories.size() - 1) {
            showStory(currentIndex + 1);
        } else {
            showNextContact();
        }
    }

    private void deleteCurrentStory(final StoryItem item) {
        try {
            final var connection = storyAccount.getXmppConnection();
            if (connection != null) {
                final var sm = connection.getManager(StoryManager.class);
                if (item.isPending()) {
                    // Local-only — pull it from the queue. No network.
                    final boolean cancelled = sm.cancelPendingStory(item.getItemId());
                    if (!cancelled) {
                        // The queue runner already picked it up. Tell the user
                        // to wait; once it publishes, retract becomes available.
                        Toast.makeText(this, R.string.story_delete_in_progress,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                } else {
                    sm.retractStory(item.getItemId());
                }
            }
        } catch (final Exception ignored) {
        }
        Toast.makeText(this, R.string.story_deleted, Toast.LENGTH_SHORT).show();
        // Re-fetch the active story list from the authoritative source. The
        // cancel/retract paths mutate ContactStories directly — our local
        // `stories` was a snapshot, so removing by reference can no-op or
        // leave stale state that loops the progress bar back onto the
        // just-deleted story.
        try {
            final var connection = storyAccount.getXmppConnection();
            if (connection != null) {
                final var cs = connection.getManager(StoryManager.class)
                        .getStoriesFor(contactJid);
                stories = cs != null
                        ? applyViewOnceFilter(cs.getActiveStories(), storyAccount)
                        : new java.util.ArrayList<>();
            } else if (stories != null) {
                stories.remove(item);
            }
        } catch (final Exception ignored) {
            if (stories != null) stories.remove(item);
        }
        if (stories == null || stories.isEmpty()) {
            showNextContact();
            return;
        }
        buildProgressBar();
        showStory(Math.min(currentIndex, stories.size() - 1));
    }

    private void replyToStory() {
        if (stories == null || currentIndex >= stories.size() || storyAccount == null) {
            return;
        }
        final StoryItem item = stories.get(currentIndex);

        // Build quote based on story type with absolute timestamp
        final String timestamp = android.text.format.DateUtils.formatDateTime(
                this,
                item.getTimestamp(),
                android.text.format.DateUtils.FORMAT_SHOW_DATE
                        | android.text.format.DateUtils.FORMAT_SHOW_TIME
                        | android.text.format.DateUtils.FORMAT_ABBREV_MONTH);
        final String emoji = item.isImageStory() ? "\uD83D\uDCF7"
                : item.isVideoStory() ? "\uD83C\uDFAC" : "\uD83D\uDCDD";
        final String quote = emoji + " Story @ " + timestamp;

        // Pause story while replying
        isPaused = true;
        pauseProgressAnimator();
        if (storyVideo != null && storyVideo.isPlaying()) {
            storyVideo.pause();
        }

        // Show reply dialog
        final EditText input = new EditText(this);
        input.setHint(R.string.story_reply_hint);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(4);

        final FrameLayout wrapper = new FrameLayout(this);
        final int margin = (int) (20 * getResources().getDisplayMetrics().density);
        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(margin, 0, margin, 0);
        input.setLayoutParams(lp);
        wrapper.addView(input);

        final var replyDialog = new MaterialAlertDialogBuilder(this)
                .setTitle("\u003e " + quote)
                .setView(wrapper)
                .setPositiveButton(R.string.send, (d, w) -> {
                    final String replyText = input.getText().toString().trim();
                    if (!TextUtils.isEmpty(replyText)) {
                        sendReply(quote, replyText);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (launchingTrustActivity) {
                        return;
                    }
                    isPaused = false;
                    resumeProgressAnimator();
                    if (storyVideo != null && storyVideoContainer.getVisibility() == View.VISIBLE
                            && !storyVideo.isPlaying()) {
                        storyVideo.start();
                    }
                })
                .show();
        final var sendBtn = replyDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        final var cancelBtn = replyDialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
        sendBtn.setTextColor(getResources().getColor(R.color.md_theme_light_primary, getTheme()));
        cancelBtn.setTextColor(getResources().getColor(R.color.story_ring_viewed, getTheme()));

        // Down from the input drops to the action buttons (once the caret is on
        // the last line so multi-line editing still works); Up from either
        // button returns focus to the input.
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                final android.text.Layout layout = input.getLayout();
                if (layout != null) {
                    final int line = layout.getLineForOffset(input.getSelectionEnd());
                    if (line < layout.getLineCount() - 1) {
                        return false; // still moving the caret within the text
                    }
                }
                if (sendBtn != null) {
                    sendBtn.requestFocus();
                    return true;
                }
            }
            return false;
        });
        final View.OnKeyListener upReturnsToInput = (v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                input.requestFocus();
                return true;
            }
            return false;
        };
        if (sendBtn != null) sendBtn.setOnKeyListener(upReturnsToInput);
        if (cancelBtn != null) cancelBtn.setOnKeyListener(upReturnsToInput);

        // Auto-show keyboard
        input.requestFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }

    private void sendReply(final String quote, final String replyText) {
        final String body = "\u003e " + quote + "\n" + replyText;
        final Conversation conversation = xmppConnectionService.findOrCreateConversation(
                storyAccount, contactJid, false, true);
        if (conversation == null) return;
        final int encryption = conversation.getNextEncryption();
        if (encryption == eu.siacs.conversations.entities.Message.ENCRYPTION_AXOLOTL) {
            final var axolotlService = storyAccount.getAxolotlService();
            if (axolotlService != null) {
                axolotlService.createSessionsIfNeeded(conversation);
                final var targets = axolotlService.getCryptoTargets(conversation);
                final boolean needsTrust =
                        !axolotlService.getKeysWithTrust(
                                eu.siacs.conversations.crypto.axolotl.FingerprintStatus.createActiveUndecided()).isEmpty()
                        || !axolotlService.getKeysWithTrust(
                                eu.siacs.conversations.crypto.axolotl.FingerprintStatus.createActiveUndecided(), targets).isEmpty()
                        || !axolotlService.findDevicesWithoutSession(conversation).isEmpty()
                        || axolotlService.anyTargetHasNoTrustedKeys(targets)
                        || axolotlService.hasPendingKeyFetches(targets);
                if (needsTrust) {
                    pendingReplyBody = body;
                    launchingTrustActivity = true;
                    final android.content.Intent intent =
                            new android.content.Intent(this, TrustKeysActivity.class);
                    intent.putExtra("contacts",
                            com.google.common.collect.Collections2.transform(targets, Jid::toString)
                                    .toArray(new String[0]));
                    intent.putExtra(EXTRA_ACCOUNT, storyAccount.getJid().asBareJid().toString());
                    intent.putExtra("conversation", conversation.getUuid());
                    startActivityForResult(intent, REQUEST_TRUST_KEYS_STORY_REPLY);
                    return;
                }
            }
        }
        final Message message = new Message(conversation, body, encryption);
        xmppConnectionService.sendMessage(message);
        Toast.makeText(this, R.string.story_reply_sent, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(final int requestCode, final int resultCode, final android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_TRUST_KEYS_STORY_REPLY) {
            if (resultCode == RESULT_OK && pendingReplyBody != null) {
                final Conversation conversation = xmppConnectionService.findOrCreateConversation(
                        storyAccount, contactJid, false, true);
                if (conversation != null) {
                    final Message message = new Message(conversation, pendingReplyBody,
                            conversation.getNextEncryption());
                    xmppConnectionService.sendMessage(message);
                    Toast.makeText(this, R.string.story_reply_sent, Toast.LENGTH_SHORT).show();
                }
            }
            pendingReplyBody = null;
            launchingTrustActivity = false;
            // Resume story from where it paused when the reply dialog opened.
            isPaused = false;
            // Video was released in onPause via stopPlayback(); restart the story fully for video.
            // For text/image, the ObjectAnimator-driven progress is resumed
            // by the showStory re-entry below (we always re-run showStory
            // so the bubble layout is current).
            if (stories != null && currentIndex < stories.size()) {
                showStory(currentIndex);
            }
        }
    }

    private void openConversation() {
        if (storyAccount == null) return;
        final Conversation conversation = xmppConnectionService.findOrCreateConversation(
                storyAccount, contactJid, false, true);
        if (conversation != null) {
            switchToConversation(conversation);
            finish();
        }
    }

    private void stopVideo() {
        if (storyVideo != null) {
            try {
                if (storyVideo.isPlaying()) {
                    storyVideo.stopPlayback();
                }
            } catch (final Exception ignored) {
            }
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        handler.removeCallbacksAndMessages(null);
        cancelProgressAnimator();
        stopVideo();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Restart the current story when returning from a screen-off / app-switch
        // pause: onPause kills the progress runnable and stops any video, so
        // without this the bar would freeze at whatever percentage it was at.
        if (stories != null && currentIndex >= 0 && currentIndex < stories.size()) {
            showStory(currentIndex);
        }
    }

    private void updateMuteIcon(final ImageButton btn) {
        if (storyMuted) {
            btn.setImageResource(R.drawable.ic_volume_off_24dp);
            btn.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFF4444));
        } else {
            btn.setImageResource(R.drawable.ic_volume_up_24dp);
            btn.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        // Unmute audio if muted
        if (storyMuted) {
            final android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_UNMUTE, 0);
        }
        handler.removeCallbacksAndMessages(null);
        cancelProgressAnimator();
        stopVideo();
        // Clean up story cache files (video and prefetched images)
        final java.io.File[] cacheFiles = getCacheDir().listFiles(
                (dir, name) -> (name.startsWith("story_video_") && name.endsWith(".mp4"))
                        || name.startsWith("story_img_"));
        if (cacheFiles != null) {
            for (final java.io.File f : cacheFiles) {
                f.delete();
            }
        }
    }
}
