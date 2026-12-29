package com.dieukhientuxa.maychu;

import com.dieukhientuxa.amthanh.BoXuLyDamThoai;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.didong.CongWebDiDong;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.mang.BoTruyenTepTin;
import com.dieukhientuxa.mang.DichVuRelayTuHost;
import com.dieukhientuxa.mang.DichVuXuyenMang;
import com.dieukhientuxa.mang.DichVuQuetMangLan;
import com.dieukhientuxa.giaothuc.LoaiGoiTin;
import com.dieukhientuxa.giaothuc.KhungGoiTcp;
import com.dieukhientuxa.baomat.BoGioiHanThuSai;
import com.dieukhientuxa.baomat.BoMaHoaMatKhau;
import com.dieukhientuxa.baomat.MaHoaPhien;
import com.dieukhientuxa.giaodien.LopVeButLaser;
import com.dieukhientuxa.giaodien.ManChanRiengTu;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import com.dieukhientuxa.tienich.TienIchMang;
import java.awt.AWTException;
import java.awt.Dimension;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * TCP Host Server (Máy bị điều khiển) integrating:
 * - TCP Socket Control & File Transfer ({@link ServerSocket})
 * - UDP 8x8 Dirty-Tile Screen Streaming ({@link BoPhatManHinh})
 * - UDP Broadcast LAN Discovery ({@link DichVuQuetMangLan})
 * - Mobile Phone HTTP + WebSocket Controller ({@link CongWebDiDong})
 * - 3NF Microsoft SQL Server Persistence ({@link QuanLyCsdlSql})
 */
public final class MayChuDieuKhien {

    public static final int DEFAULT_TCP_PORT = 9500;

    public enum State {
        STOPPED,
        LISTENING,
        CONNECTED
    }

    public record ApprovalResult(boolean accepted, CheDoQuyen grantedMode, String reason) {
    }

    @FunctionalInterface
    public interface ApprovalHandler {
        ApprovalResult approve(String clientName, String clientIp, CheDoQuyen requestedMode);
    }

    public interface HostObserver {
        void onStateChanged(State state, String detail);

        void onChatReceived(String sender, String message, long timestamp);

        void onClipboardReceived(String text);

        default void onMobileStateChanged(boolean connected, String mobileDescription) {
        }

        default void onPrivacyModeChanged(boolean active) {
        }

        default void onVoiceStateChanged(boolean active, String detail) {
        }

        default void onMobileSpeechReceived(String sender, String text) {
        }
    }

