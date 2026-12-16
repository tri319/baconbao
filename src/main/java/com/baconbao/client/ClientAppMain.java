package com.baconbao.client;

import com.baconbao.client.network.TcpControlClient;
import com.baconbao.client.network.TcpControlClient.ClientListener;
import com.baconbao.client.stream.TileAssembler;
import com.baconbao.client.stream.UdpStreamReceiver;
import com.baconbao.client.ui.RemoteCanvasPanel;
import com.baconbao.common.model.NetworkStats;
import com.formdev.flatlaf.FlatDarkLaf;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.SocketException;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;

/**
 * Swing (FlatLaf Dark) UI launcher for the BaconBao remote control Client.
 */
public class ClientAppMain extends JFrame {

    private final JTextField hostField = new JTextField("127.0.0.1", 14);
    private final JTextField portField = new JTextField(String.valueOf(TcpControlClient.DEFAULT_PORT), 6);
    private final JButton connectButton = new JButton("Connect");
    private final JButton pauseButton = new JButton("Pause Input (F12)");
    private final JButton keyframeButton = new JButton("Keyframe");
    private final RemoteCanvasPanel canvasPanel = new RemoteCanvasPanel();

    private final JLabel statusLabel = new JLabel("Disconnected");
    private final JLabel rttLabel = new JLabel("RTT: -- ms");
    private final JLabel packetsLabel = new JLabel("Sent: 0");
    private final JLabel inputLabel = new JLabel("Input: Active");

    private TcpControlClient controlClient;
    private TileAssembler tileAssembler;
    private UdpStreamReceiver udpReceiver;
    private Timer hudRefreshTimer;

    public ClientAppMain() {
        super("BaconBao Client — Remote Controller");
        initComponents();
        initBackend();
        registerWindowShutdownHook();
    }

    private void initComponents() {
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(840, 560));
        setSize(1024, 680);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new java.awt.Color(55, 60, 70)));
        toolbar.add(new JLabel("Host IP:"));
        toolbar.add(hostField);
        toolbar.add(new JLabel("Port:"));
        toolbar.add(portField);

        connectButton.addActionListener(e -> onConnectToggle());
        toolbar.add(connectButton);

        pauseButton.setFocusable(false);
        pauseButton.addActionListener(e -> {
            canvasPanel.toggleInputPaused();
            canvasPanel.requestFocusInWindow();
        });
        toolbar.add(pauseButton);

        keyframeButton.setFocusable(false);
        keyframeButton.setEnabled(false);
        keyframeButton.addActionListener(e -> {
            if (controlClient != null && controlClient.isConnected()) {
                controlClient.sendKeyframeRequest();
                canvasPanel.requestFocusInWindow();
            }
        });
        toolbar.add(keyframeButton);

        add(toolbar, BorderLayout.NORTH);

        canvasPanel.setPauseStateListener(this::updatePauseUi);
        add(canvasPanel, BorderLayout.CENTER);

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 6));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new java.awt.Color(55, 60, 70)));
        statusBar.add(statusLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(rttLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(packetsLabel);
        statusBar.add(new JLabel("|"));
        statusBar.add(inputLabel);
        add(statusBar, BorderLayout.SOUTH);
    }

    private void initBackend() {
        controlClient = new TcpControlClient(new ClientListener() {
            @Override
            public void onConnected(String host, int port) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("Connected: " + host + ":" + port);
                    rttLabel.setText("RTT: measuring...");
                    packetsLabel.setText("Sent: 0");
                    connectButton.setText("Disconnect");
                    connectButton.setEnabled(true);
                    keyframeButton.setEnabled(true);
                    hostField.setEnabled(false);
                    portField.setEnabled(false);

                    canvasPanel.setControlClient(controlClient);
                    canvasPanel.setConnected(true);
                    startUdpStreaming();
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
            public void onDisconnected(String reason) {
                SwingUtilities.invokeLater(() -> {
                    stopUdpStreaming();
                    canvasPanel.setConnected(false);
                    statusLabel.setText("Disconnected (" + reason + ")");
                    rttLabel.setText("RTT: -- ms");
                    connectButton.setText("Connect");
                    connectButton.setEnabled(true);
                    keyframeButton.setEnabled(false);
                    hostField.setEnabled(true);
                    portField.setEnabled(true);
                });
            }
        });
    }

    private void onConnectToggle() {
        if (controlClient.isConnected()) {
            connectButton.setEnabled(false);
            controlClient.disconnect();
            return;
        }

        String host = hostField.getText().trim();
        if (host.isEmpty()) {
            JOptionPane.showMessageDialog(
                    this,
                    "Please enter a Host IP address.",
                    "Invalid Host",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
            if (port < 1 || port > 65_535) {
                throw new NumberFormatException("Port out of range");
            }
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(
                    this,
                    "Please enter a valid TCP port (1 - 65535).",
                    "Invalid Port",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        connectButton.setEnabled(false);
        hostField.setEnabled(false);
        portField.setEnabled(false);
        statusLabel.setText("Connecting to " + host + ":" + port + "...");

        Thread connectThread = new Thread(() -> {
            try {
                controlClient.connect(host, port);
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("Connection failed");
                    connectButton.setText("Connect");
                    connectButton.setEnabled(true);
                    hostField.setEnabled(true);
                    portField.setEnabled(true);
                    JOptionPane.showMessageDialog(
                            this,
                            "Unable to connect to " + host + ":" + port + "\n" + ex.getMessage(),
                            "Connection Error",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "BaconBao-Client-Connect");
        connectThread.setDaemon(true);
        connectThread.start();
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

    private void startUdpStreaming() {
        stopUdpStreaming();
        tileAssembler = new TileAssembler(canvasPanel::updateTile);
        try {
            udpReceiver = new UdpStreamReceiver(tileAssembler);
            udpReceiver.start();
            controlClient.setPacketLossSupplier(() ->
                    tileAssembler != null ? tileAssembler.getPacketLossPct() : 0.0);

            int sessionId = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
            controlClient.sendStartStream(sessionId, udpReceiver.getLocalPort());

            hudRefreshTimer = new Timer(500, e -> {
                if (tileAssembler != null && controlClient != null && controlClient.isConnected()) {
                    NetworkStats stats = tileAssembler.snapshotStats(
                            controlClient.getLatestRttMs(),
                            NetworkStats.MODE_LAN);
                    canvasPanel.setNetworkStats(stats);
                }
            });
            hudRefreshTimer.start();
        } catch (SocketException ex) {
            statusLabel.setText("UDP receiver error: " + ex.getMessage());
        }
    }

    private void stopUdpStreaming() {
        if (hudRefreshTimer != null) {
            hudRefreshTimer.stop();
            hudRefreshTimer = null;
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

    private void registerWindowShutdownHook() {
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                stopUdpStreaming();
                if (controlClient != null && controlClient.isConnected()) {
                    controlClient.disconnect();
                }
            }
        });
    }

    public static void main(String[] args) {
        FlatDarkLaf.setup();
        SwingUtilities.invokeLater(() -> new ClientAppMain().setVisible(true));
    }
}
