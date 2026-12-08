package com.haval.launcher;

/**
 * Latest decoded vehicle state. Written on a binder/poll thread by
 * {@link CarRepository}, read on the UI thread; fields are plain {@code volatile}
 * primitives so a torn read is impossible and no lock is needed for a snapshot.
 *
 * <p>{@code NaN} on a float or a negative age means "not reported yet": the UI
 * shows a dash rather than a zero so a missing topic never reads as a real value.
 */
public final class CarState {

    // Doors: FL, FR, RL, RR, hood, trunk. true = open.
    public final boolean[] doorOpen = new boolean[6];
    /** True once car.basic.door_status delivered a parseable frame. */
    public volatile boolean doorStatusKnown;

    /*
     * GWM_DoorLockSts (0x21401753, BCM propid 3866645) as published by
     * car.basic.door_lock_status. The QNX strings next to the property name
     * list the states in enum order: All doors locked, All doors unlocked,
     * Driver door unlocked, plus 3 = invalid/reserved.
     */
    public static final int DOOR_LOCK_ALL_LOCKED = 0;
    public static final int DOOR_LOCK_ALL_UNLOCKED = 1;
    public static final int DOOR_LOCK_DRIVER_UNLOCKED = 2;
    public static final int DOOR_LOCK_INVALID = 3;

    /** -1 = topic never answered, otherwise 0..3. */
    public volatile int doorLockSts = -1;
    public volatile boolean doorLockKnown;

    public volatile int wheelHeat = -1;

    // Seat belts, unbuckled warning: FL(driver), FR, RL, RC(rear-centre), RR.
    // true = occupant seated but belt not fastened.
    public final boolean[] beltUnbuckled = new boolean[5];

    // Tyres by wheel FL, FR, RL, RR.
    public final float[] tyrePressureBar = {Float.NaN, Float.NaN, Float.NaN, Float.NaN};
    public final float[] tyreTempC = {Float.NaN, Float.NaN, Float.NaN, Float.NaN};

    public volatile float batteryVoltage = Float.NaN;
    public volatile float coolantTempC = Float.NaN;
    public volatile float fuelPercent = Float.NaN;
    public volatile float rangeKm = Float.NaN;
    public volatile float odometerKm = Float.NaN;
    public volatile float outsideTempC = Float.NaN;
    public volatile float insideTempC = Float.NaN;

    public volatile float tripDistanceKm = Float.NaN;
    public volatile float tripDriveMinutes = Float.NaN;
    public volatile float tripAvgSpeed = Float.NaN;
    public volatile float tripAvgFuel = Float.NaN;

    /** Whole-car average consumption, l/100 km (not just this trip). */
    public volatile float avgFuel = Float.NaN;

    /** Raw {@code car.drive_setting.drive_mode}; -1 = not reported. */
    public volatile int driveMode = -1;

    // Exterior lights. Booleans cannot express "not reported yet", so the
    // *Known flags gate the "no data" caption; off is the safe default.
    public volatile boolean lowBeamLightOn;
    public volatile boolean lowBeamKnown;
    public volatile boolean highBeamLightOn;
    public volatile boolean highBeamKnown;
    public volatile boolean leftTurnLightOn;
    public volatile boolean leftTurnKnown;
    public volatile boolean rightTurnLightOn;
    public volatile boolean rightTurnKnown;
    public volatile boolean hazardLightsOn;
    public volatile boolean hazardKnown;
    /**
     * Uptime of the last "on" report per indicator. The V35 adapter publishes
     * the stalk/hazard switch, not the lamp phase (CarBasicAdapter gets
     * iLeftSwitch/iHazardLmpSwtSts), so the painter synthesizes a 760 ms blink
     * with a shared phase. -1 = never seen on.
     *
     * <p>The hold is only a bridge for a *missed* sample: a real "0" clears the
     * timestamp in {@link CarRepository#applyFlag} and the lamp stops on the
     * next frame. 1200 ms is just over the adapter's 1 Hz poll, so one dropped
     * "on" cannot flicker the lamp, while a finished turn no longer keeps
     * blinking for seconds.</p>
     */
    public volatile long leftTurnOnAtMs = -1L;
    public volatile long rightTurnOnAtMs = -1L;
    public volatile long hazardOnAtMs = -1L;
    public static final long TURN_HOLD_MS = 1200L;

    /** True while a reported indicator should still be painted blinking. */
    public boolean leftTurnBlinking(long uptimeMs) {
        return leftTurnLightOn || recentlyOn(leftTurnOnAtMs, uptimeMs);
    }

    public boolean rightTurnBlinking(long uptimeMs) {
        return rightTurnLightOn || recentlyOn(rightTurnOnAtMs, uptimeMs);
    }

    public boolean hazardBlinking(long uptimeMs) {
        return hazardLightsOn || recentlyOn(hazardOnAtMs, uptimeMs);
    }

    private static boolean recentlyOn(long lastOnMs, long nowMs) {
        return lastOnMs >= 0L && nowMs - lastOnMs < TURN_HOLD_MS;
    }
    /** Washer fluid: NaN = unknown, 1 = "low" flag, &gt;1 = percent. */
    public volatile float washerLevel = Float.NaN;

    public volatile float speedKmh = Float.NaN;

    public volatile boolean nightMode = false;
    /** True once the car has actually reported {@code backlight.daynight.state}. */
    public volatile boolean nightModeKnown = false;
    public volatile long lastUpdateMs = -1L;

    /** Rolling: above walking pace. Unknown speed counts as parked. */
    public boolean moving() {
        float v = speedKmh;
        return !Float.isNaN(v) && v > 5f;
    }

    public boolean washerLow() {
        float v = washerLevel;
        return v == 1f || (v > 1f && v < 20f);
    }

    public boolean anyBeltUnbuckled() {
        for (boolean unbuckled : beltUnbuckled) {
            if (unbuckled) {
                return true;
            }
        }
        return false;
    }

    /** Same limits the tyre labels use to turn red. */
    public static boolean tyrePressureBad(float bar) {
        return !Float.isNaN(bar) && bar > 0f && (bar < 1.8f || bar > 3.2f);
    }

    public boolean anyDoorOpen() {
        for (boolean open : doorOpen) {
            if (open) {
                return true;
            }
        }
        return false;
    }

    /** Four passenger doors closed (hood/trunk intentionally excluded). */
    public boolean passengerDoorsClosed() {
        for (int i = 0; i < 4; i++) {
            if (doorOpen[i]) {
                return false;
            }
        }
        return true;
    }
}
