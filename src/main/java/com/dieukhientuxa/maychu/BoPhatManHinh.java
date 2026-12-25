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
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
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
 * Captures the Host desktop, overlays the live OS pointer, segments the frame into an 8x8 tile grid,
 * skips unchanged tiles via fast pixel-hash differencing, encodes JPEG tiles, and streams MTU-safe
 * UDP packets to the connected Client.
 */
public final class BoPhatManHinh {

    public static final int GRID_COLS = 8;
    public static final int GRID_ROWS = 8;
    public static final int TOTAL_TILES = GRID_COLS * GRID_ROWS;
    // Keyframe mỗi ~4 giây ở 60 FPS (tránh khựng hình định kỳ mà vẫn tự đồng bộ khi mất gói UDP)
    private static final int AUTO_KEYFRAME_INTERVAL = 240;
    private static final int ENCODE_WORKERS = Math.max(4, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    @FunctionalInterface
    public interface TcpTileSender {
        void sendTile(int frameId, int tileIdx, int tx, int ty, int tw, int th, int screenW, int screenH, byte[] jpegBytes) throws IOException;
    }

    private final Robot robot;
    private final Supplier<Rectangle> captureBoundsSupplier;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean udpPunchConfirmed = new AtomicBoolean(false);
    private final AtomicBoolean forceKeyframeFlag = new AtomicBoolean(true);
    private final AtomicLong totalBytesSent = new AtomicLong(0);
    private final AtomicLong totalFramesSent = new AtomicLong(0);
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
    }
    private final ThreadLocal<TileEncoderCtx> encoderCtxLocal = ThreadLocal.withInitial(TileEncoderCtx::new);

    private volatile DatagramSocket udpSocket;
    private volatile InetSocketAddress clientUdpTarget;
    private volatile TcpTileSender tcpTileSender;
    private volatile MaHoaPhien sessionCrypto;
    private volatile float jpegQuality = 0.58f;
    private volatile int targetFps = 60;
    private volatile boolean dirtyTilesOnly = true;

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
        stop();
        this.tcpTileSender = tcpFallbackSender;
        this.sessionCrypto = crypto;
        this.clientUdpTarget = initialTarget;
        this.udpPunchConfirmed.set(false);
        this.running.set(true);
        this.forceKeyframeFlag.set(true);
        this.totalBytesSent.set(0);
        this.totalFramesSent.set(0);

        int boundPort = 0;
        if (initialTarget != null) {
            DatagramSocket socket = new DatagramSocket(0);
            socket.setSendBufferSize(2 * 1024 * 1024);
            this.udpSocket = socket;
            boundPort = socket.getLocalPort();

            handshakeListenThread = new Thread(this::listenForClientUdpPunch, "DieuKhienTuXa-UDP-HostHandshake");
            handshakeListenThread.setDaemon(true);
            handshakeListenThread.start();
        } else {
            // Internet WebSocket / TCP-only cross-network mode: smooth up to 45 FPS with compact 50% JPEG tiles
            this.targetFps = Math.min(this.targetFps, 45);
            this.jpegQuality = Math.min(this.jpegQuality, 0.50f);
        }

