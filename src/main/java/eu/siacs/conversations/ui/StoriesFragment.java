package eu.siacs.conversations.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.MenuProvider;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.snackbar.Snackbar;

import eu.siacs.conversations.BuildConfig;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.utils.AccountUtils;
import eu.siacs.conversations.entities.ContactStories;
import eu.siacs.conversations.ui.adapter.StoriesAdapter;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.manager.StoryManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class StoriesFragment extends XmppFragment {

    private RecyclerView storiesList;
    private LinearLayout emptyState;
    private LinearLayout myStoriesContainer;
    private View storiesDivider;
    private SwipeRefreshLayout swipeRefresh;
    private StoriesAdapter adapter;
    private List<ContactStories> allContactStories = new ArrayList<>();
    private String currentFilter = "";
    private boolean hiddenExpanded = false;
    private Snackbar retrySnackbar;

    private final MenuProvider menuProvider = new MenuProvider() {
        @Override
        public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
            if (isHidden()) return;
            menuInflater.inflate(R.menu.fragment_conversations_overview, menu);
            AccountUtils.showHideMenuItems(menu);
            final MenuItem privacyPolicyMenuItem = menu.findItem(R.id.action_privacy_policy);
            if (privacyPolicyMenuItem != null) {
                privacyPolicyMenuItem.setVisible(
                        BuildConfig.PRIVACY_POLICY != null
                                && QuickConversationsService.isPlayStoreFlavor());
            }
        }

        @Override
        public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
            return false;
        }
    };

    @Override
    public void onViewCreated(@NonNull final View view, @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        requireActivity()
                .addMenuProvider(menuProvider, getViewLifecycleOwner(), Lifecycle.State.RESUMED);
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        final View view = inflater.inflate(R.layout.fragment_stories, container, false);
        swipeRefresh = view.findViewById(R.id.swipe_refresh);
        storiesList = view.findViewById(R.id.stories_list);
        emptyState = view.findViewById(R.id.empty_state);
        myStoriesContainer = view.findViewById(R.id.my_stories_container);
        storiesDivider = view.findViewById(R.id.stories_divider);

        final int screenHeight = getResources().getDisplayMetrics().heightPixels;
        swipeRefresh.setDistanceToTriggerSync(Math.max(48, screenHeight / 8));
        swipeRefresh.setOnRefreshListener(() -> {
            if (getXmppConnectionService() != null) {
                for (final Account account : getXmppConnectionService().getAccounts()) {
                    final Account.State state = account.getStatus();
                    if (state == Account.State.DISABLED || state == Account.State.LOGGED_OUT) continue;
                    try {
                        final var xmppConnection = account.getXmppConnection();
                        if (xmppConnection != null) {
                            xmppConnection.getManager(StoryManager.class).fetchAllContactStoriesBatched();
                        }
                    } catch (final Exception ignored) {
                    }
                }
            }
            refresh();
        });

        storiesList.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new StoriesAdapter(requireXmppActivity());
        storiesList.setAdapter(adapter);

        adapter.setOnStoryClickListener(new StoriesAdapter.OnStoryClickListener() {
            @Override
            public void onStoryClick(final ContactStories contactStories) {
                if (!hasConnectedAccount()) {
                    android.widget.Toast.makeText(requireContext(),
                            R.string.account_status_offline, android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                clearOverviewSearch();
                final Intent intent = new Intent(requireContext(), StoryViewerActivity.class);
                intent.putExtra(StoryViewerActivity.EXTRA_CONTACT_JID,
                        contactStories.getContact().toString());
                // A view-once entry plays only that contact's view-once stories
                // and then closes — no cross-contact cycling. A normal entry
                // cycles through the other normal entries (Recent/Viewed/Hidden),
                // playing only their normal stories.
                final boolean viewOnceGroup = contactStories.hasUnviewedViewOnce();
                intent.putExtra(StoryViewerActivity.EXTRA_VIEW_ONCE_FILTER,
                        viewOnceGroup ? "viewonce" : "normal");
                if (!viewOnceGroup) {
                    final java.util.ArrayList<String> allJids = new java.util.ArrayList<>();
                    for (final var cs : adapter.getItems()) {
                        if (!cs.hasUnviewedViewOnce()) allJids.add(cs.getContact().toString());
                    }
                    intent.putStringArrayListExtra(StoryViewerActivity.EXTRA_ALL_JIDS, allJids);
                }
                startActivity(intent);
            }

            @Override
            public void onStoryLongClick(final ContactStories contactStories) {
                StoriesFragment.this.onStoryLongClick(contactStories);
            }

            @Override
            public void onHiddenSectionToggle() {
                hiddenExpanded = !hiddenExpanded;
                rebuildAdapter();
            }
        });

        return view;
    }

    private static boolean initialStoryFetchDone = false;

    @Override
    public void onBackendConnected() {
        // Hidden section starts collapsed every time the tab is (re-)entered.
        hiddenExpanded = false;
        // Only fetch stories once after app start; after that PubSub handles updates
        if (!initialStoryFetchDone && getXmppConnectionService() != null) {
            initialStoryFetchDone = true;
            for (final Account account : getXmppConnectionService().getAccounts()) {
                if (!account.isEnabled() || !account.isOnlineAndConnected()) continue;
                try {
                    final var xmppConnection = account.getXmppConnection();
                    if (xmppConnection != null) {
                        xmppConnection.getManager(StoryManager.class).fetchAllContactStoriesBatched();
                    }
                } catch (final Exception ignored) {}
            }
        }
        refresh();
    }

    /**
     * Move keyboard focus onto the first story row. Used by the activity when
     * the user navigates to the Stories tab with a hardware keyboard. Returns
     * false when the list is empty or not laid out yet.
     */
    public boolean focusFirstItem() {
        // The "My Story" rows live in myStoriesContainer ABOVE the RecyclerView,
        // so they're the real first item — focus one of them before the list.
        // Without this, Down on the Stories tab reached nothing when there were
        // no contact stories (the list is empty in that case).
        if (myStoriesContainer != null && myStoriesContainer.getVisibility() == View.VISIBLE) {
            for (int i = 0; i < myStoriesContainer.getChildCount(); i++) {
                final View row = myStoriesContainer.getChildAt(i);
                if (row != null && row.getVisibility() == View.VISIBLE && row.isFocusable()) {
                    row.requestFocus();
                    return true;
                }
            }
        }
        if (storiesList == null) {
            return false;
        }
        final RecyclerView.ViewHolder holder = storiesList.findViewHolderForAdapterPosition(0);
        if (holder != null && holder.itemView != null) {
            holder.itemView.requestFocus();
            return true;
        }
        if (adapter != null && adapter.getItemCount() > 0) {
            storiesList.scrollToPosition(0);
            storiesList.post(() -> {
                if (storiesList == null) {
                    return;
                }
                final RecyclerView.ViewHolder h =
                        storiesList.findViewHolderForAdapterPosition(0);
                if (h != null && h.itemView != null) {
                    h.itemView.requestFocus();
                }
            });
            return true;
        }
        return false;
    }

    /** True when {@code view} is this fragment's view or a descendant of it. */
    public boolean containsView(final View view) {
        return isInside(getView(), view);
    }

    /**
     * True when {@code view} is (inside) the very first focusable row — the
     * first visible "My Story" row when present, otherwise the first list item.
     * Used by the activity to hop Up to the search bar at the top of the list.
     */
    public boolean isFirstItemFocused(final View view) {
        if (view == null) {
            return false;
        }
        if (myStoriesContainer != null
                && myStoriesContainer.getVisibility() == View.VISIBLE) {
            final View firstRow = firstFocusableChild(myStoriesContainer);
            if (firstRow != null) {
                return isInside(firstRow, view);
            }
        }
        if (storiesList != null) {
            final View item = storiesList.findContainingItemView(view);
            return item != null && storiesList.getChildAdapterPosition(item) == 0;
        }
        return false;
    }

    /**
     * Move keyboard focus one row in {@code direction} (View.FOCUS_UP /
     * View.FOCUS_DOWN), doing the focus search ourselves so the platform's
     * D-pad navigation "tick" sound never plays — the same trick the chat list
     * uses (ConversationsOverviewFragment.focusAdjacentItem). The key is always
     * consumed (returns true) so focus can't spill onto the tabs/FAB and tick
     * at the top/bottom edges either.
     */
    public boolean moveFocus(final View current, final int direction) {
        if (current == null) {
            return true;
        }
        final View root = getView();
        final View next = current.focusSearch(direction);
        if (next != null && next != current && next.isFocusable()
                && isInside(root, next)) {
            next.requestFocus(direction);
        }
        return true;
    }

    private static View firstFocusableChild(final LinearLayout container) {
        for (int i = 0; i < container.getChildCount(); i++) {
            final View child = container.getChildAt(i);
            if (child != null && child.getVisibility() == View.VISIBLE
                    && child.isFocusable()) {
                return child;
            }
        }
        return null;
    }

    private static boolean isInside(final View ancestor, View view) {
        if (ancestor == null || view == null) {
            return false;
        }
        while (view != null) {
            if (view == ancestor) {
                return true;
            }
            final android.view.ViewParent parent = view.getParent();
            view = (parent instanceof View) ? (View) parent : null;
        }
        return false;
    }

    @Override
    public void onResume() {
        super.onResume();
        // Hidden section re-collapses whenever the user returns to the tab.
        hiddenExpanded = false;
        // Tapping a notification while the story tab is open does
        // `replace(main_fragment, ConversationFragment)`, which detaches this
        // fragment and tears down its view. Pressing back re-attaches and
        // re-creates the view — but nothing repopulates the adapter, so the
        // user sees a blank pane. Refresh on resume rebuilds the list.
        if (getXmppConnectionService() != null) {
            refresh();
        }
    }

    @Override
    void refresh() {
        if (getActivity() == null || getXmppConnectionService() == null || getView() == null) return;
        runOnUiThread(() -> {
            final View root = getView();
            if (root == null) return;
            // When offline, hide other people's stories but keep My Story
            final boolean offline = !hasConnectedAccount();
            if (offline) {
                allContactStories.clear();
                adapter.setItems(java.util.Collections.emptyList());
                emptyState.setVisibility(View.VISIBLE);
                storiesList.setVisibility(View.GONE);
                if (swipeRefresh != null) swipeRefresh.setRefreshing(false);
            }
            final var accounts = getXmppConnectionService().getAccounts();
            final Set<Jid> ownJids = new HashSet<>();

            // Accounts that get a "My Story" row, in stable order.
            final java.util.List<Account> storyAccounts = new java.util.ArrayList<>();
            for (final Account account : accounts) {
                final Account.State state = account.getStatus();
                if (state == Account.State.DISABLED || state == Account.State.LOGGED_OUT) continue;
                storyAccounts.add(account);
                ownJids.add(account.getJid().asBareJid());
            }
            // Reuse the existing row views when the row count is unchanged (the
            // common case on a connect/sync tick). removeAllViews() + re-inflate
            // detaches the focused My Story row and drops D-pad focus to the tab
            // (the "it jumps when something updates" bug); rebinding in place
            // keeps focus put. Only rebuild the structure when the number of
            // rows actually changes.
            if (myStoriesContainer.getChildCount() != storyAccounts.size()) {
                myStoriesContainer.removeAllViews();
                final LayoutInflater inflater = LayoutInflater.from(requireContext());
                for (int i = 0; i < storyAccounts.size(); i++) {
                    myStoriesContainer.addView(inflater.inflate(
                            R.layout.item_my_story_row, myStoriesContainer, false));
                }
            }
            for (int i = 0; i < storyAccounts.size(); i++) {
                bindMyStoryRow(myStoriesContainer.getChildAt(i), storyAccounts.get(i));
            }
            // Hide divider when no account rows are shown
            if (storiesDivider != null) {
                storiesDivider.setVisibility(
                        myStoriesContainer.getChildCount() > 0 ? View.VISIBLE : View.GONE);
            }

            // Load contact stories (skip when offline)
            if (!offline) {
                allContactStories.clear();
                final java.util.LinkedHashMap<Jid, ContactStories> mergedMap = new java.util.LinkedHashMap<>();
                for (final Account account : accounts) {
                    final Account.State acctState = account.getStatus();
                    if (acctState == Account.State.DISABLED || acctState == Account.State.LOGGED_OUT) continue;
                    try {
                        final var xmppConnection = account.getXmppConnection();
                        if (xmppConnection == null) continue;
                        final var storyManager = xmppConnection.getManager(StoryManager.class);
                        for (final ContactStories cs : storyManager.getContactStories()) {
                            final Jid contactJid = cs.getContact();
                            if (ownJids.contains(contactJid)) continue;
                            final ContactStories existing = mergedMap.get(contactJid);
                            if (existing == null) {
                                mergedMap.put(contactJid, cs);
                            } else {
                                existing.mergeFrom(cs);
                            }
                        }
                    } catch (final Exception ignored) {
                    }
                }
                allContactStories.addAll(mergedMap.values());
                rebuildAdapter();
            }
            if (swipeRefresh != null) {
                swipeRefresh.setRefreshing(false);
            }
        });
    }

    private void bindMyStoryRow(final View row, final Account account) {
        final ShapeableImageView avatar = row.findViewById(R.id.my_story_avatar);
        final TextView title = row.findViewById(R.id.my_story_title);
        final TextView subtitle = row.findViewById(R.id.my_story_subtitle);
        final ImageView addBtn = row.findViewById(R.id.my_story_add_btn);
        final ImageView errorIcon = row.findViewById(R.id.my_story_error_icon);

        avatar.setVisibility(View.VISIBLE);
        AvatarWorkerTask.loadAvatar(account, avatar, R.dimen.avatar_on_conversation_overview);

        final var service = getXmppConnectionService();
        int enabledCount = 0;
        for (final Account a : service.getAccounts()) {
            if (a.isEnabled()) enabledCount++;
        }
        if (enabledCount > 1) {
            // Always the full JID here, tinted with its consistent (XEP-0392)
            // color so it matches the account's avatar and the forward badge.
            final String jid = account.getJid().asBareJid().toString();
            title.setText(jid);
            title.setTextColor(eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(jid));
        } else {
            title.setText(R.string.my_story);
            title.setTextColor(MaterialColors.getColor(title,
                    com.google.android.material.R.attr.colorOnSurface, 0xFF1C1B1F));
        }

        final int defaultColor = MaterialColors.getColor(subtitle, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF49454F);
        final int warningColor = MaterialColors.getColor(subtitle, android.R.attr.colorError, 0xFFB00020);
        final boolean isOnline = account.getStatus() == Account.State.ONLINE;
        final boolean isConnecting = account.getStatus() == Account.State.CONNECTING;

        try {
            final var xmppConnection = account.getXmppConnection();
            if (xmppConnection != null) {
                final var storyManager = xmppConnection.getManager(StoryManager.class);
                if (storyManager.isSending()) {
                    subtitle.setText(R.string.story_sending);
                    subtitle.setTextColor(defaultColor);
                    addBtn.setVisibility(View.VISIBLE);
                    errorIcon.setVisibility(View.GONE);
                    dismissRetrySnackbar();
                } else if (storyManager.isFailed()) {
                    if (isConnecting) {
                        subtitle.setText(R.string.story_sending);
                        subtitle.setTextColor(defaultColor);
                    } else if (!isOnline) {
                        final String accountStatus = getString(account.getStatus().getReadableId());
                        subtitle.setText(getString(R.string.story_waiting_to_reconnect, accountStatus));
                        subtitle.setTextColor(warningColor);
                    } else {
                        subtitle.setText(R.string.story_failed);
                        subtitle.setTextColor(warningColor);
                    }
                    addBtn.setVisibility(View.VISIBLE);
                    errorIcon.setVisibility(View.VISIBLE);
                } else if (!isOnline) {
                    final String accountStatus = getString(account.getStatus().getReadableId());
                    final int queuedCount = storyManager.getQueuedCount();
                    if (queuedCount > 0) {
                        subtitle.setText(queuedCount + " waiting to send");
                    } else {
                        subtitle.setText(accountStatus);
                    }
                    subtitle.setTextColor(warningColor);
                    addBtn.setVisibility(View.VISIBLE);
                    errorIcon.setVisibility(View.GONE);
                    dismissRetrySnackbar();
                } else {
                    subtitle.setTextColor(defaultColor);
                    addBtn.setVisibility(View.VISIBLE);
                    errorIcon.setVisibility(View.GONE);
                    dismissRetrySnackbar();
                    final Jid ownJid = account.getJid().asBareJid();
                    final int queuedCount = storyManager.getQueuedCount();
                    if (queuedCount > 0) {
                        subtitle.setText(queuedCount + " waiting to send");
                        subtitle.setTextColor(warningColor);
                    } else if (storyManager.hasActiveStories(ownJid)) {
                        final var ownStories = storyManager.getStoriesFor(ownJid);
                        if (ownStories != null) {
                            subtitle.setText(
                                    ownStories.getActiveStories().size() + " story updates");
                        }
                    } else {
                        subtitle.setText(R.string.story_tap_to_add);
                    }
                }
            } else {
                // No connection object at all — show account status
                final String accountStatus = getString(account.getStatus().getReadableId());
                subtitle.setText(accountStatus);
                subtitle.setTextColor(warningColor);
                addBtn.setVisibility(View.GONE);
                errorIcon.setVisibility(View.GONE);
            }
        } catch (final Exception ignored) {
        }

        row.setOnClickListener(v -> onMyStoryClick(account));
        // Keyboard: Space opens my story if I have one (else create); Enter
        // always opens the create-new-story chooser.
        row.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) {
                return false;
            }
            if (keyCode == android.view.KeyEvent.KEYCODE_SPACE) {
                onMyStoryClick(account);
                return true;
            }
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER
                    || keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER) {
                showStoryChoiceDialog(account);
                return true;
            }
            return false;
        });
        row.setOnLongClickListener(v -> {
            onMyStoryLongClick(account);
            return true;
        });
        avatar.setOnClickListener(v -> showStoryChoiceDialog(account));
        addBtn.setOnClickListener(v -> showStoryChoiceDialog(account));
    }

    public void dismissRetrySnackbar() {
        if (retrySnackbar != null && retrySnackbar.isShownOrQueued()) {
            retrySnackbar.dismiss();
        }
        retrySnackbar = null;
    }

    public void filterStories(final String query) {
        currentFilter = query == null ? "" : query;
        if (adapter == null) return;
        rebuildAdapter();
    }

    /**
     * Partition the (filtered) contact stories into Recent / Viewed / Hidden
     * sections and push the resulting header+row list into the adapter.
     */
    private void rebuildAdapter() {
        if (adapter == null) return;
        final List<ContactStories> filtered = applyFilter(allContactStories, currentFilter);
        final StoryManager storyManager = anyStoryManager();
        final List<ContactStories> viewOnce = new ArrayList<>();
        final List<ContactStories> recent = new ArrayList<>();
        final List<ContactStories> viewed = new ArrayList<>();
        final List<ContactStories> hidden = new ArrayList<>();
        for (final ContactStories cs : filtered) {
            if (storyManager != null && storyManager.isContactHidden(cs.getContact())) {
                hidden.add(cs);
                continue;
            }
            // Split a contact's view-once and normal stories into separate
            // entries so the two kinds never share a row.
            final ContactStories vo = subsetOf(cs, true);
            final ContactStories normal = subsetOf(cs, false);
            if (vo != null) viewOnce.add(vo);
            if (normal != null) {
                if (normal.hasUnviewed()) recent.add(normal);
                else viewed.add(normal);
            }
        }
        // One-time view / Recent / Viewed: newest story first.
        final java.util.Comparator<ContactStories> byTime =
                (a, b) -> Long.compare(b.getLatestTimestamp(), a.getLatestTimestamp());
        java.util.Collections.sort(viewOnce, byTime);
        java.util.Collections.sort(recent, byTime);
        java.util.Collections.sort(viewed, byTime);
        // Hidden: unviewed first, then newest first (matches the flat-list sort).
        java.util.Collections.sort(hidden, (a, b) -> {
            if (a.hasUnviewed() != b.hasUnviewed()) {
                return a.hasUnviewed() ? -1 : 1;
            }
            return Long.compare(b.getLatestTimestamp(), a.getLatestTimestamp());
        });

        final List<Object> display = new ArrayList<>();
        if (!viewOnce.isEmpty()) {
            display.add(new StoriesAdapter.StorySection(
                    StoriesAdapter.SectionKind.VIEW_ONCE, viewOnce.size(), false));
            display.addAll(viewOnce);
        }
        if (!recent.isEmpty()) {
            display.add(new StoriesAdapter.StorySection(
                    StoriesAdapter.SectionKind.RECENT, recent.size(), false));
            display.addAll(recent);
        }
        if (!viewed.isEmpty()) {
            display.add(new StoriesAdapter.StorySection(
                    StoriesAdapter.SectionKind.VIEWED, viewed.size(), false));
            display.addAll(viewed);
        }
        if (!hidden.isEmpty()) {
            display.add(new StoriesAdapter.StorySection(
                    StoriesAdapter.SectionKind.HIDDEN, hidden.size(), !hiddenExpanded));
            if (hiddenExpanded) {
                display.addAll(hidden);
            }
        }
        // setItems() does a notifyDataSetChanged, which detaches the focused
        // story row and lets the framework snap keyboard focus to whatever now
        // sits at the old position (the "highlight jumps when stories update"
        // bug). Capture the focused row's identity first, then re-pin focus to
        // that same row at its new position — mirrors the chat list
        // (ConversationsOverviewFragment.restoreRowFocus).
        final String focusKey = focusedStoryItemKey();
        adapter.setItems(display);
        final boolean empty = display.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        storiesList.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (focusKey != null) {
            restoreStoryItemFocus(focusKey, 0);
        }
    }

    /**
     * Identity of the story row that currently holds keyboard focus, or null
     * when focus isn't on a list row (e.g. it's on a My Story row above the
     * list, the search field, or nowhere) — in which case we must not disturb
     * it.
     */
    private String focusedStoryItemKey() {
        if (storiesList == null || adapter == null) {
            return null;
        }
        final View focused = storiesList.findFocus();
        if (focused == null) {
            return null;
        }
        final View item = storiesList.findContainingItemView(focused);
        if (item == null) {
            return null;
        }
        final int pos = storiesList.getChildAdapterPosition(item);
        return adapter.itemKeyAt(pos);
    }

    /**
     * Re-focus the row whose identity is {@code key} after a rebind, retrying
     * across a few layout passes. notifyDataSetChanged drops focus and the
     * framework recovers it by position, so we re-resolve by identity each
     * attempt and pull focus back. The row may not be laid out on the first
     * post (rebind pending, or it scrolled off in the reorder), hence the retry
     * plus one scroll-into-view nudge.
     */
    private void restoreStoryItemFocus(final String key, final int attempt) {
        if (storiesList == null || adapter == null) {
            return;
        }
        final int target = adapter.positionOfKey(key);
        if (target == RecyclerView.NO_POSITION) {
            // Row is gone (viewed/hidden/removed in this same update) — leave
            // focus wherever the framework put it rather than guessing.
            return;
        }
        final RecyclerView.ViewHolder vh = storiesList.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView != null) {
            if (!vh.itemView.hasFocus()) {
                vh.itemView.requestFocus();
            }
            return;
        }
        if (attempt >= 4) {
            return;
        }
        if (attempt == 1) {
            // Still not laid out after the first retry — it likely scrolled out
            // of view in the reorder; bring it back before trying again.
            storiesList.scrollToPosition(target);
        }
        storiesList.post(() -> restoreStoryItemFocus(key, attempt + 1));
    }

    /** Build a view of a contact's stories containing only their view-once
     *  (still-unviewed) items, or only their normal items — so a contact with a
     *  mix appears as two separate rows. Returns null if the subset is empty. */
    private ContactStories subsetOf(final ContactStories cs, final boolean viewOnce) {
        final ContactStories out = new ContactStories(cs.getContact());
        for (final eu.siacs.conversations.entities.StoryItem item : cs.getStories()) {
            if (item.isExpired()) continue;
            final boolean keep = viewOnce
                    ? (item.isViewOnce() && !item.isViewed())
                    : !item.isViewOnce();
            if (keep) out.addStory(item);
        }
        return out.hasActiveStories() ? out : null;
    }

    /** Any usable StoryManager — hidden state is global, so any account's works. */
    private StoryManager anyStoryManager() {
        if (getXmppConnectionService() == null) return null;
        for (final Account account : getXmppConnectionService().getAccounts()) {
            final Account.State state = account.getStatus();
            if (state == Account.State.DISABLED || state == Account.State.LOGGED_OUT) continue;
            try {
                final var xmppConnection = account.getXmppConnection();
                if (xmppConnection != null) {
                    return xmppConnection.getManager(StoryManager.class);
                }
            } catch (final Exception ignored) {
            }
        }
        return null;
    }

    private String resolveDisplayName(final Jid jid) {
        if (getXmppConnectionService() == null) return jid.asBareJid().toString();
        for (final Account account : getXmppConnectionService().getAccounts()) {
            if (!account.isEnabled()) continue;
            final var contact = account.getRoster().getContact(jid);
            if (contact != null && contact.showInRoster()) {
                return contact.getDisplayName();
            }
        }
        return jid.asBareJid().toString();
    }

    private void onStoryLongClick(final ContactStories contactStories) {
        final StoryManager storyManager = anyStoryManager();
        if (storyManager == null) return;
        final Jid jid = contactStories.getContact();
        final String name = resolveDisplayName(jid);
        if (storyManager.isContactHidden(jid)) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.unhide_stories_title)
                    .setMessage(getString(R.string.unhide_stories_message, name))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.unhide, (dialog, which) -> {
                        storyManager.unhideContact(jid);
                        refresh();
                    })
                    .show();
        } else {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.hide_stories_title)
                    .setMessage(getString(R.string.hide_stories_message, name))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.hide, (dialog, which) -> {
                        storyManager.hideContact(jid);
                        refresh();
                    })
                    .show();
        }
    }

    private List<ContactStories> applyFilter(final List<ContactStories> stories, final String query) {
        if (query == null || query.isEmpty()) return stories;
        final String needle = query.toLowerCase(java.util.Locale.ROOT);
        final List<ContactStories> result = new ArrayList<>();
        for (final ContactStories cs : stories) {
            final String jidStr = cs.getContact().toString().toLowerCase(java.util.Locale.ROOT);
            if (jidStr.contains(needle)) {
                result.add(cs);
                continue;
            }
            if (getXmppConnectionService() != null) {
                for (final Account account : getXmppConnectionService().getAccounts()) {
                    final var contact = account.getRoster().getContact(cs.getContact());
                    final String displayName = contact.getDisplayName();
                    if (displayName != null && displayName.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                        result.add(cs);
                        break;
                    }
                }
            }
        }
        return result;
    }

    private void onMyStoryClick(final Account account) {
        if (getXmppConnectionService() == null) return;
        try {
            final var xmppConnection = account.getXmppConnection();
            if (xmppConnection == null) return;
            final var storyManager = xmppConnection.getManager(StoryManager.class);
            if (storyManager.isFailed()) {
                final String reason = storyManager.getFailedReason();
                final String message = reason != null && !reason.isEmpty()
                        ? getString(R.string.story_failed_dialog) + "\n\n" + reason
                        : getString(R.string.story_failed_dialog);
                new MaterialAlertDialogBuilder(requireContext())
                        .setMessage(message)
                        .setPositiveButton(R.string.retry, (dialog, which) -> {
                            storyManager.retry();
                        })
                        .setNegativeButton(R.string.discard, (dialog, which) -> {
                            storyManager.clearFailed();
                            refresh();
                        })
                        .show();
                return;
            }
            final Jid ownJid = account.getJid().asBareJid();
            if (storyManager.hasActiveStories(ownJid)) {
                clearOverviewSearch();
                final Intent intent = new Intent(requireContext(), StoryViewerActivity.class);
                intent.putExtra(StoryViewerActivity.EXTRA_CONTACT_JID, ownJid.toString());
                startActivity(intent);
            } else {
                showStoryChoiceDialog(account);
            }
        } catch (final Exception ignored) {
        }
    }

    private void onMyStoryLongClick(final Account account) {
        if (getXmppConnectionService() == null) return;
        try {
            final var xmppConnection = account.getXmppConnection();
            if (xmppConnection == null) return;
            final var storyManager = xmppConnection.getManager(StoryManager.class);
            if (storyManager.isFailed()) {
                final String reason = storyManager.getFailedReason();
                final String debugInfo = reason != null && !reason.isEmpty()
                        ? reason : getString(R.string.story_failed_dialog);
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.story_failed)
                        .setMessage(debugInfo)
                        .setPositiveButton(R.string.copy, (dialog, which) -> {
                            final android.content.ClipboardManager clipboard =
                                    (android.content.ClipboardManager) requireContext()
                                            .getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                        android.content.ClipData.newPlainText("error", debugInfo));
                                Toast.makeText(requireContext(), R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton(R.string.close, null)
                        .show();
            }
        } catch (final Exception ignored) {
        }
    }

    private void showStoryChoiceDialog(final Account account) {
        final Intent intent = new Intent(requireContext(), StoryShareActivity.class);
        intent.putExtra(StoryShareActivity.EXTRA_ACCOUNT, account.getJid().asBareJid().toString());
        startActivity(intent);
    }

    private boolean hasConnectedAccount() {
        final var activity = (XmppActivity) requireActivity();
        if (activity.xmppConnectionService == null) return false;
        for (final var account : activity.xmppConnectionService.getAccounts()) {
            if (account.isOnlineAndConnected()) return true;
        }
        return false;
    }

    /** Reset the host activity's search bar before navigating into a story. */
    private void clearOverviewSearch() {
        final var activity = getActivity();
        if (activity instanceof ConversationsActivity ca) {
            ca.clearSearch();
        }
    }
}
