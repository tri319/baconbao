package com.deskanywhere.client;

import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.protocol.PacketType;
import com.deskanywhere.protocol.TcpFrame;
import com.deskanywhere.util.AuditLogStore;
import com.deskanywhere.util.NetworkUtils;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TCP + UDP Remote Controller session (Client - Máy điều khiển).
 * Connects via {@link Socket}, sends mouse/keyboard/exit commands over {@link DataOutputStream},
 * and receives real-time desktop tiles via {@link ScreenTileReceiver}.
 */
public final class ClientSession {

    public interface SessionObserver {
        void onConnected(String remoteHostName, String remoteIp, int tcpPort, int screenW, int screenH, PermissionMode grantedMode);

        void onConnectFailed(String reason);

        void onFrameUpdated(BufferedImage canvas);

        void onPermissionChanged(PermissionMode newMode);

        void onChatReceived(String sender, String message, long timestamp);

        void onClipboardReceived(String text);

        void onDisconnected(String reason);
    }

    private final AuditLogStore auditLog;
    private final SessionObserver observer;
    private final FileTransferEngine.TransferObserver transferObserver;
    private final ScreenTileReceiver tileReceiver;
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final Object writeLock = new Object();

    private volatile Socket socket;
    private volatile DataOutputStream outStream;
    private volatile FileTransferEngine fileEngine;
    private volatile PermissionMode permissionMode = PermissionMode.FULL_CONTROL;
    private volatile String remoteHostName = "";
    private volatile String remoteEndpoint = "";
    private volatile int remoteScreenW = 1920;
    private volatile int remoteScreenH = 1080;
    private volatile double rttMs = 0.0;
    private volatile long lastMouseMoveSentNs = 0L;

    public ClientSession(
            AuditLogStore auditLog,
            SessionObserver observer,
            FileTransferEngine.TransferObserver transferObserver) {
        this.auditLog = auditLog;
        this.observer = observer;
        this.transferObserver = transferObserver;
        this.tileReceiver = new ScreenTileReceiver(img -> {
            if (this.observer != null) {
                this.observer.onFrameUpdated(img);
            }
        });
    }

    public boolean isConnected() {
        return connected.get();
    }

    public PermissionMode getPermissionMode() {
        return permissionMode;
    }

    public String getRemoteHostName() {
        return remoteHostName;
    }

    public String getRemoteEndpoint() {
        return remoteEndpoint;
    }

    public int getRemoteScreenW() {
        return remoteScreenW;
    }

    public int getRemoteScreenH() {
        return remoteScreenH;
    }

    public BufferedImage getSnapshotImage() {
        return tileReceiver.getCanvasSnapshot();
    }

    public StreamStats snapshotStats() {
        return tileReceiver.snapshotStats(rttMs);
    }

