package com.baconbao.relay.web;

import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

/**
 * WebSocket gateway (default port {@code 8081}) creating a dedicated {@link WebSessionProxy}
 * for each connected browser tab and cleaning up resources automatically on disconnect.
 */
public class WebSocketBridgeServer extends WebSocketServer {

    private final IntSupplier relayTcpPortSupplier;
    private final IntSupplier relayUdpPortSupplier;
    private final ConcurrentHashMap<WebSocket, WebSessionProxy> sessions = new ConcurrentHashMap<>();

    public WebSocketBridgeServer(int wsPort, IntSupplier relayTcpPortSupplier, IntSupplier relayUdpPortSupplier) {
        super(new InetSocketAddress(wsPort));
        this.relayTcpPortSupplier = relayTcpPortSupplier;
        this.relayUdpPortSupplier = relayUdpPortSupplier;
        setReuseAddr(true);
        setTcpNoDelay(true);
    }

    @Override
    public void onStart() {
        // Ready to accept WebSocket clients
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        WebSessionProxy proxy = new WebSessionProxy(
                conn,
                relayTcpPortSupplier.getAsInt(),
                relayUdpPortSupplier.getAsInt());
        sessions.put(conn, proxy);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        WebSessionProxy proxy = sessions.get(conn);
        if (proxy != null) {
            proxy.onWebSocketMessage(message);
        }
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        cleanupSession(conn);
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        if (conn != null) {
            cleanupSession(conn);
        }
    }

    public void shutdownAll() {
        for (WebSessionProxy proxy : sessions.values()) {
            proxy.close();
        }
        sessions.clear();
        try {
            stop(500);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void cleanupSession(WebSocket conn) {
        WebSessionProxy proxy = sessions.remove(conn);
        if (proxy != null) {
            proxy.close();
        }
    }
}
