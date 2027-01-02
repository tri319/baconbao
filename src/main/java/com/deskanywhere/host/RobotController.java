package com.deskanywhere.host;

import com.deskanywhere.model.PermissionMode;
import com.deskanywhere.protocol.TcpFrame;
import com.deskanywhere.util.CoordinateMapper;
import java.awt.AWTException;
import java.awt.Dimension;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Thread-safe wrapper around {@link Robot} on the Host machine.
 * Guarantees all held keys and mouse buttons are released immediately
 * when switching to VIEW_ONLY, receiving EXIT, or losing network connectivity.
 */
public final class RobotController {

    public static final byte BUTTON_LEFT = 1;
    public static final byte BUTTON_MIDDLE = 2;
    public static final byte BUTTON_RIGHT = 3;

    private final Robot robot;
    private final ExecutorService worker;
    private final Set<Integer> heldKeys = new HashSet<>();
    private final Set<Integer> heldMouseMasks = new HashSet<>();

    private volatile PermissionMode permissionMode = PermissionMode.FULL_CONTROL;

    public RobotController() throws AWTException {
        this.robot = new Robot();
        this.robot.setAutoDelay(0);
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "DeskAnywhere-Robot-Worker");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY + 1);
            return t;
        });
    }

    public Robot getRobot() {
        return robot;
    }

    public PermissionMode getPermissionMode() {
        return permissionMode;
    }

    public void setPermissionMode(PermissionMode mode) {
        if (mode == null) {
            return;
        }
        this.permissionMode = mode;
        if (!mode.canControlInput()) {
            releaseAllInputs();
        }
    }

    public Dimension getScreenSize() {
        return Toolkit.getDefaultToolkit().getScreenSize();
    }

    public void moveMouse(int normX, int normY) {
        if (!permissionMode.canControlInput()) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            Dimension screen = getScreenSize();
            int x = CoordinateMapper.fromNormalized(normX, screen.width);
            int y = CoordinateMapper.fromNormalized(normY, screen.height);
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
                Dimension screen = getScreenSize();
                int x = CoordinateMapper.fromNormalized(normX, screen.width);
                int y = CoordinateMapper.fromNormalized(normY, screen.height);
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
                    case TcpFrame.SHORTCUT_ALT_TAB -> pressChord(KeyEvent.VK_ALT, KeyEvent.VK_TAB);
                    case TcpFrame.SHORTCUT_SHOW_DESKTOP -> pressChord(KeyEvent.VK_WINDOWS, KeyEvent.VK_D);
                    case TcpFrame.SHORTCUT_TASK_MANAGER ->
                            pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT, KeyEvent.VK_ESCAPE);
                    case TcpFrame.SHORTCUT_COPY -> pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_C);
                    case TcpFrame.SHORTCUT_PASTE -> pressChord(KeyEvent.VK_CONTROL, KeyEvent.VK_V);
                    default -> {
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        });
    }

    /**
     * Moves cursor relatively by (dx, dy) pixels for Mobile Phone Trackpad mode.
     */
    public void moveMouseRelative(int dx, int dy) {
        if (!permissionMode.canControlInput() || (dx == 0 && dy == 0)) {
            return;
        }
        enqueue(() -> {
            if (!permissionMode.canControlInput()) {
                return;
            }
            PointerInfo info = MouseInfo.getPointerInfo();
            Point cur = (info != null) ? info.getLocation() : new Point(0, 0);
            Dimension screen = getScreenSize();
            int nx = Math.max(0, Math.min(screen.width - 1, cur.x + dx));
            int ny = Math.max(0, Math.min(screen.height - 1, cur.y + dy));
            robot.mouseMove(nx, ny);
        });
    }

    /**
     * Performs an atomic click (or double-click) at either current cursor (normX < 0) or normalized coordinates.
     */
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
                Dimension screen = getScreenSize();
                int x = CoordinateMapper.fromNormalized(normX, screen.width);
                int y = CoordinateMapper.fromNormalized(normY, screen.height);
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

    /**
     * Taps a single virtual key (press + release) for mobile virtual keyboard keys.
     */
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

    /**
     * Types full Unicode / Vietnamese text sent from Mobile Phone by staging text in Clipboard and invoking Ctrl+V.
     */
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
