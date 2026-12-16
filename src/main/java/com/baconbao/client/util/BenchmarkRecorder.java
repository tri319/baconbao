package com.baconbao.client.util;

import com.baconbao.common.model.NetworkStats;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/**
 * Records per-second network telemetry ({@code FPS, RTT, Bitrate, PacketLoss, Quality})
 * to a CSV file for Dirty-Tile vs Full-Frame benchmark analysis.
 */
public class BenchmarkRecorder implements AutoCloseable {

    public static final String HEADER = "Second,Mode,FPS,RTT_ms,Bitrate_KBps,PacketLoss_Pct,Quality";
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private BufferedWriter writer;
    private Path outputPath;
    private int secondCounter;
    private boolean recording;

    public synchronized boolean isRecording() {
        return recording;
    }

    public synchronized Path getOutputPath() {
        return outputPath;
    }

    /**
     * Opens a new benchmark CSV file named {@code benchmark_<hostId>_<yyyyMMdd_HHmmss>.csv}.
     */
    public synchronized Path start(String hostId) throws IOException {
        String safeId = (hostId == null || hostId.isBlank())
                ? "session"
                : hostId.replaceAll("[^a-zA-Z0-9_-]", "_");
        String fileName = "benchmark_" + safeId + "_" + LocalDateTime.now().format(FILE_TS) + ".csv";
        return start(Path.of(fileName));
    }

    /**
     * Opens a new benchmark CSV file at {@code targetPath}.
     */
    public synchronized Path start(Path targetPath) throws IOException {
        Objects.requireNonNull(targetPath, "targetPath must not be null");
        stop();

        Path parent = targetPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        BufferedWriter bw = Files.newBufferedWriter(targetPath, StandardCharsets.UTF_8);
        bw.write(HEADER);
        bw.newLine();
        bw.flush();

        this.writer = bw;
        this.outputPath = targetPath;
        this.secondCounter = 0;
        this.recording = true;
        return targetPath;
    }

    /**
     * Appends one per-second telemetry sample to the active benchmark CSV.
     */
    public synchronized void recordSample(NetworkStats stats) throws IOException {
        if (!recording || writer == null || stats == null) {
            return;
        }
        secondCounter++;
        String quality = estimateQuality(stats.rttMs(), stats.packetLossPct());
        String line = String.format(
                Locale.ROOT,
                "%d,%s,%.1f,%d,%.2f,%.2f,%s",
                secondCounter,
                stats.connectionMode(),
                stats.fps(),
                stats.rttMs(),
                stats.bitrateKBps(),
                stats.packetLossPct(),
                quality);
        writer.write(line);
        writer.newLine();
        writer.flush();
    }

    /**
     * Flushes and closes the CSV file, returning its path.
     */
    public synchronized Path stop() {
        recording = false;
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
            } catch (IOException ignored) {
            }
            writer = null;
        }
        return outputPath;
    }

    @Override
    public void close() {
        stop();
    }

    public static String estimateQuality(long rttMs, double packetLossPct) {
        if (rttMs > 150 || packetLossPct > 8.0) {
            return "LOW";
        }
        if (rttMs < 50 && packetLossPct < 2.0) {
            return "HIGH";
        }
        return "MEDIUM";
    }
}
