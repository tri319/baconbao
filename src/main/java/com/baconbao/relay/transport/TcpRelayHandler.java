package com.baconbao.relay.transport;

import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.DbQueryPayloadCodec;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginRequest;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginResponse;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryRequest;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryResponse;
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
import com.baconbao.relay.db.HostRepository;
import com.baconbao.relay.db.SessionAuditRepository;
import com.baconbao.relay.db.UserRepository;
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
import java.util.List;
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
    private final UserRepository userRepository;
    private final HostRepository hostRepository;
    private final SessionAuditRepository sessionAuditRepository;
    private final Object writeLock = new Object();
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final ConcurrentLinkedQueue<TcpRelayHandler> pendingClients = new ConcurrentLinkedQueue<>();

    private DataOutputStream out;
    private volatile String registeredHostId;
    private volatile String lastKnownResolution;
    private volatile RelaySession activeSession;
    private volatile String activeSessionHostId;
    private volatile String activePermission;
    private volatile TcpRelayHandler peerHandler;
    private volatile long sessionStartedAtMs;

    public TcpRelayHandler(Socket socket, HostRegistry hostRegistry, SessionRouter sessionRouter) {
        this(socket, hostRegistry, sessionRouter, null, null, null);
    }

    public TcpRelayHandler(
            Socket socket,
            HostRegistry hostRegistry,
            SessionRouter sessionRouter,
            UserRepository userRepository,
            HostRepository hostRepository,
            SessionAuditRepository sessionAuditRepository) {
        this.socket = Objects.requireNonNull(socket, "socket must not be null");
        this.hostRegistry = Objects.requireNonNull(hostRegistry, "hostRegistry must not be null");
        this.sessionRouter = Objects.requireNonNull(sessionRouter, "sessionRouter must not be null");
        this.userRepository = userRepository;
        this.hostRepository = hostRepository;
        this.sessionAuditRepository = sessionAuditRepository;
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
                this.activePermission = level.name();
                peer.activePermission = level.name();
                String sessionIdStr = String.valueOf(activeSession.getSessionId());
                String hostId = activeSessionHostId;
                String peerIp = getRemoteIp();
                AuditLogger.shared().log(
                        sessionIdStr,
                        "RELAY",
                        peerIp,
                        "RELAY",
                        level.name(),
                        "PERMISSION_CHANGED",
                        "Hot permission updated to " + level);
                if (sessionAuditRepository != null) {
                    sessionAuditRepository.recordPermissionChangeAsync(
                            sessionIdStr,
                            hostId,
                            peerIp,
                            "RELAY",
                            level.name(),
                            "Hot permission updated to " + level);
                }
            } catch (IOException ignored) {
            }
        }

        if (packet.getType() == PacketType.FILE_ACK && activeSession != null && sessionAuditRepository != null) {
            String sessionIdStr = String.valueOf(activeSession.getSessionId());
            sessionAuditRepository.recordFileTransferAsync(
                    sessionIdStr,
                    activeSessionHostId,
                    "session-" + sessionIdStr + "-transfer",
                    packet.getPayload() == null ? 0L : packet.getPayload().length,
                    "RELAY_E2EE",
                    "COMPLETED");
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
            case ADMIN_LOGIN_REQ -> handleAdminLogin(packet.getPayload());
            case AUDIT_QUERY_REQ -> handleAuditQuery(packet.getPayload());
            case EXIT -> {
                return false;
            }
            default -> {
                // Ignore unexpected packets outside an active session
            }
        }
        return true;
    }

    private void handleAdminLogin(byte[] payload) throws IOException {
        AdminLoginRequest req = DbQueryPayloadCodec.decodeAdminLoginRequest(payload);
        AdminLoginResponse res = (userRepository != null)
                ? userRepository.authenticate(req.username(), req.password())
                : new AdminLoginResponse(false, req.username(), "", "SQL Server unavailable");
        String eventType = res.authenticated() ? "ADMIN_LOGIN_OK" : "ADMIN_LOGIN_FAILED";
        AuditLogger.shared().log(
                "0",
                "RELAY",
                getRemoteIp(),
                "ADMIN",
                res.role(),
                eventType,
                "user=" + res.username() + ", msg=" + res.message());
        if (sessionAuditRepository != null) {
            sessionAuditRepository.recordAuditEventAsync(
                    null,
                    null,
                    "ADMIN",
                    getRemoteIp(),
                    "ADMIN_AUTH",
                    res.role(),
                    eventType,
                    "user=" + res.username() + " - " + res.message());
        }
        sendPacket(new TcpPacket(PacketType.ADMIN_LOGIN_RES, DbQueryPayloadCodec.encodeAdminLoginResponse(res)));
    }

    private void handleAuditQuery(byte[] payload) throws IOException {
        AuditQueryRequest req = DbQueryPayloadCodec.decodeAuditQueryRequest(payload);
        AuditQueryResponse res = (sessionAuditRepository != null)
                ? sessionAuditRepository.queryLatestAudits(req.hostIdFilter(), req.limit())
                : new AuditQueryResponse(false, "SQL Server unavailable", List.of());
        sendPacket(new TcpPacket(PacketType.AUDIT_QUERY_RES, DbQueryPayloadCodec.encodeAuditQueryResponse(res)));
    }

    private void handleRegisterHost(byte[] payload) throws IOException {
        RegisterHost reg = SignalingPayloadCodec.decodeRegisterHost(payload);
        boolean success = hostRegistry.register(reg.hostId(), reg.hostName(), reg.labGroup(), this);
        String publicIp = getRemoteIp();
        if (success) {
            this.registeredHostId = reg.hostId();
            if (hostRepository != null) {
                hostRepository.upsertHostOnlineAsync(reg.hostId(), publicIp, null);
            }
            if (sessionAuditRepository != null) {
                sessionAuditRepository.recordAuditEventAsync(
                        null,
                        reg.hostId(),
                        "HOST",
                        publicIp,
                        "SIGNALING",
                        "",
                        "HOST_ONLINE",
                        "Registered host=" + reg.hostName() + ", group=" + reg.labGroup());
            }
        }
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
        if (hostRepository != null && thumb.screenW() > 0 && thumb.screenH() > 0) {
            String resolution = thumb.screenW() + "x" + thumb.screenH();
            if (!resolution.equals(lastKnownResolution)) {
                lastKnownResolution = resolution;
                hostRepository.updateHostResolutionAsync(targetId, resolution);
            }
        }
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

        String permissionName = SignalingPayloadCodec.toPermissionLevel(decision.grantedPermission()).name();
        if (!decision.accepted()) {
            AuditLogger.shared().log(
                    "0",
                    "RELAY",
                    client.getRemoteIp(),
                    "SIGNALING",
                    permissionName,
                    "SESSION_REJECTED",
                    "host=" + registeredHostId + ", reason=" + decision.reason());
            if (sessionAuditRepository != null) {
                sessionAuditRepository.recordAuditEventAsync(
                        null,
                        registeredHostId,
                        "HOST",
                        client.getRemoteIp(),
                        "SIGNALING",
                        permissionName,
                        "SESSION_REJECTED",
                        decision.reason());
            }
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
        this.bindSession(session, client, registeredHostId, permissionName, decision.reason());
        client.bindSession(session, this, registeredHostId, permissionName, decision.reason());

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

    private void bindSession(
            RelaySession session,
            TcpRelayHandler peer,
            String hostId,
            String permissionName,
            String reason) {
        this.activeSession = session;
        this.peerHandler = peer;
        this.activeSessionHostId = hostId;
        this.activePermission = permissionName;
        this.sessionStartedAtMs = System.currentTimeMillis();
        if (registeredHostId != null) {
            hostRegistry.setBusy(registeredHostId, true);
            String sessionIdStr = String.valueOf(session.getSessionId());
            AuditLogger.shared().log(
                    sessionIdStr,
                    "RELAY",
                    registeredHostId,
                    "RELAY",
                    permissionName,
                    "SESSION_START",
                    "Session started via Relay (" + reason + ")");
            if (sessionAuditRepository != null) {
                sessionAuditRepository.recordSessionStartAsync(
                        sessionIdStr,
                        registeredHostId,
                        peer.getRemoteIp(),
                        getRemoteIp(),
                        "RELAY",
                        permissionName,
                        "Session started via Relay (" + reason + ")");
            }
        }
    }

    private void unbindSessionPair() {
        RelaySession session = this.activeSession;
        TcpRelayHandler peer = this.peerHandler;
        long startedAt = this.sessionStartedAtMs;
        String hostId = (this.activeSessionHostId != null)
                ? this.activeSessionHostId
                : (peer != null ? peer.activeSessionHostId : this.registeredHostId);
        String perm = this.activePermission;

        this.activeSession = null;
        this.peerHandler = null;
        this.activeSessionHostId = null;
        this.activePermission = null;
        this.sessionStartedAtMs = 0L;

        if (registeredHostId != null) {
            hostRegistry.setBusy(registeredHostId, false);
        }
        if (peer != null) {
            peer.activeSession = null;
            peer.peerHandler = null;
            peer.activeSessionHostId = null;
            peer.activePermission = null;
            peer.sessionStartedAtMs = 0L;
            if (peer.registeredHostId != null) {
                hostRegistry.setBusy(peer.registeredHostId, false);
                if (hostId == null) {
                    hostId = peer.registeredHostId;
                }
            }
        }
        if (session != null) {
            sessionRouter.removeSession(session.getSessionId());
            long durationSec = (startedAt > 0L)
                    ? Math.max(0L, (System.currentTimeMillis() - startedAt) / 1000L)
                    : 0L;
            String sessionIdStr = String.valueOf(session.getSessionId());
            AuditLogger.shared().log(
                    sessionIdStr,
                    "RELAY",
                    getRemoteIp(),
                    "RELAY",
                    perm == null ? "SESSION" : perm,
                    "SESSION_END",
                    "Duration: " + durationSec + "s");
            if (sessionAuditRepository != null) {
                sessionAuditRepository.recordSessionEndAsync(
                        sessionIdStr,
                        hostId,
                        "RELAY",
                        perm == null ? "VIEW_ONLY" : perm,
                        "Duration: " + durationSec + "s");
            }
        }
    }

    private void cleanupConnection() {
        open.set(false);
        if (registeredHostId != null) {
            hostRegistry.unregister(registeredHostId, this);
            if (hostRepository != null) {
                hostRepository.markHostOfflineAsync(registeredHostId);
            }
            if (sessionAuditRepository != null) {
                sessionAuditRepository.recordAuditEventAsync(
                        null,
                        registeredHostId,
                        "HOST",
                        getRemoteIp(),
                        "SIGNALING",
                        "",
                        "HOST_OFFLINE",
                        "Host disconnected");
            }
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

    private String getRemoteIp() {
        return (socket.getInetAddress() != null) ? socket.getInetAddress().getHostAddress() : "unknown";
    }
}
