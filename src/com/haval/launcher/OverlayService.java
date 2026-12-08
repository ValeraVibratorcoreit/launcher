package com.haval.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Path;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Keeps a small draggable "smart button" floating above every other app. Tapping
 * it opens the launcher; dragging moves it; it remembers its position. This is
 * the way onto the screen on head units whose vendor "smart widget" refuses to
 * give up the HOME role — the button is always reachable without being default.
 *
 * Runs as a foreground service so the system keeps it alive, and is (re)started
 * on boot by {@link BootReceiver} when enabled, so it is present on ignition.
 */
public final class OverlayService extends Service {

    private static final String CHANNEL = "haval_overlay";
    private static final int NOTIF_ID = 42;
    private static final String PREFS = "haval_overlay";
    private static final String KEY_X = "x";
    private static final String KEY_Y = "y";
    private static final String KEY_ENABLED = "enabled";

    /** Resting transparency of the button — "barely visible" per request. */
    private static final float RESTING_ALPHA = 0.35f;

    private WindowManager windowManager;
    private View button;
    private WindowManager.LayoutParams params;

    @Override
    public void onCreate() {
        super.onCreate();
        startAsForeground();
        try {
            addButton();
        } catch (Exception failed) {
            // Overlay permission missing or window add refused: stop quietly.
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL, "Плавающая кнопка", NotificationManager.IMPORTANCE_MIN);
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        Notification notification = b
                .setContentTitle("Haval Launcher")
                .setContentText("Плавающая кнопка активна")
                .setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true)
                .build();
        startForeground(NOTIF_ID, notification);
    }

    private void addButton() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        button = new ButtonView(this);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        int size = dp(56);
        button.setAlpha(RESTING_ALPHA);
        params = new WindowManager.LayoutParams(size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        params.x = prefs.getInt(KEY_X, dp(16));
        params.y = prefs.getInt(KEY_Y, dp(120));

        button.setOnTouchListener(new DragClick());
        windowManager.addView(button, params);
    }

    private void launchHome() {
        HomeLauncher.launchNow(this, "плавающая кнопка");
    }

    @Override
    public void onDestroy() {
        if (windowManager != null && button != null) {
            try {
                windowManager.removeView(button);
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Distinguishes a tap (launch) from a drag (move + remember position). */
    private final class DragClick implements View.OnTouchListener {
        private int startX, startY;
        private float touchX, touchY;
        private boolean dragged;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = params.x;
                    startY = params.y;
                    touchX = event.getRawX();
                    touchY = event.getRawY();
                    dragged = false;
                    v.setPressed(true);
                    v.setAlpha(1f); // reveal fully while touched
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) (event.getRawX() - touchX);
                    int dy = (int) (event.getRawY() - touchY);
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                        dragged = true;
                    }
                    params.x = startX + dx;
                    params.y = startY + dy;
                    windowManager.updateViewLayout(button, params);
                    return true;
                case MotionEvent.ACTION_UP:
                    v.setPressed(false);
                    v.setAlpha(RESTING_ALPHA);
                    if (dragged) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply();
                    } else {
                        launchHome();
                    }
                    return true;
                default:
                    return false;
            }
        }
    }

    /** The round button face: accent disc with a small white car glyph. */
    private static final class ButtonView extends View {
        private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        ButtonView(Context context) {
            super(context);
            disc.setColor(Color.parseColor("#5fcf7a"));
            glyph.setColor(Color.parseColor("#07090c"));
            glyph.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(w, h) / 2f;
            disc.setColor(Color.parseColor("#5fcf7a"));
            disc.setShadowLayer(0f, 0f, 0f, 0);
            disc.setAlpha(isPressed() ? 200 : 255);
            canvas.drawCircle(cx, cy, r, disc);
            // simple car silhouette
            float u = r * 0.5f;
            path.reset();
            path.addRoundRect(cx - u * 0.9f, cy - u, cx + u * 0.9f, cy + u,
                    u * 0.4f, u * 0.4f, Path.Direction.CW);
            canvas.drawPath(path, glyph);
            glyph.setColor(Color.parseColor("#5fcf7a"));
            canvas.drawCircle(cx - u * 0.5f, cy + u, u * 0.3f, glyph);
            canvas.drawCircle(cx + u * 0.5f, cy + u, u * 0.3f, glyph);
            glyph.setColor(Color.parseColor("#07090c"));
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---- helpers for other components --------------------------------------

    public static boolean canStart(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context);
    }

    public static boolean isEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, OverlayService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, OverlayService.class));
    }
}
