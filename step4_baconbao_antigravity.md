# Bước 4 — Đưa Lên Công Khai: Public Relay Server, Mã Phiên 9 Số, UDP Hole Punching (P2P) & Relay Fallback (`baconbao`)

**Mục tiêu:** Cho phép Host và Client kết nối **xuyên NAT/Firewall qua mạng Internet công khai** (VD: Host dùng Wi-Fi, Client dùng 4G) chỉ bằng **Host ID 9 số + PIN 6 số** thông qua `RelayServerMain`. Hệ thống tự động thử **UDP Hole Punching (P2P trực tiếp)** để đạt tốc độ nhanh nhất, và tự động **Fallback sang UDP/TCP Relay** sau 1,5 giây nếu bị mạng trường học/Symmetric NAT chặn, kèm chế độ **Quét LAN (UDP Broadcast)** dự phòng khi demo offline.

---

## 1. Cấu trúc file cần tạo & cập nhật ở Bước 4

```text
baconbao/
├── netpulse.properties                   (Cấu hình Relay IP/Port để dễ trỏ VPS hoặc Playit.gg)
└── src/
    ├── main/java/com/baconbao/
    │   ├── common/
    │   │   ├── protocol/
    │   │   │   ├── SignalingPayloadCodec.java (Encode/decode REGISTER, SESSION_REQ/DECISION, P2P_CANDIDATE)
    │   │   │   └── UdpPunchPacket.java        (Gói UDP 12 bytes cho Keep-Alive & Hole Punching)
    │   │   └── util/
    │   │       └── AppConfig.java             (Đọc cấu hình từ netpulse.properties / mặc định)
    │   ├── relay/
    │   │   ├── RelayServerMain.java           (Điểm chạy Relay: TCP 9000 + UDP 9001, đa luồng)
    │   │   ├── session/
    │   │   │   ├── HostRegistry.java          (Quản lý danh bạ Host ID 9 số -> Kết nối TCP)
    │   │   │   └── SessionRouter.java         (Ánh xạ phiên sessionId <-> Host & Client TCP/UDP)
    │   │   └── transport/
    │   │       ├── TcpRelayHandler.java       (Xử lý Signaling + chuyển tiếp gói TCP 2 chiều)
    │   │       └── UdpRelayForwarder.java     (Ghi nhận Public IP:Port + chuyển tiếp UDP siêu tốc)
    │   ├── host/
    │   │   ├── network/
    │   │   │   ├── HostRelayClient.java       (Kết nối tới Relay, xác thực PIN, chạy Hole Punching)
    │   │   │   └── LanDiscoveryResponder.java (Trả lời UDP Broadcast cổng 9002 cho chế độ LAN)
    │   │   └── HostAppMain.java               (Cập nhật UI: hiển thị Host ID 9 số, PIN 6 số, Relay IP)
    │   └── client/
    │       ├── network/
    │       │   ├── ClientRelaySession.java    (Kết nối qua Relay bằng ID+PIN, thử P2P -> Fallback Relay)
    │       │   └── LanDiscoveryScanner.java   (Quét máy Host trong cùng LAN/Hotspot qua UDP Broadcast)
    │       └── ClientAppMain.java             (Cập nhật UI: 2 chế độ Public ID/PIN & LAN Direct + HUD Mode)
    └── test/java/com/baconbao/relay/
        └── RelaySessionIntegrationTest.java   (Test tự động toàn bộ luồng Đăng ký -> Phiên -> TCP & UDP Relay)
```

---

## 2. Đặc tả kỹ thuật chi tiết cho Antigravity

### 2.1. Giao thức Signaling & Gói UDP Hole Punching (`com.baconbao.common.protocol`)
- **`SignalingPayloadCodec.java`:** Dùng `DataOutputStream`/`DataInputStream` trên `ByteArrayOutputStream`/`ByteArrayInputStream` (UTF-8) cho các `PacketType` đã khai báo ở Bước 1:
  - `REGISTER_HOST (0x01)`: `String hostId`, `String hostName`.
  - `REGISTER_ACK (0x02)`: `boolean success`, `String hostId`, `String publicIp`, `String message`.
  - `SESSION_REQ (0x03)`: `String targetHostId`, `String pin`, `String clientName`, `byte requestedPermission`.
  - `SESSION_DECISION (0x04)`: `boolean accepted`, `int sessionId`, `byte grantedPermission`, `String reason`.
  - `P2P_CANDIDATE (0x05)`: `int sessionId`, `String peerPublicIp`, `int peerPublicUdpPort`.
