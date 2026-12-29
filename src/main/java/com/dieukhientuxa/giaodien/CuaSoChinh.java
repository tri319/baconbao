package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.ai.BoPhatHienBatThuongAi;
import com.dieukhientuxa.ai.BoPhuDeTomTatAi;
import com.dieukhientuxa.maykhach.PhienMayKhach;
import com.dieukhientuxa.csdl.CauHinhCsdl;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.maychu.MayChuDieuKhien;
import com.dieukhientuxa.mohinh.ThongTinMayChu;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.mang.BoTruyenTepTin;
import com.dieukhientuxa.mang.DichVuRelayTuHost;
import com.dieukhientuxa.mang.DichVuXuyenMang;
import com.dieukhientuxa.mang.DichVuQuetMangLan;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernTextField;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.StatusBadge;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.SurfaceCard;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import com.dieukhientuxa.tienich.TienIchMang;
import com.dieukhientuxa.tienich.DanhBaThietBiGanDay;
import com.dieukhientuxa.tienich.DanhBaThietBiGanDay.RecentPeer;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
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
 * User-friendly, streamlined DieuKhienTuXa Main Window.
 * Features 4 clear tabs (Remote Control, Mobile QR, Nearby Computers, Settings & History),
 * auto-starts ready-to-connect credentials on launch, and silently logs all 3NF relational data
 * to Microsoft SQL Server in the background.
 */
public final class CuaSoChinh extends JFrame {

    public static final String VIEW_OVERVIEW = "OVERVIEW";
    public static final String VIEW_CONTACTS = "CONTACTS";
    public static final String VIEW_MOBILE = "MOBILE";
    public static final String VIEW_LAN = "LAN";
    public static final String VIEW_SETTINGS = "SETTINGS";
    public static final String VIEW_AI = "AI";

    private final KhoNhatKyHeThong auditLog = new KhoNhatKyHeThong();
    private final QuanLyCsdlSql dbManager = new QuanLyCsdlSql(CauHinhCsdl.load());
    private final BoPhatHienBatThuongAi anomalyEngine = new BoPhatHienBatThuongAi(dbManager);
    private final BoPhuDeTomTatAi captionEngine = new BoPhuDeTomTatAi(dbManager);
    private final DanhBaThietBiGanDay recentPeersStore = new DanhBaThietBiGanDay();
    private final CardLayout contentCards = new CardLayout();
    private final JPanel contentContainer = new JPanel(contentCards);
    private final List<NavRow> navRows = new ArrayList<>();

    // Host server & friendly controls
    private MayChuDieuKhien hostServer;
    private final StatusBadge globalHostBadge = new StatusBadge("Đang khởi tạo...", ChuDeGiaoDien.STATUS_STANDBY);
    private final StatusBadge cardHostBadge = new StatusBadge("Đang tắt", ChuDeGiaoDien.TEXT_MUTED);
    private final JLabel displayIpLabel = new JLabel();
    private final JLabel displayPinLabel = new JLabel();
    private final ModernTextField internetDomainField = new ModernTextField(
            "", "Chưa bật đường truyền khác mạng", 16, ChuDeGiaoDien.FONT_MONO);
    private final ModernButton toggleInternetBtn = new ModernButton(
            "Bật xuyên mạng", BieuTuongVector.of(BieuTuongVector.Kind.GLOBE), ButtonVariant.SECONDARY);
    private final ModernTextField hostPortField = new ModernTextField(
            String.valueOf(MayChuDieuKhien.DEFAULT_TCP_PORT), "9500", 5, ChuDeGiaoDien.FONT_MONO);
    private final ModernButton applyHostPortBtn = new ModernButton(
            "Áp dụng cổng", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.SECONDARY);
    private final ModernButton toggleHostBtnOverview = new ModernButton(
            "Bật dịch vụ", BieuTuongVector.of(BieuTuongVector.Kind.SERVER), ButtonVariant.ACCENT);
    private final ModernButton copyHostBtn = new ModernButton(
            "Sao chép IP & PIN", BieuTuongVector.of(BieuTuongVector.Kind.COPY), ButtonVariant.SECONDARY);
    private final ModernButton disconnectPeerBtn = new ModernButton(
            "Ngắt đối tác hiện tại", BieuTuongVector.of(BieuTuongVector.Kind.DISCONNECT), ButtonVariant.DANGER);
    private final ModernButton hostVoiceCallBtn = new ModernButton(
            "Đàm thoại Mic", BieuTuongVector.of(BieuTuongVector.Kind.MIC), ButtonVariant.SECONDARY);

    private final JComboBox<CheDoQuyen> hostPermissionCombo = new JComboBox<>(CheDoQuyen.values());
    private final JCheckBox requirePinCheck = new JCheckBox("Yêu cầu nhập mã PIN 6 số khi kết nối", true);
    private final JCheckBox manualApprovalCheck = new JCheckBox("Hỏi đồng ý trên màn hình trước khi cho điều khiển", false);
    private NganTroChuyenTruyenTep hostCollabPanel;
    private BangMaQrDiDong mobileQrPanel;
    private BangDangNhapDanhBa contactsPanel;
    private BangTroLyAi aiPanel;
    private final JLabel sidebarAccountLabel = new JLabel("Chưa đăng nhập");
    private final JLabel sidebarAccountSub = new JLabel("Nhấn để đăng nhập");
    private final ModernButton headerLoginBtn = new ModernButton(
            "Đăng nhập", BieuTuongVector.of(BieuTuongVector.Kind.USER), ButtonVariant.ACCENT);

    // Client connection controls
    private final ModernTextField targetIpField = new ModernTextField("", "192.168.1.15 hoặc mã xuyên mạng", 14, ChuDeGiaoDien.FONT_MONO);
    private final ModernTextField targetPortField = new ModernTextField(
            String.valueOf(MayChuDieuKhien.DEFAULT_TCP_PORT), "9500", 5, ChuDeGiaoDien.FONT_MONO);
    private final ModernTextField targetPinField = new ModernTextField("", "000 000", 8, ChuDeGiaoDien.FONT_MONO);
    private final JComboBox<String> recentPeersCombo = new JComboBox<>();
    private final List<RecentPeer> recentPeerItems = new ArrayList<>();
    private boolean updatingRecentCombo = false;
    private final JCheckBox clientViewOnlyCheck = new JCheckBox("Chỉ xem màn hình (không gửi thao tác chuột, phím)", false);
    private final ModernButton quickPasteBtn = new ModernButton(
            "Dán nhanh", BieuTuongVector.of(BieuTuongVector.Kind.PASTE), ButtonVariant.SECONDARY);
    private final ModernButton connectBtn = new ModernButton(
            "Kết nối & Điều khiển ngay", BieuTuongVector.of(BieuTuongVector.Kind.CONNECT), ButtonVariant.PRIMARY);
    private boolean parsingPasteInProgress = false;
    private boolean updatingPermCombo = false;
    private final AtomicBoolean clientConnecting = new AtomicBoolean(false);
    private final AtomicLong tunnelGeneration = new AtomicLong(0);

    private volatile PhienMayKhach activeClientSession;
    private volatile CuaSoPhienTuXa activeSessionFrame;

    // Friendly summary metrics + chart
    private final JLabel statSessionLabel = new JLabel("Sẵn sàng kết nối");
    private final JLabel statSpeedLabel = new JLabel("0 KB/s  •  0 FPS");
    private final BieuDoBangThong throughputChart = new BieuDoBangThong();

