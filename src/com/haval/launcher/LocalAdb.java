package com.haval.launcher;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;

final class LocalAdb {
    private static final String KEY = "launcher-local-adb";
    private static final int CONNECT = 0x4e584e43;
    private static final int AUTH = 0x48545541;
    private static final int OPEN = 0x4e45504f;
    private static final int OKAY = 0x59414b4f;
    private static final int WRITE = 0x45545257;
    private static final int CLOSE = 0x45534c43;
    private static final int MAX_PACKET = 4096;
    private static final int MAX_OUTPUT = 128 * 1024;
    private static final byte[] SHA1_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private LocalAdb() {}

    static String run(Socket socket, String command) throws Exception {
        byte[] shell = utf8("shell:" + command + "\0");
        if (shell.length > MAX_PACKET) {
            throw new IOException("Слишком длинная команда");
        }
        socket.connect(new InetSocketAddress("127.0.0.1", 5555), 2_000);
        socket.setSoTimeout(60_000);
        DataInputStream input = new DataInputStream(socket.getInputStream());
        OutputStream output = socket.getOutputStream();
        send(output, CONNECT, 0x01000000, MAX_PACKET, utf8("host::\0"));
        Message message = receive(input);
        if (message.command == AUTH) {
            KeyStore keys = loadKeys();
            checkChallenge(message);
            Signature signature = Signature.getInstance("NONEwithRSA");
            signature.initSign((java.security.PrivateKey) keys.getKey(KEY, null));
            signature.update(SHA1_PREFIX);
            signature.update(message.payload);
            send(output, AUTH, 2, 0, signature.sign());
            message = receive(input);
            if (message.command == AUTH) {
                checkChallenge(message);
                send(output, AUTH, 3, 0, publicKey((RSAPublicKey) keys.getCertificate(KEY).getPublicKey()));
                message = receive(input);
            }
        }
        if (message.command != CONNECT) {
            throw new IOException("ГУ не подтвердило ADB");
        }
        send(output, OPEN, 1, 0, shell);
        Message stream = receive(input);
        if (stream.command != OKAY || stream.second != 1 || stream.first == 0) {
            throw new IOException("ГУ не открыло командную оболочку");
        }
        int remoteId = stream.first;
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        while (true) {
            stream = receive(input);
            if (stream.first != remoteId || stream.second != 1) {
                throw new IOException("Неизвестный поток ADB");
            }
            if (stream.command == CLOSE) {
                send(output, CLOSE, 1, remoteId, new byte[0]);
                return new String(result.toByteArray(), StandardCharsets.UTF_8);
            }
            if (stream.command != WRITE) {
                throw new IOException("Неизвестное сообщение ADB");
            }
            if (result.size() + stream.payload.length > MAX_OUTPUT) {
                send(output, CLOSE, 1, remoteId, new byte[0]);
                return new String(result.toByteArray(), StandardCharsets.UTF_8)
                        + "\n[Лимит вывода. Перенаправь вывод команды в файл.]";
            }
            result.write(stream.payload);
            send(output, OKAY, 1, remoteId, new byte[0]);
        }
    }

    private static synchronized KeyStore loadKeys() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(KEY)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_NONE)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build());
            generator.generateKeyPair();
        }
        return keys;
    }

    private static byte[] publicKey(RSAPublicKey key) {
        BigInteger modulus = key.getModulus();
        BigInteger word = BigInteger.ONE.shiftLeft(32);
        ByteBuffer data = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(64).putInt(modulus.modInverse(word).negate().intValue());
        putWords(data, modulus);
        putWords(data, BigInteger.ONE.shiftLeft(4096).mod(modulus));
        // BigInteger.intValueExact() is not available on the Android 9 head unit.
        BigInteger exponent = key.getPublicExponent();
        if (exponent.signum() <= 0 || exponent.bitLength() > 31) {
            throw new ArithmeticException("Invalid ADB public exponent");
        }
        data.putInt(exponent.intValue());
        return utf8(Base64.encodeToString(data.array(), Base64.NO_WRAP) + " haval-launcher@localhost\0");
    }

    private static void putWords(ByteBuffer data, BigInteger value) {
        for (int i = 0; i < 64; i++) {
            data.putInt(value.intValue());
            value = value.shiftRight(32);
        }
    }

    private static void checkChallenge(Message message) throws IOException {
        if (message.first != 1 || message.payload.length != 20) {
            throw new IOException("Неизвестный запрос авторизации ADB");
        }
    }

    private static void send(OutputStream out, int command, int first, int second, byte[] payload)
            throws IOException {
        out.write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command).putInt(first).putInt(second).putInt(payload.length)
                .putInt(checksum(payload)).putInt(~command).array());
        out.write(payload);
        out.flush();
    }

    private static Message receive(DataInputStream in) throws IOException {
        int command = Integer.reverseBytes(in.readInt());
        int first = Integer.reverseBytes(in.readInt());
        int second = Integer.reverseBytes(in.readInt());
        int length = Integer.reverseBytes(in.readInt());
        int checksum = Integer.reverseBytes(in.readInt());
        int magic = Integer.reverseBytes(in.readInt());
        if (length < 0 || length > MAX_PACKET || magic != ~command) {
            throw new IOException("Неверный заголовок ADB");
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        if (checksum(payload) != checksum) {
            throw new IOException("Неверная контрольная сумма ADB");
        }
        return new Message(command, first, second, payload);
    }

    private static int checksum(byte[] bytes) {
        int sum = 0;
        for (byte value : bytes) {
            sum += Byte.toUnsignedInt(value);
        }
        return sum;
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static final class Message {
        final int command;
        final int first;
        final int second;
        final byte[] payload;

        Message(int command, int first, int second, byte[] payload) {
            this.command = command;
            this.first = first;
            this.second = second;
            this.payload = payload;
        }
    }
}
