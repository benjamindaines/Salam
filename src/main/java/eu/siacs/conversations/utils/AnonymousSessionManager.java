package eu.siacs.conversations.utils;

import android.util.Log;
import com.google.common.base.Strings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.Conversations;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.xmpp.Jid;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;


public final class AnonymousSessionManager {

    // Keepalive interval 
    public static final long BACKGROUND_GRACE_MS = TimeUnit.MINUTES.toMillis(20);

    // Pending auto-leave timers, keyed by account uuid.
    private static final Map<String, ScheduledFuture<?>> PENDING_LEAVES = new ConcurrentHashMap<>();

    private AnonymousSessionManager() {}

    public static Account start(
            final XmppConnectionService service,
            final String anonHost,
            final String room,
            final String password,
            final String nick) {
        if (service == null
                || Strings.isNullOrEmpty(anonHost)
                || Strings.isNullOrEmpty(room)
                || Strings.isNullOrEmpty(nick)) {
            return null;
        }
        final Jid anonJid;
        try {
            anonJid = Jid.ofDomain(anonHost);
        } catch (final IllegalArgumentException e) {
            Log.w(Config.LOGTAG, "invalid anonymous host: " + anonHost, e);
            return null;
        }
        try {
            Jid.ofUserInput(room);
        } catch (final IllegalArgumentException e) {
            Log.w(Config.LOGTAG, "invalid room jid: " + room, e);
            return null;
        }

        final Account account = new Account(anonJid, "");
        account.setOption(Account.OPTION_EPHEMERAL, true);
        account.setDisplayName(nick);
        account.setKey(Account.KEY_ANON_ROOM, room);
        account.setKey(Account.KEY_ANON_NICK, nick);
        account.setKey(Account.KEY_ANON_PASSWORD, Strings.nullToEmpty(password));

        service.createAccount(account);
        Conversations.getInstance(service).setActiveAnonymousSession(
                account.getJid().asBareJid().toString());
        Log.d(Config.LOGTAG, "started anonymous session against " + anonHost + " for room " + room);
        return account;
    }

    public static Conversation joinIfReady(
            final XmppConnectionService service, final Account account) {
        if (service == null || account == null || !account.isEphemeral()) {
            return null;
        }
        if (account.getStatus() != Account.State.ONLINE) {
            return null;
        }
        final String room = account.getKey(Account.KEY_ANON_ROOM);
        if (Strings.isNullOrEmpty(room)) {
            return null;
        }
        final Jid roomJid;
        try {
            roomJid = Jid.ofUserInput(room);
        } catch (final IllegalArgumentException e) {
            return null;
        }
        final Conversation conversation =
                service.findOrCreateConversation(account, roomJid, true, true, true);
        // Remember it for the "rejoin previous chats" list.
        AnonymousChatStore.record(
                service,
                new AnonymousChatStore.Entry(
                        room,
                        account.getJid().getDomain().toString(),
                        account.getKey(Account.KEY_ANON_NICK),
                        account.getKey(Account.KEY_ANON_PASSWORD),
                        System.currentTimeMillis()));
        return conversation;
    }

// Background timer 
    public static void scheduleLeave(
            final XmppConnectionService service, final Account account) {
        if (service == null || account == null || !account.isEphemeral()) {
            return;
        }
        final String uuid = account.getUuid();
        if (PENDING_LEAVES.containsKey(uuid)) {
            return;
        }
        final ScheduledFuture<?> future =
                service.internalPingExecutor.schedule(
                        () -> {
                            PENDING_LEAVES.remove(uuid);
                            Log.d(Config.LOGTAG, "anonymous session grace elapsed; leaving");
                            leave(service, account);
                        },
                        BACKGROUND_GRACE_MS,
                        TimeUnit.MILLISECONDS);
        PENDING_LEAVES.put(uuid, future);
        Log.d(
                Config.LOGTAG,
                "scheduled anonymous auto-leave in " + (BACKGROUND_GRACE_MS / 60000) + " min");
    }

    public static void cancelScheduledLeave(final Account account) {
        if (account == null) {
            return;
        }
        final ScheduledFuture<?> future = PENDING_LEAVES.remove(account.getUuid());
        if (future != null) {
            future.cancel(false);
            Log.d(Config.LOGTAG, "cancelled pending anonymous auto-leave");
        }
    }

    public static void leave(final XmppConnectionService service, final Account account) {
        if (service == null || account == null) {
            return;
        }
        cancelScheduledLeave(account);
        Conversations.getInstance(service).clearActiveAnonymousSession();
        if (account.isEphemeral()) {
            service.deleteAccount(account);
        }
    }

// Trash session when done 
    public static void purgeStale(final XmppConnectionService service) {
        if (service == null) {
            return;
        }
        final List<Account> stale = new ArrayList<>();
        for (final Account account : service.getAccounts()) {
            if (account.isEphemeral()) {
                stale.add(account);
            }
        }
        for (final Account account : stale) {
            Log.d(Config.LOGTAG, "purging stale ephemeral account " + account.getJid());
            service.deleteAccount(account);
        }
        Conversations.getInstance(service).clearActiveAnonymousSession();
    }
}
