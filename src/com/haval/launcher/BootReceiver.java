package com.haval.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Boot / ignition entry points.
 *
 * <ul>
 *   <li>{@code BOOT_COMPLETED} / {@code QUICKBOOT_POWERON}: start the car model
 *       and the floating button, then bring the home screen up after the
 *       system UI has settled — the same action as tapping the floating
 *       button ({@code NEW_TASK | REORDER_TO_FRONT}).</li>
 *   <li>{@code car.basic.power_mode} ACC ON is handled by
 *       {@link IgnitionMonitor}; this receiver also accepts the vendor
 *       {@code android.intent.action.powermodechange} broadcast as a fallback
 *       for builds where the adapter topic is missing.</li>
 *   <li>Debug actions for adb are accepted explicitly; they only start our own
 *       activity and cannot change any setting.</li>
 * </ul>
 */
public final class BootReceiver extends BroadcastReceiver {

    /** adb shell am broadcast -a com.haval.launcher.action.IGNITION_ON -n com.haval.launcher/.BootReceiver */
    static final String ACTION_IGNITION_ON = "com.haval.launcher.action.IGNITION_ON";
    /** adb shell am broadcast -a com.haval.launcher.action.SPLIT_READY -n com.haval.launcher/.BootReceiver */
    static final String ACTION_SPLIT_READY = "com.haval.launcher.action.SPLIT_READY";
    /** adb shell am broadcast -a com.haval.launcher.action.RESTORE_HOME -n com.haval.launcher/.BootReceiver */
    static final String ACTION_RESTORE_HOME = "com.haval.launcher.action.RESTORE_HOME";

    /** Delay after BOOT_COMPLETED: SystemUI/Split are still starting at 0 ms. */
    private static final long BOOT_HOME_DELAY_MS = 1_800L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        String action = intent.getAction();

        if (ACTION_IGNITION_ON.equals(action)) {
            Log.i("HavalLauncher", "debug: ignition on");
            Car.get(app);
            HomeLauncher.onIgnition(app);
            return;
        }
        if (ACTION_SPLIT_READY.equals(action)) {
            Log.i("HavalLauncher", "debug: Split ready");
            Car.get(app);
            HomeLauncher.onSplitReady(app);
            return;
        }
        if (ACTION_RESTORE_HOME.equals(action)) {
            Log.i("HavalLauncher", "debug: restore home");
            Car.get(app);
            HomeLauncher.launchNow(app, "debug.restore");
            return;
        }
        if ("android.intent.action.powermodechange".equals(action)) {
            // PowerControl (V35) sends powermode=1/2/3 from its own adapter
            // reader, and 4/8/9/11 for LOCAL/START_UP/REMOTE/AWAKEHOLD.
            // 5/6/7 are fault/powersave: do not wake the screen for them.
            int powerMode = intent.getIntExtra("powermode", -1);
            if (powerMode == 4 || powerMode == 8 || powerMode == 9 || powerMode == 11) {
                Log.i("HavalLauncher", "powermodechange -> on: " + powerMode);
                Car.get(app);
                HomeLauncher.onIgnition(app);
            } else if (powerMode == 5 || powerMode == 6 || powerMode == 7) {
                HomeFocusGuard.disarm();
            }
            return;
        }

        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }

        Log.i("HavalLauncher", "boot completed: " + action);
        // Start the car model now, so the seat-heating autopilot and alert
        // tracking run from ignition even before the home screen shows.
        try {
            Car.get(app);
        } catch (Exception failed) {
            Log.w("HavalLauncher", "car start failed: " + failed);
        }
        if (OverlayService.isEnabled(app) && OverlayService.canStart(app)) {
            try {
                OverlayService.start(app);
            } catch (Exception failed) {
                Log.w("HavalLauncher", "overlay autostart failed: " + failed);
            }
        }

        // LOCKED_BOOT_COMPLETED runs before the user is unlocked; launching an
        // activity there is unreliable, so only the full boot launches home.
        if (Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return;
        }
        HomeFocusGuard.arm();
        final PendingResult pending = goAsync();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                // Force: the adapter poll may already have launched the home
                // screen a moment ago; this delayed attempt is the boot-time
                // safety net and must not be throttled away.
                HomeLauncher.launchNow(app, "boot");
            } finally {
                pending.finish();
            }
        }, BOOT_HOME_DELAY_MS);
    }
}
