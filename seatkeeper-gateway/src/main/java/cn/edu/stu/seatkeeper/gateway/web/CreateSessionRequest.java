package cn.edu.stu.seatkeeper.gateway.web;

/**
 * 建会话请求。
 *
 * <p>W4 的临时鉴权形态：客户端自报 {@code userId}（设计 D2 的落地折中，已在
 * {@code docs/design/2026-11-17-member6-gateway-session-cursor.md} 记录）。
 * 字段保持不变，W5 改成“网关凭 token 向 service 换取 userId”时客户端无需改动。
 *
 * <p>W5 增加可选 {@code afterId}：客户端带上本地持久化的“最后确认 id”，
 * 重建会话时网关从断点续拉，而不是从 0 重放全量（设计 D6，见
 * {@code docs/网关客户端接入.md}）。**只增不减**：比网关当前游标小的值被忽略。
 *
 * @param userId 用户标识
 * @param clientId 客户端设备标识，同设备重连复用会话
 * @param afterId 客户端已确认的最大通知 id，可为 {@code null}（等价于 0，从头拉）
 */
public record CreateSessionRequest(long userId, String clientId, Long afterId) {
}
