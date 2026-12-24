package com.haval.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.Toast;

import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pie-only option for head units whose SystemUI has no functional split controller.
 * Only the small divider grip is an overlay. Both activities are real Android tasks. */
final class HeadUnitSplit {
    private static final Pattern TASK = Pattern.compile(
            "taskId=\\d+: ([^/ ]+)/[^ ]+ bounds=\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\].*visible=true");
    private final SplitService service;
    private final SplitPair pair;
    private final Runnable stop;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final WindowManager wm;
    private final Point screen = new Point();
    private Activity stage;
    private volatile Socket active;
    private volatile boolean closed;
    private ImageView grip;
    private WindowManager.LayoutParams params;
    private int origin, requested, sent, gap;
    private float down;
    private boolean dragging, resizing, firstSeen, secondSent, moved;

    HeadUnitSplit(SplitService service, SplitPair pair, Runnable stop) {
        this.service = service;
        this.pair = pair;
        this.stop = stop;
        wm = service.getSystemService(WindowManager.class);
    }

    void start(Activity owner) {
        stage = owner;
        wm.getDefaultDisplay().getRealSize(screen);
        if (screen.x <= screen.y) {
            fail("Режим V35 предназначен для горизонтального экрана");
            return;
        }
        main.postDelayed(() -> fail("Нет ответа от ГУ. Проверь локальный ADB и поддержку сплита."), 12000);
        launch(0);
    }

    private void launch(int side) {
        ComponentName component = pair.components[side];
        // Re-check the installed launcher entry immediately before starting. Never interpolate
        // arbitrary preference text, intent extras or app labels into the command.
        SplitPair current = new SplitPair(service);
        String name = component.flattenToString();
        if (!current.ready() || !current.localMode() || !component.equals(current.components[side])
                || !name.matches("[a-zA-Z0-9_.]+/[a-zA-Z0-9_.$]+")
                || Car.get(service).car.state().moving()) {
            stop.run();
            return;
        }
        command("am start --windowingMode " + (3 + side)
                + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n '" + name + "'",
                result -> {
                    if (result.contains("Error:") || result.contains("Exception")) {
                        fail("Android не разрешил запуск приложения в сплите");
                    } else if (side == 1) {
                        main.postDelayed(() -> verify(3), 650);
                    }
                });
    }

    void window(String pkg, String cls) {
        if (closed) return;
        if (pair.apps[0].packageName.equals(pkg)) {
            if (!firstSeen) {
                firstSeen = true;
                stage = null;
                main.postDelayed(() -> {
                    secondSent = true;
                    launch(1);
                }, 300);
            }
            return;
        }
        if (secondSent && pair.apps[1].packageName.equals(pkg)) return;
        if (grip == null && ("com.android.systemui".equals(pkg)
                || service.getPackageName().equals(pkg) || cls.endsWith(".RecentsActivity"))) return;
        if (service.getPackageName().equals(pkg) && "android.widget.ImageView".equals(cls)) return;
        // Never keep a touch target above HVAC, the camera, Home, or any unrelated activity.
        stop.run();
    }

    /** Pie sometimes reuses an existing activity in the secondary stack even when
     * --windowingMode 3 opened an empty primary. Only move our selected app. */
    private boolean restorePrimary(String output) {
        if (moved || Car.get(service).car.state().moving()) return false;
        String primary = null, task = null;
        Pattern own = Pattern.compile("taskId=(\\d+): "
                + Pattern.quote(pair.apps[0].packageName) + "/[^ ]+ bounds=");
        for (String stack : output.split("(?m)^Stack id=")) {
            Matcher id = Pattern.compile("^(\\d+) bounds=").matcher(stack);
            if (!id.find() || !stack.contains("displayId=0 ")) continue;
            if (stack.contains("mWindowingMode=split-screen-primary")
                    && !stack.contains("taskId=")) primary = id.group(1);
            Matcher match = own.matcher(stack);
            if (stack.contains("mWindowingMode=split-screen-secondary") && match.find()) {
                task = match.group(1);
            }
        }
        if (task == null || primary == null) return false;
        moved = true;
        command("am stack move-task " + task + " " + primary + " true",
                result -> main.postDelayed(() -> verify(2), 350));
        return true;
    }

