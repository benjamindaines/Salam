package eu.siacs.conversations.ui.util;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

/**
 * A {@link Toast} that shows its full text however long it is.
 *
 * <p>The default framework toast TextView ellipsizes long / multi-line text to
 * "…" on many devices, which swallows most of the list when we blind-trust a
 * batch of recipients and name every JID on its own line. This builds a custom
 * view with no line cap and no ellipsize so the whole message is visible.
 */
public final class MultiLineToast {

    private MultiLineToast() {}

    public static void show(final Context context, final CharSequence text, final int duration) {
        final Context app = context.getApplicationContext();

        final TextView tv = new TextView(app);
        tv.setText(text);
        tv.setEllipsize(null);
        tv.setMaxLines(Integer.MAX_VALUE);
        tv.setSingleLine(false);
        tv.setHorizontallyScrolling(false);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setGravity(Gravity.CENTER);

        final int padH = dp(app, 20);
        final int padV = dp(app, 14);
        tv.setPadding(padH, padV, padH, padV);

        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6212121); // ~90% opaque dark grey, matches system toast feel
        bg.setCornerRadius(dp(app, 16));
        tv.setBackground(bg);

        final Toast toast = new Toast(app);
        toast.setDuration(duration);
        toast.setView(tv);
        toast.show();
    }

    private static int dp(final Context context, final int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
