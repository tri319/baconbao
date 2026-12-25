package com.dieukhientuxa.ai;

import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.AnomalyAlertRow;
import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bộ máy phát hiện bất thường bảo mật & mạng chạy 100% cục bộ (giữ nguyên chuẩn E2EE):
 * - Kết hợp luật chấm điểm rủi ro (0..100) cho sự kiện nhật ký bảo mật / phiên / tệp tin.
 * - Kết hợp thống kê EWMA + Z-score theo thời gian thực cho độ trễ RTT và băng thông (phát hiện đột biến).
 * - Hỗ trợ tự động đề xuất hoặc kích hoạt hạ quyền về "Chỉ xem" khi rủi ro ở mức NGHIEM_TRONG (>= 85).
 */
public final class BoPhatHienBatThuongAi {

    public static final int CRITICAL_RISK_THRESHOLD = 85;
    private static final int MAX_MEMORY_ALERTS = 150;
    private static final long RULE_COOLDOWN_MS = 20_000L;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern IPV4_PATTERN = Pattern.compile("((?:\\d{1,3}\\.){3}\\d{1,3})");

    public enum Severity {
        THAP("Thấp"),
        TRUNG_BINH("Trung bình"),
        CAO("Cao"),
        NGHIEM_TRONG("Nghiêm trọng");

        private final String displayName;

        Severity(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }

        public static Severity fromCode(String code) {
            if (code == null) {
                return THAP;
            }
            return switch (code.toUpperCase(Locale.ROOT)) {
                case "NGHIEM_TRONG" -> NGHIEM_TRONG;
                case "CAO" -> CAO;
                case "TRUNG_BINH" -> TRUNG_BINH;
                default -> THAP;
            };
        }
    }

    public record AnomalyAlert(
            long dbAlertId,
            String time,
            String alertType,
            Severity severity,
            int riskScore,
            String source,
            String description,
            String autoAction,
            boolean resolved
    ) {
    }

    private static final class EwmaTracker {
        private int count = 0;
        private double mean = 0.0;
        private double variance = 0.0;
        private static final double ALPHA = 0.15;

        double updateAndZScore(double value) {
            count++;
            if (count == 1) {
                mean = value;
                variance = 0.0;
                return 0.0;
            }
            double diff = value - mean;
            double std = Math.sqrt(Math.max(variance, 1e-6));
            double z = (count >= 10) ? (diff / std) : 0.0;
            mean = mean + ALPHA * diff;
            variance = (1.0 - ALPHA) * (variance + ALPHA * diff * diff);
            return z;
        }

        int getCount() {
            return count;
        }

        double getMean() {
            return mean;
        }
    }

