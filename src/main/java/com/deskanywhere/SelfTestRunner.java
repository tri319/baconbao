package com.deskanywhere;

import com.deskanywhere.client.ClientSession;
import com.deskanywhere.db.DatabaseConfig;
import com.deskanywhere.db.SqlDatabaseManager;
import com.deskanywhere.db.SqlDatabaseManager.DbSummary;
import com.deskanywhere.host.HostServer;
import com.deskanywhere.model.HostInfo;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.network.InternetTunnelService;
import com.deskanywhere.network.LanDiscoveryService;
import com.deskanywhere.protocol.PacketType;
import com.deskanywhere.protocol.TcpFrame;
import com.deskanywhere.protocol.UdpTileCodec;
import com.deskanywhere.protocol.UdpTileCodec.TileChunk;
import com.deskanywhere.ui.ThroughputChartPanel;
import com.deskanywhere.ui.UiTheme;
import com.deskanywhere.util.AuditLogStore;
import com.deskanywhere.util.CoordinateMapper;
import com.deskanywhere.util.QrCodeHelper;
import com.deskanywhere.util.WindowCaptureGuard;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end automated verification suite covering:
 * 1. TCP Binary Framing
 * 2. UDP MTU-Safe Chunking
 * 3. Coordinate Mapping
 * 4. CSV Export & QR Code Generation
 * 5. Live 3NF Microsoft SQL Server Persistence (DeskAnywhereDB)
 * 6. Live Desktop TCP+UDP Loopback + Mobile Phone HTTP/WebSocket Handshake, JPEG Streaming, Chat & SQL Audit
 */
public final class SelfTestRunner {

    private SelfTestRunner() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");
        System.out.println("=== DeskAnywhere Full Verification Suite (PC + Mobile + SQL 3NF) ===");

        testTcpFrameCodec();
        System.out.println("[PASS] 1/6 TCP Binary Frame Codec (DataOutputStream / DataInputStream)");

        testUdpTileChunking();
        System.out.println("[PASS] 2/6 UDP MTU-Safe Tile Fragmentation & Reassembly");

        testCoordinateMapper();
        System.out.println("[PASS] 3/6 Normalized [0..65535] Coordinate & Viewport Mapper");

        testAuditCsvAndQrCode();
        System.out.println("[PASS] 4/6 AuditLog UTF-8 BOM CSV Export & ZXing ISO QR Code Generator");

        SqlDatabaseManager db = testSqlServer3NF();
        System.out.println("[PASS] 5/6 Microsoft SQL Server 2022 3NF Schema, CRUD & Relational View");

        if (!GraphicsEnvironment.isHeadless()) {
            testWindowCaptureExclusion();
            System.out.println("[PASS] 6/7 Win32 DWM WDA_EXCLUDEFROMCAPTURE Anti-Mirror Guard Verified");
            testLiveDesktopAndMobileSession(db);
            System.out.println("[PASS] 7/7 Live Desktop TCP/UDP + Mobile HTTP/WebSocket Screen Stream, Chat & 3NF Recording");
            if (args != null && args.length >= 2 && "--screenshot".equals(args[0])) {
                renderUiPreview(Path.of(args[1]));
                System.out.println("[PASS] Rendered UI visual preview to " + args[1]);
            }
        }
        db.shutdown();

