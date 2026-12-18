package com.seatkeeper.client.service;

import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.UserSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 本机 demo 服务与真实网关联调。仅显式传入两个回环地址时运行。
 * mvn -pl seatkeeper-client -Dtest=StudentFlowLiveTest test
 *   -Dstudent.live.baseUrl=http://127.0.0.1:18380 -Dstudent.live.gatewayUrl=http://127.0.0.1:18382
 * 只使用演示学生乙，创建的预约会取消，正常保留取消历史和通知。游标由 JUnit 隔离。
 */
class StudentFlowLiveTest {
    @Test
    void reserveReceivePushAndRelease(@TempDir Path dir) throws Exception {
        String service = System.getProperty("student.live.baseUrl");
        String gateway = System.getProperty("student.live.gatewayUrl");
        assumeTrue(service != null && gateway != null, "需同时指定本机预约服务和网关地址");
        requireLoopback(service);
        requireLoopback(gateway);

        LocalNotificationCursorStore store = new LocalNotificationCursorStore(dir);
        RestApiClient api = new RestApiClient(service, gateway, true, store);
        String password = System.getenv("DEMO_PASSWORD");
        assertTrue(password != null && !password.isBlank(), "请通过 DEMO_PASSWORD 提供演示学生乙的登录密码");
        UserSession user = api.login("20230102", password);
        String token = user.token();
        try {
            assertEquals("STUDENT", user.role());
            assertTrue(user.userId() > 0);
            List<Room> rooms = api.listRooms(token);
            assertFalse(rooms.isEmpty());
            LocalDateTime slot = futureSlot(api, token);
            Room room = rooms.get(rooms.size() - 1);
            Seat seat = api.listSeats(token, room.id(), slot).stream()
                    .filter(Seat::isReservable).max(Comparator.comparingLong(Seat::id)).orElseThrow();
            CompletableFuture<Void> ready = new CompletableFuture<>();
            CompletableFuture<NotificationItem> pushed = new CompletableFuture<>();
            try (NotificationFeed feed = new NotificationFeed(api, user, gateway, Runnable::run, update -> {
                // 首次 HTTP 补拉和断线轮询都不能冒充 WS 推送。
                if ("通知实时推送".equals(update.status()) && !update.initial()) {
                    ready.complete(null);
                    update.fresh().stream().filter(n -> "RESERVATION".equals(n.getType()))
                            .filter(n -> n.getContent().contains(seat.seatNo())).findFirst().ifPresent(pushed::complete);
                }
            }, error -> {
                ready.completeExceptionally(error);
                pushed.completeExceptionally(error);
            })) {
                feed.start();
                ready.get(15, TimeUnit.SECONDS);
                long before = store.load(user.studentNo());
                Reservation booking = api.reserve(token, seat.id(), slot, UUID.randomUUID().toString());
                try {
                    assertEquals(Reservation.Status.RESERVED, booking.getStatus());
                    assertEquals(seat.id(), booking.getSeatId());
                    assertEquals(slot, booking.getSlotStart());
                    assertEquals(Seat.Status.RESERVED, currentStatus(api, token, seat, slot));
                    assertTrue(api.myReservations(token).stream().anyMatch(r -> r.getId() == booking.getId()
                            && r.getStatus() == Reservation.Status.RESERVED));
                    NotificationItem notice = pushed.get(15, TimeUnit.SECONDS);
                    assertTrue(notice.getId() > before);
                    // 展示回调先返回，随后才会落盘和 ack。
                    for (int i = 0; i < 100 && store.load(user.studentNo()) < notice.getId(); i++) {
                        Thread.sleep(20);
                    }
                    assertTrue(store.load(user.studentNo()) >= notice.getId(), "WS 通知展示后游标未落盘");
                    System.out.printf("RESERVED id=%d seat=%s slot=%s WS notification=%d cursor=%d%n",
                            booking.getId(), seat.seatNo(), slot, notice.getId(), store.load(user.studentNo()));
                } finally {
                    api.cancel(token, booking.getId());
                }
                assertEquals(Seat.Status.AVAILABLE, currentStatus(api, token, seat, slot));
                assertTrue(api.myReservations(token).stream().anyMatch(r -> r.getId() == booking.getId()
                        && r.getStatus() == Reservation.Status.CANCELLED));
                System.out.printf("CANCELLED id=%d seat=%s AVAILABLE%n", booking.getId(), seat.seatNo());
            }
        } finally {
            api.logout(token);
        }
    }

    private static void requireLoopback(String url) {
        assertTrue(url.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}"), "仅允许本机 127.0.0.1 HTTP 地址和端口");
        int port = URI.create(url).getPort();
        assertTrue(port > 0 && port <= 65535);
    }

    private static LocalDateTime futureSlot(ApiClient api, String token) {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        var active = api.myReservations(token).stream().filter(Reservation::isActive)
                .map(Reservation::getSlotStart).toList();
        for (LocalDate date : List.of(now.toLocalDate().plusDays(1), now.toLocalDate())) {
            var candidate = api.listSlots(token, date).stream().map(slot -> date.atTime(slot.start()))
                    .filter(start -> start.isAfter(now.plusMinutes(1)) && !active.contains(start))
                    .max(Comparator.naturalOrder());
            if (candidate.isPresent()) {
                return candidate.get();
            }
        }
        throw new AssertionError("请先在本机 demo 数据中准备今天或明天的未来时段");
    }

    private static Seat.Status currentStatus(ApiClient api, String token, Seat seat, LocalDateTime slot) {
        return api.listSeats(token, seat.roomId(), slot).stream().filter(s -> s.id() == seat.id())
                .findFirst().orElseThrow().status();
    }
}
