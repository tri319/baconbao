package com.deskanywhere.ui;

import com.deskanywhere.client.ClientSession;
import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.model.StreamStats;
import com.deskanywhere.protocol.TcpFrame;
import com.deskanywhere.ui.UiTheme.ButtonVariant;
import com.deskanywhere.ui.UiTheme.KeycapBadge;
import com.deskanywhere.ui.UiTheme.ModernButton;
import com.deskanywhere.ui.UiTheme.StatusBadge;
import com.deskanywhere.util.WindowCaptureGuard;
import java.awt.BorderLayout;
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
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.WindowConstants;

/**
 * Dedicated full-screen-capable Remote Desktop workspace window.
 * Houses the live {@link RemoteCanvasView}, top instrument bar, system shortcut dispatcher,
 * PNG screenshot capture, and collapsible {@link CollaborationDrawerPanel}.
 */
public final class RemoteSessionFrame extends JFrame {

    private static final DateTimeFormatter SHOT_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final ClientSession session;
    private final Runnable onSessionClosed;
    private final RemoteCanvasView canvasView;
    private final CollaborationDrawerPanel drawerPanel;

    private final StatusBadge connectionBadge;
    private final StatusBadge permissionBadge;
    private final JLabel hudMetricsLabel = new JLabel("0.0 FPS  |  -- ms  |  0.0 KB/s");

    private final ModernButton pauseInputBtn = new ModernButton(
            "Tạm dừng chuột/phím", VectorIcons.of(VectorIcons.Kind.PAUSE), ButtonVariant.SECONDARY);
    private final ModernButton scaleToggleBtn = new ModernButton(
            "Tỷ lệ: Vừa khung", null, ButtonVariant.SECONDARY);
    private final JComboBox<String> streamPresetCombo = new JComboBox<>(new String[]{
            "Mượt 40 FPS (60%)", "Sắc nét (82%)", "Siêu mượt 60 FPS"
    });
    private final ModernButton drawerToggleBtn = new ModernButton(
            "Chat & Tệp", VectorIcons.of(VectorIcons.Kind.CHAT), ButtonVariant.SECONDARY);

    private boolean drawerVisible = false;
    private boolean fullscreen = false;
    private int unreadCount = 0;

    public RemoteSessionFrame(ClientSession session, Runnable onSessionClosed) {
        super("DeskAnywhere — Đang kết nối tới " + session.getRemoteHostName() + " (" + session.getRemoteEndpoint() + ")");
        this.session = session;
        this.onSessionClosed = onSessionClosed;

        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(980, 620));
        setSize(1280, 800);
        setLocationRelativeTo(null);
        getContentPane().setBackground(UiTheme.BG_APP);
        setLayout(new BorderLayout());

        this.connectionBadge = new StatusBadge(
                session.getRemoteHostName() + " (" + session.getRemoteScreenW() + "x" + session.getRemoteScreenH() + ")",
                UiTheme.STATUS_LIVE
        );
        this.permissionBadge = new StatusBadge(
                session.getPermissionMode().getDisplayName(),
                session.getPermissionMode().canControlInput() ? UiTheme.ACCENT : UiTheme.STATUS_STANDBY
        );

        this.canvasView = new RemoteCanvasView(session, this::updatePauseButtonUi, this::toggleFullscreen);

