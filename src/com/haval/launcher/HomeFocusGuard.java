package com.haval.launcher;

import android.os.SystemClock;

/**
 * Bounded window after ignition in which the home screen is allowed to take
 * itself back to the front once the vendor Split/system bar has finished
 * initialising. Outside this window the launcher never fights the user for the
 * foreground.
 *
 * <p>Deliberately not armed by {@link HomeActivity#onResume()}: only a real
 * ignition event ({@code car.basic.power_mode}, boot/quick-boot) or the debug
 * "Split ready" broadcast opens the window. A re-created activity therefore
 * cannot extend it, and there is no path to a permanent start loop.
 */
final class HomeFocusGuard {

    /** Long enough to cover Split's late start and the bar animation. */
    private static final long WINDOW_MS = 30_000L;
    /** How long a user touch or our own screen change suppresses the guard. */
    private static final long SUPPRESS_MS = 8_000L;
    /** Minimum distance between two attempts. */
    private static final long RETRY_GAP_MS = 1_800L;
    /** Two attempts: ignition start and the late Split bar. Never more. */
    private static final int MAX_ATTEMPTS = 2;

    private static long windowUntilElapsed;
    private static long suppressUntilElapsed;
    private static long lastAttemptElapsed;
    private static int attempts;

    private HomeFocusGuard() {
    }

    /** Opens (or restarts) the post-ignition window. Called on ignition/boot only. */
    static synchronized void arm() {
        long now = SystemClock.elapsedRealtime();
        if (now > windowUntilElapsed) {
            attempts = 0;
            lastAttemptElapsed = 0L;
        }
        windowUntilElapsed = now + WINDOW_MS;
    }

    static synchronized boolean inWindow() {
        return SystemClock.elapsedRealtime() <= windowUntilElapsed;
    }

    static synchronized void suppress(long millis) {
        suppressUntilElapsed = Math.max(suppressUntilElapsed,
                SystemClock.elapsedRealtime() + millis);
    }

    static synchronized void suppressBriefly() {
        suppress(SUPPRESS_MS);
    }

    static synchronized boolean suppressed() {
        return SystemClock.elapsedRealtime() < suppressUntilElapsed;
    }

    /** Reserves one attempt; false when outside the window, suppressed or exhausted. */
    static synchronized boolean beginAttempt() {
        long now = SystemClock.elapsedRealtime();
        if (now > windowUntilElapsed || now < suppressUntilElapsed
                || attempts >= MAX_ATTEMPTS) {
            return false;
        }
        if (lastAttemptElapsed != 0L && now - lastAttemptElapsed < RETRY_GAP_MS) {
            return false;
        }
        attempts++;
        lastAttemptElapsed = now;
        return true;
    }

    /** Screen off / ignition off: stop any pending retry immediately. */
    static synchronized void disarm() {
        windowUntilElapsed = 0L;
        attempts = 0;
        lastAttemptElapsed = 0L;
    }
}
