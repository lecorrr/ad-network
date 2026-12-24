package dev.tkachuk.adnet.loop;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A bounded queue for many writers and one reader, without locks.
 *
 * <p>A writer takes a place by moving the tail, then puts its item there. Between the two steps the place is taken but
 * empty, and the reader treats it as "nothing yet": it does not wait for the writer, and it does not skip the place, so
 * the order of the places is the order of the items.
 */
final class MpscQueue<T> {

    private static final VarHandle SLOT = MethodHandles.arrayElementVarHandle(Object[].class);
    private static final VarHandle CURSOR = MethodHandles.arrayElementVarHandle(long[].class);

    /** The cursors lie 128 bytes apart, so that writers moving the tail do not slow down the reader at the head. */
    private static final int HEAD = 16;

    private static final int TAIL = 32;

    private final @Nullable Object[] slots;
    private final int mask;
    private final long[] cursors = new long[48];

    /**
     * An empty queue.
     *
     * @param capacity how many items fit; rounded up to a power of two
     */
    MpscQueue(int capacity) {
        if (capacity < 1 || capacity > 1 << 30) {
            throw new IllegalArgumentException("capacity must be between 1 and 2^30, not " + capacity);
        }
        int size = capacity == 1 ? 1 : Integer.highestOneBit(capacity - 1) << 1;
        this.slots = new Object[size];
        this.mask = size - 1;
    }

    /** Any thread. Returns false when the queue is full. */
    boolean offer(T item) {
        Objects.requireNonNull(item);
        long tail;
        do {
            tail = (long) CURSOR.getVolatile(cursors, TAIL);
            // The reader empties a slot before it moves the head, so whoever sees the new head finds the slot empty.
            long head = (long) CURSOR.getAcquire(cursors, HEAD);
            if (tail - head >= slots.length) {
                return false;
            }
        } while (!CURSOR.compareAndSet(cursors, TAIL, tail, tail + 1));
        SLOT.setRelease(slots, (int) tail & mask, item);
        return true;
    }

    /** The reader only. Null when there is nothing, or when the next writer has not put its item down yet. */
    @SuppressWarnings("unchecked")
    @Nullable T poll() {
        long head = (long) CURSOR.get(cursors, HEAD);
        int index = (int) head & mask;
        Object item = SLOT.getAcquire(slots, index);
        if (item == null) {
            return null;
        }
        SLOT.set(slots, index, (Object) null);
        CURSOR.setRelease(cursors, HEAD, head + 1);
        return (T) item;
    }

    /** The reader only. False as soon as a writer has taken a place, even if its item is not there yet. */
    boolean isEmpty() {
        return (long) CURSOR.getVolatile(cursors, TAIL) == (long) CURSOR.get(cursors, HEAD);
    }

    int size() {
        long head = (long) CURSOR.getVolatile(cursors, HEAD);
        long tail = (long) CURSOR.getVolatile(cursors, TAIL);
        return Math.clamp(tail - head, 0, slots.length);
    }
}
