package dev.tkachuk.adnet.loop;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The protocol of these tests: a message is one line. The answer to {@code echo x} is {@code x}, to {@code big n} a line
 * of n bytes, to {@code who} the name of the loop, and {@code bye} ends the connection.
 */
@Timeout(60)
class TcpServerTest {

    private static final TcpSettings SETTINGS =
            new TcpSettings(100, 1024, 64 << 10, Duration.ofMillis(300), Duration.ofSeconds(5), Duration.ofMillis(500));

    private final List<EventLoop> loops = List.of(EventLoop.start("loop-0"), EventLoop.start("loop-1"));
    private final ConcurrentLinkedQueue<String> closeReasons = new ConcurrentLinkedQueue<>();
    private final AtomicLong answered = new AtomicLong();
    private @Nullable TcpServer server;

    @AfterEach
    void everyBufferHasComeBack() throws Exception {
        if (server != null) {
            server.stop(Duration.ZERO);
            assertThat(server.openConnections()).isZero();
        }
        for (EventLoop loop : loops) {
            CompletableFuture<Integer> lent = new CompletableFuture<>();
            loop.execute(() -> lent.complete(loop.buffers().lent()));
            assertThat(lent.get(5, TimeUnit.SECONDS))
                    .as("buffers still lent by %s", loop.name())
                    .isZero();
            assertThat(loop.stats().failedTasks()).isZero();
            loop.close();
        }
    }

    @Test
    void answersMessagesHoweverTheyAreCut() throws Exception {
        try (Client client = connect(SETTINGS)) {
            client.send("echo hello\n");
            assertThat(client.line()).isEqualTo("hello");
            client.send("ec");
            TimeUnit.MILLISECONDS.sleep(30);
            client.send("ho in ");
            TimeUnit.MILLISECONDS.sleep(30);
            client.send("pieces\necho and\necho together\n");
            assertThat(client.line()).isEqualTo("in pieces");
            assertThat(client.line()).isEqualTo("and");
            assertThat(client.line()).isEqualTo("together");
        }
    }

