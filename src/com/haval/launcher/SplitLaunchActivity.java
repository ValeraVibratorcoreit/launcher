package com.haval.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

/** One-shot launch. Never keep a window above either app or the car controls. */
public final class SplitLaunchActivity extends Activity {
    private boolean started;
    private static final String EXIT = "exit_pair";

    static void exit(android.content.Context context) {
        SplitService.cancelPending();
        HomeFocusGuard.disarm();
        HomeFocusGuard.suppressBriefly();
        try {
            context.startActivity(new Intent(context, SplitLaunchActivity.class)
                    .putExtra(EXIT, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (RuntimeException failed) {
            Toast.makeText(context, "Вернись на главный экран кнопкой «Домой»", Toast.LENGTH_SHORT).show();
        }
    }

    static void open(Activity owner, boolean automatic) {
        SplitPair pair = new SplitPair(owner);
        if (!pair.ready() || (automatic && !pair.automatic())) return;
        if (!automatic && !SplitPair.parked(owner)) return;
        if (Build.VERSION.SDK_INT < 32 && !SplitService.available()) {
            if (!automatic) requestService(owner);
            return;
        }
        HomeFocusGuard.disarm();
        HomeFocusGuard.suppressBriefly();
        try {
            if (Build.VERSION.SDK_INT >= 32) {
                owner.startActivities(new Intent[]{
                        pair.intent(0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        pair.intent(1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)});
            } else {
                owner.startActivity(new Intent(owner, SplitLaunchActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            }
        } catch (RuntimeException failed) {
            Toast.makeText(owner, "Не удалось открыть пару. Проверь приложения и поддержку сплита.",
                    Toast.LENGTH_LONG).show();
        }
    }

    static void requestService(Activity owner) {
        new AlertDialog.Builder(owner).setTitle("Разделение экрана")
                .setMessage("Открой специальные возможности и включи «Haval Launcher · Сплит». "
                        + "Затем вернись и нажми «Запуск».\n\n"
                        + owner.getString(R.string.split_description))
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Открыть настройки", (dialog, which) -> {
                    HomeFocusGuard.suppressBriefly();
                    try {
                        owner.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (RuntimeException unavailable) {
                        Toast.makeText(owner, "Прошивка не открывает специальные возможности",
                                Toast.LENGTH_LONG).show();
                    }
                }).show();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            finish();
            return;
        }
        TextView message = new TextView(this);
        message.setText(getIntent().getBooleanExtra(EXIT, false)
                ? "Возвращаюсь на главный экран…" : "Открываю два приложения…");
        message.setTextSize(20);
        message.setGravity(Gravity.CENTER);
        setContentView(message);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || started || isFinishing()) return;
        started = true;
        getWindow().getDecorView().postDelayed(() -> {
            if (hasWindowFocus() && !isFinishing() && !isDestroyed()) {
                if (getIntent().getBooleanExtra(EXIT, false)) {
                    HomeLauncher.launchNow(this, "выход из сплита");
                } else if (SplitPair.parked(this) && SplitService.begin(this)) {
                    return;
                }
            }
            finish();
        }, 300L);
    }

    @Override protected void onPause() {
        super.onPause();
        if (!isFinishing()) finish();
    }
}
