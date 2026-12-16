package com.baconbao.client.network;

import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.StreamControlCodec;
import com.baconbao.common.protocol.StreamControlCodec.ScreenInfo;
import com.baconbao.common.protocol.StreamControlCodec.StreamControlMessage;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleSupplier;

/**
 * TCP control client for BaconBao.
 * Uses {@code TCP_NODELAY}, measures RTT via 2-second {@code PING/PONG} probes,
 * and applies 60Hz mouse-move coalescing (16ms interval) via {@link AtomicReference}.
 */
public class TcpControlClient {

    public static final int DEFAULT_PORT = 9100;
    public static final int CONNECT_TIMEOUT_MS = 5_000;
    public static final long PING_INTERVAL_SECONDS = 2L;
    public static final long MOUSE_COALESCE_INTERVAL_MS = 16L;
    public static final double AUTO_KEYFRAME_LOSS_THRESHOLD_PCT = 15.0;

    public interface ClientListener {
        void onConnected(String host, int port);

        void onRttUpdated(double rttMs);

        void onPacketsSentUpdated(long packetsSent);

        default void onScreenInfo(int scaledWidth, int scaledHeight, int tileSize) {
        }

        void onDisconnected(String reason);
    }

    private final ClientListener listener;
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean streamingActive = new AtomicBoolean(false);
    private final AtomicReference<int[]> pendingMouseMove = new AtomicReference<>();
    private final AtomicLong packetsSent = new AtomicLong(0);
    private final Object writeLock = new Object();

    private volatile double latestRttMs;
    private volatile DoubleSupplier packetLossSupplier;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private ScheduledExecutorService scheduler;
    private Thread readerThread;

    public TcpControlClient(ClientListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener must not be null");
    }

    public boolean isConnected() {
        return connected.get();
    }

    public long getPacketsSent() {
        return packetsSent.get();
    }

    public double getLatestRttMs() {
        return latestRttMs;
    }

    public void setPacketLossSupplier(DoubleSupplier packetLossSupplier) {
        this.packetLossSupplier = packetLossSupplier;
    }

