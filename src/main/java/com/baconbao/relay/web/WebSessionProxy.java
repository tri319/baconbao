package com.baconbao.relay.web;

import com.baconbao.client.stream.TileAssembler;
import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.SignalingPayloadCodec;
import com.baconbao.common.protocol.SignalingPayloadCodec.P2pCandidate;
import com.baconbao.common.protocol.SignalingPayloadCodec.SessionDecision;
import com.baconbao.common.protocol.StreamControlCodec;
import com.baconbao.common.protocol.StreamControlCodec.ScreenInfo;
import com.baconbao.common.protocol.StreamControlCodec.StreamControlMessage;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpCodec;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.common.protocol.UdpTilePacket;
import com.baconbao.common.security.SecureTcpChannel;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import org.java_websocket.WebSocket;
import org.java_websocket.exceptions.WebsocketNotConnectedException;

/**
 * Bridges a single browser WebSocket connection to an internal Relay session
 * (loopback TCP + ephemeral UDP + E2EE AES-256-GCM + {@link TileAssembler}),
 * emitting compact binary tile frames {@code [2B tileX][2B tileY][JPEG bytes]}.
 */
public class WebSessionProxy implements AutoCloseable {

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int UDP_RECEIVE_BUFFER = 2 * 1024 * 1024;
    private static final int UDP_SOCKET_TIMEOUT_MS = 200;

    public record BinaryTileFrame(int tileX, int tileY, byte[] jpegBytes) {
    }

    private final WebSocket webSocket;
    private final int relayTcpPort;
    private final int relayUdpPort;
    private final SecureTcpChannel secureChannel = new SecureTcpChannel();
    private final Object writeLock = new Object();
    private final AtomicBoolean active = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile int sessionId;
    private volatile PermissionLevel grantedPermission = PermissionLevel.FULL_CONTROL;
    private volatile double latestRttMs;

    private Socket tcpSocket;
    private DataInputStream tcpIn;
    private DataOutputStream tcpOut;
    private DatagramSocket udpSocket;
    private TileAssembler tileAssembler;
    private ScheduledExecutorService scheduler;
    private Thread tcpReaderThread;
    private Thread udpReaderThread;

    public WebSessionProxy(WebSocket webSocket, int relayTcpPort, int relayUdpPort) {
        this.webSocket = Objects.requireNonNull(webSocket, "webSocket must not be null");
        this.relayTcpPort = relayTcpPort;
        this.relayUdpPort = relayUdpPort;
    }

    /**
     * Packs {@code [2B unsigned short tileX][2B unsigned short tileY][N bytes JPEG]} in Big-Endian.
     */
    public static byte[] encodeBinaryTileFrame(int tileX, int tileY, byte[] jpegBytes) {
        if (tileX < 0 || tileX > 0xFFFF || tileY < 0 || tileY > 0xFFFF) {
            throw new IllegalArgumentException("Tile coordinates out of uint16 range: " + tileX + "," + tileY);
        }
        byte[] data = (jpegBytes == null) ? new byte[0] : jpegBytes;
        return ByteBuffer.allocate(4 + data.length)
                .order(ByteOrder.BIG_ENDIAN)
                .putShort((short) tileX)
                .putShort((short) tileY)
                .put(data)
                .array();
    }

