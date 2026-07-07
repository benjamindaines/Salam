package eu.siacs.conversations.entities;

import android.content.ContentValues;
import android.database.Cursor;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.common.base.Strings;
import com.google.common.collect.Collections2;
import com.google.common.collect.ComparisonChain;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.crypto.OmemoSetting;
import eu.siacs.conversations.crypto.PgpDecryptionService;
import eu.siacs.conversations.persistance.DatabaseBackend;
import eu.siacs.conversations.services.AvatarService;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.utils.JidHelper;
import eu.siacs.conversations.utils.MessageUtils;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.mam.MamReference;
import eu.siacs.conversations.xmpp.manager.BookmarkManager;
import eu.siacs.conversations.xmpp.manager.MultiUserChatManager;
import im.conversations.android.model.Bookmark;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.ListIterator;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class Conversation extends AbstractEntity
        implements Blockable, Comparable<Conversation>, Conversational, AvatarService.Avatar {
    public static final String TABLENAME = "conversations";

    public static final int STATUS_AVAILABLE = 0;
    public static final int STATUS_ARCHIVED = 1;

    public static final String NAME = "name";
    public static final String ACCOUNT = "accountUuid";
    public static final String CONTACT = "contactUuid";
    public static final String CONTACTJID = "contactJid";
    public static final String STATUS = "status";
    public static final String CREATED = "created";
    public static final String MODE = "mode";
    public static final String ATTRIBUTES = "attributes";

    public static final String ATTRIBUTE_MUTED_TILL = "muted_till";
    public static final String ATTRIBUTE_ALWAYS_NOTIFY = "always_notify";
    public static final String ATTRIBUTE_LAST_CLEAR_HISTORY = "last_clear_history";
    public static final String ATTRIBUTE_FORMERLY_PRIVATE_NON_ANONYMOUS =
            "formerly_private_non_anonymous";
    public static final String ATTRIBUTE_PINNED_ON_TOP = "pinned_on_top";
    // Ephemeral (disappearing) messages: lifetime in seconds, 0 = off (1:1 only).
    public static final String ATTRIBUTE_EPHEMERAL_TIMER = "ephemeral_timer";
    static final String ATTRIBUTE_MUC_PASSWORD = "muc_password";
    static final String ATTRIBUTE_CAPS2_HASH = "muc_caps2_hash";
    private static final String ATTRIBUTE_NEXT_MESSAGE = "next_message";
    private static final String ATTRIBUTE_NEXT_MESSAGE_TIMESTAMP = "next_message_timestamp";
    private static final String ATTRIBUTE_CRYPTO_TARGETS = "crypto_targets";
    private static final String ATTRIBUTE_NEXT_ENCRYPTION = "next_encryption";
    private static final String ATTRIBUTE_CORRECTING_MESSAGE = "correcting_message";
    protected final ArrayList<Message> messages = new ArrayList<>();
    public AtomicBoolean messagesLoaded = new AtomicBoolean(true);
    // False only after a search-jump truncates the in-memory list to a window
    // that doesn't extend to the latest message; flips back to true once a
    // scroll-down load returns fewer than PAGE_SIZE rows or after a rejoin.
    public AtomicBoolean messagesLoadedNewer = new AtomicBoolean(true);
    public AtomicBoolean loadingNewerMessages = new AtomicBoolean(false);

    public List<Message> getMessages() {
        synchronized (this.messages) {
            return new ArrayList<>(this.messages);
        }
    }
    protected Account account = null;
    private String draftMessage;
    private final String name;
    private final String contactUuid;
    private final String accountUuid;
    private Jid contactJid;
    private int status;
    private final long created;
    private int mode;
    private final JSONObject attributes;
    private Jid nextCounterpart;
    private boolean messagesLeftOnServer = true;
    private String mFirstMamReference = null;
    private String displayState = null;

    public Conversation(
            final String name, final Account account, final Jid contactJid, final int mode) {
        this(
                java.util.UUID.randomUUID().toString(),
                name,
                null,
                account.getUuid(),
                contactJid,
                System.currentTimeMillis(),
                STATUS_AVAILABLE,
                mode,
                "");
        this.account = account;
    }

    public Conversation(
            final String uuid,
            final String name,
            final String contactUuid,
            final String accountUuid,
            final Jid contactJid,
            final long created,
            final int status,
            final int mode,
            final String attributes) {
        this.uuid = uuid;
        this.name = name;
        this.contactUuid = contactUuid;
        this.accountUuid = accountUuid;
        this.contactJid = contactJid;
        this.created = created;
        this.status = status;
        this.mode = mode;
        this.attributes = parseAttributes(attributes);
    }

    private static JSONObject parseAttributes(final String attributes) {
        if (Strings.isNullOrEmpty(attributes)) {
            return new JSONObject();
        } else {
            try {
                return new JSONObject(attributes);
            } catch (final JSONException e) {
                return new JSONObject();
            }
        }
    }

    public static Conversation fromCursor(final Cursor cursor) {
        return new Conversation(
                cursor.getString(cursor.getColumnIndexOrThrow(UUID)),
                cursor.getString(cursor.getColumnIndexOrThrow(NAME)),
                cursor.getString(cursor.getColumnIndexOrThrow(CONTACT)),
                cursor.getString(cursor.getColumnIndexOrThrow(ACCOUNT)),
                Jid.ofOrInvalid(cursor.getString(cursor.getColumnIndexOrThrow(CONTACTJID))),
                cursor.getLong(cursor.getColumnIndexOrThrow(CREATED)),
                cursor.getInt(cursor.getColumnIndexOrThrow(STATUS)),
                cursor.getInt(cursor.getColumnIndexOrThrow(MODE)),
                cursor.getString(cursor.getColumnIndexOrThrow(ATTRIBUTES)));
    }

    public static Message getLatestMarkableMessage(
            final List<Message> messages, boolean isPrivateAndNonAnonymousMuc) {
        for (int i = messages.size() - 1; i >= 0; --i) {
            final Message message = messages.get(i);
            if (message.getStatus() <= Message.STATUS_RECEIVED
                    && (message.markable || isPrivateAndNonAnonymousMuc)
                    && !message.isPrivateMessage()) {
                return message;
            }
        }
        return null;
    }

    private static boolean suitableForOmemoByDefault(final Conversation conversation) {
        if (conversation.getAddress().asBareJid().equals(Config.BUG_REPORTS)) {
            return false;
        }
        if (conversation.getContact().isOwnServer()) {
            return false;
        }
        return conversation.isSingleOrPrivateAndNonAnonymous()
                || conversation.getBooleanAttribute(
                        ATTRIBUTE_FORMERLY_PRIVATE_NON_ANONYMOUS, false);
    }

    public boolean hasMessagesLeftOnServer() {
        return messagesLeftOnServer;
    }

    public void setHasMessagesLeftOnServer(boolean value) {
        this.messagesLeftOnServer = value;
    }

    public Message getFirstUnreadMessage() {
        Message first = null;
        synchronized (this.messages) {
            for (int i = messages.size() - 1; i >= 0; --i) {
                if (messages.get(i).isRead()) {
                    return first;
                } else {
                    first = messages.get(i);
                }
            }
        }
        return first;
    }

    public String findMostRecentRemoteDisplayableId() {
        final boolean multi = mode == Conversation.MODE_MULTI;
        synchronized (this.messages) {
            for (final Message message : Lists.reverse(this.messages)) {
                if (message.getStatus() == Message.STATUS_RECEIVED) {
                    final String serverMsgId = message.getServerMsgId();
                    if (serverMsgId != null && multi) {
                        return serverMsgId;
                    }
                    return message.getRemoteMsgId();
                }
            }
        }
        return null;
    }

    public int countFailedDeliveries() {
        int count = 0;
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (message.getStatus() == Message.STATUS_SEND_FAILED) {
                    ++count;
                }
            }
        }
        return count;
    }

    public Message getLastEditableMessage() {
        synchronized (this.messages) {
            for (final Message message : Lists.reverse(this.messages)) {
                if (message.isEditable()) {
                    if (message.isGeoUri() || message.getType() != Message.TYPE_TEXT) {
                        return null;
                    }
                    return message;
                }
            }
        }
        return null;
    }

    public Message findUnsentMessageWithUuid(String uuid) {
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                final int s = message.getStatus();
                if ((s == Message.STATUS_UNSEND || s == Message.STATUS_WAITING)
                        && message.getUuid().equals(uuid)) {
                    return message;
                }
            }
        }
        return null;
    }

    public void findWaitingMessages(OnMessageFound onMessageFound) {
        final ArrayList<Message> results = new ArrayList<>();
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (message.getStatus() == Message.STATUS_WAITING) {
                    results.add(message);
                }
            }
        }
        for (Message result : results) {
            onMessageFound.onMessageFound(result);
        }
    }

    public void findUnreadMessagesAndCalls(OnMessageFound onMessageFound) {
        final ArrayList<Message> results = new ArrayList<>();
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (message.isRead()) {
                    continue;
                }
                results.add(message);
            }
        }
        for (final Message result : results) {
            onMessageFound.onMessageFound(result);
        }
    }

    public Message findMessageWithFileAndUuid(final String uuid) {
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                final Transferable transferable = message.getTransferable();
                final boolean unInitiatedButKnownSize =
                        MessageUtils.unInitiatedButKnownSize(message);
                if (message.getUuid().equals(uuid)
                        && message.getEncryption() != Message.ENCRYPTION_PGP
                        && (message.isFileOrImage()
                                || message.treatAsDownloadable()
                                || unInitiatedButKnownSize
                                || (transferable != null
                                        && transferable.getStatus()
                                                != Transferable.STATUS_UPLOADING))) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findMessageWithUuid(final String uuid) {
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (message.getUuid().equals(uuid)) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findMessageByBody(final String body) {
        if (body == null) return null;
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                final String messageBody = message.getBody();
                if (messageBody == null) continue;
                if (body.equals(messageBody)) return message;
                // File messages may carry a "|size|width|height" suffix that
                // reply fallbacks strip — match if either side has the suffix.
                if (messageBody.startsWith(body + "|")) return message;
                if (body.startsWith(messageBody + "|")) return message;
            }
        }
        return null;
    }

    /**
     * Resolve the message a quote/reply points at, tolerating whitespace
     * differences. A reply's {@code >} fallback strips trailing whitespace
     * from each quoted line, so the reconstructed quote text never matches a
     * stored original that happened to carry a trailing space (extremely
     * common) by exact equality. Tries exact first (cheap), then compares with
     * per-line trailing whitespace normalised away.
     */
    public Message findMessageByQuotedText(final String quoted) {
        return findMessageByQuotedText(quoted, null);
    }

    /**
     * @param excludeUuid the uuid of the message that CONTAINS the quote — never
     *     resolve a quote to itself (a reply whose own body equals the quoted
     *     text, e.g. short/duplicate text, would otherwise match in place).
     */
    public Message findMessageByQuotedText(final String quoted, final String excludeUuid) {
        if (quoted == null) return null;
        final Message exact = findMessageByBody(quoted);
        if (exact != null && (excludeUuid == null || !excludeUuid.equals(exact.getUuid()))) {
            return exact;
        }
        final String normalizedQuoted = normalizeQuoteWhitespace(quoted);
        if (normalizedQuoted == null || normalizedQuoted.isEmpty()) return null;
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (excludeUuid != null && excludeUuid.equals(message.getUuid())) continue;
                final String messageBody = message.getBody();
                if (messageBody == null) continue;
                if (normalizedQuoted.equals(normalizeQuoteWhitespace(messageBody))) {
                    return message;
                }
            }
        }
        // Reply-part fallback. When the quoted/original message is ITSELF a
        // reply, a 3+ deep quote chain drops the oldest nested level as it's
        // composed, so the reconstructed quote (e.g. "> 2\n3") no longer equals
        // the direct parent's stored body ("> > 1\n> 2\n3"). Compare just the
        // direct reply text (body with its leading quote lines removed) on both
        // sides, newest-first, so the jump still lands on the direct parent.
        final String quotedReply = normalizeQuoteWhitespace(stripLeadingQuoteLines(quoted));
        if (quotedReply != null && !quotedReply.isEmpty()) {
            synchronized (this.messages) {
                for (int i = this.messages.size() - 1; i >= 0; i--) {
                    final Message message = this.messages.get(i);
                    if (excludeUuid != null && excludeUuid.equals(message.getUuid())) continue;
                    final String messageBody = message.getBody();
                    if (messageBody == null) continue;
                    final String reply = normalizeQuoteWhitespace(stripLeadingQuoteLines(messageBody));
                    if (reply != null && !reply.isEmpty() && quotedReply.equals(reply)) {
                        return message;
                    }
                }
            }
        }
        return null;
    }

    /** Remove the leading run of quote lines ({@code >}/{@code »}) and return
     *  the remaining "reply" portion of a body. Used to match a quote against
     *  the direct parent even when deeper nested quote levels differ. */
    public static String stripLeadingQuoteLines(final String s) {
        if (s == null) return null;
        final String[] lines = s.split("\n", -1);
        int i = 0;
        while (i < lines.length
                && (lines[i].startsWith(">") || lines[i].startsWith("»"))) {
            i++;
        }
        final StringBuilder sb = new StringBuilder();
        for (int j = i; j < lines.length; j++) {
            if (j > i) sb.append('\n');
            sb.append(lines[j]);
        }
        return sb.toString();
    }

    /** Strip trailing whitespace from each line and drop trailing blank lines,
     *  so a quote fallback (which rstrips per line) compares equal to a stored
     *  body that retained trailing spaces. */
    public static String normalizeQuoteWhitespace(final String s) {
        if (s == null) return null;
        final String[] lines = s.split("\n", -1);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            final String line = lines[i];
            int end = line.length();
            while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) end--;
            if (i > 0) sb.append('\n');
            sb.append(line, 0, end);
        }
        int len = sb.length();
        while (len > 0 && sb.charAt(len - 1) == '\n') len--;
        sb.setLength(len);
        return sb.toString();
    }

    public Set<Message> findMessagesWithOccupantIdOrRealJid(
            final Jid realJid, final String occupantId) {
        synchronized (this.messages) {
            return ImmutableSet.copyOf(
                    Collections2.filter(
                            this.messages,
                            m -> {
                                if (m.serverMsgId == null) {
                                    return false;
                                }
                                final var tcp = m.getTrueCounterpart();
                                return (realJid != null
                                                && tcp != null
                                                && realJid.equals(tcp.asBareJid()))
                                        || (occupantId != null
                                                && occupantId.equals(m.getOccupantId()));
                            }));
        }
    }

    public boolean markAsDeleted(final List<String> uuids) {
        boolean deleted = false;
        final PgpDecryptionService pgpDecryptionService = account.getPgpDecryptionService();
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (uuids.contains(message.getUuid())) {
                    message.setDeleted(true);
                    deleted = true;
                    if (message.getEncryption() == Message.ENCRYPTION_PGP
                            && pgpDecryptionService != null) {
                        pgpDecryptionService.discard(message);
                    }
                }
            }
        }
        return deleted;
    }

    public boolean markAsChanged(final List<DatabaseBackend.FilePathInfo> files) {
        boolean changed = false;
        final PgpDecryptionService pgpDecryptionService = account.getPgpDecryptionService();
        synchronized (this.messages) {
            for (Message message : this.messages) {
                for (final DatabaseBackend.FilePathInfo file : files)
                    if (file.uuid.toString().equals(message.getUuid())) {
                        message.setDeleted(file.deleted);
                        changed = true;
                        if (file.deleted
                                && message.getEncryption() == Message.ENCRYPTION_PGP
                                && pgpDecryptionService != null) {
                            pgpDecryptionService.discard(message);
                        }
                    }
            }
        }
        return changed;
    }

    public void clearMessages() {
        synchronized (this.messages) {
            this.messages.clear();
        }
    }

    public void trim() {
        synchronized (this.messages) {
            final int size = messages.size();
            final int maxsize = Config.PAGE_SIZE * Config.MAX_NUM_PAGES;
            if (size > maxsize) {
                List<Message> discards = this.messages.subList(0, size - maxsize);
                final PgpDecryptionService pgpDecryptionService = account.getPgpDecryptionService();
                if (pgpDecryptionService != null) {
                    pgpDecryptionService.discard(discards);
                }
                discards.clear();
                untieMessages();
            }
        }
    }

    public void findUnsentTextMessages(OnMessageFound onMessageFound) {
        final ArrayList<Message> results = new ArrayList<>();
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if ((message.getType() == Message.TYPE_TEXT || message.hasFileOnRemoteHost())
                        && message.getStatus() == Message.STATUS_UNSEND) {
                    results.add(message);
                }
            }
        }
        for (Message result : results) {
            onMessageFound.onMessageFound(result);
        }
    }

    public Message findSentMessageWithUuidOrRemoteId(String id) {
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (id.equals(message.getUuid())
                        || (message.getStatus() >= Message.STATUS_SEND
                                && (id.equals(message.getRemoteMsgId())
                                        || Edit.wasPreviouslyEditedRemoteMsgId(
                                                message.edits, id)))) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findMessageWithUuidOrRemoteId(final String id) {
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (id.equals(message.getUuid()) || id.equals(message.getRemoteMsgId())) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findMessageWithRemoteIdAndCounterpart(
            String id, Jid counterpart, boolean received, boolean carbon) {
        synchronized (this.messages) {
            for (int i = this.messages.size() - 1; i >= 0; --i) {
                final Message message = messages.get(i);
                final Jid mcp = message.getCounterpart();
                if (mcp == null) {
                    continue;
                }
                if (mcp.equals(counterpart)
                        && ((message.getStatus() == Message.STATUS_RECEIVED) == received)
                        && (carbon == message.isCarbon() || received)) {
                    if (id.equals(message.getRemoteMsgId())
                            && !message.isFileOrImage()
                            && !message.treatAsDownloadable()) {
                        return message;
                    } else {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    public Message findSentMessageWithUuid(String id) {
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (id.equals(message.getUuid())) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findMessageWithRemoteId(String id, Jid counterpart) {
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (counterpart.equals(message.getCounterpart())
                        && (id.equals(message.getRemoteMsgId()) || id.equals(message.getUuid()))) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findReceivedWithRemoteId(final String id) {
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (message.getStatus() == Message.STATUS_RECEIVED
                        && id.equals(message.getRemoteMsgId())) {
                    return message;
                }
            }
        }
        return null;
    }

    public Message findMessageWithServerMsgId(String id) {
        if (id == null) {
            return null;
        }
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (id.equals(message.getServerMsgId())
                        || Edit.wasPreviouslyEditedServerMsgId(message.edits, id)) {
                    return message;
                }
            }
        }
        return null;
    }

    public boolean hasMessageWithCounterpart(Jid counterpart) {
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (counterpart.equals(message.getCounterpart())) {
                    return true;
                }
            }
        }
        return false;
    }

    public void populateWithMessages(final List<Message> messages) {
        synchronized (this.messages) {
            messages.clear();
            messages.addAll(this.messages);
        }
    }

    @Override
    public boolean isBlocked() {
        return getContact().isBlocked();
    }

    @Override
    public boolean isDomainBlocked() {
        return getContact().isDomainBlocked();
    }

    @Override
    @NonNull
    public Jid getBlockedAddress() {
        return getContact().getBlockedAddress();
    }

    public int countMessages() {
        synchronized (this.messages) {
            return this.messages.size();
        }
    }

    public String getFirstMamReference() {
        return this.mFirstMamReference;
    }

    public void setFirstMamReference(String reference) {
        this.mFirstMamReference = reference;
    }

    public void setLastClearHistory(long time, String reference) {
        if (reference != null) {
            setAttribute(ATTRIBUTE_LAST_CLEAR_HISTORY, time + ":" + reference);
        } else {
            setAttribute(ATTRIBUTE_LAST_CLEAR_HISTORY, time);
        }
    }

    public MamReference getLastClearHistory() {
        return MamReference.fromAttribute(getAttribute(ATTRIBUTE_LAST_CLEAR_HISTORY));
    }

    public ImmutableSet<Jid> getAcceptedCryptoTargets() {
        if (mode == MODE_SINGLE) {
            return ImmutableSet.of(getAddress().asBareJid());
        } else {
            return getJidListAttribute(ATTRIBUTE_CRYPTO_TARGETS);
        }
    }

    public void setAcceptedCryptoTargets(final Collection<Jid> acceptedTargets) {
        setAttribute(ATTRIBUTE_CRYPTO_TARGETS, acceptedTargets);
    }

    public boolean setCorrectingMessage(Message correctingMessage) {
        setAttribute(
                ATTRIBUTE_CORRECTING_MESSAGE,
                correctingMessage == null ? null : correctingMessage.getUuid());
        return correctingMessage == null && draftMessage != null;
    }

    public Message getCorrectingMessage() {
        final String uuid = getAttribute(ATTRIBUTE_CORRECTING_MESSAGE);
        return uuid == null ? null : findSentMessageWithUuid(uuid);
    }

    public boolean withSelf() {
        return getContact().isSelf();
    }

    @Override
    public int compareTo(@NonNull Conversation another) {
        return ComparisonChain.start()
                .compareFalseFirst(
                        another.getBooleanAttribute(ATTRIBUTE_PINNED_ON_TOP, false),
                        getBooleanAttribute(ATTRIBUTE_PINNED_ON_TOP, false))
                .compare(another.getSortableTime(), getSortableTime())
                .result();
    }

    private long getSortableTime() {
        Draft draft = getDraft();
        long messageTime = getLatestMessage().getTimeSent();
        if (draft == null) {
            return messageTime;
        } else {
            return Math.max(messageTime, draft.getTimestamp());
        }
    }

    public String getDraftMessage() {
        return draftMessage;
    }

    public void setDraftMessage(String draftMessage) {
        this.draftMessage = draftMessage;
    }

    // Transient (in-memory only) flag: a voice note is being recorded / is
    // paused for this conversation. Shown as "Draft: Voice note" in the list and
    // cleared when the note is sent or discarded. Not persisted — a fresh process
    // has no in-progress recording.
    private boolean voiceNoteDraft = false;

    public boolean hasVoiceNoteDraft() {
        return voiceNoteDraft;
    }

    public void setVoiceNoteDraft(final boolean voiceNoteDraft) {
        this.voiceNoteDraft = voiceNoteDraft;
    }

    public boolean isRead() {
        synchronized (this.messages) {
            for (final Message message : Lists.reverse(this.messages)) {
                if (message.isRead() && message.getType() == Message.TYPE_RTP_SESSION) {
                    continue;
                }
                return message.isRead();
            }
            return true;
        }
    }

    public List<Message> markRead(final String upToUuid) {
        final ImmutableList.Builder<Message> unread = new ImmutableList.Builder<>();
        synchronized (this.messages) {
            for (final Message message : this.messages) {
                if (!message.isRead()) {
                    message.markRead();
                    unread.add(message);
                }
                if (message.getUuid().equals(upToUuid)) {
                    return unread.build();
                }
            }
        }
        return unread.build();
    }

    public Message getLatestMessage() {
        synchronized (this.messages) {
            if (this.messages.isEmpty()) {
                Message message = new Message(this, "", Message.ENCRYPTION_NONE);
                message.setType(Message.TYPE_STATUS);
                message.setTime(Math.max(getCreated(), getLastClearHistory().getTimestamp()));
                return message;
            } else {
                return this.messages.get(this.messages.size() - 1);
            }
        }
    }

    public Message getLatestVisibleMessage(final long floor, final boolean hideNotForThisDevice) {
        return getLatestVisibleMessage(floor, hideNotForThisDevice, false);
    }

    public Message getLatestVisibleMessage(
            final long floor, final boolean hideNotForThisDevice, final boolean hideDeleted) {
        if (!hideDeleted
                && ((floor <= 0 && !hideNotForThisDevice) || !isSingleOrPrivateAndNonAnonymous())) {
            return getLatestMessage();
        }
        synchronized (this.messages) {
            final boolean applyFloor =
                    (floor > 0 || hideNotForThisDevice) && isSingleOrPrivateAndNonAnonymous();
            for (int i = this.messages.size() - 1; i >= 0; --i) {
                final Message m = this.messages.get(i);
                if (m.getType() == Message.TYPE_STATUS) return m;
                if (applyFloor && Message.isHiddenByHistoryFloor(m, floor, hideNotForThisDevice)) {
                    continue;
                }
                // True retractions only — "File deleted" (file/image whose
                // local copy is gone) is not a retraction and stays visible.
                if (hideDeleted && m.isDeleted() && !m.isFileOrImage()) continue;
                // An ephemeral message past its timer is gone — never preview it.
                if (m.isExpired()) continue;
                return m;
            }
            final Message placeholder = new Message(this, "", Message.ENCRYPTION_NONE);
            placeholder.setType(Message.TYPE_STATUS);
            placeholder.setTime(Math.max(floor, getCreated()));
            return placeholder;
        }
    }

    /**
     * Timestamp of the oldest stored non-status message, used as the anchor for
     * MAM "load more" requests. Operates on the underlying message store so that
     * UI-side filters (e.g. hiding messages not encrypted for this device)
     * cannot stall paging by hiding the leading edge.
     */
    public long getOldestStoredTimestamp() {
        synchronized (this.messages) {
            for (final Message m : this.messages) {
                if (m.getType() != Message.TYPE_STATUS) {
                    return m.getTimeSent();
                }
            }
            return this.messages.isEmpty() ? 0L : this.messages.get(0).getTimeSent();
        }
    }

    public long getNewestStoredTimestamp() {
        synchronized (this.messages) {
            for (int i = this.messages.size() - 1; i >= 0; i--) {
                final Message m = this.messages.get(i);
                if (m.getType() != Message.TYPE_STATUS) {
                    return m.getTimeSent();
                }
            }
            return this.messages.isEmpty() ? 0L : this.messages.get(this.messages.size() - 1).getTimeSent();
        }
    }

    public Instant getLastReceived() {
        synchronized (this.messages) {
            return Iterables.tryFind(
                            Lists.reverse(this.messages),
                            m -> m.getStatus() == Message.STATUS_RECEIVED)
                    .transform(m -> Instant.ofEpochMilli(m.timeSent))
                    .or(Instant.MIN);
        }
    }

    public @NonNull CharSequence getName() {
        if (getMode() == MODE_MULTI) {
            return getName(getMucOptions(), getBookmark());
        } else if ((QuickConversationsService.isConversations()
                        || !Config.QUICKSY_DOMAIN.equals(contactJid.getDomain()))
                && isWithStranger()) {
            return contactJid;
        } else {
            return this.getContact().getDisplayName();
        }
    }

    public static String getName(final MucOptions mucOptions, @Nullable final Bookmark bookmark) {
        final String roomName = mucOptions.getName();
        final String bookmarkName = bookmark != null ? bookmark.getName() : null;
        if (Bookmark.printableValue(roomName)) {
            return roomName;
        } else if (Bookmark.printableValue(bookmarkName)) {
            return bookmarkName;
        } else {
            if (mucOptions.isPrivateAndNonAnonymous()) {
                final var users = mucOptions.getUsersPreviewWithFallback();
                if (!users.isEmpty()) {
                    return UIHelper.concatNames(users, true);
                }
            }
            final var address = mucOptions.getConversation().getAddress();
            if (address.isDomainJid()) {
                return address.toString();
            } else {
                return address.getLocal();
            }
        }
    }

    public String getAccountUuid() {
        return this.accountUuid;
    }

    public Account getAccount() {
        return this.account;
    }

    public void setAccount(final Account account) {
        this.account = account;
    }

    public Contact getContact() {
        return this.account.getRoster().getContact(this.contactJid);
    }

    @Override
    public Jid getAddress() {
        return this.contactJid;
    }

    public int getStatus() {
        return this.status;
    }

    public void setStatus(int status) {
        this.status = status;
    }

    public long getCreated() {
        return this.created;
    }

    public ContentValues getContentValues() {
        ContentValues values = new ContentValues();
        values.put(UUID, uuid);
        values.put(NAME, name);
        values.put(CONTACT, contactUuid);
        values.put(ACCOUNT, accountUuid);
        values.put(CONTACTJID, contactJid.toString());
        values.put(CREATED, created);
        values.put(STATUS, status);
        values.put(MODE, mode);
        synchronized (this.attributes) {
            values.put(ATTRIBUTES, attributes.toString());
        }
        return values;
    }

    public int getMode() {
        return this.mode;
    }

    public void setMode(int mode) {
        this.mode = mode;
    }

    /** short for is Private and Non-anonymous */
    public boolean isSingleOrPrivateAndNonAnonymous() {
        return mode == MODE_SINGLE || isPrivateAndNonAnonymous();
    }

    public boolean isPrivateAndNonAnonymous() {
        return getMucOptions().isPrivateAndNonAnonymous();
    }

    public synchronized MucOptions getMucOptions() {
        return getAccount()
                .getXmppConnection()
                .getManager(MultiUserChatManager.class)
                .getOrCreateState(this);
    }

    // Unread-style badge for pending voice requests: true once the moderator has
    // opened the chat, false again when a fresh request arrives while it's closed.
    private transient boolean voiceRequestsSeen = true;

    public void setVoiceRequestsSeen(final boolean seen) {
        this.voiceRequestsSeen = seen;
    }

    /** Count of pending voice requests the moderator hasn't seen yet (0 once the
     *  chat has been opened) — shown as a list badge, like an unread count. */
    public int getUnseenVoiceRequestCount() {
        if (this.voiceRequestsSeen || this.mode != MODE_MULTI) {
            return 0;
        }
        final MucOptions muc = getMucOptions();
        return muc == null ? 0 : muc.getVoiceRequests().size();
    }

    public void setContactJid(final Jid jid) {
        this.contactJid = jid;
    }

    public Jid getNextCounterpart() {
        return this.nextCounterpart;
    }

    public void setNextCounterpart(Jid jid) {
        this.nextCounterpart = jid;
    }

    public int getNextEncryption() {
        if (OmemoSetting.isAlways()) {
            return suitableForOmemoByDefault(this)
                    ? Message.ENCRYPTION_AXOLOTL
                    : Message.ENCRYPTION_NONE;
        }
        final int defaultEncryption;
        if (suitableForOmemoByDefault(this)) {
            defaultEncryption = OmemoSetting.getEncryption();
        } else {
            defaultEncryption = Message.ENCRYPTION_NONE;
        }
        int encryption = this.getIntAttribute(ATTRIBUTE_NEXT_ENCRYPTION, defaultEncryption);
        if (encryption == Message.ENCRYPTION_OTR || encryption < 0) {
            return defaultEncryption;
        } else {
            return encryption;
        }
    }

    public boolean setNextEncryption(int encryption) {
        return this.setAttribute(ATTRIBUTE_NEXT_ENCRYPTION, encryption);
    }

    public String getNextMessage() {
        final String nextMessage = getAttribute(ATTRIBUTE_NEXT_MESSAGE);
        return nextMessage == null ? "" : nextMessage;
    }

    public @Nullable Draft getDraft() {
        long timestamp = getLongAttribute(ATTRIBUTE_NEXT_MESSAGE_TIMESTAMP, 0);
        if (timestamp > getLatestMessage().getTimeSent()) {
            String message = getAttribute(ATTRIBUTE_NEXT_MESSAGE);
            if (!TextUtils.isEmpty(message) && timestamp != 0) {
                return new Draft(message, timestamp);
            }
        }
        return null;
    }

    public boolean setNextMessage(final String input) {
        final String message = input == null || input.trim().isEmpty() ? null : input;
        boolean changed = !getNextMessage().equals(message);
        this.setAttribute(ATTRIBUTE_NEXT_MESSAGE, message);
        if (changed) {
            this.setAttribute(
                    ATTRIBUTE_NEXT_MESSAGE_TIMESTAMP,
                    message == null ? 0 : System.currentTimeMillis());
        }
        return changed;
    }

    public Bookmark getBookmark() {
        return this.account
                .getXmppConnection()
                .getManager(BookmarkManager.class)
                .getBookmark(this.contactJid);
    }

    public Message findDuplicateMessage(Message message) {
        synchronized (this.messages) {
            for (int i = this.messages.size() - 1; i >= 0; --i) {
                if (this.messages.get(i).similar(message)) {
                    return this.messages.get(i);
                }
            }
        }
        return null;
    }

    public boolean hasDuplicateMessage(Message message) {
        return findDuplicateMessage(message) != null;
    }

    public Message findSentMessageWithBody(String body) {
        synchronized (this.messages) {
            for (int i = this.messages.size() - 1; i >= 0; --i) {
                Message message = this.messages.get(i);
                if (message.getStatus() == Message.STATUS_UNSEND
                        || message.getStatus() == Message.STATUS_SEND) {
                    String otherBody;
                    if (message.hasFileOnRemoteHost()) {
                        otherBody = message.getFileParams().url;
                    } else {
                        otherBody = message.body;
                    }
                    if (otherBody != null && otherBody.equals(body)) {
                        return message;
                    }
                }
            }
            return null;
        }
    }

    public Message findRtpSession(final String sessionId, final int s) {
        synchronized (this.messages) {
            for (int i = this.messages.size() - 1; i >= 0; --i) {
                final Message message = this.messages.get(i);
                if ((message.getStatus() == s)
                        && (message.getType() == Message.TYPE_RTP_SESSION)
                        && sessionId.equals(message.getRemoteMsgId())) {
                    return message;
                }
            }
        }
        return null;
    }

    public boolean possibleDuplicate(final String serverMsgId, final String remoteMsgId) {
        if (serverMsgId == null || remoteMsgId == null) {
            return false;
        }
        synchronized (this.messages) {
            for (Message message : this.messages) {
                if (serverMsgId.equals(message.getServerMsgId())
                        || remoteMsgId.equals(message.getRemoteMsgId())) {
                    return true;
                }
            }
        }
        return false;
    }

    public MamReference getLastMessageTransmitted() {
        final MamReference lastClear = getLastClearHistory();
        MamReference lastReceived = new MamReference(0);
        synchronized (this.messages) {
            for (int i = this.messages.size() - 1; i >= 0; --i) {
                final Message message = this.messages.get(i);
                if (message.isPrivateMessage()) {
                    continue; // it's unsafe to use private messages as anchor. They could be coming
                    // from user archive
                }
                if (message.getStatus() == Message.STATUS_RECEIVED
                        || message.isCarbon()
                        || message.getServerMsgId() != null) {
                    lastReceived =
                            new MamReference(message.getTimeSent(), message.getServerMsgId());
                    break;
                }
            }
        }
        return MamReference.max(lastClear, lastReceived);
    }

    public void setMutedTill(long value) {
        this.setAttribute(ATTRIBUTE_MUTED_TILL, String.valueOf(value));
    }

    @Override
    public int getEphemeralTimer() {
        return this.getIntAttribute(ATTRIBUTE_EPHEMERAL_TIMER, 0);
    }

    /** Set the disappearing-messages lifetime (seconds; 0 = off). Returns true
     *  if the value changed. */
    public boolean setEphemeralTimer(int timer) {
        return this.setAttribute(ATTRIBUTE_EPHEMERAL_TIMER, String.valueOf(timer));
    }

    public boolean isMuted() {
        return System.currentTimeMillis() < this.getLongAttribute(ATTRIBUTE_MUTED_TILL, 0);
    }

    public boolean alwaysNotify() {
        return mode == MODE_SINGLE
                || getBooleanAttribute(
                        ATTRIBUTE_ALWAYS_NOTIFY,
                        Config.ALWAYS_NOTIFY_BY_DEFAULT || isPrivateAndNonAnonymous());
    }

    public boolean setAttribute(String key, boolean value) {
        return setAttribute(key, String.valueOf(value));
    }

    private boolean setAttribute(String key, long value) {
        return setAttribute(key, Long.toString(value));
    }

    private boolean setAttribute(String key, int value) {
        return setAttribute(key, String.valueOf(value));
    }

    public boolean setAttribute(String key, String value) {
        synchronized (this.attributes) {
            try {
                if (value == null) {
                    if (this.attributes.has(key)) {
                        this.attributes.remove(key);
                        return true;
                    } else {
                        return false;
                    }
                } else {
                    final String prev = this.attributes.optString(key, null);
                    this.attributes.put(key, value);
                    return !value.equals(prev);
                }
            } catch (JSONException e) {
                throw new AssertionError(e);
            }
        }
    }

    public boolean setAttribute(final String key, final Collection<Jid> addresses) {
        JSONArray array = new JSONArray();
        for (Jid jid : addresses) {
            array.put(jid.asBareJid().toString());
        }
        synchronized (this.attributes) {
            try {
                this.attributes.put(key, array);
                return true;
            } catch (JSONException e) {
                return false;
            }
        }
    }

    public String getAttribute(String key) {
        synchronized (this.attributes) {
            return this.attributes.optString(key, null);
        }
    }

    private ImmutableSet<Jid> getJidListAttribute(final String key) {
        final var builder = new ImmutableSet.Builder<Jid>();
        synchronized (this.attributes) {
            try {
                JSONArray array = this.attributes.getJSONArray(key);
                for (int i = 0; i < array.length(); ++i) {
                    try {
                        builder.add(Jid.of(array.getString(i)));
                    } catch (IllegalArgumentException e) {
                        // ignored
                    }
                }
            } catch (JSONException e) {
                // ignored
            }
        }
        return builder.build();
    }

    private int getIntAttribute(String key, int defaultValue) {
        String value = this.getAttribute(key);
        if (value == null) {
            return defaultValue;
        } else {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
    }

    public long getLongAttribute(String key, long defaultValue) {
        String value = this.getAttribute(key);
        if (value == null) {
            return defaultValue;
        } else {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
    }

    public boolean getBooleanAttribute(String key, boolean defaultValue) {
        String value = this.getAttribute(key);
        if (value == null) {
            return defaultValue;
        } else {
            return Boolean.parseBoolean(value);
        }
    }

    public void add(Message message) {
        synchronized (this.messages) {
            this.messages.add(message);
        }
    }

    public void prepend(int offset, Message message) {
        synchronized (this.messages) {
            this.messages.add(Math.min(offset, this.messages.size()), message);
        }
    }

    public void addAll(int index, List<Message> messages) {
        synchronized (this.messages) {
            this.messages.addAll(index, messages);
        }
        account.getPgpDecryptionService().decrypt(messages);
    }

    public void appendAll(List<Message> messages) {
        synchronized (this.messages) {
            this.messages.addAll(messages);
        }
        account.getPgpDecryptionService().decrypt(messages);
    }

    public void expireOldMessages(long timestamp) {
        synchronized (this.messages) {
            final long now = System.currentTimeMillis();
            for (ListIterator<Message> iterator = this.messages.listIterator();
                    iterator.hasNext(); ) {
                final Message message = iterator.next();
                if (message.getTimeSent() < timestamp) {
                    iterator.remove();
                } else if (message.getExpireAt() > 0 && message.getExpireAt() < now) {
                    // Ephemeral message past its timer → soft-delete in place:
                    // clear content/media and mark deleted (the tombstone is
                    // hidden/collapsed by the deleted-message rendering).
                    softDeleteEphemeral(message);
                }
            }
            untieMessages();
        }
    }

    /** Strip a disappeared ephemeral message's content, leaving a deleted
     *  tombstone — matches monocles_chat's soft-delete. */
    public static void softDeleteEphemeral(final Message message) {
        message.setBody("");
        message.setRelativeFilePath(null);
        message.setEncryption(Message.ENCRYPTION_NONE);
        message.setReactions(java.util.Collections.emptyList());
        message.setDeleted(true);
    }

    public void sort() {
        synchronized (this.messages) {
            Collections.sort(
                    this.messages,
                    (left, right) -> {
                        if (left.getTimeSent() < right.getTimeSent()) {
                            return -1;
                        } else if (left.getTimeSent() > right.getTimeSent()) {
                            return 1;
                        } else {
                            return 0;
                        }
                    });
            untieMessages();
        }
    }

    public boolean remove(final Message message) {
        // Hold the messages monitor like every sibling accessor (add/sort/expire/
        // trim). These were the ONLY two structural mutators/iterators that
        // bypassed it, so an off-thread reader (e.g. the companion's off-thread
        // serialization) racing moderation's directExecutor remove() could CME.
        synchronized (this.messages) {
            final var success = this.messages.remove(message);
            this.untieMessages();
            return success;
        }
    }

    private void untieMessages() {
        synchronized (this.messages) {
            for (Message message : this.messages) {
                message.untie();
            }
        }
    }

    public boolean hasUnreadMentionOrPrivate() {
        if (getMode() != MODE_MULTI) return !isRead();
        final String nick = getMucOptions().getActualNick();
        if (nick == null) return false;
        final java.util.regex.Pattern highlight =
                eu.siacs.conversations.services.NotificationService.generateNickHighlightPattern(nick);
        synchronized (this.messages) {
            for (final Message message : com.google.common.collect.Lists.reverse(this.messages)) {
                if (message.isRead()) break;
                if (message.getStatus() != Message.STATUS_RECEIVED) continue;
                if (message.isPrivateMessage()) return true;
                if (message.getBody() != null && highlight.matcher(message.getBody()).find()) return true;
            }
        }
        return false;
    }

    public int unreadCount() {
        return unreadCount(0L, false);
    }

    public int unreadCount(final long floor, final boolean hideNotForThisDevice) {
        synchronized (this.messages) {
            int count = 0;
            for (final Message message : Lists.reverse(this.messages)) {
                if (Message.isHiddenByHistoryFloor(message, floor, hideNotForThisDevice)) continue;
                if (message.isRead()) {
                    if (message.getType() == Message.TYPE_RTP_SESSION) {
                        continue;
                    }
                    return count;
                }
                ++count;
            }
            return count;
        }
    }

    public int receivedMessagesCount() {
        int count = 0;
        synchronized (this.messages) {
            for (Message message : messages) {
                if (message.getStatus() == Message.STATUS_RECEIVED) {
                    ++count;
                }
            }
        }
        return count;
    }

    public int sentMessagesCount() {
        int count = 0;
        synchronized (this.messages) {
            for (Message message : messages) {
                if (message.getStatus() != Message.STATUS_RECEIVED) {
                    ++count;
                }
            }
        }
        return count;
    }

    public boolean isWithStranger() {
        final Contact contact = getContact();
        return mode == MODE_SINGLE
                && !contact.isOwnServer()
                && !contact.showInContactList()
                && !contact.isSelf()
                && !(contact.getAddress().isDomainJid()
                        && JidHelper.isQuicksyDomain(contact.getAddress()))
                && sentMessagesCount() == 0;
    }

    public int getReceivedMessagesCountSinceUuid(String uuid) {
        if (uuid == null) {
            return 0;
        }
        int count = 0;
        synchronized (this.messages) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                final Message message = messages.get(i);
                if (uuid.equals(message.getUuid())) {
                    return count;
                }
                if (message.getStatus() <= Message.STATUS_RECEIVED) {
                    ++count;
                }
            }
        }
        return 0;
    }

    @Override
    public int getAvatarBackgroundColor() {
        return UIHelper.getColorForName(getName().toString());
    }

    @Override
    public CharSequence getDisplayName() {
        return getName();
    }

    /**
     * Share AvatarWorkerTask's on-disk cache file with the underlying
     * Contact (1:1) or MUC, so chat-list, open-chat toolbar, picker,
     * contact details, and message bubbles all read/write the same
     * cached PNG for the same person instead of one PNG per wrapper
     * type. Prevents a stale letter-fallback written from one surface
     * (e.g. the chat-list row rendered before the PEP avatar arrived)
     * from sticking only on that surface.
     */
    @Override
    public String getDiskCacheIdentity() {
        if (mode == MODE_SINGLE) {
            return "Contact|" + contactJid.asBareJid();
        }
        return "Muc|" + contactJid.asBareJid();
    }

    public void setDisplayState(final String stanzaId) {
        this.displayState = stanzaId;
    }

    public String getDisplayState() {
        return this.displayState;
    }

    public interface OnMessageFound {
        void onMessageFound(final Message message);
    }

    public static class Draft {
        private final String message;
        private final long timestamp;

        private Draft(String message, long timestamp) {
            this.message = message;
            this.timestamp = timestamp;
        }

        public long getTimestamp() {
            return timestamp;
        }

        public String getMessage() {
            return message;
        }
    }
}
