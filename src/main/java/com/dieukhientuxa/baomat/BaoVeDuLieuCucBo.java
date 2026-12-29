package com.dieukhientuxa.baomat;

import com.dieukhientuxa.tienich.CauNoiNativeFfm;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Bảo vệ bí mật lưu cục bộ trên máy tính (tương thích cả JDK 21 & JDK 22+):
 * - Trên Windows khi FFM khả dụng (JDK 22+ hoặc JDK 21 có --enable-preview): dùng Windows DPAPI
 *   (Crypt32.dll: CryptProtectData / CryptUnprotectData) gắn chặt với tài khoản Windows hiện tại.
 * - Khi FFM chưa được bật (VD: JDK 21 chạy không kèm --enable-preview) hoặc ngoài Windows:
 *   tự mã hóa bằng AES-256-GCM với khóa ngẫu nhiên lưu riêng trong ~/.dieukhientuxa/.local_vault.key
 *   được siết quyền NTFS/POSIX chỉ chủ sở hữu mới đọc/ghi được (không bao giờ lưu plaintext).
 */
public final class BaoVeDuLieuCucBo {

    public static final String DPAPI_PREFIX = "DPAPI:";
    private static final String AES_LOCAL_PREFIX = "AESLOC:";
    private static final int CRYPTPROTECT_UI_FORBIDDEN = 0x1;
    private static final long OFFSET_CB_DATA = 0L;
    private static final long OFFSET_PB_DATA = 8L;
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Object VAULT_KEY_LOCK = new Object();

    private BaoVeDuLieuCucBo() {
    }

    public static boolean isProtectedValue(String value) {
        return value != null && (value.startsWith(DPAPI_PREFIX) || value.startsWith(AES_LOCAL_PREFIX));
    }

