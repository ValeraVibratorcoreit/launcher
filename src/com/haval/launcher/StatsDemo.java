package com.haval.launcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

/**
 * Deterministic demo records for the statistics screen. Used only by the
 * {@code --ez demo true} debug extra (adb screenshot/testing); nothing is
 * written to {@code triplog.json}, so real data is never touched.
 */
final class StatsDemo {

    private StatsDemo() {
    }

    static List<Integer> years() {
        int current = Calendar.getInstance().get(Calendar.YEAR);
        return Arrays.asList(current, current - 1);
    }

    static TripArchive.Data data(int year) {
        int current = Calendar.getInstance().get(Calendar.YEAR);
        boolean archived = year != current;
        int months = 12;
        List<TripLog.Trip> trips = new ArrayList<TripLog.Trip>();
        List<TripLog.Refuel> refuels = new ArrayList<TripLog.Refuel>();

        for (int month = 0; month < months; month++) {
            int tripCount = 4 + (month * 3 + (year % 7)) % 7; // 4..10 per month
            for (int index = 0; index < tripCount; index++) {
                TripLog.Trip trip = new TripLog.Trip();
                Calendar c = Calendar.getInstance();
                c.set(year, month, Math.min(2 + index * 2, 27),
                        7 + (index % 10), 10 + (index * 7) % 50, 0);
                trip.start = c.getTimeInMillis();
                long minutes = 18 + (index * 13 + month * 5) % 95;
                trip.end = trip.start + minutes * 60_000L;
                float km = 8f + (index * 11 + month * 7) % 63;
                trip.startOdo = 18_000f + month * 900f + index * 70f;
                trip.endOdo = trip.startOdo + km;
                trip.startFuel = 55f;
                trip.endFuel = Math.max(12f, 55f - month * 2f - index);
                trip.l100 = 7.1f + ((month * 5 + index * 3) % 34) / 10f;
                trips.add(trip);
            }

            for (int index = 0; index < 2; index++) {
                TripLog.Refuel refuel = new TripLog.Refuel();
                Calendar c = Calendar.getInstance();
                c.set(year, month, 8 + index * 12, 18, 25, 0);
                refuel.time = c.getTimeInMillis();
                refuel.odo = 18_500f + month * 900f + index * 250f;
                refuel.fromPct = 22f + index * 6;
                refuel.toPct = 92f - index * 4;
                refuel.litres = 42f + (month * 3 + index * 5) % 14;
                refuel.litresExact = true;
                refuel.price = index == 0 ? 56.40f : 57.10f;
                refuels.add(refuel);
            }
        }

        TripArchive.Year stats = new TripArchive.Year(year, archived);
        for (TripLog.Trip trip : trips) {
            stats.add(trip);
        }
        for (TripLog.Refuel refuel : refuels) {
            stats.add(refuel);
        }
        return new TripArchive.Data(stats, trips, refuels);
    }
}
