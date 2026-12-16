package com.baconbao.host.stream;

import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.StreamControlCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpCodec;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.common.protocol.UdpTilePacket;
import com.baconbao.host.stream.AdaptiveController.QualityLevel;
import com.baconbao.host.stream.TileDifferencer.DiffResult;
import com.baconbao.host.stream.TileDifferencer.DirtyTile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Captures, diffs, compresses dirty tiles to JPEG, chunks them to MTU-safe {@code <= 1200B}
 * UDP datagrams, and paces frames according to {@link AdaptiveController}.
 */
public class UdpStreamSender {

    public static final int SEND_BUFFER_SIZE = 2 * 1024 * 1024;
    public static final int KEYFRAME_INTERVAL = 60;

    @FunctionalInterface
    public interface TcpControlSender {
        void send(TcpPacket packet) throws IOException;
    }

    @FunctionalInterface
    public interface LogListener {
        void onLog(String message);
    }

    private final ScreenCapturer capturer;
    private final TileDifferencer differencer;
    private final AdaptiveController adaptiveController;
    private final TcpControlSender tcpSender;
    private final LogListener logListener;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean keyframeRequested = new AtomicBoolean(true);

    private DatagramSocket socket;
    private volatile InetSocketAddress targetAddress;
    private volatile BiConsumer<UdpPunchPacket, InetSocketAddress> punchPacketListener;
    private Thread senderThread;
    private Thread punchListenerThread;

