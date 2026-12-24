package com.haval.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * The "Диаг" report: one plain-text file the driver can copy off the head unit
 * with any file manager. Nothing is sent anywhere — the file is only written to
 * Download/haval-logs/ (or /sdcard/haval-logs/ when Download is unavailable).
 *
 * <p>Storage rules:
 * <ul>
 *   <li>API 29+: MediaStore.Downloads — no runtime permission needed, works
 *       with scoped storage on targetSdk 34.</li>
 *   <li>API 28 and older: direct File write, needs WRITE_EXTERNAL_STORAGE
 *       (requested by DiagnosticsActivity on first save).</li>
 *   <li>If both public locations fail, the app-specific external dir is the
 *       last resort so the button always produces a file.</li>
 * </ul>
 *
 * <p>Privacy: VIN / ICCID / IMEI / serial / privateIds values are masked both
 * by key name and by value shape, so a topic that happens to carry one never
 * leaks it into the report.
 */
final class DiagReport {

    private static final String TAG = "HavalLauncher";
    static final String DIR_NAME = "haval-logs";

    private static final int LOGCAT_MAX_LINES = 200;
    private static final int PREFS_VALUE_MAX_CHARS = 400;

    private DiagReport() {
    }

    // ---- report body -------------------------------------------------------

    /** Builds the whole report. Blocking (binder read + logcat); call off the UI thread. */
    static String build(Context context, GwmAdapter adapter, List<String> topicIds) {
        StringBuilder out = new StringBuilder(16 * 1024);
        long now = System.currentTimeMillis();

        out.append("HAVAL launcher — отчёт диагностики\n");
        out.append("==================================\n\n");
        section(out, "Время", () -> appendTime(out, now));
        section(out, "Устройство", () -> appendDevice(out, context));
        section(out, "gwm_adapter", () -> appendAdapter(out, adapter, topicIds));
        section(out, "Стопы приборки", () -> out.append(Car.get(context).clusterLamps.status()).append('\n'));
        section(out, "Топики gwm_adapter", () -> appendTopics(out, adapter, topicIds));
        section(out, "Последнее падение (CrashLog)", () -> appendCrash(out, context));
        section(out, "Logcat процесса", () -> appendLogcat(out));
        section(out, "Раскладка (LayoutStore)", () -> appendLayouts(out, context));
        section(out, "Настройки (SharedPreferences)", () -> appendPrefs(out, context));
        section(out, "Журнал событий сессии", () -> appendJournal(out));
        out.append("\n== Конец отчёта ==\n");
        return out.toString();
    }

    private interface Section {
        void append() throws Exception;
    }

    private static void section(StringBuilder out, String title, Section body) {
        out.append("-- ").append(title).append(' ')
                .append(dashes(title)).append('\n');
        try {
            body.append();
        } catch (Throwable failed) {
            out.append("(секция недоступна: ").append(describe(failed)).append(")\n");
            Log.w(TAG, "diag report section failed: " + title, failed);
        }
        out.append('\n');
    }

    private static String dashes(String title) {
        int width = Math.max(4, 62 - title.length());
        StringBuilder sb = new StringBuilder(width);
        for (int i = 0; i < width; i++) {
            sb.append('-');
        }
        return sb.toString();
    }

    private static void appendTime(StringBuilder out, long now) {
        SimpleDateFormat stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        out.append("Сохранено: ").append(stamp.format(new Date(now)))
                .append(" (").append(TimeZone.getDefault().getID()).append(")\n");

        // android.os.Process.getStartElapsedRealtime(): API 24+, precise even
        // when the process was started by the boot receiver (no Activity yet).
        long uptimeMs = 0L;
        try {
            uptimeMs = SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime();
        } catch (Throwable unavailable) {
            uptimeMs = now - EventJournal.sessionStartedAtMs();
        }
        out.append("Время работы лаунчера: ").append(formatDuration(uptimeMs)).append('\n');
        out.append("Журнал событий ведётся с: ")
                .append(stamp.format(new Date(EventJournal.sessionStartedAtMs()))).append('\n');
        try {
            out.append("PID: ").append(android.os.Process.myPid()).append('\n');
        } catch (Throwable ignored) {
            // Process.myPid is trivial, but a section must never abort the report.
        }
    }

