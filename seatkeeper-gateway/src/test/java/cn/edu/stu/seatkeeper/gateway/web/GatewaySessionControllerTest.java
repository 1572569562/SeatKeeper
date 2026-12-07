package cn.edu.stu.seatkeeper.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.session.SessionStore;
import cn.edu.stu.seatkeeper.gateway.support.MutableClock;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationPage;
import cn.edu.stu.seatkeeper.gateway.upstream.NotificationSource;
import cn.edu.stu.seatkeeper.model.result.Result;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 控制器层：续点建会话与无状态补拉的边界。 */
class GatewaySessionControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");

    private SessionStore store;
    private FakeSource source;
    private GatewaySessionController controller;

    /** 可断言调用参数的假数据源。 */
    private static final class FakeSource implements NotificationSource {

        private long lastUserId;
        private long lastAfterId;
        private int lastLimit;
        private int calls;

        @Override
        public NotificationPage fetch(long userId, long afterId, int limit) {
            lastUserId = userId;
            lastAfterId = afterId;
            lastLimit = limit;
            calls++;
            return NotificationPage.of(
                List.of(new NotificationItem(101L, "RESERVATION", "x", false, "2026-12-07T00:00:00+08:00")),
                101L, false);
        }
    }

    @BeforeEach
    void setUp() {
        GatewayProperties properties = new GatewayProperties();
        MutableClock clock = new MutableClock(NOW);
        store = new SessionStore(properties, clock);
        source = new FakeSource();
        controller = new GatewaySessionController(store, properties, clock, source);
    }

    @Test
    @DisplayName("补拉接口直接问上游，不创建任何会话")
    void backlogDoesNotCreateSession() {
        Result<NotificationPageView> result = controller.backlog(10001L, 100L, 50);

        assertThat(result.code()).isEqualTo("OK");
        assertThat(result.data().items()).hasSize(1);
        assertThat(result.data().lastId()).isEqualTo(101L);
        assertThat(source.calls).isEqualTo(1);
        assertThat(source.lastUserId).isEqualTo(10001L);
        assertThat(source.lastAfterId).isEqualTo(100L);
        assertThat(store.userIds()).isEmpty();
    }

    @Test
    @DisplayName("补拉接口把 limit 夹在 1..100")
    void backlogClampsLimit() {
        controller.backlog(10001L, 0L, 0);
        assertThat(source.lastLimit).isEqualTo(1);

        controller.backlog(10001L, 0L, 5000);
        assertThat(source.lastLimit).isEqualTo(100);
    }

    @Test
    @DisplayName("补拉参数非法返回 400")
    void backlogRejectsBadArguments() {
        assertThatThrownBy(() -> controller.backlog(0L, 0L, 50))
            .isInstanceOf(GatewayException.class)
            .extracting(e -> ((GatewayException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThatThrownBy(() -> controller.backlog(10001L, -1L, 50))
            .isInstanceOf(GatewayException.class)
            .extracting(e -> ((GatewayException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(source.calls).isZero();
    }

    @Test
    @DisplayName("建会话带 afterId 时游标从断点起步，负值 400")
    void createWithResumePoint() {
        Result<SessionView> result = controller.create(new CreateSessionRequest(10001L, "c1", 120L));

        assertThat(result.data().lastDeliveredId()).isEqualTo(120);
        assertThat(result.data().state()).isEqualTo("ACTIVE");

        assertThatThrownBy(() -> controller.create(new CreateSessionRequest(10001L, "c2", -5L)))
            .isInstanceOf(GatewayException.class);
    }
}
