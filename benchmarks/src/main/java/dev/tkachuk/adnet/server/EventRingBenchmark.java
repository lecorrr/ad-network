package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.engine.AdTicket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Group;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Control;

/**
 * The way of an event from a loop into a block for Kafka: through the ring, and as an object through a queue of the JDK.
 * As in the server, the reader comes by now and then and takes all there is. The numbers to compare are those of the
 * writers: how many events a loop gets rid of.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
public class EventRingBenchmark {

    private static final int CAPACITY = 1 << 15;
    private static final int EVENTS_PER_BLOCK = 1000;
    private static final long PAUSE_NANOS = 200_000;

    private static AdTicket ticket(long number) {
        return new AdTicket(number, 7, 250_000, 11, 42, 43, 0.01f, (short) 0x4155, Device.MOBILE);
    }

    private static ByteBuffer block() {
        return ByteBuffer.allocateDirect(EVENTS_PER_BLOCK * EventLayout.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    }

    @State(Scope.Group)
    public static class Ring {
        private final EventRing ring = new EventRing(CAPACITY);
        private final ByteBuffer block = block();
        private long number;
    }

    @Benchmark
    @Group("ring")
    public void writeToRing(Ring state, Control control) {
        while (!state.ring.hasRoom()) {
            if (control.stopMeasurement) {
                return;
            }
            Thread.onSpinWait();
        }
        state.ring.add(Event.Kind.VIEW, ClickVerdict.CHARGED, 1, 250_000, ticket(state.number++));
    }

    @Benchmark
    @Group("ring")
    public int readFromRing(Ring state) {
        LockSupport.parkNanos(PAUSE_NANOS);
        int total = 0;
        int count;
        do {
            count = state.ring.drainTo(state.block.clear());
            total += count;
        } while (count == EVENTS_PER_BLOCK);
        return total;
    }

    private record Waiting(Event.Kind kind, ClickVerdict verdict, long timeMillis, long priceMicros, AdTicket ticket) {}

    @State(Scope.Group)
    public static class Objects {
        private final ArrayBlockingQueue<Waiting> queue = new ArrayBlockingQueue<>(CAPACITY);
        private final List<Waiting> taken = new ArrayList<>(EVENTS_PER_BLOCK);
        private final ByteBuffer block = block();
        private long number;
    }

    @Benchmark
    @Group("queue")
    public void writeToQueue(Objects state, Control control) {
        Waiting event = new Waiting(Event.Kind.VIEW, ClickVerdict.CHARGED, 1, 250_000, ticket(state.number++));
        while (!state.queue.offer(event) && !control.stopMeasurement) {
            Thread.onSpinWait();
        }
    }

    @Benchmark
    @Group("queue")
    public int readFromQueue(Objects state) {
        LockSupport.parkNanos(PAUSE_NANOS);
        int total = 0;
        int count;
        do {
            state.taken.clear();
            count = state.queue.drainTo(state.taken, EVENTS_PER_BLOCK);
            for (int i = 0; i < count; i++) {
                write(state.taken.get(i), state.block, i * EventLayout.BYTES);
            }
            total += count;
        } while (count == EVENTS_PER_BLOCK);
        return total;
    }

    private static void write(Waiting event, ByteBuffer block, int at) {
        AdTicket ticket = event.ticket();
        block.put(at + EventLayout.KIND, (byte) event.kind().code())
                .put(at + EventLayout.VERDICT, (byte) event.verdict().code())
                .putShort(at + EventLayout.COUNTRY, ticket.country())
                .putInt(at + EventLayout.CAMPAIGN, ticket.campaignId())
                .putLong(at + EventLayout.TIME, event.timeMillis())
                .putLong(at + EventLayout.IMPRESSION, ticket.impressionId())
                .putLong(at + EventLayout.USER, ticket.userHash())
                .putLong(at + EventLayout.KEYWORD, ticket.keywordHash())
                .putLong(at + EventLayout.PRICE, event.priceMicros())
                .putInt(at + EventLayout.SLOT, ticket.slot())
                .putFloat(at + EventLayout.CLICK_CHANCE, ticket.clickChance())
                .put(at + EventLayout.DEVICE, (byte) ticket.device().code());
    }
}
