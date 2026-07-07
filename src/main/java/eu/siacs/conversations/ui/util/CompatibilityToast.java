package eu.siacs.conversations.ui.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import eu.siacs.conversations.R;

/**
 * Shows a brief "Checking compatibility…" toast while a Feature Guard
 * compatibility query is in flight — but only if it takes longer than a short
 * threshold, so the common (fast) case shows nothing.
 *
 * <p>Usage: call {@link #showAfterDelay(Context)} right before starting the
 * query and invoke the returned {@link Runnable} as the first line of the
 * result callback to cancel a not-yet-shown toast.
 */
public final class CompatibilityToast {

    private static final long DELAY_MS = 600L;

    private CompatibilityToast() {}

    public static Runnable showAfterDelay(final Context context) {
        final Context app = context.getApplicationContext();
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable show =
                () ->
                        Toast.makeText(app, R.string.checking_compatibility, Toast.LENGTH_SHORT)
                                .show();
        handler.postDelayed(show, DELAY_MS);
        return () -> handler.removeCallbacks(show);
    }
}
