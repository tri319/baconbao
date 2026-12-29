-- =========================================================================================
-- ĐIỀU KHIỂN TỪ XA - KỊCH BẢN TẠO BẢNG & VIEW CHUẨN 3NF CHO SQL SERVER ONLINE (MONSTERASP.NET)
-- Lưu ý:
--   1. Không chứa lệnh CREATE DATABASE hoặc USE [ten_db], vì MonsterASP.NET tạo sẵn database
--      (ví dụ: db12345). Hãy chọn đúng database đó trong SSMS / trình truy vấn rồi mới chạy.
--   2. Hỗ trợ cả danh bạ cá nhân (LaDungChung = 0) lẫn danh bạ dùng chung cho nhóm (LaDungChung = 1).
--   3. Có thể chạy lại nhiều lần an toàn (idempotent).
-- =========================================================================================

-- =========================================================================================
-- PHẦN A: CÁC BẢNG ĐIỀU KHIỂN TỪ XA & NHẬT KÝ MẠNG
-- =========================================================================================

IF OBJECT_ID(N'dbo.CheDoPhanQuyen', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.CheDoPhanQuyen (
        MaCheDo           TINYINT      NOT NULL CONSTRAINT PK_CheDoPhanQuyen PRIMARY KEY,
        KhoaCheDo         VARCHAR(24)  NOT NULL CONSTRAINT UQ_CheDoPhanQuyen_Khoa UNIQUE,
        TenCheDo          NVARCHAR(64) NOT NULL,
        ChoPhepDieuKhien  BIT          NOT NULL
    );

    INSERT INTO dbo.CheDoPhanQuyen (MaCheDo, KhoaCheDo, TenCheDo, ChoPhepDieuKhien)
    VALUES
        (1, 'TOAN_QUYEN', N'Toàn quyền điều khiển', 1),
        (2, 'CHI_XEM',    N'Chỉ xem màn hình',      0);
END
GO

IF OBJECT_ID(N'dbo.ThietBi', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.ThietBi (
        MaThietBi          INT IDENTITY(1,1) NOT NULL CONSTRAINT PK_ThietBi PRIMARY KEY,
        MaDinhDanhThietBi  NVARCHAR(96)      NOT NULL CONSTRAINT UQ_ThietBi_MaDinhDanh UNIQUE,
        TenMay             NVARCHAR(128)     NOT NULL,
        LoaiThietBi        VARCHAR(20)       NOT NULL CONSTRAINT CK_ThietBi_Loai CHECK (LoaiThietBi IN ('MAY_TINH', 'DI_DONG_WEB')),
        HeDieuHanh         NVARCHAR(64)      NOT NULL,
        ChieuRongManHinh   INT               NULL,
        ChieuCaoManHinh    INT               NULL,
        DiaChiIpCuoi       VARCHAR(45)       NOT NULL,
        NgayDangKyDau      DATETIME2(0)      NOT NULL CONSTRAINT DF_ThietBi_NgayDangKy DEFAULT SYSDATETIME(),
        LanHoatDongCuoi    DATETIME2(0)      NOT NULL CONSTRAINT DF_ThietBi_LanHoatDong DEFAULT SYSDATETIME()
    );

    CREATE INDEX IX_ThietBi_Loai_LanHoatDong ON dbo.ThietBi(LoaiThietBi, LanHoatDongCuoi DESC);
END
GO

IF OBJECT_ID(N'dbo.PhienDieuKhien', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.PhienDieuKhien (
        MaPhien             BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_PhienDieuKhien PRIMARY KEY,
        MaUuidPhien         VARCHAR(36)          NOT NULL CONSTRAINT UQ_PhienDieuKhien_Uuid UNIQUE,
        MaThietBiChu        INT                  NOT NULL,
        MaThietBiDieuKhien  INT                  NOT NULL,
        MaCheDo             TINYINT              NOT NULL,
        KenhTruyen          VARCHAR(24)          NOT NULL CONSTRAINT CK_PhienDieuKhien_Kenh CHECK (KenhTruyen IN ('TCP_UDP_MAY_TINH', 'HTTP_WS_DI_DONG')),
        IpDieuKhien         VARCHAR(45)          NOT NULL,
        CongLangNgheChu     INT                  NOT NULL,
        BatDauLuc           DATETIME2(0)         NOT NULL CONSTRAINT DF_PhienDieuKhien_BatDau DEFAULT SYSDATETIME(),
        KetThucLuc          DATETIME2(0)         NULL,
        LyDoNgatKetNoi      NVARCHAR(255)        NULL,
        TongByteTruyen      BIGINT               NOT NULL CONSTRAINT DF_PhienDieuKhien_TongByte DEFAULT 0,

        CONSTRAINT FK_PhienDieuKhien_ThietBiChu       FOREIGN KEY (MaThietBiChu)       REFERENCES dbo.ThietBi(MaThietBi),
        CONSTRAINT FK_PhienDieuKhien_ThietBiDieuKhien FOREIGN KEY (MaThietBiDieuKhien) REFERENCES dbo.ThietBi(MaThietBi),
        CONSTRAINT FK_PhienDieuKhien_CheDo            FOREIGN KEY (MaCheDo)            REFERENCES dbo.CheDoPhanQuyen(MaCheDo)
    );

    CREATE INDEX IX_PhienDieuKhien_BatDauLuc ON dbo.PhienDieuKhien(BatDauLuc DESC);
    CREATE INDEX IX_PhienDieuKhien_ThietBiChu ON dbo.PhienDieuKhien(MaThietBiChu, BatDauLuc DESC);
END
GO

IF OBJECT_ID(N'dbo.TinNhanPhien', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.TinNhanPhien (
        MaTinNhan       BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_TinNhanPhien PRIMARY KEY,
        MaPhien         BIGINT               NOT NULL,
        MaThietBiGui    INT                  NOT NULL,
        NoiDungTinNhan  NVARCHAR(1000)       NOT NULL,
        GuiLuc          DATETIME2(0)         NOT NULL CONSTRAINT DF_TinNhanPhien_GuiLuc DEFAULT SYSDATETIME(),

        CONSTRAINT FK_TinNhanPhien_Phien      FOREIGN KEY (MaPhien)      REFERENCES dbo.PhienDieuKhien(MaPhien) ON DELETE CASCADE,
        CONSTRAINT FK_TinNhanPhien_ThietBiGui FOREIGN KEY (MaThietBiGui) REFERENCES dbo.ThietBi(MaThietBi)
    );

    CREATE INDEX IX_TinNhanPhien_MaPhien ON dbo.TinNhanPhien(MaPhien, GuiLuc ASC);
END
GO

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

    CREATE INDEX IX_LichSuTruyenTep_HoanTatLuc ON dbo.LichSuTruyenTep(HoanTatLuc DESC);
END
GO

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

    CREATE INDEX IX_NhatKyHeThong_TaoLuc ON dbo.NhatKyHeThong(TaoLuc DESC);
END
GO

-- =========================================================================================
-- PHẦN B: TÀI KHOẢN, ĐĂNG NHẬP & DANH BẠ ONLINE (CÁ NHÂN + DÙNG CHUNG)
-- =========================================================================================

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

    CREATE INDEX IX_TaiKhoan_TrangThai ON dbo.TaiKhoanNguoiDung(TrangThai, LanDangNhapCuoi DESC);
END
GO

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

    CREATE INDEX IX_PhienDangNhap_TaiKhoan ON dbo.PhienDangNhap(MaTaiKhoan, DaThuHoi, HetHanLuc DESC);
END
GO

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

    CREATE INDEX IX_MaKhoiPhuc_TaiKhoan ON dbo.MaKhoiPhucMatKhau(MaTaiKhoan, DaSuDung, HetHanLuc DESC);
END
GO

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

    CREATE INDEX IX_DanhBaOnline_TaiKhoan_Nhom ON dbo.DanhBaOnline(MaTaiKhoan, NhomLienHe, TenGoiNho);
    CREATE INDEX IX_DanhBaOnline_DungChung ON dbo.DanhBaOnline(LaDungChung, NhomLienHe, TenGoiNho);
END
ELSE
BEGIN
    IF COL_LENGTH(N'dbo.DanhBaOnline', N'LaDungChung') IS NULL
        ALTER TABLE dbo.DanhBaOnline ADD LaDungChung BIT NOT NULL CONSTRAINT DF_DanhBaOnline_LaDungChung DEFAULT 0;
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'IX_DanhBaOnline_DungChung' AND object_id = OBJECT_ID(N'dbo.DanhBaOnline'))
    CREATE INDEX IX_DanhBaOnline_DungChung ON dbo.DanhBaOnline(LaDungChung, NhomLienHe, TenGoiNho);
GO

-- =========================================================================================
-- PHẦN C: CÁC VIEW TỔNG HỢP TIẾNG VIỆT (CHUẨN 3NF)
-- =========================================================================================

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
INNER JOIN dbo.CheDoPhanQuyen q ON p.MaCheDo = q.MaCheDo;
GO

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
INNER JOIN dbo.TaiKhoanNguoiDung tk ON db.MaTaiKhoan = tk.MaTaiKhoan;
GO

-- =========================================================================================
-- PHẦN D: PHÂN HỆ AI CỤC BỘ (PHÁT HIỆN BẤT THƯỜNG & PHỤ ĐỀ / TÓM TẮT HỖ TRỢ)
-- =========================================================================================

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

    CREATE INDEX IX_CanhBaoAi_TaoLuc ON dbo.CanhBaoBatThuongAi(DaXuLy, TaoLuc DESC);
END
GO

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

    CREATE INDEX IX_TomTatAi_TaoLuc ON dbo.TomTatPhienAi(TaoLuc DESC);
END
GO

CREATE OR ALTER VIEW dbo.vw_CanhBaoBaoMatMoiNhat AS
SELECT
    cb.MaCanhBao,
    cb.MaPhien,
    cb.LoaiCanhBao,
    cb.MucDoRuiRo,
    cb.DiemRuiRo,
    cb.NguonPhatHien,
    cb.MoTa,
    cb.HanhDongTuDong,
    cb.DaXuLy,
    cb.TaoLuc
FROM dbo.CanhBaoBatThuongAi cb;
GO
