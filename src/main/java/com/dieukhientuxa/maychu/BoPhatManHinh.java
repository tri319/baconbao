package com.dieukhientuxa.maychu;

import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp;
import com.dieukhientuxa.baomat.MaHoaPhien;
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
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import com.dieukhientuxa.tienich.CauNoiNativeFfm;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Captures the Host desktop, overlays the live OS pointer, segments the frame into a 6x4 tile grid,
 * skips unchanged tiles via fast pixel-hash differencing, adapts quality/FPS under Wi-Fi packet loss,
 * encodes JPEG tiles in parallel, and streams MTU-safe UDP packets to the connected Client.
 */
public final class BoPhatManHinh {

    public static final int GRID_COLS = 6;
    public static final int GRID_ROWS = 4;
    public static final int TOTAL_TILES = GRID_COLS * GRID_ROWS;
    // Keyframe định kỳ để tự đồng bộ nếu mất gói UDP (chỉ kích hoạt khi vừa có thay đổi hình)
    private static final int AUTO_KEYFRAME_INTERVAL = 110;
    private static final int ENCODE_WORKERS = Math.max(4, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final float LAN_DEFAULT_QUALITY = 0.74f;
    private static final int LAN_DEFAULT_FPS = 50;
    private static final int LAN_MAX_CAPTURE_WIDTH = 1920;
    private static final float TUNNEL_DEFAULT_QUALITY = 0.68f;
    private static final int TUNNEL_DEFAULT_FPS = 32;
    private static final int TUNNEL_MAX_CAPTURE_WIDTH = 1280;

    @FunctionalInterface
    public interface TcpTileSender {
        void sendTile(int frameId, int tileIdx, int tx, int ty, int tw, int th, int screenW, int screenH, byte[] jpegBytes) throws IOException;
    }

    private final Robot robot;
    private final Supplier<Rectangle> captureBoundsSupplier;
    private volatile AtomicBoolean activeRunFlag = new AtomicBoolean(false);
    private final AtomicBoolean udpPunchConfirmed = new AtomicBoolean(false);
    private final AtomicBoolean forceTcpFallbackFlag = new AtomicBoolean(false);
    private final AtomicBoolean forceKeyframeFlag = new AtomicBoolean(true);
    private final AtomicLong totalBytesSent = new AtomicLong(0);
    private final AtomicLong totalFramesSent = new AtomicLong(0);
    private final java.util.List<TileEncoderCtx> workerEncoderCtxs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final ExecutorService encodePool = Executors.newFixedThreadPool(ENCODE_WORKERS, r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-TileEnc");
        t.setDaemon(true);
        t.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
        return t;
    });

    private static final class TileEncoderCtx {
        final ImageWriter writer;
        final ImageWriteParam param;
        final ByteArrayOutputStream buf = new ByteArrayOutputStream(24576);
        float lastQuality = -1f;

