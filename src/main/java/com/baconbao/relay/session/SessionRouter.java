package com.baconbao.relay.session;

import com.baconbao.common.protocol.UdpPunchPacket;
import com.baconbao.relay.transport.TcpRelayHandler;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Allocates unique session IDs and routes TCP/UDP endpoints between paired Host and Client handlers.
 */
public class SessionRouter {

    public static final class RelaySession {
        private final int sessionId;
        private final TcpRelayHandler hostHandler;
        private final TcpRelayHandler clientHandler;

        private volatile InetSocketAddress hostUdpAddr;
        private volatile InetSocketAddress clientUdpAddr;
        private boolean candidatesSent;

        public RelaySession(int sessionId, TcpRelayHandler hostHandler, TcpRelayHandler clientHandler) {
            this.sessionId = sessionId;
            this.hostHandler = hostHandler;
            this.clientHandler = clientHandler;
        }

        public int getSessionId() {
            return sessionId;
        }

        public TcpRelayHandler getHostHandler() {
            return hostHandler;
        }

        public TcpRelayHandler getClientHandler() {
            return clientHandler;
        }

        public InetSocketAddress getHostUdpAddr() {
            return hostUdpAddr;
        }

        public InetSocketAddress getClientUdpAddr() {
            return clientUdpAddr;
        }

        /**
         * Updates the recorded public UDP endpoint for {@code role} and returns {@code true}
         * when both endpoints are known and P2P candidates should be exchanged.
         */
        public synchronized boolean updateUdpAddress(byte role, InetSocketAddress address) {
            boolean changed = false;
            if (role == UdpPunchPacket.ROLE_HOST) {
                if (!Objects.equals(this.hostUdpAddr, address)) {
                    this.hostUdpAddr = address;
                    changed = true;
                }
            } else if (role == UdpPunchPacket.ROLE_CLIENT) {
                if (!Objects.equals(this.clientUdpAddr, address)) {
                    this.clientUdpAddr = address;
                    changed = true;
                }
            }

            if (hostUdpAddr != null && clientUdpAddr != null && (!candidatesSent || changed)) {
                candidatesSent = true;
                return true;
            }
            return false;
        }
    }

    private final AtomicInteger nextSessionId = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, RelaySession> sessions = new ConcurrentHashMap<>();

    public RelaySession createSession(TcpRelayHandler hostHandler, TcpRelayHandler clientHandler) {
        int sessionId = nextSessionId.getAndIncrement();
        RelaySession session = new RelaySession(sessionId, hostHandler, clientHandler);
        sessions.put(sessionId, session);
        return session;
    }

    public RelaySession getSession(int sessionId) {
        return sessions.get(sessionId);
    }

    public void removeSession(int sessionId) {
        sessions.remove(sessionId);
    }

    public int activeSessionCount() {
        return sessions.size();
    }
}
