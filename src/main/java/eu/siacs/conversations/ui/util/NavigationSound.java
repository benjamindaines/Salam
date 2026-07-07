package eu.siacs.conversations.ui.util;

import android.content.Context;
import android.media.AudioManager;
import android.view.View;

import eu.siacs.conversations.AppSettings;

/**
 * Plays the framework D-pad navigation "tick" for a focus move that a custom key
 * handler performed (and consumed) — so the framework never got the chance to
 * play it itself. Gated by the navigation-sound master switch
 * ({@link AppSettings#isNavigationSounds()}): when off, our handlers stay silent
 * (the whole point of moving focus ourselves); when on, this restores the tick.
 *
 * <p>Uses {@link AudioManager#playSoundEffect(int)}, which also respects the
 * system "touch sounds" setting — the same gate the framework's own focus-
 * navigation sound goes through.
 */
public final class NavigationSound {

    private NavigationSound() {}

    /** @param focusDirection a {@code View.FOCUS_*} constant. */
    public static void play(final Context context, final int focusDirection) {
        if (context == null || !new AppSettings(context).isNavigationSounds()) {
            return;
        }
        final AudioManager audioManager =
                (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager == null) {
            return;
        }
        final int effect;
        switch (focusDirection) {
            case View.FOCUS_LEFT -> effect = AudioManager.FX_FOCUS_NAVIGATION_LEFT;
            case View.FOCUS_RIGHT -> effect = AudioManager.FX_FOCUS_NAVIGATION_RIGHT;
            case View.FOCUS_UP -> effect = AudioManager.FX_FOCUS_NAVIGATION_UP;
            case View.FOCUS_DOWN -> effect = AudioManager.FX_FOCUS_NAVIGATION_DOWN;
            default -> {
                return;
            }
        }
        audioManager.playSoundEffect(effect);
    }
}
