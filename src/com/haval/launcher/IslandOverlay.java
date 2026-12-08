package com.haval.launcher;

import android.content.Context;
import android.graphics.PixelFormat;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * The island above other apps (navigation, music): while the home screen is
 * not visible, {@link Car} hands events here. A transparent, untouchable
 * window at the island's saved position shows each message and is removed as
 * soon as the queue is empty, so nothing stays over the navigator. Critical
 * alerts are shown like any other message here; their persistent marker lives
 * on the home screen.
 *
 * <p>Needs "draw over other apps" (the same permission as the floating button).
 */
final class IslandOverlay {

    private static final String PREFS = "island_overlay";

    private final Context app;
    private WindowManager wm;
    private FrameLayout window;
    private IslandView island;

    IslandOverlay(Context context) {
        this.app = context.getApplicationContext();
    }

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("enabled", true);
    }

    static void setEnabled(Context context, boolean on) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("enabled", on).apply();
    }

    static boolean permitted(Context context) {
        return Settings.canDrawOverlays(context);
    }

    /** Main thread. False when it cannot be shown (off, no permission, window refused). */
    boolean show(Car.Event event, int accent) {
        if (!enabled(app) || !permitted(app)) {
            return false;
        }
        try {
            ensureWindow();
        } catch (Exception refused) {
            dismiss();
            return false;
        }
        int color = event.level == Car.Event.CRITICAL ? 0xffff5a5a
                : event.level == Car.Event.WARN ? 0xffff9a4d : accent;
        island.show(event.title, event.subtitle, color, null);
        return true;
    }

    /** The home screen is back: it shows events itself. */
    void dismiss() {
        if (window != null && wm != null) {
            try {
                wm.removeView(window);
            } catch (Exception ignored) {
                // already gone
            }
        }
        window = null;
        island = null;
    }

    private void ensureWindow() {
        if (window != null) {
            return;
        }
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        boolean portrait = Ui.isPortrait(app);
        LayoutStore.Layout layout = new LayoutStore(app, portrait).load();
        island = new IslandView(app, layout.islandSize);
        island.setOnIdle(() -> Car.get(app).mainHandler().post(this::dismiss));

        int screenW = app.getResources().getDisplayMetrics().widthPixels;
        int screenH = app.getResources().getDisplayMetrics().heightPixels;
        int w = Math.round(screenW * 0.72f);
        int margin = Ui.dp(app, 10);
        int h = island.pillHeight() + 2 * margin;

        window = new FrameLayout(app);
        window.setClipChildren(false);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                island.pillHeight(), island.pillHeight(), Gravity.CENTER);
        window.addView(island, ip);

        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        int centre = Math.round(layout.islandX * screenW);
        p.x = Math.max(0, Math.min(screenW - w, centre - w / 2));
        p.y = Math.max(0, Math.round(layout.islandY * screenH) - margin);
        wm.addView(window, p);
    }
}
