package com.dieukhientuxa;

import com.dieukhientuxa.giaodien.CuaSoChinh;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import javax.swing.SwingUtilities;

/**
 * Main entry point for DieuKhienTuXa — Đề tài số 7:
 * Remote Control Application Over the Network (TCP Socket/IP + UDP Socket).
 */
public final class UngDungChinh {

    private static final DateTimeFormatter CRASH_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private UngDungChinh() {
    }

    public static void main(String[] args) {
        installCrashLogger();
        System.setProperty("java.net.preferIPv4Stack", "true");
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");

        Integer autoHostPort = null;
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if ("--autostart-host".equalsIgnoreCase(args[i])) {
                    int p = 9500;
                    if (i + 1 < args.length) {
                        try {
                            p = Integer.parseInt(args[++i]);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    autoHostPort = p;
                }
            }
        }

        final Integer startPort = autoHostPort;
        SwingUtilities.invokeLater(() -> {
            ChuDeGiaoDien.installGlobalDefaults();
            CuaSoChinh frame = new CuaSoChinh(startPort == null);
            frame.setVisible(true);
            if (startPort != null) {
                frame.autoStartHost(startPort);
            }
        });
    }

    private static void installCrashLogger() {
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            try {
                Path dir = Path.of(System.getProperty("user.home", "."), ".dieukhientuxa");
                Files.createDirectories(dir);
                Path logFile = dir.resolve("crash.log");
                StringWriter sw = new StringWriter();
                ex.printStackTrace(new PrintWriter(sw));
                String entry = "[" + LocalDateTime.now().format(CRASH_TIME_FMT) + "] Thread="
                        + (thread != null ? thread.getName() : "unknown") + "\n" + sw + "\n";
                Files.writeString(logFile, entry, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (Throwable ignored) {
            }
        });
    }
}
