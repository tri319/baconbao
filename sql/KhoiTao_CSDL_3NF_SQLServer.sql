-- =========================================================================================
-- DIEU KHIEN TU XA - THIẾT KẾ CƠ SỞ DỮ LIỆU QUẢN LÝ ĐIỀU KHIỂN TỪ XA ĐẠT CHUẨN 3NF (SQL SERVER)
-- Đề tài số 7: Remote Control Application Over the Network (PC TCP/UDP & Mobile WebSocket)
-- Hệ quản trị CSDL: Microsoft SQL Server 2019 / 2022 (T-SQL)
--
-- CHỨNG MINH ĐẠT CHUẨN 3NF (THIRD NORMAL FORM):
--   1. Chuẩn 1NF: Mọi thuộc tính đều mang giá trị nguyên tử (atomic), không có thuộc tính đa trị
--      hay nhóm lặp (tách riêng độ phân giải thành ScreenWidth, ScreenHeight; tách tin nhắn và tệp).
--   2. Chuẩn 2NF: Tất cả các bảng đều dùng khóa chính đơn (Single-column Primary Key), do đó
--      100% thuộc tính không khóa phụ thuộc hàm đầy đủ vào khóa chính, không có phụ thuộc bộ phận.
--   3. Chuẩn 3NF: Khử hoàn toàn mọi phụ thuộc bắc cầu (Transitive Dependency):
--      - Tách bảng danh mục [PermissionModes]: tránh phụ thuộc SessionId -> ModeCode -> ModeDisplayName.
--      - Tách bảng thực thể [Devices]: tránh lặp lại và phụ thuộc bắc cầu SessionId -> DeviceId -> Hostname/OS.
--      - Không lưu cột dẫn xuất dư thừa (ví dụ Thời lượng phiên được tính động qua DATEDIFF trên View).
-- =========================================================================================

IF DB_ID(N'DieuKhienTuXaDB') IS NULL
BEGIN
    CREATE DATABASE DieuKhienTuXaDB;
END
GO

USE DieuKhienTuXaDB;
GO

-- 1. Bảng Danh mục Chế độ Phân quyền (PermissionModes)
IF OBJECT_ID(N'dbo.PermissionModes', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.PermissionModes (
        ModeCode        TINYINT       NOT NULL CONSTRAINT PK_PermissionModes PRIMARY KEY,
        ModeKey         VARCHAR(24)   NOT NULL CONSTRAINT UQ_PermissionModes_Key UNIQUE,
        ModeDisplayName NVARCHAR(64)  NOT NULL,
        AllowInput      BIT           NOT NULL
    );

    INSERT INTO dbo.PermissionModes (ModeCode, ModeKey, ModeDisplayName, AllowInput)
    VALUES
        (1, 'FULL_CONTROL', N'Toàn quyền điều khiển', 1),
        (2, 'VIEW_ONLY',    N'Chỉ xem màn hình',      0);
END
GO

-- 2. Bảng Thiết bị Mạng (Devices - lưu cả Máy tính Desktop lẫn Điện thoại Mobile Web)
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

    CREATE INDEX IX_Devices_Type_LastSeen ON dbo.Devices(DeviceType, LastSeenAt DESC);
END
GO

-- 3. Bảng Phiên Điều khiển Từ xa (RemoteSessions)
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

    CREATE INDEX IX_RemoteSessions_StartedAt ON dbo.RemoteSessions(StartedAt DESC);
    CREATE INDEX IX_RemoteSessions_Host ON dbo.RemoteSessions(HostDeviceId, StartedAt DESC);
END
GO

-- 4. Bảng Tin nhắn Trao đổi trong Phiên (SessionMessages)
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

    CREATE INDEX IX_SessionMessages_SessionId ON dbo.SessionMessages(SessionId, SentAt ASC);
END
GO

-- 5. Bảng Nhật ký Truyền Tệp Nhị phân Kiểm chứng SHA-256 (FileTransfers)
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

    CREATE INDEX IX_FileTransfers_CompletedAt ON dbo.FileTransfers(CompletedAt DESC);
END
GO

-- 6. Bảng Nhật ký Sự kiện Bảo mật & Mạng (SystemAuditLogs)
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

    CREATE INDEX IX_SystemAuditLogs_CreatedAt ON dbo.SystemAuditLogs(CreatedAt DESC);
END
GO

-- 7. View Tổng hợp Lịch sử Phiên (JOIN từ các bảng chuẩn 3NF, tính động Thời lượng giây)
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
INNER JOIN dbo.PermissionModes pm ON s.ModeCode = pm.ModeCode;
GO