    private void verify(int remaining) {
        command("am stack list", output -> {
            Rect left = null, right = null;
            Matcher match = TASK.matcher(output);
            while (match.find()) {
                Rect bounds = new Rect(Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3)),
                        Integer.parseInt(match.group(4)), Integer.parseInt(match.group(5)));
                if (pair.apps[0].packageName.equals(match.group(1))) left = bounds;
                if (pair.apps[1].packageName.equals(match.group(1))) right = bounds;
            }
            if (left != null && right != null && left.left == 0 && right.right == screen.x
                    && left.right <= right.left && left.width() > 0 && right.width() > 0) {
                main.removeCallbacksAndMessages(null);
                gap = right.left - left.right;
                requested = sent = left.right + gap / 2;
                showGrip();
            } else if (left == null && right != null && restorePrimary(output)) {
                return;
            } else if (remaining > 0) {
                main.postDelayed(() -> verify(remaining - 1), 600);
            } else {
                fail("ГУ не подтвердило два окна. Попробуй другую пару.");
            }
        });
    }

    private interface Result { void accept(String text); }

    private void command(String cmd, Result result) {
        if (closed) return;
        worker.execute(() -> {
            try (Socket socket = new Socket()) {
                active = socket;
                if (closed) return;
                String response = LocalAdb.run(socket, cmd);
                main.post(() -> {
                    if (!closed) result.accept(response);
                });
            } catch (Exception failure) {
                main.post(() -> fail("Локальный ADB недоступен. Проверь подключение на ГУ."));
            } finally {
                active = null;
            }
        });
    }

    private void showGrip() {
        int w = Ui.dp(service, 34), h = Ui.dp(service, 66);
        params = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
        params.x = requested - w / 2;
        grip = Ui.icon(service, R.drawable.ic_swap, 0xffffffff, 34);
        grip.setBackground(Ui.round(0xe6283042, w / 2));
        int pad = Ui.dp(service, 5);
        grip.setPadding(pad, pad, pad, pad);
        grip.setContentDescription("Поменять окна местами или потянуть для изменения размера");
        grip.setOnClickListener(v -> swap());
        grip.setOnLongClickListener(v -> {
            SplitLaunchActivity.exit(service);
            return true;
        });
        grip.setOnTouchListener((v, event) -> touch(event));
        try {
            wm.addView(grip, params);
        } catch (RuntimeException unavailable) {
            fail("Не удалось показать разделитель");
        }
    }

    private boolean touch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = event.getRawX();
                origin = requested;
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (Car.get(service).car.state().moving()) return true;
                int dx = Math.round(event.getRawX() - down);
                dragging |= Math.abs(dx) > ViewConfiguration.get(service).getScaledTouchSlop();
                if (dragging) {
                    requested = Math.max(screen.x / 3, Math.min(2 * screen.x / 3, origin + dx));
                    params.x = requested - params.width / 2;
                    wm.updateViewLayout(grip, params);
                    resize();
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
                        grip.performLongClick();
                    } else {
                        grip.performClick();
                    }
                }
                break;
            default: break;
        }
        return true;
    }

    private void resize() {
        if (resizing || sent == requested || closed) return;
        resizing = true;
        sent = requested;
        String bounds = " 0 0 " + (sent - gap / 2) + " " + screen.y;
        command("am stack resize-docked-stack" + bounds + bounds, output -> {
            resizing = false;
            if (output.contains("Exception") || output.contains("Error")) {
                fail("ГУ не разрешило изменить размер окон");
            } else {
                // At most one command in flight. Drop superseded touch positions.
                resize();
            }
        });
    }

    private void swap() {
        if (closed || Car.get(service).car.state().moving()) return;
        stop.run();
        pair.swap();
        try {
            service.startActivity(new Intent(service, SplitLaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (RuntimeException failed) {
            Toast.makeText(service, "Открой пару из плитки «Сплит»", Toast.LENGTH_SHORT).show();
        }
    }

    private void fail(String message) {
        if (closed) return;
        stop.run();
        Toast.makeText(service, message, Toast.LENGTH_LONG).show();
    }

    void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        Socket socket = active;
        if (socket != null) {
            try { socket.close(); } catch (Exception ignored) { }
        }
        if (stage != null && !stage.isFinishing()) stage.finish();
        stage = null;
        if (grip != null && grip.isAttachedToWindow()) wm.removeViewImmediate(grip);
        grip = null;
    }
}
