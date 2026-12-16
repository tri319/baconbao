package com.baconbao.relay.db;

import com.baconbao.common.util.AppConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages the HikariCP SQL Server connection pool and an ordered single-thread async writer executor.
 * Falls back gracefully ({@link #isAvailable()} == {@code false}) if {@code db.enabled=false} or if
 * SQL Server is unreachable so the Relay Server continues running without interruption.
 */
public final class SqlServerManager implements AutoCloseable {

    public static final int MAX_POOL_SIZE = 10;
    public static final long CONNECTION_TIMEOUT_MS = 3_000L;

    private final HikariDataSource dataSource;
    private final ExecutorService asyncExecutor;
    private final AtomicBoolean available = new AtomicBoolean(false);
    private final String statusMessage;

    public SqlServerManager(AppConfig config) {
        if (config == null || !config.isDbEnabled()) {
            this.dataSource = null;
            this.asyncExecutor = null;
            this.available.set(false);
            this.statusMessage = "SQL Server disabled via configuration (db.enabled=false)";
            System.out.println("[Relay][DB] WARNING: " + statusMessage + "; graceful fallback active.");
            return;
        }

        HikariDataSource candidate = null;
        ExecutorService executor = null;
        String message;
        try {
            HikariConfig hc = new HikariConfig();
            hc.setJdbcUrl(config.getDbUrl());
            hc.setUsername(config.getDbUser());
            hc.setPassword(config.getDbPassword());
            hc.setMaximumPoolSize(MAX_POOL_SIZE);
            hc.setMinimumIdle(1);
            hc.setConnectionTimeout(CONNECTION_TIMEOUT_MS);
            hc.setInitializationFailTimeout(CONNECTION_TIMEOUT_MS);
            hc.setPoolName("NetPulse-HikariPool");

            candidate = new HikariDataSource(hc);
            try (Connection conn = candidate.getConnection()) {
                if (!conn.isValid(3)) {
                    throw new SQLException("SQL Server connection validation failed");
                }
            }
            executor = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "sqlserver-async-writer");
                thread.setDaemon(true);
                return thread;
            });
            available.set(true);
            message = "Connected to SQL Server pool (" + config.getDbUrl() + ")";
            System.out.println("[Relay][DB] " + message);
        } catch (Throwable ex) {
            available.set(false);
            if (candidate != null) {
                try {
                    candidate.close();
                } catch (Throwable ignored) {
                }
                candidate = null;
            }
            if (executor != null) {
                executor.shutdownNow();
                executor = null;
            }
            message = "SQL Server unavailable (" + ex.getMessage() + "); graceful fallback active.";
            System.err.println("[Relay][DB] WARNING: " + message);
        }

        this.dataSource = candidate;
        this.asyncExecutor = executor;
        this.statusMessage = message;
    }

    /**
     * Returns {@code true} when HikariCP is connected and SQL Server writes/queries are active.
     */
    public boolean isAvailable() {
        return available.get() && dataSource != null && !dataSource.isClosed();
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    /**
     * Borrows a JDBC connection from HikariCP.
     */
    public Connection getConnection() throws SQLException {
        if (!isAvailable()) {
            throw new SQLException("SQL Server is unavailable (graceful fallback mode)");
        }
        return dataSource.getConnection();
    }

    /**
     * Enqueues a non-blocking database write on the background writer thread.
     * No-op when SQL Server is unavailable.
     */
    public void submitAsync(Runnable task) {
        if (task == null || !isAvailable() || asyncExecutor == null || asyncExecutor.isShutdown()) {
            return;
        }
        asyncExecutor.execute(() -> {
            if (!isAvailable()) {
                return;
            }
            try {
                task.run();
            } catch (Throwable ex) {
                System.err.println("[Relay][DB] Async DB write failed: " + ex.getMessage());
            }
        });
    }

    public void shutdown() {
        available.set(false);
        if (asyncExecutor != null) {
            asyncExecutor.shutdown();
            try {
                if (!asyncExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                    asyncExecutor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                asyncExecutor.shutdownNow();
            }
        }
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    @Override
    public void close() {
        shutdown();
    }
}
