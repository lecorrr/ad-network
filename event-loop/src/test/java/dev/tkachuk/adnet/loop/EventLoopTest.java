package dev.tkachuk.adnet.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class EventLoopTest {

    private final EventLoop loop = EventLoop.start("test-loop");

    @AfterEach
    void stop() {
        loop.close();
    }

    @Test
    void runsTasksOfOtherThreadsOnItsOwnThread() throws Exception {
        assertThat(onLoop(() -> Thread.currentThread().getName())).isEqualTo("test-loop");
        assertThat(onLoop(loop::inLoop)).isTrue();
        assertThat(loop.inLoop()).isFalse();
    }

    /** Hands over one task at a time to a loop that has gone to sleep: a lost wake-up would hang here. */
    @Test
    void wakesUpForEverySingleTask() throws Exception {
        for (int i = 0; i < 20_000; i++) {
            int value = i;
            assertThat(onLoop(() -> value)).isEqualTo(value);
        }
    }

    @Test
    void firesTimersInOrderAndNotEarly() throws Exception {
        CompletableFuture<List<Long>> elapsed = new CompletableFuture<>();
        List<Long> millis = new ArrayList<>();
        loop.execute(() -> {
            // Work before setting the timers: they count from when they are set, not from the start of the round.
            long start = spin(Duration.ofMillis(40));
            loop.schedule(Duration.ofMillis(60), () -> {
                millis.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                elapsed.complete(millis);
            });
            loop.schedule(
                    Duration.ofMillis(20), () -> millis.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
        });
        List<Long> result = elapsed.get(5, TimeUnit.SECONDS);
        assertThat(result.get(0)).isGreaterThanOrEqualTo(20);
        assertThat(result.get(1)).isGreaterThanOrEqualTo(60);
    }

    @Test
    void survivesATaskAndATimerThatFail() throws Exception {
        CountDownLatch failed = new CountDownLatch(1);
        loop.execute(() -> {
            throw new IllegalStateException("on purpose");
        });
        loop.execute(() -> loop.schedule(Duration.ofMillis(1), () -> {
            failed.countDown();
            throw new IllegalStateException("on purpose, later");
        }));
        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(onLoop(() -> "still here")).isEqualTo("still here");
        assertThat(loop.stats().failedTasks()).isEqualTo(2);
        assertThat(loop.death()).isNull();
    }

    @Test
    void saysWhatItDiedOf() throws Exception {
        Error reason = new StackOverflowError("on purpose");
        loop.execute(() -> {
            throw reason;
        });
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (loop.death() == null && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(loop.death()).isSameAs(reason);
        assertThatThrownBy(() -> loop.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
    }

    @Test
    void refusesWorkAfterItHasStoppedButFinishesWhatItHad() {
        List<Integer> done = new ArrayList<>();
        CountDownLatch blocked = new CountDownLatch(1);
        loop.execute(() -> awaitQuietly(blocked));
        for (int i = 0; i < 5_000; i++) {
            int value = i;
            loop.execute(() -> done.add(value));
        }
        blocked.countDown();
        loop.close();
        assertThat(done).hasSize(5_000).isSorted();
        assertThatThrownBy(() -> loop.execute(() -> {}))
                .isInstanceOf(RejectedExecutionException.class)
                .hasMessageContaining("test-loop");
    }

    @Test
    void refusesATaskWhenTooManyAreWaiting() {
        CountDownLatch blocked = new CountDownLatch(1);
        loop.execute(() -> awaitQuietly(blocked));
        try {
            assertThatThrownBy(() -> {
                        for (int i = 0; i < 100_000; i++) {
                            loop.execute(() -> {});
                        }
                    })
                    .isInstanceOf(RejectedExecutionException.class)
                    .hasMessageContaining("too many tasks");
        } finally {
            blocked.countDown();
        }
    }

    @Test
    void keepsOtherThreadsAwayFromWhatIsItsOwn() {
        assertThatThrownBy(loop::buffers).hasMessageContaining("test-loop was used from thread");
        assertThatThrownBy(() -> loop.schedule(Duration.ZERO, () -> {})).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void countsTheTimeItIsBusyButNotTheTimeItSleeps() throws Exception {
        onLoop(() -> 0);
        loop.stats();
        long before = loop.stats().busyNanos();
        onLoop(() -> spin(Duration.ofMillis(50)));
        onLoop(() -> 0);
        TimeUnit.MILLISECONDS.sleep(150);
        onLoop(() -> 0);
        LoopStats stats = loop.stats();
        assertThat(Duration.ofNanos(stats.busyNanos() - before))
                .isBetween(Duration.ofMillis(50), Duration.ofMillis(140));
        assertThat(stats.longestRoundNanos()).isGreaterThanOrEqualTo(50_000_000L);
        assertThat(loop.stats().longestRoundNanos()).isLessThan(50_000_000L);
    }

    private static long spin(Duration duration) {
        long end = System.nanoTime() + duration.toNanos();
        long now;
        do {
            now = System.nanoTime();
        } while (now - end < 0);
        return now;
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private <T> T onLoop(java.util.concurrent.Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        loop.execute(() -> {
            try {
                result.complete(action.call());
            } catch (Exception e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(5, TimeUnit.SECONDS);
    }
}
