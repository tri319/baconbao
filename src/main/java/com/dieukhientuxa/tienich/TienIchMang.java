package com.dieukhientuxa.tienich;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Network interface discovery, SHA-256 integrity hashing, PIN formatting, and byte format helpers.
 */
public final class TienIchMang {

    private static final SecureRandom RANDOM = new SecureRandom();

    private TienIchMang() {
    }

    public static String generateSixDigitPin() {
        int code = 100000 + RANDOM.nextInt(900000);
        return String.valueOf(code);
    }

    public static String formatPin(String pin) {
        if (pin == null) {
            return "--- ---";
        }
        String digits = pin.replaceAll("\\s+", "");
        if (digits.length() == 6) {
            return digits.substring(0, 3) + " " + digits.substring(3);
        }
        return digits;
    }

    public static String getLocalHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            String env = System.getenv("COMPUTERNAME");
            return (env != null && !env.isBlank()) ? env : "DieuKhienTuXa-PC";
        }
    }

    public static List<String> discoverLocalIpv4Addresses() {
        Set<String> hotspot = new LinkedHashSet<>();
        Set<String> wifiOr192 = new LinkedHashSet<>();
        Set<String> otherPrivate = new LinkedHashSet<>();
        Set<String> linkLocal = new LinkedHashSet<>();
        Set<String> fallback = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                for (NetworkInterface nif : Collections.list(interfaces)) {
                    try {
                        if (!nif.isUp() || nif.isLoopback()) {
                            continue;
                        }
                        String display = (nif.getDisplayName() + " " + nif.getName()).toLowerCase(Locale.ROOT);
                        boolean virtualAdapter = display.contains("virtual")
                                || display.contains("vethernet")
                                || display.contains("default switch")
                                || display.contains("vmware")
                                || display.contains("vbox")
                                || display.contains("wsl")
                                || display.contains("hyper-v")
                                || display.contains("docker")
                                || display.contains("loopback")
                                || display.contains("tailscale")
                                || display.contains("zerotier")
                                || display.contains("wintun")
                                || display.contains("wireguard")
                                || display.contains("cloudflare");
                        boolean isWifi = display.contains("wi-fi") || display.contains("wireless") || display.contains("wlan");

                        for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                            if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                                String ip = addr.getHostAddress();
                                if (!virtualAdapter && isPrivateLanIp(addr)) {
                                    if (ip.startsWith("192.168.137.")) {
                                        hotspot.add(ip);
                                    } else if (isWifi || ip.startsWith("192.168.")) {
                                        wifiOr192.add(ip);
                                    } else {
                                        otherPrivate.add(ip);
                                    }
                                } else if (!virtualAdapter && isDirectCableLinkLocal(ip)) {
                                    linkLocal.add(ip);
                                } else {
                                    fallback.add(ip);
                                }
                            }
                        }
                    } catch (Exception ignoredNif) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        Set<String> ordered = new LinkedHashSet<>();
        ordered.addAll(hotspot);
        ordered.addAll(wifiOr192);
        ordered.addAll(otherPrivate);
        ordered.addAll(linkLocal);
        ordered.addAll(fallback);
        if (ordered.isEmpty()) {
            ordered.add("127.0.0.1");
        }
        return new ArrayList<>(ordered);
    }

    public static Set<InetAddress> discoverBroadcastAddresses() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            targets.add(InetAddress.getByName("127.0.0.1"));
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                for (NetworkInterface nif : Collections.list(interfaces)) {
                    try {
                        if (!nif.isUp() || nif.isLoopback()) {
                            continue;
                        }
                        for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                            InetAddress broadcast = ia.getBroadcast();
                            if (broadcast != null) {
                                targets.add(broadcast);
                            }
                        }
                    } catch (Exception ignoredNif) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return targets;
    }

    private static boolean isPrivateLanIp(InetAddress addr) {
        return addr != null && addr.isSiteLocalAddress();
    }

    private static boolean isDirectCableLinkLocal(String ip) {
        // APIPA 169.254.x.x assigned when 2 PCs connect directly via RJ45 Ethernet cable without a router
        return ip.startsWith("169.254.");
    }

    public static String computeSha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[32 * 1024];
            try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return toHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IOException("SHA-256 unavailable", ex);
        }
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.2f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(Locale.ROOT, "%.2f GB", gb);
    }
}
