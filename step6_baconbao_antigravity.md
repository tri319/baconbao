# Bước 6 — Zero-Install Web/Mobile Client (Embedded HTTP + WebSocket Gateway & Mã QR) (`baconbao`)

**Mục tiêu:** Cho phép điều khiển máy tính trực tiếp từ **trình duyệt trên điện thoại (iOS/Android) hoặc laptop bất kỳ mà không cần cài phần mềm Client**. Chủ máy Host chỉ cần đưa **mã QR** trên màn hình cho người hỗ trợ quét, nhập PIN 6 số là thấy màn hình và chạm/gõ phím điều khiển tức thì.

---

## 1. Cấu trúc file cần tạo & cập nhật ở Bước 6

```text
baconbao/
├── pom.xml                                  (Cập nhật: thêm com.google.zxing:core:3.5.3 để sinh mã QR)
├── netpulse.properties                      (Cập nhật: thêm relay.http.port=8080, relay.ws.port=8081)
└── src/
    ├── main/
    │   ├── java/com/baconbao/
    │   │   ├── common/util/
    │   │   │   ├── QrCodeGenerator.java     (Sinh BufferedImage mã QR offline bằng ZXing)
    │   │   │   └── AppConfig.java           (Cập nhật: đọc thêm relay.http.port & relay.ws.port)
    │   │   ├── relay/
    │   │   │   ├── RelayServerMain.java     (Cập nhật: khởi chạy thêm EmbeddedHttpGateway & WebSocketBridgeServer)
    │   │   │   └── web/
    │   │   │       ├── EmbeddedHttpGateway.java   (HttpServer JDK phục vụ index.html & /api/config trên cổng 8080)
    │   │   │       ├── WebSocketBridgeServer.java (WebSocket server cổng 8081 dùng Java-WebSocket)
    │   │   │       └── WebSessionProxy.java       (Cầu nối 1 phiên Web <-> Relay TCP/UDP + E2EE + TileAssembler)
    │   │   └── host/
    │   │       └── HostAppMain.java         (Cập nhật: hiển thị ảnh mã QR & link Web Client kèm Host ID)
    │   └── resources/web/
    │       └── index.html                   (Giao diện Web/Mobile single-file: HTML5 Canvas + Touch + Bàn phím ảo)
    └── test/java/com/baconbao/relay/
        └── WebGatewayIntegrationTest.java   (Test HTTP 200, sinh mã QR, và binary tile frame cho WebSocket)
```

---

## 2. Đặc tả kỹ thuật chi tiết cho Antigravity

### 2.1. Kiến trúc cầu nối `WebSessionProxy` (tái sử dụng 100% lõi Host, không bị chặn bởi HTTP)
- Thay vì bắt trình duyệt xử lý UDP hay WebCrypto (vốn bị chặn trên `http://` không có HTTPS), mỗi trình duyệt kết nối tới `WebSocketBridgeServer` (cổng `8081`) sẽ được tạo một **`WebSessionProxy`** ngay trên `remote-relay`:
  - `WebSessionProxy` mở kết nối nội bộ loopback tới chính Relay (`127.0.0.1:9000`) + `DatagramSocket(0)` nội bộ, tái sử dụng toàn bộ `ClientRelaySession` / `SecureTcpChannel` (AES-256-GCM) và `TileAssembler` từ các Bước 3–5.
  - Khi `TileAssembler` ghép đủ các mảnh UDP thành 1 ô JPEG hoàn chỉnh (`byte[] jpegBytes`, tọa độ `tileX, tileY`), `WebSessionProxy` đóng gói thành **WebSocket Binary Frame** cực gọn (**không dùng Base64** để tiết kiệm 33% băng thông):
    - `[2B unsigned short tileX][2B unsigned short tileY][N bytes JPEG]`
  - Khi trình duyệt gửi lệnh chuột/cảm ứng/phím, `WebSessionProxy` chuyển thành `TcpPacket` chuẩn (`MOUSE_MOVE`, `MOUSE_BUTTON`, `MOUSE_WHEEL`, `KEY_EVENT`, `KEYFRAME_REQ`, `EXIT`) gửi xuyên qua kênh mã hóa tới Host.
  - Host không cần sửa bất kỳ logic cốt lõi nào: vẫn bật `PermissionDialog`, vẫn chạy `AdaptiveController`, vẫn hỗ trợ `VIEW_ONLY` / `FULL_CONTROL` như Desktop Client!

