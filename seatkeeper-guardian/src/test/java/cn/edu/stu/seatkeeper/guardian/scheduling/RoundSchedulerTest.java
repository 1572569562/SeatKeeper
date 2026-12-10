package cn.edu.stu.seatkeeper.guardian.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.retry.Backoff;
import java.util.Random;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 调度器的单元测试：会真实起线程，但间隔缩短到 50 毫秒。
 */
class RoundSchedulerTest {

    private static GuardianConfig config() {
        return GuardianConfig.load(Map.of("INTERNAL_TOKEN", "0123456789abcdef"), List.of());
    }

    @Test
    @DisplayName("按间隔持续执行，且第一轮带 firstTick 标记")
    void repeatsWithFirstTick() throws Exception {
        CountDownLatch three = new CountDownLatch(3);
        AtomicInteger firstCount = new AtomicInteger();
        RoundScheduler scheduler = new RoundScheduler(config(), first -> {
            if (first) {
                firstCount.incrementAndGet();
            }
            three.countDown();
        }, () -> 50L);
        scheduler.start();
        try {
            assertTrue(three.await(2, TimeUnit.SECONDS), "2 秒内应至少跑 3 轮");
        } finally {
            scheduler.stop();
        }
        assertEquals(1, firstCount.get(), "firstTick 只应在第一轮为真");
    }

    @Test
    @DisplayName("单轮抛异常不会杀死调度线程")
    void survivesTickFailure() throws Exception {
        AtomicInteger count = new AtomicInteger();
        CountDownLatch after = new CountDownLatch(3);
        RoundScheduler scheduler = new RoundScheduler(config(), first -> {
            if (count.incrementAndGet() <= 1) {
                throw new IllegalStateException("模拟服务不可用");
            }
            after.countDown();
        }, () -> 30L, new Backoff(30, 60, new Random()), 30L);
        scheduler.start();
        try {
            assertTrue(after.await(2, TimeUnit.SECONDS), "异常后仍应继续调度");
        } finally {
            scheduler.stop();
        }
    }

    @Test
    @DisplayName("停止后不再产生新轮次，且 2 秒内退出")
    void stopsCleanly() throws Exception {
        CountDownLatch two = new CountDownLatch(2);
        RoundScheduler scheduler = new RoundScheduler(config(), first -> two.countDown(), () -> 30L);
        scheduler.start();
        assertTrue(two.await(2, TimeUnit.SECONDS));
        long begin = System.nanoTime();
        assertTrue(scheduler.stop());
        long elapsedMs = (System.nanoTime() - begin) / 1_000_000;
        assertTrue(elapsedMs < 2000, "停止耗时 " + elapsedMs + "ms");
        assertFalse(scheduler.isRunning());
    }

    @Test
    @DisplayName("轮次不重叠：同一时刻只有一个线程在执行")
    void neverRunsConcurrently() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        CountDownLatch five = new CountDownLatch(5);
        RoundScheduler scheduler = new RoundScheduler(config(), first -> {
            int now = active.incrementAndGet();
            maxActive.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(20);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
                five.countDown();
            }
        }, () -> 10L);
        scheduler.start();
        try {
            assertTrue(five.await(3, TimeUnit.SECONDS));
        } finally {
            scheduler.stop();
        }
        assertEquals(1, maxActive.get(), "最多只允许一个轮次同时执行");
    }
}
