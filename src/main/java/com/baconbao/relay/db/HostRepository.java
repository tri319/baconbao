package com.baconbao.relay.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;

/**
 * Repository for upserting host online/offline status, public IP, and screen resolution into {@code dbo.Hosts}.
 */
public final class HostRepository {

    private static final String UPSERT_ONLINE_SQL = """
            UPDATE dbo.Hosts
            SET Status = N'ONLINE',
                PublicIp = COALESCE(?, PublicIp),
                Resolution = COALESCE(?, Resolution),
                LastSeenAt = SYSUTCDATETIME(),
                UpdatedAt = SYSUTCDATETIME()
            WHERE HostId = ?;
            IF @@ROWCOUNT = 0
            INSERT INTO dbo.Hosts (HostId, Status, PublicIp, Resolution, LastSeenAt, UpdatedAt)
            VALUES (?, N'ONLINE', ?, ?, SYSUTCDATETIME(), SYSUTCDATETIME());
            """;

    private static final String UPDATE_RESOLUTION_SQL = """
            UPDATE dbo.Hosts
            SET Resolution = ?,
                LastSeenAt = SYSUTCDATETIME(),
                UpdatedAt = SYSUTCDATETIME()
            WHERE HostId = ?;
            """;

    private static final String MARK_OFFLINE_SQL = """
            UPDATE dbo.Hosts
            SET Status = N'OFFLINE',
                LastSeenAt = SYSUTCDATETIME(),
                UpdatedAt = SYSUTCDATETIME()
            WHERE HostId = ?;
            """;

    private final SqlServerManager dbManager;

    public HostRepository(SqlServerManager dbManager) {
        this.dbManager = dbManager;
    }

    public void upsertHostOnlineAsync(String hostId, String publicIp, String resolution) {
        if (hostId == null || hostId.isBlank() || dbManager == null || !dbManager.isAvailable()) {
            return;
        }
        String normalizedHostId = hostId.trim();
        String normalizedIp = blankToNull(publicIp);
        String normalizedRes = blankToNull(resolution);
        dbManager.submitAsync(() -> upsertHostOnline(normalizedHostId, normalizedIp, normalizedRes));
    }

    public void updateHostResolutionAsync(String hostId, String resolution) {
        if (hostId == null || hostId.isBlank() || resolution == null || resolution.isBlank()
                || dbManager == null || !dbManager.isAvailable()) {
            return;
        }
        String normalizedHostId = hostId.trim();
        String normalizedRes = resolution.trim();
        dbManager.submitAsync(() -> updateHostResolution(normalizedHostId, normalizedRes));
    }

    public void markHostOfflineAsync(String hostId) {
        if (hostId == null || hostId.isBlank() || dbManager == null || !dbManager.isAvailable()) {
            return;
        }
        String normalizedHostId = hostId.trim();
        dbManager.submitAsync(() -> markHostOffline(normalizedHostId));
    }

    private void upsertHostOnline(String hostId, String publicIp, String resolution) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(UPSERT_ONLINE_SQL)) {
            setNullableString(ps, 1, publicIp);
            setNullableString(ps, 2, resolution);
            ps.setString(3, hostId);
            ps.setString(4, hostId);
            setNullableString(ps, 5, publicIp);
            setNullableString(ps, 6, resolution);
            ps.executeUpdate();
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] Host upsert failed for " + hostId + ": " + ex.getMessage());
        }
    }

    private void updateHostResolution(String hostId, String resolution) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(UPDATE_RESOLUTION_SQL)) {
            ps.setString(1, resolution);
            ps.setString(2, hostId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] Host resolution update failed for " + hostId + ": " + ex.getMessage());
        }
    }

    private void markHostOffline(String hostId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(MARK_OFFLINE_SQL)) {
            ps.setString(1, hostId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            System.err.println("[Relay][DB] Host offline update failed for " + hostId + ": " + ex.getMessage());
        }
    }

    private static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.NVARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
