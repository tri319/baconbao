package com.dieukhientuxa.csdl;

import com.dieukhientuxa.baomat.BaoVeDuLieuCucBo;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Lưu thông số kết nối Microsoft SQL Server (DieuKhienTuXaDB):
 * - Không gán cứng mật khẩu mặc định trong mã nguồn.
 * - Ưu tiên biến môi trường (DKTX_DB_HOST, DKTX_DB_PORT, DKTX_DB_NAME, DKTX_DB_USER, DKTX_DB_PASSWORD, DKTX_DB_TRUST_CERT).
 * - Khi lưu từ giao diện, mật khẩu được mã hóa bằng Windows DPAPI (db.password.enc=DPAPI:...) và siết quyền tệp.
 * - Vẫn đọc tương thích db.password cũ (nếu có) để không làm gián đoạn cấu hình sẵn có.
 */
public final class CauHinhCsdl {

    private static final Path CONFIG_PATH = Path.of("cauhinh-csdl.properties");

    private String host = "localhost";
    private int port = 1433;
    private String databaseName = "DieuKhienTuXaDB";
    private String username = "dieukhientuxa_app";
    private String password = "";
    private String relayUrl = "";
    private boolean trustServerCertificate = true;
    private boolean enabled = true;

    public static CauHinhCsdl load() {
        CauHinhCsdl cfg = new CauHinhCsdl();
        if (Files.isRegularFile(CONFIG_PATH)) {
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(CONFIG_PATH)) {
                props.load(in);
                cfg.host = props.getProperty("db.host", cfg.host).trim();
                try {
                    int parsedPort = Integer.parseInt(props.getProperty("db.port", String.valueOf(cfg.port)).trim());
                    if (parsedPort >= 1 && parsedPort <= 65535) {
                        cfg.port = parsedPort;
                    }
                } catch (NumberFormatException ignored) {
                }
                cfg.databaseName = props.getProperty("db.name", cfg.databaseName).trim();
                cfg.username = props.getProperty("db.user", cfg.username).trim();
                cfg.trustServerCertificate = Boolean.parseBoolean(
                        props.getProperty("db.trustServerCertificate", "true").trim());
                cfg.enabled = Boolean.parseBoolean(props.getProperty("db.enabled", "true").trim());
                cfg.relayUrl = props.getProperty("relay.url", "").trim();
                String encPwd = props.getProperty("db.password.enc", "").trim();
                if (!encPwd.isEmpty()) {
                    try {
                        cfg.password = BaoVeDuLieuCucBo.unprotect(encPwd);
                    } catch (Exception ignored) {
                        cfg.password = "";
                    }
                } else {
                    cfg.password = props.getProperty("db.password", "");
                }
            } catch (Exception ignored) {
            }
        }

        // Ghi đè bằng biến môi trường nếu được cấu hình (khuyến nghị khi triển khai thực tế)
        applyEnvOverride("DKTX_DB_HOST", v -> cfg.host = v);
        applyEnvOverride("DKTX_DB_PORT", v -> {
            try {
                int p = Integer.parseInt(v);
                if (p >= 1 && p <= 65535) {
                    cfg.port = p;
                }
            } catch (NumberFormatException ignored) {
            }
        });
        applyEnvOverride("DKTX_DB_NAME", v -> cfg.databaseName = v);
        applyEnvOverride("DKTX_DB_USER", v -> cfg.username = v);
        applyEnvOverride("DKTX_DB_PASSWORD", v -> cfg.password = v);
        applyEnvOverride("DKTX_DB_TRUST_CERT", v -> cfg.trustServerCertificate = Boolean.parseBoolean(v));
        applyEnvOverride("DKTX_DB_ENABLED", v -> cfg.enabled = Boolean.parseBoolean(v));
        applyEnvOverride("DKTX_RELAY_URL", v -> cfg.relayUrl = v);
        return cfg;
    }

    public boolean isLocalHost() {
        if (host == null || host.isBlank()) {
            return true;
        }
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        return "localhost".equals(h)
                || "127.0.0.1".equals(h)
                || "::1".equals(h)
                || ".".equals(h)
                || "(local)".equals(h)
                || h.startsWith("localhost\\")
                || h.startsWith(".\\")
                || h.startsWith("(local)\\");
    }

    public void save() {
        Properties props = new Properties();
        props.setProperty("db.host", host == null ? "localhost" : host.trim());
        props.setProperty("db.port", String.valueOf(port));
        props.setProperty("db.name", databaseName == null ? "DieuKhienTuXaDB" : databaseName.trim());
        props.setProperty("db.user", username == null ? "" : username.trim());
        if (password != null && !password.isEmpty()) {
            try {
                props.setProperty("db.password.enc", BaoVeDuLieuCucBo.protect(password));
            } catch (Exception ignored) {
            }
        }
        props.setProperty("db.trustServerCertificate", String.valueOf(trustServerCertificate));
        props.setProperty("db.enabled", String.valueOf(enabled));
        if (relayUrl != null && !relayUrl.isBlank()) {
            props.setProperty("relay.url", relayUrl.trim());
        }
        Path tmp = CONFIG_PATH.resolveSibling("cauhinh-csdl.properties.tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                props.store(out, "DieuKhienTuXa 3NF SQL Server Configuration (mat khau ma hoa Windows DPAPI)");
            }
            BaoVeDuLieuCucBo.restrictFileToOwner(tmp);
            try {
                Files.move(tmp, CONFIG_PATH, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFallback) {
                Files.move(tmp, CONFIG_PATH, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            BaoVeDuLieuCucBo.restrictFileToOwner(CONFIG_PATH);
        } catch (IOException ignored) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignoredDel) {
            }
        }
    }

    public String buildJdbcUrl(String targetDb) {
        String safeHost = sanitizeJdbcParam(host, "localhost");
        String safeDb = sanitizeJdbcParam(targetDb, "DieuKhienTuXaDB");
        int safePort = (port >= 1 && port <= 65535) ? port : 1433;
        int timeoutSec = isLocalHost() ? 4 : 12;
        return "jdbc:sqlserver://" + safeHost + ":" + safePort
                + ";databaseName=" + safeDb
                + ";encrypt=true;trustServerCertificate=" + trustServerCertificate
                + ";loginTimeout=" + timeoutSec + ";";
    }

    private static String sanitizeJdbcParam(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (trimmed.indexOf(';') >= 0 || trimmed.indexOf('{') >= 0 || trimmed.indexOf('}') >= 0) {
            throw new IllegalArgumentException("Tham số kết nối SQL không được chứa ký tự ';', '{' hoặc '}'");
        }
        return trimmed;
    }

    private static void applyEnvOverride(String name, java.util.function.Consumer<String> setter) {
        String val = System.getenv(name);
        if (val != null && !val.isBlank()) {
            setter.accept(val.trim());
        }
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public boolean isTrustServerCertificate() {
        return trustServerCertificate;
    }

    public void setTrustServerCertificate(boolean trustServerCertificate) {
        this.trustServerCertificate = trustServerCertificate;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getRelayUrl() {
        return relayUrl == null ? "" : relayUrl.trim();
    }

    public void setRelayUrl(String relayUrl) {
        this.relayUrl = relayUrl == null ? "" : relayUrl.trim();
    }
}
