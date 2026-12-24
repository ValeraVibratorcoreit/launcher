package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Trip and refuel journal, from the odometer, fuel level and consumption the
 * car already reports.
 *
 * <p>A trip runs from the first odometer reading after the head unit starts
 * (it boots with the ignition) to the last odometer change; a pause of more
 * than {@link #SPLIT_MS} with the unit still on also starts a new one. The
 * open trip is saved every minute, so a power cut loses at most that.
 *
 * <p>A refuel is a rise of the fuel level by {@link #REFUEL_PCT} points or
 * more against the last settled level, seen while standing. The litres are
 * estimated from the tank size; the person can correct them and add the price
 * in the journal, which gives the money per kilometre.
 */
public final class TripLog implements CarRepository.Listener {

    public static final class Trip {
        public long start, end;
        public float startOdo, endOdo;
        public float startFuel, endFuel;
        /** l/100 km for the trip; NaN when the car did not report it. */
        public float l100 = Float.NaN;

        public float km() {
            return Math.max(0f, endOdo - startOdo);
        }

        public float litres() {
            return Float.isNaN(l100) ? Float.NaN : l100 * km() / 100f;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("s", start).put("e", end).put("so", startOdo)
                    .put("eo", endOdo).put("sf", nanSafe(startFuel)).put("ef", nanSafe(endFuel))
                    .put("l", nanSafe(l100));
        }

        static Trip from(JSONObject o) {
            Trip t = new Trip();
            t.start = o.optLong("s");
            t.end = o.optLong("e");
            t.startOdo = (float) o.optDouble("so", 0);
            t.endOdo = (float) o.optDouble("eo", 0);
            t.startFuel = (float) o.optDouble("sf", -1);
            t.endFuel = (float) o.optDouble("ef", -1);
            double l = o.optDouble("l", -1);
            t.l100 = l < 0 ? Float.NaN : (float) l;
            return t;
        }
    }

    public static final class Refuel {
        public long time;
        public float odo;
        public float fromPct, toPct;
        /** Litres: estimated from the tank size until the person enters the real figure. */
        public float litres;
        public boolean litresExact;
        /** Price per litre; 0 = not entered. */
        public float price;

        public float total() {
            return price > 0 ? price * litres : 0f;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("t", time).put("o", odo).put("f", fromPct)
                    .put("to", toPct).put("l", litres).put("lx", litresExact).put("p", price);
        }

        static Refuel from(JSONObject o) {
            Refuel r = new Refuel();
            r.time = o.optLong("t");
            r.odo = (float) o.optDouble("o", 0);
            r.fromPct = (float) o.optDouble("f", 0);
            r.toPct = (float) o.optDouble("to", 0);
            r.litres = (float) o.optDouble("l", 0);
            r.litresExact = o.optBoolean("lx", false);
            r.price = (float) o.optDouble("p", 0);
            return r;
        }
    }

    /** One calendar week (Monday first). */
    public static final class Week {
        public long start;
        public float km;
        public float litres;
        /** km of trips whose consumption is known — the base for l/100. */
        public float kmWithFuel;

        public float l100() {
            return kmWithFuel > 1f ? litres * 100f / kmWithFuel : Float.NaN;
        }
    }

    public interface Listener {
        void onTripLogChanged();
    }

    static final long SPLIT_MS = 30 * 60_000L;
    static final float REFUEL_PCT = 10f;
    /**
     * Reference tank for the F7 (GW35OVBPU1G091203B11): 55 l. Every litre
     * estimate comes from this one value; the gauge percentage and the range
     * are reported by the car, never converted from it.
     */
    public static final int TANK_LITRES = 55;
    private static final String KEY_TANK = "tank";
    private static final String KEY_TANK_MIGRATED_55 = "tank_55_migrated";
    private static final long REFUEL_SETTLE_MS = 3 * 60_000L;
    private static final long SAVE_EVERY_MS = 60_000L;
    private static final int MAX_TRIPS = 400;
    private static final int MAX_REFUELS = 120;
    private static final String FILE = "triplog.json";

    private final Context app;
    private final Car car;
    private final SharedPreferences prefs;
    private final List<Trip> trips = new ArrayList<Trip>();      // newest first
    private final List<Refuel> refuels = new ArrayList<Refuel>(); // newest first
    private final List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<Listener>();
    private Trip current;
    /** Last settled fuel level, kept across trips; NaN = never seen. */
    private float fuelBase = Float.NaN;
    private Refuel openRefuel;
    private long ignoreRefuelUntil;
    private long lastSave;
    private boolean dirty;

    TripLog(Context context, Car car) {
        this.app = context.getApplicationContext();
        this.car = car;
        this.prefs = app.getSharedPreferences("triplog", Context.MODE_PRIVATE);
        load();
        migrateTankLitres();
        car.mainHandler().post(() -> car.car.addListener(this));
    }

    // ---- settings ----------------------------------------------------------

    /**
     * One-shot migration to the 55 l reference: builds that shipped 64/60 l
     * overwrote the estimate in saved refuels too, so the saved value is reset
     * once. Refuels whose litres were estimated (not typed in from a receipt)
     * are recalculated against the same tank; exact values are never touched.
     * A later manual choice in the journal is respected (the flag stays).
     */
    private void migrateTankLitres() {
        if (prefs.getBoolean(KEY_TANK_MIGRATED_55, false)) {
            return;
        }
        int previous = prefs.getInt(KEY_TANK, 64);
        prefs.edit()
                .putInt(KEY_TANK, TANK_LITRES)
                .putBoolean(KEY_TANK_MIGRATED_55, true)
                .apply();
        if (previous == TANK_LITRES) {
            return;
        }
        boolean recalculated = false;
        for (Refuel refuel : refuels) {
            if (!refuel.litresExact) {
                refuel.litres = estimateLitres(refuel);
                recalculated = true;
            }
        }
        if (recalculated) {
            save();
        }
    }

    public int tankLitres() {
        return prefs.getInt(KEY_TANK, TANK_LITRES);
    }

    public void setTankLitres(int litres) {
        prefs.edit().putInt(KEY_TANK, litres).apply();
    }

    // ---- data access (main thread) -----------------------------------------

    public List<Trip> trips() {
        List<Trip> out = new ArrayList<Trip>();
        if (current != null && current.km() >= 0.1f) {
            out.add(current);
        }
        out.addAll(trips);
        return out;
    }

    public List<Refuel> refuels() {
        return new ArrayList<Refuel>(refuels);
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

<<<<<<< Updated upstream
    public void updateRefuel(Refuel r, float litres, float price) {
        if (litres > 0) {
            r.litres = litres;
            r.litresExact = true;
=======
    public boolean updateRefuel(Refuel refuel, float litres) {
        if (refuel == null || !refuels.contains(refuel) || litres < 0.1f || Float.isNaN(litres)
                || Float.isInfinite(litres) || litres > tankLitres()) {
            return false;
>>>>>>> Stashed changes
        }
        r.price = Math.max(0f, price);
        save();
    }

<<<<<<< Updated upstream
    public void deleteRefuel(Refuel r) {
        refuels.remove(r);
=======
    public void deleteRefuel(Refuel refuel) {
        if (!refuels.remove(refuel)) return;
        if (refuel == openRefuel) {
            // The gauge can still be rising. Do not recreate the deleted entry.
            ignoreRefuelUntil = refuel.time + REFUEL_SETTLE_MS;
            openRefuel = null;
        }
>>>>>>> Stashed changes
        save();
    }

    /** Last entered price per litre, 0 if none. */
    public float lastPrice() {
        for (Refuel r : refuels) {
            if (r.price > 0) {
                return r.price;
            }
        }
        return 0f;
    }

    /** The last {@code count} weeks, oldest first, this week last. */
    public List<Week> weeks(int count) {
        Calendar c = Calendar.getInstance();
        c.setFirstDayOfWeek(Calendar.MONDAY);
        c.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() > System.currentTimeMillis()) {
            c.add(Calendar.WEEK_OF_YEAR, -1);
        }
        List<Week> out = new ArrayList<Week>();
        c.add(Calendar.WEEK_OF_YEAR, -(count - 1));
        for (int i = 0; i < count; i++) {
            Week w = new Week();
            w.start = c.getTimeInMillis();
            out.add(w);
            c.add(Calendar.WEEK_OF_YEAR, 1);
        }
        for (Trip t : trips()) {
            for (int i = count - 1; i >= 0; i--) {
                if (t.start >= out.get(i).start) {
                    Week w = out.get(i);
                    w.km += t.km();
                    float l = t.litres();
                    if (!Float.isNaN(l)) {
                        w.litres += l;
                        w.kmWithFuel += t.km();
                    }
                    break;
                }
            }
        }
        return out;
    }

    /** Average l/100 over trips of the last {@code days} days; NaN if unknown. */
    public float l100(int days) {
        long from = System.currentTimeMillis() - days * 86_400_000L;
        float km = 0f;
        float litres = 0f;
        for (Trip t : trips()) {
            if (t.start < from) {
                break;
            }
            float l = t.litres();
            if (!Float.isNaN(l)) {
                km += t.km();
                litres += l;
            }
        }
        return km > 1f ? litres * 100f / km : Float.NaN;
    }

    /** Fuel money per km from the latest price and recent consumption; NaN if unknown. */
    public float costPerKm() {
        float price = lastPrice();
        float l100 = l100(30);
        if (price <= 0 || Float.isNaN(l100)) {
            l100 = car.car.state().avgFuel;
        }
        if (price <= 0 || Float.isNaN(l100)) {
            return Float.NaN;
        }
        return price * l100 / 100f;
    }

    /** Money spent on fuel this calendar month (priced refuels only). */
    public float monthSpend() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        float sum = 0f;
        for (Refuel r : refuels) {
            if (r.time >= c.getTimeInMillis()) {
                sum += r.total();
            }
        }
        return sum;
    }

    public float kmSince(long since) {
        float km = 0f;
        for (Trip t : trips()) {
            if (t.start >= since) {
                km += t.km();
            }
        }
        return km;
    }

    // ---- tracking ----------------------------------------------------------

    @Override
    public void onCarStateChanged(final CarState s) {
        final float odo = s.odometerKm;
        final float fuel = s.fuelPercent;
        final boolean moving = s.moving();
        final float tripL100 = s.tripAvgFuel;
        final float carL100 = s.avgFuel;
        car.mainHandler().post(() -> track(odo, fuel, moving, tripL100, carL100));
    }

    private void track(float odo, float fuel, boolean moving, float tripL100, float carL100) {
        long now = System.currentTimeMillis();
        if (!Float.isNaN(odo) && odo > 0f) {
            if (current == null) {
                startTrip(now, odo, fuel);
            } else if (odo > current.endOdo + 0.05f) {
                if (now - current.end > SPLIT_MS && current.km() >= 0.3f) {
                    archiveCurrent();
                    startTrip(now, odo, fuel);
                }
                current.endOdo = odo;
                current.end = now;
                dirty = true;
            }
            if (current != null) {
                if (!Float.isNaN(fuel)) {
                    current.endFuel = fuel;
                }
                float l = !Float.isNaN(tripL100) && tripL100 > 0f ? tripL100 : carL100;
                if (!Float.isNaN(l) && l > 0f && l < 40f) {
                    current.l100 = l;
                }
            }
        }
        trackFuel(now, odo, fuel, moving);
        if (dirty && now - lastSave > SAVE_EVERY_MS) {
            save();
        }
    }

    private void startTrip(long now, float odo, float fuel) {
        current = new Trip();
        current.start = now;
        current.end = now;
        current.startOdo = odo;
        current.endOdo = odo;
        current.startFuel = fuel;
        current.endFuel = fuel;
        dirty = true;
    }

    private void archiveCurrent() {
        if (current != null && current.km() >= 0.3f) {
            trips.add(0, current);
            while (trips.size() > MAX_TRIPS) {
                trips.remove(trips.size() - 1);
            }
        }
        current = null;
    }

    private void trackFuel(long now, float odo, float fuel, boolean moving) {
        if (!Float.isFinite(fuel) || fuel <= 0f || fuel > 100f) {
            return;
        }
        if (now < ignoreRefuelUntil) {
            if (fuelBase != fuel) {
                fuelBase = fuel;
                dirty = true;
            }
            return;
        }
        if (openRefuel != null) {
            // The gauge climbs for a while after the cap is closed: follow it.
            if (now - openRefuel.time < REFUEL_SETTLE_MS) {
                if (fuel > openRefuel.toPct) {
                    openRefuel.toPct = fuel;
                    if (!openRefuel.litresExact) {
                        openRefuel.litres = estimateLitres(openRefuel);
                    }
                    fuelBase = fuel;
                    save();
                }
                return;
            }
            openRefuel = null;
        }
        if (Float.isNaN(fuelBase)) {
            fuelBase = fuel;
            dirty = true;
            return;
        }
        if (fuel < fuelBase) {
            fuelBase = fuel;
            dirty = true;
        } else if (fuel - fuelBase >= REFUEL_PCT && !moving) {
            Refuel r = new Refuel();
            r.time = now;
            r.odo = Float.isNaN(odo) ? 0f : odo;
            r.fromPct = fuelBase;
            r.toPct = fuel;
            r.litres = estimateLitres(r);
            r.price = lastPrice();
            refuels.add(0, r);
            while (refuels.size() > MAX_REFUELS) {
                refuels.remove(refuels.size() - 1);
            }
            openRefuel = r;
            fuelBase = fuel;
            save();
            car.post(new Car.Event("refuel", "Заправка: +" + Math.round(fuel - r.fromPct) + " %",
                    "≈ " + Math.round(r.litres) + " л · цену можно указать в журнале поездок",
                    Car.Event.INFO, false));
        }
    }

    private float estimateLitres(Refuel r) {
        return Math.max(0f, (r.toPct - r.fromPct) / 100f * tankLitres());
    }

    // ---- storage -----------------------------------------------------------

    private void load() {
        JSONObject o = Store.read(app, FILE);
        JSONArray t = o.optJSONArray("trips");
        if (t != null) {
            for (int i = 0; i < t.length(); i++) {
                JSONObject j = t.optJSONObject(i);
                if (j != null) {
                    trips.add(Trip.from(j));
                }
            }
        }
        JSONArray r = o.optJSONArray("refuels");
        if (r != null) {
            for (int i = 0; i < r.length(); i++) {
                JSONObject j = r.optJSONObject(i);
                if (j != null) {
                    refuels.add(Refuel.from(j));
                }
            }
        }
        double base = o.optDouble("fuelBase", -1);
        fuelBase = base >= 0 && base <= 100 ? (float) base : Float.NaN;
        JSONObject cur = o.optJSONObject("current");
        if (cur != null) {
            // The previous run ended (ignition off): that trip is complete.
            current = Trip.from(cur);
            archiveCurrent();
        }
    }

    void save() {
        dirty = false;
        lastSave = System.currentTimeMillis();
        try {
            JSONObject o = new JSONObject();
            JSONArray t = new JSONArray();
            for (Trip trip : trips) {
                t.put(trip.json());
            }
            JSONArray r = new JSONArray();
            for (Refuel refuel : refuels) {
                r.put(refuel.json());
            }
            o.put("trips", t).put("refuels", r).put("fuelBase", nanSafe(fuelBase));
            if (current != null) {
                o.put("current", current.json());
            }
            Store.write(app, FILE, o);
        } catch (Exception ignored) {
            // values are plain numbers
        }
        for (Listener l : listeners) {
            l.onTripLogChanged();
        }
    }

    static double nanSafe(float v) {
        return Float.isNaN(v) || Float.isInfinite(v) ? -1 : v;
    }
}
