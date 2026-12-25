package com.dieukhientuxa.baomat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Bộ máy mã hóa đầu-cuối (E2EE) chuẩn hóa cho DieuKhienTuXa:
 * - Trao đổi khóa tạm thời ECDH secp256r1 (NIST P-256) đảm bảo Forward Secrecy cho từng phiên.
 * - Dẫn xuất khóa phiên 256-bit theo chuẩn HKDF-SHA256 (RFC 5869), ràng buộc PIN + cặp khóa công khai hai chiều.
 * - Mã hóa & xác thực toàn vẹn AES-256-GCM (IV 12 byte không trùng lặp, Auth Tag 128-bit) cho cả TCP & UDP.
 * - Xóa sạch vật liệu khóa nhạy cảm khỏi bộ nhớ ngay sau khi khởi tạo.
 */
public final class MaHoaPhien {

    public static final int GCM_IV_LENGTH = 12;
    public static final int GCM_TAG_BITS = 128;
    public static final int GCM_OVERHEAD = GCM_IV_LENGTH + (GCM_TAG_BITS / 8); // 28 bytes

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final byte[] HKDF_INFO_PREFIX = "DieuKhienTuXa-v2-HKDF-AES256GCM".getBytes(StandardCharsets.UTF_8);
    private static final ThreadLocal<Cipher> AES_GCM_CIPHER = ThreadLocal.withInitial(() -> {
        try {
            return Cipher.getInstance("AES/GCM/NoPadding");
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Không thể khởi tạo AES/GCM/NoPadding: " + ex.getMessage(), ex);
        }
    });

    private final SecretKey aesKey;
    private final int nonceSaltPrefix;
    private final AtomicLong txPacketCounter = new AtomicLong(1L);
    private final String fingerprintShort;

    private MaHoaPhien(SecretKey aesKey, int nonceSaltPrefix, String fingerprintShort) {
        this.aesKey = aesKey;
        this.nonceSaltPrefix = nonceSaltPrefix;
        this.fingerprintShort = fingerprintShort;
    }

