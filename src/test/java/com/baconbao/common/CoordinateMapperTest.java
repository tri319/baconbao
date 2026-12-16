package com.baconbao.common;

import com.baconbao.common.util.CoordinateMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoordinateMapperTest {

    @Test
    void mapsZeroAndMaxBoundarySafely() {
        assertEquals(0, CoordinateMapper.toNormalized(0, 1920));
        assertEquals(CoordinateMapper.MAX_NORMALIZED, CoordinateMapper.toNormalized(1919, 1920));

        assertEquals(0, CoordinateMapper.fromNormalized(0, 3840));
        assertEquals(3839, CoordinateMapper.fromNormalized(CoordinateMapper.MAX_NORMALIZED, 3840));

        // Clamping out-of-bounds inputs
        assertEquals(0, CoordinateMapper.toNormalized(-50, 1920));
        assertEquals(CoordinateMapper.MAX_NORMALIZED, CoordinateMapper.toNormalized(5000, 1920));
        assertEquals(0, CoordinateMapper.fromNormalized(-10, 1080));
        assertEquals(1079, CoordinateMapper.fromNormalized(99_999, 1080));
    }

    @Test
    void avoidsDivisionByZeroWhenDimensionAtMostOne() {
        assertEquals(0, CoordinateMapper.toNormalized(100, 0));
        assertEquals(0, CoordinateMapper.toNormalized(100, 1));
        assertEquals(0, CoordinateMapper.toNormalized(100, -5));

        assertEquals(0, CoordinateMapper.fromNormalized(32_768, 0));
        assertEquals(0, CoordinateMapper.fromNormalized(32_768, 1));
        assertEquals(0, CoordinateMapper.fromNormalized(32_768, -5));
    }

    @Test
    void mapsCenterOfScreenAccurately() {
        int oddCenterNorm = CoordinateMapper.toNormalized(50, 101);
        assertEquals(32_768, oddCenterNorm);
        assertEquals(50, CoordinateMapper.fromNormalized(oddCenterNorm, 101));

        int fhdCenterX = CoordinateMapper.toNormalized(960, 1920);
        int fhdCenterY = CoordinateMapper.toNormalized(540, 1080);
        assertTrue(Math.abs(fhdCenterX - 32_768) <= 32);
        assertTrue(Math.abs(fhdCenterY - 32_768) <= 64);
    }

    @Test
    void mapsFullHdTo4kAndBack() {
        // 1920x1080 -> 3840x2160 -> 1920x1080 round-trip
        int[] sampleX = {0, 480, 960, 1440, 1919};
        for (int x : sampleX) {
            int normFromFhd = CoordinateMapper.toNormalized(x, 1920);
            int uhdX = CoordinateMapper.fromNormalized(normFromFhd, 3840);
            int normFromUhd = CoordinateMapper.toNormalized(uhdX, 3840);
            int backToFhd = CoordinateMapper.fromNormalized(normFromUhd, 1920);
            assertEquals(x, backToFhd, "Round-trip mismatch for X=" + x);
        }

        int[] sampleY = {0, 270, 540, 810, 1079};
        for (int y : sampleY) {
            int normFromFhd = CoordinateMapper.toNormalized(y, 1080);
            int uhdY = CoordinateMapper.fromNormalized(normFromFhd, 2160);
            int normFromUhd = CoordinateMapper.toNormalized(uhdY, 2160);
            int backToFhd = CoordinateMapper.fromNormalized(normFromUhd, 1080);
            assertEquals(y, backToFhd, "Round-trip mismatch for Y=" + y);
        }
    }
}
