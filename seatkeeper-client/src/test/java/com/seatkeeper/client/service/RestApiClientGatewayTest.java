package com.seatkeeper.client.service;

import com.seatkeeper.client.model.ApiException;
import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.UserSession;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W5 客户端接网关的核心行为：建会话带 afterId、会话丢失重建、网关不可用回退直连、业务错误不吞。
 */
class RestApiClientGatewayTest {

    private static final String ITEM_6 = "{\"items\":[{\"id\":6,\"type\":\"RESERVATION\","
            + "\"content\":\"预约成功\",\"createdAt\":\"2026-12-14T09:00:00+08:00\",\"readFlag\":false}],"
            + "\"lastId\":6,\"hasMore\":false}";
    private static final String EMPTY_PAGE = "{\"items\":[],\"lastId\":0,\"hasMore\":false}";

    private HttpServer service;
    private HttpServer gateway;
    private final AtomicInteger sessionPosts = new AtomicInteger();
    private final AtomicInteger gatewayPolls = new AtomicInteger();
    private final AtomicReference<String> lastPollQuery = new AtomicReference<>();
    private final AtomicReference<String> lastSessionBody = new AtomicReference<>();
    private final AtomicReference<String> pollReply = new AtomicReference<>(ok(EMPTY_PAGE));
    private final AtomicInteger pollStatus = new AtomicInteger(200);
    private volatile boolean pollNotFoundOnce;

    @AfterEach
    void tearDown() {
        if (gateway != null) {
            gateway.stop(0);
        }
        if (service != null) {
            service.stop(0);
        }
    }

    @Test
    void createsSessionWithCursorAndReusesIt(@TempDir Path dir) throws Exception {
        startService();
        startGateway();
        pollReply.set(ok(ITEM_6));
        RestApiClient client = new RestApiClient(serviceUrl(), gatewayUrl(), true,
                new LocalNotificationCursorStore(dir));
        UserSession session = client.login("20239001", "123456");
        assertEquals(7L, session.userId());

        List<NotificationItem> items = client.notifications(session.token(), 5);

        assertEquals(1, items.size());
        assertEquals(6L, items.get(0).getId());
        assertEquals(1, sessionPosts.get());
        assertTrue(lastSessionBody.get().contains("\"afterId\":5"), lastSessionBody.get());
        assertTrue(lastSessionBody.get().contains("\"userId\":7"), lastSessionBody.get());
        assertTrue(lastPollQuery.get().contains("sessionId=s-1"), lastPollQuery.get());
        assertEquals(1, gatewayPolls.get());

        client.notifications(session.token(), 6);
        assertEquals(1, sessionPosts.get(), "同一 token 应复用会话，不重复建");
    }

    @Test
    void recreatesSessionWhenGatewayLostIt(@TempDir Path dir) throws Exception {
        startService();
        startGateway();
        pollNotFoundOnce = true;
        RestApiClient client = new RestApiClient(serviceUrl(), gatewayUrl(), true,
                new LocalNotificationCursorStore(dir));
        String token = client.login("20239001", "123456").token();

        // 第一次 GET 答 404 SESSION_NOT_FOUND → 客户端用同一游标重建会话后重试
        List<NotificationItem> items = client.notifications(token, 0);

        assertTrue(items.isEmpty());
        assertEquals(2, sessionPosts.get());
        assertEquals(2, gatewayPolls.get());
    }

    @Test
    void fallsBackToServiceWhenGatewayDown(@TempDir Path dir) throws Exception {
        startService();
        // 故意指向关闭的端口：连接被拒绝 → NETWORK → 回退直连预约服务
        RestApiClient client = new RestApiClient(serviceUrl(), "http://127.0.0.1:1", true,
                new LocalNotificationCursorStore(dir));
        String token = client.login("20239001", "123456").token();

        List<NotificationItem> items = client.notifications(token, 0);

        assertEquals(1, items.size());
        assertEquals(1L, items.get(0).getId());
        assertEquals(0, sessionPosts.get());
    }

    @Test
    void rejectsBusinessErrorInsteadOfFallingBack(@TempDir Path dir) throws Exception {
        startService();
        startGateway();
        pollReply.set(fail(400, "BAD_REQUEST", "afterId 不能为负数"));
        pollStatus.set(400);
        RestApiClient client = new RestApiClient(serviceUrl(), gatewayUrl(), true,
                new LocalNotificationCursorStore(dir));
        String token = client.login("20239001", "123456").token();

        ApiException error = assertThrows(ApiException.class, () -> client.notifications(token, 0));
        assertEquals("BAD_REQUEST", error.getCode());
    }

    @Test
    void cursorStoreOnlyMovesForward(@TempDir Path dir) {
        LocalNotificationCursorStore store = new LocalNotificationCursorStore(dir);
        assertEquals(0L, store.load("20239001"));
        store.save("20239001", 12);
        assertEquals(12L, store.load("20239001"));
        store.save("20239001", 9);
        assertEquals(12L, store.load("20239001"), "旧游标不能覆盖新游标");
        store.save("20239002", 3);
        assertEquals(12L, store.load("20239001"));
        assertEquals("notification-cursor-20239001.txt", store.fileFor("20239001").getFileName().toString());
        store.clear("20239001");
        assertEquals(0L, store.load("20239001"));
    }

    // ---- 桩服务 ----

    private void startService() throws IOException {
        service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        service.createContext("/api/v1/auth/login", exchange -> reply(exchange, 200,
                ok("{\"token\":\"tok-1\",\"userId\":7,\"role\":\"STUDENT\",\"name\":\"张三\",\"credit\":90}")));
        service.createContext("/api/v1/notifications", exchange -> reply(exchange, 200,
                ok("{\"items\":[{\"id\":1,\"type\":\"SYSTEM\",\"content\":\"直连通知\","
                        + "\"createdAt\":\"2026-12-14T09:00:00+08:00\",\"readFlag\":false}],"
                        + "\"lastId\":1,\"hasMore\":false}")));
        service.start();
    }

    private void startGateway() throws IOException {
        gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/api/v1/gateway/sessions", exchange -> {
            int n = sessionPosts.incrementAndGet();
            lastSessionBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, 200, ok("{\"sessionId\":\"s-" + n + "\",\"userId\":7,"
                    + "\"clientId\":\"javafx-20239001\",\"lastDeliveredId\":5,\"transport\":\"POLL\"}"));
        });
        gateway.createContext("/api/v1/gateway/notifications", exchange -> {
            gatewayPolls.incrementAndGet();
            lastPollQuery.set(exchange.getRequestURI().getQuery());
            if (pollNotFoundOnce && gatewayPolls.get() == 1) {
                reply(exchange, 404, fail(404, "SESSION_NOT_FOUND", "会话不存在"));
                return;
            }
            reply(exchange, pollStatus.get(), pollReply.get());
        });
        gateway.start();
    }

    private String serviceUrl() {
        return "http://127.0.0.1:" + service.getAddress().getPort();
    }

    private String gatewayUrl() {
        return "http://127.0.0.1:" + gateway.getAddress().getPort();
    }

    private static String ok(String data) {
        return "{\"code\":\"OK\",\"message\":\"成功\",\"data\":" + data + "}";
    }

    private static String fail(int status, String code, String message) {
        return "{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"data\":null}";
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
