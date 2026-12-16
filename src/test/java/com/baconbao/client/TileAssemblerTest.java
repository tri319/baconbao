package com.baconbao.client;

import com.baconbao.client.stream.TileAssembler;
import com.baconbao.common.protocol.UdpTilePacket;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TileAssemblerTest {

    private record ReadyEvent(int tileX, int tileY, BufferedImage image, boolean keyframe) {
    }

    @Test
    void reassemblesOutOfOrderChunksIntoTileImage() throws IOException {
        byte[] jpegBytes = createSampleJpeg(64, 64, new Color(30, 144, 255));
        int partSize = Math.max(1, jpegBytes.length / 3);
        byte[] chunk0 = Arrays.copyOfRange(jpegBytes, 0, partSize);
        byte[] chunk1 = Arrays.copyOfRange(jpegBytes, partSize, partSize * 2);
        byte[] chunk2 = Arrays.copyOfRange(jpegBytes, partSize * 2, jpegBytes.length);

        AtomicLong fakeClock = new AtomicLong(1_000L);
        List<ReadyEvent> readyEvents = new ArrayList<>();
        TileAssembler assembler = new TileAssembler(
                (x, y, img, keyframe) -> readyEvents.add(new ReadyEvent(x, y, img, keyframe)),
                fakeClock::get);

        // Deliver chunks out of order: 2 -> 0 -> 1
        assembler.accept(new UdpTilePacket(1, 42, 3, 2, 3, 256, 128, UdpTilePacket.FLAG_KEYFRAME, chunk2));
        assertEquals(0, readyEvents.size());
        assertEquals(1, assembler.getPendingCount());

        assembler.accept(new UdpTilePacket(1, 42, 3, 0, 3, 256, 128, UdpTilePacket.FLAG_KEYFRAME, chunk0));
        assertEquals(0, readyEvents.size());
        assertEquals(1, assembler.getPendingCount());

        assembler.accept(new UdpTilePacket(1, 42, 3, 1, 3, 256, 128, UdpTilePacket.FLAG_KEYFRAME, chunk1));
        assertEquals(1, readyEvents.size());
        assertEquals(0, assembler.getPendingCount());

        ReadyEvent event = readyEvents.get(0);
        assertEquals(256, event.tileX());
        assertEquals(128, event.tileY());
        assertTrue(event.keyframe());
        assertEquals(64, event.image().getWidth());
        assertEquals(64, event.image().getHeight());

        assertEquals(1.0, assembler.getFps(), 1e-6);
        assertTrue(assembler.getBitrateKBps() > 0.0);
        assertEquals(0.0, assembler.getPacketLossPct(), 1e-6);
    }

    @Test
    void discardsExpiredIncompleteTilesAndAccountsPacketLoss() {
        AtomicLong fakeClock = new AtomicLong(10_000L);
        List<ReadyEvent> readyEvents = new ArrayList<>();
        TileAssembler assembler = new TileAssembler(
                (x, y, img, keyframe) -> readyEvents.add(new ReadyEvent(x, y, img, keyframe)),
                fakeClock::get);

        assembler.accept(new UdpTilePacket(1, 7, 2, 0, 4, 128, 0, 0, new byte[]{1, 2, 3}));
        assertEquals(1, assembler.getPendingCount());

        // Still within 200ms threshold
        fakeClock.set(10_200L);
        assembler.cleanupExpired();
        assertEquals(1, assembler.getPendingCount());

        // Past 200ms threshold -> discarded, 3 of 4 chunks missing (75% loss)
        fakeClock.set(10_201L);
        assembler.cleanupExpired();
        assertEquals(0, assembler.getPendingCount());
        assertTrue(readyEvents.isEmpty());
        assertEquals(75.0, assembler.getPacketLossPct(), 1e-6);
    }

    private static byte[] createSampleJpeg(int width, int height, Color color) throws IOException {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = img.createGraphics();
        try {
            g2.setColor(color);
            g2.fillRect(0, 0, width, height);
        } finally {
            g2.dispose();
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }
}
