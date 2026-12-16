package com.baconbao.relay.session;

import com.baconbao.common.model.HostSummary;
import com.baconbao.relay.transport.TcpRelayHandler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe directory mapping 9-digit Host IDs to active Host TCP relay connections,
 * lab group tags, busy status, and latest preview thumbnails.
 */
public class HostRegistry {

    public static final class HostEntry {
        private final String hostId;
        private final String hostName;
        private final String labGroup;
        private final TcpRelayHandler handler;
        private volatile boolean busy;
        private volatile int screenW;
        private volatile int screenH;
        private volatile byte[] thumbnailJpeg = new byte[0];

        public HostEntry(String hostId, String hostName, String labGroup, TcpRelayHandler handler) {
            this.hostId = hostId;
            this.hostName = hostName;
            this.labGroup = (labGroup == null || labGroup.isBlank()) ? "LAB-01" : labGroup.trim();
            this.handler = handler;
        }

        public String hostId() {
            return hostId;
        }

        public String hostName() {
            return hostName;
        }

        public String labGroup() {
            return labGroup;
        }

        public TcpRelayHandler handler() {
            return handler;
        }

        public boolean isBusy() {
            return busy;
        }

        public void setBusy(boolean busy) {
            this.busy = busy;
        }

        public void updateThumbnail(int screenW, int screenH, byte[] jpegBytes) {
            this.screenW = Math.max(0, screenW);
            this.screenH = Math.max(0, screenH);
            this.thumbnailJpeg = (jpegBytes == null) ? new byte[0] : jpegBytes;
        }

        public HostSummary toSummary() {
            return new HostSummary(hostId, hostName, labGroup, busy, screenW, screenH, thumbnailJpeg);
        }
    }

    private final ConcurrentHashMap<String, HostEntry> hosts = new ConcurrentHashMap<>();

    public boolean register(String hostId, String hostName, TcpRelayHandler handler) {
        return register(hostId, hostName, "LAB-01", handler);
    }

    /**
     * Registers a Host ID with its lab group. Replaces stale closed entries or rejects duplicates.
     */
    public boolean register(String hostId, String hostName, String labGroup, TcpRelayHandler handler) {
        if (hostId == null || hostId.isBlank() || handler == null) {
            return false;
        }
        String normalizedName = (hostName == null || hostName.isBlank()) ? "Host" : hostName.trim();
        HostEntry newEntry = new HostEntry(hostId, normalizedName, labGroup, handler);

        while (true) {
            HostEntry existing = hosts.putIfAbsent(hostId, newEntry);
            if (existing == null) {
                return true;
            }
            if (existing.handler() == handler || !existing.handler().isOpen()) {
                if (hosts.replace(hostId, existing, newEntry)) {
                    return true;
                }
            } else {
                return false;
            }
        }
    }

    public HostEntry find(String hostId) {
        if (hostId == null) {
            return null;
        }
        return hosts.get(hostId);
    }

    public void updateThumbnail(String hostId, int screenW, int screenH, byte[] jpegBytes) {
        HostEntry entry = find(hostId);
        if (entry != null) {
            entry.updateThumbnail(screenW, screenH, jpegBytes);
        }
    }

    public void setBusy(String hostId, boolean busy) {
        HostEntry entry = find(hostId);
        if (entry != null) {
            entry.setBusy(busy);
        }
    }

    /**
     * Returns online host summaries filtered by {@code labGroup} (or all hosts if blank).
     */
    public List<HostSummary> listSummaries(String labGroup) {
        String filter = (labGroup == null) ? "" : labGroup.trim();
        List<HostSummary> list = new ArrayList<>();
        for (HostEntry entry : hosts.values()) {
            if (!entry.handler().isOpen()) {
                continue;
            }
            if (filter.isEmpty() || filter.equalsIgnoreCase(entry.labGroup())) {
                list.add(entry.toSummary());
            }
        }
        list.sort(Comparator.comparing(HostSummary::hostName).thenComparing(HostSummary::hostId));
        return list;
    }

    /**
     * Unregisters {@code hostId} only if it is still mapped to {@code handler}.
     */
    public void unregister(String hostId, TcpRelayHandler handler) {
        if (hostId == null || handler == null) {
            return;
        }
        HostEntry entry = hosts.get(hostId);
        if (entry != null && Objects.equals(entry.handler(), handler)) {
            hosts.remove(hostId, entry);
        }
    }

    public int size() {
        return hosts.size();
    }
}
