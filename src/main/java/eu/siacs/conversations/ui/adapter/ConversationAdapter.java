package eu.siacs.conversations.ui.adapter;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.widget.ImageViewCompat;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import com.google.common.base.Optional;
import com.google.common.collect.Iterables;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ItemConversationBinding;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.ui.ConversationFragment;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.utils.IrregularUnicodeDetector;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.Jid;
import android.content.Intent;
import eu.siacs.conversations.ui.StoryViewerActivity;
import eu.siacs.conversations.xmpp.jingle.OngoingRtpSession;
import eu.siacs.conversations.xmpp.manager.ChatStateManager;
import eu.siacs.conversations.xmpp.manager.JingleManager;
import eu.siacs.conversations.xmpp.manager.StoryManager;
import im.conversations.android.xmpp.model.state.Composing;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public class ConversationAdapter
        extends RecyclerView.Adapter<ConversationAdapter.ConversationViewHolder> {

    private final XmppActivity activity;
    private final List<Conversation> conversations;
    private OnConversationClickListener listener;
    private java.util.function.Consumer<View> onFrameRecycledListener;
    private final Set<String> selectedUuids = new LinkedHashSet<>();
    // Brand red shared by the PING!!! preview and the "Draft:" label (matches
    // the web companion's #FF4B35).
    private static final int PING_RED = 0xFFFF4B35;

    public ConversationAdapter(XmppActivity activity, List<Conversation> conversations) {
        this.activity = activity;
        this.conversations = conversations;
        // Stable IDs let RecyclerView keep keyboard (D-pad) focus pinned to the
        // same chat across a notifyDataSetChanged — including the unconditional
        // rebind setFilter() does on every connect/sync tick. Without this the
        // focused row's ViewHolder is recycled and focus falls out of the list
        // (the cursor jumped up to the tab during sync).
        setHasStableIds(true);
    }

    @Override
    public long getItemId(final int position) {
        if (position < 0 || position >= conversations.size()) {
            return RecyclerView.NO_ID;
        }
        final Conversation conversation = conversations.get(position);
        final String uuid = conversation == null ? null : conversation.getUuid();
        if (uuid == null) {
            return RecyclerView.NO_ID;
        }
        // Stable 64-bit hash of the UUID string (a chat's UUID never changes),
        // so the same conversation keeps the same id regardless of position.
        long h = 1125899906842597L;
        for (int i = 0; i < uuid.length(); i++) {
            h = 31L * h + uuid.charAt(i);
        }
        return h;
    }

    @NonNull
    @Override
    public ConversationViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ConversationViewHolder(
                DataBindingUtil.inflate(
                        LayoutInflater.from(parent.getContext()),
                        R.layout.item_conversation,
                        parent,
                        false));
    }

    @Override
    public void onBindViewHolder(@NonNull ConversationViewHolder viewHolder, int position) {
        // Defensive: if this holder was previously mid-swipe in
        // ConversationsOverviewFragment's ItemTouchHelper and the data
        // set changed under it (background sync, reorder, search, etc.)
        // the foreground frame can still be sitting at a non-zero
        // translation. Without this reset the recycled view paints
        // shifted right with the leftover gesture state — including the
        // stuck blue mark-read tick — on a totally unrelated chat.
        viewHolder.binding.frame.setTranslationX(0f);
        viewHolder.binding.frame.setTranslationY(0f);
        // Hide the swipe check mark (behind the frame) on (re)bind so a
        // recycled row never shows a leftover tick.
        viewHolder.binding.swipeCheckMark.setVisibility(View.GONE);
        Conversation conversation = conversations.get(position);
        if (conversation == null) {
            return;
        }
        bind(viewHolder, conversation, false);
    }

    public void setOnFrameRecycledListener(final java.util.function.Consumer<View> listener) {
        this.onFrameRecycledListener = listener;
    }

    @Override
    public void onViewRecycled(@NonNull ConversationViewHolder viewHolder) {
        // Tell the fragment to drop this frame from the swipe-gesture state, so
        // an in-flight fly-out/bounce animator stops driving its translation now
        // that the holder is being reused for a different row.
        if (onFrameRecycledListener != null) {
            onFrameRecycledListener.accept(viewHolder.binding.frame);
        }
        // Same defence as onBindViewHolder, but on the way OUT of the
        // visible region. Recycled holders are returned to the pool; if
        // the frame still has a leftover translation it'll be visible
        // the instant the holder gets reused for a new row.
        viewHolder.binding.frame.setTranslationX(0f);
        viewHolder.binding.frame.setTranslationY(0f);
        viewHolder.binding.swipeCheckMark.setVisibility(View.GONE);
        super.onViewRecycled(viewHolder);
    }

    /**
     * Bind a conversation row. Shared with {@link ChatSearchAdapter} so the
     * search-result rows render identically to the chat-list rows — same
     * presence dot, same image / file preview icon, same draft / sender
     * prefix, same MUC status, same empty-chat handling. Without sharing
     * the two adapters drifted: the search row dropped presence dots, the
     * gallery icon for image messages turned into italic "image" text,
     * and empty chats with only a timestamp lost their subtitle row.
     *
     * @param suppressActiveHighlight true when the row should never paint
     *     the "currently-open conversation" or "selected" backgrounds —
     *     used by the search adapter so a filtered list reads uniformly.
     */
    public void bind(
            @NonNull final ConversationViewHolder viewHolder,
            @NonNull final Conversation conversation,
            final boolean suppressActiveHighlight) {
        CharSequence name = conversation.getName();
        if (name instanceof Jid) {
            viewHolder.binding.conversationName.setText(
                    IrregularUnicodeDetector.style(activity, (Jid) name));
        } else {
            viewHolder.binding.conversationName.setText("\u200E" + name);
        }

        final boolean rowSelected =
                !suppressActiveHighlight && selectedUuids.contains(conversation.getUuid());
        if (rowSelected) {
            viewHolder.binding.frame.setBackgroundColor(
                    MaterialColors.getColor(
                            viewHolder.binding.frame,
                            com.google.android.material.R.attr.colorSurfaceVariant));
        } else if (!suppressActiveHighlight
                && conversation == ConversationFragment.getConversation(activity)) {
            viewHolder.binding.frame.setBackgroundResource(
                    R.drawable.background_selected_item_conversation);
        } else {
            viewHolder.binding.frame.setBackgroundResource(0);
            viewHolder.binding.frame.setBackgroundColor(
                    MaterialColors.getColor(
                            viewHolder.binding.frame,
                            com.google.android.material.R.attr.colorSurface));
        }
        // A selected row's only tap action is to deselect, which shouldn't flash
        // the touch ripple over the selection highlight. Drop the ripple there;
        // keep it everywhere else (tap-to-open / tap-to-select). When restoring
        // it on the just-deselected row, the row is still in its pressed state
        // from that very tap, so a freshly-set RippleDrawable would replay the
        // ripple — force it unpressed and jump to the resting frame so the
        // deselect lands clean.
        // The row's touch ripple is wanted for tap-to-open, but in selection
        // mode a tap only toggles selection — and the ripple replaying over the
        // (de)selected row reads as an unwanted highlight flash. So drop the
        // ripple entirely whenever a selection is active, and restore it only
        // once back in normal mode AND the row is idle (installing a ripple onto
        // a still-pressed row would itself replay it — the deselect case).
        final View rowContent = viewHolder.binding.conversationRowContent;
        final boolean selectionActive = !suppressActiveHighlight && !selectedUuids.isEmpty();
        if (selectionActive) {
            rowContent.setBackground(null);
        } else {
            ensureRippleWhenIdle(rowContent);
        }

        final var service = activity.xmppConnectionService;
        final boolean hideNotForThisDevice = service != null && service.isHideHistoryEnabled();
        final long historyFloor =
                hideNotForThisDevice ? conversation.getAccount().getHistoryFloor() : 0L;
        final boolean hideDeleted = android.preference.PreferenceManager
                .getDefaultSharedPreferences(activity)
                .getBoolean(eu.siacs.conversations.AppSettings.HIDE_DELETED_MESSAGES, false);
        final Message message =
                conversation.getLatestVisibleMessage(historyFloor, hideNotForThisDevice, hideDeleted);
        final int status = message.getStatus();
        final int unreadCount = conversation.unreadCount(historyFloor, hideNotForThisDevice);
        // Pending voice requests show on the list like an unread count (until the
        // moderator opens the chat); fold them into the same badge.
        final int voiceRequestCount = conversation.getUnseenVoiceRequestCount();
        final int badgeCount = unreadCount + voiceRequestCount;
        final boolean isRead = conversation.isRead();
        // Check marks hidden from conversation list — only shown inside chats
        viewHolder.binding.messageStatus.setVisibility(View.GONE);
        // An in-progress / paused voice note shows as "Draft: Voice note" and
        // takes precedence over a text draft or the last message.
        final boolean voiceNoteDraft = conversation.hasVoiceNoteDraft();
        final Conversation.Draft draft =
                (!voiceNoteDraft && isRead) ? conversation.getDraft() : null;
        if (badgeCount > 0) {
            viewHolder.binding.unreadCount.setVisibility(View.VISIBLE);
            viewHolder.binding.unreadCount.setUnreadCount(badgeCount);
            final boolean shouldNotify = !conversation.isMuted()
                    && (conversation.alwaysNotify()
                            || conversation.hasUnreadMentionOrPrivate()
                            || voiceRequestCount > 0);
            viewHolder.binding.unreadCount.setMuted(!shouldNotify);
        } else {
            viewHolder.binding.unreadCount.setVisibility(View.GONE);
        }

        if (isRead) {
            viewHolder.binding.conversationName.setTypeface(null, Typeface.NORMAL);
        } else {
            viewHolder.binding.conversationName.setTypeface(null, Typeface.BOLD);
        }

        // Default sender-name colour (?colorOnSurfaceVariant) — set every bind so
        // the red "Draft:" below never bleeds onto a recycled non-draft row.
        viewHolder.binding.senderName.setTextColor(
                MaterialColors.getColor(
                        viewHolder.binding.senderName,
                        com.google.android.material.R.attr.colorOnSurfaceVariant));
        if (voiceNoteDraft) {
            // Render like a sent voice note: the audio (headphones) icon, no text.
            viewHolder.binding.conversationLastmsgImg.setImageResource(
                    R.drawable.ic_headphones_48dp);
            viewHolder.binding.conversationLastmsgImg.setVisibility(View.VISIBLE);
            viewHolder.binding.conversationLastmsg.setVisibility(View.GONE);
            viewHolder.binding.senderName.setText(R.string.draft);
            viewHolder.binding.senderName.setVisibility(View.VISIBLE);
            viewHolder.binding.senderName.setTextColor(PING_RED);
            viewHolder.binding.senderName.setTypeface(null, Typeface.ITALIC);
        } else if (draft != null) {
            viewHolder.binding.conversationLastmsgImg.setVisibility(View.GONE);
            viewHolder.binding.conversationLastmsg.setVisibility(View.VISIBLE);
            viewHolder.binding.conversationLastmsg.setText(draft.getMessage());
            viewHolder.binding.senderName.setText(R.string.draft);
            viewHolder.binding.senderName.setVisibility(View.VISIBLE);
            // Red "Draft:" label, matching the web companion.
            viewHolder.binding.senderName.setTextColor(PING_RED);
            viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.NORMAL);
            viewHolder.binding.senderName.setTypeface(null, Typeface.ITALIC);
        } else {
            final boolean fileAvailable = !message.isDeleted();
            final boolean showPreviewText;
            if (fileAvailable
                    && (message.isFileOrImage()
                            || message.treatAsDownloadable()
                            || message.isGeoUri())) {
                final var attachment = Attachment.of(message);
                final @DrawableRes int imageResource = MediaAdapter.getImageDrawable(attachment);
                showPreviewText = false;
                viewHolder.binding.conversationLastmsgImg.setImageResource(imageResource);
                viewHolder.binding.conversationLastmsgImg.setVisibility(View.VISIBLE);
            } else {
                viewHolder.binding.conversationLastmsgImg.setVisibility(View.GONE);
                showPreviewText = true;
            }
            final Pair<CharSequence, Boolean> preview =
                    UIHelper.getMessagePreview(
                            activity,
                            message,
                            viewHolder.binding.conversationLastmsg.getCurrentTextColor());
            if (showPreviewText) {
                final CharSequence previewText = UIHelper.shorten(preview.first);
                // Brand-red styling for 1:1 PING!!! — same gate and colour as
                // MessageAdapter so the sidebar preview matches the bubble.
                if (Message.PING_BODY.equals(message.getBody())
                        && conversation.getMode() == Conversation.MODE_SINGLE) {
                    final SpannableString ping = new SpannableString(previewText);
                    ping.setSpan(
                            new ForegroundColorSpan(PING_RED),
                            0,
                            ping.length(),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    viewHolder.binding.conversationLastmsg.setText(ping);
                } else {
                    viewHolder.binding.conversationLastmsg.setText(previewText);
                }
            } else {
                viewHolder.binding.conversationLastmsgImg.setContentDescription(preview.first);
            }
            viewHolder.binding.conversationLastmsg.setVisibility(
                    showPreviewText ? View.VISIBLE : View.GONE);
            if (preview.second) {
                if (isRead) {
                    viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.ITALIC);
                    viewHolder.binding.senderName.setTypeface(null, Typeface.NORMAL);
                } else {
                    viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.BOLD_ITALIC);
                    viewHolder.binding.senderName.setTypeface(null, Typeface.BOLD);
                }
            } else {
                if (isRead) {
                    viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.NORMAL);
                    viewHolder.binding.senderName.setTypeface(null, Typeface.NORMAL);
                } else {
                    viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.BOLD);
                    viewHolder.binding.senderName.setTypeface(null, Typeface.BOLD);
                }
            }
            if (status == Message.STATUS_RECEIVED) {
                if (conversation.getMode() == Conversation.MODE_MULTI) {
                    viewHolder.binding.senderName.setVisibility(View.VISIBLE);
                    final var displayName = UIHelper.getMessageDisplayName(message);
                    final var displayNameParts = displayName.split("\\s+");
                    // Skip when nickname only consists of blank chars
                    if (displayNameParts.length == 0) {
                        viewHolder.binding.senderName.setText(String.format("%s:", displayName));
                    } else {
                        viewHolder.binding.senderName.setText(
                                String.format("%s:", displayNameParts[0]));
                    }
                } else {
                    viewHolder.binding.senderName.setVisibility(View.GONE);
                }
            } else if (message.getType() != Message.TYPE_STATUS) {
                viewHolder.binding.senderName.setVisibility(View.VISIBLE);
                viewHolder.binding.senderName.setText(
                        String.format("%s:", activity.getString(R.string.me)));
            } else {
                viewHolder.binding.senderName.setVisibility(View.GONE);
            }
        }

        // MUC join state: when the room isn't joined (e.g. waiting for the
        // user to confirm a non-anonymous join, password required, kicked,
        // banned…), replace the subtitle with a status string so the row
        // visibly differs from a fully-joined chat.
        String mucStatus = null;
        if (draft == null && conversation.getMode() == Conversation.MODE_MULTI) {
            mucStatus = UIHelper.mucErrorSubtitle(
                    activity, conversation.getMucOptions().getError());
        }
        if (mucStatus != null) {
            viewHolder.binding.conversationLastmsgImg.setVisibility(View.GONE);
            viewHolder.binding.senderName.setVisibility(View.GONE);
            viewHolder.binding.conversationLastmsg.setVisibility(View.VISIBLE);
            viewHolder.binding.conversationLastmsg.setText(mucStatus);
            viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.ITALIC);
        }

        // Empty conversation (no draft, no real messages, no MUC error): drop
        // the subtitle row so the parent vertical LinearLayout collapses to
        // just the title row and centers it vertically — same pattern as
        // MaterialToolbar. EXCEPT when the row's right-side indicators
        // (pin star, mute bell, unread badge) have something to show:
        // those live INSIDE conversation_lastwrapper, so hiding the
        // wrapper would also hide them. In that case keep the wrapper
        // visible and blank out the left-side subtitle widgets instead,
        // so we don't render half a row of icons over recycled stale
        // text on the left. (Background: pinning an empty MUC used to
        // make the room sort to the top but never paint its star
        // because the wrapper hosting the star was hidden.)
        final boolean isEmpty = draft == null
                && mucStatus == null
                && message.getType() == Message.TYPE_STATUS
                && (message.getBody() == null || message.getBody().isEmpty());
        final boolean pinned = conversation.getBooleanAttribute(
                Conversation.ATTRIBUTE_PINNED_ON_TOP, false);
        final boolean keepWrapperForBadges =
                pinned || conversation.isMuted() || unreadCount > 0;
        if (isEmpty && keepWrapperForBadges) {
            viewHolder.binding.conversationLastwrapper.setVisibility(View.VISIBLE);
            viewHolder.binding.conversationLastmsg.setVisibility(View.GONE);
            viewHolder.binding.conversationLastmsgImg.setVisibility(View.GONE);
            viewHolder.binding.senderName.setVisibility(View.GONE);
        } else {
            viewHolder.binding.conversationLastwrapper.setVisibility(
                    isEmpty ? View.GONE : View.VISIBLE);
        }

        // Live "typing…" preview. When the peer (1:1) or a
        // group member is composing, override the subtitle with the typing
        // string in accent italics — applied last so it wins over the
        // draft / last-message / MUC-status branches above. It's transient:
        // ConversationsOverviewFragment.perRowHash() folds the chat state in,
        // so the row repaints (reverting to the normal preview) the moment
        // they stop. The text colour is explicitly reset on the else path so
        // a recycled row never carries the accent into a non-typing chat.
        final CharSequence typingPreview = getIncomingTypingPreview(conversation);
        if (typingPreview != null) {
            viewHolder.binding.conversationLastmsgImg.setVisibility(View.GONE);
            viewHolder.binding.senderName.setVisibility(View.GONE);
            viewHolder.binding.conversationLastwrapper.setVisibility(View.VISIBLE);
            viewHolder.binding.conversationLastmsg.setVisibility(View.VISIBLE);
            viewHolder.binding.conversationLastmsg.setText(typingPreview);
            viewHolder.binding.conversationLastmsg.setTypeface(null, Typeface.ITALIC);
            viewHolder.binding.conversationLastmsg.setTextColor(
                    MaterialColors.getColor(
                            viewHolder.binding.conversationLastmsg,
                            androidx.appcompat.R.attr.colorPrimary));
        } else {
            viewHolder.binding.conversationLastmsg.setTextColor(
                    MaterialColors.getColor(
                            viewHolder.binding.conversationLastmsg,
                            com.google.android.material.R.attr.colorOnSurfaceVariant));
        }

        final Optional<OngoingRtpSession> ongoingCall;
        if (conversation.getMode() == Conversational.MODE_MULTI) {
            ongoingCall = Optional.absent();
        } else {
            final var manager =
                    conversation.getAccount().getXmppConnection().getManager(JingleManager.class);
            ongoingCall = manager.getOngoingRtpConnection(conversation.getContact());
        }

        if (ongoingCall.isPresent()) {
            viewHolder.binding.notificationStatus.setVisibility(View.VISIBLE);
            viewHolder.binding.notificationStatus.setImageResource(
                    R.drawable.ic_phone_in_talk_24dp);
        } else {
            final long muted_till =
                    conversation.getLongAttribute(Conversation.ATTRIBUTE_MUTED_TILL, 0);
            if (muted_till == Long.MAX_VALUE) {
                viewHolder.binding.notificationStatus.setVisibility(View.VISIBLE);
                viewHolder.binding.notificationStatus.setImageResource(
                        R.drawable.ic_notifications_off_24dp);
            } else if (muted_till >= System.currentTimeMillis()) {
                viewHolder.binding.notificationStatus.setVisibility(View.VISIBLE);
                viewHolder.binding.notificationStatus.setImageResource(
                        R.drawable.ic_notifications_paused_24dp);
            } else if (conversation.alwaysNotify()) {
                viewHolder.binding.notificationStatus.setVisibility(View.GONE);
            } else {
                viewHolder.binding.notificationStatus.setVisibility(View.VISIBLE);
                viewHolder.binding.notificationStatus.setImageResource(
                        R.drawable.ic_notifications_none_24dp);
            }
        }

        long timestamp;
        if (draft != null) {
            timestamp = draft.getTimestamp();
        } else {
            timestamp = message.getTimeSent();
        }
        viewHolder.binding.pinnedOnTop.setVisibility(
                conversation.getBooleanAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, false)
                        ? View.VISIBLE
                        : View.GONE);
        final CharSequence timeText = UIHelper.readableTimeDifference(activity, timestamp);
        int enabledAccounts = 0;
        if (activity.xmppConnectionService != null) {
            for (final var a : activity.xmppConnectionService.getAccounts()) {
                if (a.isEnabled()) enabledAccounts++;
            }
        }
        if (enabledAccounts > 1) {
            // Beside the time, show which account this chat belongs to —
            // "account · 05:55 PM" — tinted with the account's XEP-0392 color.
            final String fullJid = conversation.getAccount().getJid().asBareJid().toString();
            final String label =
                    activity.xmppConnectionService.getAccountLabel(conversation.getAccount());
            final String sep = "  ·  ";
            final android.text.SpannableStringBuilder sb =
                    new android.text.SpannableStringBuilder(label);
            sb.setSpan(
                    new android.text.style.ForegroundColorSpan(
                            eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(fullJid)),
                    0, sb.length(), android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(sep).append(timeText);
            viewHolder.binding.conversationLastupdate.setText(sb);
        } else {
            viewHolder.binding.conversationLastupdate.setText(timeText);
        }
        AvatarWorkerTask.loadAvatar(
                conversation,
                viewHolder.binding.conversationImage,
                R.dimen.avatar_on_conversation_overview);
        // Presence dot for 1:1 chats
        final boolean showDots = android.preference.PreferenceManager
                .getDefaultSharedPreferences(activity)
                .getBoolean(eu.siacs.conversations.AppSettings.SHOW_PRESENCE_DOTS, true);
        if (showDots && conversation.getMode() == Conversational.MODE_SINGLE) {
            final var contact = conversation.getContact();
            final var shown = contact == null ? null : contact.getShownStatus();
            final int dotRes = eu.siacs.conversations.utils.UIHelper.presenceDotDrawable(shown);
            if (dotRes != 0) {
                viewHolder.binding.presenceDot.setBackgroundResource(dotRes);
                viewHolder.binding.presenceDot.setVisibility(View.VISIBLE);
            } else {
                viewHolder.binding.presenceDot.setVisibility(View.GONE);
            }
        } else {
            viewHolder.binding.presenceDot.setVisibility(View.GONE);
        }
        // Story ring indicator (hidden when offline)
        boolean anyOnline = false;
        if (activity.xmppConnectionService != null) {
            for (final var acc : activity.xmppConnectionService.getAccounts()) {
                if (acc.isOnlineAndConnected()) { anyOnline = true; break; }
            }
        }
        try {
            final var xmppConnection = conversation.getAccount().getXmppConnection();
            if (xmppConnection != null && anyOnline) {
                final var storyManager = xmppConnection.getManager(StoryManager.class);
                final Jid contactJid = conversation.getMode() == Conversational.MODE_SINGLE
                        ? conversation.getContact().getAddress().asBareJid()
                        : conversation.getAddress().asBareJid();
                if (storyManager.hasActiveStories(contactJid)
                        && !storyManager.isContactHidden(contactJid)) {
                    final boolean isOwnAccount = contactJid.equals(
                            conversation.getAccount().getJid().asBareJid());
                    final int ringRes;
                    if (!isOwnAccount && storyManager.hasUnviewedViewOnceStories(contactJid)) {
                        // One-time story still available → red ring.
                        ringRes = R.drawable.avatar_ring_view_once;
                    } else if (!isOwnAccount && storyManager.hasUnviewedStories(contactJid)) {
                        ringRes = R.drawable.avatar_ring_unviewed;
                    } else {
                        ringRes = R.drawable.avatar_ring_viewed;
                    }
                    viewHolder.binding.avatarFrame.setBackgroundResource(ringRes);
                    // Shrink the avatar's view bounds when the ring is on so
                    // the ShapeableImageView's circular shape clip applies to
                    // the smaller bounds (avoids the "square avatar on first
                    // bind" issue setPadding produced — the shape clip then
                    // wasn't redrawn until the next layout pass).
                    setAvatarRingSize(viewHolder.binding.conversationImage, true);
                    // Tap avatar opens story viewer (only if online)
                    final Jid storyJid = contactJid;
                    viewHolder.binding.conversationImage.setOnClickListener(v -> {
                        boolean online = false;
                        if (activity.xmppConnectionService != null) {
                            for (final var acc : activity.xmppConnectionService.getAccounts()) {
                                if (acc.isOnlineAndConnected()) { online = true; break; }
                            }
                        }
                        if (!online) {
                            android.widget.Toast.makeText(activity,
                                    R.string.account_status_offline, android.widget.Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (activity instanceof eu.siacs.conversations.ui.ConversationsActivity ca) {
                            ca.clearSearch();
                        }
                        final Intent intent = new Intent(activity, StoryViewerActivity.class);
                        intent.putExtra(StoryViewerActivity.EXTRA_CONTACT_JID, storyJid.toString());
                        // Mixed: play the view-once stories first (no cycling,
                        // closes when done). Once consumed the ring turns green
                        // and the next tap plays the normal stories.
                        try {
                            final var sm2 = conversation.getAccount().getXmppConnection()
                                    .getManager(StoryManager.class);
                            if (sm2.hasUnviewedViewOnceStories(storyJid)) {
                                intent.putExtra(StoryViewerActivity.EXTRA_VIEW_ONCE_FILTER, "viewonce");
                            }
                        } catch (final Exception ignored) {
                        }
                        activity.startActivity(intent);
                    });
                } else {
                    viewHolder.binding.avatarFrame.setBackground(null);
                    setAvatarRingSize(viewHolder.binding.conversationImage, false);
                    viewHolder.binding.conversationImage.setOnClickListener(v ->
                            listener.onConversationClick(v, conversation));
                }
            } else {
                viewHolder.binding.avatarFrame.setBackground(null);
                viewHolder.binding.conversationImage.setPadding(0, 0, 0, 0);
                viewHolder.binding.conversationImage.setOnClickListener(v ->
                        listener.onConversationClick(v, conversation));
            }
        } catch (final Exception e) {
            viewHolder.binding.avatarFrame.setBackground(null);
            viewHolder.binding.conversationImage.setPadding(0, 0, 0, 0);
            viewHolder.binding.conversationImage.setOnClickListener(v ->
                    listener.onConversationClick(v, conversation));
        }
        viewHolder.itemView.setOnClickListener(v -> listener.onConversationClick(v, conversation));
        // Keyboard: Space opens the story if this contact has one, else the chat
        // (the avatar click already encodes exactly that); Enter always opens
        // the chat via the row's default click.
        viewHolder.itemView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && keyCode == android.view.KeyEvent.KEYCODE_SPACE) {
                viewHolder.binding.conversationImage.performClick();
                return true;
            }
            return false; // Enter / D-pad center → default click → open chat
        });
    }

    /**
     * The "typing…" preview text when the peer (1:1) or a group member is
     * currently composing, else null. Mirrors the data the in-chat typing
     * indicator uses (ConversationFragment.updateStatusMessages): the
     * incoming ChatState for 1:1, and MucOptions.getUsersWithChatState for
     * groups. Only a Composing state counts — a Paused ("stopped typing")
     * state returns null so the row reverts to its normal preview.
     */
    private CharSequence getIncomingTypingPreview(final Conversation conversation) {
        try {
            if (conversation.getMode() == Conversational.MODE_SINGLE) {
                final var connection = conversation.getAccount().getXmppConnection();
                if (connection == null) return null;
                final var state =
                        connection
                                .getManager(ChatStateManager.class)
                                .getIncoming(conversation.getAddress());
                if (Objects.equals(state, Composing.class)) {
                    return activity.getString(R.string.typing_indicator);
                }
                return null;
            }
            final var usersChatState = conversation.getMucOptions().getUsersWithChatState(5);
            if (usersChatState.users().isEmpty()
                    || !Objects.equals(usersChatState.chatState(), Composing.class)) {
                return null;
            }
            if (usersChatState.users().size() == 1) {
                final var user = Iterables.getOnlyElement(usersChatState.users());
                return activity.getString(R.string.contact_is_typing, user.getDisplayName());
            }
            return activity.getString(
                    R.string.contacts_are_typing,
                    UIHelper.concatNames(usersChatState.users()));
        } catch (final Exception e) {
            return null;
        }
    }

    @Override
    public int getItemCount() {
        return conversations.size();
    }

    public void setConversationClickListener(OnConversationClickListener listener) {
        this.listener = listener;
    }

    public void insert(Conversation c, int position) {
        conversations.add(position, c);
        notifyDataSetChanged();
    }

    public void remove(Conversation conversation, int position) {
        conversations.remove(conversation);
        notifyItemRemoved(position);
    }

    /** Restore the row's tap ripple, but never while it's pressed — installing a
     *  RippleDrawable onto a pressed view immediately replays the ripple (the
     *  deselect flash). If pressed, wait a frame and retry; the press always
     *  clears. No-op when the ripple is already in place. */
    private void ensureRippleWhenIdle(final View content) {
        if (content.getBackground() != null) {
            return;
        }
        if (content.isPressed()) {
            content.post(() -> ensureRippleWhenIdle(content));
            return;
        }
        content.setBackgroundResource(selectableItemBackgroundRes());
        content.jumpDrawablesToCurrentState();
    }

    private int selectableItemBackgroundRes = 0;

    /** Resolve (once) the theme's ?android:selectableItemBackground ripple so a
     *  deselected row can have its touch feedback restored after a selected row
     *  had it cleared. */
    private int selectableItemBackgroundRes() {
        if (selectableItemBackgroundRes == 0) {
            final android.util.TypedValue tv = new android.util.TypedValue();
            activity.getTheme()
                    .resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            selectableItemBackgroundRes = tv.resourceId;
        }
        return selectableItemBackgroundRes;
    }

    public void toggleSelection(final String uuid) {
        if (!selectedUuids.remove(uuid)) {
            selectedUuids.add(uuid);
        }
        notifyDataSetChanged();
    }

    public boolean isSelected(final String uuid) {
        return selectedUuids.contains(uuid);
    }

    public Set<String> getSelectedUuids() {
        return selectedUuids;
    }

    public int getSelectedCount() {
        return selectedUuids.size();
    }

    public void clearSelections() {
        selectedUuids.clear();
        notifyDataSetChanged();
    }

    public List<Conversation> getSelectedConversations() {
        final List<Conversation> selected = new java.util.ArrayList<>();
        for (final Conversation c : conversations) {
            if (selectedUuids.contains(c.getUuid())) {
                selected.add(c);
            }
        }
        return selected;
    }

    /** Toggle the avatar's view bounds between full size (no ring) and a
     *  slightly smaller inset (ring active) so the ShapeableImageView's
     *  circular shape clip recomputes for the new bounds and the avatar
     *  stays a circle. setPadding alone doesn't re-clip the bg/image
     *  reliably and produced "square avatar on first bind". */
    private static void setAvatarRingSize(
            final com.google.android.material.imageview.ShapeableImageView image,
            final boolean ringActive) {
        final float density = image.getResources().getDisplayMetrics().density;
        final int outerPx = (int) (56 * density);
        // 8dp shrink total (4dp each side). Android centres the <shape>
        // <stroke> on the oval outline, so the outer half of the 2dp stroke
        // overflows the bounds and gets clipped — visible stroke ≈1dp at
        // the cardinal directions, leaving a 3dp gap to the avatar.
        final int innerPx = (int) (48 * density);
        final int target = ringActive ? innerPx : outerPx;
        final android.view.ViewGroup.LayoutParams lp = image.getLayoutParams();
        if (lp.width != target || lp.height != target) {
            lp.width = target;
            lp.height = target;
            if (lp instanceof android.widget.FrameLayout.LayoutParams flp) {
                flp.gravity = android.view.Gravity.CENTER;
            }
            image.setLayoutParams(lp);
        }
    }

    public interface OnConversationClickListener {
        void onConversationClick(View view, Conversation conversation);
    }

    public static class ConversationViewHolder extends RecyclerView.ViewHolder {
        public final ItemConversationBinding binding;

        public ConversationViewHolder(final ItemConversationBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