    public void connectAsync(String hostIp, int tcpPort, String pin, boolean requestViewOnly) {
        Thread connectThread = new Thread(() -> connectBlocking(hostIp, tcpPort, pin, requestViewOnly),
                "DeskAnywhere-Client-Connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    private void connectBlocking(String hostIp, int tcpPort, String pin, boolean requestViewOnly) {
        Socket sock = new Socket();
        try {
            int localUdpPort = tileReceiver.openSocket();
            sock.connect(new InetSocketAddress(hostIp, tcpPort), 5000);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);
            sock.setSoTimeout(15000);

            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

            String localName = NetworkUtils.getLocalHostName();
            String cleanPin = pin == null ? "" : pin.replaceAll("\\s+", "");

            TcpFrame.write(out, PacketType.AUTH_HELLO, w -> {
                w.writeUTF(localName);
                w.writeUTF(cleanPin);
                w.writeInt(localUdpPort);
                w.writeBoolean(requestViewOnly);
            });

            TcpFrame authReply = TcpFrame.read(in);
            if (authReply.getType() != PacketType.AUTH_RESULT) {
                throw new IOException("Phản hồi bắt tay không hợp lệ từ máy chủ");
            }

            DataInputStream authIn = authReply.payloadReader();
            boolean accepted = authIn.readBoolean();
            String serverMessage = authIn.readUTF();
            String srvName = authIn.readUTF();
            int screenW = authIn.readInt();
            int screenH = authIn.readInt();
            int srvUdpPort = authIn.readInt();
            PermissionMode granted = PermissionMode.fromCode(authIn.readByte());

            if (!accepted) {
                tileReceiver.stop();
                closeQuietly(sock);
                auditLog.log("AUTH_REJECT", hostIp + ":" + tcpPort, serverMessage);
                if (observer != null) {
                    observer.onConnectFailed(serverMessage);
                }
                return;
            }

            sock.setSoTimeout(0);
            this.socket = sock;
            synchronized (writeLock) {
                this.outStream = out;
            }
            this.remoteHostName = srvName;
            this.remoteEndpoint = hostIp + ":" + tcpPort;
            this.remoteScreenW = Math.max(1, screenW);
            this.remoteScreenH = Math.max(1, screenH);
            this.permissionMode = granted;
            this.fileEngine = new FileTransferEngine(this::sendFrame, transferObserver);
            this.connected.set(true);

            // Register UDP return path immediately
            tileReceiver.sendUdpReadyPunch(hostIp, srvUdpPort);

            auditLog.log("CLIENT_OK", remoteEndpoint,
                    "Đã kết nối tới " + srvName + " (" + screenW + "x" + screenH + ") — " + granted.getDisplayName());
            if (observer != null) {
                observer.onConnected(srvName, hostIp, tcpPort, screenW, screenH, granted);
            }

            // Secondary UDP punch after 250ms to guarantee first keyframe arrival
            Thread punchRetry = new Thread(() -> {
                try {
                    Thread.sleep(250);
                    if (connected.get()) {
                        tileReceiver.sendUdpReadyPunch(hostIp, srvUdpPort);
                    }
                } catch (InterruptedException ignored) {
                }
            }, "DeskAnywhere-UDP-PunchRetry");
            punchRetry.setDaemon(true);
            punchRetry.start();

            Thread pingThread = new Thread(this::pingLoop, "DeskAnywhere-Client-Ping");
            pingThread.setDaemon(true);
            pingThread.start();

            readLoop(in);
        } catch (Exception ex) {
            tileReceiver.stop();
            closeQuietly(sock);
            if (!connected.get()) {
                String msg = "Không thể kết nối tới " + hostIp + ":" + tcpPort + " (" + ex.getMessage() + ")";
                auditLog.log("CLIENT_ERR", hostIp + ":" + tcpPort, msg);
                if (observer != null) {
                    observer.onConnectFailed(msg);
                }
            }
        }
    }

    private void pingLoop() {
        while (connected.get()) {
            try {
                long sentNs = System.nanoTime();
                sendFrame(PacketType.PING, out -> out.writeLong(sentNs));
                Thread.sleep(1500);
            } catch (Exception ex) {
                break;
            }
        }
    }

    private void readLoop(DataInputStream in) {
        String disconnectReason = "Phiên điều khiển đã kết thúc";
        try {
            while (connected.get()) {
                TcpFrame frame = TcpFrame.read(in);
                DataInputStream payload = frame.payloadReader();
                switch (frame.getType()) {
                    case PONG -> {
                        long sentNs = payload.readLong();
                        this.rttMs = Math.max(0.1, (System.nanoTime() - sentNs) / 1_000_000.0);
                    }
                    case PING -> {
                        long sentNs = payload.readLong();
                        sendFrame(PacketType.PONG, out -> out.writeLong(sentNs));
                    }
                    case PERMISSION_UPDATE -> {
                        PermissionMode updated = PermissionMode.fromCode(payload.readByte());
                        this.permissionMode = updated;
                        auditLog.log("PERMISSION", remoteEndpoint, "Máy chủ cập nhật quyền: " + updated.getDisplayName());
                        if (observer != null) {
                            observer.onPermissionChanged(updated);
                        }
                    }
                    case CHAT_MESSAGE -> {
                        String sender = payload.readUTF();
                        String msg = payload.readUTF();
                        long ts = payload.readLong();
                        auditLog.log("CHAT", sender, msg);
                        if (observer != null) {
                            observer.onChatReceived(sender, msg, ts);
                        }
                    }
                    case CLIPBOARD_TEXT -> {
                        String text = payload.readUTF();
                        try {
                            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                        } catch (Exception ignored) {
                        }
                        auditLog.log("CLIPBOARD", remoteEndpoint, "Đã nhận Clipboard từ máy chủ (" + text.length() + " ký tự)");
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
                    case EXIT -> {
                        disconnectReason = payload.readUTF();
                        connected.set(false);
                    }
                    default -> {
                    }
                }
            }
        } catch (EOFException ex) {
            disconnectReason = "Máy chủ đã đóng kết nối";
        } catch (IOException ex) {
            if (connected.get()) {
                disconnectReason = "Mất kết nối mạng: " + ex.getMessage();
            }
        } finally {
            teardownInternal(disconnectReason);
        }
    }

    public void sendMouseMove(int normX, int normY) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        long now = System.nanoTime();
        // Throttle move packets to ~120 Hz (8.3 ms) to avoid saturating TCP queue
        if (now - lastMouseMoveSentNs < 8_000_000L) {
            return;
        }
        lastMouseMoveSentNs = now;
        sendAsync(PacketType.MOUSE_MOVE, out -> {
            out.writeInt(normX);
            out.writeInt(normY);
        });
    }

