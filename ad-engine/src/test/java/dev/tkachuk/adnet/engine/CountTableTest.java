package dev.tkachuk.adnet.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import java.util.Random;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class CountTableTest {

    private static final int DAY = 20_801;

    @Test
    void countsEachKeyForItself() {
        CountTable table = new CountTable(1024, 1, WhenFull.FORGET_ANOTHER);
        long one = CountTable.key(42, 1);
        long other = CountTable.key(42, 2);

        assertThat(table.count(one, DAY)).isZero();
        assertThat(table.add(one, DAY)).isEqualTo(1);
        assertThat(table.add(one, DAY)).isEqualTo(2);
        assertThat(table.add(other, DAY)).isEqualTo(1);
        assertThat(table.count(one, DAY)).isEqualTo(2);
        assertThat(table.count(other, DAY)).isEqualTo(1);
    }

    @Test
    void beginsAnewWhenThePeriodsOfAnEntryAreOver() {
        CountTable table = new CountTable(8, 2, WhenFull.REFUSE);
        long key = CountTable.key(1, 1);
        table.add(key, 100);

        assertThat(table.count(key, 101)).isEqualTo(1);
        assertThat(table.count(key, 102)).isZero();
        assertThat(table.add(key, 102)).isEqualTo(1);
    }

    /** One loop is in the new half hour already, another is not: neither may throw away what the other has written. */
    @Test
    void keepsEntriesOfALaterPeriodThanTheCallers() {
        CountTable table = new CountTable(8, 2, WhenFull.REFUSE);
        for (int i = 0; i < 8; i++) {
            assertThat(table.add(CountTable.key(i, 0), 101)).isEqualTo(1);
        }

        assertThat(table.add(CountTable.key(9, 0), 100)).isEqualTo(CountTable.FULL);
        assertThat(table.count(CountTable.key(3, 0), 100)).isEqualTo(1);
    }

    /** The period has 16 bits in an entry. Days pass that border in 2149, half hours every 3.7 years. */
    @ParameterizedTest
    @ValueSource(ints = {0xffff, 0x1ffff, 0x7fff})
    void doesNotStumbleWhereThePeriodRunsOver(int period) {
        CountTable table = new CountTable(8, 2, WhenFull.REFUSE);
        long key = CountTable.key(1, 1);
        table.add(key, period);

        assertThat(table.count(key, period + 1)).isEqualTo(1);
        assertThat(table.count(key, period + 2)).isZero();
    }

    @Test
    void refusesANewKeyWhenItsBucketIsFull() {
        CountTable table = new CountTable(8, 1, WhenFull.REFUSE);
        for (int i = 0; i < 8; i++) {
            table.add(CountTable.key(i, 0), DAY);
        }

        assertThat(table.add(CountTable.key(8, 0), DAY)).isEqualTo(CountTable.FULL);
        assertThat(table.add(CountTable.key(7, 0), DAY))
                .as("a key that is there")
                .isEqualTo(2);
        assertThat(table.add(CountTable.key(8, 0), DAY + 1)).as("the next day").isEqualTo(1);
    }

    @Test
    void forgetsTheLowestCountWhenItMayForget() {
        CountTable table = new CountTable(8, 1, WhenFull.FORGET_ANOTHER);
        for (int i = 0; i < 8; i++) {
            for (int n = 0; n < (i == 5 ? 1 : 3); n++) {
                table.add(CountTable.key(i, 0), DAY);
            }
        }

        assertThat(table.add(CountTable.key(8, 0), DAY)).isEqualTo(1);

        assertThat(table.count(CountTable.key(5, 0), DAY)).isZero();
        for (int i : new int[] {0, 1, 2, 3, 4, 6, 7}) {
            assertThat(table.count(CountTable.key(i, 0), DAY)).isEqualTo(3);
        }
    }

    @ParameterizedTest
    @EnumSource
    void stopsCountingAtItsHighestNumber(WhenFull whenFull) {
        CountTable table = new CountTable(8, 1, whenFull);
        long key = CountTable.key(1, 1);
        for (int i = 0; i < 300; i++) {
            table.add(key, DAY);
        }

        assertThat(table.add(key, DAY)).isEqualTo(CountTable.MAX_COUNT);
        assertThat(table.count(key, DAY)).isEqualTo(CountTable.MAX_COUNT);
    }

    /** The constructor says one key in 120. Here is where that comes from. */
    @Test
    void findsRoomForNearlyAllKeysWhenHalfFull() {
        CountTable table = new CountTable(1 << 16, 1, WhenFull.REFUSE);
        Random random = new Random(1);
        int refused = 0;
        for (int i = 0; i < 1 << 15; i++) {
            if (table.add(random.nextLong(), DAY) == CountTable.FULL) {
                refused++;
            }
        }

        assertThat(refused / (double) (1 << 15)).isBetween(1 / 150.0, 1 / 100.0);
    }

    @Test
    void takesTheMemoryItWasTold() {
        assertThat(new CountTable(1_000_000, 1, WhenFull.REFUSE).bytes()).isEqualTo(8L << 20);
        assertThat(new CountTable(1, 1, WhenFull.REFUSE).bytes()).isEqualTo(64);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, (1L << 33) + 1})
    void refusesASizeThatMakesNoSense(long entries) {
        assertThatIllegalArgumentException().isThrownBy(() -> new CountTable(entries, 1, WhenFull.REFUSE));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 40_000})
    void refusesALifeThatMakesNoSense(int periods) {
        assertThatIllegalArgumentException().isThrownBy(() -> new CountTable(8, periods, WhenFull.REFUSE));
    }

    /** All threads click the same ad at the same moment. One click is the first, whatever happens. */
    @Test
    void letsExactlyOneThreadBeTheFirst() throws InterruptedException {
        int threads = 4;
        int rounds = 20_000;
        CountTable table = new CountTable(rounds * 4L, 2, WhenFull.REFUSE);
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicInteger firsts = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        Thread[] clickers = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            clickers[t] = Thread.ofPlatform().start(() -> {
                for (int ad = 0; ad < rounds; ad++) {
                    if (ad % 100 == 0) {
                        meet(barrier);
                    }
                    int count = table.add(CountTable.key(ad, 0), 7);
                    if (count == 1) {
                        firsts.incrementAndGet();
                    } else if (count == CountTable.FULL) {
                        refused.incrementAndGet();
                    }
                }
            });
        }
        for (Thread clicker : clickers) {
            clicker.join();
        }

        assertThat(refused.get() % threads).as("refused for all or for none").isZero();
        assertThat(firsts.get()).isEqualTo(rounds - refused.get() / threads);
    }

    private static void meet(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (InterruptedException | BrokenBarrierException e) {
            throw new IllegalStateException(e);
        }
    }
}
