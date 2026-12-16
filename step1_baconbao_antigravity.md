# Bước 1 — Khởi Tạo Cấu Trúc & Giao Thức Lõi Cho Dự Án `baconbao`

**Môi trường thực tế:** Dự án Maven đơn module `baconbao` (`src/` + `pom.xml`) đã tạo sẵn từ NetBeans và đang mở trên Antigravity IDE.  
**Chiến lược cấu trúc:** Giữ nguyên `baconbao` là **1 Maven project duy nhất** (không tách multi-module để tránh lỗi build/dependency trên NetBeans), tổ chức thành 4 package độc lập: `common`, `relay`, `host`, `client`. Nhờ đó trên NetBeans bạn chỉ cần chuột phải vào từng file Main và bấm **Run File (Shift+F6)**.

---

## 1. Cấu trúc thư mục cần tạo ở Bước 1

```text
baconbao/
├── pom.xml
└── src/
    ├── main/java/com/baconbao/
    │   ├── common/
    │   │   ├── protocol/
    │   │   │   ├── PacketType.java
    │   │   │   ├── TcpPacket.java
    │   │   │   ├── TcpCodec.java
    │   │   │   ├── UdpTilePacket.java
    │   │   │   └── UdpCodec.java
    │   │   ├── security/
    │   │   │   ├── AesGcmCipher.java
    │   │   │   └── PinGenerator.java
    │   │   ├── model/
    │   │   │   ├── PermissionLevel.java
    │   │   │   └── NetworkStats.java
    │   │   └── util/
    │   │       └── CoordinateMapper.java
    │   ├── relay/     (tạo sẵn package chờ Bước 4)
    │   ├── host/      (tạo sẵn package chờ Bước 2)
    │   └── client/    (tạo sẵn package chờ Bước 2)
    └── test/java/com/baconbao/common/
        ├── TcpCodecTest.java
        ├── UdpCodecTest.java
        ├── CoordinateMapperTest.java
        └── AesGcmCipherTest.java
```

---

## 2. Yêu cầu kỹ thuật chi tiết cho Antigravity

### 2.1. Cập nhật `pom.xml`
- Giữ nguyên `<groupId>` và `<artifactId>baconbao</artifactId>` hiện có trong dự án.
- Cấu hình biên dịch **Java 17** (hoặc giữ nguyên Java 21 nếu máy đang dùng JDK 21) và `project.build.sourceEncoding = UTF-8`.
- Thêm các thư viện chuẩn:
  - `com.formdev:flatlaf:3.5.4` (giao diện Swing hiện đại)
  - `org.java-websocket:Java-WebSocket:1.5.7` (dùng cho Web/Mobile Client ở Bước 6)
  - `org.junit.jupiter:junit-jupiter:5.10.3` (`<scope>test</scope>`)
- Khai báo `maven-surefire-plugin` phiên bản `3.2.5` để `mvn test` nhận đầy đủ JUnit 5.

### 2.2. Giao thức TCP nhị phân (`com.baconbao.common.protocol`)
- **`PacketType.java`:** Enum gắn mã `byte` cố định, có hàm `static PacketType fromCode(byte code)` (ném `IllegalArgumentException` nếu mã không hợp lệ):

| Nhóm | Enum & Mã Byte | Mục đích |
| :--- | :--- | :--- |
| Phiên & NAT | `REGISTER_HOST (0x01)`, `REGISTER_ACK (0x02)`, `SESSION_REQ (0x03)`, `SESSION_DECISION (0x04)`, `P2P_CANDIDATE (0x05)` | Đăng ký Host ID 9 số, xin quyền, đục lỗ UDP |
| Điều khiển | `MOUSE_MOVE (0x10)`, `MOUSE_BUTTON (0x11)`, `MOUSE_WHEEL (0x12)`, `KEY_EVENT (0x13)` | Tương tác chuột & phím độ trễ thấp |
| Tiện ích | `CLIPBOARD_SYNC (0x20)`, `FILE_OFFER (0x30)`, `FILE_CHUNK (0x31)`, `FILE_ACK (0x32)` | Clipboard 2 chiều & truyền file phân khối |
| Mạng & Đóng | `PING (0x40)`, `PONG (0x41)`, `STREAM_CONTROL (0x42)`, `EXIT (0xFF)` | Đo RTT, điều chỉnh chất lượng UDP, đóng phiên |

- **`TcpPacket.java`:** Chứa hằng số `MAGIC = (short) 0x4E50`, `VERSION = (byte) 0x01`, `MAX_PAYLOAD_SIZE = 16 * 1024 * 1024`, trường `PacketType type` và `byte[] payload` (không bao giờ null; nếu rỗng dùng `new byte[0]`).
- **`TcpCodec.java`:**
  - `write(DataOutputStream out, TcpPacket packet)`: ghi lần lượt `short MAGIC`, `byte VERSION`, `byte type.getCode()`, `int payload.length`, `byte[] payload`, sau đó `out.flush()`.
  - `read(DataInputStream in)`: đọc đúng thứ tự, kiểm tra `magic == MAGIC`, `version == VERSION`, `0 <= length <= MAX_PAYLOAD_SIZE`; sai ném `IOException` mô tả rõ nguyên nhân.

### 2.3. Giao thức UDP màn hình chống phân mảnh MTU (`com.baconbao.common.protocol`)
- **`UdpTilePacket.java`:** Hằng số `HEADER_SIZE = 18`, `MAX_PACKET_SIZE = 1200`, `MAX_PAYLOAD_SIZE = 1182`.
  - Các trường: `int sessionId`, `int frameId`, `int tileIndex` (0..65535), `int chunkIndex` (0..255), `int totalChunks` (1..255), `int tileX` (0..65535), `int tileY` (0..65535), `int flags` (0..65535), `byte[] data`.
  - Cung cấp các hằng số bit cờ: `FLAG_KEYFRAME = 0x0001`.
