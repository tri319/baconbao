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
    private static final int SWP_NOSIZE = 0x0001;
    private static final int SWP_NOMOVE = 0x0002;
    private static final int SWP_NOZORDER = 0x0004;
    private static final int SWP_NOACTIVATE = 0x0010;
    private static final int SWP_FRAMECHANGED = 0x0020;
    private static final int INPUT_KEYBOARD = 1;
    private static final int KEYEVENTF_KEYUP = 0x0002;
    private static final int KEYEVENTF_UNICODE = 0x0004;
    private static final int WIN64_INPUT_SIZE = 40;

    private static volatile Object cachedInputArena;
    private static volatile MethodHandle cachedSendInput;
    private static volatile boolean sendInputInitFailed = false;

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

            int requiredMask = (int) (WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
            int curStyle = (int) getWindowLong.invoke(hwnd, GWL_EXSTYLE);
            int newStyle = curStyle | requiredMask;
            setWindowLong.invoke(hwnd, GWL_EXSTYLE, newStyle);

            MethodHandle setWindowPos = CauNoiNativeFfm.downcallFrom(
                    user32, "SetWindowPos",
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS,
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.JAVA_INT
            );
            setWindowPos.invoke(
                    hwnd, CauNoiNativeFfm.NULL_SEGMENT, 0, 0, 0, 0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED
            );

            int verifiedStyle = (int) getWindowLong.invoke(hwnd, GWL_EXSTYLE);
            return (verifiedStyle & (int) (WS_EX_LAYERED | WS_EX_TRANSPARENT))
                    == (int) (WS_EX_LAYERED | WS_EX_TRANSPARENT);
        } catch (Throwable ignored) {
            return false;
        } finally {
            CauNoiNativeFfm.closeArena(arena);
            setWindowTitle(window, originalTitle);
        }
    }

    public static boolean lockWorkstation() {
        if (!isWindows() || !CauNoiNativeFfm.isAvailable()) {
            return false;
        }
        Object arena = null;
        try {
            arena = CauNoiNativeFfm.openConfinedArena();
            Object user32 = CauNoiNativeFfm.loadLibrary("user32", arena);
            MethodHandle lockWs = CauNoiNativeFfm.downcallFrom(
                    user32, "LockWorkStation", CauNoiNativeFfm.JAVA_INT
            );
            return ((int) lockWs.invoke()) != 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            CauNoiNativeFfm.closeArena(arena);
        }
    }

    /**
     * Gửi trực tiếp chuỗi Unicode (tiếng Việt có dấu, ký tự đặc biệt) bằng Win32 SendInput(KEYEVENTF_UNICODE)
     * mà không ghi đè Clipboard của máy chủ.
     */
    public static boolean sendUnicodeText(String text) {
        if (text == null || text.isEmpty() || !isWindows() || !CauNoiNativeFfm.isAvailable() || sendInputInitFailed) {
            return false;
        }
        // Chỉ chạy trên JVM 64-bit nơi sizeof(INPUT) == 40 bytes
        if (!System.getProperty("os.arch", "").contains("64")) {
            return false;
        }
        MethodHandle sendInput = getOrInitSendInput();
        if (sendInput == null) {
            return false;
        }
        int len = Math.min(text.length(), 256);
        int totalEvents = len * 2;
        Object arena = null;
        try {
            arena = CauNoiNativeFfm.openConfinedArena();
            Object inputs = CauNoiNativeFfm.allocate(arena, (long) totalEvents * WIN64_INPUT_SIZE, 8L);
            for (int i = 0; i < len; i++) {
                short ch = (short) text.charAt(i);
                long offDown = (long) (i * 2) * WIN64_INPUT_SIZE;
                CauNoiNativeFfm.setInt(inputs, offDown, INPUT_KEYBOARD);
                CauNoiNativeFfm.setShort(inputs, offDown + 8L, (short) 0);
                CauNoiNativeFfm.setShort(inputs, offDown + 10L, ch);
                CauNoiNativeFfm.setInt(inputs, offDown + 12L, KEYEVENTF_UNICODE);

                long offUp = offDown + WIN64_INPUT_SIZE;
                CauNoiNativeFfm.setInt(inputs, offUp, INPUT_KEYBOARD);
                CauNoiNativeFfm.setShort(inputs, offUp + 8L, (short) 0);
                CauNoiNativeFfm.setShort(inputs, offUp + 10L, ch);
                CauNoiNativeFfm.setInt(inputs, offUp + 12L, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP);
            }
            int inserted = (int) sendInput.invoke(totalEvents, inputs, WIN64_INPUT_SIZE);
            return inserted == totalEvents;
        } catch (Throwable ignored) {
            return false;
        } finally {
            CauNoiNativeFfm.closeArena(arena);
        }
    }

    private static MethodHandle getOrInitSendInput() {
        MethodHandle existing = cachedSendInput;
        if (existing != null) {
            return existing;
        }
        synchronized (BaoVeChupCuaSo.class) {
            if (cachedSendInput != null) {
                return cachedSendInput;
            }
            if (sendInputInitFailed) {
                return null;
            }
            try {
                Object arena = CauNoiNativeFfm.openSharedArena();
                Object user32 = CauNoiNativeFfm.loadLibrary("user32", arena);
                MethodHandle mh = CauNoiNativeFfm.downcallFrom(
                        user32, "SendInput",
                        CauNoiNativeFfm.JAVA_INT,
                        CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT
                );
                cachedInputArena = arena;
                cachedSendInput = mh;
                return mh;
            } catch (Throwable ignored) {
                sendInputInitFailed = true;
                return null;
            }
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
