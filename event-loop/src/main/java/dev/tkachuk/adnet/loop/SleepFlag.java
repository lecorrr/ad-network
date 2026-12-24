package dev.tkachuk.adnet.loop;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells writers whether the loop has to be woken. Waking a selector is a system call, so it is only done when the loop
 * may be asleep, and only by one of the writers.
 *
 * <p>Both sides write one variable and then read the other's: the loop sets the flag and looks at the queue, a writer
 * fills the queue and looks at the flag. All four accesses are volatile, so they have one order that both sides agree
 * on, and at least one of the two sees what the other wrote. With anything weaker both could miss each other, and a
 * task would wait until the next timer.
 */
final class SleepFlag {

    private final AtomicBoolean asleep = new AtomicBoolean();

    /** The loop, before its last look at the queue. */
    void prepare() {
        asleep.set(true);
    }

    /** The loop, when it is awake again. */
    void cancel() {
        if (asleep.getPlain()) {
            asleep.set(false);
        }
    }

    /** A writer, after it has added a task. True for the one writer that has to wake the loop. */
    boolean wake() {
        return asleep.get() && asleep.compareAndSet(true, false);
    }
}
