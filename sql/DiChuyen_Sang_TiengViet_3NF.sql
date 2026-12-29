-- =========================================================================================
-- KỊCH BẢN CHUYỂN ĐỔI CSDL DieuKhienTuXaDB TỪ TÊN TIẾNG ANH SANG 100% TIẾNG VIỆT (3NF)
-- Bảo toàn nguyên vẹn toàn bộ dữ liệu cũ (giữ nguyên khóa chính & khóa ngoại),
-- sau khi xác minh số dòng khớp hoàn toàn mới xóa các bảng tiếng Anh cũ.
-- Chạy kịch bản KhoiTao_CSDL_3NF_SQLServer.sql TRƯỚC khi chạy tệp này.
-- =========================================================================================

USE DieuKhienTuXaDB;
GO

SET NOCOUNT ON;
SET XACT_ABORT ON;

BEGIN TRY
    BEGIN TRANSACTION;

    -- 1. Đảm bảo bảng danh mục CheDoPhanQuyen có đủ 2 chế độ chuẩn tiếng Việt (MERGE an toàn)
    IF OBJECT_ID(N'dbo.CheDoPhanQuyen', N'U') IS NOT NULL
    BEGIN
        MERGE dbo.CheDoPhanQuyen AS dich
        USING (VALUES
            (CAST(1 AS TINYINT), 'TOAN_QUYEN', N'Toàn quyền điều khiển', CAST(1 AS BIT)),
            (CAST(2 AS TINYINT), 'CHI_XEM',    N'Chỉ xem màn hình',      CAST(0 AS BIT))
        ) AS nguon (MaCheDo, KhoaCheDo, TenCheDo, ChoPhepDieuKhien)
        ON dich.MaCheDo = nguon.MaCheDo
        WHEN MATCHED THEN
            UPDATE SET KhoaCheDo = nguon.KhoaCheDo, TenCheDo = nguon.TenCheDo, ChoPhepDieuKhien = nguon.ChoPhepDieuKhien
        WHEN NOT MATCHED THEN
            INSERT (MaCheDo, KhoaCheDo, TenCheDo, ChoPhepDieuKhien)
            VALUES (nguon.MaCheDo, nguon.KhoaCheDo, nguon.TenCheDo, nguon.ChoPhepDieuKhien);
    END

    -- Bảo vệ chống mất dữ liệu: không tự động xóa bảng cũ nếu bảng mới đã có dữ liệu trước đó
    IF (OBJECT_ID(N'dbo.Devices', N'U') IS NOT NULL AND EXISTS (SELECT 1 FROM dbo.ThietBi))
       OR (OBJECT_ID(N'dbo.RemoteSessions', N'U') IS NOT NULL AND EXISTS (SELECT 1 FROM dbo.PhienDieuKhien))
    BEGIN
        THROW 50002, N'Các bảng tiếng Việt mới đã chứa dữ liệu trong khi bảng tiếng Anh cũ vẫn tồn tại. Hủy chuyển đổi tự động để tránh mất dữ liệu.', 1;
    END

    -- 2. Chuyển dữ liệu Devices -> ThietBi
    IF OBJECT_ID(N'dbo.Devices', N'U') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM dbo.ThietBi)
    BEGIN
        SET IDENTITY_INSERT dbo.ThietBi ON;
        INSERT INTO dbo.ThietBi (
            MaThietBi, MaDinhDanhThietBi, TenMay, LoaiThietBi, HeDieuHanh,
            ChieuRongManHinh, ChieuCaoManHinh, DiaChiIpCuoi, NgayDangKyDau, LanHoatDongCuoi
        )
        SELECT
            DeviceId,
            DeviceUid,
            Hostname,
            CASE WHEN DeviceType = 'MOBILE_WEB' THEN 'DI_DONG_WEB' ELSE 'MAY_TINH' END,
            OsName,
            ScreenWidth,
            ScreenHeight,
            LastIpAddress,
            FirstRegisteredAt,
            LastSeenAt
        FROM dbo.Devices;
        SET IDENTITY_INSERT dbo.ThietBi OFF;
    END

    -- 3. Chuyển dữ liệu RemoteSessions -> PhienDieuKhien
    IF OBJECT_ID(N'dbo.RemoteSessions', N'U') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM dbo.PhienDieuKhien)
    BEGIN
        SET IDENTITY_INSERT dbo.PhienDieuKhien ON;
        INSERT INTO dbo.PhienDieuKhien (
            MaPhien, MaUuidPhien, MaThietBiChu, MaThietBiDieuKhien, MaCheDo,
            KenhTruyen, IpDieuKhien, CongLangNgheChu, BatDauLuc, KetThucLuc,
            LyDoNgatKetNoi, TongByteTruyen
        )
        SELECT
            SessionId,
            SessionUuid,
            HostDeviceId,
            ControllerDeviceId,
            ModeCode,
            CASE WHEN TransportChannel = 'HTTP_WS_MOBILE' THEN 'HTTP_WS_DI_DONG' ELSE 'TCP_UDP_MAY_TINH' END,
            ControllerIp,
            HostListenPort,
            StartedAt,
            EndedAt,
            DisconnectReason,
            TotalBytesStreamed
        FROM dbo.RemoteSessions;
        SET IDENTITY_INSERT dbo.PhienDieuKhien OFF;
    END

    -- 4. Chuyển dữ liệu SessionMessages -> TinNhanPhien
    IF OBJECT_ID(N'dbo.SessionMessages', N'U') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM dbo.TinNhanPhien)
    BEGIN
        SET IDENTITY_INSERT dbo.TinNhanPhien ON;
        INSERT INTO dbo.TinNhanPhien (MaTinNhan, MaPhien, MaThietBiGui, NoiDungTinNhan, GuiLuc)
        SELECT MessageId, SessionId, SenderDeviceId, MessageContent, SentAt
        FROM dbo.SessionMessages;
        SET IDENTITY_INSERT dbo.TinNhanPhien OFF;
    END

    -- 5. Chuyển dữ liệu FileTransfers -> LichSuTruyenTep
    IF OBJECT_ID(N'dbo.FileTransfers', N'U') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM dbo.LichSuTruyenTep)
    BEGIN
        SET IDENTITY_INSERT dbo.LichSuTruyenTep ON;
        INSERT INTO dbo.LichSuTruyenTep (
            MaTruyenTep, MaPhien, MaThietBiGui, TenTep, DungLuongByte,
            MaBamSha256, DaXacThucToanVen, HoanTatLuc
        )
        SELECT
            TransferId, SessionId, SenderDeviceId, FileName, FileSizeBytes,
            Sha256Hash, IntegrityVerified, CompletedAt
        FROM dbo.FileTransfers;
        SET IDENTITY_INSERT dbo.LichSuTruyenTep OFF;
    END

    -- 6. Chuyển dữ liệu SystemAuditLogs -> NhatKyHeThong
    IF OBJECT_ID(N'dbo.SystemAuditLogs', N'U') IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM dbo.NhatKyHeThong)
    BEGIN
        SET IDENTITY_INSERT dbo.NhatKyHeThong ON;
        INSERT INTO dbo.NhatKyHeThong (
            MaNhatKy, MaPhien, LoaiSuKien, DiemDauCuoiDoiTac, ChiTietSuKien, TaoLuc
        )
        SELECT
            AuditId, SessionId, EventCategory, PeerEndpoint, EventDetail, CreatedAt
        FROM dbo.SystemAuditLogs;
        SET IDENTITY_INSERT dbo.NhatKyHeThong OFF;
    END

    -- 7. Kiểm tra đối chiếu số lượng bản ghi trước khi dọn bảng cũ
    DECLARE @ok BIT = 1;
    IF OBJECT_ID(N'dbo.Devices', N'U') IS NOT NULL
       AND (SELECT COUNT(*) FROM dbo.Devices) > (SELECT COUNT(*) FROM dbo.ThietBi)
        SET @ok = 0;
    IF OBJECT_ID(N'dbo.RemoteSessions', N'U') IS NOT NULL
       AND (SELECT COUNT(*) FROM dbo.RemoteSessions) > (SELECT COUNT(*) FROM dbo.PhienDieuKhien)
        SET @ok = 0;
    IF OBJECT_ID(N'dbo.SessionMessages', N'U') IS NOT NULL
       AND (SELECT COUNT(*) FROM dbo.SessionMessages) > (SELECT COUNT(*) FROM dbo.TinNhanPhien)
        SET @ok = 0;
    IF OBJECT_ID(N'dbo.FileTransfers', N'U') IS NOT NULL
       AND (SELECT COUNT(*) FROM dbo.FileTransfers) > (SELECT COUNT(*) FROM dbo.LichSuTruyenTep)
        SET @ok = 0;
    IF OBJECT_ID(N'dbo.SystemAuditLogs', N'U') IS NOT NULL
       AND (SELECT COUNT(*) FROM dbo.SystemAuditLogs) > (SELECT COUNT(*) FROM dbo.NhatKyHeThong)
        SET @ok = 0;

    IF @ok = 0
        THROW 50001, N'Đối chiếu số dòng thất bại! Đã hủy bỏ giao dịch để bảo vệ dữ liệu.', 1;

    -- 8. Xóa View & các bảng tiếng Anh cũ theo thứ tự phụ thuộc khóa ngoại
    IF OBJECT_ID(N'dbo.vw_SessionHistory3NF', N'V') IS NOT NULL
        DROP VIEW dbo.vw_SessionHistory3NF;
    IF OBJECT_ID(N'dbo.SystemAuditLogs', N'U') IS NOT NULL
        DROP TABLE dbo.SystemAuditLogs;
    IF OBJECT_ID(N'dbo.FileTransfers', N'U') IS NOT NULL
        DROP TABLE dbo.FileTransfers;
    IF OBJECT_ID(N'dbo.SessionMessages', N'U') IS NOT NULL
        DROP TABLE dbo.SessionMessages;
    IF OBJECT_ID(N'dbo.RemoteSessions', N'U') IS NOT NULL
        DROP TABLE dbo.RemoteSessions;
    IF OBJECT_ID(N'dbo.Devices', N'U') IS NOT NULL
        DROP TABLE dbo.Devices;
    IF OBJECT_ID(N'dbo.PermissionModes', N'U') IS NOT NULL
        DROP TABLE dbo.PermissionModes;

    COMMIT TRANSACTION;
    PRINT N'Chuyển đổi cơ sở dữ liệu DieuKhienTuXaDB sang tiếng Việt (3NF) thành công!';
