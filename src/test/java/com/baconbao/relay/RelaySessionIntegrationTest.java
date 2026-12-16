package com.baconbao.relay;

import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.SignalingPayloadCodec;
import com.baconbao.common.protocol.SignalingPayloadCodec.P2pCandidate;
import com.baconbao.common.protocol.SignalingPayloadCodec.RegisterAck;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionDecision;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionRequest;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpCodec;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.common.protocol.UdpTilePacket;
import com.baconbao.common.security.PinGenerator;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelaySessionIntegrationTest {

    private RelayServerMain relayServer;

    @BeforeEach
    void setUp() throws IOException {
        relayServer = new RelayServerMain(0, 0);
        relayServer.start();
    }

    @AfterEach
    void tearDown() {
        if (relayServer != null) {
            relayServer.stop();
        }
    }

    @Test
    void fullRelayLifecycleRegistrationAuthTcpPingPongAndUdpForwarding() throws Exception {
        int tcpPort = relayServer.getTcpPort();
        int udpPort = relayServer.getUdpPort();
        String hostId = PinGenerator.generateHostId();
        String correctPin = PinGenerator.generatePin();
        String wrongPin = correctPin.equals("000000") ? "111111" : "000000";

        CountDownLatch hostRegistered = new CountDownLatch(1);
        AtomicReference<Throwable> hostError = new AtomicReference<>();

        try (Socket hostSock = new Socket("127.0.0.1", tcpPort);
             DatagramSocket hostUdp = new DatagramSocket(0);
             DatagramSocket clientUdp = new DatagramSocket(0)) {

            hostSock.setTcpNoDelay(true);
            hostSock.setSoTimeout(5_000);
            hostUdp.setSoTimeout(5_000);
            clientUdp.setSoTimeout(5_000);

            DataInputStream hostIn = new DataInputStream(new BufferedInputStream(hostSock.getInputStream()));
            DataOutputStream hostOut = new DataOutputStream(new BufferedOutputStream(hostSock.getOutputStream()));

            // 1. Register Host ID
            TcpCodec.write(hostOut, new TcpPacket(
                    PacketType.REGISTER_HOST,
                    SignalingPayloadCodec.encodeRegisterHost(hostId, "TestHost")));

            RegisterAck ack = SignalingPayloadCodec.decodeRegisterAck(TcpCodec.read(hostIn).getPayload());
            assertTrue(ack.success());
            assertEquals(hostId, ack.hostId());
            hostRegistered.countDown();

            // Background Host responder loop for signaling + PING/PONG
            Thread hostLoop = new Thread(() -> {
                try {
                    while (!hostSock.isClosed()) {
                        TcpPacket pkt = TcpCodec.read(hostIn);
                        switch (pkt.getType()) {
                            case SESSION_REQ -> {
                                SessionRequest req = SignalingPayloadCodec.decodeSessionRequest(pkt.getPayload());
                                boolean ok = correctPin.equals(req.pin());
                                TcpCodec.write(hostOut, new TcpPacket(
                                        PacketType.SESSION_DECISION,
                                        SignalingPayloadCodec.encodeSessionDecision(
                                                ok,
                                                0,
                                                SignalingPayloadCodec.toPermissionByte(PermissionLevel.FULL_CONTROL),
                                                ok ? "Accepted" : "Invalid PIN")));
                            }
                            case PING -> TcpCodec.write(hostOut, new TcpPacket(PacketType.PONG, pkt.getPayload()));
                            case EXIT -> {
                                return;
                            }
                            default -> {
                                // Ignore SESSION_DECISION echo or P2P_CANDIDATE in this handler
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (!hostSock.isClosed()) {
                        hostError.compareAndSet(null, t);
                    }
                }
            }, "Test-Host-Loop");
            hostLoop.setDaemon(true);
            hostLoop.start();

            assertTrue(hostRegistered.await(2, TimeUnit.SECONDS));

            // 2. Client with WRONG PIN is rejected
            try (Socket badClient = new Socket("127.0.0.1", tcpPort)) {
                badClient.setSoTimeout(5_000);
                DataInputStream badIn = new DataInputStream(new BufferedInputStream(badClient.getInputStream()));
                DataOutputStream badOut = new DataOutputStream(new BufferedOutputStream(badClient.getOutputStream()));

                TcpCodec.write(badOut, new TcpPacket(
                        PacketType.SESSION_REQ,
                        SignalingPayloadCodec.encodeSessionRequest(
                                hostId, wrongPin, "BadClient",
                                SignalingPayloadCodec.PERMISSION_FULL_CONTROL)));

                SessionDecision rejected = SignalingPayloadCodec.decodeSessionDecision(
                        TcpCodec.read(badIn).getPayload());
                assertFalse(rejected.accepted());
                assertEquals("Invalid PIN", rejected.reason());
            }

            // 3. Client with CORRECT PIN establishes session
            try (Socket clientSock = new Socket("127.0.0.1", tcpPort)) {
                clientSock.setTcpNoDelay(true);
                clientSock.setSoTimeout(5_000);

                DataInputStream clientIn = new DataInputStream(new BufferedInputStream(clientSock.getInputStream()));
                DataOutputStream clientOut = new DataOutputStream(new BufferedOutputStream(clientSock.getOutputStream()));

                TcpCodec.write(clientOut, new TcpPacket(
                        PacketType.SESSION_REQ,
                        SignalingPayloadCodec.encodeSessionRequest(
                                hostId, correctPin, "GoodClient",
                                SignalingPayloadCodec.PERMISSION_FULL_CONTROL)));

                SessionDecision accepted = SignalingPayloadCodec.decodeSessionDecision(
                        TcpCodec.read(clientIn).getPayload());
                assertTrue(accepted.accepted());
                int sessionId = accepted.sessionId();
                assertTrue(sessionId > 0);

                // 4. Verify bidirectional TCP PING -> PONG relays cleanly through TcpRelayHandler
                long pingTs = 123_456_789L;
                TcpCodec.write(clientOut, new TcpPacket(
                        PacketType.PING,
                        ControlPayloadCodec.encodeTimestamp(pingTs)));

                TcpPacket pong = TcpCodec.read(clientIn);
                assertEquals(PacketType.PONG, pong.getType());
                assertEquals(pingTs, ControlPayloadCodec.decodeTimestamp(pong.getPayload()));

                // 5. Verify UDP REGISTER_UDP triggers P2P_CANDIDATE and UdpTilePacket zero-decode forwarding
                InetSocketAddress relayUdpAddr = new InetSocketAddress("127.0.0.1", udpPort);
                byte[] hostReg = new UdpPunchPacket(
                        sessionId, UdpPunchPacket.ROLE_HOST, UdpPunchPacket.SUBTYPE_REGISTER_UDP).encode();
                byte[] clientReg = new UdpPunchPacket(
                        sessionId, UdpPunchPacket.ROLE_CLIENT, UdpPunchPacket.SUBTYPE_REGISTER_UDP).encode();

                hostUdp.send(new DatagramPacket(hostReg, hostReg.length, relayUdpAddr));
                clientUdp.send(new DatagramPacket(clientReg, clientReg.length, relayUdpAddr));

                TcpPacket candidatePkt = TcpCodec.read(clientIn);
                assertEquals(PacketType.P2P_CANDIDATE, candidatePkt.getType());
                P2pCandidate candidate = SignalingPayloadCodec.decodeP2pCandidate(candidatePkt.getPayload());
                assertEquals(sessionId, candidate.sessionId());
                assertEquals(hostUdp.getLocalPort(), candidate.peerPublicUdpPort());

                // Host sends UdpTilePacket -> Relay UDP forwarder -> Client receives exact tile packet
                byte[] tileBytes = "tile-jpeg-bytes".getBytes(StandardCharsets.UTF_8);
                byte[] wireTile = UdpCodec.encode(new UdpTilePacket(
                        sessionId, 99, 4, 0, 1, 128, 256, UdpTilePacket.FLAG_KEYFRAME, tileBytes));
                hostUdp.send(new DatagramPacket(wireTile, wireTile.length, relayUdpAddr));

                byte[] recvBuf = new byte[2048];
                DatagramPacket recvDp = new DatagramPacket(recvBuf, recvBuf.length);
                clientUdp.receive(recvDp);

                UdpTilePacket decoded = UdpCodec.decode(recvDp.getData(), recvDp.getLength());
                assertEquals(sessionId, decoded.getSessionId());
                assertEquals(99, decoded.getFrameId());
                assertEquals(4, decoded.getTileIndex());
                assertEquals(128, decoded.getTileX());
                assertEquals(256, decoded.getTileY());
                assertTrue(decoded.isKeyframe());
                assertArrayEquals(tileBytes, decoded.getData());

                // Clean exit
                TcpCodec.write(clientOut, new TcpPacket(PacketType.EXIT));
                hostLoop.join(2_000);
            }
        }

        if (hostError.get() != null) {
            throw new AssertionError("Host loop failed", hostError.get());
        }
        assertNotNull(relayServer.getHostRegistry());
    }
}
