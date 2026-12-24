package dev.tkachuk.adnet.engine;

/**
 * Gives every ad that is served a number of its own, without asking anybody. For one thread.
 *
 * <pre>
 *  62                  22 21      12 11    8 7        0
 * |  ms since 2026-01-01  |  server  |  loop  | sequence |
 * </pre>
 *
 * <p>The number says when and by which server the ad was served, so neither has to be stored next to it.
 */
public final class ImpressionIds {

    public static final int MAX_SERVER = 1023;
    public static final int MAX_LOOP = 15;

    /** 2026-01-01T00:00Z. 41 bits of milliseconds last until 2095. */
    private static final long EPOCH_MILLIS = 1_767_225_600_000L;

    private static final int TIME_SHIFT = 22;
    private static final int SEQUENCES = 256;

    private final long source;
    private long lastMillis;
    private int sequence;

    public ImpressionIds(int server, int loop) {
        if (server < 0 || server > MAX_SERVER) {
            throw new IllegalArgumentException("a server has a number from 0 to " + MAX_SERVER + ", not " + server);
        }
        if (loop < 0 || loop > MAX_LOOP) {
            throw new IllegalArgumentException("a loop has a number from 0 to " + MAX_LOOP + ", not " + loop);
        }
        this.source = ((long) server << 12) | ((long) loop << 8);
    }

    /** A new number, larger than all before it, also when the clock is set back or 256 numbers a ms are not enough. */
    public long next(long nowMillis) {
        long millis = nowMillis - EPOCH_MILLIS;
        if (millis > lastMillis) {
            lastMillis = millis;
            sequence = 0;
        } else if (++sequence == SEQUENCES) {
            // Borrowed from the future. The clock catches up as soon as the rush is over.
            lastMillis++;
            sequence = 0;
        }
        return (lastMillis << TIME_SHIFT) | source | sequence;
    }

    public static long timeMillis(long impressionId) {
        return (impressionId >>> TIME_SHIFT) + EPOCH_MILLIS;
    }

    public static int server(long impressionId) {
        return (int) (impressionId >>> 12) & MAX_SERVER;
    }
}
