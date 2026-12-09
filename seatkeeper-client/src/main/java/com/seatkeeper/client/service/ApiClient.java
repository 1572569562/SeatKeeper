package com.seatkeeper.client.service;

import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.model.UserSession;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 学生端对外依赖的唯一入口。界面只调这里，不关心底下是 Mock 还是真实服务。
 * 对应执行手册：Pair A 对外只暴露“调 REST 接口”，不碰服务端表结构。
 */
public interface ApiClient {

    /** mock / rest，用于界面显示数据源标识 */
    String mode();

    UserSession login(String studentNo, String password);

    List<Room> listRooms();

    /** 指定房间下每个座位的状态（契约 /api/v1/seats 不含时段维度） */
    List<Seat> listSeats(String roomId, LocalDateTime slotStart);

    /** 指定日期的固定时段，契约 GET /api/v1/slots?date= */
    List<Slot> listSlots(LocalDate date);

    /**
     * 预约座位。
     *
     * @param idempotencyKey 幂等键，防连点重复提交；界面侧同时会置灰按钮
     */
    Reservation reserve(String token, long seatId, LocalDateTime slotStart, String idempotencyKey);

    /** 座位码签到，返回签到后的预约状态（契约返回 CheckInResult） */
    Reservation.Status checkIn(String token, long reservationId, String seatCode);

    void cancel(String token, long reservationId);

    List<Reservation> myReservations(String token);

    List<NotificationItem> notifications(String token, long afterId);

    void markNotificationsRead(String token);

    /** 当前信用分；rest 模式返回最近一次登录/刷新得到的快照 */
    UserSession me(String token);

    /** Mock 模式下模拟守护节点的定时批处理；真实模式由服务端守护节点负责 */
    default void maintenance() {
    }
}
