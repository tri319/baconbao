package com.baconbao.client.ui;

import com.baconbao.client.network.LanDiscoveryScanner;
import com.baconbao.client.network.LanDiscoveryScanner.DiscoveredHost;
import com.baconbao.client.network.TcpControlClient;
import com.baconbao.common.model.HostSummary;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.LabPayloadCodec;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import com.baconbao.common.util.AppConfig;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Multi-host Lab Dashboard panel showing online Host thumbnail cards and quick-connect bars.
 */
public class LabGridPanel extends JPanel {

    public interface DashboardListener {
        void onConnectRelayRequested(
                String relayIp,
                int relayTcpPort,
                int relayUdpPort,
                String hostId,
                String hostName,
                String pin,
                PermissionLevel requestedPermission);

        void onConnectLanRequested(String hostIp, int port);

        default void onAdminLoginRequested(String relayIp, int relayTcpPort) {
        }

        default void onSqlHistoryRequested(String relayIp, int relayTcpPort) {
        }
    }

    private final AppConfig config;
    private final DashboardListener listener;

    private final JTextField relayIpField;
    private final JTextField relayTcpField;
    private final JTextField relayUdpField;
    private final JTextField labGroupField = new JTextField("LAB-01", 8);
    private final JTextField defaultPinField = new JTextField(7);
    private final JButton refreshButton = new JButton("Làm mới");
    private final JCheckBox autoRefreshCheck = new JCheckBox("Auto-Refresh (5s)");
    private final JButton adminLoginButton = new JButton("Đăng nhập Admin");
    private final JButton sqlHistoryButton = new JButton("Lịch sử SQL Server");
    private final JLabel adminStatusLabel = new JLabel("Admin: Chưa đăng nhập");

    private final JTextField quickHostIdField = new JTextField(10);
    private final JTextField quickPinField = new JTextField(7);
    private final JButton quickRelayBtn = new JButton("Connect (Relay)");

    private final JTextField lanIpField = new JTextField("127.0.0.1", 12);
    private final JTextField lanPortField = new JTextField(String.valueOf(TcpControlClient.DEFAULT_PORT), 5);
    private final JButton scanLanBtn = new JButton("Quét LAN");
    private final JButton connectLanBtn = new JButton("Connect (LAN)");

    private final JLabel statusLabel = new JLabel("Ready. Click 'Làm mới' to query online Lab Hosts.");
    private final JPanel cardsGrid = new JPanel(new GridLayout(0, 3, 12, 12));
    private final Timer autoRefreshTimer;

    public LabGridPanel(AppConfig config, DashboardListener listener) {
        this.config = config;
        this.listener = listener;
        this.relayIpField = new JTextField(config.getRelayHost(), 11);
        this.relayTcpField = new JTextField(String.valueOf(config.getRelayTcpPort()), 5);
        this.relayUdpField = new JTextField(String.valueOf(config.getRelayUdpPort()), 5);

        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        buildTopBars();
        buildCenterGrid();

        autoRefreshTimer = new Timer(5_000, e -> refreshHosts());
    }

