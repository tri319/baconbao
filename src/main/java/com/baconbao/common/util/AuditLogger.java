package com.baconbao.common.util;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Thread-safe RFC 4180 CSV logger storing session, permission, and file transfer audit history
 * in {@code netpulse_audit.csv}.
 */
public class AuditLogger {

    public static final String DEFAULT_FILE_NAME = "netpulse_audit.csv";
    public static final String HEADER = "Timestamp,SessionId,Role,PeerInfo,Mode,Permission,Event,Details";
    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AuditLogger SHARED_INSTANCE = new AuditLogger(Path.of(DEFAULT_FILE_NAME));

    public record AuditEntry(
            String timestamp,
            String sessionId,
            String role,
            String peerInfo,
            String mode,
            String permission,
            String event,
            String details) {
    }

    private final Path csvPath;

    public AuditLogger(Path csvPath) {
        this.csvPath = Objects.requireNonNull(csvPath, "csvPath must not be null");
    }

    public static AuditLogger shared() {
        return SHARED_INSTANCE;
    }

    public Path getCsvPath() {
        return csvPath;
    }

    /**
     * Appends an audit row safely with RFC 4180 CSV escaping.
     */
    public synchronized void log(
            String sessionId,
            String role,
            String peerInfo,
            String mode,
            String permission,
            String event,
            String details) {
        try {
            ensureHeaderExists();
            String ts = LocalDateTime.now().format(TS_FORMAT);
            String row = String.join(",",
                    escapeCsv(ts),
                    escapeCsv(sessionId),
                    escapeCsv(role),
                    escapeCsv(peerInfo),
                    escapeCsv(mode),
                    escapeCsv(permission),
                    escapeCsv(event),
                    escapeCsv(details));

            try (BufferedWriter writer = Files.newBufferedWriter(
                    csvPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND)) {
                writer.write(row);
                writer.newLine();
            }
        } catch (IOException ignored) {
        }
    }

    /**
     * Reads all logged entries from the CSV file.
     */
    public synchronized List<AuditEntry> readAll() throws IOException {
        List<AuditEntry> entries = new ArrayList<>();
        if (!Files.exists(csvPath)) {
            return entries;
        }
        String content = Files.readString(csvPath, StandardCharsets.UTF_8);
        List<List<String>> rows = parseCsvRecords(content);
        for (int i = 0; i < rows.size(); i++) {
            List<String> cols = rows.get(i);
            if (i == 0 && !cols.isEmpty() && "Timestamp".equals(cols.get(0))) {
                continue;
            }
            if (cols.size() >= 8) {
                entries.add(new AuditEntry(
                        cols.get(0),
                        cols.get(1),
                        cols.get(2),
                        cols.get(3),
                        cols.get(4),
                        cols.get(5),
                        cols.get(6),
                        cols.get(7)));
            }
        }
        return entries;
    }

    /**
     * Clears all rows while preserving the CSV header.
     */
    public synchronized void clear() throws IOException {
        Path parent = csvPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(csvPath, HEADER + System.lineSeparator(), StandardCharsets.UTF_8);
    }

    private void ensureHeaderExists() throws IOException {
        Path parent = csvPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (!Files.exists(csvPath) || Files.size(csvPath) == 0L) {
            Files.writeString(csvPath, HEADER + System.lineSeparator(), StandardCharsets.UTF_8);
        }
    }

    public static String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (!needsQuotes) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static List<List<String>> parseCsvRecords(String text) {
        List<List<String>> records = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == ',') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                } else if (ch == '\r') {
                    // Ignore CR before LF
                } else if (ch == '\n') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                    if (!(currentRow.size() == 1 && currentRow.get(0).isEmpty())) {
                        records.add(currentRow);
                    }
                    currentRow = new ArrayList<>();
                } else {
                    field.append(ch);
                }
            }
        }
        if (field.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(field.toString());
            records.add(currentRow);
        }
        return records;
    }
}
