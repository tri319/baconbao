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
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * End-to-End Encryption (E2EE) engine for DieuKhienTuXa v2.0.
 * Performs ephemeral Elliptic-Curve Diffie-Hellman (ECDH secp256r1 / NIST P-256) key exchange
 * bound to the session security PIN via SHA-256 key derivation, and authenticates + encrypts
 * both TCP control/file frames and UDP screen tiles with AES-256-GCM (12-byte IV, 128-bit Auth Tag).
 */
public final class MaHoaPhien {

    public static final int GCM_IV_LENGTH = 12;
    public static final int GCM_TAG_BITS = 128;
    public static final int GCM_OVERHEAD = GCM_IV_LENGTH + (GCM_TAG_BITS / 8); // 28 bytes

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SecretKey aesKey;
    private final int nonceSaltPrefix;
    private final AtomicLong txPacketCounter = new AtomicLong(1L);
    private final String fingerprintShort;

    private MaHoaPhien(SecretKey aesKey, int nonceSaltPrefix, String fingerprintShort) {
        this.aesKey = aesKey;
        this.nonceSaltPrefix = nonceSaltPrefix;
        this.fingerprintShort = fingerprintShort;
    }

    /**
     * Generates a fresh ephemeral NIST P-256 (secp256r1) keypair for 1 session (Forward Secrecy).
     */
    public static KeyPair generateEphemeralEcKeyPair() throws GeneralSecurityException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), SECURE_RANDOM);
        return kpg.generateKeyPair();
    }

    /**
     * Completes ECDH key agreement with peer's X.509-encoded EC public key and derives
     * a 256-bit AES-GCM session key bound to the shared PIN and ordered public keys.
     */
    public static MaHoaPhien deriveFromEcdh(
            KeyPair localKeyPair,
            byte[] peerPublicKeyX509,
            String pin,
            boolean isHostSide) throws GeneralSecurityException {
        KeyFactory kf = KeyFactory.getInstance("EC");
        PublicKey peerPub = kf.generatePublic(new X509EncodedKeySpec(peerPublicKeyX509));

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(localKeyPair.getPrivate());
        ka.doPhase(peerPub, true);
        byte[] sharedSecret = ka.generateSecret();

        byte[] localPubBytes = localKeyPair.getPublic().getEncoded();
        byte[] hostPub = isHostSide ? localPubBytes : peerPublicKeyX509;
        byte[] clientPub = isHostSide ? peerPublicKeyX509 : localPubBytes;

        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update("DieuKhienTuXa-v2-E2EE-AES256GCM|".getBytes(StandardCharsets.UTF_8));
        sha256.update((pin == null ? "" : pin.trim()).getBytes(StandardCharsets.UTF_8));
        sha256.update((byte) '|');
        sha256.update(sharedSecret);
        sha256.update((byte) '|');
        sha256.update(hostPub);
        sha256.update((byte) '|');
        sha256.update(clientPub);
        byte[] keyMaterial = sha256.digest(); // 32 bytes = 256-bit AES key

        Arrays.fill(sharedSecret, (byte) 0);

        SecretKey secretKey = new SecretKeySpec(keyMaterial, "AES");

        // Short human-verifiable key fingerprint (first 4 bytes hex)
        MessageDigest fpDigest = MessageDigest.getInstance("SHA-256");
        byte[] fpHash = fpDigest.digest(keyMaterial);
        String fp = String.format("%02X%02X-%02X%02X",
                fpHash[0] & 0xFF, fpHash[1] & 0xFF, fpHash[2] & 0xFF, fpHash[3] & 0xFF);

        // Distinct random 4-byte IV prefix + direction bit ensures Host and Client nonces never collide
        int randomPrefix = SECURE_RANDOM.nextInt();
        int directionalPrefix = isHostSide ? (randomPrefix | 0x80000000) : (randomPrefix & 0x7FFFFFFF);

        return new MaHoaPhien(secretKey, directionalPrefix, fp);
    }

    public String getFingerprintShort() {
        return fingerprintShort;
    }

    /**
     * Encrypts payload with AES-256-GCM and prepends the 12-byte unique nonce:
     * [Nonce (12B)] [Ciphertext (N B)] [GCM Tag (16B)].
     */
    public byte[] encrypt(byte[] plaintext, byte[] aad) throws IOException {
        try {
            byte[] safePlain = plaintext == null ? new byte[0] : plaintext;
            byte[] iv = nextUniqueIv();

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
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

    /**
     * Verifies the 128-bit GCM authentication tag and decrypts [Nonce (12B) + Ciphertext + Tag (16B)].
     */
    public byte[] decrypt(byte[] ivAndCiphertext, byte[] aad) throws IOException {
        if (ivAndCiphertext == null || ivAndCiphertext.length < GCM_OVERHEAD) {
            throw new IOException("Truncated AES-256-GCM packet (" + (ivAndCiphertext == null ? 0 : ivAndCiphertext.length) + "B)");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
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

    private byte[] nextUniqueIv() {
        long seq = txPacketCounter.getAndIncrement();
        byte[] iv = new byte[GCM_IV_LENGTH];
        ByteBuffer bb = ByteBuffer.wrap(iv);
        bb.putInt(nonceSaltPrefix);
        bb.putLong(seq);
        return iv;
    }
}
