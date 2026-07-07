package eu.siacs.conversations.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.ListView;

public class InterceptingListView extends ListView {

    public interface TouchInterceptor {
        boolean onInterceptTouch(MotionEvent event);
    }

    private TouchInterceptor interceptor;
    private boolean horizontalSwipe;
    private float interceptDownX;
    private float interceptDownY;
    private boolean isHorizontalGesture;
    private final int touchSlop;

    public InterceptingListView(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    public InterceptingListView(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    public InterceptingListView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    public void setTouchInterceptor(TouchInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    public void setHorizontalSwipe(boolean active) {
        this.horizontalSwipe = active;
        if (!active) {
            isHorizontalGesture = false;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (interceptor != null && interceptor.onInterceptTouch(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (horizontalSwipe || isHorizontalGesture) {
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                interceptDownX = ev.getX();
                interceptDownY = ev.getY();
                isHorizontalGesture = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!isHorizontalGesture) {
                    final float absDx = Math.abs(ev.getX() - interceptDownX);
                    final float absDy = Math.abs(ev.getY() - interceptDownY);
                    if (absDx > touchSlop && absDx > absDy) {
                        isHorizontalGesture = true;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return false;
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (isHorizontalGesture && getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                isHorizontalGesture = false;
                break;
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (horizontalSwipe || isHorizontalGesture) {
            return true;
        }
        return super.onTouchEvent(ev);
    }
}
