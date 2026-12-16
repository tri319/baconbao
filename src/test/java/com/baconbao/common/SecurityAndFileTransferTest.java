package com.baconbao.common;

import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.FileTransferCodec;
import com.baconbao.common.protocol.FileTransferCodec.FileChunk;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.security.SecureTcpChannel;
import com.baconbao.common.util.FileTransferManager;
import com.baconbao.common.util.FileTransferManager.TransferOutcome;
import java.awt.event.KeyEvent;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityAndFileTransferTest {

    @Test
    void secureTcpChannelEncryptsSensitivePacketsAndKeepsSignalingPlaintext()
            throws GeneralSecurityException, IOException {
        SecretKey clientKey = SecureTcpChannel.deriveSessionKey("482910", 77);
        SecretKey hostKey = SecureTcpChannel.deriveSessionKey("482910", 77);

        SecureTcpChannel clientChannel = new SecureTcpChannel();
        SecureTcpChannel hostChannel = new SecureTcpChannel();
        clientChannel.enableEncryption(clientKey);
        hostChannel.enableEncryption(hostKey);

        byte[] plainKeyBytes = ControlPayloadCodec.encodeKeyEvent(KeyEvent.VK_A, true);
        TcpPacket keyPacket = new TcpPacket(PacketType.KEY_EVENT, plainKeyBytes);

        // Write via SecureTcpChannel -> inspect raw wire packet with plain TcpCodec
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        clientChannel.write(out, keyPacket);

        TcpPacket signalingPlain = new TcpPacket(
                PacketType.PING, ControlPayloadCodec.encodeTimestamp(999_999L));
        clientChannel.write(out, signalingPlain);

        byte[] wireBytes = baos.toByteArray();

        // Raw reader (like Relay Server) sees encrypted KEY_EVENT bytes, plaintext PING bytes
        DataInputStream rawIn = new DataInputStream(new ByteArrayInputStream(wireBytes));
        TcpPacket wireKeyPacket = TcpCodec.read(rawIn);
        assertEquals(PacketType.KEY_EVENT, wireKeyPacket.getType());
        assertFalse(Arrays.equals(plainKeyBytes, wireKeyPacket.getPayload()),
                "Encrypted KEY_EVENT payload must differ from plaintext on wire");

        TcpPacket wirePingPacket = TcpCodec.read(rawIn);
        assertEquals(PacketType.PING, wirePingPacket.getType());
        assertEquals(999_999L, ControlPayloadCodec.decodeTimestamp(wirePingPacket.getPayload()));

        // Host SecureTcpChannel decrypts KEY_EVENT cleanly
        DataInputStream hostIn = new DataInputStream(new ByteArrayInputStream(wireBytes));
        TcpPacket decryptedKey = hostChannel.read(hostIn);
        assertEquals(PacketType.KEY_EVENT, decryptedKey.getType());
        assertArrayEquals(plainKeyBytes, decryptedKey.getPayload());

        assertFalse(SecureTcpChannel.isEncryptedType(PacketType.SESSION_REQ));
        assertTrue(SecureTcpChannel.isEncryptedType(PacketType.FILE_CHUNK));
        assertTrue(SecureTcpChannel.isEncryptedType(PacketType.CLIPBOARD_SYNC));
    }

    @Test
    void fileTransfer300KbOver64KbChunksVerifiesSha256(@TempDir Path tempDir) throws Exception {
        Path sourceFile = tempDir.resolve("payload-300kb.bin");
        byte[] sourceData = new byte[300 * 1024];
        new Random(2026L).nextBytes(sourceData);
        Files.write(sourceFile, sourceData);

        Path downloadDir = tempDir.resolve("NetPulseReceived");
        AtomicReference<FileTransferManager> senderRef = new AtomicReference<>();
        AtomicReference<Path> savedPathRef = new AtomicReference<>();
        AtomicInteger chunkCount = new AtomicInteger(0);

        FileTransferManager receiver = new FileTransferManager(
                packet -> senderRef.get().handlePacket(packet),
                downloadDir,
                new FileTransferManager.TransferListener() {
                    @Override
                    public void onTransferCompleted(
                            int transferId,
                            String fileName,
                            boolean upload,
                            boolean verifiedOk,
                            Path savedPath,
                            String message) {
                        if (!upload && verifiedOk) {
                            savedPathRef.set(savedPath);
                        }
                    }
                });

        FileTransferManager sender = new FileTransferManager(
                packet -> {
                    if (packet.getType() == PacketType.FILE_CHUNK) {
                        chunkCount.incrementAndGet();
                    }
                    receiver.handlePacket(packet);
                },
                tempDir.resolve("unused"),
                null);

        senderRef.set(sender);

        try (sender; receiver) {
            CompletableFuture<TransferOutcome> future = sender.sendFile(sourceFile);
            TransferOutcome outcome = future.get(10, TimeUnit.SECONDS);

            assertTrue(outcome.verifiedOk(), "Expected SHA-256 verification to succeed");
            assertEquals(5, chunkCount.get(), "300KB file must split into 5 chunks of up to 64KB");

            Path saved = savedPathRef.get();
            assertNotNull(saved);
            assertTrue(Files.isRegularFile(saved));
            assertArrayEquals(sourceData, Files.readAllBytes(saved));
        }
    }

    @Test
    void corruptedChunkFailsSha256AndCleansUpPartFile(@TempDir Path tempDir) throws Exception {
        Path sourceFile = tempDir.resolve("corrupt-test.bin");
        byte[] sourceData = new byte[300 * 1024];
        new Random(99L).nextBytes(sourceData);
        Files.write(sourceFile, sourceData);

        Path downloadDir = tempDir.resolve("NetPulseReceived");
        AtomicReference<FileTransferManager> senderRef = new AtomicReference<>();
        AtomicReference<Boolean> receiverVerified = new AtomicReference<>();
        AtomicReference<Path> savedPathRef = new AtomicReference<>();

        FileTransferManager receiver = new FileTransferManager(
                packet -> senderRef.get().handlePacket(packet),
                downloadDir,
                new FileTransferManager.TransferListener() {
                    @Override
                    public void onTransferCompleted(
                            int transferId,
                            String fileName,
                            boolean upload,
                            boolean verifiedOk,
                            Path savedPath,
                            String message) {
                        if (!upload) {
                            receiverVerified.set(verifiedOk);
                            savedPathRef.set(savedPath);
                        }
                    }
                });

        FileTransferManager sender = new FileTransferManager(
                packet -> {
                    TcpPacket delivered = packet;
                    if (packet.getType() == PacketType.FILE_CHUNK) {
                        FileChunk chunk = FileTransferCodec.decodeChunk(packet.getPayload());
                        if (chunk.chunkIndex() == 2) {
                            byte[] tampered = chunk.chunkData().clone();
                            tampered[0] ^= 0xFF;
                            delivered = new TcpPacket(
                                    PacketType.FILE_CHUNK,
                                    FileTransferCodec.encodeChunk(
                                            chunk.transferId(),
                                            chunk.chunkIndex(),
                                            tampered,
                                            tampered.length));
                        }
                    }
                    receiver.handlePacket(delivered);
                },
                tempDir.resolve("unused"),
                null);

        senderRef.set(sender);

        try (sender; receiver) {
            CompletableFuture<TransferOutcome> future = sender.sendFile(sourceFile);
            TransferOutcome outcome = future.get(10, TimeUnit.SECONDS);

            assertFalse(outcome.verifiedOk(), "Tampered chunk must fail SHA-256 verification");
            assertEquals(Boolean.FALSE, receiverVerified.get());
            assertNull(savedPathRef.get());
            assertFalse(Files.exists(downloadDir.resolve("corrupt-test.bin")));
            assertEquals(0L, Files.list(downloadDir).count(), "Temporary .part file must be deleted");
        }
    }
}
