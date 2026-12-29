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
    private static final long MAX_INCOMING_FILE_BYTES = 2L * 1024 * 1024 * 1024; // 2 GB safety cap
    private static final java.util.regex.Pattern WINDOWS_RESERVED_NAME = java.util.regex.Pattern.compile(
            "^(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$"
    );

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

    private record OutgoingMeta(String fileName, Path file, long totalSize, String sha256) {
    }

    private final FrameSender sender;
    private final TransferObserver observer;
    private final Path downloadDirectory;
    private final AtomicInteger nextTransferId = new AtomicInteger(100);
    private final Map<Integer, IncomingTransfer> incomingMap = new ConcurrentHashMap<>();
    private final Map<Integer, OutgoingMeta> outgoingMeta = new ConcurrentHashMap<>();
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
        if (file == null || !Files.isRegularFile(file) || sendPool.isShutdown()) {
            return;
        }
        int id = nextTransferId.incrementAndGet();
        String fileName = file.getFileName().toString();

        try {
            sendPool.execute(() -> {
                try {
                    long totalSize = Files.size(file);
                    String sha256 = TienIchMang.computeSha256(file);
                    outgoingMeta.put(id, new OutgoingMeta(fileName, file, totalSize, sha256));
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
                } catch (Exception ex) {
                    outgoingMeta.remove(id);
                    if (observer != null) {
                        observer.onTransferFailed(id, fileName, ex.getMessage(), true);
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    public void handleFrame(KhungGoiTcp frame) throws IOException {
        DataInputStream in = frame.payloadReader();
        switch (frame.getType()) {
            case FILE_START -> {
                int id = in.readInt();
                String rawName = in.readUTF();
                long totalSize = in.readLong();
                String expectedSha = in.readUTF();

                String cleanName = sanitizeFileName(rawName);
                if (totalSize < 0 || totalSize > MAX_INCOMING_FILE_BYTES) {
                    String err = "Dung lượng tệp không hợp lệ (" + totalSize + " B)";
                    if (observer != null) {
                        observer.onTransferFailed(id, cleanName, err, false);
                    }
                    sendFileStatusQuietly(id, false, err);
                    return;
                }
                try {
                    Files.createDirectories(downloadDirectory);
                    Path target = uniqueTargetPath(downloadDirectory, cleanName);
                    IncomingTransfer incoming = new IncomingTransfer(id, cleanName, totalSize, expectedSha, target);
                    IncomingTransfer prev = incomingMap.put(id, incoming);
                    if (prev != null) {
                        prev.abort();
                    }
                    if (observer != null) {
                        observer.onTransferStarted(id, cleanName, totalSize, false);
                    }
                } catch (Exception ex) {
                    String err = "Không tạo được tệp nhận: " + ex.getMessage();
                    if (observer != null) {
                        observer.onTransferFailed(id, cleanName, err, false);
                    }
                    sendFileStatusQuietly(id, false, err);
                }
            }
            case FILE_CHUNK -> {
                int id = in.readInt();
                long offset = in.readLong();
                int len = in.readInt();
                if (len < 0 || len > 1024 * 1024) {
                    throw new IOException("Invalid file chunk length: " + len);
                }
                byte[] data = new byte[len];
                in.readFully(data);

                IncomingTransfer incoming = incomingMap.get(id);
                if (incoming != null) {
                    try {
                        long received = incoming.writeChunk(offset, data);
                        if (observer != null) {
                            observer.onTransferProgress(id, incoming.fileName, received, incoming.totalBytes, false);
                        }
                    } catch (IOException ioEx) {
                        incomingMap.remove(id, incoming);
                        incoming.abort();
                        String err = "Lỗi ghi ổ đĩa khi nhận tệp: " + ioEx.getMessage();
                        if (observer != null) {
                            observer.onTransferFailed(id, incoming.fileName, err, false);
                        }
                        sendFileStatusQuietly(id, false, err);
                    }
                }
            }
            case FILE_END -> {
                int id = in.readInt();
                String senderSha = in.readUTF();
                IncomingTransfer incoming = incomingMap.remove(id);
                if (incoming != null) {
                    try {
                        String actualSha = incoming.finish();
                        boolean sizeOk = (incoming.getReceivedBytes() == incoming.totalBytes);
                        boolean verified = sizeOk
                                && actualSha.equalsIgnoreCase(senderSha)
                                && actualSha.equalsIgnoreCase(incoming.expectedSha256);
                        if (!verified) {
                            try {
                                Files.deleteIfExists(incoming.targetPath);
                            } catch (IOException ignoredDel) {
                            }
                        }
                        String msg = verified
                                ? "SHA-256 khớp toàn vẹn: " + incoming.targetPath.getFileName()
                                : (sizeOk ? "Cảnh báo: Mã băm SHA-256 không khớp (đã xóa tệp lỗi)"
                                : "Cảnh báo: Thiếu dữ liệu tệp nhận (đã xóa tệp lỗi)");
                        if (observer != null) {
                            observer.onTransferCompleted(id, incoming.fileName, incoming.targetPath, verified, false, msg);
                            observer.onTransferAuditRecord(incoming.fileName, incoming.getReceivedBytes(), actualSha, verified, false);
                        }
                        sendFileStatusQuietly(id, verified, msg);
                    } catch (IOException ioEx) {
                        incoming.abort();
                        String err = "Lỗi hoàn tất tệp: " + ioEx.getMessage();
                        if (observer != null) {
                            observer.onTransferFailed(id, incoming.fileName, err, false);
                        }
                        sendFileStatusQuietly(id, false, err);
                    }
                }
            }
            case FILE_STATUS -> {
                int id = in.readInt();
                boolean verified = in.readBoolean();
                String remoteNote = in.readUTF();
                OutgoingMeta meta = outgoingMeta.remove(id);
                if (meta != null && observer != null) {
                    if (verified) {
                        observer.onTransferCompleted(id, meta.fileName(), meta.file(), true, true,
                                "Đã gửi & xác thực SHA-256 (" + TienIchMang.formatBytes(meta.totalSize()) + ")");
                        observer.onTransferAuditRecord(meta.fileName(), meta.totalSize(), meta.sha256(), true, true);
                    } else {
                        observer.onTransferFailed(id, meta.fileName(), remoteNote, true);
                        observer.onTransferAuditRecord(meta.fileName(), meta.totalSize(), meta.sha256(), false, true);
                    }
                }
            }
            default -> {
            }
        }
    }

    private void sendFileStatusQuietly(int id, boolean verified, String note) {
        try {
            sender.send(LoaiGoiTin.FILE_STATUS, out -> {
                out.writeInt(id);
                out.writeBoolean(verified);
                out.writeUTF(note == null ? "" : note);
            });
        } catch (IOException ignored) {
        }
    }

    public void shutdown() {
        for (IncomingTransfer t : incomingMap.values()) {
            t.abort();
        }
        incomingMap.clear();
        outgoingMeta.clear();
        sendPool.shutdownNow();
    }

    public static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "FileNhan.bin";
        }
        String clean = rawName.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        clean = clean.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1F]", "_").trim();
        while (clean.startsWith(".")) {
            clean = clean.substring(1).trim();
        }
        clean = clean.replaceAll("[. ]+$", "").trim();
        if (clean.isEmpty() || ".".equals(clean) || "..".equals(clean)) {
            return "FileNhan.bin";
        }
        if (clean.length() > 180) {
            int start = clean.length() - 180;
            if (Character.isLowSurrogate(clean.charAt(start)) && start + 1 < clean.length()) {
                start++;
            }
            clean = clean.substring(start).replaceAll("^[. ]+", "").trim();
            if (clean.isEmpty()) {
                return "FileNhan.bin";
            }
        }
        int dot = clean.indexOf('.');
        String stem = (dot > 0) ? clean.substring(0, dot) : clean;
        if (WINDOWS_RESERVED_NAME.matcher(stem).matches()) {
            clean = "_" + clean;
        }
        return clean;
    }

    private static Path uniqueTargetPath(Path dir, String fileName) {
        Path normalizedDir = dir.toAbsolutePath().normalize();
        Path candidate = normalizedDir.resolve(fileName).normalize();
        if (!candidate.startsWith(normalizedDir)) {
            fileName = "FileNhan.bin";
            candidate = normalizedDir.resolve(fileName).normalize();
        }
        if (!Files.exists(candidate)) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            Path alt = normalizedDir.resolve(base + " (" + i + ")" + ext).normalize();
            if (alt.startsWith(normalizedDir) && !Files.exists(alt)) {
                return alt;
            }
        }
        return normalizedDir.resolve(System.currentTimeMillis() + "_" + fileName).normalize();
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
        boolean closed;

        IncomingTransfer(int id, String fileName, long totalBytes, String expectedSha256, Path targetPath) throws Exception {
            this.id = id;
            this.fileName = fileName;
            this.totalBytes = totalBytes;
            this.expectedSha256 = expectedSha256;
            this.targetPath = targetPath;
            this.fileOut = new BufferedOutputStream(Files.newOutputStream(targetPath));
            this.digest = MessageDigest.getInstance("SHA-256");
        }

        synchronized long writeChunk(long offset, byte[] chunk) throws IOException {
            if (closed) {
                throw new IOException("Phiên nhận tệp đã đóng");
            }
            if (offset != receivedBytes) {
                throw new IOException("Sai thứ tự dữ liệu tệp (offset=" + offset + ", expected=" + receivedBytes + ")");
            }
            if (receivedBytes + chunk.length > totalBytes) {
                throw new IOException("Dữ liệu tệp vượt quá dung lượng khai báo (" + totalBytes + " B)");
            }
            fileOut.write(chunk);
            digest.update(chunk);
            receivedBytes += chunk.length;
            return receivedBytes;
        }

        synchronized long getReceivedBytes() {
            return receivedBytes;
        }

        synchronized String finish() throws IOException {
            if (closed) {
                throw new IOException("Phiên nhận tệp đã đóng");
            }
            closed = true;
            try (OutputStream out = fileOut) {
                out.flush();
            }
            return TienIchMang.toHex(digest.digest());
        }

        synchronized void abort() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                fileOut.close();
            } catch (IOException ignored) {
            }
            try {
                Files.deleteIfExists(targetPath);
            } catch (IOException ignored) {
            }
        }
    }
}
