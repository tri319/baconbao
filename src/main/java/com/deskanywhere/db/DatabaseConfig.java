package com.deskanywhere.db;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Stores connection parameters for Microsoft SQL Server (DeskAnywhereDB).
 */
public final class DatabaseConfig {

    private static final Path CONFIG_PATH = Path.of("deskanywhere-db.properties");

    private String host = "localhost";
    private int port = 1433;
    private String databaseName = "DeskAnywhereDB";
    private String username = "deskanywhere_app";
    private String password = "DeskAnywhere@2026";
    private boolean enabled = true;

    public static DatabaseConfig load() {
        DatabaseConfig cfg = new DatabaseConfig();
        if (Files.isRegularFile(CONFIG_PATH)) {
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(CONFIG_PATH)) {
                props.load(in);
                cfg.host = props.getProperty("db.host", cfg.host).trim();
                cfg.port = Integer.parseInt(props.getProperty("db.port", String.valueOf(cfg.port)).trim());
                cfg.databaseName = props.getProperty("db.name", cfg.databaseName).trim();
                cfg.username = props.getProperty("db.user", cfg.username).trim();
                cfg.password = props.getProperty("db.password", cfg.password);
                cfg.enabled = Boolean.parseBoolean(props.getProperty("db.enabled", "true").trim());
            } catch (Exception ignored) {
            }
        }
        return cfg;
    }

    public void save() {
        Properties props = new Properties();
        props.setProperty("db.host", host);
        props.setProperty("db.port", String.valueOf(port));
        props.setProperty("db.name", databaseName);
        props.setProperty("db.user", username);
        props.setProperty("db.password", password);
        props.setProperty("db.enabled", String.valueOf(enabled));
        try (OutputStream out = Files.newOutputStream(CONFIG_PATH)) {
            props.store(out, "DeskAnywhere 3NF SQL Server Configuration");
        } catch (IOException ignored) {
        }
    }

    public String buildJdbcUrl(String targetDb) {
        return "jdbc:sqlserver://" + host + ":" + port
                + ";databaseName=" + targetDb
                + ";encrypt=true;trustServerCertificate=true;loginTimeout=4;";
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
