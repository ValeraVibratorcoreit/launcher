package com.haval.launcher;


import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;

/**
 * Reads the built-in Haval radio over the shared adapter and drives it through
 * {@code sys.radio.play_control_action} / {@code cur_channel_info}, exactly the
 * verbs RadioBridge proved. Shows RDS PS/RT from {@code rds_cur_channel_info}
 * when the firmware publishes it, otherwise the bare frequency.
 */
public final class RadioController implements GwmAdapter.TopicListener {

    public static final String CUR_CHANNEL = "sys.radio.cur_channel_info";
    public static final String RDS_CUR = "sys.radio.rds_cur_channel_info";
    public static final String PLAY_STATE = "sys.radio.play_state";
    public static final String PLAY_ACTION = "sys.radio.play_control_action";
    // Presets: RDS JSON lists (new API) and legacy int arrays of kHz (old API).
    public static final String RDS_FM_FAV = "sys.radio.rds_fm_favorite_station_list";
    public static final String RDS_AM_FAV = "sys.radio.rds_am_favorite_station_list";
    public static final String FM_FAV = "sys.radio.fm_favorites_station_list";
    public static final String AM_FAV = "sys.radio.am_favorites_station_list";
    // Stations found by the tuner's scan (same two formats).
    public static final String RDS_FM_VALID = "sys.radio.rds_fm_valid_station_list";
    public static final String RDS_AM_VALID = "sys.radio.rds_am_valid_station_list";
    public static final String FM_VALID = "sys.radio.fm_valid_station_list";
    public static final String AM_VALID = "sys.radio.am_valid_station_list";
    // Preset writes: [band,index,action] for the current station, or with a freq.
    public static final String FAV_CUR_ACTION = "sys.radio.favorite_cur_station_action";
    public static final String FAV_ACTION = "sys.radio.favorite_station_action";

    public static final int BAND_FM = 0;
    public static final int BAND_AM = 1;

    public static final int ACTION_PAUSE = 0;
    public static final int ACTION_PLAY = 1;
    public static final int ACTION_BAND_FM = 2;
    public static final int ACTION_BAND_AM = 3;
    public static final int ACTION_SEEK_UP = 7;
    public static final int ACTION_SEEK_DOWN = 8;

    public static final List<String> TOPICS = Arrays.asList(CUR_CHANNEL, RDS_CUR, PLAY_STATE,
            RDS_FM_FAV, RDS_AM_FAV, FM_FAV, AM_FAV,
            RDS_FM_VALID, RDS_AM_VALID, FM_VALID, AM_VALID);

    /** One station (preset slot or scan result); {@code ps} may be empty. */
    public static final class Preset {
        public final int freqKhz;
        public final String ps;
        /** Preset slot, 1-based; 0 for a scan result. */
        public final int index;

        Preset(int freqKhz, String ps, int index) {
            this.freqKhz = freqKhz;
            this.ps = ps == null ? "" : ps.trim();
            this.index = index;
        }

        public String label(int band) {
            return formatFreq(band, freqKhz);
        }
    }

    public static String formatFreq(int band, int freqKhz) {
        if (freqKhz <= 0) {
            return "—";
        }
        return band == BAND_AM ? String.valueOf(freqKhz)
                : String.format(java.util.Locale.US, "%.1f", freqKhz / 1000f).replace('.', ',');
    }

    /** Which list a topic feeds: [isPreset, isAm, isRds]. */
    private static boolean[] kind(String id) {
        if (RDS_FM_FAV.equals(id)) return new boolean[]{true, false, true};
        if (FM_FAV.equals(id)) return new boolean[]{true, false, false};
        if (RDS_AM_FAV.equals(id)) return new boolean[]{true, true, true};
        if (AM_FAV.equals(id)) return new boolean[]{true, true, false};
        if (RDS_FM_VALID.equals(id)) return new boolean[]{false, false, true};
        if (FM_VALID.equals(id)) return new boolean[]{false, false, false};
        if (RDS_AM_VALID.equals(id)) return new boolean[]{false, true, true};
        if (AM_VALID.equals(id)) return new boolean[]{false, true, false};
        return null;
    }

