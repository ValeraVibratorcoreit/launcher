package com.haval.launcher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Handler;

import java.util.List;

/** Process-wide, main-thread audio signals. Never changes the system volume. */
final class RadioAudio {
    private final AudioManager audio;
    private final Handler main;
    private final RadioController radio;
    private AudioFocusRequest focus;
    private boolean transientLoss;
    private String playback = "", recording = "", reason = "";

    RadioAudio(Context app, Handler main, RadioController radio) {
        this.main = main;
        this.radio = radio;
        audio = app.getSystemService(AudioManager.class);
        if (audio == null) return;
        try {
            audio.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
                @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> list) {
                    playback = playbackReason(list);
                    radio.syncAudio();
                }
            }, main);
            playback = playbackReason(audio.getActivePlaybackConfigurations());
        } catch (RuntimeException e) {
            EventJournal.record("радио", "Монитор воспроизведения: " + e);
        }
        try {
            audio.registerAudioRecordingCallback(new AudioManager.AudioRecordingCallback() {
                @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> list) {
                    recording = recordingReason(list);
                    radio.syncAudio();
                }
            }, main);
            recording = recordingReason(audio.getActiveRecordingConfigurations());
        } catch (RuntimeException e) {
            EventJournal.record("радио", "Монитор микрофона: " + e);
        }
    }

    private static String playbackReason(List<AudioPlaybackConfiguration> list) {
        for (AudioPlaybackConfiguration config : list) {
            int usage = config.getAudioAttributes().getUsage();
            switch (usage) {
                case AudioAttributes.USAGE_VOICE_COMMUNICATION:
                case AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING:
                case AudioAttributes.USAGE_NOTIFICATION_RINGTONE:
                case AudioAttributes.USAGE_ASSISTANT:
                case AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE:
                case AudioAttributes.USAGE_ALARM:
                    return "usage=" + usage;
            }
        }
        return "";
    }

    private static String recordingReason(List<AudioRecordingConfiguration> list) {
        for (AudioRecordingConfiguration config : list) {
            int source = config.getClientAudioSource();
            // A head unit can keep voice recognition active while idle.
            // Focus and assistant playback still pause the radio during a real interruption.
            if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    || source == MediaRecorder.AudioSource.VOICE_CALL) return "source=" + source;
        }
        return "";
    }

    // Only explicit user actions claim focus. Observing an already playing
    // factory tuner at boot must not interrupt another player or a call.
    boolean request() {
        if (check()) return false;
        if (audio == null || focus != null) return true;
        AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(this::onFocus, main).build();
        try {
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                EventJournal.record("радио", "Аудиофокус не предоставлен");
                return false;
            }
            focus = request;
        } catch (RuntimeException e) {
            EventJournal.record("радио", "Ошибка аудиофокуса: " + e);
            return false;
        }
        return true;
    }

    private void onFocus(int change) {
        if (focus == null) return;
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            release();
            radio.stopForFocusLoss();
        } else {
            transientLoss = change < 0;
        }
        radio.syncAudio();
    }

    void release() {
        transientLoss = false;
        if (focus == null) return;
        AudioFocusRequest old = focus;
        focus = null;
        try {
            audio.abandonAudioFocusRequest(old);
        } catch (RuntimeException e) {
            EventJournal.record("радио", "Освобождение аудиофокуса: " + e);
        }
    }

    boolean check() {
        String next = transientLoss ? "аудиофокус" : !playback.isEmpty() ? playback : recording;
        if (audio != null) {
            try {
                int mode = audio.getMode();
                if (mode > AudioManager.MODE_NORMAL) next = "mode=" + mode;
                else if (audio.isBluetoothScoOn()) next = "Bluetooth SCO";
            } catch (RuntimeException ignored) {
                // Some OEM builds restrict access to routing information.
            }
        }
        if (!reason.equals(next)) {
            reason = next;
            EventJournal.record("радио", next.isEmpty() ? "Прерывание завершено" : "Пауза: " + next);
        }
        return !reason.isEmpty();
    }
}
