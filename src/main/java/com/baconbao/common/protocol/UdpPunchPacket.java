package com.baconbao.common.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Fixed 12-byte UDP packet used for NAT registration, keep-alive, and UDP hole punching.
 * Separated cleanly from {@link UdpTilePacket} (>= 18 bytes) via the 4-byte {@code "PNCH"} magic.
 */
public record UdpPunchPacket(int sessionId, byte role, byte subType) {

    public static final int SIZE = 12;
    public static final int MAGIC = 0x504E4348; // "PNCH"

    public static final byte ROLE_HOST = 1;
    public static final byte ROLE_CLIENT = 2;

    public static final byte SUBTYPE_REGISTER_UDP = 1;
    public static final byte SUBTYPE_PUNCH_PROBE = 2;
    public static final byte SUBTYPE_PUNCH_ACK = 3;

    /**
     * Checks in O(1) without allocation whether {@code buffer[0..length)} is a {@link UdpPunchPacket}.
     */
    public static boolean isPunchPacket(byte[] buffer, int length) {
        if (buffer == null || length != SIZE || buffer.length < SIZE) {
            return false;
        }
        return buffer[0] == 0x50
                && buffer[1] == 0x4E
                && buffer[2] == 0x43
                && buffer[3] == 0x48;
    }

    public byte[] encode() {
        validateRole(role);
        validateSubType(subType);

        return ByteBuffer.allocate(SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(MAGIC)
                .putInt(sessionId)
                .put(role)
                .put(subType)
                .putShort((short) 0)
                .array();
    }

    public static UdpPunchPacket decode(byte[] buffer, int length) {
        if (buffer == null || length != SIZE || buffer.length < SIZE) {
            throw new IllegalArgumentException("UdpPunchPacket must be exactly " + SIZE + " bytes, got " + length);
        }

        ByteBuffer bb = ByteBuffer.wrap(buffer, 0, SIZE).order(ByteOrder.BIG_ENDIAN);
        int magic = bb.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException(String.format("Invalid punch magic: 0x%08X", magic));
        }

        int sessionId = bb.getInt();
        byte role = bb.get();
        byte subType = bb.get();
        bb.getShort(); // reserved

        validateRole(role);
        validateSubType(subType);
        return new UdpPunchPacket(sessionId, role, subType);
    }

    private static void validateRole(byte role) {
        if (role != ROLE_HOST && role != ROLE_CLIENT) {
            throw new IllegalArgumentException("Invalid punch role: " + role);
        }
    }

    private static void validateSubType(byte subType) {
        if (subType != SUBTYPE_REGISTER_UDP
                && subType != SUBTYPE_PUNCH_PROBE
                && subType != SUBTYPE_PUNCH_ACK) {
            throw new IllegalArgumentException("Invalid punch subType: " + subType);
        }
    }
}
