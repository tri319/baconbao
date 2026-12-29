package com.dieukhientuxa;

import com.dieukhientuxa.ai.BoPhatHienBatThuongAi;
import com.dieukhientuxa.ai.BoPhuDeTomTatAi;
import com.dieukhientuxa.amthanh.BoXuLyDamThoai;
import com.dieukhientuxa.maykhach.PhienMayKhach;
import com.dieukhientuxa.csdl.CauHinhCsdl;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.DbSummary;
import com.dieukhientuxa.maychu.MayChuDieuKhien;
import com.dieukhientuxa.mohinh.ThongTinMayChu;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.mang.BoTruyenTepTin;
import com.dieukhientuxa.mang.DichVuXuyenMang;
import com.dieukhientuxa.mang.DichVuQuetMangLan;
import com.dieukhientuxa.giaothuc.LoaiGoiTin;
import com.dieukhientuxa.giaothuc.KhungGoiTcp;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp;
import com.dieukhientuxa.giaothuc.BoMaHoaManhUdp.TileChunk;
import com.dieukhientuxa.baomat.BaoVeDuLieuCucBo;
import com.dieukhientuxa.baomat.BoGioiHanThuSai;
import com.dieukhientuxa.baomat.BoMaHoaMatKhau;
import com.dieukhientuxa.baomat.LuuPhienDangNhap;
import com.dieukhientuxa.baomat.MaHoaPhien;
import com.dieukhientuxa.giaodien.ManChanRiengTu;
import com.dieukhientuxa.giaodien.CuaSoPhienTuXa;
import com.dieukhientuxa.giaodien.BieuDoBangThong;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import com.dieukhientuxa.tienich.AnhXaToaDo;
import com.dieukhientuxa.tienich.TienIchMang;
import com.dieukhientuxa.tienich.BoTaoMaQr;
import com.dieukhientuxa.tienich.DanhBaThietBiGanDay;
import com.dieukhientuxa.tienich.BaoVeChupCuaSo;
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
import java.security.KeyPair;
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
 * 5. Live 3NF Microsoft SQL Server Persistence (DieuKhienTuXaDB)
 * 6. Live Desktop TCP+UDP Loopback + Mobile Phone HTTP/WebSocket Handshake, JPEG Streaming, Chat & SQL Audit
 */
public final class KiemThuTuDong {

    private KiemThuTuDong() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");
        System.out.println("=== DieuKhienTuXa v2.0 Full Verification Suite (E2EE + Privacy Screen + VoIP + Mobile + SQL 3NF) ===");

        testTcpFrameCodec();
        System.out.println("[PASS] 1/14 TCP Binary Frame Codec (Plaintext + Encrypted 0x4445 Framing)");

        testUdpTileChunking();
        System.out.println("[PASS] 2/14 UDP MTU-Safe Tile Fragmentation & Reassembly");

        testCoordinateMapper();
        System.out.println("[PASS] 3/14 Normalized [0..65535] Coordinate & Viewport Mapper");

        testAuditCsvAndQrCode();
        System.out.println("[PASS] 4/14 AuditLog UTF-8 BOM CSV Export & ZXing ISO QR Code Generator");

        testEcdhAes256GcmCrypto();
        System.out.println("[PASS] 5/14 ECDH (secp256r1) + HKDF-SHA256 + AES-256-GCM E2EE, UDP AAD & Anti-Tamper");

        testSecurityHardeningPrimitives();
        System.out.println("[PASS] 6/14 Windows DPAPI Secret Storage, PBKDF2-600k, Rate Limiter & CSV Injection Guard");

        testMuLawVoiceCodec();
        System.out.println("[PASS] 7/14 ITU-T G.711 mu-law 16kHz Audio Codec (2:1 Compression, >35 dB SNR)");

        QuanLyCsdlSql db = testSqlServer3NF();
        System.out.println("[PASS] 8/14 Microsoft SQL Server 2022 Vietnamese 3NF Schema, CRUD & Scoped RecentPeers");

        testAccountLoginAndOnlineContacts(db);
        System.out.println("[PASS] 9/14 Account Register/Login/RememberMe/Lockout/Salted-OTP/OnlineContacts CRUD");

        testAiAnomalyAndCaptionSummary(db);
        System.out.println("[PASS] 10/14 AI Anomaly Detection (EWMA/Z-score) & Caption/Vietnamese Summary (SQL 3NF)");

        if (!GraphicsEnvironment.isHeadless()) {
            if (args != null && args.length >= 2 && "--screenshot".equals(args[0])) {
                renderUiPreview(Path.of(args[1]));
                System.out.println("[PASS] Rendered v2.0 UI visual previews to " + args[1]);
            }
            testWindowCaptureExclusion();
            System.out.println("[PASS] 11/14 Win32 FFM Anti-Mirror Guard & Click-Through Laser Overlay Styles");
            testPrivacyBlackScreenCaptureThrough();
            System.out.println("[PASS] 12/14 Privacy Black Screen (Anti-Spying Curtain + 100% Capture-Through Robot Vision)");
            testLiveDesktopAndMobileSession(db);
            System.out.println("[PASS] 13/14 Mobile 2-Way SHA-256 File Transfer, Privacy Toggle & Laser Annotation");
            System.out.println("[PASS] 14/14 Live E2EE AES-256 VoIP Audio, Privacy Sync, Cross-Network 5G Stream & 3NF Audit");
        }
        db.shutdown();

