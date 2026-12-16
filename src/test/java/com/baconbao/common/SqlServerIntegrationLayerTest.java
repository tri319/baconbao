package com.baconbao.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baconbao.client.ui.AdminLoginDialog;
import com.baconbao.client.ui.SessionHistoryDialog;
import com.baconbao.common.protocol.DbQueryPayloadCodec;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginRequest;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginResponse;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryRequest;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryResponse;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditRecord;
import com.baconbao.common.security.PasswordHasher;
import com.baconbao.common.util.AppConfig;
import com.baconbao.relay.RelayServerMain;
import com.baconbao.relay.db.DatabaseSchemaInitializer;
import com.baconbao.relay.db.HostRepository;
import com.baconbao.relay.db.SessionAuditRepository;
import com.baconbao.relay.db.SqlServerManager;
import com.baconbao.relay.db.UserRepository;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests Step 8 SQL Server integration layer: {@link PasswordHasher}, {@link DbQueryPayloadCodec},
 * {@link AppConfig} DB properties, and graceful fallback when {@code db.enabled=false} or SQL Server is unreachable.
 */
class SqlServerIntegrationLayerTest {

    @Test
    void passwordHasherGeneratesSaltedPbkdf2AndVerifies() {
        String h1 = PasswordHasher.hashPassword("Admin@123");
        String h2 = PasswordHasher.hashPassword("Admin@123");

        assertNotEquals(h1, h2, "Each call must use a fresh 16-byte SecureRandom salt");
        assertTrue(h1.startsWith("pbkdf2$"));
        assertTrue(PasswordHasher.verifyPassword("Admin@123", h1));
        assertTrue(PasswordHasher.verifyPassword("Admin@123", h2));
        assertFalse(PasswordHasher.verifyPassword("WrongPassword", h1));
        assertFalse(PasswordHasher.verifyPassword("", h1));
        assertFalse(PasswordHasher.verifyPassword("Admin@123", "invalid-format"));
    }

    @Test
    void dbQueryPayloadCodecRoundTripsAdminAndAuditPackets() {
        AdminLoginRequest loginReq = new AdminLoginRequest("admin", "Admin@123");
        AdminLoginRequest decodedReq = DbQueryPayloadCodec.decodeAdminLoginRequest(
                DbQueryPayloadCodec.encodeAdminLoginRequest(loginReq));
        assertEquals(loginReq, decodedReq);

        AdminLoginResponse loginRes = new AdminLoginResponse(true, "admin", "ADMIN", "Login successful");
        AdminLoginResponse decodedRes = DbQueryPayloadCodec.decodeAdminLoginResponse(
                DbQueryPayloadCodec.encodeAdminLoginResponse(loginRes));
        assertEquals(loginRes, decodedRes);

        AuditQueryRequest auditReq = new AuditQueryRequest("HOST-LAB-01", 50);
        AuditQueryRequest decodedAuditReq = DbQueryPayloadCodec.decodeAuditQueryRequest(
                DbQueryPayloadCodec.encodeAuditQueryRequest(auditReq));
        assertEquals(auditReq, decodedAuditReq);

        List<AuditRecord> sampleRows = List.of(
                new AuditRecord(
                        "2026-12-16 09:30:00Z",
                        "42",
                        "HOST-LAB-01",
                        "RELAY",
                        "192.168.1.50",
                        "RELAY",
                        "FULL_CONTROL",
                        "SESSION_STARTED",
                        "Phiên kết nối từ Admin"),
                new AuditRecord(
                        "2026-12-16 09:35:00Z",
                        "42",
                        "HOST-LAB-01",
                        "RELAY",
                        "192.168.1.50",
                        "RELAY",
                        "FULL_CONTROL",
                        "SESSION_ENDED",
                        "Duration: 300s"));

        AuditQueryResponse auditRes = new AuditQueryResponse(true, "Loaded 2 records", sampleRows);
        AuditQueryResponse decodedAuditRes = DbQueryPayloadCodec.decodeAuditQueryResponse(
                DbQueryPayloadCodec.encodeAuditQueryResponse(auditRes));
        assertEquals(auditRes, decodedAuditRes);
    }

