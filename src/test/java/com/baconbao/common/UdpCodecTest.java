package com.baconbao.common;

import com.baconbao.common.protocol.UdpCodec;
import com.baconbao.common.protocol.UdpTilePacket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UdpCodecTest {

    @Test
    void encodeAndDecodeLargeUnsignedValuesInBigEndianHeader() {
        byte[] payload = new byte[]{10, 20, 30, 40, (byte) 0xFF};
        UdpTilePacket packet = new UdpTilePacket(
                0xCAFEBABE,
                0x12345678,
                50_000,
                200,
                255,
                65_535,
                40_000,
                0x8000 | UdpTilePacket.FLAG_KEYFRAME,
                payload);

        byte[] encoded = UdpCodec.encode(packet);
        assertEquals(UdpTilePacket.HEADER_SIZE + payload.length, encoded.length);

        ByteBuffer raw = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals(0xCAFEBABE, raw.getInt());
        assertEquals(0x12345678, raw.getInt());
        assertEquals(50_000, raw.getShort() & 0xFFFF);
        assertEquals(200, raw.get() & 0xFF);
        assertEquals(255, raw.get() & 0xFF);
        assertEquals(65_535, raw.getShort() & 0xFFFF);
        assertEquals(40_000, raw.getShort() & 0xFFFF);
        assertEquals(0x8001, raw.getShort() & 0xFFFF);

        UdpTilePacket decoded = UdpCodec.decode(encoded, encoded.length);
        assertEquals(packet.getSessionId(), decoded.getSessionId());
        assertEquals(packet.getFrameId(), decoded.getFrameId());
        assertEquals(50_000, decoded.getTileIndex());
        assertEquals(200, decoded.getChunkIndex());
        assertEquals(255, decoded.getTotalChunks());
        assertEquals(65_535, decoded.getTileX());
        assertEquals(40_000, decoded.getTileY());
        assertEquals(0x8001, decoded.getFlags());
        assertTrue(decoded.isKeyframe());
        assertArrayEquals(payload, decoded.getData());
    }

    @Test
    void encodeAllowsExactMaxPacketSize1200Bytes() {
        byte[] maxPayload = new byte[UdpTilePacket.MAX_PAYLOAD_SIZE];
        for (int i = 0; i < maxPayload.length; i++) {
            maxPayload[i] = (byte) (i & 0xFF);
        }
        UdpTilePacket packet = new UdpTilePacket(1, 2, 0, 0, 1, 0, 0, 0, maxPayload);

        byte[] encoded = UdpCodec.encode(packet);
        assertEquals(UdpTilePacket.MAX_PACKET_SIZE, encoded.length);

        UdpTilePacket decoded = UdpCodec.decode(encoded, encoded.length);
        assertArrayEquals(maxPayload, decoded.getData());
    }

    @Test
    void encodeAndDecodeRejectPacketsExceedingMtuLimit() {
        byte[] oversizedPayload = new byte[UdpTilePacket.MAX_PAYLOAD_SIZE + 1];
        UdpTilePacket oversizedPacket = new UdpTilePacket(
                1, 1, 0, 0, 1, 0, 0, 0, oversizedPayload);

        assertThrows(IllegalArgumentException.class, () -> UdpCodec.encode(oversizedPacket));

        byte[] oversizedBuffer = new byte[UdpTilePacket.MAX_PACKET_SIZE + 1];
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.decode(oversizedBuffer, oversizedBuffer.length));

        byte[] undersizedBuffer = new byte[UdpTilePacket.HEADER_SIZE - 1];
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.decode(undersizedBuffer, undersizedBuffer.length));
    }

    @Test
    void encodeRejectsOutOfRangeUnsignedFields() {
        byte[] data = new byte[]{1, 2};
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.encode(new UdpTilePacket(1, 1, 65_536, 0, 1, 0, 0, 0, data)));
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.encode(new UdpTilePacket(1, 1, 0, 256, 1, 0, 0, 0, data)));
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.encode(new UdpTilePacket(1, 1, 0, 0, 0, 0, 0, 0, data)));
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.encode(new UdpTilePacket(1, 1, 0, 0, 1, -1, 0, 0, data)));
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.encode(new UdpTilePacket(1, 1, 0, 0, 1, 0, 65_536, 0, data)));
        assertThrows(IllegalArgumentException.class,
                () -> UdpCodec.encode(new UdpTilePacket(1, 1, 0, 0, 1, 0, 0, -1, data)));
    }
}
