package cn.edu.stu.seatkeeper.guardian.retry;

import java.util.Random;

/**
 * 指数退避：30 秒起步、翻倍、封顶 5 分钟，并加 ±20% 抖动。
 *
 * <p>抖动的作用是避免多个守护节点（或重启后）在同一秒一起重试。
 * 401/403 这类部署错误不走这里，而是固定 5 分钟重试，避免指数退避把恢复时间拖到几分钟以上。
 */
public final class Backoff {

    /** 默认起步间隔：30 秒（手册 W5）。 */
    public static final long DEFAULT_INITIAL_MILLIS = 30_000L;
    /** 默认封顶：5 分钟（手册 W5）。 */
    public static final long DEFAULT_MAX_MILLIS = 300_000L;
    /** 固定重试间隔：配置错误时使用。 */
    public static final long CONFIGURATION_RETRY_MILLIS = 300_000L;

    private final long initialMillis;
    private final long maxMillis;
    private final Random random;

    /**
     * 使用默认起步与封顶。
     */
    public Backoff() {
        // 默认不抖动：工作单要求退避序列严格为 30/60/120/240/300 秒；需要抖动时显式传入 Random。
        this(DEFAULT_INITIAL_MILLIS, DEFAULT_MAX_MILLIS, null);
    }

    /**
     * @param initialMillis 首次退避毫秒
     * @param maxMillis 封顶毫秒
     * @param random 抖动来源，单测可注入固定值
     */
    public Backoff(long initialMillis, long maxMillis, Random random) {
        if (initialMillis <= 0 || maxMillis < initialMillis) {
            throw new IllegalArgumentException("退避参数非法：initial=" + initialMillis + " max=" + maxMillis);
        }
        this.initialMillis = initialMillis;
        this.maxMillis = maxMillis;
        this.random = random;
    }

    /**
     * 第 n 次连续失败后的等待时间：{@code min(cap, initial × 2^(n-1)) × (0.8—1.2)}。
     *
     * @param failureStreak 连续失败次数，从 1 开始
     * @return 毫秒数
     */
    public long delayFor(int failureStreak) {
        int streak = Math.max(1, failureStreak);
        int exponent = Math.min(streak - 1, 10);
        long base = Math.min(maxMillis, initialMillis * (1L << exponent));
        double factor = random == null ? 1.0 : 0.8 + 0.4 * random.nextDouble();
        long jittered = Math.round(base * factor);
        return Math.min(maxMillis, Math.max(1L, jittered));
    }

    /**
     * @return 配置错误时的固定重试间隔
     */
    public long configurationRetryMillis() {
        return CONFIGURATION_RETRY_MILLIS;
    }
}
