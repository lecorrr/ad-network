package dev.tkachuk.adnet.sim;

import dev.tkachuk.adnet.service.Environment;
import dev.tkachuk.adnet.service.Secret;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What to simulate, from the variables that begin with {@code SIM_}.
 *
 * @param operatorKey adds the advertisers
 * @param adServers a page asks one of these; if it does not answer, the next one
 * @param countryHeader the header in which the ad servers expect the country. Outside a test a proxy sets it
 * @param campaigns how many campaigns to make
 * @param seed the same seed gives the same campaigns, people and pages
 * @param clickBoost added to the logit of every click chance. At 0 about two views in a hundred are clicked, as in real
 *     life; more clicks make a short test worth more
 */
record Settings(
        URI campaignService,
        Secret operatorKey,
        List<URI> adServers,
        String countryHeader,
        int visitsPerSecond,
        Duration duration,
        int campaigns,
        long seed,
        double clickBoost) {

    static Settings from(Map<String, String> variables) {
        Environment environment = new Environment("SIM_", variables);
        Settings settings = new Settings(
                environment.webAddress("CAMPAIGN_SERVICE"),
                environment.secret("OPERATOR_KEY"),
                environment.read("AD_SERVERS", null, Settings::addresses),
                environment.text("COUNTRY_HEADER", "x-country"),
                environment.number("VISITS_PER_SECOND", "200", 1, 20_000),
                Duration.ofSeconds(environment.number("SECONDS", "60", 1, 86_400)),
                environment.number("CAMPAIGNS", "60", 1, 1_000),
                environment.number("SEED", "1", 0, Integer.MAX_VALUE),
                environment.read("CLICK_BOOST", "0", Settings::boost));
        environment.rejectOthers();
        return settings;
    }

    private static List<URI> addresses(String value) {
        List<URI> addresses = Arrays.stream(value.split(",", -1))
                .map(String::strip)
                .map(URI::create)
                .toList();
        for (URI address : addresses) {
            if (!"http".equals(address.getScheme()) || address.getHost() == null) {
                throw new IllegalArgumentException("not the http address of an ad server: " + address);
            }
        }
        return addresses;
    }

    private static double boost(String value) {
        double boost = Double.parseDouble(value);
        if (!(boost >= -5 && boost <= 5)) {
            throw new IllegalArgumentException("has to be -5 to 5");
        }
        return boost;
    }
}
