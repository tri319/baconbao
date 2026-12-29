package com.dieukhientuxa.tienich;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Cầu nối phản chiếu tương thích song song cho JDK 21 (4th Preview FFM) và JDK 22+ (Final FFM).
 * - Giúp toàn bộ mã nguồn biên dịch bằng {@code --release 21} (class version 65.0) mà KHÔNG cần
 *   {@code --enable-preview} lúc biên dịch.
 * - Trên JDK 22+: kích hoạt đầy đủ DXGI 60 FPS, GDI, Windows DPAPI, WDA_EXCLUDEFROMCAPTURE và timer 1 ms
 *   chỉ với {@code --enable-native-access=ALL-UNNAMED}.
 * - Trên JDK 21: kích hoạt đầy đủ khi truyền {@code --enable-preview --enable-native-access=ALL-UNNAMED}
 *   (script {@code Chay_Ung_Dung.bat} tự nhận diện JDK 21 để bật sẵn cờ này); nếu chạy thiếu cờ vẫn
 *   khởi động an toàn không văng lỗi {@code UnsupportedClassVersionError}.
 */
public final class CauNoiNativeFfm {

    private static final boolean AVAILABLE;
    private static final String UNAVAILABLE_REASON;

    public static final Object ADDRESS;
    public static final Object JAVA_INT;
    public static final Object JAVA_SHORT;
    public static final Object JAVA_BYTE;
    public static final Object JAVA_LONG;
    public static final Object NULL_SEGMENT;

    private static final Object NATIVE_LINKER;
    private static final Class<?> MEMORY_LAYOUT_CLASS;
    private static final Class<?> MEMORY_SEGMENT_CLASS;
    private static final Class<?> FUNCTION_DESC_CLASS;
    private static final Class<?> LINKER_OPTION_ARRAY_CLASS;

    private static final Method M_ARENA_CONFINED;
    private static final Method M_ARENA_SHARED;
    private static final Method M_ARENA_CLOSE;
    private static final Method M_ARENA_ALLOC_SIZE;
    private static final Method M_ARENA_ALLOC_ALIGN;
    private static final Method M_ARENA_ALLOC_LAYOUT;
    private static final Method M_LOOKUP_LIB;
    private static final Method M_LOOKUP_FIND;
    private static final Method M_STRUCT_LAYOUT;
    private static final Method M_PADDING_LAYOUT;
    private static final Method M_FD_OF;
    private static final Method M_FD_OF_VOID;
    private static final Method M_DOWNCALL;
    private static final Method M_SEG_ADDRESS;
    private static final Method M_SEG_REINTERPRET;
    private static final Method M_SEG_FILL;
    private static final Method M_SEG_TO_BYTE_ARRAY;
    private static final Method M_SEG_COPY_BYTES;
    private static final Method M_SEG_COPY_TO_INTS;
    private static final Method M_SEG_GET_INT;
    private static final Method M_SEG_SET_INT;
    private static final Method M_SEG_GET_LONG;
    private static final Method M_SEG_SET_SHORT;
    private static final Method M_SEG_SET_BYTE;
    private static final Method M_SEG_GET_ADDR;
    private static final Method M_SEG_SET_ADDR;

