package cn.edu.stu.seatkeeper.gateway.session;

import static org.assertj.core.api.Assertions.assertThat;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.gateway.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 会话生命周期：复用、踢最旧、TTL 回收。 */
class SessionStoreTest {

    private GatewayProperties properties;
    private MutableClock clock;
    private SessionStore store;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.getSession().setMaxPerUser(2);
        properties.getSession().setTtlSeconds(300);
        clock = new MutableClock(Instant.parse("2026-11-30T00:00:00Z"));
        store = new SessionStore(properties, clock);
    }

    @Test
    @DisplayName("同 clientId 重连复用旧会话，不新增槽位")
    void reusesSessionForSameClientId() {
        String first = store.create(1L, "javafx-c1").session().getSessionId();
        clock.advance(Duration.ofSeconds(10));
        String second = store.create(1L, "javafx-c1").session().getSessionId();

        assertThat(second).isEqualTo(first);
        assertThat(store.sessionsOf(1L)).hasSize(1);
    }

    @Test
    @DisplayName("同用户超过上限时踢掉最久未活跃的会话，并记入被踢集合")
    void evictsOldestSession() {
        GatewaySession first = store.create(1L, "c1").session();
        clock.advance(Duration.ofSeconds(5));
        GatewaySession second = store.create(1L, "c2").session();
        clock.advance(Duration.ofSeconds(5));

        SessionStore.Created created = store.create(1L, "c3");

        assertThat(created.evicted()).isNotNull();
        assertThat(created.evicted().getSessionId()).isEqualTo(first.getSessionId());
        assertThat(store.find(first.getSessionId())).isNull();
        assertThat(store.isEvicted(first.getSessionId())).isTrue();
        assertThat(store.find(second.getSessionId())).isNotNull();
        assertThat(store.sessionsOf(1L)).hasSize(2);
    }

    @Test
    @DisplayName("空闲超过 TTL 的会话被回收")
    void cleanupRemovesExpiredSession() {
        GatewaySession session = store.create(1L, "c1").session();
        clock.advance(Duration.ofSeconds(301));

        store.cleanupExpired();

        assertThat(store.find(session.getSessionId())).isNull();
        assertThat(store.userIds()).isEmpty();
    }

    @Test
    @DisplayName("关闭会话后查不到，且不影响其他会话")
    void closeRemovesOnlyThatSession() {
        GatewaySession first = store.create(1L, "c1").session();
        GatewaySession second = store.create(1L, "c2").session();

        assertThat(store.close(first.getSessionId())).isTrue();

        assertThat(store.find(first.getSessionId())).isNull();
        assertThat(store.find(second.getSessionId())).isNotNull();
        assertThat(store.close("not-exist")).isFalse();
    }
}
