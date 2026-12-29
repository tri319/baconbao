package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.tienich.BaoVeChupCuaSo;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/**
 * Enterprise Privacy Black Screen ("Màn hình Riêng tư" chống nhìn trộm) displayed on the Host physical monitor(s).
 *
 * Technical breakthrough:
 * 1. Applies Win32 {@code SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE)} so the physical monitor in front of
 *    bystanders shows a dark privacy shield, while {@code Robot.createScreenCapture} sees 100% cleanly through it
 *    to the real desktop apps underneath!
 * 2. Applies Win32 {@code WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_NOACTIVATE} on the full-screen curtain so every
 *    remote mouse click, drag, scroll, and keystroke passes directly through to the desktop underneath!
 * 3. Displays a compact local emergency unlock bar (also excluded from capture) so the physical owner sitting at
 *    the Host PC can always restore the screen locally with 1 click if needed.
 */
public final class ManChanRiengTu {

    private JFrame curtainFrame;
    private JFrame localUnlockBarFrame;
    private volatile boolean active = false;
    private volatile boolean disposed = false;
    private volatile String controllerLabel = "Thiết bị từ xa";
    private volatile Runnable onLocalEmergencyDisable;
    private volatile Rectangle currentVirtualBounds = new Rectangle(0, 0, 1920, 1080);

    public void setOnLocalEmergencyDisable(Runnable callback) {
        this.onLocalEmergencyDisable = callback;
    }

    public boolean isActive() {
        return active;
    }

    public void setPrivacyActive(boolean enable, String remoteControllerName) {
        if (disposed) {
            this.active = false;
            return;
        }
        this.active = enable;
        if (remoteControllerName != null && !remoteControllerName.isBlank()) {
            this.controllerLabel = remoteControllerName;
        }
        SwingUtilities.invokeLater(() -> {
            if (disposed) {
                hideCurtainOnEdt();
                return;
            }
            if (this.active) {
                showCurtainOnEdt();
            } else {
                hideCurtainOnEdt();
            }
        });
    }

    public void dispose() {
        this.disposed = true;
        this.active = false;
        SwingUtilities.invokeLater(() -> {
            if (curtainFrame != null) {
                curtainFrame.dispose();
                curtainFrame = null;
            }
            if (localUnlockBarFrame != null) {
                localUnlockBarFrame.dispose();
                localUnlockBarFrame = null;
            }
        });
    }

