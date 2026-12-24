package com.haval.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Updates.INSTALL_RESULT.equals(intent.getAction())) {
            Car.get(context).updates.installResult(intent);
        }
    }
}
