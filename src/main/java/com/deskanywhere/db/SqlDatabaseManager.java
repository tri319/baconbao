package com.deskanywhere.db;

import com.deskanywhere.model.PermissionMode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Manages 3NF Microsoft SQL Server persistence for DeskAnywhereDB.
 * Performs non-blocking background writes for remote sessions (Desktop & Mobile),
 * devices, SHA-256 file transfers, chat messages, and audit logs, with graceful fallback
 * if SQL Server is unreachable.
 */
public final class SqlDatabaseManager {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record DbSummary(
            boolean connected,
            String statusMessage,
            int deviceCount,
            int sessionCount,
            int fileTransferCount,
            int chatMessageCount
    ) {
    }

    public record SessionRow(
            long sessionId,
            String hostName,
            String controllerName,
            String controllerType,
            String controllerIp,
            String channel,
            String permissionName,
            String startedAt,
            long durationSec,
            long bytesStreamed,
            String status
    ) {
    }

    public record DeviceRow(
            int deviceId,
            String hostname,
            String deviceType,
            String osName,
            String resolution,
            String lastIp,
            String lastSeenAt
    ) {
    }

    public record FileRow(
            long transferId,
            long sessionId,
            String senderName,
            String fileName,
            long fileSizeBytes,
            String sha256Short,
            boolean verified,
            String completedAt
    ) {
    }

