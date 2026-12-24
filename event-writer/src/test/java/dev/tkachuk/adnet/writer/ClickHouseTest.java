package dev.tkachuk.adnet.writer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.tkachuk.adnet.service.Secret;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What goes over the wire. {@link CrashPointsIT} has the real ClickHouse. */
@Timeout(30)
class ClickHouseTest {

    private final List<String> queries = new CopyOnWriteArrayList<>();
    private final List<Integer> lengths = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private ClickHouse clickHouse;
    private int status = 200;
    private boolean lateError;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            queries.add(URLDecoder.decode(exchange.getRequestURI().getRawQuery(), UTF_8));
            lengths.add(exchange.getRequestBody().readAllBytes().length);
            assertThat(exchange.getRequestHeaders().getFirst("X-ClickHouse-User"))
                    .isEqualTo("writer");
            assertThat(exchange.getRequestHeaders().getFirst("X-ClickHouse-Key"))
                    .isEqualTo("hidden");
            if (lateError) {
                exchange.getResponseHeaders().add("X-ClickHouse-Exception-Code", "241");
            }
            byte[] answer = "Code: 241. DB::Exception: too much".getBytes(UTF_8);
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        URI address = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        clickHouse = new ClickHouse(address, "adnet", "writer", new Secret("hidden"));
    }

    @AfterEach
    void stop() {
        clickHouse.close();
        server.stop(0);
    }

    @Test
    void sendsTheTokenAndTurnsDeduplicationOnForTheReportsToo() throws Exception {
        clickHouse.insert("adnet.events/3/5-9/1000", rows(3));
        assertThat(queries)
                .singleElement()
                .asString()
                .contains("insert_deduplication_token=adnet.events/3/5-9/1000")
                .contains("deduplicate_blocks_in_dependent_materialized_views=1")
                .contains("database=adnet")
                .contains("query=INSERT INTO events (time, kind,")
                .doesNotContain("hidden");
        assertThat(lengths).containsExactly(3 * 57);
    }

    @Test
    void saysWhatClickHouseComplainsAbout() {
        status = 500;
        assertThatThrownBy(() -> clickHouse.insert("token", rows(1)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("500")
                .hasMessageContaining("too much");
    }

    @Test
    void doesNotTakeAnErrorThatComesLateForASuccess() {
        lateError = true;
        assertThatThrownBy(() -> clickHouse.insert("token", rows(1))).isInstanceOf(IOException.class);
    }

    @Test
    void saysWhenNobodyIsThere() {
        server.stop(0);
        assertThatThrownBy(() -> clickHouse.insert("token", rows(1))).isInstanceOf(IOException.class);
    }

    private static EventRows rows(int count) {
        EventRows rows = new EventRows(count);
        for (int i = 0; i < count; i++) {
            rows.add(Blocks.event(i));
        }
        return rows;
    }
}
