package com.baconbao.common.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Big-Endian binary encoder/decoder for {@link UdpTilePacket}.
 */
public final class UdpCodec {

    private static final int MAX_UINT16 = 0xFFFF;
    private static final int MAX_UINT8 = 0xFF;

    private UdpCodec() {
    }

    /**
     * Encodes a {@link UdpTilePacket} into an MTU-safe Big-Endian datagram byte array.
     *
     * @throws IllegalArgumentException if any unsigned field is out of range or payload exceeds {@link UdpTilePacket#MAX_PAYLOAD_SIZE}
     */
    public static byte[] encode(UdpTilePacket packet) {
        if (packet == null) {
            throw new IllegalArgumentException("UdpTilePacket must not be null");
        }

        validateRange("tileIndex", packet.getTileIndex(), 0, MAX_UINT16);
        validateRange("chunkIndex", packet.getChunkIndex(), 0, MAX_UINT8);
        validateRange("totalChunks", packet.getTotalChunks(), 1, MAX_UINT8);
        validateRange("tileX", packet.getTileX(), 0, MAX_UINT16);
        validateRange("tileY", packet.getTileY(), 0, MAX_UINT16);
        validateRange("flags", packet.getFlags(), 0, MAX_UINT16);

        byte[] data = packet.getData();
        if (data.length > UdpTilePacket.MAX_PAYLOAD_SIZE) {
            throw new IllegalArgumentException(
                    "UDP payload size exceeds MAX_PAYLOAD_SIZE: "
                            + data.length + " > " + UdpTilePacket.MAX_PAYLOAD_SIZE);
        }

        ByteBuffer buffer = ByteBuffer
                .allocate(UdpTilePacket.HEADER_SIZE + data.length)
                .order(ByteOrder.BIG_ENDIAN);

        buffer.putInt(packet.getSessionId());
        buffer.putInt(packet.getFrameId());
        buffer.putShort((short) packet.getTileIndex());
        buffer.put((byte) packet.getChunkIndex());
        buffer.put((byte) packet.getTotalChunks());
        buffer.putShort((short) packet.getTileX());
        buffer.putShort((short) packet.getTileY());
        buffer.putShort((short) packet.getFlags());
        if (data.length > 0) {
            buffer.put(data);
        }

        return buffer.array();
    }

    /**
     * Decodes a Big-Endian datagram buffer into a {@link UdpTilePacket}.
     *
     * @throws IllegalArgumentException if the buffer is null or length is outside {@code [HEADER_SIZE, MAX_PACKET_SIZE]}
     */
    public static UdpTilePacket decode(byte[] buffer, int length) {
        if (buffer == null) {
            throw new IllegalArgumentException("Buffer must not be null");
        }
        if (length < UdpTilePacket.HEADER_SIZE || length > UdpTilePacket.MAX_PACKET_SIZE) {
            throw new IllegalArgumentException(
                    "Invalid UDP packet length: " + length
                            + " (allowed: " + UdpTilePacket.HEADER_SIZE + ".." + UdpTilePacket.MAX_PACKET_SIZE + ")");
        }
        if (length > buffer.length) {
            throw new IllegalArgumentException(
                    "Packet length " + length + " exceeds buffer capacity " + buffer.length);
        }

        ByteBuffer bb = ByteBuffer.wrap(buffer, 0, length).order(ByteOrder.BIG_ENDIAN);

        int sessionId = bb.getInt();
        int frameId = bb.getInt();
        int tileIndex = bb.getShort() & MAX_UINT16;
        int chunkIndex = bb.get() & MAX_UINT8;
        int totalChunks = bb.get() & MAX_UINT8;
        int tileX = bb.getShort() & MAX_UINT16;
        int tileY = bb.getShort() & MAX_UINT16;
        int flags = bb.getShort() & MAX_UINT16;

        validateRange("totalChunks", totalChunks, 1, MAX_UINT8);

        int payloadLength = length - UdpTilePacket.HEADER_SIZE;
        byte[] data = new byte[payloadLength];
        if (payloadLength > 0) {
            bb.get(data);
        }

        return new UdpTilePacket(
                sessionId,
                frameId,
                tileIndex,
                chunkIndex,
                totalChunks,
                tileX,
                tileY,
                flags,
                data);
    }

    private static void validateRange(String field, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    field + " out of range [" + min + ".." + max + "]: " + value);
        }
    }
}
