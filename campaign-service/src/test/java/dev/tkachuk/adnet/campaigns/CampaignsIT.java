package dev.tkachuk.adnet.campaigns;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import tools.jackson.databind.node.ObjectNode;

/** What an advertiser does, and how the ad servers hear of it. */
class CampaignsIT extends FullService {

    private static final long UNIT = Terms.UNIT;

    @Autowired
    CampaignRepository repository;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void anAdvertiserMakesAndChangesACampaign() throws Exception {
        String key = newAdvertiser();
        CampaignTerms terms = Terms.of(UNIT, 100 * UNIT);
        Campaign made = create(key, terms);
        assertThat(made.version()).isEqualTo(1);
        assertThat(made.terms()).isEqualTo(terms);

        CampaignTerms cheaper = Terms.with(terms, false, UNIT / 2, 50 * UNIT);
        Answer changed = call("PUT", "/v1/campaigns/" + made.id() + "?version=1", key, cheaper);
        assertThat(changed.status()).isEqualTo(200);
        assertThat(changed.as(Campaign.class).version()).isEqualTo(2);

        Campaign seen = call("GET", "/v1/campaigns/" + made.id(), key, null).as(Campaign.class);
        assertThat(seen.terms()).isEqualTo(cheaper);
        assertThat(seen.changedAt())
                .isAfter(made.changedAt())
                .isBefore(Instant.now().plusSeconds(60));
    }

    @Test
    void nobodyOverwritesAChangeTheyHaveNotSeen() throws Exception {
        String key = newAdvertiser();
        CampaignTerms terms = Terms.of(UNIT, 100 * UNIT);
        String path = "/v1/campaigns/" + create(key, terms).id();
        assertThat(call("PUT", path + "?version=1", key, Terms.with(terms, true, UNIT, 200 * UNIT))
                        .status())
                .isEqualTo(200);
        Answer late = call("PUT", path + "?version=1", key, Terms.with(terms, true, UNIT, 300 * UNIT));
        assertThat(late.status()).isEqualTo(409);
        assertThat(late.detail()).endsWith("is at version 2 and not at 1");
        assertThat(call("PUT", path, key, terms).status())
                .as("without a version")
                .isEqualTo(400);
    }

    /** So a request that is sent again after a lost answer does not make a second campaign that spends as well. */
    @Test
    void aNameIsUsedOnce() throws Exception {
        String key = newAdvertiser();
        CampaignTerms first = Terms.of(UNIT, 100 * UNIT);
        create(key, first);
        Answer again = call("POST", "/v1/campaigns", key, first);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.detail()).contains(first.name());

