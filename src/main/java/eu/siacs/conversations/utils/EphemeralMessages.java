package eu.siacs.conversations.utils;

import android.content.Context;
import eu.siacs.conversations.R;

/**
 * Helpers for the ephemeral (disappearing) messages feature. Only three
 * durations are offered: 24 hours, 7 days, 90 days (seconds). 0 = off.
 */
public final class EphemeralMessages {

    public static final int DURATION_24H = 86400;
    public static final int DURATION_7D = 604800;
    public static final int DURATION_90D = 7776000;

    /** Selectable durations, in seconds, in display order. */
    public static final int[] DURATIONS = {DURATION_24H, DURATION_7D, DURATION_90D};

    private EphemeralMessages() {}

    /** Short label for the chat chip, e.g. "24h" / "7d" / "90d". Empty if off. */
    public static String shortLabel(final int seconds) {
        switch (seconds) {
            case DURATION_24H:
                return "24h";
            case DURATION_7D:
                return "7d";
            case DURATION_90D:
                return "90d";
            default:
                return "";
        }
    }

    /** Full label for dialogs, e.g. "24 hours". */
    public static String label(final Context context, final int seconds) {
        switch (seconds) {
            case DURATION_24H:
                return context.getString(R.string.ephemeral_messages_24h);
            case DURATION_7D:
                return context.getString(R.string.ephemeral_messages_7d);
            case DURATION_90D:
                return context.getString(R.string.ephemeral_messages_90d);
            default:
                return context.getString(R.string.ephemeral_messages_off);
        }
    }
}