END TRY
BEGIN CATCH
    IF OBJECT_ID(N'dbo.ThietBi', N'U') IS NOT NULL SET IDENTITY_INSERT dbo.ThietBi OFF;
    IF OBJECT_ID(N'dbo.PhienDieuKhien', N'U') IS NOT NULL SET IDENTITY_INSERT dbo.PhienDieuKhien OFF;
    IF OBJECT_ID(N'dbo.TinNhanPhien', N'U') IS NOT NULL SET IDENTITY_INSERT dbo.TinNhanPhien OFF;
    IF OBJECT_ID(N'dbo.LichSuTruyenTep', N'U') IS NOT NULL SET IDENTITY_INSERT dbo.LichSuTruyenTep OFF;
    IF OBJECT_ID(N'dbo.NhatKyHeThong', N'U') IS NOT NULL SET IDENTITY_INSERT dbo.NhatKyHeThong OFF;
    IF @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
    THROW;
END CATCH;
GO

-- Hiển thị kiểm tra kết quả sau chuyển đổi
SELECT TABLE_TYPE AS LoaiDoiTuong, TABLE_NAME AS TenDoiTuong
FROM INFORMATION_SCHEMA.TABLES
WHERE TABLE_NAME <> 'sysdiagrams'
ORDER BY TABLE_TYPE, TABLE_NAME;
GO

SELECT t.name AS TenBang, p.rows AS SoDong
FROM sys.tables t
JOIN sys.partitions p ON t.object_id = p.object_id AND p.index_id IN (0, 1)
WHERE t.name <> 'sysdiagrams'
ORDER BY t.name;
GO
