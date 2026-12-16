package com.baconbao.host.control;

import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.ControlPayloadCodec;
import com.baconbao.common.util.CoordinateMapper;
import java.awt.AWTException;
import java.awt.Dimension;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Executes remote mouse and keyboard events via {@link Robot} on a dedicated single-thread executor.
 * Tracks held keys and mouse buttons so all inputs can be safely released on disconnect.
 */
public class RobotInputExecutor {

    private final Robot robot;
    private final ExecutorService executor;
    private final Set<Integer> activeKeys = new HashSet<>();
    private final Set<Integer> activeMouseMasks = new HashSet<>();

    private volatile PermissionLevel permissionLevel = PermissionLevel.FULL_CONTROL;

    public RobotInputExecutor() throws AWTException {
        this.robot = new Robot();
        this.robot.setAutoDelay(0);
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BaconBao-Robot-Executor");
            thread.setDaemon(true);
            return thread;
        });
    }

    public PermissionLevel getPermissionLevel() {
        return permissionLevel;
    }

    /**
     * Updates the active remote permission level. Switching to {@link PermissionLevel#VIEW_ONLY}
     * immediately releases any currently held keys or mouse buttons.
     */
    public void setPermissionLevel(PermissionLevel permissionLevel) {
        this.permissionLevel = Objects.requireNonNull(permissionLevel, "permissionLevel must not be null");
        if (this.permissionLevel == PermissionLevel.VIEW_ONLY) {
            releaseAllInputs();
        }
    }

    /**
     * Moves the host cursor using normalized coordinates in {@code [0..65535]}.
     */
    public void moveMouse(int normX, int normY) {
        if (permissionLevel != PermissionLevel.FULL_CONTROL) {
            return;
        }
        submit(() -> {
            if (permissionLevel != PermissionLevel.FULL_CONTROL) {
                return;
            }
            Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
            int targetX = CoordinateMapper.fromNormalized(normX, screen.width);
            int targetY = CoordinateMapper.fromNormalized(normY, screen.height);
            robot.mouseMove(targetX, targetY);
        });
    }

    /**
     * Presses or releases a mouse button ({@code 1=Left, 2=Middle, 3=Right}).
     */
    public void mouseButton(int button, boolean pressed) {
        if (permissionLevel != PermissionLevel.FULL_CONTROL) {
            return;
        }
        int mask = toMouseMask(button);
        if (mask == 0) {
            return;
        }
        submit(() -> {
            if (permissionLevel != PermissionLevel.FULL_CONTROL) {
                return;
            }
            try {
                if (pressed) {
                    robot.mousePress(mask);
                    activeMouseMasks.add(mask);
                } else {
                    activeMouseMasks.remove(mask);
                    robot.mouseRelease(mask);
                }
            } catch (IllegalArgumentException ignored) {
                activeMouseMasks.remove(mask);
            }
        });
    }

    /**
     * Scrolls the mouse wheel by {@code wheelRotation} notches.
     */
    public void mouseWheel(int wheelRotation) {
        if (permissionLevel != PermissionLevel.FULL_CONTROL) {
            return;
        }
        submit(() -> {
            if (permissionLevel != PermissionLevel.FULL_CONTROL) {
                return;
            }
            robot.mouseWheel(wheelRotation);
        });
    }

    /**
     * Presses or releases a keyboard virtual key code ({@code KeyEvent.VK_*}).
     */
    public void keyEvent(int vkCode, boolean pressed) {
        if (permissionLevel != PermissionLevel.FULL_CONTROL) {
            return;
        }
        submit(() -> {
            if (permissionLevel != PermissionLevel.FULL_CONTROL) {
                return;
            }
            try {
                if (pressed) {
                    robot.keyPress(vkCode);
                    activeKeys.add(vkCode);
                } else {
                    activeKeys.remove(vkCode);
                    robot.keyRelease(vkCode);
                }
            } catch (IllegalArgumentException ignored) {
                // Ignore platform-specific key codes unsupported by java.awt.Robot
                activeKeys.remove(vkCode);
            }
        });
    }

    /**
     * Releases all tracked keys and mouse buttons so inputs never remain stuck after disconnect.
     */
    public void releaseAllInputs() {
        submit(() -> {
            for (int vkCode : new ArrayList<>(activeKeys)) {
                try {
                    robot.keyRelease(vkCode);
                } catch (IllegalArgumentException ignored) {
                }
            }
            activeKeys.clear();

            for (int mask : new ArrayList<>(activeMouseMasks)) {
                try {
                    robot.mouseRelease(mask);
                } catch (IllegalArgumentException ignored) {
                }
            }
            activeMouseMasks.clear();
        });
    }

    /**
     * Releases held inputs and shuts down the underlying executor thread.
     */
    public void shutdown() {
        releaseAllInputs();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    private void submit(Runnable task) {
        if (!executor.isShutdown()) {
            executor.execute(task);
        }
    }

    private static int toMouseMask(int button) {
        return switch (button) {
            case ControlPayloadCodec.BUTTON_LEFT -> InputEvent.BUTTON1_DOWN_MASK;
            case ControlPayloadCodec.BUTTON_MIDDLE -> InputEvent.BUTTON2_DOWN_MASK;
            case ControlPayloadCodec.BUTTON_RIGHT -> InputEvent.BUTTON3_DOWN_MASK;
            default -> 0;
        };
    }
}