        TileEncoderCtx() {
            Iterator<ImageWriter> it = ImageIO.getImageWritersByFormatName("jpg");
            this.writer = it.hasNext() ? it.next() : null;
            this.param = (this.writer != null) ? this.writer.getDefaultWriteParam() : null;
            if (this.param != null && this.param.canWriteCompressed()) {
                this.param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            }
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

    private final ThreadLocal<TileEncoderCtx> encoderCtxLocal = ThreadLocal.withInitial(() -> {
        TileEncoderCtx ctx = new TileEncoderCtx();
        workerEncoderCtxs.add(ctx);
        return ctx;
    });

    private volatile DatagramSocket udpSocket;
    private volatile InetSocketAddress clientUdpTarget;
    private volatile java.net.InetAddress expectedPeerAddress;
    private volatile TcpTileSender tcpTileSender;
    private volatile MaHoaPhien sessionCrypto;
    private volatile CountDownLatch startGate;
    private volatile float jpegQuality = LAN_DEFAULT_QUALITY;
    private volatile int targetFps = LAN_DEFAULT_FPS;
    private volatile boolean dirtyTilesOnly = true;
    // Điều tiết nghẽn tự động (Adaptive Congestion Control) khi mạng Wi-Fi rớt gói UDP
    private volatile float adaptiveQuality = LAN_DEFAULT_QUALITY;
    private volatile int adaptiveFps = LAN_DEFAULT_FPS;
    private volatile long lastCongestionEventNs = 0L;
    private volatile long lastCongestionRampNs = 0L;

    private volatile double currentFps;
    private volatile double currentKbps;
    private volatile int lastActiveTiles;
    private volatile int lastScreenW;
    private volatile int lastScreenH;

    private Thread captureThread;
    private Thread handshakeListenThread;

    public BoPhatManHinh(Robot robot) {
        this(robot, () -> {
            Dimension d = Toolkit.getDefaultToolkit().getScreenSize();
            return new Rectangle(0, 0, Math.max(64, d.width), Math.max(64, d.height));
        });
    }

    public BoPhatManHinh(Robot robot, Supplier<Rectangle> captureBoundsSupplier) {
        this.robot = robot;
        this.captureBoundsSupplier = captureBoundsSupplier;
    }

    public synchronized int start(InetSocketAddress initialTarget) throws IOException {
        return start(initialTarget, null, null);
    }

    public synchronized int start(InetSocketAddress initialTarget, TcpTileSender tcpFallbackSender) throws IOException {
        return start(initialTarget, tcpFallbackSender, null);
    }

    public synchronized int start(
            InetSocketAddress initialTarget,
            TcpTileSender tcpFallbackSender,
            MaHoaPhien crypto) throws IOException {
        int port = prepareSession(initialTarget, initialTarget != null ? initialTarget.getAddress() : null, tcpFallbackSender, crypto);
        beginStreaming();
        return port;
    }

    /**
     * Binds UDP port & arms handshake listener BEFORE AUTH_RESULT is sent, while holding capture loop
     * behind a gate until {@link #beginStreaming()} is called AFTER AUTH_RESULT + E2EE activation.
     */
    public synchronized int prepareSession(
            InetSocketAddress initialTarget,
            java.net.InetAddress expectedPeerAddr,
            TcpTileSender tcpFallbackSender,
            MaHoaPhien crypto) throws IOException {
        stop();
        AtomicBoolean runFlag = new AtomicBoolean(true);
        this.activeRunFlag = runFlag;
        this.tcpTileSender = tcpFallbackSender;
        this.sessionCrypto = crypto;
        this.clientUdpTarget = initialTarget;
        this.expectedPeerAddress = expectedPeerAddr;
        this.udpPunchConfirmed.set(false);
        this.forceTcpFallbackFlag.set(false);
        this.forceKeyframeFlag.set(true);
        this.totalBytesSent.set(0);
        this.totalFramesSent.set(0);
        CountDownLatch gate = new CountDownLatch(1);
        this.startGate = gate;

        int boundPort = 0;
        this.adaptiveQuality = LAN_DEFAULT_QUALITY;
        this.adaptiveFps = LAN_DEFAULT_FPS;
        this.lastCongestionEventNs = 0L;
        this.lastCongestionRampNs = 0L;
        if (initialTarget != null) {
            this.targetFps = LAN_DEFAULT_FPS;
            this.jpegQuality = LAN_DEFAULT_QUALITY;
            this.dirtyTilesOnly = true;
            DatagramSocket socket = new DatagramSocket(0);
            socket.setSendBufferSize(4 * 1024 * 1024);
            this.udpSocket = socket;
            boundPort = socket.getLocalPort();

            handshakeListenThread = new Thread(
                    () -> listenForClientUdpPunch(runFlag, socket),
                    "DieuKhienTuXa-UDP-HostHandshake");
            handshakeListenThread.setDaemon(true);
            handshakeListenThread.start();
        } else {
            // Internet WebSocket / TCP-only cross-network mode: smooth auto-tuned defaults
            this.targetFps = TUNNEL_DEFAULT_FPS;
            this.jpegQuality = TUNNEL_DEFAULT_QUALITY;
            this.dirtyTilesOnly = true;
        }

        captureThread = new Thread(() -> captureLoop(runFlag, gate), "DieuKhienTuXa-ScreenStreamer");
        captureThread.setDaemon(true);
        captureThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 2));
        captureThread.start();

        return boundPort;
    }

    public void beginStreaming() {
        CountDownLatch gate = this.startGate;
        if (gate != null) {
            gate.countDown();
        }
    }

