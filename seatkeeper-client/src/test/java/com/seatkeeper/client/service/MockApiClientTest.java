package com.seatkeeper.client.service;

import com.seatkeeper.client.model.ApiException;
import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.UserSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 校验 Mock 数据源的业务规则与执行手册一致：
 * 唯一座位、2 个名额上限、签到码校验、超时只扣一次分。
 */
class MockApiClientTest {

    private MutableClock clock;
    private MockApiClient api;
    private String catalogToken;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(LocalDateTime.of(2026, 11, 10, 7, 30), MockApiClient.ZONE);
        api = new MockApiClient(clock, false);
        catalogToken = api.login("20230101", "123456").token();
    }

    @Test
    void loginRejectsWrongPassword() {
        ApiException error = assertThrows(ApiException.class, () -> api.login("20230101", "wrong"));
        assertEquals("UNAUTHORIZED", error.getCode());
    }

    @Test
    void sameSeatSameSlotCanOnlyBeReservedOnce() {
        UserSession session = api.login("20230101", "123456");
        Seat seat = firstAvailableSeat();

        api.reserve(session.token(), seat.id(), slot(), "key-1");

        ApiException error = assertThrows(ApiException.class,
                () -> api.reserve(session.token(), seat.id(), slot(), "key-2"));
        assertEquals("SEAT_TAKEN", error.getCode());
    }

    @Test
    void oneUserCannotHoldMoreThanTwoActiveReservations() {
        UserSession session = api.login("20230101", "123456");

        api.reserve(session.token(), firstAvailableSeat().id(), slot(), "k1");
        api.reserve(session.token(), firstAvailableSeat().id(), slot(), "k2");

        ApiException error = assertThrows(ApiException.class,
                () -> api.reserve(session.token(), firstAvailableSeat().id(), slot(), "k3"));
        assertEquals("LIMIT_EXCEEDED", error.getCode());
    }

    @Test
    void idempotencyKeyReturnsSameReservation() {
        UserSession session = api.login("20230101", "123456");
        Seat seat = firstAvailableSeat();

        Reservation first = api.reserve(session.token(), seat.id(), slot(), "same-key");
        Reservation second = api.reserve(session.token(), seat.id(), slot(), "same-key");

        assertEquals(first.getId(), second.getId());
    }

    @Test
    void checkInRequiresMatchingSeatCode() {
        UserSession session = api.login("20230101", "123456");
        Seat seat = firstAvailableSeat();
        Reservation reservation = api.reserve(session.token(), seat.id(), slot(), "k1");

        ApiException mismatch = assertThrows(ApiException.class,
                () -> api.checkIn(session.token(), reservation.getId(), "Z-999"));
        assertEquals("SEAT_CODE_MISMATCH", mismatch.getCode());

        Reservation.Status checkedIn = api.checkIn(session.token(), reservation.getId(), seat.seatNo());
        assertEquals(Reservation.Status.CHECKED_IN, checkedIn);
    }

    @Test
    void expiryDeductsCreditExactlyOnce() {
        UserSession session = api.login("20230101", "123456");
        int before = api.me(session.token()).credit();

        api.reserve(session.token(), firstAvailableSeat().id(), slot(), "k1");
        // 时段 08:00 开始，签到截止 08:15；把时间推到 08:20 之后
        clock.advance(Duration.ofMinutes(50));

        api.maintenance();
        api.maintenance();
        api.maintenance();

        assertEquals(before - 10, api.me(session.token()).credit());
    }

    @Test
    void cancelReleasesSeat() {
        UserSession session = api.login("20230101", "123456");
        Seat seat = firstAvailableSeat();
        Reservation reservation = api.reserve(session.token(), seat.id(), slot(), "k1");

        api.cancel(session.token(), reservation.getId());

        Seat after = api.listSeats(catalogToken, "R1", slot()).stream()
                .filter(item -> item.id() == seat.id())
                .findFirst()
                .orElseThrow();
        assertEquals(Seat.Status.AVAILABLE, after.status());
    }

    @Test
    void checkoutAfterSlotEndCompletesAndRewardsCredit() {
        UserSession session = api.login("20230101", "123456");
        Seat seat = firstAvailableSeat();
        Reservation reservation = api.reserve(session.token(), seat.id(), slot(), "k1");
        api.checkIn(session.token(), reservation.getId(), seat.seatNo());
        int afterCheckIn = api.me(session.token()).credit();

        clock.advance(Duration.ofMinutes(160));
        api.maintenance();

        Reservation completed = api.myReservations(session.token()).stream()
                .filter(item -> item.getId() == reservation.getId())
                .findFirst()
                .orElseThrow();
        assertEquals(Reservation.Status.COMPLETED, completed.getStatus());
        assertEquals(afterCheckIn + 1, api.me(session.token()).credit());
    }

    @Test
    void roomsAndSeatsAreAvailable() {
        List<Seat> seats = api.listSeats(catalogToken, "R1", slot());
        assertEquals(48, seats.size());
        assertTrue(seats.stream().anyMatch(Seat::isReservable));
        assertNotNull(api.listRooms(catalogToken).get(0));
    }

    @Test
    void replayCannotChangeTheSeatOrReadAnotherStudentsBooking() {
        UserSession other = api.login("20230102", "123456");
        var own = api.reserve(catalogToken, 1, slot(), "same");
        assertEquals("IDEMPOTENCY_CONFLICT", assertThrows(ApiException.class,
                () -> api.reserve(catalogToken, 2, slot(), "same")).getCode());
        var theirs = api.reserve(other.token(), 2, slot(), "same");
        assertTrue(own.getId() != theirs.getId());
        api.logout(other.token());
        assertThrows(ApiException.class, () -> api.listRooms(other.token()));
    }

    private LocalDateTime slot() {
        return LocalDateTime.of(2026, 11, 10, 8, 0);
    }

    private Seat firstAvailableSeat() {
        return api.listSeats(catalogToken, "R1", slot()).stream()
                .filter(Seat::isReservable)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("没有可预约座位"));
    }

    /** 可手动推进的时钟，用来验证超时释放与完成加分 */
    private static final class MutableClock extends Clock {

        private LocalDateTime now;
        private final ZoneId zone;

        private MutableClock(LocalDateTime now, ZoneId zone) {
            this.now = now;
            this.zone = zone;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(now, zone);
        }

        @Override
        public Instant instant() {
            return now.atZone(zone).toInstant();
        }
    }
}
