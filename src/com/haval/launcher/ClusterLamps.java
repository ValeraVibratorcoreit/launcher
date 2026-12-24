package com.haval.launcher;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.concurrent.CopyOnWriteArrayList;

/** Read-only client for the lamp status broadcast already sent to the factory cluster UI. */
final class ClusterLamps {
    private static final String NAME_SOCKET = "/data/misc/fdbus/fdb-ns";
    private static final int DISCOVERY_TIMEOUT = 5_000;
    private static final int STABLE_CONNECTION_MS = 30_000;

    private final Handler main;
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Runnable notifyListeners = () -> {
        for (Runnable listener : listeners) {
            listener.run();
        }
    };
    private volatile ClusterLampProtocol.Snapshot snapshot;
    private volatile String status = "Нет пакетов приборки";
    private boolean started;

    ClusterLamps(Handler main) {
        this.main = main;
    }

    void addListener(Runnable listener) {
        listeners.addIfAbsent(listener);
        start();
        listener.run();
    }

    void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    ClusterLampProtocol.Snapshot snapshot() {
        return snapshot;
    }

    String status() {
        return status;
    }

    private synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        Thread reader = new Thread(this::readContinuously, "cluster-lamps");
        reader.setDaemon(true);
        reader.start();
    }

    private void readContinuously() {
        long retryMs = 2_000;
        while (!Thread.currentThread().isInterrupted()) {
            long start = SystemClock.elapsedRealtime();
            try {
                status = "Ищем fdbus_adas_logic";
                ClusterLampProtocol.ServiceAddress service = discover();
                try (Connection connection = connect(service)) {
                    if (service.tokens.length != 0) {
                        connection.send(ClusterLampProtocol.authenticate(1, service.tokens));
                    }
                    connection.send(ClusterLampProtocol.subscribe(2, ClusterLampProtocol.LAMPS, null));
                    status = "Ожидаем ICUFunction_1_5";
                    while (!Thread.currentThread().isInterrupted()) {
                        ClusterLampProtocol.Frame frame = ClusterLampProtocol.read(connection.input);
                        if (frame.failed()) {
                            throw new IOException("Приборка отклонила подписку");
                        }
                        if (frame.type == ClusterLampProtocol.BROADCAST
                                && frame.object == 0 && frame.code == ClusterLampProtocol.LAMPS) {
                            ClusterLampProtocol.Snapshot lamps;
                            try {
                                lamps = ClusterLampProtocol.lamps(frame.payload);
                            } catch (IOException invalid) {
                                throw new IOException("Снимок стопов (" + frame.payload.length
                                        + " Б): " + invalid.getMessage(), invalid);
                            }
                            publish(lamps, "ICUFunction_1_5 · стоп " + (lamps.brake ? "1" : "0")
                                    + " · ближний " + (lamps.lowBeam ? "1" : "0")
                                    + " · дальний " + (lamps.highBeam ? "1" : "0"));
                        }
                    }
                }
            } catch (IOException | RuntimeException failed) {
                if (snapshot != null) {
                    Log.d("HavalLauncher", "Cluster light feed disconnected", failed);
                }
                publish(null, "FDBus: " + failed.getMessage());
            }
            if (SystemClock.elapsedRealtime() - start > STABLE_CONNECTION_MS) {
                retryMs = 2_000;
            }
            try {
                Thread.sleep(retryMs);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            retryMs = Math.min(20_000, retryMs * 2);
        }
    }

    private void publish(ClusterLampProtocol.Snapshot next, String message) {
        ClusterLampProtocol.Snapshot before = snapshot;
        status = message;
        snapshot = next;
        if (before == null ? next == null
                : next != null && before.brake == next.brake
                    && before.lowBeam == next.lowBeam && before.highBeam == next.highBeam) {
            return;
        }
        if (next != null || before != null) {
            EventJournal.record("свет приборки", message);
        }
        main.removeCallbacks(notifyListeners);
        main.post(notifyListeners);
    }

    private static ClusterLampProtocol.ServiceAddress discover() throws IOException {
        try (Connection connection = local(NAME_SOCKET, LocalSocketAddress.Namespace.ABSTRACT,
                DISCOVERY_TIMEOUT)) {
            connection.send(ClusterLampProtocol.subscribe(1, ClusterLampProtocol.SERVICE_ONLINE,
                    ClusterLampProtocol.SERVICE));
            for (int i = 0; i < 32; i++) {
                ClusterLampProtocol.Frame frame = ClusterLampProtocol.read(connection.input);
                if (frame.failed()) {
                    throw new IOException("Служба имён отклонила подписку");
                }
                if (frame.type == ClusterLampProtocol.BROADCAST && frame.object == 0
                        && frame.code == ClusterLampProtocol.SERVICE_ONLINE) {
                    ClusterLampProtocol.ServiceAddress address;
                    try {
                        address = ClusterLampProtocol.serviceAddress(frame.payload);
                    } catch (IOException invalid) {
                        throw new IOException("Адрес службы (" + frame.payload.length
                                + " Б): " + invalid.getMessage(), invalid);
                    }
                    if (address != null && !address.urls.isEmpty()) {
                        return address;
                    }
                }
            }
        }
        throw new IOException("Нет адреса fdbus_adas_logic");
    }

    private static Connection connect(ClusterLampProtocol.ServiceAddress service) throws IOException {
        IOException failure = new IOException("Нет доступного адреса fdbus_adas_logic");
        for (String url : service.urls) {
            try {
                if (url.startsWith("ipc://@/")) {
                    return local(url.substring(7), LocalSocketAddress.Namespace.ABSTRACT, 0);
                }
                if (url.startsWith("ipc:///")) {
                    return local(url.substring(6), LocalSocketAddress.Namespace.FILESYSTEM, 0);
                }
                if (url.startsWith("tcp://")) {
                    URI address = URI.create(url);
                    String host = address.getHost();
                    if (host != null && host.matches("[0-9.]+") && address.getPort() > 0) {
                        return tcp(host, address.getPort());
                    }
                }
            } catch (IOException failed) {
                failure = failed;
            } catch (IllegalArgumentException invalid) {
                failure = new IOException("Некорректный адрес FDBus", invalid);
            }
        }
        throw failure;
    }

    private static Connection local(String path, LocalSocketAddress.Namespace namespace, int timeout)
            throws IOException {
        LocalSocket socket = new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(path, namespace));
            socket.setSoTimeout(timeout);
            return new Connection(socket, socket.getInputStream(), socket.getOutputStream());
        } catch (IOException failed) {
            socket.close();
            throw failed;
        }
    }

    private static Connection tcp(String host, int port) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), DISCOVERY_TIMEOUT);
            socket.setKeepAlive(true);
            return new Connection(socket, socket.getInputStream(), socket.getOutputStream());
        } catch (IOException | RuntimeException failed) {
            socket.close();
            throw failed;
        }
    }

    private static final class Connection implements Closeable {
        final DataInputStream input;
        private final OutputStream output;
        private final Closeable socket;

        Connection(Closeable socket, InputStream input, OutputStream output) {
            this.socket = socket;
            this.input = new DataInputStream(input);
            this.output = output;
        }

        void send(byte[] data) throws IOException {
            output.write(data);
            output.flush();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
