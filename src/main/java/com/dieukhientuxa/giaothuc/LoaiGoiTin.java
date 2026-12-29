package com.dieukhientuxa.giaothuc;

/**
 * Enumeration of all binary packet types carried over the reliable TCP Socket stream.
 */
public enum LoaiGoiTin {
    // Handshake & authentication
    AUTH_HELLO((byte) 0x01),
    AUTH_RESULT((byte) 0x02),

    // Remote mouse & keyboard control (Client -> Host)
    MOUSE_MOVE((byte) 0x10),
    MOUSE_BUTTON((byte) 0x11),
    MOUSE_WHEEL((byte) 0x12),
    KEY_EVENT((byte) 0x13),
    SYSTEM_SHORTCUT((byte) 0x14),
    MONITOR_SELECT((byte) 0x16),
    ANNOTATION_EVENT((byte) 0x17),
    TEXT_INPUT((byte) 0x18),

    // Stream & permission negotiation (+ TCP/WebSocket dirty-tile fallback for cross-network Internet sessions)
    STREAM_CONFIG((byte) 0x20),
    PERMISSION_UPDATE((byte) 0x21),
    SCREEN_TILE((byte) 0x22),
    MONITOR_INFO((byte) 0x23),

    // Collaboration: Live chat, Clipboard sync & Encrypted Real-Time VoIP Audio
    CHAT_MESSAGE((byte) 0x30),
    CLIPBOARD_TEXT((byte) 0x31),
    VOICE_STATE((byte) 0x35),
    AUDIO_FRAME((byte) 0x36),
    PRIVACY_MODE((byte) 0x37),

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

    private static final LoaiGoiTin[] LOOKUP = new LoaiGoiTin[256];

    static {
        for (LoaiGoiTin type : values()) {
            LOOKUP[type.code & 0xFF] = type;
        }
    }

    private final byte code;

    LoaiGoiTin(byte code) {
        this.code = code;
    }

    public byte getCode() {
        return code;
    }

    public static LoaiGoiTin fromCode(byte code) {
        LoaiGoiTin found = LOOKUP[code & 0xFF];
        if (found == null) {
            throw new IllegalArgumentException(String.format("Unknown TCP LoaiGoiTin: 0x%02X", code & 0xFF));
        }
        return found;
    }
}
