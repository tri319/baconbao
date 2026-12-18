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

    private volatile CheDoQuyen permissionMode = CheDoQuyen.FULL_CONTROL;
    private volatile int selectedMonitorIndex = 0;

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
        return result;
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
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            Rectangle b = getCaptureBounds();
            int x = b.x + AnhXaToaDo.fromNormalized(normX, b.width);
            int y = b.y + AnhXaToaDo.fromNormalized(normY, b.height);
            robot.mouseMove(x, y);
        });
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
                Rectangle b = getCaptureBounds();
                int x = b.x + AnhXaToaDo.fromNormalized(normX, b.width);
                int y = b.y + AnhXaToaDo.fromNormalized(normY, b.height);
                robot.mouseMove(x, y);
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
        if (!permissionMode.canControlInput()) {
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
                Rectangle b = getCaptureBounds();
                int x = b.x + AnhXaToaDo.fromNormalized(normX, b.width);
                int y = b.y + AnhXaToaDo.fromNormalized(normY, b.height);
                robot.mouseMove(x, y);
            }
            int taps = doubleClick ? 2 : 1;
            for (int i = 0; i < taps; i++) {
                robot.mousePress(mask);
                robot.delay(18);
                robot.mouseRelease(mask);
                if (i + 1 < taps) {
                    robot.delay(45);
                }
            }
        });
    }

    public void tapKey(int keyCode) {
        if (!permissionMode.canControlInput()) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            try {
                robot.keyPress(keyCode);
                robot.delay(15);
                robot.keyRelease(keyCode);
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
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                robot.delay(20);
                pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_V);
            } catch (Exception ignored) {
            }
        });
    }

    private void pressChord(int... keys) {
        for (int k : keys) {
            robot.keyPress(k);
        }
        robot.delay(25);
        for (int i = keys.length - 1; i >= 0; i--) {
            robot.keyRelease(keys[i]);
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
            worker.execute(action);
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
