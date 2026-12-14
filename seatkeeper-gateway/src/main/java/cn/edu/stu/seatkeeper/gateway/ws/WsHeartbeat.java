package cn.edu.stu.seatkeeper.gateway.ws;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;

/**
 * WS 心跳（设计 §6 E5：假在线/半开连接）。
 *
 * <p>每 30 秒发一次 {@code ping}；{@code pong} 是唯一存活证据。
 * 超过 {@code gateway.ws.dead-ms}（默认 90 秒）没收到 pong 就判死：
 * 关连接（4408）并回收会话，避免"连接看起来在、推送全掉黑洞"占槽位。
 *
 * <p>另外两个兜底：底层已关的连接清出表；会话已被 TTL 回收的连接主动关闭。
 */
@Component
public class WsHeartbeat {

    private static final Logger log = LoggerFactory.getLogger(WsHeartbeat.class);

    /** 心跳超时关闭码（协议文档 4408）。 */
    public static final CloseStatus HEARTBEAT_TIMEOUT = new CloseStatus(4408, "HEARTBEAT_TIMEOUT");

    private final WsConnectionRegistry registry;
    private final SessionStore store;
    private final WsFrames frames;
    private final GatewayProperties properties;

    /**
     * @param registry 连接表
     * @param store 会话存储
     * @param frames 帧构造器
     * @param properties 网关配置
     */
    public WsHeartbeat(WsConnectionRegistry registry, SessionStore store, WsFrames frames,
                       GatewayProperties properties) {
        this.registry = registry;
        this.store = store;
        this.frames = frames;
        this.properties = properties;
    }

    /** 定时心跳入口。 */
    @Scheduled(fixedDelayString = "${gateway.ws.heartbeat-ms:30000}",
               initialDelayString = "${gateway.ws.heartbeat-ms:30000}")
    public void tick() {
        long now = System.currentTimeMillis();
        long deadMs = properties.getWs().getDeadMs();
        for (WsConnection connection : registry.all()) {
            if (!connection.isOpen()) {
                registry.unregister(connection.getSessionId(), connection);
                continue;
            }
            if (store.find(connection.getSessionId()) == null) {
                log.info("ws_session_gone sessionId={}", connection.getSessionId());
                connection.close(HEARTBEAT_TIMEOUT);
                registry.unregister(connection.getSessionId(), connection);
                continue;
            }
            if (now - connection.getLastPongAt() > deadMs) {
                log.warn("ws_heartbeat_timeout sessionId={} userId={} silentMs={}",
                    connection.getSessionId(), connection.getUserId(), now - connection.getLastPongAt());
                connection.close(HEARTBEAT_TIMEOUT);
                registry.unregister(connection.getSessionId(), connection);
                store.close(connection.getSessionId());
                continue;
            }
            connection.send(frames.ping(now), properties.getWs().getSendTimeoutMs());
        }
    }
}
