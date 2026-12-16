# Bước 7 (Hoàn Thiện) — Multi-Host Lab Dashboard, Đổi Quyền Nóng, Audit Log, Benchmark CSV & Đóng Gói Triển Khai (`baconbao`)

**Mục tiêu:** Hoàn thiện nhóm chức năng cuối cùng — **Quản trị nhiều máy / Phòng Lab** (1 Admin giám sát & điều khiển song song nhiều Host qua nhiều tab, xem trước thumbnail, đổi quyền nóng `VIEW_ONLY` ↔ `FULL_CONTROL`), bổ sung **Audit Log** lưu lịch sử thao tác, **BenchmarkRecorder** xuất số liệu CSV phục vụ vẽ biểu đồ báo cáo đồ án, và cấu hình **Fat JAR** để triển khai 1 lệnh lên VPS / Playit.gg.

---

## 1. Cấu trúc file cần tạo & cập nhật ở Bước 7

```text
baconbao/
├── pom.xml                                    (Cập nhật: thêm maven-shade-plugin đóng gói fat JAR triển khai)
└── src/
    ├── main/java/com/baconbao/
    │   ├── common/
    │   │   ├── protocol/
    │   │   │   ├── PacketType.java            (Cập nhật: thêm LAB_LIST_REQ 0x50, LAB_LIST_RES 0x51, HOST_THUMBNAIL 0x52, PERMISSION_UPDATE 0x53)
    │   │   │   └── LabPayloadCodec.java       (Encode/decode danh sách Host Lab, thumbnail 240x135, đổi quyền nóng)
    │   │   ├── model/
    │   │   │   └── HostSummary.java           (Model thẻ Host: hostId, hostName, labGroup, status, screenW/H, thumbnailJpeg)
    │   │   └── util/
    │   │       └── AuditLogger.java           (Ghi & đọc lịch sử phiên/file/quyền ra netpulse_audit.csv)
    │   ├── relay/
    │   │   ├── session/HostRegistry.java      (Cập nhật: lưu labGroup, status, thumbnailJpeg mới nhất của từng Host)
    │   │   └── transport/TcpRelayHandler.java (Cập nhật: xử lý HOST_THUMBNAIL, LAB_LIST_REQ -> LAB_LIST_RES, chuyển tiếp PERMISSION_UPDATE)
    │   ├── host/
    │   │   ├── ui/AuditLogDialog.java         (Cửa sổ JTable xem trực tiếp Audit Log ngay trên Host)
    │   │   ├── stream/TileDifferencer.java    (Cập nhật: thêm công tắc fullFrameMode để đo so sánh Benchmark)
    │   │   ├── network/HostRelayClient.java   (Cập nhật: gửi thumbnail 240x135 mỗi 5s, ghi AuditLogger, nhận PERMISSION_UPDATE)
    │   │   └── HostAppMain.java               (Cập nhật: ô Lab Group, nút Xem Audit Log, checkbox So sánh Full-Frame)
    │   └── client/
    │       ├── util/BenchmarkRecorder.java    (Ghi FPS, RTT, Bitrate, PacketLoss mỗi giây ra benchmark_*.csv)
    │       ├── ui/
    │       │   ├── LabGridPanel.java          (Lưới thẻ các máy Host online kèm ảnh thumbnail & nút Xem/Điều khiển)
    │       │   └── SessionTabPanel.java       (Đóng gói 1 phiên hoàn chỉnh thành 1 Tab độc lập có nút đổi quyền & Benchmark)
    │       └── ClientAppMain.java             (Nâng cấp sang JTabbedPane: Tab 0 = Lab Dashboard, Tab 1..N = nhiều Host song song)
    └── test/java/com/baconbao/common/
        └── LabAndAuditTest.java               (Unit test cho LabPayloadCodec, AuditLogger và BenchmarkRecorder)
```

---

## 2. Đặc tả kỹ thuật chi tiết cho Antigravity

### 2.1. Mở rộng giao thức Phòng Lab (`PacketType.java` & `LabPayloadCodec.java`)
Thêm 4 mã mới vào cuối enum `PacketType` (giữ nguyên toàn bộ mã Bước 1–6):

| Enum & Mã Byte | Hướng | Dữ liệu Payload | Mục đích |
| :--- | :--- | :--- | :--- |
| `LAB_LIST_REQ (0x50)` | Client → Relay | `String labGroup` (rỗng = lấy tất cả) | Admin lấy danh sách máy Host đang online |
| `LAB_LIST_RES (0x51)` | Relay → Client | `int count`, lặp `HostSummary` (`hostId, hostName, labGroup, busy, screenW, screenH, thumbnailBytes`) | Trả danh sách thẻ Host kèm ảnh xem trước |
| `HOST_THUMBNAIL (0x52)` | Host → Relay | `String hostId`, `int screenW`, `int screenH`, `byte[] jpeg240x135` | Host cập nhật ảnh thu nhỏ mỗi 5s (~5 KB/lần) |
| `PERMISSION_UPDATE (0x53)` | 2 chiều trong phiên | `byte newPermission` (`VIEW_ONLY` / `FULL_CONTROL`) | Đổi quyền nóng không cần ngắt kết nối |