    private static String formatDuration(long ms) {
        if (ms < 0L) {
            ms = 0L;
        }
        long totalSeconds = ms / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        return hours + " ч " + String.format(Locale.US, "%02d", minutes) + " мин "
                + String.format(Locale.US, "%02d", seconds) + " с";
    }

    private static void appendDevice(StringBuilder out, Context context) {
        out.append("Пакет: ").append(context.getPackageName()).append('\n');
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            out.append("Версия лаунчера: ").append(info.versionName)
                    .append(" (versionCode ").append(info.getLongVersionCode()).append(")\n");
        } catch (Throwable e) {
            out.append("Версия лаунчера: недоступна (").append(describe(e)).append(")\n");
        }
        out.append("Build.MODEL: ").append(Build.MODEL).append('\n');
        out.append("Build.MANUFACTURER: ").append(Build.MANUFACTURER).append('\n');
        out.append("Build.DEVICE: ").append(Build.DEVICE).append('\n');
        out.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        out.append("Build.FINGERPRINT: ").append(Build.FINGERPRINT).append('\n');

        // Reader firmware usually only exposes itself through SystemProperties;
        // Build.DISPLAY is the same value on most GWM units but not all.
        appendProp(out, "ro.build.display.id", "Прошивка (ro.build.display.id)");
        appendProp(out, "ro.build.version.incremental", "Сборка (ro.build.version.incremental)");
        appendProp(out, "ro.build.description", "Описание сборки");
        appendProp(out, "ro.product.build.id", "ro.product.build.id");
        appendProp(out, "ro.hardware", "Платформа (ro.hardware)");
        if (Build.DISPLAY != null && !Build.DISPLAY.isEmpty()) {
            out.append("Build.DISPLAY: ").append(Build.DISPLAY).append('\n');
        }

        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int smallestDp = context.getResources().getConfiguration().smallestScreenWidthDp;
        out.append("Экран (окно приложения): ").append(metrics.widthPixels).append('x')
                .append(metrics.heightPixels).append(" px, ").append(metrics.densityDpi)
                .append(" dpi, smallestWidth ").append(smallestDp).append(" dp\n");
        try {
            android.view.WindowManager wm = (android.view.WindowManager)
                    context.getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics real = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(real);
            out.append("Экран (физический): ").append(real.widthPixels).append('x')
                    .append(real.heightPixels).append(" px, ").append(real.densityDpi)
                    .append(" dpi\n");
        } catch (Throwable noRealMetrics) {
            out.append("Экран (физический): недоступен (")
                    .append(describe(noRealMetrics)).append(")\n");
        }
        out.append("Ориентация сейчас: ")
                .append(Ui.isPortrait(context) ? "портрет" : "альбом").append('\n');
    }

    private static void appendProp(StringBuilder out, String key, String label) {
        String value = readSystemProperty(key);
        if (value != null && !value.isEmpty()) {
            out.append(label).append(": ").append(value).append('\n');
        }
    }

    /** android.os.SystemProperties is hidden; reflection is the only route from an app. */
    private static String readSystemProperty(String key) {
        try {
            Class<?> properties = Class.forName("android.os.SystemProperties");
            Method get = properties.getMethod("get", String.class);
            Object value = get.invoke(null, key);
            return value == null ? null : value.toString();
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private static void appendAdapter(StringBuilder out, GwmAdapter adapter, List<String> ids) {
        // read() resolves the binder; check after it so a cold start reports
        // "alive" exactly when the topic snapshot below actually worked.
        Map<String, String> values = adapter.read(ids);
        boolean alive = adapter.isBinderAlive();
        out.append("binder: ").append(alive ? "alive" : "NOT found").append('\n');
        out.append("топиков запрошено: ").append(ids.size())
                .append(", ответов: ").append(values.size()).append('\n');
        if (!alive) {
            out.append("Причина: служба gwm_adapter не опубликована в ServiceManager\n");
        }
    }

    private static void appendTopics(StringBuilder out, GwmAdapter adapter, List<String> ids) {
        Map<String, String> values = adapter.read(ids);
        for (String id : ids) {
            String value = values.get(id);
            out.append(id).append("\n  = ")
                    .append(value == null ? "—" : maskSensitive(id, value)).append("\n\n");
        }
    }

    private static void appendCrash(StringBuilder out, Context context) {
        String last = CrashLog.readLast(context);
        if (last == null || last.trim().isEmpty()) {
            out.append("падений не зафиксировано\n");
            return;
        }
        out.append(last).append('\n');
    }

    private static void appendLogcat(StringBuilder out) {
        Process logcat = null;
        try {
            logcat = Runtime.getRuntime().exec(new String[]{
                    "logcat", "-d", "-v", "time", "--pid=" + android.os.Process.myPid()});
            // --pid exists on API 24+ and is scoped to our own process, so no
            // READ_LOGS is required. If the dump is slow, keep what arrived.
            boolean finished = logcat.waitFor(3, TimeUnit.SECONDS);
            if (!finished) {
                logcat.destroy();
                out.append("(logcat не завершился за 3 с — ниже то, что успел отдать)\n");
            }
            ArrayDeque<String> tail = new ArrayDeque<String>(LOGCAT_MAX_LINES);
            int lines = 0;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    logcat.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null && lines < 20000) {
                    tail.addLast(line);
                    if (tail.size() > LOGCAT_MAX_LINES) {
                        tail.removeFirst();
                    }
                    lines++;
                }
            }
            if (tail.isEmpty()) {
                out.append("(logcat не отдал строк — чтение лога запрещено на этой прошивке)\n");
                return;
            }
            out.append("(последние ").append(tail.size()).append(" строк)\n");
            for (String line : tail) {
                out.append(line).append('\n');
            }
        } catch (Throwable failed) {
            // A locked-down firmware may hide logcat from apps; the report is
            // still useful without it.
            out.append("(logcat недоступен: ").append(describe(failed)).append(")\n");
        } finally {
            if (logcat != null) {
                try {
                    logcat.destroy();
                } catch (Throwable ignored) {
                    // Already gone.
                }
            }
        }
    }

    private static void appendLayouts(StringBuilder out, Context context) {
        appendLayout(out, context, false);
        appendLayout(out, context, true);
    }

    private static void appendLayout(StringBuilder out, Context context, boolean portrait) {
        LayoutStore.Layout layout = new LayoutStore(context, portrait).load();
        out.append(portrait ? "Портретная" : "Альбомная").append(": сетка ")
                .append(layout.cols).append('x').append(layout.rows).append('\n');
        for (Map.Entry<String, LayoutStore.Cell> entry : layout.cells.entrySet()) {
            LayoutStore.Cell cell = entry.getValue();
            out.append("  ").append(entry.getKey())
                    .append(": col=").append(cell.col)
                    .append(" row=").append(cell.row)
                    .append(" w=").append(cell.w)
                    .append(" h=").append(cell.h)
                    .append(" visible=").append(cell.visible).append('\n');
        }
        out.append("  остров: x=").append(String.format(Locale.US, "%.3f", layout.islandX))
                .append(" y=").append(String.format(Locale.US, "%.3f", layout.islandY))
                .append(" size=").append(String.format(Locale.US, "%.2f", layout.islandSize))
                .append('\n');
    }

    /** All SharedPreferences files except the crash log (shown as its own section). */
    private static void appendPrefs(StringBuilder out, Context context) {
        File dir = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            out.append("(нет сохранённых настроек)\n");
            return;
        }
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        for (File file : files) {
            String name = file.getName();
            if (!name.endsWith(".xml")) {
                continue;
            }
            name = name.substring(0, name.length() - 4);
            if ("crashlog".equals(name) || LocalAdbActivity.HISTORY_PREFS.equals(name)) {
                continue;
            }
            Map<String, ?> values;
            try {
                values = context.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            } catch (Throwable unreadable) {
                out.append('[').append(name).append("] (не читается: ")
                        .append(describe(unreadable)).append(")\n");
                continue;
            }
            out.append('[').append(name).append("] ").append(values.size()).append(" ключ(ей)\n");
            for (Map.Entry<String, ?> entry : new TreeMap<String, Object>(
                    castMap(values)).entrySet()) {
                out.append("  ").append(entry.getKey()).append(" = ")
                        .append(maskSensitive(entry.getKey(), stringify(entry.getValue())))
                        .append('\n');
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<String, ?> source) {
        return (Map<String, Object>) source;
    }

    private static String stringify(Object value) {
        String text;
        if (value instanceof Set) {
            text = value.toString();
        } else {
            text = String.valueOf(value);
        }
        if (text.length() > PREFS_VALUE_MAX_CHARS) {
            text = text.substring(0, PREFS_VALUE_MAX_CHARS) + "… (обрезано)";
        }
        return text;
    }

    private static void appendJournal(StringBuilder out) {
        out.append("записей: ").append(EventJournal.size()).append('\n');
        String journal = EventJournal.snapshot();
        if (journal.isEmpty()) {
            out.append("(журнал пуст)\n");
        } else {
            out.append(journal);
        }
    }

    // ---- privacy masking ---------------------------------------------------

    private static final String[] SENSITIVE_TOKENS = {
            "vin", "sn", "iccid", "imei", "meid", "serial", "serialno", "sim", "simid",
            "msisdn", "privateid", "privateids", "phone", "number"
    };

    /**
     * Masks a value when its key/topic name says it is an identifier, or when
     * the value itself has a VIN/ICCID shape (a misnamed topic must not leak
     * either). Everything else is printed as-is — including every diagnostic
     * value the topic viewer shows.
     */
    static String maskSensitive(String keyOrTopic, String value) {
        if (value == null) {
            return null;
        }
        if (isSensitiveName(keyOrTopic)) {
            return maskedNote(value);
        }
        String trimmed = value.trim();
        if (looksLikeVin(trimmed) || looksLikeIccid(trimmed)) {
            return maskedNote(trimmed);
        }
        return value;
    }

    private static boolean isSensitiveName(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.US);
        if (lower.contains("privateid")) {
            return true;
        }
        // Token-boundary match: "screensaver" must not hit "sn", "sim" must not
        // hit "simple".
        StringBuilder pattern = new StringBuilder();
        for (String token : SENSITIVE_TOKENS) {
            if (pattern.length() > 0) {
                pattern.append('|');
            }
            pattern.append(token);
        }
        return lower.matches(".*(^|[._\\-/])(?:" + pattern + ")([._\\-/]|$).*");
    }

    private static String maskedNote(String value) {
        return "[скрыто, " + value.length() + " симв.]";
    }

    private static boolean looksLikeVin(String value) {
        if (value.length() != 17) {
            return false;
        }
        boolean hasDigit = false;
        boolean hasLetter = false;
        for (int i = 0; i < value.length(); i++) {
            char c = Character.toUpperCase(value.charAt(i));
            if (c >= '0' && c <= '9') {
                hasDigit = true;
            } else if ((c >= 'A' && c <= 'Z') && c != 'I' && c != 'O' && c != 'Q') {
                hasLetter = true;
            } else {
                return false;
            }
        }
        return hasDigit && hasLetter;
    }

    private static boolean looksLikeIccid(String value) {
        if (value.length() < 18 || value.length() > 22) {
            return false;
        }
        // Real ICCIDs start with 89 (ITU E.118); requiring that keeps 19-digit
        // longs (weather lat/lon are stored as double bits) out of the mask.
        if (!value.startsWith("89")) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    // ---- file writing ------------------------------------------------------

    /**
     * Writes the report as UTF-8 and returns the full user-visible path.
     * Throws only when every location (public Download, /sdcard, app dir) failed.
     */
    static String write(Context context, String text) throws Exception {
        String fileName = "haval-report-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        List<String> failures = new ArrayList<String>();

        if (Build.VERSION.SDK_INT >= 29) {
            try {
                writeViaMediaStore(context, fileName, bytes);
                return publicPath(fileName);
            } catch (Throwable mediaFailed) {
                failures.add("MediaStore: " + describe(mediaFailed));
                Log.w(TAG, "diag report: MediaStore write failed", mediaFailed);
            }
        }

        // Legacy path (API 28 and older with WRITE_EXTERNAL_STORAGE; newer
        // builds without it land here only after a MediaStore failure).
        File downloadDir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), DIR_NAME);
        try {
            writeFile(new File(downloadDir, fileName), bytes);
            return new File(downloadDir, fileName).getAbsolutePath();
        } catch (Throwable downloadFailed) {
            failures.add("Download: " + describe(downloadFailed));
        }

        File fallbackDir = new File(Environment.getExternalStorageDirectory(), DIR_NAME);
        try {
            writeFile(new File(fallbackDir, fileName), bytes);
            return new File(fallbackDir, fileName).getAbsolutePath();
        } catch (Throwable fallbackFailed) {
            failures.add("/sdcard/" + DIR_NAME + ": " + describe(fallbackFailed));
        }

        // Last resort: the app's own external dir. Still reachable for this app
        // and through adb, so the user does not lose the report entirely.
        File appDir = context.getExternalFilesDir(null);
        if (appDir == null) {
            appDir = context.getFilesDir();
        }
        File appLogs = new File(appDir, DIR_NAME);
        try {
            writeFile(new File(appLogs, fileName), bytes);
            return new File(appLogs, fileName).getAbsolutePath();
        } catch (Throwable appDirFailed) {
            failures.add("папка приложения: " + describe(appDirFailed));
        }

        throw new IOException("не удалось записать отчёт — " + joinFailures(failures));
    }

    @android.annotation.TargetApi(29)
    private static void writeViaMediaStore(Context context, String fileName, byte[] bytes)
            throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + DIR_NAME);
        Uri uri = context.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("MediaStore не создал запись");
        }
        try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
            if (out == null) {
                throw new IOException("MediaStore не открыл поток записи");
            }
            out.write(bytes);
            out.flush();
        } catch (Exception writeFailed) {
            try {
                context.getContentResolver().delete(uri, null, null);
            } catch (Throwable ignored) {
                // Leave the empty row rather than mask the original failure.
            }
            throw writeFailed;
        }
    }

    private static void writeFile(File target, byte[] bytes) throws Exception {
        File dir = target.getParentFile();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
            throw new IOException("не удалось создать папку " + dir);
        }
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(bytes);
            out.flush();
        }
    }

    /** Path a file manager shows for Download/haval-logs/<name>. */
    private static String publicPath(String fileName) {
        return new File(new File(Environment.getExternalStorageDirectory(),
                Environment.DIRECTORY_DOWNLOADS), DIR_NAME + "/" + fileName).getAbsolutePath();
    }

    private static String joinFailures(List<String> failures) {
        StringBuilder sb = new StringBuilder();
        for (String failure : failures) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(failure);
        }
        return sb.toString();
    }

    private static String describe(Throwable error) {
        if (error == null) {
            return "неизвестная ошибка";
        }
        String message = error.getMessage();
        if (message == null || message.isEmpty()) {
            return error.getClass().getSimpleName();
        }
        return error.getClass().getSimpleName() + ": " + message;
    }
}
