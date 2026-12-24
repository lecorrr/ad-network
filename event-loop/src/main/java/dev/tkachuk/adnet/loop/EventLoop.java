package dev.tkachuk.adnet.loop;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * One thread that waits for many sockets at once and serves whichever is ready.
 *
 * <p>Everything registered with a loop runs on its thread, one thing after another. So code on a loop needs no locks,
 * and must never block: while it waits, every other connection of the loop waits too. Other threads reach a loop only
 * through {@link #execute}.
 */
public final class EventLoop implements Executor, AutoCloseable {

    private static final Logger LOG = System.getLogger(EventLoop.class.getName());

    private static final int TASK_CAPACITY = 1 << 16;
    private static final int TASKS_PER_ROUND = 1024;
    private static final long TICK_NANOS = Duration.ofMillis(5).toNanos();
    private static final int WHEEL_SLOTS = 1024;
    private static final int BUFFERS_KEPT_PER_SIZE = 1024;

    /** What happens when a channel is ready for what its key asks for. */
    interface ReadyHandler {
        void onReady(SelectionKey key) throws IOException;
    }

    private final Selector selector;
    private final Thread thread;
    private final MpscQueue<Runnable> tasks = new MpscQueue<>(TASK_CAPACITY);
    private final TimerWheel timers;
    private final BufferPool buffers = new BufferPool(BUFFERS_KEPT_PER_SIZE);
    private final Consumer<Runnable> guarded = this::runGuarded;
    private final Consumer<SelectionKey> dispatcher = this::dispatch;

    /**
     * True while the loop may be waiting in the selector. The loop sets it and looks at the queue once more; a writer
     * adds its task and then looks at it. Whichever comes second sees the other, so no task waits for a sleeping loop.
     */
    private final SleepFlag sleeping = new SleepFlag();

    private volatile boolean stopping;
    private volatile @Nullable Throwable death;

    private long nowNanos;
    private long roundStartNanos;

    private final AtomicLong rounds = new AtomicLong();
    private final AtomicLong busyNanos = new AtomicLong();
    private final AtomicLong longestRoundNanos = new AtomicLong();
    private final AtomicLong failedTasks = new AtomicLong();

    private EventLoop(String name) throws IOException {
        this.selector = Selector.open();
        this.nowNanos = System.nanoTime();
        this.roundStartNanos = nowNanos;
        this.timers = new TimerWheel(nowNanos, TICK_NANOS, WHEEL_SLOTS);
        this.thread = Thread.ofPlatform().name(name).unstarted(this::run);
    }

    /** Starts a loop on a thread of its own. */
    public static EventLoop start(String name) {
        try {
            EventLoop loop = new EventLoop(name);
            loop.thread.start();
            return loop;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open a selector for loop " + name, e);
        }
    }

    /**
     * Runs {@code task} on the loop's thread. Safe from any thread, the loop's own included.
     *
     * @throws RejectedExecutionException when the loop has stopped or has {@value #TASK_CAPACITY} tasks waiting
     */
    @Override
    public void execute(Runnable task) {
        if (stopping && !inLoop()) {
            throw new RejectedExecutionException(thread.getName() + " has stopped");
        }
        if (!tasks.offer(task)) {
            throw new RejectedExecutionException(thread.getName() + " has too many tasks waiting");
        }
        if (sleeping.wake()) {
            selector.wakeup();
        }
    }

    /** Runs {@code action} after {@code delay}, up to 5 ms late. On the loop's thread only. */
    public Timer schedule(Duration delay, Runnable action) {
        // The real time: measured from the start of a long round, the timer would go off too early.
        return scheduleAt(System.nanoTime() + delay.toNanos(), action);
    }

    Timer scheduleAt(long deadlineNanos, Runnable action) {
        checkInLoop();
        return timers.schedule(deadlineNanos, action);
    }

    /** The {@link System#nanoTime()} at which this round began: exact enough for timeouts, and free. */
    public long nowNanos() {
        return nowNanos;
    }

    public BufferPool buffers() {
        checkInLoop();
        return buffers;
    }

    public boolean inLoop() {
        return Thread.currentThread() == thread;
    }

    public String name() {
        return thread.getName();
    }

    /** What ended the loop's thread, if anything has. A loop only dies of an {@link Error} or a broken selector. */
    public @Nullable Throwable death() {
        return death;
    }

    /** Reading the statistics starts the search for the longest round anew. */
    public LoopStats stats() {
        return new LoopStats(
                rounds.get(), busyNanos.get(), longestRoundNanos.getAndSet(0), tasks.size(), failedTasks.get());
    }

    SelectionKey register(SelectableChannel channel, int operations, ReadyHandler handler) throws IOException {
        checkInLoop();
        return channel.register(selector, operations, handler);
    }

    private void checkInLoop() {
        if (!inLoop()) {
            throw new IllegalStateException(thread.getName() + " was used from thread "
                    + Thread.currentThread().getName());
        }
    }

    private void run() {
        try {
            while (!stopping) {
                runRound();
            }
            // What was handed over before the stop still runs.
            for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) {
                runGuarded(task);
            }
        } catch (IOException | RuntimeException | Error e) {
            death = e;
            stopping = true;
            LOG.log(Level.ERROR, "loop " + thread.getName() + " died", e);
        } finally {
            closeChannels();
        }
    }

    private void runRound() throws IOException {
        nowNanos = System.nanoTime();
        timers.advance(nowNanos, guarded);
        for (int i = 0; i < TASKS_PER_ROUND; i++) {
            Runnable task = tasks.poll();
            if (task == null) {
                break;
            }
            runGuarded(task);
        }
        long endNanos = System.nanoTime();
        recordRound(endNanos - roundStartNanos);

        long waitNanos = timers.nanosToNext(endNanos);
        roundStartNanos = 0;
        sleeping.prepare();
        if (waitNanos == 0 || !tasks.isEmpty() || stopping) {
            sleeping.cancel();
            selector.selectNow(dispatcher);
        } else {
            // Rounded up, or the loop would spin through the last fraction of a millisecond. 0 means "for ever".
            long waitMillis = waitNanos == TimerWheel.NEVER ? 0 : Math.ceilDiv(waitNanos, 1_000_000L);
            selector.select(dispatcher, waitMillis);
            sleeping.cancel();
        }
        beginRound();
    }

    /** The loop is awake: called by the first ready channel, or after the wait if none was ready. */
    private void beginRound() {
        if (roundStartNanos == 0) {
            roundStartNanos = System.nanoTime();
            nowNanos = roundStartNanos;
        }
    }

    private void recordRound(long nanos) {
        rounds.lazySet(rounds.getPlain() + 1);
        busyNanos.lazySet(busyNanos.getPlain() + nanos);
        if (nanos > longestRoundNanos.getPlain()) {
            longestRoundNanos.set(nanos);
        }
    }

    private void dispatch(SelectionKey key) {
        sleeping.cancel();
        beginRound();
        try {
            ((ReadyHandler) key.attachment()).onReady(key);
        } catch (IOException | RuntimeException e) {
            // One broken connection must not stop the others.
            failedTasks.incrementAndGet();
            LOG.log(Level.ERROR, "loop " + thread.getName() + " closes a channel whose handler failed", e);
            closeQuietly(key);
        }
    }

    private void runGuarded(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            failedTasks.incrementAndGet();
            LOG.log(Level.ERROR, "a task of loop " + thread.getName() + " failed", e);
        }
    }

    private static void closeQuietly(SelectionKey key) {
        key.cancel();
        try {
            key.channel().close();
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "closing a channel failed", e);
        }
    }

    private void closeChannels() {
        for (SelectionKey key : List.copyOf(selector.keys())) {
            closeQuietly(key);
        }
        try {
            selector.close();
        } catch (IOException e) {
            LOG.log(Level.WARNING, "closing the selector of " + thread.getName() + " failed", e);
        }
    }

    /**
     * Stops the loop after what it is doing and closes its channels. Waits for the thread, unless called on it. Tasks
     * that were handed over before still run; one that comes in at the same moment may not.
     */
    @Override
    public void close() {
        stopping = true;
        selector.wakeup();
        if (inLoop()) {
            return;
        }
        try {
            if (!thread.join(Duration.ofSeconds(10))) {
                LOG.log(Level.WARNING, "loop " + thread.getName() + " is still busy 10 s after it was told to stop");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
