package com.baconbao.common.util;

import com.baconbao.common.protocol.FileTransferCodec;
import com.baconbao.common.protocol.FileTransferCodec.FileAck;
import com.baconbao.common.protocol.FileTransferCodec.FileChunk;
import com.baconbao.common.protocol.FileTransferCodec.FileOffer;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpPacket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bidirectional 64KB chunked file transfer manager with SHA-256 integrity verification,
 * safe {@code .part} staging in {@code ~/Downloads/NetPulseReceived}, and gentle pacing
 * so remote mouse/keyboard events remain responsive during large transfers.
 */
public class FileTransferManager implements AutoCloseable {

    public static final int CHUNK_SIZE = 65_536;
    public static final String DEFAULT_FOLDER_NAME = "NetPulseReceived";
    private static final long ACK_TIMEOUT_SECONDS = 15L;

    @FunctionalInterface
    public interface PacketSender {
        void send(TcpPacket packet) throws IOException;
    }

    public interface TransferListener {
        default void onTransferStarted(int transferId, String fileName, long totalBytes, boolean upload) {
        }

        default void onTransferProgress(
                int transferId,
                String fileName,
                boolean upload,
                long transferredBytes,
                long totalBytes,
                double speedMBps) {
        }

        default void onTransferCompleted(
                int transferId,
                String fileName,
                boolean upload,
                boolean verifiedOk,
                Path savedPath,
                String message) {
        }
    }

    public record TransferOutcome(boolean verifiedOk, Path savedPath, String message) {
    }

    private static final class OutgoingTransfer {
        final String fileName;
        final long totalBytes;
        final CompletableFuture<Boolean> acceptFuture = new CompletableFuture<>();
        final CompletableFuture<TransferOutcome> completionFuture = new CompletableFuture<>();

        OutgoingTransfer(String fileName, long totalBytes) {
            this.fileName = fileName;
            this.totalBytes = totalBytes;
        }
    }

    private static final class IncomingTransfer {
        final int transferId;
        final String fileName;
        final long totalBytes;
        final String expectedSha256;
        final Path partPath;
        final OutputStream outputStream;
        final long startNanos;
        long receivedBytes;
        int expectedChunkIndex;

        IncomingTransfer(
                int transferId,
                String fileName,
                long totalBytes,
                String expectedSha256,
                Path partPath,
                OutputStream outputStream) {
            this.transferId = transferId;
            this.fileName = fileName;
            this.totalBytes = totalBytes;
            this.expectedSha256 = expectedSha256;
            this.partPath = partPath;
            this.outputStream = outputStream;
            this.startNanos = System.nanoTime();
        }
    }

    private final PacketSender packetSender;
    private final Path downloadDir;
    private final TransferListener listener;
    private final ExecutorService sendExecutor;
    private final AtomicInteger nextTransferId = new AtomicInteger(1);
    private final Map<Integer, OutgoingTransfer> outgoingTransfers = new ConcurrentHashMap<>();
    private final Map<Integer, IncomingTransfer> incomingTransfers = new ConcurrentHashMap<>();

    public FileTransferManager(PacketSender packetSender, TransferListener listener) {
        this(packetSender, defaultDownloadDirectory(), listener);
    }

