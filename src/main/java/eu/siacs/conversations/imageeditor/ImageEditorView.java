package eu.siacs.conversations.imageeditor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.FrameLayout;
import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.GestureDetectorCompat;
import eu.siacs.conversations.imageeditor.model.EditorElement;
import eu.siacs.conversations.imageeditor.model.EditorModel;
import eu.siacs.conversations.imageeditor.model.ThumbRenderer;
import eu.siacs.conversations.imageeditor.renderers.BezierDrawingRenderer;
import eu.siacs.conversations.imageeditor.renderers.CropAreaRenderer;
import eu.siacs.conversations.imageeditor.renderers.MultiLineTextRenderer;

/**
 * ImageEditorView
 *
 * <p>Android {@link android.view.View} that allows manipulation of a base image, rotate/flip/crop
 * and addition and manipulation of text/drawing/and other image layers that move with the base
 * image.
 *
 * <p>Drawing
 *
 * <p>Drawing is achieved by setting the {@link #color} and putting the view in {@link Mode#Draw}.
 * Touch events are then passed to a new {@link BezierDrawingRenderer} on a new {@link
 * EditorElement}.
 *
 * <p>New images
 *
 * <p>To add new images to the base image add via the {@link
 * EditorModel#addElementCentered(EditorElement, float)} which centers the new item in the current
 * crop area.
 */
public final class ImageEditorView extends FrameLayout {

  private HiddenEditText editText;

  @NonNull private Mode mode = Mode.MoveAndResize;

  @ColorInt private int color = 0xff000000;

  private float thickness = 0.02f;

  @NonNull private Paint.Cap cap = Paint.Cap.ROUND;

  private EditorModel model;

  private GestureDetectorCompat doubleTap;

  private ScaleGestureDetector scaleDetector;
  /** Pinch-zoom factor applied on top of the base viewMatrix. 1.0f = no zoom. */
  private float userScale = 1.0f;

  /** Single-finger pan offsets (screen-space px) used only when zoomed in. */
  private float userTranslateX = 0.0f;
  private float userTranslateY = 0.0f;

  /** Tracks an active pan gesture (zoomed-in single-finger drag on empty area). */
  private boolean panActive = false;
  private float panLastX = 0.0f;
  private float panLastY = 0.0f;

  private static final float MIN_USER_SCALE = 1.0f;
  private static final float MAX_USER_SCALE = 4.0f;

  /**
   * True while the HUD's CROP mode is active. Multi-touch gestures (pinch-zoom,
   * 2-finger rotation) are suppressed; the user must use the flip / rotate-90
   * buttons. Single-finger interaction (e.g. dragging the crop rectangle) is
   * left intact.
   */
  private boolean inCropMode = false;

  /**
   * True while *any* HUD tool (Draw, Highlight, Blur, Erase, Text, Crop,
   * Move-Delete) is active. Pinch-zoom and one-finger pan are suppressed so
   * the gesture can't fight the tool's intended drag input. Existing zoom /
   * pan state is preserved (so the user can frame the area first and then
   * draw within it) — only mutation is blocked.
   */
  private boolean toolActive = false;

  /**
   * Set by the host fragment / activity when the current HUD mode allows
   * pinch-to-resize on the selected element (i.e. TEXT / MOVE_DELETE).
   * Lifts the multi-touch lock that {@link #toolActive} normally imposes,
   * so two fingers can rotate / scale the selected text. Other tools (DRAW,
   * HIGHLIGHT, BLUR, ERASE, CROP) keep multi-touch blocked.
   */
  private boolean pinchResizeAllowed = false;

  /**
   * When false, ACTION_DOWN on a regular element (text/sticker/drawing) will
   * NOT start a drag/scale session — gestures fall through to the canvas
   * pan/zoom path instead. Set true only when the host HUD is in TEXT or
   * MOVE_DELETE mode, so accidental drift on a text overlay can't move the
   * text while the user is just panning the photo.
   */
  private boolean elementDragAllowed = false;

  @Nullable private DrawingChangedListener drawingChangedListener;

  @Nullable private UndoRedoStackListener undoRedoStackListener;

