package com.baconbao.relay.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight embedded HTTP server serving the zero-install Web/Mobile UI ({@code /web/index.html})
 * and runtime WebSocket configuration ({@code /api/config}) on port {@code 8080}.
 */
public class EmbeddedHttpGateway {

    private static final String INDEX_RESOURCE = "/web/index.html";

    private final int requestedPort;
    private final int wsPort;
    private HttpServer server;
    private ExecutorService executor;
    private byte[] cachedIndexHtml;

    public EmbeddedHttpGateway(int httpPort, int wsPort) {
        this.requestedPort = httpPort;
        this.wsPort = wsPort;
    }

    public int getPort() {
        return server != null ? server.getAddress().getPort() : requestedPort;
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            return;
        }
        this.cachedIndexHtml = loadIndexHtml();

        HttpServer httpServer = HttpServer.create(new InetSocketAddress(requestedPort), 0);
        executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "BaconBao-HTTP");
            t.setDaemon(true);
            return t;
        });
        httpServer.setExecutor(executor);

        httpServer.createContext("/", this::handleRoot);
        httpServer.createContext("/api/config", this::handleConfig);
        httpServer.start();
        this.server = httpServer;
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void handleRoot(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!"/".equals(path) && !"/index.html".equals(path)) {
            byte[] notFound = "Not Found".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(notFound);
            }
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        sendResponse(exchange, 200, cachedIndexHtml);
    }

    private void handleConfig(HttpExchange exchange) throws IOException {
        String json = "{\"wsPort\":" + wsPort + "}";
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        sendResponse(exchange, 200, body);
    }

    private static void sendResponse(HttpExchange exchange, int status, byte[] body) throws IOException {
        if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private static byte[] loadIndexHtml() throws IOException {
        try (InputStream in = EmbeddedHttpGateway.class.getResourceAsStream(INDEX_RESOURCE)) {
            if (in == null) {
                throw new IOException("Classpath resource missing: " + INDEX_RESOURCE);
            }
            return in.readAllBytes();
        }
    }
}
