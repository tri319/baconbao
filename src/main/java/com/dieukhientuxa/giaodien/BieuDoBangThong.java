package com.dieukhientuxa.giaodien;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.util.Locale;
import javax.swing.JPanel;

/**
 * Quiet, single-accent real-time throughput line chart on a muted 3-step Graphite grid.
 * Title and numeric summary sit in the parent card header so nothing is duplicated.
 */
public final class BieuDoBangThong extends JPanel {

    private static final int MAX_SAMPLES = 60;

    private final double[] kbpsSamples = new double[MAX_SAMPLES];
    private double peakKbps = 0.0;

    public BieuDoBangThong() {
        setOpaque(false);
        setPreferredSize(new Dimension(600, 140));
    }

    public void pushSample(double kbps, double fps, double rttMs, int activeTiles) {
        double safeKbps = Double.isFinite(kbps) ? Math.max(0.0, kbps) : 0.0;
        System.arraycopy(kbpsSamples, 1, kbpsSamples, 0, MAX_SAMPLES - 1);
        kbpsSamples[MAX_SAMPLES - 1] = safeKbps;

        double max = 64.0;
        for (double v : kbpsSamples) {
            if (Double.isFinite(v) && v > max) {
                max = v;
            }
        }
        this.peakKbps = max;
        repaint();
    }

    private static String formatAxisValue(double val) {
        if (val >= 10_000.0) {
            return String.format(Locale.ROOT, "%.1fM", val / 1024.0);
        }
        return String.format(Locale.ROOT, "%.0f", val);
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            ChuDeGiaoDien.enableAntialiasing(g2);
            int w = getWidth();
            int h = getHeight();

            double scaleMax = Math.max(100.0, Math.ceil(peakKbps / 100.0) * 100.0);

            g2.setFont(ChuDeGiaoDien.FONT_MONO);
            FontMetrics axisFm = g2.getFontMetrics();
            int leftPad = Math.max(48, axisFm.stringWidth(formatAxisValue(scaleMax)) + 14);
            int rightPad = 12;
            int topPad = Math.max(14, axisFm.getAscent() + 2);
            int bottomPad = 24;
            int plotW = Math.max(40, w - leftPad - rightPad);
            int plotH = Math.max(36, h - topPad - bottomPad);

            g2.setStroke(new BasicStroke(1f));

            int gridRows = 3;
            for (int i = 0; i <= gridRows; i++) {
                int gy = topPad + (plotH * i) / gridRows;
                g2.setColor(ChuDeGiaoDien.BORDER_SUBTLE);
                g2.drawLine(leftPad, gy, leftPad + plotW, gy);

                double val = scaleMax * (1.0 - (double) i / gridRows);
                String label = formatAxisValue(val);
                g2.setColor(ChuDeGiaoDien.TEXT_MUTED);
                g2.drawString(label, Math.max(0, leftPad - axisFm.stringWidth(label) - 10), gy + 4);
            }

            g2.setFont(ChuDeGiaoDien.FONT_SMALL);
            FontMetrics timeFm = g2.getFontMetrics();
            g2.setColor(ChuDeGiaoDien.TEXT_MUTED);
            g2.drawString("60 giây trước", leftPad, topPad + plotH + 18);
            String midLabel = "30 giây trước";
            g2.drawString(midLabel, leftPad + (plotW - timeFm.stringWidth(midLabel)) / 2, topPad + plotH + 18);
            String nowLabel = "Hiện tại (KB/s)";
            g2.drawString(nowLabel, leftPad + plotW - timeFm.stringWidth(nowLabel), topPad + plotH + 18);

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

            g2.setColor(ChuDeGiaoDien.ACCENT_SOFT);
            g2.fill(area);

            g2.setColor(ChuDeGiaoDien.ACCENT);
            g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(line);

            double lastRatio = Math.min(1.0, kbpsSamples[MAX_SAMPLES - 1] / scaleMax);
            int endX = leftPad + plotW;
            int endY = (int) Math.round(topPad + plotH - (lastRatio * plotH));
            g2.setColor(Color.WHITE);
            g2.fillOval(endX - 4, endY - 4, 8, 8);
            g2.setColor(ChuDeGiaoDien.ACCENT);
            g2.fillOval(endX - 3, endY - 3, 6, 6);
        } finally {
            g2.dispose();
        }
    }
}
