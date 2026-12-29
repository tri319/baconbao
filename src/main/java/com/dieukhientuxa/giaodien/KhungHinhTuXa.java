package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.maykhach.PhienMayKhach;
import com.dieukhientuxa.maychu.BoDieuKhienChuotPhim;
import com.dieukhientuxa.giaodien.LopVeButLaser.StrokeSegment;
import com.dieukhientuxa.tienich.AnhXaToaDo;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.dnd.DropTargetEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * High-performance interactive viewport rendering the live remote desktop BufferedImage,
 * translating local mouse/wheel/keyboard events into encrypted TCP control packets,
 * supporting direct Drag & Drop file transfer, and Live Laser Screen Annotation drawing.
 */
public final class KhungHinhTuXa extends JPanel {

    private static final Color CANVAS_BACKDROP = new Color(236, 240, 246);

    private final PhienMayKhach session;
    private final Consumer<Boolean> onPauseToggled;
    private final Runnable onFullscreenToggleRequested;

    private volatile BufferedImage latestFrame;
    private volatile boolean inputPaused = false;
    private volatile boolean annotationMode = false;
    private volatile byte annotationColorId = LopVeButLaser.COLOR_RED;
    private volatile boolean dragFileHovering = false;
    private Rectangle activeViewport = new Rectangle(0, 0, 1, 1);

    private final List<StrokeSegment> localAnnotationPreview = new CopyOnWriteArrayList<>();
    private final Set<Integer> pressedRemoteKeys = new HashSet<>();
    private final Set<Byte> pressedRemoteButtons = new HashSet<>();
    private boolean lastKeyPressedUndefined = false;
    private int lastAnnotNormX = -1;
    private int lastAnnotNormY = -1;
    private final Timer previewFadeTimer;

    public KhungHinhTuXa(
            PhienMayKhach session,
            Consumer<Boolean> onPauseToggled,
            Runnable onFullscreenToggleRequested) {
        this.session = session;
        this.onPauseToggled = onPauseToggled;
        this.onFullscreenToggleRequested = onFullscreenToggleRequested;

        setBackground(CANVAS_BACKDROP);
        setFocusable(true);
        setFocusTraversalKeysEnabled(false);

        this.previewFadeTimer = new Timer(60, e -> pruneLocalAnnotationPreview());
        installInputHandlers();
        installFileDropTarget();
    }

    public void updateFrame(BufferedImage frame) {
        this.latestFrame = frame;
        repaint(12L);
    }

    public void setInputPaused(boolean paused) {
        if (paused) {
            releaseAllLocalHeldInputs();
        }
        this.inputPaused = paused;
        if (onPauseToggled != null) {
            onPauseToggled.accept(paused);
        }
        repaint();
    }

    public boolean isInputPaused() {
        return inputPaused;
    }

    public void setAnnotationMode(boolean enabled, byte colorId) {
        if (enabled) {
            releaseAllLocalHeldInputs();
        }
        this.annotationMode = enabled;
        this.annotationColorId = colorId;
        this.lastAnnotNormX = -1;
        this.lastAnnotNormY = -1;
        setCursor(Cursor.getPredefinedCursor(enabled ? Cursor.CROSSHAIR_CURSOR : Cursor.DEFAULT_CURSOR));
        repaint();
    }

    public boolean isAnnotationMode() {
        return annotationMode;
    }

    public void releaseAllLocalHeldInputs() {
        if (session != null && session.isConnected() && session.getPermissionMode().canControlInput()) {
            for (int keyCode : new ArrayList<>(pressedRemoteKeys)) {
                session.sendKeyEvent(keyCode, false);
            }
            for (byte btn : new ArrayList<>(pressedRemoteButtons)) {
                session.sendMouseButton(btn, false, -1, -1);
            }
        }
        pressedRemoteKeys.clear();
        pressedRemoteButtons.clear();
    }

    public void cleanup() {
        releaseAllLocalHeldInputs();
        previewFadeTimer.stop();
        localAnnotationPreview.clear();
    }

    public void clearAnnotations() {
        localAnnotationPreview.clear();
        if (session != null && session.isConnected()) {
            session.sendAnnotationClear();
        }
        repaint();
    }

    private void pruneLocalAnnotationPreview() {
        long now = System.currentTimeMillis();
        localAnnotationPreview.removeIf(s -> now - s.createdAtMs() >= 4500L);
        if (localAnnotationPreview.isEmpty()) {
            previewFadeTimer.stop();
        }
        repaint();
    }

