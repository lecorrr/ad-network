package dev.tkachuk.adnet.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MpscQueueTest {

    @Test
    void givesItemsBackInTheirOrderAcrossManyRounds() {
        MpscQueue<Integer> queue = new MpscQueue<>(4);
        for (int i = 0; i < 100; i++) {
            assertThat(queue.offer(i)).isTrue();
            assertThat(queue.offer(i + 1000)).isTrue();
            assertThat(queue.size()).isEqualTo(2);
            assertThat(queue.poll()).isEqualTo(i);
            assertThat(queue.poll()).isEqualTo(i + 1000);
            assertThat(queue.poll()).isNull();
            assertThat(queue.isEmpty()).isTrue();
        }
    }

    @Test
    void refusesAnItemWhenItIsFullAndTakesOneAgainAfterARead() {
        MpscQueue<Integer> queue = new MpscQueue<>(3);
        for (int i = 0; i < 4; i++) {
            assertThat(queue.offer(i)).isTrue();
        }
        assertThat(queue.offer(4)).isFalse();
        assertThat(queue.poll()).isZero();
        assertThat(queue.offer(4)).isTrue();
        assertThat(queue.offer(5)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MAX_VALUE})
    void refusesACapacityThatCannotWork(int capacity) {
        assertThatThrownBy(() -> new MpscQueue<>(capacity)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void losesNothingAndKeepsEachWritersOrderWithFourWriters() throws InterruptedException {
        int writers = 4;
        int perWriter = 200_000;
        MpscQueue<Long> queue = new MpscQueue<>(1024);
        List<Thread> threads = new ArrayList<>();
        for (long writer = 0; writer < writers; writer++) {
            long first = writer << 32;
            threads.add(Thread.ofPlatform().start(() -> {
                for (long i = 0; i < perWriter; i++) {
                    while (!queue.offer(first | i)) {
                        Thread.onSpinWait();
                    }
                }
            }));
        }
        long[] next = new long[writers];
        for (int received = 0; received < writers * perWriter; ) {
            Long item = queue.poll();
            if (item == null) {
                Thread.onSpinWait();
                continue;
            }
            int writer = (int) (item >> 32);
            assertThat(item & 0xffffffffL).isEqualTo(next[writer]);
            next[writer]++;
            received++;
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertThat(queue.isEmpty()).isTrue();
    }
}