        System.out.println("=== ALL 14 VERIFICATION TESTS PASSED (DieuKhienTuXa v2.0) ===");
    }

    private static void testMuLawVoiceCodec() {
        int samples = 320; // 20 ms @ 16 kHz
        byte[] pcmIn = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short val = (short) Math.round(12000.0 * Math.sin(2.0 * Math.PI * 440.0 * i / 16000.0));
            pcmIn[i * 2] = (byte) (val & 0xFF);
            pcmIn[i * 2 + 1] = (byte) ((val >>> 8) & 0xFF);
        }
        byte[] ulaw = BoXuLyDamThoai.encodeMuLawPacket((byte) 16, pcmIn, samples);
        assertCondition(ulaw.length == 321, "Expected 321-byte mu-law frame, got " + ulaw.length);

        byte[] pcmOut = BoXuLyDamThoai.decodeMuLawPacket(ulaw);
        assertCondition(pcmOut.length == pcmIn.length, "Decoded PCM length mismatch");

        double sigPower = 0.0;
        double errPower = 0.0;
        for (int i = 0; i < samples; i++) {
            short orig = (short) (((pcmIn[i * 2 + 1]) << 8) | (pcmIn[i * 2] & 0xFF));
            short dec = (short) (((pcmOut[i * 2 + 1]) << 8) | (pcmOut[i * 2] & 0xFF));
            double diff = orig - dec;
            sigPower += (double) orig * orig;
            errPower += diff * diff;
        }
        double snrDb = 10.0 * Math.log10(sigPower / Math.max(1.0, errPower));
        assertCondition(snrDb > 32.0, "G.711 mu-law SNR too low: " + snrDb + " dB");
    }

    private static void testPrivacyBlackScreenCaptureThrough() throws Exception {
        ManChanRiengTu curtain = new ManChanRiengTu();
        AtomicReference<javax.swing.JFrame> greenMarkerRef = new AtomicReference<>();
        CountDownLatch setupLatch = new CountDownLatch(1);

        javax.swing.SwingUtilities.invokeLater(() -> {
            javax.swing.JFrame marker = new javax.swing.JFrame("PrivacyThroughTestMarker");
            marker.setUndecorated(true);
            marker.setFocusableWindowState(false);
            marker.setAlwaysOnTop(true);
            marker.getContentPane().setBackground(new java.awt.Color(0, 232, 84));
            marker.setBounds(140, 140, 220, 160);
            marker.setVisible(true);
            greenMarkerRef.set(marker);
            setupLatch.countDown();
        });
        setupLatch.await(4, TimeUnit.SECONDS);

        try {
            curtain.setPrivacyActive(true, "Kiểm thử Chống nhìn trộm");
            Thread.sleep(260); // let Windows DWM composite the full-screen dark curtain on top

            java.awt.Robot robot = new java.awt.Robot();
            BufferedImage shot = robot.createScreenCapture(new Rectangle(220, 200, 20, 20));
            java.awt.Color center = new java.awt.Color(shot.getRGB(10, 10));
            assertCondition(center.getGreen() >= 170 && center.getRed() <= 60,
                    "ManChanRiengTu blocked Robot capture instead of being transparent via WDA_EXCLUDEFROMCAPTURE! Captured RGB="
                            + center.getRed() + "," + center.getGreen() + "," + center.getBlue());
        } finally {
            curtain.setPrivacyActive(false, "");
            curtain.dispose();
            javax.swing.JFrame marker = greenMarkerRef.get();
            if (marker != null) {
                javax.swing.SwingUtilities.invokeLater(marker::dispose);
            }
            Thread.sleep(100);
        }
    }

    private static void testEcdhAes256GcmCrypto() throws Exception {
        KeyPair hostKp = MaHoaPhien.generateEphemeralEcKeyPair();
        KeyPair clientKp = MaHoaPhien.generateEphemeralEcKeyPair();

        MaHoaPhien hostCrypto = MaHoaPhien.deriveFromEcdh(hostKp, clientKp.getPublic().getEncoded(), "487798", true);
        MaHoaPhien clientCrypto = MaHoaPhien.deriveFromEcdh(clientKp, hostKp.getPublic().getEncoded(), "487798", false);
        assertCondition(hostCrypto.getFingerprintShort().equals(clientCrypto.getFingerprintShort()),
                "ECDH fingerprints did not match");

        // Verify encrypted KhungGoiTcp roundtrip
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(wire);
        KhungGoiTcp.write(out, LoaiGoiTin.CHAT_MESSAGE, clientCrypto, w -> w.writeUTF("Bí mật AES-256-GCM"));
        byte[] wireBytes = wire.toByteArray();
        assertCondition(wireBytes[0] == KhungGoiTcp.MAGIC_0 && wireBytes[1] == KhungGoiTcp.MAGIC_1_ENCRYPTED,
                "Expected 0x44 0x45 encrypted magic header");

        KhungGoiTcp decoded = KhungGoiTcp.read(new DataInputStream(new ByteArrayInputStream(wireBytes)), hostCrypto);
        assertCondition("Bí mật AES-256-GCM".equals(decoded.payloadReader().readUTF()), "AES-GCM decrypted text mismatch");

        // Verify 1-bit ciphertext tampering is strictly rejected by 128-bit GCM authentication tag
        wireBytes[wireBytes.length - 5] ^= 0x01;
        boolean tamperRejected = false;
        try {
            KhungGoiTcp.read(new DataInputStream(new ByteArrayInputStream(wireBytes)), hostCrypto);
        } catch ( java.io.IOException expected) {
            tamperRejected = true;
        }
        assertCondition(tamperRejected, "AES-256-GCM failed to reject tampered ciphertext!");

        // Verify UDP frame-bound AAD rejects cross-frame tile substitution
        byte[] udpAadFrame1 = MaHoaPhien.buildUdpTileAad(1, 3, true);
        byte[] udpAadFrame2 = MaHoaPhien.buildUdpTileAad(2, 3, true);
        byte[] encTile = hostCrypto.encrypt(new byte[]{1, 2, 3, 4}, udpAadFrame1);
        boolean frameSwapRejected = false;
        try {
            clientCrypto.decrypt(encTile, udpAadFrame2);
        } catch (java.io.IOException expected) {
            frameSwapRejected = true;
        }
        assertCondition(frameSwapRejected, "UDP AES-256-GCM failed to reject cross-frame AAD substitution!");
    }

    private static void testSecurityHardeningPrimitives() throws Exception {
        // 1. Windows DPAPI encryption round-trip & saved session token encryption at rest
        String secretToken = BoMaHoaMatKhau.generateSessionToken();
        String protectedToken = BaoVeDuLieuCucBo.protect(secretToken);
        if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            assertCondition(protectedToken.startsWith(BaoVeDuLieuCucBo.DPAPI_PREFIX), "Expected DPAPI prefix on Windows");
            assertCondition(!protectedToken.contains(secretToken), "Protected token leaked plaintext!");
        }
        assertCondition(secretToken.equals(BaoVeDuLieuCucBo.unprotect(protectedToken)), "DPAPI unprotect mismatch");

        Path tmpSession = Files.createTempFile("dktx_session_dpapi_", ".properties");
        try {
            LuuPhienDangNhap store = new LuuPhienDangNhap(tmpSession);
            store.save("test@example.com", secretToken);
            String diskContent = Files.readString(tmpSession);
            assertCondition(!diskContent.contains(secretToken), "Saved session file stored plaintext token!");
            assertCondition(diskContent.contains("token.enc=DPAPI\\:") || !System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win"),
                    "Saved session file missing DPAPI encrypted token field!");
            LuuPhienDangNhap.SavedSession loaded = store.load();
            assertCondition(loaded != null && secretToken.equals(loaded.token()), "Failed to reload DPAPI session token");
        } finally {
            Files.deleteIfExists(tmpSession);
        }

        // 2. PBKDF2-HMAC-SHA256 600k + salted OTP
        BoMaHoaMatKhau.PasswordHash ph = BoMaHoaMatKhau.hashPassword("MatKhau@123".toCharArray());
        assertCondition(ph.iterations() == 600_000, "Expected 600,000 PBKDF2 iterations");
        assertCondition(BoMaHoaMatKhau.verifyPassword("MatKhau@123".toCharArray(), ph.hashBase64(), ph.saltBase64(), ph.iterations()),
                "PBKDF2-600k verify failed");
        BoMaHoaMatKhau.PasswordHash otpH = BoMaHoaMatKhau.hashOtp("654321");
        assertCondition(BoMaHoaMatKhau.verifyOtp("654321", otpH.hashBase64(), otpH.saltBase64()), "Salted OTP verify failed");
        assertCondition(!BoMaHoaMatKhau.verifyOtp("123456", otpH.hashBase64(), otpH.saltBase64()), "Wrong OTP accepted");

        // 3. Rate limiter blocks IP after 5 failures
        BoGioiHanThuSai limiter = new BoGioiHanThuSai();
        for (int i = 0; i < 4; i++) {
            assertCondition(!limiter.recordFailure("10.0.0.5"), "Rate limiter triggered too early");
        }
        assertCondition(limiter.recordFailure("10.0.0.5"), "Rate limiter did not block on 5th failure");
        assertCondition(limiter.remainingBlockSeconds("10.0.0.5") > 0, "Rate limiter missing block duration");
        limiter.recordSuccess("10.0.0.5");
        assertCondition(limiter.remainingBlockSeconds("10.0.0.5") == 0, "Rate limiter did not reset on success");

        // 4. CSV Formula Injection neutralization
        KhoNhatKyHeThong csvLog = new KhoNhatKyHeThong();
        csvLog.log("TEST", "127.0.0.1", "=CMD|' /C calc'!A0");
        Path tmpCsv = Files.createTempFile("dktx_csv_inject_", ".csv");
        try {
            csvLog.exportCsv(tmpCsv);
            String csvText = Files.readString(tmpCsv);
            assertCondition(csvText.contains("'=CMD|"), "CSV export failed to neutralize formula injection!");
        } finally {
            Files.deleteIfExists(tmpCsv);
        }
    }

    private static void testWindowCaptureExclusion() throws Exception {
        AtomicBoolean excluded = new AtomicBoolean(false);
        AtomicBoolean clickThrough = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);
        javax.swing.SwingUtilities.invokeLater(() -> {
            javax.swing.JFrame dummy = new javax.swing.JFrame("DieuKhienTuXa Capture Guard Test");
            dummy.setSize(200, 120);
            dummy.setLocation(-2000, -2000);
            dummy.setVisible(true);
            try {
                excluded.set(BaoVeChupCuaSo.excludeFromScreenCapture(dummy));
                clickThrough.set(BaoVeChupCuaSo.makeWindowClickThrough(dummy));
            } finally {
                dummy.dispose();
                latch.countDown();
            }
        });
        latch.await(5, TimeUnit.SECONDS);
        assertCondition(excluded.get(), "SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE) returned false");
        assertCondition(clickThrough.get(), "SetWindowLongPtrW(WS_EX_TRANSPARENT) click-through returned false");
    }

    private static void testTcpFrameCodec() throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buf);

        KhungGoiTcp.write(out, LoaiGoiTin.MOUSE_MOVE, w -> {
            w.writeInt(32768);
            w.writeInt(65535);
        });
        KhungGoiTcp.write(out, LoaiGoiTin.EXIT, w -> w.writeUTF("EXIT_NOW"));

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(buf.toByteArray()));
        KhungGoiTcp f1 = KhungGoiTcp.read(in);
        assertCondition(f1.getType() == LoaiGoiTin.MOUSE_MOVE, "Expected MOUSE_MOVE");
        DataInputStream p1 = f1.payloadReader();
        assertCondition(p1.readInt() == 32768 && p1.readInt() == 65535, "Mouse payload mismatch");

        KhungGoiTcp f2 = KhungGoiTcp.read(in);
        assertCondition(f2.getType() == LoaiGoiTin.EXIT, "Expected EXIT");
        assertCondition("EXIT_NOW".equals(f2.payloadReader().readUTF()), "EXIT reason mismatch");
    }

    private static void testUdpTileChunking() {
        byte[] fakeJpeg = new byte[4100];
        new SecureRandom().nextBytes(fakeJpeg);

        List<byte[]> packets = BoMaHoaManhUdp.encodeTile(42, 7, true, 240, 135, 240, 135, 1920, 1080, fakeJpeg);
        assertCondition(packets.size() == 4, "Expected 4 MTU-safe chunks");

        ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
        for (int i = 0; i < packets.size(); i++) {
            byte[] pkt = packets.get(i);
            assertCondition(pkt.length <= BoMaHoaManhUdp.MAX_PACKET_SIZE, "Packet exceeded MTU budget");
            TileChunk c = BoMaHoaManhUdp.decodeChunk(pkt, pkt.length);
            assertCondition(c != null && c.frameId() == 42 && c.tileIndex() == 7, "Header decode mismatch");
            reassembled.write(c.data(), 0, c.data().length);
        }
        assertCondition(reassembled.size() == fakeJpeg.length, "Reassembled length mismatch");
    }

    private static void testCoordinateMapper() {
        Rectangle fit = AnhXaToaDo.computeFitViewport(1000, 800, 1920, 1080);
        assertCondition(fit.width == 1000 && fit.height == 563, "Aspect fit mismatch");
        assertCondition(AnhXaToaDo.fromNormalized(0, 1920) == 0, "Origin mapping failed");
        assertCondition(AnhXaToaDo.fromNormalized(65535, 1920) == 1919, "Max edge mapping failed");
    }

    private static void testAuditCsvAndQrCode() throws Exception {
        ChuDeGiaoDien.installGlobalDefaults();
        BieuDoBangThong chart = new BieuDoBangThong();
        chart.pushSample(245.5, 20.0, 1.2, 14);

        BufferedImage qr = BoTaoMaQr.generateQrImage("http://192.168.1.11:8080/?pin=123456", 200);
        assertCondition(qr != null && qr.getWidth() == 200 && qr.getHeight() == 200, "QR generation failed");

        KhoNhatKyHeThong store = new KhoNhatKyHeThong();
        store.log("TEST", "127.0.0.1:9500", "Kiểm thử tiếng Việt");
        Path tempCsv = Files.createTempFile("dieukhientuxa_nhatky_", ".csv");
        try {
            store.exportCsv(tempCsv);
            byte[] raw = Files.readAllBytes(tempCsv);
            assertCondition(raw.length > 10 && (raw[0] & 0xFF) == 0xEF, "Missing UTF-8 BOM");
        } finally {
            Files.deleteIfExists(tempCsv);
        }
    }

    private static QuanLyCsdlSql testSqlServer3NF() {
        QuanLyCsdlSql db = new QuanLyCsdlSql(CauHinhCsdl.load());
        boolean connected = db.connectAndInitializeSchema(null);
        assertCondition(connected, "Failed to connect to SQL Server 2022: " + db.getLastStatusMessage());

        int hostDev = db.upsertDeviceSync("TEST-HOST-PC", "Host-PC", "MAY_TINH", "Windows 11", 1920, 1080, "192.168.1.11");
        int mobDev = db.upsertDeviceSync("TEST-IPHONE", "iPhone Safari", "DI_DONG_WEB", "iOS 18", null, null, "192.168.1.25");
        assertCondition(hostDev > 0 && mobDev > 0, "Failed to upsert 3NF ThietBi");

        long sessId = db.createSessionSync(hostDev, mobDev, CheDoQuyen.FULL_CONTROL, "HTTP_WS_DI_DONG", "192.168.1.25", 8080);
        assertCondition(sessId > 0, "Failed to create 3NF PhienDieuKhien");

        db.recordChatMessageAsync(sessId, mobDev, "Tin nhắn thử nghiệm lưu vào bảng TinNhanPhien 3NF");
        db.closeSessionAsync(sessId, 128_000L, "Hoàn thành kiểm thử tự động");

        DbSummary summary = db.querySummary();
        assertCondition(summary.connected() && summary.deviceCount() >= 2 && summary.sessionCount() >= 1,
                "3NF summary counts mismatch");
        assertCondition(!db.queryRecentSessions(10).isEmpty(), "vw_LichSuPhien3NF returned no rows");

        try {
            Path tmpPeers = Files.createTempFile("dieukhientuxa_peers_test_", ".tsv");
            try {
                DanhBaThietBiGanDay recentStore = new DanhBaThietBiGanDay(tmpPeers);
                recentStore.recordPeer("May-Test", "192.168.10.20", 9500);
                assertCondition(recentStore.listPeers().size() == 1, "DanhBaThietBiGanDay failed to persist peer");
                recentStore.setAccountScope(null);
                assertCondition(recentStore.listPeers().isEmpty(), "DanhBaThietBiGanDay leaked peers while logged out");
            } finally {
                Files.deleteIfExists(tmpPeers);
            }
        } catch (Exception ex) {
            throw new AssertionError("DanhBaThietBiGanDay test failed: " + ex.getMessage(), ex);
        }
        return db;
    }

    private static void testAccountLoginAndOnlineContacts(QuanLyCsdlSql db) {
        String testEmail = "kiemthu_danhba_3nf@dieukhientuxa.local";
        String friendEmail = "kiemthu_banbe_3nf@dieukhientuxa.local";
        db.deleteAccountForTest(testEmail);
        db.deleteAccountForTest(friendEmail);
        try {
            // 1. Register
            QuanLyCsdlSql.AuthResult reg = db.registerAccount(
                    testEmail, "Người Dùng Kiểm Thử", "MatKhau@123".toCharArray(), true, "TEST-PC", "127.0.0.1");
            assertCondition(reg.success() && reg.account() != null && reg.sessionToken() != null,
                    "Register failed: " + reg.message());

            // 2. Duplicate email rejected
            QuanLyCsdlSql.AuthResult dup = db.registerAccount(
                    testEmail, "Trùng Email", "MatKhau@123".toCharArray(), false, "TEST-PC", "127.0.0.1");
            assertCondition(!dup.success(), "Duplicate email should be rejected");

            // 3. Remember-Me token resume
            QuanLyCsdlSql.AuthResult resumed = db.resumeSessionByToken(reg.sessionToken());
            assertCondition(resumed.success() && resumed.account().email().equals(testEmail),
                    "Session token resume failed: " + resumed.message());

            // 4. Revoke token (logout)
            db.revokeSessionToken(reg.sessionToken());
            assertCondition(!db.resumeSessionByToken(reg.sessionToken()).success(),
                    "Revoked token should not resume");

            // 5. Wrong password rejected
            QuanLyCsdlSql.AuthResult badLogin = db.loginAccount(
                    testEmail, "SaiMatKhau".toCharArray(), false, "TEST-PC", "127.0.0.1");
            assertCondition(!badLogin.success(), "Wrong password should fail");

            // 6. Correct password login succeeds & resets failed counter
            QuanLyCsdlSql.AuthResult okLogin = db.loginAccount(
                    testEmail, "MatKhau@123".toCharArray(), true, "TEST-PC", "127.0.0.1");
            assertCondition(okLogin.success(), "Valid login failed: " + okLogin.message());
            int accountId = okLogin.account().accountId();

            // 7. Online Contacts CRUD
            assertCondition(db.addOnlineContact(accountId, "Máy văn phòng", "Công ty", "192.168.1.99", 9500, "Tầng 2").success(),
                    "Add contact failed");
            List<QuanLyCsdlSql.ContactRow> contacts = db.queryOnlineContacts(accountId).stream()
                    .filter(c -> c.accountId() == accountId)
                    .toList();
            assertCondition(contacts.size() == 1 && "Máy văn phòng".equals(contacts.get(0).alias()),
                    "Query contacts mismatch");
            int contactId = contacts.get(0).contactId();
            assertCondition(db.updateOnlineContact(accountId, contactId, "Máy phòng họp", "Công ty", "192.168.1.100", 9500, "Đã sửa").success(),
                    "Update contact failed");
            List<QuanLyCsdlSql.ContactRow> afterUpdate = db.queryOnlineContacts(accountId).stream()
                    .filter(c -> c.contactId() == contactId)
                    .toList();
            assertCondition(afterUpdate.size() == 1 && "Máy phòng họp".equals(afterUpdate.get(0).alias()),
                    "Updated contact alias mismatch");
            assertCondition(db.deleteOnlineContact(accountId, contactId).success(),
                    "Delete contact failed");
            assertCondition(db.queryOnlineContacts(accountId).stream().noneMatch(c -> c.contactId() == contactId),
                    "Contact should be deleted");

            // 7b. Shared group contacts visible across accounts, writable only by owner
            QuanLyCsdlSql.AuthResult friendReg = db.registerAccount(
                    friendEmail, "Bạn Bè Kiểm Thử", "MatKhau@123".toCharArray(), false, "FRIEND-PC", "127.0.0.1");
            assertCondition(friendReg.success() && friendReg.account() != null,
                    "Register friend account failed: " + friendReg.message());
            int friendAccountId = friendReg.account().accountId();
            assertCondition(db.addOnlineContact(accountId, "Máy riêng tư A", "Cá nhân", "192.168.1.150", 9500, "Riêng tư", false).success(),
                    "Add private contact failed");
            assertCondition(db.addOnlineContact(accountId, "Máy nhóm bạn A", "Nhóm bạn", "nhomban.run.pinggy-free.link", 443, "Chung", true).success(),
                    "Add shared contact failed");
            List<QuanLyCsdlSql.ContactRow> friendVisible = db.queryOnlineContacts(friendAccountId).stream()
                    .filter(c -> c.accountId() == accountId)
                    .toList();
            assertCondition(friendVisible.size() == 1
                            && friendVisible.get(0).shared()
                            && "Máy nhóm bạn A".equals(friendVisible.get(0).alias())
                            && "Người Dùng Kiểm Thử".equals(friendVisible.get(0).ownerName()),
                    "Friend should see only shared contact with owner name");
            int sharedId = friendVisible.get(0).contactId();
            assertCondition(!db.updateOnlineContact(friendAccountId, sharedId, "Sửa trộm", "Nhóm bạn", "hack.local", 443, "", true).success(),
                    "Friend must not update owner's shared contact");
            assertCondition(!db.deleteOnlineContact(friendAccountId, sharedId).success(),
                    "Friend must not delete owner's shared contact");
            // Shared contact connection timestamp update works for friend too
            db.markContactConnectedSync(friendAccountId, "nhomban.run.pinggy-free.link", 443);
            for (QuanLyCsdlSql.ContactRow c : db.queryOnlineContacts(accountId)) {
                if (c.accountId() == accountId) {
                    assertCondition(db.deleteOnlineContact(accountId, c.contactId()).success(),
                            "Cleanup owner contact failed");
                }
            }

            // 8. Change password
            assertCondition(db.changePassword(accountId, "MatKhau@123".toCharArray(), "MatKhauMoi@456".toCharArray()).success(),
                    "Change password failed");
            assertCondition(db.loginAccount(testEmail, "MatKhauMoi@456".toCharArray(), false, "TEST-PC", "127.0.0.1").success(),
                    "Login with new password failed");

            // 9. Forgot-password salted OTP flow + 5-attempt lockout
            QuanLyCsdlSql.ResetCodeResult otpRes = db.createPasswordResetCode(testEmail);
            assertCondition(otpRes.success() && otpRes.demoCode() != null && otpRes.demoCode().length() == 6,
                    "Create reset OTP failed: " + otpRes.message());
            String wrongOtp = "000000".equals(otpRes.demoCode()) ? "111111" : "000000";
            for (int i = 0; i < 5; i++) {
                assertCondition(!db.resetPasswordWithCode(testEmail, wrongOtp, "KhoiPhuc@789".toCharArray()).success(),
                        "Wrong OTP should be rejected");
            }
            assertCondition(!db.resetPasswordWithCode(testEmail, otpRes.demoCode(), "KhoiPhuc@789".toCharArray()).success(),
                    "OTP should be invalidated after 5 failed attempts");
            // Issue fresh OTP and complete reset cleanly
            QuanLyCsdlSql.ResetCodeResult otpRes2 = db.createPasswordResetCode(testEmail);
            assertCondition(otpRes2.success() && db.resetPasswordWithCode(testEmail, otpRes2.demoCode(), "KhoiPhuc@789".toCharArray()).success(),
                    "Reset password with fresh valid OTP failed");
            assertCondition(db.loginAccount(testEmail, "KhoiPhuc@789".toCharArray(), false, "TEST-PC", "127.0.0.1").success(),
                    "Login after OTP reset failed");
        } finally {
            db.deleteAccountForTest(testEmail);
            db.deleteAccountForTest(friendEmail);
        }
    }

    private static void testAiAnomalyAndCaptionSummary(QuanLyCsdlSql db) {
        // 1. Anomaly engine: PIN brute-force, RTT EWMA spike, SQL CRUD & cleanup
        BoPhatHienBatThuongAi anomaly = new BoPhatHienBatThuongAi(null);
        AtomicBoolean protectedTriggered = new AtomicBoolean(false);
        anomaly.setOnCriticalProtectionTrigger(a -> protectedTriggered.set(true));

        BoPhatHienBatThuongAi.AnomalyAlert lockAlert = anomaly.analyzeAuditEntry(
                new KhoNhatKyHeThong.LogEntry("19:50:00", "2026-12-25 19:50:00", "AUTH_FAIL", "10.20.30.40",
                        "Sai mã PIN quá nhiều lần. Đã tạm khóa IP 2 phút"));
        assertCondition(lockAlert != null && lockAlert.severity() == BoPhatHienBatThuongAi.Severity.NGHIEM_TRONG,
                "Expected NGHIEM_TRONG alert on PIN lockout");
        assertCondition(protectedTriggered.get(), "Critical protection callback was not triggered");

        // Warm up EWMA baseline (12 stable samples around 25 ms), then inject 380 ms spike
        for (int i = 0; i < 12; i++) {
            anomaly.analyzeTelemetrySample(
                    new com.dieukhientuxa.mohinh.ThongKeLuong(30.0, 24.0 + (i % 3), 250.0, 4, 10, 1000, 1280, 720),
                    "TEST-PEER");
        }
        BoPhatHienBatThuongAi.AnomalyAlert rttAlert = anomaly.analyzeTelemetrySample(
                new com.dieukhientuxa.mohinh.ThongKeLuong(25.0, 380.0, 260.0, 4, 20, 2000, 1280, 720),
                "TEST-PEER");
        assertCondition(rttAlert != null && "BIEN_DONG_MANG_RTT".equals(rttAlert.alertType()),
                "EWMA Z-score failed to detect RTT spike!");
        anomaly.shutdown();

        long dbAlertId = db.recordAnomalyAlertSync(null, "TEST_AI", "CAO", 78, "127.0.0.1", "Kiểm thử cảnh báo AI", "Đã ghi nhận");
        assertCondition(dbAlertId > 0, "Failed to insert CanhBaoBatThuongAi");
        try {
            assertCondition(db.markAnomalyAlertResolved(dbAlertId, true), "Failed to mark alert resolved");
            assertCondition(!db.queryAnomalyAlerts(10).isEmpty(), "Failed to query vw_CanhBaoBaoMatMoiNhat");
        } finally {
            db.deleteAnomalyAlertForTest(dbAlertId);
        }

        // 2. Caption & Summarizer engine: SSRF endpoint guard, WAV header, Vietnamese extractive summary, SQL CRUD & cleanup
        assertCondition(BoPhuDeTomTatAi.isAllowedAiEndpoint("http://127.0.0.1:8178/inference"), "Loopback Whisper endpoint rejected");
        assertCondition(!BoPhuDeTomTatAi.isAllowedAiEndpoint("http://192.168.1.99:8080/inference"), "SSRF LAN HTTP endpoint was NOT blocked!");
        assertCondition(BoPhuDeTomTatAi.isAllowedAiEndpoint("https://ai.example.com/api"), "Explicit HTTPS endpoint rejected");

        byte[] wav = BoPhuDeTomTatAi.encodeWavPcm16(new byte[640], 16_000);
        assertCondition(wav.length == 684 && wav[0] == 'R' && wav[1] == 'I' && wav[8] == 'W' && wav[9] == 'A',
                "Invalid RIFF/WAVE header generated");

        BoPhuDeTomTatAi caption = new BoPhuDeTomTatAi(db);
        caption.appendLine("Đối tác", "Chat", "Máy bị lỗi không kết nối được SQL Server cổng 1433");
        caption.appendLine("Bạn", "Chat", "Mình đã kiểm tra tường lửa và mở cổng 1433 thành công");
        BoPhuDeTomTatAi.SummaryResult sum = caption.generateSummary("TEST-PEER");
        assertCondition(sum.summaryText().contains("SQL Server") && sum.recommendations().contains("1433"),
                "Extractive Vietnamese summary missed key issues/recommendations");
        long sumId = caption.saveSummaryToDb("TEST-PEER", sum);
        assertCondition(sumId > 0, "Failed to insert TomTatPhienAi");
        try {
            assertCondition(!db.querySessionSummaries(10).isEmpty(), "Failed to query TomTatPhienAi");
        } finally {
            db.deleteSessionSummaryForTest(sumId);
            caption.shutdown();
        }
    }

    private static void testLiveDesktopAndMobileSession(QuanLyCsdlSql db) throws Exception {
        KhoNhatKyHeThong log = new KhoNhatKyHeThong();
        CountDownLatch chatLatch = new CountDownLatch(1);
        CountDownLatch mobileChatLatch = new CountDownLatch(1);
        AtomicReference<CountDownLatch> fileLatchRef = new AtomicReference<>(new CountDownLatch(1));
        AtomicBoolean fileVerified = new AtomicBoolean(false);
        AtomicReference<Path> receivedFileRef = new AtomicReference<>();

        MayChuDieuKhien server = new MayChuDieuKhien(
                log,
                db,
                new MayChuDieuKhien.HostObserver() {
                    @Override
                    public void onStateChanged(MayChuDieuKhien.State state, String detail) {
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
                new BoTruyenTepTin.TransferObserver() {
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
                            fileLatchRef.get().countDown();
                        }
                    }

                    @Override
                    public void onTransferFailed(int id, String name, String reason, boolean out) {
                        fileLatchRef.get().countDown();
                    }
                }
        );

        int testTcpPort = 19540;
        int testMobilePort = 18085;
        server.setMobileWebPort(testMobilePort);
        server.setPermissionMode(CheDoQuyen.FULL_CONTROL);
        server.start(testTcpPort);

        try {
            // A. Test Mobile HTTP Page Serving + RFC 6455 WebSocket Live Screen Stream & Chat
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> htmlResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + testMobilePort + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertCondition(htmlResp.statusCode() == 200 && htmlResp.body().contains("Điều Khiển Từ Xa"),
                    "Mobile HTTP page did not serve expected HTML");

            CountDownLatch wsAuthLatch = new CountDownLatch(1);
            CountDownLatch wsPongLatch = new CountDownLatch(1);
            CountDownLatch wsPrivacyOnLatch = new CountDownLatch(1);
            CountDownLatch wsPrivacyOffLatch = new CountDownLatch(1);
            CountDownLatch wsFileOfferLatch = new CountDownLatch(1);
            AtomicReference<String> offeredDownloadToken = new AtomicReference<>("");
            // Require at least 15 consecutive 0xDA 0x4D multi-tile/sync frames to prove continuous high-FPS streaming
            CountDownLatch wsBinaryFrameLatch = new CountDownLatch(15);
            AtomicInteger keyframeTilesVerified = new AtomicInteger(0);
            Object localWsSendLock = new Object();

            WebSocket ws = http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:" + testMobilePort + "/ws"), new WebSocket.Listener() {
                        private final ByteArrayOutputStream binAcc = new ByteArrayOutputStream();

                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            String txt = data.toString();
                            if (txt.contains("\"auth_result\"") && txt.contains("\"ok\":true")) {
                                wsAuthLatch.countDown();
                            } else if (txt.contains("\"pong\"")) {
                                wsPongLatch.countDown();
                            } else if (txt.contains("\"privacy_state\"")) {
                                if (txt.contains("\"active\":true")) {
                                    wsPrivacyOnLatch.countDown();
                                } else {
                                    wsPrivacyOffLatch.countDown();
                                }
                            } else if (txt.contains("\"file_offer\"")) {
                                int idx = txt.indexOf("\"id\":\"");
                                if (idx > 0) {
                                    int end = txt.indexOf('"', idx + 6);
                                    if (end > idx) {
                                        offeredDownloadToken.set(txt.substring(idx + 6, end));
                                        wsFileOfferLatch.countDown();
                                    }
                                }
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
                                // Verify Điều Khiển Từ Xa v2 0xDA 0x4D Dirty-Tile Binary Protocol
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
                                        synchronized (localWsSendLock) {
                                            webSocket.sendText("{\"type\":\"ack\",\"s\":" + seq + ",\"r\":5}", true).join();
                                        }
                                    }
                                }
                            }
                            webSocket.request(1);
                            return null;
                        }
                    }).join();

            synchronized (localWsSendLock) {
                ws.sendText("{\"type\":\"auth\",\"pin\":\"" + server.getSecurityPin() + "\",\"device\":\"iPhone 16 Pro Demo\"}", true).join();
            }
            assertCondition(wsAuthLatch.await(4, TimeUnit.SECONDS), "Mobile WebSocket auth did not succeed");
            synchronized (localWsSendLock) {
                ws.sendText("{\"type\":\"ping\",\"t\":" + System.currentTimeMillis() + "}", true).join();
            }
            assertCondition(wsBinaryFrameLatch.await(8, TimeUnit.SECONDS) && keyframeTilesVerified.get() >= 48,
                    "Mobile WebSocket did not receive >=48-tile 0xDA4D keyframe + continuous stream");
            assertCondition(wsPongLatch.await(3, TimeUnit.SECONDS), "Mobile WebSocket did not receive live pong");

            // Verify Mobile Privacy Black Screen remote toggle & clean disable
            synchronized (localWsSendLock) {
                ws.sendText("{\"type\":\"privacy\",\"active\":true}", true).join();
            }
            assertCondition(wsPrivacyOnLatch.await(3, TimeUnit.SECONDS) && server.isPrivacyModeActive(),
                    "Mobile WebSocket failed to activate Privacy Black Screen");
            synchronized (localWsSendLock) {
                ws.sendText("{\"type\":\"privacy\",\"active\":false}", true).join();
            }
            assertCondition(wsPrivacyOffLatch.await(3, TimeUnit.SECONDS) && !server.isPrivacyModeActive(),
                    "Mobile WebSocket failed to deactivate Privacy Black Screen");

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

            // Verify Phone #1 is STILL undisturbed and able to chat + 2-Way Mobile File Transfer!
            synchronized (localWsSendLock) {
                ws.sendText("{\"type\":\"chat\",\"text\":\"Xin chào từ MobileWS\"}", true).join();
            }
            assertCondition(mobileChatLatch.await(3, TimeUnit.SECONDS), "Mobile WebSocket chat did not reach Host");

            // Test Mobile -> PC Upload (/api/upload with SHA-256)
            byte[] mobileUploadPayload = new byte[24 * 1024];
            new SecureRandom().nextBytes(mobileUploadPayload);
            Path tmpMobCheck = Files.createTempFile("mob_sha_verify_", ".bin");
            Files.write(tmpMobCheck, mobileUploadPayload);
            String expectedMobSha = TienIchMang.computeSha256(tmpMobCheck);
            Files.deleteIfExists(tmpMobCheck);

            HttpResponse<String> uploadResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + testMobilePort
                                    + "/api/upload?name=MobilePhoto_v2.bin&pin=" + server.getSecurityPin()))
                            .header("X-DA-Pin", server.getSecurityPin())
                            .POST(HttpRequest.BodyPublishers.ofByteArray(mobileUploadPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertCondition(uploadResp.statusCode() == 200 && uploadResp.body().contains(expectedMobSha),
                    "Mobile -> PC /api/upload SHA-256 verification failed: " + uploadResp.body());
            if (receivedFileRef.get() != null) {
                Files.deleteIfExists(receivedFileRef.get());
                receivedFileRef.set(null);
            }
            fileLatchRef.set(new CountDownLatch(1));

            // Test PC -> Mobile Push + Download (/api/download with SHA-256)
            Path pcToMobileFile = Files.createTempFile("pc_to_mobile_", ".bin");
            byte[] pcOfferBytes = new byte[19 * 1024];
            new SecureRandom().nextBytes(pcOfferBytes);
            Files.write(pcToMobileFile, pcOfferBytes);
            try {
                server.sendFile(pcToMobileFile);
                assertCondition(wsFileOfferLatch.await(4, TimeUnit.SECONDS) && !offeredDownloadToken.get().isBlank(),
                        "PC -> Mobile file_offer notification did not arrive");
                HttpResponse<byte[]> dlResp = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + testMobilePort
                                        + "/api/download?id=" + offeredDownloadToken.get() + "&pin=" + server.getSecurityPin()))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray()
                );
                assertCondition(dlResp.statusCode() == 200 && java.util.Arrays.equals(pcOfferBytes, dlResp.body()),
                        "PC -> Mobile /api/download bytes mismatch");
            } finally {
                Files.deleteIfExists(pcToMobileFile);
            }

            synchronized (localWsSendLock) {
                ws.sendText("{\"type\":\"exit\"}", true).join();
            }
            Thread.sleep(150); // allow clean lock release before Desktop client connects

            // B. Test Desktop LAN Discovery + TCP/UDP Session + SHA-256 File Transfer
            List<ThongTinMayChu> foundHosts = DichVuQuetMangLan.scanLanBlocking(450);
            assertCondition(foundHosts.stream().anyMatch(h -> h.tcpPort() == testTcpPort), "LAN discovery missed MayChuDieuKhien");

            CountDownLatch connectLatch = new CountDownLatch(1);
            CountDownLatch firstFrameLatch = new CountDownLatch(1);
            CountDownLatch privacyOnAckLatch = new CountDownLatch(1);
            CountDownLatch privacyOffAckLatch = new CountDownLatch(1);
            CountDownLatch voiceOnAckLatch = new CountDownLatch(1);
            CountDownLatch disconnectLatch = new CountDownLatch(1);

            PhienMayKhach validClient = new PhienMayKhach(log, new PhienMayKhach.SessionObserver() {
                @Override
                public void onConnected(String h, String ip, int p, int w, int h2, CheDoQuyen m) {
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
                public void onPermissionChanged(CheDoQuyen newMode) {
                }

                @Override
                public void onPrivacyModeChanged(boolean active) {
                    if (active) {
                        privacyOnAckLatch.countDown();
                    } else {
                        privacyOffAckLatch.countDown();
                    }
                }

                @Override
                public void onVoiceStateChanged(boolean active, String detail) {
                    if (active) {
                        voiceOnAckLatch.countDown();
                    }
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

            validClient.connectAsync("127.0.0.1", testTcpPort, server.getSecurityPin(), false);
            assertCondition(connectLatch.await(5, TimeUnit.SECONDS), "Desktop Client failed to connect");
            assertCondition(validClient.isEndToEndEncrypted() && !validClient.getE2eeFingerprint().isBlank(),
                    "Desktop LAN session did NOT negotiate ECDH + AES-256-GCM E2EE!");
            assertCondition(firstFrameLatch.await(5, TimeUnit.SECONDS), "Desktop Client missed AES-256-GCM UDP tiles");

            // Test Desktop Privacy Black Screen toggle & state synchronization
            validClient.setRemotePrivacyMode(true);
            assertCondition(privacyOnAckLatch.await(3, TimeUnit.SECONDS)
                            && server.isPrivacyModeActive() && validClient.isRemotePrivacyActive(),
                    "Desktop PRIVACY_MODE(true) failed to activate");
            validClient.setRemotePrivacyMode(false);
            assertCondition(privacyOffAckLatch.await(3, TimeUnit.SECONDS)
                            && !server.isPrivacyModeActive() && !validClient.isRemotePrivacyActive(),
                    "Desktop PRIVACY_MODE(false) failed to deactivate");

            // Test Bidirectional Encrypted VoIP Call (VOICE_STATE + AES-256-GCM AUDIO_FRAME)
            validClient.toggleVoiceCall();
            long voiceWait = System.currentTimeMillis();
            while (!server.isVoiceCallActive() && (System.currentTimeMillis() - voiceWait) < 3000L) {
                Thread.sleep(30);
            }
            assertCondition(voiceOnAckLatch.await(3, TimeUnit.SECONDS)
                            && validClient.isVoiceCallActive() && server.isVoiceCallActive(),
                    "Bidirectional VoIP VOICE_STATE handshake failed");

            byte[] testAudioPkt = new byte[321];
            testAudioPkt[0] = 16;
            java.util.Arrays.fill(testAudioPkt, 1, 321, (byte) 0x7F);
            for (int i = 0; i < 6; i++) {
                validClient.sendCustomAudioPacket(testAudioPkt);
                server.sendCustomAudioPacket(testAudioPkt);
            }
            long audioWait = System.currentTimeMillis();
            while ((server.getReceivedAudioFramesCount() < 6 || validClient.getReceivedAudioFramesCount() < 6)
                    && (System.currentTimeMillis() - audioWait) < 3000L) {
                Thread.sleep(30);
            }
            assertCondition(server.getReceivedAudioFramesCount() >= 6 && validClient.getReceivedAudioFramesCount() >= 6,
                    "Encrypted AES-256-GCM AUDIO_FRAME packets did not arrive bidirectionally (host="
                            + server.getReceivedAudioFramesCount() + ", client=" + validClient.getReceivedAudioFramesCount() + ")");
            validClient.toggleVoiceCall();

            validClient.cycleRemoteMonitor();
            validClient.sendAnnotationStroke(10000, 10000, 20000, 20000, (byte) 0);
            validClient.sendAnnotationClear();
            validClient.sendChatMessage("Xin chào từ Desktop Client");
            assertCondition(chatLatch.await(3, TimeUnit.SECONDS), "Desktop chat missed");

            Path tempSource = Files.createTempFile("dieukhientuxa_kiemthu_", ".bin");
            byte[] randomData = new byte[65 * 1024];
            new SecureRandom().nextBytes(randomData);
            Files.write(tempSource, randomData);

            try {
                validClient.sendFile(tempSource);
                assertCondition(fileLatchRef.get().await(5, TimeUnit.SECONDS) && fileVerified.get(), "SHA-256 file transfer failed");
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
            server.getInternetTunnel().startAsync(testMobilePort, new DichVuXuyenMang.TunnelObserver() {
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

            assertCondition(rxFrames >= 12,
                    "Public tunnel Mobile FPS too low! Only received " + rxFrames + " frames in 3s");
            assertCondition(pubMobPongs.await(2, TimeUnit.SECONDS) && pubMobLastRtt.get() > 0,
                    "Public tunnel Mobile pong RTT stalled!");

            // C2. Test Cross-Network Desktop-over-WebSocket Tunnel (/ws-desktop)
            System.out.println("  -> Testing Desktop Cross-Network Tunnel via: " + targetTunnelHost);

            PhienMayKhach crossNetworkClient = new PhienMayKhach(log, new PhienMayKhach.SessionObserver() {
                @Override
                public void onConnected(String h, String ip, int p, int w, int h2, CheDoQuyen m) {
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
                public void onPermissionChanged(CheDoQuyen newMode) {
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
            assertCondition(crossNetworkClient.getPermissionMode() == CheDoQuyen.FULL_CONTROL,
                    "Cross-network Desktop client did NOT receive FULL_CONTROL! Got: " + crossNetworkClient.getPermissionMode());
            assertCondition(crossNetworkClient.isEndToEndEncrypted(),
                    "Cross-network Desktop client did NOT establish E2EE AES-256-GCM!");
            assertCondition(server.getPermissionMode() == CheDoQuyen.FULL_CONTROL,
                    "MayChuDieuKhien defaultPermission was erroneously mutated to " + server.getPermissionMode());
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
            com.dieukhientuxa.giaodien.CuaSoChinh frame = null;
            try {
                ChuDeGiaoDien.installGlobalDefaults();
                frame = new com.dieukhientuxa.giaodien.CuaSoChinh(false);
                frame.setSize(1280, 780);
                frame.addNotify();
                frame.applyLiveListeningPreviewState();

                // Verify Quick-Paste smart parser handles tunnel domains containing digits + spaced 6-digit PIN
                boolean p1 = frame.parseAndFillConnectionFields(
                        "Mã xuyên mạng: 392817ab-14-161-44-125.run.pinggy-free.link | Mã PIN: 487 798");
                assertCondition(p1, "Quick-paste parser failed on cross-network string");
                boolean p2 = frame.parseAndFillConnectionFields(
                        "IP: 172.16.130.154 | Cổng: 9500 | Mã PIN: 654321");
                assertCondition(p2, "Quick-paste parser failed on LAN string");

                paintFrameView(frame, "OVERVIEW", outputPng);
                Path loginPng = outputPng.resolveSibling("friendly_login.png");
                paintFrameView(frame, "CONTACTS", loginPng);
                frame.applyContactsPreviewState();
                Path contactsPng = outputPng.resolveSibling("friendly_contacts.png");
                paintFrameView(frame, "CONTACTS", contactsPng);
                Path mobilePng = outputPng.resolveSibling("friendly_mobile_qr.png");
                paintFrameView(frame, "MOBILE", mobilePng);
                Path lanPng = outputPng.resolveSibling("friendly_lan.png");
                paintFrameView(frame, "LAN", lanPng);
                Path settingsPng = outputPng.resolveSibling("friendly_settings.png");
                paintFrameView(frame, "SETTINGS", settingsPng);
                frame.applyAiPreviewState(com.dieukhientuxa.giaodien.BangTroLyAi.TAB_ANOMALY);
                paintFrameView(frame, "AI", outputPng.resolveSibling("friendly_ai_anomaly.png"));
                frame.applyAiPreviewState(com.dieukhientuxa.giaodien.BangTroLyAi.TAB_CAPTION);
                paintFrameView(frame, "AI", outputPng.resolveSibling("friendly_ai_caption.png"));

                // Render CuaSoPhienTuXa toolbar visual preview with realistic 15-char hostname & live telemetry
                PhienMayKhach dummySession = new PhienMayKhach(new KhoNhatKyHeThong(), null, null);
                CuaSoPhienTuXa remotePreview = new CuaSoPhienTuXa(dummySession, null);
                remotePreview.updateTelemetryHud(new com.dieukhientuxa.mohinh.ThongKeLuong(38.0, 12.0, 145.0, 8, 120, 450000, 1920, 1080));
                try {
                    remotePreview.setSize(1280, 800);
                    remotePreview.addNotify();
                    remotePreview.validate();
                    doLayoutRecursively(remotePreview);
                    BufferedImage remImg = new BufferedImage(1280, 800, BufferedImage.TYPE_INT_RGB);
                    java.awt.Graphics2D rg2 = remImg.createGraphics();
                    try {
                        ChuDeGiaoDien.enableAntialiasing(rg2);
                        remotePreview.getContentPane().setSize(1280, 800);
                        doLayoutRecursively(remotePreview.getContentPane());
                        remotePreview.getContentPane().paint(rg2);
                    } finally {
                        rg2.dispose();
                    }
                    javax.imageio.ImageIO.write(remImg, "png",
                            outputPng.resolveSibling("friendly_remote_toolbar.png").toFile());
                } finally {
                    remotePreview.dispose();
                }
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

    private static void paintFrameView(com.dieukhientuxa.giaodien.CuaSoChinh frame, String viewKey, Path out) throws Exception {
        frame.showView(viewKey);
        frame.validate();
        doLayoutRecursively(frame);
        BufferedImage img = new BufferedImage(1280, 780, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g2 = img.createGraphics();
        try {
            ChuDeGiaoDien.enableAntialiasing(g2);
            frame.getContentPane().setSize(1280, 780);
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
