package cn.edu.stu.seatkeeper.gateway.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/**
 * 可控时钟：单测里用 {@link #advance(Duration)} 推进时间，不必真的 sleep。
 */
public final class MutableClock extends Clock {

    private Instant instant;
    private final ZoneId zone;

    /**
     * @param instant 初始时刻
     */
    public MutableClock(Instant instant) {
        this(instant, ZoneId.of("Asia/Shanghai"));
    }

    /**
     * @param instant 初始时刻
     * @param zone 时区
     */
    public MutableClock(Instant instant, ZoneId zone) {
        this.instant = instant;
        this.zone = zone;
    }

    /**
     * @param duration 前进的时长
     */
    public void advance(Duration duration) {
        instant = instant.plus(duration);
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
        return new MutableClock(instant, newZone);
    }

    @Override
    public Instant instant() {
        return instant;
    }
}
