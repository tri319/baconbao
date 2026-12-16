package com.baconbao.relay.session;

import com.baconbao.relay.transport.TcpRelayHandler;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe directory mapping 9-digit Host IDs to active Host TCP relay connections.
 */
public class HostRegistry {

    public record HostEntry(String hostId, String hostName, TcpRelayHandler handler) {
    }

    private final ConcurrentHashMap<String, HostEntry> hosts = new ConcurrentHashMap<>();

    /**
     * Registers a Host ID. Replaces stale closed entries or rejects if another active Host owns the ID.
     */
    public boolean register(String hostId, String hostName, TcpRelayHandler handler) {
        if (hostId == null || hostId.isBlank() || handler == null) {
            return false;
        }
        String normalizedName = (hostName == null || hostName.isBlank()) ? "Host" : hostName.trim();
        HostEntry newEntry = new HostEntry(hostId, normalizedName, handler);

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
