package com.dieukhientuxa.ai;

import com.dieukhientuxa.baomat.BoMaHoaMatKhau;
import java.awt.Desktop;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Cầu nối nhận dạng giọng nói Tiếng Việt (vi-VN) thời gian thực chạy cục bộ trên 127.0.0.1:
 * - Không cần cài đặt Whisper/Python rời hay trả phí API: tận dụng trực tiếp Web Speech API
 *   có sẵn trên Microsoft Edge / Google Chrome (127.0.0.1 là Secure Context được trình duyệt cấp quyền Micro).
 * - Bảo vệ bằng token ngẫu nhiên 32 ký tự cho từng phiên và chỉ lắng nghe trên loopback 127.0.0.1.
 * - Gửi từng câu nói tiếng Việt đã nhận dạng về ngay lập tức cho {@link BoPhuDeTomTatAi}.
 */
public final class CauNoiGiongNoiWeb {

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile ServerSocket serverSocket;
    private volatile String sessionToken = "";
    private volatile int listenPort = 0;
    private volatile BiConsumer<String, String> onFinalSentence;
    private volatile Consumer<String> onInterimText;
    private volatile Runnable onBridgeClosed;
    private Thread acceptThread;

    public boolean isRunning() {
        return running.get();
    }

    public int getListenPort() {
        return listenPort;
    }

