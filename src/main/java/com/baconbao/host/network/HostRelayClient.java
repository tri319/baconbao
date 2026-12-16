package com.baconbao.host.network;

import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.LabPayloadCodec;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.SignalingPayloadCodec;
import com.baconbao.common.protocol.SignalingPayloadCodec.P2pCandidate;
import com.baconbao.common.protocol.SignalingPayloadCodec.RegisterAck;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionDecision;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionRequest;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.common.security.SecureTcpChannel;
import com.baconbao.common.util.AuditLogger;
import com.baconbao.common.util.FileTransferManager.TransferListener;
import com.baconbao.common.util.FileTransferManager.TransferOutcome;
import com.baconbao.host.control.RobotInputExecutor;
import com.baconbao.host.security.PermissionDialog.Decision;
import java.awt.AWTException;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.crypto.SecretKey;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Host-side client connecting outward to the Public Relay Server.
 * Registers a 9-digit Host ID, authenticates incoming {@code SESSION_REQ} by 6-digit PIN,
 * runs UDP hole punching (1.5s timeout -> automatic Relay fallback), and relays control + screen streams.
 */
public class HostRelayClient {

    public static final int CONNECT_TIMEOUT_MS = 5_000;
    public static final long PUNCH_FALLBACK_TIMEOUT_MS = 1_500L;

    public interface RelayListener {
        void onRegistered(boolean success, String publicIp, String message);

        void onSessionStarted(int sessionId);

        void onTransportModeChanged(String mode);

        void onSessionEnded(String reason);

        void onDisconnected(String reason);

        void onLog(String message);
    }

    @FunctionalInterface
    public interface SessionApprovalHandler {
        Decision approve(SessionRequest request);
    }

    private final String hostId;
    private final String hostName;
    private final RobotInputExecutor robotExecutor;
    private final RelayListener listener;
    private final HostControlDispatcher dispatcher;
    private final SecureTcpChannel secureChannel = new SecureTcpChannel();

    private final Object writeLock = new Object();
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean p2pEstablished = new AtomicBoolean(false);

    private volatile String pin;
    private volatile String labGroup = "LAB-01";
    private volatile int activeSessionId;
    private volatile long sessionStartedAtMs;
    private volatile String activePeerName = "Client";
    private volatile String activeMode = NetworkStats.MODE_RELAY;
    private volatile InetSocketAddress relayUdpAddress;
    private volatile InetSocketAddress currentUdpTarget;
    private volatile SessionApprovalHandler approvalHandler;

    private Socket socket;
    private DataOutputStream out;
    private Thread readerThread;
    private ScheduledExecutorService punchScheduler;
    private ScheduledExecutorService thumbnailScheduler;
    private ScheduledFuture<?> fallbackFuture;

    public HostRelayClient(
            String hostId,
            String hostName,
            String initialPin,
            RobotInputExecutor robotExecutor,
            RelayListener listener) {
        this.hostId = Objects.requireNonNull(hostId, "hostId must not be null");
        this.hostName = (hostName == null || hostName.isBlank()) ? "BaconBao-Host" : hostName.trim();
        this.pin = Objects.requireNonNull(initialPin, "initialPin must not be null");
        this.robotExecutor = Objects.requireNonNull(robotExecutor, "robotExecutor must not be null");
        this.listener = Objects.requireNonNull(listener, "listener must not be null");
        this.dispatcher = new HostControlDispatcher(robotExecutor, this::sendPacket, listener::onLog);
    }

    public boolean isConnected() {
        return connected.get();
    }

    public boolean isInActiveSession() {
        return connected.get() && activeSessionId > 0;
    }

    public String getHostId() {
        return hostId;
    }

    public void setPin(String pin) {
        this.pin = Objects.requireNonNull(pin, "pin must not be null");
    }

    public void setLabGroup(String labGroup) {
        this.labGroup = (labGroup == null || labGroup.isBlank()) ? "LAB-01" : labGroup.trim();
    }

    public void setFullFrameMode(boolean fullFrameMode) {
        dispatcher.setFullFrameMode(fullFrameMode);
    }

    public void setPermissionChangeListener(Consumer<PermissionLevel> listener) {
        dispatcher.setPermissionChangeListener(listener);
    }

    public void sendPermissionUpdate(PermissionLevel level) {
        if (!isInActiveSession() || level == null) {
            return;
        }
        try {
            sendPacket(new TcpPacket(
                    PacketType.PERMISSION_UPDATE,
                    LabPayloadCodec.encodePermissionUpdate(level)));
            AuditLogger.shared().log(
                    String.valueOf(activeSessionId),
                    "HOST",
                    activePeerName,
                    activeMode,
                    level.name(),
                    "PERMISSION_CHANGED",
                    "Host switched permission to " + level);
        } catch (IOException ignored) {
        }
    }

