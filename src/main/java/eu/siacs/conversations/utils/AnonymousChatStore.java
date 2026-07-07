package eu.siacs.conversations.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.google.common.base.Strings;
import eu.siacs.conversations.Config;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// Anon session does not exist outside of its session 
// Setup Wizard runs as normal after use.
public final class AnonymousChatStore {

    private static final String PREFS = "anonymous_chats";
    private static final String KEY_ENTRIES = "entries";

    private static final String J_ROOM = "room";
    private static final String J_ANON_HOST = "anon_host";
    private static final String J_NICK = "nick";
    private static final String J_PASSWORD = "password";
    private static final String J_LAST_JOINED = "last_joined";

    private AnonymousChatStore() {}

    // Remember previously joined rooms
     public static final class Entry {
        public final String room; 
        public final String anonHost; 
        public final String nick; // Anon-used nick
        public final String password; // room password
        public final long lastJoined; 

        public Entry(
                final String room,
                final String anonHost,
                final String nick,
                final String password,
                final long lastJoined) {
            this.room = room;
            this.anonHost = anonHost;
            this.nick = nick;
            this.password = Strings.nullToEmpty(password);
            this.lastJoined = lastJoined;
        }

        private JSONObject toJson() throws JSONException {
            final JSONObject o = new JSONObject();
            o.put(J_ROOM, room);
            o.put(J_ANON_HOST, anonHost);
            o.put(J_NICK, nick);
            o.put(J_PASSWORD, password);
            o.put(J_LAST_JOINED, lastJoined);
            return o;
        }

        private static Entry fromJson(final JSONObject o) {
            return new Entry(
                    o.optString(J_ROOM, null),
                    o.optString(J_ANON_HOST, null),
                    o.optString(J_NICK, null),
                    o.optString(J_PASSWORD, ""),
                    o.optLong(J_LAST_JOINED, 0L));
        }
    }

    private static SharedPreferences prefs(final Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Returns the remembered rooms, most-recently-joined first. Never null.
     */
    public static synchronized List<Entry> list(final Context context) {
        final List<Entry> entries = new ArrayList<>();
        final String raw = prefs(context).getString(KEY_ENTRIES, null);
        if (Strings.isNullOrEmpty(raw)) {
            return entries;
        }
        try {
            final JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                final JSONObject o = array.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                final Entry e = Entry.fromJson(o);
                if (!Strings.isNullOrEmpty(e.room) && !Strings.isNullOrEmpty(e.anonHost)) {
                    entries.add(e);
                }
            }
        } catch (final JSONException e) {
            Log.w(Config.LOGTAG, "could not parse anonymous chat store", e);
        }
        Collections.sort(entries, Comparator.comparingLong((Entry e) -> e.lastJoined).reversed());
        return entries;
    }

    public static boolean isEmpty(final Context context) {
        return list(context).isEmpty();
    }

    // Update record if changed on subsequent use
    public static synchronized void record(final Context context, final Entry entry) {
        if (entry == null || Strings.isNullOrEmpty(entry.room)) {
            return;
        }
        final List<Entry> entries = list(context);
        entries.removeIf(e -> e.room.equalsIgnoreCase(entry.room));
        entries.add(entry);
        persist(context, entries);
    }

    public static synchronized void remove(final Context context, final String room) {
        if (Strings.isNullOrEmpty(room)) {
            return;
        }
        final List<Entry> entries = list(context);
        entries.removeIf(e -> e.room.equalsIgnoreCase(room));
        persist(context, entries);
    }

    private static void persist(final Context context, final List<Entry> entries) {
        final JSONArray array = new JSONArray();
        for (final Entry e : entries) {
            try {
                array.put(e.toJson());
            } catch (final JSONException ex) {
                Log.w(Config.LOGTAG, "could not serialize anonymous chat entry", ex);
            }
        }
        prefs(context).edit().putString(KEY_ENTRIES, array.toString()).apply();
    }
}
