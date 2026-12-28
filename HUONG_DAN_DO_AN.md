# DieuKhienTuXa v2.0 — Hệ sinh thái Điều khiển Máy tính Từ xa Toàn diện (E2EE AES-256, PC, Mobile & SQL 3NF)

**Học phần:** Lập trình mạng máy tính  
**Đề tài số 7:** *Remote control application over the network* (`TCP Socket/IP` + `UDP Socket` + `ECDH AES-256-GCM` + `HTTP/WebSocket Mobile` + `SQL Server 3NF`)  
**Nền tảng:** Java SE 22 (FFM Native Win32 + Crypto) + Microsoft SQL Server 2022 + ZXing QR Code.

---

## 1. Kiến trúc Giao thức Mạng Đa Kênh & Bảo mật v2.0

1. **Mã hóa Đầu-Cuối (`End-to-End Encryption — ECDH secp256r1 + AES-256-GCM`):**
   - Thương lượng khóa phiên tạm thời có tính bảo mật chuyển tiếp (**Forward Secrecy**) gắn với PIN 6 số qua hàm dẫn xuất SHA-256.
   - Toàn bộ gói điều khiển/tệp tin TCP (`0x44 0x45` header + AAD + 128-bit GCM Tag) và các ô hình ảnh UDP đều được xác thực toàn vẹn & mã hóa chống nghe lén (`Wireshark`).
2. **Kênh Điều khiển, Kéo-thả Tệp, Đa màn hình & Bút vẽ Laser — `TCP Socket` (`ServerSocket`, `Socket`, `DataInputStream`, `DataOutputStream`, `TCP_NODELAY`):**
   - Đóng khung nhị phân `TcpFrame`: điều khiển chuột/bàn phím bất đồng bộ, chuyển đổi **Đa màn hình (`Multi-Monitor`)**, **Bút vẽ Laser hướng dẫn trực tiếp xuyên thấu chuột (`WS_EX_TRANSPARENT`)** trên màn hình đối tác, Chat 2 chiều, đồng bộ Clipboard, **Kéo-thả tệp trực tiếp (`Drag & Drop`)** kiểm tra băm **SHA-256**, đóng kết nối an toàn bằng gói `EXIT`.
3. **Kênh Truyền Hình ảnh Màn hình & Quét Máy Xung Quanh Lai 3 Tầng — `UDP Socket` (`DatagramSocket`, `DatagramPacket`):**
   - Chia màn hình thành lưới **8x8 (64 ô)**, chỉ gửi các ô thay đổi (**Dirty-Tile Differencing**), phân mảnh gói UDP `<= 1372 bytes` chuẩn MTU.
   - Quét máy xung quanh kết hợp **UDP Broadcast cổng `9502` + Quét Unicast `/24` + Same-Wi-Fi Presence Beacon** (tìm thấy máy bên cạnh cả khi Wi-Fi công cộng bật AP Isolation).
4. **Kênh Điều khiển & Truyền tệp 2 chiều từ Điện thoại (iOS / Android) — `HTTP + RFC 6455 WebSocket` (Cổng `8080`):**
   - Quét **Mã QR** (cả chung Wi-Fi lẫn **khác mạng 4G/5G** qua kênh TLS WebSocket biên châu Á), truyền hình theo **lưới 8x6 Dirty-Tile Delta (`0xDA 0x4D`)** kèm điều tiết cửa sổ kép ACK.
   - Hỗ trợ **Truyền tệp 2 chiều Điện thoại ↔ Máy tính (`/api/upload` & `/api/download`)** đối chiếu **SHA-256**, **Bút vẽ Laser** từ điện thoại lên màn hình PC, chuyển đổi đa màn hình, khóa độc quyền **1 thiết bị điều khiển** chống xung đột, và lưu tự động vào **SQL Server 3NF (`DieuKhienTuXaDB`)**.

---

## 2. Thiết kế Cơ sở Dữ liệu SQL Server Đạt Chuẩn 3NF Tiếng Việt (`DieuKhienTuXaDB`)

Tệp kịch bản T-SQL: `sql/KhoiTao_CSDL_3NF_SQLServer.sql`  
Tệp chuyển đổi giữ nguyên dữ liệu từ bản cũ (nếu có): `sql/DiChuyen_Sang_TiengViet_3NF.sql`