- **`UdpCodec.java`:**
  - `encode(UdpTilePacket packet)`: dùng `ByteBuffer` (Big-Endian) ghi đúng 18 byte header + `data`. Ném `IllegalArgumentException` nếu `data.length > MAX_PAYLOAD_SIZE` hoặc giá trị trường vượt phạm vi unsigned.
  - `decode(byte[] buffer, int length)`: kiểm tra `length >= HEADER_SIZE && length <= MAX_PACKET_SIZE`, đọc lại đúng các giá trị unsigned (`& 0xFFFF`, `& 0xFF`) và copy đúng `length - HEADER_SIZE` bytes payload.

### 2.4. Tiện ích tọa độ, bảo mật & model
- **`CoordinateMapper.java`:**
  - `toNormalized(int pos, int maxDimension)`: ánh xạ tọa độ pixel về `[0, 65535]` (tránh chia cho 0 khi `maxDimension <= 1`).
  - `fromNormalized(int normalized, int targetMaxDimension)`: giải mã về `[0, targetMaxDimension - 1]` với clamp biên an toàn.
- **`AesGcmCipher.java`:**
  - `deriveKey(String pin, byte[] salt)`: dùng `PBKDF2WithHmacSHA256` (65,536 vòng, 256-bit) trả về `SecretKey`.
  - `encrypt(byte[] plaintext, SecretKey key)`: tạo IV 12 bytes ngẫu nhiên (`SecureRandom`), mã hóa `AES/GCM/NoPadding` (tag 128-bit), trả về `[12B IV || ciphertext + tag]`.
  - `decrypt(byte[] ivAndCiphertext, SecretKey key)`: tách 12B IV và giải mã; ném exception nếu dữ liệu bị sửa đổi.
- **`PinGenerator.java`:** Dùng `SecureRandom` sinh `generateHostId()` (chuỗi 9 chữ số, không bắt đầu bằng 0) và `generatePin()` (chuỗi 6 chữ số).
- **`PermissionLevel.java`:** Enum `VIEW_ONLY`, `FULL_CONTROL`.
- **`NetworkStats.java`:** Class/Record lưu `double fps`, `long rttMs`, `double bitrateKBps`, `double packetLossPct`, `String connectionMode` (`LAN`, `P2P`, `RELAY`).

### 2.5. Bộ Unit Test bắt buộc
- `TcpCodecTest`: kiểm tra encode/decode nhiều `PacketType`, payload rỗng, sai `Magic`, sai `Version`, vượt `MAX_PAYLOAD_SIZE`.
- `UdpCodecTest`: kiểm tra encode/decode header 18 bytes với giá trị unsigned lớn (VD: `tileIndex = 50000`, `chunkIndex = 200`), kiểm tra vượt quá `1200` bytes phải báo lỗi.
- `CoordinateMapperTest`: kiểm tra biên `0`, tâm màn hình, `max - 1`, và ánh xạ từ màn hình `1920x1080` sang `3840x2160` và ngược lại.
- `AesGcmCipherTest`: kiểm tra mã hóa/giải mã đúng nội dung, 2 lần mã hóa cùng dữ liệu cho ra bản mã khác nhau (do IV ngẫu nhiên), và chỉnh sửa 1 byte bản mã phải giải mã thất bại.

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Đọc `pom.xml` hiện tại của dự án `baconbao` và thực hiện toàn bộ **Bước 1**:
> 1. Giữ nguyên dự án `baconbao` dạng single-module Maven tương thích NetBeans (Java 17+, UTF-8). Thêm dependency `com.formdev:flatlaf:3.5.4`, `org.java-websocket:Java-WebSocket:1.5.7`, `org.junit.jupiter:junit-jupiter:5.10.3` (test) và `maven-surefire-plugin:3.2.5`.
> 2. Tạo package `com.baconbao.common` (gồm `protocol`, `security`, `model`, `util`) cùng 3 package trống chờ bước sau: `com.baconbao.relay`, `com.baconbao.host`, `com.baconbao.client`.
> 3. Triển khai đầy đủ các class: `PacketType`, `TcpPacket`, `TcpCodec` (Magic `0x4E50`, Version `1`, Max 16MB), `UdpTilePacket`, `UdpCodec` (Header cố định 18B Big-Endian, giới hạn tổng gói `<= 1200` bytes), `CoordinateMapper` (chuẩn hóa `0..65535`), `AesGcmCipher` (PBKDF2 + AES-256-GCM 12B IV), `PinGenerator` (Host ID 9 số, PIN 6 số), `PermissionLevel`, `NetworkStats`.
> 4. Viết đầy đủ JUnit 5 test cho `TcpCodec`, `UdpCodec`, `CoordinateMapper`, `AesGcmCipher` trong `src/test/java/com/baconbao/common/`.
> 5. Chạy `mvn clean test` để xác nhận biên dịch sạch và 100% test pass. Không xóa file cũ không liên quan nếu chưa cần thiết.

---

## 4. Tiêu chí nghiệm thu trước khi sang Bước 2
- [ ] `mvn clean test` báo **BUILD SUCCESS**, toàn bộ 4 file test đều xanh.
- [ ] Mở lại dự án `baconbao` trên NetBeans không báo lỗi đỏ ở `pom.xml` hay dependencies.
- [ ] Các hằng số `MAGIC = 0x4E50`, `HEADER_SIZE = 18`, `MAX_PACKET_SIZE = 1200` được định nghĩa rõ ràng, sẵn sàng cho Bước 2 (TCP Control + Robot).
