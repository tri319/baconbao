package com.baconbao.common.protocol;

import java.util.Arrays;
import java.util.Objects;

/**
 * Represents a framed TCP protocol packet with type and binary payload.
 */
public final class TcpPacket {

    public static final short MAGIC = (short) 0x4E50;
    public static final byte VERSION = (byte) 0x01;
    public static final int MAX_PAYLOAD_SIZE = 16 * 1024 * 1024;

    private static final byte[] EMPTY_PAYLOAD = new byte[0];

    private final PacketType type;
    private final byte[] payload;

    /**
     * Creates a TCP packet with an empty payload.
     */
    public TcpPacket(PacketType type) {
        this(type, EMPTY_PAYLOAD);
    }

    /**
     * Creates a TCP packet with the specified type and payload.
     * Null payloads are normalized to an empty byte array.
     */
    public TcpPacket(PacketType type, byte[] payload) {
        this.type = Objects.requireNonNull(type, "PacketType must not be null");
        this.payload = (payload == null || payload.length == 0) ? EMPTY_PAYLOAD : payload;
    }

    public PacketType getType() {
        return type;
    }

    public byte[] getPayload() {
        return payload;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TcpPacket other)) {
            return false;
        }
        return type == other.type && Arrays.equals(payload, other.payload);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(type);
        result = 31 * result + Arrays.hashCode(payload);
        return result;
    }

    @Override
    public String toString() {
        return "TcpPacket{type=" + type + ", payloadLength=" + payload.length + '}';
    }
}
