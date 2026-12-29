package com.dieukhientuxa.giaothuc;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * MTU-safe UDP datagram codec for streaming dirty screen tiles.
 * Splits JPEG tile payloads into chunks <= 1350 bytes so packets never exceed
 * Ethernet/Wi-Fi MTU (1500 bytes) or UDP datagram limits even on 4K displays.
 *
 * Header layout (22 bytes):
 * [0..1]   Magic 0x44 0x55 ('D', 'U')
 * [2..5]   frameId (int)
 * [6]      tileIndex (byte 0..255)
 * [7]      flags (byte: bit 0 = keyframe)
 * [8..9]   tileX (short)
 * [10..11] tileY (short)
 * [12..13] tileW (short)
 * [14..15] tileH (short)
 * [16..17] screenW (short)
 * [18..19] screenH (short)
 * [20]     chunkIndex (byte 0..chunkCount-1)
 * [21]     chunkCount (byte 1..255)
 * [22..N]  JPEG chunk bytes
 */
public final class BoMaHoaManhUdp {

    public static final byte MAGIC_0 = 0x44; // 'D'
    public static final byte MAGIC_1 = 0x55; // 'U'
    public static final int HEADER_SIZE = 22;
    public static final int MAX_CHUNK_PAYLOAD = 1350;
    public static final int MAX_PACKET_SIZE = HEADER_SIZE + MAX_CHUNK_PAYLOAD;

    // UDP handshake ping sent from Client UDP socket -> Server UDP socket
    public static final String UDP_HELLO_PREFIX = "DA_UDP_READY:";

    private BoMaHoaManhUdp() {
    }

    public record TileChunk(
            int frameId,
            int tileIndex,
            boolean keyframe,
            boolean encrypted,
            int tileX,
            int tileY,
            int tileW,
            int tileH,
            int screenW,
            int screenH,
            int chunkIndex,
            int chunkCount,
            byte[] data
    ) {
    }

    public static List<byte[]> encodeTile(
            int frameId,
            int tileIndex,
            boolean keyframe,
            int tileX,
            int tileY,
            int tileW,
            int tileH,
            int screenW,
            int screenH,
            byte[] jpegBytes) {
        return encodeTile(frameId, tileIndex, keyframe, false, tileX, tileY, tileW, tileH, screenW, screenH, jpegBytes);
    }

    public static List<byte[]> encodeTile(
            int frameId,
            int tileIndex,
            boolean keyframe,
            boolean encrypted,
            int tileX,
            int tileY,
            int tileW,
            int tileH,
            int screenW,
            int screenH,
            byte[] payloadBytes) {

        int totalLen = payloadBytes.length;
        int chunkCount = Math.max(1, (totalLen + MAX_CHUNK_PAYLOAD - 1) / MAX_CHUNK_PAYLOAD);
        if (chunkCount > 255) {
            throw new IllegalArgumentException("Tile JPEG too large for UDP chunking: " + totalLen);
        }

        List<byte[]> packets = new ArrayList<>(chunkCount);
        byte flags = (byte) ((keyframe ? 0x01 : 0x00) | (encrypted ? 0x02 : 0x00));

        for (int idx = 0; idx < chunkCount; idx++) {
            int offset = idx * MAX_CHUNK_PAYLOAD;
            int chunkLen = Math.min(MAX_CHUNK_PAYLOAD, totalLen - offset);

            byte[] packet = new byte[HEADER_SIZE + chunkLen];
            ByteBuffer buf = ByteBuffer.wrap(packet);
            buf.put(MAGIC_0);
            buf.put(MAGIC_1);
            buf.putInt(frameId);
            buf.put((byte) (tileIndex & 0xFF));
            buf.put(flags);
            buf.putShort((short) tileX);
            buf.putShort((short) tileY);
            buf.putShort((short) tileW);
            buf.putShort((short) tileH);
            buf.putShort((short) screenW);
            buf.putShort((short) screenH);
            buf.put((byte) (idx & 0xFF));
            buf.put((byte) (chunkCount & 0xFF));
            if (chunkLen > 0) {
                buf.put(payloadBytes, offset, chunkLen);
            }
            packets.add(packet);
        }
        return packets;
    }

    public static TileChunk decodeChunk(byte[] buffer, int length) {
        if (length < HEADER_SIZE) {
            return null;
        }
        if (buffer[0] != MAGIC_0 || buffer[1] != MAGIC_1) {
            return null;
        }
        ByteBuffer buf = ByteBuffer.wrap(buffer, 0, length);
        buf.get(); // magic 0
        buf.get(); // magic 1
        int frameId = buf.getInt();
        int tileIndex = buf.get() & 0xFF;
        int rawFlags = buf.get() & 0xFF;
        boolean keyframe = (rawFlags & 0x01) != 0;
        boolean encrypted = (rawFlags & 0x02) != 0;
        int tileX = buf.getShort() & 0xFFFF;
        int tileY = buf.getShort() & 0xFFFF;
        int tileW = buf.getShort() & 0xFFFF;
        int tileH = buf.getShort() & 0xFFFF;
        int screenW = buf.getShort() & 0xFFFF;
        int screenH = buf.getShort() & 0xFFFF;
        int chunkIndex = buf.get() & 0xFF;
        int chunkCount = buf.get() & 0xFF;

        if (chunkCount <= 0 || chunkIndex >= chunkCount
                || tileW <= 0 || tileH <= 0
                || screenW <= 0 || screenH <= 0
                || screenW > 16384 || screenH > 16384
                || tileX + tileW > screenW || tileY + tileH > screenH) {
            return null;
        }

        int payloadLen = length - HEADER_SIZE;
        byte[] payload = new byte[payloadLen];
        buf.get(payload);

        return new TileChunk(
                frameId,
                tileIndex,
                keyframe,
                encrypted,
                tileX,
                tileY,
                tileW,
                tileH,
                screenW,
                screenH,
                chunkIndex,
                chunkCount,
                payload
        );
    }
}