    // Nearby LAN computers table
    private final List<ThongTinMayChu> discoveredHosts = new ArrayList<>();
    private final DefaultTableModel lanTableModel = new DefaultTableModel(
            new Object[]{"Tên máy tính", "Địa chỉ IP : Cổng", "Kích thước màn hình", "Chế độ cho phép", "Tốc độ phản hồi"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JLabel lanScanStatusLabel = new JLabel("Tự động tìm các máy tính đang mở Điều Khiển Từ Xa trong cùng mạng Wi-Fi / LAN");
    private final AtomicBoolean lanScanInProgress = new AtomicBoolean(false);
    private volatile long lastLanScanCompletedMs = 0L;
    private volatile String lastHostConnectedDetail = "";
    private final ModernButton lanScanBtn = new ModernButton(
            "Quét lại ngay", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.SECONDARY);

    // Activity History table
    private static final int MAX_LOG_TABLE_ROWS = 500;
    private final DefaultTableModel logTableModel = new DefaultTableModel(
            new Object[]{"Thời gian", "Sự kiện", "Thiết bị đối tác", "Nội dung chi tiết"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private Timer telemetryTimer;
    private int ipRefreshTickCounter = 0;
    private final AtomicBoolean ipRefreshRunning = new AtomicBoolean(false);

    public CuaSoChinh() {
        this(true);
    }

    public CuaSoChinh(boolean autoStartDefaultListener) {
        super("Điều Khiển Từ Xa — Điều khiển máy tính từ xa");
        setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(1120, 700));
        setSize(1280, 780);
        setLocationRelativeTo(null);
        getContentPane().setBackground(ChuDeGiaoDien.BG_APP);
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
            hostServer.start(MayChuDieuKhien.DEFAULT_TCP_PORT);
        } catch (IOException ignored) {
            // Port 9500 already in use (e.g., second demo window on the same PC) — stay in client-ready mode quietly
            updateHostStateUi(MayChuDieuKhien.State.STOPPED, "Đã tắt");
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

    /**
     * Populates realistic live LISTENING status labels for automated UI visual verification.
     */
    public void applyLiveListeningPreviewState() {
        globalHostBadge.updateStatus("Sẵn sàng kết nối", ChuDeGiaoDien.STATUS_LIVE);
        cardHostBadge.updateStatus("Đang mở :9500", ChuDeGiaoDien.STATUS_LIVE);
        toggleHostBtnOverview.setText("Tạm dừng");
        toggleHostBtnOverview.setVariant(ButtonVariant.SECONDARY);
        statSessionLabel.setText("Sẵn sàng • TCP :9500 • QR :8080");
        statSpeedLabel.setText("0.0 KB/s • 0 FPS • -- ms");
    }

    private void initBackend() {
        List<String> localIps = TienIchMang.discoverLocalIpv4Addresses();
        displayIpLabel.setText(localIps.get(0));

        Path defaultDownloads = Path.of(System.getProperty("user.home", "."), "Downloads", "DieuKhienTuXa");
        hostCollabPanel = new NganTroChuyenTruyenTep(
                "Trò chuyện & Gửi tệp tin",
                msg -> {
                    if (hostServer != null && hostServer.hasAnyRemoteController()) {
                        hostServer.sendChat(msg);
                        hostCollabPanel.appendChatMessage("Bạn", msg, System.currentTimeMillis(), true);
                        captionEngine.appendLine("Bạn", "Chat", msg);
                    }
                },
                file -> {
                    if (hostServer != null && hostServer.hasAnyRemoteController()) {
                        hostServer.sendFile(file);
                    }
                },
                () -> {
                    if (hostServer != null && hostServer.hasConnectedClient()) {
                        boolean sent = hostServer.pushLocalClipboard();
                        hostCollabPanel.appendSystemNotice(sent
                                ? "Đã gửi nội dung vừa Copy sang máy đối tác"
                                : "Clipboard đang trống hoặc không phải văn bản thuần (chưa gửi).");
                    }
                },
                defaultDownloads
        );
        hostCollabPanel.configureVoiceControl(this::toggleHostVoiceFromUi);

        try {
            hostServer = new MayChuDieuKhien(
                    auditLog,
                    dbManager,
                    new MayChuDieuKhien.HostObserver() {
                        @Override
                        public void onStateChanged(MayChuDieuKhien.State state, String detail) {
                            if (state == MayChuDieuKhien.State.CONNECTED) {
                                lastHostConnectedDetail = detail == null ? "" : detail;
                                captionEngine.appendLine("Hệ thống", "Sự kiện", "Bắt đầu phiên chia sẻ: " + lastHostConnectedDetail);
                            } else if (state == MayChuDieuKhien.State.LISTENING && !lastHostConnectedDetail.isBlank()) {
                                captionEngine.appendLine("Hệ thống", "Sự kiện", "Kết thúc phiên chia sẻ (" + lastHostConnectedDetail + ")");
                                lastHostConnectedDetail = "";
                            }
                            SwingUtilities.invokeLater(() -> {
                                updateHostStateUi(state, detail);
                                if (mobileQrPanel != null) {
                                    mobileQrPanel.refreshQrAndState();
                                }
                            });
                        }

                        @Override
                        public void onChatReceived(String sender, String message, long timestamp) {
                            captionEngine.appendLine(sender, "Chat", message);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendChatMessage(sender, message, timestamp, false));
                        }

                        @Override
                        public void onClipboardReceived(String text) {
                            captionEngine.appendLine("Hệ thống", "Sự kiện",
                                    "Đồng bộ nội dung Clipboard từ đối tác (" + text.length() + " ký tự)");
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendSystemNotice("Đã nhận nội dung Copy mới (" + text.length() + " ký tự)"));
                        }

                        @Override
                        public void onPrivacyModeChanged(boolean active) {
                            captionEngine.appendLine("Hệ thống", "Sự kiện", active
                                    ? "Bật Màn hình riêng tư chống nhìn trộm trên máy chủ"
                                    : "Tắt Màn hình riêng tư (hiển thị lại màn hình vật lý)");
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.appendSystemNotice(active
                                            ? "Đối tác đã BẬT Màn hình riêng tư chống nhìn trộm trên máy này"
                                            : "Màn hình riêng tư đã tắt — màn hình vật lý hiển thị bình thường"));
                        }

                        @Override
                        public void onVoiceStateChanged(boolean active, String detail) {
                            captionEngine.appendLine("Hệ thống", "Sự kiện", active
                                    ? "Bật đàm thoại giọng nói 2 chiều"
                                    : "Kết thúc đàm thoại giọng nói");
                            if (!active) {
                                captionEngine.flushAllSpeakers();
                            }
                            SwingUtilities.invokeLater(() -> {
                                hostVoiceCallBtn.setVariant(active ? ButtonVariant.ACCENT : ButtonVariant.SECONDARY);
                                hostVoiceCallBtn.setText(active ? "Đang đàm thoại" : "Đàm thoại Mic");
                                hostCollabPanel.updateVoiceButtonState(active);
                                if (detail != null && !detail.isBlank()) {
                                    hostCollabPanel.appendSystemNotice(detail);
                                }
                            });
                        }

                        @Override
                        public void onMobileSpeechReceived(String sender, String text) {
                            captionEngine.appendLine(sender == null || sender.isBlank() ? "Điện thoại" : sender,
                                    "Giọng nói ĐT", text);
                        }

                        @Override
                        public void onMobileStateChanged(boolean connected, String mobileDescription) {
                            captionEngine.appendLine("Hệ thống", "Sự kiện", connected
                                    ? ("Điện thoại kết nối điều khiển: " + mobileDescription)
                                    : "Điện thoại đã ngắt kết nối");
                            SwingUtilities.invokeLater(() -> {
                                if (mobileQrPanel != null) {
                                    mobileQrPanel.refreshQrAndState();
                                }
                                syncHostCollabCapabilities();
                                if (connected) {
                                    globalHostBadge.updateStatus("Điện thoại đang kết nối", ChuDeGiaoDien.STATUS_LIVE);
                                    cardHostBadge.updateStatus("Điện thoại đang điều khiển", ChuDeGiaoDien.STATUS_LIVE);
                                    toggleHostBtnOverview.setText("Ngắt kết nối");
                                    toggleHostBtnOverview.setVariant(ButtonVariant.DANGER);
                                    hostCollabPanel.appendSystemNotice("Điện thoại đã kết nối: " + mobileDescription);
                                } else if (hostServer.isRunning() && !hostServer.hasConnectedClient()) {
                                    globalHostBadge.updateStatus("Sẵn sàng kết nối", ChuDeGiaoDien.STATUS_LIVE);
                                    cardHostBadge.updateStatus("Đang mở :" + hostServer.getListenPort(), ChuDeGiaoDien.STATUS_LIVE);
                                    toggleHostBtnOverview.setText("Tạm dừng");
                                    toggleHostBtnOverview.setVariant(ButtonVariant.SECONDARY);
                                }
                            });
                        }
                    },
                    new BoTruyenTepTin.TransferObserver() {
                        @Override
                        public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                            auditLog.log("Tệp tin", hostServer.getActiveControllerDescription(),
                                    (outgoing ? "Đang gửi: " : "Đang nhận: ") + fileName + " (" + TienIchMang.formatBytes(totalBytes) + ")");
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
                            auditLog.log("Hoàn tất tệp", hostServer.getActiveControllerDescription(), note);
                            long size = 0L;
                            try {
                                if (savedPath != null && Files.isRegularFile(savedPath)) {
                                    size = Files.size(savedPath);
                                }
                            } catch (IOException ignored) {
                            }
                            anomalyEngine.analyzeFileTransfer(hostServer.getActiveControllerDescription(), fileName, size, verified);
                            captionEngine.appendLine("Hệ thống", "Sự kiện", note);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.completeTransfer(note, verified));
                        }

                        @Override
                        public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                            auditLog.log("Lỗi tệp", hostServer.getActiveControllerDescription(), "Lỗi " + fileName + ": " + reason);
                            anomalyEngine.analyzeFileTransfer(hostServer.getActiveControllerDescription(), fileName, 0L, false);
                            captionEngine.appendLine("Hệ thống", "Sự kiện", "Lỗi truyền tệp " + fileName + ": " + reason);
                            SwingUtilities.invokeLater(() ->
                                    hostCollabPanel.completeTransfer("Lỗi: " + reason, false));
                        }
                    }
            );

