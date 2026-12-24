package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.engine.ImpressionIds;
import dev.tkachuk.adnet.engine.TicketSeal;
import dev.tkachuk.adnet.service.Environment;
import dev.tkachuk.adnet.service.Secret;
import java.net.URI;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What a server has to know before it can start.
 *
 * @param number tells this server from the others; no two that run at once may have the same
 * @param address where it listens, for pages and for the operator
 * @param port for pages; 0 takes any that is free, as {@code adminPort} does
 * @param loops how many threads answer pages
 * @param publicUrl how browsers reach this very server: a view or a click has to come back to where the ad was served
 * @param ticketKey signs the links; the same after a restart, or the links on open pages break
 * @param kafka host and port of one or more brokers
 * @param campaignService lends the money
 * @param modelFile written by adtrain; without one all ads count as equally good
 * @param scorerLibrary {@code libadscore.so}; without it the same formula runs in Java
 * @param countryHeader set by the proxy in front, which must not let through one that the visitor has sent
 * @param untrainedClickRate how often ads are clicked, as long as there is no model
 * @param rememberedViews how many views within 80 minutes this server can tell apart
 */
record Settings(
        int number,
        String address,
        int port,
        int adminPort,
        int loops,
        String publicUrl,
        Secret ticketKey,
        String kafka,
        URI campaignService,
        Secret loanKey,
        @Nullable Path modelFile,
        @Nullable Path scorerLibrary,
        String countryHeader,
        double untrainedClickRate,
        long lowestPriceMicros,
        long rememberedViews) {

    private static final String PREFIX = "ADSERVER_";
    private static final Pattern HEADER_NAME = Pattern.compile("[a-z0-9-]+");

    /** Reads the variables that start with ADSERVER_. */
    static Settings from(Map<String, String> variables) {
        Environment environment = new Environment(PREFIX, variables);
        Settings settings = new Settings(
                environment.number("NUMBER", "0", 0, ImpressionIds.MAX_SERVER),
                environment.text("ADDRESS", "127.0.0.1"),
                environment.number("PORT", "8081", 0, 65_535),
                environment.number("ADMIN_PORT", "8082", 0, 65_535),
                environment.number("LOOPS", defaultLoops(), 1, ImpressionIds.MAX_LOOP + 1),
                environment.webAddress("PUBLIC_URL").toString(),
                environment.read("TICKET_KEY", null, Settings::ticketKey),
                environment.text("KAFKA", null),
                environment.webAddress("CAMPAIGN_SERVICE"),
                environment.secret("LOAN_KEY"),
                environment.path("MODEL_FILE"),
                environment.path("SCORER_LIBRARY"),
                environment.read("COUNTRY_HEADER", "x-country", Settings::headerName),
                environment.read("UNTRAINED_CLICK_RATE", "0.01", Settings::clickRate),
                environment.number("LOWEST_PRICE_MICROS", "10000", 1, 1_000_000_000),
                environment.number("REMEMBERED_VIEWS", "4000000", 1_000, 1_000_000_000));
        environment.rejectOthers();
        return settings;
    }

    /** One processor is left for Kafka, the catalog and the garbage collector. */
    private static String defaultLoops() {
        return Integer.toString(
                Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, ImpressionIds.MAX_LOOP + 1));
    }

    TicketSeal newSeal() {
        return new TicketSeal(Base64.getDecoder().decode(ticketKey.value()));
    }

    private static Secret ticketKey(String value) {
        int bytes = Base64.getDecoder().decode(value).length;
        if (bytes < TicketSeal.MIN_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "it has " + bytes + " bytes, needed are " + TicketSeal.MIN_KEY_BYTES + " in base64");
        }
        return new Secret(value);
    }

    private static String headerName(String value) {
        String name = value.toLowerCase(Locale.ROOT);
        if (!HEADER_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("that is not the name of a header");
        }
        return name;
    }

    private static double clickRate(String value) {
        double rate = Double.parseDouble(value);
        if (!(rate > 0 && rate < 1)) {
            throw new IllegalArgumentException("a rate lies between 0 and 1");
        }
        return rate;
    }
}
