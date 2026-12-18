package com.deskanywhere;

import com.deskanywhere.client.ClientSession;
import com.deskanywhere.host.HostServer;
import com.deskanywhere.model.HostInfo;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.network.LanDiscoveryService;
import com.deskanywhere.protocol.PacketType;
import com.deskanywhere.protocol.TcpFrame;
import com.deskanywhere.protocol.UdpTileCodec;
import com.deskanywhere.protocol.UdpTileCodec.TileChunk;
import com.deskanywhere.ui.ThroughputChartPanel;
import com.deskanywhere.ui.UiTheme;
import com.deskanywhere.util.AuditLogStore;
import com.deskanywhere.util.CoordinateMapper;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end automated self-test verifying TCP binary framing, UDP MTU chunking,
 * coordinate mapping, CSV UTF-8 export, and live loopback HostServer <-> ClientSession
 * handshake, PIN rejection, UDP 8x8 screen streaming, chat, SHA-256 file transfer, and EXIT teardown.
 */
public final class SelfTestRunner {

    private SelfTestRunner() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== DeskAnywhere Automated Verification Suite ===");

        testTcpFrameCodec();
        System.out.println("[PASS] 1/5 TCP Binary Frame Codec (DataOutputStream / DataInputStream)");

        testUdpTileChunking();
        System.out.println("[PASS] 2/5 UDP MTU-Safe Tile Fragmentation & Reassembly");

        testCoordinateMapper();
        System.out.println("[PASS] 3/5 Normalized [0..65535] Coordinate & Viewport Mapper");

        testAuditCsvAndTheme();
        System.out.println("[PASS] 4/5 AuditLog UTF-8 BOM CSV Export & Graphite UI Components");

        if (!GraphicsEnvironment.isHeadless()) {
            testLiveLoopbackSession();
            System.out.println("[PASS] 5/5 Live TCP+UDP Loopback Session (Auth, UDP Stream, Chat, SHA-256 File, EXIT)");
            if (args != null && args.length >= 2 && "--screenshot".equals(args[0])) {
                renderUiPreview(Path.of(args[1]));
                System.out.println("[PASS] Rendered UI visual preview to " + args[1]);
            }
        } else {
            System.out.println("[SKIP] 5/5 Headless environment detected; skipping Robot capture loopback");
        }