    private void installFileDropTarget() {
        new DropTarget(this, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
            @Override
            public void dragEnter(DropTargetDragEvent dtde) {
                if (dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dragFileHovering = true;
                    dtde.acceptDrag(DnDConstants.ACTION_COPY);
                    repaint();
                } else {
                    dtde.rejectDrag();
                }
            }

            @Override
            public void dragExit(DropTargetEvent dte) {
                dragFileHovering = false;
                repaint();
            }

            @Override
            @SuppressWarnings("unchecked")
            public void drop(DropTargetDropEvent dtde) {
                dragFileHovering = false;
                repaint();
                try {
                    if (!dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        dtde.rejectDrop();
                        return;
                    }
                    dtde.acceptDrop(DnDConstants.ACTION_COPY);
                    Object data = dtde.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (data instanceof List<?> rawList && session != null && session.isConnected()) {
                        for (Object item : rawList) {
                            if (item instanceof File f) {
                                Path p = f.toPath();
                                if (Files.isRegularFile(p)) {
                                    session.sendFile(p);
                                }
                            }
                        }
                    }
                    dtde.dropComplete(true);
                } catch (Exception ex) {
                    dtde.dropComplete(false);
                }
            }
        }, true);
    }

    private void installInputHandlers() {
        MouseAdapter mouseHandler = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                if (!annotationMode) {
                    forwardMouseMove(e.getX(), e.getY());
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (annotationMode) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        handleAnnotationDrag(e.getX(), e.getY());
                    }
                } else {
                    forwardMouseMove(e.getX(), e.getY());
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                if (annotationMode) {
                    if (SwingUtilities.isLeftMouseButton(e) && isInsideViewport(e.getX(), e.getY())) {
                        int[] norm = toViewportNorm(e.getX(), e.getY());
                        if (norm != null) {
                            lastAnnotNormX = norm[0];
                            lastAnnotNormY = norm[1];
                        }
                    } else {
                        lastAnnotNormX = -1;
                        lastAnnotNormY = -1;
                    }
                } else {
                    forwardMouseButton(e, true);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (annotationMode) {
                    if (e.getButton() == MouseEvent.BUTTON1) {
                        lastAnnotNormX = -1;
                        lastAnnotNormY = -1;
                    }
                } else {
                    forwardMouseButton(e, false);
                }
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (!annotationMode && canForwardInput()) {
                    session.sendMouseWheel(e.getWheelRotation());
                }
            }
        };

        addMouseListener(mouseHandler);
        addMouseMotionListener(mouseHandler);
        addMouseWheelListener(mouseHandler);

        addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                releaseAllLocalHeldInputs();
            }
        });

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
                int code = e.getKeyCode();
                lastKeyPressedUndefined = (code == KeyEvent.VK_UNDEFINED);
                if (code != KeyEvent.VK_UNDEFINED && canForwardInput()) {
                    pressedRemoteKeys.add(code);
                    session.sendKeyEvent(code, true);
                    e.consume();
                }
            }

            @Override
            public void keyTyped(KeyEvent e) {
                if (!canForwardInput() || e.isControlDown() || e.isAltDown() || e.isMetaDown()) {
                    return;
                }
                char ch = e.getKeyChar();
                // Gửi ký tự tiếng Việt / Unicode (từ UniKey, EVKey, bộ gõ Windows) trực tiếp bằng SendInput
                boolean isUnicodeOrUndefined = (ch >= 128 && ch != KeyEvent.CHAR_UNDEFINED)
                        || (lastKeyPressedUndefined && ch >= 32 && ch != KeyEvent.CHAR_UNDEFINED);
                if (isUnicodeOrUndefined) {
                    session.sendUnicodeText(String.valueOf(ch));
                    e.consume();
                }
            }

            @Override
            public void keyReleased(KeyEvent e) {
                int code = e.getKeyCode();
                if (code == KeyEvent.VK_F9 || code == KeyEvent.VK_F11 || code == KeyEvent.VK_UNDEFINED) {
                    return;
                }
                boolean wasHeld = pressedRemoteKeys.remove(code);
                if (canForwardInput() || (wasHeld && session != null && session.isConnected()
                        && session.getPermissionMode().canControlInput())) {
                    session.sendKeyEvent(code, false);
                    e.consume();
                }
            }
        });
    }

    private void handleAnnotationDrag(int mx, int my) {
        if (session == null || !session.isConnected()) {
            return;
        }
        int[] cur = toViewportNorm(mx, my);
        if (cur == null) {
            return;
        }
        if (lastAnnotNormX >= 0 && lastAnnotNormY >= 0) {
            session.sendAnnotationStroke(lastAnnotNormX, lastAnnotNormY, cur[0], cur[1], annotationColorId);
            localAnnotationPreview.add(new StrokeSegment(
                    lastAnnotNormX, lastAnnotNormY, cur[0], cur[1], annotationColorId, System.currentTimeMillis()));
            if (!previewFadeTimer.isRunning()) {
                previewFadeTimer.start();
            }
            repaint();
        }
        lastAnnotNormX = cur[0];
        lastAnnotNormY = cur[1];
    }

    private int[] toViewportNorm(int mx, int my) {
        Rectangle r = this.activeViewport;
        if (r.width <= 1 || r.height <= 1) {
            return null;
        }
        int relX = Math.max(0, Math.min(r.width - 1, mx - r.x));
        int relY = Math.max(0, Math.min(r.height - 1, my - r.y));
        return new int[]{
                AnhXaToaDo.toNormalized(relX, r.width),
                AnhXaToaDo.toNormalized(relY, r.height)
        };
    }

    private boolean isInsideViewport(int mx, int my) {
        Rectangle r = this.activeViewport;
        return r.width > 1 && r.height > 1
                && mx >= r.x && my >= r.y
                && mx < r.x + r.width && my < r.y + r.height;
    }

    private boolean canForwardInput() {
        return !inputPaused
                && !annotationMode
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
        int normX = AnhXaToaDo.toNormalized(relX, r.width);
        int normY = AnhXaToaDo.toNormalized(relY, r.height);
        session.sendMouseMove(normX, normY);
    }

    private void forwardMouseButton(MouseEvent e, boolean pressed) {
        byte btn = switch (e.getButton()) {
            case MouseEvent.BUTTON1 -> BoDieuKhienChuotPhim.BUTTON_LEFT;
            case MouseEvent.BUTTON2 -> BoDieuKhienChuotPhim.BUTTON_MIDDLE;
            case MouseEvent.BUTTON3 -> BoDieuKhienChuotPhim.BUTTON_RIGHT;
            default -> (byte) 0;
        };
        if (btn == 0) {
            return;
        }
        int[] norm = toViewportNorm(e.getX(), e.getY());
        if (pressed) {
            if (!canForwardInput() || norm == null || !isInsideViewport(e.getX(), e.getY())) {
                return;
            }
            pressedRemoteButtons.add(btn);
            session.sendMouseButton(btn, true, norm[0], norm[1]);
        } else {
            boolean wasHeld = pressedRemoteButtons.remove(btn);
            if ((canForwardInput() || (wasHeld && session != null && session.isConnected()
                    && session.getPermissionMode().canControlInput())) && norm != null) {
                session.sendMouseButton(btn, false, norm[0], norm[1]);
            }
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
                ChuDeGiaoDien.enableAntialiasing(g2);
                int cardW = Math.max(220, Math.min(512, panelW - 40));
                int cardH = 98;
                int cx = Math.max(12, (panelW - cardW) / 2);
                int cy = Math.max(12, (panelH - cardH) / 2);

                g2.setColor(new Color(15, 23, 42, 12));
                g2.fillRoundRect(cx + 1, cy + 3, cardW - 2, cardH - 1, 15, 15);
                g2.setColor(Color.WHITE);
                g2.fillRoundRect(cx, cy, cardW, cardH, 14, 14);
                g2.setColor(ChuDeGiaoDien.BORDER_SUBTLE);
                g2.drawRoundRect(cx, cy, cardW, cardH, 14, 14);

                g2.setColor(ChuDeGiaoDien.ACCENT);
                g2.fillOval(cx + 22, cy + 29, 8, 8);

                int textMaxW = Math.max(120, cardW - 56);
                g2.setFont(ChuDeGiaoDien.FONT_SECTION);
                g2.setColor(ChuDeGiaoDien.TEXT_PRIMARY);
                g2.drawString(clipText(g2.getFontMetrics(), "Đang đồng bộ khung hình từ máy đối tác", textMaxW), cx + 40, cy + 38);

                g2.setFont(ChuDeGiaoDien.FONT_SMALL);
                g2.setColor(ChuDeGiaoDien.TEXT_SECONDARY);
                g2.drawString(clipText(g2.getFontMetrics(), "Luồng hình ảnh mã hóa AES-256-GCM  •  F9 tạm dừng chuột  •  F11 toàn màn hình", textMaxW), cx + 40, cy + 64);
                return;
            }

            Rectangle drawRect = AnhXaToaDo.computeFitViewport(panelW, panelH, img.getWidth(), img.getHeight());
            this.activeViewport = drawRect;

            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            if (drawRect.width == img.getWidth() && drawRect.height == img.getHeight()) {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            } else {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            }
            Object canvasLock = (session != null) ? session.getCanvasLock() : null;
            if (canvasLock != null) {
                synchronized (canvasLock) {
                    g2.drawImage(img, drawRect.x, drawRect.y, drawRect.width, drawRect.height, null);
                }
            } else {
                g2.drawImage(img, drawRect.x, drawRect.y, drawRect.width, drawRect.height, null);
            }

            if (!localAnnotationPreview.isEmpty()) {
                Graphics2D sub = (Graphics2D) g2.create(drawRect.x, drawRect.y, drawRect.width, drawRect.height);
                try {
                    LopVeButLaser.paintStrokes(sub, drawRect.width, drawRect.height, localAnnotationPreview);
                } finally {
                    sub.dispose();
                }
            }

            g2.setColor(ChuDeGiaoDien.BORDER_HAIRLINE);
            g2.drawRect(drawRect.x - 1, drawRect.y - 1, drawRect.width + 1, drawRect.height + 1);

            if (dragFileHovering) {
                ChuDeGiaoDien.enableAntialiasing(g2);
                g2.setColor(new Color(37, 99, 235, 42));
                g2.fillRect(drawRect.x, drawRect.y, drawRect.width, drawRect.height);
                g2.setColor(ChuDeGiaoDien.ACCENT);
                g2.setStroke(new BasicStroke(2.5f));
                g2.drawRoundRect(drawRect.x + 8, drawRect.y + 8, drawRect.width - 16, drawRect.height - 16, 14, 14);
                paintTopBanner(g2, panelW,
                        "Thả tệp vào đây để gửi thẳng sang máy đối tác (Kiểm tra toàn vẹn SHA-256)",
                        ChuDeGiaoDien.ACCENT);
            } else if (annotationMode) {
                paintTopBanner(g2, panelW,
                        "Đang bật Bút vẽ Laser hướng dẫn — Giữ chuột trái kéo trên màn hình để khoanh vùng cho đối tác xem",
                        new Color(239, 68, 68));
            } else if (inputPaused) {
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

    private static void paintTopBanner(Graphics2D g2, int panelW, String msg, Color dotColor) {
        ChuDeGiaoDien.enableAntialiasing(g2);
        g2.setFont(ChuDeGiaoDien.FONT_SMALL);
        FontMetrics fm = g2.getFontMetrics();
        int maxBannerW = Math.max(140, panelW - 24);
        String shown = clipText(fm, msg, maxBannerW - 38);
        int bw = Math.min(maxBannerW, fm.stringWidth(shown) + 38);
        int bh = 32;
        int bx = Math.max(8, (panelW - bw) / 2);
        int by = 14;

        g2.setColor(new Color(255, 255, 255, 244));
        g2.fillRoundRect(bx, by, bw, bh, 9, 9);
        g2.setColor(ChuDeGiaoDien.BORDER_HAIRLINE);
        g2.drawRoundRect(bx, by, bw, bh, 9, 9);
        g2.setColor(dotColor);
        g2.fillOval(bx + 12, by + 13, 6, 6);
        g2.setColor(ChuDeGiaoDien.TEXT_PRIMARY);
        g2.drawString(shown, bx + 25, by + 20);
    }

    private static String clipText(FontMetrics fm, String text, int maxWidth) {
        if (text == null || maxWidth <= 20 || fm.stringWidth(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "...";
        int ellW = fm.stringWidth(ellipsis);
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (fm.stringWidth(text.substring(0, mid)) + ellW <= maxWidth) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return text.substring(0, lo) + ellipsis;
    }
}
