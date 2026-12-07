package cn.edu.stu.seatkeeper.gateway.web;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionState;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationPage;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationSource;
import cn.edu.stu.seatkeeper.model.result.Result;
import cn.edu.stu.seatkeeper.model.result.ResultUtil;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 客户端接入网关的接口（W4 的“投递给在线会话”由后台轮询完成，这里只负责收发）。
 *
 * <p>五个端点：
 * <ul>
 *   <li>{@code POST /sessions} 建会话（同 clientId 复用，可带 {@code afterId} 续点）；</li>
 *   <li>{@code GET /notifications?sessionId&afterId&limit} 取收件箱；</li>
 *   <li>{@code GET /backlog?userId&afterId&limit} 无状态补拉（W5）；</li>
 *   <li>{@code GET /sessions/{id}} 查游标与积压状态；</li>
 *   <li>{@code DELETE /sessions/{id}} 主动关闭。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/gateway")
public class GatewaySessionController {

    private static final Logger log = LoggerFactory.getLogger(GatewaySessionController.class);

    private static final int MAX_CLIENT_ID_LENGTH = 64;
    private static final int MAX_PAGE_LIMIT = 100;

    private final SessionStore store;
    private final GatewayProperties properties;
    private final Clock clock;
    private final NotificationSource source;

