package com.haval.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Vertical fuel-tank gauge: liquid fills from the bottom to the current
 * percentage, with a gently animated wavy surface so it reads as liquid
 * rather than a static bar. The fill level eases toward a new target over
 * ~700ms whenever {@link #setPercent} changes it, instead of snapping.
 */
public final class FuelTankView extends View {

    private final Paint tankPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint liquidPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();
    private final RectF rect = new RectF();

    private float displayedPercent = 0f;
    private float targetPercent = 0f;
    private float wavePhase = 0f;
    private boolean hasData = false;
    private int liquidColor = Color.parseColor("#5ab0ff");
    private final int outlineColor = Color.parseColor("#3a4757");
    private ValueAnimator levelAnimator;
    private final ValueAnimator waveAnimator;

    public FuelTankView(Context context) {
        super(context);
        tankPaint.setStyle(Paint.Style.STROKE);
        textPaint.setColor(Color.parseColor("#dfe6ee"));
        textPaint.setTextAlign(Paint.Align.CENTER);
        waveAnimator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
        waveAnimator.setDuration(2600);
        waveAnimator.setRepeatCount(ValueAnimator.INFINITE);
        waveAnimator.setInterpolator(new LinearInterpolator());
        waveAnimator.addUpdateListener(a -> {
            wavePhase = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    public void setAccent(int color) {
        this.liquidColor = color;
        invalidate();
    }

    public void setPercent(float percent) {
        hasData = !Float.isNaN(percent);
        targetPercent = hasData ? Math.max(0f, Math.min(100f, percent)) : 0f;
        if (levelAnimator != null) {
            levelAnimator.cancel();
        }
        levelAnimator = ValueAnimator.ofFloat(displayedPercent, targetPercent);
        levelAnimator.setDuration(700);
        levelAnimator.addUpdateListener(a -> {
            displayedPercent = (float) a.getAnimatedValue();
            invalidate();
        });
        levelAnimator.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        waveAnimator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        waveAnimator.cancel();
        if (levelAnimator != null) {
            levelAnimator.cancel();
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
        float strokeW = w * 0.1f;
        tankPaint.setStrokeWidth(strokeW);
        tankPaint.setColor(outlineColor);
        float radius = w * 0.3f;
        rect.set(strokeW, strokeW, w - strokeW, h - strokeW);
        canvas.drawRoundRect(rect, radius, radius, tankPaint);

        canvas.save();
        Path clip = new Path();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);

        float liquidTop = rect.bottom - (rect.height() * displayedPercent / 100f);
        float waveAmp = Math.min(5f, w * 0.08f);
        wavePath.reset();
        wavePath.moveTo(rect.left, rect.bottom + strokeW);
        int steps = 16;
        for (int i = 0; i <= steps; i++) {
            float x = rect.left + rect.width() * i / steps;
            float y = liquidTop + (float) Math.sin(wavePhase + i * 0.8f) * waveAmp;
            wavePath.lineTo(x, y);
        }
        wavePath.lineTo(rect.right, rect.bottom + strokeW);
        wavePath.close();
        liquidPaint.setColor(liquidColor);
        liquidPaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(wavePath, liquidPaint);
        canvas.restore();
    }
}
