package com.haval.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * Circular media control that draws its icon (rewind / forward / play / pause)
 * on the canvas, so it looks crisp and identical on any head-unit font. The
 * accent button (play/pause) uses a filled accent circle with a dark glyph; the
 * side buttons use a soft circle with a light glyph.
 */
public final class MediaButton extends View {

    public static final int PREV = 0;
    public static final int NEXT = 1;
    public static final int PLAY = 2;
    public static final int PAUSE = 3;

    private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private int type;
    private int circleColor;
    private int glyphColor;

    public MediaButton(Context context, int type, int circleColor, int glyphColor) {
        super(context);
        this.type = type;
        this.circleColor = circleColor;
        this.glyphColor = glyphColor;
        setClickable(true);
        setFocusable(true);
    }

    public void setType(int type) {
        this.type = type;
        invalidate();
    }

    public void setColors(int circleColor, int glyphColor) {
        this.circleColor = circleColor;
        this.glyphColor = glyphColor;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        float cx = w / 2f;
        float cy = h / 2f;
        float r = Math.min(w, h) / 2f;

        circle.setColor(circleColor);
        circle.setAlpha(isPressed() ? 180 : 255);
        canvas.drawCircle(cx, cy, r, circle);

        glyph.setColor(glyphColor);
        glyph.setStyle(Paint.Style.FILL);
        float s = r * 0.42f; // glyph half-size

        switch (type) {
            case PLAY:
                path.reset();
                path.moveTo(cx - s * 0.7f, cy - s);
                path.lineTo(cx - s * 0.7f, cy + s);
                path.lineTo(cx + s, cy);
                path.close();
                canvas.drawPath(path, glyph);
                break;
            case PAUSE: {
                float bw = s * 0.55f;
                float gap = s * 0.45f;
                rect.set(cx - gap - bw, cy - s, cx - gap, cy + s);
                canvas.drawRoundRect(rect, bw * 0.25f, bw * 0.25f, glyph);
                rect.set(cx + gap, cy - s, cx + gap + bw, cy + s);
                canvas.drawRoundRect(rect, bw * 0.25f, bw * 0.25f, glyph);
                break;
            }
            case PREV:
                drawRewind(canvas, cx, cy, s, true);
                break;
            case NEXT:
            default:
                drawRewind(canvas, cx, cy, s, false);
                break;
        }
    }

    /** Two triangles — pointing left (rewind / previous) or right (forward / next). */
    private void drawRewind(Canvas canvas, float cx, float cy, float s, boolean pointLeft) {
        float tw = s * 0.95f;
        if (pointLeft) {
            drawTriangle(canvas, cx + s * 0.05f, cx + s * 0.05f + tw, cy, s);
            drawTriangle(canvas, cx - s * 0.95f, cx - s * 0.95f + tw, cy, s);
        } else {
            drawTriangle(canvas, cx - s * 0.05f, cx - s * 0.05f - tw, cy, s);
            drawTriangle(canvas, cx + s * 0.95f, cx + s * 0.95f - tw, cy, s);
        }
    }

    /** A triangle with its apex at apexX and vertical base at baseX. */
    private void drawTriangle(Canvas canvas, float apexX, float baseX, float cy, float s) {
        path.reset();
        path.moveTo(baseX, cy - s);
        path.lineTo(baseX, cy + s);
        path.lineTo(apexX, cy);
        path.close();
        canvas.drawPath(path, glyph);
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }
}
