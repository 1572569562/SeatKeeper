package cn.edu.stu.seatkeeper.gateway.poll;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionState;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationPage;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationSource;
import cn.edu.stu.seatkeeper.gateway.upstream.UpstreamException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 2 秒轮询器：把内部接口里的新通知搬进各在线会话的收件箱。
 *
 * <p>算法与设计 §5 一致，三个要点：
 * <ol>
 *   <li>起点用该用户所有会话的**最小游标**（{@code minCursor}），不是最大——否则落后的会话永久漏消息；</li>
 *   <li>单 tick 单用户最多 {@code maxRounds} 轮、每轮 {@code pageSize} 条，防一个用户饿死别人；</li>
 *   <li>投递成功才推进游标；空页不推进；上游失败只记日志、下个 tick 重试（不推进就不会漏）。</li>
 * </ol>
 */
@Component
public class NotificationPoller {

    private static final Logger log = LoggerFactory.getLogger(NotificationPoller.class);

    private final SessionStore store;
    private final NotificationSource source;
    private final GatewayProperties properties;
    private final Clock clock;

    /**
     * @param store 会话存储
     * @param source 通知数据源（W4 为内部接口 HTTP 客户端）
     * @param properties 网关配置
     * @param clock 时钟
     */
    public NotificationPoller(SessionStore store, NotificationSource source,
                              GatewayProperties properties, Clock clock) {
        this.store = store;
        this.source = source;
        this.properties = properties;
        this.clock = clock;
    }

    /** 定时入口：遍历所有有会话的用户，单个用户失败不影响其他用户。 */
    @Scheduled(fixedDelayString = "${gateway.poll.interval-ms:2000}",
               initialDelayString = "${gateway.poll.initial-delay-ms:1000}")
    public void tick() {
        for (Long userId : store.userIds()) {
            try {
                pollUser(userId);
            } catch (UpstreamException e) {
                log.warn("poll_upstream_failed userId={} code={} message={}",
                    userId, e.code(), e.getMessage());
            } catch (RuntimeException e) {
                log.error("poll_failed userId={}", userId, e);
            }
        }
    }

    /**
     * 拉取并投递单个用户的通知。
     *
     * @param userId 用户标识
     */
    void pollUser(long userId) {
        List<GatewaySession> sessions = store.sessionsOf(userId);
        if (sessions.isEmpty()) {
            return;
        }
        long cursor = sessions.stream()
            .mapToLong(GatewaySession::getLastDeliveredId)
            .min()
            .orElse(0L);
        int pageSize = properties.getPoll().getPageSize();
        for (int round = 0; round < properties.getPoll().getMaxRounds(); round++) {
            NotificationPage page = source.fetch(userId, cursor, pageSize);
            if (page.items().isEmpty()) {
                return;
            }
            Instant now = Instant.now(clock);
            for (GatewaySession session : sessions) {
                if (session.getState() == SessionState.CLOSED) {
                    continue;
                }
                int accepted = session.offer(page.items(), now);
                if (accepted < page.items().size() && session.isOverflow()) {
                    log.warn("session_overflow sessionId={} userId={} inboxSize={} cursor={}",
                        session.getSessionId(), userId, session.getInboxSize(),
                        session.getLastDeliveredId());
                }
            }
            if (page.lastId() <= cursor) {
                // 服务端没前进（协议异常或空页），再拉也是同一批，直接结束本 tick。
                return;
            }
            cursor = page.lastId();
            if (!page.hasMore()) {
                return;
            }
        }
    }
}
