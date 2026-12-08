package com.haval.launcher;

import android.content.Context;
import android.os.SystemClock;

import java.util.Arrays;

/**
 * Listens to the adapter's ignition topic and starts the launcher when the car
 * goes from off/sleep to ACC/ON/CRANK.
 *
 * <p>{@code car.basic.power_mode} is the vehicle power state as published by
 * GwmAdapterServer ({@code CarBasicAdapter.getCarBasicPowerMode}, V35 image):
 * {@code 1 = ACC}, {@code 2 = ON}, {@code 3 = CRANK}; anything else (0 or an
 * empty/unavailable value) is off. PowerControl's own GwmAdapterManager uses
 * exactly these strings for its KL15 check. {@code car.basic.power_mode_vld}
 * is subscribed for diagnostics only — on builds where the value is not valid
 * the mode is reported as 0 and no launch happens.
 *
 * <p>The monitor lives in the process-wide {@link Car}, so it also sees an
 * ACC-OFF -> ACC-ON transition after a deep sleep while the process was kept
 * alive. A cold boot is covered by {@link BootReceiver} in addition.
 */
public final class IgnitionMonitor implements GwmAdapter.TopicListener {

    public static final String POWER_MODE = "car.basic.power_mode";
    public static final String POWER_MODE_VLD = "car.basic.power_mode_vld";

    /** Vehicle power states, see CarBasicAdapter / PowerControl GwmAdapterManager. */
    private static final int ACC = 1;
    private static final int ON = 2;
    private static final int CRANK = 3;
    /** Do not repeat a launch if the topic flaps faster than this. */
    private static final long REPEAT_GUARD_MS = 5_000L;

    private final Context app;
    private volatile boolean powerOn;
    private volatile int lastMode = -1;
    private volatile String validFlag = "";
    private long lastOnElapsed;

    IgnitionMonitor(Context context, CarHub hub) {
        this.app = context.getApplicationContext();
        hub.addTopics(Arrays.asList(POWER_MODE, POWER_MODE_VLD));
        hub.addListener(this);
    }

    @Override
    public void onTopic(String id, String value) {
        if (POWER_MODE_VLD.equals(id)) {
            validFlag = value == null ? "" : value;
            return;
        }
        if (!POWER_MODE.equals(id)) {
            return;
        }
        float parsed = Parsing.firstFloat(value, Float.NaN);
        if (!Parsing.isFinite(parsed)) {
            return;
        }
        int mode = Math.round(parsed);
        // car.basic.power_mode is 1=ACC / 2=ON / 3=CRANK in CarBasicAdapter.
        // Some vendor builds publish the PowerControl mode instead
        // (4=LOCAL, 8=START_UP, 9=REMOTE, 11=AWAKEHOLD): treat those as on too,
        // but never 5/6/7 (fault/powersave) or 10 (demo).
        boolean on = mode == ACC || mode == ON || mode == CRANK
                || mode == 4 || mode == 8 || mode == 9 || mode == 11;
        boolean wasOn = powerOn;
        powerOn = on;
        lastMode = mode;
        if (on && !wasOn) {
            long now = SystemClock.elapsedRealtime();
            if (lastOnElapsed != 0L && now - lastOnElapsed < REPEAT_GUARD_MS) {
                return;
            }
            lastOnElapsed = now;
            EventJournal.record("зажигание", "power_mode=" + mode + " vld=" + validFlag
                    + " -> запуск лаунчера");
            HomeLauncher.onIgnition(app);
        }
    }

    public boolean isPowerOn() {
        return powerOn;
    }

    /** Last raw state, -1 = not reported yet. Diagnostics only. */
    public int lastMode() {
        return lastMode;
    }
}
