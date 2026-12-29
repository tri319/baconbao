package com.dieukhientuxa.maykhach;

import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp.TileChunk;
import com.dieukhientuxa.baomat.MaHoaPhien;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Transparency;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * Receives MTU-safe UDP tile chunks from the Host, reassembles multi-chunk JPEG tiles,
 * paints them onto a thread-safe master desktop canvas, and reports real-time FPS & bandwidth.
 */
public final class BoThuManHinh {

    private static final int DECODE_WORKERS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));

    private final Consumer<BufferedImage> onFrameUpdated;
    private volatile Runnable onPacketLossDetected;
    private volatile AtomicBoolean activeRunFlag = new AtomicBoolean(false);
    private final AtomicLong totalBytesReceived = new AtomicLong(0);
    private final AtomicLong totalFramesObserved = new AtomicLong(0);
    private final Object canvasLock = new Object();
    private final int[] lastAppliedTileFrame = new int[256];
    private final List<ImageReader> workerReaders = new CopyOnWriteArrayList<>();
    private final ThreadLocal<ImageReader> threadLocalReader = ThreadLocal.withInitial(() -> {
        Iterator<ImageReader> it = ImageIO.getImageReadersByFormatName("jpg");
        ImageReader r = it.hasNext() ? it.next() : null;
        if (r != null) {
            workerReaders.add(r);
        }
        return r;
    });
    private volatile ExecutorService decodePool;
    private volatile long lastUiNotifyNs = 0L;

    private volatile DatagramSocket socket;
    private volatile MaHoaPhien sessionCrypto;
    private volatile BufferedImage canvas;
    private Graphics2D canvasGraphics;
    private volatile long lastPacketTimeNs = 0L;
    private volatile double currentFps;
    private volatile double currentKbps;
    private volatile int activeTilesLastFrame;
    private volatile int remoteW;
    private volatile int remoteH;
    private volatile int lastDirectFrameId = -1;
    private volatile int directTilesInFrame = 0;
    private volatile long directWindowStartNs = System.nanoTime();
    private volatile long directWindowBytes = 0;
    private volatile int directWindowFrames = 0;

    private Thread receiveThread;

    public BoThuManHinh(Consumer<BufferedImage> onFrameUpdated) {
        this.onFrameUpdated = onFrameUpdated;
    }

    public Object getCanvasLock() {
        return canvasLock;
    }

    public void setSessionCrypto(MaHoaPhien sessionCrypto) {
        this.sessionCrypto = sessionCrypto;
    }

    public void setOnPacketLossDetected(Runnable onPacketLossDetected) {
        this.onPacketLossDetected = onPacketLossDetected;
    }

    public long getTotalFramesObserved() {
        return totalFramesObserved.get();
    }

    public synchronized int openSocket() throws IOException {
        MaHoaPhien preservedCrypto = this.sessionCrypto;
        stop();
        this.sessionCrypto = preservedCrypto;
        DatagramSocket ds = new DatagramSocket(0);
        ds.setReceiveBufferSize(4 * 1024 * 1024);
        this.socket = ds;
        AtomicBoolean runFlag = new AtomicBoolean(true);
        this.activeRunFlag = runFlag;
        this.totalBytesReceived.set(0);
        this.totalFramesObserved.set(0);
        synchronized (canvasLock) {
            java.util.Arrays.fill(lastAppliedTileFrame, -1);
        }
        this.decodePool = new ThreadPoolExecutor(
                DECODE_WORKERS, DECODE_WORKERS,
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(256),
                r -> {
                    Thread t = new Thread(r, "DieuKhienTuXa-TileDec");
                    t.setDaemon(true);
                    t.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );

        receiveThread = new Thread(() -> receiveLoop(runFlag, ds), "DieuKhienTuXa-UDP-Receiver");
        receiveThread.setDaemon(true);
        receiveThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 2));
        receiveThread.start();
        return ds.getLocalPort();
    }

    /**
     * Sends a lightweight UDP registration datagram to the Host's UDP streaming port so
     * firewalls/NATs open the return path and Host learns the exact Client UDP endpoint.
     */
    public void sendUdpReadyPunch(String hostIp, int hostUdpPort) {
        DatagramSocket ds = this.socket;
        if (ds == null || ds.isClosed() || hostUdpPort <= 0) {
            return;
        }
        try {
            byte[] payload = (BoMaHoaManhUdp.UDP_HELLO_PREFIX + ds.getLocalPort()).getBytes(StandardCharsets.UTF_8);
            InetSocketAddress target = new InetSocketAddress(hostIp, hostUdpPort);
            DatagramPacket pkt = new DatagramPacket(payload, payload.length, target);
            ds.send(pkt);
            ds.send(pkt);
        } catch (IOException ignored) {
        }
    }

    public synchronized void stop() {
        activeRunFlag.set(false);
        sessionCrypto = null;
        DatagramSocket ds = this.socket;
        this.socket = null;
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
        Thread rx = this.receiveThread;
        this.receiveThread = null;
        if (rx != null && rx != Thread.currentThread()) {
            rx.interrupt();
            try {
                rx.join(350);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        ExecutorService pool = this.decodePool;
        this.decodePool = null;
        if (pool != null) {
            pool.shutdownNow();
            try {
                pool.awaitTermination(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (canvasLock) {
            if (canvasGraphics != null) {
                canvasGraphics.dispose();
                canvasGraphics = null;
            }
            canvas = null;
            java.util.Arrays.fill(lastAppliedTileFrame, -1);
        }
        for (ImageReader r : workerReaders) {
            try {
                r.setInput(null);
                r.dispose();
            } catch (Exception ignored) {
            }
        }
        workerReaders.clear();
        lastDirectFrameId = -1;
        directTilesInFrame = 0;
        directWindowBytes = 0;
        directWindowFrames = 0;
        directWindowStartNs = System.nanoTime();
        lastPacketTimeNs = 0L;
        activeTilesLastFrame = 0;
        remoteW = 0;
        remoteH = 0;
        currentFps = 0.0;
        currentKbps = 0.0;
    }

    public BufferedImage getCanvasSnapshot() {
        synchronized (canvasLock) {
            if (canvas == null) {
                return null;
            }
            BufferedImage copy = new BufferedImage(canvas.getWidth(), canvas.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = copy.createGraphics();
            try {
                g2.drawImage(canvas, 0, 0, null);
            } finally {
                g2.dispose();
            }
            return copy;
        }
    }

    public BufferedImage getLiveCanvas() {
        return canvas;
    }

    public ThongKeLuong snapshotStats(double rttMs) {
        long lastNs = this.lastPacketTimeNs;
        boolean stale = (lastNs == 0L) || ((System.nanoTime() - lastNs) > 1_800_000_000L);
        return new ThongKeLuong(
                stale ? 0.0 : currentFps,
                rttMs,
                stale ? 0.0 : currentKbps,
                stale ? 0 : activeTilesLastFrame,
                totalFramesObserved.get(),
                totalBytesReceived.get(),
                remoteW,
                remoteH
        );
    }

    private void receiveLoop(AtomicBoolean runFlag, DatagramSocket ds) {
        byte[] recvBuf = new byte[BoMaHoaManhUdp.MAX_PACKET_SIZE + 64];
        Map<Long, PartialTile> partials = new LinkedHashMap<>();
        int[] lastTileFrame = new int[256];
        java.util.Arrays.fill(lastTileFrame, -1);

        int highestObservedFrame = -1;
        int tilesInCurrentFrame = 0;
        long windowStartNs = System.nanoTime();
        long windowBytes = 0;
        int windowFrames = 0;

        while (runFlag.get() && !ds.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(recvBuf, recvBuf.length);
                ds.receive(packet);
                if (!runFlag.get()) {
                    break;
                }
                int len = packet.getLength();
                lastPacketTimeNs = System.nanoTime();
                totalBytesReceived.addAndGet(len);
                windowBytes += len;

                TileChunk chunk = BoMaHoaManhUdp.decodeChunk(packet.getData(), len);
                if (chunk == null) {
                    continue;
                }

                // Phát hiện gói đến trễ/đảo thứ tự: chỉ tăng FPS khi frameId tiến lên và bỏ ô ảnh cũ hơn
                if (chunk.frameId() > highestObservedFrame) {
                    if (highestObservedFrame != -1) {
                        activeTilesLastFrame = tilesInCurrentFrame;
                        totalFramesObserved.incrementAndGet();
                        windowFrames++;
                    }
                    highestObservedFrame = chunk.frameId();
                    tilesInCurrentFrame = 0;
                    if (pruneStalePartials(partials, highestObservedFrame - 4)) {
                        Runnable lossCb = this.onPacketLossDetected;
                        if (lossCb != null) {
                            lossCb.run();
                        }
                    }
                } else if (highestObservedFrame - chunk.frameId() > 6) {
                    continue;
                }

                int tIdx = chunk.tileIndex() & 0xFF;
                if (chunk.frameId() < lastTileFrame[tIdx]) {
                    continue;
                }

                byte[] completePayload;
                if (chunk.chunkCount() == 1) {
                    completePayload = chunk.data();
                } else {
                    long key = (((long) chunk.frameId()) << 16) | (tIdx & 0xFFFFL);
                    PartialTile partial = partials.computeIfAbsent(key,
                            k -> new PartialTile(chunk.frameId(), chunk.chunkCount()));
                    completePayload = partial.accept(chunk.chunkIndex(), chunk.data());
                    if (completePayload != null) {
                        partials.remove(key);
                    }
                }

                if (completePayload != null) {
                    MaHoaPhien crypto = this.sessionCrypto;
                    if (crypto != null && !chunk.encrypted()) {
                        continue;
                    }
                    if (chunk.encrypted() && crypto == null) {
                        continue;
                    }
                    lastTileFrame[tIdx] = chunk.frameId();
                    if (chunk.frameId() == highestObservedFrame) {
                        tilesInCurrentFrame++;
                    }
                    final TileChunk finalChunk = chunk;
                    final byte[] rawTileData = completePayload;
                    final MaHoaPhien finalCrypto = crypto;
                    ExecutorService pool = this.decodePool;
                    if (pool != null && !pool.isShutdown()) {
                        try {
                            pool.execute(() -> decryptAndApplyUdpTile(runFlag, finalChunk, rawTileData, finalCrypto));
                        } catch (java.util.concurrent.RejectedExecutionException ignored) {
                        }
                    } else {
                        decryptAndApplyUdpTile(runFlag, finalChunk, rawTileData, finalCrypto);
                    }
                }

                long nowNs = System.nanoTime();
                double elapsedSec = (nowNs - windowStartNs) / 1_000_000_000.0;
                if (elapsedSec >= 0.75) {
                    currentFps = windowFrames / elapsedSec;
                    currentKbps = (windowBytes / 1024.0) / elapsedSec;
                    windowBytes = 0;
                    windowFrames = 0;
                    windowStartNs = nowNs;
                }
            } catch (IOException ex) {
                if (!runFlag.get()) {
                    break;
                }
            }
        }
    }

    /**
     * Applies a complete JPEG dirty-tile received over TCP / WebSocket cross-network tunnel,
     * updating the master canvas and real-time FPS/KB/s telemetry identically to UDP tiles.
     */
    public void acceptDirectTcpTile(
            int frameId,
            int tileIndex,
            int tileX,
            int tileY,
            int tileW,
            int tileH,
            int screenW,
            int screenH,
            byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length == 0) {
            return;
        }
        if (screenW <= 0 || screenH <= 0 || screenW > 16384 || screenH > 16384
                || tileW <= 0 || tileH <= 0 || tileX < 0 || tileY < 0
                || tileX + tileW > screenW || tileY + tileH > screenH) {
            return;
        }
        int wireBytes = jpegBytes.length + 24;
        lastPacketTimeNs = System.nanoTime();
        totalBytesReceived.addAndGet(wireBytes);
        directWindowBytes += wireBytes;

        if (frameId != lastDirectFrameId) {
            if (lastDirectFrameId != -1) {
                activeTilesLastFrame = directTilesInFrame;
                totalFramesObserved.incrementAndGet();
                directWindowFrames++;
            }
            lastDirectFrameId = frameId;
            directTilesInFrame = 0;
        }
        directTilesInFrame++;

        TileChunk synthetic = new TileChunk(
                frameId, tileIndex, false, false, tileX, tileY, tileW, tileH, screenW, screenH, 0, 1, jpegBytes);
        applyTileToCanvas(synthetic, jpegBytes);

        long nowNs = System.nanoTime();
        double elapsedSec = (nowNs - directWindowStartNs) / 1_000_000_000.0;
        if (elapsedSec >= 0.75) {
            currentFps = directWindowFrames / elapsedSec;
            currentKbps = (directWindowBytes / 1024.0) / elapsedSec;
            directWindowBytes = 0;
            directWindowFrames = 0;
            directWindowStartNs = nowNs;
        }
    }

    private void decryptAndApplyUdpTile(AtomicBoolean runFlag, TileChunk chunk, byte[] payload, MaHoaPhien crypto) {
        if (!runFlag.get()) {
            return;
        }
        byte[] jpegBytes = payload;
        if (chunk.encrypted()) {
            if (crypto == null) {
                return;
            }
            byte[] aad = MaHoaPhien.buildUdpTileAad(chunk.frameId(), chunk.tileIndex(), chunk.keyframe());
            try {
                jpegBytes = crypto.decrypt(payload, aad);
            } catch (IOException decryptErr) {
                return;
            }
        }
        if (runFlag.get()) {
            applyTileToCanvas(chunk, jpegBytes);
        }
    }

    private void applyTileToCanvas(TileChunk chunk, byte[] jpegBytes) {
        try {
            BufferedImage tileImg = decodeJpegFast(jpegBytes);
            if (tileImg == null) {
                return;
            }
            BufferedImage updatedCanvas;
            int tIdx = chunk.tileIndex() & 0xFF;
            boolean isFullFrame = (chunk.tileX() == 0 && chunk.tileY() == 0
                    && chunk.tileW() == chunk.screenW() && chunk.tileH() == chunk.screenH());
            synchronized (canvasLock) {
                if (!isFullFrame && chunk.frameId() < lastAppliedTileFrame[tIdx]) {
                    return;
                }
                if (canvas == null
                        || canvas.getWidth() != chunk.screenW()
                        || canvas.getHeight() != chunk.screenH()) {
                    if (canvasGraphics != null) {
                        canvasGraphics.dispose();
                        canvasGraphics = null;
                    }
                    canvas = createFastCanvas(chunk.screenW(), chunk.screenH());
                    canvasGraphics = canvas.createGraphics();
                    remoteW = chunk.screenW();
                    remoteH = chunk.screenH();
                    java.util.Arrays.fill(lastAppliedTileFrame, -1);
                }
                if (canvasGraphics == null) {
                    canvasGraphics = canvas.createGraphics();
                }
                canvasGraphics.drawImage(tileImg, chunk.tileX(), chunk.tileY(), chunk.tileW(), chunk.tileH(), null);
                if (isFullFrame) {
                    java.util.Arrays.fill(lastAppliedTileFrame, chunk.frameId());
                } else {
                    lastAppliedTileFrame[tIdx] = chunk.frameId();
                }
                updatedCanvas = canvas;
            }
            long nowNs = System.nanoTime();
            if (onFrameUpdated != null && (isFullFrame || (nowNs - lastUiNotifyNs) >= 14_000_000L)) {
                lastUiNotifyNs = nowNs;
                onFrameUpdated.accept(updatedCanvas);
            }
        } catch (IOException ignored) {
        }
    }

    private BufferedImage decodeJpegFast(byte[] jpegBytes) throws IOException {
        ImageReader reader = threadLocalReader.get();
        if (reader == null) {
            return ImageIO.read(new ByteArrayInputStream(jpegBytes));
        }
        try (MemoryCacheImageInputStream iis = new MemoryCacheImageInputStream(new ByteArrayInputStream(jpegBytes))) {
            reader.setInput(iis, true, true);
            try {
                return reader.read(0);
            } catch (IOException ex) {
                reader.reset();
                throw ex;
            } finally {
                reader.setInput(null);
            }
        }
    }

    private static BufferedImage createFastCanvas(int width, int height) {
        try {
            if (!GraphicsEnvironment.isHeadless()) {
                return GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getDefaultScreenDevice()
                        .getDefaultConfiguration()
                        .createCompatibleImage(width, height, Transparency.OPAQUE);
            }
        } catch (Exception ignored) {
        }
        return new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    }

    private static boolean pruneStalePartials(Map<Long, PartialTile> map, int minFrameId) {
        if (map.isEmpty()) {
            return false;
        }
        boolean droppedAny = false;
        Iterator<Map.Entry<Long, PartialTile>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().frameId < minFrameId) {
                it.remove();
                droppedAny = true;
            }
        }
        return droppedAny;
    }

    private static final class PartialTile {
        final int frameId;
        final byte[][] parts;
        int receivedCount;

        PartialTile(int frameId, int chunkCount) {
            this.frameId = frameId;
            this.parts = new byte[chunkCount][];
        }

        byte[] accept(int index, byte[] data) {
            if (index < 0 || index >= parts.length || parts[index] != null) {
                return null;
            }
            parts[index] = data;
            receivedCount++;
            if (receivedCount < parts.length) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(parts.length * BoMaHoaManhUdp.MAX_CHUNK_PAYLOAD);
            for (byte[] p : parts) {
                out.write(p, 0, p.length);
            }
            return out.toByteArray();
        }
    }
}
