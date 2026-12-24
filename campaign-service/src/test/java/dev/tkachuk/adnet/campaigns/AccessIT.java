package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.Loans;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Who may do what. */
class AccessIT extends FullService {

    @Autowired
    @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

    /** Asks Spring for the list, so a new address is in here from its first day. */
    @Test
    void noAddressOpensWithoutAValidKey() throws Exception {
        List<String> open = new ArrayList<>();
        int addresses = 0;
        for (var info : mapping.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                if (pattern.equals("/error")) {
                    continue; // only for the server itself
                }
                for (var method : info.getMethodsCondition().getMethods()) {
                    addresses++;
                    String path = pattern.replace("{id}", "1");
                    for (String key : new String[] {null, "wrong", ""}) {
                        if (call(method.name(), path, key, null).status() != 401) {
                            open.add(method + " " + pattern + " with " + key);
                        }
                    }
                }
            }
        }
        assertThat(open).isEmpty();
        assertThat(addresses).isGreaterThanOrEqualTo(8);
    }

    @ParameterizedTest
    @CsvSource({
        "POST, /v1/advertisers, OPERATOR",
        "GET, /v1/campaigns, ADVERTISER",
        "POST, /v1/campaigns, ADVERTISER",
        "GET, /v1/campaigns/1, ADVERTISER",
        "PUT, /v1/campaigns/1?version=1, ADVERTISER",
        "GET, /v1/campaigns/1/report?from=2026-12-01&to=2026-12-02, ADVERTISER",
        "POST, /internal/loans, AD_SERVER",
        "POST, /internal/loans/returns, AD_SERVER",
        "GET, /v1/advertisers, NOBODY",
        "DELETE, /v1/campaigns/1, ADVERTISER",
        "GET, /nothing/here, NOBODY",
        "GET, /actuator/health, NOBODY",
    })
    void aKeyOpensOnlyItsOwnAddresses(String method, String path, String role) throws Exception {
        Map<String, String> keys = Map.of("OPERATOR", OPERATOR, "AD_SERVER", AD_SERVER, "ADVERTISER", newAdvertiser());
        for (var key : keys.entrySet()) {
            int status = call(method, path, key.getValue(), null).status();
            if (key.getKey().equals(role)) {
                assertThat(status).as(key.getKey()).isNotIn(401, 403);
            } else {
                assertThat(status).as(key.getKey()).isEqualTo(403);
            }
        }
    }

    /** Neither the number nor the words tell whether the campaign exists. */
    @Test
    void anotherAdvertisersCampaignDoesNotExist() throws Exception {
        CampaignTerms terms = Terms.of(250_000, 10_000_000);
        int id = create(newAdvertiser(), terms).id();
        String other = newAdvertiser();
        String report = "/report?from=2026-12-01&to=2026-12-02";
        for (int campaign : new int[] {id, 999_999_999}) {
            String path = "/v1/campaigns/" + campaign;
            for (Answer answer : List.of(
                    call("GET", path, other, null),
                    call("PUT", path + "?version=1", other, terms),
                    call("GET", path + report, other, null))) {
                assertThat(answer.status()).isEqualTo(404);
                assertThat(answer.detail()).isEqualTo("you have no campaign " + campaign);
            }
        }
        assertThat(call("GET", "/v1/campaigns", other, null).body()).isEqualTo("[]");
    }

    @Test
    void refusesInTheCommonForm() throws Exception {
        assertThat(call("GET", "/v1/campaigns", null, null).detail()).isEqualTo("this address needs a valid key");
        assertThat(call("POST", Loans.REQUEST_PATH, OPERATOR, null).detail())
                .isEqualTo("this key does not open this address");
    }

    @Test
    void theOperatorsPortHasHealthAndMetricsAndNothingElse() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (String path : List.of("health/liveness", "health/readiness", "prometheus")) {
                HttpRequest request = HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + adminPort + "/actuator/" + path))
                        .build();
                assertThat(client.send(request, BodyHandlers.ofString()).statusCode())
                        .as(path)
                        .isEqualTo(200);
            }
            for (String path : List.of("env", "beans", "heapdump")) {
                HttpRequest request = HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + adminPort + "/actuator/" + path))
                        .build();
                assertThat(client.send(request, BodyHandlers.ofString()).statusCode())
                        .as(path)
                        .isIn(401, 404);
            }
        }
    }
}
