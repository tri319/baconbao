# DeskAnywhere — Ứng dụng Điều khiển Máy tính Từ xa qua Mạng

**Học phần:** Lập trình mạng máy tính  
**Đề tài số 7:** *Remote control application over the network* (`TCP Socket/IP` + `UDP Socket`)  
**Nền tảng:** Java SE tiêu chuẩn (JDK 21 / JDK 22) — Không phụ thuộc thư viện ngoài, mở trực tiếp trên **Apache NetBeans 22**, IntelliJ IDEA, VS Code hoặc chạy ngay bằng file `.bat`.

---

## 1. Kiến trúc Giao thức Mạng (TCP kết hợp UDP)

Dự án tách luồng truyền thông thành **2 kênh mạng độc lập** đúng bản chất tầng Giao vận (Transport Layer):

1. **Kênh Điều khiển & Dữ liệu tin cậy — `TCP Socket` (`ServerSocket`, `Socket`, `DataInputStream`, `DataOutputStream`, `TCP_NODELAY`):**
   - Đóng khung nhị phân (`TcpFrame`): `[Magic 'D''A': 2B] [PacketType: 1B] [PayloadLength: 4B] [Payload: N Bytes]`.
   - Đảm nhiệm: Bắt tay xác thực mã PIN 6 số (`AUTH_HELLO` / `AUTH_RESULT`), điều khiển chuột (`MOUSE_MOVE`, `MOUSE_BUTTON`, `MOUSE_WHEEL`), điều khiển bàn phím & phím tắt hệ thống (`KEY_EVENT`, `SYSTEM_SHORTCUT`), cập nhật quyền tức thời (`PERMISSION_UPDATE`), đo độ trễ khứ hồi (`PING`/`PONG`), Chat thời gian thực (`CHAT_MESSAGE`), đồng bộ Clipboard (`CLIPBOARD_TEXT`), truyền tệp nhị phân kiểm tra toàn vẹn SHA-256 (`FILE_START`, `FILE_CHUNK`, `FILE_END`), và đóng phiên an toàn (`EXIT`).
2. **Kênh Truyền Hình ảnh Màn hình & Quét LAN — `UDP Socket` (`DatagramSocket`, `DatagramPacket`):**
   - **Truyền màn hình chia lưới 8x8 ô thay đổi (`ScreenTileStreamer` & `UdpTileCodec`):** Chia màn hình thành 64 ô, băm nhanh FNV-1a để chỉ nén JPEG và gửi những ô có điểm ảnh thay đổi (Dirty-Tile Differencing), tự động phân mảnh gói UDP `<= 1372 bytes` an toàn với MTU mạng Wi-Fi/LAN và gửi Keyframe định kỳ để tự phục hồi nếu rớt gói UDP.
   - **Khám phá mạng LAN (`LanDiscoveryService` cổng UDP `9502`):** Phát gói UDP Broadcast giúp tìm tự động tất cả máy chủ đang mở trong cùng mạng nội bộ kèm độ trễ phản hồi.

---

## 2. Danh sách Chức năng Đầy đủ

- **Máy chủ (Host / Server):**
  - Mở `ServerSocket` đa luồng, hiển thị IP mạng LAN & mã **PIN 6 số** (sao chép 1 chạm, tạo PIN mới).
  - Tùy chọn hỏi xin phép trực tiếp trên màn hình máy chủ (*Cho phép Toàn quyền / Chỉ cho phép Xem / Từ chối*).
  - Chuyển đổi nóng quyền hạn **Toàn quyền** <-> **Chỉ xem** ngay trong lúc đang kết nối.
  - Tự động giải phóng toàn bộ phím và nút chuột đang nhấn giữ (`releaseAllInputs`) khi nhận lệnh `EXIT` hoặc mất mạng, chống kẹt phím tuyệt đối.
- **Máy khách (Controller / Client):**
  - Kết nối qua IP + Port + PIN hoặc quét tự động qua bảng **Quét mạng LAN (UDP Broadcast)**.
  - Cửa sổ điều khiển chuyên dụng: co giãn đúng tỷ lệ màn hình (`Fit` hoặc `1:1`), ánh xạ tọa độ chuẩn hóa `[0..65535]` chính xác trên cả màn hình Windows HiDPI (125%/150%).
  - Phím tắt `F9` tạm dừng/tiếp tục gửi chuột & bàn phím, `F11` toàn màn hình, menu gửi tổ hợp phím hệ thống (`Alt+Tab`, `Win+D`, `Ctrl+Shift+Esc`, `Ctrl+C`, `Ctrl+V`), chụp ảnh màn hình từ xa lưu `.png`.
- **Tiện ích Cộng tác & Giám sát:**
  - **Truyền tệp nhị phân 2 chiều** theo khối 32 KB kèm đối chiếu mã băm **SHA-256**.
  - **Chat trực tiếp 2 chiều** và **Đồng bộ Clipboard** văn bản.
  - **Biểu đồ băng thông UDP 60 giây thời gian thực** (`KB/s`, `FPS`, `RTT ms`, `Số ô cập nhật/64`).
  - **Nhật ký phiên (Audit Log)** hỗ trợ xuất báo cáo **CSV (UTF-8 BOM)** mở chuẩn tiếng Việt trên Microsoft Excel.

---

## 3. Cách Chạy & Demo Đồ Án

### Cách 1: Chạy ngay bằng File `.bat` (Nhanh nhất)
- Nhấp đúp `Chay_DeskAnywhere.bat` để mở giao diện chính.
- Nếu demo trên **1 máy tính duy nhất**: Nhấp đúp `Demo_2_Cua_So_Tren_1_May.bat` (hoặc bấm nút **"Điền nhanh Localhost (Demo 1 máy)"** ngay trên màn hình Tổng quan rồi bấm **Kết nối điều khiển**).
- Nếu demo trên **2 máy tính cùng Wi-Fi/LAN**:
  1. Máy A bấm **Bật Máy chủ** (ghi nhớ mã PIN 6 số).
  2. Máy B vào mục **Quét mạng LAN** -> bấm **Quét mạng LAN** -> nhấp đúp vào Máy A -> nhập mã PIN -> bấm **Kết nối điều khiển**.

### Cách 2: Mở trên Apache NetBeans 22
1. Vào `File` -> `Open Project...` -> chọn thư mục `D:\LapTrinhMangMayTinh\DeskAnywhere`.
2. Nhấn phím `F6` (Run Project) để khởi chạy `com.deskanywhere.DeskAnywhereApp`.
