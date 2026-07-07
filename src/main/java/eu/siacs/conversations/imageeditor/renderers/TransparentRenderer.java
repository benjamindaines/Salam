package eu.siacs.conversations.imageeditor.renderers;

import android.graphics.Matrix;
import android.graphics.Point;
import android.os.Parcel;

import androidx.annotation.NonNull;

import eu.siacs.conversations.imageeditor.Renderer;
import eu.siacs.conversations.imageeditor.RendererContext;

/**
 * A renderer that draws nothing but provides valid bounds.
 * Used as a transparent background placeholder for overlay-only editing (e.g., video annotations).
 */
public final class TransparentRenderer implements Renderer {

    private final int width;
    private final int height;
    private boolean ready;

    public TransparentRenderer() {
        this(0, 0);
    }

    public TransparentRenderer(int width, int height) {
        this.width = width;
        this.height = height;
    }

    public static final Creator<TransparentRenderer> CREATOR = new Creator<>() {
        @Override
        public TransparentRenderer createFromParcel(Parcel in) {
            return new TransparentRenderer(in.readInt(), in.readInt());
        }

        @Override
        public TransparentRenderer[] newArray(int size) {
            return new TransparentRenderer[size];
        }
    };

    @Override
    public void render(@NonNull RendererContext rendererContext) {
        if (!ready && width > 0 && height > 0) {
            ready = true;
            Matrix cropMatrix = new Matrix();
            if (width > height) {
                cropMatrix.preScale(1, ((float) height) / width);
            } else {
                cropMatrix.preScale(((float) width) / height, 1);
            }
            rendererContext.rendererReady.onReady(
                    TransparentRenderer.this,
                    cropMatrix,
                    new Point(width, height));
        }
    }

    @Override
    public boolean hitTest(float x, float y) {
        return false;
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(width);
        dest.writeInt(height);
    }
}
