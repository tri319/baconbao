package com.baconbao.relay;

import com.baconbao.common.util.QrCodeGenerator;
import com.baconbao.relay.web.EmbeddedHttpGateway;
import com.baconbao.relay.web.WebSessionProxy;
import com.baconbao.relay.web.WebSessionProxy.BinaryTileFrame;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebGatewayIntegrationTest {

    @Test
    void qrCodeGeneratorCreatesValidBlackAndWhiteQrImage() {
        BufferedImage qr = QrCodeGenerator.generate(
                "http://127.0.0.1:8080/?hostId=123456789", 160);

        assertNotNull(qr);
        assertEquals(160, qr.getWidth());
        assertEquals(160, qr.getHeight());

        boolean hasBlack = false;
        boolean hasWhite = false;
        for (int y = 0; y < qr.getHeight(); y++) {
            for (int x = 0; x < qr.getWidth(); x++) {
                int rgb = qr.getRGB(x, y) & 0xFFFFFF;
                if (rgb == 0x000000) {
                    hasBlack = true;
                } else if (rgb == 0xFFFFFF) {
                    hasWhite = true;
                }
            }
        }
        assertTrue(hasBlack && hasWhite, "QR image must contain both dark and light modules");
    }

    @Test
    void embeddedHttpGatewayServesIndexHtmlAndWsConfig() throws Exception {
        EmbeddedHttpGateway gateway = new EmbeddedHttpGateway(0, 8081);
        gateway.start();
        try {
            int port = gateway.getPort();
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> htmlResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/?hostId=123456789"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(200, htmlResp.statusCode());
            assertTrue(htmlResp.headers().firstValue("Content-Type").orElse("").contains("text/html"));
            assertTrue(htmlResp.body().contains("BaconBao Web Control"));
            assertTrue(htmlResp.body().contains("createImageBitmap"));

            HttpResponse<String> cfgResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/config"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(200, cfgResp.statusCode());
            assertTrue(cfgResp.body().contains("\"wsPort\":8081"));
        } finally {
            gateway.stop();
        }
    }

    @Test
    void binaryTileFrameEncodesAndDecodesBigEndianCoordinatesAndJpeg() {
        byte[] sampleJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02, (byte) 0xFF, (byte) 0xD9};
        byte[] frame = WebSessionProxy.encodeBinaryTileFrame(40_000, 35_000, sampleJpeg);

        assertEquals(4 + sampleJpeg.length, frame.length);

        ByteBuffer raw = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN);
        assertEquals(40_000, raw.getShort() & 0xFFFF);
        assertEquals(35_000, raw.getShort() & 0xFFFF);

        BinaryTileFrame decoded = WebSessionProxy.decodeBinaryTileFrame(frame);
        assertEquals(40_000, decoded.tileX());
        assertEquals(35_000, decoded.tileY());
        assertArrayEquals(sampleJpeg, decoded.jpegBytes());
    }
}
