package com.baconbao.client.stream;

import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.protocol.UdpTilePacket;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import javax.imageio.ImageIO;

/**
 * Reassembles MTU-chunked UDP tile packets by {@code (frameId, tileIndex)},
 * discards incomplete tiles older than {@value #EXPIRE_TIMEOUT_MS}ms to avoid stalls,
 * and computes 1-second sliding-window FPS, bitrate (KB/s), and packet loss (%).
 */
public class TileAssembler {

    public static final long EXPIRE_TIMEOUT_MS = 200L;
    public static final long STATS_WINDOW_MS = 1_000L;

    @FunctionalInterface
    public interface TileListener {
        void onTileReady(int tileX, int tileY, BufferedImage tileImage, boolean isKeyframe);
    }

    @FunctionalInterface
    public interface RawTileListener {
        void onRawTileReady(int tileX, int tileY, byte[] jpegBytes, boolean isKeyframe);
    }

    private record TileKey(int frameId, int tileIndex) {
    }

    private static final class TileAssembly {
        final int frameId;
        final int tileX;
        final int tileY;
        final int totalChunks;
        final boolean keyframe;
        final long createdAtMs;
        final byte[][] chunks;
        int receivedCount;
        int totalPayloadBytes;

        TileAssembly(UdpTilePacket packet, long createdAtMs) {
            this.frameId = packet.getFrameId();
            this.tileX = packet.getTileX();
            this.tileY = packet.getTileY();
            this.totalChunks = packet.getTotalChunks();
            this.keyframe = packet.isKeyframe();
            this.createdAtMs = createdAtMs;
            this.chunks = new byte[this.totalChunks][];
        }

        boolean addChunk(int chunkIndex, byte[] data) {
            if (chunkIndex < 0 || chunkIndex >= totalChunks) {
                return false;
            }
            if (chunks[chunkIndex] == null) {
                chunks[chunkIndex] = data;
                receivedCount++;
                totalPayloadBytes += data.length;
            }
            return receivedCount == totalChunks;
        }

        byte[] joinChunks() {
            byte[] joined = new byte[totalPayloadBytes];
            int offset = 0;
            for (byte[] chunk : chunks) {
                if (chunk != null && chunk.length > 0) {
                    System.arraycopy(chunk, 0, joined, offset, chunk.length);
                    offset += chunk.length;
                }
            }
            return joined;
        }
    }

    private final TileListener listener;
    private final RawTileListener rawListener;
    private final LongSupplier clockMs;

    private final Map<TileKey, TileAssembly> pendingTiles = new HashMap<>();
    private final Deque<long[]> bytesWindow = new ArrayDeque<>();
    private final Map<Integer, Long> frameWindow = new HashMap<>();
    private final Deque<long[]> chunkStatsWindow = new ArrayDeque<>();

    public TileAssembler(TileListener listener) {
        this(listener, System::currentTimeMillis);
    }

    public TileAssembler(TileListener listener, LongSupplier clockMs) {
        this.listener = Objects.requireNonNull(listener, "listener must not be null");
        this.rawListener = null;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs must not be null");
    }

    /**
     * Creates a zero-decode {@link TileAssembler} that emits reassembled raw JPEG bytes
     * directly (used by {@code WebSessionProxy} to avoid redundant image decode/re-encode).
     */
    public static TileAssembler forRawJpeg(RawTileListener rawListener) {
        return new TileAssembler(rawListener, System::currentTimeMillis);
    }

    private TileAssembler(RawTileListener rawListener, LongSupplier clockMs) {
        this.listener = null;
        this.rawListener = Objects.requireNonNull(rawListener, "rawListener must not be null");
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs must not be null");
    }

    /**
     * Accepts a decoded {@link UdpTilePacket} using its serialized wire size.
     */
    public void accept(UdpTilePacket packet) {
        Objects.requireNonNull(packet, "packet must not be null");
        accept(packet, UdpTilePacket.HEADER_SIZE + packet.getData().length);
    }

