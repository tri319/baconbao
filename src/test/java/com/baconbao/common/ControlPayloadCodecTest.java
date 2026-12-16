package com.baconbao.common;

import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.ControlPayloadCodec.KeyEventPayload;
import com.baconbao.common.protocol.ControlPayloadCodec.MouseButtonPayload;
import com.baconbao.common.protocol.ControlPayloadCodec.MouseMovePayload;
import java.awt.event.KeyEvent;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPayloadCodecTest {

    @Test
    void mouseMoveRoundTripAndUnsignedBoundaries() {
        byte[] payload = ControlPayloadCodec.encodeMouseMove(65_535, 32_768);
        assertEquals(ControlPayloadCodec.MOUSE_MOVE_SIZE, payload.length);

        ByteBuffer raw = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        assertEquals(65_535, raw.getShort() & 0xFFFF);
        assertEquals(32_768, raw.getShort() & 0xFFFF);

        MouseMovePayload decoded = ControlPayloadCodec.decodeMouseMove(payload);
        assertEquals(65_535, decoded.normX());
        assertEquals(32_768, decoded.normY());

        assertThrows(IllegalArgumentException.class, () -> ControlPayloadCodec.encodeMouseMove(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> ControlPayloadCodec.encodeMouseMove(0, 65_536));
        assertThrows(IllegalArgumentException.class, () -> ControlPayloadCodec.decodeMouseMove(new byte[3]));
    }

    @Test
    void mouseButtonRoundTripAndValidation() {
        byte[] pressLeft = ControlPayloadCodec.encodeMouseButton(ControlPayloadCodec.BUTTON_LEFT, true);
        byte[] releaseRight = ControlPayloadCodec.encodeMouseButton(ControlPayloadCodec.BUTTON_RIGHT, false);
        assertEquals(ControlPayloadCodec.MOUSE_BUTTON_SIZE, pressLeft.length);

        MouseButtonPayload decodedPress = ControlPayloadCodec.decodeMouseButton(pressLeft);
        assertEquals(ControlPayloadCodec.BUTTON_LEFT, decodedPress.button());
        assertTrue(decodedPress.pressed());

        MouseButtonPayload decodedRelease = ControlPayloadCodec.decodeMouseButton(releaseRight);
        assertEquals(ControlPayloadCodec.BUTTON_RIGHT, decodedRelease.button());
        assertFalse(decodedRelease.pressed());

        assertThrows(IllegalArgumentException.class, () -> ControlPayloadCodec.encodeMouseButton(0, true));
        assertThrows(IllegalArgumentException.class, () -> ControlPayloadCodec.encodeMouseButton(4, false));
        assertThrows(IllegalArgumentException.class,
                () -> ControlPayloadCodec.decodeMouseButton(new byte[]{1, 2}));
    }

    @Test
    void mouseWheelRoundTripNegativeAndPositive() {
        byte[] upPayload = ControlPayloadCodec.encodeMouseWheel(-3);
        byte[] downPayload = ControlPayloadCodec.encodeMouseWheel(5);
        assertEquals(ControlPayloadCodec.MOUSE_WHEEL_SIZE, upPayload.length);

        assertEquals(-3, ControlPayloadCodec.decodeMouseWheel(upPayload));
        assertEquals(5, ControlPayloadCodec.decodeMouseWheel(downPayload));

        assertThrows(IllegalArgumentException.class,
                () -> ControlPayloadCodec.encodeMouseWheel(Short.MAX_VALUE + 1));
        assertThrows(IllegalArgumentException.class,
                () -> ControlPayloadCodec.decodeMouseWheel(new byte[1]));
    }

    @Test
    void keyEventRoundTrip() {
        byte[] pressCtrl = ControlPayloadCodec.encodeKeyEvent(KeyEvent.VK_CONTROL, true);
        byte[] releaseTab = ControlPayloadCodec.encodeKeyEvent(KeyEvent.VK_TAB, false);
        assertEquals(ControlPayloadCodec.KEY_EVENT_SIZE, pressCtrl.length);

        KeyEventPayload decodedPress = ControlPayloadCodec.decodeKeyEvent(pressCtrl);
        assertEquals(KeyEvent.VK_CONTROL, decodedPress.vkCode());
        assertTrue(decodedPress.pressed());

        KeyEventPayload decodedRelease = ControlPayloadCodec.decodeKeyEvent(releaseTab);
        assertEquals(KeyEvent.VK_TAB, decodedRelease.vkCode());
        assertFalse(decodedRelease.pressed());

        assertThrows(IllegalArgumentException.class,
                () -> ControlPayloadCodec.decodeKeyEvent(new byte[]{0, 0, 0, 65, 9}));
    }

    @Test
    void pingPongTimestampRoundTrip() {
        long nowNanos = 9_876_543_210_123L;
        byte[] payload = ControlPayloadCodec.encodeTimestamp(nowNanos);
        assertEquals(ControlPayloadCodec.PING_PONG_SIZE, payload.length);
        assertEquals(nowNanos, ControlPayloadCodec.decodeTimestamp(payload));

        assertThrows(IllegalArgumentException.class,
                () -> ControlPayloadCodec.decodeTimestamp(new byte[7]));
    }
}