### 2.2. Quản trị đa máy dạng Tab (`LabGridPanel.java`, `SessionTabPanel.java`, `ClientAppMain.java`)
- **`ClientAppMain` dùng `JTabbedPane`:**
  - **Tab đầu tiên (`Lab Dashboard`):** Gồm ô nhập `Relay IP`, `Lab Group` (mặc định `LAB-01`), ô `PIN mặc định` (cho máy phòng Lab bật Unattended), nút **Làm mới**, checkbox **Auto-Refresh (5s)**, và thanh kết nối nhanh theo **Host ID + PIN** hoặc **LAN Direct**.
  - **`LabGridPanel`:** Hiển thị các `HostSummary` dạng lưới thẻ (`GridLayout`/`WrapLayout`), mỗi thẻ gồm:
    - Ảnh thumbnail `240x135` (hoặc placeholder nếu chưa có).
    - Tên máy + Host ID 9 số + độ phân giải + chấm trạng thái xanh (`Sẵn sàng`) / cam (`Đang có phiên`).
    - 2 nút bấm nhanh: **Xem (`View-Only`)** và **Điều khiển (`Full Control`)**.
  - **`SessionTabPanel`:** Mỗi lần kết nối 1 máy Host sẽ mở 1 Tab mới độc lập (có `ClientRelaySession` và `DatagramSocket(0)` riêng, hỗ trợ mở **nhiều máy Host song song cùng lúc**). Trên thanh công cụ của mỗi Tab có:
    - Nút **Chuyển quyền (`View-Only` ↔ `Full Control`)** gửi `PERMISSION_UPDATE`.
    - Nút **Gửi File**, **Keyframe**, **Pause Input (F12)**, **Ghi Benchmark CSV**, và **Đóng Tab** (gửi `EXIT` và giải phóng toàn bộ socket/thread của riêng tab đó).

### 2.3. Audit Log (`AuditLogger.java` & `AuditLogDialog.java`)
- Lưu file CSV tại thư mục làm việc: `netpulse_audit.csv` với header:
  `Timestamp,SessionId,Role,PeerInfo,Mode,Permission,Event,Details`
- Tự động escape dấu phẩy và dấu ngoặc kép theo chuẩn RFC 4180 để mở trực tiếp bằng Excel không bị lệch cột.
- Ghi tự động tại các mốc: `SESSION_START`, `SESSION_REJECTED`, `PERMISSION_CHANGED`, `FILE_SENT`, `FILE_RECEIVED`, `SESSION_END` (kèm thời lượng phiên tính bằng giây).
- `AuditLogDialog` trên `HostAppMain` hiển thị `JTable` đọc từ `netpulse_audit.csv` kèm nút **Làm mới** và **Xóa log**.

### 2.4. Công cụ Benchmark phục vụ Báo cáo Đồ án (`BenchmarkRecorder.java`)
- Khi bấm **Start Benchmark** trên `SessionTabPanel`, mỗi 1 giây ghi 1 dòng vào `benchmark_<hostId>_<yyyyMMdd_HHmmss>.csv`:
  `Second,Mode,FPS,RTT_ms,Bitrate_KBps,PacketLoss_Pct,Quality`
- Khi bấm **Stop Benchmark**, đóng file an toàn và hiện thông báo đường dẫn file CSV vừa lưu.
- Trên `HostAppMain`, thêm checkbox **"Tắt Dirty-Tile (Chế độ Full-Frame để Benchmark)"** nối vào `TileDifferencer.setFullFrameMode(boolean)` để bạn dễ dàng đo 2 bộ số liệu đối chứng (*Full-Frame* vs *Dirty-Tile UDP*) đưa vào báo cáo.

