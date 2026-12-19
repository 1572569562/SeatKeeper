package cn.edu.stu.seatkeeper.guardian.metrics;

/**
 * 守护节点的轮次指标。
 *
 * <p>{@code expiry_lag_seconds} 的定义是「本轮开始时刻 − 上一轮成功时刻」，衡量的是巡检节奏是否滞后，
 * 不是「预约截止到被处理」的真实延迟——后者需要服务端返回最早截止时间，当前契约没有这个字段，
 * 这里不臆造。首轮没有上一轮，记 0。
 */
public final class RoundMetrics {

    private long lastSuccessAt;
    private long roundNo;

    /**
     * 记录一轮成功：推进轮次与成功时刻。
     *
     * @param roundStartedAt 本轮开始时刻（毫秒）
     */
    public void recordSuccess(long roundStartedAt) {
        this.roundNo++;
        this.lastSuccessAt = roundStartedAt;
    }

    /**
     * @param nowMillis 本轮开始时刻
     * @return 与上一轮成功时刻的间隔秒数；首轮为 0
     */
    public long lagSeconds(long nowMillis) {
        if (lastSuccessAt <= 0) {
            return 0;
        }
        return Math.max(0, (nowMillis - lastSuccessAt) / 1000);
    }

    /**
     * @return 已成功执行的轮次
     */
    public long roundNo() {
        return roundNo;
    }

    /**
     * @return 最近一次成功时刻，未成功过为 0
     */
    public long lastSuccessAt() {
        return lastSuccessAt;
    }
}
