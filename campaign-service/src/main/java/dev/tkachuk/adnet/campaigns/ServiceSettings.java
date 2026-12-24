package dev.tkachuk.adnet.campaigns;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What cannot be the same everywhere.
 *
 * @param adminKey creates advertisers
 * @param loanKey what the ad servers have; it opens nothing but the loans
 * @param clickhouse where the reports come from
 */
@ConfigurationProperties("campaigns")
record ServiceSettings(ApiKey adminKey, ApiKey loanKey, ClickHouse clickhouse) {

    private static final int LEAST_KEY_LENGTH = 32;

    ServiceSettings {
        requireLength("campaigns.admin-key", adminKey);
        requireLength("campaigns.loan-key", loanKey);
        if (adminKey.matches(loanKey)) {
            throw new IllegalArgumentException("campaigns.admin-key and campaigns.loan-key have to differ");
        }
    }

    private static void requireLength(String name, ApiKey key) {
        if (key.value().length() < LEAST_KEY_LENGTH) {
            throw new IllegalArgumentException(name + " needs at least " + LEAST_KEY_LENGTH + " characters");
        }
    }

    record ClickHouse(URI url, String database, String user, ApiKey password, Duration timeout) {}
}
