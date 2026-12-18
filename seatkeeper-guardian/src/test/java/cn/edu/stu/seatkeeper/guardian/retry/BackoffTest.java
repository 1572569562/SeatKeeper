package cn.edu.stu.seatkeeper.guardian.retry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 退避序列的单元测试：注入固定随机数，先验证纯指数，再验证抖动边界。
 */
class BackoffTest {

    /** 固定返回中值 0.5，抖動因子为 1.0。 */
    private static Random fixed(double value) {
        return new Random() {
            @Override
            public double nextDouble() {
                return value;
            }
        };
    }

    @Test
    @DisplayName("无抖动时序列为 30/60/120/240/300 秒并封顶")
    void followsExponentialSequence() {
        Backoff backoff = new Backoff(30_000, 300_000, fixed(0.5));
        assertEquals(30_000, backoff.delayFor(1));
        assertEquals(60_000, backoff.delayFor(2));
        assertEquals(120_000, backoff.delayFor(3));
        assertEquals(240_000, backoff.delayFor(4));
        assertEquals(300_000, backoff.delayFor(5));
        assertEquals(300_000, backoff.delayFor(6));
        assertEquals(300_000, backoff.delayFor(100));
    }

    @Test
    @DisplayName("抖动落在基准的 80%—120% 之间")
    void jittersWithinTwentyPercent() {
        assertEquals(24_000, new Backoff(30_000, 300_000, fixed(0.0)).delayFor(1));
        assertEquals(36_000, new Backoff(30_000, 300_000, fixed(1.0)).delayFor(1));
        assertEquals(48_000, new Backoff(30_000, 300_000, fixed(0.0)).delayFor(2));
    }

    @Test
    @DisplayName("抖动后也不超过封顶")
    void neverExceedsCap() {
        Backoff backoff = new Backoff(30_000, 300_000, fixed(1.0));
        for (int streak = 1; streak <= 20; streak++) {
            assertTrue(backoff.delayFor(streak) <= 300_000, "第 " + streak + " 次超过封顶");
        }
    }

    @Test
    @DisplayName("失败次数为 0 或负数时按第一次处理")
    void clampsStreak() {
        Backoff backoff = new Backoff(30_000, 300_000, fixed(0.5));
        assertEquals(30_000, backoff.delayFor(0));
        assertEquals(30_000, backoff.delayFor(-5));
    }

    @Test
    @DisplayName("配置错误固定 5 分钟重试")
    void configurationDelayIsFixed() {
        assertTrue(new Backoff().configurationRetryMillis() == 300_000L);
    }
}
