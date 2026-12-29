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
    private final boolean isHostSide;
    private final AtomicLong txTcpCounter = new AtomicLong(1L);
    private final AtomicLong txUdpCounter = new AtomicLong(1L);
    private final String fingerprintShort;

    private static final long UDP_CHANNEL_SEQ_BIT = 0x4000_0000_0000_0000L;
    private static final long SEQ_VALUE_MASK = 0x3FFF_FFFF_FFFF_FFFFL;

    // Separate anti-replay windows for TCP vs UDP so high-rate UDP video bursts can NEVER evict TCP control/file packets
    private final ReplayWindow tcpReplay = new ReplayWindow(4096);
    private final ReplayWindow udpReplay = new ReplayWindow(8192);

    private static final class ReplayWindow {
        private final int windowBits;
        private final int windowMask;
        private final long[] bitmap;
        private long highestSeq = 0L;

        ReplayWindow(int windowBits) {
            this.windowBits = windowBits;
            this.windowMask = windowBits - 1;
            this.bitmap = new long[windowBits / 64];
        }

        synchronized boolean isReplayed(long seq) {
            if (seq > highestSeq) {
                return false;
            }
            long diff = highestSeq - seq;
            if (diff >= windowBits) {
                return true;
            }
            int idx = (int) (seq & windowMask);
            return (bitmap[idx >>> 6] & (1L << (idx & 63))) != 0L;
        }

        synchronized boolean markSeen(long seq) {
            if (seq > highestSeq) {
                long shift = seq - highestSeq;
                if (shift >= windowBits) {
                    Arrays.fill(bitmap, 0L);
                } else {
                    for (long s = highestSeq + 1; s <= seq; s++) {
                        int idx = (int) (s & windowMask);
                        bitmap[idx >>> 6] &= ~(1L << (idx & 63));
                    }
                }
                highestSeq = seq;
            } else {
                long diff = highestSeq - seq;
                if (diff >= windowBits) {
                    return false;
                }
                int idx = (int) (seq & windowMask);
                if ((bitmap[idx >>> 6] & (1L << (idx & 63))) != 0L) {
                    return false;
                }
            }
            int idx = (int) (seq & windowMask);
            bitmap[idx >>> 6] |= (1L << (idx & 63));
            return true;
        }
    }

    private MaHoaPhien(SecretKey aesKey, int nonceSaltPrefix, boolean isHostSide, String fingerprintShort) {
        this.aesKey = aesKey;
        this.nonceSaltPrefix = nonceSaltPrefix;
        this.isHostSide = isHostSide;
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
            return new MaHoaPhien(secretKey, directionalPrefix, isHostSide, fp);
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

    private static boolean isUdpTileAad(byte[] aad) {
        return aad != null && aad.length == 8 && aad[0] == 0x44 && aad[1] == 0x55;
    }

    public byte[] encrypt(byte[] plaintext, byte[] aad) throws IOException {
        try {
            byte[] safePlain = plaintext == null ? new byte[0] : plaintext;
            byte[] iv = nextUniqueIv(isUdpTileAad(aad));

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
        // Reject same-direction packet reflection attacks (Host MSB=1, Client MSB=0)
        boolean senderIsHost = (ivAndCiphertext[0] & 0x80) != 0;
        if (senderIsHost == this.isHostSide) {
            throw new IOException("Rejected reflected AES-256-GCM packet (invalid IV direction bit)");
        }
        long rawSeq = ByteBuffer.wrap(ivAndCiphertext, 4, 8).getLong();
        boolean ivIsUdp = (rawSeq & UDP_CHANNEL_SEQ_BIT) != 0L;
        boolean aadIsUdp = isUdpTileAad(aad);
        if (ivIsUdp != aadIsUdp) {
            throw new IOException("Rejected cross-channel AES-256-GCM packet");
        }
        long rxSeq = rawSeq & SEQ_VALUE_MASK;
        if (rxSeq <= 0L) {
            throw new IOException("Rejected AES-256-GCM packet with non-positive sequence number");
        }
        ReplayWindow window = ivIsUdp ? udpReplay : tcpReplay;
        if (window.isReplayed(rxSeq)) {
            throw new IOException("Rejected replayed AES-256-GCM packet (seq=" + rxSeq + ")");
        }
        try {
            Cipher cipher = AES_GCM_CIPHER.get();
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_BITS, ivAndCiphertext, 0, GCM_IV_LENGTH);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, spec);
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            byte[] plain = cipher.doFinal(ivAndCiphertext, GCM_IV_LENGTH, ivAndCiphertext.length - GCM_IV_LENGTH);
            if (!window.markSeen(rxSeq)) {
                throw new IOException("Rejected concurrent replayed AES-256-GCM packet (seq=" + rxSeq + ")");
            }
            return plain;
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

    private byte[] nextUniqueIv(boolean udpChannel) {
        long seq = (udpChannel ? txUdpCounter.getAndIncrement() : txTcpCounter.getAndIncrement()) & SEQ_VALUE_MASK;
        long taggedSeq = udpChannel ? (seq | UDP_CHANNEL_SEQ_BIT) : seq;
        byte[] iv = new byte[GCM_IV_LENGTH];
        ByteBuffer bb = ByteBuffer.wrap(iv);
        bb.putInt(nonceSaltPrefix);
        bb.putLong(taggedSeq);
        return iv;
    }
}
