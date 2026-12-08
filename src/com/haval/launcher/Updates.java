package com.haval.launcher;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

final class Updates {
    private static final String BASE = "http://82.23.248.229/launcher";
    private static final long MAX_APK = 100L * 1024 * 1024;
    private static final long CHECK_INTERVAL = 6 * 60 * 60 * 1000L;
    static final String INSTALL_RESULT = "com.haval.launcher.UPDATE_RESULT";

    private final Context app;
    private final Car car;
    private final SharedPreferences prefs;
    private final PackageInfo installed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable backgroundCheck = () -> check(false);
    private Release available;
    private boolean checking;
    private boolean installing;
    private int installSession = -1;
    private String status = "Проверка ещё не выполнялась";
    private Intent confirmation;
    private Runnable listener;

    Updates(Context app, Car car) {
        this.app = app;
        this.car = car;
        prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE);
        try {
            installed = app.getPackageManager().getPackageInfo(app.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException impossible) {
            throw new IllegalStateException(impossible);
        }
        main.post(backgroundCheck);
    }

    String version() { return installed.versionName; }
    String status() { return status; }
    boolean busy() { return checking || installing; }
    boolean canInstall() { return confirmation != null || (available != null && !busy()); }

    void listen(Runnable callback) {
        listener = callback;
        changed();
    }

    Intent takeConfirmation() {
        Intent result = confirmation;
        confirmation = null;
        return result;
    }

    void check(boolean manual) {
        if (checking || installing) {
            if (!manual) {
                main.postDelayed(backgroundCheck, 60_000L);
            }
            return;
        }
        main.removeCallbacks(backgroundCheck);
        checking = true;
        status = "Проверяем обновления…";
        changed();
        worker.execute(() -> {
            Release result = null;
            boolean ok = false;
            try {
                result = fetchRelease();
                ok = true;
            } catch (Exception failed) {
                Log.w("HavalLauncher", "Update check failed", failed);
            }
            final Release found = result;
            final boolean checked = ok;
            main.post(() -> {
                checking = false;
                available = found;
                status = !checked ? "Сервер обновлений недоступен"
                        : found == null ? "Установлена актуальная версия"
                        : "Доступна версия " + found.name;
                changed();
                if (checked && found != null) {
                    announce();
                }
                main.postDelayed(backgroundCheck, checked ? CHECK_INTERVAL : 15 * 60 * 1000L);
            });
        });
    }

    void announce() {
        if (available == null) {
            return;
        }
        String today = LocalDate.now().toString();
        if (!today.equals(prefs.getString("notice_day", "")) && car.showUpdate(
                new Car.Event("launcher_update", "Доступно обновление " + available.name,
                        "Откройте настройки лаунчера", Car.Event.INFO, false))) {
            prefs.edit().putString("notice_day", today).apply();
        }
    }

    void install() {
        if (available == null || busy()) {
            return;
        }
        final Release release = available;
        installing = true;
        status = "Скачиваем версию " + release.name + "…";
        changed();
        worker.execute(() -> {
            try {
                prepareAndCommit(release);
            } catch (Exception failed) {
                Log.w("HavalLauncher", "Update install failed", failed);
                main.post(() -> finish("Не удалось установить обновление: " + failed.getMessage()));
            }
        });
    }

