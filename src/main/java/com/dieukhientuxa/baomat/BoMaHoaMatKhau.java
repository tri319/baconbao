package com.dieukhientuxa.baomat;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Tiện ích bảo mật cho chức năng Tài khoản, Đăng nhập & Mã xác thực:
 * - Băm mật khẩu bằng PBKDF2WithHmacSHA256 (600.000 vòng theo khuyến nghị OWASP) kèm muối ngẫu nhiên 16 byte.
 * - Băm mã OTP khôi phục 6 số bằng PBKDF2WithHmacSHA256 (120.000 vòng) kèm muối ngẫu nhiên riêng từng mã.
 * - So sánh hằng thời gian (constant-time) cho cả chuỗi băm, token và mã PIN để chống timing attack.
 * - Tạo token phiên đăng nhập 256-bit ngẫu nhiên CSPRNG.
 */
public final class BoMaHoaMatKhau {

    public static final int DEFAULT_ITERATIONS = 600_000;
    public static final int OTP_HASH_ITERATIONS = 120_000;
    private static final int MAX_ALLOWED_ITERATIONS = 2_000_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final int SESSION_TOKEN_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9](?:[A-Za-z0-9._%+\\-]{0,62}[A-Za-z0-9])?@(?:[A-Za-z0-9](?:[A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,24}$"
    );

    public record PasswordHash(String hashBase64, String saltBase64, int iterations) {
    }

    private BoMaHoaMatKhau() {
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValidEmail(String email) {
        String normalized = normalizeEmail(email);
        return !normalized.isEmpty()
                && normalized.length() <= 150
                && !normalized.contains("..")
                && EMAIL_PATTERN.matcher(normalized).matches();
    }

    public static PasswordHash hashPassword(char[] password) {
        return hashWithIterations(password, DEFAULT_ITERATIONS);
    }

    public static PasswordHash hashOtp(String otp) {
        char[] chars = (otp == null ? "" : otp.trim()).toCharArray();
        try {
            return hashWithIterations(chars, OTP_HASH_ITERATIONS);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public static boolean verifyOtp(String otp, String expectedHashBase64, String saltBase64) {
        char[] chars = (otp == null ? "" : otp.trim()).toCharArray();
        try {
            return verifyPassword(chars, expectedHashBase64, saltBase64, OTP_HASH_ITERATIONS);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public static boolean verifyPassword(char[] password, String expectedHashBase64, String saltBase64, int iterations) {
        if (password == null || expectedHashBase64 == null || saltBase64 == null
                || iterations <= 0 || iterations > MAX_ALLOWED_ITERATIONS) {
            return false;
        }
        byte[] expected = null;
        byte[] salt = null;
        byte[] actual = null;
        try {
            expected = Base64.getDecoder().decode(expectedHashBase64);
            salt = Base64.getDecoder().decode(saltBase64);
            actual = pbkdf2(password, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException ex) {
            return false;
        } finally {
            if (expected != null) {
                Arrays.fill(expected, (byte) 0);
            }
            if (salt != null) {
                Arrays.fill(salt, (byte) 0);
            }
            if (actual != null) {
                Arrays.fill(actual, (byte) 0);
            }
        }
    }

    public static String generateSessionToken() {
        byte[] bytes = new byte[SESSION_TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public static String generateSixDigitOtp() {
        int value = 100_000 + RANDOM.nextInt(900_000);
        return String.valueOf(value);
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0x0F, 16));
                sb.append(Character.forDigit(b & 0x0F, 16));
            }
            return sb.toString();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Không thể khởi tạo SHA-256: " + ex.getMessage(), ex);
        }
    }

    public static boolean constantTimeEqualsHex(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(
                a.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                b.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)
        );
    }

    public static boolean constantTimeEqualsSecret(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static PasswordHash hashWithIterations(char[] secret, int iterations) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(secret, salt, iterations);
        try {
            return new PasswordHash(
                    Base64.getEncoder().encodeToString(derived),
                    Base64.getEncoder().encodeToString(salt),
                    iterations
            );
        } finally {
            Arrays.fill(derived, (byte) 0);
            Arrays.fill(salt, (byte) 0);
        }
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Không thể băm mật khẩu PBKDF2-HMAC-SHA256: " + ex.getMessage(), ex);
        } finally {
            spec.clearPassword();
        }
    }
}
