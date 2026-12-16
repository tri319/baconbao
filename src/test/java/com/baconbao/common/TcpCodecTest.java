package com.baconbao.common;

import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpCodecTest {

    @Test
    void roundTripMultiplePacketTypes() throws IOException {
        byte[] samplePayload = "host-123456789".getBytes(StandardCharsets.UTF_8);
        TcpPacket[] packets = {
            new TcpPacket(PacketType.REGISTER_HOST, samplePayload),
            new TcpPacket(PacketType.MOUSE_MOVE, new byte[]{1, 2, 3, 4}),
            new TcpPacket(PacketType.CLIPBOARD_SYNC, "Hello BaconBao!".getBytes(StandardCharsets.UTF_8)),
            new TcpPacket(PacketType.FILE_CHUNK, new byte[]{0x7F, (byte) 0x80, (byte) 0xFF}),
            new TcpPacket(PacketType.EXIT, new byte[]{(byte) 0x01})
        };

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        for (TcpPacket packet : packets) {
            TcpCodec.write(out, packet);
        }

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        for (TcpPacket expected : packets) {
            TcpPacket actual = TcpCodec.read(in);
            assertEquals(expected.getType(), actual.getType());
            assertArrayEquals(expected.getPayload(), actual.getPayload());
        }
    }

    @Test
    void roundTripEmptyAndNullPayload() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);

        TcpCodec.write(out, new TcpPacket(PacketType.PING, new byte[0]));
        TcpCodec.write(out, new TcpPacket(PacketType.PONG, null));

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        TcpPacket ping = TcpCodec.read(in);
        TcpPacket pong = TcpCodec.read(in);

        assertEquals(PacketType.PING, ping.getType());
        assertEquals(0, ping.getPayload().length);
        assertEquals(PacketType.PONG, pong.getType());
        assertEquals(0, pong.getPayload().length);
    }

    @Test
    void readThrowsOnInvalidMagic() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeShort((short) 0x1234);
        out.writeByte(TcpPacket.VERSION);
        out.writeByte(PacketType.PING.getCode());
        out.writeInt(0);

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        IOException ex = assertThrows(IOException.class, () -> TcpCodec.read(in));
        assertTrue(ex.getMessage().toLowerCase().contains("magic"));
    }

    @Test
    void readThrowsOnInvalidVersion() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeShort(TcpPacket.MAGIC);
        out.writeByte((byte) 0x02);
        out.writeByte(PacketType.PING.getCode());
        out.writeInt(0);

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        IOException ex = assertThrows(IOException.class, () -> TcpCodec.read(in));
        assertTrue(ex.getMessage().toLowerCase().contains("version"));
    }

    @Test
    void readThrowsOnInvalidPacketType() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeShort(TcpPacket.MAGIC);
        out.writeByte(TcpPacket.VERSION);
        out.writeByte((byte) 0x7E);
        out.writeInt(0);

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        assertThrows(IOException.class, () -> TcpCodec.read(in));
    }

    @Test
    void readAndWriteRejectPayloadExceedingMaxSize() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeShort(TcpPacket.MAGIC);
        out.writeByte(TcpPacket.VERSION);
        out.writeByte(PacketType.FILE_CHUNK.getCode());
        out.writeInt(TcpPacket.MAX_PAYLOAD_SIZE + 1);

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        IOException readEx = assertThrows(IOException.class, () -> TcpCodec.read(in));
        assertTrue(readEx.getMessage().toLowerCase().contains("length"));

        TcpPacket oversized = new TcpPacket(
                PacketType.FILE_CHUNK,
                new byte[TcpPacket.MAX_PAYLOAD_SIZE + 1]);
        assertThrows(IOException.class,
                () -> TcpCodec.write(new DataOutputStream(new ByteArrayOutputStream()), oversized));
    }

    @Test
    void readThrowsOnNegativePayloadLength() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeShort(TcpPacket.MAGIC);
        out.writeByte(TcpPacket.VERSION);
        out.writeByte(PacketType.PING.getCode());
        out.writeInt(-1);

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        assertThrows(IOException.class, () -> TcpCodec.read(in));
    }
}