- **`UdpPunchPacket.java`:** Cấu trúc cố định **12 bytes** (tách biệt hoàn toàn với gói `UdpTilePacket` từ 18 bytes trở lên nhờ Magic 4 bytes đầu):

| Trường | Kích thước | Mô tả |
| :--- | :--- | :--- |
| `Magic` | 4 bytes | `0x504E4348` (`"PNCH"`) |
| `SessionId` | 4 bytes | Mã phiên do Relay cấp |
| `Role` | 1 byte | `1 = HOST`, `2 = CLIENT` |
| `SubType` | 1 byte | `1 = REGISTER_UDP`, `2 = PUNCH_PROBE`, `3 = PUNCH_ACK` |
| `Reserved` | 2 bytes | `0x0000` (dự phòng mở rộng) |

### 2.2. Public Signaling & Relay Server (`com.baconbao.relay`)
- **`RelayServerMain.java`:**
  - Chạy được độc lập từ NetBeans (**Run File**) hoặc trên VPS bằng lệnh `java -cp ... com.baconbao.relay.RelayServerMain [tcpPort] [udpPort]`.
  - Mở **TCP `9000`** (mọi socket kết nối đều bật `setTcpNoDelay(true)`) và **UDP `9001`** (`sendBufferSize` & `receiveBufferSize` = 4MB).
  - Dùng `ExecutorService` (`Executors.newCachedThreadPool()`) xử lý nhiều Host và nhiều phiên đồng thời không bị nghẽn.
- **`HostRegistry.java` & `SessionRouter.java`:**
  - Lưu `ConcurrentHashMap<String, HostConnection>` theo `hostId`. Tự xóa Host khỏi danh bạ ngay khi TCP ngắt kết nối.
  - Sinh `int sessionId` tăng dần (`AtomicInteger`) khi tạo phiên mới, lưu cặp `(HostConnection, ClientConnection)` cùng địa chỉ UDP Public `(hostUdpAddr, clientUdpAddr)` của mỗi bên.
- **`TcpRelayHandler.java`:**
  - Nhận `REGISTER_HOST` → đăng ký vào `HostRegistry`, trả `REGISTER_ACK` kèm IP công khai nhìn thấy từ `socket.getInetAddress().getHostAddress()`.
  - Nhận `SESSION_REQ` từ Client → tìm Host theo `targetHostId`; nếu không tồn tại trả `SESSION_DECISION(accepted=false, "Host offline")`; nếu có thì chuyển tiếp `SESSION_REQ` sang Host.
  - Nhận `SESSION_DECISION` từ Host → nếu `accepted=true`, tạo `sessionId` trong `SessionRouter`, điền `sessionId` vào `SESSION_DECISION` gửi lại cả Host và Client, sau đó chuyển luồng sang chế độ **chuyển tiếp 2 chiều (Bidirectional TCP Relay)** cho mọi gói tiếp theo (`MOUSE_*`, `KEY_EVENT`, `PING/PONG`, `STREAM_CONTROL`, `EXIT`).
- **`UdpRelayForwarder.java` (Zero-Decode High-Speed Forwarding):**
  - Nhận mọi gói UDP đến cổng `9001`:
    - Nếu 4 byte đầu là `0x504E4348` (`REGISTER_UDP`): lưu `packet.getSocketAddress()` vào `SessionRouter` cho `HOST` hoặc `CLIENT`. Ngay khi đã có đủ địa chỉ UDP của cả hai bên trong cùng `sessionId`, lập tức gửi gói TCP `P2P_CANDIDATE` trao đổi `peerPublicIp:peerPublicUdpPort` cho cả Host và Client!
    - Nếu là gói dữ liệu màn hình thường (`UdpTilePacket`): đọc thẳng **4 byte đầu (`sessionId`)** bằng `ByteBuffer.wrap(buf, 0, 4).getInt()`, tra cứu `clientUdpAddr` trong `SessionRouter` và bắn nguyên mảng byte sang Client mà **không giải mã hay cấp phát lại ảnh** → chịu tải cao và độ trễ cực thấp!

