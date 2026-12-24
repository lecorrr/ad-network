package dev.tkachuk.adnet.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.http.ContentType;
import dev.tkachuk.adnet.http.HttpRequest;
import dev.tkachuk.adnet.http.HttpResponse;
import dev.tkachuk.adnet.http.HttpServer;
import dev.tkachuk.adnet.http.HttpStatus;
import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpSettings;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Tells the operator whether the program is well and what it has counted. It has a port of its own, which no visitor
 * should reach.
 */
public final class AdminServer implements AutoCloseable {

    private final Supplier<List<String>> deaths;
    private final BooleanSupplier ready;
    private final Supplier<String> metrics;
    private final HttpServer server;

    /**
     * Starts to answer.
     *
     * @param loop shares its thread with this
     * @param deaths the names of the threads that have died; the program needs all of them
     * @param ready whether the program does its work, or is still getting there
     */
    public AdminServer(
            InetSocketAddress address,
            EventLoop loop,
            Supplier<List<String>> deaths,
            BooleanSupplier ready,
            Supplier<String> metrics)
            throws IOException {
        this.deaths = deaths;
        this.ready = ready;
        this.metrics = metrics;
        this.server = HttpServer.start(
                address,
                loop,
                List.of(loop),
                TcpSettings.defaults(),
                System::currentTimeMillis,
                worker -> this::handle);
    }

    public int port() {
        return server.port();
    }

    private void handle(HttpRequest request, HttpResponse response) {
        if (request.isPath("/health/live")) {
            List<String> dead = deaths.get();
            answer(response, dead.isEmpty(), dead.isEmpty() ? "alive" : "dead: " + String.join(", ", dead));
        } else if (request.isPath("/health/ready")) {
            boolean isReady = ready.getAsBoolean();
            answer(response, isReady, isReady ? "ready" : "not ready");
        } else if (request.isPath("/metrics")) {
            response.send(
                    HttpStatus.OK,
                    ContentType.METRICS,
                    ByteBuffer.wrap(metrics.get().getBytes(UTF_8)));
        } else {
            response.send(HttpStatus.NOT_FOUND);
        }
    }

    private static void answer(HttpResponse response, boolean good, String text) {
        HttpStatus status = good ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        response.send(status, ContentType.TEXT, ByteBuffer.wrap((text + "\n").getBytes(UTF_8)));
    }

    @Override
    public void close() {
        server.close();
    }
}
