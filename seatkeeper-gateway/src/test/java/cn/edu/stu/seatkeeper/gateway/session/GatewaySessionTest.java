package cn.edu.stu.seatkeeper.gateway.session;

import static org.assertj.core.api.Assertions.assertThat;

import cn.edu.stu.seatkeeper.gateway.upstream.NotificationItem;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 游标语义（设计 §3 的 I1–I4 与 at-least-once）。 */
class GatewaySessionTest {

    private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");

    private GatewaySession newSession(int capacity) {
        return new GatewaySession("s1", 1L, "c1", Transport.POLL, capacity, NOW);
    }

    private static NotificationItem item(long id) {
        return new NotificationItem(id, "SYSTEM", "n" + id, false, "2026-11-30T00:00:00+08:00");
    }

    @Test
    @DisplayName("投递按 id 升序推进游标，重复 id 被忽略")
    void offerAdvancesCursorMonotonically() {
        GatewaySession session = newSession(10);

        session.offer(List.of(item(1), item(2), item(2), item(3)), NOW);

        assertThat(session.getLastDeliveredId()).isEqualTo(3);
        assertThat(session.getInboxSize()).isEqualTo(3);
    }

    @Test
    @DisplayName("收件箱满时停在容量处并置 overflow，游标不超前")
    void overflowStopsAtCapacity() {
        GatewaySession session = newSession(2);

        session.offer(List.of(item(1), item(2), item(3), item(4)), NOW);

        assertThat(session.getLastDeliveredId()).isEqualTo(2);
        assertThat(session.getInboxSize()).isEqualTo(2);
        assertThat(session.isOverflow()).isTrue();
    }

    @Test
    @DisplayName("客户端确认后才移除，未确认的会再次返回（at-least-once）")
    void drainKeepsUnacknowledgedItems() {
        GatewaySession session = newSession(10);
        session.offer(List.of(item(1), item(2), item(3)), NOW);

        List<NotificationItem> first = session.drainAfter(0, 2, NOW);
        assertThat(first).extracting(NotificationItem::id).containsExactly(1L, 2L);

        List<NotificationItem> second = session.drainAfter(0, 10, NOW);
        assertThat(second).extracting(NotificationItem::id).containsExactly(1L, 2L, 3L);

        List<NotificationItem> third = session.drainAfter(2, 10, NOW);
        assertThat(third).extracting(NotificationItem::id).containsExactly(3L);
        assertThat(session.getInboxSize()).isEqualTo(1);
        assertThat(session.hasMoreAfter(3)).isFalse();
    }

    @Test
    @DisplayName("空收件箱返回空页，游标不动")
    void emptyInboxDoesNotAdvance() {
        GatewaySession session = newSession(10);

        assertThat(session.drainAfter(0, 10, NOW)).isEmpty();
        assertThat(session.getLastDeliveredId()).isZero();
    }

    @Test
    @DisplayName("活跃时间随请求刷新，NEW → ACTIVE")
    void touchMovesToActive() {
        GatewaySession session = newSession(10);

        session.touch(NOW.plus(Duration.ofSeconds(3)));

        assertThat(session.getState()).isEqualTo(SessionState.ACTIVE);
        assertThat(session.getLastActiveAt()).isEqualTo(NOW.plus(Duration.ofSeconds(3)));
    }

    @Test
    @DisplayName("续点只增不减：小于当前游标的 afterId 被忽略")
    void resumeFromNeverMovesBackwards() {
        GatewaySession session = newSession(10);
        session.offer(List.of(item(1), item(2), item(3)), NOW);

        assertThat(session.resumeFrom(2, NOW)).isFalse();
        assertThat(session.getLastDeliveredId()).isEqualTo(3);
        assertThat(session.getInboxSize()).isEqualTo(3);
    }

    @Test
    @DisplayName("续点前进时清掉已确认条目，避免重连后重复投递")
    void resumeFromPrunesAcknowledgedItems() {
        GatewaySession session = newSession(10);
        session.offer(List.of(item(1), item(2), item(3), item(4)), NOW);

        assertThat(session.resumeFrom(6, NOW)).isTrue();

        assertThat(session.getLastDeliveredId()).isEqualTo(6);
        assertThat(session.getInboxSize()).isZero();
        assertThat(session.drainAfter(6, 10, NOW)).isEmpty();
    }

    @Test
    @DisplayName("续到空箱之外也允许（网关重启后客户端游标可能超前）")
    void resumeFromCanJumpAheadOfInbox() {
        GatewaySession session = newSession(10);

        assertThat(session.resumeFrom(120, NOW)).isTrue();

        assertThat(session.getLastDeliveredId()).isEqualTo(120);
        assertThat(session.getInboxSize()).isZero();
        assertThat(session.drainAfter(120, 10, NOW)).isEmpty();
    }
}
