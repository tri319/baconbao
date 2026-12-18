package com.deskanywhere.client;

import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.network.QueueInputStream;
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
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Remote Controller session (Client - Máy điều khiển).
 * Supports TWO seamless transport modes:
 * 1. Direct LAN Mode: TCP {@link Socket} + UDP {@link ScreenTileReceiver} (ultra-low latency).
 * 2. Cross-Network Internet Mode: Encrypted TLS 1.3 WebSocket ({@code wss://<domain>/ws-desktop})
 *    allowing 2 machines on completely different Wi-Fi / 4G networks to connect without VPN or router config.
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
    private final BlockingQueue<Runnable> controlQueue = new LinkedBlockingQueue<>(512);
    private final AtomicReference<int[]> pendingMouseMove = new AtomicReference<>();

    private volatile Closeable activeTransport;
    private volatile DataOutputStream outStream;
    private volatile FileTransferEngine fileEngine;
    private volatile Thread controlDispatchThread;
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

    public static boolean isInternetTunnelAddress(String rawHost) {
        if (rawHost == null) {
            return false;
        }
        String h = rawHost.trim().toLowerCase(Locale.ROOT);
        return h.startsWith("wss://")
                || h.startsWith("ws://")
                || h.startsWith("https://")
                || h.startsWith("http://")
                || h.contains(".serveousercontent.com")
                || h.contains(".serveo.net")
                || h.contains(".lhr.life")
                || h.contains(".localhost.run")
                || h.contains(".trycloudflare.com")
                || h.contains(".ngrok")
                || h.contains(".pinggy");
    }

    public static URI resolveWebSocketDesktopUri(String rawHost) {
        String clean = rawHost.trim();
        // Strip query params if user pasted full QR link like https://xxxx.lhr.life/?pin=123456
        int qIdx = clean.indexOf('?');
        if (qIdx > 0) {
            clean = clean.substring(0, qIdx);
        }
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.startsWith("https://")) {
            clean = "wss://" + clean.substring("https://".length());
        } else if (clean.startsWith("http://")) {
            clean = "ws://" + clean.substring("http://".length());
        } else if (!clean.startsWith("wss://") && !clean.startsWith("ws://")) {
            clean = "wss://" + clean;
        }
        if (!clean.endsWith("/ws-desktop")) {
            clean = clean + "/ws-desktop";
        }
        return URI.create(clean);
    }

    public void connectAsync(String hostInput, int tcpPort, String pin, boolean requestViewOnly) {
        Thread connectThread = new Thread(() -> {
            if (isInternetTunnelAddress(hostInput)) {
                connectViaWebSocketTunnel(hostInput, pin, requestViewOnly);
            } else {
                connectViaDirectLanSocket(hostInput, tcpPort, pin, requestViewOnly);
            }
        }, "DeskAnywhere-Client-Connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    private void connectViaWebSocketTunnel(String hostInput, String pin, boolean requestViewOnly) {
        QueueInputStream queueIn = new QueueInputStream();
        try {
            URI wsUri = resolveWebSocketDesktopUri(hostInput);
            String endpointDisplay = wsUri.getHost() + (wsUri.getPort() > 0 ? (":" + wsUri.getPort()) : " (Internet)");

            HttpClient httpClient = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();

            WebSocket.Listener wsListener = new WebSocket.Listener() {
                private final ByteArrayOutputStream partial = new ByteArrayOutputStream(8192);

                @Override
                public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                    byte[] chunk = new byte[data.remaining()];
                    data.get(chunk);
                    partial.write(chunk, 0, chunk.length);
                    if (last) {
                        byte[] complete = partial.toByteArray();
                        partial.reset();
                        queueIn.push(complete);
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    queueIn.signalEof();
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    queueIn.signalEof();
                }
            };

            WebSocket ws = null;
            Exception lastConnectErr = null;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    ws = httpClient.newWebSocketBuilder()
                            .header("X-Pinggy-No-Screen", "1")
                            .connectTimeout(Duration.ofSeconds(10))
                            .buildAsync(wsUri, wsListener)
                            .join();
                    break;
                } catch (Exception ex) {
                    lastConnectErr = ex;
                    if (attempt < 3) {
                        Thread.sleep(1200);
                    }
                }
            }
            if (ws == null) {
                throw lastConnectErr != null ? lastConnectErr : new IOException("WebSocket tunnel unreachable");
            }
            final WebSocket activeWs = ws;

            OutputStream wsPacketOut = new OutputStream() {
                private final ByteArrayOutputStream buf = new ByteArrayOutputStream(4096);

                @Override
                public synchronized void write(int b) {
                    buf.write(b);
                }

                @Override
                public synchronized void write(byte[] b, int off, int len) {
                    buf.write(b, off, len);
                }

                @Override
                public synchronized void flush() throws IOException {
                    if (buf.size() == 0) {
                        return;
                    }
                    byte[] packetBytes = buf.toByteArray();
                    buf.reset();
                    try {
                        activeWs.sendBinary(ByteBuffer.wrap(packetBytes), true).join();
                    } catch (Exception ex) {
                        throw new IOException("WebSocket send failed: " + ex.getMessage(), ex);
                    }
                }

                @Override
                public void close() {
                    try {
                        activeWs.sendClose(WebSocket.NORMAL_CLOSURE, "EXIT");
                    } catch (Exception ignored) {
                    }
                }
            };

            Closeable transportClose = () -> {
                queueIn.signalEof();
                closeQuietly(wsPacketOut);
            };

            DataInputStream in = new DataInputStream(queueIn);
            DataOutputStream out = new DataOutputStream(wsPacketOut);

            completeHandshakeAndRunLoop(
                    transportClose,
                    endpointDisplay,
                    wsUri.getHost(),
                    443,
                    0, // No UDP port over Internet tunnel; uses PacketType.SCREEN_TILE over TLS WebSocket
                    pin,
                    requestViewOnly,
                    in,
                    out
            );
        } catch (Exception ex) {
            queueIn.signalEof();
            if (!connected.get()) {
                String msg = "Không thể kết nối xuyên mạng tới " + hostInput + " (" + ex.getMessage() + ")";
                auditLog.log("Lỗi kết nối", hostInput, msg);
                if (observer != null) {
                    observer.onConnectFailed(msg);
                }
            }
        }
    }

    private void connectViaDirectLanSocket(String hostIp, int tcpPort, String pin, boolean requestViewOnly) {
        Socket sock = new Socket();
        try {
            int localUdpPort = tileReceiver.openSocket();
            sock.connect(new InetSocketAddress(hostIp, tcpPort), 5000);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);
            sock.setSoTimeout(15000);

            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

            completeHandshakeAndRunLoop(
                    sock,
                    hostIp + ":" + tcpPort,
                    hostIp,
                    tcpPort,
                    localUdpPort,
                    pin,
                    requestViewOnly,
                    in,
                    out
            );
        } catch (Exception ex) {
            tileReceiver.stop();
            closeQuietly(sock);
            if (!connected.get()) {
                String msg = "Không thể kết nối tới " + hostIp + ":" + tcpPort + " (" + ex.getMessage() + ")";
                auditLog.log("Lỗi kết nối", hostIp + ":" + tcpPort, msg);
                if (observer != null) {
                    observer.onConnectFailed(msg);
                }
            }
        }
    }

    private void completeHandshakeAndRunLoop(
            Closeable transport,
            String endpointLabel,
            String hostIpOrDomain,
            int tcpPort,
            int localUdpPort,
            String pin,
            boolean requestViewOnly,
            DataInputStream in,
            DataOutputStream out) throws IOException {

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
            throw new IOException("Phản hồi bắt tay không hợp lệ từ máy đối tác");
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
            closeQuietly(transport);
            auditLog.log("Từ chối", endpointLabel, serverMessage);
            if (observer != null) {
                observer.onConnectFailed(serverMessage);
            }
            return;
        }

        if (transport instanceof Socket sock) {
            sock.setSoTimeout(0);
        }
        this.activeTransport = transport;
        synchronized (writeLock) {
            this.outStream = out;
        }
        this.remoteHostName = srvName;
        this.remoteEndpoint = endpointLabel;
        this.remoteScreenW = Math.max(1, screenW);
        this.remoteScreenH = Math.max(1, screenH);
        this.permissionMode = granted;
        this.fileEngine = new FileTransferEngine(this::sendFrame, transferObserver);
        this.controlQueue.clear();
        this.pendingMouseMove.set(null);
        this.connected.set(true);
        startControlDispatcher();

        if (localUdpPort > 0 && srvUdpPort > 0) {
            tileReceiver.sendUdpReadyPunch(hostIpOrDomain, srvUdpPort);
        }

        auditLog.log("Đã kết nối", remoteEndpoint,
                "Điều khiển máy " + srvName + " (" + screenW + "x" + screenH + ") — " + granted.getDisplayName());
        if (observer != null) {
            observer.onConnected(srvName, hostIpOrDomain, tcpPort, screenW, screenH, granted);
        }

        if (localUdpPort > 0 && srvUdpPort > 0) {
            Thread punchRetry = new Thread(() -> {
                try {
                    Thread.sleep(250);
                    if (connected.get()) {
                        tileReceiver.sendUdpReadyPunch(hostIpOrDomain, srvUdpPort);
                    }
                } catch (InterruptedException ignored) {
                }
            }, "DeskAnywhere-UDP-PunchRetry");
            punchRetry.setDaemon(true);
            punchRetry.start();
        }

        Thread pingThread = new Thread(this::pingLoop, "DeskAnywhere-Client-Ping");
        pingThread.setDaemon(true);
        pingThread.start();

        readLoop(in);
    }

    private void pingLoop() {
        while (connected.get()) {
            try {
                long sentNs = System.nanoTime();
                sendFrame(PacketType.PING, out -> out.writeLong(sentNs));
                Thread.sleep(1800);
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
                    case SCREEN_TILE -> {
                        int frameId = payload.readInt();
                        int tileIdx = payload.readUnsignedShort();
                        int tx = payload.readUnsignedShort();
                        int ty = payload.readUnsignedShort();
                        int tw = payload.readUnsignedShort();
                        int th = payload.readUnsignedShort();
                        int sw = payload.readUnsignedShort();
                        int sh = payload.readUnsignedShort();
                        int len = payload.readInt();
                        if (len > 0 && len <= TcpFrame.MAX_PAYLOAD_SIZE) {
                            byte[] jpeg = new byte[len];
                            payload.readFully(jpeg);
                            tileReceiver.acceptDirectTcpTile(frameId, tileIdx, tx, ty, tw, th, sw, sh, jpeg);
                        }
                    }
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
                        auditLog.log("Quyền hạn", remoteEndpoint, "Đối tác đổi quyền: " + updated.getDisplayName());
                        if (observer != null) {
                            observer.onPermissionChanged(updated);
                        }
                    }
                    case CHAT_MESSAGE -> {
                        String sender = payload.readUTF();
                        String msg = payload.readUTF();
                        long ts = payload.readLong();
                        auditLog.log("Tin nhắn", sender, msg);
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
                        auditLog.log("Clipboard", remoteEndpoint, "Đã nhận nội dung Copy (" + text.length() + " ký tự)");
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
            disconnectReason = "Máy đối tác đã đóng kết nối";
        } catch (IOException ex) {
            if (connected.get()) {
                disconnectReason = "Mất kết nối mạng: " + ex.getMessage();
            }
        } finally {
            teardownInternal(disconnectReason);
        }
    }

    private void startControlDispatcher() {
        Thread dispatcher = new Thread(() -> {
            while (connected.get()) {
                try {
                    flushPendingMouseMoveSync();
                    Runnable task = controlQueue.poll(12, TimeUnit.MILLISECONDS);
                    if (task != null) {
                        flushPendingMouseMoveSync();
                        task.run();
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ignored) {
                }
            }
        }, "DeskAnywhere-Client-ControlDispatcher");
        dispatcher.setDaemon(true);
        dispatcher.setPriority(Thread.NORM_PRIORITY + 1);
        this.controlDispatchThread = dispatcher;
        dispatcher.start();
    }

    private void flushPendingMouseMoveSync() {
        int[] coords = pendingMouseMove.getAndSet(null);
        if (coords != null && connected.get() && permissionMode.canControlInput()) {
            try {
                sendFrame(PacketType.MOUSE_MOVE, out -> {
                    out.writeInt(coords[0]);
                    out.writeInt(coords[1]);
                });
            } catch (IOException ignored) {
            }
        }
    }

    private void enqueueControlPacket(PacketType type, TcpFrame.PayloadWriter writer) {
        if (!connected.get()) {
            return;
        }
        controlQueue.offer(() -> {
            try {
                sendFrame(type, writer);
            } catch (IOException ignored) {
            }
        });
    }

    public void sendMouseMove(int normX, int normY) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastMouseMoveSentNs < 6_000_000L) {
            return;
        }
        lastMouseMoveSentNs = now;
        pendingMouseMove.set(new int[]{normX, normY});
        // Wake controlQueue.poll immediately if idle so cross-network mouse latency stays minimal
        if (controlQueue.isEmpty()) {
            controlQueue.offer(() -> { });
        }
    }

    public void sendMouseButton(byte button, boolean pressed, int normX, int normY) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueueControlPacket(PacketType.MOUSE_BUTTON, out -> {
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
        enqueueControlPacket(PacketType.MOUSE_WHEEL, out -> out.writeInt(wheelRotation));
    }

    public void sendKeyEvent(int keyCode, boolean pressed) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueueControlPacket(PacketType.KEY_EVENT, out -> {
            out.writeInt(keyCode);
            out.writeBoolean(pressed);
        });
    }

    public void sendSystemShortcut(byte shortcutId) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueueControlPacket(PacketType.SYSTEM_SHORTCUT, out -> out.writeByte(shortcutId));
    }

    public void sendStreamConfig(int qualityPercent, int targetFps, boolean dirtyOnly, boolean forceKeyframe) {
        if (!connected.get()) {
            return;
        }
        enqueueControlPacket(PacketType.STREAM_CONFIG, out -> {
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
        enqueueControlPacket(PacketType.CHAT_MESSAGE, out -> {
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
                enqueueControlPacket(PacketType.CLIPBOARD_TEXT, out -> out.writeUTF(text));
                auditLog.log("Clipboard", remoteEndpoint, "Đã gửi nội dung Copy (" + text.length() + " ký tự)");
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
        pendingMouseMove.set(null);
        controlQueue.clear();
        Thread disp = this.controlDispatchThread;
        this.controlDispatchThread = null;
        if (disp != null) {
            disp.interrupt();
        }
        tileReceiver.stop();
        if (fileEngine != null) {
            fileEngine.shutdown();
            fileEngine = null;
        }
        synchronized (writeLock) {
            outStream = null;
        }
        closeQuietly(activeTransport);
        activeTransport = null;

        if (wasConnected) {
            auditLog.log("Kết thúc", remoteEndpoint, reason);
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
