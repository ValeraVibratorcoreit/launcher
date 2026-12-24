package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Slow trends the instant alerts cannot see, plus the start-of-trip summary.
 *
 * <ul>
 *   <li><b>Slow puncture.</b> Each day the first full tyre reading (cold tyres)
 *   is kept. A tyre whose pressure, relative to the other three, fell by
 *   {@link #LEAK_BAR} or more within two weeks is reported — long before the
 *   1.8 bar alarm, and without false alarms from cold weather, which lowers
 *   all four together.</li>
 *   <li><b>Battery.</b> The voltage read before the engine runs (under 13.2 V)
 *   is kept per start; a low median or a steady fall is reported.</li>
 *   <li><b>Service</b> by odometer and <b>seasonal tyres</b> by the daily
 *   outside temperatures the car saw.</li>
 * </ul>
 * Each reminder repeats at most once a day ({@link #REMIND_MS}).
 */
public final class CarHealth implements CarRepository.Listener {

    static final float LOW_RESTING_VOLTS = 12.2f;
    static final float LEAK_BAR = 0.15f;
    private static final long REMIND_MS = 20 * 3_600_000L;
    private static final long SUMMARY_DELAY_MS = 12_000L;
    private static final int MAX_DAYS = 60;
    private static final int MAX_VOLTS = 40;
    private static final String FILE = "health.json";
    static final String[] WHEEL_NAMES = {"Передняя левая", "Передняя правая",
            "Задняя левая", "Задняя правая"};

    public static final String TYRES_WINTER = "winter";
    public static final String TYRES_SUMMER = "summer";

    private final Context app;
    private final Car car;
    private final SharedPreferences prefs;
    private JSONObject doc;

    // once-per-run flags (main thread)
    private boolean pressureTaken, voltageTaken, serviceChecked, seasonChecked, summaryScheduled;
    private float lastSavedTmax = Float.NaN, lastSavedTmin = Float.NaN;

    CarHealth(Context context, Car car) {
        this.app = context.getApplicationContext();
        this.car = car;
        this.prefs = app.getSharedPreferences("health", Context.MODE_PRIVATE);
        this.doc = Store.read(app, FILE);
        car.mainHandler().post(() -> car.car.addListener(this));
    }

    // ---- settings ----------------------------------------------------------

    /** Odometer reading of the next service; 0 = not set. */
    public int serviceAtKm() {
        return prefs.getInt("service_km", 0);
    }

    public void setServiceAtKm(int km) {
        prefs.edit().putInt("service_km", Math.max(0, km)).apply();
    }

    public int serviceIntervalKm() {
        return prefs.getInt("service_interval", 15000);
    }

    public void setServiceIntervalKm(int km) {
        prefs.edit().putInt("service_interval", km).apply();
    }

    /** Service done now: the next one is one interval from the current odometer. */
    public boolean markServiceDone() {
        float odo = car.car.state().odometerKm;
        if (Float.isNaN(odo) || odo <= 0f) {
            return false;
        }
        setServiceAtKm(Math.round(odo) + serviceIntervalKm());
        return true;
    }

    /** "winter", "summer" or "" (not tracked). */
    public String tyres() {
        return prefs.getString("tyres", "");
    }

    public void setTyres(String kind) {
        prefs.edit().putString("tyres", kind).apply();
    }

    public boolean summaryEnabled() {
        return prefs.getBoolean("summary", true);
    }

    public void setSummaryEnabled(boolean on) {
        prefs.edit().putBoolean("summary", on).apply();
    }

    // ---- read-outs for the journal ----------------------------------------

    /** Battery voltages before engine start, oldest first. */
    public List<Float> restingVolts() {
        List<Float> out = new ArrayList<Float>();
        JSONArray a = doc.optJSONArray("volts");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) {
                    float v = (float) o.optDouble("v");
                    if (Float.isFinite(v) && v > 5f && v < 13.2f) out.add(v);
                }
            }
        }
        return out;
    }

    /** Daily cold pressures, oldest first: {day index, fl, fr, rl, rr}. */
    public List<float[]> dailyPressures() {
        List<float[]> out = new ArrayList<float[]>();
        JSONArray days = doc.optJSONArray("days");
        if (days == null) {
            return out;
        }
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            JSONArray p = d == null ? null : d.optJSONArray("p");
            if (p != null && p.length() == 4) {
                float[] bars = {(float) p.optDouble(0), (float) p.optDouble(1),
                        (float) p.optDouble(2), (float) p.optDouble(3)};
                if (allValid(bars)) out.add(new float[]{i, bars[0], bars[1], bars[2], bars[3]});
            }
        }
        return out;
    }

    // ---- tracking ----------------------------------------------------------

    @Override
    public void onCarStateChanged(final CarState s) {
        final float[] p = s.tyrePressureBar.clone();
        final float volts = s.batteryVoltage;
        final float odo = s.odometerKm;
        final float outside = s.outsideTempC;
        car.mainHandler().post(() -> track(s, p, volts, odo, outside));
    }

    private void track(CarState s, float[] p, float volts, float odo, float outside) {
        if (!pressureTaken && allValid(p)) {
            pressureTaken = true;
            recordPressures(p);
        }
        if (!voltageTaken && !Float.isNaN(volts) && volts > 5f) {
            voltageTaken = true;
            if (volts < 13.2f) {
                recordVolts(volts);
            }
        }
        if (!Float.isNaN(outside)) {
            recordTemp(outside);
            if (!seasonChecked) {
                seasonChecked = true;
                checkSeason();
            }
        }
        if (!serviceChecked && !Float.isNaN(odo) && odo > 0f) {
            serviceChecked = true;
            checkService(odo);
        }
        if (!summaryScheduled && !Float.isNaN(odo)) {
            summaryScheduled = true;
            car.mainHandler().postDelayed(() -> postSummary(car.car.state()), SUMMARY_DELAY_MS);
        }
    }

    private static boolean allValid(float[] p) {
        for (float v : p) {
            if (Float.isNaN(v) || v < 0.5f || v > 5f) {
                return false;
            }
        }
        return true;
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private JSONObject todayEntry() throws Exception {
        JSONArray days = doc.optJSONArray("days");
        if (days == null) {
            days = new JSONArray();
            doc.put("days", days);
        }
        String d = today();
        if (days.length() > 0) {
            JSONObject last = days.getJSONObject(days.length() - 1);
            if (d.equals(last.optString("d"))) {
                return last;
            }
        }
        JSONObject e = new JSONObject().put("d", d);
        days.put(e);
        while (days.length() > MAX_DAYS) {
            days.remove(0);
        }
        return e;
    }

    private void recordPressures(float[] p) {
        try {
            JSONObject e = todayEntry();
            if (!e.has("p")) {
                e.put("p", new JSONArray().put(p[0]).put(p[1]).put(p[2]).put(p[3]));
                save();
            }
        } catch (Exception ignored) {
            return;
        }
        checkLeak();
    }

    /** Index of the leaking tyre and the drop in bar, or null. */
    static float[] findLeak(List<float[]> days) {
        if (days.size() < 3) {
            return null;
        }
        // Look at the last 14 recorded days; each value relative to the mean of the other three.
        List<float[]> window = days.subList(Math.max(0, days.size() - 14), days.size());
        float[] latest = window.get(window.size() - 1);
        float worstDrop = 0f;
        int worst = -1;
        for (int w = 0; w < 4; w++) {
            float now = relative(latest, w);
            float best = now;
            for (float[] d : window) {
                best = Math.max(best, relative(d, w));
            }
            float drop = best - now;
            if (drop > worstDrop) {
                worstDrop = drop;
                worst = w;
            }
        }
        // Also require the absolute pressure to have gone down (not the others up).
        if (worst >= 0 && worstDrop >= LEAK_BAR) {
            float first = Float.NaN;
            for (float[] d : window) {
                first = Float.isNaN(first) ? d[worst + 1] : Math.max(first, d[worst + 1]);
            }
            if (first - latest[worst + 1] >= LEAK_BAR * 0.66f) {
                return new float[] {worst, worstDrop};
            }
        }
        return null;
    }

    private static float relative(float[] day, int wheel) {
        float others = 0f;
        for (int w = 0; w < 4; w++) {
            if (w != wheel) {
                others += day[w + 1];
            }
        }
        return day[wheel + 1] - others / 3f;
    }

    private void checkLeak() {
        float[] leak = findLeak(dailyPressures());
        if (leak == null) {
            return;
        }
        int w = (int) leak[0];
        remind("leak_" + w, new Car.Event("leak", WHEEL_NAMES[w] + " теряет давление",
                String.format(Locale.getDefault(),
                        "−%.1f бар за последние дни · проверьте шину", leak[1]),
                Car.Event.WARN, false));
    }

    private void recordVolts(float v) {
        try {
            JSONArray a = doc.optJSONArray("volts");
            if (a == null) {
                a = new JSONArray();
                doc.put("volts", a);
            }
            a.put(new JSONObject().put("t", System.currentTimeMillis()).put("v", v));
            while (a.length() > MAX_VOLTS) {
                a.remove(0);
            }
            save();
        } catch (Exception ignored) {
            return;
        }
        String verdict = batteryVerdict(restingVolts());
        if (verdict != null) {
            remind("battery_trend", new Car.Event("battery_trend", "АКБ слабеет", verdict,
                    Car.Event.WARN, false));
        }
    }

    /** A sentence about a weak or weakening battery, or null if it looks fine. */
    static String batteryVerdict(List<Float> volts) {
        if (volts.size() < 5) {
            return null;
        }
        float recent = median(volts.subList(volts.size() - 5, volts.size()));
        if (recent < LOW_RESTING_VOLTS) {
            return String.format(Locale.getDefault(),
                    "Перед запуском в среднем %.1f В — зарядите или проверьте АКБ", recent);
        }
        if (volts.size() >= 10) {
            float before = median(volts.subList(volts.size() - 10, volts.size() - 5));
            if (before - recent >= 0.3f) {
                return String.format(Locale.getDefault(),
                        "Напряжение перед запуском упало: %.1f → %.1f В", before, recent);
            }
        }
        return null;
    }

    static float median(List<Float> values) {
        List<Float> s = new ArrayList<Float>(values);
        Collections.sort(s);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2f;
    }

    private void recordTemp(float t) {
        try {
            JSONObject e = todayEntry();
            double max = e.optDouble("tmax", Double.NaN);
            double min = e.optDouble("tmin", Double.NaN);
            boolean changed = false;
            if (Double.isNaN(max) || t > max) {
                e.put("tmax", t);
                changed = true;
            }
            if (Double.isNaN(min) || t < min) {
                e.put("tmin", t);
                changed = true;
            }
            float nmax = (float) e.optDouble("tmax");
            float nmin = (float) e.optDouble("tmin");
            // Save only on a real change of half a degree, not on every reading.
            if (changed && (Float.isNaN(lastSavedTmax) || Math.abs(nmax - lastSavedTmax) >= 0.5f
                    || Math.abs(nmin - lastSavedTmin) >= 0.5f)) {
                lastSavedTmax = nmax;
                lastSavedTmin = nmin;
                save();
            }
        } catch (Exception ignored) {
            // malformed entry: skip this reading
        }
    }

    /** Recorded days of the last week as {mean temperature, min temperature}. */
    private List<float[]> lastWeekTemps() {
        List<float[]> out = new ArrayList<float[]>();
        JSONArray days = doc.optJSONArray("days");
        if (days == null) {
            return out;
        }
        long weekAgo = System.currentTimeMillis() - 7 * 86_400_000L;
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            if (d == null || !d.has("tmax") || !d.has("tmin")) {
                continue;
            }
            try {
                if (f.parse(d.getString("d")).getTime() < weekAgo) {
                    continue;
                }
            } catch (Exception badDate) {
                continue;
            }
            float max = (float) d.optDouble("tmax");
            float min = (float) d.optDouble("tmin");
            out.add(new float[] {(max + min) / 2f, min});
        }
        return out;
    }

    private void checkSeason() {
        String tyres = tyres();
        List<float[]> week = lastWeekTemps();
        if (TYRES_WINTER.equals(tyres) && week.size() >= 4) {
            for (float[] d : week) {
                if (d[0] < 7f) {
                    return;
                }
            }
            remind("season", new Car.Event("season", "Пора на летнюю резину",
                    "Неделю днём теплее +7°", Car.Event.INFO, false));
        } else if (TYRES_SUMMER.equals(tyres) && week.size() >= 2) {
            int cold = 0;
            boolean frost = false;
            for (float[] d : week) {
                if (d[0] <= 5f) {
                    cold++;
                }
                frost |= d[1] <= -1f;
            }
            if (frost || cold >= 3) {
                remind("season", new Car.Event("season", "Пора на зимнюю резину",
                        frost ? "Были заморозки" : "Средняя температура ниже +5°",
                        Car.Event.WARN, false));
            }
        }
    }

    private void checkService(float odo) {
        int at = serviceAtKm();
        if (at <= 0) {
            return;
        }
        int left = Math.round(at - odo);
        if (left <= 0) {
            remind("service", new Car.Event("service", "ТО просрочено",
                    "На " + (-left) + " км · отметьте в настройках, когда пройдёте",
                    Car.Event.WARN, false));
        } else if (left <= 1000) {
            remind("service", new Car.Event("service", "Скоро ТО", "Через " + left + " км",
                    Car.Event.INFO, false));
        }
    }

    private void remind(String key, Car.Event event) {
        try {
            JSONObject r = doc.optJSONObject("remind");
            if (r == null) {
                r = new JSONObject();
                doc.put("remind", r);
            }
            long now = System.currentTimeMillis();
            if (now - r.optLong(key, 0) < REMIND_MS) {
                return;
            }
            r.put(key, now);
            save();
        } catch (Exception ignored) {
            return;
        }
        car.post(event);
    }

    // ---- start-of-trip summary --------------------------------------------

    private void postSummary(CarState s) {
        if (!summaryEnabled()) {
            return;
        }
        Car.Event event = tripSummary(s, car.seats.state());
        if (event != null) car.post(event);
    }

    static Car.Event tripSummary(CarState s, SeatHeatController.Seats seats) {
        List<String> parts = new ArrayList<String>();
        boolean problem = false;
        int reported = 0;
        boolean badTyre = false;
        for (float bar : s.tyrePressureBar) {
            if (Float.isFinite(bar) && bar > 0f) {
                reported++;
                badTyre |= CarState.tyrePressureBad(bar);
            }
        }
        if (badTyre) {
            parts.add("проверьте давление в шинах");
            problem = true;
        } else if (reported == s.tyrePressureBar.length) {
            parts.add("давление в норме");
        } else if (reported > 0) {
            parts.add("TPMS: данные " + reported + " из " + s.tyrePressureBar.length + " колёс");
        }
        if (Float.isFinite(s.rangeKm) && s.rangeKm >= 0f) {
            parts.add("запас " + Math.round(s.rangeKm) + " км");
            problem |= s.rangeKm < 60f;
        }
        if (!Float.isNaN(s.outsideTempC)) {
            String t = Math.round(s.outsideTempC) + "°";
            if (s.outsideTempC >= -3f && s.outsideTempC <= 3f) {
                t += ", возможен гололёд";
            }
            parts.add(t);
        }
        if (seats.known && (seats.driver > 0 || seats.passenger > 0)) {
            parts.add("подогрев включён");
        }
        if (s.anyDoorOpen()) {
            parts.add("открыта дверь");
            problem = true;
        }
        if (parts.isEmpty()) return null;
        String sub = android.text.TextUtils.join(" · ", parts);
        sub = Character.toUpperCase(sub.charAt(0)) + sub.substring(1);
        return new Car.Event("summary", "Перед поездкой", sub,
                problem ? Car.Event.WARN : Car.Event.INFO, false);
    }

    private void save() {
        Store.write(app, FILE, doc);
    }

    /** After a backup restore. */
    void reload() {
        doc = Store.read(app, FILE);
    }
}
