package com.dieukhientuxa.tienich;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Thread-safe session audit log with live UI subscription and Excel-compatible UTF-8 BOM CSV export.
 */
public final class KhoNhatKyHeThong {

    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter FULL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record LogEntry(
            String time,
            String fullTimestamp,
            String category,
            String peer,
            String message
    ) {
    }

    private final List<LogEntry> entries = new ArrayList<>();
    private final List<Consumer<LogEntry>> listeners = new CopyOnWriteArrayList<>();

    public synchronized void log(String category, String peer, String message) {
        LocalDateTime now = LocalDateTime.now();
        LogEntry entry = new LogEntry(
                now.format(DISPLAY_TIME),
                now.format(FULL_TIME),
                category == null ? "INFO" : category,
                (peer == null || peer.isBlank()) ? "-" : peer,
                message == null ? "" : message
        );
        entries.add(entry);
        for (Consumer<LogEntry> listener : listeners) {
            listener.accept(entry);
        }
    }

    public synchronized List<LogEntry> snapshot() {
        return new ArrayList<>(entries);
    }

    public synchronized void clear() {
        entries.clear();
    }

    public void addListener(Consumer<LogEntry> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public synchronized void exportCsv(Path targetFile) throws IOException {
        try (PrintWriter out = new PrintWriter(new BufferedWriter(
                new OutputStreamWriter(Files.newOutputStream(targetFile), StandardCharsets.UTF_8)))) {
            // Write UTF-8 BOM so Microsoft Excel renders Vietnamese characters accurately
            out.write('\uFEFF');
            out.println("ThoiGian,PhanLoai,DoiTac,NoiDung");
            for (LogEntry e : entries) {
                out.printf("%s,%s,%s,%s%n",
                        escapeCsv(e.fullTimestamp()),
                        escapeCsv(e.category()),
                        escapeCsv(e.peer()),
                        escapeCsv(e.message()));
            }
        }
    }

    private static String escapeCsv(String field) {
        if (field == null) {
            return "";
        }
        String safe = field;
        // Chống CSV Formula Injection khi mở tệp nhật ký bằng Microsoft Excel
        if (!safe.isEmpty()) {
            char first = safe.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                safe = "'" + safe;
            }
        }
        if (safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r")) {
            return "\"" + safe.replace("\"", "\"\"") + "\"";
        }
        return safe;
    }
}
