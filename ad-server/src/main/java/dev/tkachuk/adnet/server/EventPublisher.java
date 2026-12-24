package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.service.Worker;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InterruptException;

/**
 * Takes the events from the rings of all loops and sends them to Kafka in blocks. Runs on one thread of its own.
 *
 * <p>While Kafka is away the producer keeps blocks until its memory is full. Then this waits with the block it has, the
 * rings fill up, and the loops notice that there is no room: they go on serving ads, but charge no more clicks.
 */
final class EventPublisher implements Worker.Job {

    private static final Logger LOG = System.getLogger(EventPublisher.class.getName());

    static final int BLOCK_EVENTS = 1024;

    /** How long an event waits for others to fill its block. */
    private static final long LINGER_NANOS = Duration.ofMillis(50).toNanos();

    private static final Duration IDLE = Duration.ofMillis(5);

    private final Producer<byte[], byte[]> producer;
    private final List<EventRing> rings;
    private final int server;
    private final Metrics metrics;
    private final LongSupplier clockNanos;

    private final ByteBuffer block = ByteBuffer.allocate(EventBlock.HEADER_BYTES + BLOCK_EVENTS * EventLayout.BYTES)
            .position(EventBlock.HEADER_BYTES);
    private long blockBeganNanos;

    /** Whether the producer did not take the last block. Only the thread that sends touches this. */
    private boolean refused;

    EventPublisher(
            Producer<byte[], byte[]> producer,
            List<EventRing> rings,
            int server,
            Metrics metrics,
            LongSupplier clockNanos) {
        this.producer = producer;
        this.rings = List.copyOf(rings);
        this.server = server;
        this.metrics = metrics;
        this.clockNanos = clockNanos;
    }

    @Override
    public void round() throws InterruptedException {
        boolean foundSome = fillBlock();
        if (events() > 0 && (!block.hasRemaining() || clockNanos.getAsLong() - blockBeganNanos >= LINGER_NANOS)) {
            sendBlock();
        } else if (!foundSome) {
            Thread.sleep(IDLE);
        }
    }

    /** Takes from every ring what is there, as long as there is room. */
    private boolean fillBlock() {
        int before = events();
        for (EventRing ring : rings) {
            ring.drainTo(block);
        }
        if (before == 0 && events() > 0) {
            blockBeganNanos = clockNanos.getAsLong();
        }
        return events() > before;
    }

    private int events() {
        return (block.position() - EventBlock.HEADER_BYTES) / EventLayout.BYTES;
    }

    /**
     * Hands the block to the producer. If that has no room or does not know the topic yet, it waits for a second and then
     * calls back at once, on this thread, without having taken the block. So the block stays, and the next round tries
     * again. Any other failure comes later and on Kafka's own thread: then the block was taken and is lost.
     */
    @SuppressWarnings("FutureReturnValueIgnored") // It says the same as the callback.
    private void sendBlock() throws InterruptedException {
        int events = events();
        EventBlock.writeHeader(block, server, events);
        byte[] value = Arrays.copyOf(block.array(), block.position());
        Thread caller = Thread.currentThread();
        refused = false;
        try {
            producer.send(new ProducerRecord<>(Topics.EVENTS, value), (metadata, problem) -> {
                if (problem == null) {
                    metrics.eventsSent.add(events);
                } else if (Thread.currentThread() == caller) {
                    refused = true;
                    LOG.log(Level.WARNING, "Kafka takes no events, trying again: " + problem.getMessage());
                } else {
                    metrics.eventsLost.add(events);
                    LOG.log(Level.ERROR, "lost a block of " + events + " events", problem);
                }
            });
        } catch (InterruptException e) {
            throw new InterruptedException(e.getMessage());
        }
        if (!refused) {
            block.position(EventBlock.HEADER_BYTES);
        }
    }

    /**
     * Sends what is left. Called when the loops and this publisher's thread have ended, so nothing new comes in.
     *
     * @param patience after which the rest is given up and counted as lost
     */
    void finish(Duration patience) {
        long deadline = clockNanos.getAsLong() + patience.toNanos();
        try {
            while ((fillBlock() || events() > 0) && clockNanos.getAsLong() - deadline < 0) {
                sendBlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int left = events() + rings.stream().mapToInt(EventRing::size).sum();
        if (left > 0) {
            metrics.eventsLost.add(left);
            LOG.log(Level.ERROR, "gave up " + left + " events at the end, Kafka did not take them");
        }
        producer.close(Duration.ofNanos(Math.max(0, deadline - clockNanos.getAsLong())));
    }
}
