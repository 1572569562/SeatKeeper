package cn.edu.stu.seatkeeper.gateway.web;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import java.time.Duration;
import java.time.Instant;

/**
 * 会话视图（建会话与查状态共用）。
 *
 * @param sessionId 会话标识
 * @param userId 用户标识
 * @param clientId 客户端设备标识
 * @param transport POLL / WS
 * @param lastDeliveredId 网关已投递到的最大 id
 * @param inboxSize 收件箱条数
 * @param overflow 是否曾溢出
 * @param state NEW / ACTIVE / CLOSED
 * @param expiresAt 按最近活跃 + TTL 估算的过期时刻
 */
public record SessionView(String sessionId, long userId, String clientId, String transport,
                          long lastDeliveredId, int inboxSize, boolean overflow, String state,
                          Instant expiresAt) {

    /**
     * @param session 会话
     * @param properties 网关配置（取 TTL）
     * @return 视图
     */
    public static SessionView of(GatewaySession session, GatewayProperties properties) {
        Instant expiresAt = session.getLastActiveAt()
            .plus(Duration.ofSeconds(properties.getSession().getTtlSeconds()));
        return new SessionView(session.getSessionId(), session.getUserId(), session.getClientId(),
            session.getTransport().name(), session.getLastDeliveredId(), session.getInboxSize(),
            session.isOverflow(), session.getState().name(), expiresAt);
    }
}
