package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;

/** Learns steering-wheel buttons from the V35 adapter's [button, action] events. */
public final class WheelKeys implements GwmAdapter.TopicListener {

    public static final String TOPIC = "sys.other.keyevent_notify";
    private static final String PREFS = "wheel_keys";
    private static final long SYSTEM_GRACE_MS = 700L;
    private static final int PRESS = 0;
    private static final int RELEASE = 1;
    private static final int CANCEL = 4;
    /** Drive-mode selector hold — never treated as a media key. */
    private static final int DRIVE_MODE_BUTTON = 2006;

    public interface LearnListener {
        void onButton(int button);
    }

    private final SharedPreferences prefs;
    private final Car car;
    private final Context app;
    private volatile LearnListener learner;
    private volatile int lastButton = -1;

    WheelKeys(Context context, Car car) {
        this.app = context.getApplicationContext();
        this.prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.car = car;
        car.hub.addTopics(Collections.singletonList(TOPIC));
        car.hub.addListener(this);
    }

    public boolean enabled() {
        return prefs.getBoolean("enabled", true);
    }

    public void setEnabled(boolean on) {
        prefs.edit().putBoolean("enabled", on).apply();
    }

    /** Learned button id for next (true) / previous (false); -1 = not learned. */
    public int button(boolean next) {
        return prefs.getInt(next ? "next" : "prev", -1);
    }

    public void setButton(boolean next, int id) {
        prefs.edit().putInt(next ? "next" : "prev", id).apply();
    }

    public int homeButton() {
        return prefs.getInt("home", -1);
    }

    public void setHomeButton(int id) {
        prefs.edit().putInt("home", id).apply();
        WheelKeyService.sync(app, id);
    }

    public int lastButton() {
        return lastButton;
    }

    /** While set, the next short tap teaches the selected shortcut. */
    public void learn(LearnListener listener) {
        learner = listener;
    }

    @Override
    public void onTopic(String id, String value) {
        if (!TOPIC.equals(id)) {
            return;
        }
        int[] f = parse(value);
        if (f == null) {
            return;
        }
        final int button = f[0];
        int state = f[1];
        if (button == DRIVE_MODE_BUTTON || button <= 0 || state < PRESS || state > CANCEL) {
            return;
        }
        car.mainHandler().post(() -> onKey(button, state));
    }

    private void onKey(int button, int state) {
        LearnListener learning = learner;
        if (state == RELEASE) {
            lastButton = button;
            if (button >= 1002 && button <= 1004) {
                logTuner(button, "отпускание");
                car.mainHandler().postDelayed(() -> logTuner(button, "через 1,5 с"), 1500);
            }
            if (learning != null) {
                learner = null;
                learning.onButton(button);
            } else if (button == homeButton()) {
                HomeLauncher.toggleFromWheel(app);
            }
        } else if (state == PRESS && learning == null && button != homeButton()) {
            lastButton = button;
            mediaPress(button, car.media.track());
        }
    }

    private void logTuner(int button, String phase) {
        EventJournal.record("руль", "Кнопка " + button + ", " + phase
                + ", play_state=" + car.hub.value(RadioController.PLAY_STATE)
                + ", канал=" + car.hub.value(RadioController.CUR_CHANNEL));
    }

    static int[] parse(String value) {
        if (value == null) {
            return null;
        }
        String p = value.replace("\"", "").replace("[", "").replace("]", "").trim();
        String[] parts = p.split(",");
        if (parts.length < 2) {
            return null;
        }
        try {
            return new int[] {Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
        } catch (NumberFormatException junk) {
            return null;
        }
    }

    private void mediaPress(int button, MediaHub.Track before) {
        if (!enabled() || car.radio.playRequested()) {
            return;
        }
        final boolean next;
        if (button == button(true)) {
            next = true;
        } else if (button == button(false)) {
            next = false;
        } else {
            return;
        }
        if (before == null || !before.playing) {
            return; // the radio (or nothing) is playing: the wheel already works there
        }
        final String sig = before.pkg + "|" + before.title + "|" + before.artist;
        car.mainHandler().postDelayed(() -> {
            MediaHub.Track now = car.media.track();
            String nowSig = now == null ? "" : now.pkg + "|" + now.title + "|" + now.artist;
            if (!enabled() || car.radio.playRequested() || now == null || !now.playing || !sig.equals(nowSig)) {
                return; // the system routed the key itself
            }
            if (next) {
                car.media.next();
            } else {
                car.media.previous();
            }
        }, SYSTEM_GRACE_MS);
    }
}
