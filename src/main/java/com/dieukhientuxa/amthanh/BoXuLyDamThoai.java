package com.dieukhientuxa.amthanh;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

/**
 * Full-Duplex Real-Time VoIP Audio Engine for DieuKhienTuXa.
 * - Captures 16 kHz (or 8 kHz fallback) 16-bit mono PCM speech in ultra-low-latency 20 ms frames.
 * - Applies an adaptive RMS Noise Gate with 180 ms speech hangover tail (suppresses background fan/cafe hiss
 *   and consumes 0 bytes/s bandwidth during silence).
 * - Compresses 2:1 using ITU-T G.711 mu-law (320 bytes per 20 ms frame @ 16 kHz) for encrypted AES-256-GCM transport.
 * - Plays incoming voice frames through a bounded 140 ms adaptive jitter buffer so audio latency never drifts.
 */
public final class BoXuLyDamThoai {

    public static final int DEFAULT_SAMPLE_RATE = 16_000;
    public static final int FALLBACK_SAMPLE_RATE = 8_000;
    public static final int FRAME_DURATION_MS = 20;

    // Noise gate RMS threshold (out of 32768) + 9 frames (180 ms) hangover to preserve natural word endings
    private static final double NOISE_GATE_RMS_THRESHOLD = 195.0;
    private static final int NOISE_GATE_HANGOVER_FRAMES = 9;
    private static final int MAX_JITTER_QUEUE_FRAMES = 7; // 140 ms max latency cap

    // Header byte 0 inside each AUDIO_FRAME payload encodes sample rate: 16 = 16 kHz, 8 = 8 kHz
    private static final byte RATE_TAG_16K = 16;
    private static final byte RATE_TAG_8K = 8;

    private final Consumer<byte[]> outgoingPacketSender;
    private final AtomicBoolean callActive = new AtomicBoolean(false);
    private final AtomicBoolean micMuted = new AtomicBoolean(false);
    private final BlockingQueue<byte[]> playbackQueue = new LinkedBlockingQueue<>(32);
    private volatile SpeechFrameListener speechFrameListener;

    @FunctionalInterface
    public interface SpeechFrameListener {
        void onPcmFrame(String speakerLabel, byte[] pcmLittleEndian, int sampleRate);
    }

    public void setSpeechFrameListener(SpeechFrameListener listener) {
        this.speechFrameListener = listener;
    }

    private volatile TargetDataLine micLine;
    private volatile SourceDataLine speakerLine;
    private volatile int activeSpeakerRate = 0;
    private volatile boolean micHardwareAvailable = false;
    private Thread captureThread;
    private Thread playbackThread;

    public BoXuLyDamThoai(Consumer<byte[]> outgoingPacketSender) {
        this.outgoingPacketSender = outgoingPacketSender;
    }

    public boolean isCallActive() {
        return callActive.get();
    }

    public boolean isMicMuted() {
        return micMuted.get();
    }

    public void setMicMuted(boolean muted) {
        this.micMuted.set(muted);
    }

    public boolean isMicHardwareAvailable() {
        return micHardwareAvailable;
    }

    /**
     * Starts real-time audio playback + optional microphone capture.
     * Returns a short Vietnamese status description of available audio hardware.
     */
    public synchronized String startCall(boolean startMicUnmuted) {
        if (callActive.get()) {
            micMuted.set(!startMicUnmuted);
            return micHardwareAvailable ? "Đang đàm thoại 2 chiều" : "Đang nghe âm thanh (không tìm thấy Micro)";
        }

        playbackQueue.clear();
        micMuted.set(!startMicUnmuted);
        callActive.set(true);

        playbackThread = new Thread(this::playbackLoop, "DieuKhienTuXa-VoIP-Speaker");
        playbackThread.setDaemon(true);
        playbackThread.setPriority(Thread.MAX_PRIORITY - 1);
        playbackThread.start();

        int captureRate = openMicrophoneLine();
        if (captureRate > 0) {
            micHardwareAvailable = true;
            final int rate = captureRate;
            captureThread = new Thread(() -> captureLoop(rate), "DieuKhienTuXa-VoIP-MicCapture");
            captureThread.setDaemon(true);
            captureThread.setPriority(Thread.MAX_PRIORITY - 1);
            captureThread.start();
            return "Đã bật đàm thoại giọng nói (" + (rate / 1000) + " kHz • AES-256-GCM)";
        } else {
            micHardwareAvailable = false;
            return "Không tìm thấy Micro trên máy này — Đã bật Loa để nghe đối tác nói";
        }
    }

