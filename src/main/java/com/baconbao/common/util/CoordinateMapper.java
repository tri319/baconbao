package com.baconbao.common.util;

/**
 * Maps pixel coordinates to and from a resolution-independent [0, 65535] range.
 */
public final class CoordinateMapper {

    public static final int MAX_NORMALIZED = 65_535;

    private CoordinateMapper() {
    }

    /**
     * Normalizes a pixel coordinate in {@code [0, maxDimension - 1]} to {@code [0, 65535]}.
     * Returns {@code 0} when {@code maxDimension <= 1} to prevent division by zero.
     */
    public static int toNormalized(int pos, int maxDimension) {
        if (maxDimension <= 1) {
            return 0;
        }
        int maxPixel = maxDimension - 1;
        int clampedPos = clamp(pos, 0, maxPixel);
        int normalized = (int) Math.round((double) clampedPos * MAX_NORMALIZED / maxPixel);
        return clamp(normalized, 0, MAX_NORMALIZED);
    }

    /**
     * Maps a normalized coordinate in {@code [0, 65535]} back to {@code [0, targetMaxDimension - 1]}.
     * Returns {@code 0} when {@code targetMaxDimension <= 1}.
     */
    public static int fromNormalized(int normalized, int targetMaxDimension) {
        if (targetMaxDimension <= 1) {
            return 0;
        }
        int maxPixel = targetMaxDimension - 1;
        int clampedNormalized = clamp(normalized, 0, MAX_NORMALIZED);
        int mapped = (int) Math.round((double) clampedNormalized * maxPixel / MAX_NORMALIZED);
        return clamp(mapped, 0, maxPixel);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
