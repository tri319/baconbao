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
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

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
    private boolean remotePrivacyActiveUi = false;
    private Rectangle windowedBounds;
    private int windowedExtendedState = JFrame.NORMAL;
    private int unreadCount = 0;
    private JMenuItem muteMicMenuItem;
    private final List<JMenuItem> controlOnlyMenuItems = new ArrayList<>();
    private Consumer<String> onLocalChatSent;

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

        String fullHost = session.getRemoteHostName().isBlank() ? "Máy đối tác" : session.getRemoteHostName();
        String badgeHost = fullHost.length() > 14 ? fullHost.substring(0, 13) + "…" : fullHost;
        this.connectionBadge = new StatusBadge(badgeHost, ChuDeGiaoDien.STATUS_LIVE);
        this.connectionBadge.setToolTipText(fullHost + " (" + session.getRemoteScreenW() + "x" + session.getRemoteScreenH() + ")");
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
            if (!session.isConnected()) {
                drawerPanel.appendSystemNotice(msg);
            }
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
        installGlobalFunctionKeyBindings();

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

            @Override
            public void windowDeactivated(WindowEvent e) {
                canvasView.releaseAllLocalHeldInputs();
            }
        });
    }

    public void setOnLocalChatSent(Consumer<String> onLocalChatSent) {
        this.onLocalChatSent = onLocalChatSent;
    }

    private void installGlobalFunctionKeyBindings() {
        var inputMap = getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        var actionMap = getRootPane().getActionMap();
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F9, 0), "togglePauseInput");
        actionMap.put("togglePauseInput", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                canvasView.setInputPaused(!canvasView.isInputPaused());
            }
        });
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), "toggleFullscreen");
        actionMap.put("toggleFullscreen", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                toggleFullscreen();
            }
        });
    }

    private void handleOutgoingChat(String msg) {
        session.sendChatMessage(msg);
        drawerPanel.appendChatMessage("Bạn (Điều khiển)", msg, System.currentTimeMillis(), true);
        if (onLocalChatSent != null) {
            onLocalChatSent.accept(msg);
        }
    }

    private void handleOutgoingClipboard() {
        boolean sent = session.pushLocalClipboard();
        drawerPanel.appendSystemNotice(sent
                ? "Đã gửi văn bản Clipboard tới máy chủ"
                : "Clipboard đang trống hoặc không phải văn bản thuần (chưa gửi).");
    }

    private JPanel buildInstrumentToolbar() {
        JPanel bar = new JPanel(new BorderLayout(8, 0));
        bar.setBackground(ChuDeGiaoDien.BG_CARD);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, ChuDeGiaoDien.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(7, 10, 7, 10)
        ));

        // Left telemetry & security cluster in single-line BoxLayout so it never wraps/clips vertically
        JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.X_AXIS));
        left.add(connectionBadge);
        left.add(Box.createHorizontalStrut(5));
        left.add(e2eeBadge);
        left.add(Box.createHorizontalStrut(5));
        left.add(permissionBadge);
        left.add(Box.createHorizontalStrut(8));

        hudMetricsLabel.setFont(new java.awt.Font("Consolas", java.awt.Font.PLAIN, 12));
        hudMetricsLabel.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        hudMetricsLabel.setMinimumSize(new Dimension(0, 18));
        left.add(hudMetricsLabel);
        left.add(Box.createHorizontalGlue());
        bar.add(left, BorderLayout.CENTER);

        // Right v2.0 control cluster
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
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
            if (!session.isConnected()) {
                drawerPanel.appendSystemNotice(status);
            }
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
        btn.setIconTextGap(5);
        btn.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
    }

    private static String compactPermissionLabel(CheDoQuyen mode) {
        return mode.canControlInput() ? "Toàn quyền" : "Chỉ xem";
    }

    private JPopupMenu buildShortcutsAndToolsMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(Color.WHITE);
        menu.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_HAIRLINE));

        muteMicMenuItem = addMenuAction(menu, "Tắt tiếng Micro của tôi (Mute khi đàm thoại)", () -> {
            if (!session.isVoiceCallActive()) {
                return;
            }
            boolean nextMute = !session.isMicMuted();
            session.setMicMuted(nextMute);
            updateMuteMicMenuText();
            drawerPanel.appendSystemNotice(nextMute
                    ? "Đã tạm tắt tiếng Micro của bạn (vẫn nghe đối tác bình thường)"
                    : "Đã mở lại tiếng Micro của bạn");
        });
        addMenuAction(menu, "Chuyển đổi màn hình đối tác (Đa màn hình)", () -> session.cycleRemoteMonitor());
        addMenuAction(menu, "Chụp và lưu ảnh màn hình từ xa (.png)", this::saveRemoteScreenshot);
        addMenuAction(menu, "Bật / Tắt chế độ toàn màn hình (F11)", this::toggleFullscreen);
        menu.addSeparator();

        addMenuAction(menu, "Xóa toàn bộ nét vẽ Laser trên màn hình", () -> canvasView.clearAnnotations());
        addMenuAction(menu, "Màu bút Laser: Đỏ nổi bật", () -> selectLaserColor(LopVeButLaser.COLOR_RED));
        addMenuAction(menu, "Màu bút Laser: Xanh dương", () -> selectLaserColor(LopVeButLaser.COLOR_BLUE));
        addMenuAction(menu, "Màu bút Laser: Xanh lá", () -> selectLaserColor(LopVeButLaser.COLOR_GREEN));
        menu.addSeparator();

        controlOnlyMenuItems.clear();
        controlOnlyMenuItems.add(addShortcutItem(menu, "Chuyển cửa sổ (Alt + Tab)", KhungGoiTcp.SHORTCUT_ALT_TAB));
        controlOnlyMenuItems.add(addShortcutItem(menu, "Hiện màn hình nền (Win + D)", KhungGoiTcp.SHORTCUT_SHOW_DESKTOP));
        controlOnlyMenuItems.add(addShortcutItem(menu, "Mở Task Manager (Ctrl + Shift + Esc)", KhungGoiTcp.SHORTCUT_TASK_MANAGER));
        controlOnlyMenuItems.add(addShortcutItem(menu, "Khóa máy chủ (Win + L)", KhungGoiTcp.SHORTCUT_LOCK_WORKSTATION));
        controlOnlyMenuItems.add(addShortcutItem(menu, "Gửi tổ hợp Sao chép (Ctrl + C)", KhungGoiTcp.SHORTCUT_COPY));
        controlOnlyMenuItems.add(addShortcutItem(menu, "Gửi tổ hợp Dán (Ctrl + V)", KhungGoiTcp.SHORTCUT_PASTE));

        menu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                if (muteMicMenuItem != null) {
                    muteMicMenuItem.setEnabled(session.isVoiceCallActive());
                    updateMuteMicMenuText();
                }
                boolean canControl = session.getPermissionMode().canControlInput() && !canvasView.isInputPaused();
                for (JMenuItem item : controlOnlyMenuItems) {
                    item.setEnabled(canControl);
                }
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
            }
        });
        return menu;
    }

    private void updateMuteMicMenuText() {
        if (muteMicMenuItem != null) {
            muteMicMenuItem.setText(session.isMicMuted()
                    ? "Bật lại tiếng Micro của tôi (Đang tắt tiếng)"
                    : "Tắt tiếng Micro của tôi (Mute khi đàm thoại)");
        }
    }

    private void selectLaserColor(byte colorId) {
        this.activeLaserColor = colorId;
        canvasView.setAnnotationMode(true, colorId);
        laserBtn.setVariant(ButtonVariant.ACCENT);
        laserBtn.setText("Đang vẽ");
    }

    private JMenuItem addMenuAction(JPopupMenu menu, String label, Runnable action) {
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
        return item;
    }

    private JMenuItem addShortcutItem(JPopupMenu menu, String label, byte code) {
        return addMenuAction(menu, label, () -> session.sendSystemShortcut(code));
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
        if (!active) {
            session.setMicMuted(false);
        }
        updateMuteMicMenuText();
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
        canvasView.releaseAllLocalHeldInputs();
        if (!fullscreen) {
            windowedExtendedState = getExtendedState();
            if ((windowedExtendedState & JFrame.MAXIMIZED_BOTH) == 0) {
                windowedBounds = getBounds();
            }
            fullscreen = true;
            dispose();
            setUndecorated(true);
            setExtendedState(JFrame.MAXIMIZED_BOTH);
            setVisible(true);
        } else {
            fullscreen = false;
            dispose();
            setUndecorated(false);
            setExtendedState(windowedExtendedState);
            if ((windowedExtendedState & JFrame.MAXIMIZED_BOTH) == 0 && windowedBounds != null) {
                setBounds(windowedBounds);
            }
            setVisible(true);
        }
        BaoVeChupCuaSo.excludeFromScreenCapture(this);
        SwingUtilities.invokeLater(canvasView::requestFocusInWindow);
    }

    private void saveRemoteScreenshot() {
        BufferedImage shot = session.getSnapshotImage();
        if (shot == null) {
            JOptionPane.showMessageDialog(this, "Chưa có khung hình để lưu.", "Chụp màn hình", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String rawHost = session.getRemoteHostName();
        Thread ioThread = new Thread(() -> {
            try {
                Path dir = Path.of(System.getProperty("user.home", "."), "Downloads", "DieuKhienTuXa", "Screenshots");
                Files.createDirectories(dir);
                String safeHost = rawHost.replaceAll("[^a-zA-Z0-9._-]", "_");
                if (safeHost.isBlank()) {
                    safeHost = "MayDoiTac";
                }
                String fileName = "Remote_" + safeHost + "_" + LocalDateTime.now().format(SHOT_STAMP) + ".png";
                Path out = dir.resolve(fileName);
                ImageIO.write(shot, "png", out.toFile());
                SwingUtilities.invokeLater(() -> {
                    drawerPanel.appendSystemNotice("Đã lưu ảnh chụp màn hình: " + out);
                    if (isDisplayable()) {
                        JOptionPane.showMessageDialog(this, "Đã lưu ảnh chụp màn hình từ xa tại:\n" + out,
                                "Lưu ảnh thành công", JOptionPane.INFORMATION_MESSAGE);
                        canvasView.requestFocusInWindow();
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    if (isDisplayable()) {
                        JOptionPane.showMessageDialog(this, "Lỗi lưu ảnh: " + ex.getMessage(), "Lỗi", JOptionPane.ERROR_MESSAGE);
                        canvasView.requestFocusInWindow();
                    }
                });
            }
        }, "DieuKhienTuXa-SaveScreenshot");
        ioThread.setDaemon(true);
        ioThread.start();
    }

    public void onFrameArrived(BufferedImage canvas) {
        canvasView.updateFrame(canvas);
    }

    public void updateTelemetryHud(ThongKeLuong s) {
        String rtt = s.rttMs() > 0 ? String.format(Locale.ROOT, "%.0f ms", s.rttMs()) : "<1 ms";
        if (s.fps() < 0.5 && session.isConnected() && s.totalFrames() > 0) {
            hudMetricsLabel.setText(String.format(Locale.ROOT, "Màn hình tĩnh • %s • 0 KB/s", rtt));
        } else {
            hudMetricsLabel.setText(String.format(Locale.ROOT,
                    "%.0f FPS • %s • %.0f KB/s", s.fps(), rtt, s.throughputKbps()));
        }
    }

    public void onMonitorChanged(int monitorIndex, int screenW, int screenH, int totalOptions, String label) {
        String fullHost = session.getRemoteHostName().isBlank() ? "Máy đối tác" : session.getRemoteHostName();
        String badgeHost = fullHost.length() > 14 ? fullHost.substring(0, 13) + "…" : fullHost;
        connectionBadge.updateStatus(badgeHost, ChuDeGiaoDien.STATUS_LIVE);
        connectionBadge.setToolTipText(fullHost + " (" + screenW + "x" + screenH + ") — " + label);
        monitorBtn.setVisible(totalOptions > 1);
        monitorBtn.setToolTipText("Đang xem: " + label + " (Bấm để chuyển màn hình)");
        drawerPanel.appendSystemNotice("Đã chuyển sang: " + label);
        canvasView.repaint();
    }

    public void onPermissionUpdated(CheDoQuyen newMode) {
        canvasView.releaseAllLocalHeldInputs();
        permissionBadge.updateStatus(
                compactPermissionLabel(newMode),
                newMode.canControlInput() ? ChuDeGiaoDien.ACCENT : ChuDeGiaoDien.STATUS_STANDBY
        );
        permissionBadge.setToolTipText(newMode.getDisplayName());
        if (!newMode.canControlInput() && remotePrivacyActiveUi) {
            onPrivacyModeUpdated(false);
        }
        drawerPanel.appendSystemNotice("Máy chủ đổi quyền phiên sang: " + newMode.getDisplayName());
        canvasView.repaint();
    }

    public void onPrivacyModeUpdated(boolean active) {
        this.remotePrivacyActiveUi = active;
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
        canvasView.cleanup();
        dispose();
        if (onSessionClosed != null) {
            onSessionClosed.run();
        }
    }

    private void requestCleanDisconnect() {
        canvasView.cleanup();
        session.disconnect();
        dispose();
        if (onSessionClosed != null) {
            onSessionClosed.run();
        }
    }
}
