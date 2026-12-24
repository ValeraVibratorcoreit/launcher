package com.haval.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Everything the person set up, in one JSON file: every SharedPreferences file
 * (themes, layout, dock, autoheat, places, …) with value types, plus the
 * journals (trips, health, songs). Written to a place the person picks (a USB
 * stick via the system file picker) or, when the head unit has no picker, to
 * Download/HavalLauncher.
 */
final class Backup {

    static final String DIR = "HavalLauncher";
    private static final int VERSION = 1;

    private Backup() {
    }

    static String fileName() {
        return "haval-launcher-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
                .format(new Date()) + ".json";
    }

    static String export(Context context) throws Exception {
        JSONObject prefs = new JSONObject();
        File dir = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName();
                if (!name.endsWith(".xml")) {
                    continue;
                }
                name = name.substring(0, name.length() - 4);
                JSONObject values = new JSONObject();
                for (Map.Entry<String, ?> e : context.getSharedPreferences(name,
                        Context.MODE_PRIVATE).getAll().entrySet()) {
                    Object v = e.getValue();
                    JSONObject typed = new JSONObject();
                    if (v instanceof Boolean) {
                        typed.put("t", "b");
                    } else if (v instanceof Integer) {
                        typed.put("t", "i");
                    } else if (v instanceof Long) {
                        typed.put("t", "l");
                    } else if (v instanceof Float) {
                        typed.put("t", "f");
                    } else if (v instanceof Set) {
                        typed.put("t", "ss");
                        v = new JSONArray((Set<?>) v);
                    } else {
                        typed.put("t", "s");
                        v = String.valueOf(v);
                    }
                    typed.put("v", v instanceof Float ? (double) (Float) v : v);
                    values.put(e.getKey(), typed);
                }
                prefs.put(name, values);
            }
        }
        JSONObject docs = new JSONObject();
        for (String name : Store.FILES) {
            File f = new File(context.getFilesDir(), name);
            if (f.exists()) {
                docs.put(name, new JSONObject(Store.readText(f)));
            }
        }
        // Read-only yearly archives live beside the journals; include them so a
        // restore does not silently lose past years.
        File[] archives = context.getFilesDir().listFiles(
                (parentDir, fileName) -> TripArchive.isArchiveName(fileName));
        if (archives != null) {
            for (File archive : archives) {
                docs.put(archive.getName(), new JSONObject(Store.readText(archive)));
            }
        }
        return new JSONObject().put("app", "haval-launcher").put("version", VERSION)
                .put("created", System.currentTimeMillis())
                .put("prefs", prefs).put("files", docs).toString(1);
    }

    /** Replaces the current settings with the file's. Restart the process afterwards. */
    static void restore(Context context, String text) throws Exception {
        JSONObject root = new JSONObject(text);
        if (!"haval-launcher".equals(root.optString("app"))) {
            throw new IllegalArgumentException("это не резервная копия лаунчера");
        }
        if (root.getInt("version") != VERSION) {
            throw new IllegalArgumentException("неподдерживаемая версия резервной копии");
        }
        // Validate the entire input before committing even the first preferences file.
        ArrayList<SharedPreferences.Editor> edits = new ArrayList<>();
        JSONObject docs = root.has("files") ? root.getJSONObject("files") : new JSONObject();
        Iterator<String> docNames = docs.keys();
        while (docNames.hasNext()) {
            String name = docNames.next();
            if (!TripArchive.isArchiveName(name) && !java.util.Arrays.asList(Store.FILES).contains(name)) {
                throw new IllegalArgumentException("неизвестный файл в резервной копии");
            }
            docs.getJSONObject(name);
        }
        JSONObject prefs = root.getJSONObject("prefs");
        Iterator<String> names = prefs.keys();
        while (names.hasNext()) {
            String name = names.next();
            if (!name.matches("[a-zA-Z0-9._-]+")) {
                throw new IllegalArgumentException("неверное имя настроек");
            }
            JSONObject values = prefs.getJSONObject(name);
            SharedPreferences.Editor ed = context.getSharedPreferences(name,
                    Context.MODE_PRIVATE).edit().clear();
            Iterator<String> keys = values.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject typed = values.getJSONObject(key);
                switch (typed.optString("t")) {
                    case "b": ed.putBoolean(key, typed.getBoolean("v")); break;
                    case "i": ed.putInt(key, typed.getInt("v")); break;
                    case "l": ed.putLong(key, typed.getLong("v")); break;
                    case "f": ed.putFloat(key, (float) typed.getDouble("v")); break;
                    case "ss": {
                        Set<String> set = new HashSet<String>();
                        JSONArray a = typed.getJSONArray("v");
                        for (int i = 0; i < a.length(); i++) {
                            set.add(a.getString(i));
                        }
                        ed.putStringSet(key, set);
                        break;
                    }
                    case "s": ed.putString(key, typed.getString("v")); break;
                    default: throw new IllegalArgumentException("неизвестный тип настройки");
                }
            }
            // Restoring a pair must never opt this device into autonomous launching.
            if ("split_pair".equals(name)) ed.putBoolean("auto", false).putBoolean("local", false);
            edits.add(ed);
        }
        for (SharedPreferences.Editor edit : edits) {
            if (!edit.commit()) throw new java.io.IOException("не удалось записать настройки");
        }
        docNames = docs.keys();
        while (docNames.hasNext()) {
            String name = docNames.next();
            if (!Store.writeNow(context.getFilesDir(), name, docs.getJSONObject(name).toString())) {
                throw new java.io.IOException("не удалось записать " + name);
            }
        }
    }

    // ---- fallback location when there is no system file picker -------------

    /** Writes into Download/HavalLauncher; returns a readable location. */
    static String writeToDownloads(Context context, String name, String text) throws Exception {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + DIR);
            Uri uri = context.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) {
                throw new IllegalStateException("хранилище недоступно");
            }
            try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                out.write(data);
            }
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IllegalStateException("нет доступа к памяти");
            }
            try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
                out.write(data);
            }
        }
        return Environment.DIRECTORY_DOWNLOADS + "/" + DIR + "/" + name;
    }

    /** Newest backup in Download/HavalLauncher, or null. */
    static String readNewestFromDownloads(Context context) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            String[] cols = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME};
            try (android.database.Cursor c = context.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, cols,
                    MediaStore.MediaColumns.DISPLAY_NAME + " LIKE 'haval-launcher-%'", null,
                    MediaStore.MediaColumns.DISPLAY_NAME + " DESC")) {
                if (c == null || !c.moveToFirst()) {
                    return null;
                }
                Uri uri = android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                return readUri(context, uri);
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), DIR);
        File[] files = dir.listFiles((d, n) -> n.startsWith("haval-launcher-"));
        if (files == null || files.length == 0) {
            return null;
        }
        java.util.Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        return Store.readText(files[0]);
    }

    static String readUri(Context context, Uri uri) throws Exception {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static void writeUri(Context context, Uri uri, String text) throws Exception {
        try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt")) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
