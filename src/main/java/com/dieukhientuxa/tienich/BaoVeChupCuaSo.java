package com.dieukhientuxa.tienich;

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
 * Uses JDK 22 Foreign Function & Memory API (user32.dll) on Windows 10/11 for:
 * 1. {@code SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE)} — eliminates infinite nested mirror screens.
 * 2. {@code SetWindowLongPtrW(GWL_EXSTYLE, WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE)}
 *    — makes the live screen annotation laser overlay 100% mouse-click-through and focus-transparent.
 */
public final class BaoVeChupCuaSo {

    private static final int WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    private static final int GWL_EXSTYLE = -20;
    private static final long WS_EX_TRANSPARENT = 0x00000020L;
    private static final long WS_EX_TOOLWINDOW = 0x00000080L;
    private static final long WS_EX_LAYERED = 0x00080000L;
    private static final long WS_EX_NOACTIVATE = 0x08000000L;

    private BaoVeChupCuaSo() {
    }

    public static boolean excludeFromScreenCapture(Window window) {
        if (window == null || !isWindows()) {
            return false;
        }
        String originalTitle = getWindowTitle(window);
        if (originalTitle == null) {
            return false;
        }
        String uniqueTitle = originalTitle + " [#" + System.identityHashCode(window) + "]";
        setWindowTitle(window, uniqueTitle);

        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);

            MemorySegment hwnd = findHwndByTitle(linker, user32, arena, uniqueTitle);
            if (hwnd == null || hwnd.address() == 0L) {
                return false;
            }
            MethodHandle setDisplayAffinity = linker.downcallHandle(
                    user32.find("SetWindowDisplayAffinity").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
            );
            int res = (int) setDisplayAffinity.invokeExact(hwnd, WDA_EXCLUDEFROMCAPTURE);
            return res != 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            setWindowTitle(window, originalTitle);
        }
    }

    /**
     * Makes a transparent overlay JFrame/JDialog completely mouse-click-through on Windows
     * so remote/local mouse clicks pass right through the drawn laser annotations onto the desktop apps underneath.
     */
    public static boolean makeWindowClickThrough(Window window) {
        if (window == null || !isWindows()) {
            return false;
        }
        String originalTitle = getWindowTitle(window);
        if (originalTitle == null) {
            return false;
        }
        String uniqueTitle = originalTitle + " [#" + System.identityHashCode(window) + "]";
        setWindowTitle(window, uniqueTitle);

        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);

            MemorySegment hwnd = findHwndByTitle(linker, user32, arena, uniqueTitle);
            if (hwnd == null || hwnd.address() == 0L) {
                return false;
            }

            MethodHandle getWindowLong = linker.downcallHandle(
                    user32.find("GetWindowLongW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
            );
            MethodHandle setWindowLong = linker.downcallHandle(
                    user32.find("SetWindowLongW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
            );

            int curStyle = (int) getWindowLong.invokeExact(hwnd, GWL_EXSTYLE);
            int newStyle = curStyle | (int) (WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
            int prev = (int) setWindowLong.invokeExact(hwnd, GWL_EXSTYLE, newStyle);
            return prev != 0 || curStyle == 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            setWindowTitle(window, originalTitle);
        }
    }

    private static MemorySegment findHwndByTitle(Linker linker, SymbolLookup user32, Arena arena, String title)
            throws Throwable {
        MethodHandle findWindowW = linker.downcallHandle(
                user32.find("FindWindowW").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
        );
        MemorySegment wideTitle = allocateWideString(arena, title);
        return (MemorySegment) findWindowW.invokeExact(MemorySegment.NULL, wideTitle);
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
