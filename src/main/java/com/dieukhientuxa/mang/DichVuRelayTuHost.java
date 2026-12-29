package com.dieukhientuxa.mang;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kết nối Host PC tới Máy chủ Trung gian Relay tự host (DieuKhienTuXa.RelayServer trên MonsterASP.NET).
 * - Giữ 1 kết nối WebSocket TLS (wss://.../relay/host) duy nhất đi ra ngoài.
 * - Mỗi khi có Client ghép nối, đẩy luồng byte nhị phân (đã mã hóa đầu cuối ECDH + AES-256-GCM)
 *   vào {@link com.dieukhientuxa.maychu.MayChuDieuKhien#acceptRelayDesktopClient}.
 * - Khi Client ngắt, phòng Relay vẫn mở để đón lượt kết nối tiếp theo.
 */
public final class DichVuRelayTuHost {

    private static final HttpClient SHARED_HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @FunctionalInterface
    public interface PeerHandler {
        void onPeerConnected(Closeable transportClose, String remoteIp, DataInputStream in, DataOutputStream out);
    }

    private volatile AtomicBoolean activeRunFlag = new AtomicBoolean(false);
    private volatile WebSocket activeWs;
    private volatile String currentRoomId = "";
    private volatile String currentHostKey = "";
    private volatile String currentDomain = "";
    private volatile String currentShareUrl = "";
    private final Object wsSendLock = new Object();
    private final AtomicReference<PeerSession> activePeer = new AtomicReference<>();

    private static final class PeerSession {
        final LuongDauVaoHangDoi queueIn;
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AtomicBoolean serverDetached = new AtomicBoolean(false);

        PeerSession(LuongDauVaoHangDoi queueIn) {
            this.queueIn = queueIn;
        }
    }

    public DichVuRelayTuHost() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "DieuKhienTuXa-Relay-Cleanup"));
    }

    public boolean isActive() {
        return activeRunFlag.get() && activeWs != null && !currentRoomId.isEmpty();
    }

    public String getCurrentRoomId() {
        return currentRoomId;
    }

    public String getCurrentDomain() {
        return currentDomain;
    }

    public String getCurrentShareUrl() {
        return currentShareUrl;
    }

    public static String normalizeRelayBaseUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("wss://")) {
            s = "https://" + s.substring(6);
        } else if (lower.startsWith("ws://")) {
            s = "http://" + s.substring(5);
        } else if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            boolean local = lower.startsWith("localhost") || lower.startsWith("127.0.0.1");
            s = (local ? "http://" : "https://") + s;
        }
        return s;
    }

    public static URI buildHostWebSocketUri(String relayBaseUrl, String roomId, String hostKey) {
        String base = normalizeRelayBaseUrl(relayBaseUrl);
        if (base.isEmpty()) {
            throw new IllegalArgumentException("Chưa cấu hình địa chỉ máy chủ Relay.");
        }
        String wsBase;
        if (base.regionMatches(true, 0, "https://", 0, 8)) {
            wsBase = "wss://" + base.substring(8);
        } else if (base.regionMatches(true, 0, "http://", 0, 7)) {
            wsBase = "ws://" + base.substring(7);
        } else {
            wsBase = "wss://" + base;
        }
        String url = wsBase + "/relay/host";
        if (roomId != null && !roomId.isBlank() && hostKey != null && !hostKey.isBlank()) {
            url += "?room=" + URLEncoder.encode(roomId.trim(), StandardCharsets.UTF_8)
                    + "&hostKey=" + URLEncoder.encode(hostKey.trim(), StandardCharsets.UTF_8);
        }
        return URI.create(url);
    }

    public synchronized void startAsync(String relayBaseUrl, PeerHandler peerHandler, DichVuXuyenMang.TunnelObserver observer) {
        stop();
        String normalizedBase = normalizeRelayBaseUrl(relayBaseUrl);
        if (normalizedBase.isEmpty()) {
            if (observer != null) {
                observer.onTunnelError("Chưa cấu hình relay.url trong cauhinh-csdl.properties.");
            }
            return;
        }
        AtomicBoolean runFlag = new AtomicBoolean(true);
        this.activeRunFlag = runFlag;
        if (observer != null) {
            observer.onTunnelStarting();
        }
        Thread worker = new Thread(() -> runRelayLoop(normalizedBase, peerHandler, runFlag, observer), "DieuKhienTuXa-RelayHost");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        activeRunFlag.set(false);
        detachCurrentPeer(false);
        WebSocket ws = this.activeWs;
        this.activeWs = null;
        this.currentRoomId = "";
        this.currentHostKey = "";
        this.currentDomain = "";
        this.currentShareUrl = "";
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "Host stopped");
            } catch (Exception ignored) {
                try {
                    ws.abort();
                } catch (Exception ignoredAbort) {
                }
            }
        }
    }

    private void runRelayLoop(
            String relayBaseUrl,
            PeerHandler peerHandler,
            AtomicBoolean runFlag,
            DichVuXuyenMang.TunnelObserver observer) {
        boolean everRegistered = false;
        int consecutiveFailures = 0;

        while (runFlag.get()) {
            CountDownLatch closedLatch = new CountDownLatch(1);
            AtomicBoolean registeredThisConn = new AtomicBoolean(false);
            URI wsUri = buildHostWebSocketUri(
                    relayBaseUrl,
                    currentRoomId.isEmpty() ? null : currentRoomId,
                    currentHostKey.isEmpty() ? null : currentHostKey
            );

            WebSocket.Listener listener = new WebSocket.Listener() {
                private final StringBuilder textBuf = new StringBuilder(256);
                private final ByteArrayOutputStream binBuf = new ByteArrayOutputStream(8192);

                @Override
                public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                    if (textBuf.length() + data.length() <= 65_536) {
                        textBuf.append(data);
                    }
                    if (last) {
                        String json = textBuf.toString();
                        textBuf.setLength(0);
                        handleControlJson(webSocket, json, relayBaseUrl, peerHandler, runFlag, registeredThisConn, observer);
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                    byte[] chunk = new byte[data.remaining()];
                    data.get(chunk);
                    if (binBuf.size() + chunk.length > 4 * 1024 * 1024) {
                        binBuf.reset();
                        detachCurrentPeer(true);
                        webSocket.request(1);
                        return null;
                    }
                    binBuf.write(chunk, 0, chunk.length);
                    if (last) {
                        byte[] complete = binBuf.toByteArray();
                        binBuf.reset();
                        PeerSession peer = activePeer.get();
                        if (peer != null && !peer.closed.get()) {
                            if (!peer.queueIn.push(complete)) {
                                detachCurrentPeer(true);
                            }
                        }
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    detachCurrentPeer(false);
                    closedLatch.countDown();
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    detachCurrentPeer(false);
                    closedLatch.countDown();
                }
            };

            WebSocket ws = null;
            Thread pingThread = null;
            try {
                ws = SHARED_HTTP.newWebSocketBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(wsUri, listener)
                        .join();
                if (!runFlag.get()) {
                    ws.abort();
                    break;
                }
                synchronized (this) {
                    this.activeWs = ws;
                }

                final WebSocket connectedWs = ws;
                pingThread = new Thread(() -> {
                    while (runFlag.get() && activeWs == connectedWs && !connectedWs.isInputClosed() && !connectedWs.isOutputClosed()) {
                        try {
                            Thread.sleep(20_000L);
                            if (runFlag.get() && activeWs == connectedWs) {
                                sendTextSafe(connectedWs, "{\"type\":\"ping\"}");
                            }
                        } catch (InterruptedException ignoredInt) {
                            break;
                        } catch (Exception ex) {
                            break;
                        }
                    }
                }, "DieuKhienTuXa-Relay-Ping");
                pingThread.setDaemon(true);
                pingThread.start();

                closedLatch.await();
                if (registeredThisConn.get()) {
                    everRegistered = true;
                    consecutiveFailures = 0;
                } else {
                    consecutiveFailures++;
                }
            } catch (Exception ex) {
                consecutiveFailures++;
                if (!runFlag.get()) {
                    break;
                }
                if (!everRegistered && consecutiveFailures >= 3) {
                    if (runFlag.getAndSet(false) && this.activeRunFlag == runFlag) {
                        clearRoomState();
                        if (observer != null) {
                            observer.onTunnelError("Không thể kết nối máy chủ Relay (" + relayBaseUrl + "): " + ex.getMessage());
                        }
                    }
                    return;
                }
            } finally {
                if (pingThread != null) {
                    pingThread.interrupt();
                }
                detachCurrentPeer(false);
                if (ws != null) {
                    synchronized (this) {
                        if (this.activeWs == ws) {
                            this.activeWs = null;
                        }
                    }
                }
            }

            if (!runFlag.get()) {
                break;
            }
            if (consecutiveFailures >= 5) {
                if (runFlag.getAndSet(false) && this.activeRunFlag == runFlag) {
                    clearRoomState();
                    if (observer != null) {
                        observer.onTunnelError("Mất kết nối tới máy chủ Relay sau nhiều lần thử lại.");
                    }
                }
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(Math.min(5000L, 1500L * consecutiveFailures));
            } catch (InterruptedException ignored) {
                break;
            }
        }

        if (!runFlag.get() && this.activeRunFlag == runFlag && observer != null) {
            clearRoomState();
            observer.onTunnelStopped();
        }
    }

    private void handleControlJson(
            WebSocket ws,
            String json,
            String relayBaseUrl,
            PeerHandler peerHandler,
            AtomicBoolean runFlag,
            AtomicBoolean registeredThisConn,
            DichVuXuyenMang.TunnelObserver observer) {
        String type = extractJsonString(json, "type");
        if ("registered".equals(type)) {
            String roomId = extractJsonString(json, "roomId");
            String hostKey = extractJsonString(json, "hostKey");
            String shareUrl = extractJsonString(json, "shareUrl");
            if (shareUrl.isBlank()) {
                shareUrl = relayBaseUrl + "/r/" + roomId;
            }
            boolean firstAnnounce = this.currentRoomId.isEmpty() || !this.currentRoomId.equals(roomId);
            this.currentRoomId = roomId;
            this.currentHostKey = hostKey;
            this.currentShareUrl = shareUrl;
            this.currentDomain = shareUrl.replaceFirst("(?i)^https?://", "");
            registeredThisConn.set(true);
            if (firstAnnounce && runFlag.get() && observer != null) {
                observer.onTunnelActive(this.currentDomain, shareUrl);
            }
        } else if ("peer_connected".equals(type)) {
            String clientIp = extractJsonString(json, "ip");
            if (clientIp.isBlank()) {
                clientIp = "Relay";
            }
            detachCurrentPeer(false);
            LuongDauVaoHangDoi queueIn = new LuongDauVaoHangDoi();
            queueIn.setReadTimeoutMs(35_000L);
            PeerSession peer = new PeerSession(queueIn);
            activePeer.set(peer);

            OutputStream packetizedOut = new OutputStream() {
                private final ByteArrayOutputStream frameBuf = new ByteArrayOutputStream(4096);

                @Override
                public synchronized void write(int b) {
                    frameBuf.write(b);
                }

                @Override
                public synchronized void write(byte[] b, int off, int len) {
                    frameBuf.write(b, off, len);
                }

                @Override
                public synchronized void flush() throws IOException {
                    if (frameBuf.size() == 0) {
                        return;
                    }
                    if (peer.closed.get() || activePeer.get() != peer) {
                        frameBuf.reset();
                        throw new IOException("Relay client closed");
                    }
                    byte[] bytes = frameBuf.toByteArray();
                    frameBuf.reset();
                    sendBinarySafe(ws, bytes);
                }

                @Override
                public void close() {
                    if (peer.closed.compareAndSet(false, true)) {
                        peer.queueIn.signalEof();
                        activePeer.compareAndSet(peer, null);
                        if (!peer.serverDetached.get()) {
                            sendTextSafe(ws, "{\"type\":\"kick_client\"}");
                        }
                    }
                }
            };

            Closeable transportClose = () -> {
                if (peer.closed.compareAndSet(false, true)) {
                    peer.queueIn.signalEof();
                    activePeer.compareAndSet(peer, null);
                    if (!peer.serverDetached.get()) {
                        sendTextSafe(ws, "{\"type\":\"kick_client\"}");
                    }
                }
            };

            if (peerHandler != null) {
                final String finalIp = clientIp;
                Thread sessionThread = new Thread(
                        () -> peerHandler.onPeerConnected(
                                transportClose,
                                finalIp,
                                new DataInputStream(queueIn),
                                new DataOutputStream(packetizedOut)
                        ),
                        "DieuKhienTuXa-Relay-Peer"
                );
                sessionThread.setDaemon(true);
                sessionThread.start();
            }
        } else if ("peer_disconnected".equals(type)) {
            PeerSession peer = activePeer.getAndSet(null);
            if (peer != null) {
                peer.serverDetached.set(true);
                peer.closed.set(true);
                peer.queueIn.signalEof();
            }
        }
    }

    private void detachCurrentPeer(boolean kickOnServer) {
        PeerSession peer = activePeer.getAndSet(null);
        if (peer == null) {
            return;
        }
        peer.serverDetached.set(!kickOnServer);
        peer.closed.set(true);
        peer.queueIn.signalEof();
        WebSocket ws = this.activeWs;
        if (kickOnServer && ws != null) {
            sendTextSafe(ws, "{\"type\":\"kick_client\"}");
        }
    }

    private void sendTextSafe(WebSocket ws, String json) {
        try {
            synchronized (wsSendLock) {
                ws.sendText(json, true).join();
            }
        } catch (Exception ignored) {
        }
    }

    private void sendBinarySafe(WebSocket ws, byte[] data) throws IOException {
        try {
            synchronized (wsSendLock) {
                ws.sendBinary(ByteBuffer.wrap(data), true).join();
            }
        } catch (Exception ex) {
            throw new IOException("Không gửi được gói tin qua máy chủ Relay", ex);
        }
    }

    private void clearRoomState() {
        this.currentRoomId = "";
        this.currentHostKey = "";
        this.currentDomain = "";
        this.currentShareUrl = "";
    }

    private static String extractJsonString(String json, String key) {
        if (json == null || key == null) {
            return "";
        }
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        if (!m.find()) {
            return "";
        }
        return m.group(1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\/", "/");
    }
}