### 2.5. Đóng gói Fat JAR (`pom.xml`) & Triển khai Công khai
- Thêm `maven-shade-plugin` (`3.5.3`) vào `pom.xml` tạo file `target/baconbao-1.0-shaded.jar` (kèm `ServicesResourceTransformer` và bỏ file ký `.SF`/`.DSA`/`.RSA` trong `META-INF` để tránh lỗi `SecurityException` khi chạy jar).
- Sau khi chạy `mvn clean package`, bạn chỉ cần copy đúng 1 file `baconbao-1.0-shaded.jar` lên VPS (hoặc máy chạy Playit.gg):
  - Chạy Relay Server công khai: `java -cp baconbao-1.0-shaded.jar com.baconbao.relay.RelayServerMain`
  - Chạy Host: `java -cp baconbao-1.0-shaded.jar com.baconbao.host.HostAppMain`
  - Chạy Client: `java -cp baconbao-1.0-shaded.jar com.baconbao.client.ClientAppMain`

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Tiếp tục dự án `baconbao`, triển khai toàn bộ **Bước 7 (Multi-Host Lab Dashboard, Đổi quyền nóng, Audit Log, Benchmark CSV và Đóng gói Fat JAR)** dựa trên các Bước 1–6:
>
> 1. Trong `com.baconbao.common`:
>    - Cập nhật `PacketType` thêm `LAB_LIST_REQ (0x50)`, `LAB_LIST_RES (0x51)`, `HOST_THUMBNAIL (0x52)`, `PERMISSION_UPDATE (0x53)`.
>    - Tạo `model.HostSummary`, `protocol.LabPayloadCodec` và `util.AuditLogger` (ghi/đọc file `netpulse_audit.csv` đúng chuẩn CSV, thread-safe).
>
> 2. Trong `com.baconbao.relay`:
>    - Cập nhật `HostRegistry` và `TcpRelayHandler` lưu `labGroup`, trạng thái `busy`, và `thumbnailJpeg` mới nhất của mỗi Host; trả lời `LAB_LIST_REQ` bằng `LAB_LIST_RES`; chuyển tiếp `PERMISSION_UPDATE` giữa 2 đầu phiên và ghi `AuditLogger`.
>
> 3. Trong `com.baconbao.host`:
>    - Cập nhật `TileDifferencer` thêm `setFullFrameMode(boolean)` để phục vụ đo đối chứng Benchmark.
>    - Cập nhật `HostRelayClient` định kỳ mỗi 5 giây chụp ảnh thu nhỏ `240x135` (JPEG quality `0.45`) gửi `HOST_THUMBNAIL` lên Relay, xử lý `PERMISSION_UPDATE` cập nhật nóng `RobotInputExecutor`, và ghi `AuditLogger` cho các sự kiện phiên & truyền file.
>    - Tạo `ui.AuditLogDialog` (`JTable`) và cập nhật `HostAppMain` thêm ô `Lab Group` (mặc định `LAB-01`), nút **Audit Log**, và checkbox **Tắt Dirty-Tile (Benchmark Full-Frame)**.
>
> 4. Trong `com.baconbao.client`:
>    - Tạo `util.BenchmarkRecorder` ghi `Second,Mode,FPS,RTT_ms,Bitrate_KBps,PacketLoss_Pct,Quality` mỗi giây ra file CSV.
>    - Tạo `ui.LabGridPanel` (lưới thẻ Host kèm ảnh thumbnail, nút **Xem** và **Điều khiển**, tự làm mới 5s) và `ui.SessionTabPanel` (đóng gói trọn vẹn 1 phiên độc lập gồm `RemoteCanvasPanel`, nút **Đổi quyền nóng**, **Gửi File**, **Keyframe**, **Pause F12**, **Start/Stop Benchmark CSV** và **Đóng Tab**).
>    - Nâng cấp `ClientAppMain` sang `JTabbedPane` (Tab 0 là `LabGridPanel` + thanh kết nối nhanh; mỗi phiên mở 1 `SessionTabPanel` chạy song song độc lập).
>
> 5. Cập nhật `pom.xml` thêm `maven-shade-plugin:3.5.3` xuất `baconbao-1.0-shaded.jar` (có filter loại trừ `META-INF/*.SF, *.DSA, *.RSA`).
>
> 6. Viết JUnit 5 test `LabAndAuditTest` kiểm thử `LabPayloadCodec`, `AuditLogger` và `BenchmarkRecorder`. Chạy `mvn clean package` để xác nhận toàn bộ test Bước 1–7 đều pass 100% và sinh thành công file `target/baconbao-1.0-shaded.jar`.

---

## 4. Checklist nghiệm thu toàn đồ án trước ngày bảo vệ
- [ ] `mvn clean package` báo **BUILD SUCCESS**, 100% unit & integration test xanh và tạo ra `target/baconbao-1.0-shaded.jar`.
- [ ] Mở đồng thời 2 cửa sổ `HostAppMain` (hoặc 2 máy khác nhau) cùng nhóm `LAB-01` → trên `ClientAppMain` bấm **Làm mới** thấy đủ 2 thẻ máy kèm ảnh thumbnail màn hình thật.
- [ ] Mở song song 2 tab: 1 tab `View-Only`, 1 tab `Full Control`; thử bấm **Đổi quyền nóng** thấy quyền thay đổi tức thì không cần ngắt kết nối.
- [ ] Bật **Benchmark CSV** đo 30 giây chế độ *Dirty-Tile* và 30 giây chế độ *Full-Frame* để lấy số liệu thật vẽ biểu đồ cho báo cáo.
- [ ] Mở **Audit Log** trên Host thấy đầy đủ lịch sử kết nối, đổi quyền và truyền file.
