package dev.tkachuk.adnet.loop;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Listens on one port and deals the connections to its worker loops in turn. */
public final class TcpServer implements AutoCloseable {

    private static final Logger LOG = System.getLogger(TcpServer.class.getName());

    private static final int BACKLOG = 4096;
    private static final int ACCEPTS_PER_ROUND = 64;
    private static final Duration ACCEPT_PAUSE = Duration.ofMillis(100);

    private final EventLoop acceptor;
    private final List<EventLoop> workers;
    private final TcpSettings settings;
    private final ConnectionHandler.Factory handlers;
    private final ServerSocketChannel listener;

    /** The connections of each worker. A set is only touched on its worker's thread. */
    private final Map<EventLoop, Set<TcpConnection>> connections = new HashMap<>();

    private final AtomicInteger open = new AtomicInteger();
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong refused = new AtomicLong();
    private int nextWorker;

    private TcpServer(
            EventLoop acceptor,
            List<EventLoop> workers,
            TcpSettings settings,
            ConnectionHandler.Factory handlers,
            ServerSocketChannel listener) {
        this.acceptor = acceptor;
        this.workers = List.copyOf(workers);
        this.settings = settings;
        this.handlers = handlers;
        this.listener = listener;
        for (EventLoop worker : workers) {
            connections.put(worker, new HashSet<>());
        }
    }

    /**
     * Starts to listen.
     *
     * @param acceptor takes new connections; can be one of the workers
     * @param workers serve the connections
     */
    public static TcpServer listen(
            InetSocketAddress address,
            EventLoop acceptor,
            List<EventLoop> workers,
            TcpSettings settings,
            ConnectionHandler.Factory handlers)
            throws IOException {
        if (workers.isEmpty()) {
            throw new IllegalArgumentException("a server needs at least one worker loop");
        }
        ServerSocketChannel listener = ServerSocketChannel.open();
        try {
            listener.configureBlocking(false);
            listener.setOption(StandardSocketOptions.SO_REUSEADDR, true);
            listener.bind(address, BACKLOG);
            TcpServer server = new TcpServer(acceptor, workers, settings, handlers, listener);
            CompletableFuture<SelectionKey> registered = new CompletableFuture<>();
            acceptor.execute(() -> {
                try {
                    registered.complete(acceptor.register(listener, SelectionKey.OP_ACCEPT, server::accept));
                } catch (IOException e) {
                    registered.completeExceptionally(e);
                }
            });
            await(registered, Duration.ofSeconds(10), "the acceptor loop to take the port");
            return server;
        } catch (IOException | RuntimeException e) {
            listener.close();
            throw e;
        }
    }

    public int port() {
        return listener.socket().getLocalPort();
    }

    public int openConnections() {
        return open.get();
    }

    public long acceptedConnections() {
        return accepted.get();
    }

    /** Connections that were closed at once because there were too many. */
    public long refusedConnections() {
        return refused.get();
    }

    private void accept(SelectionKey key) {
        for (int i = 0; i < ACCEPTS_PER_ROUND; i++) {
            SocketChannel channel;
            try {
                channel = listener.accept();
            } catch (IOException e) {
                pauseAccepting(key, e);
                return;
            }
            if (channel == null) {
                return;
            }
            accepted.incrementAndGet();
            if (open.incrementAndGet() > settings.maxConnections()) {
                refused.incrementAndGet();
                drop(channel);
                continue;
            }
            EventLoop worker = workers.get(nextWorker);
            nextWorker = (nextWorker + 1) % workers.size();
            try {
                worker.execute(() -> serve(worker, channel));
            } catch (RejectedExecutionException e) {
                LOG.log(Level.WARNING, "loop " + worker.name() + " takes no more connections", e);
                drop(channel);
            }
        }
    }

    /**
     * Usually the process has no file descriptors left. The connection stays in the queue of the system and the listener
     * stays ready, so without a pause the loop would try again for ever, as fast as it can.
     */
    private void pauseAccepting(SelectionKey key, IOException reason) {
        LOG.log(Level.WARNING, "cannot accept connections, the next attempt is in 100 ms: " + reason.getMessage());
        key.interestOps(0);
        acceptor.schedule(ACCEPT_PAUSE, () -> {
            if (key.isValid()) {
                key.interestOps(SelectionKey.OP_ACCEPT);
            }
        });
    }

    private void serve(EventLoop worker, SocketChannel channel) {
        Set<TcpConnection> mine = connectionsOf(worker);
        try {
            channel.configureBlocking(false);
            // Answers are complete when they are written; waiting for more to send only delays them.
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            mine.add(new TcpConnection(worker, channel, settings, handlers, gone -> {
                mine.remove(gone);
                open.decrementAndGet();
            }));
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.DEBUG, "a connection was gone before it could be served", e);
            drop(channel);
        }
    }

    private void drop(SocketChannel channel) {
        open.decrementAndGet();
        try {
            channel.close();
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "closing a connection failed", e);
        }
    }

    private Set<TcpConnection> connectionsOf(EventLoop worker) {
        Set<TcpConnection> mine = connections.get(worker);
        if (mine == null) {
            throw new IllegalStateException(worker.name() + " is not a worker of this server");
        }
        return mine;
    }

    /**
     * Takes no more connections, closes the idle ones, and gives the others until {@code grace} has passed to get the
     * answers they are waiting for. The loops go on running.
     */
    public void stop(Duration grace) {
        onLoop(acceptor, () -> {
            try {
                listener.close();
            } catch (IOException e) {
                LOG.log(Level.WARNING, "closing the port failed", e);
            }
        });
        onEveryConnection(TcpConnection::finishWhenIdle);
        long deadline = System.nanoTime() + grace.toNanos();
        while (open.get() > 0 && System.nanoTime() - deadline < 0) {
            try {
                TimeUnit.MILLISECONDS.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        onEveryConnection(connection -> connection.close(new IOException("the server has stopped")));
    }

    @Override
    public void close() {
        stop(Duration.ZERO);
    }

    private void onEveryConnection(Consumer<TcpConnection> action) {
        for (EventLoop worker : workers) {
            onLoop(worker, () -> new ArrayList<>(connectionsOf(worker)).forEach(action));
        }
    }

    private static void onLoop(EventLoop loop, Runnable action) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        try {
            loop.execute(() -> {
                action.run();
                done.complete(null);
            });
            await(done, Duration.ofSeconds(5), "loop " + loop.name());
        } catch (RejectedExecutionException e) {
            LOG.log(Level.DEBUG, "loop " + loop.name() + " had stopped before its server", e);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "a loop did not answer while its server was stopping", e);
        }
    }

    private static <T> void await(CompletableFuture<T> future, Duration timeout, String what) throws IOException {
        try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw new IOException("failed while waiting for " + what, e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("waited " + timeout + " in vain for " + what, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for " + what, e);
        }
    }
}
