package com.haval.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.List;

/**
 * The tuning "wave" strip: the whole band as a ruler (FM 87.5–108 MHz,
 * AM 531–1710 kHz) with a sine wave that swells around the tuned frequency, a
 * needle on it, and a dot for every saved preset. Static drawing, redrawn only
 * when the station changes.
 */
public final class RadioScaleView extends View {

    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private int band = RadioController.BAND_FM;
    private int freqKhz = -1;
    private List<RadioController.Preset> presets = java.util.Collections.emptyList();
    private int accent = Color.parseColor("#5ab0ff");
    private int muted = Color.parseColor("#8d9aab");
    private int line = Color.parseColor("#2a3542");

    public RadioScaleView(Context context) {
        super(context);
        tick.setStrokeCap(Paint.Cap.ROUND);
        wave.setStyle(Paint.Style.STROKE);
        wave.setStrokeCap(Paint.Cap.ROUND);
        needle.setStrokeCap(Paint.Cap.ROUND);
        label.setTextAlign(Paint.Align.CENTER);
    }

    public void setColors(int accent, int muted, int line) {
        this.accent = accent;
        this.muted = muted;
        this.line = line;
        invalidate();
    }

    public void setStation(int band, int freqKhz, List<RadioController.Preset> presets) {
        this.band = band;
        this.freqKhz = freqKhz;
        this.presets = presets == null ? java.util.Collections.<RadioController.Preset>emptyList()
                : presets;
        invalidate();
    }

    private boolean am() {
        return band == RadioController.BAND_AM;
    }

    private float min() {
        return am() ? 531f : 87500f;
    }

    private float max() {
        return am() ? 1710f : 108000f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        float unit = Math.min(Ui.dp(getContext(), 46), Math.min(h, w / 5f));
        float pad = unit * .46f;
        float left = pad;
        float right = w - pad;
        float labelSize = unit * 0.3f;
        float baseY = h - labelSize - h * 0.12f;
        float waveMid = baseY * .40f;
        float amp = baseY * .28f;

        // Ruler: minor tick every 1 MHz / 50 kHz, major + label every 4 MHz / 200 kHz.
        float step = am() ? 50f : 1000f;
        int majorEvery = 4;
        float first = (float) Math.ceil(min() / step) * step;
        label.setTextSize(labelSize);
        label.setColor(muted);
        int index = Math.round(first / step);
        for (float f = first; f <= max() + 1f; f += step, index++) {
            float x = xOf(f, left, right);
            boolean major = index % majorEvery == 0;
            tick.setColor(major ? muted : line);
            tick.setStrokeWidth(major ? unit * 0.045f : unit * 0.03f);
            float len = major ? h * 0.2f : h * 0.11f;
            canvas.drawLine(x, baseY - len, x, baseY, tick);
            if (major) {
                String text = am() ? String.valueOf(Math.round(f))
                        : String.valueOf(Math.round(f / 1000f));
                canvas.drawText(text, x, h - h * 0.04f, label);
            }
        }

        // Presets: small dots on the baseline.
        tick.setColor(muted);
        for (RadioController.Preset preset : presets) {
            if (preset.freqKhz >= min() && preset.freqKhz <= max()) {
                canvas.drawCircle(xOf(preset.freqKhz, left, right), baseY + h * 0.06f,
                        unit * 0.035f, tick);
            }
        }

        // Wave: a sine that swells to full height around the tuned frequency.
        boolean tuned = freqKhz >= min() && freqKhz <= max();
        float nx = tuned ? xOf(freqKhz, left, right) : -1f;
        float spread = (right - left) * 0.16f;
        float period = unit * 0.55f;
        path.reset();
        for (float x = left; x <= right; x += 2f) {
            float env = 0.24f;
            if (tuned) {
                float d = (x - nx) / spread;
                env = 0.12f + 0.88f * (float) Math.exp(-d * d);
            }
            float y = waveMid - (float) Math.sin((x - nx) / period * Math.PI * 2) * amp * env;
            if (x == left) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        wave.setColor(Color.argb(170, Color.red(accent), Color.green(accent), Color.blue(accent)));
        wave.setStrokeWidth(unit * 0.05f);
        canvas.drawPath(path, wave);

        if (tuned) {
            needle.setColor(accent);
            needle.setStrokeWidth(unit * 0.07f);
            canvas.drawLine(nx, h * 0.04f, nx, baseY + h * 0.04f, needle);
            canvas.drawCircle(nx, h * 0.06f, unit * 0.07f, needle);
        }
    }

    private float xOf(float freq, float left, float right) {
        float t = (freq - min()) / (max() - min());
        return left + Math.max(0f, Math.min(1f, t)) * (right - left);
    }
}
