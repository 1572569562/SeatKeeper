package cn.edu.stu.seatkeeper.gateway.ws;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;

/**
 * 在线连接表：{@code sessionId → WsConnection}，外加 {@code userId → sessionId 集合} 索引。
 *
 * <p>三个不变量：
 * <ul>
 *   <li>一个逻辑会话最多一条连接：同 {@code clientId} 重连时旧连接收到 4409；</li>
 *   <li>推送只按 {@code sessionId} 找连接，因此**不可能**把 A 用户的通知发给 B 用户的连接；</li>
 *   <li>连接关闭必须回表删除，否则心跳会一直对着死连接发。</li>
 * </ul>
 */
@Component
public class WsConnectionRegistry {

    private static final Logger log = LoggerFactory.getLogger(WsConnectionRegistry.class);

    /** 同 clientId 被新连接替换（协议文档里的 4409）。 */
    public static final CloseStatus REPLACED = new CloseStatus(4409, "REPLACED_BY_NEW_CONNECTION");

    private final Map<String, WsConnection> bySessionId = new ConcurrentHashMap<>();
    private final Map<Long, Set<String>> byUserId = new ConcurrentHashMap<>();
    private final Map<String, WsConnection> bySocketId = new ConcurrentHashMap<>();

    /**
     * 注册连接；同一会话已有连接时关闭旧连接。
     *
     * @param connection 新连接
     */
    public void register(WsConnection connection) {
        WsConnection previous = bySessionId.put(connection.getSessionId(), connection);
        if (previous != null && previous != connection) {
            log.info("ws_connection_replaced sessionId={} userId={} clientId={}",
                connection.getSessionId(), connection.getUserId(), connection.getClientId());
            bySocketId.remove(previous.getSocketId(), previous);
            previous.close(REPLACED);
        }
        bySocketId.put(connection.getSocketId(), connection);
        byUserId.computeIfAbsent(connection.getUserId(), key -> new CopyOnWriteArraySet<>())
            .add(connection.getSessionId());
    }

    /**
     * 移除连接（只移除同一实例，避免把重连后的新连接误删）。
     *
     * @param sessionId 会话标识
     * @param connection 关闭的连接
     */
    public void unregister(String sessionId, WsConnection connection) {
        if (bySessionId.remove(sessionId, connection)) {
            bySocketId.remove(connection.getSocketId(), connection);
            Set<String> ids = byUserId.get(connection.getUserId());
            if (ids != null) {
                ids.remove(sessionId);
                if (ids.isEmpty()) {
                    byUserId.remove(connection.getUserId());
                }
            }
        }
    }

    /**
     * 按 Spring 连接标识反查（帧回调里只有 {@code WebSocketSession}）。
     *
     * @param socketId Spring 连接标识
     * @return 连接；没有返回 {@code null}
     */
    public WsConnection findBySocket(String socketId) {
        WsConnection connection = bySocketId.get(socketId);
        if (connection != null && !connection.isOpen()) {
            return null;
        }
        return connection;
    }

    /**
     * @param sessionId 会话标识
     * @return 当前连接，没有返回 {@code null}
     */
    public WsConnection find(String sessionId) {
        WsConnection connection = bySessionId.get(sessionId);
        if (connection != null && !connection.isOpen()) {
            return null;
        }
        return connection;
    }

    /**
     * @param userId 用户标识
     * @return 该用户所有在线连接（快照）
     */
    public List<WsConnection> connectionsOf(long userId) {
        Set<String> ids = byUserId.get(userId);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream()
            .map(bySessionId::get)
            .filter(connection -> connection != null && connection.isOpen())
            .toList();
    }

    /** @return 全部在线连接（快照，心跳遍历用） */
    public List<WsConnection> all() {
        return List.copyOf(bySessionId.values());
    }

    /** @return 在线连接数 */
    public int size() {
        return bySessionId.size();
    }
}
