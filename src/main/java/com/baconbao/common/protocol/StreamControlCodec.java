package com.baconbao.common.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Big-Endian binary encoder/decoder for {@link PacketType#STREAM_CONTROL} sub-commands.
 */
public final class StreamControlCodec {

    public static final byte SUBTYPE_START_STREAM = 1;
    public static final byte SUBTYPE_STOP_STREAM = 2;
    public static final byte SUBTYPE_KEYFRAME_REQ = 3;
    public static final byte SUBTYPE_STATS_REPORT = 4;
    public static final byte SUBTYPE_SCREEN_INFO = 5;

    private StreamControlCodec() {
    }

    /**
     * Sealed hierarchy representing all supported {@code STREAM_CONTROL} messages.
     */
    public sealed interface StreamControlMessage
            permits StartStream, StopStream, KeyframeRequest, StatsReport, ScreenInfo {
    }

    public record StartStream(int sessionId, int clientUdpPort) implements StreamControlMessage {
    }

    public record StopStream() implements StreamControlMessage {
    }

    public record KeyframeRequest() implements StreamControlMessage {
    }

    public record StatsReport(float rttMs, float packetLossPct) implements StreamControlMessage {
    }

    public record ScreenInfo(int scaledWidth, int scaledHeight, int tileSize) implements StreamControlMessage {
    }

    /**
     * Encodes {@code START_STREAM}: {@code [1B subType=1][4B sessionId][4B clientUdpPort]}.
     */
    public static byte[] encodeStartStream(int sessionId, int clientUdpPort) {
        if (clientUdpPort < 1 || clientUdpPort > 65_535) {
            throw new IllegalArgumentException("Invalid client UDP port: " + clientUdpPort);
        }
        return ByteBuffer.allocate(9)
                .order(ByteOrder.BIG_ENDIAN)
                .put(SUBTYPE_START_STREAM)
                .putInt(sessionId)
                .putInt(clientUdpPort)
                .array();
    }

    /**
     * Encodes {@code STOP_STREAM}: {@code [1B subType=2]}.
     */
    public static byte[] encodeStopStream() {
        return new byte[]{SUBTYPE_STOP_STREAM};
    }

    /**
     * Encodes {@code KEYFRAME_REQ}: {@code [1B subType=3]}.
     */
    public static byte[] encodeKeyframeRequest() {
        return new byte[]{SUBTYPE_KEYFRAME_REQ};
    }

    /**
     * Encodes {@code STATS_REPORT}: {@code [1B subType=4][4B rttMs][4B packetLossPct]}.
     */
    public static byte[] encodeStatsReport(float rttMs, float packetLossPct) {
        return ByteBuffer.allocate(9)
                .order(ByteOrder.BIG_ENDIAN)
                .put(SUBTYPE_STATS_REPORT)
                .putFloat(Math.max(0.0f, rttMs))
                .putFloat(Math.max(0.0f, packetLossPct))
                .array();
    }

    /**
     * Encodes {@code SCREEN_INFO}: {@code [1B subType=5][4B scaledWidth][4B scaledHeight][4B tileSize]}.
     */
    public static byte[] encodeScreenInfo(int scaledWidth, int scaledHeight, int tileSize) {
        if (scaledWidth <= 0 || scaledHeight <= 0 || tileSize <= 0) {
            throw new IllegalArgumentException(
                    "Invalid screen info dimensions: " + scaledWidth + "x" + scaledHeight + ", tile=" + tileSize);
        }
        return ByteBuffer.allocate(13)
                .order(ByteOrder.BIG_ENDIAN)
                .put(SUBTYPE_SCREEN_INFO)
                .putInt(scaledWidth)
                .putInt(scaledHeight)
                .putInt(tileSize)
                .array();
    }

    /**
     * Decodes a {@code STREAM_CONTROL} binary payload into its typed message record.
     */
    public static StreamControlMessage decode(byte[] payload) {
        if (payload == null || payload.length < 1) {
            throw new IllegalArgumentException("STREAM_CONTROL payload must not be null or empty");
        }

        ByteBuffer bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        byte subType = bb.get();

        return switch (subType) {
            case SUBTYPE_START_STREAM -> {
                validateLength(payload.length, 9, "START_STREAM");
                int sessionId = bb.getInt();
                int clientUdpPort = bb.getInt();
                if (clientUdpPort < 1 || clientUdpPort > 65_535) {
                    throw new IllegalArgumentException("Invalid client UDP port: " + clientUdpPort);
                }
                yield new StartStream(sessionId, clientUdpPort);
            }
            case SUBTYPE_STOP_STREAM -> {
                validateLength(payload.length, 1, "STOP_STREAM");
                yield new StopStream();
            }
            case SUBTYPE_KEYFRAME_REQ -> {
                validateLength(payload.length, 1, "KEYFRAME_REQ");
                yield new KeyframeRequest();
            }
            case SUBTYPE_STATS_REPORT -> {
                validateLength(payload.length, 9, "STATS_REPORT");
                float rttMs = bb.getFloat();
                float lossPct = bb.getFloat();
                yield new StatsReport(rttMs, lossPct);
            }
            case SUBTYPE_SCREEN_INFO -> {
                validateLength(payload.length, 13, "SCREEN_INFO");
                int scaledWidth = bb.getInt();
                int scaledHeight = bb.getInt();
                int tileSize = bb.getInt();
                if (scaledWidth <= 0 || scaledHeight <= 0 || tileSize <= 0) {
                    throw new IllegalArgumentException("Invalid SCREEN_INFO dimensions");
                }
                yield new ScreenInfo(scaledWidth, scaledHeight, tileSize);
            }
            default -> throw new IllegalArgumentException(
                    "Unknown STREAM_CONTROL subType: " + (subType & 0xFF));
        };
    }

    private static void validateLength(int actual, int expected, String name) {
        if (actual != expected) {
            throw new IllegalArgumentException(
                    name + " payload must be " + expected + " bytes, got " + actual);
        }
    }
}
