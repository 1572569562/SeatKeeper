package com.seatkeeper.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.seatkeeper.client.model.ApiException;
import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.model.UserSession;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实服务端数据源，严格按 contracts/openapi.yaml 实现：
 * 响应统一是 {code,message,data} 信封，成功 code=OK；
 * /api/v1/seats 可选带 slotStart 参数，传入后返回 AVAILABLE/RESERVED/IN_USE/DISABLED 四种展示状态。
 *
 * <p>通知走成员六的通知网关（W5 补拉协议）：客户端只认一个游标 lastConfirmedId，
 * 每次轮询交回网关，网关按 (userId, session, afterId) 补发断线期间的通知。
 * 网关不可用（W8 停网关演练）时自动回退直连预约服务，业务功能不中断。</p>
 */
public class RestApiClient implements ApiClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter OFFSET = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int GRID_COLUMNS = 8;
    private static final int POLL_LIMIT = 100;
    private static final int POLL_MAX_ROUNDS = 5;

    private final String baseUrl;
    private final String gatewayBaseUrl;
    private final boolean gatewayEnabled;
    private final LocalNotificationCursorStore cursorStore;
    private final HttpClient http;
    private final Map<String, UserSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, GatewaySession> gatewaySessions = new ConcurrentHashMap<>();
    private final Map<String, Long> confirmedCursors = new ConcurrentHashMap<>();

    private record GatewaySession(String sessionId, long userId, String clientId) {
    }

    public RestApiClient(String baseUrl) {
        this(baseUrl, null, false, new LocalNotificationCursorStore());
    }

    public RestApiClient(String baseUrl, String gatewayBaseUrl, boolean gatewayEnabled) {
        this(baseUrl, gatewayBaseUrl, gatewayEnabled, new LocalNotificationCursorStore());
    }

    public RestApiClient(String baseUrl, String gatewayBaseUrl, boolean gatewayEnabled,
                         LocalNotificationCursorStore cursorStore) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        String gateway = gatewayBaseUrl == null ? "" : gatewayBaseUrl.trim();
        this.gatewayBaseUrl = gateway.endsWith("/") ? gateway.substring(0, gateway.length() - 1) : gateway;
        this.gatewayEnabled = gatewayEnabled && !this.gatewayBaseUrl.isBlank();
        this.cursorStore = cursorStore == null ? new LocalNotificationCursorStore() : cursorStore;
        this.http = HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(3))
                .build();
    }

    @Override
    public String mode() {
        return "rest";
    }

    @Override
    public UserSession login(String studentNo, String password) {
        ObjectNode body = MAPPER.createObjectNode()
                .put("studentNo", studentNo)
                .put("password", password);
        JsonNode data = data("POST", "/api/v1/auth/login", body, null);
        UserSession session = new UserSession(
                text(data, "token"), data.path("userId").asLong(), studentNo, text(data, "name"),
                data.path("credit").asInt(80), text(data, "role"));
        sessions.put(session.token(), session);
        return session;
    }

    @Override
    public List<Room> listRooms() {
        JsonNode seats = data("GET", "/api/v1/seats", null, null);
        Map<String, List<JsonNode>> grouped = new LinkedHashMap<>();
        for (JsonNode seat : seats) {
            grouped.computeIfAbsent(roomKey(seat), key -> new ArrayList<>()).add(seat);
        }
        List<Room> rooms = new ArrayList<>();
        for (Map.Entry<String, List<JsonNode>> entry : grouped.entrySet()) {
            List<JsonNode> items = entry.getValue();
            items.sort(Comparator.comparing(item -> text(item, "seatNo")));
            JsonNode first = items.get(0);
            int count = items.size();
            int cols = Math.min(GRID_COLUMNS, Math.max(1, count));
            int rows = (int) Math.ceil(count / (double) cols);
            rooms.add(new Room(entry.getKey(), text(first, "room"),
                    text(first, "floor") + "F", rows, cols, seatPrefix(text(first, "seatNo"))));
        }
        rooms.sort(Comparator.comparing(Room::floor).thenComparing(Room::name));
        return rooms;
    }

    @Override
    public List<Seat> listSeats(String roomId, LocalDateTime slotStart) {
        String[] parts = roomId.split("\\|", 2);
        String floor = parts.length > 1 ? parts[0] : "";
        String room = parts.length > 1 ? parts[1] : parts[0];
        String path = "/api/v1/seats?room=" + enc(room) + (floor.isBlank() ? "" : "&floor=" + enc(floor));
        if (slotStart != null) {
            path += "&slotStart=" + enc(formatTime(slotStart));
        }
        JsonNode array = data("GET", path, null, null);
        List<Seat> seats = new ArrayList<>();
        int index = 0;
        for (JsonNode item : array) {
            int row = index / GRID_COLUMNS;
            int col = index % GRID_COLUMNS;
            index++;
            seats.add(new Seat(
                    item.path("id").asLong(),
                    text(item, "seatNo"),
                    roomId,
                    text(item, "room"),
                    text(item, "floor") + "F",
                    row, col,
                    parseSeatStatus(text(item, "status"))));
        }
        return seats;
    }

    @Override
    public List<Slot> listSlots(LocalDate date) {
        JsonNode array = data("GET", "/api/v1/slots?date=" + enc(date.format(DATE)), null, null);
        List<Slot> slots = new ArrayList<>();
        for (JsonNode item : array) {
            LocalDateTime start = parseTime(text(item, "startTime"));
            LocalDateTime end = parseTime(text(item, "endTime"));
            slots.add(new Slot(start.toLocalTime(), end.toLocalTime()));
        }
        return slots;
    }

    @Override
    public Reservation reserve(String token, long seatId, LocalDateTime slotStart, String idempotencyKey) {
        ObjectNode body = MAPPER.createObjectNode()
                .put("seatId", seatId)
                .put("slotStart", formatTime(slotStart));
        return toReservation(data("POST", "/api/v1/reservations", body, token));
    }

    @Override
    public Reservation.Status checkIn(String token, long reservationId, String seatCode) {
        ObjectNode body = MAPPER.createObjectNode().put("seatCode", seatCode);
        JsonNode data = data("POST", "/api/v1/reservations/" + reservationId + "/check-in", body, token);
        return parseStatus(text(data, "status"));
    }

    @Override
    public void cancel(String token, long reservationId) {
        data("POST", "/api/v1/reservations/" + reservationId + "/cancel", MAPPER.createObjectNode(), token);
    }

    @Override
    public List<Reservation> myReservations(String token) {
        JsonNode page = data("GET", "/api/v1/reservations?page=0&size=20", null, token);
        List<Reservation> list = new ArrayList<>();
        for (JsonNode item : page.path("items")) {
            list.add(toReservation(item));
        }
        return list;
    }

    @Override
    public List<NotificationItem> notifications(String token, long afterId) {
        if (!gatewayEnabled) {
            return directNotifications(token, afterId);
        }
        try {
            return gatewayNotifications(token, afterId);
        } catch (ApiException error) {
            if (!isGatewayUnavailable(error)) {
                throw error;
            }
            System.err.println("[client] 通知网关不可用（" + error.getCode() + "），回退直连预约服务");
            return directNotifications(token, afterId);
        }
    }

    @Override
    public long notificationCursor(String token) {
        UserSession session = sessions.get(token);
        if (session == null) {
            return 0L;
        }
        return confirmedCursors.computeIfAbsent(token, key -> cursorStore.load(session.studentNo()));
    }

    @Override
    public void confirmNotificationCursor(String token, long notificationId) {
        if (notificationId <= 0) {
            return;
        }
        UserSession session = sessions.get(token);
        if (session == null) {
            return;
        }
        confirmedCursors.merge(token, notificationId, Math::max);
        cursorStore.save(session.studentNo(), confirmedCursors.get(token));
    }

    @Override
    public List<NotificationItem> notificationHistory(String token) {
        return directNotifications(token, 0L);
    }

    @Override
    public void resetNotificationCursor(String token) {
        UserSession session = sessions.get(token);
        if (session == null) {
            return;
        }
        confirmedCursors.put(token, 0L);
        cursorStore.clear(session.studentNo());
    }

    @Override
    public void markNotificationsRead(String token) {
        List<Long> unread = new ArrayList<>();
        for (NotificationItem item : notificationHistory(token)) {
            if (!item.isRead()) {
                unread.add(item.getId());
            }
        }
        if (unread.isEmpty()) {
            return;
        }
        ObjectNode body = MAPPER.createObjectNode();
        unread.stream().limit(100).forEach(body.putArray("ids")::add);
        data("POST", "/api/v1/notifications/read", body, token);
    }

    @Override
    public UserSession me(String token) {
        UserSession session = sessions.get(token);
        if (session == null) {
            throw new ApiException("TOKEN_INVALID", "登录已失效，请重新登录");
        }
        return session;
    }

    // ---- 通知网关：会话管理 + 按游标补拉 ----

    private List<NotificationItem> gatewayNotifications(String token, long afterId) {
        UserSession session = sessions.get(token);
        if (session == null) {
            // 不是本客户端登录的 token（比如测试直接构造），退回直连，行为可预测
            return directNotifications(token, afterId);
        }
        String sessionId = ensureGatewaySession(token, session, afterId);
        List<NotificationItem> list = new ArrayList<>();
        long cursor = Math.max(0L, afterId);
        for (int round = 0; round < POLL_MAX_ROUNDS; round++) {
            JsonNode data;
            try {
                data = gatewayData("GET", "/api/v1/gateway/notifications?sessionId=" + enc(sessionId)
                        + "&afterId=" + cursor + "&limit=" + POLL_LIMIT, null);
            } catch (ApiException error) {
                if (isGatewaySessionGone(error)) {
                    // 网关重启 / 会话被挤掉 / 空闲过期：用同一个游标重建会话后继续
                    sessionId = createGatewaySession(token, session, cursor);
                    continue;
                }
                throw error;
            }
            for (JsonNode item : data.path("items")) {
                list.add(new NotificationItem(
                        item.path("id").asLong(),
                        text(item, "type"),
                        text(item, "content"),
                        parseTime(text(item, "createdAt")),
                        item.path("readFlag").asBoolean(false)));
            }
            long lastId = data.path("lastId").asLong(cursor);
            boolean hasMore = data.path("hasMore").asBoolean(false);
            if (lastId <= cursor && !hasMore) {
                break;
            }
            cursor = Math.max(cursor, lastId);
            if (!hasMore) {
                break;
            }
        }
        return list;
    }

    private String ensureGatewaySession(String token, UserSession session, long afterId) {
        GatewaySession current = gatewaySessions.get(token);
        if (current != null && current.userId() == session.userId() && !current.sessionId().isBlank()) {
            return current.sessionId();
        }
        return createGatewaySession(token, session, afterId);
    }

    private String createGatewaySession(String token, UserSession session, long afterId) {
        String clientId = clientIdFor(session);
        ObjectNode body = MAPPER.createObjectNode()
                .put("userId", session.userId())
                .put("clientId", clientId)
                .put("afterId", Math.max(0L, afterId));
        JsonNode data = gatewayData("POST", "/api/v1/gateway/sessions", body);
        String sessionId = text(data, "sessionId");
        gatewaySessions.put(token, new GatewaySession(sessionId, session.userId(), clientId));
        return sessionId;
    }

    /** 网关的 clientId 上限 64 字符；同机同学号固定，重连时网关会复用旧会话 */
    private String clientIdFor(UserSession session) {
        String raw = "javafx-" + (session.studentNo() == null ? "" : session.studentNo().trim());
        return raw.length() <= 64 ? raw : raw.substring(0, 64);
    }

    private boolean isGatewaySessionGone(ApiException error) {
        return "SESSION_NOT_FOUND".equals(error.getCode()) || "SESSION_EVICTED".equals(error.getCode());
    }

    /** 只有"网关本身连不上/正忙"才回退直连；业务错误（比如 400 参数错）必须原样抛给界面 */
    private boolean isGatewayUnavailable(ApiException error) {
        String code = error.getCode();
        return "NETWORK".equals(code) || "HTTP_502".equals(code) || "HTTP_503".equals(code)
                || "HTTP_504".equals(code) || "UPSTREAM_UNAVAILABLE".equals(code);
    }

    // ---- 直连预约服务（回退路径 / 通知中心历史） ----

    private List<NotificationItem> directNotifications(String token, long afterId) {
        List<NotificationItem> list = new ArrayList<>();
        long cursor = afterId;
        for (int page = 0; page < POLL_MAX_ROUNDS; page++) {
            JsonNode data = data("GET", "/api/v1/notifications?afterId=" + cursor + "&limit=" + POLL_LIMIT,
                    null, token);
            for (JsonNode item : data.path("items")) {
                list.add(new NotificationItem(
                        item.path("id").asLong(),
                        text(item, "type"),
                        text(item, "content"),
                        parseTime(text(item, "createdAt")),
                        item.path("readFlag").asBoolean(false)));
            }
            cursor = data.path("lastId").asLong(cursor);
            if (!data.path("hasMore").asBoolean(false)) {
                break;
            }
        }
        return list;
    }

    private Reservation toReservation(JsonNode item) {
        LocalDateTime slotStart = parseTime(text(item, "slotStart"));
        return new Reservation(
                item.path("id").asLong(),
                item.path("seatId").asLong(),
                text(item, "seatNo"),
                text(item, "room"),
                "",
                slotStart,
                parseTime(text(item, "slotEnd")),
                parseTime(text(item, "checkInDeadline")),
                slotStart,
                parseStatus(text(item, "status")));
    }

    private Reservation.Status parseStatus(String value) {
        try {
            return Reservation.Status.valueOf(value);
        } catch (IllegalArgumentException e) {
            return Reservation.Status.RESERVED;
        }
    }

    private Seat.Status parseSeatStatus(String value) {
        if (value == null || value.isBlank()) {
            return Seat.Status.AVAILABLE;
        }
        try {
            return Seat.Status.valueOf(value);
        } catch (IllegalArgumentException e) {
            return Seat.Status.AVAILABLE;
        }
    }

    private String roomKey(JsonNode seat) {
        return text(seat, "floor") + "|" + text(seat, "room");
    }

    private String seatPrefix(String seatNo) {
        int index = seatNo.lastIndexOf('-');
        return index > 0 ? seatNo.substring(0, index) : "S";
    }

    private JsonNode data(String method, String path, JsonNode body, String token) {
        return parseEnvelope(send(baseUrl, method, path, body, token));
    }

    private JsonNode gatewayData(String method, String path, JsonNode body) {
        return parseEnvelope(send(gatewayBaseUrl, method, path, body, null));
    }

    private JsonNode parseEnvelope(String text) {
        try {
            JsonNode root = MAPPER.readTree(text == null || text.isBlank() ? "{}" : text);
            String code = root.path("code").asText("");
            if ("OK".equals(code)) {
                JsonNode data = root.path("data");
                return data.isMissingNode() || data.isNull() ? MAPPER.createArrayNode() : data;
            }
            throw new ApiException(code.isEmpty() ? "BAD_RESPONSE" : code,
                    root.path("message").asText("操作失败"));
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("BAD_RESPONSE", "服务端返回内容无法解析");
        }
    }

    private String send(String base, String method, String path, JsonNode body, String token) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(base + path))
                    .timeout(java.time.Duration.ofSeconds(8))
                    .header("Accept", "application/json");
            if (token != null) {
                builder.header("Authorization", "Bearer " + token);
            }
            if (body != null) {
                builder.header("Content-Type", "application/json; charset=utf-8");
                builder.method(method, HttpRequest.BodyPublishers.ofString(
                        MAPPER.writeValueAsString(body), StandardCharsets.UTF_8));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String text = response.body() == null ? "" : response.body();
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return text;
            }
            String code = "HTTP_" + response.statusCode();
            String message = "请求失败（HTTP " + response.statusCode() + "）";
            try {
                JsonNode error = MAPPER.readTree(text);
                code = error.path("code").asText(code);
                message = error.path("message").asText(message);
            } catch (Exception ignored) {
                // 非 JSON 错误体，保留默认文案
            }
            throw new ApiException(code, message);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("NETWORK", "无法连接服务：" + base);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText();
    }

    private String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private String formatTime(LocalDateTime time) {
        return time.atZone(ZONE).format(OFFSET);
    }

    private LocalDateTime parseTime(String value) {
        if (value == null || value.isBlank()) {
            return LocalDateTime.now();
        }
        try {
            return OffsetDateTime.parse(value, OFFSET).atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(value);
            } catch (DateTimeParseException ignored) {
                return LocalDateTime.now();
            }
        }
    }
}
