package com.dieukhientuxa.maychu;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.DirectColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Locale;

/**
 * Bộ chụp màn hình 3 tầng tốc độ cao cho Windows 10/11 (thuần JDK 22 FFM, không cần DLL ngoài):
 * 1. DXGI Desktop Duplication (d3d11.dll + dxgi.dll): đọc trực tiếp GPU framebuffer (~8–12 ms ở 1080p,
 *    tối ưu cho 45–60 FPS, trả về khung hình sạch cached tức thì khi màn hình đứng yên).
 * 2. Windows GDI BitBlt / StretchBlt (gdi32.dll + user32.dll): dự phòng tốc độ cao (~28–37 ms) khi UAC,
 *    màn hình khóa, GPU bận hoặc vùng chụp trải nhiều màn hình.
 * 3. java.awt.Robot.createScreenCapture: dự phòng đa nền tảng (Linux/macOS hoặc trường hợp đặc biệt).
 *
 * Tất cả đều tôn trọng WDA_EXCLUDEFROMCAPTURE của ManChanRiengTu & chống gương lồng trên Windows 10 2004+/11.
 */
public final class BoChupManHinhNhanh {

    private static final int SRCCOPY = 0x00CC0020;
    private static final int BI_RGB = 0;
    private static final int DIB_RGB_COLORS = 0;
    private static final int[] RGB_MASKS = {0x00FF0000, 0x0000FF00, 0x000000FF};
    private static final DirectColorModel RGB_COLOR_MODEL =
            new DirectColorModel(24, 0x00FF0000, 0x0000FF00, 0x000000FF);

    private static final int D3D_DRIVER_TYPE_HARDWARE = 1;
    private static final int D3D11_SDK_VERSION = 7;
    private static final int D3D11_USAGE_STAGING = 3;
    private static final int D3D11_CPU_ACCESS_READ = 0x20000;
    private static final int D3D11_MAP_READ = 1;
    private static final int DXGI_ERROR_WAIT_TIMEOUT = 0x887A0027;
    private static final int DXGI_ERROR_NOT_FOUND = 0x887A0002;
    private static final int DXGI_ERROR_ACCESS_LOST = 0x887A0026;
    private static final int DXGI_ERROR_DEVICE_REMOVED = 0x887A0005;
    private static final int DXGI_ERROR_DEVICE_RESET = 0x887A0007;
    private static final long DXGI_RETRY_COOLDOWN_NS = 1_500_000_000L;

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final boolean DXGI_ENABLED = WINDOWS
            && !"false".equalsIgnoreCase(System.getProperty("dieukhientuxa.capture.dxgi", "true"));

    private final Robot fallbackRobot;
    private final Linker linker = Linker.nativeLinker();

    // --- Tầng 1: DXGI Desktop Duplication ---
    private Arena dxgiArena;
    private MemorySegment d3dDevice = MemorySegment.NULL;
    private MemorySegment d3dContext = MemorySegment.NULL;
    private MemorySegment dxgiDupl = MemorySegment.NULL;
    private MemorySegment dxgiStaging = MemorySegment.NULL;
    private MemorySegment dxgiIidTex2d = MemorySegment.NULL;
    private MemorySegment dxgiFrameInfo = MemorySegment.NULL;
    private MemorySegment dxgiMapped = MemorySegment.NULL;
    private MemorySegment dxgiOutPtr = MemorySegment.NULL;
    private MemorySegment dxgiTexPtr = MemorySegment.NULL;
    private MethodHandle dxgiAcquireNextFrame;
    private MethodHandle dxgiReleaseFrame;
    private MethodHandle dxgiCopyResource;
    private MethodHandle dxgiMap;
    private MethodHandle dxgiUnmap;
    private MethodHandle dxgiResQueryInterface;
    private MethodHandle dxgiResRelease;

    private boolean dxgiReady = false;
    private boolean dxgiPermanentlyDisabled = false;
    private long dxgiNextRetryNs = 0L;
    private int dxgiOutputLeft = 0;
    private int dxgiOutputTop = 0;
    private int dxgiOutputW = 0;
    private int dxgiOutputH = 0;
    private int dxgiOutputIndex = -1;
    private boolean dxgiHasFirstFrame = false;
    private int[] dxgiNativePixels;
    private int[] dxgiCleanScaledPixels;
    private int lastScaleSrcW = -1;
    private int lastScaleSrcH = -1;
    private int lastScaleOutW = -1;
    private int lastScaleOutH = -1;
    private int lastScaleSrcX = -1;
    private int lastScaleSrcY = -1;
    private int[] scaleMapX;
    private int[] scaleMapY;

