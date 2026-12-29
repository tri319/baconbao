package com.dieukhientuxa.baomat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Lưu cục bộ token phiên đăng nhập (KHÔNG lưu mật khẩu thô) khi người dùng chọn "Giữ cho tôi đăng nhập".
 * Token được mã hóa bằng Windows DPAPI (gắn với tài khoản Windows hiện tại) và siết quyền tệp owner-only.
 */
public final class LuuPhienDangNhap {

    private final Path tokenFile;

    public record SavedSession(String email, String token) {
    }

    public LuuPhienDangNhap() {
        this(Path.of(System.getProperty("user.home", "."), ".dieukhientuxa", "phien_dang_nhap.properties"));
    }

    public LuuPhienDangNhap(Path tokenFile) {
        this.tokenFile = tokenFile;
    }

    public void save(String email, String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        try {
            Path parent = tokenFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Properties props = new Properties();
            props.setProperty("email", BoMaHoaMatKhau.normalizeEmail(email));
            props.setProperty("token.enc", BaoVeDuLieuCucBo.protect(rawToken.trim()));
            try (OutputStream out = Files.newOutputStream(tokenFile)) {
                props.store(out, "Phien dang nhap DieuKhienTuXa (token duoc ma hoa Windows DPAPI, khong luu mat khau)");
            }
            BaoVeDuLieuCucBo.restrictFileToOwner(tokenFile);
        } catch (Exception ignored) {
        }
    }

    public SavedSession load() {
        if (!Files.isRegularFile(tokenFile)) {
            return null;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(tokenFile)) {
            props.load(in);
            String email = BoMaHoaMatKhau.normalizeEmail(props.getProperty("email", ""));
            String encToken = props.getProperty("token.enc", "").trim();
            if (!encToken.isEmpty()) {
                String plainToken = BaoVeDuLieuCucBo.unprotect(encToken).trim();
                return plainToken.isEmpty() ? null : new SavedSession(email, plainToken);
            }
            // Hỗ trợ đọc & tự động mã hóa nâng cấp tệp token cũ (nếu có)
            String legacyPlain = props.getProperty("token", "").trim();
            if (legacyPlain.isEmpty()) {
                return null;
            }
            save(email, legacyPlain);
            return new SavedSession(email, legacyPlain);
        } catch (IOException ex) {
            // Lỗi đọc tệp tạm thời (AV/lock): không xóa mất token phiên
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    public void clear() {
        try {
            Files.deleteIfExists(tokenFile);
        } catch (IOException ignored) {
        }
    }
}