  /**
   * In CROP mode, the last finger position (screen coords) that produced a
   * crop rect still within the image bounds. Updated on every ACTION_DOWN
   * and every accepted ACTION_MOVE; used as the "good" side of a touch-space
   * binary search whenever the next finger position would push the crop
   * outside the image. See {@link #clampTouchToCropBounds}.
   */
  private final PointF lastAcceptableTouch = new PointF();
  /** Reused scratch points to avoid allocations in the per-frame clamp loop. */
  private final PointF clampLo = new PointF();
  private final PointF clampHi = new PointF();
  private final PointF clampMid = new PointF();
  private final PointF clampBest = new PointF();

  /**
   * The pointer-ID (not index!) of the finger that started the active
   * editSession. Locked at ACTION_DOWN, released at ACTION_UP. While set,
   * ACTION_MOVE / ACTION_POINTER_UP events for any other pointer ID are
   * ignored so a second finger can't hijack the drawing / drag in progress.
   * MotionEvent pointer indices shift when fingers lift, but pointer IDs
   * stay constant — using IDs keeps the tool bound to the original finger.
   */
  private int activePointerId = MotionEvent.INVALID_POINTER_ID;

  private final Matrix viewMatrix = new Matrix();
  private final RectF viewPort = Bounds.newFullBounds();
  private final RectF visibleViewPort = Bounds.newFullBounds();
  private final RectF screen = new RectF();

  private TapListener tapListener;
  private RendererContext rendererContext;

  @Nullable private EditSession editSession;
  /**
   * Element hit by the most recent ACTION_DOWN, kept so the single-tap path
   * can convey it to the tap listener even when {@link #startEdit} returned
   * null because element drag isn't allowed in the current mode. Cleared on
   * ACTION_UP / ACTION_CANCEL.
   */
  @Nullable private EditorElement lastHitForTap;
  private boolean moreThanOnePointerUsedInSession;

  public ImageEditorView(Context context) {
    super(context);
    init();
  }

  public ImageEditorView(Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
    init();
  }

