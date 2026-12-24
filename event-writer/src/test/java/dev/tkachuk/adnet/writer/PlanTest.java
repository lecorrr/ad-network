package dev.tkachuk.adnet.writer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlanTest {

    @Test
    void comesBackFromACommitAsItWas() {
        Plan plan = Plan.of(block(100, 5_000), block(149, 6_000));
        OffsetAndMetadata commit = plan.toCommit();
        assertThat(commit.offset()).as("the offset does not move yet").isEqualTo(100);
        assertThat(Plan.fromCommit(commit)).isEqualTo(plan);
        assertThat(plan.to()).isEqualTo(150);
    }

    @Test
    void hasAnotherTokenWhenAnythingAboutTheBatchDiffers() {
        String token = Plan.of(block(100, 5_000), block(149, 6_000)).token();
        assertThat(Plan.of(block(100, 5_000), block(149, 9_999)).token()).isEqualTo(token);
        assertThat(Plan.of(block(99, 5_000), block(149, 6_000)).token()).isNotEqualTo(token);
        assertThat(Plan.of(block(100, 5_000), block(150, 6_000)).token()).isNotEqualTo(token);
        assertThat(Plan.of(block(100, 5_001), block(149, 6_000)).token())
                .as("the same offsets of a topic that was made anew")
                .isNotEqualTo(token);
    }

    @Test
    void thereIsNoneAfterAFinishedBatch() {
        assertThat(Plan.fromCommit(new OffsetAndMetadata(150))).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello", "batch-2 150 token", "batch-1 150", "batch-1 x token", "batch-1 -5 token"})
    void aCommitOfSomebodyElseIsNotGuessedAt(String metadata) {
        assertThatIllegalStateException()
                .isThrownBy(() -> Plan.fromCommit(new OffsetAndMetadata(100, metadata)))
                .withMessageContaining(metadata);
    }

    private static ConsumerRecord<byte[], byte[]> block(long offset, long timestamp) {
        return new ConsumerRecord<>(
                "adnet.events",
                3,
                offset,
                timestamp,
                TimestampType.CREATE_TIME,
                0,
                0,
                null,
                new byte[0],
                new RecordHeaders(),
                Optional.empty());
    }
}
