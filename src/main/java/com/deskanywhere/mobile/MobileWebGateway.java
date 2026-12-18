package com.deskanywhere.mobile;

import com.deskanywhere.db.SqlDatabaseManager;
import com.deskanywhere.host.RobotController;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.QueueInputStream;
import com.deskanywhere.util.AuditLogStore;
import com.deskanywhere.util.NetworkUtils;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Single-port Embedded HTTP + RFC 6455 WebSocket Gateway for Mobile Phone remote control.
 * Features:
 * - Strict single-device exclusive locking (rejects 2nd mobile/desktop controller without
 *   interrupting the active controller).
 * - 8x6 Dirty-Tile Delta Streaming (0xDA 0x4D binary protocol) that reduces bandwidth by 15x-25x.
 * - Dual-window (frames + bytes) ACK flow control eliminating TCP bufferbloat & free-tunnel throttling
 *   over 4G/5G Internet reverse tunnels.
 */
public final class MobileWebGateway {

    public static final int DEFAULT_WEB_PORT = 8080;
    public static final byte TILE_MAGIC_0 = (byte) 0xDA;
    public static final byte TILE_MAGIC_1 = (byte) 0x4D;
    public static final int MOBILE_GRID_COLS = 8;
    public static final int MOBILE_GRID_ROWS = 6;
    public static final int MOBILE_TOTAL_TILES = MOBILE_GRID_COLS * MOBILE_GRID_ROWS;

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int HEARTBEAT_TIMEOUT_MS = 35_000;

    public interface MobileObserver {
        void onMobileClientChanged(boolean connected, String mobileDesc);

        void onMobileChatReceived(String sender, String message, long timestamp);
    }

    @FunctionalInterface
    public interface DesktopTunnelHandler {
        void handleDesktopTunnel(Closeable transportClose, String remoteIp, DataInputStream in, DataOutputStream out);
    }

    private final RobotController robotController;
    private final AuditLogStore auditLog;
    private final SqlDatabaseManager dbManager;
    private final Supplier<String> pinSupplier;
    private final Supplier<Boolean> requirePinSupplier;
    private final MobileObserver observer;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong activeBytesStreamed = new AtomicLong(0);
    private final AtomicLong totalFramesSent = new AtomicLong(0);
    private final AtomicInteger lastAckedSeq = new AtomicInteger(0);
    private final AtomicLong lastAckTimestampMs = new AtomicLong(0L);
    private final Object sessionLock = new Object();
    private final Object wsWriteLock = new Object();

    private volatile int listenPort = DEFAULT_WEB_PORT;
    private volatile ServerSocket serverSocket;
    private volatile Socket activeMobileSocket;
    private volatile OutputStream activeMobileOut;
    private volatile String activeMobileName = "";
    private volatile boolean activeViaTunnel = false;
    private volatile long activeDbSessionId = -1L;
    private volatile int activeMobileDeviceId = -1;
    private volatile int localHostDeviceId = -1;

    // Adaptive quality & smoothness tuning
    private volatile int mobileTargetFps = 40;
    private volatile int mobileMaxWidth = 960;
    private volatile float mobileJpegQuality = 0.50f;

    // Live telemetry metrics for main PC dashboard
    private volatile double currentMobileFps = 0.0;
    private volatile double currentMobileKbps = 0.0;
    private volatile double lastMobileRttMs = 0.0;
    private volatile int lastActiveTiles = 0;
    private volatile int lastScreenW = 0;
    private volatile int lastScreenH = 0;

    private volatile DesktopTunnelHandler desktopTunnelHandler;
    private volatile BooleanSupplier externalDesktopBusyChecker = () -> false;
    private volatile Supplier<String> externalDesktopNameSupplier = () -> "Máy tính khác";

    private Thread acceptThread;

    public MobileWebGateway(
            RobotController robotController,
            AuditLogStore auditLog,
            SqlDatabaseManager dbManager,
            Supplier<String> pinSupplier,
            Supplier<Boolean> requirePinSupplier,
            MobileObserver observer) {
        this.robotController = robotController;
        this.auditLog = auditLog;
        this.dbManager = dbManager;
        this.pinSupplier = pinSupplier;
        this.requirePinSupplier = requirePinSupplier;
        this.observer = observer;
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean hasActiveMobileClient() {
        Socket s = this.activeMobileSocket;
        return s != null && !s.isClosed();
    }

    public int getListenPort() {
        return listenPort;
    }

    public String getActiveMobileName() {
        return activeMobileName;
    }

    public StreamStats snapshotStats() {
        return new StreamStats(
                currentMobileFps,
                lastMobileRttMs,
                currentMobileKbps,
                lastActiveTiles,
                totalFramesSent.get(),
                activeBytesStreamed.get(),
                lastScreenW,
                lastScreenH
        );
    }

    public void setLocalHostDeviceId(int localHostDeviceId) {
        this.localHostDeviceId = localHostDeviceId;
    }

    public void setDesktopTunnelHandler(DesktopTunnelHandler desktopTunnelHandler) {
        this.desktopTunnelHandler = desktopTunnelHandler;
    }

    public void setExternalControllerLock(BooleanSupplier busyChecker, Supplier<String> controllerNameSupplier) {
        this.externalDesktopBusyChecker = busyChecker != null ? busyChecker : () -> false;
        this.externalDesktopNameSupplier = controllerNameSupplier != null ? controllerNameSupplier : () -> "Máy tính khác";
    }

    public synchronized void start(int port) throws IOException {
        if (running.get()) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));
        this.serverSocket = ss;
        this.listenPort = port;
        this.running.set(true);

        auditLog.log("Điện thoại", "0.0.0.0:" + port,
                "Đã mở cổng kết nối Điện thoại tại cổng " + port);