    @Test
    void appConfigLoadsDbSettingsWithDefaultJdbcUrl(@TempDir Path tempDir) throws IOException {
        Path propsPath = tempDir.resolve("custom.properties");
        Files.writeString(propsPath, """
                relay.host=10.0.0.1
                db.enabled=false
                db.user=netpulse_admin
                db.password=Secret123
                """);

        AppConfig cfg = AppConfig.load(propsPath);
        assertFalse(cfg.isDbEnabled());
        assertEquals(AppConfig.DEFAULT_DB_URL, cfg.getDbUrl());
        assertEquals("netpulse_admin", cfg.getDbUser());
        assertEquals("Secret123", cfg.getDbPassword());
    }

    @Test
    void gracefulFallbackWhenDbDisabledAndRelayContinuesWorking() throws IOException {
        AppConfig disabledConfig = new AppConfig(
                "127.0.0.1",
                0,
                0,
                AppConfig.DEFAULT_LAN_DISCOVERY_PORT,
                -1,
                -1,
                false,
                AppConfig.DEFAULT_DB_URL,
                "sa",
                "wrong");

        try (SqlServerManager manager = new SqlServerManager(disabledConfig)) {
            assertFalse(manager.isAvailable());
            assertThrows(SQLException.class, manager::getConnection);

            // Async submissions, schema initializer, and repositories must not throw in fallback mode
            new DatabaseSchemaInitializer(manager).initialize();
            manager.submitAsync(() -> {});

            HostRepository hostRepo = new HostRepository(manager);
            hostRepo.upsertHostOnlineAsync("HOST-01", "127.0.0.1", "1920x1080");
            hostRepo.markHostOfflineAsync("HOST-01");

            UserRepository userRepo = new UserRepository(manager);
            AdminLoginResponse login = userRepo.authenticate("admin", "Admin@123");
            assertFalse(login.authenticated());

            SessionAuditRepository auditRepo = new SessionAuditRepository(manager);
            auditRepo.recordSessionStartAsync("1", "HOST-01", "127.0.0.1", "127.0.0.1", "RELAY", "FULL_CONTROL", "ok");
            AuditQueryResponse audits = auditRepo.queryLatestAudits("", 50);
            assertFalse(audits.dbAvailable());
            assertTrue(audits.records().isEmpty());
        }

        RelayServerMain relay = new RelayServerMain(0, 0, -1, -1, disabledConfig);
        relay.start();
        try {
            assertTrue(relay.isRunning());
            assertFalse(relay.getSqlServerManager().isAvailable());

            AdminLoginResponse loginRes = AdminLoginDialog.authenticate(
                    "127.0.0.1", relay.getTcpPort(), "admin", "Admin@123");
            assertFalse(loginRes.authenticated());

            AuditQueryResponse historyRes = SessionHistoryDialog.queryHistory(
                    "127.0.0.1", relay.getTcpPort(), "", 50);
            assertFalse(historyRes.dbAvailable());
            assertTrue(historyRes.records().isEmpty());
        } finally {
            relay.stop();
        }
    }

    @Test
    void gracefulFallbackWhenSqlServerUnreachable() throws IOException {
        int unusedPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            unusedPort = ss.getLocalPort();
        }

        String unreachableUrl = "jdbc:sqlserver://127.0.0.1:" + unusedPort
                + ";databaseName=NetPulseDB;encrypt=false;loginTimeout=1;";
        AppConfig unreachableConfig = new AppConfig(
                "127.0.0.1",
                0,
                0,
                AppConfig.DEFAULT_LAN_DISCOVERY_PORT,
                -1,
                -1,
                true,
                unreachableUrl,
                "sa",
                "BadPassword");

        try (SqlServerManager manager = new SqlServerManager(unreachableConfig)) {
            assertFalse(manager.isAvailable(), "Unreachable SQL Server must fall back without crashing");
        }
    }
}
