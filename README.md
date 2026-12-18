# DeskAnywhere — Điều khiển Máy tính Từ xa qua Mạng (PC, Điện thoại & SQL Server 3NF)

**Học phần:** Lập trình mạng máy tính  
**Đề tài số 7:** *Remote control application over the network* (`TCP Socket/IP` + `UDP Socket` + `HTTP/WebSocket Mobile` + `SQL Server 3NF`)  
**Nền tảng:** Java SE 21/22 + Microsoft SQL Server 2022 + ZXing QR Code.

---

## 1. Kiến trúc Giao thức Mạng Đa Kênh

1. **Kênh Điều khiển & Truyền tệp Máy tính — `TCP Socket` (`ServerSocket`, `Socket`, `DataInputStream`, `DataOutputStream`, `TCP_NODELAY`):**
   - Đóng khung nhị phân `TcpFrame`: xác thực PIN 6 số, điều khiển chuột/bàn phím/tổ hợp phím hệ thống, Chat 2 chiều, đồng bộ Clipboard, truyền tệp nhị phân 32 KB kèm đối chiếu mã băm **SHA-256**, đo độ trễ `PING/PONG`, đóng kết nối an toàn bằng gói `EXIT`.
2. **Kênh Truyền Hình ảnh Màn hình & Quét LAN — `UDP Socket` (`DatagramSocket`, `DatagramPacket`):**
   - Chia màn hình thành lưới **8x8 (64 ô)**, băm nhanh điểm ảnh để chỉ gửi các ô có thay đổi (**Dirty-Tile Differencing**), phân mảnh gói UDP `<= 1372 bytes` chuẩn MTU Wi-Fi/LAN.
   - Phát **UDP Broadcast cổng `9502`** tự động tìm máy chủ trong cùng mạng LAN.
3. **Kênh Điều khiển từ Điện thoại (iOS Safari / Android Chrome) — `HTTP + RFC 6455 WebSocket` (Cổng `8080`):**
   - Tích hợp sẵn cổng HTTP phục vụ giao diện Web di động cảm ứng và nâng cấp kết nối lên **WebSocket chuẩn RFC 6455** ngay trên cùng cổng `8080`.
   - Hỗ trợ quét **Mã QR** từ màn hình PC (cả chung Wi-Fi lẫn **khác mạng 4G/5G** qua kênh TLS WebSocket xuyên mạng), truyền hình ảnh theo **lưới 8x6 Dirty-Tile Delta (`0xDA 0x4D`)** kèm điều tiết cửa sổ kép (frames + bytes ACK), khóa độc quyền **chỉ cho phép 1 thiết bị điều khiển tại một thời điểm** chống xung đột, 2 chế độ cảm ứng (**Trackpad** & **Chạm thẳng**), gõ **tiếng Việt có dấu**, phím tắt hệ thống và Chat trực tiếp với PC.

---

## 2. Thiết kế Cơ sở Dữ liệu SQL Server Đạt Chuẩn 3NF (`DeskAnywhereDB`)

Tệp kịch bản T-SQL: `sql/DeskAnywhere_3NF_SQLServer.sql`