    private void showCurtainOnEdt() {
        if (disposed || !active) {
            hideCurtainOnEdt();
            return;
        }
        Rectangle virtualBounds = computeFullVirtualScreenBounds();
        this.currentVirtualBounds = virtualBounds;

        if (curtainFrame == null) {
            curtainFrame = new JFrame("DieuKhienTuXa-PrivacyBlackCurtain");
            curtainFrame.setUndecorated(true);
            curtainFrame.setType(Window.Type.UTILITY);
            curtainFrame.setFocusableWindowState(false);
            curtainFrame.setAlwaysOnTop(true);
            curtainFrame.setBackground(new Color(0, 0, 0, 0));

            JPanel shieldPanel = new JPanel() {
                @Override
                protected void paintComponent(Graphics g) {
                    paintPrivacyShield((Graphics2D) g, getWidth(), getHeight(), currentVirtualBounds, controllerLabel);
                }
            };
            shieldPanel.setOpaque(false);
            curtainFrame.setContentPane(shieldPanel);
        }

        curtainFrame.setBounds(virtualBounds);
        if (!curtainFrame.isVisible()) {
            curtainFrame.setVisible(true);
        }
        // Apply both Anti-Capture (invisible to remote Robot capture!) and Click-Through (remote clicks pass through!)
        boolean excludedOk = BaoVeChupCuaSo.excludeFromScreenCapture(curtainFrame);
        boolean clickThroughOk = BaoVeChupCuaSo.makeWindowClickThrough(curtainFrame);
        if (!excludedOk || !clickThroughOk) {
            // Abort immediately if native capture-exclusion or click-through failed so remote screen doesn't black out
            // and local/remote mouse clicks aren't frozen!
            this.active = false;
            hideCurtainOnEdt();
            Runnable cb = this.onLocalEmergencyDisable;
            if (cb != null) {
                cb.run();
            }
            return;
        }
        curtainFrame.repaint();

        // Compact local emergency unlock bar at bottom-center of primary screen (also invisible to remote capture)
        if (localUnlockBarFrame == null) {
            localUnlockBarFrame = new JFrame("DieuKhienTuXa-PrivacyLocalUnlock");
            localUnlockBarFrame.setUndecorated(true);
            localUnlockBarFrame.setType(Window.Type.UTILITY);
            localUnlockBarFrame.setFocusableWindowState(false);
            localUnlockBarFrame.setAlwaysOnTop(true);

            JPanel bar = new JPanel(new BorderLayout());
            bar.setBackground(new Color(24, 29, 38));
            bar.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(59, 130, 246), 1),
                    BorderFactory.createEmptyBorder(6, 10, 6, 10)
            ));

            ModernButton unlockBtn = new ModernButton(
                    "Mở lại màn hình tại máy chủ",
                    BieuTuongVector.of(BieuTuongVector.Kind.EYE),
                    ButtonVariant.SECONDARY
            );
            unlockBtn.setFocusable(false);
            unlockBtn.addActionListener(e -> {
                setPrivacyActive(false, "");
                Runnable cb = this.onLocalEmergencyDisable;
                if (cb != null) {
                    cb.run();
                }
            });

            JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
            row.setOpaque(false);
            row.add(unlockBtn);
            bar.add(row, BorderLayout.CENTER);
            localUnlockBarFrame.setContentPane(bar);
            localUnlockBarFrame.pack();
        }

        Rectangle primaryBounds = computePrimaryMonitorBounds();
        int bw = Math.max(240, localUnlockBarFrame.getWidth());
        int bh = Math.max(44, localUnlockBarFrame.getHeight());
        localUnlockBarFrame.setBounds(
                primaryBounds.x + (primaryBounds.width - bw) / 2,
                primaryBounds.y + primaryBounds.height - bh - 56,
                bw,
                bh
        );
        if (!localUnlockBarFrame.isVisible()) {
            localUnlockBarFrame.setVisible(true);
        }
        if (!BaoVeChupCuaSo.excludeFromScreenCapture(localUnlockBarFrame)) {
            localUnlockBarFrame.setVisible(false);
        }
    }

    private void hideCurtainOnEdt() {
        if (localUnlockBarFrame != null && localUnlockBarFrame.isVisible()) {
            localUnlockBarFrame.setVisible(false);
        }
        if (curtainFrame != null && curtainFrame.isVisible()) {
            curtainFrame.setVisible(false);
        }
    }

    private static Rectangle computePrimaryMonitorBounds() {
        try {
            GraphicsDevice def = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
            if (def != null) {
                Rectangle b = def.getDefaultConfiguration().getBounds();
                if (b.width > 0 && b.height > 0) {
                    return b;
                }
            }
        } catch (Exception ignored) {
        }
        Dimension d = Toolkit.getDefaultToolkit().getScreenSize();
        return new Rectangle(0, 0, Math.max(640, d.width), Math.max(480, d.height));
    }

    private static Rectangle computeFullVirtualScreenBounds() {
        try {
            GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            Rectangle union = null;
            for (GraphicsDevice gd : devices) {
                Rectangle b = gd.getDefaultConfiguration().getBounds();
                union = (union == null) ? new Rectangle(b) : union.union(b);
            }
            if (union != null && union.width > 0 && union.height > 0) {
                return union;
            }
        } catch (Exception ignored) {
        }
        Dimension d = Toolkit.getDefaultToolkit().getScreenSize();
        return new Rectangle(0, 0, Math.max(640, d.width), Math.max(480, d.height));
    }

    private static void paintPrivacyShield(Graphics2D g, int w, int h, Rectangle virtualBounds, String peerLabel) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            ChuDeGiaoDien.enableAntialiasing(g2);
            // Alpha 254 keeps Win32 UpdateLayeredWindow active while rendering pitch-dark to human eyes
            g2.setColor(new Color(11, 14, 20, 254));
            g2.fillRect(0, 0, w, h);

            // Draw privacy card centered cleanly on each individual monitor (never split across dual-monitor bezel)
            boolean paintedPerMonitor = false;
            try {
                GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
                if (devices != null && devices.length > 0 && virtualBounds != null) {
                    for (GraphicsDevice gd : devices) {
                        Rectangle mb = gd.getDefaultConfiguration().getBounds();
                        int relX = mb.x - virtualBounds.x;
                        int relY = mb.y - virtualBounds.y;
                        paintPrivacyCardInRect(g2, relX, relY, mb.width, mb.height, peerLabel);
                        paintedPerMonitor = true;
                    }
                }
            } catch (Exception ignored) {
            }
            if (!paintedPerMonitor) {
                paintPrivacyCardInRect(g2, 0, 0, w, h, peerLabel);
            }
        } finally {
            g2.dispose();
        }
    }

    private static void paintPrivacyCardInRect(Graphics2D g2, int rx, int ry, int rw, int rh, String peerLabel) {
        if (rw < 260 || rh < 200) {
            return;
        }
        int cardW = Math.min(560, rw - 48);
        int cardH = 176;
        int cx = rx + (rw - cardW) / 2;
        int cy = ry + (rh - cardH) / 2;

        g2.setColor(new Color(19, 24, 33, 254));
        g2.fillRoundRect(cx, cy, cardW, cardH, 16, 16);
        g2.setColor(new Color(45, 55, 72, 254));
        g2.setStroke(new BasicStroke(1.2f));
        g2.drawRoundRect(cx, cy, cardW, cardH, 16, 16);

        int pillW = Math.min(216, cardW - 24);
        int pillX = cx + (cardW - pillW) / 2;
        g2.setColor(new Color(36, 36, 41, 254));
        g2.fillRoundRect(pillX, cy + 24, pillW, 26, 8, 8);
        g2.setColor(new Color(63, 63, 70, 254));
        g2.drawRoundRect(pillX, cy + 24, pillW, 26, 8, 8);
        g2.setColor(ChuDeGiaoDien.ACCENT);
        g2.fillOval(pillX + 12, cy + 34, 6, 6);
        g2.setColor(new Color(241, 245, 249));
        g2.setFont(ChuDeGiaoDien.FONT_SMALL);
        drawCenteredString(g2, "   Chế độ màn hình riêng tư", cx, cardW, cy + 41);

        g2.setColor(new Color(241, 245, 249));
        g2.setFont(new Font(ChuDeGiaoDien.FONT_TITLE.getName(), Font.BOLD, 19));
        drawCenteredString(g2, "Máy tính đang được làm việc từ xa", cx, cardW, cy + 84);

        g2.setColor(new Color(148, 163, 184));
        g2.setFont(ChuDeGiaoDien.FONT_BODY);
        String sub1 = "Người điều khiển: " + (peerLabel == null ? "Đối tác từ xa" : peerLabel);
        drawCenteredString(g2, sub1, cx, cardW, cy + 114);

        g2.setColor(new Color(100, 116, 139));
        g2.setFont(ChuDeGiaoDien.FONT_SMALL);
        drawCenteredString(g2, "Màn hình vật lý đã được ẩn để bảo vệ quyền riêng tư dữ liệu", cx, cardW, cy + 144);
    }

    private static void drawCenteredString(Graphics2D g2, String text, int boxX, int boxW, int baselineY) {
        FontMetrics fm = g2.getFontMetrics();
        int tx = boxX + Math.max(12, (boxW - fm.stringWidth(text)) / 2);
        g2.drawString(text, tx, baselineY);
    }
}
