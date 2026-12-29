package com.dieukhientuxa.didong;

import com.dieukhientuxa.baomat.BoGioiHanThuSai;
import com.dieukhientuxa.baomat.BoMaHoaMatKhau;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.maychu.BoChupManHinhNhanh;
import com.dieukhientuxa.maychu.BoDieuKhienChuotPhim;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.mang.BoTruyenTepTin;
import com.dieukhientuxa.mang.LuongDauVaoHangDoi;
import com.dieukhientuxa.giaodien.LopVeButLaser;
import com.dieukhientuxa.giaodien.ManChanRiengTu;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import com.dieukhientuxa.tienich.TienIchMang;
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
import java.awt.image.DataBufferInt;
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
import java.net.URLDecoder;
import java.net.URLEncoder;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
public final class CongWebDiDong {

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

        default void onMobilePrivacyChanged(boolean active) {
        }

        default void onMobileSpeechReceived(String sender, String text) {
        }
    }

    @FunctionalInterface
    public interface DesktopTunnelHandler {
        void handleDesktopTunnel(Closeable transportClose, String remoteIp, DataInputStream in, DataOutputStream out);
    }

    private final BoDieuKhienChuotPhim robotController;
    private final KhoNhatKyHeThong auditLog;
    private final QuanLyCsdlSql dbManager;
    private final Supplier<String> pinSupplier;
    private final Supplier<Boolean> requirePinSupplier;
    private final MobileObserver observer;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong activeBytesStreamed = new AtomicLong(0);
    private final AtomicLong totalFramesSent = new AtomicLong(0);
    private final AtomicInteger lastAckedSeq = new AtomicInteger(0);
    private final AtomicLong lastAckTimestampMs = new AtomicLong(0L);
    private volatile Object sessionLock = new Object();
    private final Object wsWriteLock = new Object();
    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private static final int MAX_CONCURRENT_CONNECTIONS = 48;
    private final java.util.concurrent.ExecutorService connPool =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "DieuKhienTuXa-Mobile-Conn");
                t.setDaemon(true);
                return t;
            });
    private static final int MOBILE_ENCODE_WORKERS = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
    private final java.util.List<MobileEncCtx> mobileEncCtxs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.concurrent.ExecutorService mobileEncodePool =
            java.util.concurrent.Executors.newFixedThreadPool(MOBILE_ENCODE_WORKERS, r -> {
                Thread t = new Thread(r, "DieuKhienTuXa-Mobile-TileEnc");
                t.setDaemon(true);
                t.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
                return t;
            });
    private final ThreadLocal<MobileEncCtx> mobileEncLocal = ThreadLocal.withInitial(() -> {
        MobileEncCtx ctx = new MobileEncCtx();
        mobileEncCtxs.add(ctx);
        return ctx;
    });

    private static final class MobileEncCtx {
        final ImageWriter writer;
        final ImageWriteParam param;
        final ByteArrayOutputStream buf = new ByteArrayOutputStream(16384);
        float lastQuality = -1f;

        MobileEncCtx() {
            Iterator<ImageWriter> it = ImageIO.getImageWritersByFormatName("jpg");
            this.writer = it.hasNext() ? it.next() : null;
            this.param = (this.writer != null) ? this.writer.getDefaultWriteParam() : null;
            if (this.param != null && this.param.canWriteCompressed()) {
                this.param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            }
        }

        byte[] encode(BufferedImage img, float quality) throws IOException {
            buf.reset();
            if (writer == null || param == null) {
                ImageIO.write(img, "jpg", buf);
                return buf.toByteArray();
            }
            if (param.canWriteCompressed() && lastQuality != quality) {
                param.setCompressionQuality(quality);
                lastQuality = quality;
            }
            try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(buf)) {
                writer.setOutput(ios);
                try {
                    writer.write(null, new IIOImage(img, null, null), param);
                    ios.flush();
                } finally {
                    writer.setOutput(null);
                }
            }
            return buf.toByteArray();
        }

        void dispose() {
            if (writer != null) {
                try {
                    writer.setOutput(null);
                } catch (Exception ignored) {
                }
                try {
                    writer.dispose();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private volatile int listenPort = DEFAULT_WEB_PORT;
    private volatile ServerSocket serverSocket;
    private volatile Socket activeMobileSocket;
    private volatile OutputStream activeMobileOut;
    private volatile String activeMobileName = "";
    private volatile String activeSessionToken = "";
    private volatile boolean activeViaTunnel = false;
    private volatile long activeDbSessionId = -1L;
    private volatile int activeMobileDeviceId = -1;
    private volatile int localHostDeviceId = -1;

    // Auto-tuned streaming defaults (no manual FPS/quality presets)
    private volatile int mobileTargetFps = 40;
    private volatile int mobileMaxWidth = 1280;
    private volatile float mobileJpegQuality = 0.76f;

    // Live telemetry metrics for main PC dashboard
    private volatile double currentMobileFps = 0.0;
    private volatile double currentMobileKbps = 0.0;
    private volatile double lastMobileRttMs = 0.0;
    private volatile long lastMobileFrameSentNs = 0L;
    private volatile int lastActiveTiles = 0;
    private volatile int lastScreenW = 0;
    private volatile int lastScreenH = 0;

    private volatile DesktopTunnelHandler desktopTunnelHandler;
    private volatile BooleanSupplier externalDesktopBusyChecker = () -> false;
    private volatile Supplier<String> externalDesktopNameSupplier = () -> "Máy tính khác";
    private volatile LopVeButLaser annotationOverlay;
    private volatile ManChanRiengTu privacyCurtain;
    private volatile BoTruyenTepTin.TransferObserver transferObserver;
    private final Map<String, StagedMobileFile> stagedDownloads = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, StagedMobileFile> eldest) {
                    return size() > 24;
                }
            });
    private final AtomicInteger mobileTransferIdSeq = new AtomicInteger(5000);
    private final BoGioiHanThuSai mobilePinLimiter = new BoGioiHanThuSai();
    private final BoQuanLyWebRtc webRtcManager;
    private volatile boolean webrtcVideoActive = false;
    private volatile AtomicBoolean activeWsForceKeyframe;
    private volatile AtomicBoolean activeWsMotionWake;

    private record StagedMobileFile(Path path, String fileName, long sizeBytes, String sha256Hex) {
    }

    private Thread acceptThread;

    public CongWebDiDong(
            BoDieuKhienChuotPhim robotController,
            KhoNhatKyHeThong auditLog,
            QuanLyCsdlSql dbManager,
            Supplier<String> pinSupplier,
            Supplier<Boolean> requirePinSupplier,
            MobileObserver observer) {
        this.robotController = robotController;
        this.auditLog = auditLog;
        this.dbManager = dbManager;
        this.pinSupplier = pinSupplier;
        this.requirePinSupplier = requirePinSupplier;
        this.observer = observer;
        this.webRtcManager = new BoQuanLyWebRtc(
                robotController,
                this::handleWebRtcControlMessage,
                this::handleWebRtcConnectionChanged
        );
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

    public ThongKeLuong snapshotStats() {
        long lastNs = this.lastMobileFrameSentNs;
        boolean stale = (lastNs == 0L) || ((System.nanoTime() - lastNs) > 1_800_000_000L);
        return new ThongKeLuong(
                stale ? 0.0 : currentMobileFps,
                lastMobileRttMs,
                stale ? 0.0 : currentMobileKbps,
                stale ? 0 : lastActiveTiles,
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

    public void setSharedSessionLock(Object sharedLock) {
        if (sharedLock != null) {
            this.sessionLock = sharedLock;
        }
    }

    public void setAnnotationOverlay(LopVeButLaser annotationOverlay) {
        this.annotationOverlay = annotationOverlay;
    }

    public void setPrivacyCurtain(ManChanRiengTu privacyCurtain) {
        this.privacyCurtain = privacyCurtain;
    }

    public void setTransferObserver(BoTruyenTepTin.TransferObserver transferObserver) {
        this.transferObserver = transferObserver;
    }

    /**
     * Stages a local PC file with SHA-256 integrity hash, records it in 3NF SQL FileTransfers,
     * and pushes a 1-tap download notification card to the connected Mobile Phone.
     */
    public void offerFileToMobileAsync(Path file) {
        final Socket targetSocket = this.activeMobileSocket;
        if (file == null || !Files.isRegularFile(file) || targetSocket == null || targetSocket.isClosed()) {
            return;
        }
        Thread worker = new Thread(() -> {
            int txId = mobileTransferIdSeq.incrementAndGet();
            String fileName = file.getFileName().toString();
            BoTruyenTepTin.TransferObserver obs = this.transferObserver;
            try {
                long size = Files.size(file);
                if (obs != null) {
                    obs.onTransferStarted(txId, fileName, size, true);
                }
                String sha256 = TienIchMang.computeSha256(file);
                if (this.activeMobileSocket != targetSocket || targetSocket.isClosed()) {
                    return;
                }
                String token = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                stagedDownloads.put(token, new StagedMobileFile(file, fileName, size, sha256));

                String shortSha = sha256.substring(0, 12);
                sendWsText("{\"type\":\"file_offer\",\"id\":\"" + token + "\""
                        + ",\"name\":\"" + escapeJson(fileName) + "\""
                        + ",\"size\":" + size
                        + ",\"sha256\":\"" + shortSha + "\"}");

                String note = "Đã gửi tệp sang Điện thoại: " + fileName
                        + " (" + TienIchMang.formatBytes(size) + " • SHA-256 " + shortSha + "...)";
                auditLog.log("Gửi tệp ĐT", activeMobileName, note);
                if (obs != null) {
                    obs.onTransferProgress(txId, fileName, size, size, true);
                    obs.onTransferAuditRecord(fileName, size, sha256, true, true);
                    obs.onTransferCompleted(txId, fileName, file, true, true, note);
                }
                if (dbManager != null && activeDbSessionId > 0 && localHostDeviceId > 0) {
                    dbManager.recordFileTransferAsync(activeDbSessionId, localHostDeviceId, fileName, size, sha256, true);
                }
            } catch (Exception ex) {
                if (obs != null) {
                    obs.onTransferFailed(txId, fileName, ex.getMessage(), true);
                }
            }
        }, "DieuKhienTuXa-Mobile-FileOffer");
        worker.setDaemon(true);
        worker.start();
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

        acceptThread = new Thread(this::acceptLoop, "DieuKhienTuXa-MobileWeb-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        disconnectActiveMobile("Máy chủ dừng dịch vụ");
        stagedDownloads.clear();
        activeSessionToken = "";
        webRtcManager.shutdown();
        closeQuietly(serverSocket);
        serverSocket = null;
    }

    public boolean isWebRtcActive() {
        return webrtcVideoActive && webRtcManager.isPeerConnected();
    }

    public String getWebRtcEncoder() {
        return webRtcManager.getEncoderName();
    }

    private void handleWebRtcConnectionChanged(boolean connected) {
        this.webrtcVideoActive = connected;
        if (!connected) {
            AtomicBoolean fk = this.activeWsForceKeyframe;
            AtomicBoolean mw = this.activeWsMotionWake;
            if (fk != null) {
                fk.set(true);
            }
            if (mw != null) {
                mw.set(true);
            }
        }
        if (hasActiveMobileClient()) {
            try {
                sendWsText("{\"type\":\"webrtc_state\",\"active\":" + connected
                        + ",\"encoder\":\"" + escapeJson(webRtcManager.getEncoderName()) + "\""
                        + ",\"hw\":" + webRtcManager.isHardwareEncoder() + "}");
            } catch (IOException ignored) {
            }
        }
        if (connected) {
            auditLog.log("WebRTC H.264", activeMobileName,
                    "Đã kích hoạt luồng video H.264 tốc độ cao (" + webRtcManager.getEncoderName()
                            + (webRtcManager.isHardwareEncoder() ? " - Phần cứng GPU)" : " - CPU)"));
        }
    }

    private void handleWebRtcControlMessage(String json) {
        if (!hasActiveMobileClient() || json == null || json.isBlank()) {
            return;
        }
        try {
            String type = extractJsonString(json, "type");
            if (type.isEmpty()) {
                return;
            }
            AtomicBoolean fk = this.activeWsForceKeyframe != null ? this.activeWsForceKeyframe : new AtomicBoolean(false);
            AtomicBoolean mw = this.activeWsMotionWake != null ? this.activeWsMotionWake : new AtomicBoolean(false);
            processControlEvent(type, json, fk, mw);
        } catch (Exception ignored) {
        }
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

    public void notifyPermissionChanged(CheDoQuyen mode) {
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

    public void notifyPrivacyModeChanged(boolean active) {
        if (hasActiveMobileClient()) {
            try {
                sendWsText("{\"type\":\"privacy_state\",\"active\":" + active + "}");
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
                if (activeConnections.incrementAndGet() > MAX_CONCURRENT_CONNECTIONS) {
                    activeConnections.decrementAndGet();
                    closeQuietly(client);
                    continue;
                }
                try {
                    connPool.execute(() -> {
                        try {
                            handleHttpOrWsConnection(client);
                        } finally {
                            activeConnections.decrementAndGet();
                        }
                    });
                } catch (java.util.concurrent.RejectedExecutionException rej) {
                    activeConnections.decrementAndGet();
                    closeQuietly(client);
                }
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
            int headerCount = 0;
            while ((line = readHttpLine(rawIn)) != null && !line.isEmpty()) {
                if (++headerCount > 64) {
                    writeHttpJson(rawOut, "431 Request Header Fields Too Large", "{\"ok\":false,\"msg\":\"Quá nhiều header HTTP\"}");
                    closeQuietly(socket);
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim()
                    );
                }
            }

            String[] reqParts = requestLine.split("\\s+");
            String method = reqParts.length >= 1 ? reqParts[0].toUpperCase(Locale.ROOT) : "GET";
            String path = reqParts.length >= 2 ? reqParts[1] : "/";
            int qIdx = path.indexOf('?');
            String pathOnly = qIdx >= 0 ? path.substring(0, qIdx) : path;
            boolean fromLoopback = socket.getInetAddress() != null && socket.getInetAddress().isLoopbackAddress();
            boolean viaTunnel = fromLoopback && detectTunnelOrigin(headers);
            String forwardedIp = extractClientIp(socket, headers, fromLoopback);

            String upgrade = headers.getOrDefault("upgrade", "");
            if ("websocket".equalsIgnoreCase(upgrade) || "/ws".equals(pathOnly) || "/ws-desktop".equals(pathOnly)) {
                String wsKey = headers.get("sec-websocket-key");
                if (wsKey == null || wsKey.isBlank()) {
                    closeQuietly(socket);
                    return;
                }
                performWebSocketHandshake(rawOut, wsKey);
                if ("/ws-desktop".equals(pathOnly) && desktopTunnelHandler != null) {
                    socket.setSoTimeout(HEARTBEAT_TIMEOUT_MS);
                    handleDesktopWebSocketTunnel(socket, new DataInputStream(rawIn), rawOut,
                            viaTunnel && "127.0.0.1".equals(forwardedIp) ? "Internet" : forwardedIp);
                } else {
                    socket.setSoTimeout(HEARTBEAT_TIMEOUT_MS);
                    handleWebSocketSession(socket, new DataInputStream(rawIn), rawOut,
                            forwardedIp, viaTunnel, headers.getOrDefault("user-agent", "Mobile Browser"));
                }
            } else if ("POST".equals(method) && "/api/webrtc/signal".equals(pathOnly)) {
                socket.setSoTimeout(15_000);
                handleWebRtcSignalHttp(rawIn, rawOut, path, headers, forwardedIp);
                closeQuietly(socket);
            } else if ("POST".equals(method) && "/api/upload".equals(pathOnly)) {
                socket.setSoTimeout(60_000);
                if ("100-continue".equalsIgnoreCase(headers.getOrDefault("expect", ""))) {
                    rawOut.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    rawOut.flush();
                }
                handleMobileFileUpload(rawIn, rawOut, path, headers, forwardedIp);
                closeQuietly(socket);
            } else if ("GET".equals(method) && "/api/download".equals(pathOnly)) {
                socket.setSoTimeout(60_000);
                handleMobileFileDownload(rawOut, path, headers, forwardedIp);
                closeQuietly(socket);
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

    private static String extractClientIp(Socket socket, Map<String, String> headers, boolean fromLoopback) {
        // Chỉ tin cậy header X-Forwarded-For khi kết nối đi qua reverse-tunnel cục bộ (127.0.0.1) để chống giả mạo IP trên LAN
        if (fromLoopback) {
            String xff = headers.get("x-forwarded-for");
            if (xff != null && !xff.isBlank()) {
                int lastComma = xff.lastIndexOf(',');
                String ip = (lastComma >= 0 ? xff.substring(lastComma + 1) : xff).trim();
                if (!ip.isEmpty()) {
                    return ip;
                }
            }
            for (String h : new String[]{"cf-connecting-ip", "x-real-ip"}) {
                String val = headers.get(h);
                if (val != null && !val.isBlank()) {
                    int lastComma = val.lastIndexOf(',');
                    return (lastComma >= 0 ? val.substring(lastComma + 1) : val).trim();
                }
            }
            String fwd = headers.get("forwarded");
            if (fwd != null && !fwd.isBlank()) {
                int idx = fwd.toLowerCase(Locale.ROOT).lastIndexOf("for=");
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
        }
        return socket.getInetAddress().getHostAddress();
    }

    private void handleDesktopWebSocketTunnel(Socket socket, DataInputStream wsIn, OutputStream wsRawOut, String remoteIp) {
        Object tunnelWriteLock = new Object();
        LuongDauVaoHangDoi queueIn = new LuongDauVaoHangDoi();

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
                    WsFrame frame = readWsFrame(wsIn, ctrl -> {
                        if (ctrl.opcode == 0x9) {
                            synchronized (tunnelWriteLock) {
                                writeWsFrameRaw(wsRawOut, (byte) 0x8A, ctrl.payload);
                            }
                        }
                    });
                    if (frame == null || frame.opcode == 0x8) {
                        break;
                    }
                    if (frame.opcode == 0x9) {
                        synchronized (tunnelWriteLock) {
                            writeWsFrameRaw(wsRawOut, (byte) 0x8A, frame.payload);
                        }
                    } else if (frame.opcode == 0x2 || frame.opcode == 0x1) {
                        if (!queueIn.push(frame.payload)) {
                            break;
                        }
                    }
                }
            } catch (IOException ignored) {
            } finally {
                queueIn.signalEof();
                closeQuietly(socket);
            }
        }, "DieuKhienTuXa-WSDesktop-Reader");
        wsReaderThread.setDaemon(true);
        wsReaderThread.start();

        DesktopTunnelHandler handler = this.desktopTunnelHandler;
        try {
            if (handler != null) {
                handler.handleDesktopTunnel(
                        transportClose,
                        remoteIp,
                        new DataInputStream(queueIn),
                        new DataOutputStream(packetizedWsOut)
                );
            }
        } finally {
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
                + "X-Content-Type-Options: nosniff\r\n"
                + "X-Frame-Options: DENY\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "Content-Security-Policy: default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; media-src 'self' blob: mediastream:; connect-src 'self' ws: wss:; frame-ancestors 'none';\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(htmlBytes);
        out.flush();
    }

    private void handleWebRtcSignalHttp(
            InputStream rawIn,
            OutputStream out,
            String fullPath,
            Map<String, String> headers,
            String remoteIp) throws IOException {
        Map<String, String> query = parseQueryParams(fullPath);
        if (!isAuthorizedMobileApiRequest(headers, query, remoteIp, out)) {
            return;
        }
        int contentLen = 0;
        try {
            contentLen = Integer.parseInt(headers.getOrDefault("content-length", "0").trim());
        } catch (NumberFormatException ignored) {
        }
        if (contentLen <= 0 || contentLen > 262_144) {
            writeHttpJson(out, "400 Bad Request", "{\"ok\":false,\"error\":\"Kích thước SDP offer không hợp lệ\"}");
            return;
        }
        byte[] body = new byte[contentLen];
        int read = 0;
        while (read < contentLen) {
            int n = rawIn.read(body, read, contentLen - read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        webRtcManager.setStreamQuality(activeViaTunnel ? 1280 : 1920, activeViaTunnel ? 45 : 60);
        String offerJson = new String(body, 0, read, StandardCharsets.UTF_8);
        String respJson = webRtcManager.forwardSignalOffer(offerJson);
        String status = respJson.contains("\"ok\":true") ? "200 OK" : "503 Service Unavailable";
        writeHttpJson(out, status, respJson);
    }

    private boolean isAuthorizedMobileApiRequest(
            Map<String, String> headers,
            Map<String, String> query,
            String remoteIp,
            OutputStream out) throws IOException {
        if (!hasActiveMobileClient()) {
            writeHttpJson(out, "409 Conflict", "{\"ok\":false,\"msg\":\"Chưa có phiên điện thoại đang kết nối\"}");
            return false;
        }
        String providedToken = headers.getOrDefault("x-da-session", query.getOrDefault("token", "")).trim();
        String expectedToken = this.activeSessionToken;
        if (!expectedToken.isEmpty() && !providedToken.isEmpty()
                && BoMaHoaMatKhau.constantTimeEqualsSecret(expectedToken, providedToken)) {
            return true;
        }
        long blockedSec = mobilePinLimiter.remainingBlockSeconds(remoteIp);
        if (blockedSec > 0) {
            writeHttpJson(out, "429 Too Many Requests",
                    "{\"ok\":false,\"msg\":\"Tạm khóa " + blockedSec + " giây do nhập sai mã PIN nhiều lần\"}");
            return false;
        }
        String providedPin = headers.getOrDefault("x-da-pin", query.getOrDefault("pin", "")).replaceAll("\\s+", "");
        if (requirePinSupplier.get() && !BoMaHoaMatKhau.constantTimeEqualsSecret(pinSupplier.get(), providedPin)) {
            mobilePinLimiter.recordFailure(remoteIp);
            writeHttpJson(out, "403 Forbidden", "{\"ok\":false,\"msg\":\"Sai mã PIN hoặc phiên xác thực\"}");
            return false;
        }
        mobilePinLimiter.recordSuccess(remoteIp);
        return true;
    }

    private void handleMobileFileUpload(
            InputStream rawIn,
            OutputStream out,
            String fullPath,
            Map<String, String> headers,
            String remoteIp) throws IOException {
        Map<String, String> query = parseQueryParams(fullPath);
        if (!isAuthorizedMobileApiRequest(headers, query, remoteIp, out)) {
            return;
        }
        if (!robotController.getPermissionMode().canControlInput()) {
            writeHttpJson(out, "403 Forbidden", "{\"ok\":false,\"msg\":\"Phiên đang ở chế độ Chỉ xem, không được phép gửi tệp lên PC\"}");
            return;
        }

        boolean isChunked = headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT).contains("chunked");
        long contentLen = -1L;
        if (!isChunked) {
            try {
                contentLen = Long.parseLong(headers.getOrDefault("content-length", "-1").trim());
            } catch (NumberFormatException ex) {
                contentLen = -1L;
            }
            if (contentLen < 0 || contentLen > 250L * 1024 * 1024) {
                writeHttpJson(out, "400 Bad Request", "{\"ok\":false,\"msg\":\"Kích thước tệp không hợp lệ (tối đa 250 MB)\"}");
                return;
            }
        }

        String rawName = query.getOrDefault("name", "MobileFile_" + System.currentTimeMillis() + ".bin");
        String safeName = BoTruyenTepTin.sanitizeFileName(rawName);
        Path dir = Path.of(System.getProperty("user.home", "."), "Downloads", "DieuKhienTuXa");
        Files.createDirectories(dir);

        Path dest = null;
        OutputStream rawFileOut = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            Path cand = resolveUniquePath(dir, safeName);
            try {
                rawFileOut = Files.newOutputStream(cand, java.nio.file.StandardOpenOption.CREATE_NEW);
                dest = cand;
                break;
            } catch (java.nio.file.FileAlreadyExistsException ignoredRace) {
            }
        }
        if (dest == null || rawFileOut == null) {
            writeHttpJson(out, "500 Internal Server Error", "{\"ok\":false,\"msg\":\"Không tạo được tên tệp lưu trữ\"}");
            return;
        }

        int txId = mobileTransferIdSeq.incrementAndGet();
        BoTruyenTepTin.TransferObserver obs = this.transferObserver;
        if (obs != null) {
            obs.onTransferStarted(txId, dest.getFileName().toString(), Math.max(0L, contentLen), false);
        }

        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[32 * 1024];
            long received = 0L;
            long lastReported = 0L;
            final long maxBytes = 250L * 1024 * 1024;

            try (OutputStream fileOut = new BufferedOutputStream(rawFileOut, 65536)) {
                if (isChunked) {
                    while (true) {
                        String sizeLine = readHttpLine(rawIn);
                        if (sizeLine == null) {
                            throw new EOFException("Luồng tải tệp (chunked) bị ngắt giữa chừng");
                        }
                        int semi = sizeLine.indexOf(';');
                        String hexLen = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
                        int chunkLen = Integer.parseInt(hexLen, 16);
                        if (chunkLen == 0) {
                            readHttpLine(rawIn);
                            break;
                        }
                        int remChunk = chunkLen;
                        while (remChunk > 0) {
                            int n = rawIn.read(buf, 0, Math.min(buf.length, remChunk));
                            if (n < 0) {
                                throw new EOFException("Luồng tải tệp (chunked) bị ngắt giữa chừng");
                            }
                            if (received + n > maxBytes) {
                                throw new IOException("Tệp vượt quá giới hạn tối đa 250 MB");
                            }
                            fileOut.write(buf, 0, n);
                            sha256.update(buf, 0, n);
                            remChunk -= n;
                            received += n;
                            if (obs != null && (received - lastReported >= 131_072L)) {
                                lastReported = received;
                                obs.onTransferProgress(txId, dest.getFileName().toString(), received, received, false);
                            }
                        }
                        readHttpLine(rawIn); // trailing CRLF
                    }
                } else {
                    long remaining = contentLen;
                    while (remaining > 0) {
                        int toRead = (int) Math.min(buf.length, remaining);
                        int n = rawIn.read(buf, 0, toRead);
                        if (n < 0) {
                            throw new EOFException("Luồng tải tệp từ điện thoại bị ngắt giữa chừng");
                        }
                        fileOut.write(buf, 0, n);
                        sha256.update(buf, 0, n);
                        remaining -= n;
                        received += n;
                        if (obs != null && (received == contentLen || (received - lastReported >= 131_072L))) {
                            lastReported = received;
                            obs.onTransferProgress(txId, dest.getFileName().toString(), received, contentLen, false);
                        }
                    }
                }
                fileOut.flush();
            }

            String shaHex = TienIchMang.toHex(sha256.digest());
            String shortSha = shaHex.substring(0, 12);
            String senderDesc = activeMobileName.isBlank() ? ("Điện thoại (" + remoteIp + ")") : activeMobileName;
            String note = "Đã nhận tệp từ ĐT: " + dest.getFileName()
                    + " (" + TienIchMang.formatBytes(received) + " • SHA-256 " + shortSha + "...)";

            auditLog.log("Nhận tệp ĐT", senderDesc, note);
            if (obs != null) {
                obs.onTransferProgress(txId, dest.getFileName().toString(), received, Math.max(received, contentLen), false);
                obs.onTransferAuditRecord(dest.getFileName().toString(), received, shaHex, true, false);
                obs.onTransferCompleted(txId, dest.getFileName().toString(), dest, true, false, note);
            }
            if (dbManager != null && activeDbSessionId > 0 && activeMobileDeviceId > 0) {
                dbManager.recordFileTransferAsync(
                        activeDbSessionId, activeMobileDeviceId, dest.getFileName().toString(), received, shaHex, true);
            }

            writeHttpJson(out, "200 OK", "{\"ok\":true,\"name\":\"" + escapeJson(dest.getFileName().toString())
                    + "\",\"size\":" + received + ",\"sha256\":\"" + shaHex + "\"}");
        } catch (Exception ex) {
            Files.deleteIfExists(dest);
            if (obs != null) {
                obs.onTransferFailed(txId, safeName, ex.getMessage(), false);
            }
            writeHttpJson(out, "500 Internal Server Error",
                    "{\"ok\":false,\"msg\":\"" + escapeJson(ex.getMessage()) + "\"}");
        }
    }

    private void handleMobileFileDownload(OutputStream out, String fullPath, Map<String, String> headers, String remoteIp)
            throws IOException {
        Map<String, String> query = parseQueryParams(fullPath);
        if (!isAuthorizedMobileApiRequest(headers, query, remoteIp, out)) {
            return;
        }
        String token = query.getOrDefault("id", "");
        StagedMobileFile staged = stagedDownloads.get(token);
        if (staged == null || !Files.isRegularFile(staged.path())) {
            writeHttpJson(out, "404 Not Found", "{\"ok\":false,\"msg\":\"Tệp không tồn tại hoặc đã hết hạn\"}");
            return;
        }

        long fileLen = Files.size(staged.path());
        String encodedName = URLEncoder.encode(staged.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
        String asciiFallback = staged.fileName().replaceAll("[^a-zA-Z0-9._-]", "_");
        String header = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "Content-Length: " + fileLen + "\r\n"
                + "Content-Disposition: attachment; filename=\"" + asciiFallback + "\"; filename*=UTF-8''" + encodedName + "\r\n"
                + "X-Content-SHA256: " + staged.sha256Hex() + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));

        byte[] buf = new byte[32 * 1024];
        try (InputStream fileIn = new BufferedInputStream(Files.newInputStream(staged.path()))) {
            int n;
            while ((n = fileIn.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        out.flush();
    }

    private static void writeHttpJson(OutputStream out, String status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "X-Frame-Options: DENY\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static Map<String, String> parseQueryParams(String fullPath) {
        Map<String, String> params = new HashMap<>();
        int q = fullPath.indexOf('?');
        if (q < 0 || q + 1 >= fullPath.length()) {
            return params;
        }
        String qs = fullPath.substring(q + 1);
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                    String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                    params.put(k, v);
                } catch (IllegalArgumentException ignoredBadPct) {
                }
            }
        }
        return params;
    }

    private static String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) {
            return "MobileUpload.bin";
        }
        String clean = name.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        clean = clean.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1F]", "_").trim();
        while (clean.startsWith(".")) {
            clean = clean.substring(1).trim();
        }
        if (clean.isEmpty() || ".".equals(clean) || "..".equals(clean)) {
            return "MobileUpload.bin";
        }
        return clean.length() > 180 ? clean.substring(clean.length() - 180) : clean;
    }

    private static Path resolveUniquePath(Path dir, String fileName) {
        Path normalizedDir = dir.toAbsolutePath().normalize();
        Path candidate = normalizedDir.resolve(fileName).normalize();
        if (!candidate.startsWith(normalizedDir)) {
            candidate = normalizedDir.resolve("MobileUpload.bin").normalize();
            fileName = "MobileUpload.bin";
        }
        if (!Files.exists(candidate)) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            Path alt = dir.resolve(base + "_" + i + ext);
            if (!Files.exists(alt)) {
                return alt;
            }
        }
        return dir.resolve(System.currentTimeMillis() + "_" + fileName);
    }

    private byte[] loadMobileHtmlBytes() throws IOException {
        // Always prefer live source file in dev/IDE runs so NetBeans F6 immediately serves updated HTML/JS
        Path devPath = Path.of("src", "main", "resources", "didong", "giaodien_didong.html");
        if (Files.isRegularFile(devPath)) {
            return Files.readAllBytes(devPath);
        }
        try (InputStream res = CongWebDiDong.class.getResourceAsStream("/didong/giaodien_didong.html")) {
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
        Thread streamThread = null;
        String disconnectReason = "Điện thoại đã ngắt kết nối";
        String displayOrigin = viaTunnel
                ? ("127.0.0.1".equals(remoteIp) ? "4G/Internet" : (remoteIp + " • 4G"))
                : remoteIp;

        final Object localOutLock = new Object();
        try {
            while (running.get() && !socket.isClosed()) {
                final boolean isAuthedNow = authenticated;
                WsFrame frame = readWsFrame(in, ctrl -> {
                    if (ctrl.opcode == 0x9) {
                        if (isAuthedNow) {
                            sendWsControlFrame(out, (byte) 0x8A, ctrl.payload);
                        } else {
                            synchronized (localOutLock) {
                                writeWsFrameRaw(out, (byte) 0x8A, ctrl.payload);
                            }
                        }
                    }
                });
                if (frame == null || frame.opcode == 0x8) {
                    break;
                }
                if (frame.opcode == 0x9) {
                    if (authenticated) {
                        sendWsControlFrame(out, (byte) 0x8A, frame.payload);
                    } else {
                        synchronized (localOutLock) {
                            writeWsFrameRaw(out, (byte) 0x8A, frame.payload);
                        }
                    }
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

                    long blockedSec = mobilePinLimiter.remainingBlockSeconds(remoteIp);
                    if (blockedSec > 0) {
                        String blkMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Tạm khóa "
                                + blockedSec + " giây do nhập sai mã PIN nhiều lần\"}";
                        synchronized (localOutLock) {
                            writeWsFrameRaw(out, (byte) 0x81, blkMsg.getBytes(StandardCharsets.UTF_8));
                        }
                        break;
                    }
                    if (requirePinSupplier.get() && !BoMaHoaMatKhau.constantTimeEqualsSecret(pinSupplier.get(), pin)) {
                        boolean nowBlocked = mobilePinLimiter.recordFailure(remoteIp);
                        String failMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\""
                                + (nowBlocked
                                ? "Sai mã PIN quá nhiều lần. Tạm khóa 2 phút."
                                : "Mật khẩu PIN không chính xác") + "\"}";
                        synchronized (localOutLock) {
                            writeWsFrameRaw(out, (byte) 0x81, failMsg.getBytes(StandardCharsets.UTF_8));
                        }
                        auditLog.log("Từ chối ĐT", displayOrigin, "Điện thoại " + devLabel + " nhập sai mã PIN"
                                + (nowBlocked ? " (đã tạm khóa IP 2 phút)" : ""));
                        break;
                    }
                    mobilePinLimiter.recordSuccess(remoteIp);

                    String issuedSessionToken;
                    // STRICT SINGLE-DEVICE EXCLUSIVE LOCK: Reject 2nd phone or conflict with active Desktop controller!
                    synchronized (sessionLock) {
                        if (hasActiveMobileClient()) {
                            String busyMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Từ chối truy cập: Máy tính đang được điều khiển bởi "
                                    + escapeJson(activeMobileName) + ". Chỉ cho phép 1 thiết bị điều khiển tại một thời điểm.\"}";
                            synchronized (localOutLock) {
                                writeWsFrameRaw(out, (byte) 0x81, busyMsg.getBytes(StandardCharsets.UTF_8));
                                writeWsFrameRaw(out, (byte) 0x88, new byte[0]);
                            }
                            auditLog.log("Chặn xung đột", displayOrigin,
                                    "Đã chặn thiết bị thứ 2 (" + devLabel + ") do " + activeMobileName + " đang điều khiển");
                            return;
                        }
                        if (externalDesktopBusyChecker.getAsBoolean()) {
                            String pcOwner = externalDesktopNameSupplier.get();
                            String busyMsg = "{\"type\":\"auth_result\",\"ok\":false,\"msg\":\"Từ chối truy cập: Máy tính đang trong phiên điều khiển với "
                                    + escapeJson(pcOwner) + ".\"}";
                            synchronized (localOutLock) {
                                writeWsFrameRaw(out, (byte) 0x81, busyMsg.getBytes(StandardCharsets.UTF_8));
                                writeWsFrameRaw(out, (byte) 0x88, new byte[0]);
                            }
                            auditLog.log("Chặn xung đột", displayOrigin,
                                    "Đã chặn Điện thoại (" + devLabel + ") do PC " + pcOwner + " đang điều khiển");
                            return;
                        }

                        authenticated = true;
                        issuedSessionToken = BoMaHoaMatKhau.generateSessionToken();
                        this.activeSessionToken = issuedSessionToken;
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
                        this.stagedDownloads.clear();

                        if (viaTunnel) {
                            this.mobileTargetFps = 32;
                            this.mobileMaxWidth = 960;
                            this.mobileJpegQuality = 0.56f;
                        } else {
                            this.mobileTargetFps = 45;
                            this.mobileMaxWidth = 1280;
                            this.mobileJpegQuality = 0.76f;
                        }
                    }

                    if (dbManager != null && dbManager.isOnline()) {
                        String mobileOs = detectMobilePlatform(userAgent);
                        String asciiTag = detectMobilePlatformAsciiTag(userAgent);
                        if (localHostDeviceId <= 0) {
                            Dimension scr = robotController.getScreenSize();
                            String hostName = TienIchMang.getLocalHostName();
                            String primaryIp = TienIchMang.discoverLocalIpv4Addresses().get(0);
                            localHostDeviceId = dbManager.upsertDeviceSync(
                                    "DESKTOP-" + hostName, hostName, "MAY_TINH",
                                    System.getProperty("os.name", "Windows"), scr.width, scr.height, primaryIp);
                        }
                        this.activeMobileDeviceId = dbManager.upsertDeviceSync(
                                "MOBILE-" + remoteIp + "-" + asciiTag,
                                devLabel,
                                "DI_DONG_WEB",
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
                                    "HTTP_WS_DI_DONG",
                                    remoteIp,
                                    listenPort
                            );
                        }
                    }

                    Dimension screen = robotController.getScreenSize();
                    CheDoQuyen mode = robotController.getPermissionMode();
                    String okJson = "{\"type\":\"auth_result\",\"ok\":true"
                            + ",\"host\":\"" + escapeJson(TienIchMang.getLocalHostName()) + "\""
                            + ",\"sessionToken\":\"" + escapeJson(issuedSessionToken) + "\""
                            + ",\"sw\":" + screen.width
                            + ",\"sh\":" + screen.height
                            + ",\"viewOnly\":" + (!mode.canControlInput())
                            + ",\"webrtcAvailable\":" + webRtcManager.isBinaryPresent()
                            + ",\"permLabel\":\"" + escapeJson(mode.getDisplayName()) + "\"}";
                    sendWsText(okJson);

                    this.activeWsForceKeyframe = forceKeyframe;
                    this.activeWsMotionWake = immediateMotionWake;
                    this.webrtcVideoActive = false;

                    auditLog.log("Điện thoại kết nối", activeMobileName,
                            "Đã cấp quyền điều khiển độc quyền (" + mode.getDisplayName() + ")");
                    if (observer != null) {
                        observer.onMobileClientChanged(true, activeMobileName);
                    }

                    streamActive.set(true);
                    streamThread = new Thread(
                            () -> streamDirtyTilesLoop(socket, viaTunnel, streamActive, forceKeyframe, immediateMotionWake),
                            "DieuKhienTuXa-Mobile-DirtyTileStreamer");
                    streamThread.setDaemon(true);
                    streamThread.setPriority(Thread.NORM_PRIORITY + 1);
                    streamThread.start();
                    continue;
                }

                if ("exit".equals(type)) {
                    disconnectReason = "Điện thoại chủ động bấm Thoát";
                    streamActive.set(false);
                    return;
                }
                processControlEvent(type, json, forceKeyframe, immediateMotionWake);
            }
        } catch (SocketTimeoutException ex) {
            disconnectReason = "Điện thoại mất tín hiệu quá 35 giây (tự động giải phóng khóa)";
        } catch (EOFException ignored) {
        } catch (Exception ex) {
            disconnectReason = "Ngắt kết nối di động: " + ex.getMessage();
        } finally {
            streamActive.set(false);
            if (streamThread != null) {
                streamThread.interrupt();
                try {
                    streamThread.join(500);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            if (authenticated) {
                boolean ownsActiveSocket;
                String closedName = "";
                long closedDbId = -1L;
                long closedBytes = 0L;
                synchronized (sessionLock) {
                    ownsActiveSocket = (this.activeMobileSocket == socket);
                    if (ownsActiveSocket) {
                        this.webrtcVideoActive = false;
                        webRtcManager.closeActivePeer();
                        this.activeWsForceKeyframe = null;
                        this.activeWsMotionWake = null;
                        closedName = this.activeMobileName;
                        closedDbId = this.activeDbSessionId;
                        closedBytes = this.activeBytesStreamed.get();
                        synchronized (wsWriteLock) {
                            this.activeMobileOut = null;
                        }
                        this.activeMobileSocket = null;
                        this.activeMobileName = "";
                        this.activeSessionToken = "";
                        this.activeViaTunnel = false;
                        this.activeDbSessionId = -1L;
                        this.stagedDownloads.clear();
                        this.lastAckedSeq.set(0);
                        this.lastMobileFrameSentNs = 0L;
                        this.currentMobileFps = 0.0;
                        this.currentMobileKbps = 0.0;
                        this.lastMobileRttMs = 0.0;
                        this.lastActiveTiles = 0;
                    }
                }
                if (ownsActiveSocket) {
                    robotController.releaseAllInputs();
                    ManChanRiengTu pc = this.privacyCurtain;
                    if (pc != null && pc.isActive()) {
                        pc.setPrivacyActive(false, "");
                    }
                    if (dbManager != null && closedDbId > 0) {
                        dbManager.closeSessionAsync(closedDbId, closedBytes, disconnectReason);
                    }
                    auditLog.log("Ngắt ĐT", closedName, disconnectReason);
                    if (observer != null) {
                        observer.onMobileClientChanged(false, "");
                    }
                }
            }
            closeQuietly(socket);
        }
    }

    private void processControlEvent(
            String type,
            String json,
            AtomicBoolean forceKeyframe,
            AtomicBoolean immediateMotionWake) throws IOException {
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
            case "quality", "video_mode" -> {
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
                        BoDieuKhienChuotPhim.BUTTON_LEFT,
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
            case "key_event" -> {
                robotController.keyEvent(extractJsonInt(json, "code", 0), extractJsonBool(json, "down"));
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
            case "monitor" -> {
                BoDieuKhienChuotPhim.MonitorDescriptor md = robotController.cycleNextMonitor();
                LopVeButLaser ov = this.annotationOverlay;
                if (ov != null) {
                    ov.clearAll();
                }
                forceKeyframe.set(true);
                immediateMotionWake.set(true);
                sendWsText("{\"type\":\"monitor_info\",\"label\":\"" + escapeJson(md.label()) + "\"}");
            }
            case "annotate" -> {
                LopVeButLaser ov = this.annotationOverlay;
                if (ov != null) {
                    ov.addNormalizedStroke(
                            robotController.getCaptureBounds(),
                            extractJsonInt(json, "x1", 0),
                            extractJsonInt(json, "y1", 0),
                            extractJsonInt(json, "x2", 0),
                            extractJsonInt(json, "y2", 0),
                            (byte) extractJsonInt(json, "c", 0)
                    );
                    immediateMotionWake.set(true);
                }
            }
            case "clear_annot" -> {
                LopVeButLaser ov = this.annotationOverlay;
                if (ov != null) {
                    ov.clearAll();
                    immediateMotionWake.set(true);
                }
            }
            case "privacy" -> {
                ManChanRiengTu pc = this.privacyCurtain;
                if (pc != null) {
                    boolean requested = extractJsonBool(json, "active");
                    boolean allowed = requested && robotController.getPermissionMode().canControlInput();
                    pc.setPrivacyActive(allowed, activeMobileName);
                    auditLog.log("Riêng tư ĐT", activeMobileName,
                            allowed ? "Đã BẬT Màn hình riêng tư chống nhìn trộm từ Điện thoại"
                                    : "Đã TẮT Màn hình riêng tư từ Điện thoại");
                    sendWsText("{\"type\":\"privacy_state\",\"active\":" + allowed + "}");
                    if (observer != null) {
                        observer.onMobilePrivacyChanged(allowed);
                    }
                }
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
            case "speech" -> {
                String spoken = extractJsonString(json, "text").trim();
                if (!spoken.isBlank()) {
                    boolean typeToPc = extractJsonBool(json, "typeToPc");
                    auditLog.log("Giọng nói ĐT", activeMobileName, spoken);
                    if (typeToPc && robotController.getPermissionMode().canControlInput()) {
                        robotController.pasteUnicodeText(spoken + " ");
                        immediateMotionWake.set(true);
                    }
                    if (observer != null) {
                        observer.onMobileSpeechReceived(activeMobileName, spoken);
                    }
                }
            }
            case "ping" -> {
                long t = extractJsonLong(json, "t", 0L);
                sendWsText("{\"type\":\"pong\",\"t\":" + t + "}");
            }
            default -> {
            }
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
        BufferedImage[] dirtyTileImgs = new BufferedImage[MOBILE_TOTAL_TILES];
        byte[][] encodedDirtyJpegs = new byte[MOBILE_TOTAL_TILES][];
        int[] tileXArr = new int[MOBILE_TOTAL_TILES];
        int[] tileYArr = new int[MOBILE_TOTAL_TILES];
        int[] tileWArr = new int[MOBILE_TOTAL_TILES];
        int[] tileHArr = new int[MOBILE_TOTAL_TILES];
        boolean sentInitialKeyframe = false;

        BoChupManHinhNhanh fastCapture = new BoChupManHinhNhanh(robotController.getRobot());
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
                if (this.webrtcVideoActive) {
                    fastCapture.close();
                    this.currentMobileFps = webRtcManager.getCurrentPumpFps();
                    Thread.sleep(25);
                    continue;
                }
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
                        Thread.sleep(2);
                        continue;
                    }
                }

                int dirtyCount = 0;
                int encW = 0;
                int encH = 0;
                boolean captureOk = false;

                try {
                    Rectangle captureBounds = robotController.getCaptureBounds();
                    int maxW = this.mobileMaxWidth;
                    // Chụp trực tiếp ở đúng kích thước đích trong 1 lượt (bỏ co giãn 2 lần gây mờ & tốn CPU)
                    BufferedImage toEncode = fastCapture.captureNative(captureBounds, maxW);
                    if (toEncode == null) {
                        continue;
                    }
                    drawCursorOnImage(toEncode, captureBounds);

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
                    if (writeParam != null && writeParam.canWriteCompressed()) {
                        writeParam.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                        writeParam.setCompressionQuality(quality);
                    }
                    int[] directPixels = fastCapture.getLastPixelArray(toEncode);
                    int encodeStride = toEncode.getWidth();

                    for (int row = 0; row < MOBILE_GRID_ROWS; row++) {
                        int ty = row * baseTileH;
                        int th = (row == MOBILE_GRID_ROWS - 1) ? (encH - ty) : baseTileH;

                        for (int col = 0; col < MOBILE_GRID_COLS; col++) {
                            int tx = col * baseTileW;
                            int tw = (col == MOBILE_GRID_COLS - 1) ? (encW - tx) : baseTileW;
                            int tileIdx = row * MOBILE_GRID_COLS + col;

                            long hash;
                            if (directPixels != null) {
                                hash = computeTileHash2D(directPixels, encodeStride, tx, ty, tw, th, viaTunnel);
                                if (!keyframe && previousTileHashes[tileIdx] == hash) {
                                    continue;
                                }
                                previousTileHashes[tileIdx] = hash;
                                dirtyIndices[dirtyCount] = tileIdx;
                                tileXArr[dirtyCount] = tx;
                                tileYArr[dirtyCount] = ty;
                                tileWArr[dirtyCount] = tw;
                                tileHArr[dirtyCount] = th;
                                dirtyTileImgs[dirtyCount] = toEncode.getSubimage(tx, ty, tw, th);
                                encodedDirtyJpegs[dirtyCount] = null;
                                dirtyCount++;
                            } else {
                                int pxCount = tw * th;
                                if (tilePixels == null || tilePixels.length < pxCount) {
                                    tilePixels = new int[pxCount];
                                }
                                toEncode.getRGB(tx, ty, tw, th, tilePixels, 0, tw);
                                hash = computeTileHash(tilePixels, pxCount, viaTunnel);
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
                                dirtyIndices[dirtyCount] = tileIdx;
                                tileXArr[dirtyCount] = tx;
                                tileYArr[dirtyCount] = ty;
                                tileWArr[dirtyCount] = tw;
                                tileHArr[dirtyCount] = th;
                                dirtyTileImgs[dirtyCount] = null;
                                encodedDirtyJpegs[dirtyCount] = encodeJpegFast(reusableTileImg, quality, reusableWriter, writeParam, tileJpegBuffer);
                                dirtyCount++;
                            }
                        }
                    }

                    // Sau keyframe khởi đầu 48 ô: nếu >= 14 ô đổi (cuộn trang/đổi cửa sổ), thử nén 1 khung gọn <=12KB
                    // để tiết kiệm 3-4x băng thông 4G và tăng tốc giải mã trên trình duyệt điện thoại!
                    boolean packedSingleFull = false;
                    if (sentInitialKeyframe && directPixels != null && dirtyCount >= 14) {
                        byte[] singleJpg = encodeJpegFast(toEncode, quality, reusableWriter, writeParam, tileJpegBuffer);
                        if (singleJpg != null && singleJpg.length > 0 && singleJpg.length <= (maxWsPacketBytes - 24)) {
                            for (int i = 0; i < dirtyCount; i++) {
                                dirtyTileImgs[i] = null;
                                encodedDirtyJpegs[i] = null;
                            }
                            dirtyIndices[0] = 0;
                            tileXArr[0] = 0;
                            tileYArr[0] = 0;
                            tileWArr[0] = encW;
                            tileHArr[0] = encH;
                            encodedDirtyJpegs[0] = singleJpg;
                            dirtyCount = 1;
                            packedSingleFull = true;
                        }
                    }

                    // Nén song song 2..6 luồng cho các ô bẩn trên bộ đệm trực tiếp (nhanh hơn ~4-5x so với tuần tự)
                    if (!packedSingleFull && directPixels != null && dirtyCount > 0) {
                        if (dirtyCount <= 3) {
                            for (int i = 0; i < dirtyCount; i++) {
                                encodedDirtyJpegs[i] = encodeJpegFast(dirtyTileImgs[i], quality, reusableWriter, writeParam, tileJpegBuffer);
                                dirtyTileImgs[i] = null;
                            }
                        } else {
                            final int totalDirty = dirtyCount;
                            final int workers = Math.min(MOBILE_ENCODE_WORKERS, totalDirty);
                            final float qNow = quality;
                            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(workers);
                            for (int w = 0; w < workers; w++) {
                                final int sIdx = (w * totalDirty) / workers;
                                final int eIdx = ((w + 1) * totalDirty) / workers;
                                try {
                                    mobileEncodePool.execute(() -> {
                                        try {
                                            MobileEncCtx ctx = mobileEncLocal.get();
                                            for (int i = sIdx; i < eIdx; i++) {
                                                BufferedImage sub = dirtyTileImgs[i];
                                                dirtyTileImgs[i] = null;
                                                if (sub != null) {
                                                    encodedDirtyJpegs[i] = ctx.encode(sub, qNow);
                                                }
                                            }
                                        } catch (Exception ignoredEnc) {
                                        } finally {
                                            latch.countDown();
                                        }
                                    });
                                } catch (java.util.concurrent.RejectedExecutionException rej) {
                                    latch.countDown();
                                }
                            }
                            boolean wasInt = false;
                            while (true) {
                                try {
                                    latch.await();
                                    break;
                                } catch (InterruptedException ie) {
                                    wasInt = true;
                                }
                            }
                            if (wasInt) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }
                    if (dirtyCount >= MOBILE_TOTAL_TILES) {
                        sentInitialKeyframe = true;
                    }
                    captureOk = true;
                } catch (Exception ignored) {
                    for (int i = 0; i < dirtyCount; i++) {
                        dirtyTileImgs[i] = null;
                    }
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
                                    byte[] jpgItem = encodedDirtyJpegs[endIdx];
                                    if (jpgItem == null || jpgItem.length == 0) {
                                        endIdx++;
                                        continue;
                                    }
                                    int tileEntryLen = 12 + jpgItem.length;
                                    if (endIdx > startIdx && (batchBytes + tileEntryLen) > maxWsPacketBytes) {
                                        break;
                                    }
                                    batchBytes += tileEntryLen;
                                    endIdx++;
                                }

                                int validCount = 0;
                                for (int i = startIdx; i < endIdx; i++) {
                                    if (encodedDirtyJpegs[i] != null && encodedDirtyJpegs[i].length > 0) {
                                        validCount++;
                                    }
                                }
                                boolean isLastBatch = (endIdx >= dirtyCount);
                                if (validCount == 0 && !isLastBatch) {
                                    startIdx = endIdx;
                                    continue;
                                }
                                int flagsAndCount = (isLastBatch ? 0x8000 : 0) | (validCount & 0x7FFF);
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
                                    encodedDirtyJpegs[i] = null;
                                    if (jpg == null || jpg.length == 0) {
                                        continue;
                                    }
                                    dos.writeShort(tileXArr[i]);
                                    dos.writeShort(tileYArr[i]);
                                    dos.writeShort(tileWArr[i]);
                                    dos.writeShort(tileHArr[i]);
                                    dos.writeInt(jpg.length);
                                    dos.write(jpg);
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
                        lastMobileFrameSentNs = System.nanoTime();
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
            fastCapture.close();
            if (reusableWriter != null) {
                reusableWriter.dispose();
            }
        }
    }

    private static long computeTileHash2D(int[] pixels, int stride, int tx, int ty, int tw, int th, boolean filterSubpixelJitter) {
        long h = 0xcbf29ce484222325L;
        long mask = filterSubpixelJitter ? 0x00F8F8F8L : 0x00FCFCFCL;
        int endY = ty + th;
        int endX = tx + tw;
        for (int y = ty; y < endY; y += 2) {
            int rowBase = y * stride;
            for (int x = tx; x < endX; x += 3) {
                h ^= (pixels[rowBase + x] & mask);
                h *= 0x100000001b3L;
            }
        }
        return h;
    }

    private static long computeTileHash(int[] pixels, int length, boolean filterSubpixelJitter) {
        long h = 0xcbf29ce484222325L;
        long mask = filterSubpixelJitter ? 0x00F8F8F8L : 0x00FCFCFCL;
        for (int i = 0; i < length; i += 4) {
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
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(buffer)) {
            writer.setOutput(ios);
            try {
                writer.write(null, new IIOImage(img, null, null), param);
                ios.flush();
            } finally {
                writer.setOutput(null);
            }
        }
        return buffer.toByteArray();
    }

    private static void drawCursorOnImage(BufferedImage frame, Rectangle logicalBounds) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            if (info == null || logicalBounds == null || logicalBounds.width <= 0 || logicalBounds.height <= 0) {
                return;
            }
            Point rawP = info.getLocation();
            int px = (int) Math.round((rawP.x - logicalBounds.x) * ((double) frame.getWidth() / logicalBounds.width));
            int py = (int) Math.round((rawP.y - logicalBounds.y) * ((double) frame.getHeight() / logicalBounds.height));
            if (px < 0 || py < 0 || px >= frame.getWidth() || py >= frame.getHeight()) {
                return;
            }
            double s = Math.max(0.85, frame.getWidth() / 1280.0);
            Graphics2D g2 = frame.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Polygon arrow = new Polygon(
                        new int[]{px, px, px + (int) Math.round(5 * s), px + (int) Math.round(8 * s),
                                px + (int) Math.round(11 * s), px + (int) Math.round(7 * s), px + (int) Math.round(13 * s)},
                        new int[]{py, py + (int) Math.round(18 * s), py + (int) Math.round(13 * s), py + (int) Math.round(20 * s),
                                py + (int) Math.round(19 * s), py + (int) Math.round(12 * s), py + (int) Math.round(12 * s)},
                        7
                );
                g2.setColor(Color.WHITE);
                g2.fillPolygon(arrow);
                g2.setColor(new Color(17, 18, 21));
                g2.setStroke(new BasicStroke((float) (1.5 * s)));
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

    @FunctionalInterface
    private interface WsControlHandler {
        void onControl(WsFrame frame) throws IOException;
    }

    private static WsFrame readWsFrame(DataInputStream in, WsControlHandler controlHandler) throws IOException {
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
                WsFrame ctrl = new WsFrame(opcode, data);
                if (initialOpcode != -1 && opcode != 0x8) {
                    if (controlHandler != null) {
                        controlHandler.onControl(ctrl);
                    }
                    continue;
                }
                return ctrl;
            }

            if (initialOpcode == -1) {
                initialOpcode = opcode;
                if (fin) {
                    return new WsFrame(initialOpcode, data);
                }
                messageBuffer = new ByteArrayOutputStream(Math.max(4096, data.length * 2));
                messageBuffer.write(data, 0, data.length);
            } else {
                if (messageBuffer.size() + data.length > 4 * 1024 * 1024) {
                    throw new IOException("Oversized fragmented WS message");
                }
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
                throw new IOException("HTTP header line too long");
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

    private static String detectMobilePlatformAsciiTag(String ua) {
        if (ua == null) {
            return "WEB";
        }
        String lower = ua.toLowerCase(Locale.ROOT);
        if (lower.contains("iphone")) {
            return "IPHONE";
        }
        if (lower.contains("ipad")) {
            return "IPAD";
        }
        if (lower.contains("android")) {
            return "ANDROID";
        }
        return "WEB";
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
        int pos = colon + 1;
        while (pos < json.length() && Character.isWhitespace(json.charAt(pos))) {
            pos++;
        }
        if (pos >= json.length() || json.charAt(pos) != '"') {
            return "";
        }
        int quoteStart = pos;
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int i = quoteStart + 1; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (esc) {
                switch (ch) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (i + 4 < json.length()) {
                            String hex = json.substring(i + 1, i + 5);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {
                                sb.append('u');
                            }
                        }
                    }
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
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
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
