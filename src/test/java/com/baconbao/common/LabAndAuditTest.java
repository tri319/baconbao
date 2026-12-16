package com.baconbao.common;

import com.baconbao.client.util.BenchmarkRecorder;
import com.baconbao.common.model.HostSummary;
import com.baconbao.common.model.NetworkStats;
import com.baconbao.common.model.PermissionLevel;
import com.baconbao.common.protocol.LabPayloadCodec;
import com.baconbao.common.protocol.LabPayloadCodec.HostThumbnail;
import com.baconbao.common.util.AuditLogger;
import com.baconbao.common.util.AuditLogger.AuditEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LabAndAuditTest {

    @Test
    void labPayloadCodecRoundTripForListThumbnailAndPermission() throws IOException {
        byte[] reqBytes = LabPayloadCodec.encodeLabListRequest("LAB-01");
        assertEquals("LAB-01", LabPayloadCodec.decodeLabListRequest(reqBytes));

        byte[] thumbSample = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x10, 0x20, (byte) 0xFF, (byte) 0xD9};
        List<HostSummary> hosts = List.of(
                new HostSummary("123456789", "PC-01", "LAB-01", true, 1920, 1080, thumbSample),
                new HostSummary("987654321", "PC-02", "LAB-01", false, 1280, 720, new byte[0]));

        byte[] resBytes = LabPayloadCodec.encodeLabListResponse(hosts);
        List<HostSummary> decodedHosts = LabPayloadCodec.decodeLabListResponse(resBytes);
        assertEquals(hosts, decodedHosts);

        byte[] thumbBytes = LabPayloadCodec.encodeHostThumbnail("123456789", 1920, 1080, thumbSample);
        HostThumbnail decodedThumb = LabPayloadCodec.decodeHostThumbnail(thumbBytes);
        assertEquals("123456789", decodedThumb.hostId());
        assertEquals(1920, decodedThumb.screenW());
        assertEquals(1080, decodedThumb.screenH());
        assertArrayEquals(thumbSample, decodedThumb.jpegBytes());

        byte[] viewOnly = LabPayloadCodec.encodePermissionUpdate(PermissionLevel.VIEW_ONLY);
        byte[] fullCtrl = LabPayloadCodec.encodePermissionUpdate(PermissionLevel.FULL_CONTROL);
        assertEquals(PermissionLevel.VIEW_ONLY, LabPayloadCodec.decodePermissionUpdate(viewOnly));
        assertEquals(PermissionLevel.FULL_CONTROL, LabPayloadCodec.decodePermissionUpdate(fullCtrl));
    }

    @Test
    void auditLoggerEscapesRfc4180CsvAndReadsEntries(@TempDir Path tempDir) throws IOException {
        Path csv = tempDir.resolve("netpulse_audit.csv");
        AuditLogger logger = new AuditLogger(csv);

        logger.log(
                "42",
                "HOST",
                "Admin, \"Lab-01\"",
                "P2P",
                "FULL_CONTROL",
                "SESSION_START",
                "Accepted, latency=12ms");
        logger.log(
                "42",
                "HOST",
                "Admin, \"Lab-01\"",
                "P2P",
                "VIEW_ONLY",
                "PERMISSION_CHANGED",
                "Switched to VIEW_ONLY");

        List<AuditEntry> entries = logger.readAll();
        assertEquals(2, entries.size());
        assertEquals("Admin, \"Lab-01\"", entries.get(0).peerInfo());
        assertEquals("Accepted, latency=12ms", entries.get(0).details());
        assertEquals("PERMISSION_CHANGED", entries.get(1).event());
        assertEquals("VIEW_ONLY", entries.get(1).permission());

        logger.clear();
        assertTrue(logger.readAll().isEmpty());
        assertTrue(Files.readString(csv).startsWith(AuditLogger.HEADER));
    }

    @Test
    void benchmarkRecorderWritesCsvTelemetrySamples(@TempDir Path tempDir) throws IOException {
        Path csv = tempDir.resolve("benchmark_test.csv");
        try (BenchmarkRecorder recorder = new BenchmarkRecorder()) {
            recorder.start(csv);
            assertTrue(recorder.isRecording());

            recorder.recordSample(new NetworkStats(24.0, 15L, 120.50, 0.0, NetworkStats.MODE_P2P));
            recorder.recordSample(new NetworkStats(12.0, 180L, 45.25, 10.0, NetworkStats.MODE_RELAY));
            recorder.stop();
            assertFalse(recorder.isRecording());
        }

        List<String> lines = Files.readAllLines(csv);
        assertEquals(3, lines.size());
        assertEquals(BenchmarkRecorder.HEADER, lines.get(0));
        assertEquals("1,P2P,24.0,15,120.50,0.00,HIGH", lines.get(1));
        assertEquals("2,RELAY,12.0,180,45.25,10.00,LOW", lines.get(2));
    }
}
