package dev.tkachuk.adnet.server;

import static java.util.Map.entry;

import java.util.Map;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;

/** How this server talks to Kafka. */
final class KafkaClients {

    private KafkaClients() {}

    /** For the events. It repeats what was not confirmed for as long as it takes, and the broker drops the copies. */
    static Producer<byte[], byte[]> producer(Settings settings) {
        return new KafkaProducer<>(
                Map.ofEntries(
                        entry(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, settings.kafka()),
                        entry(CommonClientConfigs.CLIENT_ID_CONFIG, "ad-server-" + settings.number()),
                        entry(ProducerConfig.ACKS_CONFIG, "all"),
                        entry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true),
                        entry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, Integer.MAX_VALUE),
                        entry(ProducerConfig.MAX_BLOCK_MS_CONFIG, 1_000),
                        entry(ProducerConfig.BATCH_SIZE_CONFIG, 256 << 10),
                        entry(ProducerConfig.BUFFER_MEMORY_CONFIG, 32L << 20),
                        entry(ProducerConfig.COMPRESSION_TYPE_CONFIG, "lz4")),
                new ByteArraySerializer(),
                new ByteArraySerializer());
    }

    /** For the campaigns. It belongs to no group, since every server reads all of them. */
    static Consumer<String, byte[]> consumer(Settings settings) {
        return new KafkaConsumer<>(
                Map.ofEntries(
                        entry(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, settings.kafka()),
                        entry(CommonClientConfigs.CLIENT_ID_CONFIG, "ad-server-" + settings.number()),
                        // A topic made by accident would not be compacted, and would lose campaigns after a week.
                        entry(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false),
                        entry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)),
                new StringDeserializer(),
                new ByteArrayDeserializer());
    }
}
