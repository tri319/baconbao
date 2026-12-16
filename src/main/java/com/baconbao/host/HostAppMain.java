package com.baconbao.host;

import com.baconbao.client.ui.FileTransferDialog;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.security.PinGenerator;
import com.baconbao.common.util.AppConfig;
import com.baconbao.common.util.AuditLogger;
import com.baconbao.common.util.QrCodeGenerator;
import com.baconbao.host.control.RobotInputExecutor;
import com.baconbao.host.network.HostRelayClient;
import com.baconbao.host.network.HostRelayClient.RelayListener;
import com.baconbao.host.network.LanDirectServer;
import com.baconbao.host.network.LanDirectServer.ServerListener;
import com.baconbao.host.network.LanDirectServer.ServerState;
import com.baconbao.host.network.LanDiscoveryResponder;
import com.baconbao.host.security.PermissionDialog;
import com.baconbao.host.security.PermissionDialog.Decision;
import com.baconbao.host.ui.AuditLogDialog;
import com.formdev.flatlaf.FlatDarkLaf;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * Swing (FlatLaf Dark) UI launcher for the BaconBao Host.
 * Supports both Public Relay (9-digit Host ID + 6-digit PIN + P2P/Relay fallback)
 * and LAN Direct Server (+ LAN Broadcast Discovery on port 9002).
 */
public class HostAppMain extends JFrame {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final Color BADGE_STOPPED_BG = new Color(92, 43, 46);
    private static final Color BADGE_LISTENING_BG = new Color(41, 82, 128);
    private static final Color BADGE_CONNECTED_BG = new Color(46, 115, 62);

    private final AppConfig config = AppConfig.load();
    private final String hostId = PinGenerator.generateHostId();
    private String currentPin = PinGenerator.generatePin();

    private final JLabel hostIdLabel = new JLabel(formatHostId(hostId));
    private final JLabel pinLabel = new JLabel(currentPin);
    private final JButton copyIdButton = new JButton("Copy ID");
    private final JButton changePinButton = new JButton("Đổi PIN");

    private final JTextField relayHostField = new JTextField(config.getRelayHost(), 11);
    private final JTextField relayTcpPortField = new JTextField(String.valueOf(config.getRelayTcpPort()), 5);
    private final JTextField relayUdpPortField = new JTextField(String.valueOf(config.getRelayUdpPort()), 5);
    private final JTextField labGroupField = new JTextField("LAB-01", 8);
    private final JButton toggleRelayButton = new JButton("Online qua Relay");
    private final JLabel relayBadge = new JLabel("Relay: Offline");

    private final JTextField lanIpField = new JTextField(16);
    private final JTextField portField = new JTextField(String.valueOf(LanDirectServer.DEFAULT_PORT), 5);
    private final JComboBox<PermissionLevel> permissionCombo = new JComboBox<>(PermissionLevel.values());
    private final JCheckBox autoAcceptCheckBox = new JCheckBox("Auto-Accept (Unattended)");
    private final JCheckBox fullFrameCheckBox = new JCheckBox("Tắt Dirty-Tile (Full-Frame)");
    private final JButton auditLogButton = new JButton("Audit Log");
    private final JButton sendFileButton = new JButton("Gửi File");
    private final JButton toggleServerButton = new JButton("Start LAN Server");
    private final JLabel statusBadge = new JLabel("LAN: Stopped");
    private final JLabel qrImageLabel = new JLabel("Offline", SwingConstants.CENTER);
    private final JTextField webUrlField = new JTextField(24);
    private final JButton copyWebLinkButton = new JButton("Copy Link");
    private final JTextArea logArea = new JTextArea();

    private volatile boolean updatingPermissionUi;
    private AuditLogDialog auditLogDialog;
    private FileTransferDialog fileTransferDialog;
    private RobotInputExecutor robotExecutor;
    private LanDirectServer server;
    private HostRelayClient relayClient;
    private LanDiscoveryResponder discoveryResponder;