    public static KeyPair generateEphemeralEcKeyPair() throws GeneralSecurityException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), SECURE_RANDOM);
        return kpg.generateKeyPair();
    }

    public static MaHoaPhien deriveFromEcdh(
            KeyPair localKeyPair,
            byte[] peerPublicKeyX509,
            String pin,
            boolean isHostSide) throws GeneralSecurityException {
        if (localKeyPair == null || peerPublicKeyX509 == null || peerPublicKeyX509.length == 0) {
            throw new GeneralSecurityException("Thiếu khóa công khai ECDH để thiết lập E2EE.");
        }
        KeyFactory kf = KeyFactory.getInstance("EC");
        PublicKey peerPub = kf.generatePublic(new X509EncodedKeySpec(peerPublicKeyX509));

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(localKeyPair.getPrivate());
        ka.doPhase(peerPub, true);
        byte[] sharedSecret = ka.generateSecret();

        byte[] localPubBytes = localKeyPair.getPublic().getEncoded();
        byte[] hostPub = isHostSide ? localPubBytes : peerPublicKeyX509;
        byte[] clientPub = isHostSide ? peerPublicKeyX509 : localPubBytes;

        byte[] salt = null;
        byte[] prk = null;
        byte[] keyMaterial = null;
        try {
            MessageDigest saltMd = MessageDigest.getInstance("SHA-256");
            saltMd.update("DKTX-PIN-SALT|".getBytes(StandardCharsets.UTF_8));
            saltMd.update((pin == null ? "" : pin.replaceAll("\\s+", "")).getBytes(StandardCharsets.UTF_8));
            salt = saltMd.digest();

            // HKDF-Extract(salt, IKM = ECDH shared secret)
            prk = hmacSha256(salt, sharedSecret);

            // info = domain || len(hostPub) || hostPub || len(clientPub) || clientPub
            ByteBuffer infoBuf = ByteBuffer.allocate(HKDF_INFO_PREFIX.length + 8 + hostPub.length + clientPub.length);
            infoBuf.put(HKDF_INFO_PREFIX);
            infoBuf.putInt(hostPub.length);
            infoBuf.put(hostPub);
            infoBuf.putInt(clientPub.length);
            infoBuf.put(clientPub);

            // HKDF-Expand(PRK, info, 32)
            keyMaterial = hkdfExpandSingleBlock(prk, infoBuf.array());
            SecretKey secretKey = new SecretKeySpec(keyMaterial, "AES");

            MessageDigest fpDigest = MessageDigest.getInstance("SHA-256");
            fpDigest.update("DKTX-FP|".getBytes(StandardCharsets.UTF_8));
            byte[] fpHash = fpDigest.digest(keyMaterial);
            String fp = String.format("%02X%02X-%02X%02X",
                    fpHash[0] & 0xFF, fpHash[1] & 0xFF, fpHash[2] & 0xFF, fpHash[3] & 0xFF);
            Arrays.fill(fpHash, (byte) 0);

            int randomPrefix = SECURE_RANDOM.nextInt();
            int directionalPrefix = isHostSide ? (randomPrefix | 0x80000000) : (randomPrefix & 0x7FFFFFFF);
            return new MaHoaPhien(secretKey, directionalPrefix, fp);
        } finally {
            Arrays.fill(sharedSecret, (byte) 0);
            if (salt != null) {
                Arrays.fill(salt, (byte) 0);
            }
            if (prk != null) {
                Arrays.fill(prk, (byte) 0);
            }
            if (keyMaterial != null) {
                Arrays.fill(keyMaterial, (byte) 0);
            }
        }
    }

    public String getFingerprintShort() {
        return fingerprintShort;
    }

    public byte[] encrypt(byte[] plaintext, byte[] aad) throws IOException {
        try {
            byte[] safePlain = plaintext == null ? new byte[0] : plaintext;
            byte[] iv = nextUniqueIv();

            Cipher cipher = AES_GCM_CIPHER.get();
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }

            byte[] out = new byte[GCM_IV_LENGTH + cipher.getOutputSize(safePlain.length)];
            System.arraycopy(iv, 0, out, 0, GCM_IV_LENGTH);
            int written = cipher.doFinal(safePlain, 0, safePlain.length, out, GCM_IV_LENGTH);
            if (GCM_IV_LENGTH + written == out.length) {
                return out;
            }
            return Arrays.copyOf(out, GCM_IV_LENGTH + written);
        } catch (GeneralSecurityException ex) {
            throw new IOException("AES-256-GCM encrypt failed: " + ex.getMessage(), ex);
        }
    }

    public byte[] decrypt(byte[] ivAndCiphertext, byte[] aad) throws IOException {
        if (ivAndCiphertext == null || ivAndCiphertext.length < GCM_OVERHEAD) {
            throw new IOException("Truncated AES-256-GCM packet (" + (ivAndCiphertext == null ? 0 : ivAndCiphertext.length) + "B)");
        }
        try {
            Cipher cipher = AES_GCM_CIPHER.get();
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_BITS, ivAndCiphertext, 0, GCM_IV_LENGTH);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, spec);
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(ivAndCiphertext, GCM_IV_LENGTH, ivAndCiphertext.length - GCM_IV_LENGTH);
        } catch (GeneralSecurityException ex) {
            throw new IOException("AES-256-GCM integrity/decrypt verification failed: " + ex.getMessage(), ex);
        }
    }

    public static byte[] buildUdpTileAad(int frameId, int tileIndex, boolean keyframe) {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.put((byte) 0x44); // 'D'
        bb.put((byte) 0x55); // 'U'
        bb.putInt(frameId);
        bb.put((byte) (tileIndex & 0xFF));
        bb.put((byte) ((keyframe ? 0x01 : 0x00) | 0x02));
        return bb.array();
    }

    private static byte[] hmacSha256(byte[] key, byte[] message) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(message);
    }

    private static byte[] hkdfExpandSingleBlock(byte[] prk, byte[] info) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 0x01); // RFC 5869 counter byte T(1) -> 32 bytes (256-bit key)
        return mac.doFinal();
    }

    private byte[] nextUniqueIv() {
        long seq = txPacketCounter.getAndIncrement();
        byte[] iv = new byte[GCM_IV_LENGTH];
        ByteBuffer bb = ByteBuffer.wrap(iv);
        bb.putInt(nonceSaltPrefix);
        bb.putLong(seq);
        return iv;
    }
}
