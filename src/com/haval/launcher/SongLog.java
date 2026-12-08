package com.haval.launcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * What the radio played: every new RDS RadioText (most stations send
 * "Artist - Title" there) with the station and time. Kept in songs.json, the
 * last {@link #MAX} entries, newest first. A text is recorded once it has been
 * on air for a few seconds, so half-received frames and the station's own
 * name are skipped.
 */
public final class SongLog implements RadioController.Listener {

    public static final class Entry {
        public final long time;
        public final String text;
        public final String station;
        public final int band;
        public final int freq;

        Entry(long time, String text, String station, int band, int freq) {
            this.time = time;
            this.text = text;
            this.station = station;
            this.band = band;
            this.freq = freq;
        }
    }

    private static final int MAX = 200;
    private static final long SETTLE_MS = 4000L;
    private static final String FILE = "songs.json";

    private final Context app;
    private final Car car;
    private final List<Entry> entries = new ArrayList<Entry>();
    private String candidate = "";
    private Entry pendingEntry;

    private final Runnable commit = this::commitPending;

    SongLog(Context context, Car car) {
        this.app = context.getApplicationContext();
        this.car = car;
        JSONArray a = Store.read(app, FILE).optJSONArray("songs");
        if (a != null) {
            for (int i = 0; i < a.length() && entries.size() < MAX; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) {
                    entries.add(new Entry(o.optLong("t"), o.optString("x"), o.optString("s"),
                            o.optInt("b"), o.optInt("f")));
                }
            }
        }
        car.mainHandler().post(() -> car.radio.addListener(this));
    }

    /** Newest first; main thread. */
    public List<Entry> entries() {
        return new ArrayList<Entry>(entries);
    }

    @Override
    public void onRadio(final RadioController.RadioInfo info) {
        final String text = clean(info.rt);
        final String ps = info.ps == null ? "" : info.ps.trim();
        final int band = info.band;
        final int freq = info.freqKhz;
        car.mainHandler().post(() -> observe(text, ps, band, freq));
    }

    static String clean(String rt) {
        if (rt == null) {
            return "";
        }
        return rt.replaceAll("\\s+", " ").trim();
    }

    private void observe(String text, String ps, int band, int freq) {
        if (text.equals(candidate)) {
            return;
        }
        candidate = text;
        car.mainHandler().removeCallbacks(commit);
        pendingEntry = null;
        if (text.length() < 4 || text.equalsIgnoreCase(ps)) {
            return;
        }
        pendingEntry = new Entry(System.currentTimeMillis(), text, ps, band, freq);
        car.mainHandler().postDelayed(commit, SETTLE_MS);
    }

    private void commitPending() {
        Entry e = pendingEntry;
        pendingEntry = null;
        if (e == null) {
            return;
        }
        // The same text again within 15 min (RT is re-sent in a loop): skip.
        for (Entry old : entries) {
            if (e.time - old.time > 15 * 60_000L) {
                break;
            }
            if (old.text.equalsIgnoreCase(e.text) && old.freq == e.freq) {
                return;
            }
        }
        entries.add(0, e);
        while (entries.size() > MAX) {
            entries.remove(entries.size() - 1);
        }
        save();
    }

    public void clear() {
        entries.clear();
        save();
    }

    private void save() {
        try {
            JSONArray a = new JSONArray();
            for (Entry e : entries) {
                a.put(new JSONObject().put("t", e.time).put("x", e.text).put("s", e.station)
                        .put("b", e.band).put("f", e.freq));
            }
            Store.write(app, FILE, new JSONObject().put("songs", a));
        } catch (Exception ignored) {
            // JSONObject.put cannot fail with these values.
        }
    }
}
