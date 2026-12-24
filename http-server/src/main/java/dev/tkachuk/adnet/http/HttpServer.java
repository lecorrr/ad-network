package dev.tkachuk.adnet.http;

import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpServer;
import dev.tkachuk.adnet.loop.TcpSettings;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/** An HTTP server on one port, spread over worker loops. */
public final class HttpServer implements AutoCloseable {

    /** What the connections of one loop have in common. */
    private record PerLoop(HttpHandler handler, HttpResponse response) {}

    private final TcpServer server;

    private HttpServer(TcpServer server) {
        this.server = server;
    }

    /**
     * Starts to answer requests.
     *
     * @param clockMillis the time of day, for the Date header
     * @param handlers makes the handler of each worker
     */
    public static HttpServer start(
            InetSocketAddress address,
            EventLoop acceptor,
            List<EventLoop> workers,
            TcpSettings settings,
            LongSupplier clockMillis,
            HttpHandler.Factory handlers)
            throws IOException {
        Map<EventLoop, PerLoop> perLoop = new HashMap<>();
        for (EventLoop worker : workers) {
            perLoop.put(worker, new PerLoop(handlers.create(worker), new HttpResponse(clockMillis)));
        }
        return new HttpServer(TcpServer.listen(address, acceptor, workers, settings, connection -> {
            PerLoop shared = perLoop.get(connection.loop());
            if (shared == null) {
                throw new IllegalStateException(connection.loop().name() + " is not a worker of this server");
            }
            return new HttpConnection(connection, shared.handler(), shared.response());
        }));
    }

    public int port() {
        return server.port();
    }

    public TcpServer connections() {
        return server;
    }

    /** Takes no new connections and lets the requests that are being answered finish. */
    public void stop(Duration grace) {
        server.stop(grace);
    }

    @Override
    public void close() {
        server.close();
    }
}
