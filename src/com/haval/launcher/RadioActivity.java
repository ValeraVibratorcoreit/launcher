package com.haval.launcher;

import android.app.Activity;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Full-screen station list for the current band: everything the tuner's scan
 * found plus the saved presets, each with its RDS name when the station sends
 * one. Tap a row to tune; tap its star to save it into the next free preset
 * slot (or remove it). Big rows, readable from the driver's seat.
 */
public final class RadioActivity extends Activity implements RadioController.Listener {

    private Car car;
    private ThemeStore.Palette palette;
    private LinearLayout list;
    private TextView titleView, bandView;
    private RadioScaleView scale;
    private String sig = "";
    private boolean history;
    private TextView historyChip;
    private RadioController.RadioInfo lastInfo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        car = Car.get(this);
        palette = new ThemeStore(this).resolve(car.car.state());

        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(palette.bg);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout header = Ui.row(this);
        TextView back = chip("‹ Назад");
        back.setOnClickListener(v -> finish());
        header.addView(back);
        header.addView(Ui.gap(this, Ui.dp(this, 16)));
        titleView = Ui.label(this, 30, palette.ink, true, "Радио");
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        historyChip = chip("История");
        historyChip.setOnClickListener(v -> {
            history = !history;
            historyChip.setTextColor(history ? palette.accent : palette.ink);
            sig = "";
            if (lastInfo != null) {
                render(lastInfo);
            }
        });
        header.addView(historyChip);
        header.addView(Ui.gap(this, Ui.dp(this, 10)));
        bandView = chip("FM → AM");
        bandView.setOnClickListener(v -> car.radio.toggleBand());
        header.addView(bandView);
        root.addView(header);

        scale = new RadioScaleView(this);
        scale.setColors(palette.accent, palette.muted, palette.line);
        LinearLayout.LayoutParams sp = Ui.matchW(Ui.dp(this, 56));
        sp.topMargin = Ui.dp(this, 10);
        sp.bottomMargin = Ui.dp(this, 10);
        root.addView(scale, sp);

        ScrollView scroll = new ScrollView(this);
        list = Ui.column(this);
        scroll.addView(list);
        root.addView(scroll, Ui.weightV(1f));
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        car.radio.addListener(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        car.radio.removeListener(this);
    }

    @Override
    public void onRadio(RadioController.RadioInfo info) {
        runOnUiThread(() -> render(info));
    }

    private void render(RadioController.RadioInfo info) {
        lastInfo = info;
        String name = info.nameOf(info.freqKhz);
        titleView.setText((name.isEmpty() ? "Радио" : name) + "  ·  " + info.waveLabel());
        bandView.setText(info.band == RadioController.BAND_AM ? "AM → FM" : "FM → AM");
        scale.setStation(info.band, info.freqKhz, info.presets());

        if (history) {
            renderHistory();
            return;
        }
        // Union of scan results and presets, by frequency.
        Map<Integer, RadioController.Preset> rows = new LinkedHashMap<Integer, RadioController.Preset>();
        for (RadioController.Preset p : info.stations()) {
            rows.put(p.freqKhz, p);
        }
        for (RadioController.Preset p : info.presets()) {
            if (!rows.containsKey(p.freqKhz)) {
                rows.put(p.freqKhz, p);
            }
        }
        List<Integer> freqs = new ArrayList<Integer>(rows.keySet());
        java.util.Collections.sort(freqs);

        StringBuilder s = new StringBuilder().append(info.band).append(info.freqKhz);
        for (int f : freqs) {
            s.append(',').append(f).append(info.nameOf(f))
                    .append(car.radio.presetFor(f) != null ? '*' : '-');
        }
        if (s.toString().equals(sig)) {
            return;
        }
        sig = s.toString();
        list.removeAllViews();
        if (freqs.isEmpty()) {
            list.addView(Ui.label(this, 20, palette.muted, false,
                    "Список станций пуст. Запустите поиск станций в штатном радио — "
                            + "найденные станции появятся здесь."));
            return;
        }
        for (int f : freqs) {
            list.addView(row(info, f));
        }
    }

