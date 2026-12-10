package cn.edu.stu.seatkeeper.guardian.round;

import cn.edu.stu.seatkeeper.guardian.client.BatchClient;
import cn.edu.stu.seatkeeper.guardian.client.BatchResult;
import cn.edu.stu.seatkeeper.guardian.client.InternalApiException;
import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import cn.edu.stu.seatkeeper.guardian.log.EventLog;
import java.util.logging.Logger;

/**
 * 一轮巡检：先释放超时预约，再推进已完成预约；每批都按 processed 判断是否还有剩余。
 *
 * <p>终止条件只看 {@code processed}：{@code skipped}（版本冲突）与 {@code failed}（单条异常）
 * 的预约状态没有变化，下一轮还会被扫到；拿它们判断「没跑完」会让同一轮无限循环。
 */
public final class RoundRunner {

    private static final Logger LOGGER = Logger.getLogger("guardian");

    private final GuardianConfig config;
    private final BatchClient client;

    /**
     * @param config 配置（批量上限与轮次上限）
     * @param client 内部接口客户端
     */
    public RoundRunner(GuardianConfig config, BatchClient client) {
        this.config = config;
        this.client = client;
    }

    /**
     * 执行一轮。传输层失败会向上抛出，由调度器决定退避；业务层失败只累计计数。
     *
     * @param firstTick 是否启动首轮，首轮放宽批次上限用于补跑
     * @return 本轮汇总
     */
    public Outcome run(boolean firstTick) {
        long startedAt = System.currentTimeMillis();
        int maxRounds = firstTick ? config.catchupRounds() : config.maxRounds();
        Drain expire = drain("expire", maxRounds, client::expire);
        Drain complete;
        try {
            complete = drain("complete", maxRounds, client::complete);
        } catch (InternalApiException error) {
            // 过期释放已经成功，完成批处理失败不应吞掉上一半结果：先记录，再向上抛。
            EventLog.warn(LOGGER, "complete_failed", "reason", error.reason().name(),
                    "status", error.status());
            throw error;
        }
        long duration = System.currentTimeMillis() - startedAt;
        if (expire.capped() || complete.capped()) {
            EventLog.warn(LOGGER, "capped", "max_rounds", maxRounds,
                    "expire_rounds", expire.rounds(), "complete_rounds", complete.rounds());
        }
        return new Outcome(expire.result(), complete.result(), expire.rounds(), complete.rounds(),
                duration, firstTick);
    }

    /**
     * 连续拉取，直到本批处理数小于上限或达到本轮上限。
     *
     * @param name 批次名称，仅用于日志与异常信息
     * @param maxRounds 本轮最多几批
     * @param call 单批调用
     * @return 累计结果
     */
    private Drain drain(String name, int maxRounds, BatchCall call) {
        int rounds = 0;
        BatchResult total = new BatchResult(0, 0, 0);
        while (rounds < maxRounds) {
            BatchResult one = call.post(config.batchLimit());
            total = new BatchResult(total.processed() + one.processed(),
                    total.skipped() + one.skipped(),
                    total.failed() + one.failed());
            rounds++;
            if (one.processed() < config.batchLimit()) {
                return new Drain(total, rounds, false);
            }
        }
        return new Drain(total, rounds, rounds >= maxRounds);
    }

    /**
     * 单批调用。
     */
    @FunctionalInterface
    interface BatchCall {
        /**
         * @param limit 批量上限
         * @return 单批结果
         */
        BatchResult post(int limit);
    }

    /**
     * 排水结果。
     *
     * @param result 累计计数
     * @param rounds 实际批次数
     * @param capped 是否因达到轮次上限而停止
     */
    record Drain(BatchResult result, int rounds, boolean capped) {
    }

    /**
     * 一轮的汇总，供日志与指标使用。
     *
     * @param expire 过期释放累计
     * @param complete 正常完成累计
     * @param expireRounds 过期释放实际批次
     * @param completeRounds 正常完成实际批次
     * @param durationMillis 本轮耗时
     * @param catchup 是否启动首轮补跑
     */
    public record Outcome(BatchResult expire, BatchResult complete, int expireRounds,
                          int completeRounds, long durationMillis, boolean catchup) {
    }
}
