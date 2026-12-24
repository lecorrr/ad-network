package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Topics;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Brings changed campaigns to the ad servers. A change and the mark that it still has to be sent are the same row of the
 * same transaction, so neither exists without the other. A campaign can be sent twice, which does no harm: it carries its
 * version.
 */
@Component
class CampaignPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(CampaignPublisher.class);

    private static final int BATCH = 200;

    /** More than Kafka's client takes to give up. */
    private static final long PATIENCE_SECONDS = 15;

    /** Not the one of Spring, whose settings are for the API: the ad servers read this with the same mapper. */
    private static final JsonMapper JSON = JsonMapper.shared();

    private final CampaignRepository campaigns;
    private final KafkaTemplate<String, byte[]> kafka;

    CampaignPublisher(CampaignRepository campaigns, KafkaTemplate<String, byte[]> kafka) {
        this.campaigns = campaigns;
        this.kafka = kafka;
    }

    /**
     * The transaction stays open while Kafka answers, since it holds the lock that keeps other instances from publishing.
     * It holds no row until the answer is there, so advertisers do not wait for it.
     */
    @Scheduled(fixedDelay = 500)
    @Transactional
    void publish() throws InterruptedException {
        if (!campaigns.lockPublishing()) {
            return;
        }
        List<CampaignMessage> unpublished = campaigns.unpublished(BATCH);
        if (!unpublished.isEmpty() && send(unpublished)) {
            campaigns.markPublished(unpublished);
        }
    }

    /** All or none. The next round sends all of them again. */
    private boolean send(List<CampaignMessage> messages) throws InterruptedException {
        try {
            CompletableFuture<?>[] answers = messages.stream()
                    .map(message -> kafka.send(
                            Topics.CAMPAIGNS, Integer.toString(message.id()), JSON.writeValueAsBytes(message)))
                    .toArray(CompletableFuture<?>[]::new);
            CompletableFuture.allOf(answers).get(PATIENCE_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (KafkaException | ExecutionException | TimeoutException e) {
            LOG.warn("Kafka did not take {} campaigns, sending them again: {}", messages.size(), e.toString());
            return false;
        }
    }
}
