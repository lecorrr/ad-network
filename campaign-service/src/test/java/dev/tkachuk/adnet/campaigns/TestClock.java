package dev.tkachuk.adnet.campaigns;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Stands still until a test moves it. */
final class TestClock extends Clock {

    /** 2026-12-14, a Monday, 23:30 UTC: the whole budget of the day is free. */
    static final Instant LATE = Instant.parse("2026-12-14T23:30:00Z");

    private volatile Instant now = LATE;

    void set(Instant now) {
        this.now = now;
    }

    @Override
    public Instant instant() {
        return now;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException("a day is a day in UTC here");
    }
}