### Cấu trúc 12 bảng chuẩn 3NF (100% tiếng Việt) + 3 View tổng hợp:
**Phân hệ A — Điều khiển từ xa & Nhật ký:**
1. `dbo.CheDoPhanQuyen` (`MaCheDo` PK, `KhoaCheDo`, `TenCheDo`, `ChoPhepDieuKhien`) — Bảng danh mục quyền.
2. `dbo.ThietBi` (`MaThietBi` PK, `MaDinhDanhThietBi` UQ, `TenMay`, `LoaiThietBi` [`MAY_TINH` / `DI_DONG_WEB`], `HeDieuHanh`, `ChieuRongManHinh`, `ChieuCaoManHinh`, `DiaChiIpCuoi`, `NgayDangKyDau`, `LanHoatDongCuoi`) — Bảng thiết bị mạng.
3. `dbo.PhienDieuKhien` (`MaPhien` PK, `MaUuidPhien`, `MaThietBiChu` FK, `MaThietBiDieuKhien` FK, `MaCheDo` FK, `KenhTruyen` [`TCP_UDP_MAY_TINH` / `HTTP_WS_DI_DONG`], `IpDieuKhien`, `CongLangNgheChu`, `BatDauLuc`, `KetThucLuc`, `LyDoNgatKetNoi`, `TongByteTruyen`) — Bảng phiên điều khiển.
4. `dbo.TinNhanPhien` (`MaTinNhan` PK, `MaPhien` FK, `MaThietBiGui` FK, `NoiDungTinNhan`, `GuiLuc`) — Bảng tin nhắn trong phiên.
5. `dbo.LichSuTruyenTep` (`MaTruyenTep` PK, `MaPhien` FK, `MaThietBiGui` FK, `TenTep`, `DungLuongByte`, `MaBamSha256`, `DaXacThucToanVen`, `HoanTatLuc`) — Bảng lịch sử truyền tệp SHA-256.
6. `dbo.NhatKyHeThong` (`MaNhatKy` PK, `MaPhien` FK, `LoaiSuKien`, `DiemDauCuoiDoiTac`, `ChiTietSuKien`, `TaoLuc`) — Bảng nhật ký bảo mật & mạng.

**Phân hệ B — Tài khoản, Đăng nhập & Danh bạ online (bố cục giống UltraViewer):**
7. `dbo.TaiKhoanNguoiDung` (`MaTaiKhoan` PK, `Email` UQ, `HoTen`, `MatKhauBam`, `MuoiMatKhau`, `SoVongBam`, `TrangThai`, `SoLanDangNhapSai`, `KhoaDenLuc`, `NgayTao`, `LanDangNhapCuoi`) — Lưu mật khẩu băm `PBKDF2-HMAC-SHA256` kèm muối ngẫu nhiên.
8. `dbo.PhienDangNhap` (`MaPhienDangNhap` PK, `MaTaiKhoan` FK, `MaTokenBam` UQ, `TenThietBi`, `DiaChiIp`, `GiuDangNhap`, `TaoLuc`, `HetHanLuc`, `DaThuHoi`) — Hỗ trợ chức năng **Giữ cho tôi đăng nhập** (chỉ lưu mã băm SHA-256 của token).
9. `dbo.MaKhoiPhucMatKhau` (`MaKhoiPhuc` PK, `MaTaiKhoan` FK, `MaXacNhanBam`, `TaoLuc`, `HetHanLuc`, `DaSuDung`) — Hỗ trợ chức năng **Quên mật khẩu** bằng mã OTP 6 số có thời hạn 15 phút.
10. `dbo.DanhBaOnline` (`MaLienHe` PK, `MaTaiKhoan` FK, `TenGoiNho`, `NhomLienHe`, `DiaChiKetNoi`, `CongKetNoi`, `GhiChu`, `LanKetNoiCuoi`, `NgayTao`) — Lưu danh sách máy tính online theo từng tài khoản.

**Phân hệ C — AI cục bộ (Phát hiện bất thường & Phụ đề / Tóm tắt hỗ trợ):**
11. `dbo.CanhBaoBatThuongAi` (`MaCanhBao` PK, `MaPhien` FK, `LoaiCanhBao`, `MucDoRuiRo`, `DiemRuiRo`, `NguonPhatHien`, `MoTa`, `HanhDongTuDong`, `DaXuLy`, `TaoLuc`) — Lưu cảnh báo bất thường bảo mật & mạng từ bộ phát hiện AI cục bộ (EWMA/Z-score).
12. `dbo.TomTatPhienAi` (`MaTomTat` PK, `MaPhien` FK, `TenDoiTac`, `NoiDungPhuDe`, `BanTomTat`, `DeXuatKhacPhuc`, `NguonXuLy`, `TaoLuc`) — Lưu phụ đề trực tuyến, bản tóm tắt phiên hỗ trợ và đề xuất khắc phục.

**View tổng hợp:**
- `dbo.vw_LichSuPhien3NF` — Kết nối (`INNER JOIN`) các bảng 3NF và tính động thời lượng phiên (`ThoiLuongGiay` qua `DATEDIFF`).
- `dbo.vw_DanhBaOnlineChiTiet` — Kết nối `DanhBaOnline` với thông tin không nhạy cảm của `TaiKhoanNguoiDung`.
- `dbo.vw_CanhBaoBaoMatMoiNhat` — Tổng hợp danh sách cảnh báo bảo mật & mạng từ `dbo.CanhBaoBatThuongAi`.

