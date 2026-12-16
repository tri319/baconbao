package com.baconbao.common.protocol;

/**
 * Defines all TCP control, session, utility, and lifecycle packet types.
 */
public enum PacketType {
    // Session & NAT traversal
    REGISTER_HOST((byte) 0x01),
    REGISTER_ACK((byte) 0x02),
    SESSION_REQ((byte) 0x03),
    SESSION_DECISION((byte) 0x04),
    P2P_CANDIDATE((byte) 0x05),

    // Input control
    MOUSE_MOVE((byte) 0x10),
    MOUSE_BUTTON((byte) 0x11),
    MOUSE_WHEEL((byte) 0x12),
    KEY_EVENT((byte) 0x13),

    // Utilities
    CLIPBOARD_SYNC((byte) 0x20),
    FILE_OFFER((byte) 0x30),
    FILE_CHUNK((byte) 0x31),
    FILE_ACK((byte) 0x32),

    // Network & teardown
    PING((byte) 0x40),
    PONG((byte) 0x41),
    STREAM_CONTROL((byte) 0x42),

    // Multi-host lab & hot permission
    LAB_LIST_REQ((byte) 0x50),
    LAB_LIST_RES((byte) 0x51),
    HOST_THUMBNAIL((byte) 0x52),
    PERMISSION_UPDATE((byte) 0x53),

    // Admin authentication & SQL Server audit history
    ADMIN_LOGIN_REQ((byte) 0x54),
    ADMIN_LOGIN_RES((byte) 0x55),
    AUDIT_QUERY_REQ((byte) 0x56),
    AUDIT_QUERY_RES((byte) 0x57),

    EXIT((byte) 0xFF);

    private static final PacketType[] CODE_MAP = new PacketType[256];

    static {
        for (PacketType type : values()) {
            CODE_MAP[type.code & 0xFF] = type;
        }
    }

    private final byte code;

    PacketType(byte code) {
        this.code = code;
    }

    /**
     * Returns the fixed 1-byte protocol code for this packet type.
     */
    public byte getCode() {
        return code;
    }

    /**
     * Resolves a protocol byte code to its {@link PacketType}.
     *
     * @param code wire byte code
     * @return matching {@link PacketType}
     * @throws IllegalArgumentException if the code does not correspond to a known packet type
     */
    public static PacketType fromCode(byte code) {
        PacketType type = CODE_MAP[code & 0xFF];
        if (type == null) {
            throw new IllegalArgumentException(
                    String.format("Unknown PacketType code: 0x%02X", code & 0xFF));
        }
        return type;
    }
}
