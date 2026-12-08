package com.haval.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * Top-down vehicle, modelled on the instrument-cluster "car with doors" overlay
 * the stock Split app shows in notifications: a clean SUV silhouette seen from
 * above with clear panel seams, and four doors plus the hood and trunk that
 * swing / lift open (eased animation) and glow amber while open. Tyre pressures
 * are plain TextViews around this view (see HomeActivity), so they can be large.
 *
 * <p>The exterior lamps live on the same car (the retired "Свет" card drew its
 * own copy): low beam throws warm cones ahead, high beam throws longer/wider/
 * brighter cooler cones, and indicators / hazard blink the corner lamps in
 * phase. States come from {@link CarState}, folded with {@link CarVisualDebug}
 * by the activity. The rear lamps show position lights with the headlights
 * and brighten when the factory cluster reports its brake lamp flag.</p>
 *
 * Reads a shared {@link CarState}; the owning activity calls {@link #refresh()}
 * on each update, which drives the open/close animation. All geometry scales to
 * the view size.
 *
 * Panel indices (matching CarState.doorOpen / the adapter's door_status):
 * 0 FL, 1 FR, 2 RL, 3 RR, 4 hood, 5 trunk.
 */
public final class CarPanelView extends View {

    // Derived from the theme palette in setPalette (dark defaults until then).
    private int BODY = Color.parseColor("#263241");
    private int BODY_EDGE = Color.parseColor("#48586b");
    private int PANEL = Color.parseColor("#1a2330");
    private int GLASS = Color.parseColor("#0e151f");
    private int SEAM = Color.parseColor("#3a4757");
    private int WHEEL = Color.parseColor("#0a0d11");
    private static final int AMBER = Color.parseColor("#ff9a4d");
    private static final int WARN = Color.parseColor("#ff5a5a");
    private static final int HEADLIGHT = Color.parseColor("#fff2cf");
    private static final int TAILLIGHT = Color.parseColor("#ac2637");
    private static final int STOPLIGHT = Color.parseColor("#ff545c");
    private static final int HIGH_BEAM = Color.parseColor("#e8f4ff");
    private static final int TURN = Color.parseColor("#ffb340");
    private static final long BLINK_PERIOD_MS = 760L;

    private final CarState state;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private final Path beamPath = new Path();

    private int accent = Color.parseColor("#5ab0ff");

    // Exterior lamps (see setLights).
    private boolean lowBeamOn;
    private boolean highBeamOn;
    private boolean leftTurnOn;
    private boolean rightTurnOn;
    private boolean hazardOn;
    private boolean brakeOn;
    private float brakeBrightness;
    private ValueAnimator brakeAnimator;
    private boolean blinking;
    /** Shared blink phase anchor, set once per on-period so updates never restart it. */
    private long blinkAnchorMs = -1L;

    // Eased 0..1 openness per panel: FL, FR, RL, RR, hood, trunk.
    private final float[] openness = new float[6];
    private boolean demo = false;
    private boolean animating = false;
    // Phone-only test overrides; real topic values always win (see HomeActivity).
    private boolean debugDoorsOpen;
    private boolean debugDoorUnlocked;
    private final Runnable animStep = new Runnable() {
        @Override
        public void run() {
            boolean stillMoving = false;
            for (int i = 0; i < 6; i++) {
                boolean open = demo || state.doorOpen[i] || (debugDoorsOpen && i < 4);
                float target = open ? 1f : 0f;
                float delta = target - openness[i];
                if (Math.abs(delta) > 0.004f) {
                    openness[i] += delta * 0.18f;
                    stillMoving = true;
                } else {
                    openness[i] = target;
                }
            }
            invalidate();
            if (stillMoving) {
                postOnAnimation(this);
            } else {
                animating = false;
            }
        }
    };

    /** Indicator blink at ~11 fps; 90 ms is far cheaper than a per-frame animation. */
    private final Runnable blinkStep = new Runnable() {
        @Override
        public void run() {
            if (!blinking) {
                return;
            }
            if (!indicatorsActive() || getVisibility() != VISIBLE) {
                blinking = false;
                blinkAnchorMs = -1L;
                invalidate();
                return;
            }
            if (blinkAnchorMs < 0L) {
                blinkAnchorMs = SystemClock.uptimeMillis();
            }
            invalidate();
            postDelayed(this, 90L);
        }
    };

    public CarPanelView(Context context, CarState state) {
        super(context);
        this.state = state;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Tints body, glass and seams from the theme so a light theme gets a light car. */
    public void setPalette(ThemeStore.Palette p) {
        accent = p.accent;
        if (p.light) {
            BODY = blend(p.card, p.ink, 0.10f);
            BODY_EDGE = blend(p.card, p.ink, 0.35f);
            PANEL = blend(p.card, p.ink, 0.18f);
            GLASS = blend(p.card, p.ink, 0.55f);
            SEAM = blend(p.card, p.ink, 0.30f);
            WHEEL = blend(p.card, p.ink, 0.75f);
        } else {
            BODY = blend(p.card, p.ink, 0.10f);
            BODY_EDGE = blend(p.card, p.ink, 0.25f);
            PANEL = blend(p.bg, p.card, 0.6f);
            GLASS = blend(p.bg, Color.BLACK, 0.35f);
            SEAM = blend(p.line, p.ink, 0.12f);
            WHEEL = blend(p.bg, Color.BLACK, 0.6f);
        }
        invalidate();
    }

    public void setAccent(int color) {
        this.accent = color;
        invalidate();
    }

    /**
     * Effective lamp state; call on every car update (cheap when unchanged).
     * The activity already resolved "reported topic vs debug override".
     */
    public void setLights(boolean lowBeamOn, boolean highBeamOn,
                          boolean leftTurnOn, boolean rightTurnOn, boolean hazardOn,
                          boolean brakeOn) {
        if (this.brakeOn != brakeOn) {
            animateBrake(brakeOn);
        }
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
            blinkAnchorMs = SystemClock.uptimeMillis();
            postDelayed(blinkStep, 60L);
        }
        invalidate();
    }

    /**
     * True while any side should be painted blinking. Besides the flags passed
     * to {@link #setLights} this includes the per-indicator hold in
     * {@link CarState}: the adapter reports a switch, and sparse 1 Hz samples
     * of a 760 ms blink would otherwise drop the lamp on every zero.
     */
    private boolean indicatorsActive() {
        long now = SystemClock.uptimeMillis();
        return leftTurnOn || rightTurnOn || hazardOn
                || state.leftTurnBlinking(now)
                || state.rightTurnBlinking(now)
                || state.hazardBlinking(now);
    }

    /** Preview toggle: opens/closes every panel so the animation is visible without live door data. */
    public void toggleDemo() {
        demo = !demo;
        refresh();
    }

    /**
     * Phone-only overrides for the lock screenshot: open the four doors and/or
     * force the unlocked padlock. The activity only passes them when the car
     * topic did not report a value, so a real car always wins.
     */
    public void setDoorDebug(boolean doorsOpen, boolean unlocked) {
        if (debugDoorsOpen == doorsOpen && debugDoorUnlocked == unlocked) {
            return;
        }
        debugDoorsOpen = doorsOpen;
        debugDoorUnlocked = unlocked;
        refresh();
    }

    /** Call when {@link CarState} changes: redraws and (re)starts the open/close animation. */
    public void refresh() {
        if (!animating) {
            animating = true;
            postOnAnimation(animStep);
        }
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (indicatorsActive() && !blinking) {
            blinking = true;
            blinkAnchorMs = SystemClock.uptimeMillis();
            postDelayed(blinkStep, 60L);
        }
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        // A hidden card must not keep an 11 fps blink loop alive on the head
        // unit (blinkStep stops itself); resume it if the card is brought back
        // while the lights blink, without restarting a still-running phase.
        if (visibility == VISIBLE && indicatorsActive() && !blinking) {
            blinking = true;
            blinkAnchorMs = SystemClock.uptimeMillis();
            postDelayed(blinkStep, 60L);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        animating = false;
        blinking = false;
        blinkAnchorMs = -1L;
        if (brakeAnimator != null) {
            brakeAnimator.cancel();
            brakeAnimator = null;
            brakeBrightness = brakeOn ? 1f : 0f;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        // h/25 leaves ~4u above the nose for the beam cones and keeps the whole
        // car inside the card even when high beam is on.
        float u = Math.min(w / 14f, h / 25f);
        float bodyW = u * 9f;
        float bodyH = u * 20f;
        float cx = w / 2f;
        float left = cx - bodyW / 2f;
        float right = cx + bodyW / 2f;
        float cy = h / 2f + u * 1.4f;
        float top = cy - bodyH / 2f;
        float bottom = cy + bodyH / 2f;

        // --- exterior lamps that spill past the body ---
        if (lowBeamOn || highBeamOn) {
            drawBeams(canvas, u, left, right, top);
        }

        // --- wheels (under the body) ---
        float wheelW = u * 1.1f;
        float wheelH = u * 2.8f;
        drawWheel(canvas, left - wheelW * 0.35f, top + u * 3.2f, wheelW, wheelH);
        drawWheel(canvas, right - wheelW * 0.65f, top + u * 3.2f, wheelW, wheelH);
        drawWheel(canvas, left - wheelW * 0.35f, bottom - u * 3.2f - wheelH, wheelW, wheelH);
        drawWheel(canvas, right - wheelW * 0.65f, bottom - u * 3.2f - wheelH, wheelW, wheelH);

        // --- body shell: rounded SUV, very slightly tapered at the nose ---
        float nose = bodyW * 0.08f;
        path.reset();
        path.moveTo(left + nose, top);
        path.quadTo(cx, top - u * 0.4f, right - nose, top);
        path.quadTo(right, top + u * 0.2f, right, top + u * 2.4f);
        path.lineTo(right, bottom - u * 2.4f);
        path.quadTo(right, bottom, right - u * 1.2f, bottom);
        path.lineTo(left + u * 1.2f, bottom);
        path.quadTo(left, bottom, left, bottom - u * 2.4f);
        path.lineTo(left, top + u * 2.4f);
        path.quadTo(left, top + u * 0.2f, left + nose, top);
        path.close();
        fill.setColor(BODY);
        canvas.drawPath(path, fill);
        stroke.setColor(BODY_EDGE);
        stroke.setStrokeWidth(u * 0.22f);
        canvas.drawPath(path, stroke);

        // --- hood (front) and trunk (rear): lift + glow when open ---
        drawLidPanel(canvas, openness[4], left + u, top + u * 0.6f,
                right - u, top + u * 3.4f, u, true);
        drawLidPanel(canvas, openness[5], left + u, bottom - u * 3.4f,
                right - u, bottom - u * 0.6f, u, false);

        // --- windshield / rear glass ---
        fill.setColor(GLASS);
        roundRect(left + u * 1.4f, top + u * 3.8f, right - u * 1.4f, top + u * 5.6f, u * 0.5f);
        canvas.drawPath(path, fill);
        roundRect(left + u * 1.4f, bottom - u * 5.6f, right - u * 1.4f, bottom - u * 3.8f, u * 0.5f);
        canvas.drawPath(path, fill);

        // --- roof / panoramic glass (cabin centre) ---
        fill.setColor(PANEL);
        roundRect(left + u * 1.1f, top + u * 5.6f, right - u * 1.1f, bottom - u * 5.6f, u * 0.8f);
        canvas.drawPath(path, fill);
        fill.setColor(GLASS);
        roundRect(left + u * 1.9f, top + u * 6.2f, right - u * 1.9f, bottom - u * 6.2f, u * 0.6f);
        canvas.drawPath(path, fill);
        // Roof centre seam.
        stroke.setColor(SEAM);
        stroke.setStrokeWidth(u * 0.12f);
        canvas.drawLine(cx, top + u * 6.2f, cx, bottom - u * 6.2f, stroke);

        // --- side mirrors (just ahead of the front doors) ---
        fill.setColor(BODY_EDGE);
        roundRect(left - u * 0.7f, top + u * 5.2f, left + u * 0.1f, top + u * 6.1f, u * 0.3f);
        canvas.drawPath(path, fill);
        roundRect(right - u * 0.1f, top + u * 5.2f, right + u * 0.7f, top + u * 6.1f, u * 0.3f);
        canvas.drawPath(path, fill);

        // --- lights ---
        drawLamps(canvas, u, left, right, top, bottom);

        // --- doors: swing out from their hinges ---
        float doorLen = u * 4.6f;
        float frontY = top + u * 6.0f;
        float rearY = frontY + doorLen + u * 0.3f;
        drawDoor(canvas, openness[0], left, frontY, doorLen, u, true);   // FL
        drawDoor(canvas, openness[2], left, rearY, doorLen, u, true);    // RL
        drawDoor(canvas, openness[1], right, frontY, doorLen, u, false); // FR
        drawDoor(canvas, openness[3], right, rearY, doorLen, u, false);  // RR

        // Lock badge between the two rows: locked = closed shackle, any open
        // door (or an explicit "unlocked" report) = open shackle. It lives on
        // the roof centre, where no belt badge is drawn.
        drawDoorLock(canvas, u, cx, top + u * 10f);

        // --- seat-belt warnings inside the cabin (only unbuckled seats shown) ---
        float cabinL = left + u * 1.9f;
        float cabinR = right - u * 1.9f;
        float cabinT = top + u * 6.2f;
        float cabinB = bottom - u * 6.2f;
        float cw = cabinR - cabinL;
        float ch = cabinB - cabinT;
        float colL = cabinL + cw * 0.27f;
        float colC = cabinL + cw * 0.5f;
        float colR = cabinL + cw * 0.73f;
        float rowFront = cabinT + ch * 0.26f;
        float rowRear = cabinT + ch * 0.72f;
        // In demo mode (long-press) show a sample so placement is visible without live data.
        boolean[] belt = state.beltUnbuckled;
        drawBeltIfNeeded(canvas, belt[0] || demo, colL, rowFront, u); // FL driver
        drawBeltIfNeeded(canvas, belt[1] || demo, colR, rowFront, u); // FR
        drawBeltIfNeeded(canvas, belt[2] || demo, colL, rowRear, u);  // RL
        drawBeltIfNeeded(canvas, belt[3] || demo, colC, rowRear, u);  // RC rear-centre
        drawBeltIfNeeded(canvas, belt[4] || demo, colR, rowRear, u);  // RR

    }

    private void animateBrake(boolean on) {
        brakeOn = on;
        if (brakeAnimator != null) {
            brakeAnimator.cancel();
        }
        float target = on ? 1f : 0f;
        brakeAnimator = ValueAnimator.ofFloat(brakeBrightness, target);
        brakeAnimator.setDuration(on ? 110L : 160L);
        brakeAnimator.addUpdateListener(animation -> {
            brakeBrightness = (float) animation.getAnimatedValue();
            invalidate();
        });
        brakeAnimator.start();
    }

    /** Head/tail lamps and blinking indicator corners. */
    private void drawLamps(Canvas canvas, float u, float left, float right,
                           float top, float bottom) {
        float lampH = u * 0.8f;
        float lampTop = top + u * 0.5f;
        int headColor = highBeamOn ? HIGH_BEAM : lowBeamOn ? HEADLIGHT
                : blend(BODY, HEADLIGHT, 0.4f);
        fill.setColor(headColor);
        roundRect(left + u * 1.2f, lampTop, left + u * 2.6f, lampTop + lampH, u * 0.3f);
        canvas.drawPath(path, fill);
        roundRect(right - u * 2.6f, lampTop, right - u * 1.2f, lampTop + lampH, u * 0.3f);
        canvas.drawPath(path, fill);

        float tailTop = bottom - u * 1.3f;
        float leftTail = left + u * 1.2f;
        float rightTail = right - u * 2.6f;
        if (brakeBrightness > 0f) {
            fill.setColor(Color.argb(Math.round(75 * brakeBrightness), 255, 54, 68));
            float glow = u * 0.35f * brakeBrightness;
            float radius = u * 0.6f;
            canvas.drawRoundRect(leftTail - glow, tailTop - glow, leftTail + u * 1.4f + glow,
                    tailTop + lampH + glow, radius, radius, fill);
            canvas.drawRoundRect(rightTail - glow, tailTop - glow, rightTail + u * 1.4f + glow,
                    tailTop + lampH + glow, radius, radius, fill);
        }
        int tailColor = lowBeamOn || highBeamOn ? TAILLIGHT : blend(BODY_EDGE, TAILLIGHT, 0.25f);
        fill.setColor(blend(tailColor, STOPLIGHT, brakeBrightness));
        roundRect(left + u * 1.2f, tailTop, left + u * 2.6f, tailTop + lampH, u * 0.3f);
        canvas.drawPath(path, fill);
        roundRect(right - u * 2.6f, tailTop, right - u * 1.2f, tailTop + lampH, u * 0.3f);
        canvas.drawPath(path, fill);

        // Indicators blink in phase (hazard = both sides). The phase is anchored
        // once when the on-period starts, so 1 Hz topic updates cannot restart
        // or jitter the 760 ms cycle.
        long now = SystemClock.uptimeMillis();
        if (blinkAnchorMs < 0L) {
            blinkAnchorMs = now;
        }
        boolean lit = (now - blinkAnchorMs) % BLINK_PERIOD_MS < BLINK_PERIOD_MS / 2;
        if (lit) {
            boolean leftSide = leftTurnOn || state.leftTurnBlinking(now)
                    || hazardOn || state.hazardBlinking(now);
            boolean rightSide = rightTurnOn || state.rightTurnBlinking(now)
                    || hazardOn || state.hazardBlinking(now);
            if (leftSide) {
                drawTurnLamp(canvas, u, left + u * 0.35f, top + u * 0.45f);
                drawTurnLamp(canvas, u, left + u * 0.35f, bottom - u * 1.55f);
            }
            if (rightSide) {
                drawTurnLamp(canvas, u, right - u * 0.95f, top + u * 0.45f);
                drawTurnLamp(canvas, u, right - u * 0.95f, bottom - u * 1.55f);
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
        float leftLampCx = left + u * 1.9f;
        float rightLampCx = right - u * 1.9f;
        int red = Color.red(high ? HIGH_BEAM : HEADLIGHT);
        int green = Color.green(high ? HIGH_BEAM : HEADLIGHT);
        int blue = Color.blue(high ? HIGH_BEAM : HEADLIGHT);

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

    /** Red seat badge with a white belt stripe, marking an unbuckled occupant. */
    private void drawBeltIfNeeded(Canvas canvas, boolean show, float cx, float cy, float u) {
        if (!show) {
            return;
        }
        float r = u * 0.95f;
        fill.setColor(WARN);
        canvas.drawCircle(cx, cy, r, fill);
        stroke.setColor(Color.WHITE);
        stroke.setStrokeWidth(u * 0.26f);
        canvas.drawLine(cx - r * 0.45f, cy - r * 0.55f, cx + r * 0.4f, cy + r * 0.6f, stroke);
        fill.setColor(Color.WHITE);
        canvas.drawCircle(cx + r * 0.08f, cy + r * 0.12f, u * 0.17f, fill);
    }

    private void drawWheel(Canvas canvas, float x, float y, float wheelW, float wheelH) {
        fill.setColor(WHEEL);
        rect.set(x, y, x + wheelW, y + wheelH);
        canvas.drawRoundRect(rect, wheelW * 0.4f, wheelW * 0.4f, fill);
    }

    /** Hood (front==true) or trunk: the panel slides outward and glows as it opens. */
    private void drawLidPanel(Canvas canvas, float open, float l, float t, float r, float b,
                              float u, boolean front) {
        float shift = (front ? -1f : 1f) * open * u * 1.4f;
        fill.setColor(blend(PANEL, AMBER, open));
        rect.set(l, t + shift, r, b + shift);
        canvas.drawRoundRect(rect, u * 0.5f, u * 0.5f, fill);
        if (open > 0.02f) {
            stroke.setColor(AMBER);
            stroke.setStrokeWidth(u * 0.16f);
            canvas.drawRoundRect(rect, u * 0.5f, u * 0.5f, stroke);
        }
    }

    /**
     * A side door rotates about its front hinge: flush with the body when closed,
     * swung ~70° outward when open, glowing amber. The hinge is at (hingeX, y),
     * the door extends toward the rear (down) by {@code doorLen}.
     */
    private void drawDoor(Canvas canvas, float open, float hingeX, float y,
                          float doorLen, float u, boolean leftSide) {
        // Closed state is just the seam; nothing to swing.
        if (open <= 0.01f) {
            stroke.setColor(SEAM);
            stroke.setStrokeWidth(u * 0.14f);
            canvas.drawLine(hingeX, y, hingeX, y + doorLen, stroke);
            return;
        }
        canvas.save();
        // Swing outward (away from the car centre): clockwise for the left side,
        // counter-clockwise for the right, in Android's y-down coordinates.
        float angle = open * 70f * (leftSide ? 1f : -1f);
        canvas.rotate(angle, hingeX, y);
        float thick = u * 0.5f;
        float outer = leftSide ? hingeX - thick : hingeX + thick;
        float panelL = Math.min(hingeX, outer);
        float panelR = Math.max(hingeX, outer);
        fill.setColor(blend(BODY, AMBER, open));
        rect.set(panelL, y, panelR, y + doorLen);
        canvas.drawRoundRect(rect, thick * 0.5f, thick * 0.5f, fill);
        stroke.setColor(AMBER);
        stroke.setStrokeWidth(u * 0.16f);
        canvas.drawRoundRect(rect, thick * 0.5f, thick * 0.5f, stroke);
        canvas.restore();
    }


    /**
     * Door-lock badge. Locked (all doors closed, or GWM_DoorLockSts = 0) is a
     * closed padlock in the accent colour; an open door or GWM_DoorLockSts =
     * 1/2 paints the shackle open in amber. With no lock topic at all, all
     * four doors closed is the documented fallback: the car is treated as
     * locked, which is exactly the state the old UI never showed.
     */
    private void drawDoorLock(Canvas canvas, float u, float cx, float cy) {
        boolean doorsOpen = debugDoorsOpen;
        for (int i = 0; i < 4; i++) {
            doorsOpen |= state.doorOpen[i];
        }
        boolean locked;
        if (doorsOpen || debugDoorUnlocked) {
            locked = false;
        } else if (state.doorLockKnown) {
            locked = state.doorLockSts == CarState.DOOR_LOCK_ALL_LOCKED;
        } else {
            locked = true;
        }
        int color = locked ? accent : AMBER;

        // Dark plate keeps the glyph readable over the panoramic glass.
        fill.setColor(Color.argb(225, Color.red(PANEL), Color.green(PANEL), Color.blue(PANEL)));
        canvas.drawCircle(cx, cy, u * 1.55f, fill);
        stroke.setColor(blend(PANEL, color, 0.55f));
        stroke.setStrokeWidth(u * 0.12f);
        canvas.drawCircle(cx, cy, u * 1.55f, stroke);

        float bodyW = u * 1.45f;
        float bodyH = u * 1.0f;
        float bodyL = cx - bodyW / 2f;
        float bodyT = cy + u * 0.12f;
        float bodyR = cx + bodyW / 2f;
        float bodyB = bodyT + bodyH;
        fill.setColor(color);
        rect.set(bodyL, bodyT, bodyR, bodyB);
        canvas.drawRoundRect(rect, u * 0.18f, u * 0.18f, fill);

        // Keyhole.
        fill.setColor(PANEL);
        canvas.drawCircle(cx, bodyT + bodyH * 0.42f, u * 0.15f, fill);

        // Shackle: full half-circle when locked, ~150° with the right leg up
        // when unlocked, so the two states differ at a glance.
        stroke.setColor(color);
        stroke.setStrokeWidth(u * 0.22f);
        rect.set(cx - u * 0.5f, cy - u * 0.78f, cx + u * 0.5f, cy + u * 0.28f);
        if (locked) {
            canvas.drawArc(rect, 180f, 180f, false, stroke);
        } else {
            canvas.drawArc(rect, 180f, 148f, false, stroke);
        }
    }

    /** Builds a rounded-rect into {@link #path} (reused so draws stay allocation-free). */
    private void roundRect(float l, float t, float r, float b, float radius) {
        path.reset();
        rect.set(l, t, r, b);
        path.addRoundRect(rect, radius, radius, Path.Direction.CW);
    }

    private static int blend(int from, int to, float ratio) {
        float r = Math.max(0f, Math.min(1f, ratio));
        int red = Math.round(Color.red(from) * (1 - r) + Color.red(to) * r);
        int green = Math.round(Color.green(from) * (1 - r) + Color.green(to) * r);
        int blue = Math.round(Color.blue(from) * (1 - r) + Color.blue(to) * r);
        return Color.rgb(red, green, blue);
    }

}
