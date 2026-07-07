package eu.siacs.conversations.utils;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Loads the curated emoji catalog (shared with web companion) from assets. */
public final class EmojiCatalog {

    private static final String TAG = "EmojiCatalog";
    private static final String ASSET_PATH = "web-companion/emoji_catalog.json";

    public static final class Category {
        public final String icon;
        public final String name;
        public final List<String> emojis;

        Category(final String icon, final String name, final List<String> emojis) {
            this.icon = icon;
            this.name = name;
            this.emojis = emojis;
        }
    }

    private static volatile EmojiCatalog INSTANCE;

    private final List<Category> categories;
    private final Map<String, String> tags;

    private EmojiCatalog(final List<Category> categories, final Map<String, String> tags) {
        this.categories = Collections.unmodifiableList(categories);
        this.tags = Collections.unmodifiableMap(tags);
    }

    public static EmojiCatalog get(final Context context) {
        EmojiCatalog local = INSTANCE;
        if (local == null) {
            synchronized (EmojiCatalog.class) {
                local = INSTANCE;
                if (local == null) {
                    local = load(context.getApplicationContext());
                    INSTANCE = local;
                }
            }
        }
        return local;
    }

    public List<Category> getCategories() { return categories; }

    public Map<String, String> getTags() { return tags; }

    private static EmojiCatalog load(final Context context) {
        final List<Category> categories = new ArrayList<>();
        final Map<String, String> tags = new HashMap<>();
        try (final InputStream is = context.getAssets().open(ASSET_PATH);
             final BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            final StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            final JSONObject root = new JSONObject(sb.toString());
            final JSONArray catArr = root.optJSONArray("categories");
            if (catArr != null) {
                for (int i = 0; i < catArr.length(); i++) {
                    final JSONObject c = catArr.getJSONObject(i);
                    final JSONArray emojiArr = c.getJSONArray("emojis");
                    final List<String> emojis = new ArrayList<>(emojiArr.length());
                    for (int j = 0; j < emojiArr.length(); j++) {
                        emojis.add(emojiArr.getString(j));
                    }
                    categories.add(new Category(c.getString("icon"), c.getString("name"), emojis));
                }
            }
            final JSONObject tagObj = root.optJSONObject("tags");
            if (tagObj != null) {
                final Iterator<String> keys = tagObj.keys();
                while (keys.hasNext()) {
                    final String k = keys.next();
                    tags.put(k, tagObj.getString(k).toLowerCase());
                }
            }
        } catch (final IOException | org.json.JSONException e) {
            Log.e(TAG, "Failed to load emoji catalog", e);
        }
        return new EmojiCatalog(categories, tags);
    }
}
