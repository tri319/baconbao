-- NetPulse / BaconBao Microsoft SQL Server Schema Initialization Script
-- Target: Microsoft SQL Server 2019+ (T-SQL)

IF DB_ID(N'NetPulseDB') IS NULL
BEGIN
    CREATE DATABASE NetPulseDB;
END
GO

USE NetPulseDB;
GO

-- 1. Users table (Admin / Operator accounts)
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
GO

-- 2. Hosts table (Registered lab / support hosts)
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
GO

-- 3. Sessions table (Remote support sessions)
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
GO

-- 4. FileTransfers table (File transfer audit metadata)
IF OBJECT_ID(N'dbo.FileTransfers', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.FileTransfers (
        TransferId   BIGINT IDENTITY(1,1) NOT NULL PRIMARY KEY,
        SessionId    NVARCHAR(64)         NULL,
        HostId       NVARCHAR(64)         NULL,
        FileName     NVARCHAR(260)        NOT NULL,
        FileSize     BIGINT               NOT NULL DEFAULT 0,
        Direction    NVARCHAR(32)         NOT NULL DEFAULT N'CLIENT_TO_HOST',
        Status       NVARCHAR(24)         NOT NULL DEFAULT N'COMPLETED',
        TransferredAt DATETIME2           NOT NULL DEFAULT SYSUTCDATETIME(),
        CONSTRAINT FK_FileTransfers_Sessions FOREIGN KEY (SessionId) REFERENCES dbo.Sessions(SessionId),
        CONSTRAINT FK_FileTransfers_Hosts FOREIGN KEY (HostId) REFERENCES dbo.Hosts(HostId)
    );
    CREATE INDEX IX_FileTransfers_HostId_TransferredAt ON dbo.FileTransfers(HostId, TransferredAt DESC);
END
GO

-- 5. AuditLogs table (Unified audit log events)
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
GO
