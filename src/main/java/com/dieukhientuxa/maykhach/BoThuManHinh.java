package com.dieukhientuxa.maykhach;

import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp.TileChunk;
import com.dieukhientuxa.baomat.MaHoaPhien;
import java.awt.Graphics2D;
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
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/**
 * Receives MTU-safe UDP tile chunks from the Host, reassembles multi-chunk JPEG tiles,
 * paints them onto a thread-safe master desktop canvas, and reports real-time FPS & bandwidth.
 */
public final class BoThuManHinh {

    private final Consumer<BufferedImage> onFrameUpdated;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong totalBytesReceived = new AtomicLong(0);
    private final AtomicLong totalFramesObserved = new AtomicLong(0);
    private final Object canvasLock = new Object();

    private volatile DatagramSocket socket;
    private volatile MaHoaPhien sessionCrypto;
    private volatile BufferedImage canvas;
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

    public void setSessionCrypto(MaHoaPhien sessionCrypto) {
        this.sessionCrypto = sessionCrypto;
    }

    public synchronized int openSocket() throws IOException {
        stop();
        DatagramSocket ds = new DatagramSocket(0);
        ds.setReceiveBufferSize(2 * 1024 * 1024);
        this.socket = ds;
        this.running.set(true);
        this.totalBytesReceived.set(0);
        this.totalFramesObserved.set(0);

        receiveThread = new Thread(this::receiveLoop, "DieuKhienTuXa-UDP-Receiver");
        receiveThread.setDaemon(true);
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
        running.set(false);
        sessionCrypto = null;
        DatagramSocket ds = this.socket;
        this.socket = null;
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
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
        return new ThongKeLuong(
                currentFps,
                rttMs,
                currentKbps,
                activeTilesLastFrame,
                totalFramesObserved.get(),
                totalBytesReceived.get(),
                remoteW,
                remoteH
        );
    }

    private void receiveLoop() {
        byte[] recvBuf = new byte[BoMaHoaManhUdp.MAX_PACKET_SIZE + 64];
        Map<Long, PartialTile> partials = new LinkedHashMap<>();

        int currentObservedFrame = -1;
        int tilesInCurrentFrame = 0;
        long windowStartNs = System.nanoTime();
        long windowBytes = 0;
        int windowFrames = 0;

        while (running.get()) {
            DatagramSocket ds = this.socket;
            if (ds == null || ds.isClosed()) {
                break;
            }
            try {
                DatagramPacket packet = new DatagramPacket(recvBuf, recvBuf.length);
                ds.receive(packet);
                int len = packet.getLength();
                totalBytesReceived.addAndGet(len);
                windowBytes += len;

                TileChunk chunk = BoMaHoaManhUdp.decodeChunk(packet.getData(), len);
                if (chunk == null) {
                    continue;
                }

                if (chunk.frameId() != currentObservedFrame) {
                    if (currentObservedFrame != -1) {
                        activeTilesLastFrame = tilesInCurrentFrame;
                        totalFramesObserved.incrementAndGet();
                        windowFrames++;
                    }
                    currentObservedFrame = chunk.frameId();
                    tilesInCurrentFrame = 0;
                    pruneStalePartials(partials, currentObservedFrame - 6);
                }

                byte[] completeJpeg;
                if (chunk.chunkCount() == 1) {
                    completeJpeg = chunk.data();
                } else {
                    long key = (((long) chunk.frameId()) << 16) | (chunk.tileIndex() & 0xFFFFL);
                    PartialTile partial = partials.computeIfAbsent(key,
                            k -> new PartialTile(chunk.frameId(), chunk.chunkCount()));
                    completeJpeg = partial.accept(chunk.chunkIndex(), chunk.data());
                    if (completeJpeg != null) {
                        partials.remove(key);
                    }
                }

                if (completeJpeg != null) {
                    if (chunk.encrypted()) {
                        MaHoaPhien crypto = this.sessionCrypto;
                        if (crypto == null) {
                            continue;
                        }
                        byte[] aad = new byte[]{BoMaHoaManhUdp.MAGIC_0, BoMaHoaManhUdp.MAGIC_1, (byte) chunk.tileIndex()};
                        try {
                            completeJpeg = crypto.decrypt(completeJpeg, aad);
                        } catch (IOException decryptErr) {
                            continue;
                        }
                    }
                    tilesInCurrentFrame++;
                    applyTileToCanvas(chunk, completeJpeg);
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
                if (!running.get()) {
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
        int wireBytes = jpegBytes.length + 24;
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

    private void applyTileToCanvas(TileChunk chunk, byte[] jpegBytes) {
        try {
            BufferedImage tileImg = ImageIO.read(new ByteArrayInputStream(jpegBytes));
            if (tileImg == null) {
                return;
            }
            BufferedImage updatedCanvas;
            synchronized (canvasLock) {
                if (canvas == null
                        || canvas.getWidth() != chunk.screenW()
                        || canvas.getHeight() != chunk.screenH()) {
                    canvas = new BufferedImage(chunk.screenW(), chunk.screenH(), BufferedImage.TYPE_INT_RGB);
                    remoteW = chunk.screenW();
                    remoteH = chunk.screenH();
                }
                Graphics2D g2 = canvas.createGraphics();
                try {
                    g2.drawImage(tileImg, chunk.tileX(), chunk.tileY(), chunk.tileW(), chunk.tileH(), null);
                } finally {
                    g2.dispose();
                }
                updatedCanvas = canvas;
            }
            if (onFrameUpdated != null) {
                onFrameUpdated.accept(updatedCanvas);
            }
        } catch (IOException ignored) {
        }
    }

    private static void pruneStalePartials(Map<Long, PartialTile> map, int minFrameId) {
        if (map.size() <= 64) {
            return;
        }
        Iterator<Map.Entry<Long, PartialTile>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().frameId < minFrameId) {
                it.remove();
            }
        }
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
