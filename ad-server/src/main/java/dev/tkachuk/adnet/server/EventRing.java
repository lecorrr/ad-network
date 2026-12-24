package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.engine.AdTicket;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Events on their way from one loop to the publisher, 64 bytes each, side by side in memory outside the heap. One thread
 * writes, one reads, and neither waits for the other: when the ring is full, the loop hears so and goes on.
 */
final class EventRing {

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;
    private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT = ValueLayout.JAVA_FLOAT.withOrder(ByteOrder.LITTLE_ENDIAN);

    private static final VarHandle CURSOR = MethodHandles.arrayElementVarHandle(long[].class);

    /** The cursors count events and never go back. They lie 128 bytes apart, so that the two threads do not share a line. */
    private static final int WRITTEN = 16;

    private static final int READ = 32;

    private final MemorySegment slots;
    private final int capacity;
    private final long[] cursors = new long[48];

    /** What the writer last saw of the reader's cursor. Looking again costs a trip to the other core. */
    private long knownRead;

    EventRing(int capacity) {
        if (Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("the capacity is a power of two, not " + capacity);
        }
        this.capacity = capacity;
        this.slots = Arena.ofAuto().allocate((long) capacity * EventLayout.BYTES, EventLayout.BYTES);
    }

    /** The loop only. Whether an event fits. What was true stays true until the loop adds one. */
    boolean hasRoom() {
        long written = (long) CURSOR.get(cursors, WRITTEN);
        if (written - knownRead == capacity) {
            knownRead = (long) CURSOR.getAcquire(cursors, READ);
        }
        return written - knownRead < capacity;
    }

    /** The loop only, and only if there {@link #hasRoom()}. */
    void add(Event.Kind kind, ClickVerdict verdict, long timeMillis, long priceMicros, AdTicket ticket) {
        if (!hasRoom()) {
            throw new IllegalStateException("the ring is full");
        }
        long written = (long) CURSOR.get(cursors, WRITTEN);
        long at = offsetOf(written);
        slots.set(BYTE, at + EventLayout.KIND, (byte) kind.code());
        slots.set(BYTE, at + EventLayout.VERDICT, (byte) verdict.code());
        slots.set(SHORT, at + EventLayout.COUNTRY, ticket.country());
        slots.set(INT, at + EventLayout.CAMPAIGN, ticket.campaignId());
        slots.set(LONG, at + EventLayout.TIME, timeMillis);
        slots.set(LONG, at + EventLayout.IMPRESSION, ticket.impressionId());
        slots.set(LONG, at + EventLayout.USER, ticket.userHash());
        slots.set(LONG, at + EventLayout.KEYWORD, ticket.keywordHash());
        slots.set(LONG, at + EventLayout.PRICE, priceMicros);
        slots.set(INT, at + EventLayout.SLOT, ticket.slot());
        slots.set(FLOAT, at + EventLayout.CLICK_CHANCE, ticket.clickChance());
        slots.set(BYTE, at + EventLayout.DEVICE, (byte) ticket.device().code());
        // Whoever sees the new cursor sees the event, too.
        CURSOR.setRelease(cursors, WRITTEN, written + 1);
    }

    /** The publisher only. Moves as many events as there are and as fit into {@code target}, and says how many. */
    int drainTo(ByteBuffer target) {
        long read = (long) CURSOR.get(cursors, READ);
        long ready = (long) CURSOR.getAcquire(cursors, WRITTEN) - read;
        int count = (int) Math.min(ready, target.remaining() / EventLayout.BYTES);
        int first = Math.min(count, capacity - (int) (read & (capacity - 1)));
        copy(read, first, target);
        copy(read + first, count - first, target);
        // From here on the loop may write over them.
        CURSOR.setRelease(cursors, READ, read + count);
        return count;
    }

    private void copy(long from, int count, ByteBuffer target) {
        long bytes = (long) count * EventLayout.BYTES;
        MemorySegment.copy(slots, offsetOf(from), MemorySegment.ofBuffer(target), 0, bytes);
        target.position(target.position() + (int) bytes);
    }

    private long offsetOf(long event) {
        return (event & (capacity - 1)) * EventLayout.BYTES;
    }

    /** How many events wait here, for the metrics. */
    int size() {
        long read = (long) CURSOR.getVolatile(cursors, READ);
        return (int) Math.clamp((long) CURSOR.getVolatile(cursors, WRITTEN) - read, 0L, (long) capacity);
    }
}
