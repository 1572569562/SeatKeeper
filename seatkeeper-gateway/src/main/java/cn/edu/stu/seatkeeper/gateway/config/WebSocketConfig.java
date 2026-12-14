package cn.edu.stu.seatkeeper.gateway.config;

import cn.edu.stu.seatkeeper.gateway.ws.NotificationWebSocketHandler;
import cn.edu.stu.seatkeeper.gateway.ws.WsHandshakeInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 注册（W6，设计 §2）。
 *
 * <p>路径 {@code /ws/notifications} 与 REST 共用网关端口 8082——离线补拉与在线推送是
 * 同一条通知流水线，没必要再开端口；四机联调时只需要在 D 机放行 8082。
 *
 * <p>握手参数校验在 {@link WsHandshakeInterceptor} 里做（userId/clientId/afterId），
 * 非法握手直接 400，不建会话。
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final NotificationWebSocketHandler handler;

    /**
     * @param handler 通知 WebSocket 处理器
     */
    public WebSocketConfig(NotificationWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/notifications")
            .addInterceptors(new WsHandshakeInterceptor())
            .setAllowedOriginPatterns("*");
    }
}
