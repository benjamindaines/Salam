package eu.siacs.conversations.generator;

import eu.siacs.conversations.crypto.axolotl.AxolotlService;
import eu.siacs.conversations.crypto.axolotl.XmppAxolotlMessage;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.UrlPreview;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.xml.Element;
import eu.siacs.conversations.xml.Namespace;
import eu.siacs.conversations.xmpp.Jid;
import im.conversations.android.xmpp.model.correction.Replace;
import im.conversations.android.xmpp.model.fallback.Fallback;
import im.conversations.android.xmpp.model.hints.Store;
import im.conversations.android.xmpp.model.markers.Markable;
import im.conversations.android.xmpp.model.retraction.Retract;
import im.conversations.android.xmpp.model.unique.OriginId;

public class MessageGenerator extends AbstractGenerator {
    private static final String OMEMO_FALLBACK_MESSAGE =
            "I sent you an OMEMO encrypted message but your client doesn’t seem to support that."
                    + " Find more information on https://conversations.im/omemo";
    private static final String PGP_FALLBACK_MESSAGE =
            "I sent you a PGP encrypted message but your client doesn’t seem to support that.";

    public MessageGenerator(XmppConnectionService service) {
        super(service);
    }

    private im.conversations.android.xmpp.model.stanza.Message preparePacket(
            final Message message) {
        Conversation conversation = (Conversation) message.getConversation();
        Account account = conversation.getAccount();
        im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        final boolean isWithSelf = conversation.getContact().isSelf();
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            packet.setTo(message.getCounterpart());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
            if (!isWithSelf) {
                packet.addChild("request", "urn:xmpp:receipts");
            }
        } else if (message.isPrivateMessage()) {
            packet.setTo(message.getCounterpart());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
            packet.addChild("x", "http://jabber.org/protocol/muc#user");
            packet.addChild("request", "urn:xmpp:receipts");
        } else {
            packet.setTo(message.getCounterpart().asBareJid());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.GROUPCHAT);
        }
        if (conversation.isSingleOrPrivateAndNonAnonymous() && !message.isPrivateMessage()) {
            packet.addExtension(new Markable());
        }
        // Ephemeral (disappearing) messages — signal the timer to the peer and
        // ask servers not to archive the content (monocles-compatible).
        if (message.getEphemeralTimer() > 0) {
            packet.addChild("ephemeral", Namespace.EPHEMERAL)
                    .setAttribute("timer", String.valueOf(message.getEphemeralTimer()));
            packet.addChild("no-permanent-store", Namespace.HINTS);
        }
        // View-once media — cleartext marker so the recipient shows a
        // tap-to-view-once placeholder before decrypting. Media is OMEMO.
        if (message.isViewOnce()) {
            packet.addChild("view-once", Namespace.VIEW_ONCE_MEDIA);
        }
        packet.setFrom(account.getJid());
        packet.setId(message.getUuid());
        if (conversation.getMode() == Conversational.MODE_MULTI
                && !message.isPrivateMessage()
                && !conversation.getMucOptions().stableId()) {
            packet.addExtension(new OriginId(message.getUuid()));
        }
        if (message.edited()) {
            packet.addExtension(new Replace(message.getEditedIdWireFormat()));
        }
        return packet;
    }

    public im.conversations.android.xmpp.model.stanza.Message generateAxolotlChat(
            Message message, XmppAxolotlMessage axolotlMessage) {
        im.conversations.android.xmpp.model.stanza.Message packet = preparePacket(message);
        if (axolotlMessage == null) {
            return null;
        }
        packet.setAxolotlMessage(axolotlMessage.toElement());
        packet.setBody(OMEMO_FALLBACK_MESSAGE);
        packet.addExtension(new Store());
        packet.addChild("encryption", "urn:xmpp:eme:0")
                .setAttribute("name", "OMEMO")
                .setAttribute("namespace", AxolotlService.PEP_PREFIX);
        if (shouldAttachPreview(message)) {
            // OMEMO: always redact the link URL from the cleartext card.
            attachLinkDescription(packet, message.getUrlPreview(), true);
        }
        return packet;
    }

    private boolean shouldAttachPreview(final Message message) {
        if (!message.hasUrlPreview()) return false;
        if (message.getEncryption() == Message.ENCRYPTION_NONE) return true;
        // Encrypted (OMEMO/PGP): only attach if the user has opted in to
        // sending the preview as a clear-text sibling. This leaks URL,
        // title, site name and thumbnail to the server — explicit consent.
        return mXmppConnectionService
                .getAppSettings()
                .isSendUrlPreviewsInEncryptedChats();
    }

    public im.conversations.android.xmpp.model.stanza.Message generateKeyTransportMessage(
            Jid to, XmppAxolotlMessage axolotlMessage) {
        im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
        packet.setTo(to);
        packet.setAxolotlMessage(axolotlMessage.toElement());
        packet.addChild(new Store());
        return packet;
    }

    public im.conversations.android.xmpp.model.stanza.Message generateChat(Message message) {
        im.conversations.android.xmpp.model.stanza.Message packet = preparePacket(message);
        String content;
        if (message.hasFileOnRemoteHost()) {
            final Message.FileParams fileParams = message.getFileParams();
            content = fileParams.url;
            packet.addChild("x", Namespace.OOB).addChild("url").setContent(content);
        } else {
            content = message.getBody();
        }
        packet.setBody(content);
        if (shouldAttachPreview(message)) {
            attachLinkDescription(packet, message.getUrlPreview(),
                    message.getEncryption() != Message.ENCRYPTION_NONE);
        }
        return packet;
    }

    private static void attachLinkDescription(
            final im.conversations.android.xmpp.model.stanza.Message packet,
            final UrlPreview preview,
            final boolean redactUrl) {
        // Merged envelope: monocles_chat parses the OG fields natively;
        // our extras under urn:salam:url-preview:0 carry the embedded
        // thumbnail bytes other Salam clients render without a fetch.
        // For E2EE sends (redactUrl) the link URL (rdf:about + og:url) AND the image
        // source (og:image) are replaced with a secret-free sentinel so no URL is
        // ever cleartext on the wire; the receiver rebuilds the real link from the
        // decrypted body and renders the image from the embedded base64 thumbnail.
        final String aboutUrl = redactUrl ? UrlPreview.ENCRYPTED_URL_SENTINEL : preview.getUrl();
        final Element rdf = packet.addChild("Description", Namespace.RDF);
        rdf.setAttribute("xmlns:rdf", Namespace.RDF);
        rdf.setAttribute("rdf:about", aboutUrl);
        if (preview.getTitle() != null) {
            rdf.addChild("title", Namespace.OG).setContent(preview.getTitle());
        }
        if (preview.getDescription() != null) {
            rdf.addChild("description", Namespace.OG).setContent(preview.getDescription());
        }
        rdf.addChild("url", Namespace.OG).setContent(aboutUrl);
        if (preview.getSiteName() != null) {
            rdf.addChild("site_name", Namespace.OG).setContent(preview.getSiteName());
        }
        if (preview.getImageRemoteUrl() != null) {
            rdf.addChild("image", Namespace.OG).setContent(
                    redactUrl ? UrlPreview.ENCRYPTED_URL_SENTINEL : preview.getImageRemoteUrl());
        }
        if (preview.getPageType() != null) {
            rdf.addChild("type", Namespace.OG).setContent(preview.getPageType());
        }
        if (preview.hasImage()) {
            final Element data = rdf.addChild("image-data", Namespace.URL_PREVIEW);
            data.setAttribute("type", "image/jpeg");
            if (preview.getImageWidth() > 0) {
                data.setAttribute("width", String.valueOf(preview.getImageWidth()));
            }
            if (preview.getImageHeight() > 0) {
                data.setAttribute("height", String.valueOf(preview.getImageHeight()));
            }
            data.setContent(preview.getImageDataUri());
        }
        if (preview.hasFavicon()) {
            rdf.addChild("favicon-data", Namespace.URL_PREVIEW)
                    .setContent(preview.getFaviconDataUri());
        }
    }

    public im.conversations.android.xmpp.model.stanza.Message generateRetraction(
            final Message message) {
        final Conversation conversation = (Conversation) message.getConversation();
        final Account account = conversation.getAccount();
        final im.conversations.android.xmpp.model.stanza.Message packet =
                new im.conversations.android.xmpp.model.stanza.Message();
        packet.setFrom(account.getJid());
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            packet.setTo(conversation.getAddress());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.CHAT);
        } else {
            packet.setTo(conversation.getAddress().asBareJid());
            packet.setType(im.conversations.android.xmpp.model.stanza.Message.Type.GROUPCHAT);
        }
        final String retractId;
        if (conversation.getMode() == Conversation.MODE_SINGLE) {
            final String remoteMsgId = message.getRemoteMsgId();
            retractId = remoteMsgId != null ? remoteMsgId : message.getUuid();
        } else {
            retractId = message.getServerMsgId();
        }
        final String stanzaId = java.util.UUID.randomUUID().toString();
        packet.setId(stanzaId);
        if (conversation.getMode() == Conversation.MODE_SINGLE
                || !conversation.getMucOptions().stableId()) {
            packet.addExtension(new OriginId(stanzaId));
        }
        final Retract retract = new Retract();
        retract.setId(retractId);
        packet.addExtension(retract);
        final Fallback fallback = new Fallback();
        fallback.setAttribute("for", Namespace.RETRACTION);
        packet.addExtension(fallback);
        packet.setBody(
                "This person attempted to retract a previous message,"
                        + " but it's unsupported by your client.");
        packet.addExtension(new Store());
        return packet;
    }

    public im.conversations.android.xmpp.model.stanza.Message generatePgpChat(Message message) {
        final im.conversations.android.xmpp.model.stanza.Message packet = preparePacket(message);
        if (message.hasFileOnRemoteHost()) {
            Message.FileParams fileParams = message.getFileParams();
            final String url = fileParams.url;
            packet.setBody(url);
            packet.addChild("x", Namespace.OOB).addChild("url").setContent(url);
        } else {
            packet.setBody(PGP_FALLBACK_MESSAGE);
            if (message.getEncryption() == Message.ENCRYPTION_DECRYPTED) {
                packet.addChild("x", "jabber:x:encrypted").setContent(message.getEncryptedBody());
            } else if (message.getEncryption() == Message.ENCRYPTION_PGP) {
                packet.addChild("x", "jabber:x:encrypted").setContent(message.getBody());
            }
            packet.addChild("encryption", "urn:xmpp:eme:0")
                    .setAttribute("namespace", "jabber:x:encrypted");
        }
        if (shouldAttachPreview(message)) {
            // PGP: always redact the link URL from the cleartext card.
            attachLinkDescription(packet, message.getUrlPreview(), true);
        }
        return packet;
    }
}
