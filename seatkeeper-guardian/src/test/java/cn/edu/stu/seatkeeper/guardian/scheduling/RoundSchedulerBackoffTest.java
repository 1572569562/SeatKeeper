package cn.edu.stu.seatkeeper.guardian.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;

import cn.edu.stu.seatkeeper.guardian.client.InternalApiException;
import cn.edu.stu.seatkeeper.guardian.client.Reason;
import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.retry.Backoff;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 调度器失败等待策略的单元测试：可重试走指数退避，令牌/参数错误固定 5 分钟。
 */
class RoundSchedulerBackoffTest {

    private static Random fixed(double value) {
        return new Random() {
            @Override
            public double nextDouble() {
                return value;
            }
        };
    }

    private static RoundScheduler scheduler() {
        GuardianConfig config = GuardianConfig.load(Map.of("INTERNAL_TOKEN", "0123456789abcdef"), List.of());
        return new RoundScheduler(config, first -> {
        }, () -> 30_000L, new Backoff(30_000, 300_000, fixed(0.5)), 300_000L);
    }

    @Test
    @DisplayName("5xx 使用指数退避序列")
    void retryableUsesExponentialBackoff() {
        RoundScheduler scheduler = scheduler();
        assertEquals(30_000, scheduler.delayAfterFailure(
                new InternalApiException(Reason.HTTP_5XX, 503, "busy", null)));
    }

    @Test
    @DisplayName("连接失败同样走指数退避")
    void connectUsesExponentialBackoff() {
        RoundScheduler scheduler = scheduler();
        assertEquals(30_000, scheduler.delayAfterFailure(
                new InternalApiException(Reason.CONNECT, 0, "refused", null)));
    }

    @Test
    @DisplayName("401 固定 5 分钟，不做指数退避")
    void unauthorizedUsesFixedDelay() {
        RoundScheduler scheduler = scheduler();
        assertEquals(300_000, scheduler.delayAfterFailure(
                new InternalApiException(Reason.HTTP_401, 403, "forbidden", null)));
    }

    @Test
    @DisplayName("400 同样固定 5 分钟")
    void badRequestUsesFixedDelay() {
        RoundScheduler scheduler = scheduler();
        assertEquals(300_000, scheduler.delayAfterFailure(
                new InternalApiException(Reason.HTTP_4XX, 400, "bad", null)));
    }

    @Test
    @DisplayName("非预期异常也退避，不让进程退出")
    void unexpectedErrorBacksOff() {
        RoundScheduler scheduler = scheduler();
        assertEquals(30_000, scheduler.delayAfterFailure(new IllegalStateException("boom")));
    }
}
