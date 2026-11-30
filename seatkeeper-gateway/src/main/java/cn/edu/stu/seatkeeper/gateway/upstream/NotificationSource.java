package cn.edu.stu.seatkeeper.gateway.upstream;

/**
 * 通知数据源。
 *
 * <p>W4 只有 HTTP 实现（内部接口）；抽成接口是为了在单测里替换成假数据，
 * 也为 W6 的 WebSocket 改造留出替换点。
 */
public interface NotificationSource {

    /**
     * 拉取某用户 {@code afterId} 之后的通知。
     *
     * @param userId 用户标识
     * @param afterId 游标（不含）
     * @param limit 本页上限
     * @return 一页通知，{@code items} 按 id 升序
     * @throws UpstreamException 上游不可用、被拒绝或协议错误
     */
    NotificationPage fetch(long userId, long afterId, int limit);
}
