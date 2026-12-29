package com.dieukhientuxa.didong;

import com.dieukhientuxa.maychu.BoChupManHinhNhanh;
import com.dieukhientuxa.maychu.BoDieuKhienChuotPhim;
import java.awt.BasicStroke;
import java.awt.Color;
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
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import com.dieukhientuxa.tienich.CauNoiNativeFfm;
import java.lang.invoke.MethodHandle;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Trình quản lý tiến trình phụ Go WebRTC Sidecar (pion/webrtc v4 + FFmpeg H.264 phần cứng).
 * - Tái sử dụng trực tiếp {@link BoChupManHinhNhanh} (DXGI Desktop Duplication) nên vẫn giữ nguyên
 *   chống nhìn trộm {@code WDA_EXCLUDEFROMCAPTURE} của {@code ManChanRiengTu} và không chụp màn hình 2 lần.
 * - Giao tiếp nội bộ loopback 127.0.0.1 có xác thực token ngẫu nhiên 32 byte cho cả HTTP Signaling lẫn pipe frame.
 * - Tự động ngắt luồng nén khi không có peer (0% CPU khi rảnh) và rơi về WebSocket JPEG cũ nếu thiếu sidecar/FFmpeg.
 */
public final class BoQuanLyWebRtc {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final int DEFAULT_MAX_WIDTH = 1920;
    private static final int DEFAULT_FPS = 60;

    private final BoDieuKhienChuotPhim robotController;
    private final Consumer<String> onControlMessage;
    private final Consumer<Boolean> onConnectionStateChanged;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private final Object lifecycleLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean peerConnected = new AtomicBoolean(false);

    private volatile Process sidecarProcess;
    private volatile String sidecarToken = "";
    private volatile int ctrlPort = 0;
    private volatile int framePort = 0;
    private volatile String encoderName = "";
    private volatile boolean hardwareEncoder = false;
    private volatile boolean sidecarReady = false;
    private volatile String unavailableReason = "";
    private volatile int streamMaxWidth = DEFAULT_MAX_WIDTH;
    private volatile int streamTargetFps = DEFAULT_FPS;
    private volatile double currentPumpFps = 0.0;

    private volatile Socket frameSocket;
    private volatile DataOutputStream frameOut;
    private Thread eventReaderThread;
    private Thread framePumpThread;

    public BoQuanLyWebRtc(
            BoDieuKhienChuotPhim robotController,
            Consumer<String> onControlMessage,
            Consumer<Boolean> onConnectionStateChanged) {
        this.robotController = robotController;
        this.onControlMessage = onControlMessage;
        this.onConnectionStateChanged = onConnectionStateChanged;
    }