    public HostAppMain() {
        super("BaconBao Host — Remote Control Server");
        initComponents();
        initBackend();
        registerWindowShutdownHook();
    }

    private void initComponents() {
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(940, 620));
        setSize(1020, 680);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(10, 10));

        JPanel topContainer = new JPanel(new GridBagLayout());
        topContainer.setBorder(BorderFactory.createEmptyBorder(10, 12, 4, 12));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.weightx = 1.0;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(0, 0, 8, 0);

        // 1. Identity Card (9-digit Host ID + 6-digit PIN)
        JPanel identityPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 6));
        identityPanel.setBorder(BorderFactory.createTitledBorder("Your Host Identity (Public ID & PIN)"));

        identityPanel.add(new JLabel("Host ID:"));
        hostIdLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, 22));
        hostIdLabel.setForeground(new Color(100, 181, 246));
        identityPanel.add(hostIdLabel);

        copyIdButton.addActionListener(e -> copyHostIdToClipboard());
        identityPanel.add(copyIdButton);

        identityPanel.add(new JLabel("   PIN:"));
        pinLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, 20));
        pinLabel.setForeground(new Color(129, 199, 132));
        identityPanel.add(pinLabel);

        changePinButton.addActionListener(e -> regeneratePin());
        identityPanel.add(changePinButton);

        identityPanel.add(new JLabel("   Permission:"));
        permissionCombo.setSelectedItem(PermissionLevel.FULL_CONTROL);
        permissionCombo.addActionListener(e -> onPermissionChanged());
        identityPanel.add(permissionCombo);

        identityPanel.add(autoAcceptCheckBox);

        gbc.gridy = 0;
        topContainer.add(identityPanel, gbc);

        // 2. Public Relay Controls
        JPanel relayPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 6));
        relayPanel.setBorder(BorderFactory.createTitledBorder("Public Internet Relay (NAT Traversal + P2P)"));
        relayPanel.add(new JLabel("Relay IP:"));
        relayPanel.add(relayHostField);
        relayPanel.add(new JLabel("TCP:"));
        relayPanel.add(relayTcpPortField);
        relayPanel.add(new JLabel("UDP:"));
        relayPanel.add(relayUdpPortField);
        relayPanel.add(new JLabel("Lab Group:"));
        relayPanel.add(labGroupField);

        toggleRelayButton.addActionListener(e -> onToggleRelay());
        relayPanel.add(toggleRelayButton);

        styleBadge(relayBadge, BADGE_STOPPED_BG);
        relayPanel.add(relayBadge);

        sendFileButton.setEnabled(false);
        sendFileButton.addActionListener(e -> onSendFileClicked());
        relayPanel.add(sendFileButton);

        gbc.gridy = 1;
        topContainer.add(relayPanel, gbc);

        // 3. LAN Direct Controls
        JPanel lanPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 6));
        lanPanel.setBorder(BorderFactory.createTitledBorder("LAN Direct Server & Tools"));
        lanPanel.add(new JLabel("LAN IPs:"));
        lanIpField.setEditable(false);
        lanIpField.setText(String.join(", ", discoverLanIpv4Addresses()));
        lanPanel.add(lanIpField);

        lanPanel.add(new JLabel("Port:"));
        lanPanel.add(portField);

        toggleServerButton.addActionListener(e -> onToggleServer());
        lanPanel.add(toggleServerButton);

        styleBadge(statusBadge, BADGE_STOPPED_BG);
        lanPanel.add(statusBadge);

        fullFrameCheckBox.addActionListener(e -> onFullFrameModeToggled());
        lanPanel.add(fullFrameCheckBox);

        auditLogButton.addActionListener(e -> openAuditLogDialog());
        lanPanel.add(auditLogButton);

        JButton clearLogButton = new JButton("Clear Log");
        clearLogButton.addActionListener(e -> logArea.setText(""));
        lanPanel.add(clearLogButton);

        gbc.gridy = 2;
        gbc.insets = new Insets(0, 0, 0, 0);
        topContainer.add(lanPanel, gbc);

        add(topContainer, BorderLayout.NORTH);

        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        JScrollPane scrollPane = new JScrollPane(logArea);
        scrollPane.setBorder(BorderFactory.createTitledBorder("Host Event Log"));

        JPanel qrPanel = new JPanel(new BorderLayout(6, 6));
        qrPanel.setBorder(BorderFactory.createTitledBorder("Web / Mobile QR"));
        qrPanel.setPreferredSize(new Dimension(210, 240));
        qrImageLabel.setPreferredSize(new Dimension(160, 160));
        qrPanel.add(qrImageLabel, BorderLayout.CENTER);

        JPanel qrFooter = new JPanel(new BorderLayout(4, 4));
        webUrlField.setEditable(false);
        webUrlField.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        copyWebLinkButton.setEnabled(false);
        copyWebLinkButton.addActionListener(e -> copyWebLinkToClipboard());
        qrFooter.add(webUrlField, BorderLayout.CENTER);
        qrFooter.add(copyWebLinkButton, BorderLayout.SOUTH);
        qrPanel.add(qrFooter, BorderLayout.SOUTH);

        JPanel centerPanel = new JPanel(new BorderLayout(10, 0));
        centerPanel.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        centerPanel.add(scrollPane, BorderLayout.CENTER);
        centerPanel.add(qrPanel, BorderLayout.EAST);
        add(centerPanel, BorderLayout.CENTER);

        refreshQrCodePreview(false);
    }

    private static void styleBadge(JLabel badge, Color bg) {
        badge.setOpaque(true);
        badge.setBackground(bg);
        badge.setForeground(Color.WHITE);
        badge.setFont(badge.getFont().deriveFont(Font.BOLD));
        badge.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
    }

    private void initBackend() {
        try {
            robotExecutor = new RobotInputExecutor();
        } catch (AWTException ex) {
            appendLog("ERROR: Failed to initialize java.awt.Robot: " + ex.getMessage());
            toggleServerButton.setEnabled(false);
            toggleRelayButton.setEnabled(false);
            JOptionPane.showMessageDialog(
                    this,
                    "Unable to initialize Robot on this display environment:\n" + ex.getMessage(),
                    "Host Initialization Error",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        fileTransferDialog = new FileTransferDialog(this);

        server = new LanDirectServer(robotExecutor, new ServerListener() {
            @Override
            public void onStateChanged(ServerState state, String detail) {
                SwingUtilities.invokeLater(() -> {
                    updateStatusBadge(state, detail);
                    refreshSendFileAvailability();
                });
            }

            @Override
            public void onLog(String message) {
                SwingUtilities.invokeLater(() -> appendLog("[LAN] " + message));
            }
        });
        server.setTransferListener(fileTransferDialog);

        String hostName = resolveHostName();
        relayClient = new HostRelayClient(hostId, hostName, currentPin, robotExecutor, new RelayListener() {
            @Override
            public void onRegistered(boolean success, String publicIp, String message) {
                SwingUtilities.invokeLater(() -> {
                    if (success) {
                        relayBadge.setText("Online (Relay)");
                        relayBadge.setBackground(BADGE_LISTENING_BG);
                        refreshQrCodePreview(true);
                        appendLog("[Relay] Registered ID=" + formatHostId(hostId)
                                + " | Public IP=" + publicIp);
                    } else {
                        relayBadge.setText("Relay: Rejected");
                        relayBadge.setBackground(BADGE_STOPPED_BG);
                        refreshQrCodePreview(false);
                        appendLog("[Relay] Registration rejected: " + message);
                    }
                });
            }

            @Override
            public void onSessionStarted(int sessionId) {
                SwingUtilities.invokeLater(() -> {
                    relayBadge.setText("Relay Session #" + sessionId);
                    relayBadge.setBackground(BADGE_CONNECTED_BG);
                    permissionCombo.setSelectedItem(robotExecutor.getPermissionLevel());
                    refreshSendFileAvailability();
                });
            }

            @Override
            public void onTransportModeChanged(String mode) {
                SwingUtilities.invokeLater(() -> {
                    relayBadge.setText("Online (" + mode + ")");
                    relayBadge.setBackground(BADGE_CONNECTED_BG);
                });
            }

            @Override
            public void onSessionEnded(String reason) {
                SwingUtilities.invokeLater(() -> {
                    if (relayClient.isConnected()) {
                        relayBadge.setText("Online (Relay)");
                        relayBadge.setBackground(BADGE_LISTENING_BG);
                    }
                    refreshSendFileAvailability();
                    appendLog("[Relay] Session ended: " + reason);
                });
            }

            @Override
            public void onDisconnected(String reason) {
                SwingUtilities.invokeLater(() -> {
                    updateRelayOfflineUi();
                    refreshSendFileAvailability();
                    appendLog("[Relay] " + reason);
                });
            }

            @Override
            public void onLog(String message) {
                SwingUtilities.invokeLater(() -> appendLog("[Relay] " + message));
            }
        });

        relayClient.setTransferListener(fileTransferDialog);
        relayClient.setPermissionChangeListener(newPerm -> SwingUtilities.invokeLater(() -> {
            updatingPermissionUi = true;
            try {
                permissionCombo.setSelectedItem(newPerm);
            } finally {
                updatingPermissionUi = false;
            }
        }));
        relayClient.setApprovalHandler(req -> {
            if (autoAcceptCheckBox.isSelected()) {
                PermissionLevel level = (PermissionLevel) permissionCombo.getSelectedItem();
                PermissionLevel resolved = (level == null) ? PermissionLevel.FULL_CONTROL : level;
                return new Decision(true, resolved, "Accepted (Unattended)");
            }
            return PermissionDialog.prompt(this, req.clientName());
        });

        startLanDiscoveryResponder(hostName);
        appendLog("Host ready. ID=" + formatHostId(hostId) + " | PIN=" + currentPin
                + " | LAN IPs=" + lanIpField.getText());
    }

    private void startLanDiscoveryResponder(String hostName) {
        int port = parsePortOrDefault(portField.getText(), LanDirectServer.DEFAULT_PORT);
        discoveryResponder = new LanDiscoveryResponder(
                hostId, hostName, port, config.getLanDiscoveryPort());
        try {
            discoveryResponder.start();
            appendLog("LAN Discovery responder active on UDP port " + config.getLanDiscoveryPort());
        } catch (IOException ex) {
            appendLog("WARNING: LAN Discovery responder could not bind port "
                    + config.getLanDiscoveryPort() + ": " + ex.getMessage());
        }
    }

    private void refreshSendFileAvailability() {
        boolean activeRelay = relayClient != null && relayClient.isInActiveSession();
        boolean activeLan = server != null && server.hasActiveClient();
        sendFileButton.setEnabled(activeRelay || activeLan);
    }

    private void onSendFileClicked() {
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path file = chooser.getSelectedFile().toPath();
        if (relayClient != null && relayClient.isInActiveSession()) {
            relayClient.sendFile(file);
        } else if (server != null && server.hasActiveClient()) {
            server.sendFile(file);
        }
    }

    private void copyHostIdToClipboard() {
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(hostId), null);
        appendLog("Copied Host ID (" + hostId + ") to clipboard.");
    }

    private void copyWebLinkToClipboard() {
        String url = webUrlField.getText();
        if (url != null && !url.isBlank()) {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(url), null);
            appendLog("Copied Web Client URL: " + url);
        }
    }

    private void refreshQrCodePreview(boolean online) {
        String relayHost = relayHostField.getText().trim();
        if (relayHost.isEmpty()) {
            relayHost = config.getRelayHost();
        }
        String url = "http://" + relayHost + ":" + config.getRelayHttpPort() + "/?hostId=" + hostId;
        webUrlField.setText(url);
        copyWebLinkButton.setEnabled(online);
        if (online) {
            qrImageLabel.setText("");
            qrImageLabel.setIcon(new ImageIcon(QrCodeGenerator.generate(url, 160)));
        } else {
            qrImageLabel.setIcon(null);
            qrImageLabel.setText("<html><center>Click<br><b>Online qua Relay</b><br>to activate QR</center></html>");
        }
    }

    private void regeneratePin() {
        currentPin = PinGenerator.generatePin();
        pinLabel.setText(currentPin);
        if (relayClient != null) {
            relayClient.setPin(currentPin);
        }
        appendLog("Generated new session PIN: " + currentPin);
    }

    private void onPermissionChanged() {
        if (robotExecutor == null || updatingPermissionUi) {
            return;
        }
        PermissionLevel selected = (PermissionLevel) permissionCombo.getSelectedItem();
        if (selected != null) {
            robotExecutor.setPermissionLevel(selected);
            if (relayClient != null && relayClient.isInActiveSession()) {
                relayClient.sendPermissionUpdate(selected);
            }
            appendLog("Permission level set to " + selected);
        }
    }

    private void onFullFrameModeToggled() {
        boolean fullFrame = fullFrameCheckBox.isSelected();
        if (relayClient != null) {
            relayClient.setFullFrameMode(fullFrame);
        }
        if (server != null) {
            server.setFullFrameMode(fullFrame);
        }
        appendLog("Streaming mode set to " + (fullFrame ? "FULL-FRAME (Benchmark)" : "DIRTY-TILE (Optimized)"));
    }

    private void openAuditLogDialog() {
        if (auditLogDialog == null) {
            auditLogDialog = new AuditLogDialog(this, AuditLogger.shared());
        }
        auditLogDialog.reloadEntries();
        auditLogDialog.setVisible(true);
    }

    private void onToggleRelay() {
        if (relayClient == null) {
            return;
        }
        if (relayClient.isConnected()) {
            toggleRelayButton.setEnabled(false);
            relayClient.disconnect();
            return;
        }

        String relayIp = relayHostField.getText().trim();
        int tcpPort = parseValidatedPort(relayTcpPortField.getText(), "Relay TCP Port");
        int udpPort = parseValidatedPort(relayUdpPortField.getText(), "Relay UDP Port");
        if (relayIp.isEmpty() || tcpPort < 0 || udpPort < 0) {
            return;
        }

        relayClient.setLabGroup(labGroupField.getText());
        toggleRelayButton.setEnabled(false);
        relayHostField.setEnabled(false);
        relayTcpPortField.setEnabled(false);
        relayUdpPortField.setEnabled(false);
        labGroupField.setEnabled(false);
        relayBadge.setText("Connecting...");
        relayBadge.setBackground(BADGE_LISTENING_BG);

        Thread t = new Thread(() -> {
            try {
                relayClient.connect(relayIp, tcpPort, udpPort);
                SwingUtilities.invokeLater(() -> {
                    toggleRelayButton.setText("Offline Relay");
                    toggleRelayButton.setEnabled(true);
                });
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    updateRelayOfflineUi();
                    appendLog("[Relay] Connection failed: " + ex.getMessage());
                    JOptionPane.showMessageDialog(
                            this,
                            "Unable to reach Relay " + relayIp + ":" + tcpPort + "\n" + ex.getMessage(),
                            "Relay Connection Error",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "BaconBao-Host-RelayConnect");
        t.setDaemon(true);
        t.start();
    }

    private void updateRelayOfflineUi() {
        relayBadge.setText("Relay: Offline");
        relayBadge.setBackground(BADGE_STOPPED_BG);
        refreshQrCodePreview(false);
        toggleRelayButton.setText("Online qua Relay");
        toggleRelayButton.setEnabled(true);
        relayHostField.setEnabled(true);
        relayTcpPortField.setEnabled(true);
        relayUdpPortField.setEnabled(true);
        labGroupField.setEnabled(true);
    }

    private void onToggleServer() {
        if (server == null) {
            return;
        }
        if (server.isRunning()) {
            server.stop();
            return;
        }

        int port = parseValidatedPort(portField.getText(), "LAN Direct Port");
        if (port < 0) {
            return;
        }
        if (discoveryResponder != null) {
            discoveryResponder.setDirectPort(port);
        }

        try {
            server.start(port);
        } catch (IOException ex) {
            appendLog("ERROR: Failed to start LAN server on port " + port + ": " + ex.getMessage());
            JOptionPane.showMessageDialog(
                    this,
                    "Failed to start LAN server on port " + port + ":\n" + ex.getMessage(),
                    "Server Start Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private int parseValidatedPort(String raw, String label) {
        try {
            int port = Integer.parseInt(raw.trim());
            if (port < 1 || port > 65_535) {
                throw new NumberFormatException();
            }
            return port;
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(
                    this,
                    "Please enter a valid " + label + " (1 - 65535).",
                    "Invalid Port",
                    JOptionPane.WARNING_MESSAGE);
            return -1;
        }
    }

    private static int parsePortOrDefault(String raw, int fallback) {
        try {
            int p = Integer.parseInt(raw.trim());
            return (p >= 1 && p <= 65_535) ? p : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private void updateStatusBadge(ServerState state, String detail) {
        switch (state) {
            case STOPPED -> {
                statusBadge.setText("LAN: Stopped");
                statusBadge.setBackground(BADGE_STOPPED_BG);
                toggleServerButton.setText("Start LAN Server");
                portField.setEnabled(true);
            }
            case LISTENING -> {
                statusBadge.setText("LAN: Listening (" + detail + ")");
                statusBadge.setBackground(BADGE_LISTENING_BG);
                toggleServerButton.setText("Stop LAN Server");
                portField.setEnabled(false);
            }
            case CONNECTED -> {
                statusBadge.setText("LAN: Connected (" + detail + ")");
                statusBadge.setBackground(BADGE_CONNECTED_BG);
                toggleServerButton.setText("Stop LAN Server");
                portField.setEnabled(false);
            }
        }
    }

    private void appendLog(String message) {
        String timestamp = LocalTime.now().format(TIME_FORMATTER);
        logArea.append("[" + timestamp + "] " + message + "\n");
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    private void registerWindowShutdownHook() {
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (discoveryResponder != null) {
                    discoveryResponder.close();
                }
                if (relayClient != null) {
                    relayClient.disconnect();
                }
                if (server != null) {
                    server.stop();
                }
                if (robotExecutor != null) {
                    robotExecutor.shutdown();
                }
            }
        });
    }

    private static String formatHostId(String id) {
        if (id != null && id.length() == 9) {
            return id.substring(0, 3) + " " + id.substring(3, 6) + " " + id.substring(6, 9);
        }
        return id == null ? "" : id;
    }

    private static String resolveHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException ex) {
            return "BaconBao-Host";
        }
    }

    private static List<String> discoverLanIpv4Addresses() {
        List<String> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> inetAddresses = nif.getInetAddresses();
                while (inetAddresses.hasMoreElements()) {
                    InetAddress addr = inetAddresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        addresses.add(addr.getHostAddress());
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        if (addresses.isEmpty()) {
            addresses.add("127.0.0.1");
        }
        return addresses;
    }

    public static void main(String[] args) {
        FlatDarkLaf.setup();
        SwingUtilities.invokeLater(() -> new HostAppMain().setVisible(true));
    }
}
