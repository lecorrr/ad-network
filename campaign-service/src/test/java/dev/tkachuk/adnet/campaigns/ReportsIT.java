package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;

/** From the events in ClickHouse to what an advertiser sees. */
class ReportsIT extends FullService {

    private static final LocalDate MONDAY = LocalDate.parse("2026-12-14");

    @Test
    void sumsUpEachDay() throws Exception {
        String key = newAdvertiser();
        int campaign = create(key, Terms.of(250_000, 10_000_000)).id();
        String path = "/v1/campaigns/" + campaign + "/report?from=2026-12-14&to=2026-12-16";
        assertThat(call("GET", path, key, null).body()).isEqualTo("[]");

        insertViews(campaign, "2026-12-14 23:59:59", 1_000, 100);
        insertViews(campaign, "2026-12-15 00:00:00", 10, 10);
        insertClick(campaign, "2026-12-14 12:00:00", "charged", 250_000);
        insertClick(campaign, "2026-12-14 12:00:00", "repeated", 0);
        insertViews(campaign, "2026-12-17 00:00:00", 10, 10);
        insertViews(campaign + 1, "2026-12-14 12:00:00", 10, 10);

        assertThat(List.of(call("GET", path, key, null).as(Reports.Day[].class)))
                .containsExactly(
                        new Reports.Day(MONDAY, 1_000, 100, 2, 1, 250_000, 125),
                        new Reports.Day(MONDAY.plusDays(1), 10, 10, 0, 0, 0, 1.25));
    }

    @Test
    void refusesDaysThatMakeNoSense() throws Exception {
        String key = newAdvertiser();
        String path =
                "/v1/campaigns/" + create(key, Terms.of(250_000, 10_000_000)).id() + "/report";
        for (String days :
                List.of("", "?from=2026-12-02&to=2026-12-01", "?from=2025-01-01&to=2026-12-01", "?from=x&to=y")) {
            assertThat(call("GET", path + days, key, null).status()).as(days).isEqualTo(400);
        }
    }

    @Test
    void saysWhenThereAreNoReports() throws Exception {
        String key = newAdvertiser();
        int campaign = create(key, Terms.of(250_000, 10_000_000)).id();
        var docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(CLICKHOUSE.getContainerId()).exec();
        try {
            Answer answer =
                    call("GET", "/v1/campaigns/" + campaign + "/report?from=2026-12-14&to=2026-12-14", key, null);
            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.detail()).isEqualTo("there are no reports at the moment");
            assertThat(call("GET", "/v1/campaigns/" + campaign, key, null).status())
                    .as("the rest works")
                    .isEqualTo(200);
        } finally {
            docker.unpauseContainerCmd(CLICKHOUSE.getContainerId()).exec();
        }
    }

    private static void insertViews(int campaign, String time, int views, int visitors) throws Exception {
        clickHouse("writer", "w", """
                INSERT INTO adnet.events (time, kind, verdict, impression_id, campaign_id, slot, user_hash,
                    keyword_hash, price_micros, click_chance, country, device)
                SELECT '%s', 'view', 'none', number, %d, 1, number %% %d, 0, 0, 0.125, 'UA', 'mobile'
                FROM numbers(%d)
                """.formatted(time, campaign, visitors, views));
    }

    private static void insertClick(int campaign, String time, String verdict, long price) throws Exception {
        clickHouse("writer", "w", """
                INSERT INTO adnet.events (time, kind, verdict, impression_id, campaign_id, slot, user_hash,
                    keyword_hash, price_micros, click_chance, country, device)
                SELECT '%s', 'click', '%s', 1, %d, 1, 1, 0, %d, 0.125, 'UA', 'mobile'
                """.formatted(time, verdict, campaign, price));
    }
}
