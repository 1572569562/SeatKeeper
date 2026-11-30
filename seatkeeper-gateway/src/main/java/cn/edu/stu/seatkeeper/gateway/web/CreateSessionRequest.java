package cn.edu.stu.seatkeeper.gateway.web;

/**
 * 建会话请求。
 *
 * <p>W4 的临时鉴权形态：客户端自报 {@code userId}（设计 D2 的落地折中，已在
 * {@code docs/design/2026-11-17-member6-gateway-session-cursor.md} 记录）。
 * 字段保持不变，W5 改成“网关凭 token 向 service 换取 userId”时客户端无需改动。
 *
 * @param userId 用户标识
 * @param clientId 客户端设备标识，同设备重连复用会话
 */
public record CreateSessionRequest(long userId, String clientId) {
}
