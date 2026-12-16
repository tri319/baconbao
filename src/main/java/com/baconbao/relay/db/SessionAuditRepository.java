package com.baconbao.relay.db;

import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryResponse;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditRecord;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * Repository for asynchronous recording of {@code dbo.Sessions}, {@code dbo.FileTransfers}, and
 * {@code dbo.AuditLogs}, as well as parameterized querying for the Client SQL History UI.
 */
public final class SessionAuditRepository {

    private static final String ENSURE_HOST_SQL = """
            IF NOT EXISTS (SELECT 1 FROM dbo.Hosts WHERE HostId = ?)
            INSERT INTO dbo.Hosts (HostId, Status, PublicIp, LastSeenAt, UpdatedAt)
            VALUES (?, N'ONLINE', ?, SYSUTCDATETIME(), SYSUTCDATETIME());
            """;

    private static final String UPSERT_SESSION_START_SQL = """
            UPDATE dbo.Sessions
            SET HostId = ?,
                ClientIp = ?,
                HostIp = ?,
                Mode = ?,
                Permission = ?,
                Status = N'ACTIVE',
                StartedAt = SYSUTCDATETIME(),
                EndedAt = NULL,
                Details = ?
            WHERE SessionId = ?;
            IF @@ROWCOUNT = 0
            INSERT INTO dbo.Sessions (SessionId, HostId, ClientIp, HostIp, Mode, Permission, Status, StartedAt, Details)
            VALUES (?, ?, ?, ?, ?, ?, N'ACTIVE', SYSUTCDATETIME(), ?);
            """;

    private static final String UPDATE_SESSION_END_SQL = """
            UPDATE dbo.Sessions
            SET Status = N'ENDED',
                EndedAt = SYSUTCDATETIME(),
                Details = COALESCE(?, Details)
            WHERE SessionId = ?;
            """;

    private static final String UPDATE_SESSION_PERMISSION_SQL = """
            UPDATE dbo.Sessions
            SET Permission = ?
            WHERE SessionId = ?;
            """;

    private static final String CHECK_SESSION_EXISTS_SQL =
            "SELECT 1 FROM dbo.Sessions WHERE SessionId = ?";

    private static final String INSERT_FILE_TRANSFER_SQL = """
            INSERT INTO dbo.FileTransfers (SessionId, HostId, FileName, FileSize, Direction, Status)
            VALUES (?, ?, ?, ?, ?, ?);
            """;

    private static final String INSERT_AUDIT_LOG_SQL = """
            INSERT INTO dbo.AuditLogs (SessionId, HostId, Role, PeerInfo, Mode, Permission, EventType, Details)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?);
            """;

    private static final String QUERY_TOP_AUDITS_SQL = """
            SELECT TOP (?)
                CONVERT(VARCHAR(19), EventTime, 120) + N'Z',
                ISNULL(SessionId, N''),
                ISNULL(HostId, N''),
                Role,
                ISNULL(PeerInfo, N''),
                ISNULL(Mode, N''),
                ISNULL(Permission, N''),
                EventType,
                ISNULL(Details, N'')
            FROM dbo.AuditLogs
            WHERE (? = N'' OR LOWER(ISNULL(HostId, N'')) LIKE LOWER(?))
            ORDER BY EventTime DESC, LogId DESC;
            """;

    private final SqlServerManager dbManager;

    public SessionAuditRepository(SqlServerManager dbManager) {
        this.dbManager = dbManager;
    }

    public void recordSessionStartAsync(
            String sessionId,
            String hostId,
            String clientIp,
            String hostIp,
            String mode,
            String permission,
            String details) {
        if (dbManager == null || !dbManager.isAvailable() || sessionId == null || hostId == null) {
            return;
        }
        dbManager.submitAsync(() -> recordSessionStart(sessionId, hostId, clientIp, hostIp, mode, permission, details));
    }

    public void recordSessionEndAsync(String sessionId, String hostId, String mode, String permission, String reason) {
        if (dbManager == null || !dbManager.isAvailable() || sessionId == null) {
            return;
        }
        dbManager.submitAsync(() -> recordSessionEnd(sessionId, hostId, mode, permission, reason));
    }

    public void recordPermissionChangeAsync(
            String sessionId,
            String hostId,
            String peerInfo,
            String mode,
            String permission,
            String details) {
        if (dbManager == null || !dbManager.isAvailable()) {
            return;
        }
        dbManager.submitAsync(() -> recordPermissionChange(sessionId, hostId, peerInfo, mode, permission, details));
    }

