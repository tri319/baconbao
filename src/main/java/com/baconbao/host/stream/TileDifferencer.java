package com.baconbao.host.stream;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Splits a frame into {@value #TILE_SIZE}x{@value #TILE_SIZE} tiles and detects dirty tiles
 * using sub-sampled pixel comparison ({@code stride = 2}) for low CPU overhead.
 */
public class TileDifferencer {

    public static final int TILE_SIZE = 128;
    public static final int STRIDE = 2;

    private int[] prevPixels;
    private int prevWidth = -1;
    private int prevHeight = -1;
    private volatile boolean fullFrameMode = false;

    public boolean isFullFrameMode() {
        return fullFrameMode;
    }

    /**
     * When enabled, forces every frame to send all tiles (used for Full-Frame vs Dirty-Tile benchmarks).
     */
    public void setFullFrameMode(boolean fullFrameMode) {
        this.fullFrameMode = fullFrameMode;
    }

    /**
     * Metadata and image slice for a changed screen tile.
     */
    public record DirtyTile(
            int tileIndex,
            int tileX,
            int tileY,
            int width,
            int height,
            BufferedImage tileImage) {
    }

    /**
     * Summary of dirty tiles detected in a single frame.
     */
    public record DiffResult(
            List<DirtyTile> dirtyTiles,
            int totalTiles,
            double dirtyRatio) {
    }

    /**
     * Resets the previous frame buffer so the next {@link #diff} treats all tiles as dirty.
     */
    public void reset() {
        prevPixels = null;
        prevWidth = -1;
        prevHeight = -1;
    }

    /**
     * Compares {@code frame} against the cached previous frame and returns only modified tiles
     * (or all tiles when dimensions change or {@code forceKeyframe} is {@code true}).
     */
    public DiffResult diff(BufferedImage frame, boolean forceKeyframe) {
        Objects.requireNonNull(frame, "frame must not be null");

        int width = frame.getWidth();
        int height = frame.getHeight();
        int[] currentPixels = extractRgbPixels(frame, width, height);

        boolean fullRefresh = fullFrameMode
                || forceKeyframe
                || prevPixels == null
                || prevWidth != width
                || prevHeight != height;

        int cols = (width + TILE_SIZE - 1) / TILE_SIZE;
        int rows = (height + TILE_SIZE - 1) / TILE_SIZE;
        int totalTiles = cols * rows;

        List<DirtyTile> dirtyTiles = new ArrayList<>();

        for (int row = 0; row < rows; row++) {
            int tileY = row * TILE_SIZE;
            int tileH = Math.min(TILE_SIZE, height - tileY);
            for (int col = 0; col < cols; col++) {
                int tileX = col * TILE_SIZE;
                int tileW = Math.min(TILE_SIZE, width - tileX);
                int tileIndex = row * cols + col;

                boolean dirty = fullRefresh || isTileChanged(
                        currentPixels, prevPixels, width, tileX, tileY, tileW, tileH);

                if (dirty) {
                    BufferedImage sub = frame.getSubimage(tileX, tileY, tileW, tileH);
                    dirtyTiles.add(new DirtyTile(tileIndex, tileX, tileY, tileW, tileH, sub));
                }
            }
        }

        if (prevPixels == null || prevPixels.length != currentPixels.length) {
            prevPixels = new int[currentPixels.length];
        }
        System.arraycopy(currentPixels, 0, prevPixels, 0, currentPixels.length);
        prevWidth = width;
        prevHeight = height;

        double dirtyRatio = totalTiles == 0 ? 0.0 : (double) dirtyTiles.size() / totalTiles;
        return new DiffResult(dirtyTiles, totalTiles, dirtyRatio);
    }

    private static boolean isTileChanged(
            int[] current,
            int[] previous,
            int strideWidth,
            int tileX,
            int tileY,
            int tileW,
            int tileH) {
        int endY = tileY + tileH;
        int endX = tileX + tileW;
        for (int y = tileY; y < endY; y += STRIDE) {
            int rowOffset = y * strideWidth;
            for (int x = tileX; x < endX; x += STRIDE) {
                int idx = rowOffset + x;
                if ((current[idx] & 0x00FFFFFF) != (previous[idx] & 0x00FFFFFF)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int[] extractRgbPixels(BufferedImage frame, int width, int height) {
        if (frame.getType() == BufferedImage.TYPE_INT_RGB
                && frame.getRaster().getDataBuffer() instanceof DataBufferInt dbi
                && dbi.getNumBanks() == 1
                && frame.getRaster().getSampleModel() instanceof SinglePixelPackedSampleModel sppsm
                && sppsm.getScanlineStride() == width
                && dbi.getData().length >= width * height) {
            return dbi.getData();
        }
        return frame.getRGB(0, 0, width, height, null, 0, width);
    }
}
