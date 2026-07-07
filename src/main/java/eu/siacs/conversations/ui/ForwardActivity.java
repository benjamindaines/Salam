package eu.siacs.conversations.ui;

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.common.collect.Collections2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import eu.siacs.conversations.R;
import eu.siacs.conversations.crypto.axolotl.FingerprintStatus;
import eu.siacs.conversations.databinding.ActivityForwardBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.UrlPreview;
import eu.siacs.conversations.xmpp.Jid;

public class ForwardActivity extends XmppActivity {

    public static final String EXTRA_FORWARD_BODIES = "forward_bodies";
    public static final String EXTRA_FORWARD_FILES = "forward_files";
    public static final String EXTRA_FORWARD_MIMES = "forward_mimes";
    public static final String EXTRA_ACCOUNT = "forward_account";
    public static final String EXTRA_SOURCE_JID = "forward_source_jid";
    public static final String EXTRA_FORWARD_URL_PREVIEW = "forward_url_preview";

    private static final int REQUEST_TRUST_KEYS_FORWARD = 0x9101;

    private ActivityForwardBinding binding;
    private ForwardAdapter adapter;
    private final List<ForwardItem> allItems = new ArrayList<>();
    private final List<ForwardItem> filteredItems = new ArrayList<>();
    private final Set<String> selectedKeys = new HashSet<>();
    private final ArrayDeque<ForwardItem> pendingForwards = new ArrayDeque<>();
    private ArrayList<String> forwardBodies;
    private ArrayList<android.net.Uri> forwardFiles;
    private ArrayList<String> forwardMimes;
    private UrlPreview forwardUrlPreview;
    private String singleForwardConvUuid = null;
    private int forwardsSucceeded = 0;
    private int forwardsCancelled = 0;
    // The chat we're forwarding from — excluded from the candidate list.
    private String sourceAccountJid = null;
    private String sourceJid = null;
    // When 2+ accounts are logged in, each row shows which account it belongs
    // to, so you know which account will do the forwarding.
    private boolean showAccountBadge = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = DataBindingUtil.setContentView(this, R.layout.activity_forward);
        setSupportActionBar(binding.toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(R.string.forward_to);
        }
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> finish());

        forwardBodies = getIntent().getStringArrayListExtra(EXTRA_FORWARD_BODIES);
        forwardFiles = getIntent().getParcelableArrayListExtra(EXTRA_FORWARD_FILES);
        forwardMimes = getIntent().getStringArrayListExtra(EXTRA_FORWARD_MIMES);
        if (forwardBodies == null) forwardBodies = new ArrayList<>();
        if (forwardFiles == null) forwardFiles = new ArrayList<>();
        if (forwardMimes == null) forwardMimes = new ArrayList<>();
        sourceAccountJid = getIntent().getStringExtra(EXTRA_ACCOUNT);
        sourceJid = getIntent().getStringExtra(EXTRA_SOURCE_JID);
        forwardUrlPreview =
                UrlPreview.fromJson(
                        getIntent().getStringExtra(EXTRA_FORWARD_URL_PREVIEW));
        if (forwardBodies.isEmpty() && forwardFiles.isEmpty()) {
            finish();
            return;
        }

        adapter = new ForwardAdapter();
        binding.conversationList.setLayoutManager(
                new LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false));
        binding.conversationList.setAdapter(adapter);

        binding.forwardButton.setOnClickListener(v -> forwardMessages());

        // Down out of the search field drops into the list.
        binding.searchInput.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                focusFirstConversationItem();
                return true;
            }
            return false;
        });

        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                filter(s.toString().trim().toLowerCase());
            }
        });

        // Always land in the search field with the cursor ready — including
        // when opened via the keyboard, where the framework would otherwise
        // auto-focus the first list row.
        binding.searchInput.post(() -> {
            binding.searchInput.requestFocus();
            final InputMethodManager imm =
                    (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT);
            }
        });

        // Keyboard nav: first Back drops a highlighted list row's focus back to
        // the search field; a second Back then leaves the screen.
        getOnBackPressedDispatcher().addCallback(this, unhighlightBackCallback);
        binding.getRoot().getViewTreeObserver().addOnGlobalFocusChangeListener(
                (oldFocus, newFocus) ->
                        unhighlightBackCallback.setEnabled(isListItemFocused(newFocus)));
    }

    private final androidx.activity.OnBackPressedCallback unhighlightBackCallback =
            new androidx.activity.OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    binding.searchInput.requestFocus();
                }
            };

    /** True when keyboard focus sits on a row of the conversation list. */
    private boolean isListItemFocused(final android.view.View view) {
        if (view == null || binding == null || binding.conversationList == null) {
            return false;
        }
        android.view.ViewParent p = view.getParent();
        while (p != null) {
            if (p == binding.conversationList) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        // Type anywhere → focus the search field and seed the character, so you
        // can just start typing wherever the keyboard focus is.
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && (handleTypeToSearch(event) || handleBackspaceToSearch(event))) {
            return true;
        }
        // Arrow Up/Down move row-by-row, scrolling the list, instead of letting
        // focus escape to the search bar at the top/bottom of the visible area.
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && handleListArrowNav(event)) {
            return true;
        }
        // Enter SENDS the forward (same as tapping the Forward button) instead of
        // toggling the focused contact — a focused row otherwise treats Enter as a
        // click. Space still toggles selection (its performClick reaches the row).
        // Skipped while the search field is focused (it owns its own Enter).
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && (event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                        || event.getKeyCode() == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
                && (binding == null || binding.searchInput == null
                        || !binding.searchInput.hasFocus())) {
            forwardMessages();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * Row-by-row Up/Down navigation for the (focusable-item) RecyclerView. The
     * framework's own focus search escapes to the search field once the next row
     * isn't a laid-out focusable child yet (i.e. at the edge of the visible area);
     * here we move focus to the adjacent adapter position ourselves and scroll it
     * into view. Only Up from the very first row returns to the search field; Down
     * at the last row is swallowed so focus can't spill onto the button.
     */
    private boolean handleListArrowNav(final android.view.KeyEvent event) {
        if (binding == null || binding.conversationList == null || adapter == null) {
            return false;
        }
        final int keyCode = event.getKeyCode();
        if (keyCode != android.view.KeyEvent.KEYCODE_DPAD_DOWN
                && keyCode != android.view.KeyEvent.KEYCODE_DPAD_UP) {
            return false;
        }
        // The search field handles its own Down (into the list); leave it alone.
        if (binding.searchInput != null && binding.searchInput.hasFocus()) {
            return false;
        }
        final int pos = focusedItemPosition();
        if (pos == RecyclerView.NO_POSITION) {
            return false;
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) {
            if (pos <= 0) {
                if (binding.searchInput != null) {
                    binding.searchInput.requestFocus();
                    final android.text.Editable t = binding.searchInput.getText();
                    binding.searchInput.setSelection(t != null ? t.length() : 0);
                }
                return true;
            }
            focusItemAt(pos - 1);
            return true;
        }
        if (pos < adapter.getItemCount() - 1) {
            focusItemAt(pos + 1);
        }
        return true;
    }

    /** Adapter position of the currently focused list row, or NO_POSITION. */
    private int focusedItemPosition() {
        final View focused = getCurrentFocus();
        if (focused == null) {
            return RecyclerView.NO_POSITION;
        }
        View row = focused;
        while (row != null && row.getParent() != binding.conversationList) {
            final android.view.ViewParent parent = row.getParent();
            if (!(parent instanceof View)) {
                return RecyclerView.NO_POSITION;
            }
            row = (View) parent;
        }
        if (row == null) {
            return RecyclerView.NO_POSITION;
        }
        return binding.conversationList.getChildAdapterPosition(row);
    }

    private void focusItemAt(final int position) {
        if (binding == null || adapter == null
                || position < 0 || position >= adapter.getItemCount()) {
            return;
        }
        final RecyclerView list = binding.conversationList;
        final RecyclerView.ViewHolder vh = list.findViewHolderForAdapterPosition(position);
        if (vh != null && vh.itemView != null) {
            // Laid out (possibly partially): requestFocus scrolls it fully in.
            vh.itemView.requestFocus();
            return;
        }
        // Just past the laid-out range → scroll it in, then focus once present.
        list.scrollToPosition(position);
        list.post(() -> {
            final RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(position);
            if (h != null && h.itemView != null) {
                h.itemView.requestFocus();
            }
        });
    }

    /** Backspace outside the search field focuses it and deletes the last
     *  character, so editing the query works from anywhere. */
    private boolean handleBackspaceToSearch(final android.view.KeyEvent event) {
        if (!new eu.siacs.conversations.AppSettings(this).isKeyboardShortcuts()) return false;
        if (binding == null || binding.searchInput == null
                || binding.searchInput.hasFocus()
                || event.getKeyCode() != android.view.KeyEvent.KEYCODE_DEL) {
            return false;
        }
        binding.searchInput.requestFocus();
        final android.text.Editable text = binding.searchInput.getText();
        final int len = text != null ? text.length() : 0;
        binding.searchInput.setSelection(len);
        if (len > 0) {
            text.delete(len - 1, len);
        }
        return true;
    }

    private boolean handleTypeToSearch(final android.view.KeyEvent event) {
        if (!new eu.siacs.conversations.AppSettings(this).isKeyboardShortcuts()) return false;
        if (binding == null || binding.searchInput == null) {
            return false;
        }
        if (binding.searchInput.hasFocus()) {
            return false;
        }
        if (event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed()) {
            return false;
        }
        final int keyCode = event.getKeyCode();
        if (keyCode == android.view.KeyEvent.KEYCODE_SPACE || !event.isPrintingKey()) {
            return false;
        }
        final int unicodeChar = event.getUnicodeChar();
        if (unicodeChar == 0
                || (unicodeChar & android.view.KeyCharacterMap.COMBINING_ACCENT) != 0) {
            return false;
        }
        binding.searchInput.requestFocus();
        binding.searchInput.append(String.valueOf((char) unicodeChar));
        return true;
    }

    private void focusFirstConversationItem() {
        if (binding == null || adapter == null || adapter.getItemCount() == 0) {
            return;
        }
        // Start at the first row currently in view (not position 0), so arrow-Down
        // from the search field resumes where the user is looking after a scroll.
        int pos = 0;
        if (binding.conversationList.getLayoutManager() instanceof LinearLayoutManager llm) {
            int p = llm.findFirstCompletelyVisibleItemPosition();
            if (p == RecyclerView.NO_POSITION) {
                p = llm.findFirstVisibleItemPosition();
            }
            if (p != RecyclerView.NO_POSITION) {
                pos = p;
            }
        }
        final int target = pos;
        final RecyclerView.ViewHolder vh =
                binding.conversationList.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView != null) {
            vh.itemView.requestFocus();
            return;
        }
        binding.conversationList.scrollToPosition(target);
        binding.conversationList.post(() -> {
            final RecyclerView.ViewHolder h =
                    binding.conversationList.findViewHolderForAdapterPosition(target);
            if (h != null && h.itemView != null) {
                h.itemView.requestFocus();
            }
        });
    }

    @Override
    protected void onBackendConnected() {
        allItems.clear();
        // Dedupe by (account, jid) — not jid alone — so the same contact in
        // two accounts shows up once per account, matching what
        // StartConversationActivity ("New Chat") does. JID-only dedup was
        // dropping the second account's row.
        final Set<String> seenAccountJids = new HashSet<>();

        // Badge each row with its account only when more than one account is
        // logged in — otherwise there's no ambiguity to resolve.
        int enabledAccounts = 0;
        for (final var account : xmppConnectionService.getAccounts()) {
            if (account.isEnabled()) enabledAccounts++;
        }
        showAccountBadge = enabledAccounts > 1;

        // 1. Open conversations first (sorted by recent activity)
        final List<Conversation> conversations = new ArrayList<>();
        xmppConnectionService.populateWithOrderedConversations(conversations, false, false);
        for (final Conversation c : conversations) {
            // Skip chats on a disabled account — the roster loop already does,
            // and you can't forward from an account that's toggled off.
            if (!c.getAccount().isEnabled()) continue;
            final String key = c.getUuid();
            final String jid = c.getAddress().asBareJid().toString();
            final String accountJid = c.getAccount().getJid().asBareJid().toString();
            if (isSource(accountJid, jid)) continue;
            seenAccountJids.add(accountJid + "|" + jid);
            allItems.add(new ForwardItem(key,
                    c.getName() != null ? c.getName().toString() : jid,
                    jid, c.getAccount(), c));
        }

        // 2. Roster contacts without open conversations
        for (final var account : xmppConnectionService.getAccounts()) {
            if (!account.isEnabled()) continue;
            final String accountJid = account.getJid().asBareJid().toString();
            for (final var contact : account.getRoster().getContacts()) {
                final String jid = contact.getAddress().asBareJid().toString();
                final String accountJidKey = accountJid + "|" + jid;
                if (isSource(accountJid, jid)) continue;
                if (contact.showInRoster() && !seenAccountJids.contains(accountJidKey)) {
                    seenAccountJids.add(accountJidKey);
                    allItems.add(new ForwardItem("contact:" + accountJidKey,
                            contact.getDisplayName(), jid, account, null));
                }
            }
        }
        filter("");
    }

    /** The chat we're forwarding from (same account + same JID). */
    private boolean isSource(final String accountJid, final String jid) {
        return sourceJid != null && sourceJid.equals(jid)
                && (sourceAccountJid == null || sourceAccountJid.equals(accountJid));
    }

    private void filter(String query) {
        filteredItems.clear();
        for (final ForwardItem item : allItems) {
            if (query.isEmpty() || item.name.toLowerCase().contains(query)
                    || item.jid.toLowerCase().contains(query)) {
                filteredItems.add(item);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void updateButton() {
        if (selectedKeys.isEmpty()) {
            binding.forwardButton.setVisibility(View.GONE);
        } else {
            binding.forwardButton.setVisibility(View.VISIBLE);
            binding.forwardButton.setText(
                    getString(R.string.forward) + " (" + selectedKeys.size() + ")");
        }
    }

    private void forwardMessages() {
        if (selectedKeys.isEmpty()) return;
        if (forwardBodies.isEmpty() && forwardFiles.isEmpty()) return;
        pendingForwards.clear();
        singleForwardConvUuid = null;
        forwardsSucceeded = 0;
        forwardsCancelled = 0;
        for (final ForwardItem item : allItems) {
            if (selectedKeys.contains(item.key)) {
                pendingForwards.addLast(item);
            }
        }
        proceedWithForwards();
    }

    private void proceedWithForwards() {
        while (!pendingForwards.isEmpty()) {
            final ForwardItem item = pendingForwards.peekFirst();
            Conversation target = item.conversation;
            if (target == null) {
                target = xmppConnectionService.findOrCreateConversation(
                        item.account, Jid.of(item.jid), false, true);
            }
            if (target == null) {
                pendingForwards.removeFirst();
                continue;
            }
            // Can't forward into a group where we're only a visitor — surface the same
            // message Android shows in the compose hint, and send nothing.
            if (target.getMode() == Conversation.MODE_MULTI
                    && !target.getMucOptions().participating()) {
                Toast.makeText(this, R.string.you_are_not_participating, Toast.LENGTH_LONG).show();
                pendingForwards.removeFirst();
                continue;
            }
            // Mirror ConversationFragment.trustKeysIfNeeded: if the target is
            // OMEMO and either has undecided keys, missing sessions, or no
            // trusted keys yet, surface TrustKeysActivity so the user
            // explicitly trusts (or BTBV auto-accepts) before the message
            // goes out. Without this gate, forwarded messages either leak
            // around the trust UI or stall indefinitely waiting on sessions
            // that no UI is asking the user to trust.
            if (target.getNextEncryption() == Message.ENCRYPTION_AXOLOTL
                    && launchTrustKeysIfNeeded(target)) {
                return; // wait for onActivityResult, then resume
            }
            sendForwardsToTarget(target);
            forwardsSucceeded++;
            singleForwardConvUuid = target.getUuid();
            pendingForwards.removeFirst();
        }
        finishWithForwardsComplete();
    }

    private boolean launchTrustKeysIfNeeded(final Conversation target) {
        final var axolotlService = target.getAccount().getAxolotlService();
        final var targets = axolotlService.getCryptoTargets(target);
        // BTBV-aware: when Blind Trust Before Verification is on, auto-promote
        // every still-undecided key to TRUSTED before deciding whether the
        // dialog needs to open. Mirrors the chat-send gate.
        axolotlService.blindTrustUndecidedIfEnabled(targets);
        final boolean hasUnaccepted = !target.getAcceptedCryptoTargets().containsAll(targets);
        final boolean hasUndecidedOwn =
                !axolotlService.getKeysWithTrust(FingerprintStatus.createActiveUndecided()).isEmpty();
        final boolean hasUndecidedContacts =
                !axolotlService.getKeysWithTrust(FingerprintStatus.createActiveUndecided(), targets)
                        .isEmpty();
        final boolean hasPendingKeys =
                !axolotlService.findDevicesWithoutSession(target).isEmpty();
        final boolean hasNoTrustedKeys = axolotlService.anyTargetHasNoTrustedKeys(targets);
        final boolean downloadInProgress = axolotlService.hasPendingKeyFetches(targets);
        if (!(hasUndecidedOwn
                || hasUndecidedContacts
                || hasPendingKeys
                || hasNoTrustedKeys
                || hasUnaccepted
                || downloadInProgress)) {
            return false;
        }
        // Force a device-list re-fetch to cover the "stale session, empty
        // deviceIds cache" case that upstream createSessionsIfNeeded skips
        // (when hasAny() returns true) — without this, contacts whose
        // device-id cache hasn't been primed by a chat-open never refresh.
        for (final Jid jid : targets) {
            axolotlService.fetchDeviceIds(jid);
        }
        axolotlService.createSessionsIfNeeded(target);
        final Intent intent = new Intent(this, TrustKeysActivity.class);
        intent.putExtra(
                "contacts",
                Collections2.transform(targets, Jid::toString).toArray(new String[0]));
        // Use XmppActivity.EXTRA_ACCOUNT ("account") — that's the key
        // extractAccount() reads. The local ForwardActivity.EXTRA_ACCOUNT
        // ("forward_account") is for the forward intent only and would
        // leave mAccount null in TrustKeysActivity.
        intent.putExtra(
                XmppActivity.EXTRA_ACCOUNT,
                target.getAccount().getJid().asBareJid().toString());
        intent.putExtra("conversation", target.getUuid());
        startActivityForResult(intent, REQUEST_TRUST_KEYS_FORWARD);
        return true;
    }

    private void sendForwardsToTarget(final Conversation target) {
        for (final String body : forwardBodies) {
            final Message message = new Message(target, body, target.getNextEncryption());
            if (shouldAttachForwardedPreview(target)) {
                message.setUrlPreview(forwardUrlPreview);
            }
            xmppConnectionService.sendMessage(message);
        }
        for (int i = 0; i < forwardFiles.size(); i++) {
            final android.net.Uri fileUri = forwardFiles.get(i);
            final String mime =
                    i < forwardMimes.size() ? forwardMimes.get(i) : "application/octet-stream";
            // Forwarded files were already processed/compressed when first sent —
            // don't recompress the video (slow + lossy).
            xmppConnectionService.attachFileToConversation(
                    target, fileUri, mime, false, null, Boolean.FALSE);
        }
    }

    private void finishWithForwardsComplete() {
        if (forwardsSucceeded > 0) {
            // Tell the launching chat the forward went through, so it can drop
            // its keyboard highlight (a plain back-press stays RESULT_CANCELED,
            // which restores the highlight instead).
            setResult(RESULT_OK);
            Toast.makeText(this, R.string.messages_forwarded, Toast.LENGTH_SHORT).show();
            // Only jump into the chat when a single target was actually sent
            // to (not when the user cancelled the trust dialog and we have
            // a stale singleForwardConvUuid from before).
            if (forwardsSucceeded == 1 && singleForwardConvUuid != null) {
                final Intent intent = new Intent(this, ConversationsActivity.class);
                intent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, singleForwardConvUuid);
                intent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
                startActivity(intent);
            }
        }
        // forwardsCancelled > 0 with no successes: silent — no toast that
        // would falsely claim the message went out.
        finish();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_TRUST_KEYS_FORWARD) {
            if (resultCode == RESULT_OK) {
                // User accepted the keys for the current pending target —
                // resume from where we stopped (this target stays at the
                // head of the queue and proceedWithForwards will send it).
                proceedWithForwards();
            } else {
                // Cancelled (back / explicit cancel): don't silently send
                // to that target. Count it as cancelled so we don't show
                // the misleading "messages forwarded" toast.
                forwardsCancelled++;
                if (!pendingForwards.isEmpty()) pendingForwards.removeFirst();
                proceedWithForwards();
            }
        }
    }

    @Override
    protected void refreshUiReal() {}

    private boolean shouldAttachForwardedPreview(final Conversation target) {
        if (forwardUrlPreview == null) return false;
        final var settings = xmppConnectionService.getAppSettings();
        if (!settings.isSendUrlPreviews()) return false;
        if (target.getNextEncryption() == Message.ENCRYPTION_NONE) return true;
        return settings.isSendUrlPreviewsInEncryptedChats();
    }

    // --- Data model ---

    private static class ForwardItem {
        final String key;
        final String name;
        final String jid;
        final Account account;
        final Conversation conversation; // null for roster-only contacts

        ForwardItem(String key, String name, String jid, Account account, Conversation conversation) {
            this.key = key;
            this.name = name;
            this.jid = jid;
            this.account = account;
            this.conversation = conversation;
        }
    }

    // --- Adapter ---

    private class ForwardAdapter extends RecyclerView.Adapter<ForwardAdapter.ViewHolder> {

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_forward, parent, false);
            // D-pad reachable: arrow keys move between rows, Enter toggles.
            view.setFocusable(true);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            final ForwardItem item = filteredItems.get(position);
            // LTR mark so RTL (e.g. Arabic) names stay left-aligned, like the
            // chat list, instead of jumping to the right edge of the row.
            holder.name.setText("‎" + item.name);
            holder.jid.setText(item.jid);
            if (showAccountBadge) {
                // Which account forwards it, floated to the right edge of the
                // name row, tinted per XEP-0392 (consistent colors).
                final String accountJid = item.account.getJid().asBareJid().toString();
                holder.account.setText(xmppConnectionService.getAccountLabel(item.account));
                holder.account.setTextColor(
                        eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(accountJid));
                holder.account.setVisibility(View.VISIBLE);
            } else {
                holder.account.setVisibility(View.GONE);
            }

            // Avatar
            if (item.conversation != null) {
                loadAvatar(item.conversation, holder.avatar);
            } else {
                final Contact contact = item.account.getRoster().getContact(Jid.of(item.jid));
                if (contact != null) {
                    loadAvatar(contact, holder.avatar);
                } else {
                    holder.avatar.setImageDrawable(null);
                }
            }

            // Selection highlight
            final boolean selected = selectedKeys.contains(item.key);
            holder.itemView.setBackgroundColor(selected ? 0x30008268 : 0x00000000);
            holder.check.setVisibility(selected ? View.VISIBLE : View.GONE);

            holder.itemView.setOnClickListener(v -> {
                if (selectedKeys.contains(item.key)) {
                    selectedKeys.remove(item.key);
                } else {
                    selectedKeys.add(item.key);
                }
                notifyItemChanged(position);
                updateButton();
            });
        }

        @Override
        public int getItemCount() {
            return filteredItems.size();
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            final ImageView avatar;
            final TextView name;
            final TextView account;
            final TextView jid;
            final ImageView check;

            ViewHolder(View itemView) {
                super(itemView);
                avatar = itemView.findViewById(R.id.forward_avatar);
                name = itemView.findViewById(R.id.forward_name);
                account = itemView.findViewById(R.id.forward_account);
                jid = itemView.findViewById(R.id.forward_jid);
                check = itemView.findViewById(R.id.forward_check);
            }
        }
    }

    private void loadAvatar(final Conversation conversation, final ImageView imageView) {
        imageView.setImageBitmap(
                avatarService().get(conversation, (int) (48 * getResources().getDisplayMetrics().density)));
    }

    private void loadAvatar(final Contact contact, final ImageView imageView) {
        imageView.setImageBitmap(
                avatarService().get(contact, (int) (48 * getResources().getDisplayMetrics().density)));
    }
}
