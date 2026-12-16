package com.baconbao.client.network;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Broadcasts UDP discovery probes on port 9002 to locate BaconBao Hosts on the local LAN/hotspot.
 */
public class LanDiscoveryScanner {

    public static final String DISCOVER_MAGIC = "NETPULSE_DISCOVER";
    public static final int DEFAULT_TIMEOUT_MS = 1_000;

    public record DiscoveredHost(String hostId, String hostName, String ipAddress, int directPort) {
        @Override
        public String toString() {
            return hostName + " (" + ipAddress + ":" + directPort + ", ID: " + hostId + ")";
        }
    }

    public List<DiscoveredHost> scan(int discoveryPort) throws IOException {
        return scan(discoveryPort, DEFAULT_TIMEOUT_MS);
    }

    public List<DiscoveredHost> scan(int discoveryPort, int timeoutMs) throws IOException {
        Map<String, DiscoveredHost> results = new LinkedHashMap<>();
        byte[] probe = DISCOVER_MAGIC.getBytes(StandardCharsets.UTF_8);

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(200);

            sendBroadcastProbes(socket, probe, discoveryPort);

            long deadlineMs = System.currentTimeMillis() + Math.max(200, timeoutMs);
            byte[] buf = new byte[512];
            DatagramPacket response = new DatagramPacket(buf, buf.length);

            while (System.currentTimeMillis() < deadlineMs) {
                try {
                    response.setLength(buf.length);
                    socket.receive(response);
                    String payload = new String(
                            response.getData(), 0, response.getLength(), StandardCharsets.UTF_8).trim();
                    String ip = response.getAddress().getHostAddress();
                    DiscoveredHost host = parseResponse(payload, ip);
                    if (host != null) {
                        results.putIfAbsent(host.ipAddress() + ":" + host.directPort(), host);
                    }
                } catch (SocketTimeoutException ignored) {
                }
            }
        }
        return new ArrayList<>(results.values());
    }

    private static void sendBroadcastProbes(DatagramSocket socket, byte[] probe, int port) {
        try {
            socket.send(new DatagramPacket(probe, probe.length, InetAddress.getByName("255.255.255.255"), port));
        } catch (IOException ignored) {
        }
        try {
            socket.send(new DatagramPacket(probe, probe.length, InetAddress.getLoopbackAddress(), port));
        } catch (IOException ignored) {
        }

        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress ifAddr : nif.getInterfaceAddresses()) {
                    InetAddress broadcast = ifAddr.getBroadcast();
                    if (broadcast != null) {
                        try {
                            socket.send(new DatagramPacket(probe, probe.length, broadcast, port));
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static DiscoveredHost parseResponse(String payload, String ip) {
        String[] parts = payload.split("\\|", -1);
        if (parts.length < 3) {
            return null;
        }
        try {
            int port = Integer.parseInt(parts[2].trim());
            if (port < 1 || port > 65_535) {
                return null;
            }
            return new DiscoveredHost(parts[0].trim(), parts[1].trim(), ip, port);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