### 2.2. Giao thức WebSocket (Browser ↔ `WebSocketBridgeServer`)
- **Từ trình duyệt → Server (Text JSON):**
  - `{"type":"CONNECT","hostId":"123456789","pin":"654321","clientName":"Mobile Web"}`
  - `{"type":"MOUSE_MOVE","nx":32768,"ny":32768}` (tọa độ chuẩn hóa `0..65535`, giới hạn tần suất gửi 60Hz phía JS)
  - `{"type":"MOUSE_BTN","btn":1,"down":true}` (`1=Trái`, `2=Giữa`, `3=Phải`)
  - `{"type":"MOUSE_WHEEL","delta":-3}`
  - `{"type":"KEY","vk":65,"down":true}` (ánh xạ từ `KeyboardEvent.keyCode` sang `KeyEvent.VK_*`)
  - `{"type":"KEYFRAME"}` và `{"type":"DISCONNECT"}`
- **Từ Server → trình duyệt:**
  - **Text JSON:**
    - `{"type":"SESSION_OK","permission":"FULL_CONTROL","screenW":1920,"screenH":1080}`
    - `{"type":"SESSION_ERR","reason":"..."}`
    - `{"type":"SCREEN_INFO","width":1440,"height":810}`
    - `{"type":"STATS","fps":24.0,"rttMs":18,"bitrateKBps":120.5}`
  - **Binary Frame (`ArrayBuffer`):** `[2B tileX][2B tileY][JPEG bytes]`.

### 2.3. Giao diện Web/Mobile (`src/main/resources/web/index.html`)
Viết thành 1 file duy nhất (HTML + CSS + Vanilla JS, không cần npm/React, load cực nhanh trên 4G):
- **Màn hình đăng nhập:** Dark UI hiện đại, tự động đọc tham số `?hostId=...` từ URL mã QR điền sẵn vào ô Host ID, người dùng chỉ cần nhập PIN 6 số và bấm **Kết nối**.
- **Màn hình điều khiển `<canvas>`:**
  - Tự co giãn giữ đúng tỷ lệ màn hình Host; dùng `createImageBitmap(new Blob([jpegBytes], {type: 'image/jpeg'}))` rồi `ctx.drawImage(bmp, tileX, tileY)` và nhớ gọi `bmp.close()` ngay sau khi vẽ để **không rò rỉ RAM trên điện thoại**.
  - **Hỗ trợ cảm ứng Mobile mượt mà:**
    - Chạm nhanh (`tap`) → Click trái (`MOUSE_MOVE` + `down` + `up`).
    - Nhấn giữ (`long-press > 500ms`) → Click phải.
    - Kéo ngón tay → Di chuyển chuột (kèm nút toggle **Chế độ Kéo/Drag** trên thanh công cụ).
    - Thanh công cụ nổi gọn: nút **Bàn phím** (focus vào `<input>` ẩn để bật bàn phím ảo trên iOS/Android và gửi ký tự), **Click phải**, **Esc**, **Enter**, **Keyframe**, **Ngắt kết nối**, và **HUD nhỏ hiển thị `FPS | Ping | Bitrate | Quyền`**.
- **`EmbeddedHttpGateway.java`:** Dùng `com.sun.net.httpserver.HttpServer` (có sẵn trong JDK) phục vụ `/` → `index.html` (`Content-Type: text/html; charset=UTF-8`) và `/api/config` → `{"wsPort":8081}`.

