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

    private static final int MAX_ENTRIES = 2000;
    private final Object entriesLock = new Object();
    private final List<LogEntry> entries = new ArrayList<>();
    private final List<Consumer<LogEntry>> listeners = new CopyOnWriteArrayList<>();

    public void log(String category, String peer, String message) {
        LocalDateTime now = LocalDateTime.now();
        LogEntry entry = new LogEntry(
                now.format(DISPLAY_TIME),
                now.format(FULL_TIME),
                category == null ? "INFO" : category,
                (peer == null || peer.isBlank()) ? "-" : peer,
                message == null ? "" : message
        );
        synchronized (entriesLock) {
            entries.add(entry);
            while (entries.size() > MAX_ENTRIES) {
                entries.remove(0);
            }
        }
        for (Consumer<LogEntry> listener : listeners) {
            try {
                listener.accept(entry);
            } catch (Exception ignored) {
            }
        }
    }

    public List<LogEntry> snapshot() {
        synchronized (entriesLock) {
            return new ArrayList<>(entries);
        }
    }

    public void clear() {
        synchronized (entriesLock) {
            entries.clear();
        }
    }

    public void addListener(Consumer<LogEntry> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void exportCsv(Path targetFile) throws IOException {
        List<LogEntry> copy = snapshot();
        try (BufferedWriter out = new BufferedWriter(
                new OutputStreamWriter(Files.newOutputStream(targetFile), StandardCharsets.UTF_8))) {
            // Write UTF-8 BOM so Microsoft Excel renders Vietnamese characters accurately
            out.write('\uFEFF');
            out.write("ThoiGian,PhanLoai,DoiTac,NoiDung");
            out.newLine();
            for (LogEntry e : copy) {
                out.write(escapeCsv(e.fullTimestamp()));
                out.write(',');
                out.write(escapeCsv(e.category()));
                out.write(',');
                out.write(escapeCsv(e.peer()));
                out.write(',');
                out.write(escapeCsv(e.message()));
                out.newLine();
            }
            out.flush();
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
