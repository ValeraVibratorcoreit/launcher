package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;

/**
 * Seat-heating autopilot. Once per run of the head unit (it boots on
 * ignition), as soon as the outside temperature and the seat levels are known:
 * if it is at or below the threshold and the seat is off, heat at the start
 * level, step down after a while, optionally switch off later.
 *
 * <p>The moment a person changes a seat level — on the home screen, with the
 * car's own buttons or from another app — the program stops for this trip and
 * leaves the seats exactly as the person set them.
 */
public final class AutoHeat implements CarRepository.Listener,
        SeatHeatController.ChangeListener {

    private static final String PREFS = "autoheat";

    public static final int IDLE = 0;      // waiting for data
    public static final int RUNNING = 1;
    public static final int DONE = 2;      // ran to the end, or not needed today
    public static final int CANCELLED = 3; // a person took over

    private final SharedPreferences prefs;
    private final Car car;
    private final Handler main;
    private volatile int status = IDLE;

    private final Runnable stepDown = () -> apply(stepLevel(), false);
    private final Runnable switchOff = () -> {
        apply(0, true);
        status = DONE;
    };

    AutoHeat(Context context, Car car) {
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.car = car;
        this.main = car.mainHandler();
        main.post(() -> {
            car.car.addListener(this);
            car.seats.addChangeListener(this);
            // Seat levels may arrive after the temperature; re-check then too.
            car.seats.addListener(seats -> onCarStateChanged(car.car.state()));
        });
    }

    // ---- settings ----------------------------------------------------------

    public boolean enabled() {
        return prefs.getBoolean("enabled", false);
    }

    public void setEnabled(boolean on) {
        prefs.edit().putBoolean("enabled", on).apply();
        if (!on && status == RUNNING) {
            main.removeCallbacks(stepDown);
            main.removeCallbacks(switchOff);
            status = DONE;
        }
    }

    /** Start at or below this outside temperature, °C. */
    public int threshold() {
        return prefs.getInt("threshold", 0);
    }

    public int startLevel() {
        return prefs.getInt("level", 3);
    }

    /** Minutes until stepping down; 0 = never. */
    public int stepMinutes() {
        return prefs.getInt("step_min", 10);
    }

    public int stepLevel() {
        return prefs.getInt("step_level", 1);
    }

    /** Minutes until switching off; 0 = keep on until the person changes it. */
    public int offMinutes() {
        return prefs.getInt("off_min", 0);
    }

    public boolean passengerToo() {
        return prefs.getBoolean("passenger", false);
    }

    public void setInt(String key, int value) {
        prefs.edit().putInt(key, value).apply();
    }

    public void setPassengerToo(boolean on) {
        prefs.edit().putBoolean("passenger", on).apply();
    }

    public int status() {
        return status;
    }

    // ---- program -----------------------------------------------------------

    @Override
    public void onCarStateChanged(final CarState state) {
        if (status != IDLE) {
            return;
        }
        main.post(() -> maybeStart(state));
    }

    private void maybeStart(CarState state) {
        if (status != IDLE || !enabled()) {
            return;
        }
        float outside = state.outsideTempC;
        if (Float.isNaN(outside) || !car.seats.state().known) {
            return;
        }
        if (outside > threshold()) {
            status = DONE;
            return;
        }
        boolean driverOff = car.seats.state().driver == 0;
        boolean passengerOff = car.seats.state().passenger == 0;
        if (!driverOff && !(passengerToo() && passengerOff)) {
            // Someone already chose a level (or the car remembered one): leave it.
            status = DONE;
            return;
        }
        status = RUNNING;
        apply(startLevel(), false);
        String who = passengerToo() ? "водитель и пассажир" : "водитель";
        car.post(new Car.Event("autoheat", "Автоподогрев включён",
                "Снаружи " + Math.round(outside) + "° · " + who + ", уровень " + startLevel(),
                Car.Event.INFO, false));
        if (stepMinutes() > 0 && stepLevel() < startLevel()) {
            main.postDelayed(stepDown, stepMinutes() * 60_000L);
        }
        if (offMinutes() > 0) {
            main.postDelayed(switchOff, offMinutes() * 60_000L);
        }
    }

    private void apply(int level, boolean finished) {
        if (status != RUNNING) {
            return;
        }
        car.seats.set(true, level, SeatHeatController.BY_AUTO);
        if (passengerToo()) {
            car.seats.set(false, level, SeatHeatController.BY_AUTO);
        }
        if (finished) {
            car.post(new Car.Event("autoheat", "Автоподогрев выключен",
                    "Программа завершена", Car.Event.INFO, false));
        }
    }

    @Override
    public void onSeatChanged(boolean driver, int level, int origin) {
        if (origin == SeatHeatController.BY_AUTO) {
            return;
        }
        main.post(() -> {
            if (status != RUNNING) {
                return;
            }
            status = CANCELLED;
            main.removeCallbacks(stepDown);
            main.removeCallbacks(switchOff);
            car.post(new Car.Event("autoheat", "Автоподогрев отключён",
                    "Уровень изменён вручную — оставляю как есть", Car.Event.INFO, false));
        });
    }
}
