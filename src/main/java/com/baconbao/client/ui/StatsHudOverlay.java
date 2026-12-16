package com.baconbao.client.ui;

import com.baconbao.common.model.NetworkStats;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.util.Locale;

/**
 * Renders a compact translucent telemetry HUD in the top-right corner of the remote canvas.
 */
public final class StatsHudOverlay {

    private static final Color HUD_BG = new Color(18, 20, 26, 200);
    private static final Color HUD_BORDER = new Color(82, 92, 110, 220);
    private static final Color HUD_TEXT = new Color(230, 236, 245);
    private static final Font HUD_FONT = new Font(Font.MONOSPACED, Font.BOLD, 12);
    private static final int MARGIN = 12;
    private static final int PAD_X = 12;
    private static final int PAD_Y = 7;

    private StatsHudOverlay() {
    }

    /**
     * Draws {@code FPS | Ping | Bitrate | Loss | Mode} inside the top-right corner of the panel.
     */
    public static void draw(Graphics2D g2, int panelWidth, NetworkStats stats) {
        if (stats == null || panelWidth <= 0) {
            return;
        }

        String text = String.format(
                Locale.ROOT,
                "FPS: %.0f | Ping: %d ms | Bitrate: %.1f KB/s | Loss: %.1f%% | Mode: %s",
                stats.fps(),
                stats.rttMs(),
                stats.bitrateKBps(),
                stats.packetLossPct(),
                stats.connectionMode());

        g2.setFont(HUD_FONT);
        FontMetrics fm = g2.getFontMetrics();
        int textW = fm.stringWidth(text);
        int boxW = textW + PAD_X * 2;
        int boxH = fm.getHeight() + PAD_Y * 2;

        int boxX = Math.max(MARGIN, panelWidth - boxW - MARGIN);
        int boxY = MARGIN;

        g2.setColor(HUD_BG);
        g2.fillRoundRect(boxX, boxY, boxW, boxH, 10, 10);

        g2.setColor(HUD_BORDER);
        g2.drawRoundRect(boxX, boxY, boxW, boxH, 10, 10);

        g2.setColor(HUD_TEXT);
        g2.drawString(text, boxX + PAD_X, boxY + PAD_Y + fm.getAscent());
    }
}