    private final ExecutorService dbWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DeskAnywhere-SQL3NF-Writer");
        t.setDaemon(true);
        return t;
    });

    private volatile DatabaseConfig config;
    private volatile boolean online = false;
    private volatile String lastStatusMessage = "Chưa kiểm tra kết nối SQL Server";

    public SqlDatabaseManager(DatabaseConfig config) {
        this.config = config;
    }

    public DatabaseConfig getConfig() {
        return config;
    }

    public boolean isOnline() {
        return online && config.isEnabled();
    }

    public String getLastStatusMessage() {
        return lastStatusMessage;
    }

    public synchronized boolean connectAndInitializeSchema(DatabaseConfig updatedConfig) {
        if (updatedConfig != null) {
            this.config = updatedConfig;
            this.config.save();
        }
        if (!config.isEnabled()) {
            this.online = false;
            this.lastStatusMessage = "Đã tắt lưu trữ SQL Server (chế độ Offline)";
            return false;
        }

        // First try creating database via master if user has permission; ignore if already created
        try (Connection masterConn = openConnection("master");
             Statement st = masterConn.createStatement()) {
            String dbName = sanitizeIdentifier(config.getDatabaseName());
            st.execute("IF DB_ID(N'" + dbName + "') IS NULL CREATE DATABASE [" + dbName + "]");
        } catch (SQLException ignored) {
        }

        try (Connection conn = openConnection(config.getDatabaseName())) {
            ensureTablesAndViews3NF(conn);
            this.online = true;
            this.lastStatusMessage = "Đã kết nối SQL Server (" + config.getHost() + ":" + config.getPort()
                    + " / " + config.getDatabaseName() + " — Chuẩn 3NF)";
            return true;
        } catch (SQLException ex) {
            this.online = false;
            this.lastStatusMessage = "Không thể kết nối SQL Server: " + ex.getMessage();
            return false;
        }
    }

    private Connection openConnection(String dbName) throws SQLException {
        return DriverManager.getConnection(
                config.buildJdbcUrl(dbName),
                config.getUsername(),
                config.getPassword()
        );
    }

    private void ensureTablesAndViews3NF(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    IF OBJECT_ID(N'dbo.PermissionModes', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.PermissionModes (
                            ModeCode        TINYINT       NOT NULL CONSTRAINT PK_PermissionModes PRIMARY KEY,
                            ModeKey         VARCHAR(24)   NOT NULL CONSTRAINT UQ_PermissionModes_Key UNIQUE,
                            ModeDisplayName NVARCHAR(64)  NOT NULL,
                            AllowInput      BIT           NOT NULL
                        );
                        INSERT INTO dbo.PermissionModes (ModeCode, ModeKey, ModeDisplayName, AllowInput) VALUES
                            (1, 'FULL_CONTROL', N'Toàn quyền điều khiển', 1),
                            (2, 'VIEW_ONLY',    N'Chỉ xem màn hình',      0);
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.Devices', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.Devices (
                            DeviceId          INT IDENTITY(1,1) NOT NULL CONSTRAINT PK_Devices PRIMARY KEY,
                            DeviceUid         VARCHAR(96)       NOT NULL CONSTRAINT UQ_Devices_Uid UNIQUE,
                            Hostname          NVARCHAR(128)     NOT NULL,
                            DeviceType        VARCHAR(20)       NOT NULL CONSTRAINT CK_Devices_Type CHECK (DeviceType IN ('DESKTOP', 'MOBILE_WEB')),
                            OsName            NVARCHAR(64)      NOT NULL,
                            ScreenWidth       INT               NULL,
                            ScreenHeight      INT               NULL,
                            LastIpAddress     VARCHAR(45)       NOT NULL,
                            FirstRegisteredAt DATETIME2(0)      NOT NULL CONSTRAINT DF_Devices_FirstReg DEFAULT SYSDATETIME(),
                            LastSeenAt        DATETIME2(0)      NOT NULL CONSTRAINT DF_Devices_LastSeen DEFAULT SYSDATETIME()
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.RemoteSessions', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.RemoteSessions (
                            SessionId          BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_RemoteSessions PRIMARY KEY,
                            SessionUuid        VARCHAR(36)          NOT NULL CONSTRAINT UQ_RemoteSessions_Uuid UNIQUE,
                            HostDeviceId       INT                  NOT NULL,
                            ControllerDeviceId INT                  NOT NULL,
                            ModeCode           TINYINT              NOT NULL,
                            TransportChannel   VARCHAR(24)          NOT NULL CONSTRAINT CK_Sessions_Channel CHECK (TransportChannel IN ('TCP_UDP_DESKTOP', 'HTTP_WS_MOBILE')),
                            ControllerIp       VARCHAR(45)          NOT NULL,
                            HostListenPort     INT                  NOT NULL,
                            StartedAt          DATETIME2(0)         NOT NULL CONSTRAINT DF_Sessions_Started DEFAULT SYSDATETIME(),
                            EndedAt            DATETIME2(0)         NULL,
                            DisconnectReason   NVARCHAR(255)        NULL,
                            TotalBytesStreamed BIGINT               NOT NULL CONSTRAINT DF_Sessions_Bytes DEFAULT 0,
                            CONSTRAINT FK_Sessions_HostDevice FOREIGN KEY (HostDeviceId) REFERENCES dbo.Devices(DeviceId),
                            CONSTRAINT FK_Sessions_CtrlDevice FOREIGN KEY (ControllerDeviceId) REFERENCES dbo.Devices(DeviceId),
                            CONSTRAINT FK_Sessions_Mode       FOREIGN KEY (ModeCode) REFERENCES dbo.PermissionModes(ModeCode)
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.SessionMessages', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.SessionMessages (
                            MessageId      BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_SessionMessages PRIMARY KEY,
                            SessionId      BIGINT               NOT NULL,
                            SenderDeviceId INT                  NOT NULL,
                            MessageContent NVARCHAR(1000)       NOT NULL,
                            SentAt         DATETIME2(0)         NOT NULL CONSTRAINT DF_Messages_SentAt DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_Messages_Session FOREIGN KEY (SessionId) REFERENCES dbo.RemoteSessions(SessionId) ON DELETE CASCADE,
                            CONSTRAINT FK_Messages_Sender  FOREIGN KEY (SenderDeviceId) REFERENCES dbo.Devices(DeviceId)
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.FileTransfers', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.FileTransfers (
                            TransferId        BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_FileTransfers PRIMARY KEY,
                            SessionId         BIGINT               NOT NULL,
                            SenderDeviceId    INT                  NOT NULL,
                            FileName          NVARCHAR(260)        NOT NULL,
                            FileSizeBytes     BIGINT               NOT NULL CONSTRAINT CK_Transfers_Size CHECK (FileSizeBytes >= 0),
                            Sha256Hash        CHAR(64)             NOT NULL,
                            IntegrityVerified BIT                  NOT NULL,
                            CompletedAt       DATETIME2(0)         NOT NULL CONSTRAINT DF_Transfers_Done DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_Transfers_Session FOREIGN KEY (SessionId) REFERENCES dbo.RemoteSessions(SessionId) ON DELETE CASCADE,
                            CONSTRAINT FK_Transfers_Sender  FOREIGN KEY (SenderDeviceId) REFERENCES dbo.Devices(DeviceId)
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.SystemAuditLogs', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.SystemAuditLogs (
                            AuditId       BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_SystemAuditLogs PRIMARY KEY,
                            SessionId     BIGINT               NULL,
                            EventCategory VARCHAR(32)          NOT NULL,
                            PeerEndpoint  VARCHAR(128)         NOT NULL,
                            EventDetail   NVARCHAR(512)        NOT NULL,
                            CreatedAt     DATETIME2(0)         NOT NULL CONSTRAINT DF_Audit_CreatedAt DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_Audit_Session FOREIGN KEY (SessionId) REFERENCES dbo.RemoteSessions(SessionId) ON DELETE SET NULL
                        );
                    END
                    """);

            st.execute("""
                    CREATE OR ALTER VIEW dbo.vw_SessionHistory3NF AS
                    SELECT
                        s.SessionId,
                        h.Hostname          AS HostName,
                        c.Hostname          AS ControllerName,
                        c.DeviceType        AS ControllerType,
                        s.ControllerIp,
                        s.TransportChannel,
                        pm.ModeDisplayName  AS PermissionName,
                        s.StartedAt,
                        s.EndedAt,
                        DATEDIFF(SECOND, s.StartedAt, ISNULL(s.EndedAt, SYSDATETIME())) AS DurationSeconds,
                        s.TotalBytesStreamed,
                        ISNULL(s.DisconnectReason, N'Đang hoạt động') AS SessionStatus
                    FROM dbo.RemoteSessions s
                    INNER JOIN dbo.Devices h          ON s.HostDeviceId = h.DeviceId
                    INNER JOIN dbo.Devices c          ON s.ControllerDeviceId = c.DeviceId
                    INNER JOIN dbo.PermissionModes pm ON s.ModeCode = pm.ModeCode
                    """);
        }
    }

    public int upsertDeviceSync(
            String deviceUid,
            String hostname,
            String deviceType,
            String osName,
            Integer screenW,
            Integer screenH,
            String ipAddress) {
        if (!isOnline()) {
            return -1;
        }
        String sql = """
                MERGE dbo.Devices AS target
                USING (SELECT ? AS Uid) AS src
                ON target.DeviceUid = src.Uid
                WHEN MATCHED THEN
                    UPDATE SET Hostname = ?, OsName = ?, ScreenWidth = COALESCE(?, target.ScreenWidth),
                               ScreenHeight = COALESCE(?, target.ScreenHeight), LastIpAddress = ?, LastSeenAt = SYSDATETIME()
                WHEN NOT MATCHED THEN
                    INSERT (DeviceUid, Hostname, DeviceType, OsName, ScreenWidth, ScreenHeight, LastIpAddress)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                OUTPUT inserted.DeviceId;
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            String safeUid = truncate(deviceUid, 96);
            String safeHost = truncate(hostname, 128);
            String safeOs = truncate(osName == null ? "Unknown" : osName, 64);
            String safeIp = truncate(ipAddress == null ? "0.0.0.0" : ipAddress, 45);
            String safeType = "MOBILE_WEB".equals(deviceType) ? "MOBILE_WEB" : "DESKTOP";

            ps.setString(1, safeUid);
            ps.setString(2, safeHost);
            ps.setString(3, safeOs);
            setNullableInt(ps, 4, screenW);
            setNullableInt(ps, 5, screenH);
            ps.setString(6, safeIp);

            ps.setString(7, safeUid);
            ps.setString(8, safeHost);
            ps.setString(9, safeType);
            ps.setString(10, safeOs);
            setNullableInt(ps, 11, screenW);
            setNullableInt(ps, 12, screenH);
            ps.setString(13, safeIp);

            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        } catch (SQLException ignored) {
        }
        return -1;
    }

    public long createSessionSync(
            int hostDeviceId,
            int controllerDeviceId,
            PermissionMode mode,
            String transportChannel,
            String controllerIp,
            int hostPort) {
        if (!isOnline() || hostDeviceId <= 0 || controllerDeviceId <= 0) {
            return -1L;
        }
        String sql = """
                INSERT INTO dbo.RemoteSessions
                    (SessionUuid, HostDeviceId, ControllerDeviceId, ModeCode, TransportChannel, ControllerIp, HostListenPort)
                OUTPUT inserted.SessionId
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setInt(2, hostDeviceId);
            ps.setInt(3, controllerDeviceId);
            ps.setByte(4, mode.getCode());
            ps.setString(5, "HTTP_WS_MOBILE".equals(transportChannel) ? "HTTP_WS_MOBILE" : "TCP_UDP_DESKTOP");
            ps.setString(6, truncate(controllerIp, 45));
            ps.setInt(7, hostPort);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (SQLException ignored) {
        }
        return -1L;
    }

    private void submitDbTask(Runnable task) {
        if (!dbWorker.isShutdown()) {
            try {
                dbWorker.execute(task);
            } catch (RejectedExecutionException ignored) {
            }
        }
    }

    public void updateSessionModeAsync(long sessionId, PermissionMode newMode) {
        if (!isOnline() || sessionId <= 0 || newMode == null) {
            return;
        }
        submitDbTask(() -> {
            String sql = "UPDATE dbo.RemoteSessions SET ModeCode = ? WHERE SessionId = ?";
            try (Connection conn = openConnection(config.getDatabaseName());
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setByte(1, newMode.getCode());
                ps.setLong(2, sessionId);
                ps.executeUpdate();
            } catch (SQLException ignored) {
            }
        });
    }

    public void closeSessionAsync(long sessionId, long totalBytesStreamed, String reason) {
        if (!isOnline() || sessionId <= 0) {
            return;
        }
        submitDbTask(() -> {
            String sql = """
                    UPDATE dbo.RemoteSessions
                    SET EndedAt = SYSDATETIME(), TotalBytesStreamed = ?, DisconnectReason = ?
                    WHERE SessionId = ?
                    """;
            try (Connection conn = openConnection(config.getDatabaseName());
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, Math.max(0L, totalBytesStreamed));
                ps.setString(2, truncate(reason == null ? "Kết thúc phiên" : reason, 255));
                ps.setLong(3, sessionId);
                ps.executeUpdate();
            } catch (SQLException ignored) {
            }
        });
    }

    public void recordChatMessageAsync(long sessionId, int senderDeviceId, String content) {
        if (!isOnline() || sessionId <= 0 || senderDeviceId <= 0 || content == null || content.isBlank()) {
            return;
        }
        submitDbTask(() -> {
            String sql = "INSERT INTO dbo.SessionMessages (SessionId, SenderDeviceId, MessageContent) VALUES (?, ?, ?)";
            try (Connection conn = openConnection(config.getDatabaseName());
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, sessionId);
                ps.setInt(2, senderDeviceId);
                ps.setString(3, truncate(content, 1000));
                ps.executeUpdate();
            } catch (SQLException ignored) {
            }
        });
    }

    public void recordFileTransferAsync(
            long sessionId,
            int senderDeviceId,
            String fileName,
            long fileSize,
            String sha256Hex,
            boolean verified) {
        if (!isOnline() || sessionId <= 0 || senderDeviceId <= 0) {
            return;
        }
        submitDbTask(() -> {
            String sql = """
                    INSERT INTO dbo.FileTransfers
                        (SessionId, SenderDeviceId, FileName, FileSizeBytes, Sha256Hash, IntegrityVerified)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """;
            try (Connection conn = openConnection(config.getDatabaseName());
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, sessionId);
                ps.setInt(2, senderDeviceId);
                ps.setString(3, truncate(fileName, 260));
                ps.setLong(4, Math.max(0L, fileSize));
                String cleanSha = (sha256Hex != null && sha256Hex.length() == 64)
                        ? sha256Hex
                        : "0".repeat(64);
                ps.setString(5, cleanSha);
                ps.setBoolean(6, verified);
                ps.executeUpdate();
            } catch (SQLException ignored) {
            }
        });
    }

    public void recordAuditLogAsync(Long sessionId, String category, String peer, String detail) {
        if (!isOnline()) {
            return;
        }
        submitDbTask(() -> {
            String sql = "INSERT INTO dbo.SystemAuditLogs (SessionId, EventCategory, PeerEndpoint, EventDetail) VALUES (?, ?, ?, ?)";
            try (Connection conn = openConnection(config.getDatabaseName());
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                if (sessionId != null && sessionId > 0) {
                    ps.setLong(1, sessionId);
                } else {
                    ps.setNull(1, Types.BIGINT);
                }
                ps.setString(2, truncate(category == null ? "INFO" : category, 32));
                ps.setString(3, truncate(peer == null ? "-" : peer, 128));
                ps.setString(4, truncate(detail == null ? "" : detail, 512));
                ps.executeUpdate();
            } catch (SQLException ignored) {
            }
        });
    }

    public DbSummary querySummary() {
        if (!isOnline()) {
            return new DbSummary(false, lastStatusMessage, 0, 0, 0, 0);
        }
        String sql = """
                SELECT
                    (SELECT COUNT(*) FROM dbo.Devices) AS CntDevices,
                    (SELECT COUNT(*) FROM dbo.RemoteSessions) AS CntSessions,
                    (SELECT COUNT(*) FROM dbo.FileTransfers) AS CntFiles,
                    (SELECT COUNT(*) FROM dbo.SessionMessages) AS CntMsgs
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return new DbSummary(
                        true,
                        lastStatusMessage,
                        rs.getInt("CntDevices"),
                        rs.getInt("CntSessions"),
                        rs.getInt("CntFiles"),
                        rs.getInt("CntMsgs")
                );
            }
        } catch (SQLException ex) {
            this.online = false;
            this.lastStatusMessage = "Mất kết nối SQL Server: " + ex.getMessage();
        }
        return new DbSummary(false, lastStatusMessage, 0, 0, 0, 0);
    }

    public List<SessionRow> queryRecentSessions(int limit) {
        List<SessionRow> rows = new ArrayList<>();
        if (!isOnline()) {
            return rows;
        }
        String sql = "SELECT TOP (" + Math.max(1, limit) + ") * FROM dbo.vw_SessionHistory3NF ORDER BY SessionId DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                Timestamp started = rs.getTimestamp("StartedAt");
                rows.add(new SessionRow(
                        rs.getLong("SessionId"),
                        rs.getString("HostName"),
                        rs.getString("ControllerName"),
                        rs.getString("ControllerType"),
                        rs.getString("ControllerIp"),
                        rs.getString("TransportChannel"),
                        rs.getString("PermissionName"),
                        started != null ? started.toLocalDateTime().format(TS_FMT) : "",
                        rs.getLong("DurationSeconds"),
                        rs.getLong("TotalBytesStreamed"),
                        rs.getString("SessionStatus")
                ));
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    public List<DeviceRow> queryDevices() {
        List<DeviceRow> rows = new ArrayList<>();
        if (!isOnline()) {
            return rows;
        }
        String sql = "SELECT TOP (100) * FROM dbo.Devices ORDER BY LastSeenAt DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                int w = rs.getInt("ScreenWidth");
                int h = rs.getInt("ScreenHeight");
                String res = (w > 0 && h > 0) ? (w + " x " + h) : "Tự động";
                Timestamp seen = rs.getTimestamp("LastSeenAt");
                rows.add(new DeviceRow(
                        rs.getInt("DeviceId"),
                        rs.getString("Hostname"),
                        rs.getString("DeviceType"),
                        rs.getString("OsName"),
                        res,
                        rs.getString("LastIpAddress"),
                        seen != null ? seen.toLocalDateTime().format(TS_FMT) : ""
                ));
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    public List<FileRow> queryFileTransfers(int limit) {
        List<FileRow> rows = new ArrayList<>();
        if (!isOnline()) {
            return rows;
        }
        String sql = """
                SELECT TOP (%d)
                    ft.TransferId, ft.SessionId, d.Hostname AS SenderName,
                    ft.FileName, ft.FileSizeBytes, ft.Sha256Hash, ft.IntegrityVerified, ft.CompletedAt
                FROM dbo.FileTransfers ft
                INNER JOIN dbo.Devices d ON ft.SenderDeviceId = d.DeviceId
                ORDER BY ft.TransferId DESC
                """.formatted(Math.max(1, limit));
        try (Connection conn = openConnection(config.getDatabaseName());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String sha = rs.getString("Sha256Hash");
                String shortSha = (sha != null && sha.length() >= 16) ? (sha.substring(0, 16) + "...") : sha;
                Timestamp done = rs.getTimestamp("CompletedAt");
                rows.add(new FileRow(
                        rs.getLong("TransferId"),
                        rs.getLong("SessionId"),
                        rs.getString("SenderName"),
                        rs.getString("FileName"),
                        rs.getLong("FileSizeBytes"),
                        shortSha,
                        rs.getBoolean("IntegrityVerified"),
                        done != null ? done.toLocalDateTime().format(TS_FMT) : ""
                ));
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    public void shutdown() {
        dbWorker.shutdown();
        try {
            dbWorker.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void setNullableInt(PreparedStatement ps, int idx, Integer val) throws SQLException {
        if (val == null || val <= 0) {
            ps.setNull(idx, Types.INTEGER);
        } else {
            ps.setInt(idx, val);
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static String sanitizeIdentifier(String name) {
        return name == null ? "DeskAnywhereDB" : name.replaceAll("[^A-Za-z0-9_]", "");
    }
}
