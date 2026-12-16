# Bước 5 — Tính Năng Thực Tế IT Support & Bảo Mật End-to-End (`baconbao`)

**Mục tiêu:** Nâng cấp hệ thống thành công cụ hỗ trợ kỹ thuật từ xa hoàn chỉnh giống AnyDesk/UltraViewer và an toàn trên mạng công khai: **mã hóa đầu-cuối (E2EE) AES-256-GCM** cho toàn bộ lệnh điều khiển/file/clipboard, **hộp thoại chủ máy xác nhận cấp quyền (30s)**, **truyền file 2 chiều phân khối 64KB có kiểm tra SHA-256**, và **đồng bộ Clipboard 2 chiều chống vòng lặp**.

---

## 1. Cấu trúc file cần tạo & cập nhật ở Bước 5

```text
baconbao/src/
├── main/java/com/baconbao/
│   ├── common/
│   │   ├── protocol/
│   │   │   └── FileTransferCodec.java      (Encode/decode FILE_OFFER, FILE_CHUNK, FILE_ACK)
│   │   ├── security/
│   │   │   └── SecureTcpChannel.java       (Tự động mã hóa/giải mã AES-256-GCM cho gói nhạy cảm)
│   │   └── util/
│   │       ├── FileTransferManager.java    (Gửi/nhận file 64KB chunks + tính & kiểm chứng SHA-256)
│   │       └── ClipboardSyncManager.java   (Đồng bộ văn bản Clipboard 2 chiều, chống lặp vô hạn)
│   ├── host/
│   │   ├── security/
│   │   │   └── PermissionDialog.java       (Popup đếm ngược 30s: Toàn quyền / Chỉ xem / Từ chối)
│   │   ├── network/
│   │   │   └── HostRelayClient.java        (Cập nhật: mở PermissionDialog, bật E2EE, nối File & Clipboard)
│   │   └── HostAppMain.java                (Cập nhật: thêm nút Gửi File + checkbox Unattended Auto-Accept)
│   └── client/
│       ├── ui/
│       │   └── FileTransferDialog.java     (Giao diện tiến độ truyền file, tốc độ MB/s, trạng thái SHA-256)
│       ├── network/
│       │   └── ClientRelaySession.java     (Cập nhật: bật E2EE, xử lý quyền VIEW_ONLY, nối File & Clipboard)
│       └── ClientAppMain.java              (Cập nhật: thêm nút Gửi File, badge quyền VIEW_ONLY/FULL_CONTROL)
└── test/java/com/baconbao/common/
    └── SecurityAndFileTransferTest.java    (Test E2EE SecureTcpChannel + truyền file 64KB & SHA-256)
```

---

## 2. Đặc tả kỹ thuật chi tiết cho Antigravity

### 2.1. Mã hóa đầu-cuối E2EE (`SecureTcpChannel.java`)
- Tái sử dụng `AesGcmCipher` từ Bước 1 để dẫn xuất `SecretKey` chung giữa Host và Client ngay sau khi có `sessionId` và `pin`:
  - `salt = ("NETPULSE-SESSION-" + sessionId).getBytes(StandardCharsets.UTF_8)`
  - `sessionKey = AesGcmCipher.deriveKey(pin, salt)`
- **Phân tách gói mã hóa vs gói định tuyến:**
  - **Các gói bắt buộc mã hóa payload bằng AES-256-GCM:** `MOUSE_MOVE`, `MOUSE_BUTTON`, `MOUSE_WHEEL`, `KEY_EVENT`, `CLIPBOARD_SYNC`, `FILE_OFFER`, `FILE_CHUNK`, `FILE_ACK`.
  - **Các gói giữ nguyên không mã hóa (để Relay định tuyến mà không cần biết `sessionKey`):** `REGISTER_HOST`, `REGISTER_ACK`, `SESSION_REQ`, `SESSION_DECISION`, `P2P_CANDIDATE`, `PING`, `PONG`, `STREAM_CONTROL`, `EXIT`.
- **Ý nghĩa bảo vệ đồ án:** Ngay cả khi dữ liệu đi qua Relay Server công khai, Relay cũng không đọc được mật khẩu người dùng gõ trên bàn phím, nội dung Clipboard hay nội dung file (End-to-End Encryption).

