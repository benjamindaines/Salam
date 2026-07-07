package eu.siacs.conversations.xmpp.manager;

import android.util.Log;
import com.google.common.collect.Collections2;
import com.google.common.collect.ImmutableSet;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;
import im.conversations.android.xmpp.model.moderation.Moderate;
import im.conversations.android.xmpp.model.retraction.Retract;
import im.conversations.android.xmpp.model.stanza.Iq;
import im.conversations.android.xmpp.model.stanza.Message;
import java.util.Collection;
import java.util.List;

public class ModerationManager extends AbstractManager {

    private final XmppConnectionService service;

    public ModerationManager(final XmppConnectionService service, final XmppConnection connection) {
        super(service.getApplicationContext(), connection);
        this.service = service;
    }

    public ListenableFuture<Void> moderate(final eu.siacs.conversations.entities.Message message) {
        final var serverMsgId = message.getServerMsgId();
        final var previous = message.getEditedServerMessageIds();
        if (!previous.isEmpty()) {
            Log.d(
                    Config.LOGTAG,
                    getAccount().getJid()
                            + ": requesting deletion of previous stanza-ids: "
                            + previous);
        }
        final var serverMsgIds =
                new ImmutableSet.Builder<String>().add(serverMsgId).addAll(previous).build();
        final var conversation = message.getConversation();
        final var address = conversation.getAddress().asBareJid();
        final var future = moderate(address, serverMsgIds);
        return Futures.transform(
                future,
                result -> {
                    if (message.getConversation() instanceof Conversation c) {
                        c.remove(message);
                        if (getDatabase().deleteMessage(message.getUuid())) {
                            Log.d(Config.LOGTAG, "deleted local copy of moderated message");
                        }
                        getManager(CompanionManager.class).relayMessageRemoved(message);
                        this.service.updateConversationUi();
                        return null;
                    } else {
                        throw new IllegalStateException("Message was not part of conversation");
                    }
                },
                MoreExecutors.directExecutor());
    }

    private ListenableFuture<List<Iq>> moderate(final Jid address, final Collection<String> ids) {
        final var futures =
                Collections2.transform(
                        ids,
                        id -> {
                            final var iq = new Iq(Iq.Type.SET);
                            iq.setTo(address);
                            final var moderate = iq.addExtension(new Moderate(id));
                            moderate.addExtension(new Retract());
                            return this.connection.sendIqPacket(iq);
                        });
        return Futures.allAsList(futures);
    }

    public void handleRetraction(final Message message) {
        final var from = Jid.Invalid.getNullForInvalid(message.getFrom());
        if (from == null) {
            return;
        }
        // Accept any GROUPCHAT retract — both XEP-0425 moderation
        // (from=room bare) and XEP-0424 author retract (from=room/nick,
        // a full JID) route to the same handler. The previous
        // from.isBareJid() gate silently dropped author retracts even
        // though the send path and UI ("Retract for everyone") fully
        // support them, which is why deletions never propagated in
        // MUCs. Sender legitimacy is the MUC server's job to enforce.
        if (message.getType() == Message.Type.GROUPCHAT) {
            handleMucRetraction(message, from);
        } else if (message.getType() == Message.Type.CHAT) {
            handleOneToOneRetraction(message, from);
        } else {
            Log.d(Config.LOGTAG, "ignoring retraction with unexpected type from " + from);
        }
    }

