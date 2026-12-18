package com.dieukhientuxa.mohinh;

/**
 * Immutable snapshot of real-time network and streaming metrics.
 */
public record ThongKeLuong(
        double fps,
        double rttMs,
        double throughputKbps,
        int activeTilesPerFrame,
        long totalFrames,
        long totalBytesTransferred,
        int remoteWidth,
        int remoteHeight
) {
    public static ThongKeLuong empty() {
        return new ThongKeLuong(0.0, 0.0, 0.0, 0, 0L, 0L, 0, 0);
    }
}
