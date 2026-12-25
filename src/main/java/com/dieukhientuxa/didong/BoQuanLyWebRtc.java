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
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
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
    private static final int DEFAULT_MAX_WIDTH = 1280;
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
                    int rawW = Math.max(64, bounds.width);
                    int rawH = Math.max(64, bounds.height);
                    BufferedImage raw = fastCapture.capture(new Rectangle(bounds.x, bounds.y, rawW, rawH));
                    if (raw == null) {
                        continue;
                    }
                    overlayCursor(raw, bounds.x, bounds.y);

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

                    // Chuyển trực tiếp BGRA/RGB -> NV12 bằng số nguyên + bảng tra scale (bỏ hẳn Graphics2D chậm
                    // và giảm 2.67x băng thông pipe sang FFmpeg: 1280x720 chỉ còn 1.38 MB/khung thay vì 3.68 MB)
                    int ySize = outW * outH;
                    int neededBytes = ySize + (ySize >>> 1);
                    if (nv12Buf == null || nv12Buf.length != neededBytes) {
                        nv12Buf = new byte[neededBytes];
                    }
                    packRgbToNv12(srcPixels, srcW, outW, outH, mapX, mapY, nv12Buf);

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

    private static void packRgbToNv12(
            int[] src, int srcStride, int outW, int outH, int[] mapX, int[] mapY, byte[] dst) {
        int yIdx = 0;
        int uvIdx = outW * outH;
        for (int y = 0; y < outH; y++) {
            int rowBase = mapY[y] * srcStride;
            boolean sampleChroma = (y & 1) == 0;
            if (sampleChroma) {
                for (int x = 0; x < outW; x++) {
                    int rgb = src[rowBase + mapX[x]];
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    dst[yIdx++] = (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                    if ((x & 1) == 0) {
                        dst[uvIdx++] = (byte) (((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
                        dst[uvIdx++] = (byte) (((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
                    }
                }
            } else {
                for (int x = 0; x < outW; x++) {
                    int rgb = src[rowBase + mapX[x]];
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    dst[yIdx++] = (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                }
            }
        }
    }

    private static void overlayCursor(BufferedImage frame, int originX, int originY) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            if (info == null) {
                return;
            }
            Point p = info.getLocation();
            int px = p.x - originX;
            int py = p.y - originY;
            if (px < 0 || py < 0 || px >= frame.getWidth() || py >= frame.getHeight()) {
                return;
            }
            Graphics2D g2 = frame.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Polygon arrow = new Polygon(
                        new int[]{px, px, px + 4, px + 7, px + 9, px + 6, px + 11},
                        new int[]{py, py + 15, py + 11, py + 17, py + 16, py + 10, py + 10},
                        7
                );
                g2.setColor(Color.WHITE);
                g2.fillPolygon(arrow);
                g2.setColor(new Color(20, 22, 26));
                g2.setStroke(new BasicStroke(1.2f));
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
        private final Arena arena;
        private final MethodHandle endPeriod;

        private Timer1MsGuard(Arena arena, MethodHandle endPeriod) {
            this.arena = arena;
            this.endPeriod = endPeriod;
        }

        static Timer1MsGuard acquire() {
            if (!WINDOWS) {
                return NOOP;
            }
            Arena a = null;
            try {
                a = Arena.ofShared();
                Linker linker = Linker.nativeLinker();
                SymbolLookup winmm = SymbolLookup.libraryLookup("winmm", a);
                MethodHandle begin = linker.downcallHandle(
                        winmm.find("timeBeginPeriod").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
                MethodHandle end = linker.downcallHandle(
                        winmm.find("timeEndPeriod").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
                if ((int) begin.invokeExact(1) == 0) {
                    return new Timer1MsGuard(a, end);
                }
                a.close();
            } catch (Throwable ignored) {
                if (a != null) {
                    try {
                        a.close();
                    } catch (Throwable ignored2) {
                    }
                }
            }
            return NOOP;
        }

        @Override
        public void close() {
            if (endPeriod != null) {
                try {
                    int ignored = (int) endPeriod.invokeExact(1);
                } catch (Throwable ignored) {
                }
            }
            if (arena != null) {
                try {
                    arena.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
