package com.baconbao.common.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Binary Big-Endian encoder/decoder for bidirectional file transfer packets:
 * {@code FILE_OFFER}, {@code FILE_CHUNK}, and {@code FILE_ACK}.
 */
public final class FileTransferCodec {

    public static final byte STATUS_ACCEPTED = 1;
    public static final byte STATUS_REJECTED = 2;
    public static final byte STATUS_VERIFIED_OK = 4;
    public static final byte STATUS_HASH_MISMATCH = 5;

    private FileTransferCodec() {
    }

    public record FileOffer(int transferId, String fileName, long fileSize, String sha256Hex) {
    }

    public record FileChunk(int transferId, int chunkIndex, byte[] chunkData) {
    }

    public record FileAck(int transferId, byte status, String message) {
    }

    /**
     * Strips directory segments, traversal sequences, and illegal filename characters
     * to guarantee safe file creation inside the target download folder.
     */
    public static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "received_file";
        }
        String normalized = rawName.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String base = (lastSlash >= 0) ? normalized.substring(lastSlash + 1) : normalized;
        base = base.replace("..", "_").replaceAll("[<>:\"/\\\\|?*\\x00-\\x1F]", "_").trim();
        if (base.isEmpty() || ".".equals(base)) {
            return "received_file";
        }
        return base;
    }

    public static byte[] encodeOffer(int transferId, String fileName, long fileSize, String sha256Hex) {
        if (fileSize < 0) {
            throw new IllegalArgumentException("fileSize must not be negative: " + fileSize);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(transferId);
            out.writeUTF(sanitizeFileName(fileName));
            out.writeLong(fileSize);
            out.writeUTF(sha256Hex == null ? "" : sha256Hex.trim());
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FILE_OFFER", ex);
        }
    }

    public static FileOffer decodeOffer(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            int transferId = in.readInt();
            String safeName = sanitizeFileName(in.readUTF());
            long fileSize = in.readLong();
            String sha256 = in.readUTF();
            if (fileSize < 0) {
                throw new IOException("Invalid negative fileSize in FILE_OFFER: " + fileSize);
            }
            return new FileOffer(transferId, safeName, fileSize, sha256);
        }
    }

    public static byte[] encodeChunk(int transferId, int chunkIndex, byte[] chunkData, int length) {
        if (chunkData == null || length < 0 || length > chunkData.length) {
            throw new IllegalArgumentException("Invalid chunk buffer/length");
        }
        return ByteBuffer.allocate(8 + length)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(transferId)
                .putInt(chunkIndex)
                .put(chunkData, 0, length)
                .array();
    }

    public static FileChunk decodeChunk(byte[] payload) throws IOException {
        if (payload == null || payload.length < 8) {
            throw new IOException("FILE_CHUNK payload must be at least 8 bytes");
        }
        ByteBuffer bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int transferId = bb.getInt();
        int chunkIndex = bb.getInt();
        byte[] data = new byte[payload.length - 8];
        bb.get(data);
        return new FileChunk(transferId, chunkIndex, data);
    }

    public static byte[] encodeAck(int transferId, byte status, String message) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(transferId);
            out.writeByte(status);
            out.writeUTF(message == null ? "" : message);
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FILE_ACK", ex);
        }
    }

    public static FileAck decodeAck(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            return new FileAck(in.readInt(), in.readByte(), in.readUTF());
        }
    }

    private static DataInputStream newStream(byte[] payload) throws IOException {
        if (payload == null) {
            throw new IOException("File transfer payload must not be null");
        }
        return new DataInputStream(new ByteArrayInputStream(payload));
    }
}
