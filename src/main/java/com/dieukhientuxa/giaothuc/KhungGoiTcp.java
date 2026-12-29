package com.dieukhientuxa.giaothuc;

import com.dieukhientuxa.baomat.MaHoaPhien;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Framed binary packet over TCP DataInputStream / DataOutputStream.
 * Wire layout:
 * - Plaintext handshake: [0x44 'D'] [0x41 'A'] [Type (1B)] [PayloadLength (4B int)] [Payload (0..N B)]
 * - AES-256-GCM E2EE:    [0x44 'D'] [0x45 'E'] [Type (1B)] [PayloadLength (4B int)] [IV(12B) + Ciphertext + Tag(16B)]
 */
public final class KhungGoiTcp {

    public static final byte MAGIC_0 = 0x44;           // 'D'
    public static final byte MAGIC_1 = 0x41;           // 'A' (Plaintext handshake)
    public static final byte MAGIC_1_ENCRYPTED = 0x45; // 'E' (AES-256-GCM Encrypted)
    public static final int MAX_PAYLOAD_SIZE = 4 * 1024 * 1024; // 4 MB safety cap

    // System shortcut constants
    public static final byte SHORTCUT_ALT_TAB = 1;
    public static final byte SHORTCUT_SHOW_DESKTOP = 2;
    public static final byte SHORTCUT_TASK_MANAGER = 3;
    public static final byte SHORTCUT_COPY = 4;
    public static final byte SHORTCUT_PASTE = 5;
    public static final byte SHORTCUT_LOCK_WORKSTATION = 6;

    // Live screen annotation action constants
    public static final byte ANNOTATION_STROKE = 1;
    public static final byte ANNOTATION_CLEAR = 2;

    private final LoaiGoiTin type;
    private final byte[] payload;

    public KhungGoiTcp(LoaiGoiTin type, byte[] payload) {
        this.type = type;
        this.payload = payload == null ? new byte[0] : payload;
    }

    public LoaiGoiTin getType() {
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

    public static byte[] encodeToBytes(LoaiGoiTin type, PayloadWriter writer) throws IOException {
        ByteArrayOutputStream wire = new ByteArrayOutputStream(128);
        try (DataOutputStream dos = new DataOutputStream(wire)) {
            write(dos, type, null, writer);
        }
        return wire.toByteArray();
    }

    public static void write(DataOutputStream out, LoaiGoiTin type, PayloadWriter writer) throws IOException {
        write(out, type, null, writer);
    }

    public static void write(DataOutputStream out, LoaiGoiTin type, MaHoaPhien crypto, PayloadWriter writer)
            throws IOException {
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
        if (crypto != null) {
            byte[] aad = new byte[]{MAGIC_0, MAGIC_1_ENCRYPTED, type.getCode()};
            byte[] encrypted = crypto.encrypt(bytes, aad);
            writeWire(out, MAGIC_1_ENCRYPTED, type, encrypted);
        } else {
            writeWire(out, MAGIC_1, type, bytes);
        }
    }

    public static void writeRaw(DataOutputStream out, LoaiGoiTin type, byte[] payload) throws IOException {
        writeWire(out, MAGIC_1, type, payload);
    }

    private static void writeWire(DataOutputStream out, byte magic1, LoaiGoiTin type, byte[] payload) throws IOException {
        byte[] safe = payload == null ? new byte[0] : payload;
        if (safe.length > MAX_PAYLOAD_SIZE) {
            throw new IOException("Payload exceeds max allowed frame size: " + safe.length);
        }
        synchronized (out) {
            out.writeByte(MAGIC_0);
            out.writeByte(magic1);
            out.writeByte(type.getCode());
            out.writeInt(safe.length);
            if (safe.length > 0) {
                out.write(safe);
            }
            out.flush();
        }
    }

    public static KhungGoiTcp read(DataInputStream in) throws IOException {
        return read(in, null);
    }

    public static KhungGoiTcp read(DataInputStream in, MaHoaPhien crypto) throws IOException {
        byte m0 = in.readByte();
        byte m1 = in.readByte();
        if (m0 != MAGIC_0 || (m1 != MAGIC_1 && m1 != MAGIC_1_ENCRYPTED)) {
            throw new IOException(String.format("Invalid TCP frame magic bytes: 0x%02X 0x%02X", m0, m1));
        }
        byte code = in.readByte();
        LoaiGoiTin type;
        try {
            type = LoaiGoiTin.fromCode(code);
        } catch (IllegalArgumentException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
        int length = in.readInt();
        if (length < 0 || length > MAX_PAYLOAD_SIZE) {
            throw new IOException("Corrupted TCP payload length: " + length);
        }
        byte[] data = new byte[length];
        if (length > 0) {
            in.readFully(data);
        }
        if (m1 == MAGIC_1_ENCRYPTED) {
            if (crypto == null) {
                throw new IOException("Received encrypted E2EE frame without active MaHoaPhien key");
            }
            byte[] aad = new byte[]{MAGIC_0, MAGIC_1_ENCRYPTED, code};
            data = crypto.decrypt(data, aad);
        } else if (crypto != null) {
            throw new IOException("Rejected unencrypted frame during active AES-256-GCM session");
        }
        return new KhungGoiTcp(type, data);
    }

    public static void writeLargeString(DataOutputStream out, String text, int maxBytes) throws IOException {
        byte[] utf8 = (text == null ? "" : text).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int len = Math.min(utf8.length, Math.max(0, maxBytes));
        out.writeInt(len);
        if (len > 0) {
            out.write(utf8, 0, len);
        }
    }

    public static String readLargeString(DataInputStream in, int maxBytes) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > maxBytes) {
            throw new IOException("Invalid UTF-8 string length: " + len);
        }
        if (len == 0) {
            return "";
        }
        byte[] utf8 = new byte[len];
        in.readFully(utf8);
        return new String(utf8, java.nio.charset.StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    public interface PayloadWriter {
        void write(DataOutputStream out) throws IOException;
    }
}
