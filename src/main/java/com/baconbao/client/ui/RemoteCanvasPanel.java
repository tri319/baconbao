package com.baconbao.client.ui;

import com.baconbao.client.network.TcpControlClient;
import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.util.CoordinateMapper;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * Interactive remote display & control canvas.
 * Renders the Host's {@link BufferedImage} preserving aspect ratio (letterboxed),
 * maps pointer coordinates accurately relative to the drawn image bounds,
 * disables focus traversal so {@code Tab} passes to Host, and renders {@link StatsHudOverlay}.
 */
public class RemoteCanvasPanel extends JPanel {

    private static final Color BG_COLOR = new Color(20, 22, 27);
    private static final Color GRID_COLOR = new Color(34, 38, 46);
    private static final Color TEXT_PRIMARY = new Color(216, 222, 233);
    private static final Color TEXT_MUTED = new Color(136, 146, 164);
    private static final Color ACCENT_ACTIVE = new Color(76, 175, 80);
    private static final Color ACCENT_PAUSED = new Color(255, 167, 38);
    private static final int GRID_SPACING = 40;

    private final Set<Integer> pressedKeys = new HashSet<>();
    private final Set<Integer> pressedButtons = new HashSet<>();
    private final Object screenLock = new Object();

    private TcpControlClient controlClient;
    private Consumer<Boolean> pauseStateListener;
    private boolean connected;
    private boolean inputPaused;
    private PermissionLevel permissionLevel = PermissionLevel.FULL_CONTROL;

    private BufferedImage remoteScreen;
    private NetworkStats networkStats = new NetworkStats(0.0, 0L, 0.0, 0.0, NetworkStats.MODE_LAN);

    private int cursorX = -1;
    private int cursorY = -1;
    private int lastNormX = -1;
    private int lastNormY = -1;

    public RemoteCanvasPanel() {
        setBackground(BG_COLOR);
        setFocusable(true);
        setFocusTraversalKeysEnabled(false);

        installInputListeners();
        installGlobalPauseShortcut();
    }

    public void setControlClient(TcpControlClient controlClient) {
        this.controlClient = controlClient;
    }

    public void setPauseStateListener(Consumer<Boolean> pauseStateListener) {
        this.pauseStateListener = pauseStateListener;
    }

    public boolean isInputPaused() {
        return inputPaused;
    }

    public void setConnected(boolean connected) {
        if (!connected) {
            releaseLocalTrackedInputs();
            clearScreen();
            this.permissionLevel = PermissionLevel.FULL_CONTROL;
        }
        this.connected = connected;
        repaint();
    }

    public void setPermissionLevel(PermissionLevel permissionLevel) {
        PermissionLevel resolved = (permissionLevel == null) ? PermissionLevel.FULL_CONTROL : permissionLevel;
        if (resolved == PermissionLevel.VIEW_ONLY) {
            releaseLocalTrackedInputs();
        }
        this.permissionLevel = resolved;
        repaint();
    }

    public void setInputPaused(boolean paused) {
        if (this.inputPaused == paused) {
            return;
        }
        if (paused) {
            releaseLocalTrackedInputs();
        }
        this.inputPaused = paused;
        if (pauseStateListener != null) {
            pauseStateListener.accept(paused);
        }
        repaint();
    }

    public void toggleInputPaused() {
        setInputPaused(!inputPaused);
    }

    /**
     * Allocates or resizes the backing remote frame buffer upon receiving {@code SCREEN_INFO}.
     */
    public void initScreen(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        synchronized (screenLock) {
            if (remoteScreen == null
                    || remoteScreen.getWidth() != width
                    || remoteScreen.getHeight() != height) {
                remoteScreen = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            }
        }
        SwingUtilities.invokeLater(this::repaint);
    }

    /**
     * Paints a decoded tile onto the backing remote frame buffer at {@code (tileX, tileY)}.
     */
    public void updateTile(int tileX, int tileY, BufferedImage tileImage, boolean isKeyframe) {
        if (tileImage == null) {
            return;
        }
        synchronized (screenLock) {
            if (remoteScreen == null) {
                return;
            }
            if (tileX < 0 || tileY < 0
                    || tileX >= remoteScreen.getWidth()
                    || tileY >= remoteScreen.getHeight()) {
                return;
            }
            Graphics2D g2 = remoteScreen.createGraphics();
            try {
                g2.drawImage(tileImage, tileX, tileY, null);
            } finally {
                g2.dispose();
            }
        }
        SwingUtilities.invokeLater(this::repaint);
    }

