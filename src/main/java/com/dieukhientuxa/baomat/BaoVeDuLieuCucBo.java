package com.dieukhientuxa.baomat;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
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
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Bảo vệ bí mật lưu cục bộ trên máy tính:
 * - Trên Windows: sử dụng trực tiếp Windows DPAPI (Crypt32.dll: CryptProtectData / CryptUnprotectData)
 *   qua JDK 22 FFM API để mã hóa gắn với tài khoản người dùng Windows hiện tại.
 * - Tự động siết quyền tệp cục bộ (chỉ chủ sở hữu được đọc/ghi) qua NTFS ACL hoặc POSIX permission.
 */
public final class BaoVeDuLieuCucBo {

    public static final String DPAPI_PREFIX = "DPAPI:";
    private static final int CRYPTPROTECT_UI_FORBIDDEN = 0x1;

    // DATA_BLOB (Windows x64): DWORD cbData (offset 0), 4B padding, BYTE* pbData (offset 8) -> size 16
    private static final StructLayout DATA_BLOB_LAYOUT = java.lang.foreign.MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("cbData"),
            java.lang.foreign.MemoryLayout.paddingLayout(4),
            ValueLayout.ADDRESS.withName("pbData")
    );
    private static final long OFFSET_CB_DATA = 0L;
    private static final long OFFSET_PB_DATA = 8L;

    private BaoVeDuLieuCucBo() {
    }

    public static boolean isProtectedValue(String value) {
        return value != null && value.startsWith(DPAPI_PREFIX);
    }

    public static String protect(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return "";
        }
        if (isProtectedValue(plaintext)) {
            return plaintext;
        }
        byte[] raw = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            if (!isWindows()) {
                return plaintext;
            }
            byte[] cipher = dpapiProtect(raw);
            return DPAPI_PREFIX + Base64.getEncoder().encodeToString(cipher);
        } catch (Throwable ex) {
            throw new IllegalStateException("Không thể mã hóa dữ liệu bằng Windows DPAPI: " + ex.getMessage(), ex);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    public static String unprotect(String stored) {
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        if (!isProtectedValue(stored)) {
            return stored;
        }
        if (!isWindows()) {
            throw new IllegalStateException("Không thể giải mã dữ liệu DPAPI ngoài hệ điều hành Windows.");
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
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup crypt32 = SymbolLookup.libraryLookup("Crypt32", arena);
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("Kernel32", arena);

            MemorySegment inBytes = arena.allocate(plaintext.length);
            MemorySegment.copy(plaintext, 0, inBytes, ValueLayout.JAVA_BYTE, 0, plaintext.length);

            MemorySegment inBlob = arena.allocate(DATA_BLOB_LAYOUT);
            inBlob.set(ValueLayout.JAVA_INT, OFFSET_CB_DATA, plaintext.length);
            inBlob.set(ValueLayout.ADDRESS, OFFSET_PB_DATA, inBytes);

            MemorySegment outBlob = arena.allocate(DATA_BLOB_LAYOUT);
            MethodHandle cryptProtectData = linker.downcallHandle(
                    crypt32.find("CryptProtectData").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS
                    )
            );
            int ok = (int) cryptProtectData.invokeExact(
                    inBlob,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    CRYPTPROTECT_UI_FORBIDDEN,
                    outBlob
            );
            inBytes.fill((byte) 0);
            if (ok == 0) {
                throw new IOException("CryptProtectData returned FALSE");
            }

            int outLen = outBlob.get(ValueLayout.JAVA_INT, OFFSET_CB_DATA);
            MemorySegment outPtr = outBlob.get(ValueLayout.ADDRESS, OFFSET_PB_DATA).reinterpret(outLen);
            try {
                return outPtr.toArray(ValueLayout.JAVA_BYTE);
            } finally {
                freeLocalMem(linker, kernel32, outPtr);
            }
        }
    }

    private static byte[] dpapiUnprotect(byte[] ciphertext) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup crypt32 = SymbolLookup.libraryLookup("Crypt32", arena);
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("Kernel32", arena);

            MemorySegment inBytes = arena.allocate(ciphertext.length);
            MemorySegment.copy(ciphertext, 0, inBytes, ValueLayout.JAVA_BYTE, 0, ciphertext.length);

            MemorySegment inBlob = arena.allocate(DATA_BLOB_LAYOUT);
            inBlob.set(ValueLayout.JAVA_INT, OFFSET_CB_DATA, ciphertext.length);
            inBlob.set(ValueLayout.ADDRESS, OFFSET_PB_DATA, inBytes);

            MemorySegment outBlob = arena.allocate(DATA_BLOB_LAYOUT);
            MethodHandle cryptUnprotectData = linker.downcallHandle(
                    crypt32.find("CryptUnprotectData").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS
                    )
            );
            int ok = (int) cryptUnprotectData.invokeExact(
                    inBlob,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    CRYPTPROTECT_UI_FORBIDDEN,
                    outBlob
            );
            if (ok == 0) {
                throw new IOException("CryptUnprotectData returned FALSE");
            }

            int outLen = outBlob.get(ValueLayout.JAVA_INT, OFFSET_CB_DATA);
            MemorySegment outPtr = outBlob.get(ValueLayout.ADDRESS, OFFSET_PB_DATA).reinterpret(outLen);
            try {
                return outPtr.toArray(ValueLayout.JAVA_BYTE);
            } finally {
                outPtr.fill((byte) 0);
                freeLocalMem(linker, kernel32, outPtr);
            }
        }
    }

    private static void freeLocalMem(Linker linker, SymbolLookup kernel32, MemorySegment ptr) {
        try {
            MethodHandle localFree = linker.downcallHandle(
                    kernel32.find("LocalFree").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            MemorySegment ignored = (MemorySegment) localFree.invokeExact(ptr);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
