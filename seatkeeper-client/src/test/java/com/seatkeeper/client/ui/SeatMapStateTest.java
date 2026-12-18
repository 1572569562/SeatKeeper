package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SeatMapStateTest {
    private final LocalDateTime time = LocalDateTime.of(2026, 12, 18, 10, 0);
    private final SeatMapState state = new SeatMapState();
    private final List<Seat> seats = List.of(new Seat(1, "A01", "A", "甲", "1F", 0, 0, Seat.Status.AVAILABLE));

    @Test
    void switchingBackRejectsOlderResponsesEvenForTheSameRoom() {
        var first = state.begin("A", time);
        assertNull(state.begin("A", time));
        var second = state.begin("B", time);
        var last = state.begin("A", time);
        assertFalse(state.complete(first, seats));
        assertFalse(state.finish(second));
        assertTrue(state.complete(last, seats));
        assertEquals(seats, state.begin("A", time).cached());
    }

    @Test
    void cachesAreSeparatedByRoomAndTimeAndClearedOnChanges() {
        state.complete(state.begin("A", time), seats);
        assertNull(state.begin("B", time).cached());
        assertNull(state.begin("A", time.plusDays(1)).cached());
        var retry = state.begin("A", time);
        assertTrue(state.finish(retry));
        assertEquals(seats, state.begin("A", time).cached());
        state.invalidate();
        assertNull(state.begin("A", time).cached());
    }

    @Test
    void onlyOffersFutureStartsAndUsesTomorrowWhenTodayIsEmpty() {
        var today = SeatMapState.schedule(time, date -> Slot.fixed());
        assertEquals(time.toLocalDate(), today.date());
        assertEquals("12:00-14:00", today.slots().get(0).label());
        var tomorrow = SeatMapState.schedule(time, date -> date.equals(time.toLocalDate()) ? List.of() : Slot.fixed());
        assertEquals(time.toLocalDate().plusDays(1), tomorrow.date());
        assertEquals("08:00-10:00", tomorrow.slots().get(0).label());
        assertTrue(SeatMapState.schedule(time, date -> List.of()).slots().isEmpty());
    }
}
