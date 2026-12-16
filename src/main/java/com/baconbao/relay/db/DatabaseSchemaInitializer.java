package com.baconbao.relay.db;

import com.baconbao.common.security.PasswordHasher;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Verifies/creates the 5 NetPulse SQL Server tables using {@code IF OBJECT_ID(...) IS NULL}
 * and seeds the default {@code admin / Admin@123} account hashed with {@link PasswordHasher}.
 */
public final class DatabaseSchemaInitializer {

    public static final String DEFAULT_ADMIN_USERNAME = "admin";
    public static final String DEFAULT_ADMIN_PASSWORD = "Admin@123";

    private static final String CREATE_USERS_SQL = """
            IF OBJECT_ID(N'dbo.Users', N'U') IS NULL
            BEGIN
                CREATE TABLE dbo.Users (
                    UserId       INT IDENTITY(1,1) NOT NULL PRIMARY KEY,
                    Username     NVARCHAR(64)      NOT NULL UNIQUE,
                    PasswordHash NVARCHAR(256)     NOT NULL,
                    Role         NVARCHAR(32)      NOT NULL DEFAULT N'ADMIN',
                    CreatedAt    DATETIME2         NOT NULL DEFAULT SYSUTCDATETIME()
                );
            END
            """;

    private static final String CREATE_HOSTS_SQL = """
            IF OBJECT_ID(N'dbo.Hosts', N'U') IS NULL
            BEGIN
                CREATE TABLE dbo.Hosts (
                    HostId       NVARCHAR(64)  NOT NULL PRIMARY KEY,
                    Status       NVARCHAR(16)  NOT NULL DEFAULT N'OFFLINE',
                    PublicIp     NVARCHAR(64)  NULL,
                    Resolution   NVARCHAR(32)  NULL,
                    LastSeenAt   DATETIME2     NOT NULL DEFAULT SYSUTCDATETIME(),
                    UpdatedAt    DATETIME2     NOT NULL DEFAULT SYSUTCDATETIME()
                );
                CREATE INDEX IX_Hosts_Status_LastSeen ON dbo.Hosts(Status, LastSeenAt DESC);
            END
            """;

    private static final String CREATE_SESSIONS_SQL = """
            IF OBJECT_ID(N'dbo.Sessions', N'U') IS NULL
            BEGIN
                CREATE TABLE dbo.Sessions (
                    SessionId    NVARCHAR(64)  NOT NULL PRIMARY KEY,
                    HostId       NVARCHAR(64)  NOT NULL,
                    ClientIp     NVARCHAR(64)  NULL,
                    HostIp       NVARCHAR(64)  NULL,
                    Mode         NVARCHAR(16)  NOT NULL DEFAULT N'VIEW',
                    Permission   NVARCHAR(32)  NOT NULL DEFAULT N'VIEW_ONLY',
                    Status       NVARCHAR(24)  NOT NULL DEFAULT N'ACTIVE',
                    StartedAt    DATETIME2     NOT NULL DEFAULT SYSUTCDATETIME(),
                    EndedAt      DATETIME2     NULL,
                    Details      NVARCHAR(512) NULL,
                    CONSTRAINT FK_Sessions_Hosts FOREIGN KEY (HostId) REFERENCES dbo.Hosts(HostId)
                );
                CREATE INDEX IX_Sessions_HostId_StartedAt ON dbo.Sessions(HostId, StartedAt DESC);
                CREATE INDEX IX_Sessions_StartedAt ON dbo.Sessions(StartedAt DESC);
            END
            """;