        captureThread = new Thread(this::captureLoop, "DieuKhienTuXa-ScreenStreamer");
        captureThread.setDaemon(true);
        captureThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 2));
        captureThread.start();

        return boundPort;
    }

    public synchronized void stop() {
        running.set(false);
        udpPunchConfirmed.set(false);
        tcpTileSender = null;
        sessionCrypto = null;
        DatagramSocket sock = this.udpSocket;
        this.udpSocket = null;
        if (sock != null && !sock.isClosed()) {
            sock.close();
        }
        currentFps = 0.0;
        currentKbps = 0.0;
        lastActiveTiles = 0;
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
        this.dirtyTilesOnly = dirtyOnly;
        if (requestKeyframe) {
            this.forceKeyframeFlag.set(true);
        }
    }

    public void requestKeyframe() {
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

    private void listenForClientUdpPunch() {
        byte[] buf = new byte[256];
        while (running.get()) {
            DatagramSocket sock = this.udpSocket;
            if (sock == null || sock.isClosed()) {
                break;
            }
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String text = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                if (text.startsWith(BoMaHoaManhUdp.UDP_HELLO_PREFIX)) {
                    SocketAddress remote = pkt.getSocketAddress();
                    if (remote instanceof InetSocketAddress inetAddr) {
                        this.clientUdpTarget = inetAddr;
                        this.udpPunchConfirmed.set(true);
                        this.forceKeyframeFlag.set(true);
                    }
                }
            } catch (IOException ex) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void captureLoop() {
        long[] previousHashes = new long[TOTAL_TILES];
        Arrays.fill(previousHashes, Long.MIN_VALUE);

        BoChupManHinhNhanh fastCapture = new BoChupManHinhNhanh(robot);
        TileEncoderCtx mainEnc = encoderCtxLocal.get();
        BufferedImage reusableTileImg = null;
        int[] fallbackPixelBuf = null;
        int[] dirtyIdx = new int[TOTAL_TILES];
        int[] dirtyTx = new int[TOTAL_TILES];
        int[] dirtyTy = new int[TOTAL_TILES];
        int[] dirtyTw = new int[TOTAL_TILES];
        int[] dirtyTh = new int[TOTAL_TILES];
        BufferedImage[] dirtyImgs = new BufferedImage[TOTAL_TILES];
        byte[][] dirtyJpegs = new byte[TOTAL_TILES][];
        boolean[] dirtyEncrypted = new boolean[TOTAL_TILES];

        int frameCounter = 0;
        long statsWindowStart = System.nanoTime();
        long nextFrameDeadlineNs = statsWindowStart;
        long windowBytes = 0;
        int windowFrames = 0;

        TimerResolutionGuard timerGuard = TimerResolutionGuard.acquire1Ms();
        try {
            while (running.get()) {
                InetSocketAddress target = this.clientUdpTarget;
                DatagramSocket sock = this.udpSocket;
                TcpTileSender fallback = this.tcpTileSender;
                boolean useUdp = (target != null && sock != null && !sock.isClosed())
                        && (udpPunchConfirmed.get() || fallback == null);
                boolean canSend = useUdp || (fallback != null);

                if (canSend) {
                    try {
                        Rectangle captureRect = captureBoundsSupplier != null
                                ? captureBoundsSupplier.get()
                                : new Rectangle(0, 0, 1920, 1080);
                        int screenW = Math.max(64, captureRect.width);
                        int screenH = Math.max(64, captureRect.height);

                        if (screenW != lastScreenW || screenH != lastScreenH) {
                            lastScreenW = screenW;
                            lastScreenH = screenH;
                            Arrays.fill(previousHashes, Long.MIN_VALUE);
                            forceKeyframeFlag.set(true);
                        }

                        BufferedImage capture = fastCapture.capture(new Rectangle(
                                captureRect.x, captureRect.y, screenW, screenH));
                        if (capture == null) {
                            continue;
                        }
                        overlayCursorIndicator(capture, captureRect.x, captureRect.y);

                        frameCounter++;
                        boolean keyframe = forceKeyframeFlag.getAndSet(false)
                                || !dirtyTilesOnly
                                || (frameCounter % AUTO_KEYFRAME_INTERVAL == 1);

                        int sentTilesThisFrame = 0;
                        long sentBytesThisFrame = 0;

                        int baseTileW = screenW / GRID_COLS;
                        int baseTileH = screenH / GRID_ROWS;
                        int[] rawPixels = fastCapture.getLastPixelArray(capture);
                        int imgStride = capture.getWidth();
                        float qualityNow = this.jpegQuality;
                        int dirtyCount = 0;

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
                                    previousHashes[tileIdx] = hash;
                                    dirtyIdx[dirtyCount] = tileIdx;
                                    dirtyTx[dirtyCount] = tx;
                                    dirtyTy[dirtyCount] = ty;
                                    dirtyTw[dirtyCount] = tw;
                                    dirtyTh[dirtyCount] = th;
                                    dirtyImgs[dirtyCount] = capture.getSubimage(tx, ty, tw, th);
                                    dirtyJpegs[dirtyCount] = null;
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
                                    previousHashes[tileIdx] = hash;
                                    if (reusableTileImg == null
                                            || reusableTileImg.getWidth() != tw
                                            || reusableTileImg.getHeight() != th) {
                                        reusableTileImg = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
                                    }
                                    reusableTileImg.setRGB(0, 0, tw, th, fallbackPixelBuf, 0, tw);
                                    byte[] jpg = compressJpegWithCtx(reusableTileImg, qualityNow, mainEnc);
                                    dirtyIdx[dirtyCount] = tileIdx;
                                    dirtyTx[dirtyCount] = tx;
                                    dirtyTy[dirtyCount] = ty;
                                    dirtyTw[dirtyCount] = tw;
                                    dirtyTh[dirtyCount] = th;
                                    dirtyImgs[dirtyCount] = null;
                                    dirtyJpegs[dirtyCount] = jpg;
                                    dirtyCount++;
                                }
                            }
                        }

                        // Mã hóa JPEG + AES-256-GCM song song tối đa 8 luồng khi có >= 4 ô thay đổi (khóa mượt 60 FPS)
                        final MaHoaPhien cryptoForFrame = useUdp ? this.sessionCrypto : null;
                        final int curFrameId = frameCounter;
                        final boolean curKeyframe = keyframe;
                        if (rawPixels != null && dirtyCount > 0) {
                            if (dirtyCount <= 3) {
                                for (int i = 0; i < dirtyCount; i++) {
                                    byte[] jpg = compressJpegWithCtx(dirtyImgs[i], qualityNow, mainEnc);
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
                                    encodePool.execute(() -> {
                                        try {
                                            TileEncoderCtx ctx = encoderCtxLocal.get();
                                            for (int i = start; i < end; i++) {
                                                byte[] jpg = compressJpegWithCtx(dirtyImgs[i], qualityNow, ctx);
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
                                        } catch (Exception ignored) {
                                        } finally {
                                            latch.countDown();
                                        }
                                    });
                                }
                                latch.await();
                            }
                        }

                        for (int i = 0; i < dirtyCount; i++) {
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
                                List<byte[]> udpPackets = BoMaHoaManhUdp.encodeTile(
                                        curFrameId, tileIdx, curKeyframe, isEnc,
                                        tx, ty, tw, th, screenW, screenH, udpPayload
                                );
                                for (byte[] datagramBytes : udpPackets) {
                                    DatagramPacket packet = new DatagramPacket(datagramBytes, datagramBytes.length, target);
                                    sock.send(packet);
                                    sentBytesThisFrame += datagramBytes.length;
                                }
                            } else if (fallback != null) {
                                fallback.sendTile(curFrameId, tileIdx, tx, ty, tw, th, screenW, screenH, tilePayload);
                                sentBytesThisFrame += tilePayload.length + 24;
                            }
                            sentTilesThisFrame++;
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

                long frameBudgetNs = 1_000_000_000L / Math.max(10, targetFps);
                nextFrameDeadlineNs += frameBudgetNs;
                long remainNs = nextFrameDeadlineNs - nowNs;
                if (remainNs < -frameBudgetNs * 2L) {
                    // Nếu vừa khựng nặng (VD: UAC / GC pause), đặt lại mốc để không bắn dồn frame cũ
                    nextFrameDeadlineNs = nowNs;
                } else if (remainNs > 0L) {
                    if (remainNs > 1_200_000L) {
                        LockSupport.parkNanos(remainNs - 900_000L);
                    }
                    while (System.nanoTime() < nextFrameDeadlineNs && running.get()) {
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
     * Bật độ phân giải bộ đếm Windows 1 ms (winmm.dll timeBeginPeriod/timeEndPeriod) trong lúc truyền hình
     * để loại bỏ sai số ngủ lố ~15.6 ms và khóa nhịp 60.0 FPS ổn định.
     */
    private static final class TimerResolutionGuard implements AutoCloseable {
        private static final TimerResolutionGuard NOOP = new TimerResolutionGuard(null, null);
        private final Arena arena;
        private final MethodHandle endPeriod;

        private TimerResolutionGuard(Arena arena, MethodHandle endPeriod) {
            this.arena = arena;
            this.endPeriod = endPeriod;
        }

        static TimerResolutionGuard acquire1Ms() {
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
                int rc = (int) begin.invokeExact(1);
                if (rc == 0) {
                    return new TimerResolutionGuard(a, end);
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

    private static void overlayCursorIndicator(BufferedImage frame, int originX, int originY) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            if (info == null) {
                return;
            }
            Point rawP = info.getLocation();
            int px = rawP.x - originX;
            int py = rawP.y - originY;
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

    private static long computeFastHash2D(int[] pixels, int stride, int tx, int ty, int tw, int th) {
        long h = 0xcbf29ce484222325L;
        int endY = ty + th;
        int endX = tx + tw;
        // Bước nhảy nguyên tố 2x5 giúp băm siêu nhanh trực tiếp trên DataBufferInt mà vẫn bắt nhạy thay đổi nhỏ
        for (int y = ty; y < endY; y += 2) {
            int rowBase = y * stride;
            for (int x = tx; x < endX; x += 5) {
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
            ctx.writer.write(null, new IIOImage(image, null, null), ctx.param);
            ios.flush();
            ctx.writer.setOutput(null);
        }
        return ctx.buf.toByteArray();
    }
}