    public static String protect(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return "";
        }
        byte[] raw = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            if (isWindows() && CauNoiNativeFfm.isAvailable()) {
                byte[] cipher = dpapiProtect(raw);
                return DPAPI_PREFIX + Base64.getEncoder().encodeToString(cipher);
            }
            return aesLocalProtect(raw);
        } catch (Throwable ex) {
            throw new IllegalStateException("Không thể mã hóa dữ liệu cục bộ: " + ex.getMessage(), ex);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    public static String unprotect(String stored) {
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        if (stored.startsWith(AES_LOCAL_PREFIX)) {
            return aesLocalUnprotect(stored.substring(AES_LOCAL_PREFIX.length()));
        }
        if (!stored.startsWith(DPAPI_PREFIX)) {
            return stored;
        }
        if (!isWindows() || !CauNoiNativeFfm.isAvailable()) {
            throw new IllegalStateException(
                    "Không thể giải mã DPAPI (cần Windows + JDK 22+ hoặc JDK 21 kèm --enable-preview --enable-native-access=ALL-UNNAMED).");
        }
        byte[] cipher = Base64.getDecoder().decode(stored.substring(DPAPI_PREFIX.length()));
        byte[] plain = null;
        try {
            plain = dpapiUnprotect(cipher);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Throwable ex) {
            throw new IllegalStateException("Không thể giải mã dữ liệu DPAPI: " + ex.getMessage(), ex);
        } finally {
            Arrays.fill(cipher, (byte) 0);
            if (plain != null) {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    public static void restrictFileToOwner(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (aclView != null) {
                UserPrincipal owner = Files.getOwner(path);
                AclEntry allowOwner = AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                        .build();
                aclView.setAcl(List.of(allowOwner));
                return;
            }
        } catch (IOException ignored) {
        }
        try {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
            );
            Files.setPosixFilePermissions(path, perms);
        } catch (Exception ignored) {
        }
    }

    private static byte[] dpapiProtect(byte[] plaintext) throws Throwable {
        Object arena = CauNoiNativeFfm.openConfinedArena();
        try {
            Object blobLayout = CauNoiNativeFfm.structLayout(
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.paddingLayout(4),
                    CauNoiNativeFfm.ADDRESS
            );
            Object crypt32 = CauNoiNativeFfm.loadLibrary("Crypt32", arena);
            Object kernel32 = CauNoiNativeFfm.loadLibrary("Kernel32", arena);

            Object inBytes = CauNoiNativeFfm.allocate(arena, plaintext.length);
            try {
                CauNoiNativeFfm.copyBytesToSegment(plaintext, 0, inBytes, 0L, plaintext.length);

                Object inBlob = CauNoiNativeFfm.allocateLayout(arena, blobLayout);
                CauNoiNativeFfm.setInt(inBlob, OFFSET_CB_DATA, plaintext.length);
                CauNoiNativeFfm.setAddress(inBlob, OFFSET_PB_DATA, inBytes);

                Object outBlob = CauNoiNativeFfm.allocateLayout(arena, blobLayout);
                MethodHandle cryptProtectData = CauNoiNativeFfm.downcallFrom(
                        crypt32, "CryptProtectData",
                        CauNoiNativeFfm.JAVA_INT,
                        CauNoiNativeFfm.ADDRESS,
                        CauNoiNativeFfm.ADDRESS,
                        CauNoiNativeFfm.ADDRESS,
                        CauNoiNativeFfm.ADDRESS,
                        CauNoiNativeFfm.ADDRESS,
                        CauNoiNativeFfm.JAVA_INT,
                        CauNoiNativeFfm.ADDRESS
                );
                int ok = (int) cryptProtectData.invoke(
                        inBlob,
                        CauNoiNativeFfm.NULL_SEGMENT,
                        CauNoiNativeFfm.NULL_SEGMENT,
                        CauNoiNativeFfm.NULL_SEGMENT,
                        CauNoiNativeFfm.NULL_SEGMENT,
                        CRYPTPROTECT_UI_FORBIDDEN,
                        outBlob
                );
                if (ok == 0) {
                    throw new IOException("CryptProtectData returned FALSE");
                }

                int outLen = CauNoiNativeFfm.getInt(outBlob, OFFSET_CB_DATA);
                Object outPtr = CauNoiNativeFfm.reinterpret(CauNoiNativeFfm.getAddress(outBlob, OFFSET_PB_DATA), outLen);
                try {
                    return CauNoiNativeFfm.toByteArray(outPtr);
                } finally {
                    freeLocalMem(kernel32, outPtr);
                }
            } finally {
                CauNoiNativeFfm.fill(inBytes, (byte) 0);
            }
        } finally {
            CauNoiNativeFfm.closeArena(arena);
        }
    }

    private static byte[] dpapiUnprotect(byte[] ciphertext) throws Throwable {
        Object arena = CauNoiNativeFfm.openConfinedArena();
        try {
            Object blobLayout = CauNoiNativeFfm.structLayout(
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.paddingLayout(4),
                    CauNoiNativeFfm.ADDRESS
            );
            Object crypt32 = CauNoiNativeFfm.loadLibrary("Crypt32", arena);
            Object kernel32 = CauNoiNativeFfm.loadLibrary("Kernel32", arena);

            Object inBytes = CauNoiNativeFfm.allocate(arena, ciphertext.length);
            CauNoiNativeFfm.copyBytesToSegment(ciphertext, 0, inBytes, 0L, ciphertext.length);

            Object inBlob = CauNoiNativeFfm.allocateLayout(arena, blobLayout);
            CauNoiNativeFfm.setInt(inBlob, OFFSET_CB_DATA, ciphertext.length);
            CauNoiNativeFfm.setAddress(inBlob, OFFSET_PB_DATA, inBytes);

            Object outBlob = CauNoiNativeFfm.allocateLayout(arena, blobLayout);
            MethodHandle cryptUnprotectData = CauNoiNativeFfm.downcallFrom(
                    crypt32, "CryptUnprotectData",
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS,
                    CauNoiNativeFfm.ADDRESS,
                    CauNoiNativeFfm.ADDRESS,
                    CauNoiNativeFfm.ADDRESS,
                    CauNoiNativeFfm.ADDRESS,
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS
            );
            int ok = (int) cryptUnprotectData.invoke(
                    inBlob,
                    CauNoiNativeFfm.NULL_SEGMENT,
                    CauNoiNativeFfm.NULL_SEGMENT,
                    CauNoiNativeFfm.NULL_SEGMENT,
                    CauNoiNativeFfm.NULL_SEGMENT,
                    CRYPTPROTECT_UI_FORBIDDEN,
                    outBlob
            );
            if (ok == 0) {
                throw new IOException("CryptUnprotectData returned FALSE");
            }

            int outLen = CauNoiNativeFfm.getInt(outBlob, OFFSET_CB_DATA);
            Object outPtr = CauNoiNativeFfm.reinterpret(CauNoiNativeFfm.getAddress(outBlob, OFFSET_PB_DATA), outLen);
            try {
                return CauNoiNativeFfm.toByteArray(outPtr);
            } finally {
                CauNoiNativeFfm.fill(outPtr, (byte) 0);
                freeLocalMem(kernel32, outPtr);
            }
        } finally {
            CauNoiNativeFfm.closeArena(arena);
        }
    }

    private static void freeLocalMem(Object kernel32, Object ptr) {
        try {
            MethodHandle localFree = CauNoiNativeFfm.downcallFrom(
                    kernel32, "LocalFree",
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS
            );
            Object ignored = localFree.invoke(ptr);
        } catch (Throwable ignored) {
        }
    }

    private static String aesLocalProtect(byte[] plaintext) throws Exception {
        byte[] key = loadOrCreateLocalVaultKey();
        byte[] iv = new byte[GCM_IV_LEN];
        SECURE_RANDOM.nextBytes(iv);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ct = c.doFinal(plaintext);
            byte[] out = new byte[GCM_IV_LEN + ct.length];
            System.arraycopy(iv, 0, out, 0, GCM_IV_LEN);
            System.arraycopy(ct, 0, out, GCM_IV_LEN, ct.length);
            return AES_LOCAL_PREFIX + Base64.getEncoder().encodeToString(out);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static String aesLocalUnprotect(String b64) {
        byte[] data = Base64.getDecoder().decode(b64);
        byte[] key = null;
        byte[] plain = null;
        try {
            if (data.length < GCM_IV_LEN + 16) {
                throw new IllegalStateException("Dữ liệu AESLOC không hợp lệ.");
            }
            key = loadOrCreateLocalVaultKey();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, data, 0, GCM_IV_LEN));
            plain = c.doFinal(data, GCM_IV_LEN, data.length - GCM_IV_LEN);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Không thể giải mã khóa cục bộ: " + ex.getMessage(), ex);
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
            if (plain != null) {
                Arrays.fill(plain, (byte) 0);
            }
            Arrays.fill(data, (byte) 0);
        }
    }

    private static byte[] loadOrCreateLocalVaultKey() throws IOException {
        synchronized (VAULT_KEY_LOCK) {
            Path dir = Path.of(System.getProperty("user.home", "."), ".dieukhientuxa");
            Files.createDirectories(dir);
            Path keyFile = dir.resolve(".local_vault.key");
            if (Files.isRegularFile(keyFile)) {
                try {
                    byte[] existing = Base64.getDecoder().decode(Files.readString(keyFile, StandardCharsets.UTF_8).trim());
                    if (existing.length == 32) {
                        return existing;
                    }
                    Arrays.fill(existing, (byte) 0);
                } catch (IllegalArgumentException ignored) {
                }
            }
            byte[] fresh = new byte[32];
            SECURE_RANDOM.nextBytes(fresh);
            Path tmp = dir.resolve(".local_vault.key.tmp");
            Files.writeString(tmp, Base64.getEncoder().encodeToString(fresh), StandardCharsets.UTF_8);
            restrictFileToOwner(tmp);
            try {
                Files.move(tmp, keyFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, keyFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            restrictFileToOwner(keyFile);
            return fresh;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
