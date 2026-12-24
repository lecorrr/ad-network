package dev.tkachuk.adnet.loop;

import io.netty.util.internal.PlatformDependent;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Group;
import org.openjdk.jmh.annotations.GroupThreads;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Control;

/** Handing work to a loop: two threads write as fast as they can, and one reads. */
@State(Scope.Group)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
public class QueueBenchmark {

    private static final int CAPACITY = 1 << 16;

    /** What is compared. */
    public enum Kind {
        /** The queue of this project. */
        OURS,
        /** The queue of JCTools, which Netty brings with it. */
        NETTY,
        CONCURRENT_LINKED,
        ARRAY_BLOCKING
    }

    private interface Pipe {
        boolean offer(Integer item);

        Integer poll();
    }

    @Param
    public Kind kind;

    private Pipe pipe;

    @Setup
    public void prepare() {
        pipe = switch (kind) {
            case OURS -> {
                MpscQueue<Integer> queue = new MpscQueue<>(CAPACITY);
                yield new Pipe() {
                    @Override
                    public boolean offer(Integer item) {
                        return queue.offer(item);
                    }

                    @Override
                    public Integer poll() {
                        return queue.poll();
                    }
                };
            }
            case NETTY -> of(PlatformDependent.newFixedMpscQueue(CAPACITY));
            case CONCURRENT_LINKED -> of(new ConcurrentLinkedQueue<>());
            case ARRAY_BLOCKING -> of(new ArrayBlockingQueue<>(CAPACITY));
        };
    }

    private static Pipe of(Queue<Integer> queue) {
        return new Pipe() {
            @Override
            public boolean offer(Integer item) {
                return queue.offer(item);
            }

            @Override
            public Integer poll() {
                return queue.poll();
            }
        };
    }

    @Benchmark
    @Group("queue")
    @GroupThreads(2)
    public void write(Control control) {
        while (!pipe.offer(1) && !control.stopMeasurement) {
            Thread.onSpinWait();
        }
    }

    @Benchmark
    @Group("queue")
    @GroupThreads(1)
    public Integer read(Control control) {
        Integer item = pipe.poll();
        while (item == null && !control.stopMeasurement) {
            Thread.onSpinWait();
            item = pipe.poll();
        }
        return item;
    }
}
