package dev.tkachuk.adnet.campaigns;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.contracts.Topics;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole service with a real PostgreSQL, Kafka and ClickHouse, set up with the files that also set up the real ones.
 * All test classes share them, and one Spring context.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(FullService.StandingClock.class)
abstract class FullService {

    static final String OPERATOR = "operator-key-with-enough-characters";
    static final String AD_SERVER = "ad-server-key-with-enough-characters";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(System.getProperty("postgres.image"))
            .withEnv(Map.of("CAMPAIGNS_DB_OWNER_PASSWORD", "owner's", "CAMPAIGNS_DB_PASSWORD", "app's"))
            .withCopyFileToContainer(
                    MountableFile.forHostPath("../deploy/postgres/roles.sh"), "/docker-entrypoint-initdb.d/roles.sh");
    static final KafkaContainer KAFKA = new KafkaContainer(System.getProperty("kafka.image"));
    static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>(System.getProperty("clickhouse.image"))
            .withEnv(Map.of("WRITER_PASSWORD", "w", "REPORTS_PASSWORD", "r", "TRAINING_PASSWORD", "t"))
            .withCopyFileToContainer(
                    MountableFile.forHostPath("../deploy/clickhouse/users.xml"),
                    "/etc/clickhouse-server/users.d/adnet.xml")
            .withExposedPorts(8123)
            .waitingFor(Wait.forHttp("/ping").forPort(8123));

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    static final JsonMapper JSON = JsonMapper.shared();

    static {
        Startables.deepStart(POSTGRES, KAFKA, CLICKHOUSE).join();
        try {
            createTables();
            createTopic();
        } catch (Exception e) {
            throw new IllegalStateException("the services for the tests cannot be set up", e);
        }
    }

    @TestConfiguration
    static class StandingClock {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    @Autowired
    TestClock clock;

    @Value("${local.server.port}")
    int port;

    @Value("${local.management.port}")
    int adminPort;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        settings.add("CAMPAIGNS_DB_URL", FullService::databaseUrl);
        settings.add("CAMPAIGNS_DB_PASSWORD", () -> "app's");
        settings.add("CAMPAIGNS_DB_OWNER_PASSWORD", () -> "owner's");
        settings.add("CAMPAIGNS_KAFKA", KAFKA::getBootstrapServers);
        settings.add("CAMPAIGNS_ADMIN_KEY", () -> OPERATOR);
        settings.add("CAMPAIGNS_LOAN_KEY", () -> AD_SERVER);
        settings.add(
                "CAMPAIGNS_CLICKHOUSE", () -> "http://" + CLICKHOUSE.getHost() + ':' + CLICKHOUSE.getMappedPort(8123));
        settings.add("CAMPAIGNS_CLICKHOUSE_PASSWORD", () -> "r");
        settings.add("CAMPAIGNS_ADMIN_PORT", () -> 0);
        // Tests take these systems away, and should not wait long to see what happens then.
        settings.add("CAMPAIGNS_CLICKHOUSE_TIMEOUT", () -> "1s");
        settings.add("spring.kafka.producer.properties.delivery.timeout.ms", () -> 2_500);
        settings.add("spring.kafka.producer.properties.request.timeout.ms", () -> 2_000);
    }

    static String databaseUrl() {
        return "jdbc:postgresql://" + POSTGRES.getHost() + ':' + POSTGRES.getMappedPort(5432) + "/campaigns";
    }

    /** As the program does it: with few rights, or as the owner of the tables. */
    static Connection connect(boolean asOwner) throws SQLException {
        return asOwner
                ? DriverManager.getConnection(databaseUrl(), "campaigns_owner", "owner's")
                : DriverManager.getConnection(databaseUrl(), "campaigns_app", "app's");
    }

    /** The tables of event-writer, since that is the program that makes them. */
    private static void createTables() throws Exception {
        clickHouse("writer", "w", "CREATE DATABASE adnet");
        try (Stream<Path> files = Files.list(Path.of("../event-writer/src/main/resources/clickhouse"))) {
            for (Path file : files.sorted().toList()) {
                clickHouse("writer", "w", "USE adnet;" + Files.readString(file));
            }
        }
    }

    static String clickHouse(String user, String password, String statements) throws IOException, InterruptedException {
        ExecResult result = CLICKHOUSE.execInContainer(
                "clickhouse-client", "--user", user, "--password", password, "--multiquery", "--query", statements);
        if (result.getExitCode() != 0) {
            throw new IOException(result.getStderr());
        }
        return result.getStdout();
    }

    private static void createTopic() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                            new NewTopic(Topics.CAMPAIGNS, 2, (short) 1).configs(Map.of("cleanup.policy", "compact"))))
                    .all()
                    .get(30, TimeUnit.SECONDS);
        }
    }

    @BeforeEach
    void itIsLate() {
        clock.set(TestClock.LATE);
    }

    /** What came back. */
    record Answer(int status, String body) {
        <T> T as(Class<T> type) {
            return JSON.readValue(body, type);
        }

        /** What an error says, in the form of RFC 9457. */
        String detail() {
            JsonNode problem = JSON.readTree(body);
            if (problem.path("status").asInt() != status) {
                throw new AssertionError("not a problem in the common form: " + body);
            }
            return problem.path("detail").asString();
        }
    }

    Answer call(String method, String path, @Nullable String key, @Nullable Object body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(text(body)));
        if (key != null) {
            request.header("Authorization", "Bearer " + key);
        }
        HttpResponse<String> answer = CLIENT.send(request.build(), BodyHandlers.ofString(UTF_8));
        return new Answer(answer.statusCode(), answer.body());
    }

    private static String text(Object body) {
        return body instanceof String text ? text : JSON.writeValueAsString(body);
    }

    /** Adds an advertiser and says their key. */
    String newAdvertiser() throws IOException, InterruptedException {
        String name = "advertiser " + System.nanoTime();
        Answer answer = call("POST", "/v1/advertisers", OPERATOR, Map.of("name", name));
        return answer.as(AdvertiserController.WithKey.class).key();
    }

    Campaign create(String key, CampaignTerms terms) throws IOException, InterruptedException {
        Answer answer = call("POST", "/v1/campaigns", key, terms);
        if (answer.status() != 201) {
            throw new AssertionError("the campaign was not made: " + answer);
        }
        return answer.as(Campaign.class);
    }
}
