package cn.edu.stu.seatkeeper.guardian.round;

import cn.edu.stu.seatkeeper.guardian.log.EventLog;
import cn.edu.stu.seatkeeper.guardian.metrics.RoundMetrics;
import cn.edu.stu.seatkeeper.guardian.scheduling.RoundScheduler;
import java.util.logging.Logger;

/**
 * 调度器的一轮动作：跑一次巡检、更新指标、打一行汇总日志。
 *
 * <p>异常不在这里吞掉：调度器需要看到异常才能决定退避，日志里的 {@code failure_streak} 也由调度器维护。
 */
public final class GuardianTick implements RoundScheduler.Tick {

    private static final Logger LOGGER = Logger.getLogger("guardian");

    private final RoundRunner runner;
    private final RoundMetrics metrics;

    /**
     * @param runner 巡检执行器
     * @param metrics 指标
     */
    public GuardianTick(RoundRunner runner, RoundMetrics metrics) {
        this.runner = runner;
        this.metrics = metrics;
    }

    @Override
    public void run(boolean firstTick) {
        long startedAt = System.currentTimeMillis();
        RoundRunner.Outcome outcome = runner.run(firstTick);
        long lag = metrics.lagSeconds(startedAt);
        metrics.recordSuccess(startedAt);
        EventLog.info(LOGGER, "round",
                "round", metrics.roundNo(),
                "expire_processed", outcome.expire().processed(),
                "expire_skipped", outcome.expire().skipped(),
                "expire_failed", outcome.expire().failed(),
                "complete_processed", outcome.complete().processed(),
                "complete_skipped", outcome.complete().skipped(),
                "complete_failed", outcome.complete().failed(),
                "rounds", outcome.expireRounds() + outcome.completeRounds(),
                "duration_ms", outcome.durationMillis(),
                "failure_streak", 0,
                "expiry_lag_seconds", lag);
        if (outcome.catchup() && outcome.expireRounds() + outcome.completeRounds() > 2) {
            EventLog.info(LOGGER, "catchup",
                    "expire_processed", outcome.expire().processed(),
                    "complete_processed", outcome.complete().processed(),
                    "rounds", outcome.expireRounds() + outcome.completeRounds());
        }
    }
}