### 2.4. Mã QR trên `HostAppMain` (`QrCodeGenerator.java`)
- Thêm `com.google.zxing:core:3.5.3` vào `pom.xml`.
- `QrCodeGenerator.generate(String text, int size)` tạo ảnh `BufferedImage` (`160x160`) từ chuỗi URL `http://<relayHost>:<httpPort>/?hostId=<hostId>`.
- Khi Host bấm **Online qua Relay**, hiển thị trực tiếp ảnh mã QR kèm đường link có nút **Copy Link** ngay trên giao diện `HostAppMain`.

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Tiếp tục dự án `baconbao`, triển khai toàn bộ **Bước 6 (Zero-Install Web/Mobile Client với Embedded HTTP + WebSocket Gateway và Mã QR trên Host)** dựa trên các Bước 1–5:
>
> 1. Cập nhật `pom.xml` thêm dependency `com.google.zxing:core:3.5.3`. Cập nhật `netpulse.properties` và `AppConfig` thêm `relay.http.port=8080` và `relay.ws.port=8081`.
>
> 2. Trong `com.baconbao.common.util`: Tạo `QrCodeGenerator` dùng ZXing sinh `BufferedImage` mã QR offline từ URL bất kỳ.
>
> 3. Trong `com.baconbao.relay.web`:
>    - Tạo `EmbeddedHttpGateway` (dùng `com.sun.net.httpserver.HttpServer` cổng `8080`) phục vụ file classpath `/web/index.html` và endpoint `/api/config` trả về `{"wsPort":8081}`.
>    - Tạo `WebSessionProxy` kết nối nội bộ vào Relay (`127.0.0.1:9000` + `DatagramSocket(0)`), tái sử dụng `SecureTcpChannel` (AES-256-GCM) và `TileAssembler`; mỗi khi ghép xong 1 ô JPEG hoàn chỉnh thì đóng gói thành Binary Frame `[2B tileX][2B tileY][JPEG bytes]` đẩy xuống WebSocket, đồng thời dịch các lệnh JSON chuột/cảm ứng/phím từ trình duyệt thành `TcpPacket` chuẩn gửi tới Host.
>    - Tạo `WebSocketBridgeServer` (dùng `org.java-websocket` cổng `8081`) quản lý các phiên `WebSessionProxy` và dọn dẹp sạch tài nguyên khi trình duyệt đóng tab.
>    - Cập nhật `RelayServerMain` khởi chạy song song `EmbeddedHttpGateway` (8080) và `WebSocketBridgeServer` (8081) cùng TCP 9000 và UDP 9001.
>
> 4. Tạo `src/main/resources/web/index.html` (single-file responsive Dark UI, không cần build tool): tự đọc `?hostId=` từ URL, nhập PIN để kết nối WebSocket (`ws://<hostname>:<wsPort>`), vẽ Binary Tile bằng `createImageBitmap` (có gọi `bmp.close()` chống leak RAM), hỗ trợ cả chuột/phím Desktop và cảm ứng điện thoại (tap = left click, long-press = right click, nút mở bàn phím ảo, nút Esc/Enter/Keyframe/Disconnect, HUD FPS/Ping/Bitrate).
>
> 5. Cập nhật `HostAppMain` hiển thị ảnh mã QR (`160x160`) chứa link `http://<relayHost>:<httpPort>/?hostId=<hostId>` cùng nút Copy Link khi Host đang online.
>
> 6. Viết JUnit 5 test `WebGatewayIntegrationTest` kiểm tra: `QrCodeGenerator` tạo ảnh hợp lệ, `EmbeddedHttpGateway` trả `200 OK` nội dung `index.html`, và hàm đóng gói Binary Tile `[2B tileX][2B tileY][JPEG]` giải mã lại chính xác. Chạy `mvn clean test` đảm bảo 100% pass.

---

## 4. Tiêu chí nghiệm thu trước khi sang Bước 7
- [ ] `mvn clean test` báo **BUILD SUCCESS**, toàn bộ test Bước 1–6 đều xanh.
- [ ] Chạy `RelayServerMain` và `HostAppMain` (Online qua Relay): trên giao diện Host hiện rõ ảnh **mã QR** và link Web.
- [ ] Mở trình duyệt máy tính (hoặc lấy điện thoại cùng Wi-Fi / qua VPS/Playit.gg quét mã QR) → tự điền sẵn `Host ID` → nhập PIN → Host hiện `PermissionDialog` → bấm Chấp nhận → màn hình máy tính hiển thị mượt trên trình duyệt và chạm/click/gõ phím điều khiển được ngay không cần cài app.