    public static Path locateSidecarBinary() {
        String override = System.getProperty("dieukhientuxa.webrtc.sidecar", "").trim();
        if (!override.isEmpty()) {
            Path p = Path.of(override);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String exeName = WINDOWS ? "dieukhientuxa-webrtc.exe" : "dieukhientuxa-webrtc";
        Path[] candidates = {
                Path.of("sidecar-webrtc", exeName),
                Path.of(exeName),
                Path.of("..", "sidecar-webrtc", exeName)
        };
        for (Path c : candidates) {
            if (Files.isRegularFile(c)) {
                return c.toAbsolutePath().normalize();
            }
        }
        try {
            URI jarUri = BoQuanLyWebRtc.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path base = Path.of(jarUri).toAbsolutePath();
            if (Files.isRegularFile(base)) {
                base = base.getParent();
            }
            if (base != null) {
                Path p1 = base.resolve("sidecar-webrtc").resolve(exeName);
                if (Files.isRegularFile(p1)) {
                    return p1;
                }
                Path p2 = base.resolve(exeName);
                if (Files.isRegularFile(p2)) {
                    return p2;
                }
                Path parent = base.getParent();
                if (parent != null) {
                    Path p3 = parent.resolve("sidecar-webrtc").resolve(exeName);
                    if (Files.isRegularFile(p3)) {
                        return p3;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public boolean isBinaryPresent() {
        return locateSidecarBinary() != null;
    }

    public boolean isReady() {
        Process p = this.sidecarProcess;
        return sidecarReady && p != null && p.isAlive();
    }

    public boolean isPeerConnected() {
        return isReady() && peerConnected.get();
    }

    public String getEncoderName() {
        return encoderName;
    }

    public boolean isHardwareEncoder() {
        return hardwareEncoder;
    }

    public String getUnavailableReason() {
        return unavailableReason;
    }

    public double getCurrentPumpFps() {
        return currentPumpFps;
    }

    public void setStreamQuality(int maxWidth, int targetFps) {
        this.streamMaxWidth = Math.max(640, Math.min(1920, maxWidth)) & ~1;
        this.streamTargetFps = Math.max(15, Math.min(60, targetFps));
    }

    public boolean ensureStarted() {
        if (isReady()) {
            return true;
        }
        if ("false".equalsIgnoreCase(System.getProperty("dieukhientuxa.webrtc.enabled", "true"))) {
            unavailableReason = "WebRTC sidecar đang tắt qua cấu hình hệ thống";
            return false;
        }
        synchronized (lifecycleLock) {
            if (isReady()) {
                return true;
            }
            stopInternal();

            Path exe = locateSidecarBinary();
            if (exe == null) {
                unavailableReason = "Chưa có tệp dieukhientuxa-webrtc.exe trong sidecar-webrtc/";
                return false;
            }

            try {
                byte[] tokenBytes = new byte[32];
                new SecureRandom().nextBytes(tokenBytes);
                String token = HexFormat.of().formatHex(tokenBytes);

                ProcessBuilder pb = new ProcessBuilder(exe.toString());
                pb.directory(exe.getParent().toFile());
                pb.environment().put("DKTX_SIDECAR_TOKEN", token);
                pb.redirectError(ProcessBuilder.Redirect.DISCARD);
                Process proc = pb.start();

                BufferedReader stdout = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                String line = readLineWithTimeout(stdout, 12_000L);
                if (line == null || line.isBlank()) {
                    proc.destroyForcibly();
                    unavailableReason = "Sidecar WebRTC không phản hồi khi khởi động";
                    return false;
                }

                boolean ready = extractJsonBool(line, "ready");
                int cPort = extractJsonInt(line, "ctrlPort", 0);
                int fPort = extractJsonInt(line, "framePort", 0);
                String enc = extractJsonString(line, "encoder");
                boolean hw = extractJsonBool(line, "hw");
                String err = extractJsonString(line, "error");

                if (!ready || cPort <= 0 || fPort <= 0) {
                    proc.destroyForcibly();
                    unavailableReason = err.isEmpty() ? "Thiếu FFmpeg hoặc bộ mã hóa H.264" : err;
                    return false;
                }

                Socket sock = new Socket("127.0.0.1", fPort);
                sock.setTcpNoDelay(true);
                sock.setSendBufferSize(8 * 1024 * 1024);
                DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream(), 1024 * 1024));
                dos.write(token.getBytes(StandardCharsets.US_ASCII));
                dos.flush();

                this.sidecarProcess = proc;
                this.sidecarToken = token;
                this.ctrlPort = cPort;
                this.framePort = fPort;
                this.encoderName = enc;
                this.hardwareEncoder = hw;
                this.frameSocket = sock;
                this.frameOut = dos;
                this.sidecarReady = true;
                this.unavailableReason = "";
                this.running.set(true);

                DataInputStream dis = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 65536));
                eventReaderThread = new Thread(() -> readEventLoop(dis), "DieuKhienTuXa-WebRTC-Events");
                eventReaderThread.setDaemon(true);
                eventReaderThread.start();

                framePumpThread = new Thread(this::framePumpLoop, "DieuKhienTuXa-WebRTC-FramePump");
                framePumpThread.setDaemon(true);
                framePumpThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 2));
                framePumpThread.start();

                return true;
            } catch (Exception ex) {
                unavailableReason = "Lỗi khởi động WebRTC sidecar: " + ex.getMessage();
                stopInternal();
                return false;
            }
        }
    }

