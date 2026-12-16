package com.baconbao.host.stream;

import java.awt.AWTException;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;

/**
 * Captures the Host's primary display as {@link BufferedImage#TYPE_INT_RGB}
 * and optionally applies fast bilinear downscaling.
 */
public class ScreenCapturer {

    private final Robot robot;

    public ScreenCapturer() throws AWTException {
        this.robot = new Robot();
    }

    /**
     * Captures the primary screen and scales it by {@code scale} ({@code 0.0 < scale <= 1.0}).
     */
    public BufferedImage capture(float scale) {
        if (scale <= 0.0f || scale > 1.0f) {
            throw new IllegalArgumentException("Scale must be in (0.0, 1.0]: " + scale);
        }

        Rectangle screenBounds = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
        BufferedImage raw = robot.createScreenCapture(screenBounds);

        if (scale < 1.0f) {
            int targetW = Math.max(1, (int) (raw.getWidth() * scale));
            int targetH = Math.max(1, (int) (raw.getHeight() * scale));
            return resizeBilinearRgb(raw, targetW, targetH);
        }

        if (raw.getType() != BufferedImage.TYPE_INT_RGB) {
            return resizeBilinearRgb(raw, raw.getWidth(), raw.getHeight());
        }
        return raw;
    }

    private static BufferedImage resizeBilinearRgb(BufferedImage source, int targetW, int targetH) {
        BufferedImage dst = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = dst.createGraphics();
        try {
            g2.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            g2.dispose();
        }
        return dst;
    }
}
