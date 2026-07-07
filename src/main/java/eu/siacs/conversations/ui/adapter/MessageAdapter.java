package eu.siacs.conversations.ui.adapter;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Spannable;
import android.text.style.ClickableSpan;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.AttrRes;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.base.Joiner;
import com.google.common.base.Objects;
import com.google.common.base.Strings;
import com.google.common.collect.Collections2;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.Ints;
import de.gultsch.common.Linkify;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.databinding.ItemMessageDateBubbleBinding;
import eu.siacs.conversations.databinding.ItemMessageEndBinding;
import eu.siacs.conversations.databinding.ItemMessageRtpSessionBinding;
import eu.siacs.conversations.databinding.ItemMessageStartBinding;
import eu.siacs.conversations.databinding.ItemMessageStatusBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.DownloadableFile;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.Message.FileParams;
import eu.siacs.conversations.entities.RtpSessionStatus;
import eu.siacs.conversations.entities.Transferable;
import eu.siacs.conversations.persistance.DatabaseBackend;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.services.NotificationService;
import eu.siacs.conversations.ui.Activities;
import eu.siacs.conversations.ui.BindingAdapters;
import eu.siacs.conversations.ui.ConversationFragment;
import eu.siacs.conversations.ui.ConversationsActivity;
import eu.siacs.conversations.ui.MediaViewerActivity;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.service.AudioPlayer;
import eu.siacs.conversations.ui.text.DividerSpan;
import eu.siacs.conversations.ui.text.FixedURLSpan;
import eu.siacs.conversations.ui.text.QuoteSpan;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.ui.util.QuoteHelper;
import eu.siacs.conversations.ui.util.ViewUtil;
import eu.siacs.conversations.ui.widget.ClickableMovementMethod;
import eu.siacs.conversations.utils.CryptoHelper;
import eu.siacs.conversations.utils.Emoticons;
import eu.siacs.conversations.utils.GeoHelper;
import eu.siacs.conversations.utils.MessageUtils;
import eu.siacs.conversations.utils.StylingHelper;
import eu.siacs.conversations.utils.TimeFrameUtils;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.mam.MamReference;
import eu.siacs.conversations.xmpp.manager.MessageArchiveManager;
import im.conversations.android.xmpp.model.reactions.Restrictions;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MessageAdapter extends ArrayAdapter<Message> {

    public static final String BODY_DATE_SEPARATOR = "DATE_SEPARATOR";
    public static final String BODY_LOAD_MORE = "LOAD_MORE";
    public static final String BODY_LOCAL_TIME = "LOCAL_TIME";
    public static final String BODY_DND = "DND";
    private static final int END = 0;
    private static final int START = 1;
    private static final int STATUS = 2;
    private static final int DATE_SEPARATOR = 3;
    private static final int RTP_SESSION = 4;
    private final XmppActivity activity;
    private final AudioPlayer audioPlayer;
    private final eu.siacs.conversations.ui.service.OneTimeAudioController oneTimeAudio;
    private List<String> highlightedTerm = null;
    private final DisplayMetrics metrics;
    private OnContactPictureClicked mOnContactPictureClickedListener;
    private OnContactPictureLongClicked mOnContactPictureLongClickedListener;
    private BubbleDesign bubbleDesign = new BubbleDesign(false, false, false, true, true, false);
    private boolean forceShowAvatars = false;
    private final boolean mForceNames;
    private java.util.Set<String> selectedUuids = java.util.Collections.emptySet();
    // The single message the hardware-keyboard D-pad selection sits on, if any.
    private String navSelectedUuid = null;
    private Runnable onQuickReactionClicked;
    private OnQuoteClicked onQuoteClicked;

    public MessageAdapter(
            final XmppActivity activity, final List<Message> messages, final boolean forceNames) {
        super(activity, 0, messages);
        this.audioPlayer = new AudioPlayer(this);
        this.oneTimeAudio = new eu.siacs.conversations.ui.service.OneTimeAudioController(this);
        this.activity = activity;
        metrics = getContext().getResources().getDisplayMetrics();
        updatePreferences();
        this.mForceNames = forceNames;
    }

    public MessageAdapter(final XmppActivity activity, final List<Message> messages) {
        this(activity, messages, false);
    }

    public void setSelectedUuids(final java.util.Set<String> uuids) {
        this.selectedUuids = uuids != null ? uuids : java.util.Collections.emptySet();
    }

    /** Highlight the one bubble the keyboard selection is on (null clears it). */
    public void setNavSelectedUuid(final String uuid) {
        this.navSelectedUuid = uuid;
    }

    public String getNavSelectedUuid() {
        return navSelectedUuid;
    }

    /** Fired when voice-note playback auto-advances to a different message, so
     *  the keyboard highlight can follow the playing track. */
    public interface OnPlayingTrackChanged {
        void onPlayingTrackChanged(String fromUuid, String toUuid);
    }

    private OnPlayingTrackChanged onPlayingTrackChanged;

    public void setOnPlayingTrackChanged(final OnPlayingTrackChanged listener) {
        this.onPlayingTrackChanged = listener;
    }

    public void dispatchPlayingTrackChanged(final String fromUuid, final String toUuid) {
        if (onPlayingTrackChanged != null) {
            onPlayingTrackChanged.onPlayingTrackChanged(fromUuid, toUuid);
        }
    }

    /** Cycle the voice-note playback speed (keyboard 'p' while playing). */
    public void cyclePlaybackSpeed() {
        audioPlayer.cycleSpeed(activity);
    }

    /** Cycle the speed pinned to a specific voice note — for the keyboard 'p'
     *  shortcut on a highlighted note that has finished playing, so the pill
     *  re-shows / re-lingers on that bubble. */
    public void cyclePlaybackSpeedForMessage(final Message message) {
        audioPlayer.cycleSpeed(activity, message);
    }

    public void setOnQuickReactionClicked(final Runnable listener) {
        this.onQuickReactionClicked = listener;
    }

    /** Fired when the user taps a quoted/replied snippet — the fragment
     *  jumps to and flashes {@code original}. */
    public interface OnQuoteClicked {
        void onQuoteClicked(Message original);
    }

    public void setOnQuoteClicked(final OnQuoteClicked listener) {
        this.onQuoteClicked = listener;
    }

    /** Optional tap handler for a whole message bubble. Only wired when set (the
     *  search-results screen uses it to highlight a tapped result); the chat
     *  leaves it null so bubble taps keep their normal per-element behaviour. */
    public interface OnMessageBoxClicked {
        void onMessageBoxClicked(Message message);
    }

    private OnMessageBoxClicked onMessageBoxClicked;

    public void setOnMessageBoxClicked(final OnMessageBoxClicked listener) {
        this.onMessageBoxClicked = listener;
    }

    private void dispatchQuoteClick(final Message original) {
        if (original != null && onQuoteClicked != null) {
            onQuoteClicked.onQuoteClicked(original);
        }
    }

    /**
     * Resolve the message that a reply/quote bubble points at — the message it
     * quotes — mirroring the tap-to-jump wiring (media/URL quote via
     * findMessageByBody, text quote via findMessageByQuotedText). Returns null
     * when {@code message} doesn't quote anything we can locate. Used by the
     * keyboard navigation so Enter/Space on a reply jumps to its source.
     */
    public Message resolveQuotedOriginal(final Message message) {
        if (message == null
                || !(message.getConversation() instanceof Conversation conversation)) {
            return null;
        }
        final String rawBody = message.getBody();
        if (rawBody == null || rawBody.isEmpty()) {
            return null;
        }
        // Only an actual reply/quote bubble (body has a ">"/"»" quote start)
        // resolves to an original. Without this, a plain location/media/URL
        // message whose body itself looks like a "geo:"/URL line would be
        // mistaken for a quote — so Enter/Space would jump to a match instead
        // of opening it (e.g. tapping "Show location").
        if (!QuoteHelper.bodyContainsQuoteStart(rawBody)) {
            return null;
        }
        final String quotedUrl = extractQuotedUrl(rawBody);
        if (quotedUrl != null) {
            Message q = conversation.findMessageByBody(quotedUrl);
            if (q == null) {
                q = DatabaseBackend.getInstance(activity)
                        .findMessageByBody(conversation, quotedUrl);
            }
            if (q != null) {
                return q;
            }
        }
        final String quotedText = extractQuotedText(rawBody);
        if (quotedText != null && !quotedText.isEmpty()) {
            final String selfUuid = message.getUuid();
            Message original = conversation.findMessageByQuotedText(quotedText, selfUuid);
            if (original == null) {
                original = DatabaseBackend.getInstance(activity)
                        .findMessageByQuotedText(conversation, quotedText, selfUuid);
            }
            return original;
        }
        return null;
    }

    private static void resetClickListener(View... views) {
        for (View view : views) {
            view.setOnClickListener(null);
        }
    }

    private static void resetImageMargin(final BubbleMessageItemViewHolder viewHolder) {
        try {
            final View ip = (View) viewHolder.image().getParent();
            if (ip != null) {
                final var mlp = (android.view.ViewGroup.MarginLayoutParams) ip.getLayoutParams();
                if (mlp.topMargin != 0) {
                    mlp.topMargin = 0;
                    ip.setLayoutParams(mlp);
                }
            }
        } catch (final Exception ignored) {}
    }

    public void flagScreenOn() {
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    public void flagScreenOff() {
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    public void setVolumeControl(final int stream) {
        activity.setVolumeControlStream(stream);
    }

    public void setOnContactPictureClicked(OnContactPictureClicked listener) {
        this.mOnContactPictureClickedListener = listener;
    }

    public Activity getActivity() {
        return activity;
    }

    public void setOnContactPictureLongClicked(OnContactPictureLongClicked listener) {
        this.mOnContactPictureLongClickedListener = listener;
    }

    @Override
    public int getViewTypeCount() {
        return 5;
    }

    private static int getItemViewType(final Message message, final boolean alignStart) {
        if (message.getType() == Message.TYPE_STATUS) {
            if (BODY_DATE_SEPARATOR.equals(message.getBody())) {
                return DATE_SEPARATOR;
            } else {
                return STATUS;
            }
        } else if (message.getType() == Message.TYPE_RTP_SESSION) {
            return RTP_SESSION;
        } else if (message.getStatus() <= Message.STATUS_RECEIVED || alignStart) {
            return START;
        } else {
            return END;
        }
    }

    @Override
    public int getItemViewType(final int position) {
        return getItemViewType(getItem(position), bubbleDesign.alignStart);
    }

    private void resetAudioLayoutOverrides(final BubbleMessageItemViewHolder viewHolder) {
        final View timeRow = ((View) viewHolder.time().getParent());
        if (timeRow != null) {
            timeRow.setTranslationY(0);
            final float d = timeRow.getResources().getDisplayMetrics().density;
            final var lp = timeRow.getLayoutParams();
            if (lp instanceof android.view.ViewGroup.MarginLayoutParams mlp) {
                mlp.topMargin = (int) (4 * d);
                mlp.bottomMargin = (int) (4 * d);
                timeRow.setLayoutParams(mlp);
            }
        }
        final android.view.ViewGroup audioPlayer = viewHolder.audioPlayer();
        final View waveform = audioPlayer.findViewById(R.id.progress);
        if (waveform != null) waveform.setTranslationY(0);
        final View innerContainer = (View) audioPlayer.getParent();
        if (innerContainer instanceof android.widget.LinearLayout ll) {
            ll.setGravity(android.view.Gravity.CENTER_VERTICAL);
        }
    }

    private void displayStatus(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        final int status = message.getStatus();
        final boolean error;
        final Transferable transferable = message.getTransferable();
        final boolean sent = status != Message.STATUS_RECEIVED;
        final boolean showUserNickname =
                message.getConversation().getMode() == Conversation.MODE_MULTI
                        && viewHolder instanceof StartBubbleMessageItemViewHolder;
        final String fileSize;
        if (message.isFileOrImage()
                || transferable != null
                || MessageUtils.unInitiatedButKnownSize(message)) {
            final FileParams params = message.getFileParams();
            fileSize = params.size != null ? UIHelper.filesizeToString(params.size) : null;
            if (message.getStatus() == Message.STATUS_SEND_FAILED
                    || (transferable != null
                            && (transferable.getStatus() == Transferable.STATUS_FAILED
                                    || transferable.getStatus()
                                            == Transferable.STATUS_CANCELLED))) {
                error = true;
            } else {
                error = message.getStatus() == Message.STATUS_SEND_FAILED;
            }
        } else {
            fileSize = null;
            error = message.getStatus() == Message.STATUS_SEND_FAILED;
        }

        if (sent) {
            final @DrawableRes Integer receivedIndicator =
                    getMessageStatusAsDrawable(message, status);
            if (receivedIndicator == null) {
                viewHolder.indicatorReceived().setVisibility(View.INVISIBLE);
            } else {
                viewHolder.indicatorReceived().setImageResource(receivedIndicator);
                if (status == Message.STATUS_SEND_FAILED) {
                    setImageTintError(viewHolder.indicatorReceived());
                    viewHolder.indicatorReceived().setOnClickListener(v -> {
                        if (mOnErrorIconClickedListener != null) {
                            mOnErrorIconClickedListener.onErrorIconClicked(message);
                        }
                    });
                } else if (message.getConversation().getMode() == Conversation.MODE_SINGLE
                        && isBeforeOrAtReadPoint(message)) {
                    // 1:1 only: blue indicates "the single peer has read it".
                    // MUCs (private or public) deliberately don't get a blue
                    // tint — readership semantics in a group are too noisy to
                    // convey in a single icon (which member? all? since when?),
                    // so we keep the bubble-tone check for groups.
                    ImageViewCompat.setImageTintList(
                            viewHolder.indicatorReceived(),
                            ColorStateList.valueOf(
                                    ContextCompat.getColor(
                                            viewHolder.indicatorReceived().getContext(),
                                            R.color.blue500)));
                    viewHolder.indicatorReceived().setOnClickListener(null);
                    viewHolder.indicatorReceived().setClickable(false);
                } else {
                    setImageTint(viewHolder.indicatorReceived(), bubbleColor);
                    viewHolder.indicatorReceived().setOnClickListener(null);
                    viewHolder.indicatorReceived().setClickable(false);
                }
                viewHolder.indicatorReceived().setVisibility(View.VISIBLE);
            }
        } else {
            viewHolder.indicatorReceived().setVisibility(View.GONE);
        }
        final var additionalStatusInfo = getAdditionalStatusInfo(message, status);

        if (error && sent) {
            viewHolder
                    .time()
                    .setTextColor(
                            MaterialColors.getColor(
                                    viewHolder.time(), androidx.appcompat.R.attr.colorError));
        } else {
            setTextColor(viewHolder.time(), bubbleColor);
        }
        if (message.getEncryption() == Message.ENCRYPTION_NONE) {
            viewHolder.indicatorSecurity().setVisibility(View.GONE);
        } else {
            boolean verified = false;
            if (message.getEncryption() == Message.ENCRYPTION_AXOLOTL) {
                final FingerprintStatus fingerprintStatus =
                        message.getConversation()
                                .getAccount()
                                .getAxolotlService()
                                .getFingerprintTrust(message.getFingerprint());
                if (fingerprintStatus != null && fingerprintStatus.isVerified()) {
                    verified = true;
                }
            }
            if (verified) {
                viewHolder.indicatorSecurity().setImageResource(R.drawable.ic_verified_user_24dp);
            } else {
                viewHolder.indicatorSecurity().setImageResource(R.drawable.ic_lock_24dp);
            }
            if (error && sent) {
                setImageTintError(viewHolder.indicatorSecurity());
            } else {
                setImageTint(viewHolder.indicatorSecurity(), bubbleColor);
            }
            viewHolder.indicatorSecurity().setVisibility(View.VISIBLE);
        }

        if (message.edited()) {
            viewHolder.indicatorEdit().setVisibility(View.VISIBLE);
            if (error && sent) {
                setImageTintError(viewHolder.indicatorEdit());
            } else {
                setImageTint(viewHolder.indicatorEdit(), bubbleColor);
            }
        } else {
            viewHolder.indicatorEdit().setVisibility(View.GONE);
        }

        final String formattedTime =
                UIHelper.readableTimeDifferenceFull(getContext(), message.getTimeSent());
        final String bodyLanguage = message.getBodyLanguage();
        final ImmutableList.Builder<String> timeInfoBuilder = new ImmutableList.Builder<>();

        // Voice notes already carry the sender's avatar in the player and
        // their duration as the inline timecode, so prefixing "Sender · "
        // to the row below is redundant noise. Mirrors the same gate the
        // companion's chat.js uses on the footer.
        final boolean isVoiceNote = message.isFileOrImage()
                && message.getFileParams().runtime > 0
                && message.getFileParams().width <= 0;
        if ((mForceNames || showUserNickname) && !isVoiceNote) {
            final String displayName = UIHelper.getMessageDisplayName(message);
            if (displayName != null) {
                timeInfoBuilder.add(displayName);
            }
        }
        // Suppress file size on plain image bubbles (TYPE_IMAGE) — the
        // image itself is the message and "287.3 KB · …" reads as noise.
        // Same for videos (by mime type, since their duration metadata — and
        // thus runtime — may be missing) and voice notes (runtime > 0).
        final String mediaMime = message.getMimeType();
        final boolean isVideo = mediaMime != null && mediaMime.startsWith("video/");
        if (fileSize != null
                && !(message.isFileOrImage() && message.getFileParams().runtime > 0)
                && !isVideo
                && message.getType() != Message.TYPE_IMAGE
                // View-once media: the "(1)" badge is the bubble's info — the
                // file size reads as noise (and varies by send quality).
                && !message.isViewOnce()) {
            timeInfoBuilder.add(fileSize);
        }
        if (bodyLanguage != null) {
            timeInfoBuilder.add(bodyLanguage.toUpperCase(Locale.US));
        }
        // Disappearing-message duration tag (24h/7d/90d) just before the time.
        if (message.getEphemeralTimer() > 0) {
            timeInfoBuilder.add(
                    eu.siacs.conversations.utils.EphemeralMessages.shortLabel(
                            message.getEphemeralTimer()));
        }
        // for space reasons we display only 'additional status info' (send progress or concrete
        // failure reason) or the time
        if (additionalStatusInfo != null) {
            timeInfoBuilder.add(additionalStatusInfo);
        } else {
            timeInfoBuilder.add(formattedTime);
        }
        final var timeInfo = timeInfoBuilder.build();
        final String timeText = Joiner.on(" · ").join(timeInfo);
        CharSequence timeDisplay = timeText;
        if (showUserNickname) {
            final String displayName = UIHelper.getMessageDisplayName(message);
            if (displayName != null && timeText.startsWith(displayName)) {
                final android.text.SpannableString spannable = new android.text.SpannableString(timeText);
                spannable.setSpan(
                        new android.text.style.ForegroundColorSpan(
                                eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(displayName)),
                        0, displayName.length(),
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                timeDisplay = spannable;
            }
        }
        viewHolder.time().setText(timeDisplay);
    }

    public static @DrawableRes Integer getMessageStatusAsDrawable(
            final Message message, final int status) {
        final var transferable = message.getTransferable();
        return switch (status) {
            case Message.STATUS_WAITING -> R.drawable.ic_more_horiz_24dp;
            case Message.STATUS_UNSEND -> transferable == null ? null : R.drawable.ic_upload_24dp;
            case Message.STATUS_SEND -> R.drawable.ic_done_24dp;
            case Message.STATUS_SEND_RECEIVED, Message.STATUS_SEND_DISPLAYED ->
                    R.drawable.ic_done_all_24dp;
            case Message.STATUS_SEND_FAILED -> {
                final String errorMessage = message.getErrorMessage();
                if (Message.ERROR_MESSAGE_CANCELLED.equals(errorMessage)) {
                    yield R.drawable.ic_cancel_24dp;
                } else {
                    yield R.drawable.ic_error_24dp;
                }
            }
            case Message.STATUS_OFFERED -> R.drawable.ic_p2p_24dp;
            default -> null;
        };
    }

    private static boolean isBeforeOrAtReadPoint(final Message message) {
        if (message.getStatus() == Message.STATUS_SEND_DISPLAYED) {
            return true;
        }
        Message m = message.next();
        while (m != null) {
            if (m.getStatus() == Message.STATUS_SEND_DISPLAYED) {
                return true;
            }
            m = m.next();
        }
        return false;
    }

    @Nullable
    private String getAdditionalStatusInfo(final Message message, final int mergedStatus) {
        final String additionalStatusInfo;
        if (mergedStatus == Message.STATUS_SEND_FAILED) {
            final String errorMessage = Strings.nullToEmpty(message.getErrorMessage());
            final String[] errorParts = errorMessage.split("\\u001f", 2);
            if (errorParts.length == 2 && errorParts[0].equals("file-too-large")) {
                additionalStatusInfo = getContext().getString(R.string.file_too_large);
            } else {
                additionalStatusInfo = null;
            }
        } else if (mergedStatus == Message.STATUS_UNSEND) {
            final var transferable = message.getTransferable();
            if (transferable == null) {
                return null;
            }
            // Voice notes show just the bare percentage (no "Sending" prefix) —
            // the bubble is already obviously an in-flight voice note.
            final boolean isVoiceNote = message.isFileOrImage()
                    && message.getFileParams().runtime > 0
                    && message.getFileParams().width <= 0;
            return getContext()
                    .getString(
                            isVoiceNote ? R.string.sending_percentage : R.string.sending_file,
                            transferable.getProgress());
        } else {
            additionalStatusInfo = null;
        }
        return additionalStatusInfo;
    }

    private void displayInfoMessage(
            BubbleMessageItemViewHolder viewHolder,
            CharSequence text,
            final BubbleColor bubbleColor) {
        viewHolder.downloadButton().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        viewHolder.messageBody().setVisibility(View.VISIBLE);
        viewHolder.messageBody().setText(text);
        setTextSize(viewHolder.messageBody(), this.bubbleDesign.largeFont);
        viewHolder.messageBody().setTypeface(null, Typeface.ITALIC);
        viewHolder
                .messageBody()
                .setTextColor(bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor));
        viewHolder.messageBody().setTextIsSelectable(false);
    }

    private void displayEmojiMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final String body,
            final BubbleColor bubbleColor) {
        viewHolder.downloadButton().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        viewHolder.messageBody().setTypeface(null, Typeface.NORMAL);
        viewHolder.messageBody().setVisibility(View.VISIBLE);
        setTextColor(viewHolder.messageBody(), bubbleColor);
        final Spannable span = new SpannableString(body);
        float size = Emoticons.isEmoji(body) ? 3.0f : 2.0f;
        span.setSpan(
                new RelativeSizeSpan(size), 0, body.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        viewHolder.messageBody().setText(span);
    }

    private void applyQuoteSpan(
            final TextView textView,
            SpannableStringBuilder body,
            int start,
            int end,
            final BubbleColor bubbleColor) {
        if (start > 1 && !"\n\n".equals(body.subSequence(start - 2, start).toString())) {
            body.insert(start++, "\n");
            body.setSpan(
                    new DividerSpan(false), start - 2, start, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            end++;
        }
        if (end < body.length() - 1 && !"\n\n".equals(body.subSequence(end, end + 2).toString())) {
            body.insert(end, "\n");
            body.setSpan(new DividerSpan(false), end, end + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        final DisplayMetrics metrics = getContext().getResources().getDisplayMetrics();
        body.setSpan(
                new QuoteSpan(bubbleToOnSurfaceVariant(textView, bubbleColor), metrics),
                start,
                end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        body.setSpan(
                new RelativeSizeSpan(0.93f),
                start,
                end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * Applies QuoteSpan to group of lines which starts with > or » characters. Appends likebreaks
     * and applies DividerSpan to them to show a padding between quote and text.
     */
    private boolean handleTextQuotes(
            final TextView textView,
            final SpannableStringBuilder body,
            final BubbleColor bubbleColor) {
        boolean startsWithQuote = false;
        int quoteDepth = 1;
        while (QuoteHelper.bodyContainsQuoteStart(body) && quoteDepth <= Config.QUOTE_MAX_DEPTH) {
            char previous = '\n';
            int lineStart = -1;
            int lineTextStart = -1;
            int quoteStart = -1;
            for (int i = 0; i <= body.length(); i++) {
                char current = body.length() > i ? body.charAt(i) : '\n';
                if (lineStart == -1) {
                    if (previous == '\n') {
                        if (i < body.length() && QuoteHelper.isPositionQuoteStart(body, i)) {
                            // Line start with quote
                            lineStart = i;
                            if (quoteStart == -1) quoteStart = i;
                            if (i == 0) startsWithQuote = true;
                        } else if (quoteStart >= 0) {
                            // Line start without quote, apply spans there
                            applyQuoteSpan(textView, body, quoteStart, i - 1, bubbleColor);
                            quoteStart = -1;
                        }
                    }
                } else {
                    // Remove extra spaces between > and first character in the line
                    // > character will be removed too
                    if (current != ' ' && lineTextStart == -1) {
                        lineTextStart = i;
                    }
                    if (current == '\n') {
                        body.delete(lineStart, lineTextStart);
                        i -= lineTextStart - lineStart;
                        if (i == lineStart) {
                            // Avoid empty lines because span over empty line can be hidden
                            body.insert(i++, " ");
                        }
                        lineStart = -1;
                        lineTextStart = -1;
                    }
                }
                previous = current;
            }
            if (quoteStart >= 0) {
                // Apply spans to finishing open quote
                applyQuoteSpan(textView, body, quoteStart, body.length(), bubbleColor);
            }
            quoteDepth++;
        }
        return startsWithQuote;
    }

    /** Returns emoji + label for a URL based on its extension, matching web companion. */
    private static String getMediaLabelFromUrl(final String url) {
        if (url == null) return "📎 File";
        final String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("geo:")) return "📍 Location";
        if (lower.matches(".*\\.(jpe?g|png|webp|svg|gif)(#.*)?$")) return "📷 Photo";
        if (lower.matches(".*\\.(mp4|webm|mov|mkv|avi|3gp)(#.*)?$")) return "🎥 Video";
        if (lower.matches(".*\\.(ogg|oga|opus|mp3|m4a|aac|wav)(#.*)?$")) return "🎤 Voice note";
        if (lower.matches(".*\\.pdf(#.*)?$")) return "📄 PDF";
        return "📎 File";
    }

    /** True when the URL points at known media (or a geo: URI) — i.e. when the
     *  emoji label from {@link #getMediaLabelFromUrl} is something more
     *  specific than the generic "📎 File" fallback. Plain website URLs return
     *  false so they can stay clickable instead of being replaced by a label. */
    private static boolean isKnownMediaUrl(final String url) {
        if (url == null) return false;
        final String lower = url.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("geo:")
                || lower.matches(".*\\.(jpe?g|png|webp|svg|gif)(#.*)?$")
                || lower.matches(".*\\.(mp4|webm|mov|mkv|avi|3gp)(#.*)?$")
                || lower.matches(".*\\.(ogg|oga|opus|mp3|m4a|aac|wav)(#.*)?$")
                || lower.matches(".*\\.pdf(#.*)?$");
    }

    /** A plain http(s) website URL (not a direct media/geo link). */
    private static boolean isWebUrl(final String url) {
        if (url == null) return false;
        final String lower = url.toLowerCase(java.util.Locale.ROOT);
        return (lower.startsWith("http://") || lower.startsWith("https://"))
                && !isKnownMediaUrl(url);
    }


    @Nullable
    private static String extractQuotedUrl(final String body) {
        if (body == null) return null;
        for (final String line : body.split("\n")) {
            String stripped = line;
            while (stripped.startsWith(">")) {
                stripped = stripped.substring(1);
                if (stripped.startsWith(" ")) {
                    stripped = stripped.substring(1);
                }
            }
            stripped = stripped.trim();
            if (stripped.startsWith("https://") || stripped.startsWith("http://")
                    || stripped.startsWith("aesgcm://") || stripped.startsWith("geo:")) {
                return stripped;
            }
        }
        return null;
    }

    /**
     * Whether {@code url} sits on the FIRST line of the quote block — i.e. the
     * deepest nested quote, which renders at the top of the stack. Only a link
     * in that position collapses to a "🔗 Link" emoji label; a link further
     * down (a shallower quote, or the reply itself) stays as a clickable URL.
     */
    private static boolean isUrlOnDeepestQuotedLine(final String body, final String url) {
        if (body == null || url == null) return false;
        final int nl = body.indexOf('\n');
        String stripped = nl >= 0 ? body.substring(0, nl) : body;
        while (stripped.startsWith(">")) {
            stripped = stripped.substring(1);
            if (stripped.startsWith(" ")) {
                stripped = stripped.substring(1);
            }
        }
        return stripped.trim().equals(url);
    }

    /**
     * Reconstruct the original body from a top-level text quote — the leading
     * run of lines starting with {@code >}/{@code »}, stripped of one quote
     * marker (+ optional space) per line and re-joined. Used to resolve the
     * quoted-to message via {@link Conversation#findMessageByBody} so a tap on
     * the quote can jump to it. Stops at the first non-quote line (the reply
     * text). Best-effort: returns null when there's no leading quote.
     */
    @Nullable
    private static String extractQuotedText(final String body) {
        if (body == null) return null;
        final StringBuilder sb = new StringBuilder();
        for (final String line : body.split("\n", -1)) {
            if (line.startsWith(">") || line.startsWith("»")) {
                String stripped = line.substring(1);
                if (stripped.startsWith(" ")) stripped = stripped.substring(1);
                if (sb.length() > 0) sb.append('\n');
                sb.append(stripped);
            } else {
                break;
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static int countQuoteDepth(final String body) {
        if (body == null) return 1;
        int depth = 0;
        int i = 0;
        while (i < body.length() && body.charAt(i) == '>') {
            depth++;
            i++;
            if (i < body.length() && body.charAt(i) == ' ') i++;
        }
        return Math.max(depth, 1);
    }

    private void showQuoteMediaThumb(
            final BubbleMessageItemViewHolder viewHolder,
            final Message quotedMessage,
            final boolean fromMemory,
            final SpannableStringBuilder body,
            final String quotedUrl,
            final BubbleColor bubbleColor) {
        viewHolder.quoteMediaContainer().setVisibility(View.VISIBLE);
        viewHolder.quoteMediaPipe().setBackgroundColor(
                bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor));
        viewHolder.quoteMediaPreview().setVisibility(View.VISIBLE);
        viewHolder.quoteMediaIcon().setVisibility(View.GONE);
        viewHolder.quoteMediaLabel().setVisibility(View.GONE);
        viewHolder.quoteMediaButton().setVisibility(View.GONE);
        viewHolder.quoteAudioPlayer().setVisibility(View.GONE);
        // Reserve the thumbnail's final size BEFORE the bitmap arrives, the
        // same way displayMediaPreviewMessage() does for the main image.
        // Otherwise the preview lays out at its minHeight (36dp) and only
        // grows to its actual height (up to 100dp) once loadBitmap() finishes
        // — which, on a cold open (e.g. after force-close, nothing cached),
        // happens AFTER the list already computed its scroll-to-bottom offset,
        // leaving the chat scrolled a bit up. A fixed, aspect-correct size
        // keeps the row height stable from the first layout pass.
        final ImageView quotePreview = viewHolder.quoteMediaPreview();
        final FileParams quoteParams = quotedMessage.getFileParams();
        final float quoteMaxSide = 100 * metrics.density;
        final float quoteMinHeight = 36 * metrics.density;
        final int quoteW;
        final int quoteH;
        if (quoteParams != null && quoteParams.width > 0 && quoteParams.height > 0) {
            if (quoteParams.width <= quoteParams.height) {
                quoteH = (int) quoteMaxSide;
                quoteW = (int) (quoteParams.width / ((double) quoteParams.height / quoteMaxSide));
            } else {
                quoteW = (int) quoteMaxSide;
                quoteH = (int) (quoteParams.height / ((double) quoteParams.width / quoteMaxSide));
            }
        } else {
            quoteW = (int) quoteMaxSide;
            quoteH = (int) quoteMaxSide;
        }
        final android.view.ViewGroup.LayoutParams quoteLp = quotePreview.getLayoutParams();
        quoteLp.width = quoteW;
        quoteLp.height = Math.max(quoteH, (int) quoteMinHeight);
        quotePreview.setLayoutParams(quoteLp);
        activity.loadBitmap(quotedMessage, viewHolder.quoteMediaPreview());
        // Tapping the quoted thumbnail (or anywhere on the quote strip)
        // jumps to the original message and flashes it, rather
        // than opening the media inline — you open it from the real message
        // once you're there.
        viewHolder.quoteMediaPreview().setOnClickListener(v -> dispatchQuoteClick(quotedMessage));
        viewHolder.quoteMediaContainer().setOnClickListener(v -> dispatchQuoteClick(quotedMessage));
        // Jumping to a quote isn't a "select" action — suppress the default
        // View click sound so tapping an image/video quote stays silent, like
        // tapping a text quote (a ClickableSpan plays no sound).
        viewHolder.quoteMediaPreview().setSoundEffectsEnabled(false);
        viewHolder.quoteMediaContainer().setSoundEffectsEnabled(false);
        removeAllQuotedText(body);
        final String mime = quotedMessage.getMimeType();
        if (mime != null && mime.startsWith("video/")) {
            viewHolder.quoteMediaPlayOverlay().setVisibility(View.VISIBLE);
        } else {
            viewHolder.quoteMediaPlayOverlay().setVisibility(View.GONE);
        }
    }

    private void showQuoteMediaNonImage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message quotedMessage,
            final SpannableStringBuilder body,
            final String quotedUrl,
            final BubbleColor bubbleColor) {
        viewHolder.quoteMediaContainer().setVisibility(View.VISIBLE);
        viewHolder.quoteMediaPipe().setBackgroundColor(
                bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor));
        viewHolder.quoteMediaPreview().setVisibility(View.GONE);
        viewHolder.quoteMediaPreview().setOnClickListener(null);
        viewHolder.quoteMediaIcon().setVisibility(View.GONE);
        viewHolder.quoteMediaLabel().setVisibility(View.GONE);
        // Tap the quote strip (outside the explicit action button below) to
        // jump to and flash the original message.
        viewHolder.quoteMediaContainer().setOnClickListener(v -> dispatchQuoteClick(quotedMessage));
        viewHolder.quoteMediaContainer().setSoundEffectsEnabled(false);
        if (quotedMessage.isGeoUri()) {
            viewHolder.quoteAudioPlayer().setVisibility(View.GONE);
            final var button = viewHolder.quoteMediaButton();
            button.setVisibility(View.VISIBLE);
            button.setText(R.string.show_location);
            final var attachment = Attachment.of(quotedMessage);
            button.setIconResource(MediaAdapter.getImageDrawable(attachment));
            button.setOnClickListener(v -> showLocation(quotedMessage));
        } else if (quotedMessage.isFileOrImage() && quotedMessage.getFileParams().runtime > 0) {
            viewHolder.quoteMediaButton().setVisibility(View.GONE);
            final ViewGroup quotePlayer = viewHolder.quoteAudioPlayer();
            quotePlayer.setVisibility(View.VISIBLE);
            AudioPlayer.ViewHolder.getQuote(quotePlayer).setBubbleColor(bubbleColor);
            this.audioPlayer.init(quotePlayer, quotedMessage, true);
        } else {
            viewHolder.quoteAudioPlayer().setVisibility(View.GONE);
            viewHolder.quoteMediaButton().setVisibility(View.GONE);
            // A plain file (PDF/doc/…) has no thumbnail: show a muted file-type
            // icon + description and let the tap fall through to the container's
            // jump listener set above — exactly like an image quote jumps from
            // its thumbnail. There is deliberately no in-quote "Open" button:
            // it used to swallow the tap (opening the file instead of jumping),
            // which is why tapping a PDF quote never jumped. You open the file
            // from the real message once you have jumped to it.
            final int quoteTint = bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor);
            final var attachment = Attachment.of(quotedMessage);
            final var icon = viewHolder.quoteMediaIcon();
            icon.setVisibility(View.VISIBLE);
            icon.setImageResource(MediaAdapter.getImageDrawable(attachment));
            ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(quoteTint));
            final var label = viewHolder.quoteMediaLabel();
            label.setVisibility(View.VISIBLE);
            label.setTextColor(quoteTint);
            label.setText(UIHelper.getFileDescriptionString(activity, quotedMessage));
        }
        removeAllQuotedText(body);
    }

    private static void removeQuotedUrl(final SpannableStringBuilder body, final String quotedUrl) {
        final int urlStart = body.toString().indexOf(quotedUrl);
        if (urlStart >= 0) {
            body.replace(urlStart, urlStart + quotedUrl.length(), "");
        }
    }

    private static void removeAllQuotedText(final SpannableStringBuilder body) {
        final QuoteSpan[] spans = body.getSpans(0, body.length(), QuoteSpan.class);
        if (spans.length == 0) return;
        int minStart = body.length();
        int maxEnd = 0;
        for (final QuoteSpan span : spans) {
            minStart = Math.min(minStart, body.getSpanStart(span));
            maxEnd = Math.max(maxEnd, body.getSpanEnd(span));
        }
        final DividerSpan[] dividers = body.getSpans(
                Math.max(0, minStart - 2), Math.min(body.length(), maxEnd + 2),
                DividerSpan.class);
        for (final DividerSpan d : dividers) {
            minStart = Math.min(minStart, body.getSpanStart(d));
            maxEnd = Math.max(maxEnd, body.getSpanEnd(d));
        }
        if (minStart < maxEnd) {
            body.delete(minStart, maxEnd);
        }
        while (body.length() > 0 && (body.charAt(0) == '\n' || body.charAt(0) == ' ')) {
            body.delete(0, 1);
        }
    }

    private static void resetQuoteMedia(final BubbleMessageItemViewHolder viewHolder) {
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setOnClickListener(null);
        viewHolder.quoteMediaContainer().getLayoutParams().width =
                LinearLayout.LayoutParams.WRAP_CONTENT;
        viewHolder.quoteMediaPreview().setVisibility(View.GONE);
        viewHolder.quoteMediaPreview().setOnClickListener(null);
        viewHolder.quoteMediaIcon().setVisibility(View.GONE);
        viewHolder.quoteMediaLabel().setVisibility(View.GONE);
        viewHolder.quoteMediaButton().setVisibility(View.GONE);
        viewHolder.quoteMediaButton().setOnClickListener(null);
        viewHolder.quoteAudioPlayer().setVisibility(View.GONE);
        viewHolder.quoteMediaPlayOverlay().setVisibility(View.GONE);
        // Reset pipe width and background for recycled views
        final View pipe = viewHolder.quoteMediaPipe();
        final float density = pipe.getResources().getDisplayMetrics().density;
        pipe.getLayoutParams().width = (int) (3 * density);
        pipe.setBackground(null);
        // Reset body layout_gravity for recycled views
        final LinearLayout.LayoutParams bodyLp =
                (LinearLayout.LayoutParams) viewHolder.messageBody().getLayoutParams();
        bodyLp.width = LinearLayout.LayoutParams.WRAP_CONTENT;
        bodyLp.gravity = android.view.Gravity.LEFT;
    }

    private void displayTextMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        viewHolder.downloadButton().setVisibility(View.GONE);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        viewHolder.messageBody().setVisibility(View.VISIBLE);
        setTextColor(viewHolder.messageBody(), bubbleColor);
        setTextSize(viewHolder.messageBody(), this.bubbleDesign.largeFont);
        viewHolder.messageBody().setTypeface(null, Typeface.NORMAL);
        final var rawBody = message.getBody();
        if (Strings.isNullOrEmpty(rawBody)) {
            viewHolder.messageBody().setText("");
            viewHolder.messageBody().setTextIsSelectable(false);
            return;
        }
        final String nick = UIHelper.getMessageDisplayName(message);
        final boolean hasMeCommand = message.hasMeCommand();
        final var trimmedBody = rawBody.trim();
        final SpannableStringBuilder body;
        if (trimmedBody.length() > Config.MAX_DISPLAY_MESSAGE_CHARS) {
            body = new SpannableStringBuilder(trimmedBody, 0, Config.MAX_DISPLAY_MESSAGE_CHARS);
            body.append("…");
        } else {
            body = new SpannableStringBuilder(trimmedBody);
        }
        if (hasMeCommand) {
            body.replace(0, Message.ME_COMMAND.length(), String.format("%s ", nick));
        }
        boolean startsWithQuote = handleTextQuotes(viewHolder.messageBody(), body, bubbleColor);
        resetQuoteMedia(viewHolder);
        Message quotedMessage = null;
        // Set when a nested media URL was collapsed to an emoji label: the quote
        // then renders purely as text, so the whole block (emoji included) gets
        // the text-quote jump wired below.
        boolean collapsedNestedMedia = false;
        if (startsWithQuote) {
            final int quoteDepth = countQuoteDepth(rawBody);
            final String quotedUrl = extractQuotedUrl(rawBody);
            if (quotedUrl != null && quoteDepth >= 2 && isKnownMediaUrl(quotedUrl)
                    && isUrlOnDeepestQuotedLine(rawBody, quotedUrl)) {
                // Nested quotes: media URLs collapse to an emoji label so the
                // bubble doesn't try to render thumbnails at depth. Only when the
                // media is the deepest (first) quoted line; media in a shallower
                // quote, or as the reply itself, stays as clickable text.
                // Plain website URLs stay as clickable text in the quote.
                final String label = getMediaLabelFromUrl(quotedUrl);
                final int urlStart = body.toString().indexOf(quotedUrl);
                if (urlStart >= 0) {
                    body.replace(urlStart, urlStart + quotedUrl.length(), label);
                    body.setSpan(new RelativeSizeSpan(0.85f),
                            urlStart, urlStart + label.length(),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    // The nested media collapsed to an emoji (no clickable link),
                    // so the whole quote block — emoji included — should jump to
                    // the message we DIRECTLY replied to (the one that itself
                    // quoted the image), exactly like its surrounding quote text.
                    // Let the text-quote jump block below wire the entire block.
                    collapsedNestedMedia = true;
                }
            } else if (quotedUrl != null && quoteDepth >= 2 && isWebUrl(quotedUrl)
                    && isUrlOnDeepestQuotedLine(rawBody, quotedUrl)) {
                // Nested quote of a link → collapse to a "🔗 Link" label (like the
                // photo/video emoji), so deep replies stay compact. Only when the
                // link is the deepest (first) quoted line; a link sitting in a
                // shallower quote, or as the reply itself, stays a clickable URL.
                final String label = "🔗 Link";
                final int urlStart = body.toString().indexOf(quotedUrl);
                if (urlStart >= 0) {
                    body.replace(urlStart, urlStart + quotedUrl.length(), label);
                    body.setSpan(new RelativeSizeSpan(0.85f),
                            urlStart, urlStart + label.length(),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    collapsedNestedMedia = true;
                }
            } else if (quotedUrl != null && quoteDepth < 2) {
                final Conversational conversational = message.getConversation();
                if (conversational instanceof Conversation conversation) {
                    quotedMessage = conversation.findMessageByBody(quotedUrl);
                    final boolean fromMemory = quotedMessage != null;
                    if (quotedMessage == null) {
                        quotedMessage = DatabaseBackend.getInstance(activity)
                                .findMessageByBody(conversation, quotedUrl);
                    }
                    if (quotedMessage != null) {
                        if (quotedMessage.isGeoUri()) {
                            showQuoteMediaNonImage(viewHolder, quotedMessage, body, quotedUrl, bubbleColor);
                        } else if (quotedMessage.isFileOrImage()) {
                            if (quotedMessage.getFileParams().width > 0
                                    && quotedMessage.getFileParams().height > 0) {
                                final DownloadableFile file = activity.xmppConnectionService
                                        .getFileBackend().getFile(quotedMessage);
                                if (file.exists()) {
                                    showQuoteMediaThumb(viewHolder, quotedMessage, fromMemory, body, quotedUrl, bubbleColor);
                                }
                            } else {
                                showQuoteMediaNonImage(viewHolder, quotedMessage, body, quotedUrl, bubbleColor);
                            }
                        } else if (quotedMessage.getUrlPreview() != null) {
                            // Direct quote of a link-preview message → render its
                            // title + host as a compact card (NO thumbnail),
                            // mirroring the web. The card is bound in
                            // bindUrlPreview (it reuses url_preview_card with the
                            // image hidden and taps to jump). Strip the quoted URL
                            // text here so it isn't shown twice.
                            removeAllQuotedText(body);
                        }
                    }
                }
            }
            // If the quoted media couldn't be rendered (message not found,
            // file deleted, etc.), replace the URL in the body with an emoji
            // label so it renders as a normal text quote with QuoteSpan.
            // Only do this for actual file/media messages, not regular URLs.
            final boolean quotedIsMedia = quotedUrl != null
                    && viewHolder.quoteMediaContainer().getVisibility() != View.VISIBLE
                    && quotedMessage != null
                    && (quotedMessage.isFileOrImage() || quotedMessage.isGeoUri());
            if (quotedIsMedia) {
                final String label = getMediaLabelFromUrl(quotedUrl);
                final int urlStart = body.toString().indexOf(quotedUrl);
                int labelStart;
                if (urlStart >= 0) {
                    body.replace(urlStart, urlStart + quotedUrl.length(), label);
                    labelStart = urlStart;
                } else {
                    removeQuotedUrl(body, quotedUrl);
                    if (body.toString().trim().isEmpty()) {
                        body.clear();
                        body.append(label);
                    }
                    labelStart = body.toString().indexOf(label);
                }
                // Style the label with small text
                if (labelStart >= 0) {
                    body.setSpan(new RelativeSizeSpan(0.85f),
                            labelStart, labelStart + label.length(),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            // Apply multi-pipe after show methods (which set backgroundColor)
            if (quoteDepth > 1 && viewHolder.quoteMediaContainer().getVisibility() == View.VISIBLE) {
                final float density = activity.getResources().getDisplayMetrics().density;
                final int pipeWidth = (int) (2 * density);
                final int gapWidth = (int) (9 * density);
                final int totalWidth = quoteDepth * pipeWidth + (quoteDepth - 1) * gapWidth;
                final android.view.ViewGroup.LayoutParams pipeLp = viewHolder.quoteMediaPipe().getLayoutParams();
                pipeLp.width = totalWidth;
                viewHolder.quoteMediaPipe().setLayoutParams(pipeLp);
                final int pipeColor = bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor);
                final android.graphics.drawable.GradientDrawable[] layers =
                        new android.graphics.drawable.GradientDrawable[quoteDepth];
                for (int p = 0; p < quoteDepth; p++) {
                    final android.graphics.drawable.GradientDrawable stripe =
                            new android.graphics.drawable.GradientDrawable();
                    stripe.setColor(pipeColor);
                    stripe.setSize(pipeWidth, -1);
                    layers[p] = stripe;
                }
                final android.graphics.drawable.LayerDrawable layerDrawable =
                        new android.graphics.drawable.LayerDrawable(layers);
                for (int p = 0; p < quoteDepth; p++) {
                    final int left = p * (pipeWidth + gapWidth);
                    layerDrawable.setLayerInset(p, left, 0, totalWidth - left - pipeWidth, 0);
                }
                viewHolder.quoteMediaPipe().setBackground(layerDrawable);
            }
        }
        // Insert LRM at the start of each line that's inside a QuoteSpan
        // to force LTR paragraph direction, keeping the pipe on the left.
        // Done after all quote media processing so removed URLs don't leave stale LRMs.
        // Work backwards so insertions don't shift positions we haven't processed yet.
        for (int i = body.length() - 1; i >= 0; i--) {
            final boolean isLineStart = (i == 0 || body.charAt(i - 1) == '\n');
            if (!isLineStart) continue;
            int lineEnd = i;
            while (lineEnd < body.length() && body.charAt(lineEnd) != '\n') lineEnd++;
            if (body.subSequence(i, lineEnd).toString().trim().isEmpty()) continue;
            final QuoteSpan[] spans = body.getSpans(i, Math.max(i + 1, lineEnd), QuoteSpan.class);
            if (spans.length == 0) continue;
            body.insert(i, "\u200E");
            // The insertion shifted QuoteSpans that started at i to i+1
            // (EXCLUSIVE_EXCLUSIVE excludes chars at boundaries). Extend them
            // back to include the LRM so the pipe still renders.
            for (final QuoteSpan s : body.getSpans(i + 1, i + 2, QuoteSpan.class)) {
                if (body.getSpanStart(s) == i + 1) {
                    body.setSpan(s, i, body.getSpanEnd(s),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        if (!message.isPrivateMessage()) {
            if (hasMeCommand) {
                body.setSpan(
                        new StyleSpan(Typeface.BOLD_ITALIC),
                        0,
                        nick.length(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        } else {
            String privateMarker;
            if (message.getStatus() <= Message.STATUS_RECEIVED) {
                privateMarker = activity.getString(R.string.private_message);
            } else {
                Jid cp = message.getCounterpart();
                privateMarker =
                        activity.getString(
                                R.string.private_message_to,
                                Strings.nullToEmpty(cp == null ? null : cp.getResource()));
            }
            body.insert(0, privateMarker);
            int privateMarkerIndex = privateMarker.length();
            if (startsWithQuote) {
                body.insert(privateMarkerIndex, "\n\n");
                body.setSpan(
                        new DividerSpan(false),
                        privateMarkerIndex,
                        privateMarkerIndex + 2,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                body.insert(privateMarkerIndex, " ");
            }
            body.setSpan(
                    new ForegroundColorSpan(
                            bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor)),
                    0,
                    privateMarkerIndex,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            body.setSpan(
                    new StyleSpan(Typeface.BOLD),
                    0,
                    privateMarkerIndex,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (hasMeCommand) {
                body.setSpan(
                        new StyleSpan(Typeface.BOLD_ITALIC),
                        privateMarkerIndex + 1,
                        privateMarkerIndex + 1 + nick.length(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (message.getConversation().getMode() == Conversation.MODE_MULTI
                && message.getStatus() == Message.STATUS_RECEIVED) {
            if (message.getConversation() instanceof Conversation conversation) {
                Pattern pattern =
                        NotificationService.generateNickHighlightPattern(
                                conversation.getMucOptions().getActualNick());
                Matcher matcher = pattern.matcher(body);
                while (matcher.find()) {
                    body.setSpan(
                            new StyleSpan(Typeface.BOLD),
                            matcher.start(),
                            matcher.end(),
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        final var matcher = Emoticons.getEmojiPattern(body).matcher(body);
        while (matcher.find()) {
            if (matcher.start() < matcher.end()) {
                int end = matcher.end();
                // Swallow trailing emoji-presentation joiners that the
                // jemoji extractor leaves outside the match — chiefly
                // VS-16 (U+FE0F) after a skin-tone-modified base like
                // ☝🏻️, optionally followed by ZWJ (U+200D)-joined
                // sequence continuations. Without this, the
                // RelativeSizeSpan(1.2f) ends right before the VS-16,
                // the text shaper sees a style break mid-cluster,
                // refuses to combine the VS-16 with the preceding
                // glyph, and the VS-16 renders as its OWN small
                // ☝-shaped glyph next to the large emoji — visible
                // as a "doubled" emoji.
                while (end < body.length()) {
                    final char c = body.charAt(end);
                    // U+FE0F (variation selector 16, emoji presentation)
                    // or U+200D (zero-width joiner). The latter handles
                    // ZWJ sequences whose head was matched but tail was
                    // left behind by the extractor.
                    if (c == '️' || c == '‍') {
                        end++;
                    } else {
                        break;
                    }
                }
                body.setSpan(
                        new RelativeSizeSpan(1.2f),
                        matcher.start(),
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        StylingHelper.format(body, viewHolder.messageBody().getCurrentTextColor());
        if (Message.PING_BODY.equals(rawBody)
                && message.getConversation().getMode() == Conversational.MODE_SINGLE) {
            // Brand-red bold styling is reserved for 1:1 PING!!! — in
            // groups the word loses its attention-grabbing role and is
            // just regular text from the user. Fixed colour so it reads
            // identically in light and dark themes.
            final int pingColor = 0xFFFF4B35;
            body.setSpan(
                    new StyleSpan(Typeface.BOLD),
                    0,
                    body.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            body.setSpan(
                    new ForegroundColorSpan(pingColor),
                    0,
                    body.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            body.setSpan(
                    new RelativeSizeSpan(1.0f),
                    0,
                    body.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        Linkify.addLinks(body);
        FixedURLSpan.fix(body);
        if (highlightedTerm != null) {
            StylingHelper.highlight(viewHolder.messageBody(), body, highlightedTerm);
        }
        viewHolder.messageBody().setAutoLinkMask(0);
        // Position the body view within its parent based on text direction.
        // Since Material3 locks textDirection/textAlignment, we use layout_gravity
        // to place the wrap_content body at the correct side of the bubble.
        final String plainText = body.toString().replaceAll("[\\s\\n>»]", "");
        final LinearLayout.LayoutParams bodyLp =
                (LinearLayout.LayoutParams) viewHolder.messageBody().getLayoutParams();
        if (!plainText.isEmpty()) {
            final byte dir = Character.getDirectionality(plainText.charAt(0));
            if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT
                    || dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                bodyLp.gravity = android.view.Gravity.RIGHT;
            } else {
                bodyLp.gravity = android.view.Gravity.LEFT;
            }
        } else {
            bodyLp.gravity = android.view.Gravity.LEFT;
        }
        viewHolder.messageBody().setMinWidth((int) Math.ceil(
                android.text.Layout.getDesiredWidth(body, viewHolder.messageBody().getPaint())) + 1);
        // Remove top margin when quote media container is visible and body starts
        // with a QuoteSpan, so the pipes connect without a gap.
        final float density = activity.getResources().getDisplayMetrics().density;
        if (viewHolder.quoteMediaContainer().getVisibility() == View.VISIBLE
                && body.getSpans(0, Math.min(1, body.length()), QuoteSpan.class).length > 0) {
            bodyLp.topMargin = 0;
        } else {
            bodyLp.topMargin = (int) (4 * density);
        }
        // Make a plain text quote tappable: jump to & flash the original
        // message. Only for URL-free quotes — those with a URL already render
        // as a media quote (handled above) or carry their own clickable
        // link span, and overlaying a quote-jump span there would shadow the
        // link (ClickableMovementMethod fires the first span at the offset).
        if (startsWithQuote
                && viewHolder.quoteMediaContainer().getVisibility() != View.VISIBLE
                && (extractQuotedUrl(rawBody) == null || collapsedNestedMedia)
                && message.getConversation() instanceof Conversation quoteConversation) {
            final String quotedText = extractQuotedText(rawBody);
            if (quotedText != null && !quotedText.isEmpty()) {
                // Whitespace-tolerant: a reply's > fallback rstrips each quoted
                // line, so the reconstructed text won't exact-match a stored
                // original that retained trailing spaces (very common).
                // Exclude this message itself so a reply whose body equals the
                // quoted text can't resolve to (and flash) itself.
                final String selfUuid = message.getUuid();
                Message original = quoteConversation.findMessageByQuotedText(quotedText, selfUuid);
                if (original == null) {
                    original = DatabaseBackend.getInstance(activity)
                            .findMessageByQuotedText(quoteConversation, quotedText, selfUuid);
                }
                if (original != null) {
                    final Message target = original;
                    for (final QuoteSpan q :
                            body.getSpans(0, body.length(), QuoteSpan.class)) {
                        final int s = body.getSpanStart(q);
                        final int e = body.getSpanEnd(q);
                        if (s >= 0 && e > s) {
                            // A ClickableSpan instance can only occupy ONE range
                            // in a Spannable — re-setting the same instance just
                            // relocates it. Nested quotes produce one QuoteSpan
                            // per depth, so a shared instance ends up bound to a
                            // single range and tapping the other depths does
                            // nothing. Give each QuoteSpan its OWN span instance,
                            // all pointing at the same target.
                            final ClickableSpan jump =
                                    new ClickableSpan() {
                                        @Override
                                        public void onClick(@NonNull final View widget) {
                                            dispatchQuoteClick(target);
                                        }

                                        @Override
                                        public void updateDrawState(
                                                @NonNull final android.text.TextPaint ds) {
                                            // No underline / colour change — the
                                            // QuoteSpan styling already marks it.
                                        }
                                    };
                            body.setSpan(jump, s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                        }
                    }
                }
            }
        }
        viewHolder.messageBody().setText(body);
        viewHolder.messageBody().setMovementMethod(ClickableMovementMethod.getInstance());
    }

    /** Widest a URL-preview card may be without overflowing its bubble. The
     *  bubble is wrap_content but clamped to the 0.80 max-width guideline, so
     *  the card must leave room for: the bubble's own horizontal padding before
     *  the avatar, the avatar column + its distance, and the card's 10dp side
     *  margins. The bubble padding term was previously omitted, so wide cards
     *  overshot the guideline — the bubble clamped and the card's right margin
     *  got eaten, leaving the card flush against the bubble's right edge. */
    private static int maxBubbleCardWidthPx(final View card) {
        final var res = card.getResources();
        final float density = res.getDisplayMetrics().density;
        final int displayWidthPx = res.getDisplayMetrics().widthPixels;
        final int bubblePaddingPx =
                res.getDimensionPixelSize(R.dimen.bubble_horizontal_padding);
        final int avatarWidthPx = res.getDimensionPixelSize(R.dimen.bubble_avatar_size);
        final int avatarDistancePx =
                res.getDimensionPixelSize(R.dimen.bubble_avatar_distance);
        final int cardSideMarginPx = (int) (10 * density);
        // The 0.80 guideline is relative to the bubble row's *padded* width, so
        // apply it to (display − both horizontal paddings); the avatar column,
        // its distance, and the card's two 10dp side margins then come off the
        // top. Applying 0.80 to the full display width left the card a few dp
        // too wide, eating part of the right margin (thinner gap on the right).
        return Math.max(
                (int) (120 * density),
                (int) ((displayWidthPx - bubblePaddingPx * 2) * 0.80f)
                        - avatarWidthPx
                        - avatarDistancePx
                        - cardSideMarginPx * 2);
    }

    private void bindUrlPreview(
            final BubbleMessageItemViewHolder viewHolder, final Message message,
            final BubbleColor bubbleColor) {
        final View card = viewHolder.urlPreviewCard();
        if (card == null) return;
        // Quoted messages (replies) never render the URL preview — neither
        // the quote text's own URL nor any URL the user added in the reply
        // body. Keeps the bubble compact and consistent with the web.
        if (message.getBody() != null
                && QuoteHelper.bodyContainsQuoteStart(message.getBody())) {
            // A reply that quotes a link-preview message reuses THIS card to show
            // that preview's title + host (no image); tapping it jumps to the
            // original (handled in bindQuoteUrlPreviewCard).
            final Message quotedPreview = findQuotedUrlPreviewMessage(message);
            if (quotedPreview != null) {
                bindQuoteUrlPreviewCard(card, quotedPreview, bubbleColor);
                viewHolder.messageBody().setMaxWidth(Integer.MAX_VALUE);
                return;
            }
            final ViewGroup.LayoutParams cp = card.getLayoutParams();
            if (cp != null && cp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                card.setLayoutParams(cp);
            }
            card.setVisibility(View.GONE);
            viewHolder.messageBody().setMaxWidth(Integer.MAX_VALUE);
            return;
        }
        final var preview = message.getUrlPreview();
        // Width strategy: size the *card* itself to the image's rendered
        // width when a preview-with-image is shown so the image fills the
        // card exactly (no letterbox) and the bubble naturally shrink-wraps
        // around it. Reset to MATCH_PARENT on every bind because
        // RecyclerView reuses the bubble view across messages — leaving a
        // stale fixed width would corrupt plain text / image / file rows.
        final float density = card.getResources().getDisplayMetrics().density;
        if (preview == null) {
            final ViewGroup.LayoutParams cp = card.getLayoutParams();
            if (cp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                card.setLayoutParams(cp);
            }
            card.setVisibility(View.GONE);
            // Reset the body's maxWidth so a RecyclerView-recycled
            // bubble that previously had a preview doesn't keep the
            // narrow cap.
            viewHolder.messageBody().setMaxWidth(Integer.MAX_VALUE);
            return;
        }
        card.setVisibility(View.VISIBLE);
        // Reset any quote-pipe styling a recycled card may carry from a prior
        // bindQuoteUrlPreviewCard() — a normal preview has the plain background.
        card.setBackgroundResource(R.drawable.background_url_preview_card);
        card.setPaddingRelative(0, card.getPaddingTop(), card.getPaddingEnd(), card.getPaddingBottom());
        final ImageView image = card.findViewById(R.id.url_preview_card_image);
        final TextView site = card.findViewById(R.id.url_preview_card_site);
        final TextView title = card.findViewById(R.id.url_preview_card_title);
        final TextView description = card.findViewById(R.id.url_preview_card_description);
        int imageRenderedDp = 0;
        if (preview.hasImage()) {
            final Bitmap bm = decodeDataUriBitmap(preview.getImageDataUri());
            if (bm != null) {
                image.setImageBitmap(bm);
                // Pick height by aspect ratio synchronously — no post()/
                // requestLayout, otherwise RecyclerView recycling causes the
                // bubble to jiggle when the deferred resize fires after a
                // scroll has rebound the view to a different message.
                final int w = bm.getWidth();
                final int h = bm.getHeight();
                final int targetDp;
                if (w > 0 && h > 0 && h >= w) {
                    targetDp = 240; // square / portrait place photos
                } else if (w > 0 && h > 0 && (float) h / w >= 0.6f) {
                    targetDp = 200; // mildly wide (~3:2)
                } else {
                    targetDp = 160; // wide OG default (1.91:1)
                }
                final var lp = image.getLayoutParams();
                lp.height = (int) (targetDp * density);
                image.setLayoutParams(lp);
                image.setVisibility(View.VISIBLE);
                if (w > 0 && h > 0) {
                    imageRenderedDp = Math.round(targetDp * (float) w / h);
                }
            } else {
                image.setVisibility(View.GONE);
            }
        } else {
            image.setVisibility(View.GONE);
        }
        // Card width strategy:
        // - Body visible: card fills the bubble's content area
        //   (MATCH_PARENT). The body's wrap drives the bubble width and
        //   the card stretches to match — so the preview's right edge
        //   aligns with the body's right edge.
        // - Body hidden (URL-only message — body would be a literal
        //   duplicate of the preview's URL): no body to drive the bubble
        //   width, so the card has to drive it itself. Measure the
        //   title / image to pick a sensible preferred width, capped at
        //   the bubble's effective max (80% guideline − avatar − margins)
        //   so we don't overflow on narrow phones.
        final TextView body = viewHolder.messageBody();
        final String raw = message.getBody();
        final boolean willHideBody = body != null && raw != null
                && raw.trim().equalsIgnoreCase(
                        Strings.nullToEmpty(preview.getUrl()).trim());

        final ViewGroup.LayoutParams cp = card.getLayoutParams();
        if (!willHideBody) {
            if (cp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                card.setLayoutParams(cp);
            }
            if (body != null) {
                // No card-derived cap on the body — let it wrap at the
                // bubble's natural max (the 80% guideline), and the card
                // (MATCH_PARENT) follows that width.
                body.setMaxWidth(Integer.MAX_VALUE);
                // Re-show in case this view was recycled from a prior
                // URL-only bind that hid the body.
                body.setVisibility(View.VISIBLE);
            }
        } else {
            final int maxBubbleContentWidth = maxBubbleCardWidthPx(card);
            final int desiredCardWidthRaw;
            if (imageRenderedDp > 0) {
                final int dp = Math.min(imageRenderedDp, 320);
                desiredCardWidthRaw = (int) (dp * density);
            } else {
                // Pull the strings we'll set on title / site below so the
                // measurement uses the actual content, not whatever stale
                // text is still on the recycled TextViews.
                final String titleString =
                        Strings.isNullOrEmpty(preview.getTitle())
                                ? hostOf(preview.getUrl(), preview.getUrl())
                                : preview.getTitle();
                final String siteString =
                        hostOf(preview.getUrl(), preview.getSiteName());
                final float pad = 12 * density * 2;
                final int capPx = (int) (320 * density);
                final int titleCapPx = (int) (capPx - pad);
                final android.text.StaticLayout titleLayout =
                        android.text.StaticLayout.Builder
                                .obtain(titleString, 0, titleString.length(),
                                        title.getPaint(), Math.max(1, titleCapPx))
                                .setMaxLines(2)
                                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                                .build();
                float titleW = 0f;
                final int titleLines = Math.min(2, titleLayout.getLineCount());
                for (int i = 0; i < titleLines; i++) {
                    titleW = Math.max(titleW, titleLayout.getLineWidth(i));
                }
                final float iconW = 14 * density + 6 * density;
                final float siteW = site.getPaint().measureText(siteString);
                final float hostRowW = iconW + siteW;
                final float widest = Math.max(titleW, hostRowW);
                final int contentWidthPx = Math.round(widest + pad);
                desiredCardWidthRaw = Math.min(contentWidthPx, capPx);
            }
            final int desiredCardWidth =
                    Math.min(desiredCardWidthRaw, maxBubbleContentWidth);
            if (cp.width != desiredCardWidth) {
                cp.width = desiredCardWidth;
                card.setLayoutParams(cp);
            }
            if (body != null) {
                body.setMaxWidth(Integer.MAX_VALUE);
            }
        }
        // Title: real title falls back to the URL host so the row is never empty.
        if (Strings.isNullOrEmpty(preview.getTitle())) {
            title.setText(hostOf(preview.getUrl(), preview.getUrl()));
        } else {
            title.setText(preview.getTitle());
        }
        // Description is carried on the wire (so monocles_chat renders it)
        // but intentionally hidden in our card.
        description.setVisibility(View.GONE);
        // Bottom row: host of the URL,
        // falling back to siteName meta if hostname parsing fails.
        site.setText(hostOf(preview.getUrl(), preview.getSiteName()));
        final ImageView favicon = card.findViewById(R.id.url_preview_card_favicon);
        if (favicon != null) {
            if (preview.hasFavicon()) {
                final Bitmap fav = decodeDataUriBitmap(preview.getFaviconDataUri());
                if (fav != null) {
                    favicon.setImageBitmap(fav);
                    favicon.setVisibility(View.VISIBLE);
                } else {
                    favicon.setVisibility(View.GONE);
                }
            } else {
                favicon.setVisibility(View.GONE);
            }
        }
        card.setOnClickListener(
                v -> {
                    try {
                        final android.content.Intent intent =
                                new android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(preview.getUrl()));
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        activity.startActivity(intent);
                    } catch (final Exception ignored) {
                    }
                });
        // When the body is *only* the URL the card already
        // represents, hide the duplicate URL text and let the card stand
        // on its own. (willHideBody was computed up front so the card
        // width branch could pick MATCH_PARENT vs. measured-width.)
        if (willHideBody && body != null) {
            body.setVisibility(View.GONE);
        }
    }

    private static String hostOf(final String url, final String fallback) {
        if (Strings.isNullOrEmpty(url)) return Strings.nullToEmpty(fallback);
        try {
            final android.net.Uri u = android.net.Uri.parse(url);
            final String host = u.getHost();
            if (!Strings.isNullOrEmpty(host)) return host;
        } catch (final Exception ignored) {
        }
        return Strings.nullToEmpty(fallback);
    }

    private static Bitmap decodeDataUriBitmap(final String dataUri) {
        if (dataUri == null) return null;
        final int comma = dataUri.indexOf(',');
        if (comma < 0) return null;
        final String b64 = dataUri.substring(comma + 1);
        try {
            final byte[] bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (final Exception e) {
            return null;
        }
    }

    /** If {@code message} is a direct (depth &lt; 2) reply quoting a plain web URL
     *  whose original message carries a link preview, return that original. */
    private Message findQuotedUrlPreviewMessage(final Message message) {
        final String rawBody = message.getBody();
        if (rawBody == null || !QuoteHelper.bodyContainsQuoteStart(rawBody)) return null;
        if (countQuoteDepth(rawBody) >= 2) return null;
        final String url = extractQuotedUrl(rawBody);
        if (url == null || !isWebUrl(url)) return null;
        if (!(message.getConversation() instanceof Conversation conversation)) return null;
        Message quoted = conversation.findMessageByBody(url);
        if (quoted == null) {
            quoted = DatabaseBackend.getInstance(activity).findMessageByBody(conversation, url);
        }
        if (quoted != null
                && quoted.getUrlPreview() != null
                && !quoted.isFileOrImage()
                && !quoted.isGeoUri()) {
            return quoted;
        }
        return null;
    }

    /** Reuse {@code url_preview_card} as the quote: the quoted message's title +
     *  host (+ favicon) with the big image hidden, tapping to jump to the
     *  original instead of opening the URL. */
    private void bindQuoteUrlPreviewCard(
            final View card, final Message quoted, final BubbleColor bubbleColor) {
        final var preview = quoted.getUrlPreview();
        if (preview == null) {
            card.setVisibility(View.GONE);
            return;
        }
        card.setVisibility(View.VISIBLE);
        final float density = card.getResources().getDisplayMetrics().density;
        // Give the reused card a left "quote pipe" (matches the web's
        // border-left) and indent the content past it. Tint the pipe with the
        // same bubble-derived colour the text-quote QuoteSpan uses so all quote
        // pipes match.
        card.setBackgroundResource(R.drawable.bg_quote_url_preview);
        final android.graphics.drawable.Drawable bg = card.getBackground();
        if (bg instanceof android.graphics.drawable.LayerDrawable ld
                && ld.getNumberOfLayers() > 0) {
            ld.getDrawable(0).mutate().setTint(bubbleToOnSurfaceVariant(card, bubbleColor));
        }
        card.setPaddingRelative((int) (9 * density), card.getPaddingTop(),
                card.getPaddingEnd(), card.getPaddingBottom());
        final ImageView image = card.findViewById(R.id.url_preview_card_image);
        if (image != null) image.setVisibility(View.GONE);
        final TextView description = card.findViewById(R.id.url_preview_card_description);
        if (description != null) description.setVisibility(View.GONE);
        final TextView title = card.findViewById(R.id.url_preview_card_title);
        final TextView site = card.findViewById(R.id.url_preview_card_site);
        final String titleStr =
                Strings.isNullOrEmpty(preview.getTitle())
                        ? hostOf(preview.getUrl(), preview.getUrl())
                        : preview.getTitle();
        final String siteStr = hostOf(preview.getUrl(), preview.getSiteName());
        if (title != null) title.setText(titleStr);
        if (site != null) site.setText(siteStr);
        final ImageView favicon = card.findViewById(R.id.url_preview_card_favicon);
        if (favicon != null) {
            final Bitmap fav =
                    preview.hasFavicon() ? decodeDataUriBitmap(preview.getFaviconDataUri()) : null;
            if (fav != null) {
                favicon.setImageBitmap(fav);
                favicon.setVisibility(View.VISIBLE);
            } else {
                favicon.setVisibility(View.GONE);
            }
        }
        // Compact width: measure the title (≤ 2 lines, capped) so the card
        // shrink-wraps and a long title wraps instead of stretching the bubble.
        final int capPx = (int) (300 * density);
        // Title left+right margins (12dp each) + the 9dp quote-pipe indent.
        final float pad = 12 * density * 2 + 9 * density;
        int widthPx = capPx;
        if (title != null) {
            final int titleCapPx = (int) (capPx - pad);
            final android.text.StaticLayout layout =
                    android.text.StaticLayout.Builder
                            .obtain(titleStr, 0, titleStr.length(), title.getPaint(),
                                    Math.max(1, titleCapPx))
                            .setMaxLines(2)
                            .setEllipsize(android.text.TextUtils.TruncateAt.END)
                            .build();
            float w = 0f;
            for (int i = 0; i < Math.min(2, layout.getLineCount()); i++) {
                w = Math.max(w, layout.getLineWidth(i));
            }
            final float siteW = site != null ? site.getPaint().measureText(siteStr) : 0f;
            final float hostRowW = (14 + 6) * density + siteW + (16 + 6) * density;
            widthPx = Math.min(capPx, Math.round(Math.max(w, hostRowW) + pad));
            widthPx = Math.max(widthPx, (int) (120 * density));
        }
        // Cap to the bubble's usable content width — same guard the full card
        // uses — so a wide title can't push the card past the bubble and eat
        // its 10dp side margins (which read as "touching" the bubble edge).
        widthPx = Math.min(widthPx, maxBubbleCardWidthPx(card));
        final ViewGroup.LayoutParams lp = card.getLayoutParams();
        if (lp != null) {
            lp.width = widthPx;
            card.setLayoutParams(lp);
        }
        // Tap the quote card → jump to the original message, not open the URL.
        card.setOnClickListener(v -> dispatchQuoteClick(quoted));
        card.setSoundEffectsEnabled(false);
    }

    /**
     * Drive the in-bubble download/action button's label + icon off the
     * bubble's on-surface colour so it matches the message text for that side
     * (sender vs receiver), instead of the fixed colorOnSurface baked into the
     * layout (which reads gray on a tinted bubble).
     */
    private void tintDownloadButton(
            final BubbleMessageItemViewHolder viewHolder, final BubbleColor bubbleColor) {
        final var onSurface =
                bubbleToOnSurfaceColorStateList(viewHolder.downloadButton(), bubbleColor);
        viewHolder.downloadButton().setTextColor(onSurface);
        viewHolder.downloadButton().setIconTint(onSurface);
    }

    private void displayDownloadableMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final String text,
            final BubbleColor bubbleColor) {
        toggleWhisperInfo(viewHolder, message, bubbleColor);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        viewHolder.downloadButton().setVisibility(View.VISIBLE);
        viewHolder.downloadButton().setText(text);
        final var attachment = Attachment.of(message);
        final @DrawableRes int imageResource = MediaAdapter.getImageDrawable(attachment);
        viewHolder.downloadButton().setIconResource(imageResource);
        tintDownloadButton(viewHolder, bubbleColor);
        viewHolder
                .downloadButton()
                .setOnClickListener(v -> ConversationFragment.downloadFile(activity, message));
    }

    private void displayViewOnceMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        toggleWhisperInfo(viewHolder, message, bubbleColor);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        final String mime = message.getMimeType();
        // One-time VOICE note: an in-bubble, stop-only audio player rather than
        // the photo/video media viewer. While it's playing, show the player;
        // otherwise a "tap to listen" button starts it (volume-gated, 1×, and
        // consumed on stop / end / leaving the chat).
        if (mime != null && mime.startsWith("audio/")) {
            if (oneTimeAudio.isActive(message)) {
                viewHolder.downloadButton().setVisibility(View.GONE);
                final android.view.ViewGroup audioPlayer = viewHolder.audioPlayer();
                audioPlayer.setVisibility(View.VISIBLE);
                oneTimeAudio.bind(audioPlayer, message, bubbleColor);
                // Same tightening as the normal player so the bubble isn't
                // taller — the only visible difference is the stop button.
                tightenAudioPlayerLayout(viewHolder);
            } else {
                viewHolder.audioPlayer().setVisibility(View.GONE);
                viewHolder.downloadButton().setVisibility(View.VISIBLE);
                viewHolder.downloadButton().setIconResource(R.drawable.ic_view_once_24dp);
                viewHolder.downloadButton().setText(R.string.view_once_voice_tap_to_listen);
                tintDownloadButton(viewHolder, bubbleColor);
                viewHolder.downloadButton().setOnClickListener(
                        v -> oneTimeAudio.start(message, activity));
            }
            return;
        }
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.downloadButton().setVisibility(View.VISIBLE);
        viewHolder.downloadButton().setIconResource(R.drawable.ic_view_once_24dp);
        // Only reached once the bytes are on disk — a single tap opens the
        // secure single-view viewer (which consumes + wipes on close). The
        // "(1)" icon already conveys view-once, so the label names the media.
        final boolean video = mime != null && mime.startsWith("video/");
        viewHolder.downloadButton().setText(
                video
                        ? R.string.view_once_video_tap_to_view
                        : R.string.view_once_photo_tap_to_view);
        tintDownloadButton(viewHolder, bubbleColor);
        viewHolder.downloadButton().setOnClickListener(v -> openViewOnceMediaGuarded(message));
    }

    /** Open a view-once photo/video, but first re-verify it wasn't already
     *  consumed on another device during a ledger-sync gap. If it was, the
     *  bubble flips to the spent tombstone instead of opening. */
    private void openViewOnceMediaGuarded(final Message message) {
        activity.xmppConnectionService.checkViewOnceConsumedFresh(
                message,
                consumed ->
                        activity.runOnUiThread(
                                () -> {
                                    if (consumed) {
                                        notifyDataSetChanged();
                                    } else {
                                        openDownloadable(message);
                                    }
                                }));
    }

    /** Run the fresh view-once consumed check, delivering the result on the UI
     *  thread (used by the one-time voice player). */
    public void checkOneTimeFresh(
            final Message message,
            final eu.siacs.conversations.services.XmppConnectionService.ViewOnceConsumedCallback
                    callback) {
        activity.xmppConnectionService.checkViewOnceConsumedFresh(
                message,
                consumed -> activity.runOnUiThread(() -> callback.onResult(consumed)));
    }

    private void displayOpenableMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        toggleWhisperInfo(viewHolder, message, bubbleColor);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        viewHolder.downloadButton().setVisibility(View.VISIBLE);
        viewHolder
                .downloadButton()
                .setText(
                        activity.getString(
                                R.string.open_x_file,
                                UIHelper.getFileDescriptionString(activity, message)));
        final var attachment = Attachment.of(message);
        final @DrawableRes int imageResource = MediaAdapter.getImageDrawable(attachment);
        viewHolder.downloadButton().setIconResource(imageResource);
        tintDownloadButton(viewHolder, bubbleColor);
        viewHolder.downloadButton().setOnClickListener(v -> openDownloadable(message));
    }

    private void displayLocationMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        toggleWhisperInfo(viewHolder, message, bubbleColor);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        viewHolder.downloadButton().setVisibility(View.VISIBLE);
        viewHolder.downloadButton().setText(R.string.show_location);
        final var attachment = Attachment.of(message);
        final @DrawableRes int imageResource = MediaAdapter.getImageDrawable(attachment);
        viewHolder.downloadButton().setIconResource(imageResource);
        tintDownloadButton(viewHolder, bubbleColor);
        viewHolder.downloadButton().setOnClickListener(v -> showLocation(message));
    }

    /** Whether the message's file is playable audio by MIME — covers the case a
     *  voice note arrives without duration metadata (runtime == 0). "audio/*"
     *  plus "application/ogg" (Ogg containers some clients label generically for
     *  .ogg/.oga/Opus voice notes). */
    private static boolean isAudioFile(final Message message) {
        final String mime = message.getMimeType();
        return mime != null
                && (mime.startsWith("audio/") || mime.equals("application/ogg"));
    }

    // Messages we've already tried to recover a duration for, so it's a one-shot
    // per adapter lifetime (no repeated MediaMetadataRetriever work on rebind).
    private final java.util.Set<String> attemptedAudioDurationRecovery =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** An audio file rendered with runtime == 0: re-extract its real duration from
     *  the now-complete file and, if found, persist + refresh so it becomes a
     *  proper voice note. The duration was almost certainly read too early (before
     *  the download/decryption finished); the bytes are fine. One-shot per
     *  message. */
    private void recoverAudioDurationIfNeeded(final Message message) {
        final String uuid = message.getUuid();
        if (uuid == null || !attemptedAudioDurationRecovery.add(uuid)) {
            return;
        }
        final eu.siacs.conversations.services.XmppConnectionService service =
                activity.xmppConnectionService;
        if (service == null) {
            attemptedAudioDurationRecovery.remove(uuid); // allow a later retry
            return;
        }
        eu.siacs.conversations.services.XmppConnectionService.FILE_ATTACHMENT_EXECUTOR.execute(
                () -> {
                    try {
                        final var fileBackend = service.getFileBackend();
                        final var file = fileBackend.getFile(message);
                        if (file == null || !file.exists()) {
                            return;
                        }
                        final String url = message.getFileParams().url;
                        if (url == null) {
                            return; // can't safely rebuild the body without the url
                        }
                        fileBackend.updateFileParams(message, url);
                        if (message.getFileParams().runtime > 0) {
                            service.updateMessage(message, false);
                            activity.runOnUiThread(this::notifyDataSetChanged);
                        }
                    } catch (final Exception e) {
                        android.util.Log.d(Config.LOGTAG, "audio duration recovery failed", e);
                    }
                });
    }

    private void displayAudioMessage(
            final BubbleMessageItemViewHolder viewHolder,
            Message message,
            final BubbleColor bubbleColor) {
        toggleWhisperInfo(viewHolder, message, bubbleColor);
        viewHolder.image().setVisibility(View.GONE);
        viewHolder.downloadButton().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        resetImageMargin(viewHolder);
        final android.view.ViewGroup audioPlayer = viewHolder.audioPlayer();
        audioPlayer.setVisibility(View.VISIBLE);
        AudioPlayer.ViewHolder.get(audioPlayer).setBubbleColor(bubbleColor);
        this.audioPlayer.init(audioPlayer, message);
        tightenAudioPlayerLayout(viewHolder);
    }

    /** Pull the audio-player row + timestamp tight together so the voice-note
     *  bubble isn't taller than it needs to be. Shared by the normal player and
     *  the one-time player so both have identical dimensions (only the
     *  play/pause vs stop button differs). */
    private void tightenAudioPlayerLayout(final BubbleMessageItemViewHolder viewHolder) {
        final android.view.ViewGroup audioPlayer = viewHolder.audioPlayer();
        final float density = audioPlayer.getResources().getDisplayMetrics().density;
        // Nudge waveform down 2dp to align with play button center
        final View waveform = audioPlayer.findViewById(R.id.progress);
        if (waveform != null) {
            waveform.setTranslationY(2 * density);
        }
        // Tighten: pull timestamp row up into the audio player area
        final View timeRow = ((View) viewHolder.time().getParent());
        if (timeRow != null) {
            final var lp = timeRow.getLayoutParams();
            if (lp instanceof android.view.ViewGroup.MarginLayoutParams mlp) {
                mlp.topMargin = (int) (-16 * density);
                mlp.bottomMargin = (int) (3 * density);
                timeRow.setLayoutParams(mlp);
            }
            timeRow.setPadding(timeRow.getPaddingLeft(), 0, timeRow.getPaddingRight(), 0);
            timeRow.setTranslationY(-1 * density);
        }
        // Remove center_vertical gravity on the inner container so items pack tight
        final View innerContainer = (View) audioPlayer.getParent();
        if (innerContainer instanceof android.widget.LinearLayout ll) {
            ll.setGravity(android.view.Gravity.TOP);
            ll.setPadding(0, 0, 0, 0);
        }
    }

    private void displayMediaPreviewMessage(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        toggleWhisperInfo(viewHolder, message, bubbleColor);
        viewHolder.downloadButton().setVisibility(View.GONE);
        viewHolder.audioPlayer().setVisibility(View.GONE);
        viewHolder.quoteMediaContainer().setVisibility(View.GONE);
        // Keep this thumbnail hidden if its image/video is currently "popped out"
        // into the media viewer, so re-binds don't flicker it back into the bubble.
        final boolean poppedOut =
                message.getUuid() != null
                        && message.getUuid().equals(
                                eu.siacs.conversations.ui.MediaViewerActivity.getPoppedOutUuid());
        viewHolder.image().setVisibility(poppedOut ? View.INVISIBLE : View.VISIBLE);
        final FileParams params = message.getFileParams();
        final float target = activity.getResources().getDimension(R.dimen.image_preview_width);
        final int scaledW;
        final int scaledH;
        if (Math.max(params.height, params.width) * metrics.density <= target) {
            scaledW = (int) (params.width * metrics.density);
            scaledH = (int) (params.height * metrics.density);
        } else if (Math.max(params.height, params.width) <= target) {
            scaledW = params.width;
            scaledH = params.height;
        } else if (params.width <= params.height) {
            scaledW = (int) (params.width / ((double) params.height / target));
            scaledH = (int) target;
        } else {
            scaledW = (int) target;
            scaledH = (int) (params.height / ((double) params.width / target));
        }
        final LinearLayout.LayoutParams layoutParams =
                new LinearLayout.LayoutParams(scaledW, scaledH);
        viewHolder.image().setLayoutParams(layoutParams);
        activity.loadBitmap(message, viewHolder.image());
        viewHolder.image().setOnClickListener(
                v -> {
                    // Hand the tapped thumbnail to the viewer so it can "pop out"
                    // of the bubble and fly back into it on swipe-dismiss. Hide it
                    // immediately for instant feedback; the UUID keeps it hidden
                    // across re-binds while the viewer is open.
                    eu.siacs.conversations.ui.MediaViewerActivity.setSharedElement(
                            (ImageView) v, message.getUuid());
                    v.setVisibility(View.INVISIBLE);
                    openDownloadable(message);
                });
    }

    private void toggleWhisperInfo(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final BubbleColor bubbleColor) {
        if (message.isPrivateMessage()) {
            final String privateMarker;
            if (message.getStatus() <= Message.STATUS_RECEIVED) {
                privateMarker = activity.getString(R.string.private_message);
            } else {
                Jid cp = message.getCounterpart();
                privateMarker =
                        activity.getString(
                                R.string.private_message_to,
                                Strings.nullToEmpty(cp == null ? null : cp.getResource()));
            }
            final SpannableString body = new SpannableString(privateMarker);
            body.setSpan(
                    new ForegroundColorSpan(
                            bubbleToOnSurfaceVariant(viewHolder.messageBody(), bubbleColor)),
                    0,
                    privateMarker.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            body.setSpan(
                    new StyleSpan(Typeface.BOLD),
                    0,
                    privateMarker.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            viewHolder.messageBody().setText(body);
            viewHolder.messageBody().setTypeface(null, Typeface.NORMAL);
            viewHolder.messageBody().setVisibility(View.VISIBLE);
        } else {
            viewHolder.messageBody().setVisibility(View.GONE);
        }
    }

    private void loadMoreMessages(final Conversation conversation) {
        final var connection = conversation.getAccount().getXmppConnection();
        conversation.setLastClearHistory(0, null);
        activity.xmppConnectionService.updateConversation(conversation);
        conversation.setHasMessagesLeftOnServer(true);
        conversation.setFirstMamReference(null);
        long timestamp = conversation.getLastMessageTransmitted().getTimestamp();
        if (timestamp == 0) {
            timestamp = System.currentTimeMillis();
        }
        conversation.messagesLoaded.set(true);
        final var query =
                connection
                        .getManager(MessageArchiveManager.class)
                        .query(conversation, new MamReference(0), timestamp, false);
        if (query != null) {
            Toast.makeText(activity, R.string.fetching_history_from_server, Toast.LENGTH_LONG)
                    .show();
        } else {
            Toast.makeText(
                            activity,
                            R.string.not_fetching_history_retention_period,
                            Toast.LENGTH_SHORT)
                    .show();
        }
    }

    private MessageItemViewHolder getViewHolder(
            final View view, final @NonNull ViewGroup parent, final int type) {
        if (view != null && view.getTag() instanceof MessageItemViewHolder messageItemViewHolder) {
            return messageItemViewHolder;
        } else {
            final MessageItemViewHolder viewHolder =
                    switch (type) {
                        case RTP_SESSION ->
                                new RtpSessionMessageItemViewHolder(
                                        DataBindingUtil.inflate(
                                                LayoutInflater.from(parent.getContext()),
                                                R.layout.item_message_rtp_session,
                                                parent,
                                                false));
                        case DATE_SEPARATOR ->
                                new DateSeperatorMessageItemViewHolder(
                                        DataBindingUtil.inflate(
                                                LayoutInflater.from(parent.getContext()),
                                                R.layout.item_message_date_bubble,
                                                parent,
                                                false));
                        case STATUS ->
                                new StatusMessageItemViewHolder(
                                        DataBindingUtil.inflate(
                                                LayoutInflater.from(parent.getContext()),
                                                R.layout.item_message_status,
                                                parent,
                                                false));
                        case END ->
                                new EndBubbleMessageItemViewHolder(
                                        DataBindingUtil.inflate(
                                                LayoutInflater.from(parent.getContext()),
                                                R.layout.item_message_end,
                                                parent,
                                                false));
                        case START ->
                                new StartBubbleMessageItemViewHolder(
                                        DataBindingUtil.inflate(
                                                LayoutInflater.from(parent.getContext()),
                                                R.layout.item_message_start,
                                                parent,
                                                false));
                        default -> throw new AssertionError("Unable to create ViewHolder for type");
                    };
            viewHolder.itemView.setTag(viewHolder);
            return viewHolder;
        }
    }

    @NonNull
    @Override
    public View getView(final int position, final View view, final @NonNull ViewGroup parent) {
        final Message message = getItem(position);
        final int type = getItemViewType(message, bubbleDesign.alignStart);
        final MessageItemViewHolder viewHolder = getViewHolder(view, parent, type);

        final View rendered;
        if (type == DATE_SEPARATOR
                && viewHolder instanceof DateSeperatorMessageItemViewHolder messageItemViewHolder) {
            rendered = render(message, messageItemViewHolder);
        } else if (type == RTP_SESSION
                && viewHolder instanceof RtpSessionMessageItemViewHolder messageItemViewHolder) {
            rendered = render(message, messageItemViewHolder);
        } else if (type == STATUS
                && viewHolder instanceof StatusMessageItemViewHolder messageItemViewHolder) {
            rendered = render(message, messageItemViewHolder);
        } else if ((type == END || type == START)
                && viewHolder instanceof BubbleMessageItemViewHolder messageItemViewHolder) {
            rendered = render(position, message, messageItemViewHolder);
        } else {
            throw new AssertionError();
        }

        // Row highlight: the keyboard cursor and multi-select both use the same
        // green tint.
        final boolean isCursor = navSelectedUuid != null
                && navSelectedUuid.equals(message.getUuid());
        final boolean isSelected = selectedUuids.contains(message.getUuid());
        if (isCursor || isSelected) {
            rendered.setBackgroundColor(0x30008268);
        } else {
            rendered.setBackground(null);
        }

        return rendered;
    }

    private View render(
            final int position,
            final Message message,
            final BubbleMessageItemViewHolder viewHolder) {
        final boolean omemoEncryption = message.getEncryption() == Message.ENCRYPTION_AXOLOTL;
        final boolean isInValidSession =
                message.isValidInSession() && (!omemoEncryption || message.isTrusted());
        final Conversational conversation = message.getConversation();
        final Account account = conversation.getAccount();

        final boolean colorfulBackground = this.bubbleDesign.colorfulChatBubbles;
        final boolean received = message.getStatus() == Message.STATUS_RECEIVED;
        final BubbleColor bubbleColor;
        if (received) {
            if (isInValidSession) {
                bubbleColor = colorfulBackground ? BubbleColor.TERTIARY : BubbleColor.SURFACE;
            } else {
                bubbleColor = BubbleColor.WARNING;
            }
        } else {
            bubbleColor = colorfulBackground ? BubbleColor.SECONDARY : BubbleColor.SURFACE_HIGH;
        }

        final var mergeIntoTop = mergeIntoTop(position, message);
        final var mergeIntoBottom = mergeIntoBottom(position, message);
        final boolean showAvatar;
        if (viewHolder instanceof StartBubbleMessageItemViewHolder) {
            showAvatar =
                    bubbleDesign.showAvatars11
                            || message.getConversation().getMode() == Conversation.MODE_MULTI;
        } else if (viewHolder instanceof EndBubbleMessageItemViewHolder) {
            showAvatar = bubbleDesign.showAvatarsAccounts;
        } else {
            throw new IllegalStateException("Unrecognized BubbleMessageItemViewHolder");
        }
        setBubblePadding(viewHolder.root(), mergeIntoTop, mergeIntoBottom);
        if (showAvatar) {
            final var requiresAvatar =
                    viewHolder instanceof StartBubbleMessageItemViewHolder
                            ? !mergeIntoTop
                            : !mergeIntoBottom;
            setRequiresAvatar(viewHolder, requiresAvatar);
            AvatarWorkerTask.loadAvatar(
                    message, viewHolder.contactPicture(), R.dimen.bubble_avatar_size);
        } else {
            viewHolder.contactPicture().setVisibility(View.GONE);
        }
        setAvatarDistance(viewHolder.messageBox(), viewHolder.getClass(), showAvatar);
        viewHolder.messageBox().setClipToOutline(true);

        resetClickListener(viewHolder.messageBox(), viewHolder.messageBody());

        // Whole-row tap handler (search results): highlight the tapped result.
        // Only attached when a listener is set, so chat bubbles are unaffected.
        // Wired on the row root + box + body so a tap anywhere on the row (not
        // just the bubble text) registers.
        if (onMessageBoxClicked != null) {
            final android.view.View.OnClickListener tap =
                    v -> onMessageBoxClicked.onMessageBoxClicked(message);
            viewHolder.root().setOnClickListener(tap);
            viewHolder.messageBox().setOnClickListener(tap);
            viewHolder.messageBody().setOnClickListener(tap);
            // Tapping a result only highlights it (keyboard Up/Down plays the
            // navigation tick instead); suppress the framework click sound so the
            // tap itself stays silent.
            viewHolder.root().setSoundEffectsEnabled(false);
            viewHolder.messageBox().setSoundEffectsEnabled(false);
            viewHolder.messageBody().setSoundEffectsEnabled(false);
        }

        viewHolder.quickReaction().setVisibility(View.GONE);
        viewHolder.quickReaction().setOnClickListener(v -> {
            addReaction(message);
            if (onQuickReactionClicked != null) onQuickReactionClicked.run();
        });

        viewHolder
                .contactPicture()
                .setOnClickListener(
                        v -> {
                            if (MessageAdapter.this.mOnContactPictureClickedListener != null) {
                                MessageAdapter.this.mOnContactPictureClickedListener
                                        .onContactPictureClicked(message);
                            }
                        });
        viewHolder
                .contactPicture()
                .setOnLongClickListener(
                        v -> {
                            if (MessageAdapter.this.mOnContactPictureLongClickedListener != null) {
                                MessageAdapter.this.mOnContactPictureLongClickedListener
                                        .onContactPictureLongClicked(v, message);
                                return true;
                            } else {
                                return false;
                            }
                        });

        resetAudioLayoutOverrides(viewHolder);
        final Transferable transferable = message.getTransferable();
        final boolean unInitiatedButKnownSize = MessageUtils.unInitiatedButKnownSize(message);
        final boolean viewOnceReceived = message.isViewOnce()
                && message.getStatus() == Message.STATUS_RECEIVED
                && !message.isDeleted();
        final boolean viewOnceConsumed = viewOnceReceived
                && activity.xmppConnectionService.isViewOnceConsumed(message);
        final boolean viewOnceDownloaded = viewOnceReceived
                && !viewOnceConsumed
                && activity.xmppConnectionService.getFileBackend().getFile(message).exists();
        // The poster's own copy: hide it behind the same "tap to view/listen"
        // button as the recipient (no inline thumbnail/player), but opening it
        // never consumes — consumeViewOnceMedia() no-ops for a non-RECEIVED
        // message, so the poster can re-open it any number of times.
        final boolean viewOnceSent = message.isViewOnce()
                && message.getStatus() != Message.STATUS_RECEIVED
                && !message.isDeleted()
                && activity.xmppConnectionService.getFileBackend().getFile(message).exists();
        if (viewOnceConsumed) {
            // Already viewed on another of this account's devices (per the
            // per-JID ledger) — render the spent tombstone, never tappable.
            final String mime = message.getMimeType();
            final boolean video = mime != null && mime.startsWith("video/");
            final boolean audio = mime != null && mime.startsWith("audio/");
            displayInfoMessage(
                    viewHolder,
                    activity.getString(
                            audio
                                    ? R.string.view_once_voice_viewed
                                    : video
                                            ? R.string.view_once_video_viewed
                                            : R.string.view_once_photo_viewed),
                    bubbleColor);
        } else if (viewOnceDownloaded || viewOnceSent) {
            // Downloaded but not yet viewed (or our own sent copy): intercept
            // BEFORE the normal media preview so we never show a thumbnail — just
            // "tap to view", which opens the secure single-view viewer. The
            // sender's copy opens the same way but is never consumed. Not-yet-
            // downloaded view-once falls through to the normal download
            // placeholder below (same "Download/Check size" UX as any media).
            displayViewOnceMessage(viewHolder, message, bubbleColor);
        } else if (unInitiatedButKnownSize
                || message.isDeleted()
                || (transferable != null
                        && transferable.getStatus() != Transferable.STATUS_UPLOADING)) {
            if (!message.isDeleted()
                    && (unInitiatedButKnownSize
                            || transferable != null
                                    && transferable.getStatus() == Transferable.STATUS_OFFER)) {
                displayDownloadableMessage(
                        viewHolder,
                        message,
                        activity.getString(
                                R.string.download_x_file,
                                UIHelper.getFileDescriptionString(activity, message)),
                        bubbleColor);
            } else if (!message.isDeleted()
                    && transferable != null
                    && transferable.getStatus() == Transferable.STATUS_OFFER_CHECK_FILESIZE) {
                displayDownloadableMessage(
                        viewHolder,
                        message,
                        activity.getString(
                                R.string.check_x_filesize,
                                UIHelper.getFileDescriptionString(activity, message)),
                        bubbleColor);
            } else {
                displayInfoMessage(
                        viewHolder,
                        UIHelper.getMessagePreview(activity, message).first,
                        bubbleColor);
            }
        } else if (message.isFileOrImage()
                && message.getEncryption() != Message.ENCRYPTION_PGP
                && message.getEncryption() != Message.ENCRYPTION_DECRYPTION_FAILED) {
            final DownloadableFile existingFile =
                    activity.xmppConnectionService.getFileBackend().getFile(message);
            if (!existingFile.exists()) {
                message.setDeleted(true);
                activity.xmppConnectionService.updateMessage(message, false);
                displayInfoMessage(
                        viewHolder,
                        UIHelper.getMessagePreview(activity, message).first,
                        bubbleColor);
            } else if (message.getFileParams().width > 0 && message.getFileParams().height > 0) {
                displayMediaPreviewMessage(viewHolder, message, bubbleColor);
            } else if (message.getFileParams().runtime > 0) {
                displayAudioMessage(viewHolder, message, bubbleColor);
            } else {
                // An audio file with no duration (runtime == 0) is almost always a
                // voice note whose FileParams were computed before the file
                // finished downloading/decrypting — the duration IS in the file,
                // we just read it too early. Re-extract it in the background; if
                // recovered, the bubble re-renders as a proper voice note. Until
                // then (or if the duration genuinely can't be read) it stays an
                // openable file rather than a broken 0:00 player.
                if (isAudioFile(message)) {
                    recoverAudioDurationIfNeeded(message);
                }
                displayOpenableMessage(viewHolder, message, bubbleColor);
            }
        } else if (message.getEncryption() == Message.ENCRYPTION_PGP) {
            if (account.isPgpDecryptionServiceConnected()) {
                if (conversation instanceof Conversation
                        && !account.hasPendingPgpIntent((Conversation) conversation)) {
                    displayInfoMessage(
                            viewHolder,
                            activity.getString(R.string.message_decrypting),
                            bubbleColor);
                } else {
                    displayInfoMessage(
                            viewHolder, activity.getString(R.string.pgp_message), bubbleColor);
                }
            } else {
                displayInfoMessage(
                        viewHolder, activity.getString(R.string.install_openkeychain), bubbleColor);
                viewHolder.messageBox().setOnClickListener(this::promptOpenKeychainInstall);
                viewHolder.messageBody().setOnClickListener(this::promptOpenKeychainInstall);
            }
        } else if (message.getEncryption() == Message.ENCRYPTION_DECRYPTION_FAILED) {
            displayInfoMessage(
                    viewHolder, activity.getString(R.string.decryption_failed), bubbleColor);
        } else if (message.getEncryption() == Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE) {
            displayInfoMessage(
                    viewHolder,
                    activity.getString(R.string.not_encrypted_for_this_device),
                    bubbleColor);
        } else if (message.getEncryption() == Message.ENCRYPTION_AXOLOTL_FAILED) {
            displayInfoMessage(
                    viewHolder, activity.getString(R.string.omemo_decryption_failed), bubbleColor);
        } else {
            if (message.isGeoUri()) {
                displayLocationMessage(viewHolder, message, bubbleColor);
            } else if (message.bodyIsOnlyEmojis() && message.getType() != Message.TYPE_PRIVATE) {
                displayEmojiMessage(viewHolder, message.getBody().trim(), bubbleColor);
            } else if (message.treatAsDownloadable()) {
                try {
                    final URI uri = new URI(message.getBody());
                    displayDownloadableMessage(
                            viewHolder,
                            message,
                            activity.getString(
                                    R.string.check_x_filesize_on_host,
                                    UIHelper.getFileDescriptionString(activity, message),
                                    uri.getHost()),
                            bubbleColor);
                } catch (Exception e) {
                    displayDownloadableMessage(
                            viewHolder,
                            message,
                            activity.getString(
                                    R.string.check_x_filesize,
                                    UIHelper.getFileDescriptionString(activity, message)),
                            bubbleColor);
                }
            } else {
                displayTextMessage(viewHolder, message, bubbleColor);
            }
        }

        // "Wide text bubbles" setting: only true plain-text messages
        // (no media, no download offer, no geo, no info-message variant)
        // extend across the chat width. Reset per-bind because the
        // ListView reuses view holders across message types.
        applyBubbleMaxWidth(viewHolder, message, received);

        bindUrlPreview(viewHolder, message, bubbleColor);

        // Global "Search messages" results render with mForceNames=true.
        // Each bubble overrides the sender-name slot at the top with the
        // conversation/group name so the user knows where each match came
        // from. The bottom timeInfo line still includes the sender's
        // display name, so for group chats both pieces are visible.
        if (mForceNames) {
            final var convo = message.getConversation();
            final CharSequence convName =
                    convo instanceof Conversation c ? c.getName() : null;
            if (!Strings.isNullOrEmpty(
                    convName == null ? null : convName.toString().trim())) {
                viewHolder.senderName().setVisibility(View.VISIBLE);
                viewHolder.senderName().setTypeface(null, Typeface.BOLD);
                viewHolder.senderName().setText(convName);
            }
        }

        setBackgroundTint(viewHolder.messageBox(), bubbleColor);
        setTextColor(viewHolder.messageBody(), bubbleColor);

        if (received && viewHolder instanceof StartBubbleMessageItemViewHolder startViewHolder) {
            setTextColor(startViewHolder.encryption(), bubbleColor);
            if (isInValidSession) {
                startViewHolder.encryption().setVisibility(View.GONE);
            } else {
                startViewHolder.encryption().setVisibility(View.VISIBLE);
                if (omemoEncryption && !message.isTrusted()) {
                    startViewHolder.encryption().setText(R.string.not_trusted);
                } else {
                    startViewHolder
                            .encryption()
                            .setText(CryptoHelper.encryptionTypeToText(message.getEncryption()));
                }
            }
            // A *viewed* view-once (empty body) is "deleted" (bytes wiped) but
            // its tombstone can still carry reactions. A retracted / deleted-for-me
            // view-once (non-empty body) is a true retraction — hide them.
            final boolean viewedViewOnce =
                    message.isViewOnce() && android.text.TextUtils.isEmpty(message.getBody());
            final boolean hideReactions =
                    (message.isDeleted() && !viewedViewOnce)
                            || message.getEncryption()
                                    == Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE;
            if (hideReactions) {
                viewHolder.reactions().setVisibility(View.GONE);
            } else {
                final boolean remaining = Restrictions.reactionsPerUserRemaining(message);
                if (remaining) {
                    BindingAdapters.setReactionsOnReceived(
                            viewHolder.reactions(),
                            message.getAggregatedReactions(),
                            reactions -> sendReactions(message, reactions),
                            emoji -> showDetailedReaction(message, emoji),
                            () -> addReaction(message));
                } else {
                    BindingAdapters.setReactionsOnSent(
                            viewHolder.reactions(),
                            message.getAggregatedReactions(),
                            reactions -> sendReactions(message, reactions),
                            emoji -> showDetailedReaction(message, emoji));
                }
            }
        } else {
            if (viewHolder instanceof StartBubbleMessageItemViewHolder startViewHolder) {
                startViewHolder.encryption().setVisibility(View.GONE);
            }
            // A *viewed* view-once (empty body) is "deleted" (bytes wiped) but
            // its tombstone can still carry reactions. A retracted / deleted-for-me
            // view-once (non-empty body) is a true retraction — hide them.
            final boolean viewedViewOnce =
                    message.isViewOnce() && android.text.TextUtils.isEmpty(message.getBody());
            final boolean hideReactions =
                    (message.isDeleted() && !viewedViewOnce)
                            || message.getEncryption()
                                    == Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE;
            if (hideReactions) {
                viewHolder.reactions().setVisibility(View.GONE);
            } else {
                BindingAdapters.setReactionsOnSent(
                        viewHolder.reactions(),
                        message.getAggregatedReactions(),
                        reactions -> sendReactions(message, reactions),
                        emoji -> showDetailedReaction(message, emoji));
            }
        }

        displayStatus(viewHolder, message, bubbleColor);
        if (viewHolder.messageBody().getVisibility() == View.VISIBLE) {
            final View timeRow = (View) viewHolder.time().getParent();
            timeRow.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            final int timeRowWidth = timeRow.getMeasuredWidth();
            if (timeRowWidth > viewHolder.messageBody().getMinimumWidth()) {
                viewHolder.messageBody().setMinWidth(timeRowWidth);
            }
        }
        return viewHolder.root();
    }

    /**
     * Human date label for a timestamp — "Today" / "Yesterday" / full date.
     * Shared by the inline date separators and the floating date header pill
     * (ConversationFragment) so both read identically.
     */
    public static CharSequence getDateLabel(
            final android.content.Context context, final long timestamp) {
        if (UIHelper.today(timestamp)) {
            return context.getString(R.string.today);
        } else if (UIHelper.yesterday(timestamp)) {
            return context.getString(R.string.yesterday);
        } else {
            return DateUtils.formatDateTime(
                    context,
                    timestamp,
                    DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR);
        }
    }

    private View render(
            final Message message, final DateSeperatorMessageItemViewHolder viewHolder) {
        final boolean colorfulBackground = this.bubbleDesign.colorfulChatBubbles;
        // The floating date pill (ConversationFragment) hides the inline
        // separator that's merged into it by setting this row INVISIBLE; a
        // recycled separator view must therefore start visible again.
        viewHolder.binding.getRoot().setVisibility(View.VISIBLE);
        viewHolder.binding.messageBody.setText(getDateLabel(activity, message.getTimeSent()));
        // Fill like a sent bubble, outline like a received bubble (see
        // applyDatePillBackground); text stays the sent-bubble on-colour.
        applyDatePillBackground(viewHolder.binding.messageBox, colorfulBackground);
        setTextColor(
                viewHolder.binding.messageBody,
                colorfulBackground ? BubbleColor.SECONDARY : BubbleColor.SURFACE_HIGH);
        return viewHolder.binding.getRoot();
    }

    private View render(final Message message, final RtpSessionMessageItemViewHolder viewHolder) {
        final boolean colorfulBackground = this.bubbleDesign.colorfulChatBubbles;
        final boolean received = message.getStatus() <= Message.STATUS_RECEIVED;
        final RtpSessionStatus rtpSessionStatus = RtpSessionStatus.of(message.getBody());
        final long duration = rtpSessionStatus.duration;
        if (received) {
            if (duration > 0) {
                viewHolder.binding.messageBody.setText(
                        activity.getString(
                                R.string.incoming_call_duration_timestamp,
                                TimeFrameUtils.resolve(activity, duration),
                                UIHelper.readableTimeDifferenceFull(
                                        activity, message.getTimeSent())));
            } else if (rtpSessionStatus.successful) {
                viewHolder.binding.messageBody.setText(R.string.incoming_call);
            } else {
                viewHolder.binding.messageBody.setText(
                        activity.getString(
                                R.string.missed_call_timestamp,
                                UIHelper.readableTimeDifferenceFull(
                                        activity, message.getTimeSent())));
            }
        } else {
            if (duration > 0) {
                viewHolder.binding.messageBody.setText(
                        activity.getString(
                                R.string.outgoing_call_duration_timestamp,
                                TimeFrameUtils.resolve(activity, duration),
                                UIHelper.readableTimeDifferenceFull(
                                        activity, message.getTimeSent())));
            } else {
                viewHolder.binding.messageBody.setText(
                        activity.getString(
                                R.string.outgoing_call_timestamp,
                                UIHelper.readableTimeDifferenceFull(
                                        activity, message.getTimeSent())));
            }
        }
        if (colorfulBackground) {
            setBackgroundTint(viewHolder.binding.messageBox, BubbleColor.SECONDARY);
            setTextColor(viewHolder.binding.messageBody, BubbleColor.SECONDARY);
            setImageTint(viewHolder.binding.indicatorReceived, BubbleColor.SECONDARY);
        } else {
            setBackgroundTint(viewHolder.binding.messageBox, BubbleColor.SURFACE_HIGH);
            setTextColor(viewHolder.binding.messageBody, BubbleColor.SURFACE_HIGH);
            setImageTint(viewHolder.binding.indicatorReceived, BubbleColor.SURFACE_HIGH);
        }
        viewHolder.binding.indicatorReceived.setImageResource(
                RtpSessionStatus.getDrawable(received, rtpSessionStatus.successful));
        return viewHolder.binding.getRoot();
    }

    private View render(final Message message, final StatusMessageItemViewHolder viewHolder) {
        final var conversation = message.getConversation();
        if (BODY_LOAD_MORE.equals(message.getBody())) {
            viewHolder.binding.statusMessage.setVisibility(View.GONE);
            viewHolder.binding.messagePhoto.setVisibility(View.GONE);
            viewHolder.binding.statusIcon.setVisibility(View.GONE);
            viewHolder.binding.loadMoreMessages.setVisibility(View.VISIBLE);
            viewHolder.binding.loadMoreMessages.setOnClickListener(
                    v -> loadMoreMessages((Conversation) message.getConversation()));
        } else if (BODY_LOCAL_TIME.equals(message.getBody())
                && conversation instanceof Conversation c) {
            final var offset = ZoneOffset.ofTotalSeconds(Ints.saturatedCast(message.getTimeSent()));
            final var localDateTime = Instant.now().atZone(offset);
            final var resources = viewHolder.binding.statusMessage.getContext().getResources();
            final var time =
                    new SpannableString(
                            localDateTime.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString());
            time.setSpan(
                    new StyleSpan(android.graphics.Typeface.BOLD),
                    0,
                    time.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            viewHolder.binding.statusMessage.setText(
                    TextUtils.expandTemplate(
                            resources.getString(R.string.its_time_for_contact), time, c.getName()));
            configureForStatusMessage(viewHolder, R.drawable.ic_schedule_24dp);
        } else if (BODY_DND.equals(message.getBody()) && conversation instanceof Conversation c) {
            final var resources = viewHolder.binding.statusMessage.getContext().getResources();
            viewHolder.binding.statusMessage.setText(
                    resources.getString(
                            R.string.contact_has_paused_their_notifications, c.getName()));
            configureForStatusMessage(viewHolder, R.drawable.ic_notifications_paused_24dp);
        } else {
            viewHolder.binding.statusMessage.setVisibility(View.VISIBLE);
            viewHolder.binding.loadMoreMessages.setVisibility(View.GONE);
            viewHolder.binding.statusIcon.setVisibility(View.GONE);
            viewHolder.binding.statusMessage.setText(message.getBody());
            boolean showAvatar;
            if (conversation.getMode() == Conversation.MODE_SINGLE) {
                showAvatar = false;
            } else if (message.getCounterpart() != null
                    || message.getTrueCounterpart() != null
                    || (message.getCounterparts() != null
                            && !message.getCounterparts().isEmpty())) {
                showAvatar = true;
                AvatarWorkerTask.loadAvatar(
                        message, viewHolder.binding.messagePhoto, R.dimen.avatar_on_status_message);
            } else {
                showAvatar = false;
            }
            if (showAvatar) {
                viewHolder.binding.messagePhoto.setAlpha(0.5f);
                viewHolder.binding.messagePhoto.setVisibility(View.VISIBLE);
            } else {
                viewHolder.binding.messagePhoto.setVisibility(View.GONE);
            }
            // Long-press to show full list of readers
            final var counterparts = message.getCounterparts();
            if (counterparts != null && !counterparts.isEmpty()) {
                viewHolder.binding.statusMessage.setOnLongClickListener(v -> {
                    final String[] names = new String[counterparts.size()];
                    for (int i = 0; i < counterparts.size(); i++) {
                        names[i] = counterparts.get(i).getDisplayName();
                    }
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                            .setTitle(names.length + (names.length == 1 ? " person read" : " people read"))
                            .setItems(names, null)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    return true;
                });
            } else {
                viewHolder.binding.statusMessage.setOnLongClickListener(null);
            }
        }
        return viewHolder.binding.getRoot();
    }

    private static void configureForStatusMessage(
            final StatusMessageItemViewHolder viewHolder, final @DrawableRes int imageResource) {
        viewHolder.binding.statusMessage.setVisibility(View.VISIBLE);
        viewHolder.binding.loadMoreMessages.setVisibility(View.GONE);
        viewHolder.binding.messagePhoto.setVisibility(View.GONE);
        viewHolder.binding.statusIcon.setImageResource(imageResource);
        viewHolder.binding.statusIcon.setVisibility(View.VISIBLE);
    }

    private void setAvatarDistance(
            final LinearLayout messageBox,
            final Class<? extends BubbleMessageItemViewHolder> clazz,
            final boolean showAvatar) {
        final ViewGroup.MarginLayoutParams layoutParams =
                (ViewGroup.MarginLayoutParams) messageBox.getLayoutParams();
        if (showAvatar) {
            final var resources = messageBox.getResources();
            if (clazz == StartBubbleMessageItemViewHolder.class) {
                layoutParams.setMarginStart(
                        resources.getDimensionPixelSize(R.dimen.bubble_avatar_distance));
                layoutParams.setMarginEnd(0);
            } else if (clazz == EndBubbleMessageItemViewHolder.class) {
                layoutParams.setMarginStart(0);
                layoutParams.setMarginEnd(
                        resources.getDimensionPixelSize(R.dimen.bubble_avatar_distance));
            } else {
                throw new AssertionError("Avatar distances are not available on this view type");
            }
        } else {
            layoutParams.setMarginStart(0);
            layoutParams.setMarginEnd(0);
        }
        messageBox.setLayoutParams(layoutParams);
    }

    private void setBubblePadding(
            final ConstraintLayout root,
            final boolean mergeIntoTop,
            final boolean mergeIntoBottom) {
        final var resources = root.getResources();
        final var horizontal = resources.getDimensionPixelSize(R.dimen.bubble_horizontal_padding);
        final int top =
                resources.getDimensionPixelSize(
                        mergeIntoTop
                                ? R.dimen.bubble_vertical_padding_minimum
                                : R.dimen.bubble_vertical_padding);
        final int bottom =
                resources.getDimensionPixelSize(
                        mergeIntoBottom
                                ? R.dimen.bubble_vertical_padding_minimum
                                : R.dimen.bubble_vertical_padding);
        root.setPadding(horizontal, top, horizontal, bottom);
    }

    private void setRequiresAvatar(
            final BubbleMessageItemViewHolder viewHolder, final boolean requiresAvatar) {
        final var layoutParams = viewHolder.contactPicture().getLayoutParams();
        if (requiresAvatar) {
            final var resources = viewHolder.contactPicture().getResources();
            final var avatarSize = resources.getDimensionPixelSize(R.dimen.bubble_avatar_size);
            layoutParams.height = avatarSize;
            viewHolder.contactPicture().setVisibility(View.VISIBLE);
            viewHolder.messageBox().setMinimumHeight(avatarSize);
        } else {
            layoutParams.height = 0;
            viewHolder.contactPicture().setVisibility(View.INVISIBLE);
            viewHolder.messageBox().setMinimumHeight(0);
        }
        viewHolder.contactPicture().setLayoutParams(layoutParams);
    }

    private boolean mergeIntoTop(final int position, final Message message) {
        if (position < 0) {
            return false;
        }
        final var top = getItem(position - 1);
        return merge(top, message);
    }

    private boolean mergeIntoBottom(final int position, final Message message) {
        final Message bottom;
        try {
            bottom = getItem(position + 1);
        } catch (final IndexOutOfBoundsException e) {
            return false;
        }
        return merge(message, bottom);
    }

    private static boolean merge(final Message a, final Message b) {
        if (getItemViewType(a, false) != getItemViewType(b, false)) {
            return false;
        }
        final var receivedA = a.getStatus() == Message.STATUS_RECEIVED;
        final var receivedB = b.getStatus() == Message.STATUS_RECEIVED;
        if (receivedA != receivedB) {
            return false;
        }
        if (homogenizedEncryption(a.getEncryption()) != homogenizedEncryption(b.getEncryption())
                || !Objects.equal(a.getFingerprint(), b.getFingerprint())) {
            return false;
        }
        if (a.getConversation().getMode() == Conversation.MODE_MULTI
                && a.getStatus() == Message.STATUS_RECEIVED) {
            final var occupantIdA = a.getOccupantId();
            final var occupantIdB = b.getOccupantId();
            if (occupantIdA != null && occupantIdB != null) {
                if (!occupantIdA.equals(occupantIdB)) {
                    return false;
                }
            }
            final var counterPartA = a.getCounterpart();
            final var counterPartB = b.getCounterpart();
            if (counterPartA == null || !counterPartA.equals(counterPartB)) {
                return false;
            }
        }
        return b.getTimeSent() - a.getTimeSent() <= Config.MESSAGE_MERGE_WINDOW;
    }

    private static int homogenizedEncryption(final int encryption) {
        return switch (encryption) {
            case Message.ENCRYPTION_AXOLOTL,
                    Message.ENCRYPTION_AXOLOTL_FAILED,
                    Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE ->
                    Message.ENCRYPTION_AXOLOTL;
            case Message.ENCRYPTION_PGP,
                    Message.ENCRYPTION_DECRYPTED,
                    Message.ENCRYPTION_DECRYPTION_FAILED ->
                    Message.ENCRYPTION_PGP;
            default -> encryption;
        };
    }

    private boolean showDetailedReaction(final Message message, final String emoji) {
        final var c = message.getConversation();
        if (!(c instanceof Conversation conversation)) {
            return false;
        }
        final var reactions =
                Collections2.filter(
                        message.getReactions(), r -> r.normalizedReaction().equals(emoji));
        final String names;
        if (c.getMode() == Conversational.MODE_MULTI) {
            final var users = conversation.getMucOptions().getUsersOrStubs(reactions);
            if (users.isEmpty()) {
                return true;
            }
            names = UIHelper.concatNames(users);
        } else {
            boolean hasReceived = false;
            boolean hasSelf = false;
            for (final var r : reactions) {
                if (r.received) hasReceived = true;
                else hasSelf = true;
            }
            if (!hasReceived && !hasSelf) {
                return true;
            }
            final java.util.List<String> nameList = new java.util.ArrayList<>(2);
            if (hasReceived) {
                final var contact = conversation.getContact();
                nameList.add(contact != null ? contact.getDisplayName() : conversation.getName().toString());
            }
            if (hasSelf) {
                nameList.add(activity.getString(R.string.me));
            }
            names = String.join(", ", nameList);
        }
        final MaterialAlertDialogBuilder dialogBuilder =
                new MaterialAlertDialogBuilder(activity);
        dialogBuilder.setTitle(emoji);
        dialogBuilder.setMessage(names);
        dialogBuilder.create().show();
        return true;
    }

    private void sendReactions(final Message message, final Collection<String> reactions) {
        activity.sendReactions(message, reactions);
    }

    private void addReaction(final Message message) {
        final var intent = new android.content.Intent(activity, eu.siacs.conversations.ui.AddReactionActivity.class);
        intent.putExtra("conversation", message.getConversation().getUuid());
        intent.putExtra("message", message.getUuid());
        activity.startActivity(intent);
    }

    private void promptOpenKeychainInstall(View view) {
        activity.showInstallPgpDialog();
    }

    public FileBackend getFileBackend() {
        return activity.xmppConnectionService.getFileBackend();
    }

    public void stopAudioPlayer() {
        audioPlayer.stop();
    }

    /** Stop + consume any in-progress one-time voice note (e.g. on leaving the chat). */
    public void stopOneTimeAudio() {
        oneTimeAudio.stopAndConsume();
    }

    /** Consume a one-time voice note (wipe + ledger) and refresh the list so the
     *  bubble flips to the "Voice note · viewed" tombstone. Called by the
     *  one-time controller on stop / completion / leave. */
    public void consumeOneTimeVoice(final Message message) {
        if (activity.xmppConnectionService != null) {
            activity.xmppConnectionService.consumeViewOnceMedia(message);
        }
        notifyDataSetChanged();
    }


    public void unregisterListenerInAudioPlayer() {
        audioPlayer.unregisterListener();
    }

    public void startStopPending() {
        audioPlayer.startStopPending();
    }

    public void openDownloadable(Message message) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(
                                activity, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
            ConversationFragment.registerPendingMessage(activity, message);
            ActivityCompat.requestPermissions(
                    activity,
                    new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    ConversationsActivity.REQUEST_OPEN_MESSAGE);
            return;
        }
        final DownloadableFile file =
                activity.xmppConnectionService.getFileBackend().getFile(message);
        if (!file.exists()) {
            // Won't open the viewer — reveal the bubble thumbnail we hid on tap.
            MediaViewerActivity.cancelSharedElement();
            Toast.makeText(activity, R.string.file_deleted, Toast.LENGTH_SHORT).show();
            if (!message.isDeleted()) {
                message.setDeleted(true);
                activity.xmppConnectionService.updateMessage(message, false);
            }
            return;
        }
        final String mime = message.getMimeType();
        if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
            final Conversation conversation = (Conversation) message.getConversation();
            MediaViewerActivity.launch(activity, conversation, message);
        } else {
            // Not handled by the media viewer — reveal the bubble thumbnail again.
            MediaViewerActivity.cancelSharedElement();
            ViewUtil.view(activity, file);
        }
    }

    private void showLocation(Message message) {
        for (Intent intent : GeoHelper.createGeoIntentsFromMessage(activity, message)) {
            if (intent.resolveActivity(getContext().getPackageManager()) != null) {
                getContext().startActivity(intent);
                return;
            }
        }
        Toast.makeText(
                        activity,
                        R.string.no_application_found_to_display_location,
                        Toast.LENGTH_SHORT)
                .show();
    }

    /**
     * Adjust the bubble's max-width guideline. Default 80/20 (the bubble
     * never exceeds 80% of the screen), widened to 100/0 for plain-text
     * messages when the user has opted into wide text bubbles. Resetting
     * is mandatory because view holders are reused across message types.
     */
    private void applyBubbleMaxWidth(
            final BubbleMessageItemViewHolder viewHolder,
            final Message message,
            final boolean received) {
        final boolean wide = this.bubbleDesign.wideTextBubbles && isTextOnlyBubble(message);
        final View root = viewHolder.root();
        if (root == null) return;
        final View g = root.findViewById(R.id.guideline_max_width);
        if (!(g instanceof androidx.constraintlayout.widget.Guideline guideline)) return;
        final float percent;
        if (wide) {
            percent = received ? 1.0f : 0.0f;
        } else {
            percent = received ? 0.80f : 0.20f;
        }
        guideline.setGuidelinePercent(percent);
    }

    /**
     * True when this message would render as a plain-text bubble — matches
     * the same conditions that route through displayTextMessage(). Excludes
     * images, videos, audio, files, geo URIs, downloadable offers, decryption
     * failure / PGP placeholders, deleted-message stubs, and the emoji-only
     * jumbo path.
     */
    private static boolean isTextOnlyBubble(final Message message) {
        if (message == null) return false;
        if (message.isDeleted()) return false;
        if (message.isFileOrImage()) return false;
        if (message.treatAsDownloadable()) return false;
        if (message.isGeoUri()) return false;
        if (message.getTransferable() != null) return false;
        if (message.bodyIsOnlyEmojis()) return false;
        final int enc = message.getEncryption();
        if (enc == Message.ENCRYPTION_PGP
                || enc == Message.ENCRYPTION_DECRYPTION_FAILED
                || enc == Message.ENCRYPTION_AXOLOTL_NOT_FOR_THIS_DEVICE
                || enc == Message.ENCRYPTION_AXOLOTL_FAILED) {
            return false;
        }
        return true;
    }

    public void updatePreferences() {
        final AppSettings appSettings = new AppSettings(activity);
        this.bubbleDesign =
                new BubbleDesign(
                        appSettings.isColorfulChatBubbles(),
                        appSettings.isAlignStart(),
                        appSettings.isLargeFont(),
                        forceShowAvatars || appSettings.isShowAvatars11(),
                        forceShowAvatars || appSettings.isShowAvatarsAccounts(),
                        appSettings.isWideTextBubbles());
    }

    public void setForceShowAvatars(boolean force) {
        this.forceShowAvatars = force;
    }

    public void setHighlightedTerm(List<String> terms) {
        this.highlightedTerm = terms == null ? null : StylingHelper.filterHighlightedWords(terms);
    }


    public interface OnContactPictureClicked {
        void onContactPictureClicked(Message message);
    }

    public interface OnContactPictureLongClicked {
        void onContactPictureLongClicked(View v, Message message);
    }

    public interface OnErrorIconClickedListener {
        void onErrorIconClicked(Message message);
    }

    private OnErrorIconClickedListener mOnErrorIconClickedListener;

    public void setOnErrorIconClickedListener(OnErrorIconClickedListener listener) {
        this.mOnErrorIconClickedListener = listener;
    }

    private static void setBackgroundTint(final LinearLayout view, final BubbleColor bubbleColor) {
        view.setBackgroundTintList(bubbleToColorStateList(view, bubbleColor));
    }

    private static ColorStateList bubbleToColorStateList(
            final View view, final BubbleColor bubbleColor) {
        final @AttrRes int colorAttributeResId =
                switch (bubbleColor) {
                    case SURFACE ->
                            Activities.isNightMode(view.getContext())
                                    ? com.google.android.material.R.attr.colorSurfaceContainerHigh
                                    : com.google.android.material.R.attr.colorSurfaceContainerLow;
                    case SURFACE_HIGH ->
                            Activities.isNightMode(view.getContext())
                                    ? com.google.android.material.R.attr
                                            .colorSurfaceContainerHighest
                                    : com.google.android.material.R.attr.colorSurfaceContainerHigh;
                    case PRIMARY -> com.google.android.material.R.attr.colorPrimaryContainer;
                    case SECONDARY -> com.google.android.material.R.attr.colorSecondaryContainer;
                    case TERTIARY -> com.google.android.material.R.attr.colorTertiaryContainer;
                    case WARNING -> com.google.android.material.R.attr.colorErrorContainer;
                };
        return ColorStateList.valueOf(MaterialColors.getColor(view, colorAttributeResId));
    }

    private static @ColorInt int bubbleToColor(final View view, final BubbleColor bubbleColor) {
        return bubbleToColorStateList(view, bubbleColor).getDefaultColor();
    }

    public boolean isColorfulChatBubbles() {
        return this.bubbleDesign.colorfulChatBubbles;
    }

    /**
     * Style a date pill (the inline date separator and the floating date
     * header) so it's filled like a SENT bubble with an outline in the
     * RECEIVED bubble colour — both resolved from the current Material theme, so
     * they track light/dark and the "colorful bubbles" setting. Replaces the
     * tinted {@code background_message_separator} with an equivalent
     * rounded-rect (12dp, matching that drawable) plus the stroke.
     */
    public static void applyDatePillBackground(final View view, final boolean colorful) {
        final int fill =
                bubbleToColor(view, colorful ? BubbleColor.SECONDARY : BubbleColor.SURFACE_HIGH);
        final int stroke =
                bubbleToColor(view, colorful ? BubbleColor.TERTIARY : BubbleColor.SURFACE);
        final float density = view.getResources().getDisplayMetrics().density;
        final android.graphics.drawable.GradientDrawable d =
                new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        d.setCornerRadius(12 * density);
        d.setColor(fill);
        d.setStroke(Math.max(1, (int) (2 * density)), stroke);
        view.setBackground(d);
        // The pill views carry android:backgroundTint from XML, which would
        // otherwise tint the WHOLE drawable (fill AND stroke) one colour and
        // make the outline invisible. Clear it so the drawable's own fill +
        // stroke colours show.
        view.setBackgroundTintList(null);
    }

    public static void setImageTint(final ImageView imageView, final BubbleColor bubbleColor) {
        ImageViewCompat.setImageTintList(
                imageView, bubbleToOnSurfaceColorStateList(imageView, bubbleColor));
    }

    public static void setImageTintError(final ImageView imageView) {
        ImageViewCompat.setImageTintList(
                imageView,
                ColorStateList.valueOf(
                        MaterialColors.getColor(imageView, androidx.appcompat.R.attr.colorError)));
    }

    public static void setTextColor(final TextView textView, final BubbleColor bubbleColor) {
        final var color = bubbleToOnSurfaceColor(textView, bubbleColor);
        textView.setTextColor(color);
        if (BubbleColor.SURFACES.contains(bubbleColor)) {
            textView.setLinkTextColor(
                    MaterialColors.getColor(textView, androidx.appcompat.R.attr.colorPrimary));
        } else {
            textView.setLinkTextColor(color);
        }
    }

    private void setTextSize(final TextView textView, final boolean largeFont) {
        if (largeFont) {
            textView.setTextAppearance(
                    com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
        } else {
            textView.setTextAppearance(
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        }
        // Apply user font size preference
        final float scale = new eu.siacs.conversations.AppSettings(textView.getContext()).getFontSizeScale();
        if (scale != 1.0f) {
            textView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                    textView.getTextSize() * scale);
        }
    }

    private static @ColorInt int bubbleToOnSurfaceVariant(
            final View view, final BubbleColor bubbleColor) {
        final @AttrRes int colorAttributeResId;
        if (BubbleColor.SURFACES.contains(bubbleColor)) {
            colorAttributeResId = com.google.android.material.R.attr.colorOnSurfaceVariant;
        } else {
            colorAttributeResId = bubbleToOnSurface(bubbleColor);
        }
        return MaterialColors.getColor(view, colorAttributeResId);
    }

    private static @ColorInt int bubbleToOnSurfaceColor(
            final View view, final BubbleColor bubbleColor) {
        return MaterialColors.getColor(view, bubbleToOnSurface(bubbleColor));
    }

    public static ColorStateList bubbleToOnSurfaceColorStateList(
            final View view, final BubbleColor bubbleColor) {
        return ColorStateList.valueOf(bubbleToOnSurfaceColor(view, bubbleColor));
    }

    private static @AttrRes int bubbleToOnSurface(final BubbleColor bubbleColor) {
        return switch (bubbleColor) {
            case SURFACE, SURFACE_HIGH -> com.google.android.material.R.attr.colorOnSurface;
            case PRIMARY -> com.google.android.material.R.attr.colorOnPrimaryContainer;
            case SECONDARY -> com.google.android.material.R.attr.colorOnSecondaryContainer;
            case TERTIARY -> com.google.android.material.R.attr.colorOnTertiaryContainer;
            case WARNING -> com.google.android.material.R.attr.colorOnErrorContainer;
        };
    }

    public enum BubbleColor {
        SURFACE,
        SURFACE_HIGH,
        PRIMARY,
        SECONDARY,
        TERTIARY,
        WARNING;

        private static final Collection<BubbleColor> SURFACES =
                Arrays.asList(BubbleColor.SURFACE, BubbleColor.SURFACE_HIGH);
    }

    private static class BubbleDesign {
        public final boolean colorfulChatBubbles;
        public final boolean alignStart;
        public final boolean largeFont;
        public final boolean showAvatars11;
        public final boolean showAvatarsAccounts;
        public final boolean wideTextBubbles;

        private BubbleDesign(
                final boolean colorfulChatBubbles,
                final boolean alignStart,
                final boolean largeFont,
                final boolean showAvatars11,
                final boolean showAvatarsAccounts,
                final boolean wideTextBubbles) {
            this.colorfulChatBubbles = colorfulChatBubbles;
            this.alignStart = alignStart;
            this.largeFont = largeFont;
            this.showAvatars11 = showAvatars11;
            this.showAvatarsAccounts = showAvatarsAccounts;
            this.wideTextBubbles = wideTextBubbles;
        }
    }

    private abstract static class MessageItemViewHolder /*extends RecyclerView.ViewHolder*/ {

        private final View itemView;

        private MessageItemViewHolder(@NonNull View itemView) {
            this.itemView = itemView;
        }
    }

    private abstract static class BubbleMessageItemViewHolder extends MessageItemViewHolder {

        private BubbleMessageItemViewHolder(@NonNull View itemView) {
            super(itemView);
        }

        public abstract ConstraintLayout root();

        protected abstract ImageView indicatorEdit();

        protected abstract android.view.ViewGroup audioPlayer();

        protected abstract LinearLayout messageBox();

        protected abstract MaterialButton downloadButton();

        protected abstract ImageView image();

        protected abstract ImageView indicatorSecurity();

        protected abstract ImageView indicatorReceived();

        protected abstract TextView time();

        protected abstract TextView messageBody();

        protected abstract TextView senderName();

        protected abstract ImageView quoteMediaPreview();

        protected abstract ImageView quoteMediaPlayOverlay();

        protected abstract View quoteMediaContainer();

        protected abstract View quoteMediaPipe();

        protected abstract ImageView quoteMediaIcon();

        protected abstract TextView quoteMediaLabel();

        protected abstract MaterialButton quoteMediaButton();

        protected abstract ViewGroup quoteAudioPlayer();

        protected abstract ImageView contactPicture();

        protected abstract ChipGroup reactions();

        protected abstract MaterialButton quickReaction();

        protected abstract View urlPreviewCard();
    }

    private static class StartBubbleMessageItemViewHolder extends BubbleMessageItemViewHolder {

        private final ItemMessageStartBinding binding;

        public StartBubbleMessageItemViewHolder(@NonNull ItemMessageStartBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        @Override
        public ConstraintLayout root() {
            return (ConstraintLayout) this.binding.getRoot();
        }

        @Override
        protected ImageView indicatorEdit() {
            return this.binding.editIndicator;
        }

        @Override
        protected android.view.ViewGroup audioPlayer() {
            return this.binding.messageContent.audioPlayer;
        }

        @Override
        protected LinearLayout messageBox() {
            return this.binding.messageBox;
        }

        @Override
        protected MaterialButton downloadButton() {
            return this.binding.messageContent.downloadButton;
        }

        @Override
        protected ImageView image() {
            return this.binding.messageContent.messageImage;
        }

        protected ImageView indicatorSecurity() {
            return this.binding.securityIndicator;
        }

        @Override
        protected ImageView indicatorReceived() {
            return this.binding.indicatorReceived;
        }

        @Override
        protected TextView time() {
            return this.binding.messageTime;
        }

        @Override
        protected TextView messageBody() {
            return this.binding.messageContent.messageBody;
        }

        @Override
        protected ImageView quoteMediaPreview() {
            return this.binding.messageContent.quoteMediaPreview;
        }

        @Override
        protected ImageView quoteMediaPlayOverlay() {
            return this.binding.messageContent.quoteMediaPlayOverlay;
        }

        @Override
        protected View quoteMediaContainer() {
            return this.binding.messageContent.quoteMediaContainer;
        }

        @Override
        protected View quoteMediaPipe() {
            return this.binding.messageContent.quoteMediaPipe;
        }

        @Override
        protected ImageView quoteMediaIcon() {
            return this.binding.messageContent.quoteMediaIcon;
        }

        @Override
        protected TextView quoteMediaLabel() {
            return this.binding.messageContent.quoteMediaLabel;
        }

        @Override
        protected MaterialButton quoteMediaButton() {
            return this.binding.messageContent.quoteMediaButton;
        }

        @Override
        protected ViewGroup quoteAudioPlayer() {
            return this.binding.messageContent.quoteAudioPlayer;
        }

        protected TextView encryption() {
            return this.binding.messageEncryption;
        }

        @Override
        protected ImageView contactPicture() {
            return this.binding.messagePhoto;
        }

        @Override
        protected ChipGroup reactions() {
            return this.binding.reactions;
        }

        @Override
        protected TextView senderName() {
            return this.binding.messageContent.senderName;
        }

        @Override
        protected MaterialButton quickReaction() {
            return this.binding.quickReaction;
        }

        @Override
        protected View urlPreviewCard() {
            return this.binding.messageContent.urlPreviewCard;
        }
    }

    private static class EndBubbleMessageItemViewHolder extends BubbleMessageItemViewHolder {

        private final ItemMessageEndBinding binding;

        private EndBubbleMessageItemViewHolder(@NonNull ItemMessageEndBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        @Override
        public ConstraintLayout root() {
            return (ConstraintLayout) this.binding.getRoot();
        }

        @Override
        protected ImageView indicatorEdit() {
            return this.binding.editIndicator;
        }

        @Override
        protected android.view.ViewGroup audioPlayer() {
            return this.binding.messageContent.audioPlayer;
        }

        @Override
        protected LinearLayout messageBox() {
            return this.binding.messageBox;
        }

        @Override
        protected MaterialButton downloadButton() {
            return this.binding.messageContent.downloadButton;
        }

        @Override
        protected ImageView image() {
            return this.binding.messageContent.messageImage;
        }

        @Override
        protected ImageView indicatorSecurity() {
            return this.binding.securityIndicator;
        }

        @Override
        protected ImageView indicatorReceived() {
            return this.binding.indicatorReceived;
        }

        @Override
        protected TextView time() {
            return this.binding.messageTime;
        }

        @Override
        protected TextView messageBody() {
            return this.binding.messageContent.messageBody;
        }

        @Override
        protected ImageView quoteMediaPreview() {
            return this.binding.messageContent.quoteMediaPreview;
        }

        @Override
        protected ImageView quoteMediaPlayOverlay() {
            return this.binding.messageContent.quoteMediaPlayOverlay;
        }

        @Override
        protected View quoteMediaContainer() {
            return this.binding.messageContent.quoteMediaContainer;
        }

        @Override
        protected View quoteMediaPipe() {
            return this.binding.messageContent.quoteMediaPipe;
        }

        @Override
        protected ImageView quoteMediaIcon() {
            return this.binding.messageContent.quoteMediaIcon;
        }

        @Override
        protected TextView quoteMediaLabel() {
            return this.binding.messageContent.quoteMediaLabel;
        }

        @Override
        protected MaterialButton quoteMediaButton() {
            return this.binding.messageContent.quoteMediaButton;
        }

        @Override
        protected ViewGroup quoteAudioPlayer() {
            return this.binding.messageContent.quoteAudioPlayer;
        }

        @Override
        protected ImageView contactPicture() {
            return this.binding.messagePhoto;
        }

        @Override
        protected TextView senderName() {
            return this.binding.messageContent.senderName;
        }

        @Override
        protected ChipGroup reactions() {
            return this.binding.reactions;
        }

        @Override
        protected MaterialButton quickReaction() {
            return this.binding.quickReaction;
        }

        @Override
        protected View urlPreviewCard() {
            return this.binding.messageContent.urlPreviewCard;
        }
    }

    private static class DateSeperatorMessageItemViewHolder extends MessageItemViewHolder {

        private final ItemMessageDateBubbleBinding binding;

        private DateSeperatorMessageItemViewHolder(@NonNull ItemMessageDateBubbleBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }

    private static class RtpSessionMessageItemViewHolder extends MessageItemViewHolder {

        private final ItemMessageRtpSessionBinding binding;

        private RtpSessionMessageItemViewHolder(@NonNull ItemMessageRtpSessionBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }

    private static class StatusMessageItemViewHolder extends MessageItemViewHolder {

        private final ItemMessageStatusBinding binding;

        private StatusMessageItemViewHolder(@NonNull ItemMessageStatusBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
