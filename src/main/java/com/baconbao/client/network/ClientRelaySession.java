package com.baconbao.client.network;

import com.baconbao.client.stream.UdpStreamReceiver;
import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.SignalingPayloadCodec;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionDecision;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpPunchPacket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Establishes a remote control session through the Public Relay Server using Host ID + PIN,
 * runs UDP hole punching (1.5s timeout -> Relay fallback), and tracks active transport mode ({@code P2P} vs {@code RELAY}).
 */
public class ClientRelaySession implements AutoCloseable {

    public static final int CONNECT_TIMEOUT_MS = 5_000;
    public static final long PUNCH_FALLBACK_TIMEOUT_MS = 1_500L;

    private final AtomicBoolean p2pEstablished = new AtomicBoolean(false);

    private volatile String connectionMode = NetworkStats.MODE_RELAY;
    private volatile PermissionLevel grantedPermission = PermissionLevel.FULL_CONTROL;
    private volatile int sessionId;
    private volatile UdpStreamReceiver udpReceiver;
    private ScheduledExecutorService punchScheduler;
    private ScheduledFuture<?> fallbackFuture;
    private Consumer<String> modeListener;

    public String getConnectionMode() {
        return connectionMode;
    }

    public PermissionLevel getGrantedPermission() {
        return grantedPermission;
    }

    public int getSessionId() {
        return sessionId;
    }

    public void setModeListener(Consumer<String> modeListener) {
        this.modeListener = modeListener;
    }

    public int connectAndHandshake(
            String relayHost,
            int relayTcpPort,
            int relayUdpPort,
            String targetHostId,
            String pin,
            String clientName,
            TcpControlClient controlClient,
            UdpStreamReceiver receiver) throws IOException {
        return connectAndHandshake(
                relayHost,
                relayTcpPort,
                relayUdpPort,
                targetHostId,
                pin,
                clientName,
                PermissionLevel.FULL_CONTROL,
                controlClient,
                receiver);
    }

