package dev.tkachuk.adnet.writer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.service.Secret;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;

/** A writer dies at every step there is, and another takes over. With a real Kafka and a real ClickHouse. */
@Timeout(120)
class CrashPointsIT {

    private static final KafkaContainer KAFKA = new KafkaContainer(System.getProperty("kafka.image"));
    private static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>(System.getProperty("clickhouse.image"))
            .withEnv("CLICKHOUSE_USER", "writer")
            .withEnv("CLICKHOUSE_PASSWORD", "secret")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1")
            .withExposedPorts(8123)
            .waitingFor(Wait.forHttp("/ping").forPort(8123));
    private static final AtomicInteger NEXT = new AtomicInteger();

    private static final int BLOCKS = 60;
    private static final int BLOCK_EVENTS = 50;

    private String database;
    private ClickHouse clickHouse;

    /** Where a writer dies. */
    enum Step {
        BEFORE_THE_PLAN,
        AFTER_THE_PLAN,
        AFTER_THE_INSERT,
        /** The batch is in the table and not in the reports. */
        BETWEEN_TABLE_AND_VIEW,
        AFTER_THE_END
    }

    /** The death of a writer. An Error, so that nothing in it can catch it and carry on. */
    private static final class Crash extends Error {
        private static final long serialVersionUID = 1;
    }

    @BeforeAll
    static void start() {
        Startables.deepStart(KAFKA, CLICKHOUSE).join();
    }

    @AfterAll
    static void stop() {
        KAFKA.stop();
        CLICKHOUSE.stop();
    }

    /** Every test has a topic with nothing in it, and a database of its own. */
    @BeforeEach
    void prepare() throws Exception {
        database = "adnet" + NEXT.incrementAndGet();
        clickHouse = new ClickHouse(
                URI.create("http://" + CLICKHOUSE.getHost() + ':' + CLICKHOUSE.getMappedPort(8123)),
                database,
                "writer",
                new Secret("secret"));
        assertThat(new Migrations(clickHouse).apply()).isEqualTo(Migrations.FILES.size());
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            if (admin.listTopics().names().get(30, TimeUnit.SECONDS).contains(Topics.EVENTS)) {
                admin.deleteTopics(List.of(Topics.EVENTS)).all().get(30, TimeUnit.SECONDS);
                await().ignoreExceptions()
                        .until(() -> !admin.listTopics()
                                .names()
                                .get(30, TimeUnit.SECONDS)
                                .contains(Topics.EVENTS));
            }
            admin.createTopics(List.of(new NewTopic(Topics.EVENTS, 3, (short) 1)))
                    .all()
                    .get(30, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @EnumSource
    void losesAndRepeatsNothing(Step step) throws Exception {
        send(0, BLOCKS / 2);
        // Three deaths at the same step, each of another writer and in another batch.
        for (int i = 0; i < 3; i++) {
            runUntilItDies(step);
        }
        send(BLOCKS / 2, BLOCKS);
        try (Running writer = new Running(clickHouse, consumer())) {
            await().atMost(Duration.ofSeconds(30)).until(() -> countEvents() >= BLOCKS * BLOCK_EVENTS);
            // A little longer, to see whether something comes twice.
            await().during(Duration.ofSeconds(2)).until(() -> writer.worker.death() == null);
        }
        assertThat(clickHouse.execute("SELECT count(), uniqExact(impression_id), sum(price_micros) FROM events"))
                .isEqualTo("3000\t3000\t75000000\n");
        assertThat(clickHouse.execute("SELECT sum(views), sum(clicks), sum(charged_clicks), sum(cost_micros),"
                        + " uniqMerge(visitors), round(sum(expected_clicks), 3) FROM campaign_days"))
                .as("the reports")
                .isEqualTo("2700\t300\t300\t75000000\t90\t337.5\n");
    }

    /** They share the partitions, and one leaves while the other works. */
    @Test
    void twoWritersShareTheWork() throws Exception {
        try (Running first = new Running(clickHouse, consumer())) {
            Running second = new Running(clickHouse, consumer());
            await().until(() -> first.metrics.partitions > 0 && second.metrics.partitions > 0);
            send(0, BLOCKS / 2);
            await().until(() -> second.metrics.eventsWritten.sum() > 0);
            second.close();
            send(BLOCKS / 2, BLOCKS);
            await().atMost(Duration.ofSeconds(30)).until(() -> countEvents() >= BLOCKS * BLOCK_EVENTS);
            assertThat(first.metrics.partitions).isEqualTo(3);
        }
        assertThat(clickHouse.execute("SELECT count(), uniqExact(impression_id) FROM events"))
                .isEqualTo("3000\t3000\n");
    }

    @Test
    void appliesEachMigrationOnce() throws Exception {
        assertThat(new Migrations(clickHouse).apply()).isZero();
        clickHouse.execute("ALTER TABLE schema_versions UPDATE checksum = 'x' WHERE file LIKE 'V2%'"
                + " SETTINGS mutations_sync = 1");
        assertThatThrownBy(() -> new Migrations(clickHouse).apply())
                .hasMessageContaining("V2__campaign_days.sql was changed");
    }

    @Test
    void saysWhatClickHouseComplainsAbout() throws Exception {
        clickHouse.execute("DROP TABLE events SYNC");
        EventRows rows = new EventRows(1);
        rows.add(Blocks.event(1));
        assertThatThrownBy(() -> clickHouse.insert("token", rows))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("UNKNOWN_TABLE");
    }

    private void runUntilItDies(Step step) throws Exception {
        AtomicInteger commits = new AtomicInteger();
        Consumer<byte[], byte[]> real = consumer();
        EventTable table = (token, rows) -> {
            if (step == Step.BETWEEN_TABLE_AND_VIEW) {
                clickHouse.execute("DETACH TABLE campaign_days_from_events SYNC");
            }
            clickHouse.insert(token, rows);
            if (step == Step.BETWEEN_TABLE_AND_VIEW) {
                clickHouse.execute("ATTACH TABLE campaign_days_from_events");
                throw new Crash();
            }
            if (step == Step.AFTER_THE_INSERT) {
                throw new Crash();
            }
        };
        // The first commit of a batch is its plan, the second its end.
        @SuppressWarnings("unchecked")
        Consumer<byte[], byte[]> mortal = (Consumer<byte[], byte[]>) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Consumer.class}, (proxy, method, arguments) -> {
                    boolean isCommit = method.getName().equals("commitSync");
                    int commit = isCommit ? commits.incrementAndGet() : 0;
                    if (commit == 1 && step == Step.BEFORE_THE_PLAN) {
                        throw new Crash();
                    }
                    Object result;
                    try {
                        result = method.invoke(real, arguments);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if ((commit == 1 && step == Step.AFTER_THE_PLAN) || (commit == 2 && step == Step.AFTER_THE_END)) {
                        throw new Crash();
                    }
                    return result;
                });
        try (Running writer = new Running(table, mortal)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> writer.worker.death() != null);
            assertThat(writer.worker.death()).isInstanceOf(Crash.class);
        }
    }

