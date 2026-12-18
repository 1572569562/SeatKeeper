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

    /** 释放本次登录的内存状态，持久化的通知游标留给下次登录。 */
    default void logout(String token) {
    }

    List<Room> listRooms(String token);

    /** 指定房间下每个座位的状态（按 slotStart 查询占用） */
    List<Seat> listSeats(String token, String roomId, LocalDateTime slotStart);

    /** 指定日期的固定时段，契约 GET /api/v1/slots?date= */
    List<Slot> listSlots(String token, LocalDate date);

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

    /**
     * 已确认收到的最大通知 id（断点续拉的游标）。Mock 模式没有持久化，返回 0；
     * rest 模式由 LocalNotificationCursorStore 落盘，重启应用后仍能补拉断线期间的通知。
     */
    default long notificationCursor(String token) {
        return 0L;
    }

    /** 确认游标；只允许前移，实现方必须做 max 合并 */
    default void confirmNotificationCursor(String token, long notificationId) {
    }

    /** 服务端通知 id 被重置（reset-demo）后游标会"超前"，此时清空本地游标从头补拉 */
    default void resetNotificationCursor(String token) {
    }

    /** 通知历史（从头拉取，供通知中心展示）；默认实现等于 afterId=0 的增量拉取 */
    default List<NotificationItem> notificationHistory(String token) {
        return notifications(token, 0L);
    }

    /** 当前信用分；rest 模式返回最近一次登录/刷新得到的快照 */
    UserSession me(String token);

    /** Mock 模式下模拟守护节点的定时批处理；真实模式由服务端守护节点负责 */
    default void maintenance() {
    }
}
