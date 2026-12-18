package com.deskanywhere.ui;

import com.deskanywhere.client.ClientSession;
import com.deskanywhere.host.HostServer;
import com.deskanywhere.model.HostInfo;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.network.LanDiscoveryService;
import com.deskanywhere.ui.UiTheme.ButtonVariant;
import com.deskanywhere.ui.UiTheme.ModernButton;
import com.deskanywhere.ui.UiTheme.ModernTextField;
import com.deskanywhere.ui.UiTheme.StatusBadge;
import com.deskanywhere.ui.UiTheme.SurfaceCard;
import com.deskanywhere.util.AuditLogStore;
import com.deskanywhere.util.NetworkUtils;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.table.DefaultTableModel;

/**
 * Unified DeskAnywhere Desktop Console combining Host Server, Remote Client Connector,
 * UDP Broadcast LAN Scanner, Real-Time UDP Throughput Chart, and CSV Audit Log.
 */
public final class DeskAnywhereFrame extends JFrame {

    private static final String VIEW_OVERVIEW = "OVERVIEW";
    private static final String VIEW_HOST = "HOST";
    private static final String VIEW_LAN = "LAN";
    private static final String VIEW_LOGS = "LOGS";

    private final AuditLogStore auditLog = new AuditLogStore();
    private final CardLayout contentCards = new CardLayout();
    private final JPanel contentContainer = new JPanel(contentCards);
    private final List<NavRow> navRows = new ArrayList<>();

    // Host server & controls
    private HostServer hostServer;
    private final StatusBadge globalHostBadge = new StatusBadge("Máy chủ: Đã dừng", UiTheme.TEXT_MUTED);
    private final JLabel displayIpLabel = new JLabel();
    private final JLabel displayPinLabel = new JLabel();
    private final ModernTextField hostPortField = new ModernTextField(
            String.valueOf(HostServer.DEFAULT_TCP_PORT), "9500", 4, UiTheme.FONT_MONO);
    private final ModernButton toggleHostBtnOverview = new ModernButton(
            "Bật Server", VectorIcons.of(VectorIcons.Kind.SERVER), ButtonVariant.ACCENT);
    private final ModernButton toggleHostBtnDetail = new ModernButton(
            "Bật Máy chủ", VectorIcons.of(VectorIcons.Kind.SERVER), ButtonVariant.ACCENT);
    private final ModernButton disconnectPeerBtn = new ModernButton(
            "Ngắt phiên hiện tại", VectorIcons.of(VectorIcons.Kind.DISCONNECT), ButtonVariant.DANGER);

    private final JComboBox<PermissionMode> hostPermissionCombo = new JComboBox<>(PermissionMode.values());
    private final JCheckBox requirePinCheck = new JCheckBox("Yêu cầu xác thực mã PIN 6 số", true);
    private final JCheckBox manualApprovalCheck = new JCheckBox("Hiện hộp thoại hỏi xin phép khi có máy kết nối", false);
    private final JCheckBox dirtyTilesCheck = new JCheckBox("Tối ưu băng thông 8x8 Dirty-Tile (chỉ gửi ô thay đổi)", true);
    private final JComboBox<String> hostQualityCombo = new JComboBox<>(new String[]{
            "Cân bằng (JPEG 65%)", "Sắc nét (JPEG 82%)", "Tốc độ cao (JPEG 45%)"
    });
    private final JComboBox<String> hostFpsCombo = new JComboBox<>(new String[]{
            "20 FPS (Khuyên dùng)", "30 FPS (Mượt)", "12 FPS (Tiết kiệm mạng)"
    });
    private CollaborationDrawerPanel hostCollabPanel;

    // Client connection controls
    private final ModernTextField targetIpField = new ModernTextField("", "Ví dụ: 192.168.1.15", 15, UiTheme.FONT_MONO);
    private final ModernTextField targetPortField = new ModernTextField(
            String.valueOf(HostServer.DEFAULT_TCP_PORT), "9500", 6, UiTheme.FONT_MONO);
    private final ModernTextField targetPinField = new ModernTextField("", "Nhập 6 số PIN", 10, UiTheme.FONT_MONO);
    private final JCheckBox clientViewOnlyCheck = new JCheckBox("Kết nối ở chế độ Chỉ xem (View Only)", false);
    private final ModernButton connectBtn = new ModernButton(
            "Kết nối điều khiển", VectorIcons.of(VectorIcons.Kind.CONNECT), ButtonVariant.PRIMARY);

    private ClientSession activeClientSession;
    private RemoteSessionFrame activeSessionFrame;

    // Telemetry widgets
    private final JLabel statRoleValue = new JLabel("Chờ kết nối");
    private final JLabel statRoleSub = new JLabel("Sẵn sàng mở cổng hoặc kết nối");
    private final JLabel statFpsValue = new JLabel("0.0 FPS");
    private final JLabel statFpsSub = new JLabel("0/64 ô cập nhật");
    private final JLabel statRttValue = new JLabel("-- ms");
    private final JLabel statRttSub = new JLabel("Độ trễ khứ hồi TCP");
    private final JLabel statBwValue = new JLabel("0.0 KB/s");
    private final JLabel statBwSub = new JLabel("Tổng 0 B đã truyền");
    private final ThroughputChartPanel throughputChart = new ThroughputChartPanel();

    // LAN Discovery table
    private final List<HostInfo> discoveredHosts = new ArrayList<>();
    private final DefaultTableModel lanTableModel = new DefaultTableModel(
            new Object[]{"Tên máy chủ", "Địa chỉ IP : Cổng", "Độ phân giải", "Quyền mặc định", "Bảo mật", "Độ trễ"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JLabel lanScanStatusLabel = new JLabel("Nhấn Quét mạng LAN để tìm các máy đang mở cổng UDP 9502");

    // Audit Log table
    private final DefaultTableModel logTableModel = new DefaultTableModel(
            new Object[]{"Thời gian", "Phân loại", "Đối tác", "Chi tiết sự kiện"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private Timer telemetryTimer;

    public DeskAnywhereFrame() {
        super("DeskAnywhere — Điều khiển máy tính từ xa qua mạng (TCP & UDP)");
        setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(1080, 680));
        setSize(1240, 760);
        setLocationRelativeTo(null);
        getContentPane().setBackground(UiTheme.BG_APP);
        setLayout(new BorderLayout());

        initBackend();
        buildLayout();
        wireAuditLogSubscription();
        startTelemetryTimer();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownAll();
            }
        });
    }

