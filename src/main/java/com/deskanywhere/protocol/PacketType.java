package com.deskanywhere.protocol;

/**
 * Enumeration of all binary packet types carried over the reliable TCP Socket stream.
 */
public enum PacketType {
    // Handshake & authentication
    AUTH_HELLO((byte) 0x01),
    AUTH_RESULT((byte) 0x02),

    // Remote mouse & keyboard control (Client -> Host)
    MOUSE_MOVE((byte) 0x10),
    MOUSE_BUTTON((byte) 0x11),
    MOUSE_WHEEL((byte) 0x12),
    KEY_EVENT((byte) 0x13),
    SYSTEM_SHORTCUT((byte) 0x14),

    // Stream & permission negotiation (+ TCP/WebSocket dirty-tile fallback for cross-network Internet sessions)
    STREAM_CONFIG((byte) 0x20),
    PERMISSION_UPDATE((byte) 0x21),
    SCREEN_TILE((byte) 0x22),

    // Collaboration: Live chat & Clipboard sync
    CHAT_MESSAGE((byte) 0x30),
    CLIPBOARD_TEXT((byte) 0x31),

    // Reliable binary file transfer with SHA-256 verification
    FILE_START((byte) 0x40),
    FILE_CHUNK((byte) 0x41),
    FILE_END((byte) 0x42),
    FILE_STATUS((byte) 0x43),

    // Heartbeat & latency telemetry
    PING((byte) 0x50),
    PONG((byte) 0x51),

    // Clean teardown required by Topic 7 specification
    EXIT((byte) 0xFF);

    private static final PacketType[] LOOKUP = new PacketType[256];

    static {
        for (PacketType type : values()) {
            LOOKUP[type.code & 0xFF] = type;
        }
    }

    private final byte code;

    PacketType(byte code) {
        this.code = code;
    }

    public byte getCode() {
        return code;
    }

    public static PacketType fromCode(byte code) {
        PacketType found = LOOKUP[code & 0xFF];
        if (found == null) {
            throw new IllegalArgumentException(String.format("Unknown TCP PacketType: 0x%02X", code & 0xFF));
        }
        return found;
    }
}
