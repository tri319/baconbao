package com.dieukhientuxa.mohinh;

/**
 * Metadata advertised by a Host over LAN UDP Discovery or Same-Network Presence Beacon.
 */
public record ThongTinMayChu(
        String hostName,
        String ipAddress,
        int tcpPort,
        int screenWidth,
        int screenHeight,
        CheDoQuyen defaultPermission,
        String osName,
        boolean pinRequired,
        long latencyMs,
        long lastSeenMillis
) {
    public String resolutionLabel() {
        return screenWidth + " x " + screenHeight;
    }

    public String endpointLabel() {
        if (tcpPort <= 0) {
            return ipAddress + " (Wi-Fi chặn LAN — Bật Xuyên mạng)";
        }
        if (tcpPort == 443 && ipAddress != null && !ipAddress.isEmpty() && !Character.isDigit(ipAddress.charAt(0))) {
            return ipAddress + " (Xuyên mạng)";
        }
        return ipAddress + ":" + tcpPort;
    }
}
