# Bước 3 — Streaming Màn Hình UDP Tốc Độ Cao (Dirty-Tile + MTU Chunking + Adaptive Quality) (`baconbao`)

**Mục tiêu:** Bổ sung kênh truyền hình ảnh màn hình thời gian thực qua **UDP Socket (`DatagramSocket`)** để Client nhìn thấy màn hình Host mượt mà với độ trễ tối thiểu và băng thông cực thấp. Đây là bước cốt lõi giải quyết bài toán **tốc độ cao khi đưa lên mạng công khai** của môn Lập trình Mạng.

---

## 1. Cấu trúc file cần tạo & cập nhật ở Bước 3

```text
baconbao/src/
├── main/java/com/baconbao/
│   ├── common/protocol/
│   │   └── StreamControlCodec.java       (Mã hóa/giải mã gói TCP STREAM_CONTROL & SCREEN_INFO)
│   ├── host/
│   │   ├── stream/
│   │   │   ├── ScreenCapturer.java       (Chụp màn hình + scale động 1.0x / 0.75x / 0.5x)
│   │   │   ├── TileDifferencer.java      (Chia lưới 128x128px, chỉ lấy các ô thay đổi)
│   │   │   ├── AdaptiveController.java   (Tự chỉnh Scale/Quality/FPS theo RTT & Packet Loss)
│   │   │   └── UdpStreamSender.java      (Nén JPEG động + cắt gói <= 1182B + gửi UDP)
│   │   └── network/
│   │       └── LanDirectServer.java      (Cập nhật: nhận STREAM_CONTROL để bật/tắt UdpStreamSender)
│   └── client/
│       ├── stream/
│       │   ├── TileAssembler.java        (Lắp ghép mảnh UDP, hủy frame cũ > 200ms, đo Loss/FPS)
│       │   └── UdpStreamReceiver.java    (DatagramSocket nền nhận gói UDP & vẽ lên Canvas)
│       ├── ui/
│       │   ├── StatsHudOverlay.java      (HUD góc phải trên: FPS | Ping | Bitrate | Loss | Mode)
│       │   └── RemoteCanvasPanel.java    (Cập nhật: vẽ BufferedImage giữ đúng tỷ lệ + chuẩn hóa chuột chính xác)
│       ├── network/
│       │   └── TcpControlClient.java     (Cập nhật: gửi START_STREAM kèm cổng UDP, báo cáo STATS_REPORT mỗi 2s)
│       └── ClientAppMain.java            (Cập nhật: nối UdpStreamReceiver + nút Request Keyframe)
└── test/java/com/baconbao/
    ├── host/TileDifferencerTest.java     (Test phát hiện đúng ô thay đổi & forceKeyframe)
    └── client/TileAssemblerTest.java     (Test ghép mảnh đảo thứ tự & dọn dẹp mảnh cũ)
```

---

## 2. Đặc tả kỹ thuật chi tiết cho Antigravity

### 2.1. Tín hiệu điều khiển luồng (`StreamControlCodec.java`)
Tái sử dụng `PacketType.STREAM_CONTROL (0x42)` đã có ở Bước 1 (không phá vỡ enum cũ) với byte đầu tiên là `subType`:

| `subType` | Hướng | Dữ liệu đi kèm (Big-Endian) | Mục đích |
| :--- | :--- | :--- | :--- |
| `1 = START_STREAM` | Client → Host | `int sessionId`, `int clientUdpPort` | Báo Host bắt đầu bắn UDP tới `clientIP:clientUdpPort` |
| `2 = STOP_STREAM` | Client → Host | *(không)* | Dừng luồng chụp và gửi màn hình |
| `3 = KEYFRAME_REQ` | Client → Host | *(không)* | Yêu cầu Host gửi lại toàn bộ lưới ô (khi mất gói nặng) |
| `4 = STATS_REPORT` | Client → Host | `float rttMs`, `float packetLossPct` | Báo cáo mạng mỗi 2s cho `AdaptiveController` |
| `5 = SCREEN_INFO` | Host → Client | `int scaledWidth`, `int scaledHeight`, `int tileSize` | Báo kích thước khung hình hiện tại để Client cấp phát `BufferedImage` |

### 2.2. Phía Host — Pipeline nén & gửi UDP (`com.baconbao.host.stream`)
- **`ScreenCapturer.java`:**
  - Dùng `Robot.createScreenCapture(screenBounds)` để lấy `BufferedImage` (`TYPE_INT_RGB`).
  - Nếu `scale < 1.0f`, tạo ảnh đích kích thước `(int)(w * scale) x (int)(h * scale)` bằng `Graphics2D` với `RenderingHints.VALUE_INTERPOLATION_BILINEAR` (nhanh, nhẹ CPU).
