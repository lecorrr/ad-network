package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** What the database refuses, also when the program is wrong. */
class SchemaIT extends FullService {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Flyway flyway;

    private int campaign;

    @BeforeEach
    void aCampaign() throws Exception {
        campaign = create(newAdvertiser(), Terms.of(250_000, 10_000_000)).id();
        jdbc.sql("INSERT INTO budget_days (campaign_id, day, budget_micros) VALUES (?, '2026-12-14', 100)")
                .param(campaign)
                .update();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "advertisers_name_has_1_to_100_characters | INSERT INTO advertisers (name, key_hash) VALUES ('', sha256('a'))",
                "advertisers_key_hash_is_sha256 | INSERT INTO advertisers (name, key_hash) VALUES ('short', 'a')",
                "advertisers_one_per_name | INSERT INTO advertisers (name, key_hash) SELECT name, sha256('b') FROM advertisers LIMIT 1",
                "advertisers_one_per_key | INSERT INTO advertisers (name, key_hash) SELECT 'thief', key_hash FROM advertisers LIMIT 1",
                "campaigns_name_has_1_to_100_characters | UPDATE campaigns SET name = '' WHERE id = :campaign",
                "campaigns_bid_is_above_0 | UPDATE campaigns SET bid_micros = 0 WHERE id = :campaign",
                "campaigns_budget_pays_a_click | UPDATE campaigns SET daily_budget_micros = bid_micros - 1 WHERE id = :campaign",
                "campaigns_nothing_is_published_early | UPDATE campaigns SET published_version = version + 1 WHERE id = :campaign",
                "campaigns_one_per_name_and_advertiser | INSERT INTO campaigns (advertiser_id, name, active, bid_micros, daily_budget_micros, countries, devices, keywords, hours, views_per_user_and_day, title, text, landing_url) SELECT advertiser_id, name, active, bid_micros, daily_budget_micros, countries, devices, keywords, hours, views_per_user_and_day, title, text, landing_url FROM campaigns WHERE id = :campaign",
                "campaigns_advertiser_id_fkey | UPDATE campaigns SET advertiser_id = 0 WHERE id = :campaign",
                "budget_days_never_lends_more_than_the_budget | UPDATE budget_days SET lent_micros = 101 WHERE campaign_id = :campaign",
                "budget_days_never_lends_more_than_the_budget | UPDATE budget_days SET lent_micros = -1 WHERE campaign_id = :campaign",
                "loans_request_id_fkey | INSERT INTO loans VALUES (gen_random_uuid(), :campaign, '2026-12-14', 1, 5)",
                "loans_move_something | INSERT INTO loans VALUES (gen_random_uuid(), :campaign, '2026-12-14', 1, 0)",
            })
    void refusesWhatMustNotBe(String constraint, String statement) throws Exception {
        try (Connection app = connect(false);
                Statement sql = app.createStatement()) {
            assertThatThrownBy(() -> sql.execute(statement.replace(":campaign", Integer.toString(campaign))))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining('"' + constraint + '"');
        }
    }

    /** Whoever has the password of the service cannot do more harm than the service itself. */
    @ParameterizedTest
    @CsvSource({
        "DROP TABLE campaigns",
        "ALTER TABLE budget_days DROP CONSTRAINT budget_days_never_lends_more_than_the_budget",
        "CREATE TABLE another (id integer)",
        "DELETE FROM campaigns",
        "DELETE FROM budget_days",
        "UPDATE loans SET micros = 1",
        "UPDATE advertisers SET name = 'x'",
        "SELECT * FROM flyway_schema_history",
    })
    void theServiceHasOnlyTheRightsItNeeds(String statement) throws Exception {
        try (Connection app = connect(false);
                Statement sql = app.createStatement()) {
            assertThatThrownBy(() -> sql.execute(statement))
                    .extracting(e -> ((SQLException) e).getSQLState())
                    .isEqualTo("42501");
        }
    }

    /** Both are asked on every request or several times a second. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "campaigns_not_yet_published | SELECT id FROM campaigns WHERE published_version < version ORDER BY id LIMIT 200",
                "campaigns_of_an_advertiser | SELECT id FROM campaigns WHERE advertiser_id = 1 AND id > 5 ORDER BY id LIMIT 50",
                "advertisers_one_per_key | SELECT id FROM advertisers WHERE key_hash = sha256('a')",
                "loans_of_a_server | SELECT sum(micros) FROM loans WHERE campaign_id = 1 AND day = '2026-12-14' AND server = 1",
                "loan_requests_by_age | SELECT id FROM loan_requests WHERE created_at < now() - interval '7 days' ORDER BY created_at LIMIT 10",
            })
    void findsItsRowsWithAnIndex(String index, String query) throws Exception {
        try (Connection app = connect(false);
                Statement sql = app.createStatement()) {
            // The tables of a test are so small that PostgreSQL would read them whole.
            sql.execute("SET enable_seqscan = off");
            sql.execute("SET enable_bitmapscan = off");
            StringBuilder plan = new StringBuilder();
            try (ResultSet lines = sql.executeQuery("EXPLAIN " + query)) {
                while (lines.next()) {
                    plan.append(lines.getString(1)).append('\n');
                }
            }
            assertThat(plan.toString()).contains(index).doesNotContain("Sort");
        }
    }

    @Test
    void aMigrationThatCannotGetItsLockGivesUp() throws Exception {
        Configuration elsewhere =
                Flyway.configure().configuration(flyway.getConfiguration()).schemas("elsewhere");
        Flyway.configure().configuration(elsewhere).target("1").load().migrate();
        try (Connection busy = connect(true);
                Statement sql = busy.createStatement()) {
            // Should the migration wait after all, the lock goes away and the test fails instead of hanging.
            sql.execute("SET idle_in_transaction_session_timeout = '15s'");
            busy.setAutoCommit(false);
            sql.execute("LOCK TABLE elsewhere.advertisers IN ROW EXCLUSIVE MODE");

            Flyway next = Flyway.configure().configuration(elsewhere).load();
            assertThatThrownBy(next::migrate).hasMessageContaining("lock timeout");
        }
    }

    @Test
    void aKeyIsNotInTheDatabase() throws Exception {
        String key = newAdvertiser();
        assertThat(jdbc.sql("SELECT count(*) FROM advertisers WHERE position(:key IN advertisers::text) > 0")
                        .param("key", key)
                        .query(Integer.class)
                        .single())
                .isZero();
    }
}
