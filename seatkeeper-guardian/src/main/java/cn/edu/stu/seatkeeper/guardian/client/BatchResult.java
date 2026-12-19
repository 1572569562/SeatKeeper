package cn.edu.stu.seatkeeper.guardian.client;

/**
 * 一批预约的处理结果，与服务端 {@code BatchResultVO} 字段一一对应。
 *
 * @param processed 成功推进状态的数量
 * @param skipped 因版本冲突或状态已变而跳过的数量
 * @param failed 单条处理异常的数量（下一轮会被重新扫描）
 */
public record BatchResult(int processed, int skipped, int failed) {

    /**
     * @return 本批扫到的总条数；服务端按 limit 截断，等于 limit 时说明可能还有剩余
     */
    public int total() {
        return processed + skipped + failed;
    }
}
