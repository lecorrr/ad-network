package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Topics;
import dev.tkachuk.adnet.engine.Budget;
import dev.tkachuk.adnet.engine.Campaign;
import dev.tkachuk.adnet.engine.ClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import dev.tkachuk.adnet.engine.TargetingIndex;
import dev.tkachuk.adnet.service.Worker;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InterruptException;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the catalog up to date: reads the campaigns from Kafka and the click model from its file, and builds a new
 * catalog when one of them has changed, at most once a second. Runs on one thread of its own.
 */
final class CatalogFeed implements Worker.Job {

    private static final Logger LOG = System.getLogger(CatalogFeed.class.getName());
    private static final JsonMapper JSON = JsonMapper.shared();

    private static final Duration POLL = Duration.ofMillis(200);
    private static final Duration RETRY = Duration.ofSeconds(1);
    private static final long BUILD_PAUSE_NANOS = Duration.ofSeconds(1).toNanos();
    private static final long MODEL_PAUSE_NANOS = Duration.ofSeconds(5).toNanos();

    private final Supplier<Consumer<String, byte[]>> consumers;
    private final @Nullable ModelFile modelFile;
    private final Function<ModelWeights, ClickModel> scorers;
    private final Metrics metrics;
    private final LongSupplier clockNanos;

    // Only the feed's own thread touches these.
    private final Map<Integer, Ad> ads = new HashMap<>();
    private ClickModel model;
    private @Nullable Consumer<String, byte[]> consumer;
    private Map<TopicPartition, Long> endsAtStart = Map.of();
    private boolean caughtUp;
    private boolean changed = true;
    private long lastBuildNanos;
    private long lastModelNanos;

    private volatile Catalog current;
    private final CountDownLatch first = new CountDownLatch(1);

    /**
     * A feed that has read nothing yet.
     *
     * @param consumers makes a consumer without a group, and a new one after an error
     * @param firstWeights what to use until there is a model file
     * @param scorers turns weights into a model: in C++ or in Java
     */
    CatalogFeed(
            Supplier<Consumer<String, byte[]>> consumers,
            @Nullable ModelFile modelFile,
            ModelWeights firstWeights,
            Function<ModelWeights, ClickModel> scorers,
            Metrics metrics,
            LongSupplier clockNanos) {
        this.consumers = consumers;
        this.modelFile = modelFile;
        this.scorers = scorers;
        this.model = scorers.apply(firstWeights);
        this.metrics = metrics;
        this.clockNanos = clockNanos;
        // Both are due in the first round.
        this.lastBuildNanos = clockNanos.getAsLong() - BUILD_PAUSE_NANOS;
        this.lastModelNanos = clockNanos.getAsLong() - MODEL_PAUSE_NANOS;
        this.current = new Catalog(new TargetingIndex(List.of(), model), Map.of());
    }

    /** The newest catalog, from any thread. It is empty until all campaigns that Kafka had at the start are read. */
    Catalog current() {
        return current;
    }

    boolean isReady() {
        return first.getCount() == 0;
    }

    /** Waits until this is ready. */
    void awaitFirst() throws InterruptedException {
        first.await();
    }

    @Override
    public void round() throws InterruptedException {
        try {
            Consumer<String, byte[]> consumer = this.consumer;
            if (consumer == null) {
                consumer = consumers.get();
                this.consumer = consumer;
            }
            if (consumer.assignment().isEmpty() && !startReading(consumer)) {
                LOG.log(Level.WARNING, "waiting for the topic " + Topics.CAMPAIGNS);
                Thread.sleep(RETRY);
                return;
            }
            for (ConsumerRecord<String, byte[]> record : consumer.poll(POLL)) {
                take(record);
            }
            caughtUp = caughtUp || hasReached(consumer, endsAtStart);
        } catch (InterruptException e) {
            throw new InterruptedException(e.getMessage());
        } catch (KafkaException e) {
            LOG.log(Level.WARNING, "reading the campaigns failed, a new attempt follows", e);
            close();
            Thread.sleep(RETRY);
        }
        if (caughtUp) {
            refresh();
        }
    }

    /** Every server needs every campaign, so it reads all partitions, from the beginning. */
    private boolean startReading(Consumer<String, byte[]> consumer) {
        List<TopicPartition> partitions = consumer.partitionsFor(Topics.CAMPAIGNS).stream()
                .map(partition -> new TopicPartition(partition.topic(), partition.partition()))
                .toList();
        if (partitions.isEmpty()) {
            return false;
        }
        consumer.assign(partitions);
        consumer.seekToBeginning(partitions);
        endsAtStart = consumer.endOffsets(partitions);
        return true;
    }

    private static boolean hasReached(Consumer<String, byte[]> consumer, Map<TopicPartition, Long> ends) {
        return ends.entrySet().stream().allMatch(end -> consumer.position(end.getKey()) >= end.getValue());
    }

    /** One bad message must not keep the others from being read. The campaign stays as it was. */
    private void take(ConsumerRecord<String, byte[]> record) {
        try {
            CampaignMessage message = JSON.readValue(record.value(), CampaignMessage.class);
            Ad known = ads.get(message.id());
            if (known != null && known.campaign().message().version() >= message.version()) {
                return;
            }
            Budget budget = known == null ? new Budget() : known.campaign().budget();
            ads.put(message.id(), new Ad(new Campaign(message, budget)));
            changed = true;
        } catch (JacksonException | IllegalArgumentException e) {
            metrics.badCampaigns.increment();
            LOG.log(
                    Level.ERROR,
                    "campaign " + record.key() + " at " + record.partition() + "/" + record.offset() + " is ignored: "
                            + e.getMessage());
        }
    }

    private void refresh() {
        long now = clockNanos.getAsLong();
        if (modelFile != null && now - lastModelNanos >= MODEL_PAUSE_NANOS) {
            lastModelNanos = now;
            ModelWeights weights = modelFile.readIfNew();
            if (weights != null) {
                model = scorers.apply(weights);
                changed = true;
                LOG.log(
                        Level.INFO,
                        "click model " + weights.number() + ", learned from " + weights.views() + " views, runs in "
                                + model.description());
            }
        }
        if (changed && now - lastBuildNanos >= BUILD_PAUSE_NANOS) {
            changed = false;
            // The order of an index comes from the model, so a new model needs a new index, too.
            TargetingIndex index =
                    new TargetingIndex(ads.values().stream().map(Ad::campaign).toList(), model);
            current = new Catalog(index, Map.copyOf(ads));
            first.countDown();
            lastBuildNanos = clockNanos.getAsLong();
            metrics.catalogs.increment();
        }
    }

    /** Only when the feed's thread has ended, or on it. */
    void close() {
        Consumer<String, byte[]> old = consumer;
        consumer = null;
        if (old != null) {
            old.close();
        }
    }
}
