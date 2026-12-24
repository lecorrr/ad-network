package dev.tkachuk.adnet.sim;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** What a browser does with a page that has a slot for an ad. */
final class AdClient implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Duration PATIENCE = Duration.ofSeconds(3);

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1))
            .build();

    private final List<URI> servers;
    private final String countryHeader;

    AdClient(List<URI> servers, String countryHeader) {
        this.servers = servers;
        this.countryHeader = countryHeader;
    }

    record Ad(int campaign, String title, String text, URI click, URI view) {}

    /**
     * Asks for an ad.
     *
     * @param first the server to ask first. If it does not answer, the others are asked, as a load balancer would
     * @return null if there is none for this visitor
     * @throws IOException if no server answers
     */
    @Nullable Ad ad(int first, World.Person person, World.Page page) throws IOException, InterruptedException {
        String path = "/v1/ad?slot=" + page.slot() + "&kw="
                + page.keywords().stream()
                        .map(keyword -> URLEncoder.encode(keyword, UTF_8))
                        .collect(Collectors.joining(","));
        IOException last = new IOException("there is no server");
        for (int i = 0; i < servers.size(); i++) {
            URI server = servers.get((first + i) % servers.size());
            try {
                HttpResponse<byte[]> answer = client.send(
                        request(server.resolve(path), person)
                                .header(countryHeader, person.country())
                                .build(),
                        BodyHandlers.ofByteArray());
                return switch (answer.statusCode()) {
                    case 200 -> JSON.readValue(answer.body(), Ad.class);
                    case 204 -> null;
                    default -> throw new IllegalStateException(path + " answered " + answer.statusCode());
                };
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /** Loads the pixel that says the ad was seen. */
    void view(Ad ad, World.Person person) throws IOException, InterruptedException {
        expect(200, ad.view(), person);
    }

    /** Clicks the ad, and does not go on to the page of the shop, which does not exist. */
    void click(Ad ad, World.Person person) throws IOException, InterruptedException {
        expect(302, ad.click(), person);
    }

    private void expect(int status, URI address, World.Person person) throws IOException, InterruptedException {
        int answer = client.send(request(address, person).build(), BodyHandlers.discarding())
                .statusCode();
        if (answer != status) {
            throw new IllegalStateException(address.getPath() + " answered " + answer);
        }
    }

    private static HttpRequest.Builder request(URI address, World.Person person) {
        return HttpRequest.newBuilder(address)
                .timeout(PATIENCE)
                .header("Cookie", person.cookie())
                .header(
                        "User-Agent",
                        switch (person.device()) {
                            case DESKTOP -> "Mozilla/5.0 (X11; Linux x86_64) Firefox/145.0";
                            case MOBILE -> "Mozilla/5.0 (Linux; Android 16) Chrome/143.0 Mobile Safari/537.36";
                            case TABLET -> "Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X) Safari/604.1";
                        });
    }

    @Override
    public void close() {
        client.close();
    }
}
