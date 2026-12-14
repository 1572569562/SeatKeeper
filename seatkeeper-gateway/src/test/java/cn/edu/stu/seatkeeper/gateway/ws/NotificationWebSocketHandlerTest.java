package cn.edu.stu.seatkeeper.gateway.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.session.Transport;
import cn.edu.stu.seatkeeper.gateway.support.MutableClock;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationPage;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/** WS 建连（W6 A1）：ready 帧、建连补发积压、旧断点回退游标、ack/pong 处理。 */
class NotificationWebSocketHandlerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> sent = new ArrayList<>();
    private final List<Long> fetchedCursors = new ArrayList<>();
    private final Map<String, Object> attributes = new HashMap<>();
    private GatewayProperties properties;
    private MutableClock clock;
    private SessionStore store;
    private WsConnectionRegistry registry;
    private NotificationWebSocketHandler handler;
    private NotificationPage nextPage = NotificationPage.of(List.of(), 0L, false);

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        clock = new MutableClock(Instant.parse("2026-12-14T00:00:00Z"));
        store = new SessionStore(properties, clock);
        registry = new WsConnectionRegistry();
        WsFrames frames = new WsFrames(mapper);
        WsPusher pusher = new WsPusher(registry, frames, store, properties, clock);
        NotificationSource source = (userId, afterId, limit) -> {
            fetchedCursors.add(afterId);
            return nextPage;
        };
        handler = new NotificationWebSocketHandler(store, registry, pusher, frames, source,
            properties, mapper, clock);
    }

    private WebSocketSession socket(String socketId) {
        WebSocketSession socket = mock(WebSocketSession.class);
        lenient().when(socket.getId()).thenReturn(socketId);
        lenient().when(socket.isOpen()).thenReturn(true);
        lenient().when(socket.getAttributes()).thenReturn(attributes);
        try {
            doAnswer(inv -> {
                sent.add(((TextMessage) (WebSocketMessage<?>) inv.getArgument(0)).getPayload());
                return null;
            }).when(socket).sendMessage(any());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return socket;
    }

    private static NotificationItem item(long id) {
        return new NotificationItem(id, "SYSTEM", "n" + id, false, "2026-12-14T00:00:00+08:00");
    }

    @Test
    @DisplayName("建连：先发 ready，再补发积压通知，游标推进到最后一条")
    void connectSendsReadyThenBacklog() throws Exception {
        attributes.put(WsHandshakeInterceptor.ATTR_USER_ID, 9L);
        attributes.put(WsHandshakeInterceptor.ATTR_CLIENT_ID, "ws-1");
        attributes.put(WsHandshakeInterceptor.ATTR_AFTER_ID, 3L);
        nextPage = NotificationPage.of(List.of(item(4), item(5)), 5L, false);

        handler.afterConnectionEstablished(socket("s1"));

        assertThat(fetchedCursors).containsExactly(3L);
        assertThat(sent).hasSize(2);
        JsonNode ready = mapper.readTree(sent.get(0));
        assertThat(ready.path("type").asText()).isEqualTo("ready");
        assertThat(ready.path("afterId").asLong()).isEqualTo(3);
        JsonNode notifications = mapper.readTree(sent.get(1));
        assertThat(notifications.path("type").asText()).isEqualTo("notifications");
        assertThat(notifications.path("lastId").asLong()).isEqualTo(5);
        GatewaySession session = store.sessionsOf(9L).get(0);
        assertThat(session.getTransport()).isEqualTo(Transport.WS);
        assertThat(session.getLastDeliveredId()).isEqualTo(5);
    }

    @Test
    @DisplayName("复用同 clientId 且断点比网关游标旧：游标回退，积压从这里重发（at-least-once）")
    void rewindToClientCursorOnReconnect() {
        GatewaySession existing = store.create(9L, "ws-1", 9L, Transport.WS).session();
        attributes.put(WsHandshakeInterceptor.ATTR_USER_ID, 9L);
        attributes.put(WsHandshakeInterceptor.ATTR_CLIENT_ID, "ws-1");
        attributes.put(WsHandshakeInterceptor.ATTR_AFTER_ID, 3L);

        handler.afterConnectionEstablished(socket("s2"));

        assertThat(existing.getSessionId()).isEqualTo(store.sessionsOf(9L).get(0).getSessionId());
        assertThat(existing.getLastDeliveredId()).isEqualTo(3);
        assertThat(fetchedCursors).containsExactly(3L);
    }

    @Test
    @DisplayName("ack 帧只记日志，不动游标；pong 刷新存活时刻")
    void handlesAckAndPong() {
        attributes.put(WsHandshakeInterceptor.ATTR_USER_ID, 9L);
        attributes.put(WsHandshakeInterceptor.ATTR_CLIENT_ID, "ws-1");
        WebSocketSession socket = socket("s1");
        handler.afterConnectionEstablished(socket);
        GatewaySession session = store.sessionsOf(9L).get(0);
        WsConnection connection = registry.find(session.getSessionId());
        long before = connection.getLastPongAt();

        clock.advance(Duration.ofSeconds(30));
        handler.handleTextMessage(socket, new TextMessage("{\"type\":\"ack\",\"lastConfirmedId\":5}"));
        handler.handleTextMessage(socket, new TextMessage("{\"type\":\"pong\"}"));

        assertThat(session.getLastDeliveredId()).isZero();
        assertThat(connection.getLastPongAt()).isGreaterThan(before);
    }

    @Test
    @DisplayName("非法帧回 error 帧，不影响连接")
    void badFrameGetsError() throws Exception {
        attributes.put(WsHandshakeInterceptor.ATTR_USER_ID, 9L);
        attributes.put(WsHandshakeInterceptor.ATTR_CLIENT_ID, "ws-1");
        WebSocketSession socket = socket("s1");
        handler.afterConnectionEstablished(socket);
        sent.clear();

        handler.handleTextMessage(socket, new TextMessage("not-json"));

        JsonNode error = mapper.readTree(sent.get(0));
        assertThat(error.path("type").asText()).isEqualTo("error");
        assertThat(error.path("code").asText()).isEqualTo("BAD_FRAME");
    }

    @Test
    @DisplayName("连接关闭：注销连接，逻辑会话保留宽限")
    void closeUnregistersConnection() {
        attributes.put(WsHandshakeInterceptor.ATTR_USER_ID, 9L);
        attributes.put(WsHandshakeInterceptor.ATTR_CLIENT_ID, "ws-1");
        WebSocketSession socket = socket("s1");
        handler.afterConnectionEstablished(socket);
        GatewaySession session = store.sessionsOf(9L).get(0);

        handler.afterConnectionClosed(socket, CloseStatus.NORMAL);

        assertThat(registry.find(session.getSessionId())).isNull();
        assertThat(store.find(session.getSessionId())).isNotNull();
    }
}
