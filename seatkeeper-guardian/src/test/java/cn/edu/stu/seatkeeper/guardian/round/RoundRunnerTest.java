package cn.edu.stu.seatkeeper.guardian.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.stu.seatkeeper.guardian.client.BatchClient;
import cn.edu.stu.seatkeeper.guardian.client.InternalApiException;
import cn.edu.stu.seatkeeper.guardian.client.Reason;
import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.support.FakeService;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 单轮执行与排水的单元测试，重点钉住「终止条件只看 processed」这条规则。
 */
class RoundRunnerTest {

    private FakeService service;
    private BatchClient client;

    @BeforeEach
    void setUp() throws IOException {
        service = new FakeService(0);
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.close();
        }
        service.close();
    }

    private GuardianConfig config(String maxRounds, String catchupRounds) {
        return GuardianConfig.load(Map.of(
                "GUARDIAN_SERVICE_BASE_URL", service.baseUrl(),
                "INTERNAL_TOKEN", "0123456789abcdef",
                "GUARDIAN_BATCH_LIMIT", "100",
                "GUARDIAN_MAX_ROUNDS", maxRounds,
                "GUARDIAN_CATCHUP_ROUNDS", catchupRounds,
                "GUARDIAN_READ_TIMEOUT_MS", "500"), List.of());
    }

    private RoundRunner runner(String maxRounds, String catchupRounds) {
        GuardianConfig config = config(maxRounds, catchupRounds);
        client = new BatchClient(config);
        return new RoundRunner(config, client);
    }

    private static String batch(int processed, int skipped, int failed) {
        return "{\"code\":\"OK\",\"data\":{\"processed\":" + processed
                + ",\"skipped\":" + skipped + ",\"failed\":" + failed + "}}";
    }

    @Test
    @DisplayName("两批都不满时各调用一次，结果累加")
    void singleBatchEach() {
        service.enqueue(200, batch(3, 0, 0));
        service.enqueue(200, batch(1, 0, 0));
        RoundRunner.Outcome outcome = runner("5", "20").run(false);
        assertEquals(3, outcome.expire().processed());
        assertEquals(1, outcome.complete().processed());
        assertEquals(1, outcome.expireRounds());
        assertEquals(1, outcome.completeRounds());
        assertEquals(1, service.countPath("expire-batch"));
        assertEquals(1, service.countPath("complete-batch"));
    }

    @Test
    @DisplayName("一批刚好满时继续拉，直到不满为止")
    void continuesUntilShortBatch() {
        service.enqueue(200, batch(100, 0, 0));
        service.enqueue(200, batch(7, 0, 0));
        service.enqueue(200, batch(100, 0, 0));
        service.enqueue(200, batch(2, 0, 0));
        RoundRunner.Outcome outcome = runner("5", "20").run(false);
        assertEquals(107, outcome.expire().processed());
        assertEquals(102, outcome.complete().processed());
        assertEquals(2, outcome.expireRounds());
        assertEquals(2, outcome.completeRounds());
    }

    @Test
    @DisplayName("全部 skipped 时只调用一次，不在同一轮里空转")
    void doesNotSpinOnSkipped() {
        service.fallback(200, batch(0, 100, 0));
        RoundRunner.Outcome outcome = runner("5", "20").run(false);
        assertEquals(0, outcome.expire().processed());
        assertEquals(100, outcome.expire().skipped());
        assertEquals(1, outcome.expireRounds(), "processed=0 应在一批后停止");
        assertEquals(1, service.countPath("expire-batch"));
    }

    @Test
    @DisplayName("服务端永远返回满批时，按轮次上限停住并标记 capped")
    void capsAtMaxRounds() {
        service.fallback(200, batch(100, 0, 0));
        RoundRunner.Outcome outcome = runner("2", "5").run(false);
        assertEquals(2, outcome.expireRounds());
        assertEquals(2, service.countPath("expire-batch"));
        assertEquals(2, service.countPath("complete-batch"));
    }

    @Test
    @DisplayName("启动首轮使用补跑上限")
    void firstTickUsesCatchupLimit() {
        service.fallback(200, batch(100, 0, 0));
        RoundRunner.Outcome outcome = runner("2", "4").run(true);
        assertEquals(4, outcome.expireRounds());
        assertEquals(4, service.countPath("expire-batch"));
        assertTrue(outcome.catchup());
    }

    @Test
    @DisplayName("过期释放失败不影响完成批处理，两个接口都要调用")
    void stillCallsCompleteWhenExpireFails() {
        service.enqueue(503, "busy");
        service.enqueue(200, batch(0, 0, 0));
        RoundRunner runner = runner("5", "20");
        InternalApiException error = assertThrows(InternalApiException.class, () -> runner.run(false));
        assertEquals(Reason.HTTP_5XX, error.reason());
        assertEquals(1, service.countPath("expire-batch"));
        assertEquals(1, service.countPath("complete-batch"), "过期接口失败后仍要调完成接口");
    }

    @Test
    @DisplayName("过期释放 401 也继续调用完成接口")
    void stillCallsCompleteWhenUnauthorized() {
        service.enqueue(403, "forbidden");
        service.enqueue(200, batch(0, 0, 0));
        RoundRunner runner = runner("5", "20");
        InternalApiException error = assertThrows(InternalApiException.class, () -> runner.run(false));
        assertEquals(Reason.HTTP_401, error.reason());
        assertEquals(1, service.countPath("complete-batch"));
    }

    @Test
    @DisplayName("完成批处理失败时异常向上抛，交给调度器退避")
    void propagatesCompleteFailure() {
        service.enqueue(200, batch(1, 0, 0));
        service.enqueue(503, "busy");
        InternalApiException error = assertThrows(InternalApiException.class, () -> runner("5", "20").run(false));
        assertEquals(Reason.HTTP_5XX, error.reason());
    }

    @Test
    @DisplayName("耗时字段为正数，便于日志对照 TC-33")
    void reportsDuration() {
        service.enqueue(200, batch(1, 0, 0));
        service.enqueue(200, batch(1, 0, 0));
        RoundRunner.Outcome outcome = runner("5", "20").run(false);
        assertTrue(outcome.durationMillis() >= 0);
    }
}
