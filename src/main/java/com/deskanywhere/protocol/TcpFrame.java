package com.deskanywhere.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Framed binary packet over TCP DataInputStream / DataOutputStream.
 * Wire layout:
 * [Magic 0x44 'D' (1B)] [Magic 0x41 'A' (1B)] [Type (1B)] [PayloadLength (4B int)] [Payload (0..N B)]
 */
public final class TcpFrame {

    public static final byte MAGIC_0 = 0x44; // 'D'
    public static final byte MAGIC_1 = 0x41; // 'A'
    public static final int MAX_PAYLOAD_SIZE = 4 * 1024 * 1024; // 4 MB safety cap

    // System shortcut constants
    public static final byte SHORTCUT_ALT_TAB = 1;
    public static final byte SHORTCUT_SHOW_DESKTOP = 2;
    public static final byte SHORTCUT_TASK_MANAGER = 3;
    public static final byte SHORTCUT_COPY = 4;
    public static final byte SHORTCUT_PASTE = 5;
    public static final byte SHORTCUT_LOCK_WORKSTATION = 6;

    private final PacketType type;
    private final byte[] payload;

    public TcpFrame(PacketType type, byte[] payload) {
        this.type = type;
        this.payload = payload == null ? new byte[0] : payload;
    }

    public PacketType getType() {
        return type;
    }

    public byte[] getPayload() {
        return payload;
    }

    public DataInputStream payloadReader() {
        return new DataInputStream(new ByteArrayInputStream(payload));
    }

    public int wireSize() {
        return 7 + payload.length;
    }

    public static byte[] encodeToBytes(PacketType type, PayloadWriter writer) throws IOException {
        ByteArrayOutputStream wire = new ByteArrayOutputStream(128);
        try (DataOutputStream dos = new DataOutputStream(wire)) {
            write(dos, type, writer);
        }
        return wire.toByteArray();
    }

    public static void write(DataOutputStream out, PacketType type, PayloadWriter writer) throws IOException {
        byte[] bytes;
        if (writer == null) {
            bytes = new byte[0];
        } else {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(64);
            try (DataOutputStream payloadOut = new DataOutputStream(buffer)) {
                writer.write(payloadOut);
                payloadOut.flush();
            }
            bytes = buffer.toByteArray();
        }
        writeRaw(out, type, bytes);
    }

    public static void writeRaw(DataOutputStream out, PacketType type, byte[] payload) throws IOException {
        byte[] safe = payload == null ? new byte[0] : payload;
        if (safe.length > MAX_PAYLOAD_SIZE) {
            throw new IOException("Payload exceeds max allowed frame size: " + safe.length);
        }
        synchronized (out) {
            out.writeByte(MAGIC_0);
            out.writeByte(MAGIC_1);
            out.writeByte(type.getCode());
            out.writeInt(safe.length);
            if (safe.length > 0) {
                out.write(safe);
            }
            out.flush();
        }
    }

    public static TcpFrame read(DataInputStream in) throws IOException {
        byte m0 = in.readByte();
        byte m1 = in.readByte();
        if (m0 != MAGIC_0 || m1 != MAGIC_1) {
            throw new IOException(String.format("Invalid TCP frame magic bytes: 0x%02X 0x%02X", m0, m1));
        }
        byte code = in.readByte();
        PacketType type = PacketType.fromCode(code);
        int length = in.readInt();
        if (length < 0 || length > MAX_PAYLOAD_SIZE) {
            throw new IOException("Corrupted TCP payload length: " + length);
        }
        byte[] data = new byte[length];
        if (length > 0) {
            in.readFully(data);
        }
        return new TcpFrame(type, data);
    }

    @FunctionalInterface
    public interface PayloadWriter {
        void write(DataOutputStream out) throws IOException;
    }
}
