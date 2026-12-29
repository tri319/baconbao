package com.dieukhientuxa.maychu;

import com.dieukhientuxa.mohinh.CheDoQuyen;
import com.dieukhientuxa.giaothuc.KhungGoiTcp;
import com.dieukhientuxa.tienich.AnhXaToaDo;
import java.awt.AWTException;
import java.awt.Dimension;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe wrapper around {@link Robot} on the Host machine.
 * Supports Multi-Monitor virtual desktop targeting (individual monitors 0..N-1 or combined all-monitors -1)
 * and guarantees all held keys and mouse buttons are released immediately on VIEW_ONLY, EXIT, or disconnect.
 */
public final class BoDieuKhienChuotPhim {

    public static final byte BUTTON_LEFT = 1;
    public static final byte BUTTON_MIDDLE = 2;
    public static final byte BUTTON_RIGHT = 3;
    public static final int ALL_MONITORS_INDEX = -1;

    public record MonitorDescriptor(int index, String label, Rectangle bounds) {
    }

    private final Robot robot;
    private final ExecutorService worker;
    private final Set<Integer> heldKeys = new HashSet<>();
    private final Set<Integer> heldMouseMasks = new HashSet<>();
    private final AtomicReference<int[]> pendingMouseMove = new AtomicReference<>();
    private final AtomicBoolean mouseMoveScheduled = new AtomicBoolean(false);

    private volatile CheDoQuyen permissionMode = CheDoQuyen.FULL_CONTROL;
    private volatile int selectedMonitorIndex = 0;
    private volatile List<MonitorDescriptor> cachedMonitors = List.of();
    private volatile long cachedMonitorsAtMs = 0L;

