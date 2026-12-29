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
        private final double minStd;
        private int count = 0;
        private double mean = 0.0;
        private double variance = 0.0;
        private static final double ALPHA = 0.15;

        EwmaTracker(double minStd) {
            this.minStd = minStd;
        }

        synchronized void reset() {
            count = 0;
            mean = 0.0;
            variance = 0.0;
        }

        synchronized double updateAndZScore(double value) {
            count++;
            if (count == 1) {
                mean = value;
                variance = 0.0;
                return 0.0;
            }
            double diff = value - mean;
            double std = Math.max(minStd, Math.sqrt(Math.max(variance, 0.0)));
            double z = (count >= 10) ? (diff / std) : 0.0;
            // Không để các mẫu đột biến cực lớn làm nhiễu nền bình thường
            if (count < 10 || Math.abs(z) < 4.0) {
                mean = mean + ALPHA * diff;
                variance = (1.0 - ALPHA) * (variance + ALPHA * diff * diff);
            }
            return z;
        }

        synchronized int getCount() {
            return count;
        }

        synchronized double getMean() {
            return mean;
        }
    }

    private static final class AlertSlot {
        volatile AnomalyAlert alert;
        volatile boolean pendingDbResolve;

        AlertSlot(AnomalyAlert alert) {
            this.alert = alert;
        }
    }

    private final QuanLyCsdlSql dbManager;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-AI-Anomaly");
        t.setDaemon(true);
        return t;
    });

    private final List<AlertSlot> slots = new ArrayList<>();
    private final Map<String, Integer> failedPinByPeer = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAlertTimestamp = new ConcurrentHashMap<>();
    private final Set<String> knownIps = ConcurrentHashMap.newKeySet();

    private final EwmaTracker rttTracker = new EwmaTracker(15.0);
    private final EwmaTracker kbpsTracker = new EwmaTracker(150.0);
    private volatile String lastTelemetryPeer = "";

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

    public synchronized int getCurrentRiskScore() {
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
        List<AnomalyAlert> out = new ArrayList<>(slots.size());
        for (AlertSlot s : slots) {
            out.add(s.alert);
        }
        return out;
    }

    public synchronized int countUnresolved() {
        int count = 0;
        for (AlertSlot s : slots) {
            if (!s.alert.resolved()) {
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
        // Giữ lại các cảnh báo chỉ nằm trong bộ nhớ (kết quả Quét lịch sử SQL hoặc đang ghi DB)
        List<AlertSlot> memOnly = new ArrayList<>();
        Set<String> dbKeys = new java.util.HashSet<>();
        for (AnomalyAlertRow r : rows) {
            dbKeys.add(r.alertType() + "|" + r.source() + "|" + r.description());
        }
        for (AlertSlot s : slots) {
            AnomalyAlert a = s.alert;
            if (a.dbAlertId() <= 0 && !dbKeys.contains(a.alertType() + "|" + a.source() + "|" + a.description())) {
                memOnly.add(s);
            }
        }

        slots.clear();
        slots.addAll(memOnly);
        for (AnomalyAlertRow r : rows) {
            Severity sev = Severity.fromCode(r.severity());
            String t = r.createdAt().length() >= 19 ? r.createdAt().substring(11, 19) : r.createdAt();
            slots.add(new AlertSlot(new AnomalyAlert(
                    r.alertId(), t, r.alertType(), sev, r.riskScore(),
                    r.source(), r.description(), r.autoAction(), r.resolved()
            )));
        }
        while (slots.size() > MAX_MEMORY_ALERTS) {
            slots.remove(slots.size() - 1);
        }
        recomputeActiveRiskScoreLocked();
        lastDecayMs = System.currentTimeMillis();
    }

    /**
     * Đánh dấu đã xử lý cả trong bộ nhớ lẫn đồng bộ SQL Server (an toàn ngay cả khi bản ghi SQL vừa chèn bất đồng bộ).
     */
    public void markResolved(AnomalyAlert target) {
        if (target == null) {
            return;
        }
        long dbIdToPersist = -1L;
        synchronized (this) {
            AlertSlot matched = findMatchingSlotLocked(target);
            if (matched != null) {
                AnomalyAlert cur = matched.alert;
                matched.alert = new AnomalyAlert(
                        cur.dbAlertId(), cur.time(), cur.alertType(), cur.severity(), cur.riskScore(),
                        cur.source(), cur.description(), cur.autoAction(), true
                );
                if (cur.dbAlertId() > 0) {
                    dbIdToPersist = cur.dbAlertId();
                } else {
                    matched.pendingDbResolve = true;
                }
            } else if (target.dbAlertId() > 0) {
                dbIdToPersist = target.dbAlertId();
            }
            recomputeActiveRiskScoreLocked();
        }
        if (dbIdToPersist > 0 && dbManager != null && dbManager.isOnline()) {
            final long idFinal = dbIdToPersist;
            submitWorker(() -> dbManager.markAnomalyAlertResolved(idFinal, true));
        }
    }

    public void markResolvedLocal(AnomalyAlert target) {
        markResolved(target);
    }

    public synchronized void markResolvedLocal(long dbAlertId, int listIndex) {
        for (int i = 0; i < slots.size(); i++) {
            AnomalyAlert a = slots.get(i).alert;
            if ((dbAlertId > 0 && a.dbAlertId() == dbAlertId) || (dbAlertId <= 0 && i == listIndex)) {
                slots.get(i).alert = new AnomalyAlert(
                        a.dbAlertId(), a.time(), a.alertType(), a.severity(), a.riskScore(),
                        a.source(), a.description(), a.autoAction(), true
                );
                if (a.dbAlertId() <= 0) {
                    slots.get(i).pendingDbResolve = true;
                }
                break;
            }
        }
        recomputeActiveRiskScoreLocked();
    }

    private AlertSlot findMatchingSlotLocked(AnomalyAlert target) {
        for (AlertSlot s : slots) {
            AnomalyAlert a = s.alert;
            if (target.dbAlertId() > 0 && a.dbAlertId() == target.dbAlertId()) {
                return s;
            }
            if (a.equals(target)) {
                return s;
            }
        }
        // Fallback khớp theo nội dung nếu dbAlertId đã được cập nhật bất đồng bộ sau khi bảng UI render
        for (AlertSlot s : slots) {
            AnomalyAlert a = s.alert;
            if (a.time().equals(target.time())
                    && a.alertType().equals(target.alertType())
                    && a.source().equals(target.source())
                    && a.description().equals(target.description())) {
                return s;
            }
        }
        return null;
    }

    private void recomputeActiveRiskScoreLocked() {
        int maxActive = 0;
        for (AlertSlot s : slots) {
            if (!s.alert.resolved() && s.alert.riskScore() > maxActive) {
                maxActive = s.alert.riskScore();
            }
        }
        currentRiskScore = Math.min(100, maxActive);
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
        String ipKey = extractIp(peer);
        String normalizedPeerKey = ipKey.isEmpty() ? peer : ipKey;

        // 1. Dò mã PIN / bị tạm khóa hoặc tạm chặn
        if ("auth_fail".equals(lowerCat)
                || lowerCat.contains("từ chối đt")
                || lowerMsg.contains("sai mã pin")
                || lowerMsg.contains("tạm chặn")) {
            int fails = failedPinByPeer.merge(normalizedPeerKey, 1, Integer::sum);
            boolean locked = lowerMsg.contains("tạm khóa") || lowerMsg.contains("tạm chặn") || fails >= 5;
            if (locked) {
                return emitAlert(
                        "DO_MA_PIN", Severity.NGHIEM_TRONG, 95, normalizedPeerKey,
                        "Phát hiện dấu hiệu dò mã PIN từ " + normalizedPeerKey + " (" + fails + " lần sai). " + msg,
                        autoProtectViewOnly ? "Đã tạm khóa IP & kích hoạt bảo vệ" : "Khuyến nghị đổi mã PIN ngay",
                        true
                );
            }
            if (fails >= 3) {
                return emitAlert(
                        "DO_MA_PIN", Severity.CAO, Math.min(84, 65 + fails * 4), normalizedPeerKey,
                        "Địa chỉ " + normalizedPeerKey + " đã nhập sai mã PIN " + fails + " lần liên tiếp.",
                        "Theo dõi chặt chẽ / chuẩn bị đổi PIN",
                        false
                );
            }
            return emitAlert(
                    "SAI_MA_PIN", Severity.TRUNG_BINH, 45, normalizedPeerKey,
                    "Kết nối bị từ chối do sai mã PIN từ " + normalizedPeerKey + " (lần " + fails + ").",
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
            if (lowerMsg.contains("tạm khóa") || lowerMsg.contains("tạm chặn") || lowerMsg.contains("hủy")) {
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

        // 4. Kết nối mới từ IP lạ & kết nối ngoài giờ hành chính (22:00 - 06:00) — áp dụng cả PC và Điện thoại
        if (lowerCat.equals("kết nối") || lowerCat.equals("đã kết nối") || lowerCat.equals("điện thoại kết nối")) {
            failedPinByPeer.remove(normalizedPeerKey);
            if (!ipKey.isEmpty() && !knownIps.contains(ipKey)) {
                knownIps.add(ipKey);
                emitAlert(
                        "IP_LA", Severity.TRUNG_BINH, 50, ipKey,
                        "Phát hiện kết nối từ địa chỉ IP mới chưa từng ghi nhận: " + ipKey + " (" + peer + ").",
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
        String safePeer = (peer == null || peer.isBlank()) ? "Mạng phiên" : peer.trim();
        if (!safePeer.equals(this.lastTelemetryPeer)) {
            this.lastTelemetryPeer = safePeer;
            rttTracker.reset();
            kbpsTracker.reset();
        }
        double rtt = stats.rttMs();
        double kbps = stats.throughputKbps();

        if (rtt > 0.0) {
            double baselineRtt = rttTracker.getMean();
            double zRtt = rttTracker.updateAndZScore(rtt);
            if (rttTracker.getCount() >= 10 && zRtt >= 3.0 && rtt >= 180.0 && rtt >= baselineRtt * 1.6) {
                return emitAlert(
                        "BIEN_DONG_MANG_RTT",
                        rtt >= 400.0 ? Severity.CAO : Severity.TRUNG_BINH,
                        rtt >= 400.0 ? 70 : 48,
                        safePeer,
                        String.format(Locale.ROOT,
                                "Độ trễ RTT tăng đột biến: %.0f ms (nền TB: %.0f ms, Z=%.1f). Có thể nghẽn mạng hoặc đường truyền chập chờn.",
                                rtt, baselineRtt, zRtt),
                        "Khuyến nghị kiểm tra đường truyền mạng hoặc dùng mạng dây/LAN ổn định",
                        false
                );
            }
        }
        if (kbps > 0.0) {
            double baselineBw = kbpsTracker.getMean();
            double zBw = kbpsTracker.updateAndZScore(kbps);
            if (kbpsTracker.getCount() >= 10 && zBw >= 3.5 && kbps >= 2500.0 && kbps >= baselineBw * 1.6) {
                return emitAlert(
                        "DOT_BIEN_BANG_THONG",
                        Severity.THAP,
                        35,
                        safePeer,
                        String.format(Locale.ROOT,
                                "Lưu lượng truyền tải tăng vọt: %.0f KB/s (nền TB: %.0f KB/s, Z=%.1f).",
                                kbps, baselineBw, zBw),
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
        Set<String> existingDescs = new java.util.HashSet<>();
        synchronized (this) {
            for (AlertSlot s : slots) {
                existingDescs.add(s.alert.description());
            }
        }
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
                String desc = "[" + timeOnly + "] " + cat + ": " + msg;
                if (!existingDescs.add(desc)) {
                    continue;
                }
                Severity sev = lm.contains("tạm khóa") ? Severity.CAO : Severity.TRUNG_BINH;
                int score = sev == Severity.CAO ? 75 : 50;
                if (emitAlertInternal("QUET_LICH_SU_BAO_MAT", sev, score, peer,
                        desc, "Phát hiện khi quét lịch sử SQL", false, false) != null) {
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
        // Bao gồm mức độ nghiêm trọng trong khóa cooldown để mức NGHIEM_TRONG không bị chặn bởi cảnh báo CAO trước đó
        String cooldownKey = type + "|" + severity.name() + "|" + source;
        long now = System.currentTimeMillis();
        Long prev = lastAlertTimestamp.get(cooldownKey);
        if (persistToDb && severity != Severity.NGHIEM_TRONG && prev != null && (now - prev) < RULE_COOLDOWN_MS) {
            return null;
        }
        if (persistToDb && severity == Severity.NGHIEM_TRONG && prev != null && (now - prev) < 3_000L) {
            return null;
        }
        lastAlertTimestamp.put(cooldownKey, now);

        String timeStr = LocalDateTime.now().format(TIME_FMT);
        AnomalyAlert alert = new AnomalyAlert(-1L, timeStr, type, severity, Math.min(100, Math.max(0, score)),
                source, description, autoAction, false);
        AlertSlot slot = new AlertSlot(alert);

        synchronized (this) {
            slots.add(0, slot);
            while (slots.size() > MAX_MEMORY_ALERTS) {
                slots.remove(slots.size() - 1);
            }
            currentRiskScore = Math.max(currentRiskScore, alert.riskScore());
            lastDecayMs = now;
        }

        if (persistToDb && dbManager != null && dbManager.isOnline()) {
            submitWorker(() -> {
                long dbId = dbManager.recordAnomalyAlertSync(
                        null, alert.alertType(), alert.severity().name(),
                        alert.riskScore(), alert.source(), alert.description(), alert.autoAction());
                if (dbId > 0) {
                    boolean needResolveInDb = updateSlotDbId(slot, dbId);
                    if (needResolveInDb) {
                        dbManager.markAnomalyAlertResolved(dbId, true);
                    }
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

    private synchronized boolean updateSlotDbId(AlertSlot slot, long dbId) {
        AnomalyAlert cur = slot.alert;
        slot.alert = new AnomalyAlert(
                dbId, cur.time(), cur.alertType(), cur.severity(), cur.riskScore(),
                cur.source(), cur.description(), cur.autoAction(), cur.resolved()
        );
        boolean shouldResolve = slot.pendingDbResolve || cur.resolved();
        slot.pendingDbResolve = false;
        return shouldResolve;
    }

    private void submitWorker(Runnable task) {
        if (!worker.isShutdown()) {
            try {
                worker.execute(task);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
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
            for (AlertSlot s : slots) {
                if (!s.alert.resolved()) {
                    out.add(s.alert);
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    public void shutdown() {
        worker.shutdownNow();
    }
}
