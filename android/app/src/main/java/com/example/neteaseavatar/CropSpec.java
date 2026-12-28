package com.example.neteaseavatar;

import android.graphics.RectF;

/**
 * A normalized square crop selection within a source frame.
 * centerX/centerY are fractions of width/height; side is the square side
 * length as a fraction of the source's shorter dimension.
 */
public final class CropSpec {
    public static final CropSpec CENTER = new CropSpec(0.5f, 0.5f, 1.0f);

    public final float centerX;
    public final float centerY;
    public final float side;

    public CropSpec(float centerX, float centerY, float side) {
        this.centerX = clamp(centerX);
        this.centerY = clamp(centerY);
        this.side = clamp(side < 0.02f ? 0.02f : side);
    }

    public RectF sourceRect(int width, int height) {
        RectF out = new RectF();
        if (width <= 0 || height <= 0) return out;
        float minSide = Math.min(width, height);
        float sidePx = Math.max(1f, side * minSide);
        if (sidePx > minSide) sidePx = minSide;
        float half = sidePx / 2f;
        float cx = centerX * width;
        float cy = centerY * height;
        float left = clamp(cx - half, 0, width - sidePx);
        float top = clamp(cy - half, 0, height - sidePx);
        out.set(left, top, left + sidePx, top + sidePx);
        return out;
    }

    public CropSpec normalized(int width, int height) {
        RectF r = sourceRect(width, height);
        if (r.width() <= 0 || r.height() <= 0 || width <= 0 || height <= 0) {
            return CENTER;
        }
        float cX = (r.left + r.width() / 2f) / width;
        float cY = (r.top + r.height() / 2f) / height;
        float s = r.width() / Math.min(width, height);
        return new CropSpec(cX, cY, s);
    }

    private static float clamp(float value) {
        return clamp(value, 0f, 1f);
    }

    private static float clamp(float value, float min, float max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