    // --- Tầng 2: Windows GDI ---
    private Arena gdiArena;
    private MethodHandle releaseDC;
    private MethodHandle createDIBSection;
    private MethodHandle selectObject;
    private MethodHandle bitBlt;
    private MethodHandle stretchBlt;
    private MethodHandle setStretchBltMode;
    private MethodHandle deleteObject;
    private MethodHandle deleteDC;

    private MemorySegment screenDC = MemorySegment.NULL;
    private MemorySegment memDC = MemorySegment.NULL;
    private MemorySegment hBmp = MemorySegment.NULL;
    private MemorySegment oldBmp = MemorySegment.NULL;
    private MemorySegment dibBits = MemorySegment.NULL;
    private boolean gdiInitialized = false;
    private boolean gdiFailed = false;

    // --- Bộ đệm ảnh tái sử dụng dùng chung cho cả DXGI & GDI ---
    private int bufW = -1;
    private int bufH = -1;
    private int[] pixelArray;
    private BufferedImage reusableImage;
    private String activeBackend = "robot";

    public BoChupManHinhNhanh(Robot fallbackRobot) {
        this.fallbackRobot = fallbackRobot;
    }

    /**
     * Tên backend đang hoạt động thực tế ("dxgi", "gdi", hoặc "robot") phục vụ chẩn đoán/benchmark.
     */
    public synchronized String getActiveBackend() {
        return activeBackend;
    }

    /**
     * Chụp vùng màn hình logic (logicalRect theo tọa độ Swing/Robot) và trả về BufferedImage TYPE_INT_RGB.
     * Lưu ý: ảnh trả về luôn là bản sạch (chưa vẽ đè con trỏ trước đó) và tái sử dụng backing int[] để giảm GC.
     */
    public synchronized BufferedImage capture(Rectangle logicalRect) {
        if (logicalRect == null || logicalRect.width <= 0 || logicalRect.height <= 0) {
            return null;
        }
        int outW = Math.max(64, logicalRect.width);
        int outH = Math.max(64, logicalRect.height);
        double[] scale = resolveScale(logicalRect);
        int srcX = (int) Math.round(logicalRect.x * scale[0]);
        int srcY = (int) Math.round(logicalRect.y * scale[1]);
        int srcW = Math.max(1, (int) Math.round(logicalRect.width * scale[0]));
        int srcH = Math.max(1, (int) Math.round(logicalRect.height * scale[1]));

        // Tầng 1: DXGI Desktop Duplication (nhanh nhất, đọc thẳng từ GPU)
        if (DXGI_ENABLED && !dxgiPermanentlyDisabled) {
            BufferedImage dxgiImg = tryCaptureDxgi(srcX, srcY, srcW, srcH, outW, outH);
            if (dxgiImg != null) {
                activeBackend = "dxgi";
                return dxgiImg;
            }
        }

        // Tầng 2: Windows GDI BitBlt / StretchBlt
        if (WINDOWS && !gdiFailed) {
            BufferedImage gdiImg = tryCaptureGdi(srcX, srcY, srcW, srcH, outW, outH);
            if (gdiImg != null) {
                activeBackend = "gdi";
                return gdiImg;
            }
        }

        // Tầng 3: java.awt.Robot fallback
        activeBackend = "robot";
        return fallbackRobot.createScreenCapture(logicalRect);
    }

    /**
     * Trả về trực tiếp mảng int[] backing của ảnh tái sử dụng nếu đến từ DXGI/GDI fast path.
     */
    public synchronized int[] getLastPixelArray(BufferedImage img) {
        if (img == reusableImage && pixelArray != null) {
            return pixelArray;
        }
        if (img != null
                && (img.getType() == BufferedImage.TYPE_INT_RGB
                || img.getType() == BufferedImage.TYPE_INT_ARGB
                || img.getType() == BufferedImage.TYPE_INT_ARGB_PRE)
                && img.getRaster().getDataBuffer() instanceof DataBufferInt dbi) {
            return dbi.getData();
        }
        return null;
    }

