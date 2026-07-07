/*
 * Copyright (c) 2018, Daniel Gultsch All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification,
 * are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 * list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 * this list of conditions and the following disclaimer in the documentation and/or
 * other materials provided with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors
 * may be used to endorse or promote products derived from this software without
 * specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
 * ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

package eu.siacs.conversations.ui;

import static eu.siacs.conversations.ui.util.SoftKeyboardUtils.hideSoftKeyboard;
import static eu.siacs.conversations.ui.util.SoftKeyboardUtils.showKeyboard;

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.ContextMenu;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.EditText;
import androidx.databinding.DataBindingUtil;
import com.google.android.material.color.MaterialColors;
import com.google.common.base.Strings;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivitySearchBinding;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.MessageSearchTask;
import eu.siacs.conversations.ui.adapter.MessageAdapter;
import eu.siacs.conversations.ui.interfaces.OnSearchResultsAvailable;
import eu.siacs.conversations.ui.util.ChangeWatcher;
import eu.siacs.conversations.ui.util.DateSeparator;
import eu.siacs.conversations.ui.util.ListViewUtils;
import eu.siacs.conversations.ui.util.PendingItem;
import eu.siacs.conversations.ui.util.ShareUtil;
import eu.siacs.conversations.utils.FtsUtils;
import eu.siacs.conversations.utils.MessageUtils;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

public class SearchActivity extends XmppActivity
        implements TextWatcher, OnSearchResultsAvailable, MessageAdapter.OnContactPictureClicked {

    public static final String EXTRA_SEARCH_TERM = "search-term";
    public static final String EXTRA_CONVERSATION_UUID = "uuid";
    // Persistent search "session" across the navigate-to-message
    // round-trip and across multiple openings of SearchActivity within
    // the same context. Same query → restored, same scroll position →
    // restored, same chat-UUID scope → matched. Cleared by
    // ConversationsActivity at session-boundary events (closing the
    // origin chat, opening a different chat from outside the search
    // flow). See plan in plans/squishy-foraging-parasol.md.
    private static int sLastScrollPosition = -1;
    private static int sLastScrollOffset = 0;
    private static String sLastQuery;
    // The conversation UUID this search session belongs to — null when
    // the session was opened from the chat list / overview. The next
    // SearchActivity instance only restores state when its launch
    // context matches this value.
    private static String sOriginConversationUuid;
    /** Called by ConversationsActivity right before launching SearchActivity. */
    public static void setNextOriginConversationUuid(final String uuid) {
        sOriginConversationUuid = uuid;
    }
    /** Read-only view of the session context for ConversationsActivity. */
    public static String getSessionContextUuid() {
        return sOriginConversationUuid;
    }
    /**
     * Wipe everything about the search session. Called by
     * ConversationsActivity when the user leaves the session context
     * (closes the origin chat, opens a different chat without going
     * through a search jump).
     */
    public static void clearSession() {
        sLastScrollPosition = -1;
        sLastScrollOffset = 0;
        sLastQuery = null;
        sOriginConversationUuid = null;
    }

    private ActivitySearchBinding binding;
    private MessageAdapter messageListAdapter;
    private final List<Message> messages = new ArrayList<>();
    private WeakReference<Message> selectedMessageReference = new WeakReference<>(null);
    private String uuid;
    private final ChangeWatcher<List<String>> currentSearch = new ChangeWatcher<>();
    private final PendingItem<String> pendingSearchTerm = new PendingItem<>();
    private final PendingItem<List<String>> pendingSearch = new PendingItem<>();
    // Set when onCreate has pre-filled the session's saved query; tells
    // onSearchResultsAvailable to restore the saved scroll position
    // exactly once for this activity instance (subsequent results
    // re-renders should not snap the user back if they've scrolled).
    private boolean pendingScrollRestore = false;
    // Set by navigateBackToOrigin so onPause doesn't re-save the session
    // we just intentionally cleared.
    private boolean sessionClearedThisInstance = false;

    @Override
    public void onCreate(final Bundle bundle) {
        final Intent intent = getIntent();
        this.uuid =
                intent == null
                        ? null
                        : Strings.emptyToNull(intent.getStringExtra(EXTRA_CONVERSATION_UUID));
        // Pull the seed search term from either the savedState bundle
        // (normal recreate after rotation, etc.) or the launching intent
        // (when ConversationsActivity reopens us to fulfil the
        // back-to-search flow after a search-result jump).
        String searchTerm = bundle == null ? null : bundle.getString(EXTRA_SEARCH_TERM);
        if (searchTerm == null && intent != null) {
            searchTerm = Strings.emptyToNull(intent.getStringExtra(EXTRA_SEARCH_TERM));
        }
        // Session restore: if a saved session exists for the same launch
        // context (overview vs scoped-to-chat), seed the query/scroll
        // from that session so re-opening search picks up where the user
        // left off. Different context → ignore the session (treated as
        // fresh search) — the explicit clearSession from
        // ConversationsActivity handles the clearing semantics.
        if (searchTerm == null
                && java.util.Objects.equals(sOriginConversationUuid, this.uuid)
                && sLastQuery != null && !sLastQuery.isEmpty()) {
            searchTerm = sLastQuery;
        }
        if (searchTerm != null) {
            pendingSearchTerm.push(searchTerm);
        }
        // Pending scroll restore applies whenever this instance was
        // launched in a context that has a saved session — regardless
        // of whether the query came from the session, the intent, or
        // savedInstanceState. (The previous gate only fired in the
        // pure-session branch, so back-to-search via EXTRA_SEARCH_TERM
        // would re-search but never restore the scroll position.)
        if (java.util.Objects.equals(sOriginConversationUuid, this.uuid)
                && sLastScrollPosition >= 0) {
            pendingScrollRestore = true;
        }
        // Anchor the session context for this instance. setNext... may
        // have already set it from ConversationsActivity; this is a
        // belt-and-suspenders that also covers the back-to-search relaunch.
        sOriginConversationUuid = this.uuid;
        super.onCreate(bundle);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_search);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        setSupportActionBar(this.binding.toolbar);
        configureActionBar(getSupportActionBar());
        // Back from SearchActivity should return the user to wherever
        // they were when they *originally* opened search — not to the
        // highlighted chat the search jump produced. The origin chat
        // UUID is stashed in sOriginConversationUuid by
        // ConversationsActivity at launch time; null = overview.
        getOnBackPressedDispatcher().addCallback(
                this,
                new androidx.activity.OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        // First Back drops a highlighted result back to the search
                        // field; a second Back then leaves the screen.
                        if (messageListAdapter != null
                                && messageListAdapter.getNavSelectedUuid() != null) {
                            final EditText field = findViewById(R.id.search_field);
                            if (field != null) field.requestFocus();
                            messageListAdapter.setNavSelectedUuid(null);
                            messageListAdapter.notifyDataSetChanged();
                            return;
                        }
                        navigateBackToOrigin();
                    }
                });
        this.messageListAdapter = new MessageAdapter(this, this.messages, uuid == null);
        this.messageListAdapter.setForceShowAvatars(true);
        this.messageListAdapter.updatePreferences();
        this.messageListAdapter.setOnContactPictureClicked(this);
        this.binding.searchResults.setAdapter(messageListAdapter);
        // Apply wallpaper to container — ListView stays transparent so it shows through
        applyChatWallpaper(this.binding.searchResultsContainer);
        this.binding.searchResults.setCacheColorHint(android.graphics.Color.TRANSPARENT);
        registerForContextMenu(this.binding.searchResults);
        // Tapping a result bubble highlights it (clear of the date pill); Enter /
        // j then opens it in the chat. Wired via the adapter because the bubble
        // layout swallows the ListView's own row click.
        this.messageListAdapter.setOnMessageBoxClicked(message -> {
            // Same master switch as the chat's tap-to-select: when off, a tap
            // doesn't toggle the result highlight (keyboard Enter / j still opens
            // the highlighted result).
            if (!new eu.siacs.conversations.AppSettings(this).isTapToSelectBubble()) {
                return;
            }
            final int pos = messages.indexOf(message);
            if (!isSelectableResult(pos)) return;
            if (message.getUuid().equals(messageListAdapter.getNavSelectedUuid())) {
                // Tap the already-highlighted result again → unhighlight it.
                messageListAdapter.setNavSelectedUuid(null);
                messageListAdapter.notifyDataSetChanged();
            } else {
                selectResultAt(pos);
            }
        });
        // Floating date pill (same one the chat view uses): styled like a date
        // separator and updated as the results scroll. The result list carries
        // the same BODY_DATE_SEPARATOR rows (DateSeparator.addAll), so the chat's
        // sticky-header push/merge logic ports directly.
        MessageAdapter.applyDatePillBackground(
                this.binding.dateHeaderPill, this.messageListAdapter.isColorfulChatBubbles());
        this.binding.searchResults.setOnScrollListener(
                new android.widget.AbsListView.OnScrollListener() {
                    @Override
                    public void onScrollStateChanged(
                            final android.widget.AbsListView view, final int scrollState) {
                        // User started dragging the list → drop a lingering
                        // keyboard highlight (it shouldn't stay stuck mid-scroll).
                        // Gated on TOUCH_SCROLL so programmatic scrolls from
                        // selectResultAt() don't clear the highlight we just set.
                        if (scrollState == android.widget.AbsListView.OnScrollListener
                                        .SCROLL_STATE_TOUCH_SCROLL
                                && messageListAdapter != null
                                && messageListAdapter.getNavSelectedUuid() != null) {
                            messageListAdapter.setNavSelectedUuid(null);
                            messageListAdapter.notifyDataSetChanged();
                        }
                    }

                    @Override
                    public void onScroll(
                            final android.widget.AbsListView view,
                            final int firstVisibleItem,
                            final int visibleItemCount,
                            final int totalItemCount) {
                        updateDatePill();
                    }
                });
    }

    /** Floating date pill for the search results — a port of
     *  ConversationFragment.updateDateHeaderPill(): the pill shows the date of
     *  the row crossing the pill line, hidden for "today", and the next date
     *  separator below the line pushes the outgoing pill up so it never
     *  double-stacks with an inline separator. */
    private void updateDatePill() {
        if (binding == null) return;
        final android.widget.ListView list = binding.searchResults;
        final android.widget.TextView pill = binding.dateHeaderPill;
        if (list == null || pill == null) return;
        final float density = getResources().getDisplayMetrics().density;
        final int restTop = (int) (8 * density);
        final int measuredH = pill.getHeight();
        final int pillH = measuredH > 0 ? measuredH : (int) (28 * density);
        final int gap = (int) (4 * density);
        final int first = list.getFirstVisiblePosition();
        final int childCount = list.getChildCount();

        Message lineMessage = null;
        int pushAmount = 0;
        for (int i = 0; i < childCount; i++) {
            final android.view.View child = list.getChildAt(i);
            if (child == null) continue;
            final int pos = first + i;
            if (pos < 0 || pos >= messages.size()) continue;
            final Message m = messages.get(pos);
            if (lineMessage == null && child.getBottom() > restTop) {
                lineMessage = m;
            }
            if (MessageAdapter.BODY_DATE_SEPARATOR.equals(m.getBody())) {
                final int childTop = child.getTop();
                if (childTop > restTop && pushAmount == 0 && childTop < restTop + pillH + gap) {
                    pushAmount = restTop + pillH + gap - childTop;
                }
            }
        }

        final CharSequence label = lineMessage == null
                ? null
                : MessageAdapter.getDateLabel(this, lineMessage.getTimeSent());
        final boolean showPill =
                label != null && !getString(R.string.today).contentEquals(label);

        for (int i = 0; i < childCount; i++) {
            final android.view.View child = list.getChildAt(i);
            if (child == null) continue;
            final int pos = first + i;
            if (pos < 0 || pos >= messages.size()) continue;
            final Message m = messages.get(pos);
            if (!MessageAdapter.BODY_DATE_SEPARATOR.equals(m.getBody())) continue;
            final boolean merged = showPill && child.getTop() <= restTop;
            child.setVisibility(merged
                    ? android.view.View.INVISIBLE
                    : android.view.View.VISIBLE);
        }

        if (!showPill) {
            pill.setTranslationY(0f);
            pill.setVisibility(android.view.View.GONE);
            return;
        }
        pill.setText(label);
        pill.setTranslationY(-pushAmount);
        pill.setVisibility(android.view.View.VISIBLE);
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        getMenuInflater().inflate(R.menu.activity_search, menu);
        final MenuItem searchActionMenuItem = menu.findItem(R.id.action_search);
        final EditText searchField =
                searchActionMenuItem.getActionView().findViewById(R.id.search_field);
        final String term = pendingSearchTerm.pop();
        if (term != null) {
            searchField.append(term);
            final List<String> searchTerm = FtsUtils.parse(term);
            if (xmppConnectionService != null) {
                if (currentSearch.watch(searchTerm)) {
                    xmppConnectionService.search(searchTerm, uuid, this);
                }
            } else {
                pendingSearch.push(searchTerm);
            }
        }
        searchField.addTextChangedListener(this);
        searchField.setHint(R.string.search_messages);
        searchField.setContentDescription(getString(R.string.search_messages));
        searchField.setInputType(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE);
        if (term == null) {
            // Opened with no query: show the magnifier empty state straight away
            // (same as after the user clears the text), not the bare wallpaper —
            // the TextWatcher only fires once text changes, so set it explicitly.
            changeBackground(false, false);
            showKeyboard(searchField);
        }
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public void onCreateContextMenu(
            final ContextMenu menu, final View v, ContextMenu.ContextMenuInfo menuInfo) {
        v.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0));
        AdapterView.AdapterContextMenuInfo acmi = (AdapterView.AdapterContextMenuInfo) menuInfo;
        final Message message = this.messages.get(acmi.position);
        this.selectedMessageReference = new WeakReference<>(message);
        getMenuInflater().inflate(R.menu.search_result_context, menu);
        final MenuItem copy = menu.findItem(R.id.copy_message);
        final MenuItem quote = menu.findItem(R.id.quote_message);
        if (message.isGeoUri()) {
            copy.setVisible(false);
            quote.setVisible(false);
        }
        final int status = message.getStatus();
        if (status != Message.STATUS_RECEIVED
                && status != Message.STATUS_SEND
                && status != Message.STATUS_SEND_RECEIVED
                && status != Message.STATUS_SEND_DISPLAYED) {
            quote.setVisible(false);
        }
        super.onCreateContextMenu(menu, v, menuInfo);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            hideSoftKeyboard(this);
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        final Message message = selectedMessageReference.get();
        if (message != null) {
            final int itemId = item.getItemId();
            if (itemId == R.id.open_conversation) {
                navigateToMessage(message);
                return true;
            } else if (itemId == R.id.share_with) {
                ShareUtil.share(this, message);
                return true;
            } else if (itemId == R.id.copy_message) {
                ShareUtil.copyToClipboard(this, message);
                return true;
            } else if (itemId == R.id.quote_message) {
                quote(message);
                return true;
            }
        }
        return super.onContextItemSelected(item);
    }

    /**
     * Hardware-keyboard navigation of the results: Down from the search field
     * drops into the list; Up/Down move the highlight (skipping date
     * separators) and Up past the top returns to the search field; j = jump to
     * chat, c = copy, r = reply (quote) — gated to the same availability as the
     * long-press menu. Typing in the search field is left untouched.
     */
    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && binding != null) {
            final EditText field = findViewById(R.id.search_field);
            final boolean searchFocused = field != null && field.hasFocus();
            final int kc = event.getKeyCode();
            // Arrow scrolling through results is gated by the keyboard-shortcuts
            // switch (Enter-to-open below is not).
            final boolean shortcuts =
                    new eu.siacs.conversations.AppSettings(this).isKeyboardShortcuts();
            // Enter / center on a highlighted result (incl. one set by a tap)
            // opens it in the chat — regardless of where focus currently sits.
            if ((kc == android.view.KeyEvent.KEYCODE_ENTER
                            || kc == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
                            || kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER)
                    && currentHighlightedPos() >= 0) {
                final Message m = selectedResultMessage();
                if (m != null) {
                    navigateToMessage(m);
                    return true;
                }
            }
            if (searchFocused) {
                // Bar is at the bottom with results above it, so Up moves from
                // the field up into the bubbles (Down would leave toward nothing).
                if (shortcuts
                        && kc == android.view.KeyEvent.KEYCODE_DPAD_UP
                        && nextSelectableResult(messages.size(), -1) >= 0) {
                    focusFirstResult();
                    return true;
                }
            } else {
                switch (kc) {
                    case android.view.KeyEvent.KEYCODE_DPAD_UP:
                        if (!shortcuts) break;
                        moveResultSelection(-1);
                        return true;
                    case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                        if (!shortcuts) break;
                        moveResultSelection(1);
                        return true;
                    case android.view.KeyEvent.KEYCODE_J: {
                        if (!new eu.siacs.conversations.AppSettings(this)
                                .isKeyboardShortcuts()) break;
                        final Message m = selectedResultMessage();
                        if (m != null) navigateToMessage(m);
                        return true;
                    }
                    case android.view.KeyEvent.KEYCODE_C: {
                        if (!new eu.siacs.conversations.AppSettings(this)
                                .isKeyboardShortcuts()) break;
                        final Message m = selectedResultMessage();
                        if (m != null && !m.isGeoUri()) ShareUtil.copyToClipboard(this, m);
                        return true;
                    }
                    case android.view.KeyEvent.KEYCODE_R: {
                        if (!new eu.siacs.conversations.AppSettings(this)
                                .isKeyboardShortcuts()) break;
                        final Message m = selectedResultMessage();
                        if (m != null && canQuote(m)) quote(m);
                        return true;
                    }
                    default:
                        // Any other key (or backspace) returns to the search
                        // field and applies the keystroke there.
                        if (handleTypeToSearch(event) || handleBackspaceToSearch(event)) {
                            return true;
                        }
                        break;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean handleTypeToSearch(final android.view.KeyEvent event) {
        if (!new eu.siacs.conversations.AppSettings(this).isKeyboardShortcuts()) return false;
        final EditText field = findViewById(R.id.search_field);
        if (field == null) return false;
        if (field.hasFocus()) {
            return false;
        }
        if (event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed()) return false;
        if (!event.isPrintingKey()) return false;
        final int unicodeChar = event.getUnicodeChar();
        if (unicodeChar == 0
                || (unicodeChar & android.view.KeyCharacterMap.COMBINING_ACCENT) != 0) {
            return false;
        }
        messageListAdapter.setNavSelectedUuid(null);
        field.requestFocus();
        field.append(String.valueOf((char) unicodeChar));
        return true;
    }

    private boolean handleBackspaceToSearch(final android.view.KeyEvent event) {
        if (!new eu.siacs.conversations.AppSettings(this).isKeyboardShortcuts()) return false;
        final EditText field = findViewById(R.id.search_field);
        if (field == null || field.hasFocus()
                || event.getKeyCode() != android.view.KeyEvent.KEYCODE_DEL) {
            return false;
        }
        messageListAdapter.setNavSelectedUuid(null);
        field.requestFocus();
        final android.text.Editable text = field.getText();
        final int len = text != null ? text.length() : 0;
        field.setSelection(len);
        if (len > 0) {
            text.delete(len - 1, len);
        }
        return true;
    }

    private boolean isSelectableResult(final int pos) {
        return pos >= 0 && pos < messages.size()
                && !MessageAdapter.BODY_DATE_SEPARATOR.equals(messages.get(pos).getBody());
    }

    private int nextSelectableResult(final int from, final int dir) {
        for (int i = from + dir; i >= 0 && i < messages.size(); i += dir) {
            if (isSelectableResult(i)) return i;
        }
        return -1;
    }

    private void selectResultAt(final int pos) {
        if (binding == null) return;
        final Message m = (pos >= 0 && pos < messages.size()) ? messages.get(pos) : null;
        messageListAdapter.setNavSelectedUuid(m != null ? m.getUuid() : null);
        messageListAdapter.notifyDataSetChanged();
        // Move the highlight WITHOUT scrolling when the target row is already
        // fully on screen — so arrowing up walks the highlight UP the screen, and
        // the list only scrolls once the highlight reaches the top edge (the next
        // message above is still clipped under it). A clipped or off-screen target
        // is revealed just below the date-pill clearance.
        final android.widget.ListView list = binding.searchResults;
        final int topClear = datePillClearancePx();
        final android.view.View row =
                list.getChildAt(pos - list.getFirstVisiblePosition());
        if (row != null && row.getTop() >= topClear && row.getBottom() <= list.getHeight()) {
            list.setSelectionFromTop(pos, row.getTop());
        } else {
            list.setSelectionFromTop(pos, topClear);
        }
        // Re-check after layout (the just-selected row may not be placed yet on
        // the first pass). ensureSelectionBelowPill only nudges a row still
        // clipped under the pill, so a fully-visible highlight stays put.
        list.post(this::ensureSelectionBelowPill);
    }

    /** Scroll the highlighted result below the floating date pill so it isn't
     *  hidden under it — mirrors the chat window's ensureSelectionBelowToolbar. */
    private void ensureSelectionBelowPill() {
        if (binding == null) return;
        final int pos = currentHighlightedPos();
        if (pos < 0) return;
        // The first result has nothing above it — don't scroll it down to clear
        // the pill band (that just opens an empty gap at the top).
        if (pos == nextSelectableResult(-1, 1)) return;
        final int clearance = datePillClearancePx();
        final int first = binding.searchResults.getFirstVisiblePosition();
        final android.view.View row = binding.searchResults.getChildAt(pos - first);
        if (row == null || row.getTop() < clearance) {
            binding.searchResults.setSelectionFromTop(pos, clearance);
        }
    }

    /** Height band of the floating date pill (pill + spacing), reserved so a
     *  highlighted row lands below it. */
    private int datePillClearancePx() {
        if (binding == null || binding.dateHeaderPill == null) return 0;
        final float density =
                binding.dateHeaderPill.getResources().getDisplayMetrics().density;
        final int measured = binding.dateHeaderPill.getHeight();
        final int pillH = measured > 0 ? measured : (int) (28 * density);
        return pillH + (int) (16 * density);
    }

    private void focusFirstResult() {
        if (binding == null) return;
        // The search bar is at the bottom, so arrow-Up enters the results at the
        // bubble nearest it. Pick the LAST row that is FULLY in view — its top is
        // below the date-pill clearance AND its bottom is within the list — so the
        // highlight never lands on a row clipped under the top edge (the focus
        // gain can otherwise yank a partially-visible selection up under the top).
        final int pos = lastFullyVisibleResult();
        final int target = pos >= 0 ? pos : nextSelectableResult(messages.size(), -1);
        if (target < 0) return;
        binding.searchResults.requestFocus();
        selectResultAt(target);
        // Entering the results from the search field (arrow-Up) — play the tick
        // ourselves (this is consumed before XmppActivity's detection runs).
        eu.siacs.conversations.ui.util.NavigationSound.play(this, android.view.View.FOCUS_UP);
    }

    /** The bottom-most selectable result that is fully on screen (top below the
     *  date-pill clearance, bottom above the list's bottom edge), or -1. */
    private int lastFullyVisibleResult() {
        if (binding == null) return -1;
        final android.widget.ListView list = binding.searchResults;
        final int topClear = datePillClearancePx();
        final int first = list.getFirstVisiblePosition();
        for (int i = list.getChildCount() - 1; i >= 0; i--) {
            final android.view.View child = list.getChildAt(i);
            if (child == null) continue;
            final int p = first + i;
            if (!isSelectableResult(p)) continue;
            if (child.getTop() >= topClear && child.getBottom() <= list.getHeight()) {
                return p;
            }
        }
        return -1;
    }

    /** Index of the currently highlighted result (by the adapter's nav-selection),
     *  or -1 when nothing is highlighted. More reliable than the ListView's own
     *  selected position, which is lost in touch mode. */
    private int currentHighlightedPos() {
        final String uuid =
                messageListAdapter != null ? messageListAdapter.getNavSelectedUuid() : null;
        if (uuid == null) return -1;
        for (int i = 0; i < messages.size(); i++) {
            if (uuid.equals(messages.get(i).getUuid())) return i;
        }
        return -1;
    }

    private void moveResultSelection(final int dir) {
        if (binding == null) return;
        int cur = currentHighlightedPos();
        if (cur < 0) {
            // Nothing highlighted (e.g. after a scroll cleared it): start from the
            // first row currently in view so the highlight lands where the user is
            // looking, not back at the top.
            cur = binding.searchResults.getFirstVisiblePosition() - 1;
        }
        final int next = nextSelectableResult(cur, dir);
        final int focusDir = dir > 0
                ? android.view.View.FOCUS_DOWN
                : android.view.View.FOCUS_UP;
        if (next >= 0) {
            selectResultAt(next);
            // Result nav is a custom highlight (focus stays on the list), so the
            // central XmppActivity tick won't fire — play it here, gated by the
            // navigation-sound master switch.
            eu.siacs.conversations.ui.util.NavigationSound.play(this, focusDir);
        } else if (dir > 0) {
            // Past the newest (the bottom, by the search bar) → back to the
            // search field, clear the highlight.
            final EditText field = findViewById(R.id.search_field);
            if (field != null) field.requestFocus();
            messageListAdapter.setNavSelectedUuid(null);
            messageListAdapter.notifyDataSetChanged();
            eu.siacs.conversations.ui.util.NavigationSound.play(this, focusDir);
        }
    }

    private Message selectedResultMessage() {
        final int pos = currentHighlightedPos();
        return (pos >= 0 && pos < messages.size()) ? messages.get(pos) : null;
    }

    private boolean canQuote(final Message m) {
        if (m.isGeoUri()) return false;
        final int s = m.getStatus();
        return s == Message.STATUS_RECEIVED
                || s == Message.STATUS_SEND
                || s == Message.STATUS_SEND_RECEIVED
                || s == Message.STATUS_SEND_DISPLAYED;
    }

    @Override
    public void onSaveInstanceState(Bundle bundle) {
        List<String> term = currentSearch.get();
        if (term != null && term.size() > 0) {
            bundle.putString(EXTRA_SEARCH_TERM, FtsUtils.toUserEnteredString(term));
        }
        super.onSaveInstanceState(bundle);
    }

    @Override
    public void onPause() {
        // Persist the search session state so a re-open in the same
        // context (chat or overview) restores the user's last query +
        // scroll position. Cleared by ConversationsActivity at proper
        // boundaries (closing the origin chat, opening a different
        // chat outside the search flow). Skip the save when we've
        // already explicitly cleared the session in this instance —
        // back-from-search drops the session and we don't want onPause
        // to immediately re-snapshot the EditText content over it.
        if (!sessionClearedThisInstance) {
            saveSessionState();
        }
        super.onPause();
    }

    private void saveSessionState() {
        sOriginConversationUuid = this.uuid;
        sLastQuery = currentSearchTermText();
        if (this.binding != null && this.binding.searchResults != null) {
            sLastScrollPosition =
                    this.binding.searchResults.getFirstVisiblePosition();
            final android.view.View topChild =
                    this.binding.searchResults.getChildAt(0);
            sLastScrollOffset = topChild == null ? 0 : topChild.getTop();
        }
    }

    private void quote(Message message) {
        final Conversation conversation = wrap(message.getConversation());
        if (conversation != null) {
            switchToConversationAndQuote(conversation, MessageUtils.prepareQuote(message));
        }
    }

    private Conversation wrap(Conversational conversational) {
        if (conversational instanceof Conversation conversation) {
            return conversation;
        }
        if (xmppConnectionService == null) {
            return null;
        }
        return xmppConnectionService.findOrCreateConversation(
                conversational.getAccount(),
                conversational.getAddress(),
                conversational.getMode() == Conversational.MODE_MULTI,
                true,
                false);
    }

    private void navigateToMessage(final Message message) {
        try {
            final Conversation conversation = wrap(message.getConversation());
            if (conversation == null) return;
            // Drop the soft keyboard before navigating so the chat view
            // isn't pushed up by the IME on landing.
            final var imm = (android.view.inputmethod.InputMethodManager)
                    getSystemService(INPUT_METHOD_SERVICE);
            final android.view.View focus = getCurrentFocus();
            if (imm != null && focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
            // Snapshot the session (query + scroll + context) so a
            // re-open lands the user back where they left off.
            saveSessionState();
            final Intent intent = new Intent(this, ConversationsActivity.class);
            intent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
            intent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, conversation.getUuid());
            intent.putExtra(ConversationsActivity.EXTRA_HIGHLIGHT_MESSAGE, message.getUuid());
            // Enable the "back from highlighted chat → search" round-
            // trip for both scenarios. ConversationsActivity drops the
            // session (and disables the callback) the moment the user
            // sends a message in the highlighted chat, so an active
            // send sequence is the natural exit from this back loop.
            if (sLastQuery != null && !sLastQuery.isEmpty()) {
                intent.putExtra(
                        ConversationsActivity.EXTRA_BACK_TO_SEARCH_TERM,
                        sLastQuery);
            }
            // Forward the conversation scope so the relaunched
            // SearchActivity stays bound to the same chat it was
            // originally opened from. Otherwise the relaunch becomes a
            // "fresh overview search" and the session context is lost
            // — back from that search would then drop to overview
            // instead of the origin chat.
            if (this.uuid != null) {
                intent.putExtra(
                        ConversationsActivity.EXTRA_BACK_TO_SEARCH_CONV,
                        this.uuid);
            }
            intent.setFlags(intent.getFlags() | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
            finish();
        } catch (final Exception e) {
            android.util.Log.e("SearchActivity", "Failed to navigate to message", e);
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        // Toolbar up-arrow should behave identically to the system
        // back button — both routes call navigateBackToOrigin so the
        // user lands on the right context (chat A for scenario-2-style
        // launches, overview for scenario-1-style). AppCompat's
        // default would NavUtils.navigateUpFromSameTask into the
        // existing ConversationsActivity instance, which sits in the
        // highlighted-chat state from the prior search jump — wrong.
        navigateBackToOrigin();
        return true;
    }

    private void navigateBackToOrigin() {
        // Pull and consume the origin set by ConversationsActivity. If
        // it's a chat UUID, route ConversationsActivity to that chat so
        // the user sees the screen they were on when they reached for
        // the search icon. If it's null, the search was launched from
        // the chat list / overview — send EXTRA_SHOW_OVERVIEW so
        // ConversationsActivity pops its chat fragment back stack and
        // actually reveals the overview (without this flag, the
        // existing instance just stays in whatever state it was — the
        // highlighted chat the search jump produced).
        //
        // Snapshot the origin first, then drop the search session
        // entirely. Back from SearchActivity is an explicit exit
        // gesture (system back or toolbar up-arrow) — the user wants
        // the next opening of SearchActivity to be fresh. The instance
        // flag stops onPause from re-saving the EditText content over
        // the cleared session.
        final String origin = sOriginConversationUuid;
        sessionClearedThisInstance = true;
        clearSession();
        final Intent intent = new Intent(this, ConversationsActivity.class);
        if (origin != null) {
            intent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
            intent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, origin);
        } else {
            intent.putExtra(ConversationsActivity.EXTRA_SHOW_OVERVIEW, true);
        }
        intent.setFlags(intent.getFlags() | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        finish();
    }

    /** Best-effort read of whatever's currently typed in the search action-view's EditText. */
    private String currentSearchTermText() {
        try {
            final EditText field = findViewById(R.id.search_field);
            if (field != null) return field.getText().toString();
        } catch (final Exception ignored) {}
        return null;
    }

    @Override
    protected void refreshUiReal() {}

    @Override
    protected void onBackendConnected() {
        final List<String> searchTerm = pendingSearch.pop();
        if (searchTerm != null && currentSearch.watch(searchTerm)) {
            xmppConnectionService.search(searchTerm, uuid, this);
        }
    }

    private void changeBackground(boolean hasSearch, boolean hasResults) {
        if (hasSearch) {
            if (hasResults) {
                // Keep transparent so wallpaper on container shows through
                binding.searchResults.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            } else {
                binding.searchResults.setBackgroundResource(R.drawable.background_no_results);
            }
        } else {
            binding.searchResults.setBackgroundResource(R.drawable.background_search);
        }
    }

    @Override
    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

    @Override
    public void onTextChanged(CharSequence s, int start, int before, int count) {}

    @Override
    public void afterTextChanged(Editable s) {
        final List<String> term = FtsUtils.parse(s.toString().trim());
        if (!currentSearch.watch(term)) {
            return;
        }
        if (term.isEmpty()) {
            MessageSearchTask.cancelRunningTasks();
            this.messages.clear();
            messageListAdapter.setHighlightedTerm(null);
            messageListAdapter.notifyDataSetChanged();
            changeBackground(false, false);
            binding.dateHeaderPill.setVisibility(android.view.View.GONE);
        } else {
            xmppConnectionService.search(term, uuid, this);
        }
    }

    @Override
    public void onSearchResultsAvailable(List<String> term, List<Message> messages) {
        runOnUiThread(
                () -> {
                    this.messages.clear();
                    messageListAdapter.setHighlightedTerm(term);
                    // Chat-style: keep the results chronological (oldest first,
                    // newest last) so with the search bar at the bottom the most
                    // recent match sits right above it and the user scrolls UP for
                    // older ones. Date separators on chronological order put each
                    // day's label above that day's messages.
                    DateSeparator.addAll(messages);
                    this.messages.addAll(messages);
                    messageListAdapter.notifyDataSetChanged();
                    changeBackground(true, !messages.isEmpty());
                    // First render after a session-restore: snap the
                    // ListView to where the user was last time. We do
                    // this exactly once per activity instance — if the
                    // user scrolls and the results subsequently
                    // re-render (e.g. server FTS re-ack), we must not
                    // snap them back. The static scroll fields are
                    // *not* cleared here; they're kept for any future
                    // SearchActivity instance in the same session and
                    // only wiped by clearSession().
                    if (pendingScrollRestore && sLastScrollPosition >= 0) {
                        final int pos = sLastScrollPosition;
                        final int off = sLastScrollOffset;
                        pendingScrollRestore = false;
                        this.binding.searchResults.post(() ->
                                this.binding.searchResults.setSelectionFromTop(pos, off));
                    } else if (!this.messages.isEmpty()) {
                        // Newest is now at the BOTTOM (by the search bar) — start
                        // there. stackFromBottom already anchors short result sets
                        // to the bottom; this also handles the full-screen case.
                        this.binding.searchResults.setSelection(this.messages.size() - 1);
                    }
                    // Refresh the floating date pill for the new result set.
                    this.binding.searchResults.post(this::updateDatePill);
                });
    }

    @Override
    public void onContactPictureClicked(Message message) {
        String fingerprint;
        if (message.getEncryption() == Message.ENCRYPTION_PGP
                || message.getEncryption() == Message.ENCRYPTION_DECRYPTED) {
            fingerprint = "pgp";
        } else {
            fingerprint = message.getFingerprint();
        }
        if (message.getStatus() == Message.STATUS_RECEIVED) {
            final Contact contact = message.getContact();
            if (contact != null) {
                if (contact.isSelf()) {
                    switchToAccount(message.getConversation().getAccount(), fingerprint);
                } else {
                    switchToContactDetails(contact, fingerprint);
                }
            }
        } else {
            switchToAccount(message.getConversation().getAccount(), fingerprint);
        }
    }
}
