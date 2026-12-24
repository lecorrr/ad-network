package dev.tkachuk.adnet.writer;

import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.EventBlock.UnknownVersionException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.jspecify.annotations.Nullable;

/** One partition on its way through the writer: the blocks that wait, and how far the current batch has come. */
final class Lane {

    private static final Logger LOG = System.getLogger(Lane.class.getName());

    enum Step {
        /** Blocks come in. Nothing is decided yet. */
        COLLECTING,
        /** The plan is in Kafka. The batch may or may not be in ClickHouse. */
        PLANNED,
        /** The batch is in ClickHouse, and Kafka does not know it yet. */
        WRITTEN
    }

    /** A block that waits. One that makes no sense stays here with no events, so that no offset is missing. */
    private record Waiting(ConsumerRecord<byte[], byte[]> block, int events, long sinceNanos) {}

    private final TopicPartition partition;
    private final Metrics metrics;
    private final Deque<Waiting> waiting = new ArrayDeque<>();
    private int waitingEvents;

    private Step step = Step.COLLECTING;
    private @Nullable Plan plan;

    /** The rows of the plan, kept for the case that ClickHouse does not take them at once. */
    private @Nullable EventRows rows;

    /** The offset that comes next, or -1 if this partition was never read. */
    private long next = -1;

    /**
     * Begins where the last writer has left off.
     *
     * @param commit what that writer has said last; null if there was none
     */
    Lane(TopicPartition partition, @Nullable OffsetAndMetadata commit, Metrics metrics) {
        this.partition = partition;
        this.metrics = metrics;
        if (commit != null) {
            next = commit.offset();
            plan = Plan.fromCommit(commit);
            if (plan != null) {
                step = Step.PLANNED;
                metrics.batchesRepeated.increment();
                LOG.log(Level.INFO, partition + ": the last writer has planned " + plan + ", which is repeated");
            }
        }
    }

    TopicPartition partition() {
        return partition;
    }

    Step step() {
        return step;
    }

    /**
     * Whether to read more. What waits here fills the memory, so a full batch is enough. Only a batch that another writer
     * has planned is read to its end, however large it is: nothing can be written before it.
     */
    boolean needsBlocks(int batchEvents) {
        return waitingEvents < batchEvents || (step == Step.PLANNED && !canWrite());
    }

    /** The current plan, which there is in every step but the first. */
    Plan plan() {
        Plan current = plan;
        if (current == null) {
            throw new IllegalStateException(partition + " has no plan while it is " + step);
        }
        return current;
    }

    /**
     * Takes the next block.
     *
     * @throws UnknownVersionException if a newer program wrote it. To skip it would lose events, so the writer has to stop
     */
    void add(ConsumerRecord<byte[], byte[]> block, long nowNanos) {
        if (next >= 0 && block.offset() > next) {
            metrics.blocksLost.add(block.offset() - next);
            LOG.log(
                    Level.ERROR,
                    partition + ": the blocks from " + next + " to " + block.offset() + " are gone from Kafka");
        }
        next = block.offset() + 1;
        int events = countEvents(block);
        waiting.addLast(new Waiting(block, events, nowNanos));
        waitingEvents += events;
    }

    private int countEvents(ConsumerRecord<byte[], byte[]> block) {
        try {
            if (block.value() == null) {
                throw new IllegalArgumentException("no value");
            }
            return EventBlock.countEvents(ByteBuffer.wrap(block.value()));
        } catch (UnknownVersionException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            metrics.refused.increment();
            LOG.log(Level.ERROR, partition + ": block " + block.offset() + " is left out: " + e.getMessage());
            return 0;
        }
    }

    /** Whether the blocks that wait are enough for a batch, or have waited long enough. */
    boolean isDue(int batchEvents, long batchWaitNanos, long nowNanos) {
        return !waiting.isEmpty()
                && (waitingEvents >= batchEvents
                        || nowNanos - waiting.getFirst().sinceNanos() >= batchWaitNanos);
    }

    /** Decides where the next batch ends: with the block that fills it, or with the last one there is. */
    Plan proposePlan(int batchEvents) {
        int events = 0;
        Waiting last = waiting.getFirst();
        for (Waiting block : waiting) {
            last = block;
            events += block.events();
            if (events >= batchEvents) {
                break;
            }
        }
        return Plan.of(waiting.getFirst().block(), last.block());
    }

    /** Kafka has the plan. */
    void planned(Plan committed) {
        plan = committed;
        step = Step.PLANNED;
    }

    /** Whether all blocks of the plan are here. One that was left by another writer has to be read first. */
    boolean canWrite() {
        return step == Step.PLANNED && next >= plan().to();
    }

    /** The rows of the current batch. */
    EventRows rows() {
        EventRows current = rows;
        if (current == null) {
            rows = current = readRows();
        }
        return current;
    }

    private EventRows readRows() {
        long to = plan().to();
        int capacity = 0;
        for (Waiting block : waiting) {
            if (block.block().offset() < to) {
                capacity += block.events();
            }
        }
        EventRows batch = new EventRows(capacity);
        for (Waiting block : waiting) {
            if (block.block().offset() < to && block.events() > 0) {
                addRows(batch, block);
            }
        }
        return batch;
    }

    /**
     * Checks every event on the way. ClickHouse would not: in this format it takes a code that no enum has, and then every
     * query that reads the column fails.
     */
    private void addRows(EventRows batch, Waiting from) {
        ByteBuffer block = ByteBuffer.wrap(from.block().value());
        for (int i = 0; i < from.events(); i++) {
            Event event;
            try {
                event = EventBlock.read(block, i);
            } catch (IllegalArgumentException e) {
                metrics.refused.increment();
                LOG.log(
                        Level.ERROR,
                        partition + ": event " + i + " of block " + from.block().offset() + " is left out: "
                                + e.getMessage());
                continue;
            }
            batch.add(event);
        }
    }

    /** ClickHouse has the batch. */
    void written() {
        step = Step.WRITTEN;
    }

    /** Kafka knows that the batch is done. */
    void finished() {
        long to = plan().to();
        while (!waiting.isEmpty() && waiting.getFirst().block().offset() < to) {
            waitingEvents -= waiting.removeFirst().events();
        }
        plan = null;
        rows = null;
        step = Step.COLLECTING;
    }
}