  public ImageEditorView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    init();
  }

  private void init() {
    setWillNotDraw(false);
    setModel(new EditorModel());

    editText = createAHiddenTextEntryField();

    doubleTap = new GestureDetectorCompat(getContext(), new DoubleTapGestureListener());

    scaleDetector = new ScaleGestureDetector(getContext(), new PinchZoomListener());
    // QUICK_SCALE would steal the double-tap gesture used elsewhere; turn it off.
    scaleDetector.setQuickScaleEnabled(false);

    setOnTouchListener((v, event) -> doubleTap.onTouchEvent(event));
  }

  private HiddenEditText createAHiddenTextEntryField() {
    HiddenEditText editText = new HiddenEditText(getContext());
    addView(editText);
    editText.clearFocus();
    editText.setOnEndEdit(this::doneTextEditing);
    editText.setOnEditOrSelectionChange(this::zoomToFitText);
    return editText;
  }

  public void startTextEditing(
      @NonNull EditorElement editorElement, boolean incognitoKeyboardEnabled, boolean selectAll) {
    if (editorElement.getRenderer() instanceof MultiLineTextRenderer) {
      editText.setIncognitoKeyboardEnabled(incognitoKeyboardEnabled);
      editText.setCurrentTextEditorElement(editorElement);
      if (selectAll) {
        editText.selectAll();
      }
      editText.requestFocus();
    }
  }

  private void zoomToFitText(
      @NonNull EditorElement editorElement, @NonNull MultiLineTextRenderer textRenderer) {
    // Don't zoom/pan the canvas during text editing — keep the image still
  }

  public boolean isTextEditing() {
    return editText.getCurrentTextEntity() != null;
  }

  public void doneTextEditing() {
    if (editText.getCurrentTextEntity() != null) {
      editText.setCurrentTextEditorElement(null);
      editText.hideKeyboard();
      if (tapListener != null) {
        tapListener.onEntityDown(null);
      }
    }
  }

  @Override
  public boolean requestChildRectangleOnScreen(@NonNull View child, Rect rectangle, boolean immediate) {
    // Prevent the framework from scrolling when the hidden EditText gets focus
    return false;
  }

  @Override
  protected void onDraw(Canvas canvas) {
    if (rendererContext == null || rendererContext.canvas != canvas) {
      rendererContext =
          new RendererContext(getContext(), canvas, rendererReady, rendererInvalidate);
    }
    rendererContext.save();
    try {
      rendererContext.canvasMatrix.initial(viewMatrix);

      model.draw(rendererContext, editText.getCurrentTextEditorElement());
    } finally {
      rendererContext.restore();
    }
  }

  private final RendererContext.Ready rendererReady =
      new RendererContext.Ready() {
        @Override
        public void onReady(
            @NonNull Renderer renderer, @Nullable Matrix cropMatrix, @Nullable Point size) {
          model.onReady(renderer, cropMatrix, size);
          invalidate();
        }
      };

  private final RendererContext.Invalidate rendererInvalidate = renderer -> invalidate();

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    updateViewMatrix();
  }

  private void updateViewMatrix() {
    screen.right = getWidth();
    screen.bottom = getHeight();

    viewMatrix.setRectToRect(viewPort, screen, Matrix.ScaleToFit.FILL);

    float[] values = new float[9];
    viewMatrix.getValues(values);

    float scale = values[0] / values[4];

    RectF tempViewPort = Bounds.newFullBounds();
    if (scale < 1) {
      tempViewPort.top /= scale;
      tempViewPort.bottom /= scale;
    } else {
      tempViewPort.left *= scale;
      tempViewPort.right *= scale;
    }

    visibleViewPort.set(tempViewPort);

    viewMatrix.setRectToRect(visibleViewPort, screen, Matrix.ScaleToFit.CENTER);

    if (userScale != 1.0f) {
      viewMatrix.postScale(userScale, userScale, screen.centerX(), screen.centerY());
    }
    if (userTranslateX != 0.0f || userTranslateY != 0.0f) {
      viewMatrix.postTranslate(userTranslateX, userTranslateY);
    }

    model.setVisibleViewPort(visibleViewPort);

    invalidate();
  }

  private void clampUserTranslate() {
    // Max pan = half of the offscreen amount on each side when zoomed in.
    // At scale=1.0 the image already fits the screen so the max is 0.
    final float maxX = (screen.width() * (userScale - 1.0f)) / 2.0f;
    final float maxY = (screen.height() * (userScale - 1.0f)) / 2.0f;
    userTranslateX = Math.max(-maxX, Math.min(userTranslateX, maxX));
    userTranslateY = Math.max(-maxY, Math.min(userTranslateY, maxY));
  }

  /**
   * Toggled by the host when any HUD tool is enabled. Blocks pinch-zoom and
   * one-finger pan so they can't interfere with the tool's intended drag
   * input. Existing zoom/pan offsets are kept so the user can frame the area
   * first then enter the tool.
   */
  public void setToolActive(boolean toolActive) {
    this.toolActive = toolActive;
  }

  /**
   * Tells the view whether the active tool allows pinch-to-resize on the
   * selected element (true in TEXT / MOVE_DELETE, false everywhere else).
   * When true, multi-touch ACTION_POINTER_DOWN / UP are NOT swallowed by the
   * tool-active guard, so the existing editSession 2-pointer scale path can
   * fire.
   */
  public void setPinchResizeAllowed(boolean pinchResizeAllowed) {
    this.pinchResizeAllowed = pinchResizeAllowed;
  }

  /**
   * Toggled by the host: true only in TEXT / MOVE_DELETE. When false, hits on
   * regular elements don't start a drag/scale session — so casual touches on
   * a text overlay outside text-edit mode don't reposition it.
   */
  public void setElementDragAllowed(boolean elementDragAllowed) {
    this.elementDragAllowed = elementDragAllowed;
  }

  /**
   * Toggled by the host when the HUD enters/exits CROP (rotate/flip) mode.
   * In CROP mode pinch-zoom and 2-finger rotation are blocked; any active
   * pinch zoom is also reset to 1.0 so the full image is visible for the
   * flip / rotate-90 buttons.
   */
  public void setInCropMode(boolean inCropMode) {
    if (this.inCropMode == inCropMode) {
      return;
    }
    this.inCropMode = inCropMode;
    if (inCropMode && (userScale != 1.0f || userTranslateX != 0.0f || userTranslateY != 0.0f)) {
      userScale = 1.0f;
      userTranslateX = 0.0f;
      userTranslateY = 0.0f;
      updateViewMatrix();
    }
  }

  /**
   * Touch-space clamp that lets the crop rect slide along an image edge while
   * pinned against it. The two axes are bisected independently: first X
   * (with Y locked to {@code lastAcceptableTouch.y}), then Y (with X locked
   * to whatever X just resolved to). This matches the {@code canhub} crop
   * library's per-axis clamp — if the rect is pinned against the left edge
   * and the user drags straight down, X stays at its boundary and Y is
   * allowed to move freely.
   */
  private void clampTouchToCropBounds(@NonNull PointF currentTouch) {
    if (editSession == null) return;
    if (model.isCropAcceptable()) {
      lastAcceptableTouch.set(currentTouch);
      return;
    }
    final float clampedX =
        bisectTouchAxis(currentTouch.x, lastAcceptableTouch.y, true);
    final float clampedY =
        bisectTouchAxis(currentTouch.y, clampedX, false);
    lastAcceptableTouch.set(clampedX, clampedY);
    editSession.movePoint(0, lastAcceptableTouch);
  }

  /**
   * Find the closest-to-{@code target} value on one axis for which the crop
   * is still acceptable, holding the other axis at {@code otherFixed}.
   *
   * @param target the desired value along the axis under test
   * @param otherFixed the locked value on the other axis
   * @param xAxis true to bisect X, false to bisect Y
   * @return the clamped axis value
   */
  private float bisectTouchAxis(float target, float otherFixed, boolean xAxis) {
    if (editSession == null) return target;
    final float lastGoodOnAxis =
        xAxis ? lastAcceptableTouch.x : lastAcceptableTouch.y;

    // Happy-path: the full target on this axis (with the other axis locked)
    // is already acceptable. Skip the bisection.
    if (xAxis) {
      clampMid.set(target, otherFixed);
    } else {
      clampMid.set(otherFixed, target);
    }
    editSession.movePoint(0, clampMid);
    if (model.isCropAcceptable()) {
      return target;
    }

    float lo = lastGoodOnAxis;
    float hi = target;
    float best = lastGoodOnAxis;
    for (int i = 0; i < 7; i++) {
      final float mid = (lo + hi) * 0.5f;
      if (xAxis) {
        clampMid.set(mid, otherFixed);
      } else {
        clampMid.set(otherFixed, mid);
      }
      editSession.movePoint(0, clampMid);
      if (model.isCropAcceptable()) {
        best = mid;
        lo = mid;
      } else {
        hi = mid;
      }
    }
    return best;
  }

  private final class PinchZoomListener
      extends ScaleGestureDetector.SimpleOnScaleGestureListener {
    @Override
    public boolean onScale(ScaleGestureDetector detector) {
      final float oldScale = userScale;
      userScale =
          Math.max(MIN_USER_SCALE, Math.min(userScale * detector.getScaleFactor(), MAX_USER_SCALE));
      if (Math.abs(userScale - oldScale) > 0.001f) {
        // Zooming back out collapses the pan; re-clamp so we don't leave the
        // image translated past its new (smaller) offscreen room.
        if (userScale == 1.0f) {
          userTranslateX = 0.0f;
          userTranslateY = 0.0f;
        } else {
          clampUserTranslate();
        }
        updateViewMatrix();
      }
      return true;
    }
  }

  public void setModel(@NonNull EditorModel model) {
    if (this.model != model) {
      if (this.model != null) {
        this.model.setInvalidate(null);
        this.model.setUndoRedoStackListener(null);
      }
      this.model = model;
      this.model.setInvalidate(this::invalidate);
      this.model.setUndoRedoStackListener(this::onUndoRedoAvailabilityChanged);
      this.model.setVisibleViewPort(visibleViewPort);
      invalidate();
    }
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    // While a tool is active AND pinch-to-resize isn't allowed for the
    // current mode (DRAW, HIGHLIGHT, BLUR, ERASE, CROP): additional fingers
    // must not disturb the first one. Ignore POINTER_DOWN / POINTER_UP so
    // the editSession stays bound to the original finger, and below in
    // ACTION_MOVE we cap iteration to that finger. TEXT / MOVE_DELETE set
    // {@code pinchResizeAllowed = true} so the existing 2-pointer scale
    // path on the selected element keeps working.
    if (toolActive && !pinchResizeAllowed) {
      final int actionMasked = event.getActionMasked();
      if (actionMasked == MotionEvent.ACTION_POINTER_DOWN
          || actionMasked == MotionEvent.ACTION_POINTER_UP) {
        return true;
      }
    }
    // Pinch-zoom: only allowed when no tool is active. When a pinch is in
    // progress we cancel any in-flight per-element editSession (so a sticker
    // being dragged with one finger doesn't get rotated/resized when the
    // second finger joins) and consume the event ourselves.
    if (!toolActive && scaleDetector != null) {
      scaleDetector.onTouchEvent(event);
      if (scaleDetector.isInProgress()) {
        if (editSession != null) {
          editSession.commit();
          dragDropRelease();
          editSession = null;
          model.postEdit(true);
        }
        return true;
      }
    }
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        {
          Matrix inverse = new Matrix();
          PointF point = getPoint(event);
          EditorElement selected = model.findElementAtPoint(point, viewMatrix, inverse);

          // Reset gesture-scoped state explicitly: GestureDetector consumes
          // ACTION_UP for taps (onSingleTapUp returns true), so the View's
          // ACTION_UP branch doesn't run and leaves panActive armed if the
          // tap originally satisfied the pan-start condition. Without this
          // reset, the next gesture in a tool-active mode would inherit the
          // stale flag and pan the canvas on a one-finger drag.
          panActive = false;
          moreThanOnePointerUsedInSession = false;
          model.pushUndoPoint();
          // Remember which element the gesture started on so the single-tap
          // path can still report it to the host even when startEdit declines
          // to start a drag (gated by elementDragAllowed in NONE mode).
          lastHitForTap = selected;
          editSession = startEdit(inverse, point, selected);
          // Lock this gesture to the finger that initiated it. Stays valid
          // until ACTION_UP / ACTION_CANCEL so a second finger that touches
          // down + lifts the first can't take over the editSession.
          activePointerId =
              editSession != null ? event.getPointerId(event.getActionIndex())
                                  : MotionEvent.INVALID_POINTER_ID;

          // No element to manipulate AND zoomed in → start a one-finger pan.
          // Tool-active modes lock pan out so the gesture can't be confused
          // with a draw/erase/text drag.
          if (editSession == null
              && !toolActive
              && userScale > 1.0f) {
            panActive = true;
            panLastX = event.getX();
            panLastY = event.getY();
            activePointerId = event.getPointerId(event.getActionIndex());
          }

          if (inCropMode) {
            lastAcceptableTouch.set(event.getX(), event.getY());
          }

          if (tapListener != null && allowTaps()) {
            if (editSession != null) {
              tapListener.onEntityDown(editSession.getSelected());
            } else {
              tapListener.onEntityDown(null);
            }
          }

          return true;
        }
      case MotionEvent.ACTION_MOVE:
        {
          // Resolve the index of the original finger; if it's no longer on
          // the screen (only secondary fingers remain) there is nothing to
          // do — we're not allowed to silently rebind to a different pointer.
          final int activeIndex =
              activePointerId == MotionEvent.INVALID_POINTER_ID
                  ? -1
                  : event.findPointerIndex(activePointerId);

          if (panActive) {
            if (activeIndex < 0) {
              return true; // primary finger is gone; ignore strays
            }
            final float dx = event.getX(activeIndex) - panLastX;
            final float dy = event.getY(activeIndex) - panLastY;
            panLastX = event.getX(activeIndex);
            panLastY = event.getY(activeIndex);
            userTranslateX += dx;
            userTranslateY += dy;
            clampUserTranslate();
            updateViewMatrix();
            return true;
          }
          if (editSession != null) {
            // Strict single-pointer lock for tool modes that don't allow
            // pinch-resize (DRAW / HIGHLIGHT / BLUR / ERASE / CROP). The
            // original finger's index may have shifted as other fingers
            // came and went; resolve by ID and ignore everything else.
            final boolean strictSinglePointer = toolActive && !pinchResizeAllowed;

            if (strictSinglePointer) {
              if (activeIndex < 0) {
                // Primary finger lifted while a secondary is still down —
                // don't let the secondary hijack the editSession.
                return true;
              }
              final int historySize = event.getHistorySize();
              for (int h = 0; h < historySize; h++) {
                editSession.movePoint(0, getHistoricalPoint(event, activeIndex, h));
              }
              editSession.movePoint(0, getPoint(event, activeIndex));
              if (inCropMode) {
                clampTouchToCropBounds(getPoint(event, activeIndex));
              }
            } else {
              // Multi-pointer flow: NONE mode (canvas pinch-zoom is handled
              // earlier by the scale detector) or TEXT / MOVE_DELETE
              // (2-pointer pinch resizes / rotates the selected element).
              final int historySize = event.getHistorySize();
              final int pointerCount = Math.min(2, event.getPointerCount());
              for (int h = 0; h < historySize; h++) {
                for (int p = 0; p < pointerCount; p++) {
                  editSession.movePoint(p, getHistoricalPoint(event, p, h));
                }
              }
              for (int p = 0; p < pointerCount; p++) {
                editSession.movePoint(p, getPoint(event, p));
              }
            }
            model.moving(editSession.getSelected());
            invalidate();
            return true;
          }
          break;
        }
      case MotionEvent.ACTION_POINTER_DOWN:
        {
          // A second (or later) finger touched down while the gesture is in
          // progress. While a tool is active AND pinch-resize is not allowed
          // we ignore it — DRAW / HIGHLIGHT / BLUR / ERASE / CROP keep the
          // editSession bound to the original finger. TEXT / MOVE_DELETE set
          // pinchResizeAllowed=true, so the 2-pointer scale path below fires.
          if (toolActive && !pinchResizeAllowed) {
            return true;
          }
          if (editSession != null && event.getPointerCount() == 2) {
            moreThanOnePointerUsedInSession = true;
            editSession.commit();
            model.pushUndoPoint();

            Matrix newInverse =
                model.findElementInverseMatrix(editSession.getSelected(), viewMatrix);
            if (newInverse != null) {
              editSession =
                  editSession.newPoint(
                      newInverse, getPoint(event, event.getActionIndex()), event.getActionIndex());
            } else {
              editSession = null;
            }
            if (editSession == null) {
              dragDropRelease();
            }
            return true;
          }
          break;
        }
      case MotionEvent.ACTION_POINTER_UP:
        {
          // Tool-active without pinch-resize: swallow POINTER_UP so the
          // gesture stays locked to the original pointer ID. Modes that
          // *do* support pinch-resize (TEXT / MOVE_DELETE) fall through to
          // editSession.removePoint() so a lifted second finger correctly
          // demotes the 2-pointer scale session back to a 1-pointer drag.
          if (toolActive && !pinchResizeAllowed) {
            return true;
          }
          if (editSession != null && event.getActionIndex() < 2) {
            editSession.commit();
            model.pushUndoPoint();
            dragDropRelease();

            Matrix newInverse =
                model.findElementInverseMatrix(editSession.getSelected(), viewMatrix);
            if (newInverse != null) {
              editSession = editSession.removePoint(newInverse, event.getActionIndex());
            } else {
              editSession = null;
            }
            return true;
          }
          break;
        }
      case MotionEvent.ACTION_UP:
        {
          activePointerId = MotionEvent.INVALID_POINTER_ID;
          lastHitForTap = null;
          if (panActive) {
            panActive = false;
            return true;
          }
          if (editSession != null) {
            editSession.commit();
            dragDropRelease();

            editSession = null;
            model.postEdit(moreThanOnePointerUsedInSession);
            invalidate();
            return true;
          } else {
            model.postEdit(moreThanOnePointerUsedInSession);
          }
          break;
        }
      case MotionEvent.ACTION_CANCEL:
        {
          activePointerId = MotionEvent.INVALID_POINTER_ID;
          lastHitForTap = null;
          if (panActive) panActive = false;
          if (editSession != null) {
            editSession.commit();
            dragDropRelease();
            editSession = null;
            model.postEdit(moreThanOnePointerUsedInSession);
            invalidate();
          }
          return true;
        }
    }

    return super.onTouchEvent(event);
  }

  private @Nullable EditSession startEdit(
      @NonNull Matrix inverse, @NonNull PointF point, @Nullable EditorElement selected) {
    if (inCropMode) {
      // CROP mode: only the crop rectangle (its area + thumbs) is draggable.
      // The base image is explicitly excluded so the user can't pan it
      // under the frame (which used to start a drag the model snapped
      // back, looking broken).
      //
      // Edge-midpoint thumbs now honour the aspect lock too — see
      // ThumbDragEditSession#movePoint where we dropped the !isCenter()
      // guard — so dragging a midpoint grows/shrinks the whole rect with
      // the ratio preserved instead of just one axis.
      if (selected != null) {
        final var renderer = selected.getRenderer();
        if (renderer instanceof ThumbRenderer
            || renderer instanceof CropAreaRenderer) {
          return startAMoveAndResizeSession(inverse, point, selected);
        }
      }
      return null;
    }
    if (mode == Mode.Draw || mode == Mode.Blur || mode == Mode.Erase) {
      return startADrawingSession(point);
    }
    // Outside TEXT / MOVE_DELETE, regular elements stay locked: a stray finger
    // on a text overlay must not move it. The hit element is still tracked via
    // lastHitForTap so a clean tap can enter the mode through the tap listener.
    if (!elementDragAllowed) {
      return null;
    }
    return startAMoveAndResizeSession(inverse, point, selected);
  }

  private EditSession startADrawingSession(@NonNull PointF point) {
    boolean isEraser = mode == Mode.Erase;
    int drawColor = isEraser ? 0x00000000 : color;
    BezierDrawingRenderer renderer =
        new BezierDrawingRenderer(
            drawColor, thickness * Bounds.FULL_BOUNDS.width(), cap, model.findCropRelativeToRoot(), isEraser);
    EditorElement element =
        new EditorElement(renderer, mode == Mode.Blur ? EditorModel.Z_MASK : EditorModel.Z_DRAWING);
    model.addElementCentered(element, 1);

    Matrix elementInverseMatrix = model.findElementInverseMatrix(element, viewMatrix);

    return DrawingSession.start(element, renderer, elementInverseMatrix, point);
  }

  private EditSession startAMoveAndResizeSession(
      @NonNull Matrix inverse, @NonNull PointF point, @Nullable EditorElement selected) {
    Matrix elementInverseMatrix;
    if (selected == null) return null;

    if (selected.getRenderer() instanceof ThumbRenderer) {
      ThumbRenderer thumb = (ThumbRenderer) selected.getRenderer();

      selected = getModel().findById(thumb.getElementToControl());

      if (selected == null) return null;

      elementInverseMatrix = model.findElementInverseMatrix(selected, viewMatrix);
      if (elementInverseMatrix != null) {
        return ThumbDragEditSession.startDrag(
            selected, elementInverseMatrix, thumb.getControlPoint(), point);
      } else {
        return null;
      }
    }

    return ElementDragEditSession.startDrag(selected, inverse, point);
  }

  public void setMode(@NonNull Mode mode) {
    this.mode = mode;
  }

  public void startDrawing(float thickness, @NonNull Paint.Cap cap, boolean blur) {
    this.thickness = thickness;
    this.cap = cap;
    setMode(blur ? Mode.Blur : Mode.Draw);
  }

  public void startDrawing(float thickness, @NonNull Paint.Cap cap, boolean blur, boolean eraser) {
    this.thickness = thickness;
    this.cap = cap;
    if (eraser) {
      setMode(Mode.Erase);
    } else {
      setMode(blur ? Mode.Blur : Mode.Draw);
    }
  }

  /** Update the brush thickness without re-entering the tool mode. */
  public void setDrawingThickness(float thickness) {
    this.thickness = thickness;
  }

  public void setDrawingBrushColor(int color) {
    this.color = color;
  }

  private void dragDropRelease() {
    model.dragDropRelease();
    if (drawingChangedListener != null) {
      drawingChangedListener.onDrawingChanged();
    }
  }

  private static PointF getPoint(MotionEvent event) {
    return getPoint(event, 0);
  }

  private static PointF getPoint(MotionEvent event, int p) {
    return new PointF(event.getX(p), event.getY(p));
  }

  private static PointF getHistoricalPoint(MotionEvent event, int p, int historicalIndex) {
    return new PointF(
        event.getHistoricalX(p, historicalIndex), event.getHistoricalY(p, historicalIndex));
  }

  public EditorModel getModel() {
    return model;
  }

  public void setDrawingChangedListener(@Nullable DrawingChangedListener drawingChangedListener) {
    this.drawingChangedListener = drawingChangedListener;
  }

  public void setUndoRedoStackListener(@Nullable UndoRedoStackListener undoRedoStackListener) {
    this.undoRedoStackListener = undoRedoStackListener;
  }

  public void setTapListener(TapListener tapListener) {
    this.tapListener = tapListener;
  }

  public void deleteElement(@Nullable EditorElement editorElement) {
    if (editorElement != null) {
      model.pushUndoPoint();
      model.delete(editorElement);
      invalidate();
    }
  }

  private void onUndoRedoAvailabilityChanged(boolean undoAvailable, boolean redoAvailable) {
    if (undoRedoStackListener != null) {
      undoRedoStackListener.onAvailabilityChanged(undoAvailable, redoAvailable);
    }
  }

  private final class DoubleTapGestureListener extends GestureDetector.SimpleOnGestureListener {

    @Override
    public boolean onDoubleTap(MotionEvent e) {
      if (tapListener != null && editSession != null && allowTaps()) {
        tapListener.onEntityDoubleTap(editSession.getSelected());
      }
      return true;
    }

    @Override
    public void onLongPress(MotionEvent e) {}

    @Override
    public boolean onSingleTapUp(MotionEvent e) {
      // The GestureDetector consumes ACTION_UP for taps, so the View's ACTION_UP
      // branch (commit + invalidate) never runs. With a drawing tool active a tap
      // is a valid one-dot stroke: ACTION_DOWN already created the element but
      // nothing repainted it, so finalize the stroke here. Otherwise the dot stays
      // invisible until a later drag forces an invalidate and flushes them all.
      if (toolActive && !inCropMode && editSession != null) {
        editSession.commit();
        dragDropRelease();
        editSession = null;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        model.postEdit(moreThanOnePointerUsedInSession);
        invalidate();
        return true;
      }
      if (tapListener != null && allowTaps()) {
        EditorElement selected =
                editSession != null ? editSession.getSelected() : lastHitForTap;
        if (selected != null) {
          model.indicateSelected(selected);
        }
        tapListener.onEntitySingleTap(selected);
      }
      return true;
    }

    @Override
    public boolean onDown(MotionEvent e) {
      return false;
    }
  }

  private boolean allowTaps() {
    return !model.isCropping() && mode != Mode.Draw && mode != Mode.Blur && mode != Mode.Erase;
  }

  public enum Mode {
    MoveAndResize,
    Draw,
    Blur,
    Erase
  }

  public interface DrawingChangedListener {
    void onDrawingChanged();
  }

  public interface TapListener {

    void onEntityDown(@Nullable EditorElement editorElement);

    void onEntitySingleTap(@Nullable EditorElement editorElement);

    void onEntityDoubleTap(@NonNull EditorElement editorElement);
  }
}