    public void recordFileTransferAsync(
            String sessionId,
            String hostId,
            String fileName,
            long fileSize,
            String direction,
            String status) {
        if (dbManager == null || !dbManager.isAvailable() || fileName == null || fileName.isBlank()) {
            return;
        }
        dbManager.submitAsync(() -> recordFileTransfer(sessionId, hostId, fileName, fileSize, direction, status));
    }

    public void recordAuditEventAsync(
            String sessionId,
            String hostId,
            String role,
            String peerInfo,
            String mode,
            String permission,
            String eventType,
            String details) {
        if (dbManager == null || !dbManager.isAvailable()) {
            return;
        }
        dbManager.submitAsync(() ->
                recordAuditEvent(sessionId, hostId, role, peerInfo, mode, permission, eventType, details));
    }

    /**
     * Queries the newest {@code limit} audit entries from {@code dbo.AuditLogs}.
     */
    public AuditQueryResponse queryLatestAudits(String hostIdFilter, int limit) {
        if (dbManager == null || !dbManager.isAvailable()) {
            return new AuditQueryResponse(false, "SQL Server is offline / disabled (graceful fallback)", List.of());
        }
        int safeLimit = limit <= 0 ? 100 : Math.min(limit, 500);
        String safeFilter = hostIdFilter == null ? "" : hostIdFilter.trim();
        String likePattern = "%" + safeFilter + "%";

        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(QUERY_TOP_AUDITS_SQL)) {
            ps.setInt(1, safeLimit);
            ps.setString(2, safeFilter);
            ps.setString(3, likePattern);

            List<AuditRecord> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new AuditRecord(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getString(6),
                            rs.getString(7),
                            rs.getString(8),
                            rs.getString(9)));
                }
            }
            return new AuditQueryResponse(true, "Loaded " + rows.size() + " records from SQL Server", rows);
        } catch (SQLException ex) {
            return new AuditQueryResponse(false, "SQL Server query error: " + ex.getMessage(), List.of());
        }
    }

    private void recordSessionStart(
            String sessionId,
            String hostId,
            String clientIp,
            String hostIp,
            String mode,
            String permission,
            String details) {
        try (Connection conn = dbManager.getConnection()) {
            ensureHostExists(conn, hostId, hostIp);
            String safeMode = defaultIfBlank(mode, "VIEW");
            String safePerm = defaultIfBlank(permission, "VIEW_ONLY");
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_SESSION_START_SQL)) {
                ps.setString(1, hostId);
                setNullable(ps, 2, blankToNull(clientIp));
                setNullable(ps, 3, blankToNull(hostIp));
                ps.setString(4, safeMode);
                ps.setString(5, safePerm);
                setNullable(ps, 6, truncate(details, 512));
                ps.setString(7, sessionId);
                ps.setString(8, sessionId);
                ps.setString(9, hostId);
                setNullable(ps, 10, blankToNull(clientIp));
                setNullable(ps, 11, blankToNull(hostIp));
                ps.setString(12, safeMode);
                ps.setString(13, safePerm);
                setNullable(ps, 14, truncate(details, 512));
                ps.executeUpdate();
            }
            insertAuditLog(conn, sessionId, hostId, "RELAY", "client=" + clientIp + ",host=" + hostIp,
                    safeMode, safePerm, "SESSION_STARTED", details);
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] recordSessionStart failed: " + ex.getMessage());
        }
    }

    private void recordSessionEnd(String sessionId, String hostId, String mode, String permission, String reason) {
        try (Connection conn = dbManager.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(UPDATE_SESSION_END_SQL)) {
                setNullable(ps, 1, truncate(reason, 512));
                ps.setString(2, sessionId);
                ps.executeUpdate();
            }
            String fkSessionId = sessionExists(conn, sessionId) ? sessionId : null;
            String fkHostId = blankToNull(hostId);
            if (fkHostId != null) {
                ensureHostExists(conn, fkHostId, null);
            }
            insertAuditLog(conn, fkSessionId, fkHostId, "RELAY", hostId, mode, permission, "SESSION_ENDED", reason);
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] recordSessionEnd failed: " + ex.getMessage());
        }
    }

    private void recordPermissionChange(
            String sessionId,
            String hostId,
            String peerInfo,
            String mode,
            String permission,
            String details) {
        try (Connection conn = dbManager.getConnection()) {
            if (sessionId != null && !sessionId.isBlank()) {
                try (PreparedStatement ps = conn.prepareStatement(UPDATE_SESSION_PERMISSION_SQL)) {
                    ps.setString(1, defaultIfBlank(permission, "VIEW_ONLY"));
                    ps.setString(2, sessionId);
                    ps.executeUpdate();
                }
            }
            String fkSessionId = (sessionId != null && sessionExists(conn, sessionId)) ? sessionId : null;
            String fkHostId = blankToNull(hostId);
            if (fkHostId != null) {
                ensureHostExists(conn, fkHostId, null);
            }
            insertAuditLog(conn, fkSessionId, fkHostId, "RELAY", peerInfo, mode, permission, "PERMISSION_CHANGED", details);
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] recordPermissionChange failed: " + ex.getMessage());
        }
    }

    private void recordFileTransfer(
            String sessionId,
            String hostId,
            String fileName,
            long fileSize,
            String direction,
            String status) {
        try (Connection conn = dbManager.getConnection()) {
            String fkSessionId = (sessionId != null && sessionExists(conn, sessionId)) ? sessionId : null;
            String fkHostId = blankToNull(hostId);
            if (fkHostId != null) {
                ensureHostExists(conn, fkHostId, null);
            }
            try (PreparedStatement ps = conn.prepareStatement(INSERT_FILE_TRANSFER_SQL)) {
                setNullable(ps, 1, fkSessionId);
                setNullable(ps, 2, fkHostId);
                ps.setString(3, defaultIfBlank(truncate(fileName, 260), "unknown"));
                ps.setLong(4, Math.max(0L, fileSize));
                ps.setString(5, defaultIfBlank(direction, "CLIENT_TO_HOST"));
                ps.setString(6, defaultIfBlank(status, "COMPLETED"));
                ps.executeUpdate();
            }
            insertAuditLog(conn, fkSessionId, fkHostId, "RELAY", fkHostId, "CONTROL", "",
                    "FILE_TRANSFER", fileName + " (" + Math.max(0L, fileSize) + " B, " + status + ")");
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] recordFileTransfer failed: " + ex.getMessage());
        }
    }

    private void recordAuditEvent(
            String sessionId,
            String hostId,
            String role,
            String peerInfo,
            String mode,
            String permission,
            String eventType,
            String details) {
        try (Connection conn = dbManager.getConnection()) {
            String fkSessionId = (sessionId != null && sessionExists(conn, sessionId)) ? sessionId : null;
            String fkHostId = blankToNull(hostId);
            if (fkHostId != null) {
                ensureHostExists(conn, fkHostId, null);
            }
            insertAuditLog(conn, fkSessionId, fkHostId, role, peerInfo, mode, permission, eventType, details);
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] recordAuditEvent failed: " + ex.getMessage());
        }
    }

    private static void ensureHostExists(Connection conn, String hostId, String publicIp) throws SQLException {
        if (hostId == null || hostId.isBlank()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(ENSURE_HOST_SQL)) {
            ps.setString(1, hostId);
            ps.setString(2, hostId);
            setNullable(ps, 3, blankToNull(publicIp));
            ps.executeUpdate();
        }
    }

    private static boolean sessionExists(Connection conn, String sessionId) throws SQLException {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        try (PreparedStatement ps = conn.prepareStatement(CHECK_SESSION_EXISTS_SQL)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void insertAuditLog(
            Connection conn,
            String sessionId,
            String hostId,
            String role,
            String peerInfo,
            String mode,
            String permission,
            String eventType,
            String details) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(INSERT_AUDIT_LOG_SQL)) {
            setNullable(ps, 1, blankToNull(sessionId));
            setNullable(ps, 2, blankToNull(hostId));
            ps.setString(3, defaultIfBlank(truncate(role, 16), "RELAY"));
            setNullable(ps, 4, truncate(peerInfo, 128));
            setNullable(ps, 5, truncate(mode, 16));
            setNullable(ps, 6, truncate(permission, 32));
            ps.setString(7, defaultIfBlank(truncate(eventType, 64), "EVENT"));
            setNullable(ps, 8, truncate(details, 512));
            ps.executeUpdate();
        }
    }

    private static void setNullable(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.NVARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String defaultIfBlank(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
