package com.baconbao.common.protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Objects;

/**
 * Binary frame encoder/decoder for {@link TcpPacket}.
 * Wire layout: [short MAGIC][byte VERSION][byte TYPE][int LENGTH][byte[LENGTH] PAYLOAD].
 */
public final class TcpCodec {

    private TcpCodec() {
    }

    /**
     * Encodes and writes a {@link TcpPacket} to the output stream, then flushes it.
     *
     * @throws IOException if an I/O error occurs or the payload exceeds {@link TcpPacket#MAX_PAYLOAD_SIZE}
     */
    public static void write(DataOutputStream out, TcpPacket packet) throws IOException {
        Objects.requireNonNull(out, "DataOutputStream must not be null");
        Objects.requireNonNull(packet, "TcpPacket must not be null");

        byte[] payload = packet.getPayload();
        if (payload.length > TcpPacket.MAX_PAYLOAD_SIZE) {
            throw new IOException("Payload size exceeds MAX_PAYLOAD_SIZE: "
                    + payload.length + " > " + TcpPacket.MAX_PAYLOAD_SIZE);
        }

        out.writeShort(TcpPacket.MAGIC);
        out.writeByte(TcpPacket.VERSION);
        out.writeByte(packet.getType().getCode());
        out.writeInt(payload.length);
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    /**
     * Reads and validates a single {@link TcpPacket} from the input stream.
     *
     * @throws IOException if magic, version, packet type, or length is invalid, or on EOF/I/O error
     */
    public static TcpPacket read(DataInputStream in) throws IOException {
        Objects.requireNonNull(in, "DataInputStream must not be null");

        short magic = in.readShort();
        if (magic != TcpPacket.MAGIC) {
            throw new IOException(String.format(
                    "Invalid TCP magic: expected 0x%04X, got 0x%04X",
                    TcpPacket.MAGIC & 0xFFFF, magic & 0xFFFF));
        }

        byte version = in.readByte();
        if (version != TcpPacket.VERSION) {
            throw new IOException(String.format(
                    "Unsupported protocol version: expected %d, got %d",
                    TcpPacket.VERSION & 0xFF, version & 0xFF));
        }

        byte typeCode = in.readByte();
        PacketType type;
        try {
            type = PacketType.fromCode(typeCode);
        } catch (IllegalArgumentException ex) {
            throw new IOException(ex.getMessage(), ex);
        }

        int length = in.readInt();
        if (length < 0 || length > TcpPacket.MAX_PAYLOAD_SIZE) {
            throw new IOException("Invalid payload length: " + length
                    + " (allowed: 0.." + TcpPacket.MAX_PAYLOAD_SIZE + ")");
        }

        byte[] payload = new byte[length];
        if (length > 0) {
            in.readFully(payload);
        }

        return new TcpPacket(type, payload);
    }
}
