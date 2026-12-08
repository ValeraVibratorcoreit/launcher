package com.haval.launcher;

import android.service.notification.NotificationListenerService;

/**
 * Exists only so the user can grant notification access: Android hands the
 * list of active media sessions (other players' track and transport) only to
 * an app with an enabled notification listener. Notifications are not read.
 */
public final class MediaListener extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Car.get(this).media.refresh();
    }
}
