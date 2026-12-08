package com.haval.launcher;

import android.os.SystemClock;
import android.util.Log;

import java.util.Arrays;
import java.util.List;

/**
 * Subscribes to the vehicle topics the home screen needs and decodes each
 * update into {@link CarState}. Prefers the adapter's push channel and falls
 * back to a 1 Hz poll; decoding is deliberately tolerant because topic names
 * and array shapes may differ between firmware builds (see DiagnosticsActivity).
 */
public final class CarRepository implements GwmAdapter.TopicListener {

    private static final String TAG = "HavalLauncher";

    public static final String DOOR_STATUS = "car.basic.door_status";
    /** GWM_DoorLockSts; int 0..3 (0 locked, 1 unlocked, 2 driver door, 3 invalid). */
    public static final String DOOR_LOCK_STATUS = "car.basic.door_lock_status";
    public static final String SEAT_BELT = "car.basic.seat_belt_warning";
    private static final List<String> REAR_SBR = Arrays.asList(
            "car.comfort.setting.sec_row_left_sbr",
            "car.comfort.setting.sec_row_mid_sbr",
            "car.comfort.setting.sec_row_right_sbr");
    public static final String WHEEL_HEAT = "car.basic.steer_wheel_heating_enable";
    public static final String TPMS_STATUS = "car.basic.tpms_status";
    public static final String BATTERY_VOLTAGE = "car.basic.battery_voltage";
    public static final String COOLANT_TEMP = "car.basic.coolant_temp";
    public static final String FUEL_PERCENT = "car.basic.remain_fuel_percentage";
    public static final String RANGE_KM = "car.basic.remain_odometer";
    public static final String ODOMETER = "car.basic.total_odometer";
    public static final String OUTSIDE_TEMP = "car.basic.outside_temp";
    public static final String INSIDE_TEMP = "car.basic.inside_temp";
    public static final String TRIP_DISTANCE = "car.basic.cur_journey_odometer";
    public static final String TRIP_DRIVETIME = "car.basic.cur_journey_drivetime";
    public static final String TRIP_AVG_SPEED = "car.basic.cur_journey_avg_speed_a";
    public static final String TRIP_AVG_FUEL = "car.basic.cur_journey_avg_fuel_consumption_a";
    public static final String AVG_FUEL = "car.basic.avg_fuel_consumption";
    public static final String DRIVE_MODE = "car.drive_setting.drive_mode";
    // Exterior-light switch topics, all present in the V35 adapter registry
    // (GwmAdapterServer.apk, MyDataAdapter): fields DATA_ID_CAR_BASIC_*.
    public static final String LOW_BEAM = "car.basic.low_beam_light_status";
    public static final String HIGH_BEAM = "car.basic.high_beam_light_status";
    public static final String LEFT_TURN = "car.basic.left_turn_light_status";
    public static final String RIGHT_TURN = "car.basic.right_turn_light_status";
    public static final String HAZARD = "car.basic.hazard_light_status";
    public static final String WASHER_LEVEL = "car.basic.washer_fluid_level";
    public static final String WASHER_LEVEL_BODY = "car.body.washer_fluid_level";
    public static final String WASHER_STATUS = "car.basic.washer_fluid_status";
    public static final String SPEED = "car.basic.vehicle_speed";
    public static final String DAYNIGHT = "car.light_setting.vehicle.backlight.daynight.state";

    public static final List<String> TOPICS = Arrays.asList(
            DOOR_STATUS, DOOR_LOCK_STATUS, SEAT_BELT,
            REAR_SBR.get(0), REAR_SBR.get(1), REAR_SBR.get(2), WHEEL_HEAT,
            TPMS_STATUS, BATTERY_VOLTAGE, COOLANT_TEMP,
            FUEL_PERCENT, RANGE_KM, ODOMETER, OUTSIDE_TEMP, INSIDE_TEMP,
            TRIP_DISTANCE, TRIP_DRIVETIME, TRIP_AVG_SPEED, TRIP_AVG_FUEL, AVG_FUEL,
            DRIVE_MODE, LOW_BEAM, HIGH_BEAM, LEFT_TURN, RIGHT_TURN, HAZARD,
            WASHER_LEVEL, WASHER_LEVEL_BODY, WASHER_STATUS, SPEED, DAYNIGHT);

    public interface Listener {
        void onCarStateChanged(CarState state);
    }

    private final CarHub hub;
    private final CarState state = new CarState();
    private final boolean[] rearSbrKnown = new boolean[3];
    private final List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<Listener>();

    CarRepository(CarHub hub) {
        this.hub = hub;
        hub.addTopics(TOPICS);
        hub.addListener(this);
    }

