package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Test overrides for vehicle visuals on a phone, where no {@code gwm_adapter}
 * exists. Mirrors {@link ScreensaverConfig}: one preferences store, written by
 * debug intent extras, read only by the home screen when composing the CAR
 * card's lamps. A real reported value always wins over an override, so a
 * forgotten flag can never paint a false lamp state on a running car.
 *
 * <ul>
 *   <li>{@code --ez debug_low_beam true}, {@code debug_high_beam true},
 *       {@code debug_left_turn true}, {@code debug_right_turn true},
 *       {@code debug_hazard true}</li>
 *   <li>{@code --ei debug_drive_mode 1}</li>
 *   <li>{@code --ez debug_doors_open true}, {@code --ez debug_door_unlocked true}
 *       for the door-lock badge on the car card</li>
 *   <li>{@code --ez debug_clear true} resets everything</li>
 * </ul>
 */
final class CarVisualDebug {

    private static final String PREFS = "car_visual_debug";
    private static final String KEY_LOW_BEAM = "low_beam";
    private static final String KEY_HIGH_BEAM = "high_beam";
    private static final String KEY_LEFT_TURN = "left_turn";
    private static final String KEY_RIGHT_TURN = "right_turn";
    private static final String KEY_HAZARD = "hazard";
    private static final String KEY_DRIVE_MODE = "drive_mode";
    private static final String KEY_DOORS_OPEN = "doors_open";
    private static final String KEY_DOOR_UNLOCKED = "door_unlocked";

    private CarVisualDebug() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean lowBeam(Context context) {
        return prefs(context).getBoolean(KEY_LOW_BEAM, false);
    }

    static boolean highBeam(Context context) {
        return prefs(context).getBoolean(KEY_HIGH_BEAM, false);
    }

    static boolean leftTurn(Context context) {
        return prefs(context).getBoolean(KEY_LEFT_TURN, false);
    }

    static boolean rightTurn(Context context) {
        return prefs(context).getBoolean(KEY_RIGHT_TURN, false);
    }

    static boolean hazard(Context context) {
        return prefs(context).getBoolean(KEY_HAZARD, false);
    }

    /** Debug drive-mode id; negative = not set. */
    static int driveMode(Context context) {
        return prefs(context).getInt(KEY_DRIVE_MODE, -1);
    }

    static boolean doorsOpen(Context context) {
        return prefs(context).getBoolean(KEY_DOORS_OPEN, false);
    }

    static boolean doorUnlocked(Context context) {
        return prefs(context).getBoolean(KEY_DOOR_UNLOCKED, false);
    }

    static void setLowBeam(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_LOW_BEAM, on).apply();
    }

    static void setHighBeam(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_HIGH_BEAM, on).apply();
    }

    static void setLeftTurn(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_LEFT_TURN, on).apply();
    }

    static void setRightTurn(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_RIGHT_TURN, on).apply();
    }

    static void setHazard(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_HAZARD, on).apply();
    }

    static void setDriveMode(Context context, int mode) {
        prefs(context).edit().putInt(KEY_DRIVE_MODE, mode).apply();
    }

    static void setDoorsOpen(Context context, boolean open) {
        prefs(context).edit().putBoolean(KEY_DOORS_OPEN, open).apply();
    }

    static void setDoorUnlocked(Context context, boolean unlocked) {
        prefs(context).edit().putBoolean(KEY_DOOR_UNLOCKED, unlocked).apply();
    }

    static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }
}
