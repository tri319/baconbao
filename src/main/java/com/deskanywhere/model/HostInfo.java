package com.deskanywhere.model;

/**
 * Metadata advertised by a Host over UDP LAN Broadcast discovery.
 */
public record HostInfo(
        String hostName,
        String ipAddress,
        int tcpPort,
        int screenWidth,
        int screenHeight,
        PermissionMode defaultPermission,
        String osName,
        boolean pinRequired,
        long latencyMs,
        long lastSeenMillis
) {
    public String resolutionLabel() {
        return screenWidth + " x " + screenHeight;
    }

    public String endpointLabel() {
        return ipAddress + ":" + tcpPort;
    }
}
