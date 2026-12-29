package com.dieukhientuxa.csdl;

import com.dieukhientuxa.baomat.BoMaHoaMatKhau;
import com.dieukhientuxa.baomat.BoMaHoaMatKhau.PasswordHash;
import com.dieukhientuxa.mohinh.CheDoQuyen;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Quản lý lưu trữ Microsoft SQL Server chuẩn 3NF (100% bảng/cột/View tiếng Việt) cho DieuKhienTuXaDB:
 * - Phân hệ điều khiển từ xa: CheDoPhanQuyen, ThietBi, PhienDieuKhien, TinNhanPhien, LichSuTruyenTep, NhatKyHeThong
 * - Phân hệ tài khoản & danh bạ online: TaiKhoanNguoiDung, PhienDangNhap, MaKhoiPhucMatKhau, DanhBaOnline
 * - View tổng hợp: vw_LichSuPhien3NF, vw_DanhBaOnlineChiTiet
 */
public final class QuanLyCsdlSql {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_FAILED_LOGIN_ATTEMPTS = 5;
    private static final int MAX_FAILED_OTP_ATTEMPTS = 5;
    private static final int LOCKOUT_MINUTES = 5;
    private static final int REMEMBER_ME_DAYS = 30;
    private static final int NORMAL_SESSION_HOURS = 12;
    private static final int OTP_EXPIRY_MINUTES = 15;
    private static final String DUMMY_PASSWORD_HASH = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    private static final String DUMMY_PASSWORD_SALT = "AAAAAAAAAAAAAAAAAAAAAA==";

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

    public record AccountInfo(
            int accountId,
            String email,
            String fullName,
            String status,
            String createdAt,
            String lastLoginAt
    ) {
    }

    public record AuthResult(
            boolean success,
            String message,
            AccountInfo account,
            String sessionToken
    ) {
    }

    public record ResetCodeResult(
            boolean success,
            String message,
            String demoCode
    ) {
    }

    public record ActionResult(
            boolean success,
            String message
    ) {
    }

    public record ContactRow(
            int contactId,
            int accountId,
            String alias,
            String groupName,
            String address,
            int port,
            String note,
            String lastConnectedAt,
            boolean shared,
            String ownerName
    ) {
        public ContactRow(
                int contactId,
                int accountId,
                String alias,
                String groupName,
                String address,
                int port,
                String note,
                String lastConnectedAt) {
            this(contactId, accountId, alias, groupName, address, port, note, lastConnectedAt, false, "");
        }
    }

    public record AnomalyAlertRow(
            long alertId,
            Long sessionId,
            String alertType,
            String severity,
            int riskScore,
            String source,
            String description,
            String autoAction,
            boolean resolved,
            String createdAt
    ) {
    }

    public record SessionSummaryRow(
            long summaryId,
            Long sessionId,
            String peerName,
            String transcript,
            String summary,
            String recommendations,
            String engineSource,
            String createdAt
    ) {
    }

