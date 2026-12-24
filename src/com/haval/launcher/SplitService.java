package com.haval.launcher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import java.util.HashSet;
import java.util.Set;

/** Android 9–12. Observe only window transitions during the bounded launch sequence. */
public final class SplitService extends AccessibilityService {
    private static SplitService connected;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private String first;
    private final Set<String> launchers = new HashSet<>();
    private Intent next;
    private HeadUnitSplit local;
    private boolean seenFirst, splitting, seenSystem;

    @Override protected void onServiceConnected() {
        connected = this;
    }

    static boolean available() { return connected != null; }

    static void cancelPending() {
        if (connected != null) connected.clear();
    }

    static boolean begin(Activity owner) {
        SplitService service = connected;
        SplitPair pair = new SplitPair(owner);
        if (service == null || !pair.ready()) return false;
        service.clear();
        try {
            if (pair.localMode()) {
                service.local = new HeadUnitSplit(service, pair, service::clear);
                service.listen(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
                service.local.start(owner);
                return true;
            }
            // Recents can belong to a different launcher even if we are the default Home.
            for (ResolveInfo item : owner.getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) {
                if (item.activityInfo != null && !"com.android.settings".equals(item.activityInfo.packageName)) {
                    service.launchers.add(item.activityInfo.packageName);
                }
            }
            // Pie docks the primary task opposite a right-side navigation bar.
            // With a bottom bar on a landscape tablet, primary is instead on the right.
            android.view.WindowInsets insets = owner.getWindow().getDecorView().getRootWindowInsets();
            boolean primaryRight = owner.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    && insets != null && insets.getStableInsetRight() == 0;
            int primary = primaryRight ? 1 : 0;
            service.first = pair.apps[primary].packageName;
            service.next = pair.intent(1 - primary).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
            service.listen(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
            service.timer.postDelayed(service::failed, 8000L);
            owner.startActivity(pair.intent(primary).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException failure) {
            service.failed();
        }
        return false;
    }

    private void listen(int types) {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return;
        info.eventTypes = types;
        setServiceInfo(info);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getPackageName() == null) return;
        if (local != null) {
            local.window(event.getPackageName().toString(), String.valueOf(event.getClassName()));
            return;
        }
        if (next == null) return;
        String pkg = event.getPackageName().toString();
        if (first.equals(pkg)) {
            if (!seenFirst) {
                seenFirst = true;
                timer.postDelayed(this::divide, 400L);
            }
            return;
        }
        if (!seenFirst && getPackageName().equals(pkg)) return;
        if ("android".equals(pkg) && "android.widget.Toast".equals(event.getClassName())) return;
        if (splitting) {
            if ("com.android.systemui".equals(pkg) || launchers.contains(pkg)) {
                if (!seenSystem) {
                    seenSystem = true;
                    timer.postDelayed(this::openSecond, 1600L);
                }
                return;
            }
            // The stock Android 9 overview embeds a Google search widget.
            if ("com.google.android.googlequicksearchbox".equals(pkg)
                    && "android.widget.FrameLayout".contentEquals(String.valueOf(event.getClassName()))) return;
        }
        // A different app (including climate controls) takes priority.
        clear();
    }

    private void divide() {
        if (next == null) return;
        splitting = true;
        try {
            if (!performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) failed();
        } catch (RuntimeException unavailable) {
            failed();
        }
    }

    private void openSecond() {
        Intent intent = next;
        clear();
        if (intent == null || Car.get(this).car.state().moving()) return;
        try {
            startActivity(intent);
        } catch (RuntimeException failure) {
            failed();
        }
    }

    private void failed() {
        clear();
        Toast.makeText(this, "Не удалось разделить экран. Проверь поддержку сплита в приложениях и системе.",
                Toast.LENGTH_LONG).show();
    }

    private void clear() {
        timer.removeCallbacksAndMessages(null);
        if (local != null || next != null) {
            if (local != null) {
                local.close();
                local = null;
            }
            try { listen(0); } catch (RuntimeException disconnected) { /* already unbound */ }
        }
        first = null;
        launchers.clear();
        next = null;
        seenFirst = splitting = seenSystem = false;
    }

    @Override public void onInterrupt() { clear(); }

    @Override public void onDestroy() {
        clear();
        if (connected == this) connected = null;
        super.onDestroy();
    }

    @Override public boolean onUnbind(Intent intent) {
        clear();
        if (connected == this) connected = null;
        return super.onUnbind(intent);
    }
}