    private final QuanLyCsdlSql dbManager;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-AI-Anomaly");
        t.setDaemon(true);
        return t;
    });

    private final List<AnomalyAlert> alerts = new ArrayList<>();
    private final Map<String, Integer> failedPinByPeer = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAlertTimestamp = new ConcurrentHashMap<>();
    private final Set<String> knownIps = ConcurrentHashMap.newKeySet();

    private final EwmaTracker rttTracker = new EwmaTracker();
    private final EwmaTracker kbpsTracker = new EwmaTracker();

    private volatile int currentRiskScore = 0;
    private volatile boolean autoProtectViewOnly = true;
    private volatile long lastDecayMs = System.currentTimeMillis();
    private volatile Consumer<AnomalyAlert> onAlertCreated;
    private volatile Consumer<AnomalyAlert> onCriticalProtectionTrigger;

    public BoPhatHienBatThuongAi(QuanLyCsdlSql dbManager) {
        this.dbManager = dbManager;
        this.knownIps.add("127.0.0.1");
        this.knownIps.add("localhost");
    }

    public void setOnAlertCreated(Consumer<AnomalyAlert> listener) {
        this.onAlertCreated = listener;
    }

    public void setOnCriticalProtectionTrigger(Consumer<AnomalyAlert> listener) {
        this.onCriticalProtectionTrigger = listener;
    }

    public boolean isAutoProtectViewOnly() {
        return autoProtectViewOnly;
    }

    public void setAutoProtectViewOnly(boolean enabled) {
        this.autoProtectViewOnly = enabled;
    }

    public int getCurrentRiskScore() {
        decayRiskScoreIfNeeded();
        return currentRiskScore;
    }

    public int getTelemetrySampleCount() {
        return rttTracker.getCount();
    }

    public double getBaselineRttMs() {
        return rttTracker.getMean();
    }

    public double getBaselineKbps() {
        return kbpsTracker.getMean();
    }

    public synchronized List<AnomalyAlert> snapshotAlerts() {
        return new ArrayList<>(alerts);
    }

    public synchronized int countUnresolved() {
        int count = 0;
        for (AnomalyAlert a : alerts) {
            if (!a.resolved()) {
                count++;
            }
        }
        return count;
    }

    public void registerKnownIp(String ip) {
        if (ip != null && !ip.isBlank()) {
            knownIps.add(ip.trim());
        }
    }

    public synchronized void replaceWithDbAlerts(List<AnomalyAlertRow> rows) {
        alerts.clear();
        int maxActive = 0;
        for (AnomalyAlertRow r : rows) {
            Severity sev = Severity.fromCode(r.severity());
            String t = r.createdAt().length() >= 19 ? r.createdAt().substring(11, 19) : r.createdAt();
            alerts.add(new AnomalyAlert(
                    r.alertId(), t, r.alertType(), sev, r.riskScore(),
                    r.source(), r.description(), r.autoAction(), r.resolved()
            ));
            if (!r.resolved() && r.riskScore() > maxActive) {
                maxActive = r.riskScore();
            }
        }
        if (maxActive > currentRiskScore) {
            currentRiskScore = Math.min(100, maxActive);
        }
    }

    public synchronized void markResolvedLocal(long dbAlertId, int listIndex) {
        for (int i = 0; i < alerts.size(); i++) {
            AnomalyAlert a = alerts.get(i);
            if ((dbAlertId > 0 && a.dbAlertId() == dbAlertId) || (dbAlertId <= 0 && i == listIndex)) {
                alerts.set(i, new AnomalyAlert(
                        a.dbAlertId(), a.time(), a.alertType(), a.severity(), a.riskScore(),
                        a.source(), a.description(), a.autoAction(), true
                ));
                break;
            }
        }
        if (countUnresolved() == 0) {
            currentRiskScore = 0;
        }
    }

    /**
     * Phân tích một sự kiện nhật ký theo thời gian thực.
     */
    public AnomalyAlert analyzeAuditEntry(KhoNhatKyHeThong.LogEntry entry) {
        if (entry == null) {
            return null;
        }
        String cat = entry.category() == null ? "" : entry.category().trim();
        String peer = entry.peer() == null ? "-" : entry.peer().trim();
        String msg = entry.message() == null ? "" : entry.message().trim();
        String lowerCat = cat.toLowerCase(Locale.ROOT);
        String lowerMsg = msg.toLowerCase(Locale.ROOT);

        // 1. Dò mã PIN / bị tạm khóa
        if ("auth_fail".equals(lowerCat) || lowerCat.contains("từ chối đt") || lowerMsg.contains("sai mã pin")) {
            int fails = failedPinByPeer.merge(peer, 1, Integer::sum);
            boolean locked = lowerMsg.contains("tạm khóa") || fails >= 5;
            if (locked) {
                return emitAlert(
                        "DO_MA_PIN", Severity.NGHIEM_TRONG, 95, peer,
                        "Phát hiện dấu hiệu dò mã PIN từ " + peer + " (" + fails + " lần sai). " + msg,
                        autoProtectViewOnly ? "Đã tạm khóa IP & kích hoạt bảo vệ" : "Khuyến nghị đổi mã PIN ngay",
                        true
                );
            }
            if (fails >= 3) {
                return emitAlert(
                        "DO_MA_PIN", Severity.CAO, Math.min(90, 65 + fails * 5), peer,
                        "Địa chỉ " + peer + " đã nhập sai mã PIN " + fails + " lần liên tiếp.",
                        "Theo dõi chặt chẽ / chuẩn bị đổi PIN",
                        false
                );
            }
            return emitAlert(
                    "SAI_MA_PIN", Severity.TRUNG_BINH, 45, peer,
                    "Kết nối bị từ chối do sai mã PIN từ " + peer + " (lần " + fails + ").",
                    "",
                    false
            );
        }

        // 2. Sự kiện bảo mật nghiêm trọng (hạ cấp E2EE, tạm khóa đăng nhập, hủy OTP)
        if (lowerCat.contains("bảo mật")) {
            if (lowerMsg.contains("ecdh") || lowerMsg.contains("mã hóa")) {
                return emitAlert(
                        "CHUA_MA_HOA", Severity.NGHIEM_TRONG, 90, peer,
                        "Chặn nỗ lực kết nối không mã hóa E2EE: " + msg,
                        "Đã từ chối kết nối",
                        false
                );
            }
            if (lowerMsg.contains("tạm khóa") || lowerMsg.contains("hủy")) {
                return emitAlert(
                        "KHOA_TAI_KHOAN", Severity.CAO, 80, peer,
                        msg,
                        "Đã kích hoạt khóa bảo vệ tạm thời",
                        false
                );
            }
        }

        // 3. Lỗi toàn vẹn tệp tin (SHA-256)
        if (lowerCat.contains("lỗi tệp") || lowerMsg.contains("sha-256 không khớp") || lowerMsg.contains("hỏng")) {
            return emitAlert(
                    "THIEU_TOAN_VEN_TEP", Severity.CAO, 80, peer,
                    "Lỗi kiểm tra toàn vẹn tệp tin: " + msg,
                    "Khuyến nghị hủy tệp nhận và gửi lại",
                    false
            );
        }

        // 4. Kết nối mới từ IP lạ & kết nối ngoài giờ hành chính (22:00 - 06:00)
        if (lowerCat.equals("kết nối") || lowerCat.equals("đã kết nối")) {
            failedPinByPeer.remove(peer);
            String ip = extractIp(peer);
            if (!ip.isEmpty() && !knownIps.contains(ip)) {
                knownIps.add(ip);
                emitAlert(
                        "IP_LA", Severity.TRUNG_BINH, 50, ip,
                        "Phát hiện kết nối từ địa chỉ IP mới chưa từng ghi nhận: " + ip + " (" + peer + ").",
                        "Xác nhận thiết bị hợp lệ",
                        false
                );
            }
            int hour = LocalDateTime.now().getHour();
            if (hour >= 22 || hour < 6) {
                return emitAlert(
                        "KET_NOI_NGOAI_GIO", Severity.TRUNG_BINH, 45, peer,
                        "Phiên điều khiển từ xa được mở ngoài giờ hành chính (" + entry.time() + ") với " + peer + ".",
                        "Kiểm tra xác thực chủ máy",
                        false
                );
            }
        }

        return null;
    }

    /**
     * Phân tích tệp truyền tải để phát hiện dung lượng lớn bất thường hoặc lỗi SHA-256.
     */
    public AnomalyAlert analyzeFileTransfer(String peer, String fileName, long bytes, boolean verified) {
        if (!verified) {
            return emitAlert(
                    "THIEU_TOAN_VEN_TEP", Severity.CAO, 85, peer,
                    "Tệp \"" + fileName + "\" không khớp mã băm SHA-256 sau khi truyền.",
                    "Đã gắn cờ rủi ro toàn vẹn",
                    true
            );
        }
        if (bytes >= 50L * 1024 * 1024) {
            long mb = bytes / (1024 * 1024);
            return emitAlert(
                    "TRUYEN_TEP_LON", Severity.TRUNG_BINH, 55, peer,
                    "Phát hiện truyền tệp dung lượng lớn bất thường: \"" + fileName + "\" (" + mb + " MB).",
                    "Lưu vết kiểm toán trong LichSuTruyenTep",
                    false
            );
        }
        return null;
    }

    /**
     * Phân tích mẫu băng thông & RTT theo mô hình EWMA + Z-score thời gian thực.
     */
    public AnomalyAlert analyzeTelemetrySample(ThongKeLuong stats, String peer) {
        if (stats == null || stats.fps() <= 0.1) {
            return null;
        }
        double rtt = stats.rttMs();
        double kbps = stats.throughputKbps();

        if (rtt > 0.0) {
            double zRtt = rttTracker.updateAndZScore(rtt);
            if (rttTracker.getCount() >= 10 && zRtt >= 3.0 && rtt >= 180.0) {
                return emitAlert(
                        "BIEN_DONG_MANG_RTT",
                        rtt >= 400.0 ? Severity.CAO : Severity.TRUNG_BINH,
                        rtt >= 400.0 ? 70 : 48,
                        peer == null || peer.isBlank() ? "Mạng phiên" : peer,
                        String.format(Locale.ROOT,
                                "Độ trễ RTT tăng đột biến: %.0f ms (nền TB: %.0f ms, Z=%.1f). Có thể nghẽn mạng hoặc đường truyền chập chờn.",
                                rtt, rttTracker.getMean(), zRtt),
                        "Khuyến nghị giảm chất lượng hình ảnh / FPS",
                        false
                );
            }
        }
        if (kbps > 0.0) {
            double zBw = kbpsTracker.updateAndZScore(kbps);
            if (kbpsTracker.getCount() >= 10 && zBw >= 3.5 && kbps >= 2500.0) {
                return emitAlert(
                        "DOT_BIEN_BANG_THONG",
                        Severity.THAP,
                        35,
                        peer == null || peer.isBlank() ? "Mạng phiên" : peer,
                        String.format(Locale.ROOT,
                                "Lưu lượng truyền tải tăng vọt: %.0f KB/s (nền TB: %.0f KB/s, Z=%.1f).",
                                kbps, kbpsTracker.getMean(), zBw),
                        "Đang giám sát luồng",
                        false
                );
            }
        }
        return null;
    }

    /**
     * Quét lại các dòng nhật ký gần đây từ bảng dbo.NhatKyHeThong để tổng hợp cảnh báo lịch sử.
     */
    public int scanHistoricalAuditLines(List<String> tabSeparatedRows) {
        int found = 0;
        for (String line : tabSeparatedRows) {
            String[] parts = line.split("\\t", 4);
            if (parts.length < 4) {
                continue;
            }
            String fullTs = parts[0];
            String cat = parts[1];
            String peer = parts[2];
            String msg = parts[3];
            String timeOnly = fullTs.length() >= 19 ? fullTs.substring(11, 19) : fullTs;
            String lc = cat.toLowerCase(Locale.ROOT);
            String lm = msg.toLowerCase(Locale.ROOT);
            if (lc.equals("auth_fail") || lm.contains("sai mã pin") || lm.contains("tạm khóa") || lc.contains("lỗi tệp")) {
                Severity sev = lm.contains("tạm khóa") ? Severity.CAO : Severity.TRUNG_BINH;
                int score = sev == Severity.CAO ? 75 : 50;
                if (emitAlertInternal("QUAT_LICH_SU_BAO_MAT", sev, score, peer,
                        "[" + timeOnly + "] " + cat + ": " + msg, "Phát hiện khi quét lịch sử SQL", false, false) != null) {
                    found++;
                }
            }
        }
        return found;
    }

    private AnomalyAlert emitAlert(
            String type, Severity severity, int score, String source,
            String description, String autoAction, boolean allowProtection) {
        return emitAlertInternal(type, severity, score, source, description, autoAction, allowProtection, true);
    }

    private AnomalyAlert emitAlertInternal(
            String type, Severity severity, int score, String source,
            String description, String autoAction, boolean allowProtection, boolean persistToDb) {
        String cooldownKey = type + "|" + source;
        long now = System.currentTimeMillis();
        Long prev = lastAlertTimestamp.get(cooldownKey);
        if (persistToDb && prev != null && (now - prev) < RULE_COOLDOWN_MS) {
            return null;
        }
        lastAlertTimestamp.put(cooldownKey, now);

        String timeStr = LocalDateTime.now().format(TIME_FMT);
        AnomalyAlert alert = new AnomalyAlert(-1L, timeStr, type, severity, Math.min(100, Math.max(0, score)),
                source, description, autoAction, false);

        synchronized (this) {
            alerts.add(0, alert);
            while (alerts.size() > MAX_MEMORY_ALERTS) {
                alerts.remove(alerts.size() - 1);
            }
            currentRiskScore = Math.max(currentRiskScore, alert.riskScore());
            lastDecayMs = now;
        }

        if (persistToDb && dbManager != null && dbManager.isOnline()) {
            final AnomalyAlert captured = alert;
            worker.execute(() -> {
                long dbId = dbManager.recordAnomalyAlertSync(
                        null, captured.alertType(), captured.severity().name(),
                        captured.riskScore(), captured.source(), captured.description(), captured.autoAction());
                if (dbId > 0) {
                    updateAlertDbId(captured, dbId);
                }
            });
        }

        Consumer<AnomalyAlert> created = this.onAlertCreated;
        if (created != null) {
            created.accept(alert);
        }
        if (allowProtection && autoProtectViewOnly && alert.riskScore() >= CRITICAL_RISK_THRESHOLD) {
            Consumer<AnomalyAlert> protect = this.onCriticalProtectionTrigger;
            if (protect != null) {
                protect.accept(alert);
            }
        }
        return alert;
    }

    private synchronized void updateAlertDbId(AnomalyAlert target, long dbId) {
        for (int i = 0; i < alerts.size(); i++) {
            AnomalyAlert a = alerts.get(i);
            if (a == target) {
                alerts.set(i, new AnomalyAlert(
                        dbId, a.time(), a.alertType(), a.severity(), a.riskScore(),
                        a.source(), a.description(), a.autoAction(), a.resolved()
                ));
                break;
            }
        }
    }

    private void decayRiskScoreIfNeeded() {
        long now = System.currentTimeMillis();
        long elapsedSec = (now - lastDecayMs) / 1000L;
        if (elapsedSec >= 30L && currentRiskScore > 0) {
            int drop = (int) (elapsedSec / 30L) * 5;
            currentRiskScore = Math.max(0, currentRiskScore - drop);
            lastDecayMs = now;
        }
    }

    private static String extractIp(String text) {
        if (text == null) {
            return "";
        }
        Matcher m = IPV4_PATTERN.matcher(text);
        return m.find() ? m.group(1) : "";
    }

    public List<AnomalyAlert> copyUnresolvedSorted() {
        synchronized (this) {
            List<AnomalyAlert> out = new ArrayList<>();
            for (AnomalyAlert a : alerts) {
                if (!a.resolved()) {
                    out.add(a);
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    public void shutdown() {
        worker.shutdownNow();
    }
}