    public UdpStreamSender(
            ScreenCapturer capturer,
            TileDifferencer differencer,
            AdaptiveController adaptiveController,
            TcpControlSender tcpSender,
            LogListener logListener) {
        this.capturer = Objects.requireNonNull(capturer, "capturer must not be null");
        this.differencer = Objects.requireNonNull(differencer, "differencer must not be null");
        this.adaptiveController = Objects.requireNonNull(adaptiveController, "adaptiveController must not be null");
        this.tcpSender = Objects.requireNonNull(tcpSender, "tcpSender must not be null");
        this.logListener = Objects.requireNonNull(logListener, "logListener must not be null");
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Opens (or reuses) the bound {@link DatagramSocket} so NAT hole punching and streaming
     * share the exact same source UDP port.
     */
    public synchronized DatagramSocket openSocket() throws SocketException {
        if (socket == null || socket.isClosed()) {
            DatagramSocket udpSocket = new DatagramSocket();
            udpSocket.setSendBufferSize(SEND_BUFFER_SIZE);
            this.socket = udpSocket;
        }
        return this.socket;
    }

    /**
     * Updates the destination UDP endpoint dynamically (used when switching between Relay and P2P).
     */
    public void setTargetAddress(InetSocketAddress targetAddress) {
        this.targetAddress = Objects.requireNonNull(targetAddress, "targetAddress must not be null");
    }

    public InetSocketAddress getTargetAddress() {
        return targetAddress;
    }

    /**
     * Registers a listener for incoming 12-byte {@link UdpPunchPacket}s on the sender socket.
     */
    public synchronized void setPunchPacketListener(BiConsumer<UdpPunchPacket, InetSocketAddress> listener) {
        this.punchPacketListener = listener;
        if (listener != null && socket != null && !socket.isClosed()
                && (punchListenerThread == null || !punchListenerThread.isAlive())) {
            DatagramSocket activeSocket = socket;
            punchListenerThread = new Thread(() -> punchListenLoop(activeSocket), "BaconBao-UDP-SenderPunch");
            punchListenerThread.setDaemon(true);
            punchListenerThread.start();
        }
    }

    /**
     * Sends a raw UDP datagram (e.g., {@link UdpPunchPacket}) from this sender's bound socket.
     */
    public void sendDatagram(byte[] data, InetSocketAddress destination) throws IOException {
        DatagramSocket s = this.socket;
        if (s != null && !s.isClosed() && destination != null) {
            s.send(new DatagramPacket(data, data.length, destination));
        }
    }

    /**
     * Starts streaming screen tiles over UDP to {@code clientAddress:clientUdpPort}.
     */
    public synchronized void start(int sessionId, InetAddress clientAddress, int clientUdpPort) throws IOException {
        Objects.requireNonNull(clientAddress, "clientAddress must not be null");
        if (clientUdpPort < 1 || clientUdpPort > 65_535) {
            throw new IllegalArgumentException("Invalid client UDP port: " + clientUdpPort);
        }

        stop();
        openSocket();
        startStreaming(sessionId, new InetSocketAddress(clientAddress, clientUdpPort));
    }

    /**
     * Starts the capture/encode/send loop using the existing socket and initial {@code target}.
     */
    public synchronized void startStreaming(int sessionId, InetSocketAddress initialTarget) throws IOException {
        Objects.requireNonNull(initialTarget, "initialTarget must not be null");
        stopStreamLoopOnly();
        DatagramSocket udpSocket = openSocket();

        this.targetAddress = initialTarget;
        this.differencer.reset();
        this.adaptiveController.reset();
        this.keyframeRequested.set(true);
        this.running.set(true);

        senderThread = new Thread(
                () -> streamLoop(sessionId, udpSocket),
                "BaconBao-UDP-Sender");
        senderThread.setDaemon(true);
        senderThread.start();
    }

    /**
     * Schedules the next frame to refresh all tiles (keyframe).
     */
    public void requestKeyframe() {
        keyframeRequested.set(true);
    }

    /**
     * Stops the UDP stream sender loop, punch listener, and closes the underlying datagram socket.
     */
    public synchronized void stop() {
        stopStreamLoopOnly();
        punchPacketListener = null;
        if (socket != null) {
            socket.close();
            socket = null;
        }
        if (punchListenerThread != null && punchListenerThread != Thread.currentThread()) {
            punchListenerThread.interrupt();
            try {
                punchListenerThread.join(300);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            punchListenerThread = null;
        }
    }

    private synchronized void stopStreamLoopOnly() {
        running.set(false);
        if (senderThread != null && senderThread != Thread.currentThread()) {
            senderThread.interrupt();
            try {
                senderThread.join(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            senderThread = null;
        }
    }

    private void punchListenLoop(DatagramSocket udpSocket) {
        byte[] buf = new byte[64];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        while (!udpSocket.isClosed() && punchPacketListener != null) {
            try {
                packet.setLength(buf.length);
                udpSocket.receive(packet);
                if (UdpPunchPacket.isPunchPacket(packet.getData(), packet.getLength())
                        && packet.getSocketAddress() instanceof InetSocketAddress sender) {
                    BiConsumer<UdpPunchPacket, InetSocketAddress> listener = this.punchPacketListener;
                    if (listener != null) {
                        listener.accept(
                                UdpPunchPacket.decode(packet.getData(), packet.getLength()),
                                sender);
                    }
                }
            } catch (IllegalArgumentException ignored) {
            } catch (IOException ex) {
                if (udpSocket.isClosed() || punchPacketListener == null) {
                    break;
                }
            }
        }
    }

    private void streamLoop(int sessionId, DatagramSocket udpSocket) {
        ImageWriter jpegWriter = createJpegWriter();
        ByteArrayOutputStream jpegBuffer = new ByteArrayOutputStream(16_384);

        int frameId = 0;
        int lastWidth = -1;
        int lastHeight = -1;

        try {
            while (running.get() && !udpSocket.isClosed()) {
                long frameStartNanos = System.nanoTime();

                QualityLevel qualityLevel = adaptiveController.getCurrentLevel();
                float scale = qualityLevel.getScale();
                float jpegQuality = qualityLevel.getJpegQuality();
                int targetFps = qualityLevel.getTargetFps();

                BufferedImage frame = capturer.capture(scale);
                int frameW = frame.getWidth();
                int frameH = frame.getHeight();

                boolean resolutionChanged = (frameW != lastWidth || frameH != lastHeight);
                if (resolutionChanged) {
                    lastWidth = frameW;
                    lastHeight = frameH;
                    byte[] screenInfoPayload = StreamControlCodec.encodeScreenInfo(
                            frameW, frameH, TileDifferencer.TILE_SIZE);
                    tcpSender.send(new TcpPacket(PacketType.STREAM_CONTROL, screenInfoPayload));
                }

                boolean periodicKeyframe = (frameId % KEYFRAME_INTERVAL == 0);
                boolean manualKeyframe = keyframeRequested.getAndSet(false);
                boolean forceKeyframe = resolutionChanged || periodicKeyframe || manualKeyframe;

                DiffResult diff = differencer.diff(frame, forceKeyframe);
                int flags = forceKeyframe ? UdpTilePacket.FLAG_KEYFRAME : 0;

                for (DirtyTile tile : diff.dirtyTiles()) {
                    if (!running.get() || udpSocket.isClosed()) {
                        break;
                    }
                    byte[] jpegBytes = compressJpeg(tile.tileImage(), jpegQuality, jpegWriter, jpegBuffer);
                    InetSocketAddress target = this.targetAddress;
                    if (target != null) {
                        sendTileChunks(
                                udpSocket,
                                target,
                                sessionId,
                                frameId,
                                tile,
                                flags,
                                jpegBytes);
                    }
                }

                frameId++;
                sleepToMaintainFps(frameStartNanos, targetFps);
            }
        } catch (IOException ex) {
            if (running.get()) {
                logListener.onLog("UDP stream sender stopped due to I/O error: " + ex.getMessage());
            }
        } catch (RuntimeException ex) {
            if (running.get()) {
                logListener.onLog("UDP stream sender error: " + ex.getMessage());
            }
        } finally {
            jpegWriter.dispose();
        }
    }

    private static void sendTileChunks(
            DatagramSocket udpSocket,
            InetSocketAddress target,
            int sessionId,
            int frameId,
            DirtyTile tile,
            int flags,
            byte[] jpegBytes) throws IOException {
        int totalChunks = Math.max(
                1,
                (jpegBytes.length + UdpTilePacket.MAX_PAYLOAD_SIZE - 1) / UdpTilePacket.MAX_PAYLOAD_SIZE);

        for (int chunkIndex = 0; chunkIndex < totalChunks; chunkIndex++) {
            int offset = chunkIndex * UdpTilePacket.MAX_PAYLOAD_SIZE;
            int chunkLen = Math.min(UdpTilePacket.MAX_PAYLOAD_SIZE, jpegBytes.length - offset);
            byte[] chunkData = new byte[chunkLen];
            if (chunkLen > 0) {
                System.arraycopy(jpegBytes, offset, chunkData, 0, chunkLen);
            }

            UdpTilePacket packet = new UdpTilePacket(
                    sessionId,
                    frameId,
                    tile.tileIndex(),
                    chunkIndex,
                    totalChunks,
                    tile.tileX(),
                    tile.tileY(),
                    flags,
                    chunkData);

            byte[] wireBytes = UdpCodec.encode(packet);
            DatagramPacket datagram = new DatagramPacket(wireBytes, wireBytes.length, target);
            udpSocket.send(datagram);
        }
    }

    private static byte[] compressJpeg(
            BufferedImage tileImage,
            float quality,
            ImageWriter writer,
            ByteArrayOutputStream jpegBuffer) throws IOException {
        jpegBuffer.reset();
        ImageWriteParam writeParam = writer.getDefaultWriteParam();
        writeParam.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        writeParam.setCompressionQuality(quality);

        try (MemoryCacheImageOutputStream outputStream = new MemoryCacheImageOutputStream(jpegBuffer)) {
            writer.setOutput(outputStream);
            writer.write(null, new IIOImage(tileImage, null, null), writeParam);
            outputStream.flush();
        } finally {
            writer.setOutput(null);
        }
        return jpegBuffer.toByteArray();
    }

    private static ImageWriter createJpegWriter() {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("No JPEG ImageWriter available");
        }
        return writers.next();
    }

    private static void sleepToMaintainFps(long frameStartNanos, int targetFps) {
        long frameBudgetNanos = 1_000_000_000L / Math.max(1, targetFps);
        long elapsedNanos = System.nanoTime() - frameStartNanos;
        long remainingNanos = frameBudgetNanos - elapsedNanos;
        if (remainingNanos <= 0) {
            return;
        }
        long millis = remainingNanos / 1_000_000L;
        int nanos = (int) (remainingNanos % 1_000_000L);
        try {
            Thread.sleep(millis, nanos);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