### Cấu trúc 6 bảng chuẩn 3NF + 1 View tổng hợp:
1. `dbo.PermissionModes` (`ModeCode` PK, `ModeKey`, `ModeDisplayName`, `AllowInput`) — Bảng danh mục quyền.
2. `dbo.Devices` (`DeviceId` PK, `DeviceUid` UQ, `Hostname`, `DeviceType` [`DESKTOP` / `MOBILE_WEB`], `OsName`, `ScreenWidth`, `ScreenHeight`, `LastIpAddress`, `FirstRegisteredAt`, `LastSeenAt`) — Bảng thiết bị mạng.
3. `dbo.RemoteSessions` (`SessionId` PK, `SessionUuid`, `HostDeviceId` FK, `ControllerDeviceId` FK, `ModeCode` FK, `TransportChannel` [`TCP_UDP_DESKTOP` / `HTTP_WS_MOBILE`], `ControllerIp`, `HostListenPort`, `StartedAt`, `EndedAt`, `DisconnectReason`, `TotalBytesStreamed`) — Bảng phiên điều khiển.
4. `dbo.SessionMessages` (`MessageId` PK, `SessionId` FK, `SenderDeviceId` FK, `MessageContent`, `SentAt`) — Bảng tin nhắn trong phiên.
5. `dbo.FileTransfers` (`TransferId` PK, `SessionId` FK, `SenderDeviceId` FK, `FileName`, `FileSizeBytes`, `Sha256Hash`, `IntegrityVerified`, `CompletedAt`) — Bảng lịch sử truyền tệp SHA-256.
6. `dbo.SystemAuditLogs` (`AuditId` PK, `SessionId` FK, `EventCategory`, `PeerEndpoint`, `EventDetail`, `CreatedAt`) — Bảng nhật ký bảo mật & mạng.
7. `dbo.vw_SessionHistory3NF` — View kết nối (`INNER JOIN`) các bảng 3NF và tính động thời lượng phiên (`DATEDIFF`), không lưu cột dẫn xuất dư thừa.

### Chứng minh đạt chuẩn 3NF (Dùng khi thuyết trình & viết báo cáo):
- **Đạt 1NF:** Tất cả cột đều nguyên tử (tách riêng `ScreenWidth`, `ScreenHeight`, không gộp chuỗi đa trị).
- **Đạt 2NF:** Mọi bảng đều dùng khóa chính đơn (`DeviceId`, `SessionId`, `TransferId`...), không tồn tại phụ thuộc hàm bộ phận.
- **Đạt 3NF:** Loại bỏ triệt để mọi phụ thuộc bắc cầu:
  - Thông tin tên thiết bị, hệ điều hành được tách sang `dbo.Devices` (không lặp lại trong `RemoteSessions`, `FileTransfers`, `SessionMessages`).
  - Tên chế độ quyền và cờ cho phép điều khiển được tách sang `dbo.PermissionModes` (khử phụ thuộc bắc cầu `SessionId -> ModeCode -> ModeDisplayName`).
  - Thời lượng phiên (`DurationSeconds`) không lưu cứng gây dư thừa mà được tính động qua `vw_SessionHistory3NF`.

---

## 3. Hướng dẫn Chạy & Demo

1. **Khởi chạy ứng dụng:** Nhấp đúp `Chay_DeskAnywhere.bat` (hoặc mở dự án trong **Apache NetBeans 22** và nhấn `F6`).
2. **Demo Điện thoại điều khiển Máy tính (Chung Wi-Fi hoặc 4G/5G Khác mạng):**
   - Trên Laptop: Mở mục **Kết nối Điện thoại** (ứng dụng đã tự động mở cổng `8080`). Nếu Điện thoại dùng 4G/5G khác mạng với Laptop, nhấn nút **Bật QR 4G / Khác mạng**.
   - Trên Điện thoại: Mở Camera quét mã QR trên màn hình Laptop -> nhấn **Kết nối vào máy tính** -> rê ngón tay trên màn hình (chế độ Trackpad) để điều khiển chuột PC, mở **Bàn phím** để gõ tiếng Việt lên PC, hoặc nhắn tin Chat.
   - Khi đang có 1 thiết bị điều khiển, mọi thiết bị thứ 2 cố tình truy cập sẽ tự động bị chặn để tránh xung đột chuột/phím.
3. **Xem dữ liệu lưu tự động trong SQL Server 3NF:**
   - Toàn bộ thiết bị, phiên điều khiển (PC & Điện thoại), tin nhắn và lịch sử truyền tệp được lưu ngầm tự động vào cơ sở dữ liệu **SQL Server (`DeskAnywhereDB`)** để kiểm tra trực tiếp trong **SQL Server Management Studio (SSMS)** qua các bảng chuẩn 3NF và `dbo.vw_SessionHistory3NF`.
