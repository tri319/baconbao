package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.tienich.AnhXaToaDo;
import com.dieukhientuxa.tienich.BaoVeChupCuaSo;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Window;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Click-through per-pixel transparent overlay window displayed on the Host desktop
 * when the remote technician draws live laser annotations / guiding arrows.
 * Strokes stay crisp for 3.2s then smoothly fade out over 1.3s (zero idle CPU when empty).
 */
public final class LopVeButLaser {

    public static final byte COLOR_RED = 0;
    public static final byte COLOR_BLUE = 1;
    public static final byte COLOR_GREEN = 2;
    public static final byte COLOR_GOLD = 3;

    private static final long HOLD_MS = 3200L;
    private static final long FADE_MS = 1300L;
    private static final long TOTAL_LIFE_MS = HOLD_MS + FADE_MS;

    public record StrokeSegment(
            int normX1,
            int normY1,
            int normX2,
            int normY2,
            byte colorId,
            long createdAtMs
    ) {
    }

    private final List<StrokeSegment> segments = new CopyOnWriteArrayList<>();
    private final Object segmentsLock = new Object();
    private volatile boolean disposed = false;
    private JFrame overlayFrame;
    private JPanel canvasPanel;
    private Timer fadeTimer;
    private Rectangle currentBounds = new Rectangle(0, 0, 1920, 1080);

    public void addNormalizedStroke(Rectangle monitorBounds, int nx1, int ny1, int nx2, int ny2, byte colorId) {
        if (disposed) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (segmentsLock) {
            segments.add(new StrokeSegment(nx1, ny1, nx2, ny2, colorId, now));
            if (segments.size() > 2500) {
                int excess = segments.size() - 2500;
                int[] remaining = {excess};
                segments.removeIf(s -> remaining[0]-- > 0);
            }
        }
        SwingUtilities.invokeLater(() -> {
            if (disposed || segments.isEmpty()) {
                return;
            }
            if (ensureWindowVisible(monitorBounds) && canvasPanel != null) {
                canvasPanel.repaint();
            }
        });
    }

    public void clearAll() {
        synchronized (segmentsLock) {
            segments.clear();
        }
        SwingUtilities.invokeLater(() -> {
            if (canvasPanel != null) {
                canvasPanel.repaint();
            }
            hideWindowQuietly();
        });
    }

    public void dispose() {
        disposed = true;
        synchronized (segmentsLock) {
            segments.clear();
        }
        SwingUtilities.invokeLater(() -> {
            if (fadeTimer != null) {
                fadeTimer.stop();
                fadeTimer = null;
            }
            if (overlayFrame != null) {
                overlayFrame.dispose();
                overlayFrame = null;
            }
            canvasPanel = null;
        });
    }

    private boolean ensureWindowVisible(Rectangle targetBounds) {
        if (disposed) {
            return false;
        }
        Rectangle safeBounds = (targetBounds != null && targetBounds.width > 0 && targetBounds.height > 0)
                ? targetBounds
                : currentBounds;
        this.currentBounds = safeBounds;

        if (overlayFrame == null) {
            overlayFrame = new JFrame("DieuKhienTuXa-LaserAnnotationOverlay");
            overlayFrame.setUndecorated(true);
            overlayFrame.setType(Window.Type.UTILITY);
            overlayFrame.setFocusableWindowState(false);
            overlayFrame.setAlwaysOnTop(true);
            overlayFrame.setBackground(new Color(0, 0, 0, 0));

            canvasPanel = new JPanel() {
                @Override
                protected void paintComponent(Graphics g) {
                    paintStrokes((Graphics2D) g, getWidth(), getHeight(), segments);
                }
            };
            canvasPanel.setOpaque(false);
            overlayFrame.setContentPane(canvasPanel);
        }

        if (!overlayFrame.getBounds().equals(safeBounds)) {
            overlayFrame.setBounds(safeBounds);
        }
        if (!overlayFrame.isVisible()) {
            overlayFrame.setVisible(true);
            boolean clickThroughOk = BaoVeChupCuaSo.makeWindowClickThrough(overlayFrame);
            if (!clickThroughOk) {
                // Never leave a non-click-through fullscreen overlay blocking Host mouse clicks!
                overlayFrame.setVisible(false);
                synchronized (segmentsLock) {
                    segments.clear();
                }
                return false;
            }
        }

        if (fadeTimer == null) {
            fadeTimer = new Timer(45, e -> onFadeTick());
        }
        if (!fadeTimer.isRunning()) {
            fadeTimer.start();
        }
        return true;
    }

    private void onFadeTick() {
        if (disposed) {
            hideWindowQuietly();
            return;
        }
        long now = System.currentTimeMillis();
        boolean removedAny;
        synchronized (segmentsLock) {
            removedAny = segments.removeIf(s -> now - s.createdAtMs >= TOTAL_LIFE_MS);
        }
        if (segments.isEmpty()) {
            hideWindowQuietly();
        } else if (canvasPanel != null && (removedAny || hasFadingSegments(now))) {
            canvasPanel.repaint();
        }
    }

    private boolean hasFadingSegments(long now) {
        for (StrokeSegment s : segments) {
            if (now - s.createdAtMs >= HOLD_MS) {
                return true;
            }
        }
        return false;
    }

    private void hideWindowQuietly() {
        if (fadeTimer != null && fadeTimer.isRunning()) {
            fadeTimer.stop();
        }
        if (overlayFrame != null && overlayFrame.isVisible()) {
            overlayFrame.setVisible(false);
        }
    }

    public static void paintStrokes(Graphics2D g, int width, int height, List<StrokeSegment> strokeList) {
        if (strokeList == null || strokeList.isEmpty() || width <= 1 || height <= 1) {
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            long now = System.currentTimeMillis();

            BasicStroke glowStroke = new BasicStroke(8.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
            BasicStroke coreStroke = new BasicStroke(3.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

            for (StrokeSegment s : strokeList) {
                long age = now - s.createdAtMs;
                if (age >= TOTAL_LIFE_MS) {
                    continue;
                }
                float alphaFactor = 1.0f;
                if (age > HOLD_MS) {
                    alphaFactor = Math.max(0.0f, 1.0f - ((float) (age - HOLD_MS) / FADE_MS));
                }

                int x1 = AnhXaToaDo.fromNormalized(s.normX1, width);
                int y1 = AnhXaToaDo.fromNormalized(s.normY1, height);
                int x2 = AnhXaToaDo.fromNormalized(s.normX2, width);
                int y2 = AnhXaToaDo.fromNormalized(s.normY2, height);

                Color base = colorForId(s.colorId);
                int glowA = Math.max(0, Math.min(255, Math.round(72 * alphaFactor)));
                int coreA = Math.max(0, Math.min(255, Math.round(242 * alphaFactor)));

                g2.setStroke(glowStroke);
                g2.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), glowA));
                g2.drawLine(x1, y1, x2, y2);

                g2.setStroke(coreStroke);
                g2.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), coreA));
                g2.drawLine(x1, y1, x2, y2);
            }
        } finally {
            g2.dispose();
        }
    }

    public static Color colorForId(byte colorId) {
        return switch (colorId) {
            case COLOR_BLUE -> new Color(37, 99, 235);
            case COLOR_GREEN -> new Color(22, 163, 74);
            case COLOR_GOLD -> new Color(234, 179, 8);
            default -> new Color(239, 68, 68);
        };
    }
}
