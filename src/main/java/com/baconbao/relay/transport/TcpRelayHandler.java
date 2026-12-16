package com.baconbao.relay.transport;

import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.LabPayloadCodec;
import com.baconbao.common.protocol.LabPayloadCodec.HostThumbnail;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.SignalingPayloadCodec;
import com.baconbao.common.protocol.SignalingPayloadCodec.RegisterHost;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionDecision;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionRequest;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.util.AuditLogger;
import com.baconbao.relay.session.HostRegistry;
import com.baconbao.relay.session.HostRegistry.HostEntry;
import com.baconbao.relay.session.SessionRouter;
import com.baconbao.relay.session.SessionRouter.RelaySession;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Handles a single TCP connection to the Relay server:
 * first processes signaling ({@code REGISTER_HOST}, {@code SESSION_REQ}, {@code SESSION_DECISION}),
 * then switches seamlessly into bidirectional TCP packet relaying for the active session.
 */
public class TcpRelayHandler implements Runnable {

    private final Socket socket;
    private final HostRegistry hostRegistry;
    private final SessionRouter sessionRouter;
    private final Object writeLock = new Object();
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final ConcurrentLinkedQueue<TcpRelayHandler> pendingClients = new ConcurrentLinkedQueue<>();

    private DataOutputStream out;
    private volatile String registeredHostId;
    private volatile RelaySession activeSession;
    private volatile TcpRelayHandler peerHandler;
    private volatile long sessionStartedAtMs;

    public TcpRelayHandler(Socket socket, HostRegistry hostRegistry, SessionRouter sessionRouter) {
        this.socket = Objects.requireNonNull(socket, "socket must not be null");
        this.hostRegistry = Objects.requireNonNull(hostRegistry, "hostRegistry must not be null");
        this.sessionRouter = Objects.requireNonNull(sessionRouter, "sessionRouter must not be null");
    }

    public boolean isOpen() {
        return open.get() && !socket.isClosed();
    }

    public TcpRelayHandler getPeerHandler() {
        return peerHandler;
    }

    public void sendPacket(TcpPacket packet) throws IOException {
        synchronized (writeLock) {
            if (!isOpen() || out == null) {
                throw new IOException("Relay TCP connection is closed");
            }
            TcpCodec.write(out, packet);
        }
    }

