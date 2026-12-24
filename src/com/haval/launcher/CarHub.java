package com.haval.launcher;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The one connection to {@code gwm_adapter} for the whole app. Every decoder
 * (car, radio, seats) registers its topics here; the hub keeps a single push
 * subscription plus a single 1 Hz poll over the union of topics (one binder
 * transaction per second instead of one per subsystem), de-duplicates values
 * coming from both paths and fans each change out to all listeners.
 *
 * <p>Listeners are called on a binder or poll thread; they must hop to the UI
 * thread themselves.
 */
public final class CarHub {

    private static final String TAG = "HavalLauncher";

    private final GwmAdapter adapter;
    private final Set<String> topics = new LinkedHashSet<String>();
    private final List<GwmAdapter.TopicListener> listeners =
            new CopyOnWriteArrayList<GwmAdapter.TopicListener>();
    private final Map<String, String> last = new HashMap<String, String>();
    private boolean started;

    CarHub(Context context) {
        this.adapter = new GwmAdapter(context.getApplicationContext());
    }

    public GwmAdapter adapter() {
        return adapter;
    }

    /** Adds topics to the subscription; restarts it if already running. */
    public synchronized void addTopics(List<String> ids) {
        if (topics.addAll(ids) && started) {
            subscribe();
        }
    }

    public void addListener(GwmAdapter.TopicListener listener) {
        listeners.add(listener);
    }

    /** Last known raw value of a topic, or null. */
    public synchronized String value(String id) {
        return last.get(id);
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        subscribe();
    }

    private void subscribe() {
        final List<String> ids = new ArrayList<String>(topics);
        GwmAdapter.TopicListener sink = this::deliver;
        adapter.unregister();
        boolean pushed = adapter.register(ids, sink);
        Log.i(TAG, "hub: " + ids.size() + " topics, push=" + pushed);
        // The poll always runs: not every firmware pushes every topic (radio and
        // comfort topics were seen only by polling). Duplicates are dropped below.
        ids.remove(WheelKeys.TOPIC);
        adapter.startPollFallback(ids, sink);
    }

    private void deliver(String id, String value) {
        if (id == null) {
            return;
        }
        String v = value == null ? "" : value;
        synchronized (this) {
            if (!WheelKeys.TOPIC.equals(id) && v.equals(last.get(id))) {
                return;
            }
            last.put(id, v);
            VehicleDiagnostics.recordTopic(id, v);
        }
        for (GwmAdapter.TopicListener listener : listeners) {
            try {
                listener.onTopic(id, v);
            } catch (Exception failed) {
                Log.w(TAG, "listener failed on " + id + ": " + failed);
            }
        }
    }

    public boolean set(String id, String value) {
        return adapter.set(id, value);
    }

    /** True when the vehicle adapter exists (a head unit, not the test phone). */
    public boolean adapterPresent() {
        return adapter.available();
    }
}
