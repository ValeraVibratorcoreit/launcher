package com.haval.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Process-wide car model: the shared {@link CarHub}, the decoders built on it,
 * the seat-heating autopilot and the alert monitor. It lives as long as the
 * launcher process (started from the home screen and on boot), so automations
 * and alert tracking keep working while another app is in front.
 *
 * <p>Short user-facing notices ("events") are published here and shown by the
 * home screen's island; events raised while no screen listens are kept for
 * {@link #PENDING_TTL_MS} and delivered when it comes back.
 */
public final class Car {

    private static final long PENDING_TTL_MS = 30_000L;

    /** A notice for the island. {@code sticky} = keep a marker until {@link #resolveKey} clears it. */
    public static final class Event {
        public final String key;
        public final String title;
        public final String subtitle;
        public final int level;
        public final boolean sticky;
        final long time = System.currentTimeMillis();

        public static final int INFO = 0;
        public static final int WARN = 1;
        public static final int CRITICAL = 2;

        public Event(String key, String title, String subtitle, int level, boolean sticky) {
            this.key = key;
            this.title = title;
            this.subtitle = subtitle;
            this.level = level;
            this.sticky = sticky;
        }
    }

    public interface EventListener {
        void onEvent(Event event);

        /** A sticky event's condition has cleared. */
        void onResolved(String key);
    }

    private static Car instance;

    public final CarHub hub;
    public final CarRepository car;
    public final RadioController radio;
    public final SeatHeatController seats;
    public final AutoHeat autoHeat;
    public final AlertMonitor alerts;
    public final MediaHub media;
    public final TripLog trips;
    public final CarHealth health;
    public final WheelKeys wheel;
    public final SongLog songs;
    public final IgnitionMonitor ignition;
    final Updates updates;

    private final Context app;
    private final IslandOverlay overlay;

    private final Handler main = new Handler(Looper.getMainLooper());
    final ClusterLamps clusterLamps = new ClusterLamps(main);
    private final List<EventListener> eventListeners = new CopyOnWriteArrayList<EventListener>();
    private final ArrayDeque<Event> pending = new ArrayDeque<Event>();

    public static synchronized Car get(Context context) {
        if (instance == null) {
            instance = new Car(context.getApplicationContext());
        }
        return instance;
    }

    private Car(Context app) {
        this.app = app;
        overlay = new IslandOverlay(app);
        hub = new CarHub(app);
        car = new CarRepository(hub);
        radio = new RadioController(hub, app);
        seats = new SeatHeatController(hub);
        autoHeat = new AutoHeat(app, this);
        alerts = new AlertMonitor(this);
        media = new MediaHub(app);
        media.addListener(track -> {
            if (track != null && track.playing) radio.onOtherPlayerStarted();
        });
        trips = new TripLog(app, this);
        // Snapshot a finished year before the live log can evict its oldest
        // trips (400-entry cap). No-op while the current year is still open.
        TripArchive.ensureArchives(app, trips.trips(), trips.refuels());
        health = new CarHealth(app, this);
        wheel = new WheelKeys(app, this);
        songs = new SongLog(app, this);
        // Must be created before hub.start(): it adds car.basic.power_mode to
        // the single subscription/poll and launches the home screen on ACC ON.
        ignition = new IgnitionMonitor(app, hub);
        updates = new Updates(app, this);
        hub.addTopics(VehicleDiagnostics.EXTRA_TOPICS);
        hub.start();
    }

    // ---- events ------------------------------------------------------------

    /**
     * Thread-safe: delivered on the main thread. With the home screen hidden
     * the event goes to the island over other apps; only if that is not
     * possible is it kept for the home screen.
     */
    public void post(final Event event) {
        main.post(() -> {
            if (eventListeners.isEmpty()) {
                int accent;
                try {
                    accent = new ThemeStore(app).resolve(car.state()).accent;
                } catch (Exception noTheme) {
                    accent = 0xff4fd1b0;
                }
                if (overlay.show(event, accent)) {
                    return;
                }
                pending.add(event);
                while (pending.size() > 5) {
                    pending.poll();
                }
                return;
            }
            for (EventListener l : eventListeners) {
                l.onEvent(event);
            }
        });
    }

    /** Returns true only when the update can be shown now. Main thread only. */
    boolean showUpdate(Event event) {
        if (eventListeners.isEmpty()) {
            return overlay.show(event, new ThemeStore(app).resolve(car.state()).accent);
        }
        for (EventListener listener : eventListeners) {
            listener.onEvent(event);
        }
        return true;
    }

    public void resolveKey(final String key) {
        main.post(() -> {
            java.util.Iterator<Event> it = pending.iterator();
            while (it.hasNext()) {
                if (it.next().key.equals(key)) {
                    it.remove();
                }
            }
            for (EventListener l : eventListeners) {
                l.onResolved(key);
            }
        });
    }

    /** Main thread only. Replays recent events, then still-active sticky alerts. */
    public void addEventListener(EventListener listener) {
        overlay.dismiss();
        eventListeners.add(listener);
        long now = System.currentTimeMillis();
        while (!pending.isEmpty()) {
            Event e = pending.poll();
            if (now - e.time < PENDING_TTL_MS) {
                listener.onEvent(e);
            }
        }
        alerts.replayActiveSticky(listener);
        updates.announce();
    }

    public void removeEventListener(EventListener listener) {
        eventListeners.remove(listener);
    }

    Handler mainHandler() {
        return main;
    }
}
