package com.baconbao.relay.transport;

import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.SignalingPayloadCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.relay.session.SessionRouter;
import com.baconbao.relay.session.SessionRouter.RelaySession;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-speed UDP relay forwarder.
 * Handles 12-byte {@link UdpPunchPacket} registration to trigger {@code P2P_CANDIDATE} exchange,
 * and forwards {@code UdpTilePacket} datagrams zero-decode using only the first 4 bytes ({@code sessionId}).
 */
public class UdpRelayForwarder {

    public static final int UDP_BUFFER_SIZE = 4 * 1024 * 1024;
    private static final int PACKET_BUFFER_SIZE = 2048;

    private final SessionRouter sessionRouter;
    private final DatagramSocket socket;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread forwarderThread;

    public UdpRelayForwarder(int udpPort, SessionRouter sessionRouter) throws SocketException {
        this.sessionRouter = Objects.requireNonNull(sessionRouter, "sessionRouter must not be null");
        this.socket = new DatagramSocket(udpPort);
        this.socket.setSendBufferSize(UDP_BUFFER_SIZE);
        this.socket.setReceiveBufferSize(UDP_BUFFER_SIZE);
    }

    public int getLocalPort() {
        return socket.getLocalPort();
    }

    public synchronized void start() {
        if (running.get() || socket.isClosed()) {
            return;
        }
        running.set(true);
        forwarderThread = new Thread(this::forwardLoop, "BaconBao-Relay-UDP");
        forwarderThread.setDaemon(true);
        forwarderThread.start();
    }

    public synchronized void stop() {
        running.set(false);
        socket.close();
        if (forwarderThread != null && forwarderThread != Thread.currentThread()) {
            forwarderThread.interrupt();
            try {
                forwarderThread.join(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            forwarderThread = null;
        }
    }

    private void forwardLoop() {
        byte[] buffer = new byte[PACKET_BUFFER_SIZE];
        DatagramPacket incoming = new DatagramPacket(buffer, buffer.length);

        while (running.get() && !socket.isClosed()) {
            try {
                incoming.setLength(buffer.length);
                socket.receive(incoming);
                int length = incoming.getLength();

                if (UdpPunchPacket.isPunchPacket(buffer, length)) {
                    handlePunchPacket(buffer, length, incoming.getSocketAddress());
                } else if (length >= 4) {
                    forwardRawTilePacket(buffer, length, incoming.getSocketAddress());
                }
            } catch (IllegalArgumentException ignored) {
                // Drop malformed punch packet
            } catch (IOException ex) {
                if (!running.get() || socket.isClosed()) {
                    break;
                }
            }
        }
    }

    private void handlePunchPacket(byte[] buffer, int length, SocketAddress senderAddress) {
        UdpPunchPacket punch = UdpPunchPacket.decode(buffer, length);
        if (punch.subType() != UdpPunchPacket.SUBTYPE_REGISTER_UDP) {
            return;
        }
        if (!(senderAddress instanceof InetSocketAddress inetSender)) {
            return;
        }

        RelaySession session = sessionRouter.getSession(punch.sessionId());
        if (session == null) {
            return;
        }

        if (session.updateUdpAddress(punch.role(), inetSender)) {
            exchangeP2pCandidates(session);
        }
    }

    private void exchangeP2pCandidates(RelaySession session) {
        InetSocketAddress hostAddr = session.getHostUdpAddr();
        InetSocketAddress clientAddr = session.getClientUdpAddr();
        if (hostAddr == null || clientAddr == null) {
            return;
        }

        int sessionId = session.getSessionId();
        TcpPacket toHost = new TcpPacket(
                PacketType.P2P_CANDIDATE,
                SignalingPayloadCodec.encodeP2pCandidate(
                        sessionId, clientAddr.getAddress().getHostAddress(), clientAddr.getPort()));
        TcpPacket toClient = new TcpPacket(
                PacketType.P2P_CANDIDATE,
                SignalingPayloadCodec.encodeP2pCandidate(
                        sessionId, hostAddr.getAddress().getHostAddress(), hostAddr.getPort()));

        try {
            session.getHostHandler().sendPacket(toHost);
        } catch (IOException ignored) {
        }
        try {
            session.getClientHandler().sendPacket(toClient);
        } catch (IOException ignored) {
        }
    }

    private void forwardRawTilePacket(byte[] buffer, int length, SocketAddress sender) throws IOException {
        int sessionId = ((buffer[0] & 0xFF) << 24)
                | ((buffer[1] & 0xFF) << 16)
                | ((buffer[2] & 0xFF) << 8)
                | (buffer[3] & 0xFF);

        RelaySession session = sessionRouter.getSession(sessionId);
        if (session == null) {
            return;
        }

        InetSocketAddress clientAddr = session.getClientUdpAddr();
        InetSocketAddress hostAddr = session.getHostUdpAddr();
        InetSocketAddress target = sender.equals(clientAddr) ? hostAddr : clientAddr;
        if (target == null) {
            return;
        }

        DatagramPacket forward = new DatagramPacket(buffer, length, target);
        socket.send(forward);
    }
}