    public void autoStartHost(int port) {
        hostPortField.setText(String.valueOf(port));
        if (hostServer != null && !hostServer.isRunning()) {
            startHostServer();
        }
    }

    private void initBackend() {
        List<String> localIps = NetworkUtils.discoverLocalIpv4Addresses();
        displayIpLabel.setText(localIps.get(0));
        targetIpField.setText(localIps.get(0));

        Path defaultDownloads = Path.of(System.getProperty("user.home", "."), "Downloads", "DeskAnywhere");
        hostCollabPanel = new CollaborationDrawerPanel(
                "Chat & Truyền tệp với Máy điều khiển",
                msg -> {
                    if (hostServer != null && hostServer.hasConnectedClient()) {
                        hostServer.sendChat(msg);
                        hostCollabPanel.appendChatMessage("Bạn (Máy chủ)", msg, System.currentTimeMillis(), true);
                    }
                },
                file -> {
                    if (hostServer != null && hostServer.hasConnectedClient()) {
                        hostServer.sendFile(file);
                    }
                },
                () -> {
                    if (hostServer != null && hostServer.hasConnectedClient()) {
                        hostServer.pushLocalClipboard();
                        hostCollabPanel.appendSystemNotice("Đã đẩy văn bản Clipboard sang máy điều khiển");
                    }
                },
                defaultDownloads
        );

        try {
            hostServer = new HostServer(
                    auditLog,
                    new HostServer.HostObserver() {
                        @Override
                        public void onStateChanged(HostServer.State state, String detail) {
                            SwingUtilities.invokeLater(() -> updateHostStateUi(state, detail));
                        }

                        @Override
                        public void onChatReceived(String sender, String message, long timestamp) {
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendChatMessage(sender, message, timestamp, false));
                        }

                        @Override
                        public void onClipboardReceived(String text) {
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendSystemNotice("Đã nhận Clipboard mới (" + text.length() + " ký tự)"));
                        }
                    },
                    new FileTransferEngine.TransferObserver() {
                        @Override
                        public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                            auditLog.log("FILE", hostServer.getConnectedPeerName(),
                                    (outgoing ? "Đang gửi tệp: " : "Đang nhận tệp: ") + fileName + " (" + NetworkUtils.formatBytes(totalBytes) + ")");
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.updateTransferProgress(fileName, 0, totalBytes, outgoing));
                        }

