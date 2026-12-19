package cn.edu.stu.seatkeeper.guardian.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 指标计算的单元测试。
 */
class RoundMetricsTest {

    @Test
    @DisplayName("首轮滞后为 0，轮次从 1 开始")
    void firstRoundHasZeroLag() {
        RoundMetrics metrics = new RoundMetrics();
        assertEquals(0, metrics.lagSeconds(1_000));
        metrics.recordSuccess(1_000);
        assertEquals(1, metrics.roundNo());
        assertEquals(1_000, metrics.lastSuccessAt());
    }

    @Test
    @DisplayName("滞后等于本轮开始与上一轮成功的间隔秒数")
    void lagCountsSecondsSinceLastSuccess() {
        RoundMetrics metrics = new RoundMetrics();
        metrics.recordSuccess(10_000);
        assertEquals(30, metrics.lagSeconds(40_000));
    }

    @Test
    @DisplayName("系统时钟回拨时不出现负滞后")
    void neverNegative() {
        RoundMetrics metrics = new RoundMetrics();
        metrics.recordSuccess(50_000);
        assertEquals(0, metrics.lagSeconds(40_000));
    }

    @Test
    @DisplayName("连续成功后滞后回到一个巡检间隔")
    void consecutiveRoundsKeepLagSmall() {
        RoundMetrics metrics = new RoundMetrics();
        long first = 1_000;
        metrics.recordSuccess(first);
        long second = first + 30_000;
        long lag = metrics.lagSeconds(second);
        metrics.recordSuccess(second);
        assertEquals(30, lag);
        assertEquals(2, metrics.roundNo());
        assertTrue(metrics.lastSuccessAt() > first);
    }
}
