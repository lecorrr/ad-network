package dev.tkachuk.adnet.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.loop.EventLoop;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class AdminServerTest {

    private final EventLoop loop = EventLoop.start("admin");
    private final HttpClient client = HttpClient.newHttpClient();
    private volatile List<String> deaths = List.of();
    private volatile boolean ready;
    private AdminServer server;

    @BeforeEach
    void start() throws Exception {
        server = new AdminServer(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), loop, () -> deaths, () -> ready, () -> {
                    MetricsText page = new MetricsText("app_");
                    page.counter("things", "Things so far", 3);
                    page.gauge("room", "Room that is left", 0.5);
                    page.family("doors", "gauge", "Doors by colour");
                    page.sample("doors", "colour", "red", 2);
                    return page.toString();
                });
    }

    @AfterEach
    void stop() {
        server.close();
        loop.close();
        client.close();
    }

    @Test
    void isAliveUntilAThreadHasDied() throws Exception {
        assertThat(get("/health/live").statusCode()).isEqualTo(200);
        deaths = List.of("loans", "events");
        assertThat(get("/health/live").statusCode()).isEqualTo(503);
        assertThat(get("/health/live").body()).isEqualTo("dead: loans, events\n");
    }

    @Test
    void isReadyWhenTheProgramSaysSo() throws Exception {
        assertThat(get("/health/ready").statusCode()).isEqualTo(503);
        ready = true;
        assertThat(get("/health/ready").statusCode()).isEqualTo(200);
    }

    @Test
    void showsMetricsInTheFormatOfPrometheus() throws Exception {
        HttpResponse<String> page = get("/metrics");
        assertThat(page.headers().firstValue("content-type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("text/plain; version=0.0.4"));
        assertThat(page.body()).isEqualTo("""
                # HELP app_things_total Things so far
                # TYPE app_things_total counter
                app_things_total 3
                # HELP app_room Room that is left
                # TYPE app_room gauge
                app_room 0.5
                # HELP app_doors Doors by colour
                # TYPE app_doors gauge
                app_doors{colour="red"} 2
                """);
    }

    @Test
    void knowsNoOtherPage() throws Exception {
        assertThat(get("/").statusCode()).isEqualTo(404);
    }

    private HttpResponse<String> get(String path) throws Exception {
        URI address = URI.create("http://127.0.0.1:" + server.port() + path);
        return client.send(HttpRequest.newBuilder(address).build(), BodyHandlers.ofString());
    }
}
