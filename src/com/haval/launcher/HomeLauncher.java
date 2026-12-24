package com.haval.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;

/**
 * Single entry point for bringing {@link HomeActivity} to the front, used by
 * the floating button, boot/ignition handling and the startup focus guard.
 *
 * <p>The flags are exactly the ones the floating button already used
 * ({@code NEW_TASK | REORDER_TO_FRONT}), so "launch on ignition" behaves like a
 * tap on that button. On Android 9 (the head unit) a background activity start
 * is allowed. On Android 10+ the platform may silently refuse a start from the
 * background; {@link #moveOwnTaskToFront(Context)} is then tried, which works
 * for our own task when {@code REORDER_TASKS} is granted (normal permission).
 *
 * <p>Launches are rate-limited so a reboot storm (several boot broadcasts,
 * power-mode changes and the adapter poll arriving together) cannot create a
 * start loop.
 */
final class HomeLauncher {

    private static final String TAG = "HavalLauncher";

    /** One launch per this interval for event-driven starts (ignition/boot). */
    private static final long MIN_EVENT_GAP_MS = 3_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static long lastEventLaunchElapsed;

    private HomeLauncher() {
    }

    /** Boot / ignition: at most once per {@link #MIN_EVENT_GAP_MS}. */
    static void launch(Context context, String reason) {
        launch(context, reason, false);
    }

    /** User action or a bounded focus-guard retry: no rate limit. */
    static void launchNow(Context context, String reason) {
        launch(context, reason, true);
    }

    private static void launch(Context context, String reason, boolean force) {
        if (context == null) {
            return;
        }
        // IgnitionMonitor delivers topics on the binder/poll thread; activity
        // starts belong on the main thread on every Android version.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final Context target = context.getApplicationContext();
            MAIN.post(() -> launch(target, reason, force));
            return;
        }
        final Context app = context.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        synchronized (HomeLauncher.class) {
            if (!force && lastEventLaunchElapsed != 0L
                    && now - lastEventLaunchElapsed < MIN_EVENT_GAP_MS) {
                return;
            }
            lastEventLaunchElapsed = now;
        }
        EventJournal.record("лаунчер", "вывод на экран: " + reason);
        Intent intent = new Intent(app, HomeActivity.class);
        // Same contract as OverlayService.launchHome(): the already running
        // singleTask activity is reordered to the front, not recreated.
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            app.startActivity(intent);
        } catch (Exception failed) {
            Log.w(TAG, "home start failed (" + reason + "): " + failed);
        }
        // Android 10+ background-activity-start policy: startActivity can be
        // dropped without an exception. Push our own task instead; no-op when
        // the activity is already visible.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MAIN.postDelayed(() -> moveOwnTaskToFront(app), 350L);
        }
    }

    /**
     * Moves our task to the front. Requires {@code android.permission.REORDER_TASKS}
     * (normal). Only own tasks are visible to a non-system app.
     */
    private static void moveOwnTaskToFront(Context app) {
        if (HomeFocusGuard.suppressed()) return;
        try {
            ActivityManager manager =
                    (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) {
                return;
            }
            List<ActivityManager.AppTask> tasks = manager.getAppTasks();
            for (ActivityManager.AppTask task : tasks) {
                ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                if (info == null || info.baseIntent == null
                        || info.baseIntent.getComponent() == null) {
                    continue;
                }
                if (HomeActivity.class.getName().equals(
                        info.baseIntent.getComponent().getClassName())) {
                    task.moveToFront();
                    return;
                }
            }
        } catch (Exception failed) {
            Log.w(TAG, "moveToFront failed: " + failed);
        }
    }

    /** Ignition is on: open the launcher like the floating button does, and arm the focus guard. */
    static void onIgnition(Context context) {
        HomeFocusGuard.arm();
        launch(context, "зажигание");
    }

    /** Debug/testing broadcast: simulate the vendor bar stealing the foreground. */
    static void onSplitReady(Context context) {
        HomeFocusGuard.arm();
        launchNow(context, "Split готов");
    }
}
