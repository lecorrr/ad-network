package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.TODAY;
import static dev.tkachuk.adnet.server.Samples.UNIT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.engine.JavaClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

@Timeout(60)
class CatalogFeedTest {

    private static final TopicPartition PARTITION = new TopicPartition(Topics.CAMPAIGNS, 0);

    @TempDir
    private Path folder;

    private final Metrics metrics = new Metrics();
    private final Queue<MockConsumer<String, byte[]>> consumers = new ConcurrentLinkedQueue<>();
    private final AtomicLong nowNanos = new AtomicLong(5);
    private CatalogFeed feed;
    private @Nullable Worker worker;
    private long offset;

    private void start() {
        feed = newFeed(System::nanoTime);
        worker = Worker.start("catalog", feed);
    }

    private CatalogFeed newFeed(LongSupplier clockNanos) {
        return new CatalogFeed(
                () -> consumers.size() > 1 ? consumers.remove() : consumers.element(),
                new ModelFile(folder.resolve("model.bin")),
                ModelWeights.untrained(0.01),
                JavaClickModel::new,
                metrics,
                clockNanos);
    }

    @AfterEach
    void stop() {
        if (worker != null) {
            worker.stop(Duration.ofSeconds(10));
            assertThat(worker.death()).isNull();
        }
        feed.close();
    }

    @Test
    void isReadyWhenItHasReadWhatWasThere() {
        MockConsumer<String, byte[]> consumer = consumer(2);
        start();
        send(consumer, Samples.message(1, UNIT));
        await().during(Duration.ofMillis(300)).until(() -> !feed.isReady());
        send(consumer, Samples.message(2, UNIT));
        await().until(feed::isReady);
        assertThat(feed.current().index().size()).isEqualTo(2);
        assertThat(feed.current().ads()).containsOnlyKeys(1, 2);
    }

    @Test
    void waitsForTheTopic() {
        MockConsumer<String, byte[]> consumer = consumer(0);
        consumer.updatePartitions(Topics.CAMPAIGNS, List.of());
        start();
        await().during(Duration.ofMillis(300)).until(() -> !feed.isReady());
        consumer.updatePartitions(Topics.CAMPAIGNS, List.of(new PartitionInfo(Topics.CAMPAIGNS, 0, null, null, null)));
        await().until(feed::isReady);
        assertThat(feed.current().index().size()).isZero();
    }

    @Test
    void takesTheNewestVersionAndKeepsTheMoney() {
        MockConsumer<String, byte[]> consumer = consumer(1);
        start();
        CampaignMessage first = Samples.message(1, 5, UNIT, Set.of());
        send(consumer, first);
        await().until(feed::isReady);
        feed.current().ad(1).campaign().budget().lend(TODAY, UNIT);

        send(consumer, Samples.message(1, 4, 9 * UNIT, Set.of()));
        send(consumer, Samples.message(2, 3 * UNIT));
        await().until(() -> feed.current().index().size() == 2);
        assertThat(feed.current().ad(1).campaign().message())
                .as("version 4 is old")
                .isEqualTo(first);

        send(consumer, Samples.paused(first));
        await().until(() -> feed.current().index().size() == 1);
        assertThat(feed.current().ad(1).campaign().message().active()).isFalse();
        assertThat(feed.current().ad(1).campaign().budget().left(TODAY)).isEqualTo(UNIT);
    }

    @Test
    void goesOnAfterAMessageThatMakesNoSense() {
        MockConsumer<String, byte[]> consumer = consumer(4);
        start();
        send(consumer, "not json".getBytes(UTF_8));
        send(
                consumer,
                json(Samples.message(1, UNIT))
                        .replace("\"bidMicros\":1000000", "\"bidMicros\":-1")
                        .getBytes(UTF_8));
        send(consumer, (byte[]) null);
        send(consumer, Samples.message(2, UNIT));
        await().until(feed::isReady);
        assertThat(feed.current().ads()).containsOnlyKeys(2);
        assertThat(metrics.badCampaigns.sum()).isEqualTo(3);
    }