    public BoDieuKhienChuotPhim() throws AWTException {
        this.robot = new Robot();
        this.robot.setAutoDelay(0);
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "DieuKhienTuXa-Robot-Worker");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY + 1);
            return t;
        });
    }

    public Robot getRobot() {
        return robot;
    }

    public CheDoQuyen getPermissionMode() {
        return permissionMode;
    }

    public void setPermissionMode(CheDoQuyen mode) {
        if (mode == null) {
            return;
        }
        this.permissionMode = mode;
        if (!mode.canControlInput()) {
            releaseAllInputs();
        }
    }

    public List<MonitorDescriptor> listMonitors() {
        long now = System.currentTimeMillis();
        List<MonitorDescriptor> cached = this.cachedMonitors;
        if (!cached.isEmpty() && (now - cachedMonitorsAtMs) < 1200L) {
            return cached;
        }
        List<MonitorDescriptor> result = new ArrayList<>();
        try {
            GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            Rectangle union = null;
            for (int i = 0; i < devices.length; i++) {
                Rectangle b = devices[i].getDefaultConfiguration().getBounds();
                result.add(new MonitorDescriptor(i, "Màn hình " + (i + 1) + " (" + b.width + "x" + b.height + ")", b));
                union = (union == null) ? new Rectangle(b) : union.union(b);
            }
            if (devices.length > 1 && union != null) {
                result.add(new MonitorDescriptor(
                        ALL_MONITORS_INDEX,
                        "Tất cả màn hình (" + union.width + "x" + union.height + ")",
                        union
                ));
            }
        } catch (Exception ignored) {
        }
        if (result.isEmpty()) {
            Dimension d = Toolkit.getDefaultToolkit().getScreenSize();
            result.add(new MonitorDescriptor(0, "Màn hình 1 (" + d.width + "x" + d.height + ")",
                    new Rectangle(0, 0, Math.max(64, d.width), Math.max(64, d.height))));
        }
        List<MonitorDescriptor> snapshot = List.copyOf(result);
        this.cachedMonitors = snapshot;
        this.cachedMonitorsAtMs = now;
        return snapshot;
    }

    public int getPhysicalMonitorCount() {
        try {
            GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            return Math.max(1, devices.length);
        } catch (Exception ex) {
            return 1;
        }
    }

    public int getSelectedMonitorIndex() {
        return selectedMonitorIndex;
    }

    public MonitorDescriptor selectMonitor(int requestedIndex) {
        this.cachedMonitorsAtMs = 0L;
        List<MonitorDescriptor> monitors = listMonitors();
        for (MonitorDescriptor m : monitors) {
            if (m.index() == requestedIndex) {
                this.selectedMonitorIndex = requestedIndex;
                return m;
            }
        }
        MonitorDescriptor first = monitors.get(0);
        this.selectedMonitorIndex = first.index();
        return first;
    }

    public MonitorDescriptor cycleNextMonitor() {
        this.cachedMonitorsAtMs = 0L;
        List<MonitorDescriptor> monitors = listMonitors();
        int curPos = 0;
        for (int i = 0; i < monitors.size(); i++) {
            if (monitors.get(i).index() == this.selectedMonitorIndex) {
                curPos = i;
                break;
            }
        }
        MonitorDescriptor next = monitors.get((curPos + 1) % monitors.size());
        this.selectedMonitorIndex = next.index();
        return next;
    }

    public Rectangle getCaptureBounds() {
        int target = this.selectedMonitorIndex;
        List<MonitorDescriptor> monitors = listMonitors();
        for (MonitorDescriptor m : monitors) {
            if (m.index() == target) {
                return m.bounds();
            }
        }
        return monitors.get(0).bounds();
    }

    public Dimension getScreenSize() {
        Rectangle b = getCaptureBounds();
        return new Dimension(Math.max(64, b.width), Math.max(64, b.height));
    }

    public void moveMouse(int normX, int normY) {
        if (!permissionMode.canControlInput()) {
            return;
        }
        pendingMouseMove.set(new int[]{normX, normY});
        if (mouseMoveScheduled.compareAndSet(false, true)) {
            enqueue(() -> {
                mouseMoveScheduled.set(false);
                int[] coords = pendingMouseMove.getAndSet(null);
                if (coords != null && permissionMode.canControlInput()) {
                    Point p = mapNormalizedToLogicalPoint(coords[0], coords[1]);
                    robot.mouseMove(p.x, p.y);
                }
            });
        }
    }

    public void mouseButton(byte button, boolean pressed, int normX, int normY) {
        if (!permissionMode.canControlInput()) {
            return;
        }
        int mask = toMouseMask(button);
        if (mask == 0) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            try {
                // Hủy tọa độ rê chuột cũ trước khi bấm tại đúng vị trí normX/normY mới nhất
                pendingMouseMove.set(null);
                if (normX >= 0 && normY >= 0) {
                    Point p = mapNormalizedToLogicalPoint(normX, normY);
                    robot.mouseMove(p.x, p.y);
                }
                if (pressed) {
                    robot.mousePress(mask);
                    heldMouseMasks.add(mask);
                } else {
                    heldMouseMasks.remove(mask);
                    robot.mouseRelease(mask);
                }
            } catch (IllegalArgumentException ignored) {
                heldMouseMasks.remove(mask);
            }
        });
    }

    public void mouseWheel(int wheelRotation) {
        if (!permissionMode.canControlInput() || wheelRotation == 0) {
            return;
        }
        enqueue(() -> {
            if (permissionMode.canControlInput()) {
                robot.mouseWheel(wheelRotation);
            }
        });
    }

    public void keyEvent(int keyCode, boolean pressed) {
        if (!permissionMode.canControlInput() || keyCode == KeyEvent.VK_UNDEFINED) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            try {
                if (pressed) {
                    robot.keyPress(keyCode);
                    heldKeys.add(keyCode);
                } else {
                    heldKeys.remove(keyCode);
                    robot.keyRelease(keyCode);
                }
            } catch (IllegalArgumentException ignored) {
                heldKeys.remove(keyCode);
            }
        });
    }

    public void executeSystemShortcut(byte shortcutId) {
        if (!permissionMode.canControlInput()) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            try {
                switch (shortcutId) {
                    case KhungGoiTcp.SHORTCUT_ALT_TAB -> pressChord(KeyEvent.VK_ALT, KeyEvent.VK_TAB);
                    case KhungGoiTcp.SHORTCUT_SHOW_DESKTOP -> pressChord(KeyEvent.VK_WINDOWS, KeyEvent.VK_D);
                    case KhungGoiTcp.SHORTCUT_TASK_MANAGER ->
                            pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT, KeyEvent.VK_ESCAPE);
                    case KhungGoiTcp.SHORTCUT_COPY -> pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_C);
                    case KhungGoiTcp.SHORTCUT_PASTE -> pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_V);
                    case KhungGoiTcp.SHORTCUT_LOCK_WORKSTATION -> {
                        releaseHeldModifiers();
                        if (!com.dieukhientuxa.tienich.BaoVeChupCuaSo.lockWorkstation()) {
                            try {
                                new ProcessBuilder("rundll32.exe", "user32.dll,LockWorkStation").start();
                            } catch (Exception ignoredLock) {
                            }
                        }
                    }
                    default -> {
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        });
    }

    public void moveMouseRelative(int dx, int dy) {
        if (!permissionMode.canControlInput() || (dx == 0 && dy == 0)) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            Rectangle b = getCaptureBounds();
            PointerInfo info = MouseInfo.getPointerInfo();
            Point cur = (info != null) ? info.getLocation() : new Point(b.x, b.y);
            int nx = Math.max(b.x, Math.min(b.x + b.width - 1, cur.x + dx));
            int ny = Math.max(b.y, Math.min(b.y + b.height - 1, cur.y + dy));
            robot.mouseMove(nx, ny);
        });
    }

    public void clickAt(byte button, int normX, int normY, boolean doubleClick) {
        if (!permissionMode.canControlInput()) {
            return;
        }
        int mask = toMouseMask(button);
        if (mask == 0) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            if (normX >= 0 && normY >= 0) {
                Point p = mapNormalizedToLogicalPoint(normX, normY);
                robot.mouseMove(p.x, p.y);
            }
            int taps = doubleClick ? 2 : 1;
            for (int i = 0; i < taps; i++) {
                robot.mousePress(mask);
                try {
                    robot.delay(18);
                } finally {
                    robot.mouseRelease(mask);
                }
                if (i + 1 < taps) {
                    robot.delay(45);
                }
            }
        });
    }

    public void tapKey(int keyCode) {
        if (!permissionMode.canControlInput() || keyCode == KeyEvent.VK_UNDEFINED) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            try {
                robot.keyPress(keyCode);
                try {
                    robot.delay(15);
                } finally {
                    robot.keyRelease(keyCode);
                }
            } catch (IllegalArgumentException ignored) {
            }
        });
    }

    public void pasteUnicodeText(String text) {
        if (!permissionMode.canControlInput() || text == null || text.isEmpty()) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            if (com.dieukhientuxa.tienich.BaoVeChupCuaSo.sendUnicodeText(text)) {
                return;
            }
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                robot.delay(20);
                pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_V);
            } catch (Exception ignored) {
            }
        });
    }

    public void typeUnicodeText(String text) {
        pasteUnicodeText(text);
    }

    private Point mapNormalizedToLogicalPoint(int normX, int normY) {
        if (this.selectedMonitorIndex == ALL_MONITORS_INDEX) {
            try {
                GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
                if (devices != null && devices.length > 1) {
                    int minX = Integer.MAX_VALUE;
                    int minY = Integer.MAX_VALUE;
                    int maxX = Integer.MIN_VALUE;
                    int maxY = Integer.MIN_VALUE;
                    Rectangle[] logRects = new Rectangle[devices.length];
                    Rectangle[] physRects = new Rectangle[devices.length];
                    double[] sx = new double[devices.length];
                    double[] sy = new double[devices.length];
                    for (int i = 0; i < devices.length; i++) {
                        var gc = devices[i].getDefaultConfiguration();
                        Rectangle lb = gc.getBounds();
                        var tx = gc.getDefaultTransform();
                        sx[i] = Math.max(0.5, tx.getScaleX());
                        sy[i] = Math.max(0.5, tx.getScaleY());
                        int pw = Math.max(1, (int) Math.round(lb.width * sx[i]));
                        int ph = Math.max(1, (int) Math.round(lb.height * sy[i]));
                        logRects[i] = lb;
                        physRects[i] = new Rectangle(lb.x, lb.y, pw, ph);
                        minX = Math.min(minX, lb.x);
                        minY = Math.min(minY, lb.y);
                        maxX = Math.max(maxX, lb.x + pw);
                        maxY = Math.max(maxY, lb.y + ph);
                    }
                    int physX = minX + AnhXaToaDo.fromNormalized(normX, Math.max(1, maxX - minX));
                    int physY = minY + AnhXaToaDo.fromNormalized(normY, Math.max(1, maxY - minY));
                    int bestIdx = 0;
                    long bestDistSq = Long.MAX_VALUE;
                    for (int i = 0; i < devices.length; i++) {
                        Rectangle pr = physRects[i];
                        if (pr.contains(physX, physY)) {
                            bestIdx = i;
                            break;
                        }
                        int cx = Math.max(pr.x, Math.min(pr.x + pr.width - 1, physX));
                        int cy = Math.max(pr.y, Math.min(pr.y + pr.height - 1, physY));
                        long dx = (long) physX - cx;
                        long dy = (long) physY - cy;
                        long d2 = dx * dx + dy * dy;
                        if (d2 < bestDistSq) {
                            bestDistSq = d2;
                            bestIdx = i;
                        }
                    }
                    Rectangle lb = logRects[bestIdx];
                    int lx = lb.x + (int) Math.round((physX - lb.x) / sx[bestIdx]);
                    int ly = lb.y + (int) Math.round((physY - lb.y) / sy[bestIdx]);
                    lx = Math.max(lb.x, Math.min(lb.x + lb.width - 1, lx));
                    ly = Math.max(lb.y, Math.min(lb.y + lb.height - 1, ly));
                    return new Point(lx, ly);
                }
            } catch (Exception ignored) {
            }
        }
        Rectangle b = getCaptureBounds();
        int x = b.x + AnhXaToaDo.fromNormalized(normX, b.width);
        int y = b.y + AnhXaToaDo.fromNormalized(normY, b.height);
        return new Point(x, y);
    }

    private void releaseHeldModifiers() {
        for (int mod : new int[]{KeyEvent.VK_CONTROL, KeyEvent.VK_ALT, KeyEvent.VK_SHIFT, KeyEvent.VK_WINDOWS}) {
            if (heldKeys.remove(mod)) {
                try {
                    robot.keyRelease(mod);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void pressChord(int... keys) {
        releaseHeldModifiers();
        int pressedCount = 0;
        try {
            for (int k : keys) {
                robot.keyPress(k);
                pressedCount++;
            }
            robot.delay(25);
        } finally {
            for (int i = pressedCount - 1; i >= 0; i--) {
                try {
                    robot.keyRelease(keys[i]);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void releaseAllInputs() {
        enqueue(() -> {
            for (int key : new ArrayList<>(heldKeys)) {
                try {
                    robot.keyRelease(key);
                } catch (Exception ignored) {
                }
            }
            heldKeys.clear();

            for (int mask : new ArrayList<>(heldMouseMasks)) {
                try {
                    robot.mouseRelease(mask);
                } catch (Exception ignored) {
                }
            }
            heldMouseMasks.clear();
        });
    }

    public void shutdown() {
        releaseAllInputs();
        worker.shutdown();
        try {
            if (!worker.awaitTermination(1, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            worker.shutdownNow();
        }
    }

    private void enqueue(Runnable action) {
        if (!worker.isShutdown()) {
            try {
                worker.execute(action);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
            }
        }
    }

    private static int toMouseMask(byte button) {
        return switch (button) {
            case BUTTON_LEFT -> InputEvent.BUTTON1_DOWN_MASK;
            case BUTTON_MIDDLE -> InputEvent.BUTTON2_DOWN_MASK;
            case BUTTON_RIGHT -> InputEvent.BUTTON3_DOWN_MASK;
            default -> 0;
        };
    }
}
