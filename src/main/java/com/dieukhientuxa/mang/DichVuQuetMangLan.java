package com.dieukhientuxa.mang;

import com.dieukhientuxa.mohinh.ThongTinMayChu;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.tienich.TienIchMang;
import java.awt.Dimension;
import java.awt.Toolkit;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Hybrid Nearby-Computer Discovery Service:
 * 1. Direct LAN UDP Broadcast + Per-Interface Bound Unicast /24 Sweep on port 9502.
 * 2. Same-Wi-Fi Public-WAN Room Beacon (SHA-256 hashed room ID, zero PIN exposure) so 2 laptops
 *    on public Cafe / University Wi-Fi with AP Isolation or Windows Public Firewall still discover each other.
 */
public final class DichVuQuetMangLan {

    public static final int DISCOVERY_PORT = 9502;
    private static final String REQ_PREFIX = "DA_DISCOVER_V1|";
    private static final String RES_PREFIX = "DA_HOST_V1|";
    private static final String WAN_ONLINE_PREFIX = "DA_WAN_V1|";
    private static final String WAN_OFFLINE_PREFIX = "DA_WAN_OFF|";

    private static final HttpClient BEACON_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofMillis(1800))
            .build();

    private static volatile String cachedWanTopic = null;
    private static volatile long cachedWanTopicTimeMs = 0L;

    private final AtomicBoolean responderRunning = new AtomicBoolean(false);
    private final Object beaconWakeLock = new Object();
    private volatile DatagramSocket responderSocket;
    private volatile Supplier<Integer> activePortSupplier;
    private volatile Supplier<CheDoQuyen> activePermSupplier;
    private volatile Supplier<Boolean> activePinReqSupplier;
    private volatile Supplier<String> activeTunnelSupplier = () -> "";
    private Thread responderThread;
    private Thread wanBeaconThread;

    public synchronized void startResponder(
            Supplier<Integer> tcpPortSupplier,
            Supplier<CheDoQuyen> permissionSupplier,
            Supplier<Boolean> pinRequiredSupplier) {
        startResponder(tcpPortSupplier, permissionSupplier, pinRequiredSupplier, () -> "");
    }

    public synchronized void startResponder(
            Supplier<Integer> tcpPortSupplier,
            Supplier<CheDoQuyen> permissionSupplier,
            Supplier<Boolean> pinRequiredSupplier,
            Supplier<String> tunnelDomainSupplier) {
        stopResponder();
        this.activePortSupplier = tcpPortSupplier;
        this.activePermSupplier = permissionSupplier;
        this.activePinReqSupplier = pinRequiredSupplier;
        this.activeTunnelSupplier = tunnelDomainSupplier != null ? tunnelDomainSupplier : () -> "";
        this.responderRunning.set(true);

        try {
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.bind(new InetSocketAddress(DISCOVERY_PORT));
            this.responderSocket = ds;

            responderThread = new Thread(
                    () -> responderLoop(ds, tcpPortSupplier, permissionSupplier, pinRequiredSupplier, this.activeTunnelSupplier),
                    "DieuKhienTuXa-LAN-Responder");
            responderThread.setDaemon(true);
            responderThread.start();
        } catch (IOException ignored) {
            // Another local instance may already own UDP 9502 on the same machine
        }

        wanBeaconThread = new Thread(this::wanPresenceLoop, "DieuKhienTuXa-SameWiFi-Beacon");
        wanBeaconThread.setDaemon(true);
        wanBeaconThread.start();
    }

    public void publishPresenceNow() {
        if (!responderRunning.get()) {
            return;
        }
        synchronized (beaconWakeLock) {
            beaconWakeLock.notifyAll();
        }
    }

    public synchronized void stopResponder() {
        boolean wasRunning = responderRunning.getAndSet(false);
        synchronized (beaconWakeLock) {
            beaconWakeLock.notifyAll();
        }
        DatagramSocket ds = this.responderSocket;
        this.responderSocket = null;
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
        if (wasRunning && activePortSupplier != null) {
            String instanceKey = buildLocalInstanceKey(activePortSupplier.get());
            CompletableFuture.runAsync(() -> publishWanMessage(WAN_OFFLINE_PREFIX + instanceKey));
        }
    }

    private void wanPresenceLoop() {
        while (responderRunning.get()) {
            try {
                publishCurrentHostBeacon();
                synchronized (beaconWakeLock) {
                    if (responderRunning.get()) {
                        beaconWakeLock.wait(35_000L);
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ignored) {
            }
        }
    }

    private void publishCurrentHostBeacon() {
        Supplier<Integer> portSup = this.activePortSupplier;
        Supplier<CheDoQuyen> permSup = this.activePermSupplier;
        Supplier<Boolean> pinSup = this.activePinReqSupplier;
        Supplier<String> tunSup = this.activeTunnelSupplier;
        if (portSup == null || permSup == null || pinSup == null) {
            return;
        }

        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        String hostName = sanitize(TienIchMang.getLocalHostName());
        String lanIp = TienIchMang.discoverLocalIpv4Addresses().get(0);
        int tcpPort = portSup.get();
        CheDoQuyen perm = permSup.get();
        boolean pinReq = pinSup.get();
        String osName = sanitize(System.getProperty("os.name", "Windows"));
        String tunnelDomain = sanitize(tunSup != null ? tunSup.get() : "");
        String instanceKey = buildLocalInstanceKey(tcpPort);

        String payload = WAN_ONLINE_PREFIX
                + instanceKey + "|"
                + hostName + "|"
                + lanIp + "|"
                + tcpPort + "|"
                + screen.width + "|"
                + screen.height + "|"
                + perm.getCode() + "|"
                + osName + "|"
                + (pinReq ? "1" : "0") + "|"
                + tunnelDomain;

        publishWanMessage(payload);
    }

    private static String buildLocalInstanceKey(int tcpPort) {
        String hostName = sanitize(TienIchMang.getLocalHostName());
        String lanIp = TienIchMang.discoverLocalIpv4Addresses().get(0);
        return hostName + "@" + lanIp + ":" + tcpPort;
    }

    private static void publishWanMessage(String payload) {
        try {
            String topic = resolveSameWanRoomTopic();
            if (topic == null || topic.isBlank()) {
                return;
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://ntfy.sh/" + topic))
                    .timeout(Duration.ofMillis(2200))
                    .header("Title", "DA")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            BEACON_HTTP.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        }
    }

    private static String resolveSameWanRoomTopic() {
        long now = System.currentTimeMillis();
        if (cachedWanTopic != null && (now - cachedWanTopicTimeMs) < 300_000L) {
            return cachedWanTopic;
        }
        for (String checkUrl : new String[]{"https://checkip.amazonaws.com", "https://api.ipify.org"}) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(checkUrl))
                        .timeout(Duration.ofMillis(1800))
                        .GET()
                        .build();
                HttpResponse<String> resp = BEACON_HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200 && resp.body() != null) {
                    String wanIp = resp.body().trim();
                    if (!wanIp.isEmpty() && wanIp.length() <= 64) {
                        MessageDigest md = MessageDigest.getInstance("SHA-256");
                        byte[] hash = md.digest(("DieuKhienTuXa-SameWiFi-V2|" + wanIp).getBytes(StandardCharsets.UTF_8));
                        String hex = TienIchMang.toHex(hash).substring(0, 18);
                        cachedWanTopic = "da_near_" + hex;
                        cachedWanTopicTimeMs = now;
                        return cachedWanTopic;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return cachedWanTopic;
    }

    private void responderLoop(
            DatagramSocket ds,
            Supplier<Integer> tcpPortSupplier,
            Supplier<CheDoQuyen> permissionSupplier,
            Supplier<Boolean> pinRequiredSupplier,
            Supplier<String> tunnelSupplier) {
        byte[] buf = new byte[512];
        while (responderRunning.get() && !ds.isClosed()) {
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                ds.receive(pkt);
                String msg = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                if (!msg.startsWith(REQ_PREFIX)) {
                    continue;
                }
                String echoStamp = msg.substring(REQ_PREFIX.length()).trim();
                Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
                String hostName = sanitize(TienIchMang.getLocalHostName());
                int tcpPort = tcpPortSupplier.get();
                CheDoQuyen perm = permissionSupplier.get();
                boolean pinReq = pinRequiredSupplier.get();
                String osName = sanitize(System.getProperty("os.name", "Windows"));
                String preferredLanIp = TienIchMang.discoverLocalIpv4Addresses().get(0);
                String tunnelDom = sanitize(tunnelSupplier != null ? tunnelSupplier.get() : "");

                String reply = RES_PREFIX
                        + echoStamp + "|"
                        + hostName + "|"
                        + tcpPort + "|"
                        + screen.width + "|"
                        + screen.height + "|"
                        + perm.getCode() + "|"
                        + osName + "|"
                        + (pinReq ? "1" : "0") + "|"
                        + preferredLanIp + "|"
                        + tunnelDom;

                byte[] outBytes = reply.getBytes(StandardCharsets.UTF_8);
                DatagramPacket outPkt = new DatagramPacket(outBytes, outBytes.length, pkt.getSocketAddress());
                ds.send(outPkt);
            } catch (IOException ex) {
                if (!responderRunning.get()) {
                    break;
                }
            }
        }
    }

    public static void scanLanAsync(int timeoutMs, Consumer<List<ThongTinMayChu>> onCompleted) {
        Thread scanner = new Thread(() -> {
            List<ThongTinMayChu> found = scanLanBlocking(timeoutMs);
            if (onCompleted != null) {
                onCompleted.accept(found);
            }
        }, "DieuKhienTuXa-LAN-Scanner");
        scanner.setDaemon(true);
        scanner.start();
    }

    public static List<ThongTinMayChu> scanLanBlocking(int timeoutMs) {
        boolean includeWanRoom = timeoutMs >= 600;
        CompletableFuture<List<WanPeerRecord>> wanFuture = includeWanRoom
                ? CompletableFuture.supplyAsync(DichVuQuetMangLan::pollSameWanRoomPeers)
                : CompletableFuture.completedFuture(List.of());

        Map<String, ThongTinMayChu> discovered = scanDirectUdpBlocking(timeoutMs);

        if (includeWanRoom) {
            try {
                List<WanPeerRecord> wanPeers = wanFuture.get(2200, TimeUnit.MILLISECONDS);
                Set<String> knownHostLanKeys = new HashSet<>();
                for (ThongTinMayChu h : discovered.values()) {
                    knownHostLanKeys.add(h.hostName().toLowerCase() + "|" + h.ipAddress());
                }

                for (WanPeerRecord wp : wanPeers) {
                    if (knownHostLanKeys.contains(wp.hostName.toLowerCase() + "|" + wp.lanIp)) {
                        continue;
                    }
                    // 1. If peer has Cross-Network Tunnel ON, we can connect immediately across AP Isolation!
                    if (wp.tunnelDomain != null && !wp.tunnelDomain.isBlank()) {
                        String key = wp.tunnelDomain + ":443";
                        discovered.put(key, new ThongTinMayChu(
                                wp.hostName,
                                wp.tunnelDomain,
                                443,
                                wp.screenW,
                                wp.screenH,
                                wp.perm,
                                wp.osName,
                                wp.pinReq,
                                45L,
                                System.currentTimeMillis()
                        ));
                        continue;
                    }
                    // 2. Otherwise probe direct TCP port quickly (in case Firewall only blocked UDP 9502)
                    long tcpRtt = probeTcpReachableMs(wp.lanIp, wp.tcpPort, 280);
                    if (tcpRtt > 0) {
                        String key = wp.lanIp + ":" + wp.tcpPort;
                        discovered.put(key, new ThongTinMayChu(
                                wp.hostName,
                                wp.lanIp,
                                wp.tcpPort,
                                wp.screenW,
                                wp.screenH,
                                wp.perm,
                                wp.osName,
                                wp.pinReq,
                                tcpRtt,
                                System.currentTimeMillis()
                        ));
                    } else {
                        // 3. Router has AP Isolation & peer has not enabled Cross-Network yet — still display peer clearly!
                        String key = wp.lanIp + ":0";
                        discovered.put(key, new ThongTinMayChu(
                                wp.hostName,
                                wp.lanIp,
                                0,
                                wp.screenW,
                                wp.screenH,
                                wp.perm,
                                wp.osName,
                                wp.pinReq,
                                0L,
                                System.currentTimeMillis()
                        ));
                    }
                }
            } catch (Exception ignored) {
            }
        }

        String myHost = TienIchMang.getLocalHostName();
        Set<String> myIps = new HashSet<>(TienIchMang.discoverLocalIpv4Addresses());
        myIps.add("127.0.0.1");

        List<ThongTinMayChu> list = new ArrayList<>(discovered.values());
        // Sort OTHER nearby computers FIRST at the top, and place own machine at the bottom
        list.sort(Comparator
                .comparing((ThongTinMayChu h) -> isSelfHost(h, myHost, myIps))
                .thenComparingLong(h -> h.latencyMs() <= 0 ? 9999L : h.latencyMs()));
        return list;
    }

    private static boolean isSelfHost(ThongTinMayChu h, String myHost, Set<String> myIps) {
        return h.hostName().equalsIgnoreCase(myHost) && myIps.contains(h.ipAddress());
    }

    private static long probeTcpReachableMs(String ip, int port, int timeoutMs) {
        if (ip == null || ip.isBlank() || port <= 0) {
            return -1L;
        }
        long start = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
        } catch (IOException ex) {
            return -1L;
        }
    }

    private static Map<String, ThongTinMayChu> scanDirectUdpBlocking(int timeoutMs) {
        Map<String, ThongTinMayChu> discovered = new LinkedHashMap<>();
        List<DatagramSocket> sockets = new ArrayList<>();
        try {
            DatagramSocket anySock = new DatagramSocket(0);
            anySock.setBroadcast(true);
            anySock.setSoTimeout(80);
            sockets.add(anySock);

            List<String> localIps = TienIchMang.discoverLocalIpv4Addresses();
            for (String lip : localIps) {
                if (!"127.0.0.1".equals(lip)) {
                    try {
                        DatagramSocket bound = new DatagramSocket(new InetSocketAddress(InetAddress.getByName(lip), 0));
                        bound.setBroadcast(true);
                        bound.setSoTimeout(80);
                        sockets.add(bound);
                    } catch (IOException ignored) {
                    }
                }
            }

            long sentNano = System.nanoTime();
            byte[] reqBytes = (REQ_PREFIX + sentNano).getBytes(StandardCharsets.UTF_8);

            // A. Send Broadcasts across all interfaces
            for (InetAddress bcast : TienIchMang.discoverBroadcastAddresses()) {
                for (DatagramSocket sock : sockets) {
                    try {
                        sock.send(new DatagramPacket(reqBytes, reqBytes.length, bcast, DISCOVERY_PORT));
                    } catch (IOException ignored) {
                    }
                }
            }

            // B. Fast Unicast /24 sweep on primary Wi-Fi/Hotspot interface (defeats Wi-Fi Broadcast Filtering!)
            if (!localIps.isEmpty()) {
                String primaryIp = localIps.get(0);
                int lastDot = primaryIp.lastIndexOf('.');
                if (lastDot > 0 && !"127.0.0.1".equals(primaryIp)) {
                    String prefix = primaryIp.substring(0, lastDot + 1);
                    DatagramSocket sweepSock = sockets.size() > 1 ? sockets.get(1) : anySock;
                    for (int host = 1; host <= 254; host++) {
                        try {
                            InetAddress target = InetAddress.getByName(prefix + host);
                            sweepSock.send(new DatagramPacket(reqBytes, reqBytes.length, target, DISCOVERY_PORT));
                        } catch (IOException ignored) {
                        }
                    }
                }
            }

            long deadline = System.currentTimeMillis() + Math.max(250, timeoutMs);
            byte[] recvBuf = new byte[1024];

            while (System.currentTimeMillis() < deadline) {
                for (DatagramSocket sock : sockets) {
                    try {
                        DatagramPacket resp = new DatagramPacket(recvBuf, recvBuf.length);
                        sock.receive(resp);
                        String text = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
                        if (!text.startsWith(RES_PREFIX)) {
                            continue;
                        }
                        String[] parts = text.substring(RES_PREFIX.length()).split("\\|", -1);
                        if (parts.length < 8) {
                            continue;
                        }
                        long echoNano = Long.parseLong(parts[0]);
                        long rttMs = Math.max(1L, (System.nanoTime() - echoNano) / 1_000_000L);
                        String hostName = parts[1];
                        int tcpPort = Integer.parseInt(parts[2]);
                        int screenW = Integer.parseInt(parts[3]);
                        int screenH = Integer.parseInt(parts[4]);
                        CheDoQuyen perm = CheDoQuyen.fromCode(Byte.parseByte(parts[5]));
                        String osName = parts[6];
                        boolean pinReq = "1".equals(parts[7]);

                        String packetIp = resp.getAddress().getHostAddress();
                        if ("127.0.0.1".equals(packetIp) && parts.length >= 9 && !parts[8].isBlank()) {
                            packetIp = parts[8];
                        }

                        String key = packetIp + ":" + tcpPort;
                        discovered.put(key, new ThongTinMayChu(
                                hostName,
                                packetIp,
                                tcpPort,
                                screenW,
                                screenH,
                                perm,
                                osName,
                                pinReq,
                                rttMs,
                                System.currentTimeMillis()
                        ));
                    } catch (SocketTimeoutException ignored) {
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            for (DatagramSocket s : sockets) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
        }
        return discovered;
    }

    private record WanPeerRecord(
            String instanceKey,
            String hostName,
            String lanIp,
            int tcpPort,
            int screenW,
            int screenH,
            CheDoQuyen perm,
            String osName,
            boolean pinReq,
            String tunnelDomain
    ) {
    }

    private static List<WanPeerRecord> pollSameWanRoomPeers() {
        Map<String, WanPeerRecord> activePeers = new LinkedHashMap<>();
        try {
            String topic = resolveSameWanRoomTopic();
            if (topic == null || topic.isBlank()) {
                return List.of();
            }
            HttpRequest req = HttpRequest.newBuilder(
                    URI.create("https://ntfy.sh/" + topic + "/raw?poll=1&since=95s"))
                    .timeout(Duration.ofMillis(1900))
                    .GET()
                    .build();
            HttpResponse<String> resp = BEACON_HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200 || resp.body() == null) {
                return List.of();
            }
            String[] lines = resp.body().split("\\r?\\n");
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.startsWith(WAN_OFFLINE_PREFIX)) {
                    String key = trimmed.substring(WAN_OFFLINE_PREFIX.length()).trim();
                    activePeers.remove(key);
                } else if (trimmed.startsWith(WAN_ONLINE_PREFIX)) {
                    String[] p = trimmed.substring(WAN_ONLINE_PREFIX.length()).split("\\|", -1);
                    if (p.length >= 9) {
                        String key = p[0];
                        String hostName = p[1];
                        String lanIp = p[2];
                        int tcpPort = Integer.parseInt(p[3]);
                        int sw = Integer.parseInt(p[4]);
                        int sh = Integer.parseInt(p[5]);
                        CheDoQuyen perm = CheDoQuyen.fromCode(Byte.parseByte(p[6]));
                        String os = p[7];
                        boolean pinReq = "1".equals(p[8]);
                        String tunnelDom = p.length >= 10 ? p[9] : "";
                        activePeers.put(key, new WanPeerRecord(
                                key, hostName, lanIp, tcpPort, sw, sh, perm, os, pinReq, tunnelDom
                        ));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(activePeers.values());
    }

    private static String sanitize(String input) {
        return input == null ? "" : input.replace('|', '-').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
