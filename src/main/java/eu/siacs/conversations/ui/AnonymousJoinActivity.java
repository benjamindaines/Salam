package eu.siacs.conversations.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.inputmethod.EditorInfo;
import android.widget.Toast;
import com.google.common.base.Strings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityAnonymousJoinBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.utils.AnonymousSessionManager;
import androidx.databinding.DataBindingUtil;

// After scanning QR code, present join opportunity 
public class AnonymousJoinActivity extends XmppActivity
        implements XmppConnectionService.OnAccountUpdate {

    public static final String EXTRA_ROOM = "anon_room";
    public static final String EXTRA_ANON_HOST = "anon_host";
    public static final String EXTRA_PASSWORD = "anon_password";
    public static final String EXTRA_NICK = "anon_nick"; // optional prefill (rejoin)

    private static final long CONNECT_TIMEOUT_MS = 30_000L;

    private ActivityAnonymousJoinBinding binding;

    private String room;
    private String anonHost;
    private String password;

    private Account pendingAccount;
    private boolean connecting = false;
    private boolean launched = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeoutRunnable = this::onConnectTimeout;

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_anonymous_join);
        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar(), false);
        setTitle(R.string.anon_join_title);

        final Intent intent = getIntent();
        this.room = intent == null ? null : intent.getStringExtra(EXTRA_ROOM);
        this.anonHost = intent == null ? null : intent.getStringExtra(EXTRA_ANON_HOST);
        this.password = intent == null ? null : intent.getStringExtra(EXTRA_PASSWORD);
        final String prefillNick = intent == null ? null : intent.getStringExtra(EXTRA_NICK);

        if (Strings.isNullOrEmpty(room) || Strings.isNullOrEmpty(anonHost)) {
            Toast.makeText(this, R.string.anon_join_invalid, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        binding.roomName.setText(roomDisplayName(room));
        if (!Strings.isNullOrEmpty(prefillNick)) {
            binding.nickname.setText(prefillNick);
            binding.nickname.setSelection(prefillNick.length());
        }
        binding.nickname.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void onTextChanged(CharSequence s, int a, int b, int c) {
                        binding.nicknameLayout.setError(null);
                    }

                    @Override
                    public void afterTextChanged(Editable s) {}
                });
        binding.nickname.setOnEditorActionListener(
                (v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_DONE
                            || actionId == EditorInfo.IME_ACTION_GO) {
                        attemptJoin();
                        return true;
                    }
                    return false;
                });
        binding.joinButton.setOnClickListener(v -> attemptJoin());
        
        binding.joinButton.setEnabled(false);
    }

    @Override
    protected void onBackendConnected() {
        if (!connecting) {
            binding.joinButton.setEnabled(true);
        }
    }

    @Override
    protected void refreshUiReal() {
        // Status changes are handled in onAccountUpdate()
    }

    private void attemptJoin() {
        if (connecting || xmppConnectionService == null) {
            return;
        }
        final String nick = binding.nickname.getText().toString().trim();
        if (Strings.isNullOrEmpty(nick)) {
            binding.nicknameLayout.setError(getString(R.string.anon_join_need_nick));
            return;
        }
        setConnecting(true);
        this.pendingAccount =
                AnonymousSessionManager.start(
                        xmppConnectionService, anonHost, room, password, nick);
        if (this.pendingAccount == null) {
            setConnecting(false);
            Toast.makeText(this, R.string.anon_join_invalid, Toast.LENGTH_LONG).show();
            return;
        }
        handler.postDelayed(timeoutRunnable, CONNECT_TIMEOUT_MS);
    }

    @Override
    public void onAccountUpdate() {
        runOnUiThread(this::evaluatePendingAccount);
    }

    private void evaluatePendingAccount() {
        if (launched || pendingAccount == null || xmppConnectionService == null) {
            return;
        }
        final Account.State state = pendingAccount.getStatus();
        if (state == Account.State.ONLINE) {
            final Conversation conversation =
                    AnonymousSessionManager.joinIfReady(xmppConnectionService, pendingAccount);
            if (conversation != null) {
                launched = true;
                handler.removeCallbacks(timeoutRunnable);
                final Intent chat = new Intent(this, AnonymousChatActivity.class);
                chat.putExtra(
                        AnonymousChatActivity.EXTRA_ACCOUNT,
                        pendingAccount.getJid().asBareJid().toString());
                chat.putExtra(AnonymousChatActivity.EXTRA_CONVERSATION, conversation.getUuid());
                chat.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                startActivity(chat);
                finish();
            }
        } else if (state != null && state != Account.State.CONNECTING) {
            failWith(getString(R.string.anon_join_failed, getString(state.getReadableId())));
        }
    }

    private void onConnectTimeout() {
        if (!launched && connecting) {
            failWith(getString(R.string.anon_join_timeout));
        }
    }

    private void failWith(final String message) {
        handler.removeCallbacks(timeoutRunnable);
        tearDownPending();
        setConnecting(false);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        Log.d(Config.LOGTAG, "anonymous join failed: " + message);
    }

    private void tearDownPending() {
        if (pendingAccount != null && xmppConnectionService != null) {
            AnonymousSessionManager.leave(xmppConnectionService, pendingAccount);
        }
        pendingAccount = null;
    }

    private void setConnecting(final boolean value) {
        this.connecting = value;
        binding.progress.setVisibility(value ? android.view.View.VISIBLE : android.view.View.GONE);
        binding.joinButton.setEnabled(!value && xmppConnectionService != null);
        binding.nickname.setEnabled(!value);
    }

    @Override
    public void onBackPressed() {
        if (!launched) {
            tearDownPending();
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(timeoutRunnable);
        if (isFinishing() && !launched) {
            tearDownPending();
        }
        super.onDestroy();
    }

    private static String roomDisplayName(final String room) {
        if (Strings.isNullOrEmpty(room)) {
            return "";
        }
        final int at = room.indexOf('@');
        return at > 0 ? room.substring(0, at) : room;
    }
}