    private void buildTopBars() {
        JPanel north = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.weightx = 1.0;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(0, 0, 6, 0);

        JPanel labBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        labBar.setBorder(BorderFactory.createTitledBorder("Lab Dashboard & Relay Filter"));
        labBar.add(new JLabel("Relay IP:"));
        labBar.add(relayIpField);
        labBar.add(new JLabel("TCP:"));
        labBar.add(relayTcpField);
        labBar.add(new JLabel("UDP:"));
        labBar.add(relayUdpField);
        labBar.add(new JLabel("Lab Group:"));
        labBar.add(labGroupField);
        labBar.add(new JLabel("PIN mặc định:"));
        labBar.add(defaultPinField);

        refreshButton.addActionListener(e -> refreshHosts());
        labBar.add(refreshButton);

        autoRefreshCheck.addActionListener(e -> {
            if (autoRefreshCheck.isSelected()) {
                autoRefreshTimer.start();
                refreshHosts();
            } else {
                autoRefreshTimer.stop();
            }
        });
        labBar.add(autoRefreshCheck);

        gbc.gridy = 0;
        north.add(labBar, gbc);

        JPanel quickBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        quickBar.setBorder(BorderFactory.createTitledBorder("Quick Connect (Public ID/PIN & LAN Direct)"));
        quickBar.add(new JLabel("Host ID:"));
        quickBar.add(quickHostIdField);
        quickBar.add(new JLabel("PIN:"));
        quickBar.add(quickPinField);
        quickRelayBtn.addActionListener(e -> handleQuickRelayConnect());
        quickBar.add(quickRelayBtn);

        quickBar.add(new JLabel("   |   LAN IP:"));
        quickBar.add(lanIpField);
        quickBar.add(new JLabel("Port:"));
        quickBar.add(lanPortField);
        scanLanBtn.addActionListener(e -> onScanLan());
        quickBar.add(scanLanBtn);
        connectLanBtn.addActionListener(e -> handleLanConnect());
        quickBar.add(connectLanBtn);

        gbc.gridy = 1;
        north.add(quickBar, gbc);

        JPanel adminBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        adminBar.setBorder(BorderFactory.createTitledBorder("Admin & SQL Server Audit"));
        adminLoginButton.addActionListener(e -> handleAdminLogin());
        adminBar.add(adminLoginButton);
        sqlHistoryButton.addActionListener(e -> handleSqlHistory());
        adminBar.add(sqlHistoryButton);
        adminStatusLabel.setForeground(new Color(180, 180, 180));
        adminBar.add(adminStatusLabel);

        gbc.gridy = 2;
        gbc.insets = new Insets(0, 0, 0, 0);
        north.add(adminBar, gbc);

        add(north, BorderLayout.NORTH);
    }

    private void buildCenterGrid() {
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.add(cardsGrid, BorderLayout.NORTH);

        JScrollPane scrollPane = new JScrollPane(wrapper);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        scrollPane.setBorder(BorderFactory.createTitledBorder("Online Lab Hosts"));
        add(scrollPane, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);
    }

    public void refreshHosts() {
        String relayIp = relayIpField.getText().trim();
        int tcpPort = parsePort(relayTcpField.getText(), config.getRelayTcpPort());
        String labGroup = labGroupField.getText().trim();
        if (relayIp.isEmpty() || tcpPort < 0) {
            return;
        }

        refreshButton.setEnabled(false);
        statusLabel.setText("Refreshing Lab hosts from " + relayIp + ":" + tcpPort + "...");

        Thread t = new Thread(() -> {
            try (Socket sock = new Socket()) {
                sock.connect(new InetSocketAddress(relayIp, tcpPort), 3_000);
                sock.setSoTimeout(3_000);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));
                DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));

                TcpCodec.write(out, new TcpPacket(
                        PacketType.LAB_LIST_REQ,
                        LabPayloadCodec.encodeLabListRequest(labGroup)));

