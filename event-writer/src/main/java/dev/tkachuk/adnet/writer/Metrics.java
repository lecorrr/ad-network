package dev.tkachuk.adnet.writer;

import dev.tkachuk.adnet.service.MetricsText;
import java.util.concurrent.atomic.LongAdder;

/** What the writer counts. Its one thread writes, the metrics page reads. */
final class Metrics {

    final LongAdder eventsWritten = new LongAdder();
    final LongAdder batchesWritten = new LongAdder();
    /** Batches that another writer had planned, or this one before it was restarted. */
    final LongAdder batchesRepeated = new LongAdder();

    final LongAdder failedInserts = new LongAdder();
    /** Blocks and events that make no sense, in whatever version. */
    final LongAdder refused = new LongAdder();
    /** Blocks that Kafka had deleted before they were read. */
    final LongAdder blocksLost = new LongAdder();

    volatile long newestEventMillis;
    volatile long blocksBehind;
    volatile int partitions;

    String page() {
        MetricsText page = new MetricsText("eventwriter_");
        page.counter("events_written", "Events that ClickHouse has taken", eventsWritten.sum());
        page.counter("batches_written", "Batches that ClickHouse has taken", batchesWritten.sum());
        page.counter("batches_repeated", "Batches that were planned before a restart", batchesRepeated.sum());
        page.counter("failed_inserts", "Attempts that ClickHouse did not confirm", failedInserts.sum());
        page.counter("refused", "Blocks and events that make no sense", refused.sum());
        page.counter("blocks_lost", "Blocks that Kafka deleted before they were read; should be 0", blocksLost.sum());
        page.gauge("blocks_behind", "Blocks in Kafka that are not yet read", blocksBehind);
        page.gauge("newest_event_time_seconds", "Time of the newest event in ClickHouse", newestEventMillis / 1000.0);
        page.gauge("partitions", "Partitions that this writer looks after", partitions);
        return page.toString();
    }
}