    public void setApprovalHandler(SessionApprovalHandler approvalHandler) {
        this.approvalHandler = approvalHandler;
    }

    public void setTransferListener(TransferListener transferListener) {
        dispatcher.setTransferListener(transferListener);
    }

    public CompletableFuture<TransferOutcome> sendFile(Path file) {
        return dispatcher.sendFile(file);
    }

    public void connect(String relayHost, int relayTcpPort, int relayUdpPort) throws IOException {
        if (connected.get()) {
            return;
        }
        if (relayHost == null || relayHost.isBlank()) {
            throw new IllegalArgumentException("Relay host must not be blank");
        }

        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(relayHost.trim(), relayTcpPort), CONNECT_TIMEOUT_MS);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);

            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

            this.socket = sock;
            synchronized (writeLock) {
                this.out = dos;
            }
            this.relayUdpAddress = new InetSocketAddress(relayHost.trim(), relayUdpPort);
            this.connected.set(true);

            readerThread = new Thread(() -> readLoop(in), "BaconBao-Host-RelayReader");
            readerThread.setDaemon(true);
            readerThread.start();

            sendPacket(new TcpPacket(
                    PacketType.REGISTER_HOST,
                    SignalingPayloadCodec.encodeRegisterHost(hostId, hostName, labGroup)));
            listener.onLog("Connected to Relay " + relayHost.trim() + ":" + relayTcpPort
                    + " (Host ID=" + hostId + ", Group=" + labGroup + ")");
        } catch (IOException ex) {
            closeQuietly(sock);
            throw ex;
        }
    }

    public void sendPacket(TcpPacket packet) throws IOException {
        synchronized (writeLock) {
            if (!connected.get() || out == null) {
                throw new IOException("Relay TCP connection is closed");
            }
            secureChannel.write(out, packet);
        }
    }

    public void disconnect() {
        if (!connected.compareAndSet(true, false)) {
            return;
        }
        try {
            synchronized (writeLock) {
                if (out != null) {
                    secureChannel.write(out, new TcpPacket(PacketType.EXIT));
                }
            }
        } catch (IOException ignored) {
        }
        endActiveSession("Host went offline");
        stopThumbnailScheduler();
        closeSocketResources();
        listener.onDisconnected("Disconnected from Relay");
    }

    private void readLoop(DataInputStream in) {
        try {
            while (connected.get() && socket != null && !socket.isClosed()) {
                TcpPacket packet = secureChannel.read(in);
                handleIncomingPacket(packet);
            }
        } catch (EOFException ex) {
            closeOnDisconnect("Relay closed connection");
        } catch (IOException ex) {
            closeOnDisconnect("Relay connection lost: " + ex.getMessage());
        }
    }

    private void handleIncomingPacket(TcpPacket packet) throws IOException {
        switch (packet.getType()) {
            case REGISTER_ACK -> {
                RegisterAck ack = SignalingPayloadCodec.decodeRegisterAck(packet.getPayload());
                if (ack.success()) {
                    startThumbnailScheduler();
                }
                listener.onRegistered(ack.success(), ack.publicIp(), ack.message());
            }
            case SESSION_REQ -> handleSessionRequest(packet.getPayload());
            case SESSION_DECISION -> handleSessionDecision(packet.getPayload());
            case P2P_CANDIDATE -> handleP2pCandidate(packet.getPayload());
            default -> {
                if (activeSessionId > 0) {
                    boolean keepSession = dispatcher.dispatch(packet, unusedPort -> currentUdpTarget);
                    if (!keepSession) {
                        endActiveSession("Client ended relay session");
                    }
                }
            }
        }
    }

    private void handleSessionRequest(byte[] payload) throws IOException {
        SessionRequest req = SignalingPayloadCodec.decodeSessionRequest(payload);
        boolean pinMatches = pin.equals(req.pin());
        if (!pinMatches) {
            listener.onLog("Rejected session request from " + req.clientName() + " (invalid PIN)");
            AuditLogger.shared().log(
                    "0", "HOST", req.clientName(), "RELAY", "NONE", "SESSION_REJECTED", "Invalid PIN");
            sendPacket(new TcpPacket(
                    PacketType.SESSION_DECISION,
                    SignalingPayloadCodec.encodeSessionDecision(
                            false, 0, req.requestedPermission(), "Invalid PIN")));
            return;
        }

        SessionApprovalHandler handler = this.approvalHandler;
        Decision decision;
        if (handler != null) {
            decision = handler.approve(req);
        } else {
            PermissionLevel defaultLevel = SignalingPayloadCodec.toPermissionLevel(req.requestedPermission());
            decision = new Decision(true, defaultLevel, "Accepted");
        }

        if (decision == null || !decision.accepted()) {
            String reason = (decision == null || decision.reason() == null)
                    ? "Rejected by host"
                    : decision.reason();
            listener.onLog("Rejected session request from " + req.clientName() + " (" + reason + ")");
            AuditLogger.shared().log(
                    "0", "HOST", req.clientName(), "RELAY", "NONE", "SESSION_REJECTED", reason);
            sendPacket(new TcpPacket(
                    PacketType.SESSION_DECISION,
                    SignalingPayloadCodec.encodeSessionDecision(
                            false, 0, req.requestedPermission(), reason)));
            return;
        }

        this.activePeerName = req.clientName();
        PermissionLevel level = decision.grantedPermission();
        robotExecutor.setPermissionLevel(level);
        byte permissionByte = SignalingPayloadCodec.toPermissionByte(level);
        listener.onLog("Accepted session request from " + req.clientName() + " (" + level + ")");
        sendPacket(new TcpPacket(
                PacketType.SESSION_DECISION,
                SignalingPayloadCodec.encodeSessionDecision(
                        true, 0, permissionByte, decision.reason())));
    }

    private void handleSessionDecision(byte[] payload) throws IOException {
        SessionDecision decision = SignalingPayloadCodec.decodeSessionDecision(payload);
        if (!decision.accepted() || decision.sessionId() <= 0) {
            return;
        }

        int sessionId = decision.sessionId();
        try {
            SecretKey sessionKey = SecureTcpChannel.deriveSessionKey(this.pin, sessionId);
            secureChannel.enableEncryption(sessionKey);
        } catch (GeneralSecurityException ex) {
            throw new IOException("Failed to derive E2EE session key", ex);
        }

        PermissionLevel grantedLevel = SignalingPayloadCodec.toPermissionLevel(decision.grantedPermission());
        robotExecutor.setPermissionLevel(grantedLevel);

        this.activeSessionId = sessionId;
        this.sessionStartedAtMs = System.currentTimeMillis();
        this.activeMode = NetworkStats.MODE_RELAY;
        this.p2pEstablished.set(false);
        this.currentUdpTarget = this.relayUdpAddress;

        dispatcher.setAuditContext(String.valueOf(sessionId), activePeerName, activeMode);
        dispatcher.prepareRelaySocket(this.relayUdpAddress, this::onPunchPacketReceived);
        dispatcher.startSessionServices();
        AuditLogger.shared().log(
                String.valueOf(sessionId),
                "HOST",
                activePeerName,
                activeMode,
                grantedLevel.name(),
                "SESSION_START",
                "Accepted session via Relay");
        listener.onSessionStarted(sessionId);
        listener.onLog("Relay session #" + sessionId + " active (E2EE AES-256-GCM, " + grantedLevel + ")");
        startUdpRegistrationAndFallbackTimer(sessionId);
    }

    private void startUdpRegistrationAndFallbackTimer(int sessionId) {
        stopPunchScheduler();
        punchScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BaconBao-Host-Punch");
            t.setDaemon(true);
            return t;
        });

        byte[] regBytes = new UdpPunchPacket(
                sessionId,
                UdpPunchPacket.ROLE_HOST,
                UdpPunchPacket.SUBTYPE_REGISTER_UDP).encode();

        for (int i = 0; i < 3; i++) {
            punchScheduler.schedule(
                    () -> sendPunchQuietly(regBytes, relayUdpAddress),
                    i * 100L,
                    TimeUnit.MILLISECONDS);
        }

        fallbackFuture = punchScheduler.schedule(() -> {
            if (!p2pEstablished.get() && activeSessionId == sessionId) {
                currentUdpTarget = relayUdpAddress;
                dispatcher.updateUdpTarget(relayUdpAddress);
                listener.onTransportModeChanged(NetworkStats.MODE_RELAY);
                listener.onLog("P2P hole punching timed out (1.5s) -> Fallback to Mode: RELAY");
            }
        }, PUNCH_FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void handleP2pCandidate(byte[] payload) throws IOException {
        P2pCandidate candidate = SignalingPayloadCodec.decodeP2pCandidate(payload);
        if (candidate.sessionId() != activeSessionId) {
            return;
        }

        InetSocketAddress peerAddr = new InetSocketAddress(
                candidate.peerPublicIp(), candidate.peerPublicUdpPort());
        listener.onLog("P2P candidate received: " + peerAddr + " — probing...");

        ScheduledExecutorService scheduler = this.punchScheduler;
        if (scheduler == null || scheduler.isShutdown()) {
            return;
        }

        byte[] probeBytes = new UdpPunchPacket(
                activeSessionId,
                UdpPunchPacket.ROLE_HOST,
                UdpPunchPacket.SUBTYPE_PUNCH_PROBE).encode();

        for (int i = 0; i < 8; i++) {
            scheduler.schedule(() -> {
                if (!p2pEstablished.get() && activeSessionId == candidate.sessionId()) {
                    sendPunchQuietly(probeBytes, peerAddr);
                }
            }, i * 150L, TimeUnit.MILLISECONDS);
        }
    }

    private void onPunchPacketReceived(UdpPunchPacket packet, InetSocketAddress sender) {
        if (packet.sessionId() != activeSessionId) {
            return;
        }
        if (packet.subType() == UdpPunchPacket.SUBTYPE_PUNCH_PROBE) {
            byte[] ack = new UdpPunchPacket(
                    activeSessionId,
                    UdpPunchPacket.ROLE_HOST,
                    UdpPunchPacket.SUBTYPE_PUNCH_ACK).encode();
            sendPunchQuietly(ack, sender);
        } else if (packet.subType() == UdpPunchPacket.SUBTYPE_PUNCH_ACK) {
            if (p2pEstablished.compareAndSet(false, true)) {
                if (fallbackFuture != null) {
                    fallbackFuture.cancel(false);
                }
                currentUdpTarget = sender;
                activeMode = NetworkStats.MODE_P2P;
                dispatcher.setAuditContext(String.valueOf(activeSessionId), activePeerName, activeMode);
                dispatcher.updateUdpTarget(sender);
                listener.onTransportModeChanged(NetworkStats.MODE_P2P);
                listener.onLog("UDP Hole Punching succeeded -> Mode: P2P (" + sender + ")");
            }
        }
    }

    private void sendPunchQuietly(byte[] bytes, InetSocketAddress target) {
        try {
            dispatcher.sendPunchDatagram(bytes, target);
        } catch (IOException ignored) {
        }
    }

    private void endActiveSession(String reason) {
        int prevSession = this.activeSessionId;
        long startedAt = this.sessionStartedAtMs;
        this.activeSessionId = 0;
        this.sessionStartedAtMs = 0L;
        this.p2pEstablished.set(false);
        this.currentUdpTarget = null;
        secureChannel.disableEncryption();
        stopPunchScheduler();
        dispatcher.stopSessionServices();
        dispatcher.stopStream();
        robotExecutor.releaseAllInputs();
        if (prevSession > 0) {
            long durationSec = (startedAt > 0L)
                    ? Math.max(0L, (System.currentTimeMillis() - startedAt) / 1000L)
                    : 0L;
            AuditLogger.shared().log(
                    String.valueOf(prevSession),
                    "HOST",
                    activePeerName,
                    activeMode,
                    robotExecutor.getPermissionLevel().name(),
                    "SESSION_END",
                    "Duration: " + durationSec + "s, Reason: " + reason);
            listener.onSessionEnded(reason);
        }
    }

    private void startThumbnailScheduler() {
        stopThumbnailScheduler();
        thumbnailScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BaconBao-Host-Thumbnail");
            t.setDaemon(true);
            return t;
        });
        thumbnailScheduler.scheduleAtFixedRate(this::captureAndSendThumbnail, 0, 5, TimeUnit.SECONDS);
    }

    private void stopThumbnailScheduler() {
        if (thumbnailScheduler != null) {
            thumbnailScheduler.shutdownNow();
            thumbnailScheduler = null;
        }
    }

    private void captureAndSendThumbnail() {
        if (!connected.get()) {
            return;
        }
        try {
            Robot robot = new Robot();
            Rectangle bounds = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
            BufferedImage full = robot.createScreenCapture(bounds);
            BufferedImage thumb = new BufferedImage(240, 135, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = thumb.createGraphics();
            try {
                g2.setRenderingHint(
                        RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(full, 0, 0, 240, 135, null);
            } finally {
                g2.dispose();
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream(6144);
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
            if (writers.hasNext()) {
                ImageWriter writer = writers.next();
                try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(baos)) {
                    ImageWriteParam param = writer.getDefaultWriteParam();
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(0.45f);
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(thumb, null, null), param);
                    ios.flush();
                } finally {
                    writer.dispose();
                }
            }

            sendPacket(new TcpPacket(
                    PacketType.HOST_THUMBNAIL,
                    LabPayloadCodec.encodeHostThumbnail(hostId, bounds.width, bounds.height, baos.toByteArray())));
        } catch (AWTException | IOException | RuntimeException ignored) {
        }
    }

    private void stopPunchScheduler() {
        if (fallbackFuture != null) {
            fallbackFuture.cancel(false);
            fallbackFuture = null;
        }
        if (punchScheduler != null) {
            punchScheduler.shutdownNow();
            punchScheduler = null;
        }
    }

    private void closeOnDisconnect(String reason) {
        if (!connected.compareAndSet(true, false)) {
            return;
        }
        endActiveSession(reason);
        stopThumbnailScheduler();
        closeSocketResources();
        listener.onDisconnected(reason);
    }

    private void closeSocketResources() {
        synchronized (writeLock) {
            out = null;
        }
        closeQuietly(socket);
        socket = null;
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
