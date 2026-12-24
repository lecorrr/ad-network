package dev.tkachuk.adnet.loop;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * One client. Belongs to one loop and is only touched on its thread.
 *
 * <p>A connection that waits for its next message holds no buffer, so thousands of idle clients cost little.
 */
public final class TcpConnection {

    private static final Logger LOG = System.getLogger(TcpConnection.class.getName());

    private static final int OUTPUT_BYTES = 16 << 10;

    /** After its last answer a connection still reads for a moment; see {@link #finishOutput}. */
    private static final long DISCARD_NANOS = Duration.ofSeconds(1).toNanos();

    private final EventLoop loop;
    private final SocketChannel channel;
    private final TcpSettings settings;
    private final Consumer<TcpConnection> onGone;
    private final SelectionKey key;
    private final ConnectionHandler handler;

    private @Nullable ByteBuffer input;
    private final Deque<ByteBuffer> unsent = new ArrayDeque<>();
    private @Nullable ByteBuffer filling;
    private long unsentBytes;

    private enum State {
        OPEN,
        /** Sends what is left, reads nothing more. */
        FINISHING,
        /** Everything is sent. Reads until the client closes its side, and throws it away. */
        DISCARDING,
        CLOSED
    }

    private State state = State.OPEN;
    private boolean finishWhenIdle;
    private boolean congested;
    private boolean delivering;

    /** Since when the current state lasts: idle, a message half there, or unsent bytes that do not move. */
    private long sinceNanos;

    private Timer watchdog;
    private long watchdogNanos;

    TcpConnection(
            EventLoop loop,
            SocketChannel channel,
            TcpSettings settings,
            ConnectionHandler.Factory handlers,
            Consumer<TcpConnection> onGone)
            throws IOException {
        this.loop = loop;
        this.channel = channel;
        this.settings = settings;
        this.onGone = onGone;
        this.key = loop.register(channel, SelectionKey.OP_READ, ready -> onReady());
        this.handler = handlers.create(this);
        this.sinceNanos = loop.nowNanos();
        this.watchdogNanos = deadlineNanos();
        this.watchdog = loop.scheduleAt(watchdogNanos, this::onWatchdog);
    }

    public EventLoop loop() {
        return loop;
    }

    public SocketAddress remoteAddress() {
        return Objects.requireNonNull(channel.socket().getRemoteSocketAddress(), "a server's connection has a peer");
    }

    /**
     * A buffer with room for at least {@code atLeast} bytes of an answer. What is put there is sent when the handler
     * returns, so several short answers leave in one system call.
     */
    public ByteBuffer output(int atLeast) {
        ByteBuffer current = filling;
        if (current != null && current.remaining() >= atLeast) {
            return current;
        }
        queueFilling();
        ByteBuffer fresh = loop.buffers().take(Math.max(atLeast, OUTPUT_BYTES));
        filling = fresh;
        return fresh;
    }

    /** True while the client is slower than its answers. The handler takes no further message then. */
    public boolean isCongested() {
        return unsentBytes + (filling == null ? 0 : filling.position()) > settings.unsentBytes();
    }

    /** True when the server is going away: the current answer should tell the client that it is the last. */
    public boolean isFinishing() {
        return finishWhenIdle || state != State.OPEN;
    }

    /** Sends what has been written so far, then closes. Nothing more is read. */
    public void finish() {
        if (state == State.OPEN) {
            state = State.FINISHING;
            if (!delivering) {
                flush();
            }
        }
    }

    /** Closes now if the client is waiting for nothing, otherwise after the answer to its message. */
    void finishWhenIdle() {
        finishWhenIdle = true;
        if (state == State.OPEN && input == null && unsentBytes == 0) {
            close(null);
        }
    }