    public static final class RadioInfo {
        public volatile int band = BAND_FM;
        public volatile int freqKhz = -1;
        public volatile String ps = "";
        public volatile String rt = "";
        public volatile boolean playing;
        public volatile boolean present = false;
        // [preset/valid][fm/am]; RDS lists win over legacy ones when both exist.
        @SuppressWarnings("unchecked")
        final List<Preset>[][] lists = new List[][]{
                {java.util.Collections.<Preset>emptyList(), java.util.Collections.<Preset>emptyList()},
                {java.util.Collections.<Preset>emptyList(), java.util.Collections.<Preset>emptyList()}};
        final boolean[][] fromRds = new boolean[2][2];

        public List<Preset> presets() {
            return lists[0][band == BAND_AM ? 1 : 0];
        }

        /** Scan results for the current band. */
        public List<Preset> stations() {
            return lists[1][band == BAND_AM ? 1 : 0];
        }

        public String frequencyLabel() {
            return formatFreq(band, freqKhz);
        }

        /** "FM · 103,7 МГц" — band, frequency and unit, for the wave line. */
        public String waveLabel() {
            String unit = band == BAND_AM ? "кГц" : "МГц";
            return (band == BAND_AM ? "AM" : "FM") + " · " + frequencyLabel() + " " + unit;
        }

        /** RDS name of a frequency, from the live station or any list that knows it. */
        public String nameOf(int freq) {
            if (freq == freqKhz && ps != null && !ps.trim().isEmpty()) {
                return ps.trim();
            }
            for (List<Preset>[] byKind : lists) {
                for (List<Preset> list : byKind) {
                    for (Preset p : list) {
                        if (p.freqKhz == freq && !p.ps.isEmpty()) {
                            return p.ps;
                        }
                    }
                }
            }
            return "";
        }
    }

    public interface Listener {
        void onRadio(RadioInfo info);
    }

    private final CarHub hub;
    private final RadioInfo info = new RadioInfo();
    private final List<Listener> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<Listener>();
    private final android.os.Handler main =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile long lastUserActionMs;

    private final RadioAudio audio;
    private boolean starting;
    private boolean resume;
    private boolean returning;
    private final Runnable monitor = this::syncAudio;
    private final Runnable wake = this::kickAudio;
    private final Runnable play = this::finishPlay;

    RadioController(CarHub hub, android.content.Context app) {
        this.hub = hub;
        audio = new RadioAudio(app, main, this);
        hub.addTopics(TOPICS);
        hub.addListener(this);
    }

    public RadioInfo info() {
        return info;
    }

    /** When the user last changed the station from this app (for event filtering). */
    public long lastUserActionMs() {
        return lastUserActionMs;
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
        listener.onRadio(info);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void fire() {
        for (Listener l : listeners) {
            l.onRadio(info);
        }
    }

    @Override
    public void onTopic(String id, String value) {
        if (IgnitionMonitor.POWER_MODE.equals(id) && Parsing.firstFloat(value, -1) == 0f) {
            main.post(() -> {
                if (resume || starting) {
                    cancelStart();
                    resume = false;
                    syncAudio();
                    fire();
                }
            });
        }
        if (!TOPICS.contains(id)) {
            return;
        }
        if (CUR_CHANNEL.equals(id)) {
            float[] parsed = Parsing.floatArray(value);
            if (parsed.length >= 2) {
                if (Parsing.isFinite(parsed[0])) {
                    info.freqKhz = Math.round(parsed[0]);
                }
                if (Parsing.isFinite(parsed[1])) {
                    info.band = Math.round(parsed[1]);
                }
                info.present = true;
            }
        } else if (RDS_CUR.equals(id)) {
            applyRds(value);
        } else if (PLAY_STATE.equals(id)) {
            float state = Parsing.firstFloat(value, Float.NaN);
            if (state == 0f || state == 1f) {
                main.post(() -> {
                    info.playing = state == 1f;
                    syncAudio();
                    fire();
                });
            }
            return;
        } else {
            boolean[] k = kind(id);
            if (k != null) {
                int which = k[0] ? 0 : 1;
                int band = k[1] ? 1 : 0;
                List<Preset> parsed = parsePresets(value, k[0]);
                // An empty RDS list must not wipe a populated legacy list (the
                // hub only re-delivers a topic when its value changes).
                if (k[2] ? !parsed.isEmpty() : !info.fromRds[which][band]) {
                    info.lists[which][band] = parsed;
                    info.fromRds[which][band] = k[2];
                }
            }
        }
        fire();
    }

    /**
     * Accepts a JSON array of station objects (presets sorted by {@code index}),
     * a plain {@code [freq,...]} array, or junk (→ empty). Zero / negative slots
     * are empty preset cells and are skipped.
     */
    static List<Preset> parsePresets(String value, boolean presets) {
        List<Preset> out = new java.util.ArrayList<Preset>();
        if (value == null) {
            return out;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("[") && trimmed.contains("{")) {
            try {
                org.json.JSONArray array = new org.json.JSONArray(trimmed);
                boolean zeroBased = false;
                if (presets) {
                    for (int i = 0; i < array.length(); i++) {
                        JSONObject item = array.optJSONObject(i);
                        if (item != null && item.optInt("index", -1) == 0) {
                            zeroBased = true;
                            break;
                        }
                    }
                }
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    int freq = item.optInt("freq", 0);
                    if (freq > 0) {
                        int slot = presets
                                ? item.optInt("index", zeroBased ? i : i + 1) + (zeroBased ? 1 : 0)
                                : 0;
                        if (!presets || slot > 0) {
                            out.add(new Preset(freq, item.optString("ps", ""), slot));
                        }
                    }
                }
            } catch (Exception malformed) {
                return new java.util.ArrayList<Preset>();
            }
            if (presets) {
                java.util.Collections.sort(out, (a, b) -> Integer.compare(a.index, b.index));
            } else {
                java.util.Collections.sort(out, (a, b) -> Integer.compare(a.freqKhz, b.freqKhz));
            }
            return out;
        }
        float[] values = Parsing.floatArray(trimmed);
        for (int i = 0; i < values.length; i++) {
            float f = values[i];
            if (Parsing.isFinite(f) && f > 0f) {
                out.add(new Preset(Math.round(f), "", presets ? i + 1 : 0));
            }
        }
        if (!presets) {
            java.util.Collections.sort(out, (a, b) -> Integer.compare(a.freqKhz, b.freqKhz));
        }
        return out;
    }

