# Bước 2 — Điều Khiển TCP Lõi, Thực Thi `Robot` & Đo RTT Thực Tế (`baconbao`)

**Mục tiêu:** Xây dựng hoàn chỉnh luồng điều khiển từ xa qua **TCP Socket** giữa `HostAppMain` (Server) và `ClientAppMain` (Client) dựa trên giao thức nhị phân `com.baconbao.common` đã hoàn thành ở Bước 1. Đáp ứng 100% yêu cầu nền tảng của đề tài #7 (*nghe kết nối, nhận lệnh, di chuyển chuột, nhấp chuột, nhấn phím, thoát bằng `EXIT`*) kèm các kỹ thuật tối ưu độ trễ thực chiến của môn Lập trình Mạng (`TCP_NODELAY`, Mouse Coalescing 60Hz, tọa độ chuẩn hóa `0..65535`, chống kẹt phím khi mất kết nối, đo RTT).

---

## 1. Cấu trúc file cần tạo ở Bước 2

```text
baconbao/src/
├── main/java/com/baconbao/
│   ├── common/protocol/
│   │   └── ControlPayloadCodec.java      (Đóng gói/giải mã payload chuột, phím, PING/PONG)
│   ├── host/
│   │   ├── HostAppMain.java              (Giao diện Swing FlatLaf điều khiển Server + Log)
│   │   ├── control/
│   │   │   └── RobotInputExecutor.java   (Thực thi Robot trên thread riêng + chống kẹt phím)
│   │   └── network/
│   │       └── LanDirectServer.java      (ServerSocket + TCP_NODELAY + xử lý lệnh & EXIT)
│   └── client/
│       ├── ClientAppMain.java            (Giao diện Swing FlatLaf kết nối & thanh trạng thái RTT)
│       ├── network/
│       │   └── TcpControlClient.java     (Socket + TCP_NODELAY + Mouse Coalescing 60Hz + PING)
│       └── ui/
│           └── RemoteCanvasPanel.java    (Vùng bắt sự kiện chuột/phím, tắt FocusTraversal cho Tab)
└── test/java/com/baconbao/common/
    └── ControlPayloadCodecTest.java      (Unit test cho toàn bộ payload điều khiển)
```

---

## 2. Đặc tả kỹ thuật chi tiết cho Antigravity

### 2.1. Mã hóa Payload điều khiển (`ControlPayloadCodec.java`)
Đặt trong `com.baconbao.common.protocol`, dùng `ByteBuffer` (Big-Endian) để tái sử dụng cho cả Desktop Client (Bước 2) và Web/Mobile Client (Bước 6):

| Loại gói (`PacketType`) | Kích thước Payload | Cấu trúc nhị phân |
| :--- | :--- | :--- |
| `MOUSE_MOVE` | 4 bytes | `unsigned short normX (2B)` + `unsigned short normY (2B)` trong `[0..65535]` |
| `MOUSE_BUTTON` | 2 bytes | `byte button (1=Trái, 2=Giữa, 3=Phải)` + `byte pressed (1=Nhấn, 0=Nhả)` |
| `MOUSE_WHEEL` | 2 bytes | `short wheelRotation` (số nấc cuộn, âm = lên, dương = xuống) |
| `KEY_EVENT` | 5 bytes | `int vkCode (KeyEvent.VK_*)` + `byte pressed (1=Nhấn, 0=Nhả)` |
| `PING` / `PONG` | 8 bytes | `long timestampNanos` (`System.nanoTime()`) |

### 2.2. Phía Host — Máy bị điều khiển (`com.baconbao.host`)
- **`RobotInputExecutor.java`:**
  - Chạy mọi lệnh `java.awt.Robot` trên một `ExecutorService` đơn luồng (`Executors.newSingleThreadExecutor`) để đảm bảo thứ tự FIFO và không bao giờ chặn luồng đọc socket.
  - Tự động lấy kích thước màn hình chính từ `Toolkit.getDefaultToolkit().getScreenSize()` và giải mã `(normX, normY)` bằng `CoordinateMapper.fromNormalized(...)`.
  - Theo dõi `Set<Integer> activeKeys` và `Set<Integer> activeMouseMasks`; cung cấp hàm `releaseAllInputs()` tự động nhả toàn bộ phím và nút chuột đang giữ khi nhận lệnh `EXIT` hoặc mất kết nối đột ngột (tránh kẹt phím `Ctrl`/`Shift`/chuột trên máy Host).
  - Bọc `try-catch (IllegalArgumentException)` quanh `keyPress`/`keyRelease` để không crash khi gặp mã phím đặc thù giữa các hệ điều hành.
  - Có trường `volatile PermissionLevel permissionLevel = PermissionLevel.FULL_CONTROL` (nếu là `VIEW_ONLY` thì bỏ qua mọi lệnh điều khiển).
