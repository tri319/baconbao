package com.baconbao.host.network;

import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.ControlPayloadCodec.KeyEventPayload;
import com.baconbao.common.protocol.ControlPayloadCodec.MouseButtonPayload;
import com.baconbao.common.protocol.ControlPayloadCodec.MouseMovePayload;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.StreamControlCodec;
import com.baconbao.common.protocol.StreamControlCodec.KeyframeRequest;
import com.baconbao.common.protocol.StreamControlCodec.StartStream;
import com.baconbao.common.protocol.StreamControlCodec.StatsReport;
import com.baconbao.common.protocol.StreamControlCodec.StopStream;
import com.baconbao.common.protocol.StreamControlCodec.StreamControlMessage;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.host.control.RobotInputExecutor;
import com.baconbao.host.stream.AdaptiveController;
import com.baconbao.host.stream.AdaptiveController.QualityLevel;
import com.baconbao.host.stream.ScreenCapturer;
import com.baconbao.host.stream.TileDifferencer;
import com.baconbao.host.stream.UdpStreamSender;
import java.awt.AWTException;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Direct TCP server running on the Host machine.
 * Enforces {@code TCP_NODELAY}, processes incoming control packets, answers {@code PING} with {@code PONG},
 * and guarantees clean input release on {@code EXIT} or connection loss.
 */
public class LanDirectServer {

    public static final int DEFAULT_PORT = 9100;

    public enum ServerState {
        STOPPED,
        LISTENING,
        CONNECTED
    }

    public interface ServerListener {
        void onStateChanged(ServerState state, String detail);

        void onLog(String message);
    }

    private final RobotInputExecutor robotExecutor;
    private final ServerListener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object writeLock = new Object();
    private final AdaptiveController adaptiveController = new AdaptiveController();
    private final TileDifferencer tileDifferencer = new TileDifferencer();

    private volatile int port;
    private volatile ServerSocket serverSocket;
    private volatile Socket activeClientSocket;
    private volatile InetAddress activeClientAddress;
    private volatile DataOutputStream activeOut;
    private UdpStreamSender udpStreamSender;
    private Thread acceptThread;

