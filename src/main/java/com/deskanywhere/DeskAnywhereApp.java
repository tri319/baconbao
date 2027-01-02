package com.deskanywhere;

import com.deskanywhere.ui.DeskAnywhereFrame;
import com.deskanywhere.ui.UiTheme;
import javax.swing.SwingUtilities;

/**
 * Main entry point for DeskAnywhere — Đề tài số 7:
 * Remote Control Application Over the Network (TCP Socket/IP + UDP Socket).
 */
public final class DeskAnywhereApp {

    private DeskAnywhereApp() {
    }

    public static void main(String[] args) {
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
            UiTheme.installGlobalDefaults();
            DeskAnywhereFrame frame = new DeskAnywhereFrame();
            frame.setVisible(true);
            if (startPort != null) {
                frame.autoStartHost(startPort);
            }
        });
    }
}
