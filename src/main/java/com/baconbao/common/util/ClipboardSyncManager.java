package com.baconbao.common.util;

import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpPacket;
import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Bidirectional UTF-8 text clipboard synchronizer polling every 500ms (max 256KB),
 * safely handling Windows clipboard lock contention and preventing infinite echo loops.
 */
public class ClipboardSyncManager implements AutoCloseable {

    public static final long POLL_INTERVAL_MS = 500L;
    public static final int MAX_CLIPBOARD_BYTES = 256 * 1024;

    @FunctionalInterface
    public interface PacketSender {
        void send(TcpPacket packet) throws IOException;
    }

    private final PacketSender packetSender;
    private volatile String lastClipboardText;
    private ScheduledExecutorService scheduler;

    public ClipboardSyncManager(PacketSender packetSender) {
        this.packetSender = Objects.requireNonNull(packetSender, "packetSender must not be null");
    }

    public synchronized void start() {
        if (scheduler != null && !scheduler.isShutdown()) {
            return;
        }
        // Snapshot current clipboard so initial startup does not immediately overwrite peer
        this.lastClipboardText = readSystemClipboardQuietly();
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BaconBao-Clipboard-Sync");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleAtFixedRate(
                this::pollAndSendIfChanged,
                POLL_INTERVAL_MS,
                POLL_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    /**
     * Applies remote clipboard text locally while updating {@code lastClipboardText}
     * beforehand so the next local poll does not echo it back.
     */
    public void onRemoteClipboardPacket(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_CLIPBOARD_BYTES) {
            return;
        }
        String receivedText = new String(payload, StandardCharsets.UTF_8);
        if (receivedText.equals(lastClipboardText)) {
            return;
        }
        lastClipboardText = receivedText;
        try {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(new StringSelection(receivedText), null);
        } catch (IllegalStateException | HeadlessException ignored) {
        }
    }

    private void pollAndSendIfChanged() {
        String current = readSystemClipboardQuietly();
        if (current == null || current.isEmpty()) {
            return;
        }
        byte[] utf8 = current.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_CLIPBOARD_BYTES) {
            return;
        }
        if (!current.equals(lastClipboardText)) {
            lastClipboardText = current;
            try {
                packetSender.send(new TcpPacket(PacketType.CLIPBOARD_SYNC, utf8));
            } catch (IOException ignored) {
            }
        }
    }

    private static String readSystemClipboardQuietly() {
        try {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
                return null;
            }
            Object data = clipboard.getData(DataFlavor.stringFlavor);
            return (data instanceof String s) ? s : null;
        } catch (IllegalStateException | UnsupportedFlavorException | IOException | HeadlessException ignored) {
            return null;
        }
    }

    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    @Override
    public void close() {
        stop();
    }
}