    private void applyRds(String value) {
        if (value == null || !value.trim().startsWith("{")) {
            return;
        }
        try {
            JSONObject json = new JSONObject(value);
            info.ps = json.optString("ps", info.ps);
            info.rt = json.optString("rt", info.rt);
            if (json.has("freq")) {
                info.freqKhz = json.optInt("freq", info.freqKhz);
            }
            if (json.has("band")) {
                info.band = json.optInt("band", info.band);
            }
            info.present = true;
        } catch (Exception ignored) {
            // Leave previous values; a malformed RDS frame is not fatal.
        }
    }

    // ---- verbs (write through the V35 override path) -----------------------

    private void cancelStart() {
        main.removeCallbacks(wake);
        main.removeCallbacks(play);
        starting = returning = false;
    }

    private boolean pause() {
        if (!hub.set(PLAY_ACTION, String.valueOf(ACTION_PAUSE))) {
            EventJournal.record("радио", "ГУ не приняло паузу");
            return false;
        }
        info.playing = false;
        return true;
    }

    // While paused the factory tuner can lose focus without another change
    // in PLAY_STATE. Don't restart over a player selected during that gap.
    void onOtherPlayerStarted() {
        if (!resume && !returning) return;
        cancelStart();
        resume = false;
        syncAudio();
        fire();
        EventJournal.record("радио", "Другой плеер активен, автовозврат отменён");
    }

    void stopForFocusLoss() {
        cancelStart();
        resume = false;
        if (info.playing) pause();
        fire();
        EventJournal.record("радио", "Смена источника, автовозврат отменён");
    }

    // Only the main thread touches pending commands. Android 9 has no
    // mode-change listener, so sample call mode while the tuner is active.
    void syncAudio() {
        main.removeCallbacks(monitor);
        if (!info.playing && !starting && !resume) {
            audio.release();
            return;
        }
        if (audio.check()) {
            if (starting) resume = true;
            cancelStart();
            if (info.playing && pause()) {
                resume = true;
                fire();
            }
        } else if (resume && !returning) {
            // Bridge gaps between ringing, conversation, recognition and TTS.
            returning = starting = true;
            main.postDelayed(wake, 700);
        }
        main.postDelayed(monitor, 350);
    }

    public boolean playPause() {
        if (info.playing || starting || resume) {
            cancelStart();
            resume = false;
            boolean ok = !info.playing || pause();
            syncAudio();
            fire();
            return ok;
        }
        if (!audio.request()) return false;
        kickAudio();
        fire();
        return true;
    }

