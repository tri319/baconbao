package com.baconbao.host;

import com.baconbao.common.model.PermissionLevel;
import com.baconbao.host.control.RobotInputExecutor;
import com.baconbao.host.network.LanDirectServer;
import com.baconbao.host.network.LanDirectServer.ServerListener;
import com.baconbao.host.network.LanDirectServer.ServerState;
import com.formdev.flatlaf.FlatDarkLaf;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * Swing (FlatLaf Dark) UI launcher for the BaconBao Host server.
 */
public class HostAppMain extends JFrame {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final Color BADGE_STOPPED_BG = new Color(92, 43, 46);
    private static final Color BADGE_LISTENING_BG = new Color(41, 82, 128);
    private static final Color BADGE_CONNECTED_BG = new Color(46, 115, 62);

    private final JTextField lanIpField = new JTextField(24);
    private final JTextField portField = new JTextField(String.valueOf(LanDirectServer.DEFAULT_PORT), 6);
    private final JComboBox<PermissionLevel> permissionCombo = new JComboBox<>(PermissionLevel.values());
    private final JButton toggleServerButton = new JButton("Start Server");
    private final JLabel statusBadge = new JLabel("Stopped");
    private final JTextArea logArea = new JTextArea();

    private RobotInputExecutor robotExecutor;
    private LanDirectServer server;

    public HostAppMain() {
        super("BaconBao Host — Remote Control Server");
        initComponents();
        initBackend();
        registerWindowShutdownHook();
    }

    private void initComponents() {
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(760, 480));
        setSize(820, 520);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(10, 10));

        JPanel topWrapper = new JPanel(new BorderLayout(8, 8));
        topWrapper.setBorder(BorderFactory.createEmptyBorder(10, 12, 4, 12));

        JPanel infoRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        infoRow.add(new JLabel("LAN IPs:"));
        lanIpField.setEditable(false);
        lanIpField.setText(String.join(", ", discoverLanIpv4Addresses()));
        infoRow.add(lanIpField);

        infoRow.add(new JLabel("Permission:"));
        permissionCombo.setSelectedItem(PermissionLevel.FULL_CONTROL);
        permissionCombo.addActionListener(e -> onPermissionChanged());
        infoRow.add(permissionCombo);

        JPanel controlRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        controlRow.add(new JLabel("Port:"));
        controlRow.add(portField);

        toggleServerButton.addActionListener(e -> onToggleServer());
        controlRow.add(toggleServerButton);

        statusBadge.setOpaque(true);
        statusBadge.setForeground(Color.WHITE);
        statusBadge.setFont(statusBadge.getFont().deriveFont(Font.BOLD));
        statusBadge.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
        updateStatusBadge(ServerState.STOPPED, "");
        controlRow.add(statusBadge);

        JButton clearLogButton = new JButton("Clear Log");
        clearLogButton.addActionListener(e -> logArea.setText(""));
        controlRow.add(clearLogButton);

        topWrapper.add(infoRow, BorderLayout.NORTH);
        topWrapper.add(controlRow, BorderLayout.CENTER);
        add(topWrapper, BorderLayout.NORTH);

        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        JScrollPane scrollPane = new JScrollPane(logArea);
        scrollPane.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(0, 12, 12, 12),
                BorderFactory.createTitledBorder("Server Event Log")));
        add(scrollPane, BorderLayout.CENTER);
    }

    private void initBackend() {
        try {
            robotExecutor = new RobotInputExecutor();
        } catch (AWTException ex) {
            appendLog("ERROR: Failed to initialize java.awt.Robot: " + ex.getMessage());
            toggleServerButton.setEnabled(false);
            JOptionPane.showMessageDialog(
                    this,
                    "Unable to initialize Robot on this display environment:\n" + ex.getMessage(),
                    "Host Initialization Error",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        server = new LanDirectServer(robotExecutor, new ServerListener() {
            @Override
            public void onStateChanged(ServerState state, String detail) {
                SwingUtilities.invokeLater(() -> updateStatusBadge(state, detail));
            }

            @Override
            public void onLog(String message) {
                SwingUtilities.invokeLater(() -> appendLog(message));
            }
        });
        appendLog("Host ready. Local LAN IPs: " + lanIpField.getText());
    }

    private void onPermissionChanged() {
        if (robotExecutor == null) {
            return;
        }
        PermissionLevel selected = (PermissionLevel) permissionCombo.getSelectedItem();
        if (selected != null) {
            robotExecutor.setPermissionLevel(selected);
            appendLog("Permission level set to " + selected);
        }
    }

    private void onToggleServer() {
        if (server == null) {
            return;
        }
        if (server.isRunning()) {
            server.stop();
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

        try {
            server.start(port);
        } catch (IOException ex) {
            appendLog("ERROR: Failed to start server on port " + port + ": " + ex.getMessage());
            JOptionPane.showMessageDialog(
                    this,
                    "Failed to start server on port " + port + ":\n" + ex.getMessage(),
                    "Server Start Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void updateStatusBadge(ServerState state, String detail) {
        switch (state) {
            case STOPPED -> {
                statusBadge.setText("Stopped");
                statusBadge.setBackground(BADGE_STOPPED_BG);
                toggleServerButton.setText("Start Server");
                portField.setEnabled(true);
            }
            case LISTENING -> {
                statusBadge.setText("Listening (" + detail + ")");
                statusBadge.setBackground(BADGE_LISTENING_BG);
                toggleServerButton.setText("Stop Server");
                portField.setEnabled(false);
            }
            case CONNECTED -> {
                statusBadge.setText("Connected: " + detail);
                statusBadge.setBackground(BADGE_CONNECTED_BG);
                toggleServerButton.setText("Stop Server");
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
                if (server != null) {
                    server.stop();
                }
                if (robotExecutor != null) {
                    robotExecutor.shutdown();
                }
            }
        });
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
