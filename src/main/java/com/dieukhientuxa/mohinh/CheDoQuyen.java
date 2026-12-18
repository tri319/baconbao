package com.dieukhientuxa.mohinh;

/**
 * Defines remote session control privileges granted by the Host server.
 */
public enum CheDoQuyen {
    FULL_CONTROL((byte) 1, "Toàn quyền điều khiển"),
    VIEW_ONLY((byte) 2, "Chỉ xem màn hình");

    private final byte code;
    private final String displayName;

    CheDoQuyen(byte code, String displayName) {
        this.code = code;
        this.displayName = displayName;
    }

    public byte getCode() {
        return code;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean canControlInput() {
        return this == FULL_CONTROL;
    }

    public static CheDoQuyen fromCode(byte code) {
        return code == VIEW_ONLY.code ? VIEW_ONLY : FULL_CONTROL;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
