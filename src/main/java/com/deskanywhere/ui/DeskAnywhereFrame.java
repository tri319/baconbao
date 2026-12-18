package com.deskanywhere.ui;

import com.deskanywhere.client.ClientSession;
import com.deskanywhere.db.DatabaseConfig;
import com.deskanywhere.db.SqlDatabaseManager;
import com.deskanywhere.host.HostServer;
import com.deskanywhere.model.HostInfo;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.network.FileTransferEngine;
import com.deskanywhere.network.InternetTunnelService;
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
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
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
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;

/**
 * User-friendly, streamlined DeskAnywhere Main Window.
 * Features 4 clear tabs (Remote Control, Mobile QR, Nearby Computers, Settings & History),
 * auto-starts ready-to-connect credentials on launch, and silently logs all 3NF relational data
 * to Microsoft SQL Server in the background.
 */
public final class DeskAnywhereFrame extends JFrame {

    public static final String VIEW_OVERVIEW = "OVERVIEW";
    public static final String VIEW_MOBILE = "MOBILE";
    public static final String VIEW_LAN = "LAN";
    public static final String VIEW_SETTINGS = "SETTINGS";

    private final AuditLogStore auditLog = new AuditLogStore();
    private final SqlDatabaseManager dbManager = new SqlDatabaseManager(DatabaseConfig.load());
    private final CardLayout contentCards = new CardLayout();
    private final JPanel contentContainer = new JPanel(contentCards);
    private final List<NavRow> navRows = new ArrayList<>();

    // Host server & friendly controls
    private HostServer hostServer;
    private final StatusBadge globalHostBadge = new StatusBadge("Đang khởi tạo...", UiTheme.STATUS_STANDBY);
    private final StatusBadge cardHostBadge = new StatusBadge("Đang tắt", UiTheme.TEXT_MUTED);
    private final JLabel displayIpLabel = new JLabel();
    private final JLabel displayPinLabel = new JLabel();
    private final ModernTextField internetDomainField = new ModernTextField(
            "", "Nhấn \"Bật xuyên mạng\" nếu 2 máy khác Wi-Fi", 20, UiTheme.FONT_MONO);
    private final ModernButton toggleInternetBtn = new ModernButton(
            "Bật xuyên mạng", VectorIcons.of(VectorIcons.Kind.GLOBE), ButtonVariant.ACCENT);
    private final ModernTextField hostPortField = new ModernTextField(
            String.valueOf(HostServer.DEFAULT_TCP_PORT), "9500", 5, UiTheme.FONT_MONO);
    private final ModernButton toggleHostBtnOverview = new ModernButton(
            "Bật kết nối", VectorIcons.of(VectorIcons.Kind.SERVER), ButtonVariant.PRIMARY);
    private final ModernButton copyHostBtn = new ModernButton(
            "Sao chép", VectorIcons.of(VectorIcons.Kind.COPY), ButtonVariant.SECONDARY);
    private final ModernButton disconnectPeerBtn = new ModernButton(
            "Ngắt đối tác hiện tại", VectorIcons.of(VectorIcons.Kind.DISCONNECT), ButtonVariant.DANGER);

    private final JComboBox<PermissionMode> hostPermissionCombo = new JComboBox<>(PermissionMode.values());
    private final JCheckBox requirePinCheck = new JCheckBox("Yêu cầu nhập mật khẩu PIN 6 số khi kết nối", true);
    private final JCheckBox manualApprovalCheck = new JCheckBox("Hiện bảng hỏi đồng ý trên màn hình trước khi cho điều khiển", false);
    private final JCheckBox dirtyTilesCheck = new JCheckBox("Tự động tiết kiệm mạng (chỉ truyền vùng hình ảnh thay đổi)", true);
    private final JComboBox<String> hostQualityCombo = new JComboBox<>(new String[]{
            "Cân bằng — Mượt & rõ nét (Khuyên dùng)",
            "Chất lượng cao — Rõ từng chữ nhỏ",
            "Tốc độ cao — Cho mạng Wi-Fi yếu"
    });
    private final JComboBox<String> hostFpsCombo = new JComboBox<>(new String[]{
            "36 hình/giây (Mượt — Khuyên dùng)",
            "60 hình/giây (Siêu mượt LAN)",
            "20 hình/giây (Tiết kiệm mạng)"
    });
    private CollaborationDrawerPanel hostCollabPanel;
    private MobileQrPanel mobileQrPanel;

    // Client connection controls
    private final ModernTextField targetIpField = new ModernTextField("", "Ví dụ: 192.168.1.15", 14, UiTheme.FONT_MONO);
    private final ModernTextField targetPortField = new ModernTextField(
            String.valueOf(HostServer.DEFAULT_TCP_PORT), "9500", 5, UiTheme.FONT_MONO);
    private final ModernTextField targetPinField = new ModernTextField("", "Nhập 6 số PIN", 9, UiTheme.FONT_MONO);
    private final JCheckBox clientViewOnlyCheck = new JCheckBox("Chỉ xem màn hình đối tác (không điều khiển chuột, phím)", false);
    private final ModernButton quickPasteBtn = new ModernButton(
            "Dán nhanh IP & PIN", VectorIcons.of(VectorIcons.Kind.PASTE), ButtonVariant.SECONDARY);
    private final ModernButton connectBtn = new ModernButton(
            "Kết nối ngay", VectorIcons.of(VectorIcons.Kind.CONNECT), ButtonVariant.PRIMARY);
    private boolean parsingPasteInProgress = false;

    private ClientSession activeClientSession;
    private RemoteSessionFrame activeSessionFrame;

    // Friendly summary metrics + chart
    private final JLabel statSessionLabel = new JLabel("Sẵn sàng kết nối");
    private final JLabel statSpeedLabel = new JLabel("0 KB/s  •  0 FPS");
    private final ThroughputChartPanel throughputChart = new ThroughputChartPanel();

