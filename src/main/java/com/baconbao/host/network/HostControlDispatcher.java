package com.baconbao.host.network;

import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.protocol.ControlPayloadCodec.KeyEventPayload;
import com.baconbao.common.protocol.ControlPayloadCodec.MouseButtonPayload;
import com.baconbao.common.protocol.ControlPayloadCodec.MouseMovePayload;
import com.baconbao.common.protocol.LabPayloadCodec;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.StreamControlCodec;
import com.baconbao.common.protocol.StreamControlCodec.KeyframeRequest;
import com.baconbao.common.protocol.StreamControlCodec.StartStream;
import com.baconbao.common.protocol.StreamControlCodec.StatsReport;
import com.baconbao.common.protocol.StreamControlCodec.StopStream;
import com.baconbao.common.protocol.StreamControlCodec.StreamControlMessage;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.common.util.AuditLogger;
import com.baconbao.common.util.ClipboardSyncManager;
import com.baconbao.common.util.FileTransferManager;
import com.baconbao.common.util.FileTransferManager.TransferListener;
import com.baconbao.common.util.FileTransferManager.TransferOutcome;
import com.baconbao.host.control.RobotInputExecutor;
import com.baconbao.host.stream.AdaptiveController;
import com.baconbao.host.stream.AdaptiveController.QualityLevel;
import com.baconbao.host.stream.ScreenCapturer;
import com.baconbao.host.stream.TileDifferencer;
import com.baconbao.host.stream.UdpStreamSender;
import com.baconbao.host.stream.UdpStreamSender.LogListener;
import com.baconbao.host.stream.UdpStreamSender.TcpControlSender;
import java.awt.AWTException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * Shared dispatcher for incoming remote control, {@code STREAM_CONTROL},
 * {@code CLIPBOARD_SYNC}, and {@code FILE_*} packets on the Host.
 */
public class HostControlDispatcher {

    private final RobotInputExecutor robotExecutor;
    private final AdaptiveController adaptiveController = new AdaptiveController();
    private final TileDifferencer tileDifferencer = new TileDifferencer();
    private final TcpControlSender tcpSender;
    private final LogListener logListener;

    private UdpStreamSender udpStreamSender;
    private volatile FileTransferManager fileTransferManager;
    private volatile ClipboardSyncManager clipboardSyncManager;
    private volatile TransferListener transferListener;
    private volatile Consumer<PermissionLevel> permissionChangeListener;
    private volatile String auditSessionId = "LAN";
    private volatile String auditPeerInfo = "Peer";
    private volatile String auditMode = "LAN";

    public HostControlDispatcher(
            RobotInputExecutor robotExecutor,
            TcpControlSender tcpSender,
            LogListener logListener) {
        this.robotExecutor = Objects.requireNonNull(robotExecutor, "robotExecutor must not be null");
        this.tcpSender = Objects.requireNonNull(tcpSender, "tcpSender must not be null");
        this.logListener = Objects.requireNonNull(logListener, "logListener must not be null");
    }

    public void setTransferListener(TransferListener transferListener) {
        this.transferListener = transferListener;
    }

    public void setPermissionChangeListener(Consumer<PermissionLevel> permissionChangeListener) {
        this.permissionChangeListener = permissionChangeListener;
    }

    public void setFullFrameMode(boolean fullFrameMode) {
        tileDifferencer.setFullFrameMode(fullFrameMode);
    }

    public void setAuditContext(String sessionId, String peerInfo, String mode) {
        this.auditSessionId = (sessionId == null) ? "0" : sessionId;
        this.auditPeerInfo = (peerInfo == null) ? "" : peerInfo;
        this.auditMode = (mode == null) ? "LAN" : mode;
    }

    /**
     * Starts bidirectional clipboard sync and initializes file transfer for the active session.
     */
    public synchronized void startSessionServices() {
        stopSessionServices();
        fileTransferManager = new FileTransferManager(tcpSender::send, new TransferListener() {
            @Override
            public void onTransferStarted(int transferId, String fileName, long totalBytes, boolean upload) {
                logListener.onLog((upload ? "Sending file: " : "Receiving file: ")
                        + fileName + " (" + totalBytes + " bytes)");
                if (transferListener != null) {
                    transferListener.onTransferStarted(transferId, fileName, totalBytes, upload);
                }
            }

            @Override
            public void onTransferProgress(
                    int transferId,
                    String fileName,
                    boolean upload,
                    long transferredBytes,
                    long totalBytes,
                    double speedMBps) {
                if (transferListener != null) {
                    transferListener.onTransferProgress(
                            transferId, fileName, upload, transferredBytes, totalBytes, speedMBps);
                }
            }

            @Override
            public void onTransferCompleted(
                    int transferId,
                    String fileName,
                    boolean upload,
                    boolean verifiedOk,
                    Path savedPath,
                    String message) {
                logListener.onLog("File transfer [" + fileName + "]: " + message
                        + (savedPath != null ? " -> " + savedPath : ""));
                AuditLogger.shared().log(
                        auditSessionId,
                        "HOST",
                        auditPeerInfo,
                        auditMode,
                        robotExecutor.getPermissionLevel().name(),
                        upload ? "FILE_SENT" : "FILE_RECEIVED",
                        fileName + " (" + message + ")");
                if (transferListener != null) {
                    transferListener.onTransferCompleted(
                            transferId, fileName, upload, verifiedOk, savedPath, message);
                }
            }
        });

        clipboardSyncManager = new ClipboardSyncManager(tcpSender::send);
        clipboardSyncManager.start();
    }

