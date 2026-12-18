package com.deskanywhere.ui;

import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.util.Locale;
import javax.swing.JPanel;

/**
 * Real-time rolling 60-sample UDP screen stream throughput & latency line chart.
 * Follows strict instrument visual hierarchy: muted horizontal grid, mono axis labels,
 * and one Signal Blue accent curve.
 */
public final class ThroughputChartPanel extends JPanel {

    private static final int MAX_SAMPLES = 60;

    private final double[] kbpsSamples = new double[MAX_SAMPLES];
    private double latestKbps = 0.0;
    private double peakKbps = 0.0;
    private double latestFps = 0.0;
    private double latestRttMs = 0.0;
    private int latestTiles = 0;

    public ThroughputChartPanel() {
        setOpaque(false);
        setPreferredSize(new Dimension(600, 176));
    }

    public void pushSample(double kbps, double fps, double rttMs, int activeTiles) {
        System.arraycopy(kbpsSamples, 1, kbpsSamples, 0, MAX_SAMPLES - 1);
        kbpsSamples[MAX_SAMPLES - 1] = Math.max(0.0, kbps);
        this.latestKbps = Math.max(0.0, kbps);
        this.latestFps = Math.max(0.0, fps);
        this.latestRttMs = Math.max(0.0, rttMs);
        this.latestTiles = Math.max(0, activeTiles);

        double max = 64.0;
        for (double v : kbpsSamples) {
            if (v > max) {
                max = v;
            }
        }
        this.peakKbps = max;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            UiTheme.enableAntialiasing(g2);
            int w = getWidth();
            int h = getHeight();

            // Header row inside chart area
            g2.setFont(UiTheme.FONT_BODY_MEDIUM);
            g2.setColor(UiTheme.TEXT_PRIMARY);
            g2.drawString("Lưu lượng truyền tải màn hình UDP (60 giây gần nhất)", 4, 16);

            String telemetry = String.format(Locale.ROOT,
                    "%.1f KB/s   |   %.1f FPS   |   RTT %.1f ms   |   %d/64 ô cập nhật",
                    latestKbps, latestFps, latestRttMs, latestTiles);
            g2.setFont(UiTheme.FONT_MONO);
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(UiTheme.TEXT_SECONDARY);
            g2.drawString(telemetry, Math.max(4, w - fm.stringWidth(telemetry) - 4), 16);

            int leftPad = 56;
            int rightPad = 8;
            int topPad = 32;
            int bottomPad = 24;
            int plotW = Math.max(40, w - leftPad - rightPad);
            int plotH = Math.max(40, h - topPad - bottomPad);

            double scaleMax = Math.max(100.0, Math.ceil(peakKbps / 100.0) * 100.0);

            // Quiet 3-step horizontal grid + right-aligned tabular mono axis figures
            g2.setFont(UiTheme.FONT_SMALL);
            FontMetrics axisFm = g2.getFontMetrics();
            g2.setStroke(new BasicStroke(1f));

            int gridRows = 3;
            for (int i = 0; i <= gridRows; i++) {
                int gy = topPad + (plotH * i) / gridRows;
                g2.setColor(UiTheme.BORDER_SUBTLE);
                g2.drawLine(leftPad, gy, leftPad + plotW, gy);

                double val = scaleMax * (1.0 - (double) i / gridRows);
                String label = String.format(Locale.ROOT, "%.0f", val);
                g2.setColor(UiTheme.TEXT_MUTED);
                g2.drawString(label, leftPad - axisFm.stringWidth(label) - 8, gy + 4);
            }

            // Bottom time markers
            g2.setColor(UiTheme.TEXT_MUTED);
            g2.drawString("60s trước", leftPad, topPad + plotH + 18);
            String nowLabel = "Hiện tại (KB/s)";
            g2.drawString(nowLabel, leftPad + plotW - axisFm.stringWidth(nowLabel), topPad + plotH + 18);

            // Plot curve
            Path2D line = new Path2D.Double();
            Path2D area = new Path2D.Double();
            double stepX = (double) plotW / (MAX_SAMPLES - 1);

            for (int i = 0; i < MAX_SAMPLES; i++) {
                double px = leftPad + i * stepX;
                double ratio = Math.min(1.0, kbpsSamples[i] / scaleMax);
                double py = topPad + plotH - (ratio * plotH);
                if (i == 0) {
                    line.moveTo(px, py);
                    area.moveTo(px, topPad + plotH);
                    area.lineTo(px, py);
                } else {
                    line.lineTo(px, py);
                    area.lineTo(px, py);
                }
            }
            area.lineTo(leftPad + plotW, topPad + plotH);
            area.closePath();

            g2.setColor(UiTheme.ACCENT_SOFT);
            g2.fill(area);

            g2.setColor(UiTheme.ACCENT);
            g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(line);

            // Terminal live point dot
            double lastRatio = Math.min(1.0, kbpsSamples[MAX_SAMPLES - 1] / scaleMax);
            int endX = leftPad + plotW;
            int endY = (int) Math.round(topPad + plotH - (lastRatio * plotH));
            g2.fillOval(endX - 3, endY - 3, 6, 6);
        } finally {
            g2.dispose();
        }
    }
}