    private BufferedImage tryCaptureDxgi(int srcX, int srcY, int srcW, int srcH, int outW, int outH) {
        try {
            long nowNs = System.nanoTime();
            int centerX = srcX + srcW / 2;
            int centerY = srcY + srcH / 2;

            if (!dxgiReady) {
                if (nowNs < dxgiNextRetryNs) {
                    return null;
                }
                if (!initDxgi(centerX, centerY)) {
                    dxgiNextRetryNs = nowNs + DXGI_RETRY_COOLDOWN_NS;
                    releaseDxgi();
                    return null;
                }
            }

            // Nếu vùng chụp không nằm gọn trong output hiện tại (VD: kéo sang màn hình khác), dùng GDI cho chính xác
            if (srcX < dxgiOutputLeft
                    || srcY < dxgiOutputTop
                    || (srcX + srcW) > (dxgiOutputLeft + dxgiOutputW)
                    || (srcY + srcH) > (dxgiOutputTop + dxgiOutputH)) {
                return null;
            }

            ensureReusableImage(outW, outH);
            boolean geomChanged = (srcX != lastScaleSrcX || srcY != lastScaleSrcY
                    || srcW != lastScaleSrcW || srcH != lastScaleSrcH
                    || outW != lastScaleOutW || outH != lastScaleOutH);

            int relSrcX = srcX - dxgiOutputLeft;
            int relSrcY = srcY - dxgiOutputTop;

            // Timeout 0ms = non-blocking: lấy ngay khung mới nhất nếu GPU vừa trình diễn, không chờ stall vòng lặp
            int hr = (int) dxgiAcquireNextFrame.invokeExact(dxgiDupl, 0, dxgiFrameInfo, dxgiOutPtr);
            if (hr == DXGI_ERROR_WAIT_TIMEOUT) {
                if (!dxgiHasFirstFrame) {
                    // Khung đầu tiên chưa có trên DXGI -> để GDI/Robot cung cấp tức thì
                    return null;
                }
                if (geomChanged || dxgiCleanScaledPixels == null) {
                    copyOrScaleFromNative(relSrcX, relSrcY, srcW, srcH, outW, outH);
                } else {
                    System.arraycopy(dxgiCleanScaledPixels, 0, pixelArray, 0, pixelArray.length);
                }
                return reusableImage;
            }

            if (hr == DXGI_ERROR_ACCESS_LOST || hr == DXGI_ERROR_DEVICE_REMOVED || hr == DXGI_ERROR_DEVICE_RESET) {
                dxgiNextRetryNs = nowNs + DXGI_RETRY_COOLDOWN_NS;
                releaseDxgi();
                return null;
            }

            if (hr != 0) {
                dxgiNextRetryNs = nowNs + DXGI_RETRY_COOLDOWN_NS;
                releaseDxgi();
                return null;
            }

            MemorySegment resource = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);
            boolean copiedNewPixels = false;
            try {
                long lastPresentTime = dxgiFrameInfo.get(ValueLayout.JAVA_LONG, 0);
                // Khi chỉ di chuyển chuột, LastPresentTime == 0 -> không cần GPU CopyResource tốn băng thông
                if (lastPresentTime != 0L || !dxgiHasFirstFrame) {
                    if (dxgiResQueryInterface == null) {
                        dxgiResQueryInterface = linker.downcallHandle(vfn(resource, 0),
                                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                        dxgiResRelease = linker.downcallHandle(vfn(resource, 2),
                                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                    }
                    int qhr = (int) dxgiResQueryInterface.invokeExact(resource, dxgiIidTex2d, dxgiTexPtr);
                    if (qhr == 0) {
                        MemorySegment srcTex = dxgiTexPtr.get(ValueLayout.ADDRESS, 0);
                        try {
                            dxgiCopyResource.invokeExact(d3dContext, dxgiStaging, srcTex);
                            int mhr = (int) dxgiMap.invokeExact(
                                    d3dContext, dxgiStaging, 0, D3D11_MAP_READ, 0, dxgiMapped);
                            if (mhr == 0) {
                                try {
                                    int rowPitch = dxgiMapped.get(ValueLayout.JAVA_INT, 8);
                                    int expectedLen = dxgiOutputW * dxgiOutputH;
                                    if (dxgiNativePixels == null || dxgiNativePixels.length != expectedLen) {
                                        dxgiNativePixels = new int[expectedLen];
                                    }
                                    MemorySegment pData = dxgiMapped.get(ValueLayout.ADDRESS, 0)
                                            .reinterpret((long) rowPitch * dxgiOutputH);
                                    if (rowPitch == dxgiOutputW * 4) {
                                        MemorySegment.copy(pData, ValueLayout.JAVA_INT, 0,
                                                dxgiNativePixels, 0, expectedLen);
                                    } else {
                                        for (int y = 0; y < dxgiOutputH; y++) {
                                            MemorySegment.copy(pData, ValueLayout.JAVA_INT,
                                                    (long) y * rowPitch, dxgiNativePixels,
                                                    y * dxgiOutputW, dxgiOutputW);
                                        }
                                    }
                                    copiedNewPixels = true;
                                    dxgiHasFirstFrame = true;
                                } finally {
                                    dxgiUnmap.invokeExact(d3dContext, dxgiStaging, 0);
                                }
                            }
                        } finally {
                            releaseCom(srcTex);
                        }
                    }
                }
            } finally {
                if (resource.address() != 0L) {
                    if (dxgiResRelease != null) {
                        int ignored = (int) dxgiResRelease.invokeExact(resource);
                    } else {
                        releaseCom(resource);
                    }
                }
                int ignored = (int) dxgiReleaseFrame.invokeExact(dxgiDupl);
            }

            if (!dxgiHasFirstFrame) {
                return null;
            }
            if (copiedNewPixels || geomChanged || dxgiCleanScaledPixels == null) {
                copyOrScaleFromNative(relSrcX, relSrcY, srcW, srcH, outW, outH);
            } else {
                System.arraycopy(dxgiCleanScaledPixels, 0, pixelArray, 0, pixelArray.length);
            }
            return reusableImage;
        } catch (Throwable ignored) {
            dxgiNextRetryNs = System.nanoTime() + DXGI_RETRY_COOLDOWN_NS;
            releaseDxgi();
            return null;
        }
    }

    private void copyOrScaleFromNative(int relSrcX, int relSrcY, int srcW, int srcH, int outW, int outH) {
        if (dxgiCleanScaledPixels == null || dxgiCleanScaledPixels.length != outW * outH) {
            dxgiCleanScaledPixels = new int[outW * outH];
        }
        if (relSrcX == 0 && relSrcY == 0 && srcW == outW && srcH == outH
                && srcW == dxgiOutputW && srcH == dxgiOutputH) {
            System.arraycopy(dxgiNativePixels, 0, dxgiCleanScaledPixels, 0, outW * outH);
        } else if (srcW == outW && srcH == outH) {
            for (int y = 0; y < outH; y++) {
                System.arraycopy(dxgiNativePixels, (relSrcY + y) * dxgiOutputW + relSrcX,
                        dxgiCleanScaledPixels, y * outW, outW);
            }
        } else {
            ensureScaleTables(relSrcX, relSrcY, srcW, srcH, outW, outH);
            // Downscale nhanh bằng bảng tra cố định (giữ nét chữ HiDPI 125%/150% và chỉ tốn ~0.8 ms)
            int[] nat = dxgiNativePixels;
            int[] dst = dxgiCleanScaledPixels;
            int natW = dxgiOutputW;
            int[] mx = scaleMapX;
            int[] my = scaleMapY;
            for (int y = 0; y < outH; y++) {
                int rowNat = my[y] * natW;
                int rowDst = y * outW;
                for (int x = 0; x < outW; x++) {
                    dst[rowDst + x] = nat[rowNat + mx[x]];
                }
            }
        }
        lastScaleSrcX = dxgiOutputLeft + relSrcX;
        lastScaleSrcY = dxgiOutputTop + relSrcY;
        lastScaleSrcW = srcW;
        lastScaleSrcH = srcH;
        lastScaleOutW = outW;
        lastScaleOutH = outH;
        System.arraycopy(dxgiCleanScaledPixels, 0, pixelArray, 0, outW * outH);
    }

    private void ensureScaleTables(int relSrcX, int relSrcY, int srcW, int srcH, int outW, int outH) {
        if (scaleMapX == null || scaleMapX.length != outW
                || lastScaleSrcW != srcW || lastScaleSrcX != (dxgiOutputLeft + relSrcX)) {
            scaleMapX = new int[outW];
            for (int x = 0; x < outW; x++) {
                int sx = relSrcX + (int) (((long) x * srcW) / outW);
                scaleMapX[x] = Math.min(dxgiOutputW - 1, Math.max(0, sx));
            }
        }
        if (scaleMapY == null || scaleMapY.length != outH
                || lastScaleSrcH != srcH || lastScaleSrcY != (dxgiOutputTop + relSrcY)) {
            scaleMapY = new int[outH];
            for (int y = 0; y < outH; y++) {
                int sy = relSrcY + (int) (((long) y * srcH) / outH);
                scaleMapY[y] = Math.min(dxgiOutputH - 1, Math.max(0, sy));
            }
        }
    }

    private boolean initDxgi(int targetCenterX, int targetCenterY) throws Throwable {
        dxgiArena = Arena.ofShared();
        SymbolLookup d3d11Lib = SymbolLookup.libraryLookup("d3d11", dxgiArena);
        MethodHandle createDevice = linker.downcallHandle(
                d3d11Lib.find("D3D11CreateDevice").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

        MemorySegment ppDev = dxgiArena.allocate(ValueLayout.ADDRESS);
        MemorySegment pFeat = dxgiArena.allocate(ValueLayout.JAVA_INT);
        MemorySegment ppCtx = dxgiArena.allocate(ValueLayout.ADDRESS);
        int hr = (int) createDevice.invokeExact(
                MemorySegment.NULL, D3D_DRIVER_TYPE_HARDWARE, MemorySegment.NULL, 0,
                MemorySegment.NULL, 0, D3D11_SDK_VERSION,
                ppDev, pFeat, ppCtx);
        if (hr != 0) {
            return false;
        }
        d3dDevice = ppDev.get(ValueLayout.ADDRESS, 0);
        d3dContext = ppCtx.get(ValueLayout.ADDRESS, 0);

        MemorySegment iidDxgiDev = makeGuid(dxgiArena,
                0x54ec77fa, (short) 0x1377, (short) 0x44e6,
                0x8c, 0x32, 0x88, 0xfd, 0x5f, 0x44, 0xc8, 0x4c);
        MemorySegment iidAdapter = makeGuid(dxgiArena,
                0x2411e7e1, (short) 0x12ac, (short) 0x4ccf,
                0xbd, 0x14, 0x97, 0x98, 0xe8, 0x53, 0x4d, 0xc0);
        MemorySegment iidOut1 = makeGuid(dxgiArena,
                0x00cddea8, (short) 0x939b, (short) 0x4b83,
                0xa3, 0x40, 0xa6, 0x85, 0x22, 0x66, 0x66, 0xcc);
        dxgiIidTex2d = makeGuid(dxgiArena,
                0x6f15aaf2, (short) 0xd208, (short) 0x4e89,
                0x9a, 0xb4, 0x48, 0x95, 0x35, 0xd3, 0x4f, 0x9c);

        dxgiOutPtr = dxgiArena.allocate(ValueLayout.ADDRESS);
        dxgiTexPtr = dxgiArena.allocate(ValueLayout.ADDRESS);
        dxgiFrameInfo = dxgiArena.allocate(64);
        dxgiMapped = dxgiArena.allocate(24);

        MemorySegment dxgiDev = MemorySegment.NULL;
        MemorySegment adapter = MemorySegment.NULL;
        MemorySegment selectedOut = MemorySegment.NULL;
        MemorySegment out1 = MemorySegment.NULL;
        try {
            if (queryInterface(d3dDevice, iidDxgiDev, dxgiOutPtr) != 0) {
                return false;
            }
            dxgiDev = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);

            MethodHandle getParent = linker.downcallHandle(vfn(dxgiDev, 6),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            if ((int) getParent.invokeExact(dxgiDev, iidAdapter, dxgiOutPtr) != 0) {
                return false;
            }
            adapter = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);

            MethodHandle enumOutputs = linker.downcallHandle(vfn(adapter, 7),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MemorySegment outDesc = dxgiArena.allocate(96);
            MemorySegment firstOut = MemorySegment.NULL;
            int firstLeft = 0, firstTop = 0, firstRight = 0, firstBottom = 0;

            for (int i = 0; i < 8; i++) {
                int ehr = (int) enumOutputs.invokeExact(adapter, i, dxgiOutPtr);
                if (ehr == DXGI_ERROR_NOT_FOUND || ehr != 0) {
                    break;
                }
                MemorySegment cand = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);
                MethodHandle getOutDesc = linker.downcallHandle(vfn(cand, 7),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                if ((int) getOutDesc.invokeExact(cand, outDesc) == 0) {
                    int left = outDesc.get(ValueLayout.JAVA_INT, 64);
                    int top = outDesc.get(ValueLayout.JAVA_INT, 68);
                    int right = outDesc.get(ValueLayout.JAVA_INT, 72);
                    int bottom = outDesc.get(ValueLayout.JAVA_INT, 76);
                    if (firstOut.address() == 0L) {
                        firstOut = cand;
                        firstLeft = left;
                        firstTop = top;
                        firstRight = right;
                        firstBottom = bottom;
                        dxgiOutputIndex = 0;
                    }
                    if (targetCenterX >= left && targetCenterX < right
                            && targetCenterY >= top && targetCenterY < bottom) {
                        if (selectedOut.address() != 0L && selectedOut.address() != firstOut.address()) {
                            releaseCom(selectedOut);
                        }
                        selectedOut = cand;
                        dxgiOutputLeft = left;
                        dxgiOutputTop = top;
                        dxgiOutputIndex = i;
                        if (cand.address() != firstOut.address()) {
                            releaseCom(firstOut);
                            firstOut = MemorySegment.NULL;
                        }
                        break;
                    }
                    if (cand.address() != firstOut.address()) {
                        releaseCom(cand);
                    }
                } else {
                    releaseCom(cand);
                }
            }
            if (selectedOut.address() == 0L) {
                selectedOut = firstOut;
                dxgiOutputLeft = firstLeft;
                dxgiOutputTop = firstTop;
            }
            if (selectedOut.address() == 0L) {
                return false;
            }

            if (queryInterface(selectedOut, iidOut1, dxgiOutPtr) != 0) {
                return false;
            }
            out1 = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);

            MethodHandle dupOutput = linker.downcallHandle(vfn(out1, 22),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            hr = (int) dupOutput.invokeExact(out1, d3dDevice, dxgiOutPtr);
            if (hr != 0) {
                return false;
            }
            dxgiDupl = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);

            MemorySegment outduplDesc = dxgiArena.allocate(48);
            MethodHandle getDuplDesc = linker.downcallHandle(vfn(dxgiDupl, 7),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            getDuplDesc.invokeExact(dxgiDupl, outduplDesc);
            int width = outduplDesc.get(ValueLayout.JAVA_INT, 0);
            int height = outduplDesc.get(ValueLayout.JAVA_INT, 4);
            int format = outduplDesc.get(ValueLayout.JAVA_INT, 16);
            // Hỗ trợ chuẩn DXGI_FORMAT_B8G8R8A8_UNORM (87) khớp trực tiếp DirectColorModel 24-bit RGB
            if (width <= 0 || height <= 0 || format != 87) {
                return false;
            }
            dxgiOutputW = width;
            dxgiOutputH = height;

            MemorySegment texDesc = dxgiArena.allocate(44);
            texDesc.set(ValueLayout.JAVA_INT, 0, width);
            texDesc.set(ValueLayout.JAVA_INT, 4, height);
            texDesc.set(ValueLayout.JAVA_INT, 8, 1);
            texDesc.set(ValueLayout.JAVA_INT, 12, 1);
            texDesc.set(ValueLayout.JAVA_INT, 16, format);
            texDesc.set(ValueLayout.JAVA_INT, 20, 1);
            texDesc.set(ValueLayout.JAVA_INT, 24, 0);
            texDesc.set(ValueLayout.JAVA_INT, 28, D3D11_USAGE_STAGING);
            texDesc.set(ValueLayout.JAVA_INT, 32, 0);
            texDesc.set(ValueLayout.JAVA_INT, 36, D3D11_CPU_ACCESS_READ);
            texDesc.set(ValueLayout.JAVA_INT, 40, 0);

            MethodHandle createTex2D = linker.downcallHandle(vfn(d3dDevice, 5),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            if ((int) createTex2D.invokeExact(d3dDevice, texDesc, MemorySegment.NULL, dxgiOutPtr) != 0) {
                return false;
            }
            dxgiStaging = dxgiOutPtr.get(ValueLayout.ADDRESS, 0);

            dxgiAcquireNextFrame = linker.downcallHandle(vfn(dxgiDupl, 8),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            dxgiReleaseFrame = linker.downcallHandle(vfn(dxgiDupl, 14),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            dxgiCopyResource = linker.downcallHandle(vfn(d3dContext, 47),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            dxgiMap = linker.downcallHandle(vfn(d3dContext, 14),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            dxgiUnmap = linker.downcallHandle(vfn(d3dContext, 15),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

            dxgiHasFirstFrame = false;
            dxgiReady = true;
            return true;
        } finally {
            releaseCom(out1);
            releaseCom(selectedOut);
            releaseCom(adapter);
            releaseCom(dxgiDev);
        }
    }

    private BufferedImage tryCaptureGdi(int srcX, int srcY, int srcW, int srcH, int outW, int outH) {
        try {
            if (!gdiInitialized) {
                initGdi();
            }
            ensureDibBuffer(outW, outH);
            int ok;
            if (srcW == outW && srcH == outH) {
                ok = (int) bitBlt.invokeExact(memDC, 0, 0, outW, outH, screenDC, srcX, srcY, SRCCOPY);
            } else {
                ok = (int) stretchBlt.invokeExact(memDC, 0, 0, outW, outH, screenDC, srcX, srcY, srcW, srcH, SRCCOPY);
            }
            if (ok != 0) {
                MemorySegment.copy(dibBits, ValueLayout.JAVA_INT, 0, pixelArray, 0, pixelArray.length);
                return reusableImage;
            }
        } catch (Throwable ignored) {
            gdiFailed = true;
            releaseGdi();
        }
        return null;
    }

    private void initGdi() throws Throwable {
        gdiArena = Arena.ofShared();
        SymbolLookup user32 = SymbolLookup.libraryLookup("user32", gdiArena);
        SymbolLookup gdi32 = SymbolLookup.libraryLookup("gdi32", gdiArena);

        MethodHandle getDC = linker.downcallHandle(user32.find("GetDC").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        releaseDC = linker.downcallHandle(user32.find("ReleaseDC").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle createCompatibleDC = linker.downcallHandle(gdi32.find("CreateCompatibleDC").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        createDIBSection = linker.downcallHandle(gdi32.find("CreateDIBSection").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        selectObject = linker.downcallHandle(gdi32.find("SelectObject").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        bitBlt = linker.downcallHandle(gdi32.find("BitBlt").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        stretchBlt = linker.downcallHandle(gdi32.find("StretchBlt").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT));
        setStretchBltMode = linker.downcallHandle(gdi32.find("SetStretchBltMode").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        deleteObject = linker.downcallHandle(gdi32.find("DeleteObject").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        deleteDC = linker.downcallHandle(gdi32.find("DeleteDC").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

        screenDC = (MemorySegment) getDC.invokeExact(MemorySegment.NULL);
        if (screenDC.address() == 0L) {
            throw new IllegalStateException("GetDC(NULL) returned NULL");
        }
        memDC = (MemorySegment) createCompatibleDC.invokeExact(screenDC);
        if (memDC.address() == 0L) {
            throw new IllegalStateException("CreateCompatibleDC returned NULL");
        }
        int ignoredMode = (int) setStretchBltMode.invokeExact(memDC, 3);
        gdiInitialized = true;
    }

    private void ensureReusableImage(int width, int height) {
        if (width == bufW && height == bufH && reusableImage != null && pixelArray != null) {
            return;
        }
        bufW = width;
        bufH = height;
        pixelArray = new int[width * height];
        DataBufferInt buffer = new DataBufferInt(pixelArray, pixelArray.length);
        WritableRaster raster = Raster.createPackedRaster(buffer, width, height, width, RGB_MASKS, null);
        reusableImage = new BufferedImage(RGB_COLOR_MODEL, raster, false, null);
        dxgiCleanScaledPixels = null;
        lastScaleOutW = -1;
        lastScaleOutH = -1;
    }

    private void ensureDibBuffer(int width, int height) throws Throwable {
        if (width == bufW && height == bufH && hBmp.address() != 0L && reusableImage != null) {
            return;
        }
        releaseBitmap();

        MemorySegment bmi = gdiArena.allocate(40);
        bmi.set(ValueLayout.JAVA_INT, 0, 40);
        bmi.set(ValueLayout.JAVA_INT, 4, width);
        bmi.set(ValueLayout.JAVA_INT, 8, -height);
        bmi.set(ValueLayout.JAVA_SHORT, 12, (short) 1);
        bmi.set(ValueLayout.JAVA_SHORT, 14, (short) 32);
        bmi.set(ValueLayout.JAVA_INT, 16, BI_RGB);

        MemorySegment ppBits = gdiArena.allocate(ValueLayout.ADDRESS);
        MemorySegment bmp = (MemorySegment) createDIBSection.invokeExact(
                memDC, bmi, DIB_RGB_COLORS, ppBits, MemorySegment.NULL, 0);
        if (bmp.address() == 0L) {
            throw new IllegalStateException("CreateDIBSection returned NULL");
        }
        hBmp = bmp;
        oldBmp = (MemorySegment) selectObject.invokeExact(memDC, hBmp);
        dibBits = ppBits.get(ValueLayout.ADDRESS, 0).reinterpret((long) width * height * 4L);

        ensureReusableImage(width, height);
    }

    private static double[] resolveScale(Rectangle logicalRect) {
        try {
            int cx = logicalRect.x + logicalRect.width / 2;
            int cy = logicalRect.y + logicalRect.height / 2;
            GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
            for (GraphicsDevice gd : ge.getScreenDevices()) {
                GraphicsConfiguration gc = gd.getDefaultConfiguration();
                if (gc.getBounds().contains(cx, cy)) {
                    AffineTransform tx = gc.getDefaultTransform();
                    return new double[]{tx.getScaleX(), tx.getScaleY()};
                }
            }
            AffineTransform def = ge.getDefaultScreenDevice().getDefaultConfiguration().getDefaultTransform();
            return new double[]{def.getScaleX(), def.getScaleY()};
        } catch (Exception ignored) {
            return new double[]{1.0, 1.0};
        }
    }

    private MemorySegment vfn(MemorySegment comObj, int index) {
        MemorySegment vtbl = comObj.reinterpret(8).get(ValueLayout.ADDRESS, 0).reinterpret((index + 1L) * 8L);
        return vtbl.get(ValueLayout.ADDRESS, index * 8L);
    }

    private int queryInterface(MemorySegment obj, MemorySegment iid, MemorySegment ppOut) throws Throwable {
        MethodHandle mh = linker.downcallHandle(vfn(obj, 0),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        return (int) mh.invokeExact(obj, iid, ppOut);
    }

    private void releaseCom(MemorySegment obj) {
        if (obj == null || obj.address() == 0L) {
            return;
        }
        try {
            MethodHandle mh = linker.downcallHandle(vfn(obj, 2),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            int ignored = (int) mh.invokeExact(obj);
        } catch (Throwable ignored) {
        }
    }

    private static MemorySegment makeGuid(
            Arena arena, int d1, short d2, short d3,
            int b0, int b1, int b2, int b3, int b4, int b5, int b6, int b7) {
        MemorySegment g = arena.allocate(16);
        g.set(ValueLayout.JAVA_INT, 0, d1);
        g.set(ValueLayout.JAVA_SHORT, 4, d2);
        g.set(ValueLayout.JAVA_SHORT, 6, d3);
        g.set(ValueLayout.JAVA_BYTE, 8, (byte) b0);
        g.set(ValueLayout.JAVA_BYTE, 9, (byte) b1);
        g.set(ValueLayout.JAVA_BYTE, 10, (byte) b2);
        g.set(ValueLayout.JAVA_BYTE, 11, (byte) b3);
        g.set(ValueLayout.JAVA_BYTE, 12, (byte) b4);
        g.set(ValueLayout.JAVA_BYTE, 13, (byte) b5);
        g.set(ValueLayout.JAVA_BYTE, 14, (byte) b6);
        g.set(ValueLayout.JAVA_BYTE, 15, (byte) b7);
        return g;
    }

    private void releaseDxgi() {
        dxgiReady = false;
        dxgiHasFirstFrame = false;
        dxgiAcquireNextFrame = null;
        dxgiReleaseFrame = null;
        dxgiCopyResource = null;
        dxgiMap = null;
        dxgiUnmap = null;
        dxgiResQueryInterface = null;
        dxgiResRelease = null;
        releaseCom(dxgiStaging);
        dxgiStaging = MemorySegment.NULL;
        releaseCom(dxgiDupl);
        dxgiDupl = MemorySegment.NULL;
        releaseCom(d3dContext);
        d3dContext = MemorySegment.NULL;
        releaseCom(d3dDevice);
        d3dDevice = MemorySegment.NULL;
        if (dxgiArena != null) {
            try {
                dxgiArena.close();
            } catch (Throwable ignored) {
            }
            dxgiArena = null;
        }
        dxgiIidTex2d = MemorySegment.NULL;
        dxgiFrameInfo = MemorySegment.NULL;
        dxgiMapped = MemorySegment.NULL;
        dxgiOutPtr = MemorySegment.NULL;
        dxgiTexPtr = MemorySegment.NULL;
        dxgiNativePixels = null;
        dxgiCleanScaledPixels = null;
        dxgiOutputIndex = -1;
    }

    private void releaseBitmap() {
        try {
            if (oldBmp.address() != 0L && memDC.address() != 0L && selectObject != null) {
                MemorySegment ignored = (MemorySegment) selectObject.invokeExact(memDC, oldBmp);
                oldBmp = MemorySegment.NULL;
            }
            if (hBmp.address() != 0L && deleteObject != null) {
                int ignored = (int) deleteObject.invokeExact(hBmp);
                hBmp = MemorySegment.NULL;
            }
        } catch (Throwable ignored) {
        }
        dibBits = MemorySegment.NULL;
        bufW = -1;
        bufH = -1;
        reusableImage = null;
        pixelArray = null;
    }

    private void releaseGdi() {
        releaseBitmap();
        try {
            if (memDC.address() != 0L && deleteDC != null) {
                int ignored = (int) deleteDC.invokeExact(memDC);
                memDC = MemorySegment.NULL;
            }
            if (screenDC.address() != 0L && releaseDC != null) {
                int ignored = (int) releaseDC.invokeExact(MemorySegment.NULL, screenDC);
                screenDC = MemorySegment.NULL;
            }
        } catch (Throwable ignored) {
        }
        if (gdiArena != null) {
            try {
                gdiArena.close();
            } catch (Throwable ignored) {
            }
            gdiArena = null;
        }
        gdiInitialized = false;
    }

    public synchronized void close() {
        releaseDxgi();
        releaseGdi();
    }
}
