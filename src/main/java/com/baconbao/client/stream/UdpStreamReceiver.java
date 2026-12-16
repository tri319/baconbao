package com.baconbao.client.stream;

import com.baconbao.common.protocol.UdpCodec;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.common.protocol.UdpTilePacket;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Background UDP receiver bound to an ephemeral port with a 2MB receive buffer.
 * Decodes incoming datagrams via {@link UdpCodec} and feeds them to {@link TileAssembler}.
 */
public class UdpStreamReceiver implements AutoCloseable {

    public static final int RECEIVE_BUFFER_SIZE = 2 * 1024 * 1024;
    public static final int SOCKET_TIMEOUT_MS = 200;
    public static final int PACKET_BUFFER_SIZE = 2048;

    private final TileAssembler tileAssembler;
    private final DatagramSocket socket;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile BiConsumer<UdpPunchPacket, InetSocketAddress> punchPacketListener;
    private Thread receiverThread;

    public UdpStreamReceiver(TileAssembler tileAssembler) throws SocketException {
        this.tileAssembler = Objects.requireNonNull(tileAssembler, "tileAssembler must not be null");
        this.socket = new DatagramSocket(0);
        this.socket.setReceiveBufferSize(RECEIVE_BUFFER_SIZE);
        this.socket.setSoTimeout(SOCKET_TIMEOUT_MS);
    }

    public int getLocalPort() {
        return socket.getLocalPort();
    }

    public void setPunchPacketListener(BiConsumer<UdpPunchPacket, InetSocketAddress> punchPacketListener) {
        this.punchPacketListener = punchPacketListener;
    }

    /**
     * Sends a raw UDP datagram (e.g., {@link UdpPunchPacket}) from this receiver's bound socket.
     */
    public void sendRaw(byte[] data, InetSocketAddress destination) throws IOException {
        if (!socket.isClosed() && destination != null && data != null) {
            socket.send(new DatagramPacket(data, data.length, destination));
        }
    }

    public synchronized void start() {
        if (running.get() || socket.isClosed()) {
            return;
        }
        running.set(true);
        receiverThread = new Thread(this::receiveLoop, "BaconBao-UDP-Receiver");
        receiverThread.setDaemon(true);
        receiverThread.start();
    }

    private void receiveLoop() {
        byte[] buffer = new byte[PACKET_BUFFER_SIZE];
        DatagramPacket datagram = new DatagramPacket(buffer, buffer.length);

        while (running.get() && !socket.isClosed()) {
            try {
                datagram.setLength(buffer.length);
                socket.receive(datagram);
                int len = datagram.getLength();
                if (UdpPunchPacket.isPunchPacket(datagram.getData(), len)) {
                    BiConsumer<UdpPunchPacket, InetSocketAddress> listener = this.punchPacketListener;
                    if (listener != null && datagram.getSocketAddress() instanceof InetSocketAddress sender) {
                        listener.accept(UdpPunchPacket.decode(datagram.getData(), len), sender);
                    }
                    continue;
                }
                UdpTilePacket packet = UdpCodec.decode(datagram.getData(), len);
                tileAssembler.accept(packet, len);
            } catch (SocketTimeoutException ex) {
                tileAssembler.cleanupExpired();
            } catch (IllegalArgumentException ignored) {
                // Drop malformed UDP datagram safely
            } catch (IOException ex) {
                if (!running.get() || socket.isClosed()) {
                    break;
                }
            }
        }
    }

    @Override
    public synchronized void close() {
        running.set(false);
        socket.close();
        if (receiverThread != null && receiverThread != Thread.currentThread()) {
            receiverThread.interrupt();
            try {
                receiverThread.join(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            receiverThread = null;
        }
    }
}
