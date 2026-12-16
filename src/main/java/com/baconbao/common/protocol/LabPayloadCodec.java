package com.baconbao.common.protocol;

import com.baconbao.common.model.HostSummary;
import com.baconbao.common.model.PermissionLevel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Binary encoder/decoder for Lab Dashboard and live permission packets:
 * {@code LAB_LIST_REQ}, {@code LAB_LIST_RES}, {@code HOST_THUMBNAIL}, and {@code PERMISSION_UPDATE}.
 */
public final class LabPayloadCodec {

    private static final int MAX_THUMBNAIL_BYTES = 512 * 1024;

    private LabPayloadCodec() {
    }

    public record HostThumbnail(String hostId, int screenW, int screenH, byte[] jpegBytes) {
    }

    public static byte[] encodeLabListRequest(String labGroup) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeUTF(labGroup == null ? "" : labGroup.trim());
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode LAB_LIST_REQ", ex);
        }
    }

    public static String decodeLabListRequest(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            return in.readUTF();
        }
    }

    public static byte[] encodeLabListResponse(List<HostSummary> hosts) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            int count = (hosts == null) ? 0 : hosts.size();
            out.writeInt(count);
            if (hosts != null) {
                for (HostSummary h : hosts) {
                    out.writeUTF(h.hostId());
                    out.writeUTF(h.hostName());
                    out.writeUTF(h.labGroup());
                    out.writeBoolean(h.busy());
                    out.writeInt(h.screenW());
                    out.writeInt(h.screenH());
                    byte[] thumb = h.thumbnailJpeg();
                    out.writeInt(thumb.length);
                    if (thumb.length > 0) {
                        out.write(thumb);
                    }
                }
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode LAB_LIST_RES", ex);
        }
    }

    public static List<HostSummary> decodeLabListResponse(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            int count = in.readInt();
            if (count < 0 || count > 10_000) {
                throw new IOException("Invalid host count in LAB_LIST_RES: " + count);
            }
            List<HostSummary> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String hostId = in.readUTF();
                String hostName = in.readUTF();
                String labGroup = in.readUTF();
                boolean busy = in.readBoolean();
                int screenW = in.readInt();
                int screenH = in.readInt();
                int thumbLen = in.readInt();
                if (thumbLen < 0 || thumbLen > MAX_THUMBNAIL_BYTES) {
                    throw new IOException("Invalid thumbnail byte length: " + thumbLen);
                }
                byte[] thumb = new byte[thumbLen];
                if (thumbLen > 0) {
                    in.readFully(thumb);
                }
                list.add(new HostSummary(hostId, hostName, labGroup, busy, screenW, screenH, thumb));
            }
            return list;
        }
    }

    public static byte[] encodeHostThumbnail(String hostId, int screenW, int screenH, byte[] jpegBytes) {
        byte[] data = (jpegBytes == null) ? new byte[0] : jpegBytes;
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32 + data.length);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeUTF(hostId == null ? "" : hostId);
            out.writeInt(Math.max(0, screenW));
            out.writeInt(Math.max(0, screenH));
            out.writeInt(data.length);
            if (data.length > 0) {
                out.write(data);
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode HOST_THUMBNAIL", ex);
        }
    }

    public static HostThumbnail decodeHostThumbnail(byte[] payload) throws IOException {
        try (DataInputStream in = newStream(payload)) {
            String hostId = in.readUTF();
            int screenW = in.readInt();
            int screenH = in.readInt();
            int len = in.readInt();
            if (len < 0 || len > MAX_THUMBNAIL_BYTES) {
                throw new IOException("Invalid HOST_THUMBNAIL length: " + len);
            }
            byte[] jpeg = new byte[len];
            if (len > 0) {
                in.readFully(jpeg);
            }
            return new HostThumbnail(hostId, screenW, screenH, jpeg);
        }
    }

    public static byte[] encodePermissionUpdate(PermissionLevel level) {
        return new byte[]{SignalingPayloadCodec.toPermissionByte(level)};
    }

    public static PermissionLevel decodePermissionUpdate(byte[] payload) throws IOException {
        if (payload == null || payload.length != 1) {
            throw new IOException("PERMISSION_UPDATE payload must be 1 byte");
        }
        return SignalingPayloadCodec.toPermissionLevel(payload[0]);
    }

    private static DataInputStream newStream(byte[] payload) throws IOException {
        if (payload == null) {
            throw new IOException("Lab payload must not be null");
        }
        return new DataInputStream(new ByteArrayInputStream(payload));
    }
}