    /** A newer campaign-service may say more than this server understands. */
    @Test
    void ignoresAFieldItDoesNotKnow() {
        MockConsumer<String, byte[]> consumer = consumer(1);
        start();
        send(
                consumer,
                json(Samples.message(1, UNIT))
                        .replaceFirst("\\{", "{\"colour\":\"red\",")
                        .getBytes(UTF_8));
        await().until(feed::isReady);
        assertThat(feed.current().ads()).containsOnlyKeys(1);
    }

    @Test
    void readsAgainAfterAnError() {
        MockConsumer<String, byte[]> broken = consumer(0);
        MockConsumer<String, byte[]> next = consumer(1);
        broken.setPollException(new KafkaException("on purpose"));
        start();
        await().until(broken::closed);
        send(next, Samples.message(1, UNIT));
        await().until(() -> feed.current().index().size() == 1);
    }

    @Test
    void ordersTheCampaignsAnewWhenThereIsANewModel() throws IOException {
        MockConsumer<String, byte[]> consumer = consumer(1);
        start();
        send(consumer, Samples.message(1, UNIT));
        await().until(feed::isReady);
        assertThat(feed.current().index().model().weights().number()).isZero();
        Files.write(folder.resolve("model.bin"), Samples.modelFile(4, 0.25f, 100, 1));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> feed.current().index().model().weights().number() == 100);
        assertThat(feed.current().index().size()).isEqualTo(1);
    }

    /** A thousand changes that come together are one new index, not a thousand. */
    @Test
    void buildsAtMostOnceASecond() throws InterruptedException {
        MockConsumer<String, byte[]> consumer = consumer(0);
        feed = newFeed(nowNanos::get);
        feed.round();
        Catalog first = feed.current();
        assertThat(feed.isReady()).isTrue();

        send(consumer, Samples.message(1, UNIT));
        nowNanos.addAndGet(999_999_999);
        feed.round();
        assertThat(feed.current()).isSameAs(first);
        nowNanos.addAndGet(1);
        feed.round();
        assertThat(feed.current().ads()).containsOnlyKeys(1);

        Catalog second = feed.current();
        send(consumer, Samples.message(1, UNIT));
        nowNanos.addAndGet(1_000_000_000);
        feed.round();
        assertThat(feed.current()).as("the same version again is no news").isSameAs(second);
        assertThat(metrics.catalogs.sum()).isEqualTo(2);
    }

    @Test
    void looksForANewModelEveryFiveSeconds() throws Exception {
        consumer(0);
        feed = newFeed(nowNanos::get);
        feed.round();
        Files.write(folder.resolve("model.bin"), Samples.modelFile(4, 0.25f, 100, 1));
        nowNanos.addAndGet(4_999_999_999L);
        feed.round();
        assertThat(feed.current().index().model().weights().number()).isZero();
        nowNanos.addAndGet(1);
        feed.round();
        assertThat(feed.current().index().model().weights().number()).isEqualTo(100);
    }

    /** A consumer whose topic had this many messages when the feed began to read. */
    private MockConsumer<String, byte[]> consumer(long messages) {
        MockConsumer<String, byte[]> consumer = new MockConsumer<>("earliest");
        consumer.updatePartitions(Topics.CAMPAIGNS, List.of(new PartitionInfo(Topics.CAMPAIGNS, 0, null, null, null)));
        consumer.updateBeginningOffsets(Map.of(PARTITION, 0L));
        consumer.updateEndOffsets(Map.of(PARTITION, messages));
        consumers.add(consumer);
        return consumer;
    }

    private void send(MockConsumer<String, byte[]> consumer, CampaignMessage message) {
        send(consumer, json(message).getBytes(UTF_8));
    }

    private void send(MockConsumer<String, byte[]> consumer, byte[] value) {
        await().until(() -> consumer.assignment().contains(PARTITION));
        consumer.addRecord(new ConsumerRecord<>(Topics.CAMPAIGNS, 0, offset++, "key", value));
    }

    private static String json(CampaignMessage message) {
        return JsonMapper.shared().writeValueAsString(message);
    }
}
