package com.haval.launcher;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small JSON documents in the app's files dir (trip log, car health, song
 * history). Writes are atomic (temp file + rename) and done off the UI thread,
 * so a power cut — the head unit loses power with the ignition — never leaves
 * a half-written file.
 */
final class Store {

    static final String[] FILES = {"triplog.json", "health.json", "songs.json"};

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private Store() {
    }

    static JSONObject read(Context context, String name) {
        File file = new File(context.getFilesDir(), name);
        if (!file.exists()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(readText(file));
        } catch (Exception corrupt) {
            Log.w("HavalLauncher", "store " + name + " unreadable: " + corrupt);
            return new JSONObject();
        }
    }

    static String readText(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            return new String(data, 0, off, StandardCharsets.UTF_8);
        }
    }

    /** Queues an atomic write of a snapshot (the JSON is serialised now, on the caller). */
    static void write(Context context, final String name, JSONObject json) {
        final String text = json.toString();
        final File dir = context.getFilesDir();
        IO.execute(() -> writeNow(dir, name, text));
    }

    static boolean writeNow(File dir, String name, String text) {
        File tmp = new File(dir, name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception failed) {
            Log.w("HavalLauncher", "store " + name + " write failed: " + failed);
            return false;
        }
        if (!tmp.renameTo(new File(dir, name))) {
            Log.w("HavalLauncher", "store " + name + " rename failed");
            return false;
        }
        return true;
    }
}