    private final KhoNhatKyHeThong auditLog;
    private final QuanLyCsdlSql dbManager;
    private final HostObserver observer;
    private final BoTruyenTepTin.TransferObserver transferObserver;
    private final BoDieuKhienChuotPhim robotController;
    private final BoPhatManHinh tileStreamer;
    private final LopVeButLaser annotationOverlay = new LopVeButLaser();
    private final ManChanRiengTu privacyCurtain = new ManChanRiengTu();
    private final BoXuLyDamThoai hostVoiceEngine = new BoXuLyDamThoai(this::sendEncryptedAudioPacket);
    private final AtomicLong receivedAudioFrames = new AtomicLong(0);
    private final DichVuQuetMangLan discoveryService = new DichVuQuetMangLan();
    private final DichVuXuyenMang internetTunnel = new DichVuXuyenMang();
    private final DichVuRelayTuHost relayClient = new DichVuRelayTuHost();
    private final BoGioiHanThuSai pinRateLimiter = new BoGioiHanThuSai();
    private final CongWebDiDong mobileGateway;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean approvalInProgress = new AtomicBoolean(false);
    private final Object sendLock = new Object();
    private final Object sessionEstablishmentLock = new Object();
    private final java.util.concurrent.ExecutorService hostControlPool =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "DieuKhienTuXa-Host-ControlTx");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.ExecutorService busyRejectPool =
            java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "DieuKhienTuXa-Host-BusyReject");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.BlockingQueue<byte[]> hostAudioTxQueue =
            new java.util.concurrent.LinkedBlockingQueue<>(16);
    private final Thread hostAudioTxThread;

    private volatile boolean sessionHandshaking = false;
    private volatile long lastInboundActivityNs = 0L;
    private volatile int listenPort = DEFAULT_TCP_PORT;
    private volatile int mobileWebPort = CongWebDiDong.DEFAULT_WEB_PORT;
    private volatile String securityPin = TienIchMang.generateSixDigitPin();
    private volatile boolean requirePin = true;
    private volatile boolean askManualApproval = false;
    private volatile CheDoQuyen defaultPermission = CheDoQuyen.FULL_CONTROL;
    private volatile CheDoQuyen activeSessionPermission = CheDoQuyen.FULL_CONTROL;
    private volatile ApprovalHandler approvalHandler;

    private volatile ServerSocket serverSocket;
    private volatile Closeable activeTransport;
    private volatile DataOutputStream activeOut;
    private volatile MaHoaPhien activeSessionCrypto;
    private volatile BoTruyenTepTin fileEngine;
    private volatile String connectedPeerName = "";
    private volatile double lastMeasuredRttMs = 0.0;

    // 3NF Database tracking IDs
    private volatile int localHostDeviceId = -1;
    private volatile int activeClientDeviceId = -1;
    private volatile long activeDbSessionId = -1L;

    private Thread acceptThread;

    public MayChuDieuKhien(
            KhoNhatKyHeThong auditLog,
            HostObserver observer,
            BoTruyenTepTin.TransferObserver transferObserver) throws AWTException {
        this(auditLog, null, observer, transferObserver);
    }

    public MayChuDieuKhien(
            KhoNhatKyHeThong auditLog,
            QuanLyCsdlSql dbManager,
            HostObserver observer,
            BoTruyenTepTin.TransferObserver transferObserver) throws AWTException {
        this.auditLog = auditLog;
        this.dbManager = dbManager;
        this.observer = observer;
        this.transferObserver = wrapTransferObserverForDb(transferObserver);
        this.robotController = new BoDieuKhienChuotPhim();
        this.tileStreamer = new BoPhatManHinh(robotController.getRobot(), robotController::getCaptureBounds);
        this.mobileGateway = new CongWebDiDong(
                robotController,
                auditLog,
                dbManager,
                () -> this.securityPin,
                () -> this.requirePin,
                new CongWebDiDong.MobileObserver() {
                    @Override
                    public void onMobileClientChanged(boolean connected, String mobileDesc) {
                        if (!connected) {
                            annotationOverlay.clearAll();
                            if (privacyCurtain.isActive()) {
                                privacyCurtain.setPrivacyActive(false, "");
                                if (observer != null) {
                                    observer.onPrivacyModeChanged(false);
                                }
                            }
                        }
                        if (observer != null) {
                            observer.onMobileStateChanged(connected, mobileDesc);
                        }
                    }

                    @Override
                    public void onMobileChatReceived(String sender, String message, long timestamp) {
                        if (observer != null) {
                            observer.onChatReceived(sender, message, timestamp);
                        }
                    }

                    @Override
                    public void onMobilePrivacyChanged(boolean active) {
                        if (observer != null) {
                            observer.onPrivacyModeChanged(active);
                        }
                    }

                    @Override
                    public void onMobileSpeechReceived(String sender, String text) {
                        if (observer != null) {
                            observer.onMobileSpeechReceived(sender, text);
                        }
                    }
                }
        );
        this.privacyCurtain.setOnLocalEmergencyDisable(this::handleLocalPrivacyUnlock);
        this.mobileGateway.setAnnotationOverlay(this.annotationOverlay);
        this.mobileGateway.setPrivacyCurtain(this.privacyCurtain);
        this.mobileGateway.setTransferObserver(this.transferObserver);
        this.mobileGateway.setDesktopTunnelHandler(this::handleTunneledDesktopClient);
        this.mobileGateway.setExternalControllerLock(
                () -> hasConnectedClient() || sessionHandshaking,
                () -> this.connectedPeerName);
        this.mobileGateway.setSharedSessionLock(this.sessionEstablishmentLock);

        this.hostAudioTxThread = new Thread(this::hostAudioSendLoop, "DieuKhienTuXa-Host-AudioTx");
        this.hostAudioTxThread.setDaemon(true);
        this.hostAudioTxThread.start();
    }

    private BoTruyenTepTin.TransferObserver wrapTransferObserverForDb(BoTruyenTepTin.TransferObserver delegate) {
        return new BoTruyenTepTin.TransferObserver() {
            @Override
            public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                if (delegate != null) {
                    delegate.onTransferStarted(id, fileName, totalBytes, outgoing);
                }
            }

            @Override
            public void onTransferProgress(int id, String fileName, long done, long total, boolean outgoing) {
                if (delegate != null) {
                    delegate.onTransferProgress(id, fileName, done, total, outgoing);
                }
            }

            @Override
            public void onTransferCompleted(int id, String fileName, Path savedPath, boolean verified, boolean outgoing, String note) {
                if (delegate != null) {
                    delegate.onTransferCompleted(id, fileName, savedPath, verified, outgoing, note);
                }
            }

            @Override
            public void onTransferAuditRecord(String fileName, long fileSize, String sha256Hex, boolean verified, boolean outgoing) {
                if (dbManager != null && activeDbSessionId > 0) {
                    int senderDevId = outgoing ? localHostDeviceId : activeClientDeviceId;
                    dbManager.recordFileTransferAsync(activeDbSessionId, senderDevId, fileName, fileSize, sha256Hex, verified);
                }
                if (delegate != null) {
                    delegate.onTransferAuditRecord(fileName, fileSize, sha256Hex, verified, outgoing);
                }
            }

            @Override
            public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                if (delegate != null) {
                    delegate.onTransferFailed(id, fileName, reason, outgoing);
                }
            }
        };
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean hasConnectedClient() {
        return activeTransport != null && activeOut != null;
    }

    public DichVuXuyenMang getInternetTunnel() {
        return internetTunnel;
    }

    public DichVuRelayTuHost getRelayClient() {
        return relayClient;
    }

    public String getConfiguredRelayUrl() {
        if (dbManager != null && dbManager.getConfig() != null) {
            return dbManager.getConfig().getRelayUrl();
        }
        return "";
    }

    public void acceptRelayDesktopClient(
            Closeable transportClose,
            String remoteIp,
            DataInputStream in,
            DataOutputStream out) {
        handleTunneledDesktopClient(transportClose, remoteIp, in, out);
    }

    public boolean hasAnyRemoteController() {
        return hasConnectedClient() || mobileGateway.hasActiveMobileClient();
    }

    public String getActiveControllerDescription() {
        if (hasConnectedClient()) {
            return connectedPeerName;
        }
        if (mobileGateway.hasActiveMobileClient()) {
            return mobileGateway.getActiveMobileName();
        }
        return "thiết bị khác";
    }

    public CongWebDiDong getMobileGateway() {
        return mobileGateway;
    }

    public void setVoiceSpeechListener(BoXuLyDamThoai.SpeechFrameListener listener) {
        this.hostVoiceEngine.setSpeechFrameListener(listener);
    }

    public int getListenPort() {
        return listenPort;
    }

    public int getMobileWebPort() {
        return mobileWebPort;
    }

    public void setMobileWebPort(int mobileWebPort) {
        this.mobileWebPort = mobileWebPort;
    }

    public String getSecurityPin() {
        return securityPin;
    }

    public String regeneratePin() {
        this.securityPin = TienIchMang.generateSixDigitPin();
        auditLog.log("SECURITY", "LocalHost", "Đã tạo mã PIN bảo mật mới: " + TienIchMang.formatPin(securityPin));
        return securityPin;
    }

    public void setRequirePin(boolean requirePin) {
        this.requirePin = requirePin;
    }

    public boolean isRequirePin() {
        return requirePin;
    }

    public void setAskManualApproval(boolean askManualApproval) {
        this.askManualApproval = askManualApproval;
    }

    public boolean isAskManualApproval() {
        return askManualApproval;
    }

    public void setApprovalHandler(ApprovalHandler approvalHandler) {
        this.approvalHandler = approvalHandler;
    }

    public CheDoQuyen getPermissionMode() {
        return defaultPermission;
    }

    public void setPermissionMode(CheDoQuyen mode) {
        if (mode == null) {
            return;
        }
        this.defaultPermission = mode;
        this.activeSessionPermission = mode;
        this.robotController.setPermissionMode(mode);
        if (!mode.canControlInput() && privacyCurtain.isActive()) {
            privacyCurtain.setPrivacyActive(false, "");
            if (hasConnectedClient()) {
                runHostControlAsync(() -> {
                    try {
                        sendFrame(LoaiGoiTin.PRIVACY_MODE, out -> out.writeBoolean(false));
                    } catch (IOException ignored) {
                    }
                });
            }
            mobileGateway.notifyPrivacyModeChanged(false);
            if (observer != null) {
                observer.onPrivacyModeChanged(false);
            }
        }
        discoveryService.publishPresenceNow();
        if (hasConnectedClient()) {
            final String peerSnapshot = this.connectedPeerName;
            final long sessIdSnapshot = this.activeDbSessionId;
            runHostControlAsync(() -> {
                try {
                    sendFrame(LoaiGoiTin.PERMISSION_UPDATE, out -> out.writeByte(mode.getCode()));
                    auditLog.log("PERMISSION", peerSnapshot, "Đã chuyển quyền phiên sang: " + mode.getDisplayName());
                    if (dbManager != null && sessIdSnapshot > 0) {
                        dbManager.updateSessionModeAsync(sessIdSnapshot, mode);
                    }
                } catch (IOException ignored) {
                }
            });
        }
        mobileGateway.notifyPermissionChanged(mode);
    }

    public void notifyTunnelChanged() {
        discoveryService.publishPresenceNow();
    }

    public void configureStreamer(int qualityPercent, int targetFps, boolean dirtyOnly, boolean forceKeyframe) {
        tileStreamer.configure(qualityPercent, targetFps, dirtyOnly, forceKeyframe);
    }

    public ThongKeLuong snapshotStats() {
        return tileStreamer.snapshotStats(lastMeasuredRttMs);
    }

    public String getConnectedPeerName() {
        return connectedPeerName;
    }

    public boolean isPrivacyModeActive() {
        return privacyCurtain.isActive();
    }

    public boolean isVoiceCallActive() {
        return hostVoiceEngine.isCallActive();
    }

    public boolean isHostMicMuted() {
        return hostVoiceEngine.isMicMuted();
    }

    public void setHostMicMuted(boolean muted) {
        hostVoiceEngine.setMicMuted(muted);
    }

    public long getReceivedAudioFramesCount() {
        return receivedAudioFrames.get();
    }

    public void sendCustomAudioPacket(byte[] ulawPacket) {
        sendEncryptedAudioPacket(ulawPacket);
    }

    public String toggleHostVoiceCall() {
        if (!hasConnectedClient()) {
            return "Chưa có máy tính đối tác kết nối để đàm thoại";
        }
        if (hostVoiceEngine.isCallActive()) {
            hostVoiceEngine.stopCall();
            hostAudioTxQueue.clear();
            runHostControlAsync(() -> {
                try {
                    sendFrame(LoaiGoiTin.VOICE_STATE, out -> {
                        out.writeBoolean(false);
                        out.writeUTF("Máy chủ đã kết thúc đàm thoại");
                    });
                } catch (IOException ignored) {
                }
            });
            auditLog.log("Đàm thoại", connectedPeerName, "Máy chủ đã tắt đàm thoại giọng nói");
            if (observer != null) {
                observer.onVoiceStateChanged(false, "Đã tắt đàm thoại");
            }
            return "Đã tắt đàm thoại giọng nói";
        } else {
            String status = hostVoiceEngine.startCall(true);
            runHostControlAsync(() -> {
                try {
                    sendFrame(LoaiGoiTin.VOICE_STATE, out -> {
                        out.writeBoolean(true);
                        out.writeUTF(status);
                    });
                } catch (IOException ignored) {
                }
            });
            auditLog.log("Đàm thoại", connectedPeerName, "Máy chủ bật đàm thoại 2 chiều (" + status + ")");
            if (observer != null) {
                observer.onVoiceStateChanged(true, status);
            }
            return status;
        }
    }

    private void handleLocalPrivacyUnlock() {
        auditLog.log("Riêng tư", "Máy chủ vật lý", "Chủ máy đã bấm Mở lại màn hình vật lý tại chỗ");
        if (hasConnectedClient()) {
            runHostControlAsync(() -> {
                try {
                    sendFrame(LoaiGoiTin.PRIVACY_MODE, out -> out.writeBoolean(false));
                } catch (IOException ignored) {
                }
            });
        }
        mobileGateway.notifyPrivacyModeChanged(false);
        if (observer != null) {
            observer.onPrivacyModeChanged(false);
        }
    }

    private void sendEncryptedAudioPacket(byte[] ulawPacket) {
        if (!hasConnectedClient() || ulawPacket == null || ulawPacket.length == 0) {
            return;
        }
        if (!hostAudioTxQueue.offer(ulawPacket)) {
            hostAudioTxQueue.poll();
            hostAudioTxQueue.offer(ulawPacket);
        }
    }

    private void hostAudioSendLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                byte[] pkt = hostAudioTxQueue.take();
                if (!hasConnectedClient() || pkt == null || pkt.length == 0) {
                    continue;
                }
                sendFrame(LoaiGoiTin.AUDIO_FRAME, out -> {
                    out.writeShort(pkt.length);
                    out.write(pkt);
                });
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException ignored) {
            }
        }
    }

    private void runHostControlAsync(Runnable action) {
        if (!hostControlPool.isShutdown()) {
            try {
                hostControlPool.execute(action);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
            }
        }
    }

    public void refreshLocalHostRegistrationInDb() {
        if (dbManager != null && dbManager.isOnline()) {
            Dimension screen = robotController.getScreenSize();
            String hostName = TienIchMang.getLocalHostName();
            String primaryIp = TienIchMang.discoverLocalIpv4Addresses().get(0);
            this.localHostDeviceId = dbManager.upsertDeviceSync(
                    "DESKTOP-" + hostName,
                    hostName,
                    "MAY_TINH",
                    System.getProperty("os.name", "Windows"),
                    screen.width,
                    screen.height,
                    primaryIp
            );
            this.mobileGateway.setLocalHostDeviceId(this.localHostDeviceId);
        }
    }

    public synchronized void start(int port) throws IOException {
        if (running.get()) {
            return;
        }
        if (port < 1024 || port > 65535) {
            throw new IllegalArgumentException("Cổng TCP phải nằm trong khoảng 1024..65535");
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));

        this.listenPort = port;
        this.serverSocket = ss;
        this.running.set(true);

        refreshLocalHostRegistrationInDb();

        discoveryService.startResponder(
                () -> this.listenPort,
                () -> this.defaultPermission,
                () -> this.requirePin,
                () -> this.internetTunnel.getCurrentDomain()
        );

        try {
            mobileGateway.start(mobileWebPort);
        } catch (IOException mobileEx) {
            auditLog.log("WARN", "MobileWeb", "Cổng Web di động " + mobileWebPort + " đang bận: " + mobileEx.getMessage());
        }

        auditLog.log("SERVER", "0.0.0.0:" + port,
                "Máy chủ TCP mở cổng " + port + " | Mobile Web :" + mobileGateway.getListenPort() + " | UDP LAN :9502");
        if (observer != null) {
            observer.onStateChanged(State.LISTENING, "Đang lắng nghe cổng " + port);
        }

        acceptThread = new Thread(this::acceptLoop, "DieuKhienTuXa-Host-AcceptLoop");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        discoveryService.stopResponder();
        internetTunnel.stop();
        relayClient.stop();
        mobileGateway.stop();
        hostVoiceEngine.stopCall();
        privacyCurtain.setPrivacyActive(false, "");
        annotationOverlay.clearAll();
        disconnectActiveClient("Máy chủ dừng dịch vụ");
        closeQuietly(serverSocket);
        serverSocket = null;
        robotController.releaseAllInputs();

        auditLog.log("SERVER", "LocalHost", "Đã đóng ServerSocket, Mobile Web Gateway và giải phóng tài nguyên");
        if (observer != null) {
            observer.onStateChanged(State.STOPPED, "Đã dừng");
        }
    }

    public synchronized void restartMobileGateway(int newPort) throws IOException {
        if (newPort < 1024 || newPort > 65535) {
            throw new IllegalArgumentException("Cổng Web phải nằm trong khoảng 1024..65535");
        }
        this.mobileWebPort = newPort;
        if (!running.get()) {
            return;
        }
        mobileGateway.stop();
        mobileGateway.start(newPort);
    }

    public void disconnectActiveClient(String reason) {
        Runnable task = () -> {
            Closeable transport = this.activeTransport;
            if (transport != null) {
                try {
                    sendFrame(LoaiGoiTin.EXIT, out -> out.writeUTF(reason == null ? "Ngắt kết nối" : reason));
                } catch (IOException ignored) {
                }
                closeQuietly(transport);
            }
            mobileGateway.disconnectActiveMobile(reason == null ? "Ngắt kết nối" : reason);
            hostVoiceEngine.stopCall();
            hostAudioTxQueue.clear();
            if (privacyCurtain.isActive()) {
                privacyCurtain.setPrivacyActive(false, "");
                if (observer != null) {
                    observer.onPrivacyModeChanged(false);
                }
            }
            annotationOverlay.clearAll();
            tileStreamer.stop();
            robotController.releaseAllInputs();
        };
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            runHostControlAsync(task);
        } else {
            task.run();
        }
    }

    public void sendChat(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        String trimmed = message.trim();
        String safeText = trimmed.length() > 16_000 ? trimmed.substring(0, 16_000) : trimmed;
        String hostName = TienIchMang.getLocalHostName() + " (Máy chủ)";
        long now = System.currentTimeMillis();
        if (hasConnectedClient()) {
            final long sessId = this.activeDbSessionId;
            final int devId = this.localHostDeviceId;
            runHostControlAsync(() -> {
                try {
                    sendFrame(LoaiGoiTin.CHAT_MESSAGE, out -> {
                        out.writeUTF(hostName);
                        out.writeUTF(safeText);
                        out.writeLong(now);
                    });
                    if (dbManager != null && sessId > 0 && devId > 0) {
                        dbManager.recordChatMessageAsync(sessId, devId, safeText);
                    }
                } catch (IOException ignored) {
                }
            });
        }
        if (mobileGateway.hasActiveMobileClient()) {
            mobileGateway.sendChatToMobile(hostName, safeText);
        }
    }

    public boolean pushLocalClipboard() {
        if (!hasConnectedClient()) {
            return false;
        }
        try {
            Object data = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            if (data instanceof String text && !text.isBlank()) {
                final String peer = this.connectedPeerName;
                runHostControlAsync(() -> {
                    try {
                        sendFrame(LoaiGoiTin.CLIPBOARD_TEXT, out ->
                                KhungGoiTcp.writeLargeString(out, text, 2 * 1024 * 1024));
                        auditLog.log("CLIPBOARD", peer, "Đã đồng bộ Clipboard sang máy điều khiển (" + text.length() + " ký tự)");
                    } catch (IOException ignored) {
                    }
                });
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public void sendFile(Path file) {
        if (file == null) {
            return;
        }
        BoTruyenTepTin engine = this.fileEngine;
        if (engine != null && hasConnectedClient()) {
            engine.sendFileAsync(file);
        } else if (mobileGateway.hasActiveMobileClient()) {
            mobileGateway.offerFileToMobileAsync(file);
        }
    }

    public void shutdown() {
        stop();
        hostAudioTxThread.interrupt();
        hostControlPool.shutdownNow();
        busyRejectPool.shutdownNow();
        tileStreamer.shutdown();
        privacyCurtain.dispose();
        annotationOverlay.dispose();
        robotController.shutdown();
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket incoming = ss.accept();
                if (hasAnyRemoteController() || sessionHandshaking) {
                    if (!busyRejectPool.isShutdown()) {
                        try {
                            busyRejectPool.execute(() -> rejectBusySocket(incoming));
                        } catch (java.util.concurrent.RejectedExecutionException rej) {
                            closeQuietly(incoming);
                        }
                    } else {
                        closeQuietly(incoming);
                    }
                    continue;
                }
                Thread sessionThread = new Thread(() -> handleClientSession(incoming), "DieuKhienTuXa-Host-Session");
                sessionThread.setDaemon(true);
                sessionThread.start();
            } catch (IOException ex) {
                if (running.get()) {
                    auditLog.log("ERROR", "ServerSocket", "Lỗi accept(): " + ex.getMessage());
                }
            }
        }
    }

    private void rejectBusySocket(Socket incoming) {
        try (Socket s = incoming;
             DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            s.setSoTimeout(800);
            KhungGoiTcp hello = KhungGoiTcp.read(in);
            if (hello.getType() == LoaiGoiTin.AUTH_HELLO) {
                KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF("Từ chối truy cập: Máy chủ đang được điều khiển bởi " + getActiveControllerDescription());
                    w.writeUTF(TienIchMang.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                });
            }
        } catch (IOException ignored) {
        }
    }

    private void handleTunneledDesktopClient(
            Closeable transportClose,
            String remoteIp,
            DataInputStream in,
            DataOutputStream out) {
        if (hasAnyRemoteController()) {
            try {
                KhungGoiTcp hello = KhungGoiTcp.read(in);
                if (hello.getType() == LoaiGoiTin.AUTH_HELLO) {
                    KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                        w.writeBoolean(false);
                        w.writeUTF("Từ chối truy cập: Máy chủ đang được điều khiển bởi " + getActiveControllerDescription());
                        w.writeUTF(TienIchMang.getLocalHostName());
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                    });
                }
            } catch (IOException ignored) {
            } finally {
                closeQuietly(transportClose);
            }
            return;
        }
        runDesktopSessionCore(transportClose, null, remoteIp, remoteIp + " (Internet)", in, out);
    }

    private void handleClientSession(Socket socket) {
        String remoteIp = socket.getInetAddress().getHostAddress();
        String remoteEndpoint = remoteIp + ":" + socket.getPort();
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setSoTimeout(8000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            runDesktopSessionCore(socket, socket.getInetAddress(), remoteIp, remoteEndpoint, in, out);
        } catch (IOException ex) {
            closeQuietly(socket);
        }
    }

    private void runDesktopSessionCore(
            Closeable transport,
            InetAddress directUdpPeerAddr,
            String remoteIp,
            String remoteEndpoint,
            DataInputStream in,
            DataOutputStream out) {
        String disconnectReason = "Kết thúc phiên";
        boolean sessionEstablished = false;

        try {
            KhungGoiTcp helloFrame = KhungGoiTcp.read(in);
            if (helloFrame.getType() != LoaiGoiTin.AUTH_HELLO) {
                closeQuietly(transport);
                return;
            }

            DataInputStream helloIn = helloFrame.payloadReader();
            String clientName = helloIn.readUTF();
            String clientPin = helloIn.readUTF().replaceAll("\\s+", "");
            int clientUdpPort = helloIn.readInt();
            boolean clientRequestedViewOnly = helloIn.readBoolean();
            byte[] clientEcdhPub = null;
            if (helloIn.available() >= 2) {
                int pubLen = helloIn.readUnsignedShort();
                if (pubLen > 0 && pubLen <= 512 && helloIn.available() >= pubLen) {
                    clientEcdhPub = new byte[pubLen];
                    helloIn.readFully(clientEcdhPub);
                }
            }

            if (transport instanceof Socket sock) {
                sock.setSoTimeout(0);
            }

            long blockedSec = pinRateLimiter.remainingBlockSeconds(remoteIp);
            if (blockedSec > 0) {
                auditLog.log("Bảo mật", remoteEndpoint, "Tạm chặn " + clientName + " (" + blockedSec + "s) do nhập sai mã PIN nhiều lần");
                KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF("Tạm khóa kết nối " + blockedSec + " giây do nhập sai mã PIN quá nhiều lần.");
                    w.writeUTF(TienIchMang.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                });
                closeQuietly(transport);
                return;
            }

            if (requirePin && !BoMaHoaMatKhau.constantTimeEqualsSecret(securityPin, clientPin)) {
                boolean nowBlocked = pinRateLimiter.recordFailure(remoteIp);
                auditLog.log("AUTH_FAIL", remoteEndpoint,
                        "Từ chối " + clientName + ": Sai mã PIN" + (nowBlocked ? " (đã tạm khóa IP 2 phút)" : ""));
                KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF(nowBlocked
                            ? "Sai mã PIN quá nhiều lần. Đã tạm khóa kết nối từ địa chỉ này trong 2 phút."
                            : "Mã PIN không chính xác");
                    w.writeUTF(TienIchMang.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                });
                closeQuietly(transport);
                return;
            }
            pinRateLimiter.recordSuccess(remoteIp);

            CheDoQuyen grantedMode = clientRequestedViewOnly ? CheDoQuyen.VIEW_ONLY : defaultPermission;

            if (askManualApproval && approvalHandler != null) {
                if (!approvalInProgress.compareAndSet(false, true)) {
                    KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                        w.writeBoolean(false);
                        w.writeUTF("Máy chủ đang xử lý một yêu cầu kết nối khác, vui lòng thử lại sau vài giây.");
                        w.writeUTF(TienIchMang.getLocalHostName());
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                    });
                    closeQuietly(transport);
                    return;
                }
                ApprovalResult decision;
                try {
                    decision = approvalHandler.approve(clientName, remoteIp, grantedMode);
                } finally {
                    approvalInProgress.set(false);
                }
                if (!decision.accepted()) {
                    auditLog.log("AUTH_DENY", remoteEndpoint, "Người dùng từ chối kết nối từ " + clientName);
                    KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                        w.writeBoolean(false);
                        w.writeUTF(decision.reason());
                        w.writeUTF(TienIchMang.getLocalHostName());
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeInt(0);
                        w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                    });
                    closeQuietly(transport);
                    return;
                }
                grantedMode = decision.grantedMode();
            }

            // Bắt buộc thiết lập mã hóa đầu-cuối ECDH + AES-256-GCM TRƯỚC khi mở phiên (chặn hạ cấp)
            if (clientEcdhPub == null || clientEcdhPub.length == 0) {
                auditLog.log("Bảo mật", remoteEndpoint, "Từ chối " + clientName + ": Không hỗ trợ mã hóa đầu-cuối ECDH AES-256-GCM");
                KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF("Từ chối kết nối: Thiết bị đối tác bắt buộc phải hỗ trợ mã hóa đầu-cuối ECDH AES-256-GCM.");
                    w.writeUTF(TienIchMang.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                });
                closeQuietly(transport);
                return;
            }
            MaHoaPhien negotiatedCrypto;
            byte[] hostEcdhPub;
            try {
                KeyPair hostEc = MaHoaPhien.generateEphemeralEcKeyPair();
                hostEcdhPub = hostEc.getPublic().getEncoded();
                negotiatedCrypto = MaHoaPhien.deriveFromEcdh(hostEc, clientEcdhPub, clientPin, true);
            } catch (Exception cryptoEx) {
                auditLog.log("Bảo mật", remoteEndpoint, "Lỗi thương lượng ECDH với " + clientName + ": " + cryptoEx.getMessage());
                KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                    w.writeBoolean(false);
                    w.writeUTF("Không thể thiết lập khóa mã hóa đầu-cuối ECDH.");
                    w.writeUTF(TienIchMang.getLocalHostName());
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeInt(0);
                    w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                });
                closeQuietly(transport);
                return;
            }

            boolean reservedHandshakeSlot = false;
            try {
                synchronized (sessionEstablishmentLock) {
                    if (hasAnyRemoteController() || sessionHandshaking) {
                        KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, w -> {
                            w.writeBoolean(false);
                            w.writeUTF("Từ chối truy cập: Máy chủ đang được điều khiển bởi " + getActiveControllerDescription());
                            w.writeUTF(TienIchMang.getLocalHostName());
                            w.writeInt(0);
                            w.writeInt(0);
                            w.writeInt(0);
                            w.writeByte(CheDoQuyen.VIEW_ONLY.getCode());
                        });
                        closeQuietly(transport);
                        return;
                    }
                    sessionHandshaking = true;
                    reservedHandshakeSlot = true;
                }

                boolean isInternetTunnel = (directUdpPeerAddr == null);
                String peerDisplayName = clientName + " (" + remoteIp + (isInternetTunnel ? " • Xuyên mạng" : "") + ")";
                BoDieuKhienChuotPhim.MonitorDescriptor initialMonitor = this.robotController.selectMonitor(0);

                int clientDevId = -1;
                long dbSessId = -1L;
                if (dbManager != null && dbManager.isOnline()) {
                    if (localHostDeviceId <= 0) {
                        refreshLocalHostRegistrationInDb();
                    }
                    clientDevId = dbManager.upsertDeviceSync(
                            "DESKTOP-" + clientName + "-" + remoteIp,
                            clientName,
                            "MAY_TINH",
                            isInternetTunnel ? "Máy tính (Xuyên mạng)" : "Máy tính Desktop",
                            null,
                            null,
                            remoteIp
                    );
                    dbSessId = dbManager.createSessionSync(
                            localHostDeviceId,
                            clientDevId,
                            grantedMode,
                            "TCP_UDP_MAY_TINH",
                            remoteIp,
                            listenPort
                    );
                }

                InetSocketAddress initialUdpTarget = (directUdpPeerAddr != null && clientUdpPort > 0)
                        ? new InetSocketAddress(directUdpPeerAddr, clientUdpPort)
                        : null;
                // Chỉ mở cổng UDP trước, CHƯA gửi khung hình nào cho tới khi AUTH_RESULT + E2EE hoàn tất!
                int serverUdpPort = tileStreamer.prepareSession(
                        initialUdpTarget, directUdpPeerAddr, this::sendScreenTileFrame, negotiatedCrypto);
                Dimension screen = robotController.getScreenSize();
                final CheDoQuyen finalGranted = grantedMode;
                final byte[] finalHostPub = hostEcdhPub;
                final int monitorOptionsCount = robotController.listMonitors().size();
                final String initialMonitorLabel = initialMonitor.label();

                synchronized (sessionEstablishmentLock) {
                    synchronized (sendLock) {
                        KhungGoiTcp.write(out, LoaiGoiTin.AUTH_RESULT, null, w -> {
                            w.writeBoolean(true);
                            w.writeUTF("Kết nối thành công");
                            w.writeUTF(TienIchMang.getLocalHostName());
                            w.writeInt(screen.width);
                            w.writeInt(screen.height);
                            w.writeInt(serverUdpPort);
                            w.writeByte(finalGranted.getCode());
                            w.writeShort(finalHostPub.length);
                            if (finalHostPub.length > 0) {
                                w.write(finalHostPub);
                            }
                            w.writeShort(monitorOptionsCount);
                            w.writeUTF(initialMonitorLabel);
                        });
                        // Kích hoạt E2EE AES-256-GCM và công bố activeOut/activeTransport ĐỒNG THỜI ngay sau AUTH_RESULT
                        this.activeOut = out;
                        this.activeSessionCrypto = negotiatedCrypto;
                        this.activeTransport = transport;
                    }
                    this.connectedPeerName = peerDisplayName;
                    this.activeSessionPermission = finalGranted;
                    this.robotController.setPermissionMode(finalGranted);
                    this.receivedAudioFrames.set(0);
                    this.activeClientDeviceId = clientDevId;
                    this.activeDbSessionId = dbSessId;
                    this.fileEngine = new BoTruyenTepTin(this::sendFrame, transferObserver);
                    this.lastInboundActivityNs = System.nanoTime();
                    this.sessionHandshaking = false;
                    reservedHandshakeSlot = false;
                    sessionEstablished = true;
                }

                // Bây giờ mở khóa cho luồng truyền hình bắt đầu gửi khung hình đã mã hóa E2EE
                tileStreamer.beginStreaming();

                String e2eeTag = (negotiatedCrypto != null)
                        ? (" • E2EE AES-256-GCM [" + negotiatedCrypto.getFingerprintShort() + "]")
                        : "";
                auditLog.log("Kết nối", connectedPeerName,
                        "Phiên bắt đầu (" + (isInternetTunnel ? "Xuyên mạng TLS WebSocket" : "Mạng LAN")
                                + e2eeTag + ") — " + finalGranted.getDisplayName());
                if (observer != null) {
                    observer.onStateChanged(State.CONNECTED, "Đang kết nối: " + connectedPeerName);
                }

                Thread pingThread = new Thread(() -> hostPingLoop(transport), "DieuKhienTuXa-Host-Ping");
                pingThread.setDaemon(true);
                pingThread.start();

                while (running.get() && this.activeTransport == transport) {
                    KhungGoiTcp frame = KhungGoiTcp.read(in, this.activeSessionCrypto);
                    this.lastInboundActivityNs = System.nanoTime();
                    if (!processClientFrame(frame)) {
                        disconnectReason = "Đối tác chủ động thoát (EXIT)";
                        auditLog.log("Ngắt kết nối", connectedPeerName, disconnectReason);
                        break;
                    }
                }
            } finally {
                if (reservedHandshakeSlot) {
                    synchronized (sessionEstablishmentLock) {
                        sessionHandshaking = false;
                    }
                    tileStreamer.stop();
                }
            }
        } catch (EOFException ex) {
            disconnectReason = "Máy điều khiển đã đóng kết nối";
            if (sessionEstablished) {
                auditLog.log("Ngắt kết nối", remoteEndpoint, disconnectReason);
            }
        } catch (IOException ex) {
            disconnectReason = "Ngắt kết nối: " + ex.getMessage();
            if (running.get() && sessionEstablished) {
                auditLog.log("Ngắt kết nối", remoteEndpoint, disconnectReason);
            }
        } finally {
            if (sessionEstablished) {
                boolean ownsCurrentSession;
                boolean hadVoice = false;
                boolean hadPrivacy = false;
                synchronized (sessionEstablishmentLock) {
                    ownsCurrentSession = (this.activeTransport == transport);
                    if (ownsCurrentSession) {
                        long streamedBytes = tileStreamer.snapshotStats(lastMeasuredRttMs).totalBytesTransferred();
                        if (dbManager != null && activeDbSessionId > 0) {
                            dbManager.closeSessionAsync(activeDbSessionId, streamedBytes, disconnectReason);
                            activeDbSessionId = -1L;
                        }
                        tileStreamer.stop();
                        hadVoice = hostVoiceEngine.isCallActive();
                        hostVoiceEngine.stopCall();
                        hostAudioTxQueue.clear();
                        hadPrivacy = privacyCurtain.isActive();
                        privacyCurtain.setPrivacyActive(false, "");
                        annotationOverlay.clearAll();
                        robotController.releaseAllInputs();
                        this.activeSessionPermission = this.defaultPermission;
                        this.robotController.setPermissionMode(this.defaultPermission);
                        if (fileEngine != null) {
                            fileEngine.shutdown();
                            fileEngine = null;
                        }
                        synchronized (sendLock) {
                            activeOut = null;
                            activeSessionCrypto = null;
                        }
                        activeTransport = null;
                        connectedPeerName = "";
                        lastMeasuredRttMs = 0.0;
                    }
                }
                if (ownsCurrentSession && observer != null) {
                    if (hadVoice) {
                        observer.onVoiceStateChanged(false, "");
                    }
                    if (hadPrivacy) {
                        observer.onPrivacyModeChanged(false);
                    }
                    if (running.get()) {
                        observer.onStateChanged(State.LISTENING, "Đang lắng nghe cổng " + listenPort);
                    }
                }
            }
            closeQuietly(transport);
        }
    }

    private void sendScreenTileFrame(
            int frameId, int tileIdx, int tx, int ty, int tw, int th, int screenW, int screenH, byte[] jpegBytes)
            throws IOException {
        sendFrame(LoaiGoiTin.SCREEN_TILE, out -> {
            out.writeInt(frameId);
            out.writeShort(tileIdx);
            out.writeShort(tx);
            out.writeShort(ty);
            out.writeShort(tw);
            out.writeShort(th);
            out.writeShort(screenW);
            out.writeShort(screenH);
            out.writeInt(jpegBytes.length);
            out.write(jpegBytes);
        });
    }

    private void hostPingLoop(Closeable sessionTransport) {
        while (running.get() && sessionTransport == activeTransport) {
            try {
                long nowNs = System.nanoTime();
                long idleNs = nowNs - this.lastInboundActivityNs;
                if (this.lastInboundActivityNs > 0L && idleNs > 15_000_000_000L) {
                    auditLog.log("Ngắt kết nối", connectedPeerName, "Hết thời gian chờ phản hồi mạng (15 giây)");
                    closeQuietly(sessionTransport);
                    break;
                }
                sendFrame(LoaiGoiTin.PING, out -> out.writeLong(nowNs));
                Thread.sleep(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ex) {
                if (sessionTransport == activeTransport) {
                    closeQuietly(sessionTransport);
                }
                break;
            }
        }
    }

    private boolean processClientFrame(KhungGoiTcp frame) throws IOException {
        DataInputStream in = frame.payloadReader();
        switch (frame.getType()) {
            case MOUSE_MOVE -> {
                int normX = in.readInt();
                int normY = in.readInt();
                robotController.moveMouse(normX, normY);
            }
            case MOUSE_BUTTON -> {
                byte button = in.readByte();
                boolean pressed = in.readBoolean();
                int normX = in.readInt();
                int normY = in.readInt();
                robotController.mouseButton(button, pressed, normX, normY);
            }
            case MOUSE_WHEEL -> {
                int wheel = in.readInt();
                robotController.mouseWheel(wheel);
            }
            case KEY_EVENT -> {
                int keyCode = in.readInt();
                boolean pressed = in.readBoolean();
                robotController.keyEvent(keyCode, pressed);
            }
            case TEXT_INPUT -> {
                String unicodeText = in.readUTF();
                robotController.typeUnicodeText(unicodeText);
            }
            case SYSTEM_SHORTCUT -> {
                byte shortcutId = in.readByte();
                robotController.executeSystemShortcut(shortcutId);
            }
            case MONITOR_SELECT -> {
                int requestedIdx = in.readShort();
                BoDieuKhienChuotPhim.MonitorDescriptor md = (requestedIdx == -99)
                        ? robotController.cycleNextMonitor()
                        : robotController.selectMonitor(requestedIdx);
                annotationOverlay.clearAll();
                tileStreamer.requestKeyframe();
                int totalChoices = robotController.listMonitors().size();
                sendFrame(LoaiGoiTin.MONITOR_INFO, out -> {
                    out.writeShort(md.index());
                    out.writeInt(md.bounds().width);
                    out.writeInt(md.bounds().height);
                    out.writeShort(totalChoices);
                    out.writeUTF(md.label());
                });
                auditLog.log("Màn hình", connectedPeerName, "Đã chuyển sang: " + md.label());
            }
            case ANNOTATION_EVENT -> {
                byte action = in.readByte();
                if (action == KhungGoiTcp.ANNOTATION_CLEAR) {
                    annotationOverlay.clearAll();
                } else if (action == KhungGoiTcp.ANNOTATION_STROKE) {
                    int nx1 = in.readUnsignedShort();
                    int ny1 = in.readUnsignedShort();
                    int nx2 = in.readUnsignedShort();
                    int ny2 = in.readUnsignedShort();
                    byte colorId = in.readByte();
                    annotationOverlay.addNormalizedStroke(
                            robotController.getCaptureBounds(), nx1, ny1, nx2, ny2, colorId);
                }
            }
            case STREAM_CONFIG -> {
                in.readInt(); // quality (auto-managed)
                int requestedFps = in.readInt();
                in.readBoolean(); // dirtyOnly
                boolean forceKey = in.readBoolean();
                if (requestedFps == -1) {
                    tileStreamer.forceTcpFallback();
                    auditLog.log("Mạng", connectedPeerName, "Máy khách kích hoạt truyền hình TCP dự phòng (UDP bị chặn)");
                } else if (requestedFps == -2) {
                    tileStreamer.onClientPacketLoss();
                } else if (forceKey) {
                    tileStreamer.requestKeyframe();
                }
            }
            case CHAT_MESSAGE -> {
                String sender = in.readUTF();
                String msg = in.readUTF();
                long ts = in.readLong();
                auditLog.log("CHAT", sender, msg);
                if (dbManager != null && activeDbSessionId > 0 && activeClientDeviceId > 0) {
                    dbManager.recordChatMessageAsync(activeDbSessionId, activeClientDeviceId, msg);
                }
                if (observer != null) {
                    observer.onChatReceived(sender, msg, ts);
                }
            }
            case CLIPBOARD_TEXT -> {
                if (!activeSessionPermission.canControlInput()) {
                    break;
                }
                String text = KhungGoiTcp.readLargeString(in, 2 * 1024 * 1024);
                try {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                } catch (Exception ignored) {
                }
                auditLog.log("CLIPBOARD", connectedPeerName, "Nhận nội dung Clipboard (" + text.length() + " ký tự)");
                if (observer != null) {
                    observer.onClipboardReceived(text);
                }
            }
            case PRIVACY_MODE -> {
                boolean requested = in.readBoolean();
                boolean allowed = requested && activeSessionPermission.canControlInput();
                privacyCurtain.setPrivacyActive(allowed, connectedPeerName);
                sendFrame(LoaiGoiTin.PRIVACY_MODE, out -> out.writeBoolean(allowed));
                auditLog.log("Riêng tư", connectedPeerName,
                        allowed ? "Đã BẬT Màn hình riêng tư chống nhìn trộm trên máy chủ"
                                : "Đã TẮT Màn hình riêng tư (hiển thị lại màn hình vật lý)");
                if (observer != null) {
                    observer.onPrivacyModeChanged(allowed);
                }
            }
            case VOICE_STATE -> {
                boolean active = in.readBoolean();
                String peerDetail = in.available() >= 2 ? in.readUTF() : "";
                if (active) {
                    boolean wasActive = hostVoiceEngine.isCallActive();
                    String hostAudioStatus = hostVoiceEngine.startCall(true);
                    auditLog.log("Đàm thoại", connectedPeerName,
                            "Đàm thoại 2 chiều AES-256-GCM đang bật — " + hostAudioStatus);
                    if (!wasActive) {
                        sendFrame(LoaiGoiTin.VOICE_STATE, out -> {
                            out.writeBoolean(true);
                            out.writeUTF(hostAudioStatus);
                        });
                    }
                    if (observer != null) {
                        observer.onVoiceStateChanged(true, hostAudioStatus);
                    }
                } else {
                    hostVoiceEngine.stopCall();
                    auditLog.log("Đàm thoại", connectedPeerName, "Đã kết thúc đàm thoại giọng nói");
                    if (observer != null) {
                        observer.onVoiceStateChanged(false,
                                peerDetail.isBlank() ? "Đối tác đã tắt đàm thoại" : peerDetail);
                    }
                }
            }
            case AUDIO_FRAME -> {
                int len = in.readUnsignedShort();
                if (len > 0 && len <= 4096) {
                    byte[] ulaw = new byte[len];
                    in.readFully(ulaw);
                    receivedAudioFrames.incrementAndGet();
                    hostVoiceEngine.acceptIncomingAudioPacket(ulaw);
                }
            }
            case FILE_START, FILE_CHUNK, FILE_END, FILE_STATUS -> {
                BoTruyenTepTin engine = this.fileEngine;
                if (engine != null) {
                    engine.handleFrame(frame);
                }
            }
            case PING -> {
                long sentNs = in.readLong();
                sendFrame(LoaiGoiTin.PONG, out -> out.writeLong(sentNs));
            }
            case PONG -> {
                long sentNs = in.readLong();
                this.lastMeasuredRttMs = Math.max(0.1, (System.nanoTime() - sentNs) / 1_000_000.0);
            }
            case EXIT -> {
                return false;
            }
            default -> {
            }
        }
        return true;
    }

    private void sendFrame(LoaiGoiTin type, KhungGoiTcp.PayloadWriter writer) throws IOException {
        synchronized (sendLock) {
            DataOutputStream out = this.activeOut;
            if (out == null) {
                throw new IOException("No active client stream");
            }
            KhungGoiTcp.write(out, type, this.activeSessionCrypto, writer);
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
