package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.campaigns.RefusedException.Reason;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.MappingIterator;
import tools.jackson.databind.json.JsonMapper;

/** Reads from ClickHouse what a campaign has brought. */
@Component
class Reports {

    private static final Logger LOG = LoggerFactory.getLogger(Reports.class);

    private static final int MOST_DAYS = 366;
    private static final JsonMapper JSON = JsonMapper.shared();

    /** The events are summed up when they are written, so this reads a few rows for each day. */
    private static final String QUERY = """
            SELECT day, sum(views) AS views, uniqMerge(visitors) AS visitors, sum(clicks) AS clicks,
                sum(charged_clicks) AS chargedClicks, sum(cost_micros) AS costMicros,
                round(sum(expected_clicks), 2) AS expectedClicks
            FROM campaign_days
            WHERE campaign_id = {campaign:UInt32} AND day BETWEEN {from:Date} AND {to:Date}
            GROUP BY day ORDER BY day
            FORMAT JSONEachRow
            """;

    private final RestClient clickHouse;
    private final String database;

    Reports(ServiceSettings settings, RestClient.Builder builder) {
        ServiceSettings.ClickHouse server = settings.clickhouse();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        requests.setReadTimeout(server.timeout());
        this.database = server.database();
        this.clickHouse = builder.requestFactory(requests)
                .baseUrl(server.url())
                .defaultHeader("X-ClickHouse-User", server.user())
                .defaultHeader("X-ClickHouse-Key", server.password().value())
                .build();
    }

    /**
     * One day of a campaign, in UTC. Days without an event are left out.
     *
     * @param visitors how many different people saw the ad, give or take a percent
     * @param clicks all of them, also those that were not charged because they came twice or too fast
     * @param expectedClicks what the click model expected; far off from {@code clicks} it needs a new training
     */
    record Day(
            LocalDate day,
            long views,
            long visitors,
            long clicks,
            long chargedClicks,
            long costMicros,
            double expectedClicks) {}

    List<Day> days(int campaignId, LocalDate from, LocalDate to) {
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days < 1 || days > MOST_DAYS) {
            throw new RefusedException(Reason.INVALID, "a report is about 1 to " + MOST_DAYS + " days");
        }
        try {
            byte[] answer = clickHouse
                    .post()
                    .uri(uri -> uri.queryParam("database", database)
                            .queryParam("param_campaign", campaignId)
                            .queryParam("param_from", from)
                            .queryParam("param_to", to)
                            .build())
                    .body(QUERY)
                    .retrieve()
                    .body(byte[].class);
            if (answer == null) {
                return List.of(); // No row, so no body.
            }
            try (MappingIterator<Day> rows = JSON.readerFor(Day.class).readValues(answer)) {
                return rows.readAll();
            }
        } catch (RestClientException e) {
            LOG.warn("ClickHouse gave no report: {}", e.getMessage());
            throw new RefusedException(Reason.UNAVAILABLE, "there are no reports at the moment", e);
        }
    }
}
