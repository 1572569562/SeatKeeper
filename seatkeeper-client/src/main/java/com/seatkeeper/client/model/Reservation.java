package com.seatkeeper.client.model;

import java.time.LocalDateTime;

/**
 * 预约。状态流转：RESERVED → CHECKED_IN → COMPLETED，
 * RESERVED/CHECKED_IN → CANCELLED，RESERVED 超时未签到 → EXPIRED。
 */
public class Reservation {

    public enum Status {
        RESERVED("待签到"),
        CHECKED_IN("使用中"),
        CANCELLED("已取消"),
        EXPIRED("已过期"),
        COMPLETED("已完成");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private final long id;
    private final long seatId;
    private final String seatNo;
    private final String roomName;
    private final String studentNo;
    private final LocalDateTime slotStart;
    private final LocalDateTime slotEnd;
    private final LocalDateTime checkInDeadline;
    private final LocalDateTime createdAt;
    private Status status;

    public Reservation(long id, long seatId, String seatNo, String roomName, String studentNo,
                       LocalDateTime slotStart, LocalDateTime slotEnd, LocalDateTime checkInDeadline,
                       LocalDateTime createdAt, Status status) {
        this.id = id;
        this.seatId = seatId;
        this.seatNo = seatNo;
        this.roomName = roomName;
        this.studentNo = studentNo;
        this.slotStart = slotStart;
        this.slotEnd = slotEnd;
        this.checkInDeadline = checkInDeadline;
        this.createdAt = createdAt;
        this.status = status;
    }

    public Reservation copy() {
        return new Reservation(id, seatId, seatNo, roomName, studentNo,
                slotStart, slotEnd, checkInDeadline, createdAt, status);
    }

    public long getId() {
        return id;
    }

    public long getSeatId() {
        return seatId;
    }

    public String getSeatNo() {
        return seatNo;
    }

    public String getRoomName() {
        return roomName;
    }

    public String getStudentNo() {
        return studentNo;
    }

    public LocalDateTime getSlotStart() {
        return slotStart;
    }

    public LocalDateTime getSlotEnd() {
        return slotEnd;
    }

    public LocalDateTime getCheckInDeadline() {
        return checkInDeadline;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    /** 待签到或使用中算占用中，占用名额与座位 */
    public boolean isActive() {
        return status == Status.RESERVED || status == Status.CHECKED_IN;
    }
}
