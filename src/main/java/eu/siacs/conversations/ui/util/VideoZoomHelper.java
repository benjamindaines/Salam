package eu.siacs.conversations.ui.util;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewParent;

/**
 * Pinch-to-zoom + drag-to-pan for a video surface (a WebRTC SurfaceViewRenderer
 * in a call, or an ExoPlayer TextureView in the media viewer). Works by applying
 * plain View transforms (scale + translation) to a target view — TextureView
 * supports this on every API level and SurfaceView since API 24.
 *
 * The touches are read from a {@code source} view (which also provides the focal
 * centre) and the transform is applied to a {@code target} view. They are usually
 * the same view; they differ only when the touch area is larger than the video
 * surface (e.g. a full-screen wrapper around a centred, aspect-fit TextureView) —
 * in that case the two share the same on-screen centre, so a focal offset
 * measured against the source centre is valid for the target too.
 *
 * While zoomed (or actively pinching) the helper asks the parent not to intercept
 * touches, so a horizontal pan doesn't page a ViewPager underneath it.
 */
public class VideoZoomHelper {

    public interface OnTapListener {
        void onSingleTap();
    }

    private static final float MIN_SCALE = 1f;
    private static final float MAX_SCALE = 5f;
    private static final float DOUBLE_TAP_SCALE = 2.5f;
    private static final float ZOOMED_EPSILON = 1.01f;

    private final View source;
    private final View target;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private OnTapListener tapListener;

    private float scale = 1f;
    private float transX = 0f;
    private float transY = 0f;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float lastX;
    private float lastY;
    // Last pinch centroid, so a two-finger gesture can pan (drag) while it zooms.
    private float lastFocusX;
    private float lastFocusY;

    public VideoZoomHelper(final Context context, final View source, final View target) {
        this.source = source;
        this.target = target;
        this.scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        this.tapDetector = new GestureDetector(context, new TapListener());
    }

    public void setOnTapListener(final OnTapListener listener) {
        this.tapListener = listener;
    }

    public boolean isZoomed() {
        return scale > ZOOMED_EPSILON;
    }

    /** Drop back to the un-zoomed, un-panned state. */
    public void reset() {
        scale = 1f;
        transX = 0f;
        transY = 0f;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        // Release the parent-intercept lock in case reset() is called
        // programmatically mid-gesture (page change / call-state change) and no
        // ACTION_UP/CANCEL reaches handlePan to clear it.
        disallowParentIntercept(false);
        apply();
    }

    /**
     * Feed a touch event. Returns true while the helper is actively handling the
     * gesture (zoomed or pinching) so the caller can report the event consumed.
     */
    public boolean onTouch(final MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        tapDetector.onTouchEvent(event);
        handlePan(event);
        return isZoomed() || scaleDetector.isInProgress();
    }

    private void handlePan(final MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = event.getPointerId(0);
                lastX = event.getX(0);
                lastY = event.getY(0);
                if (isZoomed()) {
                    disallowParentIntercept(true);
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP: {
                // Re-anchor to a pointer that stays down so the pan doesn't jump
                // when a finger is added or lifted (e.g. finishing a pinch).
                final int upIndex = event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
                        ? event.getActionIndex() : -1;
                int anchor = 0;
                if (anchor == upIndex) {
                    anchor = event.getPointerCount() > 1 ? 1 : 0;
                }
                activePointerId = event.getPointerId(anchor);
                lastX = event.getX(anchor);
                lastY = event.getY(anchor);
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                final int index = event.findPointerIndex(activePointerId);
                if (index < 0) {
                    break;
                }
                final float x = event.getX(index);
                final float y = event.getY(index);
                if (isZoomed() && !scaleDetector.isInProgress()) {
                    transX += x - lastX;
                    transY += y - lastY;
                    clamp();
                    apply();
                }
                // Always track the last position so a pan that resumes after a
                // pinch (or before zoom) starts from the right place.
                lastX = x;
                lastY = y;
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                disallowParentIntercept(false);
                break;
            default:
                break;
        }
    }

    private void disallowParentIntercept(final boolean disallow) {
        final ViewParent parent = source.getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }

    /** Clamp the pan so the zoomed content can't be dragged past its own edges. */
    private void clamp() {
        final float maxX = target.getWidth() * (scale - 1f) / 2f;
        final float maxY = target.getHeight() * (scale - 1f) / 2f;
        transX = Math.max(-maxX, Math.min(maxX, transX));
        transY = Math.max(-maxY, Math.min(maxY, transY));
    }

    private void apply() {
        target.setPivotX(target.getWidth() / 2f);
        target.setPivotY(target.getHeight() / 2f);
        target.setScaleX(scale);
        target.setScaleY(scale);
        target.setTranslationX(transX);
        target.setTranslationY(transY);
    }

    /** Rescale about a focal point (in source coordinates), keeping it fixed. */
    private void zoomTo(final float newScale, final float focusX, final float focusY) {
        final float clamped = Math.max(MIN_SCALE, Math.min(newScale, MAX_SCALE));
        final float centerX = source.getWidth() / 2f;
        final float centerY = source.getHeight() / 2f;
        // Keeping the focal point fixed across a scale change s0 -> s1:
        //   t1 = t0 + (s0 - s1) * (focal - centre)
        transX += (scale - clamped) * (focusX - centerX);
        transY += (scale - clamped) * (focusY - centerY);
        scale = clamped;
        clamp();
        apply();
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScaleBegin(final ScaleGestureDetector detector) {
            lastFocusX = detector.getFocusX();
            lastFocusY = detector.getFocusY();
            disallowParentIntercept(true);
            return true;
        }

        @Override
        public boolean onScale(final ScaleGestureDetector detector) {
            final float focusX = detector.getFocusX();
            final float focusY = detector.getFocusY();
            // Pan by how far the pinch centre moved since the last event, so you
            // can drag while pinching (simultaneous zoom + pan, like the photo
            // viewer). clamp() inside zoomTo keeps it within the zoomed bounds.
            transX += focusX - lastFocusX;
            transY += focusY - lastFocusY;
            lastFocusX = focusX;
            lastFocusY = focusY;
            // Then zoom about the current focal point (keeps it under the fingers).
            zoomTo(scale * detector.getScaleFactor(), focusX, focusY);
            return true;
        }
    }

    private final class TapListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onSingleTapConfirmed(final MotionEvent e) {
            if (tapListener != null) {
                tapListener.onSingleTap();
            }
            return true;
        }

        @Override
        public boolean onDoubleTap(final MotionEvent e) {
            if (isZoomed()) {
                reset();
            } else {
                zoomTo(DOUBLE_TAP_SCALE, e.getX(), e.getY());
                disallowParentIntercept(true);
            }
            return true;
        }
    }
}
