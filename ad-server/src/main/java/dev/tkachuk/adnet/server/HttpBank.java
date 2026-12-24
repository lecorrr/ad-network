package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.service.Secret;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Loans from campaign-service over HTTP. */
final class HttpBank implements Bank, AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final URI campaignService;
    private final Secret key;
    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    HttpBank(URI campaignService, Secret key) {
        this.campaignService = campaignService;
        this.key = key;
    }

    @Override
    public Loans.Reply borrow(Loans.Request request) throws IOException, InterruptedException {
        byte[] answer = post(Loans.REQUEST_PATH, request);
        try {
            return JSON.readValue(answer, Loans.Reply.class);
        } catch (JacksonException e) {
            throw new IOException("the answer about loans cannot be read", e);
        }
    }

    @Override
    public void giveBack(Loans.Return unspent) throws IOException, InterruptedException {
        post(Loans.RETURN_PATH, unspent);
    }

    private byte[] post(String path, Object body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(campaignService.resolve(path))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + key.value())
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
                .build();
        HttpResponse<byte[]> answer = client.send(request, BodyHandlers.ofByteArray());
        if (answer.statusCode() / 100 != 2) {
            throw new IOException(path + " answered " + answer.statusCode());
        }
        return answer.body();
    }

    @Override
    public void close() {
        client.close();
    }
}
