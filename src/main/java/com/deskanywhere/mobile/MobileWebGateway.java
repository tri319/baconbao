package com.deskanywhere.mobile;

import com.deskanywhere.db.SqlDatabaseManager;
import com.deskanywhere.host.RobotController;
import com.deskanywhere.model.PermissionMode;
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
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Single-port Embedded HTTP + RFC 6455 WebSocket Gateway allowing Mobile Phones (iOS Safari / Android Chrome)
 * on the same Wi-Fi/LAN to view the PC desktop and control mouse, trackpad, keyboard, shortcuts, and live chat.
 */
public final class MobileWebGateway {

    public static final int DEFAULT_WEB_PORT = 8080;
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    public interface MobileObserver {
        void onMobileClientChanged(boolean connected, String mobileDesc);

        void onMobileChatReceived(String sender, String message, long timestamp);
    }

    private final RobotController robotController;
    private final AuditLogStore auditLog;
    private final SqlDatabaseManager dbManager;
    private final Supplier<String> pinSupplier;
    private final Supplier<Boolean> requirePinSupplier;
    private final MobileObserver observer;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong activeBytesStreamed = new AtomicLong(0);
    private final Object wsWriteLock = new Object();

    private volatile int listenPort = DEFAULT_WEB_PORT;
    private volatile ServerSocket serverSocket;
    private volatile Socket activeMobileSocket;
    private volatile OutputStream activeMobileOut;
    private volatile String activeMobileName = "";
    private volatile long activeDbSessionId = -1L;
    private volatile int activeMobileDeviceId = -1;
    private volatile int localHostDeviceId = -1;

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

