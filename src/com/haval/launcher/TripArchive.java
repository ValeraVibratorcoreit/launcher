package com.haval.launcher;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Monthly/yearly aggregation for the trip journal, plus the read-only archive
 * of finished years.
 *
 * <p>Nothing in {@link TripLog} is deleted on 1 January: the live log keeps its
 * records, and the statistics screen simply filters by calendar year. On the
 * first start in a new year (or when the statistics screen is opened after the
 * year changed) every live record of a finished year is copied to
 * {@code stats-YYYY.json}. After that the file is never rewritten, so the
 * previous year is an immutable archive and the current year starts from zero
 * without losing the old data. If the app was not running at midnight, the
 * copy happens at the next start while the old records are still in
 * {@code triplog.json}; the only unrecoverable case is a year whose records
 * were already evicted by {@link TripLog}'s 400-trip cap before the first
 * start of the new year.
 */
final class TripArchive {

    private static final String TAG = "HavalLauncher";
    static final String PREFIX = "stats-";
    static final String SUFFIX = ".json";

    private TripArchive() {
    }

    static final class Month {
        final int month;
        float km;
        int trips;
        long minutes;
        float litres;
        float kmWithFuel;
        float refuelLitres;
        float cost;
        int refuels;
        boolean costKnown;

        Month(int month) {
            this.month = month;
        }

        float l100() {
            return kmWithFuel > 1f ? litres * 100f / kmWithFuel : Float.NaN;
        }

        boolean empty() {
            return trips == 0 && refuels == 0;
        }
    }

    static final class Year {
        final int year;
        final boolean archived;
        final Month[] months = new Month[12];
        float km;
        int trips;
        long minutes;
        float litres;
        float kmWithFuel;
        float refuelLitres;
        float cost;
        int refuels;
        boolean costKnown;

        Year(int year, boolean archived) {
            this.year = year;
            this.archived = archived;
            for (int i = 0; i < months.length; i++) {
                months[i] = new Month(i);
            }
        }

        void add(TripLog.Trip trip) {
            if (trip == null) {
                return;
            }
            int index = monthOf(trip.start);
            Month m = months[index];
            float kmTrip = trip.km();
            m.km += kmTrip;
            m.trips++;
            m.minutes += Math.max(0L, (trip.end - trip.start) / 60_000L);
            float l = trip.litres();
            if (!Float.isNaN(l)) {
                m.litres += l;
                m.kmWithFuel += kmTrip;
            }
            km += kmTrip;
            trips++;
            minutes += Math.max(0L, (trip.end - trip.start) / 60_000L);
            if (!Float.isNaN(l)) {
                litres += l;
                kmWithFuel += kmTrip;
            }
        }

        void add(TripLog.Refuel refuel) {
            if (refuel == null) {
                return;
            }
            Month m = months[monthOf(refuel.time)];
            m.refuels++;
            m.refuelLitres += refuel.litres;
            refuels++;
            refuelLitres += refuel.litres;
            if (refuel.price > 0) {
                float total = refuel.total();
                m.cost += total;
                m.costKnown = true;
                cost += total;
                costKnown = true;
            }
        }

        float l100() {
            return kmWithFuel > 1f ? litres * 100f / kmWithFuel : Float.NaN;
        }

        float avgSpeed() {
            return minutes > 0 ? km / (minutes / 60f) : Float.NaN;
        }
    }

    static final class Data {
        final Year year;
        final List<TripLog.Trip> trips;
        final List<TripLog.Refuel> refuels;

        Data(Year year, List<TripLog.Trip> trips, List<TripLog.Refuel> refuels) {
            this.year = year;
            this.trips = trips;
            this.refuels = refuels;
        }
    }