    /** Closes at once. What was not sent is lost. */
    public void close(@Nullable IOException reason) {
        if (state == State.CLOSED) {
            return;
        }
        state = State.CLOSED;
        watchdog.cancel();
        key.cancel();
        try {
            channel.close();
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "closing a connection failed", e);
        }
        BufferPool buffers = loop.buffers();
        if (!delivering) {
            giveBackInput();
        }
        if (filling != null) {
            buffers.giveBack(filling);
            filling = null;
        }
        unsent.forEach(buffers::giveBack);
        unsent.clear();
        unsentBytes = 0;
        onGone.accept(this);
        handler.onClosed(reason);
    }

    private void onReady() {
        try {
            if (key.isReadable()) {
                read();
            }
            if (state != State.CLOSED && key.isWritable()) {
                write();
                resumeAfterCongestion();
            }
            if (state != State.CLOSED) {
                updateInterest();
                watch();
            }
        } catch (IOException e) {
            close(e);
        } catch (RuntimeException e) {
            LOG.log(Level.ERROR, "the handler of a connection failed", e);
            close(new IOException("the handler failed", e));
        }
    }

    private void read() throws IOException {
        ByteBuffer buffer = input;
        if (buffer == null) {
            buffer = loop.buffers().take(settings.messageBytes());
            input = buffer;
            sinceNanos = loop.nowNanos();
        }
        int count = channel.read(buffer);
        if (count < 0) {
            onEndOfInput();
        } else if (state == State.DISCARDING) {
            buffer.clear();
        } else if (count > 0 && state == State.OPEN) {
            deliver();
        } else if (buffer.position() == 0) {
            giveBackInput();
        }
    }

    /** The client sends nothing more. It may still be reading, so it gets the answers it has asked for. */
    private void onEndOfInput() {
        if (state == State.DISCARDING || unsentBytes == 0) {
            close(null);
            return;
        }
        state = State.FINISHING;
        giveBackInput();
    }

    /** Offers the input to the handler until it has taken all it can. */
    private void deliver() throws IOException {
        while (input != null) {
            ByteBuffer buffer = input;
            buffer.flip();
            int offered = buffer.remaining();
            delivering = true;
            try {
                handler.onData(buffer);
            } finally {
                delivering = false;
            }
            if (state != State.OPEN) {
                giveBackInput();
                if (state != State.CLOSED) {
                    flush();
                }
                return;
            }
            boolean tookSomething = buffer.remaining() < offered;
            boolean stoppedByCongestion = isCongested();
            if (buffer.hasRemaining()) {
                buffer.compact();
                if (tookSomething) {
                    sinceNanos = loop.nowNanos();
                }
            } else {
                giveBackInput();
                sinceNanos = loop.nowNanos();
            }
            flush();
            if (state == State.CLOSED) {
                return;
            }
            if (input != null && !input.hasRemaining() && !stoppedByCongestion) {
                throw new IOException("a message is longer than " + settings.messageBytes() + " bytes");
            }
            // The socket took everything at once: no event will come to say so, the rest has to be offered here.
            if (!stoppedByCongestion || isCongested()) {
                break;
            }
        }
        if (finishWhenIdle && input == null) {
            finish();
        }
    }

    private void resumeAfterCongestion() throws IOException {
        if (congested && unsentBytes <= settings.unsentBytes() / 2) {
            congested = false;
            if (state == State.OPEN) {
                deliver();
            }
        }
    }

    private void flush() {
        queueFilling();
        try {
            if ((key.interestOps() & SelectionKey.OP_WRITE) == 0) {
                write();
            }
            // Also when nothing was written because the socket is known to be full: messages that the handler has
            // left are only offered again to a connection that knows it was congested.
            if (isCongested()) {
                congested = true;
            }
            if (state != State.CLOSED) {
                updateInterest();
                watch();
            }
        } catch (IOException e) {
            close(e);
        }
    }

    private void queueFilling() {
        ByteBuffer full = filling;
        if (full == null) {
            return;
        }
        filling = null;
        if (full.position() == 0) {
            loop.buffers().giveBack(full);
            return;
        }
        full.flip();
        if (unsentBytes == 0) {
            sinceNanos = loop.nowNanos();
        }
        unsentBytes += full.remaining();
        unsent.addLast(full);
    }

    private void write() throws IOException {
        while (!unsent.isEmpty()) {
            ByteBuffer first = unsent.getFirst();
            int count = channel.write(first);
            unsentBytes -= count;
            if (count > 0) {
                sinceNanos = loop.nowNanos();
            }
            if (first.hasRemaining()) {
                break;
            }
            loop.buffers().giveBack(unsent.removeFirst());
        }
        if (state == State.FINISHING && unsent.isEmpty()) {
            finishOutput();
        }
    }

    /**
     * Everything is sent. Closing the socket now could destroy it on the way: if bytes from the client are still unread,
     * the system answers with a reset, and a reset makes the client's system drop what it has received. So the client is
     * told that nothing more comes, and its last bytes are read and thrown away.
     */
    private void finishOutput() throws IOException {
        state = State.DISCARDING;
        channel.shutdownOutput();
        sinceNanos = loop.nowNanos();
    }

    private void giveBackInput() {
        if (input != null) {
            loop.buffers().giveBack(input);
            input = null;
        }
    }

    private void updateInterest() {
        int operations = 0;
        if (state == State.DISCARDING || (state == State.OPEN && !congested)) {
            operations |= SelectionKey.OP_READ;
        }
        if (unsentBytes > 0) {
            operations |= SelectionKey.OP_WRITE;
        }
        if (key.interestOps() != operations) {
            key.interestOps(operations);
        }
    }

    private long deadlineNanos() {
        if (state == State.DISCARDING) {
            return sinceNanos + DISCARD_NANOS;
        }
        if (unsentBytes > 0) {
            return sinceNanos + settings.writeTimeout().toNanos();
        }
        return sinceNanos + (input == null ? settings.idleTimeout() : settings.messageTimeout()).toNanos();
    }

    /**
     * Keeps one timer per connection. Most of the time the deadline moves away, and the timer that is already set finds
     * that out by itself when it goes off; it is only replaced when the deadline has come closer.
     */
    private void watch() {
        long deadline = deadlineNanos();
        if (deadline - watchdogNanos < 0) {
            watchdog.cancel();
            watchdogNanos = deadline;
            watchdog = loop.scheduleAt(deadline, this::onWatchdog);
        }
    }

    private void onWatchdog() {
        long deadline = deadlineNanos();
        if (loop.nowNanos() - deadline >= 0) {
            boolean normal = state == State.DISCARDING || (input == null && unsentBytes == 0);
            close(
                    normal
                            ? null
                            : new IOException(
                                    unsentBytes > 0 ? "the client reads nothing" : "a message took too long"));
            return;
        }
        watchdogNanos = deadline;
        watchdog = loop.scheduleAt(deadline, this::onWatchdog);
    }
}
