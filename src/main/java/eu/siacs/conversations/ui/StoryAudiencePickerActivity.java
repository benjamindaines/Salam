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

import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityForwardBinding;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.xmpp.Jid;

public class StoryAudiencePickerActivity extends XmppActivity {

    public static final String EXTRA_PICKER_TITLE = "picker_title";
    public static final String EXTRA_PRESELECTED_JIDS = "preselected_jids";
    public static final String EXTRA_SELECTED_JIDS = "selected_jids";
    public static final String EXTRA_ACCOUNT = "account";

    private ActivityForwardBinding binding;
    private PickerAdapter adapter;
    private final List<PickerItem> allItems = new ArrayList<>();
    private final List<PickerItem> filteredItems = new ArrayList<>();
    private final Set<String> selectedJids = new HashSet<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = DataBindingUtil.setContentView(this, R.layout.activity_forward);
        setSupportActionBar(binding.toolbar);
        final String title = getIntent().getStringExtra(EXTRA_PICKER_TITLE);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(title != null ? title : getString(R.string.story_audience_select_title));
        }
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });

        final ArrayList<String> preselected = getIntent().getStringArrayListExtra(EXTRA_PRESELECTED_JIDS);
        if (preselected != null) {
            selectedJids.addAll(preselected);
        }

        adapter = new PickerAdapter();
        binding.conversationList.setLayoutManager(
                new LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false));
        binding.conversationList.setAdapter(adapter);

        binding.forwardButton.setOnClickListener(v -> {
            final Intent data = new Intent();
            data.putStringArrayListExtra(EXTRA_SELECTED_JIDS, new ArrayList<>(selectedJids));
            setResult(RESULT_OK, data);
            finish();
        });

        // Down out of the search field drops into the list.
        binding.searchInput.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                focusFirstItem();
                eu.siacs.conversations.ui.util.NavigationSound.play(
                        this, android.view.View.FOCUS_DOWN);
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
        // when the picker is opened via the keyboard (Enter/Space), where the
        // framework would otherwise auto-focus the first list row.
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
        // Type anywhere → focus the search field and seed the character.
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
                    final Editable t = binding.searchInput.getText();
                    binding.searchInput.setSelection(t != null ? t.length() : 0);
                }
                // We move focus ourselves and consume the key, so play the
                // navigation tick ourselves (gated by the master switch).
                eu.siacs.conversations.ui.util.NavigationSound.play(
                        this, android.view.View.FOCUS_UP);
                return true;
            }
            focusItemAt(pos - 1);
            eu.siacs.conversations.ui.util.NavigationSound.play(
                    this, android.view.View.FOCUS_UP);
            return true;
        }
        if (pos < adapter.getItemCount() - 1) {
            focusItemAt(pos + 1);
            eu.siacs.conversations.ui.util.NavigationSound.play(
                    this, android.view.View.FOCUS_DOWN);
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
        final Editable text = binding.searchInput.getText();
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

    private void focusFirstItem() {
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
        final Set<String> seenJids = new HashSet<>();
        // Scope to the story's account — a story is posted from one account, so
        // its audience must only contain that account's contacts (not contacts
        // from other logged-in accounts).
        final String accountJid = getIntent().getStringExtra(EXTRA_ACCOUNT);
        for (final var account : xmppConnectionService.getAccounts()) {
            if (!account.isEnabled()) continue;
            if (accountJid != null
                    && !account.getJid().asBareJid().toString().equals(accountJid)) {
                continue;
            }
            for (final var contact : account.getRoster().getContacts()) {
                // Roster.getContacts() returns every Contact ever seen,
                // including ones that were deleted but linger in memory until
                // the server confirms removal. mutualPresenceSubscription()
                // alone isn't enough — gate on showInContactList() too.
                if (!contact.showInContactList()) continue;
                if (!contact.mutualPresenceSubscription()) continue;
                final String jid = contact.getAddress().asBareJid().toString();
                if (seenJids.contains(jid)) continue;
                seenJids.add(jid);
                allItems.add(new PickerItem(jid, contact.getDisplayName(), account));
            }
        }
        java.util.Collections.sort(allItems, (a, b) ->
                a.name.compareToIgnoreCase(b.name));
        filter("");
        updateButton();
    }

    private void filter(String query) {
        filteredItems.clear();
        for (final PickerItem item : allItems) {
            if (query.isEmpty() || item.name.toLowerCase().contains(query)
                    || item.jid.toLowerCase().contains(query)) {
                filteredItems.add(item);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void updateButton() {
        binding.forwardButton.setVisibility(View.VISIBLE);
        if (selectedJids.isEmpty()) {
            binding.forwardButton.setText(R.string.done);
        } else {
            binding.forwardButton.setText(getString(R.string.done) + " (" + selectedJids.size() + ")");
        }
    }

    @Override
    protected void refreshUiReal() {}

    private static class PickerItem {
        final String jid;
        final String name;
        final eu.siacs.conversations.entities.Account account;

        PickerItem(String jid, String name, eu.siacs.conversations.entities.Account account) {
            this.jid = jid;
            this.name = name;
            this.account = account;
        }
    }

    private class PickerAdapter extends RecyclerView.Adapter<PickerAdapter.ViewHolder> {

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
            final PickerItem item = filteredItems.get(position);
            holder.name.setText(item.name);
            holder.jid.setText(item.jid);

            final Contact contact = item.account.getRoster().getContact(Jid.of(item.jid));
            if (contact != null) {
                holder.avatar.setImageBitmap(avatarService().get(contact,
                        (int) (48 * getResources().getDisplayMetrics().density)));
            } else {
                holder.avatar.setImageDrawable(null);
            }

            final boolean selected = selectedJids.contains(item.jid);
            holder.itemView.setBackgroundColor(selected ? 0x30008268 : 0x00000000);
            holder.check.setVisibility(selected ? View.VISIBLE : View.GONE);

            holder.itemView.setOnClickListener(v -> {
                if (selectedJids.contains(item.jid)) {
                    selectedJids.remove(item.jid);
                } else {
                    selectedJids.add(item.jid);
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
            final TextView jid;
            final ImageView check;

            ViewHolder(View itemView) {
                super(itemView);
                avatar = itemView.findViewById(R.id.forward_avatar);
                name = itemView.findViewById(R.id.forward_name);
                jid = itemView.findViewById(R.id.forward_jid);
                check = itemView.findViewById(R.id.forward_check);
            }
        }
    }
}