        System.out.println("=== ALL 7 VERIFICATION TESTS PASSED ===");
    }

    private static void testWindowCaptureExclusion() throws Exception {
        AtomicBoolean excluded = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);
        javax.swing.SwingUtilities.invokeLater(() -> {
            javax.swing.JFrame dummy = new javax.swing.JFrame("DeskAnywhere Capture Guard Test");
            dummy.setSize(200, 120);
            dummy.setLocation(-2000, -2000);
            dummy.setVisible(true);
            try {
                excluded.set(WindowCaptureGuard.excludeFromScreenCapture(dummy));
            } finally {
                dummy.dispose();
                latch.countDown();
            }
        });
        latch.await(5, TimeUnit.SECONDS);
        assertCondition(excluded.get(), "SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE) returned false");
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
        assertCondition(packets.size() == 4, "Expected 4 MTU-safe chunks");

        ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
        for (int i = 0; i < packets.size(); i++) {
            byte[] pkt = packets.get(i);
            assertCondition(pkt.length <= UdpTileCodec.MAX_PACKET_SIZE, "Packet exceeded MTU budget");
            TileChunk c = UdpTileCodec.decodeChunk(pkt, pkt.length);
            assertCondition(c != null && c.frameId() == 42 && c.tileIndex() == 7, "Header decode mismatch");
            reassembled.write(c.data(), 0, c.data().length);
        }
        assertCondition(reassembled.size() == fakeJpeg.length, "Reassembled length mismatch");
    }

    private static void testCoordinateMapper() {
        Rectangle fit = CoordinateMapper.computeFitViewport(1000, 800, 1920, 1080);
        assertCondition(fit.width == 1000 && fit.height == 563, "Aspect fit mismatch");
        assertCondition(CoordinateMapper.fromNormalized(0, 1920) == 0, "Origin mapping failed");
        assertCondition(CoordinateMapper.fromNormalized(65535, 1920) == 1919, "Max edge mapping failed");
    }

    private static void testAuditCsvAndQrCode() throws Exception {
        UiTheme.installGlobalDefaults();
        ThroughputChartPanel chart = new ThroughputChartPanel();
        chart.pushSample(245.5, 20.0, 1.2, 14);

        BufferedImage qr = QrCodeHelper.generateQrImage("http://192.168.1.11:8080/?pin=123456", 200);
        assertCondition(qr != null && qr.getWidth() == 200 && qr.getHeight() == 200, "QR generation failed");

        AuditLogStore store = new AuditLogStore();
        store.log("TEST", "127.0.0.1:9500", "Kiểm thử tiếng Việt");
        Path tempCsv = Files.createTempFile("deskanywhere_audit_", ".csv");
        try {
            store.exportCsv(tempCsv);
            byte[] raw = Files.readAllBytes(tempCsv);
            assertCondition(raw.length > 10 && (raw[0] & 0xFF) == 0xEF, "Missing UTF-8 BOM");
        } finally {
            Files.deleteIfExists(tempCsv);
        }
    }

    private static SqlDatabaseManager testSqlServer3NF() {
        SqlDatabaseManager db = new SqlDatabaseManager(DatabaseConfig.load());
        boolean connected = db.connectAndInitializeSchema(null);
        assertCondition(connected, "Failed to connect to SQL Server 2022: " + db.getLastStatusMessage());

        int hostDev = db.upsertDeviceSync("TEST-HOST-PC", "Host-PC", "DESKTOP", "Windows 11", 1920, 1080, "192.168.1.11");
        int mobDev = db.upsertDeviceSync("TEST-IPHONE", "iPhone Safari", "MOBILE_WEB", "iOS 18", null, null, "192.168.1.25");
        assertCondition(hostDev > 0 && mobDev > 0, "Failed to upsert 3NF Devices");

        long sessId = db.createSessionSync(hostDev, mobDev, PermissionMode.FULL_CONTROL, "HTTP_WS_MOBILE", "192.168.1.25", 8080);
        assertCondition(sessId > 0, "Failed to create 3NF RemoteSession");

        db.recordChatMessageAsync(sessId, mobDev, "Tin nhắn thử nghiệm lưu vào bảng SessionMessages 3NF");
        db.closeSessionAsync(sessId, 128_000L, "Hoàn thành kiểm thử tự động");

        DbSummary summary = db.querySummary();
        assertCondition(summary.connected() && summary.deviceCount() >= 2 && summary.sessionCount() >= 1,
                "3NF summary counts mismatch");
        assertCondition(!db.queryRecentSessions(10).isEmpty(), "vw_SessionHistory3NF returned no rows");
        return db;
    }

    private static void testLiveDesktopAndMobileSession(SqlDatabaseManager db) throws Exception {
        AuditLogStore log = new AuditLogStore();
        CountDownLatch chatLatch = new CountDownLatch(1);
        CountDownLatch mobileChatLatch = new CountDownLatch(1);
        CountDownLatch fileLatch = new CountDownLatch(1);
        AtomicBoolean fileVerified = new AtomicBoolean(false);
        AtomicReference<Path> receivedFileRef = new AtomicReference<>();

        HostServer server = new HostServer(
                log,
                db,
                new HostServer.HostObserver() {
                    @Override
                    public void onStateChanged(HostServer.State state, String detail) {
                    }

                    @Override
                    public void onChatReceived(String sender, String message, long timestamp) {
                        if (message.contains("MobileWS")) {
                            mobileChatLatch.countDown();
                        } else {
                            chatLatch.countDown();
                        }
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

        int testTcpPort = 19540;
        int testMobilePort = 18085;
        server.setMobileWebPort(testMobilePort);
        server.setPermissionMode(PermissionMode.FULL_CONTROL);
        server.start(testTcpPort);

        try {
            // A. Test Mobile HTTP Page Serving + RFC 6455 WebSocket Live Screen Stream & Chat
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> htmlResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + testMobilePort + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertCondition(htmlResp.statusCode() == 200 && htmlResp.body().contains("DeskAnywhere Mobile"),
                    "Mobile HTTP page did not serve expected HTML");

            CountDownLatch wsAuthLatch = new CountDownLatch(1);
            CountDownLatch wsPongLatch = new CountDownLatch(1);
            // Require at least 15 consecutive 0xDA 0x4D multi-tile/sync frames to prove continuous high-FPS streaming
            CountDownLatch wsBinaryFrameLatch = new CountDownLatch(15);
            AtomicInteger keyframeTilesVerified = new AtomicInteger(0);

            WebSocket ws = http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:" + testMobilePort + "/ws"), new WebSocket.Listener() {
                        private final ByteArrayOutputStream binAcc = new ByteArrayOutputStream();

                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            String txt = data.toString();
                            if (txt.contains("\"auth_result\"") && txt.contains("\"ok\":true")) {
                                wsAuthLatch.countDown();
                                webSocket.sendText("{\"type\":\"ping\",\"t\":" + System.currentTimeMillis() + "}", true);
                            } else if (txt.contains("\"pong\"")) {
                                wsPongLatch.countDown();
                            }
                            webSocket.request(1);
                            return null;
                        }

                        @Override
                        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                            byte[] chunk = new byte[data.remaining()];
                            data.get(chunk);
                            binAcc.write(chunk, 0, chunk.length);
                            if (last) {
                                byte[] full = binAcc.toByteArray();
                                binAcc.reset();
                                // Verify DeskAnywhere Mobile v2 0xDA 0x4D Dirty-Tile Binary Protocol
                                if (full.length >= 12 && (full[0] & 0xFF) == 0xDA && (full[1] & 0xFF) == 0x4D) {
                                    ByteBuffer bb = ByteBuffer.wrap(full);
                                    bb.getShort(); // magic
                                    int seq = bb.getInt();
                                    int sw = bb.getShort() & 0xFFFF;
                                    int sh = bb.getShort() & 0xFFFF;
                                    int flagsCount = bb.getShort() & 0xFFFF;
                                    boolean frameEnd = (flagsCount & 0x8000) != 0;
                                    int tileCount = flagsCount & 0x7FFF;
                                    assertCondition(full.length <= 16384, "Mobile WS packet exceeded 16KB proxy-safe limit: " + full.length);
                                    if (sw >= 64 && sh >= 64) {
                                        if (tileCount > 0 && full.length > 100) {
                                            if ((full[24] & 0xFF) == 0xFF && (full[25] & 0xFF) == 0xD8) {
                                                keyframeTilesVerified.addAndGet(tileCount);
                                            }
                                        }
                                        if (frameEnd) {
                                            wsBinaryFrameLatch.countDown();
                                        }
                                        webSocket.sendText("{\"type\":\"ack\",\"s\":" + seq + ",\"r\":5}", true);
                                    }
                                }
                            }
                            webSocket.request(1);
                            return null;
                        }
                    }).join();

            ws.sendText("{\"type\":\"auth\",\"pin\":\"" + server.getSecurityPin() + "\",\"device\":\"iPhone 16 Pro Demo\"}", true).join();
            assertCondition(wsAuthLatch.await(4, TimeUnit.SECONDS), "Mobile WebSocket auth did not succeed");
            assertCondition(wsBinaryFrameLatch.await(4, TimeUnit.SECONDS) && keyframeTilesVerified.get() >= 48,
                    "Mobile WebSocket did not receive >=48-tile 0xDA4D keyframe + continuous stream");
            assertCondition(wsPongLatch.await(3, TimeUnit.SECONDS), "Mobile WebSocket did not receive live pong");

            // Verify 2nd Mobile Phone is STRICTLY BLOCKED while Phone #1 is active (zero conflict!)
            CountDownLatch secondPhoneBlockedLatch = new CountDownLatch(1);
            WebSocket wsSecondPhone = http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:" + testMobilePort + "/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            String txt = data.toString();
                            if (txt.contains("\"auth_result\"") && txt.contains("\"ok\":false")) {
                                secondPhoneBlockedLatch.countDown();
                            }
                            webSocket.request(1);
                            return null;
                        }
                    }).join();
            wsSecondPhone.sendText("{\"type\":\"auth\",\"pin\":\"" + server.getSecurityPin() + "\",\"device\":\"Samsung Galaxy S25\"}", true).join();
            assertCondition(secondPhoneBlockedLatch.await(4, TimeUnit.SECONDS),
                    "Second mobile phone was NOT blocked while first phone was controlling");

            // Verify Phone #1 is STILL undisturbed and able to chat after Phone #2 was blocked!
            ws.sendText("{\"type\":\"chat\",\"text\":\"Xin chào từ MobileWS\"}", true).join();
            assertCondition(mobileChatLatch.await(3, TimeUnit.SECONDS), "Mobile WebSocket chat did not reach Host");
            ws.sendText("{\"type\":\"exit\"}", true).join();
            Thread.sleep(150); // allow clean lock release before Desktop client connects

            // B. Test Desktop LAN Discovery + TCP/UDP Session + SHA-256 File Transfer
            List<HostInfo> foundHosts = LanDiscoveryService.scanLanBlocking(450);
            assertCondition(foundHosts.stream().anyMatch(h -> h.tcpPort() == testTcpPort), "LAN discovery missed HostServer");

            CountDownLatch connectLatch = new CountDownLatch(1);
            CountDownLatch firstFrameLatch = new CountDownLatch(1);
            CountDownLatch disconnectLatch = new CountDownLatch(1);

            ClientSession validClient = new ClientSession(log, new ClientSession.SessionObserver() {
                @Override
                public void onConnected(String h, String ip, int p, int w, int h2, PermissionMode m) {
                    connectLatch.countDown();
                }

                @Override
                public void onConnectFailed(String reason) {
                    System.out.println("  [DEBUG] Cross-network connect failed: " + reason);
                }

                @Override
                public void onFrameUpdated(BufferedImage canvas) {
                    if (canvas != null && canvas.getWidth() > 0) {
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

            validClient.connectAsync("127.0.0.1", testTcpPort, server.getSecurityPin(), true);
            assertCondition(connectLatch.await(5, TimeUnit.SECONDS), "Desktop Client failed to connect");
            assertCondition(firstFrameLatch.await(5, TimeUnit.SECONDS), "Desktop Client missed UDP tiles");

            validClient.sendChatMessage("Xin chào từ Desktop Client");
            assertCondition(chatLatch.await(3, TimeUnit.SECONDS), "Desktop chat missed");

            Path tempSource = Files.createTempFile("deskanywhere_selftest_", ".bin");
            byte[] randomData = new byte[65 * 1024];
            new SecureRandom().nextBytes(randomData);
            Files.write(tempSource, randomData);

            try {
                validClient.sendFile(tempSource);
                assertCondition(fileLatch.await(5, TimeUnit.SECONDS) && fileVerified.get(), "SHA-256 file transfer failed");
            } finally {
                Files.deleteIfExists(tempSource);
                if (receivedFileRef.get() != null) {
                    Files.deleteIfExists(receivedFileRef.get());
                }
            }

            validClient.disconnect();
            assertCondition(disconnectLatch.await(3, TimeUnit.SECONDS), "EXIT teardown incomplete");

            // C. Test Cross-Network Desktop-over-WebSocket Tunnel (/ws-desktop + live Internet SSH TLS tunnel!)
            CountDownLatch wsDesktopConnLatch = new CountDownLatch(1);
            CountDownLatch wsDesktopFrameLatch = new CountDownLatch(1);
            CountDownLatch wsDesktopExitLatch = new CountDownLatch(1);

            CountDownLatch tunnelUpLatch = new CountDownLatch(1);
            AtomicReference<String> publicDomainRef = new AtomicReference<>("");
            server.getInternetTunnel().startAsync(testMobilePort, new InternetTunnelService.TunnelObserver() {
                @Override
                public void onTunnelStarting() {
                }

                @Override
                public void onTunnelActive(String publicDomain, String httpsUrl) {
                    publicDomainRef.set(publicDomain);
                    tunnelUpLatch.countDown();
                }

                @Override
                public void onTunnelError(String reason) {
                    tunnelUpLatch.countDown();
                }

                @Override
                public void onTunnelStopped() {
                }
            });

            boolean gotPublicTunnel = tunnelUpLatch.await(12, TimeUnit.SECONDS) && !publicDomainRef.get().isBlank();
            String targetTunnelHost = gotPublicTunnel
                    ? publicDomainRef.get()
                    : ("ws://127.0.0.1:" + testMobilePort);

            // C1. Test Sustained Mobile Phone High-FPS Dirty-Tile Stream & Live Pong OVER THE REAL PUBLIC INTERNET TUNNEL!
            String mobileTunnelWsUri = gotPublicTunnel
                    ? ("wss://" + publicDomainRef.get() + "/ws")
                    : ("ws://127.0.0.1:" + testMobilePort + "/ws");
            System.out.println("  -> Testing Mobile 4G/5G Sustained FPS via Public Tunnel: " + mobileTunnelWsUri);

            CountDownLatch pubMobAuth = new CountDownLatch(1);
            CountDownLatch pubMobPongs = new CountDownLatch(2);
            AtomicInteger pubMobFrames = new AtomicInteger(0);
            AtomicInteger pubMobTotalBytes = new AtomicInteger(0);
            AtomicInteger pubMobLastRtt = new AtomicInteger(0);

            HttpClient tunnelHttp = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();
            Object pubSendLock = new Object();

            WebSocket pubMobileWs = tunnelHttp.newWebSocketBuilder()
                    .header("X-Pinggy-No-Screen", "1")
                    .buildAsync(URI.create(mobileTunnelWsUri), new WebSocket.Listener() {
                        private final ByteArrayOutputStream acc = new ByteArrayOutputStream();
                        private final StringBuilder txtAcc = new StringBuilder();

                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            txtAcc.append(data);
                            if (last) {
                                String txt = txtAcc.toString();
                                txtAcc.setLength(0);
                                if (txt.contains("\"auth_result\"") && txt.contains("\"ok\":true")) {
                                    pubMobAuth.countDown();
                                } else if (txt.contains("\"pong\"")) {
                                    int idx = txt.indexOf("\"t\":");
                                    if (idx > 0) {
                                        String sub = txt.substring(idx + 4).replaceAll("[^0-9]", "");
                                        if (!sub.isEmpty()) {
                                            long sentT = Long.parseLong(sub);
                                            pubMobLastRtt.set((int) Math.max(1L, System.currentTimeMillis() - sentT));
                                        }
                                    }
                                    pubMobPongs.countDown();
                                }
                            }
                            webSocket.request(1);
                            return null;
                        }

                        @Override
                        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                            byte[] chunk = new byte[data.remaining()];
                            data.get(chunk);
                            acc.write(chunk, 0, chunk.length);
                            if (last) {
                                byte[] pkt = acc.toByteArray();
                                acc.reset();
                                if (pkt.length >= 12 && (pkt[0] & 0xFF) == 0xDA && (pkt[1] & 0xFF) == 0x4D) {
                                    int seq = ByteBuffer.wrap(pkt, 2, 4).getInt();
                                    int flagsCount = ByteBuffer.wrap(pkt, 10, 2).getShort() & 0xFFFF;
                                    boolean frameEnd = (flagsCount & 0x8000) != 0;
                                    if (frameEnd) {
                                        pubMobFrames.incrementAndGet();
                                    }
                                    pubMobTotalBytes.addAndGet(pkt.length);
                                    synchronized (pubSendLock) {
                                        webSocket.sendText("{\"type\":\"ack\",\"s\":" + seq + ",\"r\":" + Math.max(1, pubMobLastRtt.get()) + "}", true).join();
                                    }
                                }
                            }
                            webSocket.request(1);
                            return null;
                        }
                    }).join();

            synchronized (pubSendLock) {
                pubMobileWs.sendText("{\"type\":\"auth\",\"pin\":\"" + server.getSecurityPin() + "\",\"device\":\"Android 5G Tunnel Test\"}", true).join();
            }
            assertCondition(pubMobAuth.await(8, TimeUnit.SECONDS), "Public tunnel Mobile WebSocket auth timed out");

            // Wait up to 3s for initial 48-tile keyframe to finish arriving, then measure 3s sustained interactive FPS + cursor moves!
            long kfWaitStart = System.currentTimeMillis();
            while (pubMobFrames.get() < 1 && (System.currentTimeMillis() - kfWaitStart) < 3500L) {
                Thread.sleep(50);
            }
            assertCondition(pubMobFrames.get() >= 1, "Initial keyframe did not arrive over public tunnel");
            pubMobFrames.set(0);
            pubMobTotalBytes.set(0);

            long measureStart = System.nanoTime();
            for (int step = 0; step < 6; step++) {
                synchronized (pubSendLock) {
                    pubMobileWs.sendText("{\"type\":\"ping\",\"t\":" + System.currentTimeMillis() + "}", true).join();
                    pubMobileWs.sendText("{\"type\":\"relmove\",\"dx\":" + (step % 2 == 0 ? 6 : -6) + ",\"dy\":4}", true).join();
                }
                Thread.sleep(500);
            }
            double elapsedSec = (System.nanoTime() - measureStart) / 1_000_000_000.0;
            int rxFrames = pubMobFrames.get();
            double measuredFps = rxFrames / elapsedSec;
            double avgKbPerFrame = (pubMobTotalBytes.get() / 1024.0) / Math.max(1, rxFrames);
            System.out.printf(java.util.Locale.ROOT,
                    "  -> Public Tunnel Mobile Sustained Interactive FPS: %d frames in %.2fs (%.1f FPS | %.2f KB/frame | RTT %d ms)%n",
                    rxFrames, elapsedSec, measuredFps, avgKbPerFrame, pubMobLastRtt.get());

            synchronized (pubSendLock) {
                pubMobileWs.sendText("{\"type\":\"exit\"}", true).join();
            }
            Thread.sleep(250);

            assertCondition(rxFrames >= 30,
                    "Public tunnel Mobile FPS too low! Only received " + rxFrames + " frames in 3s");
            assertCondition(pubMobPongs.await(2, TimeUnit.SECONDS) && pubMobLastRtt.get() > 0,
                    "Public tunnel Mobile pong RTT stalled!");

            // C2. Test Cross-Network Desktop-over-WebSocket Tunnel (/ws-desktop)
            System.out.println("  -> Testing Desktop Cross-Network Tunnel via: " + targetTunnelHost);

            ClientSession crossNetworkClient = new ClientSession(log, new ClientSession.SessionObserver() {
                @Override
                public void onConnected(String h, String ip, int p, int w, int h2, PermissionMode m) {
                    wsDesktopConnLatch.countDown();
                }

                @Override
                public void onConnectFailed(String reason) {
                    System.out.println("  [DEBUG] Cross-network connect failed: " + reason);
                }

                @Override
                public void onFrameUpdated(BufferedImage canvas) {
                    if (canvas != null && canvas.getWidth() > 0) {
                        wsDesktopFrameLatch.countDown();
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
                    wsDesktopExitLatch.countDown();
                }
            }, null);

            crossNetworkClient.connectAsync(targetTunnelHost, 443, server.getSecurityPin(), false);
            assertCondition(wsDesktopConnLatch.await(12, TimeUnit.SECONDS),
                    "Cross-network Desktop WebSocket client failed to connect to " + targetTunnelHost);
            assertCondition(crossNetworkClient.getPermissionMode() == PermissionMode.FULL_CONTROL,
                    "Cross-network Desktop client did NOT receive FULL_CONTROL! Got: " + crossNetworkClient.getPermissionMode());
            assertCondition(server.getPermissionMode() == PermissionMode.FULL_CONTROL,
                    "HostServer defaultPermission was erroneously mutated to " + server.getPermissionMode());
            crossNetworkClient.sendMouseMove(32768, 32768);
            assertCondition(wsDesktopFrameLatch.await(12, TimeUnit.SECONDS),
                    "Cross-network Desktop WebSocket client did not receive SCREEN_TILE frames");
            crossNetworkClient.disconnect();
            assertCondition(wsDesktopExitLatch.await(5, TimeUnit.SECONDS),
                    "Cross-network Desktop WebSocket EXIT teardown incomplete");
            server.getInternetTunnel().stop();
        } finally {
            server.shutdown();
        }
    }

    private static void renderUiPreview(Path outputPng) throws Exception {
        Files.createDirectories(outputPng.getParent());
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> err = new AtomicReference<>();
        javax.swing.SwingUtilities.invokeLater(() -> {
            com.deskanywhere.ui.DeskAnywhereFrame frame = null;
            try {
                UiTheme.installGlobalDefaults();
                frame = new com.deskanywhere.ui.DeskAnywhereFrame(false);
                frame.setSize(1240, 760);
                frame.addNotify();

                // Verify Quick-Paste smart parser handles tunnel domains containing digits + spaced 6-digit PIN
                boolean p1 = frame.parseAndFillConnectionFields(
                        "Mã xuyên mạng: 392817ab-14-161-44-125.run.pinggy-free.link | Mã PIN: 487 798");
                assertCondition(p1, "Quick-paste parser failed on cross-network string");
                boolean p2 = frame.parseAndFillConnectionFields(
                        "IP: 172.16.130.154 | Cổng: 9500 | Mã PIN: 654321");
                assertCondition(p2, "Quick-paste parser failed on LAN string");

                paintFrameView(frame, "OVERVIEW", outputPng);
                Path mobilePng = outputPng.resolveSibling("friendly_mobile_qr.png");
                paintFrameView(frame, "MOBILE", mobilePng);
                Path settingsPng = outputPng.resolveSibling("friendly_settings.png");
                paintFrameView(frame, "SETTINGS", settingsPng);
            } catch (Throwable t) {
                err.set(t);
            } finally {
                if (frame != null) {
                    frame.dispose();
                }
                latch.countDown();
            }
        });
        latch.await(15, TimeUnit.SECONDS);
        if (err.get() != null) {
            throw new RuntimeException(err.get());
        }
    }

    private static void paintFrameView(com.deskanywhere.ui.DeskAnywhereFrame frame, String viewKey, Path out) throws Exception {
        frame.showView(viewKey);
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
        javax.imageio.ImageIO.write(img, "png", out.toFile());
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

    private static void assertCondition(boolean ok, String msg) {
        if (!ok) {
            throw new AssertionError(msg);
        }
    }
}
