package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Five visual themes plus an auto mode that switches between a light day theme
 * (Арктика) and a dark night theme (Полночь) by time of day, or by the car's
 * {@code backlight.daynight.state} when it is known. The chosen theme and an
 * optional accent override live in {@link SharedPreferences}; every screen
 * resolves a {@link Palette} through {@link #resolve}.
 */
public final class ThemeStore {

    private static final String PREFS = "theme";
    private static final String KEY_THEME = "theme_id";
    private static final String KEY_ACCENT = "accent_override";

    public static final String AUTO = "auto";

    public static final class Palette {
        public final String id;
        public final String name;
        public final int bg;
        public final int card;
        public final int soft;
        public final int line;
        public final int ink;
        public final int muted;
        public final int accent;
        public final boolean light;

        Palette(String id, String name, String bg, String card, String soft,
                String line, String ink, String muted, String accent, boolean light) {
            this.id = id;
            this.name = name;
            this.bg = Color.parseColor(bg);
            this.card = Color.parseColor(card);
            this.soft = Color.parseColor(soft);
            this.line = Color.parseColor(line);
            this.ink = Color.parseColor(ink);
            this.muted = Color.parseColor(muted);
            this.light = light;
            int rawAccent = Color.parseColor(accent);
            this.accent = light
                    ? ensureReadableAccent(rawAccent, this.ink, this.bg, this.card)
                    : rawAccent;
        }

        Palette withAccent(int override) {
            return new Palette(id, name,
                    hex(bg), hex(card), hex(soft), hex(line), hex(ink), hex(muted),
                    String.format("#%06X", 0xFFFFFF & override), light);
        }

        private static String hex(int color) {
            return String.format("#%06X", 0xFFFFFF & color);
        }

        /** Keep accent labels and strokes legible on both light theme surfaces. */
        private static int ensureReadableAccent(int accent, int ink, int... surfaces) {
            if (contrastAgainstAll(accent, surfaces) >= 4.5) {
                return accent;
            }
            for (int step = 1; step <= 100; step++) {
                float amount = step / 100f;
                int candidate = Color.rgb(
                        Math.round(Color.red(accent) * (1f - amount)
                                + Color.red(ink) * amount),
                        Math.round(Color.green(accent) * (1f - amount)
                                + Color.green(ink) * amount),
                        Math.round(Color.blue(accent) * (1f - amount)
                                + Color.blue(ink) * amount));
                if (contrastAgainstAll(candidate, surfaces) >= 4.5) {
                    return candidate;
                }
            }
            return ink;
        }

        private static double contrastAgainstAll(int color, int[] surfaces) {
            double least = Double.MAX_VALUE;
            for (int surface : surfaces) {
                double a = luminance(color);
                double b = luminance(surface);
                double ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
                least = Math.min(least, ratio);
            }
            return least;
        }

        private static double luminance(int color) {
            double r = linear(Color.red(color) / 255.0);
            double g = linear(Color.green(color) / 255.0);
            double b = linear(Color.blue(color) / 255.0);
            return 0.2126 * r + 0.7152 * g + 0.0722 * b;
        }

        private static double linear(double channel) {
            return channel <= 0.04045 ? channel / 12.92
                    : Math.pow((channel + 0.055) / 1.055, 2.4);
        }
    }

    public static final Map<String, Palette> THEMES = new LinkedHashMap<String, Palette>();

    static {
        THEMES.put("graphite", new Palette("graphite", "Графит",
                "#15181c", "#20252b", "#262c34", "#2b313a", "#eef2f6", "#8d9aab", "#6fb8cf", false));
        THEMES.put("champagne", new Palette("champagne", "Шампань",
                "#16130d", "#221c13", "#271f15", "#2e271a", "#f4ece0", "#a79478", "#d9b36a", false));
        THEMES.put("sport", new Palette("sport", "Спорт",
                "#120e0e", "#1e1515", "#241a1a", "#2c1f1f", "#f6ecec", "#a98d8d", "#ff4d4d", false));
        THEMES.put("arctic", new Palette("arctic", "Арктика",
                "#eef2f6", "#ffffff", "#e7edf3", "#dbe1e8", "#10202f", "#5a6b7d", "#2d8fff", true));
        THEMES.put("midnight", new Palette("midnight", "Полночь",
                "#07090c", "#121821", "#18202b", "#1d2632", "#eef2f6", "#8d9aab", "#5ab0ff", false));
        THEMES.put("forest", new Palette("forest", "Лес",
                "#0d140f", "#16211a", "#1c2b20", "#223527", "#eaf4ec", "#93a99b", "#5fcf7a", false));
    }

    private final SharedPreferences prefs;

    public ThemeStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public String selectedId() {
        return prefs.getString(KEY_THEME, AUTO);
    }

    public void setSelected(String id) {
        prefs.edit().putString(KEY_THEME, id).apply();
    }

    public int accentOverride() {
        return prefs.getInt(KEY_ACCENT, 0);
    }

    public void setAccentOverride(int color) {
        prefs.edit().putInt(KEY_ACCENT, color).apply();
    }

    public void clearAccentOverride() {
        prefs.edit().remove(KEY_ACCENT).apply();
    }

    /** Active palette for the current selection, car night flag and time. */
    public Palette resolve(CarState carState) {
        String id = selectedId();
        Palette base;
        if (AUTO.equals(id)) {
            boolean night = isNight(carState);
            base = THEMES.get(night ? "midnight" : "arctic");
        } else {
            base = THEMES.get(id);
            if (base == null) {
                base = THEMES.get("midnight");
            }
        }
        int override = accentOverride();
        return override != 0 ? base.withAccent(override) : base;
    }

    private boolean isNight(CarState carState) {
        return isNightState(carState);
    }

    /**
     * Night decision shared with the parking screen: the car's
     * {@code backlight.daynight.state} when it has ever been delivered, the
     * local clock otherwise (07:00–19:00 is day).
     */
    static boolean isNightState(CarState carState) {
        if (carState != null && carState.nightModeKnown) {
            return carState.nightMode;
        }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 7 || hour >= 19;
    }
}
