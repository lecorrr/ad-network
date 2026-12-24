package dev.tkachuk.adnet.writer;

import static java.util.Map.entry;

import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.service.AdminServer;
import dev.tkachuk.adnet.service.Startup;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.CooperativeStickyAssignor;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;

/** Starts an event writer, or with the word {@code migrate} brings the tables up to date and ends. */
public final class Main {

    private static final Duration GRACE = Duration.ofSeconds(10);

    private Main() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        Settings settings = Startup.begin(Main.class, "event-writer", Settings::from);
        ClickHouse clickHouse =
                new ClickHouse(settings.clickHouse(), settings.database(), settings.user(), settings.password());
        switch (String.join(" ", args)) {
            case "" -> run(settings, clickHouse);
            case "migrate" -> {
                int applied = new Migrations(clickHouse).apply();
                System.out.println("the tables are up to date, files applied now: " + applied);
                clickHouse.close();
            }
            default -> {
                System.err.println("usage: event-writer [migrate]");
                System.exit(2);
            }
        }
    }

    private static void run(Settings settings, ClickHouse clickHouse) throws IOException, InterruptedException {
        Metrics metrics = new Metrics();
        Consumer<byte[], byte[]> consumer = consumer(settings);
        EventWriter writer = new EventWriter(
                consumer, clickHouse, settings.batchEvents(), settings.batchWait(), System::nanoTime, metrics);
        Worker worker = Worker.start("writer", writer);
        EventLoop loop = EventLoop.start("admin");
        AdminServer admin = new AdminServer(
                new InetSocketAddress(settings.address(), settings.adminPort()),
                loop,
                () -> worker.death() == null ? List.of() : List.of(worker.name()),
                () -> metrics.partitions > 0,
                metrics::page);
        Runtime.getRuntime()
                .addShutdownHook(new Thread(
                        () -> {
                            worker.stop(GRACE);
                            // Leaves the group, so that another writer gets the partitions at once.
                            consumer.close();
                            clickHouse.close();
                            admin.close();
                            loop.close();
                        },
                        "stop"));
        Startup.watch(() -> worker.death() == null ? List.of() : List.of(worker.name()));
    }

    static Consumer<byte[], byte[]> consumer(Settings settings) {
        return new KafkaConsumer<>(
                Map.ofEntries(
                        entry(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, settings.kafka()),
                        entry(ConsumerConfig.GROUP_ID_CONFIG, settings.group()),
                        // The commits are a part of the protocol, see EventWriter.
                        entry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false),
                        entry(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                        entry(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false),
                        entry(
                                ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG,
                                CooperativeStickyAssignor.class.getName()),
                        entry(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, 10_000),
                        entry(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, 3_000),
                        // One poll should bring a batch when the writer has to catch up.
                        entry(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, 8 << 20),
                        entry(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 15_000),
                        entry(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000)),
                new ByteArrayDeserializer(),
                new ByteArrayDeserializer());
    }
}
