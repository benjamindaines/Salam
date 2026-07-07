package eu.siacs.conversations.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.imageview.ShapeableImageView;

import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.ContactStories;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.utils.UIHelper;

import java.util.ArrayList;
import java.util.List;

public class StoriesAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_STORY = 1;

    /** Section kinds rendered as header rows in the stories list. */
    public enum SectionKind { VIEW_ONCE, RECENT, VIEWED, HIDDEN }

    /** A header row. {@code count} and {@code collapsed} only matter for HIDDEN. */
    public static class StorySection {
        public final SectionKind kind;
        public final int count;
        public final boolean collapsed;

        public StorySection(final SectionKind kind, final int count, final boolean collapsed) {
            this.kind = kind;
            this.count = count;
            this.collapsed = collapsed;
        }
    }

    private final XmppActivity activity;
    // Mixed list: StorySection (header) or ContactStories (story row).
    private final List<Object> items = new ArrayList<>();
    private OnStoryClickListener listener;

    public StoriesAdapter(final XmppActivity activity) {
        this.activity = activity;
    }

    public void setItems(final List<Object> newItems) {
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    /**
     * Stable identity for the item at {@code position}, or null when out of
     * range. Headers are keyed by section kind; story rows by contact plus
     * whether it's the view-once subset (a contact can appear as two rows).
     * Used to re-pin keyboard focus across a rebuild — see
     * StoriesFragment.rebuildAdapter.
     */
    public String itemKeyAt(final int position) {
        if (position < 0 || position >= items.size()) {
            return null;
        }
        return keyOf(items.get(position));
    }

    /** Adapter position of the item whose identity is {@code key}, or NO_POSITION. */
    public int positionOfKey(final String key) {
        if (key == null) {
            return RecyclerView.NO_POSITION;
        }
        for (int i = 0; i < items.size(); i++) {
            if (key.equals(keyOf(items.get(i)))) {
                return i;
            }
        }
        return RecyclerView.NO_POSITION;
    }

    private static String keyOf(final Object item) {
        if (item instanceof StorySection section) {
            return "H:" + section.kind.name();
        }
        if (item instanceof ContactStories cs) {
            return "S:" + cs.getContact() + ":" + (cs.hasUnviewedViewOnce() ? "vo" : "n");
        }
        return null;
    }

    /** Story rows only, in display order — used to build the auto-advance JID list. */
    public List<ContactStories> getItems() {
        final List<ContactStories> stories = new ArrayList<>();
        for (final Object item : items) {
            if (item instanceof ContactStories cs) {
                stories.add(cs);
            }
        }
        return java.util.Collections.unmodifiableList(stories);
    }

    public void setOnStoryClickListener(final OnStoryClickListener listener) {
        this.listener = listener;
    }

    @Override
    public int getItemViewType(final int position) {
        return items.get(position) instanceof StorySection ? TYPE_HEADER : TYPE_STORY;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        final LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_HEADER) {
            return new HeaderViewHolder(
                    inflater.inflate(R.layout.item_story_section_header, parent, false));
        }
        return new StoryViewHolder(
                inflater.inflate(R.layout.item_story_contact, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof HeaderViewHolder hvh) {
            bindHeader(hvh, (StorySection) items.get(position));
        } else if (holder instanceof StoryViewHolder svh) {
            bindStory(svh, (ContactStories) items.get(position));
        }
    }

    private void bindHeader(final HeaderViewHolder holder, final StorySection section) {
        final String label;
        switch (section.kind) {
            case VIEW_ONCE:
                label = activity.getString(R.string.stories_section_view_once);
                break;
            case VIEWED:
                label = activity.getString(R.string.stories_section_viewed);
                break;
            case HIDDEN:
                label = activity.getString(R.string.stories_section_hidden)
                        + " (" + section.count + ")";
                break;
            case RECENT:
            default:
                label = activity.getString(R.string.stories_section_recent);
                break;
        }
        holder.label.setText(label);
        if (section.kind == SectionKind.HIDDEN) {
            holder.caret.setVisibility(View.VISIBLE);
            holder.caret.setRotation(section.collapsed ? 0f : 90f);
            holder.root.setClickable(true);
            holder.root.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onHiddenSectionToggle();
                }
            });
        } else {
            holder.caret.setVisibility(View.GONE);
            holder.root.setClickable(false);
            holder.root.setOnClickListener(null);
        }
    }

    private void bindStory(final StoryViewHolder holder, final ContactStories contactStories) {
        final var jid = contactStories.getContact();

        // Find contact — prefer account where contact is actually in roster
        String name = jid.getLocal();
        Contact resolvedContact = null;
        for (final Account account : activity.xmppConnectionService.getAccounts()) {
            if (!account.isEnabled()) continue;
            final Contact contact = account.getRoster().getContact(jid);
            if (contact != null && contact.showInRoster()) {
                name = contact.getDisplayName();
                resolvedContact = contact;
                break;
            }
            if (contact != null && resolvedContact == null) {
                name = contact.getDisplayName();
                resolvedContact = contact;
            }
        }
        if (resolvedContact != null) {
            AvatarWorkerTask.loadAvatar(
                    resolvedContact, holder.avatar, R.dimen.avatar_on_conversation_overview);
        }
        holder.contactName.setText(name);
        holder.timestamp.setText(
                UIHelper.readableTimeDifference(activity, contactStories.getLatestTimestamp()));

        // Presence dot
        final boolean showDots = android.preference.PreferenceManager
                .getDefaultSharedPreferences(activity)
                .getBoolean(eu.siacs.conversations.AppSettings.SHOW_PRESENCE_DOTS, true);
        final int dotRes = showDots && resolvedContact != null
                ? UIHelper.presenceDotDrawable(resolvedContact.getShownStatus()) : 0;
        if (dotRes != 0) {
            holder.presenceDot.setBackgroundResource(dotRes);
            holder.presenceDot.setVisibility(View.VISIBLE);
        } else {
            holder.presenceDot.setVisibility(View.GONE);
        }

        // Ring color based on viewed status — own stories always gray
        boolean isOwnAccount = false;
        for (final Account account : activity.xmppConnectionService.getAccounts()) {
            if (account.isEnabled() && jid.equals(account.getJid().asBareJid())) {
                isOwnAccount = true;
                break;
            }
        }
        // Ring drawable on the FrameLayout — sits at the outer 56dp bounds.
        // Shrink the avatar's view bounds to 50dp via layoutParams so its
        // circular shape clip recomputes cleanly (setPadding leaves the
        // bg/bitmap drawn at the old bounds until next layout pass).
        final int ringRes;
        if (!isOwnAccount && contactStories.hasUnviewedViewOnce()) {
            // One-time story still available → red ring.
            ringRes = R.drawable.avatar_ring_view_once;
        } else if (!isOwnAccount && contactStories.hasUnviewed()) {
            ringRes = R.drawable.avatar_ring_unviewed;
        } else {
            ringRes = R.drawable.avatar_ring_viewed;
        }
        holder.avatarFrame.setBackgroundResource(ringRes);
        final float density = holder.itemView.getResources().getDisplayMetrics().density;
        final android.view.ViewGroup.LayoutParams lp = holder.avatar.getLayoutParams();
        final int target = (int) (48 * density);
        if (lp.width != target || lp.height != target) {
            lp.width = target;
            lp.height = target;
            if (lp instanceof android.widget.FrameLayout.LayoutParams flp) {
                flp.gravity = android.view.Gravity.CENTER;
            }
            holder.avatar.setLayoutParams(lp);
        }

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) {
                listener.onStoryClick(contactStories);
            }
        });
        holder.itemView.setOnLongClickListener(v -> {
            if (listener != null) {
                listener.onStoryLongClick(contactStories);
                return true;
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    public interface OnStoryClickListener {
        void onStoryClick(ContactStories contactStories);

        void onStoryLongClick(ContactStories contactStories);

        void onHiddenSectionToggle();
    }

    static class HeaderViewHolder extends RecyclerView.ViewHolder {
        final View root;
        final TextView label;
        final ImageView caret;

        HeaderViewHolder(View itemView) {
            super(itemView);
            root = itemView.findViewById(R.id.story_section_root);
            label = itemView.findViewById(R.id.story_section_label);
            caret = itemView.findViewById(R.id.story_section_caret);
        }
    }

    static class StoryViewHolder extends RecyclerView.ViewHolder {
        final ShapeableImageView avatar;
        final View avatarFrame;
        final TextView contactName;
        final TextView timestamp;
        final View presenceDot;

        StoryViewHolder(View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.story_avatar);
            avatarFrame = itemView.findViewById(R.id.story_avatar_frame);
            contactName = itemView.findViewById(R.id.story_contact_name);
            timestamp = itemView.findViewById(R.id.story_timestamp);
            presenceDot = itemView.findViewById(R.id.presence_dot);
        }
    }
}
