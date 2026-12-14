package cn.edu.stu.seatkeeper.gateway.ws;

import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * WebSocket 帧构造器（设计 §3、W6 协议）。
 *
 * <p>帧一律是 JSON 文本，字段与 REST 的 {@code NotificationPageView} 对齐，
 * 客户端解析代码可以复用：{@code type} 是帧类型，其余字段按类型出现。
 */
@Component
public class WsFrames {

    private final ObjectMapper mapper;

    /**
     * @param mapper JSON 序列化器
     */
    public WsFrames(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 握手成功帧。
     *
     * @param sessionId 会话标识
     * @param afterId 网关当前游标
     * @return JSON 文本
     */
    public String ready(String sessionId, long afterId) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", "ready");
        frame.put("sessionId", sessionId);
        frame.put("afterId", afterId);
        return write(frame);
    }

    /**
     * 通知推送帧。
     *
     * @param items 按 id 升序的通知
     * @param lastId 本帧最大 id
     * @param hasMore 是否还有积压
     * @return JSON 文本
     */
    public String notifications(List<NotificationItem> items, long lastId, boolean hasMore) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", "notifications");
        frame.put("items", items);
        frame.put("lastId", lastId);
        frame.put("hasMore", hasMore);
        return write(frame);
    }

    /**
     * @param ts 服务端时间戳（毫秒）
     * @return 心跳帧
     */
    public String ping(long ts) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", "ping");
        frame.put("ts", ts);
        return write(frame);
    }

    /**
     * @param code 错误码
     * @param message 说明
     * @return 错误帧
     */
    public String error(String code, String message) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", "error");
        frame.put("code", code);
        frame.put("message", message);
        return write(frame);
    }

    private String write(Map<String, Object> frame) {
        try {
            return mapper.writeValueAsString(frame);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("帧序列化失败", e);
        }
    }
}