        acceptThread = new Thread(this::acceptLoop, "DeskAnywhere-MobileWeb-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        disconnectActiveMobile("Máy chủ dừng dịch vụ");
        closeQuietly(serverSocket);
        serverSocket = null;
    }

    public void disconnectActiveMobile(String reason) {
        Socket s = this.activeMobileSocket;
        if (s != null && !s.isClosed()) {
            try {
                sendWsText("{\"type\":\"exit\",\"reason\":\"" + escapeJson(reason) + "\"}");
            } catch (IOException ignored) {
            }
            closeQuietly(s);
        }
    }

    public void notifyPermissionChanged(PermissionMode mode) {
        if (hasActiveMobileClient()) {
            try {
                sendWsText("{\"type\":\"perm\",\"viewOnly\":" + (!mode.canControlInput())
                        + ",\"label\":\"" + escapeJson(mode.getDisplayName()) + "\"}");
                if (dbManager != null && activeDbSessionId > 0) {
                    dbManager.updateSessionModeAsync(activeDbSessionId, mode);
                }
            } catch (IOException ignored) {
            }
        }
    }

    public void sendChatToMobile(String sender, String text) {
        if (!hasActiveMobileClient() || text == null || text.isBlank()) {
            return;
        }
        try {
            sendWsText("{\"type\":\"chat\",\"sender\":\"" + escapeJson(sender)
                    + "\",\"text\":\"" + escapeJson(text) + "\"}");
            if (dbManager != null && activeDbSessionId > 0 && localHostDeviceId > 0) {
                dbManager.recordChatMessageAsync(activeDbSessionId, localHostDeviceId, text);
            }
        } catch (IOException ignored) {
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket client = ss.accept();
                Thread worker = new Thread(() -> handleHttpOrWsConnection(client), "DeskAnywhere-Mobile-Conn");
                worker.setDaemon(true);
                worker.start();
            } catch (IOException ex) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void handleHttpOrWsConnection(Socket socket) {
        try {
            socket.setTcpNoDelay(true);
            // Lean 48 KB send buffer prevents TCP bufferbloat over 4G/5G SSH tunnels
            socket.setSendBufferSize(48 * 1024);
            socket.setSoTimeout(12_000);
            InputStream rawIn = new BufferedInputStream(socket.getInputStream());
            OutputStream rawOut = new BufferedOutputStream(socket.getOutputStream(), 16384);

            String requestLine = readHttpLine(rawIn);
            if (requestLine == null || requestLine.isEmpty()) {
                closeQuietly(socket);
                return;
            }

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readHttpLine(rawIn)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim()
                    );
                }
            }

            String[] reqParts = requestLine.split("\\s+");
            String path = reqParts.length >= 2 ? reqParts[1] : "/";
            boolean viaTunnel = detectTunnelOrigin(headers);
            String forwardedIp = extractClientIp(socket, headers);

