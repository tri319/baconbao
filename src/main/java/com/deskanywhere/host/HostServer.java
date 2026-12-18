package com.deskanywhere.host;

import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.FileTransferEngine;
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
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TCP Host Server (Máy bị điều khiển) using {@link ServerSocket}, {@link DataInputStream},
 * {@link DataOutputStream}, {@link RobotController}, and UDP {@link ScreenTileStreamer}.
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
    }

    private final AuditLogStore auditLog;
    private final HostObserver observer;
    private final FileTransferEngine.TransferObserver transferObserver;
    private final RobotController robotController;
    private final ScreenTileStreamer tileStreamer;
    private final LanDiscoveryService discoveryService = new LanDiscoveryService();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object sendLock = new Object();

    private volatile int listenPort = DEFAULT_TCP_PORT;
    private volatile String securityPin = NetworkUtils.generateSixDigitPin();
    private volatile boolean requirePin = true;
    private volatile boolean askManualApproval = false;
    private volatile PermissionMode defaultPermission = PermissionMode.FULL_CONTROL;
    private volatile ApprovalHandler approvalHandler;

    private volatile ServerSocket serverSocket;
    private volatile Socket activeClient;
    private volatile DataOutputStream activeOut;
    private volatile FileTransferEngine fileEngine;
    private volatile String connectedPeerName = "";
    private volatile double lastMeasuredRttMs = 0.0;

    private Thread acceptThread;

    public HostServer(
            AuditLogStore auditLog,
            HostObserver observer,
            FileTransferEngine.TransferObserver transferObserver) throws AWTException {
        this.auditLog = auditLog;
        this.observer = observer;
        this.transferObserver = transferObserver;
        this.robotController = new RobotController();
        this.tileStreamer = new ScreenTileStreamer(robotController.getRobot());
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean hasConnectedClient() {
        Socket s = this.activeClient;
        return s != null && s.isConnected() && !s.isClosed();
    }

    public int getListenPort() {
        return listenPort;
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
        this.robotController.setPermissionMode(mode);
        if (hasConnectedClient()) {
            try {
                sendFrame(PacketType.PERMISSION_UPDATE, out -> out.writeByte(mode.getCode()));
                auditLog.log("PERMISSION", connectedPeerName, "Đã chuyển quyền phiên sang: " + mode.getDisplayName());
            } catch (IOException ignored) {
            }
        }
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

        discoveryService.startResponder(
                () -> this.listenPort,
                () -> this.defaultPermission,
                () -> this.requirePin
        );

        auditLog.log("SERVER", "0.0.0.0:" + port, "Máy chủ TCP đã mở cổng lắng nghe " + port + " (UDP Discovery 9502)");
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
        disconnectActiveClient("Máy chủ dừng dịch vụ");
        closeQuietly(serverSocket);
        serverSocket = null;
        robotController.releaseAllInputs();

        auditLog.log("SERVER", "LocalHost", "Đã đóng ServerSocket và giải phóng tài nguyên");
        if (observer != null) {
            observer.onStateChanged(State.STOPPED, "Đã dừng");
        }
    }

    public void disconnectActiveClient(String reason) {
        Socket client = this.activeClient;
        if (client != null && !client.isClosed()) {
            try {
                sendFrame(PacketType.EXIT, out -> out.writeUTF(reason == null ? "Ngắt kết nối" : reason));
            } catch (IOException ignored) {
            }
            closeQuietly(client);
        }
        tileStreamer.stop();
        robotController.releaseAllInputs();
    }

    public void sendChat(String message) {
        if (message == null || message.isBlank() || !hasConnectedClient()) {
            return;
        }
        String hostName = NetworkUtils.getLocalHostName() + " (Máy chủ)";
        long now = System.currentTimeMillis();
        try {
            sendFrame(PacketType.CHAT_MESSAGE, out -> {
                out.writeUTF(hostName);
                out.writeUTF(message.trim());
                out.writeLong(now);
            });
        } catch (IOException ignored) {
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
                if (hasConnectedClient()) {
                    // Politely reject concurrent controller while a session is active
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
                    w.writeUTF("Máy chủ đang bận trong một phiên điều khiển khác");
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

    private void handleClientSession(Socket socket) {
        String remoteIp = socket.getInetAddress().getHostAddress();
        String remoteEndpoint = remoteIp + ":" + socket.getPort();

        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setSoTimeout(8000);

            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

            TcpFrame helloFrame = TcpFrame.read(in);
            if (helloFrame.getType() != PacketType.AUTH_HELLO) {
                closeQuietly(socket);
                return;
            }

            DataInputStream helloIn = helloFrame.payloadReader();
            String clientName = helloIn.readUTF();
            String clientPin = helloIn.readUTF().replaceAll("\\s+", "");
            int clientUdpPort = helloIn.readInt();
            boolean clientRequestedViewOnly = helloIn.readBoolean();

            socket.setSoTimeout(0); // switch to blocking mode after handshake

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
                closeQuietly(socket);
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
                    closeQuietly(socket);
                    return;
                }
                grantedMode = decision.grantedMode();
            }

            this.activeClient = socket;
            synchronized (sendLock) {
                this.activeOut = out;
            }
            this.connectedPeerName = clientName + " (" + remoteIp + ")";
            this.defaultPermission = grantedMode;
            this.robotController.setPermissionMode(grantedMode);
            this.fileEngine = new FileTransferEngine(this::sendFrame, transferObserver);

            InetSocketAddress initialUdpTarget = new InetSocketAddress(socket.getInetAddress(), clientUdpPort);
            int serverUdpPort = tileStreamer.start(initialUdpTarget);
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

            auditLog.log("CONNECTED", connectedPeerName,
                    "Phiên bắt đầu — Quyền: " + finalGranted.getDisplayName() + ", UDP Stream: " + serverUdpPort);
            if (observer != null) {
                observer.onStateChanged(State.CONNECTED, "Đang kết nối: " + connectedPeerName);
            }

            // Start periodic Host-to-Client PING so Host dashboard also shows accurate RTT
            Thread pingThread = new Thread(() -> hostPingLoop(socket), "DeskAnywhere-Host-Ping");
            pingThread.setDaemon(true);
            pingThread.start();

            while (running.get() && !socket.isClosed()) {
                TcpFrame frame = TcpFrame.read(in);
                if (!processClientFrame(frame)) {
                    auditLog.log("EXIT", connectedPeerName, "Client gửi lệnh EXIT kết thúc phiên");
                    break;
                }
            }
        } catch (EOFException ex) {
            auditLog.log("DISCONNECT", remoteEndpoint, "Máy điều khiển đã đóng kết nối");
        } catch (IOException ex) {
            if (running.get()) {
                auditLog.log("DISCONNECT", remoteEndpoint, "Kết thúc kết nối: " + ex.getMessage());
            }
        } finally {
            tileStreamer.stop();
            robotController.releaseAllInputs();
            if (fileEngine != null) {
                fileEngine.shutdown();
                fileEngine = null;
            }
            synchronized (sendLock) {
                activeOut = null;
            }
            activeClient = null;
            connectedPeerName = "";
            lastMeasuredRttMs = 0.0;
            closeQuietly(socket);

            if (running.get() && observer != null) {
                observer.onStateChanged(State.LISTENING, "Đang lắng nghe cổng " + listenPort);
            }
        }
    }

    private void hostPingLoop(Socket sessionSocket) {
        while (running.get() && sessionSocket == activeClient && !sessionSocket.isClosed()) {
            try {
                long nowNs = System.nanoTime();
                sendFrame(PacketType.PING, out -> out.writeLong(nowNs));
                Thread.sleep(1500);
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
