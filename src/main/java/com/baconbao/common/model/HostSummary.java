package com.baconbao.common.model;

import java.util.Arrays;
import java.util.Objects;

/**
 * Summary metadata and live JPEG preview thumbnail for an online Lab Host machine.
 */
public record HostSummary(
        String hostId,
        String hostName,
        String labGroup,
        boolean busy,
        int screenW,
        int screenH,
        byte[] thumbnailJpeg) {

    private static final byte[] EMPTY_BYTES = new byte[0];

    public HostSummary {
        hostId = (hostId == null) ? "" : hostId;
        hostName = (hostName == null || hostName.isBlank()) ? "Host" : hostName;
        labGroup = (labGroup == null || labGroup.isBlank()) ? "LAB-01" : labGroup;
        thumbnailJpeg = (thumbnailJpeg == null || thumbnailJpeg.length == 0) ? EMPTY_BYTES : thumbnailJpeg;
    }

    public String formattedHostId() {
        if (hostId.length() == 9) {
            return hostId.substring(0, 3) + " " + hostId.substring(3, 6) + " " + hostId.substring(6, 9);
        }
        return hostId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof HostSummary other)) {
            return false;
        }
        return busy == other.busy
                && screenW == other.screenW
                && screenH == other.screenH
                && Objects.equals(hostId, other.hostId)
                && Objects.equals(hostName, other.hostName)
                && Objects.equals(labGroup, other.labGroup)
                && Arrays.equals(thumbnailJpeg, other.thumbnailJpeg);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(hostId, hostName, labGroup, busy, screenW, screenH);
        result = 31 * result + Arrays.hashCode(thumbnailJpeg);
        return result;
    }
}