    public CarState state() {
        return state;
    }

    /** Registers a listener and immediately hands it the current state. */
    public void addListener(Listener listener) {
        listeners.add(listener);
        listener.onCarStateChanged(state);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    @Override
    public void onTopic(String id, String value) {
        if (!TOPICS.contains(id)) {
            return;
        }
        try {
            apply(id, value);
        } catch (Exception decodeFailed) {
            Log.w(TAG, "decode failed for " + id + ": " + decodeFailed);
            return;
        }
        state.lastUpdateMs = System.currentTimeMillis();
        for (Listener l : listeners) {
            l.onCarStateChanged(state);
        }
    }

    private synchronized void apply(String id, String value) {
        if (DOOR_STATUS.equals(id)) {
            applyDoors(value);
        } else if (DOOR_LOCK_STATUS.equals(id)) {
            applyDoorLock(value);
        } else if (SEAT_BELT.equals(id)) {
            applyBelts(value);
        } else if (REAR_SBR.contains(id)) {
            int rear = REAR_SBR.indexOf(id);
            float warning = Parsing.firstFloat(value, -1f);
            if (warning == 0f || warning == 1f) {
                rearSbrKnown[rear] = true;
                state.beltUnbuckled[rear + 2] = warning == 1f;
            }
        } else if (WHEEL_HEAT.equals(id)) {
            float status = Parsing.firstFloat(value, -1f);
            state.wheelHeat = status == 0f || status == 1f ? (int) status : -1;
        } else if (TPMS_STATUS.equals(id)) {
            applyTpms(value);
        } else if (BATTERY_VOLTAGE.equals(id)) {
            state.batteryVoltage = Parsing.firstFloat(value, state.batteryVoltage);
        } else if (COOLANT_TEMP.equals(id)) {
            state.coolantTempC = Parsing.firstFloat(value, state.coolantTempC);
        } else if (FUEL_PERCENT.equals(id)) {
            state.fuelPercent = Parsing.firstFloat(value, state.fuelPercent);
        } else if (RANGE_KM.equals(id)) {
            state.rangeKm = Parsing.firstFloat(value, state.rangeKm);
        } else if (ODOMETER.equals(id)) {
            state.odometerKm = Parsing.firstFloat(value, state.odometerKm);
        } else if (OUTSIDE_TEMP.equals(id)) {
            state.outsideTempC = cabinTemperature(value);
        } else if (INSIDE_TEMP.equals(id)) {
            state.insideTempC = cabinTemperature(value);
        } else if (TRIP_DISTANCE.equals(id)) {
            state.tripDistanceKm = Parsing.firstFloat(value, state.tripDistanceKm);
        } else if (TRIP_DRIVETIME.equals(id)) {
            state.tripDriveMinutes = Parsing.firstFloat(value, state.tripDriveMinutes);
        } else if (TRIP_AVG_SPEED.equals(id)) {
            state.tripAvgSpeed = Parsing.firstFloat(value, state.tripAvgSpeed);
        } else if (TRIP_AVG_FUEL.equals(id)) {
            state.tripAvgFuel = Parsing.firstFloat(value, state.tripAvgFuel);
        } else if (AVG_FUEL.equals(id)) {
            state.avgFuel = Parsing.firstFloat(value, state.avgFuel);
        } else if (DRIVE_MODE.equals(id)) {
            float mode = Parsing.firstFloat(value, Float.NaN);
            if (Parsing.isFinite(mode)) {
                applyDriveMode(Math.round(mode));
            }
        } else if (LOW_BEAM.equals(id)) {
            applyFlag(value, FLAG_LOW_BEAM);
        } else if (HIGH_BEAM.equals(id)) {
            applyFlag(value, FLAG_HIGH_BEAM);
        } else if (LEFT_TURN.equals(id)) {
            applyFlag(value, FLAG_LEFT_TURN);
        } else if (RIGHT_TURN.equals(id)) {
            applyFlag(value, FLAG_RIGHT_TURN);
        } else if (HAZARD.equals(id)) {
            applyFlag(value, FLAG_HAZARD);
        } else if (WASHER_LEVEL.equals(id) || WASHER_LEVEL_BODY.equals(id)
                || WASHER_STATUS.equals(id)) {
            // Optional topics: whichever this firmware answers wins; a topic
            // that never answers is simply never delivered.
            float washer = Parsing.firstFloat(value, Float.NaN);
            if (Parsing.isFinite(washer) && washer >= 0f) {
                state.washerLevel = washer;
            }
        } else if (SPEED.equals(id)) {
            state.speedKmh = Parsing.firstFloat(value, state.speedKmh);
        } else if (DAYNIGHT.equals(id)) {
            // Mark as known only for a real value: an unsupported topic must not
            // pin the theme (and the parking screen) to a permanent "day".
            float flag = Parsing.firstFloat(value, Float.NaN);
            if (Parsing.isFinite(flag)) {
                state.nightMode = flag >= 1f;
                state.nightModeKnown = true;
            }
        }
    }

    /**
     * Drive-mode name for {@code car.drive_setting.drive_mode}. Only modes seen
     * on the Haval F7 are named: the six cluster messages 356/357/359/361/362/367
     * are exactly СТАНДАРТ / СПОРТ / СНЕГ / ПЕСОК / ЭКО / OFF ROAD and map 1:1 to
     * raw 0 / 1 / 3 / 4 / 2 / 6 (diag/ClusterProbe, field log). Names are the
     * firmware's own Russian strings (GWMOffRoadOVS_OVS_WADE: drive_model_standard,
     * drive_model_sport, drive_model_economics, drive_model_snow, drive_model_sand,
     * drive_model_off_road). "Грязь" (5) and "Авто" (8) are listed in the
     * third-party Split panel but not confirmed by the car, so they are
     * deliberately not offered nor guessed here.
     */
    public static String driveModeName(int mode) {
        switch (mode) {
            case 0: return "СТАНДАРТ";
            case 1: return "СПОРТ";
            case 2: return "ЭКО";
            case 3: return "СНЕГ";
            case 4: return "ПЕСОК";
            case 6: return "OFF ROAD";
            default: return null;
        }
    }

    /** Modes offered by the drive-mode card: only the ones confirmed on the F7. */
    public static final int[] DRIVE_MODES = {0, 1, 2, 3, 4, 6};

    /**
     * Optimistic window for a drive-mode write: the adapter may keep returning
     * the old mode for a second or two, so its echo is ignored until the car
     * confirms. After {@link #DRIVE_MODE_ECHO_MS} the real value wins again, so
     * a rejected command visibly reverts instead of sticking.
     */
    private static final long DRIVE_MODE_ECHO_MS = 3000L;
    private volatile int requestedDriveMode = -1;
    private volatile long requestedDriveModeAt = 0L;

    /**
     * Writes {@code car.drive_setting.drive_mode} through the same
     * {@link GwmAdapter#set} path seat heating and radio use. The adapter's
     * setter (CarDriveSettingDataManager.getPropertyDataFromDriveMode) expects
     * the same bean id the getter reports. Only confirmed F7 ids (0/1/2/3/4/6)
     * are accepted; 5 and 8 have no confirmed meaning on this car.
     * Returns false when no adapter binder accepted the transaction.
     */
    public boolean requestDriveMode(int mode) {
        if (driveModeName(mode) == null) {
            return false;
        }
        requestedDriveMode = mode;
        requestedDriveModeAt = System.currentTimeMillis();
        boolean accepted = hub.set(DRIVE_MODE, String.valueOf(mode));
        if (!accepted) {
            requestedDriveMode = -1;
            return false;
        }
        state.driveMode = mode;
        notifyListeners();
        return true;
    }

    private void applyDriveMode(int reportedMode) {
        int requested = requestedDriveMode;
        if (requested >= 0 && System.currentTimeMillis() - requestedDriveModeAt < DRIVE_MODE_ECHO_MS) {
            if (reportedMode == requested) {
                requestedDriveMode = -1;
            } else {
                return; // still the pre-write value; keep the optimistic one
            }
        } else {
            requestedDriveMode = -1;
        }
        state.driveMode = reportedMode;
    }

    // Flag decoder targets; one switch keeps the almost identical branches out.
    private static final int FLAG_LOW_BEAM = 2;
    private static final int FLAG_HIGH_BEAM = 3;
    private static final int FLAG_LEFT_TURN = 4;
    private static final int FLAG_RIGHT_TURN = 5;
    private static final int FLAG_HAZARD = 6;

    /**
     * Light topics report a plain integer; any non-zero value is "on".
     * Unknown values (-1, empty) are ignored for the lamp topics so a broken
     * topic never turns a lamp off that another build reported as on.
     *
     * <p>The indicator topics are switch states, not lamp phases, so the "on"
     * time is recorded for {@link CarState#TURN_HOLD_MS}.</p>
     */
    private void applyFlag(String value, int target) {
        float raw = Parsing.firstFloat(value, Float.NaN);
        if (!Parsing.isFinite(raw) || raw < 0f) {
            return;
        }
        boolean on = raw >= 1f;
        long now = SystemClock.uptimeMillis();
        switch (target) {
            case FLAG_LOW_BEAM:
                if (!state.lowBeamKnown || state.lowBeamLightOn != on) {
                    EventJournal.record("адаптер", "ближний свет: " + value);
                }
                state.lowBeamLightOn = on;
                state.lowBeamKnown = true;
                break;
            case FLAG_HIGH_BEAM:
                state.highBeamLightOn = on;
                state.highBeamKnown = true;
                break;
            // An explicit 0 is the stalk (or the hazard switch) going back, not
            // a missed blink phase, so the hold is cleared at once: the lamp
            // stops with the next frame instead of outliving the user's action.
            // The blink phase lives in CarPanelView and is untouched here, so
            // the remaining cycle never restarts.
            case FLAG_LEFT_TURN:
                state.leftTurnLightOn = on;
                state.leftTurnKnown = true;
                state.leftTurnOnAtMs = on ? now : -1L;
                break;
            case FLAG_RIGHT_TURN:
                state.rightTurnLightOn = on;
                state.rightTurnKnown = true;
                state.rightTurnOnAtMs = on ? now : -1L;
                break;
            case FLAG_HAZARD:
                state.hazardLightsOn = on;
                state.hazardKnown = true;
                state.hazardOnAtMs = on ? now : -1L;
                break;
            default:
                break;
        }
    }

    private void notifyListeners() {
        for (Listener listener : listeners) {
            listener.onCarStateChanged(state);
        }
    }

    /**
     * GWM_DoorLockSts: 0 all locked, 1 all unlocked, 2 driver door unlocked,
     * 3 invalid. Unsupported and malformed readings clear the known state.
     */
    private void applyDoorLock(String value) {
        float raw = Parsing.firstFloat(value, Float.NaN);
        int sts = raw == 0f || raw == 1f || raw == 2f
                ? (int) raw : CarState.DOOR_LOCK_INVALID;
        state.doorLockSts = sts;
        state.doorLockKnown = sts != CarState.DOOR_LOCK_INVALID;
    }

    /** V35 sends -1001 when the exterior or cabin sensor is unavailable. */
    private static float cabinTemperature(String value) {
        float raw = Parsing.firstFloat(value, Float.NaN);
        return raw >= -80f && raw <= 100f ? raw : Float.NaN;
    }

    /** Array [FL,FR,RL,RR,hood,trunk] or an integer bitmask of the same order. */
    private void applyDoors(String value) {
        if (value != null && value.contains(",")) {
            float[] parsed = Parsing.floatArray(value);
            boolean sawAny = false;
            for (int i = 0; i < state.doorOpen.length && i < parsed.length; i++) {
                if (Parsing.isFinite(parsed[i])) {
                    state.doorOpen[i] = parsed[i] >= 1f;
                    sawAny = true;
                }
            }
            state.doorStatusKnown = sawAny;
            return;
        }
        float single = Parsing.firstFloat(value, Float.NaN);
        if (!Parsing.isFinite(single)) {
            return;
        }
        int mask = (int) single;
        for (int bit = 0; bit < state.doorOpen.length; bit++) {
            state.doorOpen[bit] = (mask & (1 << bit)) != 0;
        }
        state.doorStatusKnown = true;
    }

    /**
     * Belt warning array [FL, FR, RL, RC, RR]: 1 = seated but unbuckled, 0 =
     * buckled or empty, -1 = unknown (left unchanged). Matches the field log the
     * notification reader was calibrated against.
     */
    private void applyBelts(String value) {
        float[] parsed = Parsing.floatArray(value);
        for (int i = 0; i < state.beltUnbuckled.length && i < parsed.length; i++) {
            if (i >= 2 && rearSbrKnown[i - 2]) {
                continue;
            }
            if (Parsing.isFinite(parsed[i]) && parsed[i] >= 0f) {
                state.beltUnbuckled[i] = parsed[i] >= 1f;
            }
        }
    }

    /** Eight numbers: fl_p, fl_t, fr_p, fr_t, rl_p, rl_t, rr_p, rr_t. */
    private void applyTpms(String value) {
        float[] parsed = Parsing.floatArray(value);
        for (int wheel = 0; wheel < 4; wheel++) {
            int pressureIndex = wheel * 2;
            int tempIndex = wheel * 2 + 1;
            if (pressureIndex < parsed.length && Parsing.isFinite(parsed[pressureIndex])) {
                state.tyrePressureBar[wheel] = parsed[pressureIndex];
            }
            if (tempIndex < parsed.length && Parsing.isFinite(parsed[tempIndex])) {
                state.tyreTempC[wheel] = parsed[tempIndex];
            }
        }
    }
}
