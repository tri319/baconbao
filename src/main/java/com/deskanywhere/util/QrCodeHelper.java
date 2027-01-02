package com.deskanywhere.util;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;

/**
 * Generates crisp ISO/IEC 18004 QR Code images using ZXing Core for instant Mobile Phone scanning.
 */
public final class QrCodeHelper {

    private QrCodeHelper() {
    }

    public static BufferedImage generateQrImage(String content, int sizePx) {
        int size = Math.max(120, sizePx);
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 1);

            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
            BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            int dark = new Color(17, 18, 21).getRGB();
            int light = Color.WHITE.getRGB();

            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    img.setRGB(x, y, matrix.get(x, y) ? dark : light);
                }
            }
            return img;
        } catch (WriterException ex) {
            return new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        }
    }
}
