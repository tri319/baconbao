package com.baconbao.client;

import com.baconbao.client.ui.AdminLoginDialog;
import com.baconbao.client.ui.LabGridPanel;
import com.baconbao.client.ui.LabGridPanel.DashboardListener;
import com.baconbao.client.ui.SessionHistoryDialog;
import com.baconbao.client.ui.SessionTabPanel;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginResponse;
import com.baconbao.common.util.AppConfig;
import com.formdev.flatlaf.FlatDarkLaf;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * Swing (FlatLaf Dark) Multi-Tab Client launcher.
 * Tab 0 hosts {@link LabGridPanel} (multi-host Lab Dashboard & quick-connect);
 * Tabs 1..N host independent {@link SessionTabPanel} sessions running concurrently.
 */
public class ClientAppMain extends JFrame {

    private final AppConfig config = AppConfig.load();
    private final JTabbedPane tabbedPane = new JTabbedPane();
    private final List<SessionTabPanel> openSessions = new ArrayList<>();
    private LabGridPanel labGridPanel;
    private AdminLoginResponse authenticatedAdmin;

    public ClientAppMain() {
        super("BaconBao Client — Multi-Host Lab & Remote Controller");
        initComponents();
        registerWindowShutdownHook();
    }

    private void initComponents() {
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(1020, 660));
        setSize(1180, 760);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        labGridPanel = new LabGridPanel(config, new DashboardListener() {
            @Override
            public void onConnectRelayRequested(
                    String relayIp,
                    int relayTcpPort,
                    int relayUdpPort,
                    String hostId,
                    String hostName,
                    String pin,
                    PermissionLevel requestedPermission) {
                openRelaySessionTab(relayIp, relayTcpPort, relayUdpPort, hostId, hostName, pin, requestedPermission);
            }

            @Override
            public void onConnectLanRequested(String hostIp, int port) {
                openLanSessionTab(hostIp, port);
            }

            @Override
            public void onAdminLoginRequested(String relayIp, int relayTcpPort) {
                openAdminLoginDialog(relayIp, relayTcpPort);
            }

            @Override
            public void onSqlHistoryRequested(String relayIp, int relayTcpPort) {
                openSqlHistoryDialog(relayIp, relayTcpPort);
            }
        });

        tabbedPane.addTab("Lab Dashboard", labGridPanel);
        add(tabbedPane, BorderLayout.CENTER);
    }

    private void openRelaySessionTab(
            String relayIp,
            int relayTcp,
            int relayUdp,
            String hostId,
            String hostName,
            String pin,
            PermissionLevel requestedPermission) {
        String label = (hostName == null || hostName.isBlank()) ? hostId : hostName;
        SessionTabPanel[] holder = new SessionTabPanel[1];
        SessionTabPanel tab = new SessionTabPanel(
                this,
                label,
                newTitle -> updateTabTitle(holder[0], newTitle),
                this::removeSessionTab);
        holder[0] = tab;

        openSessions.add(tab);
        tabbedPane.addTab(label + " (Relay)", tab);
        tabbedPane.setSelectedComponent(tab);

        tab.connectRelay(relayIp, relayTcp, relayUdp, hostId, pin, resolveLocalName(), requestedPermission);
    }

    private void openLanSessionTab(String hostIp, int port) {
        String label = "LAN " + hostIp + ":" + port;
        SessionTabPanel[] holder = new SessionTabPanel[1];
        SessionTabPanel tab = new SessionTabPanel(
                this,
                label,
                newTitle -> updateTabTitle(holder[0], newTitle),
                this::removeSessionTab);
        holder[0] = tab;

        openSessions.add(tab);
        tabbedPane.addTab(label, tab);
        tabbedPane.setSelectedComponent(tab);

        tab.connectLan(hostIp, port);
    }

    private void openAdminLoginDialog(String relayIp, int relayTcpPort) {
        AdminLoginDialog dialog = new AdminLoginDialog(this, relayIp, relayTcpPort);
        dialog.setVisible(true);
        dialog.getAuthenticatedAdmin().ifPresent(admin -> {
            this.authenticatedAdmin = admin;
            labGridPanel.setAdminSession(admin.username(), admin.role());
        });
    }

    private void openSqlHistoryDialog(String relayIp, int relayTcpPort) {
        String adminLabel = (authenticatedAdmin != null && authenticatedAdmin.authenticated())
                ? authenticatedAdmin.username() + " (" + authenticatedAdmin.role() + ")"
                : "";
        SessionHistoryDialog dialog = new SessionHistoryDialog(this, relayIp, relayTcpPort, adminLabel);
        dialog.setVisible(true);
    }

    private void updateTabTitle(SessionTabPanel tab, String newTitle) {
        if (tab == null) {
            return;
        }
        int idx = tabbedPane.indexOfComponent(tab);
        if (idx >= 0) {
            tabbedPane.setTitleAt(idx, newTitle);
        }
    }

    private void removeSessionTab(SessionTabPanel tab) {
        openSessions.remove(tab);
        int idx = tabbedPane.indexOfComponent(tab);
        if (idx >= 0) {
            tabbedPane.removeTabAt(idx);
        }
    }

    private void registerWindowShutdownHook() {
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (labGridPanel != null) {
                    labGridPanel.shutdown();
                }
                for (SessionTabPanel tab : new ArrayList<>(openSessions)) {
                    tab.closeSession();
                }
                openSessions.clear();
            }
        });
    }

    private static String resolveLocalName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException ex) {
            return "BaconBao-Admin";
        }
    }

    public static void main(String[] args) {
        FlatDarkLaf.setup();
        SwingUtilities.invokeLater(() -> new ClientAppMain().setVisible(true));
    }
}
