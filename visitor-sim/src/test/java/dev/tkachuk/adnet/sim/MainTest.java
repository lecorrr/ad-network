package dev.tkachuk.adnet.sim;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.json.JsonMapper;

/** The whole simulation against an ad network of a few lines, which can be told to make mistakes. */
@Timeout(60)
class MainTest {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final LongAdder views = new LongAdder();
    private final LongAdder clicks = new LongAdder();
    private final AtomicInteger campaigns = new AtomicInteger();
    private final List<String> cookies = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    /** Every so many views are not written down, 0 for none. */
    private int losesEvery;

    private HttpServer server;
    private String address;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/advertisers", exchange -> answer(exchange, 201, Map.of("id", 1, "key", "key")));
        server.createContext("/v1/campaigns", this::campaign);
        server.createContext("/v1/ad", this::ad);
        server.createContext("/v1/view", exchange -> {
            views.increment();
            answer(exchange, 200, "");
        });
        server.createContext("/v1/click", exchange -> {
            clicks.increment();
            exchange.getResponseHeaders().add("Location", "https://shop.example/");
            answer(exchange, 302, "");
        });
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void campaign(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestMethod().equals("POST")) {
            answer(exchange, 201, Map.of("id", campaigns.incrementAndGet()));
        } else if (path.endsWith("/report")) {
            // Everything has happened with the first campaign.
            boolean first = path.contains("/1/");
            long lost = losesEvery == 0 ? 0 : views.sum() / losesEvery;
            answer(
                    exchange,
                    200,
                    !first
                            ? List.of()
                            : List.of(Map.of(
                                    "day",
                                    "2026-12-14",
                                    "views",
                                    views.sum() - lost,
                                    "visitors",
                                    1,
                                    "clicks",
                                    clicks.sum(),
                                    "chargedClicks",
                                    1,
                                    "costMicros",
                                    1,
                                    "expectedClicks",
                                    0.5)));
        } else {
            answer(exchange, 200, Map.of("published", true));
        }
    }

    private void ad(HttpExchange exchange) throws IOException {
        cookies.add(exchange.getRequestHeaders().getFirst("Cookie"));
        answer(
                exchange,
                200,
                Map.of(
                        "campaign",
                        1,
                        "title",
                        "title",
                        "text",
                        "text",
                        "click",
                        address + "/v1/click?t=1",
                        "view",
                        address + "/v1/view?t=1"));
    }

    private static void answer(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = body instanceof String text ? text.getBytes(UTF_8) : JSON.writeValueAsBytes(body);
        exchange.getRequestBody().readAllBytes();
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private boolean simulate(String adServers) throws Exception {
        Settings settings = Settings.from(Map.of(
                "SIM_CAMPAIGN_SERVICE", address,
                "SIM_OPERATOR_KEY", "operator",
                "SIM_AD_SERVERS", adServers,
                "SIM_VISITS_PER_SECOND", "400",
                "SIM_SECONDS", "1",
                "SIM_CAMPAIGNS", "25",
                "SIM_CLICK_BOOST", "3"));
        return new Main(settings, Clock.systemUTC(), new PrintStream(printed, true, UTF_8), Duration.ofSeconds(1))
                .run();
    }

    @Test
    void isContentWithANetworkThatCountsRight() throws Exception {
        // The first server is not there. A page then asks the second one.
        assertThat(simulate("http://127.0.0.1:1," + address))
                .as(printed.toString(UTF_8))
                .isTrue();
        assertThat(views.sum()).isEqualTo(400);
        assertThat(clicks.sum()).isGreaterThan(50);
        assertThat(cookies).allMatch(cookie -> cookie.matches("adnet=[0-9a-f]{16}"));
        assertThat(printed.toString(UTF_8))
                .contains("400 visits, 0 without an ad, 0 with an ad of somebody else, 0 without an answer", "adds up");
    }

    @Test
    void noticesANetworkThatLosesViews() throws Exception {
        losesEvery = 100;
        assertThat(simulate(address)).isFalse();
        assertThat(printed.toString(UTF_8)).contains("campaign 1: 4 of 400 views are missing in the report");
    }
}
