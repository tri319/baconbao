package com.baconbao.common.security;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Provides PBKDF2-HMAC-SHA256 key derivation and AES-256-GCM authenticated encryption.
 */
public final class AesGcmCipher {

    public static final String PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int PBKDF2_ITERATIONS = 65_536;
    public static final int KEY_LENGTH_BITS = 256;
    public static final String TRANSFORMATION = "AES/GCM/NoPadding";
    public static final int GCM_IV_LENGTH = 12;
    public static final int GCM_TAG_LENGTH_BITS = 128;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private AesGcmCipher() {
    }

    /**
     * Derives a 256-bit AES key from a session PIN and salt using PBKDF2-HMAC-SHA256.
     */
    public static SecretKey deriveKey(String pin, byte[] salt) throws GeneralSecurityException {
        if (pin == null) {
            throw new IllegalArgumentException("PIN must not be null");
        }
        if (salt == null || salt.length == 0) {
            throw new IllegalArgumentException("Salt must not be null or empty");
        }

        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS);
        byte[] keyBytes = null;
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM);
            keyBytes = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } finally {
            spec.clearPassword();
            if (keyBytes != null) {
                Arrays.fill(keyBytes, (byte) 0);
            }
        }
    }

    /**
     * Encrypts plaintext with a fresh 12-byte random IV and returns {@code [12B IV || ciphertext + tag]}.
     */
    public static byte[] encrypt(byte[] plaintext, SecretKey key) throws GeneralSecurityException {
        if (plaintext == null) {
            throw new IllegalArgumentException("Plaintext must not be null");
        }
        if (key == null) {
            throw new IllegalArgumentException("SecretKey must not be null");
        }

        byte[] iv = new byte[GCM_IV_LENGTH];
        SECURE_RANDOM.nextBytes(iv);

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
        byte[] ciphertext = cipher.doFinal(plaintext);

        byte[] output = new byte[GCM_IV_LENGTH + ciphertext.length];
        System.arraycopy(iv, 0, output, 0, GCM_IV_LENGTH);
        System.arraycopy(ciphertext, 0, output, GCM_IV_LENGTH, ciphertext.length);
        return output;
    }

    /**
     * Decrypts a {@code [12B IV || ciphertext + tag]} payload and verifies its authentication tag.
     */
    public static byte[] decrypt(byte[] ivAndCiphertext, SecretKey key) throws GeneralSecurityException {
        if (ivAndCiphertext == null) {
            throw new IllegalArgumentException("Ciphertext payload must not be null");
        }
        if (key == null) {
            throw new IllegalArgumentException("SecretKey must not be null");
        }
        if (ivAndCiphertext.length < GCM_IV_LENGTH) {
            throw new IllegalArgumentException(
                    "Payload too short to contain 12-byte IV: " + ivAndCiphertext.length);
        }

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_LENGTH_BITS, ivAndCiphertext, 0, GCM_IV_LENGTH);
        cipher.init(Cipher.DECRYPT_MODE, key, gcmSpec);
        return cipher.doFinal(ivAndCiphertext, GCM_IV_LENGTH, ivAndCiphertext.length - GCM_IV_LENGTH);
    }
}
