package com.dieukhientuxa.mang;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Thread-safe bounded blocking InputStream backed by a queue of byte chunks.
 * Bridges asynchronous WebSocket binary messages cleanly into synchronous DataInputStream readers.
 */
public final class LuongDauVaoHangDoi extends InputStream {

    private static final byte[] EOF_MARKER = new byte[0];
    private static final int MAX_QUEUED_CHUNKS = 2048;

    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(MAX_QUEUED_CHUNKS);
    private byte[] currentChunk;
    private int currentPos;
    private volatile boolean eofReached;
    private volatile long readTimeoutMs = 0L;

    public void setReadTimeoutMs(long timeoutMs) {
        this.readTimeoutMs = Math.max(0L, timeoutMs);
    }

    public boolean push(byte[] data) {
        if (data == null || data.length == 0 || eofReached) {
            return false;
        }
        if (!queue.offer(data)) {
            // Bounded OOM guard: disconnect stalled consumer instead of growing heap unboundedly
            signalEof();
            return false;
        }
        return true;
    }

    public void signalEof() {
        if (!eofReached) {
            eofReached = true;
            if (!queue.offer(EOF_MARKER)) {
                queue.clear();
                queue.offer(EOF_MARKER);
            }
        }
    }

    @Override
    public int read() throws IOException {
        if (!ensureChunk()) {
            return -1;
        }
        return currentChunk[currentPos++] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return 0;
        }
        if (!ensureChunk()) {
            return -1;
        }
        int avail = currentChunk.length - currentPos;
        int toCopy = Math.min(len, avail);
        System.arraycopy(currentChunk, currentPos, b, off, toCopy);
        currentPos += toCopy;
        return toCopy;
    }

    private boolean ensureChunk() throws IOException {
        while (currentChunk == null || currentPos >= currentChunk.length) {
            if (eofReached && queue.isEmpty()) {
                return false;
            }
            try {
                long timeout = this.readTimeoutMs;
                byte[] next = (timeout > 0L)
                        ? queue.poll(timeout, TimeUnit.MILLISECONDS)
                        : queue.take();
                if (next == null) {
                    if (eofReached) {
                        return false;
                    }
                    throw new SocketTimeoutException("Hết thời gian chờ dữ liệu qua kênh xuyên mạng");
                }
                if (next == EOF_MARKER) {
                    currentChunk = null;
                    return false;
                }
                currentChunk = next;
                currentPos = 0;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for tunneled stream", ex);
            }
        }
        return true;
    }

    @Override
    public void close() {
        signalEof();
    }
}
