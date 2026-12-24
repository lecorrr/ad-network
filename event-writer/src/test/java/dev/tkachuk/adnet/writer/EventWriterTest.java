package dev.tkachuk.adnet.writer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tkachuk.adnet.contracts.EventBlock.UnknownVersionException;
import dev.tkachuk.adnet.contracts.Topics;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.CommitFailedException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Round by round on the test's own thread, with a clock that only the test moves. */
class EventWriterTest {

    private static final int BATCH_EVENTS = 100;
    private static final Duration BATCH_WAIT = Duration.ofSeconds(1);
    private static final TopicPartition ZERO = new TopicPartition(Topics.EVENTS, 0);
    private static final TopicPartition ONE = new TopicPartition(Topics.EVENTS, 1);

    /** What happened, in its order. */
    private final List<String> journal = new ArrayList<>();

    private final Metrics metrics = new Metrics();
    private final Kafka kafka = new Kafka();
    private final Table table = new Table();
    private final Map<TopicPartition, Long> offsets = new TreeMap<>(Comparator.comparingInt(TopicPartition::partition));
    private long nowNanos = 5;
    private EventWriter writer = newWriter();

    private final class Kafka extends MockConsumer<byte[], byte[]> {
        private int commitsToRefuse;

        /** The mock forgets its commits when somebody subscribes. */
        private final Map<TopicPartition, OffsetAndMetadata> remembered = new HashMap<>();

        Kafka() {
            super("earliest");
            updateBeginningOffsets(Map.of(ZERO, 0L, ONE, 0L));
            updateEndOffsets(Map.of(ZERO, 0L, ONE, 0L));
        }

        @Override
        public synchronized void commitSync(Map<TopicPartition, OffsetAndMetadata> commits) {
            if (commitsToRefuse > 0) {
                commitsToRefuse--;
                throw new CommitFailedException("on purpose");
            }
            super.commitSync(commits);
            remembered.putAll(commits);
            commits.forEach((partition, commit) -> journal.add(
                    commit.metadata().isEmpty()
                            ? "end " + partition.partition() + ":" + commit.offset()
                            : "plan " + partition.partition() + ":" + commit.offset() + "-"
                                    + Plan.fromCommit(commit).to()));
        }

        @Override
        public synchronized Map<TopicPartition, OffsetAndMetadata> committed(Set<TopicPartition> partitions) {
            Map<TopicPartition, OffsetAndMetadata> commits = new HashMap<>(remembered);
            commits.keySet().retainAll(partitions);
            return commits;
        }
    }

    /** Knows its tokens, as ClickHouse does. */
    private final class Table implements EventTable {
        private final Map<String, Integer> batches = new TreeMap<>();
        private int answersToLose;
        private int insertsToRefuse;

        @Override
        public void insert(String token, EventRows rows) throws IOException {
            if (insertsToRefuse > 0) {
                insertsToRefuse--;
                throw new IOException("refused on purpose");
            }
            boolean isNew = batches.putIfAbsent(token, rows.count()) == null;
            journal.add((isNew ? "insert " : "again ") + rows.count());
            if (answersToLose > 0) {
                answersToLose--;
                throw new IOException("lost on purpose");
            }
        }

