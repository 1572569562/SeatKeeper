package cn.edu.stu.seatkeeper.gateway.upstream;

import java.util.List;

/**
 * 内部接口返回的一页通知。
 *
 * <p>{@code lastId} 是本次返回的最大 id，作为下一轮的 {@code afterId}；
 * 无数据时服务端原样返回入参（设计 §3 推进原则 3）。
 *
 * @param items 本页通知，按 id 升序
 * @param lastId 本页最大 id
 * @param hasMore 服务端是否还有更多
 */
public record NotificationPage(List<NotificationItem> items, long lastId, boolean hasMore) {

    /**
     * @param items 通知列表
     * @param lastId 本页最大 id
     * @param hasMore 是否还有更多
     * @return 规范化后的分页对象，{@code items} 不会被置空
     */
    public static NotificationPage of(List<NotificationItem> items, long lastId, boolean hasMore) {
        return new NotificationPage(items == null ? List.of() : List.copyOf(items), lastId, hasMore);
    }
}