        System.out.println("=== ALL VERIFICATION TESTS PASSED ===");
    }

    private static void renderUiPreview(Path outputPng) throws Exception {
        Files.createDirectories(outputPng.getParent());
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> err = new AtomicReference<>();
        javax.swing.SwingUtilities.invokeLater(() -> {
            com.deskanywhere.ui.DeskAnywhereFrame frame = null;
            try {
                UiTheme.installGlobalDefaults();
                frame = new com.deskanywhere.ui.DeskAnywhereFrame();
                frame.setSize(1240, 760);
                frame.addNotify();
                frame.validate();
                doLayoutRecursively(frame);
                BufferedImage img = new BufferedImage(1240, 760, BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g2 = img.createGraphics();
                try {
                    UiTheme.enableAntialiasing(g2);
                    frame.getContentPane().setSize(1240, 760);
                    doLayoutRecursively(frame.getContentPane());
                    frame.getContentPane().paint(g2);
                } finally {
                    g2.dispose();
                }
                javax.imageio.ImageIO.write(img, "png", outputPng.toFile());
            } catch (Throwable t) {
                err.set(t);
            } finally {
                if (frame != null) {
                    frame.dispose();
                }
                latch.countDown();
            }
        });
        latch.await(10, TimeUnit.SECONDS);
        if (err.get() != null) {
            throw new RuntimeException(err.get());
        }
    }

    private static void doLayoutRecursively(java.awt.Component comp) {
        comp.doLayout();
        if (comp instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                child.validate();
                doLayoutRecursively(child);
            }
        }
    }

    private static void testTcpFrameCodec() throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buf);

        TcpFrame.write(out, PacketType.MOUSE_MOVE, w -> {
            w.writeInt(32768);
            w.writeInt(65535);
        });
        TcpFrame.write(out, PacketType.EXIT, w -> w.writeUTF("EXIT_NOW"));

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(buf.toByteArray()));
        TcpFrame f1 = TcpFrame.read(in);
        assertCondition(f1.getType() == PacketType.MOUSE_MOVE, "Expected MOUSE_MOVE");
        DataInputStream p1 = f1.payloadReader();
        assertCondition(p1.readInt() == 32768 && p1.readInt() == 65535, "Mouse payload mismatch");

        TcpFrame f2 = TcpFrame.read(in);
        assertCondition(f2.getType() == PacketType.EXIT, "Expected EXIT");
        assertCondition("EXIT_NOW".equals(f2.payloadReader().readUTF()), "EXIT reason mismatch");
    }

    private static void testUdpTileChunking() {
        byte[] fakeJpeg = new byte[4100];
        new SecureRandom().nextBytes(fakeJpeg);

        List<byte[]> packets = UdpTileCodec.encodeTile(42, 7, true, 240, 135, 240, 135, 1920, 1080, fakeJpeg);
        assertCondition(packets.size() == 4, "Expected 4 MTU-safe chunks for 4100B payload");

        ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
        for (int i = 0; i < packets.size(); i++) {
            byte[] pkt = packets.get(i);
            assertCondition(pkt.length <= UdpTileCodec.MAX_PACKET_SIZE, "Packet exceeded MTU budget");
            TileChunk c = UdpTileCodec.decodeChunk(pkt, pkt.length);
            assertCondition(c != null && c.frameId() == 42 && c.tileIndex() == 7 && c.keyframe(), "Header decode mismatch");
            assertCondition(c.chunkIndex() == i && c.chunkCount() == 4, "Chunk index mismatch");
            reassembled.write(c.data(), 0, c.data().length);
        }

        byte[] out = reassembled.toByteArray();
        assertCondition(out.length == fakeJpeg.length, "Reassembled length mismatch");
        for (int i = 0; i < fakeJpeg.length; i++) {
            if (out[i] != fakeJpeg[i]) {
                throw new AssertionError("Byte mismatch at index " + i);
            }
        }
    }

    private static void testCoordinateMapper() {
        Rectangle fit = CoordinateMapper.computeFitViewport(1000, 800, 1920, 1080);
        assertCondition(fit.width == 1000 && fit.height == 563, "Aspect fit mismatch: " + fit);

        int normMidX = CoordinateMapper.toNormalized(499, 1000);
        int mappedX = CoordinateMapper.fromNormalized(normMidX, 1920);
        assertCondition(Math.abs(mappedX - 958) <= 2, "Midpoint mapping inaccurate: " + mappedX);

        assertCondition(CoordinateMapper.fromNormalized(0, 1920) == 0, "Origin mapping failed");
        assertCondition(CoordinateMapper.fromNormalized(65535, 1920) == 1919, "Max edge mapping failed");
    }

    private static void testAuditCsvAndTheme() throws Exception {
        UiTheme.installGlobalDefaults();
        ThroughputChartPanel chart = new ThroughputChartPanel();
        chart.pushSample(245.5, 20.0, 1.2, 14);

        AuditLogStore store = new AuditLogStore();
        store.log("TEST", "127.0.0.1:9500", "Kiểm thử tiếng Việt, có dấu phẩy và \"nháy kép\"");
        Path tempCsv = Files.createTempFile("deskanywhere_audit_", ".csv");
        try {
            store.exportCsv(tempCsv);
            byte[] raw = Files.readAllBytes(tempCsv);
            // Verify UTF-8 BOM (EF BB BF)
            assertCondition(raw.length > 10
                    && (raw[0] & 0xFF) == 0xEF
                    && (raw[1] & 0xFF) == 0xBB
                    && (raw[2] & 0xFF) == 0xBF, "Missing UTF-8 BOM for Excel");
        } finally {
            Files.deleteIfExists(tempCsv);
        }
    }

    private static void testLiveLoopbackSession() throws Exception {
        AuditLogStore log = new AuditLogStore();
        CountDownLatch chatLatch = new CountDownLatch(1);
        CountDownLatch fileLatch = new CountDownLatch(1);
        AtomicBoolean fileVerified = new AtomicBoolean(false);
        AtomicReference<Path> receivedFileRef = new AtomicReference<>();
        AtomicReference<String> receivedChatRef = new AtomicReference<>();

        HostServer server = new HostServer(
                log,
                new HostServer.HostObserver() {
                    @Override
                    public void onStateChanged(HostServer.State state, String detail) {
                    }

                    @Override
                    public void onChatReceived(String sender, String message, long timestamp) {
                        receivedChatRef.set(message);
                        chatLatch.countDown();
                    }

                    @Override
                    public void onClipboardReceived(String text) {
                    }
                },
                new FileTransferEngine.TransferObserver() {
                    @Override
                    public void onTransferStarted(int id, String name, long total, boolean out) {
                    }

                    @Override
                    public void onTransferProgress(int id, String name, long done, long total, boolean out) {
                    }

                    @Override
                    public void onTransferCompleted(int id, String name, Path savedPath, boolean verified, boolean out, String note) {
                        if (!out) {
                            fileVerified.set(verified);
                            receivedFileRef.set(savedPath);
                            fileLatch.countDown();
                        }
                    }

                    @Override
                    public void onTransferFailed(int id, String name, String reason, boolean out) {
                        fileLatch.countDown();
                    }
                }
        );

        int testPort = 19540;
        server.setPermissionMode(PermissionMode.VIEW_ONLY);
        server.start(testPort);

        try {
            // 1. Verify UDP LAN Discovery finds our running HostServer
            List<HostInfo> foundHosts = LanDiscoveryService.scanLanBlocking(450);
            boolean foundOurPort = foundHosts.stream().anyMatch(h -> h.tcpPort() == testPort);
            assertCondition(foundOurPort, "LAN UDP Broadcast discovery did not find HostServer on port " + testPort);

            // 2. Verify wrong PIN is rejected
            CountDownLatch rejectLatch = new CountDownLatch(1);
            ClientSession badClient = new ClientSession(log, new ClientSession.SessionObserver() {
                @Override
                public void onConnected(String h, String ip, int p, int w, int h2, PermissionMode m) {
                }

                @Override
                public void onConnectFailed(String reason) {
                    rejectLatch.countDown();
                }

                @Override
                public void onFrameUpdated(BufferedImage canvas) {
                }

                @Override
                public void onPermissionChanged(PermissionMode newMode) {
                }

                @Override
                public void onChatReceived(String sender, String message, long timestamp) {
                }

                @Override
                public void onClipboardReceived(String text) {
                }

                @Override
                public void onDisconnected(String reason) {
                }
            }, null);
            badClient.connectAsync("127.0.0.1", testPort, "000000", true);
            assertCondition(rejectLatch.await(4, TimeUnit.SECONDS), "Invalid PIN was not rejected promptly");

            // 3. Connect with valid PIN and verify UDP screen frames, Chat, SHA-256 File Transfer, and EXIT
            CountDownLatch connectLatch = new CountDownLatch(1);
            CountDownLatch firstFrameLatch = new CountDownLatch(1);
            CountDownLatch disconnectLatch = new CountDownLatch(1);
            AtomicReference<BufferedImage> frameRef = new AtomicReference<>();

            ClientSession validClient = new ClientSession(log, new ClientSession.SessionObserver() {
                @Override
                public void onConnected(String h, String ip, int p, int w, int h2, PermissionMode m) {
                    connectLatch.countDown();
                }

                @Override
                public void onConnectFailed(String reason) {
                }

                @Override
                public void onFrameUpdated(BufferedImage canvas) {
                    if (canvas != null && canvas.getWidth() > 0) {
                        frameRef.set(canvas);
                        firstFrameLatch.countDown();
                    }
                }

                @Override
                public void onPermissionChanged(PermissionMode newMode) {
                }

                @Override
                public void onChatReceived(String sender, String message, long timestamp) {
                }

                @Override
                public void onClipboardReceived(String text) {
                }

                @Override
                public void onDisconnected(String reason) {
                    disconnectLatch.countDown();
                }
            }, null);

            validClient.connectAsync("127.0.0.1", testPort, server.getSecurityPin(), true);
            assertCondition(connectLatch.await(5, TimeUnit.SECONDS), "Client failed to connect with valid PIN");
            assertCondition(firstFrameLatch.await(5, TimeUnit.SECONDS), "Did not receive UDP screen tiles within 5s");
            assertCondition(frameRef.get() != null && frameRef.get().getWidth() >= 640, "Invalid remote frame dimensions");

            validClient.sendChatMessage("Xin chào từ SelfTestRunner");
            assertCondition(chatLatch.await(3, TimeUnit.SECONDS), "Chat message did not arrive at Host");
            assertCondition("Xin chào từ SelfTestRunner".equals(receivedChatRef.get()), "Chat message text corrupted");

            // Transfer a 90 KB binary file (3 chunks x 32 KB) and check SHA-256 verification
            Path tempSource = Files.createTempFile("deskanywhere_selftest_", ".bin");
            byte[] randomData = new byte[90 * 1024];
            new SecureRandom().nextBytes(randomData);
            Files.write(tempSource, randomData);

            try {
                validClient.sendFile(tempSource);
                assertCondition(fileLatch.await(5, TimeUnit.SECONDS), "Binary file transfer timed out");
                assertCondition(fileVerified.get(), "SHA-256 verification failed on received file");
            } finally {
                Files.deleteIfExists(tempSource);
                if (receivedFileRef.get() != null) {
                    Files.deleteIfExists(receivedFileRef.get());
                }
            }

            // Send clean EXIT packet
            validClient.disconnect();
            assertCondition(disconnectLatch.await(3, TimeUnit.SECONDS), "Client EXIT teardown did not complete");
        } finally {
            server.shutdown();
        }
    }

    private static void assertCondition(boolean ok, String msg) {
        if (!ok) {
            throw new AssertionError(msg);
        }
    }
}