    /**
     * Decodes a WebSocket binary tile frame back into {@link BinaryTileFrame}.
     */
    public static BinaryTileFrame decodeBinaryTileFrame(byte[] frame) {
        if (frame == null || frame.length < 4) {
            throw new IllegalArgumentException("Binary tile frame must be at least 4 bytes");
        }
        ByteBuffer bb = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN);
        int tileX = bb.getShort() & 0xFFFF;
        int tileY = bb.getShort() & 0xFFFF;
        byte[] jpeg = new byte[frame.length - 4];
        bb.get(jpeg);
        return new BinaryTileFrame(tileX, tileY, jpeg);
    }

    public void onWebSocketMessage(String jsonText) {
        if (closed.get() || jsonText == null || jsonText.isBlank()) {
            return;
        }
        String type = extractJsonString(jsonText, "type");
        if (type == null) {
            return;
        }

        switch (type) {
            case "CONNECT" -> startConnectAsync(jsonText);
            case "MOUSE_MOVE" -> {
                if (canControl()) {
                    int nx = clampUint16(extractJsonInt(jsonText, "nx", 0));
                    int ny = clampUint16(extractJsonInt(jsonText, "ny", 0));
                    sendTcpPacketQuietly(new TcpPacket(
                            PacketType.MOUSE_MOVE,
                            ControlPayloadCodec.encodeMouseMove(nx, ny)));
                }
            }
            case "MOUSE_BTN" -> {
                if (canControl()) {
                    int btn = extractJsonInt(jsonText, "btn", 1);
                    boolean down = extractJsonBoolean(jsonText, "down", true);
                    if (btn >= 1 && btn <= 3) {
                        sendTcpPacketQuietly(new TcpPacket(
                                PacketType.MOUSE_BUTTON,
                                ControlPayloadCodec.encodeMouseButton(btn, down)));
                    }
                }
            }
            case "MOUSE_WHEEL" -> {
                if (canControl()) {
                    int delta = extractJsonInt(jsonText, "delta", 0);
                    if (delta != 0) {
                        sendTcpPacketQuietly(new TcpPacket(
                                PacketType.MOUSE_WHEEL,
                                ControlPayloadCodec.encodeMouseWheel(
                                        Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, delta)))));
                    }
                }
            }
            case "KEY" -> {
                if (canControl()) {
                    int vk = extractJsonInt(jsonText, "vk", 0);
                    boolean down = extractJsonBoolean(jsonText, "down", true);
                    if (vk > 0) {
                        sendTcpPacketQuietly(new TcpPacket(
                                PacketType.KEY_EVENT,
                                ControlPayloadCodec.encodeKeyEvent(vk, down)));
                    }
                }
            }
            case "KEYFRAME" -> {
                if (active.get()) {
                    sendTcpPacketQuietly(new TcpPacket(
                            PacketType.STREAM_CONTROL,
                            StreamControlCodec.encodeKeyframeRequest()));
                }
            }
            case "DISCONNECT" -> close();
            default -> {
            }
        }
    }

    private void startConnectAsync(String jsonText) {
        if (active.get() || tcpSocket != null) {
            return;
        }
        String rawHostId = extractJsonString(jsonText, "hostId");
        String pin = extractJsonString(jsonText, "pin");
        String clientName = extractJsonString(jsonText, "clientName");

        String hostId = (rawHostId == null) ? "" : rawHostId.replaceAll("\\s+", "");
        String safePin = (pin == null) ? "" : pin.trim();
        String safeClient = (clientName == null || clientName.isBlank()) ? "Mobile Web" : clientName.trim();

        if (hostId.isEmpty() || safePin.isEmpty()) {
            sendTextJson("{\"type\":\"SESSION_ERR\",\"reason\":\"Host ID and PIN are required\"}");
            return;
        }

        Thread connectThread = new Thread(() -> connectToRelay(hostId, safePin, safeClient),
                "BaconBao-WebProxy-Connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    private void connectToRelay(String hostId, String pin, String clientName) {
        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress("127.0.0.1", relayTcpPort), CONNECT_TIMEOUT_MS);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);

            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

            synchronized (writeLock) {
                this.tcpSocket = sock;
                this.tcpIn = in;
                this.tcpOut = out;
            }

            secureChannel.write(out, new TcpPacket(
                    PacketType.SESSION_REQ,
                    SignalingPayloadCodec.encodeSessionRequest(
                            hostId, pin, clientName, SignalingPayloadCodec.PERMISSION_FULL_CONTROL)));

            TcpPacket reply = secureChannel.read(in);
            if (reply.getType() != PacketType.SESSION_DECISION) {
                throw new IOException("Unexpected signaling response: " + reply.getType());
            }

            SessionDecision decision = SignalingPayloadCodec.decodeSessionDecision(reply.getPayload());
            if (!decision.accepted()) {
                sendTextJson("{\"type\":\"SESSION_ERR\",\"reason\":\""
                        + escapeJson(decision.reason()) + "\"}");
                closeInternal(false);
                return;
            }

            this.sessionId = decision.sessionId();
            this.grantedPermission = SignalingPayloadCodec.toPermissionLevel(decision.grantedPermission());

            try {
                SecretKey key = SecureTcpChannel.deriveSessionKey(pin, decision.sessionId());
                secureChannel.enableEncryption(key);
            } catch (GeneralSecurityException ex) {
                throw new IOException("Failed to derive E2EE session key", ex);
            }

            this.tileAssembler = TileAssembler.forRawJpeg((tileX, tileY, jpegBytes, isKeyframe) -> {
                if (active.get() && webSocket.isOpen()) {
                    try {
                        webSocket.send(encodeBinaryTileFrame(tileX, tileY, jpegBytes));
                    } catch (WebsocketNotConnectedException ignored) {
                    }
                }
            });

            DatagramSocket ds = new DatagramSocket(0);
            ds.setReceiveBufferSize(UDP_RECEIVE_BUFFER);
            ds.setSoTimeout(UDP_SOCKET_TIMEOUT_MS);
            this.udpSocket = ds;
            this.active.set(true);

            sendTextJson("{\"type\":\"SESSION_OK\",\"permission\":\""
                    + grantedPermission.name() + "\",\"screenW\":0,\"screenH\":0}");

            startUdpReader(ds);
            startTcpReader(in);
            startSchedulers(decision.sessionId(), ds);

            sendTcpPacketQuietly(new TcpPacket(
                    PacketType.STREAM_CONTROL,
                    StreamControlCodec.encodeStartStream(decision.sessionId(), ds.getLocalPort())));
        } catch (IOException ex) {
            if (!closed.get()) {
                sendTextJson("{\"type\":\"SESSION_ERR\",\"reason\":\""
                        + escapeJson(ex.getMessage()) + "\"}");
            }
            closeInternal(false);
        }
    }

    private void startUdpReader(DatagramSocket ds) {
        udpReaderThread = new Thread(() -> {
            byte[] buf = new byte[2048];
            DatagramPacket dp = new DatagramPacket(buf, buf.length);
            while (active.get() && !ds.isClosed()) {
                try {
                    dp.setLength(buf.length);
                    ds.receive(dp);
                    int len = dp.getLength();
                    if (UdpPunchPacket.isPunchPacket(buf, len)) {
                        UdpPunchPacket punch = UdpPunchPacket.decode(buf, len);
                        if (punch.subType() == UdpPunchPacket.SUBTYPE_PUNCH_PROBE
                                && dp.getSocketAddress() instanceof InetSocketAddress sender) {
                            byte[] ack = new UdpPunchPacket(
                                    sessionId,
                                    UdpPunchPacket.ROLE_CLIENT,
                                    UdpPunchPacket.SUBTYPE_PUNCH_ACK).encode();
                            ds.send(new DatagramPacket(ack, ack.length, sender));
                        }
                        continue;
                    }
                    UdpTilePacket tilePacket = UdpCodec.decode(buf, len);
                    if (tileAssembler != null) {
                        tileAssembler.accept(tilePacket, len);
                    }
                } catch (SocketTimeoutException ex) {
                    if (tileAssembler != null) {
                        tileAssembler.cleanupExpired();
                    }
                } catch (IllegalArgumentException ignored) {
                } catch (IOException ex) {
                    if (!active.get() || ds.isClosed()) {
                        break;
                    }
                }
            }
        }, "BaconBao-WebProxy-UDP");
        udpReaderThread.setDaemon(true);
        udpReaderThread.start();
    }

    private void startTcpReader(DataInputStream in) {
        tcpReaderThread = new Thread(() -> {
            try {
                while (active.get() && tcpSocket != null && !tcpSocket.isClosed()) {
                    TcpPacket packet = secureChannel.read(in);
                    switch (packet.getType()) {
                        case PONG -> {
                            long sentNanos = ControlPayloadCodec.decodeTimestamp(packet.getPayload());
                            this.latestRttMs = Math.max(0.0, (System.nanoTime() - sentNanos) / 1_000_000.0);
                        }
                        case STREAM_CONTROL -> {
                            StreamControlMessage msg = StreamControlCodec.decode(packet.getPayload());
                            if (msg instanceof ScreenInfo info) {
                                sendTextJson("{\"type\":\"SCREEN_INFO\",\"width\":" + info.scaledWidth()
                                        + ",\"height\":" + info.scaledHeight() + "}");
                            }
                        }
                        case P2P_CANDIDATE -> {
                            P2pCandidate candidate = SignalingPayloadCodec.decodeP2pCandidate(packet.getPayload());
                            InetSocketAddress peerAddr = new InetSocketAddress(
                                    candidate.peerPublicIp(), candidate.peerPublicUdpPort());
                            byte[] probe = new UdpPunchPacket(
                                    sessionId,
                                    UdpPunchPacket.ROLE_CLIENT,
                                    UdpPunchPacket.SUBTYPE_PUNCH_PROBE).encode();
                            DatagramSocket ds = this.udpSocket;
                            if (ds != null && !ds.isClosed()) {
                                ds.send(new DatagramPacket(probe, probe.length, peerAddr));
                            }
                        }
                        case EXIT -> {
                            sendTextJson("{\"type\":\"SESSION_ERR\",\"reason\":\"Host ended session\"}");
                            closeInternal(false);
                            return;
                        }
                        default -> {
                        }
                    }
                }
            } catch (EOFException ex) {
                if (active.get()) {
                    sendTextJson("{\"type\":\"SESSION_ERR\",\"reason\":\"Connection closed by Host\"}");
                    closeInternal(false);
                }
            } catch (IOException ex) {
                if (active.get()) {
                    sendTextJson("{\"type\":\"SESSION_ERR\",\"reason\":\""
                            + escapeJson(ex.getMessage()) + "\"}");
                    closeInternal(false);
                }
            }
        }, "BaconBao-WebProxy-TCP");
        tcpReaderThread.setDaemon(true);
        tcpReaderThread.start();
    }

    private void startSchedulers(int activeSessionId, DatagramSocket ds) {
        InetSocketAddress relayUdpAddr = new InetSocketAddress("127.0.0.1", relayUdpPort);
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BaconBao-WebProxy-Timer");
            t.setDaemon(true);
            return t;
        });

        byte[] regUdp = new UdpPunchPacket(
                activeSessionId,
                UdpPunchPacket.ROLE_CLIENT,
                UdpPunchPacket.SUBTYPE_REGISTER_UDP).encode();
        for (int i = 0; i < 3; i++) {
            scheduler.schedule(() -> {
                if (active.get() && !ds.isClosed()) {
                    try {
                        ds.send(new DatagramPacket(regUdp, regUdp.length, relayUdpAddr));
                    } catch (IOException ignored) {
                    }
                }
            }, i * 100L, TimeUnit.MILLISECONDS);
        }

        scheduler.scheduleAtFixedRate(() -> {
            if (!active.get()) {
                return;
            }
            sendTcpPacketQuietly(new TcpPacket(
                    PacketType.PING,
                    ControlPayloadCodec.encodeTimestamp(System.nanoTime())));

            TileAssembler assembler = this.tileAssembler;
            if (assembler != null) {
                NetworkStats stats = assembler.snapshotStats(latestRttMs, NetworkStats.MODE_RELAY);
                sendTcpPacketQuietly(new TcpPacket(
                        PacketType.STREAM_CONTROL,
                        StreamControlCodec.encodeStatsReport(
                                (float) latestRttMs, (float) stats.packetLossPct())));
                if (stats.packetLossPct() > 15.0) {
                    sendTcpPacketQuietly(new TcpPacket(
                            PacketType.STREAM_CONTROL,
                            StreamControlCodec.encodeKeyframeRequest()));
                }
                sendTextJson(String.format(
                        Locale.ROOT,
                        "{\"type\":\"STATS\",\"fps\":%.1f,\"rttMs\":%d,\"bitrateKBps\":%.1f}",
                        stats.fps(),
                        stats.rttMs(),
                        stats.bitrateKBps()));
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    private boolean canControl() {
        return active.get() && grantedPermission == PermissionLevel.FULL_CONTROL;
    }

    private void sendTcpPacketQuietly(TcpPacket packet) {
        try {
            synchronized (writeLock) {
                if (tcpOut != null && tcpSocket != null && !tcpSocket.isClosed()) {
                    secureChannel.write(tcpOut, packet);
                }
            }
        } catch (IOException ex) {
            closeInternal(false);
        }
    }

    private void sendTextJson(String json) {
        if (webSocket.isOpen()) {
            try {
                webSocket.send(json);
            } catch (WebsocketNotConnectedException ignored) {
            }
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            closeInternal(true);
        }
    }

    private void closeInternal(boolean sendExit) {
        boolean wasActive = active.getAndSet(false);
        if (sendExit && wasActive) {
            try {
                synchronized (writeLock) {
                    if (tcpOut != null && tcpSocket != null && !tcpSocket.isClosed()) {
                        secureChannel.write(tcpOut, new TcpPacket(
                                PacketType.STREAM_CONTROL,
                                StreamControlCodec.encodeStopStream()));
                        secureChannel.write(tcpOut, new TcpPacket(PacketType.EXIT));
                    }
                }
            } catch (IOException ignored) {
            }
        }

        secureChannel.disableEncryption();
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        if (udpSocket != null) {
            udpSocket.close();
            udpSocket = null;
        }
        synchronized (writeLock) {
            closeQuietly(tcpSocket);
            tcpSocket = null;
            tcpOut = null;
            tcpIn = null;
        }
        if (tileAssembler != null) {
            tileAssembler.reset();
            tileAssembler = null;
        }
    }

    private static int clampUint16(int val) {
        return Math.max(0, Math.min(65_535, val));
    }

    private static String extractJsonString(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
        Matcher m = p.matcher(json);
        if (!m.find()) {
            return null;
        }
        return m.group(1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\");
    }

    private static int extractJsonInt(String json, String key, int fallback) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)");
        Matcher m = p.matcher(json);
        if (!m.find()) {
            return fallback;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean extractJsonBoolean(String json, String key, boolean fallback) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)");
        Matcher m = p.matcher(json);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : fallback;
    }

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ");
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
