package com.baconbao.common.model;

import java.util.Objects;

/**
 * Real-time network and streaming telemetry snapshot for an active session.
 */
public record NetworkStats(
        double fps,
        long rttMs,
        double bitrateKBps,
        double packetLossPct,
        String connectionMode) {

    public static final String MODE_LAN = "LAN";
    public static final String MODE_P2P = "P2P";
    public static final String MODE_RELAY = "RELAY";

    public NetworkStats {
        Objects.requireNonNull(connectionMode, "connectionMode must not be null");
    }
}