    /**
     * Connects to the Relay, authenticates {@code targetHostId} + {@code pin}, attaches the socket
     * to {@code controlClient}, and initiates UDP registration & P2P hole punching on {@code receiver}.
     */
    public int connectAndHandshake(
            String relayHost,
            int relayTcpPort,
            int relayUdpPort,
            String targetHostId,
            String pin,
            String clientName,
            PermissionLevel requestedPermission,
            TcpControlClient controlClient,
            UdpStreamReceiver receiver) throws IOException {
        Objects.requireNonNull(controlClient, "controlClient must not be null");
        Objects.requireNonNull(receiver, "receiver must not be null");
        if (relayHost == null || relayHost.isBlank()) {
            throw new IllegalArgumentException("Relay host must not be blank");
        }
        String normalizedId = targetHostId == null ? "" : targetHostId.replaceAll("\\s+", "");
        if (normalizedId.isEmpty()) {
            throw new IllegalArgumentException("Target Host ID must not be empty");
        }

        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(relayHost.trim(), relayTcpPort), CONNECT_TIMEOUT_MS);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);

            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

            TcpCodec.write(out, new TcpPacket(
                    PacketType.SESSION_REQ,
                    SignalingPayloadCodec.encodeSessionRequest(
                            normalizedId,
                            pin == null ? "" : pin.trim(),
                            clientName == null ? "BaconBao-Client" : clientName,
                            SignalingPayloadCodec.toPermissionByte(
                                    requestedPermission == null
                                            ? PermissionLevel.FULL_CONTROL
                                            : requestedPermission))));

            TcpPacket reply = TcpCodec.read(in);
            if (reply.getType() != PacketType.SESSION_DECISION) {
                throw new IOException("Unexpected signaling response: " + reply.getType());
            }

            SessionDecision decision = SignalingPayloadCodec.decodeSessionDecision(reply.getPayload());
            if (!decision.accepted()) {
                throw new IOException(decision.reason().isBlank() ? "Session rejected" : decision.reason());
            }

            this.sessionId = decision.sessionId();
            this.grantedPermission = SignalingPayloadCodec.toPermissionLevel(decision.grantedPermission());
            this.udpReceiver = receiver;
            this.p2pEstablished.set(false);
            this.connectionMode = NetworkStats.MODE_RELAY;

            controlClient.enableEncryption(pin == null ? "" : pin.trim(), decision.sessionId());

            receiver.setPunchPacketListener(this::onPunchPacketReceived);
            receiver.start();

            InetSocketAddress relayUdpAddr = new InetSocketAddress(relayHost.trim(), relayUdpPort);
            startRegistrationAndFallbackTimer(decision.sessionId(), relayUdpAddr);

            controlClient.attachExistingSession(
                    sock,
                    in,
                    out,
                    "Relay#" + normalizedId,
                    relayTcpPort);
            controlClient.sendStartStream(decision.sessionId(), receiver.getLocalPort());
            return decision.sessionId();
        } catch (IOException ex) {
            closeQuietly(sock);
            throw ex;
        }
    }

    /**
     * Triggered when Relay delivers peer's public UDP candidate; sends 8 {@code PUNCH_PROBE} packets.
     */
    public void onP2pCandidate(int candidateSessionId, String peerIp, int peerPort) {
        if (candidateSessionId != this.sessionId || p2pEstablished.get()) {
            return;
        }
        ScheduledExecutorService scheduler = this.punchScheduler;
        if (scheduler == null || scheduler.isShutdown()) {
            return;
        }

        InetSocketAddress peerAddr = new InetSocketAddress(peerIp, peerPort);
        byte[] probeBytes = new UdpPunchPacket(
                candidateSessionId,
                UdpPunchPacket.ROLE_CLIENT,
                UdpPunchPacket.SUBTYPE_PUNCH_PROBE).encode();

        for (int i = 0; i < 8; i++) {
            scheduler.schedule(() -> {
                if (!p2pEstablished.get() && this.sessionId == candidateSessionId) {
                    sendPunchQuietly(probeBytes, peerAddr);
                }
            }, i * 150L, TimeUnit.MILLISECONDS);
        }
    }

    private void startRegistrationAndFallbackTimer(int activeSessionId, InetSocketAddress relayUdpAddr) {
        stopScheduler();
        punchScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BaconBao-Client-Punch");
            t.setDaemon(true);
            return t;
        });

        byte[] regBytes = new UdpPunchPacket(
                activeSessionId,
                UdpPunchPacket.ROLE_CLIENT,
                UdpPunchPacket.SUBTYPE_REGISTER_UDP).encode();

        for (int i = 0; i < 3; i++) {
            punchScheduler.schedule(
                    () -> sendPunchQuietly(regBytes, relayUdpAddr),
                    i * 100L,
                    TimeUnit.MILLISECONDS);
        }

        fallbackFuture = punchScheduler.schedule(() -> {
            if (!p2pEstablished.get() && this.sessionId == activeSessionId) {
                updateMode(NetworkStats.MODE_RELAY);
            }
        }, PUNCH_FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void onPunchPacketReceived(UdpPunchPacket packet, InetSocketAddress sender) {
        if (packet.sessionId() != this.sessionId) {
            return;
        }
        if (packet.subType() == UdpPunchPacket.SUBTYPE_PUNCH_PROBE) {
            byte[] ack = new UdpPunchPacket(
                    this.sessionId,
                    UdpPunchPacket.ROLE_CLIENT,
                    UdpPunchPacket.SUBTYPE_PUNCH_ACK).encode();
            sendPunchQuietly(ack, sender);
        } else if (packet.subType() == UdpPunchPacket.SUBTYPE_PUNCH_ACK) {
            if (p2pEstablished.compareAndSet(false, true)) {
                if (fallbackFuture != null) {
                    fallbackFuture.cancel(false);
                }
                updateMode(NetworkStats.MODE_P2P);
            }
        }
    }

    private void updateMode(String newMode) {
        this.connectionMode = newMode;
        if (modeListener != null) {
            modeListener.accept(newMode);
        }
    }

    private void sendPunchQuietly(byte[] bytes, InetSocketAddress target) {
        UdpStreamReceiver receiver = this.udpReceiver;
        if (receiver != null) {
            try {
                receiver.sendRaw(bytes, target);
            } catch (IOException ignored) {
            }
        }
    }

    private void stopScheduler() {
        if (fallbackFuture != null) {
            fallbackFuture.cancel(false);
            fallbackFuture = null;
        }
        if (punchScheduler != null) {
            punchScheduler.shutdownNow();
            punchScheduler = null;
        }
    }

    @Override
    public void close() {
        this.sessionId = 0;
        this.p2pEstablished.set(false);
        this.udpReceiver = null;
        stopScheduler();
    }

    private static void closeQuietly(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
            }
        }
    }
}
