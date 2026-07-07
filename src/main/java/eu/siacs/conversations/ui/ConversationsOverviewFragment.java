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

import static androidx.recyclerview.widget.ItemTouchHelper.LEFT;
import static androidx.recyclerview.widget.ItemTouchHelper.RIGHT;

import android.content.Intent;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.MenuProvider;
import androidx.databinding.DataBindingUtil;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.google.common.collect.Collections2;
import com.google.common.collect.Iterables;
import eu.siacs.conversations.BuildConfig;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.FragmentConversationsOverviewBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.ListItem;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.services.QuickConversationsService;
import eu.siacs.conversations.utils.TimeFrameUtils;
import eu.siacs.conversations.ui.adapter.ChatSearchAdapter;
import eu.siacs.conversations.ui.adapter.ConversationAdapter;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.manager.BookmarkManager;
import eu.siacs.conversations.xmpp.manager.ChatStateManager;
import im.conversations.android.model.Bookmark;
import im.conversations.android.model.ImmutableBookmark;
import eu.siacs.conversations.ui.interfaces.OnConversationSelected;
import eu.siacs.conversations.ui.util.PendingActionHelper;
import eu.siacs.conversations.ui.util.PendingItem;
import eu.siacs.conversations.ui.util.ScrollState;
import eu.siacs.conversations.ui.widget.AccountPickerDialog;
import eu.siacs.conversations.utils.AccountUtils;
import java.util.ArrayList;
import java.util.List;

public class ConversationsOverviewFragment extends XmppFragment {

    private static final String STATE_SCROLL_POSITION =
            ConversationsOverviewFragment.class.getName() + ".scroll_state";

    public static final int FILTER_ALL = 0;
    public static final int FILTER_DIRECT = 1;
    public static final int FILTER_GROUP = 2;

    private final List<Conversation> allConversations = new ArrayList<>();
    private final List<Conversation> conversations = new ArrayList<>();
    private final PendingItem<Conversation> swipedConversation = new PendingItem<>();
    private final PendingItem<ScrollState> pendingScrollState = new PendingItem<>();
    private FragmentConversationsOverviewBinding binding;
    private ConversationAdapter conversationsAdapter;
    private ChatSearchAdapter searchAdapter;
    private String searchQuery = null;
    private int currentFilter = FILTER_ALL;
    private final PendingActionHelper pendingActionHelper = new PendingActionHelper();
    private boolean multiSelectMode = false;
    // While restoring keyboard focus on Back, descendant focus is blocked on the
    // list so the framework's default-focus pass can't flash onto the first row
    // before we place it on the row the user came from. Restored once we do.
    private boolean restoreFocusSuppressed = false;
    private int restoreFocusOriginalDescendancy = ViewGroup.FOCUS_AFTER_DESCENDANTS;
    /** UUID of the last conversation toggled (tap or 's') — the anchor that
     *  arrow-key navigation measures the next highlight from. */
    private String lastToggledUuid;
    private boolean selectionBarSetup = false;

    private void toggleConversationSelection(int position) {
        if (position < 0 || position >= conversations.size()) return;
        toggleConversationSelection(conversations.get(position));
    }

    private void toggleConversationSelection(final Conversation c) {
        if (c == null) return;
        // Remember the last item acted on — the anchor arrow-key navigation
        // measures from (esp. after a touch tap, where no row holds focus).
        lastToggledUuid = c.getUuid();
        conversationsAdapter.toggleSelection(c.getUuid());
        if (conversationsAdapter.getSelectedCount() == 0) {
            exitMultiSelectMode();
        } else {
            multiSelectMode = true;
            showChatsSelectionBar();
            refreshChatsSelectionBar();
        }
    }

    /**
     * Multi-select equivalent of {@link ConversationFragment#muteConversationDialog} —
     * same duration list, same "until further notice" entry, applied
     * across every selected conversation in one go.
     */
    private void showMultiSelectMuteDialog(final List<Conversation> selected) {
        final MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(requireActivity());
        builder.setTitle(R.string.disable_notifications);
        final int[] durations = getResources().getIntArray(R.array.mute_options_durations);
        final CharSequence[] labels = new CharSequence[durations.length];
        for (int i = 0; i < durations.length; ++i) {
            if (durations[i] == -1) {
                labels[i] = getString(R.string.until_further_notice);
            } else {
                labels[i] = TimeFrameUtils.resolve(requireContext(), 1000L * durations[i]);
            }
        }
        builder.setItems(labels, (dialog, which) -> {
            final long till;
            if (durations[which] == -1) {
                till = Long.MAX_VALUE;
            } else {
                till = System.currentTimeMillis() + (durations[which] * 1000L);
            }
            for (final Conversation c : selected) {
                c.setMutedTill(till);
                requireXmppActivity().xmppConnectionService.updateConversation(c);
            }
            requireXmppActivity().xmppConnectionService.updateConversationUi();
            exitMultiSelectMode();
        });
        builder.create().show();
    }

    private void exitMultiSelectMode() {
        multiSelectMode = false;
        if (conversationsAdapter != null) {
            conversationsAdapter.clearSelections();
        }
        hideChatsSelectionBar();
    }

    /**
     * Custom multi-select bar styled identically to the chat-window
     * selection_bar — flat icons sitting on the bar at once rather
     * than the prior ActionMode that collapsed Pin/Mute into a kebab
     * overflow when there wasn't room. Pin / Mute / Archive / Delete
     * are wired here once and shown / hidden via setVisibility.
     */
    private void showChatsSelectionBar() {
        final var activity = requireActivity();
        final View bar = activity.findViewById(R.id.selection_bar_chats);
        if (bar == null) return;
        if (!selectionBarSetup) {
            selectionBarSetup = true;
            activity.findViewById(R.id.selection_chats_close)
                    .setOnClickListener(v -> exitMultiSelectMode());
            activity.findViewById(R.id.selection_chats_pin)
                    .setOnClickListener(v -> onSelectionPinClicked());
            activity.findViewById(R.id.selection_chats_mute)
                    .setOnClickListener(v -> onSelectionMuteClicked());
            activity.findViewById(R.id.selection_chats_mark_read)
                    .setOnClickListener(v -> onSelectionMarkReadClicked());
            activity.findViewById(R.id.selection_chats_archive)
                    .setOnClickListener(v -> onSelectionArchiveClicked());
            activity.findViewById(R.id.selection_chats_more)
                    .setOnClickListener(this::onSelectionMoreClicked);
        }
        bar.setVisibility(View.VISIBLE);
        // The selection bar is operated by keyboard shortcuts (p/n/x/h/m/r), not
        // by focusing its buttons — keep its back/close arrow and icons out of
        // the D-pad order so arrows can't land on them.
        if (bar instanceof ViewGroup vg) {
            vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        final View toolbar = activity.findViewById(R.id.toolbar);
        if (toolbar != null) toolbar.setVisibility(View.GONE);
        // Detach swipe-to-archive while selecting — a swipe across a
        // selected row would otherwise also trigger an archive on it.
        if (touchHelper != null) {
            touchHelper.attachToRecyclerView(null);
        }
    }

    private void hideChatsSelectionBar() {
        final var activity = getActivity();
        if (activity == null) return;
        final View bar = activity.findViewById(R.id.selection_bar_chats);
        if (bar != null) bar.setVisibility(View.GONE);
        final View toolbar = activity.findViewById(R.id.toolbar);
        if (toolbar != null) toolbar.setVisibility(View.VISIBLE);
        if (activity instanceof ConversationsActivity ca) {
            ca.invalidateActionBarTitle();
        }
        if (touchHelper != null && binding != null) {
            touchHelper.attachToRecyclerView(binding.list);
        }
    }

    /**
     * Update the count + mute icon to reflect the current selection.
     * Pin icon stays the static push-pin (its toggle direction is
     * decided per tap, via {@link #onSelectionPinClicked}). Mute icon
     * flips between "off" (will mute) and "on" (will unmute) so the
     * user sees what tapping it will do.
     */
    private void refreshChatsSelectionBar() {
        final var activity = getActivity();
        if (activity == null || conversationsAdapter == null) return;
        final List<Conversation> selected =
                conversationsAdapter.getSelectedConversations();
        final TextView countView = activity.findViewById(R.id.selection_chats_count);
        if (countView != null) {
            countView.setText(String.valueOf(selected.size()));
        }
        boolean allMuted = !selected.isEmpty();
        for (final Conversation c : selected) {
            if (!c.isMuted()) {
                allMuted = false;
                break;
            }
        }
        final ImageView muteIcon = activity.findViewById(R.id.selection_chats_mute);
        if (muteIcon != null) {
            muteIcon.setImageResource(allMuted
                    ? R.drawable.ic_notifications_24dp
                    : R.drawable.ic_notifications_off_24dp);
        }
    }

    private void onSelectionPinClicked() {
        if (conversationsAdapter == null) return;
        final List<Conversation> selected =
                conversationsAdapter.getSelectedConversations();
        if (selected.isEmpty()) return;
        // Smart toggle: if every selected is pinned → unpin all;
        // otherwise pin all (already-pinned entries are a no-op).
        boolean allPinned = true;
        for (final Conversation c : selected) {
            if (!c.getBooleanAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, false)) {
                allPinned = false;
                break;
            }
        }
        final boolean pin = !allPinned;
        for (final Conversation c : selected) {
            c.setAttribute(Conversation.ATTRIBUTE_PINNED_ON_TOP, pin);
            requireXmppActivity().xmppConnectionService.updateConversation(c);
        }
        requireXmppActivity().xmppConnectionService.updateConversationUi();
        exitMultiSelectMode();
    }

    private void onSelectionMuteClicked() {
        if (conversationsAdapter == null) return;
        final List<Conversation> selected =
                conversationsAdapter.getSelectedConversations();
        if (selected.isEmpty()) return;
        boolean allMuted = true;
        for (final Conversation c : selected) {
            if (!c.isMuted()) {
                allMuted = false;
                break;
            }
        }
        if (allMuted) {
            // One-tap unmute when everything in the selection is muted.
            for (final Conversation c : selected) {
                c.setMutedTill(0);
                requireXmppActivity().xmppConnectionService.updateConversation(c);
            }
            requireXmppActivity().xmppConnectionService.updateConversationUi();
            exitMultiSelectMode();
            return;
        }
        // Otherwise the same dialog the single-chat path uses, applied
        // across every selected conversation.
        showMultiSelectMuteDialog(selected);
    }

    private void onSelectionArchiveClicked() {
        if (conversationsAdapter == null) return;
        final List<Conversation> selected =
                conversationsAdapter.getSelectedConversations();
        if (selected.isEmpty()) return;
        for (final Conversation c : selected) {
            requireXmppActivity().xmppConnectionService.archiveConversation(c);
        }
        exitMultiSelectMode();
    }

