package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.preference.PreferenceManager;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Binder client for the shared {@code gwm_adapter} service, reused from the
 * RadioBridge contract but generalised for any {@code car.*}/{@code sys.*} topic.
 *
 * <ul>
 *   <li>tx1 getData(RequestData) → String[] values</li>
 *   <li>tx2 setData(RequestData) → int (1 = accepted)</li>
 *   <li>tx3 registerDataChangeListener → int (push subscription)</li>
 *   <li>tx4 unregisterDataChangeListener → int</li>
 * </ul>
 *
 * <p>RequestData parcel layout: {@code int present, String packageName,
 * String[] ids, String[] values, int sync}.
 *
 * <p>Writes need SET_DATA (privileged|signature). On V35 the permission is
 * checked against the client-supplied packageName instead of the calling UID,
 * so {@link #set} first writes as its own package and, when that is rejected,
 * repeats the write naming {@link #WRITE_HOLDER_PACKAGE} — the same override
 * RadioBridge uses. It is controlled by the {@code adapter_write_override} pref.
 */
public final class GwmAdapter {

    private static final String TAG = "HavalLauncher";

    public static final String SERVICE_NAME = "gwm_adapter";
    public static final String IFACE = "com.gwm.android.adapter.IGwmAdapterService";
    public static final String LISTENER_IFACE = "com.gwm.android.adapter.IDataChangedListener";

    /** Package that holds SET_DATA; named on the write that uses the V35 override. */
    public static final String WRITE_HOLDER_PACKAGE = "com.gwm.android.adapter.server";
    private static final String PREF_WRITE_OVERRIDE = "adapter_write_override";

    private static final long POLL_PERIOD_MS = 1000L;

    public interface TopicListener {
        void onTopic(String id, String value);
    }

    private final Context appContext;
    private final SharedPreferences prefs;

    private IBinder adapterBinder;
    private Binder pushCallback;
    private volatile TopicListener topicListener;
    private volatile boolean pushActive;

    private final ScheduledExecutorService pollExecutor =
            Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> pollTask;
    private final Map<String, String> lastSnapshot = new HashMap<String, String>();

    private final IBinder.DeathRecipient deathRecipient = new IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            Log.w(TAG, "gwm_adapter binder died, dropping cached handle");
            EventJournal.record("адаптер", "gwm_adapter binder died");
            synchronized (GwmAdapter.this) {
                if (adapterBinder != null) {
                    try {
                        adapterBinder.unlinkToDeath(deathRecipient, 0);
                    } catch (Exception ignored) {
                        // Already dead; nothing to clean.
                    }
                    adapterBinder = null;
                }
                pushActive = false;
            }
        }
    };

    public GwmAdapter(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
    }

    public void setWriteOverrideEnabled(boolean enabled) {
        prefs.edit().putBoolean(PREF_WRITE_OVERRIDE, enabled).apply();
    }

    /** Default ON: the launcher's control functions assume the V35 write path. */
    public boolean isWriteOverrideEnabled() {
        return prefs.getBoolean(PREF_WRITE_OVERRIDE, true);
    }

    public synchronized IBinder service() {
        if (adapterBinder != null && adapterBinder.isBinderAlive()) {
            return adapterBinder;
        }
        adapterBinder = null;
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            Method getService = serviceManager.getMethod("getService", String.class);
            IBinder resolved = (IBinder) getService.invoke(null, SERVICE_NAME);
            if (resolved == null) {
                return null;
            }
            try {
                resolved.linkToDeath(deathRecipient, 0);
            } catch (Exception linkFailed) {
                Log.w(TAG, "linkToDeath failed: " + linkFailed);
            }
            adapterBinder = resolved;
            return resolved;
        } catch (Exception lookupFailed) {
            Log.w(TAG, "gwm_adapter lookup failed: " + lookupFailed);
            return null;
        }
    }

    public synchronized boolean isBinderAlive() {
        return adapterBinder != null && adapterBinder.isBinderAlive();
    }

    /**
     * True when {@code gwm_adapter} can be resolved right now. Unlike
     * {@link #isBinderAlive()} this probes ServiceManager on a cold start, which
     * is what distinguishes "no car, keep local presets" from "the car rejected
     * the write, roll back" on the radio card.
     */
    public boolean available() {
        return service() != null;
    }

    public Map<String, String> read(List<String> ids) {
        IBinder binder = service();
        Map<String, String> out = new HashMap<String, String>();
        if (binder == null || ids == null || ids.isEmpty()) {
            return out;
        }
        Parcel request = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(IFACE);
            request.writeInt(1);
            request.writeString(appContext.getPackageName());
            request.writeStringArray(ids.toArray(new String[0]));
            request.writeStringArray(null);
            request.writeInt(1);
            if (!binder.transact(1, request, reply, 0)) {
                return out;
            }
            reply.readException();
            String[] values = reply.createStringArray();
            if (values != null) {
                for (int i = 0; i < ids.size() && i < values.length; i++) {
                    if (values[i] != null) {
                        out.put(ids.get(i), values[i]);
                    }
                }
            }
            return out;
        } catch (Exception readFailed) {
            Log.w(TAG, "getData failed: " + readFailed);
            return out;
        } finally {
            request.recycle();
            reply.recycle();
        }
    }

    public String readOne(String id) {
        List<String> ids = new ArrayList<String>(1);
        ids.add(id);
        return read(ids).get(id);
    }

    /** Write a topic; uses the V35 packageName override when the own-package write fails. */
    boolean setAsLauncher(String id, String value) {
        return setWithPackage(id, value, appContext.getPackageName());
    }

    public boolean set(String id, String value) {
        if (setAsLauncher(id, value)) {
            return true;
        }
        if (!isWriteOverrideEnabled()) {
            EventJournal.record("адаптер", "запись отклонена: " + id + " = " + value);
            return false;
        }
        Log.w(TAG, "setData as own package rejected for " + id
                + ", retrying via " + WRITE_HOLDER_PACKAGE + " (V35 packageName check)");
        boolean accepted = setWithPackage(id, value, WRITE_HOLDER_PACKAGE);
        if (!accepted) {
            EventJournal.record("адаптер", "запись не принята: " + id + " = " + value);
        }
        return accepted;
    }

    boolean setWithPackage(String id, String value, String claimedPackage) {
        IBinder binder = service();
        if (binder == null) {
            return false;
        }
        Parcel request = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(IFACE);
            request.writeInt(1);
            request.writeString(claimedPackage);
            request.writeStringArray(new String[]{id});
            request.writeStringArray(new String[]{value});
            request.writeInt(1);
            if (!binder.transact(2, request, reply, 0)) {
                return false;
            }
            reply.readException();
            int result = reply.readInt();
            if (CarRepository.WHEEL_HEAT.equals(id)) {
                EventJournal.record("климат", "Ответ Binder для обогрева руля: " + result);
            }
            return result == 1;
        } catch (Exception writeFailed) {
            if (CarRepository.WHEEL_HEAT.equals(id)) {
                EventJournal.record("климат", "Ошибка Binder: " + writeFailed.getClass().getSimpleName());
            }
            Log.w(TAG, "setData failed for " + id + ": " + writeFailed);
            return false;
        } finally {
            request.recycle();
            reply.recycle();
        }
    }

    public synchronized boolean register(List<String> ids, TopicListener listener) {
        IBinder binder = service();
        if (binder == null) {
            return false;
        }
        this.topicListener = listener;
        this.pushCallback = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel incoming, Parcel outgoing, int flags) {
                if (code == 1) {
                    try {
                        incoming.enforceInterface(LISTENER_IFACE);
                        String id = incoming.readString();
                        String value = incoming.readString();
                        TopicListener current = topicListener;
                        if (current != null && id != null) {
                            current.onTopic(id, value != null ? value : "");
                        }
                    } catch (Exception callbackFailed) {
                        Log.w(TAG, "push callback failed: " + callbackFailed);
                    }
                    return true;
                }
                try {
                    return super.onTransact(code, incoming, outgoing, flags);
                } catch (Exception superFailed) {
                    return false;
                }
            }
        };
        Parcel request = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(IFACE);
            request.writeString(appContext.getPackageName());
            request.writeStringArray(ids.toArray(new String[0]));
            request.writeStrongBinder(pushCallback);
            if (!binder.transact(3, request, reply, 0)) {
                return false;
            }
            reply.readException();
            boolean accepted = reply.readInt() == 1;
            pushActive = accepted;
            return accepted;
        } catch (Exception registerFailed) {
            Log.w(TAG, "register failed: " + registerFailed);
            return false;
        } finally {
            request.recycle();
            reply.recycle();
        }
    }

    public synchronized void unregister() {
        pushActive = false;
        topicListener = null;
        IBinder binder = adapterBinder;
        Binder callback = pushCallback;
        pushCallback = null;
        if (binder == null || callback == null || !binder.isBinderAlive()) {
            return;
        }
        Parcel request = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(IFACE);
            request.writeString(appContext.getPackageName());
            request.writeStrongBinder(callback);
            binder.transact(4, request, reply, 0);
            reply.readException();
        } catch (Exception unregisterFailed) {
            Log.w(TAG, "unregister failed: " + unregisterFailed);
        } finally {
            request.recycle();
            reply.recycle();
        }
    }

    public synchronized boolean isPushActive() {
        return pushActive && isBinderAlive();
    }

    /** 1 Hz snapshot poll, fired when push registration is unavailable. */
    public synchronized void startPollFallback(final List<String> ids, final TopicListener listener) {
        stopPollFallback();
        pollTask = pollExecutor.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, String> snapshot = read(ids);
                    for (Map.Entry<String, String> entry : snapshot.entrySet()) {
                        String previous;
                        synchronized (GwmAdapter.this) {
                            previous = lastSnapshot.get(entry.getKey());
                            lastSnapshot.put(entry.getKey(), entry.getValue());
                        }
                        if (!entry.getValue().equals(previous)) {
                            listener.onTopic(entry.getKey(), entry.getValue());
                        }
                    }
                } catch (Exception pollFailed) {
                    Log.w(TAG, "poll cycle failed: " + pollFailed);
                }
            }
        }, 0L, POLL_PERIOD_MS, TimeUnit.MILLISECONDS);
    }

    public synchronized void stopPollFallback() {
        if (pollTask != null) {
            pollTask.cancel(false);
            pollTask = null;
        }
    }
}
