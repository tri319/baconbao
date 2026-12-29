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
    private static final long DXGI_UNSUPPORTED_FORMAT_COOLDOWN_NS = 30_000_000_000L;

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
    private int[] scaleMapX1;
    private int[] scaleWeightX;
    private int[] scaleMapY;
    private int[] scaleMapY1;
    private int[] scaleWeightY;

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
    private int dibW = -1;
    private int dibH = -1;
    private boolean gdiInitialized = false;
    private boolean gdiFailed = false;
    private long dxgiLastFormatErrorCooldownNs = 0L;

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
        return captureInternal(logicalRect, Math.max(64, logicalRect.width), Math.max(64, logicalRect.height), false, 0);
    }

    /**
     * Chụp trực tiếp ở độ phân giải vật lý gốc (không hạ nét bằng CPU trên màn hình HiDPI 125%/150%),
     * chỉ co giãn 1 lượt duy nhất nếu chiều rộng vật lý vượt quá {@code maxWidth}.
     */
    public synchronized BufferedImage captureNative(Rectangle logicalRect, int maxWidth) {
        if (logicalRect == null || logicalRect.width <= 0 || logicalRect.height <= 0) {
            return null;
        }
        return captureInternal(logicalRect, 0, 0, true, maxWidth);
    }

    private BufferedImage captureInternal(
            Rectangle logicalRect,
            int requestedOutW,
            int requestedOutH,
            boolean useNativeResolution,
            int maxWidth) {
        int[] phys = resolvePhysicalSourceRect(logicalRect);
        int srcX = phys[0];
        int srcY = phys[1];
        int srcW = Math.max(64, phys[2]);
        int srcH = Math.max(64, phys[3]);
        boolean multiMonitorUnion = phys[4] != 0;

        int outW;
        int outH;
        if (useNativeResolution) {
            if (maxWidth > 0 && srcW > maxWidth) {
                outW = Math.max(64, maxWidth & ~1);
                outH = Math.max(64, ((int) Math.round((double) srcH * outW / srcW)) & ~1);
            } else {
                outW = srcW;
                outH = srcH;
            }
        } else {
            outW = requestedOutW;
            outH = requestedOutH;
        }

        if (DXGI_ENABLED && !dxgiPermanentlyDisabled && !multiMonitorUnion) {
            BufferedImage dxgiImg = tryCaptureDxgi(srcX, srcY, srcW, srcH, outW, outH);
            if (dxgiImg != null) {
                activeBackend = "dxgi";
                return dxgiImg;
            }
        } else if (multiMonitorUnion && dxgiReady) {
            // Chuyển sang chụp toàn bộ nhiều màn hình: giải phóng DXGI đơn màn hình sạch sẽ
            releaseDxgi();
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

            if (dxgiReady) {
                boolean outsideCurrentOutput = (centerX < dxgiOutputLeft
                        || centerY < dxgiOutputTop
                        || centerX >= (dxgiOutputLeft + dxgiOutputW)
                        || centerY >= (dxgiOutputTop + dxgiOutputH));
                if (outsideCurrentOutput) {
                    // Người dùng vừa chuyển sang màn hình khác — khởi tạo lại DXGI cho đúng output đó
                    releaseDxgi();
                }
            }

            if (!dxgiReady) {
                if (nowNs < dxgiNextRetryNs) {
                    return null;
                }
                dxgiLastFormatErrorCooldownNs = 0L;
                if (!initDxgi(srcX, srcY, srcW, srcH)) {
                    long cooldown = dxgiLastFormatErrorCooldownNs > 0L ? dxgiLastFormatErrorCooldownNs : DXGI_RETRY_COOLDOWN_NS;
                    dxgiNextRetryNs = nowNs + cooldown;
                    releaseDxgi();
                    return null;
                }
            }

            // Cho phép sai số làm tròn ±2px ở độ phân giải HiDPI (125% / 150% / 175%)
            int maxRight = dxgiOutputLeft + dxgiOutputW;
            int maxBottom = dxgiOutputTop + dxgiOutputH;
            if (srcX < dxgiOutputLeft - 2 || srcY < dxgiOutputTop - 2
                    || (srcX + srcW) > maxRight + 2 || (srcY + srcH) > maxBottom + 2) {
                dxgiNextRetryNs = nowNs + DXGI_RETRY_COOLDOWN_NS;
                releaseDxgi();
                return null;
            }
            int clampedSrcX = Math.max(dxgiOutputLeft, Math.min(maxRight - 1, srcX));
            int clampedSrcY = Math.max(dxgiOutputTop, Math.min(maxBottom - 1, srcY));
            int clampedSrcW = Math.max(1, Math.min(maxRight - clampedSrcX, srcW));
            int clampedSrcH = Math.max(1, Math.min(maxBottom - clampedSrcY, srcH));

            ensureReusableImage(outW, outH);
            boolean geomChanged = (clampedSrcX != lastScaleSrcX || clampedSrcY != lastScaleSrcY
                    || clampedSrcW != lastScaleSrcW || clampedSrcH != lastScaleSrcH
                    || outW != lastScaleOutW || outH != lastScaleOutH);

            int relSrcX = clampedSrcX - dxgiOutputLeft;
            int relSrcY = clampedSrcY - dxgiOutputTop;

            int timeoutMs = dxgiHasFirstFrame ? 0 : 25;
            int hr = (int) dxgiAcquireNextFrame.invoke(dxgiDupl, timeoutMs, dxgiFrameInfo, dxgiOutPtr);
            if (hr == DXGI_ERROR_WAIT_TIMEOUT) {
                if (!dxgiHasFirstFrame) {
                    return null;
                }
                if (geomChanged || dxgiCleanScaledPixels == null) {
                    copyOrScaleFromNative(relSrcX, relSrcY, clampedSrcW, clampedSrcH, outW, outH);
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
                int accumulatedFrames = CauNoiNativeFfm.getInt(dxgiFrameInfo, 16);
                if (lastPresentTime != 0L || accumulatedFrames > 0) {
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
                copyOrScaleFromNative(relSrcX, relSrcY, clampedSrcW, clampedSrcH, outW, outH);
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
            // Nội suy song tuyến tính (bilinear) số nguyên 8-bit: chữ & icon HiDPI 125%/150% mượt và sắc nét,
            // vẫn giữ tốc độ đủ chạy ổn định 60 FPS.
            int[] nat = dxgiNativePixels;
            int[] dst = dxgiCleanScaledPixels;
            int natW = dxgiOutputW;
            int[] ix0 = scaleMapX;
            int[] ix1 = scaleMapX1;
            int[] wxArr = scaleWeightX;
            int[] iy0 = scaleMapY;
            int[] iy1 = scaleMapY1;
            int[] wyArr = scaleWeightY;
            for (int y = 0; y < outH; y++) {
                int row0 = iy0[y] * natW;
                int row1 = iy1[y] * natW;
                int wy = wyArr[y];
                int invWy = 256 - wy;
                int rowDst = y * outW;
                if (wy == 0) {
                    for (int x = 0; x < outW; x++) {
                        int wx = wxArr[x];
                        if (wx == 0) {
                            dst[rowDst + x] = nat[row0 + ix0[x]];
                        } else {
                            int p0 = nat[row0 + ix0[x]];
                            int p1 = nat[row0 + ix1[x]];
                            int invWx = 256 - wx;
                            int r = (((p0 >> 16) & 0xFF) * invWx + ((p1 >> 16) & 0xFF) * wx) >> 8;
                            int g = (((p0 >> 8) & 0xFF) * invWx + ((p1 >> 8) & 0xFF) * wx) >> 8;
                            int b = ((p0 & 0xFF) * invWx + (p1 & 0xFF) * wx) >> 8;
                            dst[rowDst + x] = (r << 16) | (g << 8) | b;
                        }
                    }
                } else {
                    for (int x = 0; x < outW; x++) {
                        int x0 = ix0[x];
                        int x1 = ix1[x];
                        int wx = wxArr[x];
                        int invWx = 256 - wx;
                        int p00 = nat[row0 + x0];
                        int p01 = nat[row0 + x1];
                        int p10 = nat[row1 + x0];
                        int p11 = nat[row1 + x1];

                        int r0 = (((p00 >> 16) & 0xFF) * invWx + ((p01 >> 16) & 0xFF) * wx) >> 8;
                        int r1 = (((p10 >> 16) & 0xFF) * invWx + ((p11 >> 16) & 0xFF) * wx) >> 8;
                        int g0 = (((p00 >> 8) & 0xFF) * invWx + ((p01 >> 8) & 0xFF) * wx) >> 8;
                        int g1 = (((p10 >> 8) & 0xFF) * invWx + ((p11 >> 8) & 0xFF) * wx) >> 8;
                        int b0 = ((p00 & 0xFF) * invWx + (p01 & 0xFF) * wx) >> 8;
                        int b1 = ((p10 & 0xFF) * invWx + (p11 & 0xFF) * wx) >> 8;

                        int r = (r0 * invWy + r1 * wy) >> 8;
                        int g = (g0 * invWy + g1 * wy) >> 8;
                        int b = (b0 * invWy + b1 * wy) >> 8;
                        dst[rowDst + x] = (r << 16) | (g << 8) | b;
                    }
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
            scaleMapX1 = new int[outW];
            scaleWeightX = new int[outW];
            double stepX = (outW > 1) ? (double) (srcW - 1) / (outW - 1) : 0.0;
            for (int x = 0; x < outW; x++) {
                double fx = relSrcX + x * stepX;
                int x0 = Math.min(dxgiOutputW - 1, Math.max(0, (int) Math.floor(fx)));
                int x1 = Math.min(dxgiOutputW - 1, x0 + 1);
                scaleMapX[x] = x0;
                scaleMapX1[x] = x1;
                scaleWeightX[x] = Math.min(256, Math.max(0, (int) Math.round((fx - x0) * 256.0)));
            }
        }
        if (scaleMapY == null || scaleMapY.length != outH
                || lastScaleSrcH != srcH || lastScaleSrcY != (dxgiOutputTop + relSrcY)) {
            scaleMapY = new int[outH];
            scaleMapY1 = new int[outH];
            scaleWeightY = new int[outH];
            double stepY = (outH > 1) ? (double) (srcH - 1) / (outH - 1) : 0.0;
            for (int y = 0; y < outH; y++) {
                double fy = relSrcY + y * stepY;
                int y0 = Math.min(dxgiOutputH - 1, Math.max(0, (int) Math.floor(fy)));
                int y1 = Math.min(dxgiOutputH - 1, y0 + 1);
                scaleMapY[y] = y0;
                scaleMapY1[y] = y1;
                scaleWeightY[y] = Math.min(256, Math.max(0, (int) Math.round((fy - y0) * 256.0)));
            }
        }
    }

    private boolean initDxgi(int srcX, int srcY, int srcW, int srcH) throws Throwable {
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

            for (int i = 0; i < 8; i++) {
                int ehr = (int) enumOutputs.invoke(adapter, i, dxgiOutPtr);
                if (ehr == DXGI_ERROR_NOT_FOUND || ehr != 0) {
                    break;
                }
                Object cand = CauNoiNativeFfm.getAddress(dxgiOutPtr, 0);
                boolean kept = false;
                try {
                    MethodHandle getOutDesc = CauNoiNativeFfm.downcall(vfn(cand, 7),
                            CauNoiNativeFfm.JAVA_INT, CauNoiNativeFfm.ADDRESS, CauNoiNativeFfm.ADDRESS);
                    if ((int) getOutDesc.invoke(cand, outDesc) == 0) {
                        int left = CauNoiNativeFfm.getInt(outDesc, 64);
                        int top = CauNoiNativeFfm.getInt(outDesc, 68);
                        int right = CauNoiNativeFfm.getInt(outDesc, 72);
                        int bottom = CauNoiNativeFfm.getInt(outDesc, 76);
                        // Chỉ chọn output bao trọn vùng chụp (sai số ±2px do làm tròn HiDPI) — tránh lặp hủy/tạo DXGI
                        if (srcX >= left - 2 && srcY >= top - 2
                                && (srcX + srcW) <= right + 2 && (srcY + srcH) <= bottom + 2) {
                            selectedOut = cand;
                            dxgiOutputLeft = left;
                            dxgiOutputTop = top;
                            kept = true;
                            break;
                        }
                    }
                } finally {
                    if (!kept) {
                        releaseCom(cand);
                    }
                }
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
                if (format != 87) {
                    // Màn hình HDR (R16G16B16A16 / R10G10B10A2): tránh thử lại DXGI mỗi 1.5s gây khựng khung hình
                    dxgiLastFormatErrorCooldownNs = DXGI_UNSUPPORTED_FORMAT_COOLDOWN_NS;
                }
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
        if (width == dibW && height == dibH && !CauNoiNativeFfm.isNull(hBmp) && dibBits != null) {
            ensureReusableImage(width, height);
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
        dibW = width;
        dibH = height;

        ensureReusableImage(width, height);
    }

    /**
     * Trả về {srcX, srcY, srcW, srcH, isMultiMonitorUnion(0/1)} theo tọa độ vật lý thực trên Windows.
     * Lưu ý JDK-8211999: GraphicsConfiguration.getBounds() trên Windows đã trả về (x, y) theo tọa độ vật lý,
     * chỉ scale width/height theo DPI — KHÔNG nhân (x, y) thêm với scale!
     */
    private static int[] resolvePhysicalSourceRect(Rectangle logicalRect) {
        try {
            GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice[] devices = ge.getScreenDevices();
            if (devices != null && devices.length > 0) {
                // 1. Khớp chính xác một màn hình đơn (phổ biến nhất)
                for (GraphicsDevice gd : devices) {
                    GraphicsConfiguration gc = gd.getDefaultConfiguration();
                    Rectangle gb = gc.getBounds();
                    if (gb.equals(logicalRect)) {
                        AffineTransform tx = gc.getDefaultTransform();
                        int pw = Math.max(1, (int) Math.round(gb.width * tx.getScaleX()));
                        int ph = Math.max(1, (int) Math.round(gb.height * tx.getScaleY()));
                        return new int[]{gb.x, gb.y, pw, ph, 0};
                    }
                }
                // 2. Trường hợp chụp "Tất cả màn hình" (giao nhiều màn hình — có thể khác DPI)
                int matchedCount = 0;
                int minX = Integer.MAX_VALUE;
                int minY = Integer.MAX_VALUE;
                int maxX = Integer.MIN_VALUE;
                int maxY = Integer.MIN_VALUE;
                for (GraphicsDevice gd : devices) {
                    GraphicsConfiguration gc = gd.getDefaultConfiguration();
                    Rectangle gb = gc.getBounds();
                    if (logicalRect.intersects(gb)) {
                        matchedCount++;
                        AffineTransform tx = gc.getDefaultTransform();
                        int pw = Math.max(1, (int) Math.round(gb.width * tx.getScaleX()));
                        int ph = Math.max(1, (int) Math.round(gb.height * tx.getScaleY()));
                        minX = Math.min(minX, gb.x);
                        minY = Math.min(minY, gb.y);
                        maxX = Math.max(maxX, gb.x + pw);
                        maxY = Math.max(maxY, gb.y + ph);
                    }
                }
                if (matchedCount > 1 && maxX > minX && maxY > minY) {
                    return new int[]{minX, minY, maxX - minX, maxY - minY, 1};
                }
                // 3. Fallback: vùng con nằm trong 1 màn hình
                int cx = logicalRect.x + logicalRect.width / 2;
                int cy = logicalRect.y + logicalRect.height / 2;
                for (GraphicsDevice gd : devices) {
                    GraphicsConfiguration gc = gd.getDefaultConfiguration();
                    Rectangle gb = gc.getBounds();
                    if (gb.contains(cx, cy)) {
                        AffineTransform tx = gc.getDefaultTransform();
                        int px = gb.x + (int) Math.round((logicalRect.x - gb.x) * tx.getScaleX());
                        int py = gb.y + (int) Math.round((logicalRect.y - gb.y) * tx.getScaleY());
                        int pw = Math.max(1, (int) Math.round(logicalRect.width * tx.getScaleX()));
                        int ph = Math.max(1, (int) Math.round(logicalRect.height * tx.getScaleY()));
                        return new int[]{px, py, pw, ph, 0};
                    }
                }
                AffineTransform def = ge.getDefaultScreenDevice().getDefaultConfiguration().getDefaultTransform();
                return new int[]{
                        logicalRect.x, logicalRect.y,
                        Math.max(1, (int) Math.round(logicalRect.width * def.getScaleX())),
                        Math.max(1, (int) Math.round(logicalRect.height * def.getScaleY())),
                        0
                };
            }
        } catch (Exception ignored) {
        }
        return new int[]{logicalRect.x, logicalRect.y, logicalRect.width, logicalRect.height, 0};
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
        dibW = -1;
        dibH = -1;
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
