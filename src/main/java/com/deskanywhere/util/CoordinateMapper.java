package com.deskanywhere.util;

import java.awt.Rectangle;

/**
 * Maps mouse coordinates accurately between scaled Client viewport panels and
 * real Host screen resolutions using normalized [0..65535] coordinates.
 */
public final class CoordinateMapper {

    public static final int MAX_NORM = 65535;

    private CoordinateMapper() {
    }

    /**
     * Computes the aspect-ratio-preserving destination rectangle inside a container.
     */
    public static Rectangle computeFitViewport(int panelW, int panelH, int imageW, int imageH) {
        if (panelW <= 0 || panelH <= 0 || imageW <= 0 || imageH <= 0) {
            return new Rectangle(0, 0, Math.max(1, panelW), Math.max(1, panelH));
        }
        double scale = Math.min((double) panelW / imageW, (double) panelH / imageH);
        int drawW = Math.max(1, (int) Math.round(imageW * scale));
        int drawH = Math.max(1, (int) Math.round(imageH * scale));
        int drawX = (panelW - drawW) / 2;
        int drawY = (panelH - drawH) / 2;
        return new Rectangle(drawX, drawY, drawW, drawH);
    }

    public static int toNormalized(int value, int span) {
        if (span <= 1) {
            return 0;
        }
        int clamped = Math.max(0, Math.min(span - 1, value));
        return (int) Math.round((clamped * (double) MAX_NORM) / (span - 1));
    }

    public static int fromNormalized(int normalized, int targetSpan) {
        if (targetSpan <= 1) {
            return 0;
        }
        int clamped = Math.max(0, Math.min(MAX_NORM, normalized));
        int mapped = (int) Math.round((clamped * (double) (targetSpan - 1)) / MAX_NORM);
        return Math.max(0, Math.min(targetSpan - 1, mapped));
    }
}
