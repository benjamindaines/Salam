package eu.siacs.conversations.services;

import android.annotation.TargetApi;
import android.content.Intent;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import com.google.common.base.Joiner;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Maps;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.MucOptions;
import eu.siacs.conversations.ui.ConversationsActivity;
import eu.siacs.conversations.ui.StartConversationActivity;
import eu.siacs.conversations.utils.ReplacingSerialSingleThreadExecutor;
import eu.siacs.conversations.xmpp.Jid;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ShortcutService {

    public static final char ID_SEPARATOR = '#';

    private final XmppConnectionService xmppConnectionService;
    private final ReplacingSerialSingleThreadExecutor replacingSerialSingleThreadExecutor =
            new ReplacingSerialSingleThreadExecutor(ShortcutService.class.getSimpleName());

    public ShortcutService(final XmppConnectionService xmppConnectionService) {
        this.xmppConnectionService = xmppConnectionService;
    }

    public void refresh() {
        refresh(false);
    }

    public void refresh(final boolean forceUpdate) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            final Runnable r = () -> refreshImpl(forceUpdate);
            replacingSerialSingleThreadExecutor.execute(r);
        }
    }

    @TargetApi(25)
    public void report(Contact contact) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            ShortcutManager shortcutManager =
                    xmppConnectionService.getSystemService(ShortcutManager.class);
            shortcutManager.reportShortcutUsed(getShortcutId(contact));
        }
    }

    @TargetApi(25)
    private void refreshImpl(final boolean forceUpdate) {
        final var db = xmppConnectionService.databaseBackend;
        final var mostFrequent = db.getMostFrequentContacts(30);
        final var mostRecent = db.getFrequentContacts(30);
        final var accounts =
                ImmutableMap.copyOf(
                        Maps.uniqueIndex(xmppConnectionService.getAccounts(), Account::getUuid));
        // Hybrid ordering: the first 2 slots show your most-recent
        // chats (latest message timestamp), the next 2 show the
        // most-frequent chats not already claimed by the recent half.
        // Dedupe across the two halves by target bare JID — a room
        // reachable from two accounts also collapses to a single slot.
        final java.util.HashSet<String> seenTargets = new java.util.HashSet<>();
        final var resolved = new ArrayList<ResolvedFrequent>();
        final java.util.function.BiConsumer<List<FrequentContact>, Integer> takeUpTo =
                (source, cap) -> {
                    int taken = 0;
                    for (final var fc : source) {
                        if (resolved.size() >= 4 || taken >= cap) return;
                        final Account account = accounts.get(fc.account);
                        if (account == null || !account.isEnabled()) continue;
                        final var conversation =
                                xmppConnectionService.findConversationByUuid(fc.conversation);
                        if (conversation == null) continue;
                        final ResolvedFrequent entry;
                        if (conversation.getMode() == Conversational.MODE_MULTI) {
                            entry = new ResolvedFrequent(conversation, null);
                        } else {
                            final var contact = account.getRoster().getContact(fc.contact);
                            if (contact.isSelf()) continue;
                            entry = new ResolvedFrequent(conversation, contact);
                        }
                        final String targetJid =
                                conversation.getAddress().asBareJid().toString();
                        if (!seenTargets.add(targetJid)) continue;
                        resolved.add(entry);
                        taken++;
                    }
                };
        takeUpTo.accept(mostRecent, 2);
        takeUpTo.accept(mostFrequent, 4);
        final var current = ShortcutManagerCompat.getDynamicShortcuts(xmppConnectionService);
        if (!forceUpdate && !resolvedChanged(resolved, current)) {
            return;
        }
        final var newDynamicShortcuts = new ImmutableList.Builder<ShortcutInfoCompat>();
        for (final var entry : resolved) {
            if (entry.contact != null) {
                newDynamicShortcuts.add(
                        getShortcutInfo(entry.contact, entry.conversation.getUuid()));
            } else {
                newDynamicShortcuts.add(getShortcutInfo(entry.conversation.getMucOptions()));
            }
        }
        final var built = newDynamicShortcuts.build();
        // Evict cached shortcuts from earlier publishes that aren't in
        // the new list. Without this, Android keeps previously-
        // published share-targets in its cached pool (~30 entries) and
        // they continue to appear in the share sheet — the
        // "stale contacts won't go away" symptom.
        final Set<String> keepIds = new HashSet<>(built.size());
        for (final var s : built) keepIds.add(s.getId());
        try {
            final var allExisting =
                    ShortcutManagerCompat.getShortcuts(
                            xmppConnectionService,
                            ShortcutManagerCompat.FLAG_MATCH_DYNAMIC
                                    | ShortcutManagerCompat.FLAG_MATCH_CACHED
                                    | ShortcutManagerCompat.FLAG_MATCH_PINNED
                                    | ShortcutManagerCompat.FLAG_MATCH_MANIFEST);
            final List<String> stale = new ArrayList<>();
            for (final var existing : allExisting) {
                if (!keepIds.contains(existing.getId())) stale.add(existing.getId());
            }
            if (!stale.isEmpty()) {
                // disableShortcuts puts pinned copies into a disabled
                // state with the user-visible message; removeLongLived
                // (no-op pre-API-30) actually evicts cached entries
                // from the system's long-lived pool.
                ShortcutManagerCompat.disableShortcuts(
                        xmppConnectionService,
                        stale,
                        xmppConnectionService.getString(R.string.shortcut_disabled));
                ShortcutManagerCompat.removeLongLivedShortcuts(xmppConnectionService, stale);
                Log.d(Config.LOGTAG, "evicted " + stale.size() + " stale share shortcuts");
            }
        } catch (final Exception e) {
            Log.w(Config.LOGTAG, "could not evict stale shortcuts", e);
        }
        if (ShortcutManagerCompat.setDynamicShortcuts(xmppConnectionService, built)) {
            Log.d(Config.LOGTAG, "published " + built.size() + " share shortcuts");
        } else {
            Log.d(Config.LOGTAG, "unable to update dynamic shortcuts");
        }
    }

    private record ResolvedFrequent(Conversation conversation, Contact contact) {}

    private static boolean resolvedChanged(
            final List<ResolvedFrequent> needles, final List<ShortcutInfoCompat> haystack) {
        if (needles.size() != haystack.size()) return true;
        for (final var r : needles) {
            final String id;
            final String label;
            if (r.contact != null) {
                id = getShortcutId(r.contact);
                label = r.contact.getDisplayName();
            } else {
                final var mucOptions = r.conversation.getMucOptions();
                id = getShortcutId(mucOptions);
                label = mucOptions.getConversation().getName().toString();
            }
            boolean found = false;
            for (final ShortcutInfoCompat shortcut : haystack) {
                final var l = shortcut.getShortLabel();
                if (id.equals(shortcut.getId()) && l != null && label.equals(l.toString())) {
                    found = true;
                    break;
                }
            }
            if (!found) return true;
        }
        return false;
    }

    public ShortcutInfoCompat getShortcutInfo(final Contact contact) {
        final var conversation = xmppConnectionService.find(contact);
        final var uuid = conversation == null ? null : conversation.getUuid();
        return getShortcutInfo(contact, uuid);
    }

    public ShortcutInfoCompat getShortcutInfo(final Contact contact, final String conversation) {
        final String id = getShortcutId(contact);
        final ShortcutInfoCompat.Builder builder =
                new ShortcutInfoCompat.Builder(xmppConnectionService, id)
                        .setShortLabel(contact.getDisplayName())
                        .setIntent(getShortcutIntent(contact))
                        .setIsConversation();
        // URI-backed icon (not Bitmap) — long-lived share-target
        // shortcuts require Resource or Uri icons; bitmap-backed ones
        // are rejected by the system with "Invalid icon type" and the
        // shortcut is silently dropped, letting OS-cached predictions
        // win.
        builder.setIcon(
                xmppConnectionService.getAvatarService().getAdaptiveForShortcut(contact, id));
        if (conversation != null) {
            setConversation(builder, conversation);
        }
        return builder.build();
    }

    public ShortcutInfoCompat getShortcutInfo(final MucOptions mucOptions) {
        final String id = getShortcutId(mucOptions);
        final ShortcutInfoCompat.Builder builder =
                new ShortcutInfoCompat.Builder(xmppConnectionService, id)
                        .setShortLabel(mucOptions.getConversation().getName())
                        .setIntent(getShortcutIntent(mucOptions))
                        .setIsConversation();
        builder.setIcon(
                xmppConnectionService
                        .getAvatarService()
                        .getAdaptiveForShortcut(mucOptions, id));
        setConversation(builder, mucOptions.getConversation().getUuid());
        return builder.build();
    }

    private static void setConversation(
            final ShortcutInfoCompat.Builder builder, @NonNull final String conversation) {
        builder.setCategories(ImmutableSet.of("eu.siacs.conversations.category.SHARE_TARGET"));
        final var extras = new PersistableBundle();
        extras.putString(ConversationsActivity.EXTRA_CONVERSATION, conversation);
        builder.setExtras(extras);
    }

    private static String getShortcutId(final Contact contact) {
        return Joiner.on(ID_SEPARATOR)
                .join(
                        contact.getAccount().getJid().asBareJid().toString(),
                        contact.getAddress().asBareJid().toString());
    }

    private static String getShortcutId(final MucOptions mucOptions) {
        final Account account = mucOptions.getAccount();
        final Jid jid = mucOptions.getConversation().getAddress();
        return Joiner.on(ID_SEPARATOR)
                .join(account.getJid().asBareJid().toString(), jid.asBareJid().toString());
    }

    private Intent getShortcutIntent(final MucOptions mucOptions) {
        final Account account = mucOptions.getAccount();
        return getShortcutIntent(
                account,
                Uri.parse(
                        String.format(
                                "xmpp:%s?join",
                                mucOptions.getConversation().getAddress().asBareJid().toString())));
    }

    private Intent getShortcutIntent(final Contact contact) {
        return getShortcutIntent(
                contact.getAccount(),
                Uri.parse("xmpp:" + contact.getAddress().asBareJid().toString()));
    }

    private Intent getShortcutIntent(final Account account, final Uri uri) {
        Intent intent = new Intent(xmppConnectionService, StartConversationActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(uri);
        intent.putExtra("account", account.getJid().asBareJid().toString());
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return intent;
    }

    @NonNull
    public Intent createShortcut(final Contact contact, final boolean legacy) {
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !legacy) {
            final var shortcut = getShortcutInfo(contact);
            intent =
                    ShortcutManagerCompat.createShortcutResultIntent(
                            xmppConnectionService, shortcut);
        } else {
            intent = createShortcutResultIntent(contact);
        }
        return intent;
    }

    @NonNull
    private Intent createShortcutResultIntent(final Contact contact) {
        AvatarService avatarService = xmppConnectionService.getAvatarService();
        Bitmap icon = avatarService.getRoundedShortcutWithIcon(contact);
        Intent intent = new Intent();
        intent.putExtra(Intent.EXTRA_SHORTCUT_NAME, contact.getDisplayName());
        intent.putExtra(Intent.EXTRA_SHORTCUT_ICON, icon);
        intent.putExtra(Intent.EXTRA_SHORTCUT_INTENT, getShortcutIntent(contact));
        return intent;
    }

    public static class FrequentContact {
        private final String conversation;
        private final String account;
        private final Jid contact;

        public FrequentContact(final String conversation, final String account, final Jid contact) {
            this.conversation = conversation;
            this.account = account;
            this.contact = contact;
        }
    }
}
