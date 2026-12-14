package cn.edu.stu.seatkeeper.gateway.ws;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.session.Transport;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationPage;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationSource;
import cn.edu.stu.seatkeeper.gateway.upstream.UpstreamException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 通知推送 WebSocket 端点 {@code /ws/notifications}（设计 §2、§4，W6 的 A1）。
 *
 * <p>连上后做四件事：
 * <ol>
 *   <li>按握手参数建/复用 WS 会话（同 {@code clientId} 复用，游标取客户端断点）；</li>
 *   <li>回 {@code ready} 帧；</li>
 *   <li>立刻补拉一次积压（断线期间的通知），发完再交给 2 秒轮询器推送；</li>
 *   <li>处理客户端 {@code ack} 与心跳 {@code pong}。</li>
 * </ol>
 *
 * <p>注意：这里**不**把通知放进收件箱——WS 没有"来取"的动作，游标只按发送成功推进，
 * 失败由下一轮重试（at-least-once，客户端按 id 去重）。
 */
@Component
public class NotificationWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(NotificationWebSocketHandler.class);

    private final SessionStore store;
    private final WsConnectionRegistry registry;
    private final WsPusher pusher;
    private final WsFrames frames;
    private final NotificationSource source;
    private final GatewayProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;

    /**
     * @param store 会话存储
     * @param registry 连接表
     * @param pusher 推送器
     * @param frames 帧构造器
     * @param source 通知数据源（建连时补拉积压）
     * @param properties 网关配置
     * @param mapper JSON 解析器（处理客户端帧）
     * @param clock 时钟
     */
    public NotificationWebSocketHandler(SessionStore store, WsConnectionRegistry registry,
                                        WsPusher pusher, WsFrames frames, NotificationSource source,
                                        GatewayProperties properties, ObjectMapper mapper, Clock clock) {
        this.store = store;
        this.registry = registry;
        this.pusher = pusher;
        this.frames = frames;
        this.source = source;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        Map<String, Object> attributes = socket.getAttributes();
        long userId = (Long) attributes.get(WsHandshakeInterceptor.ATTR_USER_ID);
        String clientId = (String) attributes.get(WsHandshakeInterceptor.ATTR_CLIENT_ID);
        Long afterId = (Long) attributes.get(WsHandshakeInterceptor.ATTR_AFTER_ID);

        SessionStore.Created created = store.create(userId, clientId, afterId, Transport.WS);
        GatewaySession session = created.session();
        if (afterId != null && afterId < session.getLastDeliveredId()) {
            // 客户端断点比网关游标旧：WS 没有收件箱可回放，只能把游标退回去重发。
            // 语义是 at-least-once，客户端按 id 去重。
            session.rewindCursor(afterId, Instant.now(clock));
            log.info("ws_cursor_rewind sessionId={} userId={} afterId={} previous={}",
                session.getSessionId(), userId, afterId, created.session().getLastDeliveredId());
        }
        WsConnection connection = new WsConnection(session.getSessionId(), userId, clientId, socket,
            System.currentTimeMillis());
        registry.register(connection);
        log.info("ws_connected sessionId={} userId={} clientId={} afterId={}",
            session.getSessionId(), userId, clientId, session.getLastDeliveredId());
        connection.send(frames.ready(session.getSessionId(), session.getLastDeliveredId()),
            properties.getWs().getSendTimeoutMs());
        backlog(session, connection);
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        WsConnection connection = registry.findBySocket(socket.getId());
        if (connection == null) {
            return;
        }
        JsonNode frame;
        try {
            frame = mapper.readTree(message.getPayload());
        } catch (Exception e) {
            connection.send(frames.error("BAD_FRAME", "帧不是合法 JSON"), properties.getWs().getSendTimeoutMs());
            return;
        }
        String type = frame.path("type").asText("");
        if ("ack".equals(type)) {
            long lastConfirmedId = frame.path("lastConfirmedId").asLong(-1L);
            log.debug("ws_ack sessionId={} lastConfirmedId={}", connection.getSessionId(), lastConfirmedId);
            return;
        }
        if ("pong".equals(type)) {
            connection.pong(System.currentTimeMillis());
            return;
        }
        connection.send(frames.error("UNKNOWN_FRAME", "未知帧类型: " + type),
            properties.getWs().getSendTimeoutMs());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        WsConnection connection = registry.findBySocket(socket.getId());
        if (connection != null) {
            registry.unregister(connection.getSessionId(), connection);
            log.info("ws_disconnected sessionId={} userId={} code={}",
                connection.getSessionId(), connection.getUserId(), status.getCode());
        }
        // 逻辑会话保留 gateway.ws.ttl-seconds（默认 90 秒）宽限：客户端重连仍复用同一 sessionId，
        // 超时由 SessionStore.cleanupExpired 回收。
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable exception) {
        WsConnection connection = registry.findBySocket(socket.getId());
        if (connection != null) {
            log.warn("ws_transport_error sessionId={} error={}", connection.getSessionId(),
                exception.toString());
            connection.close(CloseStatus.SERVER_ERROR);
            registry.unregister(connection.getSessionId(), connection);
        }
    }

    /**
     * 建连时补拉积压：从会话游标起最多 maxRounds 页，推到推不动为止。
     *
     * @param session 会话
     * @param connection 连接
     */
    private void backlog(GatewaySession session, WsConnection connection) {
        long cursor = session.getLastDeliveredId();
        try {
            for (int round = 0; round < properties.getPoll().getMaxRounds(); round++) {
                NotificationPage page = source.fetch(session.getUserId(), cursor,
                    properties.getPoll().getPageSize());
                if (page.items().isEmpty()) {
                    return;
                }
                if (!pusher.push(session, page.items())) {
                    return;
                }
                if (page.lastId() <= cursor) {
                    return;
                }
                cursor = page.lastId();
                if (!page.hasMore()) {
                    return;
                }
            }
        } catch (UpstreamException e) {
            log.warn("ws_backlog_failed sessionId={} code={} message={}",
                connection.getSessionId(), e.code(), e.getMessage());
            connection.send(frames.error("UPSTREAM_UNAVAILABLE", e.getMessage()),
                properties.getWs().getSendTimeoutMs());
        }
    }
}
