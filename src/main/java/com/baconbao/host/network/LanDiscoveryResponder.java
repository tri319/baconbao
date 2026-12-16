package com.baconbao.host.network;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Responds to LAN UDP broadcast discovery probes ({@code "NETPULSE_DISCOVER"})
 * with {@code hostId|hostName|directPort}.
 */
public class LanDiscoveryResponder implements AutoCloseable {

    public static final String DISCOVER_MAGIC = "NETPULSE_DISCOVER";
    public static final int DEFAULT_DISCOVERY_PORT = 9002;

    private final String hostId;
    private final String hostName;
    private final int discoveryPort;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile int directPort;
    private DatagramSocket socket;
    private Thread listenerThread;

    public LanDiscoveryResponder(String hostId, String hostName, int directPort, int discoveryPort) {
        this.hostId = Objects.requireNonNull(hostId, "hostId must not be null");
        this.hostName = (hostName == null || hostName.isBlank()) ? "BaconBao-Host" : hostName.trim();
        this.directPort = directPort;
        this.discoveryPort = discoveryPort;
    }

    public void setDirectPort(int directPort) {
        this.directPort = directPort;
    }

    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }
        DatagramSocket ds = new DatagramSocket(null);
        ds.setReuseAddress(true);
        ds.setBroadcast(true);
        ds.bind(new InetSocketAddress(discoveryPort));

        this.socket = ds;
        this.running.set(true);

        listenerThread = new Thread(this::listenLoop, "BaconBao-LAN-Discovery");
        listenerThread.setDaemon(true);
        listenerThread.start();
    }

    private void listenLoop() {
        byte[] buf = new byte[256];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);

        while (running.get() && socket != null && !socket.isClosed()) {
            try {
                packet.setLength(buf.length);
                socket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                if (DISCOVER_MAGIC.equals(msg)) {
                    byte[] reply = (hostId + "|" + hostName + "|" + directPort)
                            .getBytes(StandardCharsets.UTF_8);
                    DatagramPacket response = new DatagramPacket(
                            reply, reply.length, packet.getSocketAddress());
                    socket.send(response);
                }
            } catch (IOException ex) {
                if (!running.get() || socket == null || socket.isClosed()) {
                    break;
                }
            }
        }
    }

    @Override
    public synchronized void close() {
        running.set(false);
        if (socket != null) {
            socket.close();
            socket = null;
        }
        if (listenerThread != null && listenerThread != Thread.currentThread()) {
            listenerThread.interrupt();
            listenerThread = null;
        }
    }
}
