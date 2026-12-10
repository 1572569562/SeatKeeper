package cn.edu.stu.seatkeeper.model.po;

import cn.edu.stu.seatkeeper.model.enums.ReservationStatus;

/**
 * 某时段下座位的占用快照，仅用于把预约状态映射成座位展示状态。
 *
 * @param seatId 座位标识
 * @param status 活动预约状态，只会是 RESERVED 或 CHECKED_IN
 */
public record SeatOccupancyRow(long seatId, ReservationStatus status) { }
