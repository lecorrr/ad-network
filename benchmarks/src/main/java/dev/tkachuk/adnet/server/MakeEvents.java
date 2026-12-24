package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.engine.AdTicket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;

/**
 * Puts made-up events into Kafka in the blocks of the ad server, for scripts/bench-writer.sh. They belong to campaigns
 * that nobody will ever have, so they are in no report.
 */
public final class MakeEvents {

    static final int FIRST_CAMPAIGN = 1_000_000_000;

    private static final int CAMPAIGNS = 10_000;
    private static final int COUNTRIES = 40;
    private static final long HOUR_MILLIS = 3_600_000;

    private MakeEvents() {}

    public static void main(String[] arguments) {
        if (arguments.length != 2) {
            throw new IllegalArgumentException("usage: MakeEvents <kafka> <how many events>");
        }
        int blocks = Integer.parseInt(arguments[1]) / EventPublisher.BLOCK_EVENTS;
        AtomicReference<Exception> failure = new AtomicReference<>();
        try (Producer<byte[], byte[]> producer = new KafkaProducer<>(
                Map.of(
                        CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG,
                        arguments[0],
                        ProducerConfig.BATCH_SIZE_CONFIG,
                        256 << 10,
                        ProducerConfig.LINGER_MS_CONFIG,
                        20,
                        ProducerConfig.COMPRESSION_TYPE_CONFIG,
                        "lz4"),
                new ByteArraySerializer(),
                new ByteArraySerializer())) {
            SplittableRandom random = new SplittableRandom(1);
            EventRing ring = new EventRing(EventPublisher.BLOCK_EVENTS);
            ByteBuffer block =
                    ByteBuffer.allocate(EventBlock.HEADER_BYTES + EventPublisher.BLOCK_EVENTS * EventLayout.BYTES);
            for (int i = 0; i < blocks; i++) {
                for (int j = 0; j < EventPublisher.BLOCK_EVENTS; j++) {
                    add(ring, random);
                }
                ring.drainTo(block.clear().position(EventBlock.HEADER_BYTES));
                EventBlock.writeHeader(block, 1, EventPublisher.BLOCK_EVENTS);
                var _ = producer.send(
                        new ProducerRecord<>(Topics.EVENTS, Arrays.copyOf(block.array(), block.capacity())),
                        (metadata, problem) -> failure.compareAndSet(null, problem));
            }
        }
        if (failure.get() != null) {
            throw new IllegalStateException("Kafka did not take all events", failure.get());
        }
        System.out.println(blocks * EventPublisher.BLOCK_EVENTS);
    }

    /** One view, or in one of ten cases a click, within the last hour. */
    private static void add(EventRing ring, SplittableRandom random) {
        boolean click = random.nextInt(10) == 0;
        int country = random.nextInt(COUNTRIES);
        AdTicket ticket = new AdTicket(
                random.nextLong(),
                FIRST_CAMPAIGN + random.nextInt(CAMPAIGNS),
                random.nextInt(1_000_000),
                random.nextInt(2_000),
                random.nextLong(),
                random.nextInt(5_000),
                random.nextFloat() / 10,
                (short) (('A' + country / 26) | ('A' + country % 26) << 8),
                random.nextInt(2) == 0 ? Device.DESKTOP : Device.MOBILE);
        ring.add(
                click ? Event.Kind.CLICK : Event.Kind.VIEW,
                click ? ClickVerdict.CHARGED : ClickVerdict.NONE,
                System.currentTimeMillis() - random.nextLong(HOUR_MILLIS),
                click ? ticket.priceMicros() : 0,
                ticket);
    }
}
