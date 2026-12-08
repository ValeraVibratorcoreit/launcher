package com.haval.launcher;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Front seat heating only (driver / passenger, levels 0–3). Air-conditioning
 * control was removed from the launcher on purpose: the stock HVAC screen and
 * the physical buttons own it. Writes go through the shared hub (V35
 * packageName override); a rejected write just leaves the level read-only.
 *
 * <p>Every change is attributed to its origin — this app's buttons, the
 * {@link AutoHeat} program, or the car itself (physical buttons, another app)
 * — so automation can step aside when a person takes over.
 */
public final class SeatHeatController implements GwmAdapter.TopicListener {

    public static final String SEAT_HEAT_D = "car.comfort_setting.driver_seat_heating_level_nine";
    public static final String SEAT_HEAT_P = "car.comfort_setting.passenger_seat_heating_level_nine";

    public static final List<String> TOPICS = Arrays.asList(SEAT_HEAT_D, SEAT_HEAT_P);

    public static final int MAX_LEVEL = 3;

    /** Who changed a level. */
    public static final int BY_USER = 0;
    public static final int BY_AUTO = 1;
    public static final int BY_CAR = 2;

    /** Our own write echoes back within this window; differing values after it are the car's. */
    private static final long ECHO_WINDOW_MS = 4000L;

    public static final class Seats {
        public volatile int driver = 0;
        public volatile int passenger = 0;
        public volatile boolean known = false;

        public int level(boolean driverSeat) {
            return driverSeat ? driver : passenger;
        }
    }

    public interface Listener {
        void onSeats(Seats seats);
    }

    /** Level changes with their origin (main or binder thread). */
    public interface ChangeListener {
        void onSeatChanged(boolean driver, int level, int origin);
    }

    private final CarHub hub;
    private final Seats state = new Seats();
    private final List<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private final List<ChangeListener> changeListeners = new CopyOnWriteArrayList<ChangeListener>();
    // Per seat [driver, passenger]: what we last wrote and when.
    private final int[] commanded = {-1, -1};
    private final long[] commandedAt = {0L, 0L};
    private final boolean[] seen = new boolean[2];

    SeatHeatController(CarHub hub) {
        this.hub = hub;
        hub.addTopics(TOPICS);
        hub.addListener(this);
    }

    public Seats state() {
        return state;
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
        listener.onSeats(state);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void addChangeListener(ChangeListener listener) {
        changeListeners.add(listener);
    }

    @Override
    public void onTopic(String id, String value) {
        boolean driver;
        if (SEAT_HEAT_D.equals(id)) {
            driver = true;
        } else if (SEAT_HEAT_P.equals(id)) {
            driver = false;
        } else {
            return;
        }
        float v = Parsing.firstFloat(value, Float.NaN);
        if (!Parsing.isFinite(v)) {
            return;
        }
        int level = clamp(Math.round(v));
        int seat = driver ? 0 : 1;
        boolean firstValue = !seen[seat];
        seen[seat] = true;
        int previous = state.level(driver);
        if (driver) {
            state.driver = level;
        } else {
            state.passenger = level;
        }
        state.known = true;
        fire();
        if (firstValue || level == previous) {
            return;
        }
        boolean echo = level == commanded[seat]
                || System.currentTimeMillis() - commandedAt[seat] < ECHO_WINDOW_MS;
        if (!echo) {
            commanded[seat] = level;
            for (ChangeListener l : changeListeners) {
                l.onSeatChanged(driver, level, BY_CAR);
            }
        }
    }

    /** Tap on the home screen: 0 → 1 → 2 → 3 → 0. */
    public void cycle(boolean driver) {
        set(driver, (state.level(driver) + 1) % (MAX_LEVEL + 1), BY_USER);
    }

    public void set(boolean driver, int level, int origin) {
        int seat = driver ? 0 : 1;
        int clamped = clamp(level);
        if (driver) {
            state.driver = clamped;
        } else {
            state.passenger = clamped;
        }
        commanded[seat] = clamped;
        commandedAt[seat] = System.currentTimeMillis();
        hub.set(driver ? SEAT_HEAT_D : SEAT_HEAT_P, String.valueOf(clamped));
        fire();
        for (ChangeListener l : changeListeners) {
            l.onSeatChanged(driver, clamped, origin);
        }
    }

    private void fire() {
        for (Listener l : listeners) {
            l.onSeats(state);
        }
    }

    private static int clamp(int level) {
        return Math.max(0, Math.min(MAX_LEVEL, level));
    }
}
