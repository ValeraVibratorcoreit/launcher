package com.haval.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * Top-down car for the "Свет" card, drawn in the same flat style as
 * {@link CarPanelView}. States arrive from {@link CarState} (via the owning
 * activity, which also folds in {@link CarVisualDebug} for phone testing):
 *
 * <ul>
 *   <li>low beam — warm cones in front of the car;</li>
 *   <li>high beam — longer, wider and brighter cones, lamps shine cooler;</li>
 *   <li>turn indicators / hazard — front and rear corner lamps blink amber.</li>
 * </ul>
 *
 * All geometry scales to the view size. The blink phase is the only animation;
 * it runs at display refresh rate and stops as soon as no indicator is active.
 */
public final class LightPanelView extends View {

    private static final int LOW_BEAM = Color.parseColor("#fff2cf");
    private static final int HIGH_BEAM = Color.parseColor("#e8f4ff");
    private static final int TAILLIGHT = Color.parseColor("#ff5a5a");
    private static final int TURN = Color.parseColor("#ffb340");
    private static final long BLINK_PERIOD_MS = 760L;

    private boolean lowBeamOn;
    private boolean highBeamOn;
    private boolean leftTurnOn;
    private boolean rightTurnOn;
    private boolean hazardOn;

    private int bodyColor = Color.parseColor("#263241");
    private int bodyEdge = Color.parseColor("#48586b");
    private int glassColor = Color.parseColor("#0e151f");
    private int panelColor = Color.parseColor("#1a2330");
    private int wheelColor = Color.parseColor("#0a0d11");
    private int seamColor = Color.parseColor("#3a4757");

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path bodyPath = new Path();
    private final Path beamPath = new Path();
    private final RectF rect = new RectF();

    private boolean blinking;

    private final Runnable blinkStep = new Runnable() {
        @Override
        public void run() {
            if (!blinking) {
                return;
            }
            if (!indicatorsActive()) {
                blinking = false;
                invalidate();
                return;
            }
            invalidate();
            // 90 ms is enough for a 380 ms blink and far cheaper than a
            // per-frame animation on the head unit.
            postDelayed(this, 90L);
        }
    };

