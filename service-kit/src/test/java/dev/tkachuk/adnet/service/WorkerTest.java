package dev.tkachuk.adnet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class WorkerTest {

    @Test
    void repeatsItsJobUntilItIsToldToStop() {
        AtomicInteger rounds = new AtomicInteger();
        Worker worker = Worker.start("busy", () -> {
            rounds.incrementAndGet();
            Thread.sleep(1);
        });
        await().until(() -> rounds.get() > 3);
        worker.stop(Duration.ofSeconds(5));
        int after = rounds.get();
        assertThat(worker.death()).isNull();
        assertThat(rounds).hasValue(after);
    }

    @Test
    void wakesAWorkerThatWaits() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        Worker worker = Worker.start("sleepy", () -> {
            waiting.countDown();
            Thread.sleep(Duration.ofMinutes(5));
        });
        waiting.await();
        long before = System.nanoTime();
        worker.stop(Duration.ofSeconds(20));
        assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(10));
        assertThat(worker.death()).isNull();
    }

    @Test
    void remembersWhatItDiedOf() {
        Worker worker = Worker.start("unlucky", () -> {
            throw new IllegalStateException("on purpose");
        });
        await().untilAsserted(() -> assertThat(worker.death()).hasMessage("on purpose"));
        assertThat(worker.name()).isEqualTo("unlucky");
        worker.stop(Duration.ofSeconds(1));
    }
}