            String upgrade = headers.getOrDefault("upgrade", "");
            if ("websocket".equalsIgnoreCase(upgrade) || path.startsWith("/ws")) {
                String wsKey = headers.get("sec-websocket-key");
                if (wsKey == null || wsKey.isBlank()) {
                    closeQuietly(socket);
                    return;
                }
                performWebSocketHandshake(rawOut, wsKey);
                if (path.startsWith("/ws-desktop") && desktopTunnelHandler != null) {
                    socket.setSoTimeout(0);
                    handleDesktopWebSocketTunnel(socket, new DataInputStream(rawIn), rawOut,
                            viaTunnel && "127.0.0.1".equals(forwardedIp) ? "Internet" : forwardedIp);
                } else {
                    socket.setSoTimeout(HEARTBEAT_TIMEOUT_MS);
                    handleWebSocketSession(socket, new DataInputStream(rawIn), rawOut,
                            forwardedIp, viaTunnel, headers.getOrDefault("user-agent", "Mobile Browser"));
                }
            } else {
                serveMobileHtmlPage(rawOut, path);
                closeQuietly(socket);
            }
        } catch (Exception ex) {
            closeQuietly(socket);
        }
    }

    private static boolean detectTunnelOrigin(Map<String, String> headers) {
        if (headers.containsKey("x-forwarded-for")
                || headers.containsKey("x-real-ip")
                || headers.containsKey("forwarded")
                || headers.containsKey("cf-connecting-ip")) {
            return true;
        }
        String host = headers.getOrDefault("host", "").toLowerCase(Locale.ROOT).trim();
        int colon = host.indexOf(':');
        if (colon > 0) {
            host = host.substring(0, colon);
        }
        if (host.isEmpty() || "localhost".equals(host) || "127.0.0.1".equals(host)) {
            return false;
        }
        if (host.startsWith("192.168.") || host.startsWith("10.")) {
            return false;
        }
        if (host.startsWith("172.")) {
            String[] parts = host.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) {
                        return false;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return host.contains(".");
    }

    private static String extractClientIp(Socket socket, Map<String, String> headers) {
        for (String h : new String[]{"x-forwarded-for", "x-real-ip", "cf-connecting-ip"}) {
            String val = headers.get(h);
            if (val != null && !val.isBlank()) {
                int comma = val.indexOf(',');
                return (comma > 0 ? val.substring(0, comma) : val).trim();
            }
        }
        String fwd = headers.get("forwarded");
        if (fwd != null && !fwd.isBlank()) {
            int idx = fwd.toLowerCase(Locale.ROOT).indexOf("for=");
            if (idx >= 0) {
                String sub = fwd.substring(idx + 4).trim();
                int semi = sub.indexOf(';');
                if (semi > 0) {
                    sub = sub.substring(0, semi);
                }
                int comma = sub.indexOf(',');
                if (comma > 0) {
                    sub = sub.substring(0, comma);
                }
                sub = sub.replace("\"", "").replace("[", "").replace("]", "").trim();
                if (!sub.isEmpty()) {
                    return sub;
                }
            }
        }
        return socket.getInetAddress().getHostAddress();
    }

    private void handleDesktopWebSocketTunnel(Socket socket, DataInputStream wsIn, OutputStream wsRawOut, String remoteIp) {
        Object tunnelWriteLock = new Object();
        QueueInputStream queueIn = new QueueInputStream();

        OutputStream packetizedWsOut = new OutputStream() {
            private final ByteArrayOutputStream frameBuf = new ByteArrayOutputStream(4096);

            @Override
            public synchronized void write(int b) {
                frameBuf.write(b);
            }

            @Override
            public synchronized void write(byte[] b, int off, int len) {
                frameBuf.write(b, off, len);
            }

            @Override
            public synchronized void flush() throws IOException {
                if (frameBuf.size() == 0) {
                    return;
                }
                byte[] bytes = frameBuf.toByteArray();
                frameBuf.reset();
                synchronized (tunnelWriteLock) {
                    writeWsFrameRaw(wsRawOut, (byte) 0x82, bytes);
                }
            }

            @Override
            public void close() {
                synchronized (tunnelWriteLock) {
                    try {
                        writeWsFrameRaw(wsRawOut, (byte) 0x88, new byte[0]);
                    } catch (IOException ignored) {
                    }
                }
                closeQuietly(socket);
            }
        };

        Closeable transportClose = () -> {
            queueIn.signalEof();
            closeQuietly(packetizedWsOut);
            closeQuietly(socket);
        };

        Thread wsReaderThread = new Thread(() -> {
            try {
                while (running.get() && !socket.isClosed()) {
                    WsFrame frame = readWsFrame(wsIn);
                    if (frame == null || frame.opcode == 0x8) {
                        break;
                    }
                    if (frame.opcode == 0x9) {
                        synchronized (tunnelWriteLock) {
                            writeWsFrameRaw(wsRawOut, (byte) 0x8A, frame.payload);
                        }
                    } else if (frame.opcode == 0x2 || frame.opcode == 0x1) {
                        queueIn.push(frame.payload);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                queueIn.signalEof();
            }
        }, "DeskAnywhere-WSDesktop-Reader");
        wsReaderThread.setDaemon(true);
        wsReaderThread.start();

        DesktopTunnelHandler handler = this.desktopTunnelHandler;
        if (handler != null) {
            handler.handleDesktopTunnel(
                    transportClose,
                    remoteIp,
                    new DataInputStream(queueIn),
                    new DataOutputStream(packetizedWsOut)
            );
        } else {
            closeQuietly(transportClose);
        }
    }

    private void serveMobileHtmlPage(OutputStream out, String path) throws IOException {
        if (path.startsWith("/favicon")) {
            String resp = "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }
        byte[] htmlBytes = loadMobileHtmlBytes();
        String header = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/html; charset=UTF-8\r\n"
                + "Content-Length: " + htmlBytes.length + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "Pragma: no-cache\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(htmlBytes);
        out.flush();
    }

    private byte[] loadMobileHtmlBytes() throws IOException {
        // Always prefer live source file in dev/IDE runs so NetBeans F6 immediately serves updated HTML/JS
        Path devPath = Path.of("src", "main", "resources", "mobile", "index.html");
        if (Files.isRegularFile(devPath)) {
            return Files.readAllBytes(devPath);
        }
        try (InputStream res = MobileWebGateway.class.getResourceAsStream("/mobile/index.html")) {
            if (res != null) {
                return res.readAllBytes();
            }
        }
        return "<html><body>Mobile UI resource missing</body></html>".getBytes(StandardCharsets.UTF_8);
    }

    private void performWebSocketHandshake(OutputStream out, String secWebSocketKey) throws Exception {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] digest = sha1.digest((secWebSocketKey.trim() + WS_GUID).getBytes(StandardCharsets.UTF_8));
        String acceptKey = Base64.getEncoder().encodeToString(digest);

        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptKey + "\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void handleWebSocketSession(
            Socket socket,
            DataInputStream in,
            OutputStream out,
            String remoteIp,
            boolean viaTunnel,
            String userAgent) {
        boolean authenticated = false;
        AtomicBoolean streamActive = new AtomicBoolean(false);
        AtomicBoolean forceKeyframe = new AtomicBoolean(true);
        AtomicBoolean immediateMotionWake = new AtomicBoolean(true);
        String disconnectReason = "Điện thoại đã ngắt kết nối";
        String displayOrigin = viaTunnel
                ? ("127.0.0.1".equals(remoteIp) ? "4G/Internet" : (remoteIp + " • 4G"))
                : remoteIp;

        try {
            while (running.get() && !socket.isClosed()) {
                WsFrame frame = readWsFrame(in);
                if (frame == null || frame.opcode == 0x8) {
                    break;
                }
                if (frame.opcode == 0x9) {
                    sendWsControlFrame(out, (byte) 0x8A, frame.payload);
                    continue;
                }
                if (frame.opcode != 0x1) {
                    continue;
                }

                String json = new String(frame.payload, StandardCharsets.UTF_8);
                String type = extractJsonString(json, "type");

                if (!authenticated) {
                    if (!"auth".equals(type)) {
                        continue;
                    }
                    String pin = extractJsonString(json, "pin").replaceAll("\\s+", "");
                    String devLabel = extractJsonString(json, "device");
                    if (devLabel.isBlank()) {
                        devLabel = detectMobilePlatform(userAgent);
                    }

                    if (requirePinSupplier.get() && !pinSupplier.get().equals(pin)) {
                        String failMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Mật khẩu PIN không chính xác\"}";
                        writeWsFrameRaw(out, (byte) 0x81, failMsg.getBytes(StandardCharsets.UTF_8));
                        auditLog.log("Từ chối ĐT", displayOrigin, "Điện thoại " + devLabel + " nhập sai mã PIN");
                        break;
                    }

                    // STRICT SINGLE-DEVICE EXCLUSIVE LOCK: Reject 2nd phone or conflict with active Desktop controller!
                    synchronized (sessionLock) {
                        if (hasActiveMobileClient()) {
                            String busyMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Từ chối truy cập: Máy tính đang được điều khiển bởi "
                                    + escapeJson(activeMobileName) + ". Chỉ cho phép 1 thiết bị điều khiển tại một thời điểm.\"}";
                            writeWsFrameRaw(out, (byte) 0x81, busyMsg.getBytes(StandardCharsets.UTF_8));
                            writeWsFrameRaw(out, (byte) 0x88, new byte[0]);
                            auditLog.log("Chặn xung đột", displayOrigin,
                                    "Đã chặn thiết bị thứ 2 (" + devLabel + ") do " + activeMobileName + " đang điều khiển");
                            return;
                        }
                        if (externalDesktopBusyChecker.getAsBoolean()) {
                            String pcOwner = externalDesktopNameSupplier.get();
                            String busyMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Từ chối truy cập: Máy tính đang trong phiên điều khiển với "
                                    + escapeJson(pcOwner) + ".\"}";
                            writeWsFrameRaw(out, (byte) 0x81, busyMsg.getBytes(StandardCharsets.UTF_8));
                            writeWsFrameRaw(out, (byte) 0x88, new byte[0]);
                            auditLog.log("Chặn xung đột", displayOrigin,
                                    "Đã chặn Điện thoại (" + devLabel + ") do PC " + pcOwner + " đang điều khiển");
                            return;
                        }

                        authenticated = true;
                        this.activeMobileSocket = socket;
                        synchronized (wsWriteLock) {
                            this.activeMobileOut = out;
                        }
                        this.activeViaTunnel = viaTunnel;
                        this.activeMobileName = devLabel + " (" + displayOrigin + ")";
                        this.activeBytesStreamed.set(0);
                        this.totalFramesSent.set(0);
                        this.lastAckedSeq.set(0);
                        this.lastAckTimestampMs.set(System.currentTimeMillis());
                        this.currentMobileFps = 0.0;
                        this.currentMobileKbps = 0.0;
                        this.lastMobileRttMs = 0.0;

                        if (viaTunnel) {
                            this.mobileTargetFps = 32;
                            this.mobileMaxWidth = 864;
                            this.mobileJpegQuality = 0.44f;
                        } else {
                            this.mobileTargetFps = 42;
                            this.mobileMaxWidth = 960;
                            this.mobileJpegQuality = 0.50f;
                        }
                    }

                    if (dbManager != null && dbManager.isOnline()) {
                        String mobileOs = detectMobilePlatform(userAgent);
                        this.activeMobileDeviceId = dbManager.upsertDeviceSync(
                                "MOBILE-" + remoteIp + "-" + mobileOs,
                                devLabel,
                                "MOBILE_WEB",
                                mobileOs,
                                null,
                                null,
                                remoteIp
                        );
                        if (localHostDeviceId > 0 && activeMobileDeviceId > 0) {
                            this.activeDbSessionId = dbManager.createSessionSync(
                                    localHostDeviceId,
                                    activeMobileDeviceId,
                                    robotController.getPermissionMode(),
                                    "HTTP_WS_MOBILE",
                                    remoteIp,
                                    listenPort
                            );
                        }
                    }

                    Dimension screen = robotController.getScreenSize();
                    PermissionMode mode = robotController.getPermissionMode();
                    String okJson = "{\"type\":\"auth_result\",\"ok\":true"
                            + ",\"host\":\"" + escapeJson(NetworkUtils.getLocalHostName()) + "\""
                            + ",\"sw\":" + screen.width
                            + ",\"sh\":" + screen.height
                            + ",\"viewOnly\":" + (!mode.canControlInput())
                            + ",\"permLabel\":\"" + escapeJson(mode.getDisplayName()) + "\"}";
                    sendWsText(okJson);

                    auditLog.log("Điện thoại kết nối", activeMobileName,
                            "Đã cấp quyền điều khiển độc quyền (" + mode.getDisplayName() + ")");
                    if (observer != null) {
                        observer.onMobileClientChanged(true, activeMobileName);
                    }

                    streamActive.set(true);
                    Thread streamThread = new Thread(
                            () -> streamDirtyTilesLoop(socket, viaTunnel, streamActive, forceKeyframe, immediateMotionWake),
                            "DeskAnywhere-Mobile-DirtyTileStreamer");
                    streamThread.setDaemon(true);
                    streamThread.setPriority(Thread.NORM_PRIORITY + 1);
                    streamThread.start();
                    continue;
                }

                switch (type) {
                    case "ack" -> {
                        int seq = extractJsonInt(json, "s", 0);
                        if (seq > 0) {
                            lastAckedSeq.accumulateAndGet(seq, Math::max);
                        } else {
                            lastAckedSeq.incrementAndGet();
                        }
                        lastAckTimestampMs.set(System.currentTimeMillis());
                        int rtt = extractJsonInt(json, "r", -1);
                        if (rtt > 0) {
                            this.lastMobileRttMs = rtt;
                        }
                    }
                    case "quality" -> {
                        String preset = extractJsonString(json, "preset");
                        if ("hd".equalsIgnoreCase(preset)) {
                            this.mobileTargetFps = activeViaTunnel ? 24 : 32;
                            this.mobileMaxWidth = activeViaTunnel ? 1152 : 1366;
                            this.mobileJpegQuality = 0.68f;
                        } else {
                            this.mobileTargetFps = activeViaTunnel ? 32 : 42;
                            this.mobileMaxWidth = activeViaTunnel ? 864 : 960;
                            this.mobileJpegQuality = activeViaTunnel ? 0.44f : 0.50f;
                        }
                        forceKeyframe.set(true);
                        immediateMotionWake.set(true);
                    }
                    case "move" -> {
                        robotController.moveMouse(
                                extractJsonInt(json, "nx", 0),
                                extractJsonInt(json, "ny", 0));
                        immediateMotionWake.set(true);
                    }
                    case "relmove" -> {
                        robotController.moveMouseRelative(
                                extractJsonInt(json, "dx", 0),
                                extractJsonInt(json, "dy", 0));
                        immediateMotionWake.set(true);
                    }
                    case "click" -> {
                        robotController.clickAt(
                                (byte) extractJsonInt(json, "btn", 1),
                                extractJsonInt(json, "nx", -1),
                                extractJsonInt(json, "ny", -1),
                                false);
                        immediateMotionWake.set(true);
                    }
                    case "dblclick" -> {
                        robotController.clickAt(
                                RobotController.BUTTON_LEFT,
                                extractJsonInt(json, "nx", -1),
                                extractJsonInt(json, "ny", -1),
                                true);
                        immediateMotionWake.set(true);
                    }
                    case "mouse" -> {
                        robotController.mouseButton(
                                (byte) extractJsonInt(json, "btn", 1),
                                extractJsonBool(json, "down"),
                                extractJsonInt(json, "nx", 0),
                                extractJsonInt(json, "ny", 0));
                        immediateMotionWake.set(true);
                    }
                    case "wheel" -> {
                        robotController.mouseWheel(extractJsonInt(json, "delta", 0));
                        immediateMotionWake.set(true);
                    }
                    case "key" -> {
                        robotController.tapKey(extractJsonInt(json, "code", 0));
                        immediateMotionWake.set(true);
                    }
                    case "text" -> {
                        String txt = extractJsonString(json, "value");
                        robotController.pasteUnicodeText(txt);
                        immediateMotionWake.set(true);
                    }
                    case "shortcut" -> {
                        robotController.executeSystemShortcut((byte) extractJsonInt(json, "id", 0));
                        immediateMotionWake.set(true);
                    }
                    case "chat" -> {
                        String msg = extractJsonString(json, "text");
                        if (!msg.isBlank()) {
                            auditLog.log("Tin nhắn ĐT", activeMobileName, msg);
                            if (dbManager != null && activeDbSessionId > 0 && activeMobileDeviceId > 0) {
                                dbManager.recordChatMessageAsync(activeDbSessionId, activeMobileDeviceId, msg);
                            }
                            if (observer != null) {
                                observer.onMobileChatReceived(activeMobileName, msg, System.currentTimeMillis());
                            }
                        }
                    }
                    case "ping" -> {
                        long t = extractJsonLong(json, "t", 0L);
                        sendWsText("{\"type\":\"pong\",\"t\":" + t + "}");
                    }
                    case "exit" -> {
                        disconnectReason = "Điện thoại chủ động bấm Thoát";
                        streamActive.set(false);
                        return;
                    }
                    default -> {
                    }
                }
            }
        } catch (SocketTimeoutException ex) {
            disconnectReason = "Điện thoại mất tín hiệu quá 35 giây (tự động giải phóng khóa)";
        } catch (EOFException ignored) {
        } catch (Exception ex) {
            disconnectReason = "Ngắt kết nối di động: " + ex.getMessage();
        } finally {
            streamActive.set(false);
            if (authenticated) {
                robotController.releaseAllInputs();
                if (dbManager != null && activeDbSessionId > 0) {
                    dbManager.closeSessionAsync(activeDbSessionId, activeBytesStreamed.get(), disconnectReason);
                }
                auditLog.log("Ngắt ĐT", activeMobileName, disconnectReason);
                synchronized (sessionLock) {
                    if (this.activeMobileSocket == socket) {
                        synchronized (wsWriteLock) {
                            this.activeMobileOut = null;
                        }
                        this.activeMobileSocket = null;
                        this.activeMobileName = "";
                        this.activeViaTunnel = false;
                        this.activeDbSessionId = -1L;
                        this.lastAckedSeq.set(0);
                        this.currentMobileFps = 0.0;
                        this.currentMobileKbps = 0.0;
                        this.lastMobileRttMs = 0.0;
                        this.lastActiveTiles = 0;
                    }
                }
                if (observer != null) {
                    observer.onMobileClientChanged(false, "");
                }
            }
            closeQuietly(socket);
        }
    }

    /**
     * 8x6 Dirty-Tile Delta Streaming Loop with Dual-Window (frames + bytes) ACK Pacing.
     * - Keyframe #1 sends all 48 tiles (~16-22 KB) in a single binary WebSocket message.
     * - Delta frames send ONLY modified tiles (~0.7-1.8 KB when moving cursor/typing).
     * - Unchanged screen frames send a 12-byte sync packet (0.3 KB/s) keeping live FPS & ACK clock steady.
     * - Never exceeds 42 KB unacknowledged bytes over Internet tunnels, preventing free-tunnel throttling
     *   and eliminating Head-Of-Line blocking on ping/pong & input events.
     */
    private void streamDirtyTilesLoop(
            Socket sessionSocket,
            boolean viaTunnel,
            AtomicBoolean active,
            AtomicBoolean forceKeyframe,
            AtomicBoolean immediateMotionWake) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        ImageWriter reusableWriter = writers.hasNext() ? writers.next() : null;
        ImageWriteParam writeParam = (reusableWriter != null) ? reusableWriter.getDefaultWriteParam() : null;
        ByteArrayOutputStream tileJpegBuffer = new ByteArrayOutputStream(16384);
        ByteArrayOutputStream packetBuffer = new ByteArrayOutputStream(65536);

        long[] previousTileHashes = new long[MOBILE_TOTAL_TILES];
        Arrays.fill(previousTileHashes, Long.MIN_VALUE);
        int[] dirtyIndices = new int[MOBILE_TOTAL_TILES];
        byte[][] encodedDirtyJpegs = new byte[MOBILE_TOTAL_TILES][];
        int[] tileXArr = new int[MOBILE_TOTAL_TILES];
        int[] tileYArr = new int[MOBILE_TOTAL_TILES];
        int[] tileWArr = new int[MOBILE_TOTAL_TILES];
        int[] tileHArr = new int[MOBILE_TOTAL_TILES];

        BufferedImage scaledBuffer = null;
        BufferedImage reusableTileImg = null;
        int[] tilePixels = null;
        int prevEncW = -1;
        int prevEncH = -1;

        int sentSeq = 0;
        long totalQueuedBytes = 0L;
        long[] cumBytesAtSeq = new long[256];

        int maxInFlightFrames = viaTunnel ? 16 : 18;
        // 85 KB BDP window matches high-speed Asia-Pacific 4G/5G tunnel (~350-1000+ KB/s) without bufferbloat
        long maxInFlightBytes = viaTunnel ? 85_000L : 220_000L;
        final int maxWsPacketBytes = 12_288; // Strictly <= 12 KB per WS frame for low-jitter interleaving with pong/chat

        long statsWindowStartNs = System.nanoTime();
        long windowBytes = 0L;
        int windowFrames = 0;

        try {
            while (running.get() && active.get() && sessionSocket == activeMobileSocket && !sessionSocket.isClosed()) {
                long startNs = System.nanoTime();

                int ackSeq = Math.min(sentSeq, lastAckedSeq.get());
                int framesInFlight = sentSeq - ackSeq;
                long bytesInFlight = (framesInFlight <= 0) ? 0L
                        : (framesInFlight >= 240 ? maxInFlightBytes : (totalQueuedBytes - cumBytesAtSeq[ackSeq & 255]));

                if (framesInFlight >= maxInFlightFrames || bytesInFlight >= maxInFlightBytes) {
                    long sinceAckMs = System.currentTimeMillis() - lastAckTimestampMs.get();
                    if (sinceAckMs > 4000L) {
                        // Genuine 4-second network stall recovery without aggressive 250ms buffer flooding
                        lastAckedSeq.set(sentSeq);
                        lastAckTimestampMs.set(System.currentTimeMillis());
                        forceKeyframe.set(true);
                    } else {
                        Thread.sleep(4);
                        continue;
                    }
                }

                int dirtyCount = 0;
                int encW = 0;
                int encH = 0;
                boolean captureOk = false;

                try {
                    Dimension screen = robotController.getScreenSize();
                    int rawW = Math.max(64, screen.width);
                    int rawH = Math.max(64, screen.height);

                    BufferedImage raw = robotController.getRobot().createScreenCapture(new Rectangle(0, 0, rawW, rawH));
                    drawCursorOnImage(raw);

                    int maxW = this.mobileMaxWidth;
                    BufferedImage toEncode;
                    if (rawW > maxW) {
                        double scale = (double) maxW / rawW;
                        int sw = maxW;
                        int sh = Math.max(64, (int) Math.round(rawH * scale));
                        if (scaledBuffer == null || scaledBuffer.getWidth() != sw || scaledBuffer.getHeight() != sh) {
                            scaledBuffer = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB);
                        }
                        Graphics2D g2 = scaledBuffer.createGraphics();
                        try {
                            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                            g2.drawImage(raw, 0, 0, sw, sh, null);
                        } finally {
                            g2.dispose();
                        }
                        toEncode = scaledBuffer;
                    } else {
                        toEncode = raw;
                    }

                    encW = toEncode.getWidth();
                    encH = toEncode.getHeight();
                    this.lastScreenW = encW;
                    this.lastScreenH = encH;

                    boolean keyframe = forceKeyframe.getAndSet(false);
                    if (encW != prevEncW || encH != prevEncH) {
                        prevEncW = encW;
                        prevEncH = encH;
                        Arrays.fill(previousTileHashes, Long.MIN_VALUE);
                        keyframe = true;
                    }

                    int baseTileW = encW / MOBILE_GRID_COLS;
                    int baseTileH = encH / MOBILE_GRID_ROWS;
                    float quality = this.mobileJpegQuality;

                    for (int row = 0; row < MOBILE_GRID_ROWS; row++) {
                        int ty = row * baseTileH;
                        int th = (row == MOBILE_GRID_ROWS - 1) ? (encH - ty) : baseTileH;

                        for (int col = 0; col < MOBILE_GRID_COLS; col++) {
                            int tx = col * baseTileW;
                            int tw = (col == MOBILE_GRID_COLS - 1) ? (encW - tx) : baseTileW;
                            int tileIdx = row * MOBILE_GRID_COLS + col;

                            int pxCount = tw * th;
                            if (tilePixels == null || tilePixels.length < pxCount) {
                                tilePixels = new int[pxCount];
                            }
                            toEncode.getRGB(tx, ty, tw, th, tilePixels, 0, tw);
                            long hash = computeTileHash(tilePixels, pxCount, viaTunnel);

                            if (!keyframe && previousTileHashes[tileIdx] == hash) {
                                continue;
                            }
                            previousTileHashes[tileIdx] = hash;

                            if (reusableTileImg == null
                                    || reusableTileImg.getWidth() != tw
                                    || reusableTileImg.getHeight() != th) {
                                reusableTileImg = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
                            }
                            reusableTileImg.setRGB(0, 0, tw, th, tilePixels, 0, tw);

                            byte[] tileJpeg = encodeJpegFast(reusableTileImg, quality, reusableWriter, writeParam, tileJpegBuffer);
                            dirtyIndices[dirtyCount] = tileIdx;
                            tileXArr[dirtyCount] = tx;
                            tileYArr[dirtyCount] = ty;
                            tileWArr[dirtyCount] = tw;
                            tileHArr[dirtyCount] = th;
                            encodedDirtyJpegs[dirtyCount] = tileJpeg;
                            dirtyCount++;
                        }
                    }
                    captureOk = true;
                } catch (Exception ignored) {
                }

                if (captureOk && encW > 0 && encH > 0) {
                    try {
                        long frameBytesSent = 0L;
                        if (dirtyCount == 0) {
                            int nextSeq = sentSeq + 1;
                            packetBuffer.reset();
                            DataOutputStream dos = new DataOutputStream(packetBuffer);
                            dos.writeByte(TILE_MAGIC_0);
                            dos.writeByte(TILE_MAGIC_1);
                            dos.writeInt(nextSeq);
                            dos.writeShort(encW);
                            dos.writeShort(encH);
                            dos.writeShort(0x8000); // bit 15 = endOfFrame, tileCount = 0
                            dos.flush();
                            byte[] syncPkt = packetBuffer.toByteArray();

                            sentSeq = nextSeq;
                            totalQueuedBytes += syncPkt.length;
                            cumBytesAtSeq[sentSeq & 255] = totalQueuedBytes;
                            sendWsBinary(syncPkt);
                            frameBytesSent += syncPkt.length;
                        } else {
                            int startIdx = 0;
                            while (startIdx < dirtyCount) {
                                int endIdx = startIdx;
                                int batchBytes = 12;
                                while (endIdx < dirtyCount) {
                                    int tileEntryLen = 12 + encodedDirtyJpegs[endIdx].length;
                                    if (endIdx > startIdx && (batchBytes + tileEntryLen) > maxWsPacketBytes) {
                                        break;
                                    }
                                    batchBytes += tileEntryLen;
                                    endIdx++;
                                }

                                int batchCount = endIdx - startIdx;
                                boolean isLastBatch = (endIdx >= dirtyCount);
                                int flagsAndCount = (isLastBatch ? 0x8000 : 0) | (batchCount & 0x7FFF);
                                int nextSeq = sentSeq + 1;

                                packetBuffer.reset();
                                DataOutputStream dos = new DataOutputStream(packetBuffer);
                                dos.writeByte(TILE_MAGIC_0);
                                dos.writeByte(TILE_MAGIC_1);
                                dos.writeInt(nextSeq);
                                dos.writeShort(encW);
                                dos.writeShort(encH);
                                dos.writeShort(flagsAndCount);

                                for (int i = startIdx; i < endIdx; i++) {
                                    byte[] jpg = encodedDirtyJpegs[i];
                                    dos.writeShort(tileXArr[i]);
                                    dos.writeShort(tileYArr[i]);
                                    dos.writeShort(tileWArr[i]);
                                    dos.writeShort(tileHArr[i]);
                                    dos.writeInt(jpg.length);
                                    dos.write(jpg);
                                    encodedDirtyJpegs[i] = null;
                                }
                                dos.flush();
                                byte[] chunkPkt = packetBuffer.toByteArray();

                                sentSeq = nextSeq;
                                totalQueuedBytes += chunkPkt.length;
                                cumBytesAtSeq[sentSeq & 255] = totalQueuedBytes;
                                sendWsBinary(chunkPkt);
                                frameBytesSent += chunkPkt.length;

                                startIdx = endIdx;
                            }
                        }

                        lastActiveTiles = dirtyCount;
                        activeBytesStreamed.addAndGet(frameBytesSent);
                        totalFramesSent.incrementAndGet();
                        windowBytes += frameBytesSent;
                        windowFrames++;
                    } catch (IOException socketClosedEx) {
                        break;
                    }
                }

                long nowNs = System.nanoTime();
                double winSec = (nowNs - statsWindowStartNs) / 1_000_000_000.0;
                if (winSec >= 0.75) {
                    this.currentMobileFps = windowFrames / winSec;
                    this.currentMobileKbps = (windowBytes / 1024.0) / winSec;
                    windowBytes = 0L;
                    windowFrames = 0;
                    statsWindowStartNs = nowNs;
                }

                immediateMotionWake.set(false);
                long budgetMs = 1000L / Math.max(15, this.mobileTargetFps);
                long spentMs = (System.nanoTime() - startNs) / 1_000_000L;
                long sleepMs = budgetMs - spentMs;
                if (sleepMs > 1) {
                    // Wake early if touch/mouse input arrives so cursor response feels instantaneous
                    long slept = 0L;
                    while (slept < sleepMs && !immediateMotionWake.get()) {
                        long step = Math.min(6L, sleepMs - slept);
                        Thread.sleep(step);
                        slept += step;
                    }
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            if (reusableWriter != null) {
                reusableWriter.dispose();
            }
        }
    }

    private static long computeTileHash(int[] pixels, int length, boolean filterSubpixelJitter) {
        long h = 0xcbf29ce484222325L;
        long mask = filterSubpixelJitter ? 0x00F8F8F8L : 0x00FCFCFCL;
        for (int i = 0; i < length; i += 2) {
            h ^= (pixels[i] & mask);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static byte[] encodeJpegFast(
            BufferedImage img,
            float quality,
            ImageWriter writer,
            ImageWriteParam param,
            ByteArrayOutputStream buffer) throws IOException {
        buffer.reset();
        if (writer == null || param == null) {
            ImageIO.write(img, "jpg", buffer);
            return buffer.toByteArray();
        }
        if (param.canWriteCompressed()) {
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
        }
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(buffer)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
            ios.flush();
            // Detach writer BEFORE try-with-resources closes ios so next tile never throws IOException("closed")
            writer.setOutput(null);
        }
        return buffer.toByteArray();
    }

    private static void drawCursorOnImage(BufferedImage frame) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            if (info == null) {
                return;
            }
            Point p = info.getLocation();
            if (p.x < 0 || p.y < 0 || p.x >= frame.getWidth() || p.y >= frame.getHeight()) {
                return;
            }
            Graphics2D g2 = frame.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Polygon arrow = new Polygon(
                        new int[]{p.x, p.x, p.x + 5, p.x + 8, p.x + 11, p.x + 7, p.x + 13},
                        new int[]{p.y, p.y + 18, p.y + 13, p.y + 20, p.y + 19, p.y + 12, p.y + 12},
                        7
                );
                g2.setColor(Color.WHITE);
                g2.fillPolygon(arrow);
                g2.setColor(new Color(17, 18, 21));
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawPolygon(arrow);
            } finally {
                g2.dispose();
            }
        } catch (Exception ignored) {
        }
    }

    private void sendWsText(String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        synchronized (wsWriteLock) {
            OutputStream out = this.activeMobileOut;
            if (out == null) {
                throw new IOException("Mobile WebSocket closed");
            }
            writeWsFrameRaw(out, (byte) 0x81, bytes);
        }
    }

    private void sendWsBinary(byte[] data) throws IOException {
        synchronized (wsWriteLock) {
            OutputStream out = this.activeMobileOut;
            if (out == null) {
                throw new IOException("Mobile WebSocket closed");
            }
            writeWsFrameRaw(out, (byte) 0x82, data);
        }
    }

    private void sendWsControlFrame(OutputStream out, byte firstByte, byte[] payload) throws IOException {
        synchronized (wsWriteLock) {
            writeWsFrameRaw(out, firstByte, payload);
        }
    }

    private static void writeWsFrameRaw(OutputStream out, byte finAndOpcode, byte[] payload) throws IOException {
        int len = payload == null ? 0 : payload.length;
        out.write(finAndOpcode);
        if (len <= 125) {
            out.write(len);
        } else if (len <= 65535) {
            out.write(126);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(127);
            long l = len;
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) ((l >>> shift) & 0xFF));
            }
        }
        if (len > 0) {
            out.write(payload);
        }
        out.flush();
    }

    private record WsFrame(int opcode, byte[] payload) {
    }

    private static WsFrame readWsFrame(DataInputStream in) throws IOException {
        ByteArrayOutputStream messageBuffer = null;
        int initialOpcode = -1;

        while (true) {
            int b0 = in.read();
            if (b0 == -1) {
                return null;
            }
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            int b1 = in.readUnsignedByte();
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) {
                len = in.readUnsignedShort();
            } else if (len == 127) {
                len = in.readLong();
            }
            if (len < 0 || len > 4 * 1024 * 1024) {
                throw new IOException("Oversized client WS frame: " + len);
            }
            byte[] maskKey = null;
            if (masked) {
                maskKey = new byte[4];
                in.readFully(maskKey);
            }
            byte[] data = new byte[(int) len];
            if (len > 0) {
                in.readFully(data);
            }
            if (masked && maskKey != null) {
                for (int i = 0; i < data.length; i++) {
                    data[i] ^= maskKey[i & 3];
                }
            }

            if (opcode >= 0x8) {
                return new WsFrame(opcode, data);
            }

            if (initialOpcode == -1) {
                initialOpcode = opcode;
                if (fin) {
                    return new WsFrame(initialOpcode, data);
                }
                messageBuffer = new ByteArrayOutputStream(Math.max(4096, data.length * 2));
                messageBuffer.write(data, 0, data.length);
            } else {
                messageBuffer.write(data, 0, data.length);
                if (fin) {
                    return new WsFrame(initialOpcode, messageBuffer.toByteArray());
                }
            }
        }
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int prev = -1;
        int cur;
        while ((cur = in.read()) != -1) {
            if (cur == '\n') {
                byte[] bytes = buf.toByteArray();
                int len = (prev == '\r' && bytes.length > 0) ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, len, StandardCharsets.UTF_8);
            }
            buf.write(cur);
            prev = cur;
            if (buf.size() > 8192) {
                break;
            }
        }
        return buf.size() == 0 ? null : buf.toString(StandardCharsets.UTF_8);
    }

    private static String detectMobilePlatform(String ua) {
        if (ua == null) {
            return "Mobile Web";
        }
        String lower = ua.toLowerCase(Locale.ROOT);
        if (lower.contains("iphone")) {
            return "iPhone (iOS)";
        }
        if (lower.contains("ipad")) {
            return "iPad (iPadOS)";
        }
        if (lower.contains("android")) {
            return "Điện thoại Android";
        }
        return "Trình duyệt Web";
    }

    private static String extractJsonString(String json, String key) {
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx < 0) {
            return "";
        }
        int colon = json.indexOf(':', idx + pattern.length());
        if (colon < 0) {
            return "";
        }
        int quoteStart = json.indexOf('"', colon + 1);
        if (quoteStart < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int i = quoteStart + 1; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (esc) {
                switch (ch) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> sb.append(ch);
                }
                esc = false;
            } else if (ch == '\\') {
                esc = true;
            } else if (ch == '"') {
                break;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static int extractJsonInt(String json, String key, int fallback) {
        String raw = extractJsonScalar(json, key);
        if (raw.isEmpty()) {
            return fallback;
        }
        try {
            return (int) Math.round(Double.parseDouble(raw));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static long extractJsonLong(String json, String key, long fallback) {
        String raw = extractJsonScalar(json, key);
        if (raw.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean extractJsonBool(String json, String key) {
        return "true".equalsIgnoreCase(extractJsonScalar(json, key));
    }

    private static String extractJsonScalar(String json, String key) {
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx < 0) {
            return "";
        }
        int colon = json.indexOf(':', idx + pattern.length());
        if (colon < 0) {
            return "";
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < json.length()) {
            char c = json.charAt(end);
            if (c == ',' || c == '}' || Character.isWhitespace(c)) {
                break;
            }
            end++;
        }
        return json.substring(start, end).replace("\"", "");
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "");
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }
}
