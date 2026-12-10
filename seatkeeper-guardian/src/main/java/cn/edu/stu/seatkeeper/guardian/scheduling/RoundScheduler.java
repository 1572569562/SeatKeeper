package cn.edu.stu.seatkeeper.guardian.scheduling;

import cn.edu.stu.seatkeeper.guardian.client.InternalApiException;
import cn.edu.stu.seatkeeper.guardian.client.Reason;
import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.log.EventLog;
import cn.edu.stu.seatkeeper.guardian.retry.Backoff;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * 巡检调度器：单线程、固定延迟、每轮结束才安排下一轮。
 *
 * <p>刻意不用 {@code scheduleAtFixedRate}：上一轮如果因为网络慢拖长，定时器会堆积补偿，
 * 而守护节点宁可晚 30 秒，也不要并发跑两轮去抢同一批预约。
 *
 * <p>失败后的等待时间由 {@link Backoff} 决定：网络与 5xx 指数退避，令牌/参数错误固定 5 分钟重试。
 */
public final class RoundScheduler {

    private static final Logger LOGGER = Logger.getLogger("guardian");

    /**
     * 一轮要执行的动作。
     */
    @FunctionalInterface
    public interface Tick {
        /**
         * @param firstTick 是否进程启动后的第一轮（用于补跑更多批次）
         */
        void run(boolean firstTick);
    }

    private final ScheduledExecutorService executor;
    private final Tick tick;
    private final LongSupplier delayMillis;
    private final Backoff backoff;
    private final long configurationRetryMillis;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private boolean firstTick = true;
    private int failureStreak;

    /**
     * @param config 配置
     * @param tick 一轮动作
     */
    public RoundScheduler(GuardianConfig config, Tick tick) {
        this(config, tick, config::intervalMillis, new Backoff(), Backoff.CONFIGURATION_RETRY_MILLIS);
    }

    /**
     * 可注入延迟的构造器，供单测把间隔缩短到毫秒级。
     *
     * @param config 配置
     * @param tick 一轮动作
     * @param delayMillis 正常间隔
     */
    RoundScheduler(GuardianConfig config, Tick tick, LongSupplier delayMillis) {
        this(config, tick, delayMillis, new Backoff(), Backoff.CONFIGURATION_RETRY_MILLIS);
    }

    /**
     * @param config 配置
     * @param tick 一轮动作
     * @param delayMillis 正常间隔
     * @param backoff 退避策略
     * @param configurationRetryMillis 配置错误时的固定重试间隔
     */
    RoundScheduler(GuardianConfig config, Tick tick, LongSupplier delayMillis,
                   Backoff backoff, long configurationRetryMillis) {
        this.tick = tick;
        this.delayMillis = delayMillis;
        this.backoff = backoff;
        this.configurationRetryMillis = configurationRetryMillis;
        this.executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "guardian-scheduler");
            thread.setDaemon(true);
            return thread;
        });
        EventLog.info(LOGGER, "scheduler_ready", "interval_ms", config.intervalMillis());
    }

    /**
     * 启动调度：立即跑第一轮，之后按延迟续排。
     */
    public void start() {
        running.set(true);
        scheduleNext(0L);
    }

    /**
     * 停止调度并等待在途一轮收尾。
     *
     * @return 是否在 2 秒内退出
     */
    public boolean stop() {
        running.set(false);
        executor.shutdownNow();
        try {
            return executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * @return 是否仍在运行
     */
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 计算失败后的等待时间；抽成包内方法便于单测直接断言。
     *
     * @param error 本轮抛出的异常
     * @return 毫秒数
     */
    long delayAfterFailure(RuntimeException error) {
        if (error instanceof InternalApiException apiError && !apiError.reason().retryable()) {
            return configurationRetryMillis;
        }
        return backoff.delayFor(failureStreak);
    }

    /**
     * @param delay 延迟毫秒
     */
    private void scheduleNext(long delay) {
        if (!running.get()) {
            return;
        }
        executor.schedule(this::runOnce, delay, TimeUnit.MILLISECONDS);
    }

    /**
     * 执行一轮；任何异常都必须在这里消化，否则调度线程会静默死亡。
     */
    private void runOnce() {
        boolean current = firstTick;
        firstTick = false;
        long next = delayMillis.getAsLong();
        try {
            tick.run(current);
            if (failureStreak > 0) {
                EventLog.info(LOGGER, "recovered", "failure_streak", failureStreak);
            }
            failureStreak = 0;
            next = delayMillis.getAsLong();
        } catch (RuntimeException error) {
            failureStreak++;
            next = delayAfterFailure(error);
            logFailure(error, next);
        } finally {
            scheduleNext(next);
        }
    }

    /**
     * @param error 失败原因
     * @param next 下次等待毫秒
     */
    private void logFailure(RuntimeException error, long next) {
        if (error instanceof InternalApiException apiError) {
            Reason reason = apiError.reason();
            if (reason == Reason.HTTP_401 || reason == Reason.HTTP_4XX) {
                EventLog.error(LOGGER, reason == Reason.HTTP_401 ? "auth_failed" : "config_error", error,
                        "hint", "检查 INTERNAL_TOKEN 与服务地址",
                        "next_ms", next,
                        "failure_streak", failureStreak,
                        "status", apiError.status());
                return;
            }
            EventLog.warn(LOGGER, "backoff", "reason", reason.name(),
                    "next_ms", next,
                    "failure_streak", failureStreak,
                    "status", apiError.status());
            return;
        }
        EventLog.error(LOGGER, "backoff", error,
                "reason", "UNEXPECTED",
                "next_ms", next,
                "failure_streak", failureStreak);
    }
}
