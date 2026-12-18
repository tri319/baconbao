package com.deskanywhere.ui;

import com.deskanywhere.client.ClientSession;
import com.deskanywhere.host.RobotController;
import com.deskanywhere.util.CoordinateMapper;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/**
 * High-performance interactive viewport rendering the live remote desktop BufferedImage
 * and translating local mouse, wheel, and keyboard events into normalized TCP control packets.
 */
public final class RemoteCanvasView extends JPanel {

    private static final Color CANVAS_BACKDROP = new Color(11, 12, 14);

    private final ClientSession session;
    private final Consumer<Boolean> onPauseToggled;
    private final Runnable onFullscreenToggleRequested;

    private volatile BufferedImage latestFrame;
    private volatile boolean fitToWindow = true;
    private volatile boolean inputPaused = false;
    private Rectangle activeViewport = new Rectangle(0, 0, 1, 1);

    public RemoteCanvasView(
            ClientSession session,
            Consumer<Boolean> onPauseToggled,
            Runnable onFullscreenToggleRequested) {
        this.session = session;
        this.onPauseToggled = onPauseToggled;
        this.onFullscreenToggleRequested = onFullscreenToggleRequested;

        setBackground(CANVAS_BACKDROP);
        setFocusable(true);
        setFocusTraversalKeysEnabled(false); // Capture Tab key directly for remote desktop

        installInputHandlers();
    }

    public void updateFrame(BufferedImage frame) {
        this.latestFrame = frame;
        repaint(6L);
    }

    public void setFitToWindow(boolean fit) {
        this.fitToWindow = fit;
        repaint();
    }

    public boolean isFitToWindow() {
        return fitToWindow;
    }

    public void setInputPaused(boolean paused) {
        this.inputPaused = paused;
        if (onPauseToggled != null) {
            onPauseToggled.accept(paused);
        }
        repaint();
    }

    public boolean isInputPaused() {
        return inputPaused;
    }

    private void installInputHandlers() {
        MouseAdapter mouseHandler = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                if (!hasFocus()) {
                    requestFocusInWindow();
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                forwardMouseMove(e.getX(), e.getY());
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                forwardMouseMove(e.getX(), e.getY());
            }

            @Override
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                forwardMouseButton(e, true);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                forwardMouseButton(e, false);
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (canForwardInput()) {
                    session.sendMouseWheel(e.getWheelRotation());
                }
            }
        };

        addMouseListener(mouseHandler);
        addMouseMotionListener(mouseHandler);
        addMouseWheelListener(mouseHandler);

        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_F9) {
                    setInputPaused(!inputPaused);
                    e.consume();
                    return;
                }
                if (e.getKeyCode() == KeyEvent.VK_F11 && onFullscreenToggleRequested != null) {
                    onFullscreenToggleRequested.run();
                    e.consume();
                    return;
                }
                if (canForwardInput()) {
                    session.sendKeyEvent(e.getKeyCode(), true);
                    e.consume();
                }
            }

            @Override
            public void keyReleased(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_F9 || e.getKeyCode() == KeyEvent.VK_F11) {
                    return;
                }
                if (canForwardInput()) {
                    session.sendKeyEvent(e.getKeyCode(), false);
                    e.consume();
                }
            }
        });
    }

    private boolean canForwardInput() {
        return !inputPaused
                && session != null
                && session.isConnected()
                && session.getPermissionMode().canControlInput()
                && latestFrame != null;
    }

    private void forwardMouseMove(int mx, int my) {
        if (!canForwardInput()) {
            return;
        }
        Rectangle r = this.activeViewport;
        if (r.width <= 1 || r.height <= 1) {
            return;
        }
        int relX = mx - r.x;
        int relY = my - r.y;
        if (relX < 0 || relY < 0 || relX >= r.width || relY >= r.height) {
            return;
        }
        int normX = CoordinateMapper.toNormalized(relX, r.width);
        int normY = CoordinateMapper.toNormalized(relY, r.height);
        session.sendMouseMove(normX, normY);
    }

    private void forwardMouseButton(MouseEvent e, boolean pressed) {
        if (!canForwardInput()) {
            return;
        }
        Rectangle r = this.activeViewport;
        if (r.width <= 1 || r.height <= 1) {
            return;
        }
        int relX = Math.max(0, Math.min(r.width - 1, e.getX() - r.x));
        int relY = Math.max(0, Math.min(r.height - 1, e.getY() - r.y));
        int normX = CoordinateMapper.toNormalized(relX, r.width);
        int normY = CoordinateMapper.toNormalized(relY, r.height);

        byte btn = switch (e.getButton()) {
            case MouseEvent.BUTTON1 -> RobotController.BUTTON_LEFT;
            case MouseEvent.BUTTON2 -> RobotController.BUTTON_MIDDLE;
            case MouseEvent.BUTTON3 -> RobotController.BUTTON_RIGHT;
            default -> (byte) 0;
        };
        if (btn != 0) {
            session.sendMouseButton(btn, pressed, normX, normY);
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            int panelW = getWidth();
            int panelH = getHeight();
            BufferedImage img = this.latestFrame;

            if (img == null) {
                UiTheme.enableAntialiasing(g2);
                g2.setFont(UiTheme.FONT_BODY);
                g2.setColor(new Color(203, 213, 225));
                String waiting = "Đang tải hình ảnh màn hình từ máy đối tác...";
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(waiting, (panelW - fm.stringWidth(waiting)) / 2, panelH / 2);
                return;
            }

            Rectangle drawRect;
            if (fitToWindow) {
                drawRect = CoordinateMapper.computeFitViewport(panelW, panelH, img.getWidth(), img.getHeight());
            } else {
                int dx = Math.max(0, (panelW - img.getWidth()) / 2);
                int dy = Math.max(0, (panelH - img.getHeight()) / 2);
                drawRect = new Rectangle(dx, dy, img.getWidth(), img.getHeight());
            }
            this.activeViewport = drawRect;

            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(img, drawRect.x, drawRect.y, drawRect.width, drawRect.height, null);

            g2.setColor(UiTheme.BORDER_HAIRLINE);
            g2.drawRect(drawRect.x - 1, drawRect.y - 1, drawRect.width + 1, drawRect.height + 1);

            if (inputPaused) {
                paintTopBanner(g2, panelW,
                        "Đã tạm dừng gửi chuột & phím — Nhấn F9 (hoặc bấm Tiếp tục điều khiển) để điều khiển",
                        new Color(251, 191, 36));
            } else if (session != null && !session.getPermissionMode().canControlInput()) {
                paintTopBanner(g2, panelW,
                        "Phiên đang ở chế độ Chỉ xem — Hãy chọn 'Toàn quyền điều khiển' trên máy chủ (hoặc bỏ tích Chỉ xem)",
                        new Color(59, 130, 246));
            }
        } finally {
            g2.dispose();
        }
    }

    private static void paintTopBanner(Graphics2D g2, int panelW, String msg, Color borderColor) {
        UiTheme.enableAntialiasing(g2);
        g2.setFont(UiTheme.FONT_BODY_MEDIUM);
        FontMetrics fm = g2.getFontMetrics();
        int bw = fm.stringWidth(msg) + 28;
        int bh = 32;
        int bx = Math.max(8, (panelW - bw) / 2);
        int by = 16;

        g2.setColor(new Color(15, 23, 42, 232));
        g2.fillRoundRect(bx, by, bw, bh, 9, 9);
        g2.setColor(borderColor);
        g2.drawRoundRect(bx, by, bw, bh, 9, 9);
        g2.setColor(Color.WHITE);
        g2.drawString(msg, bx + 14, by + 21);
    }
}
