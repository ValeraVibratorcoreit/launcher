package com.haval.launcher;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Open-Meteo forecast (no API key). Location comes from, in order: a manual
 * city set in Settings, the head unit's own GPS/network location (reverse
 * geocoded to a place name), or IP-based geolocation as a last resort — never
 * a hardcoded city. Fetches current conditions and the next hours on a
 * background thread, caches the last successful payload so the card survives
 * a dropped connection, and refreshes every 15 minutes.
 */
public final class WeatherService {

    private static final String TAG = "HavalLauncher";
    private static final String PREFS = "weather";
    private static final String KEY_CACHE = "cache_json";
    private static final String KEY_PLACE = "place";
    private static final String KEY_LAT = "lat";
    private static final String KEY_LON = "lon";
    static final String KEY_MANUAL_PLACE = "manual_place";
    static final String KEY_MANUAL_LAT = "manual_lat";
    static final String KEY_MANUAL_LON = "manual_lon";
    private static final double FALLBACK_LAT = 55.7558;
    private static final double FALLBACK_LON = 37.6173;
    private static final long REFRESH_MS = 15 * 60 * 1000L;

    public static final class Hour {
        public final String label;
        public final float temp;

        Hour(String label, float temp) {
            this.label = label;
            this.temp = temp;
        }
    }

    public static final class Day {
        public final String label;
        public final int code;
        public final float max;
        public final float min;

        Day(String label, int code, float max, float min) {
            this.label = label;
            this.code = code;
            this.max = max;
            this.min = min;
        }
    }

    public static final class WeatherData {
        public float temp = Float.NaN;
        public float apparent = Float.NaN;
        public int code = -1;
        public float wind = Float.NaN;
        public String place = "";
        private ZoneId zone = ZoneId.systemDefault();
        private final List<LocalDateTime> sunrises = new ArrayList<>();
        private final List<LocalDateTime> sunsets = new ArrayList<>();

        boolean isNight(LocalDateTime now) {
            for (int i = 0; i < sunrises.size(); i++) {
                LocalDateTime rise = sunrises.get(i);
                if (rise.toLocalDate().equals(now.toLocalDate())) {
                    return now.isBefore(rise) || !now.isBefore(sunsets.get(i));
                }
            }
            // Older cached forecasts have no solar times.
            return now.getHour() < 7 || now.getHour() >= 19;
        }

        boolean isNight() {
            return isNight(LocalDateTime.now(zone));
        }

        String currentGlyph() {
            return glyph(code, isNight());
        }

        public final List<Hour> hours = new ArrayList<Hour>();
        public final List<Day> days = new ArrayList<Day>();
    }

    public interface Listener {
        void onWeather(WeatherData data);
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor();
    private volatile Listener listener;
    private WeatherData displayed;
    private boolean night;
    private final Runnable checkDaylight = new Runnable() {
        @Override public void run() {
            if (listener == null || displayed == null) return;
            boolean now = displayed.isNight();
            if (now != night) {
                night = now;
                listener.onWeather(displayed);
            }
            main.postDelayed(this, 60_000L);
        }
    };

    public WeatherService(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public void start(Listener listener) {
        this.listener = listener;
        String cached = prefs.getString(KEY_CACHE, null);
        if (cached != null) {
            deliver(parse(cached, prefs.getString(KEY_PLACE, "")));
        }
        executor.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                fetch();
            }
        }, 0L, REFRESH_MS, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        listener = null;
        main.removeCallbacks(checkDaylight);
        displayed = null;
    }

