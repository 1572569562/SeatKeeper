package cn.edu.stu.seatkeeper.gateway.ws;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;

/**
 * WS 推送器（设计 §4 原则 1：**投递成功才推进游标**）。
 *
 * <p>与轮询通道的区别：轮询把通知放进收件箱（客户端自己来取，落后也无所谓）；
 * WS 直接写到连接上，所以"发出去"才算投递。发送失败时游标不动，下一轮从原游标重来，
 * 客户端按 id 去重即可（at-least-once）。
 */
@Component
public class WsPusher {

    private static final Logger log = LoggerFactory.getLogger(WsPusher.class);

    private final WsConnectionRegistry registry;
    private final WsFrames frames;
    private final SessionStore store;
    private final GatewayProperties properties;
    private final Clock clock;

    /**
     * @param registry 在线连接表
     * @param frames 帧构造器
     * @param store 会话存储（发送失败回收会话时用）
     * @param properties 网关配置
     * @param clock 时钟
     */
    public WsPusher(WsConnectionRegistry registry, WsFrames frames, SessionStore store,
                    GatewayProperties properties, Clock clock) {
        this.registry = registry;
        this.frames = frames;
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 把一批通知推给某个 WS 会话。
     *
     * @param session 目标会话
     * @param items 按 id 升序的通知（可包含已投递过的，方法内按游标过滤）
     * @return 是否成功写出（没有新内容也算成功）
     */
    public boolean push(GatewaySession session, List<NotificationItem> items) {
        long cursor = session.getLastDeliveredId();
        List<NotificationItem> fresh = items.stream()
            .filter(item -> item.id() > cursor)
            .toList();
        if (fresh.isEmpty()) {
            return true;
        }
        WsConnection connection = registry.find(session.getSessionId());
        if (connection == null) {
            // 会话还在 90 秒宽限期内但连接已断：不推进游标，等客户端重连后从断点补发。
            return false;
        }
        long lastId = fresh.get(fresh.size() - 1).id();
        String payload = frames.notifications(fresh, lastId, false);
        boolean sent = connection.send(payload, properties.getWs().getSendTimeoutMs());
        if (!sent) {
            if (connection.getFailures() >= properties.getWs().getMaxSendFailures()) {
                log.warn("ws_send_failed_twice_recycle sessionId={} userId={} failures={}",
                    session.getSessionId(), session.getUserId(), connection.getFailures());
                connection.close(new CloseStatus(4500, "SEND_FAILED"));
                store.close(session.getSessionId());
            }
            return false;
        }
        session.resumeFrom(lastId, Instant.now(clock));
        log.debug("ws_pushed sessionId={} userId={} items={} lastId={}",
            session.getSessionId(), session.getUserId(), fresh.size(), lastId);
        return true;
    }

    /**
     * @param session 会话
     * @return 该会话是否还有在线连接
     */
    public boolean isOnline(GatewaySession session) {
        return registry.find(session.getSessionId()) != null;
    }

    /**
     * @param session 会话
     * @return 会话空闲时长
     */
    public Duration idleFor(GatewaySession session) {
        return Duration.between(session.getLastActiveAt(), Instant.now(clock));
    }
}
