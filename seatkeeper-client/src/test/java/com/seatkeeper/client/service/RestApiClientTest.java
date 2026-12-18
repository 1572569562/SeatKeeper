package com.seatkeeper.client.service;

import com.seatkeeper.client.model.ApiException;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.UserSession;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RestApiClientTest {
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 2, 8, 0);
    private static final String SEATS = """
            [{"id":7,"seatNo":"A01","room":"一室","floor":1,"status":"RESERVED"}]
            """;
    private HttpServer server;
    private RestApiClient api;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> keys = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/auth/login", e -> reply(e, 200, """
                {"token":"jwt","userId":7,"name":"甲","role":"STUDENT","credit":100}
                """));
        server.start();
        api = new RestApiClient("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void authenticatedCatalogIncludesFloorRoomAndShanghaiSlot() {
        server.createContext("/api/v1/seats", e -> {
            String query = e.getRequestURI().getQuery();
            if (query != null && !query.equals("room=一室&floor=1&slotStart=2030-01-02T08:00:00+08:00")) {
                reply(e, 400, "INVALID_ARGUMENT");
                return;
            }
            authorized(e, SEATS);
        });
        server.createContext("/api/v1/slots", e -> authorized(e, """
                [{"startTime":"2030-01-02T00:00:00Z","endTime":"2030-01-02T02:00:00Z"}]
                """));
        String token = api.login("20230101", "demo").token();
        var room = api.listRooms(token).get(0);
        var slot = api.listSlots(token, START.toLocalDate()).get(0);
        assertEquals("08:00-10:00", slot.label());
        assertEquals(Seat.Status.RESERVED, api.listSeats(token, room.id(), START).get(0).status());
    }

    @Test
    void retriesOnlyTemporaryGetFailuresAndBoundsAttempts() {
        String token = "jwt";
        server.createContext("/api/v1/seats", e -> {
            if (calls.incrementAndGet() == 1) reply(e, 503, "DATABASE_UNAVAILABLE");
            else reply(e, 200, SEATS);
        });
        assertEquals(1, api.listRooms(token).size());
        assertEquals(2, calls.get());
        calls.set(0);
        server.createContext("/api/v1/slots", e -> {
            calls.incrementAndGet();
            reply(e, 502, "HTTP_502");
        });
        assertThrows(ApiException.class, () -> api.listSlots(token, START.toLocalDate()));
        assertEquals(3, calls.get());
    }

    @Test
    void sendsWriteKeysOnceWithoutRetryingEvenOn503() {
        server.createContext("/api/v1/reservations", e -> {
            keys.add(String.valueOf(e.getRequestHeaders().getFirst("Idempotency-Key")));
            reply(e, 503, "DATABASE_UNAVAILABLE");
        });
        assertThrows(ApiException.class, () -> api.reserve("jwt", 7, START, "one-click"));
        assertThrows(ApiException.class, () -> api.cancel("jwt", 23));
        assertEquals(2, keys.size());
        assertEquals("one-click", keys.get(0));
        assertNotEquals("null", keys.get(1));
    }

    @Test
    void expiresOnlyOnceAndLogoutClearsTheSession() {
        List<UserSession> expired = new ArrayList<>();
        api.onSessionExpired(expired::add);
        server.createContext("/api/v1/seats", e -> {
            calls.incrementAndGet();
            reply(e, 401, "TOKEN_INVALID");
        });
        UserSession old = api.login("20230101", "demo");
        assertThrows(ApiException.class, () -> api.listRooms(old.token()));
        assertEquals(1, calls.get());
        assertSame(old, expired.get(0));
        assertThrows(ApiException.class, () -> api.me(old.token()));
        assertThrows(ApiException.class, () -> api.listRooms(old.token()));
        assertEquals(1, expired.size());
        var next = api.login("20230101", "demo");
        assertSame(next, api.me(next.token()));
        api.logout(next.token());
        assertThrows(ApiException.class, () -> api.me(next.token()));
    }

    @Test
    void rejectsUnknownStatesAndMalformedTimesInsteadOfInventingBookableSeats() {
        server.createContext("/api/v1/seats", e -> reply(e, 200, SEATS.replace("RESERVED", "NEW_STATE")));
        server.createContext("/api/v1/slots", e -> reply(e, 200, """
                [{"startTime":"bad","endTime":"2030-01-02T02:00:00Z"}]
                """));
        server.createContext("/api/v1/reservations", e -> reply(e, 200, """
                {"status":"NEW_STATE"}
                """));
        assertEquals("BAD_RESPONSE", assertThrows(ApiException.class,
                () -> api.listSeats("jwt", "1|一室", START)).getCode());
        assertEquals("BAD_RESPONSE", assertThrows(ApiException.class,
                () -> api.listSlots("jwt", START.toLocalDate())).getCode());
        assertEquals("BAD_RESPONSE", assertThrows(ApiException.class,
                () -> api.checkIn("jwt", 8, "A01")).getCode());
    }

    @Test
    void notificationPaginationCannotLoopIfCursorStalls() {
        server.createContext("/api/v1/notifications", e -> {
            if (calls.incrementAndGet() > 1) {
                reply(e, 400, "LOOP");
                return;
            }
            reply(e, 200, """
                    {"items":[],"lastId":0,"hasMore":true}
                    """);
        });
        assertEquals("BAD_RESPONSE", assertThrows(ApiException.class,
                () -> api.notificationHistory("jwt")).getCode());
        assertEquals(1, calls.get());
    }

    @Test
    void deadlineAlsoAppliesAfterHeadersArrive() {
        var unblock = new CountDownLatch(1);
        var sentHeaders = new CountDownLatch(1);
        server.createContext("/api/v1/reservations", e -> {
            try (e) {
                e.getRequestBody().readAllBytes();
                e.sendResponseHeaders(200, 512);
                e.getResponseBody().write('{');
                e.getResponseBody().flush();
                sentHeaders.countDown();
                unblock.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        var shortTimeout = new RestApiClient("http://127.0.0.1:" + server.getAddress().getPort(),
                null, false, null, Duration.ofMillis(650));
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                var error = assertThrows(ApiException.class, () -> shortTimeout.cancel("jwt", 1));
                assertEquals(0, sentHeaders.getCount());
                assertEquals("TIMEOUT", error.getCode());
            });
        } finally {
            unblock.countDown();
        }
    }

    private void authorized(HttpExchange e, String data) throws IOException {
        if ("Bearer jwt".equals(e.getRequestHeaders().getFirst("Authorization"))) reply(e, 200, data);
        else reply(e, 401, "TOKEN_INVALID");
    }

    private void reply(HttpExchange e, int status, String data) throws IOException {
        try (e) {
            e.getRequestBody().readAllBytes();
            byte[] bytes = (status == 200 ? "{\"code\":\"OK\",\"data\":" + data + "}"
                    : "{\"code\":\"" + data + "\"}").getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(status, bytes.length);
            e.getResponseBody().write(bytes);
        }
    }
}