### 2.3. Cơ chế vượt NAT (UDP Hole Punching + Auto-Fallback) trên Host & Client
1. Ngay sau khi nhận `SESSION_DECISION(accepted=true, sessionId)`:
   - Cả Host (`UdpStreamSender`) và Client (`UdpStreamReceiver`) đều dùng **chính `DatagramSocket` streaming của mình** gửi 3 gói `REGISTER_UDP` (cách nhau 100ms) lên `RelayIP:9001` để mở cổng NAT và báo địa chỉ Public cho Relay.
2. Khi nhận được `P2P_CANDIDATE(peerIp, peerPort)` từ Relay:
   - Cả hai bên bắn đồng thời **8 gói `PUNCH_PROBE`** (mỗi 150ms, tổng ~1,2 giây) trực tiếp tới `peerIp:peerPort`.
   - Nếu bên nào nhận được `PUNCH_PROBE` từ peer → trả ngay `PUNCH_ACK` và chốt địa chỉ gửi UDP là `peerIp:peerPort` (**Chế độ `P2P`**).
   - Nếu quá **1,5 giây** không nhận được `PUNCH_ACK` → tự động chuyển đích gửi UDP sang `RelayIP:9001` (**Chế độ `RELAY`**). Luồng màn hình vẫn chạy bình thường ngay lập tức!
3. Cập nhật `UdpStreamSender` và `UdpStreamReceiver` để hỗ trợ thay đổi đích UDP động (`setTargetAddress(InetSocketAddress)`) và bỏ qua các gói `UdpPunchPacket` (12B) không đưa vào `TileAssembler`.

### 2.4. Cấu hình ngoài & Quét LAN dự phòng
- **`AppConfig.java` & `netpulse.properties`:** Lưu `relay.host`, `relay.tcp.port`, `relay.udp.port`, `lan.discovery.port` để khi chuyển từ localhost sang VPS hay Playit.gg chỉ cần sửa file text hoặc nhập thẳng trên UI.
- **`LanDiscoveryResponder` & `LanDiscoveryScanner`:** Gửi gói UDP Broadcast trên cổng `9002` (`"NETPULSE_DISCOVER"`), các máy Host cùng mạng LAN/Hotspot trả về `hostId|hostName|directPort` trong 1 giây.

### 2.5. Cập nhật Giao diện `HostAppMain` & `ClientAppMain`
- **`HostAppMain`:**
  - Hiển thị **Host ID 9 số** (cỡ chữ lớn, định dạng `XXX XXX XXX`, có nút **Copy**), **PIN 6 số** (có nút **Đổi PIN**).
  - Ô nhập `Relay IP:Port` + nút **Online qua Relay** (tự động duy trì kết nối và hiển thị trạng thái `Online (Relay)`), vẫn giữ song song nút **LAN Direct Server**.
  - Ở Bước 4, khi nhận `SESSION_REQ` từ Relay, Host kiểm tra khớp `pin` → tự động chấp nhận (`FULL_CONTROL`) hoặc từ chối nếu sai PIN (hộp thoại hỏi chủ máy sẽ thêm ở Bước 5).