                TcpPacket resp = TcpCodec.read(in);
                if (resp.getType() != PacketType.LAB_LIST_RES) {
                    throw new IOException("Unexpected response: " + resp.getType());
                }
                List<HostSummary> hosts = LabPayloadCodec.decodeLabListResponse(resp.getPayload());
                SwingUtilities.invokeLater(() -> {
                    renderHostCards(hosts);
                    statusLabel.setText("Found " + hosts.size() + " online host(s) in group '"
                            + (labGroup.isEmpty() ? "ALL" : labGroup) + "'");
                    refreshButton.setEnabled(true);
                });
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("Failed to refresh Lab hosts: " + ex.getMessage());
                    refreshButton.setEnabled(true);
                });
            }
        }, "BaconBao-Lab-Refresh");
        t.setDaemon(true);
        t.start();
    }

    private void renderHostCards(List<HostSummary> hosts) {
        cardsGrid.removeAll();
        for (HostSummary host : hosts) {
            cardsGrid.add(createHostCard(host));
        }
        cardsGrid.revalidate();
        cardsGrid.repaint();
    }

    private JPanel createHostCard(HostSummary host) {
        JPanel card = new JPanel(new BorderLayout(6, 6));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(60, 68, 82), 1),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        card.setBackground(new Color(28, 32, 40));

        JLabel thumbLabel = new JLabel("No Preview", SwingConstants.CENTER);
        thumbLabel.setPreferredSize(new Dimension(240, 135));
        thumbLabel.setOpaque(true);
        thumbLabel.setBackground(new Color(16, 18, 23));
        if (host.thumbnailJpeg().length > 0) {
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(host.thumbnailJpeg()));
                if (img != null) {
                    Image scaled = img.getScaledInstance(240, 135, Image.SCALE_SMOOTH);
                    thumbLabel.setText("");
                    thumbLabel.setIcon(new ImageIcon(scaled));
                }
            } catch (IOException ignored) {
            }
        }
        card.add(thumbLabel, BorderLayout.NORTH);

        JPanel info = new JPanel(new GridLayout(3, 1, 2, 2));
        info.setOpaque(false);

        JLabel nameLabel = new JLabel(host.hostName() + "  [" + host.labGroup() + "]");
        nameLabel.setFont(nameLabel.getFont().deriveFont(Font.BOLD, 13f));

        JLabel idLabel = new JLabel("ID: " + host.formattedHostId()
                + (host.screenW() > 0 ? "  (" + host.screenW() + "x" + host.screenH() + ")" : ""));
        idLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));

        JLabel stateLabel = new JLabel(host.busy() ? "● Đang có phiên" : "● Sẵn sàng");
        stateLabel.setForeground(host.busy() ? new Color(255, 167, 38) : new Color(102, 187, 106));
        stateLabel.setFont(stateLabel.getFont().deriveFont(Font.BOLD, 12f));

        info.add(nameLabel);
        info.add(idLabel);
        info.add(stateLabel);
        card.add(info, BorderLayout.CENTER);

        JPanel actions = new JPanel(new GridLayout(1, 2, 6, 0));
        actions.setOpaque(false);

        JButton viewBtn = new JButton("Xem (View-Only)");
        viewBtn.addActionListener(e -> openCardSession(host, PermissionLevel.VIEW_ONLY));

        JButton ctrlBtn = new JButton("Điều khiển");
        ctrlBtn.setBackground(new Color(46, 115, 62));
        ctrlBtn.setForeground(Color.WHITE);
        ctrlBtn.addActionListener(e -> openCardSession(host, PermissionLevel.FULL_CONTROL));

        actions.add(viewBtn);
        actions.add(ctrlBtn);
        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private void openCardSession(HostSummary host, PermissionLevel requestedPerm) {
        String relayIp = relayIpField.getText().trim();
        int tcpPort = parsePort(relayTcpField.getText(), config.getRelayTcpPort());
        int udpPort = parsePort(relayUdpField.getText(), config.getRelayUdpPort());
        if (relayIp.isEmpty() || tcpPort < 0 || udpPort < 0) {
            return;
        }

        String pin = defaultPinField.getText().trim();
        if (pin.isEmpty()) {
            pin = JOptionPane.showInputDialog(
                    this,
                    "Enter 6-digit PIN for " + host.hostName() + " (" + host.formattedHostId() + "):",
                    "Session PIN",
                    JOptionPane.QUESTION_MESSAGE);
            if (pin == null || pin.isBlank()) {
                return;
            }
        }
        listener.onConnectRelayRequested(
                relayIp, tcpPort, udpPort, host.hostId(), host.hostName(), pin.trim(), requestedPerm);
    }

    private void handleQuickRelayConnect() {
        String relayIp = relayIpField.getText().trim();
        int tcpPort = parsePort(relayTcpField.getText(), config.getRelayTcpPort());
        int udpPort = parsePort(relayUdpField.getText(), config.getRelayUdpPort());
        String hostId = quickHostIdField.getText().replaceAll("\\s+", "");
        String pin = quickPinField.getText().trim();
        if (relayIp.isEmpty() || tcpPort < 0 || udpPort < 0 || hostId.isEmpty() || pin.isEmpty()) {
            JOptionPane.showMessageDialog(
                    this,
                    "Please enter Relay IP, Host ID, and PIN.",
                    "Missing Credentials",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        listener.onConnectRelayRequested(
                relayIp, tcpPort, udpPort, hostId, hostId, pin, PermissionLevel.FULL_CONTROL);
    }

    private void handleLanConnect() {
        String hostIp = lanIpField.getText().trim();
        int port = parsePort(lanPortField.getText(), TcpControlClient.DEFAULT_PORT);
        if (hostIp.isEmpty() || port < 0) {
            return;
        }
        listener.onConnectLanRequested(hostIp, port);
    }

    private void onScanLan() {
        scanLanBtn.setEnabled(false);
        scanLanBtn.setText("Scanning...");
        Thread scanThread = new Thread(() -> {
            LanDiscoveryScanner scanner = new LanDiscoveryScanner();
            try {
                List<DiscoveredHost> hosts = scanner.scan(config.getLanDiscoveryPort());
                SwingUtilities.invokeLater(() -> {
                    scanLanBtn.setEnabled(true);
                    scanLanBtn.setText("Quét LAN");
                    if (hosts.isEmpty()) {
                        JOptionPane.showMessageDialog(
                                this,
                                "No BaconBao Hosts found on LAN (UDP port " + config.getLanDiscoveryPort() + ").",
                                "LAN Scan",
                                JOptionPane.INFORMATION_MESSAGE);
                    } else if (hosts.size() == 1) {
                        DiscoveredHost h = hosts.get(0);
                        lanIpField.setText(h.ipAddress());
                        lanPortField.setText(String.valueOf(h.directPort()));
                        statusLabel.setText("Discovered: " + h);
                    } else {
                        DiscoveredHost chosen = (DiscoveredHost) JOptionPane.showInputDialog(
                                this,
                                "Select a Host on your LAN:",
                                "Discovered Hosts",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                hosts.toArray(),
                                hosts.get(0));
                        if (chosen != null) {
                            lanIpField.setText(chosen.ipAddress());
                            lanPortField.setText(String.valueOf(chosen.directPort()));
                        }
                    }
                });
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    scanLanBtn.setEnabled(true);
                    scanLanBtn.setText("Quét LAN");
                    JOptionPane.showMessageDialog(
                            this,
                            "LAN scan error: " + ex.getMessage(),
                            "LAN Scan Error",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "BaconBao-LAN-Scanner");
        scanThread.setDaemon(true);
        scanThread.start();
    }

    public void setAdminSession(String username, String role) {
        if (username == null || username.isBlank()) {
            adminStatusLabel.setForeground(new Color(180, 180, 180));
            adminStatusLabel.setText("Admin: Chưa đăng nhập");
        } else {
            adminStatusLabel.setForeground(new Color(95, 200, 125));
            adminStatusLabel.setText("Admin: " + username + " (" + role + ")");
        }
    }

    private void handleAdminLogin() {
        String relayIp = relayIpField.getText().trim();
        int tcpPort = parsePort(relayTcpField.getText(), config.getRelayTcpPort());
        if (relayIp.isEmpty() || tcpPort < 0) {
            return;
        }
        listener.onAdminLoginRequested(relayIp, tcpPort);
    }

    private void handleSqlHistory() {
        String relayIp = relayIpField.getText().trim();
        int tcpPort = parsePort(relayTcpField.getText(), config.getRelayTcpPort());
        if (relayIp.isEmpty() || tcpPort < 0) {
            return;
        }
        listener.onSqlHistoryRequested(relayIp, tcpPort);
    }

    public void shutdown() {
        autoRefreshTimer.stop();
    }

    private int parsePort(String raw, int fallback) {
        try {
            int p = Integer.parseInt(raw.trim());
            if (p >= 1 && p <= 65_535) {
                return p;
            }
        } catch (NumberFormatException ignored) {
        }
        JOptionPane.showMessageDialog(
                this,
                "Invalid port: " + raw + " (expected 1..65535)",
                "Invalid Port",
                JOptionPane.WARNING_MESSAGE);
        return -1;
    }
}