    public String forwardSignalOffer(String offerJson) {
        if (!ensureStarted()) {
            return "{\"ok\":false,\"error\":\"" + escapeJson(unavailableReason) + "\"}";
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + ctrlPort + "/signal"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .header("X-DKTX-Token", sidecarToken)
                    .POST(HttpRequest.BodyPublishers.ofString(offerJson, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.body();
        } catch (Exception ex) {
            return "{\"ok\":false,\"error\":\"" + escapeJson("Không giao tiếp được với sidecar: " + ex.getMessage()) + "\"}";
        }
    }

    public void closeActivePeer() {
        peerConnected.set(false);
        currentPumpFps = 0.0;
        if (!isReady()) {
            return;
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + ctrlPort + "/close-peer"))
                    .timeout(Duration.ofSeconds(2))
                    .header("X-DKTX-Token", sidecarToken)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            httpClient.sendAsync(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        }
    }

    public void shutdown() {
        synchronized (lifecycleLock) {
            stopInternal();
        }
    }

    private void stopInternal() {
        running.set(false);
        peerConnected.set(false);
        sidecarReady = false;
        currentPumpFps = 0.0;

        int port = this.ctrlPort;
        String tok = this.sidecarToken;
        if (port > 0 && !tok.isEmpty()) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + "/shutdown"))
                        .timeout(Duration.ofMillis(600))
                        .header("X-DKTX-Token", tok)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build();
                httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            } catch (Exception ignored) {
            }
        }
        Socket s = this.frameSocket;
        this.frameSocket = null;
        this.frameOut = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        Process p = this.sidecarProcess;
        this.sidecarProcess = null;
        if (p != null) {
            try {
                if (!p.waitFor(400, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
        }
        ctrlPort = 0;
        framePort = 0;
        sidecarToken = "";
    }

    private void readEventLoop(DataInputStream dis) {
        try {
            while (running.get()) {
                int len = dis.readInt();
                if (len <= 0 || len > 131_072) {
                    break;
                }
                byte[] buf = new byte[len];
                dis.readFully(buf);
                String json = new String(buf, StandardCharsets.UTF_8);
                if (json.contains("\"__webrtc_state\"")) {
                    String st = extractJsonString(json, "state");
                    boolean connected = "connected".equalsIgnoreCase(st);
                    boolean prev = peerConnected.getAndSet(connected);
                    if (connected != prev && onConnectionStateChanged != null) {
                        onConnectionStateChanged.accept(connected);
                    }
                    if (!connected) {
                        currentPumpFps = 0.0;
                    }
                } else if (onControlMessage != null) {
                    onControlMessage.accept(json);
                }
            }
        } catch (EOFException ignored) {
        } catch (IOException ignored) {
        } finally {
            boolean wasConn = peerConnected.getAndSet(false);
            if (wasConn && onConnectionStateChanged != null) {
                onConnectionStateChanged.accept(false);
            }
            currentPumpFps = 0.0;
        }
    }

    private void framePumpLoop() {
        BoChupManHinhNhanh fastCapture = new BoChupManHinhNhanh(robotController.getRobot());
        byte[] nv12Buf = null;
        int[] mapX = null;
        int[] mapY = null;
        int lastSrcW = -1;
        int lastSrcH = -1;
        int lastOutW = -1;
        int lastOutH = -1;

        long statsWindowStart = System.nanoTime();
        long nextDeadlineNs = statsWindowStart;
        int windowFrames = 0;

        Timer1MsGuard timerGuard = Timer1MsGuard.acquire();
        try {
            while (running.get()) {
                if (!peerConnected.get()) {
                    try {
                        Thread.sleep(40);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    nextDeadlineNs = System.nanoTime();
                    statsWindowStart = nextDeadlineNs;
                    windowFrames = 0;
                    continue;
                }

                DataOutputStream out = this.frameOut;
                if (out == null) {
                    break;
                }

                int targetFps = this.streamTargetFps;
                int maxW = this.streamMaxWidth;

                try {
                    Rectangle bounds = robotController.getCaptureBounds();
                    BufferedImage raw = fastCapture.captureNative(bounds, maxW);
                    if (raw == null) {
                        continue;
                    }
                    overlayCursor(raw, bounds);

                    int srcW = raw.getWidth();
                    int srcH = raw.getHeight();
                    int[] srcPixels = fastCapture.getLastPixelArray(raw);
                    if (srcPixels == null) {
                        srcPixels = raw.getRGB(0, 0, srcW, srcH, null, 0, srcW);
                    }

                    int outW = (srcW > maxW ? maxW : srcW) & ~1;
                    int outH = (srcW > maxW
                            ? Math.max(64, (int) Math.round((double) srcH * outW / srcW))
                            : srcH) & ~1;

                    if (mapX == null || mapY == null || srcW != lastSrcW || srcH != lastSrcH
                            || outW != lastOutW || outH != lastOutH) {
                        mapX = new int[outW];
                        mapY = new int[outH];
                        for (int x = 0; x < outW; x++) {
                            mapX[x] = (int) (((long) x * srcW) / outW);
                        }
                        for (int y = 0; y < outH; y++) {
                            mapY[y] = (int) (((long) y * srcH) / outH);
                        }
                        lastSrcW = srcW;
                        lastSrcH = srcH;
                        lastOutW = outW;
                        lastOutH = outH;
                    }

                    // Chuyển trực tiếp BGRA/RGB -> NV12 bằng số nguyên + lấy trung bình chroma 2x2:
                    // ưu tiên độ phân giải gốc (tối đa 1920px, không làm mờ chữ) và giữ tốc độ ~60 FPS.
                    int ySize = outW * outH;
                    int neededBytes = ySize + (ySize >>> 1);
                    if (nv12Buf == null || nv12Buf.length != neededBytes) {
                        nv12Buf = new byte[neededBytes];
                    }
                    if (srcW == outW && srcH == outH) {
                        packRgbToNv12Exact(srcPixels, srcW, outW, outH, nv12Buf);
                    } else {
                        packRgbToNv12(srcPixels, srcW, outW, outH, mapX, mapY, nv12Buf);
                    }

                    out.writeInt(outW);
                    out.writeInt(outH);
                    out.writeInt(targetFps);
                    out.writeInt(neededBytes);
                    out.write(nv12Buf, 0, neededBytes);
                    out.flush();
                    windowFrames++;
                } catch (IOException ex) {
                    peerConnected.set(false);
                    break;
                } catch (Exception ignored) {
                }

                long nowNs = System.nanoTime();
                double elapsedSec = (nowNs - statsWindowStart) / 1_000_000_000.0;
                if (elapsedSec >= 0.75) {
                    currentPumpFps = windowFrames / elapsedSec;
                    windowFrames = 0;
                    statsWindowStart = nowNs;
                }

                long budgetNs = 1_000_000_000L / Math.max(15, targetFps);
                nextDeadlineNs += budgetNs;
                long remainNs = nextDeadlineNs - nowNs;
                if (remainNs < -budgetNs * 2L) {
                    nextDeadlineNs = nowNs;
                } else if (remainNs > 0L) {
                    if (remainNs > 1_200_000L) {
                        LockSupport.parkNanos(remainNs - 900_000L);
                    }
                    while (System.nanoTime() < nextDeadlineNs && running.get() && peerConnected.get()) {
                        Thread.onSpinWait();
                    }
                }
            }
        } finally {
            timerGuard.close();
            fastCapture.close();
        }
    }

    /**
     * Đường đi siêu nhanh khi giữ nguyên độ phân giải gốc (1:1): lấy trung bình chroma 2x2 giúp
     * chữ màu nhỏ trên nền sáng/tối không bị lem răng cưa.
     */
    private static void packRgbToNv12Exact(int[] src, int srcStride, int outW, int outH, byte[] dst) {
        int yIdx = 0;
        int uvIdx = outW * outH;
        for (int y = 0; y < outH; y += 2) {
            int r0Base = y * srcStride;
            int r1Base = r0Base + srcStride;
            int yRow0 = yIdx;
            int yRow1 = yIdx + outW;
            for (int x = 0; x < outW; x += 2) {
                int p00 = src[r0Base + x];
                int p01 = src[r0Base + x + 1];
                int p10 = src[r1Base + x];
                int p11 = src[r1Base + x + 1];

                int r00 = (p00 >> 16) & 0xFF, g00 = (p00 >> 8) & 0xFF, b00 = p00 & 0xFF;
                int r01 = (p01 >> 16) & 0xFF, g01 = (p01 >> 8) & 0xFF, b01 = p01 & 0xFF;
                int r10 = (p10 >> 16) & 0xFF, g10 = (p10 >> 8) & 0xFF, b10 = p10 & 0xFF;
                int r11 = (p11 >> 16) & 0xFF, g11 = (p11 >> 8) & 0xFF, b11 = p11 & 0xFF;

                dst[yRow0 + x]     = (byte) (((66 * r00 + 129 * g00 + 25 * b00 + 128) >> 8) + 16);
                dst[yRow0 + x + 1] = (byte) (((66 * r01 + 129 * g01 + 25 * b01 + 128) >> 8) + 16);
                dst[yRow1 + x]     = (byte) (((66 * r10 + 129 * g10 + 25 * b10 + 128) >> 8) + 16);
                dst[yRow1 + x + 1] = (byte) (((66 * r11 + 129 * g11 + 25 * b11 + 128) >> 8) + 16);

                int ar = (r00 + r01 + r10 + r11 + 2) >> 2;
                int ag = (g00 + g01 + g10 + g11 + 2) >> 2;
                int ab = (b00 + b01 + b10 + b11 + 2) >> 2;
                dst[uvIdx++] = (byte) (((-38 * ar - 74 * ag + 112 * ab + 128) >> 8) + 128);
                dst[uvIdx++] = (byte) (((112 * ar - 94 * ag - 18 * ab + 128) >> 8) + 128);
            }
            yIdx += outW * 2;
        }
    }

    private static void packRgbToNv12(
            int[] src, int srcStride, int outW, int outH, int[] mapX, int[] mapY, byte[] dst) {
        int yIdx = 0;
        int uvIdx = outW * outH;
        for (int y = 0; y < outH; y += 2) {
            int r0Base = mapY[y] * srcStride;
            int r1Base = mapY[y + 1] * srcStride;
            int yRow0 = yIdx;
            int yRow1 = yIdx + outW;
            for (int x = 0; x < outW; x += 2) {
                int x0 = mapX[x];
                int x1 = mapX[x + 1];
                int p00 = src[r0Base + x0];
                int p01 = src[r0Base + x1];
                int p10 = src[r1Base + x0];
                int p11 = src[r1Base + x1];

                int r00 = (p00 >> 16) & 0xFF, g00 = (p00 >> 8) & 0xFF, b00 = p00 & 0xFF;
                int r01 = (p01 >> 16) & 0xFF, g01 = (p01 >> 8) & 0xFF, b01 = p01 & 0xFF;
                int r10 = (p10 >> 16) & 0xFF, g10 = (p10 >> 8) & 0xFF, b10 = p10 & 0xFF;
                int r11 = (p11 >> 16) & 0xFF, g11 = (p11 >> 8) & 0xFF, b11 = p11 & 0xFF;

                dst[yRow0 + x]     = (byte) (((66 * r00 + 129 * g00 + 25 * b00 + 128) >> 8) + 16);
                dst[yRow0 + x + 1] = (byte) (((66 * r01 + 129 * g01 + 25 * b01 + 128) >> 8) + 16);
                dst[yRow1 + x]     = (byte) (((66 * r10 + 129 * g10 + 25 * b10 + 128) >> 8) + 16);
                dst[yRow1 + x + 1] = (byte) (((66 * r11 + 129 * g11 + 25 * b11 + 128) >> 8) + 16);

                int ar = (r00 + r01 + r10 + r11 + 2) >> 2;
                int ag = (g00 + g01 + g10 + g11 + 2) >> 2;
                int ab = (b00 + b01 + b10 + b11 + 2) >> 2;
                dst[uvIdx++] = (byte) (((-38 * ar - 74 * ag + 112 * ab + 128) >> 8) + 128);
                dst[uvIdx++] = (byte) (((112 * ar - 94 * ag - 18 * ab + 128) >> 8) + 128);
            }
            yIdx += outW * 2;
        }
    }

    private static void overlayCursor(BufferedImage frame, Rectangle logicalBounds) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            if (info == null || logicalBounds == null || logicalBounds.width <= 0 || logicalBounds.height <= 0) {
                return;
            }
            Point p = info.getLocation();
            int px = (int) Math.round((p.x - logicalBounds.x) * ((double) frame.getWidth() / logicalBounds.width));
            int py = (int) Math.round((p.y - logicalBounds.y) * ((double) frame.getHeight() / logicalBounds.height));
            if (px < 0 || py < 0 || px >= frame.getWidth() || py >= frame.getHeight()) {
                return;
            }
            double s = Math.max(1.0, frame.getWidth() / 1280.0);
            Graphics2D g2 = frame.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Polygon arrow = new Polygon(
                        new int[]{px, px, px + (int) Math.round(4 * s), px + (int) Math.round(7 * s),
                                px + (int) Math.round(9 * s), px + (int) Math.round(6 * s), px + (int) Math.round(11 * s)},
                        new int[]{py, py + (int) Math.round(15 * s), py + (int) Math.round(11 * s), py + (int) Math.round(17 * s),
                                py + (int) Math.round(16 * s), py + (int) Math.round(10 * s), py + (int) Math.round(10 * s)},
                        7
                );
                g2.setColor(Color.WHITE);
                g2.fillPolygon(arrow);
                g2.setColor(new Color(20, 22, 26));
                g2.setStroke(new BasicStroke((float) (1.2 * s)));
                g2.drawPolygon(arrow);
            } finally {
                g2.dispose();
            }
        } catch (Exception ignored) {
        }
    }

    private static String readLineWithTimeout(BufferedReader reader, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (reader.ready()) {
                return reader.readLine();
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static String extractJsonString(String json, String key) {
        String marker = "\"" + key + "\":";
        int idx = json.indexOf(marker);
        if (idx < 0) {
            return "";
        }
        int p = idx + marker.length();
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) {
            p++;
        }
        if (p >= json.length() || json.charAt(p) != '"') {
            return "";
        }
        p++;
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        while (p < json.length()) {
            char ch = json.charAt(p++);
            if (esc) {
                sb.append(ch);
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

    private static int extractJsonInt(String json, String key, int def) {
        String marker = "\"" + key + "\":";
        int idx = json.indexOf(marker);
        if (idx < 0) {
            return def;
        }
        int p = idx + marker.length();
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) {
            p++;
        }
        int start = p;
        if (p < json.length() && json.charAt(p) == '-') {
            p++;
        }
        while (p < json.length() && Character.isDigit(json.charAt(p))) {
            p++;
        }
        if (p == start) {
            return def;
        }
        try {
            return Integer.parseInt(json.substring(start, p));
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static boolean extractJsonBool(String json, String key) {
        String marker = "\"" + key + "\":";
        int idx = json.indexOf(marker);
        if (idx < 0) {
            return false;
        }
        String sub = json.substring(idx + marker.length()).trim();
        return sub.startsWith("true");
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
    }

    private static final class Timer1MsGuard implements AutoCloseable {
        private static final Timer1MsGuard NOOP = new Timer1MsGuard(null, null);
        private final Object arena;
        private final MethodHandle endPeriod;

        private Timer1MsGuard(Object arena, MethodHandle endPeriod) {
            this.arena = arena;
            this.endPeriod = endPeriod;
        }

        static Timer1MsGuard acquire() {
            if (!WINDOWS || !CauNoiNativeFfm.isAvailable()) {
                return NOOP;
            }
            Object a = null;
            try {
                a = CauNoiNativeFfm.openSharedArena();
                Object winmm = CauNoiNativeFfm.loadLibrary("winmm", a);
                MethodHandle begin = CauNoiNativeFfm.downcallFrom(
                        winmm, "timeBeginPeriod", CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT);
                MethodHandle end = CauNoiNativeFfm.downcallFrom(
                        winmm, "timeEndPeriod", CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT);
                if ((int) begin.invoke(1) == 0) {
                    return new Timer1MsGuard(a, end);
                }
                CauNoiNativeFfm.closeArena(a);
            } catch (Throwable ignored) {
                CauNoiNativeFfm.closeArena(a);
            }
            return NOOP;
        }

        @Override
        public void close() {
            if (endPeriod != null) {
                try {
                    Object ignored = endPeriod.invoke(1);
                } catch (Throwable ignored) {
                }
            }
            CauNoiNativeFfm.closeArena(arena);
        }
    }
}
