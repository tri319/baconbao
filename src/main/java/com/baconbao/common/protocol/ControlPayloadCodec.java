package com.baconbao.common.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Big-Endian binary encoder/decoder for remote control and latency measurement payloads.
 */
public final class ControlPayloadCodec {

    public static final int MOUSE_MOVE_SIZE = 4;
    public static final int MOUSE_BUTTON_SIZE = 2;
    public static final int MOUSE_WHEEL_SIZE = 2;
    public static final int KEY_EVENT_SIZE = 5;
    public static final int PING_PONG_SIZE = 8;

    public static final int BUTTON_LEFT = 1;
    public static final int BUTTON_MIDDLE = 2;
    public static final int BUTTON_RIGHT = 3;

    private static final int MAX_UINT16 = 0xFFFF;

    private ControlPayloadCodec() {
    }

    /**
     * Decoded normalized pointer position in {@code [0..65535]}.
     */
    public record MouseMovePayload(int normX, int normY) {
    }

    /**
     * Decoded mouse button state change ({@code button} 1=Left, 2=Middle, 3=Right).
     */
    public record MouseButtonPayload(int button, boolean pressed) {
    }

    /**
     * Decoded keyboard key event ({@code java.awt.event.KeyEvent.VK_*}).
     */
    public record KeyEventPayload(int vkCode, boolean pressed) {
    }

    /**
     * Encodes normalized coordinates {@code (normX, normY)} in {@code [0..65535]} into 4 bytes.
     */
    public static byte[] encodeMouseMove(int normX, int normY) {
        validateUnsigned16("normX", normX);
        validateUnsigned16("normY", normY);

        return ByteBuffer.allocate(MOUSE_MOVE_SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .putShort((short) normX)
                .putShort((short) normY)
                .array();
    }

    /**
     * Decodes a 4-byte {@code MOUSE_MOVE} payload.
     */
    public static MouseMovePayload decodeMouseMove(byte[] payload) {
        ByteBuffer bb = wrapAndValidateLength(payload, MOUSE_MOVE_SIZE, "MOUSE_MOVE");
        int normX = bb.getShort() & MAX_UINT16;
        int normY = bb.getShort() & MAX_UINT16;
        return new MouseMovePayload(normX, normY);
    }

    /**
     * Encodes a mouse button press/release event into 2 bytes.
     */
    public static byte[] encodeMouseButton(int button, boolean pressed) {
        validateMouseButton(button);

        return ByteBuffer.allocate(MOUSE_BUTTON_SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .put((byte) button)
                .put((byte) (pressed ? 1 : 0))
                .array();
    }

    /**
     * Decodes a 2-byte {@code MOUSE_BUTTON} payload.
     */
    public static MouseButtonPayload decodeMouseButton(byte[] payload) {
        ByteBuffer bb = wrapAndValidateLength(payload, MOUSE_BUTTON_SIZE, "MOUSE_BUTTON");
        int button = bb.get() & 0xFF;
        validateMouseButton(button);
        boolean pressed = decodePressedFlag(bb.get(), "MOUSE_BUTTON");
        return new MouseButtonPayload(button, pressed);
    }

    /**
     * Encodes a mouse wheel scroll delta as a signed 16-bit integer (2 bytes).
     */
    public static byte[] encodeMouseWheel(int wheelRotation) {
        if (wheelRotation < Short.MIN_VALUE || wheelRotation > Short.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "wheelRotation out of signed 16-bit range: " + wheelRotation);
        }
        return ByteBuffer.allocate(MOUSE_WHEEL_SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .putShort((short) wheelRotation)
                .array();
    }

    /**
     * Decodes a 2-byte {@code MOUSE_WHEEL} payload into a signed wheel rotation delta.
     */
    public static int decodeMouseWheel(byte[] payload) {
        ByteBuffer bb = wrapAndValidateLength(payload, MOUSE_WHEEL_SIZE, "MOUSE_WHEEL");
        return bb.getShort();
    }

    /**
     * Encodes a keyboard event ({@code vkCode}, {@code pressed}) into 5 bytes.
     */
    public static byte[] encodeKeyEvent(int vkCode, boolean pressed) {
        return ByteBuffer.allocate(KEY_EVENT_SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(vkCode)
                .put((byte) (pressed ? 1 : 0))
                .array();
    }

    /**
     * Decodes a 5-byte {@code KEY_EVENT} payload.
     */
    public static KeyEventPayload decodeKeyEvent(byte[] payload) {
        ByteBuffer bb = wrapAndValidateLength(payload, KEY_EVENT_SIZE, "KEY_EVENT");
        int vkCode = bb.getInt();
        boolean pressed = decodePressedFlag(bb.get(), "KEY_EVENT");
        return new KeyEventPayload(vkCode, pressed);
    }

    /**
     * Encodes a 64-bit nanosecond timestamp for {@code PING} or {@code PONG} (8 bytes).
     */
    public static byte[] encodeTimestamp(long timestampNanos) {
        return ByteBuffer.allocate(PING_PONG_SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .putLong(timestampNanos)
                .array();
    }

    /**
     * Decodes an 8-byte {@code PING} or {@code PONG} timestamp payload.
     */
    public static long decodeTimestamp(byte[] payload) {
        ByteBuffer bb = wrapAndValidateLength(payload, PING_PONG_SIZE, "PING/PONG");
        return bb.getLong();
    }

    private static ByteBuffer wrapAndValidateLength(byte[] payload, int expectedLength, String name) {
        if (payload == null) {
            throw new IllegalArgumentException(name + " payload must not be null");
        }
        if (payload.length != expectedLength) {
            throw new IllegalArgumentException(
                    name + " payload must be " + expectedLength + " bytes, got " + payload.length);
        }
        return ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
    }

    private static void validateUnsigned16(String field, int value) {
        if (value < 0 || value > MAX_UINT16) {
            throw new IllegalArgumentException(
                    field + " out of range [0.." + MAX_UINT16 + "]: " + value);
        }
    }

    private static void validateMouseButton(int button) {
        if (button < BUTTON_LEFT || button > BUTTON_RIGHT) {
            throw new IllegalArgumentException(
                    "Invalid mouse button code (expected 1..3): " + button);
        }
    }

    private static boolean decodePressedFlag(byte flag, String name) {
        if (flag == 1) {
            return true;
        }
        if (flag == 0) {
            return false;
        }
        throw new IllegalArgumentException(
                name + " pressed flag must be 0 or 1, got " + (flag & 0xFF));
    }
}
