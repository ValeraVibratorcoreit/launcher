package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Five local radio preset slots per band, owned by the launcher.
 *
 * <p>The V35 adapter exposes confirmed preset setters
 * ({@code sys.radio.favorite_cur_station_action} / {@code favorite_station_action},
 * dispatched to {@code SysRadioAdapter.storePreset}) and republishes
 * {@code sys.radio.fm_favorites_station_list}. The car's legacy list on this
 * build is empty ({@code [-1,...]}) while the RDS list is populated, so the
 * buttons must not depend on it: a long press always writes here first, then
 * tries the car as a best-effort sync.</p>
 */
final class RadioPresets {

    static final int SLOTS = 5;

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

    /**
     * Puts a slot back to a previous state, or clears it when {@code freqKhz}
     * is not positive. Used to roll back an optimistic save whose car write was
     * rejected, so the button never shows a preset the head unit refused.
     */
    void restore(int band, int slot, int freqKhz, String name) {
        if (!valid(slot)) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        if (freqKhz > 0) {
            editor.putInt(key(band, slot, "freq"), freqKhz)
                    .putString(key(band, slot, "name"), name == null ? "" : name.trim());
        } else {
            editor.remove(key(band, slot, "freq")).remove(key(band, slot, "name"));
        }
        editor.apply();
    }

    void clear(int band, int slot) {
        restore(band, slot, -1, "");
    }

    private static boolean valid(int slot) {
        return slot >= 1 && slot <= SLOTS;
    }

    private static String key(int band, int slot, String field) {
        return (band == RadioController.BAND_AM ? "am_" : "fm_") + slot + "_" + field;
    }
}
