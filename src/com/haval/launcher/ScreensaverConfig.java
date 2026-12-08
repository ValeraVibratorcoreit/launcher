package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Preferences for the parking screen ("заставка на стоянке"). Kept out of
 * {@link HomeActivity} so the settings screen and the debug intent extras use
 * one clamped source of truth.
 *
 * <p>{@code debug_parked} only fills in for a missing vehicle-speed topic: when
 * the car reports a speed it always wins, so leaving the debug flag on can never
 * paint the screen over a moving car.
 */
final class ScreensaverConfig {

    private static final String PREFS = "screensaver";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_TIMEOUT_MIN = "timeout_min";
    private static final String KEY_DEBUG_PARKED = "debug_parked";

    static final int DEFAULT_TIMEOUT_MIN = 5;
    static final int MIN_TIMEOUT_MIN = 1;
    static final int MAX_TIMEOUT_MIN = 60;

    private ScreensaverConfig() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    static int timeoutMinutes(Context context) {
        int minutes = prefs(context).getInt(KEY_TIMEOUT_MIN, DEFAULT_TIMEOUT_MIN);
        return Math.max(MIN_TIMEOUT_MIN, Math.min(MAX_TIMEOUT_MIN, minutes));
    }

    static void setTimeoutMinutes(Context context, int minutes) {
        int clamped = Math.max(MIN_TIMEOUT_MIN, Math.min(MAX_TIMEOUT_MIN, minutes));
        prefs(context).edit().putInt(KEY_TIMEOUT_MIN, clamped).apply();
    }

    static boolean debugParked(Context context) {
        return prefs(context).getBoolean(KEY_DEBUG_PARKED, false);
    }

    static void setDebugParked(Context context, boolean parked) {
        prefs(context).edit().putBoolean(KEY_DEBUG_PARKED, parked).apply();
    }
}