            hostServer.setApprovalHandler(this::promptHostApprovalOnEdt);
            hostServer.setVoiceSpeechListener(captionEngine::onSpeechPcmFrame);
            displayPinLabel.setText(TienIchMang.formatPin(hostServer.getSecurityPin()));
        } catch (AWTException ex) {
            auditLog.log("Lỗi hệ thống", "Robot", "Không thể khởi tạo điều khiển chuột/phím: " + ex.getMessage());
        }

        globalHostBadge.setDarkTheme(false);
        mobileQrPanel = new BangMaQrDiDong(hostServer, this::startHostServer, this::toggleMobileQrTunnel);
        contactsPanel = new BangDangNhapDanhBa(
                dbManager,
                auditLog,
                contact -> {
                    targetIpField.setText(contact.address());
                    if (PhienMayKhach.isInternetTunnelAddress(contact.address())) {
                        targetPortField.setText("443");
                    } else {
                        targetPortField.setText(String.valueOf(contact.port() > 0 ? contact.port() : MayChuDieuKhien.DEFAULT_TCP_PORT));
                    }
                    targetPinField.setText("");
                    clientViewOnlyCheck.setSelected(false);
                    selectNav(VIEW_OVERVIEW);
                    targetPinField.requestFocusInWindow();
                },
                this::updateSidebarAccountUi
        );
        contactsPanel.setOnSqlReconnected(() -> CompletableFuture.runAsync(() -> {
            if (hostServer != null) {
                hostServer.refreshLocalHostRegistrationInDb();
            }
            if (dbManager.isOnline()) {
                for (QuanLyCsdlSql.DeviceRow d : dbManager.queryDevices()) {
                    anomalyEngine.registerKnownIp(d.lastIp());
                }
            }
            if (aiPanel != null) {
                aiPanel.refreshFromSqlAsync();
            }
        }));
        anomalyEngine.setOnCriticalProtectionTrigger(alert -> SwingUtilities.invokeLater(() -> {
            if (hostServer != null && hostServer.hasAnyRemoteController()) {
                hostServer.setPermissionMode(CheDoQuyen.VIEW_ONLY);
                updatingPermCombo = true;
                try {
                    hostPermissionCombo.setSelectedItem(CheDoQuyen.VIEW_ONLY);
                } finally {
                    updatingPermCombo = false;
                }
                auditLog.log("Bảo vệ AI", alert.source(), "Tự động hạ quyền xuống 'Chỉ xem' do cảnh báo rủi ro nghiêm trọng: " + alert.alertType());
            }
        }));
        aiPanel = new BangTroLyAi(
                dbManager,
                anomalyEngine,
                captionEngine,
                () -> hostServer != null && hostServer.hasAnyRemoteController()
                        ? hostServer.getActiveControllerDescription()
                        : (activeClientSession != null ? activeClientSession.getRemoteHostName() : "Phiên hỗ trợ")
        );
        contactsPanel.setOnContactsChanged(this::refreshRecentPeersCombo);
        recentPeersStore.setAccountScope(null);
        internetDomainField.setEditable(false);

        refreshRecentPeersCombo();

        // Silently connect and persist all 3NF records into local Microsoft SQL Server in the background
        Thread dbInitThread = new Thread(() -> {
            boolean ok = dbManager.connectAndInitializeSchema(null);
            if (ok && hostServer != null) {
                hostServer.refreshLocalHostRegistrationInDb();
                for (QuanLyCsdlSql.DeviceRow d : dbManager.queryDevices()) {
                    anomalyEngine.registerKnownIp(d.lastIp());
                }
            }
            if (contactsPanel != null) {
                contactsPanel.onSqlReadyAndTryAutoLogin();
            }
            if (aiPanel != null) {
                aiPanel.refreshFromSqlAsync();
            }
        }, "DieuKhienTuXa-SQL3NF-SilentInit");
        dbInitThread.setDaemon(true);
        dbInitThread.start();
    }

    private MayChuDieuKhien.ApprovalResult promptHostApprovalOnEdt(String clientName, String clientIp, CheDoQuyen requested) {
        CompletableFuture<MayChuDieuKhien.ApprovalResult> future = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            boolean viewOnlyRequested = (requested == CheDoQuyen.VIEW_ONLY);
            JDialog dialog = new JDialog(this, "Yêu cầu điều khiển từ xa", true);
            dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            dialog.setResizable(false);

            JPanel content = new JPanel(new BorderLayout(0, 14));
            content.setBackground(Color.WHITE);
            content.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));

            JLabel msgLbl = new JLabel("<html><body style='width:380px'>"
                    + "Thiết bị <b>" + escapeHtmlSimple(clientName) + "</b> (" + escapeHtmlSimple(clientIp) + ") muốn kết nối vào máy tính của bạn.<br>"
                    + "Chế độ yêu cầu: <b>" + escapeHtmlSimple(requested.getDisplayName()) + "</b></body></html>");
            msgLbl.setFont(ChuDeGiaoDien.FONT_BODY);
            msgLbl.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
            content.add(msgLbl, BorderLayout.CENTER);

            final int[] remainingSec = {14};
            JLabel countdownLbl = new JLabel("Tự động từ chối sau 14 giây nếu không phản hồi");
            countdownLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
            countdownLbl.setForeground(ChuDeGiaoDien.TEXT_MUTED);

            JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            btnRow.setOpaque(false);

            Runnable closeDeny = () -> {
                future.complete(new MayChuDieuKhien.ApprovalResult(false, CheDoQuyen.VIEW_ONLY, "Người dùng đã từ chối kết nối"));
                dialog.dispose();
            };

            if (!viewOnlyRequested) {
                ModernButton allowFull = new ModernButton("Đồng ý (Toàn quyền)", null, ButtonVariant.PRIMARY);
                allowFull.addActionListener(e -> {
                    future.complete(new MayChuDieuKhien.ApprovalResult(true, CheDoQuyen.FULL_CONTROL, "OK"));
                    dialog.dispose();
                });
                btnRow.add(allowFull);
            }

            ModernButton allowView = new ModernButton(
                    viewOnlyRequested ? "Đồng ý (Chỉ xem)" : "Chỉ cho phép Xem",
                    null,
                    viewOnlyRequested ? ButtonVariant.PRIMARY : ButtonVariant.SECONDARY
            );
            allowView.addActionListener(e -> {
                future.complete(new MayChuDieuKhien.ApprovalResult(true, CheDoQuyen.VIEW_ONLY, "OK"));
                dialog.dispose();
            });
            btnRow.add(allowView);

            ModernButton rejectBtn = new ModernButton("Từ chối", null, ButtonVariant.DANGER);
            rejectBtn.addActionListener(e -> closeDeny.run());
            btnRow.add(rejectBtn);

            JPanel south = new JPanel(new BorderLayout(0, 10));
            south.setOpaque(false);
            south.add(countdownLbl, BorderLayout.NORTH);
            south.add(btnRow, BorderLayout.SOUTH);
            content.add(south, BorderLayout.SOUTH);

            Timer autoCloseTimer = new Timer(1000, ev -> {
                remainingSec[0]--;
                if (remainingSec[0] <= 0) {
                    ((Timer) ev.getSource()).stop();
                    future.complete(new MayChuDieuKhien.ApprovalResult(false, CheDoQuyen.VIEW_ONLY, "Hết thời gian chờ xác nhận"));
                    dialog.dispose();
                } else {
                    countdownLbl.setText("Tự động từ chối sau " + remainingSec[0] + " giây nếu không phản hồi");
                }
            });
            dialog.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent e) {
                    autoCloseTimer.stop();
                    if (!future.isDone()) {
                        future.complete(new MayChuDieuKhien.ApprovalResult(false, CheDoQuyen.VIEW_ONLY, "Người dùng đã từ chối kết nối"));
                    }
                }
            });

            dialog.setContentPane(content);
            dialog.pack();
            dialog.setLocationRelativeTo(this);
            autoCloseTimer.start();
            dialog.setVisible(true);
        });
        try {
            return future.get(15, TimeUnit.SECONDS);
        } catch (Exception ex) {
            return new MayChuDieuKhien.ApprovalResult(false, CheDoQuyen.VIEW_ONLY, "Hết thời gian chờ xác nhận");
        }
    }

    private static String escapeHtmlSimple(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void buildLayout() {
        add(buildSidebar(), BorderLayout.WEST);

        contentContainer.setBackground(ChuDeGiaoDien.BG_APP);
        contentContainer.setBorder(BorderFactory.createEmptyBorder(24, 28, 24, 28));
        contentContainer.add(buildOverviewView(), VIEW_OVERVIEW);
        contentContainer.add(contactsPanel, VIEW_CONTACTS);
        contentContainer.add(mobileQrPanel, VIEW_MOBILE);
        contentContainer.add(buildLanDiscoveryView(), VIEW_LAN);
        contentContainer.add(buildSettingsAndHistoryView(), VIEW_SETTINGS);
        contentContainer.add(aiPanel, VIEW_AI);

        add(contentContainer, BorderLayout.CENTER);
        selectNav(VIEW_OVERVIEW);
    }

    private JPanel buildSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setPreferredSize(new Dimension(244, 0));
        sidebar.setBackground(ChuDeGiaoDien.BG_SIDEBAR);
        sidebar.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, ChuDeGiaoDien.BORDER_SUBTLE));

        JPanel topBox = new JPanel();
        topBox.setOpaque(false);
        topBox.setLayout(new BoxLayout(topBox, BoxLayout.Y_AXIS));
        topBox.setBorder(BorderFactory.createEmptyBorder(22, 16, 16, 16));

        // Clean Royal-Blue Emblem + Dark Slate Wordmark on Pure White Light Sidebar
        JPanel brandRow = new JPanel(new BorderLayout(12, 0));
        brandRow.setOpaque(false);
        brandRow.setAlignmentX(LEFT_ALIGNMENT);
        brandRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));

        JPanel brandMark = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    ChuDeGiaoDien.enableAntialiasing(g2);
                    g2.setPaint(new java.awt.GradientPaint(0, 0, new Color(59, 130, 246), 0, 34, ChuDeGiaoDien.ACCENT));
                    g2.fillRoundRect(0, 2, 34, 34, 10, 10);
                    g2.setColor(Color.WHITE);
                    g2.setStroke(new java.awt.BasicStroke(1.8f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                    g2.drawRoundRect(7, 9, 13, 9, 3, 3);
                    g2.setColor(new Color(219, 234, 254));
                    g2.drawRoundRect(13, 16, 13, 9, 3, 3);
                } finally {
                    g2.dispose();
                }
            }
        };
        brandMark.setOpaque(false);
        brandMark.setPreferredSize(new Dimension(34, 38));
        brandRow.add(brandMark, BorderLayout.WEST);

        JPanel brandText = new JPanel();
        brandText.setOpaque(false);
        brandText.setLayout(new BoxLayout(brandText, BoxLayout.Y_AXIS));
        JLabel brandTitle = new JLabel("Điều Khiển Từ Xa");
        brandTitle.setFont(new java.awt.Font("Segoe UI", java.awt.Font.BOLD, 16));
        brandTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        JLabel brandSub = new JLabel("Điều khiển máy tính từ xa");
        brandSub.setFont(ChuDeGiaoDien.FONT_SMALL);
        brandSub.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        brandText.add(brandTitle);
        brandText.add(brandSub);
        brandRow.add(brandText, BorderLayout.CENTER);

        topBox.add(brandRow);
        topBox.add(Box.createVerticalStrut(26));

        JLabel navSectionLbl = new JLabel("Danh mục chính");
        navSectionLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        navSectionLbl.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        navSectionLbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        navSectionLbl.setAlignmentX(LEFT_ALIGNMENT);
        topBox.add(navSectionLbl);
        topBox.add(Box.createVerticalStrut(8));

        addNavItem(topBox, "Điều khiển từ xa", BieuTuongVector.Kind.OVERVIEW, VIEW_OVERVIEW);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Tài khoản & Thiết bị", BieuTuongVector.Kind.USER_BOOK, VIEW_CONTACTS);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Kết nối Điện thoại", BieuTuongVector.Kind.PHONE, VIEW_MOBILE);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Máy tính quanh đây", BieuTuongVector.Kind.RADAR, VIEW_LAN);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Giám sát & Nhật ký", BieuTuongVector.Kind.LOG, VIEW_SETTINGS);
        topBox.add(Box.createVerticalStrut(4));
        addNavItem(topBox, "Trợ lý AI", BieuTuongVector.Kind.SPARK, VIEW_AI);

        sidebar.add(topBox, BorderLayout.NORTH);

        // Clean Light Account shortcut + Device Card at bottom of white sidebar
        JPanel footerWrap = new JPanel();
        footerWrap.setOpaque(false);
        footerWrap.setLayout(new BoxLayout(footerWrap, BoxLayout.Y_AXIS));
        footerWrap.setBorder(BorderFactory.createEmptyBorder(12, 14, 16, 14));

        SurfaceCard accountCard = new SurfaceCard(new BorderLayout(10, 0), 12, 10);
        accountCard.setSurfaceColors(ChuDeGiaoDien.ACCENT_SURFACE, ChuDeGiaoDien.ACCENT_BORDER);
        accountCard.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        accountCard.setAlignmentX(LEFT_ALIGNMENT);
        JLabel accIcon = new JLabel(BieuTuongVector.of(BieuTuongVector.Kind.USER, ChuDeGiaoDien.ACCENT));
        accIcon.setPreferredSize(new Dimension(18, 18));
        JPanel accTexts = new JPanel();
        accTexts.setOpaque(false);
        accTexts.setLayout(new BoxLayout(accTexts, BoxLayout.Y_AXIS));
        sidebarAccountLabel.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        sidebarAccountLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        sidebarAccountSub.setFont(ChuDeGiaoDien.FONT_SMALL);
        sidebarAccountSub.setForeground(ChuDeGiaoDien.ACCENT_TEXT);
        accTexts.add(sidebarAccountLabel);
        accTexts.add(sidebarAccountSub);
        accountCard.add(accIcon, BorderLayout.WEST);
        accountCard.add(accTexts, BorderLayout.CENTER);
        accountCard.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                selectNav(VIEW_CONTACTS);
            }
        });
        footerWrap.add(accountCard);
        footerWrap.add(Box.createVerticalStrut(10));

        SurfaceCard deviceCard = new SurfaceCard(new BorderLayout(0, 10), 12, 12);
        deviceCard.setSurfaceColors(ChuDeGiaoDien.BG_ELEVATED, ChuDeGiaoDien.BORDER_SUBTLE);
        deviceCard.setAlignmentX(LEFT_ALIGNMENT);
        deviceCard.add(globalHostBadge, BorderLayout.NORTH);

        java.awt.GraphicsConfiguration defGc = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration();
        java.awt.Rectangle defBounds = defGc.getBounds();
        java.awt.geom.AffineTransform defTx = defGc.getDefaultTransform();
        int physW = (int) Math.round(defBounds.width * defTx.getScaleX());
        int physH = (int) Math.round(defBounds.height * defTx.getScaleY());
        JPanel metaStack = new JPanel(new GridLayout(2, 1, 0, 3));
        metaStack.setOpaque(false);

        JPanel metaHostRow = new JPanel(new BorderLayout(6, 0));
        metaHostRow.setOpaque(false);
        JLabel hostKey = new JLabel("Thiết bị");
        hostKey.setFont(ChuDeGiaoDien.FONT_SMALL);
        hostKey.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        JLabel hostVal = new JLabel(TienIchMang.getLocalHostName());
        hostVal.setFont(new java.awt.Font("Consolas", java.awt.Font.PLAIN, 12));
        hostVal.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        metaHostRow.add(hostKey, BorderLayout.CENTER);
        metaHostRow.add(hostVal, BorderLayout.EAST);

        JPanel metaResRow = new JPanel(new BorderLayout(6, 0));
        metaResRow.setOpaque(false);
        JLabel resKey = new JLabel("Màn hình");
        resKey.setFont(ChuDeGiaoDien.FONT_SMALL);
        resKey.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        JLabel resVal = new JLabel(physW + " × " + physH);
        resVal.setFont(new java.awt.Font("Consolas", java.awt.Font.PLAIN, 12));
        resVal.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        metaResRow.add(resKey, BorderLayout.CENTER);
        metaResRow.add(resVal, BorderLayout.EAST);

        metaStack.add(metaHostRow);
        metaStack.add(metaResRow);
        deviceCard.add(metaStack, BorderLayout.CENTER);

        footerWrap.add(deviceCard);
        sidebar.add(footerWrap, BorderLayout.SOUTH);
        return sidebar;
    }

    private void updateSidebarAccountUi(QuanLyCsdlSql.AccountInfo account) {
        if (account != null) {
            sidebarAccountLabel.setText(account.fullName());
            sidebarAccountSub.setText("Đã đăng nhập • Mở thiết bị");
            headerLoginBtn.setText(account.fullName());
            recentPeersStore.setAccountScope(account.accountId());
        } else {
            sidebarAccountLabel.setText("Chưa đăng nhập");
            sidebarAccountSub.setText("Nhấn để đăng nhập");
            headerLoginBtn.setText("Đăng nhập");
            recentPeersStore.setAccountScope(null);
        }
        refreshRecentPeersCombo();
    }

    public void applyContactsPreviewState() {
        if (contactsPanel != null) {
            contactsPanel.applyContactsPreviewStateForScreenshot();
            updateSidebarAccountUi(contactsPanel.getCurrentAccount());
        }
    }

    private void addNavItem(JPanel parent, String title, BieuTuongVector.Kind iconKind, String viewKey) {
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
            if (discoveredHosts.isEmpty() || (System.currentTimeMillis() - lastLanScanCompletedMs) > 12_000L) {
                triggerLanScan();
            }
        }
        contentCards.show(contentContainer, viewKey);
    }

    private JPanel buildOverviewView() {
        JPanel root = new JPanel(new BorderLayout(0, 18));
        root.setOpaque(false);

        // Clean full-light top header — quiet secondary actions so nothing clashes with main CTA
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));

        JLabel h1 = new JLabel("Điều khiển & Hỗ trợ từ xa");
        h1.setFont(ChuDeGiaoDien.FONT_TITLE);
        h1.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        h1.setAlignmentX(LEFT_ALIGNMENT);
        JLabel sub = new JLabel("Kết nối nhanh máy tính & điện thoại qua LAN hoặc Internet (AES-256)");
        sub.setFont(ChuDeGiaoDien.FONT_BODY);
        sub.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        sub.setAlignmentX(LEFT_ALIGNMENT);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(3));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        ModernButton mobileQrQuickBtn = new ModernButton(
                "Quét QR Điện thoại", BieuTuongVector.of(BieuTuongVector.Kind.PHONE), ButtonVariant.SECONDARY);
        mobileQrQuickBtn.addActionListener(e -> {
            if (hostServer != null && !hostServer.isRunning()) {
                startHostServer();
            }
            selectNav(VIEW_MOBILE);
        });

        ModernButton quickSelfTestBtn = new ModernButton(
                "Chạy thử 1 máy", BieuTuongVector.of(BieuTuongVector.Kind.PLAY), ButtonVariant.SECONDARY);
        quickSelfTestBtn.addActionListener(e -> prepareSingleMachineDemo());

        headerLoginBtn.setToolTipText("Mở màn hình Tài khoản & Thiết bị");
        headerLoginBtn.addActionListener(e -> selectNav(VIEW_CONTACTS));

        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        headerRight.setOpaque(false);
        headerRight.add(headerLoginBtn);
        headerRight.add(mobileQrQuickBtn);
        headerRight.add(quickSelfTestBtn);
        header.add(headerRight, BorderLayout.EAST);

        root.add(header, BorderLayout.NORTH);

        // Two balanced floating white cards
        JPanel dualCards = new JPanel(new GridLayout(1, 2, 20, 0));
        dualCards.setOpaque(false);
        dualCards.add(buildHostIdentityCard());
        dualCards.add(buildClientConnectCard());
        root.add(dualCards, BorderLayout.CENTER);

        // 3 independent, 100% overlap-proof summary mini-cards at the bottom
        root.add(buildBottomSummaryCardsRow(), BorderLayout.SOUTH);
        return root;
    }

    private SurfaceCard buildHostIdentityCard() {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 16), 16, 22);

        JPanel top = new JPanel(new BorderLayout(12, 0));
        top.setOpaque(false);

        JPanel headLeft = new JPanel(new BorderLayout(12, 0));
        headLeft.setOpaque(false);
        headLeft.add(new ChuDeGiaoDien.IconBadge(
                BieuTuongVector.Kind.SHIELD,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT
        ), BorderLayout.WEST);

        JPanel titleCol = new JPanel();
        titleCol.setOpaque(false);
        titleCol.setLayout(new BoxLayout(titleCol, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Máy tính của bạn");
        title.setFont(ChuDeGiaoDien.FONT_SECTION);
        title.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        title.setAlignmentX(LEFT_ALIGNMENT);
        JLabel hint = new JLabel("Gửi Địa chỉ và Mã PIN này cho người hỗ trợ");
        hint.setFont(ChuDeGiaoDien.FONT_SMALL);
        hint.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        hint.setAlignmentX(LEFT_ALIGNMENT);
        titleCol.add(title);
        titleCol.add(Box.createVerticalStrut(2));
        titleCol.add(hint);
        headLeft.add(titleCol, BorderLayout.CENTER);

        top.add(headLeft, BorderLayout.CENTER);
        top.add(cardHostBadge, BorderLayout.EAST);
        card.add(top, BorderLayout.NORTH);

        JPanel midStack = new JPanel(new GridBagLayout());
        midStack.setOpaque(false);
        GridBagConstraints mc = new GridBagConstraints();
        mc.gridx = 0;
        mc.weightx = 1.0;
        mc.fill = GridBagConstraints.HORIZONTAL;

        // Clean unified light credential showcase box (IP | PIN side-by-side + 2 quick action buttons)
        SurfaceCard credCard = new SurfaceCard(new BorderLayout(0, 14), 12, 18);
        credCard.setSurfaceColors(ChuDeGiaoDien.BG_ELEVATED, ChuDeGiaoDien.BORDER_SUBTLE);

        JPanel numbersGrid = new JPanel(new GridLayout(1, 2, 16, 0));
        numbersGrid.setOpaque(false);

        JPanel ipCol = new JPanel();
        ipCol.setOpaque(false);
        ipCol.setLayout(new BoxLayout(ipCol, BoxLayout.Y_AXIS));
        ipCol.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, ChuDeGiaoDien.BORDER_SUBTLE));
        JLabel ipCaption = new JLabel("Địa chỉ IP của bạn");
        ipCaption.setFont(ChuDeGiaoDien.FONT_SMALL);
        ipCaption.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        ipCaption.setAlignmentX(LEFT_ALIGNMENT);
        displayIpLabel.setFont(new java.awt.Font("Consolas", java.awt.Font.BOLD, 20));
        displayIpLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        displayIpLabel.setAlignmentX(LEFT_ALIGNMENT);
        ipCol.add(ipCaption);
        ipCol.add(Box.createVerticalStrut(6));
        ipCol.add(displayIpLabel);

        JPanel pinCol = new JPanel();
        pinCol.setOpaque(false);
        pinCol.setLayout(new BoxLayout(pinCol, BoxLayout.Y_AXIS));
        JLabel pinCaption = new JLabel("Mật khẩu PIN (6 số)");
        pinCaption.setFont(ChuDeGiaoDien.FONT_SMALL);
        pinCaption.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        pinCaption.setAlignmentX(LEFT_ALIGNMENT);
        displayPinLabel.setFont(new java.awt.Font("Consolas", java.awt.Font.BOLD, 20));
        displayPinLabel.setForeground(ChuDeGiaoDien.ACCENT);
        displayPinLabel.setAlignmentX(LEFT_ALIGNMENT);
        pinCol.add(pinCaption);
        pinCol.add(Box.createVerticalStrut(6));
        pinCol.add(displayPinLabel);

        numbersGrid.add(ipCol);
        numbersGrid.add(pinCol);
        credCard.add(numbersGrid, BorderLayout.CENTER);

        JPanel credActions = new JPanel(new GridLayout(1, 2, 10, 0));
        credActions.setOpaque(false);
        copyHostBtn.setToolTipText("Sao chép trọn bộ Địa chỉ và Mã PIN để gửi qua Zalo/Messenger");
        copyHostBtn.addActionListener(e -> copyHostCredentials());
        credActions.add(copyHostBtn);

        ModernButton newPinBtn = new ModernButton("Đổi mã PIN mới", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.SECONDARY);
        newPinBtn.addActionListener(e -> {
            if (hostServer != null) {
                String pin = hostServer.regeneratePin();
                displayPinLabel.setText(TienIchMang.formatPin(pin));
                if (mobileQrPanel != null) {
                    mobileQrPanel.refreshQrAndState();
                }
            }
        });
        credActions.add(newPinBtn);
        credCard.add(credActions, BorderLayout.SOUTH);

        mc.gridy = 0;
        mc.insets = new Insets(0, 0, 16, 0);
        midStack.add(credCard, mc);

        // Cross-network Internet address group
        JPanel internetGroup = new JPanel(new BorderLayout(0, 6));
        internetGroup.setOpaque(false);
        JLabel internetLbl = new JLabel("Kết nối khác mạng Wi-Fi / Internet");
        internetLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        internetLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        internetGroup.add(internetLbl, BorderLayout.NORTH);

        JPanel internetRow = new JPanel(new BorderLayout(8, 0));
        internetRow.setOpaque(false);
        internetRow.add(internetDomainField, BorderLayout.CENTER);
        toggleInternetBtn.addActionListener(e -> toggleInternetTunnel());
        internetRow.add(toggleInternetBtn, BorderLayout.EAST);
        internetGroup.add(internetRow, BorderLayout.CENTER);

        mc.gridy = 1;
        mc.insets = new Insets(0, 0, 0, 0);
        midStack.add(internetGroup, mc);

        JPanel northWrap = new JPanel(new BorderLayout());
        northWrap.setOpaque(false);
        northWrap.add(midStack, BorderLayout.NORTH);
        card.add(northWrap, BorderLayout.CENTER);

        // Card footer: Permission selector + Host service toggle
        JPanel footer = new JPanel(new BorderLayout(10, 0));
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, ChuDeGiaoDien.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(14, 0, 0, 0)
        ));

        JPanel permWrap = new JPanel(new BorderLayout(8, 0));
        permWrap.setOpaque(false);
        JLabel permCaption = new JLabel("Quyền hạn:");
        permCaption.setFont(ChuDeGiaoDien.FONT_BODY);
        permCaption.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        permWrap.add(permCaption, BorderLayout.WEST);

        ChuDeGiaoDien.styleComboBox(hostPermissionCombo, ChuDeGiaoDien.FONT_BODY);
        hostPermissionCombo.setPreferredSize(new Dimension(180, 40));
        hostPermissionCombo.addActionListener(e -> {
            if (!updatingPermCombo && hostServer != null) {
                CheDoQuyen selected = (CheDoQuyen) hostPermissionCombo.getSelectedItem();
                hostServer.setPermissionMode(selected);
            }
        });
        permWrap.add(hostPermissionCombo, BorderLayout.CENTER);
        footer.add(permWrap, BorderLayout.CENTER);

        toggleHostBtnOverview.addActionListener(e -> toggleHostServer());
        footer.add(toggleHostBtnOverview, BorderLayout.EAST);

        card.add(footer, BorderLayout.SOUTH);
        return card;
    }

    private SurfaceCard buildClientConnectCard() {
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 16), 16, 22);

        JPanel top = new JPanel(new BorderLayout(12, 0));
        top.setOpaque(false);

        JPanel headLeft = new JPanel(new BorderLayout(12, 0));
        headLeft.setOpaque(false);
        headLeft.add(new ChuDeGiaoDien.IconBadge(
                BieuTuongVector.Kind.CONNECT,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT
        ), BorderLayout.WEST);

        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Điều khiển máy đối tác");
        title.setFont(ChuDeGiaoDien.FONT_SECTION);
        title.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        title.setAlignmentX(LEFT_ALIGNMENT);
        JLabel hint = new JLabel("Nhập địa chỉ hoặc dán nhanh từ tin nhắn");
        hint.setFont(ChuDeGiaoDien.FONT_SMALL);
        hint.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        hint.setAlignmentX(LEFT_ALIGNMENT);
        titles.add(title);
        titles.add(Box.createVerticalStrut(2));
        titles.add(hint);
        headLeft.add(titles, BorderLayout.CENTER);
        top.add(headLeft, BorderLayout.CENTER);

        ModernButton pickLanBtn = new ModernButton("Tìm quanh đây", BieuTuongVector.of(BieuTuongVector.Kind.RADAR), ButtonVariant.SECONDARY);
        pickLanBtn.addActionListener(e -> selectNav(VIEW_LAN));
        top.add(pickLanBtn, BorderLayout.EAST);

        card.add(top, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        // Field 1: Target IP / Tunnel Domain + inline Quick Paste button
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 5, 0);
        JLabel ipLbl = new JLabel("Địa chỉ IP LAN hoặc Mã xuyên mạng của đối tác");
        ipLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        ipLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        form.add(ipLbl, gbc);

        gbc.gridy = 1;
        gbc.insets = new Insets(0, 0, 14, 0);
        JPanel ipInputRow = new JPanel(new BorderLayout(8, 0));
        ipInputRow.setOpaque(false);
        installAutoSplitPasteListener();
        ipInputRow.add(targetIpField, BorderLayout.CENTER);
        quickPasteBtn.setToolTipText("Tự động tách Địa chỉ IP / Mã xuyên mạng, Cổng và PIN từ nội dung vừa Copy");
        quickPasteBtn.addActionListener(e -> pasteCredentialsFromClipboard());
        ipInputRow.add(quickPasteBtn, BorderLayout.EAST);
        form.add(ipInputRow, gbc);

        // Field 2: TCP Port + 6-Digit PIN side by side
        gbc.gridy = 2;
        gbc.gridx = 0;
        gbc.gridwidth = 1;
        gbc.weightx = 0.34;
        gbc.insets = new Insets(0, 0, 5, 12);
        JLabel portLbl = new JLabel("Cổng kết nối");
        portLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        portLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        form.add(portLbl, gbc);

        gbc.gridx = 1;
        gbc.weightx = 0.66;
        gbc.insets = new Insets(0, 0, 5, 0);
        JLabel pinLbl = new JLabel("Mật khẩu PIN đối tác (6 chữ số)");
        pinLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        pinLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        form.add(pinLbl, gbc);

        gbc.gridy = 3;
        gbc.gridx = 0;
        gbc.weightx = 0.34;
        gbc.insets = new Insets(0, 0, 14, 12);
        form.add(targetPortField, gbc);

        gbc.gridx = 1;
        gbc.weightx = 0.66;
        gbc.insets = new Insets(0, 0, 14, 0);
        targetPinField.setFont(ChuDeGiaoDien.FONT_MONO_MEDIUM);
        targetPinField.addActionListener(e -> initiateClientConnection());
        form.add(targetPinField, gbc);

        // Field 3: Full-width Recent Devices Address Book
        gbc.gridy = 4;
        gbc.gridx = 0;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 5, 0);
        JLabel recentLbl = new JLabel("Chọn nhanh thiết bị đã kết nối gần đây");
        recentLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        recentLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        form.add(recentLbl, gbc);

        gbc.gridy = 5;
        gbc.insets = new Insets(0, 0, 14, 0);
        ChuDeGiaoDien.styleComboBox(recentPeersCombo, ChuDeGiaoDien.FONT_BODY);
        recentPeersCombo.setPreferredSize(new Dimension(260, 40));
        recentPeersCombo.addActionListener(e -> onRecentPeerSelected());
        form.add(recentPeersCombo, gbc);

        // Field 4: View-only checkbox
        gbc.gridy = 6;
        gbc.insets = new Insets(2, 0, 0, 0);
        ChuDeGiaoDien.styleCheckBox(clientViewOnlyCheck);
        form.add(clientViewOnlyCheck, gbc);

        JPanel formNorthWrap = new JPanel(new BorderLayout());
        formNorthWrap.setOpaque(false);
        formNorthWrap.add(form, BorderLayout.NORTH);
        card.add(formNorthWrap, BorderLayout.CENTER);

        // Full-width Primary CTA Button (THE ONLY SOLID BLUE BUTTON ON THE HOME SCREEN!)
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, ChuDeGiaoDien.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(14, 0, 0, 0)
        ));
        connectBtn.setBorder(BorderFactory.createEmptyBorder(11, 20, 11, 20));
        connectBtn.setFont(new java.awt.Font("Segoe UI", java.awt.Font.BOLD, 14));
        connectBtn.addActionListener(e -> initiateClientConnection());
        footer.add(connectBtn, BorderLayout.CENTER);

        card.add(footer, BorderLayout.SOUTH);
        return card;
    }

    /**
     * 3 independent, isolated summary cards in a GridLayout(1, 3, 20, 0).
     * Each card clips inside BorderLayout.CENTER so dynamic strings can NEVER collide or overlap!
     */
    private JPanel buildBottomSummaryCardsRow() {
        JPanel row = new JPanel(new GridLayout(1, 3, 20, 0));
        row.setOpaque(false);

        statSessionLabel.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        statSessionLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        row.add(createSummaryMiniCard(
                BieuTuongVector.Kind.SERVER,
                ChuDeGiaoDien.STATUS_LIVE_BG,
                ChuDeGiaoDien.STATUS_LIVE_BORDER,
                ChuDeGiaoDien.STATUS_LIVE,
                "Trạng thái dịch vụ",
                statSessionLabel
        ));

        JLabel securityVal = new JLabel("AES-256-GCM • Riêng tư • VoIP");
        securityVal.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        securityVal.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        row.add(createSummaryMiniCard(
                BieuTuongVector.Kind.SHIELD,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT,
                "Bảo mật & Tính năng",
                securityVal
        ));

        statSpeedLabel.setFont(new java.awt.Font("Consolas", java.awt.Font.BOLD, 13));
        statSpeedLabel.setForeground(ChuDeGiaoDien.ACCENT);
        row.add(createSummaryMiniCard(
                BieuTuongVector.Kind.RADAR,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT,
                "Băng thông & Độ trễ",
                statSpeedLabel
        ));

        return row;
    }

    private static SurfaceCard createSummaryMiniCard(
            BieuTuongVector.Kind iconKind,
            Color badgeBg,
            Color badgeBorder,
            Color iconColor,
            String caption,
            JLabel valueLabel) {
        SurfaceCard mini = new SurfaceCard(new BorderLayout(12, 0), 14, 14);
        mini.add(new ChuDeGiaoDien.IconBadge(iconKind, badgeBg, badgeBorder, iconColor), BorderLayout.WEST);

        JPanel textCol = new JPanel(new GridLayout(2, 1, 0, 2));
        textCol.setOpaque(false);
        JLabel cap = new JLabel(caption);
        cap.setFont(ChuDeGiaoDien.FONT_SMALL);
        cap.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        textCol.add(cap);
        textCol.add(valueLabel);

        mini.add(textCol, BorderLayout.CENTER);
        return mini;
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
        h1.setFont(ChuDeGiaoDien.FONT_TITLE);
        h1.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        lanScanStatusLabel.setFont(ChuDeGiaoDien.FONT_BODY);
        lanScanStatusLabel.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(lanScanStatusLabel);
        topBar.add(titles, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.setOpaque(false);
        lanScanBtn.addActionListener(e -> triggerLanScan());
        actions.add(lanScanBtn);

        JTable table = new JTable(lanTableModel);
        ChuDeGiaoDien.styleTable(table, 1, 4);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        ModernButton useSelectedBtn = new ModernButton(
                "Chọn & Kết nối máy này", BieuTuongVector.of(BieuTuongVector.Kind.CONNECT), ButtonVariant.PRIMARY);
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
        JLabel h1 = new JLabel("Giám sát, Cài đặt & Nhật ký");
        h1.setFont(ChuDeGiaoDien.FONT_TITLE);
        h1.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        h1.setAlignmentX(LEFT_ALIGNMENT);
        JLabel sub = new JLabel("Biểu đồ băng thông thời gian thực, tùy chỉnh bảo mật, trò chuyện và xuất lịch sử kết nối");
        sub.setFont(ChuDeGiaoDien.FONT_BODY);
        sub.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        sub.setAlignmentX(LEFT_ALIGNMENT);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        JPanel topActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        topActions.setOpaque(false);
        ModernButton openDownloadsBtn = new ModernButton(
                "Thư mục tệp nhận", BieuTuongVector.of(BieuTuongVector.Kind.FOLDER), ButtonVariant.SECONDARY);
        openDownloadsBtn.addActionListener(e -> openDownloadsFolder());
        topActions.add(openDownloadsBtn);

        ModernButton exportCsvBtn = new ModernButton(
                "Xuất Excel (.csv)", BieuTuongVector.of(BieuTuongVector.Kind.LOG), ButtonVariant.PRIMARY);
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

        ChuDeGiaoDien.styleCheckBox(requirePinCheck);
        requirePinCheck.setAlignmentX(LEFT_ALIGNMENT);
        requirePinCheck.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        requirePinCheck.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.setRequirePin(requirePinCheck.isSelected());
            }
        });
        settingsBox.add(requirePinCheck);
        settingsBox.add(Box.createVerticalStrut(8));

        ChuDeGiaoDien.styleCheckBox(manualApprovalCheck);
        manualApprovalCheck.setAlignmentX(LEFT_ALIGNMENT);
        manualApprovalCheck.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        manualApprovalCheck.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.setAskManualApproval(manualApprovalCheck.isSelected());
            }
        });
        settingsBox.add(manualApprovalCheck);
        settingsBox.add(Box.createVerticalStrut(12));

        JPanel portRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        portRow.setOpaque(false);
        portRow.setAlignmentX(LEFT_ALIGNMENT);

        JLabel portLbl = new JLabel("Cổng máy chủ:");
        portLbl.setFont(ChuDeGiaoDien.FONT_BODY);
        portLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        portRow.add(portLbl);
        hostPortField.setPreferredSize(new Dimension(82, 36));
        portRow.add(hostPortField);
        applyHostPortBtn.setToolTipText("Đổi cổng lắng nghe TCP của máy chủ (1024 - 65535)");
        applyHostPortBtn.addActionListener(e -> applyHostPortChange());
        portRow.add(applyHostPortBtn);
        settingsBox.add(portRow);
        settingsBox.add(Box.createVerticalStrut(10));

        JPanel peerActionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        peerActionsRow.setOpaque(false);
        peerActionsRow.setAlignmentX(LEFT_ALIGNMENT);

        hostVoiceCallBtn.setEnabled(false);
        hostVoiceCallBtn.addActionListener(e -> toggleHostVoiceFromUi());
        peerActionsRow.add(hostVoiceCallBtn);

        disconnectPeerBtn.setEnabled(false);
        disconnectPeerBtn.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.disconnectActiveClient("Máy chủ đã ngắt kết nối");
            }
        });
        peerActionsRow.add(disconnectPeerBtn);

        settingsBox.add(peerActionsRow);
        settingsCard.add(settingsBox, BorderLayout.CENTER);

        // Live throughput chart card above the activity log in Monitoring & Settings tab
        SurfaceCard monitorChartCard = new SurfaceCard(new BorderLayout(0, 8), 14, 16);
        JLabel chartHead = new JLabel("Biểu đồ băng thông luồng hình ảnh (60 giây gần nhất)");
        chartHead.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        chartHead.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        monitorChartCard.add(chartHead, BorderLayout.NORTH);
        throughputChart.setPreferredSize(new Dimension(480, 118));
        monitorChartCard.add(throughputChart, BorderLayout.CENTER);

        JPanel topLeftStack = new JPanel(new BorderLayout(0, 14));
        topLeftStack.setOpaque(false);
        topLeftStack.add(settingsCard, BorderLayout.NORTH);
        topLeftStack.add(monitorChartCard, BorderLayout.CENTER);

        leftCol.add(topLeftStack, BorderLayout.NORTH);

        // Activity log table
        JTable logTable = new JTable(logTableModel);
        ChuDeGiaoDien.styleTable(logTable, 0);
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

        hostCollabPanel.setPreferredSize(new Dimension(316, 0));
        root.add(hostCollabPanel, BorderLayout.EAST);

        return root;
    }

    private void wireAuditLogSubscription() {
        for (KhoNhatKyHeThong.LogEntry e : auditLog.snapshot()) {
            logTableModel.addRow(new Object[]{e.time(), e.category(), e.peer(), e.message()});
        }
        auditLog.addListener(entry -> {
            dbManager.recordAuditLogAsync(null, entry.category(), entry.peer(), entry.message());
            anomalyEngine.analyzeAuditEntry(entry);
            SwingUtilities.invokeLater(() -> {
                logTableModel.insertRow(0, new Object[]{entry.time(), entry.category(), entry.peer(), entry.message()});
                while (logTableModel.getRowCount() > MAX_LOG_TABLE_ROWS) {
                    logTableModel.removeRow(logTableModel.getRowCount() - 1);
                }
            });
        });
        auditLog.log("Khởi động", TienIchMang.getLocalHostName(), "Ứng dụng Điều Khiển Từ Xa đã sẵn sàng");
    }

    private void toggleHostVoiceFromUi() {
        if (hostServer == null || !hostServer.hasConnectedClient()) {
            JOptionPane.showMessageDialog(this,
                    "Hãy kết nối với một máy tính đối tác trước khi bật Đàm thoại giọng nói 2 chiều.",
                    "Chưa có phiên máy tính", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        hostServer.toggleHostVoiceCall();
    }

    private void toggleHostServer() {
        if (hostServer == null) {
            return;
        }
        if (hostServer.hasAnyRemoteController()) {
            hostServer.disconnectActiveClient("Máy chủ đã ngắt kết nối với đối tác");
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

    private void applyHostPortChange() {
        if (hostServer == null) {
            return;
        }
        if (hostServer.hasAnyRemoteController()) {
            JOptionPane.showMessageDialog(this,
                    "Vui lòng ngắt kết nối đối tác hiện tại trước khi đổi cổng máy chủ.",
                    "Đang có phiên hoạt động", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int newPort;
        try {
            newPort = Integer.parseInt(hostPortField.getText().trim());
            if (newPort < 1024 || newPort > 65535) {
                JOptionPane.showMessageDialog(this, "Cổng TCP phải nằm trong khoảng 1024 - 65535.", "Cổng không hợp lệ", JOptionPane.WARNING_MESSAGE);
                return;
            }
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Cổng kết nối phải là số nguyên (ví dụ: 9500).", "Kiểm tra lại cổng", JOptionPane.WARNING_MESSAGE);
            return;
        }
        boolean wasRunning = hostServer.isRunning();
        int oldPort = hostServer.getListenPort();
        if (wasRunning && oldPort == newPort) {
            flashButtonFeedback(applyHostPortBtn, "Đang dùng :" + newPort, "Áp dụng cổng");
            return;
        }
        try {
            if (wasRunning) {
                hostServer.stop();
            }
            hostServer.start(newPort);
            flashButtonFeedback(applyHostPortBtn, "Đã mở :" + newPort, "Áp dụng cổng");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Không thể mở cổng " + newPort + ": " + ex.getMessage(),
                    "Cổng đang bận", JOptionPane.ERROR_MESSAGE);
            if (wasRunning && !hostServer.isRunning()) {
                try {
                    hostServer.start(oldPort);
                    hostPortField.setText(String.valueOf(oldPort));
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void syncHostCollabCapabilities() {
        boolean desktop = hostServer != null && hostServer.hasConnectedClient();
        boolean mobile = hostServer != null && hostServer.getMobileGateway().hasActiveMobileClient();
        boolean any = desktop || mobile;
        hostCollabPanel.setSessionCapabilities(any, any, desktop, desktop);
        disconnectPeerBtn.setEnabled(any);
        hostVoiceCallBtn.setEnabled(desktop);
        hostPortField.setEditable(!any);
        applyHostPortBtn.setEnabled(!any);
        if (!desktop) {
            hostVoiceCallBtn.setVariant(ButtonVariant.SECONDARY);
            hostVoiceCallBtn.setText("Đàm thoại Mic");
        }
    }

    private void updateHostStateUi(MayChuDieuKhien.State state, String detail) {
        switch (state) {
            case STOPPED -> {
                globalHostBadge.updateStatus("Đang tạm tắt", ChuDeGiaoDien.TEXT_MUTED);
                cardHostBadge.updateStatus("Đang tắt", ChuDeGiaoDien.TEXT_MUTED);
                toggleHostBtnOverview.setText("Bật dịch vụ");
                toggleHostBtnOverview.setVariant(ButtonVariant.ACCENT);
                syncHostCollabCapabilities();
            }
            case LISTENING -> {
                globalHostBadge.updateStatus("Sẵn sàng kết nối", ChuDeGiaoDien.STATUS_LIVE);
                cardHostBadge.updateStatus("Đang mở :" + hostServer.getListenPort(), ChuDeGiaoDien.STATUS_LIVE);
                toggleHostBtnOverview.setText("Tạm dừng");
                toggleHostBtnOverview.setVariant(ButtonVariant.SECONDARY);
                syncHostCollabCapabilities();
            }
            case CONNECTED -> {
                globalHostBadge.updateStatus("Đang được điều khiển", ChuDeGiaoDien.STATUS_LIVE);
                cardHostBadge.updateStatus("Đang có đối tác kết nối", ChuDeGiaoDien.STATUS_LIVE);
                toggleHostBtnOverview.setText("Ngắt kết nối");
                toggleHostBtnOverview.setVariant(ButtonVariant.DANGER);
                syncHostCollabCapabilities();
                hostCollabPanel.appendSystemNotice("Đã kết nối với " + hostServer.getConnectedPeerName());
            }
        }
    }

    private void prepareSingleMachineDemo() {
        if (hostServer != null && !hostServer.isRunning()) {
            startHostServer();
            if (!hostServer.isRunning()) {
                return;
            }
        }
        targetIpField.setText("127.0.0.1");
        int effectivePort = (hostServer != null && hostServer.isRunning())
                ? hostServer.getListenPort()
                : MayChuDieuKhien.DEFAULT_TCP_PORT;
        targetPortField.setText(String.valueOf(effectivePort));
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
        DichVuRelayTuHost relay = hostServer.getRelayClient();
        DichVuXuyenMang tunnel = hostServer.getInternetTunnel();
        if (relay.isActive() || !relay.getCurrentDomain().isBlank()
                || tunnel.isActive() || !tunnel.getCurrentDomain().isBlank()
                || !toggleInternetBtn.isEnabled()) {
            tunnelGeneration.incrementAndGet();
            relay.stop();
            tunnel.stop();
            hostServer.notifyTunnelChanged();
            internetDomainField.setText("");
            toggleInternetBtn.setText("Bật xuyên mạng");
            toggleInternetBtn.setVariant(ButtonVariant.SECONDARY);
            toggleInternetBtn.setEnabled(true);
            auditLog.log("Xuyên mạng", "Internet", "Đã tắt địa chỉ kết nối xuyên mạng");
            if (mobileQrPanel != null) {
                mobileQrPanel.setTunnelStartingUi(false);
            }
            return;
        }

        if (!hostServer.isRunning()) {
            startHostServer();
        }
        String relayBaseUrl = hostServer.getConfiguredRelayUrl();
        final long gen = tunnelGeneration.incrementAndGet();
        DichVuXuyenMang.TunnelObserver observer = new DichVuXuyenMang.TunnelObserver() {
            @Override
            public void onTunnelStarting() {
                if (tunnelGeneration.get() != gen) {
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    if (tunnelGeneration.get() != gen) {
                        return;
                    }
                    toggleInternetBtn.setEnabled(false);
                    toggleInternetBtn.setText("Đang tạo mã...");
                    internetDomainField.setText(relayBaseUrl.isBlank()
                            ? "Đang cấp địa chỉ xuyên mạng..."
                            : "Đang mở phòng trên máy chủ Relay...");
                    if (mobileQrPanel != null && relayBaseUrl.isBlank()) {
                        mobileQrPanel.setTunnelStartingUi(true);
                    }
                });
            }

            @Override
            public void onTunnelActive(String publicDomain, String httpsUrl) {
                if (tunnelGeneration.get() != gen) {
                    return;
                }
                hostServer.notifyTunnelChanged();
                SwingUtilities.invokeLater(() -> {
                    if (tunnelGeneration.get() != gen) {
                        return;
                    }
                    internetDomainField.setText(httpsUrl.regionMatches(true, 0, "http://", 0, 7) ? httpsUrl : publicDomain);
                    toggleInternetBtn.setEnabled(true);
                    toggleInternetBtn.setText("Tắt xuyên mạng");
                    toggleInternetBtn.setVariant(ButtonVariant.DANGER);
                    auditLog.log(relayBaseUrl.isBlank() ? "Xuyên mạng" : "Relay tự host", publicDomain,
                            "Đã bật kết nối xuyên mạng — Bấm Sao chép gửi cho máy kia");
                    if (mobileQrPanel != null && relayBaseUrl.isBlank()) {
                        mobileQrPanel.setTunnelStartingUi(false);
                    }
                });
            }

            @Override
            public void onTunnelError(String reason) {
                if (tunnelGeneration.get() != gen) {
                    return;
                }
                hostServer.notifyTunnelChanged();
                SwingUtilities.invokeLater(() -> {
                    if (tunnelGeneration.get() != gen) {
                        return;
                    }
                    internetDomainField.setText("");
                    toggleInternetBtn.setEnabled(true);
                    toggleInternetBtn.setText("Bật xuyên mạng");
                    toggleInternetBtn.setVariant(ButtonVariant.SECONDARY);
                    auditLog.log("Lỗi xuyên mạng", "Internet", reason);
                    if (mobileQrPanel != null && relayBaseUrl.isBlank()) {
                        mobileQrPanel.setTunnelStartingUi(false);
                    }
                });
            }

            @Override
            public void onTunnelStopped() {
                if (tunnelGeneration.get() != gen) {
                    return;
                }
                hostServer.notifyTunnelChanged();
                SwingUtilities.invokeLater(() -> {
                    if (tunnelGeneration.get() != gen) {
                        return;
                    }
                    internetDomainField.setText("");
                    toggleInternetBtn.setEnabled(true);
                    toggleInternetBtn.setText("Bật xuyên mạng");
                    toggleInternetBtn.setVariant(ButtonVariant.SECONDARY);
                    if (mobileQrPanel != null && relayBaseUrl.isBlank()) {
                        mobileQrPanel.setTunnelStartingUi(false);
                    }
                });
            }
        };

        if (!relayBaseUrl.isBlank()) {
            relay.startAsync(relayBaseUrl, hostServer::acceptRelayDesktopClient, observer);
            return;
        }
        if (!hostServer.isRunning() || !hostServer.getMobileGateway().isRunning()) {
            JOptionPane.showMessageDialog(this,
                    "Cổng Web di động chưa mở nên chưa thể tạo đường truyền xuyên mạng.\n"
                            + "Hãy sang mục \"Kết nối Điện thoại\" để bật cổng Web trước.",
                    "Chưa bật cổng Web", JOptionPane.WARNING_MESSAGE);
            return;
        }
        tunnel.startAsync(hostServer.getMobileGateway().getListenPort(), observer);
    }

    private void toggleMobileQrTunnel() {
        if (hostServer == null) {
            return;
        }
        DichVuXuyenMang tunnel = hostServer.getInternetTunnel();
        if (tunnel.isActive() || !tunnel.getCurrentDomain().isBlank()) {
            tunnelGeneration.incrementAndGet();
            tunnel.stop();
            hostServer.notifyTunnelChanged();
            if (hostServer.getRelayClient().getCurrentDomain().isBlank()) {
                internetDomainField.setText("");
                toggleInternetBtn.setText("Bật xuyên mạng");
                toggleInternetBtn.setVariant(ButtonVariant.SECONDARY);
                toggleInternetBtn.setEnabled(true);
            }
            if (mobileQrPanel != null) {
                mobileQrPanel.setTunnelStartingUi(false);
            }
            return;
        }
        if (!hostServer.isRunning()) {
            startHostServer();
        }
        if (!hostServer.isRunning() || !hostServer.getMobileGateway().isRunning()) {
            JOptionPane.showMessageDialog(this,
                    "Cổng Web di động chưa mở nên chưa thể tạo mã QR 4G.",
                    "Chưa bật cổng Web", JOptionPane.WARNING_MESSAGE);
            return;
        }
        final long gen = tunnelGeneration.incrementAndGet();
        tunnel.startAsync(hostServer.getMobileGateway().getListenPort(), new DichVuXuyenMang.TunnelObserver() {
            @Override
            public void onTunnelStarting() {
                if (tunnelGeneration.get() == gen) {
                    SwingUtilities.invokeLater(() -> {
                        if (mobileQrPanel != null) {
                            mobileQrPanel.setTunnelStartingUi(true);
                        }
                    });
                }
            }

            @Override
            public void onTunnelActive(String publicDomain, String httpsUrl) {
                if (tunnelGeneration.get() == gen) {
                    hostServer.notifyTunnelChanged();
                    SwingUtilities.invokeLater(() -> {
                        if (mobileQrPanel != null) {
                            mobileQrPanel.setTunnelStartingUi(false);
                        }
                        if (hostServer.getRelayClient().getCurrentDomain().isBlank()) {
                            internetDomainField.setText(httpsUrl.regionMatches(true, 0, "http://", 0, 7) ? httpsUrl : publicDomain);
                            toggleInternetBtn.setEnabled(true);
                            toggleInternetBtn.setText("Tắt xuyên mạng");
                            toggleInternetBtn.setVariant(ButtonVariant.DANGER);
                        }
                        auditLog.log("QR 4G", publicDomain, "Đã bật mã QR 4G cho điện thoại");
                    });
                }
            }

            @Override
            public void onTunnelError(String reason) {
                if (tunnelGeneration.get() == gen) {
                    SwingUtilities.invokeLater(() -> {
                        if (mobileQrPanel != null) {
                            mobileQrPanel.setTunnelStartingUi(false);
                        }
                        auditLog.log("Lỗi QR 4G", "Internet", reason);
                    });
                }
            }

            @Override
            public void onTunnelStopped() {
                if (tunnelGeneration.get() == gen) {
                    SwingUtilities.invokeLater(() -> {
                        if (mobileQrPanel != null) {
                            mobileQrPanel.setTunnelStartingUi(false);
                        }
                    });
                }
            }
        });
    }

    private void copyHostCredentials() {
        if (hostServer == null) {
            return;
        }
        String relayShare = hostServer.getRelayClient().getCurrentShareUrl();
        String tunnelDomain = hostServer.getInternetTunnel().getCurrentDomain();
        String summary;
        if (relayShare != null && !relayShare.isBlank()) {
            summary = "Mã xuyên mạng: " + relayShare + " | Mã PIN: " + hostServer.getSecurityPin();
        } else if (tunnelDomain != null && !tunnelDomain.isBlank()) {
            summary = "Mã xuyên mạng: " + tunnelDomain + " | Mã PIN: " + hostServer.getSecurityPin();
        } else {
            String activePort = hostServer.isRunning()
                    ? String.valueOf(hostServer.getListenPort())
                    : hostPortField.getText().trim();
            summary = "IP: " + displayIpLabel.getText()
                    + " | Cổng: " + activePort
                    + " | Mã PIN: " + hostServer.getSecurityPin();
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(summary), null);
        auditLog.log("Sao chép", "Clipboard", "Đã sao chép: " + summary);
        flashButtonFeedback(copyHostBtn, "Đã sao chép", "Sao chép IP & PIN");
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
            flashButtonFeedback(quickPasteBtn, "Đã dán xong", "Dán nhanh");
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

            // 2. Check Cross-Network Relay room URL or tunnel domain
            java.util.regex.Matcher tunnelMatcher = java.util.regex.Pattern
                    .compile("((?:https?://|wss?://)?(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z0-9-]+(?::\\d{2,5})?/r/[a-zA-Z0-9]{6,24}|[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*\\.(?:pinggy-free\\.link|pinggy\\.link|free\\.pinggy\\.net|serveousercontent\\.com|serveo\\.net|lhr\\.life|localhost\\.run|trycloudflare\\.com|ngrok[a-zA-Z0-9.-]*))")
                    .matcher(working);
            if (tunnelMatcher.find()) {
                foundHost = tunnelMatcher.group(1);
                working = working.replace(tunnelMatcher.group(0), " ");
            } else {
            // 3. Check IPv4 address with optional :port (ignore HTTP(S) mobile QR web ports)
                boolean isHttpUrl = working.toLowerCase(Locale.ROOT).contains("http://")
                        || working.toLowerCase(Locale.ROOT).contains("https://");
                java.util.regex.Matcher ipMatcher = java.util.regex.Pattern
                        .compile("((?:\\d{1,3}\\.){3}\\d{1,3})(?::(\\d{2,5}))?")
                        .matcher(working);
                if (ipMatcher.find()) {
                    foundHost = ipMatcher.group(1);
                    if (ipMatcher.group(2) != null && !isHttpUrl) {
                        int p = Integer.parseInt(ipMatcher.group(2));
                        if (p >= 1 && p <= 65535 && p != 8080) {
                            foundPort = String.valueOf(p);
                        }
                    }
                    working = working.replace(ipMatcher.group(0), " ");
                } else {
                    java.util.regex.Matcher namedHost = java.util.regex.Pattern
                            .compile("(?i)(?:^|[\\s|:=])(localhost|[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9-]+)*):(\\d{2,5})(?=[\\s/?|]|$)")
                            .matcher(working);
                    if (namedHost.find()) {
                        foundHost = namedHost.group(1);
                        int p = Integer.parseInt(namedHost.group(2));
                        if (!isHttpUrl && p >= 1 && p <= 65535) {
                            foundPort = String.valueOf(p);
                        }
                        working = working.replace(namedHost.group(0), " ");
                    }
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
                if (foundPort == null || foundPort.isBlank()) {
                    if (PhienMayKhach.isInternetTunnelAddress(foundHost)) {
                        foundPort = "443";
                    } else if ("443".equals(targetPortField.getText().trim()) || targetPortField.getText().trim().isEmpty()) {
                        foundPort = String.valueOf(MayChuDieuKhien.DEFAULT_TCP_PORT);
                    }
                }
                applied = true;
            } else if (foundPin != null && raw.trim().equals(targetIpField.getText().trim())) {
                // Tránh giữ lại chuỗi "PIN: 123456" trong ô Địa chỉ IP nếu người dùng dán thẳng vào ô IP
                targetIpField.setText("");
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

    private void refreshRecentPeersCombo() {
        updatingRecentCombo = true;
        try {
            recentPeerItems.clear();
            recentPeersCombo.removeAllItems();

            boolean loggedIn = (contactsPanel != null && contactsPanel.getCurrentAccount() != null);
            if (!loggedIn) {
                recentPeersCombo.addItem("Đăng nhập để xem thiết bị đã kết nối");
                recentPeersCombo.setEnabled(false);
                return;
            }

            java.util.LinkedHashMap<String, RecentPeer> merged = new java.util.LinkedHashMap<>();
            for (QuanLyCsdlSql.ContactRow c : contactsPanel.getCurrentContacts()) {
                String key = c.address().toLowerCase(Locale.ROOT) + ":" + c.port();
                merged.put(key, new RecentPeer(c.alias(), c.address(), c.port(), c.lastConnectedAt()));
            }
            for (RecentPeer p : recentPeersStore.listPeers()) {
                String key = p.address().toLowerCase(Locale.ROOT) + ":" + p.port();
                merged.putIfAbsent(key, p);
            }
            recentPeerItems.addAll(merged.values());

            if (recentPeerItems.isEmpty()) {
                recentPeersCombo.addItem("Chưa có máy đã lưu / kết nối");
                recentPeersCombo.setEnabled(false);
            } else {
                recentPeersCombo.addItem("Chọn nhanh máy đã lưu (" + recentPeerItems.size() + " thiết bị)...");
                for (RecentPeer p : recentPeerItems) {
                    recentPeersCombo.addItem(p.displayLabel());
                }
                recentPeersCombo.setEnabled(true);
            }
        } finally {
            updatingRecentCombo = false;
        }
    }

    private void onRecentPeerSelected() {
        if (updatingRecentCombo) {
            return;
        }
        int idx = recentPeersCombo.getSelectedIndex() - 1;
        if (idx >= 0 && idx < recentPeerItems.size()) {
            RecentPeer p = recentPeerItems.get(idx);
            targetIpField.setText(p.address());
            if (PhienMayKhach.isInternetTunnelAddress(p.address())) {
                targetPortField.setText("443");
            } else {
                targetPortField.setText(String.valueOf(p.port() > 0 ? p.port() : MayChuDieuKhien.DEFAULT_TCP_PORT));
            }
            targetPinField.setText("");
            clientViewOnlyCheck.setSelected(false);
            targetPinField.requestFocusInWindow();
        }
    }

    private static void flashButtonFeedback(ModernButton btn, String tempText, String normalText) {
        btn.setText(tempText);
        Timer restore = new Timer(1800, e -> btn.setText(normalText));
        restore.setRepeats(false);
        restore.start();
    }

    private void triggerLanScan() {
        if (!lanScanInProgress.compareAndSet(false, true)) {
            return;
        }
        lanScanBtn.setEnabled(false);
        lanScanBtn.setText("Đang quét...");
        lanScanStatusLabel.setText("Đang tìm các máy tính mở Điều Khiển Từ Xa quanh đây (quét cả LAN & cùng Wi-Fi)...");
        DichVuQuetMangLan.scanLanAsync(850, hosts -> SwingUtilities.invokeLater(() -> {
            try {
                discoveredHosts.clear();
                discoveredHosts.addAll(hosts);
                lanTableModel.setRowCount(0);

                String localHostName = TienIchMang.getLocalHostName();
                List<String> myIps = TienIchMang.discoverLocalIpv4Addresses();
                int otherMachines = 0;

                for (ThongTinMayChu h : hosts) {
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
                    lanScanStatusLabel.setText("Hiện chỉ thấy máy của bạn. Hãy mở bản Điều Khiển Từ Xa mới trên máy kia rồi bấm 'Quét lại ngay'");
                } else {
                    lanScanStatusLabel.setText("Chưa tìm thấy máy nào khác. Hãy mở Điều Khiển Từ Xa trên máy đối tác rồi bấm 'Quét lại ngay'.");
                }
            } finally {
                lastLanScanCompletedMs = System.currentTimeMillis();
                lanScanInProgress.set(false);
                lanScanBtn.setEnabled(true);
                lanScanBtn.setText("Quét lại ngay");
            }
        }));
    }

    private void selectDiscoveredHost(int row) {
        if (row < 0 || row >= discoveredHosts.size()) {
            JOptionPane.showMessageDialog(this, "Hãy bấm chọn một máy tính trong bảng trước.", "Chưa chọn máy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        ThongTinMayChu info = discoveredHosts.get(row);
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
        if (PhienMayKhach.isInternetTunnelAddress(info.ipAddress())) {
            targetPortField.setText("443");
        } else {
            targetPortField.setText(String.valueOf(info.tcpPort() > 0 ? info.tcpPort() : MayChuDieuKhien.DEFAULT_TCP_PORT));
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
            CuaSoPhienTuXa frame = activeSessionFrame;
            if (frame != null) {
                frame.setExtendedState(frame.getExtendedState() & ~JFrame.ICONIFIED);
                frame.toFront();
                frame.requestFocus();
            }
            return;
        }
        if (!clientConnecting.compareAndSet(false, true)) {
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
            clientConnecting.set(false);
            JOptionPane.showMessageDialog(this, "Vui lòng nhập địa chỉ IP hoặc Mã xuyên mạng của máy đối tác (hoặc bấm \"Dán nhanh IP & PIN\").", "Thiếu địa chỉ", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int port = MayChuDieuKhien.DEFAULT_TCP_PORT;
        if (!PhienMayKhach.isInternetTunnelAddress(hostIp)) {
            try {
                port = Integer.parseInt(portStr);
                if (port < 1 || port > 65535) {
                    clientConnecting.set(false);
                    JOptionPane.showMessageDialog(this, "Cổng kết nối phải nằm trong khoảng 1 - 65535 (mặc định 9500).", "Sai cổng", JOptionPane.WARNING_MESSAGE);
                    return;
                }
            } catch (NumberFormatException ex) {
                clientConnecting.set(false);
                JOptionPane.showMessageDialog(this, "Cổng kết nối phải là con số (ví dụ 9500).", "Sai cổng", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        connectBtn.setEnabled(false);
        connectBtn.setText("Đang kết nối...");

        PhienMayKhach[] holder = new PhienMayKhach[1];
        PhienMayKhach session = new PhienMayKhach(
                auditLog,
                new PhienMayKhach.SessionObserver() {
                    @Override
                    public void onConnected(String remoteHostName, String remoteIp, int tcpPort, int screenW, int screenH, CheDoQuyen grantedMode) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện",
                                "Kết nối điều khiển máy " + remoteHostName + " (" + remoteIp + " — " + grantedMode.getDisplayName() + ")");
                        SwingUtilities.invokeLater(() -> {
                            clientConnecting.set(false);
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Đang điều khiển");
                            activeClientSession = holder[0];
                            CuaSoPhienTuXa frame = new CuaSoPhienTuXa(holder[0], () -> {
                                if (activeClientSession == holder[0]) {
                                    activeClientSession = null;
                                    activeSessionFrame = null;
                                    connectBtn.setText("Kết nối & Điều khiển ngay");
                                    connectBtn.setEnabled(true);
                                }
                            });
                            frame.setOnLocalChatSent(msg -> captionEngine.appendLine("Bạn", "Chat", msg));
                            activeSessionFrame = frame;
                            boolean isSelfLoopback = !PhienMayKhach.isInternetTunnelAddress(remoteIp)
                                    && hostServer != null && hostServer.isRunning()
                                    && tcpPort == hostServer.getListenPort()
                                    && ("127.0.0.1".equals(remoteIp)
                                            || "localhost".equalsIgnoreCase(remoteIp)
                                            || (remoteIp.equals(displayIpLabel.getText())
                                                    && remoteHostName.equalsIgnoreCase(TienIchMang.getLocalHostName())));
                            if (isSelfLoopback && grantedMode == CheDoQuyen.FULL_CONTROL) {
                                frame.setInputPaused(true);
                            } else if (!isSelfLoopback && contactsPanel != null && contactsPanel.getCurrentAccount() != null) {
                                recentPeersStore.recordPeer(remoteHostName, remoteIp, tcpPort);
                                refreshRecentPeersCombo();
                                contactsPanel.notifyConnectionSucceeded(remoteIp, tcpPort);
                            }
                            frame.setVisible(true);
                        });
                    }

                    @Override
                    public void onMonitorChanged(int monitorIndex, int screenW, int screenH, int totalOptions, String label) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện", "Chuyển sang hiển thị: " + label);
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onMonitorChanged(monitorIndex, screenW, screenH, totalOptions, label);
                            }
                        });
                    }

                    @Override
                    public void onPrivacyModeChanged(boolean active) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện", active
                                ? "Đã bật Màn hình riêng tư trên máy đối tác"
                                : "Đã tắt Màn hình riêng tư trên máy đối tác");
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onPrivacyModeUpdated(active);
                            }
                        });
                    }

                    @Override
                    public void onVoiceStateChanged(boolean active, String detail) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện", active
                                ? "Bật đàm thoại giọng nói 2 chiều"
                                : "Kết thúc đàm thoại giọng nói");
                        if (!active) {
                            captionEngine.flushAllSpeakers();
                        }
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onVoiceStateUpdated(active, detail);
                            }
                        });
                    }

                    @Override
                    public void onConnectFailed(String reason) {
                        SwingUtilities.invokeLater(() -> {
                            clientConnecting.set(false);
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Kết nối & Điều khiển ngay");
                            JOptionPane.showMessageDialog(CuaSoChinh.this, reason, "Không thể kết nối", JOptionPane.ERROR_MESSAGE);
                        });
                    }

                    @Override
                    public void onFrameUpdated(BufferedImage canvas) {
                        CuaSoPhienTuXa frame = activeSessionFrame;
                        if (activeClientSession == holder[0] && frame != null) {
                            frame.onFrameArrived(canvas);
                        }
                    }

                    @Override
                    public void onPermissionChanged(CheDoQuyen newMode) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện", "Đổi quyền phiên sang: " + newMode.getDisplayName());
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onPermissionUpdated(newMode);
                            }
                        });
                    }

                    @Override
                    public void onChatReceived(String sender, String message, long timestamp) {
                        captionEngine.appendLine(sender, "Chat", message);
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onChatArrived(sender, message, timestamp);
                            }
                        });
                    }

                    @Override
                    public void onClipboardReceived(String text) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện",
                                "Nhận Clipboard từ máy đối tác (" + text.length() + " ký tự)");
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onClipboardArrived(text);
                            }
                        });
                    }

                    @Override
                    public void onDisconnected(String reason) {
                        captionEngine.appendLine("Hệ thống", "Sự kiện",
                                "Kết thúc phiên điều khiển: " + (reason == null || reason.isBlank() ? "Đã ngắt kết nối" : reason));
                        captionEngine.flushAllSpeakers();
                        SwingUtilities.invokeLater(() -> {
                            clientConnecting.set(false);
                            if (activeClientSession != holder[0]) {
                                return;
                            }
                            connectBtn.setEnabled(true);
                            connectBtn.setText("Kết nối & Điều khiển ngay");
                            CuaSoPhienTuXa frame = activeSessionFrame;
                            activeSessionFrame = null;
                            activeClientSession = null;
                            if (frame != null) {
                                frame.onRemoteDisconnected(reason);
                                if (reason != null && !reason.isBlank() && isVisible()) {
                                    JOptionPane.showMessageDialog(CuaSoChinh.this,
                                            "Phiên điều khiển đã ngắt kết nối:\n" + reason,
                                            "Đã ngắt phiên từ xa", JOptionPane.INFORMATION_MESSAGE);
                                }
                            }
                        });
                    }
                },
                new BoTruyenTepTin.TransferObserver() {
                    @Override
                    public void onTransferStarted(int id, String fileName, long totalBytes, boolean outgoing) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onTransferStarted(fileName, totalBytes, outgoing);
                            }
                        });
                    }

                    @Override
                    public void onTransferProgress(int id, String fileName, long done, long total, boolean outgoing) {
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onTransferProgress(fileName, done, total, outgoing);
                            }
                        });
                    }

                    @Override
                    public void onTransferCompleted(int id, String fileName, Path savedPath, boolean verified, boolean outgoing, String note) {
                        auditLog.log("Hoàn tất tệp", holder[0].getRemoteEndpoint(), note);
                        long size = 0L;
                        try {
                            if (savedPath != null && Files.isRegularFile(savedPath)) {
                                size = Files.size(savedPath);
                            }
                        } catch (IOException ignored) {
                        }
                        anomalyEngine.analyzeFileTransfer(holder[0].getRemoteEndpoint(), fileName, size, verified);
                        captionEngine.appendLine("Hệ thống", "Sự kiện", note);
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onTransferCompleted(fileName, verified, outgoing, note);
                            }
                        });
                    }

                    @Override
                    public void onTransferFailed(int id, String fileName, String reason, boolean outgoing) {
                        auditLog.log("Lỗi tệp", holder[0].getRemoteEndpoint(), "Lỗi " + fileName + ": " + reason);
                        anomalyEngine.analyzeFileTransfer(holder[0].getRemoteEndpoint(), fileName, 0L, false);
                        captionEngine.appendLine("Hệ thống", "Sự kiện", "Lỗi truyền tệp " + fileName + ": " + reason);
                        SwingUtilities.invokeLater(() -> {
                            if (activeClientSession == holder[0] && activeSessionFrame != null) {
                                activeSessionFrame.onTransferFailed(fileName, reason, outgoing);
                            }
                        });
                    }
                }
        );
        holder[0] = session;
        session.setVoiceSpeechListener(captionEngine::onSpeechPcmFrame);
        session.connectAsync(hostIp, port, pin, clientViewOnlyCheck.isSelected());
    }

    private void startTelemetryTimer() {
        telemetryTimer = new Timer(1000, e -> refreshTelemetry());
        telemetryTimer.start();
    }

    private void refreshTelemetry() {
        // Kiểm tra đổi IP mạng mỗi 15 giây trên luồng nền (không gọi getNetworkInterfaces trên Swing EDT gây khựng UI)
        ipRefreshTickCounter++;
        if (ipRefreshTickCounter >= 15 && ipRefreshRunning.compareAndSet(false, true)) {
            ipRefreshTickCounter = 0;
            CompletableFuture.runAsync(() -> {
                try {
                    String currentPrimaryIp = TienIchMang.discoverLocalIpv4Addresses().get(0);
                    SwingUtilities.invokeLater(() -> {
                        if (!currentPrimaryIp.equals(displayIpLabel.getText())) {
                            displayIpLabel.setText(currentPrimaryIp);
                            if (mobileQrPanel != null) {
                                mobileQrPanel.reloadLanIpsQuietly();
                                mobileQrPanel.refreshQrAndState();
                            }
                        }
                    });
                } finally {
                    ipRefreshRunning.set(false);
                }
            });
        }

        PhienMayKhach client = this.activeClientSession;
        if (client != null && client.isConnected()) {
            ThongKeLuong s = client.snapshotStats();
            statSessionLabel.setText("Đang điều khiển: " + client.getRemoteHostName());
            updateMetricLabels(s);
            if (activeSessionFrame != null) {
                activeSessionFrame.updateTelemetryHud(s);
            }
            return;
        }

        if (hostServer != null && hostServer.hasConnectedClient()) {
            ThongKeLuong s = hostServer.snapshotStats();
            statSessionLabel.setText("Đang chia sẻ với: " + hostServer.getConnectedPeerName());
            updateMetricLabels(s);
            return;
        }

        if (hostServer != null && hostServer.getMobileGateway().hasActiveMobileClient()) {
            ThongKeLuong ms = hostServer.getMobileGateway().snapshotStats();
            statSessionLabel.setText("ĐT đang kết nối: " + hostServer.getMobileGateway().getActiveMobileName());
            updateMetricLabels(ms);
            return;
        }

        if (hostServer != null && hostServer.isRunning()) {
            if (hostServer.getMobileGateway().isRunning()) {
                statSessionLabel.setText("Sẵn sàng • TCP :" + hostServer.getListenPort() + " • QR :" + hostServer.getMobileGateway().getListenPort());
            } else {
                statSessionLabel.setText("Sẵn sàng • TCP :" + hostServer.getListenPort() + " (QR tạm tắt)");
            }
        } else {
            statSessionLabel.setText("Đang tạm dừng nhận kết nối");
        }
        statSpeedLabel.setText("0.0 KB/s • 0 FPS • -- ms");
        throughputChart.pushSample(0.0, 0.0, 0.0, 0);
        if (aiPanel != null) {
            aiPanel.refreshTelemetryKpi();
        }
    }

    private void updateMetricLabels(ThongKeLuong s) {
        String rtt = s.rttMs() > 0 ? String.format(Locale.ROOT, "%.0f ms", s.rttMs()) : "<1 ms";
        if (s.fps() < 0.5 && s.totalFrames() > 0) {
            statSpeedLabel.setText(String.format(Locale.ROOT, "Màn hình tĩnh • 0 KB/s • %s", rtt));
        } else {
            statSpeedLabel.setText(String.format(Locale.ROOT, "%.1f KB/s • %.0f FPS • %s",
                    s.throughputKbps(), s.fps(), rtt));
        }
        throughputChart.pushSample(s.throughputKbps(), s.fps(), s.rttMs(), s.activeTilesPerFrame());
        String activePeer = (hostServer != null && hostServer.hasAnyRemoteController())
                ? hostServer.getActiveControllerDescription()
                : (activeClientSession != null ? activeClientSession.getRemoteHostName() : "");
        anomalyEngine.analyzeTelemetrySample(s, activePeer);
        if (aiPanel != null) {
            aiPanel.refreshTelemetryKpi();
        }
    }

    private void openDownloadsFolder() {
        try {
            Path dir = Path.of(System.getProperty("user.home", "."), "Downloads", "DieuKhienTuXa");
            Files.createDirectories(dir);
            Desktop.getDesktop().open(dir.toFile());
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Không thể mở thư mục: " + ex.getMessage());
        }
    }

    private void exportAuditCsv() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("LichSu_DieuKhienTuXa.csv"));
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

    public void applyAiPreviewState(String subTab) {
        if (aiPanel != null) {
            aiPanel.applyPreviewDataForScreenshot();
            aiPanel.showSubTab(subTab);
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
        if (contactsPanel != null) {
            contactsPanel.shutdown();
        }
        if (aiPanel != null) {
            aiPanel.shutdown();
        }
        anomalyEngine.shutdown();
        captionEngine.shutdown();
        dbManager.shutdown();
    }

    /**
     * Clean, friendly sidebar navigation item with explicit active blue icon & soft tint pill.
     */
    private static final class NavRow extends JPanel {
        final String viewKey;
        private final BieuTuongVector.Kind iconKind;
        private final JLabel iconHolder;
        private final JLabel titleLabel;
        private boolean active;
        private boolean hovered;

        NavRow(String title, BieuTuongVector.Kind iconKind, Runnable onClick, String viewKey) {
            this.viewKey = viewKey;
            this.iconKind = iconKind;
            setOpaque(false);
            setLayout(new BorderLayout(12, 0));
            setPreferredSize(new Dimension(216, 42));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
            setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 14));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            iconHolder = new JLabel(BieuTuongVector.of(iconKind, ChuDeGiaoDien.SIDEBAR_MUTED));
            iconHolder.setPreferredSize(new Dimension(18, 18));
            iconHolder.setHorizontalAlignment(SwingConstants.CENTER);

            titleLabel = new JLabel(title);
            titleLabel.setFont(ChuDeGiaoDien.FONT_BODY);
            titleLabel.setForeground(ChuDeGiaoDien.SIDEBAR_MUTED);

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
            titleLabel.setFont(active ? ChuDeGiaoDien.FONT_BODY_MEDIUM : ChuDeGiaoDien.FONT_BODY);
            titleLabel.setForeground(active ? ChuDeGiaoDien.ACCENT : ChuDeGiaoDien.TEXT_SECONDARY);
            iconHolder.setIcon(BieuTuongVector.of(iconKind, active ? ChuDeGiaoDien.ACCENT : ChuDeGiaoDien.TEXT_MUTED));
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (active || hovered) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    ChuDeGiaoDien.enableAntialiasing(g2);
                    int w = getWidth();
                    int h = getHeight();
                    if (active) {
                        g2.setColor(ChuDeGiaoDien.ACCENT_SURFACE);
                        g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                        g2.setColor(ChuDeGiaoDien.ACCENT_BORDER);
                        g2.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);
                        g2.setColor(ChuDeGiaoDien.ACCENT);
                        g2.fillRoundRect(0, 10, 3, h - 20, 3, 3);
                    } else {
                        g2.setColor(ChuDeGiaoDien.SIDEBAR_HOVER);
                        g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                    }
                } finally {
                    g2.dispose();
                }
            }
            super.paintComponent(g);
        }
    }
}