    private void handleMucRetraction(final Message message, final Jid from) {
        final var account = getAccount();
        final var mucOptions = getManager(MultiUserChatManager.class).getState(from.asBareJid());
        if (mucOptions == null) {
            Log.d(
                    Config.LOGTAG,
                    account.getJid().asBareJid() + ": received retraction in MUC w/o state");
            return;
        }
        final var retraction = message.getExtension(Retract.class);
        final var stanzaId = retraction == null ? null : retraction.getId();
        if (stanzaId == null) {
            Log.d(Config.LOGTAG, "retraction was missing stanza-id");
            return;
        }
        final var conversation = mucOptions.getConversation();
        final var retractedMessage = conversation.findMessageWithServerMsgId(stanzaId);
        if (retractedMessage == null) {
            Log.d(Config.LOGTAG, "received retraction for " + stanzaId + ". Message not found.");
            return;
        }
        final var moderated = retraction.getModerated();
        final var by = moderated == null ? null : moderated.getBy();
        Log.d(Config.LOGTAG, "received retraction for " + stanzaId + " in " + from + " by " + by);
        // Tombstone (keep the bubble as "This message was deleted"), respecting
        // the "Hide deleted messages" preference — NOT a hard delete. The hard
        // delete vanished the bubble even with the setting OFF, and in a private
        // group removed every selected message. Mirrors the 1:1 retraction path.
        tombstoneMessage(conversation, retractedMessage);
        getManager(CompanionManager.class).relayMessageRemoved(retractedMessage);
    }

    private void handleOneToOneRetraction(final Message message, final Jid from) {
        final var account = getAccount();
        final var retraction = message.getExtension(Retract.class);
        final var retractId = retraction == null ? null : retraction.getId();
        if (retractId == null) {
            Log.d(Config.LOGTAG, "1:1 retraction was missing id");
            return;
        }
        final var bareFrom = from.asBareJid();
        final boolean isSelfSender = bareFrom.equals(account.getJid().asBareJid());
        // Carbon-sent retractions (from our own other device) carry the
        // recipient in `to`; use that to locate the conversation instead.
        final Jid conversationJid;
        if (isSelfSender) {
            final var to = Jid.Invalid.getNullForInvalid(message.getTo());
            if (to == null) {
                Log.d(Config.LOGTAG, "self-sent 1:1 retraction missing recipient");
                return;
            }
            conversationJid = to.asBareJid();
        } else {
            conversationJid = bareFrom;
        }
        final var conversation = service.find(account, conversationJid);
        if (conversation == null) {
            Log.d(Config.LOGTAG, "received 1:1 retraction but no conversation found for " + conversationJid);
            return;
        }
        final var retractedMessage = conversation.findMessageWithUuidOrRemoteId(retractId);
        if (retractedMessage == null) {
            Log.d(Config.LOGTAG, "received 1:1 retraction for " + retractId + ". Message not found.");
            return;
        }
        // Verify sender: only allow retraction by the original sender
        final boolean isCounterpartRetraction =
                retractedMessage.getStatus() == eu.siacs.conversations.entities.Message.STATUS_RECEIVED
                        && retractedMessage.getCounterpart() != null
                        && bareFrom.equals(retractedMessage.getCounterpart().asBareJid());
        final boolean isCarbonRetraction =
                isSelfSender
                        && retractedMessage.getStatus() != eu.siacs.conversations.entities.Message.STATUS_RECEIVED;
        if (!isCounterpartRetraction && !isCarbonRetraction) {
            Log.d(Config.LOGTAG, "rejecting 1:1 retraction: sender does not match message author");
            return;
        }
        tombstoneMessage(conversation, retractedMessage);
    }

    private void tombstoneMessage(
            final Conversation conversation,
            final eu.siacs.conversations.entities.Message message) {
        final var transferable = message.getTransferable();
        if (transferable != null) {
            transferable.cancel();
        }
        if (message.isFileOrImage()) {
            service.getFileBackend().deleteFile(message);
            service.evictPreview(message.getUuid());
        }
        message.setBody(service.getString(R.string.message_retracted));
        message.setType(eu.siacs.conversations.entities.Message.TYPE_TEXT);
        message.setDeleted(true);
        message.setOob(false);
        message.setRelativeFilePath(null);
        message.resetFileParams();
        message.setReactions(java.util.Collections.emptyList());
        service.updateMessage(message, true);
        service.getNotificationService().clear(message);
        service.updateConversationUi();
    }
}