        CampaignTerms second = Terms.of(UNIT, 100 * UNIT);
        int id = create(key, second).id();
        assertThat(call("PUT", "/v1/campaigns/" + id + "?version=1", key, first).status())
                .isEqualTo(409);
        create(newAdvertiser(), first);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "                                  | the body is not the JSON that this address takes",
                "{                                 | the body is not the JSON that this address takes",
                "[]                                | the body is not the JSON that this address takes",
                "{}                                | the field 'active' is missing, unknown or of another type",
                "{\"bidMicros\": \"much\"}           | the field 'bidMicros' is missing, unknown or of another type",
                "{\"devices\": [\"FRIDGE\"]}        | the field 'devices' is missing, unknown or of another type",
            })
    void saysWhichFieldIsWrong(@Nullable String body, String words) throws Exception {
        Answer answer = call("POST", "/v1/campaigns", newAdvertiser(), body);
        assertThat(answer.status()).isEqualTo(400);
        assertThat(answer.detail()).isEqualTo(words);
    }

    @Test
    void saysWhichRuleIsBroken() throws Exception {
        String key = newAdvertiser();
        ObjectNode terms = JSON.valueToTree(Terms.of(UNIT, 100 * UNIT));
        terms.remove("title");
        assertThat(call("POST", "/v1/campaigns", key, terms).detail()).isEqualTo("a title is missing");
        terms.put("title", "Shoes").put("colour", "red");
        assertThat(call("POST", "/v1/campaigns", key, terms).detail())
                .isEqualTo("the field 'colour' is missing, unknown or of another type");
        assertThat(call("POST", "/v1/advertisers", OPERATOR, "{}").detail())
                .isEqualTo("a name has 1 to 100 characters");
        assertThat(call("GET", "/v1/campaigns/abc", key, null).status()).isEqualTo(400);
        assertThat(call("GET", "/v1/campaigns?limit=101", key, null).status()).isEqualTo(400);
        assertThat(call("GET", "/v1/campaigns?limit=0", key, null).status()).isEqualTo(400);
    }

    @Test
    void listsAPageAtATime() throws Exception {
        String key = newAdvertiser();
        create(newAdvertiser(), Terms.of(UNIT, UNIT));
        List<Integer> made = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            made.add(create(key, Terms.of(UNIT, UNIT)).id());
        }
        List<Integer> seen = new ArrayList<>();
        int after = 0;
        Campaign[] page;
        do {
            page = call("GET", "/v1/campaigns?limit=2&after=" + after, key, null)
                    .as(Campaign[].class);
            for (Campaign campaign : page) {
                seen.add(campaign.id());
                after = campaign.id();
            }
        } while (page.length > 0);
        assertThat(seen).isEqualTo(made);
    }

    @Test
    void theAdServersHearOfEveryChange() throws Exception {
        String key = newAdvertiser();
        CampaignTerms terms = Terms.of(UNIT, 100 * UNIT);
        Campaign made = create(key, terms);
        assertThat(made.published()).isFalse();
        awaitPublished(key, made.id());
        call("PUT", "/v1/campaigns/" + made.id() + "?version=1", key, Terms.with(terms, false, UNIT, 100 * UNIT));
        awaitPublished(key, made.id());

        CampaignMessage last = lastMessages().get(made.id());
        assertThat(last.version()).isEqualTo(2);
        assertThat(last.active()).isFalse();
        assertThat(last.keywords()).containsExactlyInAnyOrder("running shoes", "кросівки");
    }

    @Test
    void manyAtOnceAreAllPublished() throws Exception {
        String key = newAdvertiser();
        Set<Integer> made = new HashSet<>();
        for (int i = 0; i < 250; i++) {
            made.add(create(key, Terms.of(UNIT, UNIT)).id());
        }
        await().until(() -> repository.unpublished(1).isEmpty());
        assertThat(lastMessages()).containsKeys(made.toArray(Integer[]::new));
    }

    /** The topic keeps the last message for a campaign. If two published at once, that could be the older one. */
    @Test
    void onlyOnePublishesAtATime() throws Exception {
        String key = newAdvertiser();
        int id = new TransactionTemplate(transactions).execute(status -> {
            await().pollInSameThread().until(repository::lockPublishing);
            try {
                int made = create(key, Terms.of(UNIT, UNIT)).id();
                await().during(Duration.ofSeconds(2))
                        .atMost(Duration.ofSeconds(5))
                        .until(() -> !isPublished(key, made));
                return made;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        awaitPublished(key, id);
    }

    /** Kafka is away for longer than the client has patience. Advertisers do not notice, and the last change wins. */
    @Test
    void worksWithoutKafkaAndCatchesUp() throws Exception {
        String key = newAdvertiser();
        CampaignTerms terms = Terms.of(UNIT, 100 * UNIT);
        var docker = DockerClientFactory.instance().client();
        int id;
        docker.pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            id = create(key, terms).id();
            long started = System.nanoTime();
            for (int version = 1; version <= 10; version++) {
                CampaignTerms changed = Terms.with(terms, true, UNIT + version, 100 * UNIT);
                assertThat(call("PUT", "/v1/campaigns/" + id + "?version=" + version, key, changed)
                                .status())
                        .isEqualTo(200);
                Thread.sleep(500);
            }
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
            assertThat(isPublished(key, id)).isFalse();
        } finally {
            docker.unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
        awaitPublished(key, id);
        CampaignMessage last = lastMessages().get(id);
        assertThat(last.version()).isEqualTo(11);
        assertThat(last.bidMicros()).isEqualTo(UNIT + 10);
    }

    private boolean isPublished(String key, int id) throws Exception {
        return call("GET", "/v1/campaigns/" + id, key, null).as(Campaign.class).published();
    }

    private void awaitPublished(String key, int id) {
        await().atMost(Duration.ofSeconds(40)).until(() -> isPublished(key, id));
    }

    /** What a server knows that reads the topic from its beginning. */
    private static Map<Integer, CampaignMessage> lastMessages() {
        Map<Integer, CampaignMessage> messages = new HashMap<>();
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(
                Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "auto.offset.reset", "earliest"),
                new ByteArrayDeserializer(),
                new ByteArrayDeserializer())) {
            List<TopicPartition> partitions = IntStream.range(0, 2)
                    .mapToObj(partition -> new TopicPartition(Topics.CAMPAIGNS, partition))
                    .toList();
            consumer.assign(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
                consumer.poll(Duration.ofMillis(200)).forEach(message -> {
                    CampaignMessage campaign = JSON.readValue(message.value(), CampaignMessage.class);
                    assertThat(new String(message.key(), UTF_8)).isEqualTo(Integer.toString(campaign.id()));
                    messages.put(campaign.id(), campaign);
                });
            }
        }
        return messages;
    }
}
