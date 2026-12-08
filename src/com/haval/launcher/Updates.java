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

import org.json.JSONArray;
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
    private static final String API = "https://api.github.com/repos/";
    private static final String REPOSITORY_KEY = "github_repository";
    private static final String APK_ASSET = "launcher.apk";
    private static final String METADATA_ASSET = "latest.json";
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
    private String status;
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
        status = repository().isEmpty() ? "Укажи публичный репозиторий с релизами"
                : "Проверка ещё не выполнялась";
        if (!repository().isEmpty()) {
            main.post(backgroundCheck);
        }
    }

    String version() { return installed.versionName; }
    String status() { return status; }
    boolean busy() { return checking || installing; }
    boolean canInstall() { return confirmation != null || (available != null && !busy()); }

    String repository() {
        return prefs.getString(REPOSITORY_KEY, "");
    }

    boolean setRepository(String input) {
        String repo = input.trim().replaceFirst("(?i)^https://github\\.com/", "")
                .replaceFirst("/+$", "").replaceFirst("(?i)\\.git$", "");
        if (busy() || (!input.trim().isEmpty()
                && !repo.matches("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}"))
                || repo.endsWith("/.") || repo.endsWith("/..")) {
            return false;
        }
        main.removeCallbacks(backgroundCheck);
        prefs.edit().putString(REPOSITORY_KEY, repo).apply();
        available = null;
        if (repo.isEmpty()) {
            status = "Укажи публичный репозиторий с релизами";
            changed();
        } else {
            check(true);
        }
        return true;
    }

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
        String repo = repository();
        if (repo.isEmpty()) {
            return;
        }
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
            String error = null;
            try {
                result = fetchRelease(repo);
            } catch (ReleaseException failed) {
                error = failed.getMessage();
            } catch (Exception failed) {
                error = "Не удалось проверить релизы GitHub";
                Log.w("HavalLauncher", "Update check failed", failed);
            }
            final Release found = result;
            final String failure = error;
            main.post(() -> {
                checking = false;
                available = found;
                status = failure != null ? failure
                        : found == null ? "Установлена актуальная версия"
                        : "Доступна версия " + found.name;
                changed();
                if (found != null) {
                    announce();
                }
                main.postDelayed(backgroundCheck, failure == null ? CHECK_INTERVAL : 15 * 60 * 1000L);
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

    private Release fetchRelease(String repo) throws Exception {
        JSONObject github = readJson(new URL(API + repo + "/releases/latest"),
                "application/vnd.github+json", 512 * 1024);
        JSONArray assets = github.getJSONArray("assets");
        JSONObject apk = null;
        JSONObject metadata = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!"uploaded".equals(asset.optString("state"))) {
                continue;
            }
            String name = asset.optString("name");
            if (APK_ASSET.equals(name)) {
                apk = asset;
            } else if (METADATA_ASSET.equals(name)) {
                metadata = asset;
            }
        }
        if (apk == null || metadata == null) {
            throw new ReleaseException("В релизе GitHub нужны launcher.apk и latest.json");
        }
        URL apkUrl = releaseAsset(apk, repo, APK_ASSET);
        URL metadataUrl = releaseAsset(metadata, repo, METADATA_ASSET);
        JSONObject json = readJson(metadataUrl, "application/octet-stream", 16_384);
        long version = json.getLong("versionCode");
        if (version <= installed.getLongVersionCode()) {
            return null;
        }
        String name = json.getString("versionName");
        String sha256 = json.getString("sha256");
        long size = json.getLong("size");
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9 ._+-]{0,39}")
                || !sha256.matches("[a-f0-9]{64}") || size <= 0 || size > MAX_APK
                || size != apk.getLong("size")) {
            throw new ReleaseException("Метаданные релиза GitHub не совпадают с APK");
        }
        return new Release(version, name, size, sha256, apkUrl);
    }

    private static URL releaseAsset(JSONObject asset, String repo, String name) throws Exception {
        URL url = new URL(asset.getString("browser_download_url"));
        String prefix = "/" + repo + "/releases/download/";
        String path = url.getPath();
        if (!"github.com".equalsIgnoreCase(url.getHost())
                || !path.regionMatches(true, 0, prefix, 0, prefix.length())
                || !path.endsWith("/" + name)) {
            throw new ReleaseException("Некорректная ссылка на файл релиза GitHub");
        }
        return url;
    }

    private static JSONObject readJson(URL url, String accept, int limit) throws Exception {
        HttpURLConnection conn = open(url, accept);
        try {
            int code = conn.getResponseCode();
            if (code == 404 && "api.github.com".equalsIgnoreCase(url.getHost())) {
                throw new ReleaseException("GitHub не нашёл публичный репозиторий или готовый релиз");
            }
            if (code != 200) {
                throw new ReleaseException("GitHub вернул HTTP " + code);
            }
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream input = conn.getInputStream()) {
                copy(input, body, limit, null);
            }
            return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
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
        HttpURLConnection conn = open(release.apkUrl, "application/octet-stream");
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

    private static HttpURLConnection open(URL url, String accept) throws Exception {
        for (int redirects = 0; redirects <= 5; redirects++) {
            String host = url.getHost();
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                    || (url.getPort() != -1 && url.getPort() != 443)
                    || !("github.com".equalsIgnoreCase(host) || "api.github.com".equalsIgnoreCase(host)
                         || "release-assets.githubusercontent.com".equalsIgnoreCase(host)
                         || "objects.githubusercontent.com".equalsIgnoreCase(host))) {
                throw new ReleaseException("Недопустимый адрес загрузки GitHub");
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(15_000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", accept);
            if ("api.github.com".equalsIgnoreCase(host)) {
                conn.setRequestProperty("User-Agent", "Haval-Launcher");
            }
            boolean keepOpen = false;
            try {
                int code = conn.getResponseCode();
                if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
                    keepOpen = true;
                    return conn;
                }
                String location = conn.getHeaderField("Location");
                if (location == null || location.isEmpty()) {
                    throw new ReleaseException("GitHub не передал адрес перенаправления");
                }
                url = new URL(url, location);
            } finally {
                if (!keepOpen) {
                    conn.disconnect();
                }
            }
        }
        throw new ReleaseException("Слишком много перенаправлений GitHub");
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

    private static final class ReleaseException extends Exception {
        ReleaseException(String message) {
            super(message);
        }
    }

    private static final class Release {
        final long code;
        final String name;
        final long size;
        final String sha256;
        final URL apkUrl;

        Release(long code, String name, long size, String sha256, URL apkUrl) {
            this.code = code;
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
            this.apkUrl = apkUrl;
        }
    }
}
