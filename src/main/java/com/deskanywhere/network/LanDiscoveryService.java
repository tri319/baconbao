package com.deskanywhere.network;

import com.deskanywhere.model.HostInfo;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.util.NetworkUtils;
import java.awt.Dimension;
import java.awt.Toolkit;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * UDP Broadcast LAN Discovery service on port 9502.
 * Allows Clients to discover active Host machines in the same subnet with 1 click.
 */
public final class LanDiscoveryService {

    public static final int DISCOVERY_PORT = 9502;
    private static final String REQ_PREFIX = "DA_DISCOVER_V1|";
    private static final String RES_PREFIX = "DA_HOST_V1|";

    private final AtomicBoolean responderRunning = new AtomicBoolean(false);
    private volatile DatagramSocket responderSocket;
    private Thread responderThread;

    public synchronized void startResponder(
            Supplier<Integer> tcpPortSupplier,
            Supplier<PermissionMode> permissionSupplier,
            Supplier<Boolean> pinRequiredSupplier) {
        stopResponder();
        try {
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.bind(new InetSocketAddress(DISCOVERY_PORT));
            this.responderSocket = ds;
            this.responderRunning.set(true);

            responderThread = new Thread(() -> responderLoop(ds, tcpPortSupplier, permissionSupplier, pinRequiredSupplier),
                    "DeskAnywhere-LAN-Responder");
            responderThread.setDaemon(true);
            responderThread.start();
        } catch (IOException ignored) {
            // Another local instance may already own port 9502 on the same machine
        }
    }

    public synchronized void stopResponder() {
        responderRunning.set(false);
        DatagramSocket ds = this.responderSocket;
        this.responderSocket = null;
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
    }

    private void responderLoop(
            DatagramSocket ds,
            Supplier<Integer> tcpPortSupplier,
            Supplier<PermissionMode> permissionSupplier,
            Supplier<Boolean> pinRequiredSupplier) {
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
                String hostName = sanitize(NetworkUtils.getLocalHostName());
                int tcpPort = tcpPortSupplier.get();
                PermissionMode perm = permissionSupplier.get();
                boolean pinReq = pinRequiredSupplier.get();
                String osName = sanitize(System.getProperty("os.name", "Windows"));
                String preferredLanIp = NetworkUtils.discoverLocalIpv4Addresses().get(0);

                String reply = RES_PREFIX
                        + echoStamp + "|"
                        + hostName + "|"
                        + tcpPort + "|"
                        + screen.width + "|"
                        + screen.height + "|"
                        + perm.getCode() + "|"
                        + osName + "|"
                        + (pinReq ? "1" : "0") + "|"
                        + preferredLanIp;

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

    public static void scanLanAsync(int timeoutMs, Consumer<List<HostInfo>> onCompleted) {
        Thread scanner = new Thread(() -> {
            List<HostInfo> found = scanLanBlocking(timeoutMs);
            if (onCompleted != null) {
                onCompleted.accept(found);
            }
        }, "DeskAnywhere-LAN-Scanner");
        scanner.setDaemon(true);
        scanner.start();
    }

    public static List<HostInfo> scanLanBlocking(int timeoutMs) {
        Map<String, HostInfo> discovered = new LinkedHashMap<>();
        try (DatagramSocket clientSock = new DatagramSocket(0)) {
            clientSock.setBroadcast(true);
            clientSock.setSoTimeout(120);

            long sentNano = System.nanoTime();
            byte[] reqBytes = (REQ_PREFIX + sentNano).getBytes(StandardCharsets.UTF_8);

            for (InetAddress bcast : NetworkUtils.discoverBroadcastAddresses()) {
                try {
                    DatagramPacket req = new DatagramPacket(reqBytes, reqBytes.length, bcast, DISCOVERY_PORT);
                    clientSock.send(req);
                } catch (IOException ignored) {
                }
            }

            long deadline = System.currentTimeMillis() + Math.max(250, timeoutMs);
            byte[] recvBuf = new byte[1024];

            while (System.currentTimeMillis() < deadline) {
                try {
                    DatagramPacket resp = new DatagramPacket(recvBuf, recvBuf.length);
                    clientSock.receive(resp);
                    String text = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
                    if (!text.startsWith(RES_PREFIX)) {
                        continue;
                    }
                    String[] parts = text.substring(RES_PREFIX.length()).split("\\|");
                    if (parts.length < 8) {
                        continue;
                    }
                    long echoNano = Long.parseLong(parts[0]);
                    long rttMs = Math.max(1L, (System.nanoTime() - echoNano) / 1_000_000L);
                    String hostName = parts[1];
                    int tcpPort = Integer.parseInt(parts[2]);
                    int screenW = Integer.parseInt(parts[3]);
                    int screenH = Integer.parseInt(parts[4]);
                    PermissionMode perm = PermissionMode.fromCode(Byte.parseByte(parts[5]));
                    String osName = parts[6];
                    boolean pinReq = "1".equals(parts[7]);

                    String packetIp = resp.getAddress().getHostAddress();
                    if ("127.0.0.1".equals(packetIp) && parts.length >= 9 && !parts[8].isBlank()) {
                        packetIp = parts[8];
                    }

                    String key = packetIp + ":" + tcpPort;
                    discovered.put(key, new HostInfo(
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
        } catch (IOException ignored) {
        }

        List<HostInfo> list = new ArrayList<>(discovered.values());
        list.sort(Comparator.comparingLong(HostInfo::latencyMs));
        return list;
    }

    private static String sanitize(String input) {
        return input == null ? "PC" : input.replace('|', '-').trim();
    }
}
