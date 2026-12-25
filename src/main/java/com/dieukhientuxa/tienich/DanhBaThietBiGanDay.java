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
            String endpoint = (port == 443 && !address.isEmpty() && !Character.isDigit(address.charAt(0)))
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
        String safeName = (hostName == null || hostName.isBlank()) ? "Máy đối tác" : hostName.replace('\t', ' ').trim();
        String safeAddr = address.trim();
        int safePort = port <= 0 ? 9500 : port;
        String key = safeAddr.toLowerCase() + ":" + safePort;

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
        if (dbManager == null || !dbManager.isOnline()) {
            return;
        }
        try {
            List<DeviceRow> rows = dbManager.queryDevices();
            boolean changed = false;
            for (DeviceRow r : rows) {
                if (!"MAY_TINH".equalsIgnoreCase(r.deviceType()) && !"DESKTOP".equalsIgnoreCase(r.deviceType())) {
                    continue;
                }
                if (r.hostname() != null && r.hostname().equalsIgnoreCase(localHostName)) {
                    continue;
                }
                if (r.hostname() != null && (r.hostname().startsWith("TEST-")
                        || "Host-PC".equalsIgnoreCase(r.hostname())
                        || r.hostname().contains("Demo")
                        || r.hostname().contains("Tunnel Test"))) {
                    continue;
                }
                String ip = r.lastIp();
                if (ip == null || ip.isBlank() || "127.0.0.1".equals(ip) || "Internet".equalsIgnoreCase(ip)) {
                    continue;
                }
                String key = ip.toLowerCase() + ":9500";
                if (!entries.containsKey(key) && entries.size() < MAX_RECENT) {
                    entries.put(key, new RecentPeer(r.hostname(), ip, 9500, r.lastSeenAt()));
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
                String[] parts = line.split("\\t");
                if (parts.length >= 4 && entries.size() < MAX_RECENT) {
                    String name = parts[0].trim();
                    String addr = parts[1].trim();
                    int port = Integer.parseInt(parts[2].trim());
                    String seen = parts[3].trim();
                    if (!addr.isEmpty()) {
                        entries.put(addr.toLowerCase() + ":" + port, new RecentPeer(name, addr, port, seen));
                    }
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
            Files.createDirectories(storageFile.getParent());
            List<String> lines = new ArrayList<>();
            for (RecentPeer p : entries.values()) {
                lines.add(p.hostName() + "\t" + p.address() + "\t" + p.port() + "\t" + p.lastSeen());
            }
            Files.write(storageFile, lines, StandardCharsets.UTF_8);
            BaoVeDuLieuCucBo.restrictFileToOwner(storageFile);
        } catch (IOException ignored) {
        }
    }
}
