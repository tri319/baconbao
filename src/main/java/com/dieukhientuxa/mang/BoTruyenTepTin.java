package com.dieukhientuxa.mang;

import com.dieukhientuxa.giaothuc.LoaiGoiTin;
import com.dieukhientuxa.giaothuc.KhungGoiTcp;
import com.dieukhientuxa.tienich.TienIchMang;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bidirectional binary file transfer over TCP frames with 32 KB chunking
 * and end-to-end SHA-256 cryptographic integrity verification.
 */
public final class BoTruyenTepTin {

    private static final int CHUNK_SIZE = 32 * 1024;

    public interface FrameSender {
        void send(LoaiGoiTin type, KhungGoiTcp.PayloadWriter writer) throws IOException;
    }

    public interface TransferObserver {
        void onTransferStarted(int transferId, String fileName, long totalBytes, boolean outgoing);

        void onTransferProgress(int transferId, String fileName, long transferredBytes, long totalBytes, boolean outgoing);

        void onTransferCompleted(int transferId, String fileName, Path savedPath, boolean verified, boolean outgoing, String note);

        default void onTransferAuditRecord(String fileName, long fileSize, String sha256Hex, boolean verified, boolean outgoing) {
        }

        void onTransferFailed(int transferId, String fileName, String reason, boolean outgoing);
    }

