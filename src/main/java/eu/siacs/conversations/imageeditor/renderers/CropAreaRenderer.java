package eu.siacs.conversations.imageeditor.renderers;

import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Parcel;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.core.content.res.ResourcesCompat;
import eu.siacs.conversations.R;
import eu.siacs.conversations.imageeditor.Bounds;
import eu.siacs.conversations.imageeditor.Renderer;
import eu.siacs.conversations.imageeditor.RendererContext;

/**
 * Renders a box outside of the current crop area using {@link
 * R.color#crop_area_renderer_outer_color} and around the edge it renders the markers for the thumbs
 * using {@link R.color#crop_area_renderer_edge_color}, {@link
 * R.dimen#crop_area_renderer_edge_thickness} and {@link R.dimen#crop_area_renderer_edge_size}.
 *
 * <p>Hit tests anywhere on the crop element (interior or the blackout band)
 * so the user can grab the crop frame from inside the rectangle as well —
 * tapping a child {@link ThumbRenderer} on the corners still wins via the
 * reverse-order traversal in {@code EditorElement.findElement}.
 */
public final class CropAreaRenderer implements Renderer {

  @ColorRes private final int color;
  private final boolean renderCenterThumbs;

  private final Path cropClipPath = new Path();
  private final Path screenClipPath = new Path();

  private final RectF dst = new RectF();
  private final Paint paint = new Paint();
  private final Paint gridPaint = new Paint();

  @Override
  public void render(@NonNull RendererContext rendererContext) {
    rendererContext.save();

    Canvas canvas = rendererContext.canvas;
    final int canvasSaveCount = canvas.save();
    Resources resources = rendererContext.context.getResources();

    canvas.clipPath(cropClipPath);
    canvas.drawColor(ResourcesCompat.getColor(resources, color, null));

    rendererContext.mapRect(dst, Bounds.FULL_BOUNDS);

    final int thickness =
        resources.getDimensionPixelSize(R.dimen.crop_area_renderer_edge_thickness);
    final int size =
        (int)
            Math.min(
                resources.getDimensionPixelSize(R.dimen.crop_area_renderer_edge_size),
                Math.min(dst.width(), dst.height()) / 3f - 10);

    paint.setColor(
        ResourcesCompat.getColor(resources, R.color.crop_area_renderer_edge_color, null));

    rendererContext.canvasMatrix.setToIdentity();
    screenClipPath.reset();
    screenClipPath.moveTo(dst.left, dst.top);
    screenClipPath.lineTo(dst.right, dst.top);
    screenClipPath.lineTo(dst.right, dst.bottom);
    screenClipPath.lineTo(dst.left, dst.bottom);
    screenClipPath.close();
    canvas.clipPath(screenClipPath);
    canvas.translate(dst.left, dst.top);

    float halfDx = (dst.right - dst.left - size + thickness) / 2;
    float halfDy = (dst.bottom - dst.top - size + thickness) / 2;

    canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(0, halfDy);
    if (renderCenterThumbs) canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(0, halfDy);
    canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(halfDx, 0);
    if (renderCenterThumbs) canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(halfDx, 0);
    canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(0, -halfDy);
    if (renderCenterThumbs) canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(0, -halfDy);
    canvas.drawRect(-thickness, -thickness, size, size, paint);

    canvas.translate(-halfDx, 0);
    if (renderCenterThumbs) canvas.drawRect(-thickness, -thickness, size, size, paint);

    // Restore the canvas (matrix + clip) before drawing the rule-of-thirds
    // grid — the earlier inverse-fill clip masks everything inside the crop
    // rectangle, which is exactly where the grid lives.
    canvas.restoreToCount(canvasSaveCount);

    // 3x3 rule-of-thirds grid inside the crop rectangle. Thin semi-translucent
    // white lines so they're readable on most photos without dominating the
    // composition view.
    canvas.save();
    canvas.setMatrix(new android.graphics.Matrix());
    canvas.clipRect(dst);
    gridPaint.setColor(0x66FFFFFF);
    gridPaint.setStyle(Paint.Style.STROKE);
    gridPaint.setStrokeWidth(
        Math.max(
            1f,
            resources.getDimensionPixelSize(R.dimen.crop_area_renderer_edge_thickness) / 3f));
    final float thirdW = dst.width() / 3f;
    final float thirdH = dst.height() / 3f;
    canvas.drawLine(dst.left + thirdW, dst.top, dst.left + thirdW, dst.bottom, gridPaint);
    canvas.drawLine(
        dst.left + 2 * thirdW, dst.top, dst.left + 2 * thirdW, dst.bottom, gridPaint);
    canvas.drawLine(dst.left, dst.top + thirdH, dst.right, dst.top + thirdH, gridPaint);
    canvas.drawLine(
        dst.left, dst.top + 2 * thirdH, dst.right, dst.top + 2 * thirdH, gridPaint);
    canvas.restore();

    rendererContext.restore();
  }

  public CropAreaRenderer(@ColorRes int color, boolean renderCenterThumbs) {
    this.color = color;
    this.renderCenterThumbs = renderCenterThumbs;

    cropClipPath.toggleInverseFillType();
    cropClipPath.moveTo(Bounds.LEFT, Bounds.TOP);
    cropClipPath.lineTo(Bounds.RIGHT, Bounds.TOP);
    cropClipPath.lineTo(Bounds.RIGHT, Bounds.BOTTOM);
    cropClipPath.lineTo(Bounds.LEFT, Bounds.BOTTOM);
    cropClipPath.close();
    screenClipPath.toggleInverseFillType();
  }

  @Override
  public boolean hitTest(float x, float y) {
    // Always-hit so the user can drag the crop frame from anywhere — both
    // inside the rectangle and on the dark band outside. Children (the corner
    // thumbs) are traversed first in reverse order, so a tap on a thumb still
    // resolves to that thumb for resize instead of dragging the frame.
    return true;
  }

  public static final Creator<CropAreaRenderer> CREATOR =
      new Creator<CropAreaRenderer>() {
        @Override
        public @NonNull CropAreaRenderer createFromParcel(@NonNull Parcel in) {
          return new CropAreaRenderer(in.readInt(), in.readByte() == 1);
        }

        @Override
        public @NonNull CropAreaRenderer[] newArray(int size) {
          return new CropAreaRenderer[size];
        }
      };

  @Override
  public void writeToParcel(Parcel dest, int flags) {
    dest.writeInt(color);
    dest.writeByte((byte) (renderCenterThumbs ? 1 : 0));
  }

  @Override
  public int describeContents() {
    return 0;
  }
}