    public synchronized void stopCall() {
        if (!callActive.getAndSet(false)) {
            return;
        }
        playbackQueue.clear();

        TargetDataLine mic = this.micLine;
        this.micLine = null;
        if (mic != null) {
            try {
                mic.stop();
            } catch (Exception ignored) {
            }
            try {
                mic.close();
            } catch (Exception ignored) {
            }
        }

        SourceDataLine spk = this.speakerLine;
        this.speakerLine = null;
        this.activeSpeakerRate = 0;
        if (spk != null) {
            try {
                spk.stop();
            } catch (Exception ignored) {
            }
            try {
                spk.close();
            } catch (Exception ignored) {
            }
        }

        if (captureThread != null) {
            captureThread.interrupt();
            captureThread = null;
        }
        if (playbackThread != null) {
            playbackThread.interrupt();
            playbackThread = null;
        }
    }

    /**
     * Enqueues an incoming mu-law voice packet into the bounded low-latency jitter buffer.
     */
    public void acceptIncomingAudioPacket(byte[] packet) {
        if (!callActive.get() || packet == null || packet.length < 2) {
            return;
        }
        // Drop oldest frame if jitter spike queued > 140 ms so voice stays strictly real-time
        while (playbackQueue.size() >= MAX_JITTER_QUEUE_FRAMES) {
            playbackQueue.poll();
        }
        playbackQueue.offer(packet);
    }

