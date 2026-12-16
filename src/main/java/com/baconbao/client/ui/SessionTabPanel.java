package com.baconbao.client.ui;

import com.baconbao.client.network.ClientRelaySession;
import com.baconbao.client.network.TcpControlClient;
import com.baconbao.client.network.TcpControlClient.ClientListener;
import com.baconbao.client.stream.TileAssembler;
import com.baconbao.client.stream.UdpStreamReceiver;
import com.baconbao.client.util.BenchmarkRecorder;
import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.util.ClipboardSyncManager;
import com.baconbao.common.util.FileTransferManager;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.io.IOException;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Self-contained remote session Tab hosting an independent {@link TcpControlClient},
 * {@link UdpStreamReceiver}, {@link ClientRelaySession}, {@link RemoteCanvasPanel},
 * hot permission toggle, file transfer, clipboard sync, and CSV {@link BenchmarkRecorder}.
 */
public class SessionTabPanel extends JPanel {

    private final Frame ownerFrame;
    private final String sessionLabel;
    private final Consumer<SessionTabPanel> onCloseRequested;
    private final Consumer<String> titleUpdater;

    private final JButton permToggleButton = new JButton("Chuyển quyền (View-Only)");
    private final JButton sendFileButton = new JButton("Gửi File");
    private final JButton keyframeButton = new JButton("Keyframe");
    private final JButton pauseButton = new JButton("Pause Input (F12)");
    private final JButton benchmarkButton = new JButton("Start Benchmark CSV");
    private final JButton closeTabButton = new JButton("Đóng Tab");

    private final RemoteCanvasPanel canvasPanel = new RemoteCanvasPanel();
    private final JLabel statusLabel = new JLabel("Connecting...");
    private final JLabel permissionBadge = new JLabel("FULL CONTROL");
    private final JLabel modeLabel = new JLabel("Mode: --");
    private final JLabel rttLabel = new JLabel("RTT: -- ms");
    private final JLabel packetsLabel = new JLabel("Sent: 0");
    private final JLabel inputLabel = new JLabel("Input: Active");

    private final BenchmarkRecorder benchmarkRecorder = new BenchmarkRecorder();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private TcpControlClient controlClient;
    private TileAssembler tileAssembler;
    private UdpStreamReceiver udpReceiver;
    private FileTransferDialog fileTransferDialog;
    private volatile FileTransferManager fileTransferManager;
    private volatile ClipboardSyncManager clipboardSyncManager;
    private volatile ClientRelaySession activeRelaySession;
    private volatile PermissionLevel currentPermission = PermissionLevel.FULL_CONTROL;
    private volatile NetworkStats latestStats = new NetworkStats(0.0, 0L, 0.0, 0.0, NetworkStats.MODE_LAN);

    private Timer hudRefreshTimer;
    private Timer benchmarkTimer;

    public SessionTabPanel(
            Frame ownerFrame,
            String sessionLabel,
            Consumer<String> titleUpdater,
            Consumer<SessionTabPanel> onCloseRequested) {
        this.ownerFrame = ownerFrame;
        this.sessionLabel = sessionLabel;
        this.titleUpdater = titleUpdater;
        this.onCloseRequested = onCloseRequested;

        setLayout(new BorderLayout());
        buildToolbar();
        canvasPanel.setPauseStateListener(this::updatePauseUi);
        add(canvasPanel, BorderLayout.CENTER);
        buildStatusBar();
        initClient();
    }

