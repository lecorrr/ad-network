package dev.tkachuk.adnet.writer;

import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InterruptException;

/**
 * Brings batches of events from Kafka to ClickHouse. For every batch it does three things in this order:
 *
 * <ol>
 *   <li>it commits the plan of the batch to Kafka, without moving the offset,
 *   <li>it inserts the batch, with a token that is part of the plan,
 *   <li>it commits the new offset.
 * </ol>
 *
 * <p>Whenever it is stopped, the writer that comes next finds the plan and does the same batch again, and ClickHouse
 * drops what it has already. A writer that has lost its partition without knowing cannot commit a plan any more: Kafka
 * takes commits only from the group's current members.
 *
 * <p>One thread does all of this. Several writers can share the partitions.
 */
final class EventWriter implements Worker.Job, ConsumerRebalanceListener {

    private static final Logger LOG = System.getLogger(EventWriter.class.getName());

    private static final Duration POLL = Duration.ofMillis(100);
    private static final Duration FIRST_PAUSE = Duration.ofMillis(200);
    private static final Duration LONGEST_PAUSE = Duration.ofSeconds(10);

    private final Consumer<byte[], byte[]> consumer;
    private final EventTable table;
    private final int batchEvents;
    private final long batchWaitNanos;
    private final LongSupplier clockNanos;
    private final Metrics metrics;

    private final Map<TopicPartition, Lane> lanes = new HashMap<>();
    private boolean subscribed;

    /** After a failure nothing is tried before this time, but blocks are still read, or Kafka would think we are dead. */
    private long nextAttemptNanos;

    private Duration pause = Duration.ZERO;

    /**
     * A writer; it begins with its first {@link #round}.
     *
     * @param batchEvents a batch is complete with the block that brings it to this many events
     * @param batchWait after which an incomplete batch is written as well
     */
    EventWriter(
            Consumer<byte[], byte[]> consumer,
            EventTable table,
            int batchEvents,
            Duration batchWait,
            LongSupplier clockNanos,
            Metrics metrics) {
        this.consumer = consumer;
        this.table = table;
        this.batchEvents = batchEvents;
        this.batchWaitNanos = batchWait.toNanos();
        this.clockNanos = clockNanos;
        this.metrics = metrics;
        this.nextAttemptNanos = clockNanos.getAsLong();
    }

    @Override
    public void round() throws InterruptedException {
        try {
            if (!subscribed) {
                consumer.subscribe(List.of(Topics.EVENTS), this);
                subscribed = true;
            }
            read();
            if (clockNanos.getAsLong() - nextAttemptNanos >= 0) {
                plan();
                insert();
                finish();
            }
        } catch (InterruptException e) {
            throw new InterruptedException(e.getMessage());
        }
    }

    private void read() {
        boolean fullBatch = false;
        for (Lane lane : lanes.values()) {
            if (lane.needsBlocks(batchEvents)) {
                consumer.resume(Set.of(lane.partition()));
            } else {
                consumer.pause(Set.of(lane.partition()));
                fullBatch = true;
            }
        }
        for (ConsumerRecord<byte[], byte[]> block : consumer.poll(fullBatch && pause.isZero() ? Duration.ZERO : POLL)) {
            Lane lane = lanes.get(new TopicPartition(block.topic(), block.partition()));
            if (lane == null) {
                throw new IllegalStateException("Kafka sent a block of " + block.topic() + '-' + block.partition()
                        + ", which does not belong to this writer");
            }
            lane.add(block, clockNanos.getAsLong());
        }
        metrics.blocksBehind = lanes.keySet().stream()
                .mapToLong(partition -> consumer.currentLag(partition).orElse(0))
                .sum();
    }

    /** Step 1, for all partitions at once. */
    private void plan() {
        Map<TopicPartition, OffsetAndMetadata> commits = new HashMap<>();
        Map<Lane, Plan> plans = new HashMap<>();
        for (Lane lane : lanes.values()) {
            if (lane.step() == Lane.Step.COLLECTING
                    && lane.isDue(batchEvents, batchWaitNanos, clockNanos.getAsLong())) {
                Plan plan = lane.proposePlan(batchEvents);
                plans.put(lane, plan);
                commits.put(lane.partition(), plan.toCommit());
            }
        }
        if (commit(commits, "the plan of a batch")) {
            plans.forEach(Lane::planned);
        }
    }

    /** Step 2, one insert for each partition: another writer may have to repeat it, and may have only this one. */
    private void insert() throws InterruptedException {
        for (Lane lane : lanes.values()) {
            if (!lane.canWrite()) {
                continue;
            }
            EventRows rows = lane.rows();
            try {
                if (rows.count() > 0) {
                    table.insert(lane.plan().token(), rows);
                }
            } catch (IOException e) {
                metrics.failedInserts.increment();
                waitAfterFailure();
                LOG.log(
                        Level.WARNING,
                        "ClickHouse has not confirmed " + rows.count() + " events of " + lane.partition()
                                + ", the next attempt is in " + pause.toMillis() + " ms: " + e);
                return;
            }
            lane.written();
            pause = Duration.ZERO;
            metrics.eventsWritten.add(rows.count());
            metrics.newestEventMillis = Math.max(metrics.newestEventMillis, rows.newestMillis());
        }
    }

    /** Step 3, for all partitions at once. */
    private void finish() {
        Map<TopicPartition, OffsetAndMetadata> commits = new HashMap<>();
        List<Lane> written = new ArrayList<>();
        for (Lane lane : lanes.values()) {
            if (lane.step() == Lane.Step.WRITTEN) {
                written.add(lane);
                commits.put(lane.partition(), new OffsetAndMetadata(lane.plan().to()));
            }
        }
        if (commit(commits, "the end of a batch")) {
            written.forEach(Lane::finished);
            metrics.batchesWritten.add(written.size());
        }
    }

    /**
     * Commits, or says that it did not work. Then every partition stays in the step in which it is, and the next round
     * tries again. If the partitions belong to somebody else by now, Kafka tells that in the next poll.
     */
    private boolean commit(Map<TopicPartition, OffsetAndMetadata> commits, String what) {
        if (commits.isEmpty()) {
            return false;
        }
        try {
            consumer.commitSync(commits);
            return true;
        } catch (InterruptException e) {
            throw e;
        } catch (KafkaException e) {
            waitAfterFailure();
            LOG.log(Level.WARNING, "Kafka did not take " + what + " of " + commits.keySet() + ": " + e.getMessage());
            return false;
        }
    }

    private void waitAfterFailure() {
        Duration longer = pause.isZero() ? FIRST_PAUSE : pause.multipliedBy(2);
        pause = longer.compareTo(LONGEST_PAUSE) < 0 ? longer : LONGEST_PAUSE;
        nextAttemptNanos = clockNanos.getAsLong() + pause.toNanos();
    }

    @Override
    public void onPartitionsAssigned(Collection<TopicPartition> partitions) {
        Map<TopicPartition, OffsetAndMetadata> commits = consumer.committed(Set.copyOf(partitions));
        for (TopicPartition partition : partitions) {
            lanes.put(partition, new Lane(partition, commits.get(partition), metrics));
        }
        metrics.partitions = lanes.size();
        LOG.log(Level.INFO, "now looking after " + lanes.keySet());
    }

    /** What waits here is read again by whoever gets the partition. */
    @Override
    public void onPartitionsRevoked(Collection<TopicPartition> partitions) {
        partitions.forEach(lanes::remove);
        metrics.partitions = lanes.size();
        LOG.log(Level.INFO, "gave away " + partitions);
    }
}