    private void onSelectionDeleteClicked() {
        if (conversationsAdapter == null) return;
        final List<Conversation> selected =
                conversationsAdapter.getSelectedConversations();
        if (selected.isEmpty()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.action_clear_history)
                .setMessage(R.string.clear_histor_msg)
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    for (final Conversation c : selected) {
                        requireXmppActivity().xmppConnectionService.clearConversationHistory(c);
                        requireXmppActivity().xmppConnectionService.archiveConversation(c);
                    }
                    exitMultiSelectMode();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void onSelectionMarkReadClicked() {
        if (conversationsAdapter == null) return;
        final List<Conversation> selected =
                conversationsAdapter.getSelectedConversations();
        if (selected.isEmpty()) return;
        final var service = requireXmppActivity().xmppConnectionService;
        for (final Conversation c : selected) {
            // Same as the swipe path: propagate read state to the user's
            // other clients (XEP-0333 displayed marker), not just locally.
            service.sendReadMarker(c, null);
        }
        exitMultiSelectMode();
    }

    private void onSelectionMoreClicked(final View anchor) {
        // PopupMenu item IDs are scoped to this popup only, so plain ints
        // are fine — no R.id constant needed. Archive ("close chat") now lives
        // on its own button beside the kebab, so only Clear history remains here.
        final int idDelete = 2;
        final var popup = new androidx.appcompat.widget.PopupMenu(requireContext(), anchor);
        popup.getMenu().add(0, idDelete, 0, R.string.action_clear_history)
                .setIcon(R.drawable.ic_delete_24dp);
        // AppCompat PopupMenu hides icons by default; flip the override so
        // each row reads [icon · label] like the rest of the selection bar.
        popup.setForceShowIcon(true);
        popup.setOnMenuItemClickListener(item -> {
            final int id = item.getItemId();
            if (id == idDelete) {
                onSelectionDeleteClicked();
                return true;
            }
            return false;
        });
        popup.show();
    }

    // True only when the current finger-down landed on the avatar
    // (avatar_frame) of a row. The mark-read swipe is gated on this so a
    // drag started anywhere else on the row body does nothing — the gesture
    // can only be initiated from the avatar. Captured in setupMultiSelect()'s
    // ACTION_DOWN (which runs before ItemTouchHelper queries
    // getMovementFlags to decide whether to begin the swipe) and reset on
    // UP / CANCEL.
    private boolean swipeFromAvatarAllowed = false;

    // Swipe-right-to-mark-read gesture state. One swipe at a time, so a
    // single flag is enough to track threshold crossings for haptic feel.
    private boolean swipeAboveThreshold = false;
    // Frames whose onSwiped has fired: the next onChildDraw for THAT row snaps
    // its frame back to 0 instead of letting ItemTouchHelper's built-in
    // post-commit RecoverAnimation slide it off-screen and flash the blue tick
    // on top of the avatar on the way back. Per-frame (an IdentityHashMap-backed
    // set) so committing one row never snaps another mid-drag.
    private final java.util.Set<View> swipeCommittedFrames =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    // Frames whose translationX is currently owned by our fly-out/bounce-back
    // (or pre-commit hold). While a frame is here, onChildDraw / clearView must
    // NOT touch its translation. Each swipe animates its OWN row independently,
    // so swiping several chats in quick succession no longer shares or cancels
    // animation state — the prior cause of the jitter. refresh() stays frozen
    // while ANY frame is controlled, but per-frame gating still lets a fresh row
    // be dragged while another is mid-flight.
    private final java.util.Set<View> swipeControlledFrames =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    // Per-frame in-flight animator, so a re-swipe of the SAME row cancels only
    // that row's animation, never a different row's.
    private final java.util.Map<View, android.animation.Animator> swipeFrameAnimators =
            new java.util.IdentityHashMap<>();

    private boolean isSwipeFlyActive() {
        return !swipeControlledFrames.isEmpty();
    }

    /** Halt any in-progress scroll/fling so focus can move off the list (e.g.
     *  when type-to-search opens the search field — a mid-fling list otherwise
     *  reclaims focus and the search input never gets the cursor). */
    public void stopListScroll() {
        if (binding != null && binding.list != null) {
            binding.list.stopScroll();
            binding.list.stopNestedScroll();
        }
    }

    /** Snap the chat list back to the top (the beginning). Used when Back from a
     *  highlighted row hands focus to the tabs — the list returns to the start
     *  instead of staying scrolled wherever it was. */
    public void scrollToTop() {
        if (binding != null && binding.list != null) {
            binding.list.stopScroll();
            binding.list.scrollToPosition(0);
        }
    }

    /** True when the chat list is already scrolled to the very top (can't scroll
     *  up any further). Lets Back skip the "snap to top + focus tabs" step when
     *  there's nothing to scroll, so the next press exits instead. */
    public boolean isListAtTop() {
        return binding == null
                || binding.list == null
                || !binding.list.canScrollVertically(-1);
    }

    /**
     * Move keyboard focus onto the chat list. Used on the two-pane layout when the
     * user backs out of a chat: focus is taken off the conversation's message box
     * and handed here, so the IME stops serving that field and the next keystrokes
     * flow through type-to-search instead. Returns whether focus landed.
     */
    public boolean requestListFocus() {
        if (binding == null || binding.list == null) {
            return false;
        }
        binding.list.setFocusableInTouchMode(true);
        // Pin the scroll across the focus grab. When you back out of a chat you
        // opened via the keyboard, a row still holds focus, and RecyclerView's
        // requestChildRectangleOnScreen nudges that partly-visible row fully into
        // view — shifting the list a few pixels. Capture the exact scroll first
        // and restore it if the focus request moved it (no shift on touch entry,
        // where no row had focus).
        final RecyclerView.LayoutManager lm = binding.list.getLayoutManager();
        int pinPos = RecyclerView.NO_POSITION;
        int pinOffset = 0;
        if (lm instanceof LinearLayoutManager llm) {
            pinPos = llm.findFirstVisibleItemPosition();
            if (pinPos != RecyclerView.NO_POSITION) {
                final View v = llm.findViewByPosition(pinPos);
                if (v != null) {
                    pinOffset = v.getTop() - binding.list.getPaddingTop();
                }
            }
        }
        final boolean focused = binding.list.requestFocus();
        if (focused
                && pinPos != RecyclerView.NO_POSITION
                && lm instanceof LinearLayoutManager llm) {
            llm.scrollToPositionWithOffset(pinPos, pinOffset);
        }
        return focused;
    }

    /** Safety sweep: reset translation + hide the check mark on every visible row
     *  whose frame isn't currently owned by a swipe animation. Guards against a
     *  recycled/kept frame being left looking half-swiped on an unrelated row. */
    private void resetStrayFrameTranslations() {
        if (binding == null || binding.list == null) {
            return;
        }
        for (int i = 0; i < binding.list.getChildCount(); i++) {
            final View child = binding.list.getChildAt(i);
            final RecyclerView.ViewHolder vh = binding.list.getChildViewHolder(child);
            if (vh instanceof ConversationAdapter.ConversationViewHolder cvh
                    && !swipeControlledFrames.contains(cvh.binding.frame)) {
                if (cvh.binding.frame.getTranslationX() != 0f) {
                    cvh.binding.frame.setTranslationX(0f);
                }
                cvh.binding.swipeCheckMark.setVisibility(View.GONE);
            }
        }
    }
    // Last on-screen swipe offset, captured during the active drag. onSwiped
    // fires only AFTER ItemTouchHelper's (zero-duration) success recovery,
    // which has already reset the frame to 0 — so the fly-out animation must
    // start from this captured value, not the frame's current translationX.
    private float lastSwipeVisibleDx = 0f;
    // Pull past 20% (and release) to commit; the blue tick + haptic also
    // trigger here.
    private static final float MARK_READ_SWIPE_THRESHOLD = 0.20f;
    private static final int MARK_READ_BLUE = 0xFF34B7F1;

    // Populated by setupMultiSelect()'s ACTION_DOWN and cleared on UP /
    // CANCEL. The mark-read SimpleCallback invokes it from
    // onSelectedChanged the instant ItemTouchHelper selects the row for
    // swipe — that's the only reliable signal we can get because once
    // ItemTouchHelper captures the touch (returning true from
    // onInterceptTouchEvent), subsequent ACTION_MOVE events bypass the
    // multi-select listener entirely and its slop-based cancel can no
    // longer run.
    private Runnable cancelPendingLongPress;

    // True while ItemTouchHelper has a row actively selected for swipe.
    // Mirrors onSelectedChanged. Gates refresh() so a background
    // visible-change refresh that arrives mid-gesture queues up
    // instead of running immediately — coordinating notify with the
    // framework's RecoverAnimation timing
    // had race windows where the blue commit tick stuck on the row.
    private boolean swipeGestureActive = false;
    // Holder reference cached from onSelectedChanged so the abort path
    // can reset its frame's translation back to 0 even though
    // ItemTouchHelper doesn't expose its own mSelected.
    private RecyclerView.ViewHolder activeSwipeHolder;
    // UUID of the currently-swiped chat. Used by refresh() to skip
    // notifyItemChanged on that row by IDENTITY rather than by stale
    // ViewHolder position — getBindingAdapterPosition() can briefly
    // return NO_POSITION during recycle / change-animation transients.
    private String activeSwipeUuid;
    // Row position the user's finger is currently resting on, captured
    // by setupMultiSelect()'s ACTION_DOWN and cleared on UP / CANCEL.
    // Covers the pre-slop window where the touch is registered but
    // ItemTouchHelper hasn't yet engaged the swipe — refresh() still
    // mustn't rebind the row under the finger, otherwise the moment
    // the swipe DOES engage, the row jitters back to the new bind
    // state.
    private int touchedRowPosition = RecyclerView.NO_POSITION;
    // Set when refresh() observed a real user-visible change but the
    // user was mid-swipe / mid-touch, so we deferred the notify. The
    // moment both the swipe goes IDLE and the finger lifts, we run
    // refresh again so the queued change actually lands on screen.
    // Pure non-visible signals (typing indicators, ping/idle) don't
    // set this — they short-circuit earlier.
    private boolean refreshDeferredDuringTouch = false;

    private final ItemTouchHelper.SimpleCallback callback =
            new ItemTouchHelper.SimpleCallback(0, 0) {
                @Override
                public boolean onMove(
                        @NonNull RecyclerView recyclerView,
                        @NonNull RecyclerView.ViewHolder viewHolder,
                        @NonNull RecyclerView.ViewHolder target) {
                    return false;
                }

                @Override
                public int getMovementFlags(
                        @NonNull RecyclerView recyclerView,
                        @NonNull RecyclerView.ViewHolder viewHolder) {
                    // Right-swipe is the mark-read gesture. It now works even
                    // with chat_filter_tabs on: the gesture is gated to the
                    // avatar (below), and the activity's tab-swipe detector
                    // yields a right-swipe that began on an avatar to us (see
                    // ConversationsActivity#isAvatarMarkReadArmed), so the two
                    // no longer collide. The gesture is allowed on already-read
                    // chats too — sendReadMarker is a no-op when nothing is
                    // unread, and consistent affordance > saving a touch.
                    if (!(viewHolder
                            instanceof ConversationAdapter.ConversationViewHolder)) {
                        return 0;
                    }
                    // Only allow the swipe when the gesture began on the
                    // avatar. ACTION_DOWN (in setupMultiSelect) has already
                    // hit-tested the touch against avatar_frame and set this
                    // flag before ItemTouchHelper gets here to decide whether
                    // to start a swipe.
                    if (!swipeFromAvatarAllowed) return 0;
                    return makeMovementFlags(0, RIGHT);
                }

                @Override
                public float getSwipeThreshold(@NonNull RecyclerView.ViewHolder viewHolder) {
                    // Impossible (>100% of width) so ItemTouchHelper NEVER treats
                    // the swipe as a success — it always cancels back to 0. We
                    // detect the real commit ourselves (swipeAboveThreshold, at
                    // MARK_READ_SWIPE_THRESHOLD of the row width) and run the
                    // mark-read + fly-out from onSelectedChanged. This
                    // avoids the SWIPE_SUCCESS recovery pinning the row off-screen
                    // (un-tappable / re-committing on the next touch).
                    return 100f;
                }

                @Override
                public float getSwipeVelocityThreshold(float defaultValue) {
                    // A flick must never count as a success either (see above).
                    return Float.MAX_VALUE;
                }

                @Override
                public void onChildDraw(
                        @NonNull Canvas c,
                        @NonNull RecyclerView recyclerView,
                        @NonNull RecyclerView.ViewHolder viewHolder,
                        float dX,
                        float dY,
                        int actionState,
                        boolean isCurrentlyActive) {
                    if (!(viewHolder
                            instanceof
                            ConversationAdapter.ConversationViewHolder conversationViewHolder)) {
                        return;
                    }
                    if (actionState != ItemTouchHelper.ACTION_STATE_SWIPE) {
                        getDefaultUIUtil().onDraw(
                                c,
                                recyclerView,
                                conversationViewHolder.binding.frame,
                                dX, dY, actionState, isCurrentlyActive);
                        return;
                    }
                    final View itemView = viewHolder.itemView;
                    // The fly-out/bounce-back animation owns THIS row's frame —
                    // don't fight it. Per-frame so another row animating doesn't
                    // freeze the row currently under the finger.
                    if (swipeControlledFrames.contains(
                            conversationViewHolder.binding.frame)) {
                        return;
                    }
                    // Only follow the finger for the row the user is ACTIVELY
                    // dragging. ItemTouchHelper also calls onChildDraw for its
                    // post-commit recover animation (isCurrentlyActive == false),
                    // which lingers at a full-width dX for the just-committed row
                    // even while a DIFFERENT row is now being swiped — that stale
                    // draw was shifting the old row off-screen (it appeared
                    // "swiped"). For any non-active draw of a frame we don't own,
                    // snap it back to 0 and ignore the framework's dX.
                    if (!isCurrentlyActive
                            || !swipeGestureActive
                            || swipeCommittedFrames.contains(
                                    conversationViewHolder.binding.frame)
                            || viewHolder.getBindingAdapterPosition()
                                    == RecyclerView.NO_POSITION) {
                        conversationViewHolder.binding.frame.setTranslationX(0f);
                        return;
                    }
                    // Follow the finger uncapped — the row can be pulled all the
                    // way across. On release past the threshold the commit
                    // animation flies it the rest of the way out and back.
                    final float visibleDx = Math.max(0f, dX);
                    conversationViewHolder.binding.frame.setTranslationX(visibleDx);
                    // Remember where the row is so the commit animation can
                    // continue from here (onSwiped lands after the frame's been
                    // reset to 0).
                    lastSwipeVisibleDx = visibleDx;
                    final ImageView checkMark = conversationViewHolder.binding.swipeCheckMark;
                    if (visibleDx <= 0f) {
                        swipeAboveThreshold = false;
                        checkMark.setVisibility(View.GONE);
                        return;
                    }
                    final float threshold = itemView.getWidth() * MARK_READ_SWIPE_THRESHOLD;
                    final boolean above = visibleDx >= threshold;
                    // The check mark sits behind the frame at a fixed spot (over
                    // the avatar): the frame's translation reveals it in the
                    // gutter, and it turns blue past the threshold. It's covered
                    // again as the frame slides back.
                    checkMark.setVisibility(View.VISIBLE);
                    checkMark.setColorFilter(above ? MARK_READ_BLUE : 0xFFFFFFFF);
                    if (above != swipeAboveThreshold && isCurrentlyActive) {
                        triggerMarkReadHaptic(itemView);
                        swipeAboveThreshold = above;
                    }
                }

                @Override
                public long getAnimationDuration(
                        @NonNull RecyclerView recyclerView,
                        int animationType,
                        float animateDx,
                        float animateDy) {
                    // CANCEL animates instantly: it fires when a refresh-driven
                    // ACTION_CANCEL is dispatched mid-hold; without 0 duration the
                    // framework's RecoverAnimation would interpolate the frame
                    // back to 0 over ~250 ms, fighting our explicit
                    // setTranslationX(0).
                    if (animationType == ItemTouchHelper.ANIMATION_TYPE_SWIPE_CANCEL) {
                        return 0L;
                    }
                    // SWIPE_SUCCESS must NOT be 0: a 0-ms RecoverAnimation never
                    // fires its end callback, so ItemTouchHelper keeps the row
                    // pinned off-screen (dX = full width) and never calls
                    // clearView — leaving the row un-tappable and re-committing on
                    // the next touch. Our own fly-out owns the visible translation
                    // (onChildDraw skips swipe-controlled frames), so this
                    // framework recovery just needs a real duration to end and
                    // release ItemTouchHelper's internal swipe state.
                    return super.getAnimationDuration(
                            recyclerView, animationType, animateDx, animateDy);
                }


                private void triggerMarkReadHaptic(final View v) {
                    final android.os.Vibrator vibrator =
                            (android.os.Vibrator)
                                    v.getContext()
                                            .getSystemService(
                                                    android.content.Context
                                                            .VIBRATOR_SERVICE);
                    if (vibrator == null || !vibrator.hasVibrator()) {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        return;
                    }
                    if (android.os.Build.VERSION.SDK_INT
                            >= android.os.Build.VERSION_CODES.O) {
                        vibrator.vibrate(
                                android.os.VibrationEffect.createOneShot(
                                        30L,
                                        android.os.VibrationEffect
                                                .DEFAULT_AMPLITUDE));
                    } else {
                        vibrator.vibrate(30L);
                    }
                }

                @Override
                public void onSelectedChanged(
                        @Nullable RecyclerView.ViewHolder viewHolder, int actionState) {
                    super.onSelectedChanged(viewHolder, actionState);
                    if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                        swipeGestureActive = true;
                        activeSwipeHolder = viewHolder;
                        if (viewHolder != null) {
                            final int pos =
                                    viewHolder.getBindingAdapterPosition();
                            if (pos >= 0 && pos < conversations.size()) {
                                activeSwipeUuid =
                                        conversations.get(pos).getUuid();
                            }
                        }
                    } else {
                        swipeGestureActive = false;
                        // Finger lifted past the commit threshold: ItemTouchHelper
                        // POSTS onSwiped (runs a frame later) but resets the row to
                        // 0 via its recovery / clearView in the meantime — which
                        // flashes the avatar back to rest before the fly-out
                        // starts. Pre-emptively hold the row at its release spot
                        // and mark the frame controlled now so those resets are
                        // skipped; onSwiped then takes over seamlessly. A delayed
                        // safety check recovers the (threshold-consistent, so
                        // practically impossible) case where onSwiped never fires.
                        if (activeSwipeHolder
                                instanceof
                                ConversationAdapter.ConversationViewHolder heldHolder) {
                            if (swipeAboveThreshold) {
                                // Commit here (not in onSwiped): ItemTouchHelper's
                                // own swipe NEVER succeeds (getSwipeThreshold is
                                // impossible), so it just cancels back to 0 and
                                // leaves no stuck off-screen state that would make
                                // the row un-tappable / re-commit on next touch.
                                // We mark read + run our own fly-out instead.
                                final int position =
                                        heldHolder.getBindingAdapterPosition();
                                if (position >= 0 && position < conversations.size()) {
                                    final Conversation conversation =
                                            conversations.get(position);
                                    final View heldFrame = heldHolder.binding.frame;
                                    swipeCommittedFrames.add(heldFrame);
                                    swipeControlledFrames.add(heldFrame);
                                    heldFrame.setTranslationX(lastSwipeVisibleDx);
                                    final var activity = requireXmppActivity();
                                    if (activity.xmppConnectionService != null) {
                                        activity.xmppConnectionService.sendReadMarker(
                                                conversation, null);
                                    }
                                    startSwipeFlyOutAndBack(heldHolder, position);
                                }
                                swipeAboveThreshold = false;
                            } else if (lastSwipeVisibleDx > 0f) {
                                // Released before the blue threshold — slide back
                                // smoothly (same speed as the committed return)
                                // instead of ItemTouchHelper's hard instant snap.
                                startSwipeSlideBack(heldHolder);
                            }
                        }
                        activeSwipeHolder = null;
                        activeSwipeUuid = null;
                        // Once ItemTouchHelper has claimed a swipe,
                        // RecyclerView routes the rest of the gesture
                        // (including ACTION_UP) to ItemTouchHelper, so the
                        // fragment's own OnItemTouchListener never sees the
                        // finger lift and never clears touchedRowPosition.
                        // Clear it here — reaching IDLE means the swipe is
                        // fully done — otherwise the top-of-refresh freeze
                        // would stay armed forever and the list would stop
                        // updating after the first swipe.
                        touchedRowPosition = RecyclerView.NO_POSITION;
                        // Swipe just ended; flush any refresh that arrived
                        // during the gesture.
                        tryFlushDeferredRefresh();
                    }
                    // ItemTouchHelper has selected this row for swiping —
                    // kill the multi-select long-press timer before it can
                    // fire mid-drag. This is the only reliable hook
                    // because once ItemTouchHelper captures the touch,
                    // setupMultiSelect()'s ACTION_MOVE handler stops
                    // receiving events and its slop check never runs.
                    if (swipeGestureActive && cancelPendingLongPress != null) {
                        cancelPendingLongPress.run();
                        cancelPendingLongPress = null;
                    }
                }

                @Override
                public void clearView(
                        @NonNull RecyclerView recyclerView,
                        @NonNull RecyclerView.ViewHolder viewHolder) {
                    swipeAboveThreshold = false;
                    final View clearedFrame =
                            viewHolder
                                            instanceof
                                            ConversationAdapter.ConversationViewHolder cvhFrame
                                    ? cvhFrame.binding.frame
                                    : null;
                    // Mid fly-out/bounce-back: the ValueAnimator owns THIS frame.
                    // Snapping it to 0 here would cut the animation short.
                    if (clearedFrame != null && swipeControlledFrames.contains(clearedFrame)) {
                        return;
                    }
                    swipeCommittedFrames.remove(clearedFrame);
                    if (viewHolder
                            instanceof
                            ConversationAdapter.ConversationViewHolder conversationViewHolder) {
                        // Belt-and-suspenders: explicitly snap the frame
                        // back before delegating to the default util.
                        conversationViewHolder.binding.frame.setTranslationX(0f);
                        conversationViewHolder.binding.frame.setTranslationY(0f);
                        conversationViewHolder.binding.swipeCheckMark.setVisibility(View.GONE);
                        getDefaultUIUtil().clearView(conversationViewHolder.binding.frame);
                    }
                }

                @Override
                public float getSwipeEscapeVelocity(final float defaultEscapeVelocity) {
                    return Float.MAX_VALUE;
                }

                @Override
                public void onSwiped(
                        final RecyclerView.ViewHolder viewHolder, final int direction) {
                    // Never reached: getSwipeThreshold / escape-velocity make a
                    // success impossible, so ItemTouchHelper only ever cancels.
                    // The actual commit (mark read + fly-out) is done in
                    // onSelectedChanged when our 30% threshold was crossed.
                }

                /**
                 * Commit animation: from the released drag position the row
                 * slides all the way out to the right, holds for a beat fully
                 * off-screen, then slides smoothly back to its place — with a
                 * haptic as it reaches full-out / starts coming back. The chat
                 * is already marked read (onSwiped), so the notifyItemChanged at
                 * the end drops the unread badge as it settles.
                 */
                private void startSwipeFlyOutAndBack(
                        final ConversationAdapter.ConversationViewHolder cvh, final int position) {
                    final View frame = cvh.binding.frame;
                    // Cancel only THIS row's prior animator (a re-swipe of the
                    // same row), never another row's in-flight animation.
                    final android.animation.Animator existing =
                            swipeFrameAnimators.remove(frame);
                    if (existing != null) {
                        existing.cancel();
                    }
                    swipeControlledFrames.add(frame);
                    // Continue from where the finger released (lastSwipeVisibleDx),
                    // not the frame's current translationX — which the framework
                    // recovery already snapped back to 0 before onSwiped fired.
                    final float startX = lastSwipeVisibleDx;
                    frame.setTranslationX(startX);
                    final int width = ((View) frame.getParent()).getWidth();
                    // Out: decelerate so it moves immediately (no slow accelerate
                    // start that reads as a hesitation/bounce) and clearly
                    // arrives fully off-screen.
                    final android.animation.ValueAnimator out =
                            android.animation.ValueAnimator.ofFloat(startX, width);
                    out.setDuration(200L);
                    out.setInterpolator(new android.view.animation.DecelerateInterpolator());
                    out.addUpdateListener(
                            a -> {
                                // Only drive the frame while it's still ours. If
                                // the holder was recycled to another row, it's no
                                // longer in swipeControlledFrames and we must not
                                // keep translating it (that shifted unrelated rows).
                                if (swipeControlledFrames.contains(frame)) {
                                    frame.setTranslationX((float) a.getAnimatedValue());
                                }
                            });
                    out.addListener(
                            new android.animation.AnimatorListenerAdapter() {
                                @Override
                                public void onAnimationEnd(final android.animation.Animator a) {
                                    triggerMarkReadHaptic(frame);
                                    // Rebind the row to its now-read styling while
                                    // it's fully off-screen — unread badge gone AND
                                    // the bold title / preview back to normal — so
                                    // it slides back in looking fully read, not just
                                    // badge-less. onBindViewHolder zeroes the frame
                                    // translation (its recycle defence), so restore
                                    // the off-screen offset right after to keep the
                                    // slide-back intact. Safe mid-flight because
                                    // refresh is frozen, so `position` can't shift.
                                    // Skip if the holder was recycled away to a
                                    // different row mid-flight — rebinding it then
                                    // would stamp stale data onto an unrelated row.
                                    if (conversationsAdapter != null
                                            && swipeControlledFrames.contains(frame)) {
                                        final float offX = frame.getTranslationX();
                                        conversationsAdapter.onBindViewHolder(cvh, position);
                                        frame.setTranslationX(offX);
                                    }
                                }
                            });
                    // Back: a short hold fully out, then a smooth slide back in.
                    final android.animation.ValueAnimator back =
                            android.animation.ValueAnimator.ofFloat(width, 0f);
                    back.setStartDelay(80L);
                    back.setDuration(340L);
                    back.setInterpolator(new android.view.animation.DecelerateInterpolator());
                    back.addUpdateListener(
                            a -> {
                                if (swipeControlledFrames.contains(frame)) {
                                    frame.setTranslationX((float) a.getAnimatedValue());
                                }
                            });
                    final android.animation.AnimatorSet set =
                            new android.animation.AnimatorSet();
                    set.playSequentially(out, back);
                    set.addListener(
                            new android.animation.AnimatorListenerAdapter() {
                                @Override
                                public void onAnimationEnd(final android.animation.Animator a) {
                                    finishSwipeFly(frame, position);
                                }

                                @Override
                                public void onAnimationCancel(final android.animation.Animator a) {
                                    finishSwipeFly(frame, position);
                                }
                            });
                    swipeFrameAnimators.put(frame, set);
                    set.start();
                }

                private void finishSwipeFly(final View frame, final int position) {
                    swipeControlledFrames.remove(frame);
                    swipeCommittedFrames.remove(frame);
                    swipeFrameAnimators.remove(frame);
                    if (frame != null) {
                        frame.setTranslationX(0f);
                        frame.setTranslationY(0f);
                    }
                    // Now that the row has settled, rebind it so the unread
                    // badge / bold styling drop (data was marked read on commit).
                    if (conversationsAdapter != null) {
                        conversationsAdapter.notifyItemChanged(position);
                    }
                    if (getActivity() instanceof ConversationsActivity ca) {
                        ca.onChatListInteractionFinished();
                    }
                    tryFlushDeferredRefresh();
                    if (binding != null && binding.list != null) {
                        binding.list.post(
                                ConversationsOverviewFragment.this
                                        ::resetStrayFrameTranslations);
                    }
                }

                /**
                 * Safety net for the pre-commit hold in onSelectedChanged: if
                 * onSwiped somehow never arrived to start the fly-out (shouldn't
                 * happen — the commit threshold and swipeAboveThreshold use the
                 * same value), un-freeze the list so it can't get stuck.
                 */
                /**
                 * Sub-threshold release: slide the row back to rest with the
                 * same decelerate feel/speed as the committed fly-back (which
                 * covers a full width in 340ms), scaled to the shorter cancel
                 * distance. Marks the frame controlled so ItemTouchHelper's own
                 * (instant) cancel recovery and clearView don't snap it.
                 */
                private void startSwipeSlideBack(
                        final ConversationAdapter.ConversationViewHolder holder) {
                    final View frame = holder.binding.frame;
                    final android.animation.Animator existing =
                            swipeFrameAnimators.remove(frame);
                    if (existing != null) {
                        existing.cancel();
                    }
                    swipeControlledFrames.add(frame);
                    final float startX = lastSwipeVisibleDx;
                    frame.setTranslationX(startX);
                    final int width = ((View) frame.getParent()).getWidth();
                    final android.animation.ValueAnimator back =
                            android.animation.ValueAnimator.ofFloat(startX, 0f);
                    final long dur = width > 0
                            ? Math.max(120L, (long) (340L * (startX / width)))
                            : 200L;
                    back.setDuration(dur);
                    back.setInterpolator(new android.view.animation.DecelerateInterpolator());
                    back.addUpdateListener(
                            a -> {
                                if (swipeControlledFrames.contains(frame)) {
                                    frame.setTranslationX((float) a.getAnimatedValue());
                                }
                            });
                    back.addListener(
                            new android.animation.AnimatorListenerAdapter() {
                                @Override
                                public void onAnimationEnd(final android.animation.Animator a) {
                                    finishSwipeSlideBack(holder);
                                }

                                @Override
                                public void onAnimationCancel(final android.animation.Animator a) {
                                    finishSwipeSlideBack(holder);
                                }
                            });
                    swipeFrameAnimators.put(frame, back);
                    back.start();
                }

                private void finishSwipeSlideBack(
                        final ConversationAdapter.ConversationViewHolder holder) {
                    final View frame = holder.binding.frame;
                    swipeControlledFrames.remove(frame);
                    swipeCommittedFrames.remove(frame);
                    swipeAboveThreshold = false;
                    swipeFrameAnimators.remove(frame);
                    if (holder != null) {
                        holder.binding.frame.setTranslationX(0f);
                        holder.binding.frame.setTranslationY(0f);
                        holder.binding.swipeCheckMark.setVisibility(View.GONE);
                    }
                    if (getActivity() instanceof ConversationsActivity ca) {
                        ca.onChatListInteractionFinished();
                    }
                    tryFlushDeferredRefresh();
                    if (binding != null && binding.list != null) {
                        binding.list.post(
                                ConversationsOverviewFragment.this
                                        ::resetStrayFrameTranslations);
                    }
                }

                private void recoverStuckSwipeFly(final View frame) {
                    if (!swipeControlledFrames.contains(frame)
                            || swipeFrameAnimators.get(frame) != null) {
                        return; // the real animation took over — nothing to do
                    }
                    swipeControlledFrames.remove(frame);
                    swipeCommittedFrames.remove(frame);
                    swipeAboveThreshold = false;
                    if (conversationsAdapter != null) {
                        conversationsAdapter.notifyDataSetChanged();
                    }
                    if (getActivity() instanceof ConversationsActivity ca) {
                        ca.onChatListInteractionFinished();
                    }
                    tryFlushDeferredRefresh();
                    if (binding != null && binding.list != null) {
                        binding.list.post(
                                ConversationsOverviewFragment.this
                                        ::resetStrayFrameTranslations);
                    }
                }
            };