    private int openMicrophoneLine() {
        for (int rate : new int[]{DEFAULT_SAMPLE_RATE, FALLBACK_SAMPLE_RATE}) {
            try {
                AudioFormat fmt = buildPcmFormat(rate);
                DataLine.Info info = new DataLine.Info(TargetDataLine.class, fmt);
                if (AudioSystem.isLineSupported(info)) {
                    TargetDataLine line = (TargetDataLine) AudioSystem.getLine(info);
                    int frameBytes = (rate * FRAME_DURATION_MS / 1000) * 2;
                    line.open(fmt, frameBytes * 4);
                    line.start();
                    this.micLine = line;
                    return rate;
                }
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    private SourceDataLine ensureSpeakerLine(int sampleRate) {
        SourceDataLine existing = this.speakerLine;
        if (existing != null && existing.isOpen() && this.activeSpeakerRate == sampleRate) {
            return existing;
        }
        if (existing != null) {
            try {
                existing.close();
            } catch (Exception ignored) {
            }
        }
        try {
            AudioFormat fmt = buildPcmFormat(sampleRate);
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
            if (AudioSystem.isLineSupported(info)) {
                SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info);
                int frameBytes = (sampleRate * FRAME_DURATION_MS / 1000) * 2;
                line.open(fmt, frameBytes * 5);
                line.start();
                this.speakerLine = line;
                this.activeSpeakerRate = sampleRate;
                return line;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void captureLoop(int sampleRate) {
        int samplesPerFrame = (sampleRate * FRAME_DURATION_MS) / 1000; // 320 samples @ 16kHz
        byte[] pcmBytes = new byte[samplesPerFrame * 2];
        byte rateTag = (sampleRate == DEFAULT_SAMPLE_RATE) ? RATE_TAG_16K : RATE_TAG_8K;
        int hangoverRemaining = 0;

        while (callActive.get()) {
            TargetDataLine line = this.micLine;
            if (line == null || !line.isOpen()) {
                break;
            }
            int offset = 0;
            while (offset < pcmBytes.length && callActive.get()) {
                int r = line.read(pcmBytes, offset, pcmBytes.length - offset);
                if (r <= 0) {
                    break;
                }
                offset += r;
            }
            if (offset < pcmBytes.length || micMuted.get()) {
                continue;
            }

            // Compute RMS energy for Noise Gate
            long sumSq = 0L;
            for (int i = 0; i < samplesPerFrame; i++) {
                int lo = pcmBytes[i * 2] & 0xFF;
                int hi = pcmBytes[i * 2 + 1]; // signed MSB
                int sample = (hi << 8) | lo;
                sumSq += (long) sample * sample;
            }
            double rms = Math.sqrt((double) sumSq / samplesPerFrame);
            if (rms >= NOISE_GATE_RMS_THRESHOLD) {
                hangoverRemaining = NOISE_GATE_HANGOVER_FRAMES;
            } else if (hangoverRemaining > 0) {
                hangoverRemaining--;
            } else {
                // Background silence/fan hiss below threshold: transmit 0 bytes!
                continue;
            }

            byte[] ulawPacket = encodeMuLawPacket(rateTag, pcmBytes, samplesPerFrame);
            SpeechFrameListener listener = this.speechFrameListener;
            if (listener != null) {
                listener.onPcmFrame("Bạn", pcmBytes.clone(), sampleRate);
            }
            if (outgoingPacketSender != null) {
                outgoingPacketSender.accept(ulawPacket);
            }
        }
    }

    private void playbackLoop() {
        while (callActive.get()) {
            try {
                byte[] pkt = playbackQueue.poll(120, TimeUnit.MILLISECONDS);
                if (pkt == null || pkt.length < 2) {
                    continue;
                }
                int rate = (pkt[0] == RATE_TAG_8K) ? FALLBACK_SAMPLE_RATE : DEFAULT_SAMPLE_RATE;
                byte[] pcm = decodeMuLawPacket(pkt);
                SpeechFrameListener listener = this.speechFrameListener;
                if (listener != null) {
                    listener.onPcmFrame("Đối tác", pcm, rate);
                }
                SourceDataLine spk = ensureSpeakerLine(rate);
                if (spk != null && spk.isOpen()) {
                    spk.write(pcm, 0, pcm.length);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ignored) {
            }
        }
    }

    private static AudioFormat buildPcmFormat(int sampleRate) {
        return new AudioFormat(sampleRate, 16, 1, true, false);
    }

    /**
     * Encodes 16-bit Little-Endian signed PCM samples into [rateTag (1B)] + [G.711 mu-law (N B)].
     */
    public static byte[] encodeMuLawPacket(byte rateTag, byte[] pcmLittleEndian, int sampleCount) {
        byte[] out = new byte[1 + sampleCount];
        out[0] = rateTag;
        for (int i = 0; i < sampleCount; i++) {
            int lo = pcmLittleEndian[i * 2] & 0xFF;
            int hi = pcmLittleEndian[i * 2 + 1];
            short pcm = (short) ((hi << 8) | lo);
            out[1 + i] = linearToMuLaw(pcm);
        }
        return out;
    }

    /**
     * Decodes [rateTag (1B)] + [G.711 mu-law (N B)] back into 16-bit Little-Endian signed PCM bytes.
     */
    public static byte[] decodeMuLawPacket(byte[] ulawPacket) {
        int sampleCount = ulawPacket.length - 1;
        byte[] pcm = new byte[sampleCount * 2];
        for (int i = 0; i < sampleCount; i++) {
            short s = muLawToLinear(ulawPacket[1 + i]);
            pcm[i * 2] = (byte) (s & 0xFF);
            pcm[i * 2 + 1] = (byte) ((s >>> 8) & 0xFF);
        }
        return pcm;
    }

    private static final int MULAW_BIAS = 0x84;
    private static final int MULAW_CLIP = 32635;

    public static byte linearToMuLaw(short sample) {
        int pcm = sample;
        int sign = (pcm >> 8) & 0x80;
        if (sign != 0) {
            pcm = -pcm;
        }
        if (pcm > MULAW_CLIP) {
            pcm = MULAW_CLIP;
        }
        pcm += MULAW_BIAS;

        int exponent = 7;
        for (int expMask = 0x4000; (pcm & expMask) == 0 && exponent > 0; exponent--, expMask >>= 1) {
            // find segment exponent
        }
        int mantissa = (pcm >> (exponent + 3)) & 0x0F;
        byte ulaw = (byte) ~(sign | (exponent << 4) | mantissa);
        return ulaw;
    }

    public static short muLawToLinear(byte ulawByte) {
        int u = (~ulawByte) & 0xFF;
        int sign = u & 0x80;
        int exponent = (u >> 4) & 0x07;
        int mantissa = u & 0x0F;
        int sample = ((mantissa << 3) + MULAW_BIAS) << exponent;
        sample -= MULAW_BIAS;
        return (short) (sign != 0 ? -sample : sample);
    }
}
