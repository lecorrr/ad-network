package dev.tkachuk.adnet.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.http.ContentType;
import dev.tkachuk.adnet.http.HttpServer;
import dev.tkachuk.adnet.http.HttpStatus;
import dev.tkachuk.adnet.http.TextView;
import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpSettings;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class DevicesTest {

    private record Browser(Device device, String userAgent) {}

    private static final List<Browser> BROWSERS = List.of(
            new Browser(
                    Device.DESKTOP,
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"),
            new Browser(
                    Device.DESKTOP, "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:143.0) Gecko/20100101 Firefox/143.0"),
            new Browser(
                    Device.MOBILE,
                    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"),
            new Browser(
                    Device.MOBILE,
                    "Mozilla/5.0 (iPhone; CPU iPhone OS 18_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.6 Mobile/15E148 Safari/604.1"),
            new Browser(Device.MOBILE, "Mozilla/5.0 (Android 15; Mobile; rv:143.0) Gecko/143.0 Firefox/143.0"),
            new Browser(Device.TABLET, "Mozilla/5.0 (Android 15; Tablet; rv:143.0) Gecko/143.0 Firefox/143.0"),
            new Browser(
                    Device.TABLET,
                    "Mozilla/5.0 (Linux; Android 9; SM-T865) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"),
            new Browser(
                    Device.TABLET,
                    "Mozilla/5.0 (iPad; CPU OS 12_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/12.1 Mobile/15E148 Safari/604.1"),
            new Browser(Device.DESKTOP, "curl/8.9"));

    @Test
    void tellsPhonesTabletsAndComputersApart() throws Exception {
        try (EventLoop loop = EventLoop.start("test");
                HttpServer server = HttpServer.start(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        loop,
                        List.of(loop),
                        TcpSettings.defaults(),
                        System::currentTimeMillis,
                        worker -> (request, response) -> {
                            TextView userAgent = new TextView();
                            request.header("user-agent", userAgent);
                            response.send(
                                    HttpStatus.OK,
                                    ContentType.TEXT,
                                    StandardCharsets.UTF_8.encode(
                                            Devices.of(userAgent).name()));
                        });
                HttpClient client = HttpClient.newHttpClient()) {
            for (Browser browser : BROWSERS) {
                HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port()))
                        .header("User-Agent", browser.userAgent())
                        .build();
                assertThat(client.send(request, BodyHandlers.ofString()).body())
                        .as(browser.userAgent())
                        .isEqualTo(browser.device().name());
            }
        }
    }
}