    static {
        boolean ok = false;
        String reason = "";
        Object addr = null, jInt = null, jShort = null, jByte = null, jLong = null, nullSeg = null, linker = null;
        Class<?> mlCls = null, msCls = null, fdCls = null, optArrCls = null;
        Method aConf = null, aSh = null, aClose = null, aAlloc1 = null, aAlloc2 = null, aAllocL = null;
        Method libLook = null, findSym = null, sLayout = null, pLayout = null, fdOf = null, fdVoid = null, downcall = null;
        Method segAddr = null, segReint = null, segFill = null, segToBytes = null, segCopyB = null, segCopyI = null;
        Method getI = null, setI = null, getL = null, setS = null, setB = null, getA = null, setA = null;

        try {
            Class<?> arenaCls = Class.forName("java.lang.foreign.Arena");
            Class<?> linkerCls = Class.forName("java.lang.foreign.Linker");
            Class<?> linkerOptCls = Class.forName("java.lang.foreign.Linker$Option");
            Class<?> lookupCls = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> vlCls = Class.forName("java.lang.foreign.ValueLayout");
            Class<?> addrLayoutCls = Class.forName("java.lang.foreign.AddressLayout");
            Class<?> ofIntCls = Class.forName("java.lang.foreign.ValueLayout$OfInt");
            Class<?> ofShortCls = Class.forName("java.lang.foreign.ValueLayout$OfShort");
            Class<?> ofByteCls = Class.forName("java.lang.foreign.ValueLayout$OfByte");
            Class<?> ofLongCls = Class.forName("java.lang.foreign.ValueLayout$OfLong");
            mlCls = Class.forName("java.lang.foreign.MemoryLayout");
            msCls = Class.forName("java.lang.foreign.MemorySegment");
            fdCls = Class.forName("java.lang.foreign.FunctionDescriptor");
            optArrCls = Array.newInstance(linkerOptCls, 0).getClass();

            addr = vlCls.getField("ADDRESS").get(null);
            jInt = vlCls.getField("JAVA_INT").get(null);
            jShort = vlCls.getField("JAVA_SHORT").get(null);
            jByte = vlCls.getField("JAVA_BYTE").get(null);
            jLong = vlCls.getField("JAVA_LONG").get(null);
            nullSeg = msCls.getField("NULL").get(null);
            linker = linkerCls.getMethod("nativeLinker").invoke(null);

            aConf = arenaCls.getMethod("ofConfined");
            aSh = arenaCls.getMethod("ofShared");
            aClose = arenaCls.getMethod("close");
            aAlloc1 = arenaCls.getMethod("allocate", long.class);
            aAlloc2 = arenaCls.getMethod("allocate", long.class, long.class);
            aAllocL = arenaCls.getMethod("allocate", mlCls);

            libLook = lookupCls.getMethod("libraryLookup", String.class, arenaCls);
            findSym = lookupCls.getMethod("find", String.class);

            Class<?> mlArrCls = Array.newInstance(mlCls, 0).getClass();
            sLayout = mlCls.getMethod("structLayout", mlArrCls);
            pLayout = mlCls.getMethod("paddingLayout", long.class);
            fdOf = fdCls.getMethod("of", mlCls, mlArrCls);
            fdVoid = fdCls.getMethod("ofVoid", mlArrCls);
            downcall = linkerCls.getMethod("downcallHandle", msCls, fdCls, optArrCls);

            segAddr = msCls.getMethod("address");
            segReint = msCls.getMethod("reinterpret", long.class);
            segFill = msCls.getMethod("fill", byte.class);
            segToBytes = msCls.getMethod("toArray", ofByteCls);
            segCopyB = msCls.getMethod("copy", Object.class, int.class, msCls, vlCls, long.class, int.class);
            segCopyI = msCls.getMethod("copy", msCls, vlCls, long.class, Object.class, int.class, int.class);
            getI = msCls.getMethod("get", ofIntCls, long.class);
            setI = msCls.getMethod("set", ofIntCls, long.class, int.class);
            getL = msCls.getMethod("get", ofLongCls, long.class);
            setS = msCls.getMethod("set", ofShortCls, long.class, short.class);
            setB = msCls.getMethod("set", ofByteCls, long.class, byte.class);
            getA = msCls.getMethod("get", addrLayoutCls, long.class);
            setA = msCls.getMethod("set", addrLayoutCls, long.class, msCls);

            // Kiểm chứng thực sự FFM + quyền native access trên runtime hiện tại
            Object testArena = aConf.invoke(null);
            try {
                // reinterpret() là @Restricted method — xác thực --enable-native-access hoạt động
                segReint.invoke(nullSeg, 0L);
            } finally {
                aClose.invoke(testArena);
            }
            ok = true;
        } catch (Throwable ex) {
            Throwable root = (ex instanceof java.lang.reflect.InvocationTargetException ite && ite.getCause() != null)
                    ? ite.getCause() : ex;
            reason = root.getClass().getSimpleName() + ": " + root.getMessage();
        }

        AVAILABLE = ok;
        UNAVAILABLE_REASON = reason;
        ADDRESS = addr;
        JAVA_INT = jInt;
        JAVA_SHORT = jShort;
        JAVA_BYTE = jByte;
        JAVA_LONG = jLong;
        NULL_SEGMENT = nullSeg;
        NATIVE_LINKER = linker;
        MEMORY_LAYOUT_CLASS = mlCls;
        MEMORY_SEGMENT_CLASS = msCls;
        FUNCTION_DESC_CLASS = fdCls;
        LINKER_OPTION_ARRAY_CLASS = optArrCls;

        M_ARENA_CONFINED = aConf;
        M_ARENA_SHARED = aSh;
        M_ARENA_CLOSE = aClose;
        M_ARENA_ALLOC_SIZE = aAlloc1;
        M_ARENA_ALLOC_ALIGN = aAlloc2;
        M_ARENA_ALLOC_LAYOUT = aAllocL;
        M_LOOKUP_LIB = libLook;
        M_LOOKUP_FIND = findSym;
        M_STRUCT_LAYOUT = sLayout;
        M_PADDING_LAYOUT = pLayout;
        M_FD_OF = fdOf;
        M_FD_OF_VOID = fdVoid;
        M_DOWNCALL = downcall;
        M_SEG_ADDRESS = segAddr;
        M_SEG_REINTERPRET = segReint;
        M_SEG_FILL = segFill;
        M_SEG_TO_BYTE_ARRAY = segToBytes;
        M_SEG_COPY_BYTES = segCopyB;
        M_SEG_COPY_TO_INTS = segCopyI;
        M_SEG_GET_INT = getI;
        M_SEG_SET_INT = setI;
        M_SEG_GET_LONG = getL;
        M_SEG_SET_SHORT = setS;
        M_SEG_SET_BYTE = setB;
        M_SEG_GET_ADDR = getA;
        M_SEG_SET_ADDR = setA;
    }

