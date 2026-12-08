package com.haval.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/** Keeps the steering-wheel subscription alive while another app is open. */
public final class WheelKeyService extends Service {
    private static final String CHANNEL = "wheel_home";

    static void sync(Context context, int button) {
        Intent service = new Intent(context, WheelKeyService.class);
        try {
            if (button >= 0) {
                context.startForegroundService(service);
            } else {
                context.stopService(service);
            }
        } catch (IllegalStateException | SecurityException denied) {
            Log.w("HavalLauncher", "Could not start wheel shortcut service", denied);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                "Кнопка руля", NotificationManager.IMPORTANCE_MIN));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, HomeActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(61, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Кнопка руля для Haval Launcher")
                .setContentText("Нажми обученную кнопку, чтобы открыть или свернуть лаунчер")
                .setContentIntent(open)
                .setOngoing(true)
                .build());
        if (Car.get(this).wheel.homeButton() < 0) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
