package eu.siacs.conversations.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.viewpager.widget.ViewPager;

import com.alexvasilkov.gestures.State;
import com.alexvasilkov.gestures.views.GestureImageView;

public class SafeViewPager extends ViewPager {

    public SafeViewPager(Context context) {
        super(context);
    }

    public SafeViewPager(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        try {
            if (isChildTransformed()) {
                return false;
            }
            return super.onInterceptTouchEvent(ev);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        try {
            return super.onTouchEvent(ev);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private int lastCheckedPage = -1;
    private GestureImageView cachedGestureView;

    private boolean isChildTransformed() {
        final int current = getCurrentItem();
        if (current != lastCheckedPage) {
            lastCheckedPage = current;
            final View child = getCurrentView();
            cachedGestureView = child != null ? findGestureImageView(child) : null;
        }
        if (cachedGestureView == null) return false;
        final var controller = cachedGestureView.getController();
        final State state = controller.getState();
        if (state == null) return false;
        final float fitZoom = controller.getStateController().getFitZoom(state);
        return state.getZoom() > fitZoom * 1.05f || Math.abs(state.getRotation()) > 1f;
    }

    private View getCurrentView() {
        for (int i = 0; i < getChildCount(); i++) {
            final View child = getChildAt(i);
            final LayoutParams lp = (LayoutParams) child.getLayoutParams();
            if (!lp.isDecor
                    && child.getLeft() <= getScrollX() + getWidth() / 2
                    && child.getRight() > getScrollX() + getWidth() / 2) {
                return child;
            }
        }
        return null;
    }

    private GestureImageView findGestureImageView(View view) {
        if (view instanceof GestureImageView gv) return gv;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                final GestureImageView result = findGestureImageView(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }
}