    private void buildToolbar() {
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(55, 60, 70)));

        permToggleButton.setFocusable(false);
        permToggleButton.setEnabled(false);
        permToggleButton.addActionListener(e -> toggleHotPermission());
        toolbar.add(permToggleButton);

        sendFileButton.setFocusable(false);
        sendFileButton.setEnabled(false);
        sendFileButton.addActionListener(e -> onSendFileClicked());
        toolbar.add(sendFileButton);

        keyframeButton.setFocusable(false);
        keyframeButton.setEnabled(false);
        keyframeButton.addActionListener(e -> {
            if (controlClient != null && controlClient.isConnected()) {
                controlClient.sendKeyframeRequest();
                canvasPanel.requestFocusInWindow();
            }
        });
        toolbar.add(keyframeButton);

        pauseButton.setFocusable(false);
        pauseButton.addActionListener(e -> {
            canvasPanel.toggleInputPaused();
            canvasPanel.requestFocusInWindow();
        });
        toolbar.add(pauseButton);

        benchmarkButton.setFocusable(false);
        benchmarkButton.setEnabled(false);
        benchmarkButton.addActionListener(e -> toggleBenchmarkRecording());
        toolbar.add(benchmarkButton);

        closeTabButton.setFocusable(false);
        closeTabButton.setBackground(new Color(140, 40, 40));
        closeTabButton.setForeground(Color.WHITE);
        closeTabButton.addActionListener(e -> closeAndNotify());
        toolbar.add(closeTabButton);

        add(toolbar, BorderLayout.NORTH);
    }

    private void buildStatusBar() {
        permissionBadge.setOpaque(true);
        permissionBadge.setFont(permissionBadge.getFont().deriveFont(Font.BOLD, 11f));
        permissionBadge.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        applyPermission(PermissionLevel.FULL_CONTROL);

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 6));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(55, 60, 70)));
        statusBar.add(statusLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(permissionBadge);
        statusBar.add(new JLabel("|"));
        statusBar.add(modeLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(rttLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(packetsLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(inputLabel);
        add(statusBar, BorderLayout.SOUTH);
    }

    private void initClient() {
        fileTransferDialog = new FileTransferDialog(ownerFrame);
        controlClient = new TcpControlClient(new ClientListener() {
            @Override
            public void onConnected(String host, int port) {
                SwingUtilities.invokeLater(() -> {
                    PermissionLevel initialPerm = (activeRelaySession != null)
                            ? activeRelaySession.getGrantedPermission()
                            : PermissionLevel.FULL_CONTROL;
                    applyPermission(initialPerm);

                    statusLabel.setText("Connected: " + host + ":" + port);
                    rttLabel.setText("RTT: measuring...");
                    packetsLabel.setText("Sent: 0");
                    permToggleButton.setEnabled(true);
                    sendFileButton.setEnabled(true);
                    keyframeButton.setEnabled(true);
                    benchmarkButton.setEnabled(true);

                    startSessionUtilities();
                    canvasPanel.setControlClient(controlClient);
                    canvasPanel.setConnected(true);
                    startUdpStreamingIfNeeded();
                    canvasPanel.requestFocusInWindow();
                });
            }

            @Override
            public void onRttUpdated(double rttMs) {
                SwingUtilities.invokeLater(() ->
                        rttLabel.setText(String.format(Locale.ROOT, "RTT: %.2f ms", rttMs)));
            }

            @Override
            public void onPacketsSentUpdated(long packetsSent) {
                SwingUtilities.invokeLater(() ->
                        packetsLabel.setText("Sent: " + packetsSent));
            }

            @Override
            public void onScreenInfo(int scaledWidth, int scaledHeight, int tileSize) {
                canvasPanel.initScreen(scaledWidth, scaledHeight);
            }

            @Override
            public void onP2pCandidate(int sessionId, String peerIp, int peerPort) {
                ClientRelaySession relaySession = activeRelaySession;
                if (relaySession != null) {
                    relaySession.onP2pCandidate(sessionId, peerIp, peerPort);
                }
            }

            @Override
            public void onClipboardSync(byte[] payload) {
                ClipboardSyncManager clipboard = clipboardSyncManager;
                if (clipboard != null) {
                    clipboard.onRemoteClipboardPacket(payload);
                }
            }

            @Override
            public void onFilePacket(TcpPacket packet) {
                FileTransferManager ftm = fileTransferManager;
                if (ftm != null) {
                    try {
                        ftm.handlePacket(packet);
                    } catch (IOException ex) {
                        SwingUtilities.invokeLater(() ->
                                statusLabel.setText("File transfer error: " + ex.getMessage()));
                    }
                }
            }

            @Override
            public void onPermissionUpdated(PermissionLevel permissionLevel) {
                SwingUtilities.invokeLater(() -> applyPermission(permissionLevel));
            }

            @Override
            public void onDisconnected(String reason) {
                SwingUtilities.invokeLater(() -> {
                    stopSessionResources();
                    canvasPanel.setConnected(false);
                    statusLabel.setText("Disconnected (" + reason + ")");
                    modeLabel.setText("Mode: --");
                    rttLabel.setText("RTT: -- ms");
                    permToggleButton.setEnabled(false);
                    sendFileButton.setEnabled(false);
                    keyframeButton.setEnabled(false);
                    benchmarkButton.setEnabled(false);
                });
            }
        });
    }

    public void connectRelay(
            String relayIp,
            int relayTcp,
            int relayUdp,
            String hostId,
            String pin,
            String clientName,
            PermissionLevel requestedPermission) {
        statusLabel.setText("Connecting via Relay " + relayIp + ":" + relayTcp + "...");
        Thread t = new Thread(() -> {
            try {
                prepareTileAndUdpReceiver();
                ClientRelaySession relaySession = new ClientRelaySession();
                relaySession.setModeListener(mode -> SwingUtilities.invokeLater(() -> {
                    modeLabel.setText("Mode: " + mode);
                    if (titleUpdater != null) {
                        titleUpdater.accept(sessionLabel + " (" + mode + ")");
                    }
                }));
                this.activeRelaySession = relaySession;

                relaySession.connectAndHandshake(
                        relayIp,
                        relayTcp,
                        relayUdp,
                        hostId,
                        pin,
                        clientName,
                        requestedPermission,
                        controlClient,
                        udpReceiver);
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    stopSessionResources();
                    statusLabel.setText("Connection failed: " + ex.getMessage());
                    JOptionPane.showMessageDialog(
                            ownerFrame,
                            "Relay connection rejected or failed:\n" + ex.getMessage(),
                            "Connection Error",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "BaconBao-Tab-RelayConnect");
        t.setDaemon(true);
        t.start();
    }

    public void connectLan(String hostIp, int port) {
        statusLabel.setText("Connecting directly to " + hostIp + ":" + port + "...");
        Thread t = new Thread(() -> {
            try {
                activeRelaySession = null;
                controlClient.connect(hostIp, port);
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("LAN connection failed: " + ex.getMessage());
                    JOptionPane.showMessageDialog(
                            ownerFrame,
                            "Unable to connect to " + hostIp + ":" + port + "\n" + ex.getMessage(),
                            "LAN Connection Error",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "BaconBao-Tab-LanConnect");
        t.setDaemon(true);
        t.start();
    }

    private void toggleHotPermission() {
        if (!controlClient.isConnected()) {
            return;
        }
        PermissionLevel next = (currentPermission == PermissionLevel.FULL_CONTROL)
                ? PermissionLevel.VIEW_ONLY
                : PermissionLevel.FULL_CONTROL;
        controlClient.sendPermissionUpdate(next);
        applyPermission(next);
        canvasPanel.requestFocusInWindow();
    }

    private void applyPermission(PermissionLevel perm) {
        this.currentPermission = (perm == null) ? PermissionLevel.FULL_CONTROL : perm;
        canvasPanel.setPermissionLevel(this.currentPermission);
        if (this.currentPermission == PermissionLevel.VIEW_ONLY) {
            permissionBadge.setText("VIEW-ONLY");
            permissionBadge.setBackground(new Color(230, 145, 0));
            permissionBadge.setForeground(Color.BLACK);
            permToggleButton.setText("Chuyển quyền (Full Control)");
        } else {
            permissionBadge.setText("FULL CONTROL");
            permissionBadge.setBackground(new Color(46, 115, 62));
            permissionBadge.setForeground(Color.WHITE);
            permToggleButton.setText("Chuyển quyền (View-Only)");
        }
    }

    private void toggleBenchmarkRecording() {
        if (benchmarkRecorder.isRecording()) {
            stopBenchmarkRecording(true);
            return;
        }
        try {
            Path path = benchmarkRecorder.start(sessionLabel);
            benchmarkButton.setText("Stop Benchmark CSV");
            benchmarkButton.setBackground(new Color(180, 90, 20));
            benchmarkButton.setForeground(Color.WHITE);
            statusLabel.setText("Benchmark recording -> " + path.getFileName());

            benchmarkTimer = new Timer(1_000, e -> {
                try {
                    benchmarkRecorder.recordSample(latestStats);
                } catch (IOException ignored) {
                }
            });
            benchmarkTimer.start();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(
                    ownerFrame,
                    "Unable to start benchmark CSV: " + ex.getMessage(),
                    "Benchmark Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopBenchmarkRecording(boolean showDialog) {
        if (benchmarkTimer != null) {
            benchmarkTimer.stop();
            benchmarkTimer = null;
        }
        Path saved = benchmarkRecorder.stop();
        benchmarkButton.setText("Start Benchmark CSV");
        benchmarkButton.setBackground(null);
        benchmarkButton.setForeground(null);
        if (showDialog && saved != null) {
            JOptionPane.showMessageDialog(
                    ownerFrame,
                    "Benchmark CSV saved to:\n" + saved.toAbsolutePath(),
                    "Benchmark Saved",
                    JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private synchronized void prepareTileAndUdpReceiver() throws SocketException {
        if (udpReceiver == null) {
            tileAssembler = new TileAssembler(canvasPanel::updateTile);
            udpReceiver = new UdpStreamReceiver(tileAssembler);
            controlClient.setPacketLossSupplier(() ->
                    tileAssembler != null ? tileAssembler.getPacketLossPct() : 0.0);
        }
    }

    private void startUdpStreamingIfNeeded() {
        try {
            if (udpReceiver == null) {
                prepareTileAndUdpReceiver();
                udpReceiver.start();
                int sessionId = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
                controlClient.sendStartStream(sessionId, udpReceiver.getLocalPort());
            }
            String mode = (activeRelaySession != null)
                    ? activeRelaySession.getConnectionMode()
                    : NetworkStats.MODE_LAN;
            modeLabel.setText("Mode: " + mode);

            if (hudRefreshTimer != null) {
                hudRefreshTimer.stop();
            }
            hudRefreshTimer = new Timer(500, e -> {
                if (tileAssembler != null && controlClient != null && controlClient.isConnected()) {
                    String activeMode = (activeRelaySession != null)
                            ? activeRelaySession.getConnectionMode()
                            : NetworkStats.MODE_LAN;
                    modeLabel.setText("Mode: " + activeMode);
                    NetworkStats stats = tileAssembler.snapshotStats(
                            controlClient.getLatestRttMs(),
                            activeMode);
                    latestStats = stats;
                    canvasPanel.setNetworkStats(stats);
                }
            });
            hudRefreshTimer.start();
        } catch (SocketException ex) {
            statusLabel.setText("UDP receiver error: " + ex.getMessage());
        }
    }

    private synchronized void startSessionUtilities() {
        stopSessionUtilities();
        fileTransferManager = new FileTransferManager(controlClient::sendPacket, fileTransferDialog);
        clipboardSyncManager = new ClipboardSyncManager(controlClient::sendPacket);
        clipboardSyncManager.start();
    }

    private synchronized void stopSessionUtilities() {
        if (clipboardSyncManager != null) {
            clipboardSyncManager.stop();
            clipboardSyncManager = null;
        }
        if (fileTransferManager != null) {
            fileTransferManager.close();
            fileTransferManager = null;
        }
    }

    private synchronized void stopSessionResources() {
        stopBenchmarkRecording(false);
        stopSessionUtilities();
        if (hudRefreshTimer != null) {
            hudRefreshTimer.stop();
            hudRefreshTimer = null;
        }
        if (activeRelaySession != null) {
            activeRelaySession.close();
            activeRelaySession = null;
        }
        if (udpReceiver != null) {
            udpReceiver.close();
            udpReceiver = null;
        }
        if (tileAssembler != null) {
            tileAssembler.reset();
            tileAssembler = null;
        }
        if (controlClient != null) {
            controlClient.setPacketLossSupplier(null);
        }
    }

    private void onSendFileClicked() {
        if (fileTransferManager == null || !controlClient.isConnected()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(ownerFrame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path file = chooser.getSelectedFile().toPath();
        fileTransferManager.sendFile(file);
        canvasPanel.requestFocusInWindow();
    }

    private void updatePauseUi(boolean paused) {
        if (paused) {
            pauseButton.setText("Resume Input (F12)");
            inputLabel.setText("Input: Paused");
        } else {
            pauseButton.setText("Pause Input (F12)");
            inputLabel.setText("Input: Active");
        }
    }

    public void closeSession() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        stopSessionResources();
        if (controlClient != null && controlClient.isConnected()) {
            controlClient.disconnect();
        }
    }

    private void closeAndNotify() {
        closeSession();
        if (onCloseRequested != null) {
            onCloseRequested.accept(this);
        }
    }
}
