package com.seatkeeper.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SeatCodeTest {
    @Test
    void acceptsSeedAndMockCodesAndSendsCanonicalCase() {
        assertEquals("A01", SeatCode.validate(" a01 ", "A01"));
        assertEquals("A-027", SeatCode.validate("a-027", "A-027"));
    }

    @Test
    void reportsFormatAndSeatMismatchSeparately() {
        assertThrows(IllegalArgumentException.class, () -> SeatCode.validate(null, "A01"));
        assertThrows(IllegalArgumentException.class, () -> SeatCode.validate("  ", "A01"));
        assertEquals("座位码格式有误，请按座位上的标识输入",
                assertThrows(IllegalArgumentException.class, () -> SeatCode.validate("A--01", "A01")).getMessage());
        assertEquals("座位码与预约座位不一致，请核对后重试",
                assertThrows(IllegalArgumentException.class, () -> SeatCode.validate("B02", "A01")).getMessage());
    }

    @Test
    void honoursServerLabelsAndContractLengthLimit() {
        String otherFormat = "图书馆西区-" + "1".repeat(26);
        assertEquals(32, otherFormat.length());
        assertEquals(otherFormat, SeatCode.validate(otherFormat, otherFormat));
        assertThrows(IllegalArgumentException.class,
                () -> SeatCode.validate(otherFormat + "2", otherFormat + "2"));
    }
}
