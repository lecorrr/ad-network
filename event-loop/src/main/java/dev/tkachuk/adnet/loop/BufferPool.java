package dev.tkachuk.adnet.loop;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Lends the direct buffers of one loop. Allocating a direct buffer is slow, and freeing one waits for the garbage
 * collector, so they are used again. Only the loop's thread touches the pool, which is why it needs no lock.
 *
 * <p>Whoever takes a buffer gives it back once. {@link #lent()} is 0 when all have come back, and the tests check it.
 */
public final class BufferPool {

    private static final int SMALLEST_BITS = 10;
    private static final int LARGEST_BITS = 20;

    private final List<ArrayDeque<ByteBuffer>> free = new ArrayList<>();
    private final int keepPerSize;
    private int lent;

    BufferPool(int keepPerSize) {
        this.keepPerSize = keepPerSize;
        for (int bits = SMALLEST_BITS; bits <= LARGEST_BITS; bits++) {
            free.add(new ArrayDeque<>());
        }
    }

    /** An empty buffer with room for {@code atLeast} bytes. Sizes are powers of two from 1 KiB to 1 MiB. */
    public ByteBuffer take(int atLeast) {
        if (atLeast < 0 || atLeast > 1 << LARGEST_BITS) {
            throw new IllegalArgumentException("a buffer has up to " + (1 << LARGEST_BITS) + " bytes, not " + atLeast);
        }
        int bits = Math.max(SMALLEST_BITS, 32 - Integer.numberOfLeadingZeros(Math.max(atLeast, 1) - 1));
        ByteBuffer buffer = free.get(bits - SMALLEST_BITS).pollLast();
        lent++;
        return buffer == null ? ByteBuffer.allocateDirect(1 << bits) : buffer.clear();
    }

    public void giveBack(ByteBuffer buffer) {
        int bits = Integer.numberOfTrailingZeros(buffer.capacity());
        if (!buffer.isDirect() || buffer.capacity() != 1 << bits || bits < SMALLEST_BITS || bits > LARGEST_BITS) {
            throw new IllegalArgumentException("not a buffer of this pool: " + buffer);
        }
        ArrayDeque<ByteBuffer> sameSize = free.get(bits - SMALLEST_BITS);
        assert !holds(sameSize, buffer) : "given back twice: " + buffer;
        if (lent == 0) {
            throw new IllegalStateException("more buffers came back than were lent");
        }
        lent--;
        if (sameSize.size() < keepPerSize) {
            sameSize.addLast(buffer);
        }
    }

    /** Whether this very buffer is there: two buffers are also "equal" when they have the same content. */
    @SuppressWarnings("ReferenceEquality")
    private static boolean holds(ArrayDeque<ByteBuffer> buffers, ByteBuffer buffer) {
        return buffers.stream().anyMatch(other -> other == buffer);
    }

    /** How many buffers are in use. */
    public int lent() {
        return lent;
    }
}
