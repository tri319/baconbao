package com.baconbao.host;

import com.baconbao.host.stream.TileDifferencer;
import com.baconbao.host.stream.TileDifferencer.DiffResult;
import com.baconbao.host.stream.TileDifferencer.DirtyTile;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TileDifferencerTest {

    @Test
    void staticFrameProducesZeroDirtyTiles() {
        TileDifferencer differencer = new TileDifferencer();
        BufferedImage frame1 = createSolidImage(260, 140, Color.DARK_GRAY);
        BufferedImage frame2 = createSolidImage(260, 140, Color.DARK_GRAY);

        DiffResult initial = differencer.diff(frame1, false);
        assertEquals(6, initial.totalTiles());
        assertEquals(6, initial.dirtyTiles().size());
        assertEquals(1.0, initial.dirtyRatio(), 1e-6);

        DiffResult unchanged = differencer.diff(frame2, false);
        assertEquals(6, unchanged.totalTiles());
        assertTrue(unchanged.dirtyTiles().isEmpty());
        assertEquals(0.0, unchanged.dirtyRatio(), 1e-6);
    }

    @Test
    void localizedChangeDetectsOnlyAffectedTile() {
        TileDifferencer differencer = new TileDifferencer();
        BufferedImage baseline = createSolidImage(260, 140, Color.BLACK);
        differencer.diff(baseline, false);

        BufferedImage updated = createSolidImage(260, 140, Color.BLACK);
        Graphics2D g2 = updated.createGraphics();
        try {
            g2.setColor(Color.RED);
            // Draw inside tile (col=1, row=0) -> [128..255, 0..127]
            g2.fillRect(140, 20, 10, 10);
        } finally {
            g2.dispose();
        }

        DiffResult result = differencer.diff(updated, false);
        assertEquals(1, result.dirtyTiles().size());
        DirtyTile dirty = result.dirtyTiles().get(0);
        assertEquals(1, dirty.tileIndex());
        assertEquals(128, dirty.tileX());
        assertEquals(0, dirty.tileY());
        assertEquals(128, dirty.width());
        assertEquals(128, dirty.height());
        assertEquals(1.0 / 6.0, result.dirtyRatio(), 1e-6);
    }

    @Test
    void forceKeyframeReturnsFullGridEvenWithoutPixelChanges() {
        TileDifferencer differencer = new TileDifferencer();
        BufferedImage frame = createSolidImage(260, 140, Color.BLUE);
        differencer.diff(frame, false);

        DiffResult keyframe = differencer.diff(frame, true);
        assertEquals(6, keyframe.dirtyTiles().size());
        assertEquals(1.0, keyframe.dirtyRatio(), 1e-6);
    }

    @Test
    void resolutionChangeTriggersFullRefresh() {
        TileDifferencer differencer = new TileDifferencer();
        differencer.diff(createSolidImage(260, 140, Color.GRAY), false);

        DiffResult resized = differencer.diff(createSolidImage(200, 200, Color.GRAY), false);
        assertEquals(4, resized.totalTiles());
        assertEquals(4, resized.dirtyTiles().size());
        assertEquals(1.0, resized.dirtyRatio(), 1e-6);
    }

    private static BufferedImage createSolidImage(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = image.createGraphics();
        try {
            g2.setColor(color);
            g2.fillRect(0, 0, width, height);
        } finally {
            g2.dispose();
        }
        return image;
    }
}
