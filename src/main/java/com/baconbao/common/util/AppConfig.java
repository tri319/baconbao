package com.baconbao.common.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Loads Relay, Web Gateway, and LAN discovery configuration from {@code netpulse.properties}
 * with safe defaults for local development.
 */
public final class AppConfig {

    public static final String DEFAULT_CONFIG_FILE = "netpulse.properties";
    public static final String DEFAULT_RELAY_HOST = "127.0.0.1";
    public static final int DEFAULT_RELAY_TCP_PORT = 9000;
    public static final int DEFAULT_RELAY_UDP_PORT = 9001;
    public static final int DEFAULT_LAN_DISCOVERY_PORT = 9002;
    public static final int DEFAULT_RELAY_HTTP_PORT = 8080;
    public static final int DEFAULT_RELAY_WS_PORT = 8081;
    public static final boolean DEFAULT_DB_ENABLED = false;
    public static final String DEFAULT_DB_URL =
            "jdbc:sqlserver://localhost:1433;databaseName=NetPulseDB;encrypt=true;trustServerCertificate=true;";
    public static final String DEFAULT_DB_USER = "sa";
    public static final String DEFAULT_DB_PASSWORD = "";

    private final String relayHost;
    private final int relayTcpPort;
    private final int relayUdpPort;
    private final int lanDiscoveryPort;
    private final int relayHttpPort;
    private final int relayWsPort;
    private final boolean dbEnabled;
    private final String dbUrl;
    private final String dbUser;
    private final String dbPassword;

    public AppConfig(String relayHost, int relayTcpPort, int relayUdpPort, int lanDiscoveryPort) {
        this(relayHost, relayTcpPort, relayUdpPort, lanDiscoveryPort,
                DEFAULT_RELAY_HTTP_PORT, DEFAULT_RELAY_WS_PORT);
    }

    public AppConfig(
            String relayHost,
            int relayTcpPort,
            int relayUdpPort,
            int lanDiscoveryPort,
            int relayHttpPort,
            int relayWsPort) {
        this(relayHost, relayTcpPort, relayUdpPort, lanDiscoveryPort, relayHttpPort, relayWsPort,
                DEFAULT_DB_ENABLED, DEFAULT_DB_URL, DEFAULT_DB_USER, DEFAULT_DB_PASSWORD);
    }

    public AppConfig(
            String relayHost,
            int relayTcpPort,
            int relayUdpPort,
            int lanDiscoveryPort,
            int relayHttpPort,
            int relayWsPort,
            boolean dbEnabled,
            String dbUrl,
            String dbUser,
            String dbPassword) {
        this.relayHost = (relayHost == null || relayHost.isBlank()) ? DEFAULT_RELAY_HOST : relayHost.trim();
        this.relayTcpPort = validatePort(relayTcpPort, DEFAULT_RELAY_TCP_PORT);
        this.relayUdpPort = validatePort(relayUdpPort, DEFAULT_RELAY_UDP_PORT);
        this.lanDiscoveryPort = validatePort(lanDiscoveryPort, DEFAULT_LAN_DISCOVERY_PORT);
        this.relayHttpPort = validatePort(relayHttpPort, DEFAULT_RELAY_HTTP_PORT);
        this.relayWsPort = validatePort(relayWsPort, DEFAULT_RELAY_WS_PORT);
        this.dbEnabled = dbEnabled;
        this.dbUrl = (dbUrl == null || dbUrl.isBlank()) ? DEFAULT_DB_URL : dbUrl.trim();
        this.dbUser = dbUser == null ? DEFAULT_DB_USER : dbUser.trim();
        this.dbPassword = dbPassword == null ? DEFAULT_DB_PASSWORD : dbPassword;
    }

    public String getRelayHost() {
        return relayHost;
    }

    public int getRelayTcpPort() {
        return relayTcpPort;
    }

    public int getRelayUdpPort() {
        return relayUdpPort;
    }

    public int getLanDiscoveryPort() {
        return lanDiscoveryPort;
    }

    public int getRelayHttpPort() {
        return relayHttpPort;
    }

    public int getRelayWsPort() {
        return relayWsPort;
    }

    public boolean isDbEnabled() {
        return dbEnabled;
    }

    public String getDbUrl() {
        return dbUrl;
    }

    public String getDbUser() {
        return dbUser;
    }

    public String getDbPassword() {
        return dbPassword;
    }

    /**
     * Loads configuration from {@code netpulse.properties} in the working directory,
     * falling back to classpath and finally built-in defaults.
     */
    public static AppConfig load() {
        return load(Path.of(DEFAULT_CONFIG_FILE));
    }

    public static AppConfig load(Path path) {
        Properties props = new Properties();
        if (path != null && Files.isRegularFile(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                props.load(in);
            } catch (IOException ignored) {
            }
        } else {
            try (InputStream in = AppConfig.class.getResourceAsStream("/" + DEFAULT_CONFIG_FILE)) {
                if (in != null) {
                    props.load(in);
                }
            } catch (IOException ignored) {
            }
        }

        String host = props.getProperty("relay.host", DEFAULT_RELAY_HOST);
        int tcpPort = parsePort(props.getProperty("relay.tcp.port"), DEFAULT_RELAY_TCP_PORT);
        int udpPort = parsePort(props.getProperty("relay.udp.port"), DEFAULT_RELAY_UDP_PORT);
        int discoveryPort = parsePort(props.getProperty("lan.discovery.port"), DEFAULT_LAN_DISCOVERY_PORT);
        int httpPort = parsePort(props.getProperty("relay.http.port"), DEFAULT_RELAY_HTTP_PORT);
        int wsPort = parsePort(props.getProperty("relay.ws.port"), DEFAULT_RELAY_WS_PORT);
        boolean dbEnabled = parseBoolean(props.getProperty("db.enabled"), DEFAULT_DB_ENABLED);
        String dbUrl = props.getProperty("db.url", DEFAULT_DB_URL);
        String dbUser = props.getProperty("db.user", DEFAULT_DB_USER);
        String dbPassword = props.getProperty("db.password", DEFAULT_DB_PASSWORD);
        return new AppConfig(host, tcpPort, udpPort, discoveryPort, httpPort, wsPort,
                dbEnabled, dbUrl, dbUser, dbPassword);
    }

    private static boolean parseBoolean(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return Boolean.parseBoolean(raw.trim());
    }

    private static int parsePort(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return validatePort(Integer.parseInt(raw.trim()), fallback);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int validatePort(int port, int fallback) {
        return (port >= 1 && port <= 65_535) ? port : fallback;
    }
}