    /**
     * Stops clipboard sync and cancels any pending file transfers.
     */
    public synchronized void stopSessionServices() {
        if (clipboardSyncManager != null) {
            clipboardSyncManager.stop();
            clipboardSyncManager = null;
        }
        if (fileTransferManager != null) {
            fileTransferManager.close();
            fileTransferManager = null;
        }
    }

    public CompletableFuture<TransferOutcome> sendFile(Path file) {
        FileTransferManager manager = this.fileTransferManager;
        if (manager == null) {
            return CompletableFuture.failedFuture(new IOException("No active session"));
        }
        return manager.sendFile(file);
    }

    /**
     * Dispatches a single {@link TcpPacket}. Returns {@code false} if {@code EXIT} was received.
     */
    public boolean dispatch(TcpPacket packet, IntFunction<InetSocketAddress> udpTargetResolver) throws IOException {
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
                case CLIPBOARD_SYNC -> {
                    ClipboardSyncManager clipboard = this.clipboardSyncManager;
                    if (clipboard != null) {
                        clipboard.onRemoteClipboardPacket(packet.getPayload());
                    }
                }
                case FILE_OFFER, FILE_CHUNK, FILE_ACK -> {
                    FileTransferManager manager = this.fileTransferManager;
                    if (manager != null) {
                        manager.handlePacket(packet);
                    }
                }
                case PING -> {
                    long timestampNanos = ControlPayloadCodec.decodeTimestamp(packet.getPayload());
                    tcpSender.send(new TcpPacket(
                            PacketType.PONG,
                            ControlPayloadCodec.encodeTimestamp(timestampNanos)));
                }
                case STREAM_CONTROL -> handleStreamControl(packet.getPayload(), udpTargetResolver);
                case PERMISSION_UPDATE -> {
                    PermissionLevel newPerm = LabPayloadCodec.decodePermissionUpdate(packet.getPayload());
                    robotExecutor.setPermissionLevel(newPerm);
                    logListener.onLog("Hot permission changed to " + newPerm);
                    AuditLogger.shared().log(
                            auditSessionId,
                            "HOST",
                            auditPeerInfo,
                            auditMode,
                            newPerm.name(),
                            "PERMISSION_CHANGED",
                            "Updated to " + newPerm);
                    Consumer<PermissionLevel> permListener = this.permissionChangeListener;
                    if (permListener != null) {
                        permListener.accept(newPerm);
                    }
                }
                case EXIT -> {
                    return false;
                }
                default -> logListener.onLog("Ignored packet type: " + packet.getType());
            }
        } catch (IllegalArgumentException ex) {
            logListener.onLog("Ignored malformed " + packet.getType() + " payload: " + ex.getMessage());
        }
        return true;
    }

    /**
     * Opens the sender UDP socket in advance for Relay registration and NAT hole punching.
     */
    public synchronized UdpStreamSender prepareRelaySocket(
            InetSocketAddress initialTarget,
            BiConsumer<UdpPunchPacket, InetSocketAddress> punchListener) throws IOException {
        UdpStreamSender sender = ensureSender();
        sender.openSocket();
        sender.setTargetAddress(initialTarget);
        sender.setPunchPacketListener(punchListener);
        return sender;
    }

    public synchronized void updateUdpTarget(InetSocketAddress target) {
        if (udpStreamSender != null && target != null) {
            udpStreamSender.setTargetAddress(target);
        }
    }

    public synchronized void sendPunchDatagram(byte[] data, InetSocketAddress target) throws IOException {
        if (udpStreamSender != null) {
            udpStreamSender.sendDatagram(data, target);
        }
    }

    public synchronized void stopStream() {
        if (udpStreamSender != null) {
            udpStreamSender.stop();
        }
    }

    private void handleStreamControl(byte[] payload, IntFunction<InetSocketAddress> udpTargetResolver)
            throws IOException {
        StreamControlMessage message = StreamControlCodec.decode(payload);
        if (message instanceof StartStream start) {
            InetSocketAddress target = udpTargetResolver.apply(start.clientUdpPort());
            if (target == null) {
                return;
            }
            ensureSender().startStreaming(start.sessionId(), target);
            logListener.onLog("UDP screen stream started -> " + target
                    + " (session=" + start.sessionId() + ")");
        } else if (message instanceof StopStream) {
            stopStream();
            logListener.onLog("UDP screen stream stopped by client");
        } else if (message instanceof KeyframeRequest) {
            if (udpStreamSender != null) {
                udpStreamSender.requestKeyframe();
            }
            logListener.onLog("Keyframe requested by client");
        } else if (message instanceof StatsReport stats) {
            QualityLevel prev = adaptiveController.getCurrentLevel();
            QualityLevel next = adaptiveController.updateStats(stats.rttMs(), stats.packetLossPct());
            if (prev != next) {
                logListener.onLog(String.format(
                        Locale.ROOT,
                        "Adaptive quality %s -> %s (RTT=%.1fms, Loss=%.1f%%)",
                        prev,
                        next,
                        stats.rttMs(),
                        stats.packetLossPct()));
            }
        }
    }

    private synchronized UdpStreamSender ensureSender() throws IOException {
        if (udpStreamSender == null) {
            try {
                udpStreamSender = new UdpStreamSender(
                        new ScreenCapturer(),
                        tileDifferencer,
                        adaptiveController,
                        tcpSender,
                        logListener);
            } catch (AWTException ex) {
                throw new IOException("Unable to initialize ScreenCapturer: " + ex.getMessage(), ex);
            }
        }
        return udpStreamSender;
    }
}
