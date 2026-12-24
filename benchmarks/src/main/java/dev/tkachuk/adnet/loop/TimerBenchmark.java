package dev.tkachuk.adnet.loop;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/** Setting a timeout and cancelling it, while a timer runs for every open connection. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
public class TimerBenchmark {

    @Param({"100", "100000"})
    public int others;

    private final TimerWheel wheel = new TimerWheel(0, 5_000_000, 1024);
    private final ScheduledThreadPoolExecutor heap = new ScheduledThreadPoolExecutor(1);
    private long random = 1;

    @Setup
    public void prepare() {
        heap.setRemoveOnCancelPolicy(true);
        for (int i = 0; i < others; i++) {
            wheel.schedule(delayNanos(), TimerBenchmark::nothing);
            var _ = heap.schedule(TimerBenchmark::nothing, 3600L * 1_000_000_000 + delayNanos(), TimeUnit.NANOSECONDS);
        }
    }

    @TearDown
    public void stop() {
        heap.shutdownNow();
    }

    private static void nothing() {}

    /** Somewhere in the next minute. */
    private long delayNanos() {
        random = random * 6364136223846793005L + 1442695040888963407L;
        return (random >>> 1) % 60_000_000_000L;
    }

    @Benchmark
    public boolean timerWheel() {
        return wheel.schedule(delayNanos(), TimerBenchmark::nothing).cancel();
    }

    @Benchmark
    public boolean scheduledExecutor() {
        return heap.schedule(TimerBenchmark::nothing, 3600L * 1_000_000_000 + delayNanos(), TimeUnit.NANOSECONDS)
                .cancel(false);
    }
}
