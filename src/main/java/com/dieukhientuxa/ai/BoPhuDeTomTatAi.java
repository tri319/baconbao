package com.dieukhientuxa.ai;

import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Bộ máy Phụ đề & Tóm tắt hỗ trợ trực tuyến (Local-First, trung thực, không tạo dữ liệu giả):
 * - Thu nhận khung âm thanh PCM 16-bit từ BoXuLyDamThoai (cả 2 phía "Bạn" và "Đối tác"),
 *   phân đoạn câu nói theo khoảng lặng (VAD) và đóng gói WAV 16 kHz chuẩn.
 * - Nếu người dùng cấu hình máy chủ Whisper cục bộ (vd: http://127.0.0.1:8178/inference),
 *   sẽ gửi WAV qua HTTP loopback để nhận phụ đề tiếng Việt thời gian thực.
 * - Nếu CHƯA bật Whisper cục bộ, sẽ ghi nhận trung thực mốc hoạt động giọng nói (không bịa chữ)
 *   và vẫn ghi toàn bộ tin nhắn chat, truyền tệp, thao tác kỹ thuật trong phiên.
 * - Bộ tóm tắt trích xuất tiếng Việt tích hợp chạy 100% offline (hoặc nâng cao qua Ollama cục bộ tùy chọn).
 */
public final class BoPhuDeTomTatAi {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int VAD_SILENCE_END_MS = 950;
    private static final int VAD_MIN_SPEECH_MS = 450;
    private static final int VAD_MAX_UTTERANCE_MS = 12_000;
    private static final double VAD_RMS_THRESHOLD = 260.0;

    private static final String[] ISSUE_KEYWORDS = {
            "lỗi", "không kết nối", "mất mạng", "chậm", "lag", "giật", "sai pin", "mã pin",
            "từ chối", "bị chặn", "tường lửa", "firewall", "cổng", "port", "sql", "mật khẩu",
            "hỏng", "treo", "không vào", "không mở", "sự cố", "ngắt kết nối", "sha-256", "cảnh báo"
    };
    private static final String[] ACTION_KEYWORDS = {
            "đã gửi", "đã nhận", "đã cài", "đã bật", "đã tắt", "đã sửa", "đã mở", "đã kiểm tra",
            "khởi động lại", "đổi mã pin", "chuyển màn hình", "xóa", "cập nhật", "lưu", "kết nối",
            "xác nhận", "cấp quyền", "hoàn tất", "sao chép"
    };

    public record TranscriptLine(String time, String speaker, String source, String text) {
        public String formatted() {
            return "[" + time + "] " + speaker + " (" + source + "): " + text;
        }
    }

    public record SummaryResult(String summaryText, String recommendations, String engineSource) {
    }

    private static final class SpeakerBuffer {
        final ByteArrayOutputStream pcm = new ByteArrayOutputStream(32 * 1024);
        int sampleRate = 16_000;
        long speechMs = 0;
        long silenceMs = 0;
        boolean speaking = false;
    }

    private final QuanLyCsdlSql dbManager;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-AI-CaptionSummary");
        t.setDaemon(true);
        return t;
    });

    private final List<TranscriptLine> transcript = new ArrayList<>();
    private final ConcurrentHashMap<String, SpeakerBuffer> speakerBuffers = new ConcurrentHashMap<>();

    private volatile String whisperEndpointUrl = "";
    private volatile String ollamaEndpointUrl = "";
    private volatile String ollamaModel = "qwen2.5:3b";
    private volatile Consumer<TranscriptLine> onTranscriptAdded;

    public BoPhuDeTomTatAi(QuanLyCsdlSql dbManager) {
        this.dbManager = dbManager;
    }

    public void setOnTranscriptAdded(Consumer<TranscriptLine> listener) {
        this.onTranscriptAdded = listener;
    }

    public String getWhisperEndpointUrl() {
        return whisperEndpointUrl;
    }

    public String getOllamaEndpointUrl() {
        return ollamaEndpointUrl;
    }

    public String getOllamaModel() {
        return ollamaModel;
    }

    public void configureLocalEndpoints(String whisperUrl, String ollamaUrl, String model) {
        String cleanW = whisperUrl == null ? "" : whisperUrl.trim();
        String cleanO = ollamaUrl == null ? "" : ollamaUrl.trim();
        if (!cleanW.isEmpty() && !isAllowedAiEndpoint(cleanW)) {
            throw new IllegalArgumentException("Địa chỉ Whisper phải là http://127.0.0.1 / localhost hoặc https://");
        }
        if (!cleanO.isEmpty() && !isAllowedAiEndpoint(cleanO)) {
            throw new IllegalArgumentException("Địa chỉ Ollama phải là http://127.0.0.1 / localhost hoặc https://");
        }
        this.whisperEndpointUrl = cleanW;
        this.ollamaEndpointUrl = cleanO;
        this.ollamaModel = (model == null || model.isBlank()) ? "qwen2.5:3b" : model.trim();
    }

    /**
     * Chống SSRF: mặc định chỉ cho phép dịch vụ AI chạy cục bộ (loopback) hoặc kết nối HTTPS tường minh.
     */
    public static boolean isAllowedAiEndpoint(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if ("https".equals(scheme)) {
                return !host.isEmpty();
            }
            return "http".equals(scheme) && ("127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host));
        } catch (Exception ex) {
            return false;
        }
    }

    public synchronized void clearTranscript() {
        transcript.clear();
        speakerBuffers.clear();
    }

    public synchronized List<TranscriptLine> snapshotTranscript() {
        return new ArrayList<>(transcript);
    }

    public synchronized String formatFullTranscript() {
        StringBuilder sb = new StringBuilder();
        for (TranscriptLine line : transcript) {
            sb.append(line.formatted()).append('\n');
        }
        return sb.toString().trim();
    }

    public TranscriptLine appendLine(String speaker, String source, String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        TranscriptLine line = new TranscriptLine(
                LocalDateTime.now().format(TIME_FMT),
                (speaker == null || speaker.isBlank()) ? "Hệ thống" : speaker.trim(),
                (source == null || source.isBlank()) ? "Hội thoại" : source.trim(),
                text.trim()
        );
        synchronized (this) {
            transcript.add(line);
        }
        Consumer<TranscriptLine> cb = this.onTranscriptAdded;
        if (cb != null) {
            cb.accept(line);
        }
        return line;
    }

    /**
     * Nhận khung PCM 16-bit LE mono từ BoXuLyDamThoai (được gọi bất đồng bộ từ luồng âm thanh).
     */
    public void onSpeechPcmFrame(String speaker, byte[] pcmLittleEndian, int sampleRate) {
        if (pcmLittleEndian == null || pcmLittleEndian.length < 4) {
            return;
        }
        int samples = pcmLittleEndian.length / 2;
        int frameMs = Math.max(10, (samples * 1000) / Math.max(8000, sampleRate));
        double rms = computeRms(pcmLittleEndian, samples);

        SpeakerBuffer buf = speakerBuffers.computeIfAbsent(speaker, k -> new SpeakerBuffer());
        byte[] finalizedPcm = null;
        int finalizedRate = sampleRate;
        long finalizedMs = 0;

        synchronized (buf) {
            if (rms >= VAD_RMS_THRESHOLD) {
                buf.speaking = true;
                buf.sampleRate = sampleRate;
                buf.silenceMs = 0;
                buf.pcm.write(pcmLittleEndian, 0, pcmLittleEndian.length);
                buf.speechMs += frameMs;
            } else if (buf.speaking) {
                buf.pcm.write(pcmLittleEndian, 0, pcmLittleEndian.length);
                buf.silenceMs += frameMs;
            }

            if (buf.speaking && (buf.silenceMs >= VAD_SILENCE_END_MS || buf.speechMs >= VAD_MAX_UTTERANCE_MS)) {
                if (buf.speechMs >= VAD_MIN_SPEECH_MS) {
                    finalizedPcm = buf.pcm.toByteArray();
                    finalizedRate = buf.sampleRate;
                    finalizedMs = buf.speechMs;
                }
                buf.pcm.reset();
                buf.speechMs = 0;
                buf.silenceMs = 0;
                buf.speaking = false;
            }
        }

        if (finalizedPcm != null) {
            final byte[] pcmClip = finalizedPcm;
            final int rate = finalizedRate;
            final long durationMs = finalizedMs;
            aiExecutor.execute(() -> processSpeechUtterance(speaker, pcmClip, rate, durationMs));
        }
    }

    private void processSpeechUtterance(String speaker, byte[] pcm, int sampleRate, long durationMs) {
        String endpoint = this.whisperEndpointUrl;
        if (endpoint != null && !endpoint.isBlank() && isAllowedAiEndpoint(endpoint)) {
            try {
                byte[] wav = encodeWavPcm16(pcm, sampleRate);
                String text = sendToLocalWhisper(endpoint, wav);
                if (text != null && !text.isBlank()) {
                    appendLine(speaker, "Whisper cục bộ", text);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        double sec = durationMs / 1000.0;
        appendLine(speaker, "Hoạt động giọng nói",
                String.format(Locale.ROOT, "Đã phát âm %.1f giây (chưa bật máy chủ Whisper cục bộ để chuyển thành chữ)", sec));
    }

    /**
     * Tổng hợp tóm tắt phiên hỗ trợ từ dữ liệu thật trong transcript.
     * Nếu có cấu hình Ollama cục bộ thì gọi nâng cấp; nếu không thì dùng bộ trích xuất tiếng Việt tích hợp.
     */
    public SummaryResult generateSummary(String peerName) {
        List<TranscriptLine> lines = snapshotTranscript();
        SummaryResult extractive = summarizeExtractive(lines, peerName);

        String ollama = this.ollamaEndpointUrl;
        if (ollama != null && !ollama.isBlank() && !lines.isEmpty() && isAllowedAiEndpoint(ollama)) {
            try {
                String llmText = callLocalOllama(ollama, this.ollamaModel, peerName, formatFullTranscript());
                if (llmText != null && !llmText.isBlank()) {
                    return new SummaryResult(llmText.trim(), extractive.recommendations(), "Ollama_Local (" + ollamaModel + ")");
                }
            } catch (Exception ignored) {
            }
        }
        return extractive;
    }

    public SummaryResult summarizeExtractive(List<TranscriptLine> lines, String peerName) {
        if (lines == null || lines.isEmpty()) {
            return new SummaryResult(
                    "Chưa có nội dung hội thoại, phụ đề giọng nói hoặc sự kiện thao tác nào trong phiên để tóm tắt.",
                    "Hãy trao đổi qua Chat, bật đàm thoại giọng nói (kèm Whisper cục bộ nếu cần phụ đề chữ) hoặc thêm ghi chú phiên.",
                    "CucBo_TrichRut"
            );
        }

        List<String> issues = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        Set<String> recs = new LinkedHashSet<>();
        int chatCount = 0;
        int voiceCount = 0;
        int eventCount = 0;

        for (TranscriptLine line : lines) {
            String src = line.source().toLowerCase(Locale.ROOT);
            if (src.contains("giọng nói") || src.contains("whisper")) {
                voiceCount++;
            } else if (src.contains("chat") || src.contains("ghi chú")) {
                chatCount++;
            } else {
                eventCount++;
            }

            String low = line.text().toLowerCase(Locale.ROOT);
            boolean isIssue = containsAny(low, ISSUE_KEYWORDS);
            boolean isAction = containsAny(low, ACTION_KEYWORDS);

            if (isAction && !low.contains("bị lỗi") && !low.contains("không kết nối") && !low.contains("lỗi truyền tệp")) {
                if (actions.size() < 6) {
                    actions.add("- [" + line.time() + "] " + line.speaker() + ": " + line.text());
                }
            } else if (isIssue) {
                if (issues.size() < 6) {
                    issues.add("- [" + line.time() + "] " + line.speaker() + ": " + line.text());
                }
            } else if (isAction && actions.size() < 6) {
                actions.add("- [" + line.time() + "] " + line.speaker() + ": " + line.text());
            }

            if (low.contains("lỗi tệp") || low.contains("không khớp") || low.contains("hỏng")) {
                recs.add("Kiểm tra lại kết nối và gửi lại tệp tin bị lỗi toàn vẹn SHA-256.");
            }
            if (low.contains("sai pin") || low.contains("mã pin") || low.contains("tạm khóa")) {
                recs.add("Đổi mã PIN 6 số mới và rà soát cảnh báo trong mục Phát hiện bất thường.");
            }
            if (low.contains("chậm") || low.contains("lag") || low.contains("rtt") || low.contains("mất mạng")) {
                recs.add("Chuyển chất lượng hình ảnh sang chế độ 'Tốc độ cao' hoặc dùng mạng LAN/dây.");
            }
            if (low.contains("sql") || low.contains("1433")) {
                recs.add("Kiểm tra dịch vụ SQL Server (SQLEXPRESS) và quy tắc tường lửa cổng TCP 1433.");
            }
            if (low.contains("tường lửa") || low.contains("firewall") || low.contains("cổng") || low.contains("9500")) {
                recs.add("Chạy tệp Mo_Cong_Tuong_Lua.bat hoặc kiểm tra AP Isolation trên bộ phát Wi-Fi.");
            }
        }

        if (recs.isEmpty()) {
            recs.add("Lưu biên bản phiên hỗ trợ vào SQL Server (dbo.TomTatPhienAi) để đối chiếu khi cần.");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Đối tác: ").append((peerName == null || peerName.isBlank()) ? "Phiên hỗ trợ hiện tại" : peerName).append('\n');
        sb.append("Thống kê ghi nhận: ").append(chatCount).append(" tin nhắn/ghi chú, ")
                .append(voiceCount).append(" đoạn giọng nói, ").append(eventCount).append(" sự kiện hệ thống.\n\n");

        sb.append("1. Vấn đề / Nội dung chính được nhắc tới:\n");
        if (issues.isEmpty()) {
            sb.append("- Không ghi nhận từ khóa sự cố cụ thể.\n");
        } else {
            for (String i : issues) {
                sb.append(i).append('\n');
            }
        }

        sb.append("\n2. Các thao tác đã thực hiện:\n");
        if (actions.isEmpty()) {
            sb.append("- Chưa ghi nhận thao tác kỹ thuật cụ thể.\n");
        } else {
            for (String a : actions) {
                sb.append(a).append('\n');
            }
        }

        StringBuilder recText = new StringBuilder();
        for (String r : recs) {
            recText.append("- ").append(r).append('\n');
        }
        sb.append("\n3. Đề xuất bước tiếp theo:\n").append(recText);

        return new SummaryResult(sb.toString().trim(), recText.toString().trim(), "CucBo_TrichRut");
    }

    public long saveSummaryToDb(String peerName, SummaryResult result) {
        if (dbManager == null || !dbManager.isOnline() || result == null) {
            return -1L;
        }
        return dbManager.saveSessionSummarySync(
                null,
                peerName,
                formatFullTranscript(),
                result.summaryText(),
                result.recommendations(),
                result.engineSource()
        );
    }

    public static byte[] encodeWavPcm16(byte[] pcmLittleEndian, int sampleRate) {
        int dataLen = pcmLittleEndian.length;
        int totalSize = 44 + dataLen;
        ByteBuffer bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        bb.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        bb.putInt(totalSize - 8);
        bb.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        bb.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        bb.putInt(16);
        bb.putShort((short) 1); // PCM
        bb.putShort((short) 1); // mono
        bb.putInt(sampleRate);
        bb.putInt(sampleRate * 2); // byte rate
        bb.putShort((short) 2); // block align
        bb.putShort((short) 16); // bits per sample
        bb.put("data".getBytes(StandardCharsets.US_ASCII));
        bb.putInt(dataLen);
        bb.put(pcmLittleEndian);
        return bb.array();
    }

    private String sendToLocalWhisper(String endpoint, byte[] wavBytes) throws IOException, InterruptedException {
        String boundary = "----DKTXBoundary" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream(wavBytes.length + 512);
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n";
        body.write(header.getBytes(StandardCharsets.UTF_8));
        body.write(wavBytes);
        String tail = "\r\n--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"language\"\r\n\r\nvi\r\n"
                + "--" + boundary + "--\r\n";
        body.write(tail.getBytes(StandardCharsets.UTF_8));

        HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            return "";
        }
        return extractJsonTextField(resp.body(), "text");
    }

    private String callLocalOllama(String baseUrl, String model, String peerName, String transcriptText)
            throws IOException, InterruptedException {
        String url = baseUrl.endsWith("/") ? baseUrl + "api/generate" : baseUrl + "/api/generate";
        String prompt = "Hãy tóm tắt ngắn gọn bằng tiếng Việt biên bản phiên hỗ trợ điều khiển máy tính từ xa với "
                + (peerName == null ? "đối tác" : peerName)
                + " gồm 3 mục: (1) Vấn đề gặp phải, (2) Thao tác đã làm, (3) Bước tiếp theo. Chỉ dựa trên nội dung sau, không bịa đặt:\n\n"
                + transcriptText;
        String payload = "{\"model\":\"" + escapeJson(model) + "\",\"prompt\":\"" + escapeJson(prompt) + "\",\"stream\":false}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            return "";
        }
        return extractJsonTextField(resp.body(), "response");
    }

    private static double computeRms(byte[] pcm, int samples) {
        long sumSq = 0L;
        for (int i = 0; i < samples; i++) {
            int lo = pcm[i * 2] & 0xFF;
            int hi = pcm[i * 2 + 1];
            int s = (hi << 8) | lo;
            sumSq += (long) s * s;
        }
        return Math.sqrt((double) sumSq / Math.max(1, samples));
    }

    private static boolean containsAny(String text, String[] keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
    }

    private static String extractJsonTextField(String json, String key) {
        if (json == null) {
            return "";
        }
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx < 0) {
            return "";
        }
        int colon = json.indexOf(':', idx + pattern.length());
        int start = colon >= 0 ? json.indexOf('"', colon + 1) : -1;
        if (start < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int i = start + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (esc) {
                switch (c) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> sb.append(c);
                }
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    public void shutdown() {
        aiExecutor.shutdownNow();
    }
}