    public void clearScreen() {
        synchronized (screenLock) {
            remoteScreen = null;
        }
        SwingUtilities.invokeLater(this::repaint);
    }

    public void setNetworkStats(NetworkStats stats) {
        if (stats != null) {
            this.networkStats = stats;
            repaint();
        }
    }

    /**
     * Computes the actual centered, aspect-ratio-preserved drawing bounds {@code (drawX, drawY, drawW, drawH)}
     * used both to paint {@code remoteScreen} and to map mouse coordinates accurately.
     */
    public Rectangle computeImageViewport() {
        int panelW = Math.max(1, getWidth());
        int panelH = Math.max(1, getHeight());

        synchronized (screenLock) {
            if (remoteScreen == null) {
                return new Rectangle(0, 0, panelW, panelH);
            }
            int imgW = remoteScreen.getWidth();
            int imgH = remoteScreen.getHeight();
            double scale = Math.min((double) panelW / imgW, (double) panelH / imgH);
            int drawW = Math.max(1, (int) Math.round(imgW * scale));
            int drawH = Math.max(1, (int) Math.round(imgH * scale));
            int drawX = (panelW - drawW) / 2;
            int drawY = (panelH - drawH) / 2;
            return new Rectangle(drawX, drawY, drawW, drawH);
        }
    }

