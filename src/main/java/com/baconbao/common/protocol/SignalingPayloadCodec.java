package com.baconbao.common.protocol;

import com.baconbao.common.model.PermissionLevel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Binary UTF-8 encoder/decoder for Relay signaling payloads:
 * {@code REGISTER_HOST}, {@code REGISTER_ACK}, {@code SESSION_REQ}, {@code SESSION_DECISION},
 * and {@code P2P_CANDIDATE}.
 */
public final class SignalingPayloadCodec {

    public static final byte PERMISSION_VIEW_ONLY = 0;
    public static final byte PERMISSION_FULL_CONTROL = 1;

    private SignalingPayloadCodec() {
    }

    public record RegisterHost(String hostId, String hostName, String labGroup) {
        public RegisterHost(String hostId, String hostName) {
            this(hostId, hostName, "LAB-01");
        }
    }

    public record RegisterAck(boolean success, String hostId, String publicIp, String message) {
    }

    public record SessionRequest(
            String targetHostId,
            String pin,
            String clientName,
            byte requestedPermission) {
    }

    public record SessionDecision(
            boolean accepted,
            int sessionId,
            byte grantedPermission,
            String reason) {
    }

    public record P2pCandidate(int sessionId, String peerPublicIp, int peerPublicUdpPort) {
    }

    public static byte toPermissionByte(PermissionLevel level) {
        return (level == PermissionLevel.VIEW_ONLY) ? PERMISSION_VIEW_ONLY : PERMISSION_FULL_CONTROL;
    }

    public static PermissionLevel toPermissionLevel(byte code) {
        return (code == PERMISSION_VIEW_ONLY) ? PermissionLevel.VIEW_ONLY : PermissionLevel.FULL_CONTROL;
    }

    public static byte[] encodeRegisterHost(String hostId, String hostName) {
        return encodeRegisterHost(hostId, hostName, "LAB-01");
    }

    public static byte[] encodeRegisterHost(String hostId, String hostName, String labGroup) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeUTF(nonNull(hostId));
            out.writeUTF(nonNull(hostName));
            out.writeUTF((labGroup == null || labGroup.isBlank()) ? "LAB-01" : labGroup.trim());
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode REGISTER_HOST", ex);
        }
    }

    public static RegisterHost decodeRegisterHost(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            String hostId = in.readUTF();
            String hostName = in.readUTF();
            String labGroup = (in.available() > 0) ? in.readUTF() : "LAB-01";
            return new RegisterHost(hostId, hostName, labGroup);
        }
    }

    public static byte[] encodeRegisterAck(boolean success, String hostId, String publicIp, String message) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeBoolean(success);
            out.writeUTF(nonNull(hostId));
            out.writeUTF(nonNull(publicIp));
            out.writeUTF(nonNull(message));
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode REGISTER_ACK", ex);
        }
    }

    public static RegisterAck decodeRegisterAck(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            return new RegisterAck(in.readBoolean(), in.readUTF(), in.readUTF(), in.readUTF());
        }
    }

    public static byte[] encodeSessionRequest(
            String targetHostId,
            String pin,
            String clientName,
            byte requestedPermission) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeUTF(nonNull(targetHostId));
            out.writeUTF(nonNull(pin));
            out.writeUTF(nonNull(clientName));
            out.writeByte(requestedPermission);
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode SESSION_REQ", ex);
        }
    }

    public static SessionRequest decodeSessionRequest(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            return new SessionRequest(in.readUTF(), in.readUTF(), in.readUTF(), in.readByte());
        }
    }

    public static byte[] encodeSessionDecision(
            boolean accepted,
            int sessionId,
            byte grantedPermission,
            String reason) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeBoolean(accepted);
            out.writeInt(sessionId);
            out.writeByte(grantedPermission);
            out.writeUTF(nonNull(reason));
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode SESSION_DECISION", ex);
        }
    }

    public static SessionDecision decodeSessionDecision(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            return new SessionDecision(in.readBoolean(), in.readInt(), in.readByte(), in.readUTF());
        }
    }

    public static byte[] encodeP2pCandidate(int sessionId, String peerPublicIp, int peerPublicUdpPort) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(sessionId);
            out.writeUTF(nonNull(peerPublicIp));
            out.writeInt(peerPublicUdpPort);
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode P2P_CANDIDATE", ex);
        }
    }

    public static P2pCandidate decodeP2pCandidate(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            return new P2pCandidate(in.readInt(), in.readUTF(), in.readInt());
        }
    }

    private static DataInputStream newStream(byte[] payload) throws IOException {
        if (payload == null) {
            throw new IOException("Signaling payload must not be null");
        }
        return new DataInputStream(new ByteArrayInputStream(payload));
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
