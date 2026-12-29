package com.dieukhientuxa.maykhach;

import com.dieukhientuxa.amthanh.BoXuLyDamThoai;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.mang.BoTruyenTepTin;
import com.dieukhientuxa.mang.LuongDauVaoHangDoi;
import com.dieukhientuxa.giaothuc.LoaiGoiTin;
import com.dieukhientuxa.giaothuc.KhungGoiTcp;
import com.dieukhientuxa.baomat.MaHoaPhien;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import com.dieukhientuxa.tienich.TienIchMang;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Remote Controller session (Client - Máy điều khiển).
 * Supports TWO seamless transport modes:
 * 1. Direct LAN Mode: TCP {@link Socket} + UDP {@link BoThuManHinh} (ultra-low latency).
 * 2. Cross-Network Internet Mode: Encrypted TLS 1.3 WebSocket ({@code wss://<domain>/ws-desktop})
 *    allowing 2 machines on completely different Wi-Fi / 4G networks to connect without VPN or router config.
 */
public final class PhienMayKhach {

    public interface SessionObserver {
        void onConnected(String remoteHostName, String remoteIp, int tcpPort, int screenW, int screenH, CheDoQuyen grantedMode);

        void onConnectFailed(String reason);

        void onFrameUpdated(BufferedImage canvas);

        void onPermissionChanged(CheDoQuyen newMode);

        void onChatReceived(String sender, String message, long timestamp);

        void onClipboardReceived(String text);

        default void onMonitorChanged(int monitorIndex, int screenW, int screenH, int totalOptions, String label) {
        }

        default void onPrivacyModeChanged(boolean active) {
        }

        default void onVoiceStateChanged(boolean active, String detail) {
        }

        void onDisconnected(String reason);
    }

    private static final HttpClient SHARED_TUNNEL_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final KhoNhatKyHeThong auditLog;
    private final SessionObserver observer;
    private final BoTruyenTepTin.TransferObserver transferObserver;
    private final BoThuManHinh tileReceiver;
    private final BoXuLyDamThoai voiceEngine = new BoXuLyDamThoai(this::sendEncryptedAudioPacket);
    private final AtomicLong receivedAudioFrames = new AtomicLong(0);
    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final Object writeLock = new Object();
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> priorityControlQueue =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final BlockingQueue<Runnable> controlQueue = new LinkedBlockingQueue<>(512);
    private final AtomicReference<int[]> pendingMouseMove = new AtomicReference<>();

    private volatile long lastInboundActivityNs = 0L;
    private volatile Closeable activeTransport;
    private volatile DataOutputStream outStream;
    private volatile MaHoaPhien sessionCrypto;
    private volatile BoTruyenTepTin fileEngine;
    private volatile Thread controlDispatchThread;
    private volatile CheDoQuyen permissionMode = CheDoQuyen.FULL_CONTROL;
    private volatile String remoteHostName = "";
    private volatile String remoteEndpoint = "";
    private volatile int remoteScreenW = 1920;
    private volatile int remoteScreenH = 1080;
    private volatile int monitorChoicesCount = 1;
    private volatile String activeMonitorLabel = "Màn hình 1";
    private volatile boolean remotePrivacyActive = false;
    private volatile double rttMs = 0.0;
    private volatile long lastMouseMoveSentNs = 0L;

    public PhienMayKhach(
            KhoNhatKyHeThong auditLog,
            SessionObserver observer,
            BoTruyenTepTin.TransferObserver transferObserver) {
        this.auditLog = auditLog;
        this.observer = observer;
        this.transferObserver = transferObserver;
        this.tileReceiver = new BoThuManHinh(img -> {
            if (this.observer != null) {
                this.observer.onFrameUpdated(img);
            }
        });
    }

    public boolean isConnected() {
        return connected.get();
    }

    public CheDoQuyen getPermissionMode() {
        return permissionMode;
    }

    public String getRemoteHostName() {
        return remoteHostName;
    }

    public String getRemoteEndpoint() {
        return remoteEndpoint;
    }

    public int getRemoteScreenW() {
        return remoteScreenW;
    }

    public int getRemoteScreenH() {
        return remoteScreenH;
    }

    public boolean isEndToEndEncrypted() {
        return sessionCrypto != null;
    }

    public String getE2eeFingerprint() {
        MaHoaPhien c = this.sessionCrypto;
        return c != null ? c.getFingerprintShort() : "";
    }

    public int getMonitorChoicesCount() {
        return monitorChoicesCount;
    }

    public String getActiveMonitorLabel() {
        return activeMonitorLabel;
    }

    public boolean isRemotePrivacyActive() {
        return remotePrivacyActive;
    }

    public boolean isVoiceCallActive() {
        return voiceEngine.isCallActive();
    }

    public boolean isMicMuted() {
        return voiceEngine.isMicMuted();
    }

    public void setMicMuted(boolean muted) {
        voiceEngine.setMicMuted(muted);
    }

    public long getReceivedAudioFramesCount() {
        return receivedAudioFrames.get();
    }

    public void sendCustomAudioPacket(byte[] ulawPacket) {
        sendEncryptedAudioPacket(ulawPacket);
    }

    public void setVoiceSpeechListener(BoXuLyDamThoai.SpeechFrameListener listener) {
        this.voiceEngine.setSpeechFrameListener(listener);
    }

    public Object getCanvasLock() {
        return tileReceiver.getCanvasLock();
    }

    public BufferedImage getSnapshotImage() {
        return tileReceiver.getCanvasSnapshot();
    }

    public ThongKeLuong snapshotStats() {
        return tileReceiver.snapshotStats(rttMs);
    }

    public static boolean isInternetTunnelAddress(String rawHost) {
        if (rawHost == null) {
            return false;
        }
        String h = rawHost.trim().toLowerCase(Locale.ROOT);
        return h.startsWith("wss://")
                || h.startsWith("ws://")
                || h.startsWith("https://")
                || h.startsWith("http://")
                || h.contains(".serveousercontent.com")
                || h.contains(".serveo.net")
                || h.contains(".lhr.life")
                || h.contains(".localhost.run")
                || h.contains(".trycloudflare.com")
                || h.contains(".ngrok")
                || h.contains(".pinggy")
                || h.contains(".runasp.net")
                || h.contains(".tryasp.net")
                || h.contains("/r/")
                || h.contains("/relay/client");
    }

    public static URI resolveWebSocketDesktopUri(String rawHost) {
        String clean = rawHost.trim();
        // Strip query params if user pasted full QR link like https://xxxx.lhr.life/?pin=123456
        // (preserve ?room=... only for explicit /relay/client URLs)
        boolean explicitRelayClient = clean.toLowerCase(Locale.ROOT).contains("/relay/client");
        if (!explicitRelayClient) {
            int qIdx = clean.indexOf('?');
            if (qIdx > 0) {
                clean = clean.substring(0, qIdx);
            }
        }
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        boolean hasHttpScheme = clean.regionMatches(true, 0, "http://", 0, 7);
        boolean hasWsScheme = clean.regionMatches(true, 0, "ws://", 0, 5);
        if (clean.regionMatches(true, 0, "https://", 0, 8)) {
            clean = "wss://" + clean.substring(8);
        } else if (hasHttpScheme) {
            clean = "ws://" + clean.substring(7);
        } else if (!clean.regionMatches(true, 0, "wss://", 0, 6) && !hasWsScheme) {
            String lower = clean.toLowerCase(Locale.ROOT);
            boolean local = lower.startsWith("localhost") || lower.startsWith("127.0.0.1");
            clean = (local ? "ws://" : "wss://") + clean;
        }
        if (explicitRelayClient) {
            return URI.create(clean);
        }
        java.util.regex.Matcher relayMatcher = java.util.regex.Pattern
                .compile("^(wss?://[^/]+)/r/([A-Za-z0-9]{6,24})$")
                .matcher(clean);
        if (relayMatcher.matches()) {
            return URI.create(relayMatcher.group(1) + "/relay/client?room=" + relayMatcher.group(2).toUpperCase(Locale.ROOT));
        }
        if (!clean.endsWith("/ws-desktop")) {
            clean = clean + "/ws-desktop";
        }
        return URI.create(clean);
    }

    public void connectAsync(String hostInput, int tcpPort, String pin, boolean requestViewOnly) {
        if (connected.get() || !connecting.compareAndSet(false, true)) {
            return;
        }
        Thread connectThread = new Thread(() -> {
            try {
                if (isInternetTunnelAddress(hostInput)) {
                    connectViaWebSocketTunnel(hostInput, pin, requestViewOnly);
                } else {
                    connectViaDirectLanSocket(hostInput, tcpPort, pin, requestViewOnly);
                }
            } finally {
                connecting.set(false);
            }
        }, "DieuKhienTuXa-Client-Connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    private void connectViaWebSocketTunnel(String hostInput, String pin, boolean requestViewOnly) {
        LuongDauVaoHangDoi queueIn = new LuongDauVaoHangDoi();
        queueIn.setReadTimeoutMs(15_000L);
        WebSocket openedWs = null;
        try {
            URI wsUri = resolveWebSocketDesktopUri(hostInput);
            String endpointDisplay = wsUri.getHost() + (wsUri.getPort() > 0 ? (":" + wsUri.getPort()) : " (Internet)");

            WebSocket.Listener wsListener = new WebSocket.Listener() {
                private final ByteArrayOutputStream partial = new ByteArrayOutputStream(8192);

                @Override
                public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                    byte[] chunk = new byte[data.remaining()];
                    data.get(chunk);
                    partial.write(chunk, 0, chunk.length);
                    if (last) {
                        byte[] complete = partial.toByteArray();
                        partial.reset();
                        if (!queueIn.push(complete)) {
                            webSocket.abort();
                            return null;
                        }
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    queueIn.signalEof();
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    queueIn.signalEof();
                }
            };

            WebSocket ws = null;
            Exception lastConnectErr = null;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    ws = SHARED_TUNNEL_HTTP.newWebSocketBuilder()
                            .header("X-Pinggy-No-Screen", "1")
                            .connectTimeout(Duration.ofSeconds(10))
                            .buildAsync(wsUri, wsListener)
                            .join();
                    break;
                } catch (Exception ex) {
                    lastConnectErr = ex;
                    if (attempt < 3) {
                        Thread.sleep(1200);
                    }
                }
            }
            if (ws == null) {
                throw lastConnectErr != null ? lastConnectErr : new IOException("WebSocket tunnel unreachable");
            }
            openedWs = ws;
            final WebSocket activeWs = ws;

            OutputStream wsPacketOut = new OutputStream() {
                private final ByteArrayOutputStream buf = new ByteArrayOutputStream(4096);

                @Override
                public synchronized void write(int b) {
                    buf.write(b);
                }

                @Override
                public synchronized void write(byte[] b, int off, int len) {
                    buf.write(b, off, len);
                }

                @Override
                public synchronized void flush() throws IOException {
                    if (buf.size() == 0) {
                        return;
                    }
                    byte[] packetBytes = buf.toByteArray();
                    buf.reset();
                    try {
                        activeWs.sendBinary(ByteBuffer.wrap(packetBytes), true).join();
                    } catch (Exception ex) {
                        throw new IOException("WebSocket send failed: " + ex.getMessage(), ex);
                    }
                }

                @Override
                public void close() {
                    try {
                        activeWs.sendClose(WebSocket.NORMAL_CLOSURE, "EXIT");
                    } catch (Exception ignored) {
                    }
                    try {
                        activeWs.abort();
                    } catch (Exception ignored) {
                    }
                }
            };

            Closeable transportClose = () -> {
                queueIn.signalEof();
                closeQuietly(wsPacketOut);
            };

            DataInputStream in = new DataInputStream(queueIn);
            DataOutputStream out = new DataOutputStream(wsPacketOut);

            completeHandshakeAndRunLoop(
                    transportClose,
                    queueIn,
                    endpointDisplay,
                    wsUri.getHost(),
                    443,
                    0, // No UDP port over Internet tunnel; uses LoaiGoiTin.SCREEN_TILE over TLS WebSocket
                    pin,
                    requestViewOnly,
                    in,
                    out
            );
        } catch (Exception ex) {
            queueIn.signalEof();
            if (openedWs != null) {
                try {
                    openedWs.abort();
                } catch (Exception ignored) {
                }
            }
            if (!connected.get()) {
                String msg = "Không thể kết nối xuyên mạng tới " + hostInput + " (" + ex.getMessage() + ")";
                auditLog.log("Lỗi kết nối", hostInput, msg);
                if (observer != null) {
                    observer.onConnectFailed(msg);
                }
            }
        }
    }

    private void connectViaDirectLanSocket(String hostIp, int tcpPort, String pin, boolean requestViewOnly) {
        Socket sock = new Socket();
        try {
            int localUdpPort = tileReceiver.openSocket();
            sock.connect(new InetSocketAddress(hostIp, tcpPort), 5000);
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);
            sock.setSoTimeout(15000);

            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

            completeHandshakeAndRunLoop(
                    sock,
                    null,
                    hostIp + ":" + tcpPort,
                    hostIp,
                    tcpPort,
                    localUdpPort,
                    pin,
                    requestViewOnly,
                    in,
                    out
            );
        } catch (Exception ex) {
            tileReceiver.stop();
            closeQuietly(sock);
            if (!connected.get()) {
                String msg = "Không thể kết nối tới " + hostIp + ":" + tcpPort + " (" + ex.getMessage() + ")";
                auditLog.log("Lỗi kết nối", hostIp + ":" + tcpPort, msg);
                if (observer != null) {
                    observer.onConnectFailed(msg);
                }
            }
        }
    }

    private void completeHandshakeAndRunLoop(
            Closeable transport,
            LuongDauVaoHangDoi tunnelQueueIn,
            String endpointLabel,
            String hostIpOrDomain,
            int tcpPort,
            int localUdpPort,
            String pin,
            boolean requestViewOnly,
            DataInputStream in,
            DataOutputStream out) throws IOException {

        String localName = TienIchMang.getLocalHostName();
        String cleanPin = pin == null ? "" : pin.replaceAll("\\s+", "");

        KeyPair clientEc;
        byte[] clientPubBytes;
        try {
            clientEc = MaHoaPhien.generateEphemeralEcKeyPair();
            clientPubBytes = clientEc.getPublic().getEncoded();
        } catch (Exception ex) {
            throw new IOException("Không thể khởi tạo khóa ECDH secp256r1 cho phiên E2EE: " + ex.getMessage(), ex);
        }
        final byte[] finalClientPub = clientPubBytes;

        KhungGoiTcp.write(out, LoaiGoiTin.AUTH_HELLO, null, w -> {
            w.writeUTF(localName);
            w.writeUTF(cleanPin);
            w.writeInt(localUdpPort);
            w.writeBoolean(requestViewOnly);
            w.writeShort(finalClientPub.length);
            if (finalClientPub.length > 0) {
                w.write(finalClientPub);
            }
        });

        KhungGoiTcp authReply = KhungGoiTcp.read(in, null);
        if (authReply.getType() != LoaiGoiTin.AUTH_RESULT) {
            throw new IOException("Phản hồi bắt tay không hợp lệ từ máy đối tác");
        }

        DataInputStream authIn = authReply.payloadReader();
        boolean accepted = authIn.readBoolean();
        String serverMessage = authIn.readUTF();
        String srvName = authIn.readUTF();
        int screenW = authIn.readInt();
        int screenH = authIn.readInt();
        int srvUdpPort = authIn.readInt();
        CheDoQuyen granted = CheDoQuyen.fromCode(authIn.readByte());

        MaHoaPhien negotiatedCrypto = null;
        if (accepted) {
            if (authIn.available() < 2) {
                throw new IOException("Từ chối kết nối: Máy chủ không gửi khóa công khai ECDH để bật mã hóa đầu-cuối.");
            }
            int hostPubLen = authIn.readUnsignedShort();
            if (hostPubLen <= 0 || hostPubLen > 512 || authIn.available() < hostPubLen) {
                throw new IOException("Từ chối kết nối: Khóa công khai ECDH từ máy chủ không hợp lệ.");
            }
            byte[] hostPub = new byte[hostPubLen];
            authIn.readFully(hostPub);
            try {
                negotiatedCrypto = MaHoaPhien.deriveFromEcdh(clientEc, hostPub, cleanPin, false);
            } catch (Exception ex) {
                throw new IOException("Lỗi xác thực khóa mã hóa đầu-cuối ECDH: " + ex.getMessage(), ex);
            }
        }
        int monCount = (accepted && authIn.available() >= 2) ? Math.max(1, authIn.readUnsignedShort()) : 1;
        String monLabel = (accepted && authIn.available() >= 2) ? authIn.readUTF() : ("Màn hình 1 (" + screenW + "x" + screenH + ")");

        if (!accepted) {
            tileReceiver.stop();
            closeQuietly(transport);
            auditLog.log("Từ chối", endpointLabel, serverMessage);
            if (observer != null) {
                observer.onConnectFailed(serverMessage);
            }
            return;
        }

        if (transport instanceof Socket sock) {
            sock.setSoTimeout(0);
        }
        if (tunnelQueueIn != null) {
            tunnelQueueIn.setReadTimeoutMs(0L);
        }
        this.activeTransport = transport;
        synchronized (writeLock) {
            this.outStream = out;
            this.sessionCrypto = negotiatedCrypto;
        }
        this.tileReceiver.setSessionCrypto(negotiatedCrypto);
        this.remoteHostName = srvName;
        this.remoteEndpoint = endpointLabel;
        this.remoteScreenW = Math.max(1, screenW);
        this.remoteScreenH = Math.max(1, screenH);
        this.monitorChoicesCount = monCount;
        this.activeMonitorLabel = monLabel;
        this.remotePrivacyActive = false;
        this.receivedAudioFrames.set(0);
        this.permissionMode = granted;
        this.fileEngine = new BoTruyenTepTin(this::sendFrame, transferObserver);
        this.priorityControlQueue.clear();
        this.controlQueue.clear();
        this.pendingMouseMove.set(null);
        this.lastInboundActivityNs = System.nanoTime();
        this.connected.set(true);
        startControlDispatcher();

        if (localUdpPort > 0 && srvUdpPort > 0) {
            tileReceiver.sendUdpReadyPunch(hostIpOrDomain, srvUdpPort);
        }

        String e2eeTag = (negotiatedCrypto != null)
                ? (" • E2EE AES-256-GCM [" + negotiatedCrypto.getFingerprintShort() + "]")
                : "";
        auditLog.log("Đã kết nối", remoteEndpoint,
                "Điều khiển máy " + srvName + " (" + screenW + "x" + screenH + e2eeTag + ") — " + granted.getDisplayName());
        if (observer != null) {
            observer.onConnected(srvName, hostIpOrDomain, tcpPort, screenW, screenH, granted);
        }

        if (localUdpPort > 0 && srvUdpPort > 0) {
            final long[] lastRecoveryReqMs = {0L};
            tileReceiver.setOnPacketLossDetected(() -> {
                long now = System.currentTimeMillis();
                if (connected.get() && (now - lastRecoveryReqMs[0]) >= 1200L) {
                    lastRecoveryReqMs[0] = now;
                    // fps = -2: báo nghẽn / rớt gói UDP để Máy chủ tự hạ nhịp & đồng bộ keyframe thay vì xả bão NACK
                    sendStreamConfig(80, -2, true, true);
                }
            });
            Thread punchRetry = new Thread(() -> {
                try {
                    Thread.sleep(250);
                    if (connected.get()) {
                        tileReceiver.sendUdpReadyPunch(hostIpOrDomain, srvUdpPort);
                    }
                    Thread.sleep(1250);
                    if (connected.get() && tileReceiver.getTotalFramesObserved() == 0L) {
                        // Tường lửa phía máy khách đang chặn gói UDP chiều về -> tự chuyển luồng sang TCP dự phòng
                        auditLog.log("Mạng", remoteEndpoint, "UDP chiều về bị chặn, tự chuyển sang luồng hình ảnh TCP dự phòng");
                        sendStreamConfig(80, -1, true, true);
                    }
                } catch (InterruptedException ignored) {
                }
            }, "DieuKhienTuXa-UDP-PunchRetry");
            punchRetry.setDaemon(true);
            punchRetry.start();
        }

        Thread pingThread = new Thread(this::pingLoop, "DieuKhienTuXa-Client-Ping");
        pingThread.setDaemon(true);
        pingThread.start();

        readLoop(in);
    }

    private void pingLoop() {
        while (connected.get()) {
            try {
                long sentNs = System.nanoTime();
                if (this.lastInboundActivityNs > 0L && (sentNs - this.lastInboundActivityNs) > 15_000_000_000L) {
                    teardownInternal("Mất kết nối mạng (không nhận được phản hồi từ máy chủ)");
                    break;
                }
                sendFrame(LoaiGoiTin.PING, out -> out.writeLong(sentNs));
                Thread.sleep(1800);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ex) {
                if (connected.get()) {
                    teardownInternal("Mất kết nối mạng: " + ex.getMessage());
                }
                break;
            }
        }
    }

    private void readLoop(DataInputStream in) {
        String disconnectReason = "Phiên điều khiển đã kết thúc";
        try {
            while (connected.get()) {
                KhungGoiTcp frame = KhungGoiTcp.read(in, this.sessionCrypto);
                this.lastInboundActivityNs = System.nanoTime();
                DataInputStream payload = frame.payloadReader();
                switch (frame.getType()) {
                    case SCREEN_TILE -> {
                        int frameId = payload.readInt();
                        int tileIdx = payload.readUnsignedShort();
                        int tx = payload.readUnsignedShort();
                        int ty = payload.readUnsignedShort();
                        int tw = payload.readUnsignedShort();
                        int th = payload.readUnsignedShort();
                        int sw = payload.readUnsignedShort();
                        int sh = payload.readUnsignedShort();
                        int len = payload.readInt();
                        if (len > 0 && len <= KhungGoiTcp.MAX_PAYLOAD_SIZE) {
                            byte[] jpeg = new byte[len];
                            payload.readFully(jpeg);
                            tileReceiver.acceptDirectTcpTile(frameId, tileIdx, tx, ty, tw, th, sw, sh, jpeg);
                        }
                    }
                    case PONG -> {
                        long sentNs = payload.readLong();
                        this.rttMs = Math.max(0.1, (System.nanoTime() - sentNs) / 1_000_000.0);
                    }
                    case PING -> {
                        long sentNs = payload.readLong();
                        sendFrame(LoaiGoiTin.PONG, out -> out.writeLong(sentNs));
                    }
                    case PERMISSION_UPDATE -> {
                        CheDoQuyen updated = CheDoQuyen.fromCode(payload.readByte());
                        this.permissionMode = updated;
                        auditLog.log("Quyền hạn", remoteEndpoint, "Đối tác đổi quyền: " + updated.getDisplayName());
                        if (observer != null) {
                            observer.onPermissionChanged(updated);
                        }
                    }
                    case MONITOR_INFO -> {
                        int monIdx = payload.readShort();
                        int mw = payload.readInt();
                        int mh = payload.readInt();
                        int totalOpts = Math.max(1, payload.readUnsignedShort());
                        String label = payload.readUTF();
                        this.remoteScreenW = Math.max(1, mw);
                        this.remoteScreenH = Math.max(1, mh);
                        this.monitorChoicesCount = totalOpts;
                        this.activeMonitorLabel = label;
                        auditLog.log("Màn hình", remoteEndpoint, "Đang xem: " + label);
                        if (observer != null) {
                            observer.onMonitorChanged(monIdx, mw, mh, totalOpts, label);
                        }
                    }
                    case CHAT_MESSAGE -> {
                        String sender = payload.readUTF();
                        String msg = payload.readUTF();
                        long ts = payload.readLong();
                        auditLog.log("Tin nhắn", sender, msg);
                        if (observer != null) {
                            observer.onChatReceived(sender, msg, ts);
                        }
                    }
                    case CLIPBOARD_TEXT -> {
                        String text = KhungGoiTcp.readLargeString(payload, 2 * 1024 * 1024);
                        try {
                            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                        } catch (Exception ignored) {
                        }
                        auditLog.log("Clipboard", remoteEndpoint, "Đã nhận nội dung Copy (" + text.length() + " ký tự)");
                        if (observer != null) {
                            observer.onClipboardReceived(text);
                        }
                    }
                    case PRIVACY_MODE -> {
                        boolean active = payload.readBoolean();
                        this.remotePrivacyActive = active;
                        auditLog.log("Riêng tư", remoteEndpoint,
                                active ? "Đã bật Màn hình riêng tư chống nhìn trộm trên máy chủ"
                                        : "Đã tắt Màn hình riêng tư trên máy chủ");
                        if (observer != null) {
                            observer.onPrivacyModeChanged(active);
                        }
                    }
                    case VOICE_STATE -> {
                        boolean active = payload.readBoolean();
                        String detail = payload.available() >= 2 ? payload.readUTF() : "";
                        if (active) {
                            boolean wasActive = voiceEngine.isCallActive();
                            String localStatus = wasActive ? detail : voiceEngine.startCall(true);
                            if (!wasActive) {
                                auditLog.log("Đàm thoại", remoteEndpoint, "Máy chủ bật đàm thoại 2 chiều — " + localStatus);
                            }
                            if (observer != null) {
                                observer.onVoiceStateChanged(true, detail.isBlank() ? localStatus : detail);
                            }
                        } else {
                            voiceEngine.stopCall();
                            auditLog.log("Đàm thoại", remoteEndpoint, "Đã kết thúc đàm thoại giọng nói");
                            if (observer != null) {
                                observer.onVoiceStateChanged(false, detail.isBlank() ? "Đã tắt đàm thoại" : detail);
                            }
                        }
                    }
                    case AUDIO_FRAME -> {
                        int len = payload.readUnsignedShort();
                        if (len > 0 && len <= 4096) {
                            byte[] ulaw = new byte[len];
                            payload.readFully(ulaw);
                            receivedAudioFrames.incrementAndGet();
                            voiceEngine.acceptIncomingAudioPacket(ulaw);
                        }
                    }
                    case FILE_START, FILE_CHUNK, FILE_END, FILE_STATUS -> {
                        BoTruyenTepTin engine = this.fileEngine;
                        if (engine != null) {
                            engine.handleFrame(frame);
                        }
                    }
                    case EXIT -> {
                        disconnectReason = payload.readUTF();
                        connected.set(false);
                    }
                    default -> {
                    }
                }
            }
        } catch (EOFException ex) {
            disconnectReason = "Máy đối tác đã đóng kết nối";
        } catch (IOException ex) {
            if (connected.get()) {
                disconnectReason = "Mất kết nối mạng: " + ex.getMessage();
            }
        } finally {
            teardownInternal(disconnectReason);
        }
    }

    private void startControlDispatcher() {
        Thread dispatcher = new Thread(() -> {
            while (connected.get()) {
                try {
                    Runnable prio;
                    while (connected.get() && (prio = priorityControlQueue.poll()) != null) {
                        prio.run();
                    }
                    flushPendingMouseMoveSync();
                    Runnable task = controlQueue.poll(8, TimeUnit.MILLISECONDS);
                    if (task != null) {
                        while (connected.get() && (prio = priorityControlQueue.poll()) != null) {
                            prio.run();
                        }
                        flushPendingMouseMoveSync();
                        task.run();
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ignored) {
                }
            }
        }, "DieuKhienTuXa-Client-ControlDispatcher");
        dispatcher.setDaemon(true);
        dispatcher.setPriority(Thread.NORM_PRIORITY + 1);
        this.controlDispatchThread = dispatcher;
        dispatcher.start();
    }

    private void flushPendingMouseMoveSync() {
        int[] coords = pendingMouseMove.getAndSet(null);
        if (coords != null && connected.get() && permissionMode.canControlInput()) {
            try {
                lastMouseMoveSentNs = System.nanoTime();
                sendFrame(LoaiGoiTin.MOUSE_MOVE, out -> {
                    out.writeInt(coords[0]);
                    out.writeInt(coords[1]);
                });
            } catch (IOException ex) {
                if (connected.get()) {
                    teardownInternal("Mất kết nối mạng: " + ex.getMessage());
                }
            }
        }
    }

    private void enqueueControlPacket(LoaiGoiTin type, KhungGoiTcp.PayloadWriter writer) {
        if (!connected.get()) {
            return;
        }
        controlQueue.offer(() -> {
            try {
                sendFrame(type, writer);
            } catch (IOException ex) {
                if (connected.get()) {
                    teardownInternal("Mất kết nối mạng: " + ex.getMessage());
                }
            }
        });
    }

    private void enqueuePriorityControlPacket(LoaiGoiTin type, KhungGoiTcp.PayloadWriter writer) {
        if (!connected.get()) {
            return;
        }
        priorityControlQueue.offer(() -> {
            try {
                sendFrame(type, writer);
            } catch (IOException ex) {
                if (connected.get()) {
                    teardownInternal("Mất kết nối mạng: " + ex.getMessage());
                }
            }
        });
        if (controlQueue.isEmpty()) {
            controlQueue.offer(() -> { });
        }
    }

    public void sendMouseMove(int normX, int normY) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        // Luôn cập nhật tọa độ mới nhất vào AtomicReference để không bao giờ rơi điểm dừng cuối của chuột
        pendingMouseMove.set(new int[]{normX, normY});
        long now = System.nanoTime();
        if (now - lastMouseMoveSentNs >= 6_000_000L && controlQueue.isEmpty()) {
            controlQueue.offer(() -> { });
        }
    }

    public void sendMouseButton(byte button, boolean pressed, int normX, int normY) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.MOUSE_BUTTON, out -> {
            out.writeByte(button);
            out.writeBoolean(pressed);
            out.writeInt(normX);
            out.writeInt(normY);
        });
    }

    public void sendMouseWheel(int wheelRotation) {
        if (!connected.get() || !permissionMode.canControlInput() || wheelRotation == 0) {
            return;
        }
        enqueueControlPacket(LoaiGoiTin.MOUSE_WHEEL, out -> out.writeInt(wheelRotation));
    }

    public void sendKeyEvent(int keyCode, boolean pressed) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.KEY_EVENT, out -> {
            out.writeInt(keyCode);
            out.writeBoolean(pressed);
        });
    }

    public void sendUnicodeText(String text) {
        if (!connected.get() || !permissionMode.canControlInput() || text == null || text.isEmpty()) {
            return;
        }
        String safe = text.length() > 256 ? text.substring(0, 256) : text;
        enqueuePriorityControlPacket(LoaiGoiTin.TEXT_INPUT, out -> out.writeUTF(safe));
    }

    public void sendSystemShortcut(byte shortcutId) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.SYSTEM_SHORTCUT, out -> out.writeByte(shortcutId));
    }

    public void cycleRemoteMonitor() {
        if (!connected.get()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.MONITOR_SELECT, out -> out.writeShort(-99));
    }

    public void sendAnnotationStroke(int normX1, int normY1, int normX2, int normY2, byte colorId) {
        if (!connected.get()) {
            return;
        }
        if (controlQueue.remainingCapacity() < 64) {
            return;
        }
        enqueueControlPacket(LoaiGoiTin.ANNOTATION_EVENT, out -> {
            out.writeByte(KhungGoiTcp.ANNOTATION_STROKE);
            out.writeShort(normX1 & 0xFFFF);
            out.writeShort(normY1 & 0xFFFF);
            out.writeShort(normX2 & 0xFFFF);
            out.writeShort(normY2 & 0xFFFF);
            out.writeByte(colorId);
        });
    }

    public void sendAnnotationClear() {
        if (!connected.get()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.ANNOTATION_EVENT, out -> out.writeByte(KhungGoiTcp.ANNOTATION_CLEAR));
    }

    public void setRemotePrivacyMode(boolean enable) {
        if (!connected.get() || !permissionMode.canControlInput()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.PRIVACY_MODE, out -> out.writeBoolean(enable));
    }

    public String toggleVoiceCall() {
        if (!connected.get()) {
            return "Chưa kết nối tới máy chủ";
        }
        if (voiceEngine.isCallActive()) {
            voiceEngine.stopCall();
            enqueuePriorityControlPacket(LoaiGoiTin.VOICE_STATE, out -> {
                out.writeBoolean(false);
                out.writeUTF("Người điều khiển đã tắt đàm thoại");
            });
            auditLog.log("Đàm thoại", remoteEndpoint, "Đã tắt đàm thoại giọng nói");
            if (observer != null) {
                observer.onVoiceStateChanged(false, "Đã tắt đàm thoại giọng nói");
            }
            return "Đã tắt đàm thoại giọng nói";
        } else {
            String status = voiceEngine.startCall(true);
            enqueuePriorityControlPacket(LoaiGoiTin.VOICE_STATE, out -> {
                out.writeBoolean(true);
                out.writeUTF(status);
            });
            auditLog.log("Đàm thoại", remoteEndpoint, status);
            if (observer != null) {
                observer.onVoiceStateChanged(true, status);
            }
            return status;
        }
    }

    private void sendEncryptedAudioPacket(byte[] ulawPacket) {
        if (!connected.get() || ulawPacket == null || ulawPacket.length == 0) {
            return;
        }
        if (controlQueue.remainingCapacity() < 64) {
            // Drop real-time voice frame rather than building latency if network temporarily congests
            return;
        }
        enqueueControlPacket(LoaiGoiTin.AUDIO_FRAME, out -> {
            out.writeShort(ulawPacket.length);
            out.write(ulawPacket);
        });
    }

    public void sendStreamConfig(int qualityPercent, int targetFps, boolean dirtyOnly, boolean forceKeyframe) {
        if (!connected.get()) {
            return;
        }
        enqueuePriorityControlPacket(LoaiGoiTin.STREAM_CONFIG, out -> {
            out.writeInt(qualityPercent);
            out.writeInt(targetFps);
            out.writeBoolean(dirtyOnly);
            out.writeBoolean(forceKeyframe);
        });
    }

    public void sendChatMessage(String text) {
        if (!connected.get() || text == null || text.isBlank()) {
            return;
        }
        String trimmed = text.trim();
        String safeText = trimmed.length() > 16_000 ? trimmed.substring(0, 16_000) : trimmed;
        String sender = TienIchMang.getLocalHostName() + " (Điều khiển)";
        long now = System.currentTimeMillis();
        enqueuePriorityControlPacket(LoaiGoiTin.CHAT_MESSAGE, out -> {
            out.writeUTF(sender);
            out.writeUTF(safeText);
            out.writeLong(now);
        });
    }

    public boolean pushLocalClipboard() {
        if (!connected.get()) {
            return false;
        }
        try {
            Object data = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            if (data instanceof String text && !text.isBlank()) {
                enqueuePriorityControlPacket(LoaiGoiTin.CLIPBOARD_TEXT, out ->
                        KhungGoiTcp.writeLargeString(out, text, 2 * 1024 * 1024));
                auditLog.log("Clipboard", remoteEndpoint, "Đã gửi nội dung Copy (" + text.length() + " ký tự)");
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public void sendFile(Path file) {
        BoTruyenTepTin engine = this.fileEngine;
        if (engine != null && connected.get()) {
            engine.sendFileAsync(file);
        }
    }

    public void disconnect() {
        if (!connected.get()) {
            return;
        }
        Runnable task = () -> {
            try {
                sendFrame(LoaiGoiTin.EXIT, out -> out.writeUTF("Người điều khiển chủ động thoát (EXIT)"));
            } catch (IOException ignored) {
            }
            teardownInternal("Đã ngắt kết nối (EXIT)");
        };
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            Thread t = new Thread(task, "DieuKhienTuXa-Client-Disconnect");
            t.setDaemon(true);
            t.start();
        } else {
            task.run();
        }
    }

    private void teardownInternal(String reason) {
        boolean wasConnected = connected.getAndSet(false);
        voiceEngine.stopCall();
        remotePrivacyActive = false;
        pendingMouseMove.set(null);
        priorityControlQueue.clear();
        controlQueue.clear();
        Thread disp = this.controlDispatchThread;
        this.controlDispatchThread = null;
        if (disp != null) {
            disp.interrupt();
        }
        tileReceiver.stop();
        if (fileEngine != null) {
            fileEngine.shutdown();
            fileEngine = null;
        }
        synchronized (writeLock) {
            outStream = null;
            sessionCrypto = null;
        }
        closeQuietly(activeTransport);
        activeTransport = null;

        if (wasConnected) {
            auditLog.log("Kết thúc", remoteEndpoint, reason);
            if (observer != null) {
                observer.onDisconnected(reason);
            }
        }
    }

    private void sendAsync(LoaiGoiTin type, KhungGoiTcp.PayloadWriter writer) {
        try {
            sendFrame(type, writer);
        } catch (IOException ignored) {
        }
    }

    private void sendFrame(LoaiGoiTin type, KhungGoiTcp.PayloadWriter writer) throws IOException {
        synchronized (writeLock) {
            DataOutputStream out = this.outStream;
            if (out == null) {
                throw new IOException("Client stream closed");
            }
            KhungGoiTcp.write(out, type, this.sessionCrypto, writer);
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