        int events() {
            return batches.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    private EventWriter newWriter() {
        return newWriter(BATCH_EVENTS);
    }

    private EventWriter newWriter(int batchEvents) {
        return new EventWriter(kafka, table, batchEvents, BATCH_WAIT, () -> nowNanos, metrics);
    }

    @Test
    void plansThenInsertsThenCommits() throws Exception {
        begin(ZERO);
        send(ZERO, Blocks.of(0, 100));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 100", "end 0:1");
        assertThat(metrics.eventsWritten.sum()).isEqualTo(100);
        assertThat(metrics.batchesWritten.sum()).isEqualTo(1);
        assertThat(metrics.newestEventMillis).isEqualTo(Blocks.NOW + 99);
    }

    @Test
    void waitsUntilABatchIsFullOrOldEnough() throws Exception {
        begin(ZERO);
        send(ZERO, Blocks.of(0, 60));
        writer.round();
        assertThat(journal).isEmpty();
        send(ZERO, Blocks.of(60, 60), Blocks.of(120, 30));
        writer.round();
        assertThat(journal)
                .as("a batch ends with the block that fills it")
                .containsExactly("plan 0:0-2", "insert 120", "end 0:2");

        journal.clear();
        passes(BATCH_WAIT.minusNanos(1));
        writer.round();
        assertThat(journal).isEmpty();
        passes(Duration.ofNanos(1));
        writer.round();
        assertThat(journal).containsExactly("plan 0:2-3", "insert 30", "end 0:3");
    }

    /** What another writer would have to repeat may be only one of the partitions. */
    @Test
    void writesEachPartitionByItself() throws Exception {
        begin(ZERO, ONE);
        send(ZERO, Blocks.of(0, 100));
        send(ONE, Blocks.of(100, 150));
        writer.round();
        assertThat(journal.subList(0, 2)).containsExactlyInAnyOrder("plan 0:0-1", "plan 1:0-1");
        assertThat(journal.subList(2, 4)).containsExactlyInAnyOrder("insert 100", "insert 150");
        assertThat(journal.subList(4, 6)).containsExactlyInAnyOrder("end 0:1", "end 1:1");
    }

    @Test
    void repeatsExactlyTheBatchThatAnotherWriterHadPlanned() throws Exception {
        begin(ZERO);
        send(ZERO, Blocks.of(0, 60), Blocks.of(60, 60));
        table.answersToLose = 1;
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-2", "insert 120");

        // The first writer is gone. By now there is more than it had seen, and it is long due.
        journal.clear();
        writer = newWriter();
        offsets.put(ZERO, 0L);
        begin(ZERO);
        send(ZERO, Blocks.of(0, 60));
        passes(BATCH_WAIT.multipliedBy(5));
        writer.round();
        assertThat(journal).as("the plan is not all there yet").isEmpty();
        send(ZERO, Blocks.of(60, 60), Blocks.of(120, 60), Blocks.of(180, 60));
        writer.round();
        assertThat(journal).containsExactly("again 120", "end 0:2");
        passes(BATCH_WAIT);
        writer.round();
        assertThat(table.events()).isEqualTo(240);
        assertThat(metrics.batchesRepeated.sum()).isEqualTo(1);
    }

    /** The planned batch is larger than a batch may be now. It would never be complete if reading stopped at the limit. */
    @Test
    void readsAPlanToItsEndWhenBatchesHaveBecomeSmaller() throws Exception {
        writer = newWriter(170);
        begin(ZERO);
        send(ZERO, Blocks.of(0, 60), Blocks.of(60, 60), Blocks.of(120, 60));
        table.answersToLose = 1;
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-3", "insert 180");

        journal.clear();
        writer = newWriter(100);
        offsets.put(ZERO, 0L);
        begin(ZERO);
        send(ZERO, Blocks.of(0, 60), Blocks.of(60, 60));
        writer.round();
        send(ZERO, Blocks.of(120, 60));
        writer.round();
        assertThat(journal).containsExactly("again 180", "end 0:3");
        assertThat(table.events()).isEqualTo(180);
    }

    @Test
    void triesTheSameBatchAgainWhenClickHouseIsAway() throws Exception {
        begin(ZERO);
        table.insertsToRefuse = 2;
        table.answersToLose = 1;
        send(ZERO, Blocks.of(0, 100));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1");
        writer.round();
        assertThat(metrics.failedInserts.sum()).as("not at once").isEqualTo(1);

        passes(Duration.ofMillis(200));
        writer.round();
        assertThat(metrics.failedInserts.sum()).isEqualTo(2);
        passes(Duration.ofMillis(200));
        writer.round();
        assertThat(metrics.failedInserts.sum()).as("each pause is longer").isEqualTo(2);
        passes(Duration.ofMillis(200));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 100");
        passes(Duration.ofSeconds(10));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 100", "again 100", "end 0:1");
        assertThat(table.events()).isEqualTo(100);
        assertThat(metrics.failedInserts.sum()).isEqualTo(3);
    }

    /** Or a long failure of ClickHouse would fill the memory with what Kafka keeps anyway. */
    @Test
    void readsNoMoreFromAPartitionWithAFullBatch() throws Exception {
        begin(ZERO, ONE);
        table.insertsToRefuse = 1;
        send(ZERO, Blocks.of(0, 100));
        writer.round();
        writer.round();
        assertThat(kafka.paused()).containsExactly(ZERO);
        passes(Duration.ofSeconds(1));
        writer.round();
        writer.round();
        assertThat(kafka.paused()).isEmpty();
    }

    /** Or it would lose a tenth of a second with every batch while it catches up. */
    @Test
    void doesNotWaitForMoreWhenThereIsAFullBatch() throws Exception {
        begin(ZERO);
        writer.round();
        assertThat(kafka.lastPollTimeout()).isPositive();
        send(ZERO, Blocks.of(0, 100), Blocks.of(100, 100), Blocks.of(200, 100));
        writer.round();
        send(ZERO, Blocks.of(300, 100));
        writer.round();
        assertThat(kafka.lastPollTimeout()).isZero();
        writer.round();
        writer.round();
        assertThat(table.events()).isEqualTo(400);
        assertThat(journal).endsWith("plan 0:3-4", "insert 100", "end 0:4");
    }

    @Test
    void insertsNothingWhosePlanKafkaHasNotTaken() throws Exception {
        begin(ZERO);
        kafka.commitsToRefuse = 1;
        send(ZERO, Blocks.of(0, 100));
        writer.round();
        assertThat(table.batches).isEmpty();
        writer.round();
        assertThat(journal).as("not at once").isEmpty();
        passes(Duration.ofSeconds(1));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 100", "end 0:1");
    }

    @Test
    void doesNotInsertAgainWhenOnlyTheLastCommitFailed() throws Exception {
        begin(ZERO);
        table.insertsToRefuse = 1;
        send(ZERO, Blocks.of(0, 100));
        writer.round();
        kafka.commitsToRefuse = 1;
        passes(Duration.ofSeconds(1));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 100");
        passes(Duration.ofSeconds(1));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 100", "end 0:1");
    }

    @Test
    void forgetsAPartitionThatItHasLost() throws Exception {
        begin(ZERO, ONE);
        send(ZERO, Blocks.of(0, 50));
        send(ONE, Blocks.of(100, 50));
        writer.round();
        kafka.schedulePollTask(() -> kafka.rebalance(List.of(ONE)));
        passes(BATCH_WAIT);
        writer.round();
        assertThat(journal).containsExactly("plan 1:0-1", "insert 50", "end 1:1");
        assertThat(metrics.partitions).isEqualTo(1);
    }

    @Test
    void leavesOutABlockThatMakesNoSense() throws Exception {
        begin(ZERO);
        send(ZERO, new byte[] {1, 2, 3}, Blocks.of(0, 100), null);
        writer.round();
        passes(BATCH_WAIT);
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-2", "insert 100", "end 0:2", "plan 0:2-3", "end 0:3");
        assertThat(metrics.refused.sum()).isEqualTo(2);
    }

    @Test
    void leavesOutAnEventThatMakesNoSense() throws Exception {
        begin(ZERO);
        byte[] block = Blocks.of(0, 100);
        block[16 + 64 * 5] = 9; // The sixth event is neither a view nor a click.
        table.insertsToRefuse = 1;
        send(ZERO, block);
        writer.round();
        passes(Duration.ofSeconds(1));
        writer.round();
        assertThat(journal).containsExactly("plan 0:0-1", "insert 99", "end 0:1");
        assertThat(metrics.refused.sum())
                .as("once, also when the batch is tried twice")
                .isEqualTo(1);
    }

    /** The block is good, only this program is too old for it. To leave it out would lose events for ever. */
    @Test
    void stopsAtABlockOfANewerVersion() {
        begin(ZERO);
        byte[] block = Blocks.of(0, 100);
        block[4] = 2;
        send(ZERO, block);
        assertThatThrownBy(() -> writer.round()).isInstanceOf(UnknownVersionException.class);
        assertThat(journal).isEmpty();
    }

    @Test
    void saysWhenKafkaHasDeletedSomethingUnread() throws Exception {
        begin(ZERO);
        send(ZERO, Blocks.of(0, 100));
        writer.round();
        offsets.put(ZERO, 8L);
        send(ZERO, Blocks.of(100, 100));
        writer.round();
        assertThat(metrics.blocksLost.sum()).isEqualTo(7);
        assertThat(journal).endsWith("plan 0:8-9", "insert 100", "end 0:9");
    }

    @Test
    void saysHowFarItIsBehind() throws Exception {
        begin(ZERO, ONE);
        send(ZERO, Blocks.of(0, 100), Blocks.of(100, 100));
        kafka.updateEndOffsets(Map.of(ZERO, 5L, ONE, 4L));
        writer.round();
        assertThat(metrics.blocksBehind).isEqualTo(3 + 4);
    }

    /** The first thing a writer does is to join its group; the mock needs to be told who gets what. */
    private void begin(TopicPartition... partitions) {
        kafka.schedulePollTask(() -> {
            kafka.rebalance(Collections.emptyList());
            kafka.rebalance(List.of(partitions));
        });
        try {
            writer.round();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void send(TopicPartition partition, byte @Nullable [] @Nullable ... blocks) {
        for (byte[] block : blocks) {
            long offset = offsets.merge(partition, 1L, Long::sum) - 1;
            kafka.addRecord(new ConsumerRecord<>(
                    partition.topic(),
                    partition.partition(),
                    offset,
                    Blocks.NOW + offset,
                    TimestampType.CREATE_TIME,
                    0,
                    0,
                    null,
                    block,
                    new RecordHeaders(),
                    Optional.empty()));
        }
    }

    private void passes(Duration time) {
        nowNanos += time.toNanos();
    }

    @Test
    void showsWhatItCounts() {
        metrics.eventsWritten.add(5);
        Map<String, String> values = metrics.page()
                .lines()
                .filter(line -> !line.startsWith("#"))
                .collect(Collectors.toMap(
                        line -> line.substring(0, line.indexOf(' ')), line -> line.substring(line.indexOf(' ') + 1)));
        assertThat(values)
                .containsEntry("eventwriter_events_written_total", "5")
                .hasSize(9);
    }
}
