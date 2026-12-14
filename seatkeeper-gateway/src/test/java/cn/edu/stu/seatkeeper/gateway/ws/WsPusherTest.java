package cn.edu.stu.seatkeeper.gateway.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.support.MutableClock;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/** WS 推送（设计 §3 原则 5、§6 E5）：发送成功才推进、没连接不推进、连续失败回收。 */
class WsPusherTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> sent = new ArrayList<>();
    private GatewayProperties properties;
    private MutableClock clock;
    private SessionStore store;
    private WsConnectionRegistry registry;
    private WsPusher pusher;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.getWs().setMaxSendFailures(3);
        clock = new MutableClock(Instant.parse("2026-12-14T00:00:00Z"));
        store = new SessionStore(properties, clock);
        registry = new WsConnectionRegistry();
        pusher = new WsPusher(registry, new WsFrames(mapper), store, properties, clock);
    }

    private WebSocketSession socket(String id, AtomicBoolean open, AtomicBoolean failSend) {
        WebSocketSession socket = mock(WebSocketSession.class);
        lenient().when(socket.getId()).thenReturn(id);
        lenient().when(socket.isOpen()).thenAnswer(inv -> open.get());
        try {
            doAnswer(inv -> {
                if (failSend.get()) {
                    throw new IOException("broken pipe");
                }
                WebSocketMessage<?> message = inv.getArgument(0);
                sent.add(((TextMessage) message).getPayload());
                return null;
            }).when(socket).sendMessage(any());
            lenient().doAnswer(inv -> {
                open.set(false);
                return null;
            }).when(socket).close(any(CloseStatus.class));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return socket;
    }

    private static NotificationItem item(long id) {
        return new NotificationItem(id, "SYSTEM", "n" + id, false, "2026-12-14T00:00:00+08:00");
    }

    private GatewaySession sessionWithConnection(String socketId) {
        GatewaySession session = store.create(7L, "ws-client", null,
            cn.edu.stu.seatkeeper.gateway.session.Transport.WS).session();
        registry.register(new WsConnection(session.getSessionId(), 7L, "ws-client",
            socket(socketId, new AtomicBoolean(true), new AtomicBoolean(false)), 0L));
        return session;
    }

    @Test
    @DisplayName("推送成功：帧为 notifications，含 items/lastId，游标推进到末条")
    void pushAdvancesCursorAndSendsFrame() throws Exception {
        GatewaySession session = sessionWithConnection("s1");

        boolean ok = pusher.push(session, List.of(item(4), item(5)));

        assertThat(ok).isTrue();
        assertThat(session.getLastDeliveredId()).isEqualTo(5);
        JsonNode frame = mapper.readTree(sent.get(0));
        assertThat(frame.path("type").asText()).isEqualTo("notifications");
        assertThat(frame.path("lastId").asLong()).isEqualTo(5);
        assertThat(frame.path("items")).hasSize(2);
        assertThat(frame.path("items").get(1).path("content").asText()).isEqualTo("n5");
    }

    @Test
    @DisplayName("已投递过的条目不重发；全是旧条目时直接成功且不发帧")
    void skipsAlreadyDelivered() {
        GatewaySession session = sessionWithConnection("s1");
        session.resumeFrom(5, Instant.now(clock));

        boolean ok = pusher.push(session, List.of(item(3), item(4)));

        assertThat(ok).isTrue();
        assertThat(sent).isEmpty();
        assertThat(session.getLastDeliveredId()).isEqualTo(5);
    }

    @Test
    @DisplayName("会话在但连接已断：返回 false 且游标不动（等重连补发）")
    void noConnectionDoesNotAdvance() {
        GatewaySession session = store.create(7L, "ws-client", null,
            cn.edu.stu.seatkeeper.gateway.session.Transport.WS).session();

        boolean ok = pusher.push(session, List.of(item(1)));

        assertThat(ok).isFalse();
        assertThat(session.getLastDeliveredId()).isZero();
    }

    @Test
    @DisplayName("连续 3 次发送失败：关连接并回收会话（设计 §6 E5）")
    void recyclesAfterMaxFailures() {
        GatewaySession session = store.create(7L, "ws-client", null,
            cn.edu.stu.seatkeeper.gateway.session.Transport.WS).session();
        AtomicBoolean open = new AtomicBoolean(true);
        AtomicBoolean fail = new AtomicBoolean(true);
        WebSocketSession socket = socket("s1", open, fail);
        WsConnection connection = new WsConnection(session.getSessionId(), 7L, "ws-client", socket, 0L);
        registry.register(connection);

        for (int i = 0; i < 3; i++) {
            assertThat(pusher.push(session, List.of(item(1)))).isFalse();
        }

        assertThat(connection.getFailures()).isEqualTo(3);
        assertThat(open.get()).isFalse();
        assertThat(store.find(session.getSessionId())).isNull();
    }
}
