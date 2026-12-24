package com.haval.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.widget.Toast;

import java.util.List;

/** A pair contains launcher components only. Never accept arbitrary intents from a backup. */
final class SplitPair {
    private static final String[] KEYS = {"first", "second"};
    private final SharedPreferences prefs;
    private final Context app;
    final ComponentName[] components = new ComponentName[2];
    final ActivityInfo[] apps = new ActivityInfo[2];

    SplitPair(Context context) {
        app = context.getApplicationContext();
        prefs = app.getSharedPreferences("split_pair", Context.MODE_PRIVATE);
        for (int i = 0; i < 2; i++) {
            Object value = prefs.getAll().get(KEYS[i]);
            String key = value instanceof String ? (String) value : "";
            components[i] = ComponentName.unflattenFromString(key);
            apps[i] = resolve(components[i]);
        }
    }

    private ActivityInfo resolve(ComponentName name) {
        if (name == null || app.getPackageName().equals(name.getPackageName())) return null;
        PackageManager pm = app.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(name.getPackageName());
        List<ResolveInfo> matches = pm.queryIntentActivities(query, 0);
        for (ResolveInfo match : matches) {
            ActivityInfo info = match.activityInfo;
            if (info != null && info.exported && info.enabled && info.applicationInfo.enabled
                    && name.getClassName().equals(info.name)
                    && name.getPackageName().equals(info.packageName)
                    && (info.permission == null || app.checkSelfPermission(info.permission)
                    == PackageManager.PERMISSION_GRANTED)) return info;
        }
        return null;
    }

    boolean ready() {
        return apps[0] != null && apps[1] != null && !apps[0].packageName.equals(apps[1].packageName);
    }

    boolean localMode() {
        return android.os.Build.VERSION.SDK_INT == 28 && Boolean.TRUE.equals(prefs.getAll().get("local"));
    }

    void setLocalMode(boolean enabled) {
        prefs.edit().putBoolean("local", enabled).putBoolean("auto", false).apply();
    }

    boolean automatic() {
        return Boolean.TRUE.equals(prefs.getAll().get("auto"));
    }

    void setAutomatic(boolean value) {
        prefs.edit().putBoolean("auto", value && ready()).apply();
    }

    boolean choose(int index, ComponentName value) {
        ActivityInfo other = apps[1 - index];
        if (resolve(value) == null || (other != null && other.packageName.equals(value.getPackageName()))) {
            return false;
        }
        prefs.edit().putString(KEYS[index], value.flattenToString()).apply();
        return true;
    }

    void swap() {
        if (!ready()) return;
        prefs.edit().putString(KEYS[0], components[1].flattenToString())
                .putString(KEYS[1], components[0].flattenToString()).apply();
    }

    Intent intent(int index) {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(components[index]);
    }

    static boolean parked(Activity owner) {
        if (!Car.get(owner).car.state().moving()) return true;
        Toast.makeText(owner, "Настройка сплита доступна на стоянке", Toast.LENGTH_SHORT).show();
        return false;
    }
}
