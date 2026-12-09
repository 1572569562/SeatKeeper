package com.seatkeeper.client.model;

/**
 * 座位。status 是“所选时段下”的状态，由服务端计算后返回，客户端只负责展示。
 */
public record Seat(long id,
                   String seatNo,
                   String roomId,
                   String roomName,
                   String floor,
                   int row,
                   int col,
                   Status status) {

    public enum Status {
        /** 可预约 */
        AVAILABLE,
        /** 已被预约，未签到 */
        RESERVED,
        /** 已签到，使用中 */
        IN_USE,
        /** 被管理员停用 */
        DISABLED
    }

    public boolean isReservable() {
        return status == Status.AVAILABLE;
    }

    public String statusText() {
        return switch (status) {
            case AVAILABLE -> "可预约";
            case RESERVED -> "已被预约";
            case IN_USE -> "使用中";
            case DISABLED -> "已停用";
        };
    }

    /** 网格里只显示座位号后三位，例如 A-027 → 027 */
    public String shortNo() {
        int idx = seatNo.lastIndexOf('-');
        return idx >= 0 && idx + 1 < seatNo.length() ? seatNo.substring(idx + 1) : seatNo;
    }
}