    public synchronized void stop() {
        activeRunFlag.set(false);
        CountDownLatch gate = this.startGate;
        if (gate != null) {
            gate.countDown();
        }
        udpPunchConfirmed.set(false);
        tcpTileSender = null;
        sessionCrypto = null;
        expectedPeerAddress = null;
        DatagramSocket sock = this.udpSocket;
        this.udpSocket = null;
        if (sock != null && !sock.isClosed()) {
            sock.close();
        }
        Thread cap = this.captureThread;
        this.captureThread = null;
        if (cap != null && cap != Thread.currentThread()) {
            cap.interrupt();
            try {
                cap.join(600);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        Thread hs = this.handshakeListenThread;
        this.handshakeListenThread = null;
        if (hs != null && hs != Thread.currentThread()) {
            hs.interrupt();
        }
        currentFps = 0.0;
        currentKbps = 0.0;
        lastActiveTiles = 0;
    }

    public void shutdown() {
        stop();
        encodePool.shutdownNow();
        for (TileEncoderCtx ctx : workerEncoderCtxs) {
            ctx.dispose();
        }
        workerEncoderCtxs.clear();
    }

    public void updateClientTarget(InetSocketAddress target) {
        if (target != null) {
            this.clientUdpTarget = target;
            this.forceKeyframeFlag.set(true);
        }
    }

    public void configure(int qualityPercent, int fps, boolean dirtyOnly, boolean requestKeyframe) {
        int clampedQ = Math.max(25, Math.min(90, qualityPercent));
        this.jpegQuality = clampedQ / 100.0f;
        this.targetFps = Math.max(10, Math.min(60, fps));
        this.adaptiveQuality = this.jpegQuality;
        this.adaptiveFps = this.targetFps;
        this.dirtyTilesOnly = dirtyOnly;
        if (requestKeyframe) {
            this.forceKeyframeFlag.set(true);
        }
    }

    public void requestKeyframe() {
        this.forceKeyframeFlag.set(true);
    }

    /**
     * Phản hồi mất gói UDP từ máy khách: tự giảm nhẹ chất lượng & FPS trong vài giây
     * để tránh bão gói tin làm nghẽn Wi-Fi, sau đó tự tăng mượt trở lại khi mạng ổn định.
     */
    public void onClientPacketLoss() {
        long nowNs = System.nanoTime();
        if (nowNs - lastCongestionEventNs >= 1_100_000_000L) {
            lastCongestionEventNs = nowNs;
            lastCongestionRampNs = nowNs;
            adaptiveQuality = Math.max(0.50f, adaptiveQuality - 0.10f);
            adaptiveFps = Math.max(22, adaptiveFps - 10);
        }
        forceKeyframeFlag.set(true);
    }

    /**
     * Tự động chuyển luồng sang TCP dự phòng nếu tường lửa máy khách chặn chiều UDP từ Host về.
     */
    public void forceTcpFallback() {
        this.forceTcpFallbackFlag.set(true);
        this.forceKeyframeFlag.set(true);
    }

    public ThongKeLuong snapshotStats(double rttMs) {
        return new ThongKeLuong(
                currentFps,
                rttMs,
                currentKbps,
                lastActiveTiles,
                totalFramesSent.get(),
                totalBytesSent.get(),
                lastScreenW,
                lastScreenH
        );
    }

    private void listenForClientUdpPunch(AtomicBoolean runFlag, DatagramSocket sock) {
        byte[] buf = new byte[256];
        while (runFlag.get() && !sock.isClosed()) {
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String text = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                if (text.startsWith(BoMaHoaManhUdp.UDP_HELLO_PREFIX)) {
                    SocketAddress remote = pkt.getSocketAddress();
                    if (remote instanceof InetSocketAddress inetAddr) {
                        java.net.InetAddress expected = this.expectedPeerAddress;
                        // Xác thực IP nguồn UDP trùng khớp với máy khách đã xác thực TCP (chống chiếm luồng UDP trên LAN)
                        if (expected != null && !expected.equals(inetAddr.getAddress())) {
                            continue;
                        }
                        this.clientUdpTarget = inetAddr;
                        this.udpPunchConfirmed.set(true);
                        this.forceKeyframeFlag.set(true);
                    }
                }
            } catch (IOException ex) {
                if (!runFlag.get()) {
                    break;
                }
            }
        }
    }

    private void captureLoop(AtomicBoolean runFlag, CountDownLatch gate) {
        try {
            if (gate != null) {
                gate.await();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        }
        if (!runFlag.get()) {
            return;
        }

        long[] previousHashes = new long[TOTAL_TILES];
        Arrays.fill(previousHashes, Long.MIN_VALUE);

        BoChupManHinhNhanh fastCapture = new BoChupManHinhNhanh(robot);
        TileEncoderCtx mainEnc = new TileEncoderCtx();
        BufferedImage reusableTileImg = null;
        int[] fallbackPixelBuf = null;
        int[] dirtyIdx = new int[TOTAL_TILES];
        long[] dirtyHashes = new long[TOTAL_TILES];
        int[] dirtyTx = new int[TOTAL_TILES];
        int[] dirtyTy = new int[TOTAL_TILES];
        int[] dirtyTw = new int[TOTAL_TILES];
        int[] dirtyTh = new int[TOTAL_TILES];
        BufferedImage[] dirtyImgs = new BufferedImage[TOTAL_TILES];
        byte[][] dirtyJpegs = new byte[TOTAL_TILES][];
        boolean[] dirtyEncrypted = new boolean[TOTAL_TILES];

        int frameCounter = 0;
        int framesSinceLastChange = 0;
        long statsWindowStart = System.nanoTime();
        long nextFrameDeadlineNs = statsWindowStart;
        long windowBytes = 0;
        int windowFrames = 0;

        TimerResolutionGuard timerGuard = TimerResolutionGuard.acquire1Ms();
        try {
            // Chờ ngắn (tối đa 80 ms) để gói UDP punch từ LAN tới trước khung hình đầu tiên, tránh bắn kép cả TCP lẫn UDP
            if (this.clientUdpTarget != null && this.udpSocket != null) {
                long waitEnd = System.nanoTime() + 80_000_000L;
                while (runFlag.get() && !udpPunchConfirmed.get() && System.nanoTime() < waitEnd) {
                    LockSupport.parkNanos(5_000_000L);
                }
                nextFrameDeadlineNs = System.nanoTime();
                statsWindowStart = nextFrameDeadlineNs;
            }
            while (runFlag.get()) {
                InetSocketAddress target = this.clientUdpTarget;
                DatagramSocket sock = this.udpSocket;
                TcpTileSender fallback = this.tcpTileSender;
                boolean tcpForced = this.forceTcpFallbackFlag.get();
                boolean useUdp = !tcpForced
                        && (target != null && sock != null && !sock.isClosed())
                        && (udpPunchConfirmed.get() || fallback == null);
                boolean canSend = useUdp || (fallback != null);

                if (canSend) {
                    int dirtyCount = 0;
                    try {
                        Rectangle captureRect = captureBoundsSupplier != null
                                ? captureBoundsSupplier.get()
                                : new Rectangle(0, 0, 1920, 1080);
                        int maxCapW = useUdp ? LAN_MAX_CAPTURE_WIDTH : TUNNEL_MAX_CAPTURE_WIDTH;
                        BufferedImage capture = fastCapture.captureNative(captureRect, maxCapW);
                        if (capture == null) {
                            continue;
                        }
                        int screenW = Math.max(64, capture.getWidth());
                        int screenH = Math.max(64, capture.getHeight());

                        if (screenW != lastScreenW || screenH != lastScreenH) {
                            lastScreenW = screenW;
                            lastScreenH = screenH;
                            Arrays.fill(previousHashes, Long.MIN_VALUE);
                            forceKeyframeFlag.set(true);
                        }
                        overlayCursorIndicator(capture, captureRect);

                        frameCounter++;
                        boolean periodicUdpRefresh = useUdp && framesSinceLastChange < AUTO_KEYFRAME_INTERVAL
                                && (frameCounter % AUTO_KEYFRAME_INTERVAL == 1);
                        boolean keyframe = forceKeyframeFlag.getAndSet(false)
                                || !dirtyTilesOnly
                                || periodicUdpRefresh;

                        int sentTilesThisFrame = 0;
                        long sentBytesThisFrame = 0;

                        int baseTileW = screenW / GRID_COLS;
                        int baseTileH = screenH / GRID_ROWS;
                        int[] rawPixels = fastCapture.getLastPixelArray(capture);
                        int imgStride = capture.getWidth();
                        if (useUdp && lastCongestionEventNs > 0L) {
                            long checkNs = System.nanoTime();
                            if ((checkNs - lastCongestionEventNs) > 4_000_000_000L
                                    && (checkNs - lastCongestionRampNs) >= 2_000_000_000L) {
                                adaptiveQuality = Math.min(this.jpegQuality, adaptiveQuality + 0.04f);
                                adaptiveFps = Math.min(this.targetFps, adaptiveFps + 5);
                                lastCongestionRampNs = checkNs;
                                if (adaptiveQuality >= this.jpegQuality && adaptiveFps >= this.targetFps) {
                                    lastCongestionEventNs = 0L;
                                }
                            }
                        }
                        float qualityNow = useUdp
                                ? Math.min(this.jpegQuality, this.adaptiveQuality)
                                : this.jpegQuality;

                        for (int row = 0; row < GRID_ROWS; row++) {
                            int ty = row * baseTileH;
                            int th = (row == GRID_ROWS - 1) ? (screenH - ty) : baseTileH;

                            for (int col = 0; col < GRID_COLS; col++) {
                                int tx = col * baseTileW;
                                int tw = (col == GRID_COLS - 1) ? (screenW - tx) : baseTileW;
                                int tileIdx = row * GRID_COLS + col;

                                if (rawPixels != null) {
                                    long hash = computeFastHash2D(rawPixels, imgStride, tx, ty, tw, th);
                                    if (!keyframe && previousHashes[tileIdx] == hash) {
                                        continue;
                                    }
                                    dirtyIdx[dirtyCount] = tileIdx;
                                    dirtyHashes[dirtyCount] = hash;
                                    dirtyTx[dirtyCount] = tx;
                                    dirtyTy[dirtyCount] = ty;
                                    dirtyTw[dirtyCount] = tw;
                                    dirtyTh[dirtyCount] = th;
                                    dirtyImgs[dirtyCount] = capture.getSubimage(tx, ty, tw, th);
                                    dirtyJpegs[dirtyCount] = null;
                                    dirtyEncrypted[dirtyCount] = false;
                                    dirtyCount++;
                                } else {
                                    int needed = tw * th;
                                    if (fallbackPixelBuf == null || fallbackPixelBuf.length < needed) {
                                        fallbackPixelBuf = new int[needed];
                                    }
                                    capture.getRGB(tx, ty, tw, th, fallbackPixelBuf, 0, tw);
                                    long hash = computeFastHash(fallbackPixelBuf, needed);
                                    if (!keyframe && previousHashes[tileIdx] == hash) {
                                        continue;
                                    }
                                    if (reusableTileImg == null
                                            || reusableTileImg.getWidth() != tw
                                            || reusableTileImg.getHeight() != th) {
                                        reusableTileImg = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
                                    }
                                    reusableTileImg.setRGB(0, 0, tw, th, fallbackPixelBuf, 0, tw);
                                    byte[] jpg = compressJpegWithCtx(reusableTileImg, qualityNow, mainEnc);
                                    dirtyIdx[dirtyCount] = tileIdx;
                                    dirtyHashes[dirtyCount] = hash;
                                    dirtyTx[dirtyCount] = tx;
                                    dirtyTy[dirtyCount] = ty;
                                    dirtyTw[dirtyCount] = tw;
                                    dirtyTh[dirtyCount] = th;
                                    dirtyImgs[dirtyCount] = null;
                                    dirtyJpegs[dirtyCount] = jpg;
                                    dirtyEncrypted[dirtyCount] = false;
                                    dirtyCount++;
                                }
                            }
                        }

                        // Trên đường TCP / Xuyên mạng: nếu >= 10 ô (trên tổng 24 ô) đổi, nén 1 ảnh toàn khung
                        // để giảm tiêu đề JPEG trùng lặp và số lần gọi TCP/WebSocket!
                        if (!useUdp && fallback != null && dirtyCount >= 10) {
                            byte[] fullFrameJpeg = compressJpegWithCtx(capture, qualityNow, mainEnc);
                            if (fullFrameJpeg != null && fullFrameJpeg.length > 0 && fullFrameJpeg.length < 3_500_000) {
                                fallback.sendTile(frameCounter, 0, 0, 0, screenW, screenH, screenW, screenH, fullFrameJpeg);
                                sentBytesThisFrame += fullFrameJpeg.length + 24;
                                for (int i = 0; i < dirtyCount; i++) {
                                    previousHashes[dirtyIdx[i]] = dirtyHashes[i];
                                    dirtyImgs[i] = null;
                                    dirtyJpegs[i] = null;
                                }
                                sentTilesThisFrame = dirtyCount;
                                dirtyCount = 0;
                                framesSinceLastChange = 0;
                            }
                        }

                        // Mã hóa JPEG + AES-256-GCM song song tối đa 8 luồng khi có >= 4 ô thay đổi
                        final MaHoaPhien cryptoForFrame = useUdp ? this.sessionCrypto : null;
                        final int curFrameId = frameCounter;
                        final boolean curKeyframe = keyframe;
                        final int maxUdpTilePlain = (255 * BoMaHoaManhUdp.MAX_CHUNK_PAYLOAD) - MaHoaPhien.GCM_OVERHEAD;
                        if (rawPixels != null && dirtyCount > 0) {
                            if (dirtyCount <= 3) {
                                for (int i = 0; i < dirtyCount; i++) {
                                    byte[] jpg = compressJpegWithCtx(dirtyImgs[i], qualityNow, mainEnc);
                                    if (useUdp && jpg != null && jpg.length > maxUdpTilePlain) {
                                        jpg = compressJpegWithCtx(dirtyImgs[i], 0.45f, mainEnc);
                                    }
                                    dirtyImgs[i] = null;
                                    if (cryptoForFrame != null && jpg != null && jpg.length > 0) {
                                        byte[] aad = MaHoaPhien.buildUdpTileAad(curFrameId, dirtyIdx[i], curKeyframe);
                                        dirtyJpegs[i] = cryptoForFrame.encrypt(jpg, aad);
                                        dirtyEncrypted[i] = true;
                                    } else {
                                        dirtyJpegs[i] = jpg;
                                        dirtyEncrypted[i] = false;
                                    }
                                }
                            } else {
                                final int totalDirty = dirtyCount;
                                final int workers = Math.min(ENCODE_WORKERS, totalDirty);
                                CountDownLatch latch = new CountDownLatch(workers);
                                for (int w = 0; w < workers; w++) {
                                    final int start = (w * totalDirty) / workers;
                                    final int end = ((w + 1) * totalDirty) / workers;
                                    try {
                                        encodePool.execute(() -> {
                                            try {
                                                TileEncoderCtx ctx = encoderCtxLocal.get();
                                                for (int i = start; i < end; i++) {
                                                    if (!runFlag.get()) {
                                                        break;
                                                    }
                                                    BufferedImage sub = dirtyImgs[i];
                                                    dirtyImgs[i] = null;
                                                    if (sub == null) {
                                                        continue;
                                                    }
                                                    byte[] jpg = compressJpegWithCtx(sub, qualityNow, ctx);
                                                    if (useUdp && jpg != null && jpg.length > maxUdpTilePlain) {
                                                        jpg = compressJpegWithCtx(sub, 0.45f, ctx);
                                                    }
                                                    if (cryptoForFrame != null && jpg != null && jpg.length > 0) {
                                                        byte[] aad = MaHoaPhien.buildUdpTileAad(curFrameId, dirtyIdx[i], curKeyframe);
                                                        dirtyJpegs[i] = cryptoForFrame.encrypt(jpg, aad);
                                                        dirtyEncrypted[i] = true;
                                                    } else {
                                                        dirtyJpegs[i] = jpg;
                                                        dirtyEncrypted[i] = false;
                                                    }
                                                }
                                            } catch (Exception ignored) {
                                            } finally {
                                                latch.countDown();
                                            }
                                        });
                                    } catch (java.util.concurrent.RejectedExecutionException rej) {
                                        latch.countDown();
                                    }
                                }
                                // Chờ worker xong trước khi có thể thoát vào finally { fastCapture.close() }
                                boolean interrupted = false;
                                while (true) {
                                    try {
                                        latch.await();
                                        break;
                                    } catch (InterruptedException ex) {
                                        interrupted = true;
                                    }
                                }
                                if (interrupted) {
                                    Thread.currentThread().interrupt();
                                    if (!runFlag.get()) {
                                        break;
                                    }
                                }
                            }
                        }

                        int udpBurstCount = 0;
                        boolean paceUdp = useUdp && dirtyCount > 4;
                        for (int i = 0; i < dirtyCount && runFlag.get(); i++) {
                            byte[] tilePayload = dirtyJpegs[i];
                            boolean isEnc = dirtyEncrypted[i];
                            dirtyJpegs[i] = null;
                            dirtyEncrypted[i] = false;
                            if (tilePayload == null || tilePayload.length == 0) {
                                continue;
                            }
                            int tileIdx = dirtyIdx[i];
                            int tx = dirtyTx[i];
                            int ty = dirtyTy[i];
                            int tw = dirtyTw[i];
                            int th = dirtyTh[i];

                            if (useUdp) {
                                byte[] udpPayload = tilePayload;
                                if (!isEnc && cryptoForFrame != null) {
                                    byte[] aad = MaHoaPhien.buildUdpTileAad(curFrameId, tileIdx, curKeyframe);
                                    udpPayload = cryptoForFrame.encrypt(tilePayload, aad);
                                    isEnc = true;
                                }
                                if (udpPayload.length > 255 * BoMaHoaManhUdp.MAX_CHUNK_PAYLOAD) {
                                    // Ô quá lớn cho giới hạn 255 mảnh UDP: gửi qua TCP dự phòng nếu có
                                    if (fallback != null && !isEnc) {
                                        fallback.sendTile(curFrameId, tileIdx, tx, ty, tw, th, screenW, screenH, tilePayload);
                                        sentBytesThisFrame += tilePayload.length + 24;
                                        previousHashes[tileIdx] = dirtyHashes[i];
                                        sentTilesThisFrame++;
                                    }
                                    continue;
                                }
                                List<byte[]> udpPackets = BoMaHoaManhUdp.encodeTile(
                                        curFrameId, tileIdx, curKeyframe, isEnc,
                                        tx, ty, tw, th, screenW, screenH, udpPayload
                                );
                                for (byte[] datagramBytes : udpPackets) {
                                    DatagramPacket packet = new DatagramPacket(datagramBytes, datagramBytes.length, target);
                                    sock.send(packet);
                                    sentBytesThisFrame += datagramBytes.length;
                                    if (paceUdp && (++udpBurstCount % 16) == 0) {
                                        // Điều tiết vi mô chính xác ~25µs (tránh parkNanos bị làm tròn 1-2ms trên Windows)
                                        long spinUntil = System.nanoTime() + 25_000L;
                                        while (System.nanoTime() < spinUntil) {
                                            Thread.onSpinWait();
                                        }
                                    }
                                }
                            } else if (fallback != null) {
                                fallback.sendTile(curFrameId, tileIdx, tx, ty, tw, th, screenW, screenH, tilePayload);
                                sentBytesThisFrame += tilePayload.length + 24;
                            }
                            // Chỉ cập nhật previousHashes SAU KHI ô ảnh đã được gửi thành công
                            previousHashes[tileIdx] = dirtyHashes[i];
                            sentTilesThisFrame++;
                        }

                        if (sentTilesThisFrame > 0) {
                            framesSinceLastChange = 0;
                        } else {
                            framesSinceLastChange++;
                        }

                        lastActiveTiles = sentTilesThisFrame;
                        totalBytesSent.addAndGet(sentBytesThisFrame);
                        totalFramesSent.incrementAndGet();

                        windowBytes += sentBytesThisFrame;
                        windowFrames++;
                    } catch (IOException ioEx) {
                        if (!useUdp) {
                            break;
                        }
                    } catch (Exception ignored) {
                    } finally {
                        for (int i = 0; i < dirtyCount; i++) {
                            dirtyImgs[i] = null;
                            dirtyJpegs[i] = null;
                            dirtyEncrypted[i] = false;
                        }
                    }
                }

                long nowNs = System.nanoTime();
                double elapsedWindowSec = (nowNs - statsWindowStart) / 1_000_000_000.0;
                if (elapsedWindowSec >= 0.75) {
                    currentFps = windowFrames / elapsedWindowSec;
                    currentKbps = (windowBytes / 1024.0) / elapsedWindowSec;
                    windowBytes = 0;
                    windowFrames = 0;
                    statsWindowStart = nowNs;
                }

                int effectiveFps = useUdp ? Math.min(targetFps, adaptiveFps) : targetFps;
                long frameBudgetNs = 1_000_000_000L / Math.max(10, effectiveFps);
                nextFrameDeadlineNs += frameBudgetNs;
                long remainNs = nextFrameDeadlineNs - nowNs;
                if (remainNs < -frameBudgetNs * 2L) {
                    nextFrameDeadlineNs = nowNs;
                } else if (remainNs > 250_000L) {
                    LockSupport.parkNanos(remainNs);
                }
            }
        } finally {
            mainEnc.dispose();
            timerGuard.close();
            fastCapture.close();
        }
    }

    /**
     * Bật độ phân giải bộ đếm Windows 1 ms (winmm.dll timeBeginPeriod/timeEndPeriod) trong lúc truyền hình
     * để loại bỏ sai số ngủ lố ~15.6 ms và khóa nhịp 60.0 FPS ổn định.
     */
    private static final class TimerResolutionGuard implements AutoCloseable {
        private static final TimerResolutionGuard NOOP = new TimerResolutionGuard(null, null);
        private final Object arena;
        private final MethodHandle endPeriod;

        private TimerResolutionGuard(Object arena, MethodHandle endPeriod) {
            this.arena = arena;
            this.endPeriod = endPeriod;
        }

        static TimerResolutionGuard acquire1Ms() {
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
                    return new TimerResolutionGuard(a, end);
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

    private static void overlayCursorIndicator(BufferedImage frame, Rectangle logicalBounds) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            if (info == null || logicalBounds == null || logicalBounds.width <= 0 || logicalBounds.height <= 0) {
                return;
            }
            Point rawP = info.getLocation();
            double relX = (rawP.x - logicalBounds.x) * ((double) frame.getWidth() / logicalBounds.width);
            double relY = (rawP.y - logicalBounds.y) * ((double) frame.getHeight() / logicalBounds.height);
            int px = (int) Math.round(relX);
            int py = (int) Math.round(relY);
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

    private static long computeFastHash2D(int[] pixels, int stride, int tx, int ty, int tw, int th) {
        long h = 0xcbf29ce484222325L;
        int endY = ty + th;
        int endX = tx + tw;
        // Bước nhảy 2x3 bắt nhạy cả con trỏ văn bản 1px và ký tự nhỏ mà vẫn giữ tốc độ cực cao trên int[]
        for (int y = ty; y < endY; y += 2) {
            int rowBase = y * stride;
            for (int x = tx; x < endX; x += 3) {
                h ^= (pixels[rowBase + x] & 0x00FFFFFFL);
                h *= 0x100000001b3L;
            }
        }
        return h;
    }

    private static long computeFastHash(int[] pixels, int length) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < length; i += 7) {
            h ^= (pixels[i] & 0x00FFFFFFL);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static byte[] compressJpegWithCtx(BufferedImage image, float quality, TileEncoderCtx ctx)
            throws IOException {
        ctx.buf.reset();
        if (ctx.writer == null || ctx.param == null) {
            ImageIO.write(image, "jpg", ctx.buf);
            return ctx.buf.toByteArray();
        }
        if (ctx.param.canWriteCompressed() && ctx.lastQuality != quality) {
            ctx.param.setCompressionQuality(quality);
            ctx.lastQuality = quality;
        }
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(ctx.buf)) {
            ctx.writer.setOutput(ios);
            try {
                ctx.writer.write(null, new IIOImage(image, null, null), ctx.param);
                ios.flush();
            } finally {
                ctx.writer.setOutput(null);
            }
        }
        return ctx.buf.toByteArray();
    }
}