    public FileTransferManager(PacketSender packetSender, Path downloadDir, TransferListener listener) {
        this.packetSender = Objects.requireNonNull(packetSender, "packetSender must not be null");
        this.downloadDir = Objects.requireNonNull(downloadDir, "downloadDir must not be null");
        this.listener = listener != null ? listener : new TransferListener() {};
        this.sendExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BaconBao-FileTransfer");
            thread.setDaemon(true);
            return thread;
        });
    }

    public static Path defaultDownloadDirectory() {
        return Paths.get(System.getProperty("user.home"), "Downloads", DEFAULT_FOLDER_NAME);
    }

    public Path getDownloadDirectory() {
        return downloadDir;
    }

    /**
     * Starts an asynchronous file upload on the background transfer thread.
     */
    public CompletableFuture<TransferOutcome> sendFile(Path sourceFile) {
        Objects.requireNonNull(sourceFile, "sourceFile must not be null");
        if (!Files.isRegularFile(sourceFile)) {
            return CompletableFuture.failedFuture(
                    new IOException("File does not exist: " + sourceFile));
        }

        int transferId = nextTransferId.getAndIncrement();
        String safeName = FileTransferCodec.sanitizeFileName(sourceFile.getFileName().toString());
        long fileSize;
        try {
            fileSize = Files.size(sourceFile);
        } catch (IOException ex) {
            return CompletableFuture.failedFuture(ex);
        }

        OutgoingTransfer outgoing = new OutgoingTransfer(safeName, fileSize);
        outgoingTransfers.put(transferId, outgoing);

        sendExecutor.execute(() -> runSendTask(transferId, sourceFile, outgoing));
        return outgoing.completionFuture;
    }

    /**
     * Dispatches incoming {@code FILE_OFFER}, {@code FILE_CHUNK}, or {@code FILE_ACK} packets.
     */
    public void handlePacket(TcpPacket packet) throws IOException {
        switch (packet.getType()) {
            case FILE_OFFER -> handleOffer(FileTransferCodec.decodeOffer(packet.getPayload()));
            case FILE_CHUNK -> handleChunk(FileTransferCodec.decodeChunk(packet.getPayload()));
            case FILE_ACK -> handleAck(FileTransferCodec.decodeAck(packet.getPayload()));
            default -> {
            }
        }
    }

    private void runSendTask(int transferId, Path sourceFile, OutgoingTransfer outgoing) {
        try {
            String sha256Hex = computeSha256Hex(sourceFile);
            listener.onTransferStarted(transferId, outgoing.fileName, outgoing.totalBytes, true);

            packetSender.send(new TcpPacket(
                    PacketType.FILE_OFFER,
                    FileTransferCodec.encodeOffer(
                            transferId, outgoing.fileName, outgoing.totalBytes, sha256Hex)));

            boolean accepted = outgoing.acceptFuture.get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!accepted) {
                TransferOutcome outcome = new TransferOutcome(false, null, "Transfer rejected by receiver");
                outgoing.completionFuture.complete(outcome);
                listener.onTransferCompleted(
                        transferId, outgoing.fileName, true, false, null, outcome.message());
                return;
            }

            long startNanos = System.nanoTime();
            long sentBytes = 0L;
            int chunkIndex = 0;
            byte[] buffer = new byte[CHUNK_SIZE];

            try (InputStream in = new BufferedInputStream(Files.newInputStream(sourceFile))) {
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    byte[] payload = FileTransferCodec.encodeChunk(transferId, chunkIndex, buffer, bytesRead);
                    packetSender.send(new TcpPacket(PacketType.FILE_CHUNK, payload));
                    sentBytes += bytesRead;
                    chunkIndex++;

                    double speedMBps = computeSpeedMBps(sentBytes, startNanos);
                    listener.onTransferProgress(
                            transferId, outgoing.fileName, true, sentBytes, outgoing.totalBytes, speedMBps);

                    // Yield briefly so mouse/keyboard control packets interleave smoothly
                    Thread.sleep(1L);
                }
            }

            TransferOutcome outcome = outgoing.completionFuture.get(ACK_TIMEOUT_SECONDS * 4, TimeUnit.SECONDS);
            if (outcome == null) {
                outgoing.completionFuture.complete(new TransferOutcome(false, null, "No verification ACK"));
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            TransferOutcome failed = new TransferOutcome(false, null, "Transfer failed: " + ex.getMessage());
            outgoing.completionFuture.complete(failed);
            listener.onTransferCompleted(
                    transferId, outgoing.fileName, true, false, null, failed.message());
        } finally {
            outgoingTransfers.remove(transferId);
        }
    }

    private void handleOffer(FileOffer offer) throws IOException {
        Files.createDirectories(downloadDir);
        String safeName = FileTransferCodec.sanitizeFileName(offer.fileName());
        Path partPath = downloadDir.resolve(safeName + "." + offer.transferId() + ".part");
        OutputStream out = new BufferedOutputStream(Files.newOutputStream(partPath));

        IncomingTransfer incoming = new IncomingTransfer(
                offer.transferId(),
                safeName,
                offer.fileSize(),
                offer.sha256Hex(),
                partPath,
                out);
        incomingTransfers.put(offer.transferId(), incoming);

        listener.onTransferStarted(offer.transferId(), safeName, offer.fileSize(), false);
        packetSender.send(new TcpPacket(
                PacketType.FILE_ACK,
                FileTransferCodec.encodeAck(
                        offer.transferId(), FileTransferCodec.STATUS_ACCEPTED, "Accepted")));

        if (offer.fileSize() == 0L) {
            finalizeIncoming(incoming);
        }
    }

    private void handleChunk(FileChunk chunk) throws IOException {
        IncomingTransfer incoming = incomingTransfers.get(chunk.transferId());
        if (incoming == null) {
            return;
        }
        if (chunk.chunkIndex() != incoming.expectedChunkIndex) {
            failIncoming(incoming, "Unexpected chunk index " + chunk.chunkIndex());
            return;
        }

        incoming.outputStream.write(chunk.chunkData());
        incoming.receivedBytes += chunk.chunkData().length;
        incoming.expectedChunkIndex++;

        double speedMBps = computeSpeedMBps(incoming.receivedBytes, incoming.startNanos);
        listener.onTransferProgress(
                incoming.transferId,
                incoming.fileName,
                false,
                incoming.receivedBytes,
                incoming.totalBytes,
                speedMBps);

        if (incoming.receivedBytes >= incoming.totalBytes) {
            finalizeIncoming(incoming);
        }
    }

    private void finalizeIncoming(IncomingTransfer incoming) throws IOException {
        incomingTransfers.remove(incoming.transferId);
        incoming.outputStream.close();

        String actualSha256 = computeSha256Hex(incoming.partPath);
        if (actualSha256.equalsIgnoreCase(incoming.expectedSha256)) {
            Path finalPath = resolveUniqueTargetPath(downloadDir, incoming.fileName);
            Files.move(incoming.partPath, finalPath, StandardCopyOption.REPLACE_EXISTING);

            packetSender.send(new TcpPacket(
                    PacketType.FILE_ACK,
                    FileTransferCodec.encodeAck(
                            incoming.transferId,
                            FileTransferCodec.STATUS_VERIFIED_OK,
                            "SHA-256 Verified")));
            listener.onTransferCompleted(
                    incoming.transferId,
                    finalPath.getFileName().toString(),
                    false,
                    true,
                    finalPath,
                    "SHA-256 Verified ✓");
        } else {
            Files.deleteIfExists(incoming.partPath);
            packetSender.send(new TcpPacket(
                    PacketType.FILE_ACK,
                    FileTransferCodec.encodeAck(
                            incoming.transferId,
                            FileTransferCodec.STATUS_HASH_MISMATCH,
                            "SHA-256 hash mismatch")));
            listener.onTransferCompleted(
                    incoming.transferId,
                    incoming.fileName,
                    false,
                    false,
                    null,
                    "SHA-256 Mismatch ✗");
        }
    }

    private void failIncoming(IncomingTransfer incoming, String reason) throws IOException {
        incomingTransfers.remove(incoming.transferId);
        try {
            incoming.outputStream.close();
        } catch (IOException ignored) {
        }
        Files.deleteIfExists(incoming.partPath);
        packetSender.send(new TcpPacket(
                PacketType.FILE_ACK,
                FileTransferCodec.encodeAck(
                        incoming.transferId, FileTransferCodec.STATUS_HASH_MISMATCH, reason)));
        listener.onTransferCompleted(
                incoming.transferId, incoming.fileName, false, false, null, reason);
    }

    private void handleAck(FileAck ack) {
        OutgoingTransfer outgoing = outgoingTransfers.get(ack.transferId());
        if (outgoing == null) {
            return;
        }
        switch (ack.status()) {
            case FileTransferCodec.STATUS_ACCEPTED -> outgoing.acceptFuture.complete(true);
            case FileTransferCodec.STATUS_REJECTED -> outgoing.acceptFuture.complete(false);
            case FileTransferCodec.STATUS_VERIFIED_OK -> {
                TransferOutcome ok = new TransferOutcome(true, null, "SHA-256 Verified ✓");
                outgoing.completionFuture.complete(ok);
                listener.onTransferCompleted(
                        ack.transferId(), outgoing.fileName, true, true, null, ok.message());
            }
            case FileTransferCodec.STATUS_HASH_MISMATCH -> {
                TransferOutcome fail = new TransferOutcome(false, null, ack.message());
                outgoing.completionFuture.complete(fail);
                listener.onTransferCompleted(
                        ack.transferId(), outgoing.fileName, true, false, null, fail.message());
            }
            default -> {
            }
        }
    }

    /**
     * Computes lowercase SHA-256 hex digest of {@code file} using streaming 64KB reads.
     */
    public static String computeSha256Hex(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[CHUNK_SIZE];
            try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    digest.update(buf, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static Path resolveUniqueTargetPath(Path directory, String fileName) {
        Path candidate = directory.resolve(fileName);
        if (!Files.exists(candidate)) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String stem = (dot > 0) ? fileName.substring(0, dot) : fileName;
        String ext = (dot > 0) ? fileName.substring(dot) : "";
        int counter = 1;
        while (Files.exists(candidate)) {
            candidate = directory.resolve(stem + " (" + counter + ")" + ext);
            counter++;
        }
        return candidate;
    }

    private static double computeSpeedMBps(long bytes, long startNanos) {
        double elapsedSeconds = Math.max(0.001, (System.nanoTime() - startNanos) / 1_000_000_000.0);
        return (bytes / (1024.0 * 1024.0)) / elapsedSeconds;
    }

    @Override
    public void close() {
        for (OutgoingTransfer out : outgoingTransfers.values()) {
            out.acceptFuture.cancel(true);
            out.completionFuture.cancel(true);
        }
        outgoingTransfers.clear();

        for (IncomingTransfer in : incomingTransfers.values()) {
            try {
                in.outputStream.close();
            } catch (IOException ignored) {
            }
            try {
                Files.deleteIfExists(in.partPath);
            } catch (IOException ignored) {
            }
        }
        incomingTransfers.clear();
        sendExecutor.shutdownNow();
    }
}