    // Nearby LAN computers table
    private final List<HostInfo> discoveredHosts = new ArrayList<>();
    private final DefaultTableModel lanTableModel = new DefaultTableModel(
            new Object[]{"Tên máy tính", "Địa chỉ IP : Cổng", "Kích thước màn hình", "Chế độ cho phép", "Tốc độ phản hồi"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JLabel lanScanStatusLabel = new JLabel("Tự động tìm các máy tính đang mở DeskAnywhere trong cùng mạng Wi-Fi / LAN");

    // Activity History table
    private final DefaultTableModel logTableModel = new DefaultTableModel(
            new Object[]{"Thời gian", "Sự kiện", "Thiết bị đối tác", "Nội dung chi tiết"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private Timer telemetryTimer;

    public DeskAnywhereFrame() {
        this(true);
    }

    public DeskAnywhereFrame(boolean autoStartDefaultListener) {
        super("DeskAnywhere — Điều khiển máy tính từ xa dễ dàng");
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

        // Auto-start ready-to-connect Server listener smoothly so IP, PIN & Mobile QR work immediately
        if (autoStartDefaultListener) {
            SwingUtilities.invokeLater(this::tryAutoStartDefaultListener);
        }

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownAll();
            }
        });
    }

    private void tryAutoStartDefaultListener() {
        if (hostServer == null || hostServer.isRunning()) {
            return;
        }
        try {
            applyHostStreamSettings();
            hostServer.start(HostServer.DEFAULT_TCP_PORT);
        } catch (IOException ignored) {
            // Port 9500 already in use (e.g., second demo window on the same PC) — stay in client-ready mode quietly
            updateHostStateUi(HostServer.State.STOPPED, "Đã tắt");
        }
    }

    public void autoStartHost(int port) {
        hostPortField.setText(String.valueOf(port));
        if (hostServer != null && !hostServer.isRunning()) {
            startHostServer();
        }
    }

    public void showView(String viewKey) {
        selectNav(viewKey);
    }

    private void initBackend() {
        List<String> localIps = NetworkUtils.discoverLocalIpv4Addresses();
        displayIpLabel.setText(localIps.get(0));
        targetIpField.setText(localIps.get(0));

        Path defaultDownloads = Path.of(System.getProperty("user.home", "."), "Downloads", "DeskAnywhere");
        hostCollabPanel = new CollaborationDrawerPanel(
                "Trò chuyện & Gửi tệp tin",
                msg -> {
                    if (hostServer != null && hostServer.hasAnyRemoteController()) {
                        hostServer.sendChat(msg);
                        hostCollabPanel.appendChatMessage("Bạn", msg, System.currentTimeMillis(), true);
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
                        hostCollabPanel.appendSystemNotice("Đã gửi nội dung vừa Copy sang máy đối tác");
                    }
                },
                defaultDownloads
        );

        try {
            hostServer = new HostServer(
                    auditLog,
                    dbManager,
                    new HostServer.HostObserver() {
                        @Override
                        public void onStateChanged(HostServer.State state, String detail) {
                            SwingUtilities.invokeLater(() -> {
                                updateHostStateUi(state, detail);
                                if (mobileQrPanel != null) {
                                    mobileQrPanel.refreshQrAndState();
                                }
                            });
                        }

                        @Override
                        public void onChatReceived(String sender, String message, long timestamp) {
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendChatMessage(sender, message, timestamp, false));
                        }

                        @Override
                        public void onClipboardReceived(String text) {
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendSystemNotice("Đã nhận nội dung Copy mới (" + text.length() + " ký tự)"));
                        }

                        @Override
                        public void onMobileStateChanged(boolean connected, String mobileDescription) {
                            SwingUtilities.invokeLater(() -> {
                                if (mobileQrPanel != null) {
                                    mobileQrPanel.refreshQrAndState();
                                }
                                hostCollabPanel.setSessionActive(hostServer.hasAnyRemoteController());
                                disconnectPeerBtn.setEnabled(hostServer.hasAnyRemoteController());
                                if (connected) {
                                    globalHostBadge.updateStatus("Điện thoại đang kết nối", UiTheme.STATUS_LIVE);
                                    cardHostBadge.updateStatus("Điện thoại đang điều khiển", UiTheme.STATUS_LIVE);
                                    hostCollabPanel.appendSystemNotice("Điện thoại đã kết nối: " + mobileDescription);
                                } else if (hostServer.isRunning() && !hostServer.hasConnectedClient()) {
                                    globalHostBadge.updateStatus("Sẵn sàng kết nối", UiTheme.STATUS_LIVE);
                                    cardHostBadge.updateStatus("Sẵn sàng nhận kết nối", UiTheme.STATUS_LIVE);
                                }
                            });
                        }
                    },
                    new FileTransferEngine.TransferObserver() {
                        @Override
                        public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                            auditLog.log("Tệp tin", hostServer.getConnectedPeerName(),
                                    (outgoing ? "Đang gửi: " : "Đang nhận: ") + fileName + " (" + NetworkUtils.formatBytes(totalBytes) + ")");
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
                            auditLog.log("Hoàn tất tệp", hostServer.getConnectedPeerName(), note);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.completeTransfer(note, verified));
                        }

                        @Override
                        public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                            auditLog.log("Lỗi tệp", hostServer.getConnectedPeerName(), "Lỗi " + fileName + ": " + reason);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.completeTransfer("Lỗi: " + reason, false));
                        }
                    }
            );

            hostServer.setApprovalHandler(this::promptHostApprovalOnEdt);
            displayPinLabel.setText(NetworkUtils.formatPin(hostServer.getSecurityPin()));
        } catch (AWTException ex) {
            auditLog.log("Lỗi hệ thống", "Robot", "Không thể khởi tạo điều khiển chuột/phím: " + ex.getMessage());
        }

        mobileQrPanel = new MobileQrPanel(hostServer, this::startHostServer, this::toggleInternetTunnel);
        internetDomainField.setEditable(false);

        // Silently connect and persist all 3NF records into local Microsoft SQL Server in the background
        Thread dbInitThread = new Thread(() -> {
            boolean ok = dbManager.connectAndInitializeSchema(null);
            if (ok && hostServer != null) {
                hostServer.refreshLocalHostRegistrationInDb();
            }
        }, "DeskAnywhere-SQL3NF-SilentInit");
        dbInitThread.setDaemon(true);
        dbInitThread.start();
    }

    private HostServer.ApprovalResult promptHostApprovalOnEdt(String clientName, String clientIp, PermissionMode requested) {
        CompletableFuture<HostServer.ApprovalResult> future = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            Object[] options = {"Đồng ý (Toàn quyền)", "Chỉ cho phép Xem", "Từ chối"};
            int choice = JOptionPane.showOptionDialog(
                    this,
                    "Thiết bị \"" + clientName + "\" (" + clientIp + ") muốn kết nối vào máy tính của bạn.\n"
                            + "Chế độ yêu cầu: " + requested.getDisplayName(),
                    "Yêu cầu điều khiển từ xa",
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
                future.complete(new HostServer.ApprovalResult(false, PermissionMode.VIEW_ONLY, "Người dùng đã từ chối kết nối"));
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
        contentContainer.setBorder(BorderFactory.createEmptyBorder(24, 26, 24, 26));
        contentContainer.add(buildOverviewView(), VIEW_OVERVIEW);
        contentContainer.add(mobileQrPanel, VIEW_MOBILE);
        contentContainer.add(buildLanDiscoveryView(), VIEW_LAN);
        contentContainer.add(buildSettingsAndHistoryView(), VIEW_SETTINGS);

        add(contentContainer, BorderLayout.CENTER);
        selectNav(VIEW_OVERVIEW);
    }

    private JPanel buildSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setPreferredSize(new Dimension(244, 0));
        sidebar.setBackground(UiTheme.BG_SIDEBAR);
        sidebar.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, UiTheme.BORDER_SUBTLE));

        JPanel topBox = new JPanel();
        topBox.setOpaque(false);
        topBox.setLayout(new BoxLayout(topBox, BoxLayout.Y_AXIS));
        topBox.setBorder(BorderFactory.createEmptyBorder(24, 16, 16, 16));

        JLabel brandTitle = new JLabel("DeskAnywhere");
        brandTitle.setFont(UiTheme.FONT_TITLE);
        brandTitle.setForeground(UiTheme.ACCENT);
        brandTitle.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        brandTitle.setAlignmentX(LEFT_ALIGNMENT);

        JLabel brandSub = new JLabel("Điều khiển máy tính từ xa");
        brandSub.setFont(UiTheme.FONT_SMALL);
        brandSub.setForeground(UiTheme.TEXT_MUTED);
        brandSub.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        brandSub.setAlignmentX(LEFT_ALIGNMENT);

        topBox.add(brandTitle);
        topBox.add(Box.createVerticalStrut(4));
        topBox.add(brandSub);
        topBox.add(Box.createVerticalStrut(26));

        addNavItem(topBox, "Điều khiển từ xa", VectorIcons.Kind.OVERVIEW, VIEW_OVERVIEW);
        topBox.add(Box.createVerticalStrut(6));
        addNavItem(topBox, "Kết nối Điện thoại", VectorIcons.Kind.PHONE, VIEW_MOBILE);
        topBox.add(Box.createVerticalStrut(6));
        addNavItem(topBox, "Máy tính quanh đây", VectorIcons.Kind.RADAR, VIEW_LAN);
        topBox.add(Box.createVerticalStrut(6));
        addNavItem(topBox, "Cài đặt & Nhật ký", VectorIcons.Kind.LOG, VIEW_SETTINGS);

        sidebar.add(topBox, BorderLayout.NORTH);

        JPanel footer = new JPanel();
        footer.setOpaque(false);
        footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(16, 16, 18, 16)
        ));

        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        JLabel hostMeta = new JLabel("Tên máy: " + NetworkUtils.getLocalHostName());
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

    private void addNavItem(JPanel parent, String title, VectorIcons.Kind iconKind, String viewKey) {
        NavRow row = new NavRow(title, iconKind, () -> selectNav(viewKey), viewKey);
        row.setAlignmentX(LEFT_ALIGNMENT);
        navRows.add(row);
        parent.add(row);
    }

    private void selectNav(String viewKey) {
        for (NavRow r : navRows) {
            r.setActive(r.viewKey.equals(viewKey));
        }
        if (VIEW_MOBILE.equals(viewKey) && mobileQrPanel != null) {
            mobileQrPanel.refreshQrAndState();
        } else if (VIEW_LAN.equals(viewKey)) {
            triggerLanScan();
        }
        contentCards.show(contentContainer, viewKey);
    }

    private JPanel buildOverviewView() {
        JPanel root = new JPanel(new BorderLayout(0, 18));
        root.setOpaque(false);

        // Friendly welcoming header
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));

        JLabel h1 = new JLabel("Sẵn sàng hỗ trợ & điều khiển từ xa");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel sub = new JLabel("Gửi IP và mật khẩu PIN bên trái cho bạn bè, hoặc nhập thông tin máy đối tác ở khung bên phải");
        sub.setFont(UiTheme.FONT_BODY);
        sub.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        ModernButton mobileQrQuickBtn = new ModernButton(
                "Quét QR Điện thoại", VectorIcons.of(VectorIcons.Kind.PHONE), ButtonVariant.ACCENT);
        mobileQrQuickBtn.addActionListener(e -> {
            if (hostServer != null && !hostServer.isRunning()) {
                startHostServer();
            }
            selectNav(VIEW_MOBILE);
        });

        ModernButton quickSelfTestBtn = new ModernButton(
                "Chạy thử trên 1 máy", VectorIcons.of(VectorIcons.Kind.PLAY), ButtonVariant.SECONDARY);
        quickSelfTestBtn.addActionListener(e -> prepareSingleMachineDemo());

        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        headerRight.setOpaque(false);
        headerRight.add(mobileQrQuickBtn);
        headerRight.add(quickSelfTestBtn);
        header.add(headerRight, BorderLayout.EAST);

        root.add(header, BorderLayout.NORTH);

        JPanel centerBody = new JPanel(new BorderLayout(0, 18));
        centerBody.setOpaque(false);

        JPanel dualCards = new JPanel(new GridLayout(1, 2, 18, 0));
        dualCards.setOpaque(false);
        dualCards.add(buildHostIdentityCard());
        dualCards.add(buildClientConnectCard());

        centerBody.add(dualCards, BorderLayout.NORTH);
        centerBody.add(buildCompactTelemetryCard(), BorderLayout.CENTER);

        root.add(centerBody, BorderLayout.CENTER);
        return root;
    }

    private SurfaceCard buildHostIdentityCard() {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 16), 14, 22);

        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);
        JPanel titleCol = new JPanel();
        titleCol.setOpaque(false);
        titleCol.setLayout(new BoxLayout(titleCol, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Cho phép điều khiển máy này");
        title.setFont(UiTheme.FONT_SECTION);
        title.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel hint = new JLabel("Thông tin kết nối của máy tính bạn");
        hint.setFont(UiTheme.FONT_SMALL);
        hint.setForeground(UiTheme.TEXT_SECONDARY);
        titleCol.add(title);
        titleCol.add(Box.createVerticalStrut(3));
        titleCol.add(hint);
        top.add(titleCol, BorderLayout.CENTER);
        top.add(cardHostBadge, BorderLayout.EAST);
        card.add(top, BorderLayout.NORTH);

        // Clean IP & PIN display box
        JPanel midStack = new JPanel();
        midStack.setOpaque(false);
        midStack.setLayout(new BoxLayout(midStack, BoxLayout.Y_AXIS));

        SurfaceCard credBox = new SurfaceCard(new GridBagLayout(), 10, 16);
        credBox.setSurfaceColors(UiTheme.BG_INPUT, UiTheme.BORDER_SUBTLE);
        credBox.setAlignmentX(LEFT_ALIGNMENT);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(2, 4, 4, 16);
        gbc.anchor = GridBagConstraints.WEST;

        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.weightx = 0.58;
        JLabel ipCaption = new JLabel("Địa chỉ IP của bạn");
        ipCaption.setFont(UiTheme.FONT_SMALL);
        ipCaption.setForeground(UiTheme.TEXT_MUTED);
        credBox.add(ipCaption, gbc);

        gbc.gridx = 1;
        gbc.weightx = 0.42;
        JLabel pinCaption = new JLabel("Mật khẩu (PIN)");
        pinCaption.setFont(UiTheme.FONT_SMALL);
        pinCaption.setForeground(UiTheme.TEXT_MUTED);
        credBox.add(pinCaption, gbc);

        gbc.gridx = 0;
        gbc.gridy = 1;
        displayIpLabel.setFont(UiTheme.FONT_MONO_DISPLAY);
        displayIpLabel.setForeground(UiTheme.TEXT_PRIMARY);
        credBox.add(displayIpLabel, gbc);

        gbc.gridx = 1;
        displayPinLabel.setFont(UiTheme.FONT_MONO_DISPLAY);
        displayPinLabel.setForeground(UiTheme.ACCENT);
        credBox.add(displayPinLabel, gbc);

        midStack.add(credBox);
        midStack.add(Box.createVerticalStrut(10));

        // Cross-network Internet address row (for 2 machines on 2 different networks / AP-isolated Wi-Fi)
        JPanel internetRow = new JPanel(new BorderLayout(8, 0));
        internetRow.setOpaque(false);
        internetRow.setAlignmentX(LEFT_ALIGNMENT);
        internetDomainField.setPreferredSize(new Dimension(220, 38));
        internetRow.add(internetDomainField, BorderLayout.CENTER);
        toggleInternetBtn.addActionListener(e -> toggleInternetTunnel());
        internetRow.add(toggleInternetBtn, BorderLayout.EAST);
        midStack.add(internetRow);
        midStack.add(Box.createVerticalStrut(10));

        // Inline friendly permission selector right inside the Host card
        JPanel permLine = new JPanel(new BorderLayout(10, 0));
        permLine.setOpaque(false);
        permLine.setAlignmentX(LEFT_ALIGNMENT);
        JLabel permCaption = new JLabel("Quyền cho phép:");
        permCaption.setFont(UiTheme.FONT_BODY);
        permCaption.setForeground(UiTheme.TEXT_SECONDARY);
        permLine.add(permCaption, BorderLayout.WEST);

        UiTheme.styleComboBox(hostPermissionCombo, UiTheme.FONT_BODY);
        hostPermissionCombo.setPreferredSize(new Dimension(220, 38));
        hostPermissionCombo.addActionListener(e -> {
            if (hostServer != null) {
                PermissionMode selected = (PermissionMode) hostPermissionCombo.getSelectedItem();
                hostServer.setPermissionMode(selected);
            }
        });
        permLine.add(hostPermissionCombo, BorderLayout.CENTER);
        midStack.add(permLine);

        card.add(midStack, BorderLayout.CENTER);

        // Action row
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        controls.setOpaque(false);

        copyHostBtn.addActionListener(e -> copyHostCredentials());
        controls.add(copyHostBtn);

        ModernButton newPinBtn = new ModernButton("Đổi PIN", VectorIcons.of(VectorIcons.Kind.REFRESH), ButtonVariant.SECONDARY);
        newPinBtn.addActionListener(e -> {
            if (hostServer != null) {
                String pin = hostServer.regeneratePin();
                displayPinLabel.setText(NetworkUtils.formatPin(pin));
                if (mobileQrPanel != null) {
                    mobileQrPanel.refreshQrAndState();
                }
            }
        });
        controls.add(newPinBtn);

        toggleHostBtnOverview.addActionListener(e -> toggleHostServer());
        controls.add(toggleHostBtnOverview);

        card.add(controls, BorderLayout.SOUTH);
        return card;
    }

    private SurfaceCard buildClientConnectCard() {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 16), 14, 22);

        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Điều khiển máy tính khác");
        title.setFont(UiTheme.FONT_SECTION);
        title.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel hint = new JLabel("Nhập địa chỉ & PIN hoặc bấm Dán nhanh");
        hint.setFont(UiTheme.FONT_SMALL);
        hint.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(title);
        titles.add(Box.createVerticalStrut(3));
        titles.add(hint);
        top.add(titles, BorderLayout.CENTER);

        ModernButton pickLanBtn = new ModernButton("Tìm quanh đây", VectorIcons.of(VectorIcons.Kind.RADAR), ButtonVariant.SECONDARY);
        pickLanBtn.addActionListener(e -> selectNav(VIEW_LAN));
        top.add(pickLanBtn, BorderLayout.EAST);

        card.add(top, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.weightx = 0.54;
        gbc.insets = new Insets(0, 0, 6, 10);
        JLabel ipLbl = new JLabel("IP LAN hoặc Mã xuyên mạng");
        ipLbl.setFont(UiTheme.FONT_SMALL);
        ipLbl.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(ipLbl, gbc);

        gbc.gridx = 1;
        gbc.weightx = 0.20;
        JLabel portLbl = new JLabel("Cổng");
        portLbl.setFont(UiTheme.FONT_SMALL);
        portLbl.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(portLbl, gbc);

        gbc.gridx = 2;
        gbc.weightx = 0.26;
        gbc.insets = new Insets(0, 0, 6, 0);
        JLabel pinLbl = new JLabel("Mật khẩu PIN");
        pinLbl.setFont(UiTheme.FONT_SMALL);
        pinLbl.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(pinLbl, gbc);

        gbc.gridy = 1;
        gbc.gridx = 0;
        gbc.insets = new Insets(0, 0, 14, 10);
        installAutoSplitPasteListener();
        form.add(targetIpField, gbc);

        gbc.gridx = 1;
        form.add(targetPortField, gbc);

        gbc.gridx = 2;
        gbc.insets = new Insets(0, 0, 14, 0);
        targetPinField.addActionListener(e -> initiateClientConnection());
        form.add(targetPinField, gbc);

        gbc.gridy = 2;
        gbc.gridx = 0;
        gbc.gridwidth = 3;
        gbc.insets = new Insets(2, 0, 0, 0);
        UiTheme.styleCheckBox(clientViewOnlyCheck);
        clientViewOnlyCheck.setForeground(UiTheme.TEXT_SECONDARY);
        form.add(clientViewOnlyCheck, gbc);

        card.add(form, BorderLayout.CENTER);

        JPanel actions = new JPanel(new BorderLayout(10, 0));
        actions.setOpaque(false);
        quickPasteBtn.setToolTipText("Tự động tách và điền Địa chỉ IP / Mã xuyên mạng, Cổng và Mật khẩu PIN từ nội dung bạn vừa Copy");
        quickPasteBtn.addActionListener(e -> pasteCredentialsFromClipboard());
        actions.add(quickPasteBtn, BorderLayout.WEST);

        connectBtn.addActionListener(e -> initiateClientConnection());
        actions.add(connectBtn, BorderLayout.CENTER);

        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private SurfaceCard buildCompactTelemetryCard() {
        SurfaceCard chartCard = new SurfaceCard(new BorderLayout(0, 10), 14, 18);

        JPanel summaryBar = new JPanel(new BorderLayout());
        summaryBar.setOpaque(false);
        statSessionLabel.setFont(UiTheme.FONT_BODY_MEDIUM);
        statSessionLabel.setForeground(UiTheme.TEXT_PRIMARY);
        statSpeedLabel.setFont(UiTheme.FONT_MONO);
        statSpeedLabel.setForeground(UiTheme.ACCENT);

        summaryBar.add(statSessionLabel, BorderLayout.WEST);
        summaryBar.add(statSpeedLabel, BorderLayout.EAST);

        chartCard.add(summaryBar, BorderLayout.NORTH);
        chartCard.add(throughputChart, BorderLayout.CENTER);
        return chartCard;
    }

    private JPanel buildLanDiscoveryView() {
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setOpaque(false);

        JPanel topBar = new JPanel(new BorderLayout(12, 0));
        topBar.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Các máy tính đang mở quanh đây (Chung Wi-Fi / LAN)");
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
        ModernButton scanBtn = new ModernButton("Quét lại ngay", VectorIcons.of(VectorIcons.Kind.REFRESH), ButtonVariant.SECONDARY);
        scanBtn.addActionListener(e -> triggerLanScan());
        actions.add(scanBtn);

        JTable table = new JTable(lanTableModel);
        UiTheme.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        ModernButton useSelectedBtn = new ModernButton(
                "Chọn & Kết nối máy này", VectorIcons.of(VectorIcons.Kind.CONNECT), ButtonVariant.PRIMARY);
        useSelectedBtn.addActionListener(e -> selectDiscoveredHost(table.getSelectedRow()));
        actions.add(useSelectedBtn);
        topBar.add(actions, BorderLayout.EAST);

        root.add(topBar, BorderLayout.NORTH);

        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    selectDiscoveredHost(table.getSelectedRow());
                }
            }
        });

        SurfaceCard tableCard = new SurfaceCard(new BorderLayout(), 14, 12);
        JScrollPane sp = new JScrollPane(table);
        sp.getViewport().setBackground(Color.WHITE);
        sp.setBorder(BorderFactory.createEmptyBorder());
        tableCard.add(sp, BorderLayout.CENTER);
        root.add(tableCard, BorderLayout.CENTER);

        return root;
    }

    private JPanel buildSettingsAndHistoryView() {
        JPanel root = new JPanel(new BorderLayout(18, 16));
        root.setOpaque(false);

        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Cài đặt nâng cao, Trò chuyện & Lịch sử kết nối");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel sub = new JLabel("Tùy chỉnh bảo mật, chất lượng hình ảnh, nhắn tin với đối tác và xuất lịch sử ra Excel");
        sub.setFont(UiTheme.FONT_BODY);
        sub.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        JPanel topActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        topActions.setOpaque(false);
        ModernButton openDownloadsBtn = new ModernButton(
                "Mở thư mục tệp đã nhận", VectorIcons.of(VectorIcons.Kind.FOLDER), ButtonVariant.SECONDARY);
        openDownloadsBtn.addActionListener(e -> openDownloadsFolder());
        topActions.add(openDownloadsBtn);

        ModernButton exportCsvBtn = new ModernButton(
                "Xuất lịch sử Excel (.csv)", VectorIcons.of(VectorIcons.Kind.LOG), ButtonVariant.PRIMARY);
        exportCsvBtn.addActionListener(e -> exportAuditCsv());
        topActions.add(exportCsvBtn);

        header.add(topActions, BorderLayout.EAST);
        root.add(header, BorderLayout.NORTH);

        // Left column: Settings card on top + Activity History table below
        JPanel leftCol = new JPanel(new BorderLayout(0, 16));
        leftCol.setOpaque(false);

        SurfaceCard settingsCard = new SurfaceCard(new BorderLayout(0, 12), 14, 18);
        JPanel settingsBox = new JPanel();
        settingsBox.setOpaque(false);
        settingsBox.setLayout(new BoxLayout(settingsBox, BoxLayout.Y_AXIS));

        UiTheme.styleCheckBox(requirePinCheck);
        requirePinCheck.setAlignmentX(LEFT_ALIGNMENT);
        requirePinCheck.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.setRequirePin(requirePinCheck.isSelected());
            }
        });
        settingsBox.add(requirePinCheck);
        settingsBox.add(Box.createVerticalStrut(8));

        UiTheme.styleCheckBox(manualApprovalCheck);
        manualApprovalCheck.setAlignmentX(LEFT_ALIGNMENT);
        manualApprovalCheck.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.setAskManualApproval(manualApprovalCheck.isSelected());
            }
        });
        settingsBox.add(manualApprovalCheck);
        settingsBox.add(Box.createVerticalStrut(8));

        UiTheme.styleCheckBox(dirtyTilesCheck);
        dirtyTilesCheck.setAlignmentX(LEFT_ALIGNMENT);
        dirtyTilesCheck.addActionListener(e -> applyHostStreamSettings());
        settingsBox.add(dirtyTilesCheck);
        settingsBox.add(Box.createVerticalStrut(12));

        JPanel qualityLine = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        qualityLine.setOpaque(false);
        qualityLine.setAlignmentX(LEFT_ALIGNMENT);
        JLabel qLbl = new JLabel("Chất lượng hình ảnh:");
        qLbl.setFont(UiTheme.FONT_BODY);
        qLbl.setForeground(UiTheme.TEXT_SECONDARY);
        qualityLine.add(qLbl);
        UiTheme.styleComboBox(hostQualityCombo, UiTheme.FONT_BODY);
        hostQualityCombo.setPreferredSize(new Dimension(290, 38));
        hostQualityCombo.addActionListener(e -> applyHostStreamSettings());
        qualityLine.add(hostQualityCombo);
        settingsBox.add(qualityLine);
        settingsBox.add(Box.createVerticalStrut(10));

        JPanel combosRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        combosRow.setOpaque(false);
        combosRow.setAlignmentX(LEFT_ALIGNMENT);

        JLabel portLbl = new JLabel("Cổng máy chủ:");
        portLbl.setFont(UiTheme.FONT_BODY);
        portLbl.setForeground(UiTheme.TEXT_SECONDARY);
        combosRow.add(portLbl);
        hostPortField.setPreferredSize(new Dimension(78, 38));
        combosRow.add(hostPortField);

        disconnectPeerBtn.setEnabled(false);
        disconnectPeerBtn.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.disconnectActiveClient("Máy chủ đã ngắt kết nối");
            }
        });
        combosRow.add(disconnectPeerBtn);

        settingsBox.add(combosRow);
        settingsCard.add(settingsBox, BorderLayout.CENTER);
        leftCol.add(settingsCard, BorderLayout.NORTH);

        // Activity log table
        JTable logTable = new JTable(logTableModel);
        UiTheme.styleTable(logTable);
        logTable.getColumnModel().getColumn(0).setPreferredWidth(105);
        logTable.getColumnModel().getColumn(0).setMaxWidth(115);
        logTable.getColumnModel().getColumn(1).setPreferredWidth(115);
        logTable.getColumnModel().getColumn(1).setMaxWidth(135);
        logTable.getColumnModel().getColumn(2).setPreferredWidth(165);
        logTable.getColumnModel().getColumn(2).setMaxWidth(210);

        SurfaceCard logCard = new SurfaceCard(new BorderLayout(), 14, 12);
        JScrollPane sp = new JScrollPane(logTable);
        sp.getViewport().setBackground(Color.WHITE);
        sp.setBorder(BorderFactory.createEmptyBorder());
        logCard.add(sp, BorderLayout.CENTER);
        leftCol.add(logCard, BorderLayout.CENTER);

        root.add(leftCol, BorderLayout.CENTER);

        hostCollabPanel.setPreferredSize(new Dimension(340, 0));
        root.add(hostCollabPanel, BorderLayout.EAST);

        return root;
    }

    private void wireAuditLogSubscription() {
        for (AuditLogStore.LogEntry e : auditLog.snapshot()) {
            logTableModel.addRow(new Object[]{e.time(), e.category(), e.peer(), e.message()});
        }
        auditLog.addListener(entry -> {
            dbManager.recordAuditLogAsync(null, entry.category(), entry.peer(), entry.message());
            SwingUtilities.invokeLater(() ->
                    logTableModel.insertRow(0, new Object[]{entry.time(), entry.category(), entry.peer(), entry.message()}));
        });
        auditLog.log("Khởi động", NetworkUtils.getLocalHostName(), "Ứng dụng DeskAnywhere đã sẵn sàng");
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
            JOptionPane.showMessageDialog(this, "Cổng kết nối không hợp lệ.", "Kiểm tra lại cổng", JOptionPane.WARNING_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Không thể mở cổng " + hostPortField.getText().trim() + ": " + ex.getMessage(),
                    "Cổng đang bận",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void updateHostStateUi(HostServer.State state, String detail) {
        switch (state) {
            case STOPPED -> {
                globalHostBadge.updateStatus("Đang tạm tắt", UiTheme.TEXT_MUTED);
                cardHostBadge.updateStatus("Đang tạm tắt", UiTheme.TEXT_MUTED);
                toggleHostBtnOverview.setText("Bật kết nối");
                toggleHostBtnOverview.setVariant(ButtonVariant.PRIMARY);
                hostPortField.setEditable(true);
                disconnectPeerBtn.setEnabled(false);
                hostCollabPanel.setSessionActive(false);
            }
            case LISTENING -> {
                globalHostBadge.updateStatus("Sẵn sàng kết nối", UiTheme.STATUS_LIVE);
                cardHostBadge.updateStatus("Sẵn sàng (Cổng " + hostServer.getListenPort() + ")", UiTheme.STATUS_LIVE);
                toggleHostBtnOverview.setText("Tạm dừng");
                toggleHostBtnOverview.setVariant(ButtonVariant.SECONDARY);
                hostPortField.setEditable(false);
                disconnectPeerBtn.setEnabled(false);
                hostCollabPanel.setSessionActive(false);
            }
            case CONNECTED -> {
                globalHostBadge.updateStatus("Đang được điều khiển", UiTheme.STATUS_LIVE);
                cardHostBadge.updateStatus("Đang có đối tác kết nối", UiTheme.STATUS_LIVE);
                toggleHostBtnOverview.setText("Ngắt kết nối");
                toggleHostBtnOverview.setVariant(ButtonVariant.DANGER);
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
            case 1 -> 60;
            case 2 -> 20;
            default -> 36;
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
        // Keep Full Control unchecked from View-Only so future 2-machine connections are never stuck in View-Only!
        // (1-machine loopback automatically pauses cursor forwarding via F9 toggle on connect.)
        clientViewOnlyCheck.setSelected(false);
        initiateClientConnection();
    }

    private void toggleInternetTunnel() {
        if (hostServer == null) {
            return;
        }
        InternetTunnelService tunnel = hostServer.getInternetTunnel();
        if (tunnel.isActive() || !tunnel.getCurrentDomain().isBlank()) {
            tunnel.stop();
            hostServer.notifyTunnelChanged();
            internetDomainField.setText("");
            toggleInternetBtn.setText("Bật xuyên mạng");
            toggleInternetBtn.setVariant(ButtonVariant.ACCENT);
            toggleInternetBtn.setEnabled(true);
            auditLog.log("Xuyên mạng", "Internet", "Đã tắt địa chỉ kết nối xuyên mạng");
            if (mobileQrPanel != null) {
                mobileQrPanel.refreshQrAndState();
            }
            return;
        }

        if (!hostServer.isRunning()) {
            startHostServer();
        }
        int webPort = hostServer.getMobileGateway().getListenPort();
        tunnel.startAsync(webPort, new InternetTunnelService.TunnelObserver() {
            @Override
            public void onTunnelStarting() {
                SwingUtilities.invokeLater(() -> {
                    toggleInternetBtn.setEnabled(false);
                    toggleInternetBtn.setText("Đang tạo mã...");
                    internetDomainField.setText("Đang cấp địa chỉ xuyên mạng...");
                });
            }

            @Override
            public void onTunnelActive(String publicDomain, String httpsUrl) {
                hostServer.notifyTunnelChanged();
                SwingUtilities.invokeLater(() -> {
                    internetDomainField.setText(publicDomain);
                    toggleInternetBtn.setEnabled(true);
                    toggleInternetBtn.setText("Tắt xuyên mạng");
                    toggleInternetBtn.setVariant(ButtonVariant.DANGER);
                    auditLog.log("Xuyên mạng", publicDomain,
                            "Đã bật kết nối xuyên 2 mạng khác nhau — Bấm Sao chép gửi cho máy kia");
                    if (mobileQrPanel != null) {
                        mobileQrPanel.refreshQrAndState();
                    }
                });
            }

            @Override
            public void onTunnelError(String reason) {
                hostServer.notifyTunnelChanged();
                SwingUtilities.invokeLater(() -> {
                    internetDomainField.setText("");
                    toggleInternetBtn.setEnabled(true);
                    toggleInternetBtn.setText("Bật xuyên mạng");
                    toggleInternetBtn.setVariant(ButtonVariant.ACCENT);
                    auditLog.log("Lỗi xuyên mạng", "Internet", reason);
                    if (mobileQrPanel != null) {
                        mobileQrPanel.refreshQrAndState();
                    }
                });
            }

            @Override
            public void onTunnelStopped() {
                hostServer.notifyTunnelChanged();
                SwingUtilities.invokeLater(() -> {
                    internetDomainField.setText("");
                    toggleInternetBtn.setEnabled(true);
                    toggleInternetBtn.setText("Bật xuyên mạng");
                    toggleInternetBtn.setVariant(ButtonVariant.ACCENT);
                    if (mobileQrPanel != null) {
                        mobileQrPanel.refreshQrAndState();
                    }
                });
            }
        });
    }

    private void copyHostCredentials() {
        if (hostServer == null) {
            return;
        }
        String tunnelDomain = hostServer.getInternetTunnel().getCurrentDomain();
        String summary;
        if (tunnelDomain != null && !tunnelDomain.isBlank()) {
            summary = "Mã xuyên mạng: " + tunnelDomain + " | Mã PIN: " + hostServer.getSecurityPin();
        } else {
            summary = "IP: " + displayIpLabel.getText()
                    + " | Cổng: " + hostPortField.getText().trim()
                    + " | Mã PIN: " + hostServer.getSecurityPin();
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(summary), null);
        auditLog.log("Sao chép", "Clipboard", "Đã sao chép: " + summary);
        flashButtonFeedback(copyHostBtn, "Đã sao chép!", "Sao chép");
    }

    private void installAutoSplitPasteListener() {
        targetIpField.getDocument().addDocumentListener(new DocumentListener() {
            private void checkMultiFieldPaste() {
                if (parsingPasteInProgress) {
                    return;
                }
                String txt = targetIpField.getText();
                if (txt != null && (txt.contains("|") || txt.contains("Mã PIN") || txt.contains("?pin=")
                        || txt.contains("Mã xuyên mạng") || txt.contains("IP:"))) {
                    SwingUtilities.invokeLater(() -> parseAndFillConnectionFields(txt));
                }
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                checkMultiFieldPaste();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
            }
        });
    }

    private void pasteCredentialsFromClipboard() {
        try {
            Object clipObj = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            String raw = (clipObj instanceof String s) ? s.trim() : "";
            if (raw.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Bộ nhớ tạm (Clipboard) đang trống.\nHãy bấm nút \"Sao chép\" trên máy kia hoặc Copy tin nhắn chứa IP / Mã xuyên mạng và PIN trước.",
                        "Chưa có nội dung Copy", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            boolean parsedAny = parseAndFillConnectionFields(raw);
            if (!parsedAny) {
                JOptionPane.showMessageDialog(this,
                        "Không tìm thấy Địa chỉ IP, Mã xuyên mạng hoặc Mã PIN 6 số hợp lệ trong nội dung vừa Copy:\n\""
                                + (raw.length() > 90 ? raw.substring(0, 90) + "..." : raw) + "\"",
                        "Không nhận diện được", JOptionPane.WARNING_MESSAGE);
                return;
            }
            clientViewOnlyCheck.setSelected(false);
            flashButtonFeedback(quickPasteBtn, "Đã dán xong!", "Dán nhanh IP & PIN");
            if (!targetIpField.getText().isBlank() && targetPinField.getText().trim().length() == 6) {
                connectBtn.requestFocusInWindow();
            } else if (!targetIpField.getText().isBlank()) {
                targetPinField.requestFocusInWindow();
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Không đọc được văn bản từ Clipboard. Hãy kiểm tra lại nội dung vừa Copy.",
                    "Lỗi dán nhanh", JOptionPane.WARNING_MESSAGE);
        }
    }

    public boolean parseAndFillConnectionFields(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        parsingPasteInProgress = true;
        try {
            String working = raw.trim();
            String foundHost = null;
            String foundPort = null;
            String foundPin = null;

            // 1. Check explicitly labeled PIN (?pin=123456 or PIN: 123 456)
            java.util.regex.Matcher explicitPin = java.util.regex.Pattern
                    .compile("(?i)(?:\\?pin=|mã\\s*pin\\s*[:=]?|pin\\s*[:=])\\s*(\\d{3}\\s*\\d{3})")
                    .matcher(working);
            if (explicitPin.find()) {
                foundPin = explicitPin.group(1).replaceAll("\\s+", "");
            }

            // 2. Check Cross-Network tunnel domain
            java.util.regex.Matcher tunnelMatcher = java.util.regex.Pattern
                    .compile("([a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*\\.(?:pinggy-free\\.link|pinggy\\.link|free\\.pinggy\\.net|serveousercontent\\.com|serveo\\.net|lhr\\.life|localhost\\.run|trycloudflare\\.com|ngrok[a-zA-Z0-9.-]*))")
                    .matcher(working);
            if (tunnelMatcher.find()) {
                foundHost = tunnelMatcher.group(1);
                working = working.replace(tunnelMatcher.group(0), " ");
            } else {
                // 3. Check IPv4 address with optional :port
                java.util.regex.Matcher ipMatcher = java.util.regex.Pattern
                        .compile("((?:\\d{1,3}\\.){3}\\d{1,3})(?::(\\d{2,5}))?")
                        .matcher(working);
                if (ipMatcher.find()) {
                    foundHost = ipMatcher.group(1);
                    if (ipMatcher.group(2) != null) {
                        int p = Integer.parseInt(ipMatcher.group(2));
                        if (p != 8080) {
                            foundPort = String.valueOf(p);
                        }
                    }
                    working = working.replace(ipMatcher.group(0), " ");
                }
            }

            // 4. Check explicitly labeled TCP port (e.g. "Cổng: 9500")
            java.util.regex.Matcher portMatcher = java.util.regex.Pattern
                    .compile("(?i)(?:cổng|cong|port)\\s*[:=]?\\s*(\\d{2,5})")
                    .matcher(working);
            if (portMatcher.find()) {
                foundPort = portMatcher.group(1);
                working = working.replace(portMatcher.group(0), " ");
            }

            // 5. If PIN was not explicitly labeled, find standalone 6-digit PIN in remaining text
            if (foundPin == null) {
                java.util.regex.Matcher freePin = java.util.regex.Pattern
                        .compile("(?<!\\d)(\\d{3}\\s?\\d{3})(?!\\d)")
                        .matcher(working);
                if (freePin.find()) {
                    foundPin = freePin.group(1).replaceAll("\\s+", "");
                }
            }

            boolean applied = false;
            if (foundHost != null && !foundHost.isBlank()) {
                targetIpField.setText(foundHost);
                applied = true;
            }
            if (foundPort != null && !foundPort.isBlank()) {
                targetPortField.setText(foundPort);
                applied = true;
            }
            if (foundPin != null && foundPin.length() == 6) {
                targetPinField.setText(foundPin);
                applied = true;
            }
            return applied;
        } finally {
            parsingPasteInProgress = false;
        }
    }

    private static void flashButtonFeedback(ModernButton btn, String tempText, String normalText) {
        btn.setText(tempText);
        Timer restore = new Timer(1800, e -> btn.setText(normalText));
        restore.setRepeats(false);
        restore.start();
    }

    private void triggerLanScan() {
        lanScanStatusLabel.setText("Đang tìm các máy tính mở DeskAnywhere quanh đây (quét cả LAN & cùng Wi-Fi)...");
        LanDiscoveryService.scanLanAsync(850, hosts -> SwingUtilities.invokeLater(() -> {
            discoveredHosts.clear();
            discoveredHosts.addAll(hosts);
            lanTableModel.setRowCount(0);

            String localHostName = NetworkUtils.getLocalHostName();
            List<String> myIps = NetworkUtils.discoverLocalIpv4Addresses();
            int otherMachines = 0;

            for (HostInfo h : hosts) {
                boolean isSelf = h.hostName().equalsIgnoreCase(localHostName)
                        && (myIps.contains(h.ipAddress()) || "127.0.0.1".equals(h.ipAddress()));
                if (!isSelf) {
                    otherMachines++;
                }
                String displayName = isSelf ? (h.hostName() + " (Máy của bạn)") : h.hostName();
                String latencyText = h.latencyMs() > 0 ? (h.latencyMs() + " ms") : "Cùng Wi-Fi";
                lanTableModel.addRow(new Object[]{
                        displayName,
                        h.endpointLabel(),
                        h.resolutionLabel(),
                        h.defaultPermission().getDisplayName(),
                        latencyText
                });
            }
            if (otherMachines > 0) {
                lanScanStatusLabel.setText("Tìm thấy " + otherMachines + " máy tính xung quanh — Nhấp đúp vào tên máy đối tác để kết nối ngay");
            } else if (!hosts.isEmpty()) {
                lanScanStatusLabel.setText("Hiện chỉ thấy máy của bạn. Hãy mở bản DeskAnywhere mới trên máy kia rồi bấm 'Quét lại ngay'");
            } else {
                lanScanStatusLabel.setText("Chưa tìm thấy máy nào khác. Hãy mở DeskAnywhere trên máy đối tác rồi bấm 'Quét lại ngay'.");
            }
        }));
    }

    private void selectDiscoveredHost(int row) {
        if (row < 0 || row >= discoveredHosts.size()) {
            JOptionPane.showMessageDialog(this, "Hãy bấm chọn một máy tính trong bảng trước.", "Chưa chọn máy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        HostInfo info = discoveredHosts.get(row);
        if (info.tcpPort() <= 0) {
            JOptionPane.showMessageDialog(this,
                    "Đã tìm thấy máy \"" + info.hostName() + "\" (" + info.ipAddress() + ") đang dùng chung Wi-Fi với bạn!\n\n"
                            + "Tuy nhiên bộ phát Wi-Fi công cộng này đang chặn kết nối LAN trực tiếp giữa 2 máy (AP Isolation).\n"
                            + "Cách kết nối ngay:\n"
                            + "1. Trên máy \"" + info.hostName() + "\", bấm nút \"Bật xuyên mạng\".\n"
                            + "2. Bấm \"Quét lại ngay\" tại đây (hoặc bấm \"Sao chép\" gửi qua rồi bấm \"Dán nhanh IP & PIN\").",
                    "Wi-Fi công cộng đang chặn LAN trực tiếp",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        targetIpField.setText(info.ipAddress());
        if (info.tcpPort() != 443) {
            targetPortField.setText(String.valueOf(info.tcpPort()));
        }
        clientViewOnlyCheck.setSelected(false);

        if (hostServer != null && hostServer.isRunning()
                && info.tcpPort() == hostServer.getListenPort()
                && (info.ipAddress().equals(displayIpLabel.getText()) || "127.0.0.1".equals(info.ipAddress()))) {
            targetPinField.setText(hostServer.getSecurityPin());
        } else {
            targetPinField.setText("");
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

        String rawHostInput = targetIpField.getText().trim();
        if (rawHostInput.contains("|") || rawHostInput.contains("Mã PIN") || rawHostInput.contains("?pin=")
                || rawHostInput.contains("Mã xuyên mạng") || rawHostInput.contains("IP:")) {
            parseAndFillConnectionFields(rawHostInput);
        }

        String hostIp = targetIpField.getText().trim();
        String portStr = targetPortField.getText().trim();
        String pin = targetPinField.getText().trim();

        if (hostIp.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập địa chỉ IP hoặc Mã xuyên mạng của máy đối tác (hoặc bấm \"Dán nhanh IP & PIN\").", "Thiếu địa chỉ", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int port = HostServer.DEFAULT_TCP_PORT;
        if (!ClientSession.isInternetTunnelAddress(hostIp)) {
            try {
                port = Integer.parseInt(portStr);
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(this, "Cổng kết nối phải là con số (ví dụ 9500).", "Sai cổng", JOptionPane.WARNING_MESSAGE);
                return;
            }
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
                            connectBtn.setText("Đang điều khiển");
                            activeClientSession = holder[0];
                            activeSessionFrame = new RemoteSessionFrame(holder[0], () -> {
                                activeClientSession = null;
                                activeSessionFrame = null;
                                connectBtn.setText("Kết nối ngay");
                                connectBtn.setEnabled(true);
                            });
                            boolean isSelfLoopback = !ClientSession.isInternetTunnelAddress(remoteIp)
                                    && hostServer != null && hostServer.isRunning()
                                    && tcpPort == hostServer.getListenPort()
                                    && ("127.0.0.1".equals(remoteIp)
                                            || "localhost".equalsIgnoreCase(remoteIp)
                                            || (remoteIp.equals(displayIpLabel.getText())
                                                    && remoteHostName.equalsIgnoreCase(NetworkUtils.getLocalHostName())));
                            if (isSelfLoopback && grantedMode == PermissionMode.FULL_CONTROL) {
                                activeSessionFrame.setInputPaused(true);
                            }
                            activeSessionFrame.setVisible(true);
                        });
                    }

                    @Override
                    public void onConnectFailed(String reason) {
                        SwingUtilities.invokeLater(() -> {
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Kết nối ngay");
                            JOptionPane.showMessageDialog(DeskAnywhereFrame.this, reason, "Không thể kết nối", JOptionPane.ERROR_MESSAGE);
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
                            connectBtn.setText("Kết nối ngay");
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
                        auditLog.log("Hoàn tất tệp", holder[0].getRemoteEndpoint(), note);
                        SwingUtilities.invokeLater(() -> {
                            if (activeSessionFrame != null) {
                                activeSessionFrame.onTransferCompleted(fileName, verified, outgoing, note);
                            }
                        });
                    }

                    @Override
                    public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                        auditLog.log("Lỗi tệp", holder[0].getRemoteEndpoint(), "Lỗi " + fileName + ": " + reason);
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
        // Dynamically update displayed IP if user enables Windows Mobile Hotspot or plugs in an Ethernet cable
        String currentPrimaryIp = NetworkUtils.discoverLocalIpv4Addresses().get(0);
        if (!currentPrimaryIp.equals(displayIpLabel.getText())) {
            displayIpLabel.setText(currentPrimaryIp);
            if (mobileQrPanel != null) {
                mobileQrPanel.refreshQrAndState();
            }
        }

        ClientSession client = this.activeClientSession;
        if (client != null && client.isConnected()) {
            StreamStats s = client.snapshotStats();
            statSessionLabel.setText("Đang điều khiển máy: " + client.getRemoteHostName() + " (" + client.getRemoteEndpoint() + ")");
            updateMetricLabels(s);
            if (activeSessionFrame != null) {
                activeSessionFrame.updateTelemetryHud(s);
            }
            return;
        }

        if (hostServer != null && hostServer.hasConnectedClient()) {
            StreamStats s = hostServer.snapshotStats();
            statSessionLabel.setText("Đang chia sẻ màn hình cho: " + hostServer.getConnectedPeerName());
            updateMetricLabels(s);
            return;
        }

        if (hostServer != null && hostServer.getMobileGateway().hasActiveMobileClient()) {
            StreamStats ms = hostServer.getMobileGateway().snapshotStats();
            statSessionLabel.setText("Điện thoại đang điều khiển: " + hostServer.getMobileGateway().getActiveMobileName());
            updateMetricLabels(ms);
            return;
        }

        if (hostServer != null && hostServer.isRunning()) {
            statSessionLabel.setText("Máy tính đang sẵn sàng nhận kết nối (Cổng " + hostServer.getListenPort() + " & Mã QR cổng " + hostServer.getMobileGateway().getListenPort() + ")");
        } else {
            statSessionLabel.setText("Chế độ nhận kết nối đang tạm tắt");
        }
        statSpeedLabel.setText("0.0 KB/s  •  0 FPS");
        throughputChart.pushSample(0.0, 0.0, 0.0, 0);
    }

    private void updateMetricLabels(StreamStats s) {
        String rtt = s.rttMs() > 0 ? String.format(Locale.ROOT, "%.1f ms", s.rttMs()) : "< 1 ms";
        statSpeedLabel.setText(String.format(Locale.ROOT, "%.1f KB/s  •  %.0f FPS  •  Độ trễ %s",
                s.throughputKbps(), s.fps(), rtt));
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
        chooser.setSelectedFile(new File("LichSu_DeskAnywhere.csv"));
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            Path out = chooser.getSelectedFile().toPath();
            try {
                auditLog.exportCsv(out);
                auditLog.log("Xuất Excel", "CSV", "Đã lưu lịch sử ra tệp: " + out);
                JOptionPane.showMessageDialog(this, "Đã lưu tệp lịch sử Excel tại:\n" + out, "Thành công", JOptionPane.INFORMATION_MESSAGE);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Lỗi lưu tệp: " + ex.getMessage(), "Lỗi", JOptionPane.ERROR_MESSAGE);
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
        dbManager.shutdown();
    }

    /**
     * Clean, friendly sidebar navigation item with explicit active blue icon & soft tint pill.
     */
    private static final class NavRow extends JPanel {
        final String viewKey;
        private final VectorIcons.Kind iconKind;
        private final JLabel iconHolder;
        private final JLabel titleLabel;
        private boolean active;
        private boolean hovered;

        NavRow(String title, VectorIcons.Kind iconKind, Runnable onClick, String viewKey) {
            this.viewKey = viewKey;
            this.iconKind = iconKind;
            setOpaque(false);
            setLayout(new BorderLayout(12, 0));
            setPreferredSize(new Dimension(212, 42));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
            setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 14));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            iconHolder = new JLabel(VectorIcons.of(iconKind, UiTheme.TEXT_SECONDARY));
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
            titleLabel.setForeground(active ? UiTheme.ACCENT : UiTheme.TEXT_SECONDARY);
            iconHolder.setIcon(VectorIcons.of(iconKind, active ? UiTheme.ACCENT : UiTheme.TEXT_SECONDARY));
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
                    g2.setColor(active ? UiTheme.ACCENT_SURFACE : UiTheme.BG_ELEVATED);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                    if (active) {
                        g2.setColor(UiTheme.ACCENT);
                        g2.fillRoundRect(0, 10, 3, h - 20, 3, 3);
                    }
                } finally {
                    g2.dispose();
                }
            }
            super.paintComponent(g);
        }
    }
}