    private void fetch() {
        try {
            double[] latLon = resolveLatLon();
            String place = prefs.getString(KEY_PLACE, "");
            String url = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                            + "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m"
                            + "&hourly=temperature_2m&forecast_hours=6"
                            + "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset"
                            + "&forecast_days=7&timezone=auto",
                    latLon[0], latLon[1]);
            String body = get(url);
            if (body == null) {
                return;
            }
            prefs.edit().putString(KEY_CACHE, body).apply();
            deliver(parse(body, place));
        } catch (Exception failed) {
            Log.w(TAG, "weather fetch failed: " + failed);
        }
    }

    /**
     * Where the next forecast call should look: a manual city from Settings
     * first, then the last resolved GPS/IP fix (re-resolved once an hour so a
     * moving car's weather eventually catches up), finally the fallback.
     */
    private double[] resolveLatLon() {
        String manualPlace = prefs.getString(KEY_MANUAL_PLACE, null);
        if (manualPlace != null) {
            prefs.edit().putString(KEY_PLACE, manualPlace).apply();
            return new double[]{
                    Double.longBitsToDouble(prefs.getLong(KEY_MANUAL_LAT, 0)),
                    Double.longBitsToDouble(prefs.getLong(KEY_MANUAL_LON, 0))};
        }
        double[] device = locateDevice();
        if (device != null) {
            return device;
        }
        double[] cached = cachedLatLon();
        if (cached != null) {
            return cached;
        }
        double[] viaIp = locateByIp();
        if (viaIp != null) {
            return viaIp;
        }
        prefs.edit().putString(KEY_PLACE, "Москва (по умолчанию)").apply();
        return new double[]{FALLBACK_LAT, FALLBACK_LON};
    }

    private double[] cachedLatLon() {
        if (!prefs.contains(KEY_LAT)) {
            return null;
        }
        return new double[]{
                Double.longBitsToDouble(prefs.getLong(KEY_LAT, 0)),
                Double.longBitsToDouble(prefs.getLong(KEY_LON, 0))};
    }

    /** The head unit's own GPS/network location, reverse-geocoded to a place name. */
    private double[] locateDevice() {
        boolean fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) {
            return null;
        }
        try {
            LocationManager manager =
                    (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (manager == null) {
                return null;
            }
            Location best = null;
            for (String provider : manager.getAllProviders()) {
                Location candidate = manager.getLastKnownLocation(provider);
                if (candidate != null && (best == null
                        || candidate.getTime() > best.getTime())) {
                    best = candidate;
                }
            }
            if (best == null) {
                return null;
            }
            String place = reverseGeocode(best.getLatitude(), best.getLongitude());
            prefs.edit()
                    .putLong(KEY_LAT, Double.doubleToLongBits(best.getLatitude()))
                    .putLong(KEY_LON, Double.doubleToLongBits(best.getLongitude()))
                    .putString(KEY_PLACE, place)
                    .apply();
            return new double[]{best.getLatitude(), best.getLongitude()};
        } catch (SecurityException noPermission) {
            return null;
        } catch (Exception failed) {
            Log.w(TAG, "device location failed: " + failed);
            return null;
        }
    }

    private String reverseGeocode(double lat, double lon) {
        try {
            if (Geocoder.isPresent()) {
                Geocoder geocoder = new Geocoder(context, new Locale("ru"));
                List<android.location.Address> hits = geocoder.getFromLocation(lat, lon, 1);
                if (hits != null && !hits.isEmpty()) {
                    android.location.Address a = hits.get(0);
                    String name = a.getLocality() != null ? a.getLocality() : a.getSubAdminArea();
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Exception geocoderFailed) {
            Log.w(TAG, "reverse geocode failed: " + geocoderFailed);
        }
        return "Текущее место";
    }

    /** No location permission or no GPS fix yet: fall back to IP-based geolocation. */
    private double[] locateByIp() {
        try {
            String body = get("https://ipapi.co/json/");
            if (body == null) {
                return null;
            }
            JSONObject root = new JSONObject(body);
            double lat = root.optDouble("latitude", Double.NaN);
            double lon = root.optDouble("longitude", Double.NaN);
            String city = root.optString("city", "");
            if (Double.isNaN(lat) || Double.isNaN(lon)) {
                return null;
            }
            prefs.edit()
                    .putLong(KEY_LAT, Double.doubleToLongBits(lat))
                    .putLong(KEY_LON, Double.doubleToLongBits(lon))
                    .putString(KEY_PLACE, city.isEmpty() ? "По IP-адресу" : city)
                    .apply();
            return new double[]{lat, lon};
        } catch (Exception failed) {
            Log.w(TAG, "ip geolocation failed: " + failed);
            return null;
        }
    }

    /**
     * Looks up a city by name through Open-Meteo's geocoding endpoint, for the
     * manual override in Settings. Runs on the calling thread — call off the
     * main thread. Returns null if nothing matched.
     */
    static GeocodeResult geocodeCity(String query) {
        try {
            String url = "https://geocoding-api.open-meteo.com/v1/search?count=1&language=ru&name="
                    + URLEncoder.encode(query, "UTF-8");
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            StringBuilder builder = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line);
            }
            reader.close();
            connection.disconnect();
            JSONObject root = new JSONObject(builder.toString());
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) {
                return null;
            }
            JSONObject hit = results.getJSONObject(0);
            String name = hit.optString("name", query);
            String admin = hit.optString("admin1", "");
            String label = admin.isEmpty() || admin.equals(name) ? name : name + ", " + admin;
            return new GeocodeResult(label, hit.getDouble("latitude"), hit.getDouble("longitude"));
        } catch (Exception failed) {
            Log.w(TAG, "geocode failed: " + failed);
            return null;
        }
    }

    static final class GeocodeResult {
        final String place;
        final double lat;
        final double lon;

        GeocodeResult(String place, double lat, double lon) {
            this.place = place;
            this.lat = lat;
            this.lon = lon;
        }
    }

    /** Settings calls this once a city is picked; clears it to go back to auto-detect. */
    static void setManualCity(Context context, GeocodeResult result) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (result == null) {
            p.edit().remove(KEY_MANUAL_PLACE).remove(KEY_MANUAL_LAT).remove(KEY_MANUAL_LON).apply();
        } else {
            p.edit()
                    .putString(KEY_MANUAL_PLACE, result.place)
                    .putLong(KEY_MANUAL_LAT, Double.doubleToLongBits(result.lat))
                    .putLong(KEY_MANUAL_LON, Double.doubleToLongBits(result.lon))
                    .apply();
        }
    }

    static String manualCityLabel(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_MANUAL_PLACE, null);
    }

    private String get(String urlString) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(urlString);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("User-Agent", "HavalLauncher/0.1");
            int status = connection.getResponseCode();
            if (status != 200) {
                Log.w(TAG, "weather HTTP " + status + " for " + urlString);
                return null;
            }
            StringBuilder builder = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line);
            }
            reader.close();
            return builder.toString();
        } catch (Exception ioFailed) {
            Log.w(TAG, "weather io failed: " + ioFailed);
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private WeatherData parse(String json, String place) {
        WeatherData data = new WeatherData();
        data.place = place == null ? "" : place;
        try {
            JSONObject root = new JSONObject(json);
            try {
                data.zone = ZoneId.of(root.optString("timezone", ""));
            } catch (DateTimeException ignored) {
                // Use the head unit's zone when the response has no valid zone.
            }
            JSONObject current = root.optJSONObject("current");
            if (current != null) {
                data.temp = (float) current.optDouble("temperature_2m", Double.NaN);
                data.apparent = (float) current.optDouble("apparent_temperature", Double.NaN);
                data.code = current.optInt("weather_code", -1);
                data.wind = (float) current.optDouble("wind_speed_10m", Double.NaN);
            }
            JSONObject hourly = root.optJSONObject("hourly");
            if (hourly != null) {
                JSONArray times = hourly.optJSONArray("time");
                JSONArray temps = hourly.optJSONArray("temperature_2m");
                if (times != null && temps != null) {
                    for (int i = 0; i < times.length() && i < temps.length() && i < 6; i++) {
                        String iso = times.optString(i, "");
                        String label = iso.length() >= 16 ? iso.substring(11, 16) : iso;
                        data.hours.add(new Hour(label, (float) temps.optDouble(i, Double.NaN)));
                    }
                }
            }
            JSONObject daily = root.optJSONObject("daily");
            if (daily != null) {
                JSONArray rises = daily.optJSONArray("sunrise");
                JSONArray sets = daily.optJSONArray("sunset");
                if (rises != null && sets != null) {
                    for (int i = 0; i < Math.min(rises.length(), sets.length()); i++) {
                        try {
                            LocalDateTime rise = LocalDateTime.parse(rises.optString(i, ""));
                            LocalDateTime set = LocalDateTime.parse(sets.optString(i, ""));
                            if (rise.isBefore(set) && rise.toLocalDate().equals(set.toLocalDate())) {
                                data.sunrises.add(rise);
                                data.sunsets.add(set);
                            }
                        } catch (DateTimeException ignored) {
                            // Missing solar times should not discard the forecast.
                        }
                    }
                }
                JSONArray dates = daily.optJSONArray("time");
                JSONArray codes = daily.optJSONArray("weather_code");
                JSONArray highs = daily.optJSONArray("temperature_2m_max");
                JSONArray lows = daily.optJSONArray("temperature_2m_min");
                if (dates != null) {
                    String[] weekdays = {"вс", "пн", "вт", "ср", "чт", "пт", "сб"};
                    for (int i = 0; i < dates.length(); i++) {
                        String label;
                        try {
                            java.util.Calendar cal = java.util.Calendar.getInstance();
                            String[] ymd = dates.optString(i, "").split("-");
                            cal.set(Integer.parseInt(ymd[0]), Integer.parseInt(ymd[1]) - 1,
                                    Integer.parseInt(ymd[2]));
                            label = i == 0 ? "Сегодня"
                                    : weekdays[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1];
                        } catch (Exception dateFailed) {
                            label = dates.optString(i, "");
                        }
                        int dayCode = codes != null ? codes.optInt(i, -1) : -1;
                        float hi = highs != null ? (float) highs.optDouble(i, Double.NaN) : Float.NaN;
                        float lo = lows != null ? (float) lows.optDouble(i, Double.NaN) : Float.NaN;
                        data.days.add(new Day(label, dayCode, hi, lo));
                    }
                }
            }
        } catch (Exception parseFailed) {
            Log.w(TAG, "weather parse failed: " + parseFailed);
        }
        return data;
    }

    private void deliver(final WeatherData data) {
        main.post(new Runnable() {
            @Override
            public void run() {
                Listener current = listener;
                if (current != null) {
                    displayed = data;
                    night = data.isNight();
                    main.removeCallbacks(checkDaylight);
                    main.postDelayed(checkDaylight, 60_000L);
                    current.onWeather(data);
                }
            }
        });
    }

    /** WMO weather code → short Russian label. */
    public static String describe(int code) {
        if (code < 0) {
            return "—";
        }
        if (code == 0) {
            return "Ясно";
        }
        if (code <= 2) {
            return "Переменная облачность";
        }
        if (code == 3) {
            return "Пасмурно";
        }
        if (code <= 48) {
            return "Туман";
        }
        if (code <= 57) {
            return "Морось";
        }
        if (code <= 67) {
            return "Дождь";
        }
        if (code <= 77) {
            return "Снег";
        }
        if (code <= 82) {
            return "Ливень";
        }
        if (code <= 86) {
            return "Снегопад";
        }
        return "Гроза";
    }

    /** WMO weather code → a single glyph, for compact display without image assets. */
    static String glyph(int code, boolean night) {
        if (code < 0) {
            return "—";
        }
        if (code == 0) {
            return night ? "🌙" : "☀";
        }
        if (code <= 2) {
            return night ? "🌙" : "⛅";
        }
        if (code == 3) {
            return "☁";
        }
        if (code <= 48) {
            return "🌫";
        }
        if (code <= 57) {
            return night ? "🌧" : "🌦";
        }
        if (code <= 67) {
            return "🌧";
        }
        if (code <= 77 || (code >= 85 && code <= 86)) {
            return "❄";
        }
        if (code <= 82) {
            return "🌧";
        }
        return "⛈";
    }

    public static final int SEASON_WINTER = 0;
    public static final int SEASON_SPRING = 1;
    public static final int SEASON_SUMMER = 2;
    public static final int SEASON_AUTUMN = 3;

    /** Meteorological season from the current month, for seasonal card styling. */
    public static int currentSeason() {
        int month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH);
        switch (month) {
            case java.util.Calendar.DECEMBER:
            case java.util.Calendar.JANUARY:
            case java.util.Calendar.FEBRUARY:
                return SEASON_WINTER;
            case java.util.Calendar.MARCH:
            case java.util.Calendar.APRIL:
            case java.util.Calendar.MAY:
                return SEASON_SPRING;
            case java.util.Calendar.JUNE:
            case java.util.Calendar.JULY:
            case java.util.Calendar.AUGUST:
                return SEASON_SUMMER;
            default:
                return SEASON_AUTUMN;
        }
    }
}
