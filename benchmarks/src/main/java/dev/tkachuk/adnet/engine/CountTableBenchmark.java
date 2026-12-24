package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/** How often has this person seen this campaign: the table outside the heap against a map from the JDK. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
public class CountTableBenchmark {

    private static final int ENTRIES = 4_000_000;
    private static final int KEYS = ENTRIES / 4;
    private static final int TODAY = 20_000;

    private CountTable table;
    private ConcurrentHashMap<Long, Integer> map;

    @Setup
    public void prepare() {
        long before = usedHeap();
        map = new ConcurrentHashMap<>();
        for (int i = 0; i < KEYS; i++) {
            map.put(CountTable.key(i, 1), 1);
        }
        long mapBytes = usedHeap() - before;
        table = new CountTable(ENTRIES, 1, WhenFull.FORGET_ANOTHER);
        for (int i = 0; i < KEYS; i++) {
            table.add(CountTable.key(i, 1), TODAY);
        }
        System.out.printf(
                "%n# %,d keys: the table has %,d MiB, the map %,d MiB on the heap%n",
                KEYS, table.bytes() >> 20, mapBytes >> 20);
    }

    private static long usedHeap() {
        System.gc();
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static long anyKey() {
        return CountTable.key(ThreadLocalRandom.current().nextInt(KEYS), 1);
    }

    @Benchmark
    public int countInTable() {
        return table.count(anyKey(), TODAY);
    }

    @Benchmark
    public int countInMap() {
        return map.getOrDefault(anyKey(), 0);
    }

    @Benchmark
    public int addToTable() {
        return table.add(anyKey(), TODAY);
    }

    @Benchmark
    public int addToMap() {
        return map.merge(anyKey(), 1, Integer::sum);
    }
}
