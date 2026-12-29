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

    private static final int MAX_TRANSCRIPT_LINES = 2000;
    private static final String[] PROBLEM_REQUEST_KEYWORDS = {
            "lỗi", "không kết nối", "mất mạng", "chậm", "lag", "giật", "sai pin", "sai mã pin",
            "từ chối", "bị chặn", "hỏng", "treo", "không vào", "không mở", "sự cố",
            "ngắt kết nối", "cảnh báo", "thất bại", "không khớp", "không chạy", "không in được",
            "bị đứng", "cần", "nhờ", "giúp", "muốn", "hướng dẫn", "hỏi", "tại sao", "làm sao", "kiểm tra giúp"
    };
    private static final String[] ACTION_RESULT_KEYWORDS = {
            "đã gửi", "đã nhận", "đã cài", "đã bật", "đã tắt", "đã sửa", "đã khắc phục",
            "đã mở", "đã kiểm tra", "đã kết nối", "khởi động lại", "đổi mã pin", "chuyển màn hình",
            "đã xóa", "cập nhật", "đã lưu", "xác nhận", "cấp quyền", "hoàn tất", "sao chép",
            "xong rồi", "đã xong", "chạy được", "bình thường", "thành công", "thống nhất", "đã chốt", "ok rồi"
    };
    private static final String[] FOLLOWUP_KEYWORDS = {
            "nhớ", "đừng quên", "sẽ ", "ngày mai", "tuần sau", "trước ", "hạn ", "deadline",
            "gửi lại", "kiểm tra lại", "nộp ", "chỉnh lại", "cập nhật lại", "báo lại", "lưu ý", "cần làm"
    };
    private static final Set<String> VIET_STOPWORDS = Set.copyOf(java.util.Arrays.asList(
            "là", "của", "và", "thì", "mà", "cái", "này", "kia", "một", "các", "những", "có",
            "được", "không", "cho", "với", "trong", "ra", "vào", "đi", "lại", "đến", "từ", "về",
            "nhé", "nha", "ơi", "mình", "bạn", "tôi", "anh", "em", "chị", "họ", "nó", "đã", "đang",
            "sẽ", "rất", "quá", "cũng", "vẫn", "nên", "hay", "hoặc", "nếu", "khi", "để", "vì", "do",
            "như", "vậy", "thế", "sao", "gì", "nào", "đây", "đó", "ấy", "rồi", "thôi", "nhỉ", "lắm",
            "luôn", "ngay", "hết", "tất", "cả", "mọi", "bây", "giờ", "hôm", "nay", "vừa", "mới",
            "thử", "xem", "chút", "cứ", "phải", "bị", "chưa", "nhiều", "hơn", "nhất", "alo", "vâng",
            "dạ", "cảm", "ơn", "chào", "xin", "ok", "oke", "okay", "nhưng", "tuy", "còn"
    ));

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
    private final java.util.concurrent.atomic.AtomicLong transcriptEpoch = new java.util.concurrent.atomic.AtomicLong(0L);
    private final java.util.concurrent.atomic.AtomicBoolean voipHintLogged = new java.util.concurrent.atomic.AtomicBoolean(false);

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
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            if ("https".equals(scheme)) {
                return !host.isEmpty();
            }
            return "http".equals(scheme) && ("127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host));
        } catch (Exception ex) {
            return false;
        }
    }

    public synchronized void clearTranscript() {
        transcriptEpoch.incrementAndGet();
        voipHintLogged.set(false);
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
            while (transcript.size() > MAX_TRANSCRIPT_LINES) {
                transcript.remove(0);
            }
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
            final long epoch = transcriptEpoch.get();
            submitAiTask(() -> processSpeechUtterance(speaker, pcmClip, rate, durationMs, epoch));
        }
    }

    /**
     * Đẩy toàn bộ câu nói còn dang dở trong bộ đệm VAD ra xử lý (gọi khi tắt mic hoặc kết thúc cuộc gọi VoIP).
     */
    public void flushAllSpeakers() {
        final long epoch = transcriptEpoch.get();
        for (java.util.Map.Entry<String, SpeakerBuffer> entry : speakerBuffers.entrySet()) {
            String speaker = entry.getKey();
            SpeakerBuffer buf = entry.getValue();
            byte[] clip = null;
            int rate = 16_000;
            long dur = 0L;
            synchronized (buf) {
                if (buf.speaking && buf.speechMs >= VAD_MIN_SPEECH_MS && buf.pcm.size() > 0) {
                    clip = buf.pcm.toByteArray();
                    rate = buf.sampleRate;
                    dur = buf.speechMs;
                }
                buf.pcm.reset();
                buf.speechMs = 0;
                buf.silenceMs = 0;
                buf.speaking = false;
            }
            if (clip != null) {
                final byte[] c = clip;
                final int r = rate;
                final long d = dur;
                submitAiTask(() -> processSpeechUtterance(speaker, c, r, d, epoch));
            }
        }
    }

    private void submitAiTask(Runnable task) {
        if (!aiExecutor.isShutdown()) {
            try {
                aiExecutor.execute(task);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
            }
        }
    }

    private void processSpeechUtterance(String speaker, byte[] pcm, int sampleRate, long durationMs, long expectedEpoch) {
        if (transcriptEpoch.get() != expectedEpoch) {
            return;
        }
        String endpoint = this.whisperEndpointUrl;
        boolean whisperConfigured = endpoint != null && !endpoint.isBlank() && isAllowedAiEndpoint(endpoint);
        boolean whisperFailed = false;
        if (whisperConfigured) {
            try {
                byte[] wav = encodeWavPcm16(pcm, sampleRate);
                String text = sendToLocalWhisper(endpoint, wav);
                if (transcriptEpoch.get() != expectedEpoch) {
                    return;
                }
                if (text != null && !text.isBlank()) {
                    appendLine(speaker, "Whisper cục bộ", text);
                    return;
                }
                whisperFailed = true;
            } catch (Exception ignored) {
                whisperFailed = true;
            }
        }
        if (transcriptEpoch.get() != expectedEpoch) {
            return;
        }
        if (whisperFailed) {
            double sec = durationMs / 1000.0;
            appendLine(speaker, "Hoạt động giọng nói",
                    String.format(Locale.ROOT, "Đã phát âm %.1f giây (máy chủ Whisper cục bộ không phản hồi)", sec));
        } else if (voipHintLogged.compareAndSet(false, true)) {
            appendLine("Hệ thống", "Hướng dẫn",
                    "Đã nhận tín hiệu giọng nói VoIP — hãy bấm nút \"Ghi giọng nói\" để tự động chuyển lời nói tiếng Việt thành văn bản.");
        }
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
                    "Chưa có nội dung lời nói, tin nhắn hay thao tác nào trong phiên để tóm tắt.\n"
                            + "Hãy bấm \"Ghi giọng nói\" để nói tiếng Việt trực tiếp, nhắn tin trong phiên hoặc nhập ghi chú rồi bấm \"Tóm tắt phiên\".",
                    "Bấm \"Ghi giọng nói\" hoặc trao đổi trong phiên trước khi tạo bản tóm tắt.",
                    "TomTat_ThongMinh"
            );
        }

        List<TranscriptLine> dialogueLines = new ArrayList<>();
        List<TranscriptLine> eventLines = new ArrayList<>();
        int chatCount = 0;
        int voiceCount = 0;
        int eventCount = 0;

        for (TranscriptLine line : lines) {
            String src = line.source().toLowerCase(Locale.ROOT);
            String txt = line.text() == null ? "" : line.text().trim();
            if (txt.isEmpty()) {
                continue;
            }
            if (src.contains("hướng dẫn") || txt.contains("chưa bật máy chủ Whisper")) {
                continue;
            }
            if (src.contains("giọng nói") || src.contains("whisper")) {
                voiceCount++;
                dialogueLines.add(line);
            } else if (src.contains("chat") || src.contains("ghi chú") || src.contains("hội thoại")) {
                chatCount++;
                dialogueLines.add(line);
            } else {
                eventCount++;
                eventLines.add(line);
            }
        }

        if (dialogueLines.isEmpty() && eventLines.isEmpty()) {
            return new SummaryResult(
                    "Chưa có câu thoại hay sự kiện đáng kể nào để tóm tắt.\n"
                            + "Hãy bấm \"Bật ghi giọng nói\" để tự động chép lại toàn bộ lời nói tiếng Việt trước khi bấm \"Tóm tắt phiên\".",
                    "Bật ghi giọng nói tiếng Việt để chuyển lời nói thành chữ.",
                    "TomTat_ThongMinh"
            );
        }

        // 1. Tính tần suất từ khóa (loại bỏ stopword tiếng Việt) để rút trích chủ đề chính & chấm điểm câu quan trọng
        java.util.Map<String, Integer> wordFreq = new java.util.HashMap<>();
        List<Set<String>> dialogueTokens = new ArrayList<>(dialogueLines.size());
        for (TranscriptLine dl : dialogueLines) {
            Set<String> toks = tokenizeMeaningful(dl.text());
            dialogueTokens.add(toks);
            for (String w : toks) {
                wordFreq.merge(w, 1, Integer::sum);
            }
        }
        for (TranscriptLine ev : eventLines) {
            for (String w : tokenizeMeaningful(ev.text())) {
                wordFreq.merge(w, 1, Integer::sum);
            }
        }

        List<String> topTopics = wordFreq.entrySet().stream()
                .filter(e -> e.getKey().length() >= 3)
                .sorted((a, b) -> {
                    int cmp = Integer.compare(b.getValue(), a.getValue());
                    return cmp != 0 ? cmp : Integer.compare(b.getKey().length(), a.getKey().length());
                })
                .limit(6)
                .map(java.util.Map.Entry::getKey)
                .toList();

        // 2. Chấm điểm độ quan trọng từng phát ngôn & loại bỏ trùng lặp gần giống nhau
        List<int[]> scoredIndices = new ArrayList<>();
        List<String> requestsOrIssues = new ArrayList<>();
        List<String> actionsDone = new ArrayList<>();
        Set<String> nextSteps = new LinkedHashSet<>();

        int totalDlg = dialogueLines.size();
        for (int i = 0; i < totalDlg; i++) {
            TranscriptLine line = dialogueLines.get(i);
            String txt = line.text().trim();
            String low = txt.toLowerCase(Locale.ROOT);
            Set<String> toks = dialogueTokens.get(i);

            double score = 0.0;
            for (String w : toks) {
                score += wordFreq.getOrDefault(w, 1);
            }
            if (!toks.isEmpty()) {
                score = score / Math.sqrt(toks.size());
            }
            if (i == 0) {
                score += 1.6; // Câu mở đầu thường nêu mục tiêu/yêu cầu chính
            }
            if (i == totalDlg - 1 && totalDlg > 1) {
                score += 1.2; // Câu kết thúc thường nêu kết luận/chốt việc
            }

            boolean isQuestionOrIssue = txt.contains("?") || containsAny(low, PROBLEM_REQUEST_KEYWORDS);
            boolean isActionResult = containsAny(low, ACTION_RESULT_KEYWORDS);
            boolean isFollowUp = containsAny(low, FOLLOWUP_KEYWORDS);
            boolean isResolvedMsg = low.contains("thành công") || low.contains("đã sửa")
                    || low.contains("đã khắc phục") || low.contains("xong rồi") || low.contains("bình thường");

            if (isQuestionOrIssue) {
                score += 1.4;
            }
            if (isActionResult) {
                score += 1.3;
            }
            if (isFollowUp) {
                score += 1.5;
            }
            scoredIndices.add(new int[]{i, (int) Math.round(score * 100.0)});

            String bullet = "- [" + line.time() + "] " + line.speaker() + ": " + txt;
            if (isQuestionOrIssue && !isResolvedMsg) {
                if (requestsOrIssues.size() < 5) {
                    requestsOrIssues.add(bullet);
                }
            }
            if (isActionResult) {
                if (actionsDone.size() < 6) {
                    actionsDone.add(bullet);
                }
            }
            if (isFollowUp) {
                nextSteps.add(line.speaker() + ": " + txt);
            }
            collectTechnicalRecommendations(low, nextSteps);
        }

        // Thêm sự kiện kỹ thuật thực tế (truyền tệp, kết nối, đổi màn hình, riêng tư...) vào mục Thao tác
        for (TranscriptLine ev : eventLines) {
            String low = ev.text().toLowerCase(Locale.ROOT);
            collectTechnicalRecommendations(low, nextSteps);
            if (actionsDone.size() < 8) {
                actionsDone.add("- [" + ev.time() + "] " + ev.text());
            }
        }

        // Chọn tối đa 5 câu tiêu biểu nhất, không trùng lặp, giữ nguyên thứ tự thời gian
        scoredIndices.sort((a, b) -> Integer.compare(b[1], a[1]));
        List<Integer> selectedIdx = new ArrayList<>();
        int maxHighlights = Math.min(5, Math.max(2, (int) Math.ceil(totalDlg * 0.6)));
        for (int[] pair : scoredIndices) {
            if (selectedIdx.size() >= maxHighlights) {
                break;
            }
            int idx = pair[0];
            if (!isNearDuplicate(dialogueTokens.get(idx), selectedIdx, dialogueTokens)) {
                selectedIdx.add(idx);
            }
        }
        java.util.Collections.sort(selectedIdx);

        StringBuilder sb = new StringBuilder();
        String safePeer = (peerName == null || peerName.isBlank()) ? "Phiên hỗ trợ hiện tại" : peerName;
        sb.append("BIÊN BẢN TÓM TẮT PHIÊN — ").append(safePeer).append('\n');
        sb.append("Ghi nhận: ").append(voiceCount).append(" câu nói, ")
                .append(chatCount).append(" tin nhắn/ghi chú, ")
                .append(eventCount).append(" thao tác hệ thống.");
        if (!topTopics.isEmpty()) {
            sb.append("\nChủ đề chính: ").append(String.join(", ", topTopics));
        }
        sb.append("\n\n");

        sb.append("1. Nội dung chính đã trao đổi:\n");
        if (selectedIdx.isEmpty()) {
            for (int i = 0; i < Math.min(4, eventLines.size()); i++) {
                TranscriptLine ev = eventLines.get(i);
                sb.append("- [").append(ev.time()).append("] ").append(ev.text()).append('\n');
            }
        } else {
            for (int idx : selectedIdx) {
                TranscriptLine dl = dialogueLines.get(idx);
                sb.append("- [").append(dl.time()).append("] ").append(dl.speaker()).append(": ").append(dl.text()).append('\n');
            }
        }

        if (!requestsOrIssues.isEmpty()) {
            sb.append("\n2. Yêu cầu / Vấn đề được nêu ra:\n");
            for (String item : requestsOrIssues) {
                sb.append(item).append('\n');
            }
        }

        if (!actionsDone.isEmpty()) {
            sb.append("\n").append(requestsOrIssues.isEmpty() ? "2" : "3").append(". Thao tác & Kết quả đã thực hiện:\n");
            for (String act : actionsDone) {
                sb.append(act).append('\n');
            }
        }

        if (nextSteps.isEmpty()) {
            nextSteps.add("Đối chiếu lại nội dung trao đổi trên và xác nhận hoàn tất công việc với đối tác.");
        }
        int nextNum = 2 + (requestsOrIssues.isEmpty() ? 0 : 1) + (actionsDone.isEmpty() ? 0 : 1);
        StringBuilder recText = new StringBuilder();
        for (String r : nextSteps) {
            recText.append("- ").append(r).append('\n');
        }
        sb.append("\n").append(nextNum).append(". Việc cần làm tiếp theo / Ghi nhớ:\n").append(recText);

        return new SummaryResult(sb.toString().trim(), recText.toString().trim(), "TomTat_ThongMinh");
    }

    private static void collectTechnicalRecommendations(String low, Set<String> recs) {
        if (low.contains("lỗi tệp") || low.contains("không khớp") || low.contains("hỏng")) {
            recs.add("Kiểm tra lại kết nối và gửi lại tệp tin bị lỗi toàn vẹn SHA-256.");
        }
        if (low.contains("sai pin") || low.contains("mã pin") || low.contains("tạm khóa")) {
            recs.add("Đổi mã PIN 6 số mới và rà soát cảnh báo trong mục Phát hiện bất thường.");
        }
        if (low.contains("chậm") || low.contains("lag") || low.contains("rtt") || low.contains("mất mạng")) {
            recs.add("Kiểm tra độ ổn định kết nối Internet hoặc ưu tiên kết nối mạng LAN / Wi-Fi băng tần 5 GHz.");
        }
        if (low.contains("sql") || low.contains("1433")) {
            recs.add("Kiểm tra dịch vụ SQL Server (SQLEXPRESS) và quy tắc tường lửa cổng TCP 1433.");
        }
        if (low.contains("tường lửa") || low.contains("firewall") || low.contains("9500")) {
            recs.add("Chạy tệp Mo_Cong_Tuong_Lua.bat hoặc kiểm tra AP Isolation trên bộ phát Wi-Fi.");
        }
    }

    private static Set<String> tokenizeMeaningful(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }
        String[] raw = text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}._-]+");
        for (String w : raw) {
            String clean = w.replaceAll("^[._-]+|[._-]+$", "");
            if (clean.length() >= 2 && !VIET_STOPWORDS.contains(clean)) {
                tokens.add(clean);
            }
        }
        return tokens;
    }

    private static boolean isNearDuplicate(Set<String> candidate, List<Integer> chosenIndices, List<Set<String>> allTokens) {
        if (candidate.isEmpty()) {
            return false;
        }
        for (int idx : chosenIndices) {
            Set<String> other = allTokens.get(idx);
            if (other.isEmpty()) {
                continue;
            }
            int common = 0;
            for (String w : candidate) {
                if (other.contains(w)) {
                    common++;
                }
            }
            double jaccard = (double) common / Math.max(1, candidate.size() + other.size() - common);
            if (jaccard >= 0.72) {
                return true;
            }
        }
        return false;
    }

    public long saveSummaryToDb(String peerName, SummaryResult result) {
        return saveSummaryToDb(peerName, result, formatFullTranscript());
    }

    public long saveSummaryToDb(String peerName, SummaryResult result, String transcriptSnapshot) {
        if (dbManager == null || !dbManager.isOnline() || result == null) {
            return -1L;
        }
        return dbManager.saveSessionSummarySync(
                null,
                peerName,
                transcriptSnapshot != null ? transcriptSnapshot : formatFullTranscript(),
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
        String trimmed = baseUrl.trim();
        String url;
        if (trimmed.toLowerCase(Locale.ROOT).endsWith("/api/generate")) {
            url = trimmed;
        } else {
            url = trimmed.endsWith("/") ? trimmed + "api/generate" : trimmed + "/api/generate";
        }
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
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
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
        if (colon < 0) {
            return "";
        }
        int pos = colon + 1;
        while (pos < json.length() && Character.isWhitespace(json.charAt(pos))) {
            pos++;
        }
        if (pos >= json.length() || json.charAt(pos) != '"') {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int i = pos + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (esc) {
                switch (c) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (i + 4 < json.length()) {
                            String hex = json.substring(i + 1, i + 5);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {
                                sb.append('u');
                            }
                        }
                    }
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
