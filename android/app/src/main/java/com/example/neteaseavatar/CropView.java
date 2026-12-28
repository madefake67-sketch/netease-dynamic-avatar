package com.example.neteaseavatar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Square crop selector. The image can be dragged and pinch-zoomed underneath a
 * fixed square crop window; outside the window is dimmed. The result is always
 * expressed as a normalized CropSpec so it can be applied to every frame.
 */
public final class CropView extends View {
    private static final float MAX_ZOOM_FACTOR = 50f;

    private Bitmap bitmap;
    private CropSpec initialCrop = CropSpec.CENTER;
    private final RectF cropRect = new RectF();
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float baseScale = 1f;
    private float scale = 1f;
    private float tx;
    private float ty;
    private boolean initialized;
    private int activePointerId = -1;
    private float lastX;
    private float lastY;
    private final ScaleGestureDetector scaleDetector;

    public CropView(Context context) {
        this(context, null);
    }

    public CropView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dimPaint.setColor(0x99000000);
        borderPaint.setColor(Color.WHITE);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(2));
        gridPaint.setColor(0x80FFFFFF);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(1));
        setBackgroundColor(Color.rgb(18, 18, 22));
        setFocusable(true);
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        if (bitmap == null) return false;
                        zoomAround(detector.getFocusX(), detector.getFocusY(),
                                detector.getScaleFactor());
                        return true;
                    }
                });
        scaleDetector.setQuickScaleEnabled(false);
    }

    public void setImage(Bitmap bitmap, CropSpec crop) {
        this.bitmap = bitmap;
        if (bitmap != null) {
            this.initialCrop = (crop == null ? CropSpec.CENTER : crop)
                    .normalized(bitmap.getWidth(), bitmap.getHeight());
        } else {
            this.initialCrop = CropSpec.CENTER;
        }
        initialized = false;
        if (getWidth() > 0 && getHeight() > 0) {
            initTransform();
        }
        invalidate();
    }

    public void resetCrop() {
        if (bitmap == null) return;
        initialCrop = CropSpec.CENTER;
        initialized = false;
        initTransform();
        invalidate();
    }

    public void zoomBy(float factor) {
        if (bitmap == null || !initialized) return;
        zoomAround(cropRect.centerX(), cropRect.centerY(), factor);
    }

    private void zoomAround(float focusX, float focusY, float factor) {
        if (bitmap == null || !initialized) return;
        float newScale = clamp(scale * factor, baseScale, baseScale * MAX_ZOOM_FACTOR);
        if (Math.abs(newScale - scale) < 0.0001f) return;
        float srcX = (focusX - tx) / scale;
        float srcY = (focusY - ty) / scale;
        scale = newScale;
        tx = focusX - srcX * scale;
        ty = focusY - srcY * scale;
        clampTransform();
        invalidate();
    }

    private void initTransform() {
        if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
        int bw = bitmap.getWidth();
        int bh = bitmap.getHeight();
        if (bw <= 0 || bh <= 0) return;

        float margin = Math.min(getWidth(), getHeight()) * 0.06f;
        float side = Math.min(getWidth(), getHeight()) - margin * 2f;
        if (side < dp(80)) {
            margin = 0f;
            side = Math.min(getWidth(), getHeight());
        }
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        cropRect.set(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f);

        float minSide = Math.min(bw, bh);
        baseScale = side / minSide;
        RectF start = initialCrop.sourceRect(bw, bh);
        scale = clamp(side / Math.max(1f, start.width()), baseScale,
                baseScale * MAX_ZOOM_FACTOR);
        tx = cropRect.centerX() - start.centerX() * scale;
        ty = cropRect.centerY() - start.centerY() * scale;
        clampTransform();
        initialized = true;
    }

    private void clampTransform() {
        if (bitmap == null) return;
        float scaledW = bitmap.getWidth() * scale;
        float scaledH = bitmap.getHeight() * scale;
        float minTx = cropRect.right - scaledW;
        float maxTx = cropRect.left;
        float minTy = cropRect.bottom - scaledH;
        float maxTy = cropRect.top;
        tx = clamp(tx, Math.min(minTx, maxTx), Math.max(minTx, maxTx));
        ty = clamp(ty, Math.min(minTy, maxTy), Math.max(minTy, maxTy));
    }

    public CropSpec getCropSpec() {
        if (bitmap == null || !initialized || cropRect.width() <= 0) return CropSpec.CENTER;
        int bw = bitmap.getWidth();
        int bh = bitmap.getHeight();
        float left = (cropRect.left - tx) / scale;
        float top = (cropRect.top - ty) / scale;
        float side = cropRect.width() / scale;
        float minSide = Math.min(bw, bh);
        CropSpec raw = new CropSpec(
                (left + side / 2f) / bw,
                (top + side / 2f) / bh,
                side / minSide);
        return raw.normalized(bw, bh);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        initialized = false;
        initTransform();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) return;
        if (!initialized) initTransform();
        if (cropRect.width() <= 0) return;

        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        canvas.drawBitmap(bitmap, 0, 0, bitmapPaint);
        canvas.restore();

        // Dim everything outside the fixed square crop window.
        int vw = getWidth();
        int vh = getHeight();
        canvas.drawRect(0, 0, vw, cropRect.top, dimPaint);
        canvas.drawRect(0, cropRect.bottom, vw, vh, dimPaint);
        canvas.drawRect(0, cropRect.top, cropRect.left, cropRect.bottom, dimPaint);
        canvas.drawRect(cropRect.right, cropRect.top, vw, cropRect.bottom, dimPaint);

        // Thirds grid and border.
        float step = cropRect.width() / 3f;
        for (int i = 1; i <= 2; i++) {
            float x = cropRect.left + step * i;
            float y = cropRect.top + step * i;
            canvas.drawLine(x, cropRect.top, x, cropRect.bottom, gridPaint);
            canvas.drawLine(cropRect.left, y, cropRect.right, y, gridPaint);
        }
        canvas.drawRect(cropRect, borderPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null || !initialized) return false;
        scaleDetector.onTouchEvent(event);

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = event.getPointerId(0);
                lastX = event.getX(0);
                lastY = event.getY(0);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                activePointerId = -1;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress() && activePointerId >= 0
                        && event.getPointerCount() == 1) {
                    int index = event.findPointerIndex(activePointerId);
                    if (index >= 0) {
                        float x = event.getX(index);
                        float y = event.getY(index);
                        tx += x - lastX;
                        ty += y - lastY;
                        lastX = x;
                        lastY = y;
                        clampTransform();
                        invalidate();
                    }
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int newIndex = event.getActionIndex() == 0 ? 1 : 0;
                if (newIndex < event.getPointerCount()) {
                    activePointerId = event.getPointerId(newIndex);
                    lastX = event.getX(newIndex);
                    lastY = event.getY(newIndex);
                } else {
                    activePointerId = -1;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activePointerId = -1;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                break;
            default:
                break;
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static float clamp(float value, float min, float max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
