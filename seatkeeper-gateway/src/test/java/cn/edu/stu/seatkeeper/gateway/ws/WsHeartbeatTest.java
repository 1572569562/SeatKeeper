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
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/** WS 心跳（设计 §6 E5）：90 秒无 pong 关连接并回收会话；有 pong 只发 ping。 */
class WsHeartbeatTest {

    private final List<String> sent = new ArrayList<>();
    private final AtomicReference<CloseStatus> closed = new AtomicReference<>();
    private final AtomicBoolean open = new AtomicBoolean(true);
    private GatewayProperties properties;
    private MutableClock clock;
    private SessionStore store;
    private WsConnectionRegistry registry;
    private WsHeartbeat heartbeat;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        clock = new MutableClock(Instant.parse("2026-12-14T00:00:00Z"));
        store = new SessionStore(properties, clock);
        registry = new WsConnectionRegistry();
        heartbeat = new WsHeartbeat(registry, store, new WsFrames(new ObjectMapper()), properties);
    }

    private WsConnection connect(String clientId) throws IOException {
        GatewaySession session = store.create(7L, clientId, null, Transport.WS).session();
        WebSocketSession socket = mock(WebSocketSession.class);
        lenient().when(socket.getId()).thenReturn("socket-" + clientId);
        lenient().when(socket.isOpen()).thenAnswer(inv -> open.get());
        doAnswer(inv -> {
            sent.add(((TextMessage) (WebSocketMessage<?>) inv.getArgument(0)).getPayload());
            return null;
        }).when(socket).sendMessage(any());
        doAnswer(inv -> {
            closed.set(inv.getArgument(0));
            open.set(false);
            return null;
        }).when(socket).close(any(CloseStatus.class));
        WsConnection connection = new WsConnection(session.getSessionId(), 7L, clientId, socket,
            System.currentTimeMillis());
        registry.register(connection);
        return connection;
    }

    @Test
    @DisplayName("超过 dead-ms 没 pong：关连接 4408 并回收会话")
    void closesSilentConnection() throws IOException {
        WsConnection connection = connect("c1");
        connection.pong(System.currentTimeMillis() - 91_000L);

        heartbeat.tick();

        assertThat(closed.get()).isNotNull();
        assertThat(closed.get().getCode()).isEqualTo(4408);
        assertThat(registry.find(connection.getSessionId())).isNull();
        assertThat(store.find(connection.getSessionId())).isNull();
    }

    @Test
    @DisplayName("pong 及时：不发关闭，只发 ping")
    void keepsAliveOnPong() throws IOException {
        WsConnection connection = connect("c1");
        connection.pong(System.currentTimeMillis() - 60_000L);

        heartbeat.tick();

        assertThat(closed.get()).isNull();
        assertThat(registry.find(connection.getSessionId())).isNotNull();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0)).contains("\"type\":\"ping\"");
    }
}
