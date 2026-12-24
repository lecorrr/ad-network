package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.NOW;
import static dev.tkachuk.adnet.server.Samples.SERVER;
import static dev.tkachuk.adnet.server.Samples.TODAY;
import static dev.tkachuk.adnet.server.Samples.UNIT;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.contracts.Keywords;
import dev.tkachuk.adnet.engine.CountTable;
import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import dev.tkachuk.adnet.engine.ImpressionIds;
import dev.tkachuk.adnet.engine.TicketSeal;
import dev.tkachuk.adnet.http.HttpServer;
import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpSettings;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a page can ask, over a real connection. */
@Timeout(60)
class AdHandlerTest {

    private static final String PHONE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140 Mobile Safari/537.36";
    private static final String VISITOR = "adnet=00000000000000ff";

    private final AtomicLong clock = new AtomicLong(NOW);
    private final AtomicReference<Catalog> catalog = new AtomicReference<>(Samples.catalog());
    private final Metrics metrics = new Metrics();
    private final EventRing ring = new EventRing(8);
    private final EventLoop loop = EventLoop.start("test");
    private final HttpClient client = HttpClient.newHttpClient();
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        AdHandler.Shared shared = new AdHandler.Shared(
                catalog::get,
                new CountTable(1_000, 1, WhenFull.FORGET_ANOTHER),
                new Judge(SERVER, NOW, 1_000),
                metrics,
                clock::get,
                "https://ads7.example",
                "x-country",
                10_000);
        server = HttpServer.start(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                loop,
                List.of(loop),
                TcpSettings.defaults(),
                clock::get,
                worker -> new AdHandler(shared, ring, new ImpressionIds(SERVER, 0), new TicketSeal(new byte[32])));
    }

    @AfterEach
    void stop() {
        client.close();
        server.close();
        loop.close();
    }

    @Test
    void servesTheBestAdWithItsLinks() {
        catalog.set(Samples.catalog(
                Samples.ad(Samples.message(1, UNIT), 10 * UNIT), Samples.ad(Samples.message(2, 2 * UNIT), 10 * UNIT)));
        HttpResponse<String> answer = get("/v1/ad?slot=5");
        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.headers().firstValue("content-type")).hasValue("application/json");
        assertThat(answer.headers().firstValue("cache-control")).hasValue("no-store");
        JsonNode ad = JsonMapper.shared().readTree(answer.body());
        assertThat(ad.get("campaign").asInt()).isEqualTo(2);
        assertThat(ad.get("title").asString()).isEqualTo("Title 2");
        assertThat(ad.get("text").asString()).isEqualTo("Text of \"2\"");
        assertThat(ad.get("click").asString()).startsWith("https://ads7.example/v1/click?t=");
        assertThat(ad.get("view").asString()).startsWith("https://ads7.example/v1/view?t=");
        assertThat(metrics.adsServed.sum()).isEqualTo(1);
        assertThat(metrics.campaignsScored.sum()).isEqualTo(2);
    }

    @Test
    void saysWhenThereIsNoAd() {
        HttpResponse<String> answer = get("/v1/ad?slot=5");
        assertThat(answer.statusCode()).isEqualTo(204);
        assertThat(answer.body()).isEmpty();
        assertThat(metrics.requestsWithoutAd.sum()).isEqualTo(1);
    }

    @Test
    void chargesAClickAndTellsOfIt() {
        catalog.set(Samples.catalog(
                Samples.ad(Samples.message(1, UNIT), 10 * UNIT),
                Samples.ad(Samples.message(2, 1, 2 * UNIT, Set.of("running shoes")), 10 * UNIT)));
        JsonNode ad = ad("/v1/ad?slot=5&kw=coffee,Running++Shoes", "User-Agent", PHONE, "X-Country", "ua");
        assertThat(follow(ad, "view").statusCode()).isEqualTo(200);
        clock.addAndGet(3_000);
        HttpResponse<String> click = follow(ad, "click");
        assertThat(click.statusCode()).isEqualTo(302);
        assertThat(click.headers().firstValue("location")).hasValue("https://shop.example/2");
        assertThat(click.headers().firstValue("cache-control")).hasValue("no-store");

        List<Event> events = events();
        assertThat(events).hasSize(2);
        Event view = events.get(0);
        assertThat(view.kind()).isEqualTo(Event.Kind.VIEW);
        assertThat(view.verdict()).isEqualTo(ClickVerdict.NONE);
        assertThat(view.timeMillis()).isEqualTo(NOW);
        assertThat(view.priceMicros()).isZero();
        assertThat(view.country()).isEqualTo("UA");
        assertThat(view.device()).isEqualTo(Device.MOBILE);
        assertThat(view.slot()).isEqualTo(5);
        assertThat(view.campaignId()).isEqualTo(2);
        assertThat(view.keywordHash()).isEqualTo(Keywords.hash("running shoes"));
        assertThat((double) view.clickChance()).isCloseTo(0.01, org.assertj.core.api.Assertions.within(1e-6));
        Event charged = events.get(1);
        assertThat(charged.kind()).isEqualTo(Event.Kind.CLICK);
        assertThat(charged.verdict()).isEqualTo(ClickVerdict.CHARGED);
        assertThat(charged.timeMillis()).isEqualTo(NOW + 3_000);
        assertThat(charged.impressionId()).isEqualTo(view.impressionId());
        assertThat(charged.userHash()).isEqualTo(view.userHash());
        assertThat(charged.priceMicros()).as("as much as the second bid").isEqualTo(UNIT);
        assertThat(budgetLeft(2)).isEqualTo(9 * UNIT);
    }

    @Test
    void leadsToThePageAlsoWhenTheClickIsNotCharged() {
        catalog.set(Samples.catalog(Samples.ad(Samples.message(1, UNIT), 10 * UNIT)));
        JsonNode ad = ad("/v1/ad?slot=5");
        assertThat(follow(ad, "click").statusCode()).as("too fast").isEqualTo(302);
        clock.addAndGet(2_000);
        assertThat(follow(ad, "click").statusCode()).as("good").isEqualTo(302);
        assertThat(follow(ad, "click").statusCode()).as("again").isEqualTo(302);
        assertThat(events().stream().map(Event::verdict))
                .containsExactly(ClickVerdict.TOO_FAST, ClickVerdict.CHARGED, ClickVerdict.REPEATED);
        assertThat(metrics.clicks.get(ClickVerdict.REPEATED).sum()).isEqualTo(1);
        assertThat(budgetLeft(1)).isEqualTo(10 * UNIT - 10_000);
    }

    @Test
    void leadsToThePageOfACampaignThatHasBeenPaused() {
        CampaignMessage message = Samples.message(1, UNIT);
        catalog.set(Samples.catalog(Samples.ad(message, 10 * UNIT)));
        JsonNode ad = ad("/v1/ad?slot=5");
        catalog.set(Samples.catalog(Samples.ad(Samples.paused(message), 10 * UNIT)));
        assertThat(get("/v1/ad?slot=5").statusCode()).isEqualTo(204);
        clock.addAndGet(2_000);
        assertThat(follow(ad, "click").headers().firstValue("location")).hasValue("https://shop.example/1");
    }

    /** No event, no charge. */
    @Test
    void doesNotChargeWhenThereIsNoRoomForTheEvent() {
        catalog.set(Samples.catalog(Samples.ad(Samples.message(1, UNIT), 10 * UNIT)));
        List<JsonNode> ads = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            ads.add(ad("/v1/ad?slot=5"));
        }
        for (int i = 0; i < 8; i++) {
            follow(ads.get(i), "view");
        }
        clock.addAndGet(2_000);
        assertThat(follow(ads.get(0), "click").statusCode()).isEqualTo(302);
        assertThat(follow(ads.get(8), "view").statusCode()).isEqualTo(200);
        assertThat(budgetLeft(1)).isEqualTo(10 * UNIT);
        assertThat(metrics.eventsWithoutRoom.sum()).isEqualTo(2);

        assertThat(events()).hasSize(8);
        follow(ads.get(0), "click");
        assertThat(events().getFirst().verdict())
                .as("nothing was held against it")
                .isEqualTo(ClickVerdict.CHARGED);
    }

    @Test
    void countsAViewOnceHoweverOftenThePictureIsLoaded() {
        catalog.set(Samples.catalog(Samples.ad(Samples.message(1, UNIT), 10 * UNIT)));
        JsonNode ad = ad("/v1/ad?slot=5");
        follow(ad, "view");
        HttpResponse<String> again = follow(ad, "view");
        assertThat(again.headers().firstValue("content-type")).hasValue("image/gif");
        assertThat(events()).hasSize(1);
        assertThat(metrics.viewsCounted.sum()).isEqualTo(1);
        assertThat(metrics.viewsNotCounted.sum()).isEqualTo(1);
    }

    @Test
    void showsAnAdToOnePersonOnlyAsOftenAsTheCampaignWants() {
        CampaignMessage base = Samples.message(1, UNIT);
        CampaignMessage twiceADay = new CampaignMessage(
                1,
                1,
                1,
                true,
                UNIT,
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                2,
                base.title(),
                base.text(),
                base.landingUrl());
        catalog.set(Samples.catalog(Samples.ad(twiceADay, 10 * UNIT)));
        for (int i = 0; i < 2; i++) {
            follow(ad("/v1/ad?slot=5", "Cookie", VISITOR), "view");
        }
        assertThat(get("/v1/ad?slot=5", "Cookie", VISITOR).statusCode()).isEqualTo(204);
        assertThat(get("/v1/ad?slot=5", "Cookie", "adnet=0000000000000001").statusCode())
                .isEqualTo(200);
        clock.addAndGet(24 * 3_600_000);
        catalog.get().ad(1).campaign().budget().lend(TODAY + 1, UNIT);
        assertThat(get("/v1/ad?slot=5", "Cookie", VISITOR).statusCode())
                .as("the next day")
                .isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {VISITOR, "a=b; " + VISITOR, VISITOR + "; c=d", "myadnet=1; " + VISITOR, "a=1;" + VISITOR})
    void recognizesAVisitor(String cookies) {
        catalog.set(Samples.catalog(Samples.ad(Samples.message(1, UNIT), 10 * UNIT)));
        HttpResponse<String> answer = get("/v1/ad?slot=5", "Cookie", cookies);
        assertThat(answer.headers().firstValue("set-cookie")).isEmpty();
        follow(JsonMapper.shared().readTree(answer.body()), "view");
        assertThat(events().getFirst().userHash()).isEqualTo(0xff);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a=b",
                "myadnet=00000000000000ff",
                "adnet=",
                "adnet=ff",
                "adnet=00000000000000fg",
                "adnet=00000000000000ff0",
                "adnet=0000000000000000"
            })
    void givesANumberToAVisitorWithoutOne(String cookies) {
        String first = newCookie(get("/v1/ad?slot=5", "Cookie", cookies));
        String second = newCookie(get("/v1/ad?slot=5"));
        assertThat(first).matches("adnet=[0-9a-f]{16}").isNotEqualTo(second);
        assertThat(get("/v1/ad?slot=5", "Cookie", first).headers().firstValue("set-cookie"))
                .isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "GET, /v1/ad, 400",
        "GET, /v1/ad?slot=0, 400",
        "GET, /v1/ad?slot=-1, 400",
        "GET, /v1/ad?slot=abc, 400",
        "GET, /v1/view, 400",
        "GET, /v1/view?t=abc, 400",
        "GET, /v1/click, 400",
        "GET, /v1/click?t=abc, 400",
        "GET, /v1/other, 404",
        "GET, /, 404",
        "HEAD, /v1/click?t=abc, 405",
        "POST, /v1/ad?slot=1, 405",
    })
    void refusesWhatMakesNoSense(String method, String path, int status) {
        assertThat(send(method, path).statusCode()).isEqualTo(status);
        assertThat(ring.size()).isZero();
        assertThat(metrics.badRequests.sum()).isEqualTo(status == 400 ? 1 : 0);
    }

    @Test
    void refusesALinkThatSomebodyHasChanged() {
        catalog.set(Samples.catalog(Samples.ad(Samples.message(1, UNIT), 10 * UNIT)));
        String link = ad("/v1/ad?slot=5").get("click").asString();
        clock.addAndGet(2_000);
        char last = link.charAt(60);
        String changed = link.substring(0, 60) + (last == 'A' ? 'B' : 'A') + link.substring(61);
        assertThat(get(changed.substring("https://ads7.example".length())).statusCode())
                .isEqualTo(400);
        assertThat(ring.size()).isZero();
        assertThat(budgetLeft(1)).isEqualTo(10 * UNIT);
    }

    /** Over a plain socket: Java's client does not send what is not a proper address. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "kw=shoes | 200",
                "kw=SHOES | 200",
                "kw=%20shoes+ | 200",
                "kw=,,shoes | 200",
                "kw=%zz,shoes,% | 200",
                "kw=boots | 204",
                "kw= | 204",
                "kw=shoes%2Cboots | 204",
            })
    void findsAKeywordAmongBrokenOnes(String keywords, int status) throws IOException {
        catalog.set(Samples.catalog(Samples.ad(Samples.message(1, 1, UNIT, Set.of("shoes")), 10 * UNIT)));
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            String request = "GET /v1/ad?slot=5&" + keywords + " HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(US_ASCII));
            String answer = new String(socket.getInputStream().readAllBytes(), US_ASCII);
            assertThat(answer).startsWith("HTTP/1.1 " + status + " ");
        }
    }

    private long budgetLeft(int campaign) {
        return catalog.get().ad(campaign).campaign().budget().left(TODAY);
    }

    private JsonNode ad(String path, String... headers) {
        HttpResponse<String> answer = get(path, headers);
        assertThat(answer.statusCode()).isEqualTo(200);
        return JsonMapper.shared().readTree(answer.body());
    }

    private HttpResponse<String> follow(JsonNode ad, String link) {
        return get(ad.get(link).asString().substring("https://ads7.example".length()));
    }

    private HttpResponse<String> get(String path, String... headers) {
        return send("GET", path, headers);
    }

    private HttpResponse<String> send(String method, String path, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .method(method, BodyPublishers.noBody());
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            return client.send(request.build(), BodyHandlers.ofString());
        } catch (IOException e) {
            throw new AssertionError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static String newCookie(HttpResponse<String> answer) {
        String cookie = answer.headers().firstValue("set-cookie").orElseThrow();
        assertThat(cookie).endsWith("; Path=/v1; Max-Age=15552000; HttpOnly; Secure; SameSite=None");
        return cookie.substring(0, cookie.indexOf(';'));
    }

    /** The events since the last call. All answers have arrived, so the loop writes nothing now. */
    private List<Event> events() {
        ByteBuffer block = ByteBuffer.allocate(EventBlock.HEADER_BYTES + 100 * EventLayout.BYTES)
                .position(EventBlock.HEADER_BYTES);
        int count = ring.drainTo(block);
        block.flip();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            events.add(EventBlock.read(block, i));
        }
        return events;
    }
}
