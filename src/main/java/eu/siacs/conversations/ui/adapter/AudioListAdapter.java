package eu.siacs.conversations.ui.adapter;

import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import android.content.res.ColorStateList;
import android.widget.FrameLayout;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;

import android.graphics.Bitmap;

import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.VoiceNotePlaybackService;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.utils.UIHelper;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.widget.WaveformView;
import eu.siacs.conversations.utils.TimeFrameUtils;

public class AudioListAdapter extends RecyclerView.Adapter<AudioListAdapter.AudioViewHolder>
        implements VoiceNotePlaybackService.Listener {

    private static final String PREF_PLAYBACK_SPEED = "audio_playback_speed";
    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
    private static final String[] SPEED_LABELS = {"1\u00d7", "1.25\u00d7", "1.5\u00d7", "1.75\u00d7", "2\u00d7"};
    // Keyboard/trackpad focus tint \u2014 same value the chat applies to a navigated
    // message bubble (MessageAdapter), so the two feel consistent.
    private static final int NAV_HIGHLIGHT = 0x30008268;
    // Arrow-key seek increment, matching the chat's VOICE_SEEK_STEP_MS.
    private static final long SEEK_STEP_MS = 3000L;

    public interface OnAudioLongClickListener {
        boolean onAudioLongClicked(Attachment attachment, View view);
    }

    /** Left/right on a focused row that ISN'T the playing audio → switch media
     *  browser tabs (direction -1 = previous tab, +1 = next). */
    public interface OnTabSwipeListener {
        void onTabSwipe(int direction);
    }

    private final XmppActivity activity;
    private final List<AudioItem> items = new ArrayList<>();
    private OnAudioLongClickListener longClickListener;
    private OnTabSwipeListener tabSwipeListener;
    private Account account;
    private Contact contact;
    private Conversation conversation;

    private float currentSpeed;
    private int speedTappedPosition = -1;
    private long speedTappedTime = 0;
    private static final long SPEED_SHOW_DURATION_MS = 3000;
    private Runnable speedHideRunnable = null;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Live state mirrored from VoiceNotePlaybackService (the SAME foreground
    // service + media notification the chat voice notes use). The adapter is a
    // thin client: it sends ACTION_PLAY/PAUSE/RESUME/SEEK intents and repaints
    // rows from onVoicePlaybackChanged — so pause works and a notification shows,
    // unlike the old bare-MediaPlayer path.
    private RecyclerView recyclerView;
    private String playingUuid; // current message in the service (playing OR paused)
    private boolean playing;
    private long posMs;
    private long durMs;

    public AudioListAdapter(XmppActivity activity) {
        this.activity = activity;
        currentSpeed = PreferenceManager.getDefaultSharedPreferences(activity)
                .getFloat(PREF_PLAYBACK_SPEED, 1.0f);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView rv) {
        super.onAttachedToRecyclerView(rv);
        this.recyclerView = rv;
        VoiceNotePlaybackService.addListener(this);
        // Seed from any already-running playback so the right row paints at once.
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null && svc.getCurrentMessage() != null) {
            playingUuid = svc.getCurrentMessage().getUuid();
            playing = svc.isPlaying();
            posMs = svc.safePosition();
            durMs = svc.safeDuration();
        }
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView rv) {
        super.onDetachedFromRecyclerView(rv);
        VoiceNotePlaybackService.removeListener(this);
        this.recyclerView = null;
    }

    @Override
    public void onVoicePlaybackChanged(final Message message, final boolean isPlaying,
                                       final long positionMs, final long durationMs) {
        handler.post(() -> {
            final String newUuid = message == null ? null : message.getUuid();
            final boolean trackChanged = !java.util.Objects.equals(newUuid, playingUuid);
            final int prevPos = indexOfUuid(playingUuid);
            playingUuid = newUuid;
            playing = isPlaying;
            posMs = positionMs;
            durMs = durationMs;
            final int curPos = indexOfUuid(playingUuid);
            if (trackChanged) {
                // Rebind old + new rows so their icons/progress settle correctly.
                if (prevPos >= 0) notifyItemChanged(prevPos);
                if (curPos >= 0) notifyItemChanged(curPos);
            } else if (curPos >= 0) {
                // Same row, state/position tick — patch it live (no rebind churn).
                updateRowLive(curPos);
            }
        });
    }

    private int indexOfUuid(final String uuid) {
        if (uuid == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            final var u = items.get(i).attachment.getUuid();
            if (u != null && u.toString().equals(uuid)) return i;
        }
        return -1;
    }

    // Patch the visible playing row's icon/progress/runtime without a full rebind.
    private void updateRowLive(final int position) {
        if (recyclerView == null) return;
        final var vh = recyclerView.findViewHolderForAdapterPosition(position);
        if (vh instanceof AudioViewHolder holder) {
            holder.playPause.setIconResource(
                    playing ? R.drawable.ic_pause_24dp : R.drawable.ic_play_rounded_24dp);
            if (durMs > 0) {
                holder.waveformView.setProgress((float) posMs / durMs);
            }
            holder.runtime.setText(TimeFrameUtils.formatElapsedTime((int) posMs, false));
            holder.waveformView.setSeekEnabled(true);
        }
    }

    public void setOnAudioLongClickListener(OnAudioLongClickListener listener) {
        this.longClickListener = listener;
    }

    public void setOnTabSwipeListener(OnTabSwipeListener listener) {
        this.tabSwipeListener = listener;
    }

    public void setAvatarSources(Account account, Contact contact) {
        this.account = account;
        this.contact = contact;
    }

    public void setConversation(Conversation conversation) {
        this.conversation = conversation;
    }

    public void setAttachments(List<Attachment> attachments) {
        items.clear();
        for (final Attachment a : attachments) {
            items.add(new AudioItem(a));
        }
        notifyDataSetChanged();
    }

    private Message findMessageForAttachment(Attachment attachment) {
        if (conversation == null || attachment == null || attachment.getUuid() == null) {
            return null;
        }
        return conversation.findMessageWithUuid(attachment.getUuid().toString());
    }

    @NonNull
    @Override
    public AudioViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        final View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_audio_list, parent, false);
        return new AudioViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull AudioViewHolder holder, int position) {
        final AudioItem item = items.get(position);

        // Date header
        if (position == 0) {
            holder.dateHeader.setVisibility(View.VISIBLE);
            holder.dateHeader.setText(formatSectionDate(getTimestamp(item)));
        } else {
            final long prevTs = getTimestamp(items.get(position - 1));
            final long curTs = getTimestamp(item);
            if (!isSameDay(prevTs, curTs)) {
                holder.dateHeader.setVisibility(View.VISIBLE);
                holder.dateHeader.setText(formatSectionDate(curTs));
            } else {
                holder.dateHeader.setVisibility(View.GONE);
            }
        }

        // Bubble direction styling (like chat)
        final boolean received = item.attachment.isReceived();
        final FrameLayout.LayoutParams bubbleParams =
                (FrameLayout.LayoutParams) holder.audioBubble.getLayoutParams();
        final int textColorAttr;
        if (received) {
            bubbleParams.setMarginStart(0);
            bubbleParams.setMarginEnd(holder.itemView.getResources()
                    .getDimensionPixelSize(R.dimen.bubble_avatar_size));
            bubbleParams.gravity = android.view.Gravity.START;
            holder.audioBubble.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(holder.audioBubble,
                            com.google.android.material.R.attr.colorTertiaryContainer)));
            textColorAttr = com.google.android.material.R.attr.colorOnTertiaryContainer;
        } else {
            bubbleParams.setMarginStart(holder.itemView.getResources()
                    .getDimensionPixelSize(R.dimen.bubble_avatar_size));
            bubbleParams.setMarginEnd(0);
            bubbleParams.gravity = android.view.Gravity.END;
            holder.audioBubble.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(holder.audioBubble,
                            com.google.android.material.R.attr.colorSecondaryContainer)));
            textColorAttr = com.google.android.material.R.attr.colorOnSecondaryContainer;
        }
        holder.audioBubble.setLayoutParams(bubbleParams);
        ((android.widget.LinearLayout.LayoutParams) holder.timeOfDay.getLayoutParams())
                .gravity = android.view.Gravity.END;

        // Apply text/icon colors matching the bubble type
        final int textColorAttrResolved = MaterialColors.getColor(holder.audioBubble,
                received ? com.google.android.material.R.attr.colorOnTertiaryContainer
                         : com.google.android.material.R.attr.colorOnSecondaryContainer);
        final ColorStateList textColorStateList = ColorStateList.valueOf(textColorAttrResolved);
        holder.runtime.setTextColor(textColorAttrResolved);
        holder.timeOfDay.setTextColor(textColorAttrResolved);
        holder.playPause.setIconTint(textColorStateList);
        holder.playPause.setStrokeColor(textColorStateList);
        final int unplayedColor = androidx.core.graphics.ColorUtils.setAlphaComponent(textColorAttrResolved, 0x66);
        holder.waveformView.setColors(textColorAttrResolved, unplayedColor);
        final Message msg = findMessageForAttachment(item.attachment);
        final int playheadColorRes;
        if (msg != null && msg.getStatus() == Message.STATUS_RECEIVED && !msg.isPlayed()) {
            playheadColorRes = R.color.md_theme_light_primary;
        } else {
            playheadColorRes = R.color.blue500;
        }
        holder.waveformView.setPlayheadColor(
                androidx.core.content.ContextCompat.getColor(
                        holder.itemView.getContext(), playheadColorRes));

        // Nudge waveform down 2dp to align with play button center (matching chat)
        final float density = holder.itemView.getResources().getDisplayMetrics().density;
        holder.waveformView.setTranslationY(2 * density);

        // Tighten: pull time-of-day row up into audio player area (matching chat)
        final android.view.ViewGroup.MarginLayoutParams todLp =
                (android.view.ViewGroup.MarginLayoutParams) holder.timeOfDay.getLayoutParams();
        todLp.topMargin = (int) (-16 * density);
        todLp.bottomMargin = (int) (3 * density);
        holder.timeOfDay.setLayoutParams(todLp);
        holder.timeOfDay.setTranslationY(-1 * density);

        // Load waveform data from audio file
        final File file = new File(item.attachment.getUri().getPath());
        holder.waveformView.setAudioFile(file);

        // Load avatar
        if (activity.avatarService() != null) {
            final int size = (int) activity.getResources()
                    .getDimension(R.dimen.avatar_on_status_message);
            final Bitmap bm;
            if (received && contact != null) {
                bm = activity.avatarService().get(contact, size);
            } else if (account != null) {
                bm = activity.avatarService().get(account, size, false);
            } else {
                bm = null;
            }
            if (bm != null) {
                holder.audioAvatar.setImageTintList(null);
                holder.audioAvatar.setImageBitmap(bm);
            }
        }

        // Time of day
        final long ts = getTimestamp(item);
        if (ts > 0) {
            holder.timeOfDay.setText(
                    new SimpleDateFormat("h:mm a", Locale.getDefault()).format(new Date(ts)));
            holder.timeOfDay.setVisibility(View.VISIBLE);
        } else {
            holder.timeOfDay.setVisibility(View.GONE);
        }

        // Playback state — mirrored from VoiceNotePlaybackService.
        final String itemUuid = item.attachment.getUuid() == null
                ? null : item.attachment.getUuid().toString();
        final boolean isCurrentItem = itemUuid != null && itemUuid.equals(playingUuid);

        if (isCurrentItem) {
            holder.playPause.setIconResource(
                    playing ? R.drawable.ic_pause_24dp : R.drawable.ic_play_rounded_24dp);
            if (durMs > 0) {
                holder.waveformView.setProgress((float) posMs / durMs);
            }
            holder.runtime.setText(TimeFrameUtils.formatElapsedTime((int) posMs, false));
            holder.waveformView.setSeekEnabled(true);
        } else {
            holder.playPause.setIconResource(R.drawable.ic_play_rounded_24dp);
            holder.waveformView.setProgress(0f);
            holder.waveformView.setSeekEnabled(false);
            holder.runtime.setText("0:00");
        }

        // Avatar / speed toggle
        final boolean keepSpeed = !isCurrentItem
                && speedTappedPosition == position
                && (android.os.SystemClock.elapsedRealtime() - speedTappedTime) < SPEED_SHOW_DURATION_MS;
        if (isCurrentItem || keepSpeed) {
            holder.speed.setVisibility(View.VISIBLE);
            holder.audioAvatar.setVisibility(View.GONE);
            holder.speed.setText(getSpeedLabel(currentSpeed));
            holder.speed.getBackground().setTint(0x407E7E7E);
            holder.speed.setOnClickListener(v -> cycleSpeed(holder));
        } else {
            holder.speed.setVisibility(View.GONE);
            holder.audioAvatar.setVisibility(View.VISIBLE);
        }

        // Play/pause click
        holder.playPause.setOnClickListener(v -> togglePlayPause(holder, position, item));

        // Seek via waveform → ACTION_SEEK on the service.
        holder.waveformView.setOnSeekListener(progress -> {
            final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
            if (svc != null && itemUuid != null && itemUuid.equals(playingUuid)) {
                final long ms = Math.round(progress * svc.safeDuration());
                final Context ctx = activity.getApplicationContext();
                ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                        .setAction(VoiceNotePlaybackService.ACTION_SEEK)
                        .putExtra(VoiceNotePlaybackService.EXTRA_SEEK_MS, ms));
            }
        });

        holder.itemView.setOnLongClickListener(v -> {
            if (longClickListener != null) {
                return longClickListener.onAudioLongClicked(item.attachment, v);
            }
            return false;
        });

        // Keyboard / trackpad focus highlight (row is the focusable unit — the
        // layout blocks descendant focus so the play/speed buttons don't steal it).
        // Tint only the voice-note row (the bubble wrapper), NOT the date header
        // that may sit above it.
        holder.audioBubbleWrapper.setBackgroundColor(holder.itemView.hasFocus() ? NAV_HIGHLIGHT : 0);
        holder.itemView.setOnFocusChangeListener((v, hasFocus) ->
                holder.audioBubbleWrapper.setBackgroundColor(hasFocus ? NAV_HIGHLIGHT : 0));

        // Keyboard / trackpad shortcuts on the focused row — same actions as the
        // chat voice notes: Space/Enter/center = play-pause, P = cycle speed,
        // left/right = seek by SEEK_STEP_MS.
        holder.itemView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            final int pos = holder.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= items.size()) return false;
            final AudioItem it = items.get(pos);
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_SPACE:
                case android.view.KeyEvent.KEYCODE_ENTER:
                case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
                case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                    togglePlayPause(holder, pos, it);
                    return true;
                case android.view.KeyEvent.KEYCODE_P:
                    cycleSpeed(holder);
                    return true;
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                    return handleHorizontal(it, -1);
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                    return handleHorizontal(it, 1);
            }
            return false;
        });
    }

    // Left/right on a focused row: seek ONLY if this row is the active
    // (playing/paused) audio. Otherwise don't touch the audio at all — hand the
    // gesture to the media browser so it switches tabs (so a never-played voice
    // note's row doesn't trap left/right).
    private boolean handleHorizontal(final AudioItem item, final int direction) {
        final String u = item.attachment.getUuid() == null
                ? null : item.attachment.getUuid().toString();
        if (u != null && u.equals(playingUuid)) {
            seekRelative(item, direction < 0 ? -SEEK_STEP_MS : SEEK_STEP_MS);
            return true;
        }
        if (tabSwipeListener != null) {
            tabSwipeListener.onTabSwipe(direction);
            return true;
        }
        return false;
    }

    // Arrow-key seek for the row that's currently playing, via the service.
    private void seekRelative(final AudioItem item, final long deltaMs) {
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc == null) return;
        final String msgUuid = item.attachment.getUuid() == null
                ? null : item.attachment.getUuid().toString();
        if (msgUuid == null || !msgUuid.equals(playingUuid)) return;
        final long dur = svc.safeDuration();
        long target = svc.safePosition() + deltaMs;
        if (target < 0) target = 0;
        if (dur > 0 && target > dur) target = dur;
        final Context ctx = activity.getApplicationContext();
        ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                .setAction(VoiceNotePlaybackService.ACTION_SEEK)
                .putExtra(VoiceNotePlaybackService.EXTRA_SEEK_MS, target));
    }

    private void togglePlayPause(AudioViewHolder holder, int position, AudioItem item) {
        final String msgUuid = item.attachment.getUuid() == null
                ? null : item.attachment.getUuid().toString();
        if (msgUuid == null || conversation == null) return;
        final String convUuid = conversation.getUuid();
        final Context ctx = activity.getApplicationContext();
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        final Message current = svc == null ? null : svc.getCurrentMessage();

        // Same item already loaded in the service → pause/resume it.
        if (current != null && msgUuid.equals(current.getUuid())) {
            ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                    .setAction(svc.isPlaying()
                            ? VoiceNotePlaybackService.ACTION_PAUSE
                            : VoiceNotePlaybackService.ACTION_RESUME));
            return;
        }

        speedTappedPosition = -1;
        final File file = new File(item.attachment.getUri().getPath());
        if (!file.exists()) return;

        // The in-memory Message is only present for the chat's loaded window —
        // gallery items can be older. Use it best-effort for sender name +
        // mark-played; the service resolves the file itself (in-memory OR DB).
        final Message message = findMessageForAttachment(item.attachment);
        long optimisticDur = 0L;
        if (message != null) {
            if (message.getStatus() == Message.STATUS_RECEIVED && !message.isPlayed()) {
                message.setPlayed(true);
                if (activity.xmppConnectionService != null) {
                    activity.xmppConnectionService.updateMessage(message, false);
                }
            }
            if (message.getFileParams() != null) optimisticDur = message.getFileParams().runtime;
        }

        // Drive the SAME foreground service the chat uses → pause + media
        // notification. Suppress auto-advance: the gallery plays the tapped file
        // only, it should not roll into the next message in the thread.
        final Intent intent = new Intent(ctx, VoiceNotePlaybackService.class)
                .setAction(VoiceNotePlaybackService.ACTION_PLAY)
                .putExtra(VoiceNotePlaybackService.EXTRA_MESSAGE_UUID, msgUuid)
                .putExtra(VoiceNotePlaybackService.EXTRA_CONVERSATION_UUID, convUuid)
                .putExtra(VoiceNotePlaybackService.EXTRA_PLAYBACK_SPEED, currentSpeed)
                .putExtra(VoiceNotePlaybackService.EXTRA_SUPPRESS_AUTO_ADVANCE, true);
        if (message != null) {
            intent.putExtra(VoiceNotePlaybackService.EXTRA_SENDER_NAME, resolveSenderName(message));
        }
        final Bitmap avatar = resolveAvatar(item.attachment.isReceived());
        if (avatar != null) {
            intent.putExtra(VoiceNotePlaybackService.EXTRA_AVATAR_BITMAP, avatar);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (final Exception ignored) {
            return;
        }
        // Optimistic paint so the row flips to "pause" immediately; the service's
        // first dispatch corrects it within a few hundred ms. Also rebind the
        // PREVIOUSLY-playing row so it resets (avatar back, progress/speed cleared)
        // — without this it keeps showing the paused/speed state, because the
        // optimistic playingUuid below makes the later service dispatch look like
        // "no track change".
        final int prevPos = indexOfUuid(playingUuid);
        playingUuid = msgUuid;
        playing = true;
        posMs = 0L;
        durMs = optimisticDur;
        if (prevPos >= 0 && prevPos != position) notifyItemChanged(prevPos);
        notifyItemChanged(position);
    }

    private @androidx.annotation.Nullable String resolveSenderName(final Message message) {
        try {
            return UIHelper.getMessageDisplayName(message);
        } catch (final Exception e) {
            return null;
        }
    }

    private @androidx.annotation.Nullable Bitmap resolveAvatar(final boolean received) {
        if (activity.avatarService() == null) return null;
        final int size = (int) activity.getResources()
                .getDimension(R.dimen.avatar_on_status_message);
        try {
            if (received && contact != null) {
                return activity.avatarService().get(contact, size);
            } else if (account != null) {
                return activity.avatarService().get(account, size, false);
            }
        } catch (final Exception ignored) {}
        return null;
    }

    private void cycleSpeed(AudioViewHolder holder) {
        int idx = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - currentSpeed) < 0.01f) {
                idx = i;
                break;
            }
        }
        currentSpeed = SPEEDS[(idx + 1) % SPEEDS.length];
        final int playingPos = indexOfUuid(playingUuid);
        if (playingPos >= 0) {
            speedTappedPosition = playingPos;
        }
        speedTappedTime = android.os.SystemClock.elapsedRealtime();
        if (speedHideRunnable != null) {
            handler.removeCallbacks(speedHideRunnable);
            speedHideRunnable = null;
        }
        // If not actively playing, schedule the pill to auto-hide.
        if (!playing) {
            final AudioViewHolder h = holder;
            speedHideRunnable = () -> {
                speedHideRunnable = null;
                speedTappedPosition = -1;
                if (h != null) {
                    h.speed.setVisibility(View.GONE);
                    h.audioAvatar.setVisibility(View.VISIBLE);
                }
            };
            handler.postDelayed(speedHideRunnable, SPEED_SHOW_DURATION_MS);
        }
        PreferenceManager.getDefaultSharedPreferences(activity)
                .edit().putFloat(PREF_PLAYBACK_SPEED, currentSpeed).apply();
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null) {
            svc.setSpeed(currentSpeed);
        }
        holder.speed.setText(getSpeedLabel(currentSpeed));
    }

    private static String getSpeedLabel(float speed) {
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) return SPEED_LABELS[i];
        }
        return "1\u00d7";
    }

    /** Fully stop service playback (and clear its notification). Not called on
     *  tab switch anymore — audio is meant to keep playing with its notification,
     *  like chat voice notes — but available if a caller wants a hard stop. */
    public void stopCurrent() {
        final VoiceNotePlaybackService svc = VoiceNotePlaybackService.get();
        if (svc != null) {
            final Context ctx = activity.getApplicationContext();
            ctx.startService(new Intent(ctx, VoiceNotePlaybackService.class)
                    .setAction(VoiceNotePlaybackService.ACTION_STOP));
        }
    }

    public void onDestroy() {
        VoiceNotePlaybackService.removeListener(this);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private long getTimestamp(AudioItem item) {
        if (item.attachment.getUri() != null && item.attachment.getUri().getPath() != null) {
            final File f = new File(item.attachment.getUri().getPath());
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

    static class AudioViewHolder extends RecyclerView.ViewHolder {
        final MaterialButton playPause;
        final WaveformView waveformView;
        final TextView runtime;
        final TextView speed;
        final TextView dateHeader;
        final TextView timeOfDay;
        final View audioBubble;
        final View audioBubbleWrapper;
        final ImageView audioAvatar;

        AudioViewHolder(@NonNull View itemView) {
            super(itemView);
            playPause = itemView.findViewById(R.id.play_pause);
            waveformView = itemView.findViewById(R.id.progress);
            runtime = itemView.findViewById(R.id.runtime);
            speed = itemView.findViewById(R.id.speed_button);
            dateHeader = itemView.findViewById(R.id.date_header);
            timeOfDay = itemView.findViewById(R.id.audio_time_of_day);
            audioBubble = itemView.findViewById(R.id.audio_bubble);
            audioBubbleWrapper = itemView.findViewById(R.id.audio_bubble_wrapper);
            audioAvatar = itemView.findViewById(R.id.audio_avatar);
        }
    }

    private static class AudioItem {
        final Attachment attachment;
        AudioItem(Attachment attachment) {
            this.attachment = attachment;
        }
    }
}
