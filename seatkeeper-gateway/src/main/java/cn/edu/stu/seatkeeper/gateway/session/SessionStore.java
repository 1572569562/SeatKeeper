package cn.edu.stu.seatkeeper.gateway.session;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 会话存储。
 *
 * <p>两层 {@code ConcurrentHashMap}：`userId → (sessionId → Session)`，外层是为了**按用户聚合拉取**
 * ——服务端内部接口以 userId 为维度（设计 §2）。
 *
 * <p>三条生命周期规则（设计 §2、§6 E1/E5）：
 * <ul>
 *   <li>同 {@code clientId} 重连复用旧会话，避免客户端重连一次就多占一个槽；</li>
 *   <li>同用户第 4 个会话踢掉**最久未活跃**的，被踢的记在 {@code evicted} 里，旧客户端下次请求得到 410；</li>
 *   <li>POLL 会话 5 分钟无请求回收（{@link #cleanupExpired()} 定时跑）。</li>
 * </ul>
 */
@Component
public class SessionStore {

    private static final Logger log = LoggerFactory.getLogger(SessionStore.class);

    private final Map<Long, ConcurrentHashMap<String, GatewaySession>> byUser = new ConcurrentHashMap<>();
    private final Map<String, GatewaySession> byId = new ConcurrentHashMap<>();
    /** 被踢会话 → 被踢时刻，保留一段时间用于回 410 SESSION_EVICTED。 */
    private final Map<String, Instant> evicted = new ConcurrentHashMap<>();

    private final GatewayProperties properties;
    private final Clock clock;

    /**
     * @param properties 网关配置（容量、TTL、同用户上限）
     * @param clock 时钟
     */
    public SessionStore(GatewayProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 创建或复用会话（从 0 开始拉取）。
     *
     * @param userId 用户标识
     * @param clientId 客户端设备标识
     * @return 新会话与被踢掉的旧会话（没有则为 {@code null}）
     */
    public Created create(long userId, String clientId) {
        return create(userId, clientId, null);
    }

    /**
     * 创建或复用会话，并接受客户端自报的续点。
     *
     * <p>续点规则见 {@link GatewaySession#resumeFrom}：只增不减。复用同一 {@code clientId} 的会话时
     * 取两者较大值；新建会话时直接以 {@code afterId} 为起点。这样网关重启、会话过期、
     * 被第 4 个会话挤掉之后，客户端只要带上本地游标就能续上，不会从 0 重放历史。
     *
     * @param userId 用户标识
     * @param clientId 客户端设备标识
     * @param afterId 客户端已确认的最大通知 id，{@code null} 表示从头拉
     * @return 新会话与被踢掉的旧会话（没有则为 {@code null}）
     */
    public Created create(long userId, String clientId, Long afterId) {
        return create(userId, clientId, afterId, Transport.POLL);
    }

    /**
     * 创建或复用会话，并指定投递通道（W6 WebSocket 用 {@link Transport#WS}）。
     *
     * <p>{@code afterId} 的语义按通道不同：POLL 走 {@link GatewaySession#resumeFrom}（只增不减，
     * 由收件箱回放）；WS 由调用方在建连后按需 {@link GatewaySession#rewindCursor} 回退游标。
     * 这里只负责把初始游标设成客户端断点，保证新会话不会从 0 重放。
     *
     * @param userId 用户标识
     * @param clientId 客户端设备标识
     * @param afterId 客户端已确认的最大通知 id，{@code null} 表示从头拉
     * @param transport 投递通道
     * @return 新会话与被踢掉的旧会话（没有则为 {@code null}）
     */
    public Created create(long userId, String clientId, Long afterId, Transport transport) {
        long resume = afterId == null ? 0L : Math.max(0L, afterId);
        Instant now = Instant.now(clock);
        ConcurrentHashMap<String, GatewaySession> sessions =
            byUser.computeIfAbsent(userId, key -> new ConcurrentHashMap<>());
        synchronized (sessions) {
            for (GatewaySession existing : sessions.values()) {
                if (existing.getState() != SessionState.CLOSED && existing.getClientId().equals(clientId)) {
                    long previous = existing.getLastDeliveredId();
                    boolean advanced = existing.resumeFrom(resume, now);
                    if (advanced) {
                        if (resume > previous) {
                            // 客户端声称的断点超过网关已投递位置：可能换过会话/走过补拉接口，告警便于排查。
                            log.warn("session_resumed_ahead sessionId={} userId={} clientId={} previous={} afterId={}",
                                existing.getSessionId(), userId, clientId, previous, resume);
                        } else {
                            log.info("session_resumed sessionId={} userId={} clientId={} afterId={}",
                                existing.getSessionId(), userId, clientId, resume);
                        }
                    }
                    return new Created(existing, null);
                }
            }
            GatewaySession evictedSession = null;
            if (sessions.size() >= properties.getSession().getMaxPerUser()) {
                evictedSession = sessions.values().stream()
                    .min(Comparator.comparing(GatewaySession::getLastActiveAt))
                    .orElse(null);
                if (evictedSession != null) {
                    remove(evictedSession);
                    evicted.put(evictedSession.getSessionId(), now);
                    log.info("session_evicted sessionId={} userId={} clientId={}",
                        evictedSession.getSessionId(), userId, evictedSession.getClientId());
                }
            }
            GatewaySession session = new GatewaySession(UUID.randomUUID().toString(), userId, clientId,
                transport, properties.getSession().getInboxCapacity(), now);
            if (resume > 0) {
                session.resumeFrom(resume, now);
                log.info("session_created_resumed sessionId={} userId={} clientId={} afterId={} transport={}",
                    session.getSessionId(), userId, clientId, resume, transport);
            } else {
                log.info("session_created sessionId={} userId={} clientId={} transport={}",
                    session.getSessionId(), userId, clientId, transport);
            }
            sessions.put(session.getSessionId(), session);
            byId.put(session.getSessionId(), session);
            return new Created(session, evictedSession);
        }
    }

    /**
     * @param sessionId 会话标识
     * @return 会话，不存在返回 {@code null}
     */
    public GatewaySession find(String sessionId) {
        return byId.get(sessionId);
    }

    /**
     * @param sessionId 会话标识
     * @return 是否被“第 4 个会话”踢掉（用于回 410 而不是 404）
     */
    public boolean isEvicted(String sessionId) {
        pruneEvicted();
        return evicted.containsKey(sessionId);
    }

    /** @return 当前仍有会话的用户 id */
    public List<Long> userIds() {
        List<Long> result = new ArrayList<>(byUser.size());
        for (Map.Entry<Long, ConcurrentHashMap<String, GatewaySession>> entry : byUser.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                result.add(entry.getKey());
            }
        }
        return result;
    }

    /**
     * @param userId 用户标识
     * @return 该用户所有未关闭的会话（快照）
     */
    public List<GatewaySession> sessionsOf(long userId) {
        ConcurrentHashMap<String, GatewaySession> sessions = byUser.get(userId);
        if (sessions == null) {
            return List.of();
        }
        List<GatewaySession> result = new ArrayList<>(sessions.size());
        for (GatewaySession session : sessions.values()) {
            if (session.getState() != SessionState.CLOSED) {
                result.add(session);
            }
        }
        return result;
    }

    /**
     * 主动关闭会话。
     *
     * @param sessionId 会话标识
     * @return 是否确实关闭了一个存在的会话
     */
    public boolean close(String sessionId) {
        GatewaySession session = byId.get(sessionId);
        if (session == null) {
            return false;
        }
        remove(session);
        return true;
    }

    /**
     * 回收超时会话与被踢记录，每 30 秒一次。
     *
     * <p>TTL 按通道取：POLL 会话 {@code gateway.session.ttl-seconds}（默认 300 秒，靠客户端轮询
     * 续命）；WS 会话 {@code gateway.ws.ttl-seconds}（默认 90 秒，断线宽限，心跳判死另算）。
     */
    @Scheduled(fixedDelay = 30_000L, initialDelay = 30_000L)
    public void cleanupExpired() {
        Instant now = Instant.now(clock);
        for (Map.Entry<String, GatewaySession> entry : byId.entrySet()) {
            GatewaySession session = entry.getValue();
            if (session.getState() == SessionState.CLOSED) {
                continue;
            }
            long ttlSeconds = session.getTransport() == Transport.WS
                ? properties.getWs().getTtlSeconds()
                : properties.getSession().getTtlSeconds();
            if (session.getLastActiveAt().plusSeconds(ttlSeconds).isBefore(now)) {
                remove(session);
                log.info("session_expired sessionId={} userId={} transport={} lastActiveAt={}",
                    session.getSessionId(), session.getUserId(), session.getTransport(),
                    session.getLastActiveAt());
            }
        }
        pruneEvicted();
    }

    /**
     * @param session 会话
     */
    private void remove(GatewaySession session) {
        session.close();
        byId.remove(session.getSessionId());
        ConcurrentHashMap<String, GatewaySession> sessions = byUser.get(session.getUserId());
        if (sessions != null) {
            sessions.remove(session.getSessionId());
        }
    }

    /** 清理过期的“被踢”记录。 */
    private void pruneEvicted() {
        Instant limit = Instant.now(clock)
            .minusSeconds(properties.getSession().getEvictedRetentionSeconds());
        evicted.entrySet().removeIf(entry -> entry.getValue().isBefore(limit));
    }

    /**
     * 创建结果。
     *
     * @param session 当前可用会话
     * @param evicted 本次被踢掉的旧会话，没有则为 {@code null}
     */
    public record Created(GatewaySession session, GatewaySession evicted) {
    }
}