                        @Override
                        public void onTransferProgress(int id, String fileName, long done, long total, boolean outgoing) {
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.updateTransferProgress(fileName, done, total, outgoing));
                        }

                        @Override
                        public void onTransferCompleted(int id, String fileName, Path savedPath, boolean verified, boolean outgoing, String note) {
                            auditLog.log("FILE_OK", hostServer.getConnectedPeerName(), note);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.completeTransfer(note, verified));
                        }

                        @Override
                        public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                            auditLog.log("FILE_ERR", hostServer.getConnectedPeerName(), "Lỗi tệp " + fileName + ": " + reason);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.completeTransfer("Lỗi: " + reason, false));
                        }
                    }
            );

            hostServer.setApprovalHandler(this::promptHostApprovalOnEdt);
            displayPinLabel.setText(NetworkUtils.formatPin(hostServer.getSecurityPin()));
        } catch (AWTException ex) {
            auditLog.log("ERROR", "Robot", "Không thể khởi tạo java.awt.Robot: " + ex.getMessage());
        }
    }

    private HostServer.ApprovalResult promptHostApprovalOnEdt(String clientName, String clientIp, PermissionMode requested) {
        CompletableFuture<HostServer.ApprovalResult> future = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            Object[] options = {"Cho phép Toàn quyền", "Chỉ cho phép Xem", "Từ chối"};
            int choice = JOptionPane.showOptionDialog(
                    this,
                    "Máy khách \"" + clientName + "\" (" + clientIp + ") yêu cầu kết nối điều khiển.\n"
                            + "Quyền đề xuất: " + requested.getDisplayName(),
                    "Xác nhận phiên điều khiển từ xa",
                    JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE,
                    null,
                    options,
                    options[0]
            );
            if (choice == 0) {
                future.complete(new HostServer.ApprovalResult(true, PermissionMode.FULL_CONTROL, "OK"));
            } else if (choice == 1) {
                future.complete(new HostServer.ApprovalResult(true, PermissionMode.VIEW_ONLY, "OK"));
            } else {
                future.complete(new HostServer.ApprovalResult(false, PermissionMode.VIEW_ONLY, "Máy chủ đã từ chối yêu cầu"));
            }
        });
        try {
            return future.get();
        } catch (Exception ex) {
            return new HostServer.ApprovalResult(false, PermissionMode.VIEW_ONLY, "Hết thời gian chờ xác nhận");
        }
    }

    private void buildLayout() {
        add(buildSidebar(), BorderLayout.WEST);

        contentContainer.setBackground(UiTheme.BG_APP);
        contentContainer.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        contentContainer.add(buildOverviewView(), VIEW_OVERVIEW);
        contentContainer.add(buildHostManagementView(), VIEW_HOST);
        contentContainer.add(buildLanDiscoveryView(), VIEW_LAN);
        contentContainer.add(buildAuditLogView(), VIEW_LOGS);

        add(contentContainer, BorderLayout.CENTER);
        selectNav(VIEW_OVERVIEW);
    }

    private JPanel buildSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setPreferredSize(new Dimension(248, 0));
        sidebar.setBackground(UiTheme.BG_SIDEBAR);
        sidebar.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, UiTheme.BORDER_HAIRLINE));

        JPanel topBox = new JPanel();
        topBox.setOpaque(false);
        topBox.setLayout(new BoxLayout(topBox, BoxLayout.Y_AXIS));
        topBox.setBorder(BorderFactory.createEmptyBorder(24, 16, 16, 16));

        // Brand block
        JLabel brandTitle = new JLabel("DeskAnywhere");
        brandTitle.setFont(UiTheme.FONT_TITLE);
        brandTitle.setForeground(UiTheme.TEXT_PRIMARY);
        brandTitle.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        brandTitle.setAlignmentX(LEFT_ALIGNMENT);

        JLabel brandSub = new JLabel("Điều khiển mạng TCP / UDP");
        brandSub.setFont(UiTheme.FONT_SMALL);
        brandSub.setForeground(UiTheme.TEXT_MUTED);
        brandSub.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        brandSub.setAlignmentX(LEFT_ALIGNMENT);

        topBox.add(brandTitle);
        topBox.add(Box.createVerticalStrut(4));
        topBox.add(brandSub);
        topBox.add(Box.createVerticalStrut(24));

        JLabel navHeader = new JLabel("Điều hướng");
        navHeader.setFont(UiTheme.FONT_SMALL);
        navHeader.setForeground(UiTheme.TEXT_MUTED);
        navHeader.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 0));
        navHeader.setAlignmentX(LEFT_ALIGNMENT);
        topBox.add(navHeader);

        addNavItem(topBox, "Tổng quan & Kết nối", VectorIcons.of(VectorIcons.Kind.OVERVIEW), VIEW_OVERVIEW);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Máy chủ & Tương tác", VectorIcons.of(VectorIcons.Kind.SERVER), VIEW_HOST);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Quét mạng LAN", VectorIcons.of(VectorIcons.Kind.RADAR), VIEW_LAN);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Nhật ký & Xuất CSV", VectorIcons.of(VectorIcons.Kind.LOG), VIEW_LOGS);

        sidebar.add(topBox, BorderLayout.NORTH);

        // Local system meta footer
        JPanel footer = new JPanel();
        footer.setOpaque(false);
        footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(16, 16, 16, 16)
        ));

        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        JLabel hostMeta = new JLabel("Thiết bị: " + NetworkUtils.getLocalHostName());
        hostMeta.setFont(UiTheme.FONT_SMALL);
        hostMeta.setForeground(UiTheme.TEXT_SECONDARY);
        hostMeta.setAlignmentX(LEFT_ALIGNMENT);

        JLabel resMeta = new JLabel("Màn hình: " + screen.width + " x " + screen.height);
        resMeta.setFont(UiTheme.FONT_SMALL);
        resMeta.setForeground(UiTheme.TEXT_MUTED);
        resMeta.setAlignmentX(LEFT_ALIGNMENT);

        globalHostBadge.setAlignmentX(LEFT_ALIGNMENT);
        footer.add(globalHostBadge);
        footer.add(Box.createVerticalStrut(12));
        footer.add(hostMeta);
        footer.add(Box.createVerticalStrut(4));
        footer.add(resMeta);

        sidebar.add(footer, BorderLayout.SOUTH);
        return sidebar;
    }

    private void addNavItem(JPanel parent, String title, Icon icon, String viewKey) {
        NavRow row = new NavRow(title, icon, () -> selectNav(viewKey), viewKey);
        row.setAlignmentX(LEFT_ALIGNMENT);
        navRows.add(row);
        parent.add(row);
    }

    private void selectNav(String viewKey) {
        for (NavRow r : navRows) {
            r.setActive(r.viewKey.equals(viewKey));
        }
        contentCards.show(contentContainer, viewKey);
    }

    private JPanel buildOverviewView() {
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setOpaque(false);

        // Page header
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));

        JLabel h1 = new JLabel("Bảng điều khiển kết nối từ xa");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel sub = new JLabel("Chia sẻ màn hình qua UDP Dirty-Tile 8x8 và điều khiển chuột, bàn phím, truyền tệp tin cậy qua TCP Socket");
        sub.setFont(UiTheme.FONT_BODY);
        sub.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        ModernButton quickSelfTestBtn = new ModernButton(
                "Điền nhanh Localhost (Demo 1 máy)", VectorIcons.of(VectorIcons.Kind.REFRESH), ButtonVariant.SECONDARY);
        quickSelfTestBtn.addActionListener(e -> prepareSingleMachineDemo());
        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 4));
        headerRight.setOpaque(false);
        headerRight.add(quickSelfTestBtn);
        header.add(headerRight, BorderLayout.EAST);

        root.add(header, BorderLayout.NORTH);

        // Center grid: Top 2 primary cards (Host vs Client) + Bottom Telemetry section
        JPanel centerBody = new JPanel(new BorderLayout(0, 16));
        centerBody.setOpaque(false);

        JPanel dualCards = new JPanel(new GridLayout(1, 2, 16, 0));
        dualCards.setOpaque(false);
        dualCards.add(buildHostIdentityCard());
        dualCards.add(buildClientConnectCard());

        centerBody.add(dualCards, BorderLayout.NORTH);
        centerBody.add(buildTelemetrySection(), BorderLayout.CENTER);

        root.add(centerBody, BorderLayout.CENTER);
        return root;
    }

    private SurfaceCard buildHostIdentityCard() {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 16));

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        JPanel titleCol = new JPanel();
        titleCol.setOpaque(false);
        titleCol.setLayout(new BoxLayout(titleCol, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Cho phép điều khiển máy này (Server)");
        title.setFont(UiTheme.FONT_SECTION);
        title.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel hint = new JLabel("Cung cấp IP, cổng TCP và mã PIN bên dưới cho đối tác");
        hint.setFont(UiTheme.FONT_SMALL);
        hint.setForeground(UiTheme.TEXT_SECONDARY);
        titleCol.add(title);
        titleCol.add(Box.createVerticalStrut(4));
        titleCol.add(hint);
        top.add(titleCol, BorderLayout.CENTER);
        card.add(top, BorderLayout.NORTH);

        // Credentials display box
        SurfaceCard credBox = new SurfaceCard(new GridBagLayout(), 8, 16);
        credBox.setSurfaceColors(UiTheme.BG_INPUT, UiTheme.BORDER_SUBTLE);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 12);
        gbc.anchor = GridBagConstraints.WEST;

        gbc.gridx = 0;
        gbc.gridy = 0;
        JLabel ipCaption = new JLabel("Địa chỉ IP LAN");
        ipCaption.setFont(UiTheme.FONT_SMALL);
        ipCaption.setForeground(UiTheme.TEXT_MUTED);
        credBox.add(ipCaption, gbc);

        gbc.gridx = 1;
        JLabel pinCaption = new JLabel("Mã PIN bảo mật");
        pinCaption.setFont(UiTheme.FONT_SMALL);
        pinCaption.setForeground(UiTheme.TEXT_MUTED);
        credBox.add(pinCaption, gbc);

        gbc.gridx = 0;
        gbc.gridy = 1;
        gbc.weightx = 0.55;
        displayIpLabel.setFont(UiTheme.FONT_MONO_DISPLAY);
        displayIpLabel.setForeground(UiTheme.TEXT_PRIMARY);
        credBox.add(displayIpLabel, gbc);

        gbc.gridx = 1;
        gbc.weightx = 0.45;
        displayPinLabel.setFont(UiTheme.FONT_MONO_DISPLAY);
        displayPinLabel.setForeground(UiTheme.ACCENT);
        credBox.add(displayPinLabel, gbc);

        card.add(credBox, BorderLayout.CENTER);

        // Bottom control row
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        controls.setOpaque(false);

        JLabel portLbl = new JLabel("Cổng:");
        portLbl.setFont(UiTheme.FONT_BODY);
        portLbl.setForeground(UiTheme.TEXT_SECONDARY);
        controls.add(portLbl);
        hostPortField.setPreferredSize(new Dimension(58, 34));
        controls.add(hostPortField);

        toggleHostBtnOverview.addActionListener(e -> toggleHostServer());
        controls.add(toggleHostBtnOverview);

        ModernButton copyBtn = new ModernButton("Sao chép", VectorIcons.of(VectorIcons.Kind.COPY), ButtonVariant.SECONDARY);
        copyBtn.addActionListener(e -> copyHostCredentials());
        controls.add(copyBtn);

        ModernButton newPinBtn = new ModernButton("Đổi PIN", VectorIcons.of(VectorIcons.Kind.REFRESH), ButtonVariant.SECONDARY);
        newPinBtn.addActionListener(e -> {
            if (hostServer != null) {
                String pin = hostServer.regeneratePin();
                displayPinLabel.setText(NetworkUtils.formatPin(pin));
            }
        });
        controls.add(newPinBtn);

        card.add(controls, BorderLayout.SOUTH);
        return card;
    }

    private SurfaceCard buildClientConnectCard() {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 16));

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Điều khiển máy tính từ xa (Client)");
        title.setFont(UiTheme.FONT_SECTION);
        title.setForeground(UiTheme.TEXT_PRIMARY);
        title.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        JLabel hint = new JLabel("Nhập IP, cổng TCP và mã PIN của máy chủ để bắt đầu phiên");
        hint.setFont(UiTheme.FONT_SMALL);
        hint.setForeground(UiTheme.TEXT_SECONDARY);
        hint.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        top.add(title);
        top.add(Box.createVerticalStrut(4));
        top.add(hint);
        card.add(top, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(0, 0, 10, 12);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.weightx = 0.55;
        JLabel ipLbl = new JLabel("Địa chỉ IP máy chủ");
        ipLbl.setFont(UiTheme.FONT_SMALL);
        ipLbl.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(ipLbl, gbc);

        gbc.gridx = 1;
        gbc.weightx = 0.2;
        JLabel portLbl = new JLabel("Cổng TCP");
        portLbl.setFont(UiTheme.FONT_SMALL);
        portLbl.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(portLbl, gbc);

        gbc.gridx = 2;
        gbc.weightx = 0.25;
        gbc.insets = new Insets(0, 0, 10, 0);
        JLabel pinLbl = new JLabel("Mã PIN");
        pinLbl.setFont(UiTheme.FONT_SMALL);
        pinLbl.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(pinLbl, gbc);

        gbc.gridy = 1;
        gbc.gridx = 0;
        gbc.insets = new Insets(0, 0, 10, 12);
        form.add(targetIpField, gbc);

        gbc.gridx = 1;
        form.add(targetPortField, gbc);

        gbc.gridx = 2;
        gbc.insets = new Insets(0, 0, 10, 0);
        form.add(targetPinField, gbc);

        gbc.gridy = 2;
        gbc.gridx = 0;
        gbc.gridwidth = 3;
        gbc.insets = new Insets(2, 0, 0, 0);
        clientViewOnlyCheck.setOpaque(false);
        clientViewOnlyCheck.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(clientViewOnlyCheck, gbc);

        card.add(form, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        connectBtn.addActionListener(e -> initiateClientConnection());
        actions.add(connectBtn);

        ModernButton scanShortcutBtn = new ModernButton(
                "Tìm máy trong LAN", VectorIcons.of(VectorIcons.Kind.RADAR), ButtonVariant.SECONDARY);
        scanShortcutBtn.addActionListener(e -> {
            selectNav(VIEW_LAN);
            triggerLanScan();
        });
        actions.add(scanShortcutBtn);

        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private JPanel buildTelemetrySection() {
        JPanel wrap = new JPanel(new BorderLayout(0, 12));
        wrap.setOpaque(false);

        // 4 compact stat cards above 1 wide throughput chart (rhythm per design system)
        JPanel statsRow = new JPanel(new GridLayout(1, 4, 12, 0));
        statsRow.setOpaque(false);
        statsRow.add(createStatCard("Trạng thái phiên", statRoleValue, statRoleSub));
        statsRow.add(createStatCard("Tốc độ khung hình UDP", statFpsValue, statFpsSub));
        statsRow.add(createStatCard("Độ trễ mạng (Ping)", statRttValue, statRttSub));
        statsRow.add(createStatCard("Băng thông thời gian thực", statBwValue, statBwSub));

        wrap.add(statsRow, BorderLayout.NORTH);

        SurfaceCard chartCard = new SurfaceCard(new BorderLayout(), 12, 16);
        chartCard.add(throughputChart, BorderLayout.CENTER);
        wrap.add(chartCard, BorderLayout.CENTER);

        return wrap;
    }

    private SurfaceCard createStatCard(String labelText, JLabel bigValue, JLabel subText) {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 4), 12, 14);
        JLabel caption = new JLabel(labelText);
        caption.setFont(UiTheme.FONT_SMALL);
        caption.setForeground(UiTheme.TEXT_MUTED);

        bigValue.setFont(UiTheme.FONT_MONO_MEDIUM);
        bigValue.setForeground(UiTheme.TEXT_PRIMARY);

        subText.setFont(UiTheme.FONT_SMALL);
        subText.setForeground(UiTheme.TEXT_SECONDARY);

        card.add(caption, BorderLayout.NORTH);
        card.add(bigValue, BorderLayout.CENTER);
        card.add(subText, BorderLayout.SOUTH);
        return card;
    }

    private JPanel buildHostManagementView() {
        JPanel root = new JPanel(new BorderLayout(16, 16));
        root.setOpaque(false);

        JPanel header = new JPanel();
        header.setOpaque(false);
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Cấu hình Máy chủ & Tương tác phiên");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel sub = new JLabel("Quản lý quyền điều khiển, chất lượng nén JPEG/UDP và trao đổi tệp trực tiếp với máy điều khiển");
        sub.setFont(UiTheme.FONT_BODY);
        sub.setForeground(UiTheme.TEXT_SECONDARY);
        header.add(h1);
        header.add(Box.createVerticalStrut(4));
        header.add(sub);
        root.add(header, BorderLayout.NORTH);

        SurfaceCard configCard = new SurfaceCard(new BorderLayout(0, 16));
        JPanel settingsBox = new JPanel();
        settingsBox.setOpaque(false);
        settingsBox.setLayout(new BoxLayout(settingsBox, BoxLayout.Y_AXIS));

        JLabel secTitle = new JLabel("Bảo mật & Phân quyền truy cập");
        secTitle.setFont(UiTheme.FONT_SECTION);
        secTitle.setForeground(UiTheme.TEXT_PRIMARY);
        secTitle.setAlignmentX(LEFT_ALIGNMENT);
        settingsBox.add(secTitle);
        settingsBox.add(Box.createVerticalStrut(12));

        requirePinCheck.setOpaque(false);
        requirePinCheck.setAlignmentX(LEFT_ALIGNMENT);
        requirePinCheck.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.setRequirePin(requirePinCheck.isSelected());
            }
        });
        settingsBox.add(requirePinCheck);
        settingsBox.add(Box.createVerticalStrut(8));

        manualApprovalCheck.setOpaque(false);
        manualApprovalCheck.setAlignmentX(LEFT_ALIGNMENT);
        manualApprovalCheck.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.setAskManualApproval(manualApprovalCheck.isSelected());
            }
        });
        settingsBox.add(manualApprovalCheck);
        settingsBox.add(Box.createVerticalStrut(12));

        JPanel permRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        permRow.setOpaque(false);
        permRow.setAlignmentX(LEFT_ALIGNMENT);
        JLabel permLbl = new JLabel("Quyền của máy điều khiển:   ");
        permLbl.setForeground(UiTheme.TEXT_SECONDARY);
        permRow.add(permLbl);
        hostPermissionCombo.setPreferredSize(new Dimension(220, 32));
        hostPermissionCombo.addActionListener(e -> {
            if (hostServer != null) {
                PermissionMode selected = (PermissionMode) hostPermissionCombo.getSelectedItem();
                hostServer.setPermissionMode(selected);
            }
        });
        permRow.add(hostPermissionCombo);
        settingsBox.add(permRow);

        settingsBox.add(Box.createVerticalStrut(24));
        JLabel streamTitle = new JLabel("Tối ưu truyền hình ảnh UDP");
        streamTitle.setFont(UiTheme.FONT_SECTION);
        streamTitle.setForeground(UiTheme.TEXT_PRIMARY);
        streamTitle.setAlignmentX(LEFT_ALIGNMENT);
        settingsBox.add(streamTitle);
        settingsBox.add(Box.createVerticalStrut(12));

        dirtyTilesCheck.setOpaque(false);
        dirtyTilesCheck.setAlignmentX(LEFT_ALIGNMENT);
        dirtyTilesCheck.addActionListener(e -> applyHostStreamSettings());
        settingsBox.add(dirtyTilesCheck);
        settingsBox.add(Box.createVerticalStrut(12));

        JPanel qualityRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        qualityRow.setOpaque(false);
        qualityRow.setAlignmentX(LEFT_ALIGNMENT);
        JLabel qLbl = new JLabel("Chất lượng JPEG:   ");
        qLbl.setForeground(UiTheme.TEXT_SECONDARY);
        qualityRow.add(qLbl);
        hostQualityCombo.setPreferredSize(new Dimension(200, 32));
        hostQualityCombo.addActionListener(e -> applyHostStreamSettings());
        qualityRow.add(hostQualityCombo);
        qualityRow.add(Box.createHorizontalStrut(16));

        JLabel fpsLbl = new JLabel("Tốc độ gửi:   ");
        fpsLbl.setForeground(UiTheme.TEXT_SECONDARY);
        qualityRow.add(fpsLbl);
        hostFpsCombo.setPreferredSize(new Dimension(180, 32));
        hostFpsCombo.addActionListener(e -> applyHostStreamSettings());
        qualityRow.add(hostFpsCombo);
        settingsBox.add(qualityRow);

        configCard.add(settingsBox, BorderLayout.NORTH);

        JPanel bottomBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        bottomBtns.setOpaque(false);
        toggleHostBtnDetail.addActionListener(e -> toggleHostServer());
        bottomBtns.add(toggleHostBtnDetail);

        disconnectPeerBtn.setEnabled(false);
        disconnectPeerBtn.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.disconnectActiveClient("Máy chủ chủ động kết thúc phiên");
            }
        });
        bottomBtns.add(disconnectPeerBtn);

        configCard.add(bottomBtns, BorderLayout.SOUTH);

        root.add(configCard, BorderLayout.CENTER);
        hostCollabPanel.setPreferredSize(new Dimension(350, 0));
        root.add(hostCollabPanel, BorderLayout.EAST);

        return root;
    }

    private JPanel buildLanDiscoveryView() {
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setOpaque(false);

        JPanel topBar = new JPanel(new BorderLayout());
        topBar.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Khám phá máy chủ trong mạng LAN (UDP Broadcast)");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        lanScanStatusLabel.setFont(UiTheme.FONT_BODY);
        lanScanStatusLabel.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(lanScanStatusLabel);
        topBar.add(titles, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.setOpaque(false);
        ModernButton scanBtn = new ModernButton("Quét mạng LAN", VectorIcons.of(VectorIcons.Kind.RADAR), ButtonVariant.ACCENT);
        scanBtn.addActionListener(e -> triggerLanScan());
        actions.add(scanBtn);

        root.add(topBar, BorderLayout.NORTH);

        JTable table = new JTable(lanTableModel);
        styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        ModernButton useSelectedBtn = new ModernButton(
                "Chọn máy này để kết nối", VectorIcons.of(VectorIcons.Kind.CONNECT), ButtonVariant.PRIMARY);
        useSelectedBtn.addActionListener(e -> selectDiscoveredHost(table.getSelectedRow()));
        actions.add(useSelectedBtn);

        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    selectDiscoveredHost(table.getSelectedRow());
                }
            }
        });

        SurfaceCard tableCard = new SurfaceCard(new BorderLayout(), 12, 12);
        JScrollPane sp = new JScrollPane(table);
        sp.getViewport().setBackground(UiTheme.BG_CARD);
        sp.setBorder(BorderFactory.createEmptyBorder());
        tableCard.add(sp, BorderLayout.CENTER);
        root.add(tableCard, BorderLayout.CENTER);

        return root;
    }

    private JPanel buildAuditLogView() {
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setOpaque(false);

        JPanel topBar = new JPanel(new BorderLayout());
        topBar.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Nhật ký hoạt động mạng & Phiên điều khiển");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel sub = new JLabel("Ghi nhận đầy đủ sự kiện TCP/UDP, xác thực PIN, truyền tệp SHA-256 và xuất báo cáo CSV chuẩn UTF-8");
        sub.setFont(UiTheme.FONT_BODY);
        sub.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        topBar.add(titles, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.setOpaque(false);

        ModernButton openDownloadsBtn = new ModernButton(
                "Thư mục tệp nhận", VectorIcons.of(VectorIcons.Kind.FOLDER), ButtonVariant.SECONDARY);
        openDownloadsBtn.addActionListener(e -> openDownloadsFolder());
        actions.add(openDownloadsBtn);

        ModernButton exportCsvBtn = new ModernButton(
                "Xuất báo cáo CSV", VectorIcons.of(VectorIcons.Kind.LOG), ButtonVariant.ACCENT);
        exportCsvBtn.addActionListener(e -> exportAuditCsv());
        actions.add(exportCsvBtn);

        ModernButton clearBtn = new ModernButton("Xóa bảng", null, ButtonVariant.SECONDARY);
        clearBtn.addActionListener(e -> {
            auditLog.clear();
            logTableModel.setRowCount(0);
        });
        actions.add(clearBtn);

        topBar.add(actions, BorderLayout.EAST);
        root.add(topBar, BorderLayout.NORTH);

        JTable logTable = new JTable(logTableModel);
        styleTable(logTable);
        logTable.getColumnModel().getColumn(0).setPreferredWidth(90);
        logTable.getColumnModel().getColumn(0).setMaxWidth(110);
        logTable.getColumnModel().getColumn(1).setPreferredWidth(110);
        logTable.getColumnModel().getColumn(1).setMaxWidth(130);
        logTable.getColumnModel().getColumn(2).setPreferredWidth(180);
        logTable.getColumnModel().getColumn(2).setMaxWidth(230);

        SurfaceCard tableCard = new SurfaceCard(new BorderLayout(), 12, 12);
        JScrollPane sp = new JScrollPane(logTable);
        sp.getViewport().setBackground(UiTheme.BG_CARD);
        sp.setBorder(BorderFactory.createEmptyBorder());
        tableCard.add(sp, BorderLayout.CENTER);
        root.add(tableCard, BorderLayout.CENTER);

        return root;
    }

    private static void styleTable(JTable table) {
        table.setRowHeight(34);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setBackground(UiTheme.BG_CARD);
        table.setForeground(UiTheme.TEXT_PRIMARY);
        table.setGridColor(UiTheme.BORDER_SUBTLE);
        table.getTableHeader().setPreferredSize(new Dimension(0, 34));
        table.getTableHeader().setReorderingAllowed(false);
    }

    private void wireAuditLogSubscription() {
        for (AuditLogStore.LogEntry e : auditLog.snapshot()) {
            logTableModel.addRow(new Object[]{e.time(), e.category(), e.peer(), e.message()});
        }
        auditLog.addListener(entry -> SwingUtilities.invokeLater(() ->
                logTableModel.insertRow(0, new Object[]{entry.time(), entry.category(), entry.peer(), entry.message()})));
        auditLog.log("READY", NetworkUtils.getLocalHostName(), "Khởi động bảng điều khiển DeskAnywhere thành công");
    }

    private void toggleHostServer() {
        if (hostServer == null) {
            return;
        }
        if (hostServer.isRunning()) {
            hostServer.stop();
        } else {
            startHostServer();
        }
    }

    private void startHostServer() {
        if (hostServer == null) {
            return;
        }
        try {
            int port = Integer.parseInt(hostPortField.getText().trim());
            applyHostStreamSettings();
            hostServer.start(port);
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Cổng TCP không hợp lệ.", "Lỗi cấu hình", JOptionPane.WARNING_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Không thể mở cổng TCP: " + ex.getMessage(),
                    "Lỗi khởi động ServerSocket",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void updateHostStateUi(HostServer.State state, String detail) {
        switch (state) {
            case STOPPED -> {
                globalHostBadge.updateStatus("Máy chủ: Đã dừng", UiTheme.TEXT_MUTED);
                toggleHostBtnOverview.setText("Bật Server");
                toggleHostBtnOverview.setVariant(ButtonVariant.ACCENT);
                toggleHostBtnDetail.setText("Bật Máy chủ");
                toggleHostBtnDetail.setVariant(ButtonVariant.ACCENT);
                hostPortField.setEditable(true);
                disconnectPeerBtn.setEnabled(false);
                hostCollabPanel.setSessionActive(false);
            }
            case LISTENING -> {
                globalHostBadge.updateStatus("Đang chờ kết nối :" + hostServer.getListenPort(), UiTheme.STATUS_STANDBY);
                toggleHostBtnOverview.setText("Dừng Server");
                toggleHostBtnOverview.setVariant(ButtonVariant.DANGER);
                toggleHostBtnDetail.setText("Dừng Máy chủ");
                toggleHostBtnDetail.setVariant(ButtonVariant.DANGER);
                hostPortField.setEditable(false);
                disconnectPeerBtn.setEnabled(false);
                hostCollabPanel.setSessionActive(false);
            }
            case CONNECTED -> {
                globalHostBadge.updateStatus("Đang được điều khiển", UiTheme.STATUS_LIVE);
                disconnectPeerBtn.setEnabled(true);
                hostCollabPanel.setSessionActive(true);
                hostCollabPanel.appendSystemNotice("Đã kết nối với " + hostServer.getConnectedPeerName());
            }
        }
    }

    private void applyHostStreamSettings() {
        if (hostServer == null) {
            return;
        }
        int qIdx = hostQualityCombo.getSelectedIndex();
        int quality = switch (qIdx) {
            case 1 -> 82;
            case 2 -> 45;
            default -> 65;
        };
        int fIdx = hostFpsCombo.getSelectedIndex();
        int fps = switch (fIdx) {
            case 1 -> 30;
            case 2 -> 12;
            default -> 20;
        };
        hostServer.configureStreamer(quality, fps, dirtyTilesCheck.isSelected(), true);
    }

    private void prepareSingleMachineDemo() {
        if (hostServer != null && !hostServer.isRunning()) {
            startHostServer();
        }
        targetIpField.setText("127.0.0.1");
        targetPortField.setText(hostPortField.getText().trim());
        if (hostServer != null) {
            targetPinField.setText(hostServer.getSecurityPin());
        }
        clientViewOnlyCheck.setSelected(true);
        auditLog.log("DEMO", "127.0.0.1",
                "Đã bật Máy chủ và điền sẵn thông tin Localhost (bật sẵn Chỉ xem để tránh lặp con trỏ trên 1 máy; có thể đổi quyền bất cứ lúc nào)");
    }

    private void copyHostCredentials() {
        if (hostServer == null) {
            return;
        }
        String summary = "IP: " + displayIpLabel.getText()
                + " | Port: " + hostPortField.getText().trim()
                + " | PIN: " + hostServer.getSecurityPin();
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(summary), null);
        auditLog.log("COPY", "Clipboard", "Đã sao chép thông tin kết nối: " + summary);
    }

    private void triggerLanScan() {
        lanScanStatusLabel.setText("Đang phát gói UDP Broadcast cổng 9502 trong mạng nội bộ...");
        LanDiscoveryService.scanLanAsync(700, hosts -> SwingUtilities.invokeLater(() -> {
            discoveredHosts.clear();
            discoveredHosts.addAll(hosts);
            lanTableModel.setRowCount(0);
            for (HostInfo h : hosts) {
                lanTableModel.addRow(new Object[]{
                        h.hostName(),
                        h.endpointLabel(),
                        h.resolutionLabel(),
                        h.defaultPermission().getDisplayName(),
                        h.pinRequired() ? "Yêu cầu PIN" : "Mở",
                        h.latencyMs() + " ms"
                });
            }
            lanScanStatusLabel.setText("Tìm thấy " + hosts.size() + " máy chủ đang hoạt động trong mạng LAN");
        }));
    }

    private void selectDiscoveredHost(int row) {
        if (row < 0 || row >= discoveredHosts.size()) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một máy chủ trong danh sách.", "Chưa chọn máy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        HostInfo info = discoveredHosts.get(row);
        targetIpField.setText(info.ipAddress());
        targetPortField.setText(String.valueOf(info.tcpPort()));
        if (hostServer != null && hostServer.isRunning()
                && info.tcpPort() == hostServer.getListenPort()
                && (info.ipAddress().equals(displayIpLabel.getText()) || "127.0.0.1".equals(info.ipAddress()))) {
            targetPinField.setText(hostServer.getSecurityPin());
        }
        selectNav(VIEW_OVERVIEW);
        targetPinField.requestFocusInWindow();
    }

    private void initiateClientConnection() {
        if (activeClientSession != null && activeClientSession.isConnected()) {
            if (activeSessionFrame != null) {
                activeSessionFrame.toFront();
            }
            return;
        }

        String hostIp = targetIpField.getText().trim();
        String portStr = targetPortField.getText().trim();
        String pin = targetPinField.getText().trim();
        if (hostIp.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập địa chỉ IP máy chủ.", "Thiếu địa chỉ IP", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Cổng TCP phải là số nguyên hợp lệ.", "Sai cổng TCP", JOptionPane.WARNING_MESSAGE);
            return;
        }

        connectBtn.setEnabled(false);
        connectBtn.setText("Đang kết nối...");

        ClientSession[] holder = new ClientSession[1];
        ClientSession session = new ClientSession(
                auditLog,
                new ClientSession.SessionObserver() {
                    @Override
                    public void onConnected(String remoteHostName, String remoteIp, int tcpPort, int screenW, int screenH, PermissionMode grantedMode) {
                        SwingUtilities.invokeLater(() -> {
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Đang trong phiên");
                            activeClientSession = holder[0];
                            activeSessionFrame = new RemoteSessionFrame(holder[0], () -> {
                                activeClientSession = null;
                                activeSessionFrame = null;
                                connectBtn.setText("Kết nối điều khiển");
                                connectBtn.setEnabled(true);
                            });
                            // Auto-pause input if connecting to localhost in FULL_CONTROL so user doesn't get mouse feedback loop unexpectedly
                            if (("127.0.0.1".equals(remoteIp) || "localhost".equalsIgnoreCase(remoteIp) || remoteIp.equals(displayIpLabel.getText()))
                                    && hostServer != null && hostServer.isRunning() && tcpPort == hostServer.getListenPort()
                                    && grantedMode == PermissionMode.FULL_CONTROL) {
                                activeSessionFrame.setInputPaused(true);
                            }
                            activeSessionFrame.setVisible(true);
                        });
                    }

                    @Override
                    public void onConnectFailed(String reason) {
                        SwingUtilities.invokeLater(() -> {
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Kết nối điều khiển");
                            JOptionPane.showMessageDialog(DeskAnywhereFrame.this, reason, "Kết nối thất bại", JOptionPane.ERROR_MESSAGE);
                        });
                    }

                    @Override
                    public void onFrameUpdated(BufferedImage canvas) {
                        RemoteSessionFrame frame = activeSessionFrame;
                        if (frame != null) {
                            frame.onFrameArrived(canvas);
                        }
                    }

                    @Override
                    public void onPermissionChanged(PermissionMode newMode) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onPermissionUpdated(newMode);
                            }
                        });
                    }

                    @Override
                    public void onChatReceived(String sender, String message, long timestamp) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onChatArrived(sender, message, timestamp);
                            }
                        });
                    }

                    @Override
                    public void onClipboardReceived(String text) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onClipboardArrived(text);
                            }
                        });
                    }

                    @Override
                    public void onDisconnected(String reason) {
                        SwingUtilities.invokeLater(() -> {
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Kết nối điều khiển");
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onRemoteDisconnected(reason);
                                activeSessionFrame = null;
                            }
                            activeClientSession = null;
                        });
                    }
                },
                new FileTransferEngine.TransferObserver() {
                    @Override
                    public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onTransferStarted(fileName, totalBytes, outgoing);
                            }
                        });
                    }

                    @Override
                    public void onTransferProgress(int id, String fileName, long done, long total, boolean outgoing) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onTransferProgress(fileName, done, total, outgoing);
                            }
                        });
                    }

                    @Override
                    public void onTransferCompleted(int id, String fileName, Path savedPath, boolean verified, boolean outgoing, String note) {
                        auditLog.log("FILE_OK", holder[0].getRemoteEndpoint(), note);
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onTransferCompleted(fileName, verified, outgoing, note);
                            }
                        });
                    }

                    @Override
                    public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                        auditLog.log("FILE_ERR", holder[0].getRemoteEndpoint(), "Lỗi tệp " + fileName + ": " + reason);
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onTransferFailed(fileName, reason, outgoing);
                            }
                        });
                    }
                }
        );
        holder[0] = session;
        session.connectAsync(hostIp, port, pin, clientViewOnlyCheck.isSelected());
    }

    private void startTelemetryTimer() {
        telemetryTimer = new Timer(1000, e -> refreshTelemetry());
        telemetryTimer.start();
    }

    private void refreshTelemetry() {
        ClientSession client = this.activeClientSession;
        if (client != null && client.isConnected()) {
            StreamStats s = client.snapshotStats();
            statRoleValue.setText("Client đang điều khiển");
            statRoleSub.setText(client.getRemoteHostName() + " (" + client.getRemoteEndpoint() + ")");
            updateMetricLabels(s);
            if (activeSessionFrame != null) {
                activeSessionFrame.updateTelemetryHud(s);
            }
            return;
        }

        if (hostServer != null && hostServer.hasConnectedClient()) {
            StreamStats s = hostServer.snapshotStats();
            statRoleValue.setText("Server đang phát hình");
            statRoleSub.setText(hostServer.getConnectedPeerName());
            updateMetricLabels(s);
            return;
        }

        if (hostServer != null && hostServer.isRunning()) {
            statRoleValue.setText("Server đang lắng nghe");
            statRoleSub.setText("TCP :" + hostServer.getListenPort() + "  |  UDP LAN :9502");
        } else {
            statRoleValue.setText("Chờ kết nối");
            statRoleSub.setText("Sẵn sàng mở cổng hoặc kết nối");
        }
        statFpsValue.setText("0.0 FPS");
        statFpsSub.setText("0/64 ô cập nhật");
        statRttValue.setText("-- ms");
        statBwValue.setText("0.0 KB/s");
        throughputChart.pushSample(0.0, 0.0, 0.0, 0);
    }

    private void updateMetricLabels(StreamStats s) {
        statFpsValue.setText(String.format(Locale.ROOT, "%.1f FPS", s.fps()));
        statFpsSub.setText(s.activeTilesPerFrame() + "/64 ô cập nhật");
        statRttValue.setText(s.rttMs() > 0 ? String.format(Locale.ROOT, "%.1f ms", s.rttMs()) : "< 1.0 ms");
        statBwValue.setText(String.format(Locale.ROOT, "%.1f KB/s", s.throughputKbps()));
        statBwSub.setText("Tổng " + NetworkUtils.formatBytes(s.totalBytesTransferred()));
        throughputChart.pushSample(s.throughputKbps(), s.fps(), s.rttMs(), s.activeTilesPerFrame());
    }

    private void openDownloadsFolder() {
        try {
            Path dir = Path.of(System.getProperty("user.home", "."), "Downloads", "DeskAnywhere");
            Files.createDirectories(dir);
            Desktop.getDesktop().open(dir.toFile());
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Không thể mở thư mục: " + ex.getMessage());
        }
    }

    private void exportAuditCsv() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("DeskAnywhere_AuditLog.csv"));
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            Path out = chooser.getSelectedFile().toPath();
            try {
                auditLog.exportCsv(out);
                auditLog.log("EXPORT", "CSV", "Đã xuất báo cáo CSV: " + out);
                JOptionPane.showMessageDialog(this, "Đã xuất nhật ký ra tệp CSV:\n" + out, "Xuất CSV thành công", JOptionPane.INFORMATION_MESSAGE);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Lỗi ghi tệp CSV: " + ex.getMessage(), "Lỗi xuất CSV", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void shutdownAll() {
        if (telemetryTimer != null) {
            telemetryTimer.stop();
        }
        if (activeClientSession != null) {
            activeClientSession.disconnect();
        }
        if (hostServer != null) {
            hostServer.shutdown();
        }
    }

    /**
     * Sidebar navigation row: 36px height, aligned 20px icon column, subtle active surface step.
     */
    private static final class NavRow extends JPanel {
        final String viewKey;
        private final JLabel titleLabel;
        private boolean active;
        private boolean hovered;

        NavRow(String title, Icon icon, Runnable onClick, String viewKey) {
            this.viewKey = viewKey;
            setOpaque(false);
            setLayout(new BorderLayout(10, 0));
            setPreferredSize(new Dimension(216, 36));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
            setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            JLabel iconHolder = new JLabel(icon);
            iconHolder.setPreferredSize(new Dimension(18, 18));
            iconHolder.setHorizontalAlignment(SwingConstants.CENTER);

            titleLabel = new JLabel(title);
            titleLabel.setFont(UiTheme.FONT_BODY);
            titleLabel.setForeground(UiTheme.TEXT_SECONDARY);

            add(iconHolder, BorderLayout.WEST);
            add(titleLabel, BorderLayout.CENTER);

            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hovered = false;
                    repaint();
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    onClick.run();
                }
            });
        }

        void setActive(boolean active) {
            this.active = active;
            titleLabel.setFont(active ? UiTheme.FONT_BODY_MEDIUM : UiTheme.FONT_BODY);
            titleLabel.setForeground(active ? UiTheme.TEXT_PRIMARY : UiTheme.TEXT_SECONDARY);
            setForeground(active ? UiTheme.TEXT_PRIMARY : UiTheme.TEXT_SECONDARY);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (active || hovered) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    UiTheme.enableAntialiasing(g2);
                    int w = getWidth();
                    int h = getHeight();
                    g2.setColor(active ? UiTheme.BG_ELEVATED : new Color(28, 31, 37));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 8, 8);
                    if (active) {
                        g2.setColor(UiTheme.BORDER_HAIRLINE);
                        g2.drawRoundRect(0, 0, w - 1, h - 1, 8, 8);
                        g2.setColor(UiTheme.ACCENT);
                        g2.fillRoundRect(0, 9, 3, h - 18, 3, 3);
                    }
                } finally {
                    g2.dispose();
                }
            }
            super.paintComponent(g);
        }
    }
}