    /**
     * @param store 会话存储
     * @param properties 网关配置
     * @param clock 时钟
     * @param source 通知数据源（补拉接口直接用，不经过会话）
     */
    public GatewaySessionController(SessionStore store, GatewayProperties properties, Clock clock,
                                    NotificationSource source) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
        this.source = source;
    }

    /**
     * 创建或复用会话。
     *
     * <p>{@code afterId} 是客户端的续点（W5）：带上它，网关从断点续拉；不带则从 0 开始。
     *
     * @param request 用户标识、设备标识与可选续点
     * @return 会话视图
     */
    @PostMapping("/sessions")
    public Result<SessionView> create(@RequestBody CreateSessionRequest request) {
        if (request == null || request.userId() <= 0) {
            throw new GatewayException("BAD_REQUEST", "userId 必须为正整数", HttpStatus.BAD_REQUEST);
        }
        String clientId = request.clientId() == null ? "" : request.clientId().trim();
        if (clientId.isEmpty()) {
            throw new GatewayException("BAD_REQUEST", "clientId 不能为空", HttpStatus.BAD_REQUEST);
        }
        if (clientId.length() > MAX_CLIENT_ID_LENGTH) {
            throw new GatewayException("BAD_REQUEST", "clientId 最长 " + MAX_CLIENT_ID_LENGTH + " 个字符",
                HttpStatus.BAD_REQUEST);
        }
        if (request.afterId() != null && request.afterId() < 0) {
            throw new GatewayException("BAD_REQUEST", "afterId 不能为负", HttpStatus.BAD_REQUEST);
        }
        SessionStore.Created created = store.create(request.userId(), clientId, request.afterId());
        return ResultUtil.success(SessionView.of(created.session(), properties));
    }

    /**
     * 无状态补拉：不建会话、不推进任何游标，直接问上游“这个用户 afterId 之后有什么”。
     *
     * <p>用在客户端刚启动还没建会话、或只想确认“断线期间有没有新消息”的场景。
     * 与 {@code GET /notifications} 的区别：那个读会话收件箱（可能滞后一个轮询周期），这个实时读库。
     *
     * @param userId 用户标识
     * @param afterId 客户端已确认的最大 id，必填
     * @param limit 本次最多返回条数，默认 50、上限 100
     * @return 一页通知
     */
    @GetMapping("/backlog")
    public Result<NotificationPageView> backlog(@RequestParam long userId,
                                                @RequestParam long afterId,
                                                @RequestParam(defaultValue = "50") int limit) {
        if (userId <= 0) {
            throw new GatewayException("BAD_REQUEST", "userId 必须为正整数", HttpStatus.BAD_REQUEST);
        }
        if (afterId < 0) {
            throw new GatewayException("BAD_REQUEST", "afterId 不能为负", HttpStatus.BAD_REQUEST);
        }
        int size = Math.min(Math.max(limit, 1), MAX_PAGE_LIMIT);
        log.info("backlog_pull userId={} afterId={} limit={}", userId, afterId, size);
        NotificationPage page = source.fetch(userId, afterId, size);
        return ResultUtil.success(new NotificationPageView(page.items(), page.lastId(), page.hasMore(), false));
    }

    /**
     * 拉取会话收件箱。
     *
     * @param sessionId 会话标识
     * @param afterId 客户端已确认的最大 id，必填（设计 D4：不带就 400，防止重放全量历史）
     * @param limit 本次最多返回条数，默认 50、上限 100
     * @return 一页通知
     */
    @GetMapping("/notifications")
    public Result<NotificationPageView> notifications(@RequestParam String sessionId,
                                                      @RequestParam long afterId,
                                                      @RequestParam(defaultValue = "50") int limit) {
        GatewaySession session = require(sessionId);
        if (afterId < 0) {
            throw new GatewayException("BAD_REQUEST", "afterId 不能为负", HttpStatus.BAD_REQUEST);
        }
        long delivered = session.getLastDeliveredId();
        if (afterId > delivered) {
            // E2：重置演示数据后客户端游标可能超前，这里只告警不阻断，空页返回，客户端应重置游标。
            log.warn("cursor_ahead sessionId={} userId={} afterId={} lastDeliveredId={}",
                sessionId, session.getUserId(), afterId, delivered);
        }
        int size = Math.min(Math.max(limit, 1), MAX_PAGE_LIMIT);
        Instant now = Instant.now(clock);
        List<NotificationItem> items = session.drainAfter(afterId, size, now);
        long lastId = items.isEmpty() ? afterId : items.get(items.size() - 1).id();
        return ResultUtil.success(new NotificationPageView(items, lastId,
            session.hasMoreAfter(lastId), session.isOverflow()));
    }

    /**
     * 查询会话状态。
     *
     * @param sessionId 会话标识
     * @return 会话视图
     */
    @GetMapping("/sessions/{sessionId}")
    public Result<SessionView> status(@PathVariable String sessionId) {
        return ResultUtil.success(SessionView.of(require(sessionId), properties));
    }

    /**
     * 关闭会话。
     *
     * @param sessionId 会话标识
     * @return 是否关闭成功
     */
    @DeleteMapping("/sessions/{sessionId}")
    public Result<ClosedView> close(@PathVariable String sessionId) {
        boolean closed = store.close(sessionId);
        if (!closed && store.isEvicted(sessionId)) {
            throw new GatewayException("SESSION_EVICTED",
                "会话已被同用户的新会话挤掉：请带本地 afterId 重新 POST /sessions 续上", HttpStatus.GONE);
        }
        return ResultUtil.success(new ClosedView(closed));
    }

    /**
     * 取会话或抛出带语义的错误。
     *
     * @param sessionId 会话标识
     * @return 会话
     */
    private GatewaySession require(String sessionId) {
        GatewaySession session = store.find(sessionId);
        if (session == null && store.isEvicted(sessionId)) {
            throw new GatewayException("SESSION_EVICTED",
                "会话已被同用户的新会话挤掉：请带本地 afterId 重新 POST /sessions 续上", HttpStatus.GONE);
        }
        if (session == null || session.getState() == SessionState.CLOSED) {
            throw new GatewayException("SESSION_NOT_FOUND",
                "会话不存在或已过期：请带本地 afterId 重新 POST /sessions 续上", HttpStatus.NOT_FOUND);
        }
        return session;
    }

    /**
     * 关闭结果。
     *
     * @param closed 是否真的关掉了一个存在的会话
     */
    public record ClosedView(boolean closed) {
    }
}
