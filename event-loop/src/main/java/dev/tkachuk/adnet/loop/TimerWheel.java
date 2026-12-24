package dev.tkachuk.adnet.loop;

import java.util.function.Consumer;

/**
 * Timers for one thread. Setting and cancelling one takes the same few steps however many there are, which a heap cannot
 * offer, and a server with thousands of connections sets a timer for each.
 *
 * <p>Time is cut into ticks, and a tick belongs to a slot as an hour belongs to a place on a clock face. A timer lies in
 * the slot of its tick, perhaps for several rounds. It goes off up to one tick late and never early.
 */
final class TimerWheel {

    static final long NEVER = Long.MAX_VALUE;

    private final long startNanos;
    private final long tickNanos;
    private final Timer[] slots;
    private final int mask;

    /** One bit per slot: whether it holds timers. A cancelled timer can leave its bit behind, which only costs a look. */
    private final long[] occupied;

    /** Everything up to and including this tick has been handled. */
    private long currentTick;

    /**
     * A wheel whose time begins now.
     *
     * @param slotCount a power of two, at least 64
     */
    TimerWheel(long nowNanos, long tickNanos, int slotCount) {
        if (tickNanos <= 0) {
            throw new IllegalArgumentException("a tick must be longer than 0 ns, not " + tickNanos);
        }
        if (slotCount < 64 || Integer.bitCount(slotCount) != 1) {
            throw new IllegalArgumentException(
                    "the number of slots must be a power of two from 64 on, not " + slotCount);
        }
        this.startNanos = nowNanos;
        this.tickNanos = tickNanos;
        this.slots = new Timer[slotCount];
        for (int i = 0; i < slotCount; i++) {
            slots[i] = new Timer(0, () -> {});
        }
        this.mask = slotCount - 1;
        this.occupied = new long[slotCount / 64];
    }

    Timer schedule(long deadlineNanos, Runnable action) {
        long tick = Math.max(Math.ceilDiv(deadlineNanos - startNanos, tickNanos), currentTick + 1);
        Timer timer = new Timer(tick, action);
        int slot = (int) tick & mask;
        slots[slot].append(timer);
        occupied[slot >> 6] |= 1L << slot;
        return timer;
    }

    /** Hands every timer that is due by now to {@code runner}, the earlier ticks first. */
    void advance(long nowNanos, Consumer<Runnable> runner) {
        long targetTick = Math.floorDiv(nowNanos - startNanos, tickNanos);
        if (targetTick <= currentTick) {
            return;
        }
        // After a long pause every slot is looked at once, not once for each round that was missed.
        long steps = Math.min(targetTick - currentTick, slots.length);
        Timer due = new Timer(0, () -> {});
        for (long step = 1; step <= steps; step++) {
            collectDue((int) (currentTick + step) & mask, targetTick, due);
        }
        // Moved before anything runs: what an action schedules now belongs to a later tick.
        currentTick = targetTick;
        while (!due.isAlone()) {
            Timer timer = due.next;
            timer.unlink();
            runner.accept(timer.action);
        }
    }

    private void collectDue(int slot, long targetTick, Timer due) {
        Timer head = slots[slot];
        Timer timer = head.next;
        while (timer != head) {
            Timer following = timer.next;
            if (timer.deadlineTick <= targetTick) {
                timer.unlink();
                due.append(timer);
            }
            timer = following;
        }
        if (head.isAlone()) {
            occupied[slot >> 6] &= ~(1L << slot);
        }
    }

    /**
     * How long the thread may sleep. The next occupied slot can hold timers of a later round only, so the answer can be
     * too short, but never too long. {@link #NEVER} when there are no timers.
     */
    long nanosToNext(long nowNanos) {
        int first = (int) (currentTick + 1) & mask;
        for (int distance = 0; distance < slots.length; ) {
            int slot = (first + distance) & mask;
            long rest = occupied[slot >> 6] >>> slot;
            if (rest != 0) {
                long tick = currentTick + 1 + distance + Long.numberOfTrailingZeros(rest);
                return Math.max(startNanos + tick * tickNanos - nowNanos, 0);
            }
            distance += 64 - (slot & 63);
        }
        return NEVER;
    }
}