    public void closeQuietly() {
        open.set(false);
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void run() {
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);

            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            synchronized (writeLock) {
                this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            }

            while (isOpen()) {
                TcpPacket packet = TcpCodec.read(in);
                if (packet.getType() == PacketType.HOST_THUMBNAIL) {
                    handleHostThumbnail(packet.getPayload());
                    continue;
                }
                TcpRelayHandler peer = this.peerHandler;

                if (peer != null) {
                    if (!handleRelayedPacket(packet, peer)) {
                        break;
                    }
                } else {
                    if (!handleSignalingPacket(packet)) {
                        break;
                    }
                }
            }
        } catch (EOFException ignored) {
        } catch (IOException ignored) {
        } finally {
            cleanupConnection();
        }
    }

    private boolean handleRelayedPacket(TcpPacket packet, TcpRelayHandler peer) {
        if (packet.getType() == PacketType.EXIT) {
            try {
                peer.sendPacket(packet);
            } catch (IOException ignored) {
            }
            unbindSessionPair();
            // Clients disconnect after EXIT; Hosts stay registered to accept new sessions
            return registeredHostId != null;
        }

        if (packet.getType() == PacketType.PERMISSION_UPDATE && activeSession != null) {
            try {
                PermissionLevel level = LabPayloadCodec.decodePermissionUpdate(packet.getPayload());
                AuditLogger.shared().log(
                        String.valueOf(activeSession.getSessionId()),
                        "RELAY",
                        socket.getInetAddress().getHostAddress(),
                        "RELAY",
                        level.name(),
                        "PERMISSION_CHANGED",
                        "Hot permission updated to " + level);
            } catch (IOException ignored) {
            }
        }

        try {
            peer.sendPacket(packet);
        } catch (IOException ex) {
            unbindSessionPair();
            return registeredHostId != null;
        }
        return true;
    }

    private boolean handleSignalingPacket(TcpPacket packet) throws IOException {
        switch (packet.getType()) {
            case REGISTER_HOST -> handleRegisterHost(packet.getPayload());
            case SESSION_REQ -> handleSessionRequest(packet);
            case SESSION_DECISION -> handleSessionDecision(packet.getPayload());
            case LAB_LIST_REQ -> handleLabListRequest(packet.getPayload());
            case HOST_THUMBNAIL -> handleHostThumbnail(packet.getPayload());
            case EXIT -> {
                return false;
            }
            default -> {
                // Ignore unexpected packets outside an active session
            }
        }
        return true;
    }

    private void handleRegisterHost(byte[] payload) throws IOException {
        RegisterHost reg = SignalingPayloadCodec.decodeRegisterHost(payload);
        boolean success = hostRegistry.register(reg.hostId(), reg.hostName(), reg.labGroup(), this);
        if (success) {
            this.registeredHostId = reg.hostId();
        }
        String publicIp = socket.getInetAddress().getHostAddress();
        String msg = success ? "Registered" : "Host ID already active";
        sendPacket(new TcpPacket(
                PacketType.REGISTER_ACK,
                SignalingPayloadCodec.encodeRegisterAck(success, reg.hostId(), publicIp, msg)));
    }

    private void handleLabListRequest(byte[] payload) throws IOException {
        String labGroup = LabPayloadCodec.decodeLabListRequest(payload);
        byte[] response = LabPayloadCodec.encodeLabListResponse(hostRegistry.listSummaries(labGroup));
        sendPacket(new TcpPacket(PacketType.LAB_LIST_RES, response));
    }

    private void handleHostThumbnail(byte[] payload) throws IOException {
        HostThumbnail thumb = LabPayloadCodec.decodeHostThumbnail(payload);
        String targetId = (registeredHostId != null) ? registeredHostId : thumb.hostId();
        hostRegistry.updateThumbnail(targetId, thumb.screenW(), thumb.screenH(), thumb.jpegBytes());
    }

    private void handleSessionRequest(TcpPacket packet) throws IOException {
        SessionRequest req = SignalingPayloadCodec.decodeSessionRequest(packet.getPayload());
        HostEntry hostEntry = hostRegistry.find(req.targetHostId());

        if (hostEntry == null || !hostEntry.handler().isOpen()) {
            sendPacket(new TcpPacket(
                    PacketType.SESSION_DECISION,
                    SignalingPayloadCodec.encodeSessionDecision(
                            false, 0, req.requestedPermission(), "Host offline")));
            return;
        }

        TcpRelayHandler hostHandler = hostEntry.handler();
        if (hostHandler.getPeerHandler() != null) {
            sendPacket(new TcpPacket(
                    PacketType.SESSION_DECISION,
                    SignalingPayloadCodec.encodeSessionDecision(
                            false, 0, req.requestedPermission(), "Host is busy in another session")));
            return;
        }

        hostHandler.enqueuePendingClient(this);
        try {
            hostHandler.sendPacket(packet);
        } catch (IOException ex) {
            hostHandler.pendingClients.remove(this);
            sendPacket(new TcpPacket(
                    PacketType.SESSION_DECISION,
                    SignalingPayloadCodec.encodeSessionDecision(
                            false, 0, req.requestedPermission(), "Host unreachable")));
        }
    }

    private void handleSessionDecision(byte[] payload) throws IOException {
        SessionDecision decision = SignalingPayloadCodec.decodeSessionDecision(payload);
        TcpRelayHandler client = pendingClients.poll();
        if (client == null || !client.isOpen()) {
            return;
        }

        if (!decision.accepted()) {
            try {
                client.sendPacket(new TcpPacket(
                        PacketType.SESSION_DECISION,
                        SignalingPayloadCodec.encodeSessionDecision(
                                false, 0, decision.grantedPermission(), decision.reason())));
            } catch (IOException ignored) {
            }
            return;
        }

        RelaySession session = sessionRouter.createSession(this, client);
        TcpPacket acceptedPacket = new TcpPacket(
                PacketType.SESSION_DECISION,
                SignalingPayloadCodec.encodeSessionDecision(
                        true, session.getSessionId(), decision.grantedPermission(), decision.reason()));

        // Bind session BEFORE sending decision so immediate client/host traffic routes reliably
        this.bindSession(session, client);
        client.bindSession(session, this);

        try {
            client.sendPacket(acceptedPacket);
            this.sendPacket(acceptedPacket);
        } catch (IOException ex) {
            unbindSessionPair();
        }
    }

    private void enqueuePendingClient(TcpRelayHandler client) {
        pendingClients.add(client);
    }

    private void bindSession(RelaySession session, TcpRelayHandler peer) {
        this.activeSession = session;
        this.peerHandler = peer;
        this.sessionStartedAtMs = System.currentTimeMillis();
        if (registeredHostId != null) {
            hostRegistry.setBusy(registeredHostId, true);
            AuditLogger.shared().log(
                    String.valueOf(session.getSessionId()),
                    "RELAY",
                    registeredHostId,
                    "RELAY",
                    "SESSION",
                    "SESSION_START",
                    "Session started via Relay");
        }
    }

    private void unbindSessionPair() {
        RelaySession session = this.activeSession;
        TcpRelayHandler peer = this.peerHandler;
        long startedAt = this.sessionStartedAtMs;

        this.activeSession = null;
        this.peerHandler = null;
        this.sessionStartedAtMs = 0L;

        if (registeredHostId != null) {
            hostRegistry.setBusy(registeredHostId, false);
        }
        if (peer != null) {
            peer.activeSession = null;
            peer.peerHandler = null;
            peer.sessionStartedAtMs = 0L;
            if (peer.registeredHostId != null) {
                hostRegistry.setBusy(peer.registeredHostId, false);
            }
        }
        if (session != null) {
            sessionRouter.removeSession(session.getSessionId());
            long durationSec = (startedAt > 0L)
                    ? Math.max(0L, (System.currentTimeMillis() - startedAt) / 1000L)
                    : 0L;
            AuditLogger.shared().log(
                    String.valueOf(session.getSessionId()),
                    "RELAY",
                    socket.getInetAddress().getHostAddress(),
                    "RELAY",
                    "SESSION",
                    "SESSION_END",
                    "Duration: " + durationSec + "s");
        }
    }

    private void cleanupConnection() {
        open.set(false);
        if (registeredHostId != null) {
            hostRegistry.unregister(registeredHostId, this);
        }

        TcpRelayHandler peer = this.peerHandler;
        if (peer != null) {
            try {
                peer.sendPacket(new TcpPacket(PacketType.EXIT));
            } catch (IOException ignored) {
            }
            unbindSessionPair();
        }

        TcpRelayHandler waitingClient;
        while ((waitingClient = pendingClients.poll()) != null) {
            try {
                waitingClient.sendPacket(new TcpPacket(
                        PacketType.SESSION_DECISION,
                        SignalingPayloadCodec.encodeSessionDecision(
                                false, 0, SignalingPayloadCodec.PERMISSION_VIEW_ONLY, "Host disconnected")));
            } catch (IOException ignored) {
            }
        }

        closeQuietly();
    }
}
