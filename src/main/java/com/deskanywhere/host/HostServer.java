package com.deskanywhere.host;

import com.deskanywhere.db.SqlDatabaseManager;
import com.deskanywhere.mobile.MobileWebGateway;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.network.InternetTunnelService;
import com.deskanywhere.network.LanDiscoveryService;
import com.deskanywhere.protocol.PacketType;
import com.deskanywhere.protocol.TcpFrame;
import com.deskanywhere.util.AuditLogStore;
import com.deskanywhere.util.NetworkUtils;
import java.awt.AWTException;
import java.awt.Dimension;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TCP Host Server (Máy bị điều khiển) integrating:
 * - TCP Socket Control & File Transfer ({@link ServerSocket})
 * - UDP 8x8 Dirty-Tile Screen Streaming ({@link ScreenTileStreamer})
 * - UDP Broadcast LAN Discovery ({@link LanDiscoveryService})
 * - Mobile Phone HTTP + WebSocket Controller ({@link MobileWebGateway})
 * - 3NF Microsoft SQL Server Persistence ({@link SqlDatabaseManager})
 */
public final class HostServer {

    public static final int DEFAULT_TCP_PORT = 9500;

    public enum State {
        STOPPED,
        LISTENING,
        CONNECTED
    }

    public record ApprovalResult(boolean accepted, PermissionMode grantedMode, String reason) {
    }

    @FunctionalInterface
    public interface ApprovalHandler {
        ApprovalResult approve(String clientName, String clientIp, PermissionMode requestedMode);
    }

    public interface HostObserver {
        void onStateChanged(State state, String detail);

        void onChatReceived(String sender, String message, long timestamp);

        void onClipboardReceived(String text);

        default void onMobileStateChanged(boolean connected, String mobileDescription) {
        }
    }

    private final AuditLogStore auditLog;
    private final SqlDatabaseManager dbManager;
    private final HostObserver observer;
    private final FileTransferEngine.TransferObserver transferObserver;
    private final RobotController robotController;
    private final ScreenTileStreamer tileStreamer;
    private final LanDiscoveryService discoveryService = new LanDiscoveryService();
    private final InternetTunnelService internetTunnel = new InternetTunnelService();
    private final MobileWebGateway mobileGateway;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object sendLock = new Object();

    private volatile int listenPort = DEFAULT_TCP_PORT;
    private volatile int mobileWebPort = MobileWebGateway.DEFAULT_WEB_PORT;
    private volatile String securityPin = NetworkUtils.generateSixDigitPin();
    private volatile boolean requirePin = true;
    private volatile boolean askManualApproval = false;
    private volatile PermissionMode defaultPermission = PermissionMode.FULL_CONTROL;
    private volatile PermissionMode activeSessionPermission = PermissionMode.FULL_CONTROL;
    private volatile ApprovalHandler approvalHandler;

    private volatile ServerSocket serverSocket;
    private volatile Closeable activeTransport;
    private volatile DataOutputStream activeOut;
    private volatile FileTransferEngine fileEngine;
    private volatile String connectedPeerName = "";
    private volatile double lastMeasuredRttMs = 0.0;

    // 3NF Database tracking IDs
    private volatile int localHostDeviceId = -1;
    private volatile int activeClientDeviceId = -1;
    private volatile long activeDbSessionId = -1L;

    private Thread acceptThread;

    public HostServer(
            AuditLogStore auditLog,
            HostObserver observer,
            FileTransferEngine.TransferObserver transferObserver) throws AWTException {
        this(auditLog, null, observer, transferObserver);
    }

