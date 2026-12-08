package com.haval.launcher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Monthly/yearly statistics plus the trip and car-health views in one screen
 * with three segments: «Статистика», «Поездки», «Состояние».
 *
 * <p>Uses the same dark palette, cards, tiles and type scale as the home screen
 * and {@link LogActivity}. The current year is always live; finished years are
 * read from the immutable archives written by {@link TripArchive}. Nothing is
 * deleted on 1 January — the year selector simply changes the filter.
 */
public final class StatsActivity extends Activity implements TripLog.Listener {

    static final String EXTRA_TAB = "tab";
    /** adb debug: --ez demo true shows deterministic records without touching storage. */
    static final String EXTRA_DEMO = "demo";
    private static final int TAB_STATS = 0;
    private static final int TAB_TRIPS = 1;
    private static final int TAB_HEALTH = 2;

    private static final String STATE_TAB = "tab";
    private static final String STATE_YEAR = "year";

    private static final String[] MONTHS = {
            "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
            "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь"
    };

    private Car car;
    private ThemeStore.Palette palette;
    private ScrollView scroll;
    private LinearLayout content;

    private int tab = TAB_STATS;
    private int selectedYear = TripArchive.currentYear();
    private boolean demo;
    private int restoreScrollY;
    private boolean resetScroll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        car = Car.get(this);
        palette = new ThemeStore(this).resolve(car.car.state());
        tab = getIntent().getIntExtra(EXTRA_TAB, TAB_STATS);
        demo = getIntent().getBooleanExtra(EXTRA_DEMO, false);
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt(STATE_TAB, tab);
            selectedYear = savedInstanceState.getInt(STATE_YEAR, selectedYear);
        }
        TripArchive.ensureArchives(this, car.trips.trips(), car.trips.refuels());

        scroll = new ScrollView(this);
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
        resetScroll = true;
        render();
    }

    @Override
    protected void onStop() {
        super.onStop();
        car.trips.removeListener(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_TAB, tab);
        outState.putInt(STATE_YEAR, selectedYear);
    }

    @Override
    public void onTripLogChanged() {
        runOnUiThread(this::render);
    }

    private void render() {
        if (resetScroll) {
            restoreScrollY = 0;
            resetScroll = false;
        } else {
            restoreScrollY = scroll.getScrollY();
        }
        content.removeAllViews();
        buildHeader();
        buildTabs();
        TripArchive.Data data = demo
                ? StatsDemo.data(selectedYear)
                : TripArchive.load(this, selectedYear,
                        car.trips.trips(), car.trips.refuels());
        if (tab == TAB_STATS) {
            buildStats(data);
        } else if (tab == TAB_TRIPS) {
            buildTrips(data);
        } else {
            buildHealth(data);
        }
        final int target = restoreScrollY;
        scroll.post(() -> scroll.scrollTo(0, target));
    }

    // ---- header / segments -------------------------------------------------

    private void buildHeader() {
        LinearLayout header = Ui.row(this);
        TextView back = chip("‹ Назад", false);
        back.setOnClickListener(v -> finish());
        header.addView(back);
        header.addView(Ui.gap(this, Ui.dp(this, 14)));
        header.addView(Ui.label(this, 30, palette.ink, true, "Статистика"));
        content.addView(header, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        if (demo) {
            TextView note = Ui.label(this, 13, 0xffff9a4d, true,
                    "Демо-данные для проверки · в файлы ничего не записано");
            content.addView(note);
        }
        gap(12);
    }

    private void buildTabs() {
        LinearLayout row = Ui.row(this);
        addTab(row, "Статистика", TAB_STATS, 1f);
        addTab(row, "Поездки", TAB_TRIPS, 1f);
        addTab(row, "Состояние", TAB_HEALTH, 1f);
        content.addView(row, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        gap(14);
    }

    private void addTab(LinearLayout row, String label, final int which, float weight) {
        boolean on = tab == which;
        TextView view = Ui.label(this, 17, on ? palette.accent : palette.muted, true, label);
        view.setGravity(Gravity.CENTER);
        int ph = Ui.dp(this, 10);
        view.setPadding(ph, Ui.dp(this, 11), ph, Ui.dp(this, 11));
        view.setBackground(on
                ? Ui.round(tint(palette.accent, 42), Ui.dp(this, 999),
                        Ui.dp(this, 1), palette.accent)
                : Ui.round(palette.soft, Ui.dp(this, 999)));
        view.setOnClickListener(v -> {
            tab = which;
            resetScroll = true;
            render();
        });
        LinearLayout.LayoutParams lp = Ui.weightW(weight);
        if (row.getChildCount() > 0) {
            lp.leftMargin = Ui.dp(this, 6);
        }
        row.addView(view, lp);
    }

    // ---- statistics --------------------------------------------------------

    private void buildStats(TripArchive.Data data) {
        buildYearSelector();
        TripArchive.Year year = data.year;
        if (year.archived) {
            archiveNote(year);
        }

        int perRow = Ui.isPortrait(this) ? 2 : 3;
        String[][] tiles = {
                {num(year.km, 0), "км за год"},
                {String.valueOf(year.trips), year.trips == 1 ? "поездка" : "поездок"},
                {duration(year.minutes), "в пути"},
                {num(year.l100(), 1), "л/100 в среднем"},
                {year.refuelLitres > 0 ? num(year.refuelLitres, 1) : "—", "литров заправлено"},
                {year.costKnown ? money(year.cost) : "—", "стоимость топлива"},
        };
        LinearLayout tileRow = null;
        for (int i = 0; i < tiles.length; i++) {
            if (i % perRow == 0) {
                if (tileRow != null) {
                    gap(10);
                }
                tileRow = Ui.row(this);
                content.addView(tileRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                tileRow.addView(Ui.gap(this, Ui.dp(this, 10)));
            }
            tileRow.addView(tile(tiles[i][0], tiles[i][1]), Ui.weightW(1f));
        }
        gap(16);

        LinearLayout months = card();
        LinearLayout titleRow = Ui.row(this);
        titleRow.addView(Ui.label(this, 20, palette.ink, true, "По месяцам"),
                Ui.weightW(1f));
        TextView archive = Ui.label(this, 13, palette.muted, false,
                year.archived ? "архив · только чтение" : "текущий год");
        titleRow.addView(archive);
        months.addView(titleRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        months.addView(Ui.label(this, 13, palette.muted, false,
                "Пробег, поездки, время, средний расход, литры и стоимость заправок."));
        gapIn(months, 8);

        int currentMonth = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH);
        boolean any = false;
        for (int m = 0; m < 12; m++) {
            TripArchive.Month month = year.months[m];
            boolean current = !year.archived && m == currentMonth;
            if (month.empty() && !current) {
                continue;
            }
            months.addView(monthRow(month, current));
            any = true;
        }
        if (!any) {
            months.addView(Ui.label(this, 16, palette.muted, false,
                    "За этот год записей пока нет."));
        }
        content.addView(months);
        gap(16);

        LinearLayout totals = card();
        totals.addView(Ui.label(this, 20, palette.ink, true, "Итоги за " + year.year));
        gapIn(totals, 8);
        totalLine(totals, "Пробег", num(year.km, 0) + " км · "
                + year.trips + " " + tripWord(year.trips));
        totalLine(totals, "Время в пути", duration(year.minutes)
                + (Float.isNaN(year.avgSpeed()) ? "" : " · " + num(year.avgSpeed(), 0) + " км/ч"));
        totalLine(totals, "Расход", (Float.isNaN(year.l100()) ? "—" : num(year.l100(), 1) + " л/100")
                + " · " + (year.refuelLitres > 0 ? num(year.refuelLitres, 1) + " л заправлено" : "заправки не учтены"));
        totalLine(totals, "Стоимость", year.costKnown ? money(year.cost) : "цены не введены");
        gapIn(totals, 10);
        totals.addView(Ui.label(this, 13, palette.muted, false,
                "1 января прошлый год уходит в архив, текущий начинается с нуля. "
                        + "Архив не удаляется и открыт только для чтения."));
        content.addView(totals);
    }

    private void archiveNote(TripArchive.Year year) {
        LinearLayout note = Ui.row(this);
        note.setBackground(Ui.round(tint(palette.accent, 30), Ui.dp(this, 16),
                Ui.dp(this, 1), palette.accent));
        int pad = Ui.dp(this, 14);
        note.setPadding(pad, pad, pad, pad);
        note.addView(Ui.label(this, 15, palette.ink, false,
                "Архив " + year.year + " · только чтение. Данные сохранены как есть; "
                        + "текущий год ведётся отдельно и не перезаписывает архив."));
        content.addView(note, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        gap(12);
    }

    private View monthRow(TripArchive.Month month, boolean current) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(this, 14);
        row.setPadding(pad, Ui.dp(this, 11), pad, Ui.dp(this, 11));
        row.setBackground(current
                ? Ui.round(tint(palette.accent, 34), Ui.dp(this, 16),
                        Ui.dp(this, 1), palette.accent)
                : Ui.round(palette.soft, Ui.dp(this, 16)));
        LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 8);
        row.setLayoutParams(lp);

        LinearLayout left = Ui.column(this);
        left.addView(Ui.label(this, 18, palette.ink, true, MONTHS[month.month]));
        left.addView(Ui.label(this, 13, palette.muted, false,
                month.trips + " " + tripWord(month.trips) + " · " + duration(month.minutes)));
        String consumption = Float.isNaN(month.l100()) ? "расход —" : num(month.l100(), 1) + " л/100";
        String fuel = month.refuelLitres > 0 ? num(month.refuelLitres, 1) + " л" : "без заправок";
        left.addView(Ui.label(this, 13, palette.muted, false, consumption + " · " + fuel));
        row.addView(left, Ui.weightW(1f));

        LinearLayout right = Ui.column(this);
        right.setGravity(Gravity.END);
        right.addView(Ui.label(this, 22, palette.ink, true, num(month.km, 0) + " км"));
        right.addView(Ui.label(this, 14, month.costKnown ? palette.accent : palette.muted, true,
                month.costKnown ? money(month.cost) : "—"));
        row.addView(right);
        return row;
    }

    private void totalLine(LinearLayout card, String label, String value) {
        LinearLayout row = Ui.row(this);
        row.addView(Ui.label(this, 15, palette.muted, false, label), Ui.weightW(1f));
        row.addView(Ui.label(this, 16, palette.ink, true, value));
        card.addView(row, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        gapIn(card, 5);
    }

    // ---- trips -------------------------------------------------------------

    private void buildTrips(TripArchive.Data data) {
        buildYearSelector();
        List<TripLog.Trip> trips = new ArrayList<TripLog.Trip>(data.trips);
        Collections.sort(trips, new Comparator<TripLog.Trip>() {
            @Override
            public int compare(TripLog.Trip a, TripLog.Trip b) {
                return Long.compare(b.start, a.start);
            }
        });

        LinearLayout summary = card();
        summary.addView(Ui.label(this, 20, palette.ink, true,
                "Поездки · " + data.year.year + (data.year.archived ? " · архив" : "")));
        summary.addView(Ui.label(this, 14, palette.muted, false,
                trips.size() + " " + tripWord(trips.size()) + " · "
                        + num(data.year.km, 0) + " км · " + duration(data.year.minutes)));
        if (data.year.archived) {
            summary.addView(Ui.label(this, 13, palette.muted, false,
                    "Архивная запись, только чтение."));
        }
        content.addView(summary);
        gap(14);

        if (trips.isEmpty()) {
            content.addView(Ui.label(this, 17, palette.muted, false, "За этот год поездок нет."));
            return;
        }

        LinearLayout list = card();
        int lastMonth = -1;
        int limit = Math.min(trips.size(), 150);
        for (int i = 0; i < limit; i++) {
            TripLog.Trip trip = trips.get(i);
            int month = monthOf(trip.start);
            if (month != lastMonth) {
                if (lastMonth != -1) {
                    gapIn(list, 8);
                }
                list.addView(Ui.label(this, 13, palette.accent, true, MONTHS[month]));
                lastMonth = month;
            }
            list.addView(tripRow(trip));
        }
        if (trips.size() > limit) {
            list.addView(Ui.label(this, 13, palette.muted, false,
                    "Показаны последние " + limit + " из " + trips.size()
                            + ". Полный журнал — на карточке «Поездка»."));
        }
        content.addView(list);
    }

    private View tripRow(TripLog.Trip trip) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int ph = Ui.dp(this, 12);
        row.setPadding(ph, Ui.dp(this, 10), ph, Ui.dp(this, 10));
        row.setBackground(Ui.round(palette.soft, Ui.dp(this, 13)));
        LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 6);
        row.setLayoutParams(lp);
        row.addView(Ui.label(this, 15, palette.ink, true,
                date(trip.start, "d MMM HH:mm")), fixed(126));
        row.addView(Ui.label(this, 15, palette.ink, false,
                num(trip.km(), 1) + " км · " + duration((trip.end - trip.start) / 60_000L)),
                Ui.weightW(1f));
        row.addView(Ui.label(this, 14, palette.muted, false,
                Float.isNaN(trip.l100) ? "" : num(trip.l100, 1) + " л/100"));
        return row;
    }

    // ---- car health --------------------------------------------------------

    private void buildHealth(TripArchive.Data data) {
        if (demo) {
            buildDemoHealth(data);
            return;
        }
        CarHealth health = car.health;
        LinearLayout tyre = card();
        tyre.addView(Ui.label(this, 20, palette.ink, true, "Давление шин"));
        List<float[]> days = health.dailyPressures();
        if (days.isEmpty()) {
            tyre.addView(Ui.label(this, 16, palette.muted, false,
                    "Данных пока нет: нужен один полный замер давления на холодную."));
        } else {
            float[] last = days.get(days.size() - 1);
            tyre.addView(Ui.label(this, 18, palette.ink, false, String.format(Locale.getDefault(),
                    "ПЛ %.1f · ПП %.1f · ЗЛ %.1f · ЗП %.1f бар",
                    last[1], last[2], last[3], last[4])));
            boolean bad = false;
            for (int w = 1; w <= 4; w++) {
                bad |= CarState.tyrePressureBad(last[w]);
            }
            tyre.addView(Ui.label(this, 14, bad ? 0xffff9a4d : palette.muted, false,
                    (bad ? "Проверьте давление. " : "В норме. ")
                            + "Записано дней: " + days.size() + "."));
        }
        content.addView(tyre);
        gap(14);

        LinearLayout battery = card();
        battery.addView(Ui.label(this, 20, palette.ink, true, "АКБ"));
        List<Float> volts = health.restingVolts();
        if (volts.isEmpty()) {
            battery.addView(Ui.label(this, 16, palette.muted, false,
                    "Нет замеров перед запуском: ГУ включается уже при работающем моторе."));
        } else {
            StringBuilder values = new StringBuilder();
            for (Float volt : volts.subList(Math.max(0, volts.size() - 8), volts.size())) {
                values.append(values.length() == 0 ? "" : "  ").append(num(volt, 1));
            }
            battery.addView(Ui.label(this, 18, palette.ink, false,
                    "Перед запуском, В: " + values));
            String verdict = CarHealth.batteryVerdict(volts);
            battery.addView(Ui.label(this, 14, verdict == null ? palette.muted : 0xffff9a4d, false,
                    verdict == null ? (volts.size() < 5 ? "Мало замеров для вывода" : "В норме")
                            : verdict));
        }
        content.addView(battery);
        gap(14);

        LinearLayout service = card();
        service.addView(Ui.label(this, 20, palette.ink, true, "ТО и сезон"));
        int at = health.serviceAtKm();
        int interval = health.serviceIntervalKm();
        if (at <= 0) {
            service.addView(Ui.label(this, 16, palette.muted, false,
                    "Следующее ТО не задано. Укажите его в Настройках."));
        } else {
            float odo = car.car.state().odometerKm;
            String left = Float.isNaN(odo) || odo <= 0
                    ? "—" : Math.round(at - odo) + " км";
            service.addView(Ui.label(this, 17, palette.ink, false,
                    "Следующее ТО: " + at + " км · осталось " + left));
            service.addView(Ui.label(this, 14, palette.muted, false,
                    "Интервал: " + interval + " км."));
        }
        String tyres = health.tyres();
        service.addView(Ui.label(this, 17, palette.ink, false,
                "Резина: " + (CarHealth.TYRES_WINTER.equals(tyres) ? "зимняя"
                        : CarHealth.TYRES_SUMMER.equals(tyres) ? "летняя" : "не указана")));
        content.addView(service);
        gap(14);

        LinearLayout note = card();
        note.addView(Ui.label(this, 20, palette.ink, true, "Поездки и статистика"));
        note.addView(Ui.label(this, 14, palette.muted, false,
                "Поездки и заправки за " + data.year.year + " — на вкладке «Поездки»; "
                        + "месячные итоги — на вкладке «Статистика»."));
        content.addView(note);
    }

    private void buildDemoHealth(TripArchive.Data data) {
        LinearLayout tyre = card();
        tyre.addView(Ui.label(this, 20, palette.ink, true, "Давление шин"));
        tyre.addView(Ui.label(this, 18, palette.ink, false,
                "ПЛ 2.3 · ПП 2.3 · ЗЛ 2.2 · ЗП 2.4 бар"));
        tyre.addView(Ui.label(this, 14, palette.muted, false,
                "В норме. Записано дней: 18."));
        content.addView(tyre);
        gap(14);

        LinearLayout battery = card();
        battery.addView(Ui.label(this, 20, palette.ink, true, "АКБ"));
        battery.addView(Ui.label(this, 18, palette.ink, false,
                "Перед запуском, В: 12.4  12.5  12.3  12.6  12.4  12.5"));
        battery.addView(Ui.label(this, 14, palette.muted, false, "В норме"));
        content.addView(battery);
        gap(14);

        LinearLayout service = card();
        service.addView(Ui.label(this, 20, palette.ink, true, "ТО и сезон"));
        service.addView(Ui.label(this, 17, palette.ink, false,
                "Следующее ТО: 60 000 км · осталось 12 000 км"));
        service.addView(Ui.label(this, 14, palette.muted, false, "Интервал: 15 000 км."));
        service.addView(Ui.label(this, 17, palette.ink, false, "Резина: зимняя"));
        content.addView(service);
        gap(14);

        LinearLayout note = card();
        note.addView(Ui.label(this, 20, palette.ink, true, "Поездки и статистика"));
        note.addView(Ui.label(this, 14, palette.muted, false,
                "Поездки и заправки за " + data.year.year + " — на вкладке «Поездки»; "
                        + "месячные итоги — на вкладке «Статистика»."));
        content.addView(note);
    }

    // ---- year selector -----------------------------------------------------

    private void buildYearSelector() {
        List<Integer> years = demo
                ? new ArrayList<Integer>(StatsDemo.years())
                : TripArchive.years(this, car.trips.trips(), car.trips.refuels());
        if (!years.contains(selectedYear)) {
            years.add(0, selectedYear);
        }
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.row(this);
        int current = TripArchive.currentYear();
        for (final int year : years) {
            String label = String.valueOf(year);
            if (year < current) {
                label += " · архив";
            }
            TextView view = chip(label, year == selectedYear);
            view.setOnClickListener(v -> {
                selectedYear = year;
                resetScroll = true;
                render();
            });
            LinearLayout.LayoutParams lp = Ui.wrap();
            if (row.getChildCount() > 0) {
                lp.leftMargin = Ui.dp(this, 6);
            }
            row.addView(view, lp);
        }
        scroller.addView(row);
        content.addView(scroller, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        gap(12);
    }

    // ---- shared bits -------------------------------------------------------

    private LinearLayout card() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(palette.card, Ui.dp(this, 20),
                Ui.dp(this, 1), palette.line));
        int pad = Ui.dp(this, 16);
        card.setPadding(pad, pad, pad, pad);
        card.setLayoutParams(Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View tile(String value, String caption) {
        LinearLayout tile = Ui.column(this);
        tile.setBackground(Ui.round(palette.card, Ui.dp(this, 16),
                Ui.dp(this, 1), palette.line));
        int pad = Ui.dp(this, 12);
        tile.setPadding(pad, pad, pad, pad);
        tile.addView(Ui.label(this, 26, palette.ink, true, value), Ui.wrap());
        tile.addView(Ui.label(this, 12, palette.muted, false, caption), Ui.wrap());
        return tile;
    }

    private TextView chip(String text, boolean selected) {
        TextView view = Ui.label(this, 16, selected ? palette.accent : palette.ink, true, text);
        int ph = Ui.dp(this, 14);
        view.setPadding(ph, Ui.dp(this, 9), ph, Ui.dp(this, 9));
        view.setBackground(selected
                ? Ui.round(tint(palette.accent, 45), Ui.dp(this, 999),
                        Ui.dp(this, 1), palette.accent)
                : Ui.round(palette.soft, Ui.dp(this, 999), Ui.dp(this, 1), palette.line));
        return view;
    }

    private void gap(int dp) {
        content.addView(Ui.gap(this, Ui.dp(this, dp)));
    }

    private void gapIn(LinearLayout parent, int dp) {
        parent.addView(Ui.gap(this, Ui.dp(this, dp)));
    }

    private LinearLayout.LayoutParams fixed(int dp) {
        return new LinearLayout.LayoutParams(Ui.dp(this, dp),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static int tint(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static int monthOf(long time) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(time);
        return c.get(java.util.Calendar.MONTH);
    }

    private static String date(long time, String pattern) {
        return new SimpleDateFormat(pattern, new Locale("ru")).format(new Date(time));
    }

    private static String num(float value, int digits) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return "—";
        }
        // The rest of the launcher is Russian; force the same decimal comma
        // and thousands separator even when the head unit's locale is English.
        return String.format(new Locale("ru", "RU"), "%,." + digits + "f", value);
    }

    private static String money(float value) {
        if (value <= 0f) {
            return "—";
        }
        return String.format(new Locale("ru", "RU"), "%,.0f ₽", value);
    }

    private static String duration(long minutes) {
        if (minutes < 60) {
            return Math.max(0, minutes) + " мин";
        }
        long h = minutes / 60;
        long m = minutes % 60;
        return m == 0 ? h + " ч" : h + " ч " + m + " мин";
    }

    private static String tripWord(int count) {
        int mod10 = count % 10;
        int mod100 = count % 100;
        if (mod10 == 1 && mod100 != 11) {
            return "поездка";
        }
        if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
            return "поездки";
        }
        return "поездок";
    }
}