- **`LanDirectServer.java`:**
  - Mở `ServerSocket` tại cổng cấu hình (mặc định `9100`), chạy vòng lặp `accept()` trên background thread.
  - Khi có Client kết nối: thiết lập bắt buộc `socket.setTcpNoDelay(true)` và `socket.setKeepAlive(true)`.
  - Dùng `BufferedInputStream` + `DataInputStream` để đọc `TcpPacket` qua `TcpCodec.read(...)`; đồng bộ ghi `TcpCodec.write(...)` bằng `synchronized (writeLock)`.
  - Phản hồi `PING` ngay lập tức bằng `PONG` giữ nguyên `timestampNanos` để đo RTT chính xác.
  - Khi nhận `EXIT` hoặc `EOFException`/`IOException`: gọi `robotExecutor.releaseAllInputs()`, đóng socket sạch sẽ, ghi log và quay lại trạng thái sẵn sàng chờ kết nối tiếp theo.
- **`HostAppMain.java`:**
  - Giao diện Swing dùng `FlatDarkLaf.setup()`.
  - Hiển thị danh sách IP LAN khả dụng của máy, ô nhập cổng (mặc định `9100`), nút **Start Server / Stop Server**, badge trạng thái (`Stopped` / `Listening` / `Connected: <IP>`), và khung Log sự kiện có timestamp (cập nhật UI qua `SwingUtilities.invokeLater`).

### 2.3. Phía Client — Máy điều khiển (`com.baconbao.client`)
- **`TcpControlClient.java`:**
  - Kết nối `Socket` tới `host:port` (timeout 5 giây), thiết lập bắt buộc `socket.setTcpNoDelay(true)`.
  - Chạy `readerThread` đọc gói phản hồi từ Host; khi nhận `PONG`, tính `rttMs = (System.nanoTime() - sentNanos) / 1_000_000.0` và cập nhật callback cho UI.
  - Dùng `ScheduledExecutorService`:
    1. Gửi `PING` mỗi 2 giây để cập nhật RTT liên tục.
    2. **Mouse Move Coalescing (60Hz):** Lưu tọa độ chuột mới nhất vào `AtomicReference<int[]> pendingMouseMove`; cứ mỗi `16ms` nếu có tọa độ mới thì mới gửi 1 gói `MOUSE_MOVE` (tránh gửi hàng trăm gói/giây gây nghẽn mạng WAN).
  - Hàm `disconnect()`: gửi gói `EXIT`, chờ flush, tắt scheduler và đóng socket gọn gàng.
- **`RemoteCanvasPanel.java`:**
  - Kế thừa `JPanel`, gọi `setFocusable(true)` và `setFocusTraversalKeysEnabled(false)` để phím `Tab` được truyền sang Host thay vì nhảy focus sang nút khác.
  - Bắt `MouseMotionListener`, `MouseListener`, `MouseWheelListener`, `KeyListener`. Chuẩn hóa `(e.getX(), e.getY())` theo `(getWidth(), getHeight())` qua `CoordinateMapper.toNormalized(...)`.
  - Hỗ trợ phím tắt an toàn **`F12`** để tạm dừng/bật lại việc gửi điều khiển (`inputPaused`), cực kỳ hữu ích khi bạn test cả Host và Client trên cùng 1 máy (`127.0.0.1`) để không bị chuột tự kéo mất kiểm soát.
  - Vẽ lưới nền tối giản, chữ trạng thái (khi chưa có luồng video ở Bước 3) và chấm tròn vị trí con trỏ đang gửi để kiểm tra trực quan.
