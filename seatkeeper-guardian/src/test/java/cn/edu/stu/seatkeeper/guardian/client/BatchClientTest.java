package cn.edu.stu.seatkeeper.guardian.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.support.FakeService;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 内部接口客户端的单元测试：不连数据库，全部对本地假服务发起真实 HTTP 请求。
 */
class BatchClientTest {

    private FakeService service;
    private BatchClient client;

    @BeforeEach
    void setUp() throws IOException {
        service = new FakeService(0);
        client = new BatchClient(config(500));
    }

    @AfterEach
    void tearDown() {
        client.close();
        service.close();
    }

    private GuardianConfig config(int readTimeoutMs) {
        return GuardianConfig.load(Map.of(
                "GUARDIAN_SERVICE_BASE_URL", service.baseUrl(),
                "INTERNAL_TOKEN", "0123456789abcdef",
                "GUARDIAN_READ_TIMEOUT_MS", String.valueOf(readTimeoutMs)), List.of());
    }

    @Test
    @DisplayName("按约定发送令牌与请求体，并解析三个计数字段")
    void sendsTokenAndParsesResult() {
        service.enqueue(200, "{\"code\":\"OK\",\"message\":\"success\",\"data\":{\"processed\":3,\"skipped\":1,\"failed\":0}}");
        BatchResult result = client.expire(50);
        assertEquals(3, result.processed());
        assertEquals(1, result.skipped());
        assertEquals(0, result.failed());
        assertEquals(4, result.total());
        FakeService.Call call = service.calls().get(0);
        assertEquals("POST", call.method());
        assertEquals(GuardianConfig.PATH_EXPIRE, call.path());
        assertEquals("0123456789abcdef", call.token());
        assertEquals("{\"limit\":50}", call.body());
    }

    @Test
    @DisplayName("正常完成走另一个路径")
    void completeUsesCompletePath() {
        service.enqueue(200, "{\"code\":\"OK\",\"data\":{\"processed\":1,\"skipped\":0,\"failed\":0}}");
        client.complete(100);
        assertEquals(GuardianConfig.PATH_COMPLETE, service.calls().get(0).path());
        assertEquals("{\"limit\":100}", service.calls().get(0).body());
    }

    @Test
    @DisplayName("5xx 归为可重试，交给调度器退避")
    void mapsServerError() {
        service.enqueue(503, "upstream down");
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertEquals(Reason.HTTP_5XX, error.reason());
        assertTrue(error.reason().retryable());
        assertEquals(503, error.status());
    }

    @Test
    @DisplayName("401/403 归为令牌问题，不做指数退避")
    void mapsUnauthorized() {
        service.enqueue(403, "{\"code\":\"FORBIDDEN\"}");
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertEquals(Reason.HTTP_401, error.reason());
        assertFalse(error.reason().retryable());
        assertTrue(error.reason().configurationHint());
        assertFalse(error.getMessage().contains("0123456789abcdef"), "异常消息不能泄露令牌");
    }

    @Test
    @DisplayName("其他 4xx 归为配置错误")
    void mapsClientError() {
        service.enqueue(400, "{\"code\":\"BAD_REQUEST\"}");
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertEquals(Reason.HTTP_4XX, error.reason());
        assertFalse(error.reason().retryable());
    }

    @Test
    @DisplayName("200 但业务码不是 OK 时按业务失败处理")
    void mapsBusinessError() {
        service.enqueue(200, "{\"code\":\"NOT_FOUND\",\"message\":\"用户不存在\"}");
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertEquals(Reason.BUSINESS, error.reason());
        assertTrue(error.getMessage().contains("用户不存在"));
    }

    @Test
    @DisplayName("缺少计数字段按解析失败处理")
    void mapsMissingFields() {
        service.enqueue(200, "{\"code\":\"OK\",\"data\":{\"processed\":1}}");
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertEquals(Reason.PARSE, error.reason());
    }

    @Test
    @DisplayName("非 JSON 响应按解析失败处理")
    void mapsNonJson() {
        service.enqueue(200, "<html>bad gateway</html>");
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertEquals(Reason.PARSE, error.reason());
    }

    @Test
    @DisplayName("读超时归为 TIMEOUT")
    void mapsTimeout() {
        service.delay(400);
        BatchClient slow = new BatchClient(config(100));
        try {
            InternalApiException error = assertThrows(InternalApiException.class, () -> slow.expire(10));
            assertEquals(Reason.TIMEOUT, error.reason());
            assertTrue(error.reason().retryable());
        } finally {
            slow.close();
        }
    }

    @Test
    @DisplayName("连接被拒绝归为 CONNECT")
    void mapsConnectionRefused() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        GuardianConfig unreachable = GuardianConfig.load(Map.of(
                "GUARDIAN_SERVICE_BASE_URL", "http://127.0.0.1:" + closedPort,
                "INTERNAL_TOKEN", "0123456789abcdef",
                "GUARDIAN_CONNECT_TIMEOUT_MS", "300"), List.of());
        BatchClient offline = new BatchClient(unreachable);
        try {
            InternalApiException error = assertThrows(InternalApiException.class, () -> offline.expire(10));
            assertEquals(Reason.CONNECT, error.reason());
        } finally {
            offline.close();
        }
    }

    @Test
    @DisplayName("响应片段被截断到 200 字符，避免日志爆炸")
    void truncatesSnippet() {
        service.enqueue(500, "x".repeat(500));
        InternalApiException error = assertThrows(InternalApiException.class, () -> client.expire(10));
        assertTrue(error.detail().length() <= 201, "实际长度 " + error.detail().length());
    }
}
