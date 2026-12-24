package com.haval.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/** A fixed 0–4 bar dial. The label retains the exact reading even above the scale. */
final class TyreGauge extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ThemeStore.Palette palette;
    private final int wheel;
    private final boolean live;
    private final Typeface medium = Typeface.create(android.graphics.Typeface.DEFAULT, 650, false);
    private float pressure = Float.NaN, temperature = Float.NaN;
    private String value = "—", degrees = "—°";
    private boolean leak;

    TyreGauge(Context context, ThemeStore.Palette palette, int wheel, boolean live) {
        super(context);
        this.palette = palette;
        this.wheel = wheel;
        this.live = live;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setTextAlign(Paint.Align.CENTER);
        setContentDescription(CarHealth.WHEEL_NAMES[wheel] + ", нет данных");
    }

    void update(float bar, float temp, boolean leaking) {
        if (!Float.isFinite(bar) || bar <= 0) bar = Float.NaN;
        if (!Float.isFinite(temp)) temp = Float.NaN;
        if (Float.compare(bar, pressure) == 0 && Float.compare(temp, temperature) == 0
                && leak == leaking) return;
        pressure = bar;
        temperature = temp;
        leak = leaking;
        value = Float.isNaN(bar) ? "—" : LogActivity.fmt(bar, 1);
        degrees = Float.isNaN(temp) ? "—°" : Math.round(temp) + "°";
        setContentDescription(CarHealth.WHEEL_NAMES[wheel] + ", " + value + " бар"
                + (live ? ", " + degrees + "C" : "")
                + (leak ? ", возможна утечка" : ""));
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float size = Math.min(getWidth(), getHeight());
        if (size <= 0) return;
        float x = getWidth() / 2f, y = getHeight() / 2f;
        boolean hot = temperature > 75f;
        boolean warn = leak || CarState.tyrePressureBad(pressure);
        if (live) y -= size * .04f;
        int signal = warn ? (palette.light ? 0xffc42c25 : 0xffff7169)
                : (palette.light ? 0xff009877 : 0xff3adcb1);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(size * .065f);
        float r = size * .415f;
        paint.setColor(palette.line);
        canvas.drawArc(x-r, y-r, x+r, y+r, 142, 256, false, paint);
        if (!Float.isNaN(pressure)) {
            paint.setColor(signal);
            canvas.drawArc(x-r, y-r, x+r, y+r, 142, 256 * Math.min(1, pressure / 4f), false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(medium);
        paint.setColor(warn ? signal : palette.ink);
        paint.setTextSize(size * .31f);
        canvas.drawText(value, x, y + size * (live ? .025f : .085f), paint);
        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(warn ? signal : palette.muted);
        paint.setTextSize(size * .15f);
        canvas.drawText("бар", x, y + size * (live ? .205f : .46f), paint);

        // Only live TPMS reports temperature. Historical samples contain pressure alone.
        if (!live) return;
        int color = hot ? (palette.light ? 0xffb5261b : 0xffff8c81)
                : Float.isNaN(temperature) ? palette.muted : palette.accent;
        float cy = y + size * .392f;
        float halfH = size * .119f;
        float halfW = size * .262f;
        paint.setColor(Ui.alpha(color, palette.light ? 25 : 41));
        canvas.drawRoundRect(x-halfW, cy-halfH, x+halfW, cy+halfH, halfH, halfH, paint);
        paint.setTypeface(medium);
        paint.setColor(color);
        paint.setTextSize(size * .183f);
        float measured = paint.measureText(degrees);
        if (measured > size * .445f) paint.setTextSize(paint.getTextSize() * size * .445f / measured);
        canvas.drawText(degrees, x, cy - (paint.ascent() + paint.descent()) / 2f, paint);
    }
}