### 2.2. Hộp thoại chủ máy xác nhận cấp quyền (`PermissionDialog.java`)
- Khi Host nhận `SESSION_REQ` đúng PIN:
  - Nếu người dùng đang bật checkbox **"Tự động chấp nhận (Unattended)"** trên `HostAppMain` → chấp nhận ngay theo quyền mặc định (phục vụ chế độ phòng Lab ở Bước 7 và test nhanh).
  - Ngược lại → mở `PermissionDialog` trên EDT với `setAlwaysOnTop(true)`, đồng hồ đếm ngược **30 giây**, hiển thị tên Client và 3 nút:
    1. **Chấp nhận (Toàn quyền)** → `accepted = true`, `grantedPermission = FULL_CONTROL`.
    2. **Chỉ cho xem (View-Only)** → `accepted = true`, `grantedPermission = VIEW_ONLY`.
    3. **Từ chối** (hoặc hết 30 giây) → `accepted = false`, `reason = "Chủ máy từ chối / Hết thời gian"`.
- Host gán `robotInputExecutor.setPermissionLevel(grantedPermission)`. Khi là `VIEW_ONLY`, mọi gói chuột/phím đến Host đều bị bỏ qua an toàn; Client hiển thị badge màu vàng **`VIEW-ONLY`** trên thanh trạng thái và vô hiệu hóa gửi thao tác chuột/phím.

### 2.3. Truyền file 2 chiều tốc độ cao & xác thực SHA-256 (`FileTransferCodec.java`, `FileTransferManager.java`)
- Tái sử dụng 3 `PacketType` đã có ở Bước 1:

| Gói tin | Cấu trúc Payload (Big-Endian) | Ghi chú |
| :--- | :--- | :--- |
| `FILE_OFFER (0x30)` | `int transferId`, `String fileName`, `long fileSize`, `String sha256Hex` | Giới hạn an toàn tên file (chống path traversal `../`) |
| `FILE_CHUNK (0x31)` | `int transferId`, `int chunkIndex`, `byte[] chunkData` | Mỗi chunk đúng **64 KB** (`65536` bytes) |
| `FILE_ACK (0x32)` | `int transferId`, `byte status`, `String message` | `1=ACCEPTED`, `2=REJECTED`, `4=VERIFIED_OK`, `5=HASH_MISMATCH` |

- **Cơ chế chống nghẽn điều khiển:**
  - Gửi file chạy trên background thread riêng; sau mỗi chunk 64KB gọi `Thread.sleep(1)` (hoặc pacing nhẹ) để các gói `MOUSE_*`/`KEY_EVENT` luôn được xen kẽ qua `synchronized (writeLock)` mà không làm giật chuột.
- **Lưu file an toàn & toàn vẹn:**
  - Bên nhận lưu mặc định vào `System.getProperty("user.home") + "/Downloads/NetPulseReceived"` (tự tạo thư mục nếu chưa có), ghi vào file tạm `<fileName>.part`.
  - Nhận đủ `fileSize` → tính SHA-256 của file `.part` so với `sha256Hex` trong `FILE_OFFER`:
    - Khớp → đổi tên thành `<fileName>` (nếu trùng tên thì thêm hậu tố `(1)`, `(2)`), gửi `FILE_ACK(VERIFIED_OK)`.
    - Sai khác → xóa file `.part`, gửi `FILE_ACK(HASH_MISMATCH)`.
- **`FileTransferDialog.java`:** Hộp thoại/panel hiển thị tên file, dung lượng, thanh `JProgressBar`, tốc độ truyền (`MB/s`), và nhãn trạng thái **`SHA-256 Verified ✓`** khi hoàn tất.

### 2.4. Đồng bộ Clipboard 2 chiều chống vòng lặp (`ClipboardSyncManager.java`)
- Chạy `ScheduledExecutorService` kiểm tra `Toolkit.getDefaultToolkit().getSystemClipboard()` mỗi `500ms`.
- Bọc `try-catch (IllegalStateException | UnsupportedFlavorException | IOException)` vì trên Windows Clipboard thỉnh thoảng bị ứng dụng khác khóa tạm thời.
- Giới hạn chuỗi đồng bộ tối đa `256 KB` (UTF-8).
- **Chống Echo Loop:** Lưu `volatile String lastClipboardText`. Khi nhận gói `CLIPBOARD_SYNC` từ đầu kia → gán `lastClipboardText = receivedText` *trước* khi ghi vào System Clipboard → vòng quét tiếp theo thấy trùng nên không gửi ngược lại.

---

## 3. Prompt copy-paste trực tiếp vào Antigravity IDE