    public LanDirectServer(RobotInputExecutor robotExecutor, ServerListener listener) {
        this.robotExecutor = Objects.requireNonNull(robotExecutor, "robotExecutor must not be null");
        this.listener = Objects.requireNonNull(listener, "listener must not be null");
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Binds the server socket to {@code listenPort} and starts accepting connections in the background.
     */
    public synchronized void start(int listenPort) throws IOException {
        if (listenPort < 1 || listenPort > 65_535) {
            throw new IllegalArgumentException("Port must be in range 1..65535: " + listenPort);
        }
        if (running.get()) {
            return;
        }

        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(listenPort));

        this.port = listenPort;
        this.serverSocket = ss;
        this.running.set(true);

        listener.onStateChanged(ServerState.LISTENING, "Port " + listenPort);
        listener.onLog("Host TCP server started on port " + listenPort);

        acceptThread = new Thread(this::acceptLoop, "BaconBao-Host-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    /**
     * Stops the server, closes any active client connection, and releases all held inputs.
     */
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        stopUdpStream();
        closeQuietly(activeClientSocket);
        closeQuietly(serverSocket);
        activeClientSocket = null;
        activeClientAddress = null;
        serverSocket = null;
        robotExecutor.releaseAllInputs();

        listener.onStateChanged(ServerState.STOPPED, "");
        listener.onLog("Host TCP server stopped");
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket client = ss.accept();
                handleClient(client);
            } catch (IOException ex) {
                if (running.get()) {
                    listener.onLog("Accept error: " + ex.getMessage());
                }
            }
        }
    }

    private void handleClient(Socket socket) {
        String remoteIp = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
        activeClientSocket = socket;
        activeClientAddress = socket.getInetAddress();

        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);

            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            synchronized (writeLock) {
                activeOut = out;
            }

            listener.onStateChanged(ServerState.CONNECTED, remoteIp);
            listener.onLog("Client connected from " + remoteIp + " (TCP_NODELAY=true)");

            while (running.get() && !socket.isClosed()) {
                TcpPacket packet = TcpCodec.read(in);
                if (!dispatchPacket(packet)) {
                    listener.onLog("Client " + remoteIp + " sent EXIT — closing session cleanly");
                    break;
                }
            }
        } catch (EOFException ex) {
            if (running.get()) {
                listener.onLog("Client " + remoteIp + " disconnected (EOF)");
            }
        } catch (IOException ex) {
            if (running.get()) {
                listener.onLog("Session error with " + remoteIp + ": " + ex.getMessage());
            }
        } finally {
            stopUdpStream();
            synchronized (writeLock) {
                activeOut = null;
            }
            activeClientSocket = null;
            activeClientAddress = null;
            robotExecutor.releaseAllInputs();
            closeQuietly(socket);
            listener.onLog("Session closed and all held inputs released for " + remoteIp);

            if (running.get()) {
                listener.onStateChanged(ServerState.LISTENING, "Port " + port);
            }
        }
    }

    private boolean dispatchPacket(TcpPacket packet) throws IOException {
        try {
            switch (packet.getType()) {
                case MOUSE_MOVE -> {
                    MouseMovePayload move = ControlPayloadCodec.decodeMouseMove(packet.getPayload());
                    robotExecutor.moveMouse(move.normX(), move.normY());
                }
                case MOUSE_BUTTON -> {
                    MouseButtonPayload button = ControlPayloadCodec.decodeMouseButton(packet.getPayload());
                    robotExecutor.mouseButton(button.button(), button.pressed());
                }
                case MOUSE_WHEEL -> {
                    int delta = ControlPayloadCodec.decodeMouseWheel(packet.getPayload());
                    robotExecutor.mouseWheel(delta);
                }
                case KEY_EVENT -> {
                    KeyEventPayload key = ControlPayloadCodec.decodeKeyEvent(packet.getPayload());
                    robotExecutor.keyEvent(key.vkCode(), key.pressed());
                }
                case PING -> {
                    long timestampNanos = ControlPayloadCodec.decodeTimestamp(packet.getPayload());
                    sendPacket(new TcpPacket(
                            PacketType.PONG,
                            ControlPayloadCodec.encodeTimestamp(timestampNanos)));
                }
                case STREAM_CONTROL -> handleStreamControl(packet.getPayload());
                case EXIT -> {
                    return false;
                }
                default -> listener.onLog("Ignored packet type: " + packet.getType());
            }
        } catch (IllegalArgumentException ex) {
            listener.onLog("Ignored malformed " + packet.getType() + " payload: " + ex.getMessage());
        }
        return true;
    }

    private void handleStreamControl(byte[] payload) throws IOException {
        StreamControlMessage message = StreamControlCodec.decode(payload);
        if (message instanceof StartStream start) {
            InetAddress clientAddr = activeClientAddress;
            if (clientAddr == null) {
                return;
            }
            ensureUdpStreamSender().start(start.sessionId(), clientAddr, start.clientUdpPort());
            listener.onLog("UDP screen stream started -> " + clientAddr.getHostAddress()
                    + ":" + start.clientUdpPort() + " (session=" + start.sessionId() + ")");
        } else if (message instanceof StopStream) {
            stopUdpStream();
            listener.onLog("UDP screen stream stopped by client");
        } else if (message instanceof KeyframeRequest) {
            if (udpStreamSender != null) {
                udpStreamSender.requestKeyframe();
            }
            listener.onLog("Keyframe requested by client");
        } else if (message instanceof StatsReport stats) {
            QualityLevel prev = adaptiveController.getCurrentLevel();
            QualityLevel next = adaptiveController.updateStats(stats.rttMs(), stats.packetLossPct());
            if (prev != next) {
                listener.onLog(String.format(
                        Locale.ROOT,
                        "Adaptive quality %s -> %s (RTT=%.1fms, Loss=%.1f%%)",
                        prev,
                        next,
                        stats.rttMs(),
                        stats.packetLossPct()));
            }
        }
    }

    private synchronized UdpStreamSender ensureUdpStreamSender() throws IOException {
        if (udpStreamSender == null) {
            try {
                udpStreamSender = new UdpStreamSender(
                        new ScreenCapturer(),
                        tileDifferencer,
                        adaptiveController,
                        this::sendPacket,
                        listener::onLog);
            } catch (AWTException ex) {
                throw new IOException("Unable to initialize ScreenCapturer: " + ex.getMessage(), ex);
            }
        }
        return udpStreamSender;
    }

    private synchronized void stopUdpStream() {
        if (udpStreamSender != null) {
            udpStreamSender.stop();
        }
    }

    /**
     * Sends a framed packet to the currently connected client if one is active.
     */
    public void sendPacket(TcpPacket packet) throws IOException {
        synchronized (writeLock) {
            if (activeOut != null) {
                TcpCodec.write(activeOut, packet);
            }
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
