package com.baconbao.common.util;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;

/**
 * Generates offline QR code {@link BufferedImage}s using ZXing.
 */
public final class QrCodeGenerator {

    private static final int BLACK_RGB = 0x000000;
    private static final int WHITE_RGB = 0xFFFFFF;

    private QrCodeGenerator() {
    }

    /**
     * Generates a square {@code size x size} QR code image encoding {@code text}.
     */
    public static BufferedImage generate(String text, int size) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("QR text must not be blank");
        }
        if (size < 32) {
            throw new IllegalArgumentException("QR image size must be at least 32px: " + size);
        }

        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 1);

        try {
            QRCodeWriter writer = new QRCodeWriter();
            BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE, size, size, hints);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    image.setRGB(x, y, matrix.get(x, y) ? BLACK_RGB : WHITE_RGB);
                }
            }
            return image;
        } catch (WriterException ex) {
            throw new IllegalStateException("Failed to generate QR code", ex);
        }
    }
}