    public void setLocalHostDeviceId(int localHostDeviceId) {
        this.localHostDeviceId = localHostDeviceId;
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

        auditLog.log("MOBILE_WEB", "0.0.0.0:" + port,
                "Đã mở cổng Web/WebSocket điều khiển từ Điện thoại tại cổng " + port);

        acceptThread = new Thread(this::acceptLoop, "DeskAnywhere-MobileWeb-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        disconnectActiveMobile("Máy chủ tắt cổng Web di động");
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
            socket.setSoTimeout(10000);
            InputStream rawIn = new BufferedInputStream(socket.getInputStream());
            OutputStream rawOut = new BufferedOutputStream(socket.getOutputStream());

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

            String upgrade = headers.getOrDefault("upgrade", "");
            if ("websocket".equalsIgnoreCase(upgrade) || path.startsWith("/ws")) {
                String wsKey = headers.get("sec-websocket-key");
                if (wsKey == null || wsKey.isBlank()) {
                    closeQuietly(socket);
                    return;
                }
                socket.setSoTimeout(0);
                performWebSocketHandshake(rawOut, wsKey);
                handleWebSocketSession(socket, new DataInputStream(rawIn), rawOut, headers.getOrDefault("user-agent", "Mobile Browser"));
            } else {
                serveMobileHtmlPage(rawOut, path);
                closeQuietly(socket);
            }
        } catch (Exception ex) {
            closeQuietly(socket);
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
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(htmlBytes);
        out.flush();
    }

    private byte[] loadMobileHtmlBytes() throws IOException {
        try (InputStream res = MobileWebGateway.class.getResourceAsStream("/mobile/index.html")) {
            if (res != null) {
                return res.readAllBytes();
            }
        }
        Path devPath = Path.of("src", "main", "resources", "mobile", "index.html");
        if (Files.isRegularFile(devPath)) {
            return Files.readAllBytes(devPath);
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

    private void handleWebSocketSession(Socket socket, DataInputStream in, OutputStream out, String userAgent) {
        String remoteIp = socket.getInetAddress().getHostAddress();
        boolean authenticated = false;
        AtomicBoolean streamActive = new AtomicBoolean(false);
        Thread streamThread = null;
        String disconnectReason = "Điện thoại đã ngắt kết nối";

        try {
            while (running.get() && !socket.isClosed()) {
                WsFrame frame = readWsFrame(in);
                if (frame == null || frame.opcode == 0x8) { // Close frame
                    break;
                }
                if (frame.opcode == 0x9) { // Ping -> Pong
                    sendWsControlFrame(out, (byte) 0x8A, frame.payload);
                    continue;
                }
                if (frame.opcode != 0x1) { // Only process text JSON commands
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
                        String failMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Mã PIN không chính xác\"}";
                        writeWsFrameRaw(out, (byte) 0x81, failMsg.getBytes(StandardCharsets.UTF_8));
                        auditLog.log("MOBILE_DENY", remoteIp, "Điện thoại " + devLabel + " nhập sai mã PIN");
                        break;
                    }

                    if (hasActiveMobileClient()) {
                        disconnectActiveMobile("Phiên điện thoại mới vừa đăng nhập");
                    }

                    authenticated = true;
                    this.activeMobileSocket = socket;
                    synchronized (wsWriteLock) {
                        this.activeMobileOut = out;
                    }
                    this.activeMobileName = devLabel + " (" + remoteIp + ")";
                    this.activeBytesStreamed.set(0);

                    // Record Mobile Device & Session into 3NF SQL Server Database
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

                    auditLog.log("MOBILE_OK", activeMobileName,
                            "Điện thoại đã kết nối điều khiển qua WebSocket (" + mode.getDisplayName() + ")");
                    if (observer != null) {
                        observer.onMobileClientChanged(true, activeMobileName);
                    }

                    streamActive.set(true);
                    streamThread = new Thread(() -> streamFramesToMobileLoop(socket, streamActive),
                            "DeskAnywhere-Mobile-Streamer");
                    streamThread.setDaemon(true);
                    streamThread.start();
                    continue;
                }

                // Authenticated mobile command dispatch
                switch (type) {
                    case "move" -> robotController.moveMouse(
                            extractJsonInt(json, "nx", 0),
                            extractJsonInt(json, "ny", 0));
                    case "relmove" -> robotController.moveMouseRelative(
                            extractJsonInt(json, "dx", 0),
                            extractJsonInt(json, "dy", 0));
                    case "click" -> robotController.clickAt(
                            (byte) extractJsonInt(json, "btn", 1),
                            extractJsonInt(json, "nx", -1),
                            extractJsonInt(json, "ny", -1),
                            false);
                    case "dblclick" -> robotController.clickAt(
                            RobotController.BUTTON_LEFT,
                            extractJsonInt(json, "nx", -1),
                            extractJsonInt(json, "ny", -1),
                            true);
                    case "mouse" -> robotController.mouseButton(
                            (byte) extractJsonInt(json, "btn", 1),
                            extractJsonBool(json, "down"),
                            extractJsonInt(json, "nx", 0),
                            extractJsonInt(json, "ny", 0));
                    case "wheel" -> robotController.mouseWheel(extractJsonInt(json, "delta", 0));
                    case "key" -> robotController.tapKey(extractJsonInt(json, "code", 0));
                    case "text" -> {
                        String txt = extractJsonString(json, "value");
                        robotController.pasteUnicodeText(txt);
                    }
                    case "shortcut" -> robotController.executeSystemShortcut((byte) extractJsonInt(json, "id", 0));
                    case "chat" -> {
                        String msg = extractJsonString(json, "text");
                        if (!msg.isBlank()) {
                            auditLog.log("MOBILE_CHAT", activeMobileName, msg);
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
                        disconnectReason = "Điện thoại chủ động bấm Thoát (EXIT)";
                        streamActive.set(false);
                        return;
                    }
                    default -> {
                    }
                }
            }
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
                auditLog.log("MOBILE_END", activeMobileName, disconnectReason);
                if (this.activeMobileSocket == socket) {
                    synchronized (wsWriteLock) {
                        this.activeMobileOut = null;
                    }
                    this.activeMobileSocket = null;
                    this.activeMobileName = "";
                    this.activeDbSessionId = -1L;
                    if (observer != null) {
                        observer.onMobileClientChanged(false, "");
                    }
                }
            }
            closeQuietly(socket);
        }
    }

    private void streamFramesToMobileLoop(Socket sessionSocket, AtomicBoolean active) {
        final int maxStreamWidth = 1280;
        final float jpegQuality = 0.58f;

        while (running.get() && active.get() && sessionSocket == activeMobileSocket && !sessionSocket.isClosed()) {
            long startNs = System.nanoTime();
            try {
                Dimension screen = robotController.getScreenSize();
                BufferedImage raw = robotController.getRobot().createScreenCapture(
                        new Rectangle(0, 0, Math.max(64, screen.width), Math.max(64, screen.height)));
                drawCursorOnImage(raw);

                BufferedImage toEncode = raw;
                if (raw.getWidth() > maxStreamWidth) {
                    double scale = (double) maxStreamWidth / raw.getWidth();
                    int sw = maxStreamWidth;
                    int sh = Math.max(64, (int) Math.round(raw.getHeight() * scale));
                    BufferedImage scaled = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB);
                    Graphics2D g2 = scaled.createGraphics();
                    try {
                        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                        g2.drawImage(raw, 0, 0, sw, sh, null);
                    } finally {
                        g2.dispose();
                    }
                    toEncode = scaled;
                }

                byte[] jpeg = encodeJpeg(toEncode, jpegQuality);
                sendWsBinary(jpeg);
                activeBytesStreamed.addAndGet(jpeg.length);
            } catch (IOException ioEx) {
                break;
            } catch (Exception ignored) {
            }

            long spentMs = (System.nanoTime() - startNs) / 1_000_000L;
            long sleepMs = Math.max(12L, 66L - spentMs); // ~15 FPS mobile target
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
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

    private static byte[] encodeJpeg(BufferedImage img, float quality) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            ImageIO.write(img, "jpg", baos);
            return baos.toByteArray();
        }
        ImageWriter writer = writers.next();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(baos)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(img, null, null), param);
            ios.flush();
        } finally {
            writer.dispose();
        }
        return baos.toByteArray();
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
        int b0 = in.read();
        if (b0 == -1) {
            return null;
        }
        int opcode = b0 & 0x0F;
        int b1 = in.readUnsignedByte();
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126) {
            len = in.readUnsignedShort();
        } else if (len == 127) {
            len = in.readLong();
        }
        if (len < 0 || len > 1024 * 1024) {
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
        return new WsFrame(opcode, data);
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

    // Minimal zero-dependency JSON field extractors for flat mobile commands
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
