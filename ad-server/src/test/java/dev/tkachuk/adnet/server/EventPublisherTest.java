package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.engine.ImpressionIds;
import dev.tkachuk.adnet.service.Worker;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;
import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class EventPublisherTest {

    private final Metrics metrics = new Metrics();
    private final List<EventRing> rings = List.of(new EventRing(1 << 12), new EventRing(1 << 12));
    private final ImpressionIds ids = new ImpressionIds(Samples.SERVER, 0);

    /**
     * Refuses blocks for a while, like the real one when Kafka is away: it does not throw, but calls back on the thread
     * that sends. An earlier fake here threw an exception instead, and the loss of events went unnoticed until {@link
     * AdServerIT} ran with a real Kafka.
     */
    private static final class Producer extends MockProducer<byte[], byte[]> {
        volatile boolean full;

        Producer(boolean confirmsAtOnce) {
            super(confirmsAtOnce, null, new ByteArraySerializer(), new ByteArraySerializer());
        }

        @Override
        public synchronized Future<RecordMetadata> send(ProducerRecord<byte[], byte[]> block, Callback callback) {
            if (full) {
                TimeoutException problem = new TimeoutException("no room");
                callback.onCompletion(null, problem);
                return CompletableFuture.failedFuture(problem);
            }
            return super.send(block, callback);
        }
    }

    @Test
    void sendsTheEventsOfAllLoops() {
        Producer producer = new Producer(true);
        EventPublisher publisher = new EventPublisher(producer, rings, 7, metrics, System::nanoTime);
        fill(rings.get(0), 0, 3);
        fill(rings.get(1), 3, 5);
        Worker worker = Worker.start("events", publisher);
        await().until(() -> metrics.eventsSent.sum() == 5);
        worker.stop(Duration.ofSeconds(5));
        publisher.finish(Duration.ofSeconds(5));
        assertThat(prices(producer)).containsExactlyInAnyOrder(0L, 1L, 2L, 3L, 4L);
        assertThat(producer.history().getFirst().topic()).isEqualTo(Topics.EVENTS);
        assertThat(producer.closed()).isTrue();
        assertThat(metrics.eventsLost.sum()).isZero();
    }

    /** Kafka likes few large blocks better than many small ones, and nobody needs a view within milliseconds. */
    @Test
    void waitsALittleForMoreEvents() throws InterruptedException {
        Producer producer = new Producer(true);
        AtomicLong nowNanos = new AtomicLong(5);
        EventPublisher publisher = new EventPublisher(producer, rings, 7, metrics, nowNanos::get);
        for (int sent = 0; sent < 4; sent += 2) {
            fill(rings.get(0), sent, sent + 1);
            publisher.round();
            nowNanos.addAndGet(30_000_000);
            fill(rings.get(1), sent + 1, sent + 2);
            publisher.round();
            nowNanos.addAndGet(19_999_999);
            publisher.round();
            assertThat(prices(producer)).hasSize(sent);
            nowNanos.addAndGet(1);
            publisher.round();
            assertThat(prices(producer)).as("50 ms after the first one").hasSize(sent + 2);
            nowNanos.addAndGet(1_000_000_000);
        }
        fill(rings.get(0), 0, EventPublisher.BLOCK_EVENTS);
        publisher.round();
        assertThat(prices(producer))
                .as("a full block has nothing to wait for")
                .hasSize(4 + EventPublisher.BLOCK_EVENTS);
    }

    @Test
    void sendsWhatIsLeftWhenItIsStopped() {
        Producer producer = new Producer(true);
        EventPublisher publisher = new EventPublisher(producer, rings, 7, metrics, System::nanoTime);
        fill(rings.get(0), 0, 3_000);
        fill(rings.get(1), 3_000, 5_000);
        publisher.finish(Duration.ofSeconds(5));
        assertThat(prices(producer))
                .containsExactlyInAnyOrderElementsOf(
                        LongStream.range(0, 5_000).boxed().toList());
        assertThat(producer.history()).hasSize(5);
    }

    @Test
    void keepsABlockThatTheProducerHasNoRoomFor() {
        Producer producer = new Producer(true);
        producer.full = true;
        EventPublisher publisher = new EventPublisher(producer, rings, 7, metrics, System::nanoTime);
        fill(rings.get(0), 0, 4_096);
        Worker worker = Worker.start("events", publisher);
        await().until(() -> rings.get(0).size() == 4_096 - EventPublisher.BLOCK_EVENTS);
        assertThat(producer.history()).isEmpty();

        producer.full = false;
        await().until(() -> metrics.eventsSent.sum() == 4_096);
        worker.stop(Duration.ofSeconds(5));
        publisher.finish(Duration.ofSeconds(5));
        assertThat(prices(producer))
                .containsExactlyElementsOf(LongStream.range(0, 4_096).boxed().toList());
    }

    @Test
    void countsWhatItHasToGiveUp() {
        Producer producer = new Producer(true);
        producer.full = true;
        EventPublisher publisher = new EventPublisher(producer, rings, 7, metrics, System::nanoTime);
        fill(rings.get(0), 0, 2_000);
        publisher.finish(Duration.ofMillis(200));
        assertThat(metrics.eventsLost.sum()).isEqualTo(2_000);
    }

    @Test
    void countsABlockThatKafkaRefuses() {
        Producer producer = new Producer(false);
        EventPublisher publisher = new EventPublisher(producer, rings, 7, metrics, System::nanoTime);
        fill(rings.get(0), 0, 10);
        Worker worker = Worker.start("events", publisher);
        await().until(() -> producer.errorNext(new RecordTooLargeException("on purpose")));
        worker.stop(Duration.ofSeconds(5));
        assertThat(metrics.eventsLost.sum()).isEqualTo(10);
        assertThat(metrics.eventsSent.sum()).isZero();
    }

    private void fill(EventRing ring, int from, int to) {
        for (int i = from; i < to; i++) {
            ring.add(Event.Kind.VIEW, ClickVerdict.NONE, NOW, i, Samples.ticket(ids, NOW, 1));
        }
    }

    private static List<Long> prices(Producer producer) {
        List<Long> prices = new ArrayList<>();
        for (ProducerRecord<byte[], byte[]> message : producer.history()) {
            ByteBuffer block = ByteBuffer.wrap(message.value());
            int count = EventBlock.countEvents(block);
            for (int i = 0; i < count; i++) {
                prices.add(EventBlock.read(block, i).priceMicros());
            }
        }
        return prices;
    }
}
