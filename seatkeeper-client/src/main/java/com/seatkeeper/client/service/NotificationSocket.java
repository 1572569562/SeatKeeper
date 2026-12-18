package com.seatkeeper.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.seatkeeper.client.model.NotificationItem;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/** 网关文本协议。每次握手创建一个监听器，分片缓冲绝不跨连接复用。 */
final class NotificationSocket implements WebSocket.Listener {
    @FunctionalInterface
    interface Connector {
        CompletableFuture<WebSocket> open(URI uri, WebSocket.Listener listener);
    }

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ObjectMapper JSON = new ObjectMapper();
    // 网关按 userId + clientId 复用会话。WS 不能复用 POLL 的 clientId。
    private static final String CLIENT_ID = "javafx-ws-" + UUID.randomUUID();
    private static final int MAX_FRAME_CHARS = 1_048_576;
    private final StringBuilder fragments = new StringBuilder();
    private final NotificationFeed feed;

    NotificationSocket(NotificationFeed feed) {
        this.feed = feed;
    }

    static CompletableFuture<WebSocket> open(URI uri, WebSocket.Listener listener) {
        return HTTP.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5)).buildAsync(uri, listener);
    }

    static URI endpoint(String base, long userId, long afterId) {
        URI origin = URI.create(base.trim());
        if (userId <= 0 || origin.getHost() == null || origin.getRawUserInfo() != null
                || origin.getRawQuery() != null || origin.getRawFragment() != null) {
            throw new IllegalArgumentException("无效的通知网关地址或用户");
        }
        String scheme = switch (origin.getScheme().toLowerCase(java.util.Locale.ROOT)) {
            case "https", "wss" -> "wss";
            case "http", "ws" -> "ws";
            default -> throw new IllegalArgumentException("通知网关地址须使用 HTTP(S) 或 WS(S)");
        };
        return URI.create(scheme + "://" + origin.getRawAuthority()
                + origin.getRawPath().replaceFirst("/+$", "") + "/ws/notifications?userId=" + userId
                + "&clientId=" + CLIENT_ID + "&afterId=" + afterId);
    }

    @Override
    public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
        if (data.length() > MAX_FRAME_CHARS - fragments.length()) {
            feed.disconnected(socket, 1009);
            return null;
        }
        fragments.append(data);
        if (last) {
            String frame = fragments.toString();
            fragments.setLength(0);
            // 处理完成才请求下一帧，避免界面繁忙时推送挤满队列。
            feed.message(socket, frame);
        } else {
            socket.request(1);
        }
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
        feed.disconnected(socket, statusCode);
        return null;
    }

    @Override
    public void onError(WebSocket socket, Throwable error) {
        feed.disconnected(socket, 1006);
    }

    static JsonNode parse(String frame) throws IOException {
        JsonNode node = JSON.readTree(frame);
        if (node == null || !node.path("type").isTextual()) {
            throw new IOException("网关消息缺少类型");
        }
        return node;
    }

    static List<NotificationItem> items(JsonNode frame) throws IOException {
        JsonNode rows = frame.path("items");
        if (!rows.isArray()) {
            throw new IOException("网关通知缺少 items");
        }
        List<NotificationItem> result = new ArrayList<>();
        long max = 0;
        for (JsonNode row : rows) {
            long id = row.path("id").asLong();
            if (id <= 0 || !row.path("content").isTextual()) {
                throw new IOException("网关通知内容无效");
            }
            max = Math.max(id, max);
            result.add(new NotificationItem(id, row.path("type").asText(), row.get("content").asText(),
                    localTime(row.path("createdAt").asText()), row.path("readFlag").asBoolean()));
        }
        if (!result.isEmpty() && frame.path("lastId").asLong() != max) {
            throw new IOException("网关通知游标与内容不一致");
        }
        return result;
    }

    private static LocalDateTime localTime(String time) {
        try {
            return OffsetDateTime.parse(time).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            return LocalDateTime.parse(time);
        }
    }

    static void send(WebSocket socket, String type, String key, long value) throws Exception {
        String frame = JSON.createObjectNode().put("type", type).put(key, value).toString();
        socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
    }
}
