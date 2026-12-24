package com.haval.launcher;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * Full-screen weather detail, opened from the home weather card: current
 * conditions, the hourly forecast and the week ahead. Uses the same
 * {@link WeatherService} (and its cache) as the home screen.
 */
public final class WeatherActivity extends Activity implements WeatherService.Listener {

    private ThemeStore.Palette palette;
    private WeatherService weather;

    private TextView placeView;
    private TextView glyphView;
    private TextView tempView;
    private TextView descView;
    private LinearLayout hoursRow;
    private LinearLayout daysColumn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        palette = new ThemeStore(this).resolve(null);
        weather = new WeatherService(this);
        setContentView(build());
    }

    private View build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(new Wallpaper(palette));
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        LinearLayout header = Ui.row(this);
        TextView back = Ui.label(this, 15, palette.ink, true, "‹ Назад");
        int ph = Ui.dp(this, 16);
        back.setPadding(ph, Ui.dp(this, 8), ph, Ui.dp(this, 8));
        back.setBackground(Ui.round(palette.soft, Ui.dp(this, 999)));
        back.setOnClickListener(v -> finish());
        header.addView(back);
        header.addView(Ui.gap(this, Ui.dp(this, 14)));
        header.addView(Ui.label(this, 28, palette.ink, true, "Погода"));
        root.addView(header);
        root.addView(Ui.gap(this, Ui.dp(this, 16)));

        // Current conditions card.
        LinearLayout now = card();
        placeView = Ui.text(this, 14, palette.muted, false);
        placeView.setText("Open-Meteo");
        now.addView(placeView);
        LinearLayout big = Ui.row(this);
        big.setGravity(Gravity.CENTER_VERTICAL);
        glyphView = Ui.text(this, 56, palette.accent, false);
        glyphView.setText("—");
        big.addView(glyphView);
        big.addView(Ui.gap(this, Ui.dp(this, 16)));
        tempView = Ui.text(this, 72, palette.ink, true);
        tempView.setText("—");
        big.addView(tempView);
        LinearLayout.LayoutParams bigP = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        bigP.topMargin = Ui.dp(this, 6);
        now.addView(big, bigP);
        descView = Ui.text(this, 16, palette.muted, false);
        now.addView(descView);
        root.addView(now);
        root.addView(Ui.gap(this, Ui.dp(this, 14)));

        // Hourly card.
        LinearLayout hourly = card();
        hourly.addView(Ui.label(this, 20, palette.ink, true, "По часам"));
        hourly.addView(Ui.gap(this, Ui.dp(this, 10)));
        HorizontalScrollView hScroll = new HorizontalScrollView(this);
        hScroll.setHorizontalScrollBarEnabled(false);
        hoursRow = Ui.row(this);
        hScroll.addView(hoursRow);
        hourly.addView(hScroll);
        root.addView(hourly);
        root.addView(Ui.gap(this, Ui.dp(this, 14)));

        // Weekly card.
        LinearLayout weekly = card();
        weekly.addView(Ui.label(this, 20, palette.ink, true, "На неделю"));
        weekly.addView(Ui.gap(this, Ui.dp(this, 10)));
        daysColumn = Ui.column(this);
        weekly.addView(daysColumn);
        root.addView(weekly);
        return scroll;
    }

    @Override
    protected void onStart() {
        super.onStart();
        weather.start(this);
    }

    @Override
    protected void onStop() {
        weather.stop();
        super.onStop();
    }

    @Override
    public void onWeather(final WeatherService.WeatherData data) {
        runOnUiThread(() -> render(data));
    }

    private void render(WeatherService.WeatherData data) {
        if (data.place != null && !data.place.isEmpty()) {
            placeView.setText(data.place + " · Open-Meteo");
        }
        glyphView.setText(data.currentGlyph());
        tempView.setText(fmt(data.temp, 0) + "°");
        String top = WeatherService.describe(data.code);
        if (!Float.isNaN(data.wind)) {
            top += " · ветер " + fmt(data.wind, 0) + " км/ч";
        }
        descView.setText(top + " · ощущается " + fmt(data.apparent, 0) + "°");

        hoursRow.removeAllViews();
        for (WeatherService.Hour hour : data.hours) {
            LinearLayout col = Ui.column(this);
            col.setGravity(Gravity.CENTER);
            col.setBackground(Ui.round(palette.soft, Ui.dp(this, 14)));
            int p = Ui.dp(this, 6);
            col.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 12));
            TextView hourLabel = Ui.label(this, 13, palette.muted, false, hour.label);
            hourLabel.setSingleLine(true);
            hourLabel.setGravity(Gravity.CENTER);
            col.addView(hourLabel);
            col.addView(Ui.gap(this, Ui.dp(this, 6)));
            TextView hourTemp = Ui.label(this, 18, palette.ink, true, fmt(hour.temp, 0) + "°");
            hourTemp.setSingleLine(true);
            hourTemp.setGravity(Gravity.CENTER);
            col.addView(hourTemp);
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(Ui.dp(this, 72),
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 8);
            hoursRow.addView(col, lp);
        }

        daysColumn.removeAllViews();
        for (WeatherService.Day day : data.days) {
            LinearLayout rowView = Ui.row(this);
            rowView.setGravity(Gravity.CENTER_VERTICAL);
            rowView.setBackground(Ui.round(palette.soft, Ui.dp(this, 14)));
            int p = Ui.dp(this, 14);
            rowView.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 12));
            rowView.addView(Ui.label(this, 16, palette.ink, true, day.label),
                    new LinearLayout.LayoutParams(Ui.dp(this, 110),
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            rowView.addView(Ui.label(this, 20, palette.ink, false,
                    WeatherService.glyph(day.code, day == data.days.get(0) && data.isNight())),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rowView.addView(Ui.label(this, 17, palette.ink, true, fmt(day.max, 0) + "°"));
            rowView.addView(Ui.gap(this, Ui.dp(this, 10)));
            rowView.addView(Ui.label(this, 17, palette.muted, false, fmt(day.min, 0) + "°"));
            LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 8);
            daysColumn.addView(rowView, lp);
        }
    }

    private LinearLayout card() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.surface(this, palette, 22));
        int pad = Ui.dp(this, 20);
        card.setPadding(pad, Ui.dp(this, 18), pad, Ui.dp(this, 18));
        card.setLayoutParams(Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private static String fmt(float value, int digits) {
        if (Float.isNaN(value)) {
            return "—";
        }
        if (digits == 0) {
            return String.valueOf(Math.round(value));
        }
        return String.format(Locale.US, "%." + digits + "f", value).replace('.', ',');
    }
}