    private Release fetchRelease() throws Exception {
        HttpURLConnection conn = open("/latest.json");
        try {
            int code = conn.getResponseCode();
            if (code == 204) {
                return null;
            }
            if (code != 200) {
                throw new IllegalStateException("HTTP " + code);
            }
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream input = conn.getInputStream()) {
                copy(input, body, 16_384, null);
            }
            JSONObject json = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            long version = json.getLong("versionCode");
            if (version <= installed.getLongVersionCode()) {
                return null;
            }
            String name = json.getString("versionName");
            String sha256 = json.getString("sha256");
            long size = json.getLong("size");
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9 ._+-]{0,39}")
                    || !sha256.matches("[a-f0-9]{64}") || size <= 0 || size > MAX_APK) {
                throw new IllegalArgumentException("Invalid release metadata");
            }
            return new Release(version, name, size, sha256);
        } finally {
            conn.disconnect();
        }
    }

    private void prepareAndCommit(Release release) throws Exception {
        File file = File.createTempFile("launcher-update-", ".apk", app.getCacheDir());
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        int id = -1;
        try {
            download(release, file);
            PackageInfo incoming = app.getPackageManager().getPackageArchiveInfo(
                    file.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (incoming == null || incoming.signingInfo == null || installed.signingInfo == null
                    || !app.getPackageName().equals(incoming.packageName)
                    || release.code != incoming.getLongVersionCode()
                    || !release.name.equals(incoming.versionName)
                    || !Arrays.equals(installed.signingInfo.getApkContentsSigners(),
                                      incoming.signingInfo.getApkContentsSigners())) {
                throw new IllegalArgumentException("APK имеет другую подпись, пакет или версию");
            }
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(app.getPackageName());
            params.setSize(release.size);
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            }
            id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                try (InputStream input = Files.newInputStream(file.toPath());
                        OutputStream output = session.openWrite("base.apk", 0, release.size)) {
                    copy(input, output, release.size, null);
                    session.fsync(output);
                }
                Intent result = new Intent(app, UpdateReceiver.class).setAction(INSTALL_RESULT);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent callback = PendingIntent.getBroadcast(app, id, result, flags);
                final int committedId = id;
                main.post(() -> {
                    installSession = committedId;
                    status = "Устанавливаем обновление…";
                    changed();
                });
                session.commit(callback.getIntentSender());
            }
        } catch (Exception failed) {
            if (id >= 0) {
                try {
                    installer.abandonSession(id);
                } catch (Exception ignored) {
                    // A terminal session may already have been removed.
                }
            }
            throw failed;
        } finally {
            file.delete();
        }
    }

    private void download(Release release, File file) throws Exception {
        HttpURLConnection conn = open("/apk/" + release.sha256 + ".apk");
        try {
            if (conn.getResponseCode() != 200) {
                throw new IllegalStateException("APK недоступен");
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long bytes;
            try (InputStream input = conn.getInputStream();
                    OutputStream output = new FileOutputStream(file)) {
                bytes = copy(input, output, release.size, digest);
            }
            byte[] expected = new byte[32];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = (byte) Integer.parseInt(release.sha256.substring(i * 2, i * 2 + 2), 16);
            }
            if (bytes != release.size || !MessageDigest.isEqual(expected, digest.digest())) {
                throw new IllegalStateException("Файл APK повреждён");
            }
        } finally {
            conn.disconnect();
        }
    }

    void installResult(Intent intent) {
        int id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        if (installSession != -1 && installSession != id) {
            return;
        }
        int result = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (result == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmation == null) {
                finish("Android не передал экран подтверждения");
                return;
            }
            installing = true;
            status = "Android запрашивает подтверждение установки";
            changed();
        } else if (result == PackageInstaller.STATUS_SUCCESS) {
            available = null;
            finish("Обновление установлено");
        } else {
            finish("Установка отменена или отклонена Android");
        }
    }

    void finish(String message) {
        installing = false;
        confirmation = null;
        installSession = -1;
        status = message;
        changed();
    }

    private void changed() {
        if (listener != null) {
            listener.run();
        }
    }

    private static HttpURLConnection open(String path) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(15_000);
        conn.setInstanceFollowRedirects(false);
        return conn;
    }

    private static long copy(InputStream input, OutputStream output, long limit,
                             MessageDigest digest) throws Exception {
        byte[] buffer = new byte[32 * 1024];
        long total = 0;
        for (int read; (read = input.read(buffer)) != -1; ) {
            total += read;
            if (total > limit) {
                throw new IllegalStateException("Файл больше заявленного размера");
            }
            output.write(buffer, 0, read);
            if (digest != null) {
                digest.update(buffer, 0, read);
            }
        }
        return total;
    }

    private static final class Release {
        final long code;
        final String name;
        final long size;
        final String sha256;

        Release(long code, String name, long size, String sha256) {
            this.code = code;
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
        }
    }
}
