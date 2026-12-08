package com.haval.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Trip and fuel journal: this month's figures, a chart of the last eight
 * weeks (distance as bars, consumption as dots), refuels with litres and price
 * the person can fill in, the recent trips, and the slow car-health data
 * (cold tyre pressures, battery before start).
 */
public final class LogActivity extends Activity implements TripLog.Listener {

    private Car car;
    private ThemeStore.Palette palette;
    private LinearLayout content;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        car = Car.get(this);
        palette = new ThemeStore(this).resolve(car.car.state());
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(palette.bg);
        content = Ui.column(this);
        int pad = Ui.dp(this, 18);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        car.trips.addListener(this);
        render();
    }

    @Override
    protected void onStop() {
        super.onStop();
        car.trips.removeListener(this);
    }

    @Override
    public void onTripLogChanged() {
        runOnUiThread(this::render);
    }

    private void render() {
        content.removeAllViews();
        LinearLayout header = Ui.row(this);
        TextView back = chip("‹ Назад");
        back.setOnClickListener(v -> finish());
        header.addView(back);
        header.addView(Ui.gap(this, Ui.dp(this, 16)));
        header.addView(Ui.label(this, 30, palette.ink, true, "Журнал поездок"));
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
        TextView stats = chip("Статистика ›");
        stats.setOnClickListener(v -> startActivity(
                new Intent(LogActivity.this, StatsActivity.class)));
        header.addView(stats);
        content.addView(header);
        gap(14);

        TripLog log = car.trips;
        long monthStart = monthStart();
        float cpk = log.costPerKm();
        float spend = log.monthSpend();
        View[] tiles = {
                tile(fmt(log.kmSince(monthStart), 0), "км за месяц"),
                tile(fmt(log.l100(30), 1), "л/100 за 30 дней"),
                tile(Float.isNaN(cpk) ? "—" : String.format(Locale.getDefault(), "%.1f ₽", cpk),
                        "за километр"),
                tile(spend > 0 ? Math.round(spend) + " ₽" : "—", "топливо за месяц"),
        };
        // Four in a row on the head unit, two by two on a narrow screen.
        int perRow = Ui.isPortrait(this) ? 2 : 4;
        LinearLayout row = null;
        for (int i = 0; i < tiles.length; i++) {
            if (i % perRow == 0) {
                if (row != null) {
                    gap(10);
                }
                row = Ui.row(this);
                content.addView(row, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                row.addView(Ui.gap(this, Ui.dp(this, 10)));
            }
            row.addView(tiles[i], Ui.weightW(1f));
        }
        gap(16);

        LinearLayout chartCard = card();
        chartCard.addView(Ui.label(this, 20, palette.ink, true, "По неделям"));
        chartCard.addView(Ui.label(this, 14, palette.muted, false,
                "Столбики — километры, точки — расход л/100"));
        WeekChart chart = new WeekChart(this, log.weeks(8));
        chartCard.addView(chart, Ui.matchW(Ui.dp(this, 200)));
        content.addView(chartCard);
        gap(16);

        LinearLayout fuel = card();
        LinearLayout fuelHead = Ui.row(this);
        fuelHead.addView(Ui.label(this, 20, palette.ink, true, "Заправки"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tank = chip("Бак: " + log.tankLitres() + " л");
        tank.setOnClickListener(v -> editTank());
        fuelHead.addView(tank);
        fuel.addView(fuelHead, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        fuel.addView(Ui.label(this, 14, palette.muted, false,
                "Определяются сами по росту уровня топлива. Тап — указать литры и цену с чека."));
        List<TripLog.Refuel> refuels = log.refuels();
        if (refuels.isEmpty()) {
            fuel.addView(Ui.label(this, 17, palette.muted, false, "Пока не было"));
        }
        for (TripLog.Refuel r : refuels.subList(0, Math.min(20, refuels.size()))) {
            fuel.addView(refuelRow(r));
        }
        content.addView(fuel);
        gap(16);

        LinearLayout tripsCard = card();
        tripsCard.addView(Ui.label(this, 20, palette.ink, true, "Поездки"));
        List<TripLog.Trip> trips = log.trips();
        if (trips.isEmpty()) {
            tripsCard.addView(Ui.label(this, 17, palette.muted, false, "Пока не было"));
        }
        for (TripLog.Trip t : trips.subList(0, Math.min(30, trips.size()))) {
            tripsCard.addView(tripRow(t));
        }
        content.addView(tripsCard);
        gap(16);

        content.addView(healthCard());
    }

    private View refuelRow(final TripLog.Refuel r) {
        LinearLayout row = listRow();
        row.addView(Ui.label(this, 18, palette.ink, true, date(r.time, "d MMM")),
                fixed(110));
        String litres = (r.litresExact ? "" : "≈ ") + fmt(r.litres, 1) + " л";
        row.addView(Ui.label(this, 18, palette.ink, false,
                litres + "  ·  " + Math.round(r.fromPct) + " → " + Math.round(r.toPct) + " %"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.label(this, 18, r.price > 0 ? palette.accent : palette.muted, true,
                r.price > 0 ? Math.round(r.total()) + " ₽" : "цена?"));
        row.setOnClickListener(v -> editRefuel(r));
        return row;
    }

    private View tripRow(TripLog.Trip t) {
        LinearLayout row = listRow();
        row.addView(Ui.label(this, 17, palette.ink, true, date(t.start, "d MMM HH:mm")), fixed(150));
        long minutes = Math.max(0, (t.end - t.start) / 60_000L);
        row.addView(Ui.label(this, 17, palette.ink, false,
                fmt(t.km(), 1) + " км  ·  " + minutes + " мин"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.label(this, 17, palette.muted, false,
                Float.isNaN(t.l100) ? "" : fmt(t.l100, 1) + " л/100"));
        return row;
    }

    private View healthCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 20, palette.ink, true, "Состояние"));
        List<float[]> days = car.health.dailyPressures();
        if (days.isEmpty()) {
            card.addView(Ui.label(this, 16, palette.muted, false, "Давление шин: данных пока нет"));
        } else {
            float[] last = days.get(days.size() - 1);
            card.addView(Ui.label(this, 17, palette.ink, false, String.format(Locale.getDefault(),
                    "Давление на холодную (последнее): ПЛ %.1f · ПП %.1f · ЗЛ %.1f · ЗП %.1f бар",
                    last[1], last[2], last[3], last[4])));
            card.addView(Ui.label(this, 14, palette.muted, false,
                    "Записано дней: " + days.size() + ". Медленную утечку видно через 3+ дня."));
        }
        gapIn(card, 8);
        List<Float> volts = car.health.restingVolts();
        if (volts.isEmpty()) {
            card.addView(Ui.label(this, 16, palette.muted, false,
                    "АКБ: нет замеров перед запуском (ГУ включается уже при работающем моторе?)"));
        } else {
            StringBuilder s = new StringBuilder();
            for (Float v : volts.subList(Math.max(0, volts.size() - 8), volts.size())) {
                s.append(s.length() == 0 ? "" : "  ").append(fmt(v, 1));
            }
            card.addView(Ui.label(this, 17, palette.ink, false,
                    "АКБ перед запуском, В: " + s));
            String verdict = CarHealth.batteryVerdict(volts);
            card.addView(Ui.label(this, 14, verdict == null ? palette.muted : 0xffff9a4d, false,
                    verdict == null ? (volts.size() < 5 ? "Мало замеров для вывода" : "В норме")
                            : verdict));
        }
        return card;
    }

    private void editRefuel(final TripLog.Refuel r) {
        LinearLayout form = Ui.column(this);
        int pad = Ui.dp(this, 20);
        form.setPadding(pad, pad / 2, pad, 0);
        final EditText litres = field(fmt(r.litres, 1), "Литры");
        final EditText price = field(r.price > 0 ? fmt(r.price, 2)
                : (car.trips.lastPrice() > 0 ? fmt(car.trips.lastPrice(), 2) : ""), "Цена за литр, ₽");
        form.addView(Ui.label(this, 15, 0xff888888, false, "Литры"));
        form.addView(litres);
        form.addView(Ui.label(this, 15, 0xff888888, false, "Цена за литр, ₽"));
        form.addView(price);
        new AlertDialog.Builder(this)
                .setTitle("Заправка " + date(r.time, "d MMM HH:mm"))
                .setView(form)
                .setPositiveButton("Сохранить", (d, w) -> {
                    car.trips.updateRefuel(r, number(litres), number(price));
                    render();
                })
                .setNeutralButton("Удалить", (d, w) -> {
                    car.trips.deleteRefuel(r);
                    render();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void editTank() {
        final EditText litres = field(String.valueOf(car.trips.tankLitres()), "Литры");
        LinearLayout form = Ui.column(this);
        int pad = Ui.dp(this, 20);
        form.setPadding(pad, pad / 2, pad, 0);
        form.addView(litres);
        new AlertDialog.Builder(this)
                .setTitle("Объём бака, л")
                .setView(form)
                .setPositiveButton("Сохранить", (d, w) -> {
                    float v = number(litres);
                    if (v >= 20 && v <= 150) {
                        car.trips.setTankLitres(Math.round(v));
                    }
                    render();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private EditText field(String value, String hint) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setText(value);
        e.setHint(hint);
        e.setTextSize(22);
        e.setSelectAllOnFocus(true);
        return e;
    }

    private static float number(EditText e) {
        try {
            return Float.parseFloat(e.getText().toString().trim().replace(',', '.'));
        } catch (NumberFormatException empty) {
            return 0f;
        }
    }

    // ---- bits --------------------------------------------------------------

    private View tile(String value, String caption) {
        LinearLayout t = Ui.column(this);
        t.setBackground(Ui.round(palette.card, Ui.dp(this, 18), Ui.dp(this, 1), palette.line));
        int pad = Ui.dp(this, 14);
        t.setPadding(pad, pad, pad, pad);
        t.addView(Ui.label(this, 28, palette.ink, true, value), Ui.wrap());
        t.addView(Ui.label(this, 14, palette.muted, false, caption), Ui.wrap());
        return t;
    }

    private LinearLayout card() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(palette.card, Ui.dp(this, 22), Ui.dp(this, 1), palette.line));
        int pad = Ui.dp(this, 18);
        card.setPadding(pad, pad, pad, pad);
        card.setLayoutParams(Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private LinearLayout listRow() {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int ph = Ui.dp(this, 12);
        row.setPadding(ph, Ui.dp(this, 12), ph, Ui.dp(this, 12));
        row.setBackground(Ui.round(palette.soft, Ui.dp(this, 14)));
        LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 8);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout.LayoutParams fixed(int dp) {
        return new LinearLayout.LayoutParams(Ui.dp(this, dp), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView chip(String text) {
        TextView view = Ui.label(this, 18, palette.ink, true, text);
        int ph = Ui.dp(this, 16);
        view.setPadding(ph, Ui.dp(this, 9), ph, Ui.dp(this, 9));
        view.setBackground(Ui.round(palette.soft, Ui.dp(this, 999), Ui.dp(this, 1), palette.line));
        return view;
    }

    private void gap(int dp) {
        content.addView(Ui.gap(this, Ui.dp(this, dp)));
    }

    private void gapIn(LinearLayout parent, int dp) {
        parent.addView(Ui.gap(this, Ui.dp(this, dp)));
    }

    private static long monthStart() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.DAY_OF_MONTH, 1);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        return c.getTimeInMillis();
    }

    static String date(long time, String pattern) {
        return new SimpleDateFormat(pattern, new Locale("ru")).format(new Date(time));
    }

    static String fmt(float v, int digits) {
        if (Float.isNaN(v)) {
            return "—";
        }
        return String.format(Locale.getDefault(), "%." + digits + "f", v);
    }

    /** Eight weeks: km as bars, l/100 as dots on its own scale. */
    private final class WeekChart extends View {
        private final List<TripLog.Week> weeks;
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        WeekChart(Context context, List<TripLog.Week> weeks) {
            super(context);
            this.weeks = weeks;
            bar.setColor(palette.accent);
            dot.setColor(0xffff9a4d);
            text.setColor(palette.muted);
            text.setTextSize(Ui.dp(context, 13));
            text.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float label = Ui.dp(getContext(), 18);
            float top = Ui.dp(getContext(), 22);
            float plotH = h - label - top;
            float maxKm = 1f;
            float maxL = 1f;
            float minL = Float.MAX_VALUE;
            for (TripLog.Week wk : weeks) {
                maxKm = Math.max(maxKm, wk.km);
                if (!Float.isNaN(wk.l100())) {
                    maxL = Math.max(maxL, wk.l100());
                    minL = Math.min(minL, wk.l100());
                }
            }
            float slot = w / weeks.size();
            float bw = slot * 0.5f;
            for (int i = 0; i < weeks.size(); i++) {
                TripLog.Week wk = weeks.get(i);
                float cx = slot * i + slot / 2f;
                float bh = wk.km / maxKm * plotH;
                bar.setAlpha(i == weeks.size() - 1 ? 255 : 150);
                r.set(cx - bw / 2f, top + plotH - bh, cx + bw / 2f, top + plotH);
                c.drawRoundRect(r, Ui.dp(getContext(), 6), Ui.dp(getContext(), 6), bar);
                if (wk.km >= 1f) {
                    text.setColor(palette.ink);
                    c.drawText(String.valueOf(Math.round(wk.km)), cx, top + plotH - bh - 6, text);
                }
                float l = wk.l100();
                if (!Float.isNaN(l)) {
                    float span = Math.max(1f, maxL - minL);
                    float y = top + plotH * (0.15f + 0.6f * (1f - (l - minL) / span));
                    c.drawCircle(cx, y, Ui.dp(getContext(), 6), dot);
                    text.setColor(0xffff9a4d);
                    c.drawText(fmt(l, 1), cx, y - Ui.dp(getContext(), 10), text);
                }
                text.setColor(palette.muted);
                c.drawText(date(wk.start, "d.MM"), cx, h - 4, text);
            }
        }
    }
}