    private final FrameSender sender;
    private final TransferObserver observer;
    private final Path downloadDirectory;
    private final AtomicInteger nextTransferId = new AtomicInteger(100);
    private final Map<Integer, IncomingTransfer> incomingMap = new ConcurrentHashMap<>();
    private final Map<Integer, String> outgoingNames = new ConcurrentHashMap<>();
    private final ExecutorService sendPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-FileSender");
        t.setDaemon(true);
        return t;
    });

    public BoTruyenTepTin(FrameSender sender, TransferObserver observer) {
        this.sender = sender;
        this.observer = observer;
        Path home = Path.of(System.getProperty("user.home", "."));
        this.downloadDirectory = home.resolve("Downloads").resolve("DieuKhienTuXa");
    }

    public Path getDownloadDirectory() {
        return downloadDirectory;
    }

    public void sendFileAsync(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        int id = nextTransferId.incrementAndGet();
        String fileName = file.getFileName().toString();
        outgoingNames.put(id, fileName);

        sendPool.execute(() -> {
            try {
                long totalSize = Files.size(file);
                String sha256 = TienIchMang.computeSha256(file);
                if (observer != null) {
                    observer.onTransferStarted(id, fileName, totalSize, true);
                }

                sender.send(LoaiGoiTin.FILE_START, out -> {
                    out.writeInt(id);
                    out.writeUTF(fileName);
                    out.writeLong(totalSize);
                    out.writeUTF(sha256);
                });

                byte[] buf = new byte[CHUNK_SIZE];
                long sent = 0;
                try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        final int chunkLen = read;
                        final long offset = sent;
                        sender.send(LoaiGoiTin.FILE_CHUNK, out -> {
                            out.writeInt(id);
                            out.writeLong(offset);
                            out.writeInt(chunkLen);
                            out.write(buf, 0, chunkLen);
                        });
                        sent += chunkLen;
                        if (observer != null) {
                            observer.onTransferProgress(id, fileName, sent, totalSize, true);
                        }
                    }
                }

                sender.send(LoaiGoiTin.FILE_END, out -> {
                    out.writeInt(id);
                    out.writeUTF(sha256);
                });

                if (observer != null) {
                    observer.onTransferCompleted(id, fileName, file, true, true,
                            "Đã gửi hoàn tất (" + TienIchMang.formatBytes(totalSize) + ")");
                    observer.onTransferAuditRecord(fileName, totalSize, sha256, true, true);
                }
            } catch (Exception ex) {
                if (observer != null) {
                    observer.onTransferFailed(id, fileName, ex.getMessage(), true);
                }
            }
        });
    }

    public void handleFrame(KhungGoiTcp frame) throws IOException {
        DataInputStream in = frame.payloadReader();
        switch (frame.getType()) {
            case FILE_START -> {
                int id = in.readInt();
                String rawName = in.readUTF();
                long totalSize = in.readLong();
                String expectedSha = in.readUTF();

                String cleanName = sanitizeFileName(rawName, "ReceivedFile.bin");
                Files.createDirectories(downloadDirectory);
                Path target = resolveSafeUniquePath(downloadDirectory, cleanName, "ReceivedFile.bin");

                try {
                    IncomingTransfer incoming = new IncomingTransfer(id, cleanName, totalSize, expectedSha, target);
                    incomingMap.put(id, incoming);
                    if (observer != null) {
                        observer.onTransferStarted(id, cleanName, totalSize, false);
                    }
                } catch (Exception ex) {
                    if (observer != null) {
                        observer.onTransferFailed(id, cleanName, ex.getMessage(), false);
                    }
                }
            }
            case FILE_CHUNK -> {
                int id = in.readInt();
                in.readLong(); // offset
                int len = in.readInt();
                if (len < 0 || len > 1024 * 1024) {
                    throw new IOException("Invalid file chunk length: " + len);
                }
                byte[] data = new byte[len];
                in.readFully(data);

                IncomingTransfer incoming = incomingMap.get(id);
                if (incoming != null) {
                    incoming.writeChunk(data);
                    if (observer != null) {
                        observer.onTransferProgress(id, incoming.fileName, incoming.receivedBytes, incoming.totalBytes, false);
                    }
                }
            }
            case FILE_END -> {
                int id = in.readInt();
                String senderSha = in.readUTF();
                IncomingTransfer incoming = incomingMap.remove(id);
                if (incoming != null) {
                    String actualSha = incoming.finish();
                    boolean verified = actualSha.equalsIgnoreCase(senderSha)
                            && actualSha.equalsIgnoreCase(incoming.expectedSha256);
                    String msg = verified
                            ? "SHA-256 khớp toàn vẹn: " + incoming.targetPath.getFileName()
                            : "Cảnh báo: Mã băm SHA-256 không khớp";
                    if (observer != null) {
                        observer.onTransferCompleted(id, incoming.fileName, incoming.targetPath, verified, false, msg);
                        observer.onTransferAuditRecord(incoming.fileName, incoming.receivedBytes, actualSha, verified, false);
                    }
                    sender.send(LoaiGoiTin.FILE_STATUS, out -> {
                        out.writeInt(id);
                        out.writeBoolean(verified);
                        out.writeUTF(msg);
                    });
                }
            }
            case FILE_STATUS -> {
                int id = in.readInt();
                boolean verified = in.readBoolean();
                String remoteNote = in.readUTF();
                String name = outgoingNames.remove(id);
                if (name != null && !verified && observer != null) {
                    observer.onTransferFailed(id, name, remoteNote, true);
                }
            }
            default -> {
            }
        }
    }

    public void shutdown() {
        for (IncomingTransfer t : incomingMap.values()) {
            t.abort();
        }
        incomingMap.clear();
        sendPool.shutdownNow();
    }

    public static String sanitizeFileName(String name, String fallback) {
        String safeFallback = (fallback == null || fallback.isBlank()) ? "ReceivedFile.bin" : fallback;
        if (name == null || name.isBlank()) {
            return safeFallback;
        }
        String clean = name.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        clean = clean.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1F]", "_").trim();
        while (clean.startsWith(".")) {
            clean = clean.substring(1).trim();
        }
        while (clean.endsWith(".") || clean.endsWith(" ")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.isEmpty() || ".".equals(clean) || "..".equals(clean)) {
            return safeFallback;
        }
        int dot = clean.indexOf('.');
        String stem = (dot > 0 ? clean.substring(0, dot) : clean).toUpperCase(java.util.Locale.ROOT);
        if (stem.matches("^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$")) {
            clean = "_" + clean;
        }
        if (clean.length() > 180) {
            clean = clean.substring(clean.length() - 180);
            while (clean.startsWith(".")) {
                clean = clean.substring(1).trim();
            }
            if (clean.isEmpty()) {
                return safeFallback;
            }
        }
        return clean;
    }

    public static Path resolveSafeUniquePath(Path dir, String fileName, String fallback) {
        String safeFallback = sanitizeFileName(fallback, "ReceivedFile.bin");
        String safeName = sanitizeFileName(fileName, safeFallback);
        Path normalizedDir = dir.toAbsolutePath().normalize();
        Path candidate;
        try {
            candidate = normalizedDir.resolve(safeName).normalize();
        } catch (java.nio.file.InvalidPathException ex) {
            candidate = normalizedDir.resolve(safeFallback).normalize();
            safeName = safeFallback;
        }
        if (!candidate.startsWith(normalizedDir) || candidate.equals(normalizedDir)) {
            candidate = normalizedDir.resolve(safeFallback).normalize();
            safeName = safeFallback;
        }
        if (!Files.exists(candidate)) {
            return candidate;
        }
        int dot = safeName.lastIndexOf('.');
        String base = dot > 0 ? safeName.substring(0, dot) : safeName;
        String ext = dot > 0 ? safeName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            Path alt = normalizedDir.resolve(base + "_" + i + ext).normalize();
            if (alt.startsWith(normalizedDir) && !Files.exists(alt)) {
                return alt;
            }
        }
        Path stamped = normalizedDir.resolve(System.currentTimeMillis() + "_" + safeName).normalize();
        return stamped.startsWith(normalizedDir) ? stamped : normalizedDir.resolve(System.currentTimeMillis() + "_" + safeFallback).normalize();
    }

    private static final class IncomingTransfer {
        final int id;
        final String fileName;
        final long totalBytes;
        final String expectedSha256;
        final Path targetPath;
        final OutputStream fileOut;
        final MessageDigest digest;
        long receivedBytes;

        IncomingTransfer(int id, String fileName, long totalBytes, String expectedSha256, Path targetPath) throws Exception {
            this.id = id;
            this.fileName = fileName;
            this.totalBytes = totalBytes;
            this.expectedSha256 = expectedSha256;
            this.targetPath = targetPath;
            this.fileOut = new BufferedOutputStream(Files.newOutputStream(targetPath));
            this.digest = MessageDigest.getInstance("SHA-256");
        }

        void writeChunk(byte[] chunk) throws IOException {
            fileOut.write(chunk);
            digest.update(chunk);
            receivedBytes += chunk.length;
        }

        String finish() throws IOException {
            fileOut.flush();
            fileOut.close();
            return TienIchMang.toHex(digest.digest());
        }

        void abort() {
            try {
                fileOut.close();
            } catch (IOException ignored) {
            }
        }
    }
}
