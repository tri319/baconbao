package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.maykhach.PhienMayKhach;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.mohinh.ThongKeLuong;
import com.dieukhientuxa.giaothuc.KhungGoiTcp;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.StatusBadge;
import com.dieukhientuxa.tienich.BaoVeChupCuaSo;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.WindowConstants;

/**
 * Dedicated full-screen-capable Remote Desktop workspace window (v2.0).
 * Houses the live {@link KhungHinhTuXa} (with Drag & Drop file transfer & Live Laser Annotation),
 * AES-256-GCM E2EE status badge, Multi-Monitor switcher, system shortcuts, PNG screenshot capture,
 * and collapsible {@link NganTroChuyenTruyenTep}.
 */
public final class CuaSoPhienTuXa extends JFrame {

    private static final DateTimeFormatter SHOT_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final PhienMayKhach session;
    private final Runnable onSessionClosed;
    private final KhungHinhTuXa canvasView;
    private final NganTroChuyenTruyenTep drawerPanel;

    private final StatusBadge connectionBadge;
    private final StatusBadge e2eeBadge;
    private final StatusBadge permissionBadge;
    private final JLabel hudMetricsLabel = new JLabel("0 FPS • -- ms • 0 KB/s");

    private final ModernButton privacyBtn = new ModernButton(
            "Riêng tư", BieuTuongVector.of(BieuTuongVector.Kind.EYE_OFF), ButtonVariant.SECONDARY);
    private final ModernButton voiceBtn = new ModernButton(
            "Đàm thoại", BieuTuongVector.of(BieuTuongVector.Kind.MIC), ButtonVariant.SECONDARY);
    private final ModernButton laserBtn = new ModernButton(
            "Bút vẽ", BieuTuongVector.of(BieuTuongVector.Kind.PEN), ButtonVariant.SECONDARY);
    private final ModernButton monitorBtn = new ModernButton(
            "Màn hình", BieuTuongVector.of(BieuTuongVector.Kind.MONITOR), ButtonVariant.SECONDARY);
    private final ModernButton pauseInputBtn = new ModernButton(
            "Tạm dừng", BieuTuongVector.of(BieuTuongVector.Kind.PAUSE), ButtonVariant.SECONDARY);
    private final ModernButton drawerToggleBtn = new ModernButton(
            "Chat & Tệp", BieuTuongVector.of(BieuTuongVector.Kind.CHAT), ButtonVariant.SECONDARY);

    private byte activeLaserColor = LopVeButLaser.COLOR_RED;
    private boolean drawerVisible = false;
    private boolean fullscreen = false;
    private int unreadCount = 0;

    public CuaSoPhienTuXa(PhienMayKhach session, Runnable onSessionClosed) {
        super("Điều Khiển Từ Xa — Đang điều khiển " + session.getRemoteHostName() + " (" + session.getRemoteEndpoint() + ")");
        this.session = session;
        this.onSessionClosed = onSessionClosed;

        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(1040, 640));
        setSize(1280, 800);
        setLocationRelativeTo(null);
        getContentPane().setBackground(ChuDeGiaoDien.BG_APP);
        setLayout(new BorderLayout());

        String badgeHost = session.getRemoteHostName().isBlank() ? "Máy đối tác" : session.getRemoteHostName();
        this.connectionBadge = new StatusBadge(badgeHost, ChuDeGiaoDien.STATUS_LIVE);
        this.connectionBadge.setToolTipText(badgeHost + " (" + session.getRemoteScreenW() + "x" + session.getRemoteScreenH() + ")");
        this.e2eeBadge = new StatusBadge(
                session.isEndToEndEncrypted() ? "AES-256" : "LAN",
                session.isEndToEndEncrypted() ? ChuDeGiaoDien.STATUS_LIVE : ChuDeGiaoDien.TEXT_MUTED
        );
        if (session.isEndToEndEncrypted()) {
            this.e2eeBadge.setToolTipText("Mã hóa đầu-cuối ECDH + AES-256-GCM đang bật — Khóa: " + session.getE2eeFingerprint());
        }
        this.permissionBadge = new StatusBadge(
                compactPermissionLabel(session.getPermissionMode()),
                session.getPermissionMode().canControlInput() ? ChuDeGiaoDien.ACCENT : ChuDeGiaoDien.STATUS_STANDBY
        );
        this.permissionBadge.setToolTipText(session.getPermissionMode().getDisplayName());

        this.canvasView = new KhungHinhTuXa(session, this::updatePauseButtonUi, this::toggleFullscreen);

