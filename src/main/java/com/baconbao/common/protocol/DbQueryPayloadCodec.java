package com.baconbao.common.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Binary codecs for Admin authentication and SQL Server audit history query packets
 * ({@code ADMIN_LOGIN_REQ}, {@code ADMIN_LOGIN_RES}, {@code AUDIT_QUERY_REQ}, {@code AUDIT_QUERY_RES}).
 */
public final class DbQueryPayloadCodec {

    private static final int MAX_LIST_ITEMS = 500;

    private DbQueryPayloadCodec() {
    }

    public record AdminLoginRequest(String username, String password) {
    }

    public record AdminLoginResponse(boolean authenticated, String username, String role, String message) {
    }

    public record AuditQueryRequest(String hostIdFilter, int limit) {
    }

    public record AuditRecord(
            String eventTime,
            String sessionId,
            String hostId,
            String role,
            String peerInfo,
            String mode,
            String permission,
            String eventType,
            String details) {
    }

    public record AuditQueryResponse(boolean dbAvailable, String message, List<AuditRecord> records) {
        public AuditQueryResponse {
            records = records == null ? List.of() : List.copyOf(records);
        }
    }

    public static byte[] encodeAdminLoginRequest(AdminLoginRequest req) {
        byte[] userBytes = utf8(req == null ? null : req.username());
        byte[] passBytes = utf8(req == null ? null : req.password());
        ByteBuffer buf = ByteBuffer.allocate(2 + userBytes.length + 2 + passBytes.length);
        putShortString(buf, userBytes);
        putShortString(buf, passBytes);
        return buf.array();
    }

    public static AdminLoginRequest decodeAdminLoginRequest(byte[] payload) {
        ByteBuffer buf = wrapNonEmpty(payload, "ADMIN_LOGIN_REQ");
        String username = readShortString(buf);
        String password = readShortString(buf);
        return new AdminLoginRequest(username, password);
    }

    public static byte[] encodeAdminLoginResponse(AdminLoginResponse res) {
        boolean ok = res != null && res.authenticated();
        byte[] userBytes = utf8(res == null ? null : res.username());
        byte[] roleBytes = utf8(res == null ? null : res.role());
        byte[] msgBytes = utf8(res == null ? null : res.message());
        ByteBuffer buf = ByteBuffer.allocate(1 + 2 + userBytes.length + 2 + roleBytes.length + 2 + msgBytes.length);
        buf.put((byte) (ok ? 1 : 0));
        putShortString(buf, userBytes);
        putShortString(buf, roleBytes);
        putShortString(buf, msgBytes);
        return buf.array();
    }

    public static AdminLoginResponse decodeAdminLoginResponse(byte[] payload) {
        ByteBuffer buf = wrapNonEmpty(payload, "ADMIN_LOGIN_RES");
        boolean ok = buf.get() != 0;
        String username = readShortString(buf);
        String role = readShortString(buf);
        String message = readShortString(buf);
        return new AdminLoginResponse(ok, username, role, message);
    }

    public static byte[] encodeAuditQueryRequest(AuditQueryRequest req) {
        String filter = req == null ? "" : safe(req.hostIdFilter());
        int limit = req == null || req.limit() <= 0 ? 100 : Math.min(req.limit(), MAX_LIST_ITEMS);
        byte[] filterBytes = utf8(filter);
        ByteBuffer buf = ByteBuffer.allocate(2 + filterBytes.length + 4);
        putShortString(buf, filterBytes);
        buf.putInt(limit);
        return buf.array();
    }

    public static AuditQueryRequest decodeAuditQueryRequest(byte[] payload) {
        ByteBuffer buf = wrapNonEmpty(payload, "AUDIT_QUERY_REQ");
        String filter = readShortString(buf);
        int limit = buf.getInt();
        if (limit <= 0) {
            limit = 100;
        } else if (limit > MAX_LIST_ITEMS) {
            limit = MAX_LIST_ITEMS;
        }
        return new AuditQueryRequest(filter, limit);
    }

    public static byte[] encodeAuditQueryResponse(AuditQueryResponse res) {
        boolean dbAvailable = res != null && res.dbAvailable();
        byte[] msgBytes = utf8(res == null ? null : res.message());
        List<AuditRecord> records = res == null ? List.of() : res.records();
        int count = Math.min(records.size(), MAX_LIST_ITEMS);

        List<byte[]> encodedFields = new ArrayList<>(count * 9);
        int totalSize = 1 + 2 + msgBytes.length + 4;
        for (int i = 0; i < count; i++) {
            AuditRecord r = records.get(i);
            byte[] f0 = utf8(r.eventTime());
            byte[] f1 = utf8(r.sessionId());
            byte[] f2 = utf8(r.hostId());
            byte[] f3 = utf8(r.role());
            byte[] f4 = utf8(r.peerInfo());
            byte[] f5 = utf8(r.mode());
            byte[] f6 = utf8(r.permission());
            byte[] f7 = utf8(r.eventType());
            byte[] f8 = utf8(r.details());
            encodedFields.add(f0);
            encodedFields.add(f1);
            encodedFields.add(f2);
            encodedFields.add(f3);
            encodedFields.add(f4);
            encodedFields.add(f5);
            encodedFields.add(f6);
            encodedFields.add(f7);
            encodedFields.add(f8);
            totalSize += 18 + f0.length + f1.length + f2.length + f3.length
                    + f4.length + f5.length + f6.length + f7.length + f8.length;
        }

        ByteBuffer buf = ByteBuffer.allocate(totalSize);
        buf.put((byte) (dbAvailable ? 1 : 0));
        putShortString(buf, msgBytes);
        buf.putInt(count);
        for (int i = 0; i < encodedFields.size(); i += 9) {
            for (int j = 0; j < 9; j++) {
                putShortString(buf, encodedFields.get(i + j));
            }
        }
        return buf.array();
    }

    public static AuditQueryResponse decodeAuditQueryResponse(byte[] payload) {
        ByteBuffer buf = wrapNonEmpty(payload, "AUDIT_QUERY_RES");
        boolean dbAvailable = buf.get() != 0;
        String message = readShortString(buf);
        int count = buf.getInt();
        if (count < 0 || count > MAX_LIST_ITEMS) {
            throw new IllegalArgumentException("Invalid AUDIT_QUERY_RES record count: " + count);
        }
        List<AuditRecord> records = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            records.add(new AuditRecord(
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf),
                    readShortString(buf)));
        }
        return new AuditQueryResponse(dbAvailable, message, records);
    }

    private static ByteBuffer wrapNonEmpty(byte[] payload, String label) {
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException("Empty payload for " + label);
        }
        return ByteBuffer.wrap(payload);
    }

    private static byte[] utf8(String value) {
        return value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static void putShortString(ByteBuffer buf, byte[] bytes) {
        int len = Math.min(bytes.length, 65_535);
        buf.putShort((short) len);
        buf.put(bytes, 0, len);
    }

    private static String readShortString(ByteBuffer buf) {
        if (buf.remaining() < 2) {
            throw new IllegalArgumentException("Truncated string length");
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (buf.remaining() < len) {
            throw new IllegalArgumentException("Truncated string payload");
        }
        byte[] bytes = new byte[len];
        buf.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
