package com.deskanywhere.util;

import java.awt.Window;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.swing.JDialog;
import javax.swing.JFrame;

/**
 * Uses JDK 22 Foreign Function & Memory API (user32.dll SetWindowDisplayAffinity)
 * on Windows 10 (2004+) / Windows 11 to exclude the Remote Viewer window from screen capture.
 * This completely eliminates the "Hall of Mirrors" (infinite nested screens) effect
 * when running a self-demo on a single monitor.
 */
public final class WindowCaptureGuard {

    private static final int WDA_EXCLUDEFROMCAPTURE = 0x00000011;

    private WindowCaptureGuard() {
    }

    /**
     * Marks the given Swing JFrame/JDialog as excluded from OS screen capture on Windows.
     * The human user still sees the window normally on their display, while {@code Robot.createScreenCapture}
     * sees cleanly through it to the desktop underneath.
     */
    public static boolean excludeFromScreenCapture(Window window) {
        if (window == null || !isWindows()) {
            return false;
        }
        String originalTitle = getWindowTitle(window);
        if (originalTitle == null) {
            return false;
        }
        // Temporarily tag title with a unique marker so FindWindowW locates this exact HWND unambiguously
        String uniqueTitle = originalTitle + " [#" + System.identityHashCode(window) + "]";
        setWindowTitle(window, uniqueTitle);

        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);

            MethodHandle findWindowW = linker.downcallHandle(
                    user32.find("FindWindowW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );

            MethodHandle setDisplayAffinity = linker.downcallHandle(
                    user32.find("SetWindowDisplayAffinity").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
            );

            MemorySegment wideTitle = allocateWideString(arena, uniqueTitle);
            MemorySegment hwnd = (MemorySegment) findWindowW.invokeExact(MemorySegment.NULL, wideTitle);
            if (hwnd == null || hwnd.address() == 0L) {
                return false;
            }
            int res = (int) setDisplayAffinity.invokeExact(hwnd, WDA_EXCLUDEFROMCAPTURE);
            return res != 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            setWindowTitle(window, originalTitle);
        }
    }

    private static MemorySegment allocateWideString(Arena arena, String text) {
        byte[] utf16le = text.getBytes(StandardCharsets.UTF_16LE);
        MemorySegment seg = arena.allocate(utf16le.length + 2L, 2L);
        MemorySegment.copy(utf16le, 0, seg, ValueLayout.JAVA_BYTE, 0, utf16le.length);
        seg.set(ValueLayout.JAVA_SHORT, utf16le.length, (short) 0);
        return seg;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static String getWindowTitle(Window w) {
        if (w instanceof JFrame f) {
            return f.getTitle();
        }
        if (w instanceof JDialog d) {
            return d.getTitle();
        }
        return null;
    }

    private static void setWindowTitle(Window w, String title) {
        if (w instanceof JFrame f) {
            f.setTitle(title);
        } else if (w instanceof JDialog d) {
            d.setTitle(title);
        }
    }
}