    public synchronized String startAndOpenBrowser(
            BiConsumer<String, String> onFinalSentence,
            Consumer<String> onInterimText,
            Runnable onBridgeClosed) throws IOException {
        stop();
        this.onFinalSentence = onFinalSentence;
        this.onInterimText = onInterimText;
        this.onBridgeClosed = onBridgeClosed;

        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        this.serverSocket = ss;
        this.listenPort = ss.getLocalPort();
        this.sessionToken = BoMaHoaMatKhau.generateSessionToken().substring(0, 32);
        this.running.set(true);

        acceptThread = new Thread(this::acceptLoop, "DieuKhienTuXa-SpeechBridge");
        acceptThread.setDaemon(true);
        acceptThread.start();

        String url = "http://127.0.0.1:" + listenPort + "/?token=" + sessionToken;
        openCompactBrowserWindow(url);
        return url;
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ServerSocket ss = this.serverSocket;
        this.serverSocket = null;
        this.listenPort = 0;
        this.sessionToken = "";
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void openCompactBrowserWindow(String url) throws IOException {
        String[] browserPaths = {
                "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
                "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
                "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
                "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe"
        };
        for (String exe : browserPaths) {
            if (Files.isRegularFile(Path.of(exe))) {
                try {
                    new ProcessBuilder(
                            exe,
                            "--app=" + url,
                            "--window-size=440,390"
                    ).start();
                    return;
                } catch (IOException ignored) {
                }
            }
        }
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(URI.create(url));
        } else {
            throw new IOException("Không tìm thấy trình duyệt Edge/Chrome trên máy để mở bộ nhận dạng giọng nói.");
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket sock = ss.accept();
                Thread t = new Thread(() -> handleClient(sock), "DieuKhienTuXa-SpeechConn");
                t.setDaemon(true);
                t.start();
            } catch (IOException ex) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(8000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isBlank()) {
                return;
            }
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) {
                    headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
                }
            }
            String[] parts = reqLine.split("\\s+");
            String method = parts.length >= 1 ? parts[0].toUpperCase(Locale.ROOT) : "GET";
            String rawPath = parts.length >= 2 ? parts[1] : "/";
            int qIdx = rawPath.indexOf('?');
            String pathOnly = qIdx >= 0 ? rawPath.substring(0, qIdx) : rawPath;
            Map<String, String> query = parseQuery(qIdx >= 0 ? rawPath.substring(qIdx + 1) : "");

            String token = query.getOrDefault("token", headers.getOrDefault("x-speech-token", ""));
            if (sessionToken.isEmpty() || !BoMaHoaMatKhau.constantTimeEqualsSecret(sessionToken, token)) {
                writeResponse(out, "403 Forbidden", "text/plain; charset=UTF-8", "Forbidden");
                return;
            }

            if ("GET".equals(method) && "/".equals(pathOnly)) {
                writeResponse(out, "200 OK", "text/html; charset=UTF-8", buildSpeechHtml(sessionToken));
                return;
            }

            if ("POST".equals(method) && ("/api/transcript".equals(pathOnly) || "/api/interim".equals(pathOnly) || "/api/closed".equals(pathOnly))) {
                int len = 0;
                try {
                    len = Integer.parseInt(headers.getOrDefault("content-length", "0").trim());
                } catch (NumberFormatException ignored) {
                }
                String body = "";
                if (len > 0 && len <= 65536) {
                    byte[] buf = new byte[len];
                    int read = 0;
                    while (read < len) {
                        int r = in.read(buf, read, len - read);
                        if (r < 0) {
                            break;
                        }
                        read += r;
                    }
                    body = new String(buf, 0, read, StandardCharsets.UTF_8);
                }

                if ("/api/closed".equals(pathOnly)) {
                    writeResponse(out, "200 OK", "application/json; charset=UTF-8", "{\"ok\":true}");
                    stop();
                    Runnable cb = this.onBridgeClosed;
                    if (cb != null) {
                        cb.run();
                    }
                    return;
                }

                String speaker = extractJsonString(body, "speaker");
                if (speaker.isBlank()) {
                    speaker = "Bạn";
                }
                String text = extractJsonString(body, "text").trim();
                if ("/api/transcript".equals(pathOnly)) {
                    if (!text.isEmpty() && onFinalSentence != null) {
                        onFinalSentence.accept(speaker, text);
                    }
                } else if ("/api/interim".equals(pathOnly)) {
                    if (onInterimText != null) {
                        onInterimText.accept(text);
                    }
                }
                writeResponse(out, "200 OK", "application/json; charset=UTF-8", "{\"ok\":true}");
                return;
            }

            if ("GET".equals(method) && "/api/ping".equals(pathOnly)) {
                writeResponse(out, "200 OK", "application/json; charset=UTF-8", "{\"ok\":true,\"active\":" + running.get() + "}");
                return;
            }

            writeResponse(out, "404 Not Found", "text/plain; charset=UTF-8", "Not Found");
        } catch (Exception ignored) {
        }
    }

    private static void writeResponse(OutputStream out, String status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int prev = -1;
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                byte[] b = buf.toByteArray();
                int l = (prev == '\r' && b.length > 0) ? b.length - 1 : b.length;
                return new String(b, 0, l, StandardCharsets.UTF_8);
            }
            buf.write(c);
            prev = c;
            if (buf.size() > 8192) {
                throw new IOException("Header line too long");
            }
        }
        return buf.size() == 0 ? null : buf.toString(StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String qs) {
        Map<String, String> map = new HashMap<>();
        if (qs == null || qs.isEmpty()) {
            return map;
        }
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    map.put(
                            URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                            URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8)
                    );
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return map;
    }

    private static String extractJsonString(String json, String key) {
        String marker = "\"" + key + "\"";
        int idx = json.indexOf(marker);
        if (idx < 0) {
            return "";
        }
        int colon = json.indexOf(':', idx + marker.length());
        if (colon < 0) {
            return "";
        }
        int p = colon + 1;
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) {
            p++;
        }
        if (p >= json.length() || json.charAt(p) != '"') {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int i = p + 1; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (esc) {
                switch (ch) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 < json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {
                                sb.append('u');
                            }
                        }
                    }
                    default -> sb.append(ch);
                }
                esc = false;
            } else if (ch == '\\') {
                esc = true;
            } else if (ch == '"') {
                break;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String buildSpeechHtml(String token) {
        return """
                <!DOCTYPE html>
                <html lang="vi">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>Ghi giọng nói thành chữ — Điều Khiển Từ Xa</title>
                <style>
                  * { box-sizing: border-box; font-family: "Segoe UI", system-ui, sans-serif; }
                  body { margin: 0; padding: 16px; background: #f4f6fa; color: #0f172a; }
                  .card { background: #fff; border: 1px solid #cbd5e1; border-radius: 12px; padding: 16px; }
                  .head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 12px; }
                  .title { font-size: 16px; font-weight: 700; }
                  .pill { font-size: 12px; font-weight: 600; padding: 4px 10px; border-radius: 999px; background: #e2e8f0; color: #334155; }
                  .pill.live { background: #dcfce7; color: #166534; }
                  .pill.err { background: #fee2e2; color: #991b1b; }
                  .row { display: flex; gap: 8px; margin-bottom: 12px; }
                  select, button { height: 36px; border-radius: 8px; border: 1px solid #cbd5e1; padding: 0 10px; font-size: 13px; background: #fff; }
                  button { cursor: pointer; font-weight: 600; }
                  button.primary { background: #2563eb; color: #fff; border-color: #2563eb; flex: 1; }
                  button.danger { background: #dc2626; color: #fff; border-color: #dc2626; flex: 1; }
                  .interim { min-height: 54px; padding: 10px; border-radius: 8px; background: #f8fafc; border: 1px dashed #94a3b8; font-size: 14px; color: #334155; margin-bottom: 10px; line-height: 1.45; }
                  .log { height: 125px; overflow-y: auto; padding: 10px; border-radius: 8px; background: #f8fafc; border: 1px solid #e2e8f0; font-size: 13px; line-height: 1.45; }
                  .log div { margin-bottom: 6px; }
                  .hint { font-size: 12px; color: #64748b; margin-top: 10px; line-height: 1.4; }
                </style>
                </head>
                <body>
                <div class="card">
                  <div class="head">
                    <div class="title">Ghi giọng nói thành chữ</div>
                    <div id="statusPill" class="pill">Đang khởi tạo...</div>
                  </div>
                  <div class="row">
                    <select id="speakerSel" title="Người đang nói">
                      <option value="Bạn">Người nói: Bạn</option>
                      <option value="Đối tác">Người nói: Đối tác</option>
                    </select>
                    <select id="langSel" title="Ngôn ngữ nhận dạng">
                      <option value="vi-VN" selected>Tiếng Việt</option>
                      <option value="en-US">English</option>
                    </select>
                    <button id="toggleBtn" class="primary" onclick="toggleMic()">Bắt đầu nghe</button>
                  </div>
                  <div id="interimBox" class="interim">Hãy cho phép Micro (nếu trình duyệt hỏi) rồi nói bình thường — mọi câu nói sẽ tự chép vào ứng dụng...</div>
                  <div id="sentLog" class="log"></div>
                  <div class="hint">Giữ cửa sổ nhỏ này mở trong lúc nói chuyện. Khi nói xong, quay lại ứng dụng bấm <b>Tóm tắt phiên</b>.</div>
                </div>
                <script>
                  const TOKEN = "%TOKEN%";
                  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
                  let rec = null;
                  let listening = false;
                  let userStopped = false;

                  function setStatus(text, cls) {
                    const el = document.getElementById('statusPill');
                    el.textContent = text;
                    el.className = 'pill ' + (cls || '');
                  }

                  async function postData(path, payload) {
                    try {
                      const res = await fetch(path + '?token=' + encodeURIComponent(TOKEN), {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify(payload)
                      });
                      if (!res.ok) stopMic(true);
                    } catch (_) {
                      // App desktop đã dừng phiên ghi
                      stopMic(true);
                      setStatus('Ứng dụng đã tắt ghi', '');
                    }
                  }

                  function appendSent(speaker, text) {
                    const box = document.getElementById('sentLog');
                    const d = document.createElement('div');
                    d.textContent = speaker + ': ' + text;
                    box.appendChild(d);
                    box.scrollTop = box.scrollHeight;
                  }

                  function startMic() {
                    if (!SR) {
                      setStatus('Trình duyệt không hỗ trợ', 'err');
                      document.getElementById('interimBox').textContent = 'Trình duyệt này không hỗ trợ Web Speech API. Hãy dùng Microsoft Edge hoặc Google Chrome.';
                      return;
                    }
                    userStopped = false;
                    rec = new SR();
                    rec.lang = document.getElementById('langSel').value;
                    rec.continuous = true;
                    rec.interimResults = true;
                    rec.maxAlternatives = 1;

                    rec.onstart = () => {
                      listening = true;
                      setStatus('Đang nghe Micro...', 'live');
                      const btn = document.getElementById('toggleBtn');
                      btn.textContent = 'Tạm dừng';
                      btn.className = 'danger';
                    };

                    rec.onresult = (ev) => {
                      const speaker = document.getElementById('speakerSel').value;
                      let interim = '';
                      for (let i = ev.resultIndex; i < ev.results.length; i++) {
                        const r = ev.results[i];
                        const txt = (r[0] && r[0].transcript) ? r[0].transcript.trim() : '';
                        if (!txt) continue;
                        if (r.isFinal) {
                          appendSent(speaker, txt);
                          postData('/api/transcript', { speaker: speaker, text: txt });
                        } else {
                          interim += (interim ? ' ' : '') + txt;
                        }
                      }
                      document.getElementById('interimBox').textContent = interim || 'Đang lắng nghe giọng nói của bạn...';
                      postData('/api/interim', { speaker: speaker, text: interim });
                    };

                    rec.onerror = (ev) => {
                      if (ev.error === 'not-allowed' || ev.error === 'service-not-allowed') {
                        userStopped = true;
                        setStatus('Chưa cấp quyền Micro', 'err');
                        document.getElementById('interimBox').textContent = 'Vui lòng bấm biểu tượng ổ khóa trên thanh địa chỉ để cho phép Micro, rồi bấm Bắt đầu nghe.';
                      } else if (ev.error === 'no-speech') {
                        // Tự tiếp tục nghe
                      } else {
                        setStatus('Lỗi: ' + ev.error, 'err');
                      }
                    };

                    rec.onend = () => {
                      listening = false;
                      if (!userStopped) {
                        setTimeout(() => { if (!userStopped) startMic(); }, 220);
                      } else {
                        setStatus('Đã tạm dừng', '');
                        const btn = document.getElementById('toggleBtn');
                        btn.textContent = 'Tiếp tục nghe';
                        btn.className = 'primary';
                      }
                    };

                    try { rec.start(); } catch (_) {}
                  }

                  function stopMic(silent) {
                    userStopped = true;
                    listening = false;
                    if (rec) {
                      try { rec.onend = null; rec.stop(); } catch (_) {}
                      rec = null;
                    }
                    const btn = document.getElementById('toggleBtn');
                    btn.textContent = 'Bắt đầu nghe';
                    btn.className = 'primary';
                    if (!silent) setStatus('Đã tạm dừng', '');
                  }

                  function toggleMic() {
                    if (listening) stopMic(false);
                    else startMic();
                  }

                  document.getElementById('langSel').addEventListener('change', () => {
                    if (listening) { stopMic(true); startMic(); }
                  });

                  setInterval(async () => {
                    try {
                      const res = await fetch('/api/ping?token=' + encodeURIComponent(TOKEN));
                      if (!res.ok) window.close();
                    } catch (_) {
                      stopMic(true);
                      window.close();
                    }
                  }, 3000);

                  window.addEventListener('beforeunload', () => {
                    try {
                      navigator.sendBeacon('/api/closed?token=' + encodeURIComponent(TOKEN), '{}');
                    } catch (_) {}
                  });

                  // Tự động bật nghe ngay khi mở cửa sổ
                  startMic();
                </script>
                </body>
                </html>
                """.replace("%TOKEN%", token);
    }
}
