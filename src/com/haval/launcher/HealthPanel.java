package com.haval.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Shared by the journal and statistics. These are historical samples, never live CAN values. */
final class HealthPanel extends LinearLayout {
    private final ThemeStore.Palette palette;
    private final int warning;

    HealthPanel(Context context, ThemeStore.Palette palette, List<float[]> days, List<Float> volts) {
        super(context);
        this.palette = palette;
        warning = palette.light ? 0xffb33b0b : 0xffffaa63;
        boolean narrow = Ui.isPortrait(context);
        setOrientation(narrow ? VERTICAL : HORIZONTAL);
        setGravity(Gravity.TOP);
        addView(tyres(days), narrow ? Ui.matchW(LayoutParams.WRAP_CONTENT) : Ui.weightW(1));
        addView(Ui.gap(context, dp(12)));
        addView(battery(volts), narrow ? Ui.matchW(LayoutParams.WRAP_CONTENT) : Ui.weightW(1));
    }

    private int dp(int size) { return Ui.dp(getContext(), size); }

    private LinearLayout section(int icon, int color, String title, String detail) {
        Context c = getContext();
        LinearLayout box = Ui.column(c);
        box.setBackground(Ui.surface(c, palette, 24));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout header = Ui.row(c);
        header.addView(Ui.badge(c, icon, color));
        header.addView(Ui.gap(c, dp(8)));
        header.addView(Ui.label(c, 20, palette.ink, true, title), Ui.weightW(1));
        header.addView(Ui.label(c, 14, palette.muted, false, detail));
        box.addView(header);
        box.addView(Ui.gap(c, dp(10)));
        return box;
    }

    private LinearLayout tyres(List<float[]> days) {
        Context c = getContext();
        LinearLayout box = section(R.drawable.ic_tyre, 0xff008f79, "Шины · TPMS", "На холодную");
        float[] last = days.isEmpty() ? null : days.get(days.size() - 1);
        float[] leak = CarHealth.findLeak(days);
        int suspect = leak == null ? -1 : (int) leak[0];
        boolean bad = false;
        String[] names = {"Перед. лев.", "Перед. прав.", "Зад. лев.", "Зад. прав."};
        LinearLayout row = Ui.row(c);
        for (int w = 0; w < 4; w++) {
            LinearLayout col = Ui.column(c);
            TyreGauge dial = new TyreGauge(c, palette, w, false);
            float bar = last == null ? Float.NaN : last[w + 1];
            bad |= CarState.tyrePressureBad(bar);
            dial.update(bar, Float.NaN, suspect == w);
            col.addView(dial, Ui.matchW(dp(94)));
            TextView label = Ui.label(c, 13, palette.muted, false, names[w]);
            label.setGravity(Gravity.CENTER);
            col.addView(label, Ui.matchW(dp(26)));
            row.addView(col, Ui.weightW(1));
        }
        box.addView(row);
        String note = last == null ? "Ждём показаний всех четырёх колёс"
                : (bad ? "Проверь давление" : "Давление в норме") + " · дней наблюдения " + days.size();
        if (leak != null) note = CarHealth.WHEEL_NAMES[suspect] + " · возможная утечка, −"
                + LogActivity.fmt(leak[1], 2) + " бар относительно остальных";
        caption(box, note, bad || suspect >= 0);
        return box;
    }

    private LinearLayout battery(List<Float> volts) {
        Context c = getContext();
        int n = volts.size();
        String latest = n == 0 ? "— В" : LogActivity.fmt(volts.get(n - 1), 1) + " В";
        LinearLayout box = section(R.drawable.ic_battery, 0xff267be9, "АКБ до запуска", latest);
        String verdict = CarHealth.batteryVerdict(volts);
        if (n == 0) {
            TextView empty = Ui.label(c, 16, palette.muted, false, "Пока нет замеров до запуска двигателя");
            empty.setGravity(Gravity.CENTER);
            empty.setBackground(Ui.round(Ui.alpha(palette.soft, 170), dp(16)));
            box.addView(empty, Ui.matchW(dp(120)));
        } else {
            box.addView(new VoltageChart(c, volts.subList(Math.max(0, n - 12), n)), Ui.matchW(dp(120)));
        }
        String status = n == 0 ? "Оценка появится после пяти замеров"
                : n < 5 ? "Накоплено замеров " + n + " из 5"
                : "В пределах нормы · на графике " + Math.min(n, 12) + " из " + n;
        caption(box, verdict != null ? verdict : status, verdict != null);
        return box;
    }

    private void caption(LinearLayout box, String text, boolean warn) {
        box.addView(Ui.gap(getContext(), dp(8)));
        box.addView(Ui.label(getContext(), 14, warn ? warning : palette.muted, warn, text));
    }

    private final class VoltageChart extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path curve = new Path(), area = new Path();
        private final List<Float> values;
        private final float min, max;
        private final String high, low;
        private Shader gradient;

        VoltageChart(Context c, List<Float> values) {
            super(c);
            this.values = values;
            float bottom = 12f, top = 12.8f;
            StringBuilder description = new StringBuilder("Напряжение до запуска, В");
            for (float v : values) {
                bottom = Math.min(bottom, v);
                top = Math.max(top, v);
                description.append(", ").append(LogActivity.fmt(v, 1));
            }
            setContentDescription(description);
            min = bottom;
            max = top;
            high = LogActivity.fmt(max, 1);
            low = LogActivity.fmt(min, 1);
            paint.setTextSize(dp(12));
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        private float y(float v) {
            return dp(12) + (max - v) / (max - min) * (getHeight() - dp(40));
        }

        private float x(int i) {
            if (values.size() == 1) return getWidth() * .5f;
            return dp(39) + (getWidth() - dp(50)) * (float) i / (values.size() - 1);
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            gradient = new LinearGradient(0, 0, 0, Math.max(h, 1), Ui.alpha(palette.accent, 88),
                    Ui.alpha(palette.accent, 0), Shader.TileMode.CLAMP);
            curve.reset();
            curve.moveTo(x(0), y(values.get(0)));
            for (int i = 1; i < values.size(); i++) curve.lineTo(x(i), y(values.get(i)));
            area.set(curve);
            area.lineTo(x(values.size() - 1), y(min));
            area.lineTo(x(0), y(min));
            area.close();
        }

        @Override protected void onDraw(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette.muted);
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(high, 0, y(max) + dp(4), paint);
            canvas.drawText(low, 0, y(min) + dp(4), paint);
            if (values.size() > 1) {
                canvas.drawText("Раньше", dp(39), getHeight() - dp(3), paint);
                paint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText("Последний запуск", getWidth(), getHeight() - dp(3), paint);
            }
            paint.setColor(palette.line);
            paint.setStrokeWidth(dp(1));
            for (int i = 0; i < 3; i++) {
                float y = y(min + i * (max - min) / 2);
                canvas.drawLine(dp(36), y, getWidth(), y, paint);
            }
            paint.setShader(gradient);
            canvas.drawPath(area, paint);
            paint.setShader(null);
            paint.setColor(palette.accent);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(3));
            canvas.drawPath(curve, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < values.size(); i++) {
                float v = values.get(i);
                paint.setColor(v < CarHealth.LOW_RESTING_VOLTS ? warning : palette.accent);
                canvas.drawCircle(x(i), y(v), dp(i == values.size() - 1 ? 5 : 3), paint);
            }
        }
    }
}
