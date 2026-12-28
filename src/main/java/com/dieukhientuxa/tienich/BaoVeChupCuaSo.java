package com.dieukhientuxa.tienich;

import java.awt.Window;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.swing.JDialog;
import javax.swing.JFrame;

/**
 * Gọi user32.dll qua {@link CauNoiNativeFfm} (tương thích cả JDK 21 & JDK 22+) trên Windows 10/11:
 * 1. {@code SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE)} — chống gương lồng & màn chắn riêng tư.
 * 2. {@code SetWindowLongW(GWL_EXSTYLE, WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE)}
 *    — giúp lớp bút vẽ Laser xuyên chuột hoàn toàn.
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
        if (window == null || !isWindows() || !CauNoiNativeFfm.isAvailable()) {
            return false;
        }
        String originalTitle = getWindowTitle(window);
        if (originalTitle == null) {
            return false;
        }
        String uniqueTitle = originalTitle + " [#" + System.identityHashCode(window) + "]";
        setWindowTitle(window, uniqueTitle);

        Object arena = null;
        try {
            arena = CauNoiNativeFfm.openConfinedArena();
            Object user32 = CauNoiNativeFfm.loadLibrary("user32", arena);

            Object hwnd = findHwndByTitle(user32, arena, uniqueTitle);
            if (CauNoiNativeFfm.isNull(hwnd)) {
                return false;
            }
            MethodHandle setDisplayAffinity = CauNoiNativeFfm.downcallFrom(
                    user32, "SetWindowDisplayAffinity",
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT
            );
            int res = (int) setDisplayAffinity.invoke(hwnd, WDA_EXCLUDEFROMCAPTURE);
            return res != 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            CauNoiNativeFfm.closeArena(arena);
            setWindowTitle(window, originalTitle);
        }
    }

    public static boolean makeWindowClickThrough(Window window) {
        if (window == null || !isWindows() || !CauNoiNativeFfm.isAvailable()) {
            return false;
        }
        String originalTitle = getWindowTitle(window);
        if (originalTitle == null) {
            return false;
        }
        String uniqueTitle = originalTitle + " [#" + System.identityHashCode(window) + "]";
        setWindowTitle(window, uniqueTitle);

        Object arena = null;
        try {
            arena = CauNoiNativeFfm.openConfinedArena();
            Object user32 = CauNoiNativeFfm.loadLibrary("user32", arena);

            Object hwnd = findHwndByTitle(user32, arena, uniqueTitle);
            if (CauNoiNativeFfm.isNull(hwnd)) {
                return false;
            }

            MethodHandle getWindowLong = CauNoiNativeFfm.downcallFrom(
                    user32, "GetWindowLongW",
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT
            );
            MethodHandle setWindowLong = CauNoiNativeFfm.downcallFrom(
                    user32, "SetWindowLongW",
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT
            );

            int curStyle = (int) getWindowLong.invoke(hwnd, GWL_EXSTYLE);
            int newStyle = curStyle | (int) (WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
            int prev = (int) setWindowLong.invoke(hwnd, GWL_EXSTYLE, newStyle);
            return prev != 0 || curStyle == 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            CauNoiNativeFfm.closeArena(arena);
            setWindowTitle(window, originalTitle);
        }
    }

    private static Object findHwndByTitle(Object user32, Object arena, String title) throws Throwable {
        MethodHandle findWindowW = CauNoiNativeFfm.downcallFrom(
                user32, "FindWindowW",
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS
        );
        Object wideTitle = allocateWideString(arena, title);
        return findWindowW.invoke(CauNoiNativeFfm.NULL_SEGMENT, wideTitle);
    }

    private static Object allocateWideString(Object arena, String text) throws Throwable {
        byte[] utf16le = text.getBytes(StandardCharsets.UTF_16LE);
        Object seg = CauNoiNativeFfm.allocate(arena, utf16le.length + 2L, 2L);
        CauNoiNativeFfm.copyBytesToSegment(utf16le, 0, seg, 0L, utf16le.length);
        CauNoiNativeFfm.setShort(seg, utf16le.length, (short) 0);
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
