package com.haval.launcher;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** FDBus framing and the cluster's ICUFunction_1_5 lamp snapshot on GWM V35. */
final class ClusterLampProtocol {
    static final String SERVICE = "fdbus_adas_logic";
    static final int SERVICE_ONLINE = 6;
    static final int LAMPS = 6;
    static final int BROADCAST = 4;
    static final int STATUS = 7;

    private static final int PREFIX_SIZE = 8;
    // V35 CFdbMessageHeader serializes the message type as one byte,
    // followed by serial, code, flags, object, payload size and option flags.
    private static final int HEADER_SIZE = 22;
    private static final int MAX_FRAME = 128 * 1024;
    private static final int SUBSCRIBE = 3;
    private static final int SIDEBAND = 5;

    private ClusterLampProtocol() {}

    static byte[] subscribe(int serial, int event, String filter) {
        byte[] text = filter == null ? new byte[0] : filter.getBytes(StandardCharsets.UTF_8);
        ByteBuffer payload = buffer(7 + (filter == null ? 0 : text.length + 3));
        payload.putShort((short) 1).putInt(event).put((byte) (filter == null ? 0 : 1));
        if (filter != null) {
            payload.putShort((short) (text.length + 1)).put(text).put((byte) 0);
        }
        return encode(SUBSCRIBE, serial, 0, 0, payload.array());
    }

    /** Forward credentials supplied by the name server to the resolved service. */
    static byte[] authenticate(int serial, byte[] tokens) {
        byte[] payload = new byte[tokens.length + 1];
        payload[0] = 1;
        System.arraycopy(tokens, 0, payload, 1, tokens.length);
        return encode(SIDEBAND, serial, 0, 1, payload);
    }

    private static byte[] encode(int type, int serial, int code, int flags, byte[] payload) {
        int length = PREFIX_SIZE + HEADER_SIZE + payload.length;
        return buffer(length).putInt(length).putInt(HEADER_SIZE)
                .put((byte) type).putInt(serial).putInt(code).putInt(flags)
                .putInt(0).putInt(payload.length).put((byte) 0).put(payload).array();
    }

    static Frame read(DataInputStream input) throws IOException {
        int length = Integer.reverseBytes(input.readInt());
        int headerSize = Integer.reverseBytes(input.readInt());
        if (length > MAX_FRAME || length < PREFIX_SIZE + HEADER_SIZE
                || headerSize < HEADER_SIZE || headerSize > length - PREFIX_SIZE) {
            throw new IOException("Некорректный заголовок FDBus");
        }
        byte[] bytes = new byte[length - PREFIX_SIZE];
        input.readFully(bytes);
        ByteBuffer header = littleEndian(bytes);
        int type = Byte.toUnsignedInt(header.get());
        header.getInt(); // serial
        int code = header.getInt();
        header.getInt(); // flags
        int object = header.getInt();
        int payloadSize = header.getInt();
        if (payloadSize < 0 || payloadSize > bytes.length - headerSize) {
            throw new IOException("Некорректный размер данных FDBus: тип " + type
                    + ", код " + code + ", размер " + payloadSize
                    + ", доступно " + (bytes.length - headerSize));
        }
        return new Frame(type, code, object,
                Arrays.copyOfRange(bytes, headerSize, headerSize + payloadSize));
    }

    static ServiceAddress serviceAddress(byte[] payload) throws IOException {
        ByteBuffer in = littleEndian(payload);
        if (!SERVICE.equals(readString(in))) {
            return null;
        }
        readString(in); // host name
        require(in, 3);
        in.get(); // server is local
        int count = Short.toUnsignedInt(in.getShort());
        List<String> addresses = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            // The V35 name server serializes the address list as strings.
            String url = readString(in);
            if (url.startsWith("ipc://")) {
                addresses.add(0, url);
            } else if (url.startsWith("tcp://")) {
                addresses.add(url);
            }
        }
        require(in, 1);
        byte[] tokens = (in.get() & 1) == 0 ? new byte[0]
                : Arrays.copyOfRange(payload, in.position(), payload.length);
        return new ServiceAddress(addresses, tokens);
    }

    /** In proto3 a missing lamp field means off, including a zero-length snapshot. */
    static Snapshot lamps(byte[] payload) throws IOException {
        ByteBuffer in = ByteBuffer.wrap(payload);
        boolean brake = false;
        boolean high = false;
        boolean low = false;
        while (in.hasRemaining()) {
            long key = varint(in);
            long field = key >>> 3;
            int wireType = (int) (key & 7);
            if (field == 0 || field > 0x1fffffffL) {
                throw new IOException("Некорректное поле ICUFunction_1_5");
            }
            if (wireType == 0) {
                long value = varint(in);
                if (field == 6) {
                    brake = value == 1;
                } else if (field == 8) {
                    high = value == 1;
                } else if (field == 9) {
                    low = value == 1;
                }
            } else {
                long size;
                switch (wireType) {
                    case 1: size = 8; break;
                    case 2: size = varint(in); break;
                    case 5: size = 4; break;
                    default: throw new IOException("Неизвестный тип ICUFunction_1_5");
                }
                if (size < 0 || size > in.remaining()) {
                    throw new IOException("Неполный пакет ICUFunction_1_5");
                }
                in.position(in.position() + (int) size);
            }
        }
        return new Snapshot(brake, low, high);
    }

    private static long varint(ByteBuffer in) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            require(in, 1);
            int next = Byte.toUnsignedInt(in.get());
            if (shift == 63 && next > 1) {
                break;
            }
            value |= (long) (next & 0x7f) << shift;
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("Некорректное число ICUFunction_1_5");
    }

    private static String readString(ByteBuffer in) throws IOException {
        require(in, 2);
        int length = Short.toUnsignedInt(in.getShort());
        if (length == 0) {
            return "";
        }
        require(in, length);
        byte[] bytes = new byte[length - 1];
        in.get(bytes);
        if (in.get() != 0) {
            throw new IOException("Некорректная строка FDBus");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void require(ByteBuffer in, int bytes) throws IOException {
        if (in.remaining() < bytes) {
            throw new IOException("Неполный пакет FDBus на смещении " + in.position()
                    + ": нужно " + bytes + " Б, осталось " + in.remaining() + " Б");
        }
    }

    private static ByteBuffer buffer(int length) {
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer littleEndian(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    static final class Frame {
        final int type;
        final int code;
        final int object;
        final byte[] payload;

        Frame(int type, int code, int object, byte[] payload) {
            this.type = type;
            this.code = code;
            this.object = object;
            this.payload = payload;
        }

        boolean failed() {
            if (type != STATUS || payload.length < 4) {
                return false;
            }
            int result = littleEndian(payload).getInt();
            return result < 0 && result != -11 && result != -12 && result != -14;
        }
    }

    static final class ServiceAddress {
        final List<String> urls;
        final byte[] tokens;

        ServiceAddress(List<String> urls, byte[] tokens) {
            this.urls = urls;
            this.tokens = tokens;
        }
    }

    static final class Snapshot {
        final boolean brake;
        final boolean lowBeam;
        final boolean highBeam;

        Snapshot(boolean brake, boolean lowBeam, boolean highBeam) {
            this.brake = brake;
            this.lowBeam = lowBeam;
            this.highBeam = highBeam;
        }
    }
}
