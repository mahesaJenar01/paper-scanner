package com.mahesajenar.paperscanner;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

@SuppressLint("ViewConstructor") // Created in code with a loaded page bitmap.
final class CropView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private final Matrix imageToView = new Matrix();
    private final Matrix viewToImage = new Matrix();
    private final Path selection = new Path();
    private final float[] handles = new float[8];
    private final ColorMatrixColorFilter grayscaleFilter;
    private final float[] corners;
    private final Bitmap bitmap;
    private final float handleRadius;
    private int activeCorner = -1;
    private int turns;
    private boolean grayscale;

    CropView(Context context, Bitmap bitmap, float[] corners, int turns, boolean grayscale) {
        super(context);
        this.bitmap = bitmap;
        this.corners = corners == null ? new float[]{0, 0, 1, 0, 1, 1, 0, 1} : corners.clone();
        this.turns = turns;
        this.grayscale = grayscale;
        ColorMatrix colors = new ColorMatrix();
        colors.setSaturation(0);
        grayscaleFilter = new ColorMatrixColorFilter(colors);
        handleRadius = 9 * getResources().getDisplayMetrics().density;
        setContentDescription("Page preview. Drag the four handles to crop.");
    }

    float[] corners() {
        return corners.clone();
    }

    int turns() {
        return turns;
    }

    boolean grayscale() {
        return grayscale;
    }

    void rotate() {
        turns = (turns + 1) % 4;
        invalidate();
    }

    void toggleGrayscale() {
        grayscale = !grayscale;
        invalidate();
    }

    boolean validCrop() {
        return isConvex(corners);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float padding = handleRadius * 2;
        float width = bitmap.getWidth();
        float height = bitmap.getHeight();
        float scale = Math.min((getWidth() - 2 * padding) / (turns % 2 == 0 ? width : height),
                (getHeight() - 2 * padding) / (turns % 2 == 0 ? height : width));
        if (scale <= 0) {
            bounds.setEmpty();
            return;
        }
        imageToView.setTranslate(-width / 2, -height / 2);
        imageToView.postRotate(turns * 90f);
        imageToView.postScale(scale, scale);
        imageToView.postTranslate(getWidth() / 2f, getHeight() / 2f);
        imageToView.invert(viewToImage);
        bounds.set(0, 0, width, height);
        imageToView.mapRect(bounds);

        paint.setColorFilter(grayscale ? grayscaleFilter : null);
        canvas.drawBitmap(bitmap, imageToView, paint);
        paint.setColorFilter(null);

        updateHandles();
        selection.rewind();
        selection.moveTo(handles[0], handles[1]);
        for (int index = 2; index < handles.length; index += 2) {
            selection.lineTo(handles[index], handles[index + 1]);
        }
        selection.close();
        int checkpoint = canvas.save();
        canvas.clipRect(bounds);
        canvas.clipOutPath(selection);
        canvas.drawColor(0x80000000);
        canvas.restoreToCount(checkpoint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(handleRadius / 4);
        paint.setColor(0xFF55CEB8);
        canvas.drawPath(selection, paint);
        paint.setStyle(Paint.Style.FILL);
        for (int index = 0; index < handles.length; index += 2) {
            paint.setColor(0xFF104F49);
            canvas.drawCircle(handles[index], handles[index + 1], handleRadius, paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(handles[index], handles[index + 1], handleRadius * 0.61f, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bounds.isEmpty()) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                updateHandles();
                double nearestDistance = handleRadius * 3;
                for (int index = 0; index < handles.length; index += 2) {
                    double distance = Math.hypot(event.getX() - handles[index], event.getY() - handles[index + 1]);
                    if (distance < nearestDistance) {
                        nearestDistance = distance;
                        activeCorner = index;
                    }
                }
                return activeCorner >= 0;
            case MotionEvent.ACTION_MOVE:
                if (activeCorner < 0) {
                    return false;
                }
                float[] point = {event.getX(), event.getY()};
                viewToImage.mapPoints(point);
                float[] candidate = corners.clone();
                candidate[activeCorner] = clamp(point[0] / bitmap.getWidth());
                candidate[activeCorner + 1] = clamp(point[1] / bitmap.getHeight());
                if (isConvex(candidate)) {
                    System.arraycopy(candidate, 0, corners, 0, corners.length);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                activeCorner = -1;
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                activeCorner = -1;
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void updateHandles() {
        for (int index = 0; index < handles.length; index += 2) {
            handles[index] = corners[index] * bitmap.getWidth();
            handles[index + 1] = corners[index + 1] * bitmap.getHeight();
        }
        imageToView.mapPoints(handles);
    }

    private static boolean isConvex(float[] points) {
        for (int first = 0; first < points.length; first += 2) {
            int second = (first + 2) % points.length;
            int third = (first + 4) % points.length;
            float cross = (points[second] - points[first]) * (points[third + 1] - points[second + 1])
                    - (points[second + 1] - points[first + 1]) * (points[third] - points[second]);
            if (cross < 0.002f) {
                return false;
            }
        }
        return true;
    }

    private static float clamp(float value) {
        return Math.max(0, Math.min(1, value));
    }
}