    /**
     * True while the current finger-down landed on a row avatar — i.e. a
     * mark-read swipe is armed. The activity's tab-swipe gesture detector
     * queries this so it can yield a right-swipe that started on an avatar
     * to the mark-read gesture instead of consuming it for a tab swap.
     */
    public boolean isAvatarSwipeArmed() {
        return swipeFromAvatarAllowed;
    }

    private final MenuProvider menuProvider =
            new MenuProvider() {
                @Override
                public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                    if (isHidden()) return;
                    menuInflater.inflate(R.menu.fragment_conversations_overview, menu);
                    AccountUtils.showHideMenuItems(menu);
                    final MenuItem privacyPolicyMenuItem =
                            menu.findItem(R.id.action_privacy_policy);
                    privacyPolicyMenuItem.setVisible(
                            BuildConfig.PRIVACY_POLICY != null
                                    && QuickConversationsService.isPlayStoreFlavor());
                }

                @Override
                public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                    final var id = menuItem.getItemId();
                    if (id == R.id.action_search) {
                        // Remember where the user was so back from
                        // SearchActivity returns to that state (here:
                        // chat list / overview → null origin).
                        final Conversation openConv =
                                ConversationFragment.getConversation(getActivity());
                        SearchActivity.setNextOriginConversationUuid(
                                openConv == null ? null : openConv.getUuid());
                        startActivity(new Intent(getActivity(), SearchActivity.class));
                        return true;
                    } else if (id == R.id.action_easy_invite) {
                        selectAccountToStartEasyInvite();
                        return true;
                    } else {
                        return false;
                    }
                }
            };

    private ItemTouchHelper touchHelper;

    public static Conversation getSuggestion(final FragmentActivity activity) {
        final Conversation exception;
        Fragment fragment =
                activity.getSupportFragmentManager().findFragmentById(R.id.main_fragment);
        if (fragment instanceof ConversationsOverviewFragment conversationsOverviewFragment) {
            exception = conversationsOverviewFragment.swipedConversation.peek();
        } else {
            exception = null;
        }
        return getSuggestion(activity, exception);
    }

    public static @Nullable Conversation getSuggestion(
            final FragmentActivity activity, final Conversation exception) {
        Fragment fragment =
                activity.getSupportFragmentManager().findFragmentById(R.id.main_fragment);
        if (fragment instanceof ConversationsOverviewFragment conversationsOverviewFragment) {
            final var conversations = conversationsOverviewFragment.conversations;
            final var filtered = Collections2.filter(conversations, c -> c != exception);
            if (filtered.isEmpty()) {
                return null;
            } else {
                return Iterables.getFirst(filtered, null);
            }
        }
        return null;
    }

    public void onViewCreated(@NonNull final View view, final Bundle savedInstanceState) {
        requireActivity()
                .addMenuProvider(menuProvider, getViewLifecycleOwner(), Lifecycle.State.RESUMED);
        if (savedInstanceState == null) {
            return;
        }
        pendingScrollState.push(savedInstanceState.getParcelable(STATE_SCROLL_POSITION));
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        this.binding = null;
        this.conversationsAdapter = null;
        this.touchHelper = null;
    }

    @Override
    public void onPause() {
        pendingActionHelper.execute();
        exitMultiSelectMode();
        super.onPause();
    }

    @Override
    public View onCreateView(
            @NonNull final LayoutInflater inflater,
            ViewGroup container,
            Bundle savedInstanceState) {
        this.binding =
                DataBindingUtil.inflate(
                        inflater, R.layout.fragment_conversations_overview, container, false);
        // The FAB stays tap-only — keep arrow-key focus out of it so Down off
        // the last chat row can't land on it.
        this.binding.fab.setFocusable(false);
        this.binding.fab.setOnClickListener(
                (view) -> {
                    if (getActivity() instanceof ConversationsActivity activity) {
                        activity.clearSearch();
                    }
                    StartConversationActivity.launch(getActivity());
                });

        this.conversationsAdapter =
                new ConversationAdapter(requireXmppActivity(), this.conversations);
        // When a row's frame is recycled to a different position, drop it from
        // the swipe-gesture state so an in-flight animator stops translating it
        // (which otherwise shifted unrelated rows) and the freeze on refresh
        // clears even if a committed fly-out never finishes for it.
        this.conversationsAdapter.setOnFrameRecycledListener(
                frame -> {
                    swipeControlledFrames.remove(frame);
                    swipeCommittedFrames.remove(frame);
                });
        this.conversationsAdapter.setConversationClickListener(
                (view, conversation) -> {
                    // While a selection is in play, a tap toggles that row's
                    // selection instead of opening the chat. Gating it here
                    // (not only in the touch interceptor) is the reliable fix —
                    // the interceptor can miss the tap (e.g. findChildViewUnder
                    // returning null) and let the chat open.
                    if (multiSelectMode) {
                        toggleConversationSelection(conversation);
                        return;
                    }
                    if (getActivity() instanceof OnConversationSelected callback) {
                        callback.onConversationSelected(conversation);
                    } else {
                        Log.w(
                                ConversationsOverviewFragment.class.getCanonicalName(),
                                "Activity does not implement OnConversationSelected");
                    }
                });
        this.binding.list.setAdapter(this.conversationsAdapter);
        this.binding.list.setLayoutManager(
                new LinearLayoutManager(getActivity(), LinearLayoutManager.VERTICAL, false));
        // Turn off change animations. With them on, a notifyItemChanged (e.g. a
        // presence/status flip during reconnect) cross-fades the row by binding
        // a *new* ViewHolder and recycling the old one — which silently drops
        // keyboard focus off the highlighted chat, so the D-pad cursor jumps
        // out of the list (back to the tab / off-screen). Reusing the same
        // ViewHolder for in-place changes keeps focus put and removes the
        // flicker.
        final var itemAnimator = this.binding.list.getItemAnimator();
        if (itemAnimator instanceof androidx.recyclerview.widget.SimpleItemAnimator sia) {
            sia.setSupportsChangeAnimations(false);
        }
        this.touchHelper = new ItemTouchHelper(this.callback);
        this.touchHelper.attachToRecyclerView(this.binding.list);
        setupMultiSelect();
        // Back from a single-pane chat recreates this view; the framework then
        // hands keyboard focus to the first row during the next layout pass.
        // When a Back-restore is pending, block descendant focus now so that
        // default-focus can't flash onto row 0 — attemptRestoreRowFocus unblocks
        // it the instant it focuses the row the user actually came from.
        restoreFocusSuppressed = false;
        if (getActivity() instanceof ConversationsActivity ca
                && ca.peekPendingBackFocusUuid() != null) {
            restoreFocusOriginalDescendancy = binding.list.getDescendantFocusability();
            binding.list.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            restoreFocusSuppressed = true;
        }
        return binding.getRoot();
    }

    @Override
    public void onBackendConnected() {
        refresh();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle bundle) {
        super.onSaveInstanceState(bundle);
        ScrollState scrollState = getScrollState();
        if (scrollState != null) {
            bundle.putParcelable(STATE_SCROLL_POSITION, scrollState);
        }
    }

    private ScrollState getScrollState() {
        if (this.binding == null) {
            return null;
        }
        if (this.binding.list.getLayoutManager()
                instanceof LinearLayoutManager linearLayoutManager) {
            final int position = linearLayoutManager.findFirstVisibleItemPosition();
            final View view = this.binding.list.getChildAt(0);
            if (view != null) {
                return new ScrollState(position, view.getTop());
            } else {
                return new ScrollState(position, 0);
            }
        }
        return null;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (requireXmppActivity().xmppConnectionService != null) {
            refresh();
        }
    }

    private void selectAccountToStartEasyInvite() {
        final var accountPicker = new AccountPickerDialog.EasyInvite(requireXmppActivity());
        accountPicker.pick(
                account -> {
                    EasyOnboardingInviteActivity.launch(account, requireContext());
                });
    }

    /**
     * Run a queued refresh once both the swipe is IDLE and the finger
     * is off the screen. Called from every event that could clear
     * either side of the interaction — onSelectedChanged transitioning
     * to IDLE and the multi-select listener's ACTION_UP / ACTION_CANCEL.
     */
    private void tryFlushDeferredRefresh() {
        // Still mid-gesture (or mid fly-out animation) — nothing to flush yet.
        if (swipeGestureActive) return;
        if (touchedRowPosition != RecyclerView.NO_POSITION) return;
        if (isSwipeFlyActive()) return;
        // The finger is fully off the list. Let the activity replay any
        // refreshUiReal() pass (filter-tab badges, title) it suppressed
        // while we were swiping. Done unconditionally — the activity may
        // have deferred even when our own refresh() wasn't called.
        if (getActivity() instanceof ConversationsActivity ca) {
            ca.onChatListInteractionFinished();
        }
        if (!refreshDeferredDuringTouch) return;
        refreshDeferredDuringTouch = false;
        if (binding != null && binding.list != null) {
            binding.list.post(this::refresh);
        }
    }

    /**
     * True from the moment a finger touches a chat row through the end of an
     * ItemTouchHelper swipe. While this holds, the activity suppresses its
     * whole refreshUiReal() pass and refresh() freezes the list, so an
     * in-flight swipe can never be disturbed by incoming data.
     */
    public boolean isListInteractionActive() {
        return swipeGestureActive
                || touchedRowPosition != RecyclerView.NO_POSITION
                || isSwipeFlyActive();
    }

    /**
     * Item count of whichever adapter is currently attached to the list. During
     * a search this is the {@link ChatSearchAdapter} (conversation hits plus
     * contact/message hits), not the plain conversation adapter — so keyboard
     * navigation must measure against this, not {@code conversationsAdapter},
     * or it would stop partway through the search results.
     */
    private int activeListItemCount() {
        if (binding == null || binding.list == null) {
            return 0;
        }
        final RecyclerView.Adapter<?> adapter = binding.list.getAdapter();
        return adapter == null ? 0 : adapter.getItemCount();
    }

    /** True when the list currently has at least one (chat or search) row. */
    public boolean hasListItems() {
        return activeListItemCount() > 0;
    }

    /**
     * Move keyboard focus onto the first row of the list (chat or search
     * result). Used by the activity when the user presses Down from the search
     * bar. Returns false when the list is empty or not laid out yet.
     */
    public boolean focusFirstItem() {
        if (binding == null || binding.list == null || activeListItemCount() <= 0) {
            return false;
        }
        final RecyclerView list = binding.list;
        // Pin row 0 to the very top of the list viewport first, so the focused
        // row sits fully below the tab bar instead of half-tucked under it,
        // then request focus once it's laid out there.
        final RecyclerView.LayoutManager lm = list.getLayoutManager();
        if (lm instanceof LinearLayoutManager llm) {
            llm.scrollToPositionWithOffset(0, 0);
        } else {
            list.scrollToPosition(0);
        }
        list.post(() -> {
            if (binding == null || binding.list == null) {
                return;
            }
            final RecyclerView.ViewHolder h =
                    binding.list.findViewHolderForAdapterPosition(0);
            if (h != null && h.itemView != null) {
                h.itemView.requestFocus();
            }
        });
        return true;
    }

    /**
     * Like {@link #focusFirstItem()} but resumes from the first fully-visible row
     * instead of jumping back to the top of the list. Used when arrow-Down drops
     * into the list (e.g. after scrolling, switching to Stories, and back) so the
     * cursor starts where the user is actually looking, not at position 0.
     */
    public boolean focusFirstVisibleItem() {
        if (binding == null || binding.list == null || activeListItemCount() <= 0) {
            return false;
        }
        final RecyclerView list = binding.list;
        final RecyclerView.LayoutManager lm = list.getLayoutManager();
        if (!(lm instanceof LinearLayoutManager llm)) {
            return focusFirstItem();
        }
        int pos = llm.findFirstCompletelyVisibleItemPosition();
        if (pos == RecyclerView.NO_POSITION) {
            pos = llm.findFirstVisibleItemPosition();
        }
        if (pos == RecyclerView.NO_POSITION) {
            return focusFirstItem();
        }
        final int target = pos;
        final RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(target);
        if (h != null && h.itemView != null) {
            h.itemView.requestFocus();
            return true;
        }
        list.scrollToPosition(target);
        list.post(() -> {
            if (binding == null || binding.list == null) {
                return;
            }
            final RecyclerView.ViewHolder vh =
                    binding.list.findViewHolderForAdapterPosition(target);
            if (vh != null && vh.itemView != null) {
                vh.itemView.requestFocus();
            }
        });
        return true;
    }

    /**
     * Like {@link #focusFirstVisibleItem()}, but PINS the scroll so RecyclerView's
     * focus-align can't nudge the list. Used by {@link #restoreScrollPosition} on
     * return from a chat: focusing the first visible row gives an immediate
     * Up/Down anchor, but the focus grab's requestChildRectangleOnScreen would
     * otherwise shift the list a few pixels — and, fed back into the saved
     * position, it drifts (oscillates) on every enter/return cycle.
     */
    public boolean focusFirstVisibleItemQuiet() {
        if (binding == null || binding.list == null || activeListItemCount() <= 0) {
            return false;
        }
        final RecyclerView list = binding.list;
        if (!(list.getLayoutManager() instanceof LinearLayoutManager llm)) {
            return false;
        }
        int pos = llm.findFirstCompletelyVisibleItemPosition();
        if (pos == RecyclerView.NO_POSITION) {
            pos = llm.findFirstVisibleItemPosition();
        }
        if (pos == RecyclerView.NO_POSITION) {
            return false;
        }
        final RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(pos);
        if (h == null || h.itemView == null) {
            return false;
        }
        // Capture the exact scroll, focus the row, then restore it — so the focus
        // grab never shifts the list (and the saved position stays stable across
        // enter/return cycles).
        final int anchorPos = llm.findFirstVisibleItemPosition();
        final View anchor =
                anchorPos != RecyclerView.NO_POSITION ? llm.findViewByPosition(anchorPos) : null;
        final int anchorTop = anchor != null ? anchor.getTop() - list.getPaddingTop() : 0;
        // Hold the keyboard anchor here WITHOUT showing its highlight: the row is
        // focused so Up/Down work at once, but the highlight stays hidden until the
        // user actually navigates off it (then the adjacent row highlights as
        // usual). Avoids a highlight appearing just from arriving on the tab.
        suppressRowFocusHighlightOnce(h.itemView);
        h.itemView.requestFocus();
        if (anchorPos != RecyclerView.NO_POSITION) {
            llm.scrollToPositionWithOffset(anchorPos, anchorTop);
        }
        return true;
    }

    /** Put keyboard focus on the row for {@code uuid} (scrolled clear of the
     *  tabs), e.g. when returning to the overview from that chat. Returns false
     *  when the chat isn't in the current (filtered) list, so the caller can
     *  fall back to the tabs. */
    public boolean focusConversation(final String uuid) {
        if (binding == null || binding.list == null || uuid == null) {
            return false;
        }
        boolean present = false;
        for (final Conversation c : conversations) {
            if (uuid.equals(c.getUuid())) {
                present = true;
                break;
            }
        }
        if (!present) {
            return false;
        }
        attemptRestoreRowFocus(uuid, 0);
        return true;
    }

    /** True while one or more chats are selected (multi-select mode). */
    public boolean isMultiSelectActive() {
        return multiSelectMode;
    }

    /** Move the highlight one row up ({@code delta=-1}) or down ({@code delta=1})
     *  while selecting. Anchored on the currently focused row, or — when none
     *  holds focus (e.g. after a touch tap) — on the last toggled item. The
     *  highlight only moves; it doesn't change the selection. */
    public boolean moveSelectionFocus(final int delta) {
        if (binding == null || binding.list == null) {
            return false;
        }
        int anchor = RecyclerView.NO_POSITION;
        final View focused = binding.list.findFocus();
        final View item = focused == null ? null : binding.list.findContainingItemView(focused);
        if (item != null) {
            anchor = binding.list.getChildAdapterPosition(item);
        }
        if (anchor == RecyclerView.NO_POSITION) {
            anchor = positionOfConversation(lastToggledUuid);
        }
        if (anchor == RecyclerView.NO_POSITION) {
            return true;
        }
        final int target = anchor + delta;
        if (target < 0 || target >= conversations.size()) {
            return true; // at an end — consume, don't escape the list
        }
        final RecyclerView.ViewHolder vh = binding.list.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView != null) {
            vh.itemView.requestFocus();
            ensureRowBelowTabs(target);
        } else {
            binding.list.scrollToPosition(target);
            binding.list.post(() -> {
                if (binding == null || binding.list == null) return;
                final RecyclerView.ViewHolder h =
                        binding.list.findViewHolderForAdapterPosition(target);
                if (h != null && h.itemView != null) {
                    h.itemView.requestFocus();
                    ensureRowBelowTabs(target);
                }
            });
        }
        return true;
    }

    private int positionOfConversation(final String uuid) {
        if (uuid == null) {
            return RecyclerView.NO_POSITION;
        }
        for (int i = 0; i < conversations.size(); i++) {
            if (uuid.equals(conversations.get(i).getUuid())) {
                return i;
            }
        }
        return RecyclerView.NO_POSITION;
    }

    /** Exit selection mode if active (Android Back). Returns true when it did. */
    public boolean exitMultiSelectIfActive() {
        if (multiSelectMode) {
            exitMultiSelectMode();
            return true;
        }
        return false;
    }

    /** Selection-mode keyboard shortcuts: p pin, n notifications, x close
     *  (archive), h clear history, and s/Space/Enter toggle the focused row.
     *  Only valid while selecting; other keys are no-ops here (the caller
     *  consumes them so nothing opens the search bar). */
    public void handleSelectionShortcut(final int keyCode) {
        if (!multiSelectMode) {
            return;
        }
        if (!new eu.siacs.conversations.AppSettings(requireContext()).isKeyboardShortcuts()) {
            return;
        }
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_P:
                onSelectionPinClicked();
                break;
            case android.view.KeyEvent.KEYCODE_N:
                onSelectionMuteClicked();
                break;
            case android.view.KeyEvent.KEYCODE_M:
            case android.view.KeyEvent.KEYCODE_R:
                onSelectionMarkReadClicked();
                break;
            case android.view.KeyEvent.KEYCODE_X:
                onSelectionArchiveClicked();
                break;
            case android.view.KeyEvent.KEYCODE_H:
                onSelectionDeleteClicked();
                break;
            case android.view.KeyEvent.KEYCODE_S:
            case android.view.KeyEvent.KEYCODE_SPACE:
            case android.view.KeyEvent.KEYCODE_ENTER:
            case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                handleSelectionKey(keyCode);
                break;
            default:
                break;
        }
    }

    /** Keyboard select/deselect of the focused conversation row: 's' always
     *  toggles (entering selection mode); Space/Enter toggle only while already
     *  selecting (otherwise they fall through to open the chat). Returns true
     *  when consumed. */
    public boolean handleSelectionKey(final int keyCode) {
        if (binding == null || binding.list == null) {
            return false;
        }
        // Starting multi-select from Space/Enter/Center is a keyboard shortcut;
        // when off, let the key fall through so Enter just opens the focused chat.
        if (!new eu.siacs.conversations.AppSettings(requireContext()).isKeyboardShortcuts()) {
            return false;
        }
        final View focused = binding.list.findFocus();
        final View item = focused == null ? null : binding.list.findContainingItemView(focused);
        if (item == null) {
            return false;
        }
        final int pos = binding.list.getChildAdapterPosition(item);
        if (pos == RecyclerView.NO_POSITION || pos < 0 || pos >= conversations.size()) {
            return false;
        }
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_S:
                toggleConversationSelection(pos);
                return true;
            case android.view.KeyEvent.KEYCODE_SPACE:
            case android.view.KeyEvent.KEYCODE_ENTER:
            case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                if (multiSelectMode) {
                    toggleConversationSelection(pos);
                    return true;
                }
                return false; // not selecting → let Enter open the chat
            default:
                return false;
        }
    }

    /** True when {@code view} is (inside) a row of this list. */
    public boolean isListItemFocused(final View view) {
        if (binding == null || binding.list == null || view == null) {
            return false;
        }
        return binding.list.findContainingItemView(view) != null;
    }

    /** True when {@code view} belongs to the first (position 0) row. */
    public boolean isFirstListItemFocused(final View view) {
        if (binding == null || binding.list == null || view == null) {
            return false;
        }
        final View item = binding.list.findContainingItemView(view);
        return item != null && binding.list.getChildAdapterPosition(item) == 0;
    }

    /** True when {@code view} belongs to the last row of the list. */
    public boolean isLastListItemFocused(final View view) {
        if (binding == null || binding.list == null || view == null) {
            return false;
        }
        final View item = binding.list.findContainingItemView(view);
        return item != null
                && binding.list.getChildAdapterPosition(item) == activeListItemCount() - 1;
    }

    /**
     * Move keyboard focus from the row containing {@code current} to the row
     * {@code delta} positions away, scrolling it into view first if needed.
     * Moving focus ourselves (instead of letting the framework's D-pad focus
     * search do it) avoids the platform navigation "tick" sound. Returns false
     * when there's no row in that direction.
     */
    public boolean focusAdjacentItem(final View current, final int delta) {
        if (binding == null || binding.list == null || current == null) {
            return false;
        }
        final View item = binding.list.findContainingItemView(current);
        if (item == null) {
            return false;
        }
        // First Up/Down after returning to a scrolled tab: the anchor row already
        // holds focus but its highlight was suppressed. Reveal it here WITHOUT
        // moving, so this press shows the current position; the next press then
        // moves to an adjacent row as usual.
        if (suppressedAnchorView != null && item == suppressedAnchorView) {
            restoreAnchorHighlight(item);
            return true;
        }
        final int pos = binding.list.getChildAdapterPosition(item);
        if (pos == RecyclerView.NO_POSITION) {
            return false;
        }
        final int target = pos + delta;
        if (target < 0 || target >= activeListItemCount()) {
            return false;
        }
        final RecyclerView.ViewHolder vh = binding.list.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView != null) {
            vh.itemView.requestFocus();
            ensureRowBelowTabs(target);
            return true;
        }
        // Target row isn't laid out yet — scroll it in, then focus it.
        binding.list.scrollToPosition(target);
        binding.list.post(() -> {
            if (binding == null || binding.list == null) {
                return;
            }
            final RecyclerView.ViewHolder h = binding.list.findViewHolderForAdapterPosition(target);
            if (h != null && h.itemView != null) {
                h.itemView.requestFocus();
                ensureRowBelowTabs(target);
            }
        });
        return true;
    }

    /** How far the list extends under the filter-tabs bar (0 if it doesn't). */
    private int tabBarOverlapPx() {
        final var activity = getActivity();
        if (activity == null || binding == null || binding.list == null) {
            return 0;
        }
        final View tabs = activity.findViewById(R.id.filter_tabs);
        if (tabs == null || tabs.getVisibility() != View.VISIBLE) {
            return 0;
        }
        final int[] tabLoc = new int[2];
        tabs.getLocationOnScreen(tabLoc);
        final int[] listLoc = new int[2];
        binding.list.getLocationOnScreen(listLoc);
        return Math.max(0, (tabLoc[1] + tabs.getHeight()) - listLoc[1]);
    }

    /** Keep the focused row clear of the filter-tabs bar overlaying the list's
     *  top — otherwise navigating up leaves the top row tucked under the tabs. */
    private void ensureRowBelowTabs(final int target) {
        if (binding == null || binding.list == null) {
            return;
        }
        // Usable top: below the filter-tabs bar when it overlaps the list, else
        // the list's own top (0). Don't bail when there's no overlap — arrowing
        // up to the top row leaves it scrolled mostly off the top (only a sliver
        // showing under the tabs), so it still needs pinning into full view.
        final int overlap = Math.max(0, tabBarOverlapPx());
        final RecyclerView.ViewHolder vh = binding.list.findViewHolderForAdapterPosition(target);
        if (vh == null || vh.itemView == null) {
            return;
        }
        if (vh.itemView.getTop() < overlap) {
            final RecyclerView.LayoutManager lm = binding.list.getLayoutManager();
            if (lm instanceof LinearLayoutManager llm) {
                llm.scrollToPositionWithOffset(target, overlap);
            }
        }
    }

    /**
     * Single-row visible-state fingerprint — chat identity, unread
     * count, last-message timestamp, and incoming chat state. Lets
     * refresh() decide which rows changed individually without forcing a
     * full rebind, which would disrupt an in-flight swipe on a different
     * (or even the same) row.
     */
    private static long perRowHash(final Conversation c) {
        long h = 1L;
        final String uuid = c.getUuid();
        h = 31L * h + (uuid == null ? 0 : uuid.hashCode());
        h = 31L * h + c.unreadCount();
        try {
            h = 31L * h + c.getLatestMessage().getTimeSent();
        } catch (final Throwable ignored) {
            // getLatestMessage shouldn't throw; if it ever does, the
            // UUID + unreadCount portion still catches "new message"
            // cases that involve a count change.
        }
        // Fold in the incoming chat state so a contact starting/stopping
        // composing flips this row's hash — without it the "typing…"
        // preview (ConversationAdapter.getIncomingTypingPreview) would
        // never repaint, since a chat-state stanza changes no other field
        // here. Mirrors the source the in-chat indicator reads.
        try {
            if (c.getMode() == Conversational.MODE_SINGLE) {
                final var connection = c.getAccount().getXmppConnection();
                if (connection != null) {
                    final var state =
                            connection
                                    .getManager(ChatStateManager.class)
                                    .getIncoming(c.getAddress());
                    h = 31L * h + (state == null ? 0 : state.hashCode());
                }
            } else {
                final var usersChatState = c.getMucOptions().getUsersWithChatState(5);
                h = 31L * h + usersChatState.users().size();
                h = 31L * h
                        + (usersChatState.chatState() == null
                                ? 0
                                : usersChatState.chatState().hashCode());
            }
        } catch (final Throwable ignored) {
            // Chat state is best-effort decoration; never let it break the
            // core fingerprint.
        }
        return h;
    }

    @Override
    void refresh() {
        if (this.binding == null) {
            Log.d(
                    Config.LOGTAG,
                    "ConversationsOverviewFragment.refresh() skipped updated because view binding"
                            + " or activity was null");
            return;
        }
        // Hard freeze while the user is touching the list. From the
        // moment a finger goes down (touchedRowPosition, captured in
        // setupMultiSelect()'s ACTION_DOWN) through the entire
        // ItemTouchHelper swipe (swipeGestureActive) we touch NOTHING —
        // not the service, not allConversations, not the adapter's
        // backing `conversations` list, not the adapter itself. This is
        // the load-bearing guard: the previous code still ran
        // populateWithOrderedConversations() + applyFilter() (which does
        // conversations.clear() then rebuilds) on every incoming stanza
        // before deciding whether anything visible had changed, so even a
        // do-nothing "typing" notification cleared and rebuilt the list
        // out from under the in-flight swipe and let the gesture get
        // cancelled. By returning before any mutation, an incoming new
        // message (which would reorder rows), a chat-state typing
        // notification, a presence or avatar update — anything at all —
        // leaves the list byte-for-byte unchanged. No rebind, no
        // relayout, no child detach, so the swiped row stays glued
        // exactly under the finger and ItemTouchHelper's gesture survives.
        // The data catches up the instant the finger lifts, via
        // tryFlushDeferredRefresh().
        if (swipeGestureActive
                || touchedRowPosition != RecyclerView.NO_POSITION
                || isSwipeFlyActive()) {
            refreshDeferredDuringTouch = true;
            return;
        }
        final var activity = requireXmppActivity();
        final var service = activity.xmppConnectionService;
        if (service == null) {
            // Service not bound yet, or already unbound (e.g. activity
            // relaunch tearing down before the fragment finishes its
            // own teardown — onPause → exitMultiSelectMode →
            // hideChatsSelectionBar → invalidateActionBarTitle →
            // updateFilterTabs → setFilter → refresh). onBackendConnected
            // will re-call refresh once the binding comes back.
            return;
        }
        service.populateWithOrderedConversations(this.allConversations);
        if (isSearchActive()) {
            // Re-run the search against fresh data so newly opened/updated
            // chats appear without dropping the search session.
            applySearchQuery();
            return;
        }
        // Snapshot the UUID order AND each row's individual state BEFORE
        // applyFilter rewrites `conversations`. The order tells us
        // whether the rebind would reshuffle rows (the only event that
        // is allowed to abort an in-flight swipe). The per-row hashes
        // let us issue notifyItemChanged for chats that gained a new
        // message without moving — skipping the currently swiped row —
        // so the rest of the list still updates without disturbing the
        // gesture.
        final int beforeSize = conversations.size();
        final String[] beforeUuids = new String[beforeSize];
        final long[] beforeRowHashes = new long[beforeSize];
        for (int i = 0; i < beforeSize; i++) {
            final Conversation c = conversations.get(i);
            beforeUuids[i] = c.getUuid();
            beforeRowHashes[i] = perRowHash(c);
        }
        applyFilter();
        Conversation removed = this.swipedConversation.peek();
        if (removed != null) {
            if (removed.isRead()) {
                this.conversations.remove(removed);
            } else {
                pendingActionHelper.execute();
            }
        }
        final int afterSize = conversations.size();
        boolean orderUnchanged = (beforeSize == afterSize);
        if (orderUnchanged) {
            for (int i = 0; i < afterSize; i++) {
                if (!java.util.Objects.equals(
                        beforeUuids[i], conversations.get(i).getUuid())) {
                    orderUnchanged = false;
                    break;
                }
            }
        }
        // Detect whether anything user-visible actually changed. Order
        // shift or any per-row hash flip counts. Pure non-visible signals
        // (chat-state typing notifications, ping/idle stanzas, anything
        // that doesn't end up rendered as text/badge/timestamp on a row)
        // produce identical hashes and we bail without touching the
        // adapter or disturbing an in-flight swipe.
        boolean anyVisibleChange = !orderUnchanged;
        if (!anyVisibleChange) {
            for (int i = 0; i < afterSize; i++) {
                if (perRowHash(this.conversations.get(i)) != beforeRowHashes[i]) {
                    anyVisibleChange = true;
                    break;
                }
            }
        }
        if (!anyVisibleChange) {
            // Nothing on screen will change. Nothing to do. (A touch in
            // progress already returned at the top of refresh(), so by
            // here we know no finger is down and it's safe to notify.)
            return;
        }
        if (this.conversations.isEmpty()) {
            updateEmptyHintAppearance();
            this.binding.list.setVisibility(View.GONE);
            this.binding.emptyChatHint.setVisibility(View.VISIBLE);
            return;
        }
        this.binding.emptyChatHint.setVisibility(View.GONE);
        this.binding.list.setVisibility(View.VISIBLE);
        if (orderUnchanged) {
            int changed = 0;
            for (int i = 0; i < afterSize; i++) {
                if (perRowHash(this.conversations.get(i)) != beforeRowHashes[i]) {
                    this.conversationsAdapter.notifyItemChanged(i);
                    changed++;
                }
            }
        } else {
            // A full rebind drops keyboard focus, and the framework then snaps
            // it to the first row. Capture which chat was focused (by UUID, via
            // the pre-rebind order) and re-pin focus to that same chat at its
            // new position once the rebind settles — so a reorder during
            // connect/sync doesn't make the selection jump around.
            final String focusUuid = focusedRowConversationUuid(beforeUuids);
            this.conversationsAdapter.notifyDataSetChanged();
            final var scrollState = pendingScrollState.pop();
            if (scrollState != null) {
                setScrollPosition(scrollState);
            }
            restoreRowFocus(focusUuid);
        }
    }

    /**
     * UUID of the conversation whose row currently holds keyboard focus, mapped
     * through the pre-rebind order in {@code beforeUuids}. Null when focus isn't
     * on a row (e.g. it's in the search field) — in which case we must not
     * disturb it.
     */
    private String focusedRowConversationUuid(final String[] beforeUuids) {
        if (binding == null || binding.list == null) {
            return null;
        }
        final View focused = binding.list.findFocus();
        if (focused == null) {
            return null;
        }
        final View item = binding.list.findContainingItemView(focused);
        if (item == null) {
            return null;
        }
        final int pos = binding.list.getChildAdapterPosition(item);
        if (pos < 0 || pos >= beforeUuids.length) {
            return null;
        }
        return beforeUuids[pos];
    }

    /**
     * Re-focus the row for {@code uuid} (at its new position) after a rebind,
     * unless it already regained focus. No-op when the chat is gone or its row
     * isn't currently laid out.
     */
    private void restoreRowFocus(final String uuid) {
        if (uuid == null) {
            return;
        }
        attemptRestoreRowFocus(uuid, 0);
    }

    /**
     * Re-focus the row for {@code uuid} after a rebind, retrying across a few
     * layout passes. notifyDataSetChanged drops focus and the framework tries
     * to recover it by *position* (landing on whichever chat now sits where the
     * old one was) — so we re-resolve the chat by UUID each attempt and pull
     * focus back to it. The row may not be laid out on the first post (rebind
     * still pending, or it scrolled off after the reorder), hence the retry +
     * one scroll-into-view nudge.
     */
    /**
     * Lift the Back-restore descendant-focus block (see onCreateView) and put
     * the list back to its normal focusability. Idempotent.
     */
    private void clearRestoreFocusSuppression() {
        if (restoreFocusSuppressed && binding != null && binding.list != null) {
            binding.list.setDescendantFocusability(restoreFocusOriginalDescendancy);
        }
        restoreFocusSuppressed = false;
    }

    private void attemptRestoreRowFocus(final String uuid, final int attempt) {
        if (binding == null || binding.list == null) {
            clearRestoreFocusSuppression();
            return;
        }
        int target = -1;
        for (int i = 0; i < conversations.size(); i++) {
            if (uuid.equals(conversations.get(i).getUuid())) {
                target = i;
                break;
            }
        }
        if (target < 0) {
            // Not in the list. On Back from a chat (single-pane) the overview
            // fragment is recreated and its conversation list repopulates
            // ASYNCHRONOUSLY, so an empty list here just means "not loaded yet" —
            // keep retrying instead of giving up, which left the row unfocused
            // (the reported bug). A NON-empty list missing the uuid means the
            // chat is genuinely gone (archived/closed), so stop.
            if (conversations.isEmpty() && attempt < 12) {
                // Keep focus blocked while we wait for the list to populate.
                binding.list.post(() -> attemptRestoreRowFocus(uuid, attempt + 1));
            } else {
                clearRestoreFocusSuppression();
            }
            return;
        }
        final RecyclerView.ViewHolder vh =
                binding.list.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView != null) {
            // Unblock the instant before we focus, so the row can take focus and
            // the framework no longer has a pending default-focus to give row 0.
            clearRestoreFocusSuppression();
            if (!vh.itemView.hasFocus()) {
                vh.itemView.requestFocus();
            }
            ensureRowBelowTabs(target);
            // When the overview is restored on Back, the framework's own
            // default-focus pass lands on the first row a frame or two AFTER
            // us, stealing the highlight. Re-assert for a few frames so the
            // row the user came from wins the race.
            if (attempt < 6) {
                binding.list.post(() -> attemptRestoreRowFocus(uuid, attempt + 1));
            }
            return;
        }
        if (attempt >= 12) {
            clearRestoreFocusSuppression();
            return;
        }
        if (attempt == 1) {
            // Still not laid out after the first retry — it likely scrolled out
            // of view in the reorder; bring it back before trying again.
            binding.list.scrollToPosition(target);
        }
        binding.list.post(() -> attemptRestoreRowFocus(uuid, attempt + 1));
    }

    public void setFilter(int filter) {
        // Each tab keeps its OWN scroll position: save the outgoing filter's
        // before switching, restore the incoming one's after the re-filter. Only
        // on a REAL tab change — setFilter() is also called with the same filter
        // on every sync/refresh tick, and restoring then would yank the list back
        // to a stale offset mid-scroll (the "it reloads" jump).
        final boolean filterChanged = filter != this.currentFilter;
        // Remembered for forceListLayout(): a hard adapter re-bind is only needed
        // when the filter actually changed (the retained child views show the
        // wrong filter). On an unchanged filter the views are already correct.
        this.lastFilterChanged = filterChanged;
        if (binding != null && filterChanged) {
            saveScrollPosition(this.currentFilter);
        }
        this.currentFilter = filter;
        if (binding != null) {
            if (isSearchActive()) {
                applySearchQuery();
                return;
            }
            if (allConversations.isEmpty()) {
                // No data yet — need a full refresh
                refresh();
            } else {
                // Data already loaded — just re-filter and update adapter. The
                // unconditional notifyDataSetChanged keeps subtitles/badges
                // fresh on every sync tick; the adapter's stable item IDs keep
                // keyboard focus pinned to the same chat across the rebind, so
                // the D-pad cursor no longer drops to the tab.
                applyFilter();
                if (this.conversations.isEmpty()) {
                    updateEmptyHintAppearance();
                    this.binding.list.setVisibility(View.GONE);
                    this.binding.emptyChatHint.setVisibility(View.VISIBLE);
                } else {
                    this.binding.emptyChatHint.setVisibility(View.GONE);
                    this.binding.list.setVisibility(View.VISIBLE);
                    this.conversationsAdapter.notifyDataSetChanged();
                    if (filterChanged) {
                        restoreScrollPosition(filter);
                    }
                }
            }
        }
    }

    /**
     * Force the chat list to drop the previous filter's rows and rebind to the
     * current filter immediately. Called right after the overview is re-shown
     * returning from the Stories tab. setFilter()'s notifyDataSetChanged marks
     * the data changed, but a RecyclerView that was just un-hidden keeps drawing
     * its RETAINED child views (still bound to the old filter) for ~100ms until
     * the deferred post-show layout runs — that's the visible "flash". Re-setting
     * the adapter discards every current child view and binds fresh from the
     * now-filtered data in this frame, so the stale rows never reach the screen.
     * setAdapter resets the scroll to the top, so re-apply this tab's position.
     */
    public void forceListLayout() {
        if (binding == null || binding.list == null || conversationsAdapter == null) {
            return;
        }
        // Only when the filter actually changed (e.g. Direct -> Group). Then the
        // retained child views show the WRONG filter and would flash on the way
        // in; re-setting the adapter drops them. When the filter is unchanged
        // (Group -> Stories -> Group) the retained views are already correct —
        // leave them so they show instantly with no blank gap.
        if (!lastFilterChanged) {
            return;
        }
        binding.list.setAdapter(conversationsAdapter);
        restoreScrollPosition(currentFilter);
    }

    // Set by setFilter(): whether the most recent call actually changed the
    // filter. forceListLayout() hard-rebinds only then.
    private boolean lastFilterChanged = false;

    // Per-filter scroll memory: filter -> {firstVisiblePosition, topOffsetPx}.
    private final java.util.Map<Integer, int[]> scrollPositions = new java.util.HashMap<>();
    // True when the most recent setFilter() restored a scrolled (not-at-top)
    // position — the activity skips pinning focus to the tab so the first-visible
    // row highlight set here isn't immediately stolen back.
    private boolean lastRestoreScrolled = false;

    public boolean wasLastFilterScrolled() {
        return lastRestoreScrolled;
    }

    private void saveScrollPosition(final int filter) {
        if (binding == null || binding.list == null) {
            return;
        }
        if (binding.list.getLayoutManager() instanceof LinearLayoutManager llm) {
            final int pos = llm.findFirstVisibleItemPosition();
            if (pos == RecyclerView.NO_POSITION) {
                scrollPositions.remove(filter);
                return;
            }
            final View first = llm.findViewByPosition(pos);
            final int offset = first == null ? 0 : (first.getTop() - binding.list.getPaddingTop());
            scrollPositions.put(filter, new int[] {pos, offset});
        }
    }

    private void restoreScrollPosition(final int filter) {
        if (binding == null || binding.list == null
                || !(binding.list.getLayoutManager() instanceof LinearLayoutManager llm)) {
            return;
        }
        final int[] state = scrollPositions.get(filter);
        final int pos = state == null ? 0 : state[0];
        final int offset = state == null ? 0 : state[1];
        llm.scrollToPositionWithOffset(pos, offset);
        // If this tab isn't sitting at the very top, make the first visible row the
        // keyboard anchor so Up/Down navigate (with highlight) IMMEDIATELY on
        // return — but suppress that row's highlight until focus actually moves off
        // it (see focusFirstVisibleItemQuiet). So: no highlight just from arriving,
        // yet the first Up/Down highlights an adjacent row and moves, with no need
        // to press Down first. lastRestoreScrolled = true keeps the activity from
        // pinning focus back onto the tab and stealing this anchor.
        final boolean scrolled = pos > 0 || offset < 0;
        lastRestoreScrolled = scrolled;
        if (scrolled) {
            binding.list.post(
                    () -> {
                        if (binding != null && binding.list != null) {
                            focusFirstVisibleItemQuiet();
                        }
                    });
        }
    }

    /**
     * Hide {@code itemView}'s focus highlight (the state_focused foreground) until
     * focus next leaves it, then restore it. Lets a row hold the keyboard anchor on
     * arrival without showing its highlight; when the user moves away the row is
     * unfocused (highlight transparent anyway) and full opacity is restored so a
     * later recycle/focus shows the highlight normally.
     */
    private void suppressRowFocusHighlightOnce(final View itemView) {
        final android.graphics.drawable.Drawable fg = itemView.getForeground();
        if (fg == null) {
            return;
        }
        // mutate() so the alpha change is local to this row, not shared with every
        // other row via the drawable's constant state.
        final android.graphics.drawable.Drawable mfg = fg.mutate();
        itemView.setForeground(mfg);
        mfg.setAlpha(0);
        suppressedAnchorView = itemView;
        itemView.setOnFocusChangeListener(
                (v, hasFocus) -> {
                    if (!hasFocus) {
                        restoreAnchorHighlight(v);
                    }
                });
    }

    /** The row holding the keyboard anchor on return with its highlight hidden,
     *  or null. The first Up/Down reveals it (no move); see focusAdjacentItem. */
    private View suppressedAnchorView;

    /** Restore a suppressed anchor row's highlight foreground (and clear the
     *  one-shot listener/state), so its highlight draws normally again. */
    private void restoreAnchorHighlight(final View itemView) {
        if (itemView == null) {
            return;
        }
        final android.graphics.drawable.Drawable d = itemView.getForeground();
        if (d != null) {
            d.setAlpha(255);
        }
        itemView.invalidate();
        itemView.setOnFocusChangeListener(null);
        if (suppressedAnchorView == itemView) {
            suppressedAnchorView = null;
        }
    }

    /** Back step 1 from a highlighted row: hide the focused row's highlight while
     *  keeping the row FOCUSED (so Up/Down still work), so the next Back hands off
     *  to the tabs. Returns true if a visible highlight was dismissed; false if
     *  there's nothing to dismiss (no focused row, already suppressed, or no
     *  foreground) — the caller then proceeds to focus the tabs. */
    public boolean dismissRowHighlight() {
        if (binding == null || binding.list == null) {
            return false;
        }
        final View focused = binding.list.findFocus();
        if (focused == null) {
            return false;
        }
        // Walk up to the row itemView (a direct child of the list).
        View row = focused;
        while (row != null && row.getParent() != binding.list) {
            final android.view.ViewParent parent = row.getParent();
            row = (parent instanceof View) ? (View) parent : null;
        }
        if (row == null || row == suppressedAnchorView || row.getForeground() == null) {
            return false;
        }
        suppressRowFocusHighlightOnce(row);
        row.invalidate();
        return true;
    }

    public void setSearchQuery(final String query) {
        final String trimmed = query == null ? null : query.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            this.searchQuery = null;
            if (binding != null && binding.list.getAdapter() != conversationsAdapter) {
                binding.list.setAdapter(conversationsAdapter);
            }
            // Restore normal list state
            applyFilter();
            if (binding != null) {
                if (this.conversations.isEmpty()) {
                    updateEmptyHintAppearance();
                    binding.list.setVisibility(View.GONE);
                    binding.emptyChatHint.setVisibility(View.VISIBLE);
                } else {
                    binding.emptyChatHint.setVisibility(View.GONE);
                    binding.list.setVisibility(View.VISIBLE);
                    conversationsAdapter.notifyDataSetChanged();
                }
            }
            return;
        }
        this.searchQuery = trimmed;
        applySearchQuery();
    }

    private boolean isSearchActive() {
        return searchQuery != null && !searchQuery.isEmpty();
    }

    private void applySearchQuery() {
        if (binding == null || searchQuery == null) return;
        if (searchAdapter == null) {
            searchAdapter = new ChatSearchAdapter(requireXmppActivity());
            searchAdapter.setConversationClickListener(
                    (view, conversation) -> {
                        if (getActivity() instanceof OnConversationSelected callback) {
                            callback.onConversationSelected(conversation);
                        }
                    });
            searchAdapter.setListItemClickListener(this::onListItemClicked);
        }
        if (binding.list.getAdapter() != searchAdapter) {
            binding.list.setAdapter(searchAdapter);
        }

        final String needle = searchQuery.toLowerCase(java.util.Locale.ROOT);
        final List<Object> results = new ArrayList<>();
        final java.util.Set<Jid> seenJids = new java.util.HashSet<>();

        // Pass 1: open conversations matching, scoped by the current tab filter.
        for (final Conversation c : allConversations) {
            if (!c.getAccount().isEnabled()) continue;
            if (currentFilter == FILTER_DIRECT && c.getMode() != Conversational.MODE_SINGLE) continue;
            if (currentFilter == FILTER_GROUP && c.getMode() != Conversational.MODE_MULTI) continue;
            if (matchesConversation(c, needle)) {
                results.add(c);
                final Jid jid = c.getAddress();
                if (jid != null) seenJids.add(jid.asBareJid());
            }
        }

        // Pass 2: roster contacts and bookmarks, scoped by the current tab filter,
        // excluding addresses that already appear as a conversation.
        final var service = requireXmppActivity().xmppConnectionService;
        if (service != null) {
            final boolean wantContacts =
                    currentFilter == FILTER_ALL || currentFilter == FILTER_DIRECT;
            final boolean wantGroups =
                    currentFilter == FILTER_ALL || currentFilter == FILTER_GROUP;
            final List<ListItem> rosterMatches = new ArrayList<>();
            for (final Account account : service.getAccounts()) {
                if (!account.isEnabled()) continue;
                if (wantContacts) {
                    for (final Contact contact : account.getRoster().getContacts()) {
                        if (!contact.showInContactList()) continue;
                        if (!contact.match(needle)) continue;
                        final Jid jid = contact.getAddress();
                        if (jid != null && seenJids.contains(jid.asBareJid())) continue;
                        rosterMatches.add(contact);
                    }
                }
                if (wantGroups) {
                    final var connection = account.getXmppConnection();
                    if (connection == null) continue;
                    for (final Bookmark bookmark :
                            connection.getManager(BookmarkManager.class).getBookmarks()) {
                        if (!matchesBookmark(bookmark, needle)) continue;
                        final Jid jid = bookmark.getAddress();
                        if (jid != null && seenJids.contains(jid.asBareJid())) continue;
                        rosterMatches.add(bookmark);
                    }
                }
            }
            java.util.Collections.sort(rosterMatches);
            results.addAll(rosterMatches);
        }

        searchAdapter.setItems(results);
        if (results.isEmpty()) {
            updateEmptyHintAppearance();
            binding.list.setVisibility(View.GONE);
            binding.emptyChatHint.setVisibility(View.VISIBLE);
        } else {
            binding.emptyChatHint.setVisibility(View.GONE);
            binding.list.setVisibility(View.VISIBLE);
        }
    }

    private boolean matchesBookmark(final Bookmark bookmark, final String needle) {
        // Don't use Bookmark.match(needle) — its getDisplayName() falls back
        // to participant-nickname concatenation for unnamed private groups,
        // so it would match every group the user is in when searching for
        // their own nick. Match the explicit bookmark name + JID local part
        // (text before '@') — the conference domain is shared by every
        // room on the same MUC service and would otherwise be noise.
        if (needle == null || needle.isEmpty()) return true;
        final Jid address = bookmark.getAddress();
        final String local = address == null ? null : address.getLocal();
        if (!com.google.common.base.Strings.isNullOrEmpty(local)
                && local.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
            return true;
        }
        final String name = bookmark.getName();
        if (!com.google.common.base.Strings.isNullOrEmpty(name)
                && name.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
            return true;
        }
        return false;
    }

    private boolean matchesConversation(final Conversation c, final String needle) {
        if (needle == null || needle.isEmpty()) return true;
        final Jid jid = c.getAddress();
        // Match against the local part (before '@') and the domain (after '@').
        // bareJid already strips any resource so groups never include their nick /
        // per-session suffix here. For 1:1 chats also match the FULL bare JID
        // ("local@domain") so a needle spanning the "@" — e.g. "t@" or "test@exa"
        // — matches; neither the local nor the domain half alone contains the "@".
        // (Skip the full-JID match for groups: it would reintroduce the shared
        // conference-domain noise the group branch deliberately avoids.)
        final String local = jid == null ? null : jid.getLocal();
        if (c.getMode() != Conversational.MODE_MULTI && jid != null) {
            final String bareJid = jid.asBareJid().toString();
            if (bareJid.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        if (!com.google.common.base.Strings.isNullOrEmpty(local)
                && local.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
            return true;
        }
        final String domain = jid == null || jid.getDomain() == null
                ? null : jid.getDomain().toString();
        if (!com.google.common.base.Strings.isNullOrEmpty(domain)
                && domain.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
            return true;
        }
        if (c.getMode() == Conversational.MODE_MULTI) {
            // For groups, only match against the explicit room subject or
            // bookmark name. Conversation.getName() falls back to the
            // concatenated participant nicknames for unnamed private groups,
            // which makes searching for the user's own nick (or any member's)
            // pull in every group they're in.
            final String roomName = c.getMucOptions().getName();
            if (!com.google.common.base.Strings.isNullOrEmpty(roomName)
                    && roomName.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                return true;
            }
            final var bookmark = c.getBookmark();
            final String bookmarkName = bookmark == null ? null : bookmark.getName();
            if (!com.google.common.base.Strings.isNullOrEmpty(bookmarkName)
                    && bookmarkName.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                return true;
            }
            return false;
        }
        final CharSequence name = c.getName();
        if (name != null
                && name.toString().toLowerCase(java.util.Locale.ROOT).contains(needle)) {
            return true;
        }
        return false;
    }

    private void onListItemClicked(final ListItem item) {
        final var activity = requireXmppActivity();
        if (activity.xmppConnectionService == null) return;
        if (item instanceof Contact contact) {
            final Conversation conversation =
                    activity.xmppConnectionService.findOrCreateConversation(
                            contact.getAccount(), contact.getAddress(), false, true);
            if (getActivity() instanceof OnConversationSelected callback) {
                callback.onConversationSelected(conversation);
            }
        } else if (item instanceof Bookmark bookmark) {
            final Account account = bookmark.getAccount();
            final Jid jid = bookmark.getFullAddress();
            if (jid == null) return;
            final Conversation conversation =
                    activity.xmppConnectionService.findOrCreateConversation(
                            account, jid, true, true, true);
            if (!bookmark.isAutoJoin()) {
                final var updated =
                        ImmutableBookmark.builder().from(bookmark).isAutoJoin(true).build();
                activity.xmppConnectionService.createBookmark(updated.getAccount(), updated);
            }
            if (getActivity() instanceof OnConversationSelected callback) {
                callback.onConversationSelected(conversation);
            }
        }
    }

    private void applyFilter() {
        conversations.clear();
        for (final Conversation c : allConversations) {
            if (!c.getAccount().isEnabled()) continue;
            switch (currentFilter) {
                case FILTER_DIRECT:
                    if (c.getMode() == Conversational.MODE_SINGLE) conversations.add(c);
                    break;
                case FILTER_GROUP:
                    if (c.getMode() == Conversational.MODE_MULTI) conversations.add(c);
                    break;
                default:
                    conversations.add(c);
                    break;
            }
        }
    }

    public int getUnreadDirectCount() {
        int count = 0;
        for (final Conversation c : allConversations) {
            if (c.getMode() == Conversational.MODE_SINGLE && shouldCountUnread(c)) count++;
        }
        return count;
    }

    public int getUnreadGroupCount() {
        int count = 0;
        for (final Conversation c : allConversations) {
            if (c.getMode() == Conversational.MODE_MULTI && shouldCountUnread(c)) count++;
        }
        return count;
    }

    private boolean shouldCountUnread(final Conversation conversation) {
        if (!conversation.getAccount().isEnabled()) return false;
        if (conversation.isRead()) return false;
        if (conversation.isMuted()) return false;
        if (conversation.alwaysNotify()) return true;
        // Mention-only mode for groups: only count if mentioned or private message
        return conversation.hasUnreadMentionOrPrivate();
    }

    private void toggleHintVisibility() {
        if (this.conversations.isEmpty()) {
            updateEmptyHintAppearance();
            this.binding.list.setVisibility(View.GONE);
            this.binding.emptyChatHint.setVisibility(View.VISIBLE);
        } else {
            this.binding.emptyChatHint.setVisibility(View.GONE);
            this.binding.list.setVisibility(View.VISIBLE);
        }
    }

    /** Empty-hint image tint declared in XML (?colorPrimary). Cached on
     *  first call so we can restore it when switching back from the
     *  cancel icon — the cancel drawable has its own intrinsic tint
     *  (?colorSurfaceContainerHigh, matching SearchActivity's
     *  background_no_results indicator) which the XML tint would
     *  otherwise override and recolor. */
    private android.content.res.ColorStateList emptyHintForumTint;

    /** Pick the empty-state placeholder for the current mode. When a search
     *  query is active, mirror SearchActivity's no-results indicator (the
     *  ic_cancel_96dp X with its own tint) and hide the "start a new
     *  conversation" hint text — that prompt is irrelevant when the user
     *  is searching. Plain empty list (no search) keeps the forum icon
     *  with its original colorPrimary tint + hint text. */
    private void updateEmptyHintAppearance() {
        if (binding == null) return;
        if (emptyHintForumTint == null) {
            emptyHintForumTint = binding.emptyChatHintImage.getImageTintList();
        }
        final boolean searchActive = isSearchActive();
        if (searchActive) {
            binding.emptyChatHintImage.setImageResource(R.drawable.ic_cancel_96dp);
            // Match SearchActivity's no-results indicator exactly: it
            // renders ic_cancel_96dp via the drawable's intrinsic
            // android:tint="?colorSurfaceContainerHigh". Our ImageView has
            // an explicit app:tint="?colorPrimary" that would otherwise
            // override the drawable's tint, and setImageTintList(null)
            // also clears the drawable's own tint (turning the icon
            // white). So set the exact same colour explicitly.
            final int surfaceContainerHigh =
                    com.google.android.material.color.MaterialColors.getColor(
                            binding.emptyChatHintImage,
                            com.google.android.material.R.attr.colorSurfaceContainerHigh);
            binding.emptyChatHintImage.setImageTintList(
                    android.content.res.ColorStateList.valueOf(surfaceContainerHigh));
            binding.emptyChatHintText.setVisibility(View.GONE);
        } else {
            binding.emptyChatHintImage.setImageResource(R.drawable.ic_forum_thin_48dp);
            binding.emptyChatHintImage.setImageTintList(emptyHintForumTint);
            binding.emptyChatHintText.setVisibility(View.VISIBLE);
        }
    }

    private void setupMultiSelect() {
        // Cancel the long-press once the finger travels past the *platform*
        // touch slop — the exact threshold the framework uses to tell a tap/hold
        // from a scroll/drag. The old hand-tuned 3 dp cumulative + 1 dp-per-frame
        // incremental check was far tighter than real "hold still" jitter, so an
        // unsteady finger silently killed the timer and the long-press often
        // didn't register at all. A deliberate swipe still crosses this slop in a
        // frame or two (well inside the long-press window), and the
        // ItemTouchHelper's own onRequestDisallowInterceptTouchEvent below still
        // cancels the timer the moment a mark-read swipe engages.
        final float touchSlop = ViewConfiguration.get(requireContext()).getScaledTouchSlop();
        final long longPressTimeout = ViewConfiguration.getLongPressTimeout();
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] longPressJustFired = {false};
        final Runnable[] longPressRunnable = {null};
        // Budget-phone touchscreens report a big phantom coordinate "settle"
        // (tens of px) on press-down even when the finger is still, so cancelling
        // the long-press on raw finger-delta misfires constantly. Instead we gate
        // on what the LIST actually did: digitizer noise doesn't scroll the list,
        // a real swipe/scroll does. Net (signed) scroll since DOWN — jitter nets
        // ~0, a genuine scroll accumulates well past the slop.
        final int[] listScrollSinceDown = {0};
        // Threshold above which we treat it as a real scroll, not a hold.
        final int scrollCancelPx = (int) touchSlop;
        binding.list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                listScrollSinceDown[0] += dy;
            }
        });

        binding.list.addOnItemTouchListener(new RecyclerView.OnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        listScrollSinceDown[0] = 0;
                        longPressJustFired[0] = false;
                        swipeFromAvatarAllowed = false;
                        final View child = rv.findChildViewUnder(e.getX(), e.getY());
                        if (child != null) {
                            final int pos = rv.getChildAdapterPosition(child);
                            // Gate the mark-read swipe to the avatar only:
                            // hit-test the down point against avatar_frame
                            // (its position in RecyclerView coordinates is the
                            // avatar's window location minus the list's). At
                            // ACTION_DOWN the row's frame translation is still
                            // 0, so the avatar sits at its resting spot.
                            final View avatar = child.findViewById(R.id.avatar_frame);
                            if (avatar != null) {
                                final int[] avatarLoc = new int[2];
                                avatar.getLocationInWindow(avatarLoc);
                                final int[] rvLoc = new int[2];
                                rv.getLocationInWindow(rvLoc);
                                final float ax = avatarLoc[0] - rvLoc[0];
                                final float ay = avatarLoc[1] - rvLoc[1];
                                swipeFromAvatarAllowed =
                                        e.getX() >= ax
                                                && e.getX() <= ax + avatar.getWidth()
                                                && e.getY() >= ay
                                                && e.getY() <= ay + avatar.getHeight();
                            }
                            // Track the touched row so refresh() can skip
                            // notifyItemChanged on it during the pre-slop
                            // window before ItemTouchHelper engages the
                            // swipe. Otherwise a refresh that lands while
                            // the finger is down but the slop isn't yet
                            // crossed rebinds the row, and the moment the
                            // swipe DOES engage the row appears to jitter.
                            touchedRowPosition = pos;
                            longPressRunnable[0] = () -> {
                                // The list scrolled meaningfully since DOWN → this
                                // was a scroll, not a hold; don't select.
                                if (Math.abs(listScrollSinceDown[0]) > scrollCancelPx) {
                                    return;
                                }
                                if (pos != RecyclerView.NO_POSITION && pos < conversations.size()) {
                                    longPressJustFired[0] = true;
                                    if (!multiSelectMode) {
                                        multiSelectMode = true;
                                    }
                                    toggleConversationSelection(pos);
                                    rv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                                }
                            };
                            handler.postDelayed(longPressRunnable[0], longPressTimeout);
                            // Expose a canceller so the mark-read
                            // SimpleCallback can kill the timer the moment
                            // ItemTouchHelper claims the gesture (see
                            // onSelectedChanged on the callback).
                            cancelPendingLongPress = () -> {
                                if (longPressRunnable[0] != null) {
                                    handler.removeCallbacks(longPressRunnable[0]);
                                    longPressRunnable[0] = null;
                                }
                            };
                        }
                        break;
                    // No ACTION_MOVE handling: raw finger-delta is unreliable on
                    // sloppy panels. A real scroll is caught by the list-scroll
                    // guard in the runnable; a mark-read swipe by
                    // onRequestDisallowInterceptTouchEvent below.
                    case MotionEvent.ACTION_UP:
                        if (longPressRunnable[0] != null) {
                            handler.removeCallbacks(longPressRunnable[0]);
                        }
                        cancelPendingLongPress = null;
                        touchedRowPosition = RecyclerView.NO_POSITION;
                        swipeFromAvatarAllowed = false;
                        tryFlushDeferredRefresh();
                        if (longPressJustFired[0]) {
                            longPressJustFired[0] = false;
                            return true;
                        }
                        // Tap-to-toggle while in selection mode is handled by the
                        // row click listener (gated on multiSelectMode) so it
                        // can't slip through and open the chat.
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        if (longPressRunnable[0] != null) {
                            handler.removeCallbacks(longPressRunnable[0]);
                        }
                        cancelPendingLongPress = null;
                        touchedRowPosition = RecyclerView.NO_POSITION;
                        swipeFromAvatarAllowed = false;
                        tryFlushDeferredRefresh();
                        break;
                }
                return false;
            }

            @Override
            public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
            }

            @Override
            public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
                // ItemTouchHelper signals it has claimed the touch (e.g.
                // the swipe-right-to-mark-read gesture is starting) by
                // requesting parents to disallow interception. Kill the
                // long-press timer here so a slow drag doesn't trip
                // multi-select while the finger is still under the
                // ACTION_MOVE touch-slop threshold below.
                if (disallowIntercept && longPressRunnable[0] != null) {
                    handler.removeCallbacks(longPressRunnable[0]);
                }
            }
        });
    }

    private void setScrollPosition(@NonNull final ScrollState scrollPosition) {
        if (binding.list.getLayoutManager() instanceof LinearLayoutManager linearLayoutManager) {
            linearLayoutManager.scrollToPositionWithOffset(
                    scrollPosition.position, scrollPosition.offset);
        }
    }
}
