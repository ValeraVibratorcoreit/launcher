package com.haval.launcher;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * In-memory ring buffer of the launcher's important events (drive-mode writes,
 * screensaver, adapter failures, crashes, layout saves, start/stop). It is
 * deliberately process-local: the head unit loses power with the ignition, so
 * anything on disk would either be stale or wear the eMMC. The "Диаг" screen
 * copies the buffer into its saved report on demand.
 *
 * <p>Every record also goes to logcat, so adb-only debugging keeps working
 * exactly as before.
 */
final class EventJournal {

    private static final String TAG = "HavalJournal";
    private static final int CAPACITY = 500;

    private static final ArrayDeque<Entry> ENTRIES = new ArrayDeque<Entry>(CAPACITY);
    private static final SimpleDateFormat ENTRY_STAMP =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final long PROCESS_STARTED_AT_MS = System.currentTimeMillis();

    private EventJournal() {
    }

    private static final class Entry {
        final long wallClockMs;
        final String category;
        final String message;

        Entry(long wallClockMs, String category, String message) {
            this.wallClockMs = wallClockMs;
            this.category = category;
            this.message = message;
        }
    }

    /** Appends one event, dropping the oldest when the ring is full. Never throws. */
    static void record(String category, String message) {
        try {
            Entry entry = new Entry(System.currentTimeMillis(),
                    category == null ? "общее" : category,
                    message == null ? "" : message);
            synchronized (ENTRIES) {
                if (ENTRIES.size() >= CAPACITY) {
                    ENTRIES.removeFirst();
                }
                ENTRIES.addLast(entry);
            }
            Log.i(TAG, entry.category + ": " + entry.message);
        } catch (Throwable journalFailed) {
            // The journal must never take a feature down with it.
        }
    }

    /** Wall-clock time of the first event of this session (class load). */
    static long sessionStartedAtMs() {
        return PROCESS_STARTED_AT_MS;
    }

    static int size() {
        synchronized (ENTRIES) {
            return ENTRIES.size();
        }
    }

    /** One line per event, oldest first: "HH:mm:ss.SSS  [категория] сообщение". */
    static String snapshot() {
        StringBuilder out = new StringBuilder();
        synchronized (ENTRIES) {
            for (Entry entry : ENTRIES) {
                String stamp;
                synchronized (ENTRY_STAMP) {
                    stamp = ENTRY_STAMP.format(new Date(entry.wallClockMs));
                }
                out.append(stamp).append("  [").append(entry.category).append("] ")
                        .append(entry.message).append('\n');
            }
        }
        return out.toString();
    }

    static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }
}