    @Test
    void dealsConnectionsToItsLoopsInTurn() throws Exception {
        Set<String> names = ConcurrentHashMap.newKeySet();
        List<Client> clients = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Client client = i == 0 ? connect(SETTINGS) : connect();
            clients.add(client);
            client.send("who\n");
            names.add(client.line());
        }
        assertThat(names).containsExactlyInAnyOrder("loop-0", "loop-1");
        for (Client client : clients) {
            client.close();
        }
        waitUntil(() -> openConnections() == 0);
    }

    @Test
    void sendsAnAnswerThatIsLargerThanAllSocketBuffers() throws Exception {
        try (Client client = connect(SETTINGS)) {
            for (int i = 0; i < 20; i++) {
                client.send("big 1000000\n");
                assertThat(client.line()).hasSize(1_000_000);
            }
        }
    }

    /**
     * 30,000 messages of a client that does not read, with 10,000 bytes for each answer: 300 MB. The server has to stop
     * taking messages instead of keeping the answers, and to go on where it stopped as soon as the client reads.
     */
    @Test
    void stopsReadingFromAClientThatDoesNotTakeItsAnswers() throws Exception {
        TcpSettings patient = new TcpSettings(
                100, 1024, 64 << 10, Duration.ofSeconds(20), Duration.ofSeconds(20), Duration.ofSeconds(20));
        try (Client client = connect(patient)) {
            int messages = 30_000;
            CompletableFuture<Void> sender = CompletableFuture.runAsync(() -> {
                byte[] block = "big 10000\n".repeat(100).getBytes(US_ASCII);
                for (int i = 0; i < messages / 100; i++) {
                    client.send(block);
                }
            });
            long before;
            do {
                before = answered.get();
                TimeUnit.MILLISECONDS.sleep(200);
            } while (before == 0 || answered.get() > before);
            assertThat(answered.get())
                    .as("answers made for a client that reads nothing")
                    .isLessThan(messages / 4);

            assertThat(client.skip(messages * 10_001L)).isEqualTo(messages * 10_001L);
            sender.get(10, TimeUnit.SECONDS);
            assertThat(answered.get()).isEqualTo(messages);
        }
    }

    /** The same flood, but the client reads: the server must not wait for an event that never comes. */
    @Test
    void doesNotStallWhenTheClientKeepsUp() throws Exception {
        TcpSettings narrow =
                new TcpSettings(100, 1024, 100, Duration.ofSeconds(20), Duration.ofSeconds(20), Duration.ofSeconds(20));
        try (Client client = connect(narrow)) {
            client.send("echo 0123456789012345678901234567890123456789\n".repeat(20));
            for (int i = 0; i < 20; i++) {
                assertThat(client.line()).hasSize(40);
            }
        }
    }

    @Test
    void closesAConnectionWhoseMessageNeverEnds() throws Exception {
        try (Client client = connect(SETTINGS)) {
            for (int i = 0; i < 100 && !client.isClosedByServer(1); i++) {
                client.sendQuietly("x");
                TimeUnit.MILLISECONDS.sleep(20);
            }
            waitUntil(() -> !closeReasons.isEmpty());
            assertThat(closeReasons).containsExactly("a message took too long");
        }
    }

    @Test
    void closesAConnectionWhoseMessageIsTooLong() throws Exception {
        try (Client client = connect(SETTINGS)) {
            client.send("x".repeat(1024));
            waitUntil(() -> !closeReasons.isEmpty());
            assertThat(closeReasons).containsExactly("a message is longer than 1024 bytes");
        }
    }

    @Test
    void givesUpAClientThatTakesNothing() throws Exception {
        try (Client client = connect(SETTINGS)) {
            for (int i = 0; i < 30; i++) {
                client.send("big 1000000\n");
            }
            waitUntil(() -> !closeReasons.isEmpty());
            assertThat(closeReasons).containsExactly("the client reads nothing");
        }
    }

    @Test
    void closesAnIdleConnectionWithoutAFuss() throws Exception {
        TcpSettings impatient = new TcpSettings(
                100, 1024, 64 << 10, Duration.ofSeconds(5), Duration.ofMillis(100), Duration.ofSeconds(5));
        try (Client client = connect(impatient)) {
            client.send("echo a\n");
            assertThat(client.line()).isEqualTo("a");
            assertThat(client.isClosedByServer(2_000)).isTrue();
            waitUntil(() -> !closeReasons.isEmpty());
            assertThat(closeReasons).containsExactly("normal");
        }
    }

    /** The last answer has to arrive even if the client went on sending: a plain close would destroy it with a reset. */
    @Test
    void theLastAnswerArrivesAlthoughTheClientIsStillSending() throws Exception {
        for (int i = 0; i < 50; i++) {
            try (Client client = connect(SETTINGS)) {
                client.send("big 100000\nbye\n" + "echo ignored\n".repeat(50));
                client.sendQuietly("echo ignored\n".repeat(1000));
                assertThat(client.line()).hasSize(100_000);
                assertThat(client.line()).isEqualTo("bye");
                assertThat(client.line()).isNull();
            }
        }
    }

    @Test
    void answersAClientThatHasClosedItsSide() throws Exception {
        try (Client client = connect(SETTINGS)) {
            client.send("big 1000000\n");
            client.socket.shutdownOutput();
            assertThat(client.line()).hasSize(1_000_000);
            assertThat(client.line()).isNull();
        }
    }

    @Test
    void survivesAClientThatDisappears() throws Exception {
        try (Client gone = connect(SETTINGS)) {
            gone.send("big 1000000\n".repeat(10));
            gone.socket.setSoLinger(true, 0);
        }
        waitUntil(() -> !closeReasons.isEmpty());
        assertThat(openConnections()).isZero();
        try (Client next = connect()) {
            next.send("echo fine\n");
            assertThat(next.line()).isEqualTo("fine");
        }
    }

    @Test
    void refusesMoreConnectionsThanAllowed() throws Exception {
        TcpSettings two =
                new TcpSettings(2, 1024, 64 << 10, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5));
        try (Client first = connect(two);
                Client second = connect()) {
            first.send("echo 1\n");
            second.send("echo 2\n");
            assertThat(first.line()).isEqualTo("1");
            assertThat(second.line()).isEqualTo("2");
            try (Client third = connect()) {
                assertThat(third.isClosedByServer(2_000)).isTrue();
            }
            assertThat(server().refusedConnections()).isEqualTo(1);
            first.close();
            waitUntil(() -> openConnections() == 1);
            try (Client fourth = connect()) {
                fourth.send("echo 4\n");
                assertThat(fourth.line()).isEqualTo("4");
            }
        }
        assertThat(server().acceptedConnections()).isEqualTo(4);
    }

    @Test
    void stopsWithoutCuttingAnAnswerInTwo() throws Exception {
        try (Client idle = connect(SETTINGS);
                Client busy = connect()) {
            idle.send("echo a\n");
            assertThat(idle.line()).isEqualTo("a");
            busy.send("big 1000000\n".repeat(8));
            waitUntil(() -> answered.get() > 1);

            CompletableFuture<Void> stopped = CompletableFuture.runAsync(() -> server().stop(Duration.ofSeconds(10)));
            assertThat(idle.isClosedByServer(2_000)).isTrue();
            long received = busy.skip(Long.MAX_VALUE);
            assertThat(received % 1_000_001).as("the last answer is complete").isZero();
            assertThat(received).isPositive();
            stopped.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> connect().close()).isInstanceOf(IOException.class);
        }
    }

    @Test
    void saysWhyItCannotListen() throws Exception {
        connect(SETTINGS).close();
        InetSocketAddress taken = new InetSocketAddress(InetAddress.getLoopbackAddress(), server().port());
        assertThatThrownBy(() -> TcpServer.listen(taken, loops.get(0), loops, SETTINGS, LineHandler::new))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("in use");
        assertThatThrownBy(() -> TcpServer.listen(taken, loops.get(0), List.of(), SETTINGS, LineHandler::new))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesSettingsThatCannotWork() {
        Duration second = Duration.ofSeconds(1);
        assertThatThrownBy(() -> new TcpSettings(0, 1, 1, second, second, second))
                .hasMessage("maxConnections must be positive, not 0");
        assertThatThrownBy(() -> new TcpSettings(1, 1, 1, second, Duration.ZERO, second))
                .hasMessage("idleTimeout must be positive, not 0");
        assertThatThrownBy(() -> new TcpSettings(1, 2 << 20, 1, second, second, second))
                .hasMessageContaining("at most 1 MiB");
        assertThat(TcpSettings.defaults().messageBytes()).isEqualTo(16_384);
    }

    private final class LineHandler implements ConnectionHandler {

        private final TcpConnection connection;

        LineHandler(TcpConnection connection) {
            this.connection = connection;
        }

        @Override
        public void onData(ByteBuffer input) {
            while (!connection.isCongested()) {
                int end = input.position();
                while (end < input.limit() && input.get(end) != '\n') {
                    end++;
                }
                if (end == input.limit()) {
                    return;
                }
                byte[] line = new byte[end - input.position()];
                input.get(line).get();
                String message = new String(line, US_ASCII);
                answer(message);
                answered.incrementAndGet();
                if (message.equals("bye")) {
                    connection.finish();
                    return;
                }
            }
        }

        private void answer(String message) {
            byte[] body;
            if (message.startsWith("echo ")) {
                body = message.substring(5).getBytes(US_ASCII);
            } else if (message.startsWith("big ")) {
                body = new byte[Integer.parseInt(message.substring(4))];
                Arrays.fill(body, (byte) 'b');
            } else if (message.equals("who")) {
                body = connection.loop().name().getBytes(US_ASCII);
            } else {
                body = message.getBytes(US_ASCII);
            }
            connection.output(body.length + 1).put(body).put((byte) '\n');
        }

        @Override
        public void onClosed(@Nullable IOException reason) {
            closeReasons.add(reason == null ? "normal" : String.valueOf(reason.getMessage()));
        }
    }

    private TcpServer server() {
        if (server == null) {
            throw new IllegalStateException("no server yet");
        }
        return server;
    }

    private int openConnections() {
        return server().openConnections();
    }

    private Client connect(TcpSettings settings) throws IOException {
        server = TcpServer.listen(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                loops.get(0),
                loops,
                settings,
                LineHandler::new);
        return connect();
    }

    private Client connect() throws IOException {
        return new Client(new Socket(InetAddress.getLoopbackAddress(), server().port()));
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("waited 10 s in vain").isNegative();
            TimeUnit.MILLISECONDS.sleep(2);
        }
    }

    private static final class Client implements AutoCloseable {

        final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        Client(Socket socket) throws IOException {
            this.socket = socket;
            socket.setSoTimeout(10_000);
            this.in = new java.io.BufferedInputStream(socket.getInputStream(), 1 << 16);
            this.out = socket.getOutputStream();
        }

        void send(String text) {
            send(text.getBytes(US_ASCII));
        }

        void send(byte[] bytes) {
            try {
                out.write(bytes);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        /** For a client that may already have been closed. */
        void sendQuietly(String text) {
            try {
                out.write(text.getBytes(US_ASCII));
            } catch (IOException e) {
                assertThat(e).isInstanceOf(SocketException.class);
            }
        }

        /** The next line, or null at the end of the connection. */
        @Nullable String line() throws IOException {
            java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();
            for (int next = in.read(); next != '\n'; next = in.read()) {
                if (next < 0) {
                    assertThat(line.size()).as("a line that was cut").isZero();
                    return null;
                }
                line.write(next);
            }
            return line.toString(US_ASCII);
        }

        /** Reads up to {@code count} bytes and says how many there were. */
        long skip(long count) throws IOException {
            byte[] buffer = new byte[1 << 16];
            long total = 0;
            while (total < count) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, count - total));
                if (read < 0) {
                    break;
                }
                total += read;
            }
            return total;
        }

        boolean isClosedByServer(int waitMillis) throws IOException {
            socket.setSoTimeout(waitMillis);
            try {
                return in.read() < 0;
            } catch (SocketTimeoutException e) {
                return false;
            } catch (SocketException e) {
                return true;
            } finally {
                if (!socket.isClosed()) {
                    socket.setSoTimeout(10_000);
                }
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