### Chứng minh đạt chuẩn 3NF (Dùng khi thuyết trình & viết báo cáo):
- **Đạt 1NF:** Tất cả cột đều nguyên tử (tách riêng `ChieuRongManHinh`, `ChieuCaoManHinh`, không gộp chuỗi đa trị).
- **Đạt 2NF:** Mọi bảng đều dùng khóa chính đơn (`MaThietBi`, `MaPhien`, `MaTaiKhoan`, `MaLienHe`...), không tồn tại phụ thuộc hàm bộ phận.
- **Đạt 3NF:** Loại bỏ triệt để mọi phụ thuộc bắc cầu:
  - Thông tin tên thiết bị, hệ điều hành được tách sang `dbo.ThietBi` (không lặp lại trong `PhienDieuKhien`, `LichSuTruyenTep`, `TinNhanPhien`).
  - Tên chế độ quyền và cờ cho phép điều khiển được tách sang `dbo.CheDoPhanQuyen` (khử phụ thuộc bắc cầu `MaPhien -> MaCheDo -> TenCheDo`).
  - Tài khoản, phiên đăng nhập, mã khôi phục mật khẩu và danh bạ online được tách riêng khỏi nhau.
  - Thời lượng phiên (`ThoiLuongGiay`) không lưu cứng gây dư thừa mà được tính động qua `vw_LichSuPhien3NF`.

---

## 3. Hướng dẫn Chạy & Demo

1. **Khởi chạy ứng dụng:** Nhấp đúp `Chay_Ung_Dung.bat` (hoặc mở dự án trong **Apache NetBeans 32** và nhấn `F6`, lớp khởi chạy chính: `com.dieukhientuxa.UngDungChinh`).
2. **Demo Điện thoại điều khiển Máy tính (Chung Wi-Fi hoặc 4G/5G Khác mạng):**
   - Trên Laptop: Mở mục **Kết nối Điện thoại** (ứng dụng đã tự động mở cổng `8080`). Nếu Điện thoại dùng 4G/5G khác mạng với Laptop, nhấn nút **Bật QR 4G / Khác mạng**.
   - Trên Điện thoại: Mở Camera quét mã QR trên màn hình Laptop -> nhấn **Kết nối vào máy tính** -> rê ngón tay trên màn hình (chế độ Trackpad) để điều khiển chuột PC, mở **Bàn phím** để gõ tiếng Việt lên PC, hoặc nhắn tin Chat.
   - Khi đang có 1 thiết bị điều khiển, mọi thiết bị thứ 2 cố tình truy cập sẽ tự động bị chặn để tránh xung đột chuột/phím.
3. **Xem dữ liệu lưu tự động trong SQL Server 3NF:**
   - Toàn bộ thiết bị, phiên điều khiển (PC & Điện thoại), tin nhắn, lịch sử truyền tệp, tài khoản đăng nhập, danh bạ online và dữ liệu AI (cảnh báo bất thường, phụ đề/tóm tắt) được lưu ngầm tự động vào cơ sở dữ liệu **SQL Server (`DieuKhienTuXaDB`)** để kiểm tra trực tiếp trong **SQL Server Management Studio (SSMS)** qua 12 bảng tiếng Việt chuẩn 3NF và 3 View (`dbo.vw_LichSuPhien3NF`, `dbo.vw_DanhBaOnlineChiTiet`, `dbo.vw_CanhBaoBaoMatMoiNhat`).

---

## 4. Tổ chức Mã nguồn & Cài đặt FFmpeg (Dưới giới hạn 100 MB của GitHub)

Để kho mã nguồn GitHub luôn gọn nhẹ và **không có tệp nào vượt 100 MB** (tệp nhị phân lớn nhất trong repo là `sidecar-webrtc/dieukhientuxa-webrtc.exe` ≈ 10.22 MB):
- **Đã loại trừ trong `.gitignore`:**
  - `target/` — sản phẩm biên dịch (tự tạo lại khi chạy `Chay_Ung_Dung.bat` hoặc `mvn package`).
  - `sidecar-webrtc/ffmpeg.exe` (và `ffprobe.exe`, `ffplay.exe`, `*.zip`, `*.7z`, `*.gz`, `*.part*`) — FFmpeg đầy đủ nặng ~220 MB.
- **Cài đặt FFmpeg trên máy mới (tùy chọn cho WebRTC H.264 phần cứng):**
  - Chạy `Cai_Dat_FFmpeg.bat` (gọi `sidecar-webrtc/cai_dat_ffmpeg.ps1`). Script tự kiểm tra FFmpeg sẵn có trên máy, nếu thiếu sẽ cài qua **WinGet (`Gyan.FFmpeg`)** hoặc tải bản chính thức **FFmpeg Essentials** từ `gyan.dev` và giải nén `ffmpeg.exe` vào `sidecar-webrtc/`.
  - `sidecar-webrtc/main.go` tự nhận diện FFmpeg từ `DKTX_FFMPEG_PATH`, `sidecar-webrtc/ffmpeg.exe`, `PATH`, hoặc thư mục cài đặt WinGet. Nếu chưa cài FFmpeg, ứng dụng vẫn hoạt động bình thường với luồng **WebSocket 8x6 Dirty-Tile JPEG**.
