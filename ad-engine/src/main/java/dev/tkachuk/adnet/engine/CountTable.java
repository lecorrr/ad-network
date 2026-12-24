package dev.tkachuk.adnet.engine;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;

/**
 * Counts how often something has happened in a stretch of time, for millions of keys, from many threads, without locks
 * and in a fixed amount of memory outside the heap. The server keeps in it how often a person has seen a campaign today,
 * and which ads have been clicked.
 *
 * <p>A key belongs to one bucket of eight entries. A bucket is one cache line, so an answer costs one trip to memory. An
 * entry is a single {@code long}, and every change is one compare-and-set:
 *
 * <pre>
 *  63                    24 23         8 7       0
 * |  40 bits of the key    |   period   |  count  |
 * </pre>
 *
 * <p>What this gives up for that: two keys of one bucket that share all 40 bits count as one, which happens to one key in
 * about 10^11. And when all eight entries of a bucket are in use, {@link WhenFull} decides.
 *
 * <p>Periods are numbers that grow by one: days, or half hours. They are compared modulo 2^16, so an entry that nobody
 * has overwritten for 32,768 periods would come back to life. With half hours that is a server that runs for 22 months.
 */
public final class CountTable {

    /** What to do with a new key whose bucket is full. */
    public enum WhenFull {
        /** Forget the entry with the lowest count. Right for a limit on views: at worst an ad is seen once too often. */
        FORGET_ANOTHER,
        /** Count nothing and say {@link #FULL}. Right for clicks: a click that cannot be remembered is not charged. */
        REFUSE
    }

    /** The answer of {@link #add} when there was no room. */
    public static final int FULL = -1;

    /** Counting stops here. */
    public static final int MAX_COUNT = 0xff;

    private static final int ENTRIES = 8;
    private static final int BUCKET_BYTES = ENTRIES * Long.BYTES;
    private static final int PERIOD_SHIFT = 8;
    private static final int TAG_SHIFT = 24;
    private static final VarHandle ENTRY = ValueLayout.JAVA_LONG.varHandle();

    private final MemorySegment memory;
    private final long bucketMask;
    private final int livePeriods;
    private final WhenFull whenFull;

    /**
     * A table with at least {@code entries} entries. Some buckets fill up long before the whole table does: when half of
     * the entries are in use, one new key in 120 has found its bucket full, and when a quarter is, one in 7,000.
     *
     * @param livePeriods how many periods an entry counts for, the one it was made in included
     */
    public CountTable(long entries, int livePeriods, WhenFull whenFull) {
        if (entries < 1 || entries > 1L << 33) {
            throw new IllegalArgumentException("a table with " + entries + " entries");
        }
        if (livePeriods < 1 || livePeriods > Short.MAX_VALUE) {
            throw new IllegalArgumentException("entries that live for " + livePeriods + " periods");
        }
        long buckets = 1;
        while (buckets * ENTRIES < entries) {
            buckets *= 2;
        }
        this.memory = Arena.ofAuto().allocate(buckets * BUCKET_BYTES, BUCKET_BYTES);
        this.bucketMask = buckets - 1;
        this.livePeriods = livePeriods;
        this.whenFull = whenFull;
    }

    /** Mixes two numbers into one key (the finisher of SplitMix64). */
    public static long key(long a, long b) {
        long h = (a * 0x9E3779B97F4A7C15L) ^ b;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    /** How often {@code key} was counted in the periods that are still alive in {@code period}. */
    public int count(long key, int period) {
        long bucket = bucketOf(key);
        for (int i = 0; i < ENTRIES; i++) {
            long entry = (long) ENTRY.getAcquire(memory, bucket + i * (long) Long.BYTES);
            if (isLive(entry, period) && isOf(entry, key)) {
                return countOf(entry);
            }
        }
        return 0;
    }

    /**
     * Counts {@code key} once more. Returns the new count, at most {@link #MAX_COUNT}, or {@link #FULL}.
     *
     * <p>In a table that {@linkplain WhenFull#REFUSE refuses}, exactly one of several threads that add a new key at once
     * gets 1, as long as all of them give the same period for it. An entry in use is never freed for that period, so the
     * first free one is the same for all of them, and only one can take it.
     */
    public int add(long key, int period) {
        long bucket = bucketOf(key);
        while (true) {
            long free = -1;
            long freeEntry = 0;
            long lowest = -1;
            long lowestEntry = 0;
            boolean lostRace = false;
            for (int i = 0; i < ENTRIES; i++) {
                long at = bucket + i * (long) Long.BYTES;
                long entry = (long) ENTRY.getVolatile(memory, at);
                if (!isLive(entry, period)) {
                    if (free < 0) {
                        free = at;
                        freeEntry = entry;
                    }
                } else if (isOf(entry, key)) {
                    int count = countOf(entry);
                    if (count == MAX_COUNT) {
                        return count;
                    }
                    if (ENTRY.compareAndSet(memory, at, entry, entry + 1)) {
                        return count + 1;
                    }
                    lostRace = true;
                    break;
                } else if (lowest < 0 || countOf(entry) < countOf(lowestEntry)) {
                    lowest = at;
                    lowestEntry = entry;
                }
            }
            if (lostRace) {
                continue;
            }
            if (free < 0) {
                if (whenFull == WhenFull.REFUSE) {
                    return FULL;
                }
                free = lowest;
                freeEntry = lowestEntry;
            }
            if (ENTRY.compareAndSet(memory, free, freeEntry, firstEntry(key, period))) {
                return 1;
            }
        }
    }

    public long bytes() {
        return memory.byteSize();
    }

    private long bucketOf(long key) {
        return (key & bucketMask) * BUCKET_BYTES;
    }

    private static long firstEntry(long key, int period) {
        return ((key >>> TAG_SHIFT) << TAG_SHIFT) | ((long) (period & 0xffff) << PERIOD_SHIFT) | 1;
    }

    /**
     * An entry in use has a count, so memory full of zeros is an empty table. An entry of a later period than the
     * caller's is alive too: another thread may already be there.
     */
    private boolean isLive(long entry, int period) {
        short age = (short) (period - (int) (entry >>> PERIOD_SHIFT));
        return countOf(entry) != 0 && age < livePeriods;
    }

    private static boolean isOf(long entry, long key) {
        return entry >>> TAG_SHIFT == key >>> TAG_SHIFT;
    }

    private static int countOf(long entry) {
        return (int) entry & MAX_COUNT;
    }
}
