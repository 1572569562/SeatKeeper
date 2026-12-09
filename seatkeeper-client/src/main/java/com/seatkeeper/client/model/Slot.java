package com.seatkeeper.client.model;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 固定时段。契约约定 slot_start 只能取下列 7 个固定起点，
 * 客户端不允许自由填写起止时间，避免 09:00-11:00 与 10:00-12:00 这类重叠。
 */
public record Slot(LocalTime start, LocalTime end) {

    public static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private static final List<Slot> FIXED = List.of(
            new Slot(LocalTime.of(8, 0), LocalTime.of(10, 0)),
            new Slot(LocalTime.of(10, 0), LocalTime.of(12, 0)),
            new Slot(LocalTime.of(12, 0), LocalTime.of(14, 0)),
            new Slot(LocalTime.of(14, 0), LocalTime.of(16, 0)),
            new Slot(LocalTime.of(16, 0), LocalTime.of(18, 0)),
            new Slot(LocalTime.of(18, 0), LocalTime.of(20, 0)),
            new Slot(LocalTime.of(20, 0), LocalTime.of(22, 0))
    );

    public static List<Slot> fixed() {
        return FIXED;
    }

    public String label() {
        return start.format(HM) + "-" + end.format(HM);
    }

    @Override
    public String toString() {
        return label();
    }
}
