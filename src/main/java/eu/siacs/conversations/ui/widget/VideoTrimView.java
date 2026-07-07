package eu.siacs.conversations.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VideoTrimView extends FrameLayout {

    private static final int THUMB_COUNT = 12;
    private static final int HANDLE_WIDTH_DP = 14;
    private static final int HANDLE_TOUCH_SLOP_DP = 24;
    private static final int PLAYHEAD_WIDTH_DP = 3;
    private static final int HANDLE_CORNER_RADIUS_DP = 4;

    private final Paint dimPaint = new Paint();
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gripPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final List<Bitmap> thumbnails = new ArrayList<>();
    private long durationMs;
    private float trimStartFraction = 0f;
    private float trimEndFraction = 1f;
    private float playheadFraction = 0f;

    private int handleWidthPx;
    private int handleTouchSlopPx;
    private int playheadWidthPx;
    private int handleCornerRadiusPx;

    private enum DragTarget { NONE, LEFT, RIGHT, CENTER }
    private DragTarget dragTarget = DragTarget.NONE;
    private float dragStartX;
    private float dragStartTrimStart;
    private float dragStartTrimEnd;

    private OnTrimChangeListener trimChangeListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public interface OnTrimChangeListener {
        void onTrimChanged(long startMs, long endMs);
    }

    public VideoTrimView(@NonNull Context context) {
        super(context);
        init();
    }

    public VideoTrimView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public VideoTrimView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        final float density = getResources().getDisplayMetrics().density;
        handleWidthPx = (int) (HANDLE_WIDTH_DP * density);
        handleTouchSlopPx = (int) (HANDLE_TOUCH_SLOP_DP * density);
        playheadWidthPx = (int) (PLAYHEAD_WIDTH_DP * density);
        handleCornerRadiusPx = (int) (HANDLE_CORNER_RADIUS_DP * density);

        dimPaint.setColor(0x99000000);
        handlePaint.setColor(Color.WHITE);
        playheadPaint.setColor(Color.WHITE);
        borderPaint.setColor(Color.WHITE);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2 * density);
        gripPaint.setColor(0xFF333333);
        gripPaint.setStrokeWidth(2f * density);
        gripPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setOnTrimChangeListener(OnTrimChangeListener listener) {
        this.trimChangeListener = listener;
    }

    public void setVideo(Uri videoUri, long durationMs) {
        this.durationMs = durationMs;
        this.trimStartFraction = 0f;
        this.trimEndFraction = 1f;
        this.playheadFraction = 0f;
        recycleThumbnails();
        invalidate();
        extractThumbnails(videoUri, durationMs);
    }

    public long getTrimStartMs() {
        return (long) (trimStartFraction * durationMs);
    }

    public long getTrimEndMs() {
        return (long) (trimEndFraction * durationMs);
    }

    public void setPlayheadPosition(long positionMs) {
        if (durationMs > 0) {
            this.playheadFraction = (float) positionMs / durationMs;
            invalidate();
        }
    }

    private void extractThumbnails(Uri uri, long durationMs) {
        final Context context = getContext().getApplicationContext();
        executor.execute(() -> {
            try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
                retriever.setDataSource(context, uri);
                final int height = getMeasuredHeight() > 0 ? getMeasuredHeight() : 56 * (int) getResources().getDisplayMetrics().density;
                final int thumbWidth = height;
                for (int i = 0; i < THUMB_COUNT; i++) {
                    final long timeUs = (durationMs * 1000L * i) / THUMB_COUNT;
                    Bitmap frame = retriever.getFrameAtTime(timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (frame != null) {
                        final Bitmap scaled = Bitmap.createScaledBitmap(frame,
                                thumbWidth, height, true);
                        if (scaled != frame) frame.recycle();
                        final int index = i;
                        mainHandler.post(() -> {
                            if (index < thumbnails.size()) {
                                thumbnails.set(index, scaled);
                            } else {
                                while (thumbnails.size() < index) {
                                    thumbnails.add(null);
                                }
                                thumbnails.add(scaled);
                            }
                            invalidate();
                        });
                    }
                }
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w == 0 || h == 0) return;

        final float contentLeft = handleWidthPx;
        final float contentRight = w - handleWidthPx;
        final float contentWidth = contentRight - contentLeft;

        // Draw thumbnails
        if (!thumbnails.isEmpty()) {
            final float thumbTotalWidth = contentWidth;
            final float singleThumbWidth = thumbTotalWidth / THUMB_COUNT;
            for (int i = 0; i < thumbnails.size() && i < THUMB_COUNT; i++) {
                Bitmap thumb = thumbnails.get(i);
                if (thumb != null) {
                    float left = contentLeft + i * singleThumbWidth;
                    canvas.drawBitmap(thumb, null,
                            new RectF(left, 0, left + singleThumbWidth, h), thumbPaint);
                }
            }
        }

        final float leftHandleX = contentLeft + trimStartFraction * contentWidth;
        final float rightHandleX = contentLeft + trimEndFraction * contentWidth;

        // Draw dim overlay on trimmed-out areas
        canvas.drawRect(contentLeft, 0, leftHandleX, h, dimPaint);
        canvas.drawRect(rightHandleX, 0, contentRight, h, dimPaint);

        // Draw border around selected area
        canvas.drawRect(leftHandleX, 0, rightHandleX, h, borderPaint);

        // Draw left handle
        RectF leftHandle = new RectF(leftHandleX - handleWidthPx, 0, leftHandleX, h);
        canvas.drawRoundRect(leftHandle, handleCornerRadiusPx, handleCornerRadiusPx, handlePaint);

        // Draw right handle
        RectF rightHandle = new RectF(rightHandleX, 0, rightHandleX + handleWidthPx, h);
        canvas.drawRoundRect(rightHandle, handleCornerRadiusPx, handleCornerRadiusPx, handlePaint);

        // Draw handle grip lines
        float gripH = h * 0.3f;
        float gripTop = (h - gripH) / 2f;
        float gripBot = gripTop + gripH;
        // Left grip
        float lcx = leftHandle.centerX();
        canvas.drawLine(lcx - 2, gripTop, lcx - 2, gripBot, gripPaint);
        canvas.drawLine(lcx + 2, gripTop, lcx + 2, gripBot, gripPaint);
        // Right grip
        float rcx = rightHandle.centerX();
        canvas.drawLine(rcx - 2, gripTop, rcx - 2, gripBot, gripPaint);
        canvas.drawLine(rcx + 2, gripTop, rcx + 2, gripBot, gripPaint);

        // Draw playhead
        if (playheadFraction >= trimStartFraction && playheadFraction <= trimEndFraction) {
            float playheadX = contentLeft + playheadFraction * contentWidth;
            canvas.drawRect(playheadX - playheadWidthPx / 2f, 0,
                    playheadX + playheadWidthPx / 2f, h, playheadPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final int w = getWidth();
        final float contentLeft = handleWidthPx;
        final float contentRight = w - handleWidthPx;
        final float contentWidth = contentRight - contentLeft;
        if (contentWidth <= 0) return false;

        final float x = event.getX();
        final float leftHandleX = contentLeft + trimStartFraction * contentWidth;
        final float rightHandleX = contentLeft + trimEndFraction * contentWidth;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (Math.abs(x - leftHandleX) <= handleTouchSlopPx) {
                    dragTarget = DragTarget.LEFT;
                    dragStartX = x;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                } else if (Math.abs(x - rightHandleX) <= handleTouchSlopPx) {
                    dragTarget = DragTarget.RIGHT;
                    dragStartX = x;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                } else if (x > leftHandleX && x < rightHandleX) {
                    dragTarget = DragTarget.CENTER;
                    dragStartX = x;
                    dragStartTrimStart = trimStartFraction;
                    dragStartTrimEnd = trimEndFraction;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                return false;

            case MotionEvent.ACTION_MOVE:
                if (dragTarget == DragTarget.NONE) return false;
                final float minSpan = 1000f / Math.max(1, durationMs); // min 1 second
                if (dragTarget == DragTarget.CENTER) {
                    float deltaFraction = (x - dragStartX) / contentWidth;
                    float span = dragStartTrimEnd - dragStartTrimStart;
                    float newStart = dragStartTrimStart + deltaFraction;
                    float newEnd = dragStartTrimEnd + deltaFraction;
                    if (newStart < 0f) {
                        newStart = 0f;
                        newEnd = span;
                    }
                    if (newEnd > 1f) {
                        newEnd = 1f;
                        newStart = 1f - span;
                    }
                    trimStartFraction = newStart;
                    trimEndFraction = newEnd;
                } else {
                    float fraction = (x - contentLeft) / contentWidth;
                    fraction = Math.max(0f, Math.min(1f, fraction));
                    if (dragTarget == DragTarget.LEFT) {
                        trimStartFraction = Math.min(fraction, trimEndFraction - minSpan);
                        trimStartFraction = Math.max(0f, trimStartFraction);
                    } else {
                        trimEndFraction = Math.max(fraction, trimStartFraction + minSpan);
                        trimEndFraction = Math.min(1f, trimEndFraction);
                    }
                }
                invalidate();
                notifyTrimChanged();
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragTarget = DragTarget.NONE;
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void notifyTrimChanged() {
        if (trimChangeListener != null) {
            trimChangeListener.onTrimChanged(getTrimStartMs(), getTrimEndMs());
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        recycleThumbnails();
    }

    private void recycleThumbnails() {
        for (final Bitmap bmp : thumbnails) {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
        thumbnails.clear();
    }
}
