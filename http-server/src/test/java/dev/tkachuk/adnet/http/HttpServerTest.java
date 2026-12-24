package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpSettings;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Timeout(60)
class HttpServerTest {

    private static final HttpHeader NO_STORE = HttpHeader.of("Cache-Control", "no-store");
    private static final long NOW = Instant.parse("2026-12-23T14:05:06.789Z").toEpochMilli();

    private final List<EventLoop> loops = List.of(EventLoop.start("http-0"), EventLoop.start("http-1"));
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.start(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                loops.get(0),
                loops,
                TcpSettings.defaults(),
                () -> NOW,
                loop -> new TestHandler());
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
        for (EventLoop loop : loops) {
            CompletableFuture<Integer> lent = new CompletableFuture<>();
            loop.execute(() -> lent.complete(loop.buffers().lent()));
            assertThat(lent.get(5, TimeUnit.SECONDS)).isZero();
            loop.close();
        }
    }

    private static final class TestHandler implements HttpHandler {

        private final TextView view = new TextView();

        @Override
        public void handle(HttpRequest request, HttpResponse response) {
            if (request.isPath("/echo")) {
                response.send(HttpStatus.OK, ContentType.TEXT, request.body());
            } else if (request.isPath("/size") && request.parameter("n", view)) {
                response.send(HttpStatus.OK, ContentType.TEXT, ByteBuffer.wrap(new byte[view.toInt()]));
            } else if (request.isPath("/empty")) {
                response.add(NO_STORE).send(HttpStatus.NO_CONTENT);
            } else if (request.isPath("/move") && request.parameter("to", view)) {
                response.add("Location", String.valueOf(view.decoded())).send(HttpStatus.FOUND);
            } else if (request.isPath("/twice")) {
                response.send(HttpStatus.OK);
                response.send(HttpStatus.OK);
            } else if (!request.isPath("/silent")) {
                response.send(HttpStatus.NOT_FOUND);
            }
        }
    }

    /** A client that somebody else wrote is the better judge of whether this is HTTP. */
    @Test
    void theClientOfTheJdkUnderstandsEveryAnswer() throws Exception {
        try (HttpClient client =
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var echo = client.send(
                    java.net.http.HttpRequest.newBuilder(uri("/echo"))
                            .POST(BodyPublishers.ofString("привіт"))
                            .build(),
                    BodyHandlers.ofString(UTF_8));
            assertThat(echo.statusCode()).isEqualTo(200);
            assertThat(echo.body()).isEqualTo("привіт");
            assertThat(echo.headers().firstValue("Content-Type")).contains("text/plain; charset=utf-8");
            assertThat(echo.headers().firstValue("Date")).contains("Wed, 23 Dec 2026 14:05:06 GMT");

            List<CompletableFuture<java.net.http.HttpResponse<byte[]>>> answers = new ArrayList<>();
            for (int size = 0; size < 200; size++) {
                answers.add(client.sendAsync(
                        java.net.http.HttpRequest.newBuilder(uri("/size?n=" + size * 1000))
                                .build(),
                        BodyHandlers.ofByteArray()));
            }
            for (int size = 0; size < 200; size++) {
                assertThat(answers.get(size).get(10, TimeUnit.SECONDS).body()).hasSize(size * 1000);
            }

            var head = client.send(
                    java.net.http.HttpRequest.newBuilder(uri("/size?n=1234"))
                            .HEAD()
                            .build(),
                    BodyHandlers.ofString());
            assertThat(head.headers().firstValue("Content-Length")).contains("1234");
            assertThat(head.body()).isEmpty();

            var empty = client.send(
                    java.net.http.HttpRequest.newBuilder(uri("/empty")).build(), BodyHandlers.ofString());
            assertThat(empty.statusCode()).isEqualTo(204);
            assertThat(empty.headers().firstValue("Content-Length")).isEmpty();
            assertThat(empty.headers().firstValue("Cache-Control")).contains("no-store");
        }
    }

    @Test
    void answersRequestsThatAreSentTogetherInTheirOrder() throws IOException {
        StringBuilder requests = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            requests.append("GET /size?n=").append(i % 7).append(" HTTP/1.1\r\nHost: a\r\n\r\n");
        }
        requests.append("GET /none HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n");
        String answers = exchange(requests.toString());
        List<String> lengths = answers.lines()
                .filter(line -> line.startsWith("Content-Length: "))
                .map(line -> line.substring(16))
                .toList();
        assertThat(lengths).hasSize(501);
        for (int i = 0; i < 500; i++) {
            assertThat(lengths.get(i)).isEqualTo(Integer.toString(i % 7));
        }
        assertThat(answers).contains("HTTP/1.1 404 Not Found").contains("Connection: close");
    }

    @ParameterizedTest
    @CsvSource({
        "GET /echo HTTP/1.1,400 Bad Request",
        "GET /echo HTTP/3.0,505 HTTP Version Not Supported",
        "nonsense,400 Bad Request",
    })
    void refusesABadRequestAndClosesTheConnection(String firstLine, String status) throws IOException {
        String answer = exchange(firstLine + "\r\n\r\nGET /echo HTTP/1.1\r\nHost: a\r\n\r\n");
        assertThat(answer).startsWith("HTTP/1.1 " + status).contains("\r\nConnection: close\r\n");
        assertThat(answer.split("HTTP/1.1 ", -1))
                .as("answers after the refusal")
                .hasSize(2);
    }

    @Test
    void refusesARequestThatIsLongerThanItsBuffer() throws IOException {
        assertThat(exchange("GET /" + "a".repeat(20_000))).startsWith("HTTP/1.1 414");
        assertThat(exchange("GET / HTTP/1.1\r\nX: " + "a".repeat(20_000))).startsWith("HTTP/1.1 431");
        assertThat(exchange("GET / HTTP/1.1\r\nHost: a\r\nContent-Length: 20000\r\n\r\n"))
                .startsWith("HTTP/1.1 413");
    }

    @Test
    void aHandlerThatFailsOrForgetsCostsItsOwnRequestOnly() throws IOException {
        String answers = exchange("""
                GET /silent HTTP/1.1
                Host: a

                GET /move?to=%0d%0aSet-Cookie:%20a=b HTTP/1.1
                Host: a

                GET /move?to=https://a.example/x HTTP/1.1
                Host: a

                GET /twice HTTP/1.0

                """.replace("\n", "\r\n"));
        assertThat(answers.lines().filter(line -> line.startsWith("HTTP/1.1 ")))
                .containsExactly(
                        "HTTP/1.1 500 Internal Server Error",
                        "HTTP/1.1 500 Internal Server Error",
                        "HTTP/1.1 302 Found",
                        "HTTP/1.1 200 OK");
        assertThat(answers).contains("Location: https://a.example/x").doesNotContain("Set-Cookie");
    }

    @Test
    void keepsAConnectionOfHttp10OpenOnlyIfAsked() throws IOException {
        String answers = exchange("GET /empty HTTP/1.0\r\nConnection: keep-alive\r\n\r\nGET /empty HTTP/1.0\r\n\r\n");
        assertThat(answers.lines().filter(line -> line.startsWith("Connection: ")))
                .containsExactly("Connection: keep-alive", "Connection: close");
    }

    @Test
    void stopsWithoutLosingAnAnswer() throws Exception {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            socket.getOutputStream().write("GET /size?n=5 HTTP/1.1\r\nHo".getBytes(UTF_8));
            TimeUnit.MILLISECONDS.sleep(100);
            CompletableFuture<Void> stopped = CompletableFuture.runAsync(() -> server.stop(Duration.ofSeconds(10)));
            TimeUnit.MILLISECONDS.sleep(100);
            socket.getOutputStream().write("st: a\r\n\r\n".getBytes(UTF_8));
            String answer = new String(socket.getInputStream().readAllBytes(), UTF_8);
            assertThat(answer).startsWith("HTTP/1.1 200").contains("Connection: close");
            stopped.get(5, TimeUnit.SECONDS);
        }
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.port() + path);
    }

    /** Sends everything at once and returns all that comes back until the server closes. */
    private String exchange(String text) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(text.getBytes(UTF_8));
            return new String(socket.getInputStream().readAllBytes(), UTF_8);
        }
    }
}