    private final ExecutorService dbWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-SQL3NF-Writer");
        t.setDaemon(true);
        return t;
    });

    private volatile CauHinhCsdl config;
    private volatile boolean online = false;
    private volatile String lastStatusMessage = "Chưa kiểm tra kết nối SQL Server";

    public QuanLyCsdlSql(CauHinhCsdl config) {
        this.config = config;
    }

    public CauHinhCsdl getConfig() {
        return config;
    }

    public boolean isOnline() {
        return online && config.isEnabled();
    }

    public String getLastStatusMessage() {
        return lastStatusMessage;
    }

    public synchronized boolean connectAndInitializeSchema(CauHinhCsdl updatedConfig) {
        if (updatedConfig != null) {
            this.config = updatedConfig;
            this.config.save();
        }
        if (!config.isEnabled()) {
            this.online = false;
            this.lastStatusMessage = "Đã tắt lưu trữ SQL Server (chế độ ngoại tuyến)";
            return false;
        }

        // Chỉ thử tạo CSDL trên máy cục bộ (tránh kết nối "master" lỗi trên hosting SQL Server online như MonsterASP.NET)
        if (config.isLocalHost()) {
            try (Connection masterConn = openConnection("master");
                 Statement st = masterConn.createStatement()) {
                String dbName = sanitizeIdentifier(config.getDatabaseName());
                st.execute("IF DB_ID(N'" + dbName + "') IS NULL CREATE DATABASE [" + dbName + "]");
            } catch (SQLException ignored) {
            }
        }

        try (Connection conn = openConnection(config.getDatabaseName())) {
            try {
                ensureTablesAndViews3NF(conn);
            } catch (SQLException ddlEx) {
                // Nếu tài khoản SQL chỉ có quyền đọc/ghi (không có quyền DDL) nhưng các bảng đã tồn tại, vẫn cho kết nối hoạt động
                try (Statement verify = conn.createStatement()) {
                    verify.executeQuery("SELECT TOP 1 MaCheDo FROM dbo.CheDoPhanQuyen").close();
                } catch (SQLException missingSchema) {
                    throw ddlEx;
                }
            }
            this.online = true;
            this.lastStatusMessage = "Đã kết nối SQL Server (" + config.getHost() + ":" + config.getPort()
                    + " / " + config.getDatabaseName() + " — 3NF tiếng Việt)";
            return true;
        } catch (SQLException | IllegalArgumentException ex) {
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
                    IF OBJECT_ID(N'dbo.CheDoPhanQuyen', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.CheDoPhanQuyen (
                            MaCheDo          TINYINT      NOT NULL CONSTRAINT PK_CheDoPhanQuyen PRIMARY KEY,
                            KhoaCheDo        VARCHAR(24)  NOT NULL CONSTRAINT UQ_CheDoPhanQuyen_Khoa UNIQUE,
                            TenCheDo         NVARCHAR(64) NOT NULL,
                            ChoPhepDieuKhien BIT          NOT NULL
                        );
                        INSERT INTO dbo.CheDoPhanQuyen (MaCheDo, KhoaCheDo, TenCheDo, ChoPhepDieuKhien) VALUES
                            (1, 'TOAN_QUYEN', N'Toàn quyền điều khiển', 1),
                            (2, 'CHI_XEM',    N'Chỉ xem màn hình',      0);
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.ThietBi', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.ThietBi (
                            MaThietBi         INT IDENTITY(1,1) NOT NULL CONSTRAINT PK_ThietBi PRIMARY KEY,
                            MaDinhDanhThietBi NVARCHAR(96)      NOT NULL CONSTRAINT UQ_ThietBi_MaDinhDanh UNIQUE,
                            TenMay            NVARCHAR(128)     NOT NULL,
                            LoaiThietBi       VARCHAR(20)       NOT NULL CONSTRAINT CK_ThietBi_Loai CHECK (LoaiThietBi IN ('MAY_TINH', 'DI_DONG_WEB')),
                            HeDieuHanh        NVARCHAR(64)      NOT NULL,
                            ChieuRongManHinh  INT               NULL,
                            ChieuCaoManHinh   INT               NULL,
                            DiaChiIpCuoi      VARCHAR(45)       NOT NULL,
                            NgayDangKyDau     DATETIME2(0)      NOT NULL CONSTRAINT DF_ThietBi_NgayDangKy DEFAULT SYSDATETIME(),
                            LanHoatDongCuoi   DATETIME2(0)      NOT NULL CONSTRAINT DF_ThietBi_LanHoatDong DEFAULT SYSDATETIME()
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.PhienDieuKhien', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.PhienDieuKhien (
                            MaPhien            BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_PhienDieuKhien PRIMARY KEY,
                            MaUuidPhien        VARCHAR(36)          NOT NULL CONSTRAINT UQ_PhienDieuKhien_Uuid UNIQUE,
                            MaThietBiChu       INT                  NOT NULL,
                            MaThietBiDieuKhien INT                  NOT NULL,
                            MaCheDo            TINYINT              NOT NULL,
                            KenhTruyen         VARCHAR(24)          NOT NULL CONSTRAINT CK_PhienDieuKhien_Kenh CHECK (KenhTruyen IN ('TCP_UDP_MAY_TINH', 'HTTP_WS_DI_DONG')),
                            IpDieuKhien        VARCHAR(45)          NOT NULL,
                            CongLangNgheChu    INT                  NOT NULL,
                            BatDauLuc          DATETIME2(0)         NOT NULL CONSTRAINT DF_PhienDieuKhien_BatDau DEFAULT SYSDATETIME(),
                            KetThucLuc         DATETIME2(0)         NULL,
                            LyDoNgatKetNoi     NVARCHAR(255)        NULL,
                            TongByteTruyen     BIGINT               NOT NULL CONSTRAINT DF_PhienDieuKhien_TongByte DEFAULT 0,
                            CONSTRAINT FK_PhienDieuKhien_ThietBiChu       FOREIGN KEY (MaThietBiChu)       REFERENCES dbo.ThietBi(MaThietBi),
                            CONSTRAINT FK_PhienDieuKhien_ThietBiDieuKhien FOREIGN KEY (MaThietBiDieuKhien) REFERENCES dbo.ThietBi(MaThietBi),
                            CONSTRAINT FK_PhienDieuKhien_CheDo            FOREIGN KEY (MaCheDo)            REFERENCES dbo.CheDoPhanQuyen(MaCheDo)
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.TinNhanPhien', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.TinNhanPhien (
                            MaTinNhan      BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_TinNhanPhien PRIMARY KEY,
                            MaPhien        BIGINT               NOT NULL,
                            MaThietBiGui   INT                  NOT NULL,
                            NoiDungTinNhan NVARCHAR(1000)       NOT NULL,
                            GuiLuc         DATETIME2(0)         NOT NULL CONSTRAINT DF_TinNhanPhien_GuiLuc DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_TinNhanPhien_Phien      FOREIGN KEY (MaPhien)      REFERENCES dbo.PhienDieuKhien(MaPhien) ON DELETE CASCADE,
                            CONSTRAINT FK_TinNhanPhien_ThietBiGui FOREIGN KEY (MaThietBiGui) REFERENCES dbo.ThietBi(MaThietBi)
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.LichSuTruyenTep', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.LichSuTruyenTep (
                            MaTruyenTep      BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_LichSuTruyenTep PRIMARY KEY,
                            MaPhien          BIGINT               NOT NULL,
                            MaThietBiGui     INT                  NOT NULL,
                            TenTep           NVARCHAR(260)        NOT NULL,
                            DungLuongByte    BIGINT               NOT NULL CONSTRAINT CK_LichSuTruyenTep_DungLuong CHECK (DungLuongByte >= 0),
                            MaBamSha256      CHAR(64)             NOT NULL,
                            DaXacThucToanVen BIT                  NOT NULL,
                            HoanTatLuc       DATETIME2(0)         NOT NULL CONSTRAINT DF_LichSuTruyenTep_HoanTat DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_LichSuTruyenTep_Phien      FOREIGN KEY (MaPhien)      REFERENCES dbo.PhienDieuKhien(MaPhien) ON DELETE CASCADE,
                            CONSTRAINT FK_LichSuTruyenTep_ThietBiGui FOREIGN KEY (MaThietBiGui) REFERENCES dbo.ThietBi(MaThietBi)
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.NhatKyHeThong', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.NhatKyHeThong (
                            MaNhatKy          BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_NhatKyHeThong PRIMARY KEY,
                            MaPhien           BIGINT               NULL,
                            LoaiSuKien        NVARCHAR(32)         NOT NULL,
                            DiemDauCuoiDoiTac NVARCHAR(128)        NOT NULL,
                            ChiTietSuKien     NVARCHAR(512)        NOT NULL,
                            TaoLuc            DATETIME2(0)         NOT NULL CONSTRAINT DF_NhatKyHeThong_TaoLuc DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_NhatKyHeThong_Phien FOREIGN KEY (MaPhien) REFERENCES dbo.PhienDieuKhien(MaPhien) ON DELETE SET NULL
                        );
                    END
                    ELSE
                    BEGIN
                        IF EXISTS (
                            SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
                            WHERE TABLE_SCHEMA = N'dbo' AND TABLE_NAME = N'NhatKyHeThong'
                              AND COLUMN_NAME = N'DiemDauCuoiDoiTac' AND DATA_TYPE = N'varchar'
                        )
                            ALTER TABLE dbo.NhatKyHeThong ALTER COLUMN DiemDauCuoiDoiTac NVARCHAR(128) NOT NULL;
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.TaiKhoanNguoiDung', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.TaiKhoanNguoiDung (
                            MaTaiKhoan       INT IDENTITY(1,1) NOT NULL CONSTRAINT PK_TaiKhoanNguoiDung PRIMARY KEY,
                            Email            VARCHAR(150)      NOT NULL CONSTRAINT UQ_TaiKhoanNguoiDung_Email UNIQUE,
                            HoTen            NVARCHAR(100)     NOT NULL,
                            MatKhauBam       VARCHAR(128)      NOT NULL,
                            MuoiMatKhau      VARCHAR(64)       NOT NULL,
                            SoVongBam        INT               NOT NULL CONSTRAINT DF_TaiKhoan_SoVongBam DEFAULT 600000,
                            TrangThai        VARCHAR(20)       NOT NULL CONSTRAINT DF_TaiKhoan_TrangThai DEFAULT 'HOAT_DONG'
                                             CONSTRAINT CK_TaiKhoan_TrangThai CHECK (TrangThai IN ('HOAT_DONG', 'TAM_KHOA')),
                            SoLanDangNhapSai INT               NOT NULL CONSTRAINT DF_TaiKhoan_SaiMatKhau DEFAULT 0,
                            KhoaDenLuc       DATETIME2(0)      NULL,
                            NgayTao          DATETIME2(0)      NOT NULL CONSTRAINT DF_TaiKhoan_NgayTao DEFAULT SYSDATETIME(),
                            LanDangNhapCuoi  DATETIME2(0)      NULL
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.PhienDangNhap', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.PhienDangNhap (
                            MaPhienDangNhap BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_PhienDangNhap PRIMARY KEY,
                            MaTaiKhoan      INT                  NOT NULL,
                            MaTokenBam      CHAR(64)             NOT NULL CONSTRAINT UQ_PhienDangNhap_Token UNIQUE,
                            TenThietBi      NVARCHAR(128)        NOT NULL,
                            DiaChiIp        VARCHAR(45)          NOT NULL,
                            GiuDangNhap     BIT                  NOT NULL CONSTRAINT DF_PhienDangNhap_Giu DEFAULT 0,
                            TaoLuc          DATETIME2(0)         NOT NULL CONSTRAINT DF_PhienDangNhap_TaoLuc DEFAULT SYSDATETIME(),
                            HetHanLuc       DATETIME2(0)         NOT NULL,
                            DaThuHoi        BIT                  NOT NULL CONSTRAINT DF_PhienDangNhap_ThuHoi DEFAULT 0,
                            CONSTRAINT FK_PhienDangNhap_TaiKhoan FOREIGN KEY (MaTaiKhoan) REFERENCES dbo.TaiKhoanNguoiDung(MaTaiKhoan) ON DELETE CASCADE
                        );
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.MaKhoiPhucMatKhau', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.MaKhoiPhucMatKhau (
                            MaKhoiPhuc    BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_MaKhoiPhucMatKhau PRIMARY KEY,
                            MaTaiKhoan    INT                  NOT NULL,
                            MaXacNhanBam  VARCHAR(128)         NOT NULL,
                            MuoiMaXacNhan VARCHAR(64)          NOT NULL,
                            SoLanThuSai   INT                  NOT NULL CONSTRAINT DF_MaKhoiPhuc_ThuSai DEFAULT 0,
                            TaoLuc        DATETIME2(0)         NOT NULL CONSTRAINT DF_MaKhoiPhuc_TaoLuc DEFAULT SYSDATETIME(),
                            HetHanLuc     DATETIME2(0)         NOT NULL,
                            DaSuDung      BIT                  NOT NULL CONSTRAINT DF_MaKhoiPhuc_DaSuDung DEFAULT 0,
                            CONSTRAINT FK_MaKhoiPhuc_TaiKhoan FOREIGN KEY (MaTaiKhoan) REFERENCES dbo.TaiKhoanNguoiDung(MaTaiKhoan) ON DELETE CASCADE
                        );
                    END
                    ELSE
                    BEGIN
                        IF COL_LENGTH(N'dbo.MaKhoiPhucMatKhau', N'MuoiMaXacNhan') IS NULL
                            ALTER TABLE dbo.MaKhoiPhucMatKhau ADD MuoiMaXacNhan VARCHAR(64) NULL;
                        IF COL_LENGTH(N'dbo.MaKhoiPhucMatKhau', N'SoLanThuSai') IS NULL
                            ALTER TABLE dbo.MaKhoiPhucMatKhau ADD SoLanThuSai INT NOT NULL CONSTRAINT DF_MaKhoiPhuc_ThuSai DEFAULT 0;
                        IF EXISTS (
                            SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
                            WHERE TABLE_SCHEMA = N'dbo' AND TABLE_NAME = N'MaKhoiPhucMatKhau'
                              AND COLUMN_NAME = N'MaXacNhanBam' AND CHARACTER_MAXIMUM_LENGTH < 128
                        )
                            ALTER TABLE dbo.MaKhoiPhucMatKhau ALTER COLUMN MaXacNhanBam VARCHAR(128) NOT NULL;
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.DanhBaOnline', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.DanhBaOnline (
                            MaLienHe      INT IDENTITY(1,1) NOT NULL CONSTRAINT PK_DanhBaOnline PRIMARY KEY,
                            MaTaiKhoan    INT               NOT NULL,
                            TenGoiNho     NVARCHAR(120)     NOT NULL,
                            NhomLienHe    NVARCHAR(60)      NOT NULL CONSTRAINT DF_DanhBaOnline_Nhom DEFAULT N'Cá nhân',
                            DiaChiKetNoi  VARCHAR(150)      NOT NULL,
                            CongKetNoi    INT               NOT NULL CONSTRAINT DF_DanhBaOnline_Cong DEFAULT 9500
                                          CONSTRAINT CK_DanhBaOnline_Cong CHECK (CongKetNoi BETWEEN 1 AND 65535),
                            GhiChu        NVARCHAR(255)     NULL,
                            LaDungChung   BIT               NOT NULL CONSTRAINT DF_DanhBaOnline_LaDungChung DEFAULT 0,
                            LanKetNoiCuoi DATETIME2(0)      NULL,
                            NgayTao       DATETIME2(0)      NOT NULL CONSTRAINT DF_DanhBaOnline_NgayTao DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_DanhBaOnline_TaiKhoan FOREIGN KEY (MaTaiKhoan) REFERENCES dbo.TaiKhoanNguoiDung(MaTaiKhoan) ON DELETE CASCADE,
                            CONSTRAINT UQ_DanhBaOnline_TaiKhoan_DiaChi UNIQUE (MaTaiKhoan, DiaChiKetNoi, CongKetNoi)
                        );
                    END
                    ELSE
                    BEGIN
                        IF COL_LENGTH(N'dbo.DanhBaOnline', N'LaDungChung') IS NULL
                            ALTER TABLE dbo.DanhBaOnline ADD LaDungChung BIT NOT NULL CONSTRAINT DF_DanhBaOnline_LaDungChung DEFAULT 0;
                    END
                    """);

            st.execute("""
                    CREATE OR ALTER VIEW dbo.vw_LichSuPhien3NF AS
                    SELECT
                        p.MaPhien,
                        chu.TenMay        AS TenMayChu,
                        dk.TenMay         AS TenMayDieuKhien,
                        dk.LoaiThietBi    AS LoaiThietBiDieuKhien,
                        p.IpDieuKhien,
                        p.KenhTruyen,
                        q.TenCheDo        AS TenCheDoQuyen,
                        p.BatDauLuc,
                        p.KetThucLuc,
                        DATEDIFF(SECOND, p.BatDauLuc, ISNULL(p.KetThucLuc, SYSDATETIME())) AS ThoiLuongGiay,
                        p.TongByteTruyen,
                        ISNULL(p.LyDoNgatKetNoi, N'Đang hoạt động') AS TrangThaiPhien
                    FROM dbo.PhienDieuKhien p
                    INNER JOIN dbo.ThietBi chu      ON p.MaThietBiChu = chu.MaThietBi
                    INNER JOIN dbo.ThietBi dk       ON p.MaThietBiDieuKhien = dk.MaThietBi
                    INNER JOIN dbo.CheDoPhanQuyen q ON p.MaCheDo = q.MaCheDo
                    """);

            st.execute("""
                    CREATE OR ALTER VIEW dbo.vw_DanhBaOnlineChiTiet AS
                    SELECT
                        db.MaLienHe,
                        db.MaTaiKhoan,
                        tk.Email,
                        tk.HoTen          AS TenChuTaiKhoan,
                        db.TenGoiNho,
                        db.NhomLienHe,
                        db.DiaChiKetNoi,
                        db.CongKetNoi,
                        db.GhiChu,
                        db.LaDungChung,
                        db.LanKetNoiCuoi,
                        db.NgayTao
                    FROM dbo.DanhBaOnline db
                    INNER JOIN dbo.TaiKhoanNguoiDung tk ON db.MaTaiKhoan = tk.MaTaiKhoan
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.CanhBaoBatThuongAi', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.CanhBaoBatThuongAi (
                            MaCanhBao      BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_CanhBaoBatThuongAi PRIMARY KEY,
                            MaPhien        BIGINT               NULL,
                            LoaiCanhBao    VARCHAR(40)          NOT NULL,
                            MucDoRuiRo     VARCHAR(16)          NOT NULL
                                           CONSTRAINT CK_CanhBaoAi_MucDo CHECK (MucDoRuiRo IN ('THAP', 'TRUNG_BINH', 'CAO', 'NGHIEM_TRONG')),
                            DiemRuiRo      INT                  NOT NULL
                                           CONSTRAINT CK_CanhBaoAi_Diem CHECK (DiemRuiRo BETWEEN 0 AND 100),
                            NguonPhatHien  NVARCHAR(128)        NOT NULL,
                            MoTa           NVARCHAR(512)        NOT NULL,
                            HanhDongTuDong NVARCHAR(255)        NULL,
                            DaXuLy         BIT                  NOT NULL CONSTRAINT DF_CanhBaoAi_DaXuLy DEFAULT 0,
                            TaoLuc         DATETIME2(0)         NOT NULL CONSTRAINT DF_CanhBaoAi_TaoLuc DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_CanhBaoAi_Phien FOREIGN KEY (MaPhien) REFERENCES dbo.PhienDieuKhien(MaPhien) ON DELETE SET NULL
                        );
                    END
                    ELSE
                    BEGIN
                        IF EXISTS (
                            SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
                            WHERE TABLE_SCHEMA = N'dbo' AND TABLE_NAME = N'CanhBaoBatThuongAi'
                              AND COLUMN_NAME = N'NguonPhatHien' AND DATA_TYPE = N'varchar'
                        )
                            ALTER TABLE dbo.CanhBaoBatThuongAi ALTER COLUMN NguonPhatHien NVARCHAR(128) NOT NULL;
                    END
                    """);

            st.execute("""
                    IF OBJECT_ID(N'dbo.TomTatPhienAi', N'U') IS NULL
                    BEGIN
                        CREATE TABLE dbo.TomTatPhienAi (
                            MaTomTat       BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_TomTatPhienAi PRIMARY KEY,
                            MaPhien        BIGINT               NULL,
                            TenDoiTac      NVARCHAR(128)        NOT NULL,
                            NoiDungPhuDe   NVARCHAR(MAX)        NOT NULL,
                            BanTomTat      NVARCHAR(MAX)        NOT NULL,
                            DeXuatKhacPhuc NVARCHAR(1000)       NULL,
                            NguonXuLy      NVARCHAR(80)         NOT NULL,
                            TaoLuc         DATETIME2(0)         NOT NULL CONSTRAINT DF_TomTatAi_TaoLuc DEFAULT SYSDATETIME(),
                            CONSTRAINT FK_TomTatAi_Phien FOREIGN KEY (MaPhien) REFERENCES dbo.PhienDieuKhien(MaPhien) ON DELETE SET NULL
                        );
                    END
                    """);

            st.execute("""
                    CREATE OR ALTER VIEW dbo.vw_CanhBaoBaoMatMoiNhat AS
                    SELECT
                        cb.MaCanhBao, cb.MaPhien, cb.LoaiCanhBao, cb.MucDoRuiRo,
                        cb.DiemRuiRo, cb.NguonPhatHien, cb.MoTa, cb.HanhDongTuDong,
                        cb.DaXuLy, cb.TaoLuc
                    FROM dbo.CanhBaoBatThuongAi cb
                    """);

            // Đảm bảo đầy đủ các chỉ mục hiệu năng cho các bảng 3NF khi khởi tạo từ Java
            st.execute("""
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_ThietBi_Loai_LanHoatDong' AND object_id = OBJECT_ID(N'dbo.ThietBi'))
                        CREATE INDEX IX_ThietBi_Loai_LanHoatDong ON dbo.ThietBi(LoaiThietBi, LanHoatDongCuoi DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_PhienDieuKhien_BatDauLuc' AND object_id = OBJECT_ID(N'dbo.PhienDieuKhien'))
                        CREATE INDEX IX_PhienDieuKhien_BatDauLuc ON dbo.PhienDieuKhien(BatDauLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_PhienDieuKhien_ThietBiChu' AND object_id = OBJECT_ID(N'dbo.PhienDieuKhien'))
                        CREATE INDEX IX_PhienDieuKhien_ThietBiChu ON dbo.PhienDieuKhien(MaThietBiChu, BatDauLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_TinNhanPhien_MaPhien' AND object_id = OBJECT_ID(N'dbo.TinNhanPhien'))
                        CREATE INDEX IX_TinNhanPhien_MaPhien ON dbo.TinNhanPhien(MaPhien, GuiLuc ASC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_LichSuTruyenTep_HoanTatLuc' AND object_id = OBJECT_ID(N'dbo.LichSuTruyenTep'))
                        CREATE INDEX IX_LichSuTruyenTep_HoanTatLuc ON dbo.LichSuTruyenTep(HoanTatLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_NhatKyHeThong_TaoLuc' AND object_id = OBJECT_ID(N'dbo.NhatKyHeThong'))
                        CREATE INDEX IX_NhatKyHeThong_TaoLuc ON dbo.NhatKyHeThong(TaoLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_PhienDangNhap_TaiKhoan' AND object_id = OBJECT_ID(N'dbo.PhienDangNhap'))
                        CREATE INDEX IX_PhienDangNhap_TaiKhoan ON dbo.PhienDangNhap(MaTaiKhoan, DaThuHoi, HetHanLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_MaKhoiPhuc_TaiKhoan' AND object_id = OBJECT_ID(N'dbo.MaKhoiPhucMatKhau'))
                        CREATE INDEX IX_MaKhoiPhuc_TaiKhoan ON dbo.MaKhoiPhucMatKhau(MaTaiKhoan, DaSuDung, HetHanLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_DanhBaOnline_TaiKhoan_Nhom' AND object_id = OBJECT_ID(N'dbo.DanhBaOnline'))
                        CREATE INDEX IX_DanhBaOnline_TaiKhoan_Nhom ON dbo.DanhBaOnline(MaTaiKhoan, NhomLienHe, TenGoiNho);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_DanhBaOnline_DungChung' AND object_id = OBJECT_ID(N'dbo.DanhBaOnline'))
                        CREATE INDEX IX_DanhBaOnline_DungChung ON dbo.DanhBaOnline(LaDungChung, NhomLienHe, TenGoiNho);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_CanhBaoAi_TaoLuc' AND object_id = OBJECT_ID(N'dbo.CanhBaoBatThuongAi'))
                        CREATE INDEX IX_CanhBaoAi_TaoLuc ON dbo.CanhBaoBatThuongAi(DaXuLy, TaoLuc DESC);
                    IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_TomTatAi_TaoLuc' AND object_id = OBJECT_ID(N'dbo.TomTatPhienAi'))
                        CREATE INDEX IX_TomTatAi_TaoLuc ON dbo.TomTatPhienAi(TaoLuc DESC);
                    """);
        }
    }

    // =========================================================================================
    // PHÂN HỆ A: THIẾT BỊ, PHIÊN ĐIỀU KHIỂN, TIN NHẮN, TRUYỀN TỆP & NHẬT KÝ
    // =========================================================================================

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
                MERGE dbo.ThietBi WITH (HOLDLOCK) AS dich
                USING (SELECT ? AS MaDinhDanh) AS nguon
                ON dich.MaDinhDanhThietBi = nguon.MaDinhDanh
                WHEN MATCHED THEN
                    UPDATE SET TenMay = ?, HeDieuHanh = ?,
                               ChieuRongManHinh = COALESCE(?, dich.ChieuRongManHinh),
                               ChieuCaoManHinh = COALESCE(?, dich.ChieuCaoManHinh),
                               DiaChiIpCuoi = ?, LanHoatDongCuoi = SYSDATETIME()
                WHEN NOT MATCHED THEN
                    INSERT (MaDinhDanhThietBi, TenMay, LoaiThietBi, HeDieuHanh, ChieuRongManHinh, ChieuCaoManHinh, DiaChiIpCuoi)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                OUTPUT inserted.MaThietBi;
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            String safeUid = truncate(deviceUid, 96);
            String safeHost = truncate(hostname, 128);
            String safeOs = truncate(osName == null ? "Không rõ" : osName, 64);
            String safeIp = truncate(ipAddress == null ? "0.0.0.0" : ipAddress, 45);
            String safeType = normalizeDeviceType(deviceType);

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
            CheDoQuyen mode,
            String transportChannel,
            String controllerIp,
            int hostPort) {
        if (!isOnline() || hostDeviceId <= 0 || controllerDeviceId <= 0) {
            return -1L;
        }
        String sql = """
                INSERT INTO dbo.PhienDieuKhien
                    (MaUuidPhien, MaThietBiChu, MaThietBiDieuKhien, MaCheDo, KenhTruyen, IpDieuKhien, CongLangNgheChu)
                OUTPUT inserted.MaPhien
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setInt(2, hostDeviceId);
            ps.setInt(3, controllerDeviceId);
            ps.setByte(4, mode.getCode());
            ps.setString(5, normalizeChannel(transportChannel));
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

    public void updateSessionModeAsync(long sessionId, CheDoQuyen newMode) {
        if (!isOnline() || sessionId <= 0 || newMode == null) {
            return;
        }
        submitDbTask(() -> {
            String sql = "UPDATE dbo.PhienDieuKhien SET MaCheDo = ? WHERE MaPhien = ?";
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
                    UPDATE dbo.PhienDieuKhien
                    SET KetThucLuc = SYSDATETIME(), TongByteTruyen = ?, LyDoNgatKetNoi = ?
                    WHERE MaPhien = ?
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
            String sql = "INSERT INTO dbo.TinNhanPhien (MaPhien, MaThietBiGui, NoiDungTinNhan) VALUES (?, ?, ?)";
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
                    INSERT INTO dbo.LichSuTruyenTep
                        (MaPhien, MaThietBiGui, TenTep, DungLuongByte, MaBamSha256, DaXacThucToanVen)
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
            String sql = "INSERT INTO dbo.NhatKyHeThong (MaPhien, LoaiSuKien, DiemDauCuoiDoiTac, ChiTietSuKien) VALUES (?, ?, ?, ?)";
            try (Connection conn = openConnection(config.getDatabaseName());
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                if (sessionId != null && sessionId > 0) {
                    ps.setLong(1, sessionId);
                } else {
                    ps.setNull(1, Types.BIGINT);
                }
                ps.setString(2, truncate(category == null ? "Thông tin" : category, 32));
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
                    (SELECT COUNT(*) FROM dbo.ThietBi) AS SoThietBi,
                    (SELECT COUNT(*) FROM dbo.PhienDieuKhien) AS SoPhien,
                    (SELECT COUNT(*) FROM dbo.LichSuTruyenTep) AS SoTep,
                    (SELECT COUNT(*) FROM dbo.TinNhanPhien) AS SoTinNhan
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return new DbSummary(
                        true,
                        lastStatusMessage,
                        rs.getInt("SoThietBi"),
                        rs.getInt("SoPhien"),
                        rs.getInt("SoTep"),
                        rs.getInt("SoTinNhan")
                );
            }
        } catch (SQLException ex) {
            // Không khóa chết trạng thái online = false vĩnh viễn khi gặp 1 lỗi mạng tạm thời
            this.lastStatusMessage = "Lỗi truy vấn SQL tạm thời: " + ex.getMessage();
        }
        return new DbSummary(false, lastStatusMessage, 0, 0, 0, 0);
    }

    public List<SessionRow> queryRecentSessions(int limit) {
        List<SessionRow> rows = new ArrayList<>();
        if (!isOnline()) {
            return rows;
        }
        String sql = "SELECT TOP (?) * FROM dbo.vw_LichSuPhien3NF ORDER BY MaPhien DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Timestamp started = rs.getTimestamp("BatDauLuc");
                rows.add(new SessionRow(
                        rs.getLong("MaPhien"),
                        rs.getString("TenMayChu"),
                        rs.getString("TenMayDieuKhien"),
                        rs.getString("LoaiThietBiDieuKhien"),
                        rs.getString("IpDieuKhien"),
                        rs.getString("KenhTruyen"),
                        rs.getString("TenCheDoQuyen"),
                        started != null ? started.toLocalDateTime().format(TS_FMT) : "",
                        rs.getLong("ThoiLuongGiay"),
                        rs.getLong("TongByteTruyen"),
                        rs.getString("TrangThaiPhien")
                ));
            }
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
        String sql = "SELECT TOP (100) * FROM dbo.ThietBi ORDER BY LanHoatDongCuoi DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                int w = rs.getInt("ChieuRongManHinh");
                int h = rs.getInt("ChieuCaoManHinh");
                String res = (w > 0 && h > 0) ? (w + " x " + h) : "Tự động";
                Timestamp seen = rs.getTimestamp("LanHoatDongCuoi");
                rows.add(new DeviceRow(
                        rs.getInt("MaThietBi"),
                        rs.getString("TenMay"),
                        rs.getString("LoaiThietBi"),
                        rs.getString("HeDieuHanh"),
                        res,
                        rs.getString("DiaChiIpCuoi"),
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
                SELECT TOP (?)
                    t.MaTruyenTep, t.MaPhien, tb.TenMay AS TenNguoiGui,
                    t.TenTep, t.DungLuongByte, t.MaBamSha256, t.DaXacThucToanVen, t.HoanTatLuc
                FROM dbo.LichSuTruyenTep t
                INNER JOIN dbo.ThietBi tb ON t.MaThietBiGui = tb.MaThietBi
                ORDER BY t.MaTruyenTep DESC
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String sha = rs.getString("MaBamSha256");
                String shortSha = (sha != null && sha.length() >= 16) ? (sha.substring(0, 16) + "...") : sha;
                Timestamp done = rs.getTimestamp("HoanTatLuc");
                rows.add(new FileRow(
                        rs.getLong("MaTruyenTep"),
                        rs.getLong("MaPhien"),
                        rs.getString("TenNguoiGui"),
                        rs.getString("TenTep"),
                        rs.getLong("DungLuongByte"),
                        shortSha,
                        rs.getBoolean("DaXacThucToanVen"),
                        done != null ? done.toLocalDateTime().format(TS_FMT) : ""
                ));
            }
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    // =========================================================================================
    // PHÂN HỆ B: TÀI KHOẢN, ĐĂNG NHẬP, GIỮ ĐĂNG NHẬP, QUÊN MẬT KHẨU & DANH BẠ ONLINE
    // =========================================================================================

    public AuthResult registerAccount(
            String emailRaw,
            String fullNameRaw,
            char[] password,
            boolean keepSignedIn,
            String deviceName,
            String ipAddress) {
        if (!isOnline()) {
            return new AuthResult(false, "Chưa kết nối SQL Server. Vui lòng kiểm tra cấu hình CSDL.", null, null);
        }
        String email = BoMaHoaMatKhau.normalizeEmail(emailRaw);
        String fullName = fullNameRaw == null ? "" : fullNameRaw.trim();
        if (!BoMaHoaMatKhau.isValidEmail(email)) {
            return new AuthResult(false, "Địa chỉ Email không hợp lệ.", null, null);
        }
        if (fullName.length() < 2) {
            return new AuthResult(false, "Vui lòng nhập họ tên tối thiểu 2 ký tự.", null, null);
        }
        if (password == null || password.length < 6) {
            return new AuthResult(false, "Mật khẩu phải có ít nhất 6 ký tự.", null, null);
        }

        PasswordHash hashed = BoMaHoaMatKhau.hashPassword(password);
        String insertSql = """
                INSERT INTO dbo.TaiKhoanNguoiDung (Email, HoTen, MatKhauBam, MuoiMatKhau, SoVongBam, LanDangNhapCuoi)
                OUTPUT inserted.MaTaiKhoan, inserted.NgayTao
                VALUES (?, ?, ?, ?, ?, SYSDATETIME())
                """;
        try (Connection conn = openConnection(config.getDatabaseName())) {
            try (PreparedStatement checkPs = conn.prepareStatement("SELECT 1 FROM dbo.TaiKhoanNguoiDung WHERE Email = ?")) {
                checkPs.setString(1, email);
                try (ResultSet rs = checkPs.executeQuery()) {
                    if (rs.next()) {
                        return new AuthResult(false, "Email này đã được đăng ký trước đó.", null, null);
                    }
                }
            }

            int accountId = -1;
            String createdAt = LocalDateTime.now().format(TS_FMT);
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                ps.setString(1, email);
                ps.setString(2, truncate(fullName, 100));
                ps.setString(3, hashed.hashBase64());
                ps.setString(4, hashed.saltBase64());
                ps.setInt(5, hashed.iterations());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        accountId = rs.getInt(1);
                        Timestamp ts = rs.getTimestamp(2);
                        if (ts != null) {
                            createdAt = ts.toLocalDateTime().format(TS_FMT);
                        }
                    }
                }
            }
            if (accountId <= 0) {
                return new AuthResult(false, "Không thể tạo tài khoản mới.", null, null);
            }

            String token = createLoginSession(conn, accountId, keepSignedIn, deviceName, ipAddress);
            AccountInfo info = new AccountInfo(accountId, email, truncate(fullName, 100), "HOAT_DONG", createdAt, LocalDateTime.now().format(TS_FMT));
            recordAuditLogAsync(null, "Đăng ký", email, "Đăng ký tài khoản mới thành công");
            return new AuthResult(true, "Đăng ký tài khoản thành công!", info, token);
        } catch (SQLException ex) {
            if (ex.getErrorCode() == 2627 || ex.getErrorCode() == 2601) {
                return new AuthResult(false, "Email này đã được đăng ký trước đó.", null, null);
            }
            return new AuthResult(false, "Lỗi SQL Server khi đăng ký: " + ex.getMessage(), null, null);
        }
    }

    public AuthResult loginAccount(
            String emailRaw,
            char[] password,
            boolean keepSignedIn,
            String deviceName,
            String ipAddress) {
        if (!isOnline()) {
            return new AuthResult(false, "Chưa kết nối SQL Server. Vui lòng kiểm tra cấu hình CSDL.", null, null);
        }
        String email = BoMaHoaMatKhau.normalizeEmail(emailRaw);
        if (!BoMaHoaMatKhau.isValidEmail(email)) {
            return new AuthResult(false, "Vui lòng nhập địa chỉ Email hợp lệ.", null, null);
        }
        if (password == null || password.length == 0) {
            return new AuthResult(false, "Vui lòng nhập mật khẩu.", null, null);
        }

        String selectSql = """
                SELECT MaTaiKhoan, Email, HoTen, MatKhauBam, MuoiMatKhau, SoVongBam,
                       TrangThai, SoLanDangNhapSai, KhoaDenLuc, NgayTao, LanDangNhapCuoi,
                       CASE WHEN KhoaDenLuc IS NOT NULL AND KhoaDenLuc > SYSDATETIME()
                            THEN DATEDIFF(SECOND, SYSDATETIME(), KhoaDenLuc) ELSE 0 END AS ConLaiGiay
                FROM dbo.TaiKhoanNguoiDung
                WHERE Email = ?
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(selectSql)) {
            ps.setString(1, email);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    // Cân bằng thời gian xử lý PBKDF2 để chống dò tài khoản qua timing attack
                    BoMaHoaMatKhau.verifyPassword(password, DUMMY_PASSWORD_HASH, DUMMY_PASSWORD_SALT, BoMaHoaMatKhau.DEFAULT_ITERATIONS);
                    return new AuthResult(false, "Email hoặc mật khẩu không đúng.", null, null);
                }

                int accountId = rs.getInt("MaTaiKhoan");
                String fullName = rs.getString("HoTen");
                String hash = rs.getString("MatKhauBam");
                String salt = rs.getString("MuoiMatKhau");
                int iterations = rs.getInt("SoVongBam");
                String status = rs.getString("TrangThai");
                long remainingLockSec = rs.getLong("ConLaiGiay");
                Timestamp createdTs = rs.getTimestamp("NgayTao");

                if ("TAM_KHOA".equalsIgnoreCase(status)) {
                    return new AuthResult(false, "Tài khoản đang bị tạm khóa.", null, null);
                }
                if (remainingLockSec > 0) {
                    long mins = Math.max(1L, (remainingLockSec + 59L) / 60L);
                    return new AuthResult(false, "Tài khoản tạm khóa do nhập sai nhiều lần. Vui lòng thử lại sau khoảng " + mins + " phút.", null, null);
                }

                boolean matched = BoMaHoaMatKhau.verifyPassword(password, hash, salt, iterations);
                if (!matched) {
                    // Tăng nguyên tử bằng giờ SQL Server; nếu khóa cũ đã hết hạn thì reset chu kỳ về 1
                    String atomicFailSql = """
                            UPDATE dbo.TaiKhoanNguoiDung
                            SET SoLanDangNhapSai = CASE
                                    WHEN KhoaDenLuc IS NOT NULL AND KhoaDenLuc <= SYSDATETIME() THEN 1
                                    ELSE SoLanDangNhapSai + 1
                                END,
                                KhoaDenLuc = CASE
                                    WHEN (CASE WHEN KhoaDenLuc IS NOT NULL AND KhoaDenLuc <= SYSDATETIME() THEN 1 ELSE SoLanDangNhapSai + 1 END) >= ?
                                    THEN DATEADD(MINUTE, ?, SYSDATETIME())
                                    ELSE NULL
                                END
                            OUTPUT inserted.SoLanDangNhapSai
                            WHERE MaTaiKhoan = ?
                            """;
                    int nextFails = 1;
                    try (PreparedStatement upd = conn.prepareStatement(atomicFailSql)) {
                        upd.setInt(1, MAX_FAILED_LOGIN_ATTEMPTS);
                        upd.setInt(2, LOCKOUT_MINUTES);
                        upd.setInt(3, accountId);
                        try (ResultSet updRs = upd.executeQuery()) {
                            if (updRs.next()) {
                                nextFails = updRs.getInt(1);
                            }
                        }
                    }
                    if (nextFails >= MAX_FAILED_LOGIN_ATTEMPTS) {
                        recordAuditLogAsync(null, "Bảo mật", email, "Tạm khóa đăng nhập " + LOCKOUT_MINUTES + " phút do sai mật khẩu " + nextFails + " lần");
                        return new AuthResult(false, "Bạn đã nhập sai " + MAX_FAILED_LOGIN_ATTEMPTS + " lần. Tài khoản tạm khóa " + LOCKOUT_MINUTES + " phút.", null, null);
                    }
                    return new AuthResult(false, "Email hoặc mật khẩu không đúng.", null, null);
                }

                if (iterations < BoMaHoaMatKhau.DEFAULT_ITERATIONS) {
                    // Tự động nâng cấp số vòng băm mật khẩu lên chuẩn OWASP mới (600.000) khi đăng nhập thành công
                    PasswordHash upgraded = BoMaHoaMatKhau.hashPassword(password);
                    try (PreparedStatement upd = conn.prepareStatement(
                            "UPDATE dbo.TaiKhoanNguoiDung SET MatKhauBam = ?, MuoiMatKhau = ?, SoVongBam = ?, SoLanDangNhapSai = 0, KhoaDenLuc = NULL, LanDangNhapCuoi = SYSDATETIME() WHERE MaTaiKhoan = ?")) {
                        upd.setString(1, upgraded.hashBase64());
                        upd.setString(2, upgraded.saltBase64());
                        upd.setInt(3, upgraded.iterations());
                        upd.setInt(4, accountId);
                        upd.executeUpdate();
                    }
                } else {
                    try (PreparedStatement upd = conn.prepareStatement(
                            "UPDATE dbo.TaiKhoanNguoiDung SET SoLanDangNhapSai = 0, KhoaDenLuc = NULL, LanDangNhapCuoi = SYSDATETIME() WHERE MaTaiKhoan = ?")) {
                        upd.setInt(1, accountId);
                        upd.executeUpdate();
                    }
                }

                String token = createLoginSession(conn, accountId, keepSignedIn, deviceName, ipAddress);
                AccountInfo info = new AccountInfo(
                        accountId,
                        email,
                        fullName,
                        status,
                        createdTs != null ? createdTs.toLocalDateTime().format(TS_FMT) : "",
                        LocalDateTime.now().format(TS_FMT)
                );
                recordAuditLogAsync(null, "Đăng nhập", email, "Đăng nhập thành công trên máy " + truncate(deviceName, 64));
                return new AuthResult(true, "Đăng nhập thành công!", info, token);
            }
        } catch (SQLException ex) {
            return new AuthResult(false, "Lỗi SQL Server khi đăng nhập: " + ex.getMessage(), null, null);
        }
    }

    public AuthResult resumeSessionByToken(String rawToken) {
        if (!isOnline() || rawToken == null || rawToken.isBlank()) {
            return new AuthResult(false, "Không có phiên đăng nhập đã lưu.", null, null);
        }
        String tokenHash = BoMaHoaMatKhau.sha256Hex(rawToken.trim());
        String sql = """
                SELECT tk.MaTaiKhoan, tk.Email, tk.HoTen, tk.TrangThai, tk.NgayTao, tk.LanDangNhapCuoi
                FROM dbo.PhienDangNhap pdn
                INNER JOIN dbo.TaiKhoanNguoiDung tk ON pdn.MaTaiKhoan = tk.MaTaiKhoan
                WHERE pdn.MaTokenBam = ?
                  AND pdn.DaThuHoi = 0
                  AND pdn.GiuDangNhap = 1
                  AND pdn.HetHanLuc > SYSDATETIME()
                  AND tk.TrangThai = 'HOAT_DONG'
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp created = rs.getTimestamp("NgayTao");
                    Timestamp lastLogin = rs.getTimestamp("LanDangNhapCuoi");
                    AccountInfo info = new AccountInfo(
                            rs.getInt("MaTaiKhoan"),
                            rs.getString("Email"),
                            rs.getString("HoTen"),
                            rs.getString("TrangThai"),
                            created != null ? created.toLocalDateTime().format(TS_FMT) : "",
                            lastLogin != null ? lastLogin.toLocalDateTime().format(TS_FMT) : ""
                    );
                    return new AuthResult(true, "Đã tự động khôi phục phiên đăng nhập.", info, rawToken.trim());
                }
            }
        } catch (SQLException ignored) {
        }
        return new AuthResult(false, "Phiên đăng nhập đã hết hạn hoặc đã đăng xuất.", null, null);
    }

    public void revokeSessionToken(String rawToken) {
        if (!isOnline() || rawToken == null || rawToken.isBlank()) {
            return;
        }
        String tokenHash = BoMaHoaMatKhau.sha256Hex(rawToken.trim());
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE dbo.PhienDangNhap SET DaThuHoi = 1 WHERE MaTokenBam = ?")) {
            ps.setString(1, tokenHash);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public ResetCodeResult createPasswordResetCode(String emailRaw) {
        if (!isOnline()) {
            return new ResetCodeResult(false, "Chưa kết nối SQL Server.", null);
        }
        // Không trả mã OTP trực tiếp lên giao diện khi dùng CSDL online chung để tránh đặt lại mật khẩu hộ tài khoản khác
        if (!config.isLocalHost()) {
            return new ResetCodeResult(
                    false,
                    "Đang dùng CSDL online chung (chưa cấu hình máy chủ gửi email SMTP) nên tạm khóa chức năng tạo mã OTP trực tiếp để bảo vệ tài khoản. Vui lòng liên hệ quản trị viên.",
                    null
            );
        }
        String email = BoMaHoaMatKhau.normalizeEmail(emailRaw);
        if (!BoMaHoaMatKhau.isValidEmail(email)) {
            return new ResetCodeResult(false, "Vui lòng nhập địa chỉ Email hợp lệ.", null);
        }
        try (Connection conn = openConnection(config.getDatabaseName())) {
            conn.setAutoCommit(false);
            try {
                int accountId = -1;
                try (PreparedStatement ps = conn.prepareStatement("SELECT MaTaiKhoan FROM dbo.TaiKhoanNguoiDung WHERE Email = ?")) {
                    ps.setString(1, email);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            accountId = rs.getInt(1);
                        }
                    }
                }
                if (accountId <= 0) {
                    conn.rollback();
                    return new ResetCodeResult(false, "Không tìm thấy tài khoản với địa chỉ Email này.", null);
                }

                // Vô hiệu hóa các mã khôi phục cũ chưa sử dụng và tạo mã mới trong cùng 1 giao dịch nguyên tử
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dbo.MaKhoiPhucMatKhau SET DaSuDung = 1 WHERE MaTaiKhoan = ? AND DaSuDung = 0")) {
                    ps.setInt(1, accountId);
                    ps.executeUpdate();
                }

                String otp = BoMaHoaMatKhau.generateSixDigitOtp();
                PasswordHash otpHashed = BoMaHoaMatKhau.hashOtp(otp);
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO dbo.MaKhoiPhucMatKhau (MaTaiKhoan, MaXacNhanBam, MuoiMaXacNhan, SoLanThuSai, HetHanLuc)
                        VALUES (?, ?, ?, 0, DATEADD(MINUTE, ?, SYSDATETIME()))
                        """)) {
                    ps.setInt(1, accountId);
                    ps.setString(2, otpHashed.hashBase64());
                    ps.setString(3, otpHashed.saltBase64());
                    ps.setInt(4, OTP_EXPIRY_MINUTES);
                    ps.executeUpdate();
                }
                conn.commit();
                recordAuditLogAsync(null, "Bảo mật", email, "Đã tạo mã khôi phục mật khẩu (hết hạn sau " + OTP_EXPIRY_MINUTES + " phút)");
                return new ResetCodeResult(
                        true,
                        "Đã tạo mã khôi phục có hiệu lực " + OTP_EXPIRY_MINUTES + " phút.",
                        otp
                );
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            return new ResetCodeResult(false, "Lỗi SQL Server: " + ex.getMessage(), null);
        }
    }

    public ActionResult resetPasswordWithCode(String emailRaw, String otpRaw, char[] newPassword) {
        if (!isOnline()) {
            return new ActionResult(false, "Chưa kết nối SQL Server.");
        }
        String email = BoMaHoaMatKhau.normalizeEmail(emailRaw);
        String otp = otpRaw == null ? "" : otpRaw.replaceAll("\\s+", "");
        if (!BoMaHoaMatKhau.isValidEmail(email)) {
            return new ActionResult(false, "Địa chỉ Email không hợp lệ.");
        }
        if (otp.length() != 6) {
            return new ActionResult(false, "Mã khôi phục gồm đúng 6 chữ số.");
        }
        if (newPassword == null || newPassword.length < 6) {
            return new ActionResult(false, "Mật khẩu mới phải có ít nhất 6 ký tự.");
        }

        try (Connection conn = openConnection(config.getDatabaseName())) {
            conn.setAutoCommit(false);
            try {
                int accountId = -1;
                long resetId = -1L;
                String storedHash = null;
                String storedSalt = null;
                int otpFails = 0;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT TOP (1) tk.MaTaiKhoan, mk.MaKhoiPhuc, mk.MaXacNhanBam, mk.MuoiMaXacNhan, mk.SoLanThuSai
                        FROM dbo.TaiKhoanNguoiDung tk
                        INNER JOIN dbo.MaKhoiPhucMatKhau mk WITH (UPDLOCK, ROWLOCK, HOLDLOCK) ON tk.MaTaiKhoan = mk.MaTaiKhoan
                        WHERE tk.Email = ? AND mk.DaSuDung = 0 AND mk.SoLanThuSai < ? AND mk.HetHanLuc > SYSDATETIME()
                        ORDER BY mk.MaKhoiPhuc DESC
                        """)) {
                    ps.setString(1, email);
                    ps.setInt(2, MAX_FAILED_OTP_ATTEMPTS);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            accountId = rs.getInt(1);
                            resetId = rs.getLong(2);
                            storedHash = rs.getString(3);
                            storedSalt = rs.getString(4);
                            otpFails = rs.getInt(5);
                        }
                    }
                }
                if (accountId <= 0 || storedSalt == null || storedSalt.isBlank()) {
                    conn.rollback();
                    return new ActionResult(false, "Mã khôi phục không đúng hoặc đã hết hạn.");
                }
                if (!BoMaHoaMatKhau.verifyOtp(otp, storedHash, storedSalt)) {
                    int nextFails = otpFails + 1;
                    boolean invalidate = nextFails >= MAX_FAILED_OTP_ATTEMPTS;
                    try (PreparedStatement ps = conn.prepareStatement(invalidate
                            ? "UPDATE dbo.MaKhoiPhucMatKhau SET SoLanThuSai = ?, DaSuDung = 1 WHERE MaKhoiPhuc = ?"
                            : "UPDATE dbo.MaKhoiPhucMatKhau SET SoLanThuSai = ? WHERE MaKhoiPhuc = ?")) {
                        ps.setInt(1, nextFails);
                        ps.setLong(2, resetId);
                        ps.executeUpdate();
                    }
                    conn.commit();
                    return new ActionResult(false, invalidate
                            ? "Bạn đã nhập sai mã khôi phục quá " + MAX_FAILED_OTP_ATTEMPTS + " lần. Mã đã bị hủy, vui lòng tạo mã mới."
                            : "Mã khôi phục không đúng. Còn " + (MAX_FAILED_OTP_ATTEMPTS - nextFails) + " lần thử.");
                }

                PasswordHash hashed = BoMaHoaMatKhau.hashPassword(newPassword);
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE dbo.TaiKhoanNguoiDung
                        SET MatKhauBam = ?, MuoiMatKhau = ?, SoVongBam = ?, SoLanDangNhapSai = 0, KhoaDenLuc = NULL
                        WHERE MaTaiKhoan = ?
                        """)) {
                    ps.setString(1, hashed.hashBase64());
                    ps.setString(2, hashed.saltBase64());
                    ps.setInt(3, hashed.iterations());
                    ps.setInt(4, accountId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dbo.MaKhoiPhucMatKhau SET DaSuDung = 1 WHERE MaKhoiPhuc = ?")) {
                    ps.setLong(1, resetId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dbo.PhienDangNhap SET DaThuHoi = 1 WHERE MaTaiKhoan = ?")) {
                    ps.setInt(1, accountId);
                    ps.executeUpdate();
                }
                conn.commit();
                recordAuditLogAsync(null, "Bảo mật", email, "Đã đặt lại mật khẩu bằng mã khôi phục");
                return new ActionResult(true, "Đặt lại mật khẩu thành công! Vui lòng đăng nhập bằng mật khẩu mới.");
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            return new ActionResult(false, "Lỗi SQL Server khi đặt lại mật khẩu: " + ex.getMessage());
        }
    }

    public ActionResult changePassword(int accountId, char[] currentPassword, char[] newPassword) {
        if (!isOnline() || accountId <= 0) {
            return new ActionResult(false, "Chưa đăng nhập hoặc mất kết nối SQL Server.");
        }
        if (newPassword == null || newPassword.length < 6) {
            return new ActionResult(false, "Mật khẩu mới phải có ít nhất 6 ký tự.");
        }
        try (Connection conn = openConnection(config.getDatabaseName())) {
            String hash;
            String salt;
            int iterations;
            String email;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT Email, MatKhauBam, MuoiMatKhau, SoVongBam FROM dbo.TaiKhoanNguoiDung WHERE MaTaiKhoan = ?")) {
                ps.setInt(1, accountId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new ActionResult(false, "Không tìm thấy tài khoản.");
                    }
                    email = rs.getString("Email");
                    hash = rs.getString("MatKhauBam");
                    salt = rs.getString("MuoiMatKhau");
                    iterations = rs.getInt("SoVongBam");
                }
            }
            if (!BoMaHoaMatKhau.verifyPassword(currentPassword, hash, salt, iterations)) {
                return new ActionResult(false, "Mật khẩu hiện tại không đúng.");
            }
            PasswordHash next = BoMaHoaMatKhau.hashPassword(newPassword);
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dbo.TaiKhoanNguoiDung SET MatKhauBam = ?, MuoiMatKhau = ?, SoVongBam = ?, SoLanDangNhapSai = 0, KhoaDenLuc = NULL WHERE MaTaiKhoan = ?")) {
                    ps.setString(1, next.hashBase64());
                    ps.setString(2, next.saltBase64());
                    ps.setInt(3, next.iterations());
                    ps.setInt(4, accountId);
                    ps.executeUpdate();
                }
                // Thu hồi các phiên đăng nhập cũ sau khi đổi mật khẩu
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dbo.PhienDangNhap SET DaThuHoi = 1 WHERE MaTaiKhoan = ?")) {
                    ps.setInt(1, accountId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
            recordAuditLogAsync(null, "Bảo mật", email, "Đã thay đổi mật khẩu tài khoản");
            return new ActionResult(true, "Đổi mật khẩu thành công!");
        } catch (SQLException ex) {
            return new ActionResult(false, "Lỗi SQL Server: " + ex.getMessage());
        }
    }

    public List<ContactRow> queryOnlineContacts(int accountId) {
        List<ContactRow> rows = new ArrayList<>();
        if (!isOnline() || accountId <= 0) {
            return rows;
        }
        String sql = """
                SELECT MaLienHe, MaTaiKhoan, TenChuTaiKhoan, TenGoiNho, NhomLienHe, DiaChiKetNoi, CongKetNoi, GhiChu, LaDungChung, LanKetNoiCuoi
                FROM dbo.vw_DanhBaOnlineChiTiet
                WHERE MaTaiKhoan = ? OR LaDungChung = 1
                ORDER BY LaDungChung DESC, NhomLienHe ASC, TenGoiNho ASC
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp last = rs.getTimestamp("LanKetNoiCuoi");
                    String owner = rs.getString("TenChuTaiKhoan");
                    rows.add(new ContactRow(
                            rs.getInt("MaLienHe"),
                            rs.getInt("MaTaiKhoan"),
                            rs.getString("TenGoiNho"),
                            rs.getString("NhomLienHe"),
                            rs.getString("DiaChiKetNoi"),
                            rs.getInt("CongKetNoi"),
                            rs.getString("GhiChu") == null ? "" : rs.getString("GhiChu"),
                            last != null ? last.toLocalDateTime().format(TS_FMT) : "Chưa kết nối",
                            rs.getBoolean("LaDungChung"),
                            owner == null ? "" : owner
                    ));
                }
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    public ActionResult addOnlineContact(int accountId, String alias, String groupName, String address, int port, String note) {
        return addOnlineContact(accountId, alias, groupName, address, port, note, false);
    }

    public ActionResult addOnlineContact(int accountId, String alias, String groupName, String address, int port, String note, boolean shared) {
        if (!isOnline() || accountId <= 0) {
            return new ActionResult(false, "Chưa đăng nhập hoặc mất kết nối SQL Server.");
        }
        String safeAlias = alias == null ? "" : alias.trim();
        String safeAddr = address == null ? "" : address.trim();
        String safeGroup = (groupName == null || groupName.isBlank()) ? "Cá nhân" : groupName.trim();
        if (safeAlias.isEmpty()) {
            return new ActionResult(false, "Vui lòng nhập tên gợi nhớ cho máy tính.");
        }
        if (safeAddr.isEmpty()) {
            return new ActionResult(false, "Vui lòng nhập địa chỉ IP hoặc mã xuyên mạng.");
        }
        if (port < 1 || port > 65535) {
            return new ActionResult(false, "Cổng kết nối phải nằm trong khoảng 1 - 65535.");
        }
        String sql = """
                INSERT INTO dbo.DanhBaOnline (MaTaiKhoan, TenGoiNho, NhomLienHe, DiaChiKetNoi, CongKetNoi, GhiChu, LaDungChung)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, accountId);
            ps.setString(2, truncate(safeAlias, 120));
            ps.setString(3, truncate(safeGroup, 60));
            ps.setString(4, truncate(safeAddr, 150));
            ps.setInt(5, port);
            ps.setString(6, note == null || note.isBlank() ? null : truncate(note.trim(), 255));
            ps.setBoolean(7, shared);
            ps.executeUpdate();
            return new ActionResult(true, shared
                    ? "Đã thêm máy \"" + safeAlias + "\" vào danh bạ dùng chung cho nhóm."
                    : "Đã thêm máy \"" + safeAlias + "\" vào danh bạ cá nhân.");
        } catch (SQLException ex) {
            if (ex.getErrorCode() == 2627 || ex.getErrorCode() == 2601) {
                return new ActionResult(false, "Địa chỉ và cổng này đã tồn tại trong danh bạ của bạn.");
            }
            return new ActionResult(false, "Lỗi SQL Server: " + ex.getMessage());
        }
    }

    public ActionResult updateOnlineContact(int accountId, int contactId, String alias, String groupName, String address, int port, String note) {
        return updateOnlineContact(accountId, contactId, alias, groupName, address, port, note, false);
    }

    public ActionResult updateOnlineContact(int accountId, int contactId, String alias, String groupName, String address, int port, String note, boolean shared) {
        if (!isOnline() || accountId <= 0 || contactId <= 0) {
            return new ActionResult(false, "Không hợp lệ hoặc mất kết nối SQL Server.");
        }
        String safeAlias = alias == null ? "" : alias.trim();
        String safeAddr = address == null ? "" : address.trim();
        String safeGroup = (groupName == null || groupName.isBlank()) ? "Cá nhân" : groupName.trim();
        if (safeAlias.isEmpty() || safeAddr.isEmpty()) {
            return new ActionResult(false, "Tên gợi nhớ và địa chỉ kết nối không được để trống.");
        }
        if (port < 1 || port > 65535) {
            return new ActionResult(false, "Cổng kết nối phải nằm trong khoảng 1 - 65535.");
        }
        String sql = """
                UPDATE dbo.DanhBaOnline
                SET TenGoiNho = ?, NhomLienHe = ?, DiaChiKetNoi = ?, CongKetNoi = ?, GhiChu = ?, LaDungChung = ?
                WHERE MaLienHe = ? AND MaTaiKhoan = ?
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, truncate(safeAlias, 120));
            ps.setString(2, truncate(safeGroup, 60));
            ps.setString(3, truncate(safeAddr, 150));
            ps.setInt(4, port);
            ps.setString(5, note == null || note.isBlank() ? null : truncate(note.trim(), 255));
            ps.setBoolean(6, shared);
            ps.setInt(7, contactId);
            ps.setInt(8, accountId);
            int affected = ps.executeUpdate();
            return affected > 0
                    ? new ActionResult(true, "Đã cập nhật thông tin máy trong danh bạ.")
                    : new ActionResult(false, "Chỉ người tạo liên hệ này mới có quyền chỉnh sửa.");
        } catch (SQLException ex) {
            if (ex.getErrorCode() == 2627 || ex.getErrorCode() == 2601) {
                return new ActionResult(false, "Địa chỉ và cổng này đã trùng với một máy khác trong danh bạ.");
            }
            return new ActionResult(false, "Lỗi SQL Server: " + ex.getMessage());
        }
    }

    public ActionResult deleteOnlineContact(int accountId, int contactId) {
        if (!isOnline() || accountId <= 0 || contactId <= 0) {
            return new ActionResult(false, "Không hợp lệ hoặc mất kết nối SQL Server.");
        }
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM dbo.DanhBaOnline WHERE MaLienHe = ? AND MaTaiKhoan = ?")) {
            ps.setInt(1, contactId);
            ps.setInt(2, accountId);
            int affected = ps.executeUpdate();
            return affected > 0
                    ? new ActionResult(true, "Đã xóa máy khỏi danh sách thiết bị.")
                    : new ActionResult(false, "Chỉ người tạo liên hệ này mới có quyền xóa.");
        } catch (SQLException ex) {
            return new ActionResult(false, "Lỗi SQL Server: " + ex.getMessage());
        }
    }

    public void markContactConnectedSync(int accountId, String address, int port) {
        if (!isOnline() || accountId <= 0 || address == null || address.isBlank()) {
            return;
        }
        String sql = """
                UPDATE dbo.DanhBaOnline
                SET LanKetNoiCuoi = SYSDATETIME()
                WHERE (MaTaiKhoan = ? OR LaDungChung = 1) AND DiaChiKetNoi = ? AND CongKetNoi = ?
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, accountId);
            ps.setString(2, truncate(address.trim(), 150));
            ps.setInt(3, port);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public void markContactConnectedAsync(int accountId, String address, int port) {
        if (!isOnline() || accountId <= 0 || address == null || address.isBlank()) {
            return;
        }
        submitDbTask(() -> markContactConnectedSync(accountId, address, port));
    }

    public boolean deleteAccountForTest(String emailRaw) {
        if (!isOnline()) {
            return false;
        }
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement("DELETE FROM dbo.TaiKhoanNguoiDung WHERE Email = ?")) {
            ps.setString(1, BoMaHoaMatKhau.normalizeEmail(emailRaw));
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            return false;
        }
    }

    // =========================================================================================
    // PHÂN HỆ C: CẢNH BÁO BẤT THƯỜNG AI & PHỤ ĐỀ / TÓM TẮT PHIÊN HỖ TRỢ
    // =========================================================================================

    public long recordAnomalyAlertSync(
            Long sessionId,
            String alertType,
            String severity,
            int riskScore,
            String source,
            String description,
            String autoAction) {
        if (!isOnline()) {
            return -1L;
        }
        String normSev = severity == null ? "" : severity.toUpperCase(java.util.Locale.ROOT);
        String safeSeverity = switch (normSev) {
            case "NGHIEM_TRONG", "CAO", "TRUNG_BINH", "THAP" -> normSev;
            default -> "THAP";
        };
        int clampedScore = Math.max(0, Math.min(100, riskScore));
        String sql = """
                INSERT INTO dbo.CanhBaoBatThuongAi
                    (MaPhien, LoaiCanhBao, MucDoRuiRo, DiemRuiRo, NguonPhatHien, MoTa, HanhDongTuDong)
                OUTPUT inserted.MaCanhBao
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (sessionId != null && sessionId > 0) {
                ps.setLong(1, sessionId);
            } else {
                ps.setNull(1, Types.BIGINT);
            }
            ps.setString(2, truncate(alertType == null ? "KHAC" : alertType, 40));
            ps.setString(3, safeSeverity);
            ps.setInt(4, clampedScore);
            ps.setString(5, truncate(source == null ? "-" : source, 128));
            ps.setString(6, truncate(description == null ? "" : description, 512));
            ps.setString(7, (autoAction == null || autoAction.isBlank()) ? null : truncate(autoAction, 255));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (SQLException ignored) {
        }
        return -1L;
    }

    public List<AnomalyAlertRow> queryAnomalyAlerts(int limit) {
        List<AnomalyAlertRow> rows = new ArrayList<>();
        if (!isOnline()) {
            return rows;
        }
        String sql = "SELECT TOP (?) * FROM dbo.vw_CanhBaoBaoMatMoiNhat ORDER BY MaCanhBao DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long sId = rs.getLong("MaPhien");
                    Long sessionObj = rs.wasNull() ? null : sId;
                    Timestamp ts = rs.getTimestamp("TaoLuc");
                    rows.add(new AnomalyAlertRow(
                            rs.getLong("MaCanhBao"),
                            sessionObj,
                            rs.getString("LoaiCanhBao"),
                            rs.getString("MucDoRuiRo"),
                            rs.getInt("DiemRuiRo"),
                            rs.getString("NguonPhatHien"),
                            rs.getString("MoTa"),
                            rs.getString("HanhDongTuDong") == null ? "" : rs.getString("HanhDongTuDong"),
                            rs.getBoolean("DaXuLy"),
                            ts != null ? ts.toLocalDateTime().format(TS_FMT) : ""
                    ));
                }
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    public boolean markAnomalyAlertResolved(long alertId, boolean resolved) {
        if (!isOnline() || alertId <= 0) {
            return false;
        }
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE dbo.CanhBaoBatThuongAi SET DaXuLy = ? WHERE MaCanhBao = ?")) {
            ps.setBoolean(1, resolved);
            ps.setLong(2, alertId);
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            return false;
        }
    }

    public boolean deleteAnomalyAlertForTest(long alertId) {
        if (!isOnline() || alertId <= 0) {
            return false;
        }
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM dbo.CanhBaoBatThuongAi WHERE MaCanhBao = ?")) {
            ps.setLong(1, alertId);
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            return false;
        }
    }

    public List<String> queryAuditEventsForScan(int limit) {
        List<String> lines = new ArrayList<>();
        if (!isOnline()) {
            return lines;
        }
        String sql = "SELECT TOP (?) LoaiSuKien, DiemDauCuoiDoiTac, ChiTietSuKien, TaoLuc FROM dbo.NhatKyHeThong ORDER BY MaNhatKy DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp ts = rs.getTimestamp("TaoLuc");
                    String timeStr = ts != null ? ts.toLocalDateTime().format(TS_FMT) : "";
                    lines.add(timeStr + "\t" + rs.getString("LoaiSuKien")
                            + "\t" + rs.getString("DiemDauCuoiDoiTac")
                            + "\t" + rs.getString("ChiTietSuKien"));
                }
            }
        } catch (SQLException ignored) {
        }
        return lines;
    }

    public long saveSessionSummarySync(
            Long sessionId,
            String peerName,
            String transcript,
            String summary,
            String recommendations,
            String engineSource) {
        if (!isOnline()) {
            return -1L;
        }
        String sql = """
                INSERT INTO dbo.TomTatPhienAi
                    (MaPhien, TenDoiTac, NoiDungPhuDe, BanTomTat, DeXuatKhacPhuc, NguonXuLy)
                OUTPUT inserted.MaTomTat
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (sessionId != null && sessionId > 0) {
                ps.setLong(1, sessionId);
            } else {
                ps.setNull(1, Types.BIGINT);
            }
            ps.setString(2, truncate(peerName == null || peerName.isBlank() ? "Phiên hỗ trợ" : peerName, 128));
            ps.setString(3, transcript == null ? "" : transcript);
            ps.setString(4, summary == null ? "" : summary);
            ps.setString(5, recommendations == null ? "" : truncate(recommendations, 1000));
            ps.setString(6, truncate(engineSource == null ? "CucBo_TrichRut" : engineSource, 80));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (SQLException ignored) {
        }
        return -1L;
    }

    public List<SessionSummaryRow> querySessionSummaries(int limit) {
        List<SessionSummaryRow> rows = new ArrayList<>();
        if (!isOnline()) {
            return rows;
        }
        String sql = "SELECT TOP (?) * FROM dbo.TomTatPhienAi ORDER BY MaTomTat DESC";
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long sId = rs.getLong("MaPhien");
                    Long sessionObj = rs.wasNull() ? null : sId;
                    Timestamp ts = rs.getTimestamp("TaoLuc");
                    rows.add(new SessionSummaryRow(
                            rs.getLong("MaTomTat"),
                            sessionObj,
                            rs.getString("TenDoiTac"),
                            rs.getString("NoiDungPhuDe"),
                            rs.getString("BanTomTat"),
                            rs.getString("DeXuatKhacPhuc") == null ? "" : rs.getString("DeXuatKhacPhuc"),
                            rs.getString("NguonXuLy"),
                            ts != null ? ts.toLocalDateTime().format(TS_FMT) : ""
                    ));
                }
            }
        } catch (SQLException ignored) {
        }
        return rows;
    }

    public boolean deleteSessionSummaryForTest(long summaryId) {
        if (!isOnline() || summaryId <= 0) {
            return false;
        }
        try (Connection conn = openConnection(config.getDatabaseName());
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM dbo.TomTatPhienAi WHERE MaTomTat = ?")) {
            ps.setLong(1, summaryId);
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            return false;
        }
    }

    private String createLoginSession(
            Connection conn,
            int accountId,
            boolean keepSignedIn,
            String deviceName,
            String ipAddress) throws SQLException {
        String rawToken = BoMaHoaMatKhau.generateSessionToken();
        String tokenHash = BoMaHoaMatKhau.sha256Hex(rawToken);
        String sql = keepSignedIn
                ? """
                  INSERT INTO dbo.PhienDangNhap (MaTaiKhoan, MaTokenBam, TenThietBi, DiaChiIp, GiuDangNhap, HetHanLuc)
                  VALUES (?, ?, ?, ?, 1, DATEADD(DAY, ?, SYSDATETIME()))
                  """
                : """
                  INSERT INTO dbo.PhienDangNhap (MaTaiKhoan, MaTokenBam, TenThietBi, DiaChiIp, GiuDangNhap, HetHanLuc)
                  VALUES (?, ?, ?, ?, 0, DATEADD(HOUR, ?, SYSDATETIME()))
                  """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, accountId);
            ps.setString(2, tokenHash);
            ps.setString(3, truncate(deviceName == null ? "May-tinh" : deviceName, 128));
            ps.setString(4, truncate(ipAddress == null ? "127.0.0.1" : ipAddress, 45));
            ps.setInt(5, keepSignedIn ? REMEMBER_ME_DAYS : NORMAL_SESSION_HOURS);
            ps.executeUpdate();
        }
        return rawToken;
    }

    public void shutdown() {
        dbWorker.shutdown();
        try {
            dbWorker.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String normalizeDeviceType(String deviceType) {
        if ("DI_DONG_WEB".equalsIgnoreCase(deviceType) || "MOBILE_WEB".equalsIgnoreCase(deviceType)) {
            return "DI_DONG_WEB";
        }
        return "MAY_TINH";
    }

    private static String normalizeChannel(String transportChannel) {
        if ("HTTP_WS_DI_DONG".equalsIgnoreCase(transportChannel) || "HTTP_WS_MOBILE".equalsIgnoreCase(transportChannel)) {
            return "HTTP_WS_DI_DONG";
        }
        return "TCP_UDP_MAY_TINH";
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
        return name == null ? "DieuKhienTuXaDB" : name.replaceAll("[^A-Za-z0-9_]", "");
    }
}
