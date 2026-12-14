package cn.edu.stu.seatkeeper.gateway.ws;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 一条 WebSocket 连接（设计 §2 WS 形态）。
 *
 * <p>与 {@code GatewaySession} 分开：会话是**逻辑**的（跨断线复用、带游标），连接是**物理**的
 * （断了就没了）。一个会话在一个时刻最多一条连接；重连时旧连接收到 4409 被替换。
 *
 * <p>{@code send} 全部串行化：Spring 的 {@code WebSocketSession} 不是线程安全的，
 * 而心跳线程和轮询线程都会写同一连接。
 */
public final class WsConnection {

    private static final Logger log = LoggerFactory.getLogger(WsConnection.class);

    private final String sessionId;
    private final long userId;
    private final String clientId;
    private final WebSocketSession socket;
    private final AtomicLong lastPongAt = new AtomicLong();
    private final AtomicInteger failures = new AtomicInteger();
    private final Object sendLock = new Object();

    /**
     * @param sessionId 逻辑会话标识
     * @param userId 用户标识
     * @param clientId 客户端标识
     * @param socket Spring WebSocket 连接
     * @param nowMillis 建连时刻
     */
    public WsConnection(String sessionId, long userId, String clientId, WebSocketSession socket,
                        long nowMillis) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.clientId = clientId;
        this.socket = socket;
        this.lastPongAt.set(nowMillis);
    }

    /**
     * 发送一帧文本。
     *
     * @param payload JSON 文本
     * @param timeoutMs 发送超时（毫秒），超时按失败计
     * @return 是否发送成功
     */
    public boolean send(String payload, int timeoutMs) {
        synchronized (sendLock) {
            if (!socket.isOpen()) {
                return false;
            }
            try {
                socket.sendMessage(new TextMessage(payload));
                failures.set(0);
                return true;
            } catch (IOException | RuntimeException e) {
                int count = failures.incrementAndGet();
                log.warn("ws_send_failed sessionId={} userId={} failures={} error={}",
                    sessionId, userId, count, e.toString());
                return false;
            }
        }
    }

    /**
     * 关闭连接。
     *
     * @param status 关闭码
     */
    public void close(CloseStatus status) {
        synchronized (sendLock) {
            try {
                if (socket.isOpen()) {
                    socket.close(status);
                }
            } catch (IOException | RuntimeException e) {
                log.debug("ws_close_failed sessionId={} error={}", sessionId, e.toString());
            }
        }
    }

    /** 记录收到 pong 的时刻。 */
    public void pong(long nowMillis) {
        lastPongAt.set(nowMillis);
    }

    /** @return 最近一次 pong 时刻（毫秒） */
    public long getLastPongAt() {
        return lastPongAt.get();
    }

    /** @return 自上次成功发送/建连以来连续失败次数 */
    public int getFailures() {
        return failures.get();
    }

    /** @return 逻辑会话标识 */
    public String getSessionId() {
        return sessionId;
    }

    /** @return 用户标识 */
    public long getUserId() {
        return userId;
    }

    /** @return 客户端标识 */
    public String getClientId() {
        return clientId;
    }

    /** @return 底层连接是否还开着 */
    public boolean isOpen() {
        return socket.isOpen();
    }

    /** @return Spring 侧的连接标识（与逻辑 sessionId 不同，用于帧回调反查连接） */
    public String getSocketId() {
        return socket.getId();
    }
}