    /**
     * Accepts a decoded {@link UdpTilePacket} along with its received UDP datagram length.
     */
    public void accept(UdpTilePacket packet, int wireLengthBytes) {
        Objects.requireNonNull(packet, "packet must not be null");
        if (packet.getChunkIndex() < 0 || packet.getChunkIndex() >= packet.getTotalChunks()) {
            return;
        }

        byte[] assembledJpeg = null;
        int tileX = packet.getTileX();
        int tileY = packet.getTileY();
        boolean keyframe = packet.isKeyframe();

        synchronized (this) {
            long nowMs = clockMs.getAsLong();
            bytesWindow.addLast(new long[]{nowMs, Math.max(0, wireLengthBytes)});
            cleanupExpiredLocked(nowMs);

            TileKey key = new TileKey(packet.getFrameId(), packet.getTileIndex());
            TileAssembly assembly = pendingTiles.get(key);
            if (assembly == null) {
                assembly = new TileAssembly(packet, nowMs);
                pendingTiles.put(key, assembly);
            } else if (assembly.totalChunks != packet.getTotalChunks()) {
                // Replace mismatched stale assembly for same key
                assembly = new TileAssembly(packet, nowMs);
                pendingTiles.put(key, assembly);
            }

            if (assembly.addChunk(packet.getChunkIndex(), packet.getData())) {
                pendingTiles.remove(key);
                frameWindow.put(assembly.frameId, nowMs);
                chunkStatsWindow.addLast(new long[]{nowMs, assembly.totalChunks, 0L});
                assembledJpeg = assembly.joinChunks();
                tileX = assembly.tileX;
                tileY = assembly.tileY;
                keyframe = assembly.keyframe;
            }

            pruneWindowsLocked(nowMs);
        }

        if (assembledJpeg != null && assembledJpeg.length > 0) {
            if (rawListener != null) {
                rawListener.onRawTileReady(tileX, tileY, assembledJpeg, keyframe);
            } else if (listener != null) {
                try {
                    BufferedImage tileImage = ImageIO.read(new ByteArrayInputStream(assembledJpeg));
                    if (tileImage != null) {
                        listener.onTileReady(tileX, tileY, tileImage, keyframe);
                    }
                } catch (IOException ignored) {
                    // Skip corrupted JPEG payload safely
                }
            }
        }
    }

    /**
     * Discards incomplete tile assemblies older than {@value #EXPIRE_TIMEOUT_MS}ms
     * and updates packet-loss accounting.
     */
    public synchronized void cleanupExpired() {
        long nowMs = clockMs.getAsLong();
        cleanupExpiredLocked(nowMs);
        pruneWindowsLocked(nowMs);
    }

    public synchronized int getPendingCount() {
        return pendingTiles.size();
    }

    public synchronized double getFps() {
        pruneWindowsLocked(clockMs.getAsLong());
        return frameWindow.size();
    }

    public synchronized double getBitrateKBps() {
        pruneWindowsLocked(clockMs.getAsLong());
        long totalBytes = 0L;
        for (long[] sample : bytesWindow) {
            totalBytes += sample[1];
        }
        return totalBytes / 1024.0;
    }

    public synchronized double getPacketLossPct() {
        long nowMs = clockMs.getAsLong();
        cleanupExpiredLocked(nowMs);
        pruneWindowsLocked(nowMs);

        long received = 0L;
        long missing = 0L;
        for (long[] sample : chunkStatsWindow) {
            received += sample[1];
            missing += sample[2];
        }
        long total = received + missing;
        if (total <= 0L) {
            return 0.0;
        }
        return (missing * 100.0) / total;
    }

    public synchronized NetworkStats snapshotStats(double rttMs, String connectionMode) {
        return new NetworkStats(
                getFps(),
                Math.round(Math.max(0.0, rttMs)),
                getBitrateKBps(),
                getPacketLossPct(),
                connectionMode);
    }

    public synchronized void reset() {
        pendingTiles.clear();
        bytesWindow.clear();
        frameWindow.clear();
        chunkStatsWindow.clear();
    }

    private void cleanupExpiredLocked(long nowMs) {
        Iterator<Map.Entry<TileKey, TileAssembly>> it = pendingTiles.entrySet().iterator();
        while (it.hasNext()) {
            TileAssembly assembly = it.next().getValue();
            if (nowMs - assembly.createdAtMs > EXPIRE_TIMEOUT_MS) {
                long missing = Math.max(0, assembly.totalChunks - assembly.receivedCount);
                chunkStatsWindow.addLast(new long[]{nowMs, assembly.receivedCount, missing});
                it.remove();
            }
        }
    }

    private void pruneWindowsLocked(long nowMs) {
        long cutoff = nowMs - STATS_WINDOW_MS;

        while (!bytesWindow.isEmpty() && bytesWindow.peekFirst()[0] < cutoff) {
            bytesWindow.removeFirst();
        }
        while (!chunkStatsWindow.isEmpty() && chunkStatsWindow.peekFirst()[0] < cutoff) {
            chunkStatsWindow.removeFirst();
        }
        frameWindow.entrySet().removeIf(entry -> entry.getValue() < cutoff);
    }
}