    public HostServer(
            AuditLogStore auditLog,
            SqlDatabaseManager dbManager,
            HostObserver observer,
            FileTransferEngine.TransferObserver transferObserver) throws AWTException {
        this.auditLog = auditLog;
        this.dbManager = dbManager;
        this.observer = observer;
        this.transferObserver = wrapTransferObserverForDb(transferObserver);
        this.robotController = new RobotController();
        this.tileStreamer = new ScreenTileStreamer(robotController.getRobot());
        this.mobileGateway = new MobileWebGateway(
                robotController,
                auditLog,
                dbManager,
                () -> this.securityPin,
                () -> this.requirePin,
                new MobileWebGateway.MobileObserver() {
                    @Override
                    public void onMobileClientChanged(boolean connected, String mobileDesc) {
                        if (observer != null) {
                            observer.onMobileStateChanged(connected, mobileDesc);
                        }
                    }

                    @Override
                    public void onMobileChatReceived(String sender, String message, long timestamp) {
                        if (observer != null) {
                            observer.onChatReceived(sender, message, timestamp);
                        }
                    }
                }
        );
        this.mobileGateway.setDesktopTunnelHandler(this::handleTunneledDesktopClient);
        this.mobileGateway.setExternalControllerLock(this::hasConnectedClient, () -> this.connectedPeerName);
    }

