package com.baconbao.host.stream;

/**
 * Dynamically adapts capture scale, JPEG compression quality, and target FPS
 * based on reported network RTT and packet loss percentage.
 */
public class AdaptiveController {

    public enum QualityLevel {
        HIGH(1.0f, 0.75f, 25),
        MEDIUM(0.75f, 0.55f, 18),
        LOW(0.50f, 0.35f, 12);

        private final float scale;
        private final float jpegQuality;
        private final int targetFps;

        QualityLevel(float scale, float jpegQuality, int targetFps) {
            this.scale = scale;
            this.jpegQuality = jpegQuality;
            this.targetFps = targetFps;
        }

        public float getScale() {
            return scale;
        }

        public float getJpegQuality() {
            return jpegQuality;
        }

        public int getTargetFps() {
            return targetFps;
        }
    }

    private volatile QualityLevel currentLevel = QualityLevel.HIGH;

    public QualityLevel getCurrentLevel() {
        return currentLevel;
    }

    public float getScale() {
        return currentLevel.getScale();
    }

    public float getJpegQuality() {
        return currentLevel.getJpegQuality();
    }

    public int getTargetFps() {
        return currentLevel.getTargetFps();
    }

    public void reset() {
        currentLevel = QualityLevel.HIGH;
    }

    /**
     * Re-evaluates quality level from the latest client network stats.
     *
     * @return the newly selected {@link QualityLevel}
     */
    public QualityLevel updateStats(float rttMs, float packetLossPct) {
        QualityLevel next;
        if (rttMs > 150.0f || packetLossPct > 8.0f) {
            next = QualityLevel.LOW;
        } else if (rttMs < 50.0f && packetLossPct < 2.0f) {
            next = QualityLevel.HIGH;
        } else {
            next = QualityLevel.MEDIUM;
        }
        currentLevel = next;
        return next;
    }
}