- **`TileDifferencer.java`:**
  - Hằng số `TILE_SIZE = 128`. Chia ảnh thành lưới ô $128 \times 128$ (các ô ở cạnh phải/dưới có kích thước `Math.min(128, width - x)` và `Math.min(128, height - y)`).
  - Lưu mảng pixel khung hình trước (`int[] prevPixels`) cùng kích thước `(prevW, prevH)`. Nếu kích thước thay đổi (do đổi scale) hoặc `forceKeyframe == true` → đánh dấu toàn bộ lưới là dirty.
  - Khi so sánh từng ô, duyệt pixel với bước nhảy `stride = 2` (kiểm tra 1/4 số pixel) để giảm tải CPU tối đa; ngay khi thấy 1 pixel khác biệt thì đánh dấu ô đó là dirty và thoát vòng lặp ô ngay.
  - Trả về danh sách `DirtyTile` và tỷ lệ `dirtyRatio` (0.0 – 1.0) để phục vụ theo dõi hiệu năng.
- **`AdaptiveController.java`:**
  - Quản lý 3 mức chất lượng động dựa trên `rttMs` và `packetLossPct`:

| Mức chất lượng | Điều kiện kích hoạt | Scale | JPEG Quality | Mục tiêu FPS |
| :--- | :--- | :---: | :---: | :---: |
| **HIGH** | `rttMs < 50 && loss < 2%` | `1.0f` | `0.75f` | `25 FPS` |
| **MEDIUM** | `rttMs <= 150 && loss <= 8%` | `0.75f` | `0.55f` | `18 FPS` |
| **LOW** | `rttMs > 150 || loss > 8%` | `0.50f` | `0.35f` | `12 FPS` |

- **`UdpStreamSender.java`:**
  - Mở `DatagramSocket` với `setSendBufferSize(2 * 1024 * 1024)`.
  - Vòng lặp chụp màn hình theo đúng nhịp `targetFps` của `AdaptiveController` (dùng `System.nanoTime()` tính thời gian ngủ chính xác).
  - Mỗi `60` frame (hoặc khi có cờ `keyframeRequested` từ `KEYFRAME_REQ`), đặt `forceKeyframe = true`.
  - Khi kích thước ảnh sau scale thay đổi, gửi ngay gói TCP `SCREEN_INFO` về Client trước khi bắn các gói UDP mới.
  - Nén từng `DirtyTile` bằng `ImageWriter` JPEG (`JPEGImageWriteParam.MODE_EXPLICIT` + `setCompressionQuality(quality)`).
  - Cắt mảng byte JPEG thành các mảnh tối đa `UdpTilePacket.MAX_PAYLOAD_SIZE` (`1182` bytes), đóng gói bằng `UdpCodec.encode(...)` (`<= 1200` bytes) và gửi `DatagramPacket` tới `clientAddress:clientUdpPort`.

### 2.3. Phía Client — Nhận, lắp ghép & vẽ độ trễ thấp (`com.baconbao.client`)
- **`TileAssembler.java`:**
  - Dùng khóa `(frameId, tileIndex)` gom các mảnh `byte[][] chunks`.
  - Khi nhận đủ `totalChunks` mảnh → nối lại thành `byte[] jpegBytes`, giải mã thành `BufferedImage` và trả về callback `onTileReady(tileX, tileY, tileImage, isKeyframe)`.
  - **Chống lag tuyệt đối:** Định kỳ dọn bỏ mọi mảnh dở dang cũ hơn `200ms` (không bao giờ đứng hình chờ gói UDP bị rớt).
  - Theo dõi các chỉ số thời gian thực trong cửa sổ trượt 1 giây: `fps` (số `frameId` duy nhất có cập nhật/giây), `bitrateKBps` (tổng byte UDP nhận được / 1024), và `packetLossPct` (ước tính từ số mảnh bị thiếu khi dọn buffer).
- **`UdpStreamReceiver.java`:**
  - Mở `DatagramSocket(0)` (cổng ngẫu nhiên rảnh), thiết lập `setReceiveBufferSize(2 * 1024 * 1024)` để tránh rớt gói khi nhận burst keyframe.
  - Vòng lặp nền nhận `DatagramPacket` (buffer `2048` bytes), gọi `UdpCodec.decode(...)` và đưa vào `TileAssembler`.
- **`RemoteCanvasPanel.java` & `StatsHudOverlay.java`:**
  - Lưu một `BufferedImage remoteScreen` dùng chung (đồng bộ nhẹ khi vẽ tile lên `Graphics2D` của `remoteScreen`, sau đó gọi `SwingUtilities.invokeLater(this::repaint)`).
  - Vẽ `remoteScreen` căn giữa và **giữ nguyên tỷ lệ khung hình (aspect ratio)** bên trong `RemoteCanvasPanel`.
  - **Quan trọng:** Tính toán vùng hình chữ nhật hiển thị thực tế (`drawX, drawY, drawW, drawH`) để ánh xạ tọa độ chuột `(e.getX() - drawX, e.getY() - drawY)` theo `(drawW, drawH)` qua `CoordinateMapper` — đảm bảo click chuột trúng chính xác 100% vị trí nút trên màn hình Host dù cửa sổ Client bị kéo to nhỏ bất kỳ!
  - `StatsHudOverlay` vẽ hộp bán trong suốt màu tối ở góc trên phải hiển thị: `FPS | Ping (ms) | Bitrate (KB/s) | Loss (%) | Mode: LAN`.