    private static int monthOf(long time) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(time);
        return c.get(Calendar.MONTH);
    }

    private static int yearOf(long time) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(time);
        return c.get(Calendar.YEAR);
    }

    static int currentYear() {
        return Calendar.getInstance().get(Calendar.YEAR);
    }

    /**
     * Copies finished years into immutable archives. Safe to call often: it
     * only writes when a year file does not exist yet.
     */
    static void ensureArchives(Context context, List<TripLog.Trip> trips,
                               List<TripLog.Refuel> refuels) {
        int current = currentYear();
        Set<Integer> years = new HashSet<Integer>();
        for (TripLog.Trip trip : trips) {
            int year = yearOf(trip.start);
            if (year < current) {
                years.add(year);
            }
        }
        for (TripLog.Refuel refuel : refuels) {
            int year = yearOf(refuel.time);
            if (year < current) {
                years.add(year);
            }
        }
        for (int year : years) {
            String name = fileName(year);
            if (new File(context.getFilesDir(), name).exists()) {
                continue;
            }
            writeArchive(context, year, trips, refuels);
        }
    }

    private static void writeArchive(Context context, int year,
                                     List<TripLog.Trip> trips, List<TripLog.Refuel> refuels) {
        try {
            JSONObject doc = new JSONObject();
            doc.put("year", year);
            doc.put("archivedAt", System.currentTimeMillis());
            JSONArray t = new JSONArray();
            for (TripLog.Trip trip : trips) {
                if (yearOf(trip.start) == year) {
                    t.put(trip.json());
                }
            }
            JSONArray r = new JSONArray();
            for (TripLog.Refuel refuel : refuels) {
                if (yearOf(refuel.time) == year) {
                    r.put(refuel.json());
                }
            }
            doc.put("trips", t);
            doc.put("refuels", r);
            String name = fileName(year);
            Store.writeNow(context.getFilesDir(), name, doc.toString());
            EventJournal.record("статистика", "архив " + year + " · поездок " + t.length()
                    + " · заправок " + r.length());
        } catch (Exception failed) {
            Log.w(TAG, "archive " + year + " failed: " + failed);
        }
    }

    private static String fileName(int year) {
        return PREFIX + year + SUFFIX;
    }

    /** True for {@code stats-YYYY.json}; used by backup/restore. */
    static boolean isArchiveName(String name) {
        if (name == null || !name.startsWith(PREFIX) || !name.endsWith(SUFFIX)) {
            return false;
        }
        String middle = name.substring(PREFIX.length(), name.length() - SUFFIX.length());
        if (middle.isEmpty()) {
            return false;
        }
        for (int i = 0; i < middle.length(); i++) {
            if (!Character.isDigit(middle.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    static boolean hasArchive(Context context, int year) {
        return new File(context.getFilesDir(), fileName(year)).exists();
    }

    /** Newest first; always contains the current year. */
    static List<Integer> years(Context context, List<TripLog.Trip> trips,
                               List<TripLog.Refuel> refuels) {
        Set<Integer> found = new HashSet<Integer>();
        found.add(currentYear());
        for (TripLog.Trip trip : trips) {
            found.add(yearOf(trip.start));
        }
        for (TripLog.Refuel refuel : refuels) {
            found.add(yearOf(refuel.time));
        }
        File[] files = context.getFilesDir().listFiles();
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                if (name.startsWith(PREFIX) && name.endsWith(SUFFIX)) {
                    try {
                        found.add(Integer.parseInt(
                                name.substring(PREFIX.length(), name.length() - SUFFIX.length())));
                    } catch (NumberFormatException ignored) {
                        // not one of ours
                    }
                }
            }
        }
        List<Integer> out = new ArrayList<Integer>(found);
        Collections.sort(out, Collections.reverseOrder());
        return out;
    }

    /** Loads one year: live records for the current year, archive for past years. */
    static Data load(Context context, int year, List<TripLog.Trip> liveTrips,
                     List<TripLog.Refuel> liveRefuels) {
        boolean current = year == currentYear();
        if (!current && hasArchive(context, year)) {
            JSONObject doc = Store.read(context, fileName(year));
            List<TripLog.Trip> trips = new ArrayList<TripLog.Trip>();
            List<TripLog.Refuel> refuels = new ArrayList<TripLog.Refuel>();
            JSONArray t = doc.optJSONArray("trips");
            if (t != null) {
                for (int i = 0; i < t.length(); i++) {
                    JSONObject j = t.optJSONObject(i);
                    if (j != null) {
                        trips.add(TripLog.Trip.from(j));
                    }
                }
            }
            JSONArray r = doc.optJSONArray("refuels");
            if (r != null) {
                for (int i = 0; i < r.length(); i++) {
                    JSONObject j = r.optJSONObject(i);
                    if (j != null) {
                        refuels.add(TripLog.Refuel.from(j));
                    }
                }
            }
            Year stats = new Year(year, true);
            for (TripLog.Trip trip : trips) {
                stats.add(trip);
            }
            for (TripLog.Refuel refuel : refuels) {
                stats.add(refuel);
            }
            return new Data(stats, trips, refuels);
        }

        List<TripLog.Trip> trips = new ArrayList<TripLog.Trip>();
        for (TripLog.Trip trip : liveTrips) {
            if (yearOf(trip.start) == year) {
                trips.add(trip);
            }
        }
        List<TripLog.Refuel> refuels = new ArrayList<TripLog.Refuel>();
        for (TripLog.Refuel refuel : liveRefuels) {
            if (yearOf(refuel.time) == year) {
                refuels.add(refuel);
            }
        }
        Year stats = new Year(year, false);
        for (TripLog.Trip trip : trips) {
            stats.add(trip);
        }
        for (TripLog.Refuel refuel : refuels) {
            stats.add(refuel);
        }
        return new Data(stats, trips, refuels);
    }
}
