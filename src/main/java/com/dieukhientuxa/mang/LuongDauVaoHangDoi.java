package com.dieukhientuxa.mang;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Thread-safe blocking InputStream backed by a queue of byte chunks.
 * Bridges asynchronous WebSocket binary messages cleanly into synchronous DataInputStream readers.
 */
public final class LuongDauVaoHangDoi extends InputStream {

    private static final byte[] EOF_MARKER = new byte[0];

    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private byte[] currentChunk;
    private int currentPos;
    private volatile boolean eofReached;

    public void push(byte[] data) {
        if (data == null || data.length == 0 || eofReached) {
            return;
        }
        queue.offer(data);
    }

    public void signalEof() {
        if (!eofReached) {
            eofReached = true;
            queue.offer(EOF_MARKER);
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
                byte[] next = queue.take();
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