    private void installGlobalPauseShortcut() {
        getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_F12, 0), "toggleInputPause");
        getActionMap().put("toggleInputPause", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (isShowing()) {
                    toggleInputPaused();
                }
            }
        });
    }

    private boolean isSendingEnabled() {
        return connected
                && !inputPaused
                && permissionLevel == PermissionLevel.FULL_CONTROL
                && controlClient != null
                && controlClient.isConnected();
    }

    private void installInputListeners() {
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                handlePointerMove(e);
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                handlePointerMove(e);
            }
        });

        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                handlePointerMove(e);
                int button = mapSwingButton(e.getButton());
                if (button != 0 && isSendingEnabled()) {
                    pressedButtons.add(button);
                    controlClient.sendMouseButton(button, true);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                int button = mapSwingButton(e.getButton());
                if (button != 0 && isSendingEnabled()) {
                    pressedButtons.remove(button);
                    controlClient.sendMouseButton(button, false);
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                cursorX = -1;
                cursorY = -1;
                repaint();
            }
        });

        addMouseWheelListener((MouseWheelEvent e) -> {
            if (isSendingEnabled() && e.getWheelRotation() != 0) {
                controlClient.sendMouseWheel(e.getWheelRotation());
            }
        });

        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_F12) {
                    return;
                }
                if (isSendingEnabled()) {
                    pressedKeys.add(e.getKeyCode());
                    controlClient.sendKeyEvent(e.getKeyCode(), true);
                    e.consume();
                }
            }

            @Override
            public void keyReleased(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_F12) {
                    return;
                }
                if (isSendingEnabled()) {
                    pressedKeys.remove(e.getKeyCode());
                    controlClient.sendKeyEvent(e.getKeyCode(), false);
                    e.consume();
                }
            }
        });

        addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                releaseLocalTrackedInputs();
            }
        });
    }

    private void handlePointerMove(MouseEvent e) {
        cursorX = e.getX();
        cursorY = e.getY();
        Rectangle viewport = computeImageViewport();
        int relX = cursorX - viewport.x;
        int relY = cursorY - viewport.y;
        lastNormX = CoordinateMapper.toNormalized(relX, viewport.width);
        lastNormY = CoordinateMapper.toNormalized(relY, viewport.height);

        if (isSendingEnabled()) {
            controlClient.sendMouseMove(lastNormX, lastNormY);
        }
        if (remoteScreen == null) {
            repaint();
        }
    }

    private void releaseLocalTrackedInputs() {
        if (controlClient != null && controlClient.isConnected()) {
            for (int vkCode : new ArrayList<>(pressedKeys)) {
                controlClient.sendKeyEvent(vkCode, false);
            }
            for (int button : new ArrayList<>(pressedButtons)) {
                controlClient.sendMouseButton(button, false);
            }
        }
        pressedKeys.clear();
        pressedButtons.clear();
    }

    private static int mapSwingButton(int swingButton) {
        return switch (swingButton) {
            case MouseEvent.BUTTON1 -> ControlPayloadCodec.BUTTON_LEFT;
            case MouseEvent.BUTTON2 -> ControlPayloadCodec.BUTTON_MIDDLE;
            case MouseEvent.BUTTON3 -> ControlPayloadCodec.BUTTON_RIGHT;
            default -> 0;
        };
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            boolean hasVideo;
            synchronized (screenLock) {
                hasVideo = (remoteScreen != null);
                if (hasVideo) {
                    Rectangle vp = computeImageViewport();
                    g2.setRenderingHint(
                            RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g2.drawImage(remoteScreen, vp.x, vp.y, vp.width, vp.height, null);
                }
            }

            if (!hasVideo) {
                drawGrid(g2);
                drawCenterStatus(g2);
                drawCursorOverlay(g2);
            } else if (permissionLevel == PermissionLevel.VIEW_ONLY) {
                drawTopLeftBadge(g2, "VIEW-ONLY MODE (Control Disabled)");
            } else if (inputPaused) {
                drawTopLeftBadge(g2, "INPUT PAUSED (Press F12 to Resume)");
            }

            if (connected) {
                StatsHudOverlay.draw(g2, getWidth(), networkStats);
            }
        } finally {
            g2.dispose();
        }
    }

    private void drawGrid(Graphics2D g2) {
        g2.setColor(GRID_COLOR);
        int width = getWidth();
        int height = getHeight();
        for (int x = 0; x < width; x += GRID_SPACING) {
            g2.drawLine(x, 0, x, height);
        }
        for (int y = 0; y < height; y += GRID_SPACING) {
            g2.drawLine(0, y, width, y);
        }
    }

    private void drawCenterStatus(Graphics2D g2) {
        String title;
        String subtitle;
        Color titleColor;

        if (!connected) {
            title = "BaconBao Remote Canvas";
            subtitle = "Enter Host IP & Port above and click Connect to start control & UDP screen stream";
            titleColor = TEXT_PRIMARY;
        } else if (inputPaused) {
            title = "INPUT PAUSED";
            subtitle = "Waiting for remote video frames — Press F12 to Resume control";
            titleColor = ACCENT_PAUSED;
        } else {
            title = "CONNECTED — WAITING FOR VIDEO STREAM";
            subtitle = "Requesting Host screen frames over UDP (Press F12 to Pause input)";
            titleColor = ACCENT_ACTIVE;
        }

        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
        FontMetrics titleFm = g2.getFontMetrics();
        int titleX = (getWidth() - titleFm.stringWidth(title)) / 2;
        int titleY = getHeight() / 2 - 10;
        g2.setColor(titleColor);
        g2.drawString(title, titleX, titleY);

        g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        FontMetrics subFm = g2.getFontMetrics();
        int subX = (getWidth() - subFm.stringWidth(subtitle)) / 2;
        g2.setColor(TEXT_MUTED);
        g2.drawString(subtitle, subX, titleY + 26);
    }

    private void drawTopLeftBadge(Graphics2D g2, String text) {
        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        FontMetrics fm = g2.getFontMetrics();
        int boxW = fm.stringWidth(text) + 20;
        int boxH = fm.getHeight() + 10;
        g2.setColor(new Color(45, 32, 12, 210));
        g2.fillRoundRect(12, 12, boxW, boxH, 8, 8);
        g2.setColor(ACCENT_PAUSED);
        g2.drawRoundRect(12, 12, boxW, boxH, 8, 8);
        g2.drawString(text, 22, 12 + 5 + fm.getAscent());
    }

    private void drawCursorOverlay(Graphics2D g2) {
        if (cursorX < 0 || cursorY < 0) {
            return;
        }

        Color pointerColor = (!connected || inputPaused) ? ACCENT_PAUSED : ACCENT_ACTIVE;
        g2.setColor(pointerColor);
        g2.setStroke(new BasicStroke(1.8f));
        g2.drawOval(cursorX - 8, cursorY - 8, 16, 16);
        g2.fillOval(cursorX - 3, cursorY - 3, 6, 6);

        if (lastNormX >= 0 && lastNormY >= 0) {
            String coords = "(" + lastNormX + ", " + lastNormY + ")";
            g2.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            int labelX = Math.min(cursorX + 14, Math.max(8, getWidth() - 120));
            int labelY = Math.max(18, cursorY - 10);
            g2.setColor(TEXT_PRIMARY);
            g2.drawString(coords, labelX, labelY);
        }
    }
}