    private FileTransferEngine.TransferObserver wrapTransferObserverForDb(FileTransferEngine.TransferObserver delegate) {
        return new FileTransferEngine.TransferObserver() {
            @Override
            public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                if (delegate != null) {
                    delegate.onTransferStarted(id, fileName, totalBytes, outgoing);
                }
            }

            @Override
            public void onTransferProgress(int id, String fileName, long done, long total, boolean outgoing) {
                if (delegate != null) {
                    delegate.onTransferProgress(id, fileName, done, total, outgoing);
                }
            }

            @Override
            public void onTransferCompleted(int id, String fileName, Path savedPath, boolean verified, boolean outgoing, String note) {
                if (delegate != null) {
                    delegate.onTransferCompleted(id, fileName, savedPath, verified, outgoing, note);
                }
            }

            @Override
            public void onTransferAuditRecord(String fileName, long fileSize, String sha256Hex, boolean verified, boolean outgoing) {
                if (dbManager != null && activeDbSessionId > 0) {
                    int senderDevId = outgoing ? localHostDeviceId : activeClientDeviceId;
                    dbManager.recordFileTransferAsync(activeDbSessionId, senderDevId, fileName, fileSize, sha256Hex, verified);
                }
                if (delegate != null) {
                    delegate.onTransferAuditRecord(fileName, fileSize, sha256Hex, verified, outgoing);
                }
            }

            @Override
            public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                if (delegate != null) {
                    delegate.onTransferFailed(id, fileName, reason, outgoing);
                }
            }
        };
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean hasConnectedClient() {
        return activeTransport != null && activeOut != null;
    }

    public InternetTunnelService getInternetTunnel() {
        return internetTunnel;
    }

    public boolean hasAnyRemoteController() {
        return hasConnectedClient() || mobileGateway.hasActiveMobileClient();
    }

    public String getActiveControllerDescription() {
        if (hasConnectedClient()) {
            return connectedPeerName;
        }
        if (mobileGateway.hasActiveMobileClient()) {
            return mobileGateway.getActiveMobileName();
        }
        return "thiết bị khác";
    }

    public MobileWebGateway getMobileGateway() {
        return mobileGateway;
    }

    public int getListenPort() {
        return listenPort;
    }

    public int getMobileWebPort() {
        return mobileWebPort;
    }

    public void setMobileWebPort(int mobileWebPort) {
        this.mobileWebPort = mobileWebPort;
    }

    public String getSecurityPin() {
        return securityPin;
    }

    public String regeneratePin() {
        this.securityPin = NetworkUtils.generateSixDigitPin();
        auditLog.log("SECURITY", "LocalHost", "Đã tạo mã PIN bảo mật mới: " + NetworkUtils.formatPin(securityPin));
        return securityPin;
    }

    public void setRequirePin(boolean requirePin) {
        this.requirePin = requirePin;
    }

    public boolean isRequirePin() {
        return requirePin;
    }

    public void setAskManualApproval(boolean askManualApproval) {
        this.askManualApproval = askManualApproval;
    }

    public boolean isAskManualApproval() {
        return askManualApproval;
    }

    public void setApprovalHandler(ApprovalHandler approvalHandler) {
        this.approvalHandler = approvalHandler;
    }

    public PermissionMode getPermissionMode() {
        return defaultPermission;
    }

    public void setPermissionMode(PermissionMode mode) {
        if (mode == null) {
            return;
        }
        this.defaultPermission = mode;
        this.activeSessionPermission = mode;
        this.robotController.setPermissionMode(mode);
        discoveryService.publishPresenceNow();
        if (hasConnectedClient()) {
            try {
                sendFrame(PacketType.PERMISSION_UPDATE, out -> out.writeByte(mode.getCode()));
                auditLog.log("PERMISSION", connectedPeerName, "Đã chuyển quyền phiên sang: " + mode.getDisplayName());
                if (dbManager != null && activeDbSessionId > 0) {
                    dbManager.updateSessionModeAsync(activeDbSessionId, mode);
                }
            } catch (IOException ignored) {
            }
        }
        mobileGateway.notifyPermissionChanged(mode);
    }

    public void notifyTunnelChanged() {
        discoveryService.publishPresenceNow();
    }

    public void configureStreamer(int qualityPercent, int targetFps, boolean dirtyOnly, boolean forceKeyframe) {
        tileStreamer.configure(qualityPercent, targetFps, dirtyOnly, forceKeyframe);
    }

    public StreamStats snapshotStats() {
        return tileStreamer.snapshotStats(lastMeasuredRttMs);
    }

    public String getConnectedPeerName() {
        return connectedPeerName;
    }

    public void refreshLocalHostRegistrationInDb() {
        if (dbManager != null && dbManager.isOnline()) {
            Dimension screen = robotController.getScreenSize();
            String hostName = NetworkUtils.getLocalHostName();
            String primaryIp = NetworkUtils.discoverLocalIpv4Addresses().get(0);
            this.localHostDeviceId = dbManager.upsertDeviceSync(
                    "DESKTOP-" + hostName,
                    hostName,
                    "DESKTOP",
                    System.getProperty("os.name", "Windows"),
                    screen.width,
                    screen.height,
                    primaryIp
            );
            this.mobileGateway.setLocalHostDeviceId(this.localHostDeviceId);
        }
    }

    public synchronized void start(int port) throws IOException {
        if (running.get()) {
            return;
        }
        if (port < 1024 || port > 65535) {
            throw new IllegalArgumentException("Cổng TCP phải nằm trong khoảng 1024..65535");
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));

        this.listenPort = port;
        this.serverSocket = ss;
        this.running.set(true);

        refreshLocalHostRegistrationInDb();

        discoveryService.startResponder(
                () -> this.listenPort,
                () -> this.defaultPermission,
                () -> this.requirePin,
                () -> this.internetTunnel.getCurrentDomain()
        );

        try {
            mobileGateway.start(mobileWebPort);
        } catch (IOException mobileEx) {
            auditLog.log("WARN", "MobileWeb", "Cổng Web di động " + mobileWebPort + " đang bận: " + mobileEx.getMessage());
        }

        auditLog.log("SERVER", "0.0.0.0:" + port,
                "Máy chủ TCP mở cổng " + port + " | Mobile Web :" + mobileGateway.getListenPort() + " | UDP LAN :9502");
        if (observer != null) {
            observer.onStateChanged(State.LISTENING, "Đang lắng nghe cổng " + port);
        }

        acceptThread = new Thread(this::acceptLoop, "DeskAnywhere-Host-AcceptLoop");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        discoveryService.stopResponder();
        internetTunnel.stop();
        mobileGateway.stop();
        disconnectActiveClient("Máy chủ dừng dịch vụ");
        closeQuietly(serverSocket);
        serverSocket = null;
        robotController.releaseAllInputs();

        auditLog.log("SERVER", "LocalHost", "Đã đóng ServerSocket, Mobile Web Gateway và giải phóng tài nguyên");
        if (observer != null) {
            observer.onStateChanged(State.STOPPED, "Đã dừng");
        }
    }

    public void disconnectActiveClient(String reason) {
        Closeable transport = this.activeTransport;
        if (transport != null) {
            try {
                sendFrame(PacketType.EXIT, out -> out.writeUTF(reason == null ? "Ngắt kết nối" : reason));
            } catch (IOException ignored) {
            }
            closeQuietly(transport);
        }
        mobileGateway.disconnectActiveMobile(reason == null ? "Ngắt kết nối" : reason);
        tileStreamer.stop();
        robotController.releaseAllInputs();
    }

    public void sendChat(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        String hostName = NetworkUtils.getLocalHostName() + " (Máy chủ)";
        long now = System.currentTimeMillis();
        if (hasConnectedClient()) {
            try {
                sendFrame(PacketType.CHAT_MESSAGE, out -> {
                    out.writeUTF(hostName);
                    out.writeUTF(message.trim());
                    out.writeLong(now);
                });
                if (dbManager != null && activeDbSessionId > 0 && localHostDeviceId > 0) {
                    dbManager.recordChatMessageAsync(activeDbSessionId, localHostDeviceId, message.trim());
                }
            } catch (IOException ignored) {
            }
        }
        if (mobileGateway.hasActiveMobileClient()) {
            mobileGateway.sendChatToMobile(hostName, message.trim());
        }
    }

    public void pushLocalClipboard() {
        if (!hasConnectedClient()) {
            return;
        }
        try {
            Object data = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            if (data instanceof String text && !text.isBlank()) {
                sendFrame(PacketType.CLIPBOARD_TEXT, out -> out.writeUTF(text));
                auditLog.log("CLIPBOARD", connectedPeerName, "Đã đồng bộ Clipboard sang máy điều khiển (" + text.length() + " ký tự)");
            }
        } catch (Exception ignored) {
        }
    }

    public void sendFile(Path file) {
        FileTransferEngine engine = this.fileEngine;
        if (engine != null && hasConnectedClient()) {
            engine.sendFileAsync(file);
        }
    }

    public void shutdown() {
        stop();
        robotController.shutdown();
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket incoming = ss.accept();
                if (hasAnyRemoteController()) {
                    rejectBusySocket(incoming);
                    continue;
                }
                Thread sessionThread = new Thread(() -> handleClientSession(incoming), "DeskAnywhere-Host-Session");
                sessionThread.setDaemon(true);
                sessionThread.start();
            } catch (IOException ex) {
                if (running.get()) {
                    auditLog.log("ERROR", "ServerSocket", "Lỗi accept(): " + ex.getMessage());
                }
            }
        }
    }

    private void rejectBusySocket(Socket incoming) {
        try (Socket s = incoming;
             DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            s.setSoTimeout(2000);
            TcpFrame hello = TcpFrame.read(in);
            if (hello.getType() == PacketType.AUTH_HELLO) {
                TcpFrame.write(out, PacketType.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF("Từ chối truy cập: Máy chủ đang được điều khiển bởi " + getActiveControllerDescription());
                    w.writeUTF(NetworkUtils.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(PermissionMode.VIEW_ONLY.getCode());
                });
            }
        } catch (IOException ignored) {
        }
    }

    private void handleTunneledDesktopClient(
            Closeable transportClose,
            String remoteIp,
            DataInputStream in,
            DataOutputStream out) {
        if (hasAnyRemoteController()) {
            try {
                TcpFrame hello = TcpFrame.read(in);
                if (hello.getType() == PacketType.AUTH_HELLO) {
                    TcpFrame.write(out, PacketType.AUTH_RESULT, w -> {
                        w.writeBoolean(false);
                        w.writeUTF("Từ chối truy cập: Máy chủ đang được điều khiển bởi " + getActiveControllerDescription());
                        w.writeUTF(NetworkUtils.getLocalHostName());
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeByte(PermissionMode.VIEW_ONLY.getCode());
                    });
                }
            } catch (IOException ignored) {
            } finally {
                closeQuietly(transportClose);
            }
            return;
        }
        runDesktopSessionCore(transportClose, null, remoteIp, remoteIp + " (Internet)", in, out);
    }

    private void handleClientSession(Socket socket) {
        String remoteIp = socket.getInetAddress().getHostAddress();
        String remoteEndpoint = remoteIp + ":" + socket.getPort();
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setSoTimeout(8000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            runDesktopSessionCore(socket, socket.getInetAddress(), remoteIp, remoteEndpoint, in, out);
        } catch (IOException ex) {
            closeQuietly(socket);
        }
    }

    private void runDesktopSessionCore(
            Closeable transport,
            InetAddress directUdpPeerAddr,
            String remoteIp,
            String remoteEndpoint,
            DataInputStream in,
            DataOutputStream out) {
        String disconnectReason = "Kết thúc phiên";
        boolean sessionEstablished = false;

        try {
            TcpFrame helloFrame = TcpFrame.read(in);
            if (helloFrame.getType() != PacketType.AUTH_HELLO) {
                closeQuietly(transport);
                return;
            }

            DataInputStream helloIn = helloFrame.payloadReader();
            String clientName = helloIn.readUTF();
            String clientPin = helloIn.readUTF().replaceAll("\\s+", "");
            int clientUdpPort = helloIn.readInt();
            boolean clientRequestedViewOnly = helloIn.readBoolean();

            if (transport instanceof Socket sock) {
                sock.setSoTimeout(0);
            }

            if (requirePin && !securityPin.equals(clientPin)) {
                auditLog.log("AUTH_FAIL", remoteEndpoint, "Từ chối " + clientName + ": Sai mã PIN");
                TcpFrame.write(out, PacketType.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF("Mã PIN không chính xác");
                    w.writeUTF(NetworkUtils.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(PermissionMode.VIEW_ONLY.getCode());
                });
                closeQuietly(transport);
                return;
            }

            PermissionMode grantedMode = clientRequestedViewOnly ? PermissionMode.VIEW_ONLY : defaultPermission;

            if (askManualApproval && approvalHandler != null) {
                ApprovalResult decision = approvalHandler.approve(clientName, remoteIp, grantedMode);
                if (!decision.accepted()) {
                    auditLog.log("AUTH_DENY", remoteEndpoint, "Người dùng từ chối kết nối từ " + clientName);
                    TcpFrame.write(out, PacketType.AUTH_RESULT, w -> {
                        w.writeBoolean(false);
                        w.writeUTF(decision.reason());
                        w.writeUTF(NetworkUtils.getLocalHostName());
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeByte(PermissionMode.VIEW_ONLY.getCode());
                    });
                    closeQuietly(transport);
                    return;
                }
                grantedMode = decision.grantedMode();
            }

            sessionEstablished = true;
            this.activeTransport = transport;
            synchronized (sendLock) {
                this.activeOut = out;
            }
            boolean isInternetTunnel = (directUdpPeerAddr == null);
            this.connectedPeerName = clientName + " (" + remoteIp + (isInternetTunnel ? " • Xuyên mạng" : "") + ")";
            // Keep defaultPermission untouched so a single View-Only client never locks future peers out of Full Control
            this.activeSessionPermission = grantedMode;
            this.robotController.setPermissionMode(grantedMode);
            this.fileEngine = new FileTransferEngine(this::sendFrame, transferObserver);

            if (dbManager != null && dbManager.isOnline()) {
                if (localHostDeviceId <= 0) {
                    refreshLocalHostRegistrationInDb();
                }
                this.activeClientDeviceId = dbManager.upsertDeviceSync(
                        "DESKTOP-" + clientName + "-" + remoteIp,
                        clientName,
                        "DESKTOP",
                        isInternetTunnel ? "Desktop (Internet Tunnel)" : "Desktop Client",
                        null,
                        null,
                        remoteIp
                );
                this.activeDbSessionId = dbManager.createSessionSync(
                        localHostDeviceId,
                        activeClientDeviceId,
                        grantedMode,
                        "TCP_UDP_DESKTOP",
                        remoteIp,
                        listenPort
                );
            }

            InetSocketAddress initialUdpTarget = (directUdpPeerAddr != null && clientUdpPort > 0)
                    ? new InetSocketAddress(directUdpPeerAddr, clientUdpPort)
                    : null;
            int serverUdpPort = tileStreamer.start(initialUdpTarget, this::sendScreenTileFrame);
            Dimension screen = robotController.getScreenSize();
            final PermissionMode finalGranted = grantedMode;

            TcpFrame.write(out, PacketType.AUTH_RESULT, w -> {
                w.writeBoolean(true);
                w.writeUTF("Kết nối thành công");
                w.writeUTF(NetworkUtils.getLocalHostName());
                w.writeInt(screen.width);
                w.writeInt(screen.height);
                w.writeInt(serverUdpPort);
                w.writeByte(finalGranted.getCode());
            });

            auditLog.log("Kết nối", connectedPeerName,
                    "Phiên bắt đầu (" + (isInternetTunnel ? "Xuyên mạng TLS WebSocket" : "Mạng LAN") + ") — " + finalGranted.getDisplayName());
            if (observer != null) {
                observer.onStateChanged(State.CONNECTED, "Đang kết nối: " + connectedPeerName);
            }

            Thread pingThread = new Thread(() -> hostPingLoop(transport), "DeskAnywhere-Host-Ping");
            pingThread.setDaemon(true);
            pingThread.start();

            while (running.get() && this.activeTransport == transport) {
                TcpFrame frame = TcpFrame.read(in);
                if (!processClientFrame(frame)) {
                    disconnectReason = "Đối tác chủ động thoát (EXIT)";
                    auditLog.log("Ngắt kết nối", connectedPeerName, disconnectReason);
                    break;
                }
            }
        } catch (EOFException ex) {
            disconnectReason = "Máy điều khiển đã đóng kết nối";
            if (sessionEstablished) {
                auditLog.log("Ngắt kết nối", remoteEndpoint, disconnectReason);
            }
        } catch (IOException ex) {
            disconnectReason = "Ngắt kết nối: " + ex.getMessage();
            if (running.get() && sessionEstablished) {
                auditLog.log("Ngắt kết nối", remoteEndpoint, disconnectReason);
            }
        } finally {
            if (sessionEstablished) {
                long streamedBytes = tileStreamer.snapshotStats(lastMeasuredRttMs).totalBytesTransferred();
                if (dbManager != null && activeDbSessionId > 0) {
                    dbManager.closeSessionAsync(activeDbSessionId, streamedBytes, disconnectReason);
                    activeDbSessionId = -1L;
                }
                tileStreamer.stop();
                robotController.releaseAllInputs();
                this.activeSessionPermission = this.defaultPermission;
                this.robotController.setPermissionMode(this.defaultPermission);
                if (fileEngine != null) {
                    fileEngine.shutdown();
                    fileEngine = null;
                }
                synchronized (sendLock) {
                    if (this.activeTransport == transport) {
                        activeOut = null;
                    }
                }
                if (this.activeTransport == transport) {
                    activeTransport = null;
                    connectedPeerName = "";
                    lastMeasuredRttMs = 0.0;
                }
                if (running.get() && observer != null) {
                    observer.onStateChanged(State.LISTENING, "Đang lắng nghe cổng " + listenPort);
                }
            }
            closeQuietly(transport);
        }
    }

    private void sendScreenTileFrame(
            int frameId, int tileIdx, int tx, int ty, int tw, int th, int screenW, int screenH, byte[] jpegBytes)
            throws IOException {
        sendFrame(PacketType.SCREEN_TILE, out -> {
            out.writeInt(frameId);
            out.writeShort(tileIdx);
            out.writeShort(tx);
            out.writeShort(ty);
            out.writeShort(tw);
            out.writeShort(th);
            out.writeShort(screenW);
            out.writeShort(screenH);
            out.writeInt(jpegBytes.length);
            out.write(jpegBytes);
        });
    }

    private void hostPingLoop(Closeable sessionTransport) {
        while (running.get() && sessionTransport == activeTransport) {
            try {
                long nowNs = System.nanoTime();
                sendFrame(PacketType.PING, out -> out.writeLong(nowNs));
                Thread.sleep(2000);
            } catch (Exception ex) {
                break;
            }
        }
    }

    private boolean processClientFrame(TcpFrame frame) throws IOException {
        DataInputStream in = frame.payloadReader();
        switch (frame.getType()) {
            case MOUSE_MOVE -> {
                int normX = in.readInt();
                int normY = in.readInt();
                robotController.moveMouse(normX, normY);
            }
            case MOUSE_BUTTON -> {
                byte button = in.readByte();
                boolean pressed = in.readBoolean();
                int normX = in.readInt();
                int normY = in.readInt();
                robotController.mouseButton(button, pressed, normX, normY);
            }
            case MOUSE_WHEEL -> {
                int wheel = in.readInt();
                robotController.mouseWheel(wheel);
            }
            case KEY_EVENT -> {
                int keyCode = in.readInt();
                boolean pressed = in.readBoolean();
                robotController.keyEvent(keyCode, pressed);
            }
            case SYSTEM_SHORTCUT -> {
                byte shortcutId = in.readByte();
                robotController.executeSystemShortcut(shortcutId);
            }
            case STREAM_CONFIG -> {
                int quality = in.readInt();
                int fps = in.readInt();
                boolean dirtyOnly = in.readBoolean();
                boolean forceKey = in.readBoolean();
                tileStreamer.configure(quality, fps, dirtyOnly, forceKey);
            }
            case CHAT_MESSAGE -> {
                String sender = in.readUTF();
                String msg = in.readUTF();
                long ts = in.readLong();
                auditLog.log("CHAT", sender, msg);
                if (dbManager != null && activeDbSessionId > 0 && activeClientDeviceId > 0) {
                    dbManager.recordChatMessageAsync(activeDbSessionId, activeClientDeviceId, msg);
                }
                if (observer != null) {
                    observer.onChatReceived(sender, msg, ts);
                }
            }
            case CLIPBOARD_TEXT -> {
                String text = in.readUTF();
                try {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                } catch (Exception ignored) {
                }
                auditLog.log("CLIPBOARD", connectedPeerName, "Nhận nội dung Clipboard (" + text.length() + " ký tự)");
                if (observer != null) {
                    observer.onClipboardReceived(text);
                }
            }
            case FILE_START, FILE_CHUNK, FILE_END, FILE_STATUS -> {
                FileTransferEngine engine = this.fileEngine;
                if (engine != null) {
                    engine.handleFrame(frame);
                }
            }
            case PING -> {
                long sentNs = in.readLong();
                sendFrame(PacketType.PONG, out -> out.writeLong(sentNs));
            }
            case PONG -> {
                long sentNs = in.readLong();
                this.lastMeasuredRttMs = Math.max(0.1, (System.nanoTime() - sentNs) / 1_000_000.0);
            }
            case EXIT -> {
                return false;
            }
            default -> {
            }
        }
        return true;
    }

    private void sendFrame(PacketType type, TcpFrame.PayloadWriter writer) throws IOException {
        synchronized (sendLock) {
            DataOutputStream out = this.activeOut;
            if (out == null) {
                throw new IOException("No active client stream");
            }
            TcpFrame.write(out, type, writer);
        }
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