    private static final String CREATE_FILE_TRANSFERS_SQL = """
            IF OBJECT_ID(N'dbo.FileTransfers', N'U') IS NULL
            BEGIN
                CREATE TABLE dbo.FileTransfers (
                    TransferId    BIGINT IDENTITY(1,1) NOT NULL PRIMARY KEY,
                    SessionId     NVARCHAR(64)         NULL,
                    HostId        NVARCHAR(64)         NULL,
                    FileName      NVARCHAR(260)        NOT NULL,
                    FileSize      BIGINT               NOT NULL DEFAULT 0,
                    Direction     NVARCHAR(32)         NOT NULL DEFAULT N'CLIENT_TO_HOST',
                    Status        NVARCHAR(24)         NOT NULL DEFAULT N'COMPLETED',
                    TransferredAt DATETIME2            NOT NULL DEFAULT SYSUTCDATETIME(),
                    CONSTRAINT FK_FileTransfers_Sessions FOREIGN KEY (SessionId) REFERENCES dbo.Sessions(SessionId),
                    CONSTRAINT FK_FileTransfers_Hosts FOREIGN KEY (HostId) REFERENCES dbo.Hosts(HostId)
                );
                CREATE INDEX IX_FileTransfers_HostId_TransferredAt ON dbo.FileTransfers(HostId, TransferredAt DESC);
            END
            """;

    private static final String CREATE_AUDIT_LOGS_SQL = """
            IF OBJECT_ID(N'dbo.AuditLogs', N'U') IS NULL
            BEGIN
                CREATE TABLE dbo.AuditLogs (
                    LogId        BIGINT IDENTITY(1,1) NOT NULL PRIMARY KEY,
                    EventTime    DATETIME2            NOT NULL DEFAULT SYSUTCDATETIME(),
                    SessionId    NVARCHAR(64)         NULL,
                    HostId       NVARCHAR(64)         NULL,
                    Role         NVARCHAR(16)         NOT NULL,
                    PeerInfo     NVARCHAR(128)        NULL,
                    Mode         NVARCHAR(16)         NULL,
                    Permission   NVARCHAR(32)         NULL,
                    EventType    NVARCHAR(64)         NOT NULL,
                    Details      NVARCHAR(512)        NULL,
                    CONSTRAINT FK_AuditLogs_Sessions FOREIGN KEY (SessionId) REFERENCES dbo.Sessions(SessionId),
                    CONSTRAINT FK_AuditLogs_Hosts FOREIGN KEY (HostId) REFERENCES dbo.Hosts(HostId)
                );
                CREATE INDEX IX_AuditLogs_EventTime ON dbo.AuditLogs(EventTime DESC);
                CREATE INDEX IX_AuditLogs_HostId_EventTime ON dbo.AuditLogs(HostId, EventTime DESC);
            END
            """;

    private final SqlServerManager dbManager;

    public DatabaseSchemaInitializer(SqlServerManager dbManager) {
        this.dbManager = dbManager;
    }

    /**
     * Ensures the 5 tables exist and seeds the default admin user if absent.
     * No-op when SQL Server is unavailable.
     */
    public void initialize() {
        if (dbManager == null || !dbManager.isAvailable()) {
            return;
        }
        try (Connection conn = dbManager.getConnection()) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(CREATE_USERS_SQL);
                stmt.execute(CREATE_HOSTS_SQL);
                stmt.execute(CREATE_SESSIONS_SQL);
                stmt.execute(CREATE_FILE_TRANSFERS_SQL);
                stmt.execute(CREATE_AUDIT_LOGS_SQL);
            }
            seedDefaultAdmin(conn);
            System.out.println("[Relay][DB] Schema verified (5 tables) and default admin ready.");
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] WARNING: Schema initialization failed: " + ex.getMessage());
        }
    }

    private static void seedDefaultAdmin(Connection conn) throws SQLException {
        String checkSql = "SELECT COUNT(*) FROM dbo.Users WHERE Username = ?";
        try (PreparedStatement check = conn.prepareStatement(checkSql)) {
            check.setString(1, DEFAULT_ADMIN_USERNAME);
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next() && rs.getInt(1) > 0) {
                    return;
                }
            }
        }

        String insertSql = "INSERT INTO dbo.Users (Username, PasswordHash, Role) VALUES (?, ?, ?)";
        String hash = PasswordHasher.hashPassword(DEFAULT_ADMIN_PASSWORD);
        try (PreparedStatement insert = conn.prepareStatement(insertSql)) {
            insert.setString(1, DEFAULT_ADMIN_USERNAME);
            insert.setString(2, hash);
            insert.setString(3, "ADMIN");
            insert.executeUpdate();
        }
    }
}
