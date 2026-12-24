package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.UNIT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.contracts.Loans.Loan;
import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.engine.AdRequest;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The whole server with a real Kafka. Only campaign-service is a fake. */
@Timeout(120)
class AdServerIT {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final KafkaContainer KAFKA = new KafkaContainer(System.getProperty("kafka.image"));
    private static final AtomicInteger NEXT_CAMPAIGN = new AtomicInteger(1);

    /** Runs ahead of the real one when a test does not want to wait. */
    private final AtomicLong aheadMillis = new AtomicLong();

    private final HttpClient client = HttpClient.newHttpClient();
    private final List<Loans.Return> returns = new CopyOnWriteArrayList<>();
    private final int campaign = NEXT_CAMPAIGN.getAndIncrement();
    private HttpServer campaignService;
    private Settings settings;
    private AdServer server;

    @BeforeAll
    static void startKafka() throws Exception {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                            new NewTopic(Topics.CAMPAIGNS, 2, (short) 1).configs(Map.of("cleanup.policy", "compact")),
                            new NewTopic(Topics.EVENTS, 3, (short) 1)))
                    .all()
                    .get(30, TimeUnit.SECONDS);
        }
    }

    @AfterAll
    static void stopKafka() {
        KAFKA.stop();
    }

    @BeforeEach
    void start() throws IOException {
        campaignService = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        campaignService.createContext(Loans.REQUEST_PATH, this::lend);
        campaignService.createContext(Loans.RETURN_PATH, this::takeBack);
        campaignService.start();
        settings = Settings.from(Map.of(
                "ADSERVER_NUMBER", "7",
                "ADSERVER_PORT", "0",
                "ADSERVER_ADMIN_PORT", "0",
                "ADSERVER_LOOPS", "2",
                "ADSERVER_PUBLIC_URL", "http://ads7.example",
                "ADSERVER_TICKET_KEY", "a".repeat(43) + "=",
                "ADSERVER_KAFKA", KAFKA.getBootstrapServers(),
                "ADSERVER_CAMPAIGN_SERVICE",
                        "http://127.0.0.1:" + campaignService.getAddress().getPort(),
                "ADSERVER_LOAN_KEY", "key"));
        server = new AdServer(settings, () -> System.currentTimeMillis() + aheadMillis.get());
    }

    @AfterEach
    void stop() {
        server.close();
        campaignService.stop(0);
        client.close();
    }

    /** Ten units for everybody who asks. */
    private void lend(HttpExchange exchange) throws IOException {
        Loans.Request request = JSON.readValue(exchange.getRequestBody(), Loans.Request.class);
        int today = AdRequest.dayOf(System.currentTimeMillis() + aheadMillis.get());
        byte[] reply = JSON.writeValueAsBytes(new Loans.Reply(request.campaigns().stream()
                .map(id -> new Loan(id, today, 10 * UNIT))
                .toList()));
        exchange.sendResponseHeaders(200, reply.length);
        exchange.getResponseBody().write(reply);
        exchange.close();
    }

    private void takeBack(HttpExchange exchange) throws IOException {
        returns.add(JSON.readValue(exchange.getRequestBody(), Loans.Return.class));
        exchange.sendResponseHeaders(204, -1);
        exchange.close();
    }

    @Test
    void servesCountsChargesAndGivesTheRestBack() throws Exception {
        assertThat(admin("/health/live").statusCode()).isEqualTo(200);
        assertThat(admin("/health/ready").statusCode()).isEqualTo(503);
        publish(Samples.message(campaign, 1, UNIT, Set.of("word" + campaign)));
        server.serve();
        assertThat(admin("/health/ready").statusCode()).isEqualTo(200);

        JsonNode ad = awaitAd();
        assertThat(ad.get("campaign").asInt()).isEqualTo(campaign);
        page(ad, "view");
        aheadMillis.addAndGet(2_000);
        assertThat(page(ad, "click").headers().firstValue("location")).hasValue("https://shop.example/" + campaign);

        List<Event> events = awaitEvents(2);
        assertThat(events).extracting(Event::kind).containsExactlyInAnyOrder(Event.Kind.VIEW, Event.Kind.CLICK);
        assertThat(events)
                .filteredOn(event -> event.kind() == Event.Kind.CLICK)
                .singleElement()
                .satisfies(click -> {
                    assertThat(click.verdict()).isEqualTo(ClickVerdict.CHARGED);
                    assertThat(click.priceMicros()).isEqualTo(10_000);
                });
        String metrics = admin("/metrics").body();
        assertThat(metrics)
                .contains("adserver_clicks_total{verdict=\"charged\"} 1\n")
                .contains("adserver_events_sent_total 2\n")
                .contains("adserver_events_lost_total 0\n")
                .contains("adserver_loop_busy_seconds_total{loop=\"ads-1\"} ");

        server.close();
        assertThat(returns)
                .flatExtracting(Loans.Return::unspent)
                .filteredOn(loan -> loan.campaignId() == campaign)
                .singleElement()
                .satisfies(loan -> assertThat(loan.micros()).isEqualTo(10 * UNIT - 10_000));
    }

    @Test
    void goesOnWhileKafkaIsAwayAndSendsEverythingOnceAfterwards() throws Exception {
        publish(Samples.message(campaign, 1, UNIT, Set.of("word" + campaign)));
        server.serve();
        awaitAd();
        String container = KAFKA.getContainerId();
        DockerClientFactory.lazyClient().pauseContainerCmd(container).exec();
        Set<String> served = new HashSet<>();
        try {
            for (int i = 0; i < 500; i++) {
                JsonNode ad = JSON.readTree(askForAd().body());
                served.add(ad.get("view").asString());
                page(ad, "view");
            }
            // By now the publisher has tried in vain more than once.
            TimeUnit.SECONDS.sleep(3);
        } finally {
            DockerClientFactory.lazyClient().unpauseContainerCmd(container).exec();
        }
        assertThat(served).hasSize(500);
        List<Event> events = awaitEvents(500);
        // A little longer, to see whether something comes twice.
        TimeUnit.SECONDS.sleep(2);
        assertThat(awaitEvents(500)).hasSize(500);
        assertThat(events.stream().map(Event::impressionId).distinct()).hasSize(500);
    }

    /**
     * Kafka names a partition a moment before it can take anything for it: when the topic is new, and when Kafka itself
     * starts. A packet that comes too early must not be overtaken by the next one. Kafka would refuse it for ever, and
     * the partition would hang. Tiny packets for 300 partitions make sure that it would happen here.
     */
    @Test
    @SuppressWarnings("FutureReturnValueIgnored") // It says the same as the callback.
    void noPartitionHangsThatWasNotReadyAtFirst() throws Exception {
        NewTopic topic = new NewTopic("many-partitions-" + campaign, 300, (short) 1);
        Map<String, Object> tinyPackets = new HashMap<>(KafkaClients.producerSettings(settings));
        tinyPackets.put(ProducerConfig.BATCH_SIZE_CONFIG, 200);
        tinyPackets.put(ProducerConfig.LINGER_MS_CONFIG, 0);
        tinyPackets.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "none");
        tinyPackets.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 30_000);
        AtomicInteger waiting = new AtomicInteger(20 * topic.numPartitions());
        Producer<byte[], byte[]> producer =
                new KafkaProducer<>(tinyPackets, new ByteArraySerializer(), new ByteArraySerializer());
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(topic)).all().get(30, TimeUnit.SECONDS);
            for (int i = waiting.get(); i > 0; i--) {
                producer.send(
                        new ProducerRecord<>(topic.name(), i % topic.numPartitions(), null, new byte[150]),
                        (metadata, problem) -> {
                            if (problem == null) {
                                waiting.decrementAndGet();
                            }
                        });
            }
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(
                            () -> assertThat(waiting).as("unconfirmed packets").hasValue(0));
        } finally {
            producer.close(Duration.ZERO);
        }
    }

    @Test
    void stopsAlsoWhenItHasNeverServed() {
        server.close();
        assertThat(returns).isEmpty();
    }

    private void publish(CampaignMessage message) throws Exception {
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(
                Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new StringSerializer(),
                new ByteArraySerializer())) {
            producer.send(new ProducerRecord<>(
                            Topics.CAMPAIGNS, Integer.toString(message.id()), JSON.writeValueAsBytes(message)))
                    .get(30, TimeUnit.SECONDS);
        }
    }

    /** The first request finds a campaign without money. The next ones come after the loan. */
    private JsonNode awaitAd() {
        CompletableFuture<JsonNode> found = new CompletableFuture<>();
        await().until(() -> {
            HttpResponse<String> answer = askForAd();
            if (answer.statusCode() == 200) {
                found.complete(JSON.readTree(answer.body()));
            }
            return found.isDone();
        });
        return found.join();
    }

    private HttpResponse<String> askForAd() throws IOException, InterruptedException {
        return get("http://127.0.0.1:" + server.port() + "/v1/ad?slot=1&kw=word" + campaign);
    }

    private HttpResponse<String> page(JsonNode ad, String link) throws Exception {
        String path = ad.get(link).asString().substring("http://ads7.example".length());
        HttpResponse<String> answer = get("http://127.0.0.1:" + server.port() + path);
        assertThat(answer.statusCode()).isIn(200, 302);
        return answer;
    }

    private HttpResponse<String> admin(String path) throws Exception {
        return get("http://127.0.0.1:" + server.adminPort() + path);
    }

    private HttpResponse<String> get(String url) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(url)).build(), BodyHandlers.ofString());
    }

    /** All events of this test's campaign, as soon as there are this many. */
    private List<Event> awaitEvents(int count) {
        List<Event> events = new ArrayList<>();
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(
                new HashMap<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers())),
                new ByteArrayDeserializer(),
                new ByteArrayDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(Topics.EVENTS).stream()
                    .map(partition -> new TopicPartition(partition.topic(), partition.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            await().atMost(Duration.ofSeconds(60)).until(() -> {
                for (ConsumerRecord<byte[], byte[]> record : consumer.poll(Duration.ofMillis(200))) {
                    ByteBuffer block = ByteBuffer.wrap(record.value());
                    int size = EventBlock.countEvents(block);
                    for (int i = 0; i < size; i++) {
                        Event event = EventBlock.read(block, i);
                        if (event.campaignId() == campaign) {
                            events.add(event);
                        }
                    }
                }
                return events.size() >= count;
            });
        }
        return events;
    }
}
