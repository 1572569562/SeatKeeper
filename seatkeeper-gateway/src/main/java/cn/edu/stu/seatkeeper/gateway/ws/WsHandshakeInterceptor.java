package cn.edu.stu.seatkeeper.gateway.ws;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 握手参数校验（设计 §2、W6 协议）。
 *
 * <p>WS 没有 HTTP 头可带业务参数，{@code userId/clientId/afterId} 只能走查询串；
 * 语义与 {@code POST /api/v1/gateway/sessions} 完全一致，客户端一套断点逻辑两处通用。
 */
public class WsHandshakeInterceptor implements HandshakeInterceptor {

    /** 握手属性：用户标识。 */
    public static final String ATTR_USER_ID = "ws.userId";
    /** 握手属性：客户端标识。 */
    public static final String ATTR_CLIENT_ID = "ws.clientId";
    /** 握手属性：客户端断点。 */
    public static final String ATTR_AFTER_ID = "ws.afterId";

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        Map<String, String> params = UriComponentsBuilder.fromUri(request.getURI())
            .build()
            .getQueryParams()
            .toSingleValueMap();
        Long userId = parseLong(params.get("userId"));
        String clientId = params.get("clientId");
        Long afterId = params.containsKey("afterId") ? parseLong(params.get("afterId")) : null;
        if (userId == null || userId <= 0
            || clientId == null || clientId.isBlank() || clientId.length() > 64
            || (params.containsKey("afterId") && (afterId == null || afterId < 0))) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }
        attributes.put(ATTR_USER_ID, userId);
        attributes.put(ATTR_CLIENT_ID, clientId);
        attributes.put(ATTR_AFTER_ID, afterId);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 无需处理
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
