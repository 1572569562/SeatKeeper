package cn.edu.stu.seatkeeper.gateway.web;

import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import java.util.List;

/**
 * 客户端拉取结果。
 *
 * <p>字段名与团队契约的 {@code NotificationPage} 对齐（items/lastId/hasMore），
 * 额外带 {@code overflow} 提示“收件箱满了、可能有积压”，客户端可选择提示用户或放慢节奏。
 *
 * @param items 本次可消费的通知（按 id 升序）
 * @param lastId 本次返回的最大 id，作为下次 {@code afterId}；无数据时原样返回入参
 * @param hasMore 收件箱里是否还有更多
 * @param overflow 收件箱是否曾经溢出
 */
public record NotificationPageView(List<NotificationItem> items, long lastId, boolean hasMore,
                                   boolean overflow) {
}
