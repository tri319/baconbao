package com.dieukhientuxa.baomat;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Giới hạn tần suất thử sai mã PIN theo địa chỉ IP (chống dò mã PIN 6 số brute-force).
 * Khóa tạm IP trong 2 phút nếu nhập sai 5 lần liên tiếp trong cửa sổ 2 phút.
 */
public final class BoGioiHanThuSai {

    private static final int MAX_ATTEMPTS = 5;
    private static final long WINDOW_MS = 2 * 60_000L;
    private static final long BLOCK_MS = 2 * 60_000L;

    private static final class Entry {
        int failCount;
        long windowStartMs;
        long blockedUntilMs;
    }

    private final Map<String, Entry> buckets = new ConcurrentHashMap<>();

    public long remainingBlockSeconds(String clientKey) {
        if (clientKey == null || clientKey.isBlank()) {
            return 0;
        }
        Entry e = buckets.get(clientKey);
        if (e == null) {
            return 0;
        }
        long now = System.currentTimeMillis();
        long rem = e.blockedUntilMs - now;
        if (rem <= 0) {
            return 0;
        }
        return (rem + 999) / 1000;
    }

    public boolean recordFailure(String clientKey) {
        if (clientKey == null || clientKey.isBlank()) {
            return false;
        }
        long now = System.currentTimeMillis();
        Entry e = buckets.computeIfAbsent(clientKey, k -> {
            Entry n = new Entry();
            n.windowStartMs = now;
            return n;
        });
        synchronized (e) {
            if (now - e.windowStartMs > WINDOW_MS) {
                e.failCount = 0;
                e.windowStartMs = now;
            }
            e.failCount++;
            if (e.failCount >= MAX_ATTEMPTS) {
                e.blockedUntilMs = now + BLOCK_MS;
                e.failCount = 0;
                return true;
            }
            return false;
        }
    }

    public void recordSuccess(String clientKey) {
        if (clientKey != null && !clientKey.isBlank()) {
            buckets.remove(clientKey);
        }
    }
}