> Tiếp tục dự án `baconbao`, triển khai toàn bộ **Bước 5 (Bảo mật E2EE AES-256-GCM, Hộp thoại Xin Cấp Quyền, Truyền file 64KB + SHA-256 và Đồng bộ Clipboard 2 chiều)** dựa trên các Bước 1–4:
>
> 1. Trong `com.baconbao.common`:
>    - Tạo `security.SecureTcpChannel` bọc `TcpCodec`: khi có `SecretKey` (dẫn xuất từ `pin` + `sessionId` qua `AesGcmCipher.deriveKey`), tự động mã hóa/giải mã AES-256-GCM cho payload của các gói `MOUSE_*`, `KEY_EVENT`, `CLIPBOARD_SYNC`, `FILE_*`, đồng thời giữ nguyên plaintext cho các gói Signaling/Relay (`REGISTER_*`, `SESSION_*`, `P2P_CANDIDATE`, `PING/PONG`, `STREAM_CONTROL`, `EXIT`).
>    - Tạo `protocol.FileTransferCodec` (encode/decode `FILE_OFFER`, `FILE_CHUNK`, `FILE_ACK` có lọc tên file chống path traversal) và `util.FileTransferManager` (chia khối 64KB, gửi trên background thread không chặn chuột/phím, lưu file tạm `.part` vào `~/Downloads/NetPulseReceived`, đối chiếu SHA-256 khi nhận xong rồi mới đổi tên).
>    - Tạo `util.ClipboardSyncManager` theo dõi Clipboard hệ thống mỗi 500ms (tối đa 256KB UTF-8, bắt an toàn `IllegalStateException`) và chống vòng lặp vô hạn bằng `lastClipboardText`.
>
> 2. Trong `com.baconbao.host`:
>    - Tạo `security.PermissionDialog` (`setAlwaysOnTop(true)`, đếm ngược 30 giây) với 3 lựa chọn: `Accept (Full Control)`, `Accept (View-Only)`, `Reject`.
>    - Cập nhật `HostRelayClient`, `LanDirectServer` và `HostAppMain`: tích hợp `PermissionDialog` (kèm checkbox `Auto-Accept (Unattended)` trên UI), kích hoạt `SecureTcpChannel` sau khi phiên được chấp nhận, gán `PermissionLevel` vào `RobotInputExecutor`, tích hợp `FileTransferManager` (kèm nút **Gửi File**) và `ClipboardSyncManager`.
>
> 3. Trong `com.baconbao.client`:
>    - Tạo `ui.FileTransferDialog` hiển thị tiến độ %, tốc độ `MB/s` và kết quả `SHA-256 Verified`.
>    - Cập nhật `ClientRelaySession`, `TcpControlClient` và `ClientAppMain`: kích hoạt `SecureTcpChannel`, hiển thị badge quyền `FULL_CONTROL` hoặc `VIEW_ONLY` (khóa gửi chuột/phím khi ở `VIEW_ONLY`), thêm nút **Gửi File** và bật `ClipboardSyncManager` trong suốt phiên.
>
> 4. Viết JUnit 5 test `SecurityAndFileTransferTest` kiểm thử: (a) `SecureTcpChannel` mã hóa gói `KEY_EVENT` thành ciphertext khác plaintext và giải mã đúng; (b) `FileTransferManager` truyền file giả lập 300KB qua nhiều chunk 64KB xác thực SHA-256 thành công và phát hiện lỗi khi 1 byte chunk bị sửa. Chạy `mvn clean test` đảm bảo 100% pass.

---

## 4. Tiêu chí nghiệm thu trước khi sang Bước 6
- [ ] `mvn clean test` báo **BUILD SUCCESS**, toàn bộ test Bước 1–5 đều xanh.
- [ ] Khi Client kết nối bằng ID + PIN (tắt checkbox Auto-Accept trên Host), `PermissionDialog` bật lên đếm ngược 30 giây; chọn **Chỉ cho xem (`VIEW_ONLY`)** thì Client thấy màn hình nhưng không thể click/gõ phím.
- [ ] Gửi thử 1 file ~10–20MB giữa Client và Host: thanh tiến độ chạy mượt, vẫn rê chuột được trong lúc truyền, kết thúc báo **`SHA-256 Verified ✓`** và mở được file trong `Downloads/NetPulseReceived`.
- [ ] Copy một đoạn chữ tiếng Việt bên Client → sang Host nhấn `Ctrl+V` dán ra ngay lập tức (và ngược lại) mà không bị lặp vô hạn.
