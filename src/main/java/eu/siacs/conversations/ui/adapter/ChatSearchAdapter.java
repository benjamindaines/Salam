package eu.siacs.conversations.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.RecyclerView;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ItemContactBinding;
import eu.siacs.conversations.databinding.ItemConversationBinding;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.ListItem;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ChatSearchAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int VIEW_TYPE_CONVERSATION = 0;
    private static final int VIEW_TYPE_LIST_ITEM = 1;

    private final XmppActivity activity;
    private final List<Object> items = new ArrayList<>();
    // Delegate that owns the canonical conversation-row binding. Sharing
    // one implementation between the chat list and the search results
    // means presence dots, image / file preview icons, draft / sender
    // typefaces, MUC status, and empty-chat collapse all stay in sync —
    // previously this adapter shipped a stripped-down clone that lost
    // every one of those signals.
    private final ConversationAdapter conversationBinder;
    private ConversationAdapter.OnConversationClickListener conversationListener;
    private OnListItemClickListener listItemListener;

    public ChatSearchAdapter(final XmppActivity activity) {
        this.activity = activity;
        this.conversationBinder =
                new ConversationAdapter(activity, Collections.emptyList());
    }

    public void setItems(final List<Object> newItems) {
        final List<Object> incoming =
                newItems != null ? newItems : java.util.Collections.emptyList();
        // Background refreshes (presence dot, a message in an unrelated chat)
        // re-run the search query on every conversationUpdate. When the result
        // set is unchanged, skip the rebind — notifyDataSetChanged drops the
        // ListView's keyboard focus, which made the highlight jump back to the
        // search box mid-arrow-navigation. Items are stable instances (identity
        // equals), so List.equals reliably means "nothing to redraw".
        if (items.equals(incoming)) {
            return;
        }
        items.clear();
        items.addAll(incoming);
        notifyDataSetChanged();
    }

    public void setConversationClickListener(
            final ConversationAdapter.OnConversationClickListener l) {
        this.conversationListener = l;
        this.conversationBinder.setConversationClickListener(l);
    }

    public void setListItemClickListener(final OnListItemClickListener l) {
        this.listItemListener = l;
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position) instanceof Conversation
                ? VIEW_TYPE_CONVERSATION
                : VIEW_TYPE_LIST_ITEM;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        final var inflater = LayoutInflater.from(parent.getContext());
        if (viewType == VIEW_TYPE_CONVERSATION) {
            final ItemConversationBinding b =
                    DataBindingUtil.inflate(inflater, R.layout.item_conversation, parent, false);
            return new ConversationAdapter.ConversationViewHolder(b);
        } else {
            final ItemContactBinding b =
                    DataBindingUtil.inflate(inflater, R.layout.item_contact, parent, false);
            return new ListItemViewHolder(b);
        }
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        final Object item = items.get(position);
        if (item instanceof Conversation c) {
            // Delegate to ConversationAdapter for pixel-perfect parity with
            // the chat-list row. The `true` arg suppresses the selection /
            // active-conversation background tints so the filtered list
            // reads uniformly (no row pre-highlighted as "currently open").
            conversationBinder.bind(
                    (ConversationAdapter.ConversationViewHolder) holder, c, true);
        } else if (item instanceof ListItem li) {
            bindListItem((ListItemViewHolder) holder, li);
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private void bindListItem(final ListItemViewHolder vh, final ListItem item) {
        final var binding = vh.binding;
        binding.contactDisplayName.setText(item.getDisplayName());
        // Roster rows in search results don't show the JID subtitle —
        // searches happen by display name / local part anyway and the
        // bare-JID line just adds noise next to the chat-result rows
        // (which only have the title + last message).
        binding.contactJid.setVisibility(View.GONE);
        binding.tags.setVisibility(View.GONE);
        binding.key.setVisibility(View.GONE);
        // Presence dot for 1:1 roster contacts — same logic as the
        // ConversationAdapter chat-list row so an online contact reached
        // through search has the same green / yellow / red signal as in
        // their chat row, when the preference is enabled.
        final boolean showDots = android.preference.PreferenceManager
                .getDefaultSharedPreferences(activity)
                .getBoolean(eu.siacs.conversations.AppSettings.SHOW_PRESENCE_DOTS, true);
        if (showDots && item instanceof eu.siacs.conversations.entities.Contact contact) {
            final int dotRes = eu.siacs.conversations.utils.UIHelper
                    .presenceDotDrawable(contact.getShownStatus());
            if (dotRes != 0) {
                binding.presenceDot.setBackgroundResource(dotRes);
                binding.presenceDot.setVisibility(View.VISIBLE);
            } else {
                binding.presenceDot.setVisibility(View.GONE);
            }
        } else {
            binding.presenceDot.setVisibility(View.GONE);
        }
        // Match the conversation row's avatar size + paddings so the search
        // list lines up: 56dp avatar (vs the default item_contact 48dp), 16dp
        // horizontal / 10dp vertical row padding (vs the default 8dp), and
        // 3dp internal photo padding (matches the conversation story-ring
        // spacing so the visible circle starts at the same X coordinate).
        final var resources = vh.itemView.getResources();
        final int avatarPx =
                resources.getDimensionPixelSize(R.dimen.avatar_on_conversation_overview);
        final float density = resources.getDisplayMetrics().density;
        final int padHorizontal = Math.round(16f * density);
        final int padVertical = Math.round(10f * density);
        final int photoInnerPad = Math.round(3f * density);
        vh.itemView.setPadding(padHorizontal, padVertical, padHorizontal, padVertical);
        final var avatarParams = binding.contactPhoto.getLayoutParams();
        avatarParams.width = avatarPx;
        avatarParams.height = avatarPx;
        binding.contactPhoto.setLayoutParams(avatarParams);
        binding.contactPhoto.setPadding(
                photoInnerPad, photoInnerPad, photoInnerPad, photoInnerPad);
        if (binding.contactAvatarFrame != null) {
            final var frameParams = binding.contactAvatarFrame.getLayoutParams();
            frameParams.width = avatarPx;
            frameParams.height = avatarPx;
            binding.contactAvatarFrame.setLayoutParams(frameParams);
        }
        AvatarWorkerTask.loadAvatar(
                item, binding.contactPhoto, R.dimen.avatar_on_conversation_overview);
        vh.itemView.setOnClickListener(
                v -> {
                    if (listItemListener != null) {
                        listItemListener.onListItemClick(item);
                    }
                });
    }

    public interface OnListItemClickListener {
        void onListItemClick(ListItem item);
    }

    static class ListItemViewHolder extends RecyclerView.ViewHolder {
        final ItemContactBinding binding;

        ListItemViewHolder(final ItemContactBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
