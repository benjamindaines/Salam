package im.conversations.android.xmpp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.common.collect.ImmutableMap;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

public class NodeConfiguration implements Map<String, Object> {

    private static final String PERSIST_ITEMS = "pubsub#persist_items";
    public static final String ACCESS_MODEL = "pubsub#access_model";
    private static final String SEND_LAST_PUBLISHED_ITEM = "pubsub#send_last_published_item";
    private static final String MAX_ITEMS = "pubsub#max_items";
    private static final String NOTIFY_DELETE = "pubsub#notify_delete";
    private static final String NOTIFY_RETRACT = "pubsub#notify_retract";
    private static final String ITEM_EXPIRE = "pubsub#item_expire";
    private static final String TYPE = "pubsub#type";

    public static final NodeConfiguration OPEN =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.OPEN)
                            .build());
    public static final NodeConfiguration PRESENCE =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.PRESENCE)
                            .build());
    public static final NodeConfiguration WHITELIST =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.WHITELIST)
                            .build());
    public static final NodeConfiguration WHITELIST_MAX_ITEMS =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.WHITELIST)
                            .put(SEND_LAST_PUBLISHED_ITEM, "never")
                            .put(MAX_ITEMS, "max")
                            .put(NOTIFY_DELETE, Boolean.TRUE)
                            .put(NOTIFY_RETRACT, Boolean.TRUE)
                            .build());
    public static final NodeConfiguration STORY =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.PRESENCE)
                            .put(SEND_LAST_PUBLISHED_ITEM, "never")
                            .put(MAX_ITEMS, 128)
                            .put(NOTIFY_RETRACT, Boolean.TRUE)
                            .put(ITEM_EXPIRE, 86400)
                            .put(TYPE, "urn:xmpp:pubsub-social-feed:stories:0")
                            .build());
    // Owner-private ledger of consumed view-once stories. WHITELIST access (no
    // affiliations granted) keeps it readable only by the owner's own
    // resources, so it syncs the "already viewed" set across the user's devices
    // without exposing it to contacts. Items expire after 24h, the same as the
    // stories they reference, so the node never piles up.
    public static final NodeConfiguration STORY_VIEWS =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.WHITELIST)
                            .put(SEND_LAST_PUBLISHED_ITEM, "never")
                            .put(MAX_ITEMS, 256)
                            .put(NOTIFY_RETRACT, Boolean.TRUE)
                            .put(ITEM_EXPIRE, 86400)
                            .put(TYPE, "urn:salam:story-views:0")
                            .build());
    // Owner-private ledger of consumed view-once chat media. Like STORY_VIEWS,
    // but chat media has no inherent lifetime, so keep records far longer (90d)
    // and allow more of them — the per-device SharedPreferences mirror is the
    // durable record; this node carries cross-device + reinstall recovery.
    public static final NodeConfiguration MEDIA_VIEWS =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.WHITELIST)
                            .put(SEND_LAST_PUBLISHED_ITEM, "never")
                            .put(MAX_ITEMS, 1000)
                            .put(NOTIFY_RETRACT, Boolean.TRUE)
                            .put(ITEM_EXPIRE, 7776000)
                            .put(TYPE, "urn:salam:media-views:0")
                            .build());
    // Feature Guard capability advertisement: one item per OMEMO device.
    // PUBLIC read (unlike the owner-private *_VIEWS ledgers) so a contact can
    // check support before arming/sending a guarded feature — same exposure
    // posture as the OMEMO devicelist/bundle nodes. max-items covers a user's
    // devices; 30-day server item-expire backstops the 14-day client window.
    public static final NodeConfiguration DEVICE_FEATURES =
            new NodeConfiguration(
                    new ImmutableMap.Builder<String, Object>()
                            .put(PERSIST_ITEMS, Boolean.TRUE)
                            .put(ACCESS_MODEL, AccessModel.OPEN)
                            .put(SEND_LAST_PUBLISHED_ITEM, "never")
                            .put(MAX_ITEMS, 20)
                            .put(NOTIFY_RETRACT, Boolean.TRUE)
                            .put(ITEM_EXPIRE, 2592000)
                            .put(TYPE, "urn:salam:device:0")
                            .build());
    private final Map<String, Object> delegate;

    private NodeConfiguration(Map<String, Object> map) {
        this.delegate = map;
    }

    @Override
    public int size() {
        return this.delegate.size();
    }

    @Override
    public boolean isEmpty() {
        return this.delegate.isEmpty();
    }

    @Override
    public boolean containsKey(@Nullable Object o) {
        return this.delegate.containsKey(o);
    }

    @Override
    public boolean containsValue(@Nullable Object o) {
        return this.delegate.containsValue(o);
    }

    @Nullable
    @Override
    public Object get(@Nullable Object o) {
        return this.delegate.get(o);
    }

    @Nullable
    @Override
    public Object put(String s, Object o) {
        return this.delegate.put(s, o);
    }

    @Nullable
    @Override
    public Object remove(@Nullable Object o) {
        return this.delegate.remove(o);
    }

    @Override
    public void putAll(@NonNull Map<? extends String, ?> map) {
        this.delegate.putAll(map);
    }

    @Override
    public void clear() {
        this.delegate.clear();
    }

    @NonNull
    @Override
    public Set<String> keySet() {
        return this.delegate.keySet();
    }

    @NonNull
    @Override
    public Collection<Object> values() {
        return this.delegate.values();
    }

    @NonNull
    @Override
    public Set<Entry<String, Object>> entrySet() {
        return this.delegate.entrySet();
    }

    public enum AccessModel {
        OPEN,
        WHITELIST,
        PRESENCE
    }
}
