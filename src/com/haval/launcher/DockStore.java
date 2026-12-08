package com.haval.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Persists the home-screen dock as an ordered list of {@code package/class}
 * entries and answers which launchable apps are installed. The dock is the
 * user's: apps can be removed and installed ones added (AppPickerActivity).
 */
public final class DockStore {

    private static final String PREFS = "dock";
    private static final String KEY_ENTRIES = "entries";
    private static final String SEP = "\n";
    private static final int DEFAULT_MAX = 6;

    private final Context context;
    private final SharedPreferences prefs;

    public static final class Entry {
        public final String pkg;
        public final String cls;

        Entry(String pkg, String cls) {
            this.pkg = pkg;
            this.cls = cls;
        }

        public String key() {
            return pkg + "/" + cls;
        }

        static Entry parse(String key) {
            int slash = key.indexOf('/');
            if (slash <= 0 || slash >= key.length() - 1) {
                return null;
            }
            return new Entry(key.substring(0, slash), key.substring(slash + 1));
        }
    }

    public DockStore(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<Entry> load() {
        String stored = prefs.getString(KEY_ENTRIES, null);
        List<Entry> entries = new ArrayList<Entry>();
        if (stored == null) {
            entries = defaults();
            save(entries);
            return entries;
        }
        for (String key : stored.split(SEP)) {
            if (key.trim().isEmpty()) {
                continue;
            }
            Entry entry = Entry.parse(key.trim());
            if (entry != null && isInstalled(entry)) {
                entries.add(entry);
            }
        }
        return entries;
    }

    public void save(List<Entry> entries) {
        StringBuilder builder = new StringBuilder();
        for (Entry entry : entries) {
            if (builder.length() > 0) {
                builder.append(SEP);
            }
            builder.append(entry.key());
        }
        prefs.edit().putString(KEY_ENTRIES, builder.toString()).apply();
    }

    public void add(Entry entry) {
        List<Entry> entries = load();
        for (Entry existing : entries) {
            if (existing.key().equals(entry.key())) {
                return;
            }
        }
        entries.add(entry);
        save(entries);
    }

    public void remove(String key) {
        List<Entry> entries = load();
        List<Entry> kept = new ArrayList<Entry>();
        for (Entry entry : entries) {
            if (!entry.key().equals(key)) {
                kept.add(entry);
            }
        }
        save(kept);
    }

    public boolean isInstalled(Entry entry) {
        PackageManager pm = context.getPackageManager();
        Intent intent = new Intent();
        intent.setClassName(entry.pkg, entry.cls);
        return pm.resolveActivity(intent, 0) != null;
    }

    /** All launchable apps, label-sorted, excluding this launcher itself. */
    public List<Entry> installedLaunchable() {
        PackageManager pm = context.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
        List<ResolveInfo> sorted = new ArrayList<ResolveInfo>(resolved);
        Collections.sort(sorted, new Comparator<ResolveInfo>() {
            @Override
            public int compare(ResolveInfo a, ResolveInfo b) {
                return a.loadLabel(pm).toString().compareToIgnoreCase(b.loadLabel(pm).toString());
            }
        });
        List<Entry> out = new ArrayList<Entry>();
        Set<String> seen = new LinkedHashSet<String>();
        String self = context.getPackageName();
        for (ResolveInfo info : sorted) {
            if (info.activityInfo == null || self.equals(info.activityInfo.packageName)) {
                continue;
            }
            Entry entry = new Entry(info.activityInfo.packageName, info.activityInfo.name);
            if (seen.add(entry.key())) {
                out.add(entry);
            }
        }
        return out;
    }

    private List<Entry> defaults() {
        List<Entry> installed = installedLaunchable();
        List<Entry> chosen = new ArrayList<Entry>();
        // Prefer GWM Split if present, then fill with the first launchable apps.
        for (Entry entry : installed) {
            if (entry.pkg.contains("t500_split") || entry.pkg.contains("altaysoft")) {
                chosen.add(entry);
                break;
            }
        }
        for (Entry entry : installed) {
            if (chosen.size() >= DEFAULT_MAX) {
                break;
            }
            boolean already = false;
            for (Entry picked : chosen) {
                if (picked.key().equals(entry.key())) {
                    already = true;
                    break;
                }
            }
            if (!already) {
                chosen.add(entry);
            }
        }
        return chosen;
    }
}