    private CauNoiNativeFfm() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static String getUnavailableReason() {
        return UNAVAILABLE_REASON;
    }

    public static Object openConfinedArena() throws Throwable {
        return M_ARENA_CONFINED.invoke(null);
    }

    public static Object openSharedArena() throws Throwable {
        return M_ARENA_SHARED.invoke(null);
    }

    public static void closeArena(Object arena) {
        if (arena == null) {
            return;
        }
        try {
            M_ARENA_CLOSE.invoke(arena);
        } catch (Throwable ignored) {
        }
    }

    public static Object allocate(Object arena, long size) throws Throwable {
        return M_ARENA_ALLOC_ALIGN.invoke(arena, size, 8L);
    }

    public static Object allocate(Object arena, long size, long alignment) throws Throwable {
        return M_ARENA_ALLOC_ALIGN.invoke(arena, size, alignment);
    }

    public static Object allocateLayout(Object arena, Object layout) throws Throwable {
        return M_ARENA_ALLOC_LAYOUT.invoke(arena, layout);
    }

    public static Object loadLibrary(String name, Object arena) throws Throwable {
        return M_LOOKUP_LIB.invoke(null, name, arena);
    }

    @SuppressWarnings("unchecked")
    public static Optional<Object> findSymbol(Object lookup, String name) throws Throwable {
        return (Optional<Object>) M_LOOKUP_FIND.invoke(lookup, name);
    }

    public static Object paddingLayout(long byteSize) throws Throwable {
        return M_PADDING_LAYOUT.invoke(null, byteSize);
    }

    public static Object structLayout(Object... layouts) throws Throwable {
        Object typed = Array.newInstance(MEMORY_LAYOUT_CLASS, layouts.length);
        for (int i = 0; i < layouts.length; i++) {
            Array.set(typed, i, layouts[i]);
        }
        return M_STRUCT_LAYOUT.invoke(null, typed);
    }