- **`ClientAppMain`:**
  - Chọn nhanh 2 tab/chế độ kết nối: **Public (Relay IP + Host ID + PIN)** và **LAN Direct (IP + Port + nút Quét LAN)**.
  - `StatsHudOverlay` hiển thị chính xác chế độ đang chạy: `Mode: P2P`, `Mode: RELAY`, hoặc `Mode: LAN`.

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Tiếp tục dự án `baconbao`, triển khai toàn bộ **Bước 4 (Public Relay Server, Mã phiên 9 số + PIN, UDP Hole Punching P2P + Relay Fallback và Quét LAN)** dựa trên các Bước 1–3:
>
> 1. Trong `com.baconbao.common`:
>    - Tạo `protocol.SignalingPayloadCodec` (encode/decode `REGISTER_HOST`, `REGISTER_ACK`, `SESSION_REQ`, `SESSION_DECISION`, `P2P_CANDIDATE`) và `protocol.UdpPunchPacket` (gói cố định 12B với magic `0x504E4348` cho `REGISTER_UDP`, `PUNCH_PROBE`, `PUNCH_ACK`).
>    - Tạo `util.AppConfig` đọc file `netpulse.properties` (tạo sẵn file mặc định ở thư mục gốc dự án với `relay.host=127.0.0.1`, `relay.tcp.port=9000`, `relay.udp.port=9001`, `lan.discovery.port=9002`).
>
> 2. Trong `com.baconbao.relay`:
>    - Tạo `HostRegistry`, `SessionRouter`, `TcpRelayHandler` (TCP 9000, `setTcpNoDelay(true)`, đăng ký Host ID 9 số, định tuyến `SESSION_REQ`/`SESSION_DECISION`, chuyển tiếp 2 chiều mọi gói TCP của phiên), `UdpRelayForwarder` (UDP 9001, buffer 4MB, xử lý `REGISTER_UDP` để gửi `P2P_CANDIDATE` cho 2 bên, và chuyển tiếp zero-decode mọi gói `UdpTilePacket` dựa trên 4 byte đầu `sessionId`), và `RelayServerMain` chạy được trực tiếp bằng NetBeans hoặc CLI.
>
> 3. Trong `com.baconbao.host` và `com.baconbao.client`:
>    - Tạo `HostRelayClient` (đăng ký Host ID 9 số sinh từ `PinGenerator`, xác thực PIN khi có `SESSION_REQ`, chạy UDP Hole Punching 1,5s rồi tự fallback sang Relay nếu thất bại) và `ClientRelaySession` (kết nối bằng Relay IP + Host ID + PIN, thực hiện Hole Punching song song và cập nhật `Mode: P2P / RELAY` lên `StatsHudOverlay`).
>    - Cập nhật `UdpStreamSender` và `UdpStreamReceiver` để bỏ qua gói `UdpPunchPacket` 12B và hỗ trợ đổi địa chỉ đích UDP động khi chốt P2P hoặc Relay.
>    - Tạo `LanDiscoveryResponder` (Host) và `LanDiscoveryScanner` (Client) quét máy trong cùng mạng LAN qua UDP Broadcast cổng `9002`.
>    - Cập nhật UI `HostAppMain` (hiển thị Host ID 9 số, PIN 6 số, nút Copy/Đổi PIN, ô Relay Server) và `ClientAppMain` (chuyển đổi giữa chế độ Public ID/PIN và LAN Direct + nút Quét LAN).
>
> 4. Viết Integration Test `RelaySessionIntegrationTest` kiểm thử toàn bộ vòng đời trên port động: chạy Relay -> Host đăng ký -> Client sai PIN bị từ chối -> Client đúng PIN tạo phiên thành công -> TCP `PING/PONG` đi xuyên Relay -> gói `UdpTilePacket` được `UdpRelayForwarder` chuyển tiếp chính xác theo `sessionId`. Chạy `mvn clean test` đảm bảo pass 100%.

---

## 4. Tiêu chí nghiệm thu trước khi sang Bước 5
- [ ] `mvn clean test` báo **BUILD SUCCESS**, bao gồm `RelaySessionIntegrationTest` pass 100%.
- [ ] Chạy thử 3 tiến trình trên cùng máy (hoặc đưa `RelayServerMain` lên VPS / Playit.gg): `RelayServerMain` → `HostAppMain` (bấm Online qua Relay để nhận ID 9 số + PIN) → `ClientAppMain` nhập đúng ID + PIN.
- [ ] Nhập sai PIN bị từ chối rõ ràng; nhập đúng PIN thấy màn hình Host hiện lên mượt, điều khiển chuột/phím hoạt động bình thường, và HUD hiển thị chính xác `Mode: P2P` hoặc `Mode: RELAY`.
- [ ] Thử bấm **Quét LAN** tìm thấy máy Host đang chạy trong mạng nội bộ.
