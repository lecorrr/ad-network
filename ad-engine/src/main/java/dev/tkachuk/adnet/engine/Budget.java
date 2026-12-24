package dev.tkachuk.adnet.engine;

import java.util.concurrent.atomic.AtomicLong;

/**
 * What this server may still spend for one campaign today. The money is on loan from campaign-service, which never lends
 * more than the day's budget, so a budget cannot be overspent however many servers there are.
 *
 * <p>The day and the money are one number, so they change together: a click just after midnight cannot be paid from what
 * was lent for yesterday. The money has the lower 47 bits, room for 140 million units of a currency in micros.
 */
public final class Budget {

    static final long MAX_MICROS = (1L << 47) - 1;

    private static final int DAY_SHIFT = 47;

    private final AtomicLong dayAndMicros = new AtomicLong();

    /** Set when the campaign could have been shown but had no money, so that a loan is asked for only when needed. */
    private volatile boolean wanted;

    /** Whether a click at this price could be paid now. If not, the campaign is noted as wanting a loan. */
    boolean covers(int day, long micros) {
        if (left(day) >= micros) {
            return true;
        }
        if (!wanted) {
            wanted = true;
        }
        return false;
    }

    /** Pays a click, or returns false and pays nothing. */
    public boolean charge(int day, long micros) {
        requireAmount(micros);
        while (true) {
            long current = dayAndMicros.get();
            if (dayOf(current) != day || microsOf(current) < micros) {
                return false;
            }
            if (dayAndMicros.compareAndSet(current, current - micros)) {
                return true;
            }
        }
    }

    /**
     * Adds a loan. What is left of an earlier day is gone: it was a part of that day's budget. And a loan that arrives
     * after its day is over changes nothing.
     */
    public void lend(int day, long micros) {
        requireAmount(micros);
        dayAndMicros.updateAndGet(current -> {
            if (day < dayOf(current)) {
                return current;
            }
            long total = day == dayOf(current) ? microsOf(current) + micros : micros;
            requireAmount(total);
            return ((long) day << DAY_SHIFT) | total;
        });
        // Requests did not wait for this loan, so some have wanted money again in the meantime, and that is settled
        // now.
        // A request that looked at the money just before it came can still want some, and then the server borrows once
        // more than it had to. A wish that gets lost here comes back with the next request.
        wanted = false;
    }

    /** Takes what is left of a day, to give it back. */
    public long takeBack(int day) {
        while (true) {
            long current = dayAndMicros.get();
            if (dayOf(current) != day) {
                return 0;
            }
            if (dayAndMicros.compareAndSet(current, current - microsOf(current))) {
                return microsOf(current);
            }
        }
    }

    public long left(int day) {
        long current = dayAndMicros.get();
        return dayOf(current) == day ? microsOf(current) : 0;
    }

    /** True once after the campaign has wanted money. */
    public boolean takeWanted() {
        if (!wanted) {
            return false;
        }
        wanted = false;
        return true;
    }

    private static int dayOf(long dayAndMicros) {
        return (int) (dayAndMicros >>> DAY_SHIFT);
    }

    private static long microsOf(long dayAndMicros) {
        return dayAndMicros & MAX_MICROS;
    }

    private static void requireAmount(long micros) {
        if (micros <= 0 || micros > MAX_MICROS) {
            throw new IllegalArgumentException("not an amount that can be lent or charged: " + micros);
        }
    }
}