    public LightPanelView(Context context) {
        super(context);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Tints the body with the active theme, like the vehicle card does. */
    public void setPalette(ThemeStore.Palette palette) {
        if (palette.light) {
            bodyColor = blend(palette.card, palette.ink, 0.10f);
            bodyEdge = blend(palette.card, palette.ink, 0.35f);
            glassColor = blend(palette.card, palette.ink, 0.55f);
            panelColor = blend(palette.card, palette.ink, 0.18f);
            wheelColor = blend(palette.card, palette.ink, 0.75f);
            seamColor = blend(palette.card, palette.ink, 0.30f);
        } else {
            bodyColor = blend(palette.card, palette.ink, 0.10f);
            bodyEdge = blend(palette.card, palette.ink, 0.25f);
            glassColor = blend(palette.bg, Color.BLACK, 0.35f);
            panelColor = blend(palette.bg, palette.card, 0.6f);
            wheelColor = blend(palette.bg, Color.BLACK, 0.6f);
            seamColor = blend(palette.line, palette.ink, 0.12f);
        }
        invalidate();
    }

    /** Effective lamp state; call on every car update, cheap when unchanged. */
    public void setLights(boolean lowBeamOn, boolean highBeamOn,
                          boolean leftTurnOn, boolean rightTurnOn, boolean hazardOn) {
        if (this.lowBeamOn == lowBeamOn
                && this.highBeamOn == highBeamOn
                && this.leftTurnOn == leftTurnOn
                && this.rightTurnOn == rightTurnOn
                && this.hazardOn == hazardOn) {
            return;
        }
        this.lowBeamOn = lowBeamOn;
        this.highBeamOn = highBeamOn;
        this.leftTurnOn = leftTurnOn;
        this.rightTurnOn = rightTurnOn;
        this.hazardOn = hazardOn;
        if (indicatorsActive() && !blinking) {
            blinking = true;
            postDelayed(blinkStep, 60L);
        }
        invalidate();
    }

    private boolean indicatorsActive() {
        return leftTurnOn || rightTurnOn || hazardOn;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (indicatorsActive() && !blinking) {
            blinking = true;
            postDelayed(blinkStep, 60L);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        blinking = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        float u = Math.min(w / 13f, h / 20f);
        float bodyW = u * 8f;
        // Leave room above the nose for the beam cones, so they are never clipped.
        float bodyH = Math.min(u * 15f, h * 0.68f);
        float cx = w / 2f;
        float left = cx - bodyW / 2f;
        float right = cx + bodyW / 2f;
        float top = Math.max(u * 3.2f, (h - bodyH) / 2f + h * 0.09f);
        float bottom = top + bodyH;

        if (lowBeamOn || highBeamOn) {
            drawBeams(canvas, u, left, right, top);
        }

        drawWheel(canvas, left - u * 0.95f, top + u * 2.6f, u * 0.9f, u * 2.2f);
        drawWheel(canvas, right - u * 0.0f, top + u * 2.6f, u * 0.9f, u * 2.2f);
        drawWheel(canvas, left - u * 0.95f, bottom - u * 4.8f, u * 0.9f, u * 2.2f);
        drawWheel(canvas, right - u * 0.0f, bottom - u * 4.8f, u * 0.9f, u * 2.2f);

        drawBody(canvas, u, left, top, right, bottom);

        // Glass: windshield, roof, rear window.
        fill.setColor(glassColor);
        roundRect(left + u * 1.2f, top + u * 3.0f, right - u * 1.2f, top + u * 4.5f, u * 0.45f);
        canvas.drawPath(bodyPath, fill);
        fill.setColor(panelColor);
        roundRect(left + u * 1.0f, top + u * 4.6f, right - u * 1.0f, bottom - u * 4.6f, u * 0.7f);
        canvas.drawPath(bodyPath, fill);
        fill.setColor(glassColor);
        roundRect(left + u * 1.6f, top + u * 5.1f, right - u * 1.6f, bottom - u * 5.1f, u * 0.5f);
        canvas.drawPath(bodyPath, fill);
        fill.setColor(glassColor);
        roundRect(left + u * 1.2f, bottom - u * 4.5f, right - u * 1.2f, bottom - u * 3.0f, u * 0.45f);
        canvas.drawPath(bodyPath, fill);
        stroke.setColor(seamColor);
        stroke.setStrokeWidth(u * 0.1f);
        canvas.drawLine(cx, top + u * 5.1f, cx, bottom - u * 5.1f, stroke);

        drawLamps(canvas, u, left, right, top, bottom);
    }

    private void drawBody(Canvas canvas, float u, float left, float top, float right, float bottom) {
        float nose = (right - left) * 0.08f;
        bodyPath.reset();
        bodyPath.moveTo(left + nose, top);
        bodyPath.quadTo((left + right) / 2f, top - u * 0.3f, right - nose, top);
        bodyPath.quadTo(right, top + u * 0.2f, right, top + u * 2.1f);
        bodyPath.lineTo(right, bottom - u * 2.1f);
        bodyPath.quadTo(right, bottom, right - u * 1.0f, bottom);
        bodyPath.lineTo(left + u * 1.0f, bottom);
        bodyPath.quadTo(left, bottom, left, bottom - u * 2.1f);
        bodyPath.lineTo(left, top + u * 2.1f);
        bodyPath.quadTo(left, top + u * 0.2f, left + nose, top);
        bodyPath.close();
        fill.setColor(bodyColor);
        canvas.drawPath(bodyPath, fill);
        stroke.setColor(bodyEdge);
        stroke.setStrokeWidth(u * 0.18f);
        canvas.drawPath(bodyPath, stroke);
    }

    private void drawLamps(Canvas canvas, float u, float left, float right, float top, float bottom) {
        float lampH = u * 0.75f;
        float lampTop = top + u * 0.55f;
        int headColor = highBeamOn ? HIGH_BEAM : lowBeamOn ? LOW_BEAM : blend(bodyColor, LOW_BEAM, 0.4f);
        fill.setColor(headColor);
        roundRect(left + u * 1.0f, lampTop, left + u * 2.35f, lampTop + lampH, u * 0.25f);
        canvas.drawPath(bodyPath, fill);
        roundRect(right - u * 2.35f, lampTop, right - u * 1.0f, lampTop + lampH, u * 0.25f);
        canvas.drawPath(bodyPath, fill);

        float tailTop = bottom - u * 1.3f;
        fill.setColor(blend(bodyColor, TAILLIGHT, 0.22f));
        roundRect(left + u * 1.0f, tailTop, left + u * 2.35f, tailTop + lampH, u * 0.25f);
        canvas.drawPath(bodyPath, fill);
        roundRect(right - u * 2.35f, tailTop, right - u * 1.0f, tailTop + lampH, u * 0.25f);
        canvas.drawPath(bodyPath, fill);

        // Indicators blink in phase (hazard = both sides).
        boolean lit = SystemClock.uptimeMillis() % BLINK_PERIOD_MS < BLINK_PERIOD_MS / 2;
        if (lit) {
            boolean leftSide = leftTurnOn || hazardOn;
            boolean rightSide = rightTurnOn || hazardOn;
            if (leftSide) {
                drawTurnLamp(canvas, u, left + u * 0.35f, top + u * 0.5f);
                drawTurnLamp(canvas, u, left + u * 0.35f, bottom - u * 1.5f);
            }
            if (rightSide) {
                drawTurnLamp(canvas, u, right - u * 0.95f, top + u * 0.5f);
                drawTurnLamp(canvas, u, right - u * 0.95f, bottom - u * 1.5f);
            }
        }
    }

    private void drawTurnLamp(Canvas canvas, float u, float x, float y) {
        fill.setColor(Color.argb(55, 255, 179, 64));
        rect.set(x - u * 0.35f, y - u * 0.3f, x + u * 0.9f, y + u * 1.0f);
        canvas.drawRoundRect(rect, u * 0.4f, u * 0.4f, fill);
        fill.setColor(TURN);
        rect.set(x, y, x + u * 0.55f, y + u * 0.7f);
        canvas.drawRoundRect(rect, u * 0.2f, u * 0.2f, fill);
    }

    /**
     * Beam cones in front of the nose. Low beam: three warm layers, moderate
     * reach. High beam: wider, longer, brighter and cooler.
     */
    private void drawBeams(Canvas canvas, float u, float left, float right, float top) {
        boolean high = highBeamOn;
        float baseY = top + u * 0.9f;
        // Clamp the throw to the space above the nose so a tall/wide card never
        // clips the cone; the high beam remains the longer one.
        float reach = Math.min(high ? u * 5.2f : u * 3.1f, Math.max(u * 1.5f, top - u * 0.25f));
        // Each cone stays over its own lamp and drifts slightly outward, so the
        // two beams read as a pair instead of merging into one blob.
        float tipSpread = high ? u * 3.2f : u * 2.0f;
        float drift = high ? u * 1.1f : u * 0.5f;
        float tipY = top - reach;
        float leftLampCx = left + u * 1.675f;
        float rightLampCx = right - u * 1.675f;
        int red = Color.red(high ? HIGH_BEAM : LOW_BEAM);
        int green = Color.green(high ? HIGH_BEAM : LOW_BEAM);
        int blue = Color.blue(high ? HIGH_BEAM : LOW_BEAM);

        // A halo around the lamp itself, then three nested cones.
        fill.setColor(Color.argb(high ? 65 : 40, red, green, blue));
        canvas.drawCircle(leftLampCx, baseY, u * 1.0f, fill);
        canvas.drawCircle(rightLampCx, baseY, u * 1.0f, fill);
        float[] widths = {1f, 0.66f, 0.36f};
        int[] alphas = high
                ? new int[]{46, 72, 104}
                : new int[]{30, 52, 80};
        for (int layer = 0; layer < widths.length; layer++) {
            fill.setColor(Color.argb(alphas[layer], red, green, blue));
            float outer = tipSpread * widths[layer];
            beamPath.reset();
            beamPath.moveTo(leftLampCx - u * 0.7f, baseY);
            beamPath.lineTo(leftLampCx + u * 0.7f, baseY);
            beamPath.lineTo(leftLampCx - drift + outer, tipY);
            beamPath.lineTo(leftLampCx - drift - outer, tipY);
            beamPath.close();
            canvas.drawPath(beamPath, fill);
            beamPath.reset();
            beamPath.moveTo(rightLampCx - u * 0.7f, baseY);
            beamPath.lineTo(rightLampCx + u * 0.7f, baseY);
            beamPath.lineTo(rightLampCx + drift + outer, tipY);
            beamPath.lineTo(rightLampCx + drift - outer, tipY);
            beamPath.close();
            canvas.drawPath(beamPath, fill);
        }
    }

    private void drawWheel(Canvas canvas, float x, float y, float wheelW, float wheelH) {
        fill.setColor(wheelColor);
        rect.set(x, y, x + wheelW, y + wheelH);
        canvas.drawRoundRect(rect, wheelW * 0.4f, wheelW * 0.4f, fill);
    }

    /** Builds a rounded rect into {@link #bodyPath}; reuses it to stay allocation-free. */
    private void roundRect(float l, float t, float r, float b, float radius) {
        bodyPath.reset();
        rect.set(l, t, r, b);
        bodyPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
    }

    private static int blend(int from, int to, float ratio) {
        float r = Math.max(0f, Math.min(1f, ratio));
        int red = Math.round(Color.red(from) * (1 - r) + Color.red(to) * r);
        int green = Math.round(Color.green(from) * (1 - r) + Color.green(to) * r);
        int blue = Math.round(Color.blue(from) * (1 - r) + Color.blue(to) * r);
        return Color.rgb(red, green, blue);
    }
}
