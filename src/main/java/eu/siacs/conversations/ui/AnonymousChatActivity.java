package eu.siacs.conversations.ui;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.activity.OnBackPressedCallback;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.base.Strings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.Conversations;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityAnonymousChatBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.utils.AnonymousSessionManager;
import eu.siacs.conversations.xmpp.Jid;

// Chat UI for anon accounts. Uses ConversationFragment
public class AnonymousChatActivity extends XmppActivity
        implements XmppConnectionService.OnAccountUpdate {

    public static final String EXTRA_ACCOUNT = "account";
    public static final String EXTRA_CONVERSATION = "conversation";

    private ActivityAnonymousChatBinding binding;
    private Account account;
    private Conversation conversation;
    private ConversationFragment conversationFragment;

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_anonymous_chat);
        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar(), true);

        // Route the system back gesture/button through the same leave dialog.
        getOnBackPressedDispatcher()
                .addCallback(
                        this,
                        new OnBackPressedCallback(true) {
                            @Override
                            public void handleOnBackPressed() {
                                confirmLeave();
                            }
                        });
    }

    @Override
    public void onStart() {
        super.onStart();
        // Returning to the foreground cancels any pending background auto-leave.
        if (account != null) {
            AnonymousSessionManager.cancelScheduledLeave(account);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Background session timer
        if (account != null
                && !isFinishing()
                && Conversations.getInstance(this).getActiveAnonymousSession() != null
                && xmppConnectionService != null) {
            AnonymousSessionManager.scheduleLeave(xmppConnectionService, account);
        }
    }

    @Override
    protected void onBackendConnected() {
        final String accountJid = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_ACCOUNT);
        if (Strings.isNullOrEmpty(accountJid)) {
            returnToWizard();
            return;
        }
        try {
            this.account = xmppConnectionService.findAccountByJid(Jid.ofUserInput(accountJid));
        } catch (final IllegalArgumentException e) {
            this.account = null;
        }
        if (account == null || !account.isEphemeral()) {
            returnToWizard();
            return;
        }
        Conversations.getInstance(this).setActiveAnonymousSession(
                account.getJid().asBareJid().toString());
        AnonymousSessionManager.cancelScheduledLeave(account);
        tryAttach();
    }

    @Override
    public void onAccountUpdate() {
        runOnUiThread(
                () -> {
                    if (conversationFragment == null && account != null) {
                        tryAttach();
                    }
                });
    }

    /** Resolves (and if needed joins) the single MUC and shows it. */
    private void tryAttach() {
        if (account == null || xmppConnectionService == null) {
            return;
        }
        this.conversation = resolveConversation();
        if (conversation == null) {
            this.conversation = AnonymousSessionManager.joinIfReady(xmppConnectionService, account);
        }
        if (conversation == null) {
            Log.d(Config.LOGTAG, "anonymous kiosk: conversation not ready yet");
            return;
        }
        attachConversationFragment();
    }

    @Override
    protected void refreshUiReal() {
        if (conversationFragment != null && conversationFragment.isAdded()) {
            conversationFragment.refresh();
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull final android.view.MenuItem item) {
    // Confirm leave chat 
        if (item.getItemId() == android.R.id.home) {
            confirmLeave();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private Conversation resolveConversation() {
        final String uuid = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_CONVERSATION);
        if (!Strings.isNullOrEmpty(uuid)) {
            final Conversation byUuid = xmppConnectionService.findConversationByUuidReliable(uuid);
            if (byUuid != null && byUuid.getAccount() == account) {
                return byUuid;
            }
        }
        // Fall back to the account's single group chat.
        for (final Conversation c : xmppConnectionService.getConversations()) {
            if (c.getAccount() == account && c.getMode() == Conversation.MODE_MULTI) {
                return c;
            }
        }
        return null;
    }

    private void attachConversationFragment() {
        final var fragmentManager = getSupportFragmentManager();
        final var existing = fragmentManager.findFragmentById(R.id.fragment_container);
        if (existing instanceof ConversationFragment cf) {
            this.conversationFragment = cf;
            cf.reInit(conversation, new Bundle());
            cf.onBackendConnected();
        } else {
            this.conversationFragment = new ConversationFragment();
            fragmentManager
                    .beginTransaction()
                    .replace(R.id.fragment_container, conversationFragment)
                    .commitNow();
            conversationFragment.reInit(conversation, new Bundle());
            conversationFragment.onBackendConnected();
        }
        final String subtitle = account.getDisplayName();
        if (!Strings.isNullOrEmpty(subtitle) && getSupportActionBar() != null) {
            getSupportActionBar().setSubtitle(subtitle);
        }
    }

    private void confirmLeave() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.anon_leave_title)
                .setMessage(R.string.anon_leave_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.anon_leave_confirm, (dialog, which) -> doLeave())
                .show();
    }

    private void doLeave() {
        if (xmppConnectionService != null && account != null) {
            AnonymousSessionManager.leave(xmppConnectionService, account);
        } else {
            Conversations.getInstance(this).clearActiveAnonymousSession();
        }
        returnToWizard();
    }

    private void returnToWizard() {
        final Intent intent = new Intent(this, WelcomeActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

//  Anon only gets the group chat.
    @Override
    public void switchToConversation(final Conversation conversation) {
        /* sealed */
    }

    @Override
    public void switchToConversation(final Conversation conversation, final String text) {
        /* sealed */
    }

    @Override
    public void switchToConversationAndQuote(final Conversation conversation, final String text) {
        /* sealed */
    }

    @Override
    public void switchToConversationDoNotAppend(final Conversation conversation, final String text) {
        /* sealed */
    }

    @Override
    public void switchToContactDetails(final Contact contact) {
        /* sealed */
    }

    @Override
    public void switchToContactDetails(final Contact contact, final String messageFingerprint) {
        /* sealed */
    }

    @Override
    public void switchToAccount(final Account account) {
        /* sealed */
    }

    @Override
    public void switchToAccount(final Account account, final String fingerprint) {
        /* sealed */
    }

    @Override
    public void switchToAccount(final Account account, final boolean init, final String fingerprint) {
        /* sealed */
    }
}
