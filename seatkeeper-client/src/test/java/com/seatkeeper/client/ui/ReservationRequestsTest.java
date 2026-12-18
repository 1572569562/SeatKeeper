package com.seatkeeper.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReservationRequestsTest {
    private final ReservationRequests requests = new ReservationRequests();

    @Test
    void coalescesTimerTicksWithoutStarvingASlowResponse() {
        assertTrue(requests.beginRefresh());
        assertFalse(requests.beginRefresh());
        assertFalse(requests.beginRefresh());
        assertTrue(requests.endRefresh());
        assertTrue(requests.needsRefresh());
        assertTrue(requests.beginRefresh());
        assertTrue(requests.endRefresh());
        assertFalse(requests.needsRefresh());
    }

    @Test
    void noDoubleSubmitOrStaleRenderWhenChangeOvertakesRead() {
        assertTrue(requests.beginRefresh());
        assertTrue(requests.beginAction());
        assertFalse(requests.beginAction());
        assertFalse(requests.beginRefresh());
        assertTrue(requests.endAction());
        assertFalse(requests.beginRefresh());
        assertFalse(requests.endRefresh());
        assertTrue(requests.needsRefresh());
        assertTrue(requests.beginRefresh());
        assertTrue(requests.endRefresh());
        assertTrue(requests.beginAction());
    }

    @Test
    void readFinishingDuringWriteIsDiscardedUntilTheWriteFinishes() {
        assertTrue(requests.beginRefresh());
        assertTrue(requests.beginAction());
        assertFalse(requests.endRefresh());
        assertFalse(requests.needsRefresh());
        assertTrue(requests.endAction());
        assertTrue(requests.beginRefresh());
        assertTrue(requests.endRefresh());
    }

    @Test
    void disposingSuppressesAllQueuedCallbacks() {
        assertTrue(requests.beginRefresh());
        assertFalse(requests.beginRefresh());
        assertTrue(requests.beginAction());
        requests.dispose();
        assertFalse(requests.endAction());
        assertFalse(requests.endRefresh());
        assertFalse(requests.needsRefresh());
        assertFalse(requests.beginRefresh());
        assertFalse(requests.beginAction());
    }
}