    boolean playRequested() {
        return info.playing || starting || resume;
    }

    public boolean seekUp() {
        return seek(ACTION_SEEK_UP);
    }

    public boolean seekDown() {
        return seek(ACTION_SEEK_DOWN);
    }

    private boolean seek(int action) {
        if (!audio.request()) return false;
        lastUserActionMs = System.currentTimeMillis();
        clearStation();
        boolean ok = hub.set(PLAY_ACTION, String.valueOf(action));
        if (ok) resumeAfterSeek(); else syncAudio();
        return ok;
    }

    /**
     * Drops the current station's RDS name/text so the previous station's label
     * does not linger on the new frequency until fresh RDS arrives.
     */
    private void clearStation() {
        info.ps = "";
        info.rt = "";
        fire();
    }

    /** After a seek the new frequency is tuned but silent; wake the audio. */
    private void resumeAfterSeek() {
        cancelStart();
        starting = true;
        resume = false;
        main.postDelayed(wake, 350);
        syncAudio();
        fire();
    }

    /** Pause then play, spaced out: the only sequence that routes radio audio here. */
    private void kickAudio() {
        // Keep the origin through the final 300 ms before PLAY.
        boolean autoReturn = returning;
        cancelStart();
        returning = autoReturn;
        starting = true;
        if (audio.check()) {
            syncAudio();
            return;
        }
        resume = false;
        hub.set(PLAY_ACTION, String.valueOf(ACTION_PAUSE));
        main.postDelayed(play, 300);
        syncAudio();
    }

    private void finishPlay() {
        if (audio.check()) {
            syncAudio();
            return;
        }
        starting = returning = false;
        info.playing = hub.set(PLAY_ACTION, String.valueOf(ACTION_PLAY));
        if (!info.playing) EventJournal.record("радио", "ГУ не приняло включение");
        syncAudio();
        fire();
    }

    public boolean toggleBand() {
        if (audio.check()) return false;
        lastUserActionMs = System.currentTimeMillis();
        clearStation();
        int action = info.band == BAND_AM ? ACTION_BAND_FM : ACTION_BAND_AM;
        return hub.set(PLAY_ACTION, String.valueOf(action));
    }

    /** Tunes straight to a frequency, then wakes the audio like a seek. */
    public boolean tune(int freqKhz) {
        if (!audio.request()) return false;
        lastUserActionMs = System.currentTimeMillis();
        clearStation();
        boolean ok = hub.set(CUR_CHANNEL, "[" + freqKhz + "," + info.band + ",0,0]");
        if (ok) {
            info.freqKhz = freqKhz;
        }
        if (ok) resumeAfterSeek(); else syncAudio();
        return ok;
    }

    /** Next empty preset slot (1-based) for the current band. */
    public int nextFreeSlot() {
        int max = 0;
        for (Preset p : info.presets()) {
            max = Math.max(max, p.index);
        }
        return max + 1;
    }

    /** Stores the station now playing into {@code slot}; the adapter republishes the list. */
    public boolean saveCurrentTo(int slot) {
        return hub.set(FAV_CUR_ACTION, "[" + info.band + "," + slot + ",1]");
    }

    /** Stores a given frequency into {@code slot} of the current band. */
    public boolean saveFreqTo(int slot, int freqKhz) {
        return saveFreqTo(info.band, slot, freqKhz);
    }

    /**
     * Stores a frequency into an explicit band's slot. The dialog knows the
     * band it was opened with, which may differ from the live one if the user
     * switched bands underneath; the car action carries the band anyway.
     */
    public boolean saveFreqTo(int band, int slot, int freqKhz) {
        if (freqKhz <= 0) {
            return false;
        }
        return hub.set(FAV_ACTION, "[" + band + "," + slot + "," + freqKhz + ",1]");
    }

    public boolean removePreset(Preset preset) {
        return removePreset(info.band, preset.index, preset.freqKhz);
    }

    /** Removes one slot of an explicit band (the preset dialog freezes the band). */
    public boolean removePreset(int band, int slot, int freqKhz) {
        if (slot <= 0 || freqKhz <= 0) {
            return false;
        }
        return hub.set(FAV_ACTION, "[" + band + "," + slot + "," + freqKhz + ",0]");
    }

    public Preset presetFor(int freqKhz) {
        for (Preset p : info.presets()) {
            if (p.freqKhz == freqKhz) {
                return p;
            }
        }
        return null;
    }
}