    public static MethodHandle downcall(Object addr, Object retLayout, Object... paramLayouts) throws Throwable {
        Object typed = Array.newInstance(MEMORY_LAYOUT_CLASS, paramLayouts.length);
        for (int i = 0; i < paramLayouts.length; i++) {
            Array.set(typed, i, paramLayouts[i]);
        }
        Object fd = M_FD_OF.invoke(null, retLayout, typed);
        Object opts = Array.newInstance(LINKER_OPTION_ARRAY_CLASS.getComponentType(), 0);
        return (MethodHandle) M_DOWNCALL.invoke(NATIVE_LINKER, addr, fd, opts);
    }

    public static MethodHandle downcallVoid(Object addr, Object... paramLayouts) throws Throwable {
        Object typed = Array.newInstance(MEMORY_LAYOUT_CLASS, paramLayouts.length);
        for (int i = 0; i < paramLayouts.length; i++) {
            Array.set(typed, i, paramLayouts[i]);
        }
        Object fd = M_FD_OF_VOID.invoke(null, typed);
        Object opts = Array.newInstance(LINKER_OPTION_ARRAY_CLASS.getComponentType(), 0);
        return (MethodHandle) M_DOWNCALL.invoke(NATIVE_LINKER, addr, fd, opts);
    }

    public static MethodHandle downcallFrom(Object lookup, String name, Object retLayout, Object... paramLayouts)
            throws Throwable {
        Object addr = findSymbol(lookup, name).orElseThrow(() -> new UnsatisfiedLinkError(name));
        return downcall(addr, retLayout, paramLayouts);
    }

    public static MethodHandle downcallVoidFrom(Object lookup, String name, Object... paramLayouts)
            throws Throwable {
        Object addr = findSymbol(lookup, name).orElseThrow(() -> new UnsatisfiedLinkError(name));
        return downcallVoid(addr, paramLayouts);
    }

    public static long address(Object seg) throws Throwable {
        if (seg == null) {
            return 0L;
        }
        return (long) M_SEG_ADDRESS.invoke(seg);
    }

    public static boolean isNull(Object seg) {
        if (seg == null) {
            return true;
        }
        try {
            return address(seg) == 0L;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static Object reinterpret(Object seg, long byteSize) throws Throwable {
        return M_SEG_REINTERPRET.invoke(seg, byteSize);
    }

    public static void fill(Object seg, byte value) throws Throwable {
        M_SEG_FILL.invoke(seg, value);
    }

    public static byte[] toByteArray(Object seg) throws Throwable {
        return (byte[]) M_SEG_TO_BYTE_ARRAY.invoke(seg, JAVA_BYTE);
    }

    public static void copyBytesToSegment(byte[] src, int srcOff, Object dstSeg, long dstOff, int len) throws Throwable {
        M_SEG_COPY_BYTES.invoke(null, src, srcOff, dstSeg, JAVA_BYTE, dstOff, len);
    }

    public static void copySegmentToInts(Object srcSeg, long srcOff, int[] dst, int dstOff, int count) throws Throwable {
        M_SEG_COPY_TO_INTS.invoke(null, srcSeg, JAVA_INT, srcOff, dst, dstOff, count);
    }

    public static int getInt(Object seg, long offset) throws Throwable {
        return (int) M_SEG_GET_INT.invoke(seg, JAVA_INT, offset);
    }

    public static void setInt(Object seg, long offset, int value) throws Throwable {
        M_SEG_SET_INT.invoke(seg, JAVA_INT, offset, value);
    }

    public static long getLong(Object seg, long offset) throws Throwable {
        return (long) M_SEG_GET_LONG.invoke(seg, JAVA_LONG, offset);
    }

    public static void setShort(Object seg, long offset, short value) throws Throwable {
        M_SEG_SET_SHORT.invoke(seg, JAVA_SHORT, offset, value);
    }

    public static void setByte(Object seg, long offset, byte value) throws Throwable {
        M_SEG_SET_BYTE.invoke(seg, JAVA_BYTE, offset, value);
    }

    public static Object getAddress(Object seg, long offset) throws Throwable {
        return M_SEG_GET_ADDR.invoke(seg, ADDRESS, offset);
    }

    public static void setAddress(Object seg, long offset, Object value) throws Throwable {
        M_SEG_SET_ADDR.invoke(seg, ADDRESS, offset, value);
    }
}
