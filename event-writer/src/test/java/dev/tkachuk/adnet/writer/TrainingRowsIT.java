package dev.tkachuk.adnet.writer;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.service.Secret;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/** The query that adtrain is fed with is written against the tables of this module, and has to change with them. */
@Timeout(120)
class TrainingRowsIT {

    private static final Path QUERY = Path.of("../scripts/training_rows.sql");

    /** What native/adtrain/samples.cpp reads. */
    private static final int ROW_BYTES = 28;

    private static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>(System.getProperty("clickhouse.image"))
            .withEnv("CLICKHOUSE_USER", "writer")
            .withEnv("CLICKHOUSE_PASSWORD", "secret")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1")
            .withExposedPorts(8123)
            .waitingFor(Wait.forHttp("/ping").forPort(8123));

    private final long now = System.currentTimeMillis();

    private record Row(long time, int campaign, int slot, String country, int device, long keyword, boolean clicked) {}

    @BeforeAll
    static void start() {
        CLICKHOUSE.start();
    }

    @AfterAll
    static void stop() {
        CLICKHOUSE.stop();
    }

    @Test
    void hasEveryViewOfAPersonOnceAndInTheOrderOfTime() throws Exception {
        URI address = URI.create("http://" + CLICKHOUSE.getHost() + ':' + CLICKHOUSE.getMappedPort(8123));
        List<Event> events = List.of(
                view(5, Duration.ofMinutes(56)),
                click(5, ClickVerdict.NO_BUDGET),
                click(5, ClickVerdict.REPEATED),
                view(1, Duration.ofMinutes(60)),
                view(2, Duration.ofMinutes(59)),
                click(2, ClickVerdict.CHARGED),
                view(3, Duration.ofMinutes(58)),
                click(3, ClickVerdict.TOO_FAST),
                view(4, Duration.ofMinutes(57)),
                click(4, ClickVerdict.TOO_FAST),
                click(4, ClickVerdict.CHARGED),
                view(6, Duration.ofSeconds(50)),
                view(7, Duration.ofDays(40)),
                click(8, ClickVerdict.CHARGED));
        try (ClickHouse clickHouse = new ClickHouse(address, "adnet", "writer", new Secret("secret"))) {
            new Migrations(clickHouse).apply();
            EventRows rows = new EventRows(events.size());
            events.forEach(rows::add);
            clickHouse.insert("all", rows);
        }
        // Not 3 and 4, which a program has clicked; not 6, which may still be clicked; not 7, which is too old.
        assertThat(query(address))
                .containsExactly(
                        row(1, Duration.ofMinutes(60), false),
                        row(2, Duration.ofMinutes(59), true),
                        row(5, Duration.ofMinutes(56), true));
    }

    private Event view(int impression, Duration ago) {
        return event(Event.Kind.VIEW, ClickVerdict.NONE, impression, now - ago.toMillis());
    }

    private Event click(int impression, ClickVerdict verdict) {
        return event(Event.Kind.CLICK, verdict, impression, now - 1_000);
    }

    private static Event event(Event.Kind kind, ClickVerdict verdict, int impression, long time) {
        long price = verdict == ClickVerdict.CHARGED ? 250_000 : 0;
        return new Event(
                kind, verdict, time, impression, 100 + impression, 9, -impression, price, 5, 0.1f, "UA", Device.TABLET);
    }

    private Row row(int impression, Duration ago, boolean clicked) {
        return new Row(now - ago.toMillis(), 100 + impression, 5, "UA", 2, -impression, clicked);
    }

    private static List<Row> query(URI address) throws Exception {
        String query = URLEncoder.encode(Files.readString(QUERY), UTF_8);
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<byte[]> answer = client.send(
                    HttpRequest.newBuilder(
                                    address.resolve("/?database=adnet&param_days=30&param_settled=60&query=" + query))
                            .header("X-ClickHouse-User", "writer")
                            .header("X-ClickHouse-Key", "secret")
                            .POST(BodyPublishers.noBody())
                            .build(),
                    BodyHandlers.ofByteArray());
            assertThat(answer.statusCode()).as(new String(answer.body(), UTF_8)).isEqualTo(200);
            assertThat(answer.body().length % ROW_BYTES).isZero();
            List<Row> rows = new ArrayList<>();
            ByteBuffer bytes = ByteBuffer.wrap(answer.body()).order(ByteOrder.LITTLE_ENDIAN);
            while (bytes.hasRemaining()) {
                long time = bytes.getLong();
                int campaign = bytes.getInt();
                int slot = bytes.getInt();
                byte[] country = new byte[2];
                bytes.get(country);
                rows.add(new Row(
                        time,
                        campaign,
                        slot,
                        new String(country, US_ASCII),
                        bytes.get(),
                        bytes.getLong(),
                        bytes.get() == 1));
            }
            return rows;
        }
    }
}
