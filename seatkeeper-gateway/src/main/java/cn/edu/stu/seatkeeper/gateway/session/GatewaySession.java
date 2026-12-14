package cn.edu.stu.seatkeeper.gateway.session;

import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 一个在线客户端会话。
 *
 * <p>两个游标必须分清（设计 §3）：
 * <ul>
 *   <li>{@code lastDeliveredId}：网关**写进收件箱**的最大 id，受不变量 I1–I4 约束；</li>
 *   <li>{@code afterId}：客户端**确认收到**的最大 id，由客户端在拉取时带入。</li>
 * </ul>
 *
 * <p>读写都加锁：轮询线程写收件箱，HTTP 线程取收件箱，单会话竞争很低，用 {@code synchronized} 最直白。
 */
public final class GatewaySession {

    private final String sessionId;
    private final long userId;
    private final String clientId;
    private final Transport transport;
    private final int inboxCapacity;
    private final Deque<NotificationItem> inbox = new ArrayDeque<>();

    private long lastDeliveredId;
    private Instant lastActiveAt;
    private SessionState state = SessionState.NEW;
    private boolean overflow;

    /**
     * @param sessionId 网关生成的会话标识
     * @param userId 用户标识
     * @param clientId 客户端自报的设备标识
     * @param transport 传输方式
     * @param inboxCapacity 收件箱容量
     * @param now 创建时刻
     */
    public GatewaySession(String sessionId, long userId, String clientId, Transport transport,
                          int inboxCapacity, Instant now) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.clientId = clientId;
        this.transport = transport;
        this.inboxCapacity = inboxCapacity;
        this.lastActiveAt = now;
    }

    /**
     * 投递一批通知进收件箱。
     *
     * <p>逐条推进游标：第 k 条放进去，{@code lastDeliveredId} 就走到第 k 条；
     * 收件箱满时停止并置 {@code overflow}，游标停在最后一条真正进去的通知上（设计 E6：宁重复不丢失）。
     *
     * @param items 按 id 升序的通知
     * @param now 当前时刻
     * @return 实际入箱条数
     */
    public synchronized int offer(List<NotificationItem> items, Instant now) {
        touch(now);
        int accepted = 0;
        for (NotificationItem item : items) {
            if (item.id() <= lastDeliveredId) {
                continue;
            }
            if (inbox.size() >= inboxCapacity) {
                overflow = true;
                break;
            }
            inbox.addLast(item);
            lastDeliveredId = item.id();
            accepted++;
        }
        return accepted;
    }

    /**
     * 客户端拉取并确认。
     *
     * <p>先把 {@code id <= afterId} 的条目从箱头移除（客户端已确认），
     * 再返回 {@code id > afterId} 的至多 {@code limit} 条；**不删除**它们，
     * 这样客户端没收到/没确认时下次还能拿到 → 语义是 at-least-once（设计 §4）。
     *
     * @param afterId 客户端已确认的最大 id
     * @param limit 本次最多返回条数
     * @param now 当前时刻
     * @return 待客户端消费的通知，按 id 升序
     */
    public synchronized List<NotificationItem> drainAfter(long afterId, int limit, Instant now) {
        touch(now);
        while (!inbox.isEmpty() && inbox.peekFirst().id() <= afterId) {
            inbox.removeFirst();
        }
        List<NotificationItem> result = new ArrayList<>(Math.min(limit, inbox.size()));
        for (NotificationItem item : inbox) {
            if (item.id() <= afterId) {
                continue;
            }
            if (result.size() >= limit) {
                break;
            }
            result.add(item);
        }
        return result;
    }

    /**
     * 把会话游标续到客户端承诺的断点（W5 的“重连不重放”）。
     *
     * <p>客户端在 {@code POST /sessions} 里带 {@code afterId}，含义是“这条及之前的我都处理过了”。
     * 两条规则：
     * <ul>
     *   <li>**只增不减**：{@code afterId <= lastDeliveredId} 时忽略，只更新活跃时间——
     *       客户端不能把网关已经投递过的游标往回拉；</li>
     *   <li>续点之后，收件箱里 {@code id <= afterId} 的条目一并清掉（客户端已确认，留着只会重复）。</li>
     * </ul>
     *
     * <p>语义风险：客户端若谎报一个超前游标，中间的通知不会再被拉取。这是客户端承诺，
     * 网关只能记 {@code session_resumed_ahead} 日志提醒排查，见 {@link SessionStore#create}。
     *
     * @param afterId 客户端已确认的最大 id
     * @param now 当前时刻
     * @return 游标是否真的前进了
     */
    public synchronized boolean resumeFrom(long afterId, Instant now) {
        boolean advanced = false;
        if (afterId > lastDeliveredId) {
            while (!inbox.isEmpty() && inbox.peekFirst().id() <= afterId) {
                inbox.removeFirst();
            }
            lastDeliveredId = afterId;
            advanced = true;
        }
        touch(now);
        return advanced;
    }

    /**
     * 把游标**退回**客户端断点（WS 重连专用，与 {@link #resumeFrom} 方向相反）。
     *
     * <p>为什么需要：WS 没有收件箱可回放，网关游标只按"发送成功"推进；客户端断线期间
     * 若网关已尝试发送但没收到确认，游标可能比客户端实际处理的位置更靠前。重连时客户端
     * 带着自己的 {@code afterId}，网关把游标退回去，断线期间的通知就会被重新推送。
     *
     * <p>语义是 **at-least-once**：可能重复，客户端必须按 {@code id} 去重。
     * 只在 {@code afterId < lastDeliveredId}（游标更旧）时倒退；更靠前的断点由
     * {@link #resumeFrom} 处理，避免客户端谎报导致跳消息。
     *
     * @param afterId 客户端已确认的最大 id
     * @param now 当前时刻
     * @return 游标是否真的倒退了
     */
    public synchronized boolean rewindCursor(long afterId, Instant now) {
        if (afterId >= lastDeliveredId) {
            touch(now);
            return false;
        }
        lastDeliveredId = afterId;
        while (!inbox.isEmpty() && inbox.peekFirst().id() <= afterId) {
            inbox.removeFirst();
        }
        touch(now);
        return true;
    }

    /**
     * @param id 游标
     * @return 收件箱里是否还有该 id 之后的通知（决定 {@code hasMore}）
     */
    public synchronized boolean hasMoreAfter(long id) {
        for (NotificationItem item : inbox) {
            if (item.id() > id) {
                return true;
            }
        }
        return false;
    }

    /**
     * 标记活跃：更新 {@code lastActiveAt}，NEW → ACTIVE。
     *
     * @param now 当前时刻
     */
    public synchronized void touch(Instant now) {
        this.lastActiveAt = now;
        if (state == SessionState.NEW) {
            state = SessionState.ACTIVE;
        }
    }

    /** 关闭会话并清空收件箱。 */
    public synchronized void close() {
        state = SessionState.CLOSED;
        inbox.clear();
    }

    /** @return 会话标识 */
    public String getSessionId() {
        return sessionId;
    }

    /** @return 用户标识 */
    public long getUserId() {
        return userId;
    }

    /** @return 客户端设备标识 */
    public String getClientId() {
        return clientId;
    }

    /** @return 传输方式 */
    public Transport getTransport() {
        return transport;
    }

    /** @return 网关已投递到的最大 id */
    public synchronized long getLastDeliveredId() {
        return lastDeliveredId;
    }

    /** @return 最近活跃时刻 */
    public synchronized Instant getLastActiveAt() {
        return lastActiveAt;
    }

    /** @return 会话状态 */
    public synchronized SessionState getState() {
        return state;
    }

    /** @return 收件箱当前条数 */
    public synchronized int getInboxSize() {
        return inbox.size();
    }

    /** @return 收件箱是否曾经溢出 */
    public synchronized boolean isOverflow() {
        return overflow;
    }
}
