package com.dieukhientuxa.maychu;

import com.dieukhientuxa.tienich.CauNoiNativeFfm;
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
import java.lang.invoke.MethodHandle;
import java.util.Locale;

/**
 * Bộ chụp màn hình 3 tầng tốc độ cao cho Windows 10/11 (tương thích JDK 21 & JDK 22+, không cần DLL ngoài):
 * 1. DXGI Desktop Duplication (d3d11.dll + dxgi.dll): đọc trực tiếp GPU framebuffer (~8–12 ms ở 1080p,
 *    tối ưu cho 60 FPS, trả về khung hình sạch cached tức thì khi màn hình đứng yên).
 * 2. Windows GDI BitBlt / StretchBlt (gdi32.dll + user32.dll): dự phòng tốc độ cao (~28–37 ms).
 * 3. java.awt.Robot.createScreenCapture: dự phòng đa nền tảng (hoặc khi JDK 21 chạy không kèm --enable-preview).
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
            && CauNoiNativeFfm.isAvailable()
            && !"false".equalsIgnoreCase(System.getProperty("dieukhientuxa.capture.dxgi", "true"));

    private final Robot fallbackRobot;

    // --- Tầng 1: DXGI Desktop Duplication ---
    private Object dxgiArena;
    private Object d3dDevice;
    private Object d3dContext;
    private Object dxgiDupl;
    private Object dxgiStaging;
    private Object dxgiIidTex2d;
    private Object dxgiFrameInfo;
    private Object dxgiMapped;
    private Object dxgiOutPtr;
    private Object dxgiTexPtr;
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
    private Object gdiArena;
    private MethodHandle releaseDC;
    private MethodHandle createDIBSection;
    private MethodHandle selectObject;
    private MethodHandle bitBlt;
    private MethodHandle stretchBlt;
    private MethodHandle setStretchBltMode;
    private MethodHandle deleteObject;
    private MethodHandle deleteDC;

    private Object screenDC;
    private Object memDC;
    private Object hBmp;
    private Object oldBmp;
    private Object dibBits;
    private boolean gdiInitialized = false;
    private boolean gdiFailed = false;

    // --- Bộ đệm ảnh tái sử dụng ---
    private int bufW = -1;
    private int bufH = -1;
    private int[] pixelArray;
    private BufferedImage reusableImage;
    private String activeBackend = "robot";

    public BoChupManHinhNhanh(Robot fallbackRobot) {
        this.fallbackRobot = fallbackRobot;
    }

    public synchronized String getActiveBackend() {
        return activeBackend;
    }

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

        if (DXGI_ENABLED && !dxgiPermanentlyDisabled) {
            BufferedImage dxgiImg = tryCaptureDxgi(srcX, srcY, srcW, srcH, outW, outH);
            if (dxgiImg != null) {
                activeBackend = "dxgi";
                return dxgiImg;
            }
        }

        if (WINDOWS && CauNoiNativeFfm.isAvailable() && !gdiFailed) {
            BufferedImage gdiImg = tryCaptureGdi(srcX, srcY, srcW, srcH, outW, outH);
            if (gdiImg != null) {
                activeBackend = "gdi";
                return gdiImg;
            }
        }

        activeBackend = "robot";
        return fallbackRobot.createScreenCapture(logicalRect);
    }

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

            int hr = (int) dxgiAcquireNextFrame.invoke(dxgiDupl, 0, dxgiFrameInfo, dxgiOutPtr);
            if (hr == DXGI_ERROR_WAIT_TIMEOUT) {
                if (!dxgiHasFirstFrame) {
                    return null;
                }
                if (geomChanged || dxgiCleanScaledPixels == null) {
                    copyOrScaleFromNative(relSrcX, relSrcY, srcW, srcH, outW, outH);
                } else {
                    System.arraycopy(dxgiCleanScaledPixels, 0, pixelArray, 0, pixelArray.length);
                }
                return reusableImage;
            }

            if (hr == DXGI_ERROR_ACCESS_LOST || hr == DXGI_ERROR_DEVICE_REMOVED || hr == DXGI_ERROR_DEVICE_RESET || hr != 0) {
                dxgiNextRetryNs = nowNs + DXGI_RETRY_COOLDOWN_NS;
                releaseDxgi();
                return null;
            }

            Object resource = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);
            boolean copiedNewPixels = false;
            try {
                long lastPresentTime = CauNoiNativeFfm.getLong(dxgiFrameInfo, 0);
                if (lastPresentTime != 0L || !dxgiHasFirstFrame) {
                    if (dxgiResQueryInterface == null) {
                        dxgiResQueryInterface = CauNoiNativeFfm.downcall(
                                vfn(resource, 0),
                                CauNoiNativeFfm.JAVA_INT,
                                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
                        dxgiResRelease = CauNoiNativeFfm.downcall(
                                vfn(resource, 2),
                                CauNoiNativeFfm.JAVA_INT,
                                CauNoiNativeFfm.ADDRESS);
                    }
                    int qhr = (int) dxgiResQueryInterface.invoke(resource, dxgiIidTex2d, dxgiTexPtr);
                    if (qhr == 0) {
                        Object srcTex = CauNoiNativeFfm.getAddress(dxgiTexPtr, 0);
                        try {
                            dxgiCopyResource.invoke(d3dContext, dxgiStaging, srcTex);
                            int mhr = (int) dxgiMap.invoke(d3dContext, dxgiStaging, 0, D3D11_MAP_READ, 0, dxgiMapped);
                            if (mhr == 0) {
                                try {
                                    int rowPitch = CauNoiNativeFfm.getInt(dxgiMapped, 8);
                                    int expectedLen = dxgiOutputW * dxgiOutputH;
                                    if (dxgiNativePixels == null || dxgiNativePixels.length != expectedLen) {
                                        dxgiNativePixels = new int[expectedLen];
                                    }
                                    Object pData = CauNoiNativeFfm.reinterpret(
                                            CauNoiNativeFfm.getAddress(dxgiMapped, 0),
                                            (long) rowPitch * dxgiOutputH);
                                    if (rowPitch == dxgiOutputW * 4) {
                                        CauNoiNativeFfm.copySegmentToInts(pData, 0L, dxgiNativePixels, 0, expectedLen);
                                    } else {
                                        for (int y = 0; y < dxgiOutputH; y++) {
                                            CauNoiNativeFfm.copySegmentToInts(
                                                    pData, (long) y * rowPitch, dxgiNativePixels, y * dxgiOutputW, dxgiOutputW);
                                        }
                                    }
                                    copiedNewPixels = true;
                                    dxgiHasFirstFrame = true;
                                } finally {
                                    dxgiUnmap.invoke(d3dContext, dxgiStaging, 0);
                                }
                            }
                        } finally {
                            releaseCom(srcTex);
                        }
                    }
                }
            } finally {
                if (!CauNoiNativeFfm.isNull(resource)) {
                    if (dxgiResRelease != null) {
                        Object ignored = dxgiResRelease.invoke(resource);
                    } else {
                        releaseCom(resource);
                    }
                }
                Object ignored = dxgiReleaseFrame.invoke(dxgiDupl);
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
        dxgiArena = CauNoiNativeFfm.openSharedArena();
        Object d3d11Lib = CauNoiNativeFfm.loadLibrary("d3d11", dxgiArena);
        MethodHandle createDevice = CauNoiNativeFfm.downcallFrom(
                d3d11Lib, "D3D11CreateDevice",
                CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);

        Object ppDev = CauNoiNativeFfm.allocateLayout(dxgiArena, CauNoiNativeFfm.ADDRESS);
        Object pFeat = CauNoiNativeFfm.allocateLayout(dxgiArena, CauNoiNativeFfm.JAVA_INT);
        Object ppCtx = CauNoiNativeFfm.allocateLayout(dxgiArena, CauNoiNativeFfm.ADDRESS);
        int hr = (int) createDevice.invoke(
                CauNoiNativeFfm.NULL_SEGMENT, D3D_DRIVER_TYPE_HARDWARE, CauNoiNativeFfm.NULL_SEGMENT, 0,
                CauNoiNativeFfm.NULL_SEGMENT, 0, D3D11_SDK_VERSION,
                ppDev, pFeat, ppCtx);
        if (hr != 0) {
            return false;
        }
        d3dDevice = CauNoiNativeFfm.getAddress(ppDev, 0);
        d3dContext = CauNoiNativeFfm.getAddress(ppCtx, 0);

        Object iidDxgiDev = makeGuid(dxgiArena,
                0x54ec77fa, (short) 0x1377, (short) 0x44e6,
                0x8c, 0x32, 0x88, 0xfd, 0x5f, 0x44, 0xc8, 0x4c);
        Object iidAdapter = makeGuid(dxgiArena,
                0x2411e7e1, (short) 0x12ac, (short) 0x4ccf,
                0xbd, 0x14, 0x97, 0x98, 0xe8, 0x53, 0x4d, 0xc0);
        Object iidOut1 = makeGuid(dxgiArena,
                0x00cddea8, (short) 0x939b, (short) 0x4b83,
                0xa3, 0x40, 0xa6, 0x85, 0x22, 0x66, 0x66, 0xcc);
        dxgiIidTex2d = makeGuid(dxgiArena,
                0x6f15aaf2, (short) 0xd208, (short) 0x4e89,
                0x9a, 0xb4, 0x48, 0x95, 0x35, 0xd3, 0x4f, 0x9c);

        dxgiOutPtr = CauNoiNativeFfm.allocateLayout(dxgiArena, CauNoiNativeFfm.ADDRESS);
        dxgiTexPtr = CauNoiNativeFfm.allocateLayout(dxgiArena, CauNoiNativeFfm.ADDRESS);
        dxgiFrameInfo = CauNoiNativeFfm.allocate(dxgiArena, 64);
        dxgiMapped = CauNoiNativeFfm.allocate(dxgiArena, 24);

        Object dxgiDev = null;
        Object adapter = null;
        Object selectedOut = null;
        Object out1 = null;
        try {
            if (queryInterface(d3dDevice, iidDxgiDev, dxgiOutPtr) != 0) {
                return false;
            }
            dxgiDev = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);

            MethodHandle getParent = CauNoiNativeFfm.downcall(vfn(dxgiDev, 6),
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
            if ((int) getParent.invoke(dxgiDev, iidAdapter, dxgiOutPtr) != 0) {
                return false;
            }
            adapter = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);

            MethodHandle enumOutputs = CauNoiNativeFfm.downcall(vfn(adapter, 7),
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS);
            Object outDesc = CauNoiNativeFfm.allocate(dxgiArena, 96);
            Object firstOut = null;
            int firstLeft = 0, firstTop = 0;

            for (int i = 0; i < 8; i++) {
                int ehr = (int) enumOutputs.invoke(adapter, i, dxgiOutPtr);
                if (ehr == DXGI_ERROR_NOT_FOUND || ehr != 0) {
                    break;
                }
                Object cand = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);
                MethodHandle getOutDesc = CauNoiNativeFfm.downcall(vfn(cand, 7),
                        CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
                if ((int) getOutDesc.invoke(cand, outDesc) == 0) {
                    int left = CauNoiNativeFfm.getInt(outDesc, 64);
                    int top = CauNoiNativeFfm.getInt(outDesc, 68);
                    int right = CauNoiNativeFfm.getInt(outDesc, 72);
                    int bottom = CauNoiNativeFfm.getInt(outDesc, 76);
                    if (CauNoiNativeFfm.isNull(firstOut)) {
                        firstOut = cand;
                        firstLeft = left;
                        firstTop = top;
                    }
                    if (targetCenterX >= left && targetCenterX < right
                            && targetCenterY >= top && targetCenterY < bottom) {
                        if (!CauNoiNativeFfm.isNull(selectedOut)
                                && CauNoiNativeFfm.address(selectedOut) != CauNoiNativeFfm.address(firstOut)) {
                            releaseCom(selectedOut);
                        }
                        selectedOut = cand;
                        dxgiOutputLeft = left;
                        dxgiOutputTop = top;
                        if (CauNoiNativeFfm.address(cand) != CauNoiNativeFfm.address(firstOut)) {
                            releaseCom(firstOut);
                            firstOut = null;
                        }
                        break;
                    }
                    if (CauNoiNativeFfm.address(cand) != CauNoiNativeFfm.address(firstOut)) {
                        releaseCom(cand);
                    }
                } else {
                    releaseCom(cand);
                }
            }
            if (CauNoiNativeFfm.isNull(selectedOut)) {
                selectedOut = firstOut;
                dxgiOutputLeft = firstLeft;
                dxgiOutputTop = firstTop;
            }
            if (CauNoiNativeFfm.isNull(selectedOut)) {
                return false;
            }

            if (queryInterface(selectedOut, iidOut1, dxgiOutPtr) != 0) {
                return false;
            }
            out1 = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);

            MethodHandle dupOutput = CauNoiNativeFfm.downcall(vfn(out1, 22),
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
            if ((int) dupOutput.invoke(out1, d3dDevice, dxgiOutPtr) != 0) {
                return false;
            }
            dxgiDupl = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);

            Object outduplDesc = CauNoiNativeFfm.allocate(dxgiArena, 48);
            MethodHandle getDuplDesc = CauNoiNativeFfm.downcallVoid(vfn(dxgiDupl, 7),
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
            getDuplDesc.invoke(dxgiDupl, outduplDesc);
            int width = CauNoiNativeFfm.getInt(outduplDesc, 0);
            int height = CauNoiNativeFfm.getInt(outduplDesc, 4);
            int format = CauNoiNativeFfm.getInt(outduplDesc, 16);
            if (width <= 0 || height <= 0 || format != 87) {
                return false;
            }
            dxgiOutputW = width;
            dxgiOutputH = height;

            Object texDesc = CauNoiNativeFfm.allocate(dxgiArena, 44);
            CauNoiNativeFfm.setInt(texDesc, 0, width);
            CauNoiNativeFfm.setInt(texDesc, 4, height);
            CauNoiNativeFfm.setInt(texDesc, 8, 1);
            CauNoiNativeFfm.setInt(texDesc, 12, 1);
            CauNoiNativeFfm.setInt(texDesc, 16, format);
            CauNoiNativeFfm.setInt(texDesc, 20, 1);
            CauNoiNativeFfm.setInt(texDesc, 24, 0);
            CauNoiNativeFfm.setInt(texDesc, 28, D3D11_USAGE_STAGING);
            CauNoiNativeFfm.setInt(texDesc, 32, 0);
            CauNoiNativeFfm.setInt(texDesc, 36, D3D11_CPU_ACCESS_READ);
            CauNoiNativeFfm.setInt(texDesc, 40, 0);

            MethodHandle createTex2D = CauNoiNativeFfm.downcall(vfn(d3dDevice, 5),
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
            if ((int) createTex2D.invoke(d3dDevice, texDesc, CauNoiNativeFfm.NULL_SEGMENT, dxgiOutPtr) != 0) {
                return false;
            }
            dxgiStaging = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);

            dxgiAcquireNextFrame = CauNoiNativeFfm.downcall(vfn(dxgiDupl, 8),
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
            dxgiReleaseFrame = CauNoiNativeFfm.downcall(vfn(dxgiDupl, 14),
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS);
            dxgiCopyResource = CauNoiNativeFfm.downcallVoid(vfn(d3dContext, 47),
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
            dxgiMap = CauNoiNativeFfm.downcall(vfn(d3dContext, 14),
                    CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT,
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS);
            dxgiUnmap = CauNoiNativeFfm.downcallVoid(vfn(d3dContext, 15),
                    CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT);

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
                ok = (int) bitBlt.invoke(memDC, 0, 0, outW, outH, screenDC, srcX, srcY, SRCCOPY);
            } else {
                ok = (int) stretchBlt.invoke(memDC, 0, 0, outW, outH, screenDC, srcX, srcY, srcW, srcH, SRCCOPY);
            }
            if (ok != 0) {
                CauNoiNativeFfm.copySegmentToInts(dibBits, 0L, pixelArray, 0, pixelArray.length);
                return reusableImage;
            }
        } catch (Throwable ignored) {
            gdiFailed = true;
            releaseGdi();
        }
        return null;
    }

    private void initGdi() throws Throwable {
        gdiArena = CauNoiNativeFfm.openSharedArena();
        Object user32 = CauNoiNativeFfm.loadLibrary("user32", gdiArena);
        Object gdi32 = CauNoiNativeFfm.loadLibrary("gdi32", gdiArena);

        MethodHandle getDC = CauNoiNativeFfm.downcallFrom(user32, "GetDC",
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
        releaseDC = CauNoiNativeFfm.downcallFrom(user32, "ReleaseDC",
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
        MethodHandle createCompatibleDC = CauNoiNativeFfm.downcallFrom(gdi32, "CreateCompatibleDC",
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
        createDIBSection = CauNoiNativeFfm.downcallFrom(gdi32, "CreateDIBSection",
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS,
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT);
        selectObject = CauNoiNativeFfm.downcallFrom(gdi32, "SelectObject",
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
        bitBlt = CauNoiNativeFfm.downcallFrom(gdi32, "BitBlt",
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS,
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT);
        stretchBlt = CauNoiNativeFfm.downcallFrom(gdi32, "StretchBlt",
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS,
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.JAVA_INT);
        setStretchBltMode = CauNoiNativeFfm.downcallFrom(gdi32, "SetStretchBltMode",
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.JAVA_INT);
        deleteObject = CauNoiNativeFfm.downcallFrom(gdi32, "DeleteObject",
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS);
        deleteDC = CauNoiNativeFfm.downcallFrom(gdi32, "DeleteDC",
                CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS);

        screenDC = getDC.invoke(CauNoiNativeFfm.NULL_SEGMENT);
        if (CauNoiNativeFfm.isNull(screenDC)) {
            throw new IllegalStateException("GetDC(NULL) returned NULL");
        }
        memDC = createCompatibleDC.invoke(screenDC);
        if (CauNoiNativeFfm.isNull(memDC)) {
            throw new IllegalStateException("CreateCompatibleDC returned NULL");
        }
        Object ignored = setStretchBltMode.invoke(memDC, 3);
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
        if (width == bufW && height == bufH && !CauNoiNativeFfm.isNull(hBmp) && reusableImage != null) {
            return;
        }
        releaseBitmap();

        Object bmi = CauNoiNativeFfm.allocate(gdiArena, 40);
        CauNoiNativeFfm.setInt(bmi, 0, 40);
        CauNoiNativeFfm.setInt(bmi, 4, width);
        CauNoiNativeFfm.setInt(bmi, 8, -height);
        CauNoiNativeFfm.setShort(bmi, 12, (short) 1);
        CauNoiNativeFfm.setShort(bmi, 14, (short) 32);
        CauNoiNativeFfm.setInt(bmi, 16, BI_RGB);

        Object ppBits = CauNoiNativeFfm.allocateLayout(gdiArena, CauNoiNativeFfm.ADDRESS);
        Object bmp = createDIBSection.invoke(memDC, bmi, DIB_RGB_COLORS, ppBits, CauNoiNativeFfm.NULL_SEGMENT, 0);
        if (CauNoiNativeFfm.isNull(bmp)) {
            throw new IllegalStateException("CreateDIBSection returned NULL");
        }
        hBmp = bmp;
        oldBmp = selectObject.invoke(memDC, hBmp);
        dibBits = CauNoiNativeFfm.reinterpret(CauNoiNativeFfm.getAddress(ppBits, 0), (long) width * height * 4L);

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

    private Object vfn(Object comObj, int index) throws Throwable {
        Object vtblPtr = CauNoiNativeFfm.getAddress(CauNoiNativeFfm.reinterpret(comObj, 8L), 0L);
        Object vtbl = CauNoiNativeFfm.reinterpret(vtblPtr, (index + 1L) * 8L);
        return CauNoiNativeFfm.getAddress(vtbl, index * 8L);
    }

    private int queryInterface(Object obj, Object iid, Object ppOut) throws Throwable {
        MethodHandle mh = CauNoiNativeFfm.downcall(vfn(obj, 0),
                CauNoiNativeFfm.JAVA_INT,
                CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
        return (int) mh.invoke(obj, iid, ppOut);
    }

    private void releaseCom(Object obj) {
        if (CauNoiNativeFfm.isNull(obj)) {
            return;
        }
        try {
            MethodHandle mh = CauNoiNativeFfm.downcall(vfn(obj, 2),
                    CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS);
            Object ignored = mh.invoke(obj);
        } catch (Throwable ignored) {
        }
    }

    private static Object makeGuid(
            Object arena, int d1, short d2, short d3,
            int b0, int b1, int b2, int b3, int b4, int b5, int b6, int b7) throws Throwable {
        Object g = CauNoiNativeFfm.allocate(arena, 16);
        CauNoiNativeFfm.setInt(g, 0, d1);
        CauNoiNativeFfm.setShort(g, 4, d2);
        CauNoiNativeFfm.setShort(g, 6, d3);
        CauNoiNativeFfm.setByte(g, 8, (byte) b0);
        CauNoiNativeFfm.setByte(g, 9, (byte) b1);
        CauNoiNativeFfm.setByte(g, 10, (byte) b2);
        CauNoiNativeFfm.setByte(g, 11, (byte) b3);
        CauNoiNativeFfm.setByte(g, 12, (byte) b4);
        CauNoiNativeFfm.setByte(g, 13, (byte) b5);
        CauNoiNativeFfm.setByte(g, 14, (byte) b6);
        CauNoiNativeFfm.setByte(g, 15, (byte) b7);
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
        dxgiStaging = null;
        releaseCom(dxgiDupl);
        dxgiDupl = null;
        releaseCom(d3dContext);
        d3dContext = null;
        releaseCom(d3dDevice);
        d3dDevice = null;
        CauNoiNativeFfm.closeArena(dxgiArena);
        dxgiArena = null;
        dxgiIidTex2d = null;
        dxgiFrameInfo = null;
        dxgiMapped = null;
        dxgiOutPtr = null;
        dxgiTexPtr = null;
        dxgiNativePixels = null;
        dxgiCleanScaledPixels = null;
    }

    private void releaseBitmap() {
        try {
            if (!CauNoiNativeFfm.isNull(oldBmp) && !CauNoiNativeFfm.isNull(memDC) && selectObject != null) {
                Object ignored = selectObject.invoke(memDC, oldBmp);
                oldBmp = null;
            }
            if (!CauNoiNativeFfm.isNull(hBmp) && deleteObject != null) {
                Object ignored = deleteObject.invoke(hBmp);
                hBmp = null;
            }
        } catch (Throwable ignored) {
        }
        dibBits = null;
        bufW = -1;
        bufH = -1;
        reusableImage = null;
        pixelArray = null;
    }

    private void releaseGdi() {
        releaseBitmap();
        try {
            if (!CauNoiNativeFfm.isNull(memDC) && deleteDC != null) {
                Object ignored = deleteDC.invoke(memDC);
                memDC = null;
            }
            if (!CauNoiNativeFfm.isNull(screenDC) && releaseDC != null) {
                Object ignored = releaseDC.invoke(CauNoiNativeFfm.NULL_SEGMENT, screenDC);
                screenDC = null;
            }
        } catch (Throwable ignored) {
        }
        CauNoiNativeFfm.closeArena(gdiArena);
        gdiArena = null;
        gdiInitialized = false;
    }

    public synchronized void close() {
        releaseDxgi();
        releaseGdi();
    }
}