    /** A writer at work. Its batches are small, so there are several for each partition. */
    private static final class Running implements AutoCloseable {
        final Metrics metrics = new Metrics();
        final Worker worker;
        private final Consumer<byte[], byte[]> consumer;

        Running(EventTable table, Consumer<byte[], byte[]> consumer) {
            this.consumer = consumer;
            this.worker = Worker.start(
                    "writer", new EventWriter(consumer, table, 100, Duration.ofMillis(200), System::nanoTime, metrics));
        }

        @Override
        public void close() {
            worker.stop(Duration.ofSeconds(10));
            consumer.close();
        }
    }

    private Consumer<byte[], byte[]> consumer() {
        return Main.consumer(Settings.from(Map.of(
                "EVENTWRITER_KAFKA",
                KAFKA.getBootstrapServers(),
                "EVENTWRITER_CLICKHOUSE",
                "http://not.used",
                "EVENTWRITER_PASSWORD",
                "not used",
                "EVENTWRITER_GROUP",
                "group-of-" + database)));
    }

    private long countEvents() throws Exception {
        return Long.parseLong(clickHouse.execute("SELECT count() FROM events").strip());
    }

    /** One packet after the other, as the ad server does it, or a new topic could take the second before the first. */
    private static void send(int from, int to) throws Exception {
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(
                Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "max.in.flight.requests.per.connection", 1),
                new ByteArraySerializer(),
                new ByteArraySerializer())) {
            List<Future<RecordMetadata>> sent = new ArrayList<>();
            for (int block = from; block < to; block++) {
                byte[] value = Blocks.of(block * BLOCK_EVENTS, BLOCK_EVENTS);
                sent.add(producer.send(new ProducerRecord<>(Topics.EVENTS, block % 3, null, value)));
            }
            for (Future<RecordMetadata> block : sent) {
                block.get(30, TimeUnit.SECONDS);
            }
        }
    }
}
