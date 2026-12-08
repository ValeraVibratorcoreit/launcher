package com.haval.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Third-party players (music, podcasts, …) through Android media sessions.
 * Needs notification access for {@link MediaListener}; without it
 * {@link #hasAccess} is false and nothing is shown. The stock radio's own
 * session is skipped — the radio card already shows it in full.
 */
public final class MediaHub {

    public static final class Track {
        public final String pkg;
        public final String app;
        public final String title;
        public final String artist;
        public final Bitmap art;
        public final boolean playing;

        Track(String pkg, String app, String title, String artist, Bitmap art, boolean playing) {
            this.pkg = pkg;
            this.app = app;
            this.title = title;
            this.artist = artist;
            this.art = art;
            this.playing = playing;
        }
    }

    public interface Listener {
        /** {@code track} is null when no third-party player has a session. */
        void onTrack(Track track);
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private MediaSessionManager manager;
    private MediaController current;
    private Track track;
    private boolean watching;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            refresh();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            refresh();
        }

        @Override
        public void onSessionDestroyed() {
            refresh();
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged =
            controllers -> refresh();

    MediaHub(Context context) {
        this.app = context.getApplicationContext();
    }

    public boolean hasAccess() {
        String flat = Settings.Secure.getString(app.getContentResolver(),
                "enabled_notification_listeners");
        return flat != null && flat.contains(app.getPackageName());
    }

    public ComponentName listenerComponent() {
        return new ComponentName(app, MediaListener.class);
    }

    public Track track() {
        return track;
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
        refresh();
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Re-reads the active sessions; safe to call from any thread. */
    public void refresh() {
        main.post(this::refreshOnMain);
    }

    private void refreshOnMain() {
        if (!hasAccess()) {
            publish(null);
            return;
        }
        try {
            if (manager == null) {
                manager = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            }
            if (!watching) {
                manager.addOnActiveSessionsChangedListener(sessionsChanged, listenerComponent(), main);
                watching = true;
            }
            MediaController best = pick(manager.getActiveSessions(listenerComponent()));
            if (best != current) {
                if (current != null) {
                    current.unregisterCallback(callback);
                }
                current = best;
                if (current != null) {
                    current.registerCallback(callback, main);
                }
            }
            publish(current == null ? null : toTrack(current));
        } catch (SecurityException noAccess) {
            publish(null);
        }
    }

    /** Prefer a playing session; ignore ours and the stock radio/tuner. */
    private MediaController pick(List<MediaController> controllers) {
        MediaController fallback = null;
        for (MediaController c : controllers) {
            String pkg = c.getPackageName();
            if (pkg == null || pkg.equals(app.getPackageName())
                    || pkg.contains("radio") || pkg.contains("tuner")) {
                continue;
            }
            PlaybackState st = c.getPlaybackState();
            if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                return c;
            }
            if (fallback == null && c.getMetadata() != null) {
                fallback = c;
            }
        }
        return fallback;
    }

    private Track toTrack(MediaController c) {
        MediaMetadata md = c.getMetadata();
        String title = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (artist == null && md != null) {
            artist = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        }
        Bitmap art = null;
        if (md != null) {
            art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) {
                art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            }
        }
        PlaybackState st = c.getPlaybackState();
        boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        return new Track(c.getPackageName(), appLabel(c.getPackageName()),
                title == null ? "" : title, artist == null ? "" : artist, art, playing);
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = app.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception missing) {
            return pkg;
        }
    }

    private void publish(Track t) {
        track = t;
        for (Listener l : listeners) {
            l.onTrack(t);
        }
    }

    public void playPause() {
        if (current == null) {
            return;
        }
        PlaybackState st = current.getPlaybackState();
        if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
            current.getTransportControls().pause();
        } else {
            current.getTransportControls().play();
        }
    }

    public void next() {
        if (current != null) {
            current.getTransportControls().skipToNext();
        }
    }

    public void previous() {
        if (current != null) {
            current.getTransportControls().skipToPrevious();
        }
    }

    /** Brings the player's own screen up. */
    public void open(Context context) {
        if (track == null) {
            return;
        }
        android.content.Intent intent = app.getPackageManager()
                .getLaunchIntentForPackage(track.pkg);
        if (intent != null) {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        }
    }
}
