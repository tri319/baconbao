-- =========================================================================================
-- ĐIỀU KHIỂN TỪ XA - THIẾT KẾ CƠ SỞ DỮ LIỆU ĐẠT CHUẨN 3NF (100% TIẾNG VIỆT - SQL SERVER)
-- Đề tài số 7: Ứng dụng điều khiển máy tính từ xa qua mạng (PC TCP/UDP & Điện thoại WebSocket)
-- Hệ quản trị CSDL: Microsoft SQL Server 2019 / 2022 (T-SQL)
--
-- BAO GỒM 2 PHÂN HỆ:
--   A. Điều khiển từ xa & Nhật ký (6 bảng): CheDoPhanQuyen, ThietBi, PhienDieuKhien,
--      TinNhanPhien, LichSuTruyenTep, NhatKyHeThong
--   B. Tài khoản, Đăng nhập & Danh bạ online (4 bảng): TaiKhoanNguoiDung, PhienDangNhap,
--      MaKhoiPhucMatKhau, DanhBaOnline
--
-- CHỨNG MINH ĐẠT CHUẨN 3NF (THIRD NORMAL FORM):
--   1. Chuẩn 1NF: Mọi thuộc tính đều mang giá trị nguyên tử (atomic), không có thuộc tính đa trị
--      hay nhóm lặp (tách riêng độ phân giải thành ChieuRongManHinh, ChieuCaoManHinh; tách bảng
--      TinNhanPhien, LichSuTruyenTep, DanhBaOnline, PhienDangNhap).
--   2. Chuẩn 2NF: Tất cả các bảng đều dùng khóa chính đơn (Single-column Primary Key), do đó
--      100% thuộc tính không khóa phụ thuộc hàm đầy đủ vào khóa chính, không có phụ thuộc bộ phận.
--   3. Chuẩn 3NF: Khử hoàn toàn mọi phụ thuộc bắc cầu (Transitive Dependency):
--      - Tách bảng danh mục [CheDoPhanQuyen]: tránh MaPhien -> MaCheDo -> TenCheDo.
--      - Tách bảng thực thể [ThietBi]: tránh lặp lại và phụ thuộc bắc cầu MaPhien -> MaThietBi -> TenMay/HeDieuHanh.
--      - Tách bảng [TaiKhoanNguoiDung] khỏi [PhienDangNhap], [MaKhoiPhucMatKhau], [DanhBaOnline].
--      - Không lưu cột dẫn xuất dư thừa (ThoiLuongGiay được tính động qua DATEDIFF trên View).
-- =========================================================================================

IF DB_ID(N'DieuKhienTuXaDB') IS NULL
BEGIN
    CREATE DATABASE DieuKhienTuXaDB;
END
GO

USE DieuKhienTuXaDB;
GO

-- =========================================================================================
-- PHẦN A: CÁC BẢNG ĐIỀU KHIỂN TỪ XA & NHẬT KÝ MẠNG
-- =========================================================================================

-- 1. Bảng Danh mục Chế độ Phân quyền (CheDoPhanQuyen)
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

-- 2. Bảng Thiết bị Mạng (ThietBi - lưu cả Máy tính Desktop lẫn Điện thoại Web)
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

-- 3. Bảng Phiên Điều khiển Từ xa (PhienDieuKhien)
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

-- 4. Bảng Tin nhắn Trao đổi trong Phiên (TinNhanPhien)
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

-- 5. Bảng Nhật ký Truyền Tệp Nhị phân Kiểm chứng SHA-256 (LichSuTruyenTep)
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

-- 6. Bảng Nhật ký Sự kiện Bảo mật & Mạng (NhatKyHeThong)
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
-- PHẦN B: CÁC BẢNG TÀI KHOẢN, ĐĂNG NHẬP & DANH BẠ ONLINE (GIỐNG ULTRAVIEWER)
-- =========================================================================================

-- 7. Bảng Tài khoản Người dùng (TaiKhoanNguoiDung)
--    Lưu mật khẩu bằng PBKDF2-HMAC-SHA256 kèm Muối (Salt) ngẫu nhiên từng tài khoản — KHÔNG lưu mật khẩu thô!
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

-- 8. Bảng Phiên Đăng nhập ("Giữ cho tôi đăng nhập" - lưu mã băm SHA-256 của token)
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

-- 9. Bảng Mã Khôi phục Mật khẩu ("Quên mật khẩu" - lưu mã băm PBKDF2-HMAC-SHA256 kèm muối riêng & giới hạn thử sai)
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
ELSE
BEGIN
    IF COL_LENGTH(N'dbo.MaKhoiPhucMatKhau', N'MuoiMaXacNhan') IS NULL
        ALTER TABLE dbo.MaKhoiPhucMatKhau ADD MuoiMaXacNhan VARCHAR(64) NULL;
    IF COL_LENGTH(N'dbo.MaKhoiPhucMatKhau', N'SoLanThuSai') IS NULL
        ALTER TABLE dbo.MaKhoiPhucMatKhau ADD SoLanThuSai INT NOT NULL CONSTRAINT DF_MaKhoiPhuc_ThuSai DEFAULT 0;
    ALTER TABLE dbo.MaKhoiPhucMatKhau ALTER COLUMN MaXacNhanBam VARCHAR(128) NOT NULL;
END
GO

-- 10. Bảng Danh bạ Online (Lưu các máy tính cần điều khiển theo tài khoản)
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

-- View 1: Tổng hợp Lịch sử Phiên Điều khiển (tính động Thời lượng giây qua DATEDIFF)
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

-- View 2: Chi tiết Danh bạ Online theo Tài khoản (chỉ trả về thông tin không nhạy cảm)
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

-- 11. Bảng Cảnh báo Bất thường Bảo mật & Mạng (CanhBaoBatThuongAi)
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

-- 12. Bảng Phụ đề & Tóm tắt Phiên Hỗ trợ Trực tuyến (TomTatPhienAi)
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

-- View 3: Cảnh báo bảo mật & mạng kèm tên thiết bị đối tác (nếu gắn phiên)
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
