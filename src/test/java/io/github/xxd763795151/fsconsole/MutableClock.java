package io.github.xxd763795151.fsconsole;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

/** 测试用时钟：跟随系统时间，可整体向前拨动（用于租约到期、告警持续时间等）。 */
final class MutableClock extends Clock {

    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);
    private final ZoneId zone;

    MutableClock(ZoneId zone) {
        this.zone = zone;
    }

    void advance(Duration d) {
        offset.updateAndGet(o -> o.plus(d));
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        MutableClock c = new MutableClock(zone);
        c.offset.set(offset.get());
        return c;
    }

    @Override
    public Instant instant() {
        return Instant.now().plus(offset.get());
    }
}