    /** What was on air: RDS RadioText per station, newest first. */
    private void renderHistory() {
        List<SongLog.Entry> entries = car.songs.entries();
        String s = "h" + entries.size() + (entries.isEmpty() ? "" : entries.get(0).time);
        if (s.equals(sig)) {
            return;
        }
        sig = s;
        list.removeAllViews();
        if (entries.isEmpty()) {
            list.addView(Ui.label(this, 20, palette.muted, false,
                    "Пока пусто. Здесь появится то, что станции передают в RDS-тексте "
                            + "(обычно «Исполнитель — Песня»)."));
            return;
        }
        java.text.SimpleDateFormat day = new java.text.SimpleDateFormat("d MMM", new java.util.Locale("ru"));
        java.text.SimpleDateFormat time = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US);
        String lastDay = "";
        for (SongLog.Entry e : entries) {
            String d = day.format(new java.util.Date(e.time));
            if (!d.equals(lastDay)) {
                lastDay = d;
                TextView h = Ui.label(this, 16, palette.muted, true, d);
                h.setPadding(Ui.dp(this, 6), Ui.dp(this, 10), 0, Ui.dp(this, 4));
                list.addView(h);
            }
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int ph = Ui.dp(this, 16);
            row.setPadding(ph, Ui.dp(this, 12), ph, Ui.dp(this, 12));
            row.setBackground(Ui.round(palette.card, Ui.dp(this, 16), Ui.dp(this, 1), palette.line));
            TextView t = Ui.label(this, 20, palette.muted, true, time.format(new java.util.Date(e.time)));
            t.setMinWidth(Ui.dp(this, 80));
            row.addView(t);
            LinearLayout texts = Ui.column(this);
            TextView song = Ui.label(this, 22, palette.ink, true, e.text);
            song.setMaxLines(2);
            song.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(song);
            String station = (e.station.isEmpty() ? "" : e.station + " · ")
                    + RadioController.formatFreq(e.band, e.freq)
                    + (e.band == RadioController.BAND_AM ? " кГц" : " МГц");
            texts.addView(Ui.label(this, 16, palette.muted, false, station));
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final int freq = e.freq;
            final int band = e.band;
            row.setOnClickListener(v -> {
                if (lastInfo != null && lastInfo.band == band) {
                    car.radio.tune(freq);
                }
            });
            LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 8);
            list.addView(row, lp);
        }
    }

    private View row(final RadioController.RadioInfo info, final int freq) {
        boolean current = freq == info.freqKhz;
        final RadioController.Preset preset = car.radio.presetFor(freq);
        LinearLayout row = Ui.row(this);
        int ph = Ui.dp(this, 18);
        row.setPadding(ph, Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        row.setBackground(Ui.round(current ? tint(palette.accent) : palette.card,
                Ui.dp(this, 18), Ui.dp(this, 1), current ? palette.accent : palette.line));

        TextView f = Ui.label(this, 34, current ? palette.accent : palette.ink, true,
                RadioController.formatFreq(info.band, freq));
        f.setMinWidth(Ui.dp(this, 130));
        row.addView(f);
        String name = info.nameOf(freq);
        TextView n = Ui.label(this, 24, name.isEmpty() ? palette.muted : palette.ink, false,
                name.isEmpty() ? (info.band == RadioController.BAND_AM ? "кГц" : "МГц") : name);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(n, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView star = Ui.label(this, 30, preset != null ? palette.accent : palette.muted, true,
                preset != null ? "★" : "☆");
        star.setGravity(Gravity.CENTER);
        star.setOnClickListener(v -> {
            if (preset != null) {
                car.radio.removePreset(preset);
                Toast.makeText(this, "Убрано из избранного", Toast.LENGTH_SHORT).show();
            } else {
                int slot = car.radio.nextFreeSlot();
                car.radio.saveFreqTo(slot, freq);
                Toast.makeText(this, "Сохранено в слот " + slot, Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(star, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 64)));
        row.setOnClickListener(v -> car.radio.tune(freq));

        LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 8);
        row.setLayoutParams(lp);
        return row;
    }

    private TextView chip(String text) {
        TextView view = Ui.label(this, 20, palette.ink, true, text);
        int ph = Ui.dp(this, 18);
        view.setPadding(ph, Ui.dp(this, 10), ph, Ui.dp(this, 10));
        view.setBackground(Ui.round(palette.soft, Ui.dp(this, 999), Ui.dp(this, 1), palette.line));
        return view;
    }

    private static int tint(int color) {
        return android.graphics.Color.argb(50, android.graphics.Color.red(color),
                android.graphics.Color.green(color), android.graphics.Color.blue(color));
    }
}