- **`ClientAppMain.java`:**
  - Giao diện Swing `FlatDarkLaf`: thanh trên cùng gồm ô `Host IP` (`127.0.0.1`), `Port` (`9100`), nút **Connect / Disconnect**, nút **Pause Input (F12)**.
  - Trung tâm là `RemoteCanvasPanel`.
  - Thanh dưới cùng hiển thị: `Trạng thái kết nối | RTT: X.X ms | Gói đã gửi | Input: Active/Paused`.

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Tiếp tục dự án `baconbao`, triển khai toàn bộ **Bước 2 (Điều khiển TCP lõi + Robot + Đo RTT)** dựa trên `com.baconbao.common` từ Bước 1:
>
> 1. Trong `com.baconbao.common.protocol`: Tạo `ControlPayloadCodec` (Big-Endian `ByteBuffer`) encode/decode payload cho `MOUSE_MOVE` (4B: u16 normX, u16 normY), `MOUSE_BUTTON` (2B: button, pressed), `MOUSE_WHEEL` (2B: short delta), `KEY_EVENT` (5B: int vkCode, byte pressed), và `PING`/`PONG` (8B: long timestampNanos). Viết JUnit 5 test trong `ControlPayloadCodecTest.java`.
>
> 2. Trong `com.baconbao.host`:
>    - Tạo `control.RobotInputExecutor` dùng `java.awt.Robot` chạy trên `SingleThreadExecutor`, giải mã tọa độ chuẩn hóa bằng `CoordinateMapper`, theo dõi phím/nút chuột đang giữ để tự động nhả sạch trong `releaseAllInputs()`, và kiểm tra `PermissionLevel`.
>    - Tạo `network.LanDirectServer` mở `ServerSocket` (mặc định cổng `9100`), bắt buộc bật `setTcpNoDelay(true)`, xử lý các gói điều khiển, phản hồi `PING -> PONG`, và đóng phiên an toàn khi nhận `EXIT` (gọi `releaseAllInputs()` rồi chờ Client mới).
>    - Tạo `HostAppMain` (Swing + `FlatDarkLaf`) hiển thị IP LAN, cổng, nút Start/Stop Server, trạng thái kết nối và khung Log cập nhật an toàn trên EDT.
>
> 3. Trong `com.baconbao.client`:
>    - Tạo `network.TcpControlClient` kết nối TCP bật `setTcpNoDelay(true)`, có `ScheduledExecutorService` gửi `PING` mỗi 2s để đo RTT và áp dụng **Mouse Move Coalescing 60Hz** (mỗi 16ms chỉ gửi tọa độ mới nhất qua `AtomicReference`), gửi `EXIT` khi ngắt kết nối.
>    - Tạo `ui.RemoteCanvasPanel` (`setFocusTraversalKeysEnabled(false)`) bắt chuột/cuộn/bàn phím chuẩn hóa qua `CoordinateMapper`, hỗ trợ phím `F12` để Pause/Resume input khi test localhost.
>    - Tạo `ClientAppMain` (Swing + `FlatDarkLaf`) gồm ô IP/Port, nút Connect/Disconnect, nút Pause Input (F12), vùng `RemoteCanvasPanel`, và thanh trạng thái hiển thị RTT (ms) + số gói đã gửi.
>
> 4. Chạy `mvn clean test` để đảm bảo toàn bộ test Bước 1 + Bước 2 đều pass và biên dịch sạch không lỗi.

---

## 4. Tiêu chí nghiệm thu trước khi sang Bước 3
- [ ] `mvn clean test` báo **BUILD SUCCESS**, cả 5 bộ test (4 test Bước 1 + `ControlPayloadCodecTest`) đều xanh.
- [ ] Trên NetBeans, chạy **Run File** lần lượt `HostAppMain` và `ClientAppMain`, bấm Start Server rồi Connect tới `127.0.0.1:9100`.
- [ ] Thanh trạng thái Client hiển thị **RTT (ms)** cập nhật đều đặn mỗi 2 giây.
- [ ] Di chuột/click/cuộn/gõ phím trên `RemoteCanvasPanel` thì chuột và phím máy Host phản hồi mượt; bấm `F12` tạm dừng điều khiển ngay lập tức; bấm **Disconnect** gửi gói `EXIT`, Host ghi log đóng phiên sạch sẽ và sẵn sàng nhận kết nối lại.
