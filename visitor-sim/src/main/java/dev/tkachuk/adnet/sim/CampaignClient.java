package dev.tkachuk.adnet.sim;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.service.Secret;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What advertisers do with campaign-service. */
final class CampaignClient implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final int ATTEMPTS = 10;

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    private final URI service;

    CampaignClient(URI service) {
        this.service = service;
    }

    /** One day of a campaign in the report. */
    record Day(
            LocalDate day,
            long views,
            long visitors,
            long clicks,
            long chargedClicks,
            long costMicros,
            double expectedClicks) {}

    /** Adds an advertiser and says their key. */
    Secret addAdvertiser(Secret operatorKey, String name) throws IOException, InterruptedException {
        return new Secret(call("POST", "/v1/advertisers", operatorKey, Map.of("name", name))
                .path("key")
                .asString());
    }

    /** Makes a campaign and says its id. */
    int create(Secret key, World.Terms terms) throws IOException, InterruptedException {
        return call("POST", "/v1/campaigns", key, terms).path("id").asInt();
    }

    boolean isPublished(Secret key, int campaign) throws IOException, InterruptedException {
        return call("GET", "/v1/campaigns/" + campaign, key, null)
                .path("published")
                .asBoolean();
    }

    List<Day> report(Secret key, int campaign, LocalDate from, LocalDate to) throws IOException, InterruptedException {
        JsonNode days = call("GET", "/v1/campaigns/" + campaign + "/report?from=" + from + "&to=" + to, key, null);
        return List.of(JSON.treeToValue(days, Day[].class));
    }

    /** Tries again while the service does not answer: in a test it may be starting, or have been stopped on purpose. */
    private JsonNode call(String method, String path, Secret key, @Nullable Object body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(service.resolve(path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + key.value())
                .header("Content-Type", "application/json")
                .method(
                        method,
                        body == null
                                ? BodyPublishers.noBody()
                                : BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
                .build();
        for (int attempt = 1; ; attempt++) {
            String trouble;
            try {
                HttpResponse<byte[]> answer = client.send(request, BodyHandlers.ofByteArray());
                int status = answer.statusCode();
                if (status / 100 == 2) {
                    return JSON.readTree(answer.body());
                }
                trouble = path + " answered " + status + ": " + new String(answer.body(), UTF_8);
                if (status / 100 == 4) {
                    throw new IllegalStateException(trouble);
                }
            } catch (IOException e) {
                trouble = path + " did not answer: " + e;
            }
            if (attempt == ATTEMPTS) {
                throw new IOException(trouble);
            }
            Thread.sleep(1_000);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
