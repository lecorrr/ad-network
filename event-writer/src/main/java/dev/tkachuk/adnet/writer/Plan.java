package dev.tkachuk.adnet.writer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.jspecify.annotations.Nullable;

/**
 * Which part of a partition the next batch is. It is committed to Kafka before the batch goes to ClickHouse, as the
 * metadata of the old offset. A writer that takes over finds it there and writes the very same batch once more, under the
 * same token, so ClickHouse can tell whether it has it.
 *
 * @param from the first offset of the batch
 * @param to the first offset after it
 */
record Plan(long from, long to, String token) {

    private static final String FORMAT = "batch-1";

    /**
     * Plans the batch from {@code first} to {@code last}. The token has the time in it in case the topic is deleted and
     * made anew: its offsets begin at 0 again, and ClickHouse would drop batches that it seems to know.
     */
    static Plan of(ConsumerRecord<?, ?> first, ConsumerRecord<?, ?> last) {
        long to = last.offset() + 1;
        String token =
                first.topic() + '/' + first.partition() + '/' + first.offset() + '-' + to + '/' + first.timestamp();
        return new Plan(first.offset(), to, token);
    }

    OffsetAndMetadata toCommit() {
        return new OffsetAndMetadata(from, FORMAT + ' ' + to + ' ' + token);
    }

    /**
     * Reads the plan that a writer has left.
     *
     * @return null if there is none, because the last batch was finished
     * @throws IllegalStateException if somebody else has committed something. To guess what it means could cost events
     */
    static @Nullable Plan fromCommit(OffsetAndMetadata commit) {
        String metadata = commit.metadata();
        if (metadata.isEmpty()) {
            return null;
        }
        String[] parts = metadata.split(" ", -1);
        if (parts.length != 3 || !parts[0].equals(FORMAT) || !parts[1].matches("\\d{1,18}")) {
            throw new IllegalStateException("the commit at offset " + commit.offset() + " says '" + metadata
                    + "', which is no plan of an event-writer of this version");
        }
        return new Plan(commit.offset(), Long.parseLong(parts[1]), parts[2]);
    }
}
