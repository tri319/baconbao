package com.dieukhientuxa.tienich;

import com.dieukhientuxa.baomat.BaoVeDuLieuCucBo;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.DeviceRow;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maintains the Quick-Reconnect Address Book of recently controlled devices.
 * Combines 3NF SQL Server {@code dbo.ThietBi} history (when SQL Server is online)
 * with local user profile storage ({@code ~/.dieukhientuxa/recent_peers.tsv}) so
 * 1-click reconnection works seamlessly on every machine.
 */
public final class DanhBaThietBiGanDay {

    private static final int MAX_RECENT = 10;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("dd/MM HH:mm");

    public record RecentPeer(String hostName, String address, int port, String lastSeen) {
        public String displayLabel() {
            boolean isIpv4 = address != null && address.matches("^\\d+(\\.\\d+){3}$");
            String endpoint = (port == 443 && address != null && !address.isEmpty() && !isIpv4)
                    ? (address + " • Xuyên mạng")
                    : (address + ":" + port);
            return hostName + "  —  " + endpoint;
        }
    }

    private Path storageFile;
    private final Map<String, RecentPeer> entries = new LinkedHashMap<>();

    public DanhBaThietBiGanDay() {
        this(Path.of(System.getProperty("user.home", "."), ".dieukhientuxa", "recent_peers.tsv"));
    }

    public DanhBaThietBiGanDay(Path storageFile) {
        this.storageFile = storageFile;
        loadFromDisk();
    }

    /**
     * Giới hạn lịch sử thiết bị gần đây theo từng tài khoản đã đăng nhập.
     * Khi chưa đăng nhập (accountId == null), xóa sạch bộ nhớ tạm và không đọc tệp lưu.
     */
    public synchronized void setAccountScope(Integer accountId) {
        entries.clear();
        if (accountId == null || accountId <= 0) {
            this.storageFile = null;
            return;
        }
        this.storageFile = Path.of(
                System.getProperty("user.home", "."),
                ".dieukhientuxa",
                "gan_day_tk_" + accountId + ".tsv"
        );
        loadFromDisk();
    }

    public synchronized void recordPeer(String hostName, String address, int port) {
        if (storageFile == null || address == null || address.isBlank()) {
            return;
        }
        String safeName = sanitizeField(hostName, "Máy đối tác");
        String safeAddr = sanitizeField(address, "");
        if (safeAddr.isEmpty()) {
            return;
        }
        int safePort = (port <= 0 || port > 65535) ? 9500 : port;
        String key = safeAddr.toLowerCase(java.util.Locale.ROOT) + ":" + safePort;

        // Re-insert at front (most recent first)
        Map<String, RecentPeer> reordered = new LinkedHashMap<>();
        reordered.put(key, new RecentPeer(safeName, safeAddr, safePort, LocalDateTime.now().format(TS_FMT)));
        for (Map.Entry<String, RecentPeer> e : entries.entrySet()) {
            if (!e.getKey().equals(key) && reordered.size() < MAX_RECENT) {
                reordered.put(e.getKey(), e.getValue());
            }
        }
        entries.clear();
        entries.putAll(reordered);
        saveToDisk();
    }

    /**
     * Merges desktop devices from the 3NF SQL Server {@code dbo.ThietBi} table into the address book.
     */
    public synchronized void syncFromSqlDatabase(QuanLyCsdlSql dbManager, String localHostName) {
        if (storageFile == null || dbManager == null || !dbManager.isOnline()) {
            return;
        }
        try {
            List<DeviceRow> rows = dbManager.queryDevices();
            boolean changed = false;
            for (DeviceRow r : rows) {
                if (!"MAY_TINH".equalsIgnoreCase(r.deviceType()) && !"DESKTOP".equalsIgnoreCase(r.deviceType())) {
                    continue;
                }
                String hostName = sanitizeField(r.hostname(), "Máy đối tác");
                if (localHostName != null && hostName.equalsIgnoreCase(localHostName)) {
                    continue;
                }
                if (hostName.startsWith("TEST-")
                        || "Host-PC".equalsIgnoreCase(hostName)
                        || hostName.contains("Demo")
                        || hostName.contains("Tunnel Test")) {
                    continue;
                }
                String ip = sanitizeField(r.lastIp(), "");
                if (ip.isEmpty() || "127.0.0.1".equals(ip) || "Internet".equalsIgnoreCase(ip)) {
                    continue;
                }
                String key = ip.toLowerCase(java.util.Locale.ROOT) + ":9500";
                if (!entries.containsKey(key) && entries.size() < MAX_RECENT) {
                    String seen = sanitizeField(r.lastSeenAt(), "");
                    entries.put(key, new RecentPeer(hostName, ip, 9500, seen));
                    changed = true;
                }
            }
            if (changed) {
                saveToDisk();
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized List<RecentPeer> listPeers() {
        return new ArrayList<>(entries.values());
    }

    private void loadFromDisk() {
        if (storageFile == null || !Files.isRegularFile(storageFile)) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(storageFile, StandardCharsets.UTF_8);
            for (String line : lines) {
                if (entries.size() >= MAX_RECENT) {
                    break;
                }
                try {
                    String[] parts = line.split("\\t", -1);
                    if (parts.length >= 4) {
                        String name = sanitizeField(parts[0], "Máy đối tác");
                        String addr = sanitizeField(parts[1], "");
                        int port = Integer.parseInt(parts[2].trim());
                        String seen = sanitizeField(parts[3], "");
                        if (!addr.isEmpty() && port >= 1 && port <= 65535) {
                            entries.put(addr.toLowerCase(java.util.Locale.ROOT) + ":" + port, new RecentPeer(name, addr, port, seen));
                        }
                    }
                } catch (Exception ignoredLine) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveToDisk() {
        if (storageFile == null) {
            return;
        }
        try {
            Path parent = storageFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<String> lines = new ArrayList<>();
            for (RecentPeer p : entries.values()) {
                lines.add(sanitizeField(p.hostName(), "Máy đối tác")
                        + "\t" + sanitizeField(p.address(), "")
                        + "\t" + p.port()
                        + "\t" + sanitizeField(p.lastSeen(), ""));
            }
            Files.write(storageFile, lines, StandardCharsets.UTF_8);
            BaoVeDuLieuCucBo.restrictFileToOwner(storageFile);
        } catch (IOException ignored) {
        }
    }

    private static String sanitizeField(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String cleaned = raw.replaceAll("[\\t\\r\\n]+", " ").trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }
}
