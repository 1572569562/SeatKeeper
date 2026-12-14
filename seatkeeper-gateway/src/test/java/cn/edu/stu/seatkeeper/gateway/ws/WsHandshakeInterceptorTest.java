package cn.edu.stu.seatkeeper.gateway.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.server.HandshakeInterceptor;

/** 握手参数校验（W6 协议）：userId/clientId/afterId 与 REST 建会话同一套语义。 */
class WsHandshakeInterceptorTest {

    private final HandshakeInterceptor interceptor = new WsHandshakeInterceptor();

    private boolean handshake(String query, Map<String, Object> attributes, ServerHttpResponse response) throws Exception {
        URI uri = URI.create("http://localhost/ws/notifications" + (query.isEmpty() ? "" : "?" + query));
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(uri);
        return interceptor.beforeHandshake(request, response, null, attributes);
    }

    @Test
    @DisplayName("合法参数：放行并把三个值放进握手属性")
    void acceptsValidHandshake() throws Exception {
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = handshake("userId=7&clientId=pc-1&afterId=12", attributes, null);

        assertThat(allowed).isTrue();
        assertThat(attributes)
            .containsEntry(WsHandshakeInterceptor.ATTR_USER_ID, 7L)
            .containsEntry(WsHandshakeInterceptor.ATTR_CLIENT_ID, "pc-1")
            .containsEntry(WsHandshakeInterceptor.ATTR_AFTER_ID, 12L);
    }

    @Test
    @DisplayName("不带 afterId：允许（从头推）")
    void acceptsWithoutAfterId() throws Exception {
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = handshake("userId=7&clientId=pc-1", attributes, null);

        assertThat(allowed).isTrue();
        assertThat(attributes.get(WsHandshakeInterceptor.ATTR_AFTER_ID)).isNull();
    }

    @Test
    @DisplayName("缺 userId：拒绝并回 400")
    void rejectsMissingUserId() throws Exception {
        Map<String, Object> attributes = new HashMap<>();
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean allowed = handshake("clientId=pc-1", attributes, response);

        assertThat(allowed).isFalse();
        assertThat(attributes).isEmpty();
        verify(response).setStatusCode(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("负数 afterId：拒绝")
    void rejectsNegativeAfterId() throws Exception {
        Map<String, Object> attributes = new HashMap<>();
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean allowed = handshake("userId=7&clientId=pc-1&afterId=-1", attributes, response);

        assertThat(allowed).isFalse();
        verify(response).setStatusCode(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("clientId 超长（>64）：拒绝")
    void rejectsLongClientId() throws Exception {
        Map<String, Object> attributes = new HashMap<>();
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean allowed = handshake("userId=7&clientId=" + "c".repeat(65), attributes, response);

        assertThat(allowed).isFalse();
        verify(response).setStatusCode(HttpStatus.BAD_REQUEST);
    }
}
