package eu.siacs.conversations.entities;

import eu.siacs.conversations.xmpp.Jid;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ContactStories {

    private final Jid contact;
    private final List<StoryItem> stories;

    public ContactStories(final Jid contact) {
        this.contact = contact;
        // Concurrent list: this is mutated (add/removeIf/sort) and iterated
        // (getActiveStories/hasUnviewed/…) from different threads — the delta /
        // conversation-list builders read it while story fetches mutate it — so a
        // plain ArrayList throws ConcurrentModificationException. The list is
        // tiny (a few stories per contact), so copy-on-write cost is negligible.
        this.stories = new java.util.concurrent.CopyOnWriteArrayList<>();
    }

    public Jid getContact() {
        return contact;
    }

    public List<StoryItem> getStories() {
        return Collections.unmodifiableList(stories);
    }

    public List<StoryItem> getActiveStories() {
        final List<StoryItem> active = new ArrayList<>();
        for (final StoryItem item : stories) {
            if (!item.isExpired()) {
                active.add(item);
            }
        }
        return active;
    }

    public void addStory(final StoryItem item) {
        stories.add(item);
        Collections.sort(stories, (a, b) -> Long.compare(a.getTimestamp(), b.getTimestamp()));
    }

    public void removeStory(final String itemId) {
        stories.removeIf(s -> s.getItemId().equals(itemId));
    }

    public void removeExpired() {
        stories.removeIf(StoryItem::isExpired);
    }

    public boolean hasUnviewed() {
        for (final StoryItem item : stories) {
            if (!item.isExpired() && !item.isViewed()) {
                return true;
            }
        }
        return false;
    }

    /** True if any still-viewable story here is a view-once story — drives the
     *  red story ring so the recipient knows it's one-time before opening. */
    public boolean hasUnviewedViewOnce() {
        for (final StoryItem item : stories) {
            if (!item.isExpired() && !item.isViewed() && item.isViewOnce()) {
                return true;
            }
        }
        return false;
    }

    public boolean hasActiveStories() {
        return !getActiveStories().isEmpty();
    }

    public long getLatestTimestamp() {
        long latest = 0;
        for (final StoryItem item : getActiveStories()) {
            if (item.getTimestamp() > latest) {
                latest = item.getTimestamp();
            }
        }
        return latest;
    }

    public void mergeFrom(final ContactStories other) {
        final java.util.Map<String, StoryItem> existingById = new java.util.HashMap<>();
        for (final StoryItem item : stories) {
            existingById.put(item.getItemId(), item);
        }
        for (final StoryItem item : other.getStories()) {
            final StoryItem existing = existingById.get(item.getItemId());
            if (existing == null) {
                stories.add(item);
            } else if (item.isViewed()) {
                existing.setViewed(true);
            }
        }
        Collections.sort(stories, (a, b) -> Long.compare(a.getTimestamp(), b.getTimestamp()));
    }
}
