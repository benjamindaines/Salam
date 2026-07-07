package eu.siacs.conversations.ui.widget;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.preference.PreferenceManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import eu.siacs.conversations.R;

public class QuickReactionPopup {

    private static final String[] EMOJI_IDS_MAP = {
            "👍", "😅", "🤣", "😛", "😉", "🫡", "💯", "🚀"
    };

    private final Context context;
    private final PopupWindow popup;
    private final TextView[] emojiViews = new TextView[EMOJI_IDS_MAP.length];
    private View mainAnchor;
    private OnEmojiSelectedListener listener;
    private OnMoreClickedListener moreListener;

    public interface OnEmojiSelectedListener {
        void onEmojiSelected(String emoji);
    }

    public interface OnMoreClickedListener {
        void onMoreClicked();
    }

    public QuickReactionPopup(final Context context) {
        this.context = context;
        final View content = LayoutInflater.from(context)
                .inflate(R.layout.popup_quick_reaction, null);

        popup = new PopupWindow(content,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                false);
        popup.setOutsideTouchable(true);
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        popup.setTouchInterceptor((v, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_OUTSIDE) {
                dismiss();
                return false;
            }
            return false;
        });
        popup.setElevation(16f);
        popup.setAnimationStyle(android.R.style.Animation_Dialog);

        final int[] emojiIds = {
                R.id.emoji_1, R.id.emoji_2, R.id.emoji_3, R.id.emoji_4,
                R.id.emoji_5, R.id.emoji_6, R.id.emoji_7, R.id.emoji_8
        };

        for (int i = 0; i < emojiIds.length; i++) {
            final TextView tv = content.findViewById(emojiIds[i]);
            emojiViews[i] = tv;
            final String base = EMOJI_IDS_MAP[i];
            tv.setOnClickListener(v -> {
                if (listener != null) listener.onEmojiSelected(tv.getText().toString());
                dismiss();
            });
            if (CuratedEmojiPickerView.hasSkinTones(base)) {
                tv.setOnLongClickListener(v -> {
                    showSkinTonePicker(base, tv);
                    return true;
                });
            }
        }
        applyStoredSkinTone();

        content.findViewById(R.id.emoji_more).setOnClickListener(v -> {
            if (moreListener != null) moreListener.onMoreClicked();
            dismiss();
        });
    }

    private String getStoredSkinTone() {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getString(CuratedEmojiPickerView.PREF_SKIN_TONE, null);
    }

    private void applyStoredSkinTone() {
        final String tone = getStoredSkinTone();
        for (int i = 0; i < EMOJI_IDS_MAP.length; i++) {
            emojiViews[i].setText(CuratedEmojiPickerView.applySkinTone(EMOJI_IDS_MAP[i], tone));
        }
    }

    private void showSkinTonePicker(final String base, final View anchor) {
        final String stripped = CuratedEmojiPickerView.stripSkinTone(base);
        final int first = stripped.codePointAt(0);
        final String[] tones = CuratedEmojiPickerView.SKIN_TONES;
        final String[] variants = new String[1 + tones.length];
        variants[0] = stripped;
        for (int i = 0; i < tones.length; i++) {
            variants[i + 1] = new String(Character.toChars(first)) + tones[i];
        }

        final LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.HORIZONTAL);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEE202020);
        bg.setCornerRadius(dp(12));
        container.setBackground(bg);
        final int p = dp(4);
        container.setPadding(p, p, p, p);

        final PopupWindow tonePopup = new PopupWindow(container,
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        tonePopup.setElevation(dp(6));
        tonePopup.setOutsideTouchable(true);
        tonePopup.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));

        for (int i = 0; i < variants.length; i++) {
            final int idx = i;
            final TextView tv = new TextView(context);
            tv.setText(variants[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(8), dp(6), dp(8), dp(6));
            tv.setOnClickListener(v -> {
                final String chosen = variants[idx];
                final String newTone = idx == 0 ? null : tones[idx - 1];
                saveSkinTone(newTone);
                applyStoredSkinTone();
                tonePopup.dismiss();
                if (listener != null) listener.onEmojiSelected(chosen);
                dismiss();
            });
            container.addView(tv);
        }

        final int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        // Anchor to the main activity view, not to the TextView inside this
        // popup — nested popup windows throw BadTokenException on some devices.
        final View parent = mainAnchor != null ? mainAnchor.getRootView() : anchor.getRootView();
        tonePopup.showAtLocation(parent, Gravity.NO_GRAVITY,
                loc[0] - dp(4),
                loc[1] - container.getMeasuredHeight() - dp(4));
    }

    private void saveSkinTone(final String tone) {
        final SharedPreferences.Editor e =
                PreferenceManager.getDefaultSharedPreferences(context).edit();
        if (tone == null) e.remove(CuratedEmojiPickerView.PREF_SKIN_TONE);
        else e.putString(CuratedEmojiPickerView.PREF_SKIN_TONE, tone);
        e.apply();
    }

    private int dp(final int v) {
        return (int) (v * context.getResources().getDisplayMetrics().density);
    }

    public void setOnEmojiSelectedListener(OnEmojiSelectedListener l) {
        this.listener = l;
    }

    public void setOnMoreClickedListener(OnMoreClickedListener l) {
        this.moreListener = l;
    }

    public void showAbove(final View anchor) {
        this.mainAnchor = anchor;
        final int[] location = new int[2];
        anchor.getLocationOnScreen(location);
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY,
                location[0],
                location[1] - anchor.getHeight() - 16);
    }

    public void showNearView(final View anchor) {
        this.mainAnchor = anchor;
        final View content = popup.getContentView();
        content.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        final int popupHeight = content.getMeasuredHeight();
        final int popupWidth = content.getMeasuredWidth();

        final int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);

        // Above the anchor, centered horizontally
        int y = loc[1] - popupHeight - 8;
        if (y < 0) y = loc[1] + anchor.getHeight() + 8;
        int x = loc[0] + (anchor.getWidth() / 2) - (popupWidth / 2);
        final int screenWidth = anchor.getContext().getResources().getDisplayMetrics().widthPixels;
        if (x < 8) x = 8;
        if (x + popupWidth > screenWidth - 8) x = screenWidth - popupWidth - 8;

        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }

    public void updatePosition(final View anchor) {
        if (!popup.isShowing()) return;
        final View content = popup.getContentView();
        final int popupHeight = content.getMeasuredHeight();
        final int popupWidth = content.getMeasuredWidth();

        final int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);

        int y = loc[1] - popupHeight - 8;
        if (y < 0) y = loc[1] + anchor.getHeight() + 8;
        int x = loc[0] + (anchor.getWidth() / 2) - (popupWidth / 2);
        final int screenWidth = anchor.getContext().getResources().getDisplayMetrics().widthPixels;
        if (x < 8) x = 8;
        if (x + popupWidth > screenWidth - 8) x = screenWidth - popupWidth - 8;

        popup.update(x, y, -1, -1);
    }

    public void dismiss() {
        if (popup.isShowing()) popup.dismiss();
    }

    public boolean isShowing() {
        return popup.isShowing();
    }

    public void setOnDismissListener(PopupWindow.OnDismissListener l) {
        popup.setOnDismissListener(l);
    }
}
