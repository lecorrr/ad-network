package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.ByteBuffer;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class RequestParserTest {

    private static final int CAPACITY = 1024;

    private static final String FULL = """
            POST /v1/ad?slot=12&kw=a%20b,c&empty=&flag HTTP/1.1
            Host: ads.example
            Content-Length: 5
            X-Country: \t UA \t
            Cookie: uid=0011223344556677; theme=dark
            CONNECTION: Keep-Alive , upgrade

            hello""".replace("\n", "\r\n");

    private final RequestParser parser = new RequestParser();
    private final HttpRequest request = new HttpRequest(parser);
    private final TextView view = new TextView();

    @Test
    void findsEveryPartOfARequest() throws BadRequestException {
        assertThat(parser.parse(buffer(FULL))).isTrue();
        assertThatItIsTheFullRequest();
    }

    /** Whatever the network does to it: every cut in two, and byte by byte. */
    @Test
    void doesNotCareHowARequestIsCut() throws BadRequestException {
        for (int cut = 1; cut < FULL.length(); cut++) {
            parser.reset();
            assertThat(parser.parse(buffer(FULL.substring(0, cut))))
                    .as("cut at %d", cut)
                    .isFalse();
            assertThat(parser.parse(buffer(FULL))).as("cut at %d", cut).isTrue();
            assertThatItIsTheFullRequest();
        }
        parser.reset();
        for (int length = 1; length < FULL.length(); length++) {
            assertThat(parser.parse(buffer(FULL.substring(0, length)))).isFalse();
        }
        assertThat(parser.parse(buffer(FULL))).isTrue();
        assertThatItIsTheFullRequest();
    }

    @Test
    void readsARequestThatBeginsInTheMiddleOfTheBufferAndMovesToItsFront() throws BadRequestException {
        ByteBuffer buffer = buffer("#".repeat(100) + FULL.substring(0, 90));
        buffer.position(100);
        assertThat(parser.parse(buffer)).isFalse();
        buffer.compact().put(FULL.substring(90).getBytes(ISO_8859_1)).flip();
        assertThat(parser.parse(buffer)).isTrue();
        assertThatItIsTheFullRequest();
    }

    @Test
    void doesNotTakeTheNextRequestForAPartOfThisOne() throws BadRequestException {
        ByteBuffer buffer = buffer(FULL + "GET /next HTTP/1.1\r\nHost: b\r\n\r\n");
        assertThat(parser.parse(buffer)).isTrue();
        assertThat(parser.length()).isEqualTo(FULL.length());
        buffer.position(parser.length());
        parser.reset();
        assertThat(parser.parse(buffer)).isTrue();
        assertThat(request.isPath("/next")).isTrue();
        assertThat(request.body().remaining()).isZero();
        assertThat(request.header("cookie", view)).isFalse();
    }

    private void assertThatItIsTheFullRequest() {
        assertThat(request.method()).isEqualTo(HttpMethod.POST);
        assertThat(request.isPath("/v1/ad")).isTrue();
        assertThat(request.isPath("/v1/a")).isFalse();
        assertThat(request.path()).isEqualTo("/v1/ad");
        assertThat(parameter("slot")).isEqualTo("12");
        assertThat(parameter("kw")).isEqualTo("a%20b,c");
        assertThat(parameter("empty")).isEmpty();
        assertThat(parameter("flag")).isEmpty();
        assertThat(request.parameter("lot", view)).isFalse();
        assertThat(header("x-country")).isEqualTo("UA");
        assertThat(header("cookie")).isEqualTo("uid=0011223344556677; theme=dark");
        assertThat(request.header("accept", view)).isFalse();
        assertThat(ISO_8859_1.decode(request.body()).toString()).isEqualTo("hello");
        assertThat(parser.keepsAlive()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "GET / HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n",
                "GET / HTTP/1.1\r\nHost: a\r\nConnection: x, CLOSE\r\n\r\n",
                "GET / HTTP/1.0\r\n\r\n",
            })
    void knowsWhenItIsTheLastRequest(String text) throws BadRequestException {
        assertThat(parser.parse(buffer(text))).isTrue();
        assertThat(parser.keepsAlive()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "GET / HTTP/1.1\r\nHost: a\r\n\r\n",
                "\r\nGET / HTTP/1.1\r\nHost:\r\n\r\n",
                "GET / HTTP/1.0\r\nConnection: keep-alive\r\n\r\n",
                "PURGE /x HTTP/1.1\r\nhOST: a\r\nConnection: closed\r\n\r\n",
                "OPTIONS * HTTP/1.1\r\nHost: a\r\n\r\n",
                "GET /?q=? HTTP/1.1\r\nHost: a\r\nX: \u00e9\r\n\r\n",
            })
    void acceptsUnusualButValidRequests(String text) throws BadRequestException {
        assertThat(parser.parse(buffer(text))).isTrue();
        assertThat(parser.keepsAlive()).isTrue();
    }

    static Stream<Arguments> refused() {
        String host = "Host: a\r\n";
        return Stream.of(
                // Two readings of where the request ends: request smuggling.
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length: 5\r\nContent-Length: 6\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length: 5\r\nContent-Length: 5\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length: 5, 5\r\n\r\n"),
                Arguments.of(
                        400, "POST / HTTP/1.1\r\n" + host + "Content-Length: 5\r\nTransfer-Encoding: chunked\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length : 5\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length: +5\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length: -5\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length: 0x5\r\n\r\n"),
                Arguments.of(400, "POST / HTTP/1.1\r\n" + host + "Content-Length:\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\n" + host + "X: a\r\n b\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\n" + host + "X: a\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\nHost: a\n\n"),
                Arguments.of(501, "POST / HTTP/1.1\r\n" + host + "Transfer-Encoding: chunked\r\n\r\n"),
                Arguments.of(413, "POST / HTTP/1.1\r\n" + host + "Content-Length: 1000\r\n\r\n"),
                Arguments.of(413, "POST / HTTP/1.1\r\n" + host + "Content-Length: 99999999999999999999\r\n\r\n"),
                // Not HTTP/1.1.
                Arguments.of(400, "GET / HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\n" + host + host + "\r\n"),
                Arguments.of(400, "GET /\r\n\r\n"),
                Arguments.of(400, "GET  / HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1 \r\n\r\n"),
                Arguments.of(400, "GET / http/1.1\r\n\r\n"),
                Arguments.of(400, " GET / HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET\r\n\r\n"),
                Arguments.of(400, "G(T / HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET http://a/ HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET * HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET /a#b HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET /\u00e9 HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "GET /\0 HTTP/1.1\r\n\r\n"),
                Arguments.of(400, "\r\n\r\nGET / HTTP/1.1\r\n\r\n"),
                Arguments.of(505, "GET / HTTP/2.0\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\n: a\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\nHost\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\n" + host + "X: a\0b\r\n\r\n"),
                Arguments.of(400, "GET / HTTP/1.1\r\n" + host + "X: a\rb\r\n\r\n"),
                Arguments.of(417, "POST / HTTP/1.1\r\n" + host + "Expect: 100-continue\r\n\r\n"),
                Arguments.of(431, "GET / HTTP/1.1\r\n" + host + "X:1\r\n".repeat(64) + "\r\n"));
    }

    @ParameterizedTest
    @MethodSource("refused")
    void refusesWhatIsWrongOrCanBeReadInTwoWays(int status, String text) {
        BadRequestException refusal = catchThrowableOfType(BadRequestException.class, () -> parser.parse(buffer(text)));
        assertThat(refusal).isNotNull();
        assertThat(refusal.status().code()).isEqualTo(status);
        assertThat(refusal).hasMessageMatching("[a-zA-Z0-9 ,./-]+");
    }

    @Test
    void saysWhichPartWasTooLong() throws BadRequestException {
        assertThat(parser.parse(buffer("GET /aaaaaa"))).isFalse();
        assertThat(parser.tooLong().status()).isEqualTo(HttpStatus.URI_TOO_LONG);
        assertThat(parser.parse(buffer("GET /aaaaaa HTTP/1.1\r\nX: "))).isFalse();
        assertThat(parser.tooLong().status()).isEqualTo(HttpStatus.HEADERS_TOO_LARGE);
    }

    /**
     * Damaged requests, 200,000 of them. Whatever comes in, the parser says yes, no or "not yet", never fails in another
     * way, and never claims a request that is longer than what was sent.
     */
    @Test
    void neverFailsInAnyOtherWayOnDamagedRequests() {
        Random random = new Random(20261223);
        int complete = 0;
        int refused = 0;
        for (int i = 0; i < 200_000; i++) {
            byte[] bytes = FULL.getBytes(ISO_8859_1);
            int changes = 1 + random.nextInt(4);
            for (int change = 0; change < changes; change++) {
                byte[] interesting = {'\r', '\n', ' ', ':', '0', '9', ',', '?', '&', '=', '\0', (byte) 0xff, 'c', '\t'};
                int place = random.nextInt(bytes.length);
                if (random.nextInt(4) == 0) {
                    byte[] shorter = new byte[bytes.length - 1];
                    System.arraycopy(bytes, 0, shorter, 0, place);
                    System.arraycopy(bytes, place + 1, shorter, place, bytes.length - place - 1);
                    bytes = shorter;
                } else {
                    bytes[place] = interesting[random.nextInt(interesting.length)];
                }
            }
            ByteBuffer buffer = buffer(new String(bytes, ISO_8859_1));
            parser.reset();
            try {
                if (parser.parse(buffer)) {
                    complete++;
                    assertThat(parser.length()).isLessThanOrEqualTo(bytes.length);
                    assertThat(request.body().remaining()).isEqualTo(parser.bodyLength());
                    request.parameter("kw", view);
                    request.header("cookie", view);
                }
            } catch (BadRequestException e) {
                refused++;
            }
            assertThat(buffer.position()).isZero();
        }
        assertThat(complete).isGreaterThan(20_000);
        assertThat(refused).isGreaterThan(20_000);
    }

    private String parameter(String name) {
        assertThat(request.parameter(name, view)).as("parameter %s", name).isTrue();
        return view.toString();
    }

    private String header(String name) {
        assertThat(request.header(name, view)).as("header %s", name).isTrue();
        return view.toString();
    }

    private static ByteBuffer buffer(String text) {
        return ByteBuffer.allocateDirect(CAPACITY)
                .put(text.getBytes(ISO_8859_1))
                .flip();
    }
}
