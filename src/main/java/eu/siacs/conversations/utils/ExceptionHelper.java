package eu.siacs.conversations.utils;

import android.content.Context;

import eu.siacs.conversations.ui.XmppActivity;

public class ExceptionHelper {

    public static void init(final Context context) {
        // Crash reporting disabled
    }

    public static boolean checkForCrash(final XmppActivity activity) {
        return false;
    }
}