    /**
     * Connects to the remote Host TCP server with a 5-second timeout and {@code TCP_NODELAY=true}.
     */
    public void connect(String host, int port) throws IOException {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Host IP must not be blank");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Port must be in range 1..65535: " + port);
        }
        if (connected.get()) {
            return;
        }

        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(host.trim(), port), CONNECT_TIMEOUT_MS);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);

            this.socket = sock;
            this.in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            this.out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));
            this.pendingMouseMove.set(null);
            this.packetsSent.set(0);
            this.latestRttMs = 0.0;
            this.streamingActive.set(false);
            this.connected.set(true);

            listener.onConnected(host.trim(), port);
            startSchedulers();
            startReaderThread();
        } catch (IOException ex) {
            closeQuietly(sock);
            throw ex;
        }
    }

    /**
     * Queues the latest normalized pointer coordinates for 60Hz coalesced transmission.
     */
    public void sendMouseMove(int normX, int normY) {
        if (!connected.get()) {
            return;
        }
        pendingMouseMove.set(new int[]{normX, normY});
    }

    /**
     * Flushes any pending pointer position first, then sends a mouse button press or release.
     */
    public void sendMouseButton(int button, boolean pressed) {
        if (!connected.get()) {
            return;
        }
        flushPendingMouseMove();
        sendPacketSafe(new TcpPacket(
                PacketType.MOUSE_BUTTON,
                ControlPayloadCodec.encodeMouseButton(button, pressed)));
    }

    /**
     * Flushes any pending pointer position first, then sends a mouse wheel delta.
     */
    public void sendMouseWheel(int wheelRotation) {
        if (!connected.get()) {
            return;
        }
        flushPendingMouseMove();
        sendPacketSafe(new TcpPacket(
                PacketType.MOUSE_WHEEL,
                ControlPayloadCodec.encodeMouseWheel(wheelRotation)));
    }

    /**
     * Sends a keyboard key press or release event immediately.
     */
    public void sendKeyEvent(int vkCode, boolean pressed) {
        if (!connected.get()) {
            return;
        }
        sendPacketSafe(new TcpPacket(
                PacketType.KEY_EVENT,
                ControlPayloadCodec.encodeKeyEvent(vkCode, pressed)));
    }

    /**
     * Requests the Host to start streaming UDP screen tiles to {@code clientUdpPort}.
     */
    public void sendStartStream(int sessionId, int clientUdpPort) {
        if (!connected.get()) {
            return;
        }
        streamingActive.set(true);
        sendPacketSafe(new TcpPacket(
                PacketType.STREAM_CONTROL,
                StreamControlCodec.encodeStartStream(sessionId, clientUdpPort)));
    }

    /**
     * Requests the Host to stop the active UDP screen stream.
     */
    public void sendStopStream() {
        streamingActive.set(false);
        if (!connected.get()) {
            return;
        }
        sendPacketSafe(new TcpPacket(
                PacketType.STREAM_CONTROL,
                StreamControlCodec.encodeStopStream()));
    }

    /**
     * Requests an immediate full-screen keyframe from the Host.
     */
    public void sendKeyframeRequest() {
        if (!connected.get()) {
            return;
        }
        sendPacketSafe(new TcpPacket(
                PacketType.STREAM_CONTROL,
                StreamControlCodec.encodeKeyframeRequest()));
    }

    /**
     * Sends {@code STOP_STREAM} (if active) and {@code EXIT}, flushes the socket,
     * stops schedulers, and closes the connection cleanly.
     */
    public void disconnect() {
        if (!connected.compareAndSet(true, false)) {
            return;
        }
        boolean wasStreaming = streamingActive.getAndSet(false);
        pendingMouseMove.set(null);

        try {
            synchronized (writeLock) {
                if (out != null) {
                    if (wasStreaming) {
                        TcpCodec.write(out, new TcpPacket(
                                PacketType.STREAM_CONTROL,
                                StreamControlCodec.encodeStopStream()));
                        packetsSent.incrementAndGet();
                    }
                    TcpCodec.write(out, new TcpPacket(PacketType.EXIT));
                    packetsSent.incrementAndGet();
                }
            }
        } catch (IOException ignored) {
        }

        shutdownResources();
        listener.onDisconnected("Disconnected cleanly");
    }

    private void startSchedulers() {
        scheduler = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "BaconBao-Client-Scheduler");
            thread.setDaemon(true);
            return thread;
        });

        scheduler.scheduleAtFixedRate(
                this::sendPing,
                0,
                PING_INTERVAL_SECONDS,
                TimeUnit.SECONDS);

        scheduler.scheduleAtFixedRate(
                this::flushPendingMouseMove,
                MOUSE_COALESCE_INTERVAL_MS,
                MOUSE_COALESCE_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    private void startReaderThread() {
        readerThread = new Thread(this::readLoop, "BaconBao-Client-Reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void readLoop() {
        try {
            while (connected.get() && socket != null && !socket.isClosed()) {
                TcpPacket packet = TcpCodec.read(in);
                if (packet.getType() == PacketType.PONG) {
                    long sentNanos = ControlPayloadCodec.decodeTimestamp(packet.getPayload());
                    double rttMs = Math.max(0.0, (System.nanoTime() - sentNanos) / 1_000_000.0);
                    this.latestRttMs = rttMs;
                    listener.onRttUpdated(rttMs);
                } else if (packet.getType() == PacketType.STREAM_CONTROL) {
                    StreamControlMessage msg = StreamControlCodec.decode(packet.getPayload());
                    if (msg instanceof ScreenInfo info) {
                        listener.onScreenInfo(info.scaledWidth(), info.scaledHeight(), info.tileSize());
                    }
                } else if (packet.getType() == PacketType.EXIT) {
                    closeOnErrorOrRemoteExit("Host ended the session");
                    return;
                }
            }
        } catch (EOFException ex) {
            closeOnErrorOrRemoteExit("Host closed the connection");
        } catch (IOException ex) {
            closeOnErrorOrRemoteExit("Connection lost: " + ex.getMessage());
        } catch (IllegalArgumentException ex) {
            closeOnErrorOrRemoteExit("Protocol error: " + ex.getMessage());
        }
    }

    private void sendPing() {
        if (!connected.get()) {
            return;
        }
        byte[] payload = ControlPayloadCodec.encodeTimestamp(System.nanoTime());
        sendPacketSafe(new TcpPacket(PacketType.PING, payload));

        if (streamingActive.get()) {
            double lossPct = packetLossSupplier != null ? packetLossSupplier.getAsDouble() : 0.0;
            sendPacketSafe(new TcpPacket(
                    PacketType.STREAM_CONTROL,
                    StreamControlCodec.encodeStatsReport((float) latestRttMs, (float) lossPct)));
            if (lossPct > AUTO_KEYFRAME_LOSS_THRESHOLD_PCT) {
                sendKeyframeRequest();
            }
        }
    }

    private void flushPendingMouseMove() {
        if (!connected.get()) {
            return;
        }
        int[] move = pendingMouseMove.getAndSet(null);
        if (move != null) {
            sendPacketSafe(new TcpPacket(
                    PacketType.MOUSE_MOVE,
                    ControlPayloadCodec.encodeMouseMove(move[0], move[1])));
        }
    }

    private void sendPacketSafe(TcpPacket packet) {
        if (!connected.get()) {
            return;
        }
        try {
            long total;
            synchronized (writeLock) {
                if (!connected.get() || out == null) {
                    return;
                }
                TcpCodec.write(out, packet);
                total = packetsSent.incrementAndGet();
            }
            listener.onPacketsSentUpdated(total);
        } catch (IOException ex) {
            closeOnErrorOrRemoteExit("Write error: " + ex.getMessage());
        }
    }

    private void closeOnErrorOrRemoteExit(String reason) {
        if (!connected.compareAndSet(true, false)) {
            return;
        }
        streamingActive.set(false);
        pendingMouseMove.set(null);
        shutdownResources();
        listener.onDisconnected(reason);
    }

    private void shutdownResources() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        synchronized (writeLock) {
            closeQuietly(socket);
            socket = null;
            out = null;
            in = null;
        }
    }

    private static void closeQuietly(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
            }
        }
    }
}
