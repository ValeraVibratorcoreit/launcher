package com.haval.launcher;

import android.content.Context;
import android.util.Log;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Captures the launcher's own crashes to SharedPreferences so the next cold
 * start of {@link HomeActivity} can show what went wrong even with no adb or
 * logcat access in the car. {@link #install(Context)} wraps the process's
 * uncaught-exception handler (for crashes on any thread); {@link #record} is
 * for exceptions a try/catch already stopped from killing the activity.
 */
final class CrashLog {

    private static final String TAG = "HavalLauncher";
    private static final String PREFS = "crashlog";
    private static final String KEY = "last";
    private static volatile boolean installed;

    private CrashLog() {
    }

    static void install(Context context) {
        if (installed) {
            return;
        }
        installed = true;
        final Context appContext = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            record(appContext, "необработанное (" + thread.getName() + ")", error);
            if (previous != null) {
                previous.uncaughtException(thread, error);
            }
        });
    }

    static void record(Context context, String where, Throwable error) {
        try {
            StringWriter sw = new StringWriter();
            error.printStackTrace(new PrintWriter(sw));
            String stamp = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date());
            String text = stamp + "  " + where + "\n" + sw;
            // commit(), not apply(): during an uncaught exception the process is
            // killed as soon as this handler returns, and apply()'s async disk
            // write never lands — the crash would be lost exactly when needed.
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY, text).commit();
            Log.e(TAG, where, error);
            EventJournal.record("падение", where + " · " + error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage()));
        } catch (Throwable loggingFailed) {
            // The crash logger itself must never throw.
        }
    }

    static String readLast(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null);
    }

    static void clear(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply();
    }
}
