package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;

/** Learns steering-wheel buttons from the V35 adapter's [button, action] events. */
public final class WheelKeys implements GwmAdapter.TopicListener {

    public static final String TOPIC = "sys.other.keyevent_notify";
    private static final String PREFS = "wheel_keys";
    private static final long SYSTEM_GRACE_MS = 700L;
    private static final long HOME_HOLD_MS = 5000L;
    private static final int PRESS = 0;
    private static final int RELEASE = 1;
    private static final int LONG_PRESS = 2;
    private static final int LONG_RELEASE = 3;
    private static final int CANCEL = 4;
    /** Drive-mode selector hold — never treated as a media key. */
    private static final int DRIVE_MODE_BUTTON = 2006;

    public interface LearnListener {
        void onButton(int button);
    }

    private final SharedPreferences prefs;
    private final Car car;
    private final Context app;
    private final Runnable openHome;
    private volatile LearnListener learner;
    private volatile int lastButton = -1;
    private boolean homePending;
    private boolean homeDown;
    private MediaHub.Track beforeHomeHold;

    WheelKeys(Context context, Car car) {
        this.app = context.getApplicationContext();
        this.prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.car = car;
        openHome = () -> {
            homePending = false;
            beforeHomeHold = null;
            HomeLauncher.launchNow(app, "удержание кнопки руля");
        };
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
        cancelHomeHold();
        homeDown = false;
        prefs.edit().putInt("home", id).apply();
        WheelKeyService.sync(app, id);
    }

    private void cancelHomeHold() {
        car.mainHandler().removeCallbacks(openHome);
        homePending = false;
        beforeHomeHold = null;
    }

    public int lastButton() {
        return lastButton;
    }

    /** While set, the next press is reported here instead of acting. */
    public void learn(LearnListener listener) {
        learner = listener;
        if (listener != null) {
            cancelHomeHold();
        }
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
        if (state != PRESS) {
            if (state != LONG_PRESS && button == homeButton()) {
                homeDown = false;
                if (homePending) {
                    MediaHub.Track before = beforeHomeHold;
                    cancelHomeHold();
                    if (state == RELEASE || state == LONG_RELEASE) {
                        mediaPress(button, before);
                    }
                }
            }
            return;
        }
        if (button == homeButton() && homeDown) {
            return;
        }
        lastButton = button;
        LearnListener l = learner;
        if (l != null) {
            learner = null;
            l.onButton(button);
        } else if (button == homeButton()) {
            homeDown = true;
            beforeHomeHold = car.media.track();
            homePending = true;
            car.mainHandler().postDelayed(openHome, HOME_HOLD_MS);
        } else {
            mediaPress(button, car.media.track());
        }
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
        if (!enabled()) {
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
            if (!sig.equals(nowSig)) {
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
