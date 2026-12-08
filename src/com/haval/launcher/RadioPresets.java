package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

/** Ten local slots per band, with an explicit empty state to hide a stock preset. */
final class RadioPresets {

    static final int SLOTS = 10;
    static final int SLOTS_PER_ROW = 5;

    private static final String PREFS = "radio_presets";

    private final SharedPreferences prefs;

    RadioPresets(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Stored frequency in kHz, or -1 for an empty slot. */
    int frequency(int band, int slot) {
        if (!valid(slot)) {
            return -1;
        }
        return prefs.getInt(key(band, slot, "freq"), -1);
    }

    /** RDS name captured at save time, or "". */
    String name(int band, int slot) {
        if (!valid(slot)) {
            return "";
        }
        return prefs.getString(key(band, slot, "name"), "");
    }

    void save(int band, int slot, int freqKhz, String name) {
        if (!valid(slot) || freqKhz <= 0) {
            return;
        }
        prefs.edit()
                .putInt(key(band, slot, "freq"), freqKhz)
                .putString(key(band, slot, "name"), name == null ? "" : name.trim())
                .apply();
    }

    boolean isCleared(int band, int slot) {
        return frequency(band, slot) == 0;
    }

    void clear(int band, int slot) {
        if (valid(slot)) {
            prefs.edit().putInt(key(band, slot, "freq"), 0)
                    .remove(key(band, slot, "name")).apply();
        }
    }

    private static boolean valid(int slot) {
        return slot >= 1 && slot <= SLOTS;
    }

    private static String key(int band, int slot, String field) {
        return (band == RadioController.BAND_AM ? "am_" : "fm_") + slot + "_" + field;
    }
}
