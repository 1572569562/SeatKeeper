package cn.edu.stu.seatkeeper.guardian.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.stu.seatkeeper.guardian.client.BatchClient;
import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.metrics.RoundMetrics;
import cn.edu.stu.seatkeeper.guardian.support.FakeService;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 一轮动作的单元测试：验证汇总日志字段与指标推进。
 */
class GuardianTickTest {

    private FakeService service;
    private BatchClient client;
    private final Logger logger = Logger.getLogger("guardian");
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();
    private Handler capture;

    @BeforeEach
    void setUp() throws IOException {
        service = new FakeService(0);
        capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        capture.setLevel(Level.ALL);
        logger.addHandler(capture);
    }

    @AfterEach
    void tearDown() {
        logger.removeHandler(capture);
        if (client != null) {
            client.close();
        }
        service.close();
    }

    private GuardianTick tick(String maxRounds, String catchupRounds, RoundMetrics metrics) {
        GuardianConfig config = GuardianConfig.load(Map.of(
                "GUARDIAN_SERVICE_BASE_URL", service.baseUrl(),
                "INTERNAL_TOKEN", "0123456789abcdef",
                "GUARDIAN_BATCH_LIMIT", "100",
                "GUARDIAN_MAX_ROUNDS", maxRounds,
                "GUARDIAN_CATCHUP_ROUNDS", catchupRounds), List.of());
        client = new BatchClient(config);
        return new GuardianTick(new RoundRunner(config, client), metrics);
    }

    private static String batch(int processed) {
        return "{\"code\":\"OK\",\"data\":{\"processed\":" + processed + ",\"skipped\":0,\"failed\":0}}";
    }

    private String messages() {
        return String.join("\n", records.stream().map(LogRecord::getMessage).toList());
    }

    @Test
    @DisplayName("汇总日志包含两批计数、耗时、滞后与轮次")
    void logsOutcomeFields() {
        service.enqueue(200, batch(2));
        service.enqueue(200, batch(1));
        RoundMetrics metrics = new RoundMetrics();
        tick("5", "20", metrics).run(false);
        String text = messages();
        assertTrue(text.contains("event=round"), text);
        assertTrue(text.contains("expire_processed=2"), text);
        assertTrue(text.contains("complete_processed=1"), text);
        assertTrue(text.contains("duration_ms="), text);
        assertTrue(text.contains("failure_streak=0"), text);
        assertTrue(text.contains("expiry_lag_seconds=0"), text);
        assertEquals(1, metrics.roundNo());
    }

    @Test
    @DisplayName("第二轮日志的 round 字段递增")
    void incrementsRoundNumber() {
        service.fallback(200, batch(0));
        RoundMetrics metrics = new RoundMetrics();
        GuardianTick tick = tick("5", "20", metrics);
        tick.run(false);
        tick.run(false);
        String text = messages();
        assertTrue(text.contains("round=1"), text);
        assertTrue(text.contains("round=2"), text);
        assertEquals(2, metrics.roundNo());
    }

    @Test
    @DisplayName("启动首轮补跑多批时额外记 catchup")
    void logsCatchupWhenManyRounds() {
        service.fallback(200, batch(100));
        RoundMetrics metrics = new RoundMetrics();
        tick("2", "3", metrics).run(true);
        assertTrue(messages().contains("event=catchup"), messages());
    }
}
