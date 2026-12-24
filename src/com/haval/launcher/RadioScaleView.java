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
        if (w <= 0 || h <= 0) {
            return;
        }
        // Keep the ruler usable in a small home-card preview as well as in the
        // full radio page. Older code derived the wave from a negative x when
        // no station was tuned, which made the curve jump and clip at the edge.
        float unit = Math.max(Ui.dp(getContext(), 8),
                Math.min(Ui.dp(getContext(), 42), Math.min(h, w / 6f)));
        float pad = Math.max(Ui.dp(getContext(), 8), unit * .55f);
        float left = pad;
        float right = w - pad;
        if (right <= left) return;
        float labelSize = Math.max(Ui.dp(getContext(), 8), unit * 0.28f);
        float baseY = Math.max(labelSize * 2f, h - labelSize - h * 0.16f);
        // Keep the waveform compact and centered. The old version used the
        // entire card height, so the curve overlapped the ruler in the GWM
        // landscape card and looked clipped after CardScaler applied its zoom.
        float waveMid = Math.max(unit * 1.1f, h * .25f);
        float amp = Math.max(unit * .12f, Math.min(unit * .28f, h * .06f));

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
        float nx = tuned ? xOf(freqKhz, left, right) : (left + right) * 0.5f;
        float spread = Math.max(unit * 2.0f, (right - left) * 0.18f);
        float period = Math.max(unit * 1.0f, Ui.dp(getContext(), 16));
        path.reset();
        float increment = Math.max(1f, Math.min(2.5f, unit * .07f));
        for (float x = left; x <= right; x += increment) {
            float env = 0.28f;
            if (tuned) {
                float d = (x - nx) / spread;
                env = 0.12f + 0.88f * (float) Math.exp(-d * d);
            }
            float phase = (x - nx) / period * (float) Math.PI * 2f;
            float y = waveMid - (float) Math.sin(phase) * amp * env;
            if (x == left) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        wave.setColor(Color.argb(220, Color.red(accent), Color.green(accent), Color.blue(accent)));
        wave.setStrokeWidth(Math.max(Ui.dp(getContext(), 1), unit * 0.045f));
        canvas.save();
        canvas.clipRect(left, 0, right, Math.max(baseY - unit * .15f, waveMid + amp + unit));
        canvas.drawPath(path, wave);
        canvas.restore();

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
