package com.baconbao.common.protocol;

import java.util.Arrays;
import java.util.Objects;

/**
 * MTU-safe UDP tile chunk packet with a fixed 18-byte header.
 */
public final class UdpTilePacket {

    public static final int HEADER_SIZE = 18;
    public static final int MAX_PACKET_SIZE = 1200;
    public static final int MAX_PAYLOAD_SIZE = 1182;
    public static final int FLAG_KEYFRAME = 0x0001;

    private static final byte[] EMPTY_DATA = new byte[0];

    private final int sessionId;
    private final int frameId;
    private final int tileIndex;
    private final int chunkIndex;
    private final int totalChunks;
    private final int tileX;
    private final int tileY;
    private final int flags;
    private final byte[] data;

    /**
     * Constructs a UDP tile packet.
     *
     * @param sessionId   32-bit session identifier
     * @param frameId     32-bit sequential frame identifier
     * @param tileIndex   unsigned 16-bit tile index (0..65535)
     * @param chunkIndex  unsigned 8-bit chunk index (0..255)
     * @param totalChunks unsigned 8-bit total chunk count (1..255)
     * @param tileX       unsigned 16-bit tile X coordinate (0..65535)
     * @param tileY       unsigned 16-bit tile Y coordinate (0..65535)
     * @param flags       unsigned 16-bit bitmask flags (0..65535)
     * @param data        tile chunk payload (at most {@link #MAX_PAYLOAD_SIZE} bytes)
     */
    public UdpTilePacket(
            int sessionId,
            int frameId,
            int tileIndex,
            int chunkIndex,
            int totalChunks,
            int tileX,
            int tileY,
            int flags,
            byte[] data) {
        this.sessionId = sessionId;
        this.frameId = frameId;
        this.tileIndex = tileIndex;
        this.chunkIndex = chunkIndex;
        this.totalChunks = totalChunks;
        this.tileX = tileX;
        this.tileY = tileY;
        this.flags = flags;
        this.data = (data == null || data.length == 0) ? EMPTY_DATA : data;
    }

    public int getSessionId() {
        return sessionId;
    }

    public int getFrameId() {
        return frameId;
    }

    public int getTileIndex() {
        return tileIndex;
    }

    public int getChunkIndex() {
        return chunkIndex;
    }

    public int getTotalChunks() {
        return totalChunks;
    }

    public int getTileX() {
        return tileX;
    }

    public int getTileY() {
        return tileY;
    }

    public int getFlags() {
        return flags;
    }

    public byte[] getData() {
        return data;
    }

    public boolean isKeyframe() {
        return (flags & FLAG_KEYFRAME) != 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof UdpTilePacket other)) {
            return false;
        }
        return sessionId == other.sessionId
                && frameId == other.frameId
                && tileIndex == other.tileIndex
                && chunkIndex == other.chunkIndex
                && totalChunks == other.totalChunks
                && tileX == other.tileX
                && tileY == other.tileY
                && flags == other.flags
                && Arrays.equals(data, other.data);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(sessionId, frameId, tileIndex, chunkIndex, totalChunks, tileX, tileY, flags);
        result = 31 * result + Arrays.hashCode(data);
        return result;
    }

    @Override
    public String toString() {
        return "UdpTilePacket{"
                + "sessionId=" + sessionId
                + ", frameId=" + frameId
                + ", tileIndex=" + tileIndex
                + ", chunkIndex=" + chunkIndex
                + ", totalChunks=" + totalChunks
                + ", tileX=" + tileX
                + ", tileY=" + tileY
                + ", flags=" + flags
                + ", dataLength=" + data.length
                + '}';
    }
}