    public void sendMouseButton(byte button, boolean pressed, int normX, int normY) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        sendAsync(PacketType.MOUSE_BUTTON, out -> {
            out.writeByte(button);
            out.writeBoolean(pressed);
            out.writeInt(normX);
            out.writeInt(normY);
        });
    }

    public void sendMouseWheel(int wheelRotation) {
        if (!connected.get() || !permissionMode.canControlInput() || wheelRotation == 0) {
            return;
        }
        sendAsync(PacketType.MOUSE_WHEEL, out -> out.writeInt(wheelRotation));
    }

    public void sendKeyEvent(int keyCode, boolean pressed) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        sendAsync(PacketType.KEY_EVENT, out -> {
            out.writeInt(keyCode);
            out.writeBoolean(pressed);
        });
    }

    public void sendSystemShortcut(byte shortcutId) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        sendAsync(PacketType.SYSTEM_SHORTCUT, out -> out.writeByte(shortcutId));
    }

    public void sendStreamConfig(int qualityPercent, int targetFps, boolean dirtyOnly, boolean forceKeyframe) {
        if (!connected.get()) {
            return;
        }
        sendAsync(PacketType.STREAM_CONFIG, out -> {
            out.writeInt(qualityPercent);
            out.writeInt(targetFps);
            out.writeBoolean(dirtyOnly);
            out.writeBoolean(forceKeyframe);
        });
    }

    public void sendChatMessage(String text) {
        if (!connected.get() || text == null || text.isBlank()) {
            return;
        }
        String sender = NetworkUtils.getLocalHostName() + " (Điều khiển)";
        long now = System.currentTimeMillis();
        sendAsync(PacketType.CHAT_MESSAGE, out -> {
            out.writeUTF(sender);
            out.writeUTF(text.trim());
            out.writeLong(now);
        });
    }

    public void pushLocalClipboard() {
        if (!connected.get()) {
            return;
        }
        try {
            Object data = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            if (data instanceof String text && !text.isBlank()) {
                sendAsync(PacketType.CLIPBOARD_TEXT, out -> out.writeUTF(text));
                auditLog.log("CLIPBOARD", remoteEndpoint, "Đã gửi Clipboard tới máy chủ (" + text.length() + " ký tự)");
            }
        } catch (Exception ignored) {
        }
    }

    public void sendFile(Path file) {
        FileTransferEngine engine = this.fileEngine;
        if (engine != null && connected.get()) {
            engine.sendFileAsync(file);
        }
    }

    /**
     * Explicitly sends PacketType.EXIT over DataOutputStream before closing the socket,
     * fulfilling the exact Topic 7 requirement.
     */
    public void disconnect() {
        if (!connected.get()) {
            return;
        }
        try {
            sendFrame(PacketType.EXIT, out -> out.writeUTF("Người điều khiển chủ động thoát (EXIT)"));
        } catch (IOException ignored) {
        }
        teardownInternal("Đã ngắt kết nối (EXIT)");
    }

    private void teardownInternal(String reason) {
        boolean wasConnected = connected.getAndSet(false);
        tileReceiver.stop();
        if (fileEngine != null) {
            fileEngine.shutdown();
            fileEngine = null;
        }
        synchronized (writeLock) {
            outStream = null;
        }
        closeQuietly(socket);
        socket = null;

        if (wasConnected) {
            auditLog.log("CLIENT_END", remoteEndpoint, reason);
            if (observer != null) {
                observer.onDisconnected(reason);
            }
        }
    }

    private void sendAsync(PacketType type, TcpFrame.PayloadWriter writer) {
        try {
            sendFrame(type, writer);
        } catch (IOException ignored) {
        }
    }

    private void sendFrame(PacketType type, TcpFrame.PayloadWriter writer) throws IOException {
        synchronized (writeLock) {
            DataOutputStream out = this.outStream;
            if (out == null) {
                throw new IOException("Client stream closed");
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