- **Tự động khôi phục khi mất gói nặng:** Nếu `packetLossPct > 15%` trong báo cáo 2 giây, `TcpControlClient` gửi thêm 1 gói `KEYFRAME_REQ` qua TCP.

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Tiếp tục dự án `baconbao`, triển khai toàn bộ **Bước 3 (Streaming màn hình tốc độ cao qua UDP với Dirty-Tile, MTU Chunking <= 1200B và Adaptive Quality)** dựa trên Bước 1 và Bước 2:
>
> 1. Trong `com.baconbao.common.protocol`: Tạo `StreamControlCodec` mã hóa/giải mã payload cho `PacketType.STREAM_CONTROL` với 5 lệnh con: `START_STREAM` (`sessionId, clientUdpPort`), `STOP_STREAM`, `KEYFRAME_REQ`, `STATS_REPORT` (`float rttMs, float packetLossPct`), và `SCREEN_INFO` (`scaledWidth, scaledHeight, tileSize`).
>
> 2. Trong `com.baconbao.host.stream`:
>    - Tạo `ScreenCapturer` (chụp màn hình + scale bilinear động), `TileDifferencer` (lưới 128x128px, so sánh pixel bước nhảy `stride = 2` chỉ trả về các ô thay đổi, hỗ trợ `forceKeyframe`), `AdaptiveController` (3 mức HIGH/MEDIUM/LOW tự điều chỉnh Scale/JPEG Quality/FPS theo RTT & Loss), và `UdpStreamSender` (nén JPEG qua `ImageWriter` chỉnh quality động, cắt mảnh `<= 1182` bytes đóng gói bằng `UdpCodec.encode`, gửi qua `DatagramSocket` với `sendBufferSize = 2MB`, định kỳ gửi Keyframe mỗi 60 frame và gửi `SCREEN_INFO` khi đổi kích thước).
>    - Cập nhật `LanDirectServer` xử lý `STREAM_CONTROL` (`START_STREAM`, `STOP_STREAM`, `KEYFRAME_REQ`, `STATS_REPORT`) và tự dừng `UdpStreamSender` khi nhận `EXIT` hoặc mất kết nối.
>
> 3. Trong `com.baconbao.client`:
>    - Tạo `stream.TileAssembler` lắp ghép mảnh UDP theo `(frameId, tileIndex)`, dọn dẹp mảnh cũ quá `200ms`, tính `FPS`, `Bitrate (KB/s)` và `Packet Loss (%)`.
>    - Tạo `stream.UdpStreamReceiver` mở `DatagramSocket(0)` (`receiveBufferSize = 2MB`), giải mã bằng `UdpCodec.decode` và đẩy vào `TileAssembler`.
>    - Tạo `ui.StatsHudOverlay` vẽ hộp bán trong suốt góc trên phải hiển thị `FPS | Ping | Bitrate | Loss | Mode`.
>    - Cập nhật `RemoteCanvasPanel` vẽ `BufferedImage` giữ đúng tỷ lệ khung hình (letterbox) và ánh xạ tọa độ chuột chính xác theo vùng hình ảnh thực tế (`drawX, drawY, drawW, drawH`).
>    - Cập nhật `TcpControlClient` và `ClientAppMain`: sau khi nối TCP thì mở `UdpStreamReceiver`, gửi `START_STREAM` kèm cổng UDP, gửi `STATS_REPORT` mỗi 2s (tự gửi `KEYFRAME_REQ` nếu Loss > 15%), thêm nút **Keyframe** trên thanh công cụ.
>
> 4. Viết JUnit 5 test `TileDifferencerTest` (kiểm tra ảnh tĩnh = 0 tile, thay đổi cục bộ = ít tile, forceKeyframe = đủ lưới) và `TileAssemblerTest` (lắp ghép mảnh đảo thứ tự + timeout dọn mảnh cũ). Chạy `mvn clean test` để xác nhận toàn bộ test pass 100%.

---

## 4. Tiêu chí nghiệm thu trước khi sang Bước 4
- [ ] `mvn clean test` báo **BUILD SUCCESS**, toàn bộ 7 bộ test (Bước 1 + 2 + 3) đều xanh.
- [ ] Chạy `HostAppMain` và `ClientAppMain` (trên 2 máy LAN hoặc 1 máy nhớ bấm `F12` Pause Input khi xem thử để tránh hiệu ứng gương vô tận): màn hình Host hiện rõ nét trên Client.
- [ ] Quan sát `StatsHudOverlay`: khi màn hình Host đứng yên, **Bitrate tự giảm xuống gần 0 KB/s**; khi di chuột hoặc kéo cửa sổ, **Bitrate và FPS tăng mượt** và vị trí click chuột khớp chính xác với hình ảnh hiển thị.
- [ ] Bấm nút **Keyframe** thấy khung hình làm mới toàn bộ tức thì; bấm **Disconnect** thấy luồng UDP dừng gọn, không còn thread chạy ngầm.