        Path downloadDir = Path.of(System.getProperty("user.home", "."), "Downloads", "DeskAnywhere");
        this.drawerPanel = new CollaborationDrawerPanel(
                "Chat & Truyền tệp TCP",
                this::handleOutgoingChat,
                session::sendFile,
                this::handleOutgoingClipboard,
                downloadDir
        );
        this.drawerPanel.setSessionActive(true);
        this.drawerPanel.setPreferredSize(new Dimension(340, 0));
        this.drawerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 1, 0, 0, UiTheme.BORDER_HAIRLINE),
                BorderFactory.createEmptyBorder(14, 14, 14, 14)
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
                WindowCaptureGuard.excludeFromScreenCapture(RemoteSessionFrame.this);
                canvasView.requestFocusInWindow();
            }
        });
    }

    @Override
    public void setVisible(boolean b) {
        super.setVisible(b);
        if (b) {
            WindowCaptureGuard.excludeFromScreenCapture(this);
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
        bar.setBackground(UiTheme.BG_SIDEBAR);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, UiTheme.BORDER_HAIRLINE),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)
        ));

        // Left telemetry cluster
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        left.add(connectionBadge);
        left.add(permissionBadge);

        hudMetricsLabel.setFont(UiTheme.FONT_MONO);
        hudMetricsLabel.setForeground(UiTheme.TEXT_SECONDARY);
        hudMetricsLabel.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        left.add(hudMetricsLabel);
        bar.add(left, BorderLayout.WEST);

        // Right control cluster
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.setOpaque(false);

        pauseInputBtn.setFocusable(false);
        pauseInputBtn.addActionListener(e -> {
            canvasView.setInputPaused(!canvasView.isInputPaused());
            canvasView.requestFocusInWindow();
        });
        right.add(pauseInputBtn);
        right.add(new KeycapBadge("F9"));

        scaleToggleBtn.setFocusable(false);
        scaleToggleBtn.addActionListener(e -> {
            boolean fit = !canvasView.isFitToWindow();
            canvasView.setFitToWindow(fit);
            scaleToggleBtn.setText(fit ? "Tỷ lệ: Vừa khung" : "Tỷ lệ: 1:1");
            canvasView.requestFocusInWindow();
        });
        right.add(scaleToggleBtn);

        UiTheme.styleComboBox(streamPresetCombo, UiTheme.FONT_BODY);
        streamPresetCombo.setPreferredSize(new Dimension(156, 34));
        streamPresetCombo.addActionListener(e -> {
            int idx = streamPresetCombo.getSelectedIndex();
            int q = switch (idx) {
                case 1 -> 82;
                case 2 -> 48;
                default -> 60;
            };
            int fps = switch (idx) {
                case 1 -> 30;
                case 2 -> 60;
                default -> 40;
            };
            session.sendStreamConfig(q, fps, true, true);
            canvasView.requestFocusInWindow();
        });
        right.add(streamPresetCombo);

        ModernButton refreshBtn = new ModernButton("", VectorIcons.of(VectorIcons.Kind.REFRESH), ButtonVariant.SECONDARY);
        refreshBtn.setToolTipText("Yêu cầu khung hình đầy đủ (Keyframe)");
        refreshBtn.setPreferredSize(new Dimension(38, 36));
        refreshBtn.setFocusable(false);
        refreshBtn.addActionListener(e -> {
            session.sendStreamConfig(60, 40, true, true);
            canvasView.requestFocusInWindow();
        });
        right.add(refreshBtn);

        ModernButton shortcutsBtn = new ModernButton("Phím tắt", VectorIcons.of(VectorIcons.Kind.CURSOR), ButtonVariant.SECONDARY);
        shortcutsBtn.setFocusable(false);
        JPopupMenu shortcutMenu = buildShortcutsMenu();
        shortcutsBtn.addActionListener(e -> shortcutMenu.show(shortcutsBtn, 0, shortcutsBtn.getHeight() + 4));
        right.add(shortcutsBtn);

        ModernButton screenshotBtn = new ModernButton("Chụp ảnh", VectorIcons.of(VectorIcons.Kind.CAMERA), ButtonVariant.SECONDARY);
        screenshotBtn.setFocusable(false);
        screenshotBtn.addActionListener(e -> saveRemoteScreenshot());
        right.add(screenshotBtn);

        drawerToggleBtn.setFocusable(false);
        drawerToggleBtn.addActionListener(e -> toggleDrawer());
        right.add(drawerToggleBtn);

        ModernButton exitBtn = new ModernButton("Thoát (EXIT)", VectorIcons.of(VectorIcons.Kind.DISCONNECT), ButtonVariant.DANGER);
        exitBtn.setFocusable(false);
        exitBtn.addActionListener(e -> requestCleanDisconnect());
        right.add(exitBtn);

        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JPopupMenu buildShortcutsMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(UiTheme.BG_CARD);
        menu.setBorder(BorderFactory.createLineBorder(UiTheme.BORDER_HAIRLINE));

        addShortcutItem(menu, "Chuyển cửa sổ (Alt + Tab)", TcpFrame.SHORTCUT_ALT_TAB);
        addShortcutItem(menu, "Hiện màn hình nền (Win + D)", TcpFrame.SHORTCUT_SHOW_DESKTOP);
        addShortcutItem(menu, "Mở Task Manager (Ctrl + Shift + Esc)", TcpFrame.SHORTCUT_TASK_MANAGER);
        addShortcutItem(menu, "Gửi tổ hợp Sao chép (Ctrl + C)", TcpFrame.SHORTCUT_COPY);
        addShortcutItem(menu, "Gửi tổ hợp Dán (Ctrl + V)", TcpFrame.SHORTCUT_PASTE);
        return menu;
    }

    private void addShortcutItem(JPopupMenu menu, String label, byte code) {
        JMenuItem item = new JMenuItem(label);
        item.setFont(UiTheme.FONT_BODY);
        item.setBackground(UiTheme.BG_CARD);
        item.setForeground(UiTheme.TEXT_PRIMARY);
        item.addActionListener(e -> {
            session.sendSystemShortcut(code);
            canvasView.requestFocusInWindow();
        });
        menu.add(item);
    }

    public void setInputPaused(boolean paused) {
        canvasView.setInputPaused(paused);
    }

    private void updatePauseButtonUi(boolean paused) {
        if (paused) {
            pauseInputBtn.setText("Tiếp tục điều khiển");
            pauseInputBtn.setIcon(VectorIcons.of(VectorIcons.Kind.PLAY));
            pauseInputBtn.setVariant(ButtonVariant.ACCENT);
        } else {
            pauseInputBtn.setText("Tạm dừng chuột/phím");
            pauseInputBtn.setIcon(VectorIcons.of(VectorIcons.Kind.PAUSE));
            pauseInputBtn.setVariant(ButtonVariant.SECONDARY);
        }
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
            WindowCaptureGuard.excludeFromScreenCapture(this);
        } else {
            gd.setFullScreenWindow(null);
            setVisible(true);
            WindowCaptureGuard.excludeFromScreenCapture(this);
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
            Path dir = Path.of(System.getProperty("user.home", "."), "Downloads", "DeskAnywhere", "Screenshots");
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

    public void updateTelemetryHud(StreamStats s) {
        String rtt = s.rttMs() > 0 ? String.format(Locale.ROOT, "%.1f ms", s.rttMs()) : "< 1.0 ms";
        hudMetricsLabel.setText(String.format(Locale.ROOT,
                "%.1f FPS  |  %s  |  %.1f KB/s", s.fps(), rtt, s.throughputKbps()));
    }

    public void onPermissionUpdated(PermissionMode newMode) {
        permissionBadge.updateStatus(
                newMode.getDisplayName(),
                newMode.canControlInput() ? UiTheme.ACCENT : UiTheme.STATUS_STANDBY
        );
        drawerPanel.appendSystemNotice("Máy chủ đổi quyền phiên sang: " + newMode.getDisplayName());
        canvasView.repaint();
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
