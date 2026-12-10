package cn.edu.stu.seatkeeper.guardian.scheduling;

import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.log.EventLog;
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
    private final AtomicBoolean running = new AtomicBoolean(false);
    private boolean firstTick = true;

    /**
     * @param config 配置，只用于日志
     * @param tick 一轮动作
     */
    public RoundScheduler(GuardianConfig config, Tick tick) {
        this(config, tick, config::intervalMillis);
    }

    /**
     * 可注入延迟的构造器，供单测把间隔缩短到毫秒级。
     *
     * @param config 配置
     * @param tick 一轮动作
     * @param delayMillis 两次调度之间的延迟
     */
    RoundScheduler(GuardianConfig config, Tick tick, LongSupplier delayMillis) {
        this.tick = tick;
        this.delayMillis = delayMillis;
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
        try {
            tick.run(current);
        } catch (RuntimeException error) {
            // 退避策略在 S7 接管；此处先保证线程存活并留下可定位的日志。
            EventLog.error(LOGGER, "tick_failed", error,
                    "error_class", error.getClass().getSimpleName());
        } finally {
            scheduleNext(delayMillis.getAsLong());
        }
    }
}
