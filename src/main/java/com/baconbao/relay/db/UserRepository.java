package com.baconbao.relay.db;

import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginResponse;
import com.baconbao.common.security.PasswordHasher;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Repository for {@code dbo.Users} admin credential lookup and verification.
 */
public final class UserRepository {

    private static final String SELECT_USER_SQL =
            "SELECT Username, PasswordHash, Role FROM dbo.Users WHERE Username = ?";

    private final SqlServerManager dbManager;

    public UserRepository(SqlServerManager dbManager) {
        this.dbManager = dbManager;
    }

    /**
     * Verifies username and plain-text password against {@code dbo.Users}.
     */
    public AdminLoginResponse authenticate(String username, String plainPassword) {
        String safeUser = username == null ? "" : username.trim();
        if (dbManager == null || !dbManager.isAvailable()) {
            return new AdminLoginResponse(false, safeUser, "",
                    "SQL Server unavailable (graceful fallback mode)");
        }
        if (safeUser.isEmpty() || plainPassword == null || plainPassword.isEmpty()) {
            return new AdminLoginResponse(false, safeUser, "", "Username and password are required");
        }

        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(SELECT_USER_SQL)) {
            ps.setString(1, safeUser);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String dbUser = rs.getString(1);
                    String storedHash = rs.getString(2);
                    String role = rs.getString(3);
                    if (PasswordHasher.verifyPassword(plainPassword, storedHash)) {
                        return new AdminLoginResponse(true, dbUser, role == null ? "ADMIN" : role,
                                "Login successful");
                    }
                }
            }
            return new AdminLoginResponse(false, safeUser, "", "Invalid username or password");
        } catch (SQLException ex) {
            return new AdminLoginResponse(false, safeUser, "",
                    "SQL Server authentication error: " + ex.getMessage());
        }
    }
}
