package com.seatkeeper.client.service;

import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.UserSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真机联调（不参与默认构建）：需要服务端 8080、通知网关 8082、MySQL 3307 都在运行，
 * 且库里有可登录的联调账号。用 LIVE_STUDENT_PASSWORD 和 MYSQL_PWD 提供联调环境凭据。
 *
 * <pre>
 * mvn -pl seatkeeper-client test -Dtest=RestApiClientLiveTest ^
 *   -Dlive.baseUrl=http://127.0.0.1:8080 -Dlive.gatewayUrl=http://127.0.0.1:8082
 * </pre>
 *
 * <p>它验证的是客户端这一侧最难在单测里伪造的三件事：登录响应带 userId、
 * 重启后游标从磁盘恢复、断线期间的通知能被网关按 afterId 补回来。</p>
 */
class RestApiClientLiveTest {

    private static final String BASE = System.getProperty("live.baseUrl");
    private static final String GATEWAY = System.getProperty("live.gatewayUrl");
    private static final String MYSQL = System.getProperty("live.mysql", "D:\\mysql\\bin\\mysql.exe");
    private static final String STUDENT = System.getProperty("live.student", "20239001");
    private static final String PASSWORD = System.getenv("LIVE_STUDENT_PASSWORD");
    private static final long USER_ID = Long.getLong("live.userId", 11001L);

    @Test
    void resumeAfterClientRestart(@TempDir Path dir) throws Exception {
        assumeLive();
        LocalNotificationCursorStore store = new LocalNotificationCursorStore(dir);

        RestApiClient first = new RestApiClient(BASE, GATEWAY, true, store);
        UserSession session = first.login(STUDENT, PASSWORD);
        assertEquals(USER_ID, session.userId(), "登录响应必须带 userId，否则网关无法投递");

        long cursor = first.notificationCursor(session.token());
        List<NotificationItem> initial = first.notifications(session.token(), cursor);
        long baseline = maxId(initial, cursor);

        long a = insertNotification("联调-在线收到-A");
        List<NotificationItem> afterA = awaitNotification(first, session.token(), baseline, a);
        assertTrue(afterA.stream().anyMatch(item -> item.getId() == a),
                "在线期间新增的通知应能拉到，实际=" + ids(afterA));
        long confirmed = maxId(afterA, baseline);
        first.confirmNotificationCursor(session.token(), confirmed);
        assertTrue(Files.isRegularFile(store.fileFor(STUDENT)), "游标应落盘");

        long b = insertNotification("联调-离线期间-B");
        assertTrue(b > confirmed);

        // 模拟客户端重启：内存全丢，只剩磁盘游标
        RestApiClient second = new RestApiClient(BASE, GATEWAY, true, new LocalNotificationCursorStore(dir));
        UserSession relogin = second.login(STUDENT, PASSWORD);
        long restored = second.notificationCursor(relogin.token());
        assertEquals(confirmed, restored, "重启后应从磁盘恢复游标");

        List<NotificationItem> resumed = awaitNotification(second, relogin.token(), restored, b);
        assertTrue(resumed.stream().anyMatch(item -> item.getId() == b),
                "断线期间的通知应被补回，实际=" + ids(resumed));
        assertTrue(resumed.stream().allMatch(item -> item.getId() > restored),
                "补回的通知必须严格大于游标");
        assertEquals(0, resumed.stream().filter(item -> item.getId() <= confirmed).count());
    }

    @Test
    void serviceStillWorksWhenGatewayUnreachable(@TempDir Path dir) throws Exception {
        assumeLive();
        RestApiClient client = new RestApiClient(BASE, "http://127.0.0.1:1", true,
                new LocalNotificationCursorStore(dir));
        String token = client.login(STUDENT, PASSWORD).token();

        long expected = insertNotification("联调-网关关闭后直连");
        List<NotificationItem> items = client.notifications(token, expected - 1);
        assertTrue(items.stream().anyMatch(item -> item.getId() == expected));
    }

    private static void assumeLive() {
        assumeTrue(BASE != null && GATEWAY != null,
                "需要 -Dlive.baseUrl 与 -Dlive.gatewayUrl 才跑真机联调");
        assertTrue(PASSWORD != null && !PASSWORD.isBlank(), "请设置 LIVE_STUDENT_PASSWORD");
    }

    /** 模拟"别人给你发了通知"：直接写库，等服务端/网关轮询到 */
    private static long insertNotification(String content) throws IOException, InterruptedException {
        String sql = "INSERT INTO notification (user_id, type, content) VALUES (" + USER_ID
                + ", 'SYSTEM', '" + content + "'); SELECT LAST_INSERT_ID();";
        Process process = new ProcessBuilder(MYSQL,
                "--no-defaults", "--host=127.0.0.1", "--port=" + System.getProperty("live.dbPort", "3307"),
                "--user=" + System.getProperty("live.dbUser", "seatkeeper"),
                "--database=" + System.getProperty("live.dbName", "seatkeeper"),
                "--default-character-set=utf8mb4", "-N", "-B", "-e", sql)
                .redirectErrorStream(true)
                .start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("mysql 超时");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, process.exitValue(), output);
        String[] lines = output.split("\\R");
        String last = lines[lines.length - 1].trim();
        try {
            return Long.parseLong(last);
        } catch (NumberFormatException error) {
            throw new IllegalStateException("mysql 输出不可解析：" + output, error);
        }
    }

    /** 网关是 2 秒一轮的轮询投递，刚写库的通知不会立刻出现在会话里，最多等 10 秒 */
    private static List<NotificationItem> awaitNotification(RestApiClient client, String token, long afterId,
                                                           long expectedId) throws InterruptedException {
        List<NotificationItem> items = List.of();
        for (int attempt = 0; attempt < 20; attempt++) {
            items = client.notifications(token, afterId);
            if (items.stream().anyMatch(item -> item.getId() == expectedId)) {
                return items;
            }
            Thread.sleep(500);
        }
        return items;
    }

    private static long maxId(List<NotificationItem> items, long fallback) {
        long max = fallback;
        for (NotificationItem item : items) {
            max = Math.max(max, item.getId());
        }
        return max;
    }

    private static List<Long> ids(List<NotificationItem> items) {
        return items.stream().map(NotificationItem::getId).toList();
    }
}
