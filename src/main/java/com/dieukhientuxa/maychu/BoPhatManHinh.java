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
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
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
    private static final int AUTO_KEYFRAME_INTERVAL = 50;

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

    private volatile DatagramSocket udpSocket;
    private volatile InetSocketAddress clientUdpTarget;
    private volatile TcpTileSender tcpTileSender;
    private volatile MaHoaPhien sessionCrypto;
    private volatile float jpegQuality = 0.62f;
    private volatile int targetFps = 36;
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
            // Internet WebSocket / TCP-only cross-network mode: smooth 28 FPS with compact 54% JPEG tiles
            this.targetFps = Math.min(this.targetFps, 28);
            this.jpegQuality = Math.min(this.jpegQuality, 0.54f);
        }

        captureThread = new Thread(this::captureLoop, "DieuKhienTuXa-ScreenStreamer");
        captureThread.setDaemon(true);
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

        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        ImageWriter reusableWriter = writers.hasNext() ? writers.next() : null;
        ImageWriteParam reusableParam = (reusableWriter != null) ? reusableWriter.getDefaultWriteParam() : null;
        ByteArrayOutputStream reusableJpegOut = new ByteArrayOutputStream(16384);
        BufferedImage reusableTileImg = null;

        int frameCounter = 0;
        long statsWindowStart = System.nanoTime();
        long windowBytes = 0;
        int windowFrames = 0;

        try {
            while (running.get()) {
                long frameStartNs = System.nanoTime();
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

                        BufferedImage capture = robot.createScreenCapture(new Rectangle(
                                captureRect.x, captureRect.y, screenW, screenH));
                        overlayCursorIndicator(capture, captureRect.x, captureRect.y);

                        frameCounter++;
                        boolean keyframe = forceKeyframeFlag.getAndSet(false)
                                || !dirtyTilesOnly
                                || (frameCounter % AUTO_KEYFRAME_INTERVAL == 1);

                        int sentTilesThisFrame = 0;
                        long sentBytesThisFrame = 0;

                        int baseTileW = screenW / GRID_COLS;
                        int baseTileH = screenH / GRID_ROWS;
                        int[] pixelBuf = null;

                        for (int row = 0; row < GRID_ROWS; row++) {
                            int ty = row * baseTileH;
                            int th = (row == GRID_ROWS - 1) ? (screenH - ty) : baseTileH;

                            for (int col = 0; col < GRID_COLS; col++) {
                                int tx = col * baseTileW;
                                int tw = (col == GRID_COLS - 1) ? (screenW - tx) : baseTileW;
                                int tileIdx = row * GRID_COLS + col;

                                int needed = tw * th;
                                if (pixelBuf == null || pixelBuf.length < needed) {
                                    pixelBuf = new int[needed];
                                }
                                capture.getRGB(tx, ty, tw, th, pixelBuf, 0, tw);
                                long hash = computeFastHash(pixelBuf, needed);

                                if (!keyframe && previousHashes[tileIdx] == hash) {
                                    continue;
                                }
                                previousHashes[tileIdx] = hash;

                                if (reusableTileImg == null
                                        || reusableTileImg.getWidth() != tw
                                        || reusableTileImg.getHeight() != th) {
                                    reusableTileImg = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
                                }
                                reusableTileImg.setRGB(0, 0, tw, th, pixelBuf, 0, tw);

                                byte[] jpegBytes = compressJpegFast(
                                        reusableTileImg, jpegQuality, reusableWriter, reusableParam, reusableJpegOut);

                                if (useUdp) {
                                    MaHoaPhien crypto = this.sessionCrypto;
                                    byte[] udpPayload = jpegBytes;
                                    boolean isEnc = false;
                                    if (crypto != null) {
                                        byte[] aad = new byte[]{BoMaHoaManhUdp.MAGIC_0, BoMaHoaManhUdp.MAGIC_1, (byte) tileIdx};
                                        udpPayload = crypto.encrypt(jpegBytes, aad);
                                        isEnc = true;
                                    }
                                    List<byte[]> udpPackets = BoMaHoaManhUdp.encodeTile(
                                            frameCounter,
                                            tileIdx,
                                            keyframe,
                                            isEnc,
                                            tx,
                                            ty,
                                            tw,
                                            th,
                                            screenW,
                                            screenH,
                                            udpPayload
                                    );
                                    for (byte[] datagramBytes : udpPackets) {
                                        DatagramPacket packet = new DatagramPacket(datagramBytes, datagramBytes.length, target);
                                        sock.send(packet);
                                        sentBytesThisFrame += datagramBytes.length;
                                    }
                                } else if (fallback != null) {
                                    fallback.sendTile(frameCounter, tileIdx, tx, ty, tw, th, screenW, screenH, jpegBytes);
                                    sentBytesThisFrame += jpegBytes.length + 24;
                                }
                                sentTilesThisFrame++;
                            }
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
                long spentNs = System.nanoTime() - frameStartNs;
                long sleepMs = (frameBudgetNs - spentNs) / 1_000_000L;
                if (sleepMs > 1) {
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } finally {
            if (reusableWriter != null) {
                reusableWriter.dispose();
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

    private static long computeFastHash(int[] pixels, int length) {
        long h = 0xcbf29ce484222325L;
        // Stride of 3 pixels inspects 33% of all pixels including fine text changes in <0.2ms
        for (int i = 0; i < length; i += 3) {
            h ^= (pixels[i] & 0x00FFFFFFL);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static byte[] compressJpegFast(
            BufferedImage image,
            float quality,
            ImageWriter writer,
            ImageWriteParam param,
            ByteArrayOutputStream buffer) throws IOException {
        buffer.reset();
        if (writer == null || param == null) {
            ImageIO.write(image, "jpg", buffer);
            return buffer.toByteArray();
        }
        if (param.canWriteCompressed()) {
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
        }
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(buffer)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(image, null, null), param);
            ios.flush();
            // Detach writer BEFORE ios closes so subsequent tiles never throw IOException("closed")
            writer.setOutput(null);
        }
        return buffer.toByteArray();
    }
}
