package com.baconbao.common;

import com.baconbao.common.security.AesGcmCipher;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AesGcmCipherTest {

    private static final byte[] SALT = "baconbao-salt-01".getBytes(StandardCharsets.UTF_8);

    @Test
    void encryptAndDecryptRoundTrip() throws GeneralSecurityException {
        SecretKey key = AesGcmCipher.deriveKey("482910", SALT);
        byte[] plaintext = "RemoteDesktop:CLIPBOARD:Xin chào BaconBao!".getBytes(StandardCharsets.UTF_8);

        byte[] encrypted = AesGcmCipher.encrypt(plaintext, key);
        assertEquals(AesGcmCipher.GCM_IV_LENGTH + plaintext.length + 16, encrypted.length);

        byte[] decrypted = AesGcmCipher.decrypt(encrypted, key);
        assertArrayEquals(plaintext, decrypted);
    }

    @Test
    void encryptingSamePlaintextTwiceProducesDifferentCiphertexts() throws GeneralSecurityException {
        SecretKey key = AesGcmCipher.deriveKey("123456", SALT);
        byte[] plaintext = "Identical secret payload".getBytes(StandardCharsets.UTF_8);

        byte[] first = AesGcmCipher.encrypt(plaintext, key);
        byte[] second = AesGcmCipher.encrypt(plaintext, key);

        assertFalse(Arrays.equals(first, second), "Random IV must produce distinct ciphertexts");
        assertArrayEquals(plaintext, AesGcmCipher.decrypt(first, key));
        assertArrayEquals(plaintext, AesGcmCipher.decrypt(second, key));
    }

    @Test
    void decryptFailsWhenAnyByteIsTampered() throws GeneralSecurityException {
        SecretKey key = AesGcmCipher.deriveKey("987654", SALT);
        byte[] plaintext = "Critical control command".getBytes(StandardCharsets.UTF_8);

        byte[] encrypted = AesGcmCipher.encrypt(plaintext, key);
        byte[] tampered = encrypted.clone();
        tampered[tampered.length - 1] ^= 0x01;

        assertThrows(AEADBadTagException.class, () -> AesGcmCipher.decrypt(tampered, key));
    }

    @Test
    void decryptFailsWithDifferentPin() throws GeneralSecurityException {
        SecretKey correctKey = AesGcmCipher.deriveKey("111222", SALT);
        SecretKey wrongKey = AesGcmCipher.deriveKey("111223", SALT);
        byte[] encrypted = AesGcmCipher.encrypt("secret".getBytes(StandardCharsets.UTF_8), correctKey);

        assertThrows(AEADBadTagException.class, () -> AesGcmCipher.decrypt(encrypted, wrongKey));
    }
}
