package cn.edu.stu.seatkeeper.gateway.poll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.GatewaySession;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.support.MutableClock;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationPage;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationSource;
import cn.edu.stu.seatkeeper.gateway.upstream.UpstreamException;
import cn.edu.stu.seatkeeper.gateway.ws.WsConnectionRegistry;
import cn.edu.stu.seatkeeper.gateway.ws.WsFrames;
import cn.edu.stu.seatkeeper.gateway.ws.WsPusher;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 轮询算法（设计 §5）：minCursor、多轮、空页不推进、失败不推进。 */
class NotificationPollerTest {

    private GatewayProperties properties;
    private MutableClock clock;
    private SessionStore store;
    private WsPusher wsPusher;
    private final AtomicReference<NotificationPage> nextPage = new AtomicReference<>();
    private final List<Long> requestedCursors = new ArrayList<>();
    private final AtomicReference<UpstreamException> failure = new AtomicReference<>();

    private final NotificationSource source = (userId, afterId, limit) -> {
        requestedCursors.add(afterId);
        UpstreamException error = failure.get();
        if (error != null) {
            throw error;
        }
        return nextPage.get();
    };

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.getPoll().setPageSize(50);
        properties.getPoll().setMaxRounds(5);
        clock = new MutableClock(Instant.parse("2026-11-30T00:00:00Z"));
        store = new SessionStore(properties, clock);
        wsPusher = new WsPusher(new WsConnectionRegistry(), new WsFrames(new ObjectMapper()),
            store, properties, clock);
    }

    private NotificationPoller poller() {
        return new NotificationPoller(store, source, wsPusher, properties, clock);
    }

    private static NotificationItem item(long id) {
        return new NotificationItem(id, "SYSTEM", "n" + id, false, "2026-11-30T00:00:00+08:00");
    }

    @Test
    @DisplayName("一批 3 条：游标 0→3，收件箱 3 条，只拉一次")
    void deliversBatchAndAdvancesCursor() {
        GatewaySession session = store.create(1L, "c1").session();
        nextPage.set(NotificationPage.of(List.of(item(1), item(2), item(3)), 3L, false));

        poller().pollUser(1L);

        assertThat(session.getLastDeliveredId()).isEqualTo(3);
        assertThat(session.getInboxSize()).isEqualTo(3);
        assertThat(requestedCursors).containsExactly(0L);
    }

    @Test
    @DisplayName("空页不推进游标（设计 §3 原则 3）")
    void emptyPageDoesNotAdvance() {
        GatewaySession session = store.create(1L, "c1").session();
        nextPage.set(NotificationPage.of(List.of(), 5L, false));

        poller().pollUser(1L);

        assertThat(session.getLastDeliveredId()).isZero();
        assertThat(requestedCursors).containsExactly(0L);
    }

    @Test
    @DisplayName("hasMore 时继续拉，直到没有更多")
    void followsPagination() {
        GatewaySession session = store.create(1L, "c1").session();
        NotificationPoller poller = new NotificationPoller(store, new NotificationSource() {
            private int round;

            @Override
            public NotificationPage fetch(long userId, long afterId, int limit) {
                requestedCursors.add(afterId);
                round++;
                if (round == 1) {
                    return NotificationPage.of(List.of(item(1), item(2)), 2L, true);
                }
                return NotificationPage.of(List.of(item(3)), 3L, false);
            }
        }, wsPusher, properties, clock);

        poller.pollUser(1L);

        assertThat(session.getLastDeliveredId()).isEqualTo(3);
        assertThat(session.getInboxSize()).isEqualTo(3);
        assertThat(requestedCursors).containsExactly(0L, 2L);
    }

    @Test
    @DisplayName("起点用所有会话的最小游标：落后会话不会漏消息")
    void usesMinimumCursorAcrossSessions() {
        GatewaySession ahead = store.create(1L, "c1").session();
        GatewaySession behind = store.create(1L, "c2").session();
        ahead.offer(List.of(item(1), item(2), item(3)), Instant.now(clock));
        nextPage.set(NotificationPage.of(List.of(item(4), item(5)), 5L, false));

        poller().pollUser(1L);

        assertThat(requestedCursors).containsExactly(0L);
        assertThat(behind.getLastDeliveredId()).isEqualTo(5);
        assertThat(ahead.getLastDeliveredId()).isEqualTo(5);
        assertThat(behind.getInboxSize()).isEqualTo(2);
    }

    @Test
    @DisplayName("上游失败向上抛，游标保持不动；tick 吞掉异常不中断其他用户")
    void upstreamFailureDoesNotAdvance() {
        GatewaySession session = store.create(1L, "c1").session();
        failure.set(new UpstreamException("UPSTREAM_UNAVAILABLE", "connect refused"));

        assertThatThrownBy(() -> poller().pollUser(1L)).isInstanceOf(UpstreamException.class);
        poller().tick();

        assertThat(session.getLastDeliveredId()).isZero();
        assertThat(session.getInboxSize()).isZero();
    }
}