        Path downloadDir = Path.of(System.getProperty("user.home", "."), "Downloads", "DieuKhienTuXa");
        this.drawerPanel = new NganTroChuyenTruyenTep(
                "Chat & Truyền tệp (Kéo-thả)",
                this::handleOutgoingChat,
                session::sendFile,
                this::handleOutgoingClipboard,
                downloadDir
        );
        this.drawerPanel.configureVoiceControl(() -> {
            String msg = session.toggleVoiceCall();
            updateVoiceButtonUi(session.isVoiceCallActive());
            drawerPanel.appendSystemNotice(msg);
        });
        this.drawerPanel.setDarkStudioTheme(false);
        this.drawerPanel.setSessionActive(true);
        this.drawerPanel.setPreferredSize(new Dimension(340, 0));
        this.drawerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 1, 0, 0, ChuDeGiaoDien.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(16, 16, 16, 16)
        ));

        add(buildInstrumentToolbar(), BorderLayout.NORTH);
        add(canvasView, BorderLayout.CENTER);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                requestCleanDisconnect();
            }

            @Override
            public void windowOpened(WindowEvent e) {
                BaoVeChupCuaSo.excludeFromScreenCapture(CuaSoPhienTuXa.this);
                canvasView.requestFocusInWindow();
            }
        });
    }

    @Override
    public void setVisible(boolean b) {
        super.setVisible(b);
        if (b) {
            BaoVeChupCuaSo.excludeFromScreenCapture(this);
        }
    }

    private void handleOutgoingChat(String msg) {
        session.sendChatMessage(msg);
        drawerPanel.appendChatMessage("Bạn (Điều khiển)", msg, System.currentTimeMillis(), true);
    }

    private void handleOutgoingClipboard() {
        session.pushLocalClipboard();
        drawerPanel.appendSystemNotice("Đã gửi văn bản Clipboard tới máy chủ");
    }

    private JPanel buildInstrumentToolbar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setBackground(ChuDeGiaoDien.BG_CARD);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, ChuDeGiaoDien.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(8, 14, 8, 14)
        ));

        // Left telemetry & security cluster placed in CENTER so it can never overlap EAST buttons
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
        left.setOpaque(false);
        left.add(connectionBadge);
        left.add(e2eeBadge);
        left.add(permissionBadge);

        hudMetricsLabel.setFont(new java.awt.Font("Consolas", java.awt.Font.PLAIN, 12));
        hudMetricsLabel.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        hudMetricsLabel.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        left.add(hudMetricsLabel);
        bar.add(left, BorderLayout.CENTER);

        // Right v2.0 control cluster
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        right.setOpaque(false);

        styleCompactToolbarButton(privacyBtn);
        privacyBtn.setToolTipText("Bật/tắt Màn hình riêng tư chống nhìn trộm (che tối màn hình vật lý tại máy chủ)");
        privacyBtn.addActionListener(e -> {
            if (!session.getPermissionMode().canControlInput()) {
                JOptionPane.showMessageDialog(this,
                        "Chế độ Chỉ xem màn hình không được phép bật Màn hình riêng tư.",
                        "Không đủ quyền", JOptionPane.INFORMATION_MESSAGE);
            } else {
                session.setRemotePrivacyMode(!session.isRemotePrivacyActive());
            }
            canvasView.requestFocusInWindow();
        });
        right.add(privacyBtn);

        styleCompactToolbarButton(voiceBtn);
        voiceBtn.setToolTipText("Bật/tắt Đàm thoại giọng nói 2 chiều thời gian thực (mã hóa AES-256-GCM)");
        voiceBtn.addActionListener(e -> {
            String status = session.toggleVoiceCall();
            updateVoiceButtonUi(session.isVoiceCallActive());
            drawerPanel.appendSystemNotice(status);
            canvasView.requestFocusInWindow();
        });
        right.add(voiceBtn);

        styleCompactToolbarButton(laserBtn);
        laserBtn.setToolTipText("Bật/tắt Bút vẽ Laser hướng dẫn trực tiếp trên màn hình đối tác");
        laserBtn.addActionListener(e -> {
            boolean next = !canvasView.isAnnotationMode();
            canvasView.setAnnotationMode(next, activeLaserColor);
            laserBtn.setVariant(next ? ButtonVariant.ACCENT : ButtonVariant.SECONDARY);
            laserBtn.setText(next ? "Đang vẽ" : "Bút vẽ");
            canvasView.requestFocusInWindow();
        });
        right.add(laserBtn);

        styleCompactToolbarButton(monitorBtn);
        monitorBtn.setToolTipText("Chuyển đổi giữa các màn hình của máy đối tác (" + session.getActiveMonitorLabel() + ")");
        monitorBtn.setVisible(session.getMonitorChoicesCount() > 1);
        monitorBtn.addActionListener(e -> {
            session.cycleRemoteMonitor();
            canvasView.requestFocusInWindow();
        });
        right.add(monitorBtn);

        styleCompactToolbarButton(pauseInputBtn);
        pauseInputBtn.setToolTipText("Tạm dừng hoặc tiếp tục gửi thao tác chuột/bàn phím (Phím tắt F9)");
        pauseInputBtn.addActionListener(e -> {
            canvasView.setInputPaused(!canvasView.isInputPaused());
            canvasView.requestFocusInWindow();
        });
        right.add(pauseInputBtn);

        ModernButton shortcutsBtn = new ModernButton("Tiện ích", BieuTuongVector.of(BieuTuongVector.Kind.CURSOR), ButtonVariant.SECONDARY);
        styleCompactToolbarButton(shortcutsBtn);
        JPopupMenu shortcutMenu = buildShortcutsAndToolsMenu();
        shortcutsBtn.addActionListener(e -> shortcutMenu.show(shortcutsBtn, 0, shortcutsBtn.getHeight() + 4));
        right.add(shortcutsBtn);

        styleCompactToolbarButton(drawerToggleBtn);
        drawerToggleBtn.addActionListener(e -> toggleDrawer());
        right.add(drawerToggleBtn);

        ModernButton exitBtn = new ModernButton("Thoát", BieuTuongVector.of(BieuTuongVector.Kind.DISCONNECT), ButtonVariant.DANGER);
        styleCompactToolbarButton(exitBtn);
        exitBtn.addActionListener(e -> requestCleanDisconnect());
        right.add(exitBtn);

        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private static void styleCompactToolbarButton(ModernButton btn) {
        btn.setDarkTheme(false);
        btn.setFocusable(false);
        btn.setIconTextGap(6);
        btn.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
    }

    private static String compactPermissionLabel(CheDoQuyen mode) {
        return mode.canControlInput() ? "Toàn quyền" : "Chỉ xem";
    }

    private JPopupMenu buildShortcutsAndToolsMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(Color.WHITE);
        menu.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_HAIRLINE));

        addMenuAction(menu, "Tắt / Bật tiếng Micro của tôi (Mute khi đàm thoại)", () -> {
            boolean nextMute = !session.isMicMuted();
            session.setMicMuted(nextMute);
            drawerPanel.appendSystemNotice(nextMute
                    ? "Đã tạm tắt tiếng Micro của bạn (vẫn nghe đối tác bình thường)"
                    : "Đã mở lại tiếng Micro của bạn");
        });
        addMenuAction(menu, "Chuyển đổi màn hình đối tác (Đa màn hình)", () -> session.cycleRemoteMonitor());
        addMenuAction(menu, "Đổi tỷ lệ hiển thị: Vừa khung cửa sổ / Gốc 1:1", () -> {
            boolean fit = !canvasView.isFitToWindow();
            canvasView.setFitToWindow(fit);
        });
        addMenuAction(menu, "Chụp và lưu ảnh màn hình từ xa (.png)", this::saveRemoteScreenshot);
        menu.addSeparator();

        addMenuAction(menu, "Xóa toàn bộ nét vẽ Laser trên màn hình", () -> canvasView.clearAnnotations());
        addMenuAction(menu, "Màu bút Laser: Đỏ nổi bật", () -> selectLaserColor(LopVeButLaser.COLOR_RED));
        addMenuAction(menu, "Màu bút Laser: Xanh dương", () -> selectLaserColor(LopVeButLaser.COLOR_BLUE));
        addMenuAction(menu, "Màu bút Laser: Xanh lá", () -> selectLaserColor(LopVeButLaser.COLOR_GREEN));
        menu.addSeparator();

        addMenuAction(menu, "Chất lượng: Cân bằng mượt (40 FPS)", () -> session.sendStreamConfig(60, 40, true, true));
        addMenuAction(menu, "Chất lượng: Sắc nét rõ chữ (82%)", () -> session.sendStreamConfig(82, 30, true, true));
        addMenuAction(menu, "Chất lượng: Siêu mượt LAN (60 FPS)", () -> session.sendStreamConfig(50, 60, true, true));
        addMenuAction(menu, "Làm mới toàn bộ hình ảnh (Keyframe)", () -> session.sendStreamConfig(60, 40, true, true));
        menu.addSeparator();

        addShortcutItem(menu, "Chuyển cửa sổ (Alt + Tab)", KhungGoiTcp.SHORTCUT_ALT_TAB);
        addShortcutItem(menu, "Hiện màn hình nền (Win + D)", KhungGoiTcp.SHORTCUT_SHOW_DESKTOP);
        addShortcutItem(menu, "Mở Task Manager (Ctrl + Shift + Esc)", KhungGoiTcp.SHORTCUT_TASK_MANAGER);
        addShortcutItem(menu, "Gửi tổ hợp Sao chép (Ctrl + C)", KhungGoiTcp.SHORTCUT_COPY);
        addShortcutItem(menu, "Gửi tổ hợp Dán (Ctrl + V)", KhungGoiTcp.SHORTCUT_PASTE);
        return menu;
    }

    private void selectLaserColor(byte colorId) {
        this.activeLaserColor = colorId;
        canvasView.setAnnotationMode(true, colorId);
        laserBtn.setVariant(ButtonVariant.ACCENT);
        laserBtn.setText("Đang vẽ");
    }

    private void addMenuAction(JPopupMenu menu, String label, Runnable action) {
        JMenuItem item = new JMenuItem(label);
        item.setFont(ChuDeGiaoDien.FONT_BODY);
        item.setOpaque(true);
        item.setBackground(Color.WHITE);
        item.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        item.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        item.addActionListener(e -> {
            action.run();
            canvasView.requestFocusInWindow();
        });
        menu.add(item);
    }

    private void addShortcutItem(JPopupMenu menu, String label, byte code) {
        addMenuAction(menu, label, () -> session.sendSystemShortcut(code));
    }

    public void setInputPaused(boolean paused) {
        canvasView.setInputPaused(paused);
    }

    private void updatePauseButtonUi(boolean paused) {
        if (paused) {
            pauseInputBtn.setText("Tiếp tục");
            pauseInputBtn.setIcon(BieuTuongVector.of(BieuTuongVector.Kind.PLAY));
            pauseInputBtn.setVariant(ButtonVariant.ACCENT);
        } else {
            pauseInputBtn.setText("Tạm dừng");
            pauseInputBtn.setIcon(BieuTuongVector.of(BieuTuongVector.Kind.PAUSE));
            pauseInputBtn.setVariant(ButtonVariant.SECONDARY);
        }
    }

    private void updateVoiceButtonUi(boolean active) {
        voiceBtn.setVariant(active ? ButtonVariant.ACCENT : ButtonVariant.SECONDARY);
        voiceBtn.setText(active ? "Đang thoại" : "Đàm thoại");
        drawerPanel.updateVoiceButtonState(active);
    }

    private void toggleDrawer() {
        drawerVisible = !drawerVisible;
        if (drawerVisible) {
            unreadCount = 0;
            drawerToggleBtn.setText("Ẩn Chat & Tệp");
            add(drawerPanel, BorderLayout.EAST);
        } else {
            drawerToggleBtn.setText("Chat & Tệp");
            remove(drawerPanel);
            canvasView.requestFocusInWindow();
        }
        revalidate();
        repaint();
    }

    private void toggleFullscreen() {
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        fullscreen = !fullscreen;
        dispose();
        setUndecorated(fullscreen);
        if (fullscreen && gd.isFullScreenSupported()) {
            gd.setFullScreenWindow(this);
            BaoVeChupCuaSo.excludeFromScreenCapture(this);
        } else {
            gd.setFullScreenWindow(null);
            setVisible(true);
            BaoVeChupCuaSo.excludeFromScreenCapture(this);
        }
        canvasView.requestFocusInWindow();
    }

    private void saveRemoteScreenshot() {
        BufferedImage shot = session.getSnapshotImage();
        if (shot == null) {
            JOptionPane.showMessageDialog(this, "Chưa có khung hình để lưu.", "Chụp màn hình", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            Path dir = Path.of(System.getProperty("user.home", "."), "Downloads", "DieuKhienTuXa", "Screenshots");
            Files.createDirectories(dir);
            String fileName = "Remote_" + session.getRemoteHostName() + "_" + LocalDateTime.now().format(SHOT_STAMP) + ".png";
            Path out = dir.resolve(fileName);
            ImageIO.write(shot, "png", out.toFile());
            drawerPanel.appendSystemNotice("Đã lưu ảnh chụp màn hình: " + out);
            JOptionPane.showMessageDialog(this, "Đã lưu ảnh chụp màn hình từ xa tại:\n" + out,
                    "Lưu ảnh thành công", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Lỗi lưu ảnh: " + ex.getMessage(), "Lỗi", JOptionPane.ERROR_MESSAGE);
        }
        canvasView.requestFocusInWindow();
    }

    public void onFrameArrived(BufferedImage canvas) {
        canvasView.updateFrame(canvas);
    }

    public void updateTelemetryHud(ThongKeLuong s) {
        String rtt = s.rttMs() > 0 ? String.format(Locale.ROOT, "%.0f ms", s.rttMs()) : "<1 ms";
        hudMetricsLabel.setText(String.format(Locale.ROOT,
                "%.0f FPS • %s • %.0f KB/s", s.fps(), rtt, s.throughputKbps()));
    }

    public void onMonitorChanged(int monitorIndex, int screenW, int screenH, int totalOptions, String label) {
        String badgeHost = session.getRemoteHostName().isBlank() ? "Máy đối tác" : session.getRemoteHostName();
        connectionBadge.updateStatus(badgeHost, ChuDeGiaoDien.STATUS_LIVE);
        connectionBadge.setToolTipText(badgeHost + " (" + screenW + "x" + screenH + ") — " + label);
        monitorBtn.setVisible(totalOptions > 1);
        monitorBtn.setToolTipText("Đang xem: " + label + " (Bấm để chuyển màn hình)");
        drawerPanel.appendSystemNotice("Đã chuyển sang: " + label);
        canvasView.repaint();
    }

    public void onPermissionUpdated(CheDoQuyen newMode) {
        permissionBadge.updateStatus(
                compactPermissionLabel(newMode),
                newMode.canControlInput() ? ChuDeGiaoDien.ACCENT : ChuDeGiaoDien.STATUS_STANDBY
        );
        permissionBadge.setToolTipText(newMode.getDisplayName());
        if (!newMode.canControlInput()) {
            onPrivacyModeUpdated(false);
        }
        drawerPanel.appendSystemNotice("Máy chủ đổi quyền phiên sang: " + newMode.getDisplayName());
        canvasView.repaint();
    }

    public void onPrivacyModeUpdated(boolean active) {
        privacyBtn.setVariant(active ? ButtonVariant.ACCENT : ButtonVariant.SECONDARY);
        privacyBtn.setText(active ? "Đang ẩn" : "Riêng tư");
        drawerPanel.appendSystemNotice(active
                ? "Đã bật Màn hình riêng tư: Màn hình vật lý tại máy chủ đã che tối chống nhìn trộm"
                : "Đã tắt Màn hình riêng tư: Màn hình vật lý tại máy chủ hiển thị trở lại");
    }

    public void onVoiceStateUpdated(boolean active, String detail) {
        updateVoiceButtonUi(active);
        if (detail != null && !detail.isBlank()) {
            drawerPanel.appendSystemNotice(detail);
        }
    }

    public void onChatArrived(String sender, String message, long timestamp) {
        drawerPanel.appendChatMessage(sender, message, timestamp, false);
        if (!drawerVisible) {
            unreadCount++;
            drawerToggleBtn.setText("Chat & Tệp (" + unreadCount + ")");
        }
    }

    public void onClipboardArrived(String text) {
        drawerPanel.appendSystemNotice("Đã nhận Clipboard từ máy chủ (" + text.length() + " ký tự)");
    }

    public void onTransferStarted(String fileName, long totalBytes, boolean outgoing) {
        if (!drawerVisible) {
            toggleDrawer();
        }
        drawerPanel.updateTransferProgress(fileName, 0, totalBytes, outgoing);
    }

    public void onTransferProgress(String fileName, long done, long total, boolean outgoing) {
        drawerPanel.updateTransferProgress(fileName, done, total, outgoing);
    }

    public void onTransferCompleted(String fileName, boolean verified, boolean outgoing, String note) {
        drawerPanel.completeTransfer(note, verified);
    }

    public void onTransferFailed(String fileName, String reason, boolean outgoing) {
        drawerPanel.completeTransfer("Lỗi tệp " + fileName + ": " + reason, false);
    }

    public void onRemoteDisconnected(String reason) {
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        if (gd.getFullScreenWindow() == this) {
            gd.setFullScreenWindow(null);
        }
        dispose();
        if (onSessionClosed != null) {
            onSessionClosed.run();
        }
    }

    private void requestCleanDisconnect() {
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        if (gd.getFullScreenWindow() == this) {
            gd.setFullScreenWindow(null);
        }
        session.disconnect();
        dispose();
        if (onSessionClosed != null) {
            onSessionClosed.run();
        }
    }
}
