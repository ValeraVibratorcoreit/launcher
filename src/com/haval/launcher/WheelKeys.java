package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Steering-wheel next / previous for third-party players. The wheel reports
 * {@code sys.other.keyevent_notify = [button,state]} (state 0 = released); the
 * button ids differ between firmwares, so the person teaches them once in
 * Settings. While another player is playing, a press of a learned button skips
 * its track — unless the system already did (the track changed on its own
 * within {@link #SYSTEM_GRACE_MS}), so a firmware that routes media keys
 * properly never gets a double skip.
 */
public final class WheelKeys implements GwmAdapter.TopicListener {

    public static final String TOPIC = "sys.other.keyevent_notify";
    private static final String PREFS = "wheel_keys";
    private static final long SYSTEM_GRACE_MS = 700L;
    /** Drive-mode selector hold — never treated as a media key. */
    private static final int DRIVE_MODE_BUTTON = 2006;

    public interface LearnListener {
        void onButton(int button);
    }

    private final SharedPreferences prefs;
    private final Car car;
    private final Map<Integer, Integer> lastState = new HashMap<Integer, Integer>();
    private volatile LearnListener learner;
    private volatile int lastButton = -1;

    WheelKeys(Context context, Car car) {
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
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

    public int lastButton() {
        return lastButton;
    }

    /** While set, the next press is reported here instead of acting. */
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
        Integer prev;
        synchronized (lastState) {
            prev = lastState.put(button, state);
        }
        boolean pressEdge = state != 0 && (prev == null || prev == 0);
        if (!pressEdge || button == DRIVE_MODE_BUTTON) {
            return;
        }
        lastButton = button;
        car.mainHandler().post(() -> onPress(button));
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

    private void onPress(int button) {
        LearnListener l = learner;
        if (l != null) {
            learner = null;
            l.onButton(button);
            return;
        }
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
        final MediaHub.Track before = car.media.track();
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
